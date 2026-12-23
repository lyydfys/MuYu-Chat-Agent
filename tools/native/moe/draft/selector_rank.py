"""Offline Code v2 selector size and prefix-distribution experiments.

The predecessor is a target token. Only the successor is indexed by d2t.
Score the recorded conditional prefix, without claiming counterfactual tokens.
"""
from pathlib import Path
import argparse
import hashlib
import json

import numpy as np
from scipy.special import softmax

from calibrate import TEMP, digest, require
import rejection_trace as tr
import reranker
import selector

TRAIN_SHA = "47134d740d954a66f3d6668cf700dec967dcb4b445ad9a8a8056de393f804a15"


def index_map(mapping, size):
    require(mapping.ndim == 1 and mapping.dtype.kind == "i" and len(mapping) > 0,
            "invalid draft to target map")
    require(mapping.min() >= 0 and mapping.max() < size and
            len(np.unique(mapping)) == len(mapping), "duplicate or out-of-range token")
    index = np.full(size, -1, dtype=np.int32)
    index[mapping] = np.arange(len(mapping))
    return index


def prepare(source, rows):
    import gguf
    require(digest(source) == reranker.BASE, "expected original Code v2")
    reader = gguf.GGUFReader(source)
    t = {v.name: v for v in reader.tensors}
    ids = t["d2t"].data
    p, s = [t["selector_" + name + ".weight"] for name in ("predecessor", "successor")]
    require(len(ids) == 32768 and p.data.shape == s.data.shape == (248320, 272)
            and p.tensor_type.name == s.tensor_type.name == "Q8_0", "wrong selector layout")
    index = index_map(ids, len(p.data))
    local = index[rows["tokens"]]
    require(np.all(local >= 0), "successor outside d2t")
    compact = s.data[ids]
    for i in range(0, len(ids), 256):
        sl = slice(i, i + 256)
        require(np.array_equal(compact[sl], s.data[ids[sl]]), "compact table altered a row")
    require(np.array_equal(compact[local], s.data[rows["tokens"]]), "local row mismatch")
    prev = selector.decode(p.data[rows["pred"]].reshape(-1, 8, 34))
    nxt = selector.decode(compact[local].reshape(len(rows), 16, 8, 34))
    recovered = logits(rows, prev, nxt, rows["gate"])
    max_error = float(np.max(np.abs(recovered - rows["score"])))
    require(max_error < 1e-4, "original Q8 proposal reconstruction failed")
    foreign = index[rows["pred"]] < 0
    require(not np.any(foreign & (rows["step"] != 0)), "unexpected off-list successor")
    evidence = dict(all_successor_rows=len(ids), outside_anchor_rows=int(foreign.sum()),
                    compact_successor_bytes=compact.nbytes, old_successor_bytes=s.data.nbytes,
                    saved_bytes=s.data.nbytes - compact.nbytes, raw_row_matches=int(local.size),
                    reconstruction_max_abs=max_error, compact_sha256=hashlib.sha256(compact).hexdigest())
    return prev, nxt, evidence


def logits(rows, prev, nxt, gate):
    return rows["unary"] + np.einsum("ij,ikj->ik", prev * gate, nxt)


def quantized(x):
    import gguf
    kind = gguf.GGMLQuantizationType.Q4_0
    require(x.shape[-1] % 32 == 0 and np.isfinite(x).all(), "invalid Q4 input")
    return gguf.dequantize(gguf.quantize(np.ascontiguousarray(x, dtype="f4"), kind), kind)


def metrics(rows, score):
    require(score.shape == rows["score"].shape and np.isfinite(score).all(), "invalid logits")
    q = softmax(score / TEMP, axis=-1)
    overlap = np.minimum(rows["p"], q).sum(1)
    shift = .5 * np.abs(q - rows["q"]).sum(1)
    tasks = np.unique(rows["task"])
    by_task = [float(overlap[rows["task"] == t].mean()) for t in tasks]
    first = rows["step"] == 0
    return dict(rows=len(rows), macro_overlap=float(np.mean(by_task)), by_task=by_task,
                first_overlap=float(overlap[first].mean()), mean_tv_to_baseline=float(shift.mean()),
                top1_same=float(np.mean(q.argmax(1) == rows["q"].argmax(1))))


def weights(rows):
    require(set(rows["task"]) == set(range(4)), "only train groups may select rank or fit")
    n = np.bincount(rows["task"])[rows["task"]]
    weight = (.55 * rows["q"] + .35 * rows["p"] + .1 / rows["q"].shape[1]) / n[:, None]
    return weight / weight.sum()


def centered(values, weight):
    w = weight / weight.sum(1, keepdims=True)
    return values - np.einsum("ij,ijk->ik", w, values)[:, None, :]


def select_channels(rows, prev, nxt, rank):
    """Pivoted regression on centered pair scores, using train-only statistics."""
    require(rank in (32, 64, 128, 256), "invalid rank")
    w = weights(rows).astype("f8")
    x = (prev * rows["gate"])[:, None, :] * nxt
    x = (centered(x, w) * np.sqrt(w[..., None])).reshape(-1, x.shape[-1])
    gram = x.T @ x
    rhs = gram.sum(1)
    pivots = []
    for _ in range(rank):
        diagonal = np.diag(gram)
        quality = np.square(rhs) / diagonal.clip(min=1.e-15)
        quality[pivots] = -np.inf
        i = int(np.argmax(quality))
        pivots.append(i)
        column = gram[:, i].copy()
        scale = max(1.e-15, diagonal[i])
        rhs -= rhs[i] * column / scale
        gram -= np.outer(column, column) / scale
    return np.asarray(pivots, dtype="i4")


def fit_gate(rows, pred, succ, indices, epochs=80):
    """Linear 256 to r gate projection. It can be folded into selector_hidden."""
    w = weights(rows)
    base = np.eye(256, dtype="f4")[:, indices]
    gate = rows["gate"]
    scale = np.sqrt((gate**2).mean(0)).clip(min=1.e-5)
    x = gate / scale
    init = base * scale[:, None]
    update = np.zeros_like(init)
    m = np.zeros_like(init)
    v = np.zeros_like(init)
    y = rows["score"]
    factors = pred[:, None, :] * succ
    balanced = w / w.sum(1, keepdims=True)
    for k in range(1, epochs + 1):
        z = x @ (init + update)
        score = rows["unary"] + np.einsum("ijk,ik->ij", factors, z)
        residual = score - y
        residual -= (residual * balanced).sum(1, keepdims=True)
        q = softmax(score / TEMP, axis=-1)
        # Centered score distillation + exact row overlap subgradient. Keep the
        # off-support target mass outside the 16 candidates.
        sign = np.sign(q - rows["p"])
        tv = .5 * q * (sign - (q * sign).sum(1, keepdims=True)) / TEMP
        d = w * residual + .2 * w.sum(1, keepdims=True) * tv
        grad = x.T @ np.einsum("ijk,ij->ik", factors, d) + .002 * update
        m = .9 * m + .1 * grad
        v = .999 * v + .001 * grad**2
        update -= .001 * (m / (1 - .9**k)) / (np.sqrt(v / (1 - .999**k)) + 1.e-8)
    result = ((init + update) / scale[:, None]).astype("<f2")
    require(np.isfinite(result).all(), "unrepresentable projection")
    return result


def run(source, trace, out):
    require(digest(trace) == TRAIN_SHA and not out.exists() and
            not out.with_suffix(".npz").exists(), "expected frozen train/dev and fresh outputs")
    data = tr.read(trace)
    require(set(data["task"]) == set(range(8)), "unexpected task split")
    a, b, evidence = prepare(source, data)
    train, dev = data["task"] < 4, data["task"] >= 4
    report = dict(source_sha=digest(source), trace_sha=digest(trace), code_sha=digest(Path(__file__)),
                  evidence=evidence, scope="fixed reached prefixes, four training and four development tasks")
    results, params = {}, {}
    for label, scores in [
        ("code_v2", data["score"]),
        ("compact_q8", logits(data, a, b, data["gate"])),
        ("full_rank_q4", logits(data, quantized(a), quantized(b), data["gate"])),
    ]:
        results[label] = metrics(data[dev], scores[dev])
    for rank in (64, 128):
        ix = select_channels(data[train], a[train], b[train], rank)
        pred, succ = quantized(a[:, ix]), quantized(b[:, :, ix])
        gate = fit_gate(data[train], pred[train], succ[train], ix)
        params["channels_" + str(rank)] = ix
        params["gate_" + str(rank)] = gate
        adjusted = logits(data, pred, succ, data["gate"] @ gate.astype("f4"))
        results[f"rank{rank}_q4"] = metrics(data[dev], adjusted[dev])
        results[f"rank{rank}_q4"]["train_overlap"] = metrics(data[train], adjusted[train])["macro_overlap"]
    weights_file = out.with_suffix(".npz")
    with weights_file.open("xb") as stream:
        np.savez(stream, **params)
    report.update(dev=results, factors_sha256=digest(weights_file), real_device=False)
    with out.open("x", encoding="utf-8") as stream:
        json.dump(report, stream, indent=2, allow_nan=False)
    for label, values in results.items():
        print(label, values["macro_overlap"], values["first_overlap"], values["mean_tv_to_baseline"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("source", "trace", "out"):
        parser.add_argument(arg, type=Path)
    run(**vars(parser.parse_args()))
