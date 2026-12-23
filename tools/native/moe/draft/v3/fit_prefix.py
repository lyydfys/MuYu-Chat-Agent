"""Train and verify the independent MCA V3 prefix draft on local CUDA."""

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

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE / "training"))
sys.path.insert(1, str(HERE.parent))

from data import mapping
from fit_wave2 import wave2
from fit_wave3_renewal import (
    ROOT,
    ROOT12,
    WORK2,
    WORK3,
    WORK12,
    selection_value,
    wave3,
)
from prefix_model import PrefixGRU
from prefix_objective import center_from_train, folded_weights, loss, prepare, replay
from provenance import require_new, sha, verified


def inputs():
    training = HERE / "training"
    files = [
        Path(__file__),
        HERE / "fit_wave2.py",
        HERE / "fit_wave3_renewal.py",
        HERE / "scratch_teacher.cpp",
        HERE / "capture_wave3.py",
        HERE.parent / "draft_renewal.py",
        HERE.parent / "calibrate.py",
        ROOT / "capture-wave2-provenance-correction.json",
        ROOT / "teacher-wave2-build.json",
        ROOT / "prompts-wave3-train-dev.json",
        ROOT / "prompts-wave2.json",
        ROOT12 / "target-hashes.json",
    ]
    files += [
        training / f"{name}.py"
        for name in (
            "prefix_model",
            "induction",
            "prefix_objective",
            "provenance",
            "data",
            "trace_validation",
            "syntax_warmup",
        )
    ]
    for split in ("train", "dev"):
        files.extend(
            [
                ROOT12 / f"{split}-capture-r2.json",
                ROOT / f"{split}-wave2-audit.json",
                ROOT / f"{split}-wave3-capture.json",
            ]
        )
    return {str(path.relative_to(HERE.parents[4])): sha(path) for path in files}


def traces():
    return {
        f"wave{wave}_{split}": sha(work / f"{split}.bin")
        for wave, work in enumerate((WORK12, WORK2, WORK3), 1)
        for split in ("train", "dev")
    }


def load_tasks(split):
    return [verified(ROOT12, WORK12, split), wave2(split), wave3(split)]


def results(model, dev):
    reports = [replay(model, split) for split in dev]
    return selection_value("mean", reports), reports


def store_best(output, best, card, model, dev):
    require_new(output)
    pending = output.with_suffix(".pending")
    with pending.open("xb") as stream:
        torch.save(best, stream)
    saved = torch.load(pending, map_location="cpu", weights_only=True)
    model.center = None
    model.gain = None
    model.load_state_dict(saved["model"])
    score, reports = results(model, dev)
    if not np.isfinite(score) or abs(score - card["best_score"]) > 0.01:
        raise ValueError("saved checkpoint replay differs from training")
    card.update(
        {
            "reloaded_mean": score,
            "reloaded_reports": reports,
            "weights_sha256": sha(pending),
            "gpu_peak_allocated": torch.cuda.max_memory_allocated(),
        }
    )
    content = json.dumps(card, indent=2, allow_nan=False)
    pending.rename(output)
    with output.with_suffix(".json").open("x", encoding="utf-8") as stream:
        stream.write(content + "\n")
    print("reloaded", score, "saved", output, flush=True)


def train(a, corpus=None):
    expanded = corpus is not None
    if corpus is None:
        corpus = sys.modules[__name__]
    if not torch.cuda.is_available():
        raise RuntimeError("no local CUDA device")
    if not (
        a.epochs >= 1
        and a.lr > 0
        and 0 <= a.warmup <= a.epochs
        and a.renewal >= 0
        and 0 <= a.anchor_weight <= 2
        and a.syntax_steps >= 0
    ):
        raise ValueError("invalid optimization parameters")
    output = a.output.resolve()
    output.parent.mkdir(parents=True, exist_ok=True)
    require_new(output)
    os.environ.setdefault("CUBLAS_WORKSPACE_CONFIG", ":4096:8")
    torch.set_num_threads(2)
    torch.manual_seed(a.seed)
    np.random.seed(a.seed)
    random.seed(a.seed)
    torch.backends.cuda.matmul.allow_tf32 = False
    started = time.perf_counter()
    source = corpus.inputs()
    data = corpus.traces()
    waves = corpus.load_tasks("train")
    if len(waves) != (4 if expanded else 3):
        raise ValueError("unexpected training waves")
    original = [t for wave in waves[:3] for t in wave]
    if len(original) != 100 or sum(len(t.chosen) for t in original) != 32256:
        raise ValueError("unexpected target training corpus")
    if expanded and (
        len(waves[3]) != 24 or not 768 <= sum(len(t.chosen) for t in waves[3]) <= 3072
    ):
        raise ValueError("unexpected fourth wave size")
    train_tasks = [task for wave in waves for task in wave]
    train_tokens = sum(len(t.chosen) for t in train_tasks)
    train_count = len(train_tasks)
    del waves, original
    ids, local, coverage = mapping(train_tasks, a.vocab)
    train_data = [prepare(t, local, len(ids)) for t in train_tasks]
    del train_tasks
    gc.collect()
    dev = [
        [prepare(t, local, len(ids)) for t in split]
        for split in corpus.load_tasks("dev")
    ]
    if [len(split) for split in dev] != [8] * (4 if expanded else 3):
        raise ValueError("development split size mismatch")
    config = {
        "vocab": len(ids),
        "width": a.width,
        "embedding": a.embedding,
        "key_dim": a.key_dim,
        "dropout": a.dropout,
    }
    if a.induction:
        from induction import TransitionGRU

        model = TransitionGRU(**config).cuda()
    else:
        model = PrefixGRU(**config).cuda()
    if a.center:
        center_from_train(model, train_data)
    pretraining = None
    if a.syntax_steps:
        from syntax_warmup import warmup

        pretraining = warmup(model, local, ROOT12, WORK12, a.syntax_steps)
    optimizer = torch.optim.AdamW(
        model.parameters(), lr=a.lr, weight_decay=0.025, fused=True
    )
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(
        optimizer, T_max=a.epochs, eta_min=a.lr * 0.15
    )
    history = []
    card = {
        "model": f"MCA {type(model).__name__} V3",
        "architecture": f"MCA-{type(model).__name__}-V3",
        "initialization": "random from seed; no parent model",
        "competitor_weights_used": False,
        "competitor_trajectories_used": False,
        "teacher": "Full Qwen4 HEXQ2K, target-only samples, taps 20/24/28/32/36",
        "teacher_inputs": data,
        "sources_and_receipts": source,
        "training": {k: v for k, v in vars(a).items() if k != "output"},
        "grammar_pretraining": pretraining,
        "optimizer": "AdamW fused, weight_decay 0.025, clip 1, cosine to 15 percent",
        "precision": "FP32 with TF32 disabled, FP16 saved tensors",
        "seed": a.seed,
        "config": config,
        "train_tokens": train_tokens,
        "train_tasks": train_count,
        "coverage": float(np.mean(coverage)),
        "dev_tasks": sum(map(len, dev)),
        "selection": f"equal mean of {len(dev)} fixed-text dev replays, width 5",
        "blind_used": False,
        "device": torch.cuda.get_device_name(0),
        "torch": str(torch.__version__),
        "cuda": torch.version.cuda,
        "parameters": sum(p.numel() for p in model.parameters()),
        "history": history,
        "best_score": 0.0,
        "wave2_note": "collector script bytes during capture unavailable; see correction receipt",
    }
    print("start", a.seed, config, card["parameters"], flush=True)
    best = None
    for epoch in range(1, a.epochs + 1):
        model.train()
        random.shuffle(train_data)
        weight = a.renewal * min(1.0, max(0.0, (epoch - a.warmup) / 4))
        total = torch.zeros((), device="cuda")
        for item in train_data:
            optimizer.zero_grad(set_to_none=True)
            value = loss(model, item, weight, a.anchor_weight)
            value.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), 1.0, error_if_nonfinite=True
            )
            optimizer.step()
            total += value.detach()
        score, reports = results(model, dev)
        row = {
            "epoch": epoch,
            "lr": schedule.get_last_lr()[0],
            "renewal_weight": weight,
            "train_loss": float(total / len(train_data)),
            "mean": score,
            "waves": [r["delivery"] for r in reports],
            "overlap": [r["first_overlap"] for r in reports],
            "seconds": round(time.perf_counter() - started, 1),
        }
        history.append(row)
        print(
            a.seed,
            epoch,
            *[round(v, 4) for v in row["waves"]],
            "mean",
            round(score, 5),
            "loss",
            round(row["train_loss"], 4),
            "sec",
            row["seconds"],
            flush=True,
        )
        schedule.step()
        if score > card["best_score"]:
            card.update({"best_score": score, "selected_epoch": epoch})
            best = {
                "model": folded_weights(model),
                "vocab_ids": torch.from_numpy(ids.copy()),
                "config": config,
                "epoch": epoch,
                "architecture": card["architecture"],
                "seed": a.seed,
            }
    if best is None or source != corpus.inputs() or data != corpus.traces():
        raise RuntimeError("training inputs changed or no valid candidate")
    store_best(output, best, card, model, dev)


def arguments():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--seed", type=int, default=801)
    parser.add_argument("--width", type=int, default=320)
    parser.add_argument("--embedding", type=int, default=128)
    parser.add_argument("--key-dim", type=int, default=64)
    parser.add_argument("--dropout", type=float, default=0.2)
    parser.add_argument("--epochs", type=int, default=32)
    parser.add_argument("--vocab", type=int, default=8192)
    parser.add_argument("--lr", type=float, default=0.00065)
    parser.add_argument("--warmup", type=int, default=8)
    parser.add_argument("--renewal", type=float, default=3.0)
    parser.add_argument("--center", action="store_true")
    parser.add_argument("--anchor-weight", type=float, default=0.0)
    parser.add_argument("--syntax-steps", type=int, default=0)
    parser.add_argument("--induction", action="store_true")
    return parser


if __name__ == "__main__":
    train(arguments().parse_args())
