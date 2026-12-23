import unittest

import numpy as np

from gqa_probe import reference


class GroupedAttentionTest(unittest.TestCase):
    def test_matches_independent_heads(self):
        x = np.random.default_rng(123).standard_normal((8, 6 + 2 * 128, 128)).astype("<f4")
        result = reference(x)
        for group in range(8):
            for head in range(6):
                keys = x[group, 6:134].astype(np.float64)
                values = x[group, 134:]
                scores = keys.dot(x[group, head]) / np.sqrt(128)
                probs = np.exp(scores - scores.max())
                expected = (probs / probs.sum()).dot(values)
                np.testing.assert_allclose(result[group, head], expected, atol=1e-6)


if __name__ == "__main__":
    unittest.main()
