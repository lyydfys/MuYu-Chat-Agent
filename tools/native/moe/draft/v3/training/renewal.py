"""Differentiable expected token-delivery objective for rejection sampling."""

from __future__ import annotations

import sys

import numpy as np
import torch
from torch.nn import functional as F

sys.path.insert(0, "tools/native/moe/draft")
from data import mapped
from draft_renewal import evaluate


def objective(model, task, target_map, map_tensor, device):
    n = len(task.chosen) - 1
    features = torch.from_numpy(np.ascontiguousarray(task.features[:n])).to(device)
    state = model.begin(features)
    survival = []
    cross_entropy = []
    count = 0
    for position in range(5):
        current = np.minimum(np.arange(n) + position, len(task.chosen) - 1)
        token = torch.as_tensor(task.chosen[current], device=device, dtype=torch.long)
        logits, state = model.step(token, state, map_tensor)
        future = np.minimum(np.arange(n) + position + 1, len(task.chosen) - 1)
        valid = np.arange(n) + position + 1 < len(task.chosen)
        target_ids = task.ids[future]
        target_probabilities = task.probs[future]
        local_ids = mapped(target_map, target_ids)
        label_mask = (local_ids >= 0) & (target_probabilities > 0)
        target = torch.as_tensor(target_probabilities, device=device)
        gather_ids = torch.as_tensor(
            local_ids.clip(min=0), device=device, dtype=torch.long
        )
        log_q = F.log_softmax(logits.float() / 0.6, dim=-1)
        weights = target * torch.as_tensor(
            label_mask, device=device, dtype=target.dtype
        )
        mass = weights.sum(-1)
        valid_tensor = torch.as_tensor(valid, device=device)
        active = (mass > 0) & valid_tensor
        if bool(active.any()):
            row_loss = -(weights * log_q.gather(1, gather_ids)).sum(-1)
            cross_entropy.append((row_loss / mass.clamp_min(1.0e-8))[active].mean())
            count += int(active.sum())

        local_wanted = torch.as_tensor(
            target_map[task.chosen[future]], device=device, dtype=torch.long
        )
        target_probability = (
            target
            * torch.as_tensor(target_ids == task.chosen[future, None], device=device)
        ).sum(-1)
        q = torch.softmax(logits.float() / 0.6, dim=-1)
        q_probability = torch.zeros(n, device=device)
        present = (local_wanted >= 0) & valid_tensor
        if bool(present.any()):
            rows = torch.arange(n, device=device)[present]
            q_probability[present] = q[rows, local_wanted[present]]
        keep = torch.where(
            present,
            (q_probability / target_probability.clamp_min(1.0e-12)).clamp(max=1.0),
            torch.zeros_like(q_probability),
        )
        survival.append(keep)

    accepted = torch.stack(survival, dim=-1)
    expected = evaluate(accepted.detach().cpu().numpy())
    gradient = torch.as_tensor(expected.gradient, device=device, dtype=accepted.dtype)
    delivery_loss = expected.cost + (gradient * (accepted - accepted.detach())).sum()
    auxiliary = (
        torch.stack(cross_entropy).mean() if cross_entropy else delivery_loss * 0
    )
    return (
        delivery_loss / max(1, n) + 0.05 * auxiliary,
        expected.cost / max(1, n),
        float(auxiliary.detach()),
        count,
    )
