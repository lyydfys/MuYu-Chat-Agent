"""No model or native library needed to exercise the conversion boundaries."""
from pathlib import Path
import hashlib
import json
import tempfile
import unittest
from unittest.mock import patch

import torch

import q2v2
import q2v2_batches as batches
import q2v2_pack as pack
from storage import pack_t1 as t1


class BatchTests(unittest.TestCase):
    def setUp(self):
        root = tempfile.TemporaryDirectory()
        self.addCleanup(root.cleanup)
        self.root = Path(root.name)
        self.cfg = dict(version=2, primary=t1.PRIMARY, ple=t1.PLE,
                        teacher=pack.REVISION, index=pack.INDEX_SHA256, adjustDown=False)
        self.identity, todo = batches.prepare(self.root, self.cfg)
        self.assertEqual(len(todo), 1280)
        self.path = batches.path_for(self.root, 2, 248)

    def record(self, mask=0):
        data = batches.RECORD.pack(batches.MAGIC, 2, 248, mask, self.identity,
                                   bytes(32), bytes(32)) + bytes(batches.BODY)
        return data + hashlib.sha256(data).digest()

    def check(self, data):
        return batches.unpack(data, 2, 248, self.identity)

    def test_corrupt_or_misplaced(self):
        data = self.record()
        for bad in (data[:-1], data+b"x", self.record(256), data[:-2]+b"xx"):
            with self.assertRaises(ValueError):
                self.check(bad)
        for l, start, tag in [(1, 248, self.identity), (2, 0, self.identity), (2, 248, bytes(32))]:
            with self.assertRaises(ValueError):
                batches.unpack(data, l, start, tag)
        for key in [(-1, 0), (40, 0), (0, 255), (0, -8), (0, 256)]:
            with self.assertRaises(ValueError):
                batches.path_for(self.root, *key)

    def test_publish_failure_resume_and_recipe(self):
        data = self.record()
        with self.assertRaises(ValueError):
            batches.publish(self.path, data[:-1], self.check)
        self.assertEqual([f.name for f in self.root.iterdir()], ["recipe.json"])
        batches.publish(self.path, data, self.check)
        with self.assertRaises(FileExistsError):
            batches.publish(self.path, data, self.check)
        _, todo = batches.prepare(self.root, self.cfg)
        self.assertEqual(len(todo), 1279)
        self.assertNotIn((2, 248), todo)
        with self.assertRaises(ValueError):
            batches.prepare(self.root, dict(self.cfg, adjustDown=True))
        with self.assertRaises(FileNotFoundError):
            pack.catalog(self.root, self.identity.hex())
        with self.assertRaises(ValueError):
            pack.catalog(self.root, "ff"*32)
        self.path.write_bytes(data[:-1])
        with self.assertRaises(ValueError):
            batches.prepare(self.root, self.cfg)

    def test_reject_unexpected_adjustment(self):
        self.path.write_bytes(self.record(1))
        with patch.object(batches, "keys", return_value=[(2, 248)]):
            with self.assertRaises(ValueError):
                pack.catalog(self.root, self.identity.hex())

    def test_expert_major_to_physical_banks(self):
        rows = {(9, start): start for start in range(0, 256, 8)}
        def read(folder, key, identity):
            start = key[1]
            return b"".join(bytes((e, i)) for e in range(start, start+8)
                            for i in range(3)), start
        with patch.object(batches, "read", read), patch.object(t1, "STRIDE", 2):
            for i in range(3):
                blocks = list(pack.projection(self.root, 9, i, self.identity, rows))
                self.assertEqual(blocks, [bytes((e, i)) for e in range(256)])
            rows[9, 0] = 1
            with self.assertRaises(ValueError):
                next(pack.projection(self.root, 9, 2, self.identity, rows))

    def test_tile_binding_and_seal(self):
        key = "12"*32
        h = pack.header_for(key)
        self.assertEqual(h[72:104], bytes.fromhex(key))
        self.assertEqual(h[104:136], bytes.fromhex(t1.PLE))
        with self.assertRaises(ValueError):
            pack.header_for(t1.PRIMARY)
        with self.assertRaises(ValueError):
            t1.check_header(h, t1.SIZE+t1.HEADER)
        sink = pack.TileDigest(key)
        sink.write(bytes(t1.HEADER))
        with self.assertRaises(ValueError):
            sink.seek(0)
        with patch.object(t1, "SIZE", 4):
            sink.write(b"abcd")
            sink.seek(0)
            sink.write(h)
        self.assertEqual(sink.check.hexdigest(), hashlib.sha256(h+b"abcd").hexdigest())
        with self.assertRaises(ValueError):
            sink.write(b"x")

    def test_require_absolute_and_routed_improvement(self):
        self.assertTrue(q2v2.passes((1., 2.), (.99, 1.9)))
        for new in [(1.01, 1.), (.5, 2.), (.1, 1.999)]:
            self.assertFalse(q2v2.passes((1., 2.), new))
        self.assertFalse(q2v2.passes((1., 0.), (.5, 0.)))
        with self.assertRaises(ValueError):
            q2v2.loss(torch.zeros(1, 2048), [torch.zeros(s) for s in q2v2.overlay.SHAPES],
                      [torch.zeros(s) for s in q2v2.overlay.SHAPES], torch.tensor([float("nan")]))


if __name__ == "__main__":
    unittest.main()
