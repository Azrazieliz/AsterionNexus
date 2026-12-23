"""Owned, fitted native material and lighting colour response.

The input coordinates are actual role-local observations (for example native
illumination, roughness, depth or a declared base-colour channel). The response
operates on depicted regions and emits the same colour/fill values consumed by
the native vector compositor. No receiver adapter or source-image lookup is
needed to exercise the acquired rule.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .knowledge_providers import (
    C, V, I, G, A, Q, R, L, T, At, List, Call, Map, Len, Merge,
    Concat, Both, Require, finite, fail,
)


def response_policy(rule):
    inputs, powers = rule.get("responseInputs"), rule.get("responsePowers")
    if not isinstance(inputs, list) or not inputs or not isinstance(powers, list) or not powers:
        fail("unacquired_style_response", "A material response requires its actual native coordinates and polynomial basis")
    identities = set()
    for field in inputs:
        if not isinstance(field.get("id"), str) or not field["id"] or field["id"] in identities or not isinstance(field.get("path"), str) or not field["path"].startswith("/"):
            fail("unbound_style_response", "Every response coordinate needs its distinct native field and actual observation path")
        identities.add(field["id"])
        if finite(field["scale"]) <= 0 or finite(field["minimum"]) > finite(field["maximum"]):
            fail("invalid_style_response", "A material response coordinate needs a positive scale and admitted observation interval")
        finite(field["centre"])
    if any(not isinstance(row, list) or len(row) != len(inputs) or any(type(power) is not int or power < 0 for power in row) for row in powers):
        fail("invalid_style_response", "Every fitted response term must declare a nonnegative exponent for each actual coordinate")
    if len({tuple(row) for row in powers}) != len(powers):
        fail("unidentifiable_style_response", "Repeated native response basis terms cannot be independently fitted")
    coefficients, bounds = rule.get("responseCoefficients"), rule.get("linearBounds")
    if not isinstance(coefficients, list) or len(coefficients) != 3 or any(len(row) != len(powers) for row in coefficients):
        fail("unacquired_style_response", "The native response must own three actual linear-colour coefficient vectors")
    for row in coefficients:
        for value in row:
            finite(value)
    if not isinstance(bounds, list) or len(bounds) != 3 or any(len(pair) != 2 or not 0 <= finite(pair[0]) <= finite(pair[1]) <= 1 for pair in bounds):
        fail("invalid_style_response", "Native display-linear colour bounds must be explicit, finite and ordered")
    if rule.get("colorSpace") != "linear-srgb" or rule.get("rangePolicy") not in ("reject", "clip"):
        fail("unsupported_style_response", "Native colour response requires its declared display-linear interpretation and range policy")
    return inputs, powers


def response_basis(rule, features):
    inputs, powers = response_policy(rule)
    values = []
    for field in inputs:
        if field["id"] not in features:
            fail("unobserved_style_response", "A native colour response observation lacks a required measured coordinate", coordinate=field["id"])
        value = finite(features[field["id"]])
        if not field["minimum"] <= value <= field["maximum"]:
            fail("out_of_domain", "A material/lighting observation is outside this rule's actual variation envelope", coordinate=field["id"])
        values.append((value - field["centre"]) / field["scale"])
    return [math.prod(value ** power for value, power in zip(values, row)) for row in powers]


def fit_color_response(rule, fit, selection, specification, solver, budget):
    from .knowledge_style_acquisition import robust_regression, _source_metrics
    if rule["kind"] != "color-response" or specification["colorSpace"] != "linear-srgb":
        fail("incompatible_style_fit", "Measured material/lighting colour must fit its actual native response operator")
    response_policy(rule)
    if any(row.get("colorSpace") != "linear-srgb" or not isinstance(row.get("target"), list) or len(row["target"]) != 3 for row in (*fit, *selection)):
        fail("incompatible_style_observation", "Response fitting requires actual corresponding linear RGB observations")
    coefficients, record = robust_regression([response_basis(rule, row["features"]) for row in fit], [row["target"] for row in fit],
        [row["sigma"] for row in fit], [row["sourceWork"] for row in fit], specification["bounds"], rule["responseCoefficients"], solver, budget=budget)
    rule["responseCoefficients"] = coefficients
    def predict(row):
        basis = response_basis(rule, row["features"])
        raw = [math.fsum(a * b for a, b in zip(channel, basis)) for channel in coefficients]
        if rule["rangePolicy"] == "clip":
            return [min(interval[1], max(interval[0], value)) for interval, value in zip(rule["linearBounds"], raw)]
        if any(not interval[0] <= value <= interval[1] for interval, value in zip(rule["linearBounds"], raw)):
            fail("out_of_domain", "The fitted native response leaves its declared colour envelope on observed evidence")
        return raw
    # Check actual training observations as well as independent selection works.
    # No finite sampling proves all unseen coordinates; runtime checks remain.
    for row in fit:
        budget.charge(work=len(coefficients) * len(rule["responsePowers"]))
        predict(row)
    record["heldoutNativeResiduals"] = _source_metrics(selection, predict)
    record["rangePolicy"] = rule["rangePolicy"]
    record["nativeResponse"] = {key: deepcopy(rule[key]) for key in ("responseInputs", "responsePowers", "linearBounds", "colorSpace")}
    return record


def compile_color_response(rule, identity):
    inputs, powers = response_policy(rule)
    values = []
    for field in inputs:
        observed = G(V("region"), field["path"], C(None))
        values.append(Require(Both(G({"op": "match", "value": observed, "pattern": {"$var": "coordinate", "$type": "number"}}, "/matched"),
            Q("ge", observed, C(field["minimum"])), Q("le", observed, C(field["maximum"]))),
            A("div", A("sub", observed, C(field["centre"])), C(field["scale"])), "actual-style-material-lighting-coordinate"))
    basis = List(*[A("mul", *[A("pow", At(V("coordinates"), C(index)), C(power)) for index, power in enumerate(row)]) for row in powers])
    linear = List(*[A("add", *[A("mul", C(coefficient), At(V("basis"), C(index))) for index, coefficient in enumerate(channel)])
        for channel in rule["responseCoefficients"]])
    if rule["rangePolicy"] == "clip":
        bounded = List(*[A("min", C(interval[1]), A("max", C(interval[0]), At(V("linear"), C(index))))
            for index, interval in enumerate(rule["linearBounds"])])
    else:
        bounded = Require(Both(*[Both(Q("ge", At(V("linear"), C(index)), C(interval[0])), Q("le", At(V("linear"), C(index)), C(interval[1])))
            for index, interval in enumerate(rule["linearBounds"])]), V("linear"), "native-style-response-colour-envelope")
    encoded = Map(V("bounded"), T(Q("le", V("item"), C(0.0031308)), A("mul", C(12.92), V("item")),
        A("sub", A("mul", C(1.055), A("pow", V("item"), C(1 / 2.4))), C(0.055))))
    alpha = G(V("region"), "/color/3", G(V("region"), "/fill/3", C(None)))
    mapped = L([("coordinates", List(*values)), ("basis", basis), ("linear", linear), ("bounded", bounded), ("alpha", alpha)],
        Require(Both(Q("ne", V("alpha"), C(None)), Q("ge", V("alpha"), C(0.0)), Q("le", V("alpha"), C(1.0))),
            L([("paint", Concat(encoded, List(V("alpha"))))], Merge(V("region"), R(color=V("paint"), fill=V("paint"),
                linearColor=V("bounded"), colorEncoding=C("srgb"), styleRule=C(identity),
                responseObservation=R(coordinates=V("coordinates"), basis=V("basis"), unclippedLinear=V("linear"))))),
            "native-style-response-preserves-actual-region-opacity"))
    applies = Both(Call("style.matches", V("region"), C(rule)),
        {"op": "not", "value": Q("in", G(V("region"), "/feature", C(None)), I("/protectedFeatures"))})
    return Merge(V("native"), R(regions=Map(G(V("native"), "/regions"), T(applies, mapped, V("region")), "region"),
        styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])), List(R(rule=C(identity), kind=C("owned-native-material-lighting-response"),
            sourceRegions=G(V("native"), "/regions"), colorSpace=C("linear-srgb"), independentArtisticAcceptance=C(False))))))
