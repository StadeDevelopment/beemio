import hashlib
import json
import os
import platform
import shutil
import struct
import subprocess
import sys
from pathlib import Path

CORE_REVISION = "824034e47f7a1c3993df8bed11c21a822aa5b980"
CORE_TREE = "81c49e40b64ea2940d5a33cfa760cb4e4cd9da48"
CARGO_LOCK_SHA256 = "12dc859a4546ad59b7305c04e2636af9bb0eeb6908aae011a6af1272b852f961"
BINDINGS_SHA256 = "1c9e44117e19ac7e7532630300dcb2b062d51cbb0b0c9303b389cf0993b47976"
LOADER_SHA256 = "aef1b72303384b110fba0b6be6595a8f630ecac7cb517936a49547de8d7a6625"
RUST = "1.98.1"
FFI_EXPORTS = 209
EXPECTED_MACHINE = {"Windows": "x86_64", "Linux": "x86_64", "Darwin": "x86_64" if platform.machine() == "x86_64" else "arm64"}


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def require(condition, reason):
    if not condition:
        print(f"CORE_DESKTOP_BLOCKED {reason}", file=sys.stderr)
        sys.exit(2)


def library_name():
    return {"Windows": "stade_core_ffi.dll", "Linux": "libstade_core_ffi.so", "Darwin": "libstade_core_ffi.dylib"}[platform.system()]


def pe_exports(data):
    pe = struct.unpack_from("<I", data, 0x3C)[0]
    require(data[pe:pe + 4] == b"PE\0\0", "PE signature")
    machine = struct.unpack_from("<H", data, pe + 4)[0]
    sections = struct.unpack_from("<H", data, pe + 6)[0]
    optional_size = struct.unpack_from("<H", data, pe + 20)[0]
    optional = pe + 24
    require(struct.unpack_from("<H", data, optional)[0] == 0x20B, "PE32+")
    export_rva = struct.unpack_from("<I", data, optional + 112)[0]
    table = optional + optional_size
    rows = [struct.unpack_from("<8sIIII", data, table + 40 * i) for i in range(sections)]

    def offset(rva):
        for _, size, address, raw_size, raw in rows:
            if address <= rva < address + max(size, raw_size):
                return raw + rva - address
        raise ValueError(rva)

    base = offset(export_rva)
    count, names = struct.unpack_from("<II", data, base + 24)[0], struct.unpack_from("<I", data, base + 32)[0]
    symbols = set()
    for index in range(count):
        start = offset(struct.unpack_from("<I", data, offset(names) + 4 * index)[0])
        symbols.add(data[start:data.index(b"\0", start)].decode())
    return {0x8664: "x86_64", 0xAA64: "arm64"}.get(machine, hex(machine)), symbols


def elf_exports(path):
    header = Path(path).read_bytes()[:20]
    require(header[:4] == b"\x7fELF" and header[4] == 2, "ELF64")
    machine = {62: "x86_64", 183: "arm64"}.get(struct.unpack_from("<H", header, 18)[0])
    output = subprocess.check_output(["nm", "-D", "--defined-only", str(path)], text=True)
    return machine, {line.split()[-1] for line in output.splitlines() if line.strip()}


def macho_exports(path):
    archs = subprocess.check_output(["lipo", "-archs", str(path)], text=True).split()
    output = subprocess.check_output(["nm", "-gU", str(path)], text=True)
    return " ".join(archs), {line.split()[-1].lstrip("_") for line in output.splitlines() if line.strip()}


def main():
    core = Path(sys.argv[1]).resolve()
    tree = subprocess.check_output(["git", "-C", str(core), "rev-parse", "HEAD:./"], text=True).strip()
    require(tree == CORE_TREE, f"Core tree {tree}")
    require(sha256(core / "Cargo.lock") == CARGO_LOCK_SHA256, "Cargo.lock")
    target = core / "target"
    env = dict(os.environ, CARGO_TARGET_DIR=str(target), SOURCE_DATE_EPOCH="1780000000")
    env.pop("RUSTFLAGS", None)
    env.pop("CARGO_ENCODED_RUSTFLAGS", None)
    if platform.system() == "Windows":
        env["RUSTFLAGS"] = "-C link-arg=/Brepro -C link-arg=/PDBALTPATH:stade_core_ffi.pdb"
    subprocess.run(["cargo", f"+{RUST}", "build", "--release", "--locked", "-p", "stade-core-ffi", "--features", "bindgen"],
                   cwd=core, env=env, check=True)
    library = target / "release" / library_name()
    generated = target / "generated/kotlin"
    shutil.rmtree(generated, ignore_errors=True)
    bindgen = target / "release" / ("stade-core-bindgen.exe" if platform.system() == "Windows" else "stade-core-bindgen")
    subprocess.run([str(bindgen), "generate", "--metadata-no-deps", "--no-format", "--language", "kotlin",
                    "--out-dir", str(generated), str(library)], cwd=core, check=True)
    bindings = generated / "dev/stade/core/stade_core_ffi.kt"
    loader = generated / "dev/stade/core/PackagedCoreNative.kt"
    shutil.copyfile(core / "kotlin/PackagedCoreNative.kt", loader)
    if platform.system() == "Windows":
        machine, symbols = pe_exports(library.read_bytes())
    elif platform.system() == "Linux":
        machine, symbols = elf_exports(library)
    else:
        machine, symbols = macho_exports(library)
    ffi = sorted(s for s in symbols if s.lower().startswith(("ffi_", "uniffi_")))
    report = {"platform": platform.system(), "machine": machine, "library": library.name, "library_sha256": sha256(library),
              "bindings_sha256": sha256(bindings), "loader_sha256": sha256(loader), "ffi_exports": len(ffi),
              "core_revision": CORE_REVISION, "core_tree": tree,
              "rustc": subprocess.check_output(["rustc", f"+{RUST}", "--version"], text=True).strip()}
    print(json.dumps(report, indent=1))
    require(machine == EXPECTED_MACHINE[platform.system()], f"architecture {machine}")
    require(report["bindings_sha256"] == BINDINGS_SHA256, "bindings differ from the accepted 824034e bindings")
    require(report["loader_sha256"] == LOADER_SHA256, "loader differs")
    require(report["ffi_exports"] == FFI_EXPORTS, f"FFI exports {report['ffi_exports']}")
    (target / "kotlin-provenance.properties").write_text("\n".join([
        f"revision={CORE_REVISION}", f"rust={report['rustc']}", "uniffi=0.31.0", f"library_sha256={report['library_sha256']}",
        f"bindings_sha256={BINDINGS_SHA256}", f"loader_sha256={LOADER_SHA256}", f"cargo_lock_sha256={CARGO_LOCK_SHA256}"]) + "\n")
    Path(sys.argv[2]).parent.mkdir(parents=True, exist_ok=True)
    Path(sys.argv[2]).write_text(json.dumps(report, indent=1) + "\n")


if __name__ == "__main__":
    main()
