"""Small, independently initialized regressors over frozen Qwen4 MTP states."""
from __future__ import annotations

import struct
from pathlib import Path

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

CHANNELS = 4
HIDDEN = 2048
DIM = CHANNELS * HIDDEN
RANKS = (0, 64, 192, 384)
MAGIC = b"MCASAD01"
HEADER = struct.Struct("<8sIII")


def normalized(x):
    if x.shape[-1] != DIM:
        raise ValueError("HC dimension mismatch")
    return F.rms_norm(x.float().reshape(*x.shape[:-1], CHANNELS, HIDDEN), (HIDDEN,), eps=1e-6)


class Adapter(nn.Module):
    """Per-coordinate HC transform and optional low-rank residual.

    Predict only the input of the *next* MTP step. Current MTP logits are
    always obtained before this function is run. Target KV stays untouched.
    """
    def __init__(self, rank):
        super().__init__()
        if rank not in RANKS:
            raise ValueError("unsupported rank")
        self.rank = rank
        self.mix = nn.Parameter(torch.zeros(CHANNELS, CHANNELS*2, HIDDEN))
        self.bias = nn.Parameter(torch.zeros(CHANNELS, HIDDEN))
        with torch.no_grad():
            for i in range(CHANNELS):
                self.mix[i, i, :].fill_(1)
        if rank:
            self.down = nn.Linear(2*DIM, rank, bias=False)
            self.up = nn.Linear(rank, DIM, bias=False)
            nn.init.normal_(self.up.weight, std=.002)

    def forward(self, predicted, previous):
        if predicted.shape != previous.shape:
            raise ValueError("state pairs differ")
        x = torch.cat([normalized(predicted), normalized(previous)], dim=-2)
        y = torch.einsum("...ih,oih->...oh", x, self.mix) + self.bias
        if self.rank:
            z = self.down(x.flatten(-2))
            y = y + self.up(z * torch.sigmoid(z)).reshape_as(y)
        return y.flatten(-2)


def similarity(output, target):
    return F.cosine_similarity(output.unflatten(-1, (CHANNELS, HIDDEN)),
                               target.unflatten(-1, (CHANNELS, HIDDEN)), dim=-1)


def loss(model, predicted, previous, target):
    out = model(predicted, previous)
    alignment = 1 - similarity(out, target).mean()
    # The next MTP block applies independent RMS normalization per HC stream.
    error = (out.unflatten(-1, (CHANNELS, HIDDEN)) - normalized(target)).square().mean()
    return alignment + .1 * error


def encode(model):
    expected = ["mix", "bias"] + (["down.weight", "up.weight"] if model.rank else [])
    state = model.state_dict()
    if list(state) != expected:
        raise ValueError("unexpected tensor order")
    chunks = [HEADER.pack(MAGIC, CHANNELS, HIDDEN, model.rank)]
    for name in expected:
        raw = state[name].detach().cpu().numpy().astype("<f4")
        if not np.isfinite(raw).all() or np.abs(raw).max() > 128:
            raise ValueError("invalid parameter")
        chunks.append(raw.tobytes())
    return b"".join(chunks)


def decode(blob):
    if len(blob) < HEADER.size:
        raise ValueError("truncated adapter")
    magic, c, d, rank = HEADER.unpack_from(blob)
    if magic != MAGIC or c != CHANNELS or d != HIDDEN or rank not in RANKS:
        raise ValueError("invalid adapter")
    model = Adapter(rank)
    offset = HEADER.size
    with torch.no_grad():
        for dst in model.state_dict().values():
            arr = np.frombuffer(blob, "<f4", dst.numel(), offset)
            dst.copy_(torch.from_numpy(arr.copy()).view_as(dst))
            offset += dst.numel() * 4
    if encode(model) != blob:
        raise ValueError("adapter byte mismatch")
    return model.eval()
