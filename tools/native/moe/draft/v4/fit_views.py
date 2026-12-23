"""Fit one shared recurrent draft from two views of the same Qwen4 continuations."""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
import random
import time

import numpy as np
import torch

from dataset import HERE, base, hashes, read_json
from fit_v4 import save_pt, set_seed
from make_config import recipe
from objective import loss
from paired_views import CalibratedEncoder, MODES, VIEWS, calibration, fold, paired_corpora, score, train_row
from pair_data import digest


def source_hashes():
    return {**hashes(), **{name: digest(HERE / name) for name in ("paired_views.py", "fit_views.py")}}


def config(view, seed):
    cfg = recipe("rank")
    if view not in VIEWS or seed not in cfg["seeds"]:
        raise ValueError("unknown recipe")
    cfg["features"] = {m: recipe("rank", m)["features"] for m in MODES}
    cfg["selection"] = {"metric": "top64 delivery averaged over dev tasks",
                        "joint": "one epoch per deployment view, both reported"}
    cfg.update(recipe="shared_views", seed=seed, view=view, mix_probability=.35,
               paired_alignment=.24, math_mode="FP32, TF32 disabled")
    return cfg


def step(model, corpora, stats, optimizer, cfg, epoch, draw):
    a, b = corpora.values()
    n = len(a.splits["train"])
    order = list(range(n))
    random.shuffle(order)
    total = torch.zeros(2, device="cuda")
    seen = 0
    model.train()
    for i, idx in enumerate(order):
        left = a.example(a.splits["train"][idx], "cuda")
        right = torch.as_tensor(np.array(b.splits["train"][idx].features, copy=True, order="C"), device="cuda")
        mask = torch.rand(len(right), generator=draw, device="cuda") < cfg["mix_probability"]
        optimizer.zero_grad(set_to_none=True)
        item, match = train_row(model, left, right, stats, cfg["view"], mask)
        objective = loss(model, item, cfg["loss"], epoch, (i+1)/n)
        error = objective + match * cfg["paired_alignment"]
        error.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), cfg["train"]["gradient_clip"], error_if_nonfinite=True)
        optimizer.step()
        total[0] += error.detach()
        total[1] += mask.sum()
        seen += len(right)
    cost, mixed = total.tolist()
    if not math.isfinite(cost) or seen != a.doc["splits"]["train"]["tokens"]:
        raise ValueError("invalid objective or sample count")
    fraction = mixed/seen if cfg["view"] == "paired" else float(cfg["view"] == "mix")
    return cost/n, fraction


def train(corpora, args, seed):
    cfg = config(args.view, seed)
    tr = cfg["train"]
    set_seed(seed, tr)
    draw = torch.Generator(device="cuda").manual_seed(seed+32768)
    folder = args.out / f"{args.view}-{seed}"
    folder.mkdir(exist_ok=False, parents=True)
    ids = corpora["stream_mean"].ids
    shape = base.mm.model_config(cfg, len(ids))
    net = CalibratedEncoder(**shape).cuda()
    identity = source_hashes()
    doc = dict(format="MCA-V4-TWO-VIEW-01", recipe=cfg, shape=shape, seed=seed,
               initialization=base.mm.INITIALIZATION_TEXT, initial=base.mm.initial_state_summary(net),
               parent_checkpoint=None, competitor_weights_used=False, competitor_trajectories_used=False,
               blind_used=False, holdout_used=False, gpu=torch.cuda.get_device_name(0), torch=str(torch.__version__),
               cuda=torch.version.cuda, sources=identity, vocab=base.mm.vocab_digest(ids),
               pair_sha256=digest(args.manifests / "paired.json"), utc=base.utcnow(),
               manifests={m: c.digest for m, c in corpora.items()}, command=base.command_line())
    init = base.write_json_new(folder / "init.json", doc)
    stats = {m: calibration(c, net) for m, c in corpora.items()}
    modes = MODES if args.view == "paired" else [MODES[int(args.view == "mix")]]
    dev = {m: [corpora[m].example(t, "cuda") for t in corpora[m].splits["dev"]] for m in modes}
    opt = torch.optim.AdamW(net.parameters(), lr=tr["lr"], fused=tr["fused"], weight_decay=tr["weight_decay"])
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(
        opt, T_max=tr["epochs"], eta_min=tr["lr"] * tr["eta_min_ratio"])
    start = time.perf_counter()
    best = {m: dict(score=-1, epoch=0) for m in modes}
    for epoch in range(1, tr["epochs"] + 1):
        cost, fraction = step(net, corpora, stats, opt, cfg, epoch, draw)
        metrics = {}
        for m in modes:
            summary = score(net, dev[m], stats[m])["summary"]
            value = summary["delivery"]
            if not math.isfinite(value):
                raise ValueError("invalid dev delivery")
            metrics[m] = dict(delivery=value, first=summary["first_survival"])
            if value > best[m]["score"]:
                payload = fold(net, shape, ids, stats, m, epoch, seed)
                payload["init"] = init
                sha = save_pt(folder / (m + ".pt"), payload)
                best[m] = dict(score=value, epoch=epoch, sha256=sha)
                del payload
        elapsed = time.perf_counter()-start
        row = dict(epoch=epoch, loss=cost, fraction=fraction, dev=metrics, best=best,
                   elapsed=elapsed, peak_cuda_bytes=torch.cuda.max_memory_allocated())
        with (folder / "train.jsonl").open("a", encoding="utf-8") as log:
            log.write(json.dumps(row, allow_nan=False) + "\n")
        print(seed, epoch, metrics, round(elapsed, 2), flush=True)
        schedule.step()
        early = cfg["early_stopping"]
        if epoch >= early["min_epoch"] and all(epoch-r["epoch"] >= early["patience"] for r in best.values()):
            break
    save_pt(folder / "last.pt", dict(epoch=epoch, init=init, parameters=base.raw_training_state(net),
            calibration={k: tuple(x.cpu() for x in v) for k, v in stats.items()},
            optimizer=opt.state_dict(), scheduler=schedule.state_dict(), rng=base.capture_rng(True),
            view_rng=draw.get_state()))
    del net, opt, schedule
    for m in modes:
        path = folder / (m + ".pt")
        model, state, vocab = base.mm.load_best(path)
        if (digest(path) != best[m]["sha256"] or state["init"] != init or state["seed"] != seed
                or state["feature_source"] != m or state["epoch"] != best[m]["epoch"]
                or not np.array_equal(ids, vocab)):
            raise ValueError("mismatched folded weights")
        report = score(model.cuda(), dev[m])
        if abs(best[m]["score"] - report["summary"]["delivery"]) > .01:
            raise ValueError("excessive calibration folding drift")
        base.write_json_new(folder / (m + ".json"), report)
        del model, state
    if source_hashes() != identity or any(digest(args.manifests / (m+".json")) != c.digest
                                          for m, c in corpora.items()):
        raise ValueError("training sources changed")
    artifacts = {p.name: digest(p) for p in sorted(folder.iterdir()) if p.is_file()}
    base.write_json_new(folder / "training.json", dict(format="MCA-V4-TWO-VIEW-COMPLETE-01",
                         init=init, selected=best, artifacts=artifacts, epochs=epoch, utc=base.utcnow()))
    print("complete", folder, best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--manifests", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--view", choices=VIEWS, default="paired")
    p.add_argument("--seeds", type=int, nargs="+", default=[4101, 4102, 4103])
    args = p.parse_args()
    if len(set(args.seeds)) != len(args.seeds):
        p.error("duplicate seed")
    torch.set_num_threads(2)
    datasets = paired_corpora(args.manifests)
    for s in args.seeds:
        train(datasets, args, s)
