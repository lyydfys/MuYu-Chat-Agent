import unittest

import numpy as np

from calibrate import K, RECORD
from shortlist import EOS, SIZES, VOCAB, coverage, select


class ShortlistTest(unittest.TestCase):
    def setUp(self):
        self.x = np.zeros(18, dtype=RECORD)
        self.x["task"] = np.arange(18)
        self.x["pred"] = 177001 + np.arange(18)
        self.x["tokens"] = np.arange(K) + 180000 + 32 * np.arange(18)[:, None]
        self.x["p"][:, 1] = 1

    def test_no_heldout_data_leaks(self):
        before = select(self.x, 32768)
        self.x["tokens"][12:] += 1000
        self.x["pred"][12:] += 2000
        np.testing.assert_array_equal(before, select(self.x, 32768))
        np.testing.assert_array_equal(before, select(self.x[:12], 32768))
        scores = coverage(self.x, before)
        self.assertEqual(scores["train"]["retained_teacher_mass_on_original_support"], 1)
        self.assertEqual(scores["validation"]["predecessors"], 0)
        self.assertEqual(scores["test"]["retained_teacher_mass_on_original_support"], 0)

    def test_full_training_support_and_unique_mapping(self):
        for size in SIZES:
            ids = select(self.x, size)
            self.assertEqual(len(ids), size)
            self.assertEqual(ids.dtype, np.dtype("<i8"))
            self.assertTrue(np.all(np.diff(ids) > 0))
            self.assertTrue(np.all(np.isin(self.x["tokens"][:12], ids)))
            self.assertIn(EOS, ids)
            self.assertLess(ids[-1], VOCAB)

    def test_incomplete_or_bad_inputs(self):
        with self.assertRaises(ValueError):
            select(self.x[:11], 32768)
        with self.assertRaises(ValueError):
            select(self.x, 5000)
        self.x["tokens"][4, 0] = VOCAB
        with self.assertRaises(ValueError):
            select(self.x, 32768)


if __name__ == "__main__":
    unittest.main()
