import unittest

try:
    import torch
except ImportError:
    torch = None


@unittest.skipIf(torch is None, "PyTorch required for backbone research")
class BackboneTest(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(70)
        torch.set_num_threads(2)

    def test_causal_in_noise_and_context_across_five_layers(self):
        from backbone_model import Backbone
        with torch.no_grad():
            model = Backbone(256)
            for layer in model.blocks:
                for key, value in layer.params.items():
                    if key.endswith("norm"):
                        value.fill_(1.)
                    elif key.endswith("base"):
                        value.zero_()
                        value[:, 0].fill_(1.)
                    else:
                        value.normal_(0, .02)
            x = torch.randn(3, 6, 2048)
            ctx = torch.randn(13, 10240)
            starts = torch.tensor([3, 6, 10])
            a = model(x, ctx, starts)
            changed = ctx.clone()
            changed[6:] *= -1.
            x[1, 3:] = torch.randn_like(x[1, 3:])
            b = model(x, changed, starts)
            self.assertTrue(torch.isfinite(b).all())
            torch.testing.assert_close(a[0], b[0])
            torch.testing.assert_close(a[1, :3], b[1, :3])
            self.assertGreater(float((a[1, 3:] - b[1, 3:]).abs().max()), .01)
            self.assertGreater(float((a[2] - b[2]).abs().max()), .01)
            torch.testing.assert_close(b[1], model(x[1:2], ctx[:6], starts[1:2])[0],
                                       atol=5.e-6, rtol=5.e-6)

    def test_two_tap_offsets_do_not_cross_block_boundaries(self):
        from backbone_model import convolve
        x = torch.arange(6*32, dtype=torch.float32).view(2, 3, 32)
        base = torch.zeros(2, 2, 32)
        base[0, 1].fill_(1.)
        dyn = torch.zeros(2, 3, 8)
        dyn[:, :, 5] = 3.
        y = convolve(x, base, dyn, 0)
        torch.testing.assert_close(y[:, 1:], x[:, :-1])
        self.assertEqual(torch.count_nonzero(y[:, 0]), 0)
        y = convolve(x, base, dyn, 1)
        self.assertEqual(torch.count_nonzero(y[:, :, :16]), 0)
        torch.testing.assert_close(y[:, :, 16:], 3.*x[:, :, 16:])

    def test_split_injected_kv_matches_shared_projection(self):
        from backbone_model import Block, allowed
        from draft_hybrid import SplitBlock
        with torch.no_grad():
            block = Block(256)
            for key, value in block.params.items():
                if key.endswith("norm"):
                    value.fill_(1.)
                elif key.endswith("base"):
                    value.zero_()
                    value[:, 0].fill_(1.)
                else:
                    value.normal_(0., .02)
            split = SplitBlock(block, block)
            x = torch.randn(2, 6, 256)
            ctx = torch.randn(15, 256)
            starts = torch.tensor([5, 9])
            args = (x, ctx, allowed(starts, len(ctx), 6), starts[:,None]+torch.arange(6))
            torch.testing.assert_close(split(*args), block(*args), atol=3e-6, rtol=3e-6)
            ctx[9:] *= -100.
            torch.testing.assert_close(split(*args), block(*args), atol=3e-6, rtol=3e-6)


if __name__ == "__main__":
    unittest.main()
