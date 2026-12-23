"""Where the first V4 proposal fails on independent bilingual questions."""
from __future__ import annotations

import argparse
from pathlib import Path
from statistics import mean

import numpy as np
import torch

from compare_features import validate_pair
from dataset import base, hashes
from diagnostics import row_stats, top_mass
from feature_panel import PANEL, MODES, SEEDS, verify_panel, paired, load, check_traces, digest
from prefix_objective import prepare, predict


def training_counts(manifest):
    """Count only sampled train continuations. Never index held-out output here."""
    doc = load(manifest)
    if doc["code"] != hashes() or doc["completed"] != 4:
        raise ValueError("training identity")
    counts = np.zeros(248320, dtype=np.int64)
    from state_data import tokens_by_task
    for e in doc["splits"]["train"]["waves"]:
        if (e["split"] != "train" or e["include"] != doc["audit"]["masks"][e["name"]+"/train"]["include"]
                or digest(Path(e["path"])) != e["sha256"]):
            raise ValueError("unexpected training wave")
        for i, seq in enumerate(tokens_by_task(e)):
            if i in e["include"]:
                np.add.at(counts, seq, 1)
    if int(counts.sum()) != doc["splits"]["train"]["tokens"]:
        raise ValueError("missing labels")
    return counts


def groups(tokens, counts):
    y = tokens[1:]
    n = len(y)
    if n < 1 or tokens.ndim != 1 or tokens.min() < 0 or tokens.max() >= len(counts):
        raise ValueError("invalid task")
    # Classification uses the known answer exclusively for reporting.
    # The corresponding predictor sees no label or bucket assignment.
    seen = np.tril(y[:, None] == tokens[:-1][None, :]).any(1)
    transition = np.tril((tokens[:-1, None] == tokens[None, :-1]) &
                         (y[:, None] == y[None, :]), k=-1).any(1)
    frequency = counts[y]
    return dict(all=np.ones(n, dtype=bool), unseen=frequency == 0,
                rare=(frequency > 0) & (frequency < 10), medium=(frequency >= 10) & (frequency < 100),
                common=frequency >= 100, repeated_transition=transition,
                repeated_word=seen & ~transition, new_word=~seen)


def slices(task, counts, item, q, copy):
    y = item.wanted[0]
    probs, ids = q[0].topk(64)
    covered = (ids == y[:, None]) & (probs > 0)
    ratio = ((probs * covered).sum(1) / item.observed[0]).clamp_max(1)
    metrics = torch.stack((covered[:, 0], covered[:, :16].any(1), covered.any(1),
                           ratio, 1-copy[0, :, -1], probs[:, 0]), 1).cpu().numpy()
    names = ("top1", "top16", "top64", "survival", "copy_mass", "confidence")
    result = {}
    for key, mask in groups(task.chosen, counts).items():
        result[key] = dict(count=int(mask.sum()), **dict(zip(names, metrics[mask].sum(0, dtype=np.float64).tolist())))
    return result


def summarize(rows):
    totals = {}
    for k in rows[0]["slices"]:
        sample = [r["slices"][k] for r in rows]
        n = sum(r["count"] for r in sample)
        totals[k] = dict(count=n, **{m: sum(r[m] for r in sample)/n if n else None
                                     for m in sample[0] if m != "count"})
    for partition in (("new_word", "repeated_word", "repeated_transition"), ("unseen","rare","medium","common")):
        if sum(totals[k]["count"] for k in partition) != totals["all"]["count"]:
            raise ValueError("incomplete or overlapping error classes")
    return totals


@torch.no_grad()
def run(args):
    torch.set_num_threads(2)
    proof = verify_panel(args.panel, args.host, args.mixed)
    trace = check_traces(args.panel, proof)
    if trace != load(args.panel / "traces.json"):
        raise ValueError("changed traces")
    seed = args.seed
    roots = [args.runs / f"{m}-{seed}" for m in MODES]
    init, *_ = validate_pair(*roots, args.manifests, seed)
    counts = training_counts(args.manifests / "stream_mean.json")
    models = {}
    for mode, folder in zip(MODES, roots, strict=True):
        path = folder / "best.pt"
        model, state, ids = base.mm.load_best(path)
        if state["feature_source"] != mode or state["seed"] != seed:
            raise ValueError("model source mismatch")
        model.to(args.device).eval()
        lookup = np.full(248320, -1, dtype=np.int32)
        lookup[ids] = np.arange(len(ids))
        tasks = base.read(args.panel / (mode+".bin"), "panel")
        rows = []
        for (family, _), task in zip(PANEL, tasks, strict=True):
            item = prepare(task, lookup, len(ids), args.device)
            _, copy, raw, *_ = predict(model, item)
            q = top_mass(raw, 64)
            rows.append(dict(family=family, task=task.task, delivery=row_stats(item, q)["delivery"],
                             slices=slices(task, counts, item, q, copy)))
            del raw, q, item, copy
        del model, state, tasks
        report = dict(checkpoint=digest(path), rows=rows, slices=summarize(rows),
                      delivery=mean(r["delivery"] for r in rows),
                      by_family={f:mean(r["delivery"] for r in rows if r["family"]==f)
                                 for f in sorted(set(f for f,_ in PANEL))})
        models[mode] = report
        print(mode, round(report["delivery"], 5), report["by_family"], flush=True)
        for k, record in report["slices"].items():
            print(k, record["count"], *(round(record[v], 4) if record[v] is not None else None
                  for v in ("top1", "top16", "top64", "survival", "copy_mass")), flush=True)
    a, b = models.values()
    difference = paired.bootstrap_ci([y["delivery"]-x["delivery"]
                                      for x, y in zip(a["rows"], b["rows"], strict=True)])
    paired.write_new_json(args.out, dict(format="MCA-V4-DIAG-RANK-01", seed=seed, initial=init, models=models,
                          panel=trace, contrast=difference, code=digest(Path(__file__)),
                          manifest=digest(args.manifests/"paired.json"),
                          scope="Exploratory, fixed bilingual target replay. No selection or phone speed inference."))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("host","mixed","panel","runs","manifests","out"):
        parser.add_argument("--"+name, type=Path, required=True)
    parser.add_argument("--device", default="cpu", choices=("cpu", "cuda"))
    parser.add_argument("--seed", type=int, choices=SEEDS, default=4101)
    run(parser.parse_args())
