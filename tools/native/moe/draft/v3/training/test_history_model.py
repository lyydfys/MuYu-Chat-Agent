import unittest

import numpy as np
import torch
from data import Task
from history_data import HistoryWindows
from masked_model import (
    HistoryMaskedBlockDraft,
    prefix_block_attention_mask,
)


class HistoryDraftTest(unittest.TestCase):
    def test_prefix_history_is_causal_and_draft_block_is_bidirectional(self):
        valid = torch.ones((1, 7), dtype=torch.bool)
        mask = prefix_block_attention_mask(3, 4, valid)[0]
        self.assertTrue(mask[:3, :3].equal(torch.ones((3, 3), dtype=torch.bool).tril()))
        self.assertFalse(mask[:3, 3:].any())
        self.assertTrue(mask[3:, :].all())

    def test_left_padding_is_excluded_from_draft_attention(self):
        valid = torch.tensor([[False, True, True, True, True, True, True]])
        mask = prefix_block_attention_mask(2, 5, valid)
        self.assertTrue(mask[:, 0, 0].all())
        self.assertFalse(mask[:, 2:, 0].any())
        self.assertTrue(mask[:, 1, 1])
        self.assertFalse(mask[:, 2:, 0].any())
        self.assertTrue(mask[:, 2:, 1:].all())

    def test_history_model_shapes_and_is_finite(self):
        torch.manual_seed(31)
        model = HistoryMaskedBlockDraft(
            64, width=64, layers=1, heads=4, feed_forward=128,
            context_window=3, block=5,
        )
        features = torch.randn(2, 3, 10240)
        tokens = torch.tensor([[-1, 7, 8], [4, 5, 6]])
        valid = tokens >= 0
        mapping = torch.full((256,), -1, dtype=torch.long)
        mapping[:64] = torch.arange(64)
        logits = model(features, tokens, valid, mapping)
        self.assertEqual(tuple(logits.shape), (2, 5, 64))
        self.assertTrue(torch.isfinite(logits).all())

    def test_history_windows_use_only_prefix_and_mask_end_padding(self):
        chosen = np.asarray([10, 11, 12, 13, 14, 15], dtype="<i4")
        ids = np.repeat(chosen[:, None], 2, axis=1)
        probs = np.zeros((6, 2), dtype="<f4")
        probs[:, 0] = 0.75
        probs[:, 1] = 0.25
        features = np.arange(6 * 10240, dtype="<f2").reshape(6, 10240)
        task = Task("test", 0, chosen, ids, probs, features)
        local = np.full(256, -1, dtype="<i4")
        local[10:16] = np.arange(6)
        dataset = HistoryWindows([task], local, context_window=3, block=5)
        self.assertEqual(len(dataset), 5)
        batch = dataset.task_batch(0)
        self.assertEqual(tuple(batch["features"].shape), (5, 3, 10240))
        self.assertEqual(batch["tokens"][0].tolist(), [-1, -1, 10])
        self.assertEqual(batch["tokens"][2].tolist(), [10, 11, 12])
        self.assertEqual(batch["chosen"][2].tolist(), [13, 14, 15, 15, 15])
        self.assertEqual(batch["valid"][2].tolist(), [True, True, True, False, False])
        self.assertEqual(batch["features"][2, -1, 0].item(), features[2, 0].item())


if __name__ == "__main__":
    unittest.main()
