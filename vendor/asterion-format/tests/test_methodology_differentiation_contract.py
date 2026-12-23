"""Static regression fixtures for K02 diversity and cohort authority.

Native realization and independent artistic evaluation remain separate.
"""
from asterion.knowledge_methodology_archive import _selection_functions
from asterion.knowledge_providers import C, Call, Q, V, compile_methodology_population


def terms(node):
    if isinstance(node, dict):
        yield node
        for child in node.values():
            yield from terms(child)
    elif isinstance(node, list):
        for child in node:
            yield from terms(child)


def test_archive_keeps_bound_cohorts_but_does_not_spend_equal_native_state_twice():
    functions = {}
    def define(name, parameters, body):
        functions[name] = {"parameters": parameters, "body": body}

    _selection_functions(functions, Call, define,
        {"bounds": {"maximumSelectionFrontier": 8, "maximumSelectionStates": 16}},
        lambda operation, inputs: Call(operation, inputs))

    initial = list(terms(functions["select-initial"]["body"]))
    assert any(node.get("op") == "unique" and node.get("key", {}).get("path") == "/nativeDigest"
               for node in initial)
    assert any(node.get("op") == "get" and node.get("path") == "/cohort" for node in initial)
    comparisons = [node for node in terms(functions["select-step"]["body"])
                   if node.get("op") == "compare" and node.get("operator") == "in"]
    assert any(node["args"][0].get("path") == "/nativeStateDigest"
               and node["args"][1].get("body", {}).get("path") == "/nativeStateDigest"
               for node in comparisons)


def test_zero_threshold_still_requires_positive_detected_native_separation():
    program = compile_methodology_population({"differentiation": {"minimumDistance": 0.0,
        "descriptors": {"outline": {"path": "/outline", "metric": "normalized-absolute", "scale": 1.0}}}})
    comparison = next(node for node in terms(program) if node.get("op") == "if"
                      and node.get("then") == C("distinct-under-native-metric"))
    guard = list(terms(comparison["condition"]))
    assert Q("gt", V("distance"), C(0.0)) in guard
    assert any(node.get("op") == "compare" and node.get("operator") == "ne"
               and [arg.get("path") for arg in node["args"]] == ["/nativeStateDigest", "/nativeStateDigest"]
               for node in guard)
