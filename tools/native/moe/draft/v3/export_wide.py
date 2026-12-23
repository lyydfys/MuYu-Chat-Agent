"""Fixed-layout float export and C++ vs PyTorch logit equivalence."""

import argparse
import importlib
import json
import os
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
import torch
from safetensors.torch import save_file

TRAINING = Path(__file__).resolve().parent / "training"
sys.path.insert(0, str(TRAINING))
sys.path.insert(1, ".verify/qwen4-mobile/exp12")
model_module = importlib.import_module("model")
provenance_module = importlib.import_module("provenance")
WORK = Path(
    os.environ.get(
        "MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data"
    )
)
RenewalGRU = model_module.RenewalGRU
freeze_weights = provenance_module.freeze_weights
sha = provenance_module.sha

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"

ORDER = [
    "embedding.weight",
    "feature_norm.weight",
    "feature_norm.bias",
    "context.weight",
    "context.bias",
    "cell.weight_ih",
    "cell.weight_hh",
    "cell.bias_ih",
    "cell.bias_hh",
    "state_norm.weight",
    "state_norm.bias",
    "output.weight",
    "output.bias",
]


def encode(m, ids, dest):
    w = freeze_weights(m)
    if (
        set(w) != set(ORDER)
        or len(ids) != m.vocab
        or ids.min() < 0
        or ids.max() >= 248320
        or not np.all(np.diff(ids) > 0)
    ):
        raise ValueError("invalid checkpoint")
    with dest.open("xb") as f:
        f.write(
            struct.pack(
                "<8s5i",
                b"MCARGU01",
                10240,
                len(ids),
                m.embedding.embedding_dim,
                m.context.out_features,
                248320,
            )
        )
        f.write(ids.astype("<i4").tobytes())
        for key in ORDER:
            x = w[key]
            if x.dtype != torch.float32 or not torch.isfinite(x).all():
                raise ValueError("bad weights")
            f.write(x.contiguous().numpy().astype("<f4", copy=False).tobytes())


@torch.no_grad()
def check(m, ids, path, exe):
    rng = np.random.default_rng(454)
    local = np.full(248320, -1, dtype="i8")
    local[ids] = np.arange(len(ids))
    x = rng.normal(size=(4, 10240)).astype("<f4")
    anchors = ids[rng.integers(len(ids), size=(4, 5))].astype("<i4")
    anchors[0, 3] = np.flatnonzero(local == -1)[-1]
    expected = m(
        torch.from_numpy(x), torch.from_numpy(anchors), torch.from_numpy(local)
    ).numpy()
    with tempfile.TemporaryDirectory(dir=WORK, prefix="renewal-test-") as tmp:
        src = Path(tmp) / "in"
        dest = Path(tmp) / "out"
        with src.open("xb") as f:
            for a, t in zip(x, anchors):
                f.write(a.tobytes() + t.tobytes())
        subprocess.run([str(exe), str(path), str(src), str(dest)], check=True)
        got = np.fromfile(dest, "<f4").reshape(expected.shape)
        np.testing.assert_allclose(expected, got, rtol=2.0e-4, atol=2.0e-4)
        for i, b in enumerate(
            [
                b"OLD",
                path.read_bytes()[:200],
                path.read_bytes()[:32] + b"\x00" * 8,
                path.read_bytes()[:32796] + struct.pack("<f", float("nan")),
            ]
        ):
            bad = Path(tmp) / f"bad{i}"
            bad.write_bytes(b)
            run = subprocess.run(
                [str(exe), str(bad), str(src), str(bad.with_suffix(".out"))],
                capture_output=True,
                check=False,
            )
            if run.returncode != 1:
                raise ValueError("invalid file accepted")
        return {
            "max_abs": float(np.abs(got - expected).max()),
            "top_equal": bool(np.array_equal(got.argmax(-1), expected.argmax(-1))),
            "n_logits": int(got.size),
            "malformed_rejected": 4,
        }


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--checkpoint", type=Path)
    a = p.parse_args()
    torch.manual_seed(339)
    torch.set_num_threads(1)
    meta = json.loads(
        (ROOT / "check_renewal-wide-build.json").read_text(encoding="utf-8-sig")
    )
    binary = next(x for x in meta if str(x["Path"]).endswith("check_renewal-wide.exe"))
    exe = Path(binary["Path"])
    if sha(exe) != binary["Hash"].lower():
        raise ValueError("binary changed")
    if a.checkpoint is None:
        ids = np.arange(16384, dtype="i4")
        m = RenewalGRU(len(ids)).eval()
        with tempfile.TemporaryDirectory(dir=WORK) as tmp:
            dest = Path(tmp) / "mini.mca"
            encode(m, ids, dest)
            print(check(m, ids, dest, exe))
        return
    path = a.checkpoint
    parent = json.loads(path.with_suffix(".json").read_text())
    if parent["weights_sha256"] != sha(path):
        raise ValueError("checkpoint changed")
    state = torch.load(path, map_location="cpu", weights_only=True)
    if state["architecture"] != "MCA-RenewalGRU-V3":
        raise ValueError("bad architecture")
    ids = state["vocab_ids"].numpy()
    m = RenewalGRU(len(ids), state["embedding"], state["width"]).eval()
    m.load_state_dict(state["model"])
    dest = path.with_suffix(".mca")
    safe = path.with_suffix(".safetensors")
    if safe.exists():
        raise FileExistsError(safe)
    encode(m, ids, dest)
    verified = check(m, ids, dest, exe)
    if not verified["top_equal"]:
        raise ValueError("native CPU top-1 mismatch")
    save_file(
        {**freeze_weights(m), "vocab_ids": state["vocab_ids"]},
        str(safe),
        metadata={"architecture": state["architecture"], "parent": sha(path)},
    )
    out = {
        "validation": verified,
        "vocabulary": len(ids),
        "source": sha(path),
        "native": sha(dest),
        "safetensors": sha(safe),
        "native_bytes": dest.stat().st_size,
        "source_code": sha(Path(__file__)),
        "checker": sha(exe),
    }
    with path.with_suffix(".export.json").open("x") as f:
        json.dump(out, f, indent=2)
    print(out)


if __name__ == "__main__":
    main()
