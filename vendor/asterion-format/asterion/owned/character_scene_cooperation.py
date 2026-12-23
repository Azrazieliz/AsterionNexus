"""One exact signed K01 port for ordinary E03/E04 Character selection."""

ROLE="asterion:character/spatialSceneSource"


def character_scene_contract(*, frozen=False):
    from ..knowledge_providers import ordinary_contract
    if frozen:
        name="surface-read-editable-reconstruction"
        outputs=["state","asset","bindingGeometryDigest","attachmentCorrespondenceDigest",
                 "inferenceAndEvidence","inferredEditRegions","appearanceCoverage","reconstructionIdentity"]
    else:
        name="surface-read-matched-rig-appearance"
        outputs=["state","nativeMesh","bindingGeometryDigest","rigCatalogDigest","supportedNativeFaces","unresolvedNativeFaces"]
    contract=ordinary_contract("character",name,["request"],outputs+[
        "spatialSceneSource","source","receiverTrainingRequired","canonicalMutation"])
    contract["inputs"]["request"]["semantic_id"]=ROLE
    return contract


def character_slot(*, frozen=False):
    return {"id":"nativeEditableCharacterScene" if frozen else "nativeCharacterScene",
            "label":"Reconstructed Character in its registered pose" if frozen else "Measured Character body and rig",
            "semanticRole":ROLE,"requiresQuery":True,"multiple":False,"required":False,"requiredProfile":"K01",
            "requiredContract":character_scene_contract(frozen=frozen)}


def invoke_character_cooperation(frozen=False):
    """Invoke an admitted K01 export, not a purported mesh supplied by the UI.

    K01 itself reopens and verifies the native candidate. A returned historical
    original is provenance, not a grant for the receiver to reopen that archive.
    The existing exact direct-source readers still support machine pins obtained
    independently under a query-only lease.
    """
    from .construction_native import all_,and_,kind_is
    from .production_native import length,scoped_request
    from .resolver_native import bind,branch,compare,const,get,merge,record,require,var
    clip=var("clip")
    reply=var("reply")
    result=get(reply,"/result")
    source=get(result,"/spatialSceneSource")
    source_handle=get(source,"/handle")
    body=var("body")
    common=and_(*(
        kind_is(get(clip,"/"+key,None),"string") for key in ("namespace","revision","operation","lease")),
        compare("ne",get(clip,"/revision"),const("self")),
        kind_is(get(clip,"/lease_epoch",None),"integer"),
        kind_is(get(clip,"/generation",None),"integer"),
        kind_is(get(clip,"/binding",None),"object"))
    required=character_scene_contract(frozen=frozen)
    fields=("characterForm","registeredPoseSha256","bareConfigurationSha256")
    if frozen:
        allowed=["asterion.character-editable-frozen-spatial-source/1","asterion.character-adjusted-frozen-spatial-source/1"]
        # The adjusted schema is owned by the original publication contract.
        from ..knowledge_character_edit_publication import SPATIAL_SCHEMA
        from .character_reconstruction_native import (METRIC_FROZEN_SCHEMA,METRIC_FROZEN_DIFFUSE_SCHEMA,METRIC_FROZEN_DIFFUSE_STATE,
            METRIC_FROZEN_DIFFUSE_EXPORT)
        allowed[1]=SPATIAL_SCHEMA
        allowed.extend([METRIC_FROZEN_SCHEMA,METRIC_FROZEN_DIFFUSE_SCHEMA])
        measured_diffuse=compare("eq",get(source,"/schema"),const(METRIC_FROZEN_DIFFUSE_SCHEMA))
        diagnostic=compare("eq",get(source,"/schema"),const(METRIC_FROZEN_SCHEMA))
        constraints=and_(compare("in",get(source,"/schema"),const(allowed)),
            compare("eq",get(body,"/space"),const("world")),compare("eq",get(body,"/deformation"),const("final")),
            compare("eq",length(get(body,"/joints")),const(0)),
            all_(get(body,"/components"),"part",and_(
                compare("eq",length(get(var("part"),"/weights")),const(0)),
                compare("eq",length(get(var("part"),"/joint_indices")),const(0)))),
            compare("eq",get(source,"/attachmentCorrespondenceDigest"),get(result,"/attachmentCorrespondenceDigest")),
            branch(diagnostic,and_(compare("eq",get(result,"/state"),const("measured-original-fit-frozen-geometry-no-rig-authority")),
                compare("eq",length(get(source,"/metricScopeDigest")),const(64)),
                compare("eq",get(source,"/metricScopeDigest"),get(result,"/reconstructionIdentity/metricScopeDigest")),
                compare("eq",get(result,"/appearanceCoverage/independentlySupportedFaces"),const(0)),
                compare("eq",get(result,"/inferenceAndEvidence/diagnosticColorOnly"),const(True))),
                branch(measured_diffuse,and_(compare("eq",get(result,"/state"),const(METRIC_FROZEN_DIFFUSE_STATE)),
                    compare("eq",length(get(source,"/metricScopeDigest")),const(64)),
                    compare("eq",get(source,"/metricScopeDigest"),get(result,"/reconstructionIdentity/metricScopeDigest")),
                    compare("gt",get(result,"/appearanceCoverage/independentlySupportedFaces"),const(0)),
                    compare("eq",get(result,"/inferenceAndEvidence/diagnosticColorOnly"),const(False))),
                    and_(*[compare("eq",get(source,"/"+key),get(result,"/reconstructionIdentity/"+key)) for key in fields]))))
        scene=merge(body,record(lengthUnit=const("m")))
        more=record(rigCatalogDigest=const(None),affectsPose=const(False),measuredWholeBodyClaim=const(False),
            appearanceCoverage=get(result,"/appearanceCoverage"),reconstructionIdentity=get(result,"/reconstructionIdentity"),
            attachmentCorrespondenceDigest=get(result,"/attachmentCorrespondenceDigest"),
            ownerAdjustedFrozenGeometry=compare("eq",get(source,"/schema"),const(SPATIAL_SCHEMA)),
            diagnosticGeometryOnly=diagnostic,
            defaultConventionalDiffuseView=branch(and_(measured_diffuse,
                compare("eq",get(source,"/conventionalDiffuseOperation",None),const(METRIC_FROZEN_DIFFUSE_EXPORT))),
                merge(clip,record(operation=const(METRIC_FROZEN_DIFFUSE_EXPORT))),const(None)))
    else:
        allowed=["asterion.character-matched-spatial-source/1","asterion.character-metric-matched-spatial-source/1",
            "asterion.character-composed-matched-spatial-source/1","asterion.character-reconstructed-rig-spatial-source/1"]
        observed_surface_rig=compare("eq",get(source,"/observedOpenSurfaceRig",None),const(True))
        constraints=and_(compare("in",get(source,"/schema"),const(allowed)),
            branch(observed_surface_rig,and_(
                compare("eq",get(source,"/schema"),const("asterion.character-metric-matched-spatial-source/1")),
                compare("eq",get(body,"/retainedGeometryCoverage/observedOpenPatchOnly"),const(True)),
                compare("eq",get(body,"/retainedGeometryCoverage/wholeCharacterCoverageCertified"),const(False)),
                compare("eq",get(body,"/originalOpenDepthEvidence/schema"),const("asterion.open-depth-export-evidence/1"))),const(True)),
            compare("eq",get(body,"/space"),const("rig-bind-world")),
            compare("eq",get(body,"/matrixConvention"),const("row-major")),
            compare("gt",length(get(body,"/joints")),const(0)),
            compare("ge",get(result,"/supportedNativeFaces"),const(0)),
            compare("ge",get(result,"/unresolvedNativeFaces"),const(0)),
            compare("eq",get(source,"/rigCatalogDigest"),get(result,"/rigCatalogDigest")))
        scene=merge(body,record(lengthUnit=const("m"),componentCoordinates=const("bind-world"),
            skinConvention=const("world-joint-times-inverse-bind")))
        more=record(rigCatalogDigest=get(result,"/rigCatalogDigest"),observedSurfaceRigOnly=observed_surface_rig,
            measuredWholeBodyClaim=const(False),appearanceCoverage=record(
            independentlySupportedFaces=get(result,"/supportedNativeFaces"),unresolvedFaces=get(result,"/unresolvedNativeFaces"),
            unresolvedFacesUseDiagnosticAppearanceOnly=compare("gt",get(result,"/unresolvedNativeFaces"),const(0)),
            wholeCharacterAppearanceCertified=const(False)))
    return {"parameters":["clip"],"body":bind([
        ("checked",require(common,const(True),"actual revision- and lease-pinned K01 cooperation offer")),
        ("reply",{"op":"native.invoke","request":scoped_request(clip,operation=get(clip,"/operation"),
            expectedProfile=const("K01"),expectedRequiredContract=const(required),inputs=record(request=const({})))}),
        ("body",get(result,"/asset" if frozen else "/nativeMesh")),
        ("exact",require(and_(compare("eq",get(reply,"/namespace"),get(clip,"/namespace")),
            compare("eq",get(reply,"/revision"),get(clip,"/revision")),
            compare("eq",get(result,"/receiverTrainingRequired"),const(False)),
            compare("eq",get(result,"/canonicalMutation"),const(False)),
            compare("eq",get(body,"/units"),const("m")),
            compare("gt",length(get(body,"/components")),const(0)),
            compare("eq",length(get(source,"/candidateDigest")),const(64)),
            compare("eq",get(source,"/bindingGeometryDigest"),get(result,"/bindingGeometryDigest")),
            kind_is(get(source_handle,"/namespace",None),"string"),
            compare("ne",get(source_handle,"/revision"),const("self")),
            kind_is(get(source_handle,"/object",None),"string"),constraints),
            const(True),"actual sovereign K01 anatomy, material and articulation under exact signed scope")),
    ],merge(scene,record(nativeCharacterSource=merge(record(namespace=get(reply,"/namespace"),
        revision=get(reply,"/revision"),object=get(source_handle,"/object"),
        provenance=record(namespace=get(source_handle,"/namespace"),revision=get(source_handle,"/revision"),
                          object=get(source_handle,"/object")),
        candidateDigest=get(source,"/candidateDigest"),bindingGeometryDigest=get(result,"/bindingGeometryDigest"),
        providerMechanism=get(reply,"/mechanism"),providerOperation=get(clip,"/operation"),
        receiverTrainingRequired=const(False)),more))))}


DIFFUSE_VIEW_ROLE="asterion:character/portableDiffuseView"


def character_diffuse_view_contract():
    from ..knowledge_providers import ordinary_contract
    # Original and adjusted K01 exports have the same consumer call and
    # result shape. The source's candidate digest disambiguates actual use.
    contract=ordinary_contract("character","surface-export-frozen-diffuse-view",["request"],
        ["state","artifact","verification","source","nativeExactBodyChanged","canonicalMutation","empiricalAcceptance"],
        nullable=["artifact","verification","source"])
    contract["inputs"]["request"]["semantic_id"]=DIFFUSE_VIEW_ROLE
    return contract


def character_diffuse_view_slot():
    return {"id":"nativeCharacterPortableView","label":"Character diffuse preview GLB (preserve native editing)",
        "semanticRole":DIFFUSE_VIEW_ROLE,"multiple":False,"required":False,"requiredProfile":"K01",
        "requiredContract":character_diffuse_view_contract()}
