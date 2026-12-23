"""Train a rank-32 correction to W01's gated predecessor before selection.

Offline screening only. Fit four training tasks, choose by macro dev overlap,
save the quantized factors before inspecting independent holdout rows.
"""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax
from calibrate import TEMP, digest, require
import recall_trace as trace
import selector


def prepare(rows, source):
    trace.verify_weights(rows, source)
    weight = selector.table(source, 90864864)
    next_vectors = selector.decode(weight[rows["global"].astype(int)])
    return rows["condition"].copy(), next_vectors, trace.pool_mass(rows)


def scores(rows, inputs, left, right):
    condition, vectors, _ = inputs
    extra = condition @ left @ right
    return rows["conditional"] + np.einsum("ij,ikj->ik", extra, vectors)


def measure(rows, logits, targets):
    require(np.isfinite(logits).all(), "nonfinite scores")
    order = np.lexsort((rows["global"], -logits), axis=1)[:, :16]
    probs = softmax(np.take_along_axis(logits, order, axis=1) / TEMP, axis=1)
    mass = np.take_along_axis(targets, order, axis=1)
    overlap = np.minimum(mass, probs).sum(axis=1)
    by_task = [float(overlap[rows["task"] == i].mean()) for i in np.unique(rows["task"])]
    return dict(rows=len(rows), coverage=float(mass.sum(axis=1).mean()),
                macro=float(np.mean(by_task)), tasks=by_task)


def fit(rows, inputs, seed):
    x, vectors, p = inputs
    train = rows["task"] < 4
    require(set(rows["task"]) == set(range(8)), "wrong train/dev split")
    rng = np.random.default_rng(seed)
    left = rng.standard_normal((256, 32), dtype=np.float32) / 16
    right = np.zeros((32, 256), dtype=np.float32)
    m = [np.zeros_like(a) for a in (left, right)]
    v = [np.zeros_like(a) for a in (left, right)]
    # Balance four families, emphasize the first two positions. Labels outside
    # the pool remain missing mass, never assign them to an in-pool token.
    weights = np.array([1 / (4 * np.sum(rows["task"] == t)) for t in rows["task"]], dtype="f4")
    weights *= train * (1 + .5 * (rows["step"] < 2))
    best = None
    curve = []
    for step in range(41):
        lq, rq = [a.astype("<f2").astype("f4") for a in (left, right)]
        logits = scores(rows, inputs, lq, rq)
        dev = measure(rows[~train], logits[~train], p[~train])
        curve.append(dev["macro"])
        if best is None or dev["macro"] > best[0]["macro"]:
            best = dev, step, lq, rq
        q = softmax(logits / TEMP, axis=1)
        # TV subgradient plus target-mass weighted cross entropy.
        sign = np.sign(q - p)
        grad = .5 * q * (sign - (q * sign).sum(1, keepdims=True))
        grad += .1 * (q * p.sum(1, keepdims=True) - p)
        dc = np.einsum("ik,ikj->ij", grad * (weights / TEMP)[:, None], vectors)
        dl = x.T @ (dc @ rq.T)
        dr = (x @ lq).T @ dc
        for i, (a, g) in enumerate(((left, dl), (right, dr))):
            m[i] = .9 * m[i] + .1 * g
            v[i] = .999 * v[i] + .001 * g * g
            a -= .003 * (m[i] / (1 - .9**(step + 1))) / (np.sqrt(v[i] / (1 - .999**(step + 1))) + 1e-8)
    return best, curve


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for key in ("source", "rows", "factors", "report"):
        ap.add_argument(key, type=Path)
    ap.add_argument("--holdout", type=Path, help="frozen training report, required for holdout")
    args = ap.parse_args()
    require(not args.report.exists(), "report exists")
    require(digest(trace.FIXTURE) == trace.FIXTURE_HASH, "wrong task set")
    rows = trace.read(args.rows)
    inputs = prepare(rows, args.source)
    info = dict(rows_sha=digest(args.rows), source_sha=digest(args.source),
                code_sha=digest(Path(__file__)), fixture_sha=trace.FIXTURE_HASH)
    if args.holdout:
        card = json.loads(args.holdout.read_text(encoding="utf8"))
        require(set(rows["task"]) == set(trace.SPLITS["holdout"]) and
                card["factors_sha"] == digest(args.factors) and
                all(card[k] == info[k] for k in ("code_sha", "source_sha", "fixture_sha")),
                "holdout mismatch")
        with np.load(args.factors, allow_pickle=False) as data:
            left, right = data["left"].astype("f4"), data["right"].astype("f4")
        info.update(baseline=measure(rows, rows["conditional"], inputs[2]),
                    adjusted=measure(rows, scores(rows, inputs, left, right), inputs[2]))
    else:
        (best, step, left, right), curve = fit(rows, inputs, 42)
        with args.factors.open("xb") as stream:
            np.savez(stream, left=left.astype("<f2"), right=right.astype("<f2"))
        info.update(factors_sha=digest(args.factors), dev=best, epoch=step, baseline=curve[0], curve=curve)
    with args.report.open("x", encoding="utf8") as stream:
        json.dump(info, stream, indent=2, allow_nan=False)
    print({k:v for k,v in info.items() if k in ("dev","epoch","baseline","adjusted")})


if __name__ == "__main__":
    main()
