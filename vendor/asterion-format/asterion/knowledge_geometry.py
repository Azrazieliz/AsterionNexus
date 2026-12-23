"""Owned pose, skin, morph and correspondence programs over actual native GLB.

This module emits portable arithmetic and collection terms. Original GLB
buffers, topology, materials, animation samples and independent representation
authority remain retained. It neither fits a replacement Character nor imposes
a metric mesh on native image production.
"""
from __future__ import annotations

import math
from copy import deepcopy

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    owned_profile_domain, finite, fail, keyed,
)


def gltf_pose_functions(prefix="gltf"):
    """Return actual file-owned GLB pose/skin/morph/animation functions.

    Matrices are explicitly converted from the retained column-major source to
    row-major mathematical operands. Posed output positions are in the requested
    world frame. Character and Animation callers supply their actual semantic
    pose and boundary constraints before using these numerical operations.
    """
    functions = {}
    name = lambda suffix: prefix + "." + suffix
    call = lambda suffix, *args: Call(name(suffix), *args)
    define = lambda suffix, parameters, body: functions.update({name(suffix): {"parameters": parameters, "body": body}})
    identity = C([[1.0, 0.0, 0.0, 0.0], [0.0, 1.0, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0], [0.0, 0.0, 0.0, 1.0]])
    at2 = lambda matrix, row, column: At(At(matrix, row), column)
    dot = Fold(Range(C(0), Len(V("a"))), C(0.0), A("add", V("acc"), A("mul", At(V("a"), V("item")), At(V("b"), V("item")))))
    define("dot", ["a", "b"], Require(Q("eq", Len(V("a")), Len(V("b"))), dot, "matching-native-vector-extents"))
    define("normalize", ["vector"], L([("length", A("sqrt", call("dot", V("vector"), V("vector"))))],
        Require(Q("gt", V("length"), C(0.0)), Map(V("vector"), A("div", V("item"), V("length"))), "nonzero-native-normal-or-quaternion")))
    define("matrix", ["columns"], T(Q("eq", Len(V("columns")), C(16)),
        Map(C([0, 1, 2, 3]), Map(C([0, 1, 2, 3]), A("add", At(V("columns"), Z("add", Z("mul", V("column"), C(4)), V("row"))), C(0.0)), "column"), "row"),
        Require(Both(Q("eq", Len(V("columns")), C(4)), Q("eq", Len(Filter(V("columns"), Q("eq", Len(V("item")), C(4)))), C(4))),
            Map(C([0, 1, 2, 3]), Map(C([0, 1, 2, 3]), A("add", at2(V("columns"), V("column"), V("row")), C(0.0)), "column"), "row"), "explicit-column-major-affine-matrix")))
    multiply = Map(C([0, 1, 2, 3]), Map(C([0, 1, 2, 3]), Fold(C([0, 1, 2, 3]), C(0.0), A("add", V("acc"),
        A("mul", at2(V("a"), V("row"), V("k")), at2(V("b"), V("k"), V("column")))), "k"), "column"), "row")
    define("multiply", ["a", "b"], multiply)
    point = Map(C([0, 1, 2]), A("add", at2(V("matrix"), V("row"), C(3)),
        Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"), A("mul", at2(V("matrix"), V("row"), V("column")), At(V("point"), V("column")))), "column")), "row")
    define("point", ["matrix", "point"], Require(Both(Q("eq", Len(V("point")), C(3)),
        Q("eq", At(V("matrix"), C(3)), C([0.0, 0.0, 0.0, 1.0]))), point, "actual-affine-native-position"))
    define("direction", ["matrix", "vector"], Map(C([0, 1, 2]), Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"),
        A("mul", at2(V("matrix"), V("row"), V("column")), At(V("vector"), V("column")))), "column"), "row"))
    transpose = Map(C([0, 1, 2]), Map(C([0, 1, 2]), at2(V("matrix"), V("column"), V("row")), "column"), "row")
    define("normal", ["matrix", "vector"], call("normalize", {"op": "linear.solve", "matrix": transpose, "right": V("vector")}))
    determinant = A("add", *[A("mul", at2(V("matrix"), C(0), C(i)), A("sub",
        A("mul", at2(V("matrix"), C(1), C(j)), at2(V("matrix"), C(2), C(k))),
        A("mul", at2(V("matrix"), C(1), C(k)), at2(V("matrix"), C(2), C(j))))) for i, j, k in ((0, 1, 2), (1, 2, 0), (2, 0, 1))])
    define("determinant", ["matrix"], determinant)
    x, y, z, w = (At(V("q"), C(index)) for index in range(4))
    two = lambda value: A("mul", C(2.0), value)
    square = lambda value: A("mul", value, value)
    rotation = List(
        List(A("sub", C(1.0), two(A("add", square(y), square(z)))), two(A("sub", A("mul", x, y), A("mul", z, w))), two(A("add", A("mul", x, z), A("mul", y, w)))),
        List(two(A("add", A("mul", x, y), A("mul", z, w))), A("sub", C(1.0), two(A("add", square(x), square(z)))), two(A("sub", A("mul", y, z), A("mul", x, w)))),
        List(two(A("sub", A("mul", x, z), A("mul", y, w))), two(A("add", A("mul", y, z), A("mul", x, w))), A("sub", C(1.0), two(A("add", square(x), square(y))))))
    compose = L([("q", call("normalize", V("rotation"))), ("rotationMatrix", rotation)], Concat(
        Map(C([0, 1, 2]), Concat(Map(C([0, 1, 2]), A("mul", at2(V("rotationMatrix"), V("row"), V("column")), At(V("scale"), V("column"))), "column"),
            List(At(V("translation"), V("row")))), "row"), C([[0.0, 0.0, 0.0, 1.0]])))
    define("compose", ["translation", "rotation", "scale"], Require(Both(Q("eq", Len(V("translation")), C(3)),
        Q("eq", Len(V("rotation")), C(4)), Q("eq", Len(V("scale")), C(3))), compose, "native-TRS-coordinate-extents"))
    linear = Map(Range(C(0), Len(V("a"))), A("add", A("mul", A("sub", C(1.0), V("fraction")), At(V("a"), V("item"))),
        A("mul", V("fraction"), At(V("b"), V("item")))))
    define("linear", ["a", "b", "fraction"], Require(Q("eq", Len(V("a")), Len(V("b"))), linear, "native-keyframe-extents"))
    spherical = L([("theta", A("acos", V("cosine"))), ("sine", A("sin", V("theta")))],
        Map(C([0, 1, 2, 3]), A("div", A("add", A("mul", A("sin", A("mul", A("sub", C(1.0), V("fraction")), V("theta"))), At(V("a"), V("item"))),
            A("mul", A("sin", A("mul", V("fraction"), V("theta"))), At(V("b"), V("item")))), V("sine"))))
    define("slerp", ["left", "right", "fraction", "linearThreshold"], Require(Both(Q("eq", Len(V("left")), C(4)), Q("eq", Len(V("right")), C(4)),
        Q("ge", V("linearThreshold"), C(0.0)), Q("lt", V("linearThreshold"), C(1.0))), L([
        ("a", call("normalize", V("left"))), ("originalB", call("normalize", V("right"))), ("dot", call("dot", V("a"), V("originalB"))),
        ("b", Map(V("originalB"), A("mul", T(Q("lt", V("dot"), C(0.0)), C(-1.0), C(1.0)), V("item")))),
        ("cosine", A("min", C(1.0), A("max", C(0.0), A("abs", V("dot")))))],
        call("normalize", T(Q("le", A("sub", C(1.0), V("cosine")), V("linearThreshold")),
            call("linear", V("a"), V("b"), V("fraction")), spherical))), "explicit-native-quaternion-interpolation-policy"))
    _animation_functions(functions, prefix)
    _scene_functions(functions, prefix)
    return functions


def _animation_functions(functions, prefix):
    """Lower each actual authored channel, retaining its exact source clock."""
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    sample = lambda index, offset: At(G(V("channel"), "/samples"), Z("add", Z("mul", index, C(3)), C(offset)))
    value = lambda index: T(Q("eq", G(V("channel"), "/interpolation"), C("CUBICSPLINE")), sample(index, 1), At(G(V("channel"), "/samples"), index))
    t, dt = V("fraction"), V("duration")
    t2, t3 = A("mul", t, t), A("mul", t, t, t)
    basis = [A("add", A("mul", C(2.0), t3), A("mul", C(-3.0), t2), C(1.0)),
             A("add", t3, A("mul", C(-2.0), t2), t), A("add", A("mul", C(-2.0), t3), A("mul", C(3.0), t2)), A("sub", t3, t2)]
    cubic = Map(Range(C(0), G(V("channel"), "/sampleWidth")), A("add",
        A("mul", basis[0], At(value(V("lower")), V("component"))), A("mul", basis[1], dt, At(sample(V("lower"), 2), V("component"))),
        A("mul", basis[2], At(value(V("upper")), V("component"))), A("mul", basis[3], dt, At(sample(V("upper"), 0), V("component")))), "component")
    interpolation = T(Q("eq", G(V("channel"), "/interpolation"), C("STEP")), value(V("lower")),
        T(Q("eq", G(V("channel"), "/interpolation"), C("CUBICSPLINE")), T(Q("eq", G(V("channel"), "/target/path"), C("rotation")), call("normalize", cubic), cubic),
            Require(Q("eq", G(V("channel"), "/interpolation"), C("LINEAR")),
                T(Q("eq", G(V("channel"), "/target/path"), C("rotation")), call("slerp", value(V("lower")), value(V("upper")), t, V("threshold")),
                    call("linear", value(V("lower")), value(V("upper")), t)), "actual-authored-GLB-interpolation")))
    middle = L([("lower", Fold(Range(C(0), Len(V("times"))), C(0), T(Q("le", At(V("times"), V("index")), V("time")), V("index"), V("acc")))),
        ("upper", Z("add", V("lower"), C(1))), ("duration", A("sub", At(V("times"), V("upper")), At(V("times"), V("lower")))),
        ("fraction", A("div", A("sub", V("time"), At(V("times"), V("lower"))), V("duration")))], interpolation)
    valid_times = Q("eq", Len(Filter(Range(C(1), Len(V("times"))), Q("gt", At(V("times"), V("item")), At(V("times"), Z("sub", V("item"), C(1)))))),
        Z("sub", Len(V("times")), C(1)))
    valid_shape = Both(Q("gt", Len(V("times")), C(0)), valid_times,
        Q("eq", Len(G(V("channel"), "/samples")), Z("mul", Len(V("times")), T(Q("eq", G(V("channel"), "/interpolation"), C("CUBICSPLINE")), C(3), C(1)))),
        Q("eq", Len(Filter(G(V("channel"), "/samples"), Q("eq", Len(V("item")), G(V("channel"), "/sampleWidth")))), Len(G(V("channel"), "/samples"))))
    define("sample", ["channel", "time", "threshold"], L([("times", G(V("channel"), "/times"))], Require(valid_shape,
        T(Q("le", V("time"), At(V("times"), C(0))), value(C(0)), T(Q("ge", V("time"), At(V("times"), Z("sub", Len(V("times")), C(1)))),
            value(Z("sub", Len(V("times")), C(1))), middle)), "actual-native-animation-clock-and-sample-extents")))
    animation = L([("channels", G(V("animation"), "/channels")),
        ("start", Fold(V("channels"), G(At(V("channels"), C(0)), "/times/0"), A("min", V("acc"), G(V("item"), "/times/0")))),
        ("end", Fold(V("channels"), V("start"), A("max", V("acc"), At(G(V("item"), "/times"), Z("sub", Len(G(V("item"), "/times")), C(1)))))),
        ("period", A("sub", V("end"), V("start"))),
        ("time", T(Both(G(V("pose"), "/loop"), Q("gt", V("period"), C(0.0))), A("add", V("start"), A("sub", A("sub", G(V("pose"), "/time"), V("start")),
            A("mul", A("floor", A("div", A("sub", G(V("pose"), "/time"), V("start")), V("period"))), V("period")))), G(V("pose"), "/time")))],
        Require(Both(Q("eq", Len({"op": "unique", "value": Map(V("channels"), G(V("item"), "/target"))}), Len(V("channels"))),
            Q("eq", Len(Filter(V("channels"), Both(Q("in", G(V("item"), "/target/path"), C(["translation", "rotation", "scale", "weights"])),
                Q("ge", G(V("item"), "/target/node"), C(0)), Q("lt", G(V("item"), "/target/node"), Len(G(V("geometry"), "/nodes"))),
                Q("eq", Z("rem", G(V("item"), "/target/node"), C(1)), C(0))))), Len(V("channels")))),
            R(channels=Map(V("channels"), R(node=G(V("channel"), "/target/node"), path=G(V("channel"), "/target/path"),
                value=call("sample", V("channel"), V("time"), G(V("pose"), "/quaternionLinearThreshold"))), "channel"),
              time=V("time"), start=V("start"), end=V("end"), loopRequested=G(V("pose"), "/loop"), seamVerified=C(False)),
            "single-authored-animation-channel-per-node-and-path"))
    define("animation", ["geometry", "pose"], T(Q("eq", G(V("pose"), "/animation", C(None)), C(None)),
        R(channels=C([]), time=G(V("pose"), "/time"), start=C(None), end=C(None), loopRequested=G(V("pose"), "/loop"), seamVerified=C(False)),
        L([("matches", Filter(G(V("geometry"), "/animations"), Q("eq", G(V("item"), "/index"), G(V("pose"), "/animation"))))],
            Require(Q("eq", Len(V("matches")), C(1)), L([("animation", At(V("matches"), C(0)))],
                Require(Q("gt", Len(G(V("animation"), "/channels")), C(0)), animation, "actual-nonempty-animation")), "selected-authored-animation-must-exist"))))


def _scene_functions(functions, prefix):
    """Owned hierarchy, morph, skin and exact semantic-part construction."""
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    at2 = lambda matrix, row, column: At(At(matrix, row), column)
    has = lambda value, key: Q("in", C(key), {"op": "keys", "value": value})
    identity = C([[1.0, 0.0, 0.0, 0.0], [0.0, 1.0, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0], [0.0, 0.0, 0.0, 1.0]])
    animated = Obj(Map(Filter(V("channels"), Q("eq", G(V("item"), "/node"), G(V("node"), "/index"))),
        List(G(V("item"), "/path"), G(V("item"), "/value"))))
    transformed = Either(*[has(V("changes"), key) for key in ("translation", "rotation", "scale")])
    local_matrix = T(has(V("changes"), "matrix"), Require(Both(Q("eq", G(V("changes"), "/matrixLayout"), C("column-major")),
        {"op": "not", "value": transformed}), call("matrix", G(V("changes"), "/matrix")), "explicit-matrix-cannot-silently-overwrite-TRS-channels"),
        T(transformed, call("compose", G(V("effective"), "/translation"), G(V("effective"), "/rotation"), G(V("effective"), "/scale")),
            Require(Q("eq", G(V("node"), "/matrixLayout"), C("column-major")), call("matrix", G(V("node"), "/matrix")), "actual-GLB-matrix-convention")))
    define("local", ["node", "channels", "pose"], L([
        ("overrides", Filter(G(V("pose"), "/nodes"), Q("eq", G(V("item"), "/node"), G(V("node"), "/index")))),
        ("manual", Require(Q("le", Len(V("overrides")), C(1)), T(Q("eq", Len(V("overrides")), C(0)), C({}), At(V("overrides"), C(0))), "one-explicit-pose-per-source-node")),
        ("changes", Merge(animated, V("manual"))), ("effective", Merge(V("node"), V("changes")))],
        Merge(V("effective"), R(localMatrix=local_matrix, matrixLayout=C("row-major"),
            original=V("node"), poseChanges=V("changes")))))
    ready = Filter(Range(C(0), Len(V("locals"))), Both(Q("eq", At(V("worlds"), V("nodeIndex")), C(None)),
        Either(Q("eq", At(V("parents"), V("nodeIndex")), C(-1)),
            Q("ne", At(V("worlds"), At(V("parents"), V("nodeIndex"))), C(None)))), "nodeIndex")
    world_step = L([("ready", ready)], Require(Q("gt", Len(V("ready")), C(0)),
        Map(Range(C(0), Len(V("locals"))), T(Q("in", V("nodeIndex"), V("ready")),
            T(Q("eq", At(V("parents"), V("nodeIndex")), C(-1)), G(At(V("locals"), V("nodeIndex")), "/localMatrix"),
                call("multiply", At(V("worlds"), At(V("parents"), V("nodeIndex"))), G(At(V("locals"), V("nodeIndex")), "/localMatrix"))),
            At(V("worlds"), V("nodeIndex"))), "nodeIndex"), "acyclic-authored-node-transform-hierarchy"))
    define("world", ["locals", "parents"], Fold(Range(C(0), Len(V("locals"))), Map(V("locals"), C(None)),
        T(Q("eq", Len(Filter(V("worlds"), Q("eq", V("item"), C(None)))), C(0)), V("worlds"), world_step), accumulator="worlds"))
    morph = Map(V("base"), L([("vertex", V("index"))], Fold(Range(C(0), Len(V("targets"))), V("position"),
        L([("delta", G(At(V("targets"), V("targetIndex")), V("path"), C(None)))],
            T(Q("eq", V("delta"), C(None)), V("acc"), Require(Both(Q("eq", Len(V("delta")), Len(V("base"))),
                Q("eq", Len(At(V("delta"), V("vertex"))), C(3))),
                Map(C([0, 1, 2]), A("add", At(V("acc"), V("component")), A("mul", At(V("weights"), V("targetIndex")),
                    at2(V("delta"), V("vertex"), V("component")))), "component"), "actual-authored-morph-target-extent"))), "targetIndex")), "position")
    define("morph", ["base", "targets", "weights", "path"], Require(Q("eq", Len(V("targets")), Len(V("weights"))), morph, "actual-morph-weight-and-target-incidence"))
    define("faces", ["part"], L([("indices", T(Q("eq", G(V("part"), "/indices", C(None)), C(None)),
        Range(C(0), Len(G(V("part"), "/vertices"))), G(V("part"), "/indices"))), ("mode", G(V("part"), "/mode"))],
        Require(Q("eq", Len(Filter(V("indices"), Both(Q("ge", V("item"), C(0)), Q("lt", V("item"), Len(G(V("part"), "/vertices"))),
            Q("eq", Z("rem", V("item"), C(1)), C(0))))), Len(V("indices"))),
            T(Q("eq", V("mode"), C("Triangles")), Require(Q("eq", Z("rem", Len(V("indices")), C(3)), C(0)),
                Map(Range(C(0), Z("div", Len(V("indices")), C(3))), Map(C([0, 1, 2]), At(V("indices"), Z("add", Z("mul", V("triangle"), C(3)), V("corner"))), "corner"), "triangle"), "actual-triangle-index-incidence"),
                T(Q("in", V("mode"), C(["TriangleStrip", "TriangleFan"])), Filter(Map(Range(C(2), Len(V("indices"))),
                    T(Q("eq", V("mode"), C("TriangleFan")), List(At(V("indices"), C(0)), At(V("indices"), Z("sub", V("corner"), C(1))), At(V("indices"), V("corner"))),
                        T(Q("eq", Z("rem", V("corner"), C(2)), C(0)),
                            List(At(V("indices"), Z("sub", V("corner"), C(2))), At(V("indices"), Z("sub", V("corner"), C(1))), At(V("indices"), V("corner"))),
                            List(At(V("indices"), Z("sub", V("corner"), C(1))), At(V("indices"), Z("sub", V("corner"), C(2))), At(V("indices"), V("corner"))))), "corner"),
                    Q("eq", Len({"op": "unique", "value": V("item")}), C(3))), C(None))), "native-topology-index-bounds")))
    _skin_functions(functions, prefix)
    _pose_functions(functions, prefix)


def _skin_functions(functions, prefix):
    """Apply authored morphs before real multi-set linear blend skinning."""
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    at2 = lambda matrix, row, column: At(At(matrix, row), column)
    identity = C([[1.0, 0.0, 0.0, 0.0], [0.0, 1.0, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0], [0.0, 0.0, 0.0, 1.0]])
    pairs = Fold({"op": "keys", "value": G(V("part"), "/jointSets")}, C([]), L([
        ("joints", At(At(G(V("part"), "/jointSets"), V("set")), V("vertex"))),
        ("weights", At(At(G(V("part"), "/weightSets"), V("set")), V("vertex")))],
        Require(Q("eq", Len(V("joints")), Len(V("weights"))), Concat(V("acc"), Map(Range(C(0), Len(V("joints"))),
            R(joint=At(V("joints"), V("item")), weight=At(V("weights"), V("item"))))), "joint-weight-set-component-incidence")), "set")
    matrices = Map(V("pairs"), L([("joint", G(V("pair"), "/joint")), ("weight", G(V("pair"), "/weight"))],
        Require(Both(Q("ge", V("joint"), C(0)), Q("lt", V("joint"), Len(G(V("skin"), "/joints"))), Q("eq", Z("rem", V("joint"), C(1)), C(0)),
            Q("ge", V("weight"), C(0.0))), R(weight=V("weight"), matrix=call("multiply", At(V("worlds"), At(G(V("skin"), "/joints"), V("joint"))),
                T(Q("eq", G(V("skin"), "/inverseBindMatrices"), C(None)), Require(G(V("skin"), "/inverseBindMatricesImplicitIdentity"), identity,
                    "actual-omitted-inverse-bind-is-explicit"), call("matrix", At(G(V("skin"), "/inverseBindMatrices"), V("joint")))))),
            "native-skin-joint-and-weight-domain")), "pair")
    matrix = Concat(Map(C([0, 1, 2]), Map(C([0, 1, 2, 3]), A("div", Fold(V("matrices"), C(0.0),
        A("add", V("acc"), A("mul", G(V("item"), "/weight"), at2(G(V("item"), "/matrix"), V("row"), V("column"))))), V("total")), "column"), "row"),
        C([[0.0, 0.0, 0.0, 1.0]]))
    define("skin-matrix", ["part", "skin", "worlds", "vertex"], Require(Both(
        Q("eq", {"op": "keys", "value": G(V("part"), "/jointSets")}, {"op": "keys", "value": G(V("part"), "/weightSets")}),
        Q("gt", Len(G(V("part"), "/jointSets")), C(0)), Q("eq", G(V("skin"), "/matrixLayout"), C("column-major")),
        Q("eq", Len(Filter(Entries(G(V("part"), "/jointSets")), Q("eq", Len(At(V("item"), C(1))), Len(G(V("part"), "/vertices"))))), Len(G(V("part"), "/jointSets"))),
        Q("eq", Len(Filter(Entries(G(V("part"), "/weightSets")), Q("eq", Len(At(V("item"), C(1))), Len(G(V("part"), "/vertices"))))), Len(G(V("part"), "/weightSets")))), L([
        ("pairs", pairs), ("matrices", matrices), ("total", Fold(V("pairs"), C(0.0), A("add", V("acc"), G(V("item"), "/weight"))))],
        Require(Q("gt", V("total"), C(0.0)), matrix, "positive-authored-skin-weight-sum")), "complete-authored-joint-weight-sets"))
    weights = T(Q("ne", G(V("node"), "/weights", C(None)), C(None)), G(V("node"), "/weights"),
        T(Q("ne", G(V("part"), "/morphWeights", C(None)), C(None)), G(V("part"), "/morphWeights"), Map(G(V("part"), "/morphTargets"), C(0.0))))
    skin = T(Q("eq", G(V("node"), "/skin", C(None)), C(None)), C(None), L([
        ("matches", Filter(G(V("geometry"), "/skins"), Q("eq", G(V("item"), "/index"), G(V("node"), "/skin"))))],
        Require(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), "actual-bound-skin-must-exist")))
    normals = T(Q("eq", G(V("part"), "/normals", C(None)), C(None)), C(None),
        call("morph", G(V("part"), "/normals"), G(V("part"), "/morphTargets"), V("morphWeights"), C("/normals")))
    tangent_vectors = T(Q("eq", G(V("part"), "/tangents", C(None)), C(None)), C(None),
        call("morph", Map(G(V("part"), "/tangents"), Map(C([0, 1, 2]), At(V("tangent"), V("item"))), "tangent"),
            G(V("part"), "/morphTargets"), V("morphWeights"), C("/tangents")))
    vertex_matrices = Map(Range(C(0), Len(G(V("part"), "/vertices"))), T(Q("eq", V("skin"), C(None)), G(V("node"), "/worldMatrix"),
        call("skin-matrix", V("part"), V("skin"), V("worlds"), V("vertex"))), "vertex")
    tangents = Map(V("tangents"), L([("vertex", V("index")), ("matrix", At(V("vertexMatrices"), V("vertex"))),
        ("transformed", call("direction", V("matrix"), V("tangent"))), ("normal", At(V("posedNormals"), V("vertex"))),
        ("projection", call("dot", V("transformed"), V("normal"))), ("direction", call("normalize", Map(C([0, 1, 2]),
            A("sub", At(V("transformed"), V("item")), A("mul", V("projection"), At(V("normal"), V("item")))))))],
        Concat(V("direction"), List(A("mul", at2(G(V("part"), "/tangents"), V("vertex"), C(3)),
            T(Q("lt", call("determinant", V("matrix")), C(0.0)), C(-1.0), C(1.0)))))), "tangent")
    bound_skin = T(Q("eq", V("skin"), C(None)), C(True), Both(
        Q("eq", Len(Filter(G(V("skin"), "/joints"), Q("in", V("item"), V("selected")))), Len(G(V("skin"), "/joints"))),
        Either(Both(Q("eq", G(V("skin"), "/inverseBindMatrices"), C(None)), G(V("skin"), "/inverseBindMatricesImplicitIdentity")),
            Q("eq", Len(G(V("skin"), "/inverseBindMatrices")), Len(G(V("skin"), "/joints"))))))
    field_shape = lambda field, width: Either(Q("eq", G(V("part"), "/" + field, C(None)), C(None)), Both(
        Q("eq", Len(G(V("part"), "/" + field)), Len(G(V("part"), "/vertices"))),
        Q("eq", Len(Filter(G(V("part"), "/" + field), Q("eq", Len(V("item")), C(width)))), Len(G(V("part"), "/" + field)))))
    part_shape = Both(Q("gt", Len(G(V("part"), "/vertices")), C(0)),
        Q("eq", Len(Filter(G(V("part"), "/vertices"), Q("eq", Len(V("item")), C(3)))), Len(G(V("part"), "/vertices"))),
        field_shape("normals", 3), field_shape("tangents", 4))
    define("part", ["part", "node", "geometry", "worlds", "selected", "pose"], L([
        ("morphWeights", weights), ("skin", skin)], Require(Both(bound_skin, part_shape), L([
            ("vertices", call("morph", G(V("part"), "/vertices"), G(V("part"), "/morphTargets"), V("morphWeights"), C("/positions"))),
            ("normals", normals), ("tangents", tangent_vectors), ("vertexMatrices", vertex_matrices),
            ("posedNormals", T(Q("eq", V("normals"), C(None)), C(None), Map(V("normals"), call("normal", At(V("vertexMatrices"), V("index")), V("item")))))],
            Merge(V("part"), R(node=G(V("node"), "/index"), vertices=Map(V("vertices"), call("point", At(V("vertexMatrices"), V("index")), V("item"))),
                faces=call("faces", V("part")), normals=V("posedNormals"), tangents=T(Q("eq", V("tangents"), C(None)), C(None),
                    Require(Q("ne", V("posedNormals"), C(None)), tangents, "authored-tangent-basis-requires-actual-normals")),
                frame=G(V("pose"), "/frame"), sourcePrimitive=V("part"), sourceNode=G(V("node"), "/original"),
                appliedMorphWeights=V("morphWeights"), appliedSkin=G(V("node"), "/skin", C(None)),
                deformation=C("authored-morph-then-world-linear-blend-skinning"), normalPolicy=C("authored-normal-inverse-transpose-and-tangent-basis")))),
            "skin-joints-and-inverse-binds-must-belong-to-the-selected-native-scene")))


def _pose_functions(functions, prefix):
    """Select the source scene and evaluate its actual transform hierarchy."""
    call = lambda suffix, *args: Call(prefix + "." + suffix, *args)
    define = lambda suffix, parameters, body: functions.update({prefix + "." + suffix: {"parameters": parameters, "body": body}})
    roots = T(Q("ne", G(V("pose"), "/rootNodes", C(None)), C(None)), G(V("pose"), "/rootNodes"), L([
        ("scene", T(Q("ne", G(V("pose"), "/scene", C(None)), C(None)), G(V("pose"), "/scene"), G(V("geometry"), "/document/scene", C(None))))],
        Require(Q("ne", V("scene"), C(None)), G(At(G(V("geometry"), "/document/scenes"), V("scene")), "/nodes"), "actual-source-scene-or-explicit-roots-required")))
    selected = Fold(Range(C(0), Len(V("nodes"))), V("roots"), {"op": "unique", "value": Concat(V("reachable"),
        Fold(Filter(V("nodes"), Q("in", G(V("item"), "/index"), V("reachable"))), C([]), Concat(V("acc"), G(V("item"), "/children"))))}, accumulator="reachable")
    parents = Map(V("nodes"), L([("matches", Filter(V("nodes"), Q("in", G(V("node"), "/index"), G(V("parent"), "/children")), "parent"))],
        Require(Q("le", Len(V("matches")), C(1)), T(Q("eq", Len(V("matches")), C(0)), C(-1),
            G(At(V("matches"), C(0)), "/index")), "one-source-parent-per-native-node")), "node")
    acyclic = Fold(Range(C(0), Len(V("nodes"))), C([]), {"op": "unique", "value": Concat(V("ordered"),
        Filter(Range(C(0), Len(V("nodes"))), Either(Q("eq", At(V("sourceParents"), V("item")), C(-1)),
            Q("in", At(V("sourceParents"), V("item")), V("ordered")))))}, accumulator="ordered")
    parts = Fold(Filter(V("posedNodes"), Both(Q("in", G(V("node"), "/index"), V("selected")), Q("ne", G(V("node"), "/mesh", C(None)), C(None))), "node"),
        C([]), Concat(V("acc"), Map(Filter(G(V("geometry"), "/parts"), Q("eq", G(V("part"), "/mesh"), G(V("node"), "/mesh")), "part"),
            call("part", V("part"), V("node"), V("geometry"), V("worlds"), V("selected"), V("pose")), "part")), "node")
    valid = Both(Q("ne", G(V("pose"), "/frame", C(None)), C(None)),
        Q("eq", Len(Filter(V("nodes"), Q("eq", G(V("node"), "/index"), V("index")), "node")), Len(V("nodes"))),
        Q("eq", Len(Filter(V("nodes"), Q("eq", Len(Filter(G(V("node"), "/children"), Both(Q("ge", V("child"), C(0)),
            Q("lt", V("child"), Len(V("nodes"))), Q("eq", Z("rem", V("child"), C(1)), C(0))), "child")), Len(G(V("node"), "/children"))), "node")), Len(V("nodes"))),
        Q("eq", Len({"op": "unique", "value": Map(G(V("pose"), "/nodes"), G(V("item"), "/node"))}), Len(G(V("pose"), "/nodes"))),
        Q("eq", Len(Filter(G(V("pose"), "/nodes"), Both(Q("ge", G(V("item"), "/node"), C(0)), Q("lt", G(V("item"), "/node"), Len(V("nodes"))),
            Q("eq", Z("rem", G(V("item"), "/node"), C(1)), C(0)),
            Q("eq", Len(Filter({"op": "keys", "value": V("item")}, Q("in", V("key"),
                C(["node", "translation", "rotation", "scale", "matrix", "matrixLayout", "weights"])), "key")), Len(V("item")))))), Len(G(V("pose"), "/nodes"))))
    define("pose", ["geometry", "pose"], L([("nodes", G(V("geometry"), "/nodes"))], Require(valid, L([
        ("roots", roots)], Require(Both(Q("gt", Len(V("roots")), C(0)), Q("eq", Len({"op": "unique", "value": V("roots")}), Len(V("roots"))),
            Q("eq", Len(Filter(V("roots"), Both(Q("ge", V("item"), C(0)), Q("lt", V("item"), Len(V("nodes"))), Q("eq", Z("rem", V("item"), C(1)), C(0))))), Len(V("roots")))), L([
                ("selected", selected), ("sourceParents", parents),
                ("sourceOrder", acyclic),
                ("parents", Require(Both(Q("eq", Len(V("sourceOrder")), Len(V("nodes"))),
                    Q("eq", Len(Filter(V("roots"), Q("in", At(V("sourceParents"), V("item")), V("selected")))), C(0))),
                    Map(V("sourceParents"), T(Q("in", V("index"), V("roots")), C(-1), V("item"))), "nonoverlapping-explicit-scene-roots")),
                ("animation", call("animation", V("geometry"), V("pose"))),
                ("locals", Map(V("nodes"), call("local", V("item"), G(V("animation"), "/channels"), V("pose")))),
                ("worlds", call("world", V("locals"), V("parents"))),
                ("posedNodes", Map(V("locals"), Merge(V("item"), R(worldMatrix=At(V("worlds"), V("index")), parent=At(V("parents"), V("index"))))))],
                R(parts=parts, nodes=V("posedNodes"), skins=G(V("geometry"), "/skins"), animations=G(V("geometry"), "/animations"), images=G(V("geometry"), "/images"),
                  document=G(V("geometry"), "/document"), sourceSha256=G(V("geometry"), "/sourceSha256", C(None)),
                  roots=V("roots"), selectedNodes=V("selected"), frame=G(V("pose"), "/frame"), pose=V("pose"), animation=V("animation"),
                  matrixLayout=C("row-major"), sourcePreserved=C(True), canonicalMutation=C(False))),
            "selected-native-roots-must-exist")), "actual-GLB-source-node-incidence-and-pose-scope")))


def articulation_functions(articulation, prefix="character"):
    """Compile actual intrinsic joint/shape obligations from owned evidence."""
    functions = gltf_pose_functions()
    rows = []
    for identity, rule in sorted(keyed(articulation["rules"]).items()):
        if rule.get("encoding") == "native-buffer":
            continue
        if not rule.get("representation") or not rule.get("authority") or not rule.get("scope"):
            fail("unscoped_articulation", "Character articulation requires its actual representation, authority and scope", rule=identity)
        kind = rule["kind"]
        if kind == "rotation-cone":
            maximum = finite(rule["maximumRadians"])
            if not 0 <= maximum <= math.pi or len(rule["restQuaternion"]) != 4:
                fail("invalid_joint_envelope", "An intrinsic rotation cone requires its actual neutral rotation and angular bound", rule=identity)
            predicate = Q("ge", A("abs", Call("gltf.dot", Call("gltf.normalize", G(At(G(V("posed"), "/nodes"), C(rule["node"])), "/rotation")),
                Call("gltf.normalize", C(rule["restQuaternion"])))), C(math.cos(maximum / 2.0)))
            value = A("mul", C(2.0), A("acos", A("min", C(1.0), A("abs", Call("gltf.dot",
                Call("gltf.normalize", G(At(G(V("posed"), "/nodes"), C(rule["node"])), "/rotation")), Call("gltf.normalize", C(rule["restQuaternion"])))))))
        elif kind in ("translation-range", "scale-range"):
            path = "/translation" if kind == "translation-range" else "/scale"
            minimum, maximum = rule["minimum"], rule["maximum"]
            if len(minimum) != 3 or len(maximum) != 3 or any(finite(a) > finite(b) for a, b in zip(minimum, maximum)):
                fail("invalid_joint_envelope", "An intrinsic transform envelope needs three ordered actual bounds", rule=identity)
            value = G(At(G(V("posed"), "/nodes"), C(rule["node"])), path)
            predicate = Q("eq", Len(Filter(C([0, 1, 2]), Both(Q("ge", At(value, V("item")), At(C(minimum), V("item"))),
                Q("le", At(value, V("item")), At(C(maximum), V("item")))))), C(3))
        elif kind == "anchor-distance":
            minimum, maximum = finite(rule["minimum"]), finite(rule["maximum"])
            if not 0 <= minimum <= maximum or not rule.get("units") or not rule.get("frame"):
                fail("invalid_intrinsic_measurement", "A Character distance constraint requires its actual nonnegative physical bounds/frame", rule=identity)
            points = [Call("gltf.point", G(At(G(V("posed"), "/nodes"), C(rule[side]["node"])), "/worldMatrix"), C(rule[side]["point"])) for side in ("left", "right")]
            value = L([("left", points[0]), ("right", points[1]), ("delta", Map(C([0, 1, 2]), A("sub", At(V("left"), V("item")), At(V("right"), V("item")))))],
                A("sqrt", Call("gltf.dot", V("delta"), V("delta"))))
            predicate = Both(Q("ge", value, C(minimum)), Q("le", value, C(maximum)), Q("eq", G(V("posed"), "/frame"), C(rule["frame"])))
        elif kind == "hinge":
            if len(rule["axis"]) != 3 or len(rule["restQuaternion"]) != 4 or not -math.pi <= finite(rule["minimumRadians"]) <= finite(rule["maximumRadians"]) <= math.pi:
                fail("invalid_hinge_envelope", "An intrinsic hinge needs its actual axis, rest rotation and principal angular envelope", rule=identity)
            if finite(rule["swingTolerance"]) < 0:
                fail("invalid_hinge_envelope", "An intrinsic hinge requires an actual nonnegative transverse rotation tolerance", rule=identity)
            # inverse(rest) * current, retaining a principal representative.
            a, b = V("rest"), V("current")
            relative = List(*[A("add", A("mul", At(a, C(3)), At(b, C(i))), A("neg", A("mul", At(a, C(i)), At(b, C(3)))),
                A("neg", A("mul", At(a, C(j)), At(b, C(k)))), A("mul", At(a, C(k)), At(b, C(j))))
                for i, j, k in ((0, 1, 2), (1, 2, 0), (2, 0, 1))],
                A("add", A("mul", At(a, C(3)), At(b, C(3))), Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"), A("mul", At(a, V("item")), At(b, V("item")))))))
            value = L([("rest", Call("gltf.normalize", C(rule["restQuaternion"]))),
                ("current", Call("gltf.normalize", G(At(G(V("posed"), "/nodes"), C(rule["node"])), "/rotation"))),
                ("relative", relative), ("q", Map(V("relative"), A("mul", T(Q("lt", At(V("relative"), C(3)), C(0.0)), C(-1.0), C(1.0)), V("item")))),
                ("axis", Call("gltf.normalize", C(rule["axis"]))), ("vector", Map(C([0, 1, 2]), At(V("q"), V("item")))),
                ("projection", Call("gltf.dot", V("vector"), V("axis"))),
                ("transverse", Map(C([0, 1, 2]), A("sub", At(V("vector"), V("item")), A("mul", V("projection"), At(V("axis"), V("item"))))))],
                R(angle=T(Both(Q("eq", V("projection"), C(0.0)), Q("eq", At(V("q"), C(3)), C(0.0))), C(None),
                    A("mul", C(2.0), A("atan2", V("projection"), At(V("q"), C(3))))), transverse=A("sqrt", Call("gltf.dot", V("transverse"), V("transverse")))))
            predicate = L([("measure", value)], Both(Q("ne", G(V("measure"), "/angle"), C(None)), Q("ge", G(V("measure"), "/angle"), C(rule["minimumRadians"])),
                Q("le", G(V("measure"), "/angle"), C(rule["maximumRadians"])), Q("le", G(V("measure"), "/transverse"), C(rule["swingTolerance"]))))
        elif kind == "owned-predicate":
            predicate = rule["predicate"]
            if not isinstance(predicate, dict) or not predicate.get("op"):
                fail("unimplemented_articulation", "An intrinsic nonstandard deformation rule requires its actual owned native predicate", rule=identity)
            value = deepcopy(rule.get("observation", C(None)))
        else:
            fail("unimplemented_articulation", "The declared intrinsic constraint has no actual mathematical implementation", rule=identity, kind=kind)
        row = R(id=C(identity), valid=predicate, observation=value, authority=C(rule["authority"]), scope=C(rule["scope"]),
            units=C(rule.get("units", "radians" if kind in ("rotation-cone", "hinge") else None)))
        rows.append(T(Q("eq", V("mesh"), C(rule["representation"])), row, C(None)))
    functions[prefix + ".articulation"] = {"parameters": ["mesh", "posed", "source", "character"], "body": L([
        ("rules", Filter(List(*rows), Q("ne", V("item"), C(None))))],
        R(valid=Q("eq", Len(Filter(V("rules"), {"op": "not", "value": G(V("item"), "/valid")})), C(0)), rules=V("rules"),
          scope=C("owned-intrinsic-articulation-and-shape-obligations"), empiricalIdentityAccepted=C(False)))}
    return functions


def character_pose_functions(articulation):
    """Share actual posed source-anchor evaluation with owned inverse fitting.

    The inverse path uses these same instance-bound surface locators, node
    transforms, morphs and skinning laws. It cannot substitute neutral anchors
    after changing a joint, or silently turn a descriptive label into geometry.
    """
    functions = articulation_functions(articulation)
    selected = Filter(G(V("character"), "/correspondences"), Q("eq", G(V("item"), "/representation"), V("mesh")))
    vertex_anchor = G(V("locator"), "/vertex", C(None))
    triangle = At(G(V("part"), "/faces"), G(V("locator"), "/triangle"))
    barycentric = L([("triangle", triangle), ("weights", G(V("locator"), "/barycentric"))], Require(Both(
        Q("eq", Len(V("weights")), C(3)), Q("eq", Len(Filter(V("weights"), Q("ge", V("item"), C(0.0)))), C(3)),
        Q("le", A("abs", A("sub", Fold(V("weights"), C(0.0), A("add", V("acc"), V("item"))), C(1.0))), G(V("locator"), "/sumTolerance", C(articulation["barycentricSumTolerance"])))),
        Map(C([0, 1, 2]), Fold(C([0, 1, 2]), C(0.0), A("add", V("acc"), A("mul", At(V("weights"), V("corner")),
            At(At(G(V("part"), "/vertices"), At(V("triangle"), V("corner"))), V("dimension")))), "corner"), "dimension"), "actual-surface-anchor-barycentric-scope"))
    part_anchor = L([("matches", Filter(G(V("posed"), "/parts"), Both(Q("eq", G(V("part"), "/node"), G(V("locator"), "/node")),
        Q("eq", G(V("part"), "/mesh"), G(V("locator"), "/mesh")), Q("eq", G(V("part"), "/primitive"), G(V("locator"), "/primitive"))), "part"))],
        Require(Q("eq", Len(V("matches")), C(1)), L([("part", At(V("matches"), C(0)))],
            T(Q("eq", G(V("locator"), "/kind"), C("mesh-vertex")), At(G(V("part"), "/vertices"), vertex_anchor),
                Require(Either(Q("eq", G(V("part"), "/mode"), C("Triangles")), Q("eq", G(V("locator"), "/topology", C(None)), C("decoded-triangles"))),
                    barycentric, "explicit-anchor-topology-convention"))), "exact-instance-bound-native-surface-anchor"))
    position = T(Q("eq", G(V("locator"), "/kind"), C("node-point")),
        Call("gltf.point", G(At(G(V("posed"), "/nodes"), G(V("locator"), "/node")), "/worldMatrix"), G(V("locator"), "/point")), part_anchor)
    anchors = Map(selected, L([("locator", G(V("edge"), "/locator"))], T(Q("in", G(V("locator"), "/kind"), C(["triangle-barycentric", "mesh-vertex", "node-point"])),
        R(feature=G(V("edge"), "/feature"), source=V("edge"), frame=G(V("pose"), "/frame"), position=position, state=C("computed-native-correspondence")),
        R(feature=G(V("edge"), "/feature"), source=V("edge"), state=C("retained-independent-nonpositional-correspondence")))), "edge")
    functions["character.pose-anchors"] = {"parameters": ["mesh", "pose", "posed", "character"], "body": anchors}
    return functions


def compile_character_pose(profile_id, geometry_operation, articulation):
    """Pose a retained representation while checking its own intrinsic rules."""
    functions = character_pose_functions(articulation)
    geometry = {"op": "native.invoke", "request": R(operation=C(geometry_operation), revision=C("self"), inputs=R(mesh=I("/mesh")))}
    return Program(L([("character", owned_profile_domain(profile_id, "character")), ("geometryCall", geometry), ("source", G(V("geometryCall"), "/result"))],
        Require(Both(Q("eq", G(V("character"), "/articulation"), C(articulation)),
            Q("eq", Len(Filter(G(I("/pose"), "/nodes"), Q("in", C("matrix"), {"op": "keys", "value": V("item")}))), C(0)),
            Q("eq", G(V("source"), "/native/frame"), G(I("/pose"), "/frame"))), L([
            ("posed", Call("gltf.pose", G(V("source"), "/native"), Merge(I("/pose"), R(quaternionLinearThreshold=C(articulation["quaternionLinearThreshold"]))))),
            ("verification", Call("character.articulation", I("/mesh"), V("posed"), V("source"), V("character")))],
            R(mesh=I("/mesh"), valid=G(V("verification"), "/valid"), native=T(G(V("verification"), "/valid"), V("posed"), C(None)),
              anchors=T(G(V("verification"), "/valid"), Call("character.pose-anchors", I("/mesh"), I("/pose"), V("posed"), V("character")), C([])), verification=V("verification"),
              source=G(V("source"), "/source"), scope=C("task-state"), canonicalMutation=C(False))),
            "current-owned-articulation-and-representation-frame")), functions)
