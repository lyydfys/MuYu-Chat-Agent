"""Mergeable low-rank updates on the native RadixArk projections. No new deployment ops."""
import math

import torch
from torch import nn
import torch.nn.functional as F

from backbone_model import allowed, convolve, norm, rotate

DEFAULT = ("fc.weight", "attn_q", "attn_v", "attn_output", "ffn_down")


class Delta(nn.Module):
    def __init__(self, w, rank):
        super().__init__()
        self.down = nn.Parameter(torch.empty((rank, w.shape[1]), device=w.device))
        self.up = nn.Parameter(torch.zeros((w.shape[0], rank), device=w.device))
        nn.init.kaiming_uniform_(self.down, a=math.sqrt(5))

    def forward(self, x):
        return F.linear(F.linear(x, self.down.to(x.dtype)), self.up.to(x.dtype))

    def weight(self):
        return self.up @ self.down


def attention(q, k, v, mask, history):
    """Share the context K/V over the eight queries per KV head, including backprop."""
    b, n, heads, d = q.shape
    kv = k.shape[1]
    g = heads // kv
    def grouped(t):
        return torch.cat([t[:history].expand(b, -1, -1, -1),
                          t[history:].view(b, n, kv, d)], dim=1).transpose(1, 2)
    query = q.transpose(1, 2).reshape(b, kv, g*n, d)
    keep = mask.repeat(1, g, 1)[:, None]
    out = F.scaled_dot_product_attention(query, grouped(k), grouped(v), attn_mask=keep,
                                         scale=1. / math.sqrt(d))
    return out.reshape(b, heads, n, d).transpose(1, 2).reshape(b, n, heads*d)


class Adapter(nn.Module):
    """Keep frozen source tensors separate from trainable FP32 deltas."""
    def __init__(self, net, rank, projections=DEFAULT, adapt_norms=True):
        super().__init__()
        self.net = net.requires_grad_(False)
        self.delta = nn.ModuleDict()
        self.norms = nn.ParameterDict()
        for name, w in net.named_parameters():
            sub = name.split(".params.")[-1]
            if sub in projections and w.ndim == 2:
                self.delta[self.alias(name)] = Delta(w, rank)
            if adapt_norms and name.endswith("norm"):
                self.norms[self.alias(name)] = nn.Parameter(w.float().clone())

    @staticmethod
    def alias(name):
        return name.replace(".", "_")

    def changes(self):
        weights = {}
        for name, w in self.net.named_parameters():
            alias = self.alias(name)
            if alias in self.delta:
                weights[name] = (w.float() + self.delta[alias].weight()).to(w.dtype)
            if alias in self.norms:
                weights[name] = self.norms[alias].to(w.dtype)
        return weights

    def project(self, x, name, w):
        out = F.linear(x, w)
        alias = self.alias(name)
        return out if alias not in self.delta else out + self.delta[alias](x)

    def rms(self, x, name, w):
        alias = self.alias(name)
        if alias in self.norms:
            w = self.norms[alias].to(x.dtype)
        return norm(x, w)

    def block(self, i, x, ctx, mask, pos, all_pos):
        p = self.net.blocks[i].params
        prefix = f"blocks.{i}.params."
        b, n, d = x.shape
        def matrix(t, label):
            return self.project(t, prefix + label, p[label])
        def normalized(t, label):
            return self.rms(t, prefix + label, p[label])
        y = normalized(x, "attn_norm")
        dyn = matrix(y, "attn_conv_proj")
        y = convolve(y, p["attn_conv_base"], dyn, 0)
        q = matrix(y, "attn_q").view(b, n, d//128, 128)
        q = rotate(normalized(q, "attn_q_norm"), pos)
        z = torch.cat([ctx, y.reshape(-1, d)], 0)
        k = matrix(z, "attn_k").view(-1, 2, 128)
        k = rotate(normalized(k, "attn_k_norm"), all_pos)
        v = matrix(z, "attn_v").view(-1, 2, 128)
        a = attention(q, k, v, mask, len(ctx))
        x = x + convolve(matrix(a, "attn_output"), p["attn_conv_base"], dyn, 1)
        y = normalized(x, "ffn_norm")
        dyn = matrix(y, "ffn_conv_proj")
        y = convolve(y, p["ffn_conv_base"], dyn, 0)
        y = F.silu(matrix(y, "ffn_gate")) * matrix(y, "ffn_up")
        return x + convolve(matrix(y, "ffn_down"), p["ffn_conv_base"], dyn, 1)

    def forward(self, x, context, starts):
        if x.ndim != 3 or starts.shape != (len(x),) or len(context) + x.shape[1] > 2048:
            raise ValueError("invalid prefix or block length")
        mask = allowed(starts, len(context), x.shape[1])
        pos = starts[:, None] + torch.arange(x.shape[1], device=x.device)
        all_pos = torch.cat([torch.arange(len(context), device=x.device), pos.flatten()])
        ctx = self.rms(self.project(context, "fc.weight", self.net.fc.weight), "ctx_norm", self.net.ctx_norm)
        x = self.net.input(x)
        for i in range(len(self.net.blocks)):
            x = self.block(i, x, ctx, mask, pos, all_pos)
        return self.rms(x, "output_norm", self.net.output_norm)


def proposal_loss(h, head, labels, selector, top, temp, aux=.15, early=1.5, reference=None, anchor=.0):
    """Use all-vocab retrieval. Missing labels receive gradients only via the auxiliary loss."""
    from radix_model import scores
    with torch.no_grad():
        cand = torch.topk(h @ head.T, top, dim=-1).indices
    ids, p, prev, valid = labels
    same = ids.unsqueeze(-2) == cand.unsqueeze(-1)
    mass = (p.unsqueeze(-2) * same).sum(-1)
    # Score the actual native set of k. Never append oracle tokens to conditional proposals.
    w = head[cand]
    raw = (w.float() * h.float().unsqueeze(-2)).sum(-1)
    logits = scores(h, raw, prev, cand, selector)
    logq = (logits / temp).log_softmax(-1)
    ce = -(logq * mass).sum(-1)
    overlap = torch.minimum(logq.exp(), mass).sum(-1)
    # Also move uncovered tokens above the top-k boundary. Do not treat the conditional
    # label as the only possible future. Later positions marginalize unknown predecessors.
    extra = (ids >= 0) & ~same.any(-2)
    extra_logits = (head[ids.clamp_min(0)].float() * h.float().unsqueeze(-2)).sum(-1)
    combined = torch.cat([raw, extra_logits.masked_fill(~extra, -1.e4)], -1)
    weights = torch.cat([mass, p * extra], -1)
    aux_loss = -(combined.log_softmax(-1) * weights).sum(-1)
    scale = valid * h.new_tensor([early, 1.25, 1., .75, .55, .35, .25], dtype=torch.float32)[:h.shape[1]]
    objective = .30 * ce - overlap + aux * aux_loss
    if anchor > 0:
        if reference is None:
            raise ValueError("missing original draft prediction")
        with torch.no_grad():
            ref_raw = (w.float() * reference.float().unsqueeze(-2)).sum(-1)
            prior = (scores(reference, ref_raw, prev, cand, selector) / temp).log_softmax(-1)
        kl = (prior.exp() * (prior - logq)).sum(-1)
        cosine = 1. - F.cosine_similarity(h.float(), reference.float(), dim=-1)
        objective = objective + anchor * (kl + 5. * cosine)
    return (objective * scale).sum() / scale.sum().clamp_min(1.)


def conditional_labels(task, origins, width):
    step = origins[:, None] + torch.arange(1, width + 1, device=origins.device)
    valid = step < len(task["chosen"])
    step = step.clamp_max(len(task["chosen"]) - 1)
    return task["ids"][step], task["probs"][step], task["chosen"][step-1], valid
