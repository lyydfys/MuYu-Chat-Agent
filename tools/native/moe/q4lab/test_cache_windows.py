import unittest

from cache_windows import simulate
from replay import Route


def sample():
    return [Route(layer, 1, 0, 8, 0, bytes(range(offset, offset + 8)), 1, step)
            for step, first in enumerate((0, 8, 0, 8))
            for layer, offset in enumerate((first, 0))]


class WindowsTest(unittest.TestCase):
    def test_warmup_and_exact_total(self):
        routes = sample()
        # With 24 slots, the shared pool can hold 16+8. Two 12-slot
        # windows evict at least four IDs on every alternating request.
        self.assertEqual(simulate(routes, 24, 2, 2, 2)["misses"], 0)
        self.assertGreaterEqual(simulate(routes, 24, 1, 2, 2)["misses"], 8)
        self.assertEqual(simulate(routes, 32, 1, 2, 2)["misses"], 0)
        self.assertEqual(simulate(routes, 32, 1, 0, 2)["misses"], 24)
        self.assertEqual(routes[0].step, 0)

    def test_no_cross_layer_hits_and_invalid_input(self):
        routes = sample()
        self.assertEqual(simulate(routes[:2], 16, 2, 0, 2)["misses"], 16)
        for args in [(routes, 15, 1, 0, 2), (routes, 24, 2, 4, 2),
                     (routes[:-1], 24, 2, 0, 2), (routes[1:], 24, 2, 0, 2),
                     (routes, 24, 3, 0, 2)]:
            with self.assertRaises(ValueError):
                simulate(*args)
