"""Fit independent next-step correction weights to the local target's verified HC states."""
from __future__ import annotations

import argparse
from pathlib import Path
import tempfile
import time
import math
import json

import numpy as np
import torch

from check_state import check_model
from dataset import base
from fit_v4 import save_pt, set_seed
from state_adapter import Adapter, RANKS, encode, decode, loss, similarity
from state_data import (samples, verified_exe, read, load, digest, paired, DIM, validate_receipt, ROOT,
                        causal_receipt, CAPTURE_WIDTH)


def source_hashes():
    files = ("fit_state.py", "state_data.py", "state_adapter.py", "check_state.py", "state_adapter.hpp",
             "state_contest.cpp", "state_teacher.cpp")
    return {n: digest(Path(__file__).with_name(n)) for n in files}


def verify_capture(args):
    card = load(args.data / "receipt.json")
    proof = load(args.smoke / "receipt.json")
    causal_receipt(proof)
    if (card["format"] != "MCA-V4-MTP-PAIRS-02" or card["operation"] != "collect"
            or card["capture_width"] != CAPTURE_WIDTH
            or card["target"] != validate_receipt(ROOT / "verified-target.json")
            or card["manifest"] != digest(args.manifest)
            or card["code"] != digest(Path(__file__).with_name("state_data.py"))
            or card["smoke_receipt"] != digest(args.smoke / "receipt.json")
            or card["build"] != digest(args.teacher)
            or proof["smoke"]["future_invariance"] != "PASS"
            or any(card[k] != proof[k] for k in ("target", "manifest", "build", "code"))):
        raise ValueError("capture provenance")
    verified_exe(args.teacher, "state_teacher")
    verified_exe(args.build, "state_contest")
    return card


def prepare(args, card, device):
    seen = set()
    splits = {}
    for split in ("dev", "train"):
        tasks = samples(args.manifest, split)
        n = sum(len(item.tokens)-1 for item in tasks)
        # Allocate the final storage directly, then load one small task at a time.
        data = torch.empty((n, 3, DIM), dtype=torch.float16, device=device)
        offsets, offset = [], 0
        for start in range(0, len(tasks), 16):
            name = f"{split}-{start//16:02d}"
            seen.add(name)
            dest = args.data / name
            entry = card["runs"][name]
            batch = tasks[start:start+16]
            if (entry != load(dest / "capture.json") or entry["tasks"] != [r.freeze() for r in batch]
                    or entry["width"] != CAPTURE_WIDTH
                    or set(entry["files"]) != {"prompt.bin", "states.bin", "run.out", "run.err"}
                    or any(digest(dest / path) != fingerprint for path, fingerprint in entry["files"].items())):
                raise ValueError("changed trace")
            rows = read(dest / "states.bin", batch, CAPTURE_WIDTH)
            for sample, (first, states) in zip(batch, rows, strict=True):
                end = offset + len(states)
                view = data[offset:end]
                view[:, 0].copy_(torch.from_numpy(states["pred"].copy()))
                view[:, 2].copy_(torch.from_numpy(states["actual"].copy()))
                view[0, 1].copy_(torch.from_numpy(first.copy()))
                view[1:, 1].copy_(view[:-1, 2])
                offsets.append((sample.name, offset, end))
                offset = end
        if offset != n or not n:
            raise ValueError("nonmatching sequence bounds")
        print("ready", split, len(offsets), n, flush=True)
        splits[split] = (data, offsets)
    if seen != set(card["runs"]):
        raise ValueError("unexpected task block")
    return splits


@torch.no_grad()
def evaluate(model, split):
    rows, offsets = split
    scores = []
    model.eval()
    for name, a, b in offsets:
        x, prev, y = rows[a:b].float().unbind(1)
        corrected = model(x, prev)
        def evaluate_state(value):
            sim = similarity(value, y)
            return dict(score=float(sim.mean()), channels=sim.mean(0).tolist())
        scores.append(dict(task=name, transitions=b-a, corrected=evaluate_state(corrected),
                           input=evaluate_state(x), previous=evaluate_state(prev)))
    report = {name: float(np.mean([r[name]["score"] for r in scores]))
              for name in ("input", "corrected", "previous")}
    if not all(math.isfinite(v) for v in report.values()):
        raise ValueError("nonfinite dev score")
    return dict(summary=report, tasks=scores)


def step_epoch(model, data, optimizer, cfg):
    model.train()
    # Randomize whole rows only, retaining their own causal predecessor.
    order = torch.randperm(len(data), device=data.device)
    total = torch.zeros((), device=data.device)
    for index in order.split(cfg["batch"]):
        optimizer.zero_grad(set_to_none=True)
        x, prev, y = data.index_select(0, index).float().unbind(1)
        if cfg["noise"]:
            ratio = torch.rand(len(x), 1, device=x.device) * cfg["noise"]
            prev = torch.lerp(prev, torch.randn_like(prev)*prev.square().mean(1, keepdim=True).sqrt(), ratio)
        error = loss(model, x, prev, y)
        error.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), 1., error_if_nonfinite=True)
        optimizer.step()
        total += error.detach() * len(index)
    return float(total / len(data))


def train(args, split, rank, identity, seed):
    start = time.perf_counter()
    cfg = dict(seed=seed, rank=rank, epochs=26, batch=256, noise=.16,
               coordinate_lr=.014, low_rank_lr=.0011, weight_decay=.018, num_threads=2,
               select="mean of per-task per-channel cosine on dev", early_after=9, patience=4)
    set_seed(seed, cfg)
    out = args.out / f"r{rank}-{seed}"
    out.mkdir(exist_ok=False)
    model = Adapter(rank).cuda()
    initial = base.mm.initial_state_summary(model)
    info = dict(format="MCA-STATE-TRAIN-01", **identity, configuration=cfg, initial=initial,
                initialization="identity coordinate transform, random low-rank terms, no parent",
                gpu=torch.cuda.get_device_name(0), cuda=torch.version.cuda, torch=str(torch.__version__),
                utc=paired.utc_now(), target_dependency="built-in Qwen4 MTP at runtime",
                competitor_weights=False, competitor_trajectories=False, holdout_used=False)
    paired.write_new_json(out / "init.json", info)
    groups = [{"params": [model.mix, model.bias], "lr": cfg["coordinate_lr"]}]
    if rank:
        groups.append({"params": [model.down.weight, model.up.weight], "lr": cfg["low_rank_lr"]})
    optimizer = torch.optim.AdamW(groups, weight_decay=cfg["weight_decay"], fused=True)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=cfg["epochs"], eta_min=.00005)
    best, epoch_selected = -math.inf, 0
    for epoch in range(1, cfg["epochs"]+1):
        cost = step_epoch(model, split["train"][0], optimizer, cfg)
        report = evaluate(model, split["dev"])
        score = report["summary"]["corrected"]
        if score > best:
            best, epoch_selected = score, epoch
            save_pt(out / "best.pt", dict(format="MCA-STATE-INDEPENDENT-01", epoch=epoch, rank=rank,
                    state=base.raw_training_state(model), source=digest(out / "init.json")))
        row = dict(epoch=epoch, best=best, selected=epoch_selected, dev=report["summary"], cost=cost,
                   elapsed=time.perf_counter()-start, cuda_peak=torch.cuda.max_memory_allocated())
        with (out / "train.jsonl").open("a", encoding="utf8") as f:
            f.write(json.dumps(row, allow_nan=False)+"\n")
        print(rank, epoch, report["summary"], "best", round(best, 6), "seconds", round(row["elapsed"], 1), flush=True)
        scheduler.step()
        if epoch >= cfg["early_after"] and epoch-epoch_selected >= cfg["patience"]:
            break
    save_pt(out / "last.pt", dict(epoch=epoch, rank=rank, state=base.raw_training_state(model),
            optimizer=optimizer.state_dict(), scheduler=scheduler.state_dict(), rng=base.capture_rng(True)))
    best_pt = torch.load(out / "best.pt", map_location="cpu", weights_only=True)
    if best_pt["epoch"] != epoch_selected or best_pt["source"] != digest(out / "init.json"):
        raise ValueError("invalid best checkpoint")
    adapter = Adapter(rank)
    adapter.load_state_dict(best_pt["state"], strict=True)
    blob = encode(adapter)
    (out / "adapter.bin").write_bytes(blob)
    dev = evaluate(decode(blob).cuda(), split["dev"])
    if abs(dev["summary"]["corrected"]-best) > 1e-5:
        raise ValueError("state drift")
    exe = verified_exe(args.build, "state_contest")
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        parity = check_model(adapter, exe, Path(tmp))
    paired.write_new_json(out / "dev.json", dev)
    if identity["code"] != source_hashes():
        raise ValueError("code drift")
    summary = dict(format="MCA-STATE-COMPLETE-01", rank=rank, seed=seed, selection=epoch_selected,
                   dev=dev["summary"], parity=parity, artifacts={p.name:digest(p) for p in out.iterdir() if p.is_file()})
    paired.write_new_json(out / "training.json", summary)
    return summary


def fit(args):
    card = verify_capture(args)
    args.out.mkdir(exist_ok=False, parents=True)
    identity = dict(manifest=digest(args.manifest), capture=digest(args.data / "receipt.json"),
                    teacher=digest(args.teacher), contest=digest(args.build), code=source_hashes())
    paired.write_new_json(args.out / "plan.json", dict(**identity, ranks=args.ranks, seed=args.seed))
    split = prepare(args, card, "cuda")
    reports = [train(args, split, rank, identity, args.seed) for rank in args.ranks]
    if card != verify_capture(args) or source_hashes() != identity["code"]:
        raise ValueError("input drift")
    paired.write_new_json(args.out / "result.json", dict(format="MCA-STATE-RESULT-01", candidates=reports,
                          scope="Teacher-forced next state only. Confirm using online decoding."))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("manifest", "data", "smoke", "teacher", "build", "out"):
        p.add_argument("--"+name, type=Path, required=True)
    p.add_argument("--ranks", type=int, nargs="+", choices=RANKS, default=[0, 64, 192])
    p.add_argument("--seed", type=int, choices=[4517, 4518, 4519], default=4517)
    fit(p.parse_args())
