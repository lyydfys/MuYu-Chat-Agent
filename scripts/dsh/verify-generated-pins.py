#!/usr/bin/env python3
"""Check the generated-package pins against a live device, or against a supplied manifest.

Why a separate checker: `third_party/mca-dsh/pins-generated.json` records hashes of packages that are
produced by Kotlin at install time, so there is nothing on disk to compare against in CI. The honest
options are (a) leave it as a manual note, or (b) give it one command that fails loudly. This is (b),
with a deliberate design point: when no device is reachable it reports UNVERIFIED and exits 2, never 0.

A checker that passes because it could not look is worse than no checker, because a green run would then
certify something nobody observed.

Usage:
  verify-generated-pins.py                    # check against a device (adb required)
  verify-generated-pins.py --device <serial>
  verify-generated-pins.py --manifest <json>  # check a manifest you produced elsewhere
  verify-generated-pins.py --print-command    # just show what it would run

Exit codes: 0 all entries match, 1 drift, 2 unverified (no device) or bad input.
"""

import argparse
import json
import os
import shutil
import subprocess
import sys

PINS = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                    "..", "..", "third_party", "mca-dsh", "pins-generated.json")
REMOTE_ROOT = "files/dsh/home/"
RUN_AS = "com.muyuchat.mca"


def find_adb():
    env = os.environ.get("ADB")
    if env and os.path.isfile(env):
        return env
    found = shutil.which("adb")
    if found:
        return found
    for candidate in (r"D:\model\android-sdk\platform-tools\adb.exe",
                      r"C:\Android\platform-tools\adb.exe"):
        if os.path.isfile(candidate):
            return candidate
    return None


def load_pins(path):
    if not os.path.isfile(path):
        raise SystemExit("no pins file: %s" % path)
    doc = json.loads(open(path, encoding="utf-8").read())
    if doc.get("schema") != "mca-dsh-generated-pins/1":
        raise SystemExit("unexpected pins schema: %r" % doc.get("schema"))
    entries = doc.get("entries") or []
    if not entries:
        raise SystemExit("pins file has no entries")
    return doc, entries


def sha_on_device(adb, serial, remote_path):
    result = subprocess.run(
        [adb, "-s", serial, "shell",
         "run-as %s sha256sum %s" % (RUN_AS, remote_path)],
        capture_output=True, text=True)
    text = (result.stdout or "").strip()
    if not text:
        return None, (result.stderr or "no output").strip()[:120]
    return text.split()[0], None


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--device", default=None)
    parser.add_argument("--manifest", default=None)
    parser.add_argument("--pins", default=PINS)
    parser.add_argument("--print-command", action="store_true")
    args = parser.parse_args(argv)

    doc, entries = load_pins(args.pins)
    adb = find_adb()

    if args.print_command:
        print("device: %s" % (args.device or doc.get("device") or "<serial>"))
        for entry in entries:
            print("%s -s %s shell \"run-as %s sha256sum %s%s\""
                  % (adb or "adb", args.device or doc.get("device") or "<serial>",
                     RUN_AS, REMOTE_ROOT, entry["path"]))
        return 0

    if args.manifest:
        supplied = json.loads(open(args.manifest, encoding="utf-8").read())
        observed = {row["path"]: row["sha256"] for row in supplied.get("entries", [])}
    else:
        if adb is None:
            print("UNVERIFIED: adb not found, so the pins were not checked", file=sys.stderr)
            print("  pass --manifest with hashes you collected elsewhere, or install platform-tools",
                  file=sys.stderr)
            return 2
        serial = args.device or doc.get("device")
        if not serial:
            print("UNVERIFIED: no device serial in the pins file and none supplied", file=sys.stderr)
            return 2
        probe = subprocess.run([adb, "-s", serial, "get-state"], capture_output=True, text=True)
        if (probe.stdout or "").strip() != "device":
            print("UNVERIFIED: device %s is not reachable (%s)"
                  % (serial, (probe.stderr or probe.stdout or "").strip()[:80]), file=sys.stderr)
            return 2
        observed = {}
        for entry in entries:
            digest, error = sha_on_device(adb, serial, REMOTE_ROOT + entry["path"])
            if error:
                print("UNVERIFIED: could not read %s (%s)" % (entry["path"], error), file=sys.stderr)
                return 2
            observed[entry["path"]] = digest

    drift = 0
    for entry in entries:
        actual = observed.get(entry["path"])
        if actual is None:
            print("  MISSING %-46s not present in the supplied hashes" % entry["path"])
            drift += 1
        elif actual != entry["sha256"]:
            print("  DRIFT   %-46s %s -> %s"
                  % (entry["path"], entry["sha256"][:12], actual[:12]))
            drift += 1
        else:
            print("  MATCH   %-46s %s" % (entry["path"], entry["sha256"][:12]))

    if drift:
        print("CHECK FAILED: %d of %d generated-package pin(s) drifted" % (drift, len(entries)),
              file=sys.stderr)
        return 1
    print("CHECK OK: %d generated-package pin(s) match" % len(entries))
    return 0


if __name__ == "__main__":
    sys.exit(main())
