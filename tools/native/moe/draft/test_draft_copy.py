import unittest
import numpy as np
import draft_copy as dc
from rejection_trace import RECORD


class CopyTest(unittest.TestCase):
    def test_prediction_cannot_read_its_own_future(self):
        hist=dc.History()
        for token in (1,2,3,1,2):
            hist.accept(token)
        self.assertEqual(hist.propose([],2),(2,[3]))
        self.assertEqual(hist.propose([4],2),(0,[]))
        hist.accept(5)
        self.assertEqual(hist.propose([1,2],2),(2,[3,5]))

    def test_rejected_tail_never_enters_history(self):
        rows=np.zeros(5,dtype=RECORD)
        rows["width"]=5
        rows["first"]=rows["pred"]=[4,7,4,7,4]
        rows["base"]=np.arange(9,14)
        rows["proposal"]=87
        expected=dc.features(rows,2)
        rows["proposal"]=71
        self.assertEqual(dc.features(rows,2),expected)
        self.assertEqual(expected[3],(2,[4]))
        self.assertEqual(expected[4],(3,[7]))
        rows["base"][3] += 1
        with self.assertRaises(ValueError):dc.features(rows,1)

    def test_external_probability_mass_and_only_known_history(self):
        rows=np.zeros(1,dtype=RECORD)
        rows["target_size"]=2
        rows["target_ids"][0,:2]=[4,8]
        rows["target_probs"][0,:2]=[.25,.75]
        rows["tokens"][0,0]=4
        rows["q"][0,0]=1.
        rows["p"][0,0]=.25
        summary=dc.stats(rows,[(2,[8])],.5)
        self.assertEqual(summary["rescued"],1)
        self.assertEqual(summary["first_delta"],.5)
        self.assertEqual(summary["coverage_ceiling_delta"],.75)
        self.assertEqual(dc.stats(rows,[(2,[8])],0.)["first_delta"],0.)


if __name__=="__main__":
    unittest.main()
