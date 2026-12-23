"""E09 value-tree decoding shared by initial and full-closure programs.
No specialist, training or tensor runtime imports are needed to emit it.
"""
from .resolver_native import const, var, array, get, at, bind, call, compare, branch, map_, filter_, concat, require, function
from .production_native import length, integer
from .construction_native import and_, flat, range_, fold


def all_(value, name, condition):
    return compare("eq", length(filter_(value, name, condition)), length(value))


def tree_functions():
    functions = {}
    row, kind = var("row"), get(var("row"), "/kind")
    functions["tree.children"] = function(["row"], branch(compare("eq", kind, const("array")), get(row, "/items"),
        branch(compare("eq", kind, const("object")), map_(get(row, "/entries"), "entry", get(var("entry"), "/value")), const([]))))
    functions["tree.child"] = function(["child", "current", "count", "completed"], require(and_(
        compare("gt", var("child"), var("current")), compare("lt", var("child"), var("count"))),
        at(var("completed"), integer("sub", integer("sub", var("child"), var("current")), const(1))), "ordered-native-tree-child"))
    decoded = branch(compare("eq", kind, const("null")), const(None), branch(compare("in", kind, const(["boolean", "integer", "number", "string"])), get(row, "/value"),
        branch(compare("eq", kind, const("array")), map_(get(row, "/items"), "child", call("tree.child", var("child"), var("current"), var("count"), var("completed"))),
            require(compare("eq", kind, const("object")), {"op": "object", "entries": map_(get(row, "/entries"), "entry", array(get(var("entry"), "/key"),
                call("tree.child", get(var("entry"), "/value"), var("current"), var("count"), var("completed"))))}, "typed-native-tree-node"))))
    functions["tree.node"] = function(["row", "current", "count", "completed"], require(compare("eq", get(row, "/id"), var("current")), decoded, "ordered-native-tree-identity"))
    functions["tree.decode"] = function(["proposal"], bind([
        ("nodes", get(var("proposal"), "/nodes")), ("count", length(var("nodes"))),
        ("children", flat(map_(var("nodes"), "row", call("tree.children", row)))),
        ("tree", require(and_(compare("gt", var("count"), const(0)), compare("eq", get(var("proposal"), "/root"), const(0)),
            compare("eq", length(var("children")), integer("sub", var("count"), const(1))),
            compare("eq", length({"op": "unique", "value": var("children")}), length(var("children"))),
            all_(var("children"), "child", and_(compare("gt", var("child"), const(0)), compare("lt", var("child"), var("count"))))), const(True), "one-complete-native-tree")),
        ("values", fold(range_(var("count")), "offset", const([]), bind([
            ("current", integer("sub", integer("sub", var("count"), const(1)), var("offset"))),
        ], concat(array(call("tree.node", at(var("nodes"), var("current")), var("current"), var("count"), var("acc"))), var("acc"))))),
    ], at(var("values"), const(0))))
    return functions
