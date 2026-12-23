"""Character-owned image correspondence over actual intrinsic surface anchors.

The file chooses semantic correspondences, source scope, fit partition, and
task-local graph projection. A generic numeric kernel performs weighted
least squares. Held-out observations alone constrain the new image quantities;
the fit is not a canonical edit or a claim that pose/visibility is established.
"""
from __future__ import annotations

import math
from .owned.contracts import OwnedFault
from .knowledge_providers import (
    C, V, I, G, Z, Q, R, L, T, At, List, Call, Map, Filter, Len,
    Merge, Both, Either, Require, Range, Entries, Obj, Program, owned_profile_domain,
)
from .knowledge_character import native_mesh_functions


def projection_policy(value):
    if value is None:
        return None
    if isinstance(value, dict) and value.get("model") == "perspective-articulated-image/1":
        from .knowledge_articulated_projection import validate_policy
        return validate_policy(value)
    if not isinstance(value, dict) or value.get("model") != "affine-image/1" or value.get("independent") is not True or not value.get("revision") or not value.get("evidence"):
        raise OwnedFault("invalid_calibration", "Image projection requires independently evaluated affine-image calibration")
    for field, minimum in (("minimum_fit_anchors", 4), ("minimum_heldout_anchors", 1), ("holdout_stride", 2)):
        if type(value.get(field)) is not int or value[field] < minimum:
            raise OwnedFault("invalid_calibration", "Image projection anchor partition", field=field)
    for field in ("minimum_covariance_determinant", "maximum_fit_rms", "minimum_axis_separation"):
        number = value.get(field)
        if type(number) not in (int, float) or not math.isfinite(number) or number <= 0:
            raise OwnedFault("invalid_calibration", "Image projection numerical domain", field=field)
    if value["minimum_axis_separation"] >= 1:
        raise OwnedFault("invalid_calibration", "Image projection camera axes")
    return value


def _compile_affine_character_project_graph(profile_id, geometry_operation, pose_operation, articulation):
    functions = native_mesh_functions()
    def define(name, parameters, body):
        functions["projection." + name] = {"parameters": parameters, "body": body}
    call = lambda name, *args: Call("projection." + name, *args)
    exact_role = Both(Q("ne", G(V("left"), "/role", C(None)), C(None)),
        Q("ne", G(V("left"), "/type", C(None)), C(None)),
        *[Q("eq", G(V("left"), "/" + key, C(None)), G(V("right"), "/" + key, C(None))) for key in ("role", "type", "side")])
    define("same-role", ["left", "right"], exact_role)
    value = At(V("entry"), C(1))
    path = G(value, "/support/path", C([]))
    landmark = Both(Q("eq", G(value, "/units", C(None)), C("normalized-image")),
        Q("eq", G(value, "/frame", C(None)), V("source")), Q("ne", V("source"), C(None)),
        Q("eq", G(value, "/source", C(None)), V("source")),
        Q("eq", G(value, "/status", C(None)), C("observed-inferred")),
        T(Q("eq", Len(path), C(4)), Both(Q("eq", At(path, C(0)), C("landmarks")),
            Q("eq", At(path, C(2)), C("position")), Q("in", At(path, C(3)), C([0, 1]))), C(False)))
    axis = lambda n: Filter(V("landmarks"), Q("eq", At(G(At(V("entry"), C(1)), "/support/path"), C(3)), C(n)), "entry")
    reading = R(index=V("index"), keys=List(At(V("x"), C(0)), At(V("y"), C(0))),
        point=List(G(V("qx"), "/value"), G(V("qy"), "/value")),
        sigma=List(G(V("qx"), "/uncertainty"), G(V("qy"), "/uncertainty")),
        evidence=List(V("qx"), V("qy")))
    valid_reading = Both(Q("eq", V("index"), At(G(V("qy"), "/support/path"), C(1))),
        Q("gt", G(V("qx"), "/uncertainty"), C(0.0)), Q("gt", G(V("qy"), "/uncertainty"), C(0.0)),
        *[Both(Q("ge", G(V(q), "/value"), C(0.0)), Q("le", G(V(q), "/value"), C(1.0))) for q in ("qx", "qy")])
    xy = L([("x", At(V("xs"), C(0))), ("y", At(V("ys"), C(0))),
        ("qx", At(V("x"), C(1))), ("qy", At(V("y"), C(1))), ("index", At(G(V("qx"), "/support/path"), C(1)))],
        T(valid_reading, reading, C(None)))
    define("observation", ["node", "source"], L([
        ("landmarks", Filter(Entries(G(V("node"), "/quantities", C({}))), landmark, "entry")),
        ("xs", axis(0)), ("ys", axis(1))],
        T(Both(Q("eq", Len(V("xs")), C(1)), Q("eq", Len(V("ys")), C(1))), xy, C(None))))

    locations = Filter(V("anchors"), Both(Q("eq", G(V("anchor"), "/feature"), V("feature")),
        Q("eq", G(V("anchor"), "/state"), C("computed-native-correspondence")),
        Q("gt", Len(G(V("anchor"), "/source/evidence", C([]))), C(0))), "anchor")
    paired = L([("feature", At(At(V("matches"), C(0)), C(0))), ("locations", locations)],
        T(Q("eq", Len(V("locations")), C(1)),
            R(observed=At(V("entry"), C(0)), canonical=V("feature"), anchor=At(V("locations"), C(0)), image=V("reading")), C(None)))
    # An ambiguous semantic role or multiple anchors cannot constrain the fit.
    define("pair", ["entry", "observations", "canonical", "anchors", "source"], L([
        ("node", At(V("entry"), C(1))), ("reading", call("observation", V("node"), V("source"))),
        ("matches", Filter(V("canonical"), call("same-role", V("node"), At(V("candidate"), C(1))), "candidate")),
        ("observedMatches", Filter(V("observations"), call("same-role", V("node"), At(V("candidate"), C(1))), "candidate"))],
        T(Both(Q("ne", V("reading"), C(None)), Q("eq", Len(V("matches")), C(1)), Q("eq", Len(V("observedMatches")), C(1))),
            paired, C(None))))

    graph = V("graph")
    unresolved = lambda reason: R(graph=graph, projection=R(state=C("unresolved"), reason=C(reason),
        model=C("affine-image/1"), canonicalWrite=C(False), geometrySource=G(V("geometry"), "/source")))
    pose = R(frame=G(V("geometry"), "/native/frame"), nodes=C([]), animation=C(None), time=C(0.0), loop=C(False),
        scene=T(Q("ne", G(V("geometry"), "/native/document/scene", C(None)), C(None)),
            G(V("geometry"), "/native/document/scene"), C(0)))
    glb = G({"op": "native.invoke", "request": R(operation=C(pose_operation), revision=C("self"),
        inputs=R(mesh=V("mesh"), pose=pose))}, "/result")
    raw_anchors = Call("character.native.anchors", V("mesh"), G(V("geometry"), "/native"), V("character"),
        C(articulation["barycentricSumTolerance"]))
    glb_scene = Either(Q("ne", G(V("geometry"), "/native/document/scene", C(None)), C(None)),
        Q("eq", Len(G(V("geometry"), "/native/document/scenes", C([]))), C(1)))
    anchors = T(Q("ne", G(V("geometry"), "/native/vertices", C(None)), C(None)), raw_anchors,
        T(glb_scene, L([("poseResult", glb)], T(G(V("poseResult"), "/valid"), G(V("poseResult"), "/anchors"), C([]))), C([])))
    pair_rows = Filter(Map(V("observations"), call("pair", V("item"), V("observations"), V("canonical"), V("anchors"), V("source"))),
        Q("ne", V("item"), C(None)))
    unique = Filter(V("rawPairs"), Q("eq", Len(Filter(V("rawPairs"),
        Q("eq", G(V("other"), "/image/index"), G(V("pair"), "/image/index")), "other")), C(1)), "pair")
    partition = lambda held: Map(Filter(Range(C(0), Len(V("pairs"))),
        Q("eq" if held else "ne", Z("rem", V("item"), G(V("policy"), "/holdout_stride")), C(0))), At(V("pairs"), V("item")))
    samples = lambda rows: Map(rows, R(point=G(V("item"), "/anchor/position"), image=G(V("item"), "/image/point"),
        sigma=G(V("item"), "/image/sigma")))
    fitted = {"op": "geometry.fit-affine", "fit": samples(V("fit")), "heldout": samples(V("heldout")), "policy": V("policy")}
    heldout_rows = Map(Range(C(0), Len(V("heldout"))), Merge(At(V("heldout"), V("item")), At(G(V("fitted"), "/heldout"), V("item"))))
    projected_quantities = Obj(Map(C([0, 1]), List(At(G(V("pair"), "/image/keys"), V("axis")),
        R(value=At(G(V("pair"), "/predicted"), V("axis")), units=C("normalized-image"), frame=V("source"),
          status=C("projected-inferred"), canonicalWrite=C(False), source=V("geometrySource"),
          support=G(V("pair"), "/anchor/source"), projectionCalibration=G(V("policy"), "/revision"))), "axis"))
    updated = L([("pair", At(V("matches"), C(0)))],
        Merge(V("node"), R(quantities=Merge(G(V("node"), "/quantities", C({})), projected_quantities))))
    define("node", ["entry", "heldout", "source", "geometrySource", "policy"], L([
        ("node", At(V("entry"), C(1))),
        ("matches", Filter(V("heldout"), Q("eq", G(V("item"), "/canonical"), At(V("entry"), C(0)))))],
        T(Q("eq", Len(V("matches")), C(1)), updated, V("node"))))
    projected_nodes = Obj(Map(V("canonical"), List(At(V("item"), C(0)),
        call("node", V("item"), V("holdoutRows"), V("source"), G(V("geometry"), "/source"), V("policy")))))
    success = L([("holdoutRows", heldout_rows)],
        R(graph=Merge(graph, R(nodes=projected_nodes)),
            projection=Merge(V("fitted"), R(state=C("heldout-projection"), model=C("affine-image/1"),
                frame=V("source"), geometrySource=G(V("geometry"), "/source"), calibration=G(V("policy"), "/revision"),
                canonicalWrite=C(False), fitExcludedFromProjectionScore=C(True), visibilityEstablished=C(False), poseEstablished=C(False),
                fitCorrespondences=V("fit"), heldoutCorrespondences=V("holdoutRows")))))
    policy_valid = Both(Q("eq", G(V("policy"), "/model"), C("affine-image/1")),
        Q("eq", G(V("policy"), "/independent"), C(True)), Q("ne", G(V("policy"), "/revision", C(None)), C(None)),
        Q("gt", Len(G(V("policy"), "/evidence", C([]))), C(0)),
        Q("ge", G(V("policy"), "/holdout_stride"), C(2)),
        Q("eq", Z("rem", G(V("policy"), "/holdout_stride"), C(1)), C(0)))
    body = L([("fit", partition(False)), ("heldout", partition(True)), ("fitted", fitted)],
        T(Q("eq", G(V("fitted"), "/state"), C("fitted")), success,
            R(graph=graph, projection=Merge(V("fitted"), R(model=C("affine-image/1"), canonicalWrite=C(False),
                geometrySource=G(V("geometry"), "/source"))))))
    return Program(L([("character", owned_profile_domain(profile_id, "character")), ("graph", G(V("character"), "/graph")),
        ("policy", I("/policy")), ("source", G(I("/observed"), "/source", C(None))), ("mesh", G(V("character"), "/representations/model")),
        ("geometry", G({"op": "native.invoke", "request": R(operation=C(geometry_operation), revision=C("self"), inputs=R(mesh=V("mesh")))}, "/result")),
        ("canonical", Entries(G(graph, "/nodes"))), ("observations", Entries(G(I("/observed"), "/nodes"))),
        ("anchors", anchors), ("rawPairs", pair_rows), ("pairs", unique)],
        Require(policy_valid, body, "calibrated-projection-domain")), functions)


def compile_character_project_graph(profile_id, geometry_operation, pose_operation, articulation):
    """Preserve direct affine use and add actual owned articulated inference."""
    from .knowledge_articulated_projection import MODEL, compile_articulated_projection
    affine = _compile_affine_character_project_graph(profile_id, geometry_operation, pose_operation, articulation)
    articulated = compile_articulated_projection(profile_id, geometry_operation, articulation, affine["functions"])
    return Program(T(Q("eq", G(I("/policy"), "/model"), C(MODEL)), articulated["body"], affine["body"]),
                   articulated["functions"])
