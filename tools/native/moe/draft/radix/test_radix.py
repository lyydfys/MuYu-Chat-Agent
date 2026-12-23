import unittest
from itertools import product
from types import SimpleNamespace

import numpy as np
import torch

from radix_model import targets, names, scores
from backbone_model import Backbone
from adapt import Adapter, proposal_loss
from fit_selector import Selector
from teacher_data import bind
from block_replay import conditional_survival
from long_selector import quantized
from radix_model import gguf


class RadixTest(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(5201)
        torch.set_num_threads(2)

    def test_quantized_ste_matches_gguf(self):
        x = torch.randn(80, 256).bfloat16().float()
        x[0].zero_()
        x[1, :6] = torch.tensor([127., .5, -.5, 1.5, -1.5, 0.])
        kind = gguf.GGMLQuantizationType.Q8_0
        reference = torch.from_numpy(gguf.dequantize(gguf.quantize(x.numpy(), kind), kind))
        actual = quantized(x.requires_grad_())
        torch.testing.assert_close(actual, reference.bfloat16().float(), atol=0, rtol=0)
        actual.sum().backward()
        torch.testing.assert_close(x.grad, torch.ones_like(x))

    def test_block_replay_paper_example(self):
        paths = np.array(list(product([0, 1], repeat=2)))
        p = np.asarray([1/3, 2/3])[paths]
        q = np.asarray([2/3, 1/3])[paths]
        token, block = conditional_survival(p, q, np.ones_like(p, dtype=bool))
        for survival, expected in [(token, 10/9), (block, 11/9)]:
            self.assertAlmostEqual(np.prod(p, axis=1) @ survival.cumprod(axis=1).sum(axis=1), expected)

    def test_block_replay_against_exact_output_distribution(self):
        # Enumerate the actual draft branch, the last passed block test,
        # the replacement and the remaining target suffix independently.
        width = 3
        def path(rows, ids):
            return [np.array(rows[2 if i == 0 else ids[i-1]]) for i in range(len(ids))]
        target = [[.25, .75], [.65, .35], [.4, .6]]
        proposal = [[.7, .3], [.15, .85], [.7, .3]]
        for final in product([0, 1], repeat=width+1):
            p, q = path(target, final), path(proposal, final)
            px = np.array([a[i] for a, i in zip(p, final)])
            qx = np.array([a[i] for a, i in zip(q, final)])
            _, block = conditional_survival(px[None, :-1], qx[None, :-1], np.ones((1, width), bool))
            reach = np.r_[1., np.cumprod(block), 0.]
            expected = -np.diff(reach) * np.prod(px)
            actual = np.zeros(width+1)
            for draft in product([0, 1], repeat=width):
                ps, qs = path(target, draft), path(proposal, draft)
                draw = np.prod([a[t] for a, t in zip(qs, draft)])
                r, passed = [1.], [1.]
                for j, t in enumerate(draft):
                    r.append(min(1., r[-1] * ps[j][t] / qs[j][t]))
                    if j == width-1:
                        passed.append(r[-1])
                    else:
                        extra = np.maximum(0, r[-1]*ps[j+1] - qs[j+1]).sum()
                        passed.append(1. if r[-1] == 1 else extra/(extra+1.-r[-1]))
                for k in range(width+1):
                    if final[:k] != draft[:k]:
                        continue
                    weight = draw * passed[k] * np.prod(1.-np.array(passed[k+1:]))
                    if weight < 1.e-15:
                        continue
                    prob = p[k] if k == width else np.maximum(0, r[k]*p[k] - q[k])
                    actual[k] += weight * prob[final[k]] / prob.sum() * np.prod(px[k+1:])
            np.testing.assert_allclose(actual, expected, atol=1.e-12)
            self.assertAlmostEqual(actual.sum(), np.prod(px))

    def test_taps_and_tail(self):
        ids = np.asarray([[2, -1], [7, 5], [3, -1], [4, 8]])
        p = np.asarray([[1., 0], [.2, .8], [1., 0], [.6, .4]], dtype="float32")
        task = SimpleNamespace(chosen=[2, 5, 3, 4], ids=ids, probs=p)
        cand = torch.tensor([[[7, 2], [3, 2]], [[4, 8], [4, 3]]])
        data = targets(task, torch.tensor([0, 2]), cand)
        self.assertEqual(data["previous"][0].tolist(), [2, 5])
        self.assertEqual(data["observed"][0].tolist(), [5, 3])
        torch.testing.assert_close(data["mass"], torch.tensor([[[.2, 0.], [1., 0.]], [[.6, .4], [0., 0.]]]))
        self.assertEqual(data["valid"].tolist(), [[True, True], [True, False]])
        task.features = np.ones((4, 8), dtype=np.float16)
        task.split, task.task = "test", 0
        prefix = np.ones((3, 8), dtype=np.float16)
        self.assertEqual(len(bind(task, prefix)), 2)
        prefix[-1, 2] = 0.
        with self.assertRaises(ValueError):
            bind(task, prefix)

    def test_equivalent_grouping_and_merge(self):
        model = Backbone(256)
        with torch.no_grad():
            for layer in model.blocks:
                for key, weight in layer.params.items():
                    if key.endswith("norm"):
                        weight.fill_(1.)
                    elif key.endswith("base"):
                        weight.zero_()
                        weight[:, 0].fill_(1.)
                    else:
                        weight.normal_(0., .02)
        adapter = Adapter(model, 4)
        x = torch.randn(3, 6, 2048)
        ctx = torch.randn(22, 10240)
        starts = torch.tensor([4, 11, 21])
        expected = model(x, ctx, starts)
        torch.testing.assert_close(adapter(x, ctx, starts), expected, atol=1.e-5, rtol=1.e-5)
        with torch.no_grad():
            for delta in adapter.delta.values():
                delta.up.normal_(0., .004)
            adapter.norms["ctx_norm"].mul_(.97)
        actual = adapter(x, ctx, starts)
        self.assertGreater((actual-expected).abs().max().item(), .01)
        actual[0, 1, 0].backward()
        self.assertGreater(adapter.delta["fc_weight"].up.grad.abs().sum().item(), 0.)
        changed = ctx.clone()
        changed[4:].normal_()
        torch.testing.assert_close(adapter(x, changed, starts)[0], actual[0])
        model.load_state_dict(adapter.changes(), strict=False)
        torch.testing.assert_close(model(x, ctx, starts), actual, atol=1.e-5, rtol=1.e-5)

    def test_uncovered_label_gradient(self):
        sel = dict(pred=torch.rand(8, 2), succ=torch.rand(8, 2), gate=torch.rand(2, 4))
        head = torch.eye(4)
        h = torch.tensor([[[3., 2., 1., 0.]]], requires_grad=True)
        args = (torch.tensor([[[3, -1]]]), torch.tensor([[[1., 0.]]]),
                torch.tensor([[1]]), torch.tensor([[True]]))
        loss = proposal_loss(h, head, args, sel, 2, .6)
        loss.backward()
        self.assertLess(h.grad[0, 0, 3], 0.)
        self.assertEqual(h.grad[0, 0, 2], 0.)

    def test_sparse_rows_and_export(self):
        sel = {k: torch.randn(*s).bfloat16() for k, s in
               [("gate", (4, 8)), ("pred", (24, 4)), ("succ", (24, 4))]}
        m = Selector(sel, torch.tensor([3, 6]))
        batch = dict(hidden=torch.randn(2, 2, 8), unary=torch.randn(2, 2, 3),
                     previous=torch.tensor([[3, 1], [4, 6]]), candidates=torch.randint(24, (2, 2, 3)))
        torch.testing.assert_close(m(batch), scores(**batch, selector=sel))
        m(batch).sum().backward()
        self.assertGreater(m.rows["pred"].grad.abs().sum(), 0.)
        with torch.no_grad():
            m.rows["pred"].mul_(2.)
        ck = m.checkpoint()
        sel["pred"][ck["ids"]] = ck["pred"]
        torch.testing.assert_close(m.eval()(batch), scores(**batch, selector=sel))
        self.assertEqual(len(names()), 81)
        self.assertEqual(len(set(g for _, g in names().values())), 81)


if __name__ == "__main__":
    unittest.main()
