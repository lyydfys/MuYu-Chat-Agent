"""Trainable lexical projections over a frozen local Qwen4 target.

Only the projections and independent residuals are persistent. Materialization
is a separate local compilation step. It does not create a standalone license
to redistribute the target-derived runtime tables.
"""
from __future__ import annotations

import json
import math
from pathlib import Path

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

from dataset import base
from capture_teacher import digest, TARGET_FILES

mm = base.mm


def read_tables(directory, vocab_sha, rows):
    report = json.loads((directory / "tables.json").read_text(encoding="utf-8"))
    if report.get("format") != "MCA-V4-LOCAL-FROZEN-TARGET-01" or report["vocab_sha256"] != vocab_sha:
        raise ValueError("incompatible lexical table metadata")
    if [s["sha256"] for s in report["source"]["shards"]] != [s["sha256"] for s in TARGET_FILES]:
        raise ValueError("frozen tables belong to a different target")
    result = {}
    for name in ("token_embd.weight", "output.weight"):
        record = report["tables"][name]
        path = directory / (name + ".npy")
        if digest(path) != record["sha256"]:
            raise ValueError(f"corrupt lexical table: {name}")
        table = np.load(path, allow_pickle=False)
        if table.shape != (rows, 2048) or table.dtype != np.float32 or not np.isfinite(table).all():
            raise ValueError("invalid lexical table")
        result[name] = torch.from_numpy(table)
    return result


def direction(tensor):
    # Suppress a common lexical bias before reducing the output dimensions.
    centered = tensor - tensor.mean(dim=0)
    return F.normalize(centered, dim=-1) * math.sqrt(tensor.size(1))


class InputTable(nn.Module):
    def __init__(self, frozen, embedding):
        super().__init__()
        self.register_buffer("frozen", direction(frozen), persistent=False)
        self.project = nn.Linear(2048, embedding, bias=False)
        self.embedding_dim = embedding
        self.vocab = len(frozen)
        self.residual = nn.Embedding(self.vocab + 1, embedding)
        nn.init.normal_(self.residual.weight, std=0.04)
        nn.init.normal_(self.project.weight, std=0.42 / math.sqrt(2048))

    def forward(self, ids):
        x = self.frozen[ids.clamp_max(self.vocab - 1)]
        return self.project(x) * (ids != self.vocab)[..., None] + self.residual(ids)

    def compiled(self):
        return F.pad(self.project(self.frozen), (0, 0, 0, 1)) + self.residual.weight


class OutputTable(nn.Module):
    def __init__(self, frozen, width):
        super().__init__()
        self.register_buffer("frozen", direction(frozen) / math.sqrt(2048), persistent=False)
        self.project = nn.Linear(width, 2048, bias=False)
        self.residual = nn.Linear(width, len(frozen))
        nn.init.normal_(self.project.weight, std=0.3 / math.sqrt(width))
        nn.init.zeros_(self.residual.weight)
        nn.init.zeros_(self.residual.bias)

    def forward(self, decoded):
        # Compute a dense representation once per queried token. No learned
        # hidden table is read for IDs outside the verified training shortlist.
        return F.linear(self.project(decoded), self.frozen) + self.residual(decoded)

    def compiled(self):
        return self.frozen @ self.project.weight + self.residual.weight, self.residual.bias


class LexicalTransition(mm.MobileTransitionGRU):
    def __init__(self, shape, tables):
        super().__init__(**shape)
        self.embed = InputTable(tables["token_embd.weight"], shape["embedding"])
        self.output = OutputTable(tables["output.weight"], shape["width"])
        self.shape = shape

    def optimizer_groups(self, lr):
        reduced = ("embed.project.", "output.project.")
        special = [v for k, v in self.named_parameters() if k.startswith(reduced)]
        default = [v for k, v in self.named_parameters() if not k.startswith(reduced)]
        return [{"params": default, "lr": lr}, {"params": special, "lr": lr * 0.25}]

    @torch.no_grad()
    def compile_local(self):
        device = self.encode.weight.device
        state = {k: v for k, v in self.state_dict().items() if not k.startswith(("embed.", "output."))}
        state["embed.weight"] = self.embed.compiled()
        state["output.weight"], state["output.bias"] = self.output.compiled()
        result = mm.build_model(self.shape, mm.TRANSITION_ARCH).to(device)
        result.load_state_dict(state)
        if self.center is not None:
            result.center, result.gain = self.center, self.gain
        result.eval()
        return result


def independent_payload(model, cfg, corpus, epoch, seed):
    params = base.raw_training_state(model)
    if any("frozen" in name for name in params):
        raise ValueError("frozen target values must stay local")
    return dict(format="MCAV4-LEXICAL-INDEPENDENT-01", parameters=params,
                shape=model.shape, epoch=epoch, seed=seed, recipe=cfg, manifest=corpus.digest,
                center=model.center.cpu(), gain=model.gain.cpu(),
                ids=torch.tensor(corpus.ids, dtype=torch.int32))


def load_independent(path, tables):
    state = torch.load(path, weights_only=True, map_location="cpu")
    if state["format"] != "MCAV4-LEXICAL-INDEPENDENT-01":
        raise ValueError("wrong independent weight format")
    model = LexicalTransition(state["shape"], tables)
    model.load_state_dict(state["parameters"], strict=True)
    model.center, model.gain = state["center"], state["gain"]
    return model.eval(), state
