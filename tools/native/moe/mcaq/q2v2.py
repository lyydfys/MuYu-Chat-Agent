"""BF16 -> calibrated, fixed-stride Q2_K. No additional inference operators."""
import ctypes as c
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

import overlay
import pilot
import refit
from quant import expert
from scale_patch import STRIDE


def quantizer(library):
    """Load the host ggml C API once. Call with a whole contiguous projection."""
    lib = c.CDLL(str(Path(library).resolve(strict=True)))
    fn = lib.ggml_quantize_chunk
    fn.argtypes = [c.c_int, c.c_void_p, c.c_void_p, c.c_int64, c.c_int64, c.c_int64, c.c_void_p]
    fn.restype = c.c_size_t

    def pack(inputs):
        matrix, energy = inputs
        x = matrix.detach().contiguous().numpy()
        w = energy.detach().contiguous().numpy()
        if (x.shape not in overlay.SHAPES or w.shape != (x.shape[1],)
                or x.dtype != np.float32 or w.dtype != np.float32
                or not np.isfinite(x).all() or not np.isfinite(w).all()
                or (w < 0).any() or not (w > 0).any()):
            raise ValueError("Invalid Q2_K quantization inputs")
        dst = np.empty(STRIDE, dtype=np.uint8)
        length = fn(10, x.ctypes.data, dst.ctypes.data, 0, *x.shape, w.ctypes.data)
        if length != STRIDE or not np.isfinite(dst.reshape(-1, 84)[:, 80:].copy().view("<f2")).all():
            raise ValueError("Failed Q2_K quantization")
        return dst.tobytes()
    return pack


def decode(raw, device):
    if len(raw) != 3:
        raise ValueError("Missing projection")
    return [refit.decode(*refit.basis(b, shape[1], device))
            for b, shape in zip(raw, overlay.SHAPES)]


def loss(x, target, matrices, route):
    diff = (expert(x, matrices) - expert(x, target)).square().sum(1)
    power = route.square()
    if not diff.isfinite().all() or not power.isfinite().all():
        raise ValueError("Nonfinite projection error")
    return diff.mean(), (power * diff).sum()


def passes(before, after):
    # No route on the validation capture means there is no evidence for extra fitting.
    return (after[0] <= before[0] and before[1] > 0 and after[1] < 0.995 * before[1])


@torch.inference_mode()
def compensate(raw, target, cal, fit, device):
    """Fit only Down scale pairs against the actual quantized SwiGLU state."""
    current = decode(raw, device)
    target = [w.to(device) for w in target]
    x, w = (a.to(device) for a in cal)
    z, v = (a.to(device) for a in fit)
    g, u, _ = current
    h = F.silu(F.linear(x, g)) * F.linear(x, u)
    proposal, down, _ = refit.fit_projection(
        raw[2], target[2], h, expert(x, target), w, ridge=2.0, bound=0.04)
    changed = [g, u, down]
    before = loss(z, target, current, v)
    after = loss(z, target, changed, v)
    if passes(before, after) and passes(loss(x, target, current, w), loss(x, target, changed, w)):
        return (*raw[:2], proposal)
    return raw


@torch.inference_mode()
def convert_batch(items, cal, fit, pack, pool, device, *, adjust=False):
    """Keep the C quantizer busy across all projections of this bounded batch."""
    x = torch.cat([cal[0], fit[0]])
    jobs = []
    for eid, target in items:
        energy = pilot.weights_for(target, x)
        tasks = [pool.submit(pack, pair) for pair in zip(target, energy)]
        jobs.append((eid, target, tasks))
    for eid, target, tasks in jobs:
        raw = tuple(f.result() for f in tasks)
        a, b = cal[1][:, eid], fit[1][:, eid]
        changed = raw
        if adjust and (a > 0).sum() >= 4 and (b > 0).sum() >= 4:
            changed = compensate(raw, target, (cal[0], a), (fit[0], b), device)
        yield eid, changed, changed is not raw

