"""RadixArk Q4_0 diagnostic evidence. This profile never certifies independent weights."""

from __future__ import annotations

import hashlib
import math
import re
import struct
from dataclasses import dataclass
from pathlib import Path

if __package__:
    from . import replay
    from .q40_counts import natural, validate_cache, validate_draft
else:
    import replay
    from q40_counts import natural, validate_cache, validate_draft

SUMMARY_FORMAT = "MCAQ40ACCEPTANCE01"
SUSTAIN = "draft-dflash2-radix-q40-sustain"
FIXED = "draft-dflash2-radix-q40-fixed"
SPEC_TYPE = "draft-dflash2"
TILE_NAME = "tiles-q40-indexed.bin"
TILE_SHA = "3fa89b78bec9247e138ba2afc5da43b976854b71814ddd013b4eb93a8e85da49"
TILE_BYTES = 330973184
FULL_TILE_NAME = "tiles-q40-full.bin"
FULL_TILE_BYTES = 10569646080 + 41 * 16384
# Local two-pass V2 stream of the first HEXQ2K shard, layers 0..39, logical
# IDs 0..255 in ascending order. A batch cannot authorize its own artifact.
FULL_TILE_SHA = "484409f4395f5d642135c448131bf67c765832f828e21111e5d886c5d39ea0dd"


@dataclass(frozen=True)
class TileAsset:
    name: str
    size: int
    sha: str
    per_layer: int


def tile_asset(mode):
    if mode == "0":
        return TileAsset("", 0, "", 0)
    if mode == "indexed":
        return TileAsset(TILE_NAME, TILE_BYTES, TILE_SHA, 8)
    if mode == "full" and re.fullmatch("[0-9a-f]{64}", FULL_TILE_SHA):
        return TileAsset(FULL_TILE_NAME, FULL_TILE_BYTES, FULL_TILE_SHA, 256)
    return None


@dataclass(frozen=True)
class Asset:
    name: str
    size: int
    sha: str
    header: str


DRAFTS = {
    SUSTAIN: Asset("mca-radix-sustain-q4_0.gguf", 233598336,
                   "f737c07fcb6f978aef55e8bea96f90ccbf3eb4025cc8819b011ca7b3e2b79142",
                   "4747554603000000510000000000000027000000000000001400000000000000"),
    FIXED: Asset("mca-radix-fixed-q4_0.gguf", 233598272,
                 "0cb119f4e6f2a143a7c1763fb485827d9858db6b091d815aac7a316038f893f5",
                 "4747554603000000510000000000000026000000000000001400000000000000"),
}
FLAGS = {"cap": (32,), "width": (5, 7), "hvx": (5,), "experts": (53, 55, 63),
         "features": (168, 184), "limit": (8192,), "seed": (42,)}


def freeze_profile(checks, freeze, ctx, primary, secondary):
    def check(name, ok):
        checks.add("freeze", f"freeze.{name}", ok, f"invalid frozen Q4_0 {name}")

    asset = DRAFTS.get(ctx["draft_kind"])
    check("draft_kind", asset is not None and freeze.get("draft_kind") == ctx["draft_kind"])
    check("draft_asset", asset is not None and ctx["draft"] == asset.sha and
          natural(freeze.get("draft_bytes")) and freeze["draft_bytes"] == asset.size)
    check("spec_type", freeze.get("spec_type") == SPEC_TYPE)
    check("target_pair", ctx["target"] == primary and freeze.get("target_secondary_sha256") == secondary)
    test_apk = freeze.get("test_apk_sha256")
    check("test_apk_sha256", isinstance(test_apk, str) and bool(re.fullmatch("[0-9a-f]{64}", test_apk)))
    for key, choices in FLAGS.items():
        check("q40_" + key, natural(freeze.get(key)) and freeze[key] in choices)
    budget = ctx["cache"]
    tiles = tile_asset(freeze.get("tiles"))
    check("tiles", tiles is not None and (not tiles.per_layer or natural(budget) and budget > 4096) and
          freeze.get("tiles_sha256") == tiles.sha)
    require_hit = freeze.get("require_prefetch_hit", False)
    check("require_prefetch_hit", type(require_hit) is bool and
          (not require_hit or tiles is not None and tiles.per_layer > 0 and ctx["draft_kind"] == SUSTAIN))
    check("weights_origin", all(freeze.get(k, False) is False for k in ("independent_weights", "independentWeights")))
    return {"status": "NOT_APPLICABLE", "source": "RadixArk/Qwen4-35B-A3B-Dflash2",
            "independent": False, "quantization": "Q4_0"}


def _path(value):
    if not isinstance(value, str) or not value.startswith("/") or "\\" in value:
        return ""
    if any(part in ("", ".", "..") for part in value.split("/")[1:]):
        return ""
    return value


def validate_paths(add, ctx):
    primary, secondary, draft, model = (ctx[k] for k in ("primary", "secondary", "draft", "model"))
    path, other = _path(primary.get("path")), _path(secondary.get("path"))
    first, second = _path(primary.get("resolvedPath")), _path(secondary.get("resolvedPath"))
    folder = first.rpartition("/")[0]
    downloaded = bool(re.search(r"/files/models/[0-9a-f]{64}$", folder))
    repo, revision = model.get("repoId"), model.get("revision")
    if downloaded:
        expected = str(primary.get("asset")) + ".q4draft"
        add("freeze", "assets.primary.path", path == first and other == second)
        add("freeze", "model.repo_revision", all(isinstance(v, str) and v.strip() for v in (repo, revision)))
    else:
        expected = "dflash2.gguf"
        add("freeze", "assets.primary.path", path.endswith("/files/q4exp1217/primary.bin") and
            folder.endswith("/files/q4-lab") and
            other.endswith("/files/models/qwen4-35b-a3b/Qwen4-35B-A3B-UD-IQ1_S-00002-of-00002.gguf"))
        add("freeze", "model.repo_revision", repo == "local/McaQ4Lab" and revision == "q4lab-v1")
    add("freeze", "assets.target_paths", bool(folder) and first == f"{folder}/{primary.get('asset')}" and
        second == f"{folder}/{secondary.get('asset')}" and model.get("path") == first)
    add("freeze", "assets.draft.deployment", draft.get("internalName") == expected and
        _path(draft.get("internalPath")) == f"{folder}/{expected}")
    return {"mode": "download" if downloaded else "lab", "path": first, "repo": repo, "revision": revision}


def _check_protocol(add, run, ctx, freeze):
    request, cfg, spec, native = (ctx[k] for k in ("request", "cfg", "spec", "native"))
    asset = DRAFTS.get(run.get("draftKind")) if isinstance(run.get("draftKind"), str) else None
    draft = ctx["draft"]
    add("freeze", "build.test_apk", ctx["build"].get("testApkSha256") == freeze.get("test_apk_sha256"))
    add("freeze", "diagnostic_mode", ctx["build"].get("debuggable") is True and
        run.get("trace") is False and run.get("nativeDefaults") is False)
    add("freeze", "draft.identity", asset is not None and draft.get("format") == "GGUF" and
        draft.get("headerHex") == asset.header and draft.get("sha256") == asset.sha and
        natural(draft.get("bytes")) and natural(run.get("draftBytes")) and
        draft["bytes"] == run["draftBytes"] == asset.size and draft.get("asset") == asset.name and
        _path(draft.get("assetPath")).endswith("/files/q4exp1217/" + asset.name))
    add("freeze", "draft.request", request.get("draftKind") == spec.get("draftKind") ==
        run.get("draftKind") == freeze.get("draft_kind") and native.get("specType") == SPEC_TYPE and
        native.get("specDraftNMax") == run.get("width"))
    add("freeze", "flags", all(natural(run.get(k)) and run[k] in choices and run[k] == freeze.get(k)
                               for k, choices in FLAGS.items() if k != "seed") and natural(run.get("budget")))
    tiles = tile_asset(freeze.get("tiles"))
    add("freeze", "tiles.identity", tiles is not None and run.get("tiles") == freeze.get("tiles") and
        run.get("tilesAsset") == tiles.name and natural(run.get("tilesBytes")) and
        run["tilesBytes"] == tiles.size and run.get("tilesSha256") == tiles.sha)
    add("protocol", "real_frontend", request.get("activity") == "MainActivity" and request.get("backend") == "LOCAL")
    add("protocol", "native_config", cfg.get("moe_cache_elastic") is True and cfg.get("mmap") is True and
        cfg.get("mlock") is False and native.get("enableThinking") is False and
        request.get("seed") == spec.get("seed") == 42 and ctx["speculative"].get("requested") is True)
    sampling = {"temperature": .6, "topK": 20, "topP": .9, "minP": 0, "repeatPenalty": 1.05, "frequencyPenalty": 0}
    add("protocol", "native_sampling", all(type(native.get(k)) in (float, int) and
        math.isclose(native[k], value, rel_tol=1e-6, abs_tol=1e-9) for k, value in sampling.items()))
    add("api", "same_model", bool(ctx["model"].get("id")) and ctx["api"].get("modelId") == ctx["model"]["id"])
    before, after = run.get("before"), ctx["htp"]
    add("runtime", "htp.progress", isinstance(before, dict) and natural(before.get("batchesCompleted")) and
        natural(after.get("batchesCompleted")) and after["batchesCompleted"] > before["batchesCompleted"])


def _diagnostics(add, root: Path, run, cache):
    # Native writes the summary during unload, possibly after an API smoke.
    # The load's cumulative counters may exceed the earlier UI snapshot.
    try:
        if not __debug__:
            raise ValueError("Q4L6 header validation requires Python without -O")
        marker, evidence = root / "flags.bin", root / "lab.bin"
        if marker.stat().st_size != 6 or evidence.stat().st_size not in (152, 152 + replay.PROFILE.size):
            raise ValueError("unexpected flags.bin or non-tracing lab.bin length")
        flags, data = marker.read_bytes(), evidence.read_bytes()
        cap, slots, size, trace, stats, _ = replay.header(data)
        expected = bytes((run["cap"], 0, 5, run["features"], run["hvx"], run["experts"]))
        add("alignment", "diag.flags", flags == expected and cap == run["cap"] and
            all(stats[k] == run[k] for k in ("features", "hvx", "experts")))
        add("alignment", "diag.class_lru", slots == cache.get("slots") and size == trace == 0 and
            stats.get("classBins") == 4 and data[:4] == b"Q4L6")
        add("alignment", "diag.overlap", min(stats["jobs"], stats["dispatched"], stats["overlapped"],
            stats["joined"], stats["streamNodes"]) > 0)
        add("alignment", "diag.tiles", stats["reads"] >= cache["tileReads"] and
            stats["grouped"] >= cache["tileGrouped"] and
            (run.get("tiles") in ("indexed", "full") or stats["reads"] == stats["grouped"] == 0))
        return {"flagsSha256": hashlib.sha256(flags).hexdigest(), "labSha256": hashlib.sha256(data).hexdigest(),
                **{k: stats[k] for k in ("jobs", "dispatched", "overlapped", "joined", "streamNodes",
                                          "partialNodes", "directOpened", "directReads", "directErrors")}}
    except (OSError, ValueError, KeyError, TypeError, struct.error, AssertionError) as error:
        add("alignment", "diag.available", False, f"{type(error).__name__} {error}")
        return {}


def validate_run(add, run, root, ctx, freeze):
    _check_protocol(add, run, ctx, freeze)
    frames = ctx["render"].get("frames")
    add("animation", "frames.full_sequence", isinstance(frames, list) and len(frames) == 5 and
        all(isinstance(f, dict) and f.get("index") == i and f.get("file") == f"frame{i}.png"
            for i, f in enumerate(frames)))
    source, reply = root / "source.html", root / "reply.txt"
    add("animation", "source.verbatim", source.is_file() and reply.is_file() and
        source.read_bytes() in reply.read_bytes())
    sustain = run.get("draftKind") == SUSTAIN
    tiles = tile_asset(freeze.get("tiles"))
    return {
        "deployment": validate_paths(add, ctx),
        "timing": validate_draft(add, ctx["native"], sustain, run.get("width")),
        "cache": validate_cache(add, ctx["native"], sustain, run.get("budget"),
                                tiles.per_layer if tiles else 0, freeze.get("require_prefetch_hit") is True),
        "diagnostic": _diagnostics(add, root, run, ctx["moe_cache"]),
    }
