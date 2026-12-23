"""Checked enrollment of actual rig and independent measured body pose captures."""
from .knowledge_providers import At, Both, C, G, L, Len, Map, Q, R, Require, V, fail, finite
from .owned.geometry_skin_native import skin_policy
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


_SCHEMA="asterion.character-measured-body-rig-policy/1"


def prepare_body_rig(raw, membership, authorized, already_used):
    if raw is None:
        return None,None
    if not isinstance(raw,dict) or raw.get("schema")!=_SCHEMA:
        fail("unscoped_character_body_rig","A measured body pose binding needs independent native rig and capture scopes")
    occupied=set(already_used)

    def pin(value, role):
        if not isinstance(value,dict):
            fail("unscoped_character_body_rig","Require exact existing authorized observed sources for rig, fit and heldout")
        root=value.get("evidenceRoot")
        source=value.get("sourceMediaSha256")
        handle=value.get("witness")
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(root,str) or not 1<=len(root)<=256 or root not in authorized or root in occupied
                or not isinstance(source,str) or len(source)!=64 or any(c not in "0123456789abcdef" for c in source) or source in occupied
                or not isinstance(handle,dict) or any(not isinstance(handle.get(k),str) or not handle[k] for k in required)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_body_rig","No substitution, reused original or unpinned native witness can establish a rig binding")
        uid=tuple(handle[k] for k in required)
        if uid in occupied:
            fail("unscoped_character_body_rig","Do not reuse a source capability across independently captured roles")
        occupied.update((root,source,uid))
        return {"role":role,"evidenceRoot":root,"sourceMediaSha256":source,
            "handle":{k:handle[k] for k in required+optional if handle.get(k) is not None}}

    rig=pin(raw.get("rig"),"rig")
    captures=raw.get("poses")
    if not isinstance(captures,list) or not 3<=len(captures)<=16:
        fail("unscoped_character_body_rig","Require distinct measured fitting poses and at least one heldout pose")
    poses=[]
    pose_ids={membership["registeredPoseSha256"]}
    for capture in captures:
        role=capture.get("partition") if isinstance(capture,dict) else None
        if role not in ("fit","heldout"):
            fail("unscoped_character_body_rig","A captured pose's partition is immutable source authority")
        pose=capture.get("registeredPoseSha256")
        if not isinstance(pose,str) or len(pose)!=64 or any(c not in "0123456789abcdef" for c in pose) or pose in pose_ids:
            fail("unscoped_character_body_rig","Each pose must bind a distinct actual non-rest registered pose")
        pose_ids.add(pose)
        poses.append({**pin(capture,role),"registeredPoseSha256":pose})
    if sum(p["role"]=="fit" for p in poses)<2 or not any(p["role"]=="heldout" for p in poses):
        fail("unscoped_character_body_rig","Require independently observed fitting positions and withheld measured validation")
    policy={"schema":_SCHEMA, "restPoseSha256":membership["registeredPoseSha256"],
        "characterForm":membership["characterForm"],"bareConfigurationSha256":membership["bareConfigurationSha256"],
        "rig":{key:rig[key] for key in ("evidenceRoot","sourceMediaSha256")},
        "posePins":{row["evidenceRoot"]:{key:row[key] for key in ("role","sourceMediaSha256","registeredPoseSha256")} for row in poses},
        "skinPolicy":skin_policy(raw.get("skinPolicy"))}
    for key,limit in (("bindingGeometryDigest",64),("rigCatalogDigest",64)):
        val=raw.get(key)
        if not isinstance(val,str) or len(val)!=limit or any(c not in "0123456789abcdef" for c in val):
            fail("unscoped_character_body_rig","Retargeting must pin the actual body geometry and native rig catalog",field=key)
        policy[key]=val
    if "measuredAttachmentRegion" in raw:
        region=raw["measuredAttachmentRegion"]
        if type(region) is not int or not 0<=region<membership.get("maximumMixedFacetSubcells",0):
            fail("unscoped_character_body_rig","Require the locally measured body patch identity as well as its exact binding geometry")
        policy["measuredAttachmentRegion"]=region
    for key,hi in (
        ("maximumBoundVertices",65_536),("maximumMeasuredSamples",524_288),("maximumPoseIntersectionPairs",4_194_304),
    ):
        val=raw.get(key)
        if type(val) is not int or not 1<=val<=hi:
            fail("invalid_character_body_rig","Actual body rig needs bounded correspondence and measured work grants",field=key)
        policy[key]=val
    if (policy["skinPolicy"]["maximumPoses"]<len(poses) or policy["skinPolicy"]["maximumJoints"]>256
            or policy["skinPolicy"]["maximumVertices"]>policy["maximumBoundVertices"]):
        fail("invalid_character_body_rig","Ordinary rig matrix scope must admit the actual measured body binding and pose population")
    for key,hi in (
        ("minimumJointExcitationMetres",2.),("maximumMeasurementErrorMetres",0.1),("maximumFitErrorMetres",0.1),
        ("maximumHeldoutErrorMetres",0.1),("maximumWeightInferenceInterval",0.5),
    ):
        val=finite(raw.get(key))
        if not 0<val<=hi:
            fail("invalid_character_body_rig","Distinct positive measured rig errors and pose excitations are required",field=key)
        policy[key]=val
    if policy["maximumMeasurementErrorMetres"]>=min(policy["maximumFitErrorMetres"],policy["maximumHeldoutErrorMetres"]):
        fail("invalid_character_body_rig","Withheld metric verification must admit actual calibrated uncertainty")
    markers=raw.get("markerPoseRecovery")
    if markers is not None:
        if (not isinstance(markers,dict) or markers.get("schema")!="asterion.character-observed-joint-pose-recovery-policy/1"
                or set(markers)!={"schema","restMarkerCatalogDigest","maximumMarkersPerJoint","maximumMarkersPerPose","maximumMarkerErrorMetres","registration"}):
            fail("unscoped_character_body_rig","Observed pose recovery requires a separate signed calibrated rigid joint marker policy")
        marker_digest=markers["restMarkerCatalogDigest"]
        if not isinstance(marker_digest,str) or len(marker_digest)!=64 or any(c not in "0123456789abcdef" for c in marker_digest):
            fail("unscoped_character_body_rig","Each bone uses its own exact original local marker locations")
        check={key:markers[key] for key in ("schema","restMarkerCatalogDigest")}
        for key,lo,hi in (("maximumMarkersPerJoint",4,1024),("maximumMarkersPerPose",4,65536)):
            value=markers[key]
            if type(value) is not int or not lo<=value<=hi:
                fail("invalid_character_body_rig","Admit finite independent marker rows and pose totals",field=key)
            check[key]=value
        check["maximumMarkerErrorMetres"]=finite(markers["maximumMarkerErrorMetres"])
        reg=markers["registration"]
        if not isinstance(reg,dict) or reg.get("schema")!="asterion.character-proper-rigid-differential-registration/1":
            fail("unscoped_character_body_rig","Do not use arbitrary affine transforms or unmeasured scale as observed pose evidence")
        limits={"schema":reg["schema"]}
        for key,hi in (("maximumJacobiRotations",2048),("minimumIndependentAlignmentChecks",1024),("minimumIndependentAlignmentCaptures",64)):
            value=reg.get(key)
            if type(value) is not int or not 1<=value<=hi:
                fail("invalid_character_body_rig","Bound actual registration work and reserve independent held-out marker support",field=key)
            limits[key]=value
        for key,hi in (("normalizedEigenTolerance",.999),("minimumNormalizedEigenGap",1.),
                ("maximumRotationRadians",3.141592653589793),("maximumTranslationMetres",1000.),
                ("maximumFitErrorMetres",.1),("maximumHeldoutErrorMetres",.1)):
            value=finite(reg.get(key))
            if not 0<value<=hi:
                fail("invalid_character_body_rig","Require finite original calibrated registration tolerance",field=key)
            limits[key]=value
        if not 0<check["maximumMarkerErrorMetres"]<min(limits["maximumFitErrorMetres"],limits["maximumHeldoutErrorMetres"]):
            fail("invalid_character_body_rig","The observed articulation uncertainty must be below actual fitting and independent checking tolerances")
        check["registration"]=limits
        policy["markerPoseRecovery"]=check
    search=raw.get("jointSupportSearch")
    if search is not None:
        schema="asterion.character-observed-joint-palette-search/1"
        limits={"maximumCandidateJointsPerVertex":policy["skinPolicy"]["maximumJoints"],"maximumPalettesPerVertex":262_144}
        required={"schema","minimumIndependentlySupportedInfluenceWeight",*limits}
        extra="maximumAlternativeExclusionIterations"
        if (not isinstance(search,dict) or not required<=set(search)<=required|{extra} or search["schema"]!=schema):
            fail("invalid_character_body_rig","Require an exact measured joint palette induction policy")
        search_grant={"schema":schema}
        for key,hi in limits.items():
            value=search[key]
            low=2 if key=="maximumCandidateJointsPerVertex" else 1
            if type(value) is not int or not low<=value<=hi:
                fail("invalid_character_body_rig","Explicitly bound original joint candidates and comparison work",field=key)
            search_grant[key]=value
        weight=finite(search["minimumIndependentlySupportedInfluenceWeight"])
        if not 0<weight<=1:
            fail("invalid_character_body_rig","Require a positive calibrated lower influence bound")
        search_grant["minimumIndependentlySupportedInfluenceWeight"]=weight
        if extra in search:
            iterations=search[extra]
            if type(iterations) is not int or not 1<=iterations<=128:
                fail("invalid_character_body_rig","Bound actual joint alternative exclusion work",field=extra)
            search_grant[extra]=iterations
        policy["jointSupportSearch"]=search_grant
    translation=raw.get("continuousHeldoutTranslation")
    articulated=raw.get("continuousHeldoutTRS")
    if translation is not None and articulated is not None:
        fail("invalid_character_body_rig","Select the native directed TRS span profile when both translation and articulation apply")
    motion=translation if articulated is None else articulated
    if motion is not None:
        schema="asterion.character-retained-heldout-translation-spans/1" if articulated is None else "asterion.character-retained-heldout-directed-trs-spans/1"
        fields={"schema","spans","maximumPairTemporalCells","maximumDepth"}
        if articulated is not None:
            fields.add("maximumIntervalCells")
        if (not isinstance(motion,dict) or set(motion)!=fields or motion.get("schema")!=schema):
            fail("invalid_character_body_rig","Continuous validation requires one exact authored heldout body-path law")
        population={p["evidenceRoot"] for p in poses if p["role"]=="heldout"}
        spans=motion.get("spans")
        if not isinstance(spans,list) or not spans or len(spans)>len(population)*(len(population)-1):
            fail("invalid_character_body_rig","Actual heldout pose pairs must be selected and bounded")
        used=set()
        for span in spans:
            if (not isinstance(span,dict) or set(span)!={"firstEvidenceRoot","lastEvidenceRoot"}
                    or not all(isinstance(span[k],str) and span[k] in population for k in span)
                    or span["firstEvidenceRoot"]==span["lastEvidenceRoot"]):
                fail("invalid_character_body_rig","Only different registered independent heldout endpoints name an actual span")
            used.add((span["firstEvidenceRoot"],span["lastEvidenceRoot"]))
        cells,depth=motion.get("maximumPairTemporalCells"),motion.get("maximumDepth")
        if (len(used)!=len(spans) or type(cells) is not int or not 1<=cells<=4096
                or type(depth) is not int or not 1<=depth<=24):
            fail("invalid_character_body_rig","Actual pose spans need unique endpoint pairs and a finite swept-geometry grant")
        if articulated is not None and (type(motion["maximumIntervalCells"]) is not int or not 1<=motion["maximumIntervalCells"]<=65536):
            fail("invalid_character_body_rig","Actual directed articulation requires a bounded adaptive cell grant")
        policy["continuousHeldoutTranslation" if articulated is None else "continuousHeldoutTRS"]=motion
    return policy,{"rig":rig,"poses":poses}


def body_rig_functions(policy, sources):
    pin, found,record,req=map(V,("bodyRigPin","bodyRigQuery","bodyRigRecord","bodyRigRequest"))
    handle=G(pin,"/handle")
    base=[
        ("bodyRigQuery",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const("/payload"))}),
        ("bodyRigRecord",G(At(Require(Both(G(found,"/complete"),Q("eq",Len(G(found,"/records")),C(1))),
            G(found,"/records"),"exact-authorized-K01-body-rig-source-record"),C(0)),"/value")),
    ]
    match=Both(Q("eq",G(record,"/evidenceRoot",C(None)),G(pin,"/evidenceRoot")),
        Q("eq",G(record,"/sourceMediaSha256",C(None)),G(pin,"/sourceMediaSha256")),
        Q("eq",G(record,"/characterForm",C(None)),C(policy["characterForm"])),
        Q("eq",G(record,"/frame",C(None)),G(req,"/frame")),
        Q("eq",G(record,"/units",C(None)),C("m")),
        Q("eq",G(record,"/bareConfigurationSha256",C(None)),C(policy["bareConfigurationSha256"])),
        Q("eq",G(record,"/restPoseSha256",C(None)),C(policy["restPoseSha256"])),
        Q("eq",G(record,"/bindingGeometryDigest",C(None)),C(policy["bindingGeometryDigest"])),
        Q("eq",G(record,"/rigCatalogDigest",C(None)),C(policy["rigCatalogDigest"])))
    return {
        "hull.body-rig.read":{"parameters":["bodyRigPin","bodyRigRequest"],
            "body":L(base,Require(match,record,"exact-same-form-body-rest-rig-and-measured-pose-scope"))},
        "hull.body-rig.all":{"parameters":["bodyRigRequest"],"body":R(
            rig={"op":"call","name":"hull.body-rig.read","args":[C(sources["rig"]),req]},
            poses=Map(C(sources["poses"]),{"op":"call","name":"hull.body-rig.read","args":[V("item"),req]}))},
    }
