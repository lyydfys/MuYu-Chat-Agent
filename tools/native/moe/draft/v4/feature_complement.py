"""Diagnose complementary predictions in two separately trained V4 branches.

The deployable gates may inspect the two proposal distributions only. A second
model is an offline diagnostic cost. Do not infer a phone acceleration from it.
"""
from __future__ import annotations

import argparse
from pathlib import Path
from statistics import mean

import torch
import numpy as np

from compare_features import validate_pair
from dataset import base, hashes
from diagnostics import top_mass
from feature_panel import SEEDS, MODES, digest, load, paired
from prefix_objective import prepare, predict
from draft_renewal import evaluate


def distributions(a, b):
    if a.shape != b.shape or a.ndim != 3:
        raise ValueError("predictions must use the same vocabulary and shape")
    x, y = a.amax(-1, keepdim=True), b.amax(-1, keepdim=True)
    yield "mean", a
    yield "mix", b
    yield "quarter", .75*a + .25*b
    yield "half", .5*(a+b)
    yield "confidence", torch.where(x >= y, a, b)
    yield "margin", torch.where(y > x + .15, b, a)
    yield "soft", torch.lerp(a, b, torch.sigmoid(5*(y-x)-1))


def contrast(a, b, labels):
    actual = labels.wanted[0]
    correct = [(q[0].argmax(-1) == actual) for q in (a, b)]
    result = dict(both=int((correct[0] & correct[1]).sum()), neither=int((~correct[0] & ~correct[1]).sum()),
                  only_mix=int((~correct[0] & correct[1]).sum()), only_mean=int((correct[0] & ~correct[1]).sum()))
    metrics = {}
    for key, q in distributions(a, b):
        capped = top_mass(q, 64)
        p = capped.gather(-1, labels.wanted[..., None]).squeeze(-1)
        survival = (p / labels.observed).clamp_max(1)*labels.valid
        metrics[key] = survival.shape[1] / evaluate(survival.T.cpu().numpy()).cost
    return dict(task=labels.name, count=len(actual), cases=result, top64=metrics)


def match(left, right):
    if ((left.task, left.split) != (right.task, right.split) or any(
            not np.array_equal(getattr(left, key), getattr(right, key)) for key in ("chosen", "ids", "probs"))):
        raise ValueError("unmatched teacher task or labels")


def tasks(root, mode):
    manifest = load(root / (mode + ".json"))
    if manifest["code"] != hashes():
        raise ValueError("code drift")
    for entry in manifest["splits"]["dev"]["waves"]:
        if not entry["include"]:
            continue
        base.verify_entry_files(entry)
        raw = base.read(entry["path"], entry["name"] + "_dev")
        base.check_tasks_against_entry(raw, entry)
        for i in entry["include"]:
            yield raw[i]


@torch.no_grad()
def compare(args, seed):
    dirs = [args.runs / f"{m}-{seed}" for m in MODES]
    validate_pair(*dirs, args.manifests, seed)
    models, rows = [], []
    for mode, folder in zip(MODES, dirs, strict=True):
        model, state, ids = base.mm.load_best(folder / "best.pt")
        if state.get("feature_source") != mode or state["seed"] != seed:
            raise ValueError("checkpoint drift")
        models.append(model.to(args.device).eval())
    mapping = np.full(248320, -1, dtype=np.int32)
    mapping[ids] = np.arange(len(ids))
    for pair in zip(*(tasks(args.manifests, m) for m in MODES), strict=True):
        match(*pair)
        items = [prepare(item, mapping, len(ids), args.device) for item in pair]
        q = [predict(model, item)[2] for model, item in zip(models, items, strict=True)]
        rows.append(contrast(*q, items[0]))
    return dict(seed=seed, tasks=rows, checkpoints=[digest(d / "best.pt") for d in dirs])


def run(args):
    torch.set_num_threads(2)
    reports = [compare(args, seed) for seed in args.seeds]
    summary = {}
    for name in reports[0]["tasks"][0]["top64"]:
        def values(key):
            return [mean(t["top64"][key] for t in unit) for unit in zip(*(r["tasks"] for r in reports), strict=True)]
        scores = values(name)
        delta = [b-a for b, a in zip(scores, values("mean"), strict=True)]
        summary[name] = dict(mean=mean(scores), versus_mean=paired.bootstrap_ci(delta))
        print(name, round(mean(scores), 6), summary[name]["versus_mean"]["ci95"])
    counts = {k: sum(row["cases"][k] for r in reports for row in r["tasks"])
              for k in reports[0]["tasks"][0]["cases"]}
    print("first-step top1 counts across seeds", counts)
    paired.write_new_json(args.out, dict(format="MCA-V4-COMPLEMENT-01", inputs=digest(args.manifests / "paired.json"),
        code=digest(Path(__file__)), summary=summary, cases=counts, raw=reports,
        note="Exploratory on dev. Gates use both predictions, with a second forward pass. No speed claim."))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for name in ("runs", "manifests", "out"):
        p.add_argument("--"+name, type=Path, required=True)
    p.add_argument("--device", choices=["cpu", "cuda"], default="cpu")
    p.add_argument("--seeds", type=int, nargs="+", default=SEEDS)
    run(p.parse_args())
