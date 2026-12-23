"""Future compiler fixture for exact pinned reuse of observed mixed subregions."""
import pytest

from asterion.knowledge_character_hull import install_retained_mixed_subregions
from asterion.owned.contracts import OwnedFault


class InstalledCharacterOperations:
    namespace="fixture-character"

    def __init__(self):
        self.operations = {}
        self.data = {}
        self.objects = {}

    def program(self, name, program, contract, **flags):
        self.operations[name] = program, contract

    def identity(self, key):
        return self.namespace+":"+key

    def object(self, name, kind, payload, **flags):
        key=self.identity(name)
        self.objects[key]={"type":kind,"payload":payload,**flags}
        return key


def nodes(value):
    yield value
    if isinstance(value, dict):
        for child in value.values():
            yield from nodes(child)
    elif isinstance(value, (list, tuple)):
        for child in value:
            yield from nodes(child)


def test_retained_native_region_call_is_a_scoped_read_not_a_reconstruction_or_receiver_fit():
    operations = InstalledCharacterOperations()
    approval = {"schema": "asterion.character-retained-measured-subregions/1", "candidateDigest": "a" * 64,
                "candidate": {"namespace": "scope", "revision": "checkpoint", "object": "scope:candidate"},
                "evidenceRoot": "observed-candidate", "maximumReadRegions": 2}
    membership = {"maximumMixedFacetSubcells": 16, "characterForm": "form", "registeredPoseSha256": "b" * 64,
                  "bareConfigurationSha256": "c" * 64, "equippedConfigurationSha256": "d" * 64}
    install_retained_mixed_subregions(operations, approval, membership, {"observed-candidate"})
    compiled, _ = operations.operations["character.surface.read-measured-subregions"]
    expressions = [x for x in nodes(compiled) if isinstance(x, dict)]
    assert sum(x.get("op") == "native.query" for x in expressions) == 1
    assert not any(x.get("op") == "geometry.infer-character-hull" for x in expressions)
    assert any(x.get("domain") == "K01-retained-measured-mixed-subregions/v1" for x in expressions)
    approval["candidate"]["revision"] = "self"
    with pytest.raises(OwnedFault, match="exact prior revision"):
        install_retained_mixed_subregions(operations, approval, membership, {"observed-candidate"})


def test_attached_body_reuse_has_distinct_scope_and_does_not_reconstruct():
    operations = InstalledCharacterOperations()
    approval = {"schema": "asterion.character-retained-measured-body-attachments/1",
                "candidateDigest": "a" * 64, "candidate": {"namespace": "scope", "revision": "checkpoint", "object": "scope:candidate"},
                "evidenceRoot": "verified-body", "maximumReadRegions": 2}
    membership = {"maximumMixedFacetSubcells": 16, "characterForm": "form", "registeredPoseSha256": "b" * 64,
                  "bareConfigurationSha256": "c" * 64, "equippedConfigurationSha256": "d" * 64}
    with pytest.raises(OwnedFault, match="original controlled acquisition enrollment"):
        install_retained_mixed_subregions(operations, approval, membership, {"verified-body"}, body_attachment=True)
    membership["independentBody"] = {"maximumCrossIntersectionPairs": 128}
    with pytest.raises(OwnedFault, match="original controlled acquisition enrollment"):
        install_retained_mixed_subregions(operations, approval, membership, {"verified-body"})
    install_retained_mixed_subregions(operations, approval, membership, {"verified-body"}, body_attachment=True)
    operation, _ = operations.operations["character.surface.read-measured-body-attachments"]
    expressions = [x for x in nodes(operation) if isinstance(x, dict)]
    assert sum(x.get("op") == "native.query" for x in expressions) == 1
    assert not any(x.get("op") == "geometry.infer-character-hull" for x in expressions)
    assert any(x.get("domain") == "K01-retained-measured-body-attachments/v1" for x in expressions)
    assert any(isinstance(x, str) and x.endswith("/actualLocallyAttachedMeasuredSurfaces") for x in nodes(operation))


def test_retained_semantic_study_uses_original_mesh_payload_and_exact_layer_not_a_new_fit():
    from asterion.knowledge_character_hull import install_retained_semantic_studies
    operations = InstalledCharacterOperations()
    grant = {"schema": "asterion.character-retained-semantic-surface-studies/1",
             "candidate": {"namespace": "scope", "revision": "pinned", "object": "scope:study"},
             "evidenceRoot": "study-root", "candidateDigest": "a"*64, "maximumReadRegions": 2,
             "layer": "measured-surface", "frame": "registered", "originalComponent": "body"}
    scope = {"characterForm": "canonical-form", "layers": {"measured-surface": {"features": {"hand": "primary"}}}}
    install_retained_semantic_studies(operations, grant, scope, 10, {"study-root"})
    operation, _ = operations.operations["character.surface.read-semantic-studies"]
    expressions = [x for x in nodes(operation) if isinstance(x, dict)]
    assert sum(x.get("op") == "native.query" for x in expressions) == 1
    assert not any(x.get("op") == "geometry.infer-character-hull" for x in expressions)
    assert any(x.get("domain") == "K01-retained-observed-semantic-surface-studies/v1" for x in expressions)
    grant["layer"] = "other"
    with pytest.raises(OwnedFault, match="observed layer"):
        install_retained_semantic_studies(operations, grant, scope, 10, {"study-root"})


def test_matched_body_reopens_exact_owned_rig_and_actual_diffuse_without_refitting():
    from asterion.knowledge_character_hull import install_retained_matched_body
    operations = InstalledCharacterOperations()
    geometry = "b"*64
    grant = {"schema": "asterion.character-retained-matched-rig-appearance/1",
             "candidate": {"namespace": "scope", "revision": "immutable", "object": "scope:body"},
             "evidenceRoot": "matched-root", "candidateDigest": "a"*64}
    membership = {"characterForm": "actual-form", "registeredPoseSha256": "c"*64, "independentBody": {
        "rigBinding": {"measuredAttachmentRegion": 0, "bindingGeometryDigest": geometry, "rigCatalogDigest": "d"*64},
        "retainedAppearance": {"bodySurface": "local-measured-attachment", "measuredAttachmentRegion": 0,
                               "measuredAttachmentGeometrySha256": geometry}}}
    install_retained_matched_body(operations, grant, membership, {"matched-root"})
    program, _ = operations.operations["character.surface.read-matched-rig-appearance"]
    expressions = [x for x in nodes(program) if isinstance(x, dict)]
    assert sum(x.get("op") == "native.query" for x in expressions) == 1
    assert not any(x.get("op") == "geometry.infer-character-hull" for x in expressions)
    assert any(x.get("domain") == "K01-retained-matched-rig-diffuse-attachment/v1" for x in expressions)
    from asterion.owned.motion_native import character_scene_function
    spatial = list(nodes(character_scene_function()))
    assert sum(x.get("op") == "native.query" for x in spatial if isinstance(x, dict)) == 1
    assert "asterion.character-matched-spatial-source/1" in spatial
    assert "world-joint-times-inverse-bind" in spatial
    assert any(isinstance(x, dict) and x.get("domain") == "K01-retained-matched-rig-diffuse-attachment/v1" for x in spatial)
    membership["independentBody"]["retainedAppearance"]["measuredAttachmentRegion"] = 1
    with pytest.raises(OwnedFault, match="same separately enrolled"):
        install_retained_matched_body(operations, grant, membership, {"matched-root"})


def test_editable_character_read_reopens_same_record_for_native_choice_and_adjustment():
    from asterion.knowledge_character_surface_completion import (
        EDITABLE_BODY_POINTER, EDITABLE_BODY_RECORD_DOMAIN, install_editable_reconstructed_body)
    from asterion.knowledge_providers import Program, _validate_program
    from asterion.owned.motion_native import editable_character_scene_function

    operations=InstalledCharacterOperations()
    grant={"schema":"asterion.character-retained-editable-reconstruction/1",
        "candidate":{"namespace":"body-scope","revision":"exact-signed-revision","object":"body-scope:reconstruction"},
        "evidenceRoot":"original-attached-result","candidateDigest":"a"*64,"bindingGeometryDigest":"b"*64,
        "attachmentCorrespondenceDigest":"c"*64,"registeredPoseSha256":"d"*64,"bareConfigurationSha256":"e"*64}
    grant["portableView"]={"schema":"asterion.character-conventional-diffuse-view-policy/1","maximumSubdivisions":16,
        "maximumVertices":1024,"maximumTriangles":1024,"maximumEncodedBytes":1<<20,"maximumReopenedIntersectionPairs":32768,
        "maximumLinearChannelError":0.02,"maximumCoordinateErrorMetres":1e-6}
    form={"identity":{"canonicalForm":"actual-form"},"nativeEditableReconstructedBody":grant}
    install_editable_reconstructed_body(operations,form,{"original-attached-result"})
    read,contract=operations.operations["character.surface.read-editable-reconstruction"]
    edit,_=operations.operations["character.surface.adjust-inferred-reconstruction"]
    export,export_contract=operations.operations["character.surface.export-editable-reconstruction"]
    spatial=editable_character_scene_function()
    for executable in (read,edit,export,{"schema":"asterion.program/1","body":spatial["body"],"functions":{}}):
        _validate_program(executable,set())
        terms=list(nodes(executable))
        assert terms.count(EDITABLE_BODY_POINTER)==1
        assert sum(isinstance(entry,dict) and entry.get("op")=="native.query" for entry in terms)==1
        assert any(isinstance(entry,dict) and entry.get("domain")==EDITABLE_BODY_RECORD_DOMAIN for entry in terms)
    assert "spatialSceneSource" in contract["outputs"]
    assert "geometry.complete-character-surface" in list(nodes(edit))
    assert "asterion.character-export-editable-reconstruction/1" in list(nodes(export))
    assert "nativeExactBodyChanged" in export_contract["outputs"]
    assert "not-substituted-by-editable-frozen-body" in list(nodes(spatial))
    from asterion.knowledge_character_edit_publication import (
        ADJUSTED_ATTACHMENT_DOMAIN,ADJUSTED_GEOMETRY_DOMAIN,ADJUSTMENT_DOMAIN,PORTABLE_EXPORT,READ,RECONCILE,SLOT_POINTER,SPATIAL_SCHEMA,STAGE,
    )
    stage,_=operations.operations[STAGE]
    reconcile,_=operations.operations[RECONCILE]
    reopen,reopen_contract=operations.operations[READ]
    current_export,current_export_contract=operations.operations[PORTABLE_EXPORT]
    for executable in (stage,reconcile,reopen,current_export):
        _validate_program(executable,set())
    assert operations.data["mandatoryReconciliation"]==[RECONCILE]
    slot=operations.data["retainedInferredReconstructionAdjustment"]["record"]
    assert operations.objects[slot]["evidence"]==("original-attached-result",)
    assert reopen_contract==contract
    current_terms=list(nodes(current_export))
    assert current_terms.count(SLOT_POINTER)==1 and EDITABLE_BODY_POINTER not in current_terms
    assert "asterion.character-export-adjusted-reconstruction/1" in current_terms
    assert "/request/candidateDigest" in current_terms
    assert "nativeExactBodyChanged" in current_export_contract["outputs"]
    assert "owner-adjustment-request" in list(nodes(stage))
    assert "no-caller-body-buffer-or-side-effect-in-inferred-edit" in list(nodes(reconcile))
    assert "geometry.complete-character-surface" in list(nodes(reconcile))
    assert EDITABLE_BODY_POINTER in list(nodes(reconcile))
    assert "originalMeasuredAtomsUnchanged" in "/".join(x for x in nodes(reconcile) if isinstance(x,str))
    assert all(x.get("op") not in ("geometry.complete-character-surface","native.invoke") for x in nodes(reopen) if isinstance(x,dict))
    assert SLOT_POINTER in list(nodes(spatial)) and SPATIAL_SCHEMA in list(nodes(spatial))
    for expected in (ADJUSTED_GEOMETRY_DOMAIN,ADJUSTED_ATTACHMENT_DOMAIN,ADJUSTMENT_DOMAIN):
        assert any(x.get("domain")==expected for x in nodes(reopen) if isinstance(x,dict))
        assert any(x.get("domain")==expected for x in nodes(spatial) if isinstance(x,dict))
    grant["candidate"]["revision"]="self"
    with pytest.raises(OwnedFault,match="exact immutable"):
        install_editable_reconstructed_body(operations,form,{"original-attached-result"})


def test_reconstructed_rig_uses_ordinary_exact_E04_clip_without_requiring_posed_material():
    from asterion.knowledge_character_surface_completion import (
        RECONSTRUCTED_RIG_DIGEST_DOMAIN, RECONSTRUCTED_RIG_POINTER, install_retained_reconstructed_rig)
    from asterion.knowledge_providers import _validate_program
    from asterion.owned.motion_native import character_scene_function

    operations=InstalledCharacterOperations()
    grant={"schema":"asterion.character-retained-verified-reconstructed-rig/1",
        "candidate":{"namespace":"body-scope","revision":"exact-signed-revision","object":"body-scope:reconstruction"},
        "evidenceRoot":"verified-reconstructed-rig","candidateDigest":"a"*64,"bindingGeometryDigest":"b"*64,
        "attachmentCorrespondenceDigest":"c"*64,"restPoseSha256":"d"*64,"rigCatalogDigest":"e"*64}
    character={"identity":{"canonicalForm":"actual-form"},"nativeReconstructedRig":grant}
    install_retained_reconstructed_rig(operations,character,{"verified-reconstructed-rig"})
    operation,contract=operations.operations["character.surface.read-reconstructed-rig"]
    reader=character_scene_function()
    for executable in (operation,{"schema":"asterion.program/1","body":reader["body"],"functions":{}}):
        _validate_program(executable,set())
        terms=list(nodes(executable))
        assert terms.count(RECONSTRUCTED_RIG_POINTER)==1
        assert any(isinstance(x,dict) and x.get("domain")==RECONSTRUCTED_RIG_DIGEST_DOMAIN for x in terms)
        assert "asterion.character-reconstructed-rig-spatial-source/1" in terms
        assert not any(isinstance(x,dict) and x.get("op") in ("geometry.fit-skin","geometry.infer-character-hull") for x in terms)
    assert contract["id"]=="asterion.character.surface-read-matched-rig-appearance/1"
