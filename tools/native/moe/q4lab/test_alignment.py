"""Synthetic Q4_0 series. No hardware, native processes or real inference."""

from __future__ import annotations

import contextlib
import io
import json
import tempfile
import unittest
from unittest.mock import patch
from pathlib import Path

import acceptance
import alignment
import q40_counts as counters
import replay
from test_acceptance import (ROLES, _set_tokens_and_elapsed, _sha, build_batch, failed_names,
                             mutate_freeze, mutate_run, read_series, write_series)


def diagnostic(*, slots=1760, features=168, experts=55, indexed=True, version=6):
    tag = 0x304C3451 + (version << 24)
    body = [tag + 65536, features, 5, experts, 15 if indexed else 0, 13 if indexed else 0, 45, 20,
            3, 2, 3, 10, 360, 240, 240, 2400, 240, 2, 0, 0, 0, 0, 0, int(bool(features & 16)),
            0, 0, 0, 0, 3, 1, 7, 2]
    profile = bytes(replay.PROFILE.size) if features & 16 else b""
    return replay.H.pack(tag, 32, slots, 0, 0, 0) + replay.SUMMARY_V4.pack(*body) + profile


def traffic(hits, misses):
    return dict(hits=hits, misses=misses, uploadBytes=misses * counters.EXPERT_BYTES,
                transferWaitUs=1, planUs=2)


def cache_stats(budget, indexed, sustain):
    paged = budget > 4096
    n = 4 if paged else 0
    hints = 8 if paged and sustain else 0
    base = 1761 * counters.EXPERT_BYTES
    stats = dict.fromkeys(counters.PAGE_KEYS + counters.TILE_KEYS + counters.PREFETCH_KEYS, 0)
    stats.update(traffic(34000, 1500))
    stats.update(layers=40, slots=1760, totalExpertSlots=1760 + 44 * n, allocatedBytes=base,
                 victimBytes=0, totalExpertBytes=base + n * counters.PAGE_BYTES,
                 workerSignals=30, activeWorkers=3, passiveGraphs=100 if paged else 0,
                 lookaheadIssued=hints, lookaheadUsed=hints // 2, lookaheadBackoffs=0,
                 layerPages=[1] * n + [0] * (40 - n),
                 draftConvs=100, draftConvResiduals=80, verifyGdnHmx=0,
                 verify=dict(protocol=counters.HVX_PROTOCOL, grouped=20, fusedDown=50, gdn=30),
                 verifyReasons=dict(downCandidates=6, downAccepted=1, downLayout=1, downPattern=1,
                                    downKernel=1, downUses=1, downType=1, groupCandidates=4, groupAccepted=2,
                                    groupPattern=2, groupLayout=0, groupAlias=0))
    if paged:
        stats.update(pageLimit=min(120, (budget - 1734 - 8) // 44), pageCount=n, pageSlots=44 * n,
                     pageBytes=n * counters.PAGE_BYTES, pagePeakBytes=6 * counters.PAGE_BYTES,
                     pageGrows=6, pageShrinks=2, pageFills=12, pageHits=10, pageSubmissions=16,
                     singlePageSubmissions=0, verifyPageSubmissions=12, prefillPageSubmissions=4)
    if indexed:
        stats.update(tiledLayers=40, tileReads=14, tileGrouped=12, tilePrimed=32,
                     tiledBytes=12 * counters.EXPERT_BYTES)
    return stats


def make_alignment(root, *, kind=alignment.SUSTAIN, budget=6144, indexed=True, download=False,
                   width=5, features=168, experts=55):
    build_batch(root, n=300, elapsed_ns=12_000_000_000)
    sustain = kind == alignment.SUSTAIN
    asset = alignment.DRAFTS[kind]
    common = dict(features=features, experts=experts, hvx=5, width=width, tiles="indexed" if indexed else "0")
    digest = alignment.TILE_SHA if indexed else ""

    def set_freeze(freeze):
        freeze.pop("independent_weights")
        freeze.update(**common, cache_mib=budget, draft_kind=kind, draft_bytes=asset.size, draft_sha256=asset.sha,
                      spec_type=alignment.SPEC_TYPE, test_apk_sha256=_sha(b"test apk"), tiles_sha256=digest)

    def set_record(run):
        run.update(**common, budget=budget, nativeDefaults=False, draftKind=kind, specType=alignment.SPEC_TYPE,
                   draftSha256=asset.sha, draftSha=asset.sha, draftBytes=asset.size,
                   tilesSha256=digest, tilesBytes=alignment.TILE_BYTES if indexed else 0,
                   tilesAsset=alignment.TILE_NAME if indexed else "", before={"batchesCompleted": 0})
        for key in ("request", "spec"):
            run[key].update(draftKind=kind, specType=alignment.SPEC_TYPE, budget=budget)
        run["request"].update(specDraftNMax=width)
        run["spec"].update(width=width, effectiveWidth=width, effectiveSpecType=alignment.SPEC_TYPE)
        primary, secondary, draft = (run["assets"][key] for key in ("primary", "secondary", "draft"))
        external = primary["path"].removesuffix("q4exp1217/primary.bin")
        folder = primary["resolvedPath"].rsplit("/", 1)[0] + "/"
        internal = "dflash2.gguf"
        if download:
            folder = external + "models/" + "a" * 64 + "/"
            for part in (primary, secondary):
                part.update(path=folder + part["asset"], resolvedPath=folder + part["asset"])
            run["model"].update(repoId="example/qwen4", revision="main", path=primary["path"])
            internal = primary["asset"] + ".q4draft"
        draft.update(kind=kind, asset=asset.name, assetPath=external + "q4exp1217/" + asset.name,
                     internalName=internal, internalPath=folder + internal, bytes=asset.size,
                     sha256=asset.sha, format="GGUF", headerHex=asset.header)
        native = run["native"]
        native["effectiveConfig"].update(moe_cache_mib=budget, spec_type=alignment.SPEC_TYPE, spec_draft_n_max=width)
        native.update(temperature=.6, topK=20, topP=.9, minP=0, frequencyPenalty=0, repeatPenalty=1.05,
                      specType=alignment.SPEC_TYPE, specDraftNMax=width, enableThinking=False)
        histogram = [0] * 8
        histogram[width] = 100
        if sustain:
            histogram[width] -= 5
            histogram[width - 2] = 5
        drafted = 100 * width - (10 if sustain else 0)
        native["speculative"].update(draftedTokens=drafted, acceptanceRate=round(200 / drafted, 6))
        native["decodeTiming"] = dict(sustain=sustain, ioAdaptive=sustain, ioObservations=100 if sustain else 0,
                                      ioFallbacks=int(sustain), targetUs=65000, draftUs=1500, samplerSeed=42,
                                      proposedTokens=100 * width, trimmedTokens=10 if sustain else 0,
                                      trimmedSteps=5 if sustain else 0, widthSwitches=int(sustain),
                                      widthSteps=histogram, thermalRises=0, thermalGuard=0 if sustain else -1,
                                      sustainBrakes=0, prefillTraffic=traffic(0, 1000),
                                      decodeTraffic=traffic(34000, 500))
        native["moeCache"] = cache_stats(budget, indexed, sustain)

    mutate_freeze(root, set_freeze)
    for role in ROLES:
        mutate_run(root, role, set_record)
        path = root / "device" / role
        (path / "flags.bin").write_bytes(bytes((32, 0, 5, features, 5, experts)))
        (path / "lab.bin").write_bytes(diagnostic(features=features, experts=experts, indexed=indexed))


class AlignmentTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "series"
        self.trial = self.root / "device" / "fresh2"

    def evaluate(self):
        return acceptance.evaluate(self.root, profile="q40")

    def assertPass(self):
        summary = self.evaluate()
        self.assertTrue(summary["pass"], failed_names(summary))
        self.assertTrue(summary["alignment_pass"])
        self.assertEqual(summary["format"], alignment.SUMMARY_FORMAT)
        self.assertFalse(summary["independent_weights_pass"] or summary["release_tested"])
        self.assertNotIn("independent_weights_pass", summary["gates"])
        self.assertFalse(summary["retained"]["independent"])
        return summary

    def assertRejected(self, name):
        summary = self.evaluate()
        self.assertFalse(summary["pass"])
        self.assertIn(name, failed_names(summary))
        self.assertFalse(any("evaluator error" in item.get("detail", "") for item in summary["checks"]))

    def trial_failures(self, cases):
        raw = (self.trial / "run.json").read_text(encoding="utf-8")
        for expected, mutate in cases:
            with self.subTest(check=expected):
                def apply(run):
                    run.update(json.loads(raw))
                    mutate(run)
                mutate_run(self.root, "fresh2", apply)
                self.assertRejected("runs.fresh2." + expected)

    def test_indexed_sustain_download(self):
        make_alignment(self.root, budget=8192, width=7, experts=63, download=True)
        summary = self.assertPass()
        self.assertEqual(summary["requested"], dict(sustain=True, paging=True, indexed_tiles=True))
        evidence = summary["runs"][0]["alignment"]
        self.assertEqual(evidence["deployment"]["mode"], "download")
        self.assertEqual(evidence["cache"]["pageLimit"], 120)
        self.assertEqual(evidence["diagnostic"]["overlapped"], 2)
        self.assertEqual(evidence["timing"]["ioObservations"], 100)

    def test_fixed_paged_without_tiles(self):
        make_alignment(self.root, kind=alignment.FIXED, budget=4097, indexed=False, features=184)
        self.assertPass()

    def test_prefetch_stages_are_distinct_from_kernel_hints(self):
        make_alignment(self.root)
        states = {
            "fresh1": ("NOT_TRIGGERED", dict(tileHints=3)),
            "fresh2": ("QUEUED_ONLY", dict(prefetchQueued=1, prefetchStale=1)),
            "fresh3": ("COMPLETED_NO_HIT", dict(prefetchQueued=2, prefetchCompleted=2, prefetchStale=2)),
            "heat": ("HIT", dict(prefetchQueued=3, prefetchCompleted=2, prefetchHits=1,
                                 prefetchStale=2, pageRebalances=11)),
        }
        for role, (_, changes) in states.items():
            mutate_run(self.root, role, lambda r: r["native"]["moeCache"].update(changes))
        summary = self.assertPass()
        self.assertEqual(summary["prefetch"]["status_by_round"], {k: s for k, (s, _) in states.items()})
        self.assertEqual(summary["runs"][-1]["alignment"]["cache"]["pageRebalances"], 11)
        self.assertFalse(summary["prefetch"]["require_hit_per_round"])
        mutate_freeze(self.root, lambda f: f.update(require_prefetch_hit=True))
        self.assertRejected("runs.fresh3.prefetch.required_hit")
        self.assertNotIn("runs.heat.prefetch.required_hit", failed_names(self.evaluate()))

    def test_prefetch_hit_required_in_all_four_rounds(self):
        make_alignment(self.root)
        mutate_freeze(self.root, lambda f: f.update(require_prefetch_hit=True))
        for role in ROLES:
            mutate_run(self.root, role, lambda r: r["native"]["moeCache"].update(
                prefetchQueued=1, prefetchCompleted=1, prefetchHits=1))
        summary = self.assertPass()
        self.assertTrue(summary["prefetch"]["require_hit_per_round"])
        self.assertEqual(set(summary["prefetch"]["status_by_round"].values()), {"HIT"})
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(prefetchHits=0))
        self.assertRejected("runs.heat.prefetch.required_hit")

    def test_prefetch_rejections_can_precede_enqueue(self):
        make_alignment(self.root)
        mutate_run(self.root, "fresh1", lambda r: r["native"]["moeCache"].update(
            prefetchFailed=2, prefetchDropped=5, tileHints=2))
        self.assertEqual(self.assertPass()["prefetch"]["status_by_round"]["fresh1"], "REJECTED")

    def test_invalid_prefetch_counters_rejected(self):
        make_alignment(self.root)
        cases = [
            ("cache.counters", dict(pageRebalances=True)),
            ("pages.rebalanced", dict(pageRebalances=1501)),
            ("cache.counters", dict(prefetchDropped=-1)),
            ("cache.counters", dict(prefetchHits=1.0)),
            ("prefetch.lifecycle", dict(prefetchQueued=1, prefetchCompleted=2)),
            ("prefetch.lifecycle", dict(prefetchQueued=1, prefetchCompleted=0, prefetchHits=1)),
            ("prefetch.lifecycle", dict(prefetchQueued=1, prefetchCompleted=1, prefetchHits=1, prefetchStale=1)),
            ("prefetch.routing", dict(prefetchQueued=8, tileHints=1)),
            ("prefetch.routing", dict(prefetchQueued=1, prefetchCompleted=1, prefetchHits=1, lookaheadUsed=0)),
            ("prefetch.bytes", dict(prefetchQueued=1, prefetchCompleted=1, prefetchHits=1,
                                    tiledBytes=1500 * counters.EXPERT_BYTES)),
        ]
        self.trial_failures([(key, lambda r, fields=fields: r["native"]["moeCache"].update(fields))
                             for key, fields in cases] + [
            ("cache.counters", lambda r: r["native"]["moeCache"].pop("prefetchFailed")),
        ])

    def test_fixed_allows_no_prefetch_but_rejects_false_hits(self):
        make_alignment(self.root, kind=alignment.FIXED)
        self.assertEqual(set(self.assertPass()["prefetch"]["status_by_round"].values()), {"NOT_TRIGGERED"})
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(prefetchDropped=1))
        self.assertRejected("runs.heat.prefetch.policy")
        mutate_freeze(self.root, lambda f: f.update(require_prefetch_hit=True))
        self.assertRejected("freeze.require_prefetch_hit")

    def test_full_index_requires_an_external_pin(self):
        make_alignment(self.root)
        digest = "484409f4395f5d642135c448131bf67c765832f828e21111e5d886c5d39ea0dd"
        self.assertEqual(alignment.FULL_TILE_BYTES, 10_570_317_824)
        self.assertEqual(alignment.FULL_TILE_SHA, digest)
        mutate_freeze(self.root, lambda f: f.update(tiles="full", tiles_sha256=digest))
        for role in ROLES:
            def set_full(r):
                r.update(tiles="full", tilesBytes=10_570_317_824, tilesAsset="tiles-q40-full.bin",
                         tilesSha256=digest)
                r["native"]["moeCache"].update(tilePrimed=30720)
            mutate_run(self.root, role, set_full)
        with patch.object(alignment, "FULL_TILE_SHA", ""):
            self.assertRejected("freeze.tiles")
        self.assertTrue(self.assertPass()["requested"]["indexed_tiles"])
        self.trial_failures([
            ("tiles.identity", lambda r: r.update(tilesAsset=alignment.TILE_NAME)),
            ("tiles.identity", lambda r: r.update(tilesBytes=alignment.TILE_BYTES)),
            ("tiles.identity", lambda r: r.update(tilesSha256=alignment.TILE_SHA)),
            ("tiles.indexed", lambda r: r["native"]["moeCache"].update(tilePrimed=30721)),
        ])
        mutate_freeze(self.root, lambda f: f.update(cache_mib=4096))
        self.assertRejected("freeze.tiles")

    def test_full_index_rejects_self_attested_digest(self):
        make_alignment(self.root)
        digest = _sha(b"untrusted digest in both freeze and all rounds")
        mutate_freeze(self.root, lambda f: f.update(tiles="full", tiles_sha256=digest))
        for role in ROLES:
            mutate_run(self.root, role, lambda r: r.update(
                tiles="full", tilesSha256=digest, tilesAsset=alignment.FULL_TILE_NAME,
                tilesBytes=alignment.FULL_TILE_BYTES))
        self.assertRejected("freeze.tiles")
        self.assertRejected("runs.heat.tiles.identity")

    def test_sparse_index_maximum_and_explicit_boolean(self):
        make_alignment(self.root)
        mutate_run(self.root, "fresh1", lambda r: r["native"]["moeCache"].update(tilePrimed=961))
        self.assertRejected("runs.fresh1.tiles.indexed")
        for invalid in (0, 1, "false", None):
            mutate_freeze(self.root, lambda f: f.update(require_prefetch_hit=invalid))
            self.assertRejected("freeze.require_prefetch_hit")

    def test_controls_and_profile_isolation(self):
        make_alignment(self.root, kind=alignment.FIXED, budget=4096, indexed=False, experts=53)
        mutate_freeze(self.root, lambda f: f.update(version_code=25, version_name="0.5.1-diag"))
        self.assertEqual(self.assertPass()["requested"], dict(sustain=False, paging=False, indexed_tiles=False))
        self.assertFalse(acceptance.evaluate(self.root)["pass"])
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(pageSubmissions=1))
        self.assertRejected("runs.heat.pages.disabled")

    def test_v3_cannot_be_reclassified(self):
        build_batch(self.root)
        self.assertTrue(acceptance.evaluate(self.root)["pass"])
        self.assertRejected("freeze.draft_kind")
        with self.assertRaises(acceptance.AcceptanceError):
            acceptance.evaluate(self.root, profile="q4")

    def test_frozen_identity(self):
        make_alignment(self.root)
        original = (self.root / "freeze.json").read_text(encoding="utf-8")
        for key, bad, expected in [
            ("draft_kind", alignment.FIXED, "draft_asset"), ("draft_bytes", 1, "draft_asset"),
            ("cache_mib", 8193, "cache_mib"), ("cache_mib", 4096, "tiles"), ("cache_mib", 319, "cache_mib"),
            ("test_apk_sha256", None, "test_apk_sha256"), ("tiles_sha256", "", "tiles"),
            ("target_sha256", "1" * 64, "target_pair"), ("target_secondary_sha256", None, "target_pair"),
            ("independent_weights", {"independent": True}, "weights_origin"),
            ("independentWeights", {"independent": True}, "weights_origin"),
            ("width", 3, "q40_width"), ("features", 169, "q40_features"), ("cap", 8, "q40_cap"),
        ]:
            with self.subTest(field=key, value=bad):
                (self.root / "freeze.json").write_text(original, encoding="utf-8")
                mutate_freeze(self.root, lambda f: f.update({key: bad}))
                self.assertRejected("freeze." + expected)

    def test_draft_and_activity_substitutions(self):
        make_alignment(self.root, download=True)
        self.trial_failures([
            ("draft.identity", lambda r: r["assets"]["draft"].update(headerHex=alignment.DRAFTS[alignment.FIXED].header)),
            ("draft.identity", lambda r: r["assets"]["draft"].update(assetPath="/files/../files/q4exp1217/" +
                                                                     alignment.DRAFTS[alignment.SUSTAIN].name)),
            ("assets.draft.deployment", lambda r: r["assets"]["draft"].update(internalName="dflash2.gguf")),
            ("assets.target_paths", lambda r: r["assets"]["secondary"].update(resolvedPath="/other")),
            ("draft.request", lambda r: r["request"].update(draftKind=alignment.FIXED)),
            ("diagnostic_mode", lambda r: r.update(trace=True)),
            ("flags", lambda r: r.update(features=184)),
            ("tiles.identity", lambda r: r.update(tilesBytes=0)),
            ("tiles.identity", lambda r: r.pop("tiles")),
            ("tiles.identity", lambda r: r.update(tilesSha256="")),
            ("build.test_apk", lambda r: r["build"].update(testApkSha256="f" * 64)),
            ("real_frontend", lambda r: r["request"].update(activity="FakeActivity")),
            ("native_sampling", lambda r: r["native"].update(temperature=0)),
            ("native_config", lambda r: r["native"]["effectiveConfig"].pop("moe_cache_elastic")),
            ("htp.progress", lambda r: r["before"].update(batchesCompleted=100)),
        ])

    def test_q40_cannot_mix_registered_models(self):
        make_alignment(self.root, download=True)
        mutate_run(self.root, "heat", lambda r: r["model"].update(revision="other"))
        self.assertRejected("series.same_deployment")

    def test_terminal_zero_and_reclaimed_pages(self):
        make_alignment(self.root)
        def terminal(run):
            t = run["native"]["decodeTiming"]
            t["widthSteps"][0] = 1
            t.update(widthSwitches=2)
            _set_tokens_and_elapsed(run, 301, 12_000_000_000)
            c = run["native"]["moeCache"]
            c.update(pageCount=0, pageBytes=0, pageSlots=0, pageShrinks=6,
                     totalExpertSlots=c["slots"], totalExpertBytes=c["allocatedBytes"], layerPages=[0] * 40)
        mutate_run(self.root, "fresh2", terminal)
        self.assertPass()

    def test_mixed_pages_and_host_victims_rejected(self):
        make_alignment(self.root)
        def mixed(run):
            cache = run["native"]["moeCache"]
            cache.update(victimBytes=counters.EXPERT_BYTES)
            cache["totalExpertBytes"] += counters.EXPERT_BYTES
        mutate_run(self.root, "fresh1", mixed)
        self.assertRejected("runs.fresh1.pages.exercised")

    def test_invalid_native_counts(self):
        make_alignment(self.root)
        bad_cache = [
            ("cache.counters", {"pageBytes": False}), ("cache.counters", {"pageHits": -1}),
            ("pages.layers", {"layerPages": [0] * 39}), ("pages.layers", {"layerPages": [4] + [0] * 39}),
            ("pages.slots", {"pageSlots": 42}), ("pages.slots", {"pageShrinks": 0}),
            ("pages.peak", {"pagePeakBytes": 0}), ("pages.budget", {"pageLimit": 120}),
            ("pages.bytes", {"totalExpertBytes": 1}), ("pages.exercised", {"pageHits": 0}),
            ("pages.exercised", {"pageFills": 0}), ("pages.exercised", {"pageSubmissions": 0}),
            ("tiles.indexed", {"tiledFaults": 1}), ("tiles.indexed", {"tilePrimed": 0}),
            ("tiles.read", {"tileGrouped": 0}), ("tiles.read", {"tileReads": 0}),
            ("tiles.read", {"tiledBytes": 1}), ("cache.lookahead", {"lookaheadUsed": 9}),
            ("cache.workers", {"workerSignals": 0}), ("cache.workers", {"passiveGraphs": 0}),
            ("cache.upload", {"uploadBytes": 15}), ("verify.counters", {"verify": {}}),
        ]
        self.trial_failures([(key, lambda r, bad=bad: r["native"]["moeCache"].update(bad))
                             for key, bad in bad_cache])

    def test_verify_requires_executed_commands(self):
        make_alignment(self.root)
        self.trial_failures([
            ("verify.executed", lambda r, key=k: r["native"]["moeCache"]["verify"].update({key: 0}))
            for k in ("protocol", "fusedDown", "grouped", "gdn")
        ] + [
            ("verify.group_plans", lambda r: r["native"]["moeCache"]["verifyReasons"].update(groupAccepted=0)),
            ("verify.down_plans", lambda r: r["native"]["moeCache"]["verifyReasons"].update(downCandidates=1)),
        ])

    def test_page_submission_breakdown(self):
        make_alignment(self.root)
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(
            singlePageSubmissions=2, pageSubmissions=18))
        rows = self.assertPass()["runs"]
        self.assertEqual([r["alignment"]["cache"]["singlePageSubmissions"] for r in rows], [0, 0, 0, 2])
        self.trial_failures([
            ("pages.submissions", lambda r: r["native"]["moeCache"].update(pageSubmissions=17)),
            ("pages.phases", lambda r: r["native"]["moeCache"].update(
                verifyPageSubmissions=0, singlePageSubmissions=12)),
            ("pages.phases", lambda r: r["native"]["moeCache"].update(
                prefillPageSubmissions=0, singlePageSubmissions=4)),
        ])

    def test_page_disabled_includes_all_breakdown_counters(self):
        make_alignment(self.root, budget=4096, indexed=False)
        self.assertPass()
        self.trial_failures([
            ("pages.disabled", lambda r, key=k: r["native"]["moeCache"].update(
                pageSubmissions=1, **{key: 1})) for k in counters.PAGE_PHASE_KEYS
        ])

    def test_all_six_diagnostics_are_required_unsigned_integers(self):
        make_alignment(self.root)
        keys = ("singlePageSubmissions", "verifyPageSubmissions", "prefillPageSubmissions",
                "draftConvs", "draftConvResiduals", "verifyGdnHmx")
        self.trial_failures([
            ("cache.counters", lambda r, k=key: r["native"]["moeCache"].pop(k)) for key in keys
        ] + [
            ("cache.counters", lambda r, k=key, v=bad: r["native"]["moeCache"].update({k: v}))
            for key, bad in zip(keys, (False, -1, 1.0, "3", None, 2**64))
        ])

    def test_draft_convolution_fusion_requires_actual_residuals(self):
        make_alignment(self.root)
        mutate_run(self.root, "fresh1", lambda r: r["native"]["moeCache"].update(draftConvResiduals=0))
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(draftConvResiduals=100))
        caches = [r["alignment"]["cache"] for r in self.assertPass()["runs"]]
        self.assertEqual([c["draftResidualStatus"] for c in caches], ["NOT_FUSED", "PARTIAL", "PARTIAL", "FULL"])
        self.assertEqual([c["residualFusionExercised"] for c in caches], [False, True, True, True])
        self.trial_failures([
            ("draft.convolutions", lambda r: r["native"]["moeCache"].update(draftConvs=0, draftConvResiduals=0)),
            ("draft.convolutions", lambda r: r["native"]["moeCache"].update(draftConvResiduals=101)),
        ])

    def test_hmx_is_reported_separately_from_required_hvx(self):
        make_alignment(self.root, kind=alignment.FIXED, width=7)
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(verifyGdnHmx=11))
        rows = self.assertPass()["runs"]
        self.assertEqual(rows[0]["alignment"]["cache"]["verifyGdnStatus"], "HVX_ONLY")
        self.assertEqual(rows[-1]["alignment"]["cache"]["verifyGdnStatus"], "MIXED")
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"]["verify"].update(gdn=0))
        self.assertRejected("runs.heat.verify.executed")
        cache = self.evaluate()["runs"][-1]["alignment"]["cache"]
        self.assertEqual(cache["verifyGdnStatus"], "HMX_ONLY")
        self.assertEqual(cache["verifyGdnHmx"], 11)
        mutate_run(self.root, "heat", lambda r: r["native"]["moeCache"].update(verifyGdnHmx=0))
        self.assertRejected("runs.heat.verify.executed")
        self.assertEqual(self.evaluate()["runs"][-1]["alignment"]["cache"]["verifyGdnStatus"], "NOT_TRIGGERED")

    def test_previous_protocol_cannot_pass_new_counter_contract(self):
        make_alignment(self.root)
        self.assertEqual(counters.HVX_PROTOCOL, 0x48563504)
        mutate_run(self.root, "fresh3", lambda r: r["native"]["moeCache"]["verify"].update(protocol=0x48563503))
        self.assertRejected("runs.fresh3.verify.executed")

    def test_sustain_requires_real_window_observations(self):
        make_alignment(self.root)
        bad = [("draft.sustain_observed", {"ioObservations": 0}), ("draft.policy", {"sustain": False}),
               ("draft.sampler", {"samplerSeed": -1}), ("draft.trimmed", {"proposedTokens": 490}),
               ("draft.histogram", {"widthSteps": [True] * 8}), ("draft.timing", {"ioFallbacks": 1.0}),
               ("draft.verified", {"widthSteps": [0, 0, 0, 0, 0, 100, 0, 0]}),
               ("cache.decodeTraffic", {"decodeTraffic": None}),
               ("cache.phases", {"decodeTraffic": traffic(34000, 1500)})]
        self.trial_failures([(key, lambda r, fields=fields: r["native"]["decodeTiming"].update(fields))
                             for key, fields in bad] + [
            ("draft.delivered", lambda r: _set_tokens_and_elapsed(r, 305, 12_000_000_000)),
            ("draft.acceptance", lambda r: r["native"]["speculative"].update(acceptanceRate=1)),
        ])

    def test_fixed_is_not_adaptive(self):
        make_alignment(self.root, kind=alignment.FIXED, indexed=False)
        self.trial_failures([
            ("draft.fixed", lambda r: r["native"]["decodeTiming"].update(ioObservations=2)),
            ("draft.policy", lambda r: r["native"]["decodeTiming"].update(ioAdaptive=True)),
            ("tiles.disabled", lambda r: r["native"]["moeCache"].update(tiledBytes=1)),
        ])

    def test_binary_diagnostics_instead_of_flags_alone(self):
        make_alignment(self.root)
        raw = self.trial / "lab.bin"
        for data, check in [(diagnostic(version=5), "diag.class_lru"), (diagnostic(slots=42), "diag.class_lru"),
                            (diagnostic(indexed=False), "diag.tiles"), (diagnostic(experts=53), "diag.flags"),
                            (b"", "diag.available"), (bytes(152), "diag.available")]:
            raw.write_bytes(data)
            self.assertRejected("runs.fresh2." + check)
        raw.unlink()
        self.assertRejected("runs.fresh2.diag.available")

    def test_full_existing_gates_remain_required(self):
        make_alignment(self.root)
        mutate_run(self.root, "heat", lambda r: _set_tokens_and_elapsed(r, 300, 15_000_000_000))
        self.assertRejected("runs.heat.strict_gt_20")
        other = b"<html><body><svg><rect/></svg></body></html>"
        (self.trial / "source.html").write_bytes(other)
        mutate_run(self.root, "fresh2", lambda r: r["render"].update(sourceSha256=_sha(other)))
        self.assertRejected("runs.fresh2.source.verbatim")
        (self.trial / "review.json").unlink()
        (self.trial / "frame3.png").unlink()
        (self.trial / "api.json").unlink()
        self.assertFalse(self.evaluate()["animation_pass"])
        self.assertFalse(self.evaluate()["api_pass"])
        write_series(self.root, read_series(self.root)[:3])
        self.assertRejected("runs.heat.available")
        self.assertFalse(self.evaluate()["alignment_pass"])

    def test_output_is_separate_and_cannot_overwrite_v3(self):
        make_alignment(self.root)
        cli = ["--profile", "q40", "--batch", str(self.root)]
        v3_path = self.root / "device" / "acceptance-summary.json"
        v3_path.write_text(json.dumps({"format": acceptance.SUMMARY_FORMAT}), encoding="utf-8")
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(acceptance.main(cli), 0)
            self.assertEqual(acceptance.main(cli + ["--out", str(v3_path), "--overwrite-summary"]), 2)
        output = self.root / "device" / "q40-acceptance-summary.json"
        self.assertEqual(json.loads(output.read_text(encoding="utf-8"))["format"], alignment.SUMMARY_FORMAT)

    def test_page_history_not_inferred_from_static_replay(self):
        # One final zero-width EOG, recorded before spec_steps was advanced.
        self.trial.mkdir(parents=True)
        body = b"".join(replay.H.pack(2, i, 1, 0, 8, 123) + bytes(range(8)) for i in range(40))
        body += replay.H.pack(3, 0, 0, 0, 0, 0)
        header = diagnostic(indexed=False)
        data = replay.H.pack(0x364C3451, 32, 1760, len(body), 0, 1) + header[24:] + body
        (self.trial / "lab.bin").write_bytes(data)
        cache = dict(slots=1760, hits=0, misses=320, uploadBytes=320 * counters.EXPERT_BYTES,
                     pageLimit=90, pageGrows=3, pageHits=0)
        spec = dict(steps=0, acceptedTokens=0, draftedTokens=0)
        run = dict(native=dict(moeCache=cache, speculative=spec, completionTokens=1, decodeMs=100))
        (self.trial / "run.json").write_text(json.dumps(run), encoding="utf-8")
        with contextlib.redirect_stdout(io.StringIO()), patch.object(replay, "replay") as static:
            replay.main(self.trial)
            static.assert_not_called()
        report = json.loads((self.trial / "analysis.json").read_text(encoding="utf-8"))
        self.assertIsNone(report["reference_count_match"])
        self.assertEqual(report["page_counters"]["pageLimit"], 90)
        self.assertNotIn("modeled_decode_misses", report)


if __name__ == "__main__":
    unittest.main()
