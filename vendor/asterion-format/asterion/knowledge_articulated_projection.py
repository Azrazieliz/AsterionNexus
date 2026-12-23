"""Owned articulated perspective inference over retained Character geometry.

The emitted program owns joint parameterization, semantic correspondence,
bounded deterministic search, visibility interpretation and independent image
evaluation. The native camera and triangle primitives supply only numerical
operations. No fitted pose, missing observation or camera becomes canonical.
Fitting observations alone choose every pose/camera; held-out coordinates are
read only after that choice is frozen. The affine/direct-2D path remains separate.
"""
from __future__ import annotations

import math
from copy import deepcopy

from .owned.contracts import OwnedFault
from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    owned_profile_domain, keyed,
)
from .knowledge_geometry import character_pose_functions
from .knowledge_character import intrinsic_functions


MODEL = "perspective-articulated-image/1"
COUNTS = {"minimum_fit_anchors": 6, "minimum_heldout_anchors": 1, "holdout_stride": 2,
          "maximum_anchors": 7, "maximum_source_vertices": 3, "maximum_source_triangles": 1,
          "maximum_parameters": 1, "maximum_starts": 1, "maximum_sweeps": 1}
POSITIVE = ("maximum_fit_rms_sigma", "maximum_heldout_rms_sigma", "initial_step_fraction",
            "minimum_step_fraction", "step_reduction", "minimum_improvement", "huber_sigma",
            "self_occlusion_penalty", "minimum_camera_determinant", "ray_endpoint_fraction",
            "ambiguity_loss_tolerance", "minimum_solution_separation_fraction")
UNIT = ("initial_step_fraction", "minimum_step_fraction", "step_reduction",
        "minimum_camera_determinant", "ray_endpoint_fraction", "minimum_solution_separation_fraction")
CAMERA_COUNTS = {"minimumFitAnchors": 6, "eigenSweeps": 1, "iterations": 1}
CAMERA_POSITIVE = ("minimumDepth", "eigenTolerance", "rankTolerance", "huberSigma")


def validate_policy(value):
    if not isinstance(value, dict) or value.get("model") != MODEL or value.get("independent") is not True or not value.get("revision") or not value.get("evidence"):
        raise OwnedFault("invalid_calibration", "Articulated image inference needs its actual independent calibration revision/evidence")
    for field, minimum in COUNTS.items():
        if type(value.get(field)) is not int or value[field] < minimum:
            raise OwnedFault("invalid_calibration", "Articulated image search needs an exact positive bound", field=field)
    for field in POSITIVE:
        number = value.get(field)
        if type(number) not in (int, float) or not math.isfinite(number) or number <= 0 or (field in UNIT and number >= 1):
            raise OwnedFault("invalid_calibration", "Articulated image inference numerical domain", field=field)
    camera = value.get("camera")
    if not isinstance(camera, dict):
        raise OwnedFault("invalid_calibration", "Articulated inference requires its bounded camera estimator")
    for field, minimum in CAMERA_COUNTS.items():
        if type(camera.get(field)) is not int or camera[field] < minimum:
            raise OwnedFault("invalid_calibration", "Camera estimator needs an exact bound", field=field)
    for field in CAMERA_POSITIVE:
        number = camera.get(field)
        if type(number) not in (int, float) or not math.isfinite(number) or number <= 0 or (field in ("eigenTolerance", "rankTolerance") and number >= 1):
            raise OwnedFault("invalid_calibration", "Camera estimator numerical domain", field=field)
    if value["minimum_step_fraction"] >= value["initial_step_fraction"] or value["ray_endpoint_fraction"] >= .5 or camera["minimumFitAnchors"] != value["minimum_fit_anchors"]:
        raise OwnedFault("invalid_calibration", "Articulated inference partition, ray interval and step policy disagree")
    return value


def _policy_term():
    integer = lambda expression, minimum: Both(Q("ge", expression, C(minimum)), Q("eq", Z("rem", expression, C(1)), C(0)))
    return Both(Q("eq", G(V("policy"), "/model"), C(MODEL)), Q("eq", G(V("policy"), "/independent"), C(True)),
        Q("ne", G(V("policy"), "/revision", C(None)), C(None)), Q("gt", Len(G(V("policy"), "/evidence", C([]))), C(0)),
        *[integer(G(V("policy"), "/" + field), minimum) for field, minimum in COUNTS.items()],
        *[Q("gt", G(V("policy"), "/" + field), C(0.0)) for field in POSITIVE],
        *[Q("lt", G(V("policy"), "/" + field), C(1.0)) for field in UNIT],
        *[integer(G(V("policy"), "/camera/" + field), minimum) for field, minimum in CAMERA_COUNTS.items()],
        *[Q("gt", G(V("policy"), "/camera/" + field), C(0.0)) for field in CAMERA_POSITIVE],
        *[Q("lt", G(V("policy"), "/camera/" + field), C(1.0)) for field in ("eigenTolerance", "rankTolerance")],
        Q("eq", G(V("policy"), "/camera/minimumFitAnchors"), G(V("policy"), "/minimum_fit_anchors")),
        Q("lt", G(V("policy"), "/minimum_step_fraction"), G(V("policy"), "/initial_step_fraction")),
        Q("lt", G(V("policy"), "/ray_endpoint_fraction"), C(.5)))


def parameter_groups(articulation):
    """Parameterize actual acquired joint envelopes; all rules still execute.

    Hinge and cone constraints on the same node share one rotation. A hinge
    parameterization takes precedence; other constraints remain independent
    feasibility tests. Scale, shape and authored morph values stay intrinsic,
    rather than becoming free identity-changing nuisance parameters.
    """
    choices = {}
    rules = sorted(keyed(articulation["rules"]).items())
    for identity, rule in rules:
        if rule.get("encoding") == "native-buffer" or rule["kind"] not in ("hinge", "rotation-cone", "translation-range"):
            continue
        kind = rule["kind"]
        key = (rule["representation"], rule["node"], "translation" if kind == "translation-range" else "rotation")
        if key in choices and (kind != "hinge" or choices[key]["kind"] == "hinge"):
            continue
        row = {"id": identity, "representation": rule["representation"], "node": rule["node"], "kind": kind,
               "authority": deepcopy(rule["authority"]), "scope": deepcopy(rule["scope"])}
        if kind == "hinge":
            row.update(minimum=[rule["minimumRadians"]], maximum=[rule["maximumRadians"]],
                       axis=deepcopy(rule["axis"]), rest=deepcopy(rule["restQuaternion"]))
        elif kind == "rotation-cone":
            row.update(minimum=[-rule["maximumRadians"]] * 3, maximum=[rule["maximumRadians"]] * 3,
                       rest=deepcopy(rule["restQuaternion"]), maximumRadians=rule["maximumRadians"])
        else:
            row.update(minimum=deepcopy(rule["minimum"]), maximum=deepcopy(rule["maximum"]))
        choices[key] = row
    return [choices[key] for key in sorted(choices)]


def articulated_functions(articulation):
    functions = character_pose_functions(articulation)
    functions.update(intrinsic_functions(articulation))
    call = lambda suffix, *args: Call("articulated." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({"articulated." + suffix: {"parameters": parameters, "body": body}})
    total = lambda values: Fold(values, C(0.0), A("add", V("acc"), V("item")))
    clamp = lambda value, lower, upper: A("max", lower, A("min", upper, value))
    vector = C([0, 1, 2])
    a, b = V("a"), V("b")
    define("quaternion-product", ["a", "b"], List(*[
        A("add", A("mul", At(a, C(3)), At(b, C(i))), A("mul", At(a, C(i)), At(b, C(3))),
          A("mul", At(a, C(j)), At(b, C(k))), A("neg", A("mul", At(a, C(k)), At(b, C(j)))))
        for i, j, k in ((0, 1, 2), (1, 2, 0), (2, 0, 1))],
        A("sub", A("mul", At(a, C(3)), At(b, C(3))), total(Map(vector, A("mul", At(a, V("item")), At(b, V("item"))))))))
    define("rotor", ["rotationVector"], L([("angle", A("sqrt", Call("gltf.dot", V("rotationVector"), V("rotationVector"))))],
        T(Q("eq", V("angle"), C(0.0)), C([0.0, 0.0, 0.0, 1.0]), Concat(
            Map(V("rotationVector"), A("mul", A("div", V("item"), V("angle")), A("sin", A("div", V("angle"), C(2.0))))),
            List(A("cos", A("div", V("angle"), C(2.0))))))))
    selected = Filter(Range(C(0), Len(V("dofs"))), Q("eq", G(At(V("dofs"), V("item")), "/group"), G(V("group"), "/id")))
    define("values", ["group", "dofs", "parameters"], Map(selected, At(V("parameters"), V("item"))))
    initial = T(Q("eq", G(V("group"), "/kind"), C("translation-range")),
        At(G(At(G(V("native"), "/nodes"), G(V("group"), "/node")), "/translation"), V("component")), C(0.0))
    component = R(group=G(V("group"), "/id"), kind=G(V("group"), "/kind"), component=V("component"),
        minimum=At(G(V("group"), "/minimum"), V("component")), maximum=At(G(V("group"), "/maximum"), V("component")),
        initial=clamp(initial, At(G(V("group"), "/minimum"), V("component")), At(G(V("group"), "/maximum"), V("component"))))
    define("dofs", ["groups", "native"], Fold(V("groups"), C([]), Concat(V("acc"),
        Map(Range(C(0), Len(G(V("group"), "/minimum"))), component, "component")), "group"))
    # One override per actual node, even when rotation and translation have
    # separate intrinsic laws. This preserves glTF's authored hierarchy/skin.
    rotation = L([("group", At(V("rotations"), C(0))), ("values", call("values", V("group"), V("dofs"), V("parameters"))),
        ("rotationVector", T(Q("eq", G(V("group"), "/kind"), C("hinge")),
            Map(Call("gltf.normalize", G(V("group"), "/axis")), A("mul", V("item"), At(V("values"), C(0)))), V("values")))],
        R(rotation=call("quaternion-product", Call("gltf.normalize", G(V("group"), "/rest")), call("rotor", V("rotationVector")))))
    node = L([("selected", Filter(V("groups"), Q("eq", G(V("item"), "/node"), V("node")))),
        ("rotations", Filter(V("selected"), Q("in", G(V("item"), "/kind"), C(["hinge", "rotation-cone"])))),
        ("translations", Filter(V("selected"), Q("eq", G(V("item"), "/kind"), C("translation-range"))))],
        Merge(R(node=V("node")), T(Q("gt", Len(V("rotations")), C(0)), rotation, C({})),
            T(Q("gt", Len(V("translations")), C(0)), R(translation=call("values", At(V("translations"), C(0)), V("dofs"), V("parameters"))), C({}))))
    define("pose", ["groups", "dofs", "parameters", "native"], R(frame=G(V("native"), "/frame"),
        nodes=Map({"op": "unique", "value": Map(V("groups"), G(V("item"), "/node"))}, node, "node"),
        animation=C(None), time=C(0.0), loop=C(False),
        scene=T(Q("ne", G(V("native"), "/document/scene", C(None)), C(None)), G(V("native"), "/document/scene"), C(0)),
        quaternionLinearThreshold=C(articulation["quaternionLinearThreshold"])))
    raw = L([("native", G(V("source"), "/native")), ("verification", Call("character.native.verify", V("mesh"), V("native"), V("native"),
        G(V("native"), "/intrinsicReferenceTransforms", C({})), V("character")))],
        R(native=V("native"), anchors=Call("character.native.anchors", V("mesh"), V("native"), V("character"), C(articulation["barycentricSumTolerance"])),
          verification=V("verification"), raw=C(True), pose=V("pose")))
    posed = L([("native", Call("gltf.pose", G(V("source"), "/native"), V("pose"))),
        ("verification", Call("character.articulation", V("mesh"), V("native"), V("source"), V("character")))],
        R(native=V("native"), anchors=T(G(V("verification"), "/valid"), Call("character.pose-anchors", V("mesh"), V("pose"), V("native"), V("character")), C([])),
          verification=V("verification"), raw=C(False), pose=V("pose")))
    define("posed", ["source", "mesh", "character", "pose"], T(Q("ne", G(V("source"), "/native/vertices", C(None)), C(None)), raw, posed))
    locations = Filter(V("anchors"), Both(Q("eq", G(V("item"), "/feature"), G(V("pair"), "/canonical")),
        Q("eq", G(V("item"), "/source"), G(V("pair"), "/anchor/source")), Q("eq", G(V("item"), "/state"), C("computed-native-correspondence"))))
    define("refresh", ["pairs", "anchors"], Map(V("pairs"), L([("locations", locations)],
        Require(Q("eq", Len(V("locations")), C(1)), Merge(V("pair"), R(anchor=At(V("locations"), C(0)))), "same-actual-correspondence-after-articulation")), "pair"))
    _visibility_functions(functions)
    _search_functions(functions)
    return functions


def _visibility_functions(functions):
    call = lambda suffix, *args: Call("articulated." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({"articulated." + suffix: {"parameters": parameters, "body": body}})
    vector = C([0, 1, 2])
    # Normalized Cramer's rule is explicit owned arithmetic. A singular finite
    # camera center is unresolved, rather than silently treated as orthographic.
    scale = Fold(V("matrix"), C(0.0), A("max", V("acc"), Fold(Map(vector, A("abs", At(V("row"), V("item")))), C(0.0), A("max", V("acc"), V("item")))), "row")
    normalized = Map(V("matrix"), Map(vector, A("div", At(V("row"), V("item")), V("scale"))), "row")
    replaced = Map(vector, Map(vector, T(Q("eq", V("column"), V("axis")), At(V("right"), V("row")), At(At(V("linear"), V("row")), V("column"))), "column"), "row")
    center = L([("linear", normalized), ("determinant", Call("gltf.determinant", V("linear"))),
        ("right", Map(V("matrix"), A("neg", A("div", At(V("item"), C(3)), V("scale")))))],
        T(Q("gt", A("abs", V("determinant")), G(V("policy"), "/minimum_camera_determinant")),
            Map(vector, A("div", Call("gltf.determinant", replaced), V("determinant")), "axis"), C(None)))
    define("camera-center", ["matrix", "policy"], L([("scale", scale)], T(Q("gt", V("scale"), C(0.0)), center, C(None))))
    homogeneous = Map(V("matrix"), A("add", At(V("row"), C(3)), Fold(vector, C(0.0), A("add", V("acc"),
        A("mul", At(V("row"), V("item")), At(G(V("pair"), "/anchor/position"), V("item")))))), "row")
    predicted = Map(C([0, 1]), A("div", At(V("homogeneous"), V("item")), At(V("homogeneous"), C(2))))
    projection = L([("predicted", predicted), ("errors", Map(C([0, 1]), A("div", A("sub", At(V("predicted"), V("item")),
        At(G(V("pair"), "/image/point"), V("item"))), At(G(V("pair"), "/image/sigma"), V("item")))))],
        Merge(V("pair"), R(predicted=V("predicted"), normalizedErrors=V("errors"),
            squaredError=Call("gltf.dot", V("errors"), V("errors")), positiveDepth=C(True),
            insideImage=Q("eq", Len(Filter(V("predicted"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0))))), C(2)))))
    define("project", ["pair", "matrix", "policy"], L([("homogeneous", homogeneous)],
        T(Q("gt", At(V("homogeneous"), C(2)), G(V("policy"), "/camera/minimumDepth")), projection,
            Merge(V("pair"), R(predicted=C(None), positiveDepth=C(False), insideImage=C(False), squaredError=C(None), normalizedErrors=C(None))))))
    # Triangle IDs describe actual mesh instances, never canonical entity IDs.
    # Material alpha is retained. An alpha-masked/blended or unspecified raw
    # surface cannot establish opaque occlusion merely because its triangle hit.
    identity = R(node=G(V("part"), "/node", C(None)), mesh=G(V("part"), "/mesh", C(None)),
        primitive=G(V("part"), "/primitive", C(None)), triangle=V("index"))
    material = G(V("part"), "/material", C(None))
    alpha = T(V("raw"), C("UNSPECIFIED"), T(Q("eq", material, C(None)), C("OPAQUE"),
        G(At(G(V("native"), "/document/materials", C([])), material), "/alphaMode", C("OPAQUE"))))
    triangle = R(id=identity, indices=V("face"), alphaMode=alpha,
        vertices=Map(V("face"), At(G(V("part"), "/vertices"), V("item"))))
    parts = T(V("raw"), List(Merge(V("native"), R(node=C(None), mesh=C(None), primitive=C(None)))), G(V("native"), "/parts"))
    triangles = Fold(V("parts"), C([]), Concat(V("acc"),
        Map(G(V("part"), "/faces", C([])), triangle, "face")), "part")
    define("triangles", ["posed", "policy"], L([("raw", G(V("posed"), "/raw")), ("native", G(V("posed"), "/native")), ("parts", parts),
        ("complete", Q("eq", Len(Filter(V("parts"), Q("ne", G(V("item"), "/faces", C(None)), C(None)))), Len(V("parts")))),
        ("parts", Filter(V("parts"), Q("ne", G(V("item"), "/faces", C(None)), C(None)))),
        ("count", Fold(V("parts"), C(0), Z("add", V("acc"), Len(G(V("item"), "/faces")))))],
        Require(Q("le", V("count"), G(V("policy"), "/maximum_source_triangles")), R(triangles=triangles, complete=V("complete")), "bounded-actual-posed-triangle-set")))
    same_part = T(V("raw"), C(True), Both(*[Q("eq", G(V("triangle"), "/id/" + key), G(V("locator"), "/" + key)) for key in ("node", "mesh", "primitive")]))
    incident = T(Q("eq", G(V("locator"), "/kind"), C("mesh-vertex")), Q("in", G(V("locator"), "/vertex"), G(V("triangle"), "/indices")),
        Q("eq", G(V("locator"), "/triangle"), G(V("triangle"), "/id/triangle")))
    exclusions = Map(Filter(V("triangles"), Both(same_part, incident), "triangle"), G(V("item"), "/id"))
    define("ray", ["pair", "center", "triangles", "raw", "policy"], L([("locator", G(V("pair"), "/anchor/source/locator"))],
        R(origin=V("center"), direction=Map(vector, A("sub", At(G(V("pair"), "/anchor/position"), V("item")), At(V("center"), V("item")))),
          minimum=G(V("policy"), "/ray_endpoint_fraction"), maximum=A("sub", C(1.0), G(V("policy"), "/ray_endpoint_fraction")), exclude=exclusions)))
    ray_rows = Filter(V("projected"), Both(G(V("item"), "/positiveDepth"), Q("in", G(V("item"), "/anchor/source/locator/kind"), C(["mesh-vertex", "triangle-barycentric"]))))
    query = lambda triangles: T(Q("eq", Len(triangles), C(0)), Map(V("rayRows"), C(None)),
        {"op": "geometry.ray-query", "triangles": triangles,
         "rays": Map(V("rayRows"), call("ray", V("item"), V("center"), triangles, G(V("posed"), "/raw"), V("policy"))), "leafTriangles": 8})
    state = T(Q("ne", V("opaque"), C(None)), C("self-occluded"), T(Q("ne", V("uncertain"), C(None)), C("uncertain-material-occlusion"),
        T(G(V("surface"), "/complete"), C("geometrically-unoccluded"), C("incomplete-surface-visibility"))))
    ray_results = Map(Range(C(0), Len(V("rayRows"))), L([("pair", At(V("rayRows"), V("index"))),
        ("opaque", At(V("opaqueHits"), V("index"))), ("uncertain", At(V("uncertainHits"), V("index")))],
        Merge(V("pair"), R(visibility=state, occlusion=R(opaqueHit=V("opaque"), uncertainMaterialHit=V("uncertain"),
            ray=call("ray", V("pair"), V("center"), G(V("surface"), "/triangles"), G(V("posed"), "/raw"), V("policy")),
            triangleCount=Len(G(V("surface"), "/triangles")), completeSurface=G(V("surface"), "/complete"),
            scope=C("actual-posed-Character-surface-only"), externalSceneVisibilityEstablished=C(False))))), "index")
    retained = L([("matches", Filter(V("rayResults"), Q("eq", G(V("item"), "/observed"), G(V("pair"), "/observed"))))],
        T(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), Merge(V("pair"), R(visibility=T(G(V("pair"), "/positiveDepth"),
            C("non-surface-anchor"), C("behind-camera")), occlusion=C(None)))))
    visible = L([("surface", call("triangles", V("posed"), V("policy"))),
        ("opaqueTriangles", Filter(G(V("surface"), "/triangles"), Q("eq", G(V("item"), "/alphaMode"), C("OPAQUE")))),
        ("uncertainTriangles", Filter(G(V("surface"), "/triangles"), Q("ne", G(V("item"), "/alphaMode"), C("OPAQUE")))),
        ("rayRows", ray_rows), ("opaqueHits", query(V("opaqueTriangles"))), ("uncertainHits", query(V("uncertainTriangles"))),
        ("rayResults", ray_results)], Map(V("projected"), retained, "pair"))
    define("visible", ["pairs", "matrix", "posed", "policy"], L([
        ("projected", Map(V("pairs"), call("project", V("item"), V("matrix"), V("policy")))),
        ("center", call("camera-center", V("matrix"), V("policy")))],
        T(Q("eq", V("center"), C(None)), Map(V("projected"), Merge(V("item"), R(visibility=C("unresolved-camera-center"), occlusion=C(None)))), visible)))


def _search_functions(functions):
    call = lambda suffix, *args: Call("articulated." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({"articulated." + suffix: {"parameters": parameters, "body": body}})
    total = lambda values: Fold(values, C(0.0), A("add", V("acc"), V("item")))
    clamp = lambda value, lower, upper: A("max", lower, A("min", upper, value))
    sample = Map(V("pairs"), R(point=G(V("item"), "/anchor/position"), image=G(V("item"), "/image/point"), sigma=G(V("item"), "/image/sigma")))
    fit = {"op": "geometry.estimate-camera", "fit": sample, "model": C("perspective"), "policy": G(V("policy"), "/camera")}
    robust = L([("error", A("abs", V("item"))), ("huber", G(V("policy"), "/huber_sigma"))],
        T(Q("le", V("error"), V("huber")), A("mul", V("error"), V("error")),
            A("sub", A("mul", C(2.0), V("huber"), V("error")), A("mul", V("huber"), V("huber")))))
    occluded = Len(Filter(V("visibility"), Q("eq", G(V("item"), "/visibility"), C("self-occluded"))))
    loss = A("add", A("div", total(Map(G(V("camera"), "/fit"), total(Map(G(V("item"), "/normalizedErrors"), robust)))),
        A("mul", C(2.0), Len(V("pairs")))), A("mul", G(V("policy"), "/self_occlusion_penalty"), occluded))
    candidate = L([("pairs", call("refresh", V("fitPairs"), G(V("posed"), "/anchors"))), ("camera", fit)],
        T(Q("eq", G(V("camera"), "/state"), C("estimated")), L([
            ("visibility", call("visible", V("pairs"), G(V("camera"), "/matrix"), V("posed"), V("policy")))],
            R(state=C("estimated"), parameters=V("parameters"), pose=V("pose"), camera=V("camera"),
                loss=loss, fitVisibility=V("visibility"), intrinsic=G(V("posed"), "/verification"), independentlyAccepted=C(False))),
            R(state=C("unresolved-camera"), parameters=V("parameters"), reason=G(V("camera"), "/reason", C(None)), loss=C(None))))
    bounded = Q("eq", Len(Filter(Range(C(0), Len(V("dofs"))), Both(
        Q("ge", At(V("parameters"), V("item")), G(At(V("dofs"), V("item")), "/minimum")),
        Q("le", At(V("parameters"), V("item")), G(At(V("dofs"), V("item")), "/maximum"))))), Len(V("dofs")))
    cones = Q("eq", Len(Filter(Filter(V("groups"), Q("eq", G(V("item"), "/kind"), C("rotation-cone"))), L([
        ("values", call("values", V("group"), V("dofs"), V("parameters")))],
        Q("le", Call("gltf.dot", V("values"), V("values")), A("mul", G(V("group"), "/maximumRadians"), G(V("group"), "/maximumRadians")))), "group")),
        Len(Filter(V("groups"), Q("eq", G(V("item"), "/kind"), C("rotation-cone")))))
    rejected = R(state=C("outside-intrinsic-envelope"), parameters=V("parameters"), loss=C(None))
    define("candidate", ["parameters", "dofs", "groups", "source", "mesh", "character", "fitPairs", "policy"],
        T(Both(bounded, cones), L([("pose", call("pose", V("groups"), V("dofs"), V("parameters"), G(V("source"), "/native"))),
            ("posed", call("posed", V("source"), V("mesh"), V("character"), V("pose")))],
            T(G(V("posed"), "/verification/valid"), candidate, rejected)), rejected))
    define("better", ["left", "right"], T(Q("eq", G(V("right"), "/state"), C("estimated")),
        T(Either(Q("ne", G(V("left"), "/state"), C("estimated")), Q("lt", G(V("right"), "/loss"), G(V("left"), "/loss"))), V("right"), V("left")), V("left")))
    arguments = [V(name) for name in ("dofs", "groups", "source", "mesh", "character", "fitPairs", "policy")]
    moved = Map(Range(C(0), Len(V("dofs"))), T(Q("eq", V("index"), V("axis")),
        clamp(A("add", At(G(V("current"), "/parameters"), V("index")), A("mul", V("direction"), V("step"),
            A("sub", G(V("dof"), "/maximum"), G(V("dof"), "/minimum")))), G(V("dof"), "/minimum"), G(V("dof"), "/maximum")),
        At(G(V("current"), "/parameters"), V("index"))), "index")
    trial = L([("parameters", moved)], T(Q("eq", V("parameters"), G(V("current"), "/parameters")), V("acc"),
        call("better", V("acc"), call("candidate", V("parameters"), *arguments))))
    define("probe", ["current", "axis", "step", "dofs", "groups", "source", "mesh", "character", "fitPairs", "policy"],
        L([("dof", At(V("dofs"), V("axis")))], Fold(C([-1.0, 1.0]), V("current"), trial, "direction")))
    sweep = Fold(Range(C(0), Len(V("dofs"))), G(V("search"), "/candidate"), call("probe", V("acc"), V("item"), G(V("search"), "/step"), *arguments))
    improved = Both(Q("eq", G(V("candidate"), "/state"), C("estimated")), Either(
        Q("ne", G(V("search"), "/candidate/state"), C("estimated")),
        Q("gt", A("sub", G(V("search"), "/candidate/loss"), G(V("candidate"), "/loss")), G(V("policy"), "/minimum_improvement"))))
    loop = {"op": "iterate", "stateName": "search", "indexName": "sweep", "maximum": G(V("policy"), "/maximum_sweeps"),
        "initial": R(candidate=call("candidate", V("initial"), *arguments), step=G(V("policy"), "/initial_step_fraction")),
        "condition": Both(Q("gt", Len(V("dofs")), C(0)), Q("gt", G(V("search"), "/step"), G(V("policy"), "/minimum_step_fraction"))),
        "body": L([("candidate", sweep)], R(candidate=V("candidate"),
            step=T(improved, G(V("search"), "/step"), A("mul", G(V("search"), "/step"), G(V("policy"), "/step_reduction"))))) }
    define("search", ["initial", "dofs", "groups", "source", "mesh", "character", "fitPairs", "policy"], L([("searchResult", loop)],
        Merge(G(V("searchResult"), "/state/candidate"), R(searchComplete=G(V("searchResult"), "/complete"),
            sweeps=G(V("searchResult"), "/iterations"), finalStepFraction=G(V("searchResult"), "/state/step"),
            globalPoseOptimalityEstablished=C(False), fitOnly=C(True)))))


def compile_articulated_projection(profile_id, geometry_operation, articulation, shared_functions):
    functions = {**shared_functions, **articulated_functions(articulation)}
    call = lambda suffix, *args: Call("articulated." + suffix, *args)
    graph = V("graph")
    unresolved = lambda reason, details=C({}): R(graph=graph, projection=Merge(details, R(state=C("unresolved"), reason=C(reason),
        model=C(MODEL), canonicalWrite=C(False), geometrySource=G(V("sourceGeometry"), "/source"),
        independentlyAccepted=C(False), poseEstablished=C(False), visibilityEstablished=C(False))))
    source = G(V("sourceGeometry"), "/native")
    raw = Q("ne", G(source, "/vertices", C(None)), C(None))
    scene = Either(raw, Q("ne", G(source, "/document/scene", C(None)), C(None)), Q("eq", Len(G(source, "/document/scenes", C([]))), C(1)))
    groups = T(raw, C([]), Filter(C(parameter_groups(articulation)), Q("eq", G(V("item"), "/representation"), V("mesh"))))
    vertices = T(raw, Len(G(source, "/vertices")), Fold(G(source, "/parts"), C(0), Z("add", V("acc"), Len(G(V("item"), "/vertices")))))
    neutral_pose = R(frame=G(source, "/frame"), nodes=C([]), animation=C(None), time=C(0.0), loop=C(False),
        scene=T(Q("ne", G(source, "/document/scene", C(None)), C(None)), G(source, "/document/scene"), C(0)),
        quaternionLinearThreshold=C(articulation["quaternionLinearThreshold"]))
    raw_pairs = Filter(Map(V("observations"), Call("projection.pair", V("item"), V("observations"), V("canonical"),
        G(V("neutral"), "/anchors"), V("source"))), Q("ne", V("item"), C(None)))
    pairs = Filter(V("rawPairs"), Q("eq", Len(Filter(V("rawPairs"), Q("eq", G(V("other"), "/image/index"), G(V("pair"), "/image/index")), "other")), C(1)), "pair")
    partition = lambda held: Filter(V("pairs"), Q("eq" if held else "ne", Z("rem", G(V("item"), "/image/index"), G(V("policy"), "/holdout_stride")), C(0)))
    seed = R(source=V("source"), calibration=G(V("policy"), "/revision"), start=V("start"),
        fitting=Map(V("fitPairs"), R(observed=G(V("item"), "/observed"), canonical=G(V("item"), "/canonical"), image=G(V("item"), "/image"))))
    random = G({"op": "random", "seed": seed, "shape": List(Len(V("dofs"))), "distribution": "uniform", "stream": "owned-character-articulated-pose/1"}, "/values")
    initialized = Map(V("dofs"), T(Q("eq", G(V("dof"), "/kind"), C("rotation-cone")),
        A("mul", A("sub", A("mul", C(2.0), At(V("random"), V("index"))), C(1.0)), G(V("dof"), "/maximum"), C(1.0 / math.sqrt(3.0))),
        A("add", G(V("dof"), "/minimum"), A("mul", At(V("random"), V("index")), A("sub", G(V("dof"), "/maximum"), G(V("dof"), "/minimum"))))), "dof")
    initial = T(Q("eq", V("start"), C(0)), Map(V("dofs"), G(V("item"), "/initial")), L([("random", random)], initialized))
    arguments = [V(name) for name in ("dofs", "groups", "sourceGeometry", "mesh", "character", "fitPairs", "policy")]
    searches = Map(Range(C(0), T(Q("eq", Len(V("dofs")), C(0)), C(1), G(V("policy"), "/maximum_starts"))),
        Merge(call("search", initial, *arguments), R(start=V("start"))), "start")
    best = Fold(V("searches"), R(state=C("unresolved"), loss=C(None)), call("better", V("acc"), V("item")))
    separation = Fold(Range(C(0), Len(V("dofs"))), C(0.0), L([("extent", A("sub", G(At(V("dofs"), V("item")), "/maximum"),
        G(At(V("dofs"), V("item")), "/minimum")))], A("max", V("acc"), T(Q("gt", V("extent"), C(0.0)),
            A("div", A("abs", A("sub", At(G(V("alternative"), "/parameters"), V("item")), At(G(V("best"), "/parameters"), V("item")))), V("extent")), C(0.0)))))
    ambiguous = Filter(V("searches"), Both(Q("eq", G(V("alternative"), "/state"), C("estimated")),
        Q("le", G(V("alternative"), "/loss"), A("add", G(V("best"), "/loss"), G(V("policy"), "/ambiguity_loss_tolerance"))),
        Q("ge", separation, G(V("policy"), "/minimum_solution_separation_fraction"))), "alternative")
    final = _final_projection(unresolved, call)
    infer = L([("searches", searches), ("best", best)], T(Q("eq", G(V("best"), "/state"), C("estimated")),
        L([("ambiguous", ambiguous)], final), unresolved("no-feasible-owned-articulation-and-camera", R(searches=V("searches")))))
    enough = Both(Q("ge", Len(V("fitPairs")), G(V("policy"), "/minimum_fit_anchors")),
        Q("ge", Len(V("heldoutPairs")), G(V("policy"), "/minimum_heldout_anchors")),
        Q("ge", Z("mul", C(2), Len(V("fitPairs"))), Z("add", C(11), Len(Filter(V("dofs"), Q("lt", G(V("item"), "/minimum"), G(V("item"), "/maximum")))))))
    body = L([("neutral", call("posed", V("sourceGeometry"), V("mesh"), V("character"), neutral_pose)),
        ("groups", groups), ("dofs", call("dofs", V("groups"), source)), ("rawPairs", raw_pairs), ("pairs", pairs),
        ("fitPairs", partition(False)), ("heldoutPairs", partition(True))],
        T(Both(Q("le", Len(V("dofs")), G(V("policy"), "/maximum_parameters")), Q("le", Len(V("pairs")), G(V("policy"), "/maximum_anchors"))),
            T(enough, infer, unresolved("insufficient-independent-articulated-correspondence-support", R(fitting=Len(V("fitPairs")),
                heldout=Len(V("heldoutPairs")), parameters=Len(V("dofs")), excludedAmbiguousOrUnsupported=Z("sub", Len(V("observations")), Len(V("pairs")))))),
            unresolved("owned-projection-search-bound-exceeded")))
    return Program(L([("character", owned_profile_domain(profile_id, "character")), ("graph", G(V("character"), "/graph")),
        ("policy", I("/policy")), ("source", G(I("/observed"), "/source", C(None))), ("mesh", G(V("character"), "/representations/model")),
        ("sourceGeometry", G({"op": "native.invoke", "request": R(operation=C(geometry_operation), revision=C("self"), inputs=R(mesh=V("mesh")))}, "/result")),
        ("canonical", Entries(G(graph, "/nodes"))), ("observations", Entries(G(I("/observed"), "/nodes")))],
        Require(Both(_policy_term(), Q("eq", G(V("character"), "/articulation"), C(articulation))),
            T(Both(scene, Q("le", vertices, G(V("policy"), "/maximum_source_vertices"))), body,
                unresolved("source-scene-or-geometry-bound-unavailable")), "current-calibrated-articulated-projection-domain")), functions)


def _final_projection(unresolved, call):
    """Freeze inference, then measure the genuinely unused observation rows."""
    usable = lambda row: Both(G(row, "/positiveDepth"), G(row, "/insideImage"),
        Q("in", G(row, "/visibility"), C(["geometrically-unoccluded", "non-surface-anchor"])))
    checks = Filter(V("heldoutRows"), usable(V("item")))
    rms = T(Q("gt", Len(V("checks")), C(0)), A("sqrt", A("div", Fold(V("checks"), C(0.0), A("add", V("acc"), G(V("item"), "/squaredError"))),
        A("mul", C(2.0), Len(V("checks"))))), C(None))
    conflicts = Len(Filter(Concat(V("fitRows"), V("heldoutRows")), Either(Q("eq", G(V("item"), "/visibility"), C("self-occluded")),
        {"op": "not", "value": G(V("item"), "/positiveDepth")}, {"op": "not", "value": G(V("item"), "/insideImage")})))
    qualified = Both(Q("eq", Len(V("ambiguous")), C(0)),
        Q("eq", Len(Filter(V("searches"), {"op": "not", "value": G(V("item"), "/searchComplete")})), C(0)),
        Q("eq", V("visibilityConflicts"), C(0)), Q("ge", Len(V("checks")), G(V("policy"), "/minimum_heldout_anchors")),
        Q("le", G(V("best"), "/camera/fitRmsSigma"), G(V("policy"), "/maximum_fit_rms_sigma")),
        Q("ne", V("heldoutRms"), C(None)), Q("le", V("heldoutRms"), G(V("policy"), "/maximum_heldout_rms_sigma")))
    # Every training key is explicitly non-comparable. Only qualified held-out
    # values enter the task-local graph. None are copied into canonical state.
    projected = Obj(Map(C([0, 1]), List(At(G(V("pair"), "/image/keys"), V("axis")),
        R(value=T(V("comparable"), At(G(V("pair"), "/predicted"), V("axis")), C(None)),
          units=C("normalized-image"), frame=V("source"), status=T(V("comparable"), C("projected-inferred"),
            T(Q("eq", G(V("pair"), "/visibility"), C("self-occluded")), C("occluded"), C("unsupported"))),
          canonicalWrite=C(False), source=G(V("sourceGeometry"), "/source"), support=G(V("pair"), "/anchor/source"),
          projectionCalibration=G(V("policy"), "/revision"), projectionModel=C(MODEL),
          fittingObservationExcluded={"op": "not", "value": V("heldout")}, visibility=G(V("pair"), "/visibility"))), "axis"))
    node = L([("matches", Filter(V("allRows"), Q("eq", G(V("item"), "/canonical"), At(V("entry"), C(0)))))],
        T(Q("eq", Len(V("matches")), C(1)), L([("pair", At(V("matches"), C(0))),
            ("heldout", Q("eq", Z("rem", G(V("pair"), "/image/index"), G(V("policy"), "/holdout_stride")), C(0))),
            ("comparable", Both(V("qualified"), V("heldout"), usable(V("pair"))))],
            Merge(At(V("entry"), C(1)), R(quantities=Merge(G(At(V("entry"), C(1)), "/quantities", C({})), projected)))), At(V("entry"), C(1))))
    state = T(V("qualified"), C("heldout-projection"), T(Q("gt", Len(V("ambiguous")), C(0)), C("ambiguous-articulated-fit"),
        T(Q("gt", Len(Filter(V("searches"), {"op": "not", "value": G(V("item"), "/searchComplete")})), C(0)), C("partial-articulated-fit"), C("unresolved-independent-projection"))))
    result = R(graph=Merge(V("graph"), R(nodes=Obj(Map(V("canonical"), List(At(V("entry"), C(0)), node), "entry")))),
        projection=R(state=state, model=C(MODEL), frame=V("source"), geometrySource=G(V("sourceGeometry"), "/source"),
            calibration=G(V("policy"), "/revision"), camera=G(V("best"), "/camera"), pose=G(V("best"), "/pose"),
            parameters=G(V("best"), "/parameters"), parameterization=V("groups"), intrinsic=G(V("posed"), "/verification"),
            fitCorrespondences=V("fitRows"), heldoutCorrespondences=V("heldoutRows"), heldoutRmsSigma=V("heldoutRms"),
            comparableHeldoutCount=Len(V("checks")), visibilityConflicts=V("visibilityConflicts"),
            alternatives=V("ambiguous"), searches=Map(V("searches"), R(start=G(V("item"), "/start"), state=G(V("item"), "/state"),
                complete=G(V("item"), "/searchComplete"), sweeps=G(V("item"), "/sweeps"), loss=G(V("item"), "/loss"))),
            excludedAmbiguousOrUnsupported=Z("sub", Len(V("observations")), Len(V("pairs"))),
            fitExcludedFromProjectionScore=C(True), heldoutUsedForSelection=C(False), independentlyEvaluated=V("qualified"),
            articulationApplied=Q("gt", Len(V("groups")), C(0)), geometricVisibilityComputed=C(True),
            visibilityScope=C("actual-posed-Character-surface-with-alpha-uncertainty"), externalSceneVisibilityEstablished=C(False),
            poseEstablished=C(False), visibilityEstablished=C(False), globalPoseOptimalityEstablished=C(False), canonicalWrite=C(False)))
    return L([("posed", call("posed", V("sourceGeometry"), V("mesh"), V("character"), G(V("best"), "/pose"))),
        ("fitRows", call("visible", call("refresh", V("fitPairs"), G(V("posed"), "/anchors")), G(V("best"), "/camera/matrix"), V("posed"), V("policy"))),
        ("heldoutRows", call("visible", call("refresh", V("heldoutPairs"), G(V("posed"), "/anchors")), G(V("best"), "/camera/matrix"), V("posed"), V("policy"))),
        ("checks", checks), ("heldoutRms", rms), ("visibilityConflicts", conflicts), ("qualified", qualified),
        ("allRows", Concat(V("fitRows"), V("heldoutRows")))], result)
