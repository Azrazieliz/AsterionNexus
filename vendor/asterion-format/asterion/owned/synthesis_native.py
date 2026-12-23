"""E09-owned proposals of new typed architectures and acquisition objectives.

The returned programs contain actual executable tensor graphs and explicit
parameter construction, not a description of a future network. New parameter
storage remains honestly unacquired until separately granted optimization.
Static type checking, acquisition and independent admission retain distinct
receipts; generating a proposal never authorizes host effects.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .closure_native import DERIVATIVES, tree_functions
from .graph_contract import OPERATORS
from .resolver_native import const, var, record, get, bind, call, compare, merge, require, map_, at
from .production_native import length, native_invocation, value_functions
from .construction_native import and_
from .identification_native import all_, keys


def architecture_program(namespace, plan, operations):
    derivative = plan["derivative"]
    if derivative not in DERIVATIVES:
        raise OwnedFault("invalid_derivative", "Owned architecture synthesis targets an actual established derivative")
    limits = plan["architecture_limits"]
    fields = {"maximum_nodes", "maximum_parameters", "maximum_tensor_elements", "maximum_total_elements"}
    if set(limits) != fields or any(type(value) is not int or value <= 0 for value in limits.values()):
        raise OwnedFault("invalid_synthesis_scope", "Owned graph synthesis requires its exact resource bounds")
    decoder = operations[plan["entries"]["architecture"]]
    inputs = {"op":"input", "path":""}
    graph, row = var("graph"), var("row")
    body = bind([
        ("decoded", get(native_invocation(namespace, decoder, record(captured_context=record(task=inputs,
            nativeOperators=const(sorted(OPERATORS)), architectureLimits=const(limits),
            representation=const("actual-native-graph-with-owned-parameter-initialization-and-evidence-bound-objectives")))), "/result")),
        ("selected", call("choose", var("decoded"), get(inputs, "/seed"), get(inputs, "/deterministic", True))),
        ("proposal", call("tree.decode", get(var("selected"), "/value"))),
        ("architecture", get(var("proposal"), "/architecture")),
        ("identity", require(and_(compare("eq", get(var("architecture"), "/profile"), const(derivative)),
            compare("eq", get(var("architecture"), "/version"), const(1)), compare("eq", get(var("architecture"), "/kind"), const("native-graph")),
            compare("eq", get(var("architecture"), "/limits"), const(limits)),
            compare("gt", length(keys(get(var("architecture"), "/programs"))), const(0)),
            compare("gt", length(keys(get(var("architecture"), "/parameters"))), const(0)),
            compare("le", length(keys(get(var("architecture"), "/parameters"))), const(limits["maximum_parameters"]))), const(True), "owned-proposed-architecture-scope")),
        ("operators", require(all_(map_({"op":"entries", "value":get(var("architecture"), "/programs")}, "pair", at(var("pair"), const(1))), "graph", and_(
            compare("eq", get(graph, "/version"), const(1)), compare("eq", get(graph, "/origin"), const("asterion-developed")),
            compare("le", length(get(graph, "/nodes")), const(limits["maximum_nodes"])),
            all_(get(graph, "/nodes"), "row", compare("in", get(row, "/op"), const(sorted(OPERATORS)))))), const(True), "actual-native-operator-algebra")),
        ("source", record(namespace=const(namespace), revision=get(inputs, "/revision"), operation=const(plan["operation"]),
            seed=get(inputs, "/seed"), evidence=get(inputs, "/evidence"), objective=get(inputs, "/objective"))),
        ("architecture", merge(var("architecture"), record(source=var("source")))),
    ], record(architectureProposal=record(architecture=var("architecture"), acquisition=get(var("proposal"), "/acquisition"),
        rationale=get(var("proposal"), "/rationale"), uncertainty=get(var("proposal"), "/uncertainty"),
        nativeContracts=get(var("proposal"), "/nativeContracts")), derivative=const(derivative), sourceRevision=get(inputs, "/revision"),
        state=const("unaccepted-owned-architecture"), canonicalWrite=const(False), acquisitionPerformed=const(False),
        requiredVerification=const(["complete-native-type-algebra", "authorized-evidence-acquisition", "actual-parameter-learning", "portable-numerical-conformance", "independent-product-admission"])))
    return {"schema":"asterion.program/1", "numericPolicy":"strict-reference-v1",
        "functions":{**value_functions(), **tree_functions()}, "body":body}
