"""Owned, phone-native palette fitting with explicit luminance constraints.

Source-work-balanced robust RGB estimates feed weighted pool-adjacent-violators
regression. Each accepted colour is the box-constrained nearest RGB satisfying
its fitted luminance. Palette order, gaps and protected line contrasts belong
to the particular acquired material law, not to a global aesthetic preference.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import C, V, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len, Merge, Concat, Both, Require, Range, Obj, finite, fail
from .owned.knowledge_reconstruction_native import G, All, Sum, Unique


def palette_functions(policy):
    # The law belongs to the material system, not to unrelated native
    # shape, composition or stroke systems. Preserve an explicit missing
    # law as an unresolved material observation instead of rejecting an
    # otherwise independently supported acquisition program at compilation.
    policies = policy.get("palettePolicies", {})
    if not isinstance(policies, dict):
        fail("invalid_palette_hierarchy", "Native material fitting requires actual owned per-system palette laws")
    for identity, specification in policies.items():
        roles = specification.get("luminanceOrder")
        coefficients = specification.get("luminanceCoefficients")
        tolerance = finite(specification.get("luminanceTolerance", 0))
        gaps = specification.get("minimumGaps")
        if not isinstance(roles, list) or not roles or len(set(roles)) != len(roles) or len(roles) > policy["maximumDimensions"]:
            fail("invalid_palette_roles", "A palette needs distinct actual roles within its declared numerical capacity", system=identity)
        if not isinstance(coefficients, list) or len(coefficients) != 3 or any(finite(value) <= 0 for value in coefficients) or tolerance <= 0 or abs(sum(coefficients) - 1) > tolerance:
            fail("invalid_palette_luminance", "The declared RGB luminance law must be positive, normalized and calibrated", system=identity)
        if not isinstance(gaps, list) or len(gaps) != len(roles) - 1 or any(finite(value) < 0 for value in gaps) or sum(gaps) > 1:
            fail("invalid_palette_hierarchy", "A palette requires feasible explicit ordered luminance gaps", system=identity)
        for line in specification.get("lineHierarchy", ()):
            if line.get("band") not in roles or not 0 <= finite(line["linearLuminance"]) <= 1 or finite(line["minimumContrast"]) < 0:
                fail("invalid_palette_line", "Protected native line contrast must bind an actual band and observed luminance", system=identity)
    f = {}
    def define(name, args, body):
        f["style.palette." + name] = {"parameters": args, "body": body}
    call = lambda name, *args: Call("style.palette." + name, *args)
    mean = lambda block: A("div", G(block, "/total"), G(block, "/weight"))
    last = lambda values, offset=1: At(values, Z("sub", Len(values), C(offset)))
    violates = T(Q("gt", Len(V("blocks")), C(1)), Q("gt", mean(last(V("blocks"), 2)), mean(last(V("blocks")))), C(False))
    pooled = L([("left", last(V("blocks"), 2)), ("right", last(V("blocks")))],
        Concat(Filter(V("blocks"), Q("lt", V("index"), Z("sub", Len(V("blocks")), C(2)))), List(R(
            first=G(V("left"), "/first"), end=G(V("right"), "/end"),
            weight=A("add", G(V("left"), "/weight"), G(V("right"), "/weight")),
            total=A("add", G(V("left"), "/total"), G(V("right"), "/total"))))))
    define("pool", ["blocks"], G({"op": "iterate", "initial": V("blocks"), "condition": violates,
        "body": pooled, "maximum": Len(V("blocks")), "stateName": "blocks", "indexName": "mergeIndex"}, "/state"))
    block = R(first=V("index"), end=Z("add", V("index"), C(1)), weight=At(V("weights"), V("index")),
        total=A("mul", At(V("weights"), V("index")), At(V("values"), V("index"))))
    pools = Fold(Range(C(0), Len(V("values"))), C([]), call("pool", Concat(V("acc"), List(block))), "index")
    define("isotonic", ["values", "weights"], Require(Both(Q("eq", Len(V("values")), Len(V("weights"))),
        All(V("weights"), Q("gt", V("item"), C(0.0)))), L([("blocks", pools)],
            Map(Range(C(0), Len(V("values"))), L([("matches", Filter(V("blocks"), Both(
                Q("le", G(V("item"), "/first"), V("axis")), Q("lt", V("axis"), G(V("item"), "/end")))))],
                Require(Q("eq", Len(V("matches")), C(1)), mean(At(V("matches"), C(0))), "complete-isotonic-band-incidence")), "axis")),
        "positive-native-isotonic-source-weights"))

    # Bounded active-set projection. Saturated channels stay fixed; all free
    # channels satisfy the same Lagrange multiplier. Three activations suffice.
    axes = C([0, 1, 2])
    residual = A("sub", V("luminance"), Sum(Map(axes, A("mul", At(V("coefficients"), V("axis")),
        T(Q("in", V("axis"), G(V("state"), "/free")), At(V("color"), V("axis")), At(G(V("state"), "/color"), V("axis")))), "axis")))
    norm = Sum(Map(G(V("state"), "/free"), A("mul", At(V("coefficients"), V("item")), At(V("coefficients"), V("item")))))
    proposed = Map(axes, T(Q("in", V("axis"), G(V("state"), "/free")),
        A("add", At(V("color"), V("axis")), A("div", A("mul", V("residual"), At(V("coefficients"), V("axis"))), V("norm"))),
        At(G(V("state"), "/color"), V("axis"))), "axis")
    free = Filter(G(V("state"), "/free"), Both(Q("ge", At(V("proposed"), V("item")), C(0.0)), Q("le", At(V("proposed"), V("item")), C(1.0))))
    step = T(Q("eq", Len(G(V("state"), "/free")), C(0)), V("state"), L([
        ("residual", residual), ("norm", norm), ("proposed", proposed), ("free", free)],
        R(color=Map(V("proposed"), A("max", C(0.0), A("min", C(1.0), V("item")))), free=V("free"),
            done=Q("eq", Len(V("free")), Len(G(V("state"), "/free"))))))
    projection = G({"op": "iterate", "initial": R(color=V("color"), free=axes, done=C(False)),
        "condition": {"op": "not", "value": G(V("state"), "/done")}, "body": step,
        "maximum": C(4), "stateName": "state", "indexName": "iteration"}, "/state/color")
    define("gamut", ["color", "luminance", "coefficients", "tolerance"], L([("projected", projection),
        ("actual", Call("fit.dot", V("projected"), V("coefficients")))],
        Require(Q("le", A("abs", A("sub", V("actual"), V("luminance"))), V("tolerance")), V("projected"),
            "actual-box-constrained-palette-luminance-equality")))

    observed = Filter(V("fit"), Q("eq", G(V("item"), "/band"), V("role")))
    prepared = Map(V("samples"), Merge(V("item"), R(x=C([1.0]), y=G(V("item"), "/target"))))
    fitted = L([("samples", observed)], Require(Q("gt", Len(V("samples")), C(0)), L([
        ("fitted", Call("reg.fit", prepared, C([[[0.0, 1.0]]] * 3), C([[0.5]] * 3)))],
        R(role=V("role"), color=Map(G(V("fitted"), "/beta"), At(V("item"), C(0))), fit=V("fitted"),
            weight=Len(Call("fit.works", V("samples"))))), "actual-attributed-palette-band-samples"))
    offsets = Fold(G(V("spec"), "/minimumGaps"), C([0.0]), Concat(V("acc"), List(A("add", last(V("acc")), V("item")))))
    levels = Map(Range(C(0), Len(V("bands"))), A("sub", Call("fit.dot", G(At(V("bands"), V("index")), "/color"),
        G(V("spec"), "/luminanceCoefficients")), At(V("offsets"), V("index"))), "index")
    luminances = Map(Range(C(0), Len(V("bands"))), A("add", At(V("offsets"), V("index")), A("max", C(0.0),
        A("min", A("sub", C(1.0), last(V("offsets"))), At(V("ordered"), V("index"))))), "index")
    band = L([("raw", At(V("bands"), V("index"))), ("luminance", At(V("luminances"), V("index"))),
        ("color", call("gamut", G(V("raw"), "/color"), V("luminance"), G(V("spec"), "/luminanceCoefficients"), G(V("spec"), "/luminanceTolerance")))],
        R(role=G(V("raw"), "/role"), linearColor=V("color"), luminance=V("luminance"), fit=G(V("raw"), "/fit"), colorSpace=C("linear-srgb")))
    residual_axis = A("pow", A("div", A("sub", At(V("actual"), V("axis")),
        At(G(V("row"), "/target"), V("axis"))), G(V("row"), "/sigma")), C(2))
    distance = A("sqrt", Sum(Map(axes, residual_axis, "axis")))
    checks = Map(V("selection"), L([("matches", Filter(V("result"), Q("eq", G(V("item"), "/role"), G(V("row"), "/band")))),
        ("actual", Require(Q("eq", Len(V("matches")), C(1)), G(At(V("matches"), C(0)), "/linearColor"), "heldout-palette-role-coverage")),
        ("distance", distance)],
        R(observation=G(V("row"), "/id"), sourceWork=G(V("row"), "/sourceWork"), normalizedResidual=V("distance"))), "row")
    contrasts = All(G(V("spec"), "/lineHierarchy", []), L([("matches", Filter(V("result"), Q("eq", G(V("item"), "/role"), G(V("line"), "/band"))))],
        Both(Q("eq", Len(V("matches")), C(1)), Q("ge", A("abs", A("sub", G(At(V("matches"), C(0)), "/luminance"),
            G(V("line"), "/linearLuminance"))), G(V("line"), "/minimumContrast")))), "line")
    body = L([("system", G(At(V("rows"), C(0)), "/system")),
        ("spec", Require(Q("in", V("system"), C(sorted(policies))),
            At(C(deepcopy(policies)), V("system")), "actual-owned-per-system-palette-law-required")),
        ("fit", Filter(V("rows"), Q("eq", G(V("item"), "/partition"), C("fit")))),
        ("selection", Filter(V("rows"), Q("eq", G(V("item"), "/partition"), C("selection"))))],
        Require(All(V("rows"), Both(Q("eq", G(V("item"), "/colorSpace"), C("linear-srgb")), Q("eq", Len(G(V("item"), "/target")), C(3)),
            All(G(V("item"), "/target"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0)))),
            Q("in", G(V("item"), "/band"), G(V("spec"), "/luminanceOrder")))), L([
            ("bands", Map(G(V("spec"), "/luminanceOrder"), fitted, "role")), ("offsets", offsets),
            ("ordered", call("isotonic", levels, Map(V("bands"), G(V("item"), "/weight")))), ("luminances", luminances),
            ("result", Map(Range(C(0), Len(V("bands"))), band, "index")), ("checks", checks),
            ("rms", A("sqrt", A("div", Sum(Map(V("checks"), A("pow", G(V("item"), "/normalizedResidual"), C(2)))), Len(V("checks")))))],
            Require(Both(contrasts, Q("le", V("rms"), C(policy["maximumSelectionRms"]))),
                R(bands=V("result"), selectionChecks=V("checks"), selectionRms=V("rms"), luminanceLaw=V("spec"),
                    projection=C("source-weighted-isotonic-linear-luminance"), independentArtisticAcceptance=C(False)),
                "independent-native-palette-fit-and-line-contrast")), "actual-palette-rgb-and-role-observations"))
    define("fit", ["rows"], body)
    return f
