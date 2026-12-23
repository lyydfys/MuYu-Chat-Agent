"""Compare shared and per-layer CRF pools on the same recorded decode routes.

Only logical expert refills are counted. No prediction, timing, prefetch slots
or production memory feasibility is assumed by this counterfactual.
"""

import argparse
import hashlib
import json
from dataclasses import replace
from pathlib import Path

from replay import parse, replay


def simulate(routes, slots, layers_per_pool, warmup=128, layers=40):
    if layers_per_pool < 1 or layers < 1 or layers % layers_per_pool or warmup < 0:
        raise ValueError("invalid grouping or warmup")
    pools = layers // layers_per_pool
    if not pools <= slots <= 256 * layers:
        raise ValueError("invalid slot count")
    # Start every layout with empty banks. A prefill batch can exceed a
    # single-layer window, so use only decode steps for the common warmup.
    groups = [[] for _ in range(pools)]
    steps = 0
    for r in routes:
        if r.step < 0:
            continue
        if r.step != steps // layers or r.layer != steps % layers:
            raise ValueError("non-contiguous decode")
        steps += 1
        groups[r.layer // layers_per_pool].append(replace(r, step=-1) if r.step < warmup else r)
    if steps % layers or steps <= layers * warmup:
        raise ValueError("empty or incomplete measurement")
    miss = 0
    for i, group in enumerate(groups):
        # Assign the exact total, distributing the remainder evenly.
        count = (i + 1) * slots // pools - i * slots // pools
        if any(len(set(r.ids)) > count for r in group):
            raise ValueError("expert union exceeds window")
        miss += replay(group, count)[0]
    return dict(slots=slots, layers_per_pool=layers_per_pool, misses=miss,
                measured_steps=steps // layers - warmup)


def study(data):
    if not __debug__:
        raise RuntimeError("trace integrity checks require assertions")
    _, slots, _, routes, _, _ = parse(data)
    reference, errors = replay(routes, slots, verify=True)
    if errors:
        raise ValueError("original route replay failed")
    rows = []
    for count, group in [(slots, 40), (slots, 8), (slots, 1),
                         (160 * 40, 40), (160 * 40, 1), (172 * 40, 1), (192 * 40, 1)]:
        row = simulate(routes, count, group)
        rows.append(row)
    return dict(trace_sha256=hashlib.sha256(data).hexdigest(),
                original_decode_misses=reference, excluded_decode_steps=128, rows=rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    args = parser.parse_args()
    print(json.dumps(study(args.trace.read_bytes()), indent=2))
