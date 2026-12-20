import argparse
import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path

LICENSE_ROOT = "composeResources/dev.stade.beemio.resources/files/licenses/"
TOR_ENTRY = re.compile(r"^tor/([^/]+)/(.+)$")
CORE_ROOT = "stade-core-native/"
CORE_LIBRARY = re.compile(r"^stade-core-native/(lib)?stade_core_ffi\.(so|dll|dylib)$")


def core_consistency(app_root):
    rows = []
    for jar in sorted(app_root.rglob("*.jar")):
        with zipfile.ZipFile(jar) as archive:
            names = archive.namelist()
            if CORE_ROOT + "sha256.txt" not in names:
                continue
            declared = archive.read(CORE_ROOT + "sha256.txt").decode("ascii").strip()
            libraries = [name for name in names if CORE_LIBRARY.match(name)]
            actual = [hashlib.sha256(archive.read(name)).hexdigest() for name in libraries]
            rows.append({"jar": jar.name, "libraries": libraries, "declared": declared, "consistent": len(actual) == 1 and actual[0] == declared})
    return rows


def jar_entries(app_root):
    for jar in sorted(app_root.rglob("*.jar")):
        with zipfile.ZipFile(jar) as archive:
            for info in archive.infolist():
                if not info.is_dir():
                    yield jar, info.filename, archive.read(info)


def evaluate(app_root, expected_platform, tor_version):
    failures = []
    tor_platforms = {}
    licenses = {}
    for jar, name, data in jar_entries(app_root):
        match = TOR_ENTRY.match(name)
        if match:
            tor_platforms.setdefault(match.group(1), set()).add(match.group(2))
        if name.startswith(LICENSE_ROOT):
            relative = name[len(LICENSE_ROOT):]
            if relative in licenses:
                failures.append(f"license file packaged twice: {relative}")
            licenses[relative] = hashlib.sha256(data).hexdigest()
    core = core_consistency(app_root)
    if not core:
        failures.append("no Stade Core library with a checksum in the package")
    for row in core:
        if not row["consistent"]:
            failures.append(f"packaged Stade Core in {row['jar']} does not match its declared checksum; the loader would refuse it")
    if set(tor_platforms) != {expected_platform}:
        failures.append(f"Tor platforms in the package {sorted(tor_platforms)} differ from the host {expected_platform}")
    stamps = sorted(entry for entry in tor_platforms.get(expected_platform, set()) if entry.startswith(".ok-"))
    if stamps != [f".ok-{tor_version}"]:
        failures.append(f"Tor bundle stamps {stamps} differ from .ok-{tor_version}")
    inventory_text = licenses.pop("inventory.json", None)
    texts = {}
    if inventory_text is None:
        failures.append("license inventory missing from the package")
    else:
        for jar, name, data in jar_entries(app_root):
            if name == LICENSE_ROOT + "inventory.json":
                texts = json.loads(data)["texts"]
                break
        expected = {f"texts/{name}": row["sha256"] for name, row in texts.items()}
        for name in sorted(set(expected) - set(licenses)):
            failures.append(f"license text missing: {name}")
        for name in sorted(set(licenses) - set(expected)):
            failures.append(f"unlisted license file: {name}")
        for name in sorted(set(expected) & set(licenses)):
            if expected[name] != licenses[name]:
                failures.append(f"license text digest mismatch: {name}")
    return {"core": core, "tor_platforms": {key: len(value) for key, value in sorted(tor_platforms.items())}, "tor_stamps": stamps,
            "license_texts": len(texts), "license_files": len(licenses), "failures": failures}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("app_root", type=Path)
    parser.add_argument("platform")
    parser.add_argument("tor_version")
    parser.add_argument("output", type=Path)
    arguments = parser.parse_args()
    result = evaluate(arguments.app_root, arguments.platform, arguments.tor_version)
    arguments.output.write_text(json.dumps(result, indent=1) + "\n")
    print(json.dumps(result, indent=1))
    return 1 if result["failures"] else 0


if __name__ == "__main__":
    sys.exit(main())
