"""Owned native-buffer Character construction and intrinsic reconciliation.

These builders emit portable mathematical programs. Source bases, corrective
modes, control meanings, physical envelopes and their evidence belong to the
independent Character file. They do not infer missing anatomy or replace its
separate illustrations, voice, or acquired reconstruction intelligence.
"""
from __future__ import annotations

import math
from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    owned_profile_domain, finite, fail, keyed,
)


def native_mesh_functions(prefix="character.native"):
    """Retain topology and derive surface data from actual native vertices."""
    functions = {}
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    total = lambda values: G({"op": "numeric.sum", "values": values}, "/value")
    define("dot", ["a", "b"], Require(Q("eq", Len(V("a")), Len(V("b"))),
        total(Map(Range(C(0), Len(V("a"))), A("mul", At(V("a"), V("item")), At(V("b"), V("item"))))), "native-vector-extents"))
    define("sub", ["a", "b"], Require(Both(Q("eq", Len(V("a")), C(3)), Q("eq", Len(V("b")), C(3))),
        Map(C([0, 1, 2]), A("sub", At(V("a"), V("item")), At(V("b"), V("item")))), "native-spatial-vector-extents"))
    define("cross", ["a", "b"], List(*[A("sub", A("mul", At(V("a"), C(j)), At(V("b"), C(k))),
        A("mul", At(V("a"), C(k)), At(V("b"), C(j)))) for j, k in ((1, 2), (2, 0), (0, 1))]))
    define("norm", ["a"], A("sqrt", call("dot", V("a"), V("a"))))
    define("unit", ["a"], L([("length", call("norm", V("a")))],
        Require(Q("gt", V("length"), C(0.0)), Map(V("a"), A("div", V("item"), V("length"))), "nondegenerate-native-surface")))
    index = lambda value, extent: Both(Q("ge", value, C(0)), Q("lt", value, extent), Q("eq", Z("rem", value, C(1)), C(0)))
    topology = Both(Q("gt", Len(G(V("mesh"), "/vertices")), C(0)), Q("gt", Len(G(V("mesh"), "/faces")), C(0)),
        Q("eq", Len(Filter(G(V("mesh"), "/vertices"), Q("eq", Len(V("item")), C(3)))), Len(G(V("mesh"), "/vertices"))),
        Q("eq", Len(Filter(G(V("mesh"), "/faces"), Both(Q("eq", Len(V("face")), C(3)),
            Q("eq", Len({"op": "unique", "value": V("face")}), C(3)),
            Q("eq", Len(Filter(V("face"), index(V("item"), Len(G(V("mesh"), "/vertices"))))), C(3))), "face")), Len(G(V("mesh"), "/faces"))))
    face_vector = L([("a", At(G(V("mesh"), "/vertices"), At(V("face"), C(0)))),
        ("b", At(G(V("mesh"), "/vertices"), At(V("face"), C(1)))), ("c", At(G(V("mesh"), "/vertices"), At(V("face"), C(2))))],
        call("cross", call("sub", V("b"), V("a")), call("sub", V("c"), V("a"))))
    define("face-vectors", ["mesh"], Require(topology, Map(G(V("mesh"), "/faces"), face_vector, "face"), "actual-native-triangle-topology"))
    incidence = Map(Range(C(0), Len(G(V("mesh"), "/vertices"))), Filter(Range(C(0), Len(G(V("mesh"), "/faces"))),
        Q("in", V("vertexIndex"), At(G(V("mesh"), "/faces"), V("item")))), "vertexIndex")
    normal_components = Map(C([0, 1, 2]), total(Map(V("faces"), At(At(V("vectors"), V("item")), V("axis")))), "axis")
    normals = Map(V("incidence"), Require(Q("gt", Len(V("faces")), C(0)), call("unit", normal_components),
        "native-vertex-has-surface-incidence"), "faces")
    define("surface", ["mesh"], L([("vectors", call("face-vectors", V("mesh"))), ("incidence", incidence)],
        Merge(V("mesh"), R(vertexFaces=V("incidence"), faceNormals=Map(V("vectors"), call("unit", V("item"))),
            normals=normals, normalPolicy=C("derived-area-weighted-native-surface")))))
    vertex = Require(index(G(V("locator"), "/vertex"), Len(G(V("mesh"), "/vertices"))),
        At(G(V("mesh"), "/vertices"), G(V("locator"), "/vertex")), "actual-native-anchor-vertex")
    weighted_component = A("mul", At(V("weights"), V("corner")),
        At(At(G(V("mesh"), "/vertices"), At(At(G(V("mesh"), "/faces"), V("triangle")), V("corner"))), V("axis")))
    barycentric_position = Map(C([0, 1, 2]), total(Map(C([0, 1, 2]), weighted_component, "corner")), "axis")
    barycentric = L([("triangle", G(V("locator"), "/triangle")), ("weights", G(V("locator"), "/barycentric"))],
        Require(Both(index(V("triangle"), Len(G(V("mesh"), "/faces"))), Q("eq", Len(V("weights")), C(3)),
            Q("eq", Len(Filter(V("weights"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0))))), C(3)),
            Q("le", A("abs", A("sub", total(V("weights")), C(1.0))), V("tolerance"))),
            barycentric_position,
            "actual-native-barycentric-anchor"))
    define("anchor", ["mesh", "locator", "tolerance"], T(Q("eq", G(V("locator"), "/kind"), C("mesh-vertex")), vertex,
        Require(Q("eq", G(V("locator"), "/kind"), C("triangle-barycentric")), barycentric, "explicit-native-buffer-anchor-kind")))
    anchors = Map(Filter(G(V("character"), "/correspondences"), Q("eq", G(V("item"), "/representation"), V("representation"))),
        T(Q("in", G(V("edge"), "/locator/kind"), C(["mesh-vertex", "triangle-barycentric"])),
            R(feature=G(V("edge"), "/feature"), source=V("edge"), frame=G(V("mesh"), "/frame"),
                position=call("anchor", V("mesh"), G(V("edge"), "/locator"), V("tolerance")), state=C("computed-native-correspondence")),
            R(feature=G(V("edge"), "/feature"), source=V("edge"), state=C("retained-independent-nonpositional-correspondence"))), "edge")
    define("anchors", ["representation", "mesh", "character", "tolerance"], anchors)
    return functions


def intrinsic_functions(articulation, prefix="character.native"):
    """Compile each actual intrinsic rule over a native buffer representation."""
    functions = native_mesh_functions(prefix)
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    rows = []
    for identity, rule in sorted(keyed(articulation["rules"]).items()):
        if rule.get("encoding") != "native-buffer":
            continue
        if not rule.get("representation") or not rule.get("authority") or not rule.get("scope") or not rule.get("evidence"):
            fail("unscoped_native_intrinsic", "A native intrinsic rule needs its actual representation, authority, scope and evidence", rule=identity)
        kind = rule["kind"]
        if kind in ("vertex-distance", "feature-distance"):
            minimum, maximum = finite(rule["minimum"]), finite(rule["maximum"])
            if not 0 <= minimum <= maximum or not rule.get("frame") or not rule.get("units"):
                fail("invalid_intrinsic_distance", "A Character distance needs its actual ordered physical envelope", rule=identity)
            def locator(side):
                if kind == "vertex-distance":
                    return C(rule[side])
                return L([("matches", Filter(G(V("character"), "/correspondences"), Both(
                    Q("eq", G(V("item"), "/feature"), C(rule[side])), Q("eq", G(V("item"), "/representation"), V("representation")))))],
                    Require(Q("eq", Len(V("matches")), C(1)), G(At(V("matches"), C(0)), "/locator"), "unambiguous-intrinsic-feature-anchor"))
            points = [call("anchor", V("mesh"), locator(side), C(articulation["barycentricSumTolerance"])) for side in ("left", "right")]
            value = call("norm", call("sub", *points))
            predicate = Both(Q("ge", value, C(minimum)), Q("le", value, C(maximum)),
                Q("eq", G(V("mesh"), "/frame"), C(rule["frame"])), Q("eq", G(V("mesh"), "/units"), C(rule["units"])))
        elif kind == "triangle-orientation":
            minimum = finite(rule["minimumAreaRatio"])
            cosine = finite(rule["minimumNormalCosine"])
            if minimum <= 0 or not -1 <= cosine <= 1 or not rule.get("triangles"):
                fail("invalid_intrinsic_orientation", "Native orientation needs actual faces, positive area ratio and normal bound", rule=identity)
            value = Map(C(rule["triangles"]), L([
                ("old", At(call("face-vectors", V("source")), V("item"))), ("new", At(call("face-vectors", V("mesh")), V("item"))),
                ("oldLength", call("norm", V("old"))), ("newLength", call("norm", V("new")))],
                Require(Q("gt", V("oldLength"), C(0.0)), R(triangle=V("item"),
                    areaRatio=A("div", V("newLength"), V("oldLength")), normalCosine=T(Q("gt", V("newLength"), C(0.0)),
                        A("div", call("dot", V("old"), V("new")), A("mul", V("oldLength"), V("newLength"))), C(None))), "nondegenerate-intrinsic-reference-triangle")))
            predicate = L([("measures", value)], Q("eq", Len(Filter(V("measures"), Both(
                Q("ge", G(V("item"), "/areaRatio"), C(minimum)), Q("ne", G(V("item"), "/normalCosine"), C(None)),
                Q("ge", G(V("item"), "/normalCosine"), C(cosine))))), Len(V("measures"))))
        elif kind == "signed-volume-range":
            if len(rule["vertices"]) != 4 or len(set(rule["vertices"])) != 4 or any(type(index) is not int or index < 0 for index in rule["vertices"]):
                fail("invalid_intrinsic_volume", "An intrinsic tetrahedral cell needs four actual distinct native vertices", rule=identity)
            minimum, maximum = finite(rule["minimum"]), finite(rule["maximum"])
            if minimum > maximum or not rule.get("frame") or not rule.get("units"):
                fail("invalid_intrinsic_volume", "A signed volume needs its actual ordered frame and cubic-unit envelope", rule=identity)
            points = [At(G(V("mesh"), "/vertices"), C(index)) for index in rule["vertices"]]
            value = A("div", call("dot", call("sub", points[1], points[0]), call("cross", call("sub", points[2], points[0]), call("sub", points[3], points[0]))), C(6.0))
            predicate = Both(Q("ge", value, C(minimum)), Q("le", value, C(maximum)), Q("eq", G(V("mesh"), "/frame"), C(rule["frame"])))
        elif kind == "matrix-box":
            minimum, maximum = rule["minimum"], rule["maximum"]
            if any(len(matrix) != 4 or any(len(row) != 4 for row in matrix) for matrix in (minimum, maximum)) or any(
                    finite(minimum[i][j]) > finite(maximum[i][j]) for i in range(4) for j in range(4)):
                fail("invalid_native_joint_envelope", "An affine joint envelope needs two actual ordered 4 by 4 matrices", rule=identity)
            source = At(V("transforms"), C(rule["joint"]))
            value = G(source, "/matrix", source)
            predicate = Both(Q("eq", Len(value), C(4)), Q("eq", Len(Filter(value, Q("eq", Len(V("item")), C(4)))), C(4)),
                Q("eq", Len(Filter(C([0, 1, 2, 3]), Q("eq", Len(Filter(C([0, 1, 2, 3]), Both(
                    Q("ge", At(At(value, V("row")), V("column")), At(At(C(minimum), V("row")), V("column"))),
                    Q("le", At(At(value, V("row")), V("column")), At(At(C(maximum), V("row")), V("column")))), "column")), C(4)), "row")), C(4)))
        elif kind == "owned-predicate":
            predicate, value = deepcopy(rule["predicate"]), deepcopy(rule.get("observation", C(None)))
            if not isinstance(predicate, dict) or not predicate.get("op"):
                fail("unimplemented_native_intrinsic", "An unusual intrinsic law requires actual owned executable terms", rule=identity)
        else:
            fail("unimplemented_native_intrinsic", "A native-buffer intrinsic rule has no implemented owned operator", rule=identity, kind=kind)
        rows.append(T(Q("eq", V("representation"), C(rule["representation"])), R(id=C(identity), valid=predicate,
            observation=value, authority=C(rule["authority"]), scope=C(rule["scope"]), evidence=C(rule["evidence"])), C(None)))
    body = L([("rules", Filter(List(*rows), Q("ne", V("item"), C(None))))], R(
        valid=Q("eq", Len(Filter(V("rules"), {"op": "not", "value": G(V("item"), "/valid")})), C(0)),
        rules=V("rules"), scope=C("owned-native-buffer-intrinsic-obligations"), empiricalIdentityAccepted=C(False)))
    functions[prefix + ".verify"] = {"parameters": ["representation", "mesh", "source", "transforms", "character"], "body": body}
    return functions


def validate_shape_models(shape):
    """Validate the actual acquired basis; this is not evidence of its quality."""
    models = keyed(shape["models"])
    if not models or len({model.get("representation") for model in models.values()}) != len(models):
        fail("invalid_native_shape_scope", "Native shape models need distinct actual target representations")
    for identity, model in models.items():
        if not model.get("representation") or not model.get("baseObject") or not model.get("frame") or not model.get("units") or not model.get("evidence"):
            fail("unacquired_native_shape", "A native shape model needs actual owned base geometry, units, representation and evidence", model=identity)
        if model.get("normalPolicy") != "derived-area-weighted-native-surface" or finite(model["verificationTolerance"]) < 0:
            fail("invalid_native_shape_policy", "A native shape model needs its explicit derived normal law and physical verification tolerance", model=identity)
        controls = keyed(model["controls"])
        for control, declaration in controls.items():
            if not isinstance(declaration.get("path"), str) or not declaration["path"].startswith("/") or not declaration.get("units"):
                fail("unscoped_native_shape_control", "Every native shape control needs its actual semantic path and units", model=identity, control=control)
            low, reference, high = (finite(declaration[name]) for name in ("minimum", "reference", "maximum"))
            if not low <= reference <= high:
                fail("invalid_native_shape_control", "A shape reference must lie within its acquired control envelope", model=identity, control=control)
        modes = keyed(model["modes"])
        for mode, declaration in modes.items():
            if not declaration.get("powers") or not declaration.get("deltas") or not declaration.get("evidence"):
                fail("unacquired_native_shape_mode", "A shape mode requires actual corrective vectors and supporting evidence", model=identity, mode=mode)
            if any(name not in controls or type(power) is not int or power <= 0 for name, power in declaration["powers"].items()):
                fail("invalid_native_shape_mode", "A corrective mode must bind actual declared controls and positive integral powers", model=identity, mode=mode)
            if any(len(delta) != 3 or any(not math.isfinite(float(value)) for value in delta) for delta in declaration["deltas"]):
                fail("invalid_native_shape_mode", "Corrective displacements must be actual finite native spatial vectors", model=identity, mode=mode)
        if not modes:
            fail("unacquired_native_shape", "An editable shape model cannot be an empty declaration", model=identity)
    return models


def shape_functions(shape, articulation, prefix="character.shape"):
    models = validate_shape_models(shape)
    functions = intrinsic_functions(articulation)
    total = lambda values: G({"op": "numeric.sum", "values": values}, "/value")
    rows = {}
    for identity, model in sorted(models.items()):
        controls = keyed(model["controls"])
        parameters = R(**{name: Require(Both(Q("ge", G(V("knowledge"), declaration["path"]), C(declaration["minimum"])),
            Q("le", G(V("knowledge"), declaration["path"]), C(declaration["maximum"]))),
            A("sub", G(V("knowledge"), declaration["path"]), C(declaration["reference"])), "acquired-native-shape-control-envelope")
            for name, declaration in controls.items()})
        modes = keyed(model["modes"])
        coefficient = lambda mode: A("mul", *[A("pow", At(V("parameters"), C(control)), C(power)) for control, power in sorted(mode["powers"].items())])
        coefficients = R(**{name: coefficient(mode) for name, mode in sorted(modes.items())})
        vertex = Map(C([0, 1, 2]), total(Concat(List(At(V("baseVertex"), V("axis"))), List(*[
            A("mul", At(V("coefficients"), C(name)), At(At(C(mode["deltas"]), V("vertexIndex")), V("axis")))
            for name, mode in sorted(modes.items())]))), "axis")
        vertices = {**Map(G(V("base"), "/vertices"), vertex, "baseVertex"), "indexName": "vertexIndex"}
        guards = Both(Q("eq", G(V("base"), "/frame"), C(model["frame"])), Q("eq", G(V("base"), "/units"), C(model["units"])),
            Q("eq", G(V("base"), "/resource", C(None)), C(None)), *[
                Q("eq", Len(C(mode["deltas"])), Len(G(V("base"), "/vertices"))) for mode in modes.values()])
        body = Require(guards, L([("parameters", parameters), ("coefficients", coefficients),
            ("mesh", Call("character.native.surface", Merge(V("base"), R(vertices=vertices)))),
            ("verification", Call("character.native.verify", C(model["representation"]), V("mesh"), V("base"),
                G(V("base"), "/intrinsicReferenceTransforms", C({})), V("knowledge"))),
            ("anchors", Call("character.native.anchors", C(model["representation"]), V("mesh"), V("knowledge"), C(articulation["barycentricSumTolerance"])))],
            Require(G(V("verification"), "/valid"), R(mesh=Merge(V("mesh"), R(
                shapeConstruction=R(model=C(identity), base=C(model["baseObject"]), parameters=V("parameters"), coefficients=V("coefficients"),
                    evidence=C(model["evidence"]), originalTopologyRetained=C(True)), intrinsicVerification=V("verification"))),
                anchors=V("anchors"), coefficients=V("coefficients"), verification=V("verification")), "native-shape-intrinsic-envelope")),
            "actual-native-shape-base-and-corrective-extents")
        function = prefix + ".model." + identity
        functions[function] = {"parameters": ["base", "knowledge"], "body": body}
        rows[identity] = function
    return functions, rows


def compile_shape_reconstruction(namespace, shape, articulation):
    """Reconstruct all declared native buffers in a single reconciliation step."""
    functions, models = shape_functions(shape, articulation)
    rows = []
    witnesses = []
    for identity, model in sorted(validate_shape_models(shape).items()):
        def record(object_id):
            return L([("matches", Filter(I("/records"), Q("eq", G(V("item"), "/id"), C(object_id))))],
                Require(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), "exact-native-shape-reconciliation-input"))
        construction = Call(models[identity], G(record(model["baseObject"]), "/payload"), I("/candidate"))
        row = L([("target", record(model["representation"])), ("construction", construction)],
            Require(Q("eq", G(V("target"), "/authority"), C(namespace)), Merge(V("target"), R(payload=G(V("construction"), "/mesh"))),
                "independent-native-shape-write-authority"))
        rows.append(List(C(model["representation"]), row))
        witnesses.append(R(model=C(identity), representation=C(model["representation"]), base=C(model["baseObject"]),
            sourceEvidence=C(model["evidence"]), kind=C("owned-native-polynomial-corrective-reconstruction")))
    return Program(Require(Both(Q("eq", G(I("/candidate"), "/nativeShape"), C(shape)),
        Q("eq", G(I("/candidate"), "/articulation"), C(articulation))),
        R(knowledge=I("/candidate"), records=R(objects=Obj(List(*rows)), assertions=C({}), relations=C({}), mechanisms=C({})),
            chunks=C([]), witnesses=List(*witnesses), uncertainty=C([])), "current-owned-native-shape-source"), functions)


def compile_shape_verification(namespace, shape, articulation):
    """Check actual reconstructed records independently against the owned basis.

    The check has its own vertex-wise source equation, verifies retained fields,
    topology, derived normals and intrinsic envelopes, and addresses only this
    declared native-buffer scope. Whole-file/independent-artwork verification
    still belongs to the mandatory separately owned Knowledge validator.
    """
    functions = intrinsic_functions(articulation)
    total = lambda values: G({"op": "numeric.sum", "values": values}, "/value")
    def record(snapshot, identity):
        values = G(snapshot, "/objects", C({}))
        values = T(G({"op": "match", "value": values, "pattern": {"$var": "objects", "$type": "array"}}, "/matched"), values,
            Map(Entries(values), At(V("item"), C(1))))
        query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(identity), limit=C(1))}
        return L([("matches", Filter(values, Q("eq", G(V("item"), "/id"), C(identity)))),
            ("matches", T(Q("eq", Len(V("matches")), C(0)), G(query, "/records"), V("matches")))],
            Require(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), "actual-staged-native-shape-record"))
    checks = []
    derived = ["vertices", "normals", "faceNormals", "vertexFaces", "normalPolicy", "shapeConstruction", "intrinsicVerification"]
    for identity, model in sorted(validate_shape_models(shape).items()):
        controls, modes = keyed(model["controls"]), keyed(model["modes"])
        coefficients = {name: A("mul", *[A("pow", A("sub", G(I("/knowledge"), controls[control]["path"]), C(controls[control]["reference"])), C(power))
            for control, power in sorted(mode["powers"].items())]) for name, mode in modes.items()}
        target_component = At(At(G(V("mesh"), "/vertices"), V("vertexIndex")), V("axis"))
        expected = total(Concat(List(At(At(G(V("base"), "/vertices"), V("vertexIndex")), V("axis"))), List(*[
            A("mul", coefficients[name], At(At(C(mode["deltas"]), V("vertexIndex")), V("axis"))) for name, mode in modes.items()])))
        equations = Q("eq", Len(Filter(Range(C(0), Len(G(V("base"), "/vertices"))),
            Q("eq", Len(Filter(C([0, 1, 2]), Q("le", A("abs", A("sub", target_component, expected)), C(model["verificationTolerance"])), "axis")), C(3)),
            "vertexIndex")), Len(G(V("base"), "/vertices")))
        preserved = Q("eq", Obj(Filter(Entries(V("mesh")), {"op": "not", "value": Q("in", At(V("item"), C(0)), C(derived))})),
            Obj(Filter(Entries(V("base")), {"op": "not", "value": Q("in", At(V("item"), C(0)), C(derived))})))
        controls_valid = Both(*[Both(Q("ge", G(I("/knowledge"), declaration["path"]), C(declaration["minimum"])),
            Q("le", G(I("/knowledge"), declaration["path"]), C(declaration["maximum"]))) for declaration in controls.values()])
        check = L([("baseRecord", record(I("/before"), model["baseObject"])), ("stagedBase", record(I("/candidate"), model["baseObject"])),
            ("target", record(I("/candidate"), model["representation"])),
            ("base", G(V("baseRecord"), "/payload")), ("mesh", G(V("target"), "/payload")),
            ("surface", Call("character.native.surface", V("mesh"))),
            ("intrinsic", Call("character.native.verify", C(model["representation"]), V("mesh"), V("base"), G(V("base"), "/intrinsicReferenceTransforms", C({})), I("/knowledge")))],
            R(model=C(identity), valid=Both(Q("eq", G(V("baseRecord"), "/authority"), C(namespace)),
                Q("eq", V("stagedBase"), V("baseRecord")),
                Q("eq", G(V("target"), "/authority"), C(namespace)), Q("eq", Len(G(V("base"), "/vertices")), Len(G(V("mesh"), "/vertices"))),
                controls_valid, equations, preserved, G(V("intrinsic"), "/valid"),
                *[Q("eq", G(V("mesh"), "/" + field), G(V("surface"), "/" + field)) for field in ("normals", "faceNormals", "vertexFaces", "normalPolicy")]),
                intrinsic=V("intrinsic"), scope=C("declared-native-buffer-reconstruction")))
        checks.append(check)
    return Program(Require(Both(Q("eq", G(I("/knowledge"), "/nativeShape"), C(shape)), Q("eq", G(I("/knowledge"), "/articulation"), C(articulation))),
        L([("checks", List(*checks))], R(complete=C(True), valid=Q("eq", Len(Filter(V("checks"), {"op": "not", "value": G(V("item"), "/valid")})), C(0)),
            checks=V("checks"), scope=C("declared-native-buffer-reconstruction"), empiricalIdentityAccepted=C(False))),
        "current-native-shape-verifier-source"), functions)
