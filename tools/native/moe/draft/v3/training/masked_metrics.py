"""Acceptance and expected delivery metrics for independent masked-block drafts."""

from __future__ import annotations

import sys

import numpy as np
import torch
from data import mapped
from torch.nn import functional as F

sys.path.insert(0, "tools/native/moe/draft")
from draft_renewal import evaluate


@torch.no_grad()
def score_masked(model, tasks, target_map, device="cuda", temperature=0.6, batch_size=128):
    mapping = torch.as_tensor(target_map, device=device, dtype=torch.long)
    records = []
    model.eval()
    for task in tasks:
        length = len(task.chosen)
        origins = length - 1
        if origins < 1:
            raise ValueError("short task")
        survival = np.zeros((origins, model.block), dtype=np.float64)
        coverage = []
        for start in range(0, origins, batch_size):
            end = min(origins, start + batch_size)
            rows = end - start
            features = torch.from_numpy(
                np.ascontiguousarray(task.features[start:end])
            ).to(device)
            anchor = torch.as_tensor(
                task.chosen[start:end], device=device, dtype=torch.long
            )
            q = F.softmax(model(features, anchor, mapping).float() / temperature, dim=-1)
            for position in range(model.block):
                origin = np.arange(start, end)
                future = origin + position + 1
                valid = future < length
                future_clipped = np.minimum(future, length - 1)
                ids = task.ids[future_clipped]
                probs = task.probs[future_clipped]
                local_ids = mapped(target_map, ids)
                mass = (probs * (local_ids >= 0)).sum(-1)
                if valid.any():
                    coverage.extend(mass[valid].tolist())
                wanted = task.chosen[future_clipped]
                wanted_local = target_map[wanted]
                target_probability = (
                    probs * (ids == wanted[:, None])
                ).sum(-1)
                present = (wanted_local >= 0) & valid
                q_probability = np.zeros(rows, dtype=np.float32)
                if present.any():
                    row_indices = np.flatnonzero(present)
                    token_ids = torch.as_tensor(
                        wanted_local[present], device=device, dtype=torch.long
                    )
                    q_probability[present] = (
                        q[
                            torch.as_tensor(row_indices, device=device),
                            position,
                            token_ids,
                        ]
                        .cpu()
                        .numpy()
                    )
                reached = present & (target_probability > 0)
                survival[start:end, position][reached] = np.minimum(
                    1.0,
                    q_probability[reached]
                    / target_probability[reached].clip(min=1.0e-12),
                )
        result = evaluate(survival)
        records.append(
            {
                "split": task.split,
                "task": task.task,
                "n": origins,
                "steps": result.cost,
                "delivery": origins / result.cost,
                "mean_coverage": float(np.mean(coverage)),
                "survival": [float(survival[:, i].mean()) for i in range(model.block)],
            }
        )
    return {
        "tasks": records,
        "delivery": float(np.mean([row["delivery"] for row in records])),
        "coverage": float(np.mean([row["mean_coverage"] for row in records])),
        "task_min": float(min(row["delivery"] for row in records)),
        "task_max": float(max(row["delivery"] for row in records)),
    }
