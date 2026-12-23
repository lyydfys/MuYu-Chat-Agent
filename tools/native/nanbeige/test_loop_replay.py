import unittest

from loop_replay import DIGITS, lookup, replay


class ReplayTest(unittest.TestCase):
    def test_periodic_and_suffix(self):
        a,b,c = DIGITS[1:4]
        seq = [7,a,9,7,b,9]
        self.assertEqual(lookup(seq),[7,c,9])
        self.assertEqual(seq,[7,a,9,7,b,9])
        self.assertEqual(lookup([3,4,6,7,8,9,3,4]),[6,7,8])
        self.assertEqual(lookup([1,2,3]),[])

    def test_stop_at_first_mismatch(self):
        calls = []
        def propose(prefix):
            calls.append(prefix)
            return [3,9,5]
        run = replay([1,2,3,4,5],1,propose)
        self.assertEqual(calls,[[1,2],[1,2,3,4]])
        self.assertEqual(run,dict(rounds=2,verified=1,drafted=3,accepted=1))

    def test_eos_and_budget(self):
        seq = [1,2,166101]
        run = replay(seq,1,lambda _: [166101],8)
        self.assertEqual(run,dict(rounds=1,verified=1,drafted=1,accepted=0))
        self.assertEqual(replay(seq,1,lambda _: [166101],2)["verified"],0)
        with self.assertRaises(ValueError):
            replay([1,2,3],1,lookup,8)
