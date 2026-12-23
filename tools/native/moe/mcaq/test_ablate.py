"""Layer selection, negative controls, and lossless MCAQ-B1 composition."""
import json
from pathlib import Path
import tempfile
import unittest

import ablate
import overlay
import quality


HASHES = ["12"*32, "34"*32]
REV = "56"*20


def sample(tag, loss):
    return dict(tag=tag, split="search", sha="a"*64, hits=int(tag != "base"),
                tokens=len(loss), top=[3]*len(loss), loss=loss)


class AblationTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.out = self.folder/"combo.mcaq"

    def source(self, name, layer, bits):
        path = self.folder/name
        blobs = [bytes([i+1])*overlay.size(b) for i, b in enumerate(bits)]
        overlay.write(path, HASHES, REV, 1, [(layer, 2, bits, blobs)])
        return path

    def test_outlier_minimum_and_winner(self):
        trials = {}
        for i in range(4):
            for name in ("a", "b"):
                tag = f"{name}-{i}"
                trials[tag] = sample(tag, [1.99]*16+[2.0]*16)
        trials["a-0"]["loss"] = [0.1]+[2.0]*31
        trials["a-1"]["loss"] = [1.9995]*32
        trials["a-2"]["loss"] = [1.99]*32
        trials["b-2"]["loss"] = [1.97]*24+[2.01]*8
        stats = ablate.score_groups(sample("base", [2.0]*32), trials)
        self.assertFalse(stats["a-0"]["eligible"])
        self.assertFalse(stats["a-1"]["eligible"])
        self.assertEqual(ablate.pick(stats, ("a", "b")), {2: "b"})
        with self.assertRaises(ValueError):
            ablate.score_groups(sample("base", [1]*31), trials)

    def test_two_sources_are_copied_verbatim(self):
        sources = {"a": self.source("a", 39, (3, 3, 4)), "b": self.source("b", 1, (4, 4, 3))}
        ablate.subset(self.out, sources, {3: "a", 0: "b"}, HASHES, REV)
        with overlay.Reader(self.out, HASHES, REV) as combo:
            self.assertEqual(list(combo.entries), [(1, 2), (39, 2)])
            for key, name in [((1, 2), "b"), ((39, 2), "a")]:
                with overlay.Reader(sources[name], HASHES, REV) as src:
                    self.assertEqual(combo.packed(*key), src.packed(*key))
            self.assertIsNone(combo.packed(14, 2))
        with self.assertRaises(ValueError):
            ablate.subset(self.out, sources, {3: "a"}, HASHES, REV)

    def test_panel_regression_or_duplicate_text_prevents_promotion(self):
        a = {"a-0": dict(eligible=True, deltaNLL=-0.02)}
        b = {"a-0": dict(eligible=False, deltaNLL=0.003)}
        result = ablate.consensus([("one", a), ("two", b)])
        self.assertFalse(result["a-0"]["eligible"])
        self.assertEqual(result["a-0"]["deltaNLL"], 0.003)
        for inputs in ([], [("one", a), ("one", b)], [("one", a), ("two", {})]):
            with self.assertRaises(ValueError):
                ablate.consensus(inputs)

    def test_missing_group_binding_and_corrupt_payload(self):
        path = self.source("a", 23, (3, 3, 3))
        for choice, hashes in [({}, HASHES), ({0: "a"}, HASHES), ({2: "a"}, HASHES[::-1])]:
            with self.assertRaises(ValueError):
                ablate.subset(self.out, {"a": path}, choice, hashes, REV)
        with path.open("r+b") as f:
            f.seek(-1, 2)
            f.write(b"\xff")
        with self.assertRaisesRegex(ValueError, "payload"):
            ablate.subset(self.out, {"a": path}, {2: "a"}, HASHES, REV)
        self.assertFalse(self.out.exists())

    def test_reject_rehashed_nonzero_reserved_bytes(self):
        path = self.source("a", 0, (3, 3, 3))
        data = bytearray(path.read_bytes())
        n = overlay.HEADER.size
        data[n+6] = 1
        data[n-32:n] = overlay.digest(data[:n-32]+data[n:4096])
        path.write_bytes(data)
        with self.assertRaisesRegex(ValueError, "directory"):
            overlay.Reader(path, HASHES, REV)

    def test_control_requires_active_fp32_path_and_separate_text(self):
        ref = sample("control", [1.2]*32)
        trial = sample("selected", [1.1]*32)
        for row in (ref, trial):
            (self.folder/f"search-{row['tag']}.json").write_text(json.dumps(row))
        self.assertLess(quality.compare(ref, trial, reference="control")["deltaNLL"], 0)
        with self.assertRaises(ValueError):
            quality.compare(ref, trial)
        with self.assertRaises(ValueError):
            quality.compare(dict(ref, hits=0), trial, reference="control")
        with self.assertRaises(ValueError):
            quality.summarize(self.folder, "selected", ["search"], reference="control",
                              excluded=[trial["sha"]])


if __name__ == "__main__":
    unittest.main()
