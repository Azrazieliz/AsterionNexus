"""Future source regression for receipt provenance in temporary-concept binding."""
from asterion.knowledge_providers import C, G, V, methodology_literal_bindings


def test_temporary_literal_fragment_and_receipt_share_one_actual_invocation():
    calls = []

    def invoke(operation, inputs):
        calls.append(operation)
        return {"op": "native.invoke", "request": {"operation": operation, "inputs": inputs}}

    source = methodology_literal_bindings(invoke)
    assert calls == ["methodology.literal"]

    def nodes(value):
        if isinstance(value, dict):
            yield value
            for child in value.values():
                yield from nodes(child)
        elif isinstance(value, list):
            for child in value:
                yield from nodes(child)

    all_nodes = list(nodes(source))
    assert sum(node.get("op") == "native.invoke" for node in all_nodes) == 1
    assert any(node.get("fields", {}).get("literalReceipt") == G(V("literalCall"), "/receipt")
               for node in all_nodes)
    guard = next(node for node in all_nodes if node.get("code") ==
                 "unresolved-or-unreceipted-literal-cannot-become-operative-knowledge")
    assert G(V("literalCall"), "/receipt", C(None)) in list(nodes(guard["condition"]))
