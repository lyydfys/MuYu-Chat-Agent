import unittest

import numpy as np

import distill_sequence as ds


class SequenceDistillTest(unittest.TestCase):
    def test_block_expected_weights_later_rows_by_survival(self):
        p = np.array([[.8, .2], [.5, .5]], dtype=np.float32)
        q = np.array([[.6, .4], [.5, .5]], dtype=np.float32)
        value, overlaps = ds._block_expected(p, q, np.array([0, 1]))
        np.testing.assert_allclose(overlaps, [.8, 1.0])
        self.assertAlmostEqual(value, 1.6)

    def test_metrics_preserve_first_position_and_block_count(self):
        dtype = np.dtype([("task", "<i4"), ("step", "<i4"), ("accepted", "<i4"),
                          ("width", "<i4"), ("p", "<f4", 2)])
        rows = np.zeros(3, dtype=dtype)
        rows["task"] = [0, 0, 1]
        rows["step"] = [0, 1, 0]
        rows["accepted"] = [1, 1, 0]
        rows["width"] = 2
        rows["p"] = [[1, 0], [0, 1], [1, 0]]
        blocks = [np.array([0, 1]), np.array([2])]
        metric = ds.sequence_metrics(rows, rows["p"], blocks)
        self.assertEqual(metric["blocks"], 2)
        self.assertAlmostEqual(metric["expected"], 1.5)
        self.assertAlmostEqual(metric["first_overlap"], 1.0)

    def test_training_split_rejects_missing_task_groups(self):
        dtype = np.dtype([("task", "<i4"), ("step", "<i4"), ("accepted", "<i4"),
                          ("width", "<i4")])
        rows = np.zeros(2, dtype=dtype)
        rows["task"] = [0, 1]
        rows["step"] = 0
        rows["accepted"] = 0
        rows["width"] = 1
        with self.assertRaises(ValueError):
            ds.split(rows)


if __name__ == "__main__":
    unittest.main()
