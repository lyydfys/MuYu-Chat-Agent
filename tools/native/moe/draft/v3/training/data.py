"""Strict parser for target-only MCAV3P02 records."""

import struct
from dataclasses import dataclass
from pathlib import Path

import numpy as np

HEADER = struct.Struct("<8s4i")
ROW = struct.Struct("<4i")


@dataclass
class Task:
    split: str
    task: int
    chosen: np.ndarray
    ids: np.ndarray
    probs: np.ndarray
    features: np.ndarray


def read(path, split):
    path = Path(path)
    with path.open("rb") as f:
        raw = f.read(HEADER.size)
        if len(raw) != HEADER.size:
            raise ValueError("missing header")
        magic, layers, hidden, k, vocab = HEADER.unpack(raw)
        if (magic, layers, hidden, k, vocab) != (b"MCAV3P02", 5, 2048, 20, 248320):
            raise ValueError("invalid teacher record header")
        tasks = []
        while True:
            raw = f.read(ROW.size)
            if not raw:
                break
            if len(raw) != ROW.size:
                raise ValueError("partial record")
            task, step, chosen, count = ROW.unpack(raw)
            if task < 0:
                raise ValueError("negative task")
            if task != len(tasks):
                if task == len(tasks) - 1:
                    current = tasks[-1]
                else:
                    raise ValueError("task ordering")
            else:
                if step != 0:
                    raise ValueError("task sequence does not start at zero")
                current = {"chosen": [], "ids": [], "p": [], "x": [], "last_x32": None}
                tasks.append(current)
            if (
                step != len(current["chosen"])
                or not 1 <= count <= 20
                or not 0 <= chosen < vocab
            ):
                raise ValueError("invalid row")
            pairs = f.read(count * 8)
            if len(pairs) != count * 8:
                raise ValueError("truncated distribution")
            z = np.frombuffer(pairs, dtype=[("id", "<i4"), ("p", "<f4")])
            if (
                len(np.unique(z["id"])) != count
                or z["id"].min() < 0
                or z["id"].max() >= vocab
            ):
                raise ValueError("invalid support IDs")
            if (
                not np.isfinite(z["p"]).all()
                or (z["p"] < 0).any()
                or abs(float(z["p"].sum()) - 1) > 2.0e-5
            ):
                raise ValueError("invalid target probability")
            if not (z["p"][z["id"] == chosen].sum() > 0):
                raise ValueError("sample outside teacher support")
            feat = f.read(5 * 2048 * 4)
            if len(feat) != 5 * 2048 * 4:
                raise ValueError("truncated feature")
            x32 = np.frombuffer(feat, dtype="<f4").copy().reshape(5, 2048)
            if not np.isfinite(x32).all() or (np.linalg.norm(x32, axis=1) <= 1.0e-6).any():
                raise ValueError("invalid teacher feature")
            x = x32.astype("<f2")
            if not np.isfinite(x).all():
                raise ValueError("teacher feature exceeds fp16 range")
            if current["last_x32"] is not None and np.array_equal(
                x32, current["last_x32"]
            ):
                raise ValueError("stale feature")
            current["last_x32"] = x32
            current["chosen"].append(chosen)
            padded_ids = np.full(20, -1, dtype="<i4")
            padded_probs = np.zeros(20, dtype="<f4")
            padded_ids[:count] = z["id"]
            padded_probs[:count] = z["p"]
            current["ids"].append(padded_ids)
            current["p"].append(padded_probs)
            current["x"].append(x.reshape(-1))
    result = []
    for task, values in enumerate(tasks):
        result.append(
            Task(
                split,
                task,
                np.asarray(values["chosen"], dtype="<i4"),
                np.asarray(values["ids"], dtype="<i4"),
                np.asarray(values["p"], dtype="<f4"),
                np.asarray(values["x"], dtype="<f2"),
            )
        )
    if not result:
        raise ValueError("empty teacher data")
    return result


def mapping(tasks, size=8192):
    if size < 32 or size > 248320:
        raise ValueError("invalid vocabulary cap")
    counts = np.zeros(248320, dtype=np.float64)
    for t in tasks:
        valid = (t.ids >= 0) & (t.probs > 0)
        np.add.at(counts, t.ids[valid], t.probs[valid])
    ids = np.arange(len(counts))
    order = np.lexsort((ids, -counts))
    supported = order[counts[order] > 0]
    selected = supported[:size]
    if len(selected) < 32:
        raise ValueError("fewer than 32 supported target IDs")
    selected.sort()
    local = np.full(248320, -1, dtype="<i4")
    local[selected] = np.arange(len(selected), dtype="<i4")
    return selected.astype("<i4"), local, coverage(tasks, local)


def mapped(local, ids):
    if ids.min() < -1 or ids.max() >= len(local):
        raise ValueError("invalid target ID")
    return np.where(ids >= 0, local[ids.clip(min=0)], -1)


def coverage(tasks, local):
    return np.asarray(
        [float((t.probs * (mapped(local, t.ids) >= 0)).sum(-1).mean()) for t in tasks]
    )


def windows(tasks, local, width=5):
    f = []
    tokens = []
    target_ids = []
    target_p = []
    valid = []
    for t in tasks:
        n = len(t.chosen)
        if n <= 1:
            continue
        m = n - 1
        origin = np.arange(m)[:, None]
        target_positions = origin + np.arange(1, width + 1)[None, :]
        clipped = np.minimum(target_positions, n - 1)
        f.append(t.features[:m])
        token_positions = np.minimum(origin + np.arange(width)[None, :], n - 1)
        tokens.append(t.chosen[token_positions])
        target_ids.append(t.ids[clipped])
        target_p.append(t.probs[clipped])
        valid.append(target_positions < n)
    if not f:
        raise ValueError("insufficient sequences")
    return {
        "features": np.concatenate(f),
        "tokens": np.concatenate(tokens),
        "ids": np.concatenate(target_ids),
        "probs": np.concatenate(target_p),
        "valid": np.concatenate(valid),
    }
