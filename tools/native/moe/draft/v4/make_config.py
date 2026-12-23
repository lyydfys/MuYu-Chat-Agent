"""Pinned recipes for causal V4 training with the existing mobile binary layout."""
from __future__ import annotations

import argparse
import copy
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify/qwen4-mobile/exp17-v4-independent-20261219"
POSITION_WEIGHTS = (5.0, 2.0, 0.7, 0.35, 0.2)
CONFIG = {
    "format": "MCA-V4-TRAIN-01",
    "architecture": "MCA-TransitionGRU-V3",
    "name": "MCA independent V4",
    "initialization": {"mode": "random", "parent_checkpoint": None},
    "model": {"vocab": 16384, "width": 512, "embedding": 128, "key_dim": 64, "dropout": 0.18},
    "features": {"taps": [20, 24, 28, 32, 36], "hidden": 2048, "layers": 5, "input_dim": 10240,
                 "semantics": "HC stream mean before attention mixing, before sampling the anchor"},
    "copy": {"block": 5, "lookback": 384, "match": 8, "temperature": 0.6},
    "train": {"epochs": 40, "lr": 0.00055, "weight_decay": 0.01, "gradient_clip": 1.0,
              "fused": True, "schedule": "cosine", "eta_min_ratio": 0.1,
              "center": True, "tf32": False, "num_threads": 2, "batch": "one complete task",
              "precision": "FP32 with TF32 disabled"},
    "early_stopping": {"metric": "mean_task_delivery", "patience": 6, "min_epoch": 14},
    "selection": {"metric": "mean_task_delivery", "support": "merged full q",
                  "report_secondary": "top64 after copy aggregation"},
    "data": {"manifest": "splits.json", "exclude_blind": True, "exclude_holdout": True,
             "vocab_source": "sum of top-20 probabilities on included training tasks only"},
    "loss": {"position_weights": list(POSITION_WEIGHTS), "generation": 0.1,
             "latent": 0.2, "overlap": 0.8, "anchor_weight": 0.35,
             "renewal": 5.0, "renewal_warmup_epochs": 6, "renewal_ramp_epochs": 4,
             "rank_weight": 0.6, "rank_top_k": 16, "rank_warmup_epochs": 3, "rank_ramp_epochs": 4,
             "rank_method": "coverage-masked conditional CE on merged proposal scores"},
    "seeds": [4101, 4102, 4103],
}


SOURCES = ("stream_mean", "attn_mix")


def recipe(name, source="stream_mean"):
    cfg = copy.deepcopy(CONFIG)
    if source not in SOURCES:
        raise ValueError("unknown Qwen4 feature source")
    if source == "attn_mix":
        cfg["features"].update(source=source, semantics=(
            "Qwen4 HC mixed attention input after PLE where applicable, before sampling the anchor"))
    if name == "control":
        cfg["loss"]["rank_weight"] = 0.0
    elif name != "rank":
        raise ValueError("unknown V4 recipe")
    cfg["recipe"] = name
    return cfg


def validate(raw):
    # Lock every field to its versioned recipe. No simulated V3 validation.
    if not isinstance(raw, dict) or not isinstance(raw.get("features"), dict):
        raise ValueError("missing V4 features")
    if raw != recipe(raw.get("recipe"), raw["features"].get("source", "stream_mean")):
        raise ValueError("V4 configuration differs from the selected registered recipe")
    return copy.deepcopy(raw)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--recipe", default="rank", choices=("rank", "control"))
    parser.add_argument("--source", default="stream_mean", choices=SOURCES)
    parser.add_argument("--out", type=Path, required=True)
    options = parser.parse_args()
    options.out.parent.mkdir(parents=True, exist_ok=True)
    with options.out.open("x", encoding="utf-8") as f:
        json.dump(validate(recipe(options.recipe, options.source)), f, ensure_ascii=False, indent=2)
        f.write("\n")
