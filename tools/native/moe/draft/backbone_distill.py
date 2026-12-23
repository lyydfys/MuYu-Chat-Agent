"""Offline narrow DFlash2 training on checked, synthetic committed contexts."""
import math
import numpy as np
import torch
from torch.nn import functional as F

from calibrate import require
from backbone_surgery import narrow
from backbone_eval import quantize


def summarize(rows):
    return {k: float(np.mean([v[k] for v in rows])) for k in ("first", "overlap", "coverage")}


@torch.no_grad()
def measure(heads, items, net=None, recover=None, folded=None):
    rows = []
    for item in items:
        if net is None:
            z = item.reference()
        else:
            h = item.apply(net)
            projected = folded if folded is not None else heads.folded(recover) if recover is not None else None
            z = heads.score(item, h, projected)
            recovered = h if recover is None else h @ recover
            z["cosine"] = float(F.cosine_similarity(recovered[:, 1:], item.out[:, 1:], dim=-1).mean())
        rows.append(z)
    result = summarize(rows)
    result.update(rows=rows)
    if net is not None:
        result["cosine"] = float(np.mean([r["cosine"] for r in rows]))
    return result


def objective(heads, item, net, recover, indices):
    raw = net(item.x[indices], item.ctx, item.pos[indices])[:, 1:]
    h = raw.float() @ recover
    ref = item.out[indices, 1:]
    # Every noise slot has an observed draft teacher, even past rejection.
    # Only actually reached rows can supervise the target distribution.
    loss = 1 - F.cosine_similarity(h, ref, dim=-1).mean()
    loss = loss + .1 * (h-ref).square().mean() / ref.square().mean().clamp_min(1e-8)
    idx = torch.full((len(item.x),), -1, dtype=torch.long, device=h.device)
    idx[indices] = torch.arange(len(indices), device=h.device)
    local = idx[item.blocks]
    used = local >= 0
    reached = h[local[used], item.steps[used]]
    out = F.linear(reached, heads.head)
    with torch.no_grad():
        oracle = F.linear(item.out[item.blocks[used], item.steps[used]+1], heads.head)
        probs = (oracle / 1.5).softmax(-1)
    kd = F.kl_div(F.log_softmax(out / 1.5, dim=-1), probs, reduction="batchmean")
    # Loss on target support uses the draft vocabulary without changing p.
    loc = heads.inverse[item.ids[used]]
    p = item.probs[used] * (loc >= 0)
    prior = F.log_softmax(out, dim=-1).gather(1, loc.clamp_min(0))
    supervised = -(prior * p).sum(-1).mean()
    return loss + .08*kd + .018*supervised


def init(teacher, train, width):
    return narrow(teacher, torch.cat([r.ctx[:int(r.pos[-1])] for r in train]),
                  torch.cat([r.out[:, 1:] for r in train]), width)


def optimize(heads, train, net, recover, epochs, report, seed=42, batch=24, lr=8.e-5):
    require(epochs > 0 and batch > 0 and lr > 0 and train, "empty training")
    order = np.random.default_rng(seed)
    rng = torch.Generator(device=recover.device).manual_seed(seed)
    learn = [*net.parameters(), recover.requires_grad_()]
    opt = torch.optim.AdamW(learn, lr=lr, weight_decay=.01, fused=recover.is_cuda)
    n = sum(math.ceil(len(item.x)/batch) for item in train) * epochs
    step = 0
    for epoch in range(1, epochs+1):
        losses = []
        for i in order.permutation(len(train)):
            item = train[i]
            perm = torch.randperm(len(item.x), generator=rng, device=recover.device)
            for indices in perm.split(batch):
                step += 1
                opt.param_groups[0]["lr"] = lr * min(1., step/max(.04*n, 1)) * (.55+.45*math.cos(math.pi*step/n))
                opt.zero_grad(set_to_none=True)
                # Keep normalization, rotary and softmax in FP32.
                loss = objective(heads, item, net, recover, indices)
                require(bool(loss.isfinite()), "nonfinite training loss")
                loss.backward()
                torch.nn.utils.clip_grad_norm_(learn, 1., error_if_nonfinite=True)
                opt.step()
                losses.append(float(loss.detach()))
        if epoch in (1, 2, 4, 8, 12, 16, 24, 32, 48, 64, epochs):
            report(epoch, float(np.mean(losses)))
    opt.zero_grad(set_to_none=True)
    require(step == n, "short training run")
    recover.requires_grad_(False)
    return step


@torch.no_grad()
def pack_in_place(heads, net, recover):
    """Evaluate quantization of weights, with float activations and FP32 norms."""
    counts = {}
    for name, p in net.named_parameters():
        if p.ndim == 2:
            packed, counts[name] = quantize(p, 8 if name == 'input.weight' else 4)
            p.copy_(packed)
        else:
            counts[name] = p.numel()*4
    head, gate = heads.folded(recover)
    head, counts["head"] = quantize(head, 4)
    gate, counts["gate"] = quantize(gate, 8)
    return (head, gate), counts
