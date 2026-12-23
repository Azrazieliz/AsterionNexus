"""Future adversarial mathematical proof checks; never product acceptance.

These source fixtures intentionally include forged enclosure claims. They are
not executed or materialized during the Checkpoint 19 code-only phase.
"""
from copy import deepcopy
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_mechanics import verify_continuous


POLICY = {"maximumIntervals": 4096, "maximumDepth": 32, "minimumParameterWidth": 2.0 ** -32, "scaledTolerance": 0.0}
ARITHMETIC = {"precisionBits": 128, "maximumIntegerBits": 2048, "maximumSeriesTerms": 96,
              "maximumSubintervals": 4096, "maximumExpressionNodes": 128, "maximumExpressionDepth": 32}


def path(start=2.0, end=3.0):
    return {"kind": "linear-coordinate", "parameter": [0.0, 1.0], "startTime": 0.0, "dt": 1.0,
        "startCoordinates": [start], "endCoordinates": [end], "startVelocity": [end - start], "endVelocity": [end - start],
        "coordinateUnits": ["m"], "velocitySemantics": "derivative-of-the-same-retained-coordinate-path"}


def claim(expression, actual_path, enclosure, *, kind="nonnegative"):
    constraint = {"id": "actual-contact", "expression": expression, "kind": kind, "compliance": 0.0, "residualScale": 1.0}
    row = {"id": constraint["id"], "index": 0, "expression": deepcopy(expression), "kind": kind,
        "allowedResidual": {"minimum": -0.0, "maximum": None if kind == "nonnegative" else 0.0},
        "intervals": [{"parameter": [0.0, 1.0], "depth": 0, "bound": enclosure, "classification": "proved" if enclosure is not None else "unresolved"}],
        "coverageComplete": True, "state": "proved" if enclosure is not None else "unresolved"}
    certificate = {"schema": "asterion.mechanical-continuous-verification/1", "numericPolicy": "outward-interval-binary64-series-v1",
        "expressionSemantics": "real-functions-over-exact-binary64-literals", "scope": "all-zero-compliance-input-constraints",
        "path": deepcopy(actual_path), "constraints": [row], "coverageComplete": True, "state": row["state"]}
    return certificate, [constraint]


class IndependentContinuousProof(unittest.TestCase):
    def observe(self, certificate, constraints, actual_path, *, arithmetic=None):
        budget = Budget(32 << 20, 1_000_000_000, 1 << 20)
        result = verify_continuous(certificate, constraints=constraints, expected_path=actual_path,
            production_policy=POLICY, arithmetic_policy=arithmetic or ARITHMETIC, budget=budget)
        self.assertEqual(budget.reservations, 0)
        return result

    def test_positive_linear_path_is_checked_between_samples(self):
        actual = path()
        certificate, constraints = claim({"op": "coordinate", "index": 0}, actual, [1.5, 3.5])
        result = self.observe(certificate, constraints, actual)
        self.assertEqual(result["verdict"], "true")
        self.assertEqual(result["geometricContactSetCompleteness"], "not_observed")
        self.assertGreater(result["independentIntervals"], 1)

    def test_forged_endpoint_only_collision_claim_is_false(self):
        actual = path(-2.0, 2.0)
        q = {"op": "coordinate", "index": 0}
        expression = {"op": "sub", "args": [{"op": "mul", "args": [q, q]}, 1.0]}
        certificate, constraints = claim(expression, actual, [0.0, 4.0])
        self.assertEqual(self.observe(certificate, constraints, actual)["verdict"], "false")

    def test_omitted_path_interval_and_changed_source_are_invalid(self):
        actual = path()
        certificate, constraints = claim(1.0, actual, [0.5, 1.5])
        certificate["constraints"][0]["intervals"][0].update(parameter=[0.0, 0.5], depth=1)
        with self.assertRaises(OwnedFault):
            self.observe(certificate, constraints, actual)
        certificate, constraints = claim(1.0, actual, [0.5, 1.5])
        certificate["constraints"][0]["expression"] = 2.0
        with self.assertRaises(OwnedFault):
            self.observe(certificate, constraints, actual)

    def test_unclosed_domain_and_independent_limit_stay_unknown(self):
        actual = path()
        certificate, constraints = claim({"op": "div", "args": [1.0, 0.0]}, actual, None)
        self.assertEqual(self.observe(certificate, constraints, actual)["verdict"], "unknown")
        certificate, constraints = claim({"op": "coordinate", "index": 0}, actual, [1.5, 3.5])
        self.assertEqual(self.observe(certificate, constraints, actual, arithmetic={**ARITHMETIC, "maximumSubintervals": 1})["verdict"], "unknown")

    def test_exact_real_function_identities_use_independent_arithmetic(self):
        actual = path()
        expressions = [{"op": "sin", "args": [0.0]}, {"op": "log", "args": [1.0]},
            {"op": "sub", "args": [{"op": "cos", "args": [0.0]}, 1.0]},
            {"op": "sub", "args": [{"op": "exp", "args": [0.0]}, 1.0]},
            {"op": "sub", "args": [{"op": "sqrt", "args": [4.0]}, 2.0]},
            {"op": "atan2", "args": [0.0, 1.0]}]
        for expression in expressions:
            certificate, constraints = claim(expression, actual, [0.0, 0.0], kind="equal")
            self.assertEqual(self.observe(certificate, constraints, actual)["verdict"], "true")
