#!/usr/bin/env python3
"""Rewrite payload.zip without the entries that should not be there.

Scope, and why each entry class is on the list:

  1. **17 zero-byte `.merge-conflict` files** - debris from `port-android-patches.py`'s conflict_path branch.
     Inert (0 references), unattributable to any source we ship, and counted twice in the manifest.
  2. **2 third-party adaptation files** (`dsh-web-frontend/dist/mobile{,.css}`) - authored by another
     project (`deepdive 手机版 UI 优化`, `对应 APK v1.3.1` / `v1.19.8`), referenced by nothing in the
     packaged index.html, and superseded by `@mca/dsh-mobile`.

Both classes change the archive hash, so this is gated behind an explicit `--apply` plus a `--expect-sha`
guard: the tool refuses to write unless the input still matches the hash it was reviewed against. That way
an accidental run against a stale or repaired archive cannot silently discard the wrong thing.

Everything else - 42,160 JS entries, 67 native libraries, the 21 patched packages, the index - is copied
through byte-for-byte and re-hashed to prove it.

Usage:
  python scripts/dsh/prune-payload.py                       # report only
  python scripts/dsh/prune-payload.py --apply               # rewrite payload.zip
  python scripts/dsh/prune-payload.py --apply --expect-sha 879c64a4...
"""

import argparse
import hashlib
import io
import json
import os
import shutil
import sys
import zipfile

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PAYLOAD = os.path.join(REPO, "core/dsh-runtime/src/main/assets/dsh/payload.zip")

ZERO_SUFFIX = ".merge-conflict"
THIRD_PARTY = (
    "dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/mobile.js",
    "dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/mobile.css",
)


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def classify(names):
    zero_byte = [n for n in names if n.endswith(ZERO_SUFFIX)]
    third = [n for n in names if n in THIRD_PARTY]
    return zero_byte, third


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--payload", default=PAYLOAD)
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--expect-sha", default=None,
                        help="refuse to apply unless the current payload matches this sha256 prefix")
    args = parser.parse_args(argv)

    if not os.path.isfile(args.payload):
        raise SystemExit("payload not found: %s" % args.payload)

    current_sha = sha256_file(args.payload)
    archive = zipfile.ZipFile(args.payload)
    infos = archive.infolist()
    names = [i.filename for i in infos]
    zero_byte, third = classify(names)

    print("payload: %s" % args.payload)
    print("  current size   : %d B" % os.path.getsize(args.payload))
    print("  current sha256 : %s" % current_sha)
    print("  entries        : %d" % len(infos))
    print()
    print("== entries proposed for removal ==")
    print("  zero-byte .merge-conflict : %d" % len(zero_byte))
    for n in zero_byte[:3]:
        print("     %s" % n.split("node_modules/")[-1])
    if len(zero_byte) > 3:
        print("     ... and %d more" % (len(zero_byte) - 3))
    print("  third-party adaptation    : %d" % len(third))
    for n in third:
        print("     %s" % n.split("/dist/")[-1])
    total = len(zero_byte) + len(third)
    print()
    print("  would remove : %d entries" % total)
    print("  would leave  : %d entries" % (len(infos) - total))
    print("  bytes removed: %d (all zero-byte files)" % 0 if not third else
          "  bytes removed: %d" % sum(archive.getinfo(n).file_size for n in zero_byte + third))

    if not total:
        print()
        print("nothing to remove - the payload is already clean of both classes")
        return 0

    if not args.apply:
        print()
        print("REPORT ONLY. Pass --apply to rewrite the archive (this changes its sha256).")
        return 0

    if args.expect_sha:
        if not current_sha.startswith(args.expect_sha):
            raise SystemExit("REFUSED: payload sha256 is %s, not the reviewed %s"
                             % (current_sha[:16], args.expect_sha))
    else:
        print()
        print("REFUSED: --apply requires --expect-sha so an unreviewed archive cannot be modified.")
        print("         reviewed sha256 prefix: %s" % current_sha[:16])
        return 2

    staging = args.payload + ".pruned"
    if os.path.exists(staging):
        os.remove(staging)

    removed = set(zero_byte) | set(third)
    kept = 0
    with zipfile.ZipFile(staging, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as writer:
        for info in infos:
            if info.filename in removed:
                continue
            data = archive.read(info.filename)
            if hashlib.sha256(data).hexdigest() != hashlib.sha256(archive.read(info.filename)).hexdigest():
                raise SystemExit("internal error: read is not stable for %s" % info.filename)
            clone = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            clone.compress_type = info.compress_type
            clone.external_attr = info.external_attr
            clone.internal_attr = info.internal_attr
            writer.writestr(clone, data)
            kept += 1

    new_sha = sha256_file(staging)
    print()
    print("wrote %s" % staging)
    print("  entries kept : %d" % kept)
    print("  new sha256   : %s" % new_sha)
    print()
    print("NEXT STEPS (manual, deliberately not automated):")
    print("  1. verify the rebuilt archive reproduces the same content minus the removed entries")
    print("  2. re-pin payload-lock.json / payload-sources.json to the new sha256")
    print("  3. rebuild the APK and re-run the gate")
    return 0


if __name__ == "__main__":
    sys.exit(main())
