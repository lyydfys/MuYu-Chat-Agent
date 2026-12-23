import unittest

import numpy as np

from prefix_yield import PrefixYield

FIELDS = [(name, "i4") for name in ("task", "width", "accepted", "step", "proposal")]
FIELDS += [("tokens", "i4", 3), ("p", "f8", 3), ("q", "f8", 3)]


def branch(x):
    rows = np.zeros(1 if x < 0 else 2, dtype=FIELDS)
    rows["tokens"] = [0, 1, 2]
    rows["width"] = 2
    rows["step"] = np.arange(len(rows))
    rows["accepted"] = len(rows) - 1
    rows["proposal"][0] = max(x, 0)
    rows["p"][0] = [.35, .45, .10]  # 0.10 is outside the draft
    rows["q"][0] = [.15, .55, .30]
    if x >= 0:
        rows["p"][1] = [.6, .2, .1] if x == 0 else [.1, .7, .05]
        rows["q"][1] = [.4, .3, .3]
    return rows


class PrefixTest(unittest.TestCase):
    def test_enumeration_of_accepted_paths_with_terminal_and_off_list_mass(self):
        # Token 2 terminates. Rejection or accepting token 2 logs no second row.
        # Different x changes the second target; the two factors are not independent.
        rng = np.random.default_rng(34)
        for _ in range(128):
            a, b, c = rng.dirichlet(np.ones(3), size=3)
            values = []
            for x, y, mass in ((-1, None, .4), (0, b, .15), (1, c, .45)):
                scorer = PrefixYield(branch(x), [2])
                q = np.array([a] if x < 0 else [a, y])
                values.append(mass * scorer.report(q)["estimate"])
            expected = min(a[0], .35) * (1 + min(.6, b[0]) + min(.2, b[1]))
            expected += min(a[1], .45) * (1 + min(.1, c[0]) + min(.7, c[1]))
            self.assertAlmostEqual(sum(values), expected, places=12)

    def test_gradient_through_predecessors_and_unequal_groups(self):
        rows = np.concatenate([branch(0), branch(-1), branch(1)])
        rows["task"][-2:] = 1
        scorer = PrefixYield(rows, [2])
        rng = np.random.default_rng(18)
        q = rng.dirichlet(np.ones(3), size=len(rows))
        delta, grad = scorer.value_gradient(q)
        self.assertAlmostEqual(delta, scorer.report(q)["delta"], places=12)
        self.assertEqual(scorer.value_gradient(scorer.q)[0], 0.)
        for j in range(10):
            d = rng.normal(size=q.shape)
            d -= d.mean(axis=1, keepdims=True)
            plus = scorer.report(q + d * 1.e-7)["estimate"]
            minus = scorer.report(q - d * 1.e-7)["estimate"]
            self.assertAlmostEqual((plus - minus) / 2.e-7, float(np.sum(d * grad)), places=7)

    def test_no_weight_clipping_and_zero_reach(self):
        rows = branch(0)
        rows["q"][0] = [1.e-5, .5, .49999]
        scorer = PrefixYield(rows, [2])
        q = rows["q"].copy()
        q[0] = [.2, .5, .3]
        self.assertAlmostEqual(scorer.report(q)["effective_counts"][1]["max_weight"], 20000.)
        q[0] = [0., .7, .3]
        self.assertAlmostEqual(scorer.report(q)["estimate"], .45)
        self.assertTrue(np.isfinite(scorer.value_gradient(q)[1]).all())

    def test_reject_incomplete_block_wrong_support_and_eog_parent(self):
        rows = branch(0)
        with self.assertRaises(ValueError):
            PrefixYield(rows[:1], [2])
        with self.assertRaises(ValueError):
            PrefixYield(rows, [0])
        rows["q"][1] = [0., .5, .5]
        scorer = PrefixYield(rows, [2])
        with self.assertRaises(ValueError):
            scorer.report(np.full((2,3), 1 / 3))
        with self.assertRaises(ValueError):
            scorer.value_gradient(rows["q"] * .7)


if __name__ == "__main__":
    unittest.main()
