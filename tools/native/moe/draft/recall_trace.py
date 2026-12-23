"""Read W01 on-policy V4 traces, resolve all candidate IDs and compare actual delivery."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax

from calibrate import TEMP, digest, require
import rejection_trace as tr
import reranker as rr
import selector
from score_rejection import step_summary

HEADER = b"MCADF2V4"
FIXTURE = Path(__file__).with_name("recall-fixtures.tsv")
FIXTURE_HASH = "7fdf4d8bde29ce4c9e740fb73964e55ca6872af0df0fe04b0a76f1711f3eba4d"
SPLITS = {"train": range(4), "dev": range(4, 8), "holdout": range(8, 12)}
RECORD = np.dtype(tr.RECORD.descr + [(name, "<f4", 64) for name in
    ("local", "global", "pool_unary", "conditional")] + [("condition", "<f4", 256)])


def validate_pool(data, params=None):
    for name in ("local", "global", "pool_unary", "conditional", "condition"):
        require(np.isfinite(data[name]).all(), "invalid " + name)
    for key, maximum in (("local", 32768), ("global", 248320)):
        ids = data[key]
        require(((ids >= 0) & (ids < maximum) & (ids == np.floor(ids))).all() and
                (np.diff(np.sort(ids, axis=1), axis=1) > 0).all(), "bad pool " + key)
    order = np.lexsort((data["global"], -data["conditional"]), axis=1)[:, :16]
    for field, pool in (("tokens", "global"), ("unary", "pool_unary")):
        require(np.array_equal(data[field], np.take_along_axis(data[pool], order, axis=1)),
                "incorrect conditional selection")
    scores = np.take_along_axis(data["conditional"], order, axis=1)
    if params is not None:
        raw = data.copy()
        raw["score"] = scores
        scores = rr.predict(rr.inputs(raw), scores, params)
    require(np.max(np.abs(data["score"] - scores)) < 1.e-5, "mismatching scores")


def read(path, params=None):
    with path.open("rb") as stream:
        require(stream.read(8) == HEADER, "expected MCADF2V4")
    size = path.stat().st_size - 8
    require(0 < size <= 128 << 20 and size % RECORD.itemsize == 0, "invalid V4 length")
    data = np.memmap(path, dtype=RECORD, mode="r", offset=8)
    tr.validate(data)
    validate_pool(data, params)
    return data


def verify_weights(data, source):
    """Reconstruct every row from the SHA-pinned Code v2 GGUF, independently of native packing."""
    require(digest(source) == rr.BASE, "wrong Code v2")
    # These byte positions belong only to this exact, verified digest.
    mapping = np.memmap(source, mode="r", dtype="<i8", offset=297431264, shape=(32768,))
    predecessor = selector.table(source, 23321824)
    successor = selector.table(source, 90864864)
    require(np.array_equal(mapping[data["local"].astype(int)], data["global"]), "d2t mismatch")
    maximum = 0.
    for start in range(0, len(data), 64):
        rows = data[start:start + 64]
        pred = selector.decode(predecessor[rows["pred"]]) * rows["gate"]
        require(np.array_equal(pred, rows["condition"]), "wrong gate or predecessor row")
        nxt = selector.decode(successor[rows["global"].astype(int)])
        score = rows["pool_unary"] + np.einsum("ijk,ik->ij", nxt, pred)
        maximum = max(maximum, float(np.max(np.abs(score - rows["conditional"]))))
    require(maximum < 1.e-4, "wrong conditional scores")
    return dict(rows=len(data), candidates=64 * len(data), max_score_error=maximum,
                anchor_outside_shortlist=int(np.sum(~np.isin(data["pred"], mapping))))


def pool_mass(data):
    # Keep every target ID, including those absent from all 64 candidates.
    p = np.zeros_like(data["global"])
    for j in range(20):
        p += (data["target_ids"][:, j, None] == data["global"]) * data["target_probs"][:, j, None]
    return p


def fixed_pool(data):
    p = pool_mass(data)
    result = {}
    for name, scores, k in (("unary16", "pool_unary", 16), ("conditional16", "conditional", 16),
                            ("conditional32", "conditional", 32), ("conditional64", "conditional", 64)):
        ids = np.lexsort((data["global"], -data[scores]), axis=1)[:, :k]
        mass = np.take_along_axis(p, ids, axis=1)
        q = softmax(np.take_along_axis(data["conditional"], ids, axis=1) / TEMP, axis=1)
        overlap = np.minimum(mass, q).sum(1)
        result[name] = dict(coverage=float(mass.sum(1).mean()), overlap=float(overlap.mean()),
                            first=float(overlap[data["step"] == 0].mean()))
    return result


def actual(data):
    summary = tr.metrics(data)
    summary["total_per_verification"] = summary["delivered"] / summary["blocks"]
    return summary


def compare(base, candidate, output, params=None):
    require(digest(FIXTURE) == FIXTURE_HASH, "unreviewed fixtures")
    a, b = tr.read(base), read(candidate, params)
    tasks = np.unique(a["task"])
    require(np.array_equal(tasks, np.unique(b["task"])) and
            (a["width"] == 5).all() and (b["width"] == 5).all(), "unpaired tasks")
    result = dict(fixtures=FIXTURE_HASH, base_sha256=digest(base), candidate_sha256=digest(candidate))
    for name, data in (("base", a), ("candidate", b)):
        per = {int(t): actual(data[data["task"] == t]) for t in tasks}
        result[name] = dict(pooled=actual(data), by_step=step_summary(data), by_task=per, task_equal={
            k: float(np.mean([row[k] for row in per.values()]))
            for k in ("coverage", "overlap", "first_overlap", "mean_accepted", "total_per_verification")})
    result["fixed_pool"] = fixed_pool(b)
    with output.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2, allow_nan=False)
    print(json.dumps({k: v["pooled"] for k, v in result.items() if k in ("base", "candidate")}, indent=2))
    print(json.dumps(result["fixed_pool"], indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("base", "candidate", "output"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--model-card", type=Path)
    args = parser.parse_args()
    params = None
    if args.model_card:
        card = json.loads(args.model_card.read_text(encoding="utf-8"))
        params = rr.decode(card["selected"]["encoded"], version="R02")
    compare(args.base, args.candidate, args.output, params)
