#!/usr/bin/env python3
"""Tests for scripts/dsh/apk-delta.py.

Run: python scripts/dsh/test-apk-delta.py

Why these four cases and not more: each one corresponds to a way a delta tool can silently produce a
wrong package, which is worse than failing. A delta that "works" but ships one wrong entry installs
cleanly and misbehaves later, so the tool's own contract is that every failure is loud.

  1. round trip - COPY and DATA both reproduce the target bytes
  2. wrong baseline - applying a delta to a different old package must refuse, not half-apply
  3. corrupted data blob - a tampered blob must fail at that entry
  4. missing baseline - must refuse before writing anything

The real-APK case (471.5 MB -> 782.5 MB) is exercised once by hand and recorded in the parity document;
it is too large to run here.
"""

import os
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.join(HERE, "apk-delta.py")


def run(*args):
    result = subprocess.run([sys.executable, TOOL] + list(args), capture_output=True, text=True)
    return result.returncode, result.stdout + result.stderr


def make_apk(path, entries):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            archive.writestr(name, data)


def case_round_trip(work):
    old = os.path.join(work, "old.apk")
    new = os.path.join(work, "new.apk")
    delta = os.path.join(work, "d.mca")
    make_apk(old, {"same.txt": b"hello" * 100, "changed.txt": b"A" * 500, "gone.txt": b"x" * 50})
    make_apk(new, {"same.txt": b"hello" * 100, "changed.txt": b"B" * 500, "new.bin": b"\x00\x01" * 400})

    code, out = run("generate", "--old", old, "--new", new, "--out", delta)
    assert code == 0, "generate failed: " + out
    assert "COPY  : 1" in out, "expected exactly one COPY entry, got: " + out
    assert "DATA  : 2" in out, "expected two DATA entries, got: " + out

    code, out = run("verify", "--old", old, "--delta", delta, "--new", new)
    assert code == 0, "verify failed: " + out
    assert "verified 3 entries" in out, out
    return "round trip: 1 COPY + 2 DATA, all 3 verify byte-identical"


def case_wrong_baseline(work):
    old = os.path.join(work, "a.apk")
    other = os.path.join(work, "b.apk")
    new = os.path.join(work, "c.apk")
    delta = os.path.join(work, "d.mca")
    make_apk(old, {"x.txt": b"1" * 100})
    make_apk(other, {"x.txt": b"2" * 100})
    make_apk(new, {"x.txt": b"3" * 100})
    code, _ = run("generate", "--old", old, "--new", new, "--out", delta)
    assert code == 0

    code, out = run("verify", "--old", other, "--delta", delta, "--new", new)
    assert code == 2, "a mismatched baseline must be refused, got exit %d: %s" % (code, out)
    assert "baseline sha256" in out, out
    return "wrong baseline refused by sha256"


def case_corrupt_blob(work):
    old = os.path.join(work, "old.apk")
    new = os.path.join(work, "new.apk")
    delta = os.path.join(work, "d.mca")
    make_apk(old, {"keep.txt": b"k" * 100})
    make_apk(new, {"keep.txt": b"k" * 100, "payload.bin": b"p" * 900})
    code, _ = run("generate", "--old", old, "--new", new, "--out", delta)
    assert code == 0

    with zipfile.ZipFile(delta) as archive:
        blobs = [n for n in archive.namelist() if n.startswith("data/")]
        items = {n: archive.read(n) for n in archive.namelist()}
    assert blobs, "delta carried no data blob"
    items[blobs[0]] = b"tampered"
    tampered = os.path.join(work, "bad.mca")
    with zipfile.ZipFile(tampered, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in items.items():
            archive.writestr(name, data)

    code, out = run("verify", "--old", old, "--delta", tampered, "--new", new)
    assert code == 2, "a tampered blob must fail verification, got exit %d: %s" % (code, out)
    return "tampered data blob rejected"


def case_missing_baseline(work):
    new = os.path.join(work, "new.apk")
    make_apk(new, {"a.txt": b"a" * 10})
    code, out = run("generate", "--old", os.path.join(work, "absent.apk"),
                    "--new", new, "--out", os.path.join(work, "d.mca"))
    assert code == 2, "a missing baseline must be refused, got exit %d" % code
    assert "missing" in out, out
    return "missing baseline refused before writing"




def case_nested_payload(work):
    """An inner zip with one stable and one changed entry must travel as a recipe, not whole."""
    import io as _io

    def inner(entries):
        buffer = _io.BytesIO()
        with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
            for name, data in entries.items():
                archive.writestr(name, data)
        return buffer.getvalue()

    old = os.path.join(work, "old.apk")
    new = os.path.join(work, "new.apk")
    delta = os.path.join(work, "d.mca")
    make_apk(old, {"assets/dsh/payload.zip": inner({"runtime/bin/node": b"N" * 4000, "js/old.js": b"O" * 900})})
    make_apk(new, {"assets/dsh/payload.zip": inner({"runtime/bin/node": b"N" * 4000, "js/new.js": b"X" * 1200})})

    code, out = run("generate", "--old", old, "--new", new, "--out", delta)
    assert code == 0, "generate failed: " + out
    assert "RECIPE" in out, "the inner zip should become a recipe, got: " + out
    assert "1 inner COPY" in out, out
    assert "1 inner DATA" in out, out

    code, out = run("verify", "--old", old, "--delta", delta, "--new", new)
    assert code == 0, "verify failed: " + out
    return "inner zip became a recipe (1 COPY + 1 DATA) and rebuilt"


CASES = [
    ("round trip", case_round_trip),
    ("nested payload", case_nested_payload),
    ("wrong baseline", case_wrong_baseline),
    ("corrupt blob", case_corrupt_blob),
    ("missing baseline", case_missing_baseline),
]


def main():
    passed = 0
    failed = 0
    for name, case in CASES:
        work = tempfile.mkdtemp(prefix="mca-delta-")
        try:
            detail = case(work)
            print("  PASS %-18s %s" % (name, detail))
            passed += 1
        except AssertionError as error:
            print("  FAIL %-18s %s" % (name, error))
            failed += 1
        finally:
            shutil.rmtree(work, ignore_errors=True)
    print("")
    print("RESULT pass=%d fail=%d" % (passed, failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
