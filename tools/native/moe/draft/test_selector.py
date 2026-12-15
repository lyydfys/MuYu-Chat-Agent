import tempfile
import unittest
from pathlib import Path

import numpy as np

import selector as sel


class QuantizedSelectorTest(unittest.TestCase):
    def setUp(self):
        rng = np.random.default_rng(2)
        self.blocks = np.zeros((5, sel.BLOCKS, 34), dtype=np.uint8)
        self.blocks[..., 2:] = rng.integers(-127, 128, (5, sel.BLOCKS, 32), dtype=np.int8).view("u1")
        scales = rng.uniform(-.1, .1, (5, sel.BLOCKS)).astype("<f2")
        scales[1, 0] = 0
        self.blocks[..., :2] = scales.view("u1").reshape(5, sel.BLOCKS, 2)

    def test_roundtrip_clip_and_zero_block(self):
        base = sel.decode(self.blocks)
        np.testing.assert_array_equal(sel.requantize(self.blocks, base), self.blocks)
        updated = sel.requantize(self.blocks, base + 500.)
        np.testing.assert_array_equal(updated[1, 0], self.blocks[1, 0])
        np.testing.assert_array_equal(updated[..., :2], self.blocks[..., :2])
        self.assertTrue((sel.decode(updated) >= 0).all())
        with self.assertRaises(ValueError):
            sel.requantize(self.blocks, base * np.nan)

    def test_task_diversity_and_no_holdout(self):
        ids = np.array([[3, 1], [3, 1], [3, 2], [3, 2], [2, 1]])
        task = np.array([0, 0, 1, 2, 2])
        np.testing.assert_array_equal(sel.eligible(ids, task, 3, 3), [3])
        task[0] = 16
        with self.assertRaises(ValueError):
            sel.eligible(ids, task, 3, 2)
        with self.assertRaises(ValueError):
            sel.eligible(np.array([-1]), np.array([0]))

    def test_export_changes_only_training_rows(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "src.gguf"
            out = root / "out.gguf"
            raw = self.blocks.tobytes()
            path.write_bytes(b"header" + raw + b"tail")
            indices = np.array([1, 3])
            inputs = [(np.arange(5), None, self.blocks, indices)]
            updated = self.blocks.copy()
            updated[indices, 3, 7] ^= 32
            self.assertEqual(sel.export(path, [6], inputs, [updated], out), [2])
            self.assertEqual(out.read_bytes(), b"header" + updated.tobytes() + b"tail")
            self.assertEqual(path.read_bytes(), b"header" + raw + b"tail")
            with self.assertRaises(ValueError):
                sel.export(path, [6], inputs, [updated], out)
            updated[0, 0, 3] ^= 8
            with self.assertRaises(ValueError):
                sel.export(path, [6], inputs, [updated], root / "bad.gguf")
            self.assertFalse((root / "bad.gguf").exists())


if __name__ == "__main__":
    unittest.main()
