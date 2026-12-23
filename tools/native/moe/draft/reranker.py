"""Distill the target's code-token probabilities into a bounded residual MLP."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile

import numpy as np
from scipy.special import softmax

from calibrate import K, TEMP, RECORD, digest, require
from shortlist import VOCAB

BASE = "bd4bf359b94162a51afc369074a8707f099ec5fbfb8876dc8f1eed5b2c71b8e2"
KEY = "mca.draft.reranker"
FEATURES, HIDDEN, RECENT = 16, 16, 1024
PARAMS = (FEATURES + 2) * HIDDEN
CODE = np.dtype(RECORD.descr + [("prefix", "<i4", RECENT)])
SPLITS = (("train", 0, 16), ("validation", 16, 20), ("test", 20, 24))


def read(path):
    with path.open("rb") as stream:
        require(stream.read(8) == b"MCADF2V2", "expected V2 teacher trace")
    size = path.stat().st_size - 8
    require(size > 0 and size % CODE.itemsize == 0, "incomplete code trace")
    d = np.memmap(path, dtype=CODE, mode="r", offset=8)
    require(np.all((d["step"] >= 0) & (d["step"] < 3)), "wrong draft width")
    require(np.all(np.diff(np.sort(d["tokens"], axis=1), axis=1) > 0), "duplicate candidate")
    require(np.all((d["tokens"] >= 0) & (d["tokens"] < VOCAB)), "invalid candidate")
    require(np.isfinite(d["score"]).all() and np.isfinite(d["p"]).all() and
            np.all(d["p"] >= 0) and np.all(d["p"].sum(axis=1) <= 1.00001), "invalid teaching signal")
    require(np.array_equal(d["prefix"][:, -1], d["pred"]) and np.all(d["pred"] >= 0),
            "context does not end with predecessor")
    for start in range(0, len(d), 512):
        x = d["prefix"][start:start + 512]
        require(np.all((x >= -1) & (x < VOCAB)) and
                not np.any((x[:, 1:] == -1) & (x[:, :-1] != -1)), "bad context")
    return d


def inputs(rows):
    """Identical to DraftReranker::inputs, with one feature vector per proposed ID."""
    ids, logits, prefix = rows["tokens"], rows["score"], rows["prefix"]
    gap = logits - logits.max(axis=1, keepdims=True)
    rank = (logits[:, None, :] > logits[:, :, None]).sum(axis=-1)
    maximum = 1 / np.exp(gap / TEMP).sum(axis=1, keepdims=True)
    x = np.zeros((*ids.shape, FEATURES), dtype=np.float32)
    x[:, :, 0] = np.maximum(-8, gap) / 4
    x[:, :, 1] = (np.clip(logits, 5, 35) - 15) / 10
    x[:, :, 2] = rank / 15
    x[:, :, 3] = maximum
    x[:, :, 4] = rows["step"][:, None] * .5
    # Work in bounded chunks; the full match matrix is [rows, 16, 1024].
    for start in range(0, len(rows), 256):
        sl = slice(start, start + 256)
        h = prefix[sl]
        same = h[:, None, :] == ids[sl, :, None]
        freq = same.sum(axis=-1)
        near = same[..., -64:].sum(axis=-1)
        matches = np.zeros(h.shape, dtype=np.uint8)
        good = np.ones(h.shape, dtype=bool)
        for j in range(1, 17):
            good[:, :j] = False
            good[:, j:] &= (h[:, :-j] == h[:, -j, None]) & (h[:, :-j] >= 0)
            matches += good
        lengths = same * matches[:, None, :]
        best = lengths.max(axis=-1)
        votes = ((lengths == best[..., None]) & (lengths > 0)).sum(axis=-1)
        x[sl, :, 5:] = np.stack((near > 0, same[..., -1], same[..., -8:].any(axis=-1),
                                 freq > 0, np.minimum(near, 8) / 8, np.minimum(freq, 32) / 32,
                                 best >= 1, best >= 3, best >= 6, best / 16,
                                 np.minimum(votes, 4) / 4), axis=-1)
    return x


def encode(weights, *, version="R01"):
    require(version in ("R01", "R02"), "unsupported reranker version")
    require(weights.shape == (PARAMS,) and np.isfinite(weights).all(), "nonfinite weights")
    q = np.rint(weights * 4096)
    require(np.all((q >= -32768) & (q <= 32767)), "residual weight out of range")
    return version + "/" + q.astype(">i2").tobytes().hex()


def decode(value, *, version="R01"):
    require(version in ("R01", "R02") and len(value) == 4 + PARAMS * 4 and
            value.startswith(version + "/"), "model version")
    raw = bytes.fromhex(value[4:])
    require(len(raw) == PARAMS * 2 and raw.hex() == value[4:], "invalid encoding")
    return np.frombuffer(raw, dtype=">i2").astype(np.float32) / 4096


def predict(x, scores, weights):
    w = weights[:HIDDEN * FEATURES].reshape(HIDDEN, FEATURES)
    b = weights[HIDDEN * FEATURES:-HIDDEN]
    hidden = np.tanh(x @ w.T + b)
    delta = (hidden @ weights[-HIDDEN:]) / 1.5
    return scores + 1.5 * np.tanh(delta)


def metrics(p, scores):
    q = softmax(scores / TEMP, axis=1)
    overlap = np.minimum(p, q).sum(axis=1)
    return dict(rows=len(p), target_mass=float(p.sum(axis=1).mean()),
                overlap=float(overlap.mean()), top1=float(np.mean(
                    (p.argmax(axis=1) == q.argmax(axis=1)) & (p.max(axis=1) > 0))))


def optimize(train, val, epochs=30, device="cpu"):
    import torch
    torch.set_num_threads(2)
    torch.manual_seed(42)
    torch.use_deterministic_algorithms(True)
    model = torch.nn.Sequential(torch.nn.Linear(FEATURES, HIDDEN), torch.nn.Tanh(),
                                torch.nn.Linear(HIDDEN, 1, bias=False)).to(device)
    torch.nn.init.zeros_(model[-1].weight)
    opt = torch.optim.AdamW(model.parameters(), lr=.012, weight_decay=.01)
    x, y, p = (torch.as_tensor(v.copy(), device=device) for v in train)
    best, history, weights = -np.inf, [], None
    for epoch in range(epochs):
        model.train()
        for idx in torch.randperm(len(p)).split(256):
            residual = 1.5 * torch.tanh(model(x[idx]).squeeze(-1) / 1.5)
            logq = torch.log_softmax((y[idx] + residual) / TEMP, dim=-1)
            prob = p[idx]
            error = torch.sqrt((logq.exp() - prob).square() + 1.e-6)
            ce = -(prob * logq).sum(dim=-1)
            loss = (.5 * error.sum(dim=-1) + .08 * ce).mean() + .002 * residual.square().mean()
            opt.zero_grad(set_to_none=True)
            loss.backward()
            opt.step()
        raw = np.concatenate([v.detach().cpu().numpy().reshape(-1) for v in model.parameters()])
        quantized = decode(encode(raw))
        xv, yv, pv = val
        check = metrics(pv, predict(xv, yv, quantized))
        history.append(check["overlap"])
        if history[-1] > best:
            best = history[-1]
            weights = quantized
    return weights, history


def export(base, out, encoded, *, version="R01"):
    import gguf
    require(digest(base) == BASE, "expected MCA Code v2 32K")
    require(out.suffix == ".gguf" and not out.exists(), "choose a new destination")
    decode(encoded, version=version)
    original = gguf.GGUFReader(base)
    align = original.alignment
    first = min(t.field.offset for t in original.tensors)
    end = max(t.field.offset + sum(part.nbytes for part in t.field.parts) for t in original.tensors)
    require(align == 32 and 0 <= original.data_offset - end < align, "unsupported alignment")
    meta = (struct.pack("<Q", len(KEY)) + KEY.encode() +
            struct.pack("<IQ", int(gguf.GGUFValueType.STRING), len(encoded)) + encoded.encode())
    with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as tmp:
        tmpfile = Path(tmp.name)
    try:
        with base.open("rb") as src, tmpfile.open("wb") as dst:
            header = bytearray(src.read(end))
            count = struct.unpack_from("<Q", header, 16)[0]
            struct.pack_into("<Q", header, 16, count + 1)
            header[first:first] = meta
            dst.write(header)
            dst.write(bytes(-len(header) % align))
            src.seek(original.data_offset)
            shutil.copyfileobj(src, dst, 1 << 20)
        after = gguf.GGUFReader(tmpfile)
        require(after.get_field(KEY).contents() == encoded, "wrong residual payload")
        require(len(after.tensors) == len(original.tensors), "tensor count changed")
        for a, b in zip(original.tensors, after.tensors):
            require(a.name == b.name and a.tensor_type == b.tensor_type and
                    np.array_equal(a.shape, b.shape) and np.array_equal(a.data.view("u1"), b.data.view("u1")),
                    "tensor mismatch " + a.name)
        mapping_digest = next(hashlib.sha256(t.data.tobytes()).hexdigest()
                              for t in original.tensors if t.name == "d2t")
        del a, b, after
        os.link(tmpfile, out)
        return mapping_digest
    finally:
        tmpfile.unlink(missing_ok=True)


def train(source, records, out, epochs=30):
    report = out.with_suffix(".json")
    require(not out.exists() and not report.exists(), "choose new output")
    d = read(records)
    require(np.array_equal(np.unique(d["task"]), np.arange(24)), "expected 24 synthetic tasks")
    x = inputs(d)
    data = {}
    for name, a, b in SPLITS:
        mask = (d["task"] >= a) & (d["task"] < b)
        data[name] = (x[mask], d["score"][mask], d["p"][mask])
    weights, curve = optimize(data["train"], data["validation"], epochs)
    check = {}
    for name, (features, scores, p) in data.items():
        check[name] = {"base": metrics(p, scores), "trained": metrics(p, predict(features, scores, weights))}
    encoded = encode(weights)
    export(source, out, encoded)
    summary = {"base_sha256": BASE, "trace_sha256": digest(records), "output_sha256": digest(out),
               "parameters": PARAMS, "encoding": "R01", "validation_curve": curve,
               "selected_epoch": int(np.argmax(curve)) + 1, "splits": SPLITS, "metrics": check,
               "prompts_sha256": digest(Path(__file__).with_name("code-prompts.txt")),
               "source": "fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k", "license_metadata": "Apache-2.0"}
    with report.open("x", encoding="utf8") as stream:
        json.dump(summary, stream, allow_nan=False, indent=2)
    print(json.dumps(summary, allow_nan=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "records", "out"):
        parser.add_argument(name, type=Path)
    train(**vars(parser.parse_args()))
