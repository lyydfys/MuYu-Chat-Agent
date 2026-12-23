import unittest

from exclusive_cache import Host, STRIDE, study
from replay import H, Route


def sample(step=0, rows=1):
    return Route(39, rows, 0, 1, 0, b"", step=step)


class ExclusiveCacheTest(unittest.TestCase):
    def test_retains_displaced_not_incoming(self):
        old, new = 255, 39 * 256 + 255
        host = Host(1, True)
        for step in range(12):
            key, previous = (new, old) if step % 2 else (old, new)
            host.update(sample(step), [(key, previous if step else None)], {key})
        self.assertEqual(set(host.index), {3 * old + p for p in range(3)})
        self.assertEqual((host.hits, host.writes), (0, 3))
        host.update(sample(12), [(old, new)], {old})
        self.assertEqual(host.hits, 3)
        self.assertEqual(host.metrics()["avg_duplicate_bytes"], 0)
        self.assertNotIn(3 * old, host.index)
        host.update(sample(13, 32), [(new, old)], {new})
        self.assertEqual(host.index, {})

    def test_inclusive_traffic_and_idle_rows(self):
        host = Host(1, False)
        for step in range(4):
            host.update(sample(step), [(0, None)], {0})
        self.assertEqual((host.hits, host.writes), (3, 3))
        self.assertEqual(host.metrics()["source_bytes"], STRIDE * 9)
        self.assertEqual(host.metrics()["avg_duplicate_bytes"], STRIDE * 3 // 2)

    def test_complete_trace_rejects_changed_counter(self):
        def make(hits):
            body = b"".join(
                H.pack(2, layer, 1, hits, 8 - hits, 0) + bytes(range(8))
                for layer in range(40)
            ) + H.pack(3, 0, 0, 0, 1, 0)
            return H.pack(0x314C3451, 32, 320, len(body), 0, 1) + body

        report = study(make(0), 1)
        self.assertEqual(report["decode_misses"], 320)
        self.assertEqual(report["verified_routes"], 40)
        self.assertEqual([h["lookup_parts"] for h in report["host"]], [960, 960])
        with self.assertRaisesRegex(ValueError, "device mismatch"):
            study(make(1), 1)

    def test_budget(self):
        for n in (0, -1, 641):
            with self.assertRaises(ValueError):
                Host(n, True)


if __name__ == "__main__":
    unittest.main()
