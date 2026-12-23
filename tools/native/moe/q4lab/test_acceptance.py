"""Unit tests for the V3 acceptance aggregator (synthetic fixtures only)."""

from __future__ import annotations

import copy
import hashlib
import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import acceptance as acc  # noqa: E402

PRIMARY_SHA = acc.PRIMARY_SHA256
SECONDARY_SHA = acc.SECONDARY_SHA256
ROLES = ("fresh1", "fresh2", "fresh3", "heat")
APK_BYTES = b"diagnostic apk bytes"
APK_SHA = hashlib.sha256(APK_BYTES).hexdigest()
PT_BYTES = b"fake self-trained checkpoint weights"
MCA_BYTES = b"MCAPFX02" + bytes(range(24)) + b"weights-bytes"
MCA_SHA = hashlib.sha256(MCA_BYTES).hexdigest()
MCA_HEADER = MCA_BYTES[:32].hex()
CARD = {
    "architecture": "MCA-TransitionGRU-V3",
    "initialization": "random from seed; no parent model",
    "parent_checkpoint": None,
    "competitor_weights_used": False,
    "competitor_trajectories_used": False,
    "blind_used": False,
    "holdout_used": False,
    "weights_sha256": hashlib.sha256(PT_BYTES).hexdigest(),
}
CARD_BYTES = json.dumps(CARD).encode()
REPLY = "<html><body><svg><circle/></svg></body></html>"
SOURCE = REPLY


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _set_tokens_and_elapsed(record: dict, n: int, elapsed_ns: int) -> None:
    record["result"].update({
        "tokens": n, "appTokens": n, "metricTokens": n,
        "elapsedNs": elapsed_ns, "elapsedMs": elapsed_ns / 1e6,
        "wallTps": 1e9 * n / elapsed_ns,
    })
    record["events"]["t1Ns"] = record["events"]["t0Ns"] + elapsed_ns
    record["events"]["elapsedNs"] = elapsed_ns
    record["native"]["completionTokens"] = n


def make_run_record(role: str, run_dir: Path, *, n: int, elapsed_ns: int, debug: bool) -> tuple[dict, dict]:
    trial = f"v3_{role}"
    model_id = "local-model-id"
    t0 = 10_000_000_000_000
    reply_path = run_dir / "reply.txt"
    source_path = run_dir / "source.html"
    reply_path.write_text(REPLY, encoding="utf-8")
    source_path.write_text(SOURCE, encoding="utf-8")
    frames = []
    for index in range(5):
        data = f"PNG-{role}-{index}-{index * index}".encode()
        (run_dir / f"frame{index}.png").write_bytes(data)
        frames.append({"index": index, "file": f"frame{index}.png", "bytes": len(data), "sha256": _sha(data)})
    manual = {
        "reviewer": "fixture-reviewer",
        "method": "manual visual review of the extracted frames and source",
        "checks": {key: True for key in acc.REQUIRED_MANUAL_REVIEW},
        "evidence": ["frame0.png", "frame3.png"],
    }
    (run_dir / "review.json").write_text(json.dumps(manual), encoding="utf-8")
    api = {
        "unauthenticated": 401, "authenticated": 200, "previousSequence": 1, "generationSequence": 2,
        "sameLoad": True, "nonempty": True, "completionTokens": 5, "htpBatches": 3,
        "terminal": "normal_finished", "modelId": model_id,
    }
    api_path = run_dir / "api.json"
    api_path.write_text(json.dumps(api), encoding="utf-8")
    reply_sha = _sha(reply_path.read_bytes())
    source_sha = _sha(source_path.read_bytes())
    render = {
        "sourceCaptured": True, "sourceMatchesAnswer": True,
        "sourceFile": "source.html", "sourceSha256": source_sha,
        "replyFile": "reply.txt", "replySha256": reply_sha,
        "frameCount": 5, "frames": frames, "distinctFrameCount": len({f["sha256"] for f in frames}),
        "replayCaptured": True,
    }
    automated_review = {
        "method": "automated-instrumentation", "reviewer": "Qwen4MobileFrontendTest", "manualReviewRequired": True,
        "checks": {
            "inlineSvg": True, "htmlComplete": True, "normalFinished": True,
            "stableTwoVisibleFrames": True, "previewSourceMatchesAnswer": True,
            "previewFramesCaptured": 5, "previewDistinctFrames": 5, "previewReplayCaptured": True,
            "pelicanRidesBike": None, "wheelAndRiderMotion": None,
        },
    }
    resolved_first = "/data/user/0/com.muyuchat.mca/files/q4-lab/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf"
    record = {
        "protocol": "mca-q4-mobile-v1",
        "trial": trial,
        "runId": f"run-{role}",
        "requestId": f"req-{role}",
        "draftKind": acc.V3_KIND,
        "specType": acc.V3_KIND,
        "draftSha": MCA_SHA,
        "draftBytes": len(MCA_BYTES),
        "draftSha256": MCA_SHA,
        "width": 5, "cap": 32, "budget": 3072, "limit": 8192,
        "trace": False, "nativeDefaults": True,
        "features": 0, "hvx": 0, "experts": 0, "tilesSha256": "",
        "request": {
            "activity": "MainActivity", "backend": "LOCAL", "requestId": f"req-{role}",
            "draftKind": acc.V3_KIND, "specType": acc.V3_KIND, "specDraftNMax": 5,
            "cap": 32, "budget": 3072, "prompt": acc.PROMPT, "systemPrompt": acc.SYSTEM_PROMPT,
            "chatTemplateMode": "auto", "seed": 42, "nPredict": 8192, "stopWords": [],
            "tools": False, "memory": False, "webSearch": False, "fileContext": False, "agent": False,
        },
        "spec": {
            "draftKind": acc.V3_KIND, "specType": acc.V3_KIND, "effectiveSpecType": acc.V3_KIND,
            "width": 5, "effectiveWidth": 5, "cap": 32, "budget": 3072, "limit": 8192,
            "nCtx": 16384, "seed": 42, "temperature": 0.6, "topK": 20, "topP": 0.9,
            "minP": 0.0, "repeatPenalty": 1.05, "frequencyPenalty": 0.0,
            "mode": "OFF", "systemPrompt": acc.SYSTEM_PROMPT,
        },
        "assets": {
            "primary": {
                "asset": acc.PRIMARY_ASSET,
                "path": "/storage/emulated/0/Android/data/com.muyuchat.mca/files/q4exp1217/primary.bin",
                "resolvedPath": resolved_first, "bytes": acc.PRIMARY_BYTES, "sha256": PRIMARY_SHA,
            },
            "secondary": {
                "asset": acc.SECONDARY_ASSET,
                "path": "/storage/emulated/0/Android/data/com.muyuchat.mca/files/models/qwen4-35b-a3b/Qwen4-35B-A3B-UD-IQ1_S-00002-of-00002.gguf",
                "resolvedPath": "/data/user/0/com.muyuchat.mca/files/q4-lab/Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf",
                "bytes": acc.SECONDARY_BYTES, "sha256": SECONDARY_SHA,
            },
            "draft": {
                "kind": acc.V3_KIND, "asset": acc.V3_ASSET,
                "assetPath": "/storage/emulated/0/Android/data/com.muyuchat.mca/files/q4exp1217/candidate.bin",
                "internalName": acc.V3_INTERNAL,
                "internalPath": "/data/user/0/com.muyuchat.mca/files/q4-lab/draft-v3.mca",
                "bytes": len(MCA_BYTES), "sha256": MCA_SHA, "format": acc.V3_FORMAT, "headerHex": MCA_HEADER,
            },
        },
        "build": {
            "packageName": "com.muyuchat.mca", "versionName": "0.5.1-diag", "versionCode": 25,
            "debuggable": debug, "apkPath": "/data/app/com.muyuchat.mca/base.apk",
            "apkSha256": APK_SHA, "signerSha256": _sha(b"signer"),
            "testPackageName": "com.muyuchat.mca.test", "testVersionName": "0.5.1-diag",
            "testApkSha256": _sha(b"test apk"),
        },
        "device": {"manufacturer": "Xiaomi", "model": "fixture", "device": "fixture",
                   "androidRelease": "16", "sdkInt": 36, "abis": ["arm64-v8a"]},
        "model": {"id": model_id, "repoId": "local/McaQ4Lab", "revision": "q4lab-v1",
                  "sha256": PRIMARY_SHA, "path": resolved_first},
        "result": {
            "elapsedMs": elapsed_ns / 1e6, "elapsedNs": elapsed_ns, "uiEndMs": elapsed_ns / 1e6 - 10,
            "firstMs": 100, "firstVisibleMs": 900, "tokens": n, "appTokens": n, "metricTokens": n,
            "metricEstimated": False, "outputSha256": reply_sha, "wallTps": 1e9 * n / elapsed_ns,
            "decodeTps": 1e9 * n / (elapsed_ns * 0.9), "inlineSvg": True, "htmlEnd": True,
        },
        "events": {
            "t0Ns": t0, "t1Ns": t0 + elapsed_ns, "elapsedNs": elapsed_ns, "stableFrames": 2,
            "revisionsAfterStop": 0, "generationSequenceBefore": 0, "generationSequenceAfter": 1,
        },
        "native": {
            "completionTokens": n, "generationSequence": 1, "maxNewTokens": 8192, "nCtx": 16384,
            "nThreads": 6, "nThreadsBatch": 6, "nBatch": 512, "nUbatch": 32, "contextShifts": 0,
            "generationStopReason": "normal_finished",
            "effectiveConfig": {
                "moe_cache_mib": 3072, "n_ctx": 16384, "n_batch": 512, "n_ubatch": 32,
                "n_threads_batch": 6, "cache_reuse": 0, "moe_cache_elastic": True,
                "mmap": True, "mlock": False, "spec_type": acc.V3_KIND, "spec_draft_n_max": 5,
            },
            "htpExecutionEvidence": {"available": True, "batchesSubmitted": 100, "batchesCompleted": 100},
            "speculative": {"requested": True, "contextReady": True, "activeForRequest": True,
                            "draftedTokens": 500, "acceptedTokens": 200, "steps": 100,
                            "acceptanceRate": 0.4, "reason": ""},
            "moeCache": {"layers": 40},
        },
        "before": {"htpExecutionEvidence": {"available": True, "batchesSubmitted": 0, "batchesCompleted": 0}},
        "render": render,
        "review": automated_review,
        "api": api,
        "apiSha256": _sha(api_path.read_bytes()),
    }
    return record, {"review": manual, "api": api}


def build_batch(root: Path, *, n: int = 1000, elapsed_ns: int = 30_000_000_000, debug: bool = True) -> Path:
    root = Path(root)
    device = root / "device"
    retained = root / "retained"
    (root / "comparisons").mkdir(parents=True, exist_ok=True)
    device.mkdir(parents=True, exist_ok=True)
    retained.mkdir(parents=True, exist_ok=True)
    (retained / "candidate.pt").write_bytes(PT_BYTES)
    (retained / "candidate.json").write_bytes(CARD_BYTES)
    (retained / "candidate.mca").write_bytes(MCA_BYTES)
    export = {
        "format": "MCAV3MOBILE_EXPORT01", "export_format": acc.V3_FORMAT,
        "source": hashlib.sha256(PT_BYTES).hexdigest(), "native": MCA_SHA,
        "card": str(retained / "candidate.json"),
        "card_sha256": hashlib.sha256(CARD_BYTES).hexdigest(), "bytes": len(MCA_BYTES),
    }
    (retained / "export.json").write_text(json.dumps(export, indent=2), encoding="utf-8")
    protocol = {"protocol": "mca-q4-mobile-v1", "profile": "fixture", "note": "unit-test protocol"}
    protocol_path = root / "protocol.json"
    protocol_path.write_text(json.dumps(protocol, indent=2), encoding="utf-8")
    freeze = {
        "protocol": "mca-q4-mobile-v1",
        "frozen_at": "2026-12-19T16:00:00+08:00",
        "draft_sha256": MCA_SHA, "draft_bytes": len(MCA_BYTES),
        "width": 5, "cache_mib": 3072, "cap": 32, "limit": 8192, "seed": 42,
        "apk_sha256": APK_SHA, "target_sha256": PRIMARY_SHA, "target_secondary_sha256": SECONDARY_SHA,
        "protocol_sha256": _sha(protocol_path.read_bytes()),
        "draft_kind": acc.V3_KIND, "spec_type": acc.V3_KIND,
        "independent_weights": {
            "independent": True, "random_initialization": True,
            "competitor_weights_used": False, "competitor_trajectories_used": False,
        },
    }
    (root / "freeze.json").write_text(json.dumps(freeze, indent=2), encoding="utf-8")
    series = []
    for role in ROLES:
        run_dir = device / role
        run_dir.mkdir(parents=True, exist_ok=True)
        record, _ = make_run_record(role, run_dir, n=n, elapsed_ns=elapsed_ns, debug=debug)
        run_file = run_dir / "run.json"
        run_file.write_text(json.dumps(record), encoding="utf-8")
        series.append({"trial": record["trial"], "run_path": f"device/{role}",
                       "role": role, "run_sha256": _sha(run_file.read_bytes())})
    (device / "series.json").write_text(json.dumps(series, indent=2), encoding="utf-8")
    return root


def read_series(root: Path) -> list:
    return json.loads((Path(root) / "device" / "series.json").read_text(encoding="utf-8"))


def write_series(root: Path, series: list) -> None:
    (Path(root) / "device" / "series.json").write_text(json.dumps(series, indent=2), encoding="utf-8")


def mutate_run(root: Path, role: str, mutate) -> None:
    """Mutate a run record and refresh its series hash."""
    run_file = Path(root) / "device" / role / "run.json"
    record = json.loads(run_file.read_text(encoding="utf-8"))
    mutate(record)
    run_file.write_text(json.dumps(record), encoding="utf-8")
    series = read_series(root)
    for entry in series:
        if entry["role"] == role:
            entry["run_sha256"] = _sha(run_file.read_bytes())
    write_series(root, series)


def mutate_freeze(root: Path, mutate) -> None:
    path = Path(root) / "freeze.json"
    freeze = json.loads(path.read_text(encoding="utf-8"))
    mutate(freeze)
    path.write_text(json.dumps(freeze), encoding="utf-8")


def failed_names(summary: dict) -> list[str]:
    return [item["name"] for item in summary["checks"] if not item["ok"]]


class AcceptanceTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name) / "batch"
        build_batch(self.root)

    def tearDown(self):
        self._tmp.cleanup()

    # ---------------- pass and arithmetic ----------------
    def test_passing_series(self):
        summary = acc.evaluate(self.root)
        self.assertTrue(summary["pass"], failed_names(summary)[:15])
        self.assertEqual(summary["verdict"], "PASS")
        self.assertTrue(summary["speed_pass"] and summary["animation_pass"])
        self.assertTrue(summary["independent_weights_pass"] and summary["runtime_pass"])
        self.assertTrue(summary["api_pass"] and summary["protocol_pass"] and summary["identity_pass"])
        self.assertEqual(len(summary["runs"]), 4)
        self.assertEqual(summary["aggregate"]["sum_tokens"], 4000)
        self.assertEqual(summary["aggregate"]["sum_elapsed_ns"], 120_000_000_000)
        self.assertAlmostEqual(summary["aggregate"]["pooled_tps"], 33.333333333333336, places=9)
        self.assertTrue(summary["aggregate"]["all_rounds_strict"])
        self.assertEqual(summary["p2_evidence"]["status"], "NOT_RUN")
        self.assertFalse(summary["release_tested"])  # diagnostic build is debuggable
        self.assertEqual(summary["retained"]["candidate_mca"], str((self.root / "retained" / "candidate.mca").resolve()))

    def test_release_tested_flag_when_non_debuggable(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = build_batch(Path(tmp) / "batch", debug=False)
            summary = acc.evaluate(root)
            self.assertTrue(summary["release_tested"])
            self.assertTrue(summary["pass"])

    def test_historical_reference_and_h1_cannot_pass(self):
        reference = acc._historical_reference()
        self.assertAlmostEqual(reference["wallTps"], 13.63794, places=4)
        self.assertTrue(reference["matchesDocumentedWithin1e-4"])
        self.assertFalse(reference["strict_gt_20"])
        self.assertFalse(reference["passesAcceptance"])
        # Rewrite every run to an old H1-like DFlash2 record (missing new evidence fields).
        for role in ROLES:
            run_dir = self.root / "device" / role
            for name in ("api.json", "review.json", "frame0.png", "frame1.png", "frame2.png", "frame3.png", "frame4.png"):
                (run_dir / name).unlink()
            old = {
                "protocol": "mca-q4-mobile-v1", "trial": f"h1_{role}", "requestId": f"h1req-{role}",
                "draftKind": "draft-dflash2", "draftSha256": "bd4bf359b94162a51afc369074a8707f099ec5fbfb8876dc8f1eed5b2c71b8e2",
                "cap": 32, "budget": 3072, "width": 5, "limit": 8192,
                "result": {"tokens": 4222, "appTokens": 4222, "metricTokens": 4222, "metricEstimated": False,
                           "elapsedMs": 309577.531, "elapsedNs": 309577531000,
                           "wallTps": 13.637940668245719, "firstVisibleMs": 100, "inlineSvg": True, "htmlEnd": True,
                           "outputSha256": _sha(b"h1")},
                "events": {"t0Ns": 1000, "t1Ns": 1000 + 309577531000, "stableFrames": 2},
                "native": {"completionTokens": 4222, "generationSequence": 1, "maxNewTokens": 8192,
                           "generationStopReason": "normal_finished", "speculative": {"activeForRequest": True}},
            }
            (run_dir / "run.json").write_text(json.dumps(old), encoding="utf-8")
        series = read_series(self.root)
        for entry, role in zip(series, ROLES):
            entry["trial"] = f"h1_{role}"
            entry["run_sha256"] = _sha((self.root / "device" / role / "run.json").read_bytes())
        write_series(self.root, series)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["speed_pass"])
        self.assertFalse(summary["independent_weights_pass"])
        self.assertEqual(summary["verdict"], "FAIL")
        self.assertFalse(summary["historical_reference"]["strict_gt_20"])
        self.assertEqual(summary["aggregate"]["rounds"], 4)

    # ---------------- strict > 20 boundary ----------------
    def test_exact_boundary_equal_20_fails(self):
        # 1e9 * 600 == 20 * 30e9 exactly: must fail the strict comparison.
        for role in ROLES:
            mutate_run(self.root, role, lambda record: _set_tokens_and_elapsed(record, 600, 30_000_000_000))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["speed_pass"])
        self.assertEqual(summary["aggregate"]["sum_tokens"], 2400)
        self.assertTrue(all(not run["strict_gt_20"] for run in summary["runs"]))
        self.assertTrue(any("strict_gt_20" in name for name in failed_names(summary)))

    def test_one_tps_above_boundary_passes(self):
        for role in ROLES:
            mutate_run(self.root, role, lambda record: _set_tokens_and_elapsed(record, 601, 30_000_000_000))
        summary = acc.evaluate(self.root)
        self.assertTrue(summary["speed_pass"], failed_names(summary)[:15])
        self.assertTrue(summary["pass"])
        self.assertGreater(summary["runs"][0]["tps"], 20.0)

    def test_one_round_at_boundary_fails_aggregate(self):
        mutate_run(self.root, "heat", lambda record: _set_tokens_and_elapsed(record, 600, 30_000_000_000))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["speed_pass"])
        self.assertFalse(summary["pass"])
        self.assertEqual([run["strict_gt_20"] for run in summary["runs"]], [True, True, True, False])
        self.assertGreater(summary["aggregate"]["pooled_tps"], 20.0)  # pooled still >20, each round still required
        self.assertFalse(summary["aggregate"]["all_rounds_strict"])

    def test_below_20_fails(self):
        for role in ROLES:
            mutate_run(self.root, role, lambda record: _set_tokens_and_elapsed(record, 500, 30_000_000_000))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["speed_pass"])
        self.assertLess(summary["aggregate"]["pooled_tps"], 20.0)

    # ---------------- missing / estimated / duplicates / hashes ----------------
    def test_missing_evidence_fails(self):
        cases = [
            ("api", "api.json", "api_pass"),
            ("animation", "review.json", "animation_pass"),
            ("animation", "frame2.png", "animation_pass"),
            ("independent", "retained/export.json", "independent_weights_pass"),
            ("independent", "retained/candidate.mca", "independent_weights_pass"),
        ]
        for group, relative, gate in cases:
            with self.subTest(relative=relative), tempfile.TemporaryDirectory() as tmp:
                root = build_batch(Path(tmp) / "batch")
                if relative.startswith("retained/"):
                    (root / relative).unlink()
                else:
                    (root / "device" / "fresh2" / relative).unlink()
                summary = acc.evaluate(root)
                self.assertFalse(summary["pass"])
                self.assertFalse(summary[gate], f"{gate} unexpectedly passed without {relative}")
                self.assertFalse(summary["verdict"] == "PASS")

    def test_missing_series_fails_without_crashing(self):
        (self.root / "device" / "series.json").unlink()
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["identity_pass"])
        self.assertIn("series.present", failed_names(summary))

    def test_estimated_tokens_fail(self):
        mutate_run(self.root, "fresh3", lambda record: record["result"].update({"metricEstimated": True}))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["speed_pass"])
        self.assertFalse(summary["pass"])
        self.assertTrue(any("not_estimated" in name for name in failed_names(summary)))
        # A native-side estimate flag is rejected too.
        mutate_run(self.root, "fresh3", lambda record: record["result"].update({"metricEstimated": False}))
        mutate_run(self.root, "heat", lambda record: record["native"].update({"completionTokensEstimated": True}))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertTrue(any("not_estimated" in name for name in failed_names(summary)))

    def test_token_count_mismatch_fails(self):
        mutate_run(self.root, "fresh1", lambda record: record["result"].update({"appTokens": record["result"]["appTokens"] - 1}))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["speed_pass"])
        self.assertTrue(any("counts_equal" in name for name in failed_names(summary)))

    def test_duplicate_request_id_fails(self):
        def duplicate(record):
            record["requestId"] = "req-fresh1"
            record["request"]["requestId"] = "req-fresh1"
        mutate_run(self.root, "fresh2", duplicate)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["identity_pass"])
        self.assertTrue(any("request_id_unique" in name for name in failed_names(summary)))

    def test_duplicate_trial_and_run_dir_fail(self):
        series = read_series(self.root)
        series[1]["trial"] = series[0]["trial"]
        series[1]["run_path"] = series[0]["run_path"]
        write_series(self.root, series)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        names = failed_names(summary)
        self.assertTrue(any("trial_matches" in name or "trial_unique" in name for name in names), names)
        self.assertTrue(any("run_path_unique" in name for name in names), names)

    def test_run_path_escape_rejected(self):
        series = read_series(self.root)
        series[0]["run_path"] = "../outside"
        write_series(self.root, series)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertTrue(any("run_path" in name for name in failed_names(summary)))

    def test_hash_mismatch_fails(self):
        series = read_series(self.root)
        series[0]["run_sha256"] = "0" * 64
        write_series(self.root, series)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertTrue(any("run_sha256" in name for name in failed_names(summary)))
        # restore and tamper with a raw run after the series was recorded
        series[0]["run_sha256"] = _sha((self.root / "device" / "fresh1" / "run.json").read_bytes())
        write_series(self.root, series)
        run_file = self.root / "device" / "fresh1" / "run.json"
        run_file.write_text(run_file.read_text(encoding="utf-8") + " ", encoding="utf-8")
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertTrue(any("run_sha256" in name for name in failed_names(summary)))

    def test_freeze_mismatch_fails(self):
        original = (self.root / "freeze.json").read_text(encoding="utf-8")
        for mutate in (
            lambda freeze: freeze.update({"width": 3}),
            lambda freeze: freeze.update({"draft_sha256": "0" * 64}),
            lambda freeze: freeze.update({"apk_sha256": "0" * 64}),
            lambda freeze: freeze.update({"protocol_sha256": "0" * 64}),
            lambda freeze: freeze.update({"independent_weights": {**freeze["independent_weights"], "competitor_weights_used": True}}),
        ):
            with self.subTest(mutate=mutate):
                (self.root / "freeze.json").write_text(original, encoding="utf-8")
                mutate_freeze(self.root, mutate)
                summary = acc.evaluate(self.root)
                self.assertFalse(summary["pass"])
                self.assertFalse(summary["identity_pass"] and summary["independent_weights_pass"])

    def test_missing_freeze_fails(self):
        (self.root / "freeze.json").unlink()
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["identity_pass"])

    def test_automated_review_must_be_true(self):
        mutate_run(self.root, "fresh2", lambda record: record["review"]["checks"].update({"previewReplayCaptured": False}))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["animation_pass"])

    def test_manual_review_required(self):
        manual = self.root / "device" / "heat" / "review.json"
        data = json.loads(manual.read_text(encoding="utf-8"))
        data["checks"]["wheelAndRiderMotion"] = False
        manual.write_text(json.dumps(data), encoding="utf-8")
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["animation_pass"])

    def test_v3_usage_required(self):
        mutate_run(self.root, "fresh1", lambda record: record["native"]["speculative"].update({"acceptedTokens": 0}))
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["independent_weights_pass"])
        self.assertFalse(summary["runtime_pass"])

    def test_dflash2_run_cannot_pass_independent_weights(self):
        def degrade(record):
            record["draftKind"] = "draft-dflash2"
            record["specType"] = "draft-dflash2"
            record["spec"]["specType"] = "draft-dflash2"
            record["native"]["effectiveConfig"]["spec_type"] = "draft-dflash2"
        mutate_run(self.root, "fresh1", degrade)
        summary = acc.evaluate(self.root)
        self.assertFalse(summary["pass"])
        self.assertFalse(summary["independent_weights_pass"])

    # ---------------- optional evidence ----------------
    def test_p2_evidence_status(self):
        path = self.root / "comparisons" / "p2-paired.json"
        path.write_text(json.dumps({"format": "MCAV3PAIRED01", "verdict": "STABLE_ADVANTAGE", "blind_eligible": True}), encoding="utf-8")
        summary = acc.evaluate(self.root)
        self.assertEqual(summary["p2_evidence"]["status"], "PASS")
        path.write_text(json.dumps({"format": "MCAV3PAIRED01", "verdict": "IMPROVEMENT_INSUFFICIENT_EVIDENCE", "blind_eligible": True}), encoding="utf-8")
        summary = acc.evaluate(self.root)
        self.assertEqual(summary["p2_evidence"]["status"], "INSUFFICIENT")
        path.write_text(json.dumps({"format": "MCAV3PAIRED01", "verdict": "STABLE_ADVANTAGE", "blind_eligible": False}), encoding="utf-8")
        summary = acc.evaluate(self.root)
        self.assertEqual(summary["p2_evidence"]["status"], "NOT_BLIND")
        self.assertTrue(summary["pass"])  # P2 evidence is reported separately

    # ---------------- CLI ----------------
    def test_cli_writes_independent_summary_and_exit_codes(self):
        raw_before = {role: _sha((self.root / "device" / role / "run.json").read_bytes()) for role in ROLES}
        code = acc.main(["--batch", str(self.root)])
        self.assertEqual(code, 0)
        out = self.root / "device" / "acceptance-summary.json"
        self.assertTrue(out.is_file())
        summary = json.loads(out.read_text(encoding="utf-8"))
        self.assertEqual(summary["format"], acc.SUMMARY_FORMAT)
        self.assertEqual(summary["verdict"], "PASS")
        for role in ROLES:
            self.assertEqual(_sha((self.root / "device" / role / "run.json").read_bytes()), raw_before[role])
        # No overwrite without explicit permission.
        before = out.read_bytes()
        code = acc.main(["--batch", str(self.root)])
        self.assertEqual(code, 2)
        self.assertEqual(out.read_bytes(), before)
        # Raw evidence names cannot be used as summary output.
        run_json = self.root / "device" / "fresh1" / "run.json"
        raw_hash = _sha(run_json.read_bytes())
        code = acc.main(["--batch", str(self.root), "--out", str(run_json), "--overwrite-summary"])
        self.assertEqual(code, 2)
        self.assertEqual(_sha(run_json.read_bytes()), raw_hash)
        # A failed series returns 1 and still writes its independent summary.
        failing = self.root / "device" / "fresh2" / "review.json"
        failing.unlink()
        code = acc.main(["--batch", str(self.root), "--overwrite-summary"])
        self.assertEqual(code, 1)
        self.assertEqual(json.loads(out.read_text(encoding="utf-8"))["verdict"], "FAIL")

    def test_cli_missing_series_writes_fail_summary(self):
        (self.root / "device" / "series.json").unlink()
        code = acc.main(["--batch", str(self.root)])
        self.assertEqual(code, 1)
        out = self.root / "device" / "acceptance-summary.json"
        self.assertTrue(out.is_file())
        self.assertEqual(json.loads(out.read_text(encoding="utf-8"))["verdict"], "FAIL")

    def test_cli_bad_batch_and_protected_output(self):
        self.assertEqual(acc.main(["--batch", str(self.root / "does-not-exist")]), 2)
        self.assertEqual(acc.main(["--batch", str(self.root), "--out", str(self.root / "device" / "series.json")]), 2)
        self.assertEqual(acc.main(["--batch", str(self.root), "--out", str(self.root / "device" / "x.txt")]), 2)

    def test_cli_overwrite_summary_allowed_only_for_summary(self):
        self.assertEqual(acc.main(["--batch", str(self.root)]), 0)
        out = self.root / "device" / "acceptance-summary.json"
        self.assertEqual(acc.main(["--batch", str(self.root), "--overwrite-summary"]), 0)
        # A non-summary JSON at the target path is never overwritten.
        foreign = self.root / "device" / "other.json"
        foreign.write_text(json.dumps({"hello": "raw"}), encoding="utf-8")
        self.assertEqual(acc.main(["--batch", str(self.root), "--out", str(foreign), "--overwrite-summary"]), 2)
        self.assertEqual(json.loads(foreign.read_text(encoding="utf-8")), {"hello": "raw"})


if __name__ == "__main__":
    unittest.main()
