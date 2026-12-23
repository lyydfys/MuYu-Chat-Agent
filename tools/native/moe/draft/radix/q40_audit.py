"""Rebuild trained parameters and check their GGML-decoded values, without running inference."""
from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
import torch
from safetensors import safe_open

from radix_model import BF16_SHA, Q8_SHA, names, digest, require_hash, read_json, save_json, gguf
from package_radix import updates
from q40_model import PILOT_SHA, trainable
from q40_fit import restore, script_hashes
from q40_package import POLICY, CANDIDATE, FIXED, FIELD, Q4


@torch.no_grad()
def scale_stats(file):
    stats = {}
    with safe_open(file, framework="pt", device="cpu") as f:
        if f.metadata() != {"source": BF16_SHA, "specialization": PILOT_SHA}:
            raise ValueError("wrong adaptation source")
        for key in f.keys():
            values = f.get_tensor(key)
            if values.dtype != torch.float32 or values.shape[1:] != (1,) or not values.isfinite().all():
                raise ValueError("invalid learned scale " + key)
            stats[key] = dict(blocks=values.numel(), changed=int((values != 0).sum()),
                              saturated=int((values.abs() >= .2).sum()), rms=float(values.square().mean().sqrt()))
    if len(stats) != 49 or not all(v["changed"] for v in stats.values()):
        raise ValueError("incomplete adaptation")
    return stats


@torch.no_grad()
def expected_weights(trunk, selector):
    for name, w in trunk.net.named_parameters():
        trained = trunk.delta[trunk.alias(name)]() if w.ndim == 2 else w
        yield names()[name][1], trained
    yield names()["gate"][1], selector.gate()
    for key in ("pred", "succ"):
        rows = selector.fixed[key].clone()
        rows.index_copy_(0, selector.ids, selector.rows[key]())
        yield names()[key][1], rows


def check_decoded(raw, weights, kind):
    """Decode with gguf-py, independent of the CUDA packing code."""
    if tuple(raw.shape[:-1]) != tuple(weights.shape[:-1]):
        raise ValueError("incompatible rank or leading shape")
    for i in range(0, len(raw), 512):
        dst = torch.from_numpy(gguf.dequantize(raw[i:i+512], kind).copy()).bfloat16()
        if not torch.equal(dst, weights[i:i+512].cpu()):
            raise ValueError("GGML readback differs from adapted training weights")


def audit(directory, package, out):
    cfg = read_json(directory / "config.json")
    best = read_json(directory / "best.json")
    proof = read_json(package / "model.json")
    if (proof["output"] != CANDIDATE or proof["fallback"]["output"] != FIXED
            or proof["fallback"]["payload_sha256"] != proof["payload_sha256"]
            or proof["policy"] != POLICY or proof["fallback"]["policy"] is not None
            or proof["source"] != BF16_SHA or proof["original_q8"] != Q8_SHA
            or proof["checkpoint"] != best or cfg["scripts"] != script_hashes()
            or best["scales"] != f"scales-{best['epoch']:02d}.safetensors"):
        raise ValueError("receipt mismatch")
    require_hash(directory / "config.json", proof["recipe"])
    require_hash(package / "training.json", proof["recipe"])
    require_hash(package / FIXED, proof["fallback"]["sha256"])
    require_hash(package / CANDIDATE, proof["sha256"])
    scales = directory / best["scales"]
    require_hash(scales, best["scale_sha256"])
    stats = scale_stats(scales)
    if sum(v["blocks"] for v in stats.values()) != cfg["params"]:
        raise ValueError("parameter count")
    pilot = Path(cfg["args"]["root"]) / "pilot"
    rows = updates(pilot)[1]
    trunk, selector = trainable(pilot, rows)[:2]
    restore(trunk, selector, scales)
    gg = gguf.GGUFReader(package / CANDIDATE)
    if gg.get_field(FIELD).contents() != POLICY:
        raise ValueError("wrong policy")
    tensors = {t.name: t for t in gg.tensors}
    count, elements = 0, 0
    for name, expected in expected_weights(trunk, selector):
        t = tensors.pop(name)
        kind = Q4 if expected.ndim == 2 else gguf.GGMLQuantizationType.F32
        if t.tensor_type != kind:
            raise ValueError("unexpected matrix type")
        check_decoded(t.data, expected, kind)
        count += 1
        elements += expected.numel()
    if tensors or count != 81 or elements != 395158784:
        raise ValueError("incomplete model")
    result = dict(gguf=proof["sha256"], script=digest(Path(__file__)), trainable=cfg["params"],
                  changed=sum(v["changed"] for v in stats.values()), saturated=sum(v["saturated"] for v in stats.values()),
                  tensors_decoded=count, matched_bf16_values=elements, details=stats)
    save_json(out, result)
    print({k: v for k, v in result.items() if k != "details"})


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("directory", type=Path)
    cli.add_argument("package", type=Path)
    cli.add_argument("--out", type=Path, required=True)
    args = cli.parse_args()
    torch.set_num_threads(2)
    audit(args.directory, args.package, args.out)

