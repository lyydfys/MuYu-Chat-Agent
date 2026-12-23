"""Tests for strict target trace validation."""

from __future__ import annotations

import struct
import tempfile
import unittest
from pathlib import Path

import numpy as np
from trace_validation import validate


def write_trace(path: Path, duplicate_feature: bool = False) -> Path:
    features_path = path.with_suffix(".out")
    with features_path.open("wb") as output:
        output.write(struct.pack("<8s4i", b"MCAV3P02", 5, 2048, 20, 248320))
        previous = None
        for step, token in enumerate((100, 101)):
            output.write(struct.pack("<4i", 0, step, token, 2))
            pairs = np.asarray(
                [(token, 0.8), (token + 1, 0.2)],
                dtype=[("id", "<i4"), ("p", "<f4")],
            )
            output.write(pairs.tobytes())
            value = np.full((5, 2048), step + 1, dtype="<f4")
            if duplicate_feature and step:
                value = previous.copy()
            encoded = value.tobytes()
            output.write(encoded)
            previous = value
    path.write_bytes(features_path.read_bytes())
    log = path.with_suffix(".log")
    log.write_text("task=0 rows=2 eog=0 total=2\n", encoding="utf-8")
    return log


class TraceValidationTest(unittest.TestCase):
    def test_accepts_a_complete_target_only_trace(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            log = write_trace(path)
            self.assertEqual(validate(path, 1, 2, log), [2])

    def test_rejects_stale_hidden_features(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            log = write_trace(path, duplicate_feature=True)
            with self.assertRaisesRegex(ValueError, "stale feature"):
                validate(path, 1, 2, log)

    def test_rejects_truncated_target_record(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            log = write_trace(path)
            path.write_bytes(path.read_bytes()[:-1])
            with self.assertRaisesRegex(ValueError, "partial target features"):
                validate(path, 1, 2, log)


if __name__ == "__main__":
    unittest.main()
