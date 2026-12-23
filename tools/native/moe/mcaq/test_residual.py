"""Regression checks for the bounded offline residual experiment."""
from pathlib import Path
import tempfile
import unittest

import numpy as np
import torch

import overlay
import residual
from quant import expert

HASHES = ["11"*32, "22"*32]
REV = "33"*20


class ResidualTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(2)

    def test_gain_matches_one_channel_at_a_time(self):
        rng = torch.Generator().manual_seed(4)
        def matrix(shape):
            return torch.randn(shape, generator=rng) * .03
        base = [matrix((5, 2048)), matrix((5, 2048)), matrix((9, 5))]
        target = [a + matrix(a.shape) for a in base]
        change = [matrix(a.shape) for a in base]
        x = matrix((8, 2048)) * 10
        route = torch.ones(8)
        gains = residual.scores(base, target, change, x, route)
        def loss(w):
            return 2 * (expert(x, target) - expert(x, w)).square().sum()
        for i in range(3):
            for j in range(5):
                variant = [a.clone() for a in base]
                slot = (j, slice(None)) if i < 2 else (slice(None), j)
                variant[i][slot] += change[i][slot]
                torch.testing.assert_close(gains[i, j], loss(base)-loss(variant), atol=1e-6, rtol=1e-4)
        with self.assertRaises(ValueError):
            residual.scores(base, target, change, x, route * float("nan"))

    def test_budget_and_down_orientation(self):
        base = [torch.zeros(s) for s in overlay.SHAPES]
        base[0][4, 0] = 1
        base[1][4, 0] = 2
        target = [a.clone() for a in base]
        target[2][:, 4] = torch.arange(-8, 8).repeat(128)
        x = torch.ones(3, 2048)
        payload = residual.fit(base, target, x, torch.ones(3), budget=1)
        self.assertEqual(len(payload), residual.ROW+2)
        parts = residual.decode(payload)
        self.assertEqual([len(ids) for ids, _ in parts], [0, 0, 1])
        self.assertEqual(parts[2][0].tolist(), [4])
        np.testing.assert_array_equal(parts[2][1][0], target[2][:, 4].numpy())
        for n in (0, residual.MAX_CHANNELS + 1):
            with self.assertRaises(ValueError):
                residual.fit(base, target, x, torch.ones(3), n)

    def test_file_identity_corruption_and_recovery(self):
        payload = np.array([0, 511, 722, 1535], "<u2").tobytes() + bytes(4*residual.ROW)
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)/"test.bin"
            with self.assertRaises(ValueError):
                residual.write(path, HASHES, REV, {(0, 0): payload[:-1]})
            self.assertEqual(list(Path(root).iterdir()), [])
            residual.write(path, HASHES, REV, {(39, 255): payload})
            rows = residual.read(path, HASHES, REV)[39, 255]
            self.assertEqual([ids.tolist() for ids, _ in rows], [[0, 511], [210], [511]])
            with self.assertRaises(ValueError):
                residual.write(path, HASHES, REV, {(0, 0): payload})
            for hashes, rev in ((HASHES[::-1], REV), (HASHES, "10"*20)):
                with self.assertRaises(ValueError):
                    residual.read(path, hashes, rev)
            blob = path.read_bytes()
            for bad in (blob[:-1], blob+b"x", blob[:125]+bytes([blob[125]^1])+blob[126:]):
                path.write_bytes(bad)
                with self.assertRaises(ValueError):
                    residual.read(path, HASHES, REV)

    def test_reject_invalid_channels_and_scales(self):
        for ids in ([], [1536], [2, 1], [1, 1], list(range(81))):
            with self.assertRaises(ValueError):
                residual.decode(np.array(ids, "<u2").tobytes() + bytes(residual.ROW * len(ids)))
        with self.assertRaises(ValueError):
            residual.decode(bytes(2)+b"\x00\x7c"+bytes(residual.ROW-2))


if __name__ == "__main__":
    unittest.main()
