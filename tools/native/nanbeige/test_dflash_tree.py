import math
import unittest

from dflash_tree import replay_tree, tree


class TreeTest(unittest.TestCase):
    def setUp(self):
        self.tokens = [[2,3],[4,5]]
        self.scores = [[[math.log(.6),math.log(.4)]],
                       [[math.log(.8),math.log(.2)],[math.log(.1),math.log(.9)]]]

    def test_probability_and_closure(self):
        self.assertEqual(tree(self.tokens,self.scores,4),
                         [(-1,2),(0,4),(-1,3),(2,5)])
        for n in range(1,7):
            nodes = tree(self.tokens,self.scores,n)
            self.assertTrue(all(-1 <= parent < i for i,(parent,_) in enumerate(nodes)))

    def test_cross_branch_rejected(self):
        tokens = [self.tokens]*3
        scores = [self.scores]*3
        # A matching child under another parent is not a valid continuation.
        self.assertEqual(replay_tree([1,3,4,6],tokens,scores,4)["accepted"],1)
        self.assertEqual(replay_tree([1,3,5,6],tokens,scores,4)["accepted"],2)
        self.assertEqual(replay_tree([1,3,5,6],tokens,scores,2)["accepted"],0)

    def test_invalid_rank(self):
        for score in [float("nan"),float("inf"),0.1]:
            with self.assertRaises(ValueError):
                tree([[1]],[[[score]]],1)
        with self.assertRaises(ValueError):
            tree(self.tokens,self.scores,0)
