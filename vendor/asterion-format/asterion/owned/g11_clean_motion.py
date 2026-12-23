"""G11 stand-alone K06 trace after E09 closes, compared at independent exact times."""
from __future__ import annotations

from fractions import Fraction
import math

from .contracts import OwnedFault, digest


KIND = "g11CleanMotion"
OUTPUT = "g11-independent-clean-motion"
OPERATION = "motion.trace"
TRUTH = "g11MotionTrace"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_motion", message)


def _time(wire):
    if (not isinstance(wire, dict) or set(wire) != {"numerator", "denominator"}
            or any(type(v) is not int or v.bit_length() > 63 for v in wire.values())
            or wire["denominator"] <= 0):
        _fail("Motion qualification needs an exact bounded rational time")
    return Fraction(wire["numerator"], wire["denominator"])


def _number(value):
    return type(value) in (int, float) and (type(value) is not int or value.bit_length() <= 53) and math.isfinite(value)


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "motion"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Motion selects only its independently captured Creator output")
    scope = step["motion"]
    if (not isinstance(scope, dict) or set(scope) != {"operation", "inputs", "maximumChannels"}
            or scope["operation"] != OPERATION or type(scope["maximumChannels"]) is not int
            or not 1 <= scope["maximumChannels"] <= 256):
        _fail("Clean Motion requires its ordinary trace operation and an explicit component grant")
    inputs = scope["inputs"]
    if (not isinstance(inputs, dict) or set(inputs) != {"driver", "samples", "start", "end"}
            or not isinstance(inputs["driver"], str) or not 0 < len(inputs["driver"]) <= 256
            or type(inputs["samples"]) is not int or not 2 <= inputs["samples"] <= 1024
            or _time(inputs["end"]) <= _time(inputs["start"])):
        _fail("Clean Motion requires a bounded nonempty interval, exact driver and rational sample clock")
    return scope


def _schedule(scope):
    inputs = scope["inputs"]
    count = inputs["samples"]
    start, end = _time(inputs["start"]), _time(inputs["end"])
    return [start + (end - start) * index / (count - 1) for index in range(count)]


def _channels(point, shapes):
    if not isinstance(point, dict) or not isinstance(point.get("value"), list) or not isinstance(point.get("derivative"), list):
        _fail("K06 sample lacks actual positional and derivative channels")
    if len(point["value"]) != shapes or len(point["derivative"]) != shapes or not all(
            _number(v) for key in ("value", "derivative") for v in point[key]):
        _fail("K06 sample exceeds its bounded finite channel scope")


def validate_truth(truth, frozen, scope):
    truth = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(truth, dict) or set(truth) != {"evidence", "frame", "units", "period", "constructionTimes",
                "points", "absoluteTolerance"} or not frozen.get("evidence") or truth["evidence"] != frozen["evidence"]
            or not isinstance(truth["frame"], str) or not 0 < len(truth["frame"]) <= 256
            or not isinstance(truth["period"], list) or len(truth["period"]) != 2
            or any(type(n) is not int or not 0 < n < 2**63 for n in truth["period"])):
        _fail("Clean Motion needs separately frozen evidence, motion frame and exact period")
    tol, seen, points = (truth[key] for key in ("absoluteTolerance", "constructionTimes", "points"))
    if (not isinstance(tol, dict) or set(tol) != {"value", "derivative"}
            or any(not _number(v) or v < 0 for v in tol.values())
            or not isinstance(seen, list) or len(seen) > 65536 or not isinstance(points, list)
            or len(points) != scope["inputs"]["samples"]):
        _fail("Clean Motion needs held-out measurements, independently recorded construction times and frozen error bounds")
    first = points[0]
    channels = len(first.get("value", ())) if isinstance(first, dict) and isinstance(first.get("value"), list) else 0
    units = truth["units"]
    if (not 0 < channels <= scope["maximumChannels"]
            or not ((isinstance(units, str) and 0 < len(units) <= 64)
                    or (isinstance(units, list) and len(units) == channels
                        and all(isinstance(value, str) and 0 < len(value) <= 64 for value in units)))):
        _fail("Independent K06 authority needs its actual finite channel units")
    construction = {_time(value) for value in seen}
    for actual_time, point in zip(_schedule(scope), points, strict=True):
        _channels(point, channels)
        if set(point) != {"time", "value", "derivative"} or _time(point["time"]) != actual_time or actual_time in construction:
            _fail("A K06 evaluation time reused construction evidence or changed the exact held-out sampling schedule")
    if not any(abs(v - anchor) > 2 * tol[key] for point in points[1:] for key in tol
               for v, anchor in zip(point[key], first[key], strict=True)):
        _fail("Held-out motion values must distinguish advancing motion from a constant substitute")
    return truth


def request(scope, revision):
    return {"method": "nativeInvoke", "operation": OPERATION, "revision": revision, "inputs": scope["inputs"]}


def capture_motion(dispatched, scope, budget):
    value = dispatched.get("result") if isinstance(dispatched, dict) else None
    if (not isinstance(value, dict) or value.get("scope") != "native-field-inspection"
            or value.get("includesInspectionEndpoint") is not True or value.get("driver") != scope["inputs"]["driver"]
            or not isinstance(value.get("period"), list) or len(value["period"]) != 2
            or any(type(n) is not int or not 0 < n < 2**63 for n in value["period"])
            or not isinstance(value.get("points"), list) or len(value["points"]) != scope["inputs"]["samples"]):
        _fail("Actual ordinary K06 did not return the exact native field inspection")
    first = value["points"][0]
    dimensions = len(first["value"]) if isinstance(first, dict) and isinstance(first.get("value"), list) else 0
    if not 0 < dimensions <= scope["maximumChannels"]:
        _fail("Actual K06 field exceeds the independent channel grant")
    budget.charge(work=len(value["points"]) * (64 + dimensions * 8))
    out = []
    for expected, point in zip(_schedule(scope), value["points"], strict=True):
        _channels(point, dimensions)
        if _time(point.get("sourceTime")) != expected or not _number(point.get("time")):
            _fail("Actual K06 samples are not on the original exact held-out clock")
        out.append({"time": point["sourceTime"], "value": point["value"], "derivative": point["derivative"]})
    return {"driver": value["driver"], "frame": value.get("frame"), "units": value.get("units"),
            "period": value["period"], "points": out}


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual, truth = result.get("motionObservation", {}), route["motionTruth"]
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K06" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(route["motion"], revision))
            or actual.get("driver") != route["motion"]["inputs"]["driver"]
            or any(actual.get(key) != truth[key] for key in ("period", "frame", "units"))
            or not isinstance(actual.get("points"), list) or len(actual["points"]) != len(truth["points"])):
        _fail("Retained K06 trace does not match the freshly opened native field and frozen projection")
    errors = {"value": 0.0, "derivative": 0.0}
    for report, reference in zip(actual["points"], truth["points"], strict=True):
        dimensions = len(reference["value"])
        budget.charge(work=64 + dimensions * 8)
        _channels(report, dimensions)
        if _time(report["time"]) != _time(reference["time"]):
            _fail("Retained K06 samples moved from the exact independently frozen clock")
        for key in errors:
            errors[key] = max(errors[key], *(abs(a-b) for a,b in zip(report[key], reference[key], strict=True)))
            if errors[key] > truth["absoluteTolerance"][key]:
                _fail("Actual K06 motion or derivative differs from independent held-out measurements")
    return {**result, "dispatch": proof, "independentMaximumAbsoluteError": errors,
            "continuousOrMechanicalAcceptanceEstablished": False}
