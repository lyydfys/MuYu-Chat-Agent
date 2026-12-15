import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import numpy as np
from scipy.special import softmax

import calibrate as cal


class SelectorTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name)

    def test_bad_rows(self):
        src = self.path / "rows"
        rows = np.zeros(2, dtype=cal.RECORD)
        rows["tokens"] = np.arange(cal.K)
        rows["p"][:, 1] = 1
        src.write_bytes(b"MCADF2V1" + rows.tobytes())
        np.testing.assert_array_equal(cal.trace(src), rows)
        src.write_bytes(src.read_bytes()[:-1])
        with self.assertRaises(ValueError):
            cal.trace(src)
        for key, value in (("step", 7), ("p", 1.1), ("gate", np.nan),
                           ("tokens", 20), ("pred", 248320)):
            bad = rows.copy()
            bad[key][0] = value
            src.write_bytes(b"MCADF2V1" + bad.tobytes())
            with self.assertRaises(ValueError):
                cal.trace(src)

    def test_fit_recovers_known_selector(self):
        rng = np.random.default_rng(42)
        x = rng.normal(0, 0.05, (200, cal.K, cal.RANK)).astype("f4")
        rows = np.zeros(len(x), dtype=cal.RECORD)
        rows["unary"] = rng.normal(size=(len(x), cal.K))
        rows["score"] = rows["unary"] + x.sum(axis=2)
        rows["p"] = softmax((1.33 * rows["unary"] + 0.72 * x.sum(axis=2))/cal.TEMP, axis=-1)
        before = cal.score(rows, x, 1, np.ones(cal.RANK))
        for objective in ("ce", "overlap"):
            u, g = cal.fit(rows[:150], x[:150], None, objective)
            self.assertAlmostEqual(1.33, u, delta=0.02)
            self.assertAlmostEqual(0.72, g.mean(), delta=0.02)
            after = cal.score(rows[150:], x[150:], u, g)
            self.assertGreater(after["expected_overlap"], before["expected_overlap"] + 0.05)
            self.assertGreater(after["expected_overlap"], 0.99)

    def test_only_scales_and_unary_change(self):
        src, out = self.path / "src", self.path / "dst"
        blocks = np.full((cal.RANK, 64, 34), 47, dtype="u1")
        blocks[..., :2] = np.array([0.125], dtype="<f2").view(np.uint8)
        src.write_bytes(b"HEAD\x00\x00\x80\x3f" + blocks.tobytes() + b"END")
        h = cal.digest(src)
        encoded, effective = cal.exported_scales(src, 8, np.full(cal.RANK, 0.75))
        np.testing.assert_allclose(effective, 0.75)
        with patch.object(cal, "SOURCE", h):
            cal.export(src, out, 4, 8, 1.25, encoded)
            self.assertEqual(h, cal.digest(src))
            self.assertNotEqual(h, cal.digest(out))
            raw = out.read_bytes()
            self.assertEqual(raw[:8], b"HEAD\x00\x00\xa0\x3f")
            self.assertEqual(raw[-3:], b"END")
            new = np.frombuffer(raw[8:-3], "u1").reshape(blocks.shape)
            np.testing.assert_array_equal(new[..., 2:], blocks[..., 2:])
            with self.assertRaises(ValueError):
                cal.export(src, out, 4, 8, 1.25, encoded)

    def test_unknown_base_refused(self):
        src = self.path / "empty.gguf"
        src.write_bytes(b"GGUF")
        with self.assertRaises(ValueError):
            cal.layout(src)


if __name__ == "__main__":
    unittest.main()
