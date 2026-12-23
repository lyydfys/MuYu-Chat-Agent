"""Paired P2 and independent V3 evaluation on the untouched Wave 1 blind split."""

from __future__ import annotations

import json
import os
import subprocess
import sys
import time
from pathlib import Path

import benchmark_wave3 as common

sys.path.insert(0, str(Path(__file__).resolve().parent / "training"))
from data import read
from trace_validation import validate

ROOT = Path(".verify/qwen4-mobile/exp13")
ROOT12 = Path(".verify/qwen4-mobile/exp12")
WORK = Path(os.environ.get("MCA_V3_BENCH_WORK", "C:/mca-independent-v3-bench"))
WORK12 = Path(
    os.environ.get(
        "MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data"
    )
)
TARGET = common.TARGET


def run(name: str, draft: Path, kind: str, exe: Path, prompts: Path, tasks, shards):
    proof = ROOT / f"blind-native-{name}-wave4-r4.json"
    output = WORK / f"blind-native-{name}-wave4-r4.jsonl"
    error = WORK / f"blind-native-{name}-wave4-r4.err"
    if any(x.exists() for x in (proof, output, error)):
        raise FileExistsError("blind outputs exist; inspect and preserve them")
    started = time.perf_counter()
    with error.open("xb") as stderr:
        result = subprocess.run(
            [
                str(exe),
                kind,
                str(TARGET),
                str(draft),
                str(prompts),
                str(output),
                "5",
                "192",
                "42",
                "0",
                "8",
                "-1",
            ],
            stderr=stderr,
            check=False,
        )
    common.require(result.returncode == 0, f"{name} exited {result.returncode}")
    rows = [
        json.loads(line) for line in output.read_text(encoding="utf-8").splitlines()
    ]
    common.require(
        [r["task"] for r in rows] == list(range(8)), "incomplete blind output"
    )
    common.require(all(len(r["tokens"]) == 192 for r in rows), "incomplete generation")
    matching = [
        r["tokens"] == task.chosen.tolist() for r, task in zip(rows, tasks, strict=True)
    ]
    card = {
        "format": "MCAV3BLINDBENCH01",
        "model": name,
        "split": "Wave 1 blind, 8 prompts never used for V3 training or selection",
        "script_sha256": common.sha(Path(__file__)),
        "inputs": {
            "runner_sha256": common.sha(exe),
            "target_assets": shards,
            "drafter_sha256": common.sha(draft),
            "prompt_binary_sha256": common.sha(prompts),
            "seed": 42,
            "output_limit": 192,
            "draft_width": 5,
            "sampling": [0.6, 20, 0.9, 0.0, 1.05, 64],
            "context": 16384,
            "threads": 6,
        },
        "target_trace_match_by_task": matching,
        "result_sha256": common.sha(output),
        "error_log_sha256": common.sha(error),
        "seconds": time.perf_counter() - started,
        "summary": common.describe(rows),
        "tasks": rows,
    }
    with proof.open("x", encoding="utf-8") as stream:
        json.dump(card, stream, indent=2, allow_nan=False)
    print(
        name,
        card["summary"]["delivery"],
        card["summary"]["full_tokens_per_second"],
        matching,
        flush=True,
    )
    return card


def main():
    capture = common.load(ROOT12 / "blind-capture-r2.json")
    manifest = common.load(ROOT12 / "prompts.json")
    prompt_tasks = [t for t in manifest["tasks"] if t["split"] == "blind"]
    prompts = ROOT12 / "teacher" / "blind.bin"
    trace = WORK12 / "blind.bin"
    log = WORK12 / "blind.out"
    common.require(len(prompt_tasks) == 8, "wrong blind prompt count")
    common.require(
        capture["last_split"] == "blind" and capture["lengths"] == [192] * 8,
        "invalid blind receipt",
    )
    common.require(
        capture["prompt_manifest"] == common.sha(ROOT12 / "prompts.json"),
        "prompt manifest mismatch",
    )
    common.require(
        capture["prompt_binary"]["blind"] == common.sha(prompts),
        "blind prompt binary mismatch",
    )
    common.require(
        capture["sha256"] == common.sha(trace), "blind target trace mismatch"
    )
    common.require(
        capture["source"]
        == common.sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp")),
        "teacher source mismatch",
    )
    common.require(
        capture["target_assets"]
        == common.load(Path(".verify/qwen4-mobile/exp10/assets.json"))["assets"][:2],
        "target model changed",
    )
    tasks = read(trace, "wave1_blind")
    common.require(
        validate(trace, 8, 192, log) == capture["lengths"], "blind trace invalid"
    )
    common.require(len(tasks) == 8, "blind trace task count")
    build = ROOT / "contest-prefix-r4-build.json"
    exe = common.runner(build)
    shards = common.target_asset_receipt()
    common.require(shards == capture["target_assets"], "target weights changed")
    p2 = Path(os.environ["TEMP"]) / "mca-q4-v3-lab" / "P2-MCA.gguf"
    p2_sha = common.sha(p2)
    common.require(p2_sha == common.P2_SHA256, "P2 baseline changed")
    candidate = Path("C:/mca-independent-v3-wave4/seed806-transition.mca").resolve()
    export = common.load(candidate.with_suffix(".export.json"))
    lineage = common.candidate_lineage(candidate, export)
    common.require(lineage["kind"] == "prefix", "wrong V3 export")
    WORK.mkdir(parents=True, exist_ok=True)
    cards = [
        run("P2", p2, "dflash2", exe, prompts, tasks, shards),
        run("V3-806-transition", candidate, "prefix", exe, prompts, tasks, shards),
    ]
    common.require(
        cards[0]["inputs"]["runner_sha256"] == cards[1]["inputs"]["runner_sha256"],
        "runner mismatch",
    )
    common.require(
        cards[0]["inputs"]["target_assets"] == cards[1]["inputs"]["target_assets"],
        "model mismatch",
    )
    common.require(
        cards[0]["inputs"]["prompt_binary_sha256"]
        == cards[1]["inputs"]["prompt_binary_sha256"],
        "prompt mismatch",
    )
    summary = {
        "format": "MCAV3BLINDPAIR01",
        "scope": "8 prompts held out before the four-wave V3 training corpus",
        "P2_delivery": cards[0]["summary"]["delivery"],
        "V3_delivery": cards[1]["summary"]["delivery"],
        "delivery_ratio": cards[1]["summary"]["delivery"]
        / cards[0]["summary"]["delivery"],
        "P2_full_tokens_per_second": cards[0]["summary"]["full_tokens_per_second"],
        "V3_full_tokens_per_second": cards[1]["summary"]["full_tokens_per_second"],
        "P2_trace_match": cards[0]["target_trace_match_by_task"],
        "V3_trace_match": cards[1]["target_trace_match_by_task"],
        "reports": [
            common.sha(ROOT / f"blind-native-{n}-wave4-r4.json")
            for n in ("P2", "V3-806-transition")
        ],
    }
    dest = ROOT / "blind-paired-P2-V3-806-r4.json"
    with dest.open("x", encoding="utf-8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == "__main__":
    main()
