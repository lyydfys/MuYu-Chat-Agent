import unittest
import numpy as np

from fit_htp_lattice import DEPTH, K, ROW, best_rounds, delivery, fit, labels


class LatticeTest(unittest.TestCase):
    def test_shorter_jump_can_win(self):
        self.assertEqual(best_rounds([2, 4, 1, 1, 1]), 2)
        self.assertEqual(best_rounds([]), 0)

    def setUp(self):
        self.x = np.zeros((DEPTH, ROW), dtype='f4')
        self.x[:, :K] = np.arange(K)
        self.x[:, K:] = -10
        self.x[:, K+1] = 10
        self.x[1, K+K+2] = 100

    def test_parent_and_missing_rank(self):
        d, x, y = labels([(self.x[None], [42, 1, 2, 50, 1])])
        self.assertEqual(d.tolist(), [0, 1, 2])
        self.assertEqual(y.tolist(), [1, 2, K])
        self.assertEqual(x[1].argmax(), 2)
        params = fit((d, x, y))
        self.assertTrue(np.isfinite(params).all())
        self.assertEqual(delivery(self.x, [1, 2, 50, 1], *params), 3)

    def test_terminal_and_empty(self):
        params = (np.ones(DEPTH), np.zeros(DEPTH))
        self.assertEqual(delivery(self.x, [1], *params), 1)
        self.assertEqual(delivery(self.x, [50, 1], *params), 1)
        with self.assertRaises(ValueError):
            labels([])


if __name__ == '__main__':
    unittest.main()

