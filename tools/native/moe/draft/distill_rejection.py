"""Distill an R02 residual from reached proposals on the reviewed CPU fixtures."""
import argparse
import json
from pathlib import Path
import platform

import numpy as np
import scipy
from scipy.special import log_softmax, softmax

from calibrate import TEMP, digest, require
import rejection_trace as trace
import reranker as rr

PLAN = Path(__file__).resolve().parents[4] / "docs/proposals/qwen4-mobile-inference/data-plan.csv"
VERSION = "R02"
SPLITS = ("train", "dev")
CONFIG = dict(seeds=[17, 29, 43], first_weights=[1., 1.5], weight_decay=.0001, clip=1.,
              learning_rates=[.001, .01], epochs=20, batch=256, patience=3, ce_weights=[.2, .08, .02, 0.])


def training_data(fixture, records):
    # Bind the manifest to the original split declarations, including every
    # fingerprint. Never take split assignments from a supplied trace.
    groups = trace.fixtures(PLAN)
    manifest = json.loads(fixture.with_suffix(".json").read_text(encoding="utf-8"))
    expected = "".join(text + "\n" for _, text in groups).encode()
    require(fixture.read_bytes() == expected and manifest == dict(
        groups=[row for row, _ in groups], source_sha256=trace.PLAN_HASH,
        fixture_sha256=digest(fixture)), "expected reviewed train/dev fixtures")
    parts, runs, seen = [], [], set()
    for path in records:
        run = json.loads(path.with_suffix(".json").read_text(encoding="utf-8"))
        require(run["fixture_sha256"] == manifest["fixture_sha256"] and
                run["draft_sha256"] == rr.BASE and digest(path) == run["trace_sha256"],
                "unexpected baseline, fixture or trace")
        data = trace.read(path)
        tasks = np.unique(data["task"])
        require(np.array_equal(tasks, np.arange(run["start"], run["stop"])) and
                (data["width"] == run["width"]).all() and int(tasks[-1]) < len(groups),
                "invalid task range or width")
        for i in tasks:
            key = (int(i), run["width"])
            require(key not in seen, "duplicate task and width")
            seen.add(key)
        parts.append(data)
        runs.append({k: run[k] for k in ("teacher_sha256", "trace_sha256", "width", "limit",
                                        "start", "stop", "fixture_sha256")})
    data = np.concatenate(parts)
    included = np.unique(data["task"])
    ids = {int(i): groups[i][0] for i in included}
    sets = {}
    for split in SPLITS:
        chosen = [i for i, row in ids.items() if row["split"] == split]
        require({ids[i]["family"] for i in chosen} == set(trace.FAMILIES),
                "all six families required on each split")
        rows = data[np.isin(data["task"], chosen)]
        sets[split] = (rows, rr.inputs(rows))
    return sets, ids, runs


def task_weights(rows, first_weight):
    index, inverse = np.unique(rows["task"], return_inverse=True)
    weights = np.where(rows["step"] == 0, first_weight, 1.)
    return weights / np.bincount(inverse, weights)[inverse] * (len(rows) / len(index))


def objective(x, scores, p, sample_weight, params, ce_weight=.2):
    """Subgradient of 1-overlap + ce_weight*S*CE(p/S,q), including S=0."""
    w = params[:rr.FEATURES * rr.HIDDEN].reshape(rr.HIDDEN, rr.FEATURES)
    b, v = params[w.size:-rr.HIDDEN], params[-rr.HIDDEN:]
    h = np.tanh(x @ w.T + b)
    r = np.tanh((h @ v) / 1.5)
    logq = log_softmax((scores + 1.5 * r) / TEMP, axis=1)
    q = np.exp(logq)
    loss = 1 - np.minimum(q, p).sum(1) - ce_weight * (p * logq).sum(1)
    slope = -(q < p).astype(q.dtype)
    grad = q * (slope - (q * slope).sum(1, keepdims=True))
    grad += ce_weight * (q * p.sum(1, keepdims=True) - p)
    grad *= sample_weight[:, None] * (1 - r * r) / (TEMP * len(p))
    dh = grad[..., None] * v * (1 - h * h)
    dw = dh.reshape(-1, rr.HIDDEN).T @ x.reshape(-1, rr.FEATURES)
    dv = (grad[..., None] * h).sum((0, 1))
    return float((loss * sample_weight).mean()), np.r_[dw.ravel(), dh.sum((0, 1)), dv]


def evaluate(data, params=None):
    """Counterfactual overlap at fixed prefixes, with no synthetic accept counts."""
    rows, features = data
    q = rows["q"] if params is None else softmax(rr.predict(features, rows["score"], params) / TEMP, axis=1)
    overlap = np.minimum(rows["p"], q).sum(1)
    first = rows["step"] == 0
    tasks = {}
    for i in np.unique(rows["task"]):
        mask = rows["task"] == i
        tasks[int(i)] = dict(overlap=float(overlap[mask].mean()),
                             first_overlap=float(overlap[mask & first].mean()),
                             coverage=float(rows["p"][mask].sum(1).mean()))
    return dict(rows=len(rows), tasks=tasks, pooled_overlap=float(overlap.mean()),
                **{k: float(np.mean([t[k] for t in tasks.values()]))
                   for k in ("overlap", "first_overlap", "coverage")})


def fit(train, dev, seed, first_weight, lr, ce_weight):
    rng = np.random.default_rng(seed)
    params = rng.uniform(-.25, .25, rr.PARAMS)
    params[-rr.HIDDEN:] = 0
    m, v = np.zeros_like(params), np.zeros_like(params)
    rows, x = train
    weights = task_weights(rows, first_weight)
    baseline = evaluate(dev)
    step, best_epoch, best, curve, selected = 0, 0, -np.inf, [], None
    for epoch in range(1, CONFIG["epochs"] + 1):
        order = rng.permutation(len(rows))
        loss = 0.
        for start in range(0, len(rows), CONFIG["batch"]):
            idx = order[start:start + CONFIG["batch"]]
            err, g = objective(x[idx], rows["score"][idx], rows["p"][idx], weights[idx], params, ce_weight)
            loss += err * len(idx) / len(rows)
            g *= min(1., CONFIG["clip"] / max(1.e-12, np.linalg.norm(g)))
            step += 1
            m = .9 * m + .1 * g
            v = .999 * v + .001 * g * g
            params *= 1. - lr * CONFIG["weight_decay"]
            params -= lr * (m / (1 - .9 ** step)) / (np.sqrt(v / (1 - .999 ** step)) + 1.e-8)
        encoded = rr.encode(params, version=VERSION)
        result = evaluate(dev, rr.decode(encoded, version=VERSION))
        # Penalize any loss at the first position at least as much as the mean.
        score = result["overlap"] + min(0., result["first_overlap"] - baseline["first_overlap"])
        curve.append(dict(train_loss=loss, dev_overlap=result["overlap"],
                          first_overlap=result["first_overlap"], selection_score=score))
        if score > best:
            best, best_epoch, selected = score, epoch, encoded
        if epoch - best_epoch >= CONFIG["patience"]:
            break
    return dict(seed=seed, first_weight=first_weight, lr=lr, ce_weight=ce_weight, selected_epoch=best_epoch,
                selection_score=best, encoded=selected, curve=curve)


def distill(source, fixture, records, out):
    report = out.with_suffix(".json")
    require(not out.exists() and not report.exists() and digest(source) == rr.BASE,
            "choose a new output and supply the original Code v2")
    sets, groups, runs = training_data(fixture, records)
    candidates = [fit(sets["train"], sets["dev"], seed, first, lr, ce)
                  for ce in CONFIG["ce_weights"]
                  for lr in CONFIG["learning_rates"] for first in CONFIG["first_weights"]
                  for seed in CONFIG["seeds"]]
    winner = max(range(len(candidates)), key=lambda i: candidates[i]["selection_score"])
    encoded = candidates[winner]["encoded"]
    params = rr.decode(encoded, version=VERSION)
    scores = {split: dict(base=evaluate(data), candidate=evaluate(data, params))
              for split, data in sets.items()}
    mapping_digest = rr.export(source, out, encoded, version=VERSION)
    summary = dict(encoding=VERSION, parameters=rr.PARAMS, base_sha256=rr.BASE,
                   output_sha256=digest(out), output_bytes=out.stat().st_size,
                   d2t_sha256=mapping_digest,
                   source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k",
                   license_metadata="Apache-2.0", plan_sha256=trace.PLAN_HASH, groups=groups,
                   runs=runs, config=CONFIG, candidates=candidates, selected_index=winner,
                   fixed_prefix=scores, versions=dict(python=platform.python_version(),
                                                    numpy=np.__version__, scipy=scipy.__version__),
                   code_sha256={p.name: digest(p) for p in map(Path, (__file__, rr.__file__, trace.__file__))})
    with report.open("x", encoding="utf-8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps({k: summary[k] for k in ("output_sha256", "selected_index", "fixed_prefix")}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "fixture", "out"):
        parser.add_argument(name, type=Path)
    parser.add_argument("records", type=Path, nargs="+")
    distill(**vars(parser.parse_args()))
