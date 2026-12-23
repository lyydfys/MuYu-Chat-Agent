"""Supervise the existing conditional scores without adding inference parameters."""
from __future__ import annotations

import torch
from torch.nn import functional as F

from prefix_objective import predict, renewal_loss
from prefix_model import TEMPERATURE


def schedule(options, term, epoch, fraction):
    progress = epoch - 1 + fraction - options[f"{term}_warmup_epochs"]
    weight = options["rank_weight" if term == "rank" else term]
    return weight * max(0.0, min(1.0, progress / options[f"{term}_ramp_epochs"]))


def conditional_rank(q, wanted, valid, weights, k):
    # The sparse choice is discrete. Gradients flow to the chosen merged
    # probabilities, including causal copy scores, on covered positions only.
    values, slots = q.topk(k, dim=-1)
    label = (slots == wanted.unsqueeze(-1)) & (values > 0)
    supervised = valid & label.any(dim=-1)
    target = (values * label).sum(-1)
    conditional = target / values.sum(-1).clamp_min(1e-20)
    active = supervised * weights
    return -(conditional.clamp_min(1e-20).log() * active).sum() / active.sum().clamp_min(1)


def loss(model, item, options, epoch, fraction):
    gen, _, q, survival, alignment, states = predict(model, item)
    target = item.support
    q_hit = q.gather(-1, target.clamp_min(0))
    p = item.mass * item.valid.unsqueeze(-1) * (target >= 0)
    p_gen = p * (target < model.vocab)
    gen_hit = gen.gather(-1, target.clamp(0, model.vocab - 1))
    weights = q.new_tensor(options["position_weights"])[:, None]
    denom = (weights * item.valid).sum().clamp_min(1.0)

    def cross_entropy(probability, labels):
        terms = -(probability.clamp_min(1e-20).log() * labels).sum(-1)
        return (weights * terms).sum() / denom

    objective = cross_entropy(q_hit, p) + options["generation"] * cross_entropy(gen_hit, p_gen)
    latent = 1.0 - F.cosine_similarity(alignment.float(), states.detach()[item.future], dim=-1)
    overlap = torch.minimum(q_hit * (target >= 0), p).sum(-1)
    objective += options["latent"] * (latent * weights * item.valid).sum() / denom
    objective -= options["overlap"] * (overlap * weights).sum() / denom
    if options["anchor_weight"]:
        # Future target states are labels and a separate training-only branch.
        scores = model.output(model.post(states[1:])) / TEMPERATURE
        log_probs = F.log_softmax(scores, dim=-1)
        observed = log_probs.gather(1, target[0].clamp(0, model.vocab - 1))
        objective -= options["anchor_weight"] * (p_gen[0] * observed).sum(-1).mean()
    rank = schedule(options, "rank", epoch, fraction)
    if rank:
        objective += rank * conditional_rank(q, item.wanted, item.valid, weights, options["rank_top_k"])
    renewal = schedule(options, "renewal", epoch, fraction)
    if renewal:
        objective += renewal * renewal_loss(survival)
    return objective
