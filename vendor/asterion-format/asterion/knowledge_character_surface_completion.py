"""Install an independently sourced, explicitly inferred K01 patch operation."""
from .knowledge_providers import (A, At, Both, C, Call, Filter, G, I, L, Len, List, Map, Merge, Program, Q, R, Require, T, V, Z,
    fail, finite, ordinary_contract)
from .knowledge_character_hidden_texture import hidden_texture_functions, prepare_hidden_texture
from .knowledge_character_body_appearance import (prepare_attached_body_appearance, attached_body_appearance_functions,
    prepare_direct_body_appearance, editable_rest_appearance_functions)
from .owned.character_scene_cooperation import character_diffuse_view_contract, character_scene_contract
from .owned.production_native import resource_functions, scoped_request
from .owned.resolver_native import const, get


def completion_program(policy, witnesses, occlusion_capture=None, texture_captures=None, shape_prior=None, body_attachment=None, attached_pose=None, registration_collar=None, combined_rig=None, prior_completions=None, attached_material=None, editable_rest=None, *, creator_body=None, creator_request=None):
    functions = resource_functions() if occlusion_capture is not None else {}
    define = lambda name, args, body: functions.update({"completion."+name: {"parameters":args,"body":body}})
    root, request, vertex, source, row = map(V, ("root","request","vertex","source","row"))
    define("load",["root"],L([
        ("handle",At(C(witnesses),root)),
        ("found",{"op":"native.query","request":scoped_request(V("handle"),operation=const("get"),kind=const("objects"),
            id=get(V("handle"),"/object"),pointer=const("/payload"))}),
    ],G(At(Require(Both(G(V("found"),"/complete"),Q("eq",Len(G(V("found"),"/records")),C(1))),
        G(V("found"),"/records"),"exact-authorized-K01-metric-witness-record"),C(0)),"/value")))
    strict_scope=C(policy.get("occludedViewVerification"))
    role=T(Q("eq",G(vertex,"/visibility"),C("revealed")),C("revealed-counterpart"),
        T(Q("eq",G(vertex,"/visibility"),C("check")),C("independent-check"),C("boundary")))
    counterpart_media=G(source,"/sourceMediaSha256",C(None))
    signed_chart=G(row,"/chart",C(None))
    offered_chart=G(vertex,"/chart",C(None))
    define("validate",["vertex","source","request"],L([
        ("sourceScope",Require(Both(Q("eq",G(source,"/schema"),C("asterion.character-metric-observations/1")),
            Q("eq",G(source,"/evidenceRoot"),G(vertex,"/evidence")),Q("eq",G(source,"/frame"),G(request,"/frame")),
            Q("eq",G(source,"/units"),C("m")),Q("eq",G(source,"/units"),G(request,"/units")),
            Q("in",G(source,"/epistemic"),C(["measured-metric","triangulated-from-pinned-observations"])),
            Q("gt",Len(G(source,"/sourceWork")),C(0)),Q("gt",Len(G(source,"/captureLineage")),C(0)),
            Q("gt",Len(G(source,"/acquisitionRevision")),C(0)),
            T(Q("eq",strict_scope,C(None)),Q("ne",G(vertex,"/visibility"),C("revealed")),
                Both(Q("eq",G(source,"/characterForm",C(None)),G(strict_scope,"/characterForm")),
                    Q("eq",G(source,"/component",C(None)),G(strict_scope,"/component")),
                    Q("eq",G(request,"/component",C(None)),G(strict_scope,"/component")),
                    Q("eq",G(source,"/registeredStateSha256",C(None)),G(strict_scope,"/registeredStateSha256")),
                    Q("eq",G(source,"/measurementRole",C(None)),role),Q("ne",counterpart_media,C(None))))),
            C(True),"actual-scoped-metric-witness-frame-and-capture-lineage")),
        ("row",At(G(source,"/observations"),G(vertex,"/id"))),
        ("same",Require(Both(Q("eq",G(row,"/vertex"),G(vertex,"/id")),Q("eq",G(row,"/visibility"),C("observed")),
            Q("eq",Len(G(row,"/position")),C(3)),T(Q("eq",G(vertex,"/position",C(None)),C(None)),C(True),
                Q("eq",G(vertex,"/position"),G(row,"/position")))),C(True),"caller-position-is-not-the-actual-authorized-metric-observation")),
        # Select already observed chart members by ID. An old world-only record
        # can still be placed in an explicitly authored chart; an actual
        # signed chart may not be replaced by a caller's parameterization.
        ("chart",T(Q("eq",signed_chart,C(None)),offered_chart,
            Require(Both(Q("eq",Len(signed_chart),C(2)),
                T(Q("eq",offered_chart,C(None)),C(True),Q("eq",offered_chart,signed_chart))),
                signed_chart,"caller-chart-is-not-the-actual-authorized-metric-chart"))),
    ],Merge(vertex,R(position=G(row,"/position"),chart=V("chart"),sourceWork=G(source,"/sourceWork"),captureLineage=G(source,"/captureLineage"),
        sourceMediaSha256=counterpart_media,measurementRole=G(source,"/measurementRole",C(None)),
        observationCharacterForm=G(source,"/characterForm",C(None)),observationComponent=G(source,"/component",C(None)),
        observationRegisteredState=G(source,"/registeredStateSha256",C(None)),observationFrame=G(source,"/frame"),
        observationRevision=G(source,"/acquisitionRevision"),observationState=G(source,"/epistemic"),
        appearance=T(Q("eq",G(request,"/inferAppearance",C(False)),C(True)),G(row,"/calibratedAppearance",C(None)),C(None)),
        **({"sourceGroup":G(source,"/sourceGroup",C(None))} if creator_body is not None else {})))))
    define("bind",["vertex","request"],T(Q("eq",G(vertex,"/visibility"),C("occluded")),vertex,
        Call("completion.validate",vertex,Call("completion.load",G(vertex,"/evidence")),request)))
    sample, mesh = V("sample"), V("mesh")
    weights=G(sample,"/barycentric")
    sum_=lambda values: G({"op":"numeric.sum","values":values},"/value")
    face=G(sample,"/face")
    mode=G(mesh,"/appearance",C(None))
    unit_weights=Filter(weights,Both(Q("ge",V("item"),C(0.)),Q("le",V("item"),C(1.))))
    valid=Both(Q("ge",face,C(0)),Q("lt",face,Len(G(mesh,"/faces"))),
        Q("eq",Z("rem",face,C(1)),C(0)),Q("eq",Len(weights),C(3)),Q("eq",Len(unit_weights),C(3)),
        Q("le",A("abs",A("sub",sum_(weights),C(1.))),C(1e-12)))
    vertex_color=At(G(mode,"/valuePerVertex"),At(V("vertices"),V("corner")))
    channel=sum_(Map(C([0,1,2]),A("mul",At(weights,V("corner")),At(vertex_color,V("channel"))),"corner"))
    define("sample-appearance",["mesh","sample"],L([
        ("limit",Require(valid,C(True),"actual-admitted-surface-face-and-barycentric-sample")),
        ("vertices",At(G(mesh,"/faces"),face)),
    ],T(Q("eq",mode,C(None)),R(face=face,state=C("appearance-unresolved"),rgb=C(None)),
        R(face=face,state=C("inferred-surface-diffuse"),colorSpace=G(mode,"/colorSpace"),
            rgb=Map(C([0,1,2]),channel,"channel")))))
    verified_occluder=C(None)
    if occlusion_capture is not None:
        view_handle=C(occlusion_capture["witness"])
        pinned=C(occlusion_capture["depth"])
        expected=C(occlusion_capture["encodedBytes"])
        expected_sha=C(occlusion_capture["sha256"])
        target=V("targetView")
        verified_occluder=L([
            ("lookup",{"op":"native.query","request":scoped_request(view_handle,operation=const("get"),kind=const("objects"),
                id=get(view_handle,"/object"),pointer=const("/payload"))}),
            ("targetView",G(At(Require(Both(G(V("lookup"),"/complete"),Q("eq",Len(G(V("lookup"),"/records")),C(1))),
                G(V("lookup"),"/records"),"exact-independent-target-Character-occluder"),C(0)),"/value")),
            ("scope",Require(Both(Q("eq",G(target,"/schema",C(None)),C("asterion.character-hidden-patch-target-occluder/1")),
                Q("eq",G(target,"/evidenceRoot",C(None)),G(strict_scope,"/evidenceRoot")),
                Q("eq",G(target,"/frame",C(None)),G(request,"/frame")),Q("eq",G(target,"/component",C(None)),G(request,"/component")),
                Q("eq",G(target,"/characterForm",C(None)),G(strict_scope,"/characterForm")),
                Q("eq",G(target,"/registeredStateSha256",C(None)),G(strict_scope,"/registeredStateSha256")),
                Q("eq",G(target,"/nativeDepth/sourceRoot",C(None)),G(strict_scope,"/originalDepthRoot")),
                Q("eq",G(target,"/nativeDepth/sha256",C(None)),expected_sha),
                Q("eq",G(target,"/nativeDepth/encodedBytes",C(None)),expected),
                Q("eq",G(target,"/nativeDepthInput",C(None)),C(None)),Q("eq",G(target,"/frontDepth",C(None)),C(None))),
                C(True),"exact-signed-observed-foreground-not-caller-supplied-depth")),
            ("preflight",G({"op":"native.query","request":scoped_request(pinned,operation=const("resourceInfo"),
                id=get(pinned,"/object"))},"/info")),
            ("extent",Require(Both(Q("eq",G(V("preflight"),"/size"),expected),Q("eq",G(V("preflight"),"/sha256"),expected_sha)),
                C(True),"admitted-exact-original-foreground-raster-before-read")),
            ("media",Call("read_animation_original",pinned)),
            ("verifiedDepth",Require(Both(Q("eq",G(V("media"),"/resourcePin/sha256"),expected_sha),
                Q("eq",G(V("media"),"/metadata/size"),expected),
                Q("eq",{"op":"bytes.sha256","bytes":G(V("media"),"/bytes")},expected_sha)),
                G(V("media"),"/bytes"),"authorized-signed-target-occluder-original-bytes")),
        ],Merge(target,R(nativeDepthInput=V("verifiedDepth"))))
    texture_request = Q("eq",G(request,"/transferTexture",C(False)),C(True))
    if texture_captures is not None:
        functions.update(hidden_texture_functions(policy["hiddenTexture"],texture_captures))
    visual_captures = T(texture_request, Call("completion.texture.all",request) if texture_captures is not None else C(None), C(None))
    use_shape=Q("eq",G(request,"/retainReferenceDifferential",C(False)),C(True))
    reference=C(None)
    if shape_prior is not None:
        reference_record=V("referenceRecord")
        define("reference-vertex",["item","referenceRecord"],L([
            ("row",At(G(reference_record,"/observations"),G(V("item"),"/id"))),
            ("measurement",Require(Both(Q("eq",G(row,"/vertex"),G(V("item"),"/id")),
                Q("eq",G(row,"/visibility"),C("observed")),Q("eq",G(row,"/chart"),G(V("item"),"/chart"))),
                row,"actual-owned-reference-chart-point-not-caller-replacement")),
        ],R(id=G(V("measurement"),"/vertex"),chart=G(V("measurement"),"/chart"),
            position=G(V("measurement"),"/position"),epistemic=G(reference_record,"/epistemic"),
            sourceMediaSha256=G(reference_record,"/sourceMediaSha256"))))
        refine=policy["shapeReference"].get("chartRefinement")
        source_order=G(reference_record,"/vertexOrder",C(None))
        chart_identity=G(reference_record,"/chartIdentity",C(None))
        source_rows=Map(G(request,"/vertices"),Call("completion.reference-vertex",V("item"),reference_record))
        if refine is not None:
            define("original-reference-member",["identity","referenceRecord"],L([
                ("actual",At(G(reference_record,"/observations"),V("identity"))),
                ("measurement",Require(Both(Q("eq",G(V("actual"),"/vertex"),V("identity")),
                    Q("eq",G(V("actual"),"/visibility"),C("observed"))),V("actual"),
                    "actual-signed-measured-reference-chart-member")),
            ],R(id=G(V("measurement"),"/vertex"),chart=G(V("measurement"),"/chart"),
                position=G(V("measurement"),"/position"),epistemic=G(reference_record,"/epistemic"),
                sourceMediaSha256=G(reference_record,"/sourceMediaSha256"))))
            owned_order=Require(Both(Q("eq",chart_identity,C(refine["chartIdentity"])),
                 Q("eq",G(request,"/chartIdentity",C(None)),chart_identity),
                 Q("gt",Len(source_order),C(0)),Q("le",Len(source_order),C(refine["maximumSourceVertices"])),
                 Q("eq",Len({"op":"unique","value":source_order}),Len(source_order)),
                 Q("le",Len(G(reference_record,"/faces")),C(refine["maximumSourceFaces"]))),
                 source_order,"the independently authorized original topology determines differential incidence")
            source_rows=T(Q("eq",source_order,C(None)),source_rows,
                Map(owned_order,Call("completion.original-reference-member",V("item"),reference_record)))
        define("attach-reference",["referenceRecord","request"],T(
            Q("eq",G(reference_record,"/schema"),C("asterion.character-owned-differential-surface/1")),reference_record,
            Require(Both(Q("eq",G(reference_record,"/schema"),C("asterion.character-metric-observations/1")),
                Q("eq",G(reference_record,"/epistemic"),C("measured-metric")),
                Q("eq",G(reference_record,"/measurementRole"),C("differential-reference")),
                Q("eq",G(reference_record,"/topologyState"),C("observed-metric-native-topology"))),
                R(schema=C("asterion.character-owned-differential-surface/1"),positionAuthority=G(reference_record,"/topologyState"),
                    **{key:G(reference_record,"/"+key) for key in ("units","frame","component","characterForm","evidenceRoot",
                        "sourceWork","sourceMediaSha256","captureLineage","acquisitionRevision","registeredStateSha256","faces")},
                    chartIdentity=chart_identity,vertices=source_rows),
                "exact-authorized-observed-feature-chart-source")))
        pinned=C(shape_prior)
        reference=L([
            ("found",{"op":"native.query","request":scoped_request(pinned,operation=const("get"),kind=const("objects"),
                id=get(pinned,"/object"),pointer=const("/payload"))}),
            ("referenceRecord",G(At(Require(Both(G(V("found"),"/complete"),Q("eq",Len(G(V("found"),"/records")),C(1))),
                G(V("found"),"/records"),"exact-independent-owned-native-reference-surface"),C(0)),"/value")),
        ],Call("completion.attach-reference",reference_record,V("chartedRequest")))
    attach=Q("eq",G(request,"/attachToIndependentBody",C(False)),C(True))
    pose_requested=Q("eq",G(request,"/sampleAttachedBodyPose",C(False)),C(True))
    pose_observation=C(None)
    if attached_pose is not None:
        def pose_record(pinned_pose):
            return L([
                ("foundPose",{"op":"native.query","request":scoped_request(pinned_pose,operation=const("get"),kind=const("objects"),
                    id=get(pinned_pose,"/object"),pointer=const("/payload"))}),
                ("poseObservation",G(At(Require(Both(G(V("foundPose"),"/complete"),Q("eq",Len(G(V("foundPose"),"/records")),C(1))),
                    G(V("foundPose"),"/records"),"exact-independent-heldout-attached-body-pose"),C(0)),"/value")),
            ],V("poseObservation"))
        pose_observation=Map(C(attached_pose),pose_record(V("posePin")),"posePin") if isinstance(attached_pose,list) else pose_record(C(attached_pose))
    collar_requested=Q("eq",G(request,"/useRegisteredAttachmentCollar",C(False)),C(True))
    collar_observation=C(None)
    if registration_collar is not None:
        def collar_record(role):
            pinned_collar=C(registration_collar[role])
            found=V("foundCollar"+role)
            return L([("foundCollar"+role,{"op":"native.query","request":scoped_request(pinned_collar,
                operation=const("get"),kind=const("objects"),id=get(pinned_collar,"/object"),pointer=const("/payload"))})],
                G(At(Require(Both(G(found,"/complete"),Q("eq",Len(G(found,"/records")),C(1))),
                    G(found,"/records"),"exact-independent-registered-measured-collar-"+role),C(0)),"/value"))
        collar_observation=R(fit=collar_record("fit"),heldout=collar_record("heldout"))
    combined_rig_requested=Q("eq",G(request,"/verifyAttachedBodyRig",C(False)),C(True))
    sweep_requested=Q("eq",G(request,"/verifyAttachedBodyRigSweep",C(False)),C(True))
    equipment_requested=Q("eq",G(request,"/verifyAttachedBodyEquipment",C(False)),C(True))
    equipment_sweep_requested=Q("eq",G(request,"/verifyAttachedBodyEquipmentSweep",C(False)),C(True))
    rig_observations=C(None)
    if combined_rig is not None:
        def rig_record(role, pins=combined_rig):
            pin=C(pins[role])
            found=V("foundRig"+role)
            return L([("foundRig"+role,{"op":"native.query","request":scoped_request(pin,
                operation=const("get"),kind=const("objects"),id=get(pin,"/object"),pointer=const("/payload"))})],
                G(At(Require(Both(G(found,"/complete"),Q("eq",Len(G(found,"/records")),C(1))),
                    G(found,"/records"),"exact-independent-combined-attached-body-rig-"+role),C(0)),"/value"))
        def equipment_record(pins):
            return R(local=rig_record("equipmentGeometry",pins),fit=rig_record("equipmentFit",pins),
                heldout=rig_record("equipmentHeldout",pins),
                sweep=T(equipment_sweep_requested,Require(C("equipmentSweep" in pins),
                    rig_record("equipmentSweep",pins) if "equipmentSweep" in pins else C(None),
                    "enrolled-original-time-resolved-carried-equipment-observations"),C(None)))
        roster=combined_rig.get("carriedEquipmentRoster")
        if roster is None:
            equipment_observations=T(equipment_requested,Require(C("equipmentGeometry" in combined_rig),
                equipment_record(combined_rig) if "equipmentGeometry" in combined_rig else C(None),
                "enrolled-independent-native-element-and-two-original-carriage-observations"),C(None))
            roster_observations=C(None)
        else:
            equipment_observations=C(None)
            roster_observations=T(equipment_requested,List(*[equipment_record(pins) for pins in roster]),C(None))
        rig_observations=R(fit=rig_record("fit"),heldout=rig_record("heldout"),
            measuredRigExtension=rig_record("measuredRigExtension") if "measuredRigExtension" in combined_rig else C(None),
            sweep=T(sweep_requested,Require(C("sweep" in combined_rig),
                rig_record("sweep") if "sweep" in combined_rig else C(None),
                "enrolled-original-time-resolved-combined-rig-observations"),C(None)),
            carriedEquipment=equipment_observations,carriedEquipmentRoster=roster_observations)
    prior_completions_requested=Q("eq",G(request,"/includePriorHiddenCompletions",C(False)),C(True))
    prior_completion_records=C(None)
    if prior_completions is not None:
        def prior_completion_record(pin,ordinal):
            handle=C(pin)
            name="foundPriorCompletion"+str(ordinal)
            found=V(name)
            return L([(name,{"op":"native.query","request":scoped_request(handle,
                operation=const("get"),kind=const("objects"),id=get(handle,"/object"),pointer=const("/payload/diagnostics"))})],
                G(At(Require(Both(G(found,"/complete"),Q("eq",Len(G(found,"/records")),C(1))),
                    G(found,"/records"),"exact-retained-independent-hidden-completion"),C(0)),"/value"))
        prior_completion_records=List(*[prior_completion_record(pin,i) for i,pin in enumerate(prior_completions)])
    material_requested=Q("eq",G(request,"/verifyAttachedBodyMaterial",C(False)),C(True))
    material_records=C(None)
    if attached_material is not None:
        readers,entries=attached_body_appearance_functions(policy["bodyAttachment"]["materialReplay"],attached_material)
        functions.update(readers)
        material_records=R(rest=Call(entries["rest"],request),heldoutPose=Call(entries["heldoutPose"],request))
    editable_rest_records=C(None)
    if editable_rest is not None:
        readers,entry=editable_rest_appearance_functions(policy["bodyAttachment"]["editableBody"]["restAppearance"],editable_rest)
        functions.update(readers)
        editable_rest_records=T(Both(Q("eq",G(request,"/prepareEditableAttachedBody",C(False)),C(True)),
            Q("eq",material_requested,C(False))),Call(entry,request),C(None))
    body=C(None)
    if body_attachment is not None:
        scope=policy["bodyAttachment"]
        pinned=C(body_attachment)
        member=V("retainedMembership")
        candidate=V("bodyCandidate")
        body=L([
            ("found",{"op":"native.query","request":scoped_request(pinned,operation=const("get"),kind=const("objects"),
                id=get(pinned,"/object"),pointer=const("/payload/representation/bodyEquipmentMembership"))}),
            ("retainedMembership",G(At(Require(Both(G(V("found"),"/complete"),Q("eq",Len(G(V("found"),"/records")),C(1))),
                G(V("found"),"/records"),"exact-enrolled-prior-measured-body-source"),C(0)),"/value")),
            ("memberScope",Require(Both(Q("eq",G(member,"/schema"),C("asterion.character-controlled-body-equipment-membership/1")),
                Q("eq",G(member,"/canonicalMutation"),C(False)),Q("eq",G(member,"/frame"),G(request,"/frame")),
                *[Q("eq",G(member,"/"+key),C(scope[key])) for key in ("characterForm","component","registeredPoseSha256","bareConfigurationSha256")]),
                C(True),"same-registered-Character-body-and-component")),
            ("bodyCandidate",G(member,"/independentBodyRepresentation"+
                ("/exactSeamJoinedBody" if scope["bodySurface"]=="exact-measured-seam" else ""))),
            ("exactBody",Require(Q("eq",{"op":"digest","domain":"K01-retained-measured-body-composition/v1","value":candidate},
                C(scope["candidateDigest"])),candidate,"exact-original-measured-body-candidate-bytes")),
        ],R(component=C(scope["component"]),evidenceRoot=C(scope["evidenceRoot"]),candidate=V("exactBody"),
            editableRestAppearance=editable_rest_records,
            materialReplay=T(material_requested,Require(C(attached_material is not None),material_records,
                "enrolled-composed-rest-and-independent-posed-material-originals"),C(None)),
            priorHiddenCompletions=T(prior_completions_requested,Require(C(prior_completions is not None),prior_completion_records,
                "enrolled-exact-independent-completion-roster"),C(None)),
            poseObservation=T(pose_requested,Require(C(attached_pose is not None),pose_observation,
                "enrolled-independent-alternate-pose-not-caller-coordinates"),C(None)),
            registrationCollar=T(collar_requested,Require(C(registration_collar is not None),collar_observation,
                "enrolled-original-collar-fit-and-heldout-not-caller-generated-gap-surface"),C(None)),
            rigPoseReadback=T(combined_rig_requested,Require(C(combined_rig is not None),rig_observations,
                "enrolled-retained-combined-rig-and-independent-actual-metric-poses"),C(None))))
    grant=C(policy)
    if creator_body is not None:
        # The only alternative to an immutable previous body is the actual
        # just-measured owned E09 fit in the enclosing operation's local scope.
        measured_body=V("creatorMeasuredBody")
        body=R(component=C(policy["bodyAttachment"]["component"]),evidenceRoot=C(policy["bodyAttachment"]["evidenceRoot"]),
            candidate=G(measured_body,"/body"))
        grant=Merge(grant,R(bodyAttachment=Merge(C(policy["bodyAttachment"]),
            R(candidateDigest=G(measured_body,"/bodyCompositionDigest")))))
    measured = V("measured")
    return Program(L([
        *([("creatorMeasuredBody",creator_body)] if creator_body is not None else []),
        ("request",I("/request") if creator_request is None else creator_request),
        ("limit",Require(Q("le",Len(G(request,"/vertices")),C(policy["maximumVertices"])),C(True),
            "bounded-actual-K01-witness-request")),
        ("textureGrant",Require(Both(T(texture_request,C(texture_captures is not None),C(True)),
            T(Q("eq",G(request,"/hiddenTexturePreviewSubdivisions",C(None)),C(None)),C(True),
                Both(texture_request,C("preview" in policy.get("hiddenTexture",{})))),
            T(Q("eq",Len(G(request,"/hiddenTextureSamples",C([]))),C(0)),C(True),
                Both(texture_request,Q("le",Len(G(request,"/hiddenTextureSamples",C([]))),
                    C(policy.get("hiddenTexture",{}).get("maximumChartQueries",0)))))),C(True),
            "enrolled-original-hidden-patch-texture-and-optional-native-preview-or-query")),
        ("measuredVertices",Map(G(request,"/vertices"),Call("completion.bind",V("item"),request))),
        ("chartedRequest",Merge(request,R(vertices=V("measuredVertices")))),
        ("observedOccluder",verified_occluder),
        ("textureCaptures",visual_captures),
        ("shapeReference",T(use_shape,Require(C(shape_prior is not None),reference,
            "native-reference-differential-needs-enrolled-source-not-caller-coordinates"),C(None))),
        ("retainedBodyAttachment",T(attach,Require(C(body_attachment is not None or creator_body is not None),body,
            "native-inferred-body-composition-needs-exact-original-measured-geometry"),C(None))),
        ("bound",Merge(V("chartedRequest"),R(occlusionCapture=V("observedOccluder"),
            textureCaptures=V("textureCaptures"),shapeReference=V("shapeReference"),retainedBodyAttachment=V("retainedBodyAttachment")))),
        ("measured",{"op":"geometry.complete-character-surface","request":V("bound"),"policy":grant}),
        ("samples",G(request,"/appearanceSamples",C([]))),
        ("appearance",T(Q("eq",G(measured,"/representation"),C(None)),C([]),
            Require(Q("le",Len(V("samples")),C(policy["maximumFaces"])),
                Map(V("samples"),Call("completion.sample-appearance",G(measured,"/representation"),V("item"))),
                "bounded-native-surface-appearance-sample-count"))),
    ],R(state=G(measured,"/state"),canonicalMutation=G(measured,"/canonicalMutation"),
        representation=G(measured,"/representation"),diagnostics=Merge(measured,R(appearanceSamples=V("appearance"))),
        sourceAuthority=C("exact-signed-metric-observation-records; fit and check capture lineages disjoint"))),functions)


def _occluded_view_policy(spec, authorized, metric_evidence, character):
    if spec is None:
        return None, None
    if not isinstance(spec,dict) or spec.get("schema")!="asterion.character-depth-patch-occlusion-policy/1":
        fail("unscoped_character_patch_occlusion","Select an exact authorized original target-view occluder, not inferred hidden pixels")
    target=spec.get("evidenceRoot")
    original=spec.get("originalDepthRoot")
    sha=spec.get("sha256")
    state_sha=spec.get("registeredStateSha256")
    form=character.get("identity",{}).get("canonicalForm")
    component=spec.get("component")
    if (not isinstance(target,str) or not isinstance(original,str) or target==original or target in metric_evidence or original in metric_evidence
            or target not in authorized or original not in authorized or not isinstance(sha,str) or len(sha)!=64
            or any(v not in "0123456789abcdef" for v in sha) or sha in metric_evidence
            or not isinstance(state_sha,str) or len(state_sha)!=64 or any(v not in "0123456789abcdef" for v in state_sha)
            or not isinstance(form,str) or not 0<len(form)<=256 or not isinstance(component,str) or not 0<len(component)<=256):
        fail("unscoped_character_patch_occlusion","Target occluder, exact original depth and acquired metric geometry must have distinct authorized sources")
    capture={"sha256":sha}
    fields=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    for key in ("witness","depth"):
        handle=spec.get(key)
        if (not isinstance(handle,dict) or any(not isinstance(handle.get(k),str) or not handle[k] for k in fields)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_patch_occlusion","Target camera and original depth need immutable exact signed object handles")
        capture[key]={k:handle[k] for k in fields+optional if handle.get(k) is not None}
    policy={"schema":spec["schema"],"evidenceRoot":target,"originalDepthRoot":original,"sha256":sha,"component":component,
        "characterForm":form,"registeredStateSha256":state_sha}
    for key,minimum,maximum in (("encodedBytes",1,128<<20),("maximumPixels",1,16_777_216),
            ("maximumRasterComparisons",1,2**31),("minimumRevealedVertices",1,65536),("minimumOccludedInteriorFaces",1,65536)):
        value=spec.get(key)
        if type(value) is not int or not minimum<=value<=maximum:
            fail("invalid_character_patch_occlusion","Actual target-depth proof requires explicit independent geometry and resource bounds",field=key)
        policy[key]=value
    for key,maximum in (("minimumAxialDepthMetres",1000.),("minimumForegroundSeparationMetres",10.),
            ("maximumPositionExpansionMetres",1.),("projectionMarginPixels",8.)):
        value=finite(spec.get(key))
        if not 0<value<=maximum:
            fail("invalid_character_patch_occlusion","Exact target-view verification needs finite positive calibrated conservative allowances",field=key)
        policy[key]=value
    capture["encodedBytes"]=policy["encodedBytes"]
    return policy,capture


COMPOSED_BODY_POINTER = "/payload/diagnostics/independentBodyCompletionCandidate/combinedMaterialAndRig/nativePosedMaterial/nativeRendererBinding"
COMPOSED_BODY_DIGEST_DOMAIN = "K01-retained-composed-rig-diffuse/v1"


def install_retained_composed_body(assembly, character, authorized):
    """Expose the exact previously observed multi-part rig and diffuse body.

    No receiver owns the source, fits new weights or substitutes its paint.
    The original output is read from the immutable completion result rather
    than accepted as an unverified caller-provided mesh.
    """
    grant = character.get("nativeComposedRigAppearance")
    if grant is None:
        return
    fault = "unscoped_character_composed_body"
    if not isinstance(grant, dict) or grant.get("schema") != "asterion.character-retained-composed-rig-appearance/1":
        fail(fault, "Require a separately authorized retained composed native Character body")
    source, root = grant.get("candidate"), grant.get("evidenceRoot")
    fields = ("namespace", "revision", "object")
    optional = ("lease", "lease_epoch", "generation", "selector", "binding")
    pins = ("candidateDigest", "bindingGeometryDigest", "rigCatalogDigest", "attachmentCorrespondenceDigest", "restPoseSha256")
    form = character.get("identity", {}).get("canonicalForm")
    if (not isinstance(source, dict) or not isinstance(root, str) or root not in authorized
            or any(not isinstance(source.get(k), str) or not source[k] for k in fields)
            or source["revision"] == "self" or not source["object"].startswith(source["namespace"]+":")
            or any(not isinstance(grant.get(k), str) or len(grant[k]) != 64 or any(c not in "0123456789abcdef" for c in grant[k]) for k in pins)
            or not isinstance(form, str) or not form):
        fail(fault, "The retained composed body needs exact authorized source, form, geometry, rig and original correspondence pins")
    handle = {k: source[k] for k in fields+optional if source.get(k) is not None}
    candidate = V("candidate")
    program = Program(L([
        ("query", {"op":"native.query","request":scoped_request(C(handle),operation=const("get"),kind=const("objects"),
            id=C(handle["object"]),pointer=C(COMPOSED_BODY_POINTER))}),
        ("candidate", G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-pinned-composed-Character-renderer-body"),C(0)),"/value")),
        ("body", Require(Both(
            Q("eq",G(candidate,"/schema"),C("asterion.character-composed-rig-and-diffuse-binding/1")),
            Q("eq",G(candidate,"/state"),C("native-composed-rig-and-diffuse-operate-on-the-same-attached-body")),
            Q("eq",G(candidate,"/canonicalMutation"),C(False)),
            Q("eq",G(candidate,"/receiverTrainingRequired"),C(False)),
            Q("eq",G(candidate,"/bindingGeometryDigest"),C(grant["bindingGeometryDigest"])),
            Q("eq",G(candidate,"/actualRigCatalogDigest"),C(grant["rigCatalogDigest"])),
            Q("eq",G(candidate,"/attachmentCorrespondenceDigest"),C(grant["attachmentCorrespondenceDigest"])),
            Q("eq",G(candidate,"/nativeRiggedAppearanceBody/characterForm"),C(form)),
            Q("eq",G(candidate,"/nativeRiggedAppearanceBody/restPoseSha256"),C(grant["restPoseSha256"])),
            Q("eq",{"op":"digest","domain":COMPOSED_BODY_DIGEST_DOMAIN,"value":candidate},C(grant["candidateDigest"]))),
            G(candidate,"/nativeRiggedAppearanceBody"),"exact-retained-composed-rig-and-diffuse-geometry-authority")),
    ],R(state=C("retained-native-rig-and-diffuse-body"),nativeMesh=V("body"),
        bindingGeometryDigest=G(candidate,"/bindingGeometryDigest"),rigCatalogDigest=G(candidate,"/actualRigCatalogDigest"),
        supportedNativeFaces=G(candidate,"/supportedNativeFaces"),unresolvedNativeFaces=G(candidate,"/unresolvedNativeFaces"),
        spatialSceneSource=R(schema=C("asterion.character-composed-matched-spatial-source/1"),handle=C(handle),
            candidateDigest=C(grant["candidateDigest"]),bindingGeometryDigest=G(candidate,"/bindingGeometryDigest"),
            rigCatalogDigest=G(candidate,"/actualRigCatalogDigest"),attachmentCorrespondenceDigest=G(candidate,"/attachmentCorrespondenceDigest")),
        source=R(namespace=C(handle["namespace"]),revision=C(handle["revision"]),object=C(handle["object"]),evidenceRoot=C(root),
            candidateDigest=C(grant["candidateDigest"])),receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    assembly.program("character.surface.read-composed-rig-appearance",program,
        character_scene_contract())


RECONSTRUCTED_RIG_POINTER = "/payload/diagnostics/independentBodyCompletionCandidate/reconstructedRiggedScene"
RECONSTRUCTED_RIG_DIGEST_DOMAIN = "K01-retained-verified-reconstructed-rig/v1"


def install_retained_reconstructed_rig(assembly,character,authorized):
    grant=character.get("nativeReconstructedRig")
    if grant is None:
        return
    fault="unscoped_character_reconstructed_rig"
    if not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-verified-reconstructed-rig/1":
        fail(fault,"An ordinary reconstructed Character needs an exact signed, independently replayed combined rig")
    source,root=grant.get("candidate"),grant.get("evidenceRoot")
    fields=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    pins=("candidateDigest","bindingGeometryDigest","rigCatalogDigest","attachmentCorrespondenceDigest","restPoseSha256")
    form=character.get("identity",{}).get("canonicalForm")
    if (not isinstance(source,dict) or not isinstance(root,str) or root not in authorized
            or any(not isinstance(source.get(k),str) or not source[k] for k in fields)
            or source["revision"]=="self" or not source["object"].startswith(source["namespace"]+":")
            or any(not isinstance(grant.get(k),str) or len(grant[k])!=64 or any(c not in "0123456789abcdef" for c in grant[k]) for k in pins)
            or not isinstance(form,str) or not form):
        fail(fault,"Exact original rig, rest geometry, canonical form and withheld measured attachment scope are required")
    handle={k:source[k] for k in fields+optional if source.get(k) is not None}
    candidate=V("candidate")
    program=Program(L([
        ("query",{"op":"native.query","request":scoped_request(C(handle),operation=const("get"),kind=const("objects"),
            id=C(handle["object"]),pointer=C(RECONSTRUCTED_RIG_POINTER))}),
        ("candidate",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-pinned-reconstructed-Character-rig"),C(0)),"/value")),
        ("body",Require(Both(Q("eq",G(candidate,"/schema"),C("asterion.character-verified-reconstructed-rig-binding/1")),
            Q("eq",G(candidate,"/state"),C("native-reconstructed-body-rig-independently-replayed")),
            Q("eq",G(candidate,"/canonicalMutation"),C(False)),Q("eq",G(candidate,"/receiverTrainingRequired"),C(False)),
            Q("eq",G(candidate,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(candidate,"/bindingGeometryDigest"),C(grant["bindingGeometryDigest"])),
            Q("eq",G(candidate,"/actualRigCatalogDigest"),C(grant["rigCatalogDigest"])),
            Q("eq",G(candidate,"/attachmentCorrespondenceDigest"),C(grant["attachmentCorrespondenceDigest"])),
            Q("eq",G(candidate,"/nativeRiggedAppearanceBody/characterForm"),C(form)),
            Q("eq",G(candidate,"/nativeRiggedAppearanceBody/restPoseSha256"),C(grant["restPoseSha256"])),
            Q("eq",{"op":"digest","domain":RECONSTRUCTED_RIG_DIGEST_DOMAIN,"value":candidate},C(grant["candidateDigest"]))),
            G(candidate,"/nativeRiggedAppearanceBody"),"exact-original-body-reconstructed-rig-and-withheld-pose-proof")),
    ],R(state=G(candidate,"/state"),nativeMesh=V("body"),
        bindingGeometryDigest=G(candidate,"/bindingGeometryDigest"),rigCatalogDigest=G(candidate,"/actualRigCatalogDigest"),
        supportedNativeFaces=G(candidate,"/supportedNativeFaces"),unresolvedNativeFaces=G(candidate,"/unresolvedNativeFaces"),
        spatialSceneSource=R(schema=C("asterion.character-reconstructed-rig-spatial-source/1"),handle=C(handle),
            candidateDigest=C(grant["candidateDigest"]),bindingGeometryDigest=C(grant["bindingGeometryDigest"]),
            rigCatalogDigest=C(grant["rigCatalogDigest"]),attachmentCorrespondenceDigest=C(grant["attachmentCorrespondenceDigest"]),
            characterForm=C(form),restPoseSha256=C(grant["restPoseSha256"])),
        source=R(**{key:C(handle[key]) for key in fields},evidenceRoot=C(root),candidateDigest=C(grant["candidateDigest"])),
        receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    assembly.program("character.surface.read-reconstructed-rig",program,
        character_scene_contract())


EDITABLE_BODY_POINTER = "/payload/diagnostics/independentBodyCompletionCandidate/editableBody"
EDITABLE_BODY_RECORD_DOMAIN = "K01-retained-editable-reconstructed-body/v1"


def install_editable_reconstructed_body(assembly, character, authorized):
    """Expose the real retained inferred anatomy, its native diffuse and edit domain."""
    grant=character.get("nativeEditableReconstructedBody")
    if grant is None:
        return
    fault="unscoped_character_editable_reconstruction"
    if not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-editable-reconstruction/1":
        fail(fault,"An editable reconstructed body needs a separately signed same-form release")
    source=grant.get("candidate")
    root=grant.get("evidenceRoot")
    fields=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    pins=("candidateDigest","bindingGeometryDigest","attachmentCorrespondenceDigest","registeredPoseSha256","bareConfigurationSha256")
    form=character.get("identity",{}).get("canonicalForm")
    if (not isinstance(root,str) or root not in authorized or not isinstance(source,dict)
            or any(not isinstance(source.get(k),str) or not source[k] for k in fields)
            or source["revision"]=="self" or not source["object"].startswith(source["namespace"]+":")
            or any(not isinstance(grant.get(k),str) or len(grant[k])!=64 or any(c not in "0123456789abcdef" for c in grant[k]) for k in pins)
            or not isinstance(form,str) or not form):
        fail(fault,"Bind the exact immutable inferred-body output, original attachment, canonical form and registered bare pose")
    handle={k:source[k] for k in fields+optional if source.get(k) is not None}
    body=V("body")
    read=L([
        ("query",{"op":"native.query","request":scoped_request(C(handle),operation=const("get"),kind=const("objects"),
            id=C(handle["object"]),pointer=C(EDITABLE_BODY_POINTER))}),
        ("found",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-pinned-K01-editable-reconstruction"),C(0)),"/value"))],
        Require(Both(Q("eq",G(V("found"),"/schema"),C("asterion.character-editable-reconstructed-body/1")),
            Q("eq",G(V("found"),"/state"),C("editable-original-bound-inferred-native-body")),
            Q("eq",G(V("found"),"/canonicalMutation"),C(False)),Q("eq",G(V("found"),"/receiverTrainingRequired"),C(False)),
            Q("eq",G(V("found"),"/reconstructionIdentity/characterForm"),C(form)),
            *[Q("eq",G(V("found"),"/reconstructionIdentity/"+k),C(grant[k])) for k in ("registeredPoseSha256","bareConfigurationSha256")],
            *[Q("eq",G(V("found"),"/"+k),C(grant[k])) for k in ("bindingGeometryDigest","attachmentCorrespondenceDigest")],
            Q("eq",{"op":"digest","domain":EDITABLE_BODY_RECORD_DOMAIN,"value":V("found")},C(grant["candidateDigest"]))),
            V("found"),"same-Character-exact-retained-editable-anatomy-and-original-appearance"))
    program=Program(L([("body",read)],R(state=G(body,"/state"),asset=G(body,"/asset"),
        bindingGeometryDigest=G(body,"/bindingGeometryDigest"),attachmentCorrespondenceDigest=G(body,"/attachmentCorrespondenceDigest"),
        inferenceAndEvidence=G(body,"/faceEvidence"),inferredEditRegions=G(body,"/inferredEditRegions"),
        appearanceCoverage=G(body,"/appearanceCoverage"),reconstructionIdentity=G(body,"/reconstructionIdentity"),
        spatialSceneSource=R(schema=C("asterion.character-editable-frozen-spatial-source/1"),handle=C(handle),
            candidateDigest=C(grant["candidateDigest"]),bindingGeometryDigest=C(grant["bindingGeometryDigest"]),
            attachmentCorrespondenceDigest=C(grant["attachmentCorrespondenceDigest"]),characterForm=C(form),
            registeredPoseSha256=C(grant["registeredPoseSha256"]),bareConfigurationSha256=C(grant["bareConfigurationSha256"])),
        source=Merge(R(**{key:C(handle[key]) for key in fields},evidenceRoot=C(root),candidateDigest=C(grant["candidateDigest"])),
            T(Q("ne",G(body,"/originalGeometrySourcePatches",C(None)),C(None)),
                R(originalGeometrySourcePatches=G(body,"/originalGeometrySourcePatches")),R())),
        receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    editable_contract=character_scene_contract(frozen=True)
    assembly.program("character.surface.read-editable-reconstruction",program,editable_contract)
    from .knowledge_character_edit_publication import install_publication
    install_publication(assembly,grant,read,handle,form,editable_contract)
    edit=Program(L([("body",read)],{"op":"geometry.complete-character-surface","request":Merge(I("/request"),
        R(schema=C("asterion.character-edit-inferred-reconstruction/1"),candidate=body)),
        "policy":R(candidateDigest=C(grant["candidateDigest"]))}))
    assembly.program("character.surface.adjust-inferred-reconstruction",edit,
        ordinary_contract("character","surface-adjust-inferred-reconstruction",["request"],["state","asset",
            "source","editReceipts","changedNativeVertices","independentGeometryChecks","appearanceClaim",
            "canonicalMutation","empiricalAcceptance"]))
    view=grant.get("portableView")
    if view is not None:
        counts={"maximumSubdivisions":128,"maximumVertices":1048576,"maximumTriangles":1048576,
            "maximumEncodedBytes":64<<20,"maximumReopenedIntersectionPairs":16777216}
        errors={"maximumLinearChannelError":1.,"maximumCoordinateErrorMetres":0.01}
        if (not isinstance(view,dict) or set(view)!={"schema",*counts,*errors}
                or view.get("schema")!="asterion.character-conventional-diffuse-view-policy/1"
                or any(type(view.get(key)) is not int or not 1<=view[key]<=hi for key,hi in counts.items())):
            fail(fault,"An actual conventional view needs an explicit bounded vertex, face, subdivision, byte and readback grant")
        computed={key:finite(view.get(key)) for key in errors}
        if any(not 0<computed[key]<=hi for key,hi in errors.items()):
            fail(fault,"An explicit conventional diffuse view needs calibrated metric and linear-color error limits")
        spec={"schema":view["schema"],**{key:view[key] for key in counts},**computed}
        export=Program(L([("body",read)],{"op":"geometry.complete-character-surface",
            "request":R(schema=C("asterion.character-export-editable-reconstruction/1"),candidate=body),
            "policy":R(candidateDigest=Require(Q("eq",G(I("/request"),"/candidateDigest",C(grant["candidateDigest"])),C(grant["candidateDigest"])),
                C(grant["candidateDigest"]),"exact-signed-original-K01-candidate-selected-for-view"),view=C(spec))}))
        assembly.program("character.surface.export-editable-reconstruction",export,
            character_diffuse_view_contract())
        from .knowledge_character_edit_publication import install_portable_export
        install_portable_export(assembly,grant,spec,read,handle)


def _prepare_surface_completion(source, character, authorized):
    if not isinstance(source, dict) or source.get("schema")!="asterion.character-hidden-surface-policy/1":
        fail("invalid_character_surface_completion", "An occluded patch needs an actual native acquisition policy")
    evidence = source.get("evidence")
    if (not isinstance(evidence, list) or not evidence or any(not isinstance(root,str) or not root for root in evidence)
            or not set(evidence)<=set(authorized)):
        fail("unscoped_character_surface_completion", "Hidden surfaces need exact authorized acquisition and check roots")
    offered=source.get("witnesses")
    if not isinstance(offered,dict) or set(offered)!=set(evidence):
        fail("unscoped_character_metric_witness", "Every enrolled metric source root needs an exact authorized record handle")
    witnesses={}
    for root,handle in offered.items():
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(handle,dict) or any(not isinstance(handle.get(key),str) or not handle[key] for key in required)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_metric_witness", "The metric evidence selector must identify an exact signed object and revision")
        witnesses[root]={key:handle[key] for key in required+optional if handle.get(key) is not None}
    policy={"evidence":evidence}
    form=character.get("identity",{}).get("canonicalForm")
    if form is not None:
        if not isinstance(form,str) or not 0<len(form)<=256:
            fail("unscoped_character_surface_completion","The ordinary completion scope needs its actual canonical form")
        policy["ordinaryCharacterForm"]=form
    for key in ("maximumVertices","maximumFaces","maximumIterations","minimumBoundaryAnchors","maximumValidationPairs"):
        if type(source.get(key)) is not int or source[key]<=0 or key=="minimumBoundaryAnchors" and source[key]<3:
            fail("invalid_character_surface_completion", "A patch needs bounded incidence, iterations and actual boundary support")
        policy[key]=source[key]
    for key in ("maximumEquationErrorMetres","maximumHeldoutErrorMetres","minimumChartEdge"):
        policy[key]=finite(source[key])
        if policy[key]<=0:
            fail("invalid_character_surface_completion", "An actual geometry fit needs positive calibrated tolerances")
    if "geometryLinearSolver" in source:
        if source["geometryLinearSolver"] != "metric-pcg":
            fail("invalid_character_surface_completion", "Select the actual enrolled metric sparse geometry solver")
        policy["geometryLinearSolver"] = source["geometryLinearSolver"]
    if "geometryChartOperator" in source:
        if (source["geometryChartOperator"] not in ("positive-cotangent","finite-element-cotangent")
                or source["geometryChartOperator"]=="finite-element-cotangent" and policy.get("geometryLinearSolver")!="metric-pcg"):
            fail("invalid_character_surface_completion", "Select a cotangent chart operator compatible with its actual independent solver")
        policy["geometryChartOperator"] = source["geometryChartOperator"]
    appearance=("maximumAppearanceEquationError","maximumHeldoutAppearanceError")
    if any(key in source for key in appearance):
        for key in appearance:
            policy[key]=finite(source[key])
            if not 0<policy[key]<=3**0.5:
                fail("invalid_character_surface_completion","Diffuse fitting needs calibrated positive linear RGB error bounds")
    occlusion,capture=_occluded_view_policy(source.get("occludedViewVerification"),set(authorized),set(evidence),character)
    if occlusion is not None:
        if occlusion["minimumRevealedVertices"]>policy["maximumVertices"] or occlusion["minimumOccludedInteriorFaces"]>policy["maximumFaces"]:
            fail("invalid_character_patch_occlusion","Strict independently observed hidden-context obligations exceed the admitted patch domain")
        policy["occludedViewVerification"]=occlusion
    return policy,witnesses,occlusion,capture,evidence


def _attachment_geometry(geometry):
    limits={"maximumSourceParts":16384,"maximumSourceVertices":524288,"maximumSourceFaces":1048576,
        "maximumOutputParts":16384,"maximumSeamEdges":262144,"maximumVerificationPairs":16777216,
        "maximumBoundaryRefinementPairs":16777216}
    if (not isinstance(geometry,dict) or not set(limits)<=set(geometry)
            or any(type(geometry.get(k)) is not int or not 1<=geometry[k]<=hi for k,hi in limits.items())):
        fail("invalid_character_hidden_body_attachment","Bound actual measured/inferred surface and exact seam refinement work")
    bounded={k:geometry[k] for k in limits}
    if "maximumRationalProjectionErrorMetres" in geometry:
        error=finite(geometry["maximumRationalProjectionErrorMetres"])
        if not 0<error<=1e-6:
            fail("invalid_character_hidden_body_attachment","Retained exact rational geometry needs bounded metric presentation")
        bounded["maximumRationalProjectionErrorMetres"]=error
    return bounded


def _editable_geometry_policy(editable, bounded):
    if not isinstance(editable,dict) or set(editable)-{"restAppearance"}!={"schema","maximumChartProjectionChannelError","targetEdgeLengthMetres","maximumEditDisplacementMetres"} or (
            editable["schema"]!="asterion.character-editable-inferred-body-policy/1"):
        fail("invalid_character_editable_reconstruction","Bound the original-bound editable anatomy and native color transfer")
    tolerance=finite(editable["maximumChartProjectionChannelError"])
    edge=finite(editable["targetEdgeLengthMetres"])
    maximum=finite(editable["maximumEditDisplacementMetres"])
    if not 0<tolerance<=1 or min(edge,maximum)<=0:
        fail("invalid_character_editable_reconstruction","Editable color projection, target edge length and displacement need positive calibrated bounds")
    return {"schema":editable["schema"],"maximumChartProjectionChannelError":tolerance,
        "targetEdgeLengthMetres":edge,"maximumEditDisplacementMetres":maximum,
        "maximumEditPairChecks":bounded["maximumVerificationPairs"]}


def creator_hidden_attachment(raw, scope, measured_enrollment, authorized, occupied, register):
    """Compile the same bounded original-hidden-surface producer for E09 genesis."""
    if raw is None:
        return C(None),{}
    code="unscoped_creator_hidden_body_attachment"
    basic={"schema","evidence","witnesses","occludedViewVerification","maximumVertices","maximumFaces","maximumIterations",
        "minimumBoundaryAnchors","maximumValidationPairs","maximumEquationErrorMetres","maximumHeldoutErrorMetres","minimumChartEdge"}
    optional={"geometryLinearSolver","geometryChartOperator"}
    if (not isinstance(raw,dict) or set(raw)!={"surfaceCompletion","chart","attachment"} or not isinstance(measured_enrollment,dict)
            or not isinstance(raw["surfaceCompletion"],dict) or not basic<=set(raw["surfaceCompletion"])
            or set(raw["surfaceCompletion"])-basic-optional):
        fail(code,"Enroll measured BODY acquisition and one separately evidenced hidden chart and target occluder")
    attachment=raw["attachment"]
    if not isinstance(attachment,dict) or set(attachment)!={"measuredFitPairRoot","geometry","editableBody"}:
        fail(code,"Select exact measured fit-pair authority and bounded geometry for an independently evidenced editable attachment")
    measured_root=attachment["measuredFitPairRoot"]
    pairs=measured_enrollment.get("controlledMembership",{}).get("pairs",[])
    if not any(row["evidenceRoot"]==measured_root and row["partition"]=="fit" for row in pairs) or measured_root not in occupied:
        fail(code,"The measured body source root must address one actual enrolled bare/equipped fitting pair used in this same fit")
    if not isinstance(attachment["editableBody"],dict) or "restAppearance" in attachment["editableBody"]:
        fail(code,"This geometry-only hidden attachment cannot grant native material acquisition")
    character={"identity":{"canonicalForm":scope["canonicalForm"]}}
    policy,witnesses,occlusion,capture,evidence=_prepare_surface_completion(raw["surfaceCompletion"],character,authorized)
    if (occlusion is None or occlusion["component"]!=scope["component"]
            or not all(isinstance(scope.get(k),str) and len(scope[k])==64 and all(d in "0123456789abcdef" for d in scope[k])
                for k in ("registeredPose","registeredConfigurationSha256"))):
        fail(code,"Hidden chart and target occluder require the same enrolled Character component and exact registered pose and bare configuration")
    chart=raw["chart"]
    if not isinstance(chart,dict) or set(chart)!={"vertices","faces"}:
        fail(code,"Only chart coordinates, indexed incidence and authorized metric witness locators may be authored")
    vertices,faces=chart["vertices"],chart["faces"]
    if (not isinstance(vertices,list) or not 1<=len(vertices)<=policy["maximumVertices"]
            or not isinstance(faces,list) or not 1<=len(faces)<=policy["maximumFaces"]
            or any(not isinstance(face,list) or len(face)!=3 or any(type(i) is not int or not 0<=i<len(vertices) for i in face)
                   or len(set(face))!=3 for face in faces)):
        fail(code,"The actual independently disclosed chart request must be within its vertex and face grants")
    roles=set();roots=set();identities=set()
    for row in vertices:
        if (not isinstance(row,dict) or set(row)-{"evidence"}!={"id","chart","visibility"}
                or not isinstance(row["id"],str) or not 1<=len(row["id"])<=256 or row["id"] in identities
                or row["visibility"] not in ("boundary","revealed","check","occluded")
                or not isinstance(row["chart"],list) or len(row["chart"])!=2):
            fail(code,"Require exact scoped chart addresses without caller authored world positions")
        for coordinate in row["chart"]:
            finite(coordinate)
        identities.add(row["id"]);roles.add(row["visibility"])
        if row["visibility"]=="occluded":
            if "evidence" in row:
                fail(code,"Do not label an occluded chart vertex as a measured original")
        elif not isinstance(row.get("evidence"),str) or row["evidence"] not in witnesses:
            fail(code,"Each measured chart vertex needs an enrolled original witness")
        else:
            roots.add(row["evidence"])
    if roles!={"boundary","revealed","check","occluded"} or roots!=set(evidence):
        fail(code,"Enroll exactly the chart's observed boundary, revealed and held-out original evidence and leave interior occlusion unknown")
    handles=[(handle,(root,),None) for root,handle in witnesses.items()]
    handles.extend(((capture["witness"],(occlusion["evidenceRoot"],),None),
                    (capture["depth"],(occlusion["originalDepthRoot"],capture["sha256"]),capture["sha256"])))
    for handle,source_pins,sha in handles:
        key=tuple(handle[k] for k in ("namespace","revision","object"))
        if key in occupied or any(pin in occupied for pin in source_pins):
            fail(code,"Hidden chart and target occluder cannot reuse originals from measured geometry, rig, appearance or paired membership")
        occupied.add(key);occupied.update(source_pins)
        register(handle,sha)
    geometry=_attachment_geometry(attachment["geometry"])
    policy["bodyAttachment"]={"schema":"asterion.character-hidden-body-attachment-policy/1",
        "creatorGenesis":True,"evidenceRoot":measured_root,"characterForm":scope["canonicalForm"],"component":scope["component"],
        "registeredTargetStateSha256":occlusion["registeredStateSha256"],"registeredPoseSha256":scope["registeredPose"],
        "bareConfigurationSha256":scope["registeredConfigurationSha256"],"bodySurface":"unstitched-independently-observed",
        "geometry":geometry,"editableBody":_editable_geometry_policy(attachment["editableBody"],geometry)}
    measured=V("measuredBody")
    request=C({"schema":"asterion.character-hidden-surface/1","frame":scope["frame"],"component":scope["component"],"units":"m",
        "vertices":vertices,"faces":faces,"attachToIndependentBody":True,"prepareEditableAttachedBody":True})
    program=completion_program(policy,witnesses,capture,creator_body=measured,creator_request=request)
    output=V("creatorHiddenCompletion")
    attached=G(output,"/diagnostics/independentBodyCompletionCandidate",C(None))
    editable=G(attached,"/editableBody",C(None))
    return T(Q("eq",G(measured,"/state"),C("independently-observed-partial-body")),L([
        ("creatorHiddenCompletion",program["body"]),
    ],R(schema=C("asterion.creator-character-hidden-body-attachment/1"),
        state=T(Q("eq",G(editable,"/state",C(None)),C("editable-original-bound-inferred-native-body")),
            C("editable-hidden-body-attachment-unaccepted"),C("unresolved-hidden-body-attachment")),
        measuredCompositionDigest=G(measured,"/bodyCompositionDigest"),completion=output,
        canonicalMutation=C(False),empiricalAcceptance=C(False))),
        R(schema=C("asterion.creator-character-hidden-body-attachment/1"),state=C("unresolved-no-available-measured-body"),
            measuredCompositionDigest=C(None),completion=C(None),canonicalMutation=C(False),empiricalAcceptance=C(False))),program["functions"]


def install_surface_completion(assembly, character, authorized):
    install_retained_composed_body(assembly, character, authorized)
    install_retained_reconstructed_rig(assembly, character, authorized)
    install_editable_reconstructed_body(assembly, character, authorized)
    source=character.get("nativeSurfaceCompletion")
    if source is None:
        return
    policy,witnesses,occlusion,capture,evidence=_prepare_surface_completion(source,character,authorized)
    texture,texture_captures=prepare_hidden_texture(source.get("hiddenTexture"),set(authorized),set(evidence),occlusion)
    if texture is not None:
        policy["hiddenTexture"]=texture
    prior=source.get("shapeReference")
    prior_handle=None
    if prior is not None:
        form=character.get("identity",{}).get("canonicalForm")
        if not isinstance(prior,dict) or prior.get("schema")!="asterion.character-owned-differential-surface-policy/1":
            fail("unscoped_character_shape_reference","A differential prior needs an exact same-form source grant")
        root,component=prior.get("evidenceRoot"),prior.get("component")
        reference_state=prior.get("registeredReferenceStateSha256")
        target_state=prior.get("registeredTargetStateSha256")
        handle=prior.get("witness")
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(root,str) or root not in authorized or root in evidence
                or occlusion is not None and root in (occlusion["evidenceRoot"],occlusion["originalDepthRoot"])
                or not isinstance(form,str) or not form or not isinstance(component,str) or not component
                or occlusion is not None and component!=occlusion["component"]
                or not isinstance(reference_state,str) or len(reference_state)!=64
                or any(k not in "0123456789abcdef" for k in reference_state)
                or not isinstance(target_state,str) or len(target_state)!=64
                or any(k not in "0123456789abcdef" for k in target_state)
                or occlusion is not None and target_state!=occlusion["registeredStateSha256"]
                or not isinstance(handle,dict) or any(not isinstance(handle.get(k),str) or not handle[k] for k in required)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_shape_reference","Pin authorized disjoint metric geometry, original form and component")
        displacement=finite(prior.get("maximumRegistrationCorrectionMetres"))
        minimum=prior.get("minimumIndependentChecksPerPatch")
        if displacement<=0 or type(minimum) is not int or not 1<=minimum<=policy["maximumVertices"]:
            fail("invalid_character_shape_reference","Set positive metric registration and independent validation scope")
        prior_handle={k:handle[k] for k in required+optional if handle.get(k) is not None}
        policy["shapeReference"]={"schema":prior["schema"],"evidenceRoot":root,"characterForm":form,"component":component,
            "registeredReferenceStateSha256":reference_state,"registeredTargetStateSha256":target_state,
            "maximumRegistrationCorrectionMetres":displacement,
            "minimumIndependentChecksPerPatch":minimum}
        chart=prior.get("chartRefinement")
        if chart is not None:
            schema="asterion.character-reference-chart-refinement-policy/1"
            counts=("maximumSourceVertices","maximumSourceFaces","maximumCandidatePairs")
            if (not isinstance(chart,dict)
                    or set(chart)!=set(counts)|{"schema","chartIdentity","maximumMetricProjectionUncertaintyMetres"}
                    or chart.get("schema")!=schema or not isinstance(chart.get("chartIdentity"),str)
                    or not chart["chartIdentity"].strip() or any(type(chart.get(k)) is not int or chart[k]<=0 for k in counts)
                    or finite(chart.get("maximumMetricProjectionUncertaintyMetres"))<=0):
                fail("invalid_character_shape_reference","Enroll exact source chart incidence, original chart identity and positive transport uncertainty")
            policy["shapeReference"]["chartRefinement"]={**chart}
        rigid=prior.get("rigidAlignment")
        metric=prior.get("metricAlignment")
        if rigid is not None and metric is not None:
            fail("invalid_character_shape_reference","Enroll only one original metric registration model")
        for field,alignment,schema in (
                ("rigidAlignment",rigid,"asterion.character-proper-rigid-differential-registration/1"),
                ("metricAlignment",metric,"asterion.character-positive-similarity-differential-registration/1")):
            if alignment is None:
                continue
            if not isinstance(alignment,dict) or alignment.get("schema")!=schema:
                fail("invalid_character_shape_reference","Enroll the actual same-form signed metric registration")
            fields=("normalizedEigenTolerance","minimumNormalizedEigenGap","maximumRotationRadians",
                "maximumTranslationMetres","maximumFitErrorMetres","maximumHeldoutErrorMetres")
            proved={key:finite(alignment.get(key)) for key in fields}
            if any(value<=0 for value in proved.values()) or proved["maximumRotationRadians"]>3.141592653589793 or proved["normalizedEigenTolerance"]>=1:
                fail("invalid_character_shape_reference","Set finite physically positive metric registration limits")
            if metric is not None:
                lower=finite(alignment.get("minimumIsotropicScale"))
                upper=finite(alignment.get("maximumIsotropicScale"))
                if not 0<lower<=upper:
                    fail("invalid_character_shape_reference","Set the positive ordered band for independently calibrated scale")
                proved.update(minimumIsotropicScale=lower,maximumIsotropicScale=upper)
            for key in ("maximumJacobiRotations","minimumIndependentAlignmentChecks"):
                if type(alignment.get(key)) is not int or alignment[key]<1:
                    fail("invalid_character_shape_reference","Set bounded work and independent metric registration support")
                proved[key]=alignment[key]
            if "minimumIndependentAlignmentCaptures" in alignment:
                captures=alignment["minimumIndependentAlignmentCaptures"]
                if type(captures) is not int or captures<1:
                    fail("invalid_character_shape_reference","Set a positive independent original capture count")
                proved["minimumIndependentAlignmentCaptures"]=captures
            policy["shapeReference"][field]={"schema":schema,**proved}
    body_handle=None
    pose_handle=None
    pose_inputs=[]
    pose_handles=[]
    collar_handles=None
    combined_handles=None
    prior_completion_handles=None
    attached_material_handles=None
    editable_rest_handles=None
    attachment=source.get("bodyAttachment")
    if attachment is not None:
        schema="asterion.character-hidden-body-attachment-policy/1"
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        handle=attachment.get("witness") if isinstance(attachment,dict) else None
        root=attachment.get("evidenceRoot") if isinstance(attachment,dict) else None
        pins=("candidateDigest","registeredPoseSha256","bareConfigurationSha256","registeredTargetStateSha256")
        if (not isinstance(attachment,dict) or attachment.get("schema")!=schema or occlusion is None
                or not isinstance(root,str) or root not in authorized or root in evidence
                or root in (occlusion["evidenceRoot"],occlusion["originalDepthRoot"],policy.get("shapeReference",{}).get("evidenceRoot"))
                or attachment.get("characterForm")!=occlusion["characterForm"]
                or attachment.get("component")!=occlusion["component"]
                or attachment.get("registeredTargetStateSha256")!=occlusion["registeredStateSha256"]
                or attachment.get("bodySurface") not in ("exact-measured-seam","unstitched-independently-observed")
                or any(not isinstance(attachment.get(k),str) or len(attachment[k])!=64
                    or any(v not in "0123456789abcdef" for v in attachment[k]) for k in pins)
                or not isinstance(handle,dict) or any(not isinstance(handle.get(k),str) or not handle[k] for k in required)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_hidden_body_attachment","Enroll exact prior measured body and same-form, same-target hidden-patch authority")
        bounded=_attachment_geometry(attachment.get("geometry"))
        body_handle={k:handle[k] for k in required+optional if handle.get(k) is not None}
        policy["bodyAttachment"]={k:attachment[k] for k in ("schema","evidenceRoot","characterForm","component","bodySurface",*pins)}
        policy["bodyAttachment"]["geometry"]=bounded
        dispute=attachment.get("disjointDisputeIsolation")
        if dispute is not None:
            fields={"schema","minimumOriginalDisputeSeparationMetres","maximumDirectedFaceBoxes"}
            if (attachment["bodySurface"]!="unstitched-independently-observed" or not isinstance(dispute,dict)
                    or set(dispute)!=fields or dispute["schema"]!="asterion.character-disjoint-measured-dispute-isolation/1"
                    or type(dispute["maximumDirectedFaceBoxes"]) is not int or not 1<=dispute["maximumDirectedFaceBoxes"]<=131072
                    or not 0<finite(dispute["minimumOriginalDisputeSeparationMetres"])<=1):
                fail("invalid_character_hidden_body_attachment","A local attachment in a disputed body requires exact signed original uncertainty and metric clearance")
            policy["bodyAttachment"]["disjointDisputeIsolation"]=dict(dispute)
        editable=attachment.get("editableBody")
        if editable is not None:
            policy["bodyAttachment"]["editableBody"]=_editable_geometry_policy(editable,bounded)
        retained_completions=attachment.get("priorHiddenCompletions")
        completion_roots=set()
        completion_objects=set()
        if retained_completions is not None:
            if (not isinstance(retained_completions,list) or not retained_completions
                    or len(retained_completions)>=bounded["maximumSourceParts"]):
                fail("invalid_character_hidden_completion_roster","Bound the number of separately retained independently verified charts")
            prior_completion_handles=[]
            admitted=[]
            digests=set()
            earlier=[body_handle,*witnesses.values()]
            earlier.extend(v for v in (prior_handle,) if v is not None)
            used_objects={tuple(v[k] for k in required) for v in earlier}
            for record in retained_completions:
                witness=record.get("witness") if isinstance(record,dict) else None
                original_root=record.get("evidenceRoot") if isinstance(record,dict) else None
                digest=record.get("completionDigest") if isinstance(record,dict) else None
                if (not isinstance(original_root,str) or original_root not in authorized
                        or original_root in completion_roots or original_root==root or original_root in evidence
                        or original_root in (occlusion["evidenceRoot"],occlusion["originalDepthRoot"])
                        or not isinstance(digest,str) or len(digest)!=64
                        or any(v not in "0123456789abcdef" for v in digest) or digest in digests
                        or not isinstance(witness,dict) or any(not isinstance(witness.get(k),str) or not witness[k] for k in required)
                        or witness["revision"]=="self" or not witness["object"].startswith(witness["namespace"]+":")
                        or tuple(witness[k] for k in required) in used_objects):
                    fail("unscoped_character_hidden_completion_roster","Require distinct authorized immutable prior native completion results")
                completion_roots.add(original_root);digests.add(digest)
                identity=tuple(witness[k] for k in required)
                used_objects.add(identity);completion_objects.add(identity)
                prior_completion_handles.append({k:witness[k] for k in required+optional if witness.get(k) is not None})
                admitted.append({"evidenceRoot":original_root,"completionDigest":digest})
            policy["bodyAttachment"]["priorHiddenCompletions"]=admitted
        pose=attachment.get("poseObservation")
        pose_bank=attachment.get("poseObservationBank")
        if pose is not None and pose_bank is not None:
            fail("unscoped_character_attached_body_pose","Choose one original or a separate signed bank for the same alternate body pose")
        if pose_bank is not None:
            if (not isinstance(pose_bank,dict) or set(pose_bank)!={"schema","originals","minimumIndependentSourcesPerVertex"}
                    or pose_bank["schema"]!="asterion.character-attached-body-pose-bank-policy/1"
                    or not isinstance(pose_bank["originals"],list) or not 2<=len(pose_bank["originals"])<=8
                    or type(pose_bank["minimumIndependentSourcesPerVertex"]) is not int
                    or not 1<=pose_bank["minimumIndependentSourcesPerVertex"]<=len(pose_bank["originals"])):
                fail("unscoped_character_attached_body_pose","Bound exact disjoint originals and minimum support for one registered alternate pose")
            pose_inputs=pose_bank["originals"]
        elif pose is not None:
            pose_inputs=[pose]
        if pose_inputs:
            pose_schema="asterion.character-attached-body-pose-policy/1"
            pose_pins=("sourceMediaSha256","registeredPoseSha256","observationDigest")
            capture_pins=policy.get("hiddenTexture",{}).get("capturePins",{})
            source_roots=set(evidence)|set(capture_pins)|completion_roots|{root,occlusion["evidenceRoot"],
                occlusion["originalDepthRoot"],policy.get("shapeReference",{}).get("evidenceRoot")}
            source_digests={occlusion["sha256"]}
            for capture_pin in capture_pins.values():
                for channel in ("color","depth"):
                    source_roots.add(capture_pin[channel]["sourceRoot"])
                    source_digests.add(capture_pin[channel]["sha256"])
            witness_ids=set(completion_objects)|{tuple(body_handle[k] for k in required)}
            witness_ids.update(tuple(v[k] for k in required) for v in witnesses.values())
            if prior_handle is not None:
                witness_ids.add(tuple(prior_handle[k] for k in required))
            pinned_pose=None
            admitted=[]
            for original in pose_inputs:
                pose_witness=original.get("witness") if isinstance(original,dict) else None
                pose_root=original.get("evidenceRoot") if isinstance(original,dict) else None
                if (not isinstance(original,dict) or original.get("schema")!=pose_schema or not isinstance(pose_root,str)
                        or pose_root not in authorized or pose_root in source_roots|source_digests
                        or any(not isinstance(original.get(k),str) or len(original[k])!=64
                            or any(v not in "0123456789abcdef" for v in original[k]) for k in pose_pins)
                        or original["registeredPoseSha256"]==attachment["registeredPoseSha256"]
                        or pinned_pose is not None and original["registeredPoseSha256"]!=pinned_pose
                        or original["sourceMediaSha256"] in source_digests|source_roots
                        or not isinstance(pose_witness,dict) or any(not isinstance(pose_witness.get(k),str) or not pose_witness[k] for k in required)
                        or pose_witness["revision"]=="self" or not pose_witness["object"].startswith(pose_witness["namespace"]+":")
                        or tuple(pose_witness[k] for k in required) in witness_ids):
                    fail("unscoped_character_attached_body_pose","Enroll distinct immutable originals of the same alternate pose on the exact measured rest body")
                error=finite(original.get("maximumPositionErrorMetres"))
                if not 0<error:
                    fail("invalid_character_attached_body_pose","Require an independently calibrated positive pose measurement error bound")
                pinned_pose=original["registeredPoseSha256"]
                pose_handles.append({k:pose_witness[k] for k in required+optional if pose_witness.get(k) is not None})
                admitted.append({**{k:original[k] for k in ("schema","evidenceRoot",*pose_pins)},"maximumPositionErrorMetres":error})
                source_roots.add(pose_root)
                source_digests.add(original["sourceMediaSha256"])
                witness_ids.add(tuple(pose_witness[k] for k in required))
            if pose_bank is not None:
                pose_handle=pose_handles
                policy["bodyAttachment"]["poseObservationBank"]={**{k:pose_bank[k] for k in ("schema","minimumIndependentSourcesPerVertex")},
                    "originals":admitted}
            else:
                pose_handle=pose_handles[0]
                policy["bodyAttachment"]["poseObservation"]=admitted[0]
        collar=attachment.get("registrationCollar")
        if collar is not None:
            collar_schema="asterion.character-measured-registration-collar-policy/1"
            heldout_min=collar.get("minimumInteriorChecksPerFace") if isinstance(collar,dict) else None
            heldout_max=collar.get("maximumCheckSamples") if isinstance(collar,dict) else None
            if (not isinstance(collar,dict) or collar.get("schema")!=collar_schema or type(heldout_min) is not int
                    or type(heldout_max) is not int or not 1<=heldout_min<=heldout_max<=1048576):
                fail("invalid_character_registration_collar","Bound independent interior observations on the actual measured collar")
            maximum_error=finite(collar.get("maximumHeldoutCoordinateErrorMetres"))
            if not 0<maximum_error:
                fail("invalid_character_registration_collar","Require a positive calibrated coordinate tolerance")
            used_roots=set(evidence)|completion_roots|{root,occlusion["evidenceRoot"],occlusion["originalDepthRoot"],
                policy.get("shapeReference",{}).get("evidenceRoot")}
            used_digests={occlusion["sha256"]}
            for capture_root,capture_pin in policy.get("hiddenTexture",{}).get("capturePins",{}).items():
                used_roots.add(capture_root)
                for channel in ("color","depth"):
                    used_roots.add(capture_pin[channel]["sourceRoot"])
                    used_digests.add(capture_pin[channel]["sha256"])
            for original in pose_inputs:
                used_roots.add(original["evidenceRoot"])
                used_digests.add(original["sourceMediaSha256"])
            witness_ids={tuple(body_handle[k] for k in required)}|completion_objects
            witness_ids.update(tuple(v[k] for k in required) for v in witnesses.values())
            witness_ids.update(tuple(v[k] for k in required) for v in [prior_handle,*pose_handles] if v is not None)
            collar_handles={}
            retained={"schema":collar_schema,"minimumInteriorChecksPerFace":heldout_min,
                "maximumCheckSamples":heldout_max,"maximumHeldoutCoordinateErrorMetres":maximum_error}
            for role in ("fit","heldout"):
                original=collar.get(role)
                witness=original.get("witness") if isinstance(original,dict) else None
                original_root=original.get("evidenceRoot") if isinstance(original,dict) else None
                digest_keys=("sourceMediaSha256","recordDigest")
                if (not isinstance(original,dict) or not isinstance(original_root,str) or original_root not in authorized
                        or original_root in used_roots or any(not isinstance(original.get(k),str) or len(original[k])!=64
                            or any(v not in "0123456789abcdef" for v in original[k]) for k in digest_keys)
                        or original["sourceMediaSha256"] in used_digests or not isinstance(witness,dict)
                        or any(not isinstance(witness.get(k),str) or not witness[k] for k in required)
                        or witness["revision"]=="self" or not witness["object"].startswith(witness["namespace"]+":")
                        or tuple(witness[k] for k in required) in witness_ids):
                    fail("unscoped_character_registration_collar","Fit and heldout collar records need distinct authorized original sources")
                used_roots.add(original_root)
                used_digests.add(original["sourceMediaSha256"])
                witness_ids.add(tuple(witness[k] for k in required))
                collar_handles[role]={k:witness[k] for k in required+optional if witness.get(k) is not None}
                retained[role]={k:original[k] for k in ("evidenceRoot",*digest_keys)}
            policy["bodyAttachment"]["registrationCollar"]=retained
        combined=attachment.get("rigPoseReadback")
        if combined is not None:
            schema="asterion.character-separately-enrolled-combined-rig-pose-policy/1"
            integer_limits=("maximumVertices","maximumFaces","maximumJoints","maximumInfluences","maximumComponents",
                "maximumPoses","maximumIterations","maximumPairChecks","maximumPolarIterations")
            numeric_limits=("minimumEdgeLength","minimumDoubleArea","minimumScale","maximumScale","weightTolerance",
                "quaternionTolerance","matrixTolerance","inverseTolerance","polarTolerance","solverTolerance","minimumEdgeRatio",
                "maximumEdgeRatio","minimumAreaRatio","maximumAreaRatio","maximumDualLinearDifference")
            skin=combined.get("skinPolicy") if isinstance(combined,dict) else None
            pairs=combined.get("maximumPosePairs") if isinstance(combined,dict) else None
            if (not isinstance(combined,dict) or combined.get("schema")!=schema or not isinstance(skin,dict)
                    or type(pairs) is not int or not 1<=pairs<=16777216 or any(type(skin.get(k)) is not int
                        or not 1<=skin[k]<=16777216 for k in integer_limits) or skin["maximumPoses"]<2):
                fail("invalid_character_combined_rig_pose","Bound the existing owned hierarchy, influence and posed-surface work")
            length_error=finite(combined.get("maximumCoordinateErrorMetres"))
            geometry_limits={k:finite(skin.get(k)) for k in numeric_limits}
            if not 0<length_error or any(v<0 or v==0 and k!="maximumDualLinearDifference" for k,v in geometry_limits.items()):
                fail("invalid_character_combined_rig_pose","Require calibrated pose and native rig tolerances")
            prior_roots=set(evidence)|completion_roots|{root,occlusion["evidenceRoot"],occlusion["originalDepthRoot"],
                policy.get("shapeReference",{}).get("evidenceRoot")}
            prior_media={occlusion["sha256"]}
            for capture_root,capture_pin in policy.get("hiddenTexture",{}).get("capturePins",{}).items():
                prior_roots.add(capture_root)
                for channel in ("color","depth"):
                    prior_roots.add(capture_pin[channel]["sourceRoot"])
                    prior_media.add(capture_pin[channel]["sha256"])
            earlier_handles=[body_handle,*witnesses.values()]
            earlier_handles.extend(v for v in [prior_handle,*pose_handles] if v is not None)
            for original in pose_inputs+([collar[k] for k in ("fit","heldout")] if collar is not None else []):
                prior_roots.add(original["evidenceRoot"])
                prior_media.add(original["sourceMediaSha256"])
            if collar_handles is not None:
                earlier_handles.extend(collar_handles.values())
            witness_ids={tuple(v[k] for k in required) for v in earlier_handles}|completion_objects
            combined_handles={}
            fitted={"schema":schema,"maximumCoordinateErrorMetres":length_error,"maximumPosePairs":pairs,
                "skinPolicy":{**{k:skin[k] for k in integer_limits},**geometry_limits}}
            sweep=combined.get("sweep")
            if sweep is not None:
                sweep_limits={"maximumObservationSamples":256,"maximumRequestedSamples":64,
                    "maximumCells":65536,"maximumSubdivisionDepth":24,"maximumPairs":16777216,
                    "maximumSampleGapMicroseconds":2**53-1}
                if (not isinstance(sweep,dict) or any(type(sweep.get(k)) is not int or not 1<=sweep[k]<=maximum
                        for k,maximum in sweep_limits.items())):
                    fail("invalid_character_combined_rig_sweep","Bound original sample gaps, retained vertices, sweep work and output independently")
            equipment=combined.get("carriedEquipment")
            roster=combined.get("carriedEquipmentRoster")
            if equipment is not None and roster is not None:
                fail("invalid_character_carried_equipment","Select one original element authority or one complete independent equipment roster")
            equipment_limits={"maximumVertices":524288,"maximumFaces":1048576,"maximumPairs":16777216}
            def enroll_element(element):
                if (not isinstance(element,dict) or element.get("kind") not in ("clothing","equipment","weapons")
                        or not isinstance(element.get("name"),str)
                        or any(type(element.get(k)) is not int or not 1<=element[k]<=maximum
                               for k,maximum in equipment_limits.items())):
                    fail("invalid_character_carried_equipment","Select existing independently owned equipment and bound its directed pose verification")
                collection=character.get(element["kind"],{})
                asset=collection.get(element["name"],{}) if isinstance(collection,dict) else {}
                identity=asset.get("elementIdentity") if isinstance(asset,dict) else None
                if not isinstance(identity,str) or not 0<len(identity)<=256:
                    fail("invalid_character_carried_equipment","An actual existing Character-owned equipment identity is required")
                equipment_error=finite(element.get("maximumCoordinateErrorMetres"))
                matrix_error=finite(element.get("maximumOrthogonalityError"))
                if not 0<equipment_error or not 0<matrix_error<=1e-5:
                    fail("invalid_character_carried_equipment","Require calibrated metric error and a proper rigid mount")
                result={"elementIdentity":identity,"kind":element["kind"],
                    "maximumCoordinateErrorMetres":equipment_error,"maximumOrthogonalityError":matrix_error,
                    **{k:element[k] for k in equipment_limits}}
                roles={"equipmentGeometry":"local","equipmentFit":"fit","equipmentHeldout":"heldout"}
                if element.get("sweep") is not None:
                    if sweep is None:
                        fail("invalid_character_carried_equipment","A timed equipment original also needs an independently enrolled body trajectory")
                    roles["equipmentSweep"]="sweep"
                return result,roles
            def enroll_original(original, role, handles, admitted):
                witness=original.get("witness") if isinstance(original,dict) else None
                original_root=original.get("evidenceRoot") if isinstance(original,dict) else None
                digest_keys=("sourceMediaSha256","recordDigest")
                if (not isinstance(original,dict) or not isinstance(original_root,str) or original_root not in authorized
                        or original_root in prior_roots or any(not isinstance(original.get(k),str) or len(original[k])!=64
                            or any(v not in "0123456789abcdef" for v in original[k]) for k in digest_keys)
                        or original["sourceMediaSha256"] in prior_media or not isinstance(witness,dict)
                        or any(not isinstance(witness.get(k),str) or not witness[k] for k in required)
                        or witness["revision"]=="self" or not witness["object"].startswith(witness["namespace"]+":")
                        or tuple(witness[k] for k in required) in witness_ids):
                    fail("unscoped_character_combined_rig_pose","Require separate pinned original fit and heldout files for the assembled anatomy and equipment")
                prior_roots.add(original_root)
                prior_media.add(original["sourceMediaSha256"])
                witness_ids.add(tuple(witness[k] for k in required))
                handles[role]={k:witness[k] for k in required+optional if witness.get(k) is not None}
                admitted[role]={k:original[k] for k in ("evidenceRoot",*digest_keys)}
            roles=("fit","heldout")+(("sweep",) if sweep is not None else ())
            for role in roles:
                enroll_original(combined.get(role),role,combined_handles,fitted)
            prior_rig=combined.get("measuredRigExtension")
            if prior_rig is not None:
                root_name=prior_rig.get("evidenceRoot") if isinstance(prior_rig,dict) else None
                witness=prior_rig.get("witness") if isinstance(prior_rig,dict) else None
                pins=("resultDigest","rigCatalogDigest")
                if (not isinstance(prior_rig,dict) or prior_rig.get("schema")!="asterion.character-retained-measured-rig-extension/1"
                        or not isinstance(root_name,str) or root_name not in authorized or root_name in prior_roots
                        or any(not isinstance(prior_rig.get(k),str) or len(prior_rig[k])!=64
                            or any(ch not in "0123456789abcdef" for ch in prior_rig[k]) for k in pins)
                        or not isinstance(witness,dict) or any(not isinstance(witness.get(k),str) or not witness[k] for k in required)
                        or witness["revision"]=="self" or not witness["object"].startswith(witness["namespace"]+":")
                        or tuple(witness[k] for k in required) in witness_ids
                        or type(prior_rig.get("maximumIterations")) is not int or not 1<=prior_rig["maximumIterations"]<=65536):
                    fail("unscoped_character_inferred_rig_extension","Bind the exact separately retained original measured body rig and its catalog")
                seam_error=finite(prior_rig.get("maximumSharedMeasuredWeightDifference"))
                residual=finite(prior_rig.get("maximumExtensionResidual"))
                if not 0<seam_error<=geometry_limits["weightTolerance"] or not 0<residual<=0.01:
                    fail("invalid_character_inferred_rig_extension","Set original seam agreement and bounded inferred weight residual")
                fitted["measuredRigExtension"]={key:prior_rig[key] for key in ("schema","evidenceRoot",*pins,"maximumIterations")}
                fitted["measuredRigExtension"].update(maximumSharedMeasuredWeightDifference=seam_error,maximumExtensionResidual=residual)
                combined_handles["measuredRigExtension"]={k:witness[k] for k in required+optional if witness.get(k) is not None}
                prior_roots.add(root_name);witness_ids.add(tuple(witness[k] for k in required))
            if sweep is not None:
                fitted["sweep"].update({k:sweep[k] for k in sweep_limits})
            if equipment is not None:
                fitted["carriedEquipment"],equipment_roles=enroll_element(equipment)
                for role,key in equipment_roles.items():
                    enroll_original(equipment.get(key),role,combined_handles,fitted)
            if roster is not None:
                roster_schema="asterion.character-separately-enrolled-carried-equipment-roster/1"
                if (not isinstance(roster,dict) or roster.get("schema")!=roster_schema
                        or not isinstance(roster.get("elements"),list) or not roster["elements"]
                        or any(type(roster.get(k)) is not int or not 1<=roster[k]<=maximum
                               for k,maximum in equipment_limits.items())):
                    fail("invalid_character_carried_equipment","Bound actual complete independent equipment roster geometry and simultaneous shell work")
                if len(roster["elements"])*3>roster["maximumVertices"] or len(roster["elements"])>roster["maximumFaces"]:
                    fail("invalid_character_carried_equipment","The complete element roster exceeds its aggregate native geometry grant")
                identities=set();handles=[];admitted=[]
                for element in roster["elements"]:
                    limits,element_roles=enroll_element(element)
                    identity=limits["elementIdentity"]
                    if identity in identities:
                        fail("invalid_character_carried_equipment","The complete independent equipment roster repeats a canonical element identity")
                    identities.add(identity)
                    entry={"carriedEquipment":limits};pins={}
                    for role,key in element_roles.items():
                        enroll_original(element.get(key),role,pins,entry)
                    handles.append(pins);admitted.append(entry)
                fitted["carriedEquipmentRoster"]={"schema":roster_schema,
                    **{k:roster[k] for k in equipment_limits},"elements":admitted}
                combined_handles["carriedEquipmentRoster"]=handles
            policy["bodyAttachment"]["rigPoseReadback"]=fitted
            if attachment.get("materialReplay") is not None:
                material,attached_material_handles=prepare_attached_body_appearance(attachment["materialReplay"],
                    policy["bodyAttachment"],authorized,prior_roots|prior_media,witness_ids)
                material["minimumAxialDepthMetres"]=occlusion["minimumAxialDepthMetres"]
                policy["bodyAttachment"]["materialReplay"]=material
        elif attachment.get("materialReplay") is not None:
            fail("unscoped_character_attached_body_material","Independent posed material replay requires actual combined native rig verification")
        if editable is not None and editable.get("restAppearance") is not None:
            raw=editable["restAppearance"]
            if not isinstance(raw,dict) or raw.get("schema")!="asterion.character-direct-measured-bare-body-appearance-policy/1":
                fail("unscoped_character_editable_reconstruction","Editable rest material uses its own acquired same-pose bare-body fit and held-out originals")
            occupied=set(evidence)|completion_roots|{root,occlusion["evidenceRoot"],occlusion["originalDepthRoot"],occlusion["sha256"]}
            taken_handles=set()
            def collect(record):
                if isinstance(record,dict):
                    if all(key in record for key in required):
                        taken_handles.add(tuple(record[k] for k in required))
                    for key,value in record.items():
                        if key in ("evidenceRoot","sourceRoot","sourceWork","sha256","sourceMediaSha256","fitFieldEvidenceRoot","retainedFieldRoot"):
                            if isinstance(value,str):
                                occupied.add(value)
                        elif isinstance(value,(dict,list)):
                            collect(value)
                elif isinstance(record,list):
                    for row in record:
                        collect(row)
            collect({**policy,"witnessHandles":list(witnesses.values()),"bodyHandles":[item for item in (
                body_handle,prior_handle,capture,texture_captures,pose_handle,collar_handles,combined_handles,
                prior_completion_handles,attached_material_handles) if item is not None]})
            spec,editable_rest_handles=prepare_direct_body_appearance(raw,policy["bodyAttachment"],authorized,occupied)
            for view in editable_rest_handles["captures"]:
                for lane in ("witness","color","depth"):
                    key=tuple(view[lane][field] for field in required)
                    if key in taken_handles:
                        fail("unscoped_character_editable_reconstruction","Editable diffuse must read separately enrolled original records and raw channels")
                    taken_handles.add(key)
            spec["minimumAxialDepthMetres"]=occlusion["minimumAxialDepthMetres"]
            policy["bodyAttachment"]["editableBody"]["restAppearance"]=spec
    assembly.program("character.surface.complete",completion_program(policy,witnesses,capture,texture_captures,prior_handle,body_handle,pose_handle,collar_handles,combined_handles,prior_completion_handles,attached_material_handles,editable_rest_handles),
        ordinary_contract("character","surface-complete",["request"],["state","canonicalMutation","representation","diagnostics","sourceAuthority"]))
