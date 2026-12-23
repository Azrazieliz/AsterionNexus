"""Exact signed calibrated silhouettes feeding native K01 visual hull inference."""
from .knowledge_providers import (A, At, Both, C, Call, Filter, Fold, G, I, L, Len, Map, Merge, Program, Q, R, Range, Require, T, V, Z,
    fail, finite, ordinary_contract)
from .knowledge_character_body_appearance import body_appearance_functions
from .knowledge_character_body_rig import body_rig_functions
from .knowledge_character_membership import membership_program_functions, prepare_membership
from .knowledge_character_study_binding import prepare_reconstructed_study_views, prepare_study_binding, study_binding_functions
from .owned.construction_native import flat
from .owned.character_scene_cooperation import character_scene_contract
from .owned.production_native import native_invocation, resource_functions, scoped_request
from .owned.resolver_native import const, get


def _reflectance_candidate_digest(value):
    return {"op":"digest","domain":"K01-retained-controlled-reflectance-candidate/v1","value":value}


def _mixed_subregion_digest(value):
    return {"op":"digest","domain":"K01-retained-measured-mixed-subregions/v1","value":value}


def _attached_body_digest(value):
    return {"op":"digest","domain":"K01-retained-measured-body-attachments/v1","value":value}


def _semantic_study_digest(value):
    return {"op":"digest","domain":"K01-retained-observed-semantic-surface-studies/v1","value":value}


def _matched_body_digest(value):
    return {"op":"digest","domain":"K01-retained-matched-rig-diffuse-attachment/v1","value":value}


def _measured_body_digest(value):
    return {"op":"digest","domain":"K01-retained-measured-body-composition/v1","value":value}


def hull_program(policy, witnesses, *, originals=None, depth_originals=None, study_binding=None, membership_pairs=None,
        membership_rig=None, membership_appearance=None, namespace=None, population=False, metric_appearance_operation=None, metric_preview_ops=None, editable_semantic_operation=None, creator_semantic=None):
    request = I("/request")
    item = V("source")
    functions={**resource_functions()}
    enrollment=policy.get("bodyEquipmentMembership",{})
    if membership_pairs is not None:
        functions.update(membership_program_functions(enrollment,membership_pairs))
    if membership_rig is not None:
        functions.update(body_rig_functions(enrollment["independentBody"]["rigBinding"],membership_rig))
    if membership_appearance is not None:
        functions.update(body_appearance_functions(enrollment["independentBody"]["retainedAppearance"],membership_appearance))
    transfer_appearance=Q("eq",G(V("request"),"/transferIndependentBodyAppearance",C(False)),C(True))
    fit_appearance=Q("eq",G(V("request"),"/fitIndependentBodyAppearance",C(False)),C(True))
    direct_field="fitFieldEvidenceRoot" in enrollment.get("independentBody",{}).get("retainedAppearance",{})
    bind_appearance=T(transfer_appearance,C(True),fit_appearance)
    appearance_bundle=T(bind_appearance,
        Call("hull.body-appearance.all",V("request")) if membership_appearance is not None else C(None),C(None))
    bind_rig=Q("eq",G(V("request"),"/bindIndependentBodyRig",C(False)),C(True))
    rig_bundle=T(bind_rig,Call("hull.body-rig.all",V("request")) if membership_rig is not None else C(None),C(None))
    infer_membership=Q("eq",G(V("request"),"/inferBodyEquipmentMembership",C(False)),C(True))
    evidence_pairs=T(infer_membership,Call("hull.membership.all",V("request")) if membership_pairs is not None else C(None),C(None))
    reuse_detached=Q("eq",G(V("request"),"/reuseDetachedEquipment",C(False)),C(True))
    detached_enrolled=membership_pairs is not None and "detachedOriginal" in enrollment.get("independentEquipment",{})
    detached_bundle=T(reuse_detached,Call("hull.membership.detached",V("request")) if detached_enrolled else C(None),C(None))
    originals={} if originals is None else originals
    depth_originals={} if depth_originals is None else depth_originals
    bound=L([
        ("handle",At(C(witnesses),G(item,"/evidence"))),
        ("result",{"op":"native.query","request":scoped_request(V("handle"),operation=const("get"),kind=const("objects"),
            id=get(V("handle"),"/object"),pointer=const("/payload"))}),
        ("only",Require(Both(G(V("result"),"/complete"),Q("eq",Len(G(V("result"),"/records")),C(1))),
            At(G(V("result"),"/records"),C(0)),"exact-signed-calibrated-Character-silhouette")),
        ("view",G(V("only"),"/value")),
    ],Require(Both(Q("eq",G(V("view"),"/evidenceRoot"),G(item,"/evidence")),
        Q("eq",G(V("view"),"/frame"),G(V("request"),"/frame")),Q("eq",G(V("view"),"/component"),G(V("request"),"/component")),
        Q("in",G(item,"/partition"),C(["fit","heldout"]))),
        Merge(V("view"),R(partition=G(item,"/partition"))),"scope-mismatched-Character-silhouette-witness"))
    functions["hull.bind"]={"parameters":["source","request"],"body":bound}
    view=V("view")
    mask=G(view,"/nativeMask",C(None))
    functions["hull.mask-pin"]={"parameters":["view"],"body":T(Q("eq",mask,C(None)),R(view=view,pin=C(None),bytes=C(0)),L([
        ("available",Require(C(bool(originals)),C(True),"actual-scoped-original-Character-mask-policy")),
        ("pin",At(C(originals),G(mask,"/sourceRoot"))),
        ("size",G(mask,"/encodedBytes")),
        ("identity",Require(Both(Q("eq",G(mask,"/schema"),C("asterion.character-calibrated-original-mask/1")),
            Q("eq",G(mask,"/sha256"),G(V("pin"),"/sha256")),Q("eq",V("size"),G(V("pin"),"/encodedBytes")),
            Q("gt",V("size"),C(0)),Q("le",V("size"),C(policy.get("originalMasks",{}).get("maximumEncodedBytesPerMask",0))),
            Q("eq",G(view,"/spans",C(None)),C(None)),Q("eq",G(view,"/nativeMaskInput",C(None)),C(None))),
            C(True),"exact-enrolled-mask-resource-not-caller-supplied-pixels")),
    ],R(view=view,pin=V("pin"),bytes=V("size"))))}
    pinned=V("pinned")
    functions["hull.read-mask"]={"parameters":["pinned"],"body":T(Q("eq",G(pinned,"/pin"),C(None)),G(pinned,"/view"),L([
        ("pin",G(pinned,"/pin")),
        ("info",G({"op":"native.query","request":scoped_request(V("pin"),operation=const("resourceInfo"),
            id=get(V("pin"),"/object"))},"/info")),
        ("size",Require(Q("eq",G(V("info"),"/size"),G(pinned,"/bytes")),G(V("info"),"/size"),
            "admitted-encoded-mask-size-before-read")),
        ("read",Call("read_resource",V("pin"))),
        ("verified",Require(Both(Q("eq",G(V("read"),"/metadata/size"),V("size")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("read"),"/bytes")},G(V("pin"),"/sha256"))),
            G(V("read"),"/bytes"),"authorized-original-Character-mask-byte-pin")),
    ],Merge(G(pinned,"/view"),R(nativeMaskInput=V("verified")))))}
    depth=G(view,"/nativeDepth",C(None))
    functions["hull.depth-pin"]={"parameters":["view"],"body":T(Q("eq",depth,C(None)),R(pin=C(None),bytes=C(0)),L([
        ("available",Require(C(bool(depth_originals)),C(True),"actual-scoped-original-Character-depth-policy")),
        ("pin",At(C(depth_originals),G(depth,"/sourceRoot"))),
        ("size",G(depth,"/encodedBytes")),
        ("identity",Require(Both(Q("eq",G(depth,"/schema"),C("asterion.character-calibrated-original-depth/1")),
            Q("eq",G(depth,"/sha256"),G(V("pin"),"/sha256")),Q("eq",V("size"),G(V("pin"),"/encodedBytes")),
            Q("gt",V("size"),C(0)),Q("le",V("size"),C(policy.get("originalDepth",{}).get("maximumEncodedBytesPerDepth",0))),
            Q("eq",G(view,"/frontDepth",C(None)),C(None)),Q("eq",G(view,"/nativeDepthInput",C(None)),C(None))),
            C(True),"exact-enrolled-depth-resource-not-caller-supplied-measurements")),
    ],R(pin=V("pin"),bytes=V("size"))))}
    functions["hull.read-depth"]={"parameters":["view","pinned"],"body":T(Q("eq",G(pinned,"/pin"),C(None)),view,L([
        ("pin",G(pinned,"/pin")),
        ("info",G({"op":"native.query","request":scoped_request(V("pin"),operation=const("resourceInfo"),
            id=get(V("pin"),"/object"))},"/info")),
        ("size",Require(Q("eq",G(V("info"),"/size"),G(pinned,"/bytes")),G(V("info"),"/size"),
            "admitted-encoded-depth-size-before-read")),
        ("read",Call("read_resource",V("pin"))),
        ("verified",Require(Both(Q("eq",G(V("read"),"/metadata/size"),V("size")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("read"),"/bytes")},G(V("pin"),"/sha256"))),
            G(V("read"),"/bytes"),"authorized-original-Character-depth-pin")),
    ],Merge(view,R(nativeDepthInput=V("verified")))))}
    signed_inputs=[
        ("sources",Require(Both(Q("ge",Len(G(V("request"),"/witnesses")),C(3)),
            Q("le",Len(G(V("request"),"/witnesses")),C(policy["maximumViews"])),
            Q("eq",Len({"op":"unique","value":Map(G(V("request"),"/witnesses"),G(V("item"),"/evidence"))}),
                Len(G(V("request"),"/witnesses")))),
            G(V("request"),"/witnesses"),"distinct-pinned-Character-fit-and-heldout-views")),
        ("signedViews",Map(V("sources"),Call("hull.bind",V("item"),V("request")))),
    ]
    read_inputs=[
        ("maskPins",Map(V("signedViews"),Call("hull.mask-pin",V("item")))),
        ("maskIOAdmission",Require(Q("le",Fold(V("maskPins"),C(0),Z("add",V("acc"),G(V("item"),"/bytes"))),
            C(policy.get("originalMasks",{}).get("maximumAggregateEncodedBytes",0))),C(True),
            "aggregate-original-mask-byte-admission-before-reads")),
        ("depthPins",Map(V("signedViews"),Call("hull.depth-pin",V("item")))),
        ("depthIOAdmission",Require(Q("le",Fold(V("depthPins"),C(0),Z("add",V("acc"),G(V("item"),"/bytes"))),
            C(policy.get("originalDepth",{}).get("maximumAggregateEncodedBytes",0))),C(True),
            "aggregate-original-depth-byte-admission-before-reads")),
        ("views",Map(Range(C(0),Len(V("signedViews"))),Call("hull.read-depth",
            Call("hull.read-mask",At(V("maskPins"),V("item"))),At(V("depthPins"),V("item"))))),
    ]
    if editable_semantic_operation is not None or creator_semantic is not None:
        capture=policy["editableSemanticSurface"]
        view_pairs=capture.get("independentStudyViews")
        expected_scope=G(V("candidate"),"/reconstructionIdentity")
        if view_pairs is not None:
            functions.update(study_binding_functions(namespace,view_pairs["binding"],editable_pairs=True))
        result=V("observed") if view_pairs is None else Merge(V("observed"),R(studyViewCorrespondences=
            Call("hull.study.resolve-editable-pairs",V("observed"),C(view_pairs["pairs"]))))
        extra={}
        checks=[]
        candidate=G(native_invocation(namespace,editable_semantic_operation,R(request=R())),"/result") if creator_semantic is None else creator_semantic["candidate"]
        if creator_semantic is not None:
            extra={"creatorOriginalAncestors":creator_semantic["ancestors"]}
            pin=V("rgbPin")
            rgb=V("rgbView")
            functions["hull.genesis-rgb"]={"parameters":["rgbView"],"body":L([
                ("rgbPin",At(C(creator_semantic["rgb"]),G(rgb,"/evidenceRoot"))),
                ("rgbInfo",G({"op":"native.query","request":scoped_request(pin,operation=const("resourceInfo"),
                    id=get(pin,"/object"))},"/info")),
                ("admission",Require(Both(Q("eq",G(V("rgbInfo"),"/size"),G(pin,"/encodedBytes")),
                    Q("eq",G(V("rgbInfo"),"/sha256"),G(pin,"/sha256")),
                    Q("in",G(V("rgbInfo"),"/mime"),C(["image/png","image/jpeg","image/webp"])),
                    Q("eq",G(rgb,"/surfaceAppearance/sourceMediaSha256"),G(pin,"/sha256"))),
                    C(True),"signed-semantic-RGB-original-source-pin-before-byte-read")),
                ("rgbRead",Call("read_resource",pin)),
            ],Require(Both(Q("eq",G(V("rgbRead"),"/metadata/size"),G(pin,"/encodedBytes")),
                Q("eq",{"op":"bytes.sha256","bytes":G(V("rgbRead"),"/bytes")},G(pin,"/sha256"))),
                R(evidenceRoot=G(rgb,"/evidenceRoot"),originalRgbRoot=G(pin,"/originalRoot"),sha256=G(pin,"/sha256")),
                "actual-signed-semantic-original-RGB-bytes"))}
            checks=[("originalDepthRoster",Require(Q("eq",Len({"op":"unique","value":Map(V("signedViews"),
                G(V("item"),"/nativeDepth/sourceRoot"))}),Len(V("signedViews"))),C(True),
                "one exact distinct raw original depth per registered semantic camera")),
                ("originalRgbReceipts",Map(V("signedViews"),Call("hull.genesis-rgb",V("item"))))]
            result=Merge(result,R(originalRgbReceipts=V("originalRgbReceipts")))
        return Program(L([
            ("candidate",candidate),
            ("request",R(frame=G(expected_scope,"/frame"),component=C(capture["captureComponent"]),
                witnesses=C(capture["witnesses"]))),
            *signed_inputs,*checks,*read_inputs,
            ("observed",{"op":"geometry.measure-character-metric-appearance","candidate":V("candidate"),
                "request":R(schema=C("asterion.character-reconstructed-semantic-correspondence/1"),views=V("views"),
                    semanticLayer=G(request,"/layer") if creator_semantic is None else C(creator_semantic["layer"]),
                    **extra),"policy":C(policy)}),
        ],result),functions)
    if metric_appearance_operation is not None:
        export_texture=G(V("request"),"/includePreviewGlb")
        preview=G(V("observed"),"/texturePreview")
        conventional=C(None)
        if metric_preview_ops is not None:
            encode,decode=metric_preview_ops
            conventional=T(export_texture,L([
                ("display",Require(Q("eq",G(preview,"/state"),C("available-derived-unlit-texture-view")),
                    G(preview,"/nativeMesh"),"bounded-supported-unlit-texture-display")),
                ("encoded",G(native_invocation(namespace,encode,R(media=V("display"))),"/result")),
                ("decoded",G(native_invocation(namespace,decode,R(bytes=G(V("encoded"),"/bytes"))),"/result")),
                ("verified",{"op":"geometry.verify-character-metric-preview","preview":preview,"decoded":V("decoded")}),
            ],Require(Both(Q("eq",G(V("verified"),"/state"),C("verified-actual-unlit-metric-preview")),
                Q("eq",G(V("verified"),"/sourceSha256"),G(V("encoded"),"/sha256"))),
                Merge(V("encoded"),R(inspection=V("verified"))),"actual-conventional-metric-preview-readback-and-digest")),C(None))
        return Program(L([
            ("candidate",G(native_invocation(namespace,metric_appearance_operation,
                R(request=R(scope=G(request,"/metricScope")))),"/result")),
            ("request",R(frame=G(V("candidate"),"/scope/frame"),component=G(V("candidate"),"/scope/component"),
                witnesses=G(request,"/witnesses"),inferTexture=G(request,"/inferTexture",C(False)),
                texturePreviewSubdivisions=G(request,"/texturePreviewSubdivisions",C(None)),
                includePreviewGlb=G(request,"/includePreviewGlb",C(False)))),
            ("previewAuthority",Require(Both(Q("in",export_texture,C([False,True])),
                T(export_texture,Both(C(metric_preview_ops is not None),
                    Q("ne",G(V("request"),"/texturePreviewSubdivisions"),C(None))),C(True))),
                C(True),"explicit-enrolled-metric-texture-preview-export")),
            *signed_inputs,*read_inputs,
            ("observed",{"op":"geometry.measure-character-metric-appearance","candidate":V("candidate"),
                "request":R(views=V("views"),inferTexture=G(V("request"),"/inferTexture"),
                    texturePreviewSubdivisions=G(V("request"),"/texturePreviewSubdivisions")),"policy":C(policy)}),
        ],Merge(V("observed"),R(previewGlb=conventional))),functions)
    functions["hull.solve"]={"parameters":["request"],"body":L([
        *signed_inputs,
        ("bodyAppearanceScope",Require(Both(
            T(bind_appearance,Both(infer_membership,Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),
                C(membership_appearance is not None),
                Q("eq",fit_appearance,C(direct_field)),
                T(fit_appearance,Q("eq",transfer_appearance,C(False)),C(True)),
                T(C("produceFieldEvidenceRoot" in enrollment.get("independentBody",{}).get("retainedAppearance",{})),
                    Q("eq",G(V("request"),"/inferTexture",C(False)),C(True)),C(True))),C(True)),
            T(Q("eq",G(V("request"),"/independentBodyTexturePreviewSubdivisions",C(None)),C(None)),C(True),
                Both(bind_appearance,C("preview" in enrollment.get("independentBody",{}).get("retainedAppearance",{}))))),C(True),
            "actual-enrolled-body-field-and-independent-registered-originals")),
        ("exactSeamPortScope",Require(Both(
            T(Q("eq",G(V("request"),"/includeExactSeamJoinedBodyGlb",C(False)),C(True)),
                Both(infer_membership,Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),
                    C(all(k in enrollment.get("independentBody",{}) for k in ("glb","exactSeamJoining")))),C(True)),
            T(Q("eq",G(V("request"),"/useExactSeamJoinedBodyForRig",C(False)),C(True)),
                Both(bind_rig,C("exactSeamJoining" in enrollment.get("independentBody",{})),
                    C("measuredAttachmentRegion" not in enrollment.get("independentBody",{}).get("rigBinding",{}))),C(True))),C(True),
            "require-enrolled-exact-measured-seam-and-compatible-body-port")),
        ("rigBindingScope",Require(T(bind_rig,Both(infer_membership,
            Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),C(membership_rig is not None)),C(True)),C(True),
            "actual-enrolled-body-rest-rig-and-independent-measured-pose-sources")),
        ("combinedBodyScope",Require(T(Q("eq",G(V("request"),"/combineIndependentBodyRigAndAppearance",C(False)),C(True)),
            Both(bind_rig,bind_appearance,
                Q("eq",G(V("request"),"/useExactSeamJoinedBodyForRig",C(False)),C(False)),
                C("measuredAttachmentRegion" in enrollment.get("independentBody",{}).get("rigBinding",{})),
                C(enrollment.get("independentBody",{}).get("retainedAppearance",{}).get("bodySurface")=="local-measured-attachment")),
            C(True)),C(True),"actual-exact-same-native-attachment-rig-and-independent-body-appearance")),
        ("equipmentCompositionScope",Require(Both(
            T(Q("eq",G(V("request"),"/composeIndependentEquipment",C(False)),C(True)),
                Both(infer_membership,C("independentEquipment" in enrollment),
                    C(enrollment.get("existingEquipment") is not None)),C(True)),
            T(Q("eq",G(V("request"),"/includeIndependentEquipmentGlb",C(False)),C(True)),
                Both(infer_membership,Q("eq",G(V("request"),"/composeIndependentEquipment",C(False)),C(True)),
                    C("glb" in enrollment.get("independentEquipment",{}))),C(True))),C(True),
            "actual-enrolled-independent-element-composition-and-optional-geometry-export")),
        ("detachedEquipmentScope",Require(T(reuse_detached,Both(infer_membership,
            Q("eq",G(V("request"),"/composeIndependentEquipment",C(False)),C(True)),C(detached_enrolled)),C(True)),
            C(True),"actual-enrolled-independent-detached-original-reuse")),
        ("bodyCompositionScope",Require(Both(
            T(Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),
                Both(infer_membership,C("independentBody" in enrollment)),C(True)),
            T(Q("eq",G(V("request"),"/includeIndependentBodyGlb",C(False)),C(True)),
                Both(infer_membership,Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),
                    C("glb" in enrollment.get("independentBody",{}))),C(True)),
            T(Q("eq",G(V("request"),"/includeLocalMeasuredAttachmentGlb",C(False)),C(True)),
                Both(infer_membership,Q("eq",G(V("request"),"/composeIndependentBody",C(False)),C(True)),
                    C(all(k in enrollment.get("independentBody",{}) for k in ("glb","localAttachmentGlb")))),C(True))),C(True),
            "actual-enrolled-independent-body-composition-and-optional-geometry-export")),
        ("counterpartScope",Require(T(Q("eq",G(V("request"),"/reconstructBareBodyCounterpart",C(False)),C(True)),
            Both(infer_membership,C("bareCounterpart" in enrollment)),C(True)),C(True),
            "actual-enrolled-measured-bare-body-counterpart-not-unseen-invention")),
        ("membershipScope",Require(T(infer_membership,Both(C(membership_pairs is not None),
            Q("eq",G(V("request"),"/component"),C(enrollment.get("component"))),
            Q("eq",Len(Filter(V("signedViews"),Both(
                Q("eq",G(V("item"),"/characterForm",C(None)),C(enrollment.get("characterForm"))),
                Q("eq",G(V("item"),"/registeredPoseSha256",C(None)),C(enrollment.get("registeredPoseSha256"))),
                Q("eq",G(V("item"),"/configurationSha256",C(None)),C(enrollment.get("equippedConfigurationSha256")))))),
                Len(V("signedViews")))),C(True)),C(True),"actual-equipped-fitted-Character-hull-not-unrelated-view")),
        *read_inputs,
        ("appearancePolicy",Require(T(Q("eq",G(V("request"),"/inferAppearance",C(False)),C(True)),
            C("appearance" in policy),C(True)),C(True),"actual-enrolled-K01-depth-diffuse-policy")),
        ("texturePolicy",Require(T(Q("eq",G(V("request"),"/inferTexture",C(False)),C(True)),
            C("texture" in policy.get("appearance",{})),C(True)),C(True),"actual-enrolled-K01-registered-nonuniform-texture-policy")),
        ("texturePreviewPolicy",Require(T(Q("eq",G(V("request"),"/texturePreviewSubdivisions",C(None)),C(None)),C(True),
            Both(Q("eq",G(V("request"),"/inferTexture",C(False)),C(True)),
                C("preview" in policy.get("appearance",{}).get("texture",{})))),
            C(True),"actual-enrolled-budgeted-native-texture-preview")),
        ("textureCompletionPolicy",Require(T(Q("eq",G(V("request"),"/inferTextureCompletion",C(False)),C(True)),
            Both(Q("eq",G(V("request"),"/inferTexture",C(False)),C(True)),
                Q("ne",G(V("request"),"/semanticLayer",C(None)),C(None)),
                C("completion" in policy.get("appearance",{}).get("texture",{}))),
            C(True)),C(True),"actual-enrolled-same-feature-hidden-texture-continuation")),
        ("reflectancePolicy",Require(T(Q("eq",G(V("request"),"/inferRegionalReflectance",C(False)),C(True)),
            Both(C("reflectance" in policy.get("appearance",{})),Q("ne",G(V("request"),"/semanticLayer",C(None)),C(None))),
            C(True)),C(True),"actual-enrolled-controlled-photometry-and-exclusive-feature")),
        ("reflectanceViewPolicy",Require(T(Q("eq",G(V("request"),"/regionalReflectanceView",C(None)),C(None)),C(True),
            Both(C("view" in policy.get("appearance",{}).get("reflectance",{})),
                Q("eq",G(V("request"),"/inferRegionalReflectance",C(False)),C(True)))),
            C(True),"actual-enrolled-controlled-candidate-reflectance-view")),
        ("semanticsPolicy",Require(T(Q("eq",G(V("request"),"/semanticLayer",C(None)),C(None)),C(True),
            Q("in",G(V("request"),"/semanticLayer"),C(list(policy.get("appearance",{}).get("semanticRegions",{}).get("layers",{}))))),
            C(True),"actual-enrolled-K01-semantic-feature-layer")),
        ("membershipPairs",evidence_pairs),
        ("detachedEquipmentOriginal",detached_bundle),
        ("rigBundle",rig_bundle),
        ("appearanceBundle",appearance_bundle),
    ],{"op":"geometry.infer-character-hull","request":Merge(V("request"),R(views=V("views"),membershipPairs=V("membershipPairs"),
        bodyRigBinding=V("rigBundle"),bodyAppearanceBinding=V("appearanceBundle"),
        detachedEquipmentOriginal=V("detachedEquipmentOriginal"))),"policy":C(policy)})}
    if not population:
        functions.update(study_binding_functions(namespace,study_binding))
        field,face,requested=map(V,("field","face","requested"))
        functions["hull.sample-diffuse"]={"parameters":["field","requested"],"body":L([
            ("face",Require(Both(Q("ge",requested,C(0)),Q("lt",requested,Len(G(field,"/faceMaterials"))),
                Q("eq",Z("rem",requested,C(1)),C(0))),requested,"actual-K01-hull-face-index")),
            ("material",At(G(field,"/faceMaterials"),face)),
        ],T(Q("eq",V("material"),C(None)),R(face=face,state=C("appearance-unresolved"),rgb=C(None)),
            R(face=face,state=C("inferred-heldout-supported-face-diffuse"),colorSpace=G(field,"/colorSpace"),
                rgb=G(At(G(field,"/materials"),V("material")),"/linearRgb"))))}
        functions["hull.sample-semantic"]={"parameters":["field","requested"],"body":L([
            ("face",Require(Both(Q("ge",requested,C(0)),Q("lt",requested,Len(G(field,"/faceAssignments"))),
                Q("eq",Z("rem",requested,C(1)),C(0))),requested,"actual-K01-semantic-hull-face-index")),
            ("assignment",At(G(field,"/faceAssignments"),face)),
        ],T(Q("eq",V("assignment"),C(None)),R(face=face,state=C("semantic-observation-unresolved"),
            feature=C(None),diagnostics=At(G(field,"/faceObservations"),face)),
            Merge(V("assignment"),R(state=C("inferred-heldout-supported-feature"),layer=G(field,"/layer"),
                observation=At(G(field,"/faceObservations"),face)))))}
        functions["hull.semantic-region-boundary"]={"parameters":["graph","requested"],"body":L([
            ("catalog",G(V("graph"),"/indexedByRegionSeedFace")),
            ("seed",Require(Both(Q("ge",requested,C(0)),Q("lt",requested,Len(V("catalog"))),
                Q("eq",Z("rem",requested,C(1)),C(0))),requested,"actual-K01-semantic-region-seed-index")),
            ("boundary",At(V("catalog"),V("seed"))),
        ],T(Q("eq",V("boundary"),C(None)),R(regionSeedFace=V("seed"),state=C("no-supported-native-region-at-seed")),
            Merge(V("boundary"),R(state=C("actual-observed-typed-region-boundary"),canonicalMutation=C(False)))))}
        def index(level, i, j):
            return Z("add",Z("sub",Z("mul",i,Z("add",level,C(1))),
                Z("div",Z("mul",i,Z("sub",i,C(1))),C(2))),j)
        degree,i,j,axis,step,net,w=map(V,("degree","i","j","axis","step","net","weights"))
        sample_weights=V("sampleWeights")
        level=Z("sub",degree,step)
        coeff=lambda di,dj: At(At(net,index(level,Z("add",i,C(di)),Z("add",j,C(dj)))),axis)
        next_net=flat(Map(Range(C(0),level),Map(Range(C(0),Z("sub",level,i)),
            Map(C([0,1,2]),A("add",A("mul",At(sample_weights,C(0)),coeff(1,0)),A("mul",At(sample_weights,C(1)),coeff(0,1)),
                A("mul",At(sample_weights,C(2)),coeff(0,0))),"axis"),"j"),"i"))
        functions["hull.sample-texture"]={"parameters":["field","sample"],"body":L([
            ("requested",G(V("sample"),"/face")),
            ("face",Require(Both(Q("ge",requested,C(0)),Q("lt",requested,Len(G(field,"/charts"))),
                Q("eq",Z("rem",requested,C(1)),C(0))),requested,"actual-K01-texture-chart-face")),
            ("chart",At(G(field,"/charts"),face)),
            ("degree",G(field,"/degree")),
            ("weights",G(V("sample"),"/barycentric")),
            ("scope",Require(Both(Q("eq",Len(w),C(3)),Q("eq",Len(Filter(w,Both(Q("ge",V("item"),C(0.)),
                Q("le",V("item"),C(1.))))),C(3)),
                Q("le",A("abs",A("sub",A("add",At(w,C(0)),At(w,C(1)),At(w,C(2))),C(1.))),C(1e-12))),
                C(True),"actual-normalized-K01-texture-barycentric-sample")),
            ("sampleWeights",Map(w,A("div",V("item"),A("add",At(w,C(0)),At(w,C(1)),At(w,C(2)))))),
            ("controls",G(V("chart"),"/controls",C(None))),
        ],T(Q("eq",V("controls"),C(None)),R(face=face,state=G(V("chart"),"/state"),rgb=C(None)),
            R(face=face,state=G(V("chart"),"/state"),colorSpace=G(field,"/colorSpace"),
                rgb=At(Fold(Range(C(0),degree),V("controls"),next_net,name="step",accumulator="net"),C(0)))))}
        return Program(L([("hull",Call("hull.solve",request)),
            ("field",G(V("hull"),"/representation/appearance",C(None))),
            ("requested",G(request,"/appearanceFaces",C([]))),
            ("samples",T(Q("eq",V("field"),C(None)),C([]),
                Require(Q("le",Len(V("requested")),C(policy["maximumFaces"])),
                    Map(V("requested"),Call("hull.sample-diffuse",V("field"),V("item"))),
                    "bounded-K01-hull-diffuse-query"))),
            ("semantic",G(V("hull"),"/representation/semanticRegions",C(None))),
            ("semanticFaces",G(request,"/semanticFaces",C([]))),
            ("semanticSamples",T(Q("eq",V("semantic"),C(None)),C([]),
                Require(Q("le",Len(V("semanticFaces")),C(policy["maximumFaces"])),
                    Map(V("semanticFaces"),Call("hull.sample-semantic",V("semantic"),V("item"))),
                    "bounded-K01-hull-owned-semantic-query"))),
            ("semanticStudies",G(V("hull"),"/representation/semanticSurfaceStudies",C(None))),
            ("semanticStudyDigest",T(Q("eq",G(V("semanticStudies"),"/state",C(None)),C("actual-selected-native-character-surface-studies")),
                _semantic_study_digest(V("semanticStudies")),C(None))),
            ("semanticBoundaryGraph",G(V("semantic"),"/regionBoundaryGraph",C(None))),
            ("requestedSemanticBoundaries",G(request,"/semanticBoundaryRegions",C([]))),
            ("semanticBoundaries",T(Q("eq",V("semanticBoundaryGraph"),C(None)),C([]),
                Require(Both(Q("le",Len(V("requestedSemanticBoundaries")),C(policy["maximumFaces"])),
                    Q("eq",Len({"op":"unique","value":V("requestedSemanticBoundaries")}),Len(V("requestedSemanticBoundaries")))),
                    Map(V("requestedSemanticBoundaries"),Call("hull.semantic-region-boundary",V("semanticBoundaryGraph"),V("item"))),
                    "bounded-distinct-K01-native-semantic-region-boundary-query"))),
            ("texture",G(V("hull"),"/representation/texture",C(None))),
            ("textureLocations",G(request,"/textureLocations",C([]))),
            ("textureSamples",T(Q("eq",V("texture"),C(None)),C([]),
                Require(Q("le",Len(V("textureLocations")),C(policy.get("appearance",{}).get("texture",{}).get("maximumQueries",0))),
                    Map(V("textureLocations"),Call("hull.sample-texture",V("texture"),V("item"))),
                    "bounded-K01-hull-owned-texture-query"))),
            ("studyBindings",Call("hull.study.resolve",V("hull"),G(request,"/studyBindings",C([])))),
            ("mixedSubregions",G(V("hull"),"/representation/bodyEquipmentMembership/independentlyMeasuredMixedFacetSubregions",C(None))),
            ("mixedSubregionDigest",T(Q("eq",V("mixedSubregions"),C(None)),C(None),_mixed_subregion_digest(V("mixedSubregions")))),
            ("attachedBody",G(V("hull"),"/representation/bodyEquipmentMembership/independentBodyRepresentation/actualLocallyAttachedMeasuredSurfaces",C(None))),
            ("attachedBodyDigest",T(Q("eq",V("attachedBody"),C(None)),C(None),_attached_body_digest(V("attachedBody")))),
            ("measuredBody",G(V("hull"),"/representation/bodyEquipmentMembership/independentBodyRepresentation",C(None))),
            ("measuredSeamBody",G(V("measuredBody"),"/exactSeamJoinedBody",C(None))),
            ("measuredBodyDigest",T(Q("eq",G(V("measuredBody"),"/nativeBody",C(None)),C(None)),C(None),_measured_body_digest(V("measuredBody")))),
            ("measuredSeamBodyDigest",T(Q("eq",G(V("measuredSeamBody"),"/nativeBody",C(None)),C(None)),C(None),_measured_body_digest(V("measuredSeamBody")))),
            ("matchedBody",G(V("hull"),"/representation/bodyEquipmentMembership/independentMatchedRigAndAppearanceBody",C(None))),
            ("matchedBodyDigest",T(Q("eq",G(V("matchedBody"),"/state",C(None)),
                C("native-measured-rig-and-diffuse-operate-on-the-same-attached-body")), _matched_body_digest(V("matchedBody")),C(None))),
            ("material",G(V("hull"),"/representation/regionalReflectance",C(None))),
            ("reflectanceCandidateDigest",T(Q("gt",G(V("material"),"/supportedRegions",C(0)),C(0)),
                _reflectance_candidate_digest(G(V("hull"),"/representation")),C(None))),
        ],R(state=G(V("hull"),"/state"),representation=G(V("hull"),"/representation"),
            diagnostics=Merge(V("hull"),R(appearanceSamples=V("samples"),semanticSamples=V("semanticSamples"),semanticBoundaries=V("semanticBoundaries"),
                textureSamples=V("textureSamples"),studyBindings=V("studyBindings"),reflectanceCandidateDigest=V("reflectanceCandidateDigest"),
                mixedSubregionCandidateDigest=V("mixedSubregionDigest"),measuredBodyAttachmentCandidateDigest=V("attachedBodyDigest"),
                measuredBodyCompositionCandidateDigest=V("measuredBodyDigest"),measuredExactSeamBodyCompositionCandidateDigest=V("measuredSeamBodyDigest"),
                semanticSurfaceStudyCandidateDigest=V("semanticStudyDigest"),matchedRigAppearanceCandidateDigest=V("matchedBodyDigest"))),
            canonicalMutation=C(False))),functions)
    components=G(request,"/components")
    grid=G(request,"/grid")
    extent=Z("mul",Z("mul",Z("mul",At(grid,C(0)),At(grid,C(1))),At(grid,C(2))),Len(components))
    one=R(component=G(V("item"),"/component"),result=Call("hull.solve",
        Merge(V("frame"),R(component=G(V("item"),"/component"),witnesses=G(V("item"),"/witnesses")))))
    return Program(L([
        ("frame",R(frame=G(request,"/frame"),origin=G(request,"/origin"),grid=grid,cellMetres=G(request,"/cellMetres"),
            inferAppearance=G(request,"/inferAppearance",C(False)))),
        ("requested",Require(Both(Q("ge",Len(components),C(2)),Q("le",Len(components),C(policy["maximumComponents"])),
            Q("eq",Len({"op":"unique","value":Map(components,G(V("item"),"/component"))}),Len(components)),
            Q("eq",Len(grid),C(3)),Q("le",extent,C(policy["maximumCombinedCells"]))),components,
            "distinct-enrolled-Character-component-requests-and-aggregate-grid-admission")),
        ("results",Map(V("requested"),one)),
        ("comparison",{"op":"geometry.compare-character-hulls","request":Merge(V("frame"),R(components=V("results")))}),
    ],R(state=G(V("comparison"),"/state"),components=V("results"),comparison=V("comparison"),canonicalMutation=C(False))),functions)


def install_retained_reflectance_view(assembly, grant, policy, authorized):
    """Reuse an exact enrolled acquired candidate rather than fitting on receipt."""
    if grant is None:
        return
    if not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-reflectance-view/1" or not policy:
        fail("unscoped_character_reflectance","A retained material view needs the same controlled-view policy")
    candidate=grant.get("candidate")
    root=grant.get("evidenceRoot")
    native_digest=grant.get("candidateDigest")
    required=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    if (not isinstance(candidate,dict) or not isinstance(root,str) or root not in authorized
            or not isinstance(native_digest,str) or len(native_digest)!=64 or any(v not in "0123456789abcdef" for v in native_digest)
            or any(not isinstance(candidate.get(key),str) or not candidate[key] for key in required)
            or candidate["revision"]=="self" or not candidate["object"].startswith(candidate["namespace"]+":")):
        fail("unscoped_character_reflectance","Select an exact authorized immutable candidate object before using its material")
    pin={key:candidate[key] for key in required+optional if candidate.get(key) is not None}
    pinned=C(pin)
    field={"op":"native.query","request":scoped_request(pinned,operation=const("get"),kind=const("objects"),
        id=get(pinned,"/object"),pointer=const("/payload"))}
    assembled=Program(L([
        ("query",field),
        ("row",At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"exact-authorized-retained-Character-material-surface"),C(0))),
        ("materialShell",G(V("row"),"/value")),
        ("candidate",Require(Q("eq",_reflectance_candidate_digest(V("materialShell")),C(native_digest)),
            V("materialShell"),"exact-retained-material-and-actual-shell-content-digest")),
        ("view",{"op":"geometry.evaluate-character-reflectance","candidate":V("candidate"),"request":I("/request"),"policy":C(policy)}),
    ],Merge(V("view"),R(source=R(namespace=C(pin["namespace"]),revision=C(pin["revision"]),object=C(pin["object"]),evidenceRoot=C(root),
        candidateDigest=C(native_digest)),
        receiverTrainingRequired=C(False),canonicalMutation=C(False)))))
    assembly.program("character.surface.evaluate-reflectance",assembled,
        ordinary_contract("character","surface-evaluate-reflectance",["request"],["state","samples","nativeMesh","source","receiverTrainingRequired","canonicalMutation"]))


def install_retained_mixed_subregions(assembly, grant, membership, authorized, *, body_attachment=False):
    """Read retained native subregions without replaying acquisition.

    This is a scoped read of an unchanged prior candidate, not a new
    canonical Character assertion or an automatic complete body merge.
    """
    if grant is None:
        return
    grant_schema=("asterion.character-retained-measured-body-attachments/1" if body_attachment
        else "asterion.character-retained-measured-subregions/1")
    if (not isinstance(grant,dict) or grant.get("schema")!=grant_schema
            or not membership or "maximumMixedFacetSubcells" not in membership
            or body_attachment and not membership.get("independentBody")):
        fail("unscoped_character_membership","Retained native subregions need the original controlled acquisition enrollment")
    candidate,root,witness=grant.get("candidate"),grant.get("evidenceRoot"),grant.get("candidateDigest")
    maximum=grant.get("maximumReadRegions")
    required=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    if (not isinstance(candidate,dict) or not isinstance(root,str) or root not in authorized
            or not isinstance(witness,str) or len(witness)!=64 or any(v not in "0123456789abcdef" for v in witness)
            or type(maximum) is not int or not 0<maximum<=membership["maximumMixedFacetSubcells"]
            or any(not isinstance(candidate.get(k),str) or not candidate[k] for k in required)
            or candidate["revision"]=="self" or not candidate["object"].startswith(candidate["namespace"]+":")):
        fail("unscoped_character_membership","Retained candidates require the exact prior revision and enrolled digest")
    pin={key:candidate[key] for key in required+optional if candidate.get(key) is not None}
    pinned=C(pin)
    source_path="/payload/representation/bodyEquipmentMembership/"
    if body_attachment:
        pointer=source_path+"independentBodyRepresentation/actualLocallyAttachedMeasuredSurfaces"
        schema="asterion.character-locally-attached-measured-body-surfaces/1"
        domain=_attached_body_digest
        catalog="/patches"
        operation="surface-read-measured-body-attachments"
        state="retained-native-body-attachments"
    else:
        pointer=source_path+"independentlyMeasuredMixedFacetSubregions"
        schema="asterion.character-measured-mixed-facet-subregions/1"
        domain=_mixed_subregion_digest
        catalog="/nativeConnectedSubregions"
        operation="surface-read-measured-subregions"
        state="retained-native-subregions"
    query={"op":"native.query","request":scoped_request(pinned,operation=const("get"),kind=const("objects"),
        id=get(pinned,"/object"),pointer=const(pointer))}
    compiled=Program(L([
        ("query",query),
        ("row",At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"exact-retained-Character-mixed-subregion-source"),C(0))),
        ("candidate",G(V("row"),"/value")),
        ("authority",Require(Both(*[Q("eq",G(V("candidate"),"/"+key),C(membership[key]))
            for key in ("characterForm","registeredPoseSha256","bareConfigurationSha256","equippedConfigurationSha256")]),
            C(True),"original-Character-and-controlled-configurations")),
        ("admitted",Require(Both(Q("eq",G(V("candidate"),"/schema"),C(schema)),
            Q("eq",domain(V("candidate")),C(witness)),
            Q("eq",G(V("candidate"),"/canonicalMutation"),C(False))),
            G(V("candidate"),catalog),"same-exact-retained-native-subregion-bytes")),
        ("indices",G(I("/request"),"/regionIndices",C([]))),
        ("selection",Require(Both(Q("le",Len(V("indices")),C(maximum)),
            Q("eq",Len({"op":"unique","value":V("indices")}),Len(V("indices")))),
            V("indices"),"distinct-bounded-native-subregion-selection")),
        ("selected",Map(V("selection"),L([
            ("index",Require(Both(Q("ge",V("item"),C(0)),Q("lt",V("item"),Len(V("admitted"))),
                Q("eq",Z("rem",V("item"),C(1)),C(0))),V("item"),"actual-native-connected-subregion-index")),
        ],R(index=V("index"),observed=At(V("admitted"),V("index")))))),
    ],R(state=C(state),regionCount=Len(V("admitted")),regions=V("selected"),
        source=R(namespace=C(pin["namespace"]),revision=C(pin["revision"]),object=C(pin["object"]),
            evidenceRoot=C(root),candidateDigest=C(witness)),receiverTrainingRequired=C(False),
        canonicalMutation=C(False))))
    assembly.program("character.surface."+operation.removeprefix("surface-"),compiled,ordinary_contract("character",
        operation,["request"],["state","regionCount","regions","source","receiverTrainingRequired","canonicalMutation"]))


def install_retained_semantic_studies(assembly, grant, semantic, maximum_faces, authorized):
    if grant is None:
        return
    if (not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-semantic-surface-studies/1"
            or not semantic):
        fail("unscoped_character_semantic_studies","Retained semantic studies need the same independently observed Character feature layer")
    source=grant.get("candidate")
    root,witness=grant.get("evidenceRoot"),grant.get("candidateDigest")
    layer,frame,component=(grant.get(k) for k in ("layer","frame","originalComponent"))
    maximum=grant.get("maximumReadRegions")
    required=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    if (not isinstance(source,dict) or not isinstance(root,str) or root not in authorized
            or not isinstance(witness,str) or len(witness)!=64 or any(c not in "0123456789abcdef" for c in witness)
            or any(not isinstance(v,str) or not 0<len(v)<=256 for v in (layer,frame,component))
            or layer not in semantic["layers"] or type(maximum) is not int or not 0<maximum<=maximum_faces
            or any(not isinstance(source.get(k),str) or not source[k] for k in required)
            or source["revision"]=="self" or not source["object"].startswith(source["namespace"]+":")):
        fail("unscoped_character_semantic_studies","Pin the exact study revision, observed layer, original component and native mesh digest")
    pin={k:source[k] for k in required+optional if source.get(k) is not None}
    query={"op":"native.query","request":scoped_request(C(pin),operation=const("get"),kind=const("objects"),
        id=C(pin["object"]),pointer=C("/payload/representation/semanticSurfaceStudies"))}
    scope={"characterForm":semantic["characterForm"],"layer":layer,"frame":frame,"originalComponent":component}
    program=Program(L([
        ("query",query),
        ("candidate",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"exact-authorized-retained-native-semantic-studies"),C(0)),"/value")),
        ("regions",Require(Both(
            Q("eq",G(V("candidate"),"/schema"),C("asterion.character-observed-semantic-surface-studies/1")),
            Q("eq",G(V("candidate"),"/state"),C("actual-selected-native-character-surface-studies")),
            Q("eq",G(V("candidate"),"/canonicalMutation"),C(False)),
            *[Q("eq",G(V("candidate"),"/"+key),C(value)) for key,value in scope.items()],
            Q("eq",_semantic_study_digest(V("candidate")),C(witness))),
            G(V("candidate"),"/regions"),"same-exact-original-Character-semantic-studies-and-native-geometry")),
        ("seeds",G(I("/request"),"/regionSeedFaces",C([]))),
        ("bounded",Require(Both(Q("le",Len(V("seeds")),C(maximum)),
            Q("eq",Len({"op":"unique","value":V("seeds")}),Len(V("seeds")))),
            V("seeds"),"distinct-bounded-original-semantic-study-query")),
        ("selected",Map(V("bounded"),L([
            ("seed",V("item")),
            ("matches",Filter(V("regions"),Q("eq",G(V("item"),"/regionSeedFace"),V("seed")))),
            ],At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"exact-native-semantic-study-seed"),C(0))))),
    ],R(state=C("retained-native-semantic-surface-studies"),regions=V("selected"),scope=C(scope),
        source=R(namespace=C(pin["namespace"]),revision=C(pin["revision"]),object=C(pin["object"]),
            evidenceRoot=C(root),candidateDigest=C(witness)),receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    assembly.program("character.surface.read-semantic-studies",program,
        ordinary_contract("character","surface-read-semantic-studies",["request"],
            ["state","regions","scope","source","receiverTrainingRequired","canonicalMutation"]))


def install_retained_matched_body(assembly, grant, membership, authorized):
    if grant is None:
        return
    if not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-matched-rig-appearance/1":
        fail("unscoped_character_matched_body","An independently acquired native rig and material needs its own exact retained grant")
    body=(membership or {}).get("independentBody",{})
    rig,appearance=body.get("rigBinding",{}),body.get("retainedAppearance",{})
    if ("measuredAttachmentRegion" not in rig or rig.get("measuredAttachmentRegion")!=appearance.get("measuredAttachmentRegion")
            or rig.get("bindingGeometryDigest")!=appearance.get("measuredAttachmentGeometrySha256")
            or appearance.get("bodySurface")!="local-measured-attachment"):
        fail("unscoped_character_matched_body","Retain the same separately enrolled body geometry, original rig and independently fitted material")
    source=grant.get("candidate")
    root,witness=grant.get("evidenceRoot"),grant.get("candidateDigest")
    required=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    if (not isinstance(source,dict) or not isinstance(root,str) or root not in authorized
            or not isinstance(witness,str) or len(witness)!=64 or any(c not in "0123456789abcdef" for c in witness)
            or any(not isinstance(source.get(k),str) or not source[k] for k in required)
            or source["revision"]=="self" or not source["object"].startswith(source["namespace"]+":")):
        fail("unscoped_character_matched_body","Need an exact immutable authorized Character body candidate and native payload digest")
    pin={k:source[k] for k in required+optional if source.get(k) is not None}
    query={"op":"native.query","request":scoped_request(C(pin),operation=const("get"),kind=const("objects"),
        id=C(pin["object"]),pointer=C("/payload/representation/bodyEquipmentMembership/independentMatchedRigAndAppearanceBody"))}
    program=Program(L([
        ("query",query),
        ("candidate",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-pinned-matched-native-Character-body"),C(0)),"/value")),
        ("body",Require(Both(
            Q("eq",G(V("candidate"),"/schema"),C("asterion.character-measured-native-rig-and-diffuse-binding/1")),
            Q("eq",G(V("candidate"),"/state"),C("native-measured-rig-and-diffuse-operate-on-the-same-attached-body")),
            Q("eq",G(V("candidate"),"/canonicalMutation"),C(False)),
            Q("eq",G(V("candidate"),"/bindingGeometryDigest"),C(rig["bindingGeometryDigest"])),
            Q("eq",G(V("candidate"),"/actualRigCatalogDigest"),C(rig["rigCatalogDigest"])),
            Q("eq",G(V("candidate"),"/nativeRiggedAppearanceBody/characterForm"),C(membership["characterForm"])),
            Q("eq",G(V("candidate"),"/nativeRiggedAppearanceBody/restPoseSha256"),C(membership["registeredPoseSha256"])),
            Q("eq",_matched_body_digest(V("candidate")),C(witness))),
            G(V("candidate"),"/nativeRiggedAppearanceBody"),"reopen-exact-observed-native-geometry-pose-and-diffuse-coefficients")),
    ],R(state=C("retained-native-rig-and-diffuse-body"),nativeMesh=V("body"),
        bindingGeometryDigest=G(V("candidate"),"/bindingGeometryDigest"),rigCatalogDigest=G(V("candidate"),"/actualRigCatalogDigest"),
        supportedNativeFaces=G(V("candidate"),"/supportedNativeFaces"),unresolvedNativeFaces=G(V("candidate"),"/unresolvedNativeFaces"),
        spatialSceneSource=R(schema=C("asterion.character-matched-spatial-source/1"),
            handle=R(namespace=C(pin["namespace"]),revision=C(pin["revision"]),object=C(pin["object"])),
            candidateDigest=C(witness),bindingGeometryDigest=G(V("candidate"),"/bindingGeometryDigest"),
            rigCatalogDigest=G(V("candidate"),"/actualRigCatalogDigest")),
        source=R(namespace=C(pin["namespace"]),revision=C(pin["revision"]),object=C(pin["object"]),
            evidenceRoot=C(root),candidateDigest=C(witness)),receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    assembly.program("character.surface.read-matched-rig-appearance",program,
        character_scene_contract())


def _prepare_silhouette_hull(source, character, authorized):
    if not isinstance(source,dict) or source.get("schema")!="asterion.character-silhouette-hull-policy/1":
        fail("invalid_character_hull","A visual hull needs its actual owned silhouette policy")
    handles=source.get("witnesses")
    if not isinstance(handles,dict) or len(handles)<3 or not set(handles)<=set(authorized):
        fail("unscoped_character_hull","Fit and check registration need separate exact authorized source evidence")
    witnesses={}
    for root,selector in handles.items():
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(selector,dict) or any(not isinstance(selector.get(key),str) or not selector[key] for key in required)
                or selector["revision"]=="self" or not selector["object"].startswith(selector["namespace"]+":")):
            fail("unscoped_character_hull","A mask appearing similar is not a trusted camera and silhouette witness")
        witnesses[root]={key:selector[key] for key in required+optional if selector.get(key) is not None}
    policy={}
    for key in ("maximumViews","maximumEvidencePixels","maximumRunsPerView","maximumCells","maximumVertices","maximumFaces"):
        if type(source.get(key)) is not int or source[key]<=0 or key=="maximumViews" and source[key]<3:
            fail("invalid_character_hull","Actual metric hull needs bounded projection and topology work")
        policy[key]=source[key]
    for key in ("minimumDepth","projectionMarginPixels","minimumRaySeparationSine","minimumHeldoutCoverage","maximumHeldoutOverfill"):
        policy[key]=finite(source.get(key))
        if policy[key]<=0 or key in ("minimumRaySeparationSine","minimumHeldoutCoverage","maximumHeldoutOverfill") and policy[key]>1:
            fail("invalid_character_hull","Actual view comparison needs calibrated positive bounds")
    if "minimumFreeSpaceSeparationMetres" in source:
        margin=finite(source["minimumFreeSpaceSeparationMetres"])
        if margin<=0:
            fail("invalid_character_hull","Front-depth witnesses require calibrated positive free-space separation")
        policy["minimumFreeSpaceSeparationMetres"]=margin
    originals={}
    if source.get("originalMasks") is not None:
        mask_policy=source["originalMasks"]
        if not isinstance(mask_policy,dict) or mask_policy.get("schema")!="asterion.character-original-mask-policy/1":
            fail("invalid_character_hull","Direct calibrated mask reads need an exact signed original-resource policy")
        masks=mask_policy.get("assets")
        if not isinstance(masks,dict) or not masks or not set(masks)<=set(authorized):
            fail("unscoped_character_hull","Each originally acquired PNG must belong to the authorized evidence roots")
        limit={}
        for key in ("maximumEncodedBytesPerMask","maximumAggregateEncodedBytes"):
            value=mask_policy.get(key)
            if type(value) is not int or not 0<value<=2**63-1:
                fail("invalid_character_hull","Original PNG masks need actual per-source and aggregate encoded read limits")
            limit[key]=value
        if limit["maximumEncodedBytesPerMask"]>limit["maximumAggregateEncodedBytes"]:
            fail("invalid_character_hull","A single mask read may not exceed aggregate resource admission")
        unknown=finite(mask_policy.get("maximumHeldoutUnknownFraction"))
        if not 0<=unknown<=1:
            fail("invalid_character_hull","The maximum unknown heldout footprint fraction must be normalized")
        limit["maximumHeldoutUnknownFraction"]=unknown
        for root,row in masks.items():
            required=("namespace","revision","object","sha256")
            optional=("lease","lease_epoch","generation","selector","binding")
            if (not isinstance(row,dict) or any(not isinstance(row.get(key),str) or not row[key] for key in required)
                or row["revision"]=="self" or not row["object"].startswith(row["namespace"]+":") or len(row["sha256"])!=64
                or any(c not in "0123456789abcdef" for c in row["sha256"]) or type(row.get("encodedBytes")) is not int
                or not 0<row["encodedBytes"]<=limit["maximumEncodedBytesPerMask"]):
                fail("unscoped_character_hull","A registered mask requires exact signed original byte extent, hash, and revision")
            originals[root]={key:row[key] for key in required+optional+("encodedBytes",) if row.get(key) is not None}
        policy["originalMasks"]=limit
    depth_originals={}
    if source.get("originalDepth") is not None:
        depth_policy=source["originalDepth"]
        if not isinstance(depth_policy,dict) or depth_policy.get("schema")!="asterion.character-original-depth-policy/1" or "minimumFreeSpaceSeparationMetres" not in policy:
            fail("invalid_character_hull","Direct first-hit depth needs exact original authority and a signed metric free-space tolerance")
        assets=depth_policy.get("assets")
        if not isinstance(assets,dict) or not assets or not set(assets)<=set(authorized):
            fail("unscoped_character_hull","Each originally acquired metric depth PNG must belong to authorized evidence roots")
        limit={}
        for key in ("maximumEncodedBytesPerDepth","maximumAggregateEncodedBytes"):
            value=depth_policy.get(key)
            if type(value) is not int or not 0<value<=2**63-1:
                fail("invalid_character_hull","Original PNG depth needs per-source and aggregate encoded read limits")
            limit[key]=value
        if limit["maximumEncodedBytesPerDepth"]>limit["maximumAggregateEncodedBytes"]:
            fail("invalid_character_hull","A single first-hit depth read may not exceed aggregate resource admission")
        for root,row in assets.items():
            required=("namespace","revision","object","sha256")
            optional=("lease","lease_epoch","generation","selector","binding")
            if (not isinstance(row,dict) or any(not isinstance(row.get(key),str) or not row[key] for key in required)
                or row["revision"]=="self" or not row["object"].startswith(row["namespace"]+":") or len(row["sha256"])!=64
                or any(c not in "0123456789abcdef" for c in row["sha256"]) or type(row.get("encodedBytes")) is not int
                or not 0<row["encodedBytes"]<=limit["maximumEncodedBytesPerDepth"]):
                fail("unscoped_character_hull","First-hit depth requires the signed original resource, revision, exact length and SHA-256")
            depth_originals[root]={key:row[key] for key in required+optional+("encodedBytes",) if row.get(key) is not None}
        verification=depth_policy.get("heldoutSurfaceVerification")
        if not isinstance(verification,dict) or verification.get("schema")!="asterion.character-depth-shell-verification-policy/1":
            fail("invalid_character_hull","Registered Character depth requires direct independent first-hit checking of the emitted shell")
        total=verification.get("maximumHeldoutDepthPixels")
        if type(total) is not int or not 0<total<=policy["maximumEvidencePixels"]:
            fail("invalid_character_hull","The complete heldout depth observation needs an admitted foreground pixel grant")
        check={"maximumHeldoutDepthPixels":total}
        for key in ("maximumDepthErrorMetres","minimumComparableFraction","minimumAgreementFraction","maximumMismatchFraction"):
            value=finite(verification.get(key))
            if value<0 or (key!="maximumMismatchFraction" and value==0) or (key.endswith("Fraction") and value>1):
                fail("invalid_character_hull","The heldout proof needs finite calibrated metric and coverage bounds")
            check[key]=value
        limit["heldoutSurfaceVerification"]=check
        policy["originalDepth"]=limit
    if source.get("appearance") is not None:
        appearance=source["appearance"]
        if not isinstance(appearance,dict) or appearance.get("schema")!="asterion.character-depth-diffuse-policy/1":
            fail("invalid_character_hull","Depth-registered Character appearance requires a scoped native policy")
        limits={"maximumSamples":3,"minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1}
        color={}
        for key,minimum in limits.items():
            value=appearance.get(key)
            if type(value) is not int or value<minimum:
                fail("invalid_character_hull","Depth-diffuse inference requires a finite sample allowance and independent support")
            color[key]=value
        if (color["maximumSamples"]>policy["maximumEvidencePixels"] or
            color["minimumPixelsPerFacePerView"]>color["maximumSamples"] or
            color["minimumFitViews"]+color["minimumHeldoutViews"]>policy["maximumViews"]):
            fail("invalid_character_hull","Depth-diffuse requirements exceed admitted visible capture scope")
        for key in ("maximumRegistrationErrorMetres","maximumDepthIntervalMetres","maximumFitChannelError",
                    "maximumHeldoutChannelError","maximumCalibratedChannelUncertainty"):
            color[key]=finite(appearance.get(key))
            if color[key]<=0 or key.endswith(("ChannelError","Uncertainty")) and color[key]>1:
                fail("invalid_character_hull","Depth-diffuse inference needs finite calibrated depth and RGB tolerances")
        if color["maximumCalibratedChannelUncertainty"]>min(color["maximumFitChannelError"],color["maximumHeldoutChannelError"]):
            fail("invalid_character_hull","Diffuse certification cannot exceed the admitted channel calibration uncertainty")
        if appearance.get("semanticRegions") is not None:
            semantic=appearance["semanticRegions"]
            if not isinstance(semantic,dict) or semantic.get("schema")!="asterion.character-depth-semantic-region-policy/1":
                fail("invalid_character_hull","Semantic inference requires an exact owner-enrolled visible feature layer")
            form=character.get("identity",{}).get("canonicalForm")
            if not isinstance(form,str) or not 0<len(form)<=256:
                fail("invalid_character_hull","Semantic evidence is scoped to the exact native Character form")
            features=character.get("features",{})
            known={}
            for identity,row in features.items():
                for label in (identity,row.get("canonicalLabel")):
                    if isinstance(label,str) and 0<len(label)<=256:
                        known.setdefault(label,set()).add(identity)
            layers=semantic.get("layers")
            if not isinstance(layers,dict) or not layers:
                fail("invalid_character_hull","Semantic inference must select existing Character feature layers explicitly")
            result={"characterForm":form,"layers":{}}
            for layer,scope in layers.items():
                if not isinstance(layer,str) or not 0<len(layer)<=256 or not isinstance(scope,dict) or scope.get("scope")!="exclusive-visible-surface":
                    fail("invalid_character_hull","Choose exact mutually exclusive feature scope for each observed surface layer")
                chosen=scope.get("features")
                if not isinstance(chosen,list) or not chosen or any(not isinstance(value,str) or len(known.get(value,()))!=1 for value in chosen):
                    fail("invalid_character_hull","Semantic regions may not introduce unknown or ambiguous Character features")
                allowed={next(iter(known[value])) for value in chosen}
                if len(allowed)!=len(chosen):
                    fail("invalid_character_hull","Distinct semantic features must not be repeated through alternate names")
                result["layers"][layer]={"features":{label:next(iter(ids)) for label,ids in known.items()
                    if len(ids)==1 and next(iter(ids)) in allowed}}
            for key,minimum in {"minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1}.items():
                value=semantic.get(key)
                if type(value) is not int or value<minimum:
                    fail("invalid_character_hull","Retain actual multi-corner and work-disjoint semantic evidence")
                result[key]=value
            if (result["minimumPixelsPerFacePerView"]>color["maximumSamples"] or
                result["minimumFitViews"]+result["minimumHeldoutViews"]>policy["maximumViews"]):
                fail("invalid_character_hull","Semantic support requirements exceed enrolled capture scope")
            confidence=finite(semantic.get("minimumRegisteredConfidence"))
            if not 0<confidence<=1:
                fail("invalid_character_hull","The registered semantic observation threshold must be within its confidence domain")
            result["minimumRegisteredConfidence"]=confidence
            complementary=semantic.get("allowComplementaryIndependentCoverage", False)
            if type(complementary) is not bool:
                fail("invalid_character_hull","Complementary semantic view coverage needs an explicit boolean authority")
            if complementary:
                result["allowComplementaryIndependentCoverage"]=True
            anchor_support=semantic.get("corroborateLocalizedFeatureAnchors",False)
            if type(anchor_support) is not bool:
                fail("invalid_character_hull","Localized semantic anchors require explicit independent-view authority")
            if anchor_support:
                result["corroborateLocalizedFeatureAnchors"]=True
            color["semanticRegions"]=result
        if appearance.get("reflectance") is not None:
            measured=appearance["reflectance"]
            schema="asterion.character-controlled-reflectance-policy/1"
            if not isinstance(measured,dict) or measured.get("schema")!=schema or "semanticRegions" not in color:
                fail("invalid_character_hull","A regional reflectance fit needs independent controlled-light and registered semantic policies")
            alternatives=measured.get("exponents")
            if (not isinstance(alternatives,list) or not 2<=len(alternatives)<=16
                    or any(type(v) is not int or not 1<=v<=128 for v in alternatives) or alternatives!=sorted(set(alternatives))):
                fail("invalid_character_hull","Retain multiple explicitly bounded ordered material lobe alternatives")
            reflectance={"schema":schema,"exponents":alternatives}
            spectral=measured.get("allowCalibratedSpectralLobe",False)
            if type(spectral) is not bool:
                fail("invalid_character_hull","Controlled spectral reflectance needs explicit signed authority")
            if spectral:
                reflectance["allowCalibratedSpectralLobe"]=True
            oriented=measured.get("orientedLobeAlternatives")
            if oriented is not None:
                if not isinstance(oriented,list) or not 1<=len(oriented)<=12:
                    fail("invalid_character_hull","Retain a bounded set of authorized oriented reflectance rivals")
                distinct=set()
                for lobe in oriented:
                    if (not isinstance(lobe,dict) or set(lobe)!={"worldAxis","attenuation"}
                        or type(lobe["worldAxis"]) is not int or lobe["worldAxis"] not in range(3)
                        or not isinstance(lobe["attenuation"],list) or len(lobe["attenuation"])!=2
                        or any(type(v) is not int or not 0<=v<=128 for v in lobe["attenuation"])
                        or lobe["attenuation"][0]==lobe["attenuation"][1]):
                        fail("invalid_character_hull","An oriented lobe needs an original world-axis reference and distinct tangent attenuations")
                    distinct.add((lobe["worldAxis"],*lobe["attenuation"]))
                if len(distinct)!=len(oriented):
                    fail("invalid_character_hull","Oriented reflectance rivals must be distinct")
                reflectance["orientedLobeAlternatives"]=oriented
            for key,minimum,maximum in (("maximumRegionFaces",2,policy["maximumFaces"]),
                    ("minimumPixelsPerFacePerView",3,color["maximumSamples"]),
                    ("minimumFitViews",3,policy["maximumViews"]-1),("minimumHeldoutViews",1,policy["maximumViews"]-3)):
                value=measured.get(key)
                if type(value) is not int or not minimum<=value<=maximum:
                    fail("invalid_character_hull","Reflectance scope and independent visibility support must be bounded")
                reflectance[key]=value
            if reflectance["minimumFitViews"]+reflectance["minimumHeldoutViews"]>policy["maximumViews"]:
                fail("invalid_character_hull","Reflectance partitions exceed the source capture grant")
            for key in ("maximumFitChannelError","maximumHeldoutChannelError","maximumCalibratedChannelUncertainty",
                    "maximumCameraCenterResidualMetres","minimumRelativeDesignRank","minimumSupportedSpecularStrength","minimumFitRmsSeparation"):
                value=finite(measured.get(key))
                if not 0<value<1:
                    fail("invalid_character_hull","Reflectance calibration and finite identifiability bounds are required",field=key)
                reflectance[key]=value
            if reflectance["maximumCalibratedChannelUncertainty"]>=min(reflectance["maximumFitChannelError"],reflectance["maximumHeldoutChannelError"]):
                fail("invalid_character_hull","Independent reflectance bounds must exceed the uncertainty budget")
            if measured.get("view") is not None:
                view=measured["view"]
                maximum_view_faces=view.get("maximumViewFaces") if isinstance(view,dict) else None
                if type(maximum_view_faces) is not int or not 1<=maximum_view_faces<=reflectance["maximumRegionFaces"]:
                    fail("invalid_character_hull","Native directional-material viewing needs an exact fitted-face resource grant")
                reflectance["view"]={"maximumViewFaces":maximum_view_faces}
                if oriented is not None:
                    reflectance["view"]["orientedLobeAlternatives"]=oriented
            color["reflectance"]=reflectance
        if appearance.get("texture") is not None:
            texture=appearance["texture"]
            if not isinstance(texture,dict) or texture.get("schema")!="asterion.character-depth-diffuse-texture-policy/1":
                fail("invalid_character_hull","A texture field requires its owned calibrated first-hit fitting profile")
            settings={}
            for key,minimum in {"degree":1,"maximumControlPoints":3,"maximumSamples":3,"maximumQueries":1,
                    "minimumFitViews":2,"minimumHeldoutViews":1,"minimumPixelsPerFacePerView":3}.items():
                value=texture.get(key)
                if type(value) is not int or value<minimum or value>2**63-1:
                    fail("invalid_character_hull","The chart degree, area support, and resident texture grants must be explicitly bounded")
                settings[key]=value
            degree=settings["degree"]
            controls=(degree+1)*(degree+2)//2
            if (controls>min(settings["maximumControlPoints"],settings["maximumSamples"]) or
                settings["maximumSamples"]>color["maximumSamples"] or
                settings["minimumPixelsPerFacePerView"]>settings["maximumSamples"] or
                settings["minimumFitViews"]+settings["minimumHeldoutViews"]>policy["maximumViews"]):
                fail("invalid_character_hull","Texture controls or independent support exceed the actual capture grant")
            for key in ("minimumRelativePivot","maximumFitChannelError","maximumHeldoutChannelError"):
                value=finite(texture.get(key))
                if not 0<value<=1 or key=="minimumRelativePivot" and value==1:
                    fail("invalid_character_hull","Texture rank and calibrated fit errors must be positive and bounded")
                settings[key]=value
            if color["maximumCalibratedChannelUncertainty"]>min(settings["maximumFitChannelError"],settings["maximumHeldoutChannelError"]):
                fail("invalid_character_hull","A calibrated texture check cannot be more certain than its admitted color measurements")
            if texture.get("completion") is not None:
                continuation=texture["completion"]
                if ("semanticRegions" not in color or not isinstance(continuation,dict) or
                    continuation.get("schema")!="asterion.character-depth-diffuse-texture-continuation-policy/1"):
                    fail("invalid_character_hull","Inferred chart completion must use an enrolled semantic material scope")
                fit={}
                for key in ("maximumInferredFaces","maximumControlNodes","maximumIterations","minimumFittedBoundaryEdges"):
                    value=continuation.get(key)
                    if type(value) is not int or not 0<value<=2**63-1:
                        fail("invalid_character_hull","Connected hidden-chart inference requires explicit graph and solver bounds")
                    fit[key]=value
                if fit["maximumInferredFaces"]>policy["maximumFaces"] or fit["maximumControlNodes"]<controls:
                    fail("invalid_character_hull","Continuation needs an actual admitted surface and its full per-chart control domain")
                for key in ("maximumHarmonicResidual","maximumBoundaryChannelDifference"):
                    value=finite(continuation.get(key))
                    if not 0<value<=1:
                        fail("invalid_character_hull","Boundary and independent harmonic checks require normalized tolerances")
                    fit[key]=value
                settings["completion"]=fit
            if texture.get("preview") is not None:
                preview=texture["preview"]
                if not isinstance(preview,dict) or preview.get("schema")!="asterion.character-depth-diffuse-texture-preview-policy/1":
                    fail("invalid_character_hull","A native texture preview needs an owned view and retained output budget")
                admitted={}
                for key in ("maximumSubdivisions","maximumTriangles","maximumVertices"):
                    value=preview.get(key)
                    if type(value) is not int or not 0<value<=2**63-1:
                        fail("invalid_character_hull","Native texture subdivision and output geometry must have explicit limits")
                    admitted[key]=value
                for key in ("maximumLinearColorError","maximumCoordinateErrorMetres"):
                    value=finite(preview.get(key))
                    if value<=0 or key=="maximumLinearColorError" and value>1:
                        fail("invalid_character_hull","The native texture preview needs positive linear color and metric precision bounds")
                    admitted[key]=value
                settings["preview"]=admitted
            color["texture"]=settings
        policy["appearance"]=color
    maximum=source.get("maximumComponents",1)
    if type(maximum) is not int or maximum<=0:
        fail("invalid_character_hull","The simultaneous envelope count needs an owned positive bound")
    policy["maximumComponents"]=maximum
    if maximum>1:
        combined=source.get("maximumCombinedCells")
        if type(combined) is not int or combined<=0 or combined>policy["maximumCells"]*maximum:
            fail("invalid_character_hull","Simultaneous Character reconstruction needs an aggregate cell bound")
        policy["maximumCombinedCells"]=combined
    return policy,witnesses,originals,depth_originals


def creator_genesis_semantic_observation(raw, scope, hidden_enrollment, authorized, occupied, register):
    if raw is None:
        return C(None),{}
    code="unscoped_creator_genesis_semantics"
    if (not isinstance(raw,dict) or set(raw)!={"hullPolicy","featureVocabulary","layer","witnesses","originalRgb"}
            or not isinstance(hidden_enrollment,dict) or not isinstance(raw["hullPolicy"],dict)):
        fail(code,"Enroll calibrated semantic originals separately from the hidden editable Character attachment")
    source=raw["hullPolicy"]
    fields={"schema","witnesses","maximumViews","maximumEvidencePixels","maximumRunsPerView","maximumCells","maximumVertices","maximumFaces",
        "minimumDepth","projectionMarginPixels","minimumRaySeparationSine","minimumHeldoutCoverage","maximumHeldoutOverfill",
        "minimumFreeSpaceSeparationMetres","originalDepth","appearance"}
    if (not fields<=set(source) or set(source)-fields-{"originalMasks"} or not isinstance(source["appearance"],dict)
            or set(source["appearance"])&{"texture","reflectance"}):
        fail(code,"Only calibrated source semantic and mask/depth observations may enter this route; no rendering, new fit or material authority")
    features=raw["featureVocabulary"]
    if (not isinstance(features,dict) or not features or any(not isinstance(key,str) or not 1<=len(key)<=256
            or not isinstance(row,dict) or set(row)!={"canonicalLabel"} or not isinstance(row["canonicalLabel"],str)
            or not 1<=len(row["canonicalLabel"])<=256 for key,row in features.items())):
        fail(code,"Enroll a bounded feature vocabulary, not caller-assigned canonical Character records")
    policy,witnesses,masks,depth=_prepare_silhouette_hull(source,
        {"identity":{"canonicalForm":scope["canonicalForm"]},"features":features},authorized)
    layer,rows=raw["layer"],raw["witnesses"]
    semantic=policy.get("appearance",{}).get("semanticRegions",{})
    if (not isinstance(layer,str) or layer not in semantic.get("layers",{}) or semantic.get("corroborateLocalizedFeatureAnchors") is not True
            or not isinstance(rows,list) or not 3<=len(rows)<=policy["maximumViews"] or len(depth)!=len(rows)
            or any(not isinstance(row,dict) or set(row)!={"evidence","partition"} or not isinstance(row["evidence"],str)
                or row["evidence"] not in witnesses or row["partition"] not in ("fit","heldout") for row in rows)
            or len({row["evidence"] for row in rows})!=len(rows) or {row["evidence"] for row in rows}!=set(witnesses)
            or sum(row["partition"]=="fit" for row in rows)<semantic["minimumFitViews"]
            or sum(row["partition"]=="heldout" for row in rows)<semantic["minimumHeldoutViews"]):
        fail(code,"The actual independently held fit/check semantic roster must cover a single enrolled native layer with localized anchors")
    rgb=raw["originalRgb"]
    if (not isinstance(rgb,dict) or set(rgb)!={"maximumAggregateEncodedBytes","assets"}
            or type(rgb["maximumAggregateEncodedBytes"]) is not int or not 1<=rgb["maximumAggregateEncodedBytes"]<=128<<20
            or not isinstance(rgb["assets"],dict) or set(rgb["assets"])!=set(witnesses)):
        fail(code,"Exactly one independently pinned bounded raw RGB original per signed registered semantic view is required")
    rgb_pins={};total=0
    for root,entry in rgb["assets"].items():
        required=("namespace","revision","object","sha256")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(entry,dict) or any(not isinstance(entry.get(k),str) or not entry[k] for k in required)
                or entry["revision"]=="self" or not entry["object"].startswith(entry["namespace"]+":")
                or not isinstance(entry.get("originalRoot"),str) or entry["originalRoot"] not in authorized
                or len(entry["sha256"])!=64 or any(ch not in "0123456789abcdef" for ch in entry["sha256"])
                or type(entry.get("encodedBytes")) is not int or not 1<=entry["encodedBytes"]<=rgb["maximumAggregateEncodedBytes"]):
            fail(code,"Each registered source requires an exact separate raw RGB authority and byte extent")
        total+=entry["encodedBytes"]
        rgb_pins[root]={k:entry[k] for k in required+optional+("originalRoot","encodedBytes") if entry.get(k) is not None}
    if total>rgb["maximumAggregateEncodedBytes"]:
        fail(code,"Admit all actual semantic RGB source bytes before original reads")
    enrollment=[(handle,root,None) for root,handle in witnesses.items()]
    enrollment.extend((handle,root,handle["sha256"]) for bank in (masks,depth) for root,handle in bank.items())
    enrollment.extend((handle,handle["originalRoot"],handle["sha256"]) for handle in rgb_pins.values())
    for handle,root,sha in enrollment:
        key=tuple(handle[k] for k in ("namespace","revision","object"))
        if key in occupied or root in occupied or (sha is not None and sha in occupied):
            fail(code,"Semantic witness, original RGB, depth and mask must be distinct from all existing native acquisition evidence")
        occupied.update((key,root))
        if sha is not None:
            occupied.add(sha)
        register(handle,sha)
    policy["editableSemanticSurface"]={"captureComponent":scope["component"],"witnesses":rows,"creatorGenesis":True}
    hidden=V("hiddenBodyAttachment")
    measured=V("measuredBody")
    editable=G(hidden,"/completion/diagnostics/independentBodyCompletionCandidate/editableBody")
    native=Merge(editable,R(inferenceAndEvidence=G(editable,"/faceEvidence"),
        source=R(editableBodyDigest=G(editable,"/editableDigest"),measuredCompositionDigest=G(measured,"/bodyCompositionDigest"),
            originalGeometrySourcePatches=G(editable,"/originalGeometrySourcePatches"))))
    ancestors=R(measuredCapturePins=G(measured,"/body/originalCapturePins"),
        hiddenCaptures=G(hidden,"/completion/diagnostics/retainedCompletionScope/sourceCaptureAuthority"))
    program=hull_program(policy,witnesses,originals=masks,depth_originals=depth,
        creator_semantic={"candidate":native,"layer":layer,"rgb":rgb_pins,"ancestors":ancestors})
    report=V("genesisSemanticReport")
    return T(Q("eq",G(hidden,"/state"),C("editable-hidden-body-attachment-unaccepted")),L([
        ("genesisSemanticReport",program["body"]),
    ],R(schema=C("asterion.creator-character-editable-semantic-observation/1"),
        state=T(Q("eq",G(report,"/state"),C("registered-reconstructed-character-feature-correspondence")),
            C("original-bound-editable-semantics-unaccepted"),C("unresolved-editable-semantic-observation")),
        editableBodyDigest=G(editable,"/editableDigest"),report=report,canonicalMutation=C(False),
        retainedCanonicalSemantics=C(False),empiricalAcceptance=C(False))),
        R(schema=C("asterion.creator-character-editable-semantic-observation/1"),state=C("unresolved-no-editable-body"),
            editableBodyDigest=C(None),report=C(None),canonicalMutation=C(False),
            retainedCanonicalSemantics=C(False),empiricalAcceptance=C(False))),program["functions"]


def install_silhouette_hull(assembly, character, authorized):
    source=character.get("nativeSilhouetteHull")
    if source is None:
        return
    policy,witnesses,originals,depth_originals=_prepare_silhouette_hull(source,character,authorized)
    if policy["maximumComponents"]>1:
        assembly.program("character.surface.infer-silhouette-components",hull_program(policy,witnesses,originals=originals,depth_originals=depth_originals,population=True),
            ordinary_contract("character","surface-infer-silhouette-components",["request"],["state","components","comparison","canonicalMutation"]))
    study_binding=prepare_study_binding(source.get("studyBinding"),character,witnesses,authorized)
    if study_binding is not None and "semanticRegions" not in policy.get("appearance",{}):
        fail("invalid_character_study_binding","Independent study links need an actual enrolled world-surface semantic observation")
    if (study_binding is not None and any(item["requireLocalizedAnchor"] for item in study_binding["bindings"].values())
            and not policy.get("appearance",{}).get("semanticRegions",{}).get("corroborateLocalizedFeatureAnchors",False)):
        fail("invalid_character_study_binding","A localized native study binding needs the actual independently corroborated world anchor policy")
    membership,pairs,rig_sources,appearance_sources=prepare_membership(source.get("bodyEquipmentMembership"),character,set(authorized),set(witnesses),
        {**originals,**depth_originals})
    if membership is not None:
        policy["bodyEquipmentMembership"]=membership
    install_retained_mixed_subregions(assembly,source.get("retainedMixedSubregions"),membership,authorized)
    install_retained_mixed_subregions(assembly,source.get("retainedMeasuredBodyAttachments"),membership,authorized,body_attachment=True)
    install_retained_semantic_studies(assembly,source.get("retainedSemanticSurfaceStudies"),
        policy.get("appearance",{}).get("semanticRegions"),policy["maximumFaces"],authorized)
    install_retained_matched_body(assembly,source.get("retainedMatchedRigAppearanceBody"),membership,authorized)
    enrolled_view=policy.get("appearance",{}).get("reflectance",{}).get("view")
    install_retained_reflectance_view(assembly,source.get("retainedReflectanceView"),
        {**enrolled_view,"maximumShellFaces":policy["maximumFaces"]} if enrolled_view is not None else None,authorized)
    assembly.program("character.surface.infer-silhouette-hull",hull_program(policy,witnesses,originals=originals,depth_originals=depth_originals,
        study_binding=study_binding,membership_pairs=pairs,membership_rig=rig_sources,membership_appearance=appearance_sources,namespace=assembly.namespace),
        ordinary_contract("character","surface-infer-silhouette-hull",["request"],["state","representation","diagnostics","canonicalMutation"]))
    reconstruction_semantics=source.get("editableSemanticSurface")
    if reconstruction_semantics is not None:
        operation="character.surface.read-editable-reconstruction"
        semantic=policy.get("appearance",{}).get("semanticRegions",{})
        if (not assembly.has_operation(operation) or not semantic.get("corroborateLocalizedFeatureAnchors")
                or "originalDepth" not in policy or not isinstance(reconstruction_semantics,dict)
                or reconstruction_semantics.get("schema")!="asterion.character-editable-semantic-capture-policy/1"
                or not isinstance(reconstruction_semantics.get("captureComponent"),str)
                or not 1<=len(reconstruction_semantics["captureComponent"])<=256):
            fail("unscoped_character_hull","Automatic semantic correspondence needs an exact reconstructed body and calibrated original registered semantic views")
        rows=reconstruction_semantics.get("witnesses")
        if (not isinstance(rows,list) or not semantic["minimumFitViews"]+semantic["minimumHeldoutViews"]<=len(rows)<=policy["maximumViews"]
                or any(not isinstance(row,dict) or set(row)!={"evidence","partition"}
                       or not isinstance(row["evidence"],str) or row["evidence"] not in witnesses
                       or row["partition"] not in ("fit","heldout") for row in rows)
                or len({row["evidence"] for row in rows})!=len(rows)
                or sum(row["partition"]=="fit" for row in rows)<semantic["minimumFitViews"]
                or sum(row["partition"]=="heldout" for row in rows)<semantic["minimumHeldoutViews"]):
            fail("unscoped_character_hull","Bind one predefined disjoint fit and held-out semantic original cohort, not manual face correspondences")
        paired=prepare_reconstructed_study_views(reconstruction_semantics.get("independentStudyViews"),character,rows,authorized,assembly.namespace)
        recovery=reconstruction_semantics.get("measuredNeighborhoodRecovery")
        if recovery is not None:
            fields={"schema","maximumMeasuredPathMetres","minimumSharedFaceNormalCosine","minimumWithheldRaySeparationSine",
                "maximumFacesPerNeighborhood","maximumRecoveredFaces","minimumMeasuredDepthPixelsPerView","minimumWithheldTypedPixelsPerView"}
            if (not isinstance(recovery,dict) or set(recovery)!=fields
                    or recovery["schema"]!="asterion.character-measured-semantic-neighborhood/1"):
                fail("unscoped_character_hull","Unmarked semantic neighborhoods require separate enrolled exact observed-surface recovery")
            if (not 0<finite(recovery["maximumMeasuredPathMetres"])<=4
                    or not 0<finite(recovery["minimumSharedFaceNormalCosine"])<=1
                    or not 0<finite(recovery["minimumWithheldRaySeparationSine"])<1):
                fail("unscoped_character_hull","Use signed metric neighborhood, orientation, and independent camera separation limits")
            for key,low,cap in (("maximumFacesPerNeighborhood",1,min(policy["maximumFaces"],4096)),
                                ("maximumRecoveredFaces",1,min(policy["maximumFaces"],65536)),
                                ("minimumMeasuredDepthPixelsPerView",3,policy["appearance"]["maximumSamples"]),
                                ("minimumWithheldTypedPixelsPerView",1,policy["appearance"]["maximumSamples"])):
                if type(recovery[key]) is not int or not low<=recovery[key]<=cap:
                    fail("unscoped_character_hull","Require bounded native ray, neighborhood, and original typed sample limits",field=key)
            if recovery["minimumWithheldTypedPixelsPerView"]>recovery["minimumMeasuredDepthPixelsPerView"]:
                fail("unscoped_character_hull","Sparse held-out type requirement exceeds the registered measured evidence aperture")
        scoped={**policy,"editableSemanticSurface":{"captureComponent":reconstruction_semantics["captureComponent"],"witnesses":rows,
            **({"independentStudyViews":paired} if paired is not None else {}),
            **({"measuredNeighborhoodRecovery":recovery} if recovery is not None else {})}}
        outputs=["state","scope","source","regions","faceBindings","sourceObservations","receiverTrainingRequired","canonicalMutation"]
        targets=[];publications=list(rows)
        if paired is not None:
            outputs.append("studyViewCorrespondences")
            targets=sorted({side["studySource"]["object"] for pair in paired["pairs"].values() for role,side in pair.items()
                if role in ("fit","heldout")})
            if any(target not in assembly.records["objects"] for target in targets):
                fail("unscoped_reconstructed_study_view","Independent study targets must also exist in the new editable K01")
            registrations=sorted({pin["evidenceRoot"] for binding in paired["binding"]["bindings"].values()
                for pin in binding["registrationWitnesses"].values()})
            publications.extend({"evidence":root,"partition":"study-registration"} for root in registrations)
        assembly.program("character.surface.correspond-reconstructed-features",
            hull_program(scoped,witnesses,originals=originals,depth_originals=depth_originals,namespace=assembly.namespace,
                editable_semantic_operation=assembly.operation(operation)),
            ordinary_contract("character","surface-correspond-reconstructed-features",["request"],outputs),dependencies=targets)
        from .knowledge_character_semantic_publication import install_publication
        install_publication(assembly,semantic["layers"],publications)
    attach=source.get("appearanceOnRetainedMetricSurface",False)
    if type(attach) is not bool:
        fail("invalid_character_hull","Choose typed retained metric appearance authority")
    if attach:
        name="character.surface.read-metric-solid"
        if not assembly.has_operation(name) or "appearance" not in policy or "originalDepth" not in policy:
            fail("unscoped_character_hull","Metric appearance needs an enrolled retained solid and registered original material captures")
        preview_ops=None
        if "preview" in policy["appearance"].get("texture",{}):
            encode="character.surface.encode-metric-texture-preview"
            decode="character.surface.decode-metric-texture-preview"
            assembly.program(encode,{"schema":"asterion.codec/1","format":"glb","input":"media"},
                ordinary_contract("character","encode-metric-texture-preview",["media"],["bytes","mime","sha256","format"]))
            assembly.program(decode,{"schema":"asterion.codec/1","format":"glb"},
                ordinary_contract("character","decode-metric-texture-preview",["bytes"],
                    ["parts","nodes","skins","animations","images","document","nativeBytes","sourceSha256"]),kernel="media.decode")
            preview_ops=(assembly.operation(encode),assembly.operation(decode))
        assembly.program("character.surface.observe-metric-appearance",hull_program(policy,witnesses,
            originals=originals,depth_originals=depth_originals,namespace=assembly.namespace,
            metric_appearance_operation=assembly.operation(name),metric_preview_ops=preview_ops),
            ordinary_contract("character","surface-observe-metric-appearance",["request"],
                ["state","scope","geometrySource","registeredFirstHitDepth","appearance","texturePreview","previewGlb",
                    "evidenceRoots","geometryMutated","canonicalMutation","empiricalAcceptance"]))
