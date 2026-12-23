"""Unit tests for the mobile baseline model assembly and metadata contracts."""

from __future__ import annotations

import copy
import json
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np
import torch

TRAINING = Path(__file__).resolve().parent
V3 = TRAINING.parent
for entry in (str(V3), str(TRAINING)):
    if entry not in sys.path:
        sys.path.insert(0, entry)

import export_prefix as ep
import mobile_model as mm
from data import Task
from induction import TransitionGRU
from prefix_model import PrefixGRU
from prefix_objective import center_from_train, predict, prepare
from provenance import sha

IDS = np.arange(100, 132, dtype="<i4")
TOKENS = np.array([100, 101, 102, 103, 101, 104, 105, 100, 106], dtype="<i4")


def make_item(seed=3, n=9):
    rng = np.random.default_rng(seed)
    tokens = np.resize(TOKENS, n).astype("<i4")
    features = rng.normal(size=(n, 10240)).astype("<f4")
    task = Task(
        "fixture",
        0,
        tokens,
        tokens[:, None],
        np.ones((n, 1), dtype="<f4"),
        features,
    )
    local = np.full(248320, -1, dtype="<i4")
    local[IDS] = np.arange(len(IDS), dtype="<i4")
    return prepare(task, local, len(IDS), "cpu")


def tiny_model(seed=11, vocab=32, width=48, embedding=16, key_dim=8, dropout=0.0):
    torch.manual_seed(seed)
    return mm.MobileTransitionGRU(
        vocab=vocab, width=width, embedding=embedding, key_dim=key_dim, dropout=dropout
    )


def valid_config():
    return {
        "format": "MCAV3MOBILE_CONFIG01",
        "architecture": "MCA-TransitionGRU-V3",
        "initialization": {"mode": "random", "parent_checkpoint": None},
        "model": {
            "vocab": 64,
            "width": 48,
            "embedding": 16,
            "key_dim": 8,
            "dropout": 0.1,
        },
        "features": {
            "taps": [20, 24, 28, 32, 36],
            "hidden": 2048,
            "layers": 5,
            "input_dim": 10240,
        },
        "copy": {"block": 5, "lookback": 384, "match": 8, "temperature": 0.6},
        "train": {
            "epochs": 4,
            "lr": 0.0007,
            "weight_decay": 0.025,
            "gradient_clip": 1.0,
            "fused": True,
            "schedule": "cosine",
            "eta_min_ratio": 0.15,
            "renewal": 3.0,
            "renewal_warmup_epochs": 2,
            "renewal_ramp_epochs": 1,
            "anchor_weight": 0.35,
            "center": True,
            "tf32": False,
            "num_threads": 2,
        },
        "early_stopping": {
            "enabled": True,
            "metric": "mean_task_delivery",
            "patience": 2,
            "min_delta": 0.0,
            "min_epoch": 2,
        },
        "selection": {"metric": "mean_task_delivery"},
        "seeds": [123, 124],
        "data": {
            "manifest": "splits.json",
            "train": ["test"],
            "dev": ["test"],
            "exclude_blind": True,
            "exclude_holdout": True,
        },
        "loss": {
            "anchor_weight": 0.35,
            "renewal": 3.0,
            "position_weights": [2.4, 1.25, 0.75, 0.5, 0.35],
        },
        "vocab": {"size": 64, "source": "train", "method": "top mass"},
    }


class MobileModelTest(unittest.TestCase):
    def test_transition_baseline_keeps_existing_parameter_layout(self):
        torch.manual_seed(21)
        mobile = mm.MobileTransitionGRU(
            vocab=40, width=48, embedding=16, key_dim=8, dropout=0.0
        ).eval()
        torch.manual_seed(21)
        base = TransitionGRU(
            vocab=40, width=48, embedding=16, key_dim=8, dropout=0.0
        ).eval()
        self.assertIsInstance(mobile, TransitionGRU)
        self.assertEqual(list(mobile.state_dict()), list(base.state_dict()))
        self.assertEqual(
            mm.tensor_layout(mm.TRANSITION_ARCH), ep.ORDER + ep.TRANSITION
        )
        self.assertEqual(set(mobile.state_dict()), set(ep.ORDER + ep.TRANSITION))
        for name in base.state_dict():
            self.assertTrue(
                torch.equal(mobile.state_dict()[name], base.state_dict()[name]), name
            )
        self.assertEqual(
            mm.parameter_digest(mobile.state_dict()),
            mm.parameter_digest(base.state_dict()),
        )

    def test_prefix_baseline_keeps_existing_parameter_layout(self):
        prefix = mm.build_model(
            {"vocab": 40, "width": 48, "embedding": 16, "key_dim": 8, "dropout": 0.0},
            mm.PREFIX_ARCH,
        )
        self.assertIsInstance(prefix, PrefixGRU)
        self.assertEqual(
            set(prefix.state_dict()), set(ep.ORDER) | {"align.weight", "align.bias"}
        )
        self.assertEqual(mm.exported_tensors(mm.PREFIX_ARCH), ep.ORDER)
        self.assertNotIn("address.weight", prefix.state_dict())

    def test_full_baseline_matches_seed806_parameter_and_export_size(self):
        cfg = {
            "vocab": 8192,
            "width": 384,
            "embedding": 128,
            "key_dim": 64,
            "dropout": 0.30,
        }
        model = mm.MobileTransitionGRU(**cfg)
        count = sum(parameter.numel() for parameter in model.parameters())
        self.assertEqual(count, 9115040)
        export_size = 32 + 8192 * 4 + count * 4
        self.assertEqual(export_size, 36492960)

    def test_initial_parameter_digest_is_deterministic_and_seed_sensitive(self):
        first = mm.initial_state_summary(tiny_model(seed=31))
        again = mm.initial_state_summary(tiny_model(seed=31))
        other = mm.initial_state_summary(tiny_model(seed=32))
        self.assertEqual(first["digest_sha256"], again["digest_sha256"])
        self.assertNotEqual(first["digest_sha256"], other["digest_sha256"])
        self.assertEqual(first["parameter_count"], sum(p.numel() for p in tiny_model(seed=31).parameters()))
        self.assertEqual(len(first["tensors"]), len(tiny_model(seed=31).state_dict()))
        mutated = tiny_model(seed=31)
        with torch.no_grad():
            mutated.encode.weight[0, 0] += 1.0e-3
        self.assertNotEqual(
            mm.parameter_digest(mutated.state_dict()), first["digest_sha256"]
        )

    def test_training_config_validation_accepts_baseline_and_rejects_drift(self):
        normalized = mm.validate_training_config(valid_config())
        self.assertEqual(normalized, valid_config())
        self.assertEqual(
            mm.model_config(normalized, 32),
            {"vocab": 32, "width": 48, "embedding": 16, "key_dim": 8, "dropout": 0.1},
        )
        cases = []
        bad = valid_config()
        bad["format"] = "OTHER"
        cases.append(bad)
        bad = valid_config()
        bad["architecture"] = "MCA-LateTransitionGRU-V3"
        cases.append(bad)
        bad = valid_config()
        bad["initialization"]["parent_checkpoint"] = "seed806.pt"
        cases.append(bad)
        bad = valid_config()
        bad["model"]["width"] = 8
        cases.append(bad)
        bad = valid_config()
        bad["model"]["dropout"] = 1.0
        cases.append(bad)
        bad = valid_config()
        bad["features"]["taps"] = [20, 24, 28, 32]
        cases.append(bad)
        bad = valid_config()
        bad["copy"]["block"] = 7
        cases.append(bad)
        bad = valid_config()
        bad["train"]["tf32"] = True
        cases.append(bad)
        bad = valid_config()
        bad["train"]["momentum"] = 0.9
        cases.append(bad)
        bad = valid_config()
        bad["early_stopping"]["metric"] = "loss"
        cases.append(bad)
        bad = valid_config()
        bad["data"]["exclude_blind"] = False
        cases.append(bad)
        bad = valid_config()
        bad["loss"]["anchor_weight"] = 0.5
        cases.append(bad)
        bad = valid_config()
        bad["vocab"]["source"] = "dev"
        cases.append(bad)
        bad = valid_config()
        bad["seeds"] = [1, 1]
        cases.append(bad)
        for index, candidate in enumerate(cases):
            with self.subTest(case=index):
                with self.assertRaises(ValueError):
                    mm.validate_training_config(candidate)
        with self.assertRaises(ValueError):
            mm.model_config(normalized, 65)

    def test_folded_checkpoint_roundtrip_matches_training_model_and_export_loader(self):
        model = tiny_model(seed=41)
        item = make_item()
        model.train()
        center_from_train(model, [item])
        model.eval()
        before = predict(model, item)[2].detach()
        config = {"vocab": 32, "width": 48, "embedding": 16, "key_dim": 8, "dropout": 0.0}
        payload = mm.folded_payload(
            model,
            IDS,
            config,
            epoch=3,
            seed=41,
            architecture=mm.TRANSITION_ARCH,
        )
        self.assertEqual(set(payload), {"model", "vocab_ids", "config", "epoch", "architecture", "seed"})
        self.assertEqual(set(payload["model"]), set(ep.ORDER + ep.TRANSITION))
        self.assertTrue(all(v.dtype == torch.float16 for v in payload["model"].values()))
        self.assertEqual(payload["vocab_ids"].dtype, torch.int32)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            checkpoint = root / "candidate.pt"
            torch.save(payload, checkpoint)
            card = {
                "format": mm.TRAIN_CARD_FORMAT,
                "architecture": mm.TRANSITION_ARCH,
                "initialization": mm.INITIALIZATION_TEXT,
                "competitor_weights_used": False,
                "competitor_trajectories_used": False,
                "blind_used": False,
                "holdout_used": False,
                "weights_sha256": sha(checkpoint),
                "config": config,
                "seed": 41,
                "selected_epoch": 3,
                "export_format": "MCAPFX02",
            }
            (root / "candidate.json").write_text(json.dumps(card), encoding="utf-8")
            loaded, ids, loaded_card = ep.load_prefix(checkpoint)
            self.assertEqual(ids.dtype, np.int32)
            np.testing.assert_array_equal(ids, IDS)
            self.assertEqual(loaded_card["selected_epoch"], 3)
            after = predict(loaded, item)[2].detach()
            torch.testing.assert_close(after, before, rtol=5.0e-3, atol=1.0e-3)
            self.assertTrue(torch.isfinite(after).all())
            via_mobile, state, mobile_ids = mm.load_best(checkpoint)
            np.testing.assert_array_equal(mobile_ids, IDS)
            self.assertEqual(state["epoch"], 3)
            self.assertEqual(
                mm.parameter_digest(via_mobile.state_dict()),
                mm.parameter_digest(loaded.state_dict()),
            )
        self.assertIsNotNone(model.center)
        self.assertIsNone(loaded.center)

    def test_deployment_config_records_folded_normalization_and_shapes(self):
        model = tiny_model(seed=51)
        config = mm.model_config(mm.validate_training_config(valid_config()), 32)
        digest = mm.vocab_digest(IDS)
        self.assertEqual(len(digest), 64)
        self.assertNotEqual(digest, mm.vocab_digest(IDS[:-1]))
        doc = mm.deployment_config(
            mm.TRANSITION_ARCH,
            config,
            digest,
            64,
            {name: list(value.shape) for name, value in model.state_dict().items()},
        )
        self.assertEqual(doc["export_format"], "MCAPFX02")
        self.assertEqual(doc["vocab"]["shortlist_size"], 32)
        self.assertEqual(doc["vocab"]["reserved_oov_local_index"], 32)
        self.assertEqual(doc["vocab"]["ids_sha256"], digest)
        self.assertTrue(doc["normalization"]["folded_weights"])
        self.assertIn("must not re-apply", doc["normalization"]["channel_center_gain"])
        self.assertEqual(doc["shapes"]["width"], 48)
        self.assertEqual(doc["weights_layout"], list(ep.ORDER + ep.TRANSITION))
        self.assertEqual(len(doc["tensor_shapes"]), len(ep.ORDER + ep.TRANSITION))

    def test_load_best_rejects_malformed_payload(self):
        model = tiny_model(seed=61)
        config = {"vocab": 32, "width": 48, "embedding": 16, "key_dim": 8, "dropout": 0.0}
        payload = mm.folded_payload(
            model, IDS, config, epoch=1, seed=61, architecture=mm.TRANSITION_ARCH
        )
        with tempfile.TemporaryDirectory() as directory:
            good = Path(directory) / "good.pt"
            torch.save(payload, good)
            loaded, state, ids = mm.load_best(good)
            self.assertEqual(state["seed"], 61)
            broken = dict(payload)
            broken["model"] = dict(payload["model"])
            broken["model"].pop("address.weight")
            bad = Path(directory) / "bad.pt"
            torch.save(broken, bad)
            with self.assertRaises(ValueError):
                mm.load_best(bad)
            wrong_ids = dict(payload)
            wrong_ids["vocab_ids"] = payload["vocab_ids"].to(torch.int64)
            bad_ids = Path(directory) / "bad_ids.pt"
            torch.save(wrong_ids, bad_ids)
            with self.assertRaises(ValueError):
                mm.load_best(bad_ids)


if __name__ == "__main__":
    unittest.main()
