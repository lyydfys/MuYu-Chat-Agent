import hashlib
import json
import tempfile
from pathlib import Path
import unittest

import numpy as np

import export_selector_rank as export
import score_selector_rank as score
import rejection_trace as trace
from reranker import BASE
from selector_rank import TRAIN_SHA


class SelectorFileTest(unittest.TestCase):
    def test_refuse_duplicate_channel_or_changed_weights(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "factors.npz"
            def make(columns):
                np.savez(f, channels_128=columns, gate_128=np.eye(256, 128, dtype="f2"))
                meta = dict(source_sha=BASE, trace_sha=TRAIN_SHA,
                            factors_sha256=hashlib.sha256(f.read_bytes()).hexdigest())
                f.with_suffix(".json").write_text(json.dumps(meta))
            make(np.arange(128))
            self.assertEqual(export.factors(f.with_suffix(".json"))[1].shape, (256, 128))
            f.write_bytes(b"corrupt")
            with self.assertRaisesRegex(ValueError, "inputs"):
                export.factors(f.with_suffix(".json"))
            make(np.zeros(128, dtype=int))
            with self.assertRaisesRegex(ValueError, "channels"):
                export.factors(f.with_suffix(".json"))

    def test_trace_rank_and_reserved_lanes(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "test.bin"
            row = np.zeros(1, dtype=trace.RECORD)
            row["width"] = 5
            row["gate"][0, 128] = 1
            path.write_bytes(b"MCADF2V6" + row.tobytes())
            with self.assertRaisesRegex(ValueError, "reserved"):
                score.read_v6(path)
            with self.assertRaisesRegex(ValueError, "MCADF2V3"):
                trace.read(path)
            path.write_bytes(b"MCADF2V6" + row.tobytes()[:-1])
            with self.assertRaisesRegex(ValueError, "length"):
                score.read_v6(path)
            path.write_bytes(b"MCADF2V3" + row.tobytes())
            with self.assertRaisesRegex(ValueError, "V6"):
                score.read_v6(path)

    def test_paired_scores_require_identical_groups(self):
        a = np.zeros(2, dtype=trace.RECORD)
        a["task"] = [1, 2]
        a["width"] = 5
        a["accepted"] = [2, 1]
        b = a.copy()
        b["accepted"] = [1, 3]
        stats = score.paired(a, b)
        self.assertEqual(stats["wins"], 1)
        self.assertAlmostEqual(stats["macro_gain"], .2)
        self.assertLess(stats["paired_ci95"][0], 0)
        b["task"][1] = 3
        with self.assertRaisesRegex(ValueError, "unpaired"):
            score.paired(a, b)


if __name__ == "__main__":
    unittest.main()
