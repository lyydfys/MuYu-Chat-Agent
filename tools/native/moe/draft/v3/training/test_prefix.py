import sys
import unittest
from pathlib import Path

import numpy as np
import torch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from data import Task
from fit_prefix_wave4 import wave4
from fit_wave3_renewal import plateau, selection_value
from induction import TransitionGRU
from prefix_model import PrefixGRU, merge, tap_norm
from prefix_objective import (
    center_from_train,
    folded_weights,
    loss,
    predict,
    prepare,
    replay,
)
from profile_calibration import GRID, observed_grid, search


def example(tokens, features):
    ids = np.asarray(tokens, dtype="i4")
    task = Task("fixture", 0, ids, ids[:, None], np.ones((len(ids), 1), "f4"), features)
    local = np.full(128, -1, dtype="i4")
    local[:32] = np.arange(32)
    return prepare(task, local, 32, "cpu")


class PrefixTest(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(812)
        self.model = PrefixGRU(32, width=48, embedding=16, key_dim=8).eval()
        self.tokens = [1, 2, 80, 1, 2, 80, 3, 80, 91, 10, 9, 4, 11]
        self.features = (
            np.random.default_rng(12)
            .normal(size=(len(self.tokens), 10240))
            .astype("f4")
        )

    def test_hidden_rows_after_origin_and_tokens_after_proposed_prefix_are_invisible(
        self,
    ):
        ref = example(self.tokens, self.features)
        q = predict(self.model, ref)[2]
        for step in range(5):
            x = self.features.copy()
            x[5:] *= -6
            t = self.tokens.copy()
            t[5 + step :] = [101] * len(t[5 + step :])
            changed = predict(self.model, example(t, x))[2]
            torch.testing.assert_close(q[step, 4], changed[step, 4], atol=1e-7, rtol=0)

    def test_repeated_oov_copy_mass_and_probability_conservation(self):
        item = example(self.tokens, self.features)
        gen, copies, q, *_ = predict(self.model, item)
        self.assertEqual(q[0, 1, item.local[2]], 0.0)
        self.assertGreater(q[0, 2, item.local[2]], 0.0)
        self.assertEqual(q[0, 6, item.local[2]], copies[0, 6, [2, 5]].sum())
        torch.testing.assert_close(q.sum(-1), torch.ones_like(q[..., 0]))
        with self.assertRaises(ValueError):
            merge(gen, copies[..., :-1], item.local)

    def test_teacher_tap_rescaling_does_not_change_features(self):
        x = torch.as_tensor(self.features)
        rescaled = x.reshape(-1, 5, 2048) * torch.arange(1, 6)[None, :, None]
        torch.testing.assert_close(tap_norm(x), tap_norm(rescaled.flatten(1)))

    def test_loss_is_finite_for_missing_and_repeated_tokens(self):
        item = example(self.tokens, self.features)
        objective = loss(self.model, item, 3.0)
        objective.backward()
        for name, parameter in self.model.named_parameters():
            self.assertIsNotNone(parameter.grad, name)
            self.assertTrue(torch.isfinite(parameter.grad).all(), name)
        observed = replay(self.model, [item])
        self.assertTrue(1 <= observed["delivery"] <= 6)
        self.assertTrue(0 < observed["first_overlap"] < 1)

    def test_folded_context_matches_training_only_centering(self):
        item = example(self.tokens, self.features)
        center_from_train(self.model, [item])
        initial = predict(self.model, item)[2].detach()
        loss(self.model, item, 1.0, 0.35).backward()
        self.assertTrue(torch.isfinite(self.model.encode.weight.grad).all())
        deployed = PrefixGRU(32, width=48, embedding=16, key_dim=8).eval()
        deployed.load_state_dict(folded_weights(self.model))
        restored = predict(deployed, item)[2]
        torch.testing.assert_close(initial, restored, rtol=0.005, atol=0.001)

    def test_transition_memory_has_no_future_and_trains_all_addresses(self):
        self.model = TransitionGRU(
            vocab=32, width=48, embedding=16, key_dim=8, dropout=0
        ).eval()
        self.test_hidden_rows_after_origin_and_tokens_after_proposed_prefix_are_invisible()
        self.test_loss_is_finite_for_missing_and_repeated_tokens()
        only_anchor = example(self.tokens[:2], self.features[:2])
        q = predict(self.model, only_anchor)[2]
        self.assertTrue(torch.isfinite(q).all())
        torch.testing.assert_close(q.sum(-1), torch.ones_like(q[..., 0]))

    def test_power_cache_matches_dense_replay_including_padding(self):
        item = example(self.tokens, self.features)
        q = predict(self.model, item)[2].detach()
        cached = observed_grid(item, q)
        for power, row in zip(GRID, cached, strict=True):
            dense = q**power
            dense /= dense.sum(-1, keepdim=True)
            hits = dense.gather(-1, item.wanted[..., None]).squeeze(-1)
            expected = torch.where(item.valid, (hits / item.observed).clamp_max(1), 0)
            np.testing.assert_allclose(row, expected.numpy(), atol=1e-7)
        flat = np.ones_like(cached)
        powers, history = search([flat])
        self.assertEqual(powers, [1.0] * 5)
        self.assertEqual(len(history), 5)
        flat[GRID.index(2.0), 0] = 1
        flat[: GRID.index(2.0), 0] = 0
        values, history = search([flat])
        self.assertGreaterEqual(values[0], 2.0)
        self.assertEqual(len(history), 10)

    def test_wave4_rejects_holdout_before_read(self):
        with self.assertRaisesRegex(ValueError, "withheld"):
            wave4("blind")

    def test_mean_selection_does_not_stop_on_a_flat_third_wave(self):
        history = []
        for epoch in range(12):
            scores = [
                {"delivery": 1 + epoch / 10},
                {"delivery": 1.0},
                {"delivery": 2.0},
            ]
            history.append({"selection_score": selection_value("mean", scores)})
        self.assertFalse(plateau(history, 2.0))
        self.assertTrue(plateau(history + [history[-1]] * 8, 2.0))
        self.assertEqual(selection_value("wave3", scores), 2.0)
        with self.assertRaises(ValueError):
            selection_value("unknown", scores)
