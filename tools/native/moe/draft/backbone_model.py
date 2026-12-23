"""Trainable DFlash2 replica for committed-prefix experiments on synthetic traces.

The target attention keys for a draft step come only from earlier commits.
Noise attention is causal for MCA Code v2. Current experiments are bounded
to one prompt per forward call and the first 2048 positions.
"""
import math
import torch
from torch import nn
from torch.nn import functional as F


def rotate(x, pos):
    half = x.shape[-1] // 2
    freqs = torch.arange(half, device=x.device, dtype=torch.float32)
    angles = pos[..., None, None].float() * (1.e7 ** (-freqs / half))
    c, s = torch.cos(angles).to(x.dtype), torch.sin(angles).to(x.dtype)
    a, b = x.chunk(2, dim=-1)
    return torch.cat([a*c - b*s, a*s + b*c], -1)


def norm(x, weight):
    return F.rms_norm(x, (x.shape[-1],), weight, eps=1.e-6)


def convolve(x, base, dynamic, side):
    b, n, d = x.shape
    a = dynamic.reshape(b, n, 2, 2, d // 16)[:, :, side]
    taps = a.repeat_interleave(16, dim=-1) + base[side]
    return taps[:, :, 0] * x + taps[:, :, 1] * F.pad(x[:, :-1], (0, 0, 1, 0))


def allowed(starts, length, width):
    idx = torch.arange(width, device=starts.device)
    context = torch.arange(length, device=starts.device)[None] < starts[:, None]
    return torch.cat([context[:, None].expand(-1, width, -1),
                      (idx[:, None] >= idx[None]).expand(len(starts), -1, -1)], -1)


class Block(nn.Module):
    def __init__(self, d):
        super().__init__()
        if d % 256:
            raise ValueError("expected an even number of 128-d heads")
        self.d = d
        self.params = nn.ParameterDict()
        for name, shape in {
                "attn_norm": (d,), "attn_q": (d,d), "attn_k": (256,d),
                "attn_v": (256,d), "attn_q_norm": (128,), "attn_k_norm": (128,),
                "attn_output": (d,d), "ffn_norm": (d,), "ffn_gate": (3*d,d),
                "ffn_up": (3*d,d), "ffn_down": (d,3*d),
                "attn_conv_proj": (d//4,d), "ffn_conv_proj": (d//4,d),
                "attn_conv_base": (2,2,d), "ffn_conv_base": (2,2,d)}.items():
            self.params[name] = nn.Parameter(torch.empty(*shape))

    def forward(self, x, ctx, mask, positions, ctx_weights=None):
        p = self.params
        b, n, d = x.shape
        y = norm(x, p["attn_norm"])
        dyn = F.linear(y, p["attn_conv_proj"])
        y = convolve(y, p["attn_conv_base"], dyn, 0)
        q = F.linear(y, p["attn_q"]).view(b, n, d//128, 128)
        q = rotate(norm(q, p["attn_q_norm"]), positions)
        if ctx_weights is None:
            z = torch.cat([ctx, y.reshape(-1, d)], 0)
            k = F.linear(z, p["attn_k"])
            v = F.linear(z, p["attn_v"])
        else:
            def combine(w, name):
                return torch.cat([F.linear(ctx, w), F.linear(y.reshape(-1, d), p[name])])
            k = combine(ctx_weights[0], "attn_k")
            v = combine(ctx_weights[1], "attn_v")
        k = norm(k.view(-1, 2, 128), p["attn_k_norm"])
        flat_pos = torch.cat([torch.arange(len(ctx), device=x.device), positions.flatten()])
        k = rotate(k, flat_pos)
        v = v.view(-1, 2, 128)
        def grouped(t):
            history = t[:len(ctx)].expand(b, -1, -1, -1)
            query = t[len(ctx):].view(b, n, 2, 128)
            return torch.cat([history, query], dim=1).transpose(1, 2).repeat_interleave(d//256, dim=1)
        a = F.scaled_dot_product_attention(q.transpose(1, 2), grouped(k), grouped(v),
                                           attn_mask=mask[:, None], scale=1./math.sqrt(128.))
        a = F.linear(a.transpose(1, 2).reshape(b, n, d), p["attn_output"])
        x = x + convolve(a, p["attn_conv_base"], dyn, 1)
        if hasattr(self, "ffn_observer"):
            self.ffn_observer(x)
        y = norm(x, p["ffn_norm"])
        dyn = F.linear(y, p["ffn_conv_proj"])
        y = convolve(y, p["ffn_conv_base"], dyn, 0)
        y = F.silu(F.linear(y, p["ffn_gate"])) * F.linear(y, p["ffn_up"])
        return x + convolve(F.linear(y, p["ffn_down"]), p["ffn_conv_base"], dyn, 1)


class Backbone(nn.Module):
    def __init__(self, d=2048):
        super().__init__()
        self.fc = nn.Linear(10240, d, bias=False)
        self.input = nn.Linear(2048, d, bias=False) if d != 2048 else nn.Identity()
        self.ctx_norm = nn.Parameter(torch.ones(d))
        self.output_norm = nn.Parameter(torch.ones(d))
        self.blocks = nn.ModuleList(Block(d) for _ in range(5))

    def forward(self, noise, context, starts):
        if (noise.ndim != 3 or noise.shape[-1] != 2048 or context.ndim != 2 or
                context.shape[-1] != 10240 or starts.shape != (len(noise),) or
                len(context) + noise.shape[1] > 2048):
            raise ValueError("unexpected feature shape or sliding-window length")
        mask = allowed(starts, len(context), noise.shape[1])
        positions = starts[:, None] + torch.arange(noise.shape[1], device=noise.device)
        ctx = norm(self.fc(context), self.ctx_norm)
        x = self.input(noise)
        for layer in self.blocks:
            x = layer(x, ctx, mask, positions)
        return norm(x, self.output_norm)
