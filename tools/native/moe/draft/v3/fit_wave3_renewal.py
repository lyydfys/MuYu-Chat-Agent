"""Train a fresh renewal-aware V3 GRU on three independent trace waves."""

from __future__ import annotations

import argparse
import gc
import json
import os
import random
import sys
import time
from pathlib import Path

import numpy as np
import torch

TRAINING = Path(__file__).resolve().parent / "training"
sys.path.insert(0, str(TRAINING))
sys.path.insert(1, str(Path(__file__).resolve().parent.parent))

from data import mapping, read
from fit_wave2 import wave2
from metrics import score
from model import RenewalGRU
from provenance import require_new, sha, verified
from renewal import objective
from trace_validation import validate

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
ROOT12 = Path(".verify/qwen4-mobile/exp12").resolve()
WORK12 = Path(
    os.environ.get(
        "MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data"
    )
)
WORK2 = Path(os.environ.get("MCA_V3_WAVE2_WORK", "D:/mca-independent-v3-wave2-data"))
WORK3 = Path(os.environ.get("MCA_V3_WAVE3_WORK", "E:/mca-independent-v3-wave3-data"))
TEMP = 0.6


def wave3(split: str):
    if split not in ("train", "dev"):
        raise ValueError("wave three blind prompts are withheld")
    prompts_path = ROOT / "prompts-wave3-train-dev.json"
    manifest = json.loads(prompts_path.read_text(encoding="utf-8"))
    expected = {"train": 20, "dev": 8}
    capture_manifest_hash = json.loads(
        (ROOT / f"{split}-wave3-capture.json").read_text(encoding="utf-8")
    )["prompt_manifest_sha256"]
    if (
        manifest.get("format") != "MCAV3TRAINDEV01"
        or manifest.get("splits") != expected
        or manifest.get("source_manifest_sha256") != capture_manifest_hash
        or manifest.get("blind_entries_copied") is not False
        or any(item["split"] not in ("train", "dev") for item in manifest["tasks"])
    ):
        raise ValueError("wave-three prompt manifest changed")
    prompt_ids = [
        item["sha256"] for item in manifest["tasks"] if item["split"] == split
    ]
    if len(prompt_ids) != expected[split]:
        raise ValueError("wave-three train/development prompt count changed")
    output = WORK3 / f"{split}.bin"
    log = WORK3 / f"{split}.out"
    receipt_path = ROOT / f"{split}-wave3-capture.json"
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    build_path = ROOT / "teacher-wave2-build.json"
    assets = json.loads(
        Path(".verify/qwen4-mobile/exp10/assets.json").read_text(encoding="utf-8")
    )["assets"][:2]
    checks = (
        receipt.get("format") == "MCAV3WAVE3CAP01",
        receipt.get("split") == split,
        receipt.get("output_sha256") == sha(output),
        receipt.get("output_bytes") == output.stat().st_size,
        receipt.get("log_sha256") == sha(log),
        receipt.get("horizon") == 384,
        receipt.get("lengths") == validate(output, expected[split], 384, log),
        receipt.get("prompt_manifest_sha256") == sha(ROOT / "prompts-wave3.json"),
        receipt.get("prompt_binary_sha256")
        == sha(ROOT / "teacher-wave3" / f"{split}.bin"),
        receipt.get("prompt_hashes") == prompt_ids,
        receipt.get("capture_script_sha256")
        == sha(Path("tools/native/moe/draft/v3/capture_wave3.py")),
        receipt.get("teacher_source_sha256")
        == sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp")),
        receipt.get("teacher_build_receipt_sha256") == sha(build_path),
        receipt.get("target_assets") == assets,
        receipt.get("blind_captured") is False,
    )
    if not all(checks):
        raise ValueError(f"{split} wave-three trace provenance mismatch")
    return read(output, f"wave3_{split}")


def freeze_weights(model):
    return {
        key: value.detach().to(device="cpu", dtype=torch.float16, copy=True)
        if value.is_floating_point()
        else value.detach().to(device="cpu", copy=True)
        for key, value in model.state_dict().items()
    }


def selection_value(metric, reports):
    if metric == "wave3":
        return float(reports[-1]["delivery"])
    if metric == "mean":
        return float(np.mean([report["delivery"] for report in reports]))
    raise ValueError("unknown selection metric")


def plateau(history, best):
    if len(history) < 12:
        return False
    recent = [item["selection_score"] for item in history[-8:]]
    return max(recent) - min(recent) < 0.001 and max(recent) <= best


def train(
    seed: int,
    vocab_cap: int,
    embedding: int,
    width: int,
    output: Path,
    epochs: int,
    learning_rate: float,
    selection: str,
) -> None:
    if epochs < 1 or not np.isfinite(learning_rate) or learning_rate <= 0:
        raise ValueError("invalid training schedule")
    if selection not in ("wave3", "mean"):
        raise ValueError("unknown checkpoint selection metric")
    if not torch.cuda.is_available():
        raise RuntimeError("training requires the local CUDA GPU")
    torch.manual_seed(seed)
    np.random.seed(seed)
    random.seed(seed)
    torch.cuda.manual_seed_all(seed)
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    output = output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    require_new(output)

    wave1_train = verified(ROOT12, WORK12, "train")
    wave2_train = wave2("train")
    wave3_train = wave3("train")
    train_tasks = wave1_train + wave2_train + wave3_train
    wave1_dev = verified(ROOT12, WORK12, "dev")
    wave2_dev = wave2("dev")
    wave3_dev_tasks = wave3("dev")
    for index, task in enumerate(train_tasks):
        task.task = index
    for split in (wave1_dev, wave2_dev, wave3_dev_tasks):
        for index, task in enumerate(split):
            task.task = index

    ids, target_map, train_coverage = mapping(train_tasks, vocab_cap)
    model = RenewalGRU(len(ids), embedding=embedding, width=width).cuda()
    map_tensor = torch.as_tensor(target_map, device="cuda", dtype=torch.long)
    optimizer = torch.optim.AdamW(
        model.parameters(), lr=learning_rate, weight_decay=0.02, foreach=False
    )
    source_paths = [
        Path(__file__),
        Path("tools/native/moe/draft/v3/prepare_wave3_training_manifest.py"),
        Path("tools/native/moe/draft/v3/capture_wave3.py"),
        Path("tools/native/moe/draft/v3/fit_wave2.py"),
        Path("tools/native/moe/draft/v3/audit_wave2.py"),
        Path("tools/native/moe/draft/v3/correct_wave2_provenance.py"),
        TRAINING / "data.py",
        TRAINING / "model.py",
        TRAINING / "metrics.py",
        TRAINING / "renewal.py",
        TRAINING / "provenance.py",
        TRAINING / "trace_validation.py",
    ]
    source_hashes = {str(path): sha(path) for path in source_paths}
    history = []
    best, best_epoch, best_state = -1.0, 0, None
    started = time.perf_counter()

    for epoch in range(epochs):
        model.train()
        order = list(range(len(train_tasks)))
        random.shuffle(order)
        rounds, auxiliary = [], []
        for task_index in order:
            loss, expected_rounds, aux, _ = objective(
                model,
                train_tasks[task_index],
                target_map,
                map_tensor,
                "cuda",
            )
            if not torch.isfinite(loss):
                raise ValueError("nonfinite renewal training loss")
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), 0.8, error_if_nonfinite=True
            )
            optimizer.step()
            rounds.append(expected_rounds)
            auxiliary.append(aux)
        wave3_report = score(model, wave3_dev_tasks, target_map, "cuda", TEMP)
        wave2_report = score(model, wave2_dev, target_map, "cuda", TEMP)
        wave1_report = score(model, wave1_dev, target_map, "cuda", TEMP)
        row = {
            "epoch": epoch + 1,
            "train_expected_rounds": float(np.mean(rounds)),
            "train_auxiliary_ce": float(np.mean(auxiliary)),
            "wave3_dev": wave3_report,
            "wave2_reference": wave2_report,
            "wave1_reference": wave1_report,
            "seconds": time.perf_counter() - started,
        }
        selection_score = selection_value(
            selection, (wave1_report, wave2_report, wave3_report)
        )
        row["selection_score"] = selection_score
        history.append(row)
        print(
            "renewal-v3-wave3",
            seed,
            "vocab",
            len(ids),
            "epoch",
            epoch + 1,
            "wave3",
            round(wave3_report["delivery"], 5),
            "wave2",
            round(wave2_report["delivery"], 5),
            "wave1",
            round(wave1_report["delivery"], 5),
            "train-rounds",
            round(row["train_expected_rounds"], 5),
            "seconds",
            round(row["seconds"], 1),
            flush=True,
        )
        if selection_score > best:
            best, best_epoch = selection_score, epoch + 1
            best_state = {
                "model": freeze_weights(model),
                "seed": seed,
                "epoch": best_epoch,
                "vocab_ids": torch.from_numpy(ids.copy()),
                "architecture": "MCA-RenewalGRU-V3",
                "temperature": TEMP,
                "embedding": embedding,
                "width": width,
                "selection": selection,
                "selection_score": selection_score,
            }
        if plateau(history, best):
            break
        gc.collect()
        torch.cuda.empty_cache()

    if {str(path): sha(path) for path in source_paths} != source_hashes:
        raise RuntimeError("training source changed while the process was running")
    if best_state is None:
        raise RuntimeError("no finite selection score")
    require_new(output)
    pending = output.with_suffix(".pending")
    with pending.open("xb") as stream:
        torch.save(best_state, stream)
    pending.rename(output)
    del best_state
    final_state = torch.load(output, map_location="cpu", weights_only=True)
    model.load_state_dict(final_state["model"])
    del final_state
    gc.collect()
    torch.cuda.empty_cache()
    final_wave3 = score(model, wave3_dev_tasks, target_map, "cuda", TEMP)
    final_wave2 = score(model, wave2_dev, target_map, "cuda", TEMP)
    final_wave1 = score(model, wave1_dev, target_map, "cuda", TEMP)
    final_reports = (final_wave1, final_wave2, final_wave3)
    wave3_inputs = {
        split: {
            "trace": sha(WORK3 / f"{split}.bin"),
            "receipt": sha(ROOT / f"{split}-wave3-capture.json"),
        }
        for split in ("train", "dev")
    }
    card = {
        "model": "MCA Independent RenewalGRU Draft V3",
        "initialization": "random from seed; no parent model",
        "architecture_source": "MCA-authored renewal-aware recurrent draft, independently implemented",
        "teacher_distillation": "Qwen4 HEXQ2K target-only top-20 distributions and five target hidden-state taps",
        "competitor_weights_used": False,
        "competitor_trajectories_used": False,
        "seed": seed,
        "vocabulary_cap": vocab_cap,
        "vocabulary": len(ids),
        "embedding": embedding,
        "width": width,
        "block": 5,
        "selected_epoch": best_epoch,
        "selection_metric": selection,
        "selected_score": best,
        "reloaded_selection_score": selection_value(selection, final_reports),
        "reloaded_mean_delivery": selection_value("mean", final_reports),
        "learning_rate": learning_rate,
        "max_epochs": epochs,
        "weight_decay": 0.02,
        "gradient_norm_limit": 0.8,
        "temperature": TEMP,
        "torch_version": str(torch.__version__),
        "selected_wave3_dev_delivery": history[best_epoch - 1]["wave3_dev"]["delivery"],
        "completed_epochs": len(history),
        "train_tasks": len(train_tasks),
        "train_tokens": sum(len(task.chosen) for task in train_tasks),
        "wave1_train_tasks": len(wave1_train),
        "wave2_train_tasks": len(wave2_train),
        "wave3_train_tasks": len(wave3_train),
        "wave3_dev_tasks": len(wave3_dev_tasks),
        "train_coverage": float(np.mean(train_coverage)),
        "wave3_dev_coverage": final_wave3["coverage"],
        "wave2_dev_delivery": final_wave2["delivery"],
        "inputs": {
            "wave1_train": sha(WORK12 / "train.bin"),
            "wave1_dev": sha(WORK12 / "dev.bin"),
            "wave2_train": sha(WORK2 / "train.bin"),
            "wave2_dev": sha(WORK2 / "dev.bin"),
            "wave2_provenance_correction": sha(
                ROOT / "capture-wave2-provenance-correction.json"
            ),
            "wave3": wave3_inputs,
            "wave3_capture_manifest": sha(ROOT / "prompts-wave3.json"),
            "wave3_train_dev_manifest": sha(ROOT / "prompts-wave3-train-dev.json"),
        },
        "code": source_hashes,
        "history": history,
        "seconds": time.perf_counter() - started,
        "device": torch.cuda.get_device_name(0),
        "weights_sha256": sha(output),
        "checkpoint_dtype": "float16 state tensors; float32 training compute",
        "optimizer": "AdamW foreach=False; fresh optimizer state each run",
        "blind_prompts_used_for_training": False,
        "blind_prompts_used_for_selection": False,
        "blind_prompts_captured": False,
        "blind_prompt_manifest_opened_by_capture_integrity_check": True,
        "final_checkpoint_wave3_dev": final_wave3,
        "final_checkpoint_wave2_reference": final_wave2,
        "final_checkpoint_wave1_reference": final_wave1,
        "licensing_note": "The drafter is independently implemented and trained from random weights. It was distilled from Qwen4 target outputs, so its distribution data and any release must be reviewed against the Qwen4 model license.",
    }
    require_new(output.with_suffix(".json"))
    output.with_suffix(".json").write_text(
        json.dumps(card, indent=2, allow_nan=False) + "\n", encoding="utf-8"
    )
    print(
        "best wave-three V3",
        best_epoch,
        best,
        final_wave3["delivery"],
        "vocab",
        len(ids),
        "saved",
        output,
        flush=True,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=733)
    parser.add_argument("--vocab-cap", type=int, default=32768)
    parser.add_argument("--embedding", type=int, default=256)
    parser.add_argument("--width", type=int, default=512)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=30)
    parser.add_argument("--learning-rate", type=float, default=0.00035)
    parser.add_argument("--selection", choices=("wave3", "mean"), default="wave3")
    options = parser.parse_args()
    train(
        options.seed,
        options.vocab_cap,
        options.embedding,
        options.width,
        options.output,
        options.epochs,
        options.learning_rate,
        options.selection,
    )
