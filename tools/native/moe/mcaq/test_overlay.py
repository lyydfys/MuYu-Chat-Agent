"""MCAQ numerical, asset identity and failure-path tests. No model files required."""
from pathlib import Path
import tempfile
import unittest

import numpy as np
import torch

import overlay
from cpu_overlay import CPUOverlay
from pilot import allocate, load_trace
from quality import compare
from teacher import choose, projection
from quant import quantize

HASHES = ["11"*32, "22"*32]
REV = "ab"*20


class OverlayTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(2)
        cls.bits = (3, 3, 4)
        cls.blobs = [bytes(overlay.size(bits)) for bits in cls.bits]

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "test.mcaq"
        self.record = (39, 255, self.bits, self.blobs)

    def test_all_codes_and_zero(self):
        for bits in (3, 4):
            n = 1 << bits
            # Ensure the magnitude of the negative endpoint is the largest.
            w = torch.arange(-n//2, n//2).float().repeat((1 << 20)//n).reshape(512, 2048)
            w[0] = 0
            packed = quantize(w, bits)
            self.assertEqual(len(packed), overlay.size(bits))
            np.testing.assert_array_equal(overlay.unpack(packed, bits, 0), w.numpy())

    def test_finite_and_shapes(self):
        for weight in (torch.ones(32), torch.full((512, 2048), float("nan"))):
            with self.assertRaises(ValueError):
                quantize(weight, 4)
        with self.assertRaises(ValueError):
            overlay.unpack(b"x", 3, 0)
        with self.assertRaises(ValueError):
            overlay.unpack(b"\x00\x7c" + self.blobs[0][2:], 3, 0)

    def test_reader_fallback_and_identity(self):
        overlay.write(self.path, HASHES, REV, 1, [self.record])
        with overlay.Reader(self.path, HASHES, REV) as f:
            self.assertIsNone(f.read(0, 0))
            self.assertEqual(tuple(x.shape for x in f.read(39, 255)), overlay.SHAPES)
            self.assertEqual(f.entries[39, 255][0] % 4096, 0)
        for hashes, rev in ((HASHES[::-1], REV), (HASHES, "00"*20)):
            with self.assertRaises(ValueError):
                overlay.Reader(self.path, hashes, rev)
        with self.assertRaises(ValueError):
            overlay.write(self.path, HASHES, REV, 1, [self.record])

    def test_corruption(self):
        overlay.write(self.path, HASHES, REV, 1, [self.record])
        data = self.path.read_bytes()
        for pos in (0, 40, overlay.HEADER.size+1, len(data)-1):
            damaged = bytearray(data)
            damaged[pos] ^= 1
            self.path.write_bytes(damaged)
            with self.assertRaises(ValueError):
                with overlay.Reader(self.path, HASHES, REV) as reader:
                    reader.read(39, 255)
        self.path.write_bytes(data[:-1])
        with self.assertRaises(ValueError):
            overlay.Reader(self.path, HASHES, REV)

    def test_incomplete_duplicate_and_invalid(self):
        for rows in ([self.record], [self.record]*2,
                     [(0, 1, (3, 4, 4), self.blobs)], [(40, 0, self.bits, self.blobs)]):
            with self.assertRaises(ValueError):
                overlay.write(self.path, HASHES, REV, 2, rows)
            self.assertEqual(list(self.path.parent.iterdir()), [])

    def test_budget(self):
        low, down, pair = (3, 3, 3), (3, 3, 4), (4, 4, 3)
        rows = [{low: 10, down: 9, pair: 3}, {low: 11, down: 6, pair: 5}]
        self.assertEqual(allocate(rows, 2), [pair, low])
        self.assertEqual(allocate(rows, 3), [pair, down])
        with self.assertRaises(ValueError):
            allocate([{pair: 1}], 1)
        with self.assertRaises(ValueError):
            allocate([{low: float("nan")}], 0)

    def test_teacher_and_router(self):
        import struct
        with self.path.open("wb") as f:
            for layer in range(40):
                f.write(struct.pack("<ii", layer, 16))
                f.write(bytes(16*2048*4))
                v = np.zeros((16, 256), dtype="<f4")
                v[:, layer] = 8.0
                v[:, layer+1] = 6.0
                f.write(v.tobytes())
        self.assertEqual(choose(self.path, 2), [[i, i+1] for i in range(40)])
        with self.assertRaises(ValueError):
            projection({}, 40, "down_proj", 0, 1)

    def test_paired_metrics_reject_mismatches(self):
        a = dict(tokens=2, sha="x", split="code", tag="base", hits=0, top=[3, 7], loss=[2., 1.])
        b = dict(a, tag="pilot", hits=8, top=[3, 9], loss=[1., 1.])
        self.assertEqual(compare(a, b)["top1Matches"], 1)
        self.assertLess(compare(a, b)["pplChangePercent"], 0)
        for mismatch in (dict(b, hits=0), dict(b, sha="y"), dict(b, tokens=4),
                         dict(b, loss=[float("nan"), 0.])):
            with self.assertRaises(ValueError):
                compare(a, mismatch)

    def test_cpu_overlay_and_untouched_slots(self):
        overlay.write(self.path, HASHES, REV, 1, [self.record])
        with overlay.Reader(self.path, HASHES, REV) as reader:
            session = CPUOverlay(reader, cache_bytes=0)
            ids = np.arange(248, 256, dtype=np.int32).reshape(1, 8)
            with self.assertRaises(ValueError):
                session.finish(1)
            for layer in range(40):
                for i, kind in enumerate(overlay.PROJECTIONS):
                    rows, cols = overlay.SHAPES[i]
                    x = np.ones((1, 8 if i == 2 else 1, cols), np.float32)
                    out = np.ones((1, 8, rows), np.float32)
                    session.project(layer, kind, x, ids, out)
                    self.assertTrue(np.all(out[:, :7] == 1))
                    self.assertTrue(np.all(out[:, 7] == (0 if layer == 39 else 1)))
            self.assertEqual(session.finish(1), 1)
            ids[0, 0] = -1
            with self.assertRaises(ValueError):
                session.project(0, "down", x, ids, out)

    def test_trace_truncation(self):
        self.path.write_bytes(bytes(8))
        with self.assertRaises(ValueError):
            load_trace(self.path, "cpu")


if __name__ == "__main__":
    unittest.main()
