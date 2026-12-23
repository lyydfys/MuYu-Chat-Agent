"""Offline cache ordering and trace rejection tests."""

import io
import struct
import unittest

from tile_order import Route, observer_routes, select


def record(layer):
    return (struct.pack("<3i", 1, layer, 1) + bytes((2048 + 256) * 4) +
            struct.pack("<11i", 2, layer, 1, *range(8)))


class TileOrderTest(unittest.TestCase):
    def test_observer_reader(self):
        raw = (struct.pack("<2i", -1, 0) + b"".join(record(i) for i in range(40)) +
               struct.pack("<5i", -2, 1, 0, 0, 42))
        rows = list(observer_routes(io.BytesIO(raw)))
        self.assertIsNone(rows[0])
        self.assertEqual([r.layer for r in rows[1:]], list(range(40)))
        self.assertTrue(all(r.ids == bytes(range(8)) and r.step == 0 for r in rows[1:]))
        for bad in (raw[:4], raw[:-1], raw[:-20], raw + b"x",
                    raw[:8] + record(1) + raw[8:],
                    raw[:-52] + bytes(32) + raw[-20:]):
            with self.assertRaises(ValueError):
                list(observer_routes(io.BytesIO(bad)))

    def test_repeated_misses_take_priority_over_resident_hits(self):
        # The first two layer requests use only one bank. Interleaving a
        # full set of other layers forces repeated evictions from a small bank.
        routes = []
        for step in range(3):
            for layer in range(40):
                ids = bytes(range(248, 256)) if layer == 0 else bytes(range(8))
                routes.append(Route(layer, 1, 0, 0, 0, ids, 1, step))
        for bins in (1, 4):
            order, summary = select([routes], 256, bins, 3)
            self.assertEqual(order[0], [248, 249, 250])
            self.assertTrue(all(len(ids) == len(set(ids)) == 3 for ids in order))
            self.assertGreater(summary["selectedRepeatMisses"], 0)
            self.assertLess(summary["selectedRepeatMisses"], summary["logicalRepeatMisses"])
            _, cold = select([routes[:40], routes[:40]], 256, bins, 8)
            self.assertEqual(cold["logicalRepeatMisses"], 0)
            _, resident = select([routes], 10240, bins, 8)
            self.assertEqual(resident["logicalRepeatMisses"], 0)
            self.assertEqual(resident["indexedBytes"], 330973184)

    def test_bad_limits(self):
        for slots, bins, count in ((128, 1, 1), (256, 2, 1), (256, 1, 257)):
            with self.assertRaises(ValueError):
                select([[]], slots, bins, count)
        with self.assertRaises(ValueError):
            select([], 256, 1, 1)


if __name__ == "__main__":
    unittest.main()
