"""Generate the hash lock for third_party/mca-dsh/packages/mca-dsh-host-slot.

Same convention as the sibling packages: `coreFiles` + sha256, `package` derived from package.json (so the lock
cannot disagree with the package it describes), and the lock never pins itself.

Run after any intentional edit:
    python third_party/mca-dsh/packages/mca-dsh-host-slot/pins.py
    python third_party/mca-dsh/packages/mca-dsh-host-slot/pins.py --write
"""
import hashlib
import io
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.join(HERE, "pins.json")
SCHEMA = "mca-dsh-package-pins/1"

CORE_FILES = [
    "package.json",
    "index.mjs",
]


def package_name():
    with io.open(os.path.join(HERE, "package.json"), encoding="utf-8") as handle:
        return json.load(handle)["name"]


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def entry(name):
    path = os.path.join(HERE, name)
    return {"path": name, "sha256": sha256_file(path), "size": os.path.getsize(path)}


def build_lock():
    return {
        "schema": SCHEMA,
        "package": package_name(),
        "coreFiles": [entry(name) for name in CORE_FILES],
    }


def check():
    if not os.path.exists(LOCK):
        print("MISSING pins.json; run with --write")
        return 1
    recorded = json.load(io.open(LOCK, encoding="utf-8"))
    current = build_lock()
    drift = 0
    if recorded.get("package") != current["package"]:
        print("DRIFT package: %s -> %s" % (recorded.get("package"), current["package"]))
        drift += 1
    old = {e["path"]: e for e in recorded.get("coreFiles") or []}
    new = {e["path"]: e for e in current["coreFiles"]}
    for path in sorted(set(old) | set(new)):
        if path not in old:
            print("NEW   %s" % path)
            drift += 1
        elif path not in new:
            print("GONE  %s" % path)
            drift += 1
        elif old[path]["sha256"] != new[path]["sha256"]:
            print("DRIFT %s: bytes changed" % path)
            drift += 1
        elif old[path]["size"] != new[path]["size"]:
            print("DRIFT %s: size changed" % path)
            drift += 1
    if drift:
        print("CHECK FAILED: %d entr(ies) drifted" % drift)
        return 1
    print("CHECK OK: %d core file(s) match pins.json" % len(current["coreFiles"]))
    return 0


def write():
    data = build_lock()
    with io.open(LOCK, "w", encoding="utf-8", newline="\n") as handle:
        json.dump(data, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    print("wrote %s with %d core file(s)" % (LOCK, len(data["coreFiles"])))
    for e in data["coreFiles"]:
        print("   %-16s %7d B  %s" % (e["path"], e["size"], e["sha256"][:16]))
    return 0


if __name__ == "__main__":
    sys.exit(write() if "--write" in sys.argv else check())
