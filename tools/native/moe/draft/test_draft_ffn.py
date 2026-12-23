import unittest
import numpy as np

from draft_ffn import indices, retain


class FfnTest(unittest.TestCase):
    def test_uneven_or_reordered_groups_rejected(self):
        valid = np.arange(8)
        for invalid in [np.arange(16), valid[::-1], np.zeros(8, dtype=int), valid+190, valid-2]:
            with self.assertRaises(ValueError):
                indices([valid]*4+[invalid])
        with self.assertRaises(ValueError):
            indices([valid]*4)

    def test_whole_quantization_blocks_are_preserved(self):
        g = np.arange(0,192,2)
        keep = indices([g]*5)[0]
        self.assertEqual(len(keep),3072)
        np.testing.assert_array_equal(keep.reshape(-1,32)[:,0],g*32)
        np.testing.assert_array_equal(np.diff(keep.reshape(-1,32),axis=1),1)

    def test_joint_cost_accounts_for_cancellation(self):
        # Channel group 2 cancels the first group. Removing them together
        # should preserve the signal from group 1.
        x=np.array([[1.,0.,-1.1],[0.,1.05,0.]])
        k=retain(x.T@x,1)
        np.testing.assert_array_equal(k,[1])
        self.assertLess(np.linalg.norm(x.sum(1)-x[:,k].sum(1)),.11)
        with self.assertRaises(ValueError):
            retain(np.array([[np.inf,0.],[0.,1.]]),1)


if __name__=="__main__":
    unittest.main()
