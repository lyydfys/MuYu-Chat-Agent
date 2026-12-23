"""Paired experimental contrasts on the same development tasks and random seeds."""
from __future__ import annotations

import argparse
from pathlib import Path
import statistics

from ablation import paired, read_run
from capture_teacher import digest
from make_config import validate
from pair_data import MODES, load

METRICS = ("delivery", "first_survival", "first_overlap", "recall_1", "recall_16", "delivery_top64")


def validate_pair(left, right, reconstructed, seed):
    records = []
    for directory, mode in zip((left, right), MODES, strict=True):
        run, init, dev = read_run(directory)
        recipe = validate(run["recipe"])
        card = load(directory / "best.json")
        manifest = load(directory / "data-manifest.json")
        cfg = load(directory / "config.json")
        initial = load(directory / "init.json")
        expected = load(reconstructed / (mode + ".json"))
        if (run["seed"] != seed or initial["seed"] != seed or card["seed"] != seed
                or card["selected_epoch"] != run["selected_epoch"]
                or card["dev_delivery"] != run["dev_delivery"]
                or card["dev_delivery"] != dev["summary"]["delivery"]
                or recipe != load(directory / "recipe.json")
                or initial["mode"] != "random" or initial["parent_checkpoint"] is not None
                or card["parent_checkpoint"] is not None
                or card["competitor_weights_used"] is not False or card["competitor_trajectories_used"] is not False
                or card["holdout_used"] is not False or card["blind_used"] is not False
                or "lexical" in card or "lexical" in recipe
                or cfg["context"]["feature_source"] != mode or card["feature_source"] != mode
                or manifest["feature_source"] != mode or recipe["features"].get("source", "stream_mean") != mode
                or run["artifacts"]["data-manifest.json"] != run["manifest_sha256"]
                or run["artifacts"]["best.pt"] != card["weights_sha256"]):
            raise ValueError("mismatched recipe or provenance")
        for key in ("target", "splits", "audit", "code", "completed", "included_runs", "feature_source"):
            if manifest[key] != expected[key]:
                raise ValueError(f"control was not drawn from the same matched cohort: {key}")
        proof = load(reconstructed / "paired.json")
        if expected["pair"] != proof or manifest.get("pair", proof) != proof:
            raise ValueError("invalid label match")
        if "pair" not in manifest and (mode != "stream_mean" or not manifest["fresh_only"]):
            raise ValueError("unsuitable control")
        recipe.pop("features")
        tasks = [(t["task"], t["tokens"]) for t in dev["tasks"]]
        if len(set(tasks)) != len(tasks) or len(tasks) != manifest["splits"]["dev"]["tasks"]:
            raise ValueError("missing or repeated test cases")
        records.append((init, recipe, cfg["vocab"]["ids_sha256"], tasks, dev))
    if records[0][:-1] != records[1][:-1]:
        raise ValueError("configuration, weights, vocab or task mismatch")
    return records[0][0], records[0][-1], records[1][-1]


def aggregate(rows):
    """Average over seeds within each task before any task-level bootstrap."""
    if not rows:
        raise ValueError("no seed results")
    if len({r["seed"] for r in rows}) != len(rows):
        raise ValueError("duplicate seed")
    names = [t["task"] for t in rows[0]["tasks"]]
    if not names or len(set(names)) != len(names) or any(
            [t["task"] for t in r["tasks"]] != names for r in rows):
        raise ValueError("task mismatch")
    result = {}
    for key in METRICS:
        effects = [statistics.mean(r["tasks"][i][key] for r in rows) for i in range(len(names))]
        result[key] = paired.bootstrap_ci(effects)
        result[key]["tasks_improved"] = sum(d > 0 for d in effects)
    return result


def compare(root, manifests, seeds):
    results = []
    for seed in seeds:
        initial, a, b = validate_pair(root / f"stream_mean-{seed}", root / f"attn_mix-{seed}", manifests, seed)
        changes = []
        for x, y in zip(a["tasks"], b["tasks"], strict=True):
            changes.append(dict(task=x["task"], **{k: y[k] - x[k] for k in METRICS}))
        results.append(dict(seed=seed, init=initial, tasks=changes,
                            stream_mean=a["summary"], attn_mix=b["summary"]))
    stats = aggregate(results)
    decision = "mixed_advantage" if stats["delivery"]["lower_gt_zero"] else (
        "mean_advantage" if stats["delivery"]["upper_lt_zero"] else "unresolved")
    return dict(format="MCA-V4-PAIRED-DEV-01", runs=results, delta_mixed_minus_mean=stats,
                paired_manifest_sha256=digest(manifests / "paired.json"), decision=decision,
                note="Development selection only. Each paired unit is one task averaged across seeds. "
                     "Checkpoints were selected on these tasks. Intervals are descriptive.")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--runs", type=Path, required=True)
    p.add_argument("--manifests", type=Path, required=True)
    p.add_argument("--seeds", type=int, nargs="+", default=[4101, 4102, 4103])
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args()
    result = compare(args.runs, args.manifests, args.seeds)
    paired.write_new_json(args.out, result)
    for row in result["runs"]:
        print(row["seed"], row["stream_mean"]["delivery"], row["attn_mix"]["delivery"])
    print(result["decision"], result["delta_mixed_minus_mean"]["delivery"])
