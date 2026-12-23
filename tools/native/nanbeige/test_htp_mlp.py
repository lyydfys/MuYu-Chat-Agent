import unittest
import torch
from train_htp_mlp import windows, quantize


class DraftTest(unittest.TestCase):
    def test_separate_requests(self):
        y = windows(torch.tensor([3,4,5,6,7]),[2,3])
        self.assertEqual(y.tolist(), [[3,4,-100],[4,-100,-100],[5,6,7],
                                     [6,7,-100],[7,-100,-100]])
        with self.assertRaises(ValueError):
            windows(torch.tensor([3,4]),[1])

    def test_row_scale(self):
        w = torch.tensor([[0.,0.,0.],[-1.,0.1,0.25],[50.,-3.,0.]])
        q,scale = quantize(w)
        self.assertEqual(q.dtype,torch.int8)
        self.assertTrue((scale>0).all())
        self.assertTrue(((q*scale[:,None]-w).abs()<=scale[:,None]*.501).all())


if __name__=='__main__':
    unittest.main()

