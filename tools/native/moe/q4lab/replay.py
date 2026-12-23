"""Validate Q4L1 through Q4L6 traces and replay the resident expert pool."""

import argparse
import json
import math
import struct
from collections import Counter, OrderedDict
from dataclasses import dataclass
from itertools import chain
from pathlib import Path

H = struct.Struct("<6I")
SUMMARY = struct.Struct("<16I")
SUMMARY_V3 = struct.Struct("<24I")
SUMMARY_V4 = struct.Struct("<32I")
PROFILE = struct.Struct("<512Q")


def header(data):
    magic, limit, slots, size, drops, trace = H.unpack_from(data)
    assert magic in (0x314C3451, 0x324C3451, 0x334C3451, 0x344C3451, 0x354C3451, 0x364C3451)
    pos = H.size
    stats = {}
    if magic != 0x314C3451:
        extended = magic >= 0x334C3451
        direct = magic >= 0x344C3451
        tiered = magic >= 0x354C3451
        fmt = SUMMARY_V4 if direct else SUMMARY_V3 if extended else SUMMARY
        keys = ("signature", "features", "hvx", "experts", "reads", "grouped",
                "jobs", "waitUs", "dispatched", "overlapped", "joined", "splitWaitUs",
                "mmid", "streamNodes", "compactNodes", "prefetchTotal")
        if extended:
            keys += ("sparseNodes", "partialNodes", "draftBlocks", "lazyBlocks",
                     "copyBlocks", "copied", "copyAccepted", "profileBoundary")
        if direct:
            keys += ("directOpened", "directReads", "directParts", "directErrors",
                     "frontWaitUs", "frontJoins", "tailWaitUs", "tailJoins")
        stats = dict(zip(keys, fmt.unpack_from(data, pos)))
        assert stats.pop("signature") == magic + 0x10000
        assert stats["features"] <= (255 if direct else 127 if extended else 31)
        assert stats["experts"] <= (63 if tiered else 31 if direct else 7)
        assert stats["hvx"] <= (5 if tiered else 4 if extended else 2)
        if magic == 0x364C3451:
            assert stats["hvx"] == 5 and stats["features"] & 32
            stats["classBins"] = 4
        if direct:
            assert stats["directOpened"] in (0, 1)
            assert stats["directReads"] <= stats["reads"]
            assert stats["directReads"] <= stats["directParts"] <= 3 * stats["directReads"]
            assert not stats["directOpened"] or stats["experts"] & 8
            assert stats["directOpened"] or not (stats["directReads"] or stats["directErrors"])
            assert stats["frontJoins"] + stats["tailJoins"] == stats["joined"]
            assert stats["frontWaitUs"] + stats["tailWaitUs"] == stats["splitWaitUs"]
        assert stats["dispatched"] == stats["joined"] >= stats["overlapped"]
        assert stats["waitUs"] >= stats["splitWaitUs"]
        assert stats["mmid"] >= stats["streamNodes"] >= stats["compactNodes"]
        pos += fmt.size
        if extended:
            assert stats["partialNodes"] <= stats["sparseNodes"] <= stats["streamNodes"]
            assert stats["partialNodes"] <= stats["overlapped"]
            assert stats["lazyBlocks"] + stats["copyBlocks"] <= stats["draftBlocks"]
            assert stats["copyAccepted"] <= stats["copied"] <= 7 * stats["copyBlocks"]
            assert stats["profileBoundary"] in (0, 1)
            if stats["features"] & 16:
                times = PROFILE.unpack_from(data, pos)
                pos += PROFILE.size
                assert all(a <= b for a, b in zip(times[:256], times[256:]))
                stats["profile"] = {
                    i // 2: [times[i], times[i + 1], times[i + 256] - times[i],
                             times[i + 257] - times[i + 1]]
                    for i in range(0, 256, 2) if times[i + 257]
                }
    assert limit in (8, 32) and slots > 0 and size == len(data) - pos
    assert not drops and trace in (0, 1) and (trace or not size)
    return limit, slots, size, trace, stats, pos


@dataclass
class Route:
    layer: int
    rows: int
    hits: int
    misses: int
    us: int
    ids: bytes
    keep: int = 0
    step: int = -1
    bins: int = 1


def parse(data):
    limit, slots, _, trace, stats, pos = header(data)
    assert trace == 1
    routes = []
    plans = Counter()
    commits = []
    pending = []
    prefill = Counter()

    def flush_prefill():
        if pending:
            # Non-output prefill chunks omit the final layer entirely.
            assert not commits and len(pending) in (39, 40)
            assert [r.layer for r in pending] == list(range(len(pending)))
            # Last layer may receive just the final logit-producing token.
            assert all(r.rows == pending[0].rows for r in pending[:-1])
            assert pending[-1].rows == pending[0].rows or (
                len(pending) == 40 and pending[-1].rows == 1
            )
            prefill[pending[0].rows] += 1
            pending.clear()

    while pos < len(data):
        kind, a, b, c, d, e = H.unpack_from(data, pos)
        pos += 24
        if kind == 1:
            assert a < 40 and b <= 32 and c <= 1 and (b or c)
            plans[f"{b}/bypass{c}"] += 1
        elif kind == 2:
            assert a < 40 and 0 < b <= limit
            ids = data[pos : pos + 8 * b]
            pos += 8 * b
            assert len(ids) == 8 * b and len(set(ids)) == c + d
            assert all(len(set(ids[t : t + 8])) == 8 for t in range(0, len(ids), 8))
            if a == 0:
                flush_prefill()
            route = Route(a, b, c, d, e, ids, b, bins=stats.get("classBins", 1))
            routes.append(route)
            pending.append(route)
        elif kind == 3:
            assert 0 <= c <= b <= 7 and d in (c, c + 1) and e in (0, 1)
            assert [r.layer for r in pending] == list(range(40)), (
                len(pending),
                a,
                b,
                c,
            )
            for r in pending:
                assert r.rows == b + 1
                r.keep = c + 1
                r.step = len(commits)
            pending.clear()
            if commits:
                assert a == commits[-1][0] + 1 + commits[-1][2]
            commits.append((a, b, c, d, e))
        else:
            raise ValueError(kind)
    if pending:
        assert (
            [r.layer for r in pending] == list(range(40))
            and all(r.rows == 1 for r in pending)
            and commits
        )
        for r in pending:
            r.step = len(commits)
    return limit, slots, plans, routes, commits, prefill


def f32(x):
    return struct.unpack("f", struct.pack("f", x))[0]


def replay(routes, capacity, half=128, discount=1, verify=False, on_misses=None, on_plan=None, *, bins=None):
    freq = [0.0] * 10240
    last = [-1] * 10240
    clock = [0] * 40
    routes = iter(routes)
    first = next(routes, None)
    if first is None:
        return 0, 0
    bins = first.bins if bins is None else bins
    if bins not in (1, 4):
        raise ValueError("Unsupported ClassLRU resolution")
    queues = [OrderedDict() for _ in range(8 * bins)]
    weight = [2 ** (-c / bins) for c in range(len(queues))]

    def classification(value):
        return min(len(queues) - 1, int(bins * f32(math.log2(max(1, value)))))
    resident = {}
    miss_count = 0
    disagreements = 0
    decay = [f32(2 ** (-x / half)) for x in range(17000)]
    for r in chain((first,), routes):
        if verify and bins != r.bins:
            raise ValueError("Route cache resolution does not match replay")
        il = r.layer
        seen = dict.fromkeys(il * 256 + x for x in r.ids)
        retained = (
            set(il * 256 + x for x in r.ids[: r.keep * 8]) if discount != 1 else None
        )
        misses = []
        for key in seen:
            dt = clock[il] - last[key]
            value = f32(
                freq[key] * (decay[dt] if dt < len(decay) else f32(2 ** (-dt / half)))
            )
            value = f32(
                value + (1 if retained is None or key in retained else discount)
            )
            freq[key] = value
            last[key] = clock[il]
            cls = classification(value)
            if key in resident:
                queues[resident[key]].pop(key)
                queues[cls][key] = 1
                resident[key] = cls
            else:
                misses.append(key)
        if len(misses) != r.misses:
            disagreements += 1
            if verify:
                raise ValueError(
                    f"CRF mismatch step={r.step} il={il} replay={len(misses)} real={r.misses}"
                )
        if r.step >= 0:
            miss_count += len(misses)
            if on_misses is not None:
                base = il * 256
                on_misses(r, tuple(key - base for key in misses),
                          bytes((base + token) in resident for token in range(256)))
        for key in sorted(misses):
            if len(resident) >= capacity:
                victim = None
                score = -1
                for c, q in enumerate(queues):
                    for z in q:
                        if z in seen:
                            continue
                        age = (clock[z // 256] - last[z]) * weight[c]
                        if age > score:
                            score = age
                            victim = z
                        break
                assert victim is not None
                queues[resident.pop(victim)].pop(victim)
            cls = classification(freq[key])
            queues[cls][key] = 1
            resident[key] = cls
        clock[il] += r.rows
        if on_plan is not None and r.step >= 0:
            # The observer may inspect membership now, before another layer
            # chooses a victim. It must not retain or modify the live map.
            on_plan(r, resident.keys())
    return miss_count, disagreements


def main(folder, quick=False):
    run = json.loads((folder / "run.json").read_text(encoding="utf8"))
    native = run["native"]
    limit, slots, plans, routes, commits, prefill = parse(
        (folder / "lab.bin").read_bytes()
    )
    s = native["speculative"]
    cache = native["moeCache"]
    n = native["completionTokens"]
    dec = [r for r in routes if r.step >= 0]
    assert cache["slots"] == slots
    assert sum(r.misses for r in routes) == cache["misses"]
    assert sum(r.hits for r in routes) == cache["hits"]
    assert sum(r.misses for r in routes) * 1032192 == cache["uploadBytes"]
    # The single-token tail never enters the batched verifier. An EOG there
    # increments the route count but does not increment spec_steps.
    extra = int(bool(dec and dec[-1].step == len(commits)))
    # New traces can include the final width-zero EOG commit as well.
    terminal_zero = bool("pageLimit" in cache and not extra and commits and commits[-1][1:4] == (0, 0, 0))
    assert s["steps"] - len(commits) in range(-int(terminal_zero), extra + 1)
    assert len(dec) == 40 * (len(commits) + extra)
    steps = len(commits) + extra
    assert s["acceptedTokens"] == sum(x[2] for x in commits)
    assert s["draftedTokens"] == sum(x[1] for x in commits)
    assert all(x[4] for x in commits if x[1])
    histogram = Counter(m for r in dec for m in Counter(r.ids).values())
    miss = sum(r.misses for r in dec)
    summary = dict(
        N=n,
        steps=steps,
        tail=extra,
        slot_count=slots,
        limit=limit,
        plans_built=plans,
        prefill_lookup_batches=prefill,
        decode_route_records=len(dec),
        accepted=Counter(x[2] for x in commits),
        multiplicity=histogram,
        decode_distinct_per_layer=sum(histogram.values()) / len(dec),
        decode_missing_per_layer=miss / len(dec),
        decode_upload_mib_per_token=miss * 1032192 / 1048576 / n,
        decode_upload_ms_per_step=sum(r.us for r in dec) / 1000 / steps,
        prefill_upload_mib=sum(r.misses for r in routes if r.step < 0)
        * 1032192
        / 1048576,
        prefill_upload_ms=sum(r.us for r in routes if r.step < 0) / 1000,
        L=n / steps,
        S=native["decodeMs"] / steps,
    )
    print(folder.name, summary, flush=True)
    # Q4L6 records the combined per-route hits, not the history of page
    # ownership and reclamation needed to reproduce a paged execution.
    paged = bool(cache.get("pageLimit") or cache.get("pageGrows") or cache.get("pageHits"))
    if paged:
        summary["reference_count_match"] = None
        summary["reference_unavailable"] = "Elastic page transitions are not recorded in this trace."
        summary["page_counters"] = {k: v for k, v in cache.items() if k.startswith("page")}
    else:
        assert replay(routes, slots, verify=True) == (miss, 0)
        summary["reference_count_match"] = True
    if not quick and not paged:
        summary["modeled_decode_misses"] = {}
        for cap, half, discount in [
            (slots, 128, 0),
            (slots, 128, 0.25),
            (slots, 64, 1),
            (slots, 32, 1),
            (slots, 256, 1),
            (slots, 512, 1),
            (3072, 128, 1),
            (4096, 128, 1),
            (7680, 128, 1),
        ]:
            m, _ = replay(routes, cap, half, discount)
            label = f"{cap}/{half}/{discount}"
            summary["modeled_decode_misses"][label] = dict(
                misses=m, change_pct=round((m / miss - 1) * 100, 3) if miss else None
            )
            print(label, summary["modeled_decode_misses"][label], flush=True)
    (folder / "analysis.json").write_text(
        json.dumps(summary, indent=2), encoding="utf8"
    )


if __name__ == "__main__":
    assert __debug__
    ap = argparse.ArgumentParser()
    ap.add_argument("folder", type=Path)
    ap.add_argument("--quick", action="store_true")
    args = ap.parse_args()
    main(args.folder, args.quick)
