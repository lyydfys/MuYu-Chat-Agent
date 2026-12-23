import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
import numpy as np
from train_selector import RECORD,fit,load,loss_grad


class SelectorTest(unittest.TestCase):
    def test_gradient_and_validation(self):
        rng=np.random.default_rng(7741)
        x=rng.standard_normal((96,16,256)).astype("f4")*0.01
        x[:,:,0]*=100
        batch=x,np.zeros((96,16)),x[:,:,0].argmax(1)
        w=np.ones(256)
        _,grad=loss_grad(batch,w)
        delta=np.eye(256)[0]*0.001
        numerical=(loss_grad(batch,w+delta)[0]-loss_grad(batch,w-delta)[0])/0.002
        self.assertAlmostEqual(grad[0],numerical,places=5)
        w,start,end=fit(tuple(a[:64] for a in batch),tuple(a[64:] for a in batch))
        self.assertLess(end,start)
        self.assertTrue(np.all((0.5<=w)&(w<=1.5)))

    def test_trace(self):
        with TemporaryDirectory() as folder:
            path=Path(folder)/"case.trace"
            a=np.zeros(2,dtype=RECORD)
            table=np.ones((2,256))
            a["rank"]=[-1,15]
            a.tofile(path)
            self.assertEqual(load(path,table,table)[2].tolist(),[15])
            a["ids"][0,0]=-1
            a.tofile(path)
            with self.assertRaises(ValueError):
                load(path,table,table)
            path.write_bytes(b"bad")
            with self.assertRaises(ValueError):
                load(path,table,table)
