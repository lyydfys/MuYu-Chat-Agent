"""Conditional replay of block verification (arXiv:2403.10444), with no changes to MCA sampling."""
import argparse
from pathlib import Path

import numpy as np

from radix_model import RUNS, digest, read_json, save_json
from build_cache import cached
from draft_renewal import evaluate, oracle_steps
from benchmark_v3_paired import bootstrap_ci


def conditional_survival(p, q, valid):
    """Compute conditional continuation given that the final target text is observed.

    For a prefix reached by block verification the remaining target mass
    is scaled by r. On observing x, min(r*p(x),q(x)) is passed on and the
    positive remainder is emitted as a correction. The next r is this
    matched mass divided by q(x). A zero q makes later positions unreachable.
    This is an analysis identity only. Never feed the trace into a sampler.
    """
    p = np.asarray(p, dtype=np.float64)
    q = np.asarray(q, dtype=np.float64)
    valid = np.asarray(valid, dtype=bool)
    if (p.shape != q.shape or q.shape != valid.shape or p.ndim != 2
            or not np.isfinite(p).all() or not np.isfinite(q).all()
            or np.any((p[valid] <= 0) | (p[valid] > 1.000001))
            or np.any((q < 0) | (q > 1.000001)) or (valid[:, 1:] & ~valid[:, :-1]).any()):
        raise ValueError("invalid conditional prefix probabilities")
    scaled = np.ones(len(p))
    classic, block = np.zeros_like(p), np.zeros_like(p)
    for j in range(p.shape[1]):
        px = np.where(valid[:, j], p[:, j], 1.)
        qx = np.where(valid[:, j], q[:, j], 0.)
        classic[:, j] = np.minimum(px, qx) / px
        matched = np.minimum(scaled * px, qx)
        block[:, j] = matched / (scaled * px)
        scaled = np.divide(matched, qx, out=np.ones_like(scaled), where=qx > 0.)
    return classic, block


def row(name, data, reference):
    valid = data["valid"].numpy()
    observed = data["candidates"] == data["observed"].unsqueeze(-1)
    p = data["truth"].double().numpy()
    q = (data["base_q"] * observed).sum(-1).double().numpy()
    n = len(q)
    classic, block = conditional_survival(p, q, valid)
    baseline = n / evaluate(classic).cost
    if abs(baseline-reference) > 2.e-6:
        raise ValueError(f"base did not match {name} {baseline} {reference}")
    result = n / evaluate(block).cost
    oracle = n / oracle_steps((q > 0) & valid)
    if max(baseline, result) > oracle + 1.e-6:
        raise ValueError("exceeded fixed support upper bound")
    return dict(name=name, origins=n, token=baseline, block=result, perfect_path_bound=oracle,
                ratio=result/baseline, saved_steps=n/baseline - n/result)


def run(folder, output):
    import torch
    torch.set_num_threads(2)
    meta = read_json(folder / "manifest.json")
    rows = [dict(**row(name, d, ref["delivery"]), family=ref["family"])
            for (name, d), ref in zip(cached(folder, "dev"), meta["dev"], strict=True)]
    results = {}
    for family in ["all"] + sorted({r["family"] for r in rows}):
        part = [r for r in rows if family == "all" or r["family"] == family]
        metrics = {k: float(np.mean([v[k] for v in part])) for k in ("token", "block", "perfect_path_bound")}
        gain = [v["ratio"] - 1 for v in part]
        metrics.update(count=len(part), mean_relative_gain=float(np.mean(gain)), ci=bootstrap_ci(gain))
        print(family, metrics["token"], metrics["block"], metrics["mean_relative_gain"], metrics["ci"]["ci95"])
        results[family] = metrics
    save_json(output, dict(rows=rows, results=results, cache=digest(folder / "manifest.json"),
                           code=digest(Path(__file__)), candidate=meta["model"], width=meta["width"],
                           scope="fixed teacher continuation, per-task means, no CPU sampling or Android timing"))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--cache", type=Path, default=RUNS / "aligned01")
    p.add_argument("--out", type=Path, default=RUNS / "block-replay.json")
    args = p.parse_args()
    run(args.cache, args.out)
