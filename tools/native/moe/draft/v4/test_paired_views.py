"""Two-view causal training and single-view deployment invariants."""
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path

import numpy as np
import torch

from dataset import Task, base
from paired_views import (MODES, CalibratedEncoder, fold, normalized_pair, score, select_views,
                          train_row, verify_identity)
from prefix_objective import predict
from objective import loss
from make_config import recipe
from test_v4 import example


class ViewTests(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(4112)
        torch.set_num_threads(1)
        self.shape = dict(vocab=64, width=64, embedding=32, key_dim=16, dropout=.12)
        self.net = CalibratedEncoder(**self.shape)
        self.left = example("cpu")
        self.other = torch.randn_like(self.left.features)
        self.stats = {m: (torch.randn(10240) * .2, torch.rand(10240) + .7) for m in MODES}
        self.selector = torch.arange(len(self.other)) % 2 == 0

    def test_mismatch_and_bad_mask(self):
        labels = np.arange(34)
        t = Task("dev", 0, labels, labels[:, None], np.ones((34, 1)), self.other.numpy())
        verify_identity(t, replace(t, features=self.left.features.numpy()))
        for data in (dict(task=1), dict(split="train"), dict(probs=np.zeros((34, 1))),
                     dict(chosen=labels[::-1]), dict(ids=labels[::-1, None]), dict(features=t.features[1:])):
            with self.assertRaises(ValueError):
                verify_identity(t, replace(t, **data))
        for mask in (self.selector.float(), self.selector[1:], self.selector[:, None]):
            with self.assertRaises(ValueError):
                select_views(self.other, self.other, mask)

    def test_projection_and_trainable_parameters(self):
        self.net.eval()
        item, penalty = train_row(self.net, self.left, self.other, self.stats, "paired", self.selector)
        a, b = normalized_pair(self.left.features, self.other, self.stats)
        expected = torch.tanh(self.net.norm(self.net.encode(select_views(a, b, self.selector))))
        actual = predict(self.net, item)[-1]
        torch.testing.assert_close(actual, expected)
        self.assertIsNone(self.net.center)
        self.assertIsNone(self.net._row_center)
        self.net.train()
        item, penalty = train_row(self.net, self.left, self.other, self.stats, "paired", self.selector)
        (loss(self.net, item, recipe("rank")["loss"], 12, .5) + .2*penalty).backward()
        for name, param in self.net.named_parameters():
            self.assertIsNotNone(param.grad, name)
            self.assertTrue(torch.isfinite(param.grad).all(), name)
        self.assertEqual(set(self.net.state_dict()), set(base.mm.build_model(self.shape).state_dict()))

    def test_future_rows_never_condition_the_past(self):
        self.net.eval()
        def run(cut):
            other, mask = self.other.clone(), self.selector.clone()
            base_task = example("cpu", cut)
            if cut is not None:
                other[cut:] *= -1
                mask[cut:] = ~mask[cut:]
            item = train_row(self.net, base_task, other, self.stats, "paired", mask)[0]
            return predict(self.net, item)[2]
        a, b = run(None), run(14)
        for p in range(5):
            torch.testing.assert_close(a[p, :14-p], b[p, :14-p])

    def test_exports_reproduce_each_input(self):
        self.net.eval()
        ids = np.arange(64, dtype="<i4")
        for view, mode in zip(("mean", "mix"), MODES, strict=True):
            item, _ = train_row(self.net, self.left, self.other, self.stats, view, self.selector)
            with self.assertRaises(ValueError):
                fold(self.net, self.shape, ids, self.stats, mode, 1, 4101)
            ref = predict(self.net, item)[2]
            result = score(self.net, [item], self.stats[mode])
            self.assertGreaterEqual(result["summary"]["delivery"], 1)
            state = fold(self.net, self.shape, ids, self.stats, mode, 1, 4101)
            with tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / "test.pt"
                torch.save(state, path)
                model = base.mm.load_best(path)[0]
                self.assertEqual(model.feature_source, mode)
                torch.testing.assert_close(predict(model, item)[2], ref, atol=.002, rtol=.005)
            self.assertIsNone(self.net.center)
            self.assertIsNone(self.net.gain)

    def test_bad_forward_clears_row_calibration(self):
        self.net.rows(self.stats, self.selector[1:])
        with self.assertRaises(ValueError):
            predict(self.net, self.left)
        self.assertIsNone(self.net._row_gain)
        self.assertIsNone(self.net.center)
        self.assertIsNone(self.net.gain)


if __name__ == "__main__":
    unittest.main()
