"""Prove the state capture guard fails on leakage, invalid values and row shifts."""
import tempfile
import unittest
from pathlib import Path

import numpy as np

from state_data import HEAD, PAIR, DIM, DT, Sample, encode, read, check_smoke, causal_receipt


class StateCaptureTests(unittest.TestCase):
    def setUp(self):
        self.sample = Sample("dev-00-0", "Test 数据", np.array([17, 42, 93, 7], dtype="<i4"))
        self.rows = np.empty(3, dtype=DT)
        self.rows["token"] = self.sample.tokens[:-1]
        rng = np.random.default_rng(23)
        for name in ("pred", "actual"):
            self.rows[name] = rng.normal(size=(3, DIM))
        self.initial = rng.normal(size=DIM).astype("<f2")

    def fixture(self, rows):
        return HEAD.pack(b"MCAHC401", 1, DIM, 32) + PAIR.pack(0, 3) + self.initial.tobytes() + rows.tobytes()

    def test_inputs(self):
        self.assertTrue(encode([self.sample]).endswith(self.sample.tokens.tobytes()))
        for bad in ([], [Sample("test", "<|reserved", self.sample.tokens)],
                    [Sample("test", "text", np.array([1, -2], dtype="<i4"))]):
            with self.assertRaises(ValueError):
                encode(bad)

    def test_reject_shift_stale_nonfinite_trailing(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.bin"
            path.write_bytes(self.fixture(self.rows))
            self.assertEqual(len(read(path, [self.sample], 32)), 1)
            for field, i, value in (("token", 1, 93), ("pred", 2, self.rows["pred"][1]),
                                     ("actual", 0, self.initial), ("actual", 1, np.inf)):
                bad = self.rows.copy()
                bad[field][i] = value
                path.write_bytes(self.fixture(bad))
                with self.assertRaises(ValueError):
                    read(path, [self.sample], 32)
            path.write_bytes(self.fixture(self.rows) + b"!")
            with self.assertRaises(ValueError):
                read(path, [self.sample], 32)

    def test_future_change_only(self):
        rows = self.rows.copy()
        for name in ("pred", "actual"):
            rows[name][2] += 1
        baseline = [(self.initial, self.rows)]
        edited = [(self.initial, rows)]
        self.assertEqual(check_smoke(baseline, baseline, edited, 2)["future_invariance"], "PASS")
        rows["actual"][0] += 1
        with self.assertRaises(ValueError):
            check_smoke(baseline, baseline, edited, 2)

    def test_deny_bad_sequential_provenance(self):
        proof = dict(format="MCA-V4-MTP-PAIRS-02", operation="smoke", capture_width=1,
                     smoke=dict(future_invariance="PASS", unchanged_rows_per_task=23),
                     runs=dict(single=dict(width=1), modified_single=dict(width=1), batch_reference=dict(width=32)))
        causal_receipt(proof)
        for wrong in (dict(capture_width=32), dict(format="MCA-V4-MTP-PAIRS-01"), dict(operation="collect"),
                      dict(smoke=dict(future_invariance="FAIL", unchanged_rows_per_task=23))):
            with self.assertRaises(ValueError):
                causal_receipt({**proof, **wrong})
        proof["runs"]["modified_single"]["width"] = 32
        with self.assertRaises(ValueError):
            causal_receipt(proof)
        with self.assertRaises(ValueError):
            check_smoke([], [], [], 2)


if __name__ == "__main__":
    unittest.main()
