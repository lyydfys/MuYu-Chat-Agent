"""MCAQ fixed-stride calibration for the Q2_K tier, without an inference-time residual."""
import numpy as np
import torch
from torch.nn import functional as F

from quant import expert


def basis(raw, width, device):
    """Two basis vectors per superblock, preserving all subcodes and 2-bit indices."""
    if width not in (512, 2048) or len(raw) != 4096*84:
        raise ValueError("Invalid Q2_K projection")
    rows, blocks = (1 << 20)//width, width//256
    data = torch.from_numpy(np.frombuffer(raw, np.uint8).copy().reshape(-1, 84)).to(device)
    coeff = data[:, :16].reshape(-1, 16, 1)
    codes = data[:, 16:80].reshape(-1, 2, 1, 32)
    shifts = torch.arange(0, 8, 2, device=device, dtype=torch.uint8)
    q = ((codes >> shifts.view(1, 1, 4, 1)) & 3).reshape(-1, 16, 16)
    pos = (q * (coeff & 15)).float()
    neg = -(coeff >> 4).expand_as(q).float()
    design = torch.stack([pos, neg], 1).reshape(rows, blocks, 2, 256)
    scale = data[:, 80:].contiguous().view(torch.float16).float().reshape(rows, blocks, 2)
    if not scale.isfinite().all():
        raise ValueError("Nonfinite base scale")
    return design, scale


def decode(design, scales):
    return (design * scales[..., None]).sum(2).flatten(1)


def fit_projection(raw, teacher, x, target, route, ridge=1.0, bound=0.08):
    """Minimize an output residual per row with a weight-space anchor to the base."""
    rows, width = teacher.shape
    if (x.ndim != 2 or x.shape[1] != width or target.shape != (len(x), rows)
            or route.shape != (len(x),) or not 0 < ridge or not 0 < bound <= 0.25
            or not route.isfinite().all() or (route < 0).any()):
        raise ValueError("Invalid fitting inputs")
    design, scale = basis(raw, width, x.device)
    w0 = decode(design, scale)
    residual = target - F.linear(x, w0)
    # Stabilize rare routes, limit leverage from a single unusually large activation.
    energy = x.square().mean(1).clamp_min(1e-20)
    importance = route.square()
    importance = (importance / importance.mean().clamp_min(1e-12)).clamp_max(8) + 1
    weights = (importance / (importance.sum()*energy)).sqrt()
    response = residual * weights[:, None]
    # Optimize relative scale changes. Each row has 4 or 16 coupled unknowns.
    b = design * scale[..., None]
    blocks = width//256
    features = torch.einsum("nbk,rbik->rnbi", (x*weights[:, None]).reshape(-1, blocks, 256), b)
    z = features.flatten(2)
    gram = z.transpose(1, 2) @ z
    rhs = z.transpose(1, 2) @ response.T.unsqueeze(-1)
    anchor = b @ b.transpose(-2, -1)
    for i in range(blocks):
        sl = slice(2*i, 2*i+2)
        gram[:, sl, sl] += ridge*anchor[:, i]
    diag = gram.diagonal(dim1=-2, dim2=-1)
    diag.add_(diag.mean(1, keepdim=True)*1e-3 + 1e-12)
    step = torch.linalg.solve(gram, rhs).view_as(scale)
    # Rescale the entire update to preserve its direction when one scale hits the cap.
    step = step / (step.abs().amax((1, 2), keepdim=True)/bound).clamp_min(1)
    proposal = (scale*(1+step)).half().float()
    candidate = decode(design, proposal)
    shift = candidate - w0
    after = ((target - F.linear(x, candidate))*weights[:, None]).square().sum(0)
    accept = after + ridge*shift.square().sum(1) < response.square().sum(0)
    if not torch.isfinite(step).all() or not torch.isfinite(after).all():
        raise ValueError("Nonfinite calibration")
    chosen = torch.where(accept[:, None, None], proposal, scale)
    data = np.frombuffer(raw, np.uint8).reshape(-1, 84).copy()
    data[:, 80:] = chosen.half().cpu().numpy().view(np.uint8).reshape(-1, 4)
    return data.tobytes(), decode(design, chosen), w0


def fit_expert(base, teacher, x, weights):
    # Gate/up fit the BF16 response. Down sees the actual fitted SwiGLU input.
    chunks, new, old = [], [], []
    for i in range(3):
        inp = x if i < 2 else F.silu(F.linear(x, new[0]))*F.linear(x, new[1])
        target = F.linear(x, teacher[i]) if i < 2 else expert(x, teacher)
        raw, fitted, before = fit_projection(base[i], teacher[i], inp, target, weights)
        chunks.append(raw)
        new.append(fitted)
        old.append(before)
    return chunks, new, old
