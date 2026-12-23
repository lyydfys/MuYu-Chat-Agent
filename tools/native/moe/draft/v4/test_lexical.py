"""The trainable state must exclude frozen tables and compile without drift."""
import tempfile
import unittest
from pathlib import Path

import torch

from lexical import LexicalTransition, load_independent
from test_v4 import example
from prefix_objective import predict
from objective import loss
from make_config import recipe


class LexicalChecks(unittest.TestCase):
    def test_frozen_and_compiled(self):
        torch.set_num_threads(2)
        torch.manual_seed(512)
        tables = {key: torch.randn(64, 2048) for key in ("token_embd.weight", "output.weight")}
        shape = dict(vocab=64, width=64, embedding=32, key_dim=16, dropout=0.10)
        model = LexicalTransition(shape, tables)
        ids = {id(v) for v in model.parameters()}
        groups = model.optimizer_groups(0.001)
        self.assertEqual(ids, {id(v) for group in groups for v in group["params"]})
        item = example("cpu")
        optimizer = torch.optim.AdamW(groups)
        cost = loss(model, item, recipe("control")["loss"], 1, 0.5)
        cost.backward()
        self.assertTrue(all(p.grad is not None for p in model.parameters()))
        self.assertTrue(all(p.grad is None for p in tables.values()))
        optimizer.step()
        model.eval()
        reference = predict(model, item)[2]
        self.assertFalse(any("frozen" in name for name in model.state_dict()))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "probe.pt"
            torch.save(dict(format="MCAV4-LEXICAL-INDEPENDENT-01", parameters=model.state_dict(),
                            center=None, gain=None, shape=shape), path)
            restored = load_independent(path, tables)[0]
            torch.testing.assert_close(predict(restored, item)[2], reference)
            compiled = restored.compile_local()
            actual = predict(compiled, item)[2]
            delta = (actual - reference).detach().abs().max().item()
            self.assertLess(delta, 1e-5)
            print("compiled lexical max_abs", delta)


if __name__ == "__main__":
    unittest.main()
