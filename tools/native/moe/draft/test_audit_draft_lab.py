import unittest

import numpy as np

import audit_draft_lab as lab
from reranker import CODE


class DraftLabTest(unittest.TestCase):
    def test_horizon_integrates_conditional_mass_not_argmax(self):
        p = np.array([[.9, .1], [.5, .25]])
        q = np.array([[.75, .25], [.75, .25]])
        table = lab.horizon_table(p, q)
        self.assertAlmostEqual(table["mean"], .8)
        self.assertAlmostEqual(table["rates"][4], .7)
        self.assertAlmostEqual(table["rates"][8], 1.25 / 1.5)
        self.assertIsNone(table["rates"][0])
        with self.assertRaises(ValueError):
            lab.horizon_table(p, q * .5)

    def test_shortlist_is_absolute_and_injective(self):
        ids = np.array([4, 1, 7], dtype="<i8")
        np.testing.assert_array_equal(lab.inverse(ids, 9), [-1, 1, -1, -1, 0, -1, -1, 2, -1])
        for bad in ([5, 1, 5], [-1], [9]):
            with self.assertRaises(ValueError):
                lab.inverse(np.array(bad, dtype="<i8"), 9)

    def test_copy_requires_a_complete_unambiguous_prior_span(self):
        for width in range(1, 8):
            suffix = list(range(1, width + 9))
            continuation = list(range(100, 100 + width))
            committed = suffix + continuation + suffix[:-1]
            self.assertEqual(lab.proposal(committed, suffix[-1], width), tuple(continuation))
            conflict = suffix + [200] * width + committed
            self.assertIsNone(lab.proposal(conflict, suffix[-1], width))
            self.assertIsNone(lab.proposal(suffix[:-1], suffix[-1], width))
            self.assertIsNone(lab.proposal(committed, 600, width))

    def test_weak_repeat_cannot_vote_for_a_short_history_copy(self):
        for width in range(1, 8):
            minimum = 4 + width
            context = list(range(1000, 1000 + minimum + 2))
            pending = 77
            continuation = list(range(2000, 2000 + width))
            committed = context + [pending] + continuation
            committed += list(range(3000, 3000 + width + 2))
            committed += context[-(minimum - 2):] + [pending] + continuation + context
            self.assertIsNone(lab.proposal(committed, pending, width))

            committed = context + [pending] + continuation
            committed += list(range(3000, 3000 + width + 2))
            committed += context[-(minimum - 1):] + [pending] + continuation + context
            self.assertEqual(lab.proposal(committed, pending, width), tuple(continuation))

    def test_reconstructs_hidden_bonus_and_excludes_prompt(self):
        records = np.zeros(4, dtype=CODE)
        records["step"] = (0, 1, 2, 0)
        records["prefix"] = -1
        for row, n in zip(records, (3, 4, 5, 7)):
            row["prefix"][-n:] = np.arange(n)
            row["pred"] = n - 1
        self.assertEqual(lab.generated(records), ([2, 3, 4, 5, 6], [0, 1, 2, 4]))
        records["prefix"][3, -3] = 8
        with self.assertRaises(ValueError):
            lab.generated(records)

    def test_outside_support_mass_is_bounded_not_dropped(self):
        suffix = list(range(1, 12))
        continuation = [10, 12, 13]
        tokens = suffix + continuation + suffix + continuation
        rows = np.zeros(len(tokens), dtype=CODE)
        rows["tokens"] = np.arange(100, 116)
        rows["p"][:, 0] = .75
        rows["prefix"] = -1
        for i, row in enumerate(rows):
            row["prefix"][-i - 1:] = tokens[:i + 1]
            row["pred"] = tokens[i]
        result = lab.diagnose_history(rows)
        self.assertEqual(result["copy_first_overlap_bounds"], [0., .25])
        self.assertGreaterEqual(result["full_copies"], 1)


if __name__ == "__main__":
    unittest.main()
