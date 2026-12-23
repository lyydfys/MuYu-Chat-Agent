import itertools
import unittest
from refill_floor import minimum_refills


def exhaustive(routes, slots, warm):
    states = {frozenset(warm): 0}
    for request in routes:
        pinned = frozenset(request)
        next_states = {}
        for prev, cost in states.items():
            c = cost + len(pinned - prev)
            rest = prev - pinned
            for keep in itertools.combinations(rest, min(len(rest), slots - len(pinned))):
                state = pinned.union(keep)
                next_states[state] = min(c, next_states.get(state, c))
        states = next_states
    return min(states.values())


class RefillTest(unittest.TestCase):
    def test_identical_to_all_legal_evictions(self):
        choices = [(1, 2), (2, 3), (1,), (0, 0), (3,)]
        for routes in itertools.product(choices, repeat=4):
            for slots in (2, 3):
                for warm in ((), (0, 2)):
                    expected = exhaustive(routes, slots, warm)
                    self.assertEqual(sum(minimum_refills(routes, slots, warm)), expected)

    def test_long_cycle_and_heap_compaction(self):
        routes = [(i%4, (i+2)%4) for i in range(200)]
        self.assertEqual(sum(minimum_refills(routes, 3)), exhaustive(routes, 3, ()))

    def test_refuses_invalid_routes(self):
        for routes, n, w in [([], 3, ()), ([()], 3, ()), ([(1, 2)], 1, ()), ([(2,)], 1, (1, 2))]:
            with self.assertRaises(ValueError):
                minimum_refills(routes, n, w)


if __name__ == "__main__":
    unittest.main()
