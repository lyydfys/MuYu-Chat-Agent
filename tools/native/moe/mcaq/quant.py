"""BF16 -> M3/M4 quantization. No Q2 values are used as a precision source."""
import math

import numpy as np
import torch
import torch.nn.functional as F


def quantize(weight, bits, importance=None):
    if weight.shape not in ((512, 2048), (2048, 512)) or bits not in (3, 4):
        raise ValueError("Invalid expert matrix")
    if weight.dtype not in (torch.bfloat16, torch.float16, torch.float32):
        raise ValueError("Floating point weight required")
    w = weight.float().reshape(-1, 32)
    if not torch.isfinite(w).all():
        raise ValueError("Nonfinite input matrix")
    limit = 1 << (bits-1)
    if importance is not None:
        if (importance.shape != (weight.shape[1],) or not torch.isfinite(importance).all()
                or (importance < 0).any()):
            raise ValueError("Invalid activation energies")
        energy = importance.float()
        # Shrink towards uniform weights to avoid overfitting a small capture.
        coeff = (energy / energy.mean().clamp_min(1e-16) + 1).repeat(weight.shape[0]).view(-1, 32)
    else:
        coeff = 1.0
    hi = w.abs().amax(1, keepdim=True)
    pos = w.gather(1, w.abs().argmax(1, keepdim=True)) > 0
    init = torch.where(pos, -hi, hi) / limit
    best = torch.full_like(init, torch.inf)
    chosen = torch.zeros_like(w)
    scales = torch.zeros_like(init)
    for rate in (0.76, 0.91, 1.0, 1.09):
        scale = init * rate
        for _ in range(3):
            safe = torch.where(scale == 0, 1.0, scale)
            q = (w / safe).round().clamp(-limit, limit-1)
            scale = ((w*q*coeff).sum(1, keepdim=True) /
                     (q.square()*coeff).sum(1, keepdim=True).clamp_min(1e-18))
        scale = scale.half().float()
        err = ((w-q*scale).square()*coeff).sum(1, keepdim=True)
        mask = err < best
        chosen = torch.where(mask, q, chosen)
        scales = torch.where(mask, scale, scales)
        best = torch.minimum(best, err)
    if not torch.isfinite(best).all():
        raise ValueError("Scale overflow")
    packed = (chosen+limit).byte().cpu().numpy()
    planes = [np.packbits((packed >> i) & 1, bitorder="little").tobytes() for i in range(bits)]
    return scales.half().cpu().numpy().astype("<f2").tobytes() + b"".join(planes)


def expert(x, weights):
    gate, up, down = weights
    return F.linear(F.silu(F.linear(x, gate)) * F.linear(x, up), down)


def evaluate(x, teacher, candidate):
    y = expert(x, teacher)
    test = expert(x, candidate)
    signal = y.square().sum().item()
    error = (test-y).square().sum().item()
    if not math.isfinite(error) or not math.isfinite(signal) or signal <= 0:
        raise ValueError("Invalid probe output")
    return error, signal
