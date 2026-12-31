import hashlib
import json
import platform
import sys
import zipfile
from pathlib import Path


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def provenance(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)


def installers(binaries):
    return sorted(p for p in binaries.rglob("*") if p.is_file() and p.suffix in (".deb", ".rpm", ".exe", ".msi")
                  and "app" not in p.relative_to(binaries).parts[:-1])


def main():
    beemio, core, report = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), Path(sys.argv[3])
    core_provenance = provenance(core / "target/kotlin-provenance.properties")
    library_name = {"Windows": "stade_core_ffi.dll", "Linux": "libstade_core_ffi.so"}[platform.system()]
    library_sha256 = sha256((core / "target/release" / library_name).read_bytes())
    failures = [] if library_sha256 == core_provenance["library_sha256"] else ["built Core library differs from its provenance"]
    binaries = beemio / "composeApp/build/compose/binaries"
    packages = installers(binaries)
    if not packages:
        failures.append("no packages")
    rows = [{"name": p.name, "bytes": p.stat().st_size, "sha256": sha256(p.read_bytes())} for p in packages]
    bundled = []
    for archive_path in (beemio / "composeApp/build").rglob("*.jar"):
        try:
            with zipfile.ZipFile(archive_path) as archive:
                for name in archive.namelist():
                    if name.endswith(library_name):
                        bundled.append({"jar": archive_path.name, "entry": name, "sha256": sha256(archive.read(name))})
        except zipfile.BadZipFile:
            continue
    loose = [{"path": str(p.relative_to(beemio)), "sha256": sha256(p.read_bytes())}
             for p in (beemio / "composeApp/build").rglob(library_name) if p.is_file()]
    observed = {row["sha256"] for row in bundled + loose}
    if not observed:
        failures.append("Core library not found in the Beemio build outputs")
    elif observed != {library_sha256}:
        failures.append(f"Beemio carries a different Core library: {sorted(observed)}")
    result = {"platform": platform.system(), "core_revision": core_provenance.get("revision"), "core_library": library_name,
              "core_library_sha256": library_sha256, "core_in_outputs": bundled + loose, "packages": rows,
              "failures": failures, "passed": not failures}
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(json.dumps(result, indent=1) + "\n")
    print(json.dumps(result, indent=1))
    sys.exit(0 if not failures else 1)


if __name__ == "__main__":
    main()
