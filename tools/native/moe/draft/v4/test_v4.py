"""Regression checks for causality, masked selector gradients and folded weights."""
from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

import numpy as np
import torch

from dataset import Task, base
from diagnostics import top_mass
from make_config import recipe, validate
from objective import conditional_rank, loss, schedule
from prefix_objective import prepare, predict


def example(device, change_after=None):
    rng = np.random.default_rng(91)
    n = 34
    x = rng.normal(size=(n, 10240)).astype("f")
    ids = rng.integers(0, 64, size=n, dtype="<i4")
    ids[[3, 5, 8]] = 917
    if change_after is not None:
        x[change_after:] *= -1
        ids[change_after:] = 1251
    mapping = np.full(248320, -1, dtype="<i4")
    mapping[:64] = np.arange(64)
    task = Task("train", 2, ids, ids[:, None], np.ones((n, 1), dtype="f"), x)
    return prepare(task, mapping, 64, device)


class Checks(unittest.TestCase):
    def setUp(self):
        torch.set_num_threads(2)
        torch.manual_seed(98)
        self.device = "cuda" if torch.cuda.is_available() else "cpu"
        self.shape = dict(vocab=64, width=64, embedding=32, key_dim=16, dropout=0.15)
        self.model = base.mm.build_model(self.shape).to(self.device)

    def test_prefix_causal_with_repeats_and_unknown(self):
        self.model.eval()
        original = predict(self.model, example(self.device))[2]
        altered = predict(self.model, example(self.device, 14))[2]
        for p in range(5):
            torch.testing.assert_close(original[p, :14-p], altered[p, :14-p])
        self.assertEqual(float(original[0, :3, 67].detach().max()), 0)
        self.assertGreater(float(original[0, 3, 67].detach()), 0)
        torch.testing.assert_close(original.sum(-1), torch.ones_like(original[..., 0]))
        torch.testing.assert_close(top_mass(original, 64).sum(-1), torch.ones_like(original[..., 0]))

    def test_mask_ignores_missing_and_padding(self):
        q = torch.tensor([[[.6, .3, .1], [.6, .3, .1], [.6, .3, .1]]], requires_grad=True)
        value = conditional_rank(q, torch.tensor([[1, 2, 0]]), torch.tensor([[True, True, False]]),
                                 torch.ones(1, 1), 2)
        self.assertAlmostEqual(float(value.detach()), np.log(3), places=5)
        value.backward()
        self.assertTrue((q.grad[0, 1:] == 0).all())
        self.assertLess(q.grad[0, 0, 1], 0)
        self.assertEqual(q.grad[0, 0, 2], 0)

    def test_rank_schedule_and_config(self):
        cfg = validate(recipe("rank"))
        self.assertEqual(schedule(cfg["loss"], "rank", 3, 1), 0)
        self.assertAlmostEqual(schedule(cfg["loss"], "rank", 5, 1), 0.3)
        self.assertEqual(schedule(cfg["loss"], "rank", 10, 1), 0.6)
        cfg["initialization"]["parent_checkpoint"] = "unrelated"
        with self.assertRaises(ValueError):
            validate(cfg)

    def test_gradient_and_reload(self):
        model = self.model
        item = example(self.device)
        model.center = torch.randn(10240, device=self.device) * 0.12
        model.gain = 0.8 + torch.rand(10240, device=self.device) * 0.4
        optimizer = torch.optim.AdamW(model.parameters(), lr=0.001, fused=self.device == "cuda")
        objective = loss(model, item, recipe("rank")["loss"], 12, 0.5)
        objective.backward()
        for name, parameter in model.named_parameters():
            self.assertIsNotNone(parameter.grad, name)
            self.assertTrue(torch.isfinite(parameter.grad).all(), name)
        optimizer.step()
        model.eval()
        reference = predict(model, item)[2]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "check.pt"
            payload = base.mm.folded_payload(model, np.arange(64, dtype="<i4"), self.shape,
                                             1, 98, base.mm.TRANSITION_ARCH)
            torch.save(payload, path)
            reload_model = base.mm.load_best(path)[0].to(self.device)
            actual = predict(reload_model, item)[2]
        torch.testing.assert_close(reference, actual, atol=0.002, rtol=0.005)
        print("forward/backward/reload", self.device, "max abs", float((actual-reference).abs().max().detach()))


if __name__ == "__main__":
    unittest.main()
