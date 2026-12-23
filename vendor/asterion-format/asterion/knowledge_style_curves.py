"""Portable native Bézier construction retained behind derived stroke samples."""
from __future__ import annotations

from .knowledge_providers import (
    C, V, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, finite, fail,
)


def curve_sampling_policy(value):
    if value is None:
        return None
    for field in ("positionTolerance", "arcLengthTolerancePerCurve"):
        if finite(value[field]) <= 0:
            fail("invalid_style_curve_policy", "A native curve projection requires explicit positive positional and arclength error bounds", field=field)
    for field in ("maximumSubdivisions", "maximumDepth"):
        if type(value[field]) is not int or value[field] <= 0:
            fail("invalid_style_curve_policy", "Native curve projection needs actual positive work and subdivision bounds", field=field)
    return value


def command_coordinate_fields(command):
    """The actual editable coordinates of one retained native curve command."""
    return T(Q("in", G(command, "/op"), C(["move", "M", "line", "L"])), C(["point"]),
        T(Q("in", G(command, "/op"), C(["quadratic", "Q"])), C(["control", "point"]),
        T(Q("in", G(command, "/op"), C(["cubic", "C"])), C(["control1", "control2", "point"]),
        Require(Q("in", G(command, "/op"), C(["close", "Z"])), C([]), "actual-native-curve-command-coordinate-schema"))))


def transform_commands(path, transform, *, bindings=False):
    """Apply an owned point law to every actual Bézier control, without fitting.

    ``transform`` receives expressions for the native point and its authored
    cage binding. Affine maps ignore the second argument. A cage map requires
    one explicit binding per coordinate, including off-curve controls.
    """
    fields = command_coordinate_fields(V("command"))
    mapped_fields = Obj(Map(fields, List(V("field"), transform(At(V("command"), V("field")),
        At(V("commandBinding"), V("field")) if bindings else C(None))), "field"))
    transformed = Merge(V("command"), mapped_fields)
    if bindings:
        transformed = L([("commandBinding", At(G(path, "/commandBindings"), V("commandIndex")))],
            Require(Q("eq", {"op": "sort", "value": {"op": "keys", "value": V("commandBinding")}},
                {"op": "sort", "value": fields}), transformed, "every-native-Bezier-control-retains-its-actual-cage-binding"))
    output = Map(Range(C(0), Len(G(path, "/commands"))),
        L([("command", At(G(path, "/commands"), V("commandIndex")))], transformed), "commandIndex")
    if bindings:
        output = Require(Q("eq", Len(G(path, "/commands")), Len(G(path, "/commandBindings"))), output,
            "native-curve-commands-and-cage-bindings-have-the-same-extent")
    return output


def path_cage_bindings(path):
    """Collect only actual point/control bindings, checking every source extent."""
    curves = Fold(Range(C(0), Len(G(path, "/commands"))), C([]), L([
        ("command", At(G(path, "/commands"), V("commandIndex"))),
        ("commandBinding", At(G(path, "/commandBindings"), V("commandIndex")))],
        Require(Q("eq", {"op": "sort", "value": {"op": "keys", "value": V("commandBinding")}},
            {"op": "sort", "value": command_coordinate_fields(V("command"))}),
            Concat(V("acc"), Map(command_coordinate_fields(V("command")), At(V("commandBinding"), V("field")), "field")),
            "protected-native-Bezier-controls-have-complete-authored-bindings")), "commandIndex")
    curves = T(Q("eq", G(path, "/commands", C(None)), C(None)), C([]),
        Require(Q("eq", Len(G(path, "/commands")), Len(G(path, "/commandBindings"))), curves,
            "protected-curve-binding-extent"))
    values = []
    for field, binding in (("points", "pointBindings"), ("polygon", "polygonBindings")):
        values.append(T(Q("eq", G(path, "/" + field, C(None)), C(None)), C([]),
            Require(Q("eq", Len(G(path, "/" + field)), Len(G(path, "/" + binding))),
                G(path, "/" + binding), "protected-native-point-binding-extent")))
    return Concat(*values, curves)


def native_curve_functions(functions, prefix="style.curves"):
    """Emit bounded de Casteljau projection with complete source correspondence.

    Every accepted leaf retains its original control polygon and actual source
    parameter interval. The acquired numerical policy evaluates convex-hull
    deviation and control-polygon/chord arclength in strict binary64 arithmetic;
    the complete native curve remains authoritative over its raster projection.
    """
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    points = V("points")
    midpoint = Map(Range(C(0), Z("sub", Len(G(V("state"), "/row")), C(1))),
        Call("style.scale", Call("style.add", At(G(V("state"), "/row"), V("item")), At(G(V("state"), "/row"), Z("add", V("item"), C(1)))), C(0.5)))
    split = Fold(Range(C(1), Len(points)), R(row=points, left=List(At(points, C(0))), right=List(At(points, Z("sub", Len(points), C(1))))),
        L([("row", midpoint)], R(row=V("row"), left=Concat(G(V("state"), "/left"), List(At(V("row"), C(0)))),
            right=Concat(List(At(V("row"), Z("sub", Len(V("row")), C(1)))), G(V("state"), "/right")))), "depth", "state")
    define("split", ["points"], Require(Both(Q("in", Len(points), C([2, 3, 4])),
        Q("eq", Len(Filter(points, Q("eq", Len(V("item")), C(2)))), Len(points))), split, "actual-native-Bezier-controls"))
    lower = Call("style.norm", Call("style.sub", At(points, Z("sub", Len(points), C(1))), At(points, C(0))))
    upper = G({"op": "numeric.sum", "values": Map(Range(C(1), Len(points)), Call("style.norm", Call("style.sub", At(points, V("item")), At(points, Z("sub", V("item"), C(1))))))}, "/value")
    deviation = Fold(points, C(0.0), L([("delta", Call("style.sub", V("point"), V("start"))),
        ("parameter", T(Q("gt", V("lengthSquared"), C(0.0)), A("min", C(1.0), A("max", C(0.0),
            A("div", Call("style.dot", V("delta"), V("direction")), V("lengthSquared")))), C(0.0))),
        ("distance", Call("style.norm", Call("style.sub", V("delta"), Call("style.scale", V("direction"), V("parameter")))))],
        A("max", V("acc"), V("distance"))), "point")
    define("bounds", ["points"], L([("start", At(points, C(0))), ("direction", Call("style.sub", At(points, Z("sub", Len(points), C(1))), V("start"))),
        ("lengthSquared", Call("style.dot", V("direction"), V("direction"))), ("lower", lower), ("upper", upper)],
        R(lower=V("lower"), upper=V("upper"), maximumDeviation=deviation)))
    current = At(G(V("state"), "/pending"), C(0))
    tail = Map(Range(C(1), Len(G(V("state"), "/pending"))), At(G(V("state"), "/pending"), V("item")))
    admissible = Both(Q("le", G(V("bounds"), "/maximumDeviation"), G(V("policy"), "/positionTolerance")),
        Q("le", A("sub", G(V("bounds"), "/upper"), G(V("bounds"), "/lower")),
            A("mul", G(V("policy"), "/arcLengthTolerancePerCurve"), A("sub", G(V("piece"), "/maximum"), G(V("piece"), "/minimum")))))
    accepted = R(pending=V("tail"), leaves=Concat(G(V("state"), "/leaves"), List(Merge(V("piece"), R(bounds=V("bounds"))))))
    subdivided = L([("split", call("split", G(V("piece"), "/controls"))),
        ("middle", A("mul", C(0.5), A("add", G(V("piece"), "/minimum"), G(V("piece"), "/maximum"))))],
        Require(Both(Q("lt", G(V("piece"), "/depth"), G(V("policy"), "/maximumDepth")),
            Q("gt", V("middle"), G(V("piece"), "/minimum")), Q("lt", V("middle"), G(V("piece"), "/maximum"))),
            R(pending=Concat(List(R(controls=G(V("split"), "/left"), minimum=G(V("piece"), "/minimum"), maximum=V("middle"), depth=Z("add", G(V("piece"), "/depth"), C(1))),
                R(controls=G(V("split"), "/right"), minimum=V("middle"), maximum=G(V("piece"), "/maximum"), depth=Z("add", G(V("piece"), "/depth"), C(1)))), V("tail")),
                leaves=G(V("state"), "/leaves")), "native-curve-projection-needs-a-larger-explicit-subdivision-domain"))
    iteration = L([("piece", current), ("tail", tail), ("bounds", call("bounds", G(V("piece"), "/controls")))], T(admissible, accepted, subdivided))
    initial = R(pending=List(R(controls=G(V("curve"), "/controls"), minimum=C(0.0), maximum=C(1.0), depth=C(0))), leaves=C([]))
    loop = {"op": "iterate", "initial": initial, "condition": Q("gt", Len(G(V("state"), "/pending")), C(0)),
        "body": iteration, "maximum": G(V("policy"), "/maximumSubdivisions"), "stateName": "state", "indexName": "subdivision"}
    controls_valid = Both(Q("in", Len(G(V("curve"), "/controls")), C([2, 3, 4])),
        Q("eq", Len(Filter(G(V("curve"), "/controls"), Q("eq", Len(V("item")), C(2)))), Len(G(V("curve"), "/controls"))))
    define("project", ["curve", "policy"], Require(Both(Q("ne", V("policy"), C(None)), controls_valid), L([("loop", loop)],
        Require(G(V("loop"), "/complete"), R(source=V("curve"), leaves=G(V("loop"), "/state/leaves"), steps=G(V("loop"), "/iterations"),
            numericPolicy=C("strict-reference-v1"), intervalCertified=C(False), originalCurveAuthority=C(True),
            lowerLength=G({"op": "numeric.sum", "values": Map(G(V("loop"), "/state/leaves"), G(V("item"), "/bounds/lower"))}, "/value"),
            upperLength=G({"op": "numeric.sum", "values": Map(G(V("loop"), "/state/leaves"), G(V("item"), "/bounds/upper"))}, "/value")),
            "native-Bezier-projection-has-unfinished-subdivision")), "native-curves-require-actual-controls-and-their-projection-policy"))
    _command_functions(functions, prefix)


def _command_functions(functions, prefix):
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    append_open = T(Q("gt", Len(G(V("state"), "/curves")), C(0)),
        Concat(G(V("state"), "/paths"), List(R(curves=G(V("state"), "/curves"), closed=C(False)))), G(V("state"), "/paths"))
    move = R(paths=append_open, curves=C([]), start=G(V("command"), "/point"), current=G(V("command"), "/point"))
    controls = T(Q("in", G(V("command"), "/op"), C(["line", "L"])), List(G(V("state"), "/current"), G(V("command"), "/point")),
        T(Q("in", G(V("command"), "/op"), C(["quadratic", "Q"])), List(G(V("state"), "/current"), G(V("command"), "/control"), G(V("command"), "/point")),
        Require(Q("in", G(V("command"), "/op"), C(["cubic", "C"])),
            List(G(V("state"), "/current"), G(V("command"), "/control1"), G(V("command"), "/control2"), G(V("command"), "/point")), "implemented-native-curve-command")))
    append_curve = Require(Q("ne", G(V("state"), "/current"), C(None)), Merge(V("state"), R(current=G(V("command"), "/point"),
        curves=Concat(G(V("state"), "/curves"), List(R(command=V("commandIndex"), controls=controls))))), "native-curve-needs-an-actual-move-origin")
    close_curves = T(Q("eq", G(V("state"), "/current"), G(V("state"), "/start")), G(V("state"), "/curves"),
        Concat(G(V("state"), "/curves"), List(R(command=V("commandIndex"), controls=List(G(V("state"), "/current"), G(V("state"), "/start"))))))
    close = Require(Q("ne", G(V("state"), "/start"), C(None)), L([("curves", close_curves)],
        R(paths=T(Q("gt", Len(V("curves")), C(0)), Concat(G(V("state"), "/paths"), List(R(curves=V("curves"), closed=C(True)))), G(V("state"), "/paths")),
            curves=C([]), start=G(V("state"), "/start"), current=G(V("state"), "/start"))), "native-close-needs-its-actual-subpath-origin")
    command_step = T(Q("in", G(V("command"), "/op"), C(["move", "M"])), move,
        T(Q("in", G(V("command"), "/op"), C(["close", "Z"])), close, append_curve))
    command_fold = {**Fold(G(V("path"), "/commands"), R(paths=C([]), curves=C([]), start=C(None), current=C(None)), command_step, "command", "state"),
        "indexName": "commandIndex"}
    parsed = L([("state", command_fold)], append_open)
    define("commands", ["path"], parsed)
    projection = Map(G(V("subpath"), "/curves"), call("project", V("item"), V("policy")))
    samples = Fold(V("projected"), C([]), L([("source", G(V("projection"), "/source"))],
        Concat(V("samples"), Fold(G(V("projection"), "/leaves"), C([]), Concat(V("acc"),
            T(Both(Q("eq", Len(V("samples")), C(0)), Q("eq", Len(V("acc")), C(0))),
                List(R(point=At(G(V("leaf"), "/controls"), C(0)), command=G(V("source"), "/command"), parameter=G(V("leaf"), "/minimum"))), C([])),
            List(R(point=At(G(V("leaf"), "/controls"), Z("sub", Len(G(V("leaf"), "/controls")), C(1))),
                command=G(V("source"), "/command"), parameter=G(V("leaf"), "/maximum")))), "leaf"))), "projection", "samples")
    clean = Fold(V("samples"), C([]), T(Either(Q("eq", Len(V("acc")), C(0)),
        Q("ne", G(At(V("acc"), Z("sub", Len(V("acc")), C(1))), "/point"), G(V("sample"), "/point"))),
        Concat(V("acc"), List(V("sample"))), V("acc")), "sample")
    base = Obj(Filter(Entries(V("path")), {"op": "not", "value": Q("in", At(V("item"), C(0)),
        C(["commands", "d", "polygon", "points", "widths", "closed"]))}))
    prepared = L([("projected", projection), ("samples", samples), ("samples", clean)], Merge(base,
        R(id=R(source=G(V("path"), "/id"), subpath=V("subpathIndex")), points=Map(V("samples"), G(V("item"), "/point")),
            closed=G(V("subpath"), "/closed"), curveSource=R(path=G(V("path"), "/id"), subpath=V("subpathIndex"), samples=V("samples"),
                projection=V("projected"), fidelityPolicy=V("policy"), originalCommandsRetained=C(True)),
            protectedEndpoints=T(Q("ne", G(V("path"), "/protectedEndpointsBySubpath", C(None)), C(None)),
                Require(Q("eq", Len(G(V("path"), "/protectedEndpointsBySubpath")), Len(V("subpaths"))),
                    At(G(V("path"), "/protectedEndpointsBySubpath"), V("subpathIndex")), "protected-native-subpath-endpoint-extent"),
                Require(Either(Q("eq", Len(V("subpaths")), C(1)), Q("eq", Len(G(V("path"), "/protectedEndpoints", C([]))), C(0))),
                    G(V("path"), "/protectedEndpoints", C([])), "multiple-native-subpaths-need-explicit-protected-endpoint-correspondence")))))
    commands = L([("subpaths", call("commands", V("path")))], Require(Q("gt", Len(V("subpaths")), C(0)),
        {**Map(V("subpaths"), prepared, "subpath"), "indexName": "subpathIndex"}, "actual-nonempty-native-curve-construction"))
    points = G(V("path"), "/points", G(V("path"), "/polygon", C(None)))
    original_samples = {**Map(points, R(point=V("item"), originalPoint=V("pointIndex"))), "indexName": "pointIndex"}
    native_polyline = Merge(base, R(points=Map(V("samples"), G(V("item"), "/point")), closed=G(V("path"), "/closed", C(False)),
        curveSource=R(path=G(V("path"), "/id"), samples=V("samples"), projection=C("exact-polyline-with-zero-extent-segments-retained-in-source"))))
    polyline = Require(Q("ne", points, C(None)), L([("samples", original_samples), ("samples", clean)], List(native_polyline)),
        "native-stroke-requires-actual-points-or-Bezier-commands")
    define("prepare", ["path", "policy"], T(Q("ne", G(V("path"), "/commands", C(None)), C(None)), commands, polyline))
