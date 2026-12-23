"""Check the native counters captured before the post-run Local API smoke."""

from __future__ import annotations

import math

MIB = 1 << 20
PART_BYTES = 344064
EXPERT_BYTES = 3 * PART_BYTES
PAGE_BYTES = 44 * MIB
MAX_PAGES = 3 * 40
HVX_PROTOCOL = 0x48563504

PAGE_PHASE_KEYS = ("singlePageSubmissions", "verifyPageSubmissions", "prefillPageSubmissions")
PAGE_KEYS = ("pageLimit", "pageCount", "pageSlots", "pageBytes", "pagePeakBytes",
             "pageGrows", "pageShrinks", "pageFailures", "pageFills", "pageHits", "pageSubmissions",
             "pageRebalances") + PAGE_PHASE_KEYS
KERNEL_KEYS = ("draftConvs", "draftConvResiduals", "verifyGdnHmx")
PREFETCH_KEYS = ("prefetchQueued", "prefetchCompleted", "prefetchHits", "prefetchStale",
                 "prefetchFailed", "prefetchDropped")
TILE_KEYS = ("tiledLayers", "tiledBytes", "tiledFaults", "tileReads", "tileGrouped", "tilePrimed",
             "tileHints", "tileHintFailures", "tileContinuations")
TIMING_KEYS = ("targetUs", "draftUs", "widthSwitches", "ioObservations", "ioFallbacks",
               "trimmedTokens", "trimmedSteps", "proposedTokens",
               "thermalRises", "sustainBrakes")
CACHE_KEYS = ("slots", "totalExpertSlots", "allocatedBytes", "victimBytes", "totalExpertBytes",
              "hits", "misses", "uploadBytes", "workerSignals", "passiveGraphs", "activeWorkers",
              "lookaheadIssued", "lookaheadUsed", "lookaheadBackoffs")
TRAFFIC_KEYS = ("hits", "misses", "uploadBytes", "transferWaitUs", "planUs")


def natural(value):
    return type(value) is int and 0 <= value < 2**64


def counts(add, name, source, fields):
    missing = [k for k in fields if not isinstance(source, dict) or not natural(source.get(k))]
    return add("alignment", name, not missing, f"Missing or invalid unsigned counters: {missing}")


def validate_draft(add, native, sustain, width):
    timing = native.get("decodeTiming")
    spec = native.get("speculative")
    if not (counts(add, "draft.counters", spec, ("draftedTokens", "acceptedTokens", "steps"))
            and counts(add, "draft.timing", timing, TIMING_KEYS)
            and natural(native.get("completionTokens")) and natural(width) and width in (5, 7)):
        add("alignment", "draft.available", False)
        return {}
    drafted, accepted, steps = spec["draftedTokens"], spec["acceptedTokens"], spec["steps"]
    rate = spec.get("acceptanceRate")
    add("alignment", "draft.acceptance", 0 < accepted <= drafted and 0 < steps and
        type(rate) in (int, float) and 0 < rate <= 1 and
        math.isclose(rate, accepted / drafted, abs_tol=1e-6))
    # samplerSeed is signed. -1 means no stochastic proposal was made.
    add("alignment", "draft.sampler", type(timing.get("samplerSeed")) is int and timing["samplerSeed"] == 42 and
        timing["targetUs"] > 0 and timing["draftUs"] > 0)
    add("alignment", "draft.policy", timing.get("sustain") is sustain and timing.get("ioAdaptive") is sustain)
    histogram = timing.get("widthSteps")
    if not add("alignment", "draft.histogram", isinstance(histogram, list) and len(histogram) == 8 and
               all(natural(v) for v in histogram) and not any(histogram[width + 1:])):
        return {}
    # The first token has no draft. A last, zero-width EOG contributes
    # observe_width(0) but returns before the native spec_steps increment.
    extra = sum(histogram) - steps
    add("alignment", "draft.delivered", 0 <= extra <= min(histogram[0], 1) and
        native["completionTokens"] == accepted + steps + extra)
    add("alignment", "draft.verified", sum(i * v for i, v in enumerate(histogram)) == drafted and
        sum(v > 0 for v in histogram) - 1 <= timing["widthSwitches"] < sum(histogram))
    trims, shorter = timing["trimmedTokens"], timing["trimmedSteps"]
    add("alignment", "draft.trimmed", timing["proposedTokens"] == drafted + trims and
        shorter <= trims <= width * shorter and shorter <= steps and
        timing["proposedTokens"] <= width * sum(histogram))
    obs, fallbacks = timing["ioObservations"], timing["ioFallbacks"]
    guard = timing.get("thermalGuard")
    add("alignment", "draft.thermal", type(guard) is int and -1 <= guard <= 6)
    if sustain:
        add("alignment", "draft.sustain_observed", 0 < obs <= sum(histogram[1:]) and fallbacks <= obs)
    else:
        add("alignment", "draft.fixed", obs == fallbacks == trims == timing["thermalRises"] ==
            timing["sustainBrakes"] == 0 and guard == -1)
    return {key: timing.get(key) for key in TIMING_KEYS + ("widthSteps", "thermalGuard", "samplerSeed")}


def validate_pages(add, cache, budget):
    pages = cache.get("layerPages")
    if not add("alignment", "pages.layers", isinstance(pages, list) and len(pages) == 40 and
               all(natural(v) and v <= 3 for v in pages)):
        return
    count, limit = cache["pageCount"], cache["pageLimit"]
    grows, shrinks = cache["pageGrows"], cache["pageShrinks"]
    peak, base = cache["pagePeakBytes"], cache["allocatedBytes"]
    add("alignment", "pages.slots", count == sum(pages) == grows - shrinks and
        cache["pageSlots"] == 44 * count and cache["totalExpertSlots"] == cache["slots"] + 44 * count)
    add("alignment", "pages.peak", peak % PAGE_BYTES == 0 and
        count * PAGE_BYTES == cache["pageBytes"] <= peak <= min(grows, limit) * PAGE_BYTES)
    # A donor page can move many times without another allocation. Moves
    # change layer ownership, never pageCount or pagePeakBytes.
    add("alignment", "pages.rebalanced", cache["pageRebalances"] == 0 or
        grows > 0 and peak > 0 and grows + cache["pageRebalances"] <= cache["misses"])
    add("alignment", "pages.bytes", cache["totalExpertBytes"] ==
        base + cache["pageBytes"] + cache["victimBytes"] <= budget * MIB and
        256 <= cache["slots"] <= 40 * 256 and base >= (cache["slots"] + 1) * EXPERT_BYTES)
    single, verify, prefill = (cache[k] for k in PAGE_PHASE_KEYS)
    add("alignment", "pages.submissions", single + verify + prefill == cache["pageSubmissions"])
    if budget <= 4096:
        add("alignment", "pages.disabled", all(cache[k] == 0 for k in PAGE_KEYS))
        return
    # A speculative run can finish without a single-token page submission.
    # The two multi-row paths must each have issued real work on this run.
    add("alignment", "pages.phases", verify > 0 and prefill > 0,
        f"single={single}, verify={verify}, prefill={prefill}")
    # The permanent bank can shrink at load. Check the negotiated capacity
    # against both ends of the planner's 320..1734 MiB range and 8 MiB guard.
    add("alignment", "pages.budget", min(MAX_PAGES, (budget - 1734 - 8) // 44) <= limit <=
        min(MAX_PAGES, (budget - 320 - 8) // 44) and base + limit * PAGE_BYTES <= budget * MIB)
    # A healthy run may have released every page under memory pressure.
    add("alignment", "pages.exercised", peak > 0 and cache["pageSubmissions"] > 0 and
        not (cache["pageBytes"] and cache["victimBytes"]) and
        0 < cache["pageHits"] <= cache["hits"] and 0 < cache["pageFills"] <= cache["misses"])


def validate_tiles(add, cache, per_layer):
    if not per_layer:
        add("alignment", "tiles.disabled", all(cache[k] == 0 for k in TILE_KEYS))
        return
    grouped, total = cache["tileGrouped"], cache["tiledBytes"]
    add("alignment", "tiles.indexed", cache["tiledLayers"] == 40 and cache["tiledFaults"] == 0 and
        0 < cache["tilePrimed"] <= 40 * per_layer * 3)
    add("alignment", "tiles.read", 0 < grouped <= cache["tileReads"] and
        total % PART_BYTES == 0 and grouped * EXPERT_BYTES <= total <= cache["uploadBytes"])


def validate_prefetch(add, cache, eligible, require_hit):
    queued, completed, hits, stale, failed, dropped = (cache[k] for k in PREFETCH_KEYS)
    # A speculative slot may become stale before or after I/O finishes.
    # Startup and descriptor failures, like rejected jobs, can precede
    # enqueue. Neither completed + stale nor failed + dropped is a total.
    valid = add("alignment", "prefetch.policy", eligible or
                not any(cache[k] for k in (*PREFETCH_KEYS, "tileHints", "tileHintFailures")))
    valid &= add("alignment", "prefetch.lifecycle", hits <= completed <= queued and hits + stale <= queued)
    # A kernel read-ahead hint and a queued worker read are disjoint
    # successes. lookaheadUsed by itself does not establish a data hit.
    valid &= add("alignment", "prefetch.routing", queued + cache["tileHints"] <= cache["lookaheadIssued"] and
                 hits <= cache["lookaheadUsed"])
    # The worker lends a fully verified expert. Its 3 planes bypass the
    # demand reader's byte counter but are included in the DSP upload.
    valid &= add("alignment", "prefetch.bytes", cache["tiledBytes"] + hits * EXPERT_BYTES <= cache["uploadBytes"])
    if require_hit:
        add("alignment", "prefetch.required_hit", valid and hits > 0, f"queued={queued}, completed={completed}, hits={hits}")
    if not valid:
        return "INVALID"
    if hits:
        return "HIT"
    if completed:
        return "COMPLETED_NO_HIT"
    if queued:
        return "QUEUED_ONLY"
    return "REJECTED" if dropped or failed else "NOT_TRIGGERED"


def validate_kernels(add, cache):
    conv, fused, hmx = (cache[k] for k in KERNEL_KEYS)
    valid = add("alignment", "draft.convolutions", 0 < conv and fused <= conv,
                f"submitted={conv}, residual={fused}")
    fusion_status = ("INVALID" if not valid else "NOT_FUSED" if not fused else
                     "FULL" if fused == conv else "PARTIAL")
    verify, reasons = cache.get("verify"), cache.get("verifyReasons")
    gdn_status = "INVALID"
    if counts(add, "verify.counters", verify, ("protocol", "fusedDown", "grouped", "gdn")):
        # HMX can cover a full fixed-width run. Record it separately and
        # retain the positive HVX execution gate for this validation profile.
        hvx = verify["gdn"]
        gdn_status = ("MIXED" if hvx and hmx else "HVX_ONLY" if hvx else
                      "HMX_ONLY" if hmx else "NOT_TRIGGERED")
        add("alignment", "verify.executed", verify["protocol"] == HVX_PROTOCOL and
            min(verify["fusedDown"], verify["grouped"], hvx) > 0,
            f"protocol={verify['protocol']:#x}, down={verify['fusedDown']}, grouped={verify['grouped']}, "
            f"HVX GDN={hvx}, HMX GDN={hmx}")
    for op, outcomes in (("down", ("Pattern", "Kernel", "Layout", "Type", "Uses", "Accepted")),
                         ("group", ("Pattern", "Layout", "Alias", "Accepted"))):
        keys = [op + suffix for suffix in outcomes]
        if counts(add, f"verify.{op}_reasons", reasons, keys + [op + "Candidates"]):
            add("alignment", f"verify.{op}_plans", reasons[op + "Accepted"] > 0 and
                sum(reasons[k] for k in keys) == reasons[op + "Candidates"])
    return {"draftResidualStatus": fusion_status, "residualFusionExercised": valid and fused > 0,
            "verifyGdnStatus": gdn_status}


def validate_cache(add, native, sustain, budget, per_layer, require_hit):
    cache = native.get("moeCache")
    fields = CACHE_KEYS + PAGE_KEYS + TILE_KEYS + PREFETCH_KEYS + KERNEL_KEYS
    if not counts(add, "cache.counters", cache, fields) or not natural(budget):
        add("alignment", "cache.available", False)
        return {}
    validate_pages(add, cache, budget)
    validate_tiles(add, cache, per_layer)
    prefetch = validate_prefetch(add, cache, sustain and budget > 4096 and per_layer > 0, require_hit)
    kernels = validate_kernels(add, cache)
    add("alignment", "cache.workers", cache["activeWorkers"] <= 5 and cache["workerSignals"] > 0 and
        (cache["passiveGraphs"] > 0 if budget > 4096 else cache["passiveGraphs"] == 0))
    issued = cache["lookaheadIssued"]
    add("alignment", "cache.lookahead", cache["lookaheadUsed"] <= issued and
        cache["lookaheadBackoffs"] * 8 <= issued and (issued == 0 or sustain and budget > 4096))
    add("alignment", "cache.upload", cache["uploadBytes"] == cache["misses"] * EXPERT_BYTES)
    timing = native.get("decodeTiming")
    phases = {}
    for phase in ("prefillTraffic", "decodeTraffic"):
        traffic = timing.get(phase) if isinstance(timing, dict) else None
        if counts(add, f"cache.{phase}", traffic, TRAFFIC_KEYS):
            add("alignment", f"cache.{phase}_bytes", traffic["hits"] + traffic["misses"] > 0 and
                traffic["uploadBytes"] == traffic["misses"] * EXPERT_BYTES)
            phases[phase] = {k: traffic[k] for k in TRAFFIC_KEYS}
    # Counters cover the loaded context, so prior work may make totals larger.
    add("alignment", "cache.phases", len(phases) == 2 and
        all(sum(p[k] for p in phases.values()) <= cache[k] for k in ("hits", "misses", "uploadBytes")))
    return {**{key: cache[key] for key in fields}, **phases, **kernels, "prefetchStatus": prefetch,
            "verify": cache.get("verify"), "verifyReasons": cache.get("verifyReasons"),
            "layerPages": cache.get("layerPages")}
