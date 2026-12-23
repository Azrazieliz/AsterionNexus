"""Portable Motion transfer through actual independently owned correspondences.

Source prototypes, semantic roles, native charts, tested applicability and
numeric envelopes belong to the Motion and receiving files. This compiler
emits their actual geometric operations; it supplies no ambient role matcher,
canonical geometry, material intelligence or inferred hidden structure.
"""
from __future__ import annotations

from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, native_request_scope,
)
from .knowledge_style import style_math


def receiver_state_functions(functions, prefix="motion.receiver"):
    """Admit actual task-local receiving state without minting file authority.

    The complete supplied state, including its original provenance and q
    bindings, is content bound. A correspondence can refer to that digest, but
    cannot turn it into a canonical file revision or a permission grant.
    """
    define = lambda name, parameters, body: functions.update({prefix + "." + name: {"parameters": parameters, "body": body}})
    call = lambda name, *args: Call(prefix + "." + name, *args)
    kind = lambda value, name: G({"op": "match", "value": value, "pattern": {"$var": "typed", "$type": name}}, "/matched")
    nonempty_text = lambda value: Both(kind(value, "string"), Q("gt", Len(value), C(0)))
    frame_valid = lambda value: Either(nonempty_text(value), Both(kind(value, "object"), Q("gt", Len({"op": "keys", "value": value}), C(0))))
    provenance_valid = lambda value: Both(Either(kind(value, "array"), kind(value, "object")), Q("gt", Len(value), C(0)))
    define("units", ["value", "extent"], Require(Both(kind(V("value"), "array"), Q("eq", Len(V("value")), V("extent")),
        Q("eq", Len(Filter(V("value"), nonempty_text(V("item")))), V("extent"))), V("value"), "actual-supplied-receiver-unit-vector"))
    define("field-units", ["value", "extent"], T(kind(V("value"), "array"), call("units", V("value"), V("extent")),
        Require(nonempty_text(V("value")), Map(Range(C(0), V("extent")), V("value")), "actual-supplied-native-field-unit")))
    define("frames", ["value", "extent"], T(kind(V("value"), "array"), Require(Both(Q("eq", Len(V("value")), V("extent")),
        Q("eq", Len(Filter(V("value"), frame_valid(V("item")))), V("extent"))), V("value"), "actual-supplied-receiver-frame-vector"),
        Require(frame_valid(V("value")), Map(Range(C(0), V("extent")), V("value")), "actual-supplied-receiver-common-frame")))
    binding = G(V("state"), "/qBinding")
    numeric = lambda values: Both(kind(values, "array"), Q("eq", Len(Filter(values, kind(V("item"), "number"))), Len(values)))
    admitted = L([("extent", Len(G(binding, "/coordinates")))], Require(Both(Q("gt", V("extent"), C(0)),
        Q("eq", Len(G(binding, "/velocity")), V("extent"))), L([
            ("coordinateUnits", call("units", G(binding, "/coordinateUnits"), V("extent"))),
            ("velocityUnits", call("units", G(binding, "/velocityUnits"), V("extent"))),
            ("forceUnits", call("units", G(binding, "/forceUnits"), V("extent"))),
            ("frames", call("frames", G(binding, "/frame"), V("extent")))], V("state")), "actual-supplied-receiver-q-extent"))
    define("state", ["state"], Require(Both(Q("eq", G(V("state"), "/schema", C(None)), C("asterion.motion-receiver-state/1")),
        kind(G(V("state"), "/native", C(None)), "object"), kind(binding, "object"), provenance_valid(G(V("state"), "/provenance", C(None))),
        numeric(G(binding, "/coordinates", C(None))), numeric(G(binding, "/velocity", C(None)))), admitted,
        "actual-supplied-receiver-native-state-and-provenance"))
    define("identity", ["state"], R(kind=C("supplied-native-state"),
        digest={"op": "digest", "domain": "motion-receiver-state/v1", "value": V("state")}))
    define("correspondence", ["value", "source", "receiver"], Require(Both(
        Q("eq", G(V("value"), "/schema", C(None)), C("asterion.motion-correspondence/1")),
        Q("eq", G(V("value"), "/source"), V("source")), Q("eq", G(V("value"), "/receiver"), V("receiver")),
        kind(G(V("value"), "/bindings", C(None)), "object"), provenance_valid(G(V("value"), "/provenance", C(None)))), V("value"),
        "actual-supplied-correspondence-source-and-complete-receiver-digest"))


def retarget_functions(functions, policy, prefix="motion.retarget"):
    """Native frame maps, barycentric/UV transfer and reduced-state projection."""
    functions.update(style_math())
    call = lambda name, *args: Call(prefix + "." + name, *args)
    define = lambda name, parameters, body: functions.update({prefix + "." + name: {"parameters": parameters, "body": body}})
    scalar_sum = lambda values: G({"op": "numeric.sum", "values": values}, "/value")
    index = lambda value, extent: Both(Q("ge", value, C(0)), Q("lt", value, extent), Q("eq", Z("rem", value, C(1)), C(0)))
    point = lambda value: G(value, "/position", value)
    vertices = G(V("record"), "/vertices", G(V("record"), "/points", C(None)))
    vertex = Require(index(G(V("locator"), "/index", G(V("locator"), "/vertex", C(None))), Len(vertices)),
        point(At(vertices, G(V("locator"), "/index", G(V("locator"), "/vertex", C(None))))), "actual-native-motion-anchor-index")
    barycentric = L([("face", At(G(V("record"), "/faces"), G(V("locator"), "/triangle"))), ("weights", G(V("locator"), "/barycentric"))],
        Require(Both(Q("eq", Len(V("face")), C(3)), Q("eq", Len(V("weights")), C(3)),
            Q("eq", Len(Filter(V("weights"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0))))), C(3)),
            Q("le", A("abs", A("sub", scalar_sum(V("weights")), C(1.0))), V("tolerance"))),
            Map(Range(C(0), Len(point(At(vertices, At(V("face"), C(0)))))), scalar_sum(Map(C([0, 1, 2]),
                A("mul", At(V("weights"), V("corner")), At(point(At(vertices, At(V("face"), V("corner")))), V("axis"))), "corner")), "axis"),
            "actual-native-motion-barycentric-anchor"))
    command = L([("command", At(G(V("record"), "/commands"), G(V("locator"), "/command")))],
        Require(Q("in", G(V("locator"), "/coordinate"), C(["point", "control", "control1", "control2"])),
            At(V("command"), G(V("locator"), "/coordinate")), "actual-native-motion-curve-anchor"))
    locate = T(Q("eq", G(V("locator"), "/kind"), C("position")), G(V("record"), "/position"),
        T(Q("in", G(V("locator"), "/kind"), C(["point", "mesh-vertex"])), vertex,
        T(Q("eq", G(V("locator"), "/kind"), C("command-control")), command,
            Require(Q("eq", G(V("locator"), "/kind"), C("triangle-barycentric")), barycentric, "explicit-native-motion-anchor-kind"))))
    define("locate", ["record", "locator", "tolerance"], locate)
    orthogonal = Fold(Range(C(0), V("dimension")), C(0.0), Fold(Range(C(0), V("dimension")), V("maximum"),
        A("max", V("error"), A("abs", A("sub", Call("style.dot", At(V("basis"), V("row")), At(V("basis"), V("column"))),
            T(Q("eq", V("row"), V("column")), C(1.0), C(0.0))))), "column", "error"), "row", "maximum")
    determinant = T(Q("eq", V("dimension"), C(2)), A("sub", A("mul", At(At(V("basis"), C(0)), C(0)), At(At(V("basis"), C(1)), C(1))),
        A("mul", At(At(V("basis"), C(0)), C(1)), At(At(V("basis"), C(1)), C(0)))),
        Call("style.dot", At(V("basis"), C(0)), Call("style.cross", At(V("basis"), C(1)), At(V("basis"), C(2)))))
    define("basis", ["record", "dimension", "tolerance"], L([("basis", G(V("record"), "/localFrame/basis"))],
        Require(Both(Q("in", V("dimension"), C([2, 3])), Q("eq", G(V("record"), "/localFrame/layout"), C("columns")),
            Q("eq", Len(V("basis")), V("dimension")), Q("eq", Len(Filter(V("basis"), Q("eq", Len(V("item")), V("dimension")))), V("dimension"))),
            L([("orthogonality", orthogonal), ("determinant", determinant)], Require(Both(Q("le", V("orthogonality"), V("tolerance")),
                Q("le", A("abs", A("sub", V("determinant"), C(1.0))), V("tolerance"))),
                R(basis=V("basis"), maximumOrthogonalityResidual=V("orthogonality"), determinant=V("determinant")),
                "actual-proper-native-frame-rotation")), "actual-native-local-frame-extent")))
    rotation = Map(Range(C(0), V("dimension")), Map(Range(C(0), V("dimension")), scalar_sum(Map(Range(C(0), V("dimension")),
        A("mul", At(At(G(V("receiverBasis"), "/basis"), V("axis")), V("row")),
            At(At(G(V("sourceBasis"), "/basis"), V("axis")), V("column"))), "axis")), "column"), "row")
    define("rotation", ["sourceBasis", "receiverBasis", "dimension"], rotation)
    define("linear", ["value", "transform"], Map(G(V("transform"), "/rotation"),
        A("mul", G(V("transform"), "/factor"), Call("style.dot", V("row"), V("value"))), "row"))
    define("point", ["value", "transform"], Call("style.add", G(V("transform"), "/receiverOrigin"),
        call("linear", Call("style.sub", V("value"), G(V("transform"), "/sourceOrigin")),
            Merge(V("transform"), R(factor=G(V("transform"), "/positionFactor"))))))

    source_points = G(V("source"), "/vertices", G(V("source"), "/points", C(None)))
    triangle = At(G(V("source"), "/faces"), G(V("row"), "/sourceTriangle"))
    uv_points = At(G(V("source"), "/uvSets"), G(V("binding"), "/sourceUVSet"))
    uv_target = At(At(G(V("receiver"), "/uvSets"), G(V("binding"), "/receiverUVSet")), G(V("row"), "/receiverVertex"))
    uv = L([("face", triangle), ("a", At(uv_points, At(V("face"), C(0)))), ("b", At(uv_points, At(V("face"), C(1)))),
        ("c", At(uv_points, At(V("face"), C(2)))), ("target", uv_target)],
        L([("matrix", List(*[List(A("sub", At(V("b"), C(axis)), At(V("a"), C(axis))),
            A("sub", At(V("c"), C(axis)), At(V("a"), C(axis)))) for axis in (0, 1)])),
            ("coordinates", {"op": "linear.solve", "matrix": V("matrix"), "right": Call("style.sub", V("target"), V("a"))})],
            R(indices=V("face"), weights=List(A("sub", C(1.0), A("add", At(V("coordinates"), C(0)), At(V("coordinates"), C(1)))),
                At(V("coordinates"), C(0)), At(V("coordinates"), C(1))), target=R(kind=C("mesh-vertex"), vertex=G(V("row"), "/receiverVertex")),
                chart=R(sourceSet=G(V("binding"), "/sourceUVSet"), receiverSet=G(V("binding"), "/receiverUVSet"), receiverUV=V("target"),
                    residual=Call("style.norm", Call("style.sub", V("target"), Call("style.add", V("a"), Call("style.add",
                        Call("style.scale", Call("style.sub", V("b"), V("a")), At(V("coordinates"), C(0))),
                        Call("style.scale", Call("style.sub", V("c"), V("a")), At(V("coordinates"), C(1)))))))))))
    ordinary = R(indices=triangle, weights=G(V("row"), "/barycentric"), target=G(V("row"), "/target"), chart=C(None))
    cage = R(indices=Map(G(V("row"), "/weights"), G(V("item"), "/index")), weights=Map(G(V("row"), "/weights"), G(V("item"), "/weight")),
        target=G(V("row"), "/target"), chart=C(None))
    transferred_position = Map(Range(C(0), V("dimension")), scalar_sum(Map(Range(C(0), Len(G(V("transfer"), "/indices"))),
        A("mul", At(G(V("transfer"), "/weights"), V("corner")),
            At(point(At(source_points, At(G(V("transfer"), "/indices"), V("corner")))), V("axis"))), "corner")), "axis")
    row_fidelity = L([("sourcePoint", transferred_position), ("actual", call("locate", V("receiver"), G(V("transfer"), "/target"), C(policy["weightSumTolerance"]))),
        ("predicted", call("point", V("sourcePoint"), V("transform")))],
        R(sourcePoint=V("sourcePoint"), targetPoint=V("actual"), predicted=V("predicted"),
            residual=Call("style.norm", Call("style.sub", V("actual"), V("predicted"))), units=G(V("receiver"), "/units")))
    within_weight_bounds = Both(
        Q("ge", V("item"), A("neg", C(policy["weightSumTolerance"]))),
        Q("le", V("item"), A("add", C(1.0), C(policy["weightSumTolerance"]))))
    nonnegative_weights = Q("eq", Len(Filter(G(V("transfer"), "/weights"), within_weight_bounds)), Len(G(V("transfer"), "/weights")))
    validated_transfer = Require(Both(Q("gt", Len(G(V("transfer"), "/indices")), C(0)),
        Q("eq", Len(G(V("transfer"), "/indices")), Len(G(V("transfer"), "/weights"))),
        Q("eq", Len({"op": "unique", "value": G(V("transfer"), "/indices")}), Len(G(V("transfer"), "/indices"))),
        Q("eq", Len(Filter(G(V("transfer"), "/indices"), index(V("item"), Len(source_points)))), Len(G(V("transfer"), "/indices"))),
        Q("le", A("abs", A("sub", scalar_sum(G(V("transfer"), "/weights")), C(1.0))), C(policy["weightSumTolerance"])),
        Either(Q("eq", G(V("binding"), "/method"), C("cage")), Q("eq", Len(G(V("transfer"), "/indices")), C(3))),
        Either(Q("eq", G(V("binding"), "/method"), C("cage")), nonnegative_weights)),
        L([("fidelity", row_fidelity)], Require(T(Q("eq", G(V("binding"), "/method"), C("uv")),
            Q("le", G(V("transfer"), "/chart/residual"), C(policy.get("uvTolerance"))),
            Q("le", G(V("fidelity"), "/residual"), C(policy["fidelityTolerance"]))),
            Merge(V("transfer"), R(fidelity=V("fidelity"))), "native-regional-correspondence-fidelity")), "actual-native-regional-incidence-and-partition-of-unity")
    define("transfer-row", ["row", "binding", "source", "receiver", "transform", "dimension"],
        L([("transfer", T(Q("eq", G(V("binding"), "/method"), C("uv")), uv,
            T(Q("eq", G(V("binding"), "/method"), C("cage")), cage, ordinary)))], validated_transfer))
    source_value = Map(Range(C(0), V("dimension")), scalar_sum(Map(Range(C(0), Len(G(V("row"), "/indices"))),
        A("mul", At(G(V("row"), "/weights"), V("corner")),
            At(V("value"), Z("add", Z("mul", At(G(V("row"), "/indices"), V("corner")), V("dimension")), V("axis")))), "corner")), "axis")
    regional = Fold(V("rows"), C([]), Concat(V("acc"), call("linear", source_value, V("transform"))), "row")
    direct = T(Both(V("affine"), Q("eq", G(V("rule"), "/valueKind"), C("point"))), call("point", V("value"), V("transform")),
        call("linear", V("value"), V("transform")))
    define("field", ["value", "affine", "rule", "transform", "rows", "dimension"],
        T(Q("eq", G(V("rule"), "/valueKind"), C("scalar")), Map(V("value"), A("mul", V("item"), G(V("transform"), "/factor"))),
            T(Q("eq", G(V("rule"), "/valueKind"), C("regional-offset")), Require(
                Q("eq", Len(V("value")), Z("mul", G(V("transform"), "/sourceCount"), V("dimension"))), regional,
                "actual-regional-native-field-channel-incidence"), direct)))

    # A state-dependent vector force must be transformed as a function, not
    # merely have its output coefficients rotated. Its original coordinate,
    # velocity and phase-field arguments are reconstructed in the source frame
    # inside the emitted target equation. This is a true change of variables.
    term = lambda name, *values: R(op=C(name), args=List(*values))
    constant = lambda value: R(op=C("constant"), value=value)
    leaf = lambda name, axis: R(op=C(name), index=axis)
    position_leaf = Both(Q("eq", G(V("expression"), "/op"), C("coordinate")), Q("eq", V("coordinateKind"), C("point")))
    divisor = T(Q("in", G(V("expression"), "/op"), C(["coordinate", "velocity"])), G(V("transform"), "/positionFactor"), G(V("transform"), "/factor"))
    component = L([("factor", A("div", At(At(G(V("transform"), "/rotation"), V("axis")), G(V("expression"), "/index")), divisor))],
        term("mul", constant(V("factor")), T(position_leaf,
            term("sub", leaf("coordinate", V("axis")), constant(At(G(V("transform"), "/receiverOrigin"), V("axis")))),
            R(op=G(V("expression"), "/op"), index=V("axis")))))
    transformed_leaf = Require(index(G(V("expression"), "/index"), V("dimension")),
        R(op=C("add"), args=Concat(List(constant(T(position_leaf, At(G(V("transform"), "/sourceOrigin"), G(V("expression"), "/index")), C(0.0)))),
            Map(Range(C(0), V("dimension")), component, "axis"))), "actual-source-native-force-law-channel")
    scalar_leaf=Require(Both(Q("in",G(V("expression"),"/op"),C(["field","field-derivative"])),
        index(G(V("expression"),"/index"),V("dimension"))),
        term("div",V("expression"),constant(G(V("transform"),"/factor"))),"scalar-observation-needs-an-actual-field-unit-map")
    law = T(Q("in", G(V("expression"), "/op"), C(["coordinate", "velocity", "field", "field-derivative"])),
        T(Q("eq",G(V("transform"),"/rotation"),C(None)),scalar_leaf,transformed_leaf),
        T(Q("in", G(V("expression"), "/op"), C(["constant", "time"])), V("expression"),
            Require(Q("in", G(V("expression"), "/op"), C(["add", "sub", "mul", "div", "neg", "sqrt", "sin", "cos", "exp", "log", "atan2", "min", "max", "sinc-sqrt", "cos-sqrt"])),
                Merge(V("expression"), R(args=Map(G(V("expression"), "/args"), call("law", V("item"), V("transform"), V("dimension"), V("coordinateKind"))))),
                "actual-retargetable-native-force-law-operator")))
    define("law", ["expression", "transform", "dimension", "coordinateKind"], law)
    rotated_law = Map(Range(C(0), V("dimension")), R(op=C("add"), args=Map(Range(C(0), V("dimension")),
        term("mul", constant(A("mul", G(V("transform"), "/factor"), At(At(G(V("transform"), "/rotation"), V("row")), V("column")))),
            call("law", At(V("laws"), V("column")), V("transform"), V("dimension"), V("coordinateKind"))), "column")), "row")
    define("laws", ["laws", "transform", "dimension", "coordinateKind"], Require(Both(
        Q("eq", Len(V("laws")), V("dimension")), Q("in", V("coordinateKind"), C(["point", "offset"]))), rotated_law,
        "actual-vector-force-change-of-variables"))

    # Projection preserves the complete native field beside its reduced state.
    # A basis cannot silently discard an excluded or protected component: its
    # actual full reconstruction must satisfy the owned fidelity envelope.
    basis_column = lambda column: Map(G(V("projection"), "/basis"), At(V("item"), column))
    weighted_dot = lambda a, b: scalar_sum(Map(Range(C(0), Len(V("value"))), A("mul", At(a, V("axis")), At(b, V("axis")),
        At(G(V("projection"), "/weights"), V("axis"))), "axis"))
    matrix = Map(Range(C(0), V("rank")), Map(Range(C(0), V("rank")), weighted_dot(At(V("columns"), V("row")), At(V("columns"), V("column"))), "column"), "row")
    right = Map(Range(C(0), V("rank")), weighted_dot(At(V("columns"), V("column")), V("value")), "column")
    reconstruction = Map(G(V("projection"), "/basis"), Call("style.dot", V("item"), V("coordinates")))
    projected = L([("columns", Map(Range(C(0), V("rank")), basis_column(V("column")), "column")),
        ("coordinates", {"op": "linear.solve", "matrix": matrix, "right": right}), ("reconstruction", reconstruction),
        ("residual", Fold(Range(C(0), Len(V("value"))), C(0.0), A("max", V("acc"), A("abs", A("sub", At(V("value"), V("item")), At(V("reconstruction"), V("item")))))))],
        Require(Q("le", V("residual"), G(V("projection"), "/maximumResidual")),
            R(coordinates=V("coordinates"), reconstructed=V("reconstruction"), maximumResidual=V("residual"), originalField=V("value")),
            "native-reduced-state-retains-the-required-full-field-fidelity"))
    define("project", ["value", "projection"], L([("rank", Len(At(G(V("projection"), "/basis"), C(0))))], Require(Both(
        Q("gt", V("rank"), C(0)), Q("eq", Len(G(V("projection"), "/basis")), Len(V("value"))),
        Q("eq", Len(Filter(G(V("projection"), "/basis"), Q("eq", Len(V("item")), V("rank")))), Len(V("value"))),
        Q("eq", Len(G(V("projection"), "/weights")), Len(V("value"))),
        Q("eq", Len(Filter(G(V("projection"), "/weights"), Q("gt", V("item"), C(0.0)))), Len(V("value"))),
        Q("ge", G(V("projection"), "/maximumResidual"), C(0.0))), projected, "actual-receiving-native-reduction-basis-and-error-scope")))


def compile_motion_retarget(motion, profile_id):
    """Read exact native authorities and construct usable task-local drivers.

    Required maps that are absent return an explicit out-of-domain result. A
    supplied map is checked against actual source/receiver role records, proper
    local frames and geometry. No requested receiver mutation is performed.
    """
    policy = motion["retargeting"]
    if policy.get("schema") != "asterion.motion-retargeting/1" or not policy.get("evidence"):
        fail("unacquired_motion_retargeting", "Motion retargeting needs its actual owned source policy and evidence")
    for field in ("basisTolerance", "weightSumTolerance", "fidelityTolerance"):
        if finite(policy[field]) < 0:
            fail("invalid_motion_retargeting", "Retargeting tolerances must describe the actual native scope", field=field)
    if policy["basisTolerance"] >= 1 or policy["weightSumTolerance"] >= 1:
        fail("invalid_motion_retargeting", "A native frame/partition tolerance cannot admit a singular basis or empty partition")
    if not isinstance(policy.get("applicability"), dict) or not policy["applicability"].get("op"):
        fail("unacquired_motion_retargeting", "Retargeting needs an actual owned applicability predicate")
    if not policy.get("methods") or any(method not in ("basis", "barycentric", "uv", "cage") for method in policy["methods"]):
        fail("unsupported_motion_retargeting", "Motion must select its actual implemented and tested native map methods")
    if "uv" in policy["methods"] and finite(policy["uvTolerance"]) < 0:
        fail("invalid_motion_retargeting", "A UV map needs its explicit native chart-coordinate residual envelope")
    functions = {}
    retarget_functions(functions, policy)
    from .knowledge_motion_observation import retarget_observation_functions
    retarget_observation_functions(functions)
    receiver_state_functions(functions)
    call = lambda name, *args: Call("motion.retarget." + name, *args)
    request = lambda name: G(I(), "/" + name, C(None))
    pin = lambda value: R(namespace=G(value, "/namespace"), revision=G(value, "/revision"), object=G(value, "/object"))
    read = lambda handle: {"op": "native.query", "request": Merge(native_request_scope(handle, required=("namespace", "revision")),
        R(operation=C("get"), kind=C("objects"), id=G(handle, "/object"), limit=C(1)))}
    one = lambda page: Require(Q("eq", Len(G(page, "/records")), C(1)), At(G(page, "/records"), C(0)), "one-actual-pinned-native-motion-record")
    native = lambda record: G(record, "/payload/native", G(record, "/payload"))
    self_query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(profile_id), limit=C(1))}
    self_pin = R(namespace=G(V("selfPage"), "/namespace"), revision=G(V("selfPage"), "/revision"), object=C(profile_id))
    source_query = read(R(namespace=G(V("selfPage"), "/namespace"), revision=G(V("selfPage"), "/revision"),
        object=At(G(V("policy"), "/prototypes"), V("identity"))))
    source_record = G(V("sourceNative"), G(V("binding"), "/sourceRecord"), C(None))
    receiver_record = G(V("receiverNative"), G(V("binding"), "/receiverRecord"), C(None))
    source_origin = call("locate", V("sourceRecord"), G(V("binding"), "/sourceOrigin"), C(policy["weightSumTolerance"]))
    receiver_origin = call("locate", V("receiverRecord"), G(V("binding"), "/receiverOrigin"), C(policy["weightSumTolerance"]))
    length = lambda record, pointer: Call("style.norm", Call("style.sub", call("locate", record, At(G(V("binding"), pointer), C(0)), C(policy["weightSumTolerance"])),
        call("locate", record, At(G(V("binding"), pointer), C(1)), C(policy["weightSumTolerance"]))))
    scale = L([
        ("sourceLength", length(V("sourceRecord"), "/sourceLengthAnchors")), ("receiverLength", length(V("receiverRecord"), "/receiverLengthAnchors"))],
        Require(Both(Q("eq", Len(G(V("binding"), "/sourceLengthAnchors")), C(2)), Q("eq", Len(G(V("binding"), "/receiverLengthAnchors")), C(2)),
            Q("gt", V("sourceLength"), C(0.0)), Q("gt", V("receiverLength"), C(0.0))),
            A("div", V("receiverLength"), A("mul", V("sourceLength"), G(V("binding"), "/positionUnitScale"))), "actual-nonzero-native-length-reference"))
    transform = R(rotation=call("rotation", V("sourceBasis"), V("receiverBasis"), V("dimension")),
        sourceOrigin=source_origin, receiverOrigin=receiver_origin,
        factor=A("mul", G(V("binding"), "/quantityUnitScale"), T(Q("eq", G(V("rule"), "/scaleBehavior"), C("length")), V("scale"), C(1.0))), geometricScale=V("scale"),
        positionFactor=A("mul", G(V("binding"), "/positionUnitScale"), V("scale")),
        sourceCount=Len(G(V("sourceRecord"), "/vertices", G(V("sourceRecord"), "/points", C([])))),
        sourceBasis=V("sourceBasis"), receiverBasis=V("receiverBasis"))
    scalar_transform = R(rotation=C(None), sourceOrigin=C(None), receiverOrigin=C(None), factor=G(V("binding"), "/quantityUnitScale"), geometricScale=C(1.0))
    field = lambda value, affine: call("field", value, C(affine), V("rule"), V("transform"), V("rows"), V("dimension"))
    coefficients = T(Q("eq", G(V("driver"), "/basis"), C("harmonic")), R(offset=field(G(V("driver"), "/offset"), True),
        harmonics=Map(G(V("driver"), "/harmonics"), Merge(V("term"), R(sin=field(G(V("term"), "/sin"), False), cos=field(G(V("term"), "/cos"), False))), "term")),
        Require(Q("eq", G(V("driver"), "/basis"), C("periodic-cubic")), R(controls=Map(G(V("driver"), "/controls"), field(V("item"), True))),
            "actual-native-periodic-retarget-basis"))
    ordinary_driver = Obj(Filter(Entries(V("driver")), Q("ne", At(V("item"), C(0)), C("channels"))))
    channel_metadata = T(Q("eq", G(V("binding"), "/receiverChannels", C(None)), C(None)), C({}), R(channels=G(V("binding"), "/receiverChannels")))
    state_laws = T(Q("eq", G(V("driver"), "/stateLaw", C(None)), C(None)), C({}), Require(Both(
        Q("eq", G(V("driver"), "/effect"), C("force")), Q("eq", G(V("rule"), "/valueKind"), C("offset")),
        Q("eq", G(V("rule"), "/stateQuantityKind"), C("length")),
        Q("eq", G(V("binding"), "/sourceStateLawUnits"), G(V("driver"), "/stateLawUnits")),
        Q("eq", G(V("binding"), "/receiverStateLawUnits"), G(V("receiverRecord"), "/stateLawUnits"))),
        R(stateLaw=call("laws", G(V("driver"), "/stateLaw"), V("transform"), V("dimension"), G(V("rule"), "/stateCoordinateKind")),
            stateLawUnits=G(V("binding"), "/receiverStateLawUnits"),
            stateLawRetarget=R(original=G(V("driver"), "/stateLaw"), sourceUnits=G(V("driver"), "/stateLawUnits"),
                coordinateKind=G(V("rule"), "/stateCoordinateKind"), method=C("native-equation-change-of-variables"))),
        "actual-state-dependent-Motion-retarget-equation-and-unit-scope"))
    response = T(Q("ne", G(V("driver"), "/effect"), C("soft-trajectory")), C({}), Require(Both(
        Q("gt", G(V("binding"), "/forceUnitScale"), C(0.0)), Q("eq", G(V("rule"), "/scaleBehavior"), C("length"))),
        R(stiffness=A("mul", G(V("driver"), "/stiffness"), A("div", G(V("binding"), "/forceUnitScale"), G(V("transform"), "/positionFactor"))),
            damping=A("mul", G(V("driver"), "/damping"), A("div", G(V("binding"), "/forceUnitScale"), G(V("transform"), "/positionFactor"))),
            stiffnessUnits=G(V("receiverRecord"), "/responseUnits/stiffness"), dampingUnits=G(V("receiverRecord"), "/responseUnits/damping"),
            responseRetarget=R(stiffness=G(V("driver"), "/stiffness"), damping=G(V("driver"), "/damping"),
                forceUnitScale=G(V("binding"), "/forceUnitScale"), coordinateScale=G(V("transform"), "/positionFactor"))),
        "actual-native-soft-response-coordinate-and-force-unit-transform"))
    projection = G(V("receiverRecord"), "/reducedDeformation", C(None))
    projected = T(Q("eq", projection, C(None)), C(None), T(Q("eq", G(V("mapped"), "/basis"), C("harmonic")),
        R(offset=call("project", G(V("mapped"), "/offset"), projection), harmonics=Map(G(V("mapped"), "/harmonics"),
            R(order=G(V("term"), "/order"), sin=call("project", G(V("term"), "/sin"), projection), cos=call("project", G(V("term"), "/cos"), projection)), "term")),
        R(controls=Map(G(V("mapped"), "/controls"), call("project", V("item"), projection)))))
    channel_extent = Len(T(Q("eq", G(V("mapped"), "/basis"), C("harmonic")), G(V("mapped"), "/offset"), At(G(V("mapped"), "/controls"), C(0))))
    channels = G(V("binding"), "/receiverChannels", C(None))
    supplied_units = T(Q("eq", G(V("driver"), "/effect"), C("force")), G(V("receiverState"), "/qBinding/forceUnits"),
        G(V("receiverState"), "/qBinding/coordinateUnits"))
    supplied_checks = Both(Q("eq", G(V("receiverRecord"), "/channelCapacity"), Len(G(V("receiverState"), "/qBinding/coordinates"))),
        Q("eq", Call("motion.receiver.field-units", G(V("binding"), "/receiverUnits"), channel_extent), Map(channels, At(supplied_units, V("item")))),
        Q("eq", Map(channels, At(V("receiverFrames"), V("item"))), Map(channels, G(V("receiverRecord"), "/frame"))))
    channels_valid = T(Q("eq", channels, C(None)), C(True), Both(
        Q("eq", Len(G(V("binding"), "/receiverChannels")), channel_extent),
        Q("eq", Len({"op": "unique", "value": G(V("binding"), "/receiverChannels")}), channel_extent),
        Q("eq", Len(Filter(G(V("binding"), "/receiverChannels"), Both(Q("ge", V("item"), C(0)),
            Q("lt", V("item"), G(V("receiverRecord"), "/channelCapacity")), Q("eq", Z("rem", V("item"), C(1)), C(0))))), channel_extent),
        T(V("supplied"), supplied_checks, C(True))))
    receiver_binding = T(V("supplied"), R(scope=C("supplied-native-state"), identity=V("receiverPin"),
        provenance=G(V("receiverState"), "/provenance"),
        qBindingDigest={"op": "digest", "domain": "motion-receiver-q/v1", "value": G(V("receiverState"), "/qBinding")},
        coordinateUnits=T(Q("eq", channels, C(None)), C(None), Map(channels, At(G(V("receiverState"), "/qBinding/coordinateUnits"), V("item")))),
        velocityUnits=T(Q("eq", channels, C(None)), C(None), Map(channels, At(G(V("receiverState"), "/qBinding/velocityUnits"), V("item")))),
        forceUnits=T(Q("eq", channels, C(None)), C(None), Map(channels, At(G(V("receiverState"), "/qBinding/forceUnits"), V("item")))),
        frames=T(Q("eq", channels, C(None)), C(None), Map(channels, At(V("receiverFrames"), V("item")))),
        canonicalAuthority=C(False)), R(scope=C("pinned-file-object"), identity=V("receiverPin")))
    observation_plan=R(observationPlan=call("observation-plan",G(V("driver"),"/observationPlan",C(None)),V("transform"),V("dimension")))
    mapped = L([("coefficients", coefficients), ("mapped", Merge(ordinary_driver, V("coefficients"), channel_metadata, state_laws, response,observation_plan,
        R(id=V("identity"), source=V("selfPin"), receiver=V("receiverPin"), correspondence=V("correspondencePin"), receiverBinding=receiver_binding,
            target=G(V("binding"), "/receiverRole"), frame=G(V("receiverRecord"), "/frame"), units=G(V("binding"), "/receiverUnits"))))], Require(channels_valid,
        R(id=V("identity"), driver=V("mapped"), reduction=projected, targetLocators=Map(V("rows"), G(V("item"), "/target")),
            state=C("native-correspondence-transferred"), transform=V("transform"), transfer=V("rows"),
            source=V("selfPin"), receiver=V("receiverPin"), correspondence=V("correspondencePin"), originalDriver=V("driver"),
            sourceGeometryScope=R(role=G(V("sourceRecord"), "/role"), frame=G(V("sourceRecord"), "/frame"), units=G(V("sourceRecord"), "/units"),
                velocityUnits=G(V("sourceRecord"), "/velocityUnits", C(None))),
            receiverGeometryScope=R(role=G(V("receiverRecord"), "/role"), frame=G(V("receiverRecord"), "/frame"), units=G(V("receiverRecord"), "/units"),
                velocityUnits=G(V("receiverRecord"), "/velocityUnits", C(None))),
            originalSourcePrototype=At(G(V("policy"), "/prototypes"), V("identity")), originalReceiverUnchanged=C(True),
            empiricalMorphologyAcceptance=C("required")), "actual-receiving-native-channel-incidence"))
    regional = Q("eq", G(V("rule"), "/valueKind"), C("regional-offset"))
    geometry = L([("dimension", G(V("rule"), "/dimension")),
        ("sourceBasis", call("basis", V("sourceRecord"), V("dimension"), C(policy["basisTolerance"]))),
        ("receiverBasis", call("basis", V("receiverRecord"), V("dimension"), C(policy["basisTolerance"]))), ("scale", scale)],
        Require(Both(Q("ge", V("scale"), At(G(V("rule"), "/admittedScale"), C(0))), Q("le", V("scale"), At(G(V("rule"), "/admittedScale"), C(1)))),
            L([("transform", transform), ("rows", T(regional, Map(G(V("binding"), "/rows"),
                call("transfer-row", V("item"), V("binding"), V("sourceRecord"), V("receiverRecord"), V("transform"), V("dimension"))), C([])))], mapped),
            "actual-Motion-retarget-scale-within-its-owned-admitted-envelope"))
    applicable = deepcopy(policy["applicability"])
    pure_transfer = Require(Both(
        G({"op": "match", "value": V("sourceRecord"), "pattern": {"$var": "source", "$type": "object"}}, "/matched"),
        G({"op": "match", "value": V("receiverRecord"), "pattern": {"$var": "receiver", "$type": "object"}}, "/matched")),
        Require(Both(Q("in", G(V("binding"), "/method"), G(V("policy"), "/methods")),
            Q("eq", G(V("binding"), "/sourceRole"), G(V("driver"), "/target")), Q("eq", G(V("sourceRecord"), "/role"), G(V("binding"), "/sourceRole")),
            Q("eq", G(V("receiverRecord"), "/role"), G(V("binding"), "/receiverRole")), Q("eq", G(V("driver"), "/frame"), G(V("sourceRecord"), "/frame")),
            Q("eq", G(V("binding"), "/sourceUnits"), G(V("driver"), "/units")), Q("gt", G(V("binding"), "/quantityUnitScale"), C(0.0)),
            Q("gt", G(V("binding"), "/positionUnitScale"), C(0.0)), Q("gt", Len(G(V("binding"), "/evidence")), C(0)),
            Q("in", G(V("rule"), "/scaleBehavior"), C(["length", "invariant"])),
            Either(Q("eq", G(V("rule"), "/scaleBehavior"), C("invariant")), Q("eq", G(V("rule"), "/quantityKind"), C("length"))),
            Q("in", G(V("rule"), "/valueKind"), C(["scalar", "offset", "point", "regional-offset"])),
            Either(Q("ne", G(V("rule"), "/valueKind"), C("scalar")), Q("eq", G(V("rule"), "/scaleBehavior"), C("invariant"))),
            Either(Q("ne", G(V("rule"), "/valueKind"), C("point")), Both(
                Q("eq", G(V("driver"), "/units"), G(V("sourceRecord"), "/units")),
                Q("eq", G(V("binding"), "/receiverUnits"), G(V("receiverRecord"), "/units")),
                Q("eq", G(V("binding"), "/quantityUnitScale"), G(V("binding"), "/positionUnitScale")),
                Q("eq", G(V("rule"), "/scaleBehavior"), C("length")))),
            Either({"op": "not", "value": Q("in", G(V("driver"), "/effect"), C(["force", "soft-trajectory", "hard-contact"]))},
                Q("ne", G(V("binding"), "/receiverChannels", C(None)), C(None))),
            Either(Both(regional, Q("in", G(V("binding"), "/method"), C(["barycentric", "uv", "cage"]))),
                Both({"op": "not", "value": regional}, Q("eq", G(V("binding"), "/method"), C("basis")))), applicable),
            T(Q("eq", G(V("rule"), "/valueKind"), C("scalar")), L([("dimension", C(1)), ("transform", scalar_transform), ("rows", C([]))], mapped), geometry),
            "actual-independent-Motion-semantic-frame-and-applicability-scope"), "actual-native-Motion-prototype-and-receiving-role-records")
    # Scoped source reads are completed before the pure geometric attempt.
    # Its actual owned predicate counterexample can drive a new correspondence
    # proposal. Access, cancellation, budget and numerical failures remain real
    # failures; none is reclassified as an artistic or geometric rejection.
    transfer = L([("binding", At(G(V("correspondence"), "/bindings"), V("identity"))), ("sourcePage", source_query),
        ("sourceNative", native(one(V("sourcePage")))), ("sourceRecord", source_record), ("receiverRecord", receiver_record),
        ("rule", G(V("driver"), "/retarget")), ("attempt", {"op": "attempt", "value": pure_transfer})],
        T(G(V("attempt"), "/accepted"), G(V("attempt"), "/value"),
            R(id=V("identity"), state=C("out-of-domain"), required=G(V("rule"), "/required"),
                reason=C("actual-native-Motion-correspondence-predicate-failed"), counterexample=G(V("attempt"), "/error"),
                binding=V("binding"), source=V("selfPin"), receiver=V("receiverPin"), correspondence=V("correspondencePin"),
                sourcePrototype=At(G(V("policy"), "/prototypes"), V("identity")), sourceAuthorityUnchanged=C(True), receiverModified=C(False))))
    row = L([("driver", At(G(V("own"), "/drivers"), V("identity")))],
        T(Q("in", V("identity"), {"op": "keys", "value": G(V("correspondence"), "/bindings")}), transfer,
            R(id=V("identity"), state=C("out-of-domain"), required=G(V("driver"), "/retarget/required"),
                reason=C("unmapped-native-Motion-role"), role=G(V("driver"), "/target"), source=V("selfPin"))))
    selection = T(Q("eq", I("/drivers"), C(None)), {"op": "keys", "value": G(V("own"), "/drivers")}, I("/drivers"))
    missing_dependencies = Fold(V("selected"), C([]), Concat(V("acc"), Map(Filter(G(At(G(V("own"), "/drivers"), V("identity")), "/dependencies", C([])),
        {"op": "not", "value": Q("in", V("item"), V("selected"))}), R(driver=V("identity"), requiredDriver=V("item")))), "identity")
    routes = Either(Both(Q("ne", request("receiver"), C(None)), Q("ne", request("correspondence"), C(None)),
        Q("eq", request("receiverState"), C(None)), Q("eq", request("correspondenceState"), C(None))),
        Both(Q("eq", request("receiver"), C(None)), Q("eq", request("correspondence"), C(None)),
            Q("ne", request("receiverState"), C(None)), Q("ne", request("correspondenceState"), C(None))))
    body = L([("selfPage", self_query), ("selfPin", self_pin), ("own", G(one(V("selfPage")), "/payload/data/motion")), ("policy", G(V("own"), "/retargeting"))], Require(routes, L([
        ("supplied", Q("ne", request("receiverState"), C(None))),
        ("receiverState", T(V("supplied"), Call("motion.receiver.state", request("receiverState")), C(None))),
        ("receiverRecordRoot", T(V("supplied"), C(None), one(read(request("receiver"))))),
        ("receiverNative", T(V("supplied"), G(V("receiverState"), "/native"), native(V("receiverRecordRoot")))),
        ("receiverPin", T(V("supplied"), Call("motion.receiver.identity", V("receiverState")), pin(request("receiver")))),
        ("receiverFrames", T(V("supplied"), Call("motion.receiver.frames", G(V("receiverState"), "/qBinding/frame"),
            Len(G(V("receiverState"), "/qBinding/coordinates"))), C(None))),
        ("correspondenceRecord", T(V("supplied"), C(None), one(read(request("correspondence"))))),
        ("correspondence", T(V("supplied"), Call("motion.receiver.correspondence", request("correspondenceState"), V("selfPin"), V("receiverPin")),
            G(V("correspondenceRecord"), "/payload"))),
        ("correspondencePin", T(V("supplied"), R(kind=C("supplied-native-state"), digest={"op": "digest", "domain": "motion-correspondence-state/v1", "value": V("correspondence")}),
            pin(request("correspondence"))))],
        Require(Both(Q("eq", V("policy"), C(policy)), Q("eq", G(V("correspondence"), "/schema"), C("asterion.motion-correspondence/1")),
            T(V("supplied"), C(True), Q("eq", G(V("correspondenceRecord"), "/authority"), G(request("receiver"), "/namespace"))),
            Q("eq", G(V("correspondence"), "/source"), V("selfPin")), Q("eq", G(V("correspondence"), "/receiver"), V("receiverPin"))),
            L([("selected", selection)], Require(Both(Q("gt", Len(V("selected")), C(0)),
                Q("eq", Len({"op": "unique", "value": V("selected")}), Len(V("selected"))),
                Q("eq", Len(Filter(V("selected"), Q("in", V("item"), {"op": "keys", "value": G(V("own"), "/drivers")}))), Len(V("selected")))),
                L([("missingDependencies", missing_dependencies), ("mapped", Map(V("selected"), row, "identity")),
                    ("missing", Filter(V("mapped"), Both(Q("eq", G(V("item"), "/state"), C("out-of-domain")), G(V("item"), "/required"))))],
                    R(state=T(Both(Q("eq", Len(V("missing")), C(0)), Q("eq", Len(V("missingDependencies")), C(0))),
                        C("native-retarget-candidate"), C("out-of-domain")), mapped=V("mapped"), missing=V("missing"), missingDependencies=V("missingDependencies"),
                        source=V("selfPin"), receiver=V("receiverPin"), correspondence=V("correspondencePin"),
                        receiverModified=C(False), sourceAuthorityUnchanged=C(True), empiricalMorphologyAcceptance=C("required"))),
                "actual-selected-native-Motion-driver-set")), "native-Motion-correspondence-source-and-receiver-binding")),
        "one-paired-pinned-or-supplied-native-Motion-receiver-route"))
    return Program(body, functions)
