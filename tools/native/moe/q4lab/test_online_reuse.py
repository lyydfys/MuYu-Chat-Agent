import random
import unittest

from online_reuse import ReusePool, compare
from replay import Route


class OnlineReuseTest(unittest.TestCase):
    def test_batch_pins_and_layer_keys(self):
        pool = ReusePool(8)
        ids = bytes(range(8))
        self.assertEqual(pool.plan(0, 2, ids * 2), 8)
        self.assertEqual(pool.plan(0, 1, ids), 0)
        self.assertEqual(pool.plan(1, 1, ids), 8)
        self.assertEqual(set(pool.resident), set(range(256, 264)))
        self.assertEqual(pool.clock[:2], [3, 1])

    def test_eviction_does_not_censor_observations(self):
        pool = ReusePool(8)
        pool.plan(0, 1, bytes(range(8)))
        self.assertEqual(sum(pool.trials), 0)
        pool.plan(1, 1, bytes(range(8)))
        self.assertEqual(sum(pool.trials), 0)
        pool.plan(0, 1, bytes(range(4, 12)))
        self.assertEqual(sum(pool.trials), 8)
        self.assertEqual(sum(pool.success), 4)

    def test_capacity_and_conservation(self):
        with self.assertRaises(ValueError):
            ReusePool(0)
        pool = ReusePool(23)
        with self.assertRaisesRegex(ValueError, "exceeds capacity"):
            pool.plan(0, 3, bytes(range(24)))
        self.assertEqual(pool.clock[0], 0)
        rng = random.Random(11)
        for step in range(250):
            layer = step % 3
            ids = bytes(rng.sample(range(16), 8) + rng.sample(range(16), 8))
            selected = {layer * 256 + e for e in ids}
            expected = len(selected - pool.resident.keys())
            self.assertEqual(pool.plan(layer, 2, ids), expected)
            self.assertLessEqual(len(pool.resident), pool.capacity)
            self.assertTrue(selected.issubset(pool.resident))
            entries = [(k, c) for c, queue in enumerate(pool.queues) for k in queue]
            self.assertEqual(len(entries), len(pool.resident))
            self.assertEqual(dict(entries), pool.resident)

    def test_baseline_and_reporting(self):
        ids = bytes(range(8))
        routes = [Route(0, 1, 0, 8, 0, ids)]
        routes.extend(Route(0, 1, 8, 0, 0, ids, step=i) for i in range(3))
        routes.append(Route(1, 1, 0, 8, 0, ids, step=3))
        stats = compare(routes, 8)
        for group in ("prefill", "decode", "final_quarter"):
            self.assertEqual(stats[group], dict(baseline=8, online=8, change_pct=0))
        routes[0].misses -= 1
        with self.assertRaisesRegex(ValueError, "CRF mismatch"):
            compare(routes, 8)


if __name__ == "__main__":
    unittest.main()
