#!/usr/bin/env python3
"""Recompute the DSH payload lock and runtime manifest from the payload archive itself.

`scripts/dsh/payload-lock.json` is the committed pin that `scripts/dsh/stage.ps1` verifies, and
`core/dsh-runtime/src/main/assets/dsh/MANIFEST.json` is the contract the Android installer checks
before it extracts and launches Node. Both were written from a payload that has since drifted, so
they now describe bytes that no longer exist.

This script derives every value from the archive's real contents:

  * payloadSize / payloadSha256: the archive file itself;
  * criticalFiles: entry size + sha256 for the pinned paths (the path set is kept, so a
    vanished critical file fails the run instead of being silently dropped);
  * executables: only entries that really exist in the archive are pinned. The current lock pins
    four payloadEntry paths that are absent from this payload (bin/git, both git-remote helpers and
    python/bin/python3.14); they are removed rather than given invented hashes. The jniLibsPath
    and role of every surviving entry are kept from the existing lock, so the jniLibs mapping is
    preserved rather than re-derived;
  * fileCount: the number of file entries in the archive.

MANIFEST.json gets archive.size, archive.sha256, criticalFiles, node size/digest and fileCount. Its payloadVersion,
kernelEntry, runtimeLibraryDir, source and licenses are left exactly as they are. No
absolute local path is ever written.

Modes (at most one; dry-run is the default and nothing is written without --apply):
  (default)  dry-run: report the values to write and the drift being corrected
  --check    read-only drift report; exits 1 when a lock value does not match the payload
  --apply    rewrite payload-lock.json and MANIFEST.json

Exit codes: 0 success or no drift, 1 drift found by --check, 2 refused or failed.
"""

import argparse
import datetime
import hashlib
import json
import os
import sys
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
PAYLOAD_REL = "core/dsh-runtime/src/main/assets/dsh/payload.zip"
DEFAULT_ZIP = REPO_ROOT / "core" / "dsh-runtime" / "src" / "main" / "assets" / "dsh" / "payload.zip"
LOCK_REL = "scripts/dsh/payload-lock.json"
DEFAULT_LOCK = REPO_ROOT / "scripts" / "dsh" / "payload-lock.json"
MANIFEST_REL = "core/dsh-runtime/src/main/assets/dsh/MANIFEST.json"
DEFAULT_MANIFEST = REPO_ROOT / "core" / "dsh-runtime" / "src" / "main" / "assets" / "dsh" / "MANIFEST.json"

#: Provenance record written by `stage.ps1`; git-ignored, so it may be absent in a fresh clone.
THIRD_PARTY_REL = "third_party/dsh/MANIFEST.json"
DEFAULT_THIRD_PARTY = REPO_ROOT / "third_party" / "dsh" / "MANIFEST.json"
CHUNK = 1024 * 1024

LOCK_INDENT = 4       # payload-lock.json is written with 4-space indentation by PowerShell
MANIFEST_INDENT = 2   # MANIFEST.json is written with 2-space indentation
THIRD_PARTY_INDENT = 4   # third_party/dsh/MANIFEST.json is generated with 4-space indentation


class Refused(Exception):
    """A condition that forbids continuing, reported without a traceback."""


def human_size(value):
    return "{:,}".format(value)


def short_sha(value):
    return "-" if not value else value[:8]


def repo_relative(path):
    try:
        return os.path.relpath(str(path), str(REPO_ROOT)).replace(os.sep, "/")
    except ValueError:
        return str(path)


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(CHUNK), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_json(path, label):
    if not path.is_file():
        raise Refused("%s not found: %s" % (label, repo_relative(path)))
    try:
        with open(path, encoding="utf-8") as handle:
            return json.load(handle)
    except ValueError as error:
        raise Refused("%s is not valid JSON (%s): %s"
                      % (label, error, repo_relative(path)))


def newline_of(path):
    """Return the newline style the file already uses, so a rewrite does not churn every line."""
    try:
        with open(path, "rb") as handle:
            raw = handle.read()
    except OSError:
        return "\n"
    crlf = raw.count(b"\r\n")
    bare_lf = raw.count(b"\n") - crlf
    return "\r\n" if crlf > bare_lf else "\n"


def dump_json(document, indent, newline):
    text = json.dumps(document, indent=indent, ensure_ascii=False) + "\n"
    return text.replace("\n", newline).encode("utf-8")


def stage_atomically(path, payload):
    """Write the bytes to a same-directory temporary file and fsync it; return the temp path."""
    scratch = path.with_name(path.name + ".%d.tmp" % os.getpid())
    with open(scratch, "wb") as handle:
        handle.write(payload)
        handle.flush()
        os.fsync(handle.fileno())
    return scratch


def commit(paths):
    """os.replace every staged pair; a failure leaves no partially-written file behind."""
    committed = []
    try:
        for scratch, destination in paths:
            os.replace(str(scratch), str(destination))
            committed.append(destination)
    finally:
        for scratch, _destination in paths:
            if scratch.exists():
                try:
                    scratch.unlink()
                except OSError:
                    pass
    return committed


def read_entries(zip_path):
    """Return (file_entries, total_entry_count) for the archive."""
    try:
        with zipfile.ZipFile(zip_path) as archive:
            entries = [(info.filename, info)
                       for info in archive.infolist() if not info.is_dir()]
    except zipfile.BadZipFile as error:
        raise Refused("payload is not a readable zip archive (%s)" % error)
    if not entries:
        raise Refused("payload archive has no file entries")
    return entries, len(entries)


def entry_hashes(zip_path, wanted, label):
    """Size and sha256 of `wanted` entries; refuse when one is missing."""
    keys = {name: index for index, name in enumerate(wanted)}
    sizes = [-1] * len(wanted)
    digests = [None] * len(wanted)
    with zipfile.ZipFile(zip_path) as archive:
        for info in archive.infolist():
            if info.is_dir():
                continue
            slot = keys.get(info.filename)
            if slot is None:
                continue
            hasher = hashlib.sha256()
            size = 0
            with archive.open(info) as stream:
                while True:
                    block = stream.read(CHUNK)
                    if not block:
                        break
                    hasher.update(block)
                    size += len(block)
            sizes[slot] = size
            digests[slot] = hasher.hexdigest()
    missing = [wanted[index] for index, size in enumerate(sizes) if size < 0]
    if missing:
        raise Refused("%s is missing from the payload: %s" % (label, ", ".join(missing)))
    return [(wanted[index], sizes[index], digests[index]) for index in range(len(wanted))]


def compute_lock_values(zip_path, lock):
    """Return the lock document rebuilt from the archive plus the drift report."""
    size = os.path.getsize(zip_path)
    digest = sha256_file(zip_path)
    entries, file_count = read_entries(zip_path)

    critical_paths = [item["path"] for item in lock.get("criticalFiles", [])]
    if not critical_paths:
        raise Refused("the existing lock pins no criticalFiles; refusing to invent the list")
    critical = entry_hashes(zip_path, critical_paths, "critical file")

    existing = lock.get("executables", [])
    if not existing:
        raise Refused("the existing lock pins no executables; refusing to invent the list")
    pins = {item["payloadEntry"]: item for item in existing}
    present_names = {name for name, _info in entries}
    present = [item for item in existing if item["payloadEntry"] in present_names]
    absent = [item for item in existing if item["payloadEntry"] not in present_names]
    if not present:
        raise Refused("none of the pinned executables exist in the payload; refusing to write an "
                      "empty executable set")
    executables = entry_hashes(zip_path, [item["payloadEntry"] for item in present],
                               "executable")

    drift = []
    if lock.get("payloadSize") != size:
        drift.append(("payloadSize", lock.get("payloadSize"), size))
    if lock.get("payloadSha256") != digest:
        drift.append(("payloadSha256", lock.get("payloadSha256"), digest))

    lock_critical = {item["path"]: item for item in lock.get("criticalFiles", [])}
    critical_files = []
    for path, file_size, file_sha in critical:
        pinned = lock_critical[path]
        if pinned.get("size") != file_size:
            drift.append(("criticalFiles[%r].size" % path, pinned.get("size"), file_size))
        if pinned.get("sha256") != file_sha:
            drift.append(("criticalFiles[%r].sha256" % path, pinned.get("sha256"), file_sha))
        critical_files.append({"path": path, "sha256": file_sha, "size": file_size})

    rebuilt = []
    for path, file_size, file_sha in executables:
        pinned = pins[path]
        if pinned.get("size") != file_size:
            drift.append(("executables[%r].size" % path, pinned.get("size"), file_size))
        if pinned.get("sha256") != file_sha:
            drift.append(("executables[%r].sha256" % path, pinned.get("sha256"), file_sha))
        rebuilt.append({
            "size": file_size,
            "sha256": file_sha,
            "jniLibsPath": pinned.get("jniLibsPath"),
            "payloadEntry": path,
            "role": pinned.get("role"),
        })
    for pinned in absent:
        drift.append(("executables[%r]" % pinned["payloadEntry"],
                      "pinned size %s" % human_size(pinned.get("size", 0)),
                      "absent from the payload"))

    document = {
        "generatedAtUtc": datetime.datetime.now(datetime.timezone.utc)
                          .strftime("%Y-%m-%dT%H:%M:%S.%fZ"),
        "apkUrl": lock.get("apkUrl"),
        "apkSize": lock.get("apkSize"),
        "apkSha256": lock.get("apkSha256"),
        "payloadSize": size,
        "payloadSha256": digest,
        "kernelVersion": lock.get("kernelVersion"),
        "kernelRevision": lock.get("kernelRevision"),
        "executables": rebuilt,
        "criticalFiles": critical_files,
    }
    notes = {
        "file_count": file_count,
        "dropped_executables": [item["payloadEntry"] for item in absent],
    }
    return document, drift, notes


def compute_manifest_values(zip_path, manifest, lock_document, file_count):
    """Return the manifest document with archive/critical/fileCount refreshed, plus the drift."""
    size = lock_document["payloadSize"]
    digest = lock_document["payloadSha256"]
    drift = []

    archive = manifest.get("archive")
    if not isinstance(archive, dict):
        raise Refused("MANIFEST.json has no archive block")
    if archive.get("size") != size:
        drift.append(("archive.size", archive.get("size"), size))
    if archive.get("sha256") != digest:
        drift.append(("archive.sha256", archive.get("sha256"), digest))
    if manifest.get("fileCount") != file_count:
        drift.append(("fileCount", manifest.get("fileCount"), file_count))

    node = next((item for item in lock_document["executables"] if item["role"] == "node"), None)
    if not node or not isinstance(manifest.get("node"), dict):
        raise Refused("missing Node executable or installer metadata")
    for key in ("size", "sha256"):
        if manifest["node"].get(key) != node[key]:
            drift.append(("node." + key, manifest["node"].get(key), node[key]))
    manifest_critical = {item["path"]: item for item in manifest.get("criticalFiles", [])}
    for item in lock_document["criticalFiles"]:
        pinned = manifest_critical.get(item["path"])
        if pinned is None:
            drift.append(("criticalFiles[%r]" % item["path"], "missing", "present"))
            continue
        if pinned.get("size") != item["size"]:
            drift.append(("criticalFiles[%r].size" % item["path"],
                          pinned.get("size"), item["size"]))
        if pinned.get("sha256") != item["sha256"]:
            drift.append(("criticalFiles[%r].sha256" % item["path"],
                          pinned.get("sha256"), item["sha256"]))
    for path in manifest_critical:
        if path not in {item["path"] for item in lock_document["criticalFiles"]}:
            drift.append(("criticalFiles[%r]" % path, "present", "missing"))

    document = json.loads(json.dumps(manifest))  # deep copy, keeps unknown fields verbatim
    document["archive"] = {
        "asset": archive.get("asset"),
        "size": size,
        "sha256": digest,
    }
    document["node"].update(size=node["size"], sha256=node["sha256"])
    document["criticalFiles"] = [
        {"path": item["path"], "sha256": item["sha256"], "size": item["size"]}
        for item in lock_document["criticalFiles"]
    ]
    document["fileCount"] = file_count
    return document, drift


def compute_third_party_values(zip_path, third, lock_document, file_count):
    """Return the audit manifest under `third_party/dsh` refreshed, plus the drift.

    Why this file is part of the same run: it is the provenance record of the staged payload, and
    `docs/releases/v0.4.1.md` claims the three manifests agree. A payload repair that updates the
    lock and the runtime manifest but leaves this one on the previous generation silently breaks
    that claim, so the same measurement must rewrite all three.
    """
    drift = []
    source = third.get("source")
    payload_block = third.get("payload")
    if not isinstance(source, dict) or not isinstance(payload_block, dict):
        raise Refused("third_party/dsh/MANIFEST.json has no source/payload block")

    digest = lock_document["payloadSha256"]
    size = lock_document["payloadSize"]
    if source.get("payloadZipSha256") != digest:
        drift.append(("source.payloadZipSha256", source.get("payloadZipSha256"), digest))
    if source.get("payloadZipSize") != size:
        drift.append(("source.payloadZipSize", source.get("payloadZipSize"), size))
    if payload_block.get("fileCount") != file_count:
        drift.append(("payload.fileCount", payload_block.get("fileCount"), file_count))

    existing_critical = {item["path"]: item for item in third.get("criticalFiles", [])}
    for item in lock_document["criticalFiles"]:
        pinned = existing_critical.get(item["path"])
        if pinned is None:
            drift.append(("criticalFiles[%r]" % item["path"], "missing", "present"))
            continue
        if pinned.get("size") != item["size"]:
            drift.append(("criticalFiles[%r].size" % item["path"],
                          pinned.get("size"), item["size"]))
        if pinned.get("sha256") != item["sha256"]:
            drift.append(("criticalFiles[%r].sha256" % item["path"],
                          pinned.get("sha256"), item["sha256"]))
    for path in existing_critical:
        if path not in {item["path"] for item in lock_document["criticalFiles"]}:
            drift.append(("criticalFiles[%r]" % path, "present", "missing"))

    document = json.loads(json.dumps(third))  # deep copy: unknown fields stay verbatim
    document["source"]["payloadZipSha256"] = digest
    document["source"]["payloadZipSize"] = size
    document["payload"]["fileCount"] = file_count
    with zipfile.ZipFile(zip_path) as archive:
        total = sum(item.file_size for item in archive.infolist())
    if payload_block.get("totalBytes") != total:
        drift.append(("payload.totalBytes", payload_block.get("totalBytes"), total))
    document["payload"]["totalBytes"] = total
    if third.get("jniLibsMapping") != lock_document["executables"]:
        drift.append(("jniLibsMapping", "stale", "current"))
    document["jniLibsMapping"] = lock_document["executables"]
    document["criticalFiles"] = [
        {"path": item["path"], "size": item["size"], "sha256": item["sha256"]}
        for item in lock_document["criticalFiles"]
    ]
    # The staged-file list is an audit artefact of the staging run, not of the archive shape; it is
    # absent from this checkout, so an absent key is left absent rather than invented.
    return document, drift


def report_drift(drift, limit=40):
    for field, pinned, actual in drift[:limit]:
        print("  %-58s pinned %s  actual %s" % (field, pinned, actual))
    if len(drift) > limit:
        print("  ... and %d more differences" % (len(drift) - limit))


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="relock-payload.py",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        description=(
            "Recompute scripts/dsh/payload-lock.json and the packaged dsh/MANIFEST.json so both\n"
            "describe the payload archive that is actually on disk.\n\n"
            "Recomputed: payloadSize, payloadSha256, criticalFiles (size + sha256 of every pinned\n"
            "path), executables (only payloadEntry paths that exist in the archive; entries that\n"
            "have vanished are dropped, never given invented hashes) and a fresh generatedAtUtc.\n"
            "MANIFEST.json gets archive.size, archive.sha256, criticalFiles and fileCount; its\n"
            "payloadVersion, kernelEntry, runtimeLibraryDir, source and licenses are untouched.\n\n"
            "No absolute local path is written to either file."),
        epilog=(
            "examples:\n"
            "  python scripts/dsh/relock-payload.py            # dry-run, writes nothing\n"
            "  python scripts/dsh/relock-payload.py --check    # exit 1 while the lock is stale\n"
            "  python scripts/dsh/relock-payload.py --apply    # rewrite both JSON files\n\n"
            "Run scripts/dsh/fix-payload-index.py --apply first: the payload hash pinned here must\n"
            "describe the repaired archive."))
    parser.add_argument("--zip", metavar="PATH", default=str(DEFAULT_ZIP),
                        help="payload archive to measure (default: %s)" % PAYLOAD_REL)
    parser.add_argument("--lock", metavar="PATH", default=str(DEFAULT_LOCK),
                        help="lock file to recompute (default: %s)" % LOCK_REL)
    parser.add_argument("--manifest", metavar="PATH", default=str(DEFAULT_MANIFEST),
                        help="runtime manifest to recompute (default: %s)" % MANIFEST_REL)
    parser.add_argument("--third-party", metavar="PATH", default=str(DEFAULT_THIRD_PARTY),
                        help="staging provenance manifest to recompute when it exists "
                             "(default: %s)" % THIRD_PARTY_REL)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true",
                      help="read-only drift report; exit code 1 when a value does not match")
    mode.add_argument("--apply", action="store_true",
                      help="rewrite the lock and the manifest (atomic replace per file)")
    args = parser.parse_args(argv)

    zip_path = Path(args.zip).expanduser().resolve()
    lock_path = Path(args.lock).expanduser().resolve()
    manifest_path = Path(args.manifest).expanduser().resolve()
    third_party_path = Path(args.third_party).expanduser().resolve()
    if not zip_path.is_file():
        print("error: payload archive not found: %s" % zip_path, file=sys.stderr)
        return 2

    try:
        print("payload: %s" % repo_relative(zip_path))
        print("  %s bytes  sha256=%s"
              % (human_size(os.path.getsize(zip_path)), sha256_file(zip_path)))
        print("lock: %s" % repo_relative(lock_path))
        print("manifest: %s" % repo_relative(manifest_path))

        lock = load_json(lock_path, "payload lock")
        manifest = load_json(manifest_path, "runtime manifest")

        lock_document, lock_drift, notes = compute_lock_values(zip_path, lock)
        print("fileCount: %s entries" % human_size(notes["file_count"]))
        print("executables: %d pinned, %d dropped as absent from the payload"
              % (len(lock_document["executables"]), len(notes["dropped_executables"])))
        for path in notes["dropped_executables"]:
            print("  dropped: %s (no such entry in the payload)" % path)

        manifest_document, manifest_drift = compute_manifest_values(
            zip_path, manifest, lock_document, notes["file_count"])

        if manifest_document.get("payloadVersion") != manifest.get("payloadVersion"):
            raise Refused("internal error: payloadVersion must stay untouched")

        # The staging provenance record is rewritten by the same measurement when it is present.
        # An absent file is reported, never created: a fresh clone has no `third_party/dsh`.
        third_party = None
        third_party_drift = []
        if third_party_path.is_file():
            print("third_party: %s" % repo_relative(third_party_path))
            third_party, third_party_drift = compute_third_party_values(
                zip_path, load_json(third_party_path, "third-party manifest"),
                lock_document, notes["file_count"])
        else:
            print("third_party: %s is absent (not staged in this checkout); not written"
                  % repo_relative(third_party_path))

        total = len(lock_drift) + len(manifest_drift) + len(third_party_drift)
        if not total:
            print("result: lock, manifest and staging record already match the payload")
            if args.check:
                print("CHECK OK: payload lock and manifest are current")
            return 0

        print("drift: %d lock value(s), %d manifest value(s), %d staging value(s)"
              % (len(lock_drift), len(manifest_drift), len(third_party_drift)))
        if lock_drift:
            print(" %s" % repo_relative(lock_path))
            report_drift(lock_drift)
        if manifest_drift:
            print(" %s" % repo_relative(manifest_path))
            report_drift(manifest_drift)
        if third_party_drift:
            print(" %s" % repo_relative(third_party_path))
            report_drift(third_party_drift)

        print("executable pins:")
        for item in lock_document["executables"]:
            print("  %-28s %-38s %12s  %s"
                  % (item["role"], item["jniLibsPath"], human_size(item["size"]),
                     short_sha(item["sha256"])))
        print("critical files:")
        for item in lock_document["criticalFiles"]:
            print("  %-58s %12s  %s"
                  % (item["path"], human_size(item["size"]), short_sha(item["sha256"])))

        if args.check:
            print("CHECK FAILED: the lock or manifest does not match the payload "
                  "(run again with --apply)")
            return 1
        if not args.apply:
            print("DRY-RUN: nothing written; re-run with --apply to update both files")
            return 0

        lock_bytes = dump_json(lock_document, LOCK_INDENT, newline_of(lock_path))
        manifest_bytes = dump_json(manifest_document, MANIFEST_INDENT, newline_of(manifest_path))

        # Stage both files first, then replace them together: a crash between the two renames
        # leaves at most one stale file, never a truncated one.
        staged = [
            (stage_atomically(lock_path, lock_bytes), lock_path),
            (stage_atomically(manifest_path, manifest_bytes), manifest_path),
        ]
        if third_party is not None:
            third_bytes = dump_json(third_party, THIRD_PARTY_INDENT, newline_of(third_party_path))
            staged.append((stage_atomically(third_party_path, third_bytes), third_party_path))
        commit(staged)
        print("written: %s (%s bytes)" % (repo_relative(lock_path), human_size(len(lock_bytes))))
        print("written: %s (%s bytes)"
              % (repo_relative(manifest_path), human_size(len(manifest_bytes))))
        if third_party is not None:
            print("written: %s (%s bytes)"
                  % (repo_relative(third_party_path), human_size(len(third_bytes))))

        # Read both back: a truncated or reformatted write must not pass silently.
        reread_lock = load_json(lock_path, "payload lock")
        reread_manifest = load_json(manifest_path, "runtime manifest")
        if reread_lock != lock_document:
            raise Refused("the rewritten lock does not read back as the computed document")
        if reread_manifest != manifest_document:
            raise Refused("the rewritten manifest does not read back as the computed document")
        if third_party is not None:
            reread_third = load_json(third_party_path, "third-party manifest")
            if reread_third != third_party:
                raise Refused("the rewritten staging record does not read back as computed")
        print("verified: %s files re-read and match the payload"
              % ("all three" if third_party is not None else "both"))
        print("APPLIED: payload lock, runtime manifest and staging record are current")
        return 0
    except Refused as refusal:
        print("REFUSED: %s" % refusal, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
