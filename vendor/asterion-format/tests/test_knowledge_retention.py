"""Future exact-source reconstruction regressions; intentionally unexecuted.

Small fault-injection cases check capability boundaries. The native case uses
the separately granted complete acquired files from collection acceptance,
actually stages a successor, and independently reads both signed containers.
It never treats declared metadata or the synthetic cases as quality evidence.
"""
from copy import deepcopy
from dataclasses import replace
from pathlib import Path
import uuid

import pytest

from asterion.knowledge_providers import Assembly, KnowledgeProvider, ordinary_contract
from asterion.knowledge_retention import RetainedKnowledge
from asterion.owned.contracts import Budget, NativeContext, NativeHandle, OwnedFault
from asterion.owned.creator import WorkItem
from asterion.owned.independent_package import IndependentPackageReader, Limits
from asterion.owned.native_backend import SessionBackend
from test_owned_collection_native import actual_collection_case, register


def boundary_fixture():
    namespace = str(uuid.uuid4())
    identity = lambda: namespace + ":" + str(uuid.uuid4())
    profile, model, resource, mechanism, program = (identity() for _ in range(5))
    contract = ordinary_contract("authored", "retained-law", ["native"], ["native"])
    records = {("objects", profile): {"id": profile, "type": "asterion:profile", "payload": {
        "content": {"character.model": [model]}, "operations": {"actual.private-law": mechanism}, "data": {
            "character": {"identity": {"canonicalForm": "CH000001"}},
            "constructionIdentityMap": {"asterion.profile": profile, "character/model": model,
                "mechanism/actual.private-law": mechanism, "program/actual.private-law": program}}}},
        ("objects", model): {"id": model, "kind": "Object", "type": "native:representation", "payload": {
            "resource": resource, "mime": "model/gltf-binary", "frame": "actual-retained-frame", "units": "m",
            "typed": {"shape": [1], "values": [2 ** 60 + 1], "dtype": "uint64"}, "uncertainty": {"hidden": "unobserved"}}},
        ("objects", resource): {"id": resource, "kind": "Object", "type": "native:resource", "payload": {
            "mime": "model/gltf-binary", "size": 12, "sha256": "a" * 64, "chunks": [{"chunk": "b" * 64, "bytes": 12, "kind": 6}]}},
        ("mechanisms", mechanism): {"id": mechanism, "kind": "Mechanism", "type": "owned:knowledge-closure", "payload": {
            "program": program, "contract": contract, "body": {"chunk": "c" * 64, "bytes": 16, "kind": 6}, "bodySha256": "d" * 64}},
        ("objects", program): {"id": program, "kind": "Object", "type": "owned:native-program", "payload": {
            "schema": "asterion.program/1", "version": 1, "body": {"op": "input", "path": ""}}}}
    manifest = {"schema": "asterion.native-manifest-metadata/1", "namespace": namespace, "revision": "e" * 64,
        "manifestChunk": "f" * 64, "profile": "K01", "complete": True, "canonicalMutation": False,
        "evidenceRoots": ["1" * 64], "dependencies": [{"namespace": "independent-dependency", "revision": "pinned-dependency",
            "manifestChunk": "actual-dependency-manifest", "class": 3, "policy": {"scope": "retained-optional-use"}}],
        "exports": {"asterion.profile": {"object": profile, "contractHash": "2" * 64, "closureHash": "3" * 64, "policy": {}},
            "actual.private-law": {"object": mechanism, "contractHash": "4" * 64, "closureHash": "5" * 64,
                "policy": {"purpose": "exact-existing-owner-policy", "delegable": False}}}}
    handle = NativeHandle(namespace, manifest["revision"], profile, "retained-knowledge", "native", "actual-query-only", generation=2)
    class BoundaryBackend:
        def __init__(self):
            self.calls = []
        def _request(self, request, budget):
            self.calls.append(deepcopy(request))
            assert request["method"] == "nativeQuery" and request["namespace"] == namespace and request["revision"] == handle.revision
            assert request["lease"] == handle.lease and request["generation"] == handle.generation
            if request["operation"] == "manifestMetadata":
                return deepcopy(manifest)
            value = deepcopy(records[(request["kind"], request["id"])])
            if request.get("pointer") == "/payload/contract":
                value = {"id": request["id"], "present": True, "value": value["payload"]["contract"]}
            return {"namespace": namespace, "revision": handle.revision, "complete": True, "records": [value]}
    budget = Budget(64 << 20, 1_000_000, 64 << 20)
    context = NativeContext(BoundaryBackend(), {namespace: handle.revision}, (handle,), (), frozenset(), budget)
    item = WorkItem("CH000001", "K01", "reconstruct", handle.revision, (), namespace, "actual-granted-reconstruction",
        ("independent-current-profile",), {"namespace": namespace, "export_policy": {}, "retainedCharacter": {"manifestChunk": manifest["manifestChunk"]}}, 9)
    return item, context, records, manifest, {"profile": profile, "model": model, "resource": resource, "mechanism": mechanism, "program": program}


def selected(reader, identity, operation=None):
    return {"namespace": reader.handle.namespace, "revision": reader.handle.revision, "object": identity,
        **({"operation": operation} if operation is not None else {})}


def test_retention_uses_actual_prior_state_and_exact_native_types_without_media_or_weight_reads():
    item, context, records, manifest, ids = boundary_fixture()
    retained = RetainedKnowledge.open(item, context, context.budget)
    current = retained.work_item()
    assert current.objective["previous_native_state"] == records[("objects", ids["profile"])]["payload"]["data"]
    assembly = Assembly(current, context.budget, item.authority, retained=retained)
    descriptor = retained.descriptor({"retainedObject": selected(retained, ids["model"])})
    asset = assembly.asset("character/model", descriptor, role="character.model")
    retained.operation(assembly, selected(retained, ids["mechanism"], "actual.private-law"))
    retained.finish(assembly)
    native = assembly.finish()
    assert asset == ids["model"]
    assert native["records"]["objects"][asset]["payload"]["typed"] == {"shape": [1], "values": [2 ** 60 + 1], "dtype": "uint64"}
    assert native["records"]["mechanisms"][ids["mechanism"]] == records[("mechanisms", ids["mechanism"])]
    assert native["records"]["objects"][ids["program"]] == records[("objects", ids["program"])]
    assert native["chunks"] == [] and native["owned_models"] == []
    assert native["dependencies"] == manifest["dependencies"]
    export = native["exports"]["actual.private-law"]
    assert export["contract"] == manifest["exports"]["actual.private-law"]["contractHash"]
    assert export["policy"] == manifest["exports"]["actual.private-law"]["policy"]
    assert "closure" not in export and "closureHash" not in export
    assert native["data"]["constructionUncertainty"][0]["uncertainty"]["native"] == {"hidden": "unobserved"}
    assert all(call["operation"] in ("get", "manifestMetadata") for call in context.backend.calls)


def test_generated_handles_paths_bytes_and_replacement_resource_claims_are_refused():
    item, context, _, _, ids = boundary_fixture()
    retained = RetainedKnowledge.open(item, context, context.budget)
    binding = selected(retained, ids["model"])
    for descriptor in ({"retainedObject": {**binding, "revision": "0" * 64}},
                       {"retainedObject": {**binding, "object": item.authority + ":" + str(uuid.uuid4())}},
                       {"retainedObject": {**binding, "lease": "invented-capability"}},
                       {"retainedObject": binding, "path": "/ungranted/host/path"},
                       {"retainedObject": binding, "native": {"vertices": [[1, 2, 3]]}}):
        with pytest.raises(OwnedFault):
            retained.descriptor(descriptor)
    assembly = Assembly(retained.work_item(), context.budget, item.authority, retained=retained)
    assembly.asset("character/model", {"retainedObject": binding}, role="character.model")
    changed = deepcopy(retained.read("objects", ids["resource"]))
    changed["payload"]["sha256"] = "0" * 64
    assembly.records["objects"][ids["resource"]] = changed
    with pytest.raises(OwnedFault) as failure:
        retained.finish(assembly)
    assert failure.value.code == "retained_content_conflict"
    with pytest.raises(OwnedFault):
        RetainedKnowledge.open(item, replace(context, handles=()), context.budget)


def test_materialized_character_identifiers_keep_their_original_construction_keys():
    item, context, records, _, ids = boundary_fixture()
    feature = item.authority + ":" + str(uuid.uuid4())
    records[("objects", ids["profile"])]["payload"]["data"]["constructionIdentityMap"]["character/feature/approved-anchor"] = feature
    retained = RetainedKnowledge.open(item, context, context.budget)
    assembly = Assembly(retained.work_item(), context.budget, item.authority, retained=retained)
    assert assembly.source_label("character/feature/", feature) == "character/feature/approved-anchor"
    assert assembly.identity(assembly.source_label("character/feature/", feature)) == feature
    with pytest.raises(OwnedFault):
        assembly.source_label("character/feature/", item.authority + ":" + str(uuid.uuid4()))


def test_failed_original_knowledge_proposal_must_consume_actual_corrective_evidence():
    source = {"derivative": "K01", "knowledge": {"identity": {"canonicalForm": "CH000001"}}}
    item, context, _, _, _ = boundary_fixture()
    item = replace(item, evidence_roots=("actual-prior-proposal", "independent-counterexample"),
        objective={"counterexamples": [{"source_hash": "independent-counterexample", "independently_reproduced": True}]})
    with pytest.raises(OwnedFault) as failure:
        KnowledgeProvider("K01", None)._proposal(item, [{"native": source, "root": "actual-prior-proposal"}], context, context.budget)
    assert failure.value.code == "unacquired_knowledge_correction"


def test_actual_retained_native_components_survive_guarded_successor_staging(actual_collection_case):
    case = actual_collection_case
    with case["library"].open(case["taxonomyCopy"], **case["taxonomyOptions"]) as session:
        registered = register(case, session)
        receiver = session.request({"method": "capabilities"})
        backend = SessionBackend(session, expected_namespace=receiver["namespace"], expected_revision=receiver["revision"])
        handle = NativeHandle(registered["namespace"], registered["revision"], registered["object"], "retained-knowledge", "native",
            registered["lease"], lease_epoch=registered["lease_epoch"], generation=registered["generation"], selector=registered["selector"])
        budget = Budget(**case["inspectionBudget"])
        context = NativeContext(backend, {receiver["namespace"]: receiver["revision"], handle.namespace: handle.revision},
            (handle,), (), frozenset(), budget)
        item = WorkItem(case["canonicalIdentity"], "K01", "reconstruct", handle.revision, tuple(case["evidenceRoots"]), handle.namespace,
            "frozen-test-reconstruction-grant", ("independent-native-retention",), {"namespace": handle.namespace, "export_policy": {},
                "retainedCharacter": {"manifestChunk": registered["manifestChunk"]}}, 41)
        retained = RetainedKnowledge.open(item, context, budget)
        assembly = Assembly(retained.work_item(), budget, handle.namespace, retained=retained)
        model = retained.body["content"]["character.model"][0]
        assert assembly.asset("character/model", {"retainedObject": selected(retained, model)}, role="character.model") == model
        # This acceptance case must carry its actual acquired underlying vocal
        # realization, not a declaration that no future operator is available.
        identity_name = retained.body["data"]["character"]["voice"]["identityOperation"]
        identity = retained.operations[identity_name]
        retained.operation(assembly, selected(retained, identity, identity_name))
        retained.finish(assembly)
        assert assembly.chunks == []
        profile = deepcopy(retained.profile)
        profile["payload"]["data"]["retainedKnowledgeSource"] = assembly.data["retainedKnowledgeSource"]
        assembly.records["objects"][handle.object_id] = profile
        old_profile_export = retained.manifest["exports"]["asterion.profile"]
        exports = {**assembly.exports, "asterion.profile": {"object": handle.object_id,
            "contract": old_profile_export["contractHash"], "policy": old_profile_export["policy"],
            "closureRoots": [{"table": "objects", "id": handle.object_id}]}}
        request = {**case["construction"], "records": assembly.records, "chunks": [], "ownedRoots": [], "evidenceRoots": [],
            "validationReceipts": [], "exports": exports, "dependencies": assembly.dependencies, "expectedRevision": handle.revision,
            "baseFile": case["constructed"]["path"], "stagingPath": str(Path(case["construction"]["path"]).parent / "retained-native-candidate.asterion")}
        staged = case["library"].stage_candidate(request)
        assert staged["published"] is False and staged["state"] == "private_unpublished_candidate"
        inspected = (("objects", model), ("mechanisms", identity), ("objects", retained.operation_pins[identity_name]["program"]))
    old_budget, new_budget = Budget(**case["inspectionBudget"]), Budget(**case["inspectionBudget"])
    options = {"limits": Limits(**case["independentLimits"]), "trusted_keys": case["construction"]["trustedKeys"]}
    with Path(case["constructed"]["path"]).open("rb") as old_stream, Path(staged["candidateFile"]).open("rb") as new_stream:
        with IndependentPackageReader(old_stream, old_budget, revision=handle.revision, **options) as original, \
                IndependentPackageReader(new_stream, new_budget, revision=staged["revision"], **options) as successor:
            successor.closure()
            for table, identity in inspected:
                with original.semantic_record(table, identity) as old_record, successor.semantic_record(table, identity) as new_record:
                    assert old_record == new_record
            original.unchanged_source(); successor.unchanged_source()
    assert old_budget.reservations == 0 and new_budget.reservations == 0
