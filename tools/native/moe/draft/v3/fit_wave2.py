"""Train a larger independent V3 candidate on two target-only trace waves."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import sys
import time
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

TRAINING = Path(__file__).resolve().parent / "training"
sys.path.insert(0, str(TRAINING))
from data import coverage, mapping, read
from metrics import score
from model import RenewalGRU
from provenance import freeze_weights, require_new, verified
from trace_validation import validate as validate_trace
from windows import mapped_windows

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
ROOT12 = Path(".verify/qwen4-mobile/exp12").resolve()
WORK12 = Path(
    os.environ.get(
        "MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data"
    )
)
WORK = Path(
    os.environ.get(
        "MCA_V3_WAVE2_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-wave2"
    )
)
TEMP = 0.6


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def wave2(split: str):
    if split not in ("train", "dev"):
        raise ValueError("wave 2 blind data is withheld")
    proof = json.loads((ROOT / f"{split}-wave2-audit.json").read_text(encoding="utf-8"))
    audit_script_hash = sha(Path("tools/native/moe/draft/v3/audit_wave2.py"))
    if proof["auditor_sha256"] != audit_script_hash:
        correction_path = ROOT / "capture-wave2-provenance-correction.json"
        correction = json.loads(correction_path.read_text(encoding="utf-8"))
        correction_split = correction["splits"][split]
        if (
            correction["format"] != "MCAV3AUDITCORR01"
            or correction["source_edited_after_collector_start"] is not True
            or correction["executed_source_snapshot_preserved"] is not False
            or correction["observation_sha256"]
            != sha(ROOT / "capture-wave2-runtime-observation.json")
            or correction["capture_source_current_sha256"]
            != proof["capture_script_current_sha256"]
            or correction_split["audit_receipt_sha256"] != sha(ROOT / f"{split}-wave2-audit.json")
            or correction_split["previous_auditor_sha256"] != proof["auditor_sha256"]
            or correction_split["reported_capture_source_sha256"]
            != proof["capture_script_sha256"]
            or correction_split["executed_capture_source_sha256"] is not None
        ):
            raise ValueError(f"{split} capture source correction mismatch")
    output = WORK / f"{split}.bin"
    if proof["format"] != "MCAV3AUDIT01" or proof["split"] != split:
        raise ValueError(f"{split} wave 2 audit receipt mismatch")
    if proof["output_sha256"] != sha(output) or proof["output_bytes"] != output.stat().st_size:
        raise ValueError(f"{split} audited capture changed")
    log = WORK / f"{split}.out"
    if proof["trace_log_sha256"] != sha(log):
        raise ValueError(f"{split} audited trace log changed")
    prompts = ROOT / "prompts-wave2.json"
    binary_prompts = ROOT / "teacher-wave2" / f"{split}.bin"
    manifest = json.loads(prompts.read_text(encoding="utf-8"))
    expected_prompts = [
        item["sha256"] for item in manifest["tasks"] if item["split"] == split
    ]
    assets = json.loads(Path(".verify/qwen4-mobile/exp10/assets.json").read_text(encoding="utf-8"))["assets"][:2]
    if (
        proof["prompt_manifest_sha256"] != sha(prompts)
        or proof["prompt_binary_sha256"] != sha(binary_prompts)
        or proof["prompt_task_hashes"] != expected_prompts
        or proof["target_assets"] != assets
        or (proof["auditor_sha256"] != audit_script_hash and not correction_path.is_file())
        or proof["validator_sha256"] != sha(TRAINING / "trace_validation.py")
        or proof["teacher_build_receipt_sha256"] != sha(ROOT / "teacher-wave2-build.json")
        or proof["teacher_source_sha256"]
        != sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp"))
        or proof["teacher_executable_sha256"]
        != json.loads((ROOT / "teacher-wave2-build.json").read_text(encoding="utf-8-sig"))[1]["Hash"].lower()
    ):
        raise ValueError(f"{split} audited input provenance mismatch")
    lengths = validate_trace(output, len(proof["lengths"]), proof["horizon"], log)
    if lengths != proof["lengths"]:
        raise ValueError(f"{split} trace lengths changed")
    return read(output, f"wave2_{split}")


def save(path: Path, value: dict) -> None:
    if path.exists():
        raise FileExistsError(path)
    path.write_text(
        json.dumps(value, indent=2, allow_nan=False) + "\n", encoding="utf-8"
    )


def train(
    seed: int, vocab_size: int, embedding: int, width: int, output: Path, epochs: int
) -> None:
    if not torch.cuda.is_available():
        raise RuntimeError("training requires the local CUDA GPU")
    if not 8192 <= vocab_size <= 65536:
        raise ValueError("vocabulary cap must be 8192..65536")
    torch.manual_seed(seed)
    np.random.seed(seed)
    random.seed(seed)
    torch.cuda.manual_seed_all(seed)
    torch.set_num_threads(2)
    require_new(output)

    old_train = verified(ROOT12, WORK12, "train")
    train_tasks = old_train + wave2("train")
    old_dev = verified(ROOT12, WORK12, "dev")
    fresh_dev = wave2("dev")
    for index, task in enumerate(train_tasks):
        task.task = index
    for index, task in enumerate(old_dev):
        task.task = index
    for index, task in enumerate(fresh_dev):
        task.task = index
    ids, target_map, train_coverage = mapping(train_tasks, vocab_size)
    old_dev_coverage = coverage(old_dev, target_map)
    fresh_dev_coverage = coverage(fresh_dev, target_map)
    features, tokens, label_ids, probabilities, label_mask, valid = mapped_windows(
        train_tasks, target_map
    )
    model = RenewalGRU(len(ids), embedding, width).cuda()
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.0012, weight_decay=0.012)
    map_tensor = torch.from_numpy(target_map.astype("<i8")).cuda()
    batch = 64
    best, best_epoch = -1.0, -1
    history = []
    started = time.perf_counter()
    for epoch in range(epochs):
        model.train()
        order = torch.randperm(len(features))
        train_loss, seen = 0.0, 0
        for start in range(0, len(order), batch):
            idx = order[start : start + batch]
            x = features[idx].cuda()
            t = tokens[idx].cuda()
            y = label_ids[idx].cuda()
            p = probabilities[idx].cuda()
            mask = label_mask[idx].cuda()
            active_pos = valid[idx].cuda()
            logits = model(x, t, map_tensor)
            logq = F.log_softmax(logits.float() / TEMP, dim=-1)
            selected = logq.gather(-1, y)
            weights = p * mask * active_pos[..., None]
            mass = weights.sum(-1)
            loss_rows = -(weights * selected).sum(-1) / mass.clamp_min(1.0e-6)
            active = (mass > 0) & active_pos
            loss = loss_rows[active].mean()
            if not torch.isfinite(loss):
                raise ValueError("nonfinite training loss")
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), 1.0, error_if_nonfinite=True
            )
            optimizer.step()
            train_loss += float(loss.detach()) * int(active.sum())
            seen += int(active.sum())
        report = score(model, fresh_dev, target_map, "cuda", TEMP)
        historical_report = score(model, old_dev, target_map, "cuda", TEMP)
        row = {
            "epoch": epoch + 1,
            "train_ce": train_loss / max(seen, 1),
            "wave2_dev": report,
            "wave1_reference": historical_report,
            "seconds": time.perf_counter() - started,
        }
        history.append(row)
        print(
            "wide-fresh-dev",
            seed,
            "cap",
            vocab_size,
            "effective-vocab",
            len(ids),
            epoch + 1,
            "wave2",
            round(report["delivery"], 5),
            "wave1-reference",
            round(historical_report["delivery"], 5),
            "coverage",
            round(report["coverage"], 5),
            "seconds",
            round(row["seconds"], 1),
            flush=True,
        )
        if report["delivery"] > best:
            best, best_epoch = report["delivery"], epoch + 1
            temp_path = output.with_suffix(".pending")
            torch.save(
                {
                    "model": freeze_weights(model),
                    "seed": seed,
                    "epoch": epoch + 1,
                    "vocab_ids": torch.from_numpy(ids.copy()),
                    "architecture": "MCA-RenewalGRU-V3",
                    "temperature": TEMP,
                    "embedding": embedding,
                    "width": width,
                },
                temp_path,
            )
            temp_path.replace(output)
        if epoch >= 19 and len(history) >= 8:
            recent = [x["wave2_dev"]["delivery"] for x in history[-8:]]
            if max(recent) - min(recent) < 0.001 and max(recent) < best + 0.003:
                break

    code_paths = [
        Path(__file__),
        Path("tools/native/moe/draft/v3/prompts_wave2.py"),
        Path("tools/native/moe/draft/v3/capture_wave2.py"),
        Path("tools/native/moe/draft/v3/audit_wave2.py"),
        Path("tools/native/moe/draft/v3/scratch_teacher.cpp"),
        TRAINING / "data.py",
        TRAINING / "model.py",
        TRAINING / "metrics.py",
        TRAINING / "windows.py",
        TRAINING / "provenance.py",
        TRAINING / "trace_validation.py",
    ]
    card = {
        "model": "MCA Independent Draft V3",
        "initialization": "random; no competitor weights or trajectories",
        "seed": seed,
        "vocabulary_cap": vocab_size,
        "vocabulary": len(ids),
        "embedding": embedding,
        "width": width,
        "selected_epoch": best_epoch,
        "dev_delivery": best,
        "epochs": len(history),
        "train_tasks": len(train_tasks),
        "train_tokens": sum(len(x.chosen) for x in train_tasks),
        "wave2_dev_tasks": len(fresh_dev),
        "wave2_dev_tokens": sum(len(x.chosen) for x in fresh_dev),
        "wave1_reference_tasks": len(old_dev),
        "wave1_reference_tokens": sum(len(x.chosen) for x in old_dev),
        "train_coverage": float(np.mean(train_coverage)),
        "wave2_dev_coverage": float(np.mean(fresh_dev_coverage)),
        "wave1_reference_coverage": float(np.mean(old_dev_coverage)),
        "inputs": {
            "wave1_train": sha(WORK12 / "train.bin"),
            "wave1_dev": sha(WORK12 / "dev.bin"),
            "wave2_train": sha(WORK / "train.bin"),
            "wave2_dev": sha(WORK / "dev.bin"),
            "wave2_train_log": sha(WORK / "train.out"),
            "wave2_dev_log": sha(WORK / "dev.out"),
            "wave2_prompts": sha(ROOT / "prompts-wave2.json"),
        },
        "code": {str(p): sha(p) for p in code_paths},
        "history": history,
        "seconds": time.perf_counter() - started,
        "device": torch.cuda.get_device_name(0),
        "weights_sha256": sha(output),
        "data_provenance": {
            "wave1_train": "original target-only Qwen4 traces",
            "wave2_train": "original target-only Qwen4 traces",
            "blind_opened": False,
        },
    }
    save(output.with_suffix(".json"), card)
    print("best", seed, vocab_size, best_epoch, best, "saved", output, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=113)
    parser.add_argument("--vocab-size", type=int, default=16384)
    parser.add_argument("--embedding", type=int, default=128)
    parser.add_argument("--width", type=int, default=384)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=36)
    args = parser.parse_args()
    train(
        args.seed, args.vocab_size, args.embedding, args.width, args.output, args.epochs
    )
