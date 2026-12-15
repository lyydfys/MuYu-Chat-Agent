import tempfile
import unittest
from pathlib import Path

import numpy as np

import reranker as rr
import score_trace


class RerankerTest(unittest.TestCase):
    def setUp(self):
        self.rows = np.zeros(2, dtype=rr.CODE)
        self.rows["tokens"] = np.arange(rr.K)
        self.rows["score"] = np.arange(rr.K) + 5.
        self.rows["prefix"] = -1
        self.rows["prefix"][:, -11:] = (1, 2, 3, 4, 7, 3, 4, 7, 2, 3, 4)
        self.rows["pred"] = 4
        self.rows["step"] = (0, 2)
        self.rows["p"][:, 7] = 1.

    def test_suffix_and_votes(self):
        x = rr.inputs(self.rows)
        self.assertEqual(x.shape, (2, rr.K, rr.FEATURES))
        np.testing.assert_array_equal(x[0, 7, 5:], [1, 0, 1, 1, .25, .0625, 1, 1, 0, 3/16, .25])
        self.assertEqual(x[0, 4, 6], 1.)
        self.assertEqual(x[1, 7, 4], 1.)
        self.rows["prefix"][:, -3] = 0
        x = rr.inputs(self.rows)
        self.assertEqual(x[1, 7, 15], .5)
        self.assertEqual(x[1, 7, 14], .125)
        self.assertEqual(x[1, 7, 12], 0.)

    def test_codec_and_reference_inference(self):
        weights = np.zeros(rr.PARAMS, dtype=np.float32)
        weights[12] = 1.0
        weights[rr.HIDDEN * rr.FEATURES] = -.25
        weights[-rr.HIDDEN] = 1.25
        encoded = rr.encode(weights)
        np.testing.assert_array_equal(rr.decode(encoded), weights)
        out = rr.predict(rr.inputs(self.rows), self.rows["score"], weights)
        self.assertAlmostEqual(out[0, 7], 12. + 1.5*np.tanh(1.25*np.tanh(.75)/1.5), places=5)
        self.assertAlmostEqual(out[0, 8], 13. + 1.5*np.tanh(1.25*np.tanh(-.25)/1.5), places=5)
        for bad in (encoded[:-1], encoded.replace("R01/", "R02/"), encoded[:-1]+"X"):
            with self.assertRaises(ValueError):
                rr.decode(bad)
        weights[0] = 8
        with self.assertRaises(ValueError):
            rr.encode(weights)

    def test_trace_validation(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace"
            path.write_bytes(b"MCADF2V2" + self.rows.tobytes())
            np.testing.assert_array_equal(rr.read(path), self.rows)
            for key, value in (("pred", 2), ("prefix", -2), ("step", 3),
                               ("score", np.nan), ("p", -.1), ("tokens", 412)):
                rows = self.rows.copy()
                rows[key][0] = value
                path.write_bytes(b"MCADF2V2" + rows.tobytes())
                with self.assertRaises(ValueError):
                    rr.read(path)

    def test_pairing_requires_same_task_and_unambiguous_prefix(self):
        rows = self.rows.copy()
        rows["step"] = (0, 1)
        rows["prefix"][1, -3] = 9
        other = rows.copy()
        other["step"] = 0
        self.assertEqual(score_trace.compare(rows, other)["same_prefixes"], 2)
        other["task"][1] = 1
        self.assertEqual(score_trace.compare(rows, other)["same_prefixes"], 1)
        with self.assertRaises(ValueError):
            score_trace.compare(rows, np.concatenate([other, other]))
        with self.assertRaises(ValueError):
            score_trace.positions(self.rows)


if __name__ == "__main__":
    unittest.main()
