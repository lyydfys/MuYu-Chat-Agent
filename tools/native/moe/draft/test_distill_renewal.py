import unittest
import numpy as np
import distill_renewal as dr
import reranker as rr


def fixture(n, seed):
    rng = np.random.default_rng(seed)
    ids = np.tile(np.arange(16), (n, 1))
    probs = rng.dirichlet(np.ones(16), size=n)
    tokens = np.r_[5, rng.integers(0, 16, size=n)]
    prefix = np.full(1024, -1, dtype="i4")
    prefix[-3:] = [1, 6, 5]
    candidates = np.tile(ids[:, None], (1, 5, 1))
    scores = rng.normal(13., .6, candidates.shape)
    return prefix, tokens, ids, probs, candidates, scores


class TestRenewalFit(unittest.TestCase):
    def test_gradient_against_finite_differences_through_all_origins(self):
        batch = dr.Batch([dr.Sequence(*fixture(9, 42)), dr.Sequence(*fixture(15, 18))])
        rng = np.random.default_rng(29)
        p = rng.normal(0., .12, rr.PARAMS)
        for kl, ce in ((0., 0.), (.2, .35)):
            v, gradient = batch.objective(p, kl, ce)
            self.assertTrue(np.isfinite(v))
            for _ in range(6):
                direction = rng.normal(size=rr.PARAMS)
                d = direction * 1.e-6
                check = (batch.objective(p+d, kl, ce)[0] - batch.objective(p-d, kl, ce)[0]) / 2.e-6
                self.assertAlmostEqual(gradient @ direction, check, places=6)

    def test_candidate_inputs_cannot_see_current_output_or_later_tokens(self):
        data = fixture(17, 12)
        baseline = dr.Sequence(*data)
        data[1][6:] = 15
        data[3][:] = 1./16
        changed = dr.Sequence(*data)
        same = np.arange(17)[:, None] + np.arange(5) < 6
        self.assertTrue(np.array_equal(baseline.x[same], changed.x[same]))
        self.assertFalse(np.array_equal(baseline.x[~same], changed.x[~same]))

    def test_missing_target_and_duplicate_support(self):
        data = fixture(7, 2)
        data[1][1] = 16
        with self.assertRaises(ValueError):
            dr.Sequence(*data)
        data = fixture(5, 4)
        data[4][0, 2, 0] = 1
        with self.assertRaises(ValueError):
            dr.Sequence(*data)


if __name__ == "__main__":
    unittest.main()
