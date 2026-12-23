"""Exact distribution oracle for history and conditional DFlash2 proposals."""
import unittest
from collections import defaultdict
from fractions import Fraction
from itertools import product


def normalized(weights):
    return tuple(Fraction(x, sum(weights)) for x in weights)


def outcomes(p, q):
    """Yield (token, accepted, mass), accounting for each possible failed draw."""
    residual = [max(0, a - b) for a, b in zip(p, q)]
    total = sum(residual)
    for token, prob in enumerate(q):
        if not prob:
            continue
        accept = min(1, p[token] / prob)
        if accept:
            yield token, True, prob * accept
        if accept < 1:
            for replacement, mass in enumerate(residual):
                if mass:
                    yield replacement, False, prob * (1 - accept) * mass / total


def distribution(policy, limit=6, stop=None):
    # None marks the start of a new block. Zero marks a bonus draw.
    states = {((), None): Fraction(1)}
    finished = defaultdict(Fraction)
    while states:
        following = defaultdict(Fraction)
        for (prefix, left), mass in states.items():
            if len(prefix) == limit or prefix[-1:] == (2,):
                finished[prefix] += mass
                continue
            if left is None:
                left = min(policy(prefix), limit - len(prefix) - 1)
            elif left and stop is not None and stop(prefix, left):
                # Keep all earlier draws. Choose whether to draw the next
                # proposal before inspecting that proposal or a target draw.
                left = 0
            prior = prefix[-1] if prefix else 0
            p = normalized((1 + prior, 3 - prior, 1 + len(prefix) % 2))
            if not left:
                draws = ((k, False, x) for k, x in enumerate(p))
            else:
                # Switch between a point mass and a conditional sparse q based
                # on the already verified prefix. Include EOG in both supports.
                q = (normalized((0, 1, 0)) if prior == 1 else
                     normalized((left, 0, 2 if len(prefix) % 2 else 1)))
                draws = outcomes(p, q)
            for token, accepted, weight in draws:
                next_left = left - 1 if accepted else None
                following[(prefix + (token,), next_left)] += mass * weight
        states = following
    return dict(finished)


class DraftRejectionTest(unittest.TestCase):
    def test_all_three_token_pairs_including_point_mass_and_disjoint_support(self):
        distributions = {normalized(x) for x in product(range(5), repeat=3) if sum(x)}
        self.assertEqual(len(distributions), 91)
        for p, q in product(distributions, repeat=2):
            result = [0, 0, 0]
            accepted = 0
            for token, success, mass in outcomes(p, q):
                result[token] += mass
                if success:
                    accepted += mass
            self.assertEqual(tuple(result), p)
            self.assertEqual(accepted, sum(map(min, p, q)))

    def test_sequence_eog_bonus_residual_and_width_zero(self):
        target = distribution(lambda _: 0)
        self.assertEqual(sum(target.values()), 1)
        for width in range(1, 8):
            with self.subTest(width=width):
                self.assertEqual(distribution(lambda _: width), target)
        self.assertEqual(distribution(lambda x: (sum(x) + len(x) + 3) % 8), target)

    def test_post_draw_path_choice_is_biased(self):
        p = normalized((1, 1, 0))
        biased = p[0] + p[1] * p[0]
        self.assertEqual(biased, Fraction(3, 4))
        self.assertNotEqual(biased, p[0])

    def test_prefix_dependent_early_bonus(self):
        expected = distribution(lambda _: 0, limit=8)
        for width in (5, 6, 7):
            stopped = distribution(lambda _: width, limit=8,
                                   stop=lambda prefix, left: left <= 4 and prefix[-1] == 1)
            self.assertEqual(expected, stopped)


if __name__ == "__main__":
    unittest.main()
