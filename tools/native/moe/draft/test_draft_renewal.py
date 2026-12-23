from itertools import product
import unittest
import numpy as np
from draft_renewal import conditional, evaluate, oracle_steps


class RenewalTest(unittest.TestCase):
    def test_explicit_draft_draws_and_replacements_given_multiple_target_texts(self):
        # q depends on both the start and the number of preceding accepted
        # draws. Compare all 16 output strings against forward enumeration
        # of independent draws and residual sampling.
        def target(text):
            p = .25 if text.endswith("0") else .65
            return np.array([p, 1.-p])

        def draft(origin, step):
            q = [.12, .81, .38, .67][(origin + step * 3) % 4]
            return np.array([q, 1.-q])

        results = {}

        def sample(text, origin, step, mass, rounds):
            if len(text) == 4:
                results.setdefault(text, np.zeros(2))
                results[text] += np.array([mass, rounds * mass])
                return
            p = target(text)
            if step == 2:
                for x in range(2):
                    sample(text + str(x), len(text)+1, 0, mass*p[x], rounds)
                return
            rounds += int(step == 0)
            q = draft(origin, step)
            residual = np.maximum(0., p-q)
            for proposal in range(2):
                a = min(1., p[proposal] / q[proposal])
                sample(text + str(proposal), origin, step+1, mass*q[proposal]*a, rounds)
                if a < 1.:
                    for x in range(2):
                        prob = (1.-a) * residual[x] / residual.sum()
                        sample(text + str(x), len(text)+1, 0, mass*q[proposal]*prob, rounds)
        sample("", 0, 0, 1., 0)
        self.assertEqual(len(results), 16)
        for text, (mass, weighted) in results.items():
            p = np.array([target(text[:i])[int(x)] for i, x in enumerate(text)])
            self.assertAlmostEqual(mass, p.prod(), places=12)
            a = np.zeros((4, 2))
            for i in range(4):
                for j in range(min(2, 4-i)):
                    a[i, j] = conditional(draft(i, j)[int(text[i+j])], p[i+j])
            self.assertAlmostEqual(evaluate(a).cost, weighted / mass, places=12)

    def test_gradient_and_boundaries(self):
        rng = np.random.default_rng(123)
        for n, width in product([1, 4, 19], [1, 5, 7]):
            a = rng.uniform(.05, .95, size=(n, width))
            costs = rng.uniform(.5, 2., size=n)
            result = evaluate(a, costs)
            direction = rng.normal(size=a.shape)
            d = 1.e-6 * direction
            grad = (evaluate(a+d, costs).cost - evaluate(a-d, costs).cost)/2.e-6
            self.assertAlmostEqual(grad, float((result.gradient*direction).sum()), places=7)
            self.assertEqual(evaluate(a*0).cost, n)
            self.assertEqual(evaluate(a*0+1).cost, (n+width)//(width+1))
            self.assertTrue((result.gradient[-1] == 0).all())
            self.assertTrue(np.allclose(result.stop_mass.sum(1), 1.))

    def test_early_stop_can_skip_a_later_bad_origin(self):
        s = np.zeros((5, 3), dtype=bool)
        s[0, 0] = True
        s[1] = True
        self.assertEqual(evaluate(s).cost, 4.)
        self.assertEqual(oracle_steps(s), 2)
        self.assertGreater(evaluate(s).gradient[0, 0], 0.)

    def test_bad_inputs(self):
        for value in (np.nan, np.inf, -1., 1.1):
            with self.assertRaises(ValueError):
                evaluate([[value]])
        with self.assertRaises(ValueError):
            conditional(.2, 0.)
        with self.assertRaises(ValueError):
            evaluate([[.2]], [1., 2.])
        with self.assertRaises(ValueError):
            oracle_steps(np.ones((3, 5)))


if __name__ == "__main__":
    unittest.main()
