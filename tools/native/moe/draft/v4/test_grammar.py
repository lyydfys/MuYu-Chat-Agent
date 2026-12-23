"""Reject snippet leakage and mismatched training versus deployment GRU weights."""
import unittest

import numpy as np
import torch

from fit_grammar import WINDOW, windows, share_cell, prior_loss, base
from grammar_corpus import generate


class GrammarTests(unittest.TestCase):
    def test_causal_windows_stop_at_each_record(self):
        ids = np.arange(50, dtype="<i4")
        ids[40:] = -1
        batches = windows([np.full(100, i, dtype="<i4") for i in (1, 2, 49)], ids, 40)
        self.assertEqual(batches.shape, (4, WINDOW + 1))
        self.assertTrue((batches.max(axis=1) == batches.min(axis=1)).all())
        self.assertEqual(set(batches[:, 0]), {1, 2})
        self.assertEqual(list(generate(24)), list(generate(24)))

    def test_grammar_gru_reuses_deployment_cell(self):
        torch.manual_seed(1)
        torch.set_num_threads(2)
        m = base.mm.build_model(dict(vocab=40, width=64, embedding=32, key_dim=16, dropout=.12))
        rnn = share_cell(m)
        for name, parameter in m.cell.named_parameters():
            self.assertIs(parameter, getattr(rnn, name + "_l0"))
        seq = torch.randint(40, (3, WINDOW+1))
        prior_loss(m, rnn, seq).backward()
        self.assertGreater(m.cell.weight_ih.grad.abs().sum().item(), 0)
        self.assertIsNone(m.encode.weight.grad)
        tokens = m.embed(seq)
        actual = rnn(tokens)[0]
        h = torch.zeros(3, 64)
        for i in range(len(tokens[0])):
            h = m.cell(tokens[:, i], h)
            torch.testing.assert_close(h, actual[:, i])


if __name__ == "__main__":
    unittest.main()
