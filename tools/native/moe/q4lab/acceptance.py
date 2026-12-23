"""Offline acceptance aggregator for the V3 (default) or Q4_0 3+1 phone series.

The explicit --profile q40 option checks a RadixArk derivative against
the Q4_0 recipe and native execution counters described in Q40.md. It
cannot satisfy the V3 independent-weights gate.

Reads ``<batch>/device/series.json`` (four completed trial directories in order:
``fresh1, fresh2, fresh3, heat``), the frozen ``freeze.json``/``protocol.json``,
each trial's raw ``run.json`` plus reply/source/frames/api/review files, and the
retained self-trained artifacts.  Writes a *separate* summary and never edits
raw evidence.

Public contract
---------------
``device/series.json`` is a JSON array of exactly four objects::

    {"trial": "v3_...", "run_path": "device/fresh1",
     "role": "fresh1", "run_sha256": "<sha256 of run.json>"}

``run_path`` must be relative to the batch directory, resolve inside it, point
to a distinct directory per round, and contain ``run.json``.  Roles must appear
in the order fresh1, fresh2, fresh3, heat.

``freeze.json`` (in the batch root) must contain at least::

    draft_sha256, width, cache_mib, apk_sha256, target_sha256, protocol_sha256

Optional but verified when present: draft_kind/spec_type (must be
``draft-mca-v3``), target_secondary_sha256 (defaults to the frozen baseline
second shard), limit, seed, cap, package_name, signer_sha256,
independent_weights{independent,random_initialization,
competitor_weights_used,competitor_trajectories_used}, retained_dir,
deploy_path/checkpoint_path/export_path, checkpoint_sha256, export_sha256.

The independent-weights gate additionally requires ``retained/candidate.mca``
(sha == freeze draft), ``retained/candidate.pt`` and ``retained/export.json``
whose deploy hash matches candidate.mca (and whose source checkpoint hash
matches candidate.pt when recorded), plus a training-card hash match when the
export records one.

Each trial directory must contain the raw files referenced by run.json:
``reply.txt``, ``source.html``, ``frame0.png`` … ``frame4.png``, ``api.json``,
``review.json`` (human visual review) and run.json's own ``render`` and
``review`` blocks.  The gate outputs are ``identity_pass``, ``protocol_pass``,
``speed_pass``, ``animation_pass``, ``api_pass``, ``runtime_pass``,
``independent_weights_pass``, plus informational ``p2_evidence`` and
``release_tested``.

Speed uses only the integer test ``1_000_000_000 * N > 20 * elapsedNs`` on the
unrounded ``elapsedNs = t1Ns - t0Ns``.  H1's documented arithmetic
(4,222 tokens / 309.577531 s = 13.63794 token/s, Code v2) is reported as a
historical reference only and can never pass.

Exit codes: 0 all gates pass; 1 evaluated, at least one gate failed; 2 usage or
unwritable-output error.  The summary is written even for failing series.
"""

from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import json
import math
import os
import re
import statistics
import sys
from pathlib import Path

if __package__:
    from . import alignment
else:
    import alignment

SUMMARY_FORMAT = "MCAV3ACCEPTANCE01"
REQUIRED_ROLES = ("fresh1", "fresh2", "fresh3", "heat")
GOAL_TPS = 20
GOAL_NUM = 20
GOAL_DEN_NS = 1_000_000_000
NS_PER_MS = 1_000_000

PRIMARY_SHA256 = "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"
SECONDARY_SHA256 = "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4"
PRIMARY_BYTES = 12922970208
SECONDARY_BYTES = 11520258240
PRIMARY_ASSET = "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf"
SECONDARY_ASSET = "Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf"
PROMPT = "创建一个HTML，内容是SVG绘制一个鹈鹕骑自行车的2D动画。"
SYSTEM_PROMPT = "你是一个有帮助的助手。"
PROTOCOL = "mca-q4-mobile-v1"
V3_KIND = "draft-mca-v3"
V3_INTERNAL = "draft-v3.mca"
V3_ASSET = "candidate.bin"
V3_FORMAT = "MCAPFX02"
V3_HEADER_HEX = "4d43415046583032"  # "MCAPFX02"

H1_TOKENS = 4222
H1_STEPS = 1242
H1_ELAPSED_MS = 309577.531
H1_WALL_TPS_DOCUMENTED = 13.63794

REQUIRED_FREEZE_KEYS = (
    "draft_sha256", "width", "cache_mib", "apk_sha256", "target_sha256", "protocol_sha256",
)
HASH_KEYS = ("draft_sha256", "apk_sha256", "target_sha256", "protocol_sha256",
             "target_secondary_sha256", "secondary_sha256", "shared_sha256", "signer_sha256")

REQUIRED_MANUAL_REVIEW = (
    "pelicanRidesBike",
    "wheelAndRiderMotion",
    "validHtml",
    "offlineNoDependencies",
    "restartWorks",
    "noTruncation",
    "appPreviewSourceMatch",
)
AUTOMATED_REVIEW_TRUE = (
    "inlineSvg", "htmlComplete", "normalFinished", "stableTwoVisibleFrames",
    "previewSourceMatchesAnswer", "previewReplayCaptured",
)

PROTECTED_OUTPUT_NAMES = {
    "run.json", "series.json", "freeze.json", "protocol.json", "api.json",
    "reply.txt", "source.html", "review.json",
}


class AcceptanceError(RuntimeError):
    """Usage or environment error (exit code 2)."""


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        while True:
            chunk = stream.read(4 * 1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def _load(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8-sig"))


def _is_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_num(value) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(value)


def _hex(value) -> str | None:
    if not isinstance(value, str):
        return None
    value = value.strip().lower()
    return value if re.fullmatch(r"[0-9a-f]{64}", value) else None


def _dict(value) -> dict:
    return value if isinstance(value, dict) else {}


def _close(actual, expected, *, rel: float = 1e-6, abs_tol: float = 1e-9) -> bool:
    if not _is_num(actual) or not _is_num(expected):
        return False
    return abs(float(actual) - float(expected)) <= max(abs_tol, rel * abs(float(expected)))


def _utc_now() -> str:
    return _dt.datetime.now(_dt.timezone.utc).isoformat()


class Checks:
    """Collects per-gate checks so failures are attributable, not just a boolean."""

    def __init__(self) -> None:
        self.items: list[dict] = []

    def add(self, group: str, name: str, ok: bool, detail=None) -> bool:
        item = {"group": group, "name": name, "ok": bool(ok)}
        if detail is not None and not ok:
            item["detail"] = str(detail)[:500]
        self.items.append(item)
        return bool(ok)

    def eq(self, group: str, name: str, actual, expected) -> bool:
        ok = actual == expected
        return self.add(group, name, ok, None if ok else f"expected={expected!r} actual={actual!r}")

    def group(self, group: str) -> dict:
        items = [item for item in self.items if item["group"] == group]
        return {
            "pass": bool(items) and all(item["ok"] for item in items),
            "total": len(items),
            "failed": sum(1 for item in items if not item["ok"]),
        }


def _mark_missing_run(checks: Checks, prefix: str, reason: str, groups) -> None:
    for group in groups:
        checks.add(group, f"{prefix}.available", False, reason)


def _resolve_run_path(batch: Path, raw) -> Path:
    if not isinstance(raw, str) or not raw.strip():
        raise ValueError("run_path is missing")
    if os.path.isabs(raw) or re.match(r"^[a-zA-Z]:", raw):
        raise ValueError("run_path must be relative to the batch directory")
    candidate = (batch / Path(raw.replace("\\", "/"))).resolve()
    try:
        candidate.relative_to(batch.resolve())
    except ValueError as error:
        raise ValueError("run_path escapes the batch directory") from error
    return candidate


def _model_context(run: dict) -> dict:
    assets = _dict(run.get("assets"))
    return {
        "build": _dict(run.get("build")),
        "model": _dict(run.get("model")),
        "primary": _dict(_dict(assets).get("primary")),
        "secondary": _dict(_dict(assets).get("secondary")),
        "draft": _dict(_dict(assets).get("draft")),
        "result": _dict(run.get("result")),
        "events": _dict(run.get("events")),
        "native": _dict(run.get("native")),
        "cfg": _dict(_dict(run.get("native")).get("effectiveConfig")),
        "spec": _dict(run.get("spec")),
        "request": _dict(run.get("request")),
        "render": _dict(run.get("render")),
        "review": _dict(run.get("review")),
        "api": _dict(run.get("api")),
        "speculative": _dict(_dict(run.get("native")).get("speculative")),
        "htp": _dict(_dict(run.get("native")).get("htpExecutionEvidence")),
        "moe_cache": _dict(_dict(run.get("native")).get("moeCache")),
    }


def _draft_sha(run: dict) -> str | None:
    ctx = _model_context(run)
    return _hex(ctx["draft"].get("sha256")) or _hex(run.get("draftSha")) or _hex(run.get("draftSha256"))


def _draft_bytes(run: dict) -> int | None:
    ctx = _model_context(run)
    for value in (ctx["draft"].get("bytes"), run.get("draftBytes")):
        if _is_int(value):
            return value
    return None


def _run_trial(run: dict) -> str:
    return str(run.get("trial", ""))


def _evaluate_run(checks: Checks, role: str, run: dict, run_dir: Path, *, freeze: dict,
                  f_ctx: dict, q40: bool = False) -> dict:
    prefix = f"runs.{role}"
    ctx = _model_context(run)
    build, model = ctx["build"], ctx["model"]
    primary, secondary, draft = ctx["primary"], ctx["secondary"], ctx["draft"]
    result, events, native, cfg = ctx["result"], ctx["events"], ctx["native"], ctx["cfg"]
    spec, request = ctx["spec"], ctx["request"]
    render, review, api = ctx["render"], ctx["review"], ctx["api"]
    speculative, htp, moe_cache = ctx["speculative"], ctx["htp"], ctx["moe_cache"]
    f_draft, f_target = f_ctx["draft"], f_ctx["target"]
    f_apk, f_width, f_cache, f_secondary = f_ctx["apk"], f_ctx["width"], f_ctx["cache"], f_ctx["secondary"]
    f_spec_type, f_kind = f_ctx["spec_type"], f_ctx["draft_kind"]
    f_limit, f_seed, f_cap = f_ctx["limit"], f_ctx["seed"], f_ctx["cap"]

    def add(group: str, name: str, ok, detail=None) -> bool:
        return checks.add(group, f"{prefix}.{name}", ok, detail)

    # ---------------- freeze / identity gate ----------------
    add("freeze", "build.present", bool(build), "run.build missing")
    add("freeze", "build.apk_sha256", _hex(build.get("apkSha256")) == f_apk and f_apk is not None,
        f"apk={build.get('apkSha256')} freeze={f_apk}")
    expected_pkg = f_ctx["package_name"]
    add("freeze", "build.package_name", build.get("packageName") == expected_pkg,
        f"package={build.get('packageName')} freeze={expected_pkg}")
    if f_ctx["signer"]:
        add("freeze", "build.signer_sha256", _hex(build.get("signerSha256")) == f_ctx["signer"],
            f"signer={build.get('signerSha256')}")
    for key, freeze_value in (("version_code", "version_code"), ("version_name", "version_name")):
        if freeze_value in freeze:
            field = {"version_code": "versionCode", "version_name": "versionName"}[key] if q40 else key
            add("freeze", f"build.{key}", build.get(field) == freeze[freeze_value],
                f"run={build.get(field)!r} freeze={freeze[freeze_value]!r}")

    add("freeze", "assets.primary", bool(primary), "run.assets.primary missing")
    add("freeze", "assets.primary.sha256", _hex(primary.get("sha256")) == f_target and f_target is not None,
        f"sha={primary.get('sha256')} freeze={f_target}")
    add("freeze", "assets.primary.bytes", primary.get("bytes") == PRIMARY_BYTES,
        f"bytes={primary.get('bytes')}")
    add("freeze", "assets.primary.asset", primary.get("asset") == PRIMARY_ASSET,
        f"asset={primary.get('asset')}")
    if not q40:
        add("freeze", "assets.primary.path", str(primary.get("path", "")).replace("\\", "/").endswith("q4exp1217/primary.bin"),
            f"path={primary.get('path')}")
    add("freeze", "assets.secondary", bool(secondary), "run.assets.secondary missing")
    add("freeze", "assets.secondary.sha256", _hex(secondary.get("sha256")) == f_secondary and f_secondary is not None,
        f"sha={secondary.get('sha256')} freeze={f_secondary}")
    add("freeze", "assets.secondary.bytes", secondary.get("bytes") == SECONDARY_BYTES,
        f"bytes={secondary.get('bytes')}")
    add("freeze", "assets.secondary.asset", secondary.get("asset") == SECONDARY_ASSET,
        f"asset={secondary.get('asset')}")
    add("freeze", "model.sha256", _hex(model.get("sha256")) == f_target and f_target is not None,
        f"sha={model.get('sha256')}")
    if not q40:
        add("freeze", "model.repo_revision", model.get("repoId") == "local/McaQ4Lab" and model.get("revision") == "q4lab-v1",
            f"repo={model.get('repoId')} revision={model.get('revision')}")
    if primary.get("resolvedPath") is not None and model.get("path") is not None:
        add("freeze", "model.path", model.get("path") == primary.get("resolvedPath"),
            f"model={model.get('path')} resolved={primary.get('resolvedPath')}")
    add("freeze", "assets.draft.sha256", bool(draft), "run.assets.draft missing")
    add("freeze", "assets.draft.sha", _draft_sha(run) == f_draft and f_draft is not None,
        f"draft={_draft_sha(run)} freeze={f_draft}")
    add("freeze", "assets.draft.sha_consistent",
        _hex(draft.get("sha256")) == _hex(run.get("draftSha")) == _hex(run.get("draftSha256")))
    draft_bytes = _draft_bytes(run)
    add("freeze", "assets.draft.bytes", _is_int(draft_bytes) and draft_bytes > 32, f"bytes={draft_bytes}")
    if "draft_bytes" in freeze:
        add("freeze", "assets.draft.bytes_frozen", draft_bytes == freeze.get("draft_bytes"),
            f"run={draft_bytes} freeze={freeze.get('draft_bytes')}")
    add("freeze", "assets.draft.kind", run.get("draftKind") == draft.get("kind") and isinstance(run.get("draftKind"), str),
        f"top={run.get('draftKind')!r} assets={draft.get('kind')!r}")
    if f_kind:
        add("freeze", "assets.draft.kind_frozen", run.get("draftKind") == f_kind,
            f"run={run.get('draftKind')!r} freeze={f_kind!r}")

    run_width, spec_width = run.get("width"), spec.get("width")
    eff_width = spec.get("effectiveWidth")
    cfg_width = cfg.get("spec_draft_n_max")
    add("freeze", "width", _is_int(f_width) and run_width == spec_width == request.get("specDraftNMax") == f_width,
        f"run={run_width} spec={spec_width} request={request.get('specDraftNMax')} freeze={f_width}")
    add("freeze", "width.effective", _is_int(f_width) and eff_width == f_width and cfg_width == f_width,
        f"spec={eff_width} native={cfg_width} freeze={f_width}")
    run_spec = run.get("specType")
    cfg_spec = cfg.get("spec_type")
    add("freeze", "spec_type", isinstance(run_spec, str) and run_spec == spec.get("specType") == spec.get("effectiveSpecType") == request.get("specType"),
        f"run={run_spec!r} spec={spec.get('specType')!r} eff={spec.get('effectiveSpecType')!r} req={request.get('specType')!r}")
    add("freeze", "spec_type.native", run_spec == cfg_spec and isinstance(run_spec, str),
        f"request={run_spec!r} native={cfg_spec!r}")
    if f_spec_type:
        add("freeze", "spec_type.frozen", run_spec == f_spec_type, f"run={run_spec!r} freeze={f_spec_type!r}")
    add("freeze", "budget", _is_int(f_cache) and run.get("budget") == spec.get("budget") == request.get("budget") == f_cache,
        f"run={run.get('budget')} spec={spec.get('budget')} req={request.get('budget')} freeze={f_cache}")
    add("freeze", "budget.native", _is_int(f_cache) and cfg.get("moe_cache_mib") == f_cache,
        f"native={cfg.get('moe_cache_mib')} freeze={f_cache}")
    expected_limit = f_limit if isinstance(f_limit, int) else 8192
    add("freeze", "limit", run.get("limit") == spec.get("limit") == request.get("nPredict") == expected_limit == native.get("maxNewTokens"),
        f"run={run.get('limit')} spec={spec.get('limit')} req={request.get('nPredict')} native={native.get('maxNewTokens')} freeze={expected_limit}")
    add("freeze", "cap", run.get("cap") == spec.get("cap") == request.get("cap") and run.get("cap") in (8, 32),
        f"run={run.get('cap')} spec={spec.get('cap')} req={request.get('cap')}")
    if f_cap is not None:
        add("freeze", "cap.frozen", run.get("cap") == f_cap, f"run={run.get('cap')} freeze={f_cap}")
    run_seed = spec.get("seed", request.get("seed"))
    add("freeze", "seed", run_seed == 42 and (not isinstance(f_seed, int) or run_seed == f_seed),
        f"run={run_seed} freeze={f_seed}")
    add("freeze", "protocol", run.get("protocol") == PROTOCOL, f"run={run.get('protocol')!r}")
    if not q40:
        add("freeze", "production_mode", run.get("nativeDefaults") is True and run.get("trace") in (False, None),
            f"nativeDefaults={run.get('nativeDefaults')!r} trace={run.get('trace')!r}")
    add("freeze", "request_id", isinstance(run.get("requestId"), str) and run.get("requestId") == request.get("requestId") and bool(run.get("requestId")),
        f"top={run.get('requestId')!r} request={request.get('requestId')!r}")

    # ---------------- protocol gate ----------------
    add("protocol", "prompt", request.get("prompt") == PROMPT and spec.get("systemPrompt") == SYSTEM_PROMPT,
        "prompt/system prompt differ from the frozen baseline")
    add("protocol", "system_prompt", request.get("systemPrompt") == SYSTEM_PROMPT, f"system={request.get('systemPrompt')!r}")
    add("protocol", "chat_template", request.get("chatTemplateMode") == "auto", f"template={request.get('chatTemplateMode')!r}")
    add("protocol", "tools_off", request.get("tools") is False and request.get("agent") is False,
        f"tools={request.get('tools')!r} agent={request.get('agent')!r}")
    add("protocol", "context_off", request.get("memory") is False and request.get("webSearch") is False and request.get("fileContext") is False,
        "memory/webSearch/fileContext must be false")
    add("protocol", "stop_words_empty", request.get("stopWords") == [], f"stopWords={request.get('stopWords')!r}")
    add("protocol", "reasoning_off", spec.get("mode") == "OFF", f"mode={spec.get('mode')!r}")
    add("protocol", "temperature", _close(spec.get("temperature"), 0.6, abs_tol=1e-6), f"temperature={spec.get('temperature')!r}")
    add("protocol", "top_k", spec.get("topK") == 20, f"topK={spec.get('topK')!r}")
    add("protocol", "top_p", _close(spec.get("topP"), 0.9, abs_tol=1e-6), f"topP={spec.get('topP')!r}")
    add("protocol", "min_p", _close(spec.get("minP"), 0.0, abs_tol=1e-9), f"minP={spec.get('minP')!r}")
    add("protocol", "repeat_penalty", _close(spec.get("repeatPenalty"), 1.05, abs_tol=1e-6), f"repeatPenalty={spec.get('repeatPenalty')!r}")
    add("protocol", "frequency_penalty", _close(spec.get("frequencyPenalty"), 0.0, abs_tol=1e-9), f"frequencyPenalty={spec.get('frequencyPenalty')!r}")
    add("protocol", "n_ctx", spec.get("nCtx") == 16384 and cfg.get("n_ctx") == 16384 and native.get("nCtx") == 16384,
        f"spec={spec.get('nCtx')} cfg={cfg.get('n_ctx')} native={native.get('nCtx')}")
    add("protocol", "threads", native.get("nThreads") == 6 and native.get("nThreadsBatch") == 6 and cfg.get("n_threads_batch") == 6,
        f"nThreads={native.get('nThreads')} batch={native.get('nThreadsBatch')} cfg={cfg.get('n_threads_batch')}")
    add("protocol", "batch", cfg.get("n_batch") == 512 and cfg.get("n_ubatch") == 32 and native.get("nBatch") == 512 and native.get("nUbatch") == 32,
        f"n_batch={cfg.get('n_batch')} n_ubatch={cfg.get('n_ubatch')} native={native.get('nBatch')}/{native.get('nUbatch')}")
    add("protocol", "cache_reuse", cfg.get("cache_reuse") == 0, f"cache_reuse={cfg.get('cache_reuse')!r}")
    if "moe_cache_elastic" in cfg:
        add("protocol", "cache_elastic", cfg.get("moe_cache_elastic") is True, f"moe_cache_elastic={cfg.get('moe_cache_elastic')!r}")
    if "mmap" in cfg:
        add("protocol", "mmap", cfg.get("mmap") is True and cfg.get("mlock") is False,
            f"mmap={cfg.get('mmap')!r} mlock={cfg.get('mlock')!r}")
    add("protocol", "expert_cache_layers", moe_cache.get("layers") == 40, f"layers={moe_cache.get('layers')!r}")
    if "contextShifts" in native:
        add("protocol", "no_context_shift", native.get("contextShifts") == 0, f"contextShifts={native.get('contextShifts')!r}")

    # ---------------- token accounting gate ----------------
    n = native.get("completionTokens")
    tokens_ok = (
        _is_int(n) and n > 0
        and result.get("tokens") == n and result.get("appTokens") == n and result.get("metricTokens") == n
    )
    add("tokens", "counts_equal", tokens_ok,
        f"native={n!r} tokens={result.get('tokens')!r} app={result.get('appTokens')!r} metric={result.get('metricTokens')!r}")
    add("tokens", "not_estimated", result.get("metricEstimated") is False
        and result.get("estimated") in (None, False)
        and native.get("completionTokensEstimated") in (None, False)
        and native.get("estimated") in (None, False),
        f"metricEstimated={result.get('metricEstimated')!r}")
    add("tokens", "normal_finished", native.get("generationStopReason") == "normal_finished",
        f"reason={native.get('generationStopReason')!r}")
    add("tokens", "below_limit", _is_int(n) and _is_int(native.get("maxNewTokens")) and n < native.get("maxNewTokens"),
        f"n={n!r} maxNewTokens={native.get('maxNewTokens')!r}")
    add("tokens", "stable_frames", events.get("stableFrames") == 2 and _is_num(result.get("firstVisibleMs")) and result.get("firstVisibleMs") > 0,
        f"stableFrames={events.get('stableFrames')!r} firstVisibleMs={result.get('firstVisibleMs')!r}")
    seq_before, seq_after = events.get("generationSequenceBefore"), events.get("generationSequenceAfter")
    add("tokens", "generation_sequence", _is_int(seq_before) and _is_int(seq_after) and seq_after > seq_before
        and native.get("generationSequence") == seq_after,
        f"before={seq_before!r} after={seq_after!r} native={native.get('generationSequence')!r}")

    # ---------------- speed gate (integer strict comparison) ----------------
    t0, t1 = events.get("t0Ns"), events.get("t1Ns")
    elapsed_ns = (t1 - t0) if _is_int(t0) and _is_int(t1) else None
    add("speed", "elapsed_ns", elapsed_ns is not None and elapsed_ns > 0, f"t0={t0!r} t1={t1!r}")
    if elapsed_ns is not None:
        add("speed", "result_elapsed_ns", result.get("elapsedNs") == elapsed_ns and events.get("elapsedNs") in (None, elapsed_ns),
            f"result={result.get('elapsedNs')!r} events={events.get('elapsedNs')!r} derived={elapsed_ns}")
        expected_ms = elapsed_ns / NS_PER_MS
        add("speed", "elapsed_ms", _close(result.get("elapsedMs"), expected_ms, rel=1e-9, abs_tol=1e-3),
            f"elapsedMs={result.get('elapsedMs')!r} expected={expected_ms!r}")
        expected_tps = GOAL_DEN_NS * n / elapsed_ns if _is_int(n) else None
        add("speed", "wall_tps_crosscheck", _close(result.get("wallTps"), expected_tps, rel=1e-6, abs_tol=1e-9),
            f"wallTps={result.get('wallTps')!r} expected={expected_tps!r}")
        strict = _is_int(n) and (GOAL_DEN_NS * n > GOAL_NUM * elapsed_ns)
        add("speed", "strict_gt_20",
            strict,
            f"N={n!r} elapsedNs={elapsed_ns}: {GOAL_DEN_NS * n if _is_int(n) else None} <= {GOAL_NUM * elapsed_ns}")
    else:
        strict = False
    add("speed", "stable_frames", events.get("stableFrames") == 2, f"stableFrames={events.get('stableFrames')!r}")

    # ---------------- animation / render / manual review gate ----------------
    add("animation", "inline_svg", result.get("inlineSvg") is True, "result.inlineSvg is not true")
    add("animation", "html_end", result.get("htmlEnd") is True, "result.htmlEnd is not true")
    add("animation", "below_limit", _is_int(n) and _is_int(run.get("limit")) and n < run.get("limit"),
        f"n={n!r} limit={run.get('limit')!r}")
    add("animation", "stable_visible", events.get("stableFrames") == 2 and _is_num(result.get("firstVisibleMs")) and result.get("firstVisibleMs") > 0,
        "stable two-frame visible ending not recorded")
    add("animation", "render.present", bool(render), "run.render missing")
    reply_path = run_dir / "reply.txt"
    source_path = run_dir / "source.html"
    add("animation", "reply_file", reply_path.is_file() and reply_path.stat().st_size > 0, str(reply_path))
    add("animation", "source_file", source_path.is_file() and source_path.stat().st_size > 0, str(source_path))
    if reply_path.is_file() and source_path.is_file():
        reply_text = reply_path.read_text(encoding="utf-8", errors="replace")
        source_text = source_path.read_text(encoding="utf-8", errors="replace")
        add("animation", "reply_sha", _hex(render.get("replySha256")) == _sha256(reply_path) == _hex(result.get("outputSha256")),
            f"render={render.get('replySha256')} actual={_sha256(reply_path)} result={result.get('outputSha256')}")
        add("animation", "source_sha", _hex(render.get("sourceSha256")) == _sha256(source_path),
            f"render={render.get('sourceSha256')} actual={_sha256(source_path)}")
        add("animation", "source_matches_answer", render.get("sourceMatchesAnswer") is True and render.get("sourceCaptured") in (True, None),
            f"sourceMatchesAnswer={render.get('sourceMatchesAnswer')!r}")
        add("animation", "source_html_complete", "<svg" in source_text.lower() and "</html>" in source_text.lower() and "</svg>" in source_text.lower(),
            "source.html lacks inline SVG or closing HTML")
        add("animation", "reply_html_complete", "<svg" in reply_text.lower() and "</html>" in reply_text.lower(),
            "reply.txt lacks inline SVG or closing HTML")
    add("animation", "replay_captured", render.get("replayCaptured") is True, "replayCaptured is not true")
    frames = render.get("frames")
    frame_hashes: list[str] = []
    frame_indices: list[int] = []
    frames_ok = isinstance(frames, list) and len(frames) >= 3
    add("animation", "frames.count", frames_ok, f"frames={len(frames) if isinstance(frames, list) else frames!r}")
    if isinstance(frames, list):
        for index, frame in enumerate(frames):
            if not isinstance(frame, dict):
                add("animation", f"frames[{index}].object", False, "frame is not an object")
                continue
            name = frame.get("file")
            safe = isinstance(name, str) and name and Path(name).name == name and name not in (".", "..")
            frame_path = run_dir / name if safe else None
            exists = bool(frame_path and frame_path.is_file())
            actual = _sha256(frame_path) if exists else None
            ok = exists and _hex(frame.get("sha256")) == actual
            add("animation", f"frames[{index}].file", ok, f"file={name!r} expected={frame.get('sha256')} actual={actual}")
            if exists and actual:
                frame_hashes.append(actual)
            if _is_int(frame.get("index")):
                frame_indices.append(frame["index"])
    distinct = len(set(frame_hashes))
    add("animation", "frames.distinct", distinct >= 2, f"distinct hashes={distinct}")
    add("animation", "frames.indices", len(set(frame_indices)) >= 3 and all(i in frame_indices for i in (0, 1, 2))
        and any(i >= 3 for i in frame_indices), f"indices={frame_indices}")
    if _is_int(render.get("distinctFrameCount")):
        add("animation", "frames.distinct_recorded", render.get("distinctFrameCount") == distinct,
            f"recorded={render.get('distinctFrameCount')} actual={distinct}")
    if _is_int(render.get("frameCount")):
        add("animation", "frames.count_recorded", render.get("frameCount") == len(frames or []),
            f"recorded={render.get('frameCount')} actual={len(frames or [])}")

    auto_checks = _dict(review.get("checks"))
    add("animation", "review.automated_present", bool(auto_checks), "run.review.checks missing")
    for key in AUTOMATED_REVIEW_TRUE:
        add("animation", f"review.automated.{key}", auto_checks.get(key) is True, f"{key}={auto_checks.get(key)!r}")
    add("animation", "review.automated.frames", _is_int(auto_checks.get("previewFramesCaptured")) and auto_checks.get("previewFramesCaptured") >= 3
        and _is_int(auto_checks.get("previewDistinctFrames")) and auto_checks.get("previewDistinctFrames") >= 2,
        f"frames={auto_checks.get('previewFramesCaptured')!r} distinct={auto_checks.get('previewDistinctFrames')!r}")

    manual_path = run_dir / "review.json"
    add("animation", "review.manual_file", manual_path.is_file(), str(manual_path))
    if manual_path.is_file():
        try:
            manual = _load(manual_path)
        except Exception as error:  # noqa: BLE001 - recorded as a failed check
            manual = None
            add("animation", "review.manual_json", False, str(error))
        else:
            add("animation", "review.manual_json", isinstance(manual, dict), "review.json is not an object")
        manual = manual if isinstance(manual, dict) else {}
        add("animation", "review.manual_reviewer", isinstance(manual.get("reviewer"), str) and bool(manual.get("reviewer", "").strip()),
            "reviewer missing")
        add("animation", "review.manual_method", isinstance(manual.get("method"), str) and bool(manual.get("method", "").strip()),
            "method missing")
        manual_checks = _dict(manual.get("checks"))
        for key in REQUIRED_MANUAL_REVIEW:
            add("animation", f"review.manual.{key}", manual_checks.get(key) is True, f"{key}={manual_checks.get(key)!r}")
        evidence = manual.get("evidence")
        evidence_ok = isinstance(evidence, list) and bool(evidence)
        if evidence_ok:
            for item in evidence:
                if not isinstance(item, str) or not item:
                    evidence_ok = False
                    break
                candidate = (run_dir / item).resolve()
                try:
                    candidate.relative_to(run_dir.resolve())
                except ValueError:
                    evidence_ok = False
                    break
                if not candidate.is_file():
                    evidence_ok = False
                    break
        add("animation", "review.manual_evidence", evidence_ok, f"evidence={evidence!r}")

    # ---------------- API gate ----------------
    api_file = run_dir / "api.json"
    add("api", "api.present", bool(api), "run.api missing")
    add("api", "api.file", api_file.is_file(), str(api_file))
    if api_file.is_file():
        try:
            api_disk = _load(api_file)
        except Exception as error:  # noqa: BLE001
            api_disk = None
            add("api", "api.file_json", False, str(error))
        add("api", "api.sha", _hex(run.get("apiSha256")) == _sha256(api_file), f"recorded={run.get('apiSha256')} actual={_sha256(api_file)}")
        add("api", "api.matches_record", isinstance(api_disk, dict) and api_disk == api, "api.json differs from run.api")
    add("api", "unauthenticated_401", api.get("unauthenticated") == 401, f"unauthenticated={api.get('unauthenticated')!r}")
    add("api", "authenticated_200", api.get("authenticated") == 200, f"authenticated={api.get('authenticated')!r}")
    add("api", "same_load", api.get("sameLoad") is True, f"sameLoad={api.get('sameLoad')!r}")
    add("api", "nonempty", api.get("nonempty") is True, f"nonempty={api.get('nonempty')!r}")
    api_tokens = api.get("completionTokens")
    add("api", "tokens", _is_int(api_tokens) and 1 <= api_tokens <= 32, f"completionTokens={api_tokens!r}")
    add("api", "htp_batches", _is_int(api.get("htpBatches")) and api.get("htpBatches") > 0, f"htpBatches={api.get('htpBatches')!r}")
    add("api", "terminal", api.get("terminal") == "normal_finished", f"terminal={api.get('terminal')!r}")
    add("api", "sequence", _is_int(api.get("previousSequence")) and _is_int(api.get("generationSequence"))
        and api.get("generationSequence") > api.get("previousSequence")
        and _is_int(native.get("generationSequence")) and api.get("generationSequence") > native.get("generationSequence"),
        f"prev={api.get('previousSequence')!r} seq={api.get('generationSequence')!r} run={native.get('generationSequence')!r}")
    if "modelId" in api:
        add("api", "model_id", api.get("modelId") == model.get("id"), f"api={api.get('modelId')!r} run={model.get('id')!r}")

    # ---------------- runtime (target/HTP + active draft) gate ----------------
    add("runtime", "htp.available", htp.get("available") is True, f"available={htp.get('available')!r}")
    add("runtime", "htp.completed", _is_int(htp.get("batchesCompleted")) and htp.get("batchesCompleted") > 0,
        f"batchesCompleted={htp.get('batchesCompleted')!r}")
    submitted = htp.get("batchesSubmitted")
    if _is_int(submitted):
        add("runtime", "htp.submitted", submitted >= htp.get("batchesCompleted", 0), f"submitted={submitted} completed={htp.get('batchesCompleted')}")
    add("runtime", "speculative.context_ready", speculative.get("contextReady") is True, "contextReady is not true")
    add("runtime", "speculative.active", speculative.get("activeForRequest") is True, "activeForRequest is not true")
    if "requested" in speculative:
        add("runtime", "speculative.requested", speculative.get("requested") is True, "requested is not true")
    drafted_tokens, accepted_tokens, spec_steps = speculative.get("draftedTokens"), speculative.get("acceptedTokens"), speculative.get("steps")
    add("runtime", "speculative.drafted", _is_int(drafted_tokens) and drafted_tokens > 0 and _is_int(spec_steps) and spec_steps > 0,
        f"draftedTokens={drafted_tokens!r} steps={spec_steps!r}")
    add("runtime", "speculative.accepted", _is_int(accepted_tokens) and accepted_tokens > 0, f"acceptedTokens={accepted_tokens!r}")

    # ---------------- profile-specific evidence ----------------
    profile_evidence = {}
    if q40:
        profile_evidence["alignment"] = alignment.validate_run(add, run, run_dir, ctx, freeze)
    else:
        _check_v3_usage(add, run, run_spec, draft, speculative)

    tps = (GOAL_DEN_NS * n / elapsed_ns) if (_is_int(n) and elapsed_ns) else None
    ok = all(item["ok"] for item in checks.items if item["name"].startswith(prefix + "."))
    return {
        "role": role,
        "trial": _run_trial(run),
        "run_dir": str(run_dir),
        "n": n if _is_int(n) else None,
        "elapsedNs": elapsed_ns,
        "tps": tps,
        "strict_gt_20": bool(strict),
        "draftedTokens": drafted_tokens if _is_int(drafted_tokens) else None,
        "acceptedTokens": accepted_tokens if _is_int(accepted_tokens) else None,
        "rounds": spec_steps if _is_int(spec_steps) else None,
        "debuggable": build.get("debuggable") if isinstance(build.get("debuggable"), bool) else None,
        "ok": ok,
        **profile_evidence,
    }


def _check_v3_usage(add, run, run_spec, draft, speculative):
    add("independent", "draft_kind", run.get("draftKind") == V3_KIND, f"draftKind={run.get('draftKind')!r}")
    add("independent", "spec_type", run_spec == V3_KIND, f"specType={run_spec!r}")
    add("independent", "format", draft.get("format") == V3_FORMAT, f"format={draft.get('format')!r}")
    header = draft.get("headerHex")
    add("independent", "header", isinstance(header, str) and header.lower().startswith(V3_HEADER_HEX) and len(header) >= 64,
        f"headerHex={header!r}")
    add("independent", "internal_name", draft.get("internalName") == V3_INTERNAL, f"internalName={draft.get('internalName')!r}")
    add("independent", "asset_name", draft.get("asset") == V3_ASSET and str(draft.get("assetPath", "")).replace("\\", "/").endswith("q4exp1217/" + V3_ASSET),
        f"asset={draft.get('asset')!r} path={draft.get('assetPath')!r}")
    drafted, accepted, steps = speculative.get("draftedTokens"), speculative.get("acceptedTokens"), speculative.get("steps")
    add("independent", "usage", _is_int(drafted) and drafted > 0 and _is_int(steps) and steps > 0,
        f"draftedTokens={drafted!r} steps={steps!r}")
    add("independent", "accepted", _is_int(accepted) and accepted > 0, f"acceptedTokens={accepted!r}")


def _evaluate_retained(checks: Checks, batch: Path, freeze: dict, f_ctx: dict) -> dict:
    """Independent training/export chain and freeze-declared independence flags."""

    def add(name: str, ok, detail=None) -> bool:
        return checks.add("independent", f"independent.{name}", ok, detail)

    iw = _dict(freeze.get("independent_weights") or freeze.get("independentWeights"))
    add("freeze_block", bool(iw), "freeze.independent_weights missing")
    add("self_trained", iw.get("independent") is True or iw.get("self_trained") is True or iw.get("independent_self_trained") is True,
        f"independent={iw.get('independent')!r} self_trained={iw.get('self_trained')!r}")
    add("random_initialization", iw.get("random_initialization") is True or iw.get("random_init") is True,
        f"random_initialization={iw.get('random_initialization')!r}")
    add("competitor_weights_unused", iw.get("competitor_weights_used") is False, f"competitor_weights_used={iw.get('competitor_weights_used')!r}")
    add("competitor_trajectories_unused", iw.get("competitor_trajectories_used") is False,
        f"competitor_trajectories_used={iw.get('competitor_trajectories_used')!r}")

    retained = Path(freeze.get("retained_dir") or "retained")
    if not retained.is_absolute():
        retained = batch / retained

    def pick(keys: tuple[str, ...], default_name: str) -> Path:
        for key in keys:
            value = freeze.get(key)
            if isinstance(value, str) and value.strip():
                path = Path(value.replace("\\", "/"))
                return path if path.is_absolute() else batch / path
        return retained / default_name

    mca = pick(("candidate_mca_path", "deploy_path", "deploy_file"), "candidate.mca")
    pt = pick(("candidate_pt_path", "checkpoint_path", "checkpoint_file"), "candidate.pt")
    export_path = pick(("export_path", "export_json_path"), "export.json")
    add("retained_mca", mca.is_file(), str(mca))
    add("retained_checkpoint", pt.is_file(), str(pt))
    add("retained_export", export_path.is_file(), str(export_path))
    if mca.is_file():
        actual = _sha256(mca)
        add("retained_mca_sha", actual == f_ctx["draft"] and f_ctx["draft"] is not None,
            f"retained={actual} freeze={f_ctx['draft']}")
        try:
            header = mca.read_bytes()[:8]
        except OSError as error:
            add("retained_mca_header", False, str(error))
        else:
            add("retained_mca_header", header == V3_FORMAT.encode("ascii"), f"header={header!r}")
        if "draft_bytes" in freeze:
            add("retained_mca_bytes", mca.stat().st_size == freeze.get("draft_bytes"),
                f"retained={mca.stat().st_size} freeze={freeze.get('draft_bytes')}")
    if pt.is_file() and freeze.get("checkpoint_sha256"):
        add("retained_checkpoint_sha", _sha256(pt) == _hex(freeze.get("checkpoint_sha256")),
            f"retained={_sha256(pt)} freeze={freeze.get('checkpoint_sha256')}")
    if export_path.is_file():
        if freeze.get("export_sha256"):
            add("retained_export_sha", _sha256(export_path) == _hex(freeze.get("export_sha256")),
                f"retained={_sha256(export_path)} freeze={freeze.get('export_sha256')}")
        try:
            export = _load(export_path)
            add("retained_export_json", isinstance(export, dict), "export.json is not an object")
        except Exception as error:  # noqa: BLE001
            export = {}
            add("retained_export_json", False, str(error))
        export = export if isinstance(export, dict) else {}
        # Two equivalent receipt layouts are accepted:
        #  * export_v3_mobile.py: format=MCAV3MOBILE_EXPORT01, export_format=MCAPFX02
        #  * legacy export_prefix.py: format=MCAPFX02
        receipt_format = export.get("format")
        layout_format = export.get("export_format") or (
            receipt_format if receipt_format in ("MCAPFX01", "MCAPFX02") else None
        )
        add("retained_export_format", layout_format == V3_FORMAT,
            f"format={receipt_format!r} export_format={export.get('export_format')!r}")
        deploy_hash = _hex(export.get("native") or export.get("deploy_sha256") or export.get("mca_sha256") or export.get("draft_sha256"))
        add("retained_export_deploy_sha", deploy_hash == f_ctx["draft"] and f_ctx["draft"] is not None,
            f"export={deploy_hash} freeze={f_ctx['draft']}")
        source_expected = _hex(export.get("source") or export.get("checkpoint_sha256") or export.get("source_checkpoint_sha256"))
        if source_expected is not None:
            add("retained_export_source", pt.is_file() and _sha256(pt) == source_expected,
                f"export={source_expected} checkpoint={_sha256(pt) if pt.is_file() else None}")
        else:
            add("retained_export_source", bool(freeze.get("checkpoint_sha256")),
                "export records no source checkpoint hash and freeze has no checkpoint_sha256")
        card_expected = _hex(export.get("card_sha256") or export.get("training_card_sha256"))
        if card_expected is None:
            card_expected = _hex(export.get("card"))
        if card_expected is not None:
            found = sorted(str(p.name) for p in retained.glob("*.json") if p.name != export_path.name and _sha256(p) == card_expected)
            add("retained_export_card", bool(found), f"no retained json matches card sha {card_expected}")
            if found:
                try:
                    card_doc = _load(retained / found[0])
                except Exception as error:  # noqa: BLE001
                    card_doc = {}
                    add("retained_card_json", False, str(error))
                card_doc = card_doc if isinstance(card_doc, dict) else {}
                if card_doc:
                    init_text = str(card_doc.get("initialization", ""))
                    add("retained_card_random_init",
                        "random" in init_text.lower() and card_doc.get("parent_checkpoint") is None,
                        f"initialization={init_text!r} parent_checkpoint={card_doc.get('parent_checkpoint')!r}")
                    add("retained_card_competitors",
                        card_doc.get("competitor_weights_used") is False
                        and card_doc.get("competitor_trajectories_used") is False,
                        f"competitor_weights_used={card_doc.get('competitor_weights_used')!r} "
                        f"competitor_trajectories_used={card_doc.get('competitor_trajectories_used')!r}")
                    for key in ("blind_used", "holdout_used"):
                        if key in card_doc:
                            add(f"retained_card_{key}", card_doc.get(key) is False, f"{key}={card_doc.get(key)!r}")
                    if "weights_sha256" in card_doc and pt.is_file():
                        add("retained_card_weights", card_doc.get("weights_sha256") == _sha256(pt),
                            f"card={card_doc.get('weights_sha256')} checkpoint={_sha256(pt)}")
        if "bytes" in export and _is_int(export.get("bytes")) and "draft_bytes" in freeze:
            add("retained_export_bytes", export.get("bytes") == freeze.get("draft_bytes"),
                f"export={export.get('bytes')} freeze={freeze.get('draft_bytes')}")
    runtime_proof = None
    proof_path = iw.get("runtime_proof_path") or freeze.get("runtime_proof_path")
    if isinstance(proof_path, str) and proof_path.strip():
        runtime_proof = Path(proof_path.replace("\\", "/"))
        if not runtime_proof.is_absolute():
            runtime_proof = batch / runtime_proof
        add("runtime_proof_file", runtime_proof.is_file(), str(runtime_proof))
        expected = _hex(iw.get("runtime_proof_sha256") or freeze.get("runtime_proof_sha256"))
        if expected and runtime_proof.is_file():
            add("runtime_proof_sha", _sha256(runtime_proof) == expected, f"actual={_sha256(runtime_proof)} expected={expected}")
    return {
        "retained_dir": str(retained),
        "candidate_mca": str(mca),
        "candidate_pt": str(pt),
        "export": str(export_path),
        "runtime_proof": str(runtime_proof) if runtime_proof else None,
    }


def _freeze_context(freeze: dict) -> dict:
    def pick(*keys, default=None):
        for key in keys:
            if key in freeze:
                return freeze[key]
        return default

    draft_kind = pick("draft_kind", "draftKind")
    return {
        "draft": _hex(pick("draft_sha256", "draftSha256", "draftSha")),
        "target": _hex(pick("target_sha256", "targetSha256")),
        "secondary": _hex(pick("target_secondary_sha256", "secondary_sha256", "shared_sha256")) or SECONDARY_SHA256,
        "apk": _hex(pick("apk_sha256", "apkSha256")),
        "width": pick("width"),
        "cache": pick("cache_mib", "cacheMib", "budget"),
        "protocol": _hex(pick("protocol_sha256", "protocolSha256")),
        "spec_type": pick("spec_type", "specType"),
        "draft_kind": draft_kind if isinstance(draft_kind, str) else None,
        "limit": pick("limit", "output_limit"),
        "seed": pick("seed"),
        "cap": pick("cap"),
        "signer": _hex(pick("signer_sha256", "signerSha256")),
        "package_name": pick("package_name", "application_id", default="com.muyuchat.mca"),
    }


def _p2_evidence(batch: Path, freeze: dict, explicit: str | None) -> dict:
    freeze_expected = _hex(freeze.get("p2_paired_sha256"))
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    else:
        for key in ("p2_paired_path", "p2_evidence_path"):
            value = freeze.get(key)
            if isinstance(value, str) and value.strip():
                path = Path(value.replace("\\", "/"))
                candidates.append(path if path.is_absolute() else batch / path)
        comparisons = batch / "comparisons"
        preferred = comparisons / "p2-paired.json"
        if preferred not in candidates:
            candidates.append(preferred)
        if comparisons.is_dir():
            candidates += sorted(comparisons.glob("*.json"))
    seen = set()
    for path in candidates:
        resolved = path.resolve()
        if resolved in seen or not path.is_file():
            continue
        seen.add(resolved)
        try:
            data = _load(path)
        except Exception:  # noqa: BLE001
            continue
        if not isinstance(data, dict) or data.get("format") != "MCAV3PAIRED01":
            continue
        actual = _sha256(path)
        pinned_ok = True
        detail = None
        if freeze_expected is not None:
            pinned_ok = actual == freeze_expected
            if not pinned_ok:
                detail = f"sha256 {actual} != frozen {freeze_expected}"
        blind = data.get("blind_eligible") is True
        verdict = data.get("verdict")
        if not pinned_ok:
            status = "FAIL"
        elif not blind:
            status = "NOT_BLIND"
        elif verdict == "STABLE_ADVANTAGE":
            status = "PASS"
        elif verdict == "IMPROVEMENT_INSUFFICIENT_EVIDENCE":
            status = "INSUFFICIENT"
        elif verdict == "NO_IMPROVEMENT":
            status = "NO_ADVANTAGE"
        else:
            status = "INVALID"
        return {
            "status": status,
            "path": str(resolved),
            "sha256": actual,
            "verdict": verdict,
            "blind_eligible": blind,
            "freeze_pin_ok": pinned_ok if freeze_expected is not None else None,
            "detail": detail,
            "note": "P2 evidence is reported separately and is not part of the 20 token/s series gates.",
        }
    return {"status": "NOT_RUN", "reason": "no MCAV3PAIRED01 comparison found in comparisons/",
            "note": "Report host P2 advantage separately from the 3+1 phone speed acceptance."}


def _historical_reference() -> dict:
    elapsed_ns = int(round(H1_ELAPSED_MS * NS_PER_MS))
    wall_tps = GOAL_DEN_NS * H1_TOKENS / elapsed_ns
    strict = GOAL_DEN_NS * H1_TOKENS > GOAL_NUM * elapsed_ns
    return {
        "label": "H1 documented arithmetic reference (Code v2, width 5) - NOT acceptance evidence",
        "source": "handoff 08 and baseline-reconciliation.json (original run.json absent from this workspace)",
        "tokens": H1_TOKENS,
        "steps": H1_STEPS,
        "elapsedMs": H1_ELAPSED_MS,
        "elapsedNs": elapsed_ns,
        "wallTps": wall_tps,
        "documentedWallTps": H1_WALL_TPS_DOCUMENTED,
        "matchesDocumentedWithin1e-4": abs(wall_tps - H1_WALL_TPS_DOCUMENTED) < 1e-4,
        "strict_gt_20": strict,
        "passesAcceptance": False,
        "note": "Historical counterexample only; it must never pass this acceptance program.",
    }


def _aggregate(runs: list[dict]) -> dict:
    valid = [run for run in runs if _is_int(run.get("n")) and _is_int(run.get("elapsedNs")) and run.get("elapsedNs") > 0]
    if not valid:
        return {"rounds": 0, "complete": False, "all_rounds_strict": False}
    tokens = sum(run["n"] for run in valid)
    elapsed_ns = sum(run["elapsedNs"] for run in valid)
    tps_values = [GOAL_DEN_NS * run["n"] / run["elapsedNs"] for run in valid]
    return {
        "rounds": len(valid),
        "complete": len(valid) == len(REQUIRED_ROLES),
        "sum_tokens": tokens,
        "sum_elapsed_ns": elapsed_ns,
        "sum_elapsed_ms": elapsed_ns / NS_PER_MS,
        "pooled_tps": GOAL_DEN_NS * tokens / elapsed_ns,
        "min_tps": min(tps_values),
        "max_tps": max(tps_values),
        "mean_tps": statistics.fmean(tps_values),
        "median_tps": statistics.median(tps_values),
        "tps_each": tps_values,
        "goal_tps": GOAL_TPS,
        "strict": True,
        "all_rounds_strict": len(valid) == len(REQUIRED_ROLES) and all(run.get("strict_gt_20") for run in valid),
        "formula": "1000 * sum(N) / sum(elapsedMs) = 1e9 * sum(N) / sum(elapsedNs)",
    }


def evaluate(batch, freeze_path=None, protocol_path=None, p2_paired_path=None, *, profile="v3") -> dict:
    if profile not in ("v3", "q40"):
        raise AcceptanceError(f"Unsupported acceptance profile: {profile}")
    q40 = profile == "q40"
    profile_group = "alignment" if q40 else "independent"
    run_groups = ("freeze", "protocol", "tokens", "speed", "animation", "api", "runtime", profile_group)
    batch = Path(batch).resolve()
    if not batch.is_dir():
        raise AcceptanceError(f"batch directory not found: {batch}")
    checks = Checks()
    freeze_file = Path(freeze_path).resolve() if freeze_path else batch / "freeze.json"
    protocol_file = Path(protocol_path).resolve() if protocol_path else batch / "protocol.json"

    freeze: dict = {}
    freeze_ok = False
    try:
        loaded = _load(freeze_file)
        if isinstance(loaded, dict):
            freeze = loaded
            freeze_ok = True
    except Exception as error:  # noqa: BLE001
        checks.add("freeze", "freeze.present", False, f"{freeze_file}: {error}")
    else:
        checks.add("freeze", "freeze.present", freeze_ok, f"{freeze_file} is not a JSON object")
    f_ctx = _freeze_context(freeze)

    for key in REQUIRED_FREEZE_KEYS:
        value = freeze.get(key, freeze.get({"draft_sha256": "draftSha256", "apk_sha256": "apkSha256",
                                           "target_sha256": "targetSha256", "protocol_sha256": "protocolSha256"}.get(key, key)))
        if key in ("draft_sha256", "apk_sha256", "target_sha256", "protocol_sha256"):
            checks.add("freeze", f"freeze.{key}", _hex(value) is not None, f"{key}={value!r}")
        elif key == "width":
            checks.add("freeze", "freeze.width", _is_int(value) and 1 <= value <= 7, f"width={value!r}")
        elif key == "cache_mib":
            checks.add("freeze", "freeze.cache_mib", _is_int(value) and 320 <= value <= (8192 if q40 else 4096),
                       f"cache_mib={value!r}")
    checks.add("freeze", "freeze.secondary_matches_baseline", f_ctx["secondary"] == SECONDARY_SHA256,
        f"secondary={f_ctx['secondary']}")
    if not q40 and f_ctx["draft_kind"] is not None:
        checks.add("freeze", "freeze.draft_kind", f_ctx["draft_kind"] == V3_KIND, f"draft_kind={f_ctx['draft_kind']!r}")
    if not q40 and f_ctx["spec_type"] is not None:
        checks.add("freeze", "freeze.spec_type", f_ctx["spec_type"] == V3_KIND, f"spec_type={f_ctx['spec_type']!r}")

    protocol_actual = _sha256(protocol_file) if protocol_file.is_file() else None
    checks.add("freeze", "freeze.protocol_file", protocol_actual is not None, str(protocol_file))
    checks.add("freeze", "freeze.protocol_sha256",
        f_ctx["protocol"] is not None and protocol_actual == f_ctx["protocol"],
        f"actual={protocol_actual} freeze={f_ctx['protocol']}")

    retained_info = (alignment.freeze_profile(checks, freeze, f_ctx, PRIMARY_SHA256, SECONDARY_SHA256)
                     if q40 else _evaluate_retained(checks, batch, freeze, f_ctx))

    # ---- series.json ----
    series_file = batch / "device" / "series.json"
    series: list = []
    try:
        raw = _load(series_file)
        if isinstance(raw, list):
            series = raw
            checks.add("series", "series.present", True)
        else:
            checks.add("series", "series.present", False, "series.json is not an array")
    except Exception as error:  # noqa: BLE001
        checks.add("series", "series.present", False, f"{series_file}: {error}")
    checks.add("series", "series.count", len(series) == len(REQUIRED_ROLES), f"count={len(series)}")

    seen_dirs: dict[str, str] = {}
    seen_trials: dict[str, str] = {}
    seen_request_ids: dict[str, str] = {}
    seen_run_ids: dict[str, str] = {}
    runs_out: list[dict] = []
    seen_run_files: set[str] = set()

    for index, role in enumerate(REQUIRED_ROLES):
        prefix = f"runs.{role}"
        if index >= len(series):
            checks.add("series", f"{prefix}.entry", False, "series entry missing")
            _mark_missing_run(checks, prefix, "series entry missing", run_groups)
            runs_out.append({"role": role, "trial": None, "ok": False, "error": "series entry missing"})
            continue
        entry = series[index]
        if not isinstance(entry, dict):
            checks.add("series", f"{prefix}.entry", False, "series entry is not an object")
            _mark_missing_run(checks, prefix, "series entry is not an object", run_groups)
            runs_out.append({"role": role, "trial": None, "ok": False, "error": "series entry is not an object"})
            continue
        trial = entry.get("trial")
        run_path = entry.get("run_path")
        declared_sha = _hex(entry.get("run_sha256"))
        checks.add("series", f"{prefix}.role", entry.get("role") == role, f"role={entry.get('role')!r} expected={role!r}")
        checks.add("series", f"{prefix}.trial_field", isinstance(trial, str) and bool(trial.strip()), f"trial={trial!r}")
        checks.add("series", f"{prefix}.run_sha_format", declared_sha is not None, f"run_sha256={entry.get('run_sha256')!r}")
        try:
            target = _resolve_run_path(batch, run_path)
        except Exception as error:  # noqa: BLE001
            checks.add("series", f"{prefix}.run_path", False, str(error))
            _mark_missing_run(checks, prefix, f"invalid run_path: {error}", run_groups)
            runs_out.append({"role": role, "trial": trial, "run_path": run_path, "ok": False, "error": str(error)})
            continue
        checks.add("series", f"{prefix}.run_path", True)
        if target.is_dir():
            run_dir, run_file = target, target / "run.json"
        elif target.is_file() and target.name == "run.json":
            run_dir, run_file = target.parent, target
        else:
            run_dir, run_file = target, target / "run.json"
        checks.add("series", f"{prefix}.run_file_exists", run_file.is_file(), f"{run_file}")
        dir_key = str(run_dir.resolve())
        if dir_key in seen_dirs:
            checks.add("series", f"{prefix}.run_path_unique", False, f"same directory as {seen_dirs[dir_key]}")
        else:
            seen_dirs[dir_key] = role
            checks.add("series", f"{prefix}.run_path_unique", True)
        if not run_file.is_file():
            _mark_missing_run(checks, prefix, f"missing run.json: {run_file}", run_groups)
            runs_out.append({"role": role, "trial": trial, "run_path": run_path, "run_dir": str(run_dir),
                             "ok": False, "error": "run.json missing"})
            continue
        actual_sha = _sha256(run_file)
        checks.add("series", f"{prefix}.run_sha256", declared_sha is not None and actual_sha == declared_sha,
            f"declared={declared_sha} actual={actual_sha}")
        try:
            run = _load(run_file)
            checks.add("series", f"{prefix}.run_json", isinstance(run, dict), "run.json is not an object")
            run = run if isinstance(run, dict) else {}
        except Exception as error:  # noqa: BLE001
            checks.add("series", f"{prefix}.run_json", False, str(error))
            _mark_missing_run(checks, prefix, f"run.json unreadable: {error}", run_groups)
            runs_out.append({"role": role, "trial": trial, "run_path": run_path, "run_dir": str(run_dir),
                             "ok": False, "error": str(error)})
            continue

        run_trial = _run_trial(run)
        checks.add("series", f"{prefix}.trial_matches", run_trial == trial and bool(run_trial),
            f"series={trial!r} run={run_trial!r}")
        if run_trial in seen_trials:
            checks.add("series", f"{prefix}.trial_unique", False, f"duplicate trial {run_trial!r} ({seen_trials[run_trial]})")
        elif run_trial:
            seen_trials[run_trial] = role
            checks.add("series", f"{prefix}.trial_unique", True)
        request_id = run.get("requestId")
        if not isinstance(request_id, str) or not request_id.strip():
            checks.add("series", f"{prefix}.request_id", False, f"requestId={request_id!r}")
        elif request_id in seen_request_ids:
            checks.add("series", f"{prefix}.request_id_unique", False, f"duplicate requestId {request_id!r} ({seen_request_ids[request_id]})")
        else:
            seen_request_ids[request_id] = role
            checks.add("series", f"{prefix}.request_id_unique", True)
        run_id = run.get("runId")
        if not isinstance(run_id, str) or not run_id.strip():
            checks.add("series", f"{prefix}.run_id", False, f"runId={run_id!r}")
        elif run_id in seen_run_ids:
            checks.add("series", f"{prefix}.run_id_unique", False, f"duplicate runId {run_id!r} ({seen_run_ids[run_id]})")
        else:
            seen_run_ids[run_id] = role
            checks.add("series", f"{prefix}.run_id_unique", True)

        try:
            evaluated = _evaluate_run(checks, role, run, run_dir, freeze=freeze, f_ctx=f_ctx, q40=q40)
        except Exception as error:  # noqa: BLE001 - a malformed record must fail, not crash the aggregator
            for group in run_groups:
                checks.add(group, f"{prefix}.evaluated", False, f"evaluator error: {type(error).__name__}: {error}")
            evaluated = {"role": role, "trial": trial, "run_dir": str(run_dir), "ok": False,
                         "error": f"{type(error).__name__}: {error}"}
        evaluated["run_path"] = run_path
        evaluated["run_dir"] = str(run_dir)
        evaluated["run_sha256_declared"] = declared_sha
        evaluated["run_sha256_actual"] = actual_sha
        runs_out.append(evaluated)

    if q40:
        deployments = [r.get("alignment", {}).get("deployment") for r in runs_out]
        checks.add("series", "series.same_deployment", bool(deployments[0]) and
                   all(d == deployments[0] for d in deployments))
    group_results = {name: checks.group(name) for name in ("series", *run_groups)}
    identity_pass = group_results["series"]["pass"] and group_results["freeze"]["pass"]
    protocol_pass = group_results["protocol"]["pass"]
    speed_pass = group_results["speed"]["pass"] and group_results["tokens"]["pass"]
    animation_pass = group_results["animation"]["pass"]
    api_pass = group_results["api"]["pass"]
    runtime_pass = group_results["runtime"]["pass"] and api_pass
    profile_pass = group_results[profile_group]["pass"] and group_results["runtime"]["pass"]
    independent_pass = not q40 and profile_pass
    overall = identity_pass and protocol_pass and speed_pass and animation_pass and api_pass and runtime_pass and profile_pass

    aggregate = _aggregate(runs_out)
    release_tested = not q40 and len(runs_out) == len(REQUIRED_ROLES) and all(run.get("debuggable") is False for run in runs_out)

    summary = {
        "format": alignment.SUMMARY_FORMAT if q40 else SUMMARY_FORMAT,
        "created_at_utc": _utc_now(),
        "batch": str(batch),
        "verdict": "PASS" if overall else "FAIL",
        "pass": overall,
        "identity_pass": identity_pass,
        "protocol_pass": protocol_pass,
        "speed_pass": speed_pass,
        "animation_pass": animation_pass,
        "api_pass": api_pass,
        "runtime_pass": runtime_pass,
        "independent_weights_pass": independent_pass,
        "p2_evidence": ({"status": "NOT_APPLICABLE"} if q40 else _p2_evidence(batch, freeze, p2_paired_path)),
        "release_tested": release_tested,
        "release_tested_note": (
            "All four runs came from a non-debuggable build." if release_tested else
            "NOT_RUN for the release APK: these runs are from a debuggable diagnostic build "
            "(the instrumentation test requires FLAG_DEBUGGABLE); report diagnostic variant only."
        ),
        "gates": {key: value for key, value in {
            "identity_pass": identity_pass, "protocol_pass": protocol_pass, "speed_pass": speed_pass,
            "animation_pass": animation_pass, "api_pass": api_pass, "runtime_pass": runtime_pass,
            "independent_weights_pass": independent_pass,
        }.items()},
        "check_counts": {name: {"total": value["total"], "failed": value["failed"], "pass": value["pass"]}
                         for name, value in group_results.items()},
        "runs": runs_out,
        "aggregate": aggregate,
        "freeze": {"path": str(freeze_file), "sha256": _sha256(freeze_file) if freeze_file.is_file() else None,
                   "protocol_path": str(protocol_file),
                   "protocol_sha256": protocol_actual,
                   "draft_sha256": f_ctx["draft"], "width": f_ctx["width"], "cache_mib": f_ctx["cache"],
                   "apk_sha256": f_ctx["apk"], "target_sha256": f_ctx["target"],
                   "secondary_sha256": f_ctx["secondary"]},
        "retained": retained_info,
        "historical_reference": _historical_reference(),
        "checks": checks.items,
        "notes": [
            "Raw run.json/reply.txt/source.html/frames/api.json/review.json were only read, never modified.",
            "Speed requires 1_000_000_000 * N > 20 * elapsedNs for every round and for the pooled total.",
            "The animation gate combines automated render/source/manual review evidence; subjective pelican/bike checks require a named human reviewer in review.json.",
            "p2_evidence and release_tested are reported separately; neither replaces the 3+1 series gates.",
            "H1 arithmetic is a historical reference only and can never pass.",
        ],
    }
    if q40:
        summary["gates"].pop("independent_weights_pass")
        summary["alignment_pass"] = profile_pass and identity_pass and protocol_pass
        summary["gates"]["alignment_pass"] = summary["alignment_pass"]
        summary["requested"] = {
            "sustain": f_ctx["draft_kind"] == alignment.SUSTAIN,
            "paging": _is_int(f_ctx["cache"]) and f_ctx["cache"] > 4096,
            "indexed_tiles": freeze.get("tiles") in ("indexed", "full"),
        }
        summary["prefetch"] = {
            "require_hit_per_round": freeze.get("require_prefetch_hit") is True,
            "status_by_round": {r["role"]: r.get("alignment", {}).get("cache", {}).get("prefetchStatus", "UNAVAILABLE")
                                for r in runs_out},
        }
        summary["freeze"].update({key: freeze.get(key) for key in
            ("draft_kind", "spec_type", "test_apk_sha256", "cap", "features", "hvx", "experts", "tiles", "tiles_sha256")})
        summary["freeze"]["require_prefetch_hit"] = freeze.get("require_prefetch_hit", False)
        summary["notes"].append("Q4_0 is a RadixArk derivative. This diagnostic result cannot establish V3 independence.")
    return summary


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Aggregate and check a four-round phone acceptance series without modifying raw evidence.",
    )
    parser.add_argument("--batch", required=True, help="experiment batch/runRoot directory")
    parser.add_argument("--profile", choices=("v3", "q40"), default="v3",
                        help="v3 independent weights (default), or q40 RadixArk diagnostics")
    parser.add_argument("--freeze", help="freeze.json (default: <batch>/freeze.json)")
    parser.add_argument("--protocol", help="protocol.json (default: <batch>/protocol.json)")
    parser.add_argument("--p2-paired", help="optional host paired summary JSON (default: search comparisons/)")
    parser.add_argument("--out", help="separate summary output under device/ by default")
    parser.add_argument("--overwrite-summary", action="store_true",
                        help="replace a previous summary of the selected profile only")
    args = parser.parse_args(argv)

    batch = Path(args.batch)
    if not batch.is_dir():
        print(f"ERROR: batch directory not found: {batch}", file=sys.stderr)
        return 2
    q40 = args.profile == "q40"
    name = "q40-acceptance-summary.json" if q40 else "acceptance-summary.json"
    out = Path(args.out) if args.out else batch / "device" / name
    if out.name in PROTECTED_OUTPUT_NAMES or out.suffix.lower() != ".json":
        print(f"ERROR: refusing to use {out} as summary output (raw evidence name or not .json)", file=sys.stderr)
        return 2
    if out.exists():
        if not args.overwrite_summary:
            print(f"ERROR: summary already exists: {out} (use --overwrite-summary to replace a previous summary)", file=sys.stderr)
            return 2
        try:
            previous = _load(out)
        except Exception:  # noqa: BLE001
            previous = None
        if not isinstance(previous, dict) or previous.get("format") != (alignment.SUMMARY_FORMAT if q40 else SUMMARY_FORMAT):
            print(f"ERROR: refusing to overwrite non-summary file: {out}", file=sys.stderr)
            return 2

    try:
        summary = evaluate(batch, args.freeze, args.protocol, args.p2_paired, profile=args.profile)
    except AcceptanceError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2

    out.parent.mkdir(parents=True, exist_ok=True)
    temporary = out.with_name(out.name + ".tmp")
    temporary.write_text(json.dumps(summary, ensure_ascii=False, indent=2, allow_nan=False) + "\n", encoding="utf-8", newline="\n")
    os.replace(temporary, out)

    print(json.dumps({
        "verdict": summary["verdict"],
        "pass": summary["pass"],
        "gates": summary["gates"],
        "speed_pass": summary["speed_pass"],
        "aggregate_pooled_tps": summary["aggregate"].get("pooled_tps"),
        "p2_evidence": summary["p2_evidence"].get("status"),
        "release_tested": summary["release_tested"],
        "failed_checks": [item["name"] for item in summary["checks"] if not item["ok"]][:20],
        "summary": str(out.resolve()),
    }, ensure_ascii=False, indent=2))
    return 0 if summary["pass"] else 1


if __name__ == "__main__":
    sys.exit(main())
