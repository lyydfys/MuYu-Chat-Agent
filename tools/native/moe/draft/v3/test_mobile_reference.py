"""Parity / contract tests for the incremental MCAPFX01/MCAPFX02 host reference.

Run after building:  powershell -File tools/native/moe/draft/v3/compile_mobile.ps1
Then:                python -m unittest -v tools/native/moe/draft/v3/test_mobile_reference.py
or from the v3 directory:  python -m unittest -v test_mobile_reference

The tests use the existing export_prefix.py / prefix_model.py / induction.py /
prefix_objective.py without modifying them.  Python `predict()` is the numerical
oracle; the compiled `mobile_parity.exe` is the incremental C++ implementation
(and `old_check_prefix.exe` is the unchanged legacy batch reference for a
bit-identical comparison).  Evidence is written below runRoot/native:
    fixtures/                 deterministic binary fixtures
    results/                  native result binaries and bench JSON
    mobile-parity.json        aggregate report (tearDownClass)
    mobile-timing.json        AVX2 + scalar host timing
"""
from __future__ import annotations

import hashlib
import json
import os
import struct
import subprocess
import sys
import unittest
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[4]
sys.path.insert(0, str(HERE))
sys.path.insert(1, str(HERE / "training"))

RUN_ROOT = Path(
    os.environ.get(
        "MCA_V3_MOBILE_RUN_ROOT",
        str(REPO / ".verify/qwen4-mobile/exp14-v3-20tps-20261219-145745"),
    )
)
NATIVE = RUN_ROOT / "native"
FIXTURES = NATIVE / "fixtures"
RESULTS = NATIVE / "results"
EXE = Path(os.environ.get("MCA_V3_MOBILE_EXE", str(NATIVE / "mobile_parity.exe")))
EXE_SCALAR = Path(
    os.environ.get("MCA_V3_MOBILE_EXE_SCALAR", str(NATIVE / "mobile_parity_scalar.exe"))
)
EXE_OLD = Path(
    os.environ.get("MCA_V3_MOBILE_EXE_OLD", str(NATIVE / "old_check_prefix.exe"))
)
SEED_DIR = Path(os.environ.get("MCA_V3_SEED806_DIR", "C:/mca-independent-v3-wave4"))
SEED_PT = SEED_DIR / "seed806-transition.pt"
SEED_MCA = SEED_DIR / "seed806-transition.mca"
SEED_CARD = SEED_DIR / "seed806-transition.json"
SEED_EXPORT = SEED_DIR / "seed806-transition.export.json"

VOCAB = 248320
FEATURES = 10240
WIDTH = 5
LOOKBACK = 384
FIXED_ATOL = 2.0e-5
FIXED_TV_ATOL = 2.0e-4
QSUM_ATOL = 2.0e-5
OOV_MASS_ATOL = 2.0e-5
SMALL_SEEDS = {"prefix": 9101, "transition": 9102}

_IMPORT_ERROR = None
try:
    import numpy as np
    import torch
    from data import Task
    from export_prefix import encode as export_encode, load_prefix
    from induction import TransitionGRU
    from prefix_model import PrefixGRU
    from prefix_objective import predict, prepare
except Exception as exc:  # pragma: no cover - environment dependent
    _IMPORT_ERROR = exc
    np = None
    torch = None


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def local_map(ids):
    local = np.full(VOCAB, -1, dtype=np.int32)
    local[np.asarray(ids, dtype=np.int32)] = np.arange(len(ids), dtype=np.int32)
    return local


def seed_fixture_tasks(ids):
    """Same RNG stream as export_prefix.parity(), plus small edge tasks."""
    missing = int(np.flatnonzero(local_map(ids) < 0)[-1])
    rng = np.random.default_rng(809)
    tasks = []
    for size in (13, 7):
        tokens = rng.choice(ids, size=size + 5).astype(np.int32)
        tokens[1] = tokens[4] = tokens[6] = missing
        tokens[2] = tokens[5] = tokens[0]
        features = rng.normal(size=(len(tokens), FEATURES)).astype("<f4")
        tasks.append(
            {
                "tokens": tokens,
                "features": features,
                "width": 5,
                "origins": list(range(size)),
            }
        )
    # Minimal width-5 prefix: anchor + 5 targets, OOV pending at position 0.
    tokens = np.array([missing, ids[10], ids[10], missing, ids[20], ids[7]], dtype=np.int32)
    tasks.append(
        {
            "tokens": tokens,
            "features": rng.normal(size=(6, FEATURES)).astype("<f4"),
            "width": 5,
            "origins": [0],
        }
    )
    # Minimal width-1 prefix: n=2, one origin, OOV pending.
    tokens = np.array([ids[5], missing], dtype=np.int32)
    tasks.append(
        {
            "tokens": tokens,
            "features": rng.normal(size=(2, FEATURES)).astype("<f4"),
            "width": 1,
            "origins": [0],
        }
    )
    return tasks


def boundary_tasks(ids):
    """Long sequence crossing the 384 lookback boundary with repeated/OOV tokens."""
    local = local_map(ids)
    oov = [int(x) for x in np.flatnonzero(local < 0)[-4:]]
    rng = np.random.default_rng(4242)
    n = 452
    tokens = rng.choice(ids, size=n).astype(np.int32)
    block = np.array(
        [ids[100], ids[101], ids[102], ids[100], ids[101], ids[102], ids[103], ids[104], ids[105], ids[106]],
        dtype=np.int32,
    )
    tokens[430:440] = block
    tokens[440:450] = block
    for position in (0, 1, 2, 7, 100, 420):
        tokens[position] = oov[0]
    for position in (50, 51, 386):
        tokens[position] = oov[1]
    for position in (300, 383, 384, 390):
        tokens[position] = oov[2]
    for position in (446, 447):
        tokens[position] = oov[3]
    tasks = [
        {
            "tokens": tokens,
            "features": rng.normal(size=(n, FEATURES)).astype("<f4"),
            "width": 5,
            "origins": [0, 1, 2, 5, 63, 64, 100, 383, 384, 385, 391, 400, 446],
        }
    ]
    # Minimal width-5 task with repeated OOV pending/reference tokens.
    tokens = np.array([oov[0], oov[0], ids[1], oov[1], ids[2], ids[3]], dtype=np.int32)
    tasks.append(
        {
            "tokens": tokens,
            "features": rng.normal(size=(6, FEATURES)).astype("<f4"),
            "width": 5,
            "origins": [0],
        }
    )
    return tasks


def small_fixture_tasks(ids, seed):
    local = local_map(ids)
    oov = [int(x) for x in np.flatnonzero(local < 0)[-3:]]
    rng = np.random.default_rng(seed + 7000)
    n = 16
    tokens = rng.choice(ids, size=n).astype(np.int32)
    tokens[1] = oov[0]
    tokens[4] = oov[0]
    tokens[7] = oov[1]
    tokens[10] = oov[1]
    tokens[12] = oov[2]
    tokens[2] = tokens[0]
    tokens[3] = tokens[0]
    tokens[13] = tokens[12]
    return [
        {
            "tokens": tokens,
            "features": rng.normal(size=(n, FEATURES)).astype("<f4"),
            "width": 5,
            "origins": [0, 1, 2, 5, 9, 10],
        }
    ]


def python_expected(model, ids, tokens, features, origins, width):
    """Build ordered expected supports (global IDs + q) from Python predict()."""
    ids = np.asarray(ids, dtype=np.int32)
    rows = len(ids)
    tokens = np.asarray(tokens, dtype=np.int32)
    features = np.asarray(features, dtype="<f4")
    n = len(tokens)
    local = local_map(ids)
    task = Task(
        "fixture",
        0,
        tokens,
        tokens[:, None],
        np.ones((n, 1), dtype="f4"),
        features,
    )
    item = prepare(task, local, rows, "cpu")
    with torch.no_grad():
        q = predict(model, item)[2].cpu().numpy()
    if q.shape != (WIDTH, n - 1, rows + n):
        raise AssertionError(f"unexpected Python q shape {q.shape}")
    first_pos = {}
    for position, token in enumerate(tokens.tolist()):
        if local[token] < 0 and token not in first_pos:
            first_pos[token] = position
    expected = []
    reserved_rule_error = 0.0
    for origin in origins:
        first = max(0, origin + 1 - LOOKBACK)
        oov_order = []
        seen = set()
        for r in range(first, origin + 1):
            token = int(tokens[r])
            if local[token] < 0 and token not in seen:
                seen.add(token)
                oov_order.append(token)
        exp_ids = [int(x) for x in ids] + oov_order
        for step in range(width):
            exp_values = [float(q[step, origin, k]) for k in range(rows)]
            exp_values += [float(q[step, origin, rows + first_pos[tok]]) for tok in oov_order]
            reserved = q[step, origin, rows:].astype(np.float64)
            expected_reserved = np.zeros(n, dtype=np.float64)
            for tok in oov_order:
                expected_reserved[first_pos[tok]] += float(q[step, origin, rows + first_pos[tok]])
            reserved_rule_error = max(
                reserved_rule_error, float(np.max(np.abs(reserved - expected_reserved)))
            )
            expected.append(
                (
                    np.asarray(exp_ids, dtype=np.int32),
                    np.asarray(exp_values, dtype=np.float64),
                    oov_order,
                )
            )
    return expected, {"reserved_rule_max_error": reserved_rule_error, "first_pos": first_pos}


def compare_runs(
    flat,
    expected,
    *,
    name,
    max_abs_tol=FIXED_ATOL,
    tv_tol=FIXED_TV_ATOL,
    qsum_tol=QSUM_ATOL,
    oov_tol=OOV_MASS_ATOL,
):
    if len(flat) != len(expected):
        raise AssertionError(f"{name}: got {len(flat)} distributions, expected {len(expected)}")
    worst_abs = 0.0
    worst_tv = 0.0
    worst_qsum = 0.0
    worst_oov = 0.0
    top1_mismatch = []
    for index, ((ids, q), (exp_ids, exp_values, oov_order)) in enumerate(zip(flat, expected)):
        if ids.tolist() != exp_ids.tolist():
            raise AssertionError(
                f"{name}[{index}]: ordered support mismatch; native={ids[:6].tolist()}.. "
                f"({len(ids)}) expected={exp_ids[:6].tolist()}.. ({len(exp_ids)})"
            )
        values = q.astype(np.float64)
        exp = np.asarray(exp_values, dtype=np.float64)
        if values.shape != exp.shape:
            raise AssertionError(f"{name}[{index}]: length mismatch {values.shape} vs {exp.shape}")
        diff = np.abs(values - exp)
        max_abs = float(diff.max()) if diff.size else 0.0
        tv = 0.5 * float(diff.sum())
        qsum = abs(float(values.sum()) - 1.0)
        rows = len(ids) - len(oov_order)
        oov_mass = abs(float(values[rows:].sum()) - float(exp[rows:].sum()))
        worst_abs = max(worst_abs, max_abs)
        worst_tv = max(worst_tv, tv)
        worst_qsum = max(worst_qsum, qsum)
        worst_oov = max(worst_oov, oov_mass)
        native_top = int(ids[int(np.argmax(values))])
        expected_top = int(exp_ids[int(np.argmax(exp))])
        if native_top != expected_top:
            top1_mismatch.append(
                {
                    "index": index,
                    "native_top": native_top,
                    "expected_top": expected_top,
                    "native_top_q": float(values[int(np.argmax(values))]),
                    "expected_top_q": float(exp[int(np.argmax(exp))]),
                }
            )
    metrics = {
        "distributions": len(flat),
        "max_abs": worst_abs,
        "max_tv": worst_tv,
        "top1_all_equal": not top1_mismatch,
        "top1_mismatches": top1_mismatch[:5],
        "qsum_max_error": worst_qsum,
        "oov_mass_max_error": worst_oov,
        "support_order_all_equal": True,
        "tol": {
            "max_abs": max_abs_tol,
            "max_tv": tv_tol,
            "qsum": qsum_tol,
            "oov_mass": oov_tol,
        },
    }
    problems = []
    if worst_abs > max_abs_tol:
        problems.append(f"max_abs {worst_abs:.3e} > {max_abs_tol:.3e}")
    if worst_tv > tv_tol:
        problems.append(f"max_tv {worst_tv:.3e} > {tv_tol:.3e}")
    if worst_qsum > qsum_tol:
        problems.append(f"qsum error {worst_qsum:.3e} > {qsum_tol:.3e}")
    if worst_oov > oov_tol:
        problems.append(f"OOV mass error {worst_oov:.3e} > {oov_tol:.3e}")
    if top1_mismatch:
        problems.append(f"top1 mismatches: {top1_mismatch[:3]}")
    if problems:
        raise AssertionError(f"{name}: " + "; ".join(problems))
    return metrics


def write_fixture(path: Path, tasks):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("wb") as stream:
        stream.write(b"MCAMOBF1")
        stream.write(struct.pack("<i", len(tasks)))
        for task in tasks:
            tokens = np.asarray(task["tokens"], dtype="<i4")
            features = np.asarray(task["features"], dtype="<f4")
            origins = np.asarray(task["origins"], dtype="<i4")
            if features.shape != (len(tokens), FEATURES):
                raise AssertionError("fixture feature shape")
            stream.write(struct.pack("<iii", len(tokens), int(task["width"]), len(origins)))
            stream.write(tokens.tobytes())
            stream.write(origins.tobytes())
            stream.write(features.tobytes())
    return path


def read_result(path: Path):
    data = Path(path).read_bytes()
    if data[:8] != b"MCAMOBR1":
        raise AssertionError("bad result magic")
    position = 8
    (tasks,) = struct.unpack_from("<i", data, position)
    position += 4
    per_task = []
    flat = []
    for _ in range(tasks):
        width, n_origins = struct.unpack_from("<ii", data, position)
        position += 8
        dists = []
        for _ in range(n_origins):
            for _ in range(width):
                (length,) = struct.unpack_from("<i", data, position)
                position += 4
                pairs = np.frombuffer(
                    data, dtype=[("id", "<i4"), ("q", "<f4")], count=length, offset=position
                )
                position += length * 8
                ids = pairs["id"].astype(np.int32).copy()
                q = pairs["q"].astype(np.float32).copy()
                dists.append((ids, q))
                flat.append((ids, q))
        per_task.append({"width": width, "origins": n_origins, "dists": dists})
    if position != len(data):
        raise AssertionError("trailing result bytes")
    return per_task, flat


def read_old_result(path: Path):
    data = Path(path).read_bytes()
    position = 0
    dists = []
    while position < len(data):
        (length,) = struct.unpack_from("<i", data, position)
        position += 4
        pairs = np.frombuffer(
            data, dtype=[("id", "<i4"), ("q", "<f4")], count=length, offset=position
        )
        position += length * 8
        dists.append((pairs["id"].astype(np.int32).copy(), pairs["q"].astype(np.float32).copy()))
    return dists


def write_old_fixture(path: Path, tasks):
    rows = []
    for task in tasks:
        tokens = np.asarray(task["tokens"], dtype="<i4")
        features = np.asarray(task["features"], dtype="<f4")
        if task["width"] != 5:
            raise AssertionError("legacy checker only emits five steps")
        for index, origin in enumerate(task["origins"]):
            if origin + 5 > len(tokens) - 1:
                raise AssertionError("legacy fixture origin range")
            rows.append((1 if index == 0 else 0, features[origin], tokens[origin : origin + 5]))
    with path.open("wb") as stream:
        stream.write(struct.pack("<i", len(rows)))
        for reset, feature, tokens in rows:
            stream.write(struct.pack("<i", reset))
            stream.write(np.asarray(feature, dtype="<f4").tobytes())
            stream.write(np.asarray(tokens, dtype="<i4").tobytes())
    return path


class MobileReferenceTest(unittest.TestCase):
    maxDiff = None
    evidence = {}

    @classmethod
    def setUpClass(cls):
        if _IMPORT_ERROR is not None:
            raise unittest.SkipTest(f"Python parity dependencies unavailable: {_IMPORT_ERROR}")
        if not EXE.exists():
            raise unittest.SkipTest(
                f"missing {EXE}; run tools/native/moe/draft/v3/compile_mobile.ps1 first"
            )
        FIXTURES.mkdir(parents=True, exist_ok=True)
        RESULTS.mkdir(parents=True, exist_ok=True)
        torch.set_num_threads(1)
        cls.evidence = {}
        cls.seed_model = None
        cls.seed_ids = None
        cls.seed_tasks = None
        if SEED_PT.exists() and SEED_CARD.exists() and SEED_MCA.exists():
            cls.seed_model, cls.seed_ids, cls.seed_card = load_prefix(SEED_PT)
            cls.seed_model.eval()
            cls.seed_tasks = seed_fixture_tasks(cls.seed_ids)
        cls.small = cls._make_small_models()

    @classmethod
    def _make_small_models(cls):
        result = {}
        for kind, seed in SMALL_SEEDS.items():
            torch.manual_seed(seed)
            factory = PrefixGRU if kind == "prefix" else TransitionGRU
            model = factory(vocab=48, width=40, embedding=12, key_dim=10, dropout=0.0).eval()
            rng = np.random.default_rng(seed)
            ids = np.sort(rng.choice(np.arange(VOCAB), size=48, replace=False)).astype("<i4")
            path = FIXTURES / f"small-{kind}.mca"
            if path.exists():
                path.unlink()
            export_encode(path, model, ids)
            result[kind] = {"model": model, "ids": ids, "path": path}
        return result

    @classmethod
    def tearDownClass(cls):
        try:
            build_path = NATIVE / "mobile-build.json"
            if build_path.exists():
                cls.evidence["build"] = {
                    "receipt": str(build_path),
                    "receipt_sha256": sha256(build_path),
                    "data": json.loads(build_path.read_text(encoding="utf-8-sig")),
                }
            report = {
                "format": "MCA-V3-mobile-parity-evidence-1",
                "generatedAt": datetime.now(timezone.utc).isoformat(),
                "exe": str(EXE),
                "exe_sha256": sha256(EXE),
                "python": sys.version.split()[0],
                "torch": torch.__version__ if torch is not None else None,
                "numpy": np.__version__ if np is not None else None,
                "sections": cls.evidence,
            }
            (NATIVE / "mobile-parity.json").write_text(
                json.dumps(report, indent=2), encoding="utf-8"
            )
        except Exception as exc:  # pragma: no cover
            print(f"warning: could not write evidence: {exc}", file=sys.stderr)

    def run_cli(self, *args, expect=0):
        completed = subprocess.run(
            [str(EXE), *map(str, args)],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        if expect is not None and completed.returncode != expect:
            self.fail(
                f"command {args} exited {completed.returncode}, expected {expect}\n"
                f"stdout: {completed.stdout[-800:]}\nstderr: {completed.stderr[-1200:]}"
            )
        return completed

    def require_seed(self):
        if self.seed_model is None:
            self.skipTest(
                f"seed806 model/card missing under {SEED_DIR} (set MCA_V3_SEED806_DIR)"
            )

    # ------------------------------------------------------------------
    def test_01_model_info_hashes_and_formats(self):
        self.require_seed()
        info = json.loads(self.run_cli("info", SEED_MCA).stdout.strip().splitlines()[-1])
        self.assertEqual(info["format"], "MCAPFX02")
        self.assertEqual(info["version"], 2)
        self.assertTrue(info["transition"])
        self.assertEqual(
            (info["rows"], info["width"], info["embedding"], info["key_size"]), (8192, 384, 128, 64)
        )
        self.assertEqual((info["vocab"], info["features"]), (248320, 10240))
        self.assertEqual(info["bytes"], SEED_MCA.stat().st_size)
        self.assertEqual(SEED_MCA.stat().st_size, 36492960)
        mca_sha = sha256(SEED_MCA)
        pt_sha = sha256(SEED_PT)
        card = json.loads(SEED_CARD.read_text(encoding="utf-8"))
        self.assertEqual(card["weights_sha256"], pt_sha)
        export = json.loads(SEED_EXPORT.read_text(encoding="utf-8"))
        self.assertEqual(export["source"], pt_sha)
        self.assertEqual(export["native"], mca_sha)
        self.assertEqual(export["format"], info["format"])
        self.assertEqual(export["bytes"], info["bytes"])
        small_info = {}
        for kind, expected_format in (("prefix", "MCAPFX01"), ("transition", "MCAPFX02")):
            p = subprocess.run(
                [str(EXE), "info", str(self.small[kind]["path"])],
                capture_output=True,
                text=True,
                check=True,
            )
            parsed = json.loads(p.stdout.strip().splitlines()[-1])
            self.assertEqual(parsed["format"], expected_format)
            self.assertEqual(parsed["version"], 1 if kind == "prefix" else 2)
            self.assertEqual(parsed["transition"], kind == "transition")
            self.assertEqual((parsed["rows"], parsed["width"], parsed["embedding"], parsed["key_size"]), (48, 40, 12, 10))
            small_info[kind] = parsed
        self.evidence["model_info"] = {
            "seed806": info,
            "seed806_pt_sha256": pt_sha,
            "seed806_mca_sha256": mca_sha,
            "export_receipt_format": export["format"],
            "export_receipt_validation": export.get("validation"),
            "small_models": small_info,
        }

    def test_02_seed806_fixed_fixture_parity(self):
        self.require_seed()
        fixture = write_fixture(FIXTURES / "seed806-fixed.bin", self.seed_tasks)
        result = RESULTS / "seed806-fixed.result"
        if result.exists():
            result.unlink()
        self.run_cli("parity", SEED_MCA, fixture, result)
        per_task, flat = read_result(result)
        expected = []
        reserved_rule_error = 0.0
        oov_mass_seen = 0.0
        for task in self.seed_tasks:
            exp, extra = python_expected(
                self.seed_model,
                self.seed_ids,
                task["tokens"],
                task["features"],
                task["origins"],
                task["width"],
            )
            expected.extend(exp)
            reserved_rule_error = max(reserved_rule_error, extra["reserved_rule_max_error"])
            rows = len(self.seed_ids)
            for _, exp_values, oov_order in exp:
                if oov_order:
                    oov_mass_seen = max(oov_mass_seen, float(sum(exp_values[rows:])))
        metrics = compare_runs(flat, expected, name="seed806-fixed")
        self.assertLessEqual(reserved_rule_error, 1.0e-8)
        self.assertGreater(oov_mass_seen, 0.0)
        metrics["reserved_slot_rule_max_error"] = reserved_rule_error
        metrics["oov_mass_max_seen"] = oov_mass_seen
        metrics["tasks"] = [
            {"n": len(t["tokens"]), "width": t["width"], "origins": len(t["origins"])}
            for t in self.seed_tasks
        ]
        self.evidence["seed806_fixed"] = metrics
        self.assertEqual(metrics["distributions"], 13 * 5 + 7 * 5 + 5 + 1)

    def test_03_seed806_boundary_window_and_rogue_oov(self):
        self.require_seed()
        tasks = boundary_tasks(self.seed_ids)
        fixture = write_fixture(FIXTURES / "seed806-boundary.bin", tasks)
        result = RESULTS / "seed806-boundary.result"
        if result.exists():
            result.unlink()
        self.run_cli("parity", SEED_MCA, fixture, result)
        _, flat = read_result(result)
        expected = []
        reserved_rule_error = 0.0
        oov_mass_seen = 0.0
        for task in tasks:
            exp, extra = python_expected(
                self.seed_model,
                self.seed_ids,
                task["tokens"],
                task["features"],
                task["origins"],
                task["width"],
            )
            expected.extend(exp)
            reserved_rule_error = max(reserved_rule_error, extra["reserved_rule_max_error"])
            rows = len(self.seed_ids)
            for _, exp_values, oov_order in exp:
                if oov_order:
                    oov_mass_seen = max(oov_mass_seen, float(sum(exp_values[rows:])))
        metrics = compare_runs(flat, expected, name="seed806-boundary")
        self.assertLessEqual(reserved_rule_error, 1.0e-8)
        self.assertGreater(oov_mass_seen, 0.0)
        metrics["reserved_slot_rule_max_error"] = reserved_rule_error
        metrics["oov_mass_max_seen"] = oov_mass_seen
        metrics["tasks"] = [
            {"n": len(t["tokens"]), "width": t["width"], "origins": t["origins"]}
            for t in tasks
        ]
        metrics["lookback"] = LOOKBACK
        self.evidence["seed806_boundary"] = metrics
        self.assertEqual(metrics["distributions"], 13 * 5 + 5)

    def test_04_legacy_batch_reference_bit_identical(self):
        self.require_seed()
        if not EXE_OLD.exists():
            self.skipTest(f"missing {EXE_OLD}; run compile_mobile.ps1")
        # First two fixed tasks are exactly export_prefix.parity()'s fixture.
        tasks = self.seed_tasks[:2]
        old_fixture = write_old_fixture(FIXTURES / "seed806-legacy-rows.bin", tasks)
        old_result = RESULTS / "seed806-legacy-old.result"
        if old_result.exists():
            old_result.unlink()
        p = subprocess.run(
            [str(EXE_OLD), str(SEED_MCA), str(old_fixture), str(old_result)],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        self.assertEqual(p.returncode, 0, msg=f"legacy checker failed: {p.stderr[-1000:]}")
        old = read_old_result(old_result)
        fixture = write_fixture(FIXTURES / "seed806-legacy-mobile.bin", tasks)
        mobile_result = RESULTS / "seed806-legacy-mobile.result"
        if mobile_result.exists():
            mobile_result.unlink()
        self.run_cli("parity", SEED_MCA, fixture, mobile_result)
        _, flat = read_result(mobile_result)
        self.assertEqual(len(old), 100)
        self.assertEqual(len(flat), len(old))
        id_equal = all(np.array_equal(a[0], b[0]) for a, b in zip(old, flat))
        bits_equal = all(a[1].tobytes() == b[1].tobytes() for a, b in zip(old, flat))
        mismatched = [
            i for i, (a, b) in enumerate(zip(old, flat)) if not (a[1].tobytes() == b[1].tobytes())
        ]
        max_diff = 0.0
        for a, b in zip(old, flat):
            if a[0].shape == b[0].shape:
                max_diff = max(max_diff, float(np.max(np.abs(a[1].astype(np.float64) - b[1].astype(np.float64)))))
        report = {
            "distributions": len(old),
            "legacy_exe": str(EXE_OLD),
            "legacy_exe_sha256": sha256(EXE_OLD),
            "ordered_ids_bit_identical": bool(id_equal),
            "q_float_bits_identical": bool(bits_equal),
            "mismatched_distributions": len(mismatched),
            "max_abs": max_diff,
        }
        self.evidence["legacy_batch_reference"] = report
        self.assertTrue(id_equal, msg="legacy ordered IDs differ")
        self.assertTrue(bits_equal, msg=f"legacy q bits differ in {len(mismatched)} distributions")

    def test_05_small_random_models_prefix_and_transition(self):
        section = {}
        for kind, seed in SMALL_SEEDS.items():
            entry = self.small[kind]
            tasks = small_fixture_tasks(entry["ids"], seed)
            fixture = write_fixture(FIXTURES / f"small-{kind}.bin", tasks)
            result = RESULTS / f"small-{kind}.result"
            if result.exists():
                result.unlink()
            p = subprocess.run(
                [str(EXE), "parity", str(entry["path"]), str(fixture), str(result)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            self.assertEqual(p.returncode, 0, msg=f"small {kind} parity failed: {p.stderr[-1000:]}")
            _, flat = read_result(result)
            expected = []
            reserved_rule_error = 0.0
            for task in tasks:
                exp, extra = python_expected(
                    entry["model"],
                    entry["ids"],
                    task["tokens"],
                    task["features"],
                    task["origins"],
                    task["width"],
                )
                expected.extend(exp)
                reserved_rule_error = max(reserved_rule_error, extra["reserved_rule_max_error"])
            metrics = compare_runs(flat, expected, name=f"small-{kind}")
            self.assertLessEqual(reserved_rule_error, 1.0e-8)
            metrics["reserved_slot_rule_max_error"] = reserved_rule_error
            metrics["mca"] = str(entry["path"])
            metrics["mca_sha256"] = sha256(entry["path"])
            metrics["format"] = "MCAPFX01" if kind == "prefix" else "MCAPFX02"
            section[kind] = metrics
        self.evidence["small_models"] = section

    def test_06_invalid_model_and_fixture_rejection(self):
        base_path = self.small["transition"]["path"]
        base = bytearray(base_path.read_bytes())
        rows = struct.unpack_from("<i", base, 8)[0]
        ids_offset = 32
        weights_offset = 32 + rows * 4
        cases = {}

        def mutate(name, transform):
            data = bytearray(base)
            transform(data)
            path = FIXTURES / f"bad-{name}.mca"
            path.write_bytes(data)
            cases[name] = path

        mutate("empty", lambda data: data.clear())
        mutate("header-truncated", lambda data: data.__delitem__(slice(16, None)))
        mutate("magic-MCAPFX03", lambda data: data.__setitem__(slice(0, 8), b"MCAPFX03"))
        mutate("magic-garbage", lambda data: data.__setitem__(slice(0, 8), b"NOTPFX02"))
        mutate("rows-zero", lambda data: struct.pack_into("<i", data, 8, 0))
        mutate("width-small", lambda data: struct.pack_into("<i", data, 12, 16))
        mutate("embedding-small", lambda data: struct.pack_into("<i", data, 16, 4))
        mutate("key-small", lambda data: struct.pack_into("<i", data, 20, 4))
        mutate("vocab-wrong", lambda data: struct.pack_into("<i", data, 24, VOCAB - 1))
        mutate("features-wrong", lambda data: struct.pack_into("<i", data, 28, FEATURES - 1))
        mutate("rows-huge", lambda data: struct.pack_into("<i", data, 8, 0x7FFFFFFF))
        mutate("rows-increased-size-mismatch", lambda data: struct.pack_into("<i", data, 8, rows + 1))
        mutate("truncated-weights", lambda data: data.__delitem__(slice(len(data) - 4, None)))
        mutate("trailing-byte", lambda data: data.append(0))
        mutate("ids-swapped", lambda data: data.__setitem__(slice(ids_offset, ids_offset + 8), bytes(data[ids_offset + 4 : ids_offset + 8]) + bytes(data[ids_offset : ids_offset + 4])))
        mutate("ids-duplicate", lambda data: data.__setitem__(slice(ids_offset + 4, ids_offset + 8), bytes(data[ids_offset : ids_offset + 4])))
        mutate("id-negative", lambda data: struct.pack_into("<i", data, ids_offset, -1))
        mutate("id-out-of-range", lambda data: struct.pack_into("<i", data, ids_offset + (rows - 1) * 4, VOCAB))
        mutate("weight-nan", lambda data: struct.pack_into("<f", data, weights_offset, float("nan")))
        mutate("weight-inf", lambda data: struct.pack_into("<f", data, weights_offset + 4, float("inf")))
        mutate("weight-plus-1e4", lambda data: struct.pack_into("<f", data, weights_offset + 8, 1.0e4))
        mutate("weight-minus-1e4", lambda data: struct.pack_into("<f", data, weights_offset + 12, -1.0e4))
        mutate("mcAPFX01-magic-on-transition", lambda data: data.__setitem__(slice(0, 8), b"MCAPFX01"))

        rejected = []
        for name, path in cases.items():
            p = subprocess.run(
                [str(EXE), "validate", str(path)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            if p.returncode != 1 or not p.stderr.strip():
                self.fail(
                    f"invalid model {name} was not rejected cleanly: rc={p.returncode} "
                    f"stderr={p.stderr[:300]}"
                )
            rejected.append({"case": name, "returncode": p.returncode, "error": p.stderr.strip()})
        # Also corrupt the real seed806 export (truncate + trailing) when present.
        if SEED_MCA.exists():
            seed_bytes = SEED_MCA.read_bytes()
            for name, data in (
                ("seed806-truncated", seed_bytes[:-8]),
                ("seed806-trailing", seed_bytes + b"\x00"),
            ):
                path = FIXTURES / f"bad-{name}.mca"
                path.write_bytes(data)
                p = subprocess.run(
                    [str(EXE), "validate", str(path)],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                )
                self.assertEqual(p.returncode, 1, msg=f"{name} accepted")
                self.assertTrue(p.stderr.strip())
                rejected.append({"case": name, "returncode": p.returncode, "error": p.stderr.strip()})
        # Valid models still load.
        for kind in ("prefix", "transition"):
            p = subprocess.run(
                [str(EXE), "validate", str(self.small[kind]["path"])],
                capture_output=True,
                text=True,
            )
            self.assertEqual(p.returncode, 0, msg=p.stderr)

        # Malformed fixtures against a valid model.
        good = write_fixture(FIXTURES / "small-transition.bin", small_fixture_tasks(self.small["transition"]["ids"], SMALL_SEEDS["transition"]))
        fixture_bytes = good.read_bytes()
        fixture_cases = {}

        def bad_fixture(name, transform):
            data = bytearray(fixture_bytes)
            transform(data)
            path = FIXTURES / f"bad-fixture-{name}.bin"
            path.write_bytes(data)
            fixture_cases[name] = path

        bad_fixture("empty", lambda data: data.clear())
        bad_fixture("magic", lambda data: data.__setitem__(slice(0, 8), b"NOTFIXT1"))
        bad_fixture("truncated", lambda data: data.__delitem__(slice(len(data) - 16, None)))
        bad_fixture("trailing", lambda data: data.extend(b"junk"))
        # Layout: magic 8 + tasks 4 = 12; task header n@12 width@16 origins@20;
        # tokens (16 int32) start at 24; origins start at 24+64=88.
        bad_fixture("origin-negative", lambda data: struct.pack_into("<i", data, 88, -1))
        bad_fixture("origin-too-large", lambda data: struct.pack_into("<i", data, 88, 11))
        bad_fixture("origins-not-ascending", lambda data: data.__setitem__(slice(88, 96), bytes(data[92:96]) + bytes(data[88:92])))
        bad_fixture("token-negative", lambda data: struct.pack_into("<i", data, 24, -1))
        bad_fixture("width-zero", lambda data: struct.pack_into("<i", data, 16, 0))
        bad_fixtures_rejected = []
        for name, path in fixture_cases.items():
            out = RESULTS / f"bad-fixture-{name}.result"
            if out.exists():
                out.unlink()
            p = subprocess.run(
                [str(EXE), "parity", str(self.small["transition"]["path"]), str(path), str(out)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            if p.returncode != 1 or not p.stderr.strip():
                self.fail(f"invalid fixture {name} was not rejected: rc={p.returncode} {p.stderr[:300]}")
            self.assertFalse(out.exists(), msg=f"invalid fixture {name} wrote a result file")
            bad_fixtures_rejected.append({"case": name, "returncode": p.returncode, "error": p.stderr.strip()})
        section = {
            "invalid_models": len(rejected),
            "all_invalid_models_rejected": True,
            "invalid_fixtures": len(bad_fixtures_rejected),
            "all_invalid_fixtures_rejected": True,
            "model_cases": rejected,
            "fixture_cases": bad_fixtures_rejected,
        }
        self.evidence["invalid_inputs"] = section
        self.assertGreaterEqual(len(rejected), 24)

    def test_07_context_selftest_rollback_stop_oov(self):
        self.require_seed()
        tasks = boundary_tasks(self.seed_ids)
        fixture = write_fixture(FIXTURES / "seed806-boundary.bin", tasks)
        out_json = RESULTS / "selftest.json"
        if out_json.exists():
            out_json.unlink()
        p = self.run_cli("selftest", SEED_MCA, fixture, out_json)
        report = json.loads(out_json.read_text(encoding="utf-8"))
        self.assertTrue(report["ok"])
        self.assertTrue(report["rollback_identical"])
        self.assertTrue(report["mass_checked"])
        self.assertEqual(report["retained"], 408)  # 392 lookback + 16 rollback headroom
        self.assertGreaterEqual(report["checks"], 100)
        report["stdout_tail"] = p.stdout.strip().splitlines()[-1]
        self.evidence["selftest"] = report

    def test_08_timing_benchmark(self):
        self.require_seed()
        records = {}
        for label, exe in (("avx2", EXE), ("scalar", EXE_SCALAR)):
            if not exe.exists():
                continue
            out_json = RESULTS / f"bench-{label}.json"
            if out_json.exists():
                out_json.unlink()
            p = subprocess.run(
                [
                    str(exe),
                    "bench",
                    str(SEED_MCA),
                    "--rounds",
                    "300",
                    "--warmup",
                    "30",
                    "--width",
                    "5",
                    "--json",
                    str(out_json),
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            self.assertEqual(p.returncode, 0, msg=f"bench {label} failed: {p.stderr[-1000:]}")
            data = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertEqual(data["width"], 5)
            self.assertEqual(data["rounds"], 300)
            self.assertEqual(data["simd"], label)
            self.assertEqual(data["model"]["format"], "MCAPFX02")
            for key in ("commit_ms", "propose_ms", "round_ms"):
                self.assertGreater(data[key]["median_ms"], 0.0)
            self.assertLess(data["propose_ms"]["median_ms"], 500.0)
            self.assertLess(data["commit_ms"]["median_ms"], 200.0)
            records[label] = data
        if not records:
            self.skipTest("no benchmark binaries present")
        timing = {
            "format": "MCA-V3-mobile-host-timing-1",
            "generatedAt": datetime.now(timezone.utc).isoformat(),
            "exe_sha256": sha256(EXE),
            "host": "x64 Windows host, single thread; NOT an ARM device measurement",
            "scenario": "steady-state context with 392 cached positions; round = commit(anchor) + 5 distributions + 4 teacher-forced feeds",
            "records": records,
        }
        (NATIVE / "mobile-timing.json").write_text(json.dumps(timing, indent=2), encoding="utf-8")
        self.evidence["timing"] = records
        self.assertIn("avx2", records)


if __name__ == "__main__":
    unittest.main(verbosity=2)
