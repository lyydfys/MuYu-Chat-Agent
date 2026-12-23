"""Portable regression tests for the Q2_K compatibility tier."""
import hashlib
import tempfile
import unittest

import numpy as np
import torch

import refit
import scale_patch as sp
from calibrate_scales import mix


class ScaleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(2)
        rng = np.random.default_rng(41)
        data = rng.integers(0, 256, (4096, 84), dtype=np.uint8)
        scales = rng.uniform(1e-4, 1e-3, (4096, 2)).astype("<f2")
        data[:, 80:] = scales.view(np.uint8)
        cls.raw = data.tobytes()
        data[:, 80:] = (scales*1.05).astype("<f2").view(np.uint8)
        cls.changed = data.tobytes()

    def test_calibration_and_original_codes(self):
        rng = torch.Generator().manual_seed(41)
        for width in (512, 2048):
            x = torch.randn((19, width), generator=rng)
            target = refit.decode(*refit.basis(self.changed, width, "cpu"))
            z = x @ target.T
            blob, fitted, old = refit.fit_projection(self.raw, target, x, z, torch.ones(19))
            self.assertLess((x@fitted.T-z).square().sum(), (x@old.T-z).square().sum())
            self.assertTrue(torch.equal(fitted, refit.decode(*refit.basis(blob, width, "cpu"))))
            self.assertEqual(len(sp.record(0, 0, 0, self.raw, blob)), sp.RECORD.size)
            with self.assertRaises(ValueError):
                refit.fit_projection(self.raw, target, x, z, torch.zeros(10))

    def test_zero_and_invalid_blocks(self):
        for width in (512, 2048):
            z = refit.decode(*refit.basis(bytes(sp.STRIDE), width, "cpu"))
            self.assertTrue(torch.all(z == 0))
        with self.assertRaises(ValueError):
            refit.basis(self.raw[:-1], 512, "cpu")
        with self.assertRaises(ValueError):
            refit.basis(self.raw[:-2]+b"\x00\x7c", 512, "cpu")

    def test_coordinates_and_digest(self):
        payload = sp.record(39, 255, 2, self.raw, self.changed)
        def parse(b):
            return sp.parse(b, hashlib.sha256(b).hexdigest())
        for corrupt in (b"", payload[:-1], payload*2, b"\x28"+payload[1:],
                        payload[:3]+b"\1"+payload[4:], payload[:-2]+b"\x00\x7e"):
            with self.assertRaises(ValueError):
                parse(corrupt)
        with self.assertRaises(ValueError):
            sp.parse(payload, "a"*64)
        with self.assertRaises(ValueError):
            sp.record(0, 0, 0, self.raw, bytes(sp.STRIDE))
        self.assertEqual(sp.replace(self.raw, *parse(payload)[39,2][255]), self.changed)
        with self.assertRaises(ValueError):
            sp.replace(bytes(sp.STRIDE), *parse(payload)[39,2][255])
        self.assertEqual(mix(self.raw,self.changed,0),self.raw)
        self.assertEqual(mix(self.raw,self.changed,1),self.changed)

    def test_private_view_does_not_write_to_source(self):
        with tempfile.TemporaryFile() as f:
            f.seek(96)
            f.write(self.raw)
            f.truncate(96 + sp.STRIDE*256)
            f.flush()
            entry = hashlib.sha256(self.raw).digest(), sp.coefficients(self.changed)
            view, off = sp.copy_view(f, 96, {0: entry})
            with view:
                self.assertEqual(view[off:off+sp.STRIDE], self.changed)
            f.seek(96)
            self.assertEqual(f.read(sp.STRIDE), self.raw)
            with self.assertRaises(ValueError):
                sp.copy_view(f, 96, {1: entry})


if __name__ == "__main__":
    unittest.main()
