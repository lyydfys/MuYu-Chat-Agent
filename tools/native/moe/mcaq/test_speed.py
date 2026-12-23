"""Regression tests for MCAQ-Speed. Tiny load fixtures, no model download."""
import hashlib
from io import BytesIO
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import torch

import speed_fit as fit
import speed_pack as pack


class Importance(unittest.TestCase):
    def test_rare_route(self):
        x = torch.tensor([[1., 0.], [0., 3.]])
        torch.testing.assert_close(fit.importance(x, torch.zeros(2)), torch.tensor([0.5, 4.5]))
        torch.testing.assert_close(fit.importance(x, torch.tensor([1., 0.])), torch.tensor([.75, 2.25]))
        with self.assertRaises(ValueError):
            fit.importance(x, torch.tensor([float("nan"), 0.]))
        with self.assertRaises(ValueError):
            fit.importance(x, torch.zeros(3))

    def test_strictly_improve_both_captures(self):
        self.assertTrue(fit.stable([2]*4, [1]*4))
        for score in (2, 3, -1, float("nan"), float("inf")):
            for i in range(4):
                current = [1]*4
                current[i] = score
                self.assertFalse(fit.stable([2]*4, current))
        self.assertFalse(fit.stable([1]*3, [0]*3))


class Streaming(unittest.TestCase):
    def setUp(self):
        size = 3 + 120*256 + 4
        self.enterContext(patch.multiple(pack.layout, FIRST=3, SIZE=size, STRIDE=1, TENSOR=256))
        self.base = bytearray(b"pre" + bytes(120*256) + b"post")
        self.donor = bytearray(b"XXX" + bytes(120*256) + b"XXXX")
        for idx, pos in enumerate(pack.layout.positions()):
            self.base[pos:pos+256] = bytes([idx])*256
            self.donor[pos:pos+256] = bytes([idx+120])*256

    def test_all_physical_banks_and_last_projection(self):
        sink = BytesIO()
        tiles = []
        result = pack.stream(BytesIO(self.base), BytesIO(self.donor), {(39, 255): b"!"}, sink.write,
                             lambda part, data: tiles.append(part))
        data = sink.getvalue()
        self.assertEqual(hashlib.sha256(data).hexdigest(), result["primary"])
        self.assertEqual(data[:3]+data[-4:], b"prepost")
        self.assertEqual(tiles.count(2), 10240)
        for idx, pos in enumerate(pack.layout.positions()):
            layer, part = divmod(idx, 3)
            source = self.donor if part == 2 or (part == 1 and layer >= 24) else self.base
            expected = source[pos:pos+256]
            if idx == 119:
                expected[-1] = ord("!")
            self.assertEqual(data[pos:pos+256], expected)
            self.assertEqual(result["banks"][f"{layer}.{part}"], hashlib.sha256(expected).hexdigest())

    def test_short_read_and_unused_patch(self):
        for a, b, delta in [(self.base[:-1], self.donor, {}), (self.base, self.donor[:11], {}),
                            (self.base, self.donor, {(0, 256): b"1"}),
                            (self.base, self.donor, {(2, 255): b"22"})]:
            with self.assertRaises(ValueError):
                pack.stream(BytesIO(a), BytesIO(b), delta, lambda data: None)

    def test_publish_does_not_replace_or_leak(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "candidate"
            args = SimpleNamespace(out=out, base=None, ple=None, calibrated=None,
                                   fit=None, codec=None, hot=False)
            with patch.object(pack, "assemble", side_effect=InterruptedError):
                self.assertRaises(InterruptedError, pack.publish, args)
            self.assertFalse(list(Path(tmp).iterdir()))
            out.mkdir()
            self.assertRaises(ValueError, pack.publish, args)

    def test_hot_policy_preserves_non_selected_experts(self):
        sink = BytesIO()
        pack.stream(BytesIO(self.base), BytesIO(self.donor), {(23, 1): b"A", (24, 254): b"B"},
                    sink.write, hot=True)
        positions = pack.layout.positions()
        expected = self.base.copy()
        expected[positions[3*23+2]+1] = ord("A")
        expected[positions[3*24+2]+254] = ord("B")
        at = positions[3*24+1]+254
        expected[at] = self.donor[at]
        self.assertEqual(sink.getvalue(), expected)

    def test_only_fitted_and_identified_projections(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sha = lambda data: hashlib.sha256(data).hexdigest()
            selection = dict(revision=pack.REVISION, selection=[[0, 1] for _ in range(40)])
            ids = sha(json.dumps(selection).encode())
            self.enterContext(patch.object(pack, "IDS", ids))
            rows = [dict(layer=l, expert=e, before=[1]*4, after=[1]*4, accepted=False)
                    for l in range(40) for e in range(2)]
            rows[0].update(after=[0.5]*4, accepted=True, sha256=sha(b"x"), method="codes")
            config = dict(version=1, base=pack.layout.PRIMARY, calibrated=fit.DONOR,
                          teacher=pack.REVISION, selection=ids, cal=fit.CAL, fit=fit.FIT,
                          library=fit.LIB, records=rows)
            file = root / "fit.json"
            file.write_text(json.dumps(config))
            data = root / "0-0.q2"
            data.write_bytes(b"x")
            self.assertEqual(pack.changes(root)[0], {(0, 0): b"x"})
            data.write_bytes(b"y")
            self.assertRaises(ValueError, pack.changes, root)
            data.write_bytes(b"x")
            rows[-1]["expert"] = 0
            file.write_text(json.dumps(config))
            self.assertRaises(ValueError, pack.changes, root)
