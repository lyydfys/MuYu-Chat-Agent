"""Generate the hash lock for packages/mca-dsh-client-slot.

This package has two layers worth locking, and both matter:

  coreFiles - the source and the manifest: what the plugin *is*
  bundle    - the emitted lib/client.js: what actually loads in the browser

Locking only the source would let a stale bundle ship beside correct source; locking only the bundle would hide an
unbuilt edit. Both are pinned, and the build script's own `--check` independently re-validates the wrapper and the
external whitelist.

Run after an intentional edit:
    python .../pins.py            # report
    python .../pins.py --write    # lock current bytes
"""
import hashlib
import io
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.join(HERE, "pins.json")
SCHEMA = "mca-dsh-package-pins/1"

CORE_FILES = ["package.json", "build.mjs", "src/plugin.cjs"]
BUNDLE_FILES = ["lib/client.js"]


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
    if not os.path.exists(path):
        return None
    return {"path": name, "sha256": sha256_file(path), "size": os.path.getsize(path)}


def build_lock():
    core = [entry(n) for n in CORE_FILES]
    missing_core = [n for n, e in zip(CORE_FILES, core) if e is None]
    if missing_core:
        raise SystemExit("missing core file(s): " + ", ".join(missing_core))
    bundle = [e for e in (entry(n) for n in BUNDLE_FILES) if e is not None]
    return {
        "schema": SCHEMA,
        "package": package_name(),
        "coreFiles": core,
        "bundle": bundle,
    }


def compare(section, recorded, current):
    drift = 0
    old = {e["path"]: e for e in recorded}
    new = {e["path"]: e for e in current}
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
            print("DRIFT %s/%s: size changed" % (section, path))
            drift += 1
    return drift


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
    drift += compare("coreFiles", recorded.get("coreFiles") or [], current["coreFiles"])
    drift += compare("bundle", recorded.get("bundle") or [], current["bundle"])
    if not current["bundle"]:
        print("NOTE no bundle present - build before locking, or the lock covers source only")
    if drift:
        print("CHECK FAILED: %d entr(ies) drifted" % drift)
        return 1
    total = len(current["coreFiles"]) + len(current["bundle"])
    print("CHECK OK: %d entr(ies) match pins.json" % total)
    return 0


def write():
    data = build_lock()
    with io.open(LOCK, "w", encoding="utf-8", newline="\n") as handle:
        json.dump(data, handle, indent=2, ensure_ascii=False)
        handle.write("\n")
    print("wrote %s with %d core + %d bundle entr(ies)"
          % (LOCK, len(data["coreFiles"]), len(data["bundle"])))
    for section in ("coreFiles", "bundle"):
        for e in data[section]:
            print("   %-18s %6d B  %s" % (e["path"], e["size"], e["sha256"][:16]))
    return 0


if __name__ == "__main__":
    sys.exit(write() if "--write" in sys.argv else check())
