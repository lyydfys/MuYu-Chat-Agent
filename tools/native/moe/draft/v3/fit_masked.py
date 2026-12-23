"""Train an independent masked-block draft from random weights and target traces."""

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
from torch.nn import functional as F

TRAINING = Path(__file__).resolve().parent / "training"
sys.path.insert(0, str(TRAINING))
ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
ROOT12 = Path(".verify/qwen4-mobile/exp12").resolve()
WORK12 = Path(
    os.environ.get("MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data")
)
WORK = Path(
    os.environ.get("MCA_V3_WAVE2_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-wave2")
)
TEMP = 0.6

from data import coverage, mapping, windows
from masked_metrics import score_masked
from masked_model import MaskedBlockDraft
from provenance import require_new, sha, verified


def wave2(split: str):
    import fit_wave2

    return fit_wave2.wave2(split)


def save(path: Path, value: dict) -> None:
    if path.exists():
        raise FileExistsError(path)
    path.write_text(json.dumps(value, indent=2, allow_nan=False) + "\n", encoding="utf-8")


def freeze_half_weights(model):
    return {
        name: value.detach().to(device="cpu", dtype=torch.float16, copy=True)
        if value.is_floating_point()
        else value.detach().to(device="cpu", copy=True)
        for name, value in model.state_dict().items()
    }


def masked_parent(path, seed):
    """A matching tensor layout alone cannot establish independent training."""
    card_path = path.with_suffix(".json")
    if not card_path.is_file():
        raise ValueError("resume requires the original training card")
    card = json.loads(card_path.read_text(encoding="utf-8"))
    if not (
        card.get("model") == "MCA Independent Masked Block Draft V3"
        and card.get("initialization") == "random; no competitor weights or trajectories"
        and card.get("parent_checkpoint") is None
        and card.get("competitor_weights_used") is False
        and card.get("competitor_trajectories_used") is False
        and card.get("seed") == seed
        and card.get("weights_sha256") == sha(path)
    ):
        raise ValueError("unverified masked draft parent")
    return card


def train(
    seed: int,
    vocab_cap: int,
    width: int,
    layers: int,
    heads: int,
    feed_forward: int,
    output: Path,
    epochs: int,
    batch_size: int,
    learning_rate: float,
    init: Path | None,
) -> None:
    if not torch.cuda.is_available():
        raise RuntimeError("training requires the local CUDA GPU")
    torch.manual_seed(seed)
    np.random.seed(seed)
    random.seed(seed)
    torch.cuda.manual_seed_all(seed)
    torch.set_num_threads(2)
    require_new(output)

    train_tasks = verified(ROOT12, WORK12, "train") + wave2("train")
    old_dev = verified(ROOT12, WORK12, "dev")
    fresh_dev = wave2("dev")
    train_task_count = len(train_tasks)
    train_token_count = sum(len(task.chosen) for task in train_tasks)
    for index, task in enumerate(train_tasks):
        task.task = index
    for index, task in enumerate(old_dev):
        task.task = index
    for index, task in enumerate(fresh_dev):
        task.task = index

    ids, target_map, train_coverage = mapping(train_tasks, vocab_cap)
    old_coverage = coverage(old_dev, target_map)
    fresh_coverage = coverage(fresh_dev, target_map)
    block = windows(train_tasks, target_map, width=5)
    features = torch.from_numpy(block["features"])
    anchors = torch.from_numpy(block["tokens"][:, 0].astype("<i8"))
    from data import mapped as map_ids

    local_ids = map_ids(target_map, block["ids"])
    labels = torch.from_numpy(local_ids.clip(min=0).astype("<i8"))
    probabilities = torch.from_numpy(block["probs"])
    label_mask = torch.from_numpy(local_ids >= 0)
    valid = torch.from_numpy(block["valid"])
    del block, local_ids, train_tasks
    gc.collect()
    model = MaskedBlockDraft(
        len(ids), width, layers, heads, feed_forward, block=5
    ).cuda()
    parent_record = None
    parent_epoch = 0
    if init is not None:
        parent_card = masked_parent(init, seed)
        parent_hash = parent_card["weights_sha256"]
        parent_state = torch.load(init, map_location="cpu", weights_only=True)
        if (
            parent_state.get("architecture") != "MCA-MaskedBlockDraft-V3"
            or int(parent_state["width"]) != width
            or int(parent_state["layers"]) != layers
            or int(parent_state["heads"]) != heads
            or int(parent_state["feed_forward"]) != feed_forward
            or int(parent_state["block"]) != 5
            or not np.array_equal(parent_state["vocab_ids"].numpy(), ids)
            or int(parent_state["seed"]) != seed
            or int(parent_state["epoch"]) != parent_card["selected_epoch"]
        ):
            raise ValueError("resume checkpoint architecture or vocabulary mismatch")
        parent_epoch = int(parent_state["epoch"])
        model.load_state_dict(parent_state["model"])
        parent_record = {
            "path": str(init),
            "sha256": parent_hash,
            "completed_epoch": parent_epoch,
            "optimizer_state": "not present; AdamW restarted",
            "card_sha256": sha(init.with_suffix(".json")),
        }
        del parent_state
        gc.collect()

    optimizer = torch.optim.AdamW(
        model.parameters(), lr=learning_rate, weight_decay=0.02
    )
    map_tensor = torch.from_numpy(target_map.astype("<i8")).cuda()
    best, best_epoch = -1.0, -1
    history = []
    started = time.perf_counter()
    if init is not None:
        base_report = score_masked(model, fresh_dev, target_map, "cuda", TEMP)
        base_reference = score_masked(model, old_dev, target_map, "cuda", TEMP)
        best, best_epoch = base_report["delivery"], parent_epoch
        history.append(
            {
                "epoch": parent_epoch,
                "stage": "resume parent checkpoint",
                "wave2_dev": base_report,
                "wave1_reference": base_reference,
                "seconds": 0.0,
            }
        )
        torch.save(
            {
                "model": freeze_half_weights(model),
                "seed": seed,
                "epoch": parent_epoch,
                "vocab_ids": torch.from_numpy(ids.copy()),
                "architecture": "MCA-MaskedBlockDraft-V3",
                "temperature": TEMP,
                "width": width,
                "layers": layers,
                "heads": heads,
                "feed_forward": feed_forward,
                "block": 5,
            },
            output.with_suffix(".pending"),
        )
        output.with_suffix(".pending").replace(output)
    for epoch in range(epochs):
        model.train()
        order = torch.randperm(len(features))
        train_loss = seen = 0.0
        for offset in range(0, len(order), batch_size):
            indices = order[offset : offset + batch_size]
            x = features[indices].cuda()
            anchor = anchors[indices].cuda()
            target_ids = labels[indices].cuda()
            target_probs = probabilities[indices].cuda()
            covered = label_mask[indices].cuda()
            active_position = valid[indices].cuda()
            logits = model(x, anchor, map_tensor)
            log_q = F.log_softmax(logits.float() / TEMP, dim=-1)
            selected = log_q.gather(-1, target_ids)
            weights = target_probs * covered * active_position[..., None]
            mass = weights.sum(-1)
            rows = -(weights * selected).sum(-1) / mass.clamp_min(1.0e-6)
            active = (mass > 0) & active_position
            loss = rows[active].mean()
            if not torch.isfinite(loss):
                raise ValueError("nonfinite masked draft loss")
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0, error_if_nonfinite=True)
            optimizer.step()
            train_loss += float(loss.detach()) * int(active.sum())
            seen += int(active.sum())

        report = score_masked(model, fresh_dev, target_map, "cuda", TEMP)
        historical_report = score_masked(model, old_dev, target_map, "cuda", TEMP)
        row = {
            "epoch": parent_epoch + epoch + 1,
            "train_ce": train_loss / max(seen, 1),
            "wave2_dev": report,
            "wave1_reference": historical_report,
            "seconds": time.perf_counter() - started,
        }
        history.append(row)
        print(
            "masked-v3",
            seed,
            "vocab",
            len(ids),
            "width",
            width,
            "layers",
            layers,
            parent_epoch + epoch + 1,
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
        total_epoch = parent_epoch + epoch + 1
        if report["delivery"] > best:
            best, best_epoch = report["delivery"], total_epoch
            pending = output.with_suffix(".pending")
            torch.save(
                {
                    "model": freeze_half_weights(model),
                    "seed": seed,
                    "epoch": total_epoch,
                    "vocab_ids": torch.from_numpy(ids.copy()),
                    "architecture": "MCA-MaskedBlockDraft-V3",
                    "temperature": TEMP,
                    "width": width,
                    "layers": layers,
                    "heads": heads,
                    "feed_forward": feed_forward,
                    "block": 5,
                },
                pending,
            )
            pending.replace(output)
        if epoch >= 11 and len(history) >= 7:
            recent = [item["wave2_dev"]["delivery"] for item in history[-7:]]
            if max(recent) - min(recent) < 0.001 and max(recent) < best + 0.003:
                break

    code_paths = [
        Path(__file__),
        Path("tools/native/moe/draft/v3/fit_wave2.py"),
        Path("tools/native/moe/draft/v3/audit_wave2.py"),
        TRAINING / "data.py",
        TRAINING / "windows.py",
        TRAINING / "masked_model.py",
        TRAINING / "masked_metrics.py",
        TRAINING / "provenance.py",
        TRAINING / "trace_validation.py",
    ]
    card = {
        "model": "MCA Independent Masked Block Draft V3",
        "initialization": "continuation of our own V3 checkpoint" if parent_record else "random; no competitor weights or trajectories",
        "training_source": "original MCA prompts and full Qwen4 target-only distributions/features",
        "competitor_weights_used": False,
        "competitor_trajectories_used": False,
        "seed": seed,
        "vocabulary_cap": vocab_cap,
        "vocabulary": len(ids),
        "width": width,
        "layers": layers,
        "heads": heads,
        "feed_forward": feed_forward,
        "block": 5,
        "selected_epoch": best_epoch,
        "wave2_dev_delivery": best,
        "epochs_this_run": len(history) - int(init is not None),
        "parent_checkpoint": parent_record,
        "train_tasks": train_task_count,
        "train_tokens": train_token_count,
        "wave2_dev_tasks": len(fresh_dev),
        "wave2_dev_tokens": sum(len(task.chosen) for task in fresh_dev),
        "wave1_reference_tasks": len(old_dev),
        "wave1_reference_tokens": sum(len(task.chosen) for task in old_dev),
        "train_coverage": float(np.mean(train_coverage)),
        "wave2_dev_coverage": float(np.mean(fresh_coverage)),
        "wave1_reference_coverage": float(np.mean(old_coverage)),
        "inputs": {
            "wave1_train": sha(WORK12 / "train.bin"),
            "wave1_dev": sha(WORK12 / "dev.bin"),
            "wave2_train": sha(WORK / "train.bin"),
            "wave2_dev": sha(WORK / "dev.bin"),
            "wave2_train_log": sha(WORK / "train.out"),
            "wave2_dev_log": sha(WORK / "dev.out"),
            "wave2_prompts": sha(ROOT / "prompts-wave2.json"),
        },
        "code": {str(path): sha(path) for path in code_paths},
        "history": history,
        "seconds": time.perf_counter() - started,
        "device": torch.cuda.get_device_name(0),
        "weights_sha256": sha(output),
        "checkpoint_dtype": "float16 state tensors; training compute float32",
        "blind_opened": False,
    }

    saved = torch.load(output, map_location="cpu", weights_only=True)
    model.load_state_dict(saved["model"])
    del saved
    gc.collect()
    torch.cuda.empty_cache()
    quantized_report = score_masked(model, fresh_dev, target_map, "cuda", TEMP)
    historical_report = score_masked(model, old_dev, target_map, "cuda", TEMP)
    card["checkpoint_wave2_dev_delivery"] = quantized_report["delivery"]
    card["checkpoint_wave1_reference_delivery"] = historical_report["delivery"]
    card["wave2_dev_delivery"] = quantized_report["delivery"]
    card["wave1_reference_delivery"] = historical_report["delivery"]
    card["checkpoint_wave2_dev"] = quantized_report
    card["checkpoint_wave1_reference"] = historical_report
    save(output.with_suffix(".json"), card)
    print("best masked V3", best_epoch, best, "saved", output, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=317)
    parser.add_argument("--vocab-cap", type=int, default=32768)
    parser.add_argument("--width", type=int, default=768)
    parser.add_argument("--layers", type=int, default=4)
    parser.add_argument("--heads", type=int, default=12)
    parser.add_argument("--feed-forward", type=int, default=2048)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=24)
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--learning-rate", type=float, default=0.00035)
    parser.add_argument("--init", type=Path)
    args = parser.parse_args()
    train(
        args.seed,
        args.vocab_cap,
        args.width,
        args.layers,
        args.heads,
        args.feed_forward,
        args.output,
        args.epochs,
        args.batch_size,
        args.learning_rate,
        args.init,
    )
