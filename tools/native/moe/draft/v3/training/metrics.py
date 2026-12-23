"""Expected token delivery on fixed on-policy target strings using exact rejection survival."""

import sys

import numpy as np
import torch
from data import mapped
from torch.nn import functional as F

sys.path.insert(0, "tools/native/moe/draft")
from draft_renewal import evaluate


@torch.no_grad()
def score(model, tasks, target_map, device="cuda", temperature=0.6):
    mapping = torch.as_tensor(target_map, device=device, dtype=torch.long)
    records = []
    model.eval()
    for t in tasks:
        n = len(t.chosen)
        origins = n - 1
        if origins < 1:
            raise ValueError("short task")
        x = torch.from_numpy(np.ascontiguousarray(t.features[:origins])).to(device)
        state = model.begin(x)
        survival = np.zeros((origins, 5), dtype=np.float64)
        coverage = []
        for j in range(5):
            current = np.minimum(np.arange(origins) + j, n - 1)
            toks = torch.as_tensor(t.chosen[current], device=device, dtype=torch.long)
            logits, state = model.step(toks, state, mapping)
            q = F.softmax(logits.float() / temperature, dim=-1)
            future = np.minimum(np.arange(origins) + j + 1, n - 1)
            valid = np.arange(origins) + j + 1 < n
            pids = t.ids[future]
            probs = t.probs[future]
            local = mapped(target_map, pids)
            mass = (probs * (local >= 0)).sum(-1)
            coverage.extend(mass[valid].tolist())
            wanted = t.chosen[future]
            qid = target_map[wanted]
            ptrue = (probs * (pids == wanted[:, None])).sum(-1)
            qtrue = np.zeros(origins, dtype=np.float32)
            present = (qid >= 0) & valid
            if present.any():
                qtrue[present] = (
                    q[
                        torch.as_tensor(np.flatnonzero(present), device=device),
                        torch.as_tensor(qid[present], device=device),
                    ]
                    .cpu()
                    .numpy()
                )
            a = np.zeros(origins, dtype=np.float64)
            good = valid & (ptrue > 0)
            a[good] = np.minimum(1.0, qtrue[good] / ptrue[good])
            survival[:, j] = a
        result = evaluate(survival)
        records.append(
            {
                "split": t.split,
                "task": t.task,
                "n": n - 1,
                "steps": result.cost,
                "delivery": (n - 1) / result.cost,
                "mean_coverage": float(np.mean(coverage)),
                "survival": [float(survival[:, i].mean()) for i in range(5)],
            }
        )
    return {
        "tasks": records,
        "delivery": float(np.mean([r["delivery"] for r in records])),
        "coverage": float(np.mean([r["mean_coverage"] for r in records])),
        "task_min": float(min(r["delivery"] for r in records)),
        "task_max": float(max(r["delivery"] for r in records)),
    }
