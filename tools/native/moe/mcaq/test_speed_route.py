"""Numerical and layout checks for whole-triplet selection."""
import hashlib
from io import BytesIO
import unittest
from unittest.mock import patch

import numpy as np

import speed_route as route


class RouteTests(unittest.TestCase):
    def test_threshold_and_order(self):
        energy = np.ones(256)
        self.assertEqual(route.protect(energy), list(range(64)))
        energy[129] = 100
        self.assertEqual(route.protect(energy), [129])
        energy[20] = 65
        self.assertEqual(route.protect(energy), [20, 129])
        for a in (np.zeros(256), np.ones(257), np.full(256, np.nan), -energy):
            self.assertRaises(ValueError, route.protect, a)

    def test_bad_table(self):
        meta = dict(version=1, policy="protect25", base=route.PRIMARY, donor=route.DONOR,
                    ple=route.PLE, cal=route.CAL, fit=route.FIT)
        for row in ([1, 1], [2, 1], [256], [-1], [], [True]):
            self.assertRaises(ValueError, route.validate, dict(meta, keep=[row]*40))
        self.assertRaises(ValueError, route.validate, dict(meta, keep=[[0]]*39))
        self.assertRaises(ValueError, route.validate, dict(meta, keep=[[0]]*40, fit="wrong"))

    def test_three_matrices_from_same_source(self):
        offsets = [4 + ((i*17) % 120)*256 for i in range(120)]
        a = b"head"+bytes(256*120)+b"end"
        b = b"head"+bytes([3])*(256*120)+b"end"
        sha = lambda data: hashlib.sha256(data).hexdigest()
        self.enterContext(patch.multiple(route, STRIDE=1, SIZE=len(a), positions=lambda: offsets,
                                         PRIMARY=sha(a), DONOR=sha(b)))
        rows = [[layer, 255] for layer in range(40)]
        expected = bytearray(b)
        for i, off in enumerate(offsets):
            expected[off+i//3] = expected[off+255] = 0
        out = BytesIO()
        seen = []
        info = route.stream(BytesIO(a), BytesIO(b), rows, out.write, lambda part, data: seen.append(part))
        self.assertEqual(out.getvalue(), expected)
        self.assertEqual(info["primary"], sha(expected))
        self.assertEqual(info["protected"], 80)
        self.assertEqual([seen.count(i) for i in range(3)], [10240]*3)
        for bad in (b[:-1], b+b"x", b"x"+b[1:], b[:4]+bytes(1)+b[5:]):
            self.assertRaises(ValueError, route.stream, BytesIO(a), BytesIO(bad), rows, lambda data: None)
