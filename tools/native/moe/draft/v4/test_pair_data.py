"""Trace-pair integrity and feature provenance tests."""
import struct
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

import numpy as np

from pair_data import HEADER, RECORD, read_pair
from dataset import validate_feature_source
from make_config import recipe, validate


def trace(seed=1, chosen=13, delta=0.0):
    rng = np.random.default_rng(seed)
    data = bytearray(HEADER)
    for index in range(3):
        data.extend(RECORD.pack(0, index, chosen, 2))
        data.extend(struct.pack("<ifif", 13, 0.75 + delta, 14, 0.25 - delta))
        data.extend(rng.normal(size=10240).astype("<f4").tobytes())
    return data


class TraceTests(unittest.TestCase):
    def test_pair_is_exact_and_features_differ(self):
        with TemporaryDirectory() as tmp:
            left, right = Path(tmp) / "mean", Path(tmp) / "mix"
            left.write_bytes(trace())
            right.write_bytes(trace(2))
            r = read_pair(left, right, [3], {0})
            self.assertEqual(r["selected_rows"], 3)
            self.assertEqual(len(r["cosine_per_layer"]), 5)
            empty = read_pair(left, right, [3], set())
            self.assertEqual(empty["selected_rows"], 0)
            self.assertIsNone(empty["cosine_per_layer"])
            for malformed in (trace(), trace(2, chosen=14), trace(2, delta=0.002),
                              trace(2)[:-2], trace(2) + b"trailing", trace(2)[1:]):
                right.write_bytes(malformed)
                with self.assertRaises(ValueError):
                    read_pair(left, right, [3], {0})

    def test_legacy_is_mean_only(self):
        doc = {"fresh": {"sampling": {}}}
        self.assertEqual(validate_feature_source(doc), "stream_mean")
        doc["feature_source"] = "attn_mix"
        with self.assertRaises(ValueError):
            validate_feature_source(doc)
        doc["fresh"]["sampling"]["feature_source"] = "attn_mix"
        with self.assertRaises(ValueError):
            validate_feature_source(doc)

    def test_recipes_change_only_features_and_reject_relabelling(self):
        for method in ("control", "rank"):
            mixed = validate(recipe(method, "attn_mix"))
            mean = validate(recipe(method))
            self.assertEqual(mixed["features"]["source"], "attn_mix")
            mixed["features"]["source"] = "stream_mean"
            with self.assertRaises(ValueError):
                validate(mixed)
            mixed["features"] = mean["features"]
            self.assertEqual(mixed, mean)
            with self.assertRaises(ValueError):
                recipe(method, "unknown")


if __name__ == "__main__":
    unittest.main()
