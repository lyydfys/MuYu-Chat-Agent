"""Compare packed host tiers on identical device evictions and fixed capacities.

The trace contains no page residency or memory pressure timeline. Metrics
describe logical transfers only. Neither disk traffic nor time is inferred.
"""

import argparse
import hashlib
import json
import math
from collections import OrderedDict
from pathlib import Path

from replay import f32, parse

STRIDE = 344064
KEYS = 40 * 256


class Host:
    def __init__(self, chunks, exclusive):
        if not 1 <= chunks <= KEYS // 16:
            raise ValueError("host chunk count")
        self.exclusive = exclusive
        self.slots = [-1] * (chunks * 48)
        self.used = [0] * len(self.slots)
        self.index = {}
        self.freq = [0] * (KEYS * 3)
        self.random = 1
        self.generation = self.lookups = self.hits = self.writes = 0
        self.duplicates = self.samples = 0

    def reserve(self, key):
        threshold = 6 if self.exclusive else 3
        if key in self.index or self.freq[key] < threshold:
            return
        chosen = -1
        if not self.exclusive and len(self.index) < len(self.slots):
            chosen = len(self.index)
        else:
            lowest = self.freq[key] - (3 if self.exclusive else 0)
            for _ in range(4):
                self.random = (self.random * 1664525 + 1013904223) & 0xffffffff
                i = (self.random * len(self.slots)) >> 32
                if self.used[i] == self.generation:
                    continue
                old = self.slots[i]
                if old == -1:
                    chosen = i
                    break
                score = self.freq[old]
                if score < lowest or (score == lowest and self.generation - self.used[i] > 4096):
                    lowest, chosen = score, i
        if chosen == -1:
            return
        old = self.slots[chosen]
        if old != -1:
            del self.index[old]
        self.index[key] = chosen
        self.slots[chosen] = key
        self.used[chosen] = self.generation
        self.writes += 1

    def update(self, route, fills, resident):
        self.generation += 1
        promoted = {}
        if self.exclusive:
            for incoming, _ in fills:
                for part in range(3):
                    key = incoming * 3 + part
                    pos = self.index.pop(key, None)
                    if pos is not None:
                        self.slots[pos] = -1
                        self.used[pos] = self.generation
                        promoted[key] = pos
        if route.rows > 8:
            return
        for part in range(3):
            for incoming, displaced in fills:
                key = incoming * 3 + part
                self.lookups += 1
                if self.lookups % 65536 == 0:
                    self.freq = [count >> 1 for count in self.freq]
                self.freq[key] = min(65535, self.freq[key] + 1)
                if self.exclusive:
                    self.hits += key in promoted
                    if displaced is not None:
                        self.reserve(displaced * 3 + part)
                elif key in self.index:
                    self.used[self.index[key]] = self.generation
                    self.hits += 1
                else:
                    self.reserve(key)
        if any(self.slots[i] != -1 for i in promoted.values()):
            raise ValueError("reused a pinned source")
        if route.layer == 39 and route.step >= 0:
            copies = sum(key // 3 in resident for key in self.index)
            if self.exclusive and copies:
                raise ValueError("simultaneous host and bank ownership")
            self.duplicates += copies
            self.samples += 1

    def metrics(self):
        return dict(exclusive=self.exclusive, host_slots=len(self.slots),
                    hits=self.hits, writes=self.writes, write_bytes=self.writes * STRIDE,
                    lookup_parts=self.lookups,
                    source_bytes=(self.lookups - self.hits) * STRIDE,
                    avg_duplicate_bytes=self.duplicates * STRIDE // self.samples)


def study(data, chunks):
    if not __debug__:
        raise RuntimeError("trace validation requires assertions")
    _, capacity, _, routes, _, _ = parse(data)
    tiers = [Host(chunks, mode) for mode in (False, True)]
    freq, last, clock = [0.0] * KEYS, [-1] * KEYS, [0] * 40
    queues = [OrderedDict() for _ in range(8)]
    resident = {}
    decode = 0
    for r in routes:
        il = r.layer
        seen = dict.fromkeys(il * 256 + x for x in r.ids)
        if len(seen) > capacity:
            raise ValueError("bank too small for route")
        missing = []
        for key in seen:
            decay = f32(2 ** (-(clock[il] - last[key]) / 128))
            freq[key] = f32(f32(freq[key] * decay) + 1)
            last[key] = clock[il]
            cls = min(7, int(math.log2(freq[key])))
            if key in resident:
                queues[resident[key]].pop(key)
                queues[cls][key] = None
                resident[key] = cls
            else:
                missing.append(key)
        if len(missing) != r.misses:
            raise ValueError(f"device mismatch at {r.step}/{r.layer}")
        if r.step >= 0:
            decode += len(missing)
        fills = []
        for key in sorted(missing):
            victim = None
            if len(resident) >= capacity:
                best = -1
                for cls, queue in enumerate(queues):
                    for old in queue:
                        if old in seen:
                            continue
                        score = (clock[old // 256] - last[old]) / (1 << cls)
                        if score > best:
                            victim, best = old, score
                        break
                queues[resident.pop(victim)].pop(victim)
            cls = min(7, int(math.log2(freq[key])))
            queues[cls][key] = None
            resident[key] = cls
            fills.append((key, victim))
        clock[il] += r.rows
        for host in tiers:
            host.update(r, fills, resident)
    if not tiers[0].samples:
        raise ValueError("no full decode steps")
    return dict(sha256=hashlib.sha256(data).hexdigest(), steps=tiers[0].samples,
                verified_routes=len(routes), device_slots=capacity, decode_misses=decode,
                host=[tier.metrics() for tier in tiers])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    parser.add_argument("--chunks", type=int, required=True, help="16 experts per RAM chunk")
    args = parser.parse_args()
    print(json.dumps(study(args.trace.read_bytes(), args.chunks), indent=2))
