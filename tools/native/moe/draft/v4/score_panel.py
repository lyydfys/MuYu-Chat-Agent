"""Estimate the feature effect on the frozen panel without selecting a seed on it."""
from __future__ import annotations

import argparse
from pathlib import Path
from statistics import mean

import numpy as np
import torch

from compare_features import METRICS, aggregate, validate_pair
from dataset import base, hashes
from diagnostics import row_stats, top_mass
from feature_panel import PANEL, SEEDS, MODES, check_traces, digest, load, paired, verify_panel
from prefix_objective import predict, prepare


@torch.no_grad()
def score_model(directory, mode, tasks, device):
    model, state, ids = base.mm.load_best(directory / "best.pt")
    if (state.get("feature_source") != mode or state["seed"] != load(directory / "training.json")["seed"]
            or load(directory / "data-manifest.json")["code"] != hashes()):
        raise ValueError("unexpected model or feature source")
    mapping = np.full(248320, -1, dtype=np.int32)
    mapping[ids] = np.arange(len(ids))
    model.to(device).eval()
    records = []
    for task in tasks:
        item = prepare(task, mapping, len(ids), device)
        q = predict(model, item)[2]
        stats = row_stats(item, q)
        capped = row_stats(item, top_mass(q, 64))
        stats.update(delivery_top64=capped["delivery"], first_top64=capped["first_survival"])
        records.append(stats)
    return dict(checkpoint=digest(directory / "best.pt"), rows=records)


def effects(results, indices):
    if [row["seed"] for row in results] != SEEDS:
        raise ValueError("expected the three registered seeds")
    if not indices or len(set(indices)) != len(indices):
        raise ValueError("missing or repeated task")
    data, summaries = [], []
    for row in results:
        units = []
        for index in indices:
            a, b = (row[model]["rows"][index] for model in MODES)
            if a["task"] != b["task"] or a["tokens"] != b["tokens"] or a["task"] != f"panel-{index}":
                raise ValueError("misaligned panel")
            units.append(dict(task=a["task"], **{key: b[key] - a[key] for key in METRICS}))
        data.append(dict(seed=row["seed"], tasks=units))
        summaries.append({m: mean(row[m]["rows"][i]["delivery_top64"] for i in indices) for m in MODES})
    report = aggregate(data)
    primary = report["delivery_top64"]
    by_seed = [row["attn_mix"] - row["stream_mean"] for row in summaries]
    if primary["lower_gt_zero"] and min(by_seed) > 0:
        verdict = "attn_mix"
    elif primary["upper_lt_zero"] and max(by_seed) < 0:
        verdict = "stream_mean"
    else:
        verdict = "unresolved"
    return dict(verdict=verdict, means={m: mean(r[m] for r in summaries) for m in MODES},
                by_seed=by_seed, changes=report)


def compare_panel(args):
    torch.set_num_threads(2)
    root = args.folder
    panel = verify_panel(root, args.host, args.mixed)
    proof = check_traces(root, panel)
    if proof != load(root / "traces.json"):
        raise ValueError("panel inputs changed")
    raw = {m: base.read(root / (m + ".bin"), "panel") for m in MODES}
    seeds = []
    for seed in SEEDS:
        runs = [args.runs / f"{m}-{seed}" for m in MODES]
        initial, *_ = validate_pair(*runs, args.manifests, seed)
        row = dict(seed=seed, initial=initial)
        for directory, mode in zip(runs, MODES, strict=True):
            row[mode] = score_model(directory, mode, raw[mode], args.device)
        seeds.append(row)
    groups = {"all": list(range(len(PANEL)))}
    for key in ("en", "zh", "code", "svg"):
        groups[key] = [i for i, (family, _) in enumerate(PANEL) if key in family.split("_")]
    summary = {key: effects(seeds, subset) for key, subset in groups.items()}
    evidence = dict(format="MCA-V4-FEATURE-PANEL-01", evaluator=digest(Path(__file__)),
                    cohort=digest(args.manifests / "paired.json"), proof=proof,
                    panel=panel, results=seeds, stats=summary,
                    scope="Fixed target continuation replay. Only all/changes/delivery_top64 is primary. "
                          "Slices are descriptive. No phone throughput estimate or full-task claim.")
    paired.write_new_json(args.out, evidence)
    for key, row in summary.items():
        print(key, row["verdict"], row["means"], row["changes"]["delivery_top64"]["ci95"])


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("folder", "runs", "manifests", "host", "mixed", "out"):
        p.add_argument("--" + name, type=Path, required=True)
    p.add_argument("--device", choices=["cuda", "cpu"], default="cuda")
    compare_panel(p.parse_args())
