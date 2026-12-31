#!/usr/bin/env python3
import hashlib
import json
import re
import shutil
import sys
from pathlib import Path

ios = Path(__file__).resolve().parent.parent
shared = ios.parent.parent / "apple-shared-tor"
sdk = shared / "Vendor" / "StadeCoreSDK"
shipped = ios.parent / "composeApp/src/commonMain/composeResources/files/licenses"
registry = sorted((Path.home() / ".cargo/registry/src").glob("*/"))
target = ios / "BeemioKit/Sources/BeemioKit/Resources/Licenses"
local = {"stade-core", "stade-core-ffi", "stade-keychain-add"}

tree = (sdk / "CARGO_DEPENDENCIES.txt").read_text()
crates = {
    f"{name}@{version}"
    for name, version in re.findall(r"([A-Za-z0-9_-]+) v(\d\S*)", tree)
    if name not in local
}
known = json.loads((shipped / "inventory.json").read_text())["components"]
entries, texts = [], {}


def add(path):
    contents = path.read_bytes()
    digest = hashlib.sha256(contents).hexdigest()
    texts[digest] = contents
    return digest


for component in known:
    if component["id"] in ("beemio", "stade-core"):
        entries.append({
            "name": component["name"],
            "coordinate": "beemio-ios" if component["id"] == "beemio" else "stade-core",
            "license": component["license"],
            "texts": [add(shipped / "texts" / name) for name in component["texts"]],
            "attribution": component["copyright"],
            "source": component["source"],
        })

owners = {crate: component for component in known for crate in component["crates"]}
for coordinate in sorted(crates):
    name, version = coordinate.split("@")
    package = next((path for root in registry if (path := root / f"{name}-{version}").is_dir()), None)
    folder = shipped / "texts" / "rust" / coordinate
    files = []
    for source in (folder, package):
        if not files and source is not None and source.is_dir():
            files = sorted(path for path in source.iterdir() if path.is_file() and re.match(r"(LICEN[CS]E|COPYING|NOTICE)", path.name, re.I))
    owner = owners.get(coordinate)
    if not files and owner is not None:
        files = [shipped / "texts" / text for text in owner["texts"]]
    if not files:
        sys.exit(f"no licence text for {coordinate}")
    if package is not None:
        expression = re.search(r'^license = "([^"]+)"', (package / "Cargo.toml").read_text(), re.M).group(1)
    elif owner is not None:
        expression = owner["license"]
    else:
        sys.exit(f"no licence expression for {coordinate}")
    entries.append({
        "name": name,
        "coordinate": coordinate,
        "license": expression,
        "texts": [add(path) for path in files],
        "source": f"https://crates.io/crates/{name}/{version}",
    })

linked = {"tor": ("Tor", "BSD-3-Clause"), "openssl": ("OpenSSL", "Apache-2.0"), "libevent": ("libevent", "BSD-3-Clause")}
for line in (shared / "Tor" / "SOURCES").read_text().splitlines():
    name, version, source = line.split("|")[:3]
    title, expression = linked[name]
    entries.append({
        "name": title,
        "coordinate": f"{name}@{version}",
        "license": expression,
        "texts": [add(shared / "Vendor" / "CTor" / "licenses" / f"{name}.txt")],
        "source": source,
    })

entries.sort(key=lambda entry: (entry["coordinate"] not in ("beemio-ios", "stade-core"), entry["name"].lower(), entry["coordinate"]))
if target.exists():
    shutil.rmtree(target)
(target / "texts").mkdir(parents=True)
for digest, contents in texts.items():
    (target / "texts" / f"{digest}.txt").write_bytes(contents)
inventory = {"schema": 1, "product": "beemio", "components": len(entries), "entries": entries}
(target / "index.json").write_text(json.dumps(inventory, ensure_ascii=False, indent=1, sort_keys=True) + "\n")
print(f"{len(entries)} components, {len(texts)} licence texts, {len(crates)} crates in the SDK")
