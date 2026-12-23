"""Train-only rank-32 retrieval diagnostic on recorded W01 prefixes."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax

from calibrate import digest, require, TEMP
import recall_trace as rt
import reranker as rr
import selector


def project(train, mapping, successors, ridge):
    """Compress the gate-times-predecessor signal, then fit a sparse teacher residual."""
    require(np.array_equal(np.unique(train["task"]), np.arange(4)), "train split required")
    condition = train["condition"]
    _, _, basis = np.linalg.svd(condition, full_matrices=False)
    basis = basis[:32].T.astype("<f2").astype("f4")
    z = condition @ basis
    q = softmax(train["conditional"] / TEMP, axis=1)
    inv = np.full(248320, -1, dtype=int)
    inv[mapping] = np.arange(len(mapping))
    y = np.zeros((len(train), len(mapping)), dtype="f4")
    for i, row in enumerate(train):
        indices = inv[row["target_ids"]]
        visible = indices >= 0
        np.add.at(y[i], indices[visible], row["target_probs"][visible])
        # Probability mass outside d2t is unreachable even with perfect retrieval.
        y[i, row["local"].astype(int)] -= q[i] * y[i].sum()
    counts = np.bincount(train["task"])[train["task"]]
    w = np.sqrt(len(train) / (4 * counts)).astype("f4")[:, None]
    weighted = z * w
    energy = float(np.square(weighted).sum() / weighted.shape[1])
    delta = np.linalg.solve(weighted.T @ weighted + ridge * energy * np.eye(32, dtype="f4"),
                            weighted.T @ (y * w))
    original = successors @ basis
    return basis.astype("<f2"), original, delta.T


def evaluate(rows, mapping, basis, head):
    """Observe known 64-way reranking. For unseen unary logits use only a rigorous ceiling."""
    p = rt.pool_mass(rows)
    local = rows["local"].astype(int)
    z = rows["condition"] @ basis.astype("f4")
    residual = z @ head.astype("f4").T
    score = rows["pool_unary"] + np.take_along_axis(residual, local, axis=1)
    top = np.lexsort((rows["global"], -score), axis=1)[:, :16]
    selected = np.take_along_axis(p, top, axis=1)
    q = softmax(np.take_along_axis(rows["conditional"], top, axis=1) / TEMP, axis=1)
    inv = np.full(248320, -1, dtype=int)
    inv[mapping] = np.arange(len(mapping))
    target = inv[rows["target_ids"]]
    known = (rows["target_ids"][:, :, None] == rows["global"][:, None, :]).any(2)
    missing = (target >= 0) & ~known
    # A missing ID's unary score cannot exceed the original 64th. At least
    # 16 known IDs above that ceiling implies definite exclusion from top 16.
    upper = np.take_along_axis(residual, target.clip(min=0), axis=1) + rows["pool_unary"].min(1)[:, None]
    threshold = np.take_along_axis(score, top[:, -1:], axis=1)
    maybe = missing & (upper >= threshold)
    outside = float((rows["target_probs"] * maybe).sum(1).mean())
    return dict(shortlist_coverage=float((rows["target_probs"] * (target >= 0)).sum(1).mean()),
                pool64_coverage=float(p.sum(1).mean()), known16_coverage=float(selected.sum(1).mean()),
                known16_overlap=float(np.minimum(selected, q).sum(1).mean()),
                max_additional_mass_beyond_pool=outside,
                coverage_upper_bound=min(1., float(selected.sum(1).mean()) + outside))


def run(source, records, output):
    require(digest(source) == rr.BASE and digest(rt.FIXTURE) == rt.FIXTURE_HASH, "unexpected fixture or GGUF")
    rows = rt.read(records)
    require(np.array_equal(np.unique(rows["task"]), np.arange(8)), "strict train/dev only")
    train = rows[rows["task"] < 4]
    dev = rows[rows["task"] >= 4]
    mapping = np.memmap(source, mode="r", dtype="<i8", offset=297431264, shape=(32768,))
    successors = selector.decode(selector.table(source, 90864864)[mapping])
    history = []
    best, chosen = -np.inf, None
    for ridge in (.01, .1, 1.):
        basis, low_rank, residual = project(train, mapping, successors, ridge)
        for strength in (0., .5, 2., 8.):
            head = (low_rank + strength * residual).astype("<f2")
            require(np.isfinite(head).all(), "unstable rank-32 projection")
            report = evaluate(dev, mapping, basis, head)
            history.append(dict(ridge=ridge, strength=strength, dev=report))
            if report["known16_overlap"] > best:
                best = report["known16_overlap"]
                chosen = basis, head, len(history) - 1
    basis, head, index = chosen
    with output.with_suffix(".npz").open("xb") as stream:
        np.savez(stream, basis=basis, head=head)
    summary = dict(base_sha256=rr.BASE, v4_sha256=digest(records), head_sha256=digest(output.with_suffix(".npz")),
                   train=len(train), dev=len(dev), reference=rt.fixed_pool(dev), rank=32,
                   fp16_bytes=basis.nbytes + head.nbytes, selected_index=index, history=history)
    with output.open("x", encoding="utf-8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps(dict(reference=summary["reference"], selected=history[index]), indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "records", "output"):
        parser.add_argument(name, type=Path)
    run(**vars(parser.parse_args()))
