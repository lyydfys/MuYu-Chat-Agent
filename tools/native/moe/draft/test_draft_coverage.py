import unittest
import numpy as np
from draft_coverage import continuations, prefix_lengths
from rejection_trace import RECORD


class TestCoverage(unittest.TestCase):
    def test_post_rejection_and_full_block_bonus(self):
        r=np.zeros(9,dtype=RECORD)
        r["width"]=5
        r["step"]=[0,1,0,0,1,2,3,4,0]
        r["base"]=[10,10,12,13,13,13,13,13,19]
        r["accepted"]=[1,1,0,5,5,5,5,5,0]
        r["first"]=[3,3,5,6,6,6,6,6,12]
        r["proposal"]=[4,70,90,7,8,9,10,11,80]
        r["final"]=[5,5,6,12,12,12,12,12,13]
        keep,future,n=continuations(r)
        self.assertEqual(n,11)
        self.assertEqual(keep.tolist(),[0,1,2])
        self.assertEqual(future.tolist(),[[4,5,6,7,8],[6,7,8,9,10],[7,8,9,10,11]])
        r["first"][-1]=80
        with self.assertRaises(ValueError):
            continuations(r)

    def test_missing_token_stops_the_prefix_and_larger_table_cannot_hurt(self):
        ranks=np.array([[16,17,64,257,1],[32769,1,1,1,1],[1,1,1,1,1]])
        z=prefix_lengths(ranks,[16,64,256,32768])
        self.assertEqual(z.tolist(),[[2,1,6],[4,1,6],[4,1,6],[6,1,6]])
        with self.assertRaises(ValueError):
            prefix_lengths(ranks,[64,16])


if __name__=="__main__":
    unittest.main()
