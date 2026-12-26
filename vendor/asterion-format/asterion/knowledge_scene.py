"""Compile a Theme's owned scene grammar and continuous construction closure.

The source grammar, native operands, geometry, artistic objectives, ownership,
and numerical tolerances belong to the Theme file. No scene vocabulary or
creative model is installed in the host by this module. Compilation emits the
same portable native programs used by all other independently owned closures.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, keyed, dependency_order, owned_profile_domain,
    theme_program_functions, resolve_theme, native_request_scope,
)
from .knowledge_theme_bindings import compile_native_inputs, native_input_operand
from .knowledge_theme_camera import camera_residual


def scene_math():
    """Owned vector, projection, polygon and physical light equations."""
    functions = {}
    functions["scene.dot"] = {"parameters": ["a", "b"], "body": Require(Q("eq", Len(V("a")), Len(V("b"))),
        Fold(Range(C(0), Len(V("a"))), C(0.0), A("add", V("acc"), A("mul", At(V("a"), V("item")), At(V("b"), V("item"))))), "same-native-vector-frame")}
    functions["scene.subtract"] = {"parameters": ["a", "b"], "body": Require(Q("eq", Len(V("a")), Len(V("b"))),
        Map(Range(C(0), Len(V("a"))), A("sub", At(V("a"), V("item")), At(V("b"), V("item")))), "same-native-vector-extent")}
    functions["scene.normalize"] = {"parameters": ["a"], "body": L([("length", A("sqrt", Call("scene.dot", V("a"), V("a"))))],
        Require(Q("gt", V("length"), C(0.0)), Map(V("a"), A("div", V("item"), V("length"))), "nonzero-native-direction"))}
    functions["scene.cross"] = {"parameters": ["a", "b"], "body": Require(Both(Q("eq", Len(V("a")), C(3)), Q("eq", Len(V("b")), C(3))), List(*[
        A("sub", A("mul", At(V("a"), C(i)), At(V("b"), C(j))), A("mul", At(V("a"), C(j)), At(V("b"), C(i))))
        for i, j in ((1, 2), (2, 0), (0, 1))]), "three-dimensional-native-cross-product")}
    projected = Map(V("matrix"), A("add", At(V("row"), C(3)), Call("scene.dot", Map(C([0, 1, 2]), At(V("row"), V("item"))), V("point"))), "row")
    functions["scene.project"] = {"parameters": ["matrix", "point", "depthSign", "minimumDepth"], "body": Require(Both(
        Q("eq", Len(V("point")), C(3)), Q("eq", Len(V("matrix")), C(3)), Q("eq", Len(Filter(V("matrix"), Q("eq", Len(V("item")), C(4)))), C(3))), L([("q", projected),
        ("denominator", A("mul", V("depthSign"), A("max", V("minimumDepth"), A("mul", At(V("q"), C(2)), V("depthSign")))))],
        R(screen=List(A("div", At(V("q"), C(0)), V("denominator")), A("div", At(V("q"), C(1)), V("denominator"))),
          depth=At(V("q"), C(2)), depthResidual=A("max", C(0.0), A("sub", V("minimumDepth"), A("mul", At(V("q"), C(2)), V("depthSign")))))), "explicit-native-3D-to-projective-camera-extent")}
    axis = L([("edge", Call("scene.subtract", At(V("polygon"), Z("rem", Z("add", V("i"), C(1)), Len(V("polygon")))), At(V("polygon"), V("i"))))],
        Call("scene.normalize", List(A("neg", At(V("edge"), C(1))), At(V("edge"), C(0)))))
    functions["scene.axes"] = {"parameters": ["polygon"], "body": Require(Q("ge", Len(V("polygon")), C(3)),
        Map(Range(C(0), Len(V("polygon"))), axis, "i"), "native-polygon-has-three-vertices")}
    halfplane = L([("start", At(V("polygon"), V("i"))),
        ("edge", Call("scene.subtract", At(V("polygon"), Z("rem", Z("add", V("i"), C(1)), Len(V("polygon")))), V("start"))),
        ("delta", Call("scene.subtract", V("point"), V("start")))],
        A("sub", A("mul", At(V("edge"), C(0)), At(V("delta"), C(1))), A("mul", At(V("edge"), C(1)), At(V("delta"), C(0)))))
    functions["scene.convex"] = {"parameters": ["polygon"], "body": L([("sides", Fold(Range(C(0), Len(V("polygon"))), C([]),
        Concat(V("acc"), Map(V("polygon"), halfplane, "point")), "i"))],
        Both(Q("ge", Len(V("polygon")), C(3)), Q("eq", Len(Filter(V("polygon"), Q("eq", Len(V("item")), C(2)))), Len(V("polygon"))),
            Q("gt", Len(Filter(V("sides"), Q("ne", V("item"), C(0.0)))), C(0)),
            Either(Q("eq", Len(Filter(V("sides"), Q("ge", V("item"), C(0.0)))), Len(V("sides"))),
                   Q("eq", Len(Filter(V("sides"), Q("le", V("item"), C(0.0)))), Len(V("sides"))))))}
    interval = L([("values", Map(V("polygon"), Call("scene.dot", V("axis"), V("item"))))],
        R(minimum=Fold(V("values"), At(V("values"), C(0)), A("min", V("acc"), V("item"))),
          maximum=Fold(V("values"), At(V("values"), C(0)), A("max", V("acc"), V("item")))))
    functions["scene.interval"] = {"parameters": ["polygon", "axis"], "body": interval}
    separation = L([("left", Call("scene.interval", V("a"), V("axis"))), ("right", Call("scene.interval", V("b"), V("axis")))],
        A("max", A("sub", G(V("right"), "/minimum"), G(V("left"), "/maximum")), A("sub", G(V("left"), "/minimum"), G(V("right"), "/maximum"))))
    functions["scene.separation"] = {"parameters": ["a", "b"], "body": Require(Both(Call("scene.convex", V("a")), Call("scene.convex", V("b"))), L([
        ("axes", Concat(Call("scene.axes", V("a")), Call("scene.axes", V("b")))), ("gaps", Map(V("axes"), separation, "axis"))],
        Fold(V("gaps"), At(V("gaps"), C(0)), A("max", V("acc"), V("item")))), "actual-convex-native-polygon-incidence")}
    illuminance = L([("direction", Call("scene.subtract", V("light"), V("sample"))), ("distanceSquared", Call("scene.dot", V("direction"), V("direction")))],
        Require(Both(Q("gt", V("distanceSquared"), C(0.0)), Q("ge", V("intensity"), C(0.0))), A("div", A("mul", V("intensity"), A("max", C(0.0),
            Call("scene.dot", Call("scene.normalize", V("normal")), Call("scene.normalize", V("direction"))))), V("distanceSquared")), "noncoincident-point-light-and-sample"))
    functions["scene.illuminance"] = {"parameters": ["light", "sample", "normal", "intensity"], "body": illuminance}
    functions["scene.cross2"] = {"parameters": ["a", "b"], "body": A("sub", A("mul", At(V("a"), C(0)), At(V("b"), C(1))),
        A("mul", At(V("a"), C(1)), At(V("b"), C(0))))}
    plane = Fold(C([0, 1, 2]), C(0), T(Q("gt", A("abs", At(V("normal"), V("item"))), A("abs", At(V("normal"), V("acc")))), V("item"), V("acc")))
    project2 = lambda point: Map(V("axes"), At(point, V("item")))
    clip = L([("a", At(V("projectedTriangle"), V("edgeIndex"))),
        ("b", At(V("projectedTriangle"), Z("rem", Z("add", V("edgeIndex"), C(1)), C(3)))),
        ("edge", Call("scene.subtract", V("b"), V("a"))),
        ("offset", A("mul", V("orientation"), Call("scene.cross2", V("edge"), Call("scene.subtract", V("projectedOrigin"), V("a"))))),
        ("slope", A("mul", V("orientation"), Call("scene.cross2", V("edge"), V("projectedDirection"))))],
        T(Q("eq", V("slope"), C(0.0)), Merge(V("interval"), R(valid=Both(G(V("interval"), "/valid"), Q("ge", V("offset"), A("neg", V("epsilon")))))),
            L([("crossing", A("div", A("sub", A("neg", V("epsilon")), V("offset")), V("slope")))],
                Merge(V("interval"), R(minimum=T(Q("gt", V("slope"), C(0.0)), A("max", G(V("interval"), "/minimum"), V("crossing")), G(V("interval"), "/minimum")),
                    maximum=T(Q("lt", V("slope"), C(0.0)), A("min", G(V("interval"), "/maximum"), V("crossing")), G(V("interval"), "/maximum")))))))
    functions["scene.coplanar-hit"] = {"parameters": ["origin", "direction", "triangle", "normal", "barycentricTolerance", "startFraction", "endFraction"], "body": L([
        ("drop", plane), ("axes", Filter(C([0, 1, 2]), Q("ne", V("item"), V("drop")))),
        ("projectedTriangle", Map(V("triangle"), project2(V("point")), "point")),
        ("projectedOrigin", project2(V("origin"))), ("projectedDirection", project2(V("direction"))),
        ("signedArea", Call("scene.cross2", Call("scene.subtract", At(V("projectedTriangle"), C(1)), At(V("projectedTriangle"), C(0))),
            Call("scene.subtract", At(V("projectedTriangle"), C(2)), At(V("projectedTriangle"), C(0))))),
        ("orientation", Require(Q("ne", V("signedArea"), C(0.0)), T(Q("gt", V("signedArea"), C(0.0)), C(1.0), C(-1.0)), "nondegenerate-native-occluder")),
        ("epsilon", A("mul", V("barycentricTolerance"), A("abs", V("signedArea")))),
        ("interval", Fold(C([0, 1, 2]), R(minimum=V("startFraction"), maximum=V("endFraction"), valid=C(True)), clip, "edgeIndex", "interval"))],
        Both(G(V("interval"), "/valid"), Q("le", G(V("interval"), "/minimum"), G(V("interval"), "/maximum")),
            Q("lt", G(V("interval"), "/minimum"), V("endFraction")), Q("gt", G(V("interval"), "/maximum"), V("startFraction"))))}
    intersection = L([("u", A("div", Call("scene.dot", V("offset"), V("p")), V("determinant"))),
        ("q", Call("scene.cross", V("offset"), V("edge1"))),
        ("v", A("div", Call("scene.dot", V("direction"), V("q")), V("determinant"))),
        ("t", A("div", Call("scene.dot", V("edge2"), V("q")), V("determinant")))],
        Both(Q("ge", V("u"), A("neg", V("barycentricTolerance"))), Q("ge", V("v"), A("neg", V("barycentricTolerance"))),
            Q("le", A("add", V("u"), V("v")), A("add", C(1.0), V("barycentricTolerance"))),
            Q("gt", V("t"), V("startFraction")), Q("lt", V("t"), V("endFraction"))))
    functions["scene.ray-obstructed"] = {"parameters": ["origin", "target", "triangle", "determinantTolerance", "planeTolerance", "barycentricTolerance", "startFraction", "endFraction"],
        "body": L([("direction", Call("scene.subtract", V("target"), V("origin"))),
            ("edge1", Call("scene.subtract", At(V("triangle"), C(1)), At(V("triangle"), C(0)))),
            ("edge2", Call("scene.subtract", At(V("triangle"), C(2)), At(V("triangle"), C(0)))),
            ("offset", Call("scene.subtract", V("origin"), At(V("triangle"), C(0)))),
            ("p", Call("scene.cross", V("direction"), V("edge2"))), ("determinant", Call("scene.dot", V("edge1"), V("p"))),
            ("normal", Call("scene.cross", V("edge1"), V("edge2")))],
            T(Q("le", A("abs", V("determinant")), V("determinantTolerance")),
                Both(Q("le", A("abs", Call("scene.dot", V("offset"), Call("scene.normalize", V("normal")))), V("planeTolerance")),
                    Call("scene.coplanar-hit", V("origin"), V("direction"), V("triangle"), V("normal"), V("barycentricTolerance"), V("startFraction"), V("endFraction"))),
                intersection))}
    return functions


def operand(value, variable_ids):
    """Resolve an explicitly typed operand without inventing units or frames."""
    if not isinstance(value, dict):
        fail("invalid_scene_operand", "A native scene operand needs an explicit source/variable/value declaration")
    if "variable" in value:
        if value["variable"] not in variable_ids:
            fail("unbound_scene_variable", "Native constraint references an absent owned scalar", variable=value["variable"])
        return At(V("values"), C(variable_ids.index(value["variable"])))
    if "nativeInput" in value:
        return native_input_operand(value)
    if "vector" in value:
        return List(*(operand(child, variable_ids) for child in value["vector"]))
    if "value" in value:
        return C(value["value"])
    if "expression" in value:
        if not isinstance(value["expression"], dict) or not value["expression"].get("op"):
            fail("unmaterialized_scene_operand", "A scene expression must contain an actual owned native term")
        return deepcopy(value["expression"])
    fail("invalid_scene_operand", "Unknown native scene operand source")


def constraint_terms(constraint, variable_ids, *, ratio_target=None, frame_inset=None):
    """Compile actual semantic residuals; all quantities retain their own units."""
    get = lambda name: operand(constraint[name], variable_ids)
    kind = constraint["kind"]
    if kind in ("contact", "vector-equality"):
        return Call("scene.subtract", get("left"), get("right"))
    if kind == "distance-range":
        minimum, maximum = finite(constraint["minimum"]), finite(constraint["maximum"])
        if not 0 <= minimum <= maximum:
            fail("invalid_distance_scope", "Theme distances need ordered nonnegative native bounds")
        return L([("displacement", Call("scene.subtract", get("left"), get("right"))),
            ("distance", A("sqrt", Call("scene.dot", V("displacement"), V("displacement"))))],
            List(A("max", C(0.0), A("sub", C(minimum), V("distance"))),
                A("max", C(0.0), A("sub", V("distance"), C(maximum)))))
    if kind == "point-plane":
        minimum, maximum = finite(constraint["minimum"]), finite(constraint["maximum"])
        if minimum > maximum:
            fail("invalid_plane_contact", "Theme signed plane distances need ordered native bounds")
        return L([("normal", Call("scene.normalize", get("normal"))),
            ("height", Call("scene.dot", Call("scene.subtract", get("point"), get("origin")), V("normal")))],
            List(A("max", C(0.0), A("sub", C(minimum), V("height"))),
                A("max", C(0.0), A("sub", V("height"), C(maximum)))))
    if kind == "direction-alignment":
        minimum, maximum = finite(constraint["minimumRadians"]), finite(constraint["maximumRadians"])
        if not 0 <= minimum <= maximum <= math.pi:
            fail("invalid_direction_scope", "Theme direction alignment needs actual ordered angular limits")
        return L([("cosine", Call("scene.dot", Call("scene.normalize", get("left")), Call("scene.normalize", get("right"))))],
            List(A("max", C(0.0), A("sub", C(math.cos(maximum)), V("cosine"))),
                A("max", C(0.0), A("sub", V("cosine"), C(math.cos(minimum))))))
    if kind == "screen-window":
        window = constraint["window"]
        if len(window) != 4 or any(not math.isfinite(finite(v)) for v in window) or window[0] > window[1] or window[2] > window[3]:
            fail("invalid_native_2D_window", "A direct 2D composition needs actual ordered coordinate intervals")
        return L([("point", get("point"))], Require(Q("eq", Len(V("point")), C(2)), List(
            A("max", C(0.0), A("sub", C(window[0]), At(V("point"), C(0)))),
            A("max", C(0.0), A("sub", At(V("point"), C(0)), C(window[1]))),
            A("max", C(0.0), A("sub", C(window[2]), At(V("point"), C(1)))),
            A("max", C(0.0), A("sub", At(V("point"), C(1)), C(window[3])))), "direct-native-2D-composition-coordinate"))
    if kind in ("semantic-equality", "semantic-membership", "semantic-distinct"):
        if kind == "semantic-equality":
            condition = Q("eq", get("left"), get("right"))
        elif kind == "semantic-membership":
            condition = Q("in", get("value"), get("permitted"))
        else:
            condition = Q("eq", Len({"op": "unique", "value": get("values")}), Len(get("values")))
        if constraint["obligation"] == "prohibited":
            condition = {"op": "not", "value": condition}
        return List(T(condition, C(0.0), C(1.0)))
    if kind == "scalar-range":
        if finite(constraint["minimum"]) > finite(constraint["maximum"]):
            fail("empty_native_interval", "A Theme scalar interval has incompatible lower/upper obligations")
        value = get("quantity")
        return List(A("max", C(0.0), A("sub", C(finite(constraint["minimum"])), value)),
                    A("max", C(0.0), A("sub", value, C(finite(constraint["maximum"])))))
    if kind == "projected-point":
        window = constraint["window"]
        if len(window) != 4 or any(not math.isfinite(finite(v)) for v in window) or window[0] > window[1] or window[2] > window[3]:
            fail("invalid_projection_window", "Theme framing requires its actual ordered screen-coordinate intervals")
        projection = Call("scene.project", get("camera"), get("point"), C(constraint["depthSign"]), C(constraint["minimumDepth"]))
        if constraint["depthSign"] not in (-1, 1) or finite(constraint["minimumDepth"]) <= 0:
            fail("invalid_camera_depth_scope", "Theme projection needs its actual positive minimum depth and signed camera halfspace")
        return L([("projection", projection), ("projected", G(V("projection"), "/screen"))], List(
                A("max", C(0.0), A("sub", C(window[0]), At(V("projected"), C(0)))),
                A("max", C(0.0), A("sub", At(V("projected"), C(0)), C(window[1]))),
                A("max", C(0.0), A("sub", C(window[2]), At(V("projected"), C(1)))),
                A("max", C(0.0), A("sub", At(V("projected"), C(1)), C(window[3]))),
                A("div", G(V("projection"), "/depthResidual"), C(constraint["minimumDepth"]))))
    if kind in ("projected-bounds", "projected-hierarchy"):
        return camera_residual(constraint, get, inset=frame_inset)
    if kind == "depth-order":
        return List(A("max", C(0.0), A("sub", C(finite(constraint["margin"])), A("sub", get("back"), get("front")))))
    if kind in ("viewing-angle", "eye-line"):
        if not 0 <= finite(constraint["maximumRadians"]) <= math.pi:
            fail("invalid_viewing_angle", "A native viewing-angle envelope must lie in the declared [0, pi] angular domain")
        cosine = math.cos(finite(constraint["maximumRadians"]))
        target = Call("scene.normalize", Call("scene.subtract", get("target"), get("origin")))
        return List(A("max", C(0.0), A("sub", C(cosine), Call("scene.dot", Call("scene.normalize", get("direction")), target))))
    if kind == "convex-screen-separation":
        return List(A("max", C(0.0), A("sub", C(finite(constraint["margin"])), Call("scene.separation", get("left"), get("right")))))
    if kind == "light-ratio":
        key = Call("scene.illuminance", get("keyPosition"), get("sample"), get("normal"), get("keyCandela"))
        fill = Call("scene.illuminance", get("fillPosition"), get("sample"), get("normal"), get("fillCandela"))
        minimum_fill = finite(constraint["minimumFillLux"])
        if minimum_fill <= 0:
            fail("invalid_light_ratio", "An actual light ratio requires a declared positive fill illumination domain")
        if not 0 <= finite(constraint["minimum"]) <= finite(constraint["maximum"]):
            fail("invalid_light_ratio", "Actual nonnegative key/fill illumination intervals must be ordered")
        lower = C(finite(constraint["minimum"])) if ratio_target is None else ratio_target
        upper = C(finite(constraint["maximum"])) if ratio_target is None else ratio_target
        return L([("fill", fill), ("ratio", A("div", key, A("max", V("fill"), C(minimum_fill))))], List(
            A("max", C(0.0), A("sub", lower, V("ratio"))),
            A("max", C(0.0), A("sub", V("ratio"), upper)),
            A("div", A("max", C(0.0), A("sub", C(minimum_fill), V("fill"))), C(minimum_fill))))
    if kind == "ray-visibility":
        tolerances = [finite(constraint[name]) for name in ("determinantTolerance", "planeTolerance", "barycentricTolerance", "startFraction", "endFraction")]
        if any(value < 0 for value in tolerances[:3]) or not 0 <= tolerances[3] < tolerances[4] <= 1:
            fail("invalid_visibility_scope", "Native visibility requires explicit ray intervals and geometric tolerance units")
        return Map(get("triangles"), T(Call("scene.ray-obstructed", get("origin"), get("target"), V("triangle"), *(C(value) for value in tolerances)), C(1.0), C(0.0)), "triangle")
    if kind == "predicate":
        condition = get("condition")
        if constraint["obligation"] == "prohibited":
            condition = {"op": "not", "value": condition}
        return List(T(condition, C(0.0), C(1.0)))
    if kind == "owned-residual":
        return get("residual")
    fail("unsupported_native_constraint", "Theme constraint has no implemented native residual", kind=kind)


def _measured_activation(declaration, inputs, identity):
    """Activation is a pinned observation, never a caller or solver knob."""
    if declaration is None:
        return C(True)
    if (not isinstance(declaration, dict) or set(declaration) != {"nativeInput", "equals"}
            or not isinstance(declaration["nativeInput"], str) or type(declaration["equals"]) is not bool):
        fail("untyped_Theme_activation", "Theme activation needs a typed measured Boolean", identity=identity)
    source = inputs.get(declaration["nativeInput"], {})
    if source.get("valueType") != "boolean" or source.get("shape", []) or source.get("required", True) is not True:
        fail("unbound_Theme_activation", "Activation needs a required independently bound scalar Boolean", identity=identity)
    return Q("eq", native_input_operand({"nativeInput": declaration["nativeInput"]}), C(declaration["equals"]))


def compile_solver(prefix, construction, functions, *, live_ratios=None, live_framing=None, activation_rules=None):
    """Feasibility-first bounded Gauss–Newton with guarded soft improvement.

    A failed or truncated local solve is explicitly unresolved. It never proves
    global infeasibility or permits a soft objective to erase a hard obligation.
    """
    # The generic solver always uses a vector product for the normal
    # equations, including when a receiver supplies all its own residuals.
    if "scene.dot" not in functions:
        functions["scene.dot"] = scene_math()["scene.dot"]
    variables = keyed(construction["variables"])
    native_inputs = compile_native_inputs(prefix, construction, functions)
    def check_operands(value):
        if isinstance(value, list):
            for child in value:
                check_operands(child)
        elif isinstance(value, dict):
            if value.get("op") == "const":
                return
            if "nativeInput" in value and value["nativeInput"] not in native_inputs:
                fail("unbound_Theme_native_operand", "A native constraint references an undeclared source binding", input=value["nativeInput"])
            for child in value.values():
                check_operands(child)
    check_operands(construction["constraints"])
    names = sorted(variables)
    constraints = keyed(construction["constraints"])
    policy = construction["solver"]
    for name, variable in variables.items():
        if not variable.get("units") or not variable.get("frame") or finite(variable["step"]) <= 0 or finite(variable["minimum"]) > finite(variable["maximum"]):
            fail("invalid_scene_variable", "Native scene variable lacks bounds, physical scope or a differentiation step", variable=name)
        if not isinstance(variable.get("initial"), dict) or not variable["initial"].get("op"):
            fail("unmaterialized_scene_variable", "Native initial value must be an actual owned expression", variable=name)
    for field in ("iterations", "lineSearchSteps"):
        if type(policy[field]) is not int or policy[field] <= 0:
            fail("invalid_scene_solver", "Theme solver needs explicit positive bounded iteration counts", field=field)
    if finite(policy["damping"]) <= 0 or finite(policy["stepTolerance"]) < 0:
        fail("invalid_scene_solver", "Theme solver damping/tolerance is outside its numeric domain")
    rows = []
    for identity, constraint in constraints.items():
        if constraint.get("obligation") not in ("mandatory", "prohibited", "preferred", "optional") or not constraint.get("authority") or not constraint.get("scope"):
            fail("unscoped_theme_constraint", "A native construction constraint needs actual authority, scope and obligation", constraint=identity)
        if constraint["obligation"] == "prohibited" and constraint["kind"] not in ("predicate", "semantic-equality", "semantic-membership", "semantic-distinct") and constraint.get("interpretation") != "admissible-complement":
            fail("ambiguous_prohibited_geometry", "A prohibited geometric rule must explicitly encode its admissible complement, rather than enforce the prohibited condition", constraint=identity)
        components = constraint.get("components")
        for component in components or [constraint]:
            if not component.get("units") or not component.get("frame") or finite(component["scale"]) <= 0 or finite(component["tolerance"]) < 0 or finite(component["weight"]) <= 0:
                fail("invalid_theme_residual", "Constraint scale, tolerance, weight or units are absent/invalid", constraint=identity)
        if constraint["kind"] in ("projected-point", "projected-bounds", "projected-hierarchy", "light-ratio") and not components:
            fail("untyped_mixed_residual", "Projection/illumination constraints require explicit per-component units, scales and tolerances", constraint=identity)
        if constraint["kind"] == "projected-point" and (len(components) != 5 or finite(components[4]["tolerance"]) >= 1):
            fail("invalid_projection_depth_tolerance", "A projection constraint must retain its positive camera halfspace independently of screen tolerances", constraint=identity)
        camera = {"projected-bounds": (7, (6,)), "projected-hierarchy": (5, (3, 4))}
        if constraint["kind"] in camera:
            count, depth = camera[constraint["kind"]]
            if len(components) != count or any(finite(components[i]["tolerance"]) >= 1 for i in depth):
                fail("invalid_projection_depth_tolerance", "Camera residuals require separate positive-depth verification", constraint=identity)
            # Do not let a tolerance turn a degenerate reference footprint or
            # an invisible point into a declared visible participant.
            extent = (constraint["minimumSpan"] if constraint["kind"] == "projected-bounds"
                      else [constraint["minimumReferenceArea"]])
            offset = 4 if constraint["kind"] == "projected-bounds" else 2
            if any(finite(components[i + offset]["tolerance"]) >= finite(value) for i, value in enumerate(extent)):
                fail("invalid_projection_extent_tolerance", "A screen extent must stay strictly positive", constraint=identity)
        target = (At(G(V("state"), "/lightTargets"), C(live_ratios[identity]))
                  if live_ratios and identity in live_ratios else None)
        inset = (At(G(V("state"), "/frameInsets"), C(live_framing[identity]))
                 if live_framing and identity in live_framing else None)
        residual = constraint_terms(constraint, names, ratio_target=target, frame_inset=inset)
        activation = constraint.get("activation")
        if activation is not None:
            if not components:
                fail("untyped_Theme_activation_residual", "A conditional relationship must keep fixed residual incidence", constraint=identity)
            # Do not evaluate an inapplicable relationship's operands.
            residual = T(V("applicable"), residual, C([0.0] * len(components)))
        parameters = At(C(components), V("index")) if components else C(constraint)
        scaled = Map(V("residual"), A("mul", A("div", V("item"), G(parameters, "/scale")), A("sqrt", G(parameters, "/weight"))))
        satisfied = Q("eq", Len(Filter(Map(V("residual"), Q("le", A("abs", V("item")), G(parameters, "/tolerance"))), V("item"))), Len(V("residual")))
        if components:
            scaled = Require(Q("eq", Len(V("residual")), C(len(components))), scaled, "typed-native-residual-component-count")
        bindings = ([] if activation is None else [("applicable", _measured_activation(activation, native_inputs, identity))])
        bindings.append(("residual", residual))
        rows.append(L(bindings, R(id=C(identity), raw=V("residual"),
            values=scaled,
            hard=C(constraint["obligation"] in ("mandatory", "prohibited")),
            satisfied=satisfied, units=C([row["units"] for row in components] if components else constraint["units"]),
            frame=C([row["frame"] for row in components] if components else constraint["frame"]), authority=C(constraint["authority"]), scope=C(constraint["scope"]),
            **({"applicable": V("applicable"), "activation": C(activation)} if activation is not None else {}))))
    factor = lambda hard: Fold(Filter(V("rows"), Q("eq", G(V("item"), "/hard"), C(hard))), C([]),
        Concat(V("acc"), Map(G(V("item"), "/values"), A("mul", V("component"), V("component")), "component")))
    rules = activation_rules or {}
    active = {key: _measured_activation(rule.get("activation"), native_inputs, key) for key, rule in rules.items()}
    dependencies = [
        Either({"op": "not", "value": active[key]}, active[parent])
        for key, rule in rules.items() for parent in rule.get("dependencies", ())
        if rules[parent].get("activation") is not None
    ]
    supplied_rows = (Require(Both(*dependencies), List(*rows), "Theme-measured-applicability-dependency-conflict")
                     if dependencies else List(*rows))
    functions[prefix + "/evaluate"] = {"parameters": ["values", "state", "context"], "body": L([
        ("rows", supplied_rows), ("hardFactors", factor(True)), ("softFactors", factor(False))],
        R(rows=V("rows"), hardValid=Q("eq", Len(Filter(V("rows"), Both(G(V("item"), "/hard"), {"op": "not", "value": G(V("item"), "/satisfied")}))), C(0)),
          hardFactors=V("hardFactors"), softFactors=V("softFactors"),
          hardCost=G({"op": "numeric.sum", "values": V("hardFactors")}, "/value"),
          softCost=G({"op": "numeric.sum", "values": V("softFactors")}, "/value")))}
    flatten = Fold(Filter(G(V("evaluation"), "/rows"), Either(V("softPhase"), G(V("item"), "/hard"))), C([]), Concat(V("acc"), G(V("item"), "/values")))
    functions[prefix + "/residual"] = {"parameters": ["values", "state", "context", "softPhase"], "body": L([
        ("evaluation", Call(prefix + "/evaluate", V("values"), V("state"), V("context")))], flatten)}
    minimum = C([variables[name]["minimum"] for name in names])
    maximum = C([variables[name]["maximum"] for name in names])
    steps = C([variables[name]["step"] for name in names])
    shifted = lambda sign: Map(Range(C(0), C(len(names))), A("min", At(maximum, V("j")), A("max", At(minimum, V("j")),
        A("add", At(V("values"), V("j")), T(Q("eq", V("j"), V("column")), A("mul", C(sign), At(steps, V("j"))), C(0.0))))), "j")
    # A geometric domain rejection is not a malformed program or exhausted
    # resource grant. Pure owned predicates can reject a finite-difference side
    # or line-search candidate while the real remaining search continues.
    difference = L([
        ("a", {"op": "attempt", "value": Call(prefix + "/residual", V("plus"), V("state"), V("context"), V("softPhase"))}),
        ("b", {"op": "attempt", "value": Call(prefix + "/residual", V("minus"), V("state"), V("context"), V("softPhase"))})],
        Require(Either(G(V("a"), "/accepted"), G(V("b"), "/accepted")), L([
            ("high", T(G(V("a"), "/accepted"), G(V("a"), "/value"), V("residual"))),
            ("low", T(G(V("b"), "/accepted"), G(V("b"), "/value"), V("residual"))),
            ("extent", A("sub", T(G(V("a"), "/accepted"), At(V("plus"), V("column")), At(V("values"), V("column"))),
                T(G(V("b"), "/accepted"), At(V("minus"), V("column")), At(V("values"), V("column")))))],
            Require(Both(Q("ne", V("extent"), C(0.0)), Q("eq", Len(V("high")), Len(V("residual"))), Q("eq", Len(V("low")), Len(V("residual")))),
                R(values=Map(Range(C(0), Len(V("residual"))), A("div", A("sub", At(V("high"), V("row")), At(V("low"), V("row"))), V("extent")), "row"),
                    coordinate=V("column"), high=V("plus"), low=V("minus"), highAccepted=G(V("a"), "/accepted"), lowAccepted=G(V("b"), "/accepted"),
                    highFailure=G(V("a"), "/error"), lowFailure=G(V("b"), "/error")), "fixed-native-residual-incidence")),
            "both-local-difference-sides-violate-the-owned-native-domain"))
    column = L([("plus", shifted(1.0)), ("minus", shifted(-1.0)),
        ("extent", A("sub", At(V("plus"), V("column")), At(V("minus"), V("column"))))],
        T(Q("eq", V("extent"), C(0.0)), R(values=Map(V("residual"), C(0.0)), coordinate=V("column"), fixed=C(True)), difference))
    hessian = Map(Range(C(0), C(len(names))), Map(Range(C(0), C(len(names))), A("add", Call("scene.dot", At(V("jacobian"), V("row")), At(V("jacobian"), V("column"))),
        T(Q("eq", V("row"), V("column")), C(policy["damping"]), C(0.0))), "column"), "row")
    right = Map(V("jacobian"), A("neg", Call("scene.dot", V("item"), V("residual"))))
    trial_values = Map(Range(C(0), C(len(names))), A("min", At(maximum, V("j")), A("max", At(minimum, V("j")),
        A("add", At(V("values"), V("j")), A("mul", A("pow", C(0.5), V("line")), At(V("delta"), V("j")))))), "j")
    improves = lambda factors: Q("lt", {"op": "numeric.compare-sums", "left": G(V("candidateEvaluation"), "/" + factors), "right": G(V("previous"), "/" + factors)}, C(0))
    acceptable = T(G(V("previous"), "/hardValid"), Both(G(V("candidateEvaluation"), "/hardValid"), improves("softFactors")),
        Either(G(V("candidateEvaluation"), "/hardValid"), improves("hardFactors")))
    line_candidate = L([("candidateValues", trial_values), ("candidate", {"op": "attempt",
        "value": Call(prefix + "/evaluate", V("candidateValues"), V("state"), V("context"))})],
        T(G(V("candidate"), "/accepted"), L([("candidateEvaluation", G(V("candidate"), "/value"))],
            T(acceptable, Merge(V("lineSearch"), R(choice=R(values=V("candidateValues"), evaluation=V("candidateEvaluation")))),
                Merge(V("lineSearch"), R(rejected=Concat(G(V("lineSearch"), "/rejected"), List(R(level=V("line"), values=V("candidateValues"),
                    reason=C("no-feasibility-preserving-objective-improvement"), evaluation=V("candidateEvaluation")))))))),
            Merge(V("lineSearch"), R(rejected=Concat(G(V("lineSearch"), "/rejected"), List(R(level=V("line"), values=V("candidateValues"),
                reason=C("owned-native-domain-predicate"), failure=G(V("candidate"), "/error"))))))))
    line_search = G({"op": "iterate", "initial": R(choice=C(None), rejected=C([])),
        "condition": Q("eq", G(V("lineSearch"), "/choice"), C(None)), "body": line_candidate,
        "maximum": C(policy["lineSearchSteps"]), "stateName": "lineSearch", "indexName": "line"}, "/state")
    step = L([("values", G(V("iterate"), "/values")), ("previous", G(V("iterate"), "/evaluation")),
        ("softPhase", G(V("previous"), "/hardValid")), ("residual", Call(prefix + "/residual", V("values"), V("state"), V("context"), V("softPhase"))),
        ("differences", Map(Range(C(0), C(len(names))), column, "column")), ("jacobian", Map(V("differences"), G(V("item"), "/values"))),
        # Diagonal equilibration of the same damped system: normalized
        # contacts and inactive coordinates otherwise differ by many orders
        # of magnitude. Restore the original-space delta, without changing
        # any residual, constraint, damping, or solver tolerance.
        ("hessian", hessian), ("right", right),
        ("scale", Map(Range(C(0), C(len(names))), A("sqrt", At(At(V("hessian"), V("diag")), V("diag"))), "diag")),
        ("scaledMatrix", Map(Range(C(0), C(len(names))), Map(Range(C(0), C(len(names))),
            A("div", At(At(V("hessian"), V("row")), V("column")), A("mul", At(V("scale"), V("row")), At(V("scale"), V("column")))), "column"), "row")),
        ("scaledRight", Map(Range(C(0), C(len(names))), A("div", At(V("right"), V("row")), At(V("scale"), V("row"))), "row")),
        ("scaledDelta", {"op": "linear.solve", "matrix": V("scaledMatrix"), "right": V("scaledRight")}),
        ("delta", Map(Range(C(0), C(len(names))), A("div", At(V("scaledDelta"), V("row")), At(V("scale"), V("row"))), "row")),
        ("lineSearch", line_search), ("chosen", G(V("lineSearch"), "/choice")),
        ("trace", Concat(G(V("iterate"), "/trace"), List(R(iteration=G(V("iterate"), "/iterations"), differenceWitnesses=V("differences"),
            rejectedCandidates=G(V("lineSearch"), "/rejected"), proposedDelta=V("delta"), accepted=Q("ne", V("chosen"), C(None))))))],
        T(Q("eq", V("chosen"), C(None)), Merge(V("iterate"), R(stopped=C(True), reason=C("no-admitted-local-step"), trace=V("trace"))),
            Merge(V("chosen"), R(stopped=Q("le", A("sqrt", Call("scene.dot", V("delta"), V("delta"))), C(policy["stepTolerance"])),
                reason=C("numerical-step-limit"), trace=V("trace"), iterations=Z("add", G(V("iterate"), "/iterations"), C(1))))))
    guarded_step = L([("attempt", {"op": "attempt", "value": step})], T(G(V("attempt"), "/accepted"), G(V("attempt"), "/value"),
        Merge(V("iterate"), R(stopped=C(True), reason=C("local-owned-domain-boundary"),
            trace=Concat(G(V("iterate"), "/trace"), List(R(iteration=G(V("iterate"), "/iterations"), failure=G(V("attempt"), "/error"))))))))
    initial = List(*(Require(Both(Q("ge", variables[name]["initial"], C(variables[name]["minimum"])), Q("le", variables[name]["initial"], C(variables[name]["maximum"]))),
        variables[name]["initial"], "initial-native-variable-within-declared-scope") for name in names))
    solve = L([("initial", initial), ("evaluation", Call(prefix + "/evaluate", V("initial"), V("state"), V("context")))],
        G({"op": "iterate", "initial": R(values=V("initial"), evaluation=V("evaluation"), iterations=C(0), trace=C([]), stopped=C(not names), reason=C("iteration-budget")),
            "condition": {"op": "not", "value": G(V("iterate"), "/stopped")}, "body": guarded_step,
            "maximum": C(policy["iterations"]), "stateName": "iterate", "indexName": "iteration"}, "/state"))
    # Native task owners retain this exact numerical state between admitted
    # activations. Advancing one iteration uses the same feasibility checks,
    # finite differences and line search as the ordinary complete solve.
    functions[prefix + "/begin-bound"] = {"parameters": ["state", "context"], "body": L([
        ("initial", deepcopy(initial)), ("evaluation", Call(prefix + "/evaluate", V("initial"), V("state"), V("context")))],
        R(values=V("initial"), evaluation=V("evaluation"), iterations=C(0), trace=C([]), stopped=C(not names), reason=C("iteration-budget")))}
    functions[prefix + "/step-bound"] = {"parameters": ["state", "context", "iterate"], "body": Require(Both(
        Q("eq", Len(G(V("iterate"), "/values")), C(len(names))), Q("ge", G(V("iterate"), "/iterations"), C(0)),
        Q("lt", G(V("iterate"), "/iterations"), C(policy["iterations"])), {"op": "not", "value": G(V("iterate"), "/stopped")}),
        deepcopy(guarded_step), "actual-retained-native-numerical-step-domain")}
    materialize = construction["materialize"]
    if not isinstance(materialize, dict) or not materialize.get("op"):
        fail("unmaterialized_scene", "A Theme construction must own its actual native state materialization program")
    functions[prefix + "/materialize"] = {"parameters": ["values", "state", "context"], "body": deepcopy(materialize)}
    result = L([("solution", G(V("attempt"), "/value"))],
        R(native=Call(prefix + "/materialize", G(V("solution"), "/values"), V("state"), V("context")),
          parameters=Obj(Map(C(list(enumerate(names))), List(At(V("item"), C(1)), At(G(V("solution"), "/values"), At(V("item"), C(0)))))),
          units=C({name: {"units": value["units"], "frame": value["frame"]} for name, value in variables.items()}),
          verification=G(V("solution"), "/evaluation"), iterations=G(V("solution"), "/iterations"), numericalTrace=G(V("solution"), "/trace"), stoppingReason=G(V("solution"), "/reason"),
          state=T(G(G(V("solution"), "/evaluation"), "/hardValid"), C("native-hard-obligations-satisfied"), C("unresolved-continuous-construction")),
          nativeInputs=G(V("state"), "/nativeInputs", C({})),
          globalInfeasibilityProved=C(False), numericalMethod=C("bounded-feasibility-first-Gauss-Newton-with-guarded-soft-steps")))
    functions[prefix + "/finish-bound"] = {"parameters": ["state", "context", "solution"], "body": deepcopy(result["body"])}
    functions[prefix + "/solve-bound"] = {"parameters": ["state", "context"], "body": L([("attempt", {"op": "attempt", "value": solve})],
        T(G(V("attempt"), "/accepted"), result, R(native=C(None), verification=C(None), state=C("unresolved-continuous-construction"),
            failure=G(V("attempt"), "/error"), originalState=V("state"), nativeInputs=G(V("state"), "/nativeInputs", C({})),
            globalInfeasibilityProved=C(False), numericalMethod=C("rejected-owned-initial-domain"))))}
    functions[prefix + "/solve"] = {"parameters": ["state", "context"], "body": L([
        ("bound", Call(prefix + "/bind-native-inputs", V("state"), V("context")))],
        T(G(V("bound"), "/ready"), Call(prefix + "/solve-bound", G(V("bound"), "/state"), V("context")),
            R(native=C(None), verification=C(None), state=C("unresolved-native-inputs"),
                nativeInputs=G(V("bound"), "/inputs"), missingInputs=G(V("bound"), "/unresolved"),
                originalState=V("state"), globalInfeasibilityProved=C(False), numericalMethod=C("native-evidence-required-before-solving"))))}


def compile_support(prefix, construction, slots, functions):
    support = construction["support"]
    roots, required = support["rootRoles"], support["requiredRoles"]
    if any(role not in slots for role in (*roots, *required)) or required and not roots:
        fail("unbound_Theme_support", "Theme support roots/requirements must refer to actual declared roles")
    semantics = support["relations"]
    if required and not semantics:
        fail("unmaterialized_Theme_support", "Theme support connectivity needs actual typed relation incidence")
    reference = lambda value: T(Both(Q("ne", G(value, "/namespace", C(None)), C(None)), Q("ne", G(value, "/revision", C(None)), C(None))),
        R(namespace=G(value, "/namespace"), revision=G(value, "/revision"), object=G(value, "/object")), G(value, "/object", value))
    role_objects = lambda roles: Fold(C(roles), C([]), Concat(V("acc"), Map(T(Q("in", V("role"), {"op": "keys", "value": G(V("state"), "/bindings")}),
        At(G(V("state"), "/bindings"), V("role")), C([])),
        reference(G(V("item"), "/candidate/object")))), "role")
    edges = Fold(Entries(G(G(V("state"), "/native"), "/relations", C({}))), C([]), L([
        ("relation", G(At(V("entry"), C(1)), "/payload", At(V("entry"), C(1))))],
        Concat(V("acc"), Map(Filter(C(semantics), Q("eq", G(V("item"), "/type"), G(V("relation"), "/type"))),
            R(source=At(G(V("relation"), "/ports"), G(V("kind"), "/from")), target=At(G(V("relation"), "/ports"), G(V("kind"), "/to")),
              relation=At(V("entry"), C(0))), "kind"))), "entry")
    closure = Fold(Range(C(0), Z("add", Len(V("edges")), C(1))), V("roots"), {"op": "unique", "value": Concat(V("reachable"),
        Map(Filter(V("edges"), Q("in", reference(G(V("edge"), "/source")), V("reachable")), "edge"), reference(G(V("edge"), "/target")), "edge"))}, "pass", "reachable")
    additional = support.get("additionalPredicate", C(True))
    if not isinstance(additional, dict) or not additional.get("op"):
        fail("unmaterialized_Theme_support", "Additional support obligations need an actual owned predicate")
    functions[prefix + "/support"] = {"parameters": ["state", "context"], "body": L([
        ("roots", role_objects(roots)), ("required", role_objects(required)), ("edges", edges), ("reachable", closure)],
        R(valid=Both(Q("eq", Len(Filter(V("required"), Q("in", V("item"), V("reachable")))), Len(V("required"))), deepcopy(additional)),
          roots=V("roots"), required=V("required"), reachable=V("reachable"), relations=Map(V("edges"), G(V("item"), "/relation")),
          scope=C(support["scope"]))) }


def compile_authority(prefix, construction, functions):
    """Keep every foreign subject's pinned canonical verification operative.

    A source-bound check invokes the independently owned declared verifier. Its
    native request and accepted result field are actual contract metadata; a
    Theme cannot replace that verification with a caller-provided success flag.
    """
    checks = keyed(construction["authorityChecks"])
    rows = []
    for identity, check in sorted(checks.items()):
        if not isinstance(check.get("request"), dict) or not check["request"].get("op") or not check.get("acceptedRole"):
            fail("unimplemented_Theme_authority", "A Theme subject authority check needs its actual native invocation and accepted output role", check=identity)
        rows.append(L([("request", deepcopy(check["request"]))], Require(Both(
            Q("ne", G(V("request"), "/namespace", C(None)), C(None)), Q("ne", G(V("request"), "/revision", C(None)), C(None)),
            Q("ne", G(V("request"), "/operation", C(None)), C(None))), L([
                ("answer", {"op": "native.invoke", "request": V("request")})],
            R(id=C(identity), namespace=G(V("request"), "/namespace"), revision=G(V("request"), "/revision"),
              operation=G(V("request"), "/operation"), result=G(V("answer"), "/result"),
              accepted=Q("eq", At(G(V("answer"), "/result"), C(check["acceptedRole"])), C(True)))), "pinned-independent-subject-verification")))
    candidates = Fold(Entries(G(V("state"), "/bindings")), C([]), Concat(V("acc"), Map(At(V("item"), C(1)), G(V("binding"), "/candidate"), "binding")))
    foreign = Filter(V("candidates"), Q("ne", G(V("candidate"), "/authority"), V("authority")), "candidate")
    covered = L([("handle", G(V("candidate"), "/object"))], Q("gt", Len(Filter(V("checks"), Both(
        Q("eq", G(V("check"), "/namespace"), G(V("handle"), "/namespace")),
        Q("eq", G(V("check"), "/revision"), G(V("handle"), "/revision")),
        Q("in", G(V("check"), "/id"), G(V("candidate"), "/authorityChecks")), G(V("check"), "/accepted")), "check")), C(0)))
    functions[prefix + "/authority"] = {"parameters": ["solution", "state", "context", "authority"], "body": L([
        ("checks", List(*rows)), ("candidates", candidates), ("foreign", foreign)],
        R(accepted=Both(Q("eq", Len(Filter(V("checks"), G(V("item"), "/accepted"))), Len(V("checks"))),
            Q("eq", Len(Filter(V("foreign"), covered, "candidate")), Len(V("foreign")))),
          checks=V("checks"), independentlyPinnedSubjects=Map(V("foreign"), G(V("item"), "/object")),
          canonicalMutation=C(False)))}


def _live_scene_policies(rules, constraints, bindings, *, framing=True):
    """Late-bind explicitly linked parameters from the resolved signed version.

    Only listed, same-authority residuals can change, inside their original
    compiled domain. The caller cannot supply a replacement rule or scenario.
    """
    live = {"ratio": {}, "frameInset": {}}
    targets = {"ratio": [], "frameInset": []}
    changed, guards = [], []
    actual = G(V("resolved"), "/rules")
    for identity, rule in rules.items():
        variation = rule.get("variation", {})
        linked = bindings.get(identity, ())
        if not linked:
            continue
        rows = [constraints.get(name, {}) for name in linked]
        if any(row.get("obligation") != rule.get("obligation")
               or row.get("authority") != rule.get("authority")
               or row.get("scope") != rule.get("scope") for row in rows):
            continue
        parameter = None
        values = rule.get("parameters", {})
        policies = variation.get("parameters", {})
        if (rule.get("obligation") == "preferred" and "ratio" in values
                and all(row.get("kind") == "light-ratio" and
                        row.get("minimum") == row.get("maximum") == values["ratio"] for row in rows)):
            parameter = "ratio"
        elif (framing and rule.get("obligation") in ("mandatory", "preferred")
                and "frameInset" in values and all(row.get("kind") == "projected-bounds"
                and row.get("frameInset") == values["frameInset"] for row in rows)):
            parameter = "frameInset"
        if parameter is None or policies.get(parameter, {}).get("mode") != "range":
            continue
        allowed = policies[parameter]
        lo, hi, original = finite(allowed["minimum"]), finite(allowed["maximum"]), finite(values[parameter])
        if not lo <= original <= hi:
            fail("invalid_Theme_live_parameter", "A live Theme parameter must start inside its authored range", rule=identity)
        if parameter == "frameInset":
            if not 0 <= lo <= hi < 0.5:
                fail("invalid_Theme_frame_envelope", "A live framing inset needs a usable camera window", rule=identity)
            # Refuse an envelope whose extreme cannot fit its own fixed
            # minimum spans, even before any particular cast is selected.
            for row in rows:
                camera_residual({**row, "frameInset": hi}, lambda _: C(None))
        for name in linked:
            if name in live[parameter]:
                fail("ambiguous_Theme_live_policy", "One construction residual cannot follow two rule authorities")
            live[parameter][name] = identity
        current = At(actual, C(identity))
        value = G(current, "/parameters/" + parameter)
        def narrow(original, path):
            low, high = (A("add", G(current, path + "/" + key), C(0.0)) for key in ("minimum", "maximum"))
            guards.extend([Q("ge", low, C(finite(original["minimum"]))),
                           Q("le", high, C(finite(original["maximum"]))), Q("le", low, high)])
            # Preserve exact JSON numerics in the rule equality check.
            return Merge(C(original), R(minimum=G(current, path + "/minimum"), maximum=G(current, path + "/maximum")))
        limits = narrow(allowed, "/variation/parameters/" + parameter)
        outer = narrow(variation, "/variation") if variation.get("mode") == "range" else C(variation)
        guards.extend([Q("ge", A("add", value, C(0.0)), G(limits, "/minimum")),
                       Q("le", A("add", value, C(0.0)), G(limits, "/maximum"))])
        targets[parameter].append(List(C(identity), value))
        changed.append(List(C(identity), Merge(C(rule), R(
            parameters=Merge(C(values), R(**{parameter: value})),
            variation=Merge(outer, R(parameters=Merge(C(policies), R(**{parameter: limits}))))))))
    expected = Merge(C(rules), Obj(List(*changed))) if changed else C(rules)
    equality = Q("eq", actual, expected)
    return live, {k: Obj(List(*v)) if v else C({}) for k, v in targets.items()}, Both(equality, *guards) if guards else equality


def _live_light_policy(rules, constraints, bindings):
    """Compatibility entry for independent preferred-light studies."""
    live, targets, guard = _live_scene_policies(rules, constraints, bindings, framing=False)
    return live["ratio"], targets["ratio"], guard


def compile_theme_construction(theme, profile_id, *, task_operation=None):
    """Emit typed guarded forward search and the Theme's own geometric solves."""
    functions = {**theme_program_functions(), **scene_math()}
    dispatch = Require(C(False), C(None), "unknown-complete-Theme-version")
    resolved_versions = resolve_theme(theme)
    from .knowledge_theme_composition import authored_composition
    for version_id, version in reversed(sorted(keyed(theme["versions"]).items())):
        composition = authored_composition(version.get("composition"))
        context = I("/context") if composition is None else Merge(I("/context"), R(themeComposition=C(composition)))
        construction = version.get("construction")
        if not construction:
            fail("unacquired_Theme_construction", "Each complete Theme version needs its actual guarded native scene construction grammar", version=version_id)
        constraints = keyed(construction["constraints"])
        rule_bindings = construction["ruleBindings"]
        for rule_id, rule in resolved_versions[version_id]["rules"].items():
            if rule.get("obligation") not in ("mandatory", "prohibited"):
                continue
            bound = rule_bindings.get(rule_id, ())
            if not bound or any(identity not in constraints for identity in bound):
                fail("unimplemented_Theme_obligation", "An actual mandatory/prohibited Theme rule has no native construction residual", version=version_id, rule=rule_id)
            for identity in bound:
                row = constraints[identity]
                if (row["authority"] != rule["authority"] or row["scope"] != rule["scope"]
                        or row["obligation"] != rule["obligation"] or row.get("activation") != rule.get("activation")):
                    fail("Theme_constraint_authority_mismatch", "A rule's actual native residual must retain its scope, obligation and independent authority", version=version_id, rule=rule_id, constraint=identity)
        # A version can own actual drawable/renderable state, rather than a
        # vaguely shaped conditioning record. The consumer still validates
        # and renders that state against its own native media contract.
        realization = construction.get("directRealization")
        if realization not in (None, "drawing", "physical-scene"):
            fail("unsupported_theme_realization", "Unknown owned Theme realization medium", version=version_id)
        prefix = "theme.scene/" + version_id
        live, targets, rules_current = _live_scene_policies(
            resolved_versions[version_id]["rules"], constraints, rule_bindings)
        compile_solver(prefix, construction, functions, live_ratios=live["ratio"], live_framing=live["frameInset"],
                       activation_rules=resolved_versions[version_id]["rules"])
        slots, productions = keyed(construction["slots"]), keyed(construction["productions"])
        dependency_order(slots)
        compile_support(prefix, construction, slots, functions)
        compile_authority(prefix, construction, functions)
        for slot_id, slot in slots.items():
            if type(slot["minimum"]) is not int or type(slot["maximum"]) is not int or not 0 <= slot["minimum"] <= slot["maximum"] or not slot.get("nativeType"):
                fail("invalid_Theme_role", "Native Theme role cardinality/type is absent or invalid", role=slot_id)
        choose_dispatch = Require(C(False), C(None), "unknown-Theme-role")
        apply_dispatch = Require(C(False), C(None), "unknown-Theme-production")
        for production_id, production in reversed(sorted(productions.items())):
            if production["slot"] not in slots or not isinstance(production.get("guard"), dict) or not isinstance(production.get("apply"), dict) or not production["guard"].get("op") or not production["apply"].get("op"):
                fail("unmaterialized_Theme_production", "A guarded Theme production lacks an actual role, predicate or native transition", production=production_id)
            apply_dispatch = T(Q("eq", V("production"), C(production_id)), deepcopy(production["apply"]), apply_dispatch)
            functions[prefix + "/guard/" + production_id] = {"parameters": ["candidate", "state", "context", "seed"], "body": deepcopy(production["guard"])}
        functions[prefix + "/apply"] = {"parameters": ["production", "candidate", "state", "context", "seed"], "body": apply_dispatch}
        for slot_id, slot in reversed(sorted(slots.items())):
            if not isinstance(slot.get("candidates"), dict) or not slot["candidates"].get("op"):
                fail("unmaterialized_Theme_role", "Theme role candidates must be evaluated by an actual owned native operation", role=slot_id)
            applicable = [(identity, production) for identity, production in sorted(productions.items()) if production["slot"] == slot_id]
            if slot["maximum"] and not applicable:
                fail("unmaterialized_Theme_role", "A native Theme role has no actual construction production", role=slot_id)
            alternatives = Concat(*(Map(Filter(V("pool"), Both(Q("eq", G(V("candidate"), "/nativeType"), C(slot["nativeType"])),
                {"op": "not", "value": Q("in", G(V("candidate"), "/id"), Map(V("bound"), G(V("item"), "/candidate/id")))},
                Call(prefix + "/guard/" + identity, V("candidate"), V("state"), V("context"), V("seed"))), "candidate"),
                R(production=C(identity), candidate=V("candidate")), "candidate") for identity, _ in applicable))
            body = L([("bound", G(G(V("state"), "/bindings"), "/" + slot_id.replace("~", "~0").replace("/", "~1"), C([]))),
                ("pool", deepcopy(slot["candidates"]))], Require(Q("eq", Len({"op": "unique", "value": Map(V("pool"), G(V("item"), "/id"))}), Len(V("pool"))),
                    Concat(T(Q("lt", Len(V("bound")), C(slot["maximum"])), alternatives, C([])),
                           T(Q("ge", Len(V("bound")), C(slot["minimum"])), List(C({"settle": True})), C([]))), "unique-actual-Theme-role-candidates"))
            choose_dispatch = T(Q("eq", V("role"), C(slot_id)), body, choose_dispatch)
        functions[prefix + "/options"] = {"parameters": ["role", "state", "context", "seed"], "body": choose_dispatch}
        if not isinstance(construction.get("initial"), dict) or not construction["initial"].get("op"):
            fail("unmaterialized_Theme_scene", "A Theme version needs its actual native scene initialization program")
        functions[prefix + "/initial"] = {"parameters": ["resolved", "context", "seed"], "body": deepcopy(construction["initial"])}
        ready = Filter(C(sorted(slots)), Both({"op": "not", "value": Q("in", V("role"), G(V("current"), "/settled"))},
            Q("eq", Len(Filter(G(At(C(slots), V("role")), "/dependencies", C([])), Q("in", V("item"), G(V("current"), "/settled")))),
              Len(G(At(C(slots), V("role")), "/dependencies", C([]))))), "role")
        first = Fold(Map(ready, R(role=V("role"), choices=Call(prefix + "/options", V("role"), V("current"), context, I("/seed"))), "role"),
            C(None), T(Either(Q("eq", V("best"), C(None)), Q("lt", Len(G(V("item"), "/choices")), Len(G(V("best"), "/choices")))), V("item"), V("best")), accumulator="best")
        bound = T(Q("in", G(V("first"), "/role"), {"op": "keys", "value": G(V("current"), "/bindings")}),
            At(G(V("current"), "/bindings"), G(V("first"), "/role")), C([]))
        binding_key = Obj(List(List(G(V("first"), "/role"), Concat(bound, List(V("choice"))))))
        child = T(G(V("choice"), "/settle", C(False)), Merge(V("current"), R(settled=Concat(G(V("current"), "/settled"), List(G(V("first"), "/role"))))),
            Merge(V("current"), R(native=Call(prefix + "/apply", G(V("choice"), "/production"), G(V("choice"), "/candidate"), V("current"), context, I("/seed")),
                bindings=Merge(G(V("current"), "/bindings"), binding_key),
                trace=Concat(G(V("current"), "/trace"), List(R(role=G(V("first"), "/role"), production=G(V("choice"), "/production"),
                    candidate=G(G(V("choice"), "/candidate"), "/id")))))))
        # A signed version may own a distinct authored radiometric reference.
        # Resolve its current version-local value only after the actual solver
        # and authority predicates accept. It is not a geometry solution or an
        # invented material bound and does not change the existing hard rules.
        accepted_solution = V("solution")
        from .knowledge_theme_physical import POLICY as physical_policy, solved_reference
        if version.get("physicalSceneEditing") == physical_policy:
            accepted_solution = solved_reference(V("solution"), At(G(V("theme"), "/versions"), I("/version")))
        accepted = Merge(V("next"), R(solutions={"op": "unique", "key": G(V("item"), "/native"),
            "value": Concat(G(V("search"), "/solutions"), List(Merge(accepted_solution, R(
                bindings=G(V("current"), "/bindings"), constructionTrace=G(V("current"), "/trace"),
                lightTargets=G(V("current"), "/lightTargets", C({})),
                **({"frameInsets": G(V("current"), "/frameInsets")} if live["frameInset"] else {}),
                **({"nativeRealization": C(realization)} if realization else {}),
                support=V("support"), authority=V("authorityResult")))))}))
        unresolved = Merge(V("next"), R(unresolved=Concat(G(V("search"), "/unresolved"), List(V("solution")))))
        unsupported = Merge(V("next"), R(rejected=Concat(G(V("search"), "/rejected"), List(R(
            reason=C("unreachable-native-support-or-environment"), evidence=V("support"))))))
        foreign_conflict = Merge(V("next"), R(rejected=Concat(G(V("search"), "/rejected"), List(R(
            reason=C("independent-canonical-subject-obligation"), solution=V("solution"), evidence=V("authorityResult"))))))
        completed = L([("support", Call(prefix + "/support", V("current"), context))],
            T(G(V("support"), "/valid"), L([("solution", Call(prefix + "/solve", V("current"), context))],
                T(G(V("solution"), "/verification/hardValid", C(False)), L([
                    ("authorityResult", Call(prefix + "/authority", V("solution"), V("current"), context, G(V("theme"), "/authority")))],
                    T(G(V("authorityResult"), "/accepted"), accepted, foreign_conflict)), unresolved)), unsupported))
        expand = L([("first", first)], Require(Q("ne", V("first"), C(None)),
            T(Q("le", Z("add", Len(V("rest")), Len(G(V("first"), "/choices"))), I("/maximumFrontierStates")),
              Merge(V("next"), R(frontier=Concat(V("rest"), Map(G(V("first"), "/choices"), child, "choice")),
                rejected=T(Q("eq", Len(G(V("first"), "/choices")), C(0)), Concat(G(V("search"), "/rejected"), List(R(
                    role=G(V("first"), "/role"), reason=C("no-guarded-native-role-binding")))), G(V("search"), "/rejected")))),
              Merge(V("search"), R(resourceBound=C(True)))), "acyclic-ready-Theme-roles"))
        step = L([("frontier", G(V("search"), "/frontier")), ("current", At(V("frontier"), Z("sub", Len(V("frontier")), C(1)))),
            ("rest", Map(Range(C(0), Z("sub", Len(V("frontier")), C(1))), At(V("frontier"), V("item")))),
            ("next", Merge(V("search"), R(frontier=V("rest"), explored=Z("add", G(V("search"), "/explored"), C(1)))))],
            T(Q("eq", Len(G(V("current"), "/settled")), C(len(slots))), completed, expand))
        context_digest = {"op": "digest", "domain": "owned-Theme-scene-context/v1", "value": R(version=C(version_id),
            revision=G(V("themePage"), "/revision"), construction=C(construction), resolved=V("resolved"), context=context, seed=I("/seed"))}
        initial = R(frontier=List(R(native=Call(prefix + "/initial", V("resolved"), context, I("/seed")),
            bindings=C({}), settled=C([]), trace=C([]), lightTargets=targets["ratio"],
            **({"frameInsets": targets["frameInset"]} if live["frameInset"] else {}))),
            solutions=C([]), unresolved=C([]), rejected=C([]), explored=C(0), resourceBound=C(False))
        if task_operation is not None:
            initial = T(Q("eq", G(V("taskContext"), "/checkpoint/stage"), C(0)), initial,
                L([("retained", G(V("taskContext"), "/continuation"))], Require(Q("eq", G(V("retained"), "/context"), context_digest),
                    Merge(G(V("retained"), "/search"), R(resourceBound=C(False))), "authenticated-Theme-search-frontier-context")))
        search = Fold(Range(C(0), I("/maximumBranches")), initial,
            T(Both(Q("gt", Len(G(V("search"), "/frontier")), C(0)), Q("lt", Len(G(V("search"), "/solutions")), I("/maximumSolutions")),
                {"op": "not", "value": G(V("search"), "/resourceBound")}), step, V("search")), "branch", "search")
        lower = Q("le", {"op": "numeric.compare-sums", "left": G(V("ranked"), "/verification/softFactors"),
            "right": G(V("solution"), "/verification/softFactors")}, C(0))
        ranked = Fold(G(V("search"), "/solutions"), C([]), Concat(Filter(V("ordered"), lower, "ranked"), List(V("solution")),
            Filter(V("ordered"), {"op": "not", "value": lower}, "ranked")), "solution", "ordered")
        complete = Q("eq", Len(G(V("search"), "/frontier")), C(0))
        # A finite, parameter-free grammar can exhaust all its alternatives.
        # Missing inputs, unsupported candidates and failed numerical searches
        # remain unresolved; none proves a continuous or global impossibility.
        failed = G(V("search"), "/unresolved")
        fixed_exhausted = Both(C(not keyed(construction["variables"])), complete,
            Q("eq", Len(G(V("search"), "/rejected")), C(0)), Q("gt", Len(failed), C(0)),
            Q("eq", Len(Filter(failed, Both(
                Q("ne", G(V("item"), "/native", C(None)), C(None)),
                Q("eq", G(V("item"), "/verification/hardValid", C(None)), C(False))))), Len(failed)))
        result = L([("search", search)], R(version=C(version_id), solutions=ranked, unresolved=G(V("search"), "/unresolved"),
            rejected=G(V("search"), "/rejected"), explored=G(V("search"), "/explored"), remainingBranches=Len(G(V("search"), "/frontier")),
            completeDiscreteSearch=complete, requestedSolutionsReached=Q("ge", Len(G(V("search"), "/solutions")), I("/maximumSolutions")),
            globalContinuousInfeasibilityProved=C(False),
            state=T(Q("gt", Len(G(V("search"), "/solutions")), C(0)), C("native-constructions-available"),
                    T(fixed_exhausted, C("infeasible-enumerated-native-construction"), C("unresolved-native-construction"))),
            source=R(profile=C(profile_id), version=C(version_id), revision=G(V("themePage"), "/revision"),
                **({"composition": C(composition)} if composition is not None else {}),
                mandatoryRules=C(sorted(name for name, rule in resolved_versions[version_id]["rules"].items()
                    if rule.get("obligation") == "mandatory"))), receiverModified=C(False),
            resourceLimit=T(complete, C(None), T(G(V("search"), "/resourceBound"), C("frontier-capacity"), C("search-work-slice"))),
            continuation=T(complete, C(None), R(context=context_digest, search=V("search"),
                coverage=C("authenticated-durable-task-state" if task_operation is not None else "requires-authorized-pinned-task-state"))),
            requiredAcceptance=C("independent-thematic-fidelity-rendering-and-authority-verification")))
        current_source = Both(Q("eq", G(At(G(V("theme"), "/versions"), I("/version")), "/construction"), C(construction)),
            rules_current,
            Q("eq", G(At(G(V("theme"), "/versions"), I("/version")), "/composition", C(None)), C(composition)))
        dispatch = T(Q("eq", I("/version"), C(version_id)), Require(current_source, result, "Theme-construction-closure-must-match-current-native-rules"), dispatch)
    program = Program(Require(Both(Q("gt", I("/maximumBranches"), C(0)), Q("gt", I("/maximumSolutions"), C(0)), Q("gt", I("/maximumFrontierStates"), C(0))),
        L([("themePage", {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}),
            ("theme", Require(Q("eq", Len(G(V("themePage"), "/records")), C(1)), G(At(G(V("themePage"), "/records"), C(0)), "/payload/data/theme"), "owned-Theme-source-must-resolve")),
            ("resolved", Call("theme_resolve", V("theme"), I("/version")))],
            Require(Q("eq", G(V("resolved"), "/state"), C("resolved")), dispatch, "complete-coherent-Theme-version")), "positive-Theme-construction-search-budget"), functions)
    if task_operation is None:
        return program
    def task_input(value):
        if isinstance(value, list):
            return [task_input(child) for child in value]
        if not isinstance(value, dict) or value.get("op") == "const":
            return value
        if value.get("op") == "input":
            return G(I("/request"), value.get("path", ""))
        return {key: task_input(child) for key, child in value.items()}
    program = task_input(program)
    program["body"] = L([("taskContext", {"op": "native.query", "request": C({"operation": "taskContext"})})],
        Require(Both(Q("eq", G(V("taskContext"), "/protocol"), C("asterion.task-context/1")), Q("eq", G(V("taskContext"), "/authenticated"), C(True)),
            Q("eq", G(V("taskContext"), "/entry/mechanism"), C(task_operation)), Q("eq", G(V("taskContext"), "/request"), I("/request"))),
            L([("result", program["body"])], R(protocol=C("asterion.continuation/1"),
                status=T(Either(G(V("result"), "/completeDiscreteSearch"), G(V("result"), "/requestedSolutionsReached")), C("completed"),
                    T(Q("eq", G(V("result"), "/resourceLimit"), C("frontier-capacity")), C("paused"), C("yielded"))),
                phase=G(V("result"), "/state"), nativeState=V("result"), continuation=G(V("result"), "/continuation"), retainedArtifacts=C([]))),
            "live-host-authenticated-Theme-task"))
    return program


def compile_theme_production(namespace, construct_operation):
    """Realize the Theme's verified native states through a scoped producer.

    Exact scene objects, rule residuals, support/authority witnesses, and source
    bindings cross the declared native role directly. The receiving executable
    owns realization and output authority; the Theme owns the retained staging.
    """
    construct = {"op": "native.invoke", "request": R(operation=C(construct_operation), revision=C("self"), inputs=R(
        version=I("/version"), context=I("/context"), seed=I("/seed"), maximumBranches=I("/maximumBranches"),
        maximumSolutions=I("/maximumSolutions"), maximumFrontierStates=I("/maximumFrontierStates")))}
    source = Merge(R(namespace=C(namespace), revision=G(V("construction"), "/source/revision"), version=I("/version"), operation=C(construct_operation),
        mandatoryRules=G(V("construction"), "/source/mandatoryRules")),
        T(Q("ne", G(V("construction"), "/source/composition", C(None)), C(None)),
          R(composition=G(V("construction"), "/source/composition")), C({})))
    native_state = R(native=G(V("solution"), "/native"), constraints=G(V("solution"), "/verification"),
        retainedBindings=G(V("solution"), "/bindings"), nativeInputs=G(V("solution"), "/nativeInputs", C({})),
        support=G(V("solution"), "/support"), authority=G(V("solution"), "/authority"), source=source)
    inputs = Merge(G(I("/producer"), "/inputs"), R(instruction=I("/instruction"), seed=R(seed=I("/seed"), candidate=V("index"))),
        Obj(List(List(G(I("/producer"), "/constructionRole"), native_state))))
    request = Merge(native_request_scope(I("/producer")), R(inputs=inputs))
    rows = Map(G(V("construction"), "/solutions"), L([
        ("identity", {"op": "identity", "namespace": C(namespace), "seed": R(source=source, solution=V("solution"), seed=I("/seed")), "stream": "Theme-native-construction"}),
        ("production", {"op": "native.invoke", "request": request})],
        R(production=R(index=V("index"), production=V("production")),
          object=R(id=V("identity"), kind=C("Object"), type=C("theme:constructed-scene"), authority=C(namespace),
            payload=Merge(V("solution"), R(title=C("Native Theme construction"), source=source, constructionReceipt=G(V("constructCall"), "/receipt")))))), "solution")
    return Program(L([("constructCall", construct), ("construction", G(V("constructCall"), "/result")), ("rows", rows)],
        R(construction=V("construction"), outputs=Map(V("rows"), G(V("item"), "/production")),
          objects=Map(V("rows"), G(V("item"), "/object")), constructionReceipt=G(V("constructCall"), "/receipt"),
          scope=C("task-state"), receiverModified=C(False))))


def compile_theme_study(namespace, produce_operation):
    """Compare two actual, controlled Theme constructions and realizations.

    The selected producer is the same pinned native contract on both sides;
    images and their construction remain that producer's outputs. A Theme
    study retains actual rule/support/authority observations and exact controls,
    never a synthetic claim of thematic or artistic acceptance.
    """
    from .owned.visual_study_native import retain_visual_study_function
    from .owned.production_native import uuid_functions
    functions=uuid_functions()
    functions["visual.study.retain"]=retain_visual_study_function("K03",namespace)
    sides=V("sides")
    left=At(sides,C(0))
    right=At(sides,C(1))
    paths=I("/controlledPaths")
    changes=I("/changedPaths")
    controlled=lambda path:Q("eq",G(G(left,"/context"),path),G(G(right,"/context"),path))
    changed=lambda path:Q("ne",G(G(left,"/context"),path),G(G(right,"/context"),path))
    unique=lambda value:Q("eq",Len({"op":"unique","value":value}),Len(value))
    side=V("side")
    inputs=R(version=G(side,"/version"),context=G(side,"/context"),seed=I("/seed"),
        maximumBranches=I("/maximumBranches"),maximumSolutions=I("/maximumSolutions"),
        maximumFrontierStates=I("/maximumFrontierStates"),instruction=I("/instruction"),producer=I("/producer"))
    reply={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(produce_operation),inputs=inputs)}
    realized=L([
        ("reply",reply),("result",G(V("reply"),"/result")),
        ("index",G(side,"/solutionIndex")),
        ("solution",At(Require(Both(Q("ge",V("index"),C(0)),
            Q("lt",V("index"),Len(G(V("result"),"/construction/solutions")))),
            G(V("result"),"/construction/solutions"),"actual-Theme-study-solution"),V("index"))),
        ("originalObject",At(G(V("result"),"/objects"),V("index"))),
        ("object",Merge(V("originalObject"),R(id=Call("identity",C(namespace),I("/seed"),
            R(study=V("studyScope"),side=V("sideLabel"),actual=G(V("originalObject"),"/id"))),
            payload=Merge(G(V("originalObject"),"/payload"),R(originalConstruction=G(V("originalObject"),"/id")))))),
        ("production",G(At(G(V("result"),"/outputs"),V("index")),"/production")),
        ("admission",Require(Both(G(V("solution"),"/verification/hardValid"),
            G(V("solution"),"/support/valid"),G(V("solution"),"/authority/accepted"),
            Q("gt",Len(G(V("production"),"/result/artifacts",C([]))),C(0)),
            Q("gt",Len(G(V("production"),"/result/outputs",C([]))),C(0))),
            C(True),"Theme-study-requires-actual-conforming-construction-and-produced-artwork"))],
        R(selection=side,object=V("object"),solution=V("solution"),
          artwork=Call("visual.study.retain",V("production"),I("/producer"),V("sideLabel"),V("studyScope")),
          production=R(receipt=G(V("production"),"/receipt"),dependencies=G(V("production"),"/dependencies",C([]))),
          constructionReceipt=G(V("result"),"/constructionReceipt"),
          invocationReceipt=G(V("reply"),"/receipt"),
          source=G(V("result"),"/construction/source")))
    result=V("realizations")
    realization_identity=R(selection=G(V("item"),"/selection"),
        construction=G(V("item"),"/object/id"),artwork=G(V("item"),"/artwork/id"),
        bindingIDs=Obj(Map(Entries(G(V("item"),"/solution/bindings")),List(At(V("entry"),C(0)),
            Map(At(V("entry"),C(1)),G(V("bound"),"/candidate/id"),"bound")),"entry")),
        lightTargets=G(V("item"),"/solution/lightTargets",C({})),
        provenance=G(V("item"),"/artwork/provenance"),
        renderedArtifact=R(id=G(V("item"),"/artwork/artifact/id"),sha256=G(V("item"),"/artwork/artifact/sha256")),
        themeSource=G(V("item"),"/object/payload/source"))
    baseline=At(result,C(0))
    variation=At(result,C(1))
    study_id={"op":"identity","namespace":C(namespace),"seed":R(
        seed=I("/seed"),sides=sides,producer=I("/producer"),controls=paths,changes=changes),
        "stream":"Theme-matched-native-study"}
    return Program(L([
        ("sides",Require(Q("eq",Len(I("/sides")),C(2)),I("/sides"),"two-complete-Theme-study-selections")),
        ("controls",Require(Both(Either(Q("gt",Len(paths),C(0)),Both(
            Q("eq",G(left,"/context"),G(right,"/context")),Q("ne",G(left,"/version"),G(right,"/version")))),unique(paths),unique(changes),
            Q("eq",Len(Filter(paths,controlled(V("item")))),Len(paths)),
            Q("eq",Len(Filter(changes,Q("in",V("item"),paths))),C(0)),
            Q("eq",Len(Filter(changes,changed(V("item")))),Len(changes)),
            Either(Q("gt",Len(changes),C(0)),Q("ne",G(left,"/version"),G(right,"/version")))),
            Map(paths,R(path=V("item"),value=G(G(left,"/context"),V("item")))),
            "actual-controlled-Theme-study-with-explicit-context-or-version-intervention")),
        ("studyScope",{"op":"digest","domain":"actual-Theme-study/v1","value":R(sides=sides,producer=I("/producer"),seed=I("/seed"))}),
        ("realizations",List(L([("side",left),("sideLabel",C("Baseline"))],realized),L([("side",right),("sideLabel",C("Variation"))],realized))),
        ("id",study_id),
        ("study",R(title=I("/title"),role=C("theme.variation"),
            comparisons=List(R(label=C("Controlled Theme realization"),
                reference=G(baseline,"/artwork/id"),generated=G(variation,"/artwork/id"),
                referenceConstruction=G(baseline,"/object/id"),generatedConstruction=G(variation,"/object/id"),
                producer=I("/producer"),controlledConditions=V("controls"),
                changedConditions=Map(changes,R(path=V("item"),before=G(G(left,"/context"),V("item")),
                    after=G(G(right,"/context"),V("item")))),
                referenceVerification=G(baseline,"/solution/verification"),
                generatedVerification=G(variation,"/solution/verification"))),
            realizations=Map(result,Merge(realization_identity,R(constructionReceipt=G(V("item"),"/constructionReceipt")))),
            seed=I("/seed"),sourceIndependentAuthorityRetained=C(True),
            empiricalAcceptance=C("pending"),status=C("constructed-unaccepted")))],
        R(artifacts=Map(result,G(V("item"),"/artwork/artifact")),
          objects=Concat(Map(result,G(V("item"),"/object")),Fold(result,C([]),Concat(V("acc"),G(V("item"),"/artwork/objects"))),
            List(R(id=V("id"),kind=C("Object"),type=C("theme:constructed-study"),authority=C(namespace),payload=V("study")))),
            outputs=List(V("id")),realizations=Map(result,realization_identity),scope=C("task-state"),receiverModified=C(False))),functions)



def compile_theme_realization_task(namespace, operation, task_operation):
    """Retain the actual Theme producer invocation in the native task journal.

    The construction search remains independently resumable through
    theme.construct-task. This task materializes the requested work slice
    through the selected producer; its actual unresolved/accepted scene
    evidence is retained, not replaced by a completion claim.
    """
    context={"op":"native.query","request":C({"operation":"taskContext"})}
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=I("/request"))}
    return Program(L([("taskContext",context)],Require(Both(
        Q("eq",G(V("taskContext"),"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(V("taskContext"),"/authenticated"),C(True)),
        Q("eq",G(V("taskContext"),"/entry/mechanism"),C(task_operation)),
        Q("eq",G(V("taskContext"),"/request"),I("/request"))),
        L([("actual",invoke)],R(protocol=C("asterion.continuation/1"),status=C("completed"),
            phase=C("actual-Theme-realization-retained"),nativeState=G(V("actual"),"/result"),
            continuation=C(None),retainedArtifacts=C([]))),
        "authenticated-Theme-realization-task")))


def compile_theme_visual_cooperation(namespace, produce_operation):
    """Construct the Theme from the actual selected Character observations.

    E01/E02 then receive the complete native Theme realization and their own
    independently selected K01/K04 sources through their ordinary native
    construction roles. The Theme never replaces Character or Style authority.
    """
    from .owned.visual_knowledge_native import visual_knowledge_functions
    owned=visual_knowledge_functions()
    functions={name:owned[name] for name in ("visual.knowledge.project","visual.knowledge.character")}
    inputs=I("")
    producer=I("/producer")
    original=G(producer,"/inputs")
    character_keys=("characterSources","characterSelections")
    style_keys=("styleKnowledgeSource","styleSelection")
    def admitted(keys, absent):
        return Either(absent,Both(*(Q("in",C(key),{"op":"keys","value":original}) for key in keys)))
    chars=Map(I("/characterSelections"),Call("visual.knowledge.character",I("/characterSources"),V("item")))
    character_updates=T(admitted(character_keys,C(False)),R(characterSources=I("/characterSources"),characterSelections=I("/characterSelections")),C({}))
    style_updates=T(admitted(style_keys,C(False)),R(styleKnowledgeSource=I("/styleKnowledgeSource"),styleSelection=I("/styleSelection")),C({}))
    actual=R(version=I("/version"),context=Merge(I("/context"),R(characterKnowledge=Map(V("characters"),G(V("item"),"/native")))),
        seed=I("/seed"),maximumBranches=I("/maximumBranches"),maximumSolutions=I("/maximumSolutions"),
        maximumFrontierStates=I("/maximumFrontierStates"),instruction=I("/instruction"),
        producer=Merge(producer,R(inputs=Merge(original,character_updates,style_updates))))
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(produce_operation),inputs=actual)}
    return Program(Require(Both(admitted(character_keys,Q("eq",Len(I("/characterSources")),C(0))),
        admitted(style_keys,Q("eq",I("/styleKnowledgeSource"),C(None)))),
        L([("characters",chars),("result",invoke)],G(V("result"),"/result")),
        "actual-visual-producer-must-own-selected-Knowledge-roles"),functions)
