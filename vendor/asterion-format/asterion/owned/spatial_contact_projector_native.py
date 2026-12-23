"""Ordinary E04 contact admission through an exact leased affine projector.

This is a finite hard-attachment input route, not a substitute for collision,
constitutive constraints, continuous verification, or artistic observation.
Only the actual repositioned state enters E04's existing physical solver.
"""
from __future__ import annotations

from .construction_native import and_
from .d18_projector_native import OPERATION, candidate_definition
from .production_native import arithmetic, length, scoped_request
from .resolver import object_schema
from .resolver_native import (array, at, bind, branch, call, compare, concat, const, filter_, function,
                              get, map_, merge, record, require, var)


def projector_slot():
    return {"id": "affineProjectorSource", "label": "Owned affine attachment projector",
            "semanticRole": "asterion:creator/matrix", "requiresQuery": False,
            "multiple": False, "required": False, "requiredContract": candidate_definition(adaptive_schur=False)[1]}


LOOP_SEAM = "leased-projector-fixed-periodic-position"


def scope_schema(label, positive):
    schema = object_schema({"schema": {"const": "asterion.spatial-hard-affine-contact-projection/1"},
        "constraintIds": {"type": "array", "items": label, "minItems": 2, "maxItems": 2},
        "maximumCorrectionMetres": {**positive, "maximum": .1}})
    schema["properties"]["periodicSeam"] = {"const": LOOP_SEAM}
    return schema


def projection_functions(namespace):
    """Compile the selected original expression DAG into exact affine rows."""
    N = const(None)
    k = const
    eq = lambda a, b: compare("eq", a, b)
    ne = lambda a, b: compare("ne", a, b)
    le = lambda a, b: compare("le", a, b)
    lt = lambda a, b: compare("lt", a, b)
    idx = lambda row, j: at(row, k(j))
    dim = k([0, 1, 2])
    plus = lambda a, b: arithmetic("add", a, b)
    sub = lambda a, b: arithmetic("sub", a, b)
    mul = lambda a, b: arithmetic("mul", a, b)
    div = lambda a, b: arithmetic("div", a, b)
    magnitude = lambda a: arithmetic("abs", a)
    invoke = lambda name, *args: call("contact.projector." + name, *args)
    left, right = var("left"), var("right")
    zero = lambda value: le(magnitude(value), k(0))
    is_constant = lambda row: and_(zero(idx(row, 1)), zero(idx(row, 2)))
    combine = lambda name: map_(dim, "axis", arithmetic(name, at(left, var("axis")), at(right, var("axis"))))
    scale = lambda row, factor: map_(row, "coefficient", mul(var("coefficient"), factor))
    algebra = branch(eq(var("operator"), k("add")), combine("add"),
        branch(eq(var("operator"), k("sub")), combine("sub"),
            branch(eq(var("operator"), k("mul")),
                branch(is_constant(left), scale(right, idx(left, 0)),
                    branch(is_constant(right), scale(left, idx(right, 0)), N)), N)))
    refs = var("references")
    existing = var("rows")
    valid_index = lambda index: and_(compare("ge", index, k(0)), lt(index, length(existing)))
    both_valid = and_(valid_index(idx(refs, 0)), valid_index(idx(refs, 1)))
    binary = branch(eq(length(refs), k(2)), branch(both_valid, bind([
        ("left", at(existing, idx(refs, 0))), ("right", at(existing, idx(refs, 1))),
    ], branch(and_(ne(left, N), ne(right, N)), algebra, N)), N), N)
    unary = branch(eq(length(refs), k(1)), branch(valid_index(idx(refs, 0)), bind([
        ("first", at(existing, idx(refs, 0))),
    ], branch(ne(var("first"), N), scale(var("first"), k(-1)), N)), N), N)
    node = var("node")
    node_row = branch(eq(get(node, "/kind"), k("constant")), array(get(node, "/value"), k(0), k(0)),
        branch(eq(get(node, "/kind"), k("coordinate")), branch(eq(get(node, "/index"), k(0)), k([0, 1, 0]),
            branch(eq(get(node, "/index"), k(1)), k([0, 0, 1]), N)),
            branch(eq(get(node, "/kind"), k("operator")), bind([
                ("operator", get(node, "/operator")), ("references", get(node, "/arguments")),
            ], branch(eq(var("operator"), k("neg")), unary, binary)), N)))
    compiled = {"op": "fold", "value": get(var("motion"), "/nodes"), "initial": k([]), "itemName": "node",
        "body": concat(var("acc"), array(invoke("row", node, var("acc"))))}
    constraints = var("constraints")
    static_constraint = lambda row: and_(eq(get(row, "/kind"), k("equal")), zero(get(row, "/compliance")),
        eq(get(row, "/unit"), k("m")), eq(get(row, "/friction", None), N),
        eq(get(row, "/prescribedCompliance", None), N), zero(get(row, "/normalDampingNewtonSecondsPerMetre", 0)),
        compare("gt", get(row, "/continuousTolerance"), k(0)))
    valid_two = eq(length(filter_(constraints, "constraint", static_constraint(var("constraint")))), k(2))
    identifiers = map_(constraints, "constraint", get(var("constraint"), "/id"))
    metres = eq(length(filter_(get(var("motion"), "/bindings"), "binding", eq(get(var("binding"), "/unit"), k("m")))), k(2))
    vector = var("original")
    row_map = map_(constraints, "constraint", bind([
        ("root", get(var("constraint"), "/root")),
        ("row", at(require(and_(compare("ge", var("root"), k(0)), lt(var("root"), length(var("expressions")))),
            var("expressions"), "affine-projector-exact-original-root"), var("root"))),
    ], require(branch(ne(var("row"), N), {"op": "not", "value": is_constant(var("row"))}, k(False)),
               var("row"), "affine-projector-original-constraint-is-not-a-nontrivial-static-affine-row")))
    dot = lambda row, v: plus(mul(idx(row, 1), idx(v, 0)), mul(idx(row, 2), idx(v, 1)))
    inputs = record(matrix=map_(var("rows"), "row", array(idx(var("row"), 1), idx(var("row"), 2))),
        rightHand=map_(var("rows"), "row", sub(sub(k(0), idx(var("row"), 0)), dot(var("row"), vector))),
        weightMatrix=array(array(div(k(1), idx(var("inverse"), 0)), k(0)), array(k(0), div(k(1), idx(var("inverse"), 1)))))
    handle = var("source")
    request = {"op": "native.invoke", "request": scoped_request(handle, operation=k(OPERATION),
        inputs=inputs, expectedContract=k(candidate_definition(adaptive_schur=False)[1]["id"]))}
    chosen = var("projected")
    hard = lambda j: le(magnitude(plus(idx(idx(var("rows"), j), 0), dot(idx(var("rows"), j), chosen))),
        get(idx(constraints, j), "/continuousTolerance"))
    application = bind([
        ("scope", get(var("motion"), "/affineProjectorConstraints", None)),
        ("loop", get(var("motion"), "/periodic")),
        ("constraints", get(var("motion"), "/constraints")),
        ("inverse", get(var("motion"), "/inverseMass/diagonal", [])),
        ("admitted", require(and_(ne(var("scope"), N), ne(handle, N), ne(get(handle, "/namespace"), k(namespace)),
            eq(get(var("scope"), "/schema"), k("asterion.spatial-hard-affine-contact-projection/1")),
            branch(var("loop"), and_(eq(get(var("scope"), "/periodicSeam", None), k(LOOP_SEAM)),
                eq(length(filter_(get(var("motion"), "/steps"), "step",
                    ne(get(var("step"), "/discoverContactImpact", None), N))), k(0))),
                eq(get(var("scope"), "/periodicSeam", None), N)),
            eq(get(var("motion"), "/liquidChannel", None), N),
            eq(get(var("motion"), "/viscousMetric", None), N), eq(get(var("motion"), "/initialContactImpact", None), N),
            eq(get(var("motion"), "/fixed"), k([])), eq(length(get(var("motion"), "/bindings")), k(2)),
            metres, eq(length(constraints), k(2)), le(length(get(var("motion"), "/nodes")), k(256)), valid_two,
            branch(eq(length(constraints), k(2)), ne(idx(identifiers, 0), idx(identifiers, 1)), k(False)),
            eq(identifiers, get(var("scope"), "/constraintIds")),
            eq(length(var("inverse")), k(2)),
            eq(length(filter_(var("inverse"), "mass", and_(compare("ge", var("mass"), k(1e-8)),
                                                          le(var("mass"), k(1e8))))), k(2)),
            compare("gt", get(var("scope"), "/maximumCorrectionMetres"), k(0)),
            le(get(var("scope"), "/maximumCorrectionMetres"), k(.1))), k(True),
            "affine-projector-two-inertial-metre-axes-and-original-hard-bilateral-roots")),
        ("expressions", compiled),
        ("rows", row_map),
        ("original", get(var("motion"), "/initialCoordinates")),
        ("operator", request),
        ("delta", require(and_(eq(get(var("operator"), "/result/state"), k("solved")),
            eq(get(var("operator"), "/namespace"), get(handle, "/namespace")),
            eq(get(var("operator"), "/revision"), get(handle, "/revision")),
            eq(length(get(var("operator"), "/result/solution", [])), k(2))),
            get(var("operator"), "/result/solution"), "affine-projector-actual-leased-native-solution")),
        ("projected", array(plus(idx(vector, 0), idx(var("delta"), 0)), plus(idx(vector, 1), idx(var("delta"), 1)))),
        ("physical", require(and_(hard(0), hard(1),
            le(arithmetic("sqrt", plus(mul(idx(var("delta"), 0), idx(var("delta"), 0)),
                mul(idx(var("delta"), 1), idx(var("delta"), 1)))), get(var("scope"), "/maximumCorrectionMetres"))),
            chosen, "affine-projector-original-constraint-residual-and-placement-bound")),
    ], merge(var("motion"), record(initialCoordinates=var("physical"),
        fixed=branch(var("loop"), array(record(index=k(0), value=idx(var("physical"), 0)),
                                       record(index=k(1), value=idx(var("physical"), 1))), get(var("motion"), "/fixed")),
        actualAffineContactProjection=record(operation=k(OPERATION), namespace=get(var("operator"), "/namespace"),
             revision=get(var("operator"), "/revision"), mechanism=get(var("operator"), "/mechanism"),
             constraintIds=identifiers, original=vector, projected=var("physical"),
             periodicSeam=branch(var("loop"), k(LOOP_SEAM), N)))))
    original, solved = var("motion"), var("solution")
    projection = get(original, "/actualAffineContactProjection", None)
    projected = get(projection, "/projected")
    q0, q1 = var("q0"), var("q1")
    tolerance = k(1e-8)
    close_at = lambda q, i: le(magnitude(sub(idx(q, i), idx(projected, i))), tolerance)
    # These are phase gauges in the existing periodic solver, not a bypass of
    # its complete q/v replay. The authoritative native result must first
    # converge with no endpoint blending, then independently retain both
    # actual rendered-boundary positions tied to the leased solution.
    checked_seam = bind([
        ("q0", get(solved, "/initial/coordinates")), ("q1", get(solved, "/final/coordinates")),
        ("kept", require(and_(eq(get(solved, "/endpointBlending"), k(False)), eq(length(q0), k(2)), eq(length(q1), k(2)),
            close_at(q0, 0), close_at(q0, 1), close_at(q1, 0), close_at(q1, 1)), k(True),
            "actual-periodic-closure-retains-the-leased-projected-position")),
    ], merge(solved, record(actualAffineProjectorSeam=record(
        schema=k("asterion.spatial-leased-affine-loop-seam/1"), operation=get(projection, "/operation"),
        namespace=get(projection, "/namespace"), revision=get(projection, "/revision"), mechanism=get(projection, "/mechanism"),
        projected=projected, initial=q0, final=q1, initialVelocity=get(solved, "/initial/velocity"),
        finalVelocity=get(solved, "/final/velocity"), scaledClosureResidual=get(solved, "/scaledClosureResidual"),
        maximumPositionErrorMetres=tolerance, endpointBlending=k(False)))))
    return {"contact.projector.row": function(["node", "rows"], node_row),
            "contact.projector.admit": function(["motion", "source"], branch(
                and_(eq(get(original, "/affineProjectorConstraints", None), N), eq(handle, N)), original, application)),
            "contact.projector.verify-cycle": function(["motion", "solution"], branch(
                and_(eq(get(projection, "/periodicSeam", None), k(LOOP_SEAM)),
                     eq(get(solved, "/converged", False), k(True))), checked_seam, solved))}
