"""Read committed-context DFlash2 features in lockstep with a validated V3 trace."""
from dataclasses import dataclass
import struct
import numpy as np

from calibrate import require

LAYERS = (20, 24, 28, 32, 36)
HEADER = struct.Struct("<8s5i")
RECORD = struct.Struct("<7i")


@dataclass
class Task:
    id: int
    context: np.ndarray
    starts: np.ndarray
    noise: np.ndarray
    outputs: np.ndarray
    rows: np.ndarray
    row_block: np.ndarray


def _features(path):
    with path.open("rb") as stream:
        buf = stream.read(HEADER.size)
        require(len(buf) == HEADER.size and HEADER.unpack(buf) == (b"MCABK001", *LAYERS),
                "wrong taps or format")
        while True:
            buf = stream.read(RECORD.size)
            if not buf:
                break
            require(len(buf) == RECORD.size, "partial feature header")
            task, block, kind, pos, n, dim, anchor = RECORD.unpack(buf)
            require(kind in (1, 2, 3) and task >= 0 and block >= 0 and 0 <= pos < 16384,
                    "invalid feature coordinate")
            if kind == 1:
                require(0 < n <= 32 and dim == 10240 and anchor == -1, "wrong context tensor")
            else:
                require(n == 6 and dim == 2048 and anchor >= 0, "wrong block tensor")
            values = np.fromfile(stream, dtype="<f4", count=n * dim)
            require(values.size == n * dim and np.isfinite(values).all(), "invalid feature data")
            yield task, block, kind, pos, anchor, values.reshape(n, dim)


def read(path, rows):
    """Return one task at a time. starts excludes the pending anchor."""
    require(len(rows) > 0 and (rows["width"] == 5).all(), "expected fixed width 5")
    it = _features(path)

    def take(task, block, kind, pos, anchor=-1):
        record = next(it, None)
        require(record is not None and record[:5] == (task, block, kind, pos, anchor),
                f"missing or out-of-order feature {task}/{block}/{kind}/{pos}")
        return record[5]

    mask_embedding = None
    for task in np.unique(rows["task"]):
        data = rows[rows["task"] == task]
        head = data[data["step"] == 0]
        require(len(head) > 0, "empty task")
        context, noise, outputs = [], [], []
        pos = 0
        while pos < int(head[0]["base"]):
            x = take(task, 0, 1, pos)
            context.append(x)
            pos += len(x)
        for step, row in enumerate(head):
            require(pos == row["base"], "feature context does not match verifier")
            anchor = int(row["first"])
            x = take(task, step, 2, pos, anchor)
            if mask_embedding is None:
                mask_embedding = x[1].copy()
            require(np.all(x[1:] == mask_embedding) and not np.array_equal(x[0], mask_embedding),
                    "unrecognized anchor or mask embedding")
            noise.append(x)
            outputs.append(take(task, step, 3, pos, anchor))
            committed = take(task, step + 1, 1, pos)
            require(len(committed) == int(row["accepted"]) + 1, "uncommitted target rows")
            context.append(committed)
            pos += len(committed)
        yield Task(int(task), np.concatenate(context), head["base"].copy(),
                   np.stack(noise), np.stack(outputs), data, np.cumsum(data["step"] == 0) - 1)
    require(next(it, None) is None, "trailing feature data")
