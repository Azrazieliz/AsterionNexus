"""Native E09 metric Character reconstruction and fitted vocal identity transfer.

An actual owned acoustic observation supplies inferred phone alignment and CH
attribution. The adapter verifies its original sample/resource scope, forms
work-disjoint partitions and invokes the file's real vocal fitter. Missing
recordings leave visual Character reconstruction usable and vocally incomplete.
"""
from __future__ import annotations

from ..knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj,Program,character_voice_contract
from ..knowledge_vocal_acquisition import compile_vocal_identity
from ..knowledge_character_metric_surface import (HIDDEN_UNRESOLVED, METRIC_OBSERVED_PATCH, RESULT_SCHEMA,
    creator_metric_port_rows, metric_candidate_available)
from ..knowledge_providers import ordinary_contract
from ..knowledge_vocal_nasal import native_nasal_scope_functions
from .knowledge_reconstruction_native import G,All,Not,Unique,Flat
from .production_native import native_invocation


METRIC_FIT="character.measuredMetricSurface"
STANDALONE_CLOTHING_FIT="character.standaloneClothing"
METRIC_OPERATION="character.surface.read-reconstruction"


def metric_reconstruction_contract():
    return ordinary_contract("character","surface-read-reconstruction",["request"],
        ["schema","state","scope","representation","diagnostics","candidateDigest","rigBindingGeometryDigest",
         "canonicalMutation","empiricalAcceptance","independentMaterial","independentRig","riggedAppearanceScene","frozenDiffuseScene","frozenDiffuseViewPolicy","independentElements","independentMeasuredBody","hiddenEditableBodyAttachment","editableSemanticObservation","reusablePose"],
        nullable=["independentMaterial","independentRig","riggedAppearanceScene","frozenDiffuseScene","frozenDiffuseViewPolicy","independentMeasuredBody","hiddenEditableBodyAttachment","editableSemanticObservation","reusablePose"])


METRIC_SCENE_OPERATION="character.surface.read-measured-metric-scene"
METRIC_SCENE_PATH="/payload/data/character/measuredMetricAcquisition/riggedScene"
METRIC_SCENE_SCHEMA="asterion.character-metric-matched-spatial-source/1"
METRIC_SCENE_RECORD_SCHEMA="asterion.character-measured-metric-rig-and-diffuse/1"
METRIC_SCENE_STATE="native-measured-rig-and-diffuse-operate-on-the-same-metric-surface"
METRIC_SCENE_OBSERVED_RIG_STATE="native-measured-open-surface-rig-with-diagnostic-appearance"
METRIC_SCENE_DOMAIN="K01-retained-metric-rig-diffuse/v1"


def metric_scene_contract():
    # Exact existing E03/E04 cooperation requirements, not another derivative
    # or a call into the constructing E09.
    from .character_scene_cooperation import character_scene_contract
    return character_scene_contract()


def portable_metric_scene_program():
    profile=C({"nativeRef":"$profile"})
    scene=V("scene")
    release=V("release")
    mesh=G(scene,"/nativeRiggedAppearanceBody")
    open_rig=Q("eq",G(scene,"/observedOpenSurfaceOnly",C(False)),C(True))
    diagnostic=Q("eq",G(scene,"/state"),C(METRIC_SCENE_OBSERVED_RIG_STATE))
    def read(object_,pointer):
        return {"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=object_,pointer=C(pointer))}
    def entry(page,condition):
        return G(At(Require(Both(Q("eq",G(page,"/complete"),C(True)),Q("eq",Len(G(page,"/records")),C(1))),
            G(page,"/records"),condition),C(0)),"/value")
    return Program(L([
        ("registration",read(profile,METRIC_SCENE_PATH)),
        ("release",entry(V("registration"),"exact-retained-K01-metric-scene-registration")),
        ("sceneObject",Require(Both(Q("eq",G(release,"/schema"),C(METRIC_SCENE_SCHEMA)),
            Q("eq",G(release,"/requiresExactClippedRevision"),C(True)),
            Q("eq",G(I("/request"),"/candidateDigest",G(release,"/candidateDigest")),G(release,"/candidateDigest"))),
            G(release,"/object"),"actual-selected-published-measured-K01-scene")),
        ("readback",read(V("sceneObject"),"/payload")),
        ("scene",entry(V("readback"),"exact-local-character-native-rig-and-material-object")),
        ("mesh",Require(Both(Q("eq",G(scene,"/schema"),C(METRIC_SCENE_RECORD_SCHEMA)),
            Q("in",G(scene,"/state"),C([METRIC_SCENE_STATE,METRIC_SCENE_OBSERVED_RIG_STATE])),
            Q("eq",G(scene,"/canonicalMutation"),C(False)),
            Q("eq",G(scene,"/bindingGeometryDigest"),G(release,"/bindingGeometryDigest")),
            Q("eq",G(scene,"/actualRigCatalogDigest"),G(release,"/rigCatalogDigest")),
            Q("eq",G(release,"/candidateDigest"),{"op":"digest","domain":METRIC_SCENE_DOMAIN,"value":scene}),
            Q("eq",G(mesh,"/units"),C("m")),Q("eq",G(mesh,"/space"),C("rig-bind-world")),
            Q("eq",G(mesh,"/matrixConvention"),C("row-major")),
            T(diagnostic,Both(open_rig,Q("eq",G(scene,"/supportedNativeFaces"),C(0)),
                Q("gt",G(scene,"/unresolvedNativeFaces"),C(0))),Q("gt",G(scene,"/supportedNativeFaces"),C(0))),
            T(open_rig,Both(Q("eq",G(mesh,"/retainedGeometryCoverage/observedOpenPatchOnly"),C(True)),
                Q("eq",G(mesh,"/retainedGeometryCoverage/wholeCharacterCoverageCertified"),C(False)),
                Q("eq",G(mesh,"/originalOpenDepthEvidence/schema"),C("asterion.open-depth-export-evidence/1"))),C(True)),
            Q("ge",G(scene,"/unresolvedNativeFaces"),C(0)),
            T(Q("gt",G(scene,"/unresolvedNativeFaces"),C(0)),
                Q("eq",G(scene,"/unknownAppearanceUsesNeutralDiagnosticOnly"),C(True)),C(True))),
            mesh,"published-K01-rig-native-geometry-material-digests-and-unresolved-face-boundary")),
        ("handle",R(namespace=G(V("readback"),"/namespace"),revision=G(V("readback"),"/revision"),object=V("sceneObject"))),
    ],R(state=G(scene,"/state"),nativeMesh=V("mesh"),bindingGeometryDigest=G(release,"/bindingGeometryDigest"),
        rigCatalogDigest=G(release,"/rigCatalogDigest"),supportedNativeFaces=G(scene,"/supportedNativeFaces"),
        unresolvedNativeFaces=G(scene,"/unresolvedNativeFaces"),
        spatialSceneSource=R(schema=C(METRIC_SCENE_SCHEMA),handle=V("handle"),candidateDigest=G(release,"/candidateDigest"),
            observedOpenSurfaceRig=open_rig,wholeCharacterCoverageCertified=C(False),
            rigCatalogDigest=G(release,"/rigCatalogDigest"),bindingGeometryDigest=G(release,"/bindingGeometryDigest")),
        source=Merge(V("handle"),R(candidateDigest=G(release,"/candidateDigest"))),
        receiverTrainingRequired=C(False),canonicalMutation=C(False))))


METRIC_FROZEN_OPERATION="character.surface.read-measured-frozen-geometry"
METRIC_FROZEN_SCHEMA="asterion.character-measured-geometry-frozen-spatial-source/1"
METRIC_FROZEN_PATH="/payload/data/character/measuredMetricAcquisition/frozenGeometry"
METRIC_FROZEN_DIFFUSE_SCHEMA="asterion.character-measured-frozen-diffuse-spatial-source/1"
METRIC_FROZEN_DIFFUSE_RECORD="asterion.character-measured-frozen-metric-and-diffuse/1"
METRIC_FROZEN_DIFFUSE_STATE="native-independent-diffuse-on-exact-frozen-metric-geometry"
METRIC_FROZEN_DIFFUSE_DOMAIN="K01-retained-metric-frozen-diffuse/v1"
METRIC_FROZEN_DIFFUSE_EXPORT="character.surface.export-measured-frozen-diffuse"


def portable_metric_frozen_program():
    from ..knowledge_character_metric_surface import metric_candidate_digest, metric_rig_geometry_digest
    profile=C({"nativeRef":"$profile"})
    page=V("page");enrollment=V("enrollment");candidate=V("candidate")
    geometry=V("geometry");scope=G(candidate,"/scope")
    frozen_paint=V("frozenPaint");painted_mesh=G(frozen_paint,"/asset")
    paint_digest={"op":"digest","domain":METRIC_FROZEN_DIFFUSE_DOMAIN,"value":frozen_paint}
    supported=V("usePaint")
    observed_patch=Q("eq",G(candidate,"/state"),C(METRIC_OBSERVED_PATCH))
    witness=G(candidate,"/diagnostics/openDepthEvidence",C(None))
    scope_digest={"op":"digest","domain":"K01-retained-frozen-measured-scope/v1","value":scope}
    no_attachments={"op":"digest","domain":"K01-retained-frozen-metric-no-attachment/v1","value":R(
        scope=scope_digest,geometry=G(candidate,"/rigBindingGeometryDigest"),attachmentAuthority=C(False))}
    body=R(units=C("m"),space=C("world"),deformation=C("final"),frame=G(scope,"/frame"),
        joints=C([]),materials=List(R(id=C("k01-unobserved-appearance-diagnostic-only"),
            base_color=C([.6,.6,.6,1.]),roughness=C(1.),metallic=C(0.))),
        components=List(R(id=G(scope,"/component"),vertices=G(geometry,"/vertices"),
            triangles=G(geometry,"/triangles"),normals=G(geometry,"/normals"),material=C(0),
            uv=Map(G(geometry,"/vertices"),C([0.,0.])),
            topologyVertices=Range(C(0),Len(G(geometry,"/vertices"))),weights=C([]),joint_indices=C([]))),
        surfaceConstruction=R(components=List(R(component=G(scope,"/component"),
            connectedComponents=G(geometry,"/topology/connectedComponents"),boundaryLoops=G(geometry,"/topology/boundaryLoops"),
            genusSum=G(geometry,"/topology/genusSum"),targetEdgeLength=G(candidate,"/diagnostics/frozenSurfacePreparationTargetEdgeMetres",C(1.)),
            uvMode=C("recover"),protectedVertices=C([]),featureEdges=C([]),
            faceLabels=Map(G(geometry,"/triangles"),C("retained-source-surface"))))),
        geometryProvenance=R(epistemic=C("source-backed-inferred-geometry"),measurementCandidate=G(candidate,"/candidateDigest"),
            rigAcquired=C(False),appearanceAcquired=C(False),claimsCanonicalTruth=C(False)))
    frozen=R(characterForm=G(scope,"/canonicalForm"),metricScopeDigest=scope_digest,frame=G(scope,"/frame"),
        registeredPose=G(scope,"/registeredPose"),bareConfigurationSha256=G(scope,"/registeredConfigurationSha256",None))
    return Program(L([
        ("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=profile,pointer=C(METRIC_FROZEN_PATH))}),
        ("enrollment",G(At(Require(Both(Q("eq",G(page,"/complete"),C(True)),Q("eq",Len(G(page,"/records")),C(1))),
            G(page,"/records"),"exact retained original-observed Character geometry enrollment"),C(0)),"/value")),
        ("exact",Require(Both(Q("in",G(enrollment,"/schema"),C([METRIC_FROZEN_SCHEMA,METRIC_FROZEN_DIFFUSE_SCHEMA])),
            Q("eq",G(enrollment,"/requiresExactClippedRevision"),C(True)),
            Q("in",G(I("/request"),"/candidateDigest",G(enrollment,"/candidateDigest")),
                List(G(enrollment,"/candidateDigest"),G(enrollment,"/appearanceCandidateDigest",G(enrollment,"/candidateDigest"))))),
            C(True),"one immutable original-observed Character geometry candidate")),
        ("candidate",G({"op":"native.invoke","request":R(operation=C(METRIC_OPERATION),revision=C("self"),
            inputs=R(request=R(candidateDigest=G(enrollment,"/candidateDigest"))))},"/result")),
        ("geometry",Require(Both(Q("eq",G(candidate,"/schema"),C(RESULT_SCHEMA)),metric_candidate_available(candidate),
            Q("eq",G(candidate,"/canonicalMutation"),C(False)),Q("eq",G(candidate,"/candidateDigest"),G(enrollment,"/candidateDigest")),
            Q("eq",G(candidate,"/candidateDigest"),metric_candidate_digest(scope,G(candidate,"/representation"),G(candidate,"/diagnostics"))),
            Q("eq",G(candidate,"/rigBindingGeometryDigest"),G(enrollment,"/bindingGeometryDigest")),
            Q("eq",G(candidate,"/rigBindingGeometryDigest"),metric_rig_geometry_digest(scope,G(candidate,"/representation"))),
            Q("eq",G(candidate,"/representation/units"),C("m")),
            T(observed_patch,Both(
                Q("eq",G(enrollment,"/wholeCharacterCoverageCertified",C(None)),C(False)),
                Q("eq",G(candidate,"/diagnostics/unobservedGeometryState"),C("not-constructed")),
                Q("eq",G(candidate,"/representation/topology/closedVertexLinkTopology"),C(False)),
                Q("eq",G(witness,"/schema"),C("asterion.open-depth-export-evidence/1")),
                Q("eq",Len(G(witness,"/components")),C(1)),
                Q("eq",G(At(G(witness,"/components"),C(0)),"/component"),G(scope,"/component"))),C(True)),
            Q("gt",Len(G(candidate,"/representation/triangles")),C(0))),
            G(candidate,"/representation"),"actual retained exact geometry, not an asserted rig or measured texture")),
        ("frozenPaint",G(candidate,"/frozenDiffuseScene",None)),
        ("usePaint",Q("eq",G(enrollment,"/schema"),C(METRIC_FROZEN_DIFFUSE_SCHEMA))),
        ("exactPaint",T(supported,Require(Both(
            Q("eq",G(frozen_paint,"/schema"),C(METRIC_FROZEN_DIFFUSE_RECORD)),
            Q("eq",G(frozen_paint,"/state"),C(METRIC_FROZEN_DIFFUSE_STATE)),
            Q("eq",G(frozen_paint,"/scope"),scope),Q("eq",G(frozen_paint,"/metricScopeDigest"),scope_digest),
            Q("eq",G(enrollment,"/permitsRigClaims"),C(False)),
            Q("eq",G(enrollment,"/permitsIndependentlySupportedNativeDiffuse"),C(True)),
            Q("eq",G(frozen_paint,"/metricCandidateDigest"),G(candidate,"/candidateDigest")),
            Q("eq",G(enrollment,"/appearanceCandidateDigest"),paint_digest),
            Q("eq",G(frozen_paint,"/bindingGeometryDigest"),G(candidate,"/rigBindingGeometryDigest")),
            Q("eq",G(frozen_paint,"/receiverTrainingRequired"),C(False)),
            Q("eq",G(frozen_paint,"/canonicalMutation"),C(False)),Q("eq",G(frozen_paint,"/rigAcquired"),C(False)),
            Q("eq",Len(G(painted_mesh,"/components")),C(1)),Q("eq",G(painted_mesh,"/joints"),C([])),
            Q("eq",metric_rig_geometry_digest(scope,Merge(At(G(painted_mesh,"/components"),C(0)),R(units=G(painted_mesh,"/units")))),
                G(candidate,"/rigBindingGeometryDigest")),
            Q("gt",G(frozen_paint,"/supportedNativeFaces"),C(0)),
            Q("eq",Z("add",G(frozen_paint,"/supportedNativeFaces"),G(frozen_paint,"/unresolvedNativeFaces")),Len(G(geometry,"/triangles"))),
            Q("eq",G(frozen_paint,"/unknownAppearanceUsesNeutralDiagnosticOnly"),C(True))),
            painted_mesh,"actual independently retained metric diffuse on this exact frozen original"),body)),
        ("bodyDigest",T(supported,paint_digest,G(candidate,"/candidateDigest"))),
        ("attachment",T(supported,G(frozen_paint,"/attachmentCorrespondenceDigest"),no_attachments)),
        ("handle",R(namespace=G(page,"/namespace"),revision=G(page,"/revision"),object=profile)),
    ],R(state=T(supported,C(METRIC_FROZEN_DIFFUSE_STATE),C("measured-original-fit-frozen-geometry-no-rig-authority")),
        asset=T(observed_patch,Merge(V("exactPaint"),R(originalOpenDepthEvidence=witness,
            retainedGeometryCoverage=R(observedOpenPatchOnly=C(True),wholeCharacterCoverageCertified=C(False),
                omittedGeometryState=C("not-constructed"),
                observedSubset=G(geometry,"/reconstructionEvidence/fittingOriginalSubsetCoverage",C(None))))),V("exactPaint")),
        bindingGeometryDigest=G(candidate,"/rigBindingGeometryDigest"),attachmentCorrespondenceDigest=V("attachment"),
        inferenceAndEvidence=Merge(R(originals=G(candidate,"/diagnostics/sources"),canonical=C(False),
            rigUsed=C(False),diagnosticColorOnly=Not(supported)),T(supported,R(
                exactNativeFaceAuthority=G(frozen_paint,"/faceEvidence"),materialOriginals=G(frozen_paint,"/materialOriginals")),C({}))),
        inferredEditRegions=C([]),
        appearanceCoverage=R(independentlySupportedFaces=T(supported,G(frozen_paint,"/supportedNativeFaces"),C(0)),
            unresolvedFaces=T(supported,G(frozen_paint,"/unresolvedNativeFaces"),Len(G(geometry,"/triangles"))),
            unresolvedFacesUseDiagnosticAppearanceOnly=C(True),wholeCharacterAppearanceCertified=C(False)),
        reconstructionIdentity=frozen,
        spatialSceneSource=Merge(frozen,R(schema=G(enrollment,"/schema"),handle=V("handle"),
            candidateDigest=V("bodyDigest"),bindingGeometryDigest=G(candidate,"/rigBindingGeometryDigest"),
            attachmentCorrespondenceDigest=V("attachment")),T(Both(supported,
                Q("eq",G(enrollment,"/conventionalDiffuseOperation",None),C(METRIC_FROZEN_DIFFUSE_EXPORT))),
                R(conventionalDiffuseOperation=C(METRIC_FROZEN_DIFFUSE_EXPORT)),C({}))),
        source=Merge(V("handle"),R(candidateDigest=V("bodyDigest"))),
        receiverTrainingRequired=C(False),canonicalMutation=C(False))))


def portable_metric_diffuse_export_program():
    profile=C({"nativeRef":"$profile"})
    release=V("release");frozen=V("frozen");actual=G(frozen,"/frozenDiffuseScene")
    return Program(L([
        ("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=profile,pointer=C(METRIC_FROZEN_PATH))}),
        ("release",G(At(Require(Both(Q("eq",G(V("page"),"/complete"),C(True)),Q("eq",Len(G(V("page"),"/records")),C(1))),
            G(V("page"),"/records"),"exact-signed-frozen-metric-diffuse-view-registration"),C(0)),"/value")),
        ("frozen",G({"op":"native.invoke","request":R(operation=C(METRIC_OPERATION),revision=C("self"),
            inputs=R(request=R(candidateDigest=G(release,"/candidateDigest"))))},"/result")),
        ("pin",Require(Both(Q("eq",G(release,"/schema"),C(METRIC_FROZEN_DIFFUSE_SCHEMA)),
            Q("eq",G(release,"/conventionalDiffuseOperation"),C(METRIC_FROZEN_DIFFUSE_EXPORT)),
            Q("eq",G(I("/request"),"/candidateDigest"),G(release,"/appearanceCandidateDigest")),
            Q("eq",G(release,"/appearanceCandidateDigest"),{"op":"digest","domain":METRIC_FROZEN_DIFFUSE_DOMAIN,"value":actual}),
            Q("eq",G(release,"/viewPolicyDigest"),{"op":"digest","domain":"K01-metric-diffuse-view-policy/v1",
                "value":G(frozen,"/frozenDiffuseViewPolicy")})),G(release,"/appearanceCandidateDigest"),
            "exact owner-selected measured frozen diffuse view, not new material or rig")),
    ],{"op":"geometry.complete-character-surface","request":R(schema=C("asterion.character-export-frozen-metric-diffuse/1"),candidate=actual),
        "policy":R(candidateDigest=V("pin"),view=G(frozen,"/frozenDiffuseViewPolicy"))}))


def metric_frozen_contract():
    from .character_scene_cooperation import character_scene_contract
    return character_scene_contract(frozen=True)

def metric_fit_program():
    # The target K01 executes its own retained field/candidate, without a
    # dependency on the E09 producer or its model.
    from ..knowledge_character_metric_surface import metric_candidate_digest, metric_rig_geometry_digest
    candidate=V("retainedMetric")
    material=V("retainedMaterial")
    field=V("retainedField")
    field_digest={"op":"digest","domain":"K01-retained-body-diffuse-field/v1","value":R(
        geometry=G(field,"/geometry"),texture=G(field,"/texture"),bindings=G(field,"/bindings"),
        captureProvenance=G(field,"/captureProvenance"))}
    material_scope=T(Q("eq",material,C(None)),C(True),
        Both(Q("eq",G(material,"/schema"),C("asterion.creator-character-metric-material/1")),
            Q("eq",G(material,"/scope"),G(candidate,"/scope")),
            Q("eq",G(material,"/geometrySource/candidateDigest"),G(candidate,"/candidateDigest")),
            Q("eq",G(material,"/bindingGeometryDigest"),G(candidate,"/rigBindingGeometryDigest")),
            Q("eq",G(material,"/canonicalMutation"),C(False)),
            T(Q("eq",field,C(None)),C(True),Q("eq",G(field,"/retainedFieldDigest"),field_digest))))
    rig=V("retainedRig")
    body=V("retainedRigBody")
    body_catalog={"op":"digest","domain":"K01-measured-body-rig-catalog/v1","value":R(
        joints=G(body,"/joints"),inverse_bind_matrices=G(body,"/inverse_bind_matrices"),matrixConvention=G(body,"/matrixConvention"))}
    def body_geometry(value):
        return metric_rig_geometry_digest(G(candidate,"/scope"),Merge(At(G(value,"/components"),C(0)),R(units=G(value,"/units"))))
    rig_scope=T(Q("eq",rig,C(None)),C(True),
        Both(Q("eq",G(rig,"/scope"),G(candidate,"/scope")),Q("eq",G(rig,"/canonicalMutation"),C(False)),
            Q("eq",G(rig,"/geometrySource/candidateDigest"),G(candidate,"/candidateDigest")),
            T(Q("eq",body,C(None)),C(True),Both(
                Q("eq",G(rig,"/state"),C("exact-body-rig-bound-to-independently-measured-alternate-poses")),
                Q("eq",G(rig,"/heldoutUsedForFitting"),C(False)),
                Q("eq",G(rig,"/bindingGeometryDigest"),G(candidate,"/rigBindingGeometryDigest")),
                Q("eq",Len(G(body,"/components")),C(1)),
                Q("eq",G(At(G(body,"/components"),C(0)),"/id"),G(candidate,"/scope/component")),
                Q("eq",body_geometry(body),G(rig,"/bindingGeometryDigest")),
                Q("eq",body_catalog,G(rig,"/actualRigCatalogDigest"))))))
    scene=G(candidate,"/riggedAppearanceScene",None)
    scene_body=G(scene,"/nativeRiggedAppearanceBody",None)
    scene_scope=T(Q("eq",scene_body,C(None)),C(True),
        Both(Q("eq",G(scene,"/schema"),C("asterion.character-measured-metric-rig-and-diffuse/1")),
            Q("eq",G(scene,"/canonicalMutation"),C(False)),Q("eq",G(scene,"/scope"),G(candidate,"/scope")),
            Q("eq",G(scene,"/geometrySource/candidateDigest"),G(candidate,"/candidateDigest")),
            Q("eq",G(scene,"/bindingGeometryDigest"),G(rig,"/bindingGeometryDigest")),
            Q("eq",G(scene,"/actualRigCatalogDigest"),G(rig,"/actualRigCatalogDigest")),
            Q("eq",G(scene_body,"/joints"),G(body,"/joints")),
            Q("eq",G(scene_body,"/inverse_bind_matrices"),G(body,"/inverse_bind_matrices")),
            Q("eq",Len(G(scene_body,"/components")),C(1)),
            *[Q("eq",G(At(G(scene_body,"/components"),C(0)),"/"+field),
                G(At(G(body,"/components"),C(0)),"/"+field)) for field in ("id","joint_indices","weights")],
            Q("eq",body_geometry(scene_body),G(rig,"/bindingGeometryDigest"))))
    measured=G(candidate,"/independentMeasuredBody",None)
    measured_body=G(measured,"/body")
    measured_ready=Q("eq",G(measured,"/state"),C("independently-observed-partial-body"))
    measured_scope=T(Q("eq",measured,C(None)),C(True),
        Both(Q("eq",G(measured,"/schema"),C("asterion.creator-character-controlled-measured-body/1")),
            Q("in",G(measured,"/state"),C(["independently-observed-partial-body","unresolved-measured-body"])),
            Q("eq",G(measured,"/bareCandidateDigest"),G(candidate,"/candidateDigest")),
            Q("eq",G(measured,"/characterForm"),G(candidate,"/scope/canonicalForm")),
            Q("eq",G(measured,"/frame"),G(candidate,"/scope/frame")),
            Q("eq",G(measured,"/component"),G(candidate,"/scope/component")),
            Q("eq",G(measured,"/registeredPoseSha256"),G(candidate,"/scope/registeredPose")),
            Q("eq",G(measured,"/bareConfigurationSha256"),G(candidate,"/scope/registeredConfigurationSha256")),
            Q("eq",G(measured,"/wholeCharacterCoverageCertified"),C(False)),
            Q("eq",G(measured,"/hiddenAnatomyInferred"),C(False)),
            Q("eq",G(measured,"/canonicalMutation"),C(False)),
            T(measured_ready,Both(Q("eq",G(measured_body,"/state"),C("native-independent-partial-body-available")),
                Q("eq",G(measured,"/bodyCompositionDigest"),
                    {"op":"digest","domain":"K01-retained-measured-body-composition/v1","value":measured_body})),
                Q("eq",G(measured,"/bodyCompositionDigest"),C(None)))))
    hidden=G(candidate,"/hiddenEditableBodyAttachment",None)
    hidden_state=G(hidden,"/state")
    editable=G(hidden,"/completion/diagnostics/independentBodyCompletionCandidate/editableBody",None)
    hidden_scope=T(Q("eq",hidden,C(None)),C(True),
        Both(Q("eq",G(hidden,"/schema"),C("asterion.creator-character-hidden-body-attachment/1")),
            Q("eq",G(hidden,"/canonicalMutation"),C(False)),Q("eq",G(hidden,"/empiricalAcceptance"),C(False)),
            T(Q("eq",hidden_state,C("unresolved-no-available-measured-body")),
                Both(Q("ne",measured,C(None)),Q("eq",measured_ready,C(False)),
                    Q("eq",G(hidden,"/completion"),C(None)),Q("eq",G(hidden,"/measuredCompositionDigest"),C(None))),
                Both(measured_ready,Q("eq",G(hidden,"/measuredCompositionDigest"),G(measured,"/bodyCompositionDigest")),
                    Q("eq",G(hidden,"/completion/canonicalMutation"),C(False)),
                    T(Q("eq",hidden_state,C("editable-hidden-body-attachment-unaccepted")),
                        Both(Q("eq",G(editable,"/state"),C("editable-original-bound-inferred-native-body")),
                            Q("eq",G(editable,"/reconstructionIdentity/characterForm"),G(candidate,"/scope/canonicalForm")),
                            Q("eq",G(editable,"/reconstructionIdentity/frame"),G(candidate,"/scope/frame")),
                            Q("eq",G(editable,"/reconstructionIdentity/registeredPoseSha256"),G(candidate,"/scope/registeredPose")),
                            Q("eq",G(editable,"/reconstructionIdentity/bareConfigurationSha256"),G(candidate,"/scope/registeredConfigurationSha256"))),
                        Both(Q("eq",hidden_state,C("unresolved-hidden-body-attachment")),Q("eq",editable,C(None))))))))
    semantic=G(candidate,"/editableSemanticObservation",None)
    report=G(semantic,"/report")
    semantic_state=G(semantic,"/state")
    semantic_ready=Q("eq",semantic_state,C("original-bound-editable-semantics-unaccepted"))
    semantic_scope=T(Q("eq",semantic,C(None)),C(True),
        Both(Q("eq",G(semantic,"/schema"),C("asterion.creator-character-editable-semantic-observation/1")),
            Q("eq",G(semantic,"/canonicalMutation"),C(False)),Q("eq",G(semantic,"/retainedCanonicalSemantics"),C(False)),
            Q("eq",G(semantic,"/empiricalAcceptance"),C(False)),
            T(Q("eq",semantic_state,C("unresolved-no-editable-body")),
                Both(Q("ne",hidden,C(None)),Q("ne",hidden_state,C("editable-hidden-body-attachment-unaccepted")),
                    Q("eq",report,C(None)),Q("eq",G(semantic,"/editableBodyDigest"),C(None))),
                Both(Q("eq",hidden_state,C("editable-hidden-body-attachment-unaccepted")),
                    Q("eq",G(semantic,"/editableBodyDigest"),G(editable,"/editableDigest")),
                    Q("eq",G(report,"/source/editableBodyDigest"),G(editable,"/editableDigest")),
                    Q("eq",G(report,"/source/measuredCompositionDigest"),G(measured,"/bodyCompositionDigest")),
                    Q("eq",G(report,"/scope/identity"),G(editable,"/reconstructionIdentity")),
                    Q("eq",G(report,"/scope/bindingGeometryDigest"),G(editable,"/bindingGeometryDigest")),
                    Q("eq",G(report,"/scope/attachmentCorrespondenceDigest"),G(editable,"/attachmentCorrespondenceDigest")),
                    Q("eq",G(report,"/canonicalMutation"),C(False)),
                    T(semantic_ready,Q("eq",G(report,"/state"),C("registered-reconstructed-character-feature-correspondence")),
                        Both(Q("eq",semantic_state,C("unresolved-editable-semantic-observation")),
                            Q("eq",G(report,"/state"),C("unresolved-no-independently-observed-character-feature"))))))))
    selection=G(I("/request"),"/observedPose",None)
    pose=V("pose")
    library=G(rig,"/measuredPoseLibrary",[])
    selected=T(Q("eq",selection,C(None)),C(None),L([("selectedPoses",Filter(library,Q("eq",G(V("item"),"/id"),selection))),
        ("pose",At(Require(Q("eq",Len(V("selectedPoses")),C(1)),V("selectedPoses"),"exact-retained-original-Character-pose-choice"),C(0)))],
        Require(Both(Q("eq",G(pose,"/controlDigest"),{"op":"digest","domain":"K01-measured-body-alternate-local-pose/v1","value":G(pose,"/joints")}),
            Q("eq",Len(G(pose,"/joints")),Len(G(body,"/joints"))),
            Q("eq",Map(G(pose,"/joints"),G(V("item"),"/id")),Map(G(body,"/joints"),G(V("item"),"/id")))),
            R(schema=C("asterion.character-retained-rig-observed-pose/1"),pose=pose,
                bodyGeometryDigest=G(rig,"/bindingGeometryDigest"),rigCatalogDigest=G(rig,"/actualRigCatalogDigest"),
                receiverTrainingRequired=C(False),canonicalMutation=C(False)),"direct-local-controls-and-original-evidence-bind-the-retained-rig")))
    return Program(L([("retainedMetric",{"op":"const","value":{"nativeFit":METRIC_FIT}}),
        ("retainedMaterial",G(candidate,"/independentMaterial",None)),
        ("retainedField",G(material,"/material/retainedFieldCandidate/payload",None)),
        ("retainedRig",G(candidate,"/independentRig",None)),("retainedRigBody",G(rig,"/nativeRiggedBody",None))],
        Require(Both(material_scope,rig_scope,scene_scope,measured_scope,hidden_scope,semantic_scope,Q("eq",G(candidate,"/schema"),C(RESULT_SCHEMA)),
            metric_candidate_available(candidate),
            Q("eq",G(candidate,"/canonicalMutation"),C(False)),
            Q("eq",G(candidate,"/candidateDigest"),metric_candidate_digest(G(candidate,"/scope"),
                G(candidate,"/representation"),G(candidate,"/diagnostics"))),
            Q("eq",G(I("/request"),"/candidateDigest",G(candidate,"/candidateDigest")),G(candidate,"/candidateDigest"))),
            Merge(candidate,R(reusablePose=selected,frozenDiffuseScene=G(candidate,"/frozenDiffuseScene",None),
                frozenDiffuseViewPolicy=G(candidate,"/frozenDiffuseViewPolicy",None),
                independentMeasuredBody=G(candidate,"/independentMeasuredBody",None),
                hiddenEditableBodyAttachment=G(candidate,"/hiddenEditableBodyAttachment",None),
                editableSemanticObservation=G(candidate,"/editableSemanticObservation",None))),
            "exact-owned-K01-metric-candidate-and-actual-retained-geometry")))


def metric_reconstruction_operation(namespace,plan,operations):
    catalog=plan.get("character_metric",{})
    selected=G(I("/objective"),"/nativeInputs/characterMetricScope",None)
    result=C(None)
    for identity,scopes in catalog.items():
        for scope,row in scopes.items():
            value=G(native_invocation(namespace,operations.get(row["operation"],row["operation"]),
                R(identity=I("/objective/identity"),request=R(scope=C(scope)),evidence=I("/evidence"))),"/result")
            result=T(Both(Q("eq",I("/objective/identity"),C(identity)),Q("eq",V("chosen"),C(scope))),value,result)
    rows=creator_metric_port_rows(G(At(V("entry"),C(1)),"/roster"),I("/evidence"))
    disjoint=All(rows,Q("eq",Len(V("item")),C(1)))
    return L([
        ("entries",Flat(Map(Filter(Entries(C(catalog)),Q("eq",At(V("item"),C(0)),I("/objective/identity"))),
            Entries(At(V("item"),C(1)))))),
        ("possible",Filter(V("entries"),L([("entry",V("item"))],disjoint))),
        ("chosen",T(Q("ne",selected,C(None)),Require(
            Q("in",selected,Map(V("possible"),At(V("item"),C(0)))),selected,
            "actual-authorized-metric-scope-and-source-roster"),
            T(Q("eq",Len(V("possible")),C(1)),At(At(V("possible"),C(0)),C(0)),C(None)))),
        ("candidate",T(Q("eq",V("chosen"),C(None)),C(None),result)),
    ],T(Q("eq",V("candidate"),C(None)),R(fits=C({}),uncertainty=List(R(scope=C("Character metric geometry"),status=C("unsupported"),
        reason=C("No unique authorized metric acquisition scope with originals was selected.")))),
        T(Q("eq",G(V("candidate"),"/state"),C(HIDDEN_UNRESOLVED)),
            R(fits=C({}),uncertainty=List(R(scope=C("Character hidden metric geometry"),status=C("unsupported"),
                reason=C("Independent originals did not distinguish a single hidden shape in the enrolled family; no geometry, rig or material is portable."),
                missingObligations=C(["Independently supported reconstruction of the enrolled hidden Character surface"]),
                study=G(V("candidate"),"/diagnostics/hiddenCompletion"),
                studyDigest=G(V("candidate"),"/candidateDigest")))),
        L([
            ("candidate",Require(Both(Q("eq",G(V("candidate"),"/schema"),C(RESULT_SCHEMA)),
                metric_candidate_available(V("candidate")),
                Q("eq",G(V("candidate"),"/scope/canonicalIdentity"),I("/objective/identity")),
                Q("eq",G(V("candidate"),"/canonicalMutation"),C(False))),V("candidate"),
                "actual-source-backed-metric-Character-candidate")),
            ("enrolled",At(Filter(V("possible"),Q("eq",At(V("item"),C(0)),V("chosen"))),C(0))),
            ("roots",Unique(Map(creator_metric_port_rows(G(At(V("enrolled"),C(1)),"/roster"),I("/evidence")),
                G(At(V("item"),C(0)),"/root")))),
            ("uncertainty",List(R(scope=C("Character reconstruction"),status=C("inferred-unaccepted"),
                reason=T(Q("eq",G(V("candidate"),"/state"),C(METRIC_OBSERVED_PATCH)),
                    C("Only independently observed open surfaces are retained. Unseen geometry was not constructed. Any published rig applies only to the exact measured retained surface."),
                    C("Closed original-depth geometry is fitted; only separately verified rig and material are reusable. Unseen identity remains unacquired."))))),
        ],R(fits=R(**{METRIC_FIT:R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C("K01"),
            kind=C("measured-metric-reconstruction"),value=V("candidate"),program=C(metric_fit_program()),
            contract=C(metric_reconstruction_contract()),resources=C([]),sourceScope=R(sourceRoots=V("roots"),
                extractorRevisions=List(I("/revision"))),uncertainty=V("uncertainty"),independentlyAccepted=C(False))}),
            uncertainty=V("uncertainty"))))))

def standalone_clothing_acquisition(namespace,plan,operations):
    """Reopen enrolled standalone garment originals independently of body fit.

    The native E09 operator is invoked only when its exact source roster is
    actually present. It does not construct or modify Character anatomy.
    """
    entries=[]
    for identity,scopes in plan.get("character_standalone_clothing",{}).items():
        for scope,row in scopes.items():
            matching=creator_metric_port_rows(C(row["roster"]),I("/evidence"))
            actual=G(native_invocation(namespace,operations.get(row["operation"],row["operation"]),
                R(identity=I("/objective/identity"),request=R(scope=C(scope)),evidence=I("/evidence"))),"/result")
            observed=L([("garments",actual)],
                Require(Both(Q("eq",G(V("garments"),"/schema"),C("asterion.creator-standalone-clothing-acquisition/1")),
                    Q("eq",G(V("garments"),"/identity"),I("/objective/identity")),
                    Q("eq",G(V("garments"),"/bodyRequired"),C(False)),
                    Q("eq",G(V("garments"),"/canonicalMutation"),C(False))),
                    R(elements=G(V("garments"),"/independentElements"),
                        roots=Unique(Map(matching,G(At(V("item"),C(0)),"/root")))),
                    "actual-independent-garment-originals-not-body-reconstruction"))
            entries.append(T(Both(Q("eq",I("/objective/identity"),C(identity)),All(matching,Q("eq",Len(V("item")),C(1)))),
                observed,C(None)))
    return L([("garmentScopes",Filter(List(*entries),Q("ne",V("item"),C(None))))],
        R(elements=Flat(Map(V("garmentScopes"),G(V("item"),"/elements"))),
            roots=Unique(Flat(Map(V("garmentScopes"),G(V("item"),"/roots"))))))

def attach_standalone_clothing(metric,clothing):
    """A retained independent garment can accompany a real metric fit but
    never manufacture one. Existing measured elements keep their identities."""
    fits=G(metric,"/fits")
    from .creator_character_elements import STANDALONE_CATALOG,standalone_element_contract,portable_element_program
    uncertainty=R(scope=C("Standalone Character clothing"),status=C("original-unaccepted"),
        reason=C("Exact independently authored garment originals are retained. No worn fit or body geometry is asserted."))
    standalone_fit=R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C("K01"),
        kind=C("standalone-clothing-acquisition"),value=R(independentElements=G(clothing,"/elements")),
        program=C(portable_element_program(STANDALONE_CATALOG)),contract=C(standalone_element_contract()),resources=C([]),
        sourceScope=R(sourceRoots=G(clothing,"/roots"),extractorRevisions=List(I("/revision"))),
        uncertainty=List(uncertainty),independentlyAccepted=C(False))
    standalone=Merge(metric,R(fits=Merge(fits,R(**{STANDALONE_CLOTHING_FIT:standalone_fit})),
        uncertainty=Concat(G(metric,"/uncertainty"),List(uncertainty))))
    candidate=Merge(V("candidate"),R(independentElements=Concat(V("existing"),V("additional"))))
    sources=Merge(G(V("fit"),"/sourceScope"),R(sourceRoots=Unique(Concat(
        G(V("fit"),"/sourceScope/sourceRoots"),G(clothing,"/roots")))))
    fit=Merge(V("fit"),R(value=candidate,sourceScope=sources))
    updated=Merge(metric,R(fits=Merge(fits,R(**{METRIC_FIT:fit}))))
    return T(Q("gt",Len(G(clothing,"/elements")),C(0)),
        T(Q("in",C(METRIC_FIT),Map(Entries(fits),At(V("item"),C(0)))),
        L([("fit",G(fits,"/"+METRIC_FIT)),("candidate",G(V("fit"),"/value")),
           ("existing",G(V("candidate"),"/independentElements",[])),
           ("existingNames",Map(V("existing"),G(V("item"),"/element"))),
           ("additional",Filter(G(clothing,"/elements"),
               Not(Q("in",G(V("item"),"/element"),V("existingNames")))))],updated),standalone),
        metric)

def compile_character_reconstruction(namespace,plan,operations):
    policy=plan["vocal_policy"]
    derivative=plan.get("derivative","K01")
    domain="artist" if derivative=="K05" else "character"
    fit_key=domain+".vocalIdentity"
    f=native_nasal_scope_functions(G) if "nasalBranchAcquisition" in policy else {}
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    vocal=G(G(V("observation"),"/native",{}),"/vocalEvidence",False)
    define("character.recording",["source","observation","index","roots"],L([
        ("vocal",vocal),("attribution",G(V("vocal"),"/attribution")),("alignment",G(V("vocal"),"/alignment")),
        ("nasalProbe",Call("character.nasal-probe",V("source"),V("vocal"),V("attribution")) if f else C(None)),
        ("selection",G(V("observation"),"/selection")),("original",G(V("observation"),"/source")),
        ("resource",G(V("source"),"/native/nativeResource/source")),("descriptor",G(V("source"),"/native/nativeResource/descriptor")),
        ("units",G(V("alignment"),"/units")),("start",G(V("selection"),"/start")),("extent",G(V("selection"),"/validExtent")),
        ("provenance",G(V("source"),"/provenance"))],Require(Both(
            Q("eq",G(V("observation"),"/epistemic"),C("owned-inferred-from-observed-source")),Q("eq",G(V("observation"),"/claimsCanonicalTruth"),C(False)),
            Q("eq",G(V("attribution"),"/canonicalIdentity"),I("/objective/identity")),Q("in",G(V("attribution"),"/status"),C(["supported","inferred"])),
            Q("gt",Len(G(V("attribution"),"/speaker")),C(0)),Q("gt",Len(G(V("attribution"),"/releaseScope")),C(0)),
            Q("eq",G(V("alignment"),"/schema"),C("asterion.aligned-vocal-evidence/1")),
            Q("in",G(V("alignment"),"/epistemic"),C(["inferred","independently-observed"])),
            Q("eq",G(V("alignment"),"/sourceSha256"),G(V("source"),"/sha256")),
            Q("eq",G(V("descriptor"),"/sha256"),G(V("source"),"/sha256")),Q("eq",G(V("original"),"/sha256"),G(V("source"),"/sha256")),
            Q("eq",G(V("original"),"/handle"),V("resource")),Q("eq",G(V("selection"),"/coordinateSystem"),C("original-source-index")),
            Q("eq",G(V("selection"),"/paddingIsObserved"),C(False)),Q("eq",G(V("selection"),"/sampleRate"),G(V("alignment"),"/sampleRate")),
            Q("eq",Len(V("start")),C(2)),Q("eq",Len(V("extent")),C(2)),Q("gt",Len(V("units")),C(0)),
            Q("ge",G(V("vocal"),"/channel"),At(V("start"),C(0))),Q("lt",G(V("vocal"),"/channel"),Z("add",At(V("start"),C(0)),At(V("extent"),C(0)))),
            Q("ge",G(At(V("units"),C(0)),"/startSample"),At(V("start"),C(1))),
            Q("le",G(At(V("units"),Z("sub",Len(V("units")),C(1))),"/endSample"),Z("add",At(V("start"),C(1)),At(V("extent"),C(1)))),
            Q("gt",Len(G(V("provenance"),"/source_group")),C(0)),Q("gt",Len(G(V("provenance"),"/work_group")),C(0)),
            All(Concat(G(V("attribution"),"/evidence"),G(V("alignment"),"/evidence")),Q("in",V("item"),V("roots")))),
            R(name={"op":"digest","domain":"native-character-recording","value":List(G(V("source"),"/root"),V("index"))},
                sourceRoot=G(V("source"),"/root"),sha256=G(V("source"),"/sha256"),resource=V("resource"),provenance=V("provenance"),
                attribution=V("attribution"),alignment=Merge(V("alignment"),R(nasalProbe=V("nasalProbe"),
                    evidence=Unique(Concat(G(V("alignment"),"/evidence"),T(Q("eq",V("nasalProbe"),C(None)),C([]),
                        List(G(V("nasalProbe"),"/sourceRoot"))))))),
                channel=G(V("vocal"),"/channel"),
                sampleInterval=List(G(At(V("units"),C(0)),"/startSample"),G(At(V("units"),Z("sub",Len(V("units")),C(1))),"/endSample")),
                evidence=Unique(Concat(List(G(V("source"),"/root")),G(V("attribution"),"/evidence"),G(V("alignment"),"/evidence"),
                    T(Q("eq",V("nasalProbe"),C(None)),C([]),List(G(V("nasalProbe"),"/sourceRoot")))))),
            "actual-CH-recording-attribution-original-sample-scope")))
    recording_probe=G(V("recording"),"/alignment/nasalProbe",None)
    define("character.keys",["recording"],Concat(List(List(C("bytes"),G(V("recording"),"/sha256")),
        List(C("source"),G(V("recording"),"/provenance/source_group")),List(C("work"),G(V("recording"),"/provenance/work_group"))),
        T(Q("eq",recording_probe,C(None)),C([]),List(List(C("bytes"),G(recording_probe,"/sha256")),
            List(C("source"),G(recording_probe,"/sourceGroup")),List(C("work"),G(recording_probe,"/sourceWork"))))))
    intersects=Q("gt",Len(Filter(G(V("group"),"/keys"),Q("in",V("item"),V("keys")))),C(0))
    group_step=L([("keys",Call("character.keys",V("recording"))),
        ("connected",Filter(V("acc"),intersects,"group")),("separate",Filter(V("acc"),Not(intersects),"group"))],
        Concat(V("separate"),List(R(keys=Unique(Concat(V("keys"),Flat(Map(V("connected"),G(V("item"),"/keys"))))),
            members=Concat(List(V("recording")),Flat(Map(V("connected"),G(V("item"),"/members"))))))))
    define("character.partition",["recordings"],L([("groups",Fold(V("recordings"),C([]),group_step,"recording")),
        ("ordered",{"op":"sort","value":V("groups"),"key":{"op":"digest","domain":"native-vocal-work-partition",
            "value":R(seed=I("/seed"),keys={"op":"sort","value":G(V("item"),"/keys")})}})],
        Flat(Map(Range(C(0),Len(V("ordered"))),Map(G(At(V("ordered"),V("index")),"/members"),Merge(V("item"),R(
            partition=T(Q("eq",Z("rem",V("index"),C(2)),C(0)),C("fit"),C("heldout"))))),"index"))))
    selected=Flat(Map(I("/evidence"),L([("observations",G(G(V("source"),"/native",{}),"/observations",[]))],
        Map(Filter(Range(C(0),Len(V("observations"))),Q("ne",G(G(At(V("observations"),V("item")),"/native",{}),"/vocalEvidence",False),C(False))),
            R(source=V("source"),index=V("index"),result={"op":"attempt","value":Call("character.recording",V("source"),At(V("observations"),V("index")),V("index"),V("roots"))}),"index")),"source"))
    missing=R(scope=C("Artist vocal knowledge" if domain=="artist" else "Character vocal knowledge"),status=C("incomplete"),missingObligations=C(["Suitable independently supported vocal identity and playable attributed recordings"]),
        canonicalIdentity=I("/objective/identity"),independentlyAccepted=C(False))
    law=compile_vocal_identity({"policy":policy},fitted_reference=fit_key)
    acquired=L([("actual",G(native_invocation(namespace,operations[plan["entries"]["vocal"]],
        R(canonicalIdentity=I("/objective/identity"),recordings=V("recordings"),seed=I("/seed"))),"/result")),
        ("binding",Require(Both(Q("eq",G(V("actual"),"/sourceRevision"),I("/revision")),Q("eq",G(V("actual"),"/canonicalWrite"),C(False))),C(True),"actual-native-vocal-reconstruction-revision")),
        ("hasIdentity",Q("ne",G(V("actual"),"/identityModel"),C(None)))],R(
            fittedKnowledge=T(Either(V("hasIdentity"),Q("gt",Len(G(V("actual"),"/samples")),C(0))),R(**{fit_key:R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C(derivative),
                kind=T(V("hasIdentity"),C("vocal-identity"),C("vocal-samples")),
                value=R(identityModel=G(V("actual"),"/identityModel"),coverage=G(V("actual"),"/coverage")),program=T(V("hasIdentity"),C(law),C(None)),contract=C(character_voice_contract()),resources=G(V("actual"),"/samples"),
                sourceScope=R(sourceRoots=Unique(Flat(Map(V("recordings"),G(V("item"),"/evidence")))),
                    sourceWorks=Unique(Map(V("recordings"),G(V("item"),"/provenance/work_group"))),extractorRevisions=List(I("/revision"))),
                uncertainty=G(V("actual"),"/uncertainty"),independentlyAccepted=C(False))}),C({})),
            derivative=C(derivative),evidence=V("roots"),uncertainty=Concat(G(V("actual"),"/uncertainty"),
                T(V("hasIdentity"),C([]),List(missing)),Map(Filter(V("selected"),Not(G(V("item"),"/result/accepted"))),
                    R(scope=C("vocal observation"),status=C("unsupported"),reason=G(V("item"),"/result/error")))),
            state=T(Either(V("hasIdentity"),Q("gt",Len(G(V("actual"),"/samples")),C(0))),C("fitted-unaccepted-native-knowledge"),C("native-evidence-available-with-missing-vocal-knowledge")),
            sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False)))
    vocal_bindings=[("roots",Map(I("/evidence"),G(V("item"),"/root"))),("selected",selected),
        ("recordings",Call("character.partition",Map(Filter(V("selected"),G(V("item"),"/result/accepted")),G(V("item"),"/result/value")))),
        ("voice",Require(Q("le",Len(V("recordings")),C(policy["maximumRecordings"])),T(Q("gt",Len(V("recordings")),C(0)),acquired,
            R(fittedKnowledge=C({}),derivative=C(derivative),evidence=V("roots"),uncertainty=List(missing),
                state=C("native-evidence-available-with-missing-vocal-knowledge"),sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False))),
            "bounded-native-recording-frontier"))]
    if derivative=="K05":
        return Program(L(vocal_bindings,V("voice")),f)
    body=L([*vocal_bindings,
        ("garments",standalone_clothing_acquisition(namespace,plan,operations)),
        ("metricAcquired",metric_reconstruction_operation(namespace,plan,operations)),
        ("metric",attach_standalone_clothing(V("metricAcquired"),V("garments"))),
        ("fits",Merge(G(V("voice"),"/fittedKnowledge"),G(V("metric"),"/fits")))],
        Merge(V("voice"),R(fittedKnowledge=V("fits"),uncertainty=Concat(G(V("voice"),"/uncertainty"),G(V("metric"),"/uncertainty")),
            state=T(Q("gt",Len(Entries(V("fits"))),C(0)),C("fitted-unaccepted-native-knowledge"),G(V("voice"),"/state")))))
    return Program(body,f)
