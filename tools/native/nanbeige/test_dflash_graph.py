"""Draft graph contracts without materializing model weights."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import numpy as np
import tflite

from decoder import Graph
from dflash_graph import block
from draft_prefix import prefix


def read(key):
    if key.endswith("conv_base"):
        return np.zeros((2,2,3072),dtype=np.float32)
    if key.endswith("_norm"):
        return np.ones(128 if key.endswith(("q_norm","k_norm")) else 3072,dtype=np.float32)
    rows = {"attn_q":6144,"attn_k":1024,"attn_v":1024,"attn_output":3072,
            "attn_conv_proj":768,"ffn_conv_proj":768,"ffn_gate":10752,
            "ffn_up":10752,"ffn_down":3072}
    return (rows[key.split(".")[-1]],10752 if key.endswith("_down") else
            6144 if key.endswith("_output") else 3072)


def fc(graph,x,shape,bits):
    return graph.op("FULLY_CONNECTED",[x,graph.tensor(shape),-1],
                    [8,shape[0]],"FullyConnectedOptions")


class DraftGraphTest(unittest.TestCase):
    @patch.object(Graph,"fc",fc)
    def test_prefix(self):
        def weights(name):
            return (3072,15360) if name=="fc" else read(name)
        with TemporaryDirectory() as folder:
            path=Path(folder)/"prefix.tflite"
            self.assertEqual(prefix(weights,path),143)
            g=tflite.Model.GetRootAsModel(path.read_bytes(),0).Subgraphs(0)
            self.assertEqual([tuple(g.Tensors(i).ShapeAsNumpy()) for i in g.InputsAsNumpy()],
                             [(8,15360),(8,1,128),(8,1,128)])
            self.assertEqual([tuple(g.Tensors(i).ShapeAsNumpy()) for i in g.OutputsAsNumpy()],
                             [(8,8,128)]*10)
            self.assertEqual(len(set(g.OutputsAsNumpy())),10)

    @patch.object(Graph,"fc",fc)
    def test_all_layers(self):
        with TemporaryDirectory() as folder:
            path = Path(folder)/"test.tflite"
            for i in range(5):
                count = block(read,i,path,8)
                graph = tflite.Model.GetRootAsModel(path.read_bytes(),0).Subgraphs(0)
                self.assertEqual(graph.OperatorsLength(),count)
                # The first input is rescaled once. Only the last graph adds 12 RMS ops.
                self.assertEqual(count,149+int(i==0)+12*int(i==4))
                shapes = [tuple(graph.Tensors(j).ShapeAsNumpy()) for j in graph.InputsAsNumpy()]
                self.assertEqual(shapes,[(8,3072),(8,1,128),(8,1,128),(1,48,136),
                                         (8,128,128),(8,128,128)])
                self.assertEqual(graph.OutputsLength(),1)
                self.assertEqual(tuple(graph.Tensors(graph.Outputs(0)).ShapeAsNumpy()),(8,3072))
            with self.assertRaises(ValueError):
                block(read,5,path,8)
