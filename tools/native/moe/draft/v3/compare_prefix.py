"""Paired fixed-text comparisons on shared development data only."""

import argparse
import json
from pathlib import Path

import fit_prefix_wave4 as corpus
import numpy as np
import torch
from draft_renewal import evaluate
from export_prefix import load_prefix
from prefix_objective import predict, prepare
from provenance import sha


def metrics(item, dist, powers):
    q = dist.pow(dist.new_tensor(powers)[:, None, None])
    q /= q.sum(-1, keepdim=True)
    q_hit = q.gather(-1, item.wanted.unsqueeze(-1)).squeeze(-1)
    survival = torch.where(item.valid, (q_hit / item.observed).clamp_max(1), 0)
    a = survival.T.cpu().numpy()
    result = evaluate(a)
    return {
        "task": item.name,
        "delivery": len(a) / result.cost,
        "first_at_visited_origins": float(result.visits @ a[:, 0] / result.cost),
        "steps": result.cost,
        "tokens": len(a),
    }


@torch.inference_mode()
def measure(path, waves, inputs):
    model, ids, card = load_prefix(path)
    if any(inputs[k] != h for k, h in card["teacher_inputs"].items()):
        raise ValueError("inconsistent source traces")
    model.cuda()
    local = np.full(248320, -1, dtype="i4")
    local[ids] = np.arange(len(ids))
    result = {"checkpoint": sha(path), "training_card": sha(path.with_suffix(".json"))}
    powers = {"raw": [1.0] * 5, "fixed_802": [2.0, 3.0, 3.5, 3.5, 5.0]}
    tables = {k: [] for k in powers}
    for wave in waves:
        for task in wave:
            item = prepare(task, local, len(ids))
            q = predict(model, item)[2]
            for name, values in powers.items():
                tables[name].append(metrics(item, q, values))
    for key, rows in tables.items():
        delivery = [row["delivery"] for row in rows]
        result[key] = {
            "powers": powers[key],
            "mean": float(np.mean(delivery)),
            "wave_means": np.mean(np.reshape(delivery, (4, 8)), axis=1).tolist(),
            "pooled": sum(r["tokens"] for r in rows) / sum(r["steps"] for r in rows),
            "first": float(np.mean([row["first_at_visited_origins"] for row in rows])),
            "tasks": rows,
        }
        print(
            path.stem,
            key,
            {k: val for k, val in result[key].items() if k != "tasks"},
            flush=True,
        )
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("output", type=Path)
    parser.add_argument("checkpoints", type=Path, nargs="+")
    args = parser.parse_args()
    traces = corpus.traces()
    dev = corpus.load_tasks("dev")
    if [len(w) for w in dev] != [8] * 4:
        raise ValueError("expected four complete development waves")
    runs = {str(p): measure(p, dev, traces) for p in args.checkpoints}
    with args.output.open("x", encoding="utf-8") as stream:
        json.dump(
            {
                "kind": "development_only",
                "script": sha(__file__),
                "traces": traces,
                "runs": runs,
            },
            stream,
            indent=2,
            allow_nan=False,
        )
