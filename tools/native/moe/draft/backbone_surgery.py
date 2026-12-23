"""Calibration-only channel surgery for the five-layer Code v2 student."""
import torch
from torch.nn import functional as F

from backbone_model import Backbone
from calibrate import require


def selected(scores, keep, groups=1):
    """Retain equal counts in each KV group and keep original order."""
    require(scores.ndim == 1 and groups > 0 and len(scores) % groups == 0 and
            0 < keep <= len(scores) and keep % groups == 0, "uneven channel split")
    require(bool(torch.isfinite(scores).all()), "nonfinite channel score")
    m = scores.reshape(groups, -1)
    idx = m.argsort(dim=1, descending=True, stable=True)[:, :keep // groups]
    offsets = torch.arange(groups, device=m.device)[:, None] * m.shape[1]
    return (idx + offsets).flatten().sort().values


def expand(idx, size):
    return (idx[:, None] * size + torch.arange(size, device=idx.device)).flatten()


def reconstruct(x, idx, penalty=.03):
    """Map retained channels to originals, preserving retained columns exactly."""
    require(x.ndim == 2 and len(x) and 0 < penalty <= 1 and idx.ndim == 1 and
            0 < len(idx) <= x.shape[1] and int(idx.min()) >= 0 and
            int(idx.max()) < x.shape[1] and len(idx.unique()) == len(idx), "bad calibration")
    y = x[:, idx].float()
    a = y.T @ y
    a.diagonal().add_(a.diagonal().mean().clamp_min(1.e-8) * penalty)
    solution = torch.linalg.solve(a, y.T @ x.float())
    solution[:, idx] = torch.eye(len(idx), device=x.device)
    return solution


def fit_output(x, y, penalty=.03):
    """Calibrate a narrower output projection against the full residual."""
    require(x.ndim == 2 and y.ndim == 2 and len(x) == len(y) > 0 and
            0 < penalty <= 1, "unpaired outputs")
    a = x.T @ x
    a.diagonal().add_(a.diagonal().mean().clamp_min(1.e-8) * penalty)
    return torch.linalg.solve(a, x.T @ y)


@torch.no_grad()
def narrow(teacher, ctx_rows, outputs, width=1024):
    """Initialize every parameter from a frozen teacher and train-only rows.

    Residual groups stay intact for the two causal convolution taps. GQA
    pruning operates on whole 128-d query heads. K and V keep both heads.
    """
    d = teacher.fc.out_features
    device = outputs.device
    require(d == 2048 and width in (1024, 1536) and outputs.shape[-1] == d and
            ctx_rows.shape[-1] == teacher.fc.in_features, "incompatible calibration shapes")
    require(not any(p.requires_grad for p in teacher.parameters()), "teacher must be frozen")
    ctx = F.rms_norm(teacher.fc(ctx_rows), (d,), teacher.ctx_norm, eps=1.e-6)
    state = outputs.flatten(0, -2)
    score = state.square().mean(0) / state.square().mean().clamp_min(1.e-8)
    score += ctx.square().mean(0) / ctx.square().mean().clamp_min(1.e-8)
    groups = selected(score.view(-1, 16).sum(-1), width // 16)
    residual = expand(groups, 16)
    conv = (groups[None, :] + torch.arange(4, device=device)[:, None] * (d // 16)).flatten()
    recover = reconstruct(state, residual)
    ctx_map = reconstruct(ctx, residual)
    with torch.device("meta"):
        student = Backbone(width)
    student.to_empty(device=device)
    for param in student.parameters():
        param.fill_(float("nan"))
    student.input.weight.zero_()
    student.input.weight[torch.arange(width, device=device), residual] = 1.
    student.fc.weight.copy_(teacher.fc.weight[residual])
    student.ctx_norm.copy_(teacher.ctx_norm[residual])
    student.output_norm.copy_(teacher.output_norm[residual])
    for layer, dest in zip(teacher.blocks, student.blocks):
        src, out = layer.params, dest.params
        def norm(name):
            return src[name].square().mean(0).sqrt()
        heads = selected(norm("attn_output").view(-1, 128).sum(1), width//128, 2)
        q = expand(heads, 128)
        strength = norm("ffn_down") * src["ffn_gate"].norm(dim=1) * src["ffn_up"].norm(dim=1)
        ff = selected(strength, 3*width)
        for name in ("attn_norm", "ffn_norm"):
            out[name].copy_(src[name][residual])
        for name in ("attn_q_norm", "attn_k_norm"):
            out[name].copy_(src[name])
        for name in ("attn_k", "attn_v"):
            out[name].copy_(src[name] @ ctx_map.T)
        for prefix in ("attn", "ffn"):
            base, proj = prefix+"_conv_base", prefix+"_conv_proj"
            out[base].copy_(src[base][:, :, residual])
            out[proj].copy_(src[proj][conv][:, residual])
        for name, idx in (("attn_q", q), ("ffn_gate", ff), ("ffn_up", ff)):
            out[name].copy_(src[name][idx][:, residual])
        for name, idx in (("attn_output", q), ("ffn_down", ff)):
            out[name].copy_(src[name][residual][:, idx] * (d / width)**.5)
    require(all(bool(torch.isfinite(p).all()) for p in student.parameters()),
            "uninitialized student parameter")
    return student, recover, residual
