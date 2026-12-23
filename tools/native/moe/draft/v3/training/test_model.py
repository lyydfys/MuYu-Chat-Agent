import unittest

import torch
from model import RenewalGRU


class IndependentV3Test(unittest.TestCase):
    def test_random_model_scores_full_block_and_propagates_state(self):
        torch.manual_seed(9)
        m = RenewalGRU(64, embedding=16, width=32).eval()
        mapping = torch.full((256,), -1, dtype=torch.long)
        mapping[:64] = torch.arange(64)
        feat = torch.randn(3, 10240)
        token = torch.tensor(
            [[4, 5, 6, 7, 8], [9, 10, 11, 12, 13], [14, 15, 16, 17, 18]]
        )
        with torch.no_grad():
            out = m(feat, token, mapping)
            state = m.begin(feat)
            first, state1 = m.step(token[:, 0], state, mapping)
            second, state2 = m.step(token[:, 1], state1, mapping)
        self.assertEqual(out.shape, (3, 5, 64))
        self.assertTrue(torch.allclose(out[:, 0], first))
        self.assertFalse(torch.allclose(first, second))
        self.assertEqual(state2.shape, (3, 32))
        self.assertTrue(torch.isfinite(out).all())

    def test_unknown_input_has_a_stable_reserved_bucket(self):
        m = RenewalGRU(32, embedding=8, width=32)
        mapping = torch.full((80,), -1, dtype=torch.long)
        features = torch.randn(2, 10240)
        tokens = torch.tensor([3, 79])
        with torch.no_grad():
            a, _ = m.step(tokens, m.begin(features), mapping)
            tokens[:] = 63
            b, _ = m.step(tokens, m.begin(features), mapping)
        self.assertTrue(torch.allclose(a, b))


if __name__ == "__main__":
    unittest.main()
