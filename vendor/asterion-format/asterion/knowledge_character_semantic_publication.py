"""Publish the actual original-bound K01 feature projection using native CAS."""
from .knowledge_providers import (At, Both, C, Call, Concat, Filter, G, I, L, Len, List, Map, Merge, Program, Q, R,
    Range, Require, T, V, ordinary_contract)
from .owned.knowledge_reconstruction_native import G as optional_get
from .knowledge_character_study_binding import EDITABLE_STUDY_DOMAIN
from .owned.production_native import native_invocation

OBSERVE="character.surface.correspond-reconstructed-features"
BODY="character.surface.read-editable-reconstruction"
RECONCILE="character.surface.reconcile-reconstructed-semantics"
STAGE="character.surface.stage-reconstructed-semantics"
PREPARE="character.surface.prepare-reconstructed-semantics"
READ="character.surface.read-retained-reconstructed-semantics"
SCHEMA="asterion.character-retained-reconstructed-semantics/1"
DOMAIN="K01-retained-reconstructed-semantic-correspondence/v1"
GENESIS_CLINICAL_READ="character.surface.read-unaccepted-clinical-morphology"
GENESIS_CLINICAL_SCHEMA="asterion.creator-unaccepted-clinical-morphology/1"
GENESIS_CLINICAL_HASH="K01-creator-unaccepted-clinical-observation/v1"
GENESIS_CLINICAL_STATE="original-bound-editable-semantics-unaccepted"


def creator_clinical_contract():
    return ordinary_contract("character","surface-read-unaccepted-clinical-morphology",["request"],
        ["state","matches","correspondence","nativeGeometry","source","receiverTrainingRequired","canonicalMutation"],
        nullable=["correspondence","nativeGeometry","source"])


def _read_current(object_id):
    page=V("page")
    return L([("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
        id=C(object_id),pointer=C("/payload/correspondence"))})],
        G(At(Require(Both(G(page,"/complete"),Q("eq",Len(G(page,"/records")),C(1))),G(page,"/records"),
            "exact-local-K01-published-semantic-correspondence"),C(0)),"/value"))


def _digest(body):
    return {"op":"digest","domain":DOMAIN,"value":body}


def _head_record(input_path,object_id):
    return G(At(I(input_path+"/objects"),C(object_id)),"/payload/correspondence")


def _portable_geometry(original):
    part=V("component")
    return R(frame=G(original,"/asset/frame"),units=G(original,"/asset/lengthUnit"),space=G(original,"/asset/space"),
        role=C("original-bound-editable-native-body-geometry"),
        components=Map(G(original,"/asset/components"),R(component=G(part,"/id"),vertices=G(part,"/vertices"),
            orientedTriangles=G(part,"/triangles")),"component"))


def _verified(entry):
    report=G(entry,"/body/report")
    source=G(entry,"/body/source")
    return Both(Q("eq",G(entry,"/schema"),C(SCHEMA)),Q("eq",G(entry,"/state"),C("retained-original-bound-correspondence")),
        Q("eq",G(entry,"/digest"),_digest(G(entry,"/body"))),
        Q("eq",G(report,"/state"),C("registered-reconstructed-character-feature-correspondence")),
        Q("eq",G(source,"/candidateDigest"),G(report,"/source/candidateDigest")),
        Q("eq",G(entry,"/body/geometry/frame"),G(report,"/scope/identity/frame")),
        Q("eq",G(report,"/canonicalMutation"),C(False)),Q("eq",G(report,"/receiverTrainingRequired"),C(False)))


def _receipt(candidate, slot, *, acquired):
    return R(complete=C(True),valid=C(True),candidate=candidate,slot=C(slot),
        sourceDerivedExport=C(acquired),canonicalIdentityAssigned=C(False),
        interpretation=C("observed-original-2D-to-native-3D-correspondence"))


def _clinical_morphology(entry, report, request, *, automatic=False):
    """Expose bounded source-bound 3D conditioning, not a projected study."""
    geometry=G(entry,"/body/geometry");identity=G(report,"/scope/identity")
    expected=identity if automatic else G(request,"/character")
    item=V("feature")
    scoped_digest=G(entry,"/digest") if automatic else G(request,"/semanticDigest")
    region=V("region");anchor=G(V("region"),"/independent2DTo3DAnchor")
    locator=G(anchor,"/nativeBodyLocator");component=V("component")
    one=lambda rows,code:At(Require(Q("eq",Len(rows),C(1)),rows,code),C(0))
    match_region=Filter(G(report,"/regions"),Q("eq",G(region,"/feature"),item),"region")
    match_component=Filter(G(geometry,"/components"),Q("eq",G(component,"/component"),G(locator,"/component")),"component")
    actual_witness=Both(Q("eq",G(anchor,"/state"),C("source-localized-feature-anchor-with-independent-heldout-containment")),
        Q("eq",G(anchor,"/feature"),G(region,"/feature")),Q("eq",G(anchor,"/nominalPointSubstituted"),C(False)),
        Q("eq",G(anchor,"/canonicalMutation"),C(False)),Q("eq",Len(G(anchor,"/barycentricEnclosure")),C(3)),
        Q("gt",Len(G(anchor,"/fitOriginals")),C(0)),Q("gt",Len(G(anchor,"/heldoutOriginals")),C(0)))
    # Use only the already verified retained original roster, in its signed
    # order; no complete database or reference illustration is presumed.
    eligible=Filter(G(report,"/regions"),T(Q("eq",optional_get(region,"/independent2DTo3DAnchor",None),C(None)),
        C(False),T(actual_witness,Q("eq",Len(match_component),C(1)),C(False))),"region")
    roster={"op":"unique","value":Map(eligible,G(region,"/feature"),"region")}
    features=Map(Range(C(0),T(Q("gt",Len(V("eligible")),C(8)),C(8),Len(V("eligible")))),
        At(V("eligible"),V("index")),"index") if automatic else G(request,"/features")
    mark=L([("region",one(match_region,"one-actual-metric-clinical-feature")),
        ("witness",Require(Both(Q("eq",G(anchor,"/state"),C("source-localized-feature-anchor-with-independent-heldout-containment")),
            Q("eq",G(anchor,"/feature"),item),Q("eq",G(anchor,"/nominalPointSubstituted"),C(False)),
            Q("eq",G(anchor,"/canonicalMutation"),C(False)),Q("eq",Len(G(anchor,"/barycentricEnclosure")),C(3)),
            Q("gt",Len(G(anchor,"/fitOriginals")),C(0)),Q("gt",Len(G(anchor,"/heldoutOriginals")),C(0))),
            C(True),"actual-metric-Feature-with-distinct-heldout-support")),
        ("component",one(match_component,"one-original-bound-clinical-body-component")),
        ("triangles",G(V("component"),"/orientedTriangles")),("triangle",G(locator,"/triangle")),
        ("face",At(Require(Both(Q("ge",V("triangle"),C(0)),Q("lt",V("triangle"),Len(V("triangles")))),
            V("triangles"),"actual-clinical-body-triangle"),V("triangle"))),
        ("face",Require(Both(Q("eq",Len(V("face")),C(3)),Q("eq",Len({"op":"unique","value":V("face")}),C(3))),
            V("face"),"three-exact-native-clinical-triangle-corners"))],
        R(feature=item,triangleMetres=Map(V("face"),At(G(V("component"),"/vertices"),V("vertex")),"vertex"),
          barycentricEnclosure=G(anchor,"/barycentricEnclosure")))
    keys=("characterForm","registeredPoseSha256","bareConfigurationSha256","frame")
    # Purpose labels do not authorize or restrict Character content. Bind
    # this read to the actual selected geometry and its source evidence.
    verified=Require(Both(Q("eq",scoped_digest,G(entry,"/digest")),Q("eq",G(geometry,"/units"),C("m")),
        Q("eq",G(geometry,"/role"),C("original-bound-editable-native-body-geometry")),
        Q("eq",G(geometry,"/frame"),G(identity,"/frame")),Q("ge",Len(features),C(2)),Q("le",Len(features),C(8)),
        Q("eq",Len({"op":"unique","value":features}),Len(features)),
        *[Q("eq",G(expected,"/"+key),G(identity,"/"+key)) for key in keys]),
        List(R(schema=C("asterion.native-clinical-morphology-conditioning/1"),units=C("m"),frame=G(identity,"/frame"),
            character=R(**{key:G(identity,"/"+key) for key in keys}),semanticDigest=G(entry,"/digest"),
            landmarks=Map(features,mark,"feature"),independentSourcePixelsIncluded=C(False),
            creatorClinicalCameras=optional_get(report,"/creatorClinicalCameras",None),
            exactLandmarkPointAsserted=C(False),canonicalMutation=C(False))),
        "pinned-clinical-Character-pose-and-bare-configuration")
    return L([("eligible",roster)],verified) if automatic else verified


def creator_clinical_port_program():
    # Keep an original-bound observation separate from the owner-reconciled
    # semantic slot. This narrow port serves only the automatic clinical
    # conditioning; it never exposes source pixels or canonical geometry.
    request=I("/request")
    def read(target,pointer):
        return L([("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=target,pointer=C(pointer))})],G(At(Require(Both(G(V("page"),"/complete"),Q("eq",Len(G(V("page"),"/records")),C(1))),
            G(V("page"),"/records"),"actual-creator-clinical-local-source"),C(0)),"/value"))
    profile=C({"nativeRef":"$profile"})
    registry=V("registry");registry_mesh=V("registryMesh");report=V("report");mesh=V("mesh")
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    return Program(L([
        ("registry",read(profile,"/payload/data/creatorClinicalObservation")),
        ("registryMesh",read(profile,"/payload/data/creatorEditableBodyPreview")),
        ("report",read(G(registry,"/object"),"/payload")),
        ("mesh",read(G(registry_mesh,"/object"),"/payload")),
        ("entry",Require(Both(Q("eq",G(request,"/mode"),C("clinical-morphology-auto")),
            Q("eq",G(registry,"/schema"),C(GENESIS_CLINICAL_SCHEMA)),
            Q("eq",G(registry,"/operation"),C(GENESIS_CLINICAL_READ)),
            Q("eq",G(registry,"/state"),C(GENESIS_CLINICAL_STATE)),
            Q("eq",G(registry,"/officialCharacterRepresentation"),C(False)),
            Q("eq",G(registry,"/empiricalAcceptance"),C(False)),
            Q("eq",G(registry_mesh,"/editableBodyDigest"),G(report,"/source/editableBodyDigest")),
            Q("eq",G(registry_mesh,"/measuredCompositionDigest"),G(report,"/source/measuredCompositionDigest")),
            Q("eq",G(registry_mesh,"/bindingGeometryDigest"),G(report,"/scope/bindingGeometryDigest")),
            Q("eq",G(registry_mesh,"/attachmentCorrespondenceDigest"),G(report,"/scope/attachmentCorrespondenceDigest")),
            Q("eq",G(registry,"/digest"),digest(GENESIS_CLINICAL_HASH,report)),
            Q("eq",G(registry_mesh,"/meshDigest"),digest("K01-creator-private-editable-preview/v1",mesh)),
            Q("eq",G(report,"/state"),C("registered-reconstructed-character-feature-correspondence")),
            Q("eq",G(report,"/canonicalMutation"),C(False)),Q("eq",G(report,"/receiverTrainingRequired"),C(False))),
            R(digest=G(registry,"/digest"),body=R(geometry=_portable_geometry(R(asset=mesh)))),
            "exact-unaccepted-creator-semantic-source-and-native-body")),
    ],R(state=C(GENESIS_CLINICAL_STATE),matches=_clinical_morphology(V("entry"),report,request,automatic=True),
            correspondence=C(None),nativeGeometry=C(None),
            source=R(record=G(registry,"/object"),digest=G(registry,"/digest")),
            receiverTrainingRequired=C(False),canonicalMutation=C(False))))


GENESIS_CLINICAL_OBSERVE="character.surface.observe-private-clinical-landmark"


def creator_clinical_registration_contract():
    return ordinary_contract("character","surface-observe-private-clinical-landmark",["request"],
        ["state","panel","study","feature","bodyLocator","barycentricEnclosure","registration",
         "visibleContribution","retainedPng","canonicalMutation","empiricalAcceptance"])


def creator_clinical_registration_program():
    """Observe one newly produced private path using an independent signed registration."""
    from .knowledge_character_study_binding import study_binding_functions
    from .owned.production_native import resource_functions, scoped_request

    # These are production-canvas admission bounds, not clinical acceptance
    # thresholds. The signed annotation retains its actual measured error.
    # Work, repository reads, rendering and actual PNG reopening are metered.
    functions=study_binding_functions("",{"bindings":{},"maximumBindings":1,"maximumMappedRaysPerBinding":1,
        "maximumPatchRadiusPixels":16384,"maximumRegisteredErrorPixels":16384.,
        "minimumAbsoluteDeterminant":0.})
    functions.update(resource_functions())
    request=I("/request")
    target=V("target"); panel=V("panel"); view=V("view"); art=V("art"); source=G(panel,"/source")
    pin=G(request,"/registration")
    report=V("report"); registry=V("registry"); reg=V("registration")
    original=V("original"); anchor=V("anchor"); resource=V("resource")
    one=lambda rows,code:At(Require(Q("eq",Len(rows),C(1)),rows,code),C(0))
    read=lambda obj:{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),
        revision=C("self"),id=obj,limit=C(1))}
    page=V("page")
    functions["creator.clinical.exact-object"]={"parameters":["page"],"body":
        one(Require(G(page,"/complete"),G(page,"/records"),"actual-complete-private-K01-read"),
            "exact-local-private-K01-object")}
    record=lambda value:Call("creator.clinical.exact-object",value)
    panel_pin=R(namespace=G(V("panelPage"),"/namespace"),revision=G(V("panelPage"),"/revision"),
        object=G(request,"/panel"))
    planar=R(**{key:G(art,"/"+key) for key in ("width","height","frame","units","background","colorSpace","regions","paths","layers")})
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    return Program(L([
        ("panelPage",read(G(request,"/panel"))),
        ("panelRecord",record(V("panelPage"))),
        ("panel",Require(Both(Q("eq",G(V("panelRecord"),"/type"),C("character:unaccepted-native-clinical-panel")),
            Q("eq",G(V("panelRecord"),"/authority"),G(V("panelPage"),"/namespace")),
            Q("eq",G(V("panelRecord"),"/payload/canonical"),C(False)),
            Q("eq",Len(G(V("panelRecord"),"/payload/studies")),C(2)),
            Q("in",G(request,"/role"),C(["fit","heldout"]))),G(V("panelRecord"),"/payload"),
            "ordinary-private-editable-clinical-panel-not-canonical")),
        ("view",one(Filter(G(panel,"/studies"),Q("eq",G(V("item"),"/role"),G(request,"/role"))),
            "one-actual-produced-clinical-view")),
        ("target",Merge(panel_pin,R(object=G(view,"/study")))),
        ("artRecord",record(read(G(target,"/object")))),
        ("art",Require(Both(Q("eq",G(V("artRecord"),"/type"),C("character:unaccepted-native-clinical-view")),
            Q("eq",G(V("artRecord"),"/authority"),G(target,"/namespace")),
            Q("eq",G(V("artRecord"),"/payload/sourceCandidate"),source),
            Q("eq",G(V("artRecord"),"/payload/resource"),G(view,"/resource")),
            Q("eq",G(V("artRecord"),"/payload/units"),C("px")),
            Q("eq",G(V("artRecord"),"/payload/empiricalAcceptance"),C(False))),
            G(V("artRecord"),"/payload"),"exact-unaccepted-new-editable-illustration")),
        ("registry",G(record(read(C({"nativeRef":"$profile"}))),"/payload/data/creatorClinicalObservation")),
        ("reportRecord",record(read(G(registry,"/object")))),
        ("report",Require(Both(Q("eq",G(registry,"/schema"),C(GENESIS_CLINICAL_SCHEMA)),
            Q("eq",G(registry,"/officialCharacterRepresentation"),C(False)),
            Q("eq",G(V("reportRecord"),"/type"),C("character:unaccepted-original-semantic-observation")),
            Q("eq",G(V("reportRecord"),"/authority"),G(target,"/namespace")),
            Q("eq",G(registry,"/digest"),G(source,"/semanticDigest")),
            Q("eq",G(registry,"/digest"),digest(GENESIS_CLINICAL_HASH,G(V("reportRecord"),"/payload")))),
            G(V("reportRecord"),"/payload"),"actual-original-body-observation-of-the-exact-new-panel")),
        ("reviewPage",{"op":"native.query","request":scoped_request(pin,operation=C("get"),
            kind=C("objects"),id=G(pin,"/object"),limit=C(1))}),
        ("reviewRecord",record(V("reviewPage"))),
        ("registration",Require(Both(Q("eq",G(V("reviewPage"),"/namespace"),G(pin,"/namespace")),
            Q("eq",G(V("reviewPage"),"/revision"),G(pin,"/revision")),Q("ne",G(pin,"/revision"),C("self")),
            Q("eq",G(V("reviewRecord"),"/authority"),G(pin,"/namespace")),
            Q("ne",G(pin,"/namespace"),G(target,"/namespace")),
            Q("ne",G(pin,"/namespace"),G(art,"/producer/namespace")),
            Q("eq",G(V("reviewRecord"),"/payload/schema"),C("asterion.character-original-to-study-registration/1")),
            Q("eq",G(V("reviewRecord"),"/payload/studyRevision"),G(target,"/revision")),
            Q("eq",G(V("reviewRecord"),"/payload/studyObject"),G(target,"/object")),
            Q("eq",G(V("reviewRecord"),"/payload/evidenceRoot"),G(pin,"/evidenceRoot"))),
            G(V("reviewRecord"),"/payload"),"exact-separately-signed-post-production-registration")),
        ("anchor",G(one(Filter(G(report,"/regions"),Q("eq",G(V("item"),"/feature"),G(reg,"/feature"))),
            "one-actual-original-bound-character-region"),"/independent2DTo3DAnchor")),
        ("anchor",Require(Both(Q("eq",G(anchor,"/state"),C("source-localized-feature-anchor-with-independent-heldout-containment")),
            Q("eq",G(anchor,"/nominalPointSubstituted"),C(False)),Q("eq",Len(G(anchor,"/barycentricEnclosure")),C(3))),
            anchor,"actual-original-bound-locus-not-invented-correspondence")),
        ("original",one(Filter(G(anchor,"/heldoutOriginals"),Q("eq",G(V("item"),"/evidenceRoot"),G(reg,"/captureRoot"))),
            "one-actual-held-out-original-ray-for-the-registered-landmark")),
        ("independentOriginal",Require(Both(
            Q("ne",G(original,"/evidenceRoot"),G(report,"/creatorClinicalCameras/fit/capture")),
            Q("ne",G(original,"/evidenceRoot"),G(report,"/creatorClinicalCameras/heldout/capture")),
            Q("ne",G(original,"/evidenceRoot"),G(reg,"/evidenceRoot"))),
            C(True),"annotation-original-must-be-distinct-from-both-construction-camera-captures")),
        ("rays",Call("hull.study.map-view",R(root=G(original,"/evidenceRoot"),
            sourceMediaSha256=G(original,"/sourceMediaSha256"),partition=C("heldout"),
            observation=R(matchedCornerRays=List(G(original,"/ray")))),
            R(pathId=G(reg,"/studyPathId"),feature=G(reg,"/feature"),frame=G(art,"/frame")),target,pin)),
        ("planar",planar),
        ("visible",{"op":"media.verify-plate-coverage","request":R(width=G(art,"/width"),height=G(art,"/height"),
            editableStudyLandmark=R(study=V("planar"),path=G(reg,"/studyPath"),pathId=G(reg,"/studyPathId"),witnesses=V("rays")))}),
        ("png",Call("read_resource",Merge(target,R(object=G(view,"/resource"))))),
        ("resource",Require(Both(Q("eq",G(V("png"),"/metadata/mime"),C("image/png")),
            Q("eq",G(reg,"/studyPngSha256"),G(V("png"),"/resourcePin/sha256"))),
            G(V("png"),"/resourcePin"),"actual-reopened-generated-PNG-used-in-signed-annotation")),
    ],R(state=T(G(V("visible"),"/complete"),C("independently-observed-new-native-clinical-landmark"),
        C("unresolved-new-native-clinical-landmark")),panel=panel_pin,study=target,feature=G(reg,"/feature"),
        bodyLocator=G(anchor,"/nativeBodyLocator"),barycentricEnclosure=G(anchor,"/barycentricEnclosure"),
        registration=R(namespace=G(pin,"/namespace"),revision=G(pin,"/revision"),object=G(pin,"/object"),
            path=G(reg,"/studyPath"),pathId=G(reg,"/studyPathId"),footprints=V("rays")),
        visibleContribution=V("visible"),retainedPng=resource,canonicalMutation=C(False),empiricalAcceptance=C(False))),functions)


def _prepare_observation(assembly, layer, witnesses, revision):
    """Pure original-backed callback used identically before and during reconciliation."""
    ns=assembly.namespace
    source_ops=(OBSERVE,BODY)
    from_owner=lambda reply:Both(Q("eq",G(reply,"/namespace"),C(ns)),Q("eq",G(reply,"/revision"),revision),
        Q("ne",G(reply,"/receipt"),C(None)))
    editable_reply=V("editableReply");report_reply=V("reportReply")
    editable=V("editable");report=V("report")
    prepared=R(geometry=_portable_geometry(editable),source=G(editable,"/source"),report=report,
        originalEvidence=C(witnesses),empiricalAcceptance=C(False))
    return L([
        ("editableReply",native_invocation(ns,assembly.operation(source_ops[1]),R(request=R()))),
        ("reportReply",native_invocation(ns,assembly.operation(source_ops[0]),R(request=R(layer=layer)))),
        ("editable",G(editable_reply,"/result")),("report",G(report_reply,"/result")),
        ("body",Require(Both(from_owner(editable_reply),from_owner(report_reply),
            Q("eq",G(editable,"/state"),C("editable-original-bound-inferred-native-body")),
            Q("eq",G(editable,"/canonicalMutation"),C(False)),Q("eq",G(editable,"/receiverTrainingRequired"),C(False)),
            Q("eq",G(report,"/state"),C("registered-reconstructed-character-feature-correspondence")),
            Q("eq",G(report,"/canonicalMutation"),C(False)),Q("eq",G(report,"/receiverTrainingRequired"),C(False)),
            Q("eq",G(editable,"/asset/frame"),G(report,"/scope/identity/frame")),
            Q("eq",G(report,"/scope/bindingGeometryDigest"),G(editable,"/bindingGeometryDigest")),
            Q("eq",G(report,"/scope/attachmentCorrespondenceDigest"),G(editable,"/attachmentCorrespondenceDigest")),
            Q("eq",G(report,"/source"),G(editable,"/source")),Q("eq",G(report,"/scope/layer"),layer)),
            prepared,"actual-reconstructed-feature-projections-into-the-same-native-shape")),
    ],R(body=V("body"),receipts=R(editable=G(editable_reply,"/receipt"),observation=G(report_reply,"/receipt"))))


def install_publication(assembly, layer_names, witnesses):
    """One explicitly owner-authorized native object; subsequent opens need no refit."""
    slot=assembly.object("character/reconstructed-semantic-correspondence", "character:registered-semantic-correspondence",
        {"correspondence":{"schema":SCHEMA,"state":"unacquired"}}, evidence=tuple(row["evidence"] for row in witnesses))
    ns=assembly.namespace
    profile=assembly.identity("asterion.profile")
    known_layers=sorted(layer_names)
    empty=C({"schema":SCHEMA,"state":"unacquired"})
    layer=G(I("/request"),"/layer")
    patch=L([("prior",_read_current(slot))],Require(Q("in",layer,C(known_layers)),R(patch=R(
        namespace=C(ns),expected_revision=I("/revision"),targets=List(R(kind=C("objects"),id=C(slot),
            pointer=C("/payload/correspondence"),expected=V("prior"),
            replacement=R(schema=C(SCHEMA),state=C("acquisition-request"),layer=layer),
            authority=C(ns),evidence=C(sorted(row["evidence"] for row in witnesses)))),
        preconditions=C([]),protected=C({}),reconciliation=C([RECONCILE]),effects=C(["edit:local-knowledge"]),
        retention=C("local"),interpreted_intent=C("Retain the Character reconstruction's independently supported original correspondences")),
        state=C("ready-to-stage-owner-signed-native-patch"),published=C(False),canonicalMutation=C(False)),
        "actual-enrolled-semantic-layer-for-owner-review"))
    assembly.program(STAGE,Program(patch),ordinary_contract("character","surface-stage-reconstructed-semantics",
        ["request","revision"],["patch","state","published","canonicalMutation"]),dependencies=[slot])
    # A caller may use this pure evidence before signing. It receives
    # actual independent geometric evidence, not an accepted slot value,
    # an owner signature, a staged patch, or an import/publishing right.
    pinned=I("/revision")
    prepared=L([("layer",Require(Both(Q("in",layer,C(known_layers)),Q("eq",Len(pinned),C(64))),layer,
        "exact-original-semantic-layer-and-owner-revision")),
        ("source",_prepare_observation(assembly,V("layer"),witnesses,pinned))],
        R(state=C("prepared-original-bound-semantic-reconciliation"),owner=C(ns),revision=pinned,
            semanticDigest=_digest(G(V("source"),"/body")),body=G(V("source"),"/body"),receipts=G(V("source"),"/receipts"),
            signed=C(False),published=C(False),canonicalMutation=C(False)))
    owned_reads=[{"table":"mechanisms","id":assembly.operation(operation)} for operation in (OBSERVE,BODY)]
    assembly.program(PREPARE,Program(prepared),ordinary_contract("character","surface-prepare-reconstructed-semantics",
        ["request","revision"],["state","owner","revision","semanticDigest","body","receipts","signed","published","canonicalMutation"]),
        dependencies=owned_reads)

    incoming=V("entry")
    candidate=I("/candidate")
    fresh=G(I("/candidate"),"/revision")
    prior=G(I("/before"),"/revision")
    intent=G(incoming,"/layer")
    record=V("slot-record")
    save=L([("slot-record",At(G(candidate,"/objects"),C(slot))),
        ("next-value",R(schema=C(SCHEMA),state=C("retained-original-bound-correspondence"),body=V("body"),digest=_digest(V("body")))),
        ("new-record",Merge(record,R(payload=Merge(G(record,"/payload"),R(correspondence=V("next-value")))))),
        ("new-candidate",Merge(candidate,R(objects=Merge(G(candidate,"/objects"),
            {"op":"object","entries":List(List(C(slot),V("new-record")))}))))],
        _receipt(V("new-candidate"),slot,acquired=True))
    acquire=L([
        ("layer",Require(Both(Q("eq",G(incoming,"/schema"),C(SCHEMA)),
            Q("eq",G(incoming,"/state"),C("acquisition-request")),Q("in",intent,C(known_layers))),intent,
            "no-caller-supplied-Character-correspondence-or-geometry")),
        ("body",G(_prepare_observation(assembly,V("layer"),witnesses,prior),"/body")),
    ],save)
    # The first stage (same expected revision) obtains the actual observation;
    # byte-backed reconciliation inside the reopened successor only validates
    # the exact retained payload. The writer also compares all signed records
    # to the candidate produced by the first stage.
    def except_correspondence(record):
        return Merge(record,R(payload=Merge(G(record,"/payload"),R(correspondence=C(None)))))
    unchanged_metadata=Q("eq",except_correspondence(At(G(candidate,"/objects"),C(slot))),
        except_correspondence(At(G(I("/before"),"/objects"),C(slot))))
    checked=T(Q("in",C(slot),I("/affected")),
        L([("entry",_head_record("/candidate",slot))],Require(unchanged_metadata,T(Q("eq",fresh,prior),acquire,
            Require(_verified(incoming),_receipt(candidate,slot,acquired=False),"actually-reopened-portable-Character-correspondence")),
            "do-not-replace-Character-correspondence-record-authority-or-provenance")),
        _receipt(candidate,slot,acquired=False))
    # Do not let an ordinary profile edit silently unregister the durable
    # authority, then bypass the guard in a subsequent patch.
    portable_role=R(record=C(slot),stage=C(STAGE),read=C(READ),prepare=C(PREPARE),schema=C(SCHEMA))
    if_profile=G(At(G(candidate,"/objects"),C(profile)),"/payload/data")
    checked=Require(T(Q("in",C(profile),I("/affected")),Both(
        Q("eq",G(if_profile,"/retainedReconstructedSemantics"),portable_role),
        Q("in",C(RECONCILE),G(if_profile,"/mandatoryReconciliation"))),C(True)),checked,
        "ordinary-profile-edits-preserve-retained-Character-semantic-authority")
    assembly.program(RECONCILE,Program(checked),ordinary_contract("character","surface-reconcile-reconstructed-semantics",
        ["before","candidate","affected"],["complete","valid","candidate","slot","sourceDerivedExport","canonicalIdentityAssigned","interpretation"]),
        dependencies=[slot,{"table":"mechanisms","id":assembly.operation(OBSERVE)},{"table":"mechanisms","id":assembly.operation(BODY)}])
    assembly.data["mandatoryReconciliation"]=sorted(set([*assembly.data.get("mandatoryReconciliation",[]),RECONCILE]))
    assembly.data["retainedReconstructedSemantics"]={"record":slot,"stage":STAGE,"read":READ,"prepare":PREPARE,"schema":SCHEMA}

    entry=V("entry")
    report=G(entry,"/body/report")
    select=I("/request")
    face=V("face")
    region=V("region")
    pixel=V("pixel")
    evidence=V("evidence")
    feature=optional_get(select,"/feature",None)
    component=optional_get(select,"/component",None)
    triangle=optional_get(select,"/triangle",None)
    root=optional_get(select,"/originalEvidenceRoot",None)
    rows=G(report,"/regions")
    qface=Filter(G(report,"/faceBindings"), Both(Q("eq",G(face,"/locator/component"),component),
        Q("eq",G(face,"/locator/triangle"),triangle)),"face")
    qregion=Filter(rows,Q("eq",G(region,"/feature"),feature),"region")
    def recorded_pixels(region, side):
        bank=optional_get(region,"/independent2DTo3DAnchor/"+side,[])
        return Filter(bank,Both(Q("eq",G(evidence,"/evidenceRoot"),root),Q("eq",G(evidence,"/ray/pixel"),pixel)),"evidence")
    pixels=Map(rows,R(feature=G(region,"/feature"),locator=optional_get(region,"/independent2DTo3DAnchor/nativeBodyLocator",None),
        fitOriginals=recorded_pixels(region,"fitOriginals"),heldoutOriginals=recorded_pixels(region,"heldoutOriginals")),"region")
    qpixel=L([("pixel",G(select,"/pixel"))],Filter(pixels,Both(Q("ne",G(V("item"),"/locator"),C(None)),
        Q("gt",Len(Concat(G(V("item"),"/fitOriginals"),G(V("item"),"/heldoutOriginals"))),C(0)))))
    mode=G(select,"/mode")
    pair=V("studyPair")
    study=V("targetStudy")
    study_side=V("studySide")
    target=optional_get(select,"/studySource",None)
    active_by_digest=V("currentStudyDigest")
    role_match=lambda role:Both(*[Q("eq",G(study_side,"/studySource/"+key),G(study,"/"+key)) for key in ("namespace","object")],
        T(Q("eq",G(study,"/revision"),C("self")),
            Both(Q("ne",active_by_digest,C(None)),Q("eq",active_by_digest,G(study_side,"/studyNativeDigest"))),
            Q("eq",G(study_side,"/studySource/revision"),G(study,"/revision"))),
        T(Q("eq",optional_get(select,"/studyRole",None),C(None)),C(True),Q("eq",G(select,"/studyRole"),C(role))))
    matches_study=lambda role:L([("studySide",G(pair,"/studies/"+role))],role_match(role))
    qstudy=L([("targetStudy",Require(Both(Q("ne",target,C(None)),
        T(Q("eq",G(target,"/revision"),C("self")),C(True),Q("eq",Len(G(target,"/revision")),C(64))),
        Q("eq",G(target,"/namespace"),C(ns))),target,"exact-independent-editable-study-view-selection")),
        ("currentStudyDigest",T(Q("eq",G(study,"/revision"),C("self")),L([
            ("currentStudy",{"op":"native.query","request":R(revision=C("self"),operation=C("get"),kind=C("objects"),
                id=G(study,"/object"),pointer=C("/payload"),limit=C(1))}),
        ],T(Both(G(V("currentStudy"),"/complete"),Q("eq",Len(G(V("currentStudy"),"/records")),C(1))),
            {"op":"digest","domain":EDITABLE_STUDY_DOMAIN,"value":G(At(G(V("currentStudy"),"/records"),C(0)),"/value")},C(None))),C(None)))],
        Filter(optional_get(report,"/studyViewCorrespondences",[]),
            T(Q("eq",G(pair,"/state"),C("independently-observed-editable-study-views")),
                T(matches_study("fit"),C(True),matches_study("heldout")),C(False)),"studyPair"))
    choice=T(Q("eq",mode,C("face")),qface,T(Q("eq",mode,C("feature")),qregion,
        T(Q("eq",mode,C("original-pixel")),qpixel,T(Q("eq",mode,C("study-view")),qstudy,
            T(Q("eq",mode,C("clinical-morphology")),_clinical_morphology(entry,report,select),
            T(Q("eq",mode,C("clinical-morphology-auto")),_clinical_morphology(entry,report,select,automatic=True),C([])))))))
    main=L([("entry",_read_current(slot))],T(Q("eq",entry,empty),R(state=C("unacquired"),
        matches=C([]),correspondence=C(None),nativeGeometry=C(None),source=C(None),receiverTrainingRequired=C(False),canonicalMutation=C(False)),
        Require(Both(_verified(entry),Q("in",mode,C(["face","feature","original-pixel","atlas","study-view","clinical-morphology","clinical-morphology-auto"]))),R(
            state=G(entry,"/state"),matches=choice,correspondence=T(Q("eq",mode,C("atlas")),report,C(None)),
            nativeGeometry=T(Both(Q("ne",mode,C("clinical-morphology")),Q("ne",mode,C("clinical-morphology-auto")),
                Q("eq",optional_get(select,"/includeNativeGeometry",False),C(True))),G(entry,"/body/geometry"),C(None)),
            source=R(record=C(slot),digest=G(entry,"/digest"),original=G(entry,"/body/source")),
            receiverTrainingRequired=C(False),canonicalMutation=C(False)),"exact-native-Character-correspondence-read-and-mode")))
    assembly.program(READ,Program(main),ordinary_contract("character","surface-read-retained-reconstructed-semantics",["request"],
        ["state","matches","correspondence","nativeGeometry","source","receiverTrainingRequired","canonicalMutation"],
        nullable=["correspondence","nativeGeometry","source"]),dependencies=[slot])
