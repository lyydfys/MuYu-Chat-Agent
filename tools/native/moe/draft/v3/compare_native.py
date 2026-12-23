"""Audit comparable host executions, preserving both prompt and round weighting."""

from __future__ import annotations

import argparse
import json
import math
import statistics
from pathlib import Path

from benchmark_wave3 import ROOT, describe, load, require, sha


def aggregate(tasks):
    rounds = sum(t["rounds"] for t in tasks)
    generated = sum(t["generated"] for t in tasks)
    accepted = sum(t["accepted"] for t in tasks)
    with_accept = sum(t["rounds"] - t["hist"][0] for t in tasks)
    delivered = generated - len(tasks)
    return {
        "task_count": len(tasks),
        "generated": generated,
        "rounds": rounds,
        "accepted": accepted,
        "rounds_with_acceptance": with_accept,
        "first_accepted_per_round": with_accept / rounds,
        "accepted_given_nonempty": accepted / with_accept if with_accept else None,
        "mean_delivery": statistics.mean(
            (t["generated"] - 1) / t["rounds"] for t in tasks
        ),
        "pooled_delivery": delivered / rounds,
        "mean_full_tps": statistics.mean(t["generated"] / t["total"] for t in tasks),
        "pooled_full_tps": generated / sum(t["total"] for t in tasks),
        "pooled_decode_tps": delivered / sum(t["decode"] for t in tasks),
        "proposal_and_commit_ms": 1000
        * sum(t["propose"] + t["injection"] for t in tasks)
        / rounds,
        "verifier_ms": 1000 * sum(t["target"] for t in tasks) / rounds,
    }


def read_run(path, roots, expected):
    card = load(path)
    require(card["format"] == "MCAV3NATIVEBENCH01", "unknown benchmark format")
    params = card["inputs"]
    comparable = {
        k: v for k, v in params.items() if k not in {"runner_sha256", "drafter_sha256"}
    }
    require(comparable == expected, f"benchmark parameters differ for {path.name}")
    matches = [
        root / path.with_suffix(".jsonl").name
        for root in roots
        if (root / path.with_suffix(".jsonl").name).is_file()
    ]
    require(len(matches) == 1, f"missing or ambiguous result for {path.name}")
    raw = matches[0]
    require(sha(raw) == card["result_sha256"], "native result drift")
    require(
        sha(raw.with_suffix(".err")) == card["error_log_sha256"], "native log drift"
    )
    rows = [json.loads(line) for line in raw.read_text(encoding="utf-8").splitlines()]
    require([r["task"] for r in rows] == list(range(8)), "incorrect task order")
    require(
        all(
            (r["seed"], r["width"], r["limit"])
            == (params["seed"], params["draft_width"], params["output_limit"])
            for r in rows
        ),
        "execution parameters do not match receipt",
    )
    require(
        all(
            len(r["hist"]) == r["width"] + 1
            and all(isinstance(c, int) and c >= 0 for c in r["hist"])
            and all(
                math.isfinite(r[k]) and r[k] >= 0
                for k in ("propose", "injection", "target", "total", "decode")
            )
            and r["propose"] + r["injection"] + r["target"] <= r["decode"] + 0.001
            for r in rows
        ),
        "invalid histogram or timing",
    )
    summary = describe(rows)
    for k in (
        "delivery",
        "pooled_delivery",
        "full_tokens_per_second",
        "decode_tokens_per_second",
    ):
        require(
            math.isclose(summary[k], card["summary"][k], rel_tol=1.0e-9),
            "invalid summary",
        )
    return {
        "card": sha(path),
        "result": sha(raw),
        "runner": params["runner_sha256"],
        "draft": params["drafter_sha256"],
        "all": aggregate(rows),
        "web": aggregate([rows[0], rows[7]]),
        "code": aggregate(rows[1:7]),
        "per_prompt": [aggregate([r]) for r in rows],
    }


def compare(paths, roots):
    capture = load(ROOT / "dev-wave3-capture.json")
    prompt_hash = sha(ROOT / "teacher-wave3" / "dev.bin")
    require(prompt_hash == capture["prompt_binary_sha256"], "prompt binary changed")
    expected = {
        "target_assets": capture["target_assets"],
        "prompt_binary_sha256": prompt_hash,
        "seed": 42,
        "output_limit": 192,
        "draft_width": 5,
        "sampling": [0.6, 20, 0.9, 0.0, 1.05, 64],
        "context": 16384,
        "threads": 6,
    }
    runs = {p.stem: read_run(p, roots, expected) for p in paths}
    require(len(runs) == len(paths) and len(runs) > 1, "need distinct candidates")
    return {
        "scope": "Windows CPU, 8 development questions, one seed, no thermal control. Excludes model load.",
        "comparable_inputs": expected,
        "analyzer": sha(Path(__file__)),
        "same_binary": len({r["runner"] for r in runs.values()}) == 1,
        "runs": runs,
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--receipt", nargs="+", type=Path, required=True)
    parser.add_argument("--logs", nargs="+", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    results = compare(args.receipt, args.logs)
    for name, row in results["runs"].items():
        print(
            name,
            {k: round(v, 3) for k, v in row["all"].items() if isinstance(v, float)},
        )
    with args.out.open("x", encoding="utf-8") as stream:
        json.dump(results, stream, indent=2, allow_nan=False)
