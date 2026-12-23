"""Quantized low-rank RadixArk trunk with the native causal 2048-position sliding window."""
from __future__ import annotations

import torch
from torch.nn import functional as F

from radix_model import BF16, Q8, read_tensors
from adapt import Adapter
from long_selector import MobileSelector, quantized

WINDOW = 2048


def attention_layout(starts, offset, length, block, window=WINDOW):
    """Use absolute RoPE positions after dropping irrelevant context rows.

    The committed tensor ends just before *each* anchor, not before the last
    anchor of a minibatch. Query j in a block also loses j old prefix keys.
    """
    if offset < 0 or length < 0 or not 1 < block <= min(window, 8):
        raise ValueError("invalid sliding attention geometry")
    index = torch.arange(block, device=starts.device)
    prefix = offset + torch.arange(length, device=starts.device)
    positions = starts[:, None] + index
    past = (prefix < starts[:, None])[:, None, :] & (prefix > positions[:, :, None] - window)
    local = index[:, None] >= index[None, :]
    allowed = torch.cat([past, local.expand(len(starts), -1, -1)], dim=-1)
    return allowed, positions, torch.cat([prefix, positions.flatten()])


class SlidingAdapter(Adapter):
    """Train in BF16 parameter space with the exact deployed Q8_0 round-trip in the forward pass.

    The fixed network is the dequantized original GGUF. Only trained matrices
    need the original BF16 weight before the additive update and re-quantization.
    """
    def __init__(self, mobile, source=None, rank=8, projections=(), adapt_norms=False):
        super().__init__(mobile, rank, projections, adapt_norms)
        if self.delta and source is None:
            raise ValueError("missing BF16 parent")
        self.base = {}
        if source is not None:
            for name, w in source.named_parameters():
                alias = self.alias(name)
                if alias in self.delta:
                    self.base[alias] = w.detach()

    def project(self, x, name, w):
        alias = self.alias(name)
        if alias in self.delta:
            merged = self.base[alias].float() + self.delta[alias].weight()
            w = quantized(merged).to(x.dtype)
        return F.linear(x, w)

    def changes(self):
        updates = {}
        for name, w in self.net.named_parameters():
            alias = self.alias(name)
            if alias in self.delta:
                updates[name] = (self.base[alias].float() + self.delta[alias].weight()).to(w.dtype)
            if alias in self.norms:
                updates[name] = self.norms[alias].to(w.dtype)
        return updates

    def forward(self, x, context, starts, offset=0):
        if (x.ndim != 3 or x.size(2) != 2048 or starts.shape != (len(x),) or context.ndim != 2 or
                context.shape[1] != 10240):
            raise ValueError("invalid draft inputs")
        mask, pos, all_pos = attention_layout(starts, offset, len(context), x.shape[1])
        ctx = self.rms(self.project(context, "fc.weight", self.net.fc.weight), "ctx_norm", self.net.ctx_norm)
        x = self.net.input(x)
        for i in range(len(self.net.blocks)):
            x = self.block(i, x, ctx, mask, pos, all_pos)
        return self.rms(x, "output_norm", self.net.output_norm)


def trainable(token_ids, rank, projections, norms=False, device="cuda"):
    mobile, fixed = read_tensors(Q8, device=device)
    parent, bf16 = read_tensors(BF16, device=device)
    trunk = SlidingAdapter(mobile, parent, rank, projections, norms)
    gate = MobileSelector(fixed, token_ids, bf16)
    return trunk, gate, SlidingAdapter(mobile), fixed


@torch.no_grad()
def retrieve(x, head, k, chunk=64):
    """Use a full-vocabulary pass then higher precision tie-breaking within the boundary pool."""
    if k <= 0 or chunk < k:
        raise ValueError("invalid top-k retrieval")
    boundary = min(chunk, len(head))
    coarse = (x @ head.T).topk(boundary, dim=-1).indices
    exact = (head[coarse].float() * x.float().unsqueeze(-2)).sum(-1)
    return coarse.gather(-1, exact.topk(k).indices)
