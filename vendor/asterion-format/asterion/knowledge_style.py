"""File-owned native Style morphology, visibility, drawing and acquisition.

Every role test, target, source mapping, numerical tolerance and drawing rule
is retained in the emitted program. The host supplies generic linear algebra,
ray intersection and rasterization only. Native two-dimensional construction
does not pass through a mesh, and source geometry remains independently owned.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, keyed, dependency_order, owned_profile_domain, random_functions,
)


def _positive(value, field, *, zero=False):
    value = finite(value)
    if value < 0 if zero else value <= 0:
        fail("invalid_style_parameter", "Style numerical scope must be explicitly positive", field=field)
    return value


def _sum(values):
    return G({"op": "numeric.sum", "values": values}, "/value")


def style_math():
    """Native vector and correspondence equations, copied into each file."""
    functions = random_functions()
    define = lambda name, parameters, body: functions.update({"style." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call("style." + name, *args)
    same = Q("eq", Len(V("a")), Len(V("b")))
    define("dot", ["a", "b"], Require(same,
        _sum(Map(Range(C(0), Len(V("a"))), A("mul", At(V("a"), V("item")), At(V("b"), V("item"))))), "same-style-vector-extent"))
    define("add", ["a", "b"], Require(same,
        Map(Range(C(0), Len(V("a"))), A("add", At(V("a"), V("item")), At(V("b"), V("item")))), "same-style-vector-extent"))
    define("sub", ["a", "b"], Require(same,
        Map(Range(C(0), Len(V("a"))), A("sub", At(V("a"), V("item")), At(V("b"), V("item")))), "same-style-vector-extent"))
    define("scale", ["a", "factor"], Map(V("a"), A("mul", V("item"), V("factor"))))
    define("norm", ["a"], A("sqrt", call("dot", V("a"), V("a"))))
    define("unit", ["a"], L([("length", call("norm", V("a")))],
        Require(Q("gt", V("length"), C(0.0)), call("scale", V("a"), A("div", C(1.0), V("length"))), "nonzero-style-native-direction")))
    define("cross", ["a", "b"], Require(Both(Q("eq", Len(V("a")), C(3)), Q("eq", Len(V("b")), C(3))),
        List(*[A("sub", A("mul", At(V("a"), C(i)), At(V("b"), C(j))), A("mul", At(V("a"), C(j)), At(V("b"), C(i))))
            for i, j in ((1, 2), (2, 0), (0, 1))]), "three-dimensional-style-cross-product"))
    define("area", ["points"], L([("a", call("sub", At(V("points"), C(1)), At(V("points"), C(0)))),
        ("b", call("sub", At(V("points"), C(2)), At(V("points"), C(0))))],
        A("sub", A("mul", At(V("a"), C(0)), At(V("b"), C(1))), A("mul", At(V("a"), C(1)), At(V("b"), C(0))))))
    define("volume", ["points"], call("dot", call("sub", At(V("points"), C(1)), At(V("points"), C(0))),
        call("cross", call("sub", At(V("points"), C(2)), At(V("points"), C(0))),
            call("sub", At(V("points"), C(3)), At(V("points"), C(0))))))
    tree_decision = L([("observed", G(V("value"), G(V("tree"), "/path"), C(None)))],
        T(Q("eq", V("observed"), C(None)), C(False),
            T(Q("eq", G(V("tree"), "/operator"), C("le")),
                Require(G({"op": "match", "value": V("observed"), "pattern": {"$var": "number", "$type": "number"}}, "/matched"),
                    Q("le", V("observed"), G(V("tree"), "/threshold")), "actual-numeric-style-tree-feature"),
                Require(Q("eq", G(V("tree"), "/operator"), C("eq")), Q("eq", V("observed"), G(V("tree"), "/threshold")),
                    "owned-style-tree-comparison"))))
    define("tree", ["value", "tree"], T(Q("eq", G(V("tree"), "/kind"), C("leaf")), G(V("tree"), "/value"),
        Require(Both(Q("eq", G(V("tree"), "/kind"), C("split")), Q("eq", G(V("tree"), "/missing"), C("reject"))),
            T(Q("eq", G(V("value"), G(V("tree"), "/path"), C(None)), C(None)), C(False),
                call("tree", V("value"), T(tree_decision, G(V("tree"), "/left"), G(V("tree"), "/right")))), "complete-owned-style-rule-tree")))
    define("matches", ["value", "rule"], Both(
        Either(Q("eq", Len(G(V("rule"), "/roles", C([]))), C(0)), Q("in", G(V("value"), "/role", C(None)), G(V("rule"), "/roles"))),
        Either(Q("eq", Len(G(V("rule"), "/features", C([]))), C(0)), Q("in", G(V("value"), "/feature", C(None)), G(V("rule"), "/features"))),
        Either(Q("eq", Len(G(V("rule"), "/materials", C([]))), C(0)), Q("in", G(V("value"), "/material", C(None)), G(V("rule"), "/materials"))),
        Either(Q("eq", Len(G(V("rule"), "/classes", C([]))), C(0)), Q("in", G(V("value"), "/class", C(None)), G(V("rule"), "/classes"))),
        T(Q("eq", G(V("rule"), "/decisionTree", C(None)), C(None)), C(True), call("tree", V("value"), G(V("rule"), "/decisionTree")))))
    return functions


def protected_functions():
    """Read only authoritative depiction scopes, never archived source copies.

    A learned operator cannot satisfy preservation by hiding the old feature in
    provenance. Protected feature-bearing native records must remain in their
    actual depiction/anchor scope with the same stable identity and content.
    Explicit source mappings are handled separately for unprotected abstraction.
    """
    functions = {}
    fields = ["paths", "regions", "controlPoints", "semanticAnchors", "parts"]
    feature_rows = Fold(C(fields), C([]), Concat(V("acc"),
        Map(Filter(G(V("native"), Concat(C("/"), V("field")), C([])),
            Q("in", G(V("item"), "/feature", C(None)), V("protected"))),
            R(scope=Concat(V("scope"), List(V("field"))), feature=G(V("item"), "/feature"), record=V("item")))), "field")
    feature_objects = Map(Filter(Entries(G(V("native"), "/features", C({}))), Q("in", At(V("item"), C(0)), V("protected"))),
        R(scope=Concat(V("scope"), C(["features"])), feature=At(V("item"), C(0)), record=At(V("item"), C(1))))
    layers = Fold(G(V("native"), "/layers", C([])), C([]), Concat(V("acc"), Call("style.protected", V("layer"), V("protected"),
        Concat(V("scope"), List(C("layers"), G(V("layer"), "/id"))))), "layer")
    functions["style.protected"] = {"parameters": ["native", "protected", "scope"], "body":
        {"op": "sort", "value": Concat(feature_rows, feature_objects, layers)}}
    return functions


def topology_functions(functions):
    """Resolve abstraction correspondences against actual depiction objects."""
    fields = ["paths", "regions", "controlPoints", "semanticAnchors", "parts"]
    rows = Fold(C(fields), C([]), Concat(V("acc"), Map(G(V("native"), Concat(C("/"), V("field")), C([])),
        R(scope=Concat(V("scope"), List(V("field"))), id=G(V("item"), "/id"), feature=G(V("item"), "/feature", C(None)),
            role=G(V("item"), "/role", C(None)), record=V("item"), frame=G(V("item"), "/frame", G(V("native"), "/frame", C(None))),
            units=G(V("item"), "/units", G(V("native"), "/units", C(None)))))), "field")
    feature_rows = Map(Entries(G(V("native"), "/features", C({}))), R(scope=Concat(V("scope"), C(["features"])),
        id=At(V("item"), C(0)), feature=At(V("item"), C(0)), role=G(At(V("item"), C(1)), "/role", C(None)), record=At(V("item"), C(1)),
        frame=G(At(V("item"), C(1)), "/frame", G(V("native"), "/frame", C(None))), units=G(At(V("item"), C(1)), "/units", G(V("native"), "/units", C(None)))))
    layers = Fold(G(V("native"), "/layers", C([])), C([]), Concat(V("acc"), Call("style.primary", V("layer"),
        Concat(V("scope"), List(C("layers"), G(V("layer"), "/id"))))), "layer")
    functions["style.primary"] = {"parameters": ["native", "scope"], "body": Concat(rows, feature_rows, layers)}
    vertex = At(G(V("record"), "/vertices"), G(V("locator"), "/vertex"))
    point = At(G(V("record"), "/points"), G(V("locator"), "/index"))
    segment = L([("index", G(V("locator"), "/segment")), ("fraction", G(V("locator"), "/fraction")),
        ("a", At(G(V("record"), "/points"), V("index"))), ("b", At(G(V("record"), "/points"), Z("add", V("index"), C(1))))],
        Require(Both(Q("ge", V("fraction"), C(0.0)), Q("le", V("fraction"), C(1.0))), Call("style.add", V("a"),
            Call("style.scale", Call("style.sub", V("b"), V("a")), V("fraction"))), "actual-style-segment-correspondence"))
    barycentric = L([("face", At(G(V("record"), "/faces"), G(V("locator"), "/triangle"))), ("weights", G(V("locator"), "/barycentric"))],
        Require(Both(Q("eq", Len(V("face")), C(3)), Q("eq", Len(V("weights")), C(3)),
            Q("eq", Len(Filter(V("weights"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0))))), C(3)),
            Q("le", A("abs", A("sub", _sum(V("weights")), C(1.0))), V("tolerance"))),
            Map(C([0, 1, 2]), _sum(Map(C([0, 1, 2]), A("mul", At(V("weights"), V("corner")),
                At(At(G(V("record"), "/vertices"), At(V("face"), V("corner"))), V("axis"))), "corner")), "axis"),
            "actual-style-barycentric-correspondence"))
    command_point = L([("command", At(G(V("record"), "/commands"), G(V("locator"), "/command")))],
        Require(Q("in", G(V("locator"), "/coordinate"), C(["point", "control", "control1", "control2"])),
            At(V("command"), G(V("locator"), "/coordinate")), "actual-style-native-curve-control-locator"))
    locate = T(Q("eq", G(V("locator"), "/kind"), C("command-control")), command_point,
        T(Q("eq", G(V("locator"), "/kind"), C("point")), point,
        T(Q("eq", G(V("locator"), "/kind"), C("position")), G(V("record"), "/position"),
        T(Q("eq", G(V("locator"), "/kind"), C("path-segment")), segment,
        T(Q("eq", G(V("locator"), "/kind"), C("mesh-vertex")), vertex,
        Require(Q("eq", G(V("locator"), "/kind"), C("triangle-barycentric")), barycentric, "implemented-style-native-correspondence-locator"))))))
    functions["style.locate"] = {"parameters": ["record", "locator", "tolerance"], "body": locate}


def compile_topology(rule, identity, functions):
    """Apply actual rewrites and verify their retained semantic/metric mapping."""
    topology_functions(functions)
    mappings = rule.get("sourceMappings", ())
    if not rule.get("rewrites") or not mappings or type(rule.get("maximumPasses")) is not int or rule["maximumPasses"] <= 0:
        fail("unacquired_style_topology", "Topological abstraction requires owned rewrites and actual source-to-retained mappings")
    for mapping in mappings:
        if not mapping.get("sources") or len(set(mapping["sources"])) != len(mapping["sources"]) or not mapping.get("retainedRole") \
                or not mapping.get("target", {}).get("id") or not mapping.get("evidence") or not mapping.get("correspondences"):
            fail("incomplete_style_correspondence", "Every omission/merge needs an actual target, source feature set, metric correspondences and evidence")
        for correspondence in mapping["correspondences"]:
            if correspondence.get("sourceFeature") not in mapping["sources"] or not correspondence.get("sourceObject"):
                fail("unbound_style_correspondence", "Every metric correspondence must address one actual source depiction object")
            _positive(correspondence["tolerance"], "correspondence.tolerance", zero=True)
            _positive(correspondence["barycentricTolerance"], "correspondence.barycentricTolerance", zero=True)
            if any(not correspondence.get(key) for key in ("sourceFrame", "targetFrame", "sourceUnits", "targetUnits")):
                fail("unscoped_style_correspondence", "A topological abstraction keeps its actual source and target native frames and units")
            matrix = correspondence["projectiveMap"]
            if len(matrix) not in (3, 4) or any(len(row) not in (3, 4) for row in matrix) or len({len(row) for row in matrix}) != 1:
                fail("invalid_style_correspondence", "An actual metric correspondence requires a dimensioned homogeneous map")
            for row in matrix:
                for value in row:
                    finite(value)
        if {row["sourceFeature"] for row in mapping["correspondences"]} != set(mapping["sources"]):
            fail("incomplete_style_correspondence", "Every merged or omitted source feature needs its actual retained geometric correspondence")
    metric = L([("matches", Filter(V("beforeRows"), Both(Q("eq", G(V("item"), "/id"), G(V("correspondence"), "/sourceObject")),
        Q("eq", G(V("item"), "/feature"), G(V("correspondence"), "/sourceFeature")))))],
        Require(Q("eq", Len(V("matches")), C(1)), L([("source", At(V("matches"), C(0))),
            ("a", Call("style.locate", G(V("source"), "/record"), G(V("correspondence"), "/sourceLocator"), G(V("correspondence"), "/barycentricTolerance"))),
            ("b", Call("style.locate", G(V("target"), "/record"), G(V("correspondence"), "/targetLocator"), G(V("correspondence"), "/barycentricTolerance"))),
            ("homogeneous", Map(G(V("correspondence"), "/projectiveMap"), Call("style.dot", V("item"), Concat(V("a"), C([1.0]))))),
            ("denominator", At(V("homogeneous"), Z("sub", Len(V("homogeneous")), C(1))))],
            Require(Both(Q("ne", V("denominator"), C(0.0)), Q("eq", Len(V("b")), Z("sub", Len(V("homogeneous")), C(1))),
                Q("eq", G(V("source"), "/frame"), G(V("correspondence"), "/sourceFrame")), Q("eq", G(V("source"), "/units"), G(V("correspondence"), "/sourceUnits")),
                Q("eq", G(V("target"), "/frame"), G(V("correspondence"), "/targetFrame")), Q("eq", G(V("target"), "/units"), G(V("correspondence"), "/targetUnits"))),
                L([("mapped", Map(Range(C(0), Len(V("b"))), A("div", At(V("homogeneous"), V("item")), V("denominator")))),
                    ("error", Call("style.norm", Call("style.sub", V("mapped"), V("b"))))],
                    Require(Q("le", V("error"), G(V("correspondence"), "/tolerance")), R(source=V("source"), target=V("target"),
                        sourcePoint=V("a"), targetPoint=V("b"), mappedPoint=V("mapped"), residual=V("error"), declaration=V("correspondence")),
                        "actual-style-merged-feature-metric-correspondence")), "actual-style-correspondence-frames-and-extents")),
            "unambiguous-style-source-depiction-object"))
    mapping = L([("sources", Filter(V("beforeRows"), Q("in", G(V("item"), "/feature"), G(V("mapping"), "/sources")))),
        ("targets", Filter(V("afterRows"), Both(Q("eq", G(V("item"), "/id"), G(V("mapping"), "/target/id")),
            Q("eq", G(V("item"), "/role"), G(V("mapping"), "/retainedRole")))))],
        Require(Both(Q("eq", Len(V("targets")), C(1)), Q("eq", Len(Filter(G(V("mapping"), "/sources"),
            Q("gt", Len(Filter(V("sources"), Q("eq", G(V("row"), "/feature"), V("sourceFeature")), "row")), C(0)), "sourceFeature")), Len(G(V("mapping"), "/sources")))),
            L([("target", At(V("targets"), C(0)))], Merge(V("mapping"), R(sourceRecords=V("sources"), targetRecord=V("target"),
                metricCorrespondences=Map(G(V("mapping"), "/correspondences"), metric, "correspondence")))), "actual-source-features-and-retained-topological-role"))
    removed = Filter(V("beforeRows"), Q("eq", Len(Filter(V("afterRows"), Both(Q("eq", G(V("after"), "/scope"), G(V("before"), "/scope")),
        Q("eq", G(V("after"), "/id"), G(V("before"), "/id")), Q("eq", G(V("after"), "/feature"), G(V("before"), "/feature"))), "after")), C(0)), "before")
    covered = Q("eq", Len(Filter(V("removed"), Q("gt", Len(Filter(V("mappings"), Q("in", G(V("row"), "/feature"), G(V("mapping"), "/sources")), "mapping")), C(0)), "row")), Len(V("removed")))
    retained = R(styleSourceMappings=Concat(G(V("native"), "/styleSourceMappings", C([])), V("mappings")),
        styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])), List(R(rule=C(identity), kind=C("verified-native-topological-abstraction"),
            sourceNative=V("native"), removedRecords=V("removed"), mappings=V("mappings")))))
    return L([("beforeRows", Call("style.primary", V("native"), C([]))),
        ("rewritten", {"op": "rewrite", "value": V("native"), "rules": C(rule["rewrites"]), "maxPasses": rule["maximumPasses"]}),
        ("afterRows", Call("style.primary", V("rewritten"), C([]))), ("mappings", Map(C(mappings), mapping, "mapping")), ("removed", removed)],
        Require(covered, Merge(V("rewritten"), retained), "every-removed-native-depiction-object-has-an-actual-mapping"))


def compile_cage(rule, identity, functions):
    """Constrained displacement cage over actual native points and patches.

    Hard protected bindings, target constraints and orientation cells are
    checked on the actual solved geometry. Neighboring patches share the same
    control displacement; their original independent geometry is never rebuilt
    from a lower fidelity proxy.
    """
    from .knowledge_style_curves import path_cage_bindings, transform_commands
    dimension = rule["dimension"]
    if dimension not in (2, 3) or not rule.get("frame") or not rule.get("units"):
        fail("invalid_style_frame", "Morphology needs its explicit native dimension, frame and units", rule=identity)
    fidelity = _positive(rule["fidelityWeight"], "fidelityWeight")
    smoothness = _positive(rule["smoothnessWeight"], "smoothnessWeight", zero=True)
    tolerance = _positive(rule["constraintTolerance"], "constraintTolerance")
    rank_tolerance = _positive(rule["constraintRankTolerance"], "constraintRankTolerance")
    binding_tolerance = _positive(rule["bindingTolerance"], "bindingTolerance")
    minimum_ratio = _positive(rule["minimumOrientationRatio"], "minimumOrientationRatio")
    pivot_tolerance = _positive(rule["pivotTolerance"], "pivotTolerance")
    if rank_tolerance >= 1 or pivot_tolerance >= 1:
        fail("invalid_style_parameter", "Cage rank and pivot scopes must be relative tolerances below one")
    targets = rule["targets"]
    if not targets:
        fail("unacquired_style_morphology", "A cage has no actual role-conditioned targets")
    for target in targets:
        if target["mode"] not in ("hard", "soft") or len(target["matrix"]) != dimension or any(len(row) != dimension for row in target["matrix"]):
            fail("invalid_style_target", "Morphology needs an actual dimensioned affine role target")
        if len(target["offset"]) != dimension or len(target["reference"]) != dimension:
            fail("invalid_style_target", "Morphology target reference and offset use the declared native frame")
        for value in [*target["offset"], *target["reference"], *[v for row in target["matrix"] for v in row]]:
            finite(value)
        if target["mode"] == "soft":
            _positive(target["weight"], "target.weight")
    prefix = "style.cage." + identity
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    zero = C([0.0] * dimension)
    dot = lambda a, b: Call("style.dot", a, b)
    sub = lambda a, b: Call("style.sub", a, b)
    norm = lambda a: Call("style.norm", a)
    row_coefficients = Map(Range(C(0), V("count")), _sum(Map(Filter(V("binding"), Q("eq", At(V("indices"), G(V("item"), "/control")), V("controlIndex"))),
        G(V("item"), "/weight"))), "controlIndex")
    valid_binding = Both(Q("gt", Len(V("binding")), C(0)),
        Q("eq", Len(Filter(V("binding"), Q("in", G(V("item"), "/control"), {"op": "keys", "value": V("indices")}))), Len(V("binding"))),
        Q("le", A("abs", A("sub", _sum(Map(V("binding"), G(V("item"), "/weight"))), C(1.0))), C(binding_tolerance)))
    define("binding", ["binding", "indices", "count"], Require(valid_binding, row_coefficients, "actual-partition-of-unity-cage-binding"))
    moved = Map(C(list(range(dimension))), A("add", At(V("point"), V("axis")), _sum(Map(Range(C(0), Len(V("displacements"))),
        A("mul", At(V("coefficients"), V("item")), At(At(V("displacements"), V("item")), V("axis")))))), "axis")
    define("move", ["point", "binding", "indices", "displacements"], Require(Q("eq", Len(V("point")), C(dimension)),
        L([("coefficients", call("binding", V("binding"), V("indices"), Len(V("displacements"))))], moved), "native-point-cage-dimension"))
    records = lambda field: G(V("native"), "/" + field, C([]))
    target_displacement = sub(Call("style.add", G(V("target"), "/reference"), Call("style.add", G(V("target"), "/offset"),
        Map(G(V("target"), "/matrix"), dot(V("item"), sub(G(V("control"), "/position"), G(V("target"), "/reference")))))), G(V("control"), "/position"))
    target_rows = Fold(Range(C(0), V("count")), C([]), L([("control", At(V("controls"), V("controlIndex")))],
        Concat(V("acc"), Map(Filter(C(targets), Both(Call("style.matches", V("control"), V("item")),
            {"op": "not", "value": Q("in", G(V("control"), "/feature", C(None)), I("/protectedFeatures"))})),
            R(index=V("controlIndex"), displacement=target_displacement, mode=G(V("target"), "/mode"),
                weight=G(V("target"), "/weight", C(1.0)), source=V("target")), "target"))), "controlIndex")
    unit_row = lambda index: Map(Range(C(0), V("count")), T(Q("eq", V("item"), index), C(1.0), C(0.0)))
    protected_controls = Map(Filter(Range(C(0), V("count")), Q("in", G(At(V("controls"), V("item")), "/feature", C(None)), I("/protectedFeatures"))),
        R(coefficients=unit_row(V("protectedIndex")), displacement=zero, source=R(control=G(At(V("controls"), V("protectedIndex")), "/id"))), "protectedIndex")
    hard_targets = Map(Filter(V("targets"), Q("eq", G(V("item"), "/mode"), C("hard"))),
        R(coefficients=unit_row(G(V("target"), "/index")), displacement=G(V("target"), "/displacement"), source=G(V("target"), "/source")), "target")
    protected_paths = Fold(Concat(records("paths"), records("regions")), C([]), T(Q("in", G(V("item"), "/feature", C(None)), I("/protectedFeatures")),
        Concat(V("acc"), Map(path_cage_bindings(V("item")), R(coefficients=call("binding", V("binding"), V("indices"), V("count")),
            displacement=zero, source=R(feature=G(V("item"), "/feature"))), "binding")), V("acc")))
    protected_anchors = Map(Filter(records("semanticAnchors"), Q("in", G(V("item"), "/feature"), I("/protectedFeatures"))),
        R(coefficients=call("binding", G(V("item"), "/binding"), V("indices"), V("count")), displacement=zero, source=R(feature=G(V("item"), "/feature"))))
    protected_parts = Fold(Filter(records("parts"), Q("in", G(V("item"), "/feature", C(None)), I("/protectedFeatures"))), C([]),
        Concat(V("acc"), Map(G(V("part"), "/vertexBindings"), R(coefficients=call("binding", V("binding"), V("indices"), V("count")),
            displacement=zero, source=R(feature=G(V("part"), "/feature"))), "binding")), "part")
    # Reorthogonalized row selection avoids singular KKT systems caused by
    # repeated protected endpoints. Every original equality is checked later;
    # dependent contradictory constraints cannot disappear through this step.
    orthogonal = Fold(G(V("basis"), "/vectors"), V("residual"), sub(V("acc"), Call("style.scale", V("item"), dot(V("item"), V("acc")))))
    independent = Fold(V("hard"), R(rows=C([]), vectors=C([])), L([("basis", V("acc")), ("residual", G(V("row"), "/coefficients")),
        ("residual", orthogonal), ("residual", orthogonal), ("length", norm(V("residual"))), ("originalLength", norm(G(V("row"), "/coefficients")))],
        T(Q("gt", V("length"), A("mul", C(rank_tolerance), V("originalLength"))),
            R(rows=Concat(G(V("basis"), "/rows"), List(V("row"))),
                vectors=Concat(G(V("basis"), "/vectors"), List(Call("style.scale", V("residual"), A("div", C(1.0), V("length")))))), V("basis"))), "row")
    edge_incidence = lambda index: A("sub", T(Q("eq", At(V("indices"), G(V("edge"), "/a")), index), C(1.0), C(0.0)),
        T(Q("eq", At(V("indices"), G(V("edge"), "/b")), index), C(1.0), C(0.0)))
    hessian_entry = A("add", T(Q("eq", V("i"), V("j")), A("add", C(fidelity), _sum(Map(Filter(V("targets"),
        Both(Q("eq", G(V("item"), "/index"), V("i")), Q("eq", G(V("item"), "/mode"), C("soft")))), G(V("item"), "/weight")))), C(0.0)),
        A("mul", C(smoothness), _sum(Map(V("edges"), A("mul", G(V("edge"), "/weight"), edge_incidence(V("i")), edge_incidence(V("j"))), "edge"))))
    hessian = Map(Range(C(0), V("count")), Map(Range(C(0), V("count")), hessian_entry, "j"), "i")
    force = Map(Range(C(0), V("count")), Map(C(list(range(dimension))), _sum(Map(Filter(V("targets"),
        Both(Q("eq", G(V("item"), "/index"), V("i")), Q("eq", G(V("item"), "/mode"), C("soft")))),
        A("mul", G(V("item"), "/weight"), At(G(V("item"), "/displacement"), V("axis"))))), "axis"), "i")
    matrix = Concat(Map(Range(C(0), V("count")), Concat(At(V("hessian"), V("i")),
        Map(V("constraints"), At(G(V("item"), "/coefficients"), V("i")))), "i"),
        Map(V("constraints"), Concat(G(V("item"), "/coefficients"), Map(V("constraints"), C(0.0)))))
    error = norm(sub(Map(C(list(range(dimension))), dot(G(V("row"), "/coefficients"),
        Map(V("displacements"), At(V("item"), V("axis")))), "axis"), G(V("row"), "/displacement")))
    control_positions = Map(Range(C(0), V("count")), Call("style.add", G(At(V("controls"), V("item")), "/position"), At(V("displacements"), V("item"))))
    original_cell = Map(G(V("cell"), "/controls"), G(At(V("controls"), At(V("indices"), V("item"))), "/position"))
    changed_cell = Map(G(V("cell"), "/controls"), At(V("positions"), At(V("indices"), V("item"))))
    measure = "style.area" if dimension == 2 else "style.volume"
    orientation = L([("before", Call(measure, original_cell)), ("after", Call(measure, changed_cell))],
        Both(Q("ne", V("before"), C(0.0)), Q("gt", A("mul", V("before"), V("after")), C(0.0)),
            Q("ge", A("abs", V("after")), A("mul", C(minimum_ratio), A("abs", V("before"))))))
    def move_record(value):
        fields = []
        for field, binding in (("points", "pointBindings"), ("polygon", "polygonBindings")):
            mapped = Map(Range(C(0), Len(G(value, "/" + field))), call("move", At(G(value, "/" + field), V("pointIndex")),
                At(G(value, "/" + binding), V("pointIndex")), V("indices"), V("displacements")), "pointIndex")
            fields.append(T(Q("eq", G(value, "/" + field, C(None)), C(None)), C({}),
                Require(Q("eq", Len(G(value, "/" + field)), Len(G(value, "/" + binding))), R(**{field: mapped}),
                    "every-native-point-retains-its-cage-binding")))
        fields.append(T(Q("eq", G(value, "/commands", C(None)), C(None)), C({}),
            R(commands=transform_commands(value, lambda point, binding: call("move", point, binding, V("indices"), V("displacements")), bindings=True))))
        return T(Q("in", G(value, "/feature", C(None)), I("/protectedFeatures")), value,
            Require(Either(*[Q("ne", G(value, "/" + field, C(None)), C(None)) for field in ("points", "polygon", "commands")]),
                Merge(value, *fields), "native-morphology-needs-actual-retained-curve-construction"))
    moved_vertices = Map(Range(C(0), Len(G(V("part"), "/vertices"))), call("move", At(G(V("part"), "/vertices"), V("pointIndex")),
        At(G(V("part"), "/vertexBindings"), V("pointIndex")), V("indices"), V("displacements")), "pointIndex")
    face_normals = Map(G(V("part"), "/faces"), Call("style.cross",
        sub(At(V("vertices"), At(V("item"), C(1))), At(V("vertices"), At(V("item"), C(0)))),
        sub(At(V("vertices"), At(V("item"), C(2))), At(V("vertices"), At(V("item"), C(0))))))
    normals = Map(Range(C(0), Len(V("vertices"))), Call("style.unit", Map(C([0, 1, 2]), _sum(Map(
        Filter(Range(C(0), Len(G(V("part"), "/faces"))), Q("in", V("vertex"), At(G(V("part"), "/faces"), V("item")))),
        At(At(V("faceNormals"), V("item")), V("axis")))), "axis")), "vertex")
    changed_part = L([("vertices", moved_vertices)], Merge(V("part"), R(vertices=V("vertices")),
        T(Q("in", C("normals"), {"op": "keys", "value": V("part")}),
            Require(C(dimension == 3 and rule.get("normalPolicy") == "area-weighted-vertex"),
                L([("faceNormals", face_normals)], R(normals=normals)), "actual-morphology-normal-transport-policy"), C({}))))
    moved_parts = Map(records("parts"), T(Q("in", G(V("part"), "/feature", C(None)), I("/protectedFeatures")), V("part"),
        Require(Q("eq", Len(G(V("part"), "/vertices")), Len(G(V("part"), "/vertexBindings"))),
            changed_part, "every-native-surface-point-retains-its-cage-binding")), "part")
    moved_anchors = Map(records("semanticAnchors"), T(Q("in", G(V("item"), "/feature"), I("/protectedFeatures")), V("item"),
        Merge(V("item"), R(position=call("move", G(V("item"), "/position"), G(V("item"), "/binding"), V("indices"), V("displacements"))))))
    output = Merge(V("native"), R(
        controlPoints=Map(Range(C(0), V("count")), T(Q("in", G(At(V("controls"), V("item")), "/feature", C(None)), I("/protectedFeatures")), At(V("controls"), V("item")),
            Merge(At(V("controls"), V("item")), R(position=At(V("positions"), V("item")))))),
        paths=Map(records("paths"), move_record(V("item"))), regions=Map(records("regions"), move_record(V("item"))),
        parts=moved_parts, semanticAnchors=moved_anchors,
        styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])), List(R(rule=C(identity), kind=C("constrained-cage-displacement"),
            sourceControlPoints=V("controls"), sourceParts=records("parts"), sourcePaths=records("paths"), sourceRegions=records("regions"),
            displacements=V("displacements"), hardConstraints=V("hard"), independentConstraints=V("constraints"),
            orientationCells=V("cells"), frame=C(rule["frame"]), units=C(rule["units"]), numericPolicy=C("strict-reference-v1"))))))
    return L([("controls", G(V("native"), "/controlPoints")), ("count", Len(V("controls"))),
        ("indices", Obj(Map(Range(C(0), V("count")), List(G(At(V("controls"), V("item")), "/id"), V("item"))))),
        ("edges", G(V("native"), "/controlEdges")), ("cells", G(V("native"), "/orientationCells"))], Require(Both(
        Q("eq", G(V("native"), "/frame"), C(rule["frame"])), Q("eq", G(V("native"), "/units"), C(rule["units"])), Q("gt", V("count"), C(0)),
        Q("eq", Len(Filter(V("controls"), Q("eq", Len(G(V("item"), "/position")), C(dimension)))), V("count")),
        Q("eq", Len(Filter(V("edges"), Both(Q("in", G(V("item"), "/a"), {"op": "keys", "value": V("indices")}),
            Q("in", G(V("item"), "/b"), {"op": "keys", "value": V("indices")}), Q("gt", G(V("item"), "/weight"), C(0.0)), Q("ne", G(V("item"), "/a"), G(V("item"), "/b"))))), Len(V("edges"))),
        Q("gt", Len(V("cells")), C(0)), Q("eq", Len(Filter(V("cells"), Both(Q("eq", Len(G(V("item"), "/controls")), C(dimension + 1)),
            Q("eq", Len({"op": "unique", "value": G(V("item"), "/controls")}), C(dimension + 1))))), Len(V("cells")))),
        L([("targets", target_rows), ("hard", {"op": "unique", "value": Concat(protected_controls, protected_paths, protected_anchors, protected_parts, hard_targets),
            "key": R(coefficients=G(V("item"), "/coefficients"), displacement=G(V("item"), "/displacement"))}),
           ("basis", independent), ("constraints", G(V("basis"), "/rows")), ("hessian", hessian),
           ("solution", {"op": "linear.solve", "matrix": matrix, "right": Concat(force, Map(V("constraints"), G(V("item"), "/displacement"))), "pivotTolerance": pivot_tolerance}),
           ("displacements", Map(Range(C(0), V("count")), At(V("solution"), V("item")))), ("positions", control_positions)],
           Require(Both(Q("eq", Len(Filter(V("hard"), Q("le", error, C(tolerance)), "row")), Len(V("hard"))),
               Q("eq", Len(Filter(V("cells"), orientation, "cell")), Len(V("cells")))), output, "protected-correspondence-and-orientation-after-native-cage-solve")),
        "actual-dimensioned-cage-topology-and-source-frame"))


def contour_functions(functions, prefix):
    """Owned projective clipping and occlusion intervals for retained edges.

    Triangle projection cones and front-plane half spaces clip the complete
    native segment. Visibility is not inferred by sparsely checking a rendered
    bitmap. Exact generic ray predicates independently check every admitted
    visible interval midpoint; source interval tolerances stay explicit.
    """
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    sub = lambda a, b: Call("style.sub", a, b)
    dot = lambda a, b: Call("style.dot", a, b)
    cross = lambda a, b: Call("style.cross", a, b)
    scale = lambda a, b: Call("style.scale", a, b)
    lerp = lambda a, b, t: Call("style.add", a, scale(sub(b, a), t))
    define("depth", ["camera", "point"], dot(sub(V("point"), G(V("camera"), "/origin")), G(V("camera"), "/forward")))
    project = L([("relative", sub(V("point"), G(V("camera"), "/origin"))), ("depth", dot(V("relative"), G(V("camera"), "/forward"))),
        ("factor", T(Q("eq", G(V("camera"), "/projection"), C("perspective")),
            Require(Q("gt", V("depth"), C(0.0)), A("div", G(V("camera"), "/focalPixels"), V("depth")), "front-facing-native-projective-point"),
            Require(Q("eq", G(V("camera"), "/projection"), C("orthographic")), G(V("camera"), "/pixelsPerUnit"), "declared-style-camera-projection")))],
        R(point=List(A("add", G(V("camera"), "/principalPoint/0"), A("mul", V("factor"), dot(V("relative"), G(V("camera"), "/right")))),
            A("sub", G(V("camera"), "/principalPoint/1"), A("mul", V("factor"), dot(V("relative"), G(V("camera"), "/up"))))), depth=V("depth")))
    define("project", ["camera", "point"], project)
    interval = T({"op": "not", "value": G(V("interval"), "/valid")}, V("interval"),
        T(Q("eq", V("slope"), C(0.0)), Merge(V("interval"), R(valid=Q("ge", V("offset"), C(0.0)))),
            L([("crossing", A("div", A("neg", V("offset")), V("slope"))),
                ("minimum", T(Q("gt", V("slope"), C(0.0)), A("max", G(V("interval"), "/minimum"), V("crossing")), G(V("interval"), "/minimum"))),
                ("maximum", T(Q("lt", V("slope"), C(0.0)), A("min", G(V("interval"), "/maximum"), V("crossing")), G(V("interval"), "/maximum")))],
                R(minimum=V("minimum"), maximum=V("maximum"), valid=Q("le", V("minimum"), V("maximum"))))))
    define("interval", ["interval", "offset", "slope"], interval)
    edge = L([("a", At(V("polygon"), V("index"))), ("b", At(V("polygon"), Z("rem", Z("add", V("index"), C(1)), Len(V("polygon"))))),
        ("qa", A("mul", V("sign"), A("sub", call("depth", V("camera"), V("a")), V("boundary")))),
        ("qb", A("mul", V("sign"), A("sub", call("depth", V("camera"), V("b")), V("boundary"))))],
        Concat(V("acc"), T(Q("ge", V("qa"), C(0.0)), List(V("a")), C([])),
            T(Q("lt", A("mul", V("qa"), V("qb")), C(0.0)),
                List(lerp(V("a"), V("b"), A("div", V("qa"), A("sub", V("qa"), V("qb"))))), C([]))))
    define("clip-polygon", ["camera", "polygon", "boundary", "sign"],
        Fold(Range(C(0), Len(V("polygon"))), C([]), edge, "index"))
    clipped = L([("near", call("clip-polygon", V("camera"), G(V("face"), "/vertices"), G(V("camera"), "/near"), C(1.0))),
        ("polygon", call("clip-polygon", V("camera"), V("near"), G(V("camera"), "/far"), C(-1.0)))],
        T(Q("lt", Len(V("polygon")), C(3)), C([]), Map(Range(C(1), Z("sub", Len(V("polygon")), C(1))),
            Merge(V("face"), R(id=R(source=G(V("face"), "/id"), piece=V("item")), original=G(V("face"), "/id"),
                vertices=List(At(V("polygon"), C(0)), At(V("polygon"), V("item")), At(V("polygon"), Z("add", V("item"), C(1)))))))))
    define("clip-face", ["camera", "face"], clipped)
    direction = sub(G(V("segment"), "/b"), G(V("segment"), "/a"))
    view_side = T(Q("eq", G(V("camera"), "/projection"), C("perspective")),
        cross(sub(V("a"), G(V("camera"), "/origin")), sub(V("b"), G(V("camera"), "/origin"))),
        cross(sub(V("b"), V("a")), G(V("camera"), "/forward")))
    base = T(Q("eq", G(V("camera"), "/projection"), C("perspective")), G(V("camera"), "/origin"), V("a"))
    sides = Map(C([0, 1, 2]), L([("a", At(G(V("face"), "/vertices"), V("side"))),
        ("b", At(G(V("face"), "/vertices"), Z("rem", Z("add", V("side"), C(1)), C(3)))),
        ("opposite", At(G(V("face"), "/vertices"), Z("rem", Z("add", V("side"), C(2)), C(3)))),
        ("normal", view_side), ("base", base), ("orientation", dot(V("normal"), sub(V("opposite"), V("base")))),
        ("normal", scale(V("normal"), T(Q("gt", V("orientation"), C(0.0)), C(1.0), C(-1.0))))],
        R(normal=V("normal"), origin=V("base"), orientation=V("orientation"))), "side")
    facing = T(Q("eq", G(V("camera"), "/projection"), C("perspective")),
        dot(V("normal"), sub(G(V("camera"), "/origin"), G(V("face"), "/vertices/0"))),
        A("neg", dot(V("normal"), G(V("camera"), "/forward"))))
    halfspaces = Fold(V("planes"), R(minimum=C(0.0), maximum=C(1.0), valid=C(True)),
        call("interval", V("acc"), dot(G(V("plane"), "/normal"), sub(G(V("segment"), "/a"), G(V("plane"), "/origin"))),
            dot(G(V("plane"), "/normal"), direction)), "plane")
    occlusion = L([("normal", cross(sub(G(V("face"), "/vertices/1"), G(V("face"), "/vertices/0")),
        sub(G(V("face"), "/vertices/2"), G(V("face"), "/vertices/0")))), ("facing", facing), ("sides", sides)],
        T(Either(Q("eq", V("facing"), C(0.0)), Q("gt", Len(Filter(V("sides"), Q("eq", G(V("item"), "/orientation"), C(0.0)))), C(0))),
            R(minimum=C(0.0), maximum=C(0.0), valid=C(False)),
            L([("planes", Concat(V("sides"), List(R(normal=scale(V("normal"), T(Q("gt", V("facing"), C(0.0)), C(-1.0), C(1.0))),
                origin=G(V("face"), "/vertices/0")))))], halfspaces)))
    define("occlusion", ["camera", "segment", "face"], occlusion)
    hidden = Map(Filter(V("faces"), Both(G(V("item"), "/occludes"),
        {"op": "not", "value": Q("in", G(V("item"), "/original"), G(V("segment"), "/adjacent"))})),
        call("occlusion", V("camera"), V("segment"), V("item")))
    boundaries = {"op": "sort", "order": "numeric", "value": {"op": "unique", "value":
        Fold(V("hidden"), C([0.0, 1.0]), Concat(V("acc"), List(G(V("item"), "/minimum"), G(V("item"), "/maximum"))))}}
    visible = Filter(Map(Range(C(1), Len(V("boundaries"))), L([("a", At(V("boundaries"), Z("sub", V("item"), C(1)))),
        ("b", At(V("boundaries"), V("item"))), ("middle", A("mul", C(0.5), A("add", V("a"), V("b"))))],
        R(minimum=V("a"), maximum=V("b"), visible=Both(Q("lt", V("a"), V("b")), Q("eq", Len(Filter(V("hidden"),
            Both(Q("le", G(V("item"), "/minimum"), V("middle")), Q("ge", G(V("item"), "/maximum"), V("middle"))))), C(0)))))), G(V("item"), "/visible"))
    define("visible", ["camera", "segment", "faces"], L([("hidden", Filter(hidden,
        Both(G(V("item"), "/valid"), Q("lt", G(V("item"), "/minimum"), G(V("item"), "/maximum"))))),
        ("boundaries", boundaries)], R(intervals=visible, occlusionIntervals=V("hidden"))))


def compile_contours(rule, identity, functions):
    """Extract role-bearing native boundaries from an actual spatial surface."""
    prefix = "style.contour." + identity
    contour_functions(functions, prefix)
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    dot = lambda a, b: Call("style.dot", a, b)
    sub = lambda a, b: Call("style.sub", a, b)
    cross = lambda a, b: Call("style.cross", a, b)
    lerp = lambda a, b, t: Call("style.add", a, Call("style.scale", sub(b, a), t))
    camera_tolerance = _positive(rule["cameraTolerance"], "cameraTolerance")
    crease = finite(rule["creaseRadians"])
    if not 0 <= crease <= math.pi or not rule["classOrder"] or set(rule["classOrder"]) - {"silhouette", "overlap", "material", "crease"}:
        fail("invalid_style_contour", "Contour classes and crease threshold must be actual owned predicates")
    faces = Fold(G(V("native"), "/parts"), C([]), Concat(V("acc"), Map(Range(C(0), Len(G(V("part"), "/faces"))),
        L([("indices", At(G(V("part"), "/faces"), V("faceIndex"))),
            ("points", Map(V("indices"), At(G(V("part"), "/vertices"), V("item"))))],
            Require(Q("eq", Len(V("indices")), C(3)), R(id=R(part=G(V("part"), "/id"), face=V("faceIndex")),
                vertices=V("points"), indices=V("indices"), part=G(V("part"), "/id"),
                normal=Call("style.unit", cross(sub(At(V("points"), C(1)), At(V("points"), C(0))), sub(At(V("points"), C(2)), At(V("points"), C(0))))),
                role=G(At(G(V("part"), "/faceSemantics"), V("faceIndex")), "/role"),
                feature=G(At(G(V("part"), "/faceSemantics"), V("faceIndex")), "/feature", C(None)),
                material=G(At(G(V("part"), "/faceSemantics"), V("faceIndex")), "/material"),
                occludes=G(At(G(V("part"), "/faceSemantics"), V("faceIndex")), "/occludes")), "actual-triangulated-contour-source")), "faceIndex")), "part")
    edge_rows = Fold(V("faces"), C([]), Concat(V("acc"), Map(C([0, 1, 2]), L([
        ("ia", At(G(V("face"), "/indices"), V("side"))), ("ib", At(G(V("face"), "/indices"), Z("rem", Z("add", V("side"), C(1)), C(3)))),
        ("a", At(G(V("face"), "/vertices"), V("side"))), ("b", At(G(V("face"), "/vertices"), Z("rem", Z("add", V("side"), C(1)), C(3)))),
        ("ascending", Q("lt", V("ia"), V("ib")))], R(key=R(part=G(V("face"), "/part"),
            vertices=List(T(V("ascending"), V("ia"), V("ib")), T(V("ascending"), V("ib"), V("ia")))),
            a=T(V("ascending"), V("a"), V("b")), b=T(V("ascending"), V("b"), V("a")), face=V("face"))), "side")), "face")
    face_front = Q("gt", dot(G(V("item"), "/face/normal"), T(Q("eq", G(V("camera"), "/projection"), C("perspective")),
        sub(G(V("camera"), "/origin"), G(V("item"), "/a")), Call("style.scale", G(V("camera"), "/forward"), C(-1.0)))), C(0.0))
    normals_crease = Q("le", dot(G(V("left"), "/face/normal"), G(V("right"), "/face/normal")), C(math.cos(crease)))
    silhouette = Both(Q("gt", Len(V("front")), C(0)), Either(Q("eq", Len(V("incidences")), C(1)), Q("lt", Len(V("front")), Len(V("incidences")))))
    overlap = Both(Q("gt", Len(V("front")), C(0)), Q("gt", Len(V("incidences")), C(1)), Q("lt", Len(V("front")), Len(V("incidences"))))
    material_edge = Both(Q("gt", Len(V("front")), C(0)), Q("gt", Len({"op": "unique", "value": Map(V("front"), G(V("item"), "/face/material"))}), C(1)))
    crease_edge = Q("gt", Len(Filter(V("front"), Q("gt", Len(Filter(V("incidences"), normals_crease, "right")), C(0)), "left")), C(0))
    classes = R(silhouette=silhouette, overlap=overlap, material=material_edge, crease=crease_edge)
    candidates = Map(V("groups"), L([("incidences", G(V("group"), "/items")), ("first", At(V("incidences"), C(0))),
        ("front", Filter(V("incidences"), face_front)), ("adjacent", Map(V("incidences"), G(V("item"), "/face/id"))),
        ("classes", classes),
        ("classes", Filter(C(rule["classOrder"]), At(V("classes"), V("item"))))],
        R(id=G(V("group"), "/key"), a=G(V("first"), "/a"), b=G(V("first"), "/b"), adjacent=V("adjacent"), classes=V("classes"),
            role=T(Q("gt", Len(V("front")), C(0)), G(At(V("front"), C(0)), "/face/role"), G(V("first"), "/face/role")),
            feature=T(Q("gt", Len(V("front")), C(0)), G(At(V("front"), C(0)), "/face/feature"), G(V("first"), "/face/feature")),
            material=T(Q("gt", Len(V("front")), C(0)), G(At(V("front"), C(0)), "/face/material"), G(V("first"), "/face/material")))), "group")
    clip_segment = L([("aDepth", call("depth", V("camera"), G(V("segment"), "/a"))), ("bDepth", call("depth", V("camera"), G(V("segment"), "/b"))),
        ("near", call("interval", R(minimum=C(0.0), maximum=C(1.0), valid=C(True)), A("sub", V("aDepth"), G(V("camera"), "/near")), A("sub", V("bDepth"), V("aDepth")))),
        ("extent", call("interval", V("near"), A("sub", G(V("camera"), "/far"), V("aDepth")), A("sub", V("aDepth"), V("bDepth"))))],
        Merge(V("segment"), R(clip=V("extent"), a=lerp(G(V("segment"), "/a"), G(V("segment"), "/b"), G(V("extent"), "/minimum")),
            b=lerp(G(V("segment"), "/a"), G(V("segment"), "/b"), G(V("extent"), "/maximum")))))
    segment_paths = L([("visibility", call("visible", V("camera"), V("segment"), V("occluders")))],
        Map(G(V("visibility"), "/intervals"), L([
            ("a", lerp(G(V("segment"), "/a"), G(V("segment"), "/b"), G(V("interval"), "/minimum"))),
            ("b", lerp(G(V("segment"), "/a"), G(V("segment"), "/b"), G(V("interval"), "/maximum"))),
            ("projectedA", call("project", V("camera"), V("a"))), ("projectedB", call("project", V("camera"), V("b")))],
            R(id=R(edge=G(V("segment"), "/id"), interval=V("interval")), role=G(V("segment"), "/role"), feature=G(V("segment"), "/feature"),
                material=G(V("segment"), "/material"), classes=G(V("segment"), "/classes"), **{"class": At(G(V("segment"), "/classes"), C(0))},
                points=List(G(V("projectedA"), "/point"), G(V("projectedB"), "/point")), depths=List(G(V("projectedA"), "/depth"), G(V("projectedB"), "/depth")),
                worldPoints=List(V("a"), V("b")), visible=C(True), included=C(True),
                salience=Call("style.norm", sub(G(V("projectedB"), "/point"), G(V("projectedA"), "/point"))),
                derivedFrom=R(edge=G(V("segment"), "/id"), adjacent=G(V("segment"), "/adjacent"), clippedInterval=G(V("segment"), "/clip"), visibilityInterval=V("interval")),
                styleRule=C(identity))), "interval"))
    functions[prefix + ".segment-paths"] = {"parameters": ["camera", "segment", "occluders"], "body": segment_paths}
    paths = Fold(V("segments"), C([]), Concat(V("acc"), call("segment-paths", V("camera"), V("segment"), V("occluders"))), "segment")
    origin = T(Q("eq", G(V("camera"), "/projection"), C("perspective")), G(V("camera"), "/origin"),
        sub(V("middle"), Call("style.scale", G(V("camera"), "/forward"), A("sub", call("depth", V("camera"), V("middle")), G(V("camera"), "/near")))))
    rays = Map(V("paths"), L([("middle", lerp(G(V("path"), "/worldPoints/0"), G(V("path"), "/worldPoints/1"), C(0.5))), ("origin", origin)],
        R(origin=V("origin"), direction=sub(V("middle"), V("origin")), minimum=C(0.0), maximum=C(1.0),
            exclude=Map(Filter(V("occluders"), Both(G(V("item"), "/occludes"),
                Q("in", G(V("item"), "/original"), G(V("path"), "/derivedFrom/adjacent")))), G(V("item"), "/id")))), "path")
    basis = [G(V("camera"), "/" + name) for name in ("right", "up", "forward")]
    basis_valid = Both(*[Q("le", A("abs", A("sub", dot(vector, vector), C(1.0))), C(camera_tolerance)) for vector in basis],
        *[Q("le", A("abs", dot(basis[a], basis[b])), C(camera_tolerance)) for a, b in ((0, 1), (0, 2), (1, 2))])
    camera_valid=Both(basis_valid,
        Q("gt", G(V("camera"), "/near"), C(0.0)), Q("gt", G(V("camera"), "/far"), G(V("camera"), "/near")),
        Q("eq", G(V("camera"), "/frame"), G(V("native"), "/frame")), Q("eq", G(V("camera"), "/units"), G(V("native"), "/units")))
    occluders=Fold(Filter(V("faces"),G(V("item"),"/occludes")),C([]),
        Concat(V("acc"),call("clip-face",V("camera"),V("item"))))
    def prepare(body):
        return L([("camera",G(V("native"),"/camera"))],Require(camera_valid,L([("faces",faces)],body),
            "explicit-oriented-native-camera-and-depth-scope"))
    # A caller that already holds an exact material segment needs no
    # whole-scene edge enumeration, grouping or contour classification.
    functions[prefix+".prepare-occluders"]={"parameters":["native"],
        "body":prepare(R(camera=V("camera"),occluders=occluders))}
    functions[prefix+".prepare"]={"parameters":["native"],"body":prepare(
        L([("edges",edge_rows),("groups",{"op":"group","value":V("edges"),"key":G(V("item"),"/key")}),
           ("candidates",candidates),("segments",Filter(Map(Filter(V("candidates"),Both(Q("gt",Len(G(V("item"),"/classes")),C(0)),
                Call("style.matches",V("item"),C(rule)))),clip_segment,"segment"),G(V("item"),"/clip/valid"))),
           ("occluders",occluders)],R(camera=V("camera"),candidates=V("candidates"),segments=V("segments"),
                occluders=V("occluders"),edgeCount=Len(V("groups")))))}
    checks = L([("rayChecks", {"op": "geometry.ray-query", "triangles": Map(Filter(V("occluders"), G(V("item"), "/occludes")),
        R(id=G(V("item"), "/id"), vertices=G(V("item"), "/vertices"))), "rays": rays})],
        Require(Q("eq", Len(Filter(V("rayChecks"), Q("ne", V("item"), C(None)))), C(0)), V("rayChecks"),
            "independent-native-visibility-predicate-disagrees-with-owned-contour-interval"))
    functions[prefix + ".verify-paths"] = {"parameters": ["camera", "paths", "occluders"], "body": checks}
    finished = Merge(V("native"), R(paths=Concat(G(V("native"), "/paths", C([])), V("paths")),
        contourCandidates=G(V("prepared"), "/candidates"), styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])),
            List(R(rule=C(identity), kind=C("native-projective-contours"), camera=G(V("prepared"), "/camera"), edgeCount=G(V("prepared"), "/edgeCount"),
                visibleIntervals=Len(V("paths")), independentMidpointChecks=V("rayChecks"), retainedSourceTopology=C(True),
                occlusionBoundaryPolicy=C("closed-native-halfspaces-with-exact-midpoint-rays"))))))
    functions[prefix + ".finish"] = {"parameters": ["native", "prepared", "paths", "rayChecks"], "body": finished}
    return L([("prepared", call("prepare", V("native"))), ("camera", G(V("prepared"), "/camera")),
        ("occluders", G(V("prepared"), "/occluders")), ("segments", G(V("prepared"), "/segments")), ("paths", paths),
        ("rayChecks", call("verify-paths", V("camera"), V("paths"), V("occluders")))],
        call("finish", V("native"), V("prepared"), V("paths"), V("rayChecks")))


def curve_functions(functions):
    """Retained native arclength and actual linear/Hermite stroke controls."""
    define = lambda name, parameters, body: functions.update({"style." + name: {"parameters": parameters, "body": body}})
    length = Call("style.norm", Call("style.sub", V("point"), G(V("acc"), "/previous")))
    measure = Fold(V("points"), R(previous=C(None), lengths=C([]), total=C(0.0)), L([
        ("distance", T(Q("eq", G(V("acc"), "/previous"), C(None)), C(0.0), length)),
        ("total", A("add", G(V("acc"), "/total"), V("distance")))],
        R(previous=V("point"), lengths=Concat(G(V("acc"), "/lengths"), List(V("total"))), total=V("total"))), "point")
    define("measure", ["points"], Require(Q("ge", Len(V("points")), C(2)), measure, "native-curve-has-two-points"))
    interval = Fold(Range(C(1), Len(V("knots"))), C(1), T(Q("lt", At(At(V("knots"), Z("sub", V("item"), C(1))), C(0)), V("coordinate")), V("item"), V("acc")))
    t = V("t")
    t2, t3 = A("mul", t, t), A("mul", t, t, t)
    cubic = A("add",
        A("mul", A("add", A("mul", C(2.0), t3), A("mul", C(-3.0), t2), C(1.0)), At(V("a"), C(1))),
        A("mul", A("add", t3, A("mul", C(-2.0), t2), t), V("extent"), At(V("a"), C(2))),
        A("mul", A("add", A("mul", C(-2.0), t3), A("mul", C(3.0), t2)), At(V("b"), C(1))),
        A("mul", A("sub", t3, t2), V("extent"), At(V("b"), C(2))))
    interpolate = L([("index", interval), ("a", At(V("knots"), Z("sub", V("index"), C(1)))), ("b", At(V("knots"), V("index"))),
        ("extent", A("sub", At(V("b"), C(0)), At(V("a"), C(0)))), ("t", A("div", A("sub", V("coordinate"), At(V("a"), C(0))), V("extent")))],
        T(Q("eq", V("mode"), C("linear")), A("add", A("mul", A("sub", C(1.0), t), At(V("a"), C(1))), A("mul", t, At(V("b"), C(1)))),
            Require(Q("eq", V("mode"), C("hermite")), cubic, "actual-owned-stroke-spline-mode")))
    define("curve", ["knots", "coordinate", "mode"], T(Q("le", V("coordinate"), At(At(V("knots"), C(0)), C(0))), At(At(V("knots"), C(0)), C(1)),
        T(Q("ge", V("coordinate"), At(At(V("knots"), Z("sub", Len(V("knots")), C(1))), C(0))),
            At(At(V("knots"), Z("sub", Len(V("knots")), C(1))), C(1)), interpolate)))
    # Cumulative lengths are nondecreasing. Find the first segment whose
    # lower endpoint is not below the requested distance, then use its
    # predecessor. This keeps the earlier segment at an exact shared vertex.
    bounds = V("bounds")
    lower, upper = G(bounds, "/lower"), G(bounds, "/upper")
    middle = Z("add", lower, Z("div", Z("sub", upper, lower), C(2)))
    search = {"op": "iterate", "stateName": "bounds",
        "initial": R(lower=C(1), upper=Len(V("lengths"))),
        "condition": Q("lt", lower, upper), "maximum": Len(V("lengths")),
        "body": L([("middle", middle)], T(Q("lt", At(V("lengths"), Z("sub", V("middle"), C(1))), V("distance")),
            R(lower=Z("add", V("middle"), C(1)), upper=upper), R(lower=lower, upper=V("middle"))))}
    index = Z("sub", G(V("search"), "/state/lower"), C(1))
    point = L([("lengths", G(V("measure"), "/lengths")), ("search", search),
        ("index", Require(G(V("search"), "/complete"), T(Q("lt", index, C(1)), C(1), index),
            "complete-native-path-segment-search")),
        ("a", At(V("points"), Z("sub", V("index"), C(1)))), ("b", At(V("points"), V("index"))),
        ("lower", At(G(V("measure"), "/lengths"), Z("sub", V("index"), C(1)))), ("upper", At(G(V("measure"), "/lengths"), V("index"))),
        ("direction", Call("style.sub", V("b"), V("a"))), ("fraction", A("div", A("sub", V("distance"), V("lower")), A("sub", V("upper"), V("lower"))))],
        R(point=Call("style.add", V("a"), Call("style.scale", V("direction"), V("fraction"))),
            tangent=Call("style.unit", V("direction")), sourceSegment=Z("sub", V("index"), C(1)), fraction=V("fraction")))
    define("path-at", ["points", "measure", "coordinate"], L([("distance", A("mul", V("coordinate"), G(V("measure"), "/total")))],
        Require(Both(Q("ge", V("coordinate"), C(0.0)), Q("le", V("coordinate"), C(1.0))), point, "normalized-native-path-coordinate")))


def _validate_knots(knots, mode, field, *, nonnegative=True):
    if len(knots) < 2 or mode not in ("linear", "hermite") or any(len(knot) != (3 if mode == "hermite" else 2) for knot in knots):
        fail("invalid_style_curve", "Owned style curve lacks complete actual control values", field=field)
    for knot in knots:
        for value in knot:
            finite(value)
        if nonnegative and knot[1] < 0:
            fail("invalid_style_curve", "Actual width and scale factors cannot be negative", field=field)
    if any(right[0] <= left[0] for left, right in zip(knots, knots[1:])):
        fail("invalid_style_curve", "Actual style control coordinates must be strictly ordered", field=field)


def compile_stroke(rule, identity, functions):
    """Render actual resampled curve geometry, widths and explicit interruptions."""
    from .knowledge_style_curves import curve_sampling_policy, native_curve_functions
    curve_functions(functions)
    native_curve_functions(functions)
    sampling_policy = curve_sampling_policy(rule.get("curveSampling"))
    mode, knots = rule.get("widthInterpolation", "linear"), rule["widthKnots"]
    _validate_knots(knots, mode, "widthKnots")
    if knots[0][0] != 0 or knots[-1][0] != 1:
        fail("invalid_style_curve", "Width controls must cover the complete normalized native path")
    factors = rule.get("widthFactors", {})
    for factor, descriptor in factors.items():
        if factor not in ("depth", "scale", "curvature"):
            fail("unsupported_style_width", "A width conditioner lacks an actual native measurement", factor=factor)
        _validate_knots(descriptor["knots"], descriptor["interpolation"], factor)
    gaps = rule.get("interruptions", [])
    if any(not 0 <= finite(gap["start"]) < finite(gap["end"]) <= 1 for gap in gaps) or any(b["start"] < a["end"] for a, b in zip(gaps, gaps[1:])):
        fail("invalid_style_interruption", "Stroke interruption intervals must be ordered within the actual path")
    intervals, previous = [], 0.0
    for gap in gaps:
        if previous < gap["start"]:
            intervals.append([previous, gap["start"]])
        previous = gap["end"]
    if previous < 1:
        intervals.append([previous, 1.0])
    roughness = rule.get("roughness")
    if roughness:
        if not roughness["harmonics"] or roughness["phasePolicy"] not in ("fixed", "seeded"):
            fail("invalid_style_roughness", "Roughness needs its actual acquired native spectrum")
        for partial in roughness["harmonics"]:
            _positive(partial["cycles"], "roughness.cycles"); finite(partial["amplitude"]); finite(partial["phase"])
        _validate_knots(roughness["envelope"], roughness["interpolation"], "roughness.envelope")
        _positive(roughness["maximumSpacingPixels"], "roughness.maximumSpacingPixels")
    source_points = T(Both(G(V("path"), "/closed", C(False)), Q("ne", G(V("path"), "/points/0"),
        At(G(V("path"), "/points"), Z("sub", Len(G(V("path"), "/points")), C(1))))),
        Concat(G(V("path"), "/points"), List(G(V("path"), "/points/0"))), G(V("path"), "/points"))
    normalized = Map(G(V("measure"), "/lengths"), A("div", V("item"), G(V("measure"), "/total")))
    samples = Concat(normalized, C([point[0] for point in knots]), C([v for interval in intervals for v in interval]))
    if roughness:
        steps = G({"op": "rational", "value": A("ceil", A("div", G(V("measure"), "/total"), C(roughness["maximumSpacingPixels"])))}, "/numerator")
        samples = L([("steps", steps)], Concat(samples, Map(Range(C(0), Z("add", V("steps"), C(1))), A("div", V("item"), V("steps")))))
    samples = {"op": "sort", "order": "numeric", "value": {"op": "unique", "order": "numeric", "value": samples}}
    sample_native = Call("style.path-at", V("points"), V("measure"), V("coordinate"))
    width = Call("style.curve", C(knots), V("coordinate"), C(mode))
    measurements = {
        "depth": G(V("path"), "/normalizedDepth"),
        "scale": G(V("path"), "/projectedScale"),
        "curvature": Call("style.curve", G(V("path"), "/curvatureKnots"), V("coordinate"), G(V("path"), "/curvatureInterpolation")),
    }
    for name, descriptor in factors.items():
        width = A("mul", width, Call("style.curve", C(descriptor["knots"]), measurements[name], C(descriptor["interpolation"])))
    if rule.get("roleWidths"):
        width = A("mul", width, At(C(rule["roleWidths"]), G(V("path"), "/role")))
    displacement = C(0.0)
    if roughness:
        phase = C(0.0) if roughness["phasePolicy"] == "fixed" else Require(Q("ne", I("/seed"), C(None)),
            A("mul", C(math.tau), A("div", Call("drawIndex", C(2**53), R(seed=I("/seed"), rule=C(identity), path=G(V("path"), "/id")), C(0)), C(float(2**53)))), "recorded-style-episode-seed")
        displacement = A("mul", Call("style.curve", C(roughness["envelope"]), V("coordinate"), C(roughness["interpolation"])),
            _sum(Map(C(roughness["harmonics"]), A("mul", G(V("item"), "/amplitude"), A("sin", A("add", phase, G(V("item"), "/phase"),
                A("mul", C(math.tau), G(V("item"), "/cycles"), V("coordinate"))))))))
        # Protection is an exact coordinate relation, not JSON integer/float
        # identity. A native 0.0 is the same endpoint as an authored 0.
        endpoints = G(V("path"), "/protectedEndpoints", C([]))
        protected = Filter(endpoints, Both(Q("le", V("endpoint"), V("coordinate")),
            Q("ge", V("endpoint"), V("coordinate"))), "endpoint")
        displacement = T(Q("gt", Len(protected), C(0)), C(0.0), displacement)
    point = L([("sample", sample_native), ("displacement", displacement), ("width", width)], Require(Q("ge", V("width"), C(0.0)),
        R(point=Call("style.add", G(V("sample"), "/point"), Call("style.scale", List(A("neg", G(V("sample"), "/tangent/1")), G(V("sample"), "/tangent/0")), V("displacement"))),
            width=V("width"), coordinate=V("coordinate"), sourceSegment=G(V("sample"), "/sourceSegment"), fraction=G(V("sample"), "/fraction")),
        "owned-stroke-spline-cannot-create-negative-width"))
    emitted = Map(C(intervals), L([("coordinates", Filter(V("coordinates"), Both(Q("ge", V("item"), At(V("interval"), C(0))), Q("le", V("item"), At(V("interval"), C(1)))))),
        ("samples", Map(V("coordinates"), point, "coordinate"))], Merge(V("path"), R(
            id=R(source=G(V("path"), "/id"), style=C(identity), interval=V("interval")), points=Map(V("samples"), G(V("item"), "/point")),
            widths=Map(V("samples"), G(V("item"), "/width")), strokeColor=C(rule["color"]) if "color" in rule else G(V("path"), "/strokeColor"),
            closed=Both(G(V("path"), "/closed", C(False)), Q("eq", V("interval"), C([0.0, 1.0]))),
            styleRule=C(identity), sourceCorrespondence=R(path=G(V("path"), "/id"), samples=Map(V("samples"),
                R(coordinate=G(V("item"), "/coordinate"), segment=G(V("item"), "/sourceSegment"), fraction=G(V("item"), "/fraction"))))))), "interval")
    applicable = Both(Call("style.matches", V("path"), C(rule)), {"op": "not", "value": Q("in", G(V("path"), "/feature", C(None)), I("/protectedFeatures"))})
    one_path = L([("points", source_points), ("measure", Call("style.measure", V("points")))],
        Require(Both(Q("gt", G(V("measure"), "/total"), C(0.0)), Q("eq", Len(Filter(V("points"), Q("eq", Len(V("item")), C(2)))), Len(V("points")))),
            L([("coordinates", samples)], emitted), "nondegenerate-native-two-dimensional-stroke"))
    prepared = Fold(Call("style.curves.prepare", V("path"), C(sampling_policy)), C([]),
        Concat(V("parts"), L([("path", V("preparedPath"))], one_path)), "preparedPath", "parts")
    prefix = "style.stroke." + identity
    functions[prefix + ".one"] = {"parameters": ["path"], "body": T(applicable, prepared, List(V("path")))}
    constructed = Fold(G(V("native"), "/paths"), C([]), Concat(V("acc"), Call(prefix + ".one", V("path"))), "path")
    finished = Merge(V("native"), R(paths=V("paths"), styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])),
        List(R(rule=C(identity), kind=C("native-arclength-stroke"), sourcePaths=G(V("native"), "/paths"), intervals=C(intervals),
            widthControls=C(knots), widthConditioners=C(factors), roughness=C(roughness), nativeCurveProjection=C(sampling_policy), seed=I("/seed"))))))
    functions[prefix + ".finish"] = {"parameters": ["native", "paths"], "body": finished}
    return Call(prefix + ".finish", V("native"), constructed)


def compile_selection(rule, identity):
    """Apply actual curve rank, material thresholds and occupation constraints."""
    threshold = finite(rule["minimumSalience"])
    materials = rule.get("materialThresholds", {})
    for value in materials.values():
        finite(value)
    minimum = T(Q("in", G(V("path"), "/material", C(None)), C(list(materials))),
        At(C(materials), G(V("path"), "/material")), C(threshold))
    accepted = Both(Call("style.matches", V("path"), C(rule)), G(V("path"), "/visible"), Q("ge", G(V("path"), "/salience"), minimum),
        Either(C(not rule.get("classes")), Q("in", G(V("path"), "/class"), C(rule.get("classes", [])))))
    applicable = Call("style.matches", V("path"), C(rule))
    protected = Q("in", G(V("path"), "/feature", C(None)), I("/protectedFeatures"))
    selected = Filter(G(V("native"), "/paths"), Either(protected, {"op": "not", "value": applicable}, accepted), "path")
    occupation = rule.get("occupation")
    if occupation:
        if occupation["policy"] != "ranked-conservative-cells":
            fail("unsupported_style_occupation", "Actual native occupation selection must declare its implemented policy")
        cell = _positive(occupation["cellPixels"], "occupation.cellPixels")
        maximum = occupation["maximumPerCell"]
        if type(maximum) is not int or maximum <= 0:
            fail("invalid_style_occupation", "Actual cell occupation extent must be a positive integer")
        weights = rule["classWeights"]
        for value in weights.values():
            _positive(value, "classWeights", zero=True)
        bound = lambda axis, op: Fold(G(V("path"), "/points"), At(G(V("path"), "/points/0"), C(axis)), A(op, V("acc"), At(V("item"), C(axis))))
        integer = lambda value: G({"op": "rational", "value": value}, "/numerator")
        cells = L([("x0", integer(A("floor", A("div", bound(0, "min"), C(cell))))), ("x1", integer(A("floor", A("div", bound(0, "max"), C(cell))))),
            ("y0", integer(A("floor", A("div", bound(1, "min"), C(cell))))), ("y1", integer(A("floor", A("div", bound(1, "max"), C(cell)))))],
            Fold(Range(V("x0"), Z("add", V("x1"), C(1))), C([]), Concat(V("acc"),
                Map(Range(V("y0"), Z("add", V("y1"), C(1))), List(V("x"), V("item")))), "x"))
        ranked = {"op": "sort", "order": "numeric", "value": Map(selected,
            R(path=V("path"), cells=cells, protected=protected, applicable=applicable,
                priority=T(Either(protected, {"op": "not", "value": applicable}), C(0.0),
                    A("neg", A("mul", G(V("path"), "/salience"), At(C(weights), G(V("path"), "/class")))))), "path"),
            "key": G(V("item"), "/priority")}
        # Mandatory paths are admitted first. Their actual occupation remains
        # visible to every later optional curve; no invisible reserved grid is
        # substituted for the original drawing.
        ranked = L([("ranked", ranked)], Concat(Filter(V("ranked"), Either(G(V("item"), "/protected"), {"op": "not", "value": G(V("item"), "/applicable")})),
            Filter(V("ranked"), Both({"op": "not", "value": G(V("item"), "/protected")}, G(V("item"), "/applicable")))))
        capacity = Q("eq", Len(Filter(G(V("candidate"), "/cells"), Q("lt", Len(Filter(G(V("acc"), "/occupied"), Q("eq", V("item"), V("cell")))), C(maximum)), "cell")), Len(G(V("candidate"), "/cells")))
        selected = G(Fold(ranked, R(paths=C([]), occupied=C([])), T(Either(G(V("candidate"), "/protected"),
            {"op": "not", "value": G(V("candidate"), "/applicable")}, capacity),
            R(paths=Concat(G(V("acc"), "/paths"), List(G(V("candidate"), "/path"))), occupied=Concat(G(V("acc"), "/occupied"), G(V("candidate"), "/cells"))), V("acc")), "candidate"), "/paths")
    required = rule.get("requiredFeatures", [])
    return L([("selected", selected)], Require(Q("eq", Len(Filter(C(required),
        Q("gt", Len(Filter(V("selected"), Q("eq", G(V("path"), "/feature", C(None)), V("requiredFeature")), "path")), C(0)), "requiredFeature")), C(len(required))),
        Merge(V("native"), R(paths=V("selected"), styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])),
            List(R(rule=C(identity), kind=C("role-material-contour-selection"), sourcePaths=G(V("native"), "/paths"),
                retained=Map(V("selected"), G(V("item"), "/id")), occupation=C(occupation), requiredFeatures=C(required)))))),
        "ranked-style-selection-needs-further-search-to-preserve-required-features"))


def compile_simple_rule(rule, identity):
    applies = Both(Call("style.matches", V("item"), C(rule)),
        {"op": "not", "value": Q("in", G(V("item"), "/feature", C(None)), I("/protectedFeatures"))})
    if rule["kind"] == "morphology-affine":
        from .knowledge_style_curves import transform_commands
        matrix = rule["matrix"]
        if len(matrix) != 4 or any(len(row) != 4 for row in matrix) or matrix[3] != [0, 0, 0, 1]:
            fail("invalid_transform", "Style morphology requires an explicit affine native transform")
        coordinates = []
        for row in matrix[:3]:
            coordinates.append(A("add", C(finite(row[3])), *[A("mul", C(finite(row[d])),
                T(Q("lt", C(d), Len(V("point"))), At(V("point"), C(d)), C(0.0))) for d in range(3)]))
        transformed = Require(Both(Q("in", Len(V("point")), C([2, 3])),
            Either(Q("eq", Len(V("point")), C(3)), C(all(matrix[2][index] == 0 for index in (0, 1, 3))))),
            T(Q("eq", Len(V("point")), C(2)), List(*coordinates[:2]), List(*coordinates)), "actual-native-affine-point-dimension")
        fields = [T(Q("eq", G(V("item"), "/" + field, C(None)), C(None)), C({}),
            R(**{field: Map(G(V("item"), "/" + field), transformed, "point")})) for field in ("points", "polygon")]
        fields.append(T(Q("eq", G(V("item"), "/commands", C(None)), C(None)), C({}),
            R(commands=transform_commands(V("item"), lambda point, binding: L([("point", point)], transformed)))))
        mapped = Require(Either(*[Q("ne", G(V("item"), "/" + field, C(None)), C(None)) for field in ("points", "polygon", "commands")]),
            Merge(V("item"), *fields), "native-affine-morphology-needs-actual-curve-construction")
        return Merge(V("native"), R(paths=Map(G(V("native"), "/paths", C([])), T(applies, mapped, V("item"))),
            regions=Map(G(V("native"), "/regions", C([])), T(applies, mapped, V("item"))),
            styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])), List(R(rule=C(identity),
                kind=C("explicit-affine-path-transform"), sourcePaths=G(V("native"), "/paths", C([])), sourceRegions=G(V("native"), "/regions", C([])), matrix=C(matrix))))))
    if rule["kind"] == "palette-bands":
        bands = rule["bands"]
        if not bands or any(finite(a["upper"]) >= finite(b["upper"]) for a, b in zip(bands, bands[1:])):
            fail("invalid_palette", "Style palette bands must be ordered operational intervals")
        selected = C(bands[-1])
        for band in reversed(bands[:-1]):
            selected = T(Q("le", G(V("item"), "/illumination"), C(finite(band["upper"]))), C(band), selected)
        mapped = L([("band", selected)], Merge(V("item"), R(color=G(V("band"), "/color"), fill=G(V("band"), "/color"),
            paletteRole=G(V("band"), "/role"), styleRule=C(identity))))
        return Merge(V("native"), R(regions=Map(G(V("native"), "/regions"), T(applies, mapped, V("item"))),
            styleConstruction=Concat(G(V("native"), "/styleConstruction", C([])), List(R(rule=C(identity),
                kind=C("role-conditioned-palette-bands"), sourceRegions=G(V("native"), "/regions"), bands=C(bands))))))
    fail("unsupported_style_rule", "A style rule has no actual native construction program", rule=identity)


def compile_style_program(style, profile_id=None, operation_bindings=None, *, record_passes=False):
    """Compile complete owned rule execution with native identity preservation."""
    rules, bindings = keyed(style["rules"]), operation_bindings or {}
    functions = style_math()
    functions.update(protected_functions())
    state = R(native=I("/native"), passes=C([])) if record_passes else I("/native")
    for identity in dependency_order(rules):
        rule = rules[identity]
        if rule["kind"] == "morphology-cage":
            changed = compile_cage(rule, identity, functions)
        elif rule["kind"] == "contour-extraction":
            changed = compile_contours(rule, identity, functions)
        elif rule["kind"] == "stroke":
            changed = compile_stroke(rule, identity, functions)
        elif rule["kind"] == "contour-selection":
            changed = compile_selection(rule, identity)
        elif rule["kind"] == "topology-rewrite":
            changed = compile_topology(rule, identity, functions)
        elif rule["kind"] == "color-response":
            from .knowledge_style_response import compile_color_response
            changed = compile_color_response(rule, identity)
        elif rule["kind"] == "owned-learned":
            if rule["mechanism"] not in bindings:
                fail("unacquired_style_operator", "Learned Style operation needs its actual owned contract and mechanism", rule=identity)
            binding = bindings[rule["mechanism"]]
            inputs = {"native": V("native"), "protectedFeatures": I("/protectedFeatures")}
            if "seed" in binding["inputs"]:
                inputs["seed"] = I("/seed")
            if set(inputs) != set(binding["inputs"]) or "native" not in binding["outputs"]:
                fail("incompatible_style_operator", "A learned visual operator must expose the actual native and protected-feature boundary", rule=identity)
            changed = G({"op": "native.invoke", "request": R(operation=C(binding["operation"]), revision=C("self"), inputs=R(**inputs))}, "/result/native")
        else:
            changed = compile_simple_rule(rule, identity)
        applicable = deepcopy(rule.get("nativeApplicability", C(True)))
        changed = T(V("applicable"), changed, V("native"))
        before = Call("style.protected", V("native"), I("/protectedFeatures"), C([]))
        after = Call("style.protected", V("changed"), I("/protectedFeatures"), C([]))
        retained = Q("eq", Len(Filter(V("protectedBefore"), Q("in", V("item"), V("protectedAfter")))), Len(V("protectedBefore")))
        bindings_ = [("stage", state), ("native", G(V("stage"), "/native"))] if record_passes else [("native", state)]
        bindings_.extend([("protectedBefore", before), ("applicable", applicable), ("changed", changed), ("protectedAfter", after)])
        result = R(native=V("changed"), passes=Concat(G(V("stage"), "/passes"), List(R(rule=C(identity), kind=C(rule["kind"]),
            applied=V("applicable"), native=V("changed"), sourceDigest={"op": "digest", "domain": "actual-style-stage/v1", "value": V("native")},
            nativeDigest={"op": "digest", "domain": "actual-style-stage/v1", "value": V("changed")},
            protectedBefore=V("protectedBefore"), protectedAfter=V("protectedAfter"))))) if record_passes else V("changed")
        state = L(bindings_, Require(retained, result, "actual-protected-native-feature-survives-every-style-operator"))
    initial = Call("style.protected", I("/native"), I("/protectedFeatures"), C([]))
    reachable = Q("eq", Len(Filter(I("/protectedFeatures"), Q("gt", Len(Filter(V("protected"), Q("eq", G(V("record"), "/feature"), V("feature")), "record")), C(0)), "feature")), Len(I("/protectedFeatures")))
    result = L([("constructed", state)], R(native=G(V("constructed"), "/native"), passes=G(V("constructed"), "/passes"),
        protectedFeatures=I("/protectedFeatures"), receiverModified=C(False))) if record_passes else R(native=state, protectedFeatures=I("/protectedFeatures"), receiverModified=C(False))
    body = L([("protected", initial)], Require(reachable, result,
        "protected-features-must-be-actual-native-objects-or-anchors"))
    if profile_id is not None:
        body = L([("current", owned_profile_domain(profile_id, "style"))], Require(Q("eq", G(V("current"), "/rules"), C(rules)), body,
            "current-owned-style-rules-and-construction-closure"))
    return Program(body, functions)

