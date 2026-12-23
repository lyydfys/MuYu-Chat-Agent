"""Replay an online expert reuse estimator on a strict ClassLRU trace.

Only layer, batch size and current top-8 IDs reach the predictor. Recorded
misses validate the baseline. Steps are used solely for reporting. The prior
and probability bins were explored on width-three data. This reports logical
misses without estimating physical reads, overlap or device latency.
"""

import argparse
import hashlib
import json
import math
from pathlib import Path

from replay import f32, parse, replay


class ReusePool:
    """Estimate next-route reuse from closed, per-layer observations."""

    def __init__(self, capacity):
        if capacity < 1:
            raise ValueError("empty pool")
        self.capacity = capacity
        self.clock = [0] * 40
        self.last = [-1] * 10240
        self.freq = [0.0] * 10240
        self.signature = [0] * 10240
        self.pending = [0] * 10240
        self.success = [0] * 8192
        self.trials = [0] * 8192
        self.queues = [{} for _ in range(129)]
        self.resident = {}
        self.decay = [f32(2 ** (-i / 128)) for i in range(16385)]

    def discount(self, dt):
        return self.decay[dt] if dt < len(self.decay) else f32(2 ** (-dt / 128))

    def predict(self, key, now, rows, selected):
        previous = self.last[key]
        if previous >= 0:
            # Count both reuse and non-reuse, including evicted keys.
            old = self.pending[key]
            self.trials[old] += 1
            self.success[old] += selected
        if selected:
            gap = now - previous
            freq = f32(f32(self.freq[key] * self.discount(gap)) + 1)
            self.freq[key] = freq
            self.last[key] = now
            gap_bin = min(7, int(math.log2(1 + gap / 4)))
            self.signature[key] = int(4 * math.log2(freq)) + 64 * gap_bin
        age = now - self.last[key] + rows
        age_bin = min(15, int(2 * math.log2(1 + age / 4)))
        idx = 16 * self.signature[key] + age_bin
        self.pending[key] = idx
        prior = min(1, 4 * self.freq[key] * self.discount(age) * 0.693 / 128)
        probability = (self.success[idx] + 64 * prior) / (self.trials[idx] + 64)
        return int(probability * 128)

    def evict(self, pinned):
        for queue in self.queues:
            # Among tied predictions, prefer a layer just processed.
            for key in reversed(queue):
                if key not in pinned:
                    del queue[key]
                    del self.resident[key]
                    return
        raise RuntimeError("no unpinned victim")

    def plan(self, layer, rows, ids):
        base = layer * 256
        pinned = {base + expert for expert in ids}
        if len(pinned) > self.capacity:
            raise ValueError("current route exceeds capacity")
        missing = []
        now = self.clock[layer]
        for key in range(base, base + 256):
            selected = key in pinned
            if self.last[key] < 0 and not selected:
                continue
            score = self.predict(key, now, rows, selected)
            if key in self.resident:
                del self.queues[self.resident[key]][key]
                self.queues[score][key] = None
                self.resident[key] = score
            elif selected:
                missing.append((key, score))
        for key, score in missing:
            if len(self.resident) == self.capacity:
                self.evict(pinned)
            self.queues[score][key] = None
            self.resident[key] = score
        self.clock[layer] += rows
        return len(missing)


def compare(routes, slots):
    replay(routes, slots, verify=True)
    pool = ReusePool(slots)
    steps = 1 + max((route.step for route in routes), default=-1)
    counts = {"prefill": [0, 0], "decode": [0, 0], "final_quarter": [0, 0]}
    for route in routes:
        missing = pool.plan(route.layer, route.rows, route.ids)
        groups = ["prefill"] if route.step < 0 else ["decode"]
        if steps and route.step >= steps * 3 // 4:
            groups.append("final_quarter")
        for group in groups:
            counts[group][0] += route.misses
            counts[group][1] += missing
    return {
        group: dict(baseline=base, online=online,
                    change_pct=round((online / base - 1) * 100, 3) if base else None)
        for group, (base, online) in counts.items()
    }


def main(path):
    if not __debug__:
        raise RuntimeError("enable assertions for strict trace validation")
    data = path.read_bytes()
    _, slots, _, routes, _, _ = parse(data)
    result = compare(routes, slots)
    print(json.dumps(dict(sha256=hashlib.sha256(data).hexdigest(), slots=slots,
                          routes=len(routes), logical_misses=result)), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    main(parser.parse_args().trace)
