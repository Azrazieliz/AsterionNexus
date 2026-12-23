"""Independent integer-interval checking of actual continuous motion proofs.

This verifier shares neither the production integrator nor its floating-point
interval kernel. Every interval endpoint is an integer multiple of an explicit
power of two; Python integer arithmetic supplies directed exact rounding. Real
transcendentals use bounded series/remainders. Geometry/contact-set completeness
and agreement with rendered surfaces require their separate observations.
Nothing is evaluated on import.
"""
from __future__ import annotations

from dataclasses import dataclass
import math
import struct

from .contracts import OwnedFault, digest
from .conformance import reserved


def fail(message, **details):
    raise OwnedFault("invalid_continuous_certificate", message, **details)


def finite(value):
    if type(value) not in (int, float):
        fail("A mechanical literal must be an actual finite binary64 number")
    try:
        result = float(value)
    except OverflowError as error:
        raise OwnedFault("invalid_continuous_certificate", "Mechanical literal exceeds binary64") from error
    if not math.isfinite(result):
        fail("A mechanical literal is nonfinite")
    return result


def same(a, b):
    if type(a) in (int, float) and type(b) in (int, float):
        # Production semantics are real functions over binary64 literals;
        # signed zeros denote the same real zero in that declared semantics.
        x, y = finite(a), finite(b)
        return x == y and (x == 0 or struct.pack("<d", x) == struct.pack("<d", y))
    if type(a) is not type(b):
        return False
    if isinstance(a, dict):
        return set(a) == set(b) and all(same(a[key], b[key]) for key in a)
    if isinstance(a, list):
        return len(a) == len(b) and all(same(x, y) for x, y in zip(a, b))
    return a == b


class ProofExtent(Exception):
    """The independently frozen arithmetic precision cannot close this proof."""


@dataclass(frozen=True, slots=True)
class Interval:
    low: int
    high: int


class IntegerIntervals:
    def __init__(self, budget, policy):
        required = {"precisionBits", "maximumIntegerBits", "maximumSeriesTerms", "maximumSubintervals",
                    "maximumExpressionNodes", "maximumExpressionDepth"}
        if not isinstance(policy, dict) or set(policy) != required or any(type(value) is not int or value <= 0 for value in policy.values()):
            fail("Independent interval arithmetic requires every frozen positive resource/precision dimension")
        if policy["precisionBits"] < 32 or policy["maximumExpressionDepth"] > 128 or policy["maximumIntegerBits"] < policy["precisionBits"] + 8:
            fail("Independent fixed-point precision has no integer workspace")
        self.budget, self.policy = budget, dict(policy)
        self.bits, self.maximum = policy["precisionBits"], policy["maximumIntegerBits"]
        # Admit integer operation scratch, cached constants and series state
        # before creating the scale or any large intermediate integer.
        self.reservation = (self.maximum + 7) // 8 * 192 + 65536
        budget.charge(reserve=self.reservation)
        self.scale = 1 << self.bits
        self.zero, self.one = Interval(0, 0), Interval(self.scale, self.scale)
        self._pi, self._log_two = None, None

    def close(self):
        if self.reservation:
            self.budget.release(self.reservation)
            self.reservation = 0

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def admit(self, low, high):
        if low > high:
            fail("Independent arithmetic produced an inverted interval")
        if max(abs(low).bit_length(), abs(high).bit_length()) > self.maximum:
            raise ProofExtent("independent integer endpoint extent")
        return Interval(low, high)

    def cost(self, *values, product=False):
        bits = [max(1, abs(value).bit_length()) for value in values]
        if any(value > self.maximum * 2 + 8 for value in bits):
            raise ProofExtent("independent intermediate extent")
        self.budget.charge(work=1 + (sum(bits) ** 2 if product else sum(bits)) // 32)

    def integer(self, value):
        self.cost(value, self.scale, product=True)
        result = value * self.scale
        return self.admit(result, result)

    def real(self, value):
        numerator, denominator = finite(value).as_integer_ratio()
        self.cost(numerator, denominator, self.scale, product=True)
        numerator *= self.scale
        return self.admit(numerator // denominator, -((-numerator) // denominator))

    def neg(self, a):
        return None if a is None else self.admit(-a.high, -a.low)

    def add(self, a, b):
        if a is None or b is None:
            return None
        self.cost(a.low, a.high, b.low, b.high)
        return self.admit(a.low + b.low, a.high + b.high)

    def sub(self, a, b):
        return self.add(a, self.neg(b))

    def mul(self, a, b):
        if a is None or b is None:
            return None
        self.cost(a.low, a.high, b.low, b.high, product=True)
        products = (a.low * b.low, a.low * b.high, a.high * b.low, a.high * b.high)
        return self.admit(min(products) // self.scale, -((-max(products)) // self.scale))

    def div(self, a, b):
        if a is None or b is None or b.low <= 0 <= b.high:
            return None
        self.cost(a.low, a.high, b.low, b.high, self.scale, product=True)
        pairs = ((x * self.scale, y) for x in (a.low, a.high) for y in (b.low, b.high))
        bounds = [(x // y, -((-x) // y)) for x, y in pairs]
        return self.admit(min(row[0] for row in bounds), max(row[1] for row in bounds))

    def square(self, a):
        if a is None:
            return None
        self.cost(a.low, a.high, product=True)
        low = 0 if a.low <= 0 <= a.high else min(abs(a.low), abs(a.high)) ** 2
        high = max(abs(a.low), abs(a.high)) ** 2
        return self.admit(low // self.scale, -((-high) // self.scale))

    def sqrt(self, a):
        if a is None or a.low < 0:
            return None
        self.cost(a.low, a.high, self.scale, product=True)
        low, high = math.isqrt(a.low * self.scale), math.isqrt(a.high * self.scale)
        return self.admit(low, high + int(high * high != a.high * self.scale))

    def scale_two(self, a, exponent):
        if a is None:
            return None
        if abs(exponent) > self.maximum:
            raise ProofExtent("independent binary scaling extent")
        if exponent >= 0:
            self.cost(a.low, a.high, 1 << exponent, product=True)
            return self.admit(a.low << exponent, a.high << exponent)
        factor = 1 << -exponent
        self.cost(a.low, a.high, factor, product=True)
        return self.admit(a.low // factor, -((-a.high) // factor))

    def error(self, value, radius):
        if value is None or radius is None or radius.high < 0:
            return None
        return self.add(value, Interval(-radius.high, radius.high))

    def atan_series(self, value):
        if value is None or max(abs(value.low), abs(value.high)) > self.scale // 2:
            raise ProofExtent("independent arctangent reduction did not enclose a convergent interval")
        square, term, total = self.square(value), value, value
        magnitude = Interval(0, max(abs(value.low), abs(value.high)))
        absolute, absolute_square = magnitude, self.square(magnitude)
        remainder = None
        for n in range(1, self.policy["maximumSeriesTerms"] + 1):
            term = self.neg(self.mul(term, square))
            total = self.add(total, self.div(term, self.integer(2 * n + 1)))
            absolute = self.mul(absolute, absolute_square)
            remainder = self.div(self.mul(absolute, absolute_square), self.integer(2 * n + 3))
            if remainder.high <= 1:
                break
        return self.error(total, remainder)

    def pi(self):
        if self._pi is None:
            # Machin's identity with independently enclosed alternating
            # series supplies pi; no libm constant or assumed ULP bound.
            a = self.atan_series(self.div(self.one, self.integer(5)))
            b = self.atan_series(self.div(self.one, self.integer(239)))
            self._pi = self.sub(self.mul(self.integer(16), a), self.mul(self.integer(4), b))
        return self._pi

    def trig(self, value, cosine=False):
        if value is None:
            return None
        pi = self.pi()
        full = Interval(-self.scale, self.scale)
        if value.high - value.low >= 2 * pi.low:
            return full
        half = self.scale_two(pi, -1)
        denominator = half.low + half.high
        quotient = (value.low + value.high + denominator // 2) // denominator
        reduced = self.sub(value, self.mul(self.integer(quotient), half))
        radius = max(abs(reduced.low), abs(reduced.high))
        if radius > 2 * self.scale:
            return full
        quadrant = quotient % 4
        use_cosine = quadrant % 2 == (0 if cosine else 1)
        sign = -1 if (quadrant in (1, 2) if cosine else quadrant in (2, 3)) else 1
        term, bound = self.one, self.one
        total = self.one if use_cosine else self.zero
        magnitude = Interval(radius, radius)
        remainder = None
        for degree in range(1, self.policy["maximumSeriesTerms"] + 1):
            term = self.div(self.mul(term, reduced), self.integer(degree))
            bound = self.div(self.mul(bound, magnitude), self.integer(degree))
            if degree % 2 == (0 if use_cosine else 1):
                total = self.add(total, self.neg(term) if degree // 2 % 2 else term)
            remainder = self.div(self.mul(bound, magnitude), self.integer(degree + 1))
            if remainder.high <= 1:
                break
        total = self.error(total, remainder)
        if sign < 0:
            total = self.neg(total)
        return self.admit(max(-self.scale, total.low), min(self.scale, total.high))

    def exp_point(self, point):
        # Halving and repeated squaring avoid a shared log(2) range reducer.
        exponent = max(0, abs(point).bit_length() - self.bits + 2)
        reduced = self.scale_two(Interval(point, point), -exponent)
        radius = Interval(max(abs(reduced.low), abs(reduced.high)), max(abs(reduced.low), abs(reduced.high)))
        if radius.high > self.scale // 2:
            raise ProofExtent("independent exponential reduction extent")
        term, absolute, total, remainder = self.one, self.one, self.one, None
        for n in range(1, self.policy["maximumSeriesTerms"] + 1):
            term = self.div(self.mul(term, reduced), self.integer(n))
            absolute = self.div(self.mul(absolute, radius), self.integer(n))
            total = self.add(total, term)
            # e^|r| < 2 for |r| <= 1/2, so the real Lagrange remainder
            # is enclosed by twice the next absolute factorial term.
            remainder = self.mul(self.integer(2), self.div(self.mul(absolute, radius), self.integer(n + 1)))
            if remainder.high <= 1:
                break
        total = self.error(total, remainder)
        total = Interval(max(0, total.low), max(0, total.high))
        for _ in range(exponent):
            total = self.square(total)
        return total

    def log_series(self, value):
        y = self.div(self.sub(value, self.one), self.add(value, self.one))
        square, term, total = self.square(y), y, y
        remainder = None
        for n in range(1, self.policy["maximumSeriesTerms"] + 1):
            term = self.mul(term, square)
            total = self.add(total, self.div(term, self.integer(2 * n + 1)))
            remainder = self.div(self.mul(term, square), self.mul(self.integer(2 * n + 3), self.sub(self.one, square)))
            if remainder is None:
                return None
            if remainder.high <= 1:
                break
        return self.mul(self.integer(2), self.add(total, Interval(0, remainder.high)))

    def log_point(self, point):
        if point <= 0:
            return None
        exponent = point.bit_length() - 1 - self.bits
        mantissa = self.scale_two(Interval(point, point), -exponent)
        if self._log_two is None:
            self._log_two = self.log_series(self.integer(2))
        return self.add(self.log_series(mantissa), self.mul(self.integer(exponent), self._log_two))

    def atan_point(self, point):
        negative = point < 0
        value = Interval(abs(point), abs(point))
        reciprocal = value.low > self.scale
        if reciprocal:
            value = self.div(self.one, value)
        shifted = value.high > self.scale // 2
        if shifted:
            value = self.div(self.sub(value, self.one), self.add(value, self.one))
        result = self.atan_series(value)
        if shifted:
            result = self.add(result, self.scale_two(self.pi(), -2))
        if reciprocal:
            result = self.sub(self.scale_two(self.pi(), -1), result)
        return self.neg(result) if negative else result

    def angle_point(self, y, x):
        if x == 0:
            if y == 0:
                return None
            result = self.scale_two(self.pi(), -1)
            return self.neg(result) if y < 0 else result
        ratio = self.div(Interval(y, y), Interval(x, x))
        lower, upper = self.atan_point(ratio.low), self.atan_point(ratio.high)
        result = Interval(lower.low, upper.high)
        if x < 0:
            result = self.add(result, self.pi()) if y >= 0 else self.sub(result, self.pi())
        return result

    def unary(self, operation, value):
        if value is None:
            return None
        if operation == "neg":
            return self.neg(value)
        if operation == "sqrt":
            return self.sqrt(value)
        if operation in ("sin", "cos"):
            return self.trig(value, operation == "cos")
        if operation in ("exp", "log"):
            function = self.exp_point if operation == "exp" else self.log_point
            lower, upper = function(value.low), function(value.high)
            return None if lower is None or upper is None else Interval(lower.low, upper.high)
        fail("Unknown independent mechanical unary operation", operation=operation)

    def path(self, path, parameter, index, velocity):
        if type(index) is not int or not 0 <= index < len(path["startCoordinates"]):
            fail("Actual constraint selects an absent coordinate")
        q0, q1 = self.real(path["startCoordinates"][index]), self.real(path["endCoordinates"][index])
        dt, one, two, three, six = self.real(path["dt"]), self.one, self.integer(2), self.integer(3), self.integer(6)
        u = parameter
        if path["kind"] == "linear-coordinate":
            return self.div(self.sub(q1, q0), dt) if velocity else self.add(self.mul(self.sub(one, u), q0), self.mul(u, q1))
        v0, v1 = self.real(path["startVelocity"][index]), self.real(path["endVelocity"][index])
        u2, u3 = self.mul(u, u), self.mul(self.mul(u, u), u)
        if velocity:
            values = [self.div(self.mul(self.sub(self.mul(six, u2), self.mul(six, u)), q0), dt),
                self.mul(self.add(self.sub(self.mul(three, u2), self.mul(self.integer(4), u)), one), v0),
                self.div(self.mul(self.sub(self.mul(six, u), self.mul(six, u2)), q1), dt),
                self.mul(self.sub(self.mul(three, u2), self.mul(two, u)), v1)]
        else:
            values = [self.mul(self.add(self.sub(self.mul(two, u3), self.mul(three, u2)), one), q0),
                self.mul(self.mul(self.add(self.sub(u3, self.mul(two, u2)), u), dt), v0),
                self.mul(self.sub(self.mul(three, u2), self.mul(two, u3)), q1),
                self.mul(self.mul(self.sub(u3, u2), dt), v1)]
        result = self.zero
        for value in values:
            result = self.add(result, value)
        return result

    def expression(self, expression, path, parameter):
        nodes = 0
        def walk(value, depth):
            nonlocal nodes
            nodes += 1
            self.budget.charge(work=1)
            if nodes > self.policy["maximumExpressionNodes"] or depth > self.policy["maximumExpressionDepth"]:
                raise ProofExtent("independent expression node/depth extent")
            if type(value) in (int, float):
                return self.real(value)
            if not isinstance(value, dict):
                fail("Mechanical expression is not an actual typed node")
            operation = value.get("op")
            if operation == "constant":
                return self.real(value["value"])
            if operation in ("coordinate", "velocity"):
                return self.path(path, parameter, value["index"], operation == "velocity")
            if operation == "time":
                return self.add(self.real(path["startTime"]), self.mul(parameter, self.real(path["dt"])))
            arguments = value.get("args")
            if not isinstance(arguments, list) or not arguments:
                fail("Mechanical expression has no actual operands")
            values = [walk(argument, depth + 1) for argument in arguments]
            if operation in ("add", "mul"):
                result, function = (self.zero, self.add) if operation == "add" else (self.one, self.mul)
                for item in values:
                    result = function(result, item)
                return result
            if operation in ("sub", "div", "min", "max", "atan2"):
                if len(values) != 2:
                    fail("Mechanical binary arity differs from its typed operation")
                a, b = values
                if a is None or b is None:
                    return None
                if operation == "sub":
                    return self.zero if same(arguments[0], arguments[1]) else self.sub(a, b)
                if operation == "div":
                    return self.div(a, b)
                if operation in ("min", "max"):
                    function = min if operation == "min" else max
                    return Interval(function(a.low, b.low), function(a.high, b.high))
                y, x = a, b
                if x.low <= 0 <= x.high and y.low <= 0 <= y.high:
                    return None
                if x.low < 0 and y.low <= 0 <= y.high:
                    return Interval(-self.pi().high, self.pi().high)
                corners = [self.angle_point(yy, xx) for yy in (y.low, y.high) for xx in (x.low, x.high)]
                return None if any(row is None for row in corners) else Interval(min(row.low for row in corners), max(row.high for row in corners))
            if len(values) != 1:
                fail("Mechanical unary arity differs from its typed operation")
            return self.unary(operation, values[0])
        return walk(expression, 0)


def _verify_continuous(certificate, *, constraints, expected_path, production_policy, arithmetic_policy, budget):
    """Recheck the original actual predicates over the entire retained path.

    ``expected_path`` and ``constraints`` must come from the independent frozen
    source/actual retained state. Candidate certificate labels supply no truth.
    Returned true proves this explicit predicate scope only, never completeness
    of the scene's contact pairs or correspondence with an unexamined renderer.
    """
    if not isinstance(certificate, dict) or certificate.get("schema") != "asterion.mechanical-continuous-verification/1" or certificate.get("numericPolicy") != "outward-interval-binary64-series-v1" or certificate.get("expressionSemantics") != "real-functions-over-exact-binary64-literals" or certificate.get("scope") != "all-zero-compliance-input-constraints":
        fail("Continuous certificate claims a different actual predicate semantics/scope")
    if not isinstance(constraints, list) or not isinstance(production_policy, dict) or any(type(production_policy.get(key)) is not int or production_policy[key] <= 0 for key in ("maximumIntervals", "maximumDepth")) or production_policy["maximumDepth"] > 53:
        fail("The original continuous source policy/constraint extent is incomplete")
    if finite(production_policy.get("scaledTolerance")) < 0 or not 0 < finite(production_policy.get("minimumParameterWidth")) <= 1:
        fail("The original continuous source has an invalid tolerance/width")
    path = certificate.get("path")
    if not isinstance(path, dict) or not same(path, expected_path) or path.get("kind") not in ("linear-coordinate", "cubic-hermite-coordinate") or path.get("parameter") != [0, 1] or finite(path.get("dt")) <= 0:
        fail("Continuous certificate is not bound to the independent actual retained trajectory")
    fields = ("startCoordinates", "endCoordinates", "startVelocity", "endVelocity", "coordinateUnits")
    if any(not isinstance(path.get(field), list) for field in fields) or len({len(path[field]) for field in fields}) != 1:
        fail("Actual retained path coordinate/velocity/unit coverage differs")
    if path.get("velocitySemantics") != "derivative-of-the-same-retained-coordinate-path":
        fail("Continuous velocity is not the derivative of the independently retained trajectory")
    finite(path.get("startTime"))
    for field in fields[:-1]:
        for value in path[field]:
            finite(value)
    hard = [(index, source) for index, source in enumerate(constraints) if finite(source.get("compliance")) == 0]
    rows = certificate.get("constraints")
    if not isinstance(rows, list) or len(rows) != len(hard):
        fail("Continuous certificate omits or adds an actual zero-compliance constraint")
    conclusions, visited = [], 0
    with IntegerIntervals(budget, arithmetic_policy) as arithmetic:
        # Every recursive value is a bounded pair of integers. Admit the full
        # configured expression arena and subdivision stack before evaluation.
        bytes_per_range = 128 + (arithmetic.maximum + 7) // 8 * 2
        extent = (arithmetic_policy["maximumExpressionNodes"] * 8 + arithmetic_policy["maximumSubintervals"] * 8 + 512) * bytes_per_range
        with reserved(budget, extent):
            for (index, source), row in zip(hard, rows):
                budget.charge(work=1)
                if not isinstance(source.get("id"), str) or not source["id"] or not isinstance(row, dict) or row.get("index") != index or row.get("id") != source.get("id") or row.get("kind") != source.get("kind") or not same(row.get("expression"), source.get("expression")):
                    fail("Continuous proof is not the exact original indexed constraint")
                scale = finite(source.get("residualScale"))
                tolerance = finite(source["continuousTolerance"]) if "continuousTolerance" in source else finite(production_policy["scaledTolerance"]) * scale
                if scale <= 0 or tolerance < 0 or not math.isfinite(tolerance) or source["kind"] not in ("equal", "nonnegative"):
                    fail("Actual continuous tolerance, scale or predicate kind is invalid")
                expected_allowed = {"minimum": -tolerance, "maximum": None if source["kind"] == "nonnegative" else tolerance}
                if not same(row.get("allowedResidual"), expected_allowed):
                    fail("Continuous certificate changed the independent source's permitted residual")
                intervals = row.get("intervals")
                if not isinstance(intervals, list) or not 0 < len(intervals) <= production_policy["maximumIntervals"] + production_policy["maximumDepth"] + 2:
                    fail("Continuous proof has no actual complete interval partition")
                cursor, verdict, reason = 0.0, "true", None
                allowed = arithmetic.real(tolerance)
                for segment in intervals:
                    budget.charge(work=1)
                    if not isinstance(segment, dict):
                        fail("Continuous partition entry is not a named record")
                    endpoints = segment.get("parameter")
                    depth = segment.get("depth")
                    if not isinstance(endpoints, list) or len(endpoints) != 2 or type(depth) is not int or not 0 <= depth <= production_policy["maximumDepth"]:
                        fail("Continuous proof partition has an invalid interval/depth")
                    low, high = map(finite, endpoints)
                    if low != cursor or not low < high <= 1 or high - low != math.ldexp(1.0, -depth) or not (low * (1 << depth)).is_integer():
                        fail("Continuous proof leaves a gap, overlap or false subdivision depth")
                    cursor = high
                    reported = segment.get("bound")
                    if not isinstance(reported, list) or len(reported) != 2:
                        verdict, reason = "unknown", "producer_interval_unresolved"
                        continue
                    outer_low, outer_high = arithmetic.real(reported[0]), arithmetic.real(reported[1])
                    if finite(reported[0]) > finite(reported[1]):
                        fail("Reported continuous enclosure is inverted")
                    if segment.get("classification") == "proved" and (finite(reported[0]) < -tolerance or source["kind"] == "equal" and finite(reported[1]) > tolerance):
                        fail("Producer labelled an enclosure outside its actual permitted residual as proved")
                    pending = [(arithmetic.real(low).low, arithmetic.real(high).high)]
                    while pending:
                        a, b = pending.pop()
                        if visited >= arithmetic_policy["maximumSubintervals"]:
                            verdict, reason = "unknown", "independent_subdivision_limit"
                            pending.clear()
                            break
                        visited += 1
                        try:
                            actual = arithmetic.expression(source["expression"], path, Interval(a, b))
                        except ProofExtent as error:
                            actual, reason = None, str(error)
                        if actual is not None:
                            within_tolerance = actual.low >= -allowed.low and (source["kind"] == "nonnegative" or actual.high <= allowed.low)
                            within_report = actual.low >= outer_low.high and actual.high <= outer_high.low
                            if actual.high < -allowed.high or source["kind"] == "equal" and actual.low > allowed.high:
                                verdict, reason = "false", "independently_enclosed_continuous_violation"
                                pending.clear()
                                break
                            if within_tolerance and within_report:
                                continue
                        middle = (a + b) // 2
                        if middle <= a or middle >= b or visited + len(pending) + 2 > arithmetic_policy["maximumSubintervals"]:
                            verdict, reason = "unknown", reason or "independent_interval_not_closed"
                            continue
                        pending.extend(((middle, b), (a, middle)))
                    if verdict == "false":
                        break
                if verdict != "false" and cursor != 1.0:
                    fail("Continuous certificate did not cover the whole actual interval")
                if verdict == "true" and (row.get("state") != "proved" or row.get("coverageComplete") is not True or any(value.get("classification") != "proved" for value in intervals)):
                    verdict, reason = "unknown", "producer_did_not_close_the_declared_interval_scope"
                conclusions.append({"index": index, "id": source["id"], "verdict": verdict, "reason": reason,
                    "sourceExpressionDigest": digest(source["expression"]), "actualIntervals": len(intervals)})
    verdict = "false" if any(row["verdict"] == "false" for row in conclusions) else "unknown" if any(row["verdict"] == "unknown" for row in conclusions) else "true"
    if verdict == "true" and (certificate.get("state") != "proved" or certificate.get("coverageComplete") is not True):
        verdict = "unknown"
    return {"verdict": verdict, "scope": "all-zero-compliance-input-constraints-over-the-actual-retained-coordinate-path",
        "arithmetic": "independent-directed-integer-dyadic-series/1", "policyDigest": digest(arithmetic_policy),
        "pathDigest": digest(expected_path), "constraints": conclusions, "independentIntervals": visited,
        "geometricContactSetCompleteness": "not_observed", "renderedSurfaceCorrespondence": "not_observed"}


def verify_continuous(certificate, *, constraints, expected_path, production_policy, arithmetic_policy, budget):
    """Return unknown for a declared arithmetic extent; host exhaustion raises."""
    try:
        return _verify_continuous(certificate, constraints=constraints, expected_path=expected_path,
            production_policy=production_policy, arithmetic_policy=arithmetic_policy, budget=budget)
    except ProofExtent as error:
        return {"verdict": "unknown", "reason": str(error),
            "scope": "all-zero-compliance-input-constraints-over-the-actual-retained-coordinate-path",
            "arithmetic": "independent-directed-integer-dyadic-series/1", "policyDigest": digest(arithmetic_policy),
            "pathDigest": digest(expected_path), "geometricContactSetCompleteness": "not_observed",
            "renderedSurfaceCorrespondence": "not_observed"}
