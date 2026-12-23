"""Causal grammar pretraining on MCA-authored local snippets, with no parent weights."""

from __future__ import annotations

import json
import struct
from pathlib import Path

import numpy as np
import torch
from prefix_model import TEMPERATURE
from provenance import sha
from torch import nn
from torch.nn import functional as F

WINDOW = 24
BATCH = 64
GRAMMAR_DIGEST = "7561e1d3be38ba358ea1f650cd819a166aceb15e02f0b4f6af1060e5069b0b71"


def validate_inputs(root: Path, data: Path):
    receipt = root / "syntax.json"
    source = data / "syntax.ids"
    card = json.loads(receipt.read_text(encoding="utf-8"))
    build = root / "encode-build.json"
    encoder = json.loads(build.read_text(encoding="utf-8-sig"))
    if not (
        card["ids_sha256"] == sha(source) == GRAMMAR_DIGEST
        and card["count"] == 12300
        and card["token_count"] == 6154538
        and card["seed"] == 301829
        and card["encoder_sha256"] == encoder[1]["Hash"].lower()
        and set(card["code"]) == {"corpus.py", "synthetic_web.py", "synthetic_code.py"}
        and all(sha(root / name) == value for name, value in card["code"].items())
    ):
        raise ValueError("grammar provenance mismatch")
    return {
        "receipt": sha(receipt),
        "tokens": sha(source),
        "encoder": sha(build),
        "generators": card["code"],
        "warmup": sha(__file__),
    }


def snippets(path: Path):
    with path.open("rb") as stream:
        if stream.read(12) != struct.pack("<8si", b"MCAV3IDS", 248320):
            raise ValueError("invalid grammar data")
        while raw := stream.read(4):
            if len(raw) != 4:
                raise ValueError("truncated length")
            (size,) = struct.unpack("<i", raw)
            if not 1 <= size <= 65568:
                raise ValueError("invalid snippet length")
            content = stream.read(size * 4)
            if len(content) != size * 4:
                raise ValueError("truncated snippet")
            tokens = np.frombuffer(content, "<i4")
            if tokens.min() < 0 or tokens.max() >= 248320:
                raise ValueError("invalid grammar token")
            yield tokens


def make_windows(path, mapping, vocab):
    chunks = []
    records = tokens = 0
    for i, row in enumerate(snippets(path)):
        records += 1
        tokens += len(row)
        if i % 113 == 0 or len(row) <= WINDOW:
            continue
        local = mapping[row]
        local[local < 0] = vocab
        chunks.append(
            np.lib.stride_tricks.sliding_window_view(local, WINDOW + 1)[::WINDOW]
        )
    if records != 12300 or tokens != 6154538:
        raise ValueError("incomplete grammar input")
    return np.concatenate(chunks)


def warmup(model, mapping, root, data, steps, lr=0.0018):
    proof = validate_inputs(root, data)
    windows = make_windows(data / "syntax.ids", mapping, model.vocab)
    device = model.embed.weight.device
    chunks = torch.as_tensor(windows, device=device, dtype=torch.long)
    # One sequence GRU shares all four parameters with the deployment cell.
    # No token or hidden state crosses a snippet boundary.
    gru = nn.GRU(
        model.embed.embedding_dim, model.cell.hidden_size, batch_first=True
    ).to(device)
    for name, param in model.cell.named_parameters():
        setattr(gru, f"{name}_l0", param)
    gru.flatten_parameters()
    optimizer = torch.optim.AdamW(
        model.parameters(), lr=lr, weight_decay=0.01, fused=True
    )
    total = torch.zeros((), device=device)
    for step in range(1, steps + 1):
        optimizer.param_groups[0]["lr"] = (
            lr * min(1.0, step / 80) * (1.0 - 0.8 * step / steps)
        )
        batch = chunks[torch.randint(len(chunks), (BATCH,), device=device)]
        optimizer.zero_grad(set_to_none=True)
        state, _ = gru(model.embed(batch[:, :-1]))
        logits = model.output(model.post(state)) / TEMPERATURE
        ce = F.cross_entropy(
            logits.flatten(0, 1), batch[:, 1:].flatten(), ignore_index=model.vocab
        )
        ce.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0, error_if_nonfinite=True)
        optimizer.step()
        total += ce.detach()
        if step % 300 == 0 or step == steps:
            print("syntax", step, "mean CE", round(float(total / step), 4), flush=True)
    if validate_inputs(root, data) != proof:
        raise RuntimeError("syntax sources changed during training")
    return {
        **proof,
        "steps": steps,
        "lr": lr,
        "batch": BATCH,
        "window": WINDOW,
        "unique_windows": len(chunks),
        "sampled_positions": steps * BATCH * WINDOW,
        "covered_fraction": float((chunks[:, 1:] < model.vocab).float().mean()),
        "mean_ce": float(total / steps),
    }
