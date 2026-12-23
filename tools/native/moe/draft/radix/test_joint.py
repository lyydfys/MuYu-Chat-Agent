"""Guard against leakage, quantization drift, and incorrect probability accounting."""
from itertools import product
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

import numpy as np
import torch

from radix_model import gguf
from joint_model import attention_layout, SlidingAdapter, retrieve
from joint_objective import horizon, overlap_paths
from joint_package import FIELD, insert_policy, verify_tag, POLICY
from joint_corpus import audit, entries
from joint_replay import inference_inputs, row, paired
from joint_fit import row_ids
from backbone_model import Backbone


class JointTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(2)
        torch.manual_seed(1472)

    def test_prefix_advances_for_each_query(self):
        starts = torch.tensor([2, 2047, 2048, 2049, 2400])
        mask, pos, all_pos = attention_layout(starts, 0, 2400, 8)
        self.assertEqual(all_pos[2399].item(), 2399)
        self.assertEqual(all_pos[2400:].tolist(), pos.flatten().tolist())
        for i, origin in enumerate(starts.tolist()):
            for j in range(8):
                indices = torch.where(mask[i, j])[0].tolist()
                visible = [k if k < 2400 else origin + k - 2400 for k in indices]
                self.assertEqual(visible, list(range(max(0, origin+j-2047), origin+j+1)))
        for block in (0, 1, 9):
            with self.assertRaises(ValueError):
                attention_layout(starts, 0, 2400, block)

    def test_crop_consistency_and_anchor_offset(self):
        data = dict(inputs=torch.arange(3327), offset=65, context=torch.arange(3393))
        idx = torch.tensor([2020, 2060, 3010])
        inputs, context, starts, offset = inference_inputs(data, idx, 2020, 3011)
        self.assertEqual(offset, 2020 + 66 - 2047)
        self.assertEqual(inputs.tolist(), idx.tolist())
        self.assertEqual(starts.tolist(), [2086, 2126, 3076])
        self.assertEqual(context[-1].item(), 3075)
        mask, pos, _ = attention_layout(starts, offset, len(context), 8)
        full, ref, _ = attention_layout(starts, 0, 3076, 8)
        self.assertFalse(full[..., :offset].any())
        torch.testing.assert_close(mask, full[..., offset:])
        torch.testing.assert_close(pos, ref)

    def test_no_future_attention_and_width_prefix_agreement(self):
        model = Backbone(256)
        with torch.no_grad():
            for layer in model.blocks:
                for name, param in layer.params.items():
                    if name.endswith("norm"):
                        param.fill_(1.)
                    elif name.endswith("base"):
                        param.zero_()
                        param[:, 0].fill_(1.)
                    else:
                        param.normal_(0., .015)
        draft = SlidingAdapter(model)
        x = torch.randn(2, 8, 2048)
        ctx = torch.randn(40, 10240)
        starts = torch.tensor([2051, 2070])
        wide = draft(x, ctx, starts, 2040)
        narrow = draft(x[:, :6], ctx, starts, 2040)
        torch.testing.assert_close(narrow, wide[:, :6], atol=1.e-5, rtol=1.e-5)
        altered = ctx.clone()
        altered[11:].normal_()
        torch.testing.assert_close(draft(x, altered, starts, 2040)[0], wide[0])

    def test_quantization_gradient_and_frozen_parent(self):
        model = Backbone(256)
        with torch.no_grad():
            for param in model.parameters():
                param.normal_(0., .1)
        net = SlidingAdapter(model, model, rank=3, projections=["attn_k"])
        name = "blocks.1.params.attn_k"
        original = model.blocks[1].params["attn_k"]
        x = torch.randn(3, 256)
        y = net.project(x, name, original)
        y.sum().backward()
        self.assertGreater(net.delta[net.alias(name)].up.grad.abs().max(), 0.)
        self.assertIsNone(original.grad)
        kind = gguf.GGMLQuantizationType.Q8_0
        raw = original.bfloat16().float().numpy()
        expected = torch.from_numpy(gguf.dequantize(gguf.quantize(raw, kind), kind)).bfloat16().float()
        torch.testing.assert_close(y, x @ expected.T)

    def test_mixed_width_expected_accepted_length(self):
        # Enumerate two different proposal and target prefix trees independently.
        target = [[.17, .83], [.65, .35], [.48, .52]]
        draft = [[.67, .33], [.2, .8], [.75, .25]]
        expected = np.zeros(3)
        computed = np.zeros_like(expected)
        for path in product(range(2), repeat=3):
            prev = [2, *path[:-1]]
            p = torch.tensor([[target[k] for k in prev]], dtype=torch.float64)
            q = torch.tensor([[draft[k] for k in prev]], dtype=torch.float64)
            hit = torch.tensor(path)[None, :, None] == torch.arange(2)
            truth = (p * hit).sum(-1)
            _, _, eal = overlap_paths(q, p, hit, truth, torch.ones_like(truth))
            computed += float(truth.prod()) * eal[0].numpy()
            for i in range(3):
                if not any(path[i+1:]):
                    expected[i] += np.prod([min(target[prev[j]][path[j]], draft[prev[j]][path[j]])
                                            for j in range(i+1)])
        np.testing.assert_allclose(computed, expected, rtol=1.e-12)
        m = horizon({2: 1, 3: 1}, torch.ones((1, 3)))
        torch.testing.assert_close(m, torch.tensor([1., 1., .5]))
        with self.assertRaises(ValueError):
            horizon({3: 0}, torch.ones((1, 3)))

    def test_support_miss_cuts_off_future_gradients(self):
        q = torch.tensor([[[.9, .1], [.8, .2], [.6, .4]]], requires_grad=True)
        hit = torch.tensor([[[True, False], [False, False], [True, False]]])
        p = torch.tensor([[[1., 0], [0., 0], [1., 0]]])
        overlap, reach, eal = overlap_paths(q, p, hit, torch.ones(1, 3), torch.ones(1, 3))
        torch.testing.assert_close(overlap, torch.tensor([[.9, 0., .6]]))
        torch.testing.assert_close(reach, torch.tensor([[1., .9, 0.]]))
        eal.sum().backward()
        self.assertEqual(float(q.grad[0, 2].abs().sum()), 0.)

    def test_unary_retrieval_and_sparse_id_selection(self):
        x = torch.randn(5, 3, 32)
        head = torch.randn(100, 32)
        torch.testing.assert_close(retrieve(x, head, 16), (x @ head.T).topk(16).indices)
        sample = SimpleNamespace(task=SimpleNamespace(chosen=np.array([3, 3, 8, 5, 2, 5, 8])))
        self.assertEqual(row_ids([sample], 2).tolist(), [3, 5])
        with self.assertRaises(ValueError):
            row_ids([sample], 3)

    def test_heldout_restrictions(self):
        audit(entries(), {})
        for text in ("Pelican motion", "骑自行车", "a bike", "<|start|>"):
            with self.assertRaises(ValueError):
                audit({"test": {"text": text}}, {})
        with self.assertRaises(ValueError):
            audit(entries(), {"another": entries()["joint-dev-00"]["text"]})

    def test_delivery_accounts_for_rejection_and_bonus(self):
        sample = SimpleNamespace(name="sample", category="svg", n=48)
        zero = row(sample, np.zeros((48, 7)), np.zeros(7), np.ones(7))
        full = row(sample, np.ones((48, 7)), np.ones(7), np.ones(7))
        self.assertEqual(zero["by_width"], [1., 1.])
        self.assertEqual(full["by_width"], [6., 8.])
        self.assertEqual(paired([full], [zero])["delta"], 6.)
        with self.assertRaises(ValueError):
            paired([full], [dict(zero, name="other")])

    def test_metadata_insertion_preserves_payload(self):
        with tempfile.TemporaryDirectory() as folder:
            path, out = (Path(folder) / k for k in ("draft.gguf", "tagged.gguf"))
            writer = gguf.GGUFWriter(path, "dflash")
            writer.add_string("test.identity", "joint fixture")
            writer.add_tensor("test.0", np.arange(33, dtype=np.float32))
            writer.add_tensor("test.1", np.arange(9, dtype=np.float32))
            writer.write_header_to_file()
            writer.write_kv_data_to_file()
            writer.write_tensors_to_file(progress=False)
            writer.close()
            reader = gguf.GGUFReader(path, mode="c")
            insert_policy(reader, path, out)
            self.assertEqual(verify_tag(reader, out), 2)
            modified = gguf.GGUFReader(out)
            self.assertEqual(modified.get_field(FIELD).contents(), POLICY)
            with self.assertRaises(ValueError):
                insert_policy(modified, out, path)
            del reader, modified


if __name__ == "__main__":
    unittest.main()
