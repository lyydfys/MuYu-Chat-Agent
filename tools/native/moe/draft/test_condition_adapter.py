import unittest
import numpy as np

import condition_adapter as adapter
import recall_trace as trace


class ConditionAdapterTest(unittest.TestCase):
    def setUp(self):
        self.rows = np.zeros(8, dtype=trace.RECORD)
        self.rows["task"] = np.arange(8)
        self.rows["global"] = np.arange(64)
        self.rows["condition"][:, 0] = 1
        self.targets = np.zeros((8, 64), dtype="f4")
        self.targets[:, 63] = .8
        self.vectors = np.zeros((8, 64, 256), dtype="f4")
        self.vectors[:, 63, 0] = 1
        self.inputs = self.rows["condition"], self.vectors, self.targets

    def test_late_candidate_survives_projection_and_missing_mass_stays_missing(self):
        left = np.eye(256, 32, dtype="f4")
        right = 30 * left.T
        zero = adapter.scores(self.rows, self.inputs, left, right * 0)
        self.assertEqual(adapter.measure(self.rows, zero, self.targets)["coverage"], 0.)
        projected = adapter.scores(self.rows, self.inputs, left, right)
        self.assertAlmostEqual(adapter.measure(self.rows, projected, self.targets)["macro"], .8)

    def test_fit_uses_training_rows_only_and_saves_fp16(self):
        (metric, step, left, right), curve = adapter.fit(self.rows, self.inputs, 42)
        self.assertGreater(step, 0)
        self.assertGreater(metric["macro"], curve[0])
        self.assertTrue(np.array_equal(left, left.astype("f2").astype("f4")))
        self.assertTrue(np.array_equal(right, right.astype("f2").astype("f4")))
        self.targets[:4] = 0
        self.assertEqual(adapter.fit(self.rows, self.inputs, 42)[0][1], 0)

    def test_holdout_cannot_enter_training(self):
        self.rows["task"][7] = 8
        with self.assertRaises(ValueError):
            adapter.fit(self.rows, self.inputs, 42)
