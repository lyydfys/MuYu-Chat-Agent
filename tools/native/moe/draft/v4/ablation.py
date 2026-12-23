"""Compare the two matched, equally seeded MCAPFX02 ablations on dev only."""
import argparse
import json
import sys
from pathlib import Path

from capture_teacher import digest
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "v3"))
import benchmark_v3_paired as paired


def read_run(directory):
    record = paired.load_json(directory / "training.json")
    if record["format"] != "MCA-V4-COMPLETE-01":
        raise ValueError("incomplete training")
    for name, expected in record["artifacts"].items():
        if digest(directory / name) != expected:
            raise ValueError("artifact changed " + str(directory / name))
    initial = paired.load_json(directory / "init.json")["initial_parameters"]["digest_sha256"]
    report = paired.load_json(directory / "dev.json")
    return record, initial, report


def analyze(left, right):
    a, first, control = read_run(left)
    b, second, rank = read_run(right)
    if (a["manifest_sha256"] != b["manifest_sha256"] or a["seed"] != b["seed"] or first != second):
        raise ValueError("unmatched ablation")
    if a["recipe"].pop("recipe") != "control" or b["recipe"].pop("recipe") != "rank":
        raise ValueError("unexpected recipes")
    if a["recipe"]["loss"].pop("rank_weight") != 0 or b["recipe"]["loss"].pop("rank_weight") <= 0:
        raise ValueError("expected one active ranking loss")
    if a["recipe"] != b["recipe"]:
        raise ValueError("other treatment differences")
    if [x["task"] for x in control["tasks"]] != [x["task"] for x in rank["tasks"]]:
        raise ValueError("task identity mismatch")
    delta = {}
    for key in ("delivery", "first_survival", "first_overlap", "recall_16", "recall_1", "delivery_top64"):
        delta[key] = paired.bootstrap_ci([y[key] - x[key] for x, y in
                                          zip(control["tasks"], rank["tasks"], strict=True)])
    return dict(seed=a["seed"], init=first, manifest=a["manifest_sha256"],
                control=control["summary"], rank=rank["summary"], delta_rank_minus_control=delta,
                scope="Selected on this development set. Bootstrap is descriptive, not a generalization guarantee.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("--seed", type=int, default=4101)
    options = parser.parse_args()
    summary = analyze(options.root / f"control-{options.seed}", options.root / f"rank-{options.seed}")
    paired.write_new_json(options.root / f"ablation-{options.seed}.json", summary)
    print(json.dumps({k: (v["point_mean_diff"], v["ci95"])
                      for k, v in summary["delta_rank_minus_control"].items()}, indent=2))
