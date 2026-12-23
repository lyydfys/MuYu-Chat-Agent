import hashlib
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import speed_delta as delta


def sha(data):
    return hashlib.sha256(data).hexdigest()


class SpeedDelta(unittest.TestCase):
    def setUp(self):
        size = 11 + 120*256 + 9
        self.base = bytes(i % 127 for i in range(size))
        self.enterContext(patch.multiple(delta.layout, FIRST=11, SIZE=size, STRIDE=1, TENSOR=256,
                                         PRIMARY=sha(self.base), PLE=sha(b"shared")))
        self.entries = {(8, 55, 2): b"x", (39, 1, 1): b"y", (39, 1, 2): b"z"}
        self.payload = delta.encode(self.entries)
        self.digest = sha(self.payload)
        expected = bytearray(self.base)
        for key, value in self.entries.items():
            expected[delta.offset(key)] = value[0]
        self.expected = bytes(expected)

    def test_stream_applies_to_correct_extents(self):
        out = BytesIO()
        entries = delta.decode(self.payload, self.digest)
        self.assertEqual(entries, self.entries)
        expected = delta.apply(BytesIO(self.base), entries, out.write)
        self.assertEqual(sha(self.expected), expected)
        self.assertEqual(self.expected, out.getvalue())

    def test_validate_replaced_bytes_too(self):
        changed = bytearray(self.base)
        changed[delta.offset((8, 55, 2))] ^= 1
        for bad in (changed, self.base[:-1], self.base+b"_"):
            self.assertRaises(ValueError, delta.apply, BytesIO(bad), self.entries, lambda data: None)

    def test_reject_duplicate_unknown_or_partial(self):
        self.assertRaises(ValueError, delta.decode, self.payload, "wrong")
        for i in (0, 8, 12, 44, delta.HEADER.size + 3):
            data = bytearray(self.payload)
            data[i] ^= 1
            self.assertRaises(ValueError, delta.decode, data, sha(data))
        data = self.payload[:-5]+self.payload[-10:-5]
        self.assertRaises(ValueError, delta.decode, data, sha(data))
        for entries in ({}, {(23, 0, 1): b"x"}, {(24, 0, 2): b"x"}, {(0, 0, 0): b"x"},
                        {(1, i, 2): b"x" for i in range(3)}):
            self.assertRaises(ValueError, delta.encode, entries)

    def test_publication_is_atomic_and_bound_to_expected_hash(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            a, b, d, out = [root/name for name in ("base", "ple", "delta", "out")]
            a.write_bytes(self.base)
            b.write_bytes(b"shared")
            d.write_bytes(self.payload)
            args = (a, b, d, self.digest)
            self.assertRaises(ValueError, delta.materialize, *args, "bad", out)
            self.assertFalse(out.exists())
            delta.materialize(*args, sha(self.expected), out)
            first, second = sorted(out.glob("*.gguf"))
            self.assertEqual(first.read_bytes(), self.expected)
            self.assertTrue(b.samefile(second))
            self.assertRaises(ValueError, delta.materialize, *args, sha(self.expected), out)
            self.assertEqual(a.read_bytes(), self.base)
