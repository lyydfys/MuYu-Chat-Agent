import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import numpy as np
import tflite

from decoder import Graph
from pair_v2 import pair, internal_taps, dual_projection
from kv_probe import quantize


class Shapes:
    def read(self, key, shape):
        if len(shape) == 1:
            return np.ones(shape, dtype=np.float32)
        return shape


def placeholder_fc(graph, x, shape, bits):
    # Validate the graph wiring without allocating checkpoint-sized weights.
    return graph.op("FULLY_CONNECTED", [x, graph.tensor(shape), -1],
                    [graph.batch, shape[0]], "FullyConnectedOptions")


class PairTest(unittest.TestCase):
    def test_packed_projection_preserves_rows(self):
        rng = np.random.default_rng(178)
        data = {"gate":rng.standard_normal((16,3072),dtype=np.float32),
                "up":rng.standard_normal((16,3072),dtype=np.float32)*0.01}
        def read(key,rows,width):
            self.assertEqual(data[key].shape,(rows,width))
            return data[key]
        graph = Graph(8)
        outputs = dual_projection(graph,graph.input("x",[8,3072]),read,("gate","up"),16,4,True)
        with TemporaryDirectory() as folder:
            path = Path(folder) / "stack.tflite"
            graph.pack(outputs,path)
            model = tflite.Model.GetRootAsModel(path.read_bytes(),0)
            sg = model.Subgraphs(0)
            weight = sg.Tensors(sg.Operators(0).Inputs(1))
            rows = [quantize(data[key],4) for key in ("gate","up")]
            self.assertEqual(model.Buffers(weight.Buffer()).DataAsNumpy().tobytes(),
                             b"".join(r[0] for r in rows))
            np.testing.assert_array_equal(weight.Quantization().ScaleAsNumpy(),
                                          np.concatenate([r[1] for r in rows]))
            self.assertEqual([tuple(sg.Tensors(i).ShapeAsNumpy()) for i in sg.OutputsAsNumpy()],
                             [(8,16),(8,16)])

    def test_loop_feature_boundaries(self):
        for count in (2,4):
            captured = []
            for start in range(0,22,count):
                layers = min(count,22-start)
                captured.extend(internal_taps(start,layers))
            expected = {i % 22 for i in (2,11,23,33,41)}
            self.assertEqual(set(captured),expected-set(range(0,22,count)))
            self.assertEqual(len(captured),len(set(captured)))
        for start,count,capture in [(20,4,True),(0,4,False),(0,6,True)]:
            with self.assertRaises(ValueError):
                pair(Shapes(),start,8,None,count=count,capture=capture)

    @patch.object(Graph, "fc", placeholder_fc)
    def test_tree_fusion(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "fused.tflite"
            for start,extra in [(0,2),(4,0),(8,1),(16,1)]:
                self.assertEqual(pair(Shapes(),start,8,path,4,count=4,capture=True),268)
                model = tflite.Model.GetRootAsModel(path.read_bytes(),0)
                graph = model.Subgraphs(0)
                self.assertEqual(graph.InputsLength(),12)
                outputs = [tuple(graph.Tensors(i).ShapeAsNumpy()) for i in graph.OutputsAsNumpy()]
                self.assertEqual(outputs,[(8,3072)]+[(8,8,128)]*8+[(8,3072)]*extra)

    def test_reject_bad_intervals(self):
        for start, batch in [(1, 1), (22, 64), (-2, 1), (0, 63)]:
            with self.assertRaises(ValueError):
                pair(Shapes(), start, batch, None)

    @patch.object(Graph, "fc", placeholder_fc)
    def test_signatures(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "test.tflite"
            for batch in [1, 4, 8, 16, 64, 128]:
                count = pair(Shapes(), 20, batch, path)
                model = tflite.Model.GetRootAsModel(path.read_bytes(), 0)
                g = model.Subgraphs(0)
                self.assertEqual(g.OperatorsLength(), count)
                self.assertEqual(count, {1: 122, 4: 134, 8: 134, 16: 134}.get(batch, 130))
                inputs = [tuple(g.Tensors(i).ShapeAsNumpy()) for i in g.InputsAsNumpy()]
                outputs = [tuple(g.Tensors(i).ShapeAsNumpy()) for i in g.OutputsAsNumpy()]
                self.assertEqual(outputs, [(batch, 3072)] + [(8, batch, 128)] * 4)
                self.assertEqual(inputs[0], outputs[0])
                self.assertEqual(inputs[3], (1, 1, 128) if batch == 1 else (1, batch * 6, {4:128,8:136,16:144}.get(batch,batch)))
                self.assertEqual(inputs[4:], [(8, 128 if batch in (8,16) else 128 - batch, 128)] * (4 if batch <= 16 else 0))
                self.assertEqual(len(set(g.OutputsAsNumpy())), 5)
                for i in range(g.OperatorsLength()):
                    op = g.Operators(i)
                    code = model.OperatorCodes(op.OpcodeIndex()).BuiltinCode()
                    if code in (tflite.BuiltinOperator.MEAN, tflite.BuiltinOperator.REDUCE_MAX):
                        self.assertEqual(tuple(g.Tensors(op.Outputs(0)).ShapeAsNumpy()), (batch, 1))
