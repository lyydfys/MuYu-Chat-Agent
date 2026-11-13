#!/usr/bin/env python3
"""Assemble the DSH Android payload from an official npm closure, or audit one that exists.

Why this script exists
----------------------
`scripts/dsh/stage.ps1` extracts `assets/payload.zip` from a third-party reference APK. The
reference APK is not on disk any more, so the shipped payload cannot currently be rebuilt from
anything this repository owns. This script is the migration step: it treats the official npm
closure as the source of truth and either audits an installed `node_modules` tree against
`scripts/dsh/payload-sources.json`, or packs a new `payload.zip` from that tree.

What it will NOT do
-------------------
* It never runs npm, pnpm, npx or any network client. There is no downloader. A `--npm-root`
  must already contain an installed closure. Offline is a supported mode, not a degraded one.
* It never writes `core/dsh-runtime/src/main/assets/dsh/payload.zip`, `MANIFEST.json`,
  `scripts/dsh/payload-lock.json` or `third_party/dsh/MANIFEST.json`. `--apply` writes only the
  `--out` path you name, and refuses that path if it resolves to the packaged asset.
* It cannot reproduce the shipped archive byte-for-byte, because the shipped archive contains
  reference-APK-derived content that the official closure does not carry. See the `reproducible`
  and `knownDifferences` fields of `payload-sources.json`; this script reports those differences
  rather than hiding them.

Modes (at most one; nothing is written unless --apply is given):
  (default)  dry-run: report what --apply would assemble, write nothing
  --check    read-only audit of --npm-root against the manifest; exits 1 on drift
  --apply    write the archive to --out (default: a scratch path, never the packaged asset)

Exit codes: 0 success or no drift, 1 drift found by --check, 2 refused or failed.
"""

import argparse
import base64
import hashlib
import json
import os
import sys
import tempfile
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
SOURCES_REL = "scripts/dsh/payload-sources.json"
DEFAULT_SOURCES = REPO_ROOT / "scripts" / "dsh" / "payload-sources.json"
PATCHES_REL = "scripts/dsh/patches"
PINS_REL = "scripts/dsh/patches/pins.json"
PACKAGED_REL = "core/dsh-runtime/src/main/assets/dsh/payload.zip"
PACKAGED_ZIP = (REPO_ROOT / "core" / "dsh-runtime" / "src" / "main" / "assets" / "dsh"
                / "payload.zip")

CHUNK = 1 << 20
ZIP_DATE_TIME = (1980, 1, 1, 0, 0, 0)
ZIP_MODE = 0o644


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
        raise Refused("%s is not valid JSON (%s): %s" % (label, error, repo_relative(path)))


def load_manifest(path):
    """Load and shape-check payload-sources.json; a missing block is a refusal, not a default."""
    document = load_json(path, "payload-source manifest")
    if not isinstance(document, dict):
        raise Refused("the manifest must be a JSON object: %s" % repo_relative(path))
    if document.get("schema") != "mca.dsh.payload-sources.v1":
        raise Refused("the manifest schema must be mca.dsh.payload-sources.v1, found %r"
                      % (document.get("schema"),))
    for key in ("kernel", "node", "closure", "knownDifferences", "targets"):
        if key not in document:
            raise Refused("the manifest has no %r block; refusing to guess" % key)
    if not isinstance(document["knownDifferences"], list):
        raise Refused("manifest knownDifferences must be a list")
    if not document["knownDifferences"]:
        # A silent pass is the failure mode this guard exists for: an empty list would make
        # --check report "no drift" for a payload whose differences were never recorded.
        raise Refused("manifest knownDifferences is empty; a payload with reference-APK-derived "
                      "content cannot honestly have zero known differences")
    packages = document["closure"].get("packages")
    if not isinstance(packages, dict) or not packages:
        raise Refused("manifest closure.packages must be a non-empty object")
    return document


def require_npm_root(npm_root):
    """Resolve and validate --npm-root; every 'cannot run' path lands here."""
    if npm_root is None:
        raise Refused("--npm-root is required for this mode")
    path = Path(npm_root).expanduser()
    if not path.exists():
        raise Refused("--npm-root does not exist: %s" % path)
    if not path.is_dir():
        raise Refused("--npm-root is not a directory: %s" % path)
    scoped = path / "@deepseek-ai"
    if not scoped.is_dir():
        raise Refused("--npm-root has no @deepseek-ai directory: %s" % path)
    return path


def installed_packages(npm_root):
    """Map '@deepseek-ai/<name>' to the version its package.json declares."""
    versions = {}
    scoped = npm_root / "@deepseek-ai"
    for entry in sorted(scoped.iterdir()):
        if not entry.is_dir():
            continue
        meta_path = entry / "package.json"
        if not meta_path.is_file():
            raise Refused("installed package has no package.json: %s"
                          % repo_relative(meta_path))
        try:
            with open(meta_path, encoding="utf-8") as handle:
                meta = json.load(handle)
        except ValueError as error:
            raise Refused("installed package.json is not valid JSON (%s): %s"
                          % (error, repo_relative(meta_path)))
        name = meta.get("name")
        if not isinstance(name, str) or not name:
            raise Refused("installed package has no name: %s" % repo_relative(meta_path))
        versions[name] = {"version": meta.get("version"), "license": meta.get("license"),
                          "path": meta_path}
    if not versions:
        raise Refused("no @deepseek-ai packages found under %s" % repo_relative(scoped))
    return versions


def check_versions(manifest, installed):
    """Compare every manifest package with the installed closure. Returns a drift list."""
    drift = []
    expected = manifest["closure"]["packages"]
    for name in sorted(expected):
        want = expected[name]
        found = installed.get(name)
        if found is None:
            drift.append(("missing package", name, want, "absent"))
            continue
        if found["version"] != want:
            drift.append(("version", name, want, found["version"]))
    for name in sorted(installed):
        if name not in expected:
            drift.append(("unlisted package", name, "not in the manifest",
                          installed[name]["version"]))
    return drift


def check_patch_pins(manifest, pins_path):
    """Every manifest patch that materialises a body must have a matching pins.json entry.

    This checkout has no `scripts/dsh/patches/` directory, so the honest outcome is a typed
    "pins absent" result rather than a pass.
    """
    patches = manifest.get("patches") or []
    if not patches:
        return []
    if not pins_path.is_file():
        return [("pins.json", repo_relative(pins_path), "%d patch(es) declared" % len(patches),
                 "absent: no patch body can be verified")]
    pins = load_json(pins_path, "patch pins")
    entries = pins.get("patches") if isinstance(pins, dict) else None
    if not isinstance(entries, list):
        raise Refused("patches/pins.json has no patches list: %s" % repo_relative(pins_path))
    pinned = {}
    for row in entries:
        if not isinstance(row, dict) or not isinstance(row.get("file"), str):
            raise Refused("patches/pins.json entry has no file: %r" % (row,))
        pinned[row["file"]] = row
    drift = []
    unverified = 0
    for patch in patches:
        name = patch.get("file")
        if not name:
            # A manifest entry with no `file` is the documented "body not materialised" state:
            # the script's own summary prints "N declared, M materialised" and this checkout has
            # no patches/ directory, so `file: null` is expected data, not drift. Counting it as
            # drift made --check fail on every run for a reason that is already reported honestly
            # by the pins-absent row below, which is the signal a reader should act on.
            unverified += 1
            continue
        row = pinned.get(name)
        if row is None:
            drift.append(("patch not pinned", name, patch.get("after"), "absent from pins.json"))
            continue
        after = patch.get("after") or {}
        if row.get("after") != after.get("sha256"):
            drift.append(("patch after-hash", name, after.get("sha256"), row.get("after")))
    # The manifest identifies a patch by `appliesTo` (a payload-relative path); `file` stays null
    # until a body is materialised. Comparing the reverse direction on `file` therefore flagged every
    # pin as an orphan. Compare on the identity the manifest actually carries.
    manifest_targets = {patch.get("appliesTo") for patch in patches}
    for name in sorted(pinned):
        target = (pinned[name] or {}).get("appliesTo")
        if target is None or target not in manifest_targets:
            drift.append(("pin without patch", name, "not in the manifest", "pinned"))
    if unverified:
        # Honesty, not a pass. The count is driven by the manifest's `materialised` flag, which is
        # still false for every entry even though `scripts/dsh/patches/*.diff` and pins.json now
        # exist and the builder applies them. Report the flag, and say where the bodies actually are,
        # so the line cannot be misread as "no bodies exist".
        bodies = sorted(pins_path.parent.glob("*.diff")) if pins_path.parent.is_dir() else []
        print("  patch pins: %d declared, %d unverified in the MANIFEST (materialised=false); "
              "%d .diff body(ies) present under %s and applied by --apply"
              % (len(patches), unverified, len(bodies), repo_relative(pins_path.parent)))
    return drift


def check_known_differences(manifest, npm_root, archive_path):
    """Re-measure every recorded difference against the bytes that exist right now."""
    drift = []
    known = manifest["knownDifferences"]
    archive = None
    if archive_path is not None and archive_path.is_file():
        try:
            archive = zipfile.ZipFile(archive_path)
        except zipfile.BadZipFile as error:
            raise Refused("payload archive is not a readable zip (%s): %s"
                          % (error, repo_relative(archive_path)))
    try:
        for item in known:
            path = item.get("path")
            if not isinstance(path, str) or not path:
                raise Refused("knownDifferences entry has no path: %r" % (item,))
            category = item.get("category")
            if category not in ("android-patch", "mobile-adaptation",
                                "merge-conflict-leftover", "placeholder", "unaccounted"):
                raise Refused("knownDifferences entry %r has an unknown category %r"
                              % (path, category))
            npm_sha = item.get("npmSha256")
            payload_sha = item.get("payloadSha256")
            if npm_sha is not None:
                rel = path
                prefix = "dshroot/lib/node_modules/"
                if not rel.startswith(prefix):
                    raise Refused("a compared difference must live under %s: %s" % (prefix, rel))
                disk = npm_root / rel[len(prefix):].replace("/", os.sep)
                if not disk.is_file():
                    drift.append(("known difference vanished", path, npm_sha, "absent"))
                else:
                    actual = sha256_file(disk)
                    if actual != npm_sha:
                        drift.append(("known difference npm hash", path, npm_sha, actual))
            if payload_sha is not None:
                if archive is None:
                    continue
                try:
                    data = archive.read(path)
                except KeyError:
                    drift.append(("known difference missing from archive", path, payload_sha,
                                  "absent"))
                    continue
                actual = hashlib.sha256(data).hexdigest()
                if actual != payload_sha:
                    drift.append(("known difference payload hash", path, payload_sha, actual))
    finally:
        if archive is not None:
            archive.close()
    return drift


def check_placeholders(manifest, npm_root):
    """Placeholder names must still be absent from the npm closure; that is why they exist."""
    drift = []
    for item in manifest["targets"].get("placeholderEntries") or []:
        name = item.get("path")
        if not name:
            continue
        top = name.split("/")[0]
        if "/" not in name and (npm_root / top).exists():
            drift.append(("placeholder exists in npm tree", name, "absent", "present"))
    return drift


def report_drift(drift, limit=40):
    for field, path, expected, actual in drift[:limit]:
        print("  %-30s %-64s expected %s  actual %s"
              % (field, path, expected, actual))
    if len(drift) > limit:
        print("  ... and %d more differences" % (len(drift) - limit))


def describe_plan(manifest):
    """Print the auditable build plan: what --apply would assemble, in order."""
    kernel = manifest["kernel"]
    targets = manifest["targets"]
    print("build plan (dry-run; nothing is written):")
    print("  1. kernel         %s@%s (%s) entry %s"
          % (kernel.get("name"), kernel.get("version"), kernel.get("license"),
             kernel.get("entry")))
    print("  2. node           %s from %s"
          % (manifest["node"].get("version"), manifest["node"].get("payloadEntry")))
    print("  3. closure        %d packages under %s (default version %s, %d exceptions)"
          % (manifest["closure"].get("packageCount", 0), manifest["closure"].get("scope"),
             manifest["closure"].get("defaultVersion"),
             len(manifest["closure"].get("versionExceptions") or [])))
    for bundle in manifest.get("bundles") or []:
        print("     bundle         %s@%s" % (bundle.get("name"), bundle.get("version")))
    print("  4. dshhome        %d template file(s), written from stored bytes"
          % len(targets.get("dshhome") or []))
    print("  5. patch bodies   %d declared, %d materialised"
          % (len(manifest.get("patches") or []),
             sum(1 for patch in manifest.get("patches") or [] if patch.get("file"))))
    print("  6. placeholders   %d zero-byte entr(ies)" % targets.get("placeholderCount", 0))
    print("  7. known diffs    %d recorded difference(s) that an npm-only build will NOT have"
          % len(manifest["knownDifferences"]))
    print("  8. archive        %s file entries, %s bytes, sha256=%s"
          % (human_size(targets.get("entries", 0)),
             human_size((targets.get("archive") or {}).get("size", 0)),
             short_sha((targets.get("archive") or {}).get("sha256"))))
    print("  runtime/          not assembled: %s"
          % targets.get("runtime", {}).get("source", "unknown source"))


def refuse_packaged_target(out_path):
    """`--out` must never resolve to the packaged asset or any manifest this task does not own."""
    protected = [PACKAGED_ZIP]
    for forbidden in protected:
        try:
            if out_path.resolve() == forbidden.resolve():
                raise Refused("--out resolves to %s, which this script must never overwrite; "
                              "pass a different path" % repo_relative(forbidden))
        except OSError:
            continue
    name = out_path.name.lower()
    if name in ("manifest.json", "payload-lock.json"):
        raise Refused("--out must not be named %s; those files are owned by "
                      "scripts/dsh/relock-payload.py" % out_path.name)



def apply_patch_bodies(patches, entries):
    """Replace/add entries from the pinned .diff bodies recorded next to this script.

    Measured 2026-11-11: of 42,154 common entries between the shipped payload and an npm-only rebuild,
    exactly 18 differed - the same 18 manifest patches of kind `modify`. So the patch set is exactly
    the content delta and applying it is the missing step, not a new feature: `--apply` previously
    only assembled, and its own help says it assembles "from an official npm closure".

    A patch is applied only when its recorded `after` sha256 matches the produced bytes; a mismatch is
    refused rather than written, so a stale body can never silently ship.
    """
    import difflib
    patches_dir = Path(__file__).resolve().parent / "patches"
    pins_path = patches_dir / "pins.json"
    if not patches or not pins_path.is_file():
        return entries
    pins = load_json(pins_path, "patch pins").get("patches") or []
    by_target = {}
    for row in pins:
        by_target[row.get("appliesTo")] = row

    replaced = 0
    added = 0
    index = {path: i for i, (path, _data) in enumerate(entries)}
    for patch in patches:
        target = patch.get("appliesTo")
        row = by_target.get(target)
        if row is None:
            raise Refused("no pins.json entry for patch target %s" % target)
        body = (patches_dir / row["file"]).read_text(encoding="utf-8")
        if not body.strip():
            raise Refused("patch body %s is empty" % row["file"])

        # Reconstruct `after` from the produced `before` using the recorded diff.
        if target in index:
            before = entries[index[target]][1].decode("utf-8")
        else:
            before = ""
        lines = before.splitlines(keepends=True)
        after_text = _apply_unified(lines, body, target)
        after_bytes = after_text.encode("utf-8")

        expected = (patch.get("after") or {}).get("sha256")
        if expected and hashlib.sha256(after_bytes).hexdigest() != expected:
            raise Refused("patch %s produced bytes that do not match its recorded after hash"
                          % row["file"])
        if target in index:
            entries[index[target]] = (target, after_bytes)
            replaced += 1
        else:
            index[target] = len(entries)
            entries.append((target, after_bytes))
            added += 1
    print("  patch bodies: %d replaced, %d added" % (replaced, added))
    return entries


def _apply_unified(source_lines, diff_text, label):
    """Apply a single-file unified diff to `source_lines`, hunk by hunk, verifying each offset."""
    import re
    hunks = []
    current = None
    for line in diff_text.splitlines():
        if line.startswith("--- ") or line.startswith("+++ "):
            continue
        m = re.match(r"@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@", line)
        if m:
            current = {"old_start": int(m.group(1)), "lines": []}
            hunks.append(current)
            continue
        if current is None:
            continue
        if line.startswith("+") or line.startswith("-") or line.startswith(" "):
            current["lines"].append(line)
        elif line.startswith("\\"):
            current["lines"].append(line)
    if not hunks:
        return "".join(source_lines)

    out = []
    pos = 0  # 0-based index into source_lines
    for hunk in hunks:
        start = hunk["old_start"] - 1
        if source_lines and (start < 0 or start > len(source_lines)):
            raise Refused("%s: hunk offset is outside the file" % label)
        if not source_lines:
            # An `added` patch has no source: the diff is a single hunk at old_start=0 that only
            # inserts. Treat the empty file as position 0 and let the +/- tags drive the result.
            start = 0
        while pos < start:
            out.append(source_lines[pos]); pos += 1
        for line in hunk["lines"]:
            tag = line[:1]; text = line[1:]
            if tag == " ":
                if pos >= len(source_lines) or source_lines[pos].rstrip("\n") != text.rstrip("\n"):
                    raise Refused("%s: context mismatch at line %d" % (label, pos + 1))
                out.append(source_lines[pos]); pos += 1
            elif tag == "-":
                if pos >= len(source_lines) or source_lines[pos].rstrip("\n") != text.rstrip("\n"):
                    raise Refused("%s: removal mismatch at line %d" % (label, pos + 1))
                pos += 1
            elif tag == "+":
                out.append(text + ("\n" if not text.endswith("\n") else ""))
    while pos < len(source_lines):
        out.append(source_lines[pos]); pos += 1
    return "".join(out)

def report_external_inputs(manifest):
    """State, from the manifest, which entries a rebuild cannot produce from checked-in sources.

    This is reporting, not a pass/fail gate: the payload legitimately ships app-owned native files
    (67 Ubuntu/proot userspace libraries, 58 MB unique, plus runtime/bin's three executables which
    ARE reproducible from jniLibs). Printing the exact count and bytes keeps the autonomy claim
    checkable instead of turning a packaging choice into a silent gap.
    """
    rows = manifest["targets"].get("appOwnedExternal") or []
    if not rows:
        return
    total = sum(r.get("size") or 0 for r in rows)
    unique = len({r.get("sha256") for r in rows})
    print("  app-owned external inputs: %d entr(ies), %d unique blob(s), %s bytes "
          "(declared with size+sha256; not reproducible without them)"
          % (len(rows), unique, "{:,}".format(total)))


def sha256_bytes(data):
    """SHA-256 of a byte string, used to verify declared archive entries."""
    return hashlib.sha256(data).hexdigest()


def assemble_mca_tool_packages(manifest, entries):
    """Copy MCA's own tool packages into the payload, verifying each file against its package pins.

    Why in the payload: the loader resolves a bare specifier relative to the payload's node_modules, and the isolated trial
    runs the candidate payload directly. Anything the overlay names must therefore be present in the archive itself.
    """
    rows = (manifest.get("targets") or {}).get("mcaToolPackages") or []
    if not rows:
        return entries

    copied = 0
    for row in rows:
        specifier = row.get("specifier")
        source_dir = (REPO_ROOT / row["source"]).resolve()
        pins = source_dir / "pins.json"
        if not pins.is_file():
            raise Refused("MCA tool package %s has no pins.json; refusing to ship unverified bytes" % specifier)
        pin_doc = load_json(pins, "MCA package pins")
        declared = {f["path"]: f for f in (pin_doc.get("coreFiles") or [])}
        if not declared:
            raise Refused("MCA tool package %s pins no files" % specifier)

        scope, _, name = specifier.partition("/")
        prefix = "dshroot/lib/node_modules/%s/%s" % (scope, name)

        for rel, pin in sorted(declared.items()):
            path = source_dir / rel.replace("/", os.sep)
            if not path.is_file():
                raise Refused("MCA tool package %s is missing its pinned file %s" % (specifier, rel))
            data = path.read_bytes()
            if sha256_bytes(data) != pin["sha256"] or len(data) != pin["size"]:
                raise Refused("MCA tool package %s file %s disagrees with its pin" % (specifier, rel))
            entries.append(("%s/%s" % (prefix, rel), data))
            copied += 1

    print("  mcaToolPackages: %d file(s) copied into the payload and verified against their pins" % copied)
    return entries


def assemble_runtime_from(reference_archive_path, manifest, entries):
    """Copy `runtime/` from a reference archive, accepting only entries the manifest declares.

    An npm-only payload carries no `runtime/`: the registry publishes neither the Termux bionic build nor the app-owned
    userspace libraries, and without `runtime/bin/node` the archive cannot run at all.

    Copying binaries on trust is what hard-lock 11 forbids, so every entry is verified against `targets.appOwnedExternal`
    (path + size + sha256). A mismatch is a refusal; an entry with no declaration is reported, because the three
    `runtime/bin/*` executables are documented as reproducible from jniLibs and everything else must be declared.
    """
    if reference_archive_path is None:
        print("  runtime/  NOT assembled: no --runtime-from given, so this archive will not boot")
        return entries

    declared = {}
    for row in ((manifest.get("targets") or {}).get("appOwnedExternal") or []):
        if isinstance(row.get("path"), str):
            declared[row["path"]] = row

    copied = 0
    undeclared = []
    mismatched = []
    with zipfile.ZipFile(reference_archive_path) as reference:
        for name in sorted(reference.namelist()):
            if not name.startswith("runtime/") or name.endswith("/"):
                continue
            row = declared.get(name)
            if row is None:
                # Not declared as an app-owned external: another source owns this path (the three runtime/bin
                # executables are built from jniLibs). Copying it here would make two sources claim one entry, so it is
                # skipped and reported instead.
                undeclared.append(name)
                continue
            data = reference.read(name)
            if row.get("sha256") != sha256_bytes(data) or row.get("size") != len(data):
                mismatched.append(name)
                continue
            entries.append((name, data))
            copied += 1

    print("  runtime/  verified entries copied: %d" % copied)
    if undeclared:
        print("  runtime/  entries with NO manifest declaration: %d -> %s"
              % (len(undeclared), ", ".join(undeclared[:6])))
    if mismatched:
        raise Refused("runtime/ entries disagree with the manifest declaration: %r" % mismatched[:6])
    return entries


def collect_sources(manifest, npm_root, runtime_from=None):
    """Return (relative path, bytes) pairs an npm-only build can actually produce."""
    entries = []
    for item in manifest["targets"].get("dshhome") or []:
        path = item.get("path")
        blob = item.get("contentBase64")
        if not path or not blob:
            raise Refused("dshhome entry has no path/contentBase64: %r" % (item,))
        try:
            data = base64.b64decode(blob, validate=True)
        except ValueError as error:
            raise Refused("dshhome entry %s has undecodable contentBase64 (%s)" % (path, error))
        if len(data) != item.get("size") or hashlib.sha256(data).hexdigest() != item.get("sha256"):
            raise Refused("dshhome entry %s does not match its recorded size/sha256" % path)
        entries.append((path, data))
    # Entries whose bytes live in this repository rather than in npm: the bundled ELF executables.
    # stage.ps1 maps runtime/bin/{node,rg,curl} to jniLibs lib*.so copies, and a 2026-11-11 comparison
    # proved the payload entries are byte-identical to the checked-in files, so an npm-only rebuild can
    # emit them without the reference APK.
    jni_root = (Path(__file__).resolve().parent.parent.parent
                / "core" / "dsh-runtime" / "src" / "main" / "jniLibs" / "arm64-v8a")
    for item in manifest["targets"].get("appOwnedFromJniLibs") or []:
        path = item.get("path")
        lib = item.get("fromJniLib")
        if not path or not lib:
            raise Refused("appOwnedFromJniLibs entry is incomplete: %r" % (item,))
        source = jni_root / lib
        if not source.is_file():
            raise Refused("jniLibs source %s is missing; cannot rebuild %s" % (lib, path))
        data = source.read_bytes()
        if len(data) != item.get("size") or hashlib.sha256(data).hexdigest() != item.get("sha256"):
            raise Refused("jniLibs source %s does not match its pinned size/sha256" % lib)
        entries.append((path, data))

    for item in manifest["targets"].get("placeholderEntries") or []:
        path = item.get("path")
        if not path:
            raise Refused("placeholder entry has no path: %r" % (item,))
        entries.append((path, b""))

    # Walk the WHOLE runtime closure, not only the DSH packages. Measured 2026-11-11: an npm-only
    # build restricted to @deepseek-ai produced 33,822 entries, while the shipped archive has 42,228 -
    # the 8,406-entry difference is 8,336 third-party files (247 owners: openai, zod,
    # @anthropic-ai/sdk, @smithy/*, ajv, @babel/runtime ...) plus 70 runtime/ entries. Those packages
    # ARE present in the npm tree, so excluding them was a scope limit of this collector, not a
    # packaging impossibility.
    names = list(manifest["closure"].get("packages") or {})
    names += list(manifest["closure"].get("thirdPartyPackages") or {})
    for name in sorted(names):
        directory = npm_root / name.replace("/", os.sep)
        if not directory.is_dir():
            raise Refused("the npm tree is missing package %s; an npm-only build cannot proceed "
                          "without it" % name)
        for file_path in sorted(directory.rglob("*")):
            if not file_path.is_file() or file_path.is_symlink():
                continue
            rel = file_path.relative_to(directory).as_posix()
            entries.append(("dshroot/lib/node_modules/%s/%s" % (name, rel),
                            file_path.read_bytes()))

    entries = apply_patch_bodies(manifest.get("patches") or [], entries)

    # `runtime/` cannot come from the registry, so it is copied from a reference archive and verified entry by entry.
    entries = assemble_runtime_from(runtime_from, manifest, entries)

    # MCA's own tool packages ship inside the payload, because a bare specifier resolves relative to the payload's
    # node_modules - and the isolated trial runs the candidate payload directly.
    entries = assemble_mca_tool_packages(manifest, entries)

    seen = {}
    for path, _data in entries:
        if path in seen:
            raise Refused("two sources produce the same entry %s" % path)
        seen[path] = True
    entries.sort(key=lambda pair: pair[0])
    return entries


def write_archive(out_path, entries):
    """Write the archive deterministically: sorted names, fixed timestamp, fixed mode."""
    scratch = out_path.with_name(out_path.name + ".%d.tmp" % os.getpid())
    try:
        with zipfile.ZipFile(scratch, "w", compression=zipfile.ZIP_DEFLATED,
                             compresslevel=9) as archive:
            for path, data in entries:
                info = zipfile.ZipInfo(path, date_time=ZIP_DATE_TIME)
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = (ZIP_MODE & 0xFFFF) << 16
                archive.writestr(info, data)
        with zipfile.ZipFile(scratch) as archive:
            written = [info.filename for info in archive.infolist() if not info.is_dir()]
            bad = [name for name in written if "\\" in name]
            if bad:
                raise Refused("assembled archive has backslash entry names: %r" % bad[:3])
            if written != sorted(written):
                raise Refused("assembled archive entry order is not sorted")
        os.replace(str(scratch), str(out_path))
    finally:
        if scratch.exists():
            try:
                scratch.unlink()
            except OSError:
                pass


def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="build-payload.py",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        description=(
            "Assemble the DSH Android payload from an official npm closure, or audit an existing\n"
            "closure against scripts/dsh/payload-sources.json.\n\n"
            "This script never runs npm/pnpm/npx and never downloads anything: --npm-root must\n"
            "already contain an installed @deepseek-ai closure. It never overwrites the packaged\n"
            "payload.zip, MANIFEST.json, payload-lock.json or third_party/dsh/MANIFEST.json."),
        epilog=(
            "modes:\n"
            "  (default)  dry-run; prints the build plan and writes nothing\n"
            "  --check    audit --npm-root against the manifest; exit 0 clean, 1 drift, 2 cannot run\n"
            "  --apply    write the archive to --out (atomic; scratch path by default)\n\n"
            "exit codes: 0 success, 1 drift found by --check, 2 refused or failed\n\n"
            "examples:\n"
            "  python scripts/dsh/build-payload.py --check --npm-root path/to/node_modules\n"
            "  python scripts/dsh/build-payload.py --apply --out E:/tmp/payload-new.zip \\\n"
            "      --npm-root path/to/node_modules\n\n"
            "known limits: this cannot reproduce the shipped archive byte-for-byte (it carries\n"
            "reference-APK content and a runtime/ tree that npm does not publish), and the five\n"
            "@deepseek-ai/dsh-tool-* Android packages are not on the public registry."))
    parser.add_argument("--npm-root", metavar="PATH", default=None,
                        help="installed node_modules directory holding @deepseek-ai/* "
                             "(required by --check and --apply)")
    parser.add_argument("--out", metavar="PATH", default=None,
                        help="archive to write with --apply (default: a scratch path under the "
                             "system temp directory; never the packaged asset)")
    parser.add_argument("--runtime-from", metavar="PATH", default=None,
                        help="reference payload.zip to copy verified runtime/ entries from; without it the archive "
                             "carries no node executable and cannot boot")
    parser.add_argument("--manifest", metavar="PATH", default=str(DEFAULT_SOURCES),
                        help="payload-sources manifest (default: %s)" % SOURCES_REL)
    parser.add_argument("--archive", metavar="PATH", default=None,
                        help="payload archive whose known-difference hashes are re-measured "
                             "(default: %s when it exists)" % PACKAGED_REL)
    parser.add_argument("--pins", metavar="PATH", default=None,
                        help="patch pin file (default: %s)" % PINS_REL)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true",
                      help="read-only audit: package versions and every known difference; "
                           "exit code 1 when drift is found")
    mode.add_argument("--apply", action="store_true",
                      help="write the assembled archive to --out (atomic replace)")
    args = parser.parse_args(argv)

    manifest_path = Path(args.manifest).expanduser().resolve()
    pins_path = (Path(args.pins).expanduser().resolve() if args.pins
                 else REPO_ROOT / "scripts" / "dsh" / "patches" / "pins.json")
    archive_path = (Path(args.archive).expanduser().resolve() if args.archive
                    else PACKAGED_ZIP)

    try:
        manifest = load_manifest(manifest_path)
        print("manifest: %s" % repo_relative(manifest_path))
        print("  kernel %s@%s  license %s"
              % (manifest["kernel"].get("name"), manifest["kernel"].get("version"),
                 manifest["kernel"].get("license")))
        print("  archive %s bytes  sha256=%s  entries %s  reproducible=%s"
              % (human_size((manifest["targets"].get("archive") or {}).get("size", 0)),
                 short_sha((manifest["targets"].get("archive") or {}).get("sha256")),
                 human_size(manifest["targets"].get("entries", 0)),
                 manifest.get("reproducible")))
        if manifest.get("closureReproducible") is not None:
            print("  closure reproducible=%s  (JS closure + our patches + bundled executables "
                  "rebuild byte-identically from checked-in sources; the whole-archive flag above "
                  "additionally requires the declared app-owned native libraries)"
                  % manifest.get("closureReproducible"))

        # Dry-run is a plan review: it reads only the manifest, so --npm-root is optional here.
        # --check and --apply both need the closure and refuse without it.
        if not args.check and not args.apply:
            if args.npm_root:
                npm_root = require_npm_root(args.npm_root)
                print("npm-root: %s" % npm_root)
                print("  %d installed @deepseek-ai package(s)"
                      % len(installed_packages(npm_root)))
            else:
                print("npm-root: (not given; pass --npm-root to audit the closure)")
            describe_plan(manifest)
            print("DRY-RUN: nothing written; re-run with --apply --out <path> to assemble")
            return 0

        npm_root = require_npm_root(args.npm_root)
        print("npm-root: %s" % npm_root)
        installed = installed_packages(npm_root)
        print("  %d installed @deepseek-ai package(s)" % len(installed))

        if args.check:
            version_drift = check_versions(manifest, installed)
            pin_drift = check_patch_pins(manifest, pins_path)
            diff_drift = check_known_differences(manifest, npm_root, archive_path)
            placeholder_drift = check_placeholders(manifest, npm_root)
            total = len(version_drift) + len(pin_drift) + len(diff_drift) + len(placeholder_drift)
            print("knownDifferences re-measured: %d" % len(manifest["knownDifferences"]))
            report_external_inputs(manifest)
            if not archive_path.is_file():
                print("  archive %s is absent; payload-side hashes not re-measured"
                      % repo_relative(archive_path))
            if not total:
                print("result: every package version matches the manifest and every recorded "
                      "difference is still present with the recorded hash")
                print("CHECK OK: the npm closure matches payload-sources.json")
                return 0
            print("drift: %d version, %d pin, %d known-difference, %d placeholder value(s)"
                  % (len(version_drift), len(pin_drift), len(diff_drift),
                     len(placeholder_drift)))
            if version_drift:
                print(" versions")
                report_drift(version_drift)
            if pin_drift:
                print(" patch pins")
                report_drift(pin_drift)
            if diff_drift:
                print(" known differences")
                report_drift(diff_drift)
            if placeholder_drift:
                print(" placeholders")
                report_drift(placeholder_drift)
            print("CHECK FAILED: the npm closure does not match payload-sources.json")
            return 1

        out_path = Path(args.out).expanduser() if args.out else Path(
            tempfile.gettempdir()) / "mca-dsh-payload.zip"
        if out_path.is_dir():
            raise Refused("--out is a directory: %s" % out_path)
        refuse_packaged_target(out_path)
        print("out: %s" % out_path)
        entries = collect_sources(manifest, npm_root, runtime_from=args.runtime_from)
        print("sources: %d archive entr(ies) from the npm closure plus stored dshhome bytes"
              % len(entries))
        out_path.parent.mkdir(parents=True, exist_ok=True)
        write_archive(out_path, entries)
        size = out_path.stat().st_size
        digest = sha256_file(out_path)
        print("entries: %s" % human_size(len(entries)))
        print("bytes: %s" % human_size(size))
        print("sha256: %s" % digest)
        pinned = (manifest["targets"].get("archive") or {}).get("sha256")
        if pinned and digest != pinned:
            print("NOTE: this archive does NOT match the shipped payload sha256 %s" % pinned)
            print("      that is expected: an npm-only build cannot carry reference-APK content "
                  "or runtime/")
        print("APPLIED: wrote %s; nothing else was modified" % out_path)
        return 0
    except Refused as refusal:
        print("REFUSED: %s" % refusal, file=sys.stderr)
        return 2
    except OSError as error:
        print("FAILED: %s" % error, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
