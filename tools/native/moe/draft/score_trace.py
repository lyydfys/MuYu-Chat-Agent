"""Compare proposal distributions at identical teacher-forced positions."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np

from calibrate import require
from reranker import read, metrics


def positions(rows):
    # A final proposal may match (and consume a bonus token) or mismatch.
    # The trace contains no match bit. Pair only by a unique known prefix
    # within a task, never by counting blocks or future labels.
    index = {}
    for task in np.unique(rows["task"]):
        prior = -1
        for i in np.flatnonzero(rows["task"] == task):
            step = int(rows["step"][i])
            require(step == 0 or step == prior + 1, "orphaned proposal")
            key = int(task), hashlib.sha256(rows["prefix"][i].tobytes()).digest()
            index[key] = None if key in index else i
            prior = step
    return {key: i for key, i in index.items() if i is not None}


def compare(base, candidate):
    a, b = positions(base), positions(candidate)
    keys = sorted(set(a) & set(b))
    require(len(keys) > 0, "no matching unique prefixes")
    ia, ib = np.asarray([(a[k], b[k]) for k in keys]).T
    # CPU floating-point results can diverge for different verification
    # shapes even at seed 42. Never count these as a paired comparison.
    same = (base["prefix"][ia] == candidate["prefix"][ib]).all(axis=1)
    out = {"same_prefixes": int(same.sum())}
    for name, rows, idx in (("base", base, ia), ("candidate", candidate, ib)):
        result = {"all": metrics(rows["p"], rows["score"])}
        if same.any():
            pair = rows[idx[same]]
            result["paired"] = metrics(pair["p"], pair["score"])
        result["tasks"] = {}
        for task in np.unique(rows["task"]):
            part = rows[rows["task"] == task]
            result["tasks"][str(task)] = metrics(part["p"], part["score"])
        out[name] = result
    return out


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    print(json.dumps(compare(read(args.base), read(args.candidate)), indent=2, allow_nan=False))
