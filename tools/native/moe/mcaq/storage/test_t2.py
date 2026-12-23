import ctypes
import hashlib
from pathlib import Path
import struct
import tempfile
import unittest
from unittest.mock import patch

import pack_t1 as base
import pack_t2 as t2


class ExpertMajor(unittest.TestCase):
    def test_converter_moves_the_correct_expert_and_projection(self):
        # Give every projection a different identity, including layers 8-15.
        # Tiny records exercise every strip of the real streaming writer.
        stride = 4
        first = 3
        begin = first + base.HEADER
        end = begin + 30720*stride
        with tempfile.TemporaryDirectory() as folder:
            primary = Path(folder) / "source"
            ple = Path(folder) / "ple"
            ple.write_bytes(b"ple")
            self.enterContext(patch.multiple(base, STRIDE=stride, FIRST=first, TENSOR=256*stride))
            self.enterContext(patch.multiple(t2, BEGIN=begin, END=end))
            raw = bytearray(b"abc" + bytes(30720*stride) + b"tail")
            expected = bytearray()
            offsets = base.positions()
            for layer in range(40):
                for expert in range(256):
                    for part in range(3):
                        key = bytes([layer, expert, part, 0])
                        at = offsets[3*layer+part] + expert*stride
                        raw[at:at+stride] = key
                        expected.extend(key[:3] + bytes([part+1]))
            primary.write_bytes(raw)
            self.enterContext(patch.multiple(base, PRIMARY=base.digest(primary), SIZE=len(raw),
                                             PLE=base.digest(ple), PLE_SIZE=3))
            out = t2.make_header() + b"abc" + expected + b"tail"
            self.enterContext(patch.object(t2, "T2_SHA256", hashlib.sha256(out).hexdigest()))

            class Codec:
                @staticmethod
                def mcaq_offsets(path, directory, n):
                    directory[:] = offsets
                    return n == 120

                @staticmethod
                def mcaq_pack(part, data, target, size):
                    ctypes.memmove(target, data[:3] + bytes([part+1]), size)
                    return size == stride

            with patch.object(base, "load_codec", return_value=Codec()):
                result = bytearray()
                info = t2.encode(primary, ple, None, result.extend)
                self.assertEqual(info["bytes"], len(out))
                self.assertEqual(result, out)

    def test_physical_extent_is_bijective_and_aligned(self):
        current = t2.BEGIN
        for layer in range(40):
            for expert in range(256):
                for part in range(3):
                    at = t2.offset(layer, expert, part)
                    self.assertEqual(at, current)
                    self.assertEqual(at % 16384, 0)
                    current += base.STRIDE
        self.assertEqual(current, t2.END)
        self.assertLess(current, base.SIZE + base.HEADER)

    def test_logical_source_order_is_not_the_physical_order(self):
        header = t2.make_header()
        self.assertEqual(header[:8], b"MCAQT002")
        self.assertEqual(struct.unpack_from("<I", header, 12)[0], 2)
        for i in range(120):
            self.assertEqual(struct.unpack_from("<Q", header, 136 + 8*i)[0],
                             t2.offset(i//3, 0, i%3))
        self.assertLess(t2.offset(8, 255, 2), t2.offset(9, 0, 0))
        self.assertGreater(base.positions()[24], base.positions()[30])
        self.assertRaises(ValueError, base.check_header, header, base.SIZE + base.HEADER)

    def test_invalid_ids(self):
        for key in [(-1, 0, 0), (40, 0, 0), (0, -1, 0), (0, 256, 0), (0, 0, -1), (0, 0, 3)]:
            self.assertRaises(ValueError, t2.offset, *key)


class T2Pair(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.ple = self.root / "original"
        self.ple.write_bytes(b"ple")
        self.target = self.root / "test.mcaq"
        self.link = self.target.with_suffix(".ple")
        for name, value in [("SIZE", 4), ("PLE_SIZE", 3), ("PLE", base.digest(self.ple))]:
            self.enterContext(patch.object(base, name, value))
        self.payload = t2.make_header() + b"data"
        self.expected = hashlib.sha256(self.payload).hexdigest()
        self.enterContext(patch.object(t2, "T2_SHA256", self.expected))

    def write(self, payload, interrupt=False):
        def encode(primary, ple, lib, emit, workers):
            emit(payload)
            if interrupt:
                raise InterruptedError
            return {"sha256": self.expected}
        with patch.object(t2, "encode", side_effect=encode):
            t2.publish(None, self.ple, None, self.target)

    def test_trusted_body_only(self):
        self.assertRaises(ValueError, self.write, self.payload[:-1] + b"x")
        self.assertRaises(ValueError, self.write, self.payload[:-1])
        self.assertFalse(self.target.exists())
        self.assertFalse(self.link.exists())

    def test_wrong_directory_even_with_matching_digest(self):
        for index in (0, 7, 12, 136, 1095, base.HEADER - 1):
            changed = bytearray(self.payload)
            changed[index] ^= 1
            self.target.write_bytes(changed)
            with self.assertRaisesRegex(ValueError, "directory"):
                t2.verify_pair(self.target, self.ple, base.digest(self.target))

    def test_interrupted_publish_and_reuse(self):
        self.assertRaises(InterruptedError, self.write, self.payload, True)
        self.assertEqual(list(self.root.iterdir()), [self.ple])
        self.link.hardlink_to(self.ple)
        self.write(self.payload)
        self.ple.unlink()
        t2.verify_pair(self.target, self.link, self.expected)
        self.assertRaises(FileExistsError, self.write, self.payload)
        self.link.write_bytes(b"bad")
        self.assertRaises(ValueError, t2.verify_pair, self.target, self.link, self.expected)


if __name__ == "__main__":
    unittest.main()
