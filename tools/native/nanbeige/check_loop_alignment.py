import unittest
import torch
from train_loop_head import features, targets


class AlignmentTest(unittest.TestCase):
    def test_shift(self):
        ids = torch.arange(9)[None,:]
        x = torch.randn(1,9,5)
        emb = torch.randn_like(x)
        before = features(x,x,emb)
        x[:,4:] = 0
        emb[:,5:] = 0
        self.assertTrue(torch.equal(features(x,x,emb)[:,3],before[:,3]))
        self.assertEqual(targets(ids)[0,3].tolist(),[5,6,7])
        self.assertEqual(targets(ids)[0,-1].tolist(),[6,7,8])
