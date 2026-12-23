"""Fit legal GGML Q4_0 codewords, then learn the serialized FP16 block scales."""
from __future__ import annotations

import torch
from torch import nn


def reference(x):
    """Signed first absolute maximum, GGML tie-breaking, pre-FP16 reciprocal."""
    origin = x.gather(1, x.abs().argmax(dim=1, keepdim=True))
    d = origin / -8.
    inv = torch.where(d == 0., 0., 1. / d)
    q = (x * inv + 8.5).trunc_().clamp_(0., 15.) - 8.
    return q, d.half()


@torch.no_grad()
def calibrate(x):
    """Solve each signed 32-value block independently, including the reference candidate."""
    best, scale = reference(x)
    error = (x - best * scale.float()).square().sum(-1, keepdim=True)
    peak = x.abs().amax(-1, keepdim=True)
    for sign in (-1., 1.):
        for factor in (.82, .93, 1., 1.12):
            d = (peak * (sign * factor / 8.)).half().float()
            for _ in range(2):
                cand = (x * torch.where(d == 0., 0., 1. / d)).round_().clamp_(-8., 7.)
                num = (x * cand).sum(-1, keepdim=True)
                den = cand.square().sum(-1, keepdim=True).clamp_min_(1.)
                d = (num / den).half().float()
            diff = (x - cand * d).square().sum(-1, keepdim=True)
            take = diff < error
            best = torch.where(take, cand, best)
            scale = torch.where(take, d.half(), scale)
            error = torch.minimum(error, diff)
    return best, scale


@torch.no_grad()
def encode(w, optimized=True):
    if w.ndim != 2 or w.size(1) % 32 or w.numel() == 0:
        raise ValueError("Q4_0 requires a nonempty, row-aligned matrix")
    code = torch.empty_like(w, dtype=torch.int8)
    scale = torch.empty(w.numel() // 32, 1, dtype=torch.float16, device=w.device)
    src = w.contiguous().view(-1, 32)
    dst = code.view(-1, 32)
    fn = calibrate if optimized else reference
    for i in range(0, len(src), 65536):
        part = slice(i, i + 65536)
        q, d = fn(src[part].float())
        dst[part].copy_(q)
        scale[part].copy_(d)
    if not torch.isfinite(scale).all():
        raise ValueError("non-finite Q4_0 block")
    return code, scale


@torch.no_grad()
def pack(code, scale):
    if (code.dtype != torch.int8 or code.ndim != 2 or code.shape[1] % 32 or
            scale.dtype != torch.float16 or scale.shape != (code.numel() // 32, 1) or
            code.min() < -8 or code.max() > 7 or not torch.isfinite(scale).all()):
        raise ValueError("invalid Q4_0 code or FP16 scale")
    q = (code.reshape(-1, 32) + 8).byte()
    data = q[:, :16] | (q[:, 16:] << 4)
    raw = torch.cat([scale.contiguous().view(torch.uint8), data], dim=1)
    return raw.view(len(code), -1)


def unpacked(code, scale):
    # Integer times a binary16 number is exact in float32. Round once to BF16 for training.
    return (code.view(-1, 32) * scale.float()).bfloat16().view_as(code)


def effective_scale(base, update):
    return (base.float() * (1. + update.clamp(-.20, .20))).half()


class _ScaleSTE(torch.autograd.Function):
    """Straight-through rounding with bounded trainable relative changes per block."""
    @staticmethod
    def forward(ctx, code, base, update):
        ctx.save_for_backward(code, base, update)
        return unpacked(code, effective_scale(base, update))

    @staticmethod
    def backward(ctx, grad):
        code, base, update = ctx.saved_tensors
        # Keep full precision in the 32-term dot, without retaining dense FP32 activations.
        dot = (grad.float().reshape(-1, 32) * code.view(-1, 32)).sum(-1, keepdim=True)
        return None, None, dot * base.float() * (update.abs() <= .20)


class BlockScales(nn.Module):
    def __init__(self, code, scale):
        super().__init__()
        self.register_buffer("code", code)
        self.register_buffer("scale", scale)
        self.update = nn.Parameter(torch.zeros_like(scale, dtype=torch.float32))

    def forward(self):
        return _ScaleSTE.apply(self.code, self.scale, self.update)

    @torch.no_grad()
    def packed(self):
        return pack(self.code, effective_scale(self.scale, self.update))

    @torch.no_grad()
    def project(self):
        self.update.clamp_(-.2, .2)

