"""On-policy prefix training and exact fixed-text rejection replay."""

from __future__ import annotations

from dataclasses import dataclass

import numpy as np
import torch
from data import mapped
from draft_renewal import evaluate
from prefix_model import BLOCK, TEMPERATURE, merge, position_features, tap_norm
from torch.nn import functional as F


@dataclass
class PrefixExample:
    name: str
    tokens: torch.Tensor
    features: torch.Tensor
    local: torch.Tensor
    positions: tuple
    support: torch.Tensor
    mass: torch.Tensor
    wanted: torch.Tensor
    observed: torch.Tensor
    valid: torch.Tensor
    future: torch.Tensor
    extra_features: torch.Tensor | None


def prepare(task, mapping, vocab, device="cuda", extra_features=None):
    n = len(task.chosen)
    if n < 2 or n > 512:
        raise ValueError("prefix example length")
    # Reserved slots have no learnable output weights. Their only mass comes
    # from matching IDs already visible to the causal pointer.
    extended = mapping.copy()
    for i, token in enumerate(task.chosen):
        if extended[token] < 0:
            extended[token] = vocab + i
    local = extended[task.chosen]
    target = mapped(extended, task.ids)
    p = (task.probs * (task.ids == task.chosen[:, None])).sum(-1)
    if not (p > 0).all():
        raise ValueError("teacher choices missing from support")
    tokens = torch.as_tensor(task.chosen, device=device, dtype=torch.long)
    full = (
        torch.arange(n - 1, device=device)[None, :]
        + torch.arange(1, BLOCK + 1, device=device)[:, None]
    )
    future = full.clamp_max(n - 1)

    def labels(array, dtype):
        return torch.as_tensor(array, device=device, dtype=dtype)[future]

    extra = None
    if extra_features is not None:
        values = torch.as_tensor(extra_features, device=device, dtype=torch.float32)
        if values.shape != (n, 2048) or not torch.isfinite(values).all():
            raise ValueError("invalid auxiliary teacher features")
        extra = values
    return PrefixExample(
        f"{task.split}-{task.task}",
        tokens,
        torch.as_tensor(task.features, device=device),
        torch.as_tensor(local, device=device, dtype=torch.long),
        position_features(tokens),
        labels(target, torch.long),
        labels(task.probs, torch.float),
        labels(local, torch.long),
        labels(p, torch.float),
        full < n,
        future,
        extra,
    )


def predict(model, item, scale=1.0):
    gen, copy, alignment, states = model(
        item.features,
        item.tokens,
        item.local,
        item.positions,
        scale,
        item.extra_features,
    )
    q = merge(gen, copy, item.local)
    observed_q = q.gather(-1, item.wanted.unsqueeze(-1)).squeeze(-1)
    survival = torch.where(item.valid, (observed_q / item.observed).clamp_max(1), 0.0)
    return gen, copy, q, survival, alignment, states


def renewal_loss(survival):
    result = evaluate(survival.detach().T.cpu().numpy())
    gradient = torch.as_tensor(
        result.gradient.T, dtype=survival.dtype, device=survival.device
    )
    proxy = (gradient * (survival - survival.detach())).sum()
    return (result.cost + proxy) / survival.size(1)


@torch.no_grad()
def center_from_train(model, examples):
    """Compute channel statistics only on the training set."""
    moment = torch.zeros(10240, dtype=torch.float64, device=model.encode.weight.device)
    square = torch.zeros_like(moment)
    count = 0
    for item in examples:
        x = tap_norm(item.features)
        moment += x.sum(0)
        square += x.square().sum(0)
        count += len(x)
    if not count:
        raise ValueError("empty training corpus")
    mean = moment / count
    variance = (square / count - mean.square()).clamp_min(0)
    model.center = mean.float()
    model.gain = (variance + 0.15).rsqrt().float()


@torch.no_grad()
def folded_weights(model):
    """Compile the training-only calibration into the original linear layer."""
    result = model.state_dict()
    if model.center is not None:
        weight = model.encode.weight * model.gain[None, :]
        result["encode.weight"] = weight
        result["encode.bias"] = model.encode.bias - weight @ model.center
    return {
        key: value.detach().to(device="cpu", dtype=torch.float16, copy=True)
        for key, value in result.items()
    }


def loss(model, item, renewal_weight, anchor_weight=0.0):
    gen, _, q, survival, alignment, states = predict(model, item)
    target = item.support
    q_hit = q.gather(-1, target.clamp_min(0))
    p = item.mass * item.valid.unsqueeze(-1) * (target >= 0)
    p_gen = p * (target < model.vocab)
    gen_hit = gen.gather(-1, target.clamp(0, model.vocab - 1))
    weights = q.new_tensor(
        [2.4, 1.25, 0.75, 0.5, 0.35] if anchor_weight else [1.0, 0.85, 0.7, 0.6, 0.5]
    )[:, None]
    denom = (weights * item.valid).sum()

    def ce(probability, labels):
        return (
            -(weights * (probability.clamp_min(1.0e-20).log() * labels).sum(-1)).sum()
            / denom
        )

    distill = ce(q_hit, p) + 0.10 * ce(gen_hit, p_gen)
    latent = 1.0 - F.cosine_similarity(
        alignment.float(), states.detach()[item.future], dim=-1
    )
    latent = (latent * weights * item.valid).sum() / denom
    overlap = torch.minimum(q_hit * (target >= 0), p).sum(-1)
    overlap = (overlap * weights).sum() / denom
    objective = distill + 0.35 * latent - 0.5 * overlap
    if anchor_weight:
        # The verified teacher state at i+1 is an auxiliary training label.
        # It never conditions the proposal made from origin i.
        anchor_scores = model.output(model.post(states[1:])) / TEMPERATURE
        anchor_log = F.log_softmax(anchor_scores, dim=-1)
        observed = anchor_log.gather(1, target[0].clamp(0, model.vocab - 1))
        objective = objective - anchor_weight * (p_gen[0] * observed).sum(-1).mean()
    if renewal_weight:
        objective = objective + renewal_weight * renewal_loss(survival)
    return objective


@torch.no_grad()
def replay(model, examples, scale=1.0):
    model.eval()
    tasks = []
    for item in examples:
        _, copy, q, survival, _, _ = predict(model, item, scale)
        mass = q.gather(-1, item.support.clamp_min(0)) * (item.support >= 0)
        overlap = torch.minimum(mass[0], item.mass[0]).sum(-1)
        values = survival.T.cpu().numpy()
        result = evaluate(values)
        tasks.append(
            {
                "task": item.name,
                "tokens": len(values),
                "steps": result.cost,
                "delivery": len(values) / result.cost,
                "first_overlap": float(overlap.mean()),
                "mean_copy": float((1.0 - copy[0, :, -1]).mean()),
                "first_survival": float(values[:, 0].mean()),
            }
        )
    return {
        "delivery": float(np.mean([t["delivery"] for t in tasks])),
        "pooled": sum(t["tokens"] for t in tasks) / sum(t["steps"] for t in tasks),
        "first_overlap": float(np.mean([t["first_overlap"] for t in tasks])),
        "tasks": tasks,
    }
