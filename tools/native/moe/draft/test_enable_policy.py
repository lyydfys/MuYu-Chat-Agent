import json
from pathlib import Path
import sys
import tempfile
import unittest

import numpy as np

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / "third_party/llama.cpp/gguf-py"))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import enable_policy
from calibrate import digest
from gguf import GGUFReader, GGUFWriter


class EnablePolicyTest(unittest.TestCase):
    def write_source(self, path):
        values = np.arange(32, dtype=np.float32).reshape(4, 8)
        writer = GGUFWriter(path, "dflash")
        writer.add_uint32("dflash.block_size", 8)
        writer.add_tensor("fixture.tensor", values)
        writer.write_header_to_file()
        writer.write_kv_data_to_file()
        writer.write_tensors_to_file()
        writer.close()
        return values

    def test_supported_policies_roundtrip_metadata_and_preserve_payload(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "source.gguf"
            values = self.write_source(source)
            base = enable_policy.BASE
            enable_policy.BASE = "0" * 64
            self.addCleanup(setattr, enable_policy, "BASE", base)
            source_hash = digest(source)
            source.with_suffix(".json").write_text(json.dumps({
                "output_sha256": source_hash,
                "base_sha256": enable_policy.BASE,
            }), encoding="utf-8")

            for policy in enable_policy.POLICIES:
                with self.subTest(policy=policy):
                    output = root / f"{policy}.gguf"
                    enable_policy.annotate(source, output, policy)
                    updated = GGUFReader(output)
                    self.assertEqual(updated.get_field(enable_policy.KEY).contents(), policy)
                    self.assertEqual(len(updated.tensors), 1)
                    np.testing.assert_array_equal(updated.tensors[0].data, values)
                    card = json.loads(output.with_suffix(".json").read_text(encoding="utf-8"))
                    self.assertEqual(card["policy"], policy)
                    self.assertEqual(card["input_sha256"], source_hash)
                    self.assertEqual(card["output_sha256"], digest(output))
                    del updated

    def test_unknown_policy_is_refused_before_writing(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "missing.gguf"
            output = root / "bad.gguf"
            with self.assertRaisesRegex(ValueError, "unsupported draft policy"):
                enable_policy.annotate(source, output, "joint-v99")
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
