#!/usr/bin/env python3
"""Repair the malformed web-frontend index.html inside the packaged DSH payload.

The 0.2.2-era packaged payload shipped a SPA shell whose `<body>` ended with an orphan
fragment (`  </bile.js"></script>`) left behind by a truncated injection step. The document
was invalid HTML and could not serve as a webserver tap target. The 0.3.0-rc.2 payload is
built from the official npm closure plus the viewport patch and ships a clean 892-byte shell,
so `--check` on that generation reports "already conforms" (the accepted size range starts
below the legacy 900-byte lower bound to keep both generations valid).

This script removes exactly that orphan line and nothing else:

  * the repair is a pure single-line deletion, so every other byte of index.html is kept;
  * the archive is rewritten surgically, not repacked: the target entry is re-deflated,
    every other entry keeps its original compressed bytes, CRC, order and metadata, and
    only the central-directory offsets that must shift are patched;
  * the write is atomic: a temporary file is created in the same directory, the entry
    count and every CRC are re-verified on it, and only then is os.replace used;
  * a full recompress (which rewrites every entry's bytes) is refused by default and
    requires an explicit --allow-full-rewrite.

The payload's mobile.css/mobile.js are intentionally NOT referenced from this shell:
MCA injects them through the official webserver index tap instead of editing HTML.

Modes (at most one; dry-run is the default and nothing is written without --apply):
  (default)  dry-run: report what would change and exit 0
  --check    read-only drift report; exits 1 when the payload still needs the repair
  --apply    write the repaired payload.zip

Exit codes: 0 success or no drift, 1 drift found by --check, 2 refused or failed.
"""

import argparse
import binascii
import hashlib
import os
import struct
import sys
import zipfile
import zlib
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
PAYLOAD_REL = "core/dsh-runtime/src/main/assets/dsh/payload.zip"
DEFAULT_ZIP = REPO_ROOT / "core" / "dsh-runtime" / "src" / "main" / "assets" / "dsh" / "payload.zip"

TARGET_ENTRY = "dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/index.html"
FRAGMENT_LINE = b'</bile.js"></script>'
MOBILE_MARKER = b"mobile.js"
# 0.2.2-era shell was ~1046 B (malformed); the 0.3.0-rc.2 shell is 892 B (clean, viewport patched).
MIN_BYTES = 700
MAX_BYTES = 2000

LOCAL_SIG = b"PK\x03\x04"
CENTRAL_SIG = b"PK\x01\x02"
EOCD_SIG = b"PK\x05\x06"

# Local file header and central directory record layouts (ZIP APPNOTE 4.3.7 / 4.3.12).
LOCAL_FIXED = struct.Struct("<4sHHHHHIIIHH")
CENTRAL_FIXED = struct.Struct("<4sHHHHHHIIIHHHHHII")

LOCAL_CRC_OFF = 14        # local header: crc32, compressed size, uncompressed size
CENTRAL_CRC_OFF = 16      # central record: crc32, compressed size, uncompressed size
CENTRAL_LOCAL_OFF = 42    # central record: relative offset of the local header
EOCD_CD_SIZE_OFF = 12     # end record: size of the central directory
EOCD_CD_OFFSET_OFF = 16   # end record: offset of the central directory
CHUNK = 1024 * 1024


class Refused(Exception):
    """A condition that forbids continuing, reported without a traceback."""


class SurgicalUnavailable(Refused):
    """The archive layout cannot be spliced byte-for-byte; a full repack would be needed."""


def human_size(value):
    return "{:,}".format(value)


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(CHUNK), b""):
            digest.update(chunk)
    return digest.hexdigest()


def short_sha(value):
    return "-" if not value else value[:8]


def repo_relative(path):
    try:
        return os.path.relpath(str(path), str(REPO_ROOT)).replace(os.sep, "/")
    except ValueError:
        return str(path)


# --------------------------------------------------------------------------- zip layout


class Record(object):
    """One central-directory record plus the local header metadata it points at."""

    __slots__ = ("name", "flags", "method", "date_time", "crc", "csize", "usize",
                 "nlen", "elen", "clen", "local_off", "external_attr", "internal_attr",
                 "version_needed", "version_made", "local_name_len", "local_extra_len",
                 "extra", "comment", "has_data_descriptor", "cent_off")

    def __init__(self, **fields):
        for key, value in fields.items():
            setattr(self, key, value)

    @property
    def data_offset(self):
        return self.local_off + LOCAL_FIXED.size + self.local_name_len + self.local_extra_len

    @property
    def entry_end(self):
        return self.data_offset + self.csize

    @property
    def text_name(self):
        return self.name.decode("utf-8", "replace")


class Layout(object):
    __slots__ = ("file_size", "cd_offset", "cd_size", "cd_count", "eocd_offset",
                 "eocd_bytes", "cd_bytes", "records", "blockers")

    def __init__(self, **fields):
        for key, value in fields.items():
            setattr(self, key, value)

    @property
    def names(self):
        """Raw central-directory name bytes, in archive order."""
        return [item.name for item in self.records]

    @property
    def text_names(self):
        """Entry names as the stdlib zip reader reports them, in archive order."""
        return [item.text_name for item in self.records]


def read_layout(path):
    """Parse the archive read-only and validate the invariants this script relies on.

    Refused is raised only for data that cannot be trusted or interpreted at all. Facts that
    merely block the byte-preserving splice are collected in `layout.blockers`, so that --check
    and the dry-run still report drift; only the writing path turns them into a refusal.
    """
    file_size = os.path.getsize(path)
    with open(path, "rb") as handle:
        window = min(file_size, 22 + 0xFFFF)
        handle.seek(file_size - window)
        tail = handle.read(window)
        position = tail.rfind(EOCD_SIG)
        while position >= 0:
            if len(tail) - position >= 22:
                comment_len = struct.unpack_from("<H", tail, position + 20)[0]
                if position + 22 + comment_len == len(tail):
                    break
            position = tail.rfind(EOCD_SIG, 0, position)
        if position < 0:
            raise Refused("not a zip archive: end-of-central-directory record not found")
        eocd_offset = file_size - window + position
        eocd_bytes = tail[position:]
        (disk, cd_disk, count_disk, count_total, cd_size, cd_offset,
         _comment_len) = struct.unpack_from("<HHHHIIH", eocd_bytes, 4)
        if (disk, cd_disk, count_disk) != (0, 0, count_total):
            raise Refused("multi-disk archives are not supported")
        if cd_offset + cd_size != eocd_offset:
            raise Refused("central directory is not immediately followed by its end record")
        if 0xFFFF in (count_disk, count_total) or 0xFFFFFFFF in (cd_size, cd_offset):
            raise Refused("ZIP64 archives are not supported by this repair")

        handle.seek(cd_offset)
        cd_bytes = handle.read(cd_size)
        if len(cd_bytes) != cd_size:
            raise Refused("central directory is truncated")

        records = []
        blockers = []
        cursor = 0
        for index in range(count_total):
            if cd_bytes[cursor:cursor + 4] != CENTRAL_SIG:
                raise Refused("central directory record %d has a bad signature" % (index + 1))
            (_sig, version_made, version_needed, flags, method, mtime, mdate, crc, csize,
             usize, nlen, elen, clen, _disk_start, internal_attr, external_attr,
             local_off) = CENTRAL_FIXED.unpack_from(cd_bytes, cursor)
            cent_off = cursor
            name_at = cursor + CENTRAL_FIXED.size
            name = cd_bytes[name_at:name_at + nlen]
            extra = cd_bytes[name_at + nlen:name_at + nlen + elen]
            comment = cd_bytes[name_at + nlen + elen:name_at + nlen + elen + clen]
            if len(name) != nlen or len(extra) != elen or len(comment) != clen:
                raise Refused("central directory record %r is truncated" % name)
            cursor = name_at + nlen + elen + clen
            if local_off + LOCAL_FIXED.size > cd_offset:
                raise Refused("entry %r points past the local file area" % name)
            handle.seek(local_off)
            local = handle.read(LOCAL_FIXED.size)
            if len(local) != LOCAL_FIXED.size or local[:4] != LOCAL_SIG:
                raise Refused("entry %r has no local file header" % name)
            (_lsig, _l_needed, l_flags, l_method, _l_mtime, _l_mdate, l_crc, l_csize,
             l_usize, l_nlen, l_elen) = LOCAL_FIXED.unpack(local)
            local_name = handle.read(l_nlen)
            if local_name != name:
                raise Refused("entry %r has a mismatched local file name" % name)
            if (l_method, l_flags) != (method, flags):
                raise Refused("entry %r has inconsistent local/central metadata" % name)
            if flags & 0x0001:
                raise Refused("entry %r is encrypted" % name)
            has_descriptor = bool(flags & 0x0008)
            if has_descriptor:
                blockers.append("entry %r uses a trailing data descriptor"
                                % name.decode("utf-8", "replace"))
            elif (l_crc, l_csize, l_usize) != (crc, csize, usize):
                raise Refused("entry %r has inconsistent local/central sizes" % name)
            records.append(Record(
                name=name, flags=flags, method=method, date_time=(mdate, mtime), crc=crc,
                csize=csize, usize=usize, nlen=nlen, elen=elen, clen=clen,
                local_off=local_off, external_attr=external_attr,
                internal_attr=internal_attr, version_needed=version_needed,
                version_made=version_made, local_name_len=l_nlen,
                local_extra_len=l_elen, extra=extra, comment=comment,
                has_data_descriptor=has_descriptor, cent_off=cent_off))
        if cursor != cd_size:
            raise Refused("central directory has trailing bytes after the last record")

        end_expectation = 0
        for item in sorted(records, key=lambda record: record.local_off):
            if item.local_off != end_expectation:
                blockers.append("local entries are not contiguous before %r" % item.text_name)
            if item.entry_end > cd_offset:
                raise Refused("entry %r overlaps the central directory" % item.name)
            end_expectation = item.entry_end
        if end_expectation != cd_offset:
            blockers.append("local file area ends at %d but the central directory starts at %d"
                            % (end_expectation, cd_offset))

    return Layout(file_size=file_size, cd_offset=cd_offset, cd_size=cd_size,
                  cd_count=count_total, eocd_offset=eocd_offset, eocd_bytes=eocd_bytes,
                  cd_bytes=cd_bytes, records=records, blockers=blockers)


def copy_range(source, target, start, length):
    """Copy `length` bytes from `start` in `source` to the current position of `target`."""
    source.seek(start)
    remaining = length
    while remaining > 0:
        block = source.read(min(CHUNK, remaining))
        if not block:
            raise Refused("unexpected end of archive at byte %d" % (start + length - remaining))
        target.write(block)
        remaining -= len(block)


def compare_ranges(left_path, left_start, right_path, right_start, length, label):
    """Stream-compare two byte ranges; raise Refused on any difference."""
    with open(left_path, "rb") as left, open(right_path, "rb") as right:
        left.seek(left_start)
        right.seek(right_start)
        remaining = length
        offset = 0
        while remaining > 0:
            take = min(CHUNK, remaining)
            a = left.read(take)
            b = right.read(take)
            if len(a) != take or len(b) != take:
                raise Refused("%s: a byte range is truncated (length %d)" % (label, length))
            if a != b:
                for index in range(take):
                    if a[index] != b[index]:
                        raise Refused("%s: byte difference at archive offset %d"
                                      % (label, left_start + offset + index))
            offset += take
            remaining -= take


# ---------------------------------------------------------------------- index.html repair


def repair_content(data):
    """Delete exactly the orphan fragment line; return (new_bytes, [(line_number, line)])."""
    lines = data.split(b"\n")
    kept = []
    removed = []
    for number, line in enumerate(lines, start=1):
        if b"bile.js" in line:
            removed.append((number, line))
        else:
            kept.append(line)
    if len(removed) != 1:
        raise Refused("expected exactly one orphan fragment line containing 'bile.js', found %d; "
                      "refusing to guess which one is broken" % len(removed))
    number, fragment = removed[0]
    if fragment.strip() != FRAGMENT_LINE:
        raise Refused("line %d is not the known truncated fragment (%r); "
                      "refusing to rewrite an unknown shell"
                      % (number, fragment.strip()[:80].decode("latin-1")))
    parts = data.split(b"\n")
    del parts[number - 1]
    candidate = b"\n".join(parts)
    if candidate != b"\n".join(kept):
        raise Refused("internal error: the repair is not a pure single-line deletion")
    return candidate, removed


def validate_index(data):
    """Return human-readable structural problems for a candidate document."""
    problems = []
    text = data.decode("utf-8", "replace")
    body_open = text.count("<body>")
    body_close = text.count("</body>")
    if body_open != 1:
        problems.append("expected exactly one <body>, found %d" % body_open)
    if body_close != 1:
        problems.append("expected exactly one </body>, found %d" % body_close)
    if body_open == 1 and body_close == 1 and text.find("</body>") < text.find("<body>"):
        problems.append("</body> appears before <body>")
    if not text.rstrip().endswith("</html>"):
        problems.append("document does not end with </html>")
    if b"bile.js" in data:
        problems.append("orphan 'bile.js' fragment is still present")
    if MOBILE_MARKER in data:
        problems.append("document references mobile.js; it is injected by the webserver index tap")
    if not MIN_BYTES <= len(data) <= MAX_BYTES:
        problems.append("size %d bytes is outside the accepted %d..%d range"
                        % (len(data), MIN_BYTES, MAX_BYTES))
    return problems


def describe_index(data, label):
    text = data.decode("utf-8", "replace")
    print("  %-6s %s bytes  sha256=%s" % (label, human_size(len(data)),
                                         short_sha(hashlib.sha256(data).hexdigest())))
    print("         <body> x%d   </body> x%d   ends with </html>: %s   'bile.js': %s   "
          "size %d..%d: %s"
          % (text.count("<body>"), text.count("</body>"),
             "yes" if text.rstrip().endswith("</html>") else "NO",
             "present" if b"bile.js" in data else "absent", MIN_BYTES, MAX_BYTES,
             "yes" if MIN_BYTES <= len(data) <= MAX_BYTES else "NO"))


# ------------------------------------------------------------------------- archive writers


class Plan(object):
    """The exact byte changes a repair implies, computed once and verified after the write."""

    __slots__ = ("compressed", "crc", "delta", "central", "eocd", "usize")

    def __init__(self, **fields):
        for key, value in fields.items():
            setattr(self, key, value)


def plan_surgical(layout, record, new_content):
    """Compute the new deflate stream and the patched directory/end-record bytes."""
    if layout.blockers:
        raise SurgicalUnavailable("; ".join(layout.blockers[:3]))
    if record.method != 8:
        raise SurgicalUnavailable("target entry uses compression method %d; only deflate entries "
                                  "are spliced" % record.method)
    if record.has_data_descriptor:
        raise SurgicalUnavailable("target entry uses a trailing data descriptor")
    compressor = zlib.compressobj(9, zlib.DEFLATED, -15)
    compressed = compressor.compress(new_content) + compressor.flush()
    if zlib.decompress(compressed, -15) != new_content:
        raise Refused("internal error: the new deflate stream does not round-trip")
    crc = binascii.crc32(new_content) & 0xFFFFFFFF
    delta = len(compressed) - record.csize

    central = bytearray(layout.cd_bytes)
    for item in layout.records:
        if item is record:
            struct.pack_into("<III", central, item.cent_off + CENTRAL_CRC_OFF,
                             crc, len(compressed), len(new_content))
        elif item.local_off > record.local_off:
            struct.pack_into("<I", central, item.cent_off + CENTRAL_LOCAL_OFF,
                             item.local_off + delta)
    eocd = bytearray(layout.eocd_bytes)
    struct.pack_into("<I", eocd, EOCD_CD_OFFSET_OFF, layout.cd_offset + delta)
    return Plan(compressed=compressed, crc=crc, delta=delta,
                central=bytes(central), eocd=bytes(eocd), usize=len(new_content))


def write_surgical(source_path, target_path, layout, record, plan):
    """Splice the planned bytes into a fresh archive; no other entry's data is rewritten."""
    with open(source_path, "rb") as source, open(target_path, "wb") as target:
        copy_range(source, target, 0, record.data_offset)
        target.write(plan.compressed)
        copy_range(source, target, record.entry_end, layout.cd_offset - record.entry_end)
        target.write(plan.central)
        target.write(plan.eocd)
        target.seek(record.local_off + LOCAL_CRC_OFF)
        target.write(struct.pack("<III", plan.crc, len(plan.compressed), plan.usize))
        target.flush()
        os.fsync(target.fileno())
        written = target.seek(0, os.SEEK_END)
    if written != layout.file_size + plan.delta:
        raise Refused("internal error: wrote %d bytes, expected %d"
                      % (written, layout.file_size + plan.delta))


def write_full_rewrite(source_path, target_path, entry_name, new_content):
    """Fallback: repack every entry. Every entry's bytes change, so this is never automatic."""
    with zipfile.ZipFile(source_path) as source, \
            zipfile.ZipFile(target_path, "w", allowZip64=True) as target:
        for info in source.infolist():
            payload = new_content if info.filename == entry_name else source.read(info)
            copied = zipfile.ZipInfo(info.filename, info.date_time)
            copied.compress_type = info.compress_type
            copied.external_attr = info.external_attr
            copied.internal_attr = info.internal_attr
            copied.create_system = info.create_system
            copied.comment = info.comment
            copied.extra = info.extra
            target.writestr(copied, payload)


# ----------------------------------------------------------------------------- verification


def verify_surgical(candidate_path, source_path, original, recorded, plan, new_content):
    """Prove the candidate differs from the source only in the planned bytes."""
    written = read_layout(candidate_path)
    if written.blockers:
        raise Refused("candidate archive is not a clean, contiguous zip: %s"
                      % "; ".join(written.blockers[:3]))
    if written.names != original.names:
        raise Refused("entry list changed: %d entries before, %d after"
                      % (len(original.names), len(written.names)))
    if written.cd_count != original.cd_count:
        raise Refused("central directory count changed: %d -> %d"
                      % (original.cd_count, written.cd_count))

    for before, after in zip(original.records, written.records):
        if before.name == recorded.name:
            if (after.crc, after.csize, after.usize) != (plan.crc, len(plan.compressed), plan.usize):
                raise Refused("the repaired entry did not get the planned sizes/CRC")
            continue
        if (before.crc, before.csize, before.usize) != (after.crc, after.csize, after.usize):
            raise Refused("entry %r changed its content metadata" % before.text_name)
        if (before.method, before.date_time, before.flags) != \
                (after.method, after.date_time, after.flags):
            raise Refused("entry %r changed its method, timestamp or flags" % before.text_name)
        if before.external_attr != after.external_attr or before.extra != after.extra:
            raise Refused("entry %r changed its attributes or extra field" % before.text_name)
        expected = before.local_off + (plan.delta if before.local_off > recorded.local_off else 0)
        if after.local_off != expected:
            raise Refused("entry %r local header offset %d != expected %d"
                          % (before.text_name, after.local_off, expected))

    if written.cd_offset != original.cd_offset + plan.delta:
        raise Refused("central directory offset %d != expected %d"
                      % (written.cd_offset, original.cd_offset + plan.delta))

    # Byte-level proof: the untouched prefix, the untouched local area after the entry, and the
    # patched central directory / end record must all be exactly what the plan says.
    compare_ranges(source_path, 0, candidate_path, 0, recorded.local_off,
                   "local headers and data before the repaired entry")
    compare_ranges(source_path, recorded.entry_end, candidate_path,
                   recorded.data_offset + len(plan.compressed),
                   original.cd_offset - recorded.entry_end,
                   "local data after the repaired entry")
    central_at = original.cd_offset + plan.delta
    with open(candidate_path, "rb") as candidate:
        candidate.seek(central_at)
        actual_central = candidate.read(original.cd_size)
        actual_eocd = candidate.read(len(original.eocd_bytes))
    if actual_central != plan.central:
        raise Refused("the written central directory is not the planned one")
    if actual_eocd != plan.eocd:
        raise Refused("the written end-of-central-directory record is not the planned one")


def verify_by_reading(path, expected_name, new_content, expected_names):
    """Re-read the archive through the stdlib reader: entry list and every CRC must be valid."""
    with zipfile.ZipFile(path) as archive:
        if archive.namelist() != expected_names:
            raise Refused("a zip reader sees a different entry list than the central directory")
        if archive.read(expected_name) != new_content:
            raise Refused("the repaired entry does not read back as the validated document")
        bad = archive.testzip()
        if bad is not None:
            raise Refused("CRC verification failed for entry %r" % bad)


def verify_entry_list(path, layout):
    """Prove the rewritten archive kept the entry set and order of the source."""
    written = read_layout(path)
    if len(written.records) != layout.cd_count:
        raise Refused("entry count changed: %d -> %d" % (layout.cd_count, len(written.records)))
    if written.text_names != layout.text_names:
        index = next(index for index, pair in enumerate(zip(layout.text_names, written.text_names))
                     if pair[0] != pair[1])
        raise Refused("entry order changed at index %d: %r -> %r"
                      % (index, layout.text_names[index], written.text_names[index]))


# ------------------------------------------------------------------------------------- main


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="fix-payload-index.py",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        description=(
            "Repair the malformed DSH payload web-frontend index.html.\n\n"
            "The packaged index.html ends with an orphan fragment line\n"
            "    `  </bile.js>\"></script>`\n"
            "left behind by a truncated injection step. The script deletes exactly that line, so\n"
            "the document becomes a valid SPA shell: `<div id=\"root\"></div>` is followed directly\n"
            "by `</body>` and `</html>`.\n\n"
            "No <script src> is added for mobile.js; those assets are injected by the official\n"
            "webserver index tap instead of being hardcoded into the shell."),
        epilog=(
            "examples:\n"
            "  python scripts/dsh/fix-payload-index.py            # dry-run, writes nothing\n"
            "  python scripts/dsh/fix-payload-index.py --check    # exit 1 while the payload is broken\n"
            "  python scripts/dsh/fix-payload-index.py --apply    # atomic repair of payload.zip\n\n"
            "The archive is spliced, not repacked: every other entry keeps its original compressed\n"
            "bytes, CRC, order and metadata. --allow-full-rewrite opts into a repack of all entries\n"
            "(their bytes then change) only when the layout cannot be spliced safely."))
    parser.add_argument("--zip", metavar="PATH", default=str(DEFAULT_ZIP),
                        help="payload archive to repair (default: %s)" % PAYLOAD_REL)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true",
                      help="read-only drift report; exit code 1 when the repair is still needed")
    mode.add_argument("--apply", action="store_true",
                      help="write the repaired archive (atomic temp file, then os.replace)")
    parser.add_argument("--allow-full-rewrite", action="store_true",
                        help="permit a full repack when a byte-preserving splice is impossible "
                             "(every entry is recompressed, so lock and manifest hashes change)")
    parser.add_argument("--keep-temp", action="store_true",
                        help="keep the temporary archive next to the payload for inspection")
    args = parser.parse_args(argv)

    zip_path = Path(args.zip).expanduser().resolve()
    if not zip_path.is_file():
        print("error: payload archive not found: %s" % zip_path, file=sys.stderr)
        return 2
    scratch_path = zip_path.with_name(zip_path.name + ".%d.tmp" % os.getpid())
    shown = repo_relative(zip_path)

    try:
        print("payload: %s" % shown)
        print("  %s bytes  sha256=%s"
              % (human_size(os.path.getsize(zip_path)), sha256_file(zip_path)))

        layout = read_layout(zip_path)
        record = next((item for item in layout.records if item.name == TARGET_ENTRY.encode()), None)
        if record is None:
            raise Refused("payload has no entry named %r" % TARGET_ENTRY)
        print("  %d entries; target entry is entry %d, %s bytes, method %d, stored at offset %s"
              % (layout.cd_count, layout.names.index(record.name) + 1,
                 human_size(record.usize), record.method, human_size(record.local_off)))
        for blocker in layout.blockers[:3]:
            print("  note: %s (byte-preserving splice unavailable)" % blocker)

        with zipfile.ZipFile(zip_path) as archive:
            current = archive.read(TARGET_ENTRY)

        print("index: %s" % TARGET_ENTRY)
        describe_index(current, "before")
        existing = validate_index(current)
        if not existing:
            print("  result: already conforms; nothing to do")
            if args.check:
                print("CHECK OK: payload index already conforms")
            return 0
        for problem in existing:
            print("  drift: %s" % problem)

        candidate, removed = repair_content(current)
        describe_index(candidate, "after")
        for number, line in removed:
            print("  remove line %d: %r" % (number, line.decode("latin-1")))
        candidate_problems = validate_index(candidate)
        if candidate_problems:
            raise Refused("the repaired document failed validation: "
                          + "; ".join(candidate_problems))
        print("  planned: delete the orphan fragment line only; no <script> is added for mobile.js")

        if args.check:
            print("CHECK FAILED: payload index needs the repair (run again with --apply)")
            return 1
        if not args.apply:
            print("DRY-RUN: nothing written; re-run with --apply to repair %s" % shown)
            return 0

        try:
            plan = plan_surgical(layout, record, candidate)
        except SurgicalUnavailable as reason:
            if not args.allow_full_rewrite:
                raise Refused("%s\nrefusing to repack every entry without --allow-full-rewrite"
                              % reason)
            print("  WARNING: all %d entries will be recompressed; every entry's bytes change"
                  % layout.cd_count)
            write_full_rewrite(zip_path, scratch_path, TARGET_ENTRY, candidate)
            verify_by_reading(scratch_path, TARGET_ENTRY, candidate, layout.text_names)
            verify_entry_list(scratch_path, layout)
            strategy = "full rewrite (--allow-full-rewrite)"
        else:
            write_surgical(zip_path, scratch_path, layout, record, plan)
            verify_surgical(scratch_path, zip_path, layout, record, plan, candidate)
            verify_by_reading(scratch_path, TARGET_ENTRY, candidate, layout.text_names)
            strategy = "surgical byte-preserving splice"

        print("  verified: %d entries, all CRCs valid, %s"
              % (layout.cd_count,
                 "every other entry byte-identical" if not strategy.startswith("full")
                 else "every entry re-read and CRC-checked"))
        os.replace(str(scratch_path), str(zip_path))
        print("  strategy: %s" % strategy)
        print("  written: %s bytes  sha256=%s"
              % (human_size(os.path.getsize(zip_path)), sha256_file(zip_path)))
        print("APPLIED: payload index repaired; run scripts/dsh/relock-payload.py --apply next")
        return 0
    except Refused as refusal:
        print("REFUSED: %s" % refusal, file=sys.stderr)
        return 2
    finally:
        keep = bool(args.apply and args.keep_temp)
        if scratch_path.exists() and not keep:
            try:
                scratch_path.unlink()
            except OSError:
                pass


if __name__ == "__main__":
    sys.exit(main())
