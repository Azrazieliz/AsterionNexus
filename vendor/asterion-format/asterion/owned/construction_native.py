"""Portable typed-native field/edge projection owned by the receiving file."""
from __future__ import annotations

from .contracts import OwnedFault
from .construction import KINDS
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, filter_, concat, merge, require, function
from .production_native import length, arithmetic, integer, native_invocation


def kind_is(value, kind):
    return get({"op": "match", "value": value, "pattern": {"$var": "matched", "$type": kind}}, "/matched")


def fold(value, name, initial, body):
    return {"op": "fold", "value": value, "itemName": name, "initial": initial, "body": body}


def range_(count):
    return {"op": "range", "start": const(0), "end": count}


def flat(value):
    return fold(value, "flat_item", const([]), concat(var("acc"), var("flat_item")))


def and_(*items):
    return {"op": "and", "items": list(items)}


def or_(*items):
    return {"op": "or", "items": list(items)}


def all_(value, name, predicate):
    return compare("eq", length(filter_(value, name, {"op":"not","value":predicate})), const(0))


def native_functions(namespace, plan, entries):
    profile = plan["construction_profile"]
    nodes, tokens, depth = profile["nodes"], profile["label_tokens"], profile["maximum_depth"]
    if min(nodes, tokens, depth) <= 0 or not {"construction_labels", "construction_fields"} <= entries.keys():
        raise OwnedFault("incomplete_plan", "Direct native construction lacks an actual owned field encoder/profile")
    functions = {}
    kind = require(kind_is(var("value"), "string"), const("string"), "native-field-type")
    for candidate in reversed(KINDS[:-1]):
        kind = branch(kind_is(var("value"), candidate), const(candidate), kind)
    functions["construction.kind"] = function(["value"], kind)
    row = record(index=var("index"), parent=var("parent"), path=var("path"), ordinal=var("ordinal"), kind=var("kind"),
        value=branch(compare("in", var("kind"), const(["object", "array"])), const(None), var("value")),
        identity=branch(and_(compare("eq", var("kind"), const("object")), kind_is(get(var("value"), "/id", None), "string")),
                        get(var("value"), "/id"), const(None)), unit=var("unit"), frame=var("frame"))
    object_children = fold({"op": "keys", "value": var("value")}, "key", var("rows"), call("construction.walk",
        at(var("value"), var("key")), var("index"), concat(var("path"), array(var("key"))), var("childIndex"),
        var("unit"), var("frame"), var("acc")))
    object_children["indexName"] = "childIndex"
    array_children = fold(range_(length(var("value"))), "childIndex", var("rows"), call("construction.walk",
        at(var("value"), var("childIndex")), var("index"), concat(var("path"), array(var("childIndex"))), var("childIndex"),
        var("unit"), var("frame"), var("acc")))
    array_children["indexName"] = "iterationIndex"
    body = bind([
        ("kind", call("construction.kind", var("value"))),
        ("index", require(and_(compare("lt", length(var("rows")), const(nodes)), compare("le", length(var("path")), const(depth))),
                          length(var("rows")), "complete-native-field-profile-required")),
        ("unit", branch(compare("eq", var("kind"), const("object")),
            {"op": "get", "value": var("value"), "path": "/units", "default": {"op": "get", "value": var("value"), "path": "/unit", "default": var("unit")}}, var("unit"))),
        ("frame", branch(compare("eq", var("kind"), const("object")),
            {"op": "get", "value": var("value"), "path": "/frame", "default": var("frame")}, var("frame"))),
        ("rows", concat(var("rows"), array(row))),
    ], branch(compare("eq", var("kind"), const("object")), object_children,
              branch(compare("eq", var("kind"), const("array")), array_children, var("rows"))))
    functions["construction.walk"] = function(["value", "parent", "path", "ordinal", "unit", "frame", "rows"], body)

    numeric = compare("in", get(var("row"), "/kind"), const(["integer", "number"]))
    is_integer = compare("eq", get(var("row"), "/kind"), const("integer"))
    magnitude = branch(is_integer, branch(compare("lt", get(var("row"), "/value"), const(0)),
        integer("sub", const(0), get(var("row"), "/value")), get(var("row"), "/value")),
        branch(numeric, arithmetic("abs", get(var("row"), "/value")), const(0)))
    limbs = map_(const([0, 1, 2, 3]), "limb", branch(is_integer,
        integer("and", integer("shr", var("magnitude"), integer("mul", var("limb"), const(16))), const(65535)), const(0)))
    approximate_integer = fold(const([0, 1, 2, 3]), "limb", const(0.0), arithmetic("add", var("acc"),
        arithmetic("mul", at(var("limbs"), var("limb")), arithmetic("pow", const(65536.0), var("limb")))))
    features = concat(map_(const(list(KINDS)), "kind", branch(compare("eq", get(var("row"), "/kind"), var("kind")), const(1.0), const(0.0))),
        array(branch(and_(compare("eq", get(var("row"), "/kind"), const("boolean")), compare("eq", get(var("row"), "/value"), const(True))), const(1.0), const(0.0)),
              branch(numeric, branch(compare("gt", get(var("row"), "/value"), const(0)), const(1.0),
                     branch(compare("lt", get(var("row"), "/value"), const(0)), const(-1.0), const(0.0))), const(0.0)),
              branch(compare("gt", var("float_magnitude"), const(0)), arithmetic("div", arithmetic("log", var("float_magnitude")), const(745.0)), const(0.0))),
        map_(var("limbs"), "limb", arithmetic("div", var("limb"), const(65535.0))),
        array(arithmetic("div", arithmetic("log", arithmetic("add", const(1.0), get(var("row"), "/ordinal"))), const(64.0)),
              arithmetic("div", arithmetic("log", arithmetic("add", const(1.0), length(get(var("row"), "/path")))), const(64.0))))
    functions["construction.numeric"] = function(["row"], bind([
        ("magnitude", magnitude), ("limbs", limbs),
        ("float_magnitude", branch(is_integer, approximate_integer, var("magnitude"))),
    ], features))
    label = record(path=get(var("row"), "/path"), kind=get(var("row"), "/kind"),
        text=branch(compare("eq", get(var("row"), "/kind"), const("string")), get(var("row"), "/value"), const(None)),
        unit=get(var("row"), "/unit"), frame=get(var("row"), "/frame"))
    functions["construction.label"] = function(["row"], get(native_invocation(namespace, entries["construction_labels"], record(captured=label)), "/result/tokens/values"))
    references = or_(and_(compare("eq", get(var("left"), "/kind"), const("string")),
                         compare("ne", get(var("right"), "/identity"), const(None)), compare("eq", get(var("left"), "/value"), get(var("right"), "/identity"))),
                     and_(compare("eq", get(var("right"), "/kind"), const("string")),
                         compare("ne", get(var("left"), "/identity"), const(None)), compare("eq", get(var("right"), "/value"), get(var("left"), "/identity"))))
    edge = branch(compare("eq", var("i"), var("j")), const(1.0),
        branch(and_(compare("lt", var("i"), length(var("rows"))), compare("lt", var("j"), length(var("rows")))),
            bind([("left", at(var("rows"), var("i"))), ("right", at(var("rows"), var("j")))],
                branch(or_(compare("eq", get(var("left"), "/parent"), var("j")), compare("eq", get(var("right"), "/parent"), var("i")), references), const(1.0), const(0.0))), const(0.0)))
    functions["construction.edges"] = function(["rows", "i"], bind([
        ("edges", map_(range_(const(nodes)), "j", edge)),
        ("sum", fold(var("edges"), "edge", const(0.0), arithmetic("add", var("acc"), var("edge")))),
    ], map_(var("edges"), "edge", arithmetic("div", var("edge"), var("sum")))))
    empty_row = const({"path": [], "kind": "null", "value": None, "unit": None, "frame": None})
    label_rows = map_(range_(const(nodes)), "i", call("construction.label",
        branch(compare("lt", var("i"), length(var("rows"))), at(var("rows"), var("i")), empty_row)))
    numeric_rows = map_(range_(const(nodes)), "i", branch(compare("lt", var("i"), length(var("rows"))),
        call("construction.numeric", at(var("rows"), var("i"))), const([0.0] * 16)))
    valid_values = map_(range_(const(nodes)), "i", branch(compare("lt", var("i"), length(var("rows"))), const(1.0), const(0.0)))
    edge_rows = map_(range_(const(nodes)), "i", call("construction.edges", var("rows"), var("i")))
    values = [
        ("rows", call("construction.walk", var("construction"), const(None), const([]), const(0), const(None), const(None), const([]))),
        ("labels", record(shape=const([1, nodes, tokens]), values=flat(label_rows))),
        ("fields", record(shape=const([1, nodes, 16]), values=flat(numeric_rows))),
        ("valid", record(shape=const([1, nodes]), values=valid_values)),
        ("edges", record(shape=const([1, nodes, nodes]), values=flat(edge_rows))),
        ("encoded", get(native_invocation(namespace, entries["construction_fields"], record(labels=var("labels"), fields=var("fields"), adjacency=var("edges"), valid=var("valid"))), "/result/outputs")),
        ("condition", branch(compare("eq", var("construction"), const(None)),
            record(shape=const([1, nodes, plan["context_width"]]), values=const([0.0] * (nodes * plan["context_width"]))), get(var("encoded"), "/context"))),
        ("condition_mask", branch(compare("eq", var("construction"), const(None)), const([0.0] * nodes), get(var("valid"), "/values"))),
    ]
    result = record(
        context=record(shape=const([1, plan["context_shape"][1] + nodes, plan["context_width"]]),
                       values=concat(get(var("context"), "/values"), get(var("condition"), "/values"))),
        mask=record(shape=const([1, 1, 1, plan["context_shape"][1] + nodes]), values=concat(get(var("mask"), "/values"), var("condition_mask"))),
        retained=record(nativeConstruction=var("construction"), fields=var("rows"), projection=const("owned-typed-fields/1"),
                        canonicalAuthorityChanged=const(False), receiverAdaptation=const(False)))
    functions["construction.context"] = function(["construction", "context", "mask"], bind(values, result))
    return functions


def condition_bindings(inputs, *, visual=False):
    if visual:
        from .visual_knowledge_native import visual_knowledge_bindings
        source = [*visual_knowledge_bindings(inputs), ("native_construction", get(var("visual_knowledge"), "/native"))]
    else:
        source = [("native_construction", get(inputs, "/nativeConstruction", None))]
    return [
        *source,
        ("construction_context", call("construction.context", var("native_construction"), get(var("encoded"), "/context"), get(var("encoded"), "/mask"))),
        ("encoded", merge(var("encoded"), record(context=get(var("construction_context"), "/context"), mask=get(var("construction_context"), "/mask")))),
    ]
