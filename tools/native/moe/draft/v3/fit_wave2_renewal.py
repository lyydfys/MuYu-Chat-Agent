"""Continue our independently initialized V3 candidate with renewal-aware training."""

from __future__ import annotations

import argparse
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
ROOT12 = Path(".verify/qwen4-mobile/exp12").resolve()
WORK12 = Path(
    os.environ.get("MCA_V3_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-r2-data")
)
from data import mapping
from fit_wave2 import WORK, wave2
from metrics import score
from model import RenewalGRU
from provenance import freeze_weights, require_new, sha, verified
from renewal import objective


def train(
    seed: int, init: Path, output: Path, epochs: int, learning_rate: float
) -> None:
    if not torch.cuda.is_available():
        raise RuntimeError("training requires the local CUDA GPU")
    torch.manual_seed(seed)
    np.random.seed(seed)
    random.seed(seed)
    torch.cuda.manual_seed_all(seed)
    torch.set_num_threads(2)
    require_new(output)

    init_card = json.loads(init.with_suffix(".json").read_text(encoding="utf-8"))
    state = torch.load(init, map_location="cpu", weights_only=True)
    if (
        init_card.get("model") != "MCA Independent Draft V3"
        or init_card.get("initialization")
        != "random; no competitor weights or trajectories"
        or init_card.get("data_provenance", {}).get("blind_opened") is not False
        or state.get("architecture") != "MCA-RenewalGRU-V3"
    ):
        raise ValueError("renewal parent is not an independently initialized V3 checkpoint")
    ids = state["vocab_ids"].numpy()
    train_tasks = verified(ROOT12, WORK12, "train") + wave2("train")
    old_dev = verified(ROOT12, WORK12, "dev")
    fresh_dev = wave2("dev")
    vocab, target_map, _ = mapping(train_tasks, len(ids))
    expected_inputs = {
        "wave1_train": sha(WORK12 / "train.bin"),
        "wave1_dev": sha(WORK12 / "dev.bin"),
        "wave2_train": sha(WORK / "train.bin"),
        "wave2_dev": sha(WORK / "dev.bin"),
    }
    if (
        not np.array_equal(vocab, ids)
        or init_card["weights_sha256"] != sha(init)
        or any(init_card.get("inputs", {}).get(key) != value for key, value in expected_inputs.items())
        or init_card.get("vocabulary") != len(ids)
    ):
        raise ValueError("parent checkpoint no longer matches the training data")
    for index, task in enumerate(train_tasks):
        task.task = index
    for index, task in enumerate(old_dev):
        task.task = index
    for index, task in enumerate(fresh_dev):
        task.task = index

    embedding, width = int(state["embedding"]), int(state["width"])
    model = RenewalGRU(len(ids), embedding, width).cuda()
    model.load_state_dict(state["model"])
    mapping_tensor = torch.as_tensor(target_map, device="cuda", dtype=torch.long)
    optimizer = torch.optim.AdamW(
        model.parameters(), lr=learning_rate, weight_decay=0.008
    )
    best, best_epoch = -1.0, -1
    history = []
    started = time.perf_counter()
    for epoch in range(epochs):
        model.train()
        order = np.random.permutation(len(train_tasks))
        loss_sum = round_sum = aux_sum = 0.0
        for index in order:
            loss, expected_rounds, aux, _ = objective(
                model, train_tasks[int(index)], target_map, mapping_tensor, "cuda"
            )
            if not torch.isfinite(loss):
                raise ValueError("nonfinite renewal loss")
            optimizer.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), 0.8, error_if_nonfinite=True
            )
            optimizer.step()
            loss_sum += float(loss.detach())
            round_sum += expected_rounds
            aux_sum += aux
        report = score(model, fresh_dev, target_map, "cuda", 0.6)
        historical_report = score(model, old_dev, target_map, "cuda", 0.6)
        row = {
            "epoch": epoch + 1,
            "train_loss": loss_sum / len(train_tasks),
            "train_expected_rounds": round_sum / len(train_tasks),
            "train_aux": aux_sum / len(train_tasks),
            "wave2_dev": report,
            "wave1_reference": historical_report,
            "seconds": time.perf_counter() - started,
        }
        history.append(row)
        print(
            "renewal-wide-fresh-dev",
            seed,
            epoch + 1,
            "dev",
            round(report["delivery"], 5),
            "wave1-reference",
            round(historical_report["delivery"], 5),
            "mean rounds",
            round(row["train_expected_rounds"], 5),
            "seconds",
            round(row["seconds"], 1),
            flush=True,
        )
        if report["delivery"] > best:
            best, best_epoch = report["delivery"], epoch + 1
            torch.save(
                {
                    "model": freeze_weights(model),
                    "seed": seed,
                    "epoch": epoch + 1,
                    "vocab_ids": torch.from_numpy(ids.copy()),
                    "architecture": "MCA-RenewalGRU-V3",
                    "temperature": 0.6,
                    "embedding": embedding,
                    "width": width,
                },
                output.with_suffix(".pending"),
            )
            output.with_suffix(".pending").replace(output)

    code = [
        Path(__file__),
        Path("tools/native/moe/draft/v3/fit_wave2.py"),
        Path("tools/native/moe/draft/v3/audit_wave2.py"),
        TRAINING / "renewal.py",
        TRAINING / "model.py",
        TRAINING / "data.py",
        TRAINING / "metrics.py",
        TRAINING / "provenance.py",
        TRAINING / "trace_validation.py",
    ]
    card = {
        "model": "MCA Independent Draft V3 renewal stage",
        "initialization": "continuation of our own V3 checkpoint",
        "seed": seed,
        "parent": {
            "path": str(init),
            "sha256": sha(init),
            "selected_epoch": init_card["selected_epoch"],
        },
        "selected_epoch": best_epoch,
        "dev_delivery": best,
        "epochs": len(history),
        "train_tasks": len(train_tasks),
        "train_tokens": sum(len(task.chosen) for task in train_tasks),
        "wave2_dev_tasks": len(fresh_dev),
        "wave2_dev_tokens": sum(len(task.chosen) for task in fresh_dev),
        "wave1_reference_tasks": len(old_dev),
        "wave1_reference_tokens": sum(len(task.chosen) for task in old_dev),
        "inputs": {
            "wave1_train": sha(WORK12 / "train.bin"),
            "wave1_dev": sha(WORK12 / "dev.bin"),
            "wave2_train": sha(WORK / "train.bin"),
            "wave2_dev": sha(WORK / "dev.bin"),
        },
        "code": {str(path): sha(path) for path in code},
        "history": history,
        "seconds": time.perf_counter() - started,
        "device": torch.cuda.get_device_name(0),
        "weights_sha256": sha(output),
        "blind_opened": False,
    }
    output.with_suffix(".json").write_text(
        json.dumps(card, indent=2, allow_nan=False) + "\n", encoding="utf-8"
    )
    print("best renewal", best_epoch, best, "saved", output, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=213)
    parser.add_argument("--init", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=16)
    parser.add_argument("--learning-rate", type=float, default=0.0001)
    args = parser.parse_args()
    train(args.seed, args.init, args.output, args.epochs, args.learning_rate)
