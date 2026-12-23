"""Future source fixtures for captured native Creator action authority.

No model, acquisition corpus, constructed file, or host action is run while
authoring these counterexamples. Execution belongs to the later authorized
acceptance phase.
"""
from copy import deepcopy

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.resolver import compile_operation, proposal_schema
from asterion.owned.structured import validate


def captured_scope():
    text = "Reconstruct the selected Art Style from the approved original studies"
    schema = {"type": "object", "properties": {
        "target": {"enum": ["authorized-style"]},
        "identity": {"const": "Existing owner identity"},
        "mode": {"const": "reconstruction"},
        "instruction": {"const": text},
        "evidence": {"type": "array", "minItems": 1, "maxItems": 2,
                     "items": {"enum": ["approved-study-one", "approved-study-two"]}},
    }, "required": ["target", "identity", "mode", "instruction", "evidence"], "additionalProperties": False}
    context = {"utterance": text, "revisions": {"creator": "actual-source-revision"},
               "construction_actions": {"actual-signed-action": {
                   "object": "creator:production", "action": "construct/file/K04/owned",
                   "input_schema": schema, "referents": ["creator:production"]}}}
    catalog = {"namespace": "creator", "revision": "actual-source-revision", "records": {},
               "editable_fields": {}, "creative_operations": {}, "query_limit": 16}
    proposal = {"kind": "construction", "action": "actual-signed-action", "parameters": {
        "target": "authorized-style", "identity": "Existing owner identity", "mode": "reconstruction",
        "instruction": text, "evidence": ["approved-study-one", "approved-study-two"]}}
    return context, catalog, proposal


def test_actual_captured_construction_is_deterministic_and_preserves_its_complete_instruction():
    context, catalog, proposal = captured_scope()
    assert validate(proposal, proposal_schema(context, catalog))
    actual = compile_operation(proposal, context, catalog)
    assert actual == compile_operation(deepcopy(proposal), deepcopy(context), deepcopy(catalog))
    assert actual["parameters"]["instruction"] == context["utterance"]
    assert actual["referents"] == ["creator:production"]
    assert actual["namespace"] == "creator"


@pytest.mark.parametrize("field,value", [
    ("target", "ungranted-destination"), ("evidence", ["ungranted-original"]),
    ("instruction", "Replace a different canonical file"), ("signingKeyFile", "/ungranted/key"),
    ("publicationGrant", True), ("expectedRevision", "another-source-revision"),
])
def test_linguistic_construction_cannot_create_host_capabilities_or_retarget_evidence(field, value):
    context, catalog, proposal = captured_scope()
    proposal["parameters"][field] = value
    assert not validate(proposal, proposal_schema(context, catalog))
    with pytest.raises(OwnedFault):
        compile_operation(proposal, context, catalog)


def test_absent_signed_action_cannot_be_recovered_from_a_generated_action_name():
    context, catalog, proposal = captured_scope()
    proposal["action"] = "generated-constructor"
    with pytest.raises(OwnedFault):
        compile_operation(proposal, context, catalog)
