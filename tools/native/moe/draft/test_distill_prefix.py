import unittest
import numpy as np
from scipy.special import softmax

import distill_prefix as dp
import rejection_trace as tr
import reranker as rr


def sample():
    rows = np.zeros(8, dtype=tr.RECORD)
    rows["width"] = 5
    rows["tokens"] = np.arange(16)
    rows["step"] = [0, 1, 2, 3, 4, 0, 0, 1]
    rows["task"] = [0]*6 + [1, 1]
    rows["accepted"] = [5]*5 + [0, 1, 1]
    rng = np.random.default_rng(18)
    rows["score"] = rng.normal(15., .4, (8, 16))
    rows["q"] = softmax(rows["score"] / dp.TEMP, axis=1)
    rows["p"] = .85 * rng.dirichlet(np.ones(16), size=8)
    rows["prefix"][:] = -1
    rows["prefix"][:, -10:] = rng.integers(0, 16, (8, 10))
    return rows


class R02Tests(unittest.TestCase):
    def test_end_to_end_gradient_with_divergence(self):
        rng = np.random.default_rng(73)
        policy = dp.Policy(sample())
        p = rng.uniform(-.1, .1, rr.PARAMS)
        value, gradient = policy.objective(p, .7)
        self.assertTrue(np.isfinite(value))
        for _ in range(8):
            d = rng.standard_normal(p.size)
            right = policy.objective(p + d * 1.e-6, .7)[0]
            left = policy.objective(p - d * 1.e-6, .7)[0]
            self.assertAlmostEqual(gradient @ d, (right-left) / 2.e-6, places=6)

    def test_reject_missing_hook_or_changed_temperature(self):
        rows = sample()
        rows["score"][3, 0] += 5
        with self.assertRaises(ValueError):
            dp.Policy(rows)

    def test_keeps_selection_and_training_separate(self):
        a = dp.Policy(sample())
        test = sample()
        test["p"][:] = np.flip(test["p"], axis=1)
        b = dp.Policy(test)
        fit = dp.fit(a, [a, b], 73, .2, epochs=10)
        swapped = dp.fit(a, [b, a], 73, .2, epochs=10)
        self.assertEqual([r["encoded"] for r in fit], [r["encoded"] for r in swapped])
        self.assertNotEqual(fit[-1]["dev"][0]["base"], fit[-1]["dev"][1]["base"])
        self.assertNotEqual(fit[-1]["encoded"], fit[0]["encoded"])


if __name__ == "__main__":
    unittest.main()
