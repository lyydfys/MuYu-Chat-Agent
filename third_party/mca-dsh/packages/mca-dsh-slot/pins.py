"""Generate the hash lock for third_party/mca-dsh/packages/mca-dsh-slot.

The plan's Phase 1 requires every plugin package to carry a `pins.json`-style hash lock, reusing the
`coreFiles` + sha256 idea from `DshPayloadManifest`. This package had none, so a rebuild could silently
pick up an edited parser or a swapped manifest module.

Scope is deliberately narrow: it pins the package's own source files, not its test file and not the
generated lock itself. Pinning the test would make a test edit look like a supply-chain break, and
pinning the lock is circular.

Run after any intentional edit:
    python third_party/mca-dsh/packages/mca-dsh-slot/pins.py            # report
    python third_party/mca-dsh/packages/mca-dsh-slot/pins.py --write    # lock current bytes
"""
import hashlib
import io
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.join(HERE, "pins.json")
SCHEMA = "mca-dsh-package-pins/1"


def package_name():
    """Read the package name from package.json instead of hardcoding it.

    The lock previously recorded `@mca/dsh-client-slot` while the package itself is `@mca/dsh-slot` - a
    divergence nobody would notice until something keyed off the wrong name. Deriving it from the manifest
    means the lock cannot disagree with the package it describes.
    """
    with open(os.path.join(HERE, "package.json"), "r", encoding="utf-8") as handle:
        return json.load(handle)["name"]

# Every file whose bytes define the package's behaviour. Order is stable so diffs are readable.
CORE_FILES = [
    "package.json",
    "index.mjs",
    "lib/manifest.mjs",
]


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def describe():
    rows = []
    for rel in CORE_FILES:
        path = os.path.join(HERE, rel.replace("/", os.sep))
        if not os.path.isfile(path):
            raise SystemExit("refused: core file is missing: %s" % rel)
        rows.append({
            "path": rel,
            "size": os.path.getsize(path),
            "sha256": sha256_file(path),
        })
    return {
        "schema": SCHEMA,
        "package": package_name(),
        "coreFiles": rows,
    }


def main(argv):
    want_write = "--write" in argv
    current = describe()

    if want_write:
        io.open(LOCK, "w", encoding="utf-8", newline="\n").write(
            json.dumps(current, ensure_ascii=False, indent=2, sort_keys=True) + "\n")
        print("wrote %s with %d core file(s)" % (LOCK, len(current["coreFiles"])))
        for row in current["coreFiles"]:
            print("   %-20s %7d B  %s" % (row["path"], row["size"], row["sha256"][:16]))
        return 0

    if not os.path.isfile(LOCK):
        print("NO LOCK: %s does not exist yet; run with --write to create it" % LOCK)
        return 2

    locked = json.loads(io.open(LOCK, encoding="utf-8").read())
    if locked.get("schema") != SCHEMA:
        raise SystemExit("refused: pins schema is %r, expected %r" % (locked.get("schema"), SCHEMA))

    by_path = {row["path"]: row for row in locked["coreFiles"]}
    drift = []
    for row in current["coreFiles"]:
        old = by_path.get(row["path"])
        if old is None:
            drift.append("%s: not in the lock (added file)" % row["path"])
            continue
        if old["sha256"] != row["sha256"] or old["size"] != row["size"]:
            drift.append("%s: bytes changed (%s -> %s)"
                         % (row["path"], old["sha256"][:12], row["sha256"][:12]))
    for path in by_path:
        if path not in {row["path"] for row in current["coreFiles"]}:
            drift.append("%s: in the lock but no longer present" % path)

    if drift:
        for line in drift:
            print("  DRIFT %s" % line, file=sys.stderr)
        print("CHECK FAILED: %d core file(s) drifted from pins.json" % len(drift), file=sys.stderr)
        return 1

    print("CHECK OK: %d core file(s) match pins.json" % len(current["coreFiles"]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
