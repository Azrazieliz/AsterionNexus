"""Future regression: node-only analytic matches cannot qualify a native D10 law."""
import cmath
from copy import deepcopy
from fractions import Fraction
import math
import unittest

from asterion.owned.checkpoint19_wp04_scenarios import _d10_observe_dynamics
from asterion.owned.contracts import Budget, OwnedFault


def retained_case(count):
    omega = math.pi
    steady = 2/complex(40-omega*omega, .7*omega)

    def wire(value):
        return {"numerator": value.numerator, "denominator": value.denominator}

    def timeline(times, states):
        exact = [wire(t) for t in times]
        return dict(periodic=True, times=exact, coordinatePath=dict(
            interpolation="cubic-hermite", bindings=[{"unit": "m"}, {"unit": "m"}],
            states=states, segments=[{"sourceClock": {"start": a, "end": z, "units": "s"},
                                     "dt": float(t1-t0)}
                                    for a,z,t0,t1 in zip(exact[:-1], exact[1:], times[:-1], times[1:], strict=True)]))

    clock = [Fraction(2*i, count) for i in range(count+1)]
    keys = []
    for t in clock:
        phase = cmath.exp(1j*omega*float(t))
        keys.append(dict(coordinates=[(steady*phase).real, .008*phase.imag],
                         velocity=[(1j*omega*steady*phase).real, .008*omega*phase.real]))
    start, middle = (dict(coordinates=[.16,.22], velocity=[-.02,.03]),
                     dict(coordinates=[.33,.27], velocity=[.03,-.01]))
    native = {"steps": {"solve:0": {"result": {"timeline": timeline(clock, keys)}},
                        "solve": {"result": {"timeline": timeline(list(map(Fraction, (0, 3, 6))),
                                                                     [start, middle, deepcopy(start)])}}}}
    binding = dict(linearStep="solve:0", linearTimeline="/timeline", nonlinearTimeline="/timeline",
                   modeIndex=0, breathIndex=1, maximumPositionError=1e-8, maximumVelocityError=1e-8,
                   maximumScaledSeam=1e-8, scale=[[1.,2.],[1.,2.]])
    whole = dict(maximumPositionMetres=.00001, maximumRateMetresPerSecond=.0008, maximumSubdivisionDepth=8)
    return native, binding, whole


def budget():
    return Budget(32 << 20, 2_000_000, 32 << 20)


class D10RetainedContinuousCalibration(unittest.TestCase):
    def test_certifies_displacement_and_rate_across_actual_retained_intervals(self):
        state, binding, continuous = retained_case(32)
        grant = budget()
        result = _d10_observe_dynamics(state, binding, grant, continuous_calibration=continuous)
        measured = result["actualContinuousCalibratedDynamics"]
        self.assertEqual(measured["actualNativeKeyIntervals"], 32)
        self.assertGreaterEqual(measured["actualCertifiedIntervals"], 32)
        self.assertLessEqual(measured["maximumModePositionMetres"], .00001)
        self.assertLessEqual(measured["maximumModeRateMetresPerSecond"], .0008)
        self.assertFalse(measured["empiricalAcceptance"])
        self.assertEqual(grant.reservations, 0)

    def test_rejects_between_key_impostor_despite_unchanged_analytic_native_keys(self):
        state, binding, continuous = retained_case(4)
        nodal = _d10_observe_dynamics(state, binding, budget())
        self.assertLess(nodal["actualCalibratedMaxPositionError"], 1e-8)
        self.assertLess(nodal["actualCalibratedMaxVelocityError"], 1e-8)
        grant = budget()
        with self.assertRaisesRegex(OwnedFault, "departs from its independent calibration between native keys"):
            _d10_observe_dynamics(state, binding, grant, continuous_calibration=continuous)
        self.assertEqual(grant.reservations, 0)

    def test_rejects_changed_projected_step_and_hidden_one_sided_rate(self):
        for defect, message in (("tangent duration", "departs from its independent calibration"),
                                ("outgoing jump", "one-sided tangent jump")):
            state, binding, continuous = retained_case(32)
            path = state["steps"]["solve:0"]["result"]["timeline"]["coordinatePath"]
            if defect == "tangent duration":
                path["segments"][0]["dt"] *= 2
            else:
                rates = path["states"][1]["velocity"]
                path["states"][1]["outgoingVelocity"] = [rates[0]+.01, rates[1]]
            with self.subTest(defect=defect), self.assertRaisesRegex(OwnedFault, message):
                _d10_observe_dynamics(state, binding, budget(), continuous_calibration=continuous)
