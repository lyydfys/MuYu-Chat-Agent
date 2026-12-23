import unittest

import numpy as np
from scipy.special import softmax

from calibrate import digest, TEMP
import distill_recall as distill
import recall_model as model
import recall_projection as projection
import recall_trace as recall
import reranker as rr


class RecallTest(unittest.TestCase):
    def setUp(self):
        x = self.rows = np.zeros(1, dtype=recall.RECORD)
        x["local"] = np.arange(64)
        x["global"] = np.arange(64) + 200000
        x["pool_unary"] = -np.arange(64)
        x["conditional"] = -np.arange(64)
        x["conditional"][0, 63] = 1.
        chosen = [63, *range(15)]
        x["tokens"] = x["global"][:, chosen]
        x["score"] = x["conditional"][:, chosen]
        x["unary"] = x["pool_unary"][:, chosen]
        x["q"] = softmax(x["score"] / TEMP, axis=1)
        x["target_probs"][0, :3] = [.5, .25, .25]
        x["target_ids"][0, :3] = [200063, 200019, 42]
        x["p"][0, 0] = .5

    def test_pool_recall_and_outside_mass(self):
        recall.validate_pool(self.rows)
        stats = recall.fixed_pool(self.rows)
        self.assertEqual(stats["unary16"]["coverage"], 0.)
        self.assertEqual(stats["conditional16"]["coverage"], .5)
        self.assertEqual(stats["conditional32"]["coverage"], .75)
        self.assertEqual(stats["conditional64"]["coverage"], .75)

    def test_corrupt_and_unselected_input(self):
        for field, idx, value in (
                ("local", 50, .25), ("global", 45, -1), ("global", 61, 200010),
                ("pool_unary", 19, np.nan), ("condition", 253, np.inf),
                ("score", 0, 3.), ("conditional", 33, 5.), ("tokens", 0, 200001)):
            x = self.rows.copy()
            x[field][0, idx] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                recall.validate_pool(x)

    def test_aligned_and_versioned_metadata(self):
        entry, count = model.metadata()
        self.assertEqual((len(entry), count), (64, 1))
        weights = np.zeros(rr.PARAMS)
        entry, count = model.metadata(rr.encode(weights, version="R02"))
        self.assertEqual((len(entry) % 32, count), (0, 3))
        with self.assertRaises(ValueError):
            model.metadata(rr.encode(weights))

    def test_training_excludes_holdout(self):
        self.assertEqual(digest(recall.FIXTURE), recall.FIXTURE_HASH)
        text = recall.FIXTURE.read_text(encoding="utf-8").splitlines()
        self.assertEqual(len(text), 12)
        self.assertEqual(len(set(map(recall.tr.identity, text))), 12)
        for i, row in enumerate(text):
            self.assertEqual(row.count("\t"), 2 if i % 4 == 3 else 0)
        x = self.rows.repeat(9)
        x["task"] = np.arange(9)
        x["width"] = 5
        with self.assertRaisesRegex(ValueError, "train"):
            distill.split(x)
        splits = distill.split(x[:8])
        self.assertEqual(splits["train"][0]["task"].tolist(), [0, 1, 2, 3])
        self.assertEqual(splits["dev"][0]["task"].tolist(), [4, 5, 6, 7])

    def test_recall_bound_counts_only_possible_outside_tokens(self):
        mapping = np.r_[np.arange(64) + 200000, 42]
        basis = np.eye(256, 32, dtype="f4")
        head = np.zeros((len(mapping), 32), dtype="f4")
        self.rows["condition"][0, 0] = 1
        low = projection.evaluate(self.rows, mapping, basis, head)
        self.assertEqual(low["max_additional_mass_beyond_pool"], 0.)
        head[-1, 0] = 64
        high = projection.evaluate(self.rows, mapping, basis, head)
        self.assertEqual(high["max_additional_mass_beyond_pool"], .25)
        self.assertEqual(high["known16_coverage"], 0.)
        self.assertEqual(high["coverage_upper_bound"], .25)
        with self.assertRaisesRegex(ValueError, "train split"):
            projection.project(self.rows, mapping, head, 1.)


if __name__ == "__main__":
    unittest.main()
