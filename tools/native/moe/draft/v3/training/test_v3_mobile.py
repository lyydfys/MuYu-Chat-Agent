"""Integration tests for fit_v3_mobile.py and export_v3_mobile.py (CPU fixtures).

The tests build a tiny but structurally strict MCAV3P02 corpus, run the real
CLI entry points for fresh training, hash-chained resume, early stopping,
seed selection/retention and MCAPFX02 export + host parity.  The host checker
is the existing on-disk check-prefix-r4.exe; export tests skip only if that
binary is absent (it is present in the recorded run environment).
"""

from __future__ import annotations

import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
V3 = HERE.parent
REPO = HERE.parents[4]
for entry in (str(V3), str(HERE)):
    if entry not in sys.path:
        sys.path.insert(0, entry)

import export_v3_mobile as export_mod
import fit_v3_mobile as fit
import mobile_model as mm
from provenance import sha

PY = sys.executable
FIT = V3 / "fit_v3_mobile.py"
EXPORT = V3 / "export_v3_mobile.py"
CHECKER = export_mod.DEFAULT_CHECKER
IDS = list(range(100, 132))


def run_cli(arguments, timeout=900):
    return subprocess.run(
        [PY, "-B", *[str(item) for item in arguments]],
        cwd=str(REPO),
        capture_output=True,
        text=True,
        timeout=timeout,
    )


def write_wave(directory: Path, tasks: int = 4, length: int = 8) -> None:
    directory.mkdir(parents=True, exist_ok=False)
    for split_index, split in enumerate(("train", "dev")):
        offset = 0 if split == "train" else 2
        feature_shift = 0.0 if split == "train" else 7.0
        binary = directory / f"{split}.bin"
        log_out = directory / f"{split}.out"
        log_err = directory / f"{split}.err"
        total = 0
        row_index = 0
        lines = []
        with binary.open("xb") as stream:
            stream.write(struct.pack("<8s4i", b"MCAV3P02", 5, 2048, 20, 248320))
            for task in range(tasks):
                for step in range(length):
                    index = (task * length + step + offset) % len(IDS)
                    chosen = IDS[index]
                    support = [IDS[(index + k) % len(IDS)] for k in range(3)]
                    probabilities = [0.6, 0.25, 0.15]
                    stream.write(struct.pack("<4i", task, step, chosen, 3))
                    pairs = np.asarray(
                        list(zip(support, probabilities)),
                        dtype=[("id", "<i4"), ("p", "<f4")],
                    )
                    stream.write(pairs.tobytes())
                    base = 1.0 + 0.05 * row_index + feature_shift
                    values = (
                        base
                        + 0.1 * np.arange(5, dtype=np.float32)[:, None]
                        + 0.0005 * np.arange(2048, dtype=np.float32)[None, :]
                    ).astype("<f4")
                    stream.write(values.tobytes())
                    row_index += 1
                total += length
                lines.append(f"task={task} rows={length} eog=0 total={total}")
        log_out.write_text("\n".join(lines) + "\n", encoding="utf-8")
        log_err.write_text("synthetic fixture stderr\n", encoding="utf-8")


def make_config(
    *,
    epochs: int,
    lr: float,
    seeds: list[int],
    weight_decay: float = 0.025,
    early_enabled: bool = False,
    patience: int = 1,
    min_epoch: int = 1,
    rename: bool = False,
) -> dict:
    config = {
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
            "epochs": epochs,
            "lr": lr,
            "weight_decay": weight_decay,
            "gradient_clip": 1.0,
            "fused": True,
            "schedule": "cosine",
            "eta_min_ratio": 0.15,
            "renewal": 3.0,
            "renewal_warmup_epochs": 1,
            "renewal_ramp_epochs": 1,
            "anchor_weight": 0.35,
            "center": True,
            "tf32": False,
            "num_threads": 2,
        },
        "early_stopping": {
            "enabled": early_enabled,
            "metric": "mean_task_delivery",
            "patience": patience,
            "min_delta": 0.0,
            "min_epoch": min_epoch,
        },
        "selection": {"metric": "mean_task_delivery"},
        "seeds": list(seeds),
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
    if rename:
        config["architecture"] = "MCA-PrefixGRU-V3"
    return config


def load_json(path: Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def load_rows(path: Path) -> list[dict]:
    return [json.loads(line) for line in Path(path).read_text(encoding="utf-8").splitlines() if line.strip()]


def assert_nested_equal(test: unittest.TestCase, left, right, path: str = "") -> None:
    if torch.is_tensor(left) or torch.is_tensor(right):
        test.assertTrue(torch.is_tensor(left) and torch.is_tensor(right), path)
        test.assertTrue(torch.equal(left, right), path)
    elif isinstance(left, dict) and isinstance(right, dict):
        test.assertEqual(set(left), set(right), path)
        for key in left:
            assert_nested_equal(test, left[key], right[key], f"{path}/{key}")
    elif isinstance(left, (list, tuple)) and isinstance(right, (list, tuple)):
        test.assertEqual(len(left), len(right), path)
        for index, (a, b) in enumerate(zip(left, right)):
            assert_nested_equal(test, a, b, f"{path}[{index}]")
    else:
        test.assertEqual(left, right, path)


class MobilePipelineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix="mca-v3-mobile-test-")
        cls.root = Path(cls.tmp.name)
        cls.wave = cls.root / "wave-test"
        write_wave(cls.wave)
        cls.manifest = cls.root / "splits.json"
        result = run_cli(
            [
                FIT,
                "manifest",
                "--out",
                cls.manifest,
                "--wave",
                f"test={cls.wave}",
                "--l39",
                cls.root / "missing-l39",
                "--l39-audit",
                cls.root / "l39-audit.json",
            ]
        )
        if result.returncode != 0:
            raise RuntimeError(f"fixture manifest failed: {result.stdout}\n{result.stderr}")
        cls.configs = {
            "base": cls.root / "config-base.json",
            "resume": cls.root / "config-resume.json",
            "early": cls.root / "config-early.json",
        }
        cls.configs["base"].write_text(
            json.dumps(make_config(epochs=1, lr=0.001, seeds=[123, 124]), indent=2),
            encoding="utf-8",
        )
        cls.configs["resume"].write_text(
            json.dumps(make_config(epochs=2, lr=0.001, seeds=[125, 126]), indent=2),
            encoding="utf-8",
        )
        cls.configs["early"].write_text(
            json.dumps(
                make_config(
                    epochs=6,
                    lr=1.0e-12,
                    seeds=[126],
                    weight_decay=0.0,
                    early_enabled=True,
                    patience=2,
                    min_epoch=3,
                ),
                indent=2,
            ),
            encoding="utf-8",
        )
        cls.train_root = cls.root / "train"
        cls._base_ready = False
        cls._retained_ready = False
        cls._export_ready = False

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    @classmethod
    def ensure_base_runs(cls):
        if cls._base_ready:
            return
        for seed in (123, 124):
            out = cls.train_root / f"seed-{seed}"
            result = run_cli(
                [
                    FIT,
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    cls.manifest,
                    "--config",
                    cls.configs["base"],
                    "--seed",
                    seed,
                    "--out",
                    out,
                    "--device",
                    "cpu",
                ]
            )
            if result.returncode != 0:
                raise RuntimeError(f"base train {seed} failed: {result.stdout}\n{result.stderr}")
        cls._base_ready = True

    @classmethod
    def ensure_retained(cls):
        cls.ensure_base_runs()
        if cls._retained_ready:
            return
        result = run_cli(
            [
                FIT,
                "select",
                "--train",
                cls.train_root,
                "--out",
                cls.root / "selection.json",
                "--retain",
                cls.root / "retained",
            ]
        )
        if result.returncode != 0:
            raise RuntimeError(f"select failed: {result.stdout}\n{result.stderr}")
        cls._retained_ready = True

    @classmethod
    def ensure_export(cls):
        cls.ensure_retained()
        if cls._export_ready:
            return
        result = run_cli(
            [
                EXPORT,
                "--checkpoint",
                cls.root / "retained" / "candidate.pt",
                "--out",
                cls.root / "retained" / "candidate.mca",
                "--receipt",
                cls.root / "retained" / "export.json",
            ]
        )
        if result.returncode != 0:
            raise RuntimeError(f"export failed: {result.stdout}\n{result.stderr}")
        cls._export_ready = True

    # ------------------------------------------------------------------ manifest
    def test_manifest_records_actual_hashes_and_missing_receipts(self):
        manifest = load_json(self.manifest)
        self.assertEqual(manifest["format"], "MCAV3MOBILE_SPLITS01")
        self.assertEqual(manifest["historical_receipts"]["status"], "MISSING")
        self.assertIn("exp13", manifest["historical_receipts"]["missing_paths"][0])
        train = manifest["splits"]["train"]
        dev = manifest["splits"]["dev"]
        self.assertEqual((train["tasks"], train["tokens"]), (4, 32))
        self.assertEqual((dev["tasks"], dev["tokens"]), (4, 32))
        for split, group in (("train", train), ("dev", dev)):
            entry = group["waves"][0]
            self.assertEqual(entry["name"], "test")
            self.assertEqual(entry["path"], (self.wave / f"{split}.bin").as_posix())
            self.assertEqual(entry["sha256"], sha(self.wave / f"{split}.bin"))
            self.assertEqual(entry["bytes"], (self.wave / f"{split}.bin").stat().st_size)
            self.assertEqual(entry["lengths"], [8, 8, 8, 8])
            self.assertEqual(entry["log_out"]["sha256"], sha(self.wave / f"{split}.out"))
            self.assertEqual(entry["log_err"]["sha256"], sha(self.wave / f"{split}.err"))
            self.assertEqual(entry["validation"]["status"], "PASS")
            self.assertTrue(entry["validation"]["log_records_match"])
            self.assertTrue(entry["validation"]["eog_match"])
        self.assertEqual(manifest["optional"]["l39_train_p03"]["status"], "absent")
        self.assertEqual(manifest["excluded"]["blind"], "not listed and not read")
        self.assertEqual(manifest["excluded"]["p2_or_competitor"], "not listed and not read")
        self.assertEqual(manifest["code"]["tools/native/moe/draft/v3/fit_v3_mobile.py"], sha(FIT))
        self.assertEqual(manifest["code"]["tools/native/moe/draft/v3/export_v3_mobile.py"], sha(EXPORT))
        self.assertTrue(manifest["limitations"])

    def test_manifest_refuses_overwrite_and_tampered_trace(self):
        with self.assertRaises(FileExistsError):
            fit.main(
                [
                    "manifest",
                    "--out",
                    str(self.manifest),
                    "--wave",
                    f"test={self.wave}",
                    "--l39",
                    str(self.root / "missing-l39"),
                ]
            )
        bad_wave = self.root / "wave-tampered"
        shutil.copytree(self.wave, bad_wave)
        with (bad_wave / "train.bin").open("ab") as stream:
            stream.write(b"\x00")
        bad_manifest = self.root / "bad-manifest.json"
        with self.assertRaises(ValueError):
            fit.main(
                [
                    "manifest",
                    "--out",
                    str(bad_manifest),
                    "--wave",
                    f"test={bad_wave}",
                    "--l39",
                    str(self.root / "missing-l39"),
                ]
            )
        self.assertFalse(bad_manifest.exists())

    # ---------------------------------------------------------------- train basic
    def test_train_random_init_saves_chain_and_full_metadata(self):
        self.ensure_base_runs()
        init_digests = {}
        best_shas = {}
        for seed in (123, 124):
            out = self.train_root / f"seed-{seed}"
            expected = {
                "init.json",
                "best.pt",
                "best.json",
                "last.pt",
                "train.jsonl",
                "dev.json",
                "training.json",
                "vocab.json",
                "config.json",
                "data-manifest.json",
            }
            self.assertTrue(expected <= {p.name for p in out.iterdir()}, sorted(p.name for p in out.iterdir()))
            card = load_json(out / "best.json")
            init_doc = load_json(out / "init.json")
            rows = load_rows(out / "train.jsonl")
            last = torch.load(out / "last.pt", map_location="cpu", weights_only=True)
            best = torch.load(out / "best.pt", map_location="cpu", weights_only=True)
            self.assertEqual(init_doc["format"], "MCAV3MOBILE_INIT01")
            self.assertEqual(init_doc["mode"], "random")
            self.assertEqual(init_doc["parent_checkpoint"], None)
            self.assertEqual(init_doc["initialization"], "random from seed; no parent model")
            self.assertEqual(init_doc["seed"], seed)
            self.assertIn(f"random.seed", init_doc["random_sources"][2])
            self.assertEqual(len(init_doc["initial_parameters"]["digest_sha256"]), 64)
            self.assertEqual(init_doc["manifest_sha256"], sha(self.manifest))
            self.assertEqual(init_doc["config_sha256"], sha(self.configs["base"]))
            for name, digest in init_doc["files"].items():
                self.assertEqual(sha(out / name), digest, name)
            self.assertEqual(sha(out / "init.json"), card["init_sha256"])

            self.assertEqual(len(rows), 1)
            row = rows[0]
            self.assertEqual(row["epoch"], 1)
            self.assertTrue(row["improved"])
            self.assertEqual(row["best_epoch"], 1)
            self.assertEqual(row["previous_checkpoint_sha256"], None)
            self.assertEqual(row["checkpoint_sha256"], sha(out / "last.pt"))
            self.assertEqual(row["best_checkpoint_sha256"], sha(out / "best.pt"))
            self.assertEqual(row["optimizer_step_count"], 4)
            self.assertTrue(row["complete"])
            self.assertFalse(row["stopped_early"])
            self.assertEqual(row["init_sha256"], sha(out / "init.json"))
            self.assertEqual(row["renewal_weight"], 0.0)

            self.assertEqual(last["format"], "MCAV3MOBILE_LAST01")
            self.assertEqual(last["epoch"], 1)
            self.assertEqual(last["previous_checkpoint_sha256"], None)
            self.assertEqual(last["best_checkpoint_sha256"], sha(out / "best.pt"))
            self.assertEqual(last["optimizer_step_count"], 4)
            self.assertTrue(last["complete"])
            self.assertEqual(len(last["optimizer"]["state"]), 29)
            self.assertIn("python", last["rng"])
            self.assertIn("cuda", last["rng"])
            self.assertEqual(last["rng"]["cuda"], [])
            self.assertTrue(all(v.dtype == torch.float32 for v in last["model"].values()))
            final_digest = mm.parameter_digest(last["model"])
            self.assertNotEqual(final_digest, init_doc["initial_parameters"]["digest_sha256"])
            self.assertEqual(last["best_score"], card["best_score"])
            self.assertEqual(last["best_epoch"], card["selected_epoch"])
            self.assertEqual(card["initial_parameter_sha256"], init_doc["initial_parameters"]["digest_sha256"])

            model, state, ids = mm.load_best(out / "best.pt")
            self.assertEqual(ids.tolist(), IDS)
            self.assertEqual(state["architecture"], "MCA-TransitionGRU-V3")
            self.assertEqual(state["epoch"], 1)
            self.assertEqual(state["seed"], seed)
            self.assertEqual(
                state["config"],
                {"vocab": 32, "width": 48, "embedding": 16, "key_dim": 8, "dropout": 0.1},
            )
            self.assertEqual(set(best["model"]), set(mm.exported_tensors(mm.TRANSITION_ARCH)))
            self.assertTrue(all(v.dtype == torch.float16 for v in best["model"].values()))
            self.assertIsNotNone(state["model"]["embed.weight"])

            self.assertEqual(card["format"], "MCAV3MOBILE_TRAINCARD01")
            self.assertEqual(card["model"], "MCA Mobile TransitionGRU V3")
            self.assertEqual(card["architecture"], "MCA-TransitionGRU-V3")
            self.assertEqual(card["export_format"], "MCAPFX02")
            self.assertEqual(card["initialization"], "random from seed; no parent model")
            self.assertIsNone(card["parent_checkpoint"])
            self.assertIs(card["competitor_weights_used"], False)
            self.assertIs(card["competitor_trajectories_used"], False)
            self.assertIs(card["blind_used"], False)
            self.assertIs(card["holdout_used"], False)
            self.assertEqual(card["seed"], seed)
            self.assertEqual(card["selected_epoch"], 1)
            self.assertEqual(card["weights_sha256"], sha(out / "best.pt"))
            self.assertEqual(card["last_checkpoint_sha256"], sha(out / "last.pt"))
            self.assertEqual(card["data_manifest_sha256"], sha(self.manifest))
            self.assertEqual(sha(out / "data-manifest.json"), sha(self.manifest))
            self.assertEqual(card["vocab_file_sha256"], sha(out / "vocab.json"))
            self.assertEqual(card["deployment_config_sha256"], sha(out / "config.json"))
            self.assertEqual(card["config"], state["config"])
            self.assertEqual(card["train_tokens"], 32)
            self.assertEqual(card["train_tasks"], 4)
            self.assertEqual(card["dev_tasks"], 4)
            self.assertEqual(card["dev_tokens"], 32)
            self.assertEqual(card["coverage"], 1.0)
            self.assertEqual(card["parameters"], sum(p.numel() for p in model.parameters()))
            self.assertEqual(card["gpu_peak_allocated"], 0)
            self.assertLessEqual(abs(card["reloaded_mean"] - card["best_score"]), 0.01)
            self.assertEqual(card["history"], rows)
            self.assertTrue(card["complete"])
            self.assertFalse(card["stopped_early"])
            self.assertTrue(card["limitations"])

            dev = load_json(out / "dev.json")
            self.assertEqual(dev["format"], "MCAV3MOBILE_DEV01")
            self.assertEqual(dev["seed"], seed)
            self.assertEqual(dev["best_epoch"], 1)
            self.assertEqual(dev["reloaded_mean_delivery"], card["reloaded_mean"])
            self.assertEqual(dev["training_time_mean_delivery"], card["best_score"])
            self.assertEqual(dev["reloaded_summary"]["tasks"], 4)
            self.assertEqual(len(dev["reloaded_reports"]), 1)
            self.assertEqual(len(dev["reloaded_reports"][0]["tasks"]), 4)
            self.assertTrue(dev["complete"])
            for task in dev["reloaded_reports"][0]["tasks"]:
                self.assertEqual(task["tokens"], 7)
                self.assertGreater(task["steps"], 0)
                self.assertAlmostEqual(task["delivery"], task["tokens"] / task["steps"], places=9)
                self.assertTrue(0.0 <= task["first_overlap"] <= 1.0)

            vocab = load_json(out / "vocab.json")
            self.assertEqual(vocab["format"], "MCAV3MOBILE_VOCAB01")
            self.assertEqual(vocab["ids"], IDS)
            self.assertEqual(vocab["vocab_size"], 32)
            self.assertEqual(vocab["reserved_oov_local_index"], 32)
            self.assertEqual(vocab["ids_sha256"], mm.vocab_digest(np.asarray(IDS, dtype="<i4")))
            self.assertEqual(vocab["global_vocab"], 248320)
            self.assertFalse(vocab["dev_used_for_vocabulary"])
            self.assertFalse(vocab["blind_used"])

            deploy = load_json(out / "config.json")
            self.assertEqual(deploy["format"], "MCAV3MOBILE_DEPLOY_CONFIG01")
            self.assertEqual(deploy["export_format"], "MCAPFX02")
            self.assertEqual(deploy["weights_layout"], list(mm.exported_tensors(mm.TRANSITION_ARCH)))
            self.assertEqual(len(deploy["tensor_shapes"]), 29)
            self.assertTrue(deploy["normalization"]["folded_weights"])
            self.assertEqual(deploy["vocab"]["shortlist_size"], 32)
            self.assertEqual(deploy["vocab"]["ids_sha256"], vocab["ids_sha256"])
            self.assertEqual(deploy["vocab"]["configured_cap"], 64)

            training = load_json(out / "training.json")
            self.assertEqual(training["format"], "MCAV3MOBILE_TRAINING01")
            self.assertEqual(training["seed"], seed)
            self.assertEqual(training["checkpoints"]["best_pt"]["sha256"], sha(out / "best.pt"))
            self.assertEqual(training["checkpoints"]["last_pt"]["sha256"], sha(out / "last.pt"))
            self.assertEqual(training["checkpoints"]["init_json"]["sha256"], sha(out / "init.json"))
            self.assertEqual(len(training["checkpoints"]["chain"]), 1)
            self.assertTrue(training["result"]["complete"])
            self.assertEqual(training["result"]["total_optimizer_steps"], 4)
            self.assertEqual(training["model"]["deployment_config_sha256"], sha(out / "config.json"))
            init_digests[seed] = init_doc["initial_parameters"]["digest_sha256"]
            best_shas[seed] = sha(out / "best.pt")
        self.assertNotEqual(init_digests[123], init_digests[124])
        self.assertNotEqual(best_shas[123], best_shas[124])

    def test_train_refuses_overwrite_bad_manifest_and_unlisted_seed(self):
        out = self.root / "negative" / "seed-123"
        out.mkdir(parents=True)
        with self.assertRaises(FileExistsError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(self.manifest),
                    "--config",
                    str(self.configs["base"]),
                    "--seed",
                    "123",
                    "--out",
                    str(out),
                    "--device",
                    "cpu",
                ]
            )
        self.assertEqual(list(out.iterdir()), [])

        tampered = load_json(self.manifest)
        tampered["splits"]["train"]["waves"][0]["sha256"] = "0" * 64
        bad_manifest = self.root / "bad" / "splits.json"
        bad_manifest.parent.mkdir(parents=True, exist_ok=True)
        bad_manifest.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
        bad_out = self.root / "bad-out"
        with self.assertRaises(ValueError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(bad_manifest),
                    "--config",
                    str(self.configs["base"]),
                    "--seed",
                    "123",
                    "--out",
                    str(bad_out),
                    "--device",
                    "cpu",
                ]
            )
        self.assertFalse((bad_out / "init.json").exists())
        self.assertFalse((bad_out / "best.pt").exists())

        tampered = load_json(self.manifest)
        tampered["code"]["tools/native/moe/draft/v3/fit_v3_mobile.py"] = "0" * 64
        bad_code = self.root / "bad-code" / "splits.json"
        bad_code.parent.mkdir(parents=True, exist_ok=True)
        bad_code.write_text(json.dumps(tampered, indent=2), encoding="utf-8")
        with self.assertRaises(RuntimeError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(bad_code),
                    "--config",
                    str(self.configs["base"]),
                    "--seed",
                    "123",
                    "--out",
                    str(self.root / "bad-code-out"),
                    "--device",
                    "cpu",
                ]
            )
        with self.assertRaises(ValueError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(self.manifest),
                    "--config",
                    str(self.configs["base"]),
                    "--seed",
                    "999",
                    "--out",
                    str(self.root / "bad-seed-out"),
                    "--device",
                    "cpu",
                ]
            )

    # ------------------------------------------------------------------- resume
    def test_resume_is_byte_exact_and_rejects_bad_identity(self):
        full = self.root / "resume-full" / "seed-125"
        split = self.root / "resume-split" / "seed-125"
        result = run_cli(
            [
                FIT,
                "train",
                "--init",
                "random",
                "--manifest",
                self.manifest,
                "--config",
                self.configs["resume"],
                "--seed",
                125,
                "--out",
                full,
                "--device",
                "cpu",
            ]
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        result = run_cli(
            [
                FIT,
                "train",
                "--init",
                "random",
                "--manifest",
                self.manifest,
                "--config",
                self.configs["resume"],
                "--seed",
                125,
                "--out",
                split,
                "--device",
                "cpu",
                "--max-epochs",
                1,
            ]
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        partial_card = load_json(split / "best.json")
        partial_dev = load_json(split / "dev.json")
        partial_last = torch.load(split / "last.pt", map_location="cpu", weights_only=True)
        self.assertFalse(partial_card["complete"])
        self.assertFalse(partial_dev["complete"])
        self.assertFalse(partial_last["complete"])
        self.assertEqual(partial_last["epoch"], 1)
        self.assertEqual(partial_last["previous_checkpoint_sha256"], None)
        partial_rows = load_rows(split / "train.jsonl")
        self.assertEqual(len(partial_rows), 1)

        result = run_cli(
            [
                FIT,
                "train",
                "--init",
                "random",
                "--manifest",
                self.manifest,
                "--config",
                self.configs["resume"],
                "--seed",
                125,
                "--out",
                split,
                "--resume",
                split / "last.pt",
                "--device",
                "cpu",
                "--max-epochs",
                2,
            ]
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        full_rows = load_rows(full / "train.jsonl")
        split_rows = load_rows(split / "train.jsonl")
        self.assertEqual(len(full_rows), 2)
        self.assertEqual(len(split_rows), 2)
        fields = (
            "epoch",
            "lr",
            "renewal_weight",
            "train_loss",
            "mean_delivery",
            "pooled_delivery",
            "first_overlap",
            "first_survival",
            "mean_copy_fraction",
            "wave_delivery",
            "wave_first_overlap",
            "improved",
            "best_epoch",
            "best_score",
            "since_best",
            "best_checkpoint_sha256",
            "stopped_early",
            "complete",
            "optimizer_step_count",
        )
        for epoch in range(2):
            for field in fields:
                self.assertEqual(
                    full_rows[epoch][field],
                    split_rows[epoch][field],
                    f"epoch {epoch + 1} field {field}",
                )
        for index, rows in ((0, full_rows), (1, split_rows)):
            self.assertEqual(rows[index]["init_sha256"], sha(self.root / ("resume-full" if index == 0 else "resume-split") / "seed-125" / "init.json"))
        self.assertEqual(full_rows[1]["previous_checkpoint_sha256"], full_rows[0]["checkpoint_sha256"])
        self.assertEqual(full_rows[1]["checkpoint_sha256"], sha(full / "last.pt"))
        self.assertEqual(split_rows[1]["previous_checkpoint_sha256"], split_rows[0]["checkpoint_sha256"])
        self.assertEqual(split_rows[1]["checkpoint_sha256"], sha(split / "last.pt"))
        self.assertEqual(sha(full / "best.pt"), sha(split / "best.pt"))
        # The only legitimate difference between the two last.pt files is the
        # digest of each run's own init.json (it embeds the command/out path)
        # and the predecessor hash derived from it.  Every model tensor,
        # optimizer state, scheduler state and RNG state must be identical.
        full_last = torch.load(full / "last.pt", map_location="cpu", weights_only=True)
        split_last = torch.load(split / "last.pt", map_location="cpu", weights_only=True)
        for key in ("init_sha256", "previous_checkpoint_sha256"):
            full_last.pop(key)
            split_last.pop(key)
        assert_nested_equal(self, full_last, split_last, "last.pt")
        full_card = load_json(full / "best.json")
        final_card = load_json(split / "best.json")
        for field in (
            "weights_sha256",
            "best_score",
            "selected_epoch",
            "reloaded_mean",
            "completed_epochs",
            "complete",
            "stopped_early",
            "total_optimizer_steps",
            "data_manifest_sha256",
        ):
            self.assertEqual(full_card[field], final_card[field], field)
        self.assertTrue(final_card["complete"])
        self.assertFalse(final_card["stopped_early"])
        self.assertEqual(final_card["completed_epochs"], 2)
        self.assertEqual(
            final_card["selected_epoch"],
            max(split_rows, key=lambda row: row["mean_delivery"])["epoch"],
        )
        final_last = torch.load(split / "last.pt", map_location="cpu", weights_only=True)
        self.assertTrue(final_last["complete"])
        self.assertEqual(final_last["previous_checkpoint_sha256"], split_rows[0]["checkpoint_sha256"])

        # Completed checkpoint cannot be resumed again.
        with self.assertRaises(RuntimeError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(self.manifest),
                    "--config",
                    str(self.configs["resume"]),
                    "--seed",
                    "125",
                    "--out",
                    str(split),
                    "--resume",
                    str(split / "last.pt"),
                    "--device",
                    "cpu",
                ]
            )
        # Identity mismatch is rejected before touching the run.
        with self.assertRaises(ValueError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(self.manifest),
                    "--config",
                    str(self.configs["resume"]),
                    "--seed",
                    "126",
                    "--out",
                    str(split),
                    "--resume",
                    str(split / "last.pt"),
                    "--device",
                    "cpu",
                ]
            )

    # ------------------------------------------------------------ early stopping
    def test_early_stopping_after_renewal_patience(self):
        out = self.root / "early" / "seed-126"
        result = run_cli(
            [
                FIT,
                "train",
                "--init",
                "random",
                "--manifest",
                self.manifest,
                "--config",
                self.configs["early"],
                "--seed",
                126,
                "--out",
                out,
                "--device",
                "cpu",
            ]
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        rows = load_rows(out / "train.jsonl")
        self.assertEqual([row["epoch"] for row in rows], [1, 2, 3])
        self.assertEqual([row["improved"] for row in rows], [True, False, False])
        self.assertEqual([row["since_best"] for row in rows], [0, 1, 2])
        self.assertEqual([row["stopped_early"] for row in rows], [False, False, True])
        self.assertEqual([row["complete"] for row in rows], [False, False, True])
        self.assertEqual(rows[2]["best_epoch"], 1)
        self.assertEqual(rows[2]["best_score"], rows[0]["mean_delivery"])
        self.assertEqual(rows[1]["lr"] < rows[0]["lr"], True)
        card = load_json(out / "best.json")
        self.assertTrue(card["stopped_early"])
        self.assertTrue(card["complete"])
        self.assertEqual(card["completed_epochs"], 3)
        self.assertEqual(card["configured_epochs"], 6)
        self.assertEqual(card["selected_epoch"], 1)
        self.assertEqual(card["early_stop_patience"], 2)
        self.assertEqual(card["early_stop_min_epoch"], 3)
        last = torch.load(out / "last.pt", map_location="cpu", weights_only=True)
        self.assertTrue(last["stopped_early"])
        self.assertTrue(last["complete"])
        self.assertEqual(last["epoch"], 3)
        dev = load_json(out / "dev.json")
        self.assertTrue(dev["complete"])
        with self.assertRaises(RuntimeError):
            fit.main(
                [
                    "train",
                    "--init",
                    "random",
                    "--manifest",
                    str(self.manifest),
                    "--config",
                    str(self.configs["early"]),
                    "--seed",
                    "126",
                    "--out",
                    str(out),
                    "--resume",
                    str(out / "last.pt"),
                    "--device",
                    "cpu",
                ]
            )

    # ------------------------------------------------------- select + retention
    def test_select_retains_byte_identical_candidate(self):
        self.ensure_retained()
        selection = load_json(self.root / "selection.json")
        self.assertEqual(selection["format"], "MCAV3MOBILE_SELECTION01")
        self.assertEqual(len(selection["candidates"]), 2)
        self.assertEqual(sorted(entry["seed"] for entry in selection["candidates"]), [123, 124])
        self.assertEqual(selection["ranking"][0], selection["selected_seed"])
        best_entry = max(
            selection["candidates"],
            key=lambda item: (item["reloaded_mean_delivery"], item["training_time_mean_delivery"], -item["seed"]),
        )
        self.assertEqual(selection["selected_seed"], best_entry["seed"])
        self.assertEqual(selection["selected"]["best_sha256"], best_entry["best_sha256"])
        winner_dir = self.train_root / f"seed-{selection['selected_seed']}"
        retained = self.root / "retained"
        expected = {
            "candidate.pt": winner_dir / "best.pt",
            "candidate.json": winner_dir / "best.json",
            "last.pt": winner_dir / "last.pt",
            "init.json": winner_dir / "init.json",
            "config.json": winner_dir / "config.json",
            "vocab.json": winner_dir / "vocab.json",
            "training.json": winner_dir / "training.json",
            "data-manifest.json": winner_dir / "data-manifest.json",
            "dev.json": winner_dir / "dev.json",
        }
        for target, source in expected.items():
            self.assertEqual((retained / target).read_bytes(), source.read_bytes(), target)
            self.assertEqual(sha(retained / target), sha(source), target)
        self.assertEqual(sha(retained / "candidate.pt"), selection["selected"]["best_sha256"])
        card = load_json(retained / "candidate.json")
        self.assertEqual(card["weights_sha256"], sha(retained / "candidate.pt"))
        self.assertEqual(selection["retained"]["byte_identical_copies"]["candidate.pt"]["sha256"], sha(retained / "candidate.pt"))
        self.assertTrue((retained / "selection.json").is_file())
        self.assertEqual(sha(retained / "selection.json"), sha(self.root / "selection.json"))
        with self.assertRaises(FileExistsError):
            fit.main(
                [
                    "select",
                    "--train",
                    str(self.train_root),
                    "--out",
                    str(self.root / "selection.json"),
                ]
            )

    # -------------------------------------------------------------------- export
    def test_export_mcapfx02_and_host_parity_receipt(self):
        if not CHECKER.is_file():
            self.skipTest(f"host checker unavailable: {CHECKER}")
        self.ensure_export()
        retained = self.root / "retained"
        receipt = load_json(retained / "export.json")
        output = retained / "candidate.mca"
        output_sha = sha(output)
        self.assertEqual(receipt["format"], "MCAV3MOBILE_EXPORT01")
        self.assertEqual(receipt["export_format"], "MCAPFX02")
        self.assertEqual(receipt["architecture"], "MCA-TransitionGRU-V3")
        self.assertEqual(receipt["source_sha256"], sha(retained / "candidate.pt"))
        self.assertEqual(receipt["source"], receipt["source_sha256"])
        self.assertEqual(receipt["card_sha256"], sha(retained / "candidate.json"))
        self.assertEqual(receipt["output_sha256"], output_sha)
        self.assertEqual(receipt["native"], output_sha)
        self.assertEqual(receipt["bytes"], output.stat().st_size)
        header = receipt["header"]
        self.assertEqual(header["magic"], "MCAPFX02")
        self.assertEqual(header["rows"], 32)
        self.assertEqual(header["dim"], 48)
        self.assertEqual(header["embedding"], 16)
        self.assertEqual(header["key_dim"], 8)
        self.assertEqual(header["vocab"], 248320)
        self.assertEqual(header["features"], 10240)
        self.assertEqual(header["header_bytes"], 32)
        self.assertEqual(header["ids_offset"], 32)
        self.assertEqual(header["ids_bytes"], 128)
        self.assertEqual(header["tensors_offset"], 160)
        raw = output.read_bytes()
        magic, rows, dim, emb, key_size, vocab, features = struct.unpack_from("<8s6i", raw, 0)
        self.assertEqual((magic, rows, dim, emb, key_size, vocab, features), (b"MCAPFX02", 32, 48, 16, 8, 248320, 10240))
        stored_ids = np.frombuffer(raw, dtype="<i4", count=32, offset=32)
        self.assertEqual(stored_ids.tolist(), IDS)
        self.assertEqual(
            receipt["vocab"]["ids_sha256"],
            mm.vocab_digest(np.asarray(IDS, dtype="<i4")),
        )
        self.assertEqual(receipt["vocab"]["shortlist_size"], 32)
        self.assertEqual(receipt["vocab"]["reserved_oov_local_index"], 32)
        table = receipt["tensor_table"]
        self.assertEqual([entry["name"] for entry in table], list(mm.exported_tensors(mm.TRANSITION_ARCH)))
        self.assertEqual(len(table), 29)
        offset = 160
        for entry in table:
            self.assertEqual(entry["dtype"], "float32")
            self.assertEqual(entry["offset"], offset, entry["name"])
            expected_bytes = int(np.prod(entry["shape"])) * 4
            self.assertEqual(entry["bytes"], expected_bytes, entry["name"])
            self.assertEqual(entry["sha256"], hashlib_sha(raw[offset : offset + expected_bytes]))
            offset += expected_bytes
        self.assertEqual(offset, len(raw))
        self.assertEqual(receipt["tensor_bytes"], len(raw) - 160)
        self.assertTrue(receipt["normalization"]["folded_weights"])
        self.assertTrue(receipt["normalization"]["runtime_must_not_renormalize"])
        self.assertEqual(receipt["normalization"]["calibration_powers"], [1.0] * 5)
        self.assertFalse(receipt["normalization"]["calibration_applied"])
        self.assertIsNone(receipt["target_model_fingerprint"])
        self.assertIsNone(receipt["tokenizer_fingerprint"])
        self.assertIn("copy", receipt["merge_rules"])

        self.assertEqual(receipt["checker_sha256"], sha(CHECKER))
        self.assertEqual(receipt["checker"], CHECKER.resolve().as_posix())
        self.assertEqual(receipt["checker_source"]["check_prefix.cpp"], sha(V3 / "check_prefix.cpp"))
        self.assertEqual(receipt["checker_build_receipt"]["status"], "MISSING")
        cross = receipt["checker_cross_reference"]
        if (export_mod.SEED806_DIR / "seed806-transition.export.json").is_file():
            self.assertTrue(cross["historical_export_card"]["matches_actual_checker"])
            self.assertEqual(cross["historical_export_card"]["checker"], receipt["checker_sha256"])
            self.assertTrue(cross["historical_artifacts"]["seed806-transition.pt"]["matches_handoff"])
            self.assertTrue(cross["historical_artifacts"]["seed806-transition.mca"]["matches_handoff"])
        validation = receipt["validation"]
        self.assertEqual(validation["distributions"], 100)
        self.assertIs(validation["top_equal"], True)
        self.assertEqual(validation["rejected"], 4)
        self.assertLessEqual(validation["max_abs"], 1.0e-4)
        self.assertEqual(receipt["source_code"]["export_v3_mobile.py"], sha(EXPORT))
        self.assertEqual(receipt["source_code"]["export_prefix.py"], sha(V3 / "export_prefix.py"))
        self.assertEqual(receipt["metadata_checks"]["init.json"], sha(retained / "init.json"))
        self.assertEqual(receipt["metadata_checks"]["data-manifest.json"], sha(retained / "data-manifest.json"))
        self.assertEqual(receipt["selected_epoch"], load_json(retained / "candidate.json")["selected_epoch"])
        self.assertEqual(receipt["seed"], load_json(retained / "candidate.json")["seed"])
        self.assertTrue(receipt["limitations"])

    def test_export_refuses_existing_output_and_tampered_artifacts(self):
        self.ensure_retained()
        retained = self.root / "retained"
        with self.assertRaises(FileExistsError):
            export_mod.main(
                [
                    "--checkpoint",
                    str(retained / "candidate.pt"),
                    "--out",
                    str(retained / "candidate.mca"),
                    "--receipt",
                    str(retained / "export.json"),
                ]
            )
        # Tampered checkpoint: digest no longer matches the training card.
        tampered = self.root / "tamper-ckpt"
        shutil.copytree(retained, tampered)
        with (tampered / "candidate.pt").open("ab") as stream:
            stream.write(b"\x00")
        with self.assertRaises(ValueError):
            export_mod.main(
                [
                    "--checkpoint",
                    str(tampered / "candidate.pt"),
                    "--out",
                    str(tampered / "tampered.mca"),
                    "--receipt",
                    str(tampered / "tampered.json"),
                ]
            )
        self.assertFalse((tampered / "tampered.mca").exists())
        self.assertFalse((tampered / "tampered.json").exists())
        # Tampered sibling metadata.
        tampered = self.root / "tamper-meta"
        shutil.copytree(retained, tampered)
        with (tampered / "data-manifest.json").open("ab") as stream:
            stream.write(b" ")
        with self.assertRaises(ValueError):
            export_mod.main(
                [
                    "--checkpoint",
                    str(tampered / "candidate.pt"),
                    "--out",
                    str(tampered / "tampered.mca"),
                    "--receipt",
                    str(tampered / "tampered.json"),
                ]
            )
        self.assertFalse((tampered / "tampered.mca").exists())
        # Wrong checker digest is rejected when the checker file exists.
        if CHECKER.is_file():
            with self.assertRaises(ValueError):
                export_mod.main(
                    [
                        "--checkpoint",
                        str(retained / "candidate.pt"),
                        "--out",
                        str(retained / "wrong-checker.mca"),
                        "--receipt",
                        str(retained / "wrong-checker.json"),
                        "--checker-sha256",
                        "0" * 64,
                    ]
                )
            self.assertFalse((retained / "wrong-checker.mca").exists())
            self.assertFalse((retained / "wrong-checker.json").exists())


def hashlib_sha(data: bytes) -> str:
    import hashlib

    return hashlib.sha256(data).hexdigest()


if __name__ == "__main__":
    unittest.main()
