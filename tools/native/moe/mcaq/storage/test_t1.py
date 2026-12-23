import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import pack_t1 as t1


class T1Layout(unittest.TestCase):
    def test_dense_banks_at_16k(self):
        offsets = t1.positions()
        self.assertEqual(len(set(offsets)), 120)
        self.assertEqual(sorted(offsets), [t1.FIRST + i*t1.TENSOR for i in range(120)])
        self.assertEqual(t1.HEADER, 15264)
        self.assertTrue(all((off + t1.HEADER) % 16384 == 0 for off in offsets))
        self.assertEqual(t1.STRIDE % 16384, 0)
        self.assertLessEqual(max(offsets) + t1.TENSOR, t1.SIZE)
        self.assertEqual(offsets[8*3], t1.FIRST + 28*t1.TENSOR)
        self.assertEqual(offsets[10*3], t1.FIRST + 16*t1.TENSOR)

    def test_reject_permutation(self):
        offsets = list(t1.positions())
        offsets[0], offsets[3] = offsets[3], offsets[0]
        with self.assertRaises(ValueError):
            t1.make_header(offsets)

    def test_reject_header_changes(self):
        h = t1.make_header(t1.positions())
        n = t1.SIZE + t1.HEADER
        t1.check_header(h, n)
        for at in (0, 7, 8, 12, 16, 21, 40, 48, 56, 72, 104, 136, 1095, len(h)-1):
            with self.subTest(at=at), self.assertRaises(ValueError):
                bad = bytearray(h)
                bad[at] ^= 1
                t1.check_header(bad, n)
        for data, size in ((h[:-1], n), (h, n-1), (h, n+1)):
            with self.assertRaises(ValueError):
                t1.check_header(data, size)


class T1Publication(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = Path(tmp.name)
        self.raw = self.dir / "first"
        self.raw.write_bytes(b"raw")
        self.ple = self.dir / "second"
        self.ple.write_bytes(b"ple")
        self.out = self.dir / "model.mcaq"
        self.link = self.out.with_suffix(".ple")
        for name, value in [("SIZE", 4), ("PLE_SIZE", 3), ("PLE", t1.digest(self.ple))]:
            p = patch.object(t1, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.data = t1.make_header(t1.positions()) + b"test"
        self.sha = hashlib.sha256(self.data).hexdigest()
        p = patch.object(t1, "T1_SHA256", self.sha)
        p.start()
        self.addCleanup(p.stop)

    def run_writer(self, interpose=lambda: None):
        def encode(primary, ple, codec, emit, workers):
            emit(self.data)
            interpose()
            return {"sha256": self.sha}
        with patch.object(t1, "encode", side_effect=encode):
            return t1.publish(self.raw, self.ple, None, self.out)

    def test_two_volume_no_extra_ple_and_no_source_dependency(self):
        self.run_writer()
        self.assertTrue(self.link.samefile(self.ple))
        self.raw.unlink()
        self.ple.unlink()
        t1.verify_pair(self.out, self.link, self.sha)
        with self.assertRaises(FileExistsError):
            self.run_writer()

    def test_recover_after_ple_published(self):
        self.link.hardlink_to(self.ple)
        self.run_writer()
        t1.verify_pair(self.out, self.link, self.sha)

    def test_interruption(self):
        def cancel():
            raise InterruptedError
        with self.assertRaises(InterruptedError):
            self.run_writer(cancel)
        self.assertEqual(set(self.dir.iterdir()), {self.ple, self.raw})
        self.run_writer()

    def test_conflicting_ple(self):
        self.link.write_bytes(b"old")
        with self.assertRaises(FileExistsError):
            self.run_writer()
        self.assertFalse(self.out.exists())
        self.assertEqual(self.link.read_bytes(), b"old")

    def test_concurrent_publisher(self):
        with self.assertRaises(FileExistsError):
            self.run_writer(lambda: self.out.write_bytes(b"old"))
        self.assertEqual(self.out.read_bytes(), b"old")

    def test_corrupt_payload(self):
        self.data = self.data[:-1] + b"x"
        with self.assertRaises(ValueError):
            self.run_writer()
        self.assertFalse(self.out.exists())
        self.assertFalse(self.link.exists())

    def test_corrupt_ple(self):
        with self.assertRaises(ValueError):
            self.run_writer(lambda: self.ple.write_bytes(b"bad"))
        self.assertFalse(self.out.exists())


if __name__ == "__main__":
    unittest.main()
