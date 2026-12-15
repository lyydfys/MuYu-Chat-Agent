"""Quantization-aware distillation of the DFlash2 pairwise selector.

Optimize existing Q8_0 predecessor/successor embeddings on code traces.
The exported model changes neither graph shape nor the target distribution.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import tempfile

import numpy as np

from calibrate import RANK, TEMP, TENSORS, digest, require
from reranker import BASE, SPLITS, metrics, read
from shortlist import VOCAB

BLOCKS = RANK // 32
WIDTH = 34 * BLOCKS


def decode(blocks):
    require(blocks.dtype == np.uint8 and blocks.shape[-2:] == (BLOCKS, 34), "unexpected Q8 shape")
    scale = blocks[..., :2].copy().view("<f2").astype("f4")
    require(np.isfinite(scale).all(), "invalid Q8 scales")
    return (scale * blocks[..., 2:].view("i1")).reshape(blocks.shape[:-2] + (RANK,))


def requantize(blocks, values):
    """Retain the exact FP16 scales. Do not touch quantized zero channels."""
    require(np.isfinite(values).all() and values.shape == blocks.shape[:-2] + (RANK,), "bad values")
    updated = blocks.copy()
    out = updated[..., 2:].view("i1")
    scales = blocks[..., :2].copy().view("<f2").astype("f4")
    source = values.reshape(out.shape)
    levels = np.divide(source, scales, where=scales != 0, out=np.zeros_like(source))
    np.copyto(out, np.rint(levels).clip(-127, 127).astype("i1"), where=scales != 0)
    return updated


def eligible(tokens, tasks, min_count=24, min_tasks=4):
    """Only training rows supply token statistics, including task diversity."""
    ids = np.asarray(tokens, dtype=np.int64).ravel()
    require(len(tasks) == len(tokens) and len(tasks) > 0, "task/token mismatch")
    group = np.repeat(tasks.astype(np.int64), ids.size // len(tasks))
    require(np.all((group >= 0) & (group < 16)), "non-training row")
    require(np.all((ids >= 0) & (ids < VOCAB)), "out of vocabulary")
    counts = np.bincount(ids, minlength=VOCAB)
    distinct = np.bincount(np.unique(group * VOCAB + ids) % VOCAB, minlength=VOCAB)
    return np.flatnonzero((counts >= min_count) & (distinct >= min_tasks))


def table(source, offset):
    return np.memmap(source, dtype="u1", mode="r", offset=offset, shape=(VOCAB, BLOCKS, 34))


def layout(source):
    import gguf
    require(digest(source) == BASE, "expected unmodified MCA Code v2")
    model = gguf.GGUFReader(source)
    offsets = []
    for name in TENSORS[1:]:
        t = next(t for t in model.tensors if t.name == name)
        require(t.tensor_type.name == "Q8_0" and t.shape.tolist() == [RANK, VOCAB], name)
        offsets.append(int(t.data_offset))
    return offsets


def prepare(source, offsets, data):
    train = data[data["task"] < 16]
    result = []
    for field, offset, minimum in zip(("pred", "tokens"), offsets, (24, 64)):
        active = eligible(train[field], train["task"], minimum)
        ids, inv = np.unique(data[field], return_inverse=True)
        blocks = table(source, offset)[ids]
        ix = np.searchsorted(ids, active)
        require(np.array_equal(ids[ix], active) and len(ix) > 0, "no supported rows")
        result.append((ids, inv.reshape(data[field].shape), blocks, ix))
    return result


def scores(rows, features, updated):
    a, b = (decode(x) for x in updated)
    scores_out = []
    for i in range(0, len(rows), 256):
        sl = slice(i, i + 256)
        prev = a[features[0][1][sl]] * rows["gate"][sl]
        nxt = b[features[1][1][sl]]
        scores_out.append(rows["unary"][sl] + np.einsum("ijk,ik->ij", nxt, prev))
    return np.concatenate(scores_out)


def fit(data, features, device, epochs):
    import torch
    torch.set_num_threads(2)
    torch.manual_seed(42)
    torch.use_deterministic_algorithms(True)
    cast = lambda arr: torch.as_tensor(np.ascontiguousarray(arr).copy(), device=device)
    pairs = []
    for ids, inv, blocks, ix in features:
        # Learn in integer quantization units. A straight-through estimator
        # sees exactly the same integer levels as the final Q8_0 tensors.
        q = blocks[..., 2:].view("i1").copy().reshape(-1, RANK).astype("f4")
        scales = blocks[..., :2].copy().view("<f2").astype("f4").repeat(32, axis=-1).reshape(-1, RANK)
        lookup = np.full(len(ids), len(ix), dtype="i8")
        lookup[ix] = np.arange(len(ix))
        residual = torch.nn.Parameter(torch.zeros((len(ix), RANK), device=device))
        pairs.append((cast(inv), cast(lookup), cast(q), cast(scales), residual))
    opt = torch.optim.AdamW([v[-1] for v in pairs], lr=.16, weight_decay=.01)
    gate, unary, p = (cast(data[key]) for key in ("gate", "unary", "p"))
    train = np.flatnonzero(data["task"] < 16)
    valid = np.flatnonzero((data["task"] >= 16) & (data["task"] < 20))
    active = cast(train)
    val = cast(valid)
    require(len(train) and len(valid), "missing training or validation split")

    def forward(idx):
        vectors = []
        for inv, lookup, base, scales, delta in pairs:
            ix = inv[idx]
            padded = torch.nn.functional.pad(delta, (0, 0, 0, 1))
            updates = padded[lookup[ix]].clamp(-6., 6.)
            rounded = updates + (updates.round() - updates).detach()
            vectors.append((base[ix] + rounded).clamp(-127., 127.) * scales[ix])
        return unary[idx] + ((vectors[0] * gate[idx])[:, None, :] * vectors[1]).sum(dim=-1)

    best_value = -1.
    best = None
    curve = []
    for epoch in range(epochs):
        for batch in active[torch.randperm(len(active), device=device)].split(256):
            pred = torch.log_softmax(forward(batch) / TEMP, dim=-1)
            target = p[batch]
            diff = torch.sqrt((pred.exp() - target).square() + 1.e-6).sum(dim=-1)
            ce = -(target * pred).sum(dim=-1)
            loss = (.5 * diff + .06 * ce).mean() + .001 * sum(v[-1].square().mean() for v in pairs)
            opt.zero_grad(set_to_none=True)
            loss.backward()
            opt.step()
        with torch.no_grad():
            predicted = torch.cat([forward(batch) for batch in val.split(256)]).cpu().numpy()
            result = metrics(data["p"][valid], predicted)
            curve.append(result["overlap"])
            if curve[-1] > best_value:
                best_value = curve[-1]
                best = [v[-1].detach().cpu().numpy().copy() for v in pairs]
    encoded = []
    for (_, _, blocks, ix), update in zip(features, best):
        changed = blocks.copy()
        levels = changed[ix, :, 2:].view("i1").copy().reshape(-1, RANK).astype("f4")
        scale = changed[ix, :, :2].copy().view("<f2").astype("f4").repeat(32, axis=-1).reshape(-1, RANK)
        target = (levels + np.rint(update.clip(-6., 6.))) * scale
        changed[ix] = requantize(blocks[ix], target)
        encoded.append(changed)
    return encoded, curve


def export(source, offsets, features, encoded, out):
    require(out.suffix == ".gguf" and not out.exists(), "choose a new GGUF output")
    with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as f:
        tmp = Path(f.name)
    try:
        shutil.copyfile(source, tmp)
        changes = []
        with tmp.open("r+b") as stream:
            for offset, (ids, _, blocks, ix), updates in zip(offsets, features, encoded):
                require(np.array_equal(blocks[:, :, :2], updates[:, :, :2]), "changed scales")
                modified = np.flatnonzero(np.any(blocks != updates, axis=(1, 2)))
                require(np.isin(modified, ix).all(), "unseen row modified")
                for entry in modified:
                    pos = offset + int(ids[entry]) * WIDTH
                    stream.seek(pos)
                    require(stream.read(WIDTH) == blocks[entry].tobytes(), "base row mismatch")
                    stream.seek(pos)
                    stream.write(updates[entry].tobytes())
                changes.append(len(modified))
        require(sum(changes) > 0 and tmp.stat().st_size == source.stat().st_size, "empty or incomplete output")
        # Verify the whole artifact, including untouched metadata and weights.
        with source.open("rb") as original, tmp.open("rb") as changed:
            for offset, (ids, _, _, ix), updates in zip(offsets, features, encoded):
                for j in ix:
                    fill = offset + int(ids[j]) * WIDTH - changed.tell()
                    require(fill >= 0 and original.read(fill) == changed.read(fill), "unexpected byte change")
                    original.seek(WIDTH, 1)
                    require(changed.read(WIDTH) == updates[j].tobytes(), "bad quantized row")
            while chunk := original.read(1 << 20):
                require(changed.read(len(chunk)) == chunk, "changed tail")
        os.link(tmp, out)
        return changes
    finally:
        tmp.unlink(missing_ok=True)


def train(source, records, out, device="cpu", epochs=12):
    report = out.with_suffix(".json")
    require(not out.exists() and not report.exists() and 1 <= epochs <= 100, "output exists or invalid epochs")
    offsets = layout(source)
    rows = read(records)
    require(np.array_equal(np.unique(rows["task"]), np.arange(24)), "expected 24 training, validation and test tasks")
    require(np.isfinite(rows["gate"]).all() and np.isfinite(rows["unary"]).all(), "invalid teacher inputs")
    features = prepare(source, offsets, rows)
    original = scores(rows, features, [x[2] for x in features])
    error = float(np.max(np.abs(original - rows["score"])))
    require(error < .01, "misaligned selector trace")
    encoded, curve = fit(rows, features, device, epochs)
    proposed = scores(rows, features, encoded)
    summary = {}
    for name, first, last in SPLITS:
        sel = (rows["task"] >= first) & (rows["task"] < last)
        summary[name] = dict(base=metrics(rows["p"][sel], original[sel]),
                             trained=metrics(rows["p"][sel], proposed[sel]))
    require(abs(max(curve) - summary["validation"]["trained"]["overlap"]) < 1e-5,
            "quantization export deviates from optimization")
    changes = export(source, offsets, features, encoded, out)
    result = dict(base_sha256=BASE, output_sha256=digest(out), trace_sha256=digest(records),
                  prompts_sha256=digest(Path(__file__).with_name("code-prompts.txt")),
                  device=device, epochs=epochs, selected_epoch=int(np.argmax(curve)) + 1,
                  changed_rows=changes, trainable_parameters=sum(len(x[3]) for x in features) * RANK,
                  validation_curve=curve, splits=SPLITS, metrics=summary, reconstruction_error=error,
                  source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k", license_metadata="Apache-2.0")
    with report.open("x", encoding="utf8") as stream:
        json.dump(result, stream, indent=2, allow_nan=False)
    print(json.dumps(result, allow_nan=False), flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ("source", "records", "out"):
        cli.add_argument(key, type=Path)
    cli.add_argument("--device", choices=("cpu", "cuda"), default="cpu")
    cli.add_argument("--epochs", type=int, default=12)
    train(**vars(cli.parse_args()))
