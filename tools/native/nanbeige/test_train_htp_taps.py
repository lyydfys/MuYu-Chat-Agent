import unittest

import torch

from train_htp_taps import features, score, solve


class TapHeadTest(unittest.TestCase):
    def test_future_is_not_a_feature(self):
        states = torch.arange(24.).reshape(3, 2, 4)
        pending = torch.tensor([0, 1, 2])
        emb = torch.eye(4)
        a = features((states, pending, None, None), emb, '01')
        b = features((states, pending, [2, 3, 1], [0, 1, 2]), emb, '01')
        self.assertTrue(torch.equal(a, b))
        self.assertEqual(a.shape, (3, 12))
        self.assertTrue(torch.equal(features((states, pending, None, None), emb, ''), emb[:3]))

    def test_ridge_and_fixed_budget(self):
        emb = torch.eye(32)
        x = emb[:4]
        y = torch.arange(4)
        draft = torch.arange(16, 32).repeat(4, 1)
        head = solve(x, x, 1.)
        m = score(head, x, emb, (None, None, y, draft))
        self.assertEqual(m['top1'], 4)
        self.assertEqual(m['extra'], 4)
        self.assertEqual(m['combined16'], 4)
        self.assertEqual(m['draft16'], 0)


if __name__ == '__main__':
    unittest.main()

