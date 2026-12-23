"""Validate target-only MCAV3P02 records before they enter a training split."""

from __future__ import annotations

import re
import struct
from pathlib import Path

import numpy as np

VOCABULARY = 248_320
END_TOKENS = {248_044, 248_046, 248_063, 248_064, 248_065}


def validate(path: Path, tasks: int, limit: int, log: Path) -> list[int]:
    records = re.findall(
        r"task=(\d+) rows=(\d+) eog=(\d+) total=(\d+)", log.read_text()
    )
    if len(records) != tasks:
        raise ValueError("missing completion record")
    expected = []
    for index, record in enumerate(records):
        task, length, eog, total = map(int, record)
        if (
            task != index
            or not 0 < length <= limit
            or eog not in (0, 1)
            or (length != limit and not eog)
            or total != sum(expected) + length
        ):
            raise ValueError("invalid task completion")
        expected.append(length)

    with Path(path).open("rb") as stream:
        header = stream.read(24)
        if len(header) != 24 or header[:8] != b"MCAV3P02":
            raise ValueError("invalid trace header")
        _, layers, hidden, top_k, vocabulary = struct.unpack("<8s4i", header)
        if (layers, hidden, top_k, vocabulary) != (5, 2048, 20, VOCABULARY):
            raise ValueError("wrong trace dimensions")
        rows = [0] * tasks
        previous_feature = None
        for _ in range(sum(expected)):
            raw = stream.read(16)
            if len(raw) != 16:
                raise ValueError("partial row header")
            task, step, chosen, count = struct.unpack("<4i", raw)
            if not (
                0 <= task < tasks
                and sum(rows[:task]) == sum(expected[:task])
                and step < expected[task]
                and step == rows[task]
                and 1 <= count <= top_k
                and 0 <= chosen < vocabulary
            ):
                raise ValueError("invalid row index")
            raw_support = stream.read(count * 8)
            if len(raw_support) != count * 8:
                raise ValueError("partial target support")
            support = np.frombuffer(raw_support, dtype=[("id", "<i4"), ("p", "<f4")])
            if (
                len(np.unique(support["id"])) != count
                or support["id"].min() < 0
                or support["id"].max() >= vocabulary
                or not np.isfinite(support["p"]).all()
                or (support["p"] < 0).any()
                or abs(float(support["p"].sum()) - 1.0) >= 2.0e-5
                or float(support["p"][support["id"] == chosen].sum()) <= 0
            ):
                raise ValueError("invalid target probabilities")
            feature = stream.read(5 * hidden * 4)
            if len(feature) != 5 * hidden * 4:
                raise ValueError("partial target features")
            values = np.frombuffer(feature, dtype="<f4").reshape(5, hidden)
            if (
                not np.isfinite(values).all()
                or (np.linalg.norm(values, axis=1) <= 1.0e-6).any()
                or (step > 0 and feature == previous_feature)
            ):
                raise ValueError("zero, nonfinite, or stale feature")
            previous_feature = feature
            if step + 1 == expected[task]:
                terminated = chosen in END_TOKENS
                if terminated != bool(int(records[task][2])):
                    raise ValueError("end token does not match completion record")
            rows[task] += 1
        if rows != expected or stream.read(1):
            raise ValueError("trailing or incomplete trace data")
    return rows
