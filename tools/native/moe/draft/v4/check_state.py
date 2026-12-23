"""Check state-adapter numerical parity and reject corrupt weights before use."""
from __future__ import annotations

import argparse
from pathlib import Path
import tempfile
import subprocess

import numpy as np
import torch

from state_data import verified_exe, digest, paired
from state_adapter import Adapter, RANKS, DIM, encode, decode, HEADER


@torch.no_grad()
def check_model(model, exe, folder, malformed=False):
    data = folder / "states.dat"
    rng = np.random.default_rng(887)
    x = rng.normal(size=(32, 2, DIM)).astype("<f4")
    x *= np.logspace(-2, 2, 8).astype("<f4").reshape(1, 2, 4, 1).repeat(2048, 3).reshape(1, 2, DIM)
    x.tofile(data)
    native, output = folder / "adapter.bin", folder / "output.bin"
    blob = encode(model)
    native.write_bytes(blob)
    expected = model(*torch.from_numpy(x).unbind(1))
    torch.testing.assert_close(decode(blob)(*torch.from_numpy(x).unbind(1)), expected, atol=0, rtol=0)
    subprocess.run([str(exe), "check", str(native), str(data), str(output)], check=True, timeout=120)
    actual = np.fromfile(output, "<f4").reshape(len(x), DIM)
    np.testing.assert_allclose(actual, expected.numpy(), rtol=2e-5, atol=2e-4)
    rejected = 0
    if malformed:
        probes = (b"MCASAD99" + blob[8:], blob[:-4], blob + b"!", blob[:16] + b"\xff"*4 + blob[20:],
                  blob[:HEADER.size] + np.float32(np.inf).tobytes() + blob[HEADER.size+4:])
        for i, bad in enumerate(probes):
            dest = folder / f"invalid-{i}"
            native.write_bytes(bad)
            try:
                decode(bad)
                raise AssertionError("Python accepted invalid data")
            except ValueError:
                pass
            proc = subprocess.run([str(exe), "check", str(native), str(data), str(dest)], timeout=20, capture_output=True)
            if proc.returncode != 1 or dest.exists():
                raise ValueError("invalid data reached the native adapter")
            rejected += 1
    return dict(rank=model.rank, rows=len(x), rejected=rejected,
                max_abs=float(np.max(np.abs(actual-expected.numpy()))), output_sha256=digest(output))


def main(args):
    torch.set_num_threads(2)
    torch.manual_seed(901)
    exe = verified_exe(args.build, "state_contest")
    rows = []
    for rank in RANKS:
        model = Adapter(rank).eval()
        with torch.no_grad():
            for p in model.parameters():
                p.add_(torch.randn_like(p) * .009)
        with tempfile.TemporaryDirectory(dir=args.build.parent) as tmp:
            rows.append(check_model(model, exe, Path(tmp), True))
        print(rows[-1], flush=True)
    paired.write_new_json(args.out, dict(build=digest(args.build), code=digest(Path(__file__)), rows=rows))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--build", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    main(p.parse_args())
