"""Full-vocabulary RadixArk scale adaptation with a frozen, high-precision teacher."""
from __future__ import annotations

import torch
from torch import nn
from torch.nn import functional as F

from radix_model import VOCAB, read_tensors, require_hash, names
from joint_model import SlidingAdapter
from package_radix import updates
from q40_blocks import encode, pack, unpacked, BlockScales


PILOT_RECIPE = "b5e26ceb769aa079f2051aa2a23a009c0467199a61513a7faa7b415b28fe983b"
PILOT_SHA = "fb31a1d73f452fb1071d7e511dc13cc06d01abdf8cc00cb5ff04b212bb52b577"


@torch.no_grad()
def specialize(net, gate, folder, rows):
    """Apply the pinned BF16 changes directly to the pinned BF16 source."""
    require_hash(folder / "config.json", PILOT_RECIPE)
    changes, indices, info = updates(folder)
    if info["sha256"] != PILOT_SHA or indices is None or not torch.equal(indices.cpu(), rows.cpu()):
        raise ValueError("wrong joint checkpoint or train-only selector rows")
    for key in ("pred", "succ"):
        w = gate[key]
        w.index_copy_(0, indices.to(w.device), changes.pop(key).to(w.device))
    gate["gate"].copy_(changes.pop("gate"))
    matrices = dict(net.named_parameters())
    for key, w in changes.items():
        if w.dtype != torch.bfloat16 or matrices[key].shape != w.shape:
            raise ValueError("malformed BF16 update " + key)
        matrices[key].copy_(w)


@torch.no_grad()
def original_q40():
    """Canonical GGML Q4_0 on the original upstream model, without any tuning."""
    net, selector = read_tensors()
    for w in [*net.parameters(), *selector.values()]:
        if w.ndim == 2:
            w.copy_(unpacked(*encode(w, optimized=False)))
    return SlidingAdapter(net), selector


class ScaleAdapter(SlidingAdapter):
    """The teacher holds all unchanged normalization and convolution kernels."""
    def __init__(self, source):
        super().__init__(source)
        for name, w in source.named_parameters():
            if w.ndim == 2:
                self.delta[self.alias(name)] = BlockScales(*encode(w))

    def project(self, x, name, w):
        return F.linear(x, self.delta[self.alias(name)]())

    @torch.no_grad()
    def packed(self):
        for name, w in self.net.named_parameters():
            if w.ndim == 2:
                yield name, self.delta[self.alias(name)].packed().cpu()
            else:
                yield name, w.float().contiguous().cpu()


class ScaleSelector(nn.Module):
    """Update only frequently observed training rows. All other rows stay calibrated."""
    def __init__(self, source, ids):
        super().__init__()
        self.gate = BlockScales(*encode(source["gate"]))
        self.rows = nn.ModuleDict()
        self.ids = ids.to(source["gate"].device)
        self.index = torch.full((VOCAB,), -1, dtype=torch.long, device=self.ids.device)
        self.index[self.ids] = torch.arange(len(ids), device=self.ids.device)
        self.fixed = {}
        self.raw = {}
        for key in ("pred", "succ"):
            code, scale = encode(source[key])
            self.fixed[key] = unpacked(code, scale)
            self.raw[key] = pack(code, scale).cpu()
            chosen = scale.view(len(code), -1)[self.ids].reshape(-1, 1)
            self.rows[key] = BlockScales(code[self.ids], chosen)

    def lookup(self, key, ids):
        local = self.index[ids]
        selected = self.rows[key]()[local.clamp_min(0)]
        return torch.where(local[..., None] >= 0, selected, self.fixed[key][ids]).float()

    def forward(self, batch):
        proj = F.linear(batch["hidden"].float(), self.gate().float())
        condition = proj * self.lookup("pred", batch["previous"])
        succ = self.lookup("succ", batch["candidates"])
        return batch["unary"].float() + (succ * condition.unsqueeze(-2)).sum(-1)

    @torch.no_grad()
    def packed(self):
        yield "gate", self.gate.packed().cpu()
        for key, raw in self.raw.items():
            output = raw.clone()
            output.index_copy_(0, self.ids.cpu(), self.rows[key].packed().cpu())
            yield key, output


def trainable(folder, rows):
    teacher, fixed = read_tensors()
    specialize(teacher, fixed, folder, rows)
    return ScaleAdapter(teacher), ScaleSelector(fixed, rows), SlidingAdapter(teacher), fixed


def packed_state(trunk, selector):
    states = {**dict(trunk.packed()), **dict(selector.packed())}
    if set(states) != set(names()):
        raise ValueError("incomplete draft")
    return {names()[k][1]: w for k, w in states.items()}

