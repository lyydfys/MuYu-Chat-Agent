import unittest

try:
    import torch
except ImportError:
    torch = None


@unittest.skipIf(torch is None, "PyTorch required for backbone research")
class SurgeryTest(unittest.TestCase):
    def setUp(self):
        torch.set_num_threads(2)
        torch.manual_seed(87)

    def test_whole_heads_and_gqa_balance(self):
        from backbone_surgery import selected, expand
        scores = torch.arange(16, dtype=torch.float32)
        scores[1] = 100
        idx = selected(scores, 8, 2)
        self.assertEqual(idx.tolist(), [1, 5, 6, 7, 12, 13, 14, 15])
        self.assertEqual(expand(idx, 128).view(8, -1)[:, -1].tolist(),
                         [(n + 1)*128-1 for n in idx.tolist()])
        with self.assertRaises(ValueError):
            selected(scores, 7, 2)
        with self.assertRaises(ValueError):
            selected(scores*float("nan"), 8, 2)

    def test_projection_and_head_folding(self):
        from backbone_surgery import reconstruct, fit_output
        x = torch.randn(256, 16)
        y = torch.cat([x, x * -2.], 1)
        rr = reconstruct(y, torch.arange(16), .0001)
        torch.testing.assert_close(x @ rr[:, :16], x, atol=0, rtol=0)
        self.assertLess(float((x @ rr-y).abs().max()), .002)
        fit = fit_output(x, y)
        head = torch.randn(37, 32)
        torch.testing.assert_close((x @ fit) @ head.T, x @ (head @ fit.T).T,
                                   atol=3e-5, rtol=1e-5)
        with self.assertRaises(ValueError):
            reconstruct(y, torch.tensor([0, 0, 4]))

    def test_target_outside_shortlist_is_never_renormalized(self):
        from backbone_eval import proposal_overlap
        ids = torch.tensor([[0, 1], [1, 0]])
        scores = torch.zeros(2, 2)
        mapping = torch.tensor([90, 12])
        target = torch.tensor([[12, 27, 0], [12, 90, 13]])
        probs = torch.tensor([[.4, .6, 0], [.8, .1, .1]])
        ov, coverage = proposal_overlap(ids, scores, mapping, target, probs)
        torch.testing.assert_close(ov, torch.tensor([.4, .6]))
        torch.testing.assert_close(coverage, torch.tensor([.4, .9]))

    def test_training_gradients_depend_only_on_reached_target_rows(self):
        from types import SimpleNamespace
        from backbone_distill import objective
        class Toy(torch.nn.Module):
            def forward(self, x, ctx, pos):
                return x
        item = SimpleNamespace(x=torch.randn(2, 3, 4), ctx=None, pos=torch.arange(2),
                               out=torch.randn(2, 3, 8), steps=torch.tensor([0, 0, 1]),
                               blocks=torch.tensor([0, 1, 1]), ids=torch.tensor([[1], [2], [3]]),
                               probs=torch.ones(3, 1))
        heads = SimpleNamespace(head=torch.randn(7, 8), inverse=torch.arange(7))
        r = torch.randn(4, 8, requires_grad=True)
        a = objective(heads, item, Toy(), r, torch.tensor([0]))
        grad = torch.autograd.grad(a, r)[0]
        item.ids[1:] = 0
        item.x[1:] *= 25
        b = objective(heads, item, Toy(), r, torch.tensor([0]))
        torch.testing.assert_close(a, b)
        torch.testing.assert_close(grad, torch.autograd.grad(b, r)[0])
        self.assertGreater(float(grad.norm()), .01)


if __name__ == "__main__":
    unittest.main()
