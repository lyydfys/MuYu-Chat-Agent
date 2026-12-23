import struct
import unittest

from replay import H, PROFILE, SUMMARY, SUMMARY_V3, SUMMARY_V4, Route, header, parse, replay


def trace(body, drops=0, active=1):
    return H.pack(0x314C3451, 32, 320, len(body), drops, active) + body


def batch(n, hits=0):
    return b"".join(
        H.pack(2, i, n, hits, 8 - hits, 123) + bytes(range(8)) * n for i in range(40)
    )


class Q4TraceTest(unittest.TestCase):
    def test_fine_cache_requires_an_actual_v6_record(self):
        body = batch(1) + H.pack(3, 0, 0, 0, 1, 0)
        for v, hvx, features, bins in [(5, 5, 168, 1), (6, 5, 168, 4),
                                         (6, 4, 168, None), (6, 5, 128, None)]:
            tag = 0x304C3451 + (v << 24)
            data = H.pack(tag, 32, 320, len(body), 0, 1)
            data += SUMMARY_V4.pack(tag + 65536, features, hvx, 53, *([0] * 28)) + body
            if bins is None:
                with self.assertRaises(AssertionError):
                    parse(data)
                continue
            rows = parse(data)[3]
            self.assertEqual({r.bins for r in rows}, {bins})
            self.assertEqual(replay(iter(rows), 320, verify=True), (320, 0))
            with self.assertRaises(ValueError):
                replay(rows, 320, verify=True, bins=5 - bins)

    def test_post_plan_membership_and_fine_victim(self):
        ids = [
            [13, 6, 12, 0, 4, 8, 7, 3], [12, 4, 7, 5, 9, 3, 2, 11],
            [2, 12, 1, 9, 4, 8, 13, 7], [1, 11, 13, 10, 5, 7, 12, 2],
            [6, 5, 9, 10, 3, 8, 7, 11], [13, 8, 4, 0, 12, 10, 1, 5],
            [13, 6, 11, 10, 0, 7, 5, 1], [11, 5, 13, 1, 3, 9, 8, 6],
        ]
        rows = [Route(0, 1, 0, 0, 0, bytes(e), 1, i - 1) for i, e in enumerate(ids)]
        for bins, survivor in ((1, 12), (4, 10)):
            observed = []
            def after(row, keys):
                self.assertTrue(set(row.ids).issubset(keys))
                self.assertLessEqual(len(keys), 11)
                observed.append(set(keys))
            replay(rows, 11, on_plan=after, bins=bins)
            self.assertEqual(len(observed), len(rows) - 1)
            self.assertEqual(observed[-1], set(ids[-1]) | {0, 7, survivor})

    def test_fusion_and_exclusive_cache_are_versioned(self):
        for v, hvx, flags in [(5, 5, 53), (5, 6, 53), (5, 5, 64), (4, 5, 21), (4, 4, 53)]:
            magic = 0x304C3451 + (v << 24)
            data = H.pack(magic, 32, 2469, 0, 0, 0)
            data += SUMMARY_V4.pack(magic + 65536, 169, hvx, flags, *([0] * 28))
            if (v, hvx, flags) == (5, 5, 53):
                self.assertEqual(header(data)[4]["experts"], 53)
            else:
                with self.assertRaises(AssertionError):
                    header(data)

    def test_direct_io_and_disjoint_wait_times(self):
        data = H.pack(0x344C3451, 32, 2469, 0, 0, 0)
        stats = [0x344D3451, 40, 4, 15, 8, 2, 24, 20, 3, 2, 3, 10, 360, 240, 240, 2400,
                 240, 2, 17, 14, 3, 15, 6, 0, 1, 3, 7, 1, 3, 1, 7, 2]
        self.assertEqual(header(data + SUMMARY_V4.pack(*stats))[4]["directParts"], 7)
        for i, bad in ((0, 0x334D3451), (24, 0), (25, 9), (26, 10), (28, 4), (31, 1)):
            broken = stats.copy()
            broken[i] = bad
            with self.assertRaises(AssertionError):
                header(data + SUMMARY_V4.pack(*broken))

    def test_disjoint_expert_passes_and_profile(self):
        data = H.pack(0x334C3451, 32, 2469, 0, 0, 0)
        stats = [0x334D3451, 63, 4, 7, 8, 2, 24, 20, 3, 2, 3, 10, 360, 240, 240, 2400,
                 240, 2, 17, 14, 3, 15, 6, 1]
        times = [0] * 512
        times[10:12] = [500, 2]
        times[266:268] = [1500, 5]
        payload = SUMMARY_V3.pack(*stats) + PROFILE.pack(*times)
        self.assertEqual(header(data + payload)[4]["profile"], {5: [500, 2, 1000, 3]})
        for i, bad in ((16, 241), (17, 3), (19, 15), (22, 16)):
            broken = stats.copy()
            broken[i] = bad
            with self.assertRaises(AssertionError):
                header(data + SUMMARY_V3.pack(*broken) + PROFILE.pack(*times))
        times[266] = 499
        with self.assertRaises(AssertionError):
            header(data + SUMMARY_V3.pack(*stats) + PROFILE.pack(*times))

    def test_extended_header_and_changing_widths(self):
        body = batch(6) + H.pack(3, 101, 5, 2, 3, 1)
        body += batch(1, 8) + H.pack(3, 104, 0, 0, 1, 0)
        body += batch(3, 8) + H.pack(3, 105, 2, 0, 0, 1)
        s = [0x324D3451, 15, 2, 7, 8, 2, 24, 20, 3, 2, 3, 10, 360, 240, 240, 2400]
        data = H.pack(0x324C3451, 32, 320, len(body), 0, 1) + SUMMARY.pack(*s) + body
        self.assertEqual(header(data)[4]["streamNodes"], 240)
        self.assertEqual([w for _, w, *_ in parse(data)[4]], [5, 0, 2])
        for i, bad in ((0, 0), (1, 32), (2, 3), (3, 8), (9, 4), (10, 2), (11, 21), (14, 250)):
            broken = s.copy()
            broken[i] = bad
            with self.assertRaises(AssertionError):
                parse(data[:24] + SUMMARY.pack(*broken) + body)

    def test_logits_only_prefill(self):
        # Earlier chunks skip layer 39, which needs logits for the last row only.
        first = batch(32)[: 39 * (24 + 32 * 8)]
        last = batch(5, 8)[: 39 * (24 + 5 * 8)] + batch(1)[-32:]
        body = (
            H.pack(1, 39, 0, 1, 0, 0)
            + first
            + last
            + batch(4, 8)
            + H.pack(3, 37, 3, 2, 3, 1)
        )
        _, slots, _, routes, _, pre = parse(trace(body))
        self.assertEqual(pre, {32: 1, 5: 1})
        self.assertEqual(replay(routes, slots, verify=True), (0, 0))

    def test_replay(self):
        body = (
            H.pack(1, 0, 32, 0, 0, 0)
            + batch(32)
            + batch(4, 8)
            + H.pack(3, 32, 3, 2, 3, 1)
            + batch(1, 8)
        )
        cap, slots, plans, routes, steps, pre = parse(trace(body))
        self.assertEqual(
            (cap, slots, steps, pre, plans),
            (32, 320, [(32, 3, 2, 3, 1)], {32: 1}, {"32/bypass0": 1}),
        )
        self.assertEqual([r.keep for r in routes[::40]], [32, 3, 1])
        self.assertEqual([r.step for r in routes[::40]], [-1, 0, 1])
        self.assertEqual(replay(routes, slots, verify=True), (0, 0))
        self.assertEqual(replay(routes, 160)[0], 640)

    def test_bad_trace(self):
        body = batch(4) + H.pack(3, 32, 3, 2, 3, 1)
        for data in (
            trace(body, 1),
            trace(body, active=0),
            trace(body)[:-1],
            trace(body[56:]),
            trace(body + body),
            trace(body[:-24] + H.pack(3, 32, 2, 2, 3, 1)),
        ):
            with self.assertRaises((AssertionError, struct.error)):
                parse(data)

    def test_divergence(self):
        route = Route(0, 1, 8, 0, 1, bytes(range(8)), 1, 0)
        with self.assertRaises(ValueError):
            replay([route], 320, verify=True)

    def test_evict(self):
        def row(ids, miss):
            return Route(0, 1, 8 - miss, miss, 0, bytes(ids), 1, 0)

        seq = [row(range(8), 8), row(range(1, 9), 1), row(range(8), 1)]
        self.assertEqual(replay(seq, 8, verify=True), (10, 0))

    def test_residency_precedes_current_plan(self):
        warm = Route(0, 1, 0, 8, 1, bytes(range(8)), 1, -1)
        a = Route(0, 1, 7, 1, 1, bytes(range(1, 9)), 1, 0)
        b = Route(1, 1, 0, 8, 1, bytes(range(8)), 1, 0)
        calls = []
        def observe(row, misses, resident):
            calls.append((row.layer, misses, resident))
        self.assertEqual(replay([warm, a, b], 8, verify=True, on_misses=observe), (9, 0))
        self.assertEqual(calls, [(0, (8,), bytes([1] * 8 + [0] * 248)),
                                 (1, tuple(range(8)), bytes(256))])


if __name__ == "__main__":
    unittest.main()
