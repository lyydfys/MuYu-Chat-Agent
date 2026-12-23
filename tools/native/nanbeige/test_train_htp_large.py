import unittest
import torch
from train_htp_large import align, features


class PendingTokenTest(unittest.TestCase):
    def test_prefill_and_final_decision(self):
        states = torch.randn(3, 2, 5)
        pending, labels = align(states, [11, 22, 33, 166101])
        self.assertEqual(pending.tolist(), [11, 22, 33])
        self.assertEqual(labels.tolist(), [22, 33, 166101])
        emb = torch.eye(3)
        x = features((states, pending, labels), emb, '01')
        self.assertTrue(torch.equal(x[:, :3], emb))
        self.assertTrue(torch.equal(x, features((states, pending, None), emb, '01')))

    def test_reject_off_by_one(self):
        with self.assertRaises(ValueError):
            align(torch.zeros(3, 2, 5), [11, 22, 33])
        with self.assertRaises(ValueError):
            align([], [166101])


if __name__ == '__main__':
    unittest.main()

