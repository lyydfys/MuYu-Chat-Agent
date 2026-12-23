"""Export an independently trained prefix draft and compare native probabilities."""

from __future__ import annotations

import argparse
import json
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "training"))
sys.path.insert(1, str(HERE.parent))
from data import Task
from induction import TransitionGRU
from prefix_model import PrefixGRU
from prefix_objective import predict, prepare
from provenance import sha

ORDER = (
    "embed.weight",
    "encode.weight",
    "encode.bias",
    "norm.weight",
    "norm.bias",
    "cell.weight_ih",
    "cell.weight_hh",
    "cell.bias_ih",
    "cell.bias_hh",
    "post.weight",
    "post.bias",
    "output.weight",
    "output.bias",
    "key.weight",
    "query.weight",
    "null.weight",
    "null.bias",
    "match",
    "distance",
    "horizon",
)
TRANSITION = (
    "address.weight",
    "word_address.weight",
    "readout.weight",
    "reuse.weight",
    "reuse.bias",
    "strength",
    "sharpness",
    "align.weight",
    "align.bias",
)
VOCAB = 248320


def load_prefix(path, *, feature_source="stream_mean"):
    card = json.loads(path.with_suffix(".json").read_text(encoding="utf-8"))
    if not (
        card.get("architecture") in ("MCA-PrefixGRU-V3", "MCA-TransitionGRU-V3")
        and card.get("initialization") == "random from seed; no parent model"
        and card.get("competitor_weights_used") is False
        and card.get("competitor_trajectories_used") is False
        and card.get("blind_used") is False
        and feature_source in ("stream_mean", "attn_mix")
        and card.get("feature_source", "stream_mean") == feature_source
        and card.get("weights_sha256") == sha(path)
    ):
        raise ValueError("prefix draft provenance mismatch")
    state = torch.load(path, weights_only=True, map_location="cpu")
    if not (
        state["architecture"] == card["architecture"]
        and state["config"] == card["config"]
        and state["seed"] == card["seed"]
        and state["epoch"] == card["selected_epoch"]
        and state.get("feature_source", "stream_mean") == feature_source
    ):
        raise ValueError("inconsistent training card")
    cls = (
        TransitionGRU if state["architecture"] == "MCA-TransitionGRU-V3" else PrefixGRU
    )
    model = cls(**state["config"]).eval()
    model.load_state_dict(state["model"])
    model.feature_source = feature_source
    return model, state["vocab_ids"].numpy(), card


def encode(path, model, ids):
    sd = model.state_dict()
    transition = isinstance(model, TransitionGRU)
    source = getattr(model, "feature_source", "stream_mean")
    if source not in ("stream_mean", "attn_mix") or (source == "attn_mix" and not transition):
        raise ValueError("incompatible prefix feature source")
    tag = b"MCAPFX02" if transition else b"MCAPFX01"
    if source == "attn_mix":
        tag = b"MCAPFX03"
    order = ORDER + TRANSITION if transition else ORDER
    if (
        set(sd) != set(order) | {"align.weight", "align.bias"}
        or ids.shape != (model.vocab,)
        or ids.dtype != np.int32
        or ids.min() < 0
        or ids.max() >= VOCAB
        or not np.all(np.diff(ids) > 0)
    ):
        raise ValueError("invalid prefix draft layout")
    with path.open("xb") as stream:
        stream.write(
            struct.pack(
                "<8s6i",
                tag,
                len(ids),
                model.cell.hidden_size,
                model.embed.embedding_dim,
                model.key.out_features,
                VOCAB,
                10240,
            )
        )
        stream.write(ids.astype("<i4", copy=False).tobytes())
        for name in order:
            value = sd[name].float().contiguous().numpy()
            if not np.isfinite(value).all() or np.abs(value).max() >= 1.0e4:
                raise ValueError(f"invalid weights in {name}")
            stream.write(value.astype("<f4", copy=False).tobytes())


@torch.no_grad()
def parity(exe, native, model, ids, powers=(1.0,) * 5):
    rng = np.random.default_rng(809)
    local = np.full(VOCAB, -1, dtype=np.int32)
    local[ids] = np.arange(len(ids))
    missing = np.flatnonzero(local < 0)[-1]
    expected = []
    with tempfile.TemporaryDirectory(dir=native.parent) as work:
        src, dst = Path(work) / "fixture", Path(work) / "result"
        with src.open("xb") as stream:
            stream.write(struct.pack("<i", 20))
            for size in (13, 7):
                tokens = rng.choice(ids, size=size + 5)
                tokens[1] = tokens[4] = tokens[6] = missing
                tokens[2] = tokens[5] = tokens[0]
                features = rng.normal(size=(len(tokens), 10240)).astype("<f4")
                t = Task(
                    "fixture",
                    0,
                    tokens,
                    tokens[:, None],
                    np.ones((len(tokens), 1), dtype="f4"),
                    features,
                )
                item = prepare(t, local, len(ids), "cpu")
                q = predict(model, item)[2].numpy()
                if tuple(powers) != (1.0,) * 5:
                    q = q.astype(np.float64) ** np.asarray(powers)[:, None, None]
                    q /= q.sum(axis=-1, keepdims=True)
                for i in range(size):
                    stream.write(struct.pack("<i", int(i == 0)))
                    stream.write(features[i].tobytes())
                    stream.write(tokens[i : i + 5].astype("<i4").tobytes())
                    for j in range(5):
                        expected.append(q[j, i])
        subprocess.run([str(exe), str(native), str(src), str(dst)], check=True)
        error = 0.0
        with dst.open("rb") as stream:
            for reference in expected:
                (length,) = struct.unpack("<i", stream.read(4))
                if not len(ids) <= length <= len(ids) + 1:
                    raise ValueError("unexpected support")
                pairs = np.frombuffer(
                    stream.read(length * 8), dtype=[("id", "<i4"), ("p", "<f4")]
                )
                if not np.array_equal(pairs["id"][: len(ids)], ids) or (
                    length > len(ids) and pairs["id"][-1] != missing
                ):
                    raise ValueError("bad ID ordering")
                values = np.zeros_like(reference)
                values[: len(ids)] = pairs["p"][: len(ids)]
                if length > len(ids):
                    values[len(ids) + 1] = pairs["p"][-1]
                np.testing.assert_allclose(values, reference, rtol=1.0e-4, atol=1.0e-5)
                if (
                    values.argmax() != reference.argmax()
                    or abs(values.sum() - 1.0) > 1.0e-5
                ):
                    raise ValueError("top token or mass changed")
                error = max(error, float(np.abs(values - reference).max()))
            if stream.read(1):
                raise ValueError("trailing probability data")
        with native.open("rb") as stream:
            prefix = stream.read(256)
        for i, data in enumerate(
            (
                b"old",
                prefix,
                prefix[:8] + bytes(24),
                prefix[:32] + bytes(8) + prefix[40:],
            )
        ):
            bad = Path(work) / f"bad-{i}"
            bad.write_bytes(data)
            status = subprocess.run(
                [str(exe), str(bad), str(src), str(bad.with_suffix(".res"))],
                capture_output=True,
                check=False,
            )
            if status.returncode != 1:
                raise ValueError("bad model accepted")
    return {
        "distributions": len(expected),
        "top_equal": True,
        "max_abs": error,
        "rejected": 4,
    }


def export(path, receipt):
    build = json.loads(receipt.read_text(encoding="utf-8-sig"))
    if not build or any(sha(x["Path"]) != x["Hash"].lower() for x in build):
        raise ValueError("stale native build inputs")
    exe = Path(build[1]["Path"])
    if (
        exe.stem not in ("check-prefix", "check-prefix-r4", "check-prefix-r4cal")
        or exe.suffix != ".exe"
    ):
        raise ValueError("wrong prefix checker")
    powers = build[1]["Powers"] if exe.stem != "check-prefix" else [1.0] * 5
    if len(powers) != 5 or not all(np.isfinite(x) and x > 0 for x in powers):
        raise ValueError("invalid calibration powers")
    model, ids, card = load_prefix(path)
    dest = path.with_suffix(".mca")
    proof = path.with_suffix(".export.json")
    if dest.exists() or proof.exists():
        raise FileExistsError(dest)
    torch.set_num_threads(1)
    with tempfile.TemporaryDirectory(dir=dest.parent) as work:
        pending = Path(work) / "draft.mca"
        encode(pending, model, ids)
        validation = parity(exe, pending, model, ids, powers)
        report = {
            "format": "MCAPFX02" if isinstance(model, TransitionGRU) else "MCAPFX01",
            "source": card["weights_sha256"],
            "native": sha(pending),
            "card": sha(path.with_suffix(".json")),
            "source_code": sha(__file__),
            "checker": sha(exe),
            "powers": powers,
            "build": sha(receipt),
            "validation": validation,
            "bytes": pending.stat().st_size,
        }
        pending.rename(dest)
    with proof.open("x") as stream:
        json.dump(report, stream, indent=2, allow_nan=False)
    print(report, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument(
        "--build",
        type=Path,
        default=Path(".verify/qwen4-mobile/exp13/check-prefix-build.json"),
    )
    opts = parser.parse_args()
    export(opts.checkpoint, opts.build)
