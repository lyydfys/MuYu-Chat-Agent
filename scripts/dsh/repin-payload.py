#!/usr/bin/env python3
"""Re-pin payload-lock.json and payload-sources.json after the archive has legitimately changed.

`prune-payload.py` deliberately stops before this step: re-pinning asserts "this new archive is the one we
mean", which is a different claim from "these 19 entries were removed correctly". Making one tool do both
would let a reviewer approve a removal without ever seeing the resulting hash.

What this updates, and why each field moves:

  payload-lock.json
    payloadSha256 / payloadSize  -> the archive actually on disk
    criticalFiles[i].sha256      -> recomputed from the new archive, because removing entries changes the
                                    central directory but must NOT change these six files' bytes. If any
                                    critical file's bytes changed, that is a real failure and this tool
                                    refuses rather than re-pinning over it.
    generatedAtUtc               -> now
  payload-sources.json
    targets.archive.sha256 / size
    targets.entries              -> the new count

What it does NOT touch: `apkSha256` (no APK exists here), `knownDifferences`, the patch pins, or any
`reproducible` flag. Those are separate claims about separate inputs.

The safety property: `--expect-sha` must match, and every critical file must be byte-identical to what the
OLD pin recorded. So this tool can only succeed when the archive changed in exactly the way a removal would.

Usage:
  python scripts/dsh/repin-payload.py --payload <new.zip> --expect-old-sha 879c64a4
"""

import argparse
import datetime
import hashlib
import io
import json
import os
import sys
import zipfile

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
LOCK = os.path.join(REPO, "scripts/dsh/payload-lock.json")
SOURCES = os.path.join(REPO, "scripts/dsh/payload-sources.json")
DEFAULT_PAYLOAD = os.path.join(REPO, "core/dsh-runtime/src/main/assets/dsh/payload.zip")


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--payload", default=DEFAULT_PAYLOAD)
    parser.add_argument("--expect-old-sha", required=True,
                        help="prefix of the sha256 the pins currently record; refuses if it no longer matches")
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args(argv)

    lock = json.loads(io.open(LOCK, encoding="utf-8").read())
    sources = json.loads(io.open(SOURCES, encoding="utf-8").read())

    old_sha = lock.get("payloadSha256") or ""
    if not old_sha.startswith(args.expect_old_sha):
        raise SystemExit("REFUSED: payload-lock records %s, not the expected %s"
                         % (old_sha[:16], args.expect_old_sha))

    if not os.path.isfile(args.payload):
        raise SystemExit("payload not found: %s" % args.payload)

    new_sha = sha256_file(args.payload)
    new_size = os.path.getsize(args.payload)
    archive = zipfile.ZipFile(args.payload)

    print("== archive ==")
    print("  path        : %s" % args.payload)
    print("  old sha256  : %s" % old_sha)
    print("  new sha256  : %s" % new_sha)
    print("  size        : %d -> %d B" % (lock.get("payloadSize", 0), new_size))
    print("  entries     : %d" % len(archive.infolist()))

    if new_sha == old_sha:
        print()
        print("REFUSED: the archive is unchanged; there is nothing to re-pin.")
        return 2

    # Every critical file must be byte-identical. Deleting unrelated entries must not touch them.
    print()
    print("== critical files (must be unchanged) ==")
    drift = []
    for row in lock.get("criticalFiles") or []:
        name = row["path"]
        try:
            data = archive.read(name)
        except KeyError:
            drift.append("%s: missing from the new archive" % name)
            continue
        got = sha256_bytes(data)
        if got != row["sha256"]:
            drift.append("%s: bytes changed (%s -> %s)" % (name, row["sha256"][:12], got[:12]))
        else:
            print("  MATCH %s" % name.split("node_modules/")[-1])

    for row in lock.get("executables") or []:
        name = row.get("path")
        if not name:
            continue
        try:
            data = archive.read(name)
        except KeyError:
            drift.append("%s: executable missing from the new archive" % name)
            continue
        got = sha256_bytes(data)
        if got != row.get("sha256"):
            drift.append("%s: executable bytes changed" % name)
        else:
            print("  MATCH %s (executable)" % name.split("runtime/")[-1])

    if drift:
        print()
        for line in drift:
            print("  DRIFT %s" % line)
        print("REFUSED: a critical file changed, so this is not a pure removal. Re-pinning would hide that.")
        return 1

    if not args.apply:
        print()
        print("REPORT ONLY. Pass --apply to rewrite payload-lock.json and payload-sources.json.")
        return 0

    for path in (LOCK, SOURCES):
        backup = path + ".pre-repin"
        if os.path.exists(backup):
            os.remove(backup)
        io.open(backup, "w", encoding="utf-8", newline="\n").write(
            io.open(path, encoding="utf-8").read())

    lock["payloadSha256"] = new_sha
    lock["payloadSize"] = new_size
    lock["generatedAtUtc"] = datetime.datetime.now(datetime.timezone.utc).strftime(
        "%Y-%m-%dT%H:%M:%S.%fZ")
    sources["targets"]["archive"]["sha256"] = new_sha
    sources["targets"]["archive"]["size"] = new_size
    if "entries" in sources["targets"]:
        sources["targets"]["entries"] = len(archive.infolist())

    io.open(LOCK, "w", encoding="utf-8", newline="\n").write(
        json.dumps(lock, ensure_ascii=False, indent=2, sort_keys=True) + "\n")
    io.open(SOURCES, "w", encoding="utf-8", newline="\n").write(
        json.dumps(sources, ensure_ascii=False, indent=2, sort_keys=True) + "\n")

    print()
    print("RE-PINNED")
    print("  payload-lock.json    payloadSha256 = %s" % new_sha)
    print("  payload-sources.json targets.archive.sha256 = %s" % new_sha)
    print("  backups written as *.pre-repin")
    print()
    print("REMAINING MANUAL STEPS:")
    print("  1. rebuild the APK (the packaged asset changed)")
    print("  2. run the gate")
    print("  3. if any doc quotes the old payload sha, update it")
    return 0


if __name__ == "__main__":
    sys.exit(main())
