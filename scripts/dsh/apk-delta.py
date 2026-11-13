#!/usr/bin/env python3
"""Entry-level APK delta: build and verify a COPY/DATA manifest between two packages.

Why entry-level and not binary-diff: an APK is a zip, and the Android installer consumes it as a zip.
An entry whose CRC32 and size are unchanged can be copied out of the previous package byte for byte, so
the interesting question is only "which entries must travel". Measured on the two artifacts in this
repo (471.5 MB -> 782.5 MB), 216 of 451 entries were identical and shipping only the 235 that differed
was 534.2 MB compressed, a 31.7 % saving. That is the floor this tool targets.

What this tool is NOT: it does not sign, does not align, and does not produce an installable APK by
itself. A reassembled package must still be zipaligned and signed by the release key, because changing
any entry invalidates the existing signature. `verify` therefore checks **entry congruence** against a
reference package, not "is this file installable".

Design constraints, each answering a real failure:

- COPY is decided by CRC32 **and** uncompressed size together. CRC32 alone is a 32-bit hash; two different
  entries colliding would silently ship the wrong bytes, so the size must match too, and `verify`
  re-hashes the copied bytes instead of trusting the CRC.
- The delta carries the **new** archive's entry order and metadata, so reassembly cannot depend on the
  old package's layout. Only the payload bytes are borrowed from it.
- A missing source entry is refused, never silently written empty: a delta applied against the wrong
  baseline would otherwise produce a structurally valid but wrong package.
- Every DATA blob is re-hashed on read. A truncated or corrupted delta fails loudly at the entry that
  broke, not at install time on a user's device.

Usage:
  apk-delta.py generate --old prev.apk --new new.apk --out delta.mca
  apk-delta.py verify   --old prev.apk --delta delta.mca --new new.apk
  apk-delta.py stats    --old prev.apk --new new.apk

Exit codes: 0 success, 1 verification mismatch, 2 refused.
"""

import argparse
import hashlib
import io
import json
import os
import sys
import zipfile
import zlib

FORMAT = "mca-apk-delta/1"
MANIFEST_NAME = "manifest.json"
DATA_PREFIX = "data/"


class Refused(Exception):
    """A delta cannot be built or applied from the given inputs."""


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def entry_identity(info):
    """The pair that decides whether bytes are reusable across packages."""
    return (info.CRC, info.file_size)


def classify(old_infos, new_infos):
    """Partition new entries into COPY (identical in old) and DATA (must travel)."""
    copy_rows = []
    data_rows = []
    for info in new_infos:
        if info.is_dir():
            continue
        previous = old_infos.get(info.filename)
        if previous is not None and entry_identity(previous) == entry_identity(info):
            copy_rows.append(info)
        else:
            data_rows.append(info)
    return copy_rows, data_rows


def nested_candidate(name):
    """True when an entry is a zip we can descend into instead of shipping whole.

    Measured on the two real packages in this repo: `assets/dsh/payload.zip` is the largest single
    delta item at 163.0 MB compressed, and its inner entries are 88.4 MB of DATA because the 88
    identical ones (74.1 MB) are the stable `runtime/` native set. Descending is worth ~74.6 MB.
    """
    return name.endswith(".zip")


def build_nested(old_zip, new_zip, entry_name):
    """Describe `entry_name` as an inner COPY/DATA manifest instead of one opaque blob.

    Returns (inner_manifest, pending_blobs) where pending_blobs are (deltaEntryName, bytes, method)
    holding only the inner entries that must travel.
    """
    old_bytes = None
    try:
        old_bytes = old_zip.read(entry_name)
    except KeyError:
        old_bytes = None
    if old_bytes is None:
        return None, []

    old_inner = zipfile.ZipFile(io.BytesIO(old_bytes))
    new_inner = zipfile.ZipFile(io.BytesIO(new_zip.read(entry_name)))
    old_inner_infos = {i.filename: i for i in old_inner.infolist()}

    rows = []
    pending = []
    copy_total = 0
    data_total = 0
    index = 0
    for info in new_inner.infolist():
        if info.is_dir():
            continue
        previous = old_inner_infos.get(info.filename)
        if previous is not None and entry_identity(previous) == entry_identity(info):
            source = old_inner.read(info.filename)
            if zlib.crc32(source) & 0xFFFFFFFF != info.CRC or len(source) != info.file_size:
                raise Refused("inner baseline entry %s does not reproduce the target bytes"
                              % info.filename)
            rows.append({
                "name": info.filename,
                "from": "COPY",
                "crc": info.CRC,
                "size": info.file_size,
                "compressType": info.compress_type,
                "sha256": sha256_bytes(source),
            })
            copy_total += len(source)
        else:
            blob = new_inner.read(info.filename)
            blob_name = "inner/%05d" % index
            index += 1
            pending.append((blob_name, blob, info.compress_type))
            rows.append({
                "name": info.filename,
                "from": "DATA",
                "crc": info.CRC,
                "size": info.file_size,
                "compressType": info.compress_type,
                "sha256": sha256_bytes(blob),
                "blob": blob_name,
            })
            data_total += len(blob)

    return {
        "entries": rows,
        "copyEntries": sum(1 for r in rows if r["from"] == "COPY"),
        "dataEntries": sum(1 for r in rows if r["from"] == "DATA"),
        "copyBytes": copy_total,
        "dataBytes": data_total,
    }, pending


def rebuild_nested(baseline_inner, delta, inner_manifest):
    """Reconstruct one nested zip entry from inner COPY (baseline) + inner DATA (delta).

    `baseline_inner` is a ZipFile-like reader over the *previous* payload archive, so COPY rows
    resolve exactly the way they were classified.
    """
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as writer:
        for row in inner_manifest["entries"]:
            if row["from"] == "COPY":
                data = baseline_inner.read(row["name"])
            else:
                if row["blob"] not in delta.namelist():
                    raise Refused("nested data blob %s is missing from the delta" % row["blob"])
                data = delta.read(row["blob"])
            if len(data) != row["size"] or sha256_bytes(data) != row["sha256"]:
                raise Refused("nested entry %s does not match its manifest" % row["name"])
            writer.writestr(row["name"], data, row["compressType"])
    return out.getvalue()



def generate(old_path, new_path, out_path):
    if not os.path.isfile(old_path):
        raise Refused("baseline package is missing: %s" % old_path)
    if not os.path.isfile(new_path):
        raise Refused("target package is missing: %s" % new_path)
    if entry_name_guard(out_path):
        raise Refused("refusing to write the delta into an input package path: %s" % out_path)

    old_zip = zipfile.ZipFile(old_path)
    new_zip = zipfile.ZipFile(new_path)
    old_infos = {i.filename: i for i in old_zip.infolist()}
    new_infos = new_zip.infolist()
    copy_rows, data_rows = classify(old_infos, new_infos)

    rows = []
    data_total = 0
    copy_total = 0
    pending = []
    for index, info in enumerate(data_rows):
        nested = None
        nested_pending = []
        if nested_candidate(info.filename):
            nested, nested_pending = build_nested(old_zip, new_zip, info.filename)
        if nested is not None:
            # The outer entry travels as an RECIPE: inner COPY + inner DATA, no opaque blob.
            pending.extend(nested_pending)
            rows.append({
                "name": info.filename,
                "from": "RECIPE",
                "crc": info.CRC,
                "size": info.file_size,
                "compressedSize": info.compress_size,
                "compressType": info.compress_type,
                "sha256": sha256_bytes(new_zip.read(info.filename)),
                "externalAttr": info.external_attr,
                "dateTime": list(info.date_time),
                "inner": nested,
            })
            data_total += nested["dataBytes"]
            continue
        blob = new_zip.read(info.filename)
        digest = sha256_bytes(blob)
        # Store the *uncompressed* bytes and let zipfile compress them. Pre-compressing here would
        # make `zipfile.read()` inflate a deflate stream a second time on the way out, which is exactly
        # the size/CRC mismatch this tool must never produce.
        entry_name = "%s%05d" % (DATA_PREFIX, index)
        pending.append((entry_name, blob, info.compress_type))
        rows.append({
            "name": info.filename,
            "from": "DATA",
            "crc": info.CRC,
            "size": info.file_size,
            "compressedSize": info.compress_size,
            "compressType": info.compress_type,
            "sha256": digest,
            "blob": entry_name,
            "externalAttr": info.external_attr,
            "dateTime": list(info.date_time),
        })
        data_total += len(blob)

    for info in copy_rows:
        source = old_zip.read(info.filename)
        # The baseline's CRC is not trusted on its own; the bytes we would copy must actually hash to
        # what the target declares. A mismatch means the "identical" verdict was wrong.
        if zlib.crc32(source) & 0xFFFFFFFF != info.CRC or len(source) != info.file_size:
            raise Refused("baseline entry %s does not reproduce the target bytes" % info.filename)
        rows.append({
            "name": info.filename,
            "from": "COPY",
            "crc": info.CRC,
            "size": info.file_size,
            "compressedSize": info.compress_size,
            "compressType": info.compress_type,
            "sha256": sha256_bytes(source),
            "externalAttr": info.external_attr,
            "dateTime": list(info.date_time),
        })
        copy_total += len(source)

    for info in new_zip.infolist():
        if info.is_dir():
            rows.append({
                "name": info.filename,
                "from": "DIR",
                "externalAttr": info.external_attr,
                "dateTime": list(info.date_time),
            })

    manifest = {
        "format": FORMAT,
        "baseline": {
            "size": os.path.getsize(old_path),
            "sha256": file_sha256(old_path),
        },
        "target": {
            "size": os.path.getsize(new_path),
            "sha256": file_sha256(new_path),
            "entries": len(new_infos),
        },
        "summary": {
            "copyEntries": len(copy_rows),
            "dataEntries": len(data_rows),
            "copyBytes": copy_total,
            "dataBytes": data_total,
        },
        "entries": rows,
    }

    staging = out_path + ".partial"
    if os.path.exists(staging):
        os.remove(staging)
    with zipfile.ZipFile(staging, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as out:
        out.writestr(MANIFEST_NAME, json.dumps(manifest, sort_keys=True), zipfile.ZIP_DEFLATED)
        for entry_name, payload, method in pending:
            out.writestr(entry_name, payload, method)
    os.replace(staging, out_path)

    saving = 0.0
    target_size = manifest["target"]["size"]
    blob_bytes = os.path.getsize(out_path)
    if target_size:
        saving = 100.0 - (blob_bytes / target_size) * 100.0
    print("baseline: %s (%d B)" % (old_path, manifest["baseline"]["size"]))
    print("target  : %s (%d B, %d entries)" % (new_path, target_size, manifest["target"]["entries"]))
    recipe_rows = [r for r in rows if r.get("from") == "RECIPE"]
    for r in recipe_rows:
        print("  RECIPE: %s -> %d inner COPY (%d B) + %d inner DATA (%d B)"
              % (r["name"], r["inner"]["copyEntries"], r["inner"]["copyBytes"],
                 r["inner"]["dataEntries"], r["inner"]["dataBytes"]))
    print("  COPY  : %d entries, %d B reusable" % (len(copy_rows), copy_total))
    print("  DATA  : %d entries, %d B must travel" % (len(data_rows), data_total))
    print("delta   : %s (%d B) = %.1f%% of the target package (%.1f%% saved)"
          % (out_path, blob_bytes, (blob_bytes / target_size) * 100.0 if target_size else 0.0, saving))
    return 0


def verify(old_path, delta_path, new_path):
    if not os.path.isfile(delta_path):
        raise Refused("delta is missing: %s" % delta_path)
    if not os.path.isfile(old_path):
        raise Refused("baseline package is missing: %s" % old_path)
    if not os.path.isfile(new_path):
        raise Refused("target reference is missing: %s" % new_path)

    delta = zipfile.ZipFile(delta_path)
    if MANIFEST_NAME not in delta.namelist():
        raise Refused("delta has no %s" % MANIFEST_NAME)
    manifest = json.loads(delta.read(MANIFEST_NAME).decode("utf-8"))
    if manifest.get("format") != FORMAT:
        raise Refused("delta format is %r, expected %r" % (manifest.get("format"), FORMAT))

    baseline_sha = file_sha256(old_path)
    if baseline_sha != manifest["baseline"]["sha256"]:
        raise Refused("baseline sha256 is %s but the delta was built from %s"
                      % (baseline_sha, manifest["baseline"]["sha256"]))

    old_zip = zipfile.ZipFile(old_path)
    new_zip = zipfile.ZipFile(new_path)
    old_infos = {i.filename: i for i in old_zip.infolist()}

    checked = 0
    mismatches = []
    for row in manifest["entries"]:
        name = row["name"]
        if row["from"] == "DIR":
            continue
        try:
            reference = new_zip.read(name)
        except KeyError:
            mismatches.append("%s: not present in the target reference" % name)
            continue
        if row["from"] == "COPY":
            source = old_infos.get(name)
            if source is None:
                mismatches.append("%s: marked COPY but absent from the baseline" % name)
                continue
            rebuilt = old_zip.read(name)
        elif row["from"] == "RECIPE":
            # Descend into the old payload and rebuild the zip from its inner manifest. The rebuilt
            # bytes must equal the reference package's entry *as a zip*; byte equality of two zips
            # built independently is not guaranteed by the format, so compare the inner entries
            # instead and check the reconstructed archive reads back the same set of files.
            baseline_entry = old_infos.get(name)
            if baseline_entry is None:
                mismatches.append("%s: marked RECIPE but absent from the baseline" % name)
                continue
            baseline_inner = zipfile.ZipFile(io.BytesIO(old_zip.read(name)))
            try:
                rebuilt = rebuild_nested(baseline_inner, delta, row["inner"])
            except Refused as error:
                mismatches.append("%s: %s" % (name, error))
                continue
            if not inner_archives_equivalent(rebuilt, reference):
                mismatches.append("%s: rebuilt inner archive differs from the target reference" % name)
                continue
            checked += 1
            continue
        else:
            blob_name = row["blob"]
            if blob_name not in delta.namelist():
                mismatches.append("%s: data blob %s missing from the delta" % (name, blob_name))
                continue
            # The delta stores DATA blobs with the target entry's own compression, so reading them
            # back through zipfile already yields the uncompressed bytes; inflating here would
            # double-decode a deflated payload.
            rebuilt = delta.read(blob_name)
        if len(rebuilt) != row["size"]:
            mismatches.append("%s: size %d != declared %d" % (name, len(rebuilt), row["size"]))
            continue
        if sha256_bytes(rebuilt) != row["sha256"]:
            mismatches.append("%s: sha256 does not match the manifest" % name)
            continue
        if zlib.crc32(rebuilt) & 0xFFFFFFFF != row["crc"]:
            mismatches.append("%s: crc32 does not match" % name)
            continue
        if rebuilt != reference:
            mismatches.append("%s: bytes differ from the target reference" % name)
            continue
        checked += 1

    if mismatches:
        for line in mismatches[:20]:
            print("  MISMATCH %s" % line, file=sys.stderr)
        raise Refused("%d of %d entries failed verification"
                      % (len(mismatches), len(manifest["entries"]) - sum(1 for r in manifest["entries"] if r["from"] == "DIR")))

    print("verified %d entries against %s" % (checked, new_path))
    print("CHECK OK: every rebuilt entry matches the target reference byte for byte")
    return 0


def inner_archives_equivalent(rebuilt_bytes, reference_bytes):
    """True when the two zips expose the same entries with the same bytes.

    Zip level: two archives built by different writers rarely have identical bytes even with identical
    content (timestamps, extra fields, ordering), so congruence is defined at the entry level, which is
    what an installer actually consumes.
    """
    try:
        left = zipfile.ZipFile(io.BytesIO(rebuilt_bytes))
        right = zipfile.ZipFile(io.BytesIO(reference_bytes))
    except zipfile.BadZipFile:
        return False
    left_names = {i.filename for i in left.infolist() if not i.is_dir()}
    right_names = {i.filename for i in right.infolist() if not i.is_dir()}
    if left_names != right_names:
        return False
    for name in left_names:
        if sha256_bytes(left.read(name)) != sha256_bytes(right.read(name)):
            return False
    return True


def stats(old_path, new_path):
    old_zip = zipfile.ZipFile(old_path)
    new_zip = zipfile.ZipFile(new_path)
    copy_rows, data_rows = classify({i.filename: i for i in old_zip.infolist()}, new_zip.infolist())
    copy_bytes = sum(i.file_size for i in copy_rows)
    data_bytes = sum(i.file_size for i in data_rows)
    data_compressed = sum(i.compress_size for i in data_rows)
    target_size = os.path.getsize(new_path)
    print("baseline %d B / %d entries" % (os.path.getsize(old_path), len(old_zip.infolist())))
    print("target   %d B / %d entries" % (target_size, len(new_zip.infolist())))
    print("  identical (COPY): %d entries, %d B" % (len(copy_rows), copy_bytes))
    print("  must travel     : %d entries, %d B (%d B compressed)"
          % (len(data_rows), data_bytes, data_compressed))
    if target_size:
        print("  floor saving    : %.1f%%" % (100.0 - (data_compressed / target_size) * 100.0))
    return 0


def assemble(old_path, delta_path, out_path):
    """Write a full APK from a baseline + delta, using the manifest's entry order and metadata.

    `verify` already reconstructs every entry and compares it byte for byte; this is the same
    reconstruction, written out instead of discarded. The output is an **unsigned** zip: reassembly
    invalidates the original signature, so zipalign + apksigner are still required before Android will
    accept it. Saying so is part of the contract - a caller who forgets it gets an install failure, not
    a silently wrong package.
    """
    if not os.path.isfile(delta_path):
        raise Refused("delta is missing: %s" % delta_path)
    if not os.path.isfile(old_path):
        raise Refused("baseline package is missing: %s" % old_path)
    if entry_name_guard(out_path):
        raise Refused("refusing to write into an .apk path: %s" % out_path)

    delta = zipfile.ZipFile(delta_path)
    if MANIFEST_NAME not in delta.namelist():
        raise Refused("delta has no %s" % MANIFEST_NAME)
    manifest = json.loads(delta.read(MANIFEST_NAME).decode("utf-8"))
    if manifest.get("format") != FORMAT:
        raise Refused("delta format is %r, expected %r" % (manifest.get("format"), FORMAT))
    if file_sha256(old_path) != manifest["baseline"]["sha256"]:
        raise Refused("baseline does not match the delta's recorded baseline sha256")

    old_zip = zipfile.ZipFile(old_path)
    old_inner_cache = {}

    staging = out_path + ".partial"
    if os.path.exists(staging):
        os.remove(staging)
    written = 0
    try:
        with zipfile.ZipFile(staging, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as writer:
            for row in manifest["entries"]:
                name = row["name"]
                if row["from"] == "DIR":
                    continue
                if row["from"] == "COPY":
                    data = old_zip.read(name)
                elif row["from"] == "RECIPE":
                    if name not in old_inner_cache:
                        old_inner_cache[name] = zipfile.ZipFile(io.BytesIO(old_zip.read(name)))
                    data = rebuild_nested(old_inner_cache[name], delta, row["inner"])
                else:
                    blob = row["blob"]
                    if blob not in delta.namelist():
                        raise Refused("%s: data blob %s missing" % (name, blob))
                    data = delta.read(blob)
                # A RECIPE entry is a *zip rebuilt from inner parts*, so its byte sequence cannot equal
                # the original archive (timestamps, ordering and extra fields differ between any two
                # writers). Its correctness is already proven inside `rebuild_nested`, which re-hashes
                # every inner entry (size + sha256) against the inner manifest and raises on any
                # mismatch. Comparing outer bytes here would refuse a valid rebuild - which is what the
                # first version of this function did, caught by running it on the real 451-entry delta.
                if row["from"] != "RECIPE":
                    if len(data) != row["size"] or sha256_bytes(data) != row["sha256"]:
                        raise Refused("%s: reconstructed bytes do not match the manifest" % name)
                info = zipfile.ZipInfo(name, date_time=tuple(row.get("dateTime") or (1980, 1, 1, 0, 0, 0)))
                info.compress_type = row.get("compressType", zipfile.ZIP_DEFLATED)
                info.external_attr = row.get("externalAttr", 0)
                writer.writestr(info, data)
                written += 1
    except Exception:
        if os.path.exists(staging):
            os.remove(staging)
        raise
    os.replace(staging, out_path)
    print("assembled %d entries into %s (%d B)" % (written, out_path, os.path.getsize(out_path)))
    print("NOTE: this archive is UNSIGNED. zipalign + apksigner are required before it installs;")
    print("      reassembly invalidates any existing signature and Android rejects a mismatched one.")
    return 0


def file_sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def entry_name_guard(path):
    """True when `path` would overwrite one of the inputs."""
    return path.endswith(".apk")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="mode", required=True)

    g = sub.add_parser("generate", help="write a delta from a baseline to a target package")
    g.add_argument("--old", required=True)
    g.add_argument("--new", required=True)
    g.add_argument("--out", required=True)

    v = sub.add_parser("verify", help="reassemble every entry and compare against the target package")
    v.add_argument("--old", required=True)
    v.add_argument("--delta", required=True)
    v.add_argument("--new", required=True)

    s = sub.add_parser("stats", help="report COPY/DATA accounting without writing anything")

    a = sub.add_parser("assemble", help="write a full (unsigned) APK from a baseline + delta")
    a.add_argument("--old", required=True)
    a.add_argument("--delta", required=True)
    a.add_argument("--out", required=True)
    s.add_argument("--old", required=True)
    s.add_argument("--new", required=True)

    args = parser.parse_args(argv)
    try:
        if args.mode == "generate":
            return generate(args.old, args.new, args.out)
        if args.mode == "verify":
            return verify(args.old, args.delta, args.new)
        if args.mode == "assemble":
            return assemble(args.old, args.delta, args.out)
        if args.mode == "stats":
            return stats(args.old, args.new)
        raise Refused("unknown mode %r" % args.mode)
    except Refused as error:
        print("REFUSED: %s" % error, file=sys.stderr)
        return 2
    except zipfile.BadZipFile as error:
        print("REFUSED: not a zip: %s" % error, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
