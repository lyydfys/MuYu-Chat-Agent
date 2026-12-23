import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import export_t3
import check_t3


class T3Evidence(unittest.TestCase):
    log = """MCAQ T3: rolling prefill workers=5
MCA hybrid: switch prompt_bytes=1032192
MCAQ T3: batches=1 pieces=3 bytes=1032192 fallback=0
MCA hybrid: prompt_rows=32 prompt_calls=1 verify_rows=16 verify_calls=2 pairs=1 prompt_bytes=1032192
MCA wave: layers=0 grouped=0 bytes=0 direct=0 parts=0 failed=0 faults=0
"""

    def test_memory_traffic_can_be_positive_with_no_staging(self):
        self.assertEqual(check_t3.counters(self.log)["packedBytes"], 1032192)

    def test_reject_mixed_paths_or_inconsistent_totals(self):
        for suspect in (self.log * 2, "MCA wave: init=0\n" + self.log,
                        self.log.replace("fallback=0", "fallback=1"),
                        self.log.replace("pieces=3", "pieces=2"),
                        self.log.replace("direct=0", "direct=1"),
                        self.log.replace("pairs=1", "pairs=0"),
                        self.log.replace("bytes=1032192", "bytes=1", 1)):
            with self.subTest(suspect=suspect):
                self.assertRaises(ValueError, check_t3.counters, suspect)


class T3Export(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.base = self.root / "input"
        self.base.mkdir()
        self.out = self.root / "export"
        self.name = "llama-moe-cache.cpp"

    def test_wrong_baseline_is_rejected_without_output(self):
        (self.base / self.name).write_bytes(b"unrelated revision\n")
        with self.assertRaisesRegex(ValueError, "Unexpected hybrid"):
            export_t3.export(self.base, self.out)
        self.assertEqual(list(self.root.iterdir()), [self.base])

    def test_existing_tree_is_preserved(self):
        self.out.mkdir()
        sentinel = self.out / self.name
        sentinel.write_bytes(b"keep")
        with self.assertRaises(FileExistsError):
            export_t3.export(self.base, self.out)
        self.assertEqual(sentinel.read_bytes(), b"keep")

    def test_header_matches_manifest(self):
        here = export_t3.HERE
        manifest = json.loads((here / "t3_sources.json").read_bytes())
        header = export_t3.HEADER.read_text(encoding="utf8").encode()
        self.assertEqual(hashlib.sha256(header).hexdigest(), manifest["t3_prompt.hpp"])

    def test_export_and_reject_modified_outputs(self):
        # Tiny synthetic inputs exercise git apply without the historical tree.
        source = self.base / self.name
        source.write_bytes(b"before\r\n")
        sha = lambda data: hashlib.sha256(data).hexdigest()
        header = "t3_prompt.hpp"
        fixture = self.root / "fixture"
        fixture.mkdir()
        (fixture / "sources.json").write_bytes(json.dumps({
            self.name: {"original": sha(b"before\n")}
        }).encode())
        (fixture / header).write_bytes(b"header\n")
        (fixture / "t3.patch").write_bytes(
            f"--- a/{self.name}\n+++ b/{self.name}\n@@ -1 +1 @@\n-before\n+after\n".encode())
        manifest = {self.name: sha(b"after\n"), header: sha(b"header\n")}
        with patch.object(export_t3, "HERE", fixture), patch.object(export_t3, "HEADER", fixture / header):
            for key in manifest:
                bad = {**manifest, key: sha(b"changed")}
                (fixture / "t3_sources.json").write_bytes(json.dumps(bad).encode())
                with self.assertRaisesRegex(ValueError, "Wrong result"):
                    export_t3.export(self.base, self.out)
                self.assertFalse(self.out.exists())
            (fixture / "t3_sources.json").write_bytes(json.dumps(manifest).encode())
            export_t3.export(self.base, self.out)
        self.assertEqual(source.read_bytes(), b"before\r\n")
        self.assertEqual({f.name: sha(f.read_bytes()) for f in self.out.iterdir()}, manifest)
