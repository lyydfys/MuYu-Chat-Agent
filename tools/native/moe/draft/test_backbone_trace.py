from pathlib import Path
import tempfile
import unittest
import numpy as np

import backbone_trace as bt
import rejection_trace as tr


class FeatureTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "example.features"
        rows = self.rows = np.zeros(3, dtype=tr.RECORD)
        rows["step"] = [0, 1, 0]
        rows["base"] = [2, 2, 4]
        rows["accepted"] = [1, 1, 0]
        rows["width"] = 5
        rows["first"] = [7, 7, 8]

    def write(self, extra=False, mask=False, wrong=False):
        with self.path.open("wb") as f:
            f.write(bt.HEADER.pack(b"MCABK001", *bt.LAYERS))
            def put(step, kind, pos, n, anchor=-1):
                dim = 10240 if kind == 1 else 2048
                f.write(bt.RECORD.pack(0, step, kind, pos, n, dim, anchor))
                data = np.full((n, dim), step, dtype="<f4")
                if kind == 2:
                    data[1:] = -1
                    if mask and step: data[-1] = 1
                data.tofile(f)
            put(0, 1, 0, 2)
            for i in range(2):
                put(i, 2, 2 + 2*i, 6, 7+i)
                put(i, 3, 2 + 2*i, 6, 7+i+wrong)
                put(i+1, 1, 2 + 2*i, 6 if extra else 2-i)

    def test_only_committed_positions_per_step(self):
        self.write()
        task, = list(bt.read(self.path, self.rows))
        self.assertEqual(task.context.shape, (5, 10240))
        self.assertEqual(task.row_block.tolist(), [0, 0, 1])
        self.assertEqual(task.context[:, 1].tolist(), [0, 0, 1, 1, 2])
        self.assertEqual(task.starts.tolist(), [2, 4])
        self.assertEqual(task.outputs.shape, (2, 6, 2048))

    def test_uncommitted_rows_wrong_mask_or_anchor_and_truncation(self):
        for key in ("extra", "mask", "wrong"):
            self.write(**{key: True})
            with self.assertRaises(ValueError):
                list(bt.read(self.path, self.rows))
        self.write()
        data = self.path.read_bytes()
        for b in (data[:-1], data[:26], data + b"more"):
            self.path.write_bytes(b)
            with self.assertRaises(ValueError):
                list(bt.read(self.path, self.rows))


if __name__ == "__main__":
    unittest.main()
