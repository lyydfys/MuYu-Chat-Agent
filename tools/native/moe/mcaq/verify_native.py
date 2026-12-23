"""Cross-check a host checker and optional Android output against NumPy."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import overlay
from teacher import REVISION


def expected(path, hashes):
    with overlay.Reader(path, hashes, REVISION) as reader:
        for layer, expert in sorted(reader.entries):
            for part, w in enumerate(reader.read(layer, expert)):
                digest = hashlib.sha256(w.astype("<f4", copy=False).tobytes()).hexdigest()
                yield f"{layer} {expert} {part} {digest}"


def check_bad_input(checker, path, binding, error):
    result = subprocess.run([checker, path, binding], capture_output=True, text=True)
    if result.returncode != 1 or error not in result.stderr:
        raise ValueError(f"Expected checker failure for {error}")


def negative_cases(checker, path, hashes, binding):
    check_bad_input(checker, path, "0"*168, "wrong version")
    with tempfile.TemporaryDirectory() as tmp:
        sample = Path(tmp)/"bad.mcaq"
        with overlay.Reader(path, hashes, REVISION) as reader:
            key = next(iter(reader.entries))
            overlay.write(sample, hashes, REVISION, 1, [(*key, *reader.packed(*key))])
        payload = bytearray(sample.read_bytes())
        for offset, reason in ((-1, "payload digest"), (132, "directory digest")):
            payload[offset] ^= 1
            sample.write_bytes(payload)
            check_bad_input(checker, sample, binding, reason)
            payload[offset] ^= 1
        sample.write_bytes(payload[:-1])
        check_bad_input(checker, sample, binding, "length mismatch")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("overlay", type=Path)
    ap.add_argument("checker", type=Path)
    ap.add_argument("--android-output", type=Path)
    args = ap.parse_args()
    proof = Path(__file__).resolve().parents[1]/"baselines/qwen4-hybrid/measured.json"
    assets = json.loads(proof.read_bytes())["assets"]
    hashes = [assets["primary"], assets["secondary"]]
    binding = "".join(hashes) + REVISION
    checker = args.checker.resolve()
    lines = list(expected(args.overlay, hashes))
    actual = subprocess.check_output([checker, args.overlay, binding], text=True)
    if actual.splitlines() != lines:
        raise ValueError("Host projection mismatch")
    if args.android_output and args.android_output.read_text(encoding="utf-8-sig").splitlines() != lines:
        raise ValueError("Android projection mismatch")
    negative_cases(checker, args.overlay, hashes, binding)
    print(json.dumps(dict(projections=len(lines), androidChecked=bool(args.android_output),
                          negativeCases=4)))


if __name__ == "__main__":
    main()
