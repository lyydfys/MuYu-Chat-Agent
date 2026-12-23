import unittest
import numpy as np

import selector_rank as rank
from rejection_trace import RECORD


class RankDistillationTest(unittest.TestCase):
    def test_local_and_target_ids_remain_distinct(self):
        ids = np.array([6, 0, 4], dtype="i8")
        inverse = rank.index_map(ids, 8)
        np.testing.assert_array_equal(inverse, [1, -1, -1, -1, 2, -1, 0, -1])
        for invalid in ([1, 1], [-1, 1], [0, 8], [1., 2.], []):
            with self.assertRaises(ValueError):
                rank.index_map(np.asarray(invalid), 8)

    def test_task_balance_and_forbidden_dev(self):
        rows = np.zeros(7, dtype=RECORD)
        rows["task"] = [0, 0, 0, 0, 1, 2, 3]
        rows["q"] = 1 / 16
        rows["p"] = 1 / 16
        weights = rank.weights(rows)
        np.testing.assert_allclose(weights[:4].sum(), weights[4].sum())
        rows["task"][0] = 4
        with self.assertRaises(ValueError):
            rank.weights(rows)

    def test_only_informative_channel_and_shift_invariance(self):
        data = np.zeros(8, dtype=RECORD)
        data["task"] = np.arange(8) % 4
        data["q"] = 1 / 16
        data["gate"] = 1.
        a = np.ones((8, 256), dtype="f4")
        b = np.ones((8, 16, 256), dtype="f4")
        b[:, :, 109] = np.arange(16)
        channels = rank.select_channels(data, a, b, 64)
        self.assertEqual(channels[0], 109)
        self.assertEqual(len(set(channels)), 64)
        weights = rank.weights(data)
        np.testing.assert_allclose(rank.centered(b, weights), rank.centered(b + 3., weights), atol=1.e-6)

    def test_missing_mass_is_never_renormalized(self):
        rows = np.zeros(4, dtype=RECORD)
        rows["task"] = np.arange(4)
        rows["q"] = 1 / 16
        rows["p"] = .5 / 16
        metrics = rank.metrics(rows, rows["score"])
        self.assertAlmostEqual(metrics["macro_overlap"], .5)
        self.assertAlmostEqual(metrics["mean_tv_to_baseline"], 0.)
        with self.assertRaises(ValueError):
            rank.metrics(rows, np.full_like(rows["score"], np.nan))


if __name__ == "__main__":
    unittest.main()
