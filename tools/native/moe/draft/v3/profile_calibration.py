"""Search fixed per-position temperature powers on the untouched dev traces."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
import torch

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import fit_prefix
import fit_prefix_wave4
from draft_renewal import evaluate
from export_prefix import load_prefix
from prefix_objective import predict, prepare
from provenance import sha

GRID = (0.6, 0.8, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 3.5, 4.0, 5.0)


def observed_grid(item, raw, grid=GRID):
    # Retain only the probability of each observed token per power. Never cache
    # dense vocabulary distributions for an entire corpus on the host.
    tables = []
    for power in grid:
        q = raw.float().pow(power)
        selected = q.gather(-1, item.wanted[..., None]).squeeze(-1) / q.sum(-1)
        tables.append(
            torch.where(item.valid, (selected / item.observed).clamp_max(1), 0)
        )
    result = torch.stack(tables).cpu().numpy()
    if not np.isfinite(result).all():
        raise ValueError("nonfinite survival")
    return result


@torch.inference_mode()
def collect(model, mapping, size, waves):
    rows = []
    for tasks in waves:
        for task in tasks:
            item = prepare(task, mapping, size)
            q = predict(model, item)[2]
            rows.append(observed_grid(item, q))
    return rows


def score(rows, powers):
    indices = [GRID.index(value) for value in powers]
    deliveries = []
    first = []
    for table in rows:
        survival = table[indices, np.arange(len(indices))]
        result = evaluate(survival.T)
        deliveries.append(len(result.visits) / result.cost)
        first.append(float(survival[0].mean()))
    return float(np.mean(deliveries)), float(np.mean(first))


def search(rows):
    current = [1.0] * 5
    history = []
    for _ in range(4):
        changed = False
        for position in range(5):
            candidates = []
            for value in GRID:
                proposal = current.copy()
                proposal[position] = value
                candidates.append(
                    (score(rows, proposal), value == current[position], value)
                )
            best, _, value = max(candidates)
            changed |= value != current[position]
            current[position] = value
            history.append(
                {
                    "position": position,
                    "power": value,
                    "delivery": best[0],
                    "first": best[1],
                }
            )
        if not changed:
            break
    return current, history


def main(path: Path):
    model, ids, card = load_prefix(path)
    model.cuda()
    corpus = fit_prefix_wave4 if "wave4_train" in card["teacher_inputs"] else fit_prefix
    if corpus.traces() != card["teacher_inputs"]:
        raise ValueError("trace inputs changed")
    mapping = np.full(248320, -1, dtype="i4")
    mapping[ids] = np.arange(len(ids))
    rows = collect(model, mapping, len(ids), corpus.load_tasks("dev"))
    current, history = search(rows)
    result = {
        "format": "MCAPFXCAL01",
        "checkpoint": sha(path),
        "script": sha(Path(__file__)),
        "scope": f"{len(rows)} fixed development traces only",
        "grid": GRID,
        "baseline": score(rows, [1.0] * 5),
        "powers": current,
        "score": score(rows, current),
        "history": history,
    }
    destination = path.with_suffix(".calibration.json")
    with destination.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2, allow_nan=False)
    print(json.dumps(result, indent=2), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("checkpoint", type=Path)
    main(parser.parse_args().checkpoint)
