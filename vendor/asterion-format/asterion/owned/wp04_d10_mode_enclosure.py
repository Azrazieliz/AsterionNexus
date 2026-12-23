"""D10/G06 continuous calibration against the independently specified ODE.

This observes the actual retained polynomial with its serialized tangent
duration on the exact source clock. It does not certify raster arithmetic,
nonlinear collisions, or an arbitrary model's hidden physical state.
"""
from fractions import Fraction
from math import factorial, isfinite, inf, nextafter

from .conformance import rational, reserved
from .contracts import OwnedFault


def _fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


# Independent decimal enclosure, not the producer's binary64 value of pi.
_PI_LOWER = Fraction("3.1415926535897932384626433832795028841971")
_PI_UPPER = _PI_LOWER + Fraction(1, 10**40)
_PI = (_PI_LOWER, _PI_UPPER)


def _sum(a, b):
    return a[0]+b[0], a[1]+b[1]


def _difference(a, b):
    return a[0]-b[1], a[1]-b[0]


def _times(a, b):
    products = [x*y for x in a for y in b]
    return min(products), max(products)


def _scale(a, scalar):
    return _times(a, (scalar, scalar))


def _divide(a, b):
    if b[0] <= 0:
        _fail("D10 independent calibration denominator contains zero")
    return _times(a, (1/b[1], 1/b[0]))


def _abs_bound(a):
    return max(abs(a[0]), abs(a[1]))


def _nearest_abs(a):
    return 0 if a[0] <= 0 <= a[1] else min(abs(a[0]), abs(a[1]))


def _number(value, *, positive=False):
    if (type(value) not in (int, float)
            or (type(value) is int and value.bit_length() > 53)
            or (type(value) is float and not isfinite(value))
            or abs(value) > 2**40 or (positive and value <= 0)):
        _fail("D10 independent mode enclosure requires finite metric quantities")
    return Fraction(value)


def _sincos(time, budget):
    # All arguments reduce to -pi <= x <= pi exactly at the source time.
    phase = (time+1) % 2 - 1
    low, high = _scale(_PI, phase)
    x = (low+high)/2
    radius = (high-low)/2
    x2 = x*x
    sin, cos, sin_term, cos_term = x, Fraction(1), x, Fraction(1)
    for k in range(1, 17):
        budget.charge(work=16)
        sin_term *= -x2 / ((2*k)*(2*k+1))
        cos_term *= -x2 / ((2*k-1)*(2*k))
        sin += sin_term
        cos += cos_term
    # Derivative magnitude <= 1 over the real argument interval. Taylor
    # remainder uses 4 as a strict upper bound on the reduced argument.
    sin_error = radius+Fraction(4**34, factorial(34))
    cos_error = radius+Fraction(4**33, factorial(33))
    return (sin-sin_error, sin+sin_error), (cos-cos_error, cos+cos_error)


def _laws():
    w2 = _times(_PI, _PI)
    spring = _difference((40, 40), w2)
    damping = _scale(_PI, Fraction(7, 10))
    denom = _sum(_times(spring, spring), _times(damping, damping))
    # q = C cos(pi*t)+S sin(pi*t), q''+.7q'+40q=2cos(pi*t).
    return ((_divide(_scale(spring, 2), denom), _divide(_scale(damping, 2), denom)),
            ((0, 0), (Fraction(1, 125), Fraction(1, 125))))


def _reference(clock, laws, budget):
    sine, cosine = _sincos(clock, budget)
    return [(_sum(_times(c, cosine), _times(s, sine)),
             _times(_PI, _difference(_times(s, cosine), _times(c, sine))))
            for c, s in laws]


def _controls(left, right, tangent_step):
    p, v = left
    z, w = right
    return p, p+tangent_step*v/3, z-tangent_step*w/3, z


def _rate(controls, duration):
    return tuple(3*(z-a)/duration for a, z in zip(controls, controls[1:]))


def _split(c):
    a, b, d = ((c[i]+c[i+1])/2 for i in range(3))
    e, f = (a+b)/2, (b+d)/2
    middle = (e+f)/2
    return (c[0], a, e, middle), (middle, f, d, c[3])


def _wire_clock(raw):
    clock = rational(raw)
    if clock.denominator.bit_length() > 64 or clock.numerator.bit_length() > 67:
        _fail("D10 independent mode fixture clock exceeds exact native clock extent")
    return clock


def _state(row, indices, width):
    positions, incoming = row["coordinates"], row["velocity"]
    outgoing = row.get("outgoingVelocity", incoming)
    if not isinstance(outgoing, list) or len(outgoing) != width:
        _fail("D10 retained analytic coordinates lack their actual outgoing tangent")
    result = []
    for index in indices:
        p = _number(positions[index])
        v = _number(incoming[index])
        w = _number(outgoing[index])
        if v != w:
            _fail("D10 smooth calibrated coordinates have an actual one-sided tangent jump")
        result.append((p, v))
    return result


def _certify(curve, start, end, a, z, fourth, pos_limit, rate_limit):
    length = end-start
    ideal = (a[0], _sum(a[0], _scale(a[1], length/3)), _difference(z[0], _scale(z[1], length/3)), z[0])
    errors = [_difference((candidate, candidate), exact) for candidate, exact in zip(curve, ideal, strict=True)]
    rates = [_scale(_difference(y, x), 3/length) for x, y in zip(errors, errors[1:])]
    # Fourth-derivative remainder for ideal cubic Hermite displacement
    # (x-a)^2(x-b)^2 / 4!. For the rate, subtract the left cubic Taylor
    # polynomial, then bound the derivative of its residual interpolant
    # by 1.5*M*h^3/24 + M*h^3/6 and the residual rate by M*h^3/6.
    position = max(map(_abs_bound, errors)) + fourth*length**4/384
    speed = max(map(_abs_bound, rates)) + fourth*length**3*Fraction(19, 48)
    contradicted = (max(map(_nearest_abs, (errors[0], errors[-1]))) > pos_limit
                    or max(map(_nearest_abs, (rates[0], rates[-1]))) > rate_limit)
    return position, speed, contradicted


def _outward_float(value):
    as_float = float(value)
    return nextafter(as_float, inf) if Fraction(as_float) < value else as_float


def observe_retained_calibration(timeline, clocks, states, bindings, indices, policy, budget):
    """Enclose both D10 native trajectories on every source-clock interval."""
    required = {"maximumPositionMetres", "maximumRateMetresPerSecond", "maximumSubdivisionDepth"}
    if not isinstance(policy, dict) or set(policy) != required:
        _fail("D10 continuous calibration requires frozen error and subdivision grants")
    pos_limit = _number(policy["maximumPositionMetres"], positive=True)
    rate_limit = _number(policy["maximumRateMetresPerSecond"], positive=True)
    depth_limit = policy["maximumSubdivisionDepth"]
    if (type(depth_limit) is not int or not 1 <= depth_limit <= 14
            or pos_limit >= Fraction(1, 125) or rate_limit >= Fraction(1, 50)):
        _fail("D10 continuous calibration must distinguish the specified signal and retain bounded refinement")
    segments = timeline["coordinatePath"]["segments"]
    # Fixed independent arithmetic (64-bit native clock plus <=14 bisections)
    # bounds retained exact numerator/denominator sizes. Depth-first streaming
    # retains only subdivision siblings, never a full uniformly refined grid.
    with reserved(budget, (depth_limit+4)*(384 << 10)):
        laws = _laws()
        fourth = [(max(map(abs, c))+max(map(abs, s)))*_PI_UPPER**4 for c, s in laws]
        maxima = [[Fraction(0), Fraction(0)] for _ in laws]
        start = _wire_clock(timeline["times"][0])
        left = _state(states[0], indices, len(bindings))
        first = _reference(start, laws, budget)
        accepted = 0
        for index, segment in enumerate(segments):
            budget.charge(work=256)
            stop = _wire_clock(timeline["times"][index+1])
            if start != clocks[index] or stop != clocks[index+1]:
                _fail("D10 continuous calibration escaped the admitted native clock")
            step = _number(segment.get("dt"), positive=True)
            # Retained coefficients use the serialized projected tangent
            # duration; physical error uses the independently bound source clock.
            right = _state(states[index+1], indices, len(bindings))
            last = _reference(stop, laws, budget)
            controls = tuple(_controls(p, q, step) for p, q in zip(left, right, strict=True))
            pending = [(start, stop, first, last, controls, 0)]
            while pending:
                budget.charge(work=1536)
                a, z, a_ref, z_ref, curves, depth = pending.pop()
                assessments = [_certify(curve, a, z, a_value, z_value, m4, pos_limit, rate_limit)
                               for curve, a_value, z_value, m4 in zip(curves, a_ref, z_ref, fourth, strict=True)]
                if any(x[2] for x in assessments):
                    _fail("D10 actual retained cubic departs from its independent calibration between native keys",
                          retainedInterval=index, depth=depth)
                if all(p <= pos_limit and v <= rate_limit for p, v, _ in assessments):
                    accepted += 1
                    for observed, (p, v, _) in zip(maxima, assessments, strict=True):
                        observed[:] = max(observed[0], p), max(observed[1], v)
                    continue
                if depth == depth_limit:
                    _fail("D10 continuous native calibration did not certify the complete error envelope",
                          retainedInterval=index, depth=depth)
                middle = (a+z)/2
                m_ref = _reference(middle, laws, budget)
                first_curves, last_curves = zip(*map(_split, curves), strict=True)
                pending.extend(((middle, z, m_ref, z_ref, last_curves, depth+1),
                                (a, middle, a_ref, m_ref, first_curves, depth+1)))
            start, left, first = stop, right, last
        return {"source": "actual retained cubic Hermite displacement and rate on full exact source-clock intervals",
                "actualCertifiedIntervals": accepted, "actualNativeKeyIntervals": len(segments),
                "maximumModePositionMetres": _outward_float(maxima[0][0]),
                "maximumModeRateMetresPerSecond": _outward_float(maxima[0][1]),
                "maximumBreathingPositionMetres": _outward_float(maxima[1][0]),
                "maximumBreathingRateMetresPerSecond": _outward_float(maxima[1][1]),
                "empiricalAcceptance": False}
