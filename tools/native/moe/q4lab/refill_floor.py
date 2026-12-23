"""Offline minimum expert refills at fixed capacity, assuming future knowledge.

Each route is an atomic set of equally sized slots. A consumer requires
all the distinct experts in that call simultaneously, including prefills.
Evict the non-pinned expert whose next demand is farthest away. The usual
exchange argument for MIN still holds since all current keys are pinned.
"""
import heapq
from collections import Counter


def minimum_refills(routes, slots, warm=()):
    """Return misses by call. Every caller chooses its own initial state."""
    if not isinstance(slots, int) or slots <= 0:
        raise ValueError("bad slot capacity")
    groups = [tuple(dict.fromkeys(ids)) for ids in routes]
    if not groups or any(not ids or len(ids) > slots for ids in groups):
        raise ValueError("empty route or insufficient simultaneous slots")
    initial = set(warm)
    if len(initial) > slots:
        raise ValueError("initial set exceeds capacity")
    end = len(groups)
    successor = {}
    future = [None] * end
    for step in range(end - 1, -1, -1):
        future[step] = {key: successor.get(key, end) for key in groups[step]}
        for key in groups[step]:
            successor[key] = step
    live = {key: successor.get(key, end) for key in initial}
    queue = [(-v, k) for k, v in live.items()]
    heapq.heapify(queue)
    misses = []
    for step, following in enumerate(future):
        # Temporarily take pinned items out of the eviction set. Stale heap
        # entries are invalidated by a key's updated next-use position.
        hit = sum(live.pop(k, None) is not None for k in following)
        misses.append(len(following) - hit)
        while len(live) + len(following) > slots:
            when, victim = heapq.heappop(queue)
            if live.get(victim) == -when:
                del live[victim]
        live.update(following)
        for key, when in following.items():
            heapq.heappush(queue, (-when, key))
        if len(queue) > 4 * slots:
            queue = [(-v, k) for k, v in live.items()]
            heapq.heapify(queue)
    return misses


def compare(routes, slots, warm=()):
    counts = minimum_refills(routes, slots, warm)
    return dict(slots=slots, calls=len(routes), cold_misses=sum(counts),
                calls_with_misses=sum(v > 0 for v in counts),
                histogram=dict(sorted(Counter(counts).items())))
