"""Train a random-init independent prefix V3 with the fourth target-only wave."""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path

import fit_prefix as base
from data import read
from fit_prefix import HERE, ROOT, sha
from trace_validation import validate

WORK4 = Path(os.environ.get("MCA_V3_WAVE4_WORK", "C:/mca-independent-v3-wave4-data"))


def wave4(split):
    if split not in ("train", "dev"):
        raise ValueError("wave-four blind data withheld")
    receipt = json.loads((ROOT / f"{split}-wave4-capture.json").read_text())
    output = WORK4 / f"{split}.bin"
    log = WORK4 / f"{split}.out"
    err = WORK4 / f"{split}.err"
    prompt = ROOT / "teacher-wave4" / f"{split}.bin"
    manifest = ROOT / f"prompts-wave4-{split}.json"
    raw = json.loads(manifest.read_text())
    devtrain = json.loads((ROOT / "prompts-wave4-train-dev.json").read_text())
    wanted = 24 if split == "train" else 8
    if not (
        raw["split"] == split
        and raw["format"] == "MCAV3PROMPTS01"
        and len(raw["tasks"]) == wanted
        and devtrain["splits"] == {"train": 24, "dev": 8}
        and devtrain[split] == sha(manifest)
    ):
        raise ValueError("wave-four prompt lineage changed")
    build = json.loads(
        (ROOT / "teacher-wave2-build.json").read_text(encoding="utf-8-sig")
    )
    if not (
        receipt["prompt_source_sha256"] == sha(HERE / "prompts_wave4.py")
        and receipt["teacher_executable_sha256"] == build[1]["Hash"].lower()
        and devtrain["format"] == "MCAV3TRAINDEV01"
        and receipt["format"] == "MCAV3WAVE4CAP01"
        and receipt["split"] == split
        and receipt["limit"] == 128
        and receipt["lengths"] == validate(output, wanted, 128, log)
        and receipt["output_sha256"] == sha(output)
        and receipt["output_bytes"] == output.stat().st_size
        and receipt["log_sha256"] == sha(log)
        and receipt["error_sha256"] == sha(err)
        and receipt["prompt_manifest_sha256"] == sha(manifest)
        and receipt["prompt_binary_sha256"] == sha(prompt)
        and receipt["capture_source_sha256"] == sha(HERE / "capture_wave4.py")
        and receipt["teacher_source_sha256"] == sha(HERE / "scratch_teacher.cpp")
        and receipt["teacher_build_receipt_sha256"]
        == sha(ROOT / "teacher-wave2-build.json")
        and receipt["target_assets"]
        == json.loads(
            Path(".verify/qwen4-mobile/exp10/assets.json").read_text(encoding="utf-8")
        )["assets"][:2]
        and receipt["blind_captured"] is False
    ):
        raise ValueError("wave-four capture provenance mismatch")
    tasks = read(output, f"wave4_{split}")
    if len(tasks) != wanted or [len(t.chosen) for t in tasks] != receipt["lengths"]:
        raise ValueError("wave-four trace incomplete")
    return tasks


def load_tasks(split):
    return [*base.load_tasks(split), wave4(split)]


def inputs():
    paths = [
        Path(__file__).resolve(),
        HERE / "capture_wave4.py",
        HERE / "prompts_wave4.py",
        ROOT / "prompts-wave4-train-dev.json",
        ROOT / "prompts-wave4-train.json",
        ROOT / "prompts-wave4-dev.json",
        ROOT / "train-wave4-capture.json",
        ROOT / "dev-wave4-capture.json",
    ]
    return {
        **base.inputs(),
        **{str(p.relative_to(HERE.parents[4])): sha(p) for p in paths},
    }


def traces():
    return {
        **base.traces(),
        **{f"wave4_{s}": sha(WORK4 / f"{s}.bin") for s in ("train", "dev")},
    }


if __name__ == "__main__":
    parser = base.arguments()
    parser.set_defaults(
        seed=806, width=384, dropout=0.30, lr=0.0007, center=True, anchor_weight=0.35
    )
    base.train(parser.parse_args(), corpus=sys.modules[__name__])
