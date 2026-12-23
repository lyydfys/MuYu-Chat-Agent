"""Error analysis partitions, directional comparisons and identity checks."""
import tempfile
import unittest
from pathlib import Path

import numpy as np

from evaluate_views import contrast, verify_files
from feature_panel import digest
from rank_diagnostic import groups


class RankTests(unittest.TestCase):
    def test_partition_and_no_future_repetitions(self):
        seq = np.array([1, 3, 1, 3, 4, 4, 1])
        counts = np.array([0, 3, 0, 105, 11])
        masks = groups(seq, counts)
        np.testing.assert_array_equal(masks["repeated_transition"], [0, 0, 1, 0, 0, 0])
        np.testing.assert_array_equal(masks["new_word"], [1, 0, 0, 1, 0, 0])
        for keys in (("new_word", "repeated_word", "repeated_transition"), ("unseen","rare","medium","common")):
            np.testing.assert_array_equal(sum(masks[k].astype(int) for k in keys), np.ones(6))
        for k, short in groups(seq[:5], counts).items():
            np.testing.assert_array_equal(short, masks[k][:4])

    def test_comparison_tracks_matched_units_only(self):
        reference = [dict(task=i, tokens=65, delivery=1.125) for i in range(5)]
        change = [dict(row, delivery=1.5) for row in reference]
        single = dict(seed=1, reference=reference, paired=change)
        result = contrast([single, dict(single, seed=2)])
        self.assertTrue(result["improved"])
        self.assertEqual(5, result["delta"]["tasks"])
        self.assertEqual(result["delta"]["ci95"], [.375, .375])
        worse = [dict(row, delivery=1.0) for row in reference]
        self.assertFalse(contrast([single, dict(single, seed=2, paired=worse)])["improved"])
        for bad in ([single, single], [dict(single, paired=change[::-1])],
                    [dict(single, paired=change[1:])], [dict(single, reference=[])]):
            with self.assertRaises(ValueError):
                contrast(bad)

    def test_files_fail_closed_on_drift(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            f = root/"a.pt"
            f.write_bytes(b"abc")
            record = {"a.pt": digest(f)}
            verify_files(root, record, {"a.pt"})
            f.write_bytes(b"abd")
            with self.assertRaises(ValueError):
                verify_files(root, record, {"a.pt"})
            with self.assertRaises(ValueError):
                verify_files(root, {}, {"a.pt"})


if __name__ == "__main__":
    unittest.main()
