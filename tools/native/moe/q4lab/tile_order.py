"""Choose a sparse V2 tile cache from a separate development route trace.

Replay the existing ClassLRU model. A slot miss can use the sidecar only
after its first canonical pack. Rank repeat misses, not popular experts
already resident on the accelerator. No prompts, logits or hidden states
are emitted. Results are logical coverage, never throughput estimates.
"""

import argparse
import json
import struct
from collections import Counter
from pathlib import Path

from replay import Route, parse, replay


def words(stream, count):
    raw = stream.read(4 * count)
    if len(raw) != 4 * count:
        raise ValueError("incomplete route record")
    return struct.unpack(f"<{count}i", raw)


def observer_routes(stream):
    """Read MCALOOK1 while skipping all router features in constant space."""
    pending = []
    task = step = position = None
    while True:
        tag = stream.read(4)
        if not tag:
            break
        if len(tag) != 4:
            raise ValueError("truncated route tag")
        kind = struct.unpack("<i", tag)[0]
        if kind == -1:
            if pending or (task is not None and not step):
                raise ValueError("unfinished previous task")
            task, = words(stream, 1)
            if task < 0:
                raise ValueError("invalid task ID")
            step, position = 0, None
            yield None
        elif kind == -2 and task is not None:
            n, width, accepted, pos = words(stream, 4)
            if (n != step + 1 or not 0 <= accepted <= width <= 7 or pos < 0
                    or (position is not None and position != pos)
                    or len(pending) != 40 or any(r.rows != width + 1 for r in pending)):
                raise ValueError("invalid verification block")
            step, position = n, pos + accepted + 1
            for route in pending:
                route.step, route.keep = n - 1, accepted + 1
                yield route
            pending.clear()
        elif kind == 1 and task is not None:
            layer, rows = words(stream, 2)
            if not layer and pending:
                if step or len(pending) not in (39, 40):
                    raise ValueError("invalid prefill block")
                yield from pending
                pending.clear()
            if layer != len(pending) or layer >= 40 or not 1 <= rows <= 32:
                raise ValueError("invalid layer geometry")
            stream.seek(rows * (2048 + 256) * 4, 1)
            if words(stream, 3) != (2, layer, rows):
                raise ValueError("router and top-k records do not match")
            ids = bytes(words(stream, rows * 8))
            if any(len(set(ids[i:i + 8])) != 8 for i in range(0, len(ids), 8)):
                raise ValueError("duplicate expert in top-k")
            pending.append(Route(layer, rows, 0, 0, 0, ids, rows))
        else:
            raise ValueError("unsupported route sequence")
    if pending or not step:
        raise ValueError("incomplete trace")


def traces(path):
    with path.open("rb") as stream:
        if stream.read(8) == b"MCALOOK1":
            routes = []
            for row in observer_routes(stream):
                if row is None:
                    if routes:
                        yield routes
                        routes = []
                else:
                    routes.append(row)
            yield routes
        else:
            if not __debug__:
                raise ValueError("Q4 lab trace checks require an ordinary Python interpreter")
            stream.seek(0)
            yield parse(stream.read())[3]


def select(tasks, slots, bins, count):
    if not (256 <= slots <= 10240 and bins in (1, 4) and 1 <= count <= 256):
        raise ValueError("invalid slot capacity, resolution or cache size")
    repeated, misses = [Counter() for _ in range(40)], [Counter() for _ in range(40)]
    num_tasks = 0
    for routes in tasks:
        # No first-use discount for a retained host slot is modeled here.
        # Each task starts from an empty main cache and cold fingerprints.
        cold = [set() for _ in range(40)]

        def observe(route, missing, _):
            layer = route.layer
            misses[layer].update(missing)
            repeated[layer].update(e for e in missing if e in cold[layer])
            cold[layer].update(missing)

        replay(routes, slots, bins=bins, on_misses=observe)
        num_tasks += 1
    if not num_tasks:
        raise ValueError("empty calibration set")
    order, covered = [], 0
    for layer, scores in enumerate(repeated):
        ranked = sorted(range(256), key=lambda e: (-scores[e], -misses[layer][e], e))
        order.append(ranked[:count])
        covered += sum(scores[e] for e in ranked[:count])
    return order, {
        "tasks": num_tasks, "slots": slots, "bins": bins, "expertsPerLayer": count,
        "logicalDecodeMisses": sum(sum(c.values()) for c in misses),
        "logicalRepeatMisses": sum(sum(c.values()) for c in repeated),
        "selectedRepeatMisses": covered,
        "indexedBytes": 41 * 16384 + 40 * count * 1032192,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path, nargs="+")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--slots", type=int, required=True)
    parser.add_argument("--bins", type=int, choices=(1, 4), required=True)
    parser.add_argument("--count", type=int, required=True)
    args = parser.parse_args()
    tasks = (routes for file in args.trace for routes in traces(file))
    order, summary = select(tasks, args.slots, args.bins, args.count)
    with args.output.open("x", encoding="ascii", newline="\n") as stream:
        for layer, experts in enumerate(order):
            print(layer, *experts, file=stream)
    print(json.dumps(summary, sort_keys=True))


if __name__ == "__main__":
    main()
