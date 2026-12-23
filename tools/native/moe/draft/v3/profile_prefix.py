"""Find where fixed-text replay loses mass, using development traces only."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
import torch

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from draft_renewal import evaluate
from export_prefix import load_prefix
from fit_prefix import load_tasks, traces
from prefix_objective import predict, prepare
from provenance import sha

POWERS = (0.75, 1.0, 1.25, 1.5, 2.0, 3.0, 6.0)


def metrics(q, item):
    prob = q.gather(-1, item.wanted[..., None]).squeeze(-1)
    accepted = torch.where(item.valid, (prob / item.observed).clamp_max(1), 0)
    result = evaluate(accepted.T.cpu().numpy())
    visits = torch.as_tensor(result.visits, device=q.device)
    supported = q[0].gather(-1, item.support[0].clamp_min(0))
    supported = supported * (item.support[0] >= 0)
    first = torch.minimum(supported, item.mass[0]).sum(-1)
    hits = float((visits * accepted[0]).sum())
    return {
        "delivery": len(visits) / result.cost,
        "overlap": float(first.mean()),
        "top1": float((q[0].argmax(-1) == item.wanted[0]).float().mean()),
        "first": hits / result.cost,
        "first_confidence": float(q[0].max(-1).values.mean()),
        "conditional_length": (len(visits) - result.cost) / max(1.0e-6, hits),
    }


@torch.inference_mode()
def report(path):
    model, ids, card = load_prefix(path)
    if traces() != card["teacher_inputs"]:
        raise ValueError("training input mismatch")
    model.cuda()
    mapping = np.full(248320, -1, dtype="i4")
    mapping[ids] = np.arange(len(ids))
    records = []
    for wave, tasks in enumerate(load_tasks("dev"), 1):
        for task in tasks:
            item = prepare(task, mapping, len(ids))
            gen, _, p, *_ = predict(model, item)
            data = {}
            for power in POWERS:
                q = p if power == 1 else p.pow(power)
                if power != 1:
                    q /= q.sum(-1, keepdim=True)
                data[str(power)] = metrics(q, item)
            data["without_copy"] = metrics(
                torch.nn.functional.pad(gen, (0, len(item.tokens))), item
            )
            records.append({"wave": wave, "task": item.name, "variants": data})
    means = {}
    for name in records[0]["variants"]:
        means[name] = {
            metric: float(np.mean([row["variants"][name][metric] for row in records]))
            for metric in records[0]["variants"][name]
        }
        print(name, {k: round(v, 4) for k, v in means[name].items()}, flush=True)
    baseline = means["1.0"]["delivery"]
    if len(records) != 24 or abs(baseline - card["reloaded_mean"]) > 1.0e-4:
        raise ValueError("replay failed to reproduce the training report")
    return {
        "format": "MCAPFXPROFILE01",
        "checkpoint": sha(path),
        "script": sha(__file__),
        "scope": "fixed target strings, 24 development tasks, no untouched test",
        "means": means,
        "records": records,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("checkpoint", type=Path)
    options = parser.parse_args()
    destination = options.checkpoint.with_suffix(".profile.json")
    if destination.exists():
        raise FileExistsError(destination)
    output = report(options.checkpoint)
    with destination.open("x", encoding="utf-8") as stream:
        json.dump(output, stream, indent=2, allow_nan=False)
