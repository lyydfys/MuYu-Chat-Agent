"""Run equal native Windows CPU Qwen4 comparisons on the wave-three dev prompts."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import time
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
ROOT12 = Path(".verify/qwen4-mobile/exp12")
EXP10 = Path(".verify/qwen4-mobile/exp10")
TARGET_ROOT = Path("E:/model/qwen4-35b-a3b-hex")
TARGET = TARGET_ROOT / "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf"
P2 = Path(os.environ["TEMP"]) / "mca-q4-v3-lab" / "P2-MCA.gguf"
CODE = Path("D:/mc5-qwen4-hexq2k/ms/dflash2.gguf")
OUTPUTS = Path(os.environ.get("MCA_V3_BENCH_WORK", "D:/mca-independent-v3-bench"))
P2_SHA256 = "c0bdf44ced95cc7a6def516cae01365abe7e9c71238a4b08411da44c0606e59c"


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def describe(rows):
    task_rows = []
    for row in rows:
        generated = row["generated"]
        rounds = row["rounds"]
        require(
            len(row["tokens"]) == generated and generated > 1 and rounds > 0,
            "incomplete generation result",
        )
        require(
            generated == 1 + rounds + row["accepted"] - row["eog"]
            and rounds == sum(row["hist"])
            and sum(i * value for i, value in enumerate(row["hist"])) == row["accepted"]
            and row["accepted"] <= row["drafted"] <= row["width"] * rounds,
            "native speculative accounting mismatch",
        )
        require(
            generated == row["limit"] or row["eog"],
            "task stopped before its output cap",
        )
        require(row["decode"] > 0 and row["total"] >= row["decode"], "invalid timing")
        task_rows.append(
            {
                "task": row["task"],
                "generated": generated,
                "rounds": rounds,
                "delivery": (generated - 1) / rounds,
                "accepted": row["accepted"],
                "drafted": row["drafted"],
                "full_tokens_per_second": generated / row["total"],
                "decode_tokens_per_second": (generated - 1) / row["decode"],
                "draft_ms_per_round": row["propose"] * 1000 / rounds,
                "commit_ms_per_round": row["injection"] * 1000 / rounds,
                "target_ms_per_round": row["target"] * 1000 / rounds,
            }
        )
    columns = (
        "delivery",
        "full_tokens_per_second",
        "decode_tokens_per_second",
        "draft_ms_per_round",
        "commit_ms_per_round",
        "target_ms_per_round",
    )
    summary = {
        key: float(np.mean([item[key] for item in task_rows])) for key in columns
    }
    summary["pooled_delivery"] = sum(row["generated"] - 1 for row in task_rows) / sum(
        row["rounds"] for row in task_rows
    )
    summary["tasks"] = task_rows
    return summary


def runner(build):
    receipt = load(build)
    require(
        len(receipt) >= 2
        and Path(receipt[1]["Path"]).stem == build.name.removesuffix("-build.json"),
        "runner mismatch",
    )
    for record in receipt:
        require(
            sha(Path(record["Path"])) == record["Hash"].lower(),
            f"native contestant input changed: {record['Path']}",
        )
    return Path(receipt[1]["Path"])


def target_asset_receipt():
    assets = load(EXP10 / "assets.json")["assets"][:2]
    for item in assets:
        path = TARGET_ROOT / item["file"]
        require(
            path.stat().st_size == item["bytes"] and sha(path) == item["sha256"],
            "Qwen4 target shard changed",
        )
    return assets


def candidate_lineage(path: Path, export: dict) -> dict:
    checkpoint = path.with_suffix(".pt")
    card_path = checkpoint.with_suffix(".json")
    card = load(card_path)
    checkpoint_hash = sha(checkpoint)
    require(export.get("native") == sha(path), "candidate export checksum mismatch")
    require(export.get("source") == checkpoint_hash, "candidate checkpoint mismatch")
    require(card.get("weights_sha256") == checkpoint_hash, "candidate card mismatch")

    initialization = card.get("initialization")
    parent_hash = None
    if export.get("format") in ("MCAPFX01", "MCAPFX02"):
        check = export.get("validation", {})
        require(
            initialization == "random from seed; no parent model"
            and card.get("architecture")
            == {"MCAPFX01": "MCA-PrefixGRU-V3", "MCAPFX02": "MCA-TransitionGRU-V3"}[
                export["format"]
            ]
            and card.get("competitor_weights_used") is False
            and card.get("competitor_trajectories_used") is False
            and card.get("blind_used") is False
            and export.get("card") == sha(card_path)
            and check.get("top_equal") is True
            and check.get("distributions") == 100
            and check.get("max_abs", 1.0) <= 1.0e-4
            and check.get("rejected") == 4,
            "unverified prefix export",
        )
    elif initialization == "random from seed; no parent model":
        require(
            card.get("architecture_source")
            == "MCA-authored renewal-aware recurrent draft, independently implemented"
            and card.get("competitor_weights_used") is False
            and card.get("competitor_trajectories_used") is False,
            "candidate is not a verified independent V3 checkpoint",
        )
    elif initialization == "continuation of our own V3 checkpoint":
        parent = card.get("parent")
        require(
            isinstance(parent, dict), "own-checkpoint continuation has no parent record"
        )
        parent_path = Path(parent["path"]).resolve()
        parent_card = load(parent_path.with_suffix(".json"))
        parent_hash = sha(parent_path)
        parent_state = torch_checkpoint_header(parent_path)
        require(
            parent.get("sha256") == parent_hash
            and parent_card.get("weights_sha256") == parent_hash
            and parent_card.get("initialization")
            == "random; no competitor weights or trajectories"
            and parent_state.get("architecture") == "MCA-RenewalGRU-V3",
            "candidate parent is not a verified random-initialized MCA V3 model",
        )
    else:
        raise ValueError("unrecognized V3 training lineage")
    return {
        "kind": "prefix" if export.get("format") in ("MCAPFX01", "MCAPFX02") else "gru",
        "training_card_sha256": sha(card_path),
        "checkpoint_sha256": checkpoint_hash,
        "export_sha256": sha(path.with_suffix(".export.json")),
        "initialization": initialization,
        "seed": card.get("seed"),
        "selected_epoch": card.get("selected_epoch"),
        "parent_checkpoint_sha256": parent_hash,
    }


def torch_checkpoint_header(path: Path) -> dict:
    # A weights-only read keeps this verifier safe from pickle-based objects.
    import torch

    state = torch.load(path, map_location="cpu", weights_only=True)
    return {
        "architecture": state.get("architecture"),
        "seed": state.get("seed"),
        "epoch": state.get("epoch"),
    }


def run(
    name: str,
    drafter: Path,
    expected_hash: str,
    exe: Path,
    prompts: Path,
    shards: list,
    label: str | None = None,
    lineage: dict | None = None,
):
    result_name = label or name
    proof_path = ROOT / f"wave3-native-{result_name}-192-42-w5.json"
    output = OUTPUTS / f"wave3-native-{result_name}-192-42-w5.jsonl"
    error = OUTPUTS / f"wave3-native-{result_name}-192-42-w5.err"
    require(
        not proof_path.exists() and not output.exists() and not error.exists(),
        "native result path already exists and needs review",
    )
    require(sha(drafter) == expected_hash, f"{name} drafter checksum mismatch")
    kind = lineage["kind"] if name == "MCA-V3" else "dflash2"
    started = time.perf_counter()
    with error.open("xb") as stderr:
        result = subprocess.run(
            [
                str(exe),
                kind,
                str(TARGET),
                str(drafter),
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
    require(result.returncode == 0, f"{name} native run exited {result.returncode}")
    rows = [
        json.loads(line) for line in output.read_text(encoding="utf-8").splitlines()
    ]
    require([row["task"] for row in rows] == list(range(8)), "native tasks incomplete")
    require(
        all(
            (row["seed"], row["width"], row["limit"], row["kind"]) == (42, 5, 192, kind)
            for row in rows
        ),
        "native run parameters differ",
    )
    card = {
        "format": "MCAV3NATIVEBENCH01",
        "name": name,
        "scope": "Windows CPU native contest harness; not the Android MCA application",
        "benchmark_script_sha256": sha(Path(__file__)),
        "candidate_lineage": lineage,
        "inputs": {
            "runner_sha256": sha(exe),
            "target_assets": shards,
            "drafter_sha256": sha(drafter),
            "prompt_binary_sha256": sha(prompts),
            "seed": 42,
            "output_limit": 192,
            "draft_width": 5,
            "sampling": [0.6, 20, 0.9, 0.0, 1.05, 64],
            "context": 16384,
            "threads": 6,
        },
        "result_sha256": sha(output),
        "error_log_sha256": sha(error),
        "process_seconds": time.perf_counter() - started,
        "summary": describe(rows),
    }
    with proof_path.open("x", encoding="utf-8") as stream:
        json.dump(card, stream, indent=2, allow_nan=False)
        stream.write("\n")
    print(name, card["summary"], flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "--candidate",
        type=Path,
        required=True,
        help="candidate MCA native draft file exported from its checkpoint",
    )
    parser.add_argument("--candidate-label", default="MCA-V3-seed733")
    parser.add_argument(
        "--names",
        nargs="+",
        choices=("P2", "Code", "MCA-V3"),
        default=("P2", "Code", "MCA-V3"),
    )
    options = parser.parse_args()
    OUTPUTS.mkdir(parents=True, exist_ok=True)

    prompts = ROOT / "teacher-wave3" / "dev.bin"
    capture = load(ROOT / "dev-wave3-capture.json")
    require(capture["prompt_binary_sha256"] == sha(prompts), "dev prompt drift")
    shards = target_asset_receipt()
    require(shards == capture["target_assets"], "dev teacher mismatch")
    code_hash = load(EXP10 / "assets.json")["assets"][2]["sha256"]
    candidate = options.candidate.resolve()
    candidate_hash = sha(candidate)
    export = load(candidate.with_suffix(".export.json"))
    lineage = candidate_lineage(candidate, export)
    powers = export.get("powers", [1] * 5)
    stem = "contest-prefix-r4" if powers == [1] * 5 else "contest-prefix-r4cal"
    build = ROOT / f"{stem}-build.json"
    exe = runner(build)
    require(
        load(build)[1]["Powers"] == powers, "calibration differs from validated export"
    )
    lineage["runner_receipt"] = sha(build)
    lineage["powers"] = powers
    require(
        options.candidate_label.startswith("MCA-V3-")
        and all(
            character.isalnum() or character in "-_"
            for character in options.candidate_label
        ),
        "invalid candidate result label",
    )
    models = {
        "P2": (P2, P2_SHA256),
        "Code": (CODE, code_hash),
        "MCA-V3": (candidate, candidate_hash),
    }
    for name in options.names:
        path, expected_hash = models[name]
        label = options.candidate_label if name == "MCA-V3" else None
        run(
            name,
            path,
            expected_hash,
            exe,
            prompts,
            shards,
            label,
            lineage if name == "MCA-V3" else None,
        )


if __name__ == "__main__":
    main()
