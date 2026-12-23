"""Fixed-continuation rejection replay for history-conditioned block drafts."""

from __future__ import annotations

import sys
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from draft_renewal import evaluate
from history_data import HistoryWindows


@torch.no_grad()
def score_history(model, tasks, target_map, device="cuda", temperature=0.6):
    dataset = HistoryWindows(
        tasks, target_map, context_window=model.context_window, block=model.block
    )
    records = []
    model.eval()
    mapping = torch.as_tensor(target_map, device=device, dtype=torch.long)
    for task_index, task in enumerate(tasks):
        batch = dataset.task_batch(task_index)
        features = batch["features"].to(device)
        tokens = batch["tokens"].to(device)
        context_valid = batch["context_valid"].to(device)
        logits = model(features, tokens, context_valid, mapping)
        q = F.softmax(logits.float() / temperature, dim=-1)
        chosen_local = batch["chosen_local"].to(device)
        safe_local = chosen_local.clamp(min=0)
        q_chosen = q.gather(-1, safe_local.unsqueeze(-1)).squeeze(-1)
        p_chosen = batch["chosen_probability"].to(device)
        valid = batch["valid"].to(device)
        support = (chosen_local >= 0) & (p_chosen > 0) & valid
        survival = torch.where(
            support,
            (q_chosen / p_chosen.clamp_min(1.0e-12)).clamp(max=1.0),
            torch.zeros_like(q_chosen),
        )
        replay = evaluate(survival.cpu().numpy())
        target_local = batch["labels"]
        target_probs = batch["target_probs"]
        mass = (target_probs * (target_local >= 0)).sum(-1)
        target_coverage = mass[batch["valid"]].mean().item()
        origins = int(batch["valid"].shape[0])
        records.append(
            {
                "split": task.split,
                "task": task.task,
                "origins": origins,
                "steps": replay.cost,
                "delivery": origins / replay.cost,
                "mean_coverage": target_coverage,
                "survival": survival.mean(0).cpu().tolist(),
            }
        )
    return {
        "tasks": records,
        "delivery": float(np.mean([row["delivery"] for row in records])),
        "coverage": float(np.mean([row["mean_coverage"] for row in records])),
        "task_min": float(min(row["delivery"] for row in records)),
        "task_max": float(max(row["delivery"] for row in records)),
    }
