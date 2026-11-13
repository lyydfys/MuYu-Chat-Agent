"""Generate the hash lock for third_party/mca-dsh/packages/mca-dsh-client-mobile.

This package is unusual: its behaviour is implemented by two assets that live outside the package, in
`core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/`. So the lock has two sections:

  coreFiles  - the package's own sources (this module and its manifest)
  assets     - the two injected assets, pinned by path *and* hash, because the contract record is only true
               while those exact bytes are in place

Without the `assets` section the lock would cover a description of files it cannot notice changing, which is
exactly the failure this package exists to prevent.

Run after any intentional edit:
    python third_party/mca-dsh/packages/mca-dsh-client-mobile/pins.py            # report
    python third_party/mca-dsh/packages/mca-dsh-client-mobile/pins.py --write    # lock current bytes
"""
import hashlib
import io
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.join(HERE, "pins.json")
SCHEMA = "mca-dsh-package-pins/1"

# Repo root is four levels up from this package directory. Computed, not guessed:
#   packages/mca-dsh-client-mobile -> packages -> mca-dsh -> third_party -> repo root
REPO = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
ASSET_ROOT = os.path.join(REPO, "core", "dsh-runtime", "src", "main", "assets")


def package_name():
    """Read the package name from package.json instead of hardcoding it."""
    with io.open(os.path.join(HERE, "package.json"), encoding="utf-8") as handle:
        return json.load(handle)["name"]


# Package sources whose bytes define the contract this package publishes.
CORE_FILES = [
    "package.json",
    "contract.mjs",
]

# Assets the contract describes. Pinned so a change to either side is caught.
ASSET_FILES = [
    "dsh-seam/mca-mobile/mobile.js",
    "dsh-seam/mca-mobile/mobile.css",
]


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def entry(display_path, actual_path):
    return {
        "path": display_path,
        "sha256": sha256_file(actual_path),
        "size": os.path.getsize(actual_path),
    }


def build_lock():
    core = [entry(name, os.path.join(HERE, name)) for name in CORE_FILES]
    assets = [entry(name, os.path.join(ASSET_ROOT, name)) for name in ASSET_FILES]
    return {
        "schema": SCHEMA,
        "package": package_name(),
        "coreFiles": core,
        "assets": assets,
    }


def check():
    if not os.path.exists(LOCK):
        print("MISSING pins.json; run with --write")
        return 1
    with io.open(LOCK, encoding="utf-8") as handle:
        recorded = json.load(handle)

    current = build_lock()
    drift = 0

    if recorded.get("package") != current["package"]:
        print("DRIFT package: %s -> %s" % (recorded.get("package"), current["package"]))
        drift += 1

    for section in ("coreFiles", "assets"):
        old = {e["path"]: e for e in recorded.get(section) or []}
        new = {e["path"]: e for e in current[section]}
        for path in sorted(set(old) | set(new)):
            if path not in old:
                print("NEW   %s/%s" % (section, path))
                drift += 1
            elif path not in new:
                print("GONE  %s/%s" % (section, path))
                drift += 1
            elif old[path]["sha256"] != new[path]["sha256"]:
                print("DRIFT %s/%s: bytes changed (%s -> %s)"
                      % (section, path, old[path]["sha256"][:12], new[path]["sha256"][:12]))
                drift += 1
            elif old[path]["size"] != new[path]["size"]:
                print("DRIFT %s/%s: size changed (%d -> %d)"
                      % (section, path, old[path]["size"], new[path]["size"]))
                drift += 1

    if drift:
        print("CHECK FAILED: %d entr(ies) drifted from pins.json" % drift)
        return 1
    total = len(current["coreFiles"]) + len(current["assets"])
    print("CHECK OK: %d entr(ies) match pins.json" % total)
    return 0


def write():
    data = build_lock()
    with io.open(LOCK, "w", encoding="utf-8", newline="\n") as handle:
        json.dump(data, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    total = len(data["coreFiles"]) + len(data["assets"])
    print("wrote %s with %d entr(ies)" % (LOCK, total))
    for section in ("coreFiles", "assets"):
        for e in data[section]:
            print("   %-46s %8d B  %s" % (e["path"], e["size"], e["sha256"][:16]))
    return 0


if __name__ == "__main__":
    sys.exit(write() if "--write" in sys.argv else check())
