"""On-disk regression fixtures for both V4 feature modes and matched statistics."""
from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import numpy as np
import torch

from compare_features import METRICS, aggregate
from dataset import base
from export_v4 import TAGS, export_prefix, inspect_mca


def fixture(folder, mode):
    torch.manual_seed(700)
    torch.set_num_threads(1)
    ids = np.arange(96, dtype="<i4")
    shape = dict(vocab=len(ids), width=32, embedding=8, key_dim=32, dropout=0.1)
    model = base.mm.build_model(shape).eval()
    state = base.mm.folded_payload(model, ids, shape, 1, 700, base.mm.TRANSITION_ARCH)
    state["feature_source"] = mode
    checkpoint = folder / (mode + ".pt")
    if checkpoint.exists():
        raise FileExistsError(checkpoint)
    torch.save(state, checkpoint)
    card = dict(feature_source=mode, weights_sha256=base.sha(checkpoint), seed=700, selected_epoch=1,
                architecture=base.mm.TRANSITION_ARCH, initialization=base.mm.INITIALIZATION_TEXT,
                config=shape, competitor_weights_used=False, competitor_trajectories_used=False, blind_used=False)
    base.write_json_new(checkpoint.with_suffix(".json"), card)
    model, ids, _ = export_prefix.load_prefix(checkpoint, feature_source=mode)
    binary = checkpoint.with_suffix(".mca")
    export_prefix.encode(binary, model, ids)
    return checkpoint, binary, model, ids


class ExportChecks(unittest.TestCase):
    def test_mixed_requires_explicit_feature_contract(self):
        with tempfile.TemporaryDirectory() as work:
            rows = {}
            for mode, tag in TAGS.items():
                cp, binary, model, ids = fixture(Path(work), mode)
                record = inspect_mca(binary, model, ids, tag)
                self.assertTrue(record["values_equal_loaded_checkpoint"])
                self.assertEqual(record["header"]["magic"], tag)
                rows[mode] = binary.read_bytes()
                other = next(x for x in TAGS if x != mode)
                with self.assertRaises(ValueError):
                    export_prefix.load_prefix(cp, feature_source=other)
                if mode == "attn_mix":
                    with self.assertRaises(ValueError):
                        export_prefix.load_prefix(cp)
                binary.write_bytes(TAGS[other].encode() + rows[mode][8:])
                with self.assertRaises(ValueError):
                    inspect_mca(binary, model, ids, TAGS[other])
                card = json.loads(cp.with_suffix(".json").read_text())
                card["feature_source"] = other
                cp.with_suffix(".json").write_text(json.dumps(card))
                with self.assertRaises(ValueError):
                    export_prefix.load_prefix(cp, feature_source=other)
            self.assertEqual(rows["stream_mean"][8:], rows["attn_mix"][8:])

    def test_bootstrap_uses_tasks_not_seed_replicates(self):
        def rows(seed, sign):
            return dict(seed=seed, tasks=[dict(task=str(i), **{key: i * sign for key in METRICS})
                                          for i in range(1, 4)])
        r = aggregate([rows(1, 1), rows(2, -1)])
        self.assertEqual(r["delivery"]["tasks"], 3)
        self.assertEqual(r["delivery"]["ci95"], [0., 0.])
        with self.assertRaises(ValueError):
            aggregate([rows(1, 1), rows(1, 1)])
        with self.assertRaises(ValueError):
            aggregate([])


if __name__ == "__main__":
    unittest.main()
