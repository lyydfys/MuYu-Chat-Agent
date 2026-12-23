"""Risk under sampled verification, including the probability of reaching later proposals."""
from __future__ import annotations

import torch
from torch.nn import functional as F

from radix_model import TEMP, TOP, scores
from joint_model import retrieve


def horizon(weights, like):
    """Probability that each position exists under a width mixture."""
    n = like.shape[-1]
    if not weights or max(weights) != n or min(weights) < 1 or min(weights.values()) < 0:
        raise ValueError("invalid width mixture")
    total = sum(weights.values())
    if not total > 0:
        raise ValueError("empty width mixture")
    return like.new_tensor([sum(v for k, v in weights.items() if k >= j) / total for j in range(1, n + 1)],
                           dtype=torch.float32)


def overlap_paths(q, mass, hit, truth, valid):
    """Condition the prefix on sampled target tokens, marginalize the terminal token.

    Given an observed output y ~ p the verifier reached through acceptance
    with probability min(1,q(y)/p(y)). For the last token at each length the
    sum over possible y is known exactly as sum min(p,q). The paths term
    includes all previous acceptances, including zero following a support miss.
    """
    overlap = torch.minimum(q, mass).sum(-1) * valid
    accepted = (((q * hit).sum(-1) / truth.clamp_min(1.e-20)).clamp_max(1.)) * valid
    reach = torch.cat([torch.ones_like(accepted[:, :1]), accepted[:, :-1]], -1).cumprod(-1)
    return overlap, reach, reach * overlap


def objective(prediction, prior, data, origins, head, gate, fixed, widths, anchor, aux):
    """Optimize exact proposal support and supervise missed targets only outside that support."""
    n = prediction.size(1)
    step = origins[:, None] + torch.arange(1, n + 1, device=origins.device)
    valid = step < len(data["chosen"])
    step = step.clamp_max(len(data["chosen"]) - 1)
    ids, p = data["ids"][step], data["probs"][step]
    previous, actual = data["chosen"][step - 1], data["chosen"][step]
    truth = (p * (ids == actual.unsqueeze(-1))).sum(-1)
    cand = retrieve(prediction, head, TOP)
    same = ids.unsqueeze(-2) == cand.unsqueeze(-1)
    mass = (p.unsqueeze(-2) * same).sum(-1)
    selected_head = head[cand].float()
    raw = (selected_head * prediction.float().unsqueeze(-2)).sum(-1)
    logits = gate(dict(hidden=prediction, unary=raw, previous=previous, candidates=cand))
    logq = (logits / TEMP).log_softmax(-1)
    q = logq.exp()
    overlap, reach, eal = overlap_paths(q, mass, cand == actual.unsqueeze(-1), truth, valid)
    support = horizon(widths, valid)
    # Remaining achievable prefix gain, with a small floor after an early miss.
    gain = (support * eal.detach()).flip(-1).cumsum(-1).flip(-1)
    weights = (.2 * support + .8 * gain) * valid
    weights = weights / weights.sum().clamp_min(1.)
    conditional_ce = -(mass * logq).sum(-1)
    with torch.no_grad():
        raw_prior = (selected_head * prior.float().unsqueeze(-2)).sum(-1)
        initial = (scores(prior, raw_prior, previous, cand, fixed) / TEMP).log_softmax(-1)
    kl = (initial.exp() * (initial - logq)).sum(-1)
    cosine = 1. - F.cosine_similarity(prior.float(), prediction.float(), dim=-1)
    # A missing target cannot affect selector CE. Move such tokens above the retrieval
    # boundary via a separate unary normalization. Never insert an oracle candidate.
    extra = (ids >= 0) & ~same.any(-2)
    extra_logits = (head[ids.clamp_min(0)].float() * prediction.float().unsqueeze(-2)).sum(-1)
    augmented = torch.cat([raw, extra_logits.masked_fill(~extra, -1.e4)], -1)
    labels = torch.cat([mass, p * extra], -1)
    auxiliary = -(labels * augmented.log_softmax(-1)).sum(-1)
    local = .25 * conditional_ce - .35 * overlap + aux * auxiliary + anchor * (kl + 5. * cosine)
    return (weights * local).sum() - .65 * (support * eal).sum() / (support * valid).sum().clamp_min(1.)
