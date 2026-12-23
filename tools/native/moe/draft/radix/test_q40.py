"""Check Q4_0 blocks, sparse updates, and the two GGUF header variants on CPU."""
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest

import numpy as np
import torch

from radix_model import gguf, scores
from q40_blocks import BlockScales, encode, pack, unpacked
from q40_fit import PROHIBITED
from q40_model import ScaleSelector
from q40_package import FLOAT, Q4, POLICY, FIELD, TYPE, expected_shape, metadata, tagged, verify_file, write_file
from q40_audit import check_decoded
from package_radix import validate
from radix_model import names


class Q40Test(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        torch.set_num_threads(2)
        torch.manual_seed(52801)

    def test_reference_matches_ggml_byte_for_byte(self):
        x = torch.randn(10, 256).bfloat16()
        x[0].zero_()
        x[1, :32].zero_()
        x[1, :8] = torch.tensor([8., -8., 7.5, -7.5, .5, -.5, 1.5, -1.5])
        x[2] = -x[1]
        x[3] = torch.tensor(1.e-8)
        for device in (["cpu", "cuda"] if torch.cuda.is_available() else ["cpu"]):
            code, scale = encode(x.to(device), False)
            raw = pack(code, scale).cpu().numpy()
            np.testing.assert_array_equal(raw, gguf.quantize(x.float().numpy(), Q4))
            expected = torch.from_numpy(gguf.dequantize(raw, Q4)).bfloat16()
            torch.testing.assert_close(unpacked(code, scale).cpu(), expected, rtol=0, atol=0)

    def test_least_squares_never_worse_per_block(self):
        x = torch.randn(91, 256).bfloat16()
        x[0].zero_()
        def error(calibrated):
            raw = pack(*encode(x, calibrated)).numpy()
            return ((x.float().numpy() - gguf.dequantize(raw, Q4))**2).reshape(-1, 32).sum(-1)
        ref, opt = error(False), error(True)
        self.assertTrue(np.all(opt <= ref + 1.e-6))
        self.assertLess(opt.sum(), .93 * ref.sum())

    def test_invalid_block_fails_closed(self):
        for x in [torch.zeros(1, 64, 32), torch.zeros(3, 33), torch.zeros(0, 32),
                  torch.full((3, 32), float("nan"))]:
            with self.assertRaises(ValueError):
                encode(x)
        for invalid in (-9, 8):
            with self.assertRaises(ValueError):
                pack(torch.full((3, 32), invalid, dtype=torch.int8), torch.ones(3, 1).half())
        for dims, kind in (([34, 2], Q4), ([32, 2, 4], Q4), ([32, 2], FLOAT)):
            with self.assertRaises(ValueError):
                expected_shape(dims, kind)

    def test_backward_and_deployed_precision(self):
        model = BlockScales(*encode(torch.randn(4, 64).bfloat16()))
        with torch.no_grad():
            model.update.uniform_(-.1, .1)
            model.update[0] = .3
        grad = torch.randn(4, 64).bfloat16()
        y = model()
        y.backward(grad)
        ref = (model.code.view(-1, 32) * grad.view(-1, 32).float()).sum(-1, keepdim=True) * model.scale.float()
        ref[0] = 0.
        torch.testing.assert_close(model.update.grad, ref)
        w = torch.from_numpy(gguf.dequantize(model.packed().numpy(), Q4)).bfloat16()
        torch.testing.assert_close(w, y, rtol=0, atol=0)

    def test_decoded_audit_detects_changed_nibble_after_first_chunk(self):
        code, scale = encode(torch.randn(514, 64))
        raw = pack(code, scale).numpy()
        actual = unpacked(code, scale)
        check_decoded(raw, actual, Q4)
        raw[513, 2] ^= 0x10
        with self.assertRaises(ValueError):
            check_decoded(raw, actual, Q4)

    def test_exported_selector_includes_only_trained_rows(self):
        src = {k: torch.randn(*s).bfloat16() for k, s in (
            ("gate", (32, 64)), ("pred", (26, 32)), ("succ", (26, 32)))}
        ids = torch.tensor([0, 4, 8])
        selector = ScaleSelector(src, ids)
        batch = dict(hidden=torch.randn(2, 3, 64).bfloat16(), unary=torch.randn(2, 3, 4),
                     previous=torch.tensor([[0, 7, 8], [4, 1, 2]]), candidates=torch.randint(26, (2, 3, 4)))
        batch["candidates"][0, 0] = torch.tensor([4, 8, 0, 6])
        selector(batch).sum().backward()
        self.assertGreater(float(selector.rows["succ"].update.grad.abs().sum()), 0.)
        with torch.no_grad():
            for p in selector.parameters():
                p.uniform_(-.12, .12)
        out = dict(selector.packed())
        for key in ("pred", "succ"):
            changed = (out[key] != selector.raw[key]).any(-1).nonzero().flatten()
            torch.testing.assert_close(changed, ids)
        deploy = {k: torch.from_numpy(gguf.dequantize(v.numpy(), Q4)).bfloat16() for k, v in out.items()}
        torch.testing.assert_close(selector(batch), scores(**batch, selector=deploy))

    def test_heldout_exclusion(self):
        for word in ("Bicycle", "PELICAN", "tricycle", "cyclist", "鹈鹕", "自行车", "<|unsafe"):
            self.assertIsNotNone(PROHIBITED.search(word))

    def test_policy_only_changes_metadata_and_rejects_drift(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / "original.gguf"
            writer = gguf.GGUFWriter(base, "dflash")
            writer.add_file_type(int(gguf.LlamaFileType.MOSTLY_Q8_0))
            writer.add_string("dflash.target.feature_source", "attn_mix")
            writer.add_bool("dflash.attention.causal", True)
            writer.add_array("dflash.target_layers", [20, 24, 28, 32, 36])
            for name, n in [("dflash.block_size", 8), ("dflash.selector_rank", 256),
                            ("dflash.selector_top_k", 16), ("tokenizer.ggml.mask_token_id", 248077),
                            ("dflash.attention.sliding_window", 2048)]:
                writer.add_uint32(name, n)
            data, items = {}, []
            for i, (_, name) in enumerate(names().values()):
                writer.add_tensor(name, np.ones(32, dtype=np.float32))
                if i < 49:
                    items.append((name, [32, 16], Q4))
                    data[name] = pack(*encode(torch.randn(16, 32)))
                else:
                    items.append((name, [32], FLOAT))
                    data[name] = torch.ones(32)
            writer.write_header_to_file()
            writer.write_kv_data_to_file()
            writer.write_tensors_to_file(progress=False)
            writer.close()
            parent = gguf.GGUFReader(base)
            validate(parent)
            header = metadata(parent)
            del parent
            payload = SimpleNamespace(get_tensor=data.__getitem__)
            hashes = []
            for suffix, tag in [("fixed", None), ("sustain", POLICY)]:
                path = Path(tmp) / (suffix + ".gguf")
                head = tagged(header) if tag else header
                write_file(path, head, items, payload)
                meta = verify_file(path, head, items, payload, tag)
                hashes.append(meta["payload_sha256"])
                after = gguf.GGUFReader(path)
                self.assertEqual(after.get_field("general.file_type").contents(), TYPE)
                if tag:
                    self.assertEqual(after.get_field(FIELD).contents(), POLICY)
                del after
                with self.assertRaises(ValueError):
                    verify_file(path, head, items, payload, POLICY if tag is None else None)
            self.assertEqual(hashes[0], hashes[1])
            data[items[-1][0]][-1] = 7.
            with self.assertRaises(ValueError):
                verify_file(path, head, items, payload, tag)


if __name__ == "__main__":
    unittest.main()

