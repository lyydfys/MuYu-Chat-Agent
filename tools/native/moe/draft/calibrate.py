"""Fit the Q4_0 draft proposal distribution on offline DFlash2 teacher traces."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import struct
import tempfile

import numpy as np
from scipy.optimize import minimize
from scipy.special import log_softmax

SOURCE = '6ed0de7ebe677e274b49ef488b6ae09e33260f4f680ed5b0cd93d88d6bcaa98b'
TEMP = 0.6
RANK = 256
K = 16
RECORD = np.dtype([("task", "<i4"), ("step", "<i4"), ("pred", "<i4"),
                   ("tokens", "<i4", K), ("unary", "<f4", K), ("score", "<f4", K),
                   ("p", "<f4", K), ("gate", "<f4", RANK)])
TENSORS = ("selector_hidden.weight", "selector_predecessor.weight", "selector_successor.weight")


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(ok, error):
    if not ok:
        raise ValueError(error)


def trace(path):
    raw = path.read_bytes()
    require(raw[:8] == b"MCADF2V1" and len(raw) > 8 and (len(raw)-8) % RECORD.itemsize == 0,
            "incomplete or incompatible teacher trace")
    data = np.frombuffer(raw, dtype=RECORD, offset=8)
    require(np.all((data["step"] >= 0) & (data["step"] < 5)), "draft position")
    require(np.all(np.diff(np.sort(data["tokens"], axis=1), axis=1) > 0), "duplicate candidates")
    for field in ("tokens", "pred"):
        require(np.all((data[field] >= 0) & (data[field] < 248320)), "out-of-range token")
    for field in ("unary", "score", "gate", "p"):
        require(np.isfinite(data[field]).all(), "nonfinite " + field)
    require(np.all(data["p"] >= 0) and np.all(data["p"].sum(axis=1) <= 1.00001),
            "invalid soft label")
    return data


def layout(path):
    # Parse only after checking the exact supported GGUF, never infer offsets from a filename.
    require(digest(path) == SOURCE, "Q4_0 draft GGUF does not match the required SHA-256")
    import gguf
    reader = gguf.GGUFReader(str(path))
    f = reader.get_field("dflash.logit_scale")
    require(f.contents() == 1.0 and f.types == [gguf.GGUFValueType.FLOAT32], "logit scale")
    offset = f.offset + sum(x.nbytes for x in f.parts[:f.data[0]])
    tensors = {t.name: t for t in reader.tensors}
    offsets = {}
    for name in TENSORS:
        t = tensors[name]
        shape = [2048, RANK] if name == TENSORS[0] else [RANK, 248320]
        require(t.tensor_type.name == "Q8_0" and t.shape.tolist() == shape, name)
        offsets[name] = int(t.data_offset)
    return int(offset), offsets


def rows(path, start, indices):
    weights = np.memmap(path, mode="r", dtype=np.uint8, offset=start, shape=(248320, 8, 34))
    data = weights[indices]
    d = data[..., :2].copy().view("<f2").astype(np.float32)
    return (d * data[..., 2:].view("i1")).reshape(indices.shape + (RANK,))


def features(path, offsets, samples):
    pred = rows(path, offsets[TENSORS[1]], samples["pred"])
    nxt = rows(path, offsets[TENSORS[2]], samples["tokens"])
    components = nxt * (pred * samples["gate"])[:, None, :]
    delta = samples["score"] - samples["unary"]
    error = float(np.max(np.abs(components.sum(axis=2) - delta)))
    require(error < 0.01, f"reconstructed selector error {error} exceeds tolerance")
    return components, error


def fit(data, components, l2, objective):
    # theta = unary multiplier, common selector multiplier, optional per-channel adjustment.
    features = np.stack([data["unary"], data["score"] - data["unary"]], axis=-1)
    if l2 is not None:
        features = np.concatenate((features, components), axis=2)
    features = np.ascontiguousarray((features - features.mean(axis=1, keepdims=True)) / TEMP)
    p = data["p"].astype("f8")
    n = len(p)
    x0 = np.zeros(features.shape[2])
    x0[:2] = 1.0
    reg = np.full(len(x0), l2 or 0.0)
    reg[:2] = 0.001

    def evaluate(x):
        logq = log_softmax(np.einsum("ijk,k->ij", features, x), axis=1)
        q = np.exp(logq)
        ce = -(p * logq).sum()
        grad = q * p.sum(axis=1, keepdims=True) - p
        if objective == "overlap":
            # Smooth total variation on the proposal support. The target's missing
            # mass is a constant. A small CE term keeps the fit well conditioned.
            diff = q - p
            dist = np.sqrt(diff * diff + 1e-6)
            g = diff / dist
            cost = 0.5 * dist.sum() + 0.035 * ce
            grad = 0.5 * q * (g - (q*g).sum(axis=1, keepdims=True)) + 0.035 * grad
        else:
            cost = ce
        shift = x - x0
        loss = cost / n + 0.5 * np.dot(reg, shift * shift)
        d = np.einsum("ij,ijk->k", grad, features) / n + reg * shift
        return loss, d

    result = minimize(evaluate, x0, method="L-BFGS-B", jac=True,
                      bounds=[(0.55, 1.85), (0.55, 1.85)] + [(-0.4, 0.4)]*(len(x0)-2),
                      options={"maxiter": 120, "ftol": 1e-10, "gtol": 1e-7})
    require(result.success, str(result.message))
    scales = np.full(RANK, result.x[1])
    if l2 is not None:
        scales += result.x[2:]
    return float(result.x[0]), scales


def score(samples, components, unary, scale):
    scores = samples["unary"] * unary + np.einsum("ijk,k->ij", components, scale)
    p = samples["p"]
    logq = log_softmax(scores / TEMP, axis=1)
    q = np.exp(logq)
    overlap = np.minimum(p, q).sum(axis=1)
    return {"rows": len(p), "target_mass": float(p.sum(axis=1).mean()),
            "expected_overlap": float(overlap.mean()),
            "top1_target_probability": float(p[np.arange(len(p)), q.argmax(axis=1)].mean()),
            "cross_entropy_on_support": float(-(p * logq).sum() / len(p)),
            "by_step": [float(overlap[samples["step"] == i].mean())
                        if np.any(samples["step"] == i) else None for i in range(5)]}


def exported_scales(source, start, scale):
    blocks = np.memmap(source, dtype=np.uint8, mode="r", offset=start, shape=(RANK, 64, 34))
    old = blocks[..., :2].copy().view("<f2").reshape(RANK, 64).astype("f8")
    new = (old * scale[:, None]).astype("<f2")
    require(np.isfinite(new).all() and np.all((new == 0) == (old == 0)), "scale overflow or underflow")
    # Least-squares multiplier after rounding Q8_0 block scales to half precision.
    effective = np.sum(old * new, axis=1) / np.sum(old * old, axis=1)
    require(np.isfinite(effective).all(), "invalid hidden channel")
    encoded = np.array(blocks)
    encoded[..., :2] = new.view(np.uint8).reshape(RANK, 64, 2)
    return encoded.tobytes(), effective


def export(source, out, scale_offset, hidden_offset, unary, encoded):
    require(not out.exists() and source.resolve() != out.resolve(), "refusing to overwrite weights")
    with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as f:
        tmp = Path(f.name)
    try:
        shutil.copyfile(source, tmp)
        original = []
        edits = [(scale_offset, struct.pack("<f", unary)), (hidden_offset, encoded)]
        with tmp.open("r+b") as stream:
            for offset, blob in edits:
                stream.seek(offset)
                original.append(stream.read(len(blob)))
                stream.seek(offset)
                stream.write(blob)
        require(original[0] == struct.pack("<f", 1.0), "unexpected logit scale offset")
        # Reverse just the intended changes in a streaming hash. All other bytes must match.
        check = hashlib.sha256()
        with tmp.open("rb") as stream:
            for (offset, blob), old in zip(edits, original):
                check.update(stream.read(offset - stream.tell()))
                require(stream.read(len(blob)) == blob, "write verification failed")
                check.update(old)
            for chunk in iter(lambda: stream.read(1 << 20), b""):
                check.update(chunk)
        require(check.hexdigest() == SOURCE, "unexpected tensor or metadata change")
        os.link(tmp, out)
    finally:
        tmp.unlink(missing_ok=True)


def train(source, records, out):
    report = out.with_suffix(".json")
    require(not out.exists() and not report.exists(), "choose a new output")
    data = trace(records)
    tasks = np.unique(data["task"])
    require(np.array_equal(tasks, np.arange(18)), "expected all 18 disjoint prompts")
    require(np.all(np.bincount(data["task"]) >= 128), "too few examples for one or more tasks")
    scale_offset, offsets = layout(source)
    x, error = features(source, offsets, data)
    masks = {"train": data["task"] < 12, "validation": (data["task"] >= 12) & (data["task"] < 15),
             "test": data["task"] >= 15}
    summary = {"base_sha256": SOURCE, "trace_sha256": digest(records),
               "prompts_sha256": digest(Path(__file__).with_name("prompts.txt")),
               "max_reconstruction_error": error, "temperature": TEMP,
               "original": {}, "candidates": {}}
    for key, mask in masks.items():
        summary["original"][key] = score(data[mask], x[mask], 1., np.ones(RANK))
    train_rows, val = masks["train"], masks["validation"]
    best = -math.inf
    selected = None
    for kind in ("ce", "overlap"):
        for penalty in (None, 0.02, 0.002):
            u, scales = fit(data[train_rows], x[train_rows], penalty, kind)
            u = float(np.float32(u))
            encoded, rounded = exported_scales(source, offsets[TENSORS[0]], scales)
            metrics = score(data[val], x[val], u, rounded)
            name = f"{kind}-{penalty}"
            summary["candidates"][name] = metrics
            if metrics["expected_overlap"] > best:
                best = metrics["expected_overlap"]
                selected = name, u, rounded, encoded
    name, u, rounded, encoded = selected
    summary.update(selected=name, unary=u, gate_multipliers=rounded.tolist())
    summary["calibrated"] = {key: score(data[mask], x[mask], u, rounded) for key, mask in masks.items()}
    export(source, out, scale_offset, offsets[TENSORS[0]], u, encoded)
    summary["output_sha256"] = digest(out)
    summary["source"] = "fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k"
    summary["license_metadata"] = "Apache-2.0"
    with report.open("x", encoding="utf-8") as f:
        json.dump(summary, f, indent=2, allow_nan=False)
    print(name, u, float(rounded.mean()), summary["output_sha256"])
    for key in masks:
        before, after = (summary[s][key] for s in ("original", "calibrated"))
        print(key, before["rows"], before["expected_overlap"], after["expected_overlap"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("source", "records", "out"):
        parser.add_argument(arg, type=Path)
    train(**vars(parser.parse_args()))
