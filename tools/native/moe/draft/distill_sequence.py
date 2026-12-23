"""Train a sequence-aware W01 residual on frozen real p/q prefixes.

The input is an MCADF2V4 trace produced by the existing W01 teacher.  Rows
are grouped by the already reached verification block.  Training maximizes
the expected accepted prefix on those frozen blocks, with a small cross
entropy and residual penalty to keep the candidate close to the deployed
W01 distribution.  It exports the existing R02 metadata format, so the
runtime does not need a new loader or tensor layout.

This tool never opens a blind fixture and never reads future rows outside a
recorded block.  The final model is selected on tasks 4..7 only.  Tasks 0..3
are the sole fitting set.
"""
import argparse
import json
from datetime import datetime, timezone
from pathlib import Path
import platform

import numpy as np
import scipy
from scipy.special import softmax

from calibrate import TEMP, digest, require
import recall_model
import recall_trace as rt
import reranker as rr


VERSION = "R02"
CONFIG = {
    "seeds": [17, 29, 43],
    "learning_rates": [0.001, 0.003, 0.01],
    "ce_weights": [0.02, 0.08],
    "epochs": 40,
    "patience": 6,
    "weight_decay": 0.01,
    "residual_penalty": 0.002,
    "batch_blocks": 32,
}


def block_indices(rows):
    """Return reached-row index arrays, preserving task and block order."""
    tasks = np.unique(rows["task"])
    require(len(rows) and np.array_equal(tasks, np.arange(tasks.min(), tasks.max() + 1)),
            "expected contiguous V4 task groups")
    result = []
    pos = 0
    while pos < len(rows):
        require(int(rows[pos]["step"]) == 0, "block does not start at step zero")
        accepted = int(rows[pos]["accepted"])
        width = int(rows[pos]["width"])
        count = min(width, accepted + 1)
        stop = pos + count
        require(stop <= len(rows), "truncated block")
        block = rows[pos:stop]
        require(np.array_equal(block["step"], np.arange(count)), "non-contiguous block")
        require(np.all(block["task"] == rows[pos]["task"]), "mixed task block")
        result.append(np.arange(pos, stop, dtype=np.int64))
        pos = stop
    return result


def _block_expected(p, q, indices):
    survival = 1.0
    value = 0.0
    overlaps = []
    for index in indices:
        overlap = float(np.minimum(p[index], q[index]).sum())
        overlap = max(0.0, min(1.0, overlap))
        overlaps.append(overlap)
        value += survival * overlap
        survival *= overlap
    return value, overlaps


def sequence_metrics(rows, q, blocks):
    values = []
    overlaps = []
    first = []
    for indices in blocks:
        value, current = _block_expected(rows["p"], q, indices)
        values.append(value)
        overlaps.extend(current)
        first.append(current[0])
    return dict(blocks=len(values), expected=float(np.mean(values)),
                overlap=float(np.mean(overlaps)), first_overlap=float(np.mean(first)),
                delivered_proxy=float(1.0 + np.mean(values)))


def split(rows):
    blocks = block_indices(rows)
    train = [b for b in blocks if int(rows[b[0]]["task"]) < 4]
    dev = [b for b in blocks if int(rows[b[0]]["task"]) >= 4]
    require(train and dev and all(int(rows[b[0]]["task"]) < 4 for b in train),
            "invalid train split")
    require(all(int(rows[b[0]]["task"]) >= 4 for b in dev), "invalid dev split")
    return train, dev


def _torch_fit(rows, blocks, seed, lr, ce_weight):
    import torch

    torch.set_num_threads(2)
    torch.manual_seed(seed)
    torch.use_deterministic_algorithms(True)
    x = torch.as_tensor(rr.inputs(rows).copy())
    scores = torch.as_tensor(rows["score"].copy())
    target = torch.as_tensor(rows["p"].copy())
    model = torch.nn.Sequential(
        torch.nn.Linear(rr.FEATURES, rr.HIDDEN), torch.nn.Tanh(),
        torch.nn.Linear(rr.HIDDEN, 1, bias=False))
    torch.nn.init.zeros_(model[-1].weight)
    optimizer = torch.optim.AdamW(model.parameters(), lr=lr,
                                  weight_decay=CONFIG["weight_decay"])
    rng = np.random.default_rng(seed)
    best_score = -np.inf
    best_epoch = 0
    best_encoded = rr.encode(np.zeros(rr.PARAMS, dtype=np.float32), version=VERSION)
    curve = []
    base_q = torch.softmax(scores / TEMP, dim=1)
    for epoch in range(1, CONFIG["epochs"] + 1):
        order = rng.permutation(len(blocks))
        train_loss = 0.0
        for start in range(0, len(order), CONFIG["batch_blocks"]):
            chosen = [blocks[i] for i in order[start:start + CONFIG["batch_blocks"]]]
            optimizer.zero_grad(set_to_none=True)
            residual = 1.5 * torch.tanh(model(x).squeeze(-1) / 1.5)
            q = torch.softmax((scores + residual) / TEMP, dim=1)
            terms = []
            ce_terms = []
            for block in chosen:
                survival = torch.ones((), dtype=q.dtype)
                expected = torch.zeros((), dtype=q.dtype)
                for index in block.tolist():
                    overlap = torch.minimum(target[index], q[index]).sum()
                    expected = expected + survival * overlap
                    survival = survival * overlap
                    ce_terms.append(-(target[index] * torch.log(q[index].clamp_min(1e-8))).sum())
                terms.append(expected)
            selected = np.concatenate(chosen)
            loss = (-torch.stack(terms).mean() + ce_weight * torch.stack(ce_terms).mean()
                    + CONFIG["residual_penalty"] * residual[selected].square().mean()
                    + 0.002 * (q[selected] - base_q[selected]).square().mean())
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            train_loss += float(loss.detach()) * len(chosen) / len(blocks)
        with torch.no_grad():
            residual = 1.5 * torch.tanh(model(x).squeeze(-1) / 1.5)
            q_np = torch.softmax((scores + residual) / TEMP, dim=1).cpu().numpy()
        encoded = rr.encode(np.concatenate([v.detach().cpu().numpy().reshape(-1)
                                             for v in model.parameters()]), version=VERSION)
        metric = sequence_metrics(rows, q_np, blocks)
        curve.append(dict(epoch=epoch, train_loss=train_loss, **metric))
        score = metric["expected"] + 0.2 * metric["overlap"]
        if score > best_score:
            best_score = score
            best_epoch = epoch
            best_encoded = encoded
        if epoch - best_epoch >= CONFIG["patience"]:
            break
    return dict(seed=seed, lr=lr, ce_weight=ce_weight, selected_epoch=best_epoch,
                selection_score=best_score, encoded=best_encoded, curve=curve)


def evaluate(rows, blocks, encoded):
    weights = rr.decode(encoded, version=VERSION)
    scores = rr.predict(rr.inputs(rows), rows["score"], weights)
    return sequence_metrics(rows, softmax(scores / TEMP, axis=1), blocks)


def train(source, rows_path, w01, output, evidence):
    require(digest(source) == rr.BASE, "source is not the pinned Code v2 GGUF")
    require(digest(rt.FIXTURE) == rt.FIXTURE_HASH, "unreviewed W01 fixture list")
    require(digest(w01) == "4f2bd3ea5f885dcc31ee710328ed816ccd76bccc3116a30a141d9e3cd613f1a6",
            "unexpected W01 model")
    require(not output.exists() and not output.with_suffix(".json").exists(),
            "choose an unused output")
    rows = rt.read(rows_path)
    train_blocks, dev_blocks = split(rows)
    train_rows = rows[np.concatenate(train_blocks)]
    dev_rows = rows[np.concatenate(dev_blocks)]
    candidates = []
    for ce in CONFIG["ce_weights"]:
        for lr in CONFIG["learning_rates"]:
            for seed in CONFIG["seeds"]:
                fit = _torch_fit(train_rows, block_indices(train_rows), seed, lr, ce)
                fit["train"] = evaluate(train_rows, block_indices(train_rows), fit["encoded"])
                fit["dev"] = evaluate(dev_rows, block_indices(dev_rows), fit["encoded"])
                candidates.append(fit)
    base_train = sequence_metrics(train_rows, softmax(train_rows["score"] / TEMP, axis=1),
                                   block_indices(train_rows))
    base_dev = sequence_metrics(dev_rows, softmax(dev_rows["score"] / TEMP, axis=1),
                                block_indices(dev_rows))
    # Select only a dev-improving candidate with a bounded first-position drop.
    eligible = [c for c in candidates if c["dev"]["expected"] > base_dev["expected"] + 1e-4 and
                c["dev"]["first_overlap"] >= base_dev["first_overlap"] - 0.01]
    require(eligible, "no dev-improving sequence candidate")
    selected_index = max(range(len(candidates)),
                         key=lambda i: (candidates[i] in eligible,
                                        candidates[i]["dev"]["expected"],
                                        candidates[i]["dev"]["overlap"]))
    selected = candidates[selected_index]
    output_sha = recall_model.export(source, output, selected["encoded"])
    card = dict(version="W01+R02-sequence-v1", base_sha256=rr.BASE,
                w01_sha256=digest(w01), output_sha256=output_sha,
                source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k",
                license_metadata="Apache-2.0", fixtures=rt.FIXTURE_HASH,
                trace_sha256=digest(rows_path), train_tasks=[0, 1, 2, 3],
                dev_tasks=[4, 5, 6, 7], config=CONFIG, selected_index=selected_index,
                baseline=dict(train=base_train, dev=base_dev), selected=selected,
                candidates=candidates, frozen_utc=datetime.now(timezone.utc).isoformat(),
                python=platform.python_version(), numpy=np.__version__, scipy_version=scipy.__version__,
                code_sha256={p.name: digest(p) for p in map(Path, (__file__, rt.__file__, rr.__file__, recall_model.__file__))})
    card_path = output.with_suffix(".json")
    card_path.write_text(json.dumps(card, indent=2, allow_nan=False), encoding="utf8")
    evidence.mkdir(parents=True, exist_ok=True)
    evidence.joinpath("train-report.json").write_text(
        json.dumps({"model_card": str(card_path), "output_sha256": output_sha,
                    "baseline": card["baseline"], "selected_index": selected_index,
                    "train_tasks": card["train_tasks"], "dev_tasks": card["dev_tasks"]},
                   indent=2, allow_nan=False), encoding="utf8")
    print(json.dumps({"output_sha256": output_sha, "selected_index": selected_index,
                      "baseline": card["baseline"], "selected_dev": selected["dev"]}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("rows_path", type=Path)
    parser.add_argument("w01", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("evidence", type=Path)
    train(**vars(parser.parse_args()))
