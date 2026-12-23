"""Decode MCABON01 and align every emitted token with a target distribution."""
from dataclasses import dataclass
from pathlib import Path
import numpy as np

from calibrate import require
import backbone_trace as bt
import rejection_trace as tr
from shortlist import VOCAB

HEADER = b"MCABON01"
BONUS = np.dtype(tr.EXTRA + [("target_ids", "<i4", 20), ("target_probs", "<f4", 20),
                             ("q", "<f4", 16)])


def _bonus(item, row):
    require(all(row[k] == item[k] for k in ("base", "width", "accepted", "first", "final", "eog"))
            and item["proposal"] == row["final"] and not item["q"].any(), "bonus out of order")
    n = int(item["target_size"])
    p, ids = item["target_probs"], item["target_ids"]
    require(0 < n <= 20 and len(np.unique(ids[:n])) == n and ((ids >= 0) & (ids < VOCAB)).all()
            and not p[n:].any() and np.isfinite(p).all() and (p >= 0).all() and (p <= 1).all()
            and abs(p.sum()-1.) < 1.e-5 and p[ids == row["final"]].sum() > 0,
            "invalid bonus probabilities")


def parse(path):
    """Keep the unchanged V3 records available for byte-for-byte comparison."""
    size = path.stat().st_size
    require(8 < size <= 128 << 20, "unexpected renewal trace size")
    data = path.read_bytes()
    require(data[:8] == HEADER and len(data) == size, "incomplete or wrong renewal trace")
    offset = 8
    rows, bonus = [], []
    while offset < size:
        require(offset + tr.RECORD.itemsize <= size, "truncated proposal")
        row = np.frombuffer(data, dtype=tr.RECORD, count=1, offset=offset)[0]
        require(row["width"] == 5, "unsupported proposal width")
        offset += tr.RECORD.itemsize
        rows.append(row)
        if row["step"] == 4 and row["accepted"] == 5:
            require(offset + BONUS.itemsize <= size, "missing bonus")
            item = np.frombuffer(data, dtype=BONUS, count=1, offset=offset)[0]
            _bonus(item, row)
            bonus.append(item)
            offset += BONUS.itemsize
    rows = np.asarray(rows, dtype=tr.RECORD)
    tr.validate(rows)
    return rows, np.asarray(bonus, dtype=BONUS)


@dataclass
class Output:
    task: bt.Task
    tokens: np.ndarray
    ids: np.ndarray
    probs: np.ndarray


def sequences(path):
    """The fixed-horizon replay only models nonterminal synthetic continuations."""
    rows, bonus = parse(path)
    require(not rows["eog"].any(), "EOG requires a terminal-aware objective")
    extra = iter(bonus)
    for task in bt.read(Path(str(path) + ".features"), rows):
        tokens = [int(task.rows[0]["first"])]
        ids, probs = [], []
        for row in task.rows:
            accepted = row["step"] < row["accepted"]
            tokens.append(int(row["proposal"] if accepted else row["final"]))
            ids.append(row["target_ids"])
            probs.append(row["target_probs"])
            if row["step"] == 4 and accepted:
                item = next(extra)
                _bonus(item, row)
                tokens.append(int(row["final"]))
                ids.append(item["target_ids"])
                probs.append(item["target_probs"])
        require(len(task.context) == task.starts[0] + len(tokens)-1, "committed length mismatch")
        require(np.array_equal(np.asarray(tokens)[task.starts-task.starts[0]],
                               task.rows["first"][task.rows["step"] == 0]), "anchor mismatch")
        yield Output(task, np.asarray(tokens), np.stack(ids), np.stack(probs))
    require(next(extra, None) is None, "unused bonus rows")
