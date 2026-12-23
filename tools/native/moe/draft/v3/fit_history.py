"""Train an independent, history-conditioned masked block drafter."""

from __future__ import annotations

import argparse
import gc
import json
import os
import random
import time
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

TRAINING = Path(__file__).resolve().parent / "training"
import sys

sys.path.insert(0, str(TRAINING))
sys.path.insert(1, str(Path(__file__).resolve().parent.parent))

import fit_wave2
from data import coverage, mapping
from draft_renewal import evaluate
from history_data import HistoryWindows
from history_metrics import score_history
from masked_model import HistoryMaskedBlockDraft
from provenance import require_new, sha, verified

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
ROOT12 = Path(".verify/qwen4-mobile/exp12").resolve()
WORK12 = Path(
    os.environ.get("MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data")
)
WORK2 = Path(
    os.environ.get("MCA_V3_WAVE2_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-wave2")
)
TEMP = 0.6


def checkpoint_state(model, ids, seed, epoch, settings):
    return {
        "model": {
            name: value.detach().to(device="cpu", dtype=torch.float16, copy=True)
            if value.is_floating_point()
            else value.detach().to(device="cpu", copy=True)
            for name, value in model.state_dict().items()
        },
        "seed": seed,
        "epoch": epoch,
        "vocab_ids": torch.from_numpy(ids.copy()),
        "architecture": "MCA-HistoryMaskedBlock-V3",
        "temperature": TEMP,
        **settings,
    }


def train(
    seed: int,
    vocab_cap: int,
    width: int,
    layers: int,
    heads: int,
    feed_forward: int,
    context_window: int,
    output: Path,
    epochs: int,
    learning_rate: float,
) -> None:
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

    train_tasks = verified(ROOT12, WORK12, "train") + fit_wave2.wave2("train")
    old_dev = verified(ROOT12, WORK12, "dev")
    fresh_dev = fit_wave2.wave2("dev")
    for index, task in enumerate(train_tasks):
        task.task = index
    for index, task in enumerate(old_dev):
        task.task = index
    for index, task in enumerate(fresh_dev):
        task.task = index

    ids, target_map, train_coverage = mapping(train_tasks, vocab_cap)
    old_coverage = coverage(old_dev, target_map)
    fresh_coverage = coverage(fresh_dev, target_map)
    train_data = HistoryWindows(train_tasks, target_map, context_window, block=5)
    settings = {
        "width": width,
        "layers": layers,
        "heads": heads,
        "feed_forward": feed_forward,
        "context_window": context_window,
        "block": 5,
        "feature_width": 10240,
    }
    model = HistoryMaskedBlockDraft(
        len(ids),
        width=width,
        layers=layers,
        heads=heads,
        feed_forward=feed_forward,
        context_window=context_window,
        block=5,
    ).cuda()
    target_mapping = torch.from_numpy(target_map.astype("<i8")).cuda()
    optimizer = torch.optim.AdamW(
        model.parameters(), lr=learning_rate, weight_decay=0.02, foreach=False
    )

    source_paths = [
        Path(__file__),
        Path("tools/native/moe/draft/v3/fit_wave2.py"),
        Path("tools/native/moe/draft/v3/audit_wave2.py"),
        Path("tools/native/moe/draft/v3/correct_wave2_provenance.py"),
        TRAINING / "data.py",
        TRAINING / "history_data.py",
        TRAINING / "history_metrics.py",
        TRAINING / "masked_model.py",
        TRAINING / "provenance.py",
        TRAINING / "trace_validation.py",
    ]
    source_hashes = {str(path): sha(path) for path in source_paths}
    history = []
    best = -1.0
    best_epoch = 0
    started = time.perf_counter()

    for epoch in range(epochs):
        model.train()
        order = list(range(len(train_tasks)))
        random.shuffle(order)
        delivery_costs = []
        auxiliary_losses = []
        for task_index in order:
            batch = train_data.task_batch(task_index)
            features = batch["features"].to("cuda")
            tokens = batch["tokens"].to("cuda")
            context_valid = batch["context_valid"].to("cuda")
            labels = batch["labels"].to("cuda")
            target_probs = batch["target_probs"].to("cuda")
            chosen_local = batch["chosen_local"].to("cuda")
            chosen_probs = batch["chosen_probability"].to("cuda")
            valid = batch["valid"].to("cuda")

            logits = model(features, tokens, context_valid, target_mapping)
            q = F.softmax(logits.float() / TEMP, dim=-1)
            safe_chosen = chosen_local.clamp(min=0)
            q_chosen = q.gather(-1, safe_chosen.unsqueeze(-1)).squeeze(-1)
            support = (chosen_local >= 0) & (chosen_probs > 0) & valid
            survival = torch.where(
                support,
                (q_chosen / chosen_probs.clamp_min(1.0e-12)).clamp(max=1.0),
                torch.zeros_like(q_chosen),
            )
            replay = evaluate(survival.detach().cpu().numpy())
            derivative = torch.as_tensor(
                replay.gradient, device="cuda", dtype=survival.dtype
            )
            origins = survival.shape[0]
            delivery_loss = (
                replay.cost
                + (derivative * (survival - survival.detach())).sum()
            ) / origins

            local_labels = labels.clamp(min=0)
            log_q = F.log_softmax(logits.float() / TEMP, dim=-1)
            selected = log_q.gather(-1, local_labels)
            covered = (labels >= 0) & (target_probs > 0)
            weights = target_probs * covered
            mass = weights.sum(-1)
            active = (mass > 0) & valid
            row_loss = -(weights * selected).sum(-1) / mass.clamp_min(1.0e-8)
            auxiliary = row_loss[active].mean() if active.any() else delivery_loss * 0
            loss = delivery_loss + 0.05 * auxiliary
            if not torch.isfinite(loss):
                raise ValueError("nonfinite history draft loss")
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), 1.0, error_if_nonfinite=True
            )
            optimizer.step()
            delivery_costs.append(float(replay.cost / origins))
            auxiliary_losses.append(float(auxiliary.detach()))
            del batch, features, tokens, context_valid, labels, target_probs
            del chosen_local, chosen_probs, valid, logits, q, survival, loss

        wave2_report = score_history(
            model, fresh_dev, target_map, "cuda", TEMP
        )
        wave1_report = score_history(model, old_dev, target_map, "cuda", TEMP)
        row = {
            "epoch": epoch + 1,
            "mean_train_rounds_per_origin": float(np.mean(delivery_costs)),
            "train_auxiliary_ce": float(np.mean(auxiliary_losses)),
            "wave2_dev": wave2_report,
            "wave1_reference": wave1_report,
            "seconds": time.perf_counter() - started,
        }
        history.append(row)
        print(
            "history-v3",
            seed,
            "vocab",
            len(ids),
            "epoch",
            epoch + 1,
            "wave2",
            round(wave2_report["delivery"], 5),
            "wave1",
            round(wave1_report["delivery"], 5),
            "coverage",
            round(wave2_report["coverage"], 5),
            "train-rounds",
            round(row["mean_train_rounds_per_origin"], 5),
            "seconds",
            round(row["seconds"], 1),
            flush=True,
        )
        if wave2_report["delivery"] > best:
            best, best_epoch = wave2_report["delivery"], epoch + 1
            pending = output.with_suffix(".pending")
            torch.save(
                checkpoint_state(model, ids, seed, best_epoch, settings), pending
            )
            pending.replace(output)
        if epoch >= 9 and len(history) >= 6:
            recent = [item["wave2_dev"]["delivery"] for item in history[-6:]]
            if max(recent) - min(recent) < 0.001 and max(recent) < best + 0.003:
                break
        del wave2_report, wave1_report
        gc.collect()
        torch.cuda.empty_cache()

    if {str(path): sha(path) for path in source_paths} != source_hashes:
        raise RuntimeError("training source changed while the process was running")
    if not output.is_file():
        raise RuntimeError("training produced no checkpoint")
    saved = torch.load(output, map_location="cpu", weights_only=True)
    model.load_state_dict(saved["model"])
    del saved
    gc.collect()
    torch.cuda.empty_cache()
    final_wave2 = score_history(model, fresh_dev, target_map, "cuda", TEMP)
    final_wave1 = score_history(model, old_dev, target_map, "cuda", TEMP)
    correction_path = ROOT / "capture-wave2-provenance-correction.json"
    card = {
        "model": "MCA Independent History Masked Block Draft V3",
        "initialization": "random from seed; no parent model",
        "architecture_source": "independent MCA implementation using a causal target-history prefix and bidirectional masked draft slots",
        "teacher_distillation": "full Qwen4 HEXQ2K target-only top-20 distributions and five target hidden-state taps",
        "competitor_weights_used": False,
        "competitor_trajectories_used": False,
        "seed": seed,
        "vocabulary_cap": vocab_cap,
        "vocabulary": len(ids),
        **settings,
        "selected_epoch": best_epoch,
        "selected_wave2_dev_delivery_before_reload": best,
        "completed_epochs": len(history),
        "train_tasks": len(train_tasks),
        "train_tokens": sum(len(task.chosen) for task in train_tasks),
        "wave1_dev_tasks": len(old_dev),
        "wave1_dev_tokens": sum(len(task.chosen) for task in old_dev),
        "wave2_dev_tasks": len(fresh_dev),
        "wave2_dev_tokens": sum(len(task.chosen) for task in fresh_dev),
        "train_coverage": float(np.mean(train_coverage)),
        "wave1_dev_coverage": float(np.mean(old_coverage)),
        "wave2_dev_coverage": float(np.mean(fresh_coverage)),
        "inputs": {
            "wave1_train": sha(WORK12 / "train.bin"),
            "wave1_dev": sha(WORK12 / "dev.bin"),
            "wave2_train": sha(WORK2 / "train.bin"),
            "wave2_dev": sha(WORK2 / "dev.bin"),
            "wave2_train_audit": sha(ROOT / "train-wave2-audit.json"),
            "wave2_dev_audit": sha(ROOT / "dev-wave2-audit.json"),
            "wave2_prompts": sha(ROOT / "prompts-wave2.json"),
            "wave2_capture_provenance_correction": sha(correction_path),
        },
        "code": source_hashes,
        "history": history,
        "seconds": time.perf_counter() - started,
        "device": torch.cuda.get_device_name(0),
        "weights_sha256": sha(output),
        "checkpoint_dtype": "float16 state tensors; float32 training compute",
        "optimizer": "AdamW foreach=False; state is not stored in model checkpoint",
        "blind_opened": False,
        "final_checkpoint_wave2_dev": final_wave2,
        "final_checkpoint_wave1_reference": final_wave1,
        "licensing_note": "The drafter is independently implemented and trained from random weights. It was distilled from Qwen4 target outputs, so its distribution data and any release must be reviewed against the Qwen4 model license.",
    }
    require_new(output.with_suffix(".json"))
    output.with_suffix(".json").write_text(
        json.dumps(card, indent=2, allow_nan=False) + "\n", encoding="utf-8"
    )
    print(
        "best history V3",
        best_epoch,
        best,
        final_wave2["delivery"],
        "saved",
        output,
        flush=True,
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=431)
    parser.add_argument("--vocab-cap", type=int, default=32768)
    parser.add_argument("--width", type=int, default=384)
    parser.add_argument("--layers", type=int, default=3)
    parser.add_argument("--heads", type=int, default=6)
    parser.add_argument("--feed-forward", type=int, default=1024)
    parser.add_argument("--context-window", type=int, default=8)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=32)
    parser.add_argument("--learning-rate", type=float, default=0.0003)
    arguments = parser.parse_args()
    train(
        arguments.seed,
        arguments.vocab_cap,
        arguments.width,
        arguments.layers,
        arguments.heads,
        arguments.feed_forward,
        arguments.context_window,
        arguments.output,
        arguments.epochs,
        arguments.learning_rate,
    )
