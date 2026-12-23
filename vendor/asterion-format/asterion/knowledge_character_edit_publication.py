"""Signed publication and readback of an original-bound K01 inferred-body edit.

This writes only an owner-editable frozen spatial view. It neither edits the
observations nor transfers the altered rest shape into a separately owned rig.
"""
from .knowledge_providers import At, Both, C, I, L, Len, List, Merge, Program, Q, R, Require, T, V, ordinary_contract
from .owned.knowledge_reconstruction_native import G
from .owned.character_scene_cooperation import character_diffuse_view_contract

STAGE="character.surface.stage-inferred-reconstruction-adjustment"
READ="character.surface.read-adjusted-reconstruction"
PORTABLE_EXPORT="character.surface.export-adjusted-reconstruction"
RECONCILE="character.surface.reconcile-inferred-reconstruction-adjustment"
SLOT_SCHEMA="asterion.character-retained-inferred-adjustment/1"
SPATIAL_SCHEMA="asterion.character-adjusted-frozen-spatial-source/1"
SLOT_POINTER="/payload/adjustment"
ADJUSTMENT_DOMAIN="K01-retained-inferred-character-adjustment/v1"
ADJUSTED_GEOMETRY_DOMAIN="K01-owner-adjusted-frozen-geometry/v1"
ADJUSTED_ATTACHMENT_DOMAIN="K01-owner-adjusted-no-original-rig-transfer/v1"


def _digest(value):
    return {"op":"digest","domain":ADJUSTMENT_DOMAIN,"value":value}


def _adjusted_geometry(body):
    return {"op":"digest","domain":ADJUSTED_GEOMETRY_DOMAIN,"value":G(body,"/adjustment/asset")}


def _adjusted_attachment(body):
    return {"op":"digest","domain":ADJUSTED_ATTACHMENT_DOMAIN,"value":R(geometry=_adjusted_geometry(body),
        original=G(body,"/original/attachmentCorrespondenceDigest"),rigTransferred=C(False))}


def _read_slot(slot):
    page=V("page")
    return L([("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
        id=C(slot),pointer=C(SLOT_POINTER))})],
        R(value=G(At(Require(Both(Q("eq",G(page,"/complete"),C(True)),Q("eq",Len(G(page,"/records")),C(1))),
            G(page,"/records"),"actual-local-K01-adjusted-body-slot"),C(0)),"/value"),
            handle=R(namespace=G(page,"/namespace"),revision=G(page,"/revision"),object=C(slot))))


def _edit_controls(request):
    return R(component=G(request,"/component"),region=G(request,"/region"),
        displacementMetres=G(request,"/displacementMetres"),fadeDistanceMetres=G(request,"/fadeDistanceMetres"))


def _original_authority(source, grant, handle):
    return R(candidateDigest=C(grant["candidateDigest"]),editableDigest=G(source,"/editableDigest"),
        bindingGeometryDigest=G(source,"/bindingGeometryDigest"),
        attachmentCorrespondenceDigest=G(source,"/attachmentCorrespondenceDigest"),
        registeredPoseSha256=G(source,"/reconstructionIdentity/registeredPoseSha256"),
        bareConfigurationSha256=G(source,"/reconstructionIdentity/bareConfigurationSha256"),
        characterForm=G(source,"/reconstructionIdentity/characterForm"),
        frame=G(source,"/reconstructionIdentity/frame"),handle=C(handle),evidenceRoot=C(grant["evidenceRoot"]),
        faceEvidence=G(source,"/faceEvidence"),restDiffuseAuthority=G(source,"/restDiffuseAuthority"),
        inferredEditRegions=G(source,"/inferredEditRegions"),appearanceCoverage=G(source,"/appearanceCoverage"))


def _proof(candidate, original_pin, source, handle):
    original=G(candidate,"/body/original")
    adjustment=G(candidate,"/body/adjustment")
    return Both(Q("eq",G(candidate,"/schema"),C(SLOT_SCHEMA)),
        Q("eq",G(candidate,"/state"),C("retained-owner-adjusted-inferred-body")),
        Q("eq",G(candidate,"/digest"),_digest(G(candidate,"/body"))),
        # A re-sealed slot is not evidence that its copy of the original
        # authority matches the immutable source needed for this actual edit.
        Q("eq",original,_original_authority(source,original_pin,handle)),
        *[Q("eq",G(adjustment,"/asset/"+field),G(source,"/asset/"+field))
          for field in ("lengthUnit","units","space","deformation","joints","materials","surfaceConstruction")],
        Q("eq",G(adjustment,"/state"),C("adjusted-inferred-native-body")),
        Q("eq",G(adjustment,"/source/bindingGeometryDigest"),G(original,"/bindingGeometryDigest")),
        Q("eq",G(adjustment,"/source/attachmentCorrespondenceDigest"),G(original,"/attachmentCorrespondenceDigest")),
        Q("eq",G(adjustment,"/source/editableDigest"),G(original,"/editableDigest")),
        Q("eq",G(adjustment,"/editReceipts/originalMeasuredAtomsUnchanged"),C(True)),
        Q("eq",G(adjustment,"/independentGeometryChecks/intersection"),C(False)),
        Q("eq",G(adjustment,"/independentGeometryChecks/originalFaceOrientationRetained"),C(True)),
        Q("eq",G(adjustment,"/asset/geometryProvenance/originalObservationsReverified"),C(False)),
        Q("eq",G(adjustment,"/asset/geometryProvenance/topologyUnchanged"),C(True)),
        Q("eq",G(adjustment,"/asset/geometryProvenance/sameMaterialCoordinates"),C(True)),
        Q("eq",G(adjustment,"/canonicalMutation"),C(False)),
        Q("eq",G(adjustment,"/empiricalAcceptance"),C("pending")),
        Q("eq",G(candidate,"/body/originalRigUnchanged"),C(True)),
        Q("eq",G(candidate,"/body/editedShapeIsNotNewObservation"),C(True)))


def install_publication(assembly, grant, read_original, original_handle, form, contract):
    slot=assembly.object("character/retained-inferred-adjustment","character:retained-inferred-adjustment",
        {"adjustment":{"schema":SLOT_SCHEMA,"state":"unacquired"}},evidence=(grant["evidenceRoot"],))
    ns=assembly.namespace
    profile=assembly.identity("asterion.profile")
    empty=C({"schema":SLOT_SCHEMA,"state":"unacquired"})
    prior=V("prior")
    controls=_edit_controls(I("/request"))
    stage=L([("prior",G(_read_slot(slot),"/value"))],
        R(patch=R(namespace=C(ns),expected_revision=I("/revision"),
            targets=List(R(kind=C("objects"),id=C(slot),pointer=C(SLOT_POINTER),expected=prior,
                replacement=R(schema=C(SLOT_SCHEMA),state=C("owner-adjustment-request"),
                    originalCandidateDigest=C(grant["candidateDigest"]),controls=controls),
                authority=C(ns),evidence=C([grant["evidenceRoot"]]))),
            preconditions=C([]),protected=C({}),reconciliation=C([RECONCILE]),effects=C(["edit:local-knowledge"]),
            retention=C("local"),interpreted_intent=C("Adjust the selected inferred reconstruction region without editing original measurements or the rig")),
            state=C("ready-to-stage-owner-signed-native-patch"),published=C(False),canonicalMutation=C(False)))
    assembly.program(STAGE,Program(stage),ordinary_contract("character","surface-stage-inferred-reconstruction-adjustment",
        ["request","revision"],["patch","state","published","canonicalMutation"]),dependencies=[slot])

    candidate=I("/candidate")
    before=I("/before")
    record=At(G(candidate,"/objects"),C(slot))
    entry=V("incoming")
    original=V("original")
    adjustment=V("adjustment")
    body=R(adjustment=adjustment,controls=G(entry,"/controls"),original=_original_authority(original,grant,original_handle),
        originalRigUnchanged=C(True),editedShapeIsNotNewObservation=C(True))
    def receipt(snapshot, changed=False):
        return R(complete=C(True),valid=C(True),candidate=snapshot,slot=C(slot),derivedAdjustment=C(changed),
            canonicalIdentityAssigned=C(False),originalRigUnchanged=C(True))
    recompute=L([
        ("controls",Require(Both(Q("eq",entry,R(schema=C(SLOT_SCHEMA),state=C("owner-adjustment-request"),
            originalCandidateDigest=C(grant["candidateDigest"]),controls=_edit_controls(G(entry,"/controls")))),
            Q("eq",I("/affected"),C([slot]))),G(entry,"/controls"),"no-caller-body-buffer-or-side-effect-in-inferred-edit")),
        ("original",read_original),
        ("adjustment",{"op":"geometry.complete-character-surface",
            "request":Merge(V("controls"),R(schema=C("asterion.character-edit-inferred-reconstruction/1"),candidate=original)),
            "policy":R(candidateDigest=C(grant["candidateDigest"]))}),
        ("body",body),
        ("release",R(schema=C(SLOT_SCHEMA),state=C("retained-owner-adjusted-inferred-body"),
            body=V("body"),digest=_digest(V("body")))),
        ("record",Merge(record,R(payload=Merge(G(record,"/payload"),R(adjustment=V("release")))))),
        ("next",Merge(candidate,R(objects=Merge(G(candidate,"/objects"),
            {"op":"object","entries":List(List(C(slot),V("record")))})))),
    ],Require(_proof(V("release"),grant,original,original_handle),receipt(V("next"),True),
              "actual-owner-edited-inferred-geometry-verifies-and-remains-provisional"))
    def no_value(row):
        return Merge(row,R(payload=Merge(G(row,"/payload"),R(adjustment=C(None)))))
    role=dict(record=slot,stage=STAGE,read=READ,schema=SLOT_SCHEMA)
    profile_data=G(At(G(candidate,"/objects"),C(profile)),"/payload/data")
    checked=Require(T(Q("in",C(profile),I("/affected")),Both(
        Q("eq",G(profile_data,"/retainedInferredReconstructionAdjustment"),C(role)),
        Q("in",C(RECONCILE),G(profile_data,"/mandatoryReconciliation"))),C(True)),
        T(Q("in",C(slot),I("/affected")),
            L([("incoming",G(record,"/payload/adjustment"))],Require(
                Q("eq",no_value(record),no_value(At(G(before,"/objects"),C(slot)))),
                T(Q("eq",G(candidate,"/revision"),G(before,"/revision")),recompute,
                    L([("original",read_original)],
                        Require(_proof(entry,grant,original,original_handle),receipt(candidate),
                                "reopened-byte-backed-checked-inferred-adjustment"))),
                "do-not-replace-adjusted-body-slot-authority-or-original-evidence")),
            receipt(candidate)),"ordinary-profile-edits-preserve-K01-adjustment-reconciliation")
    assembly.program(RECONCILE,Program(checked),ordinary_contract("character","surface-reconcile-inferred-adjustment",
        ["before","candidate","affected"],["complete","valid","candidate","slot","derivedAdjustment",
         "canonicalIdentityAssigned","originalRigUnchanged"]),dependencies=[slot])
    assembly.data["mandatoryReconciliation"]=sorted(set([*assembly.data.get("mandatoryReconciliation",[]),RECONCILE]))
    assembly.data["retainedInferredReconstructionAdjustment"]=role

    published=V("published")
    value=V("value")
    base=G(value,"/body/original")
    actual=G(value,"/body/adjustment")
    handle=G(published,"/handle")
    read=L([("published",_read_slot(slot)),("value",G(published,"/value")),("original",read_original)],
        Require(Both(Q("ne",value,empty),_proof(value,grant,original,original_handle),
            Q("eq",G(I("/request"),"/candidateDigest",G(value,"/digest")),G(value,"/digest"))),R(
            state=G(value,"/state"),asset=G(actual,"/asset"),bindingGeometryDigest=_adjusted_geometry(G(value,"/body")),
            attachmentCorrespondenceDigest=_adjusted_attachment(G(value,"/body")),
            inferenceAndEvidence=R(original=G(base,"/faceEvidence"),adjustment=G(actual,"/editReceipts"),
                originalObservationsReverified=C(False),originalRigUnchanged=C(True),canonicalClaim=C(False)),
            inferredEditRegions=G(base,"/inferredEditRegions"),appearanceCoverage=G(base,"/appearanceCoverage"),
            reconstructionIdentity=R(characterForm=C(form),frame=G(base,"/frame"),registeredPoseSha256=G(base,"/registeredPoseSha256"),
                bareConfigurationSha256=G(base,"/bareConfigurationSha256")),
            spatialSceneSource=R(schema=C(SPATIAL_SCHEMA),handle=handle,candidateDigest=G(value,"/digest"),
                bindingGeometryDigest=_adjusted_geometry(G(value,"/body")),attachmentCorrespondenceDigest=_adjusted_attachment(G(value,"/body")),
                characterForm=C(form),registeredPoseSha256=G(base,"/registeredPoseSha256"),bareConfigurationSha256=G(base,"/bareConfigurationSha256")),
            source=R(original=base,adjustment=handle,candidateDigest=G(value,"/digest")),
            receiverTrainingRequired=C(False),canonicalMutation=C(False)),
        "published-exact-owner-edited-frozen-geometry-not-reobservation"))
    assembly.program(READ,Program(read),contract,dependencies=[slot])


def install_portable_export(assembly, grant, view, read_original, original_handle):
    """Export only the exact local signed adjustment, under the original owner's projection budget."""
    slot=assembly.data["retainedInferredReconstructionAdjustment"]["record"]
    published=V("published")
    value=V("value")
    expected=I("/request/candidateDigest")
    export=L([("published",_read_slot(slot)),("value",G(published,"/value")),("original",read_original)],
        Require(Both(_proof(value,grant,V("original"),original_handle),Q("eq",expected,G(value,"/digest"))),
            {"op":"geometry.complete-character-surface",
                "request":R(schema=C("asterion.character-export-adjusted-reconstruction/1"),publishedAdjustment=value),
                "policy":R(originalCandidateDigest=C(grant["candidateDigest"]),adjustmentDigest=expected,view=C(view))},
            "exact-signed-current-K01-adjustment-under-original-owner-portable-view-grant"))
    assembly.program(PORTABLE_EXPORT,Program(export),
        character_diffuse_view_contract(),dependencies=[slot])
