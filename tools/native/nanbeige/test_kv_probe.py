import tempfile
import unittest
from pathlib import Path

import numpy as np
import tflite as t

from kv_probe import build, quantize, weights


class KvTest(unittest.TestCase):
    def test_signed_packing(self):
        w = np.array([[-7, 6, 3, -4], [0, 0, 0, 0]], dtype=np.float32)
        data, scales, ref = quantize(w, 4)
        self.assertEqual(data, bytes([0x69, 0xc3, 0, 0]))
        np.testing.assert_array_equal(ref, w)
        self.assertTrue(np.all(scales > 0))

    def test_independent_inputs_and_shared_weight(self):
        w = np.ones((2048, 3072), dtype=np.float32)
        data, _ = build(w, 1, 4, pair=True)
        graph = t.Model.GetRootAsModel(data, 0).Subgraphs(0)
        self.assertEqual(graph.OperatorsLength(), 4)
        left, right = graph.Operators(1), graph.Operators(2)
        self.assertEqual(left.Inputs(1), right.Inputs(1))
        self.assertNotEqual(left.Inputs(0), right.Inputs(0))
        self.assertNotEqual(left.Outputs(0), right.Outputs(0))
        self.assertEqual(graph.Tensors(1).Quantization().ScaleLength(), 2048)
        self.assertEqual(graph.Tensors(1).Type(), t.TensorType.INT4)
        self.assertEqual(graph.Tensors(2).Shape(0), 2)

    def test_wrong_revision_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / "k.bf16").write_bytes(b"invalid")
            with self.assertRaises(ValueError):
                weights(Path(folder))


if __name__ == "__main__":
    unittest.main()
