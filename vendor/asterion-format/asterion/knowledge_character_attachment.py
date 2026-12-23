"""Reopen a rigid, measured Character mounting without merging its native element."""
import math

from .knowledge_character import native_mesh_functions
from .knowledge_providers import (
    A, At, Both, C, Call, Filter, Fold, G, I, L, Len, List, Map, Merge, Program, Q, R, Require, T, V,
    Z, fail, finite, ordinary_contract,
)
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


_SCHEMA = "asterion.character-rigid-attachment-policy/1"


def prepare_rigid_attachments(source, character, representations, authorized, objects):
    if source is None:
        return None
    if not isinstance(source, dict) or source.get("schema") != _SCHEMA:
        fail("unscoped_character_attachment", "Independent rigid reconnection needs actual evidence and native Character assets")

    def label(value):
        if not isinstance(value, str) or not 1 <= len(value) <= 256:
            fail("unscoped_character_attachment", "Require an actual scoped Character, element, frame or source identity")
        return value

    def sha(value):
        if not isinstance(value, str) or len(value) != 64 or any(c not in "0123456789abcdef" for c in value):
            fail("unscoped_character_attachment", "Signed pose, reference geometry and measured originals require exact SHA-256 values")
        return value

    def natural(record, field, lo, hi):
        value = record.get(field)
        if type(value) is not int or not lo <= value <= hi:
            fail("invalid_character_attachment", "Rigid attachment needs explicit bounded native inputs", field=field)
        return value

    def positive(record, field, maximum):
        value = finite(record.get(field))
        if not 0 < value <= maximum:
            fail("invalid_character_attachment", "Rigid attachment needs an explicit calibrated metric tolerance", field=field)
        return value

    def pin(value):
        required = ("namespace", "revision", "object")
        optional = ("lease", "lease_epoch", "generation", "selector", "binding")
        if (not isinstance(value,dict) or any(not isinstance(value.get(key),str) or not value[key] for key in required)
                or value["revision"]=="self" or not value["object"].startswith(value["namespace"]+":")):
            fail("unscoped_character_attachment", "Use immutable exact native signed calibration and independent verification records")
        return {key:value[key] for key in required+optional if value.get(key) is not None}

    form = label(character.get("identity", {}).get("canonicalForm"))
    body = label(representations.get("model"))
    body_descriptor = objects.get(body, {}).get("payload", {})
    body_frame = label(body_descriptor.get("frame"))
    if body_descriptor.get("units")!="m":
        fail("unscoped_character_attachment", "The actual independently operative Character body must have a metric world frame")

    cases = source.get("cases")
    maximum = natural(source, "maximumCases", 1, 128)
    if not isinstance(cases, dict) or not 1 <= len(cases) <= maximum:
        fail("unscoped_character_attachment", "Enroll actual independent fit and holdout captures for each precise attachment pose")
    out = {}
    for case_name, case in cases.items():
        name = label(case_name)
        if not isinstance(case, dict) or case.get("elementKind") not in ("clothing", "weapons", "equipment"):
            fail("unscoped_character_attachment", "Only an existing separately owned K01 element can be reconnected")
        kind, element_name = case["elementKind"], label(case.get("elementName"))
        element = character.get(kind, {}).get(element_name)
        if not isinstance(element, dict):
            fail("unscoped_character_attachment", "Attachment does not originate a new Character element identity")
        element_id = label(element.get("elementIdentity"))
        representation = label(representations.get(f"{kind}/{element_name}/3d"))
        if representation == body:
            fail("unscoped_character_attachment", "The element cannot be the protected Character body")
        asset_descriptor = objects.get(representation,{}).get("payload",{})
        element_frame = label(asset_descriptor.get("frame"))
        if asset_descriptor.get("units")!="m":
            fail("unscoped_character_attachment", "The isolated source element must have an independently authored metric frame")
        if any(asset_descriptor.get(field) for field in ("weights","skinWeights","joint_indices","joints","skeleton",
                "morphTargets","morph_targets","morphWeights","morph_weights")) or asset_descriptor.get("skin") is not None:
            fail("unscoped_character_attachment", "Do not replace an operative articulated, skinned or morphing element with a rigid mounting")

        mount_part=case.get("bodyMountPart")
        if not isinstance(mount_part,dict) or set(mount_part)!={"node","mesh","primitive"}:
            fail("unscoped_character_attachment", "Enroll the actual protected body mounting primitive by source incidence")
        mount_part={field:natural(mount_part,field,0,2**31-1) for field in ("node","mesh","primitive")}
        body_source=sha(case.get("bodyGlbSourceSha256"))
        geometry=sha(case.get("elementGeometryDigest"))
        pose=sha(case.get("poseDigest"))
        if len({body_source, geometry, pose})!=3:
            fail("unscoped_character_attachment", "Keep exact rig content, isolated local geometry and pose as separate authorities")
        values = {
            "id":name, "characterForm":form, "bodyObject":body, "bodyFrame":body_frame, "elementObject":representation,
            "elementFrame":element_frame, "elementIdentity":element_id, "bodyGlbSourceSha256":body_source,
            "elementGeometryDigest":geometry, "poseDigest":pose, "bodyMountPart":mount_part,
            "maximumHeldoutAnchors":natural(case,"maximumHeldoutAnchors",3,256),
            "minimumHeldoutAnchors":natural(case,"minimumHeldoutAnchors",3,256),
            "maximumElementVertices":natural(case,"maximumElementVertices",3,1_000_000),
            "maximumCalibrationMetres":positive(case,"maximumCalibrationMetres",0.1),
            "minimumFitBaselineMetres":positive(case,"minimumFitBaselineMetres",100.),
            "minimumFitTriangleHeightMetres":positive(case,"minimumFitTriangleHeightMetres",100.),
            "minimumHeldoutDistanceFromFitMetres":positive(case,"minimumHeldoutDistanceFromFitMetres",100.),
            "minimumHeldoutPairSeparationMetres":positive(case,"minimumHeldoutPairSeparationMetres",100.),
            "minimumHeldoutOutOfPlaneMetres":positive(case,"minimumHeldoutOutOfPlaneMetres",100.),
            "maximumFitMetres":positive(case,"maximumFitMetres",0.1),
            "maximumHeldoutMetres":positive(case,"maximumHeldoutMetres",0.1),
            "maximumAbsoluteCoordinateMetres":positive(case,"maximumAbsoluteCoordinateMetres",10000.),
            "maximumOrthogonalityError":positive(case,"maximumOrthogonalityError",1e-5),
            "maximumBarycentricSumError":positive(case,"maximumBarycentricSumError",1e-9),
        }
        # Conservative binary64 conditioning allowance for checked local
        # and body coordinates, two normalized baselines and frame products.
        scale=values["maximumAbsoluteCoordinateMetres"]
        length=min(values["minimumFitBaselineMetres"],values["minimumFitTriangleHeightMetres"])
        values["numericAllowanceMetres"]=4096*math.ulp(1.)*(1+scale)*(1+scale/length)
        if (values["minimumHeldoutAnchors"]>values["maximumHeldoutAnchors"]
                or values["maximumCalibrationMetres"]+values["numericAllowanceMetres"]>=min(values["maximumFitMetres"],values["maximumHeldoutMetres"])
                or values["minimumFitBaselineMetres"]<=2*values["maximumFitMetres"]
                or values["minimumFitTriangleHeightMetres"]<=2*values["maximumFitMetres"]
                or values["minimumHeldoutOutOfPlaneMetres"]<=2*values["maximumHeldoutMetres"]
                or min(values["minimumHeldoutDistanceFromFitMetres"],values["minimumHeldoutPairSeparationMetres"])<=2*values["maximumHeldoutMetres"]):
            fail("invalid_character_attachment", "Demand independently measurable orientation and fit/heldout error above the actual measurement floor")
        pair_used=set()
        for role in ("fit","heldout"):
            capture=case.get(role)
            if not isinstance(capture,dict):
                fail("unscoped_character_attachment", "Every mount requires actual physical fit evidence and separate held-out observations")
            root=label(capture.get("evidenceRoot"))
            media=sha(capture.get("sourceMediaSha256"))
            handle=pin(capture.get("witness"))
            exact=(handle["namespace"],handle["revision"],handle["object"])
            if root not in authorized or {root,media,exact}&pair_used or media in (body_source,geometry,pose):
                fail("unscoped_character_attachment", "Fit and independent validation may not reuse exact measurement roots, original bytes or native handles")
            pair_used.update((root,media,exact))
            values[role]={"evidenceRoot":root,"sourceMediaSha256":media,"witness":handle}
        out[name]=values
    return out


def _digest(domain, value):
    return {"op":"digest","domain":domain,"value":value}


def compile_rigid_attachment(cases, asset_operation, pose_operation):
    """Compile proper rigid point registration plus withheld-metric verification."""
    functions=native_mesh_functions("attachment.mesh")
    native=lambda suffix,*args:Call("attachment.mesh."+suffix,*args)
    own=lambda suffix,*args:Call("attachment."+suffix,*args)
    define=lambda name,args,body:functions.update({"attachment."+name:{"parameters":args,"body":body}})
    case,input_record,root,entry,anchor,body,element=map(V,("case","capture","expected","entry","anchor","body","element"))
    add=lambda a,b:Map(C([0,1,2]),A("add",At(a,V("axis")),At(b,V("axis"))),"axis")
    subtract=lambda a,b:native("sub",a,b)
    norm=lambda a:native("norm",a)
    distance=lambda a,b:norm(subtract(a,b))
    dot=lambda a,b:native("dot",a,b)
    cross=lambda a,b:native("cross",a,b)
    bounded=lambda point:Both(Q("eq",Len(point),C(3)),Q("eq",Len(Filter(point,
        Q("le",A("abs",V("item")),G(case,"/maximumAbsoluteCoordinateMetres")))),C(3)))
    empty=lambda value:T(Q("eq",value,C(None)),C(True),Q("eq",Len(value),C(0)))
    local_anchors=G(input_record,"/anchors")
    line=G(input_record,"/captureLineage")
    def capture_fields():
        return Both(Q("eq",G(input_record,"/schema",C(None)),C("asterion.character-metric-rigid-attachment-observations/1")),
            Q("eq",G(input_record,"/role",C(None)),V("role")),Q("eq",G(input_record,"/evidenceRoot",C(None)),G(root,"/evidenceRoot")),
            Q("eq",G(input_record,"/sourceMediaSha256",C(None)),G(root,"/sourceMediaSha256")),
            Q("eq",G(input_record,"/characterForm",C(None)),G(case,"/characterForm")),
            *[Q("eq",G(input_record,"/"+key,C(None)),G(case,"/"+key)) for key in ("bodyObject","bodyFrame","elementObject",
                "elementFrame","elementIdentity","bodyGlbSourceSha256","elementGeometryDigest","poseDigest")],
            Q("eq",G(input_record,"/units",C(None)),C("m")),
            Q("in",G(input_record,"/epistemic",C(None)),C(["measured-metric","triangulated-from-registered-first-hit"])),
            Q("gt",Len(G(input_record,"/sourceWork")),C(0)),Q("le",Len(G(input_record,"/sourceWork")),C(256)),
            Q("gt",Len(line),C(0)),Q("le",Len(line),C(64)),
            Q("eq",Len({"op":"unique","value":line}),Len(line)),Q("eq",Len(Filter(line,
                Both(Q("gt",Len(V("item")),C(0)),Q("le",Len(V("item")),C(256))))),Len(line)),
            T(Q("eq",V("role"),C("fit")),Q("eq",Len(local_anchors),C(3)),
                Both(Q("ge",Len(local_anchors),G(case,"/minimumHeldoutAnchors")),
                     Q("le",Len(local_anchors),G(case,"/maximumHeldoutAnchors")))),
            Q("eq",Len({"op":"unique","value":Map(local_anchors,G(V("item"),"/id"))}),Len(local_anchors)),
            Q("eq",Len({"op":"unique","value":Map(local_anchors,G(V("item"),"/elementLocator"))}),Len(local_anchors)))
    handle=G(root,"/witness")
    define("read",["expected","case","role"],L([
        ("reply",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const("/payload"))}),
        ("capture",G(At(Require(Both(G(V("reply"),"/complete"),Q("eq",Len(G(V("reply"),"/records")),C(1))),
            G(V("reply"),"/records"),"exact-signed-K01-attachment-capture"),C(0)),"/value")),
    ],Require(capture_fields(),input_record,"exact-captured-metric-mount-in-this-pose-and-independent-element")))

    selector=G(anchor,"/bodyPart")
    part=V("part")
    located=native("anchor",part,G(anchor,"/bodyLocator"),G(case,"/maximumBarycentricSumError"))
    matches=Filter(G(body,"/parts"),Both(*[Q("eq",G(V("part"),"/"+key),G(selector,"/"+key)) for key in ("node","mesh","primitive")]),"part")
    define("body-anchor",["anchor","body","case"],L([
        ("matches",matches),
        ("part",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"precise-posed-body-node-mesh-primitive"),C(0))),
    ],Require(Both(Q("eq",G(part,"/frame"),G(case,"/bodyFrame")),Q("eq",selector,G(case,"/bodyMountPart"))),
        located,"exact-metric-posed-and-enrolled-body-mounting-primitive")))
    define("element-anchor",["anchor","element","case"],native("anchor",element,G(anchor,"/elementLocator"),G(case,"/maximumBarycentricSumError")))
    measured=G(anchor,"/worldPosition")
    uncertainty=G(anchor,"/maximumPositionErrorMetres")
    metrology=Both(Q("gt",Len(G(anchor,"/id")),C(0)),bounded(measured),
        Q("gt",uncertainty,C(0.)),Q("le",uncertainty,G(case,"/maximumCalibrationMetres")),
        Q("eq",G(anchor,"/visibility",C(None)),C("observed-registered-metric")))
    define("fit-input",["anchor","body","element","case"],L([
        ("metric",Require(metrology,measured,"actual-fit-controlled-metric-anchor")),
        ("bodyPosition",own("body-anchor",anchor,body,case)),
        ("elementPosition",own("element-anchor",anchor,element,case)),
        ("residual",A("add",distance(V("bodyPosition"),V("metric")),uncertainty,G(case,"/numericAllowanceMetres"))),
    ],Require(Both(bounded(V("bodyPosition")),bounded(V("elementPosition")),Q("le",V("residual"),G(case,"/maximumFitMetres"))),
        R(id=G(anchor,"/id"),body=V("bodyPosition"),element=V("elementPosition"),measurement=V("metric"),
            uncertainty=uncertainty,bodyObservationError=V("residual"),bodyPart=selector,
            bodyLocator=G(anchor,"/bodyLocator"),elementLocator=G(anchor,"/elementLocator")),
        "actual-posed-body-agrees-with-registered-fit-observation")))

    points=V("points")
    define("unit-frame",["points","case"],L([
        ("origin",At(points,C(0))),
        ("u",subtract(At(points,C(1)),V("origin"))),
        ("v",subtract(At(points,C(2)),V("origin"))),
        ("baseline",norm(V("u"))),
        ("x",Require(Q("ge",V("baseline"),G(case,"/minimumFitBaselineMetres")),native("unit",V("u")),"well-conditioned-metric-attachment-baseline")),
        ("altitude",cross(V("x"),V("v"))),
        ("z",Require(Q("ge",norm(V("altitude")),G(case,"/minimumFitTriangleHeightMetres")),native("unit",V("altitude")),"non-collinear-metric-mounting")),
        ("y",cross(V("z"),V("x"))),
    ],R(origin=V("origin"),axes=List(V("x"),V("y"),V("z")))))
    matrix=V("matrix")
    xyz=C([0,1,2])
    define("rotate",["matrix","point"],Map(matrix,dot(V("item"),V("point"))))
    source_frame,target_frame=map(V,("sourceFrame","targetFrame"))
    local_basis=G(source_frame,"/axes")
    world_basis=G(target_frame,"/axes")
    rotate=Map(xyz,Map(xyz,Fold(xyz,C(0.),A("add",V("acc"),
        A("mul",At(At(world_basis,V("item")),V("row")),At(At(local_basis,V("item")),V("column"))))),"column"),"row")
    row=V("row");col=V("column")
    ortho=Q("eq",Len(Filter(xyz,Q("eq",Len(Filter(xyz,Q("le",A("abs",A("sub",
        dot(At(matrix,row),At(matrix,col)),T(Q("eq",row,col),C(1.),C(0.)))),G(case,"/maximumOrthogonalityError")),"column")),C(3)),"row")),C(3))
    det=dot(At(matrix,C(0)),cross(At(matrix,C(1)),At(matrix,C(2))))
    proper=Both(ortho,Q("le",A("abs",A("sub",det,C(1.))),G(case,"/maximumOrthogonalityError")))
    define("registration",["sourceFrame","targetFrame","case"],L([
        ("matrix",rotate),
        ("shift",subtract(G(target_frame,"/origin"),own("rotate",matrix,G(source_frame,"/origin")))),
    ],Require(proper,R(rotation=matrix,translation=V("shift"),determinant=det,
        affine=List(*[{"op":"concat","args":[At(matrix,C(i)),List(At(V("shift"),C(i)))]} for i in range(3)],C([0.,0.,0.,1.]))),
        "proper-rigid-transform-no-reflection-scale-or-stretch")))
    xform=V("mapping")
    def mapped(point):
        return add(own("rotate",G(xform,"/rotation"),point),G(xform,"/translation"))
    define("check-fit",["entry","mapping","case"],L([
        ("predicted",mapped(G(entry,"/element"))),
        ("againstBody",A("add",distance(V("predicted"),G(entry,"/body")),G(case,"/numericAllowanceMetres"))),
        ("againstMeasure",A("add",distance(V("predicted"),G(entry,"/measurement")),G(entry,"/uncertainty"),G(case,"/numericAllowanceMetres"))),
    ],Merge(entry,R(registered=V("predicted"),geometricError=V("againstBody"),metricError=V("againstMeasure"),
        valid=Both(Q("le",V("againstBody"),G(case,"/maximumFitMetres")),Q("le",V("againstMeasure"),G(case,"/maximumFitMetres")))))))
    keepaway=Filter(V("fit"),Q("lt",distance(V("local"),G(V("item"),"/element")),G(case,"/minimumHeldoutDistanceFromFitMetres")))
    define("check-heldout",["anchor","element","mapping","fit","sourceFrame","case"],L([
        ("metric",Require(metrology,measured,"actual-withheld-controlled-metric-anchor")),
        ("local",own("element-anchor",anchor,element,case)),
        ("newAnchor",Require(Both(bounded(V("local")),Q("eq",Len(keepaway),C(0))),C(True),"separate-heldout-element-support-not-fit-sites")),
        ("predicted",mapped(V("local"))),
        ("residual",A("add",distance(V("predicted"),V("metric")),uncertainty,G(case,"/numericAllowanceMetres"))),
        ("outOfPlane",A("abs",dot(subtract(V("local"),G(source_frame,"/origin")),At(G(source_frame,"/axes"),C(2))))),
    ],R(id=G(anchor,"/id"),elementLocator=G(anchor,"/elementLocator"),local=V("local"),registered=V("predicted"),
        metricObservation=V("metric"),metricErrorBoundMetres=V("residual"),distanceFromFitPlaneMetres=V("outOfPlane"),
        valid=Q("le",V("residual"),G(case,"/maximumHeldoutMetres")))))

    fit,held=map(V,("fitCapture","heldoutCapture"))
    fit_line,held_line=G(fit,"/captureLineage"),G(held,"/captureLineage")
    independent=Both(Q("ne",G(fit,"/sourceWork"),G(held,"/sourceWork")),
        Q("eq",Len(Filter(held_line,Q("in",V("item"),fit_line))),C(0)),
        Q("ne",G(fit,"/sourceMediaSha256"),G(held,"/sourceMediaSha256")),
        Q("eq",_digest("K01-rigid-mount-pose/v1",G(fit,"/pose")),G(case,"/poseDigest")))
    runtime_asset=V("elementCall")
    runtime_body=V("bodyCall")
    reference=_digest("K01-rigid-mount-element-geometry/v1",R(vertices=G(element,"/vertices"),faces=G(element,"/faces"),
        frame=G(element,"/frame"),units=G(element,"/units")))
    no_articulation=[empty(G(element,"/"+field,C(None))) for field in ("weights","skinWeights","joint_indices","joints","skeleton",
        "morphTargets","morph_targets","morphWeights","morph_weights")]
    all_valid=lambda rows:Q("eq",Len(Filter(rows,G(V("item"),"/valid"))),Len(rows))
    case_assets=Both(Q("eq",G(runtime_body,"/valid"),C(True)),Q("eq",G(G(runtime_body,"/source"),"/object"),G(case,"/bodyObject")),
        Q("eq",G(G(runtime_asset,"/source"),"/object"),G(case,"/elementObject")),
        Q("eq",G(G(runtime_body,"/source"),"/namespace"),G(G(runtime_asset,"/source"),"/namespace")),
        Q("eq",G(G(runtime_body,"/source"),"/revision"),G(G(runtime_asset,"/source"),"/revision")),
        Q("eq",G(body,"/sourceSha256",C(None)),G(case,"/bodyGlbSourceSha256")),
        Q("eq",G(body,"/frame"),G(case,"/bodyFrame")),Q("eq",G(element,"/frame"),G(case,"/elementFrame")),
        Q("eq",G(element,"/units"),C("m")),Q("eq",G(runtime_asset,"/bodyRequired"),C(False)),
        Q("eq",G(element,"/skin",C(None)),C(None)),
        Q("le",Len(G(element,"/vertices")),G(case,"/maximumElementVertices")),Q("eq",reference,G(case,"/elementGeometryDigest")), *no_articulation)
    invoke=lambda operation,inputs:G({"op":"native.invoke","request":R(operation=C(operation),revision=C("self"),inputs=inputs)},"/result")
    heldout_sites=Map(V("heldoutResults"),G(V("item"),"/local"))
    surround=V("heldoutSites")
    admissible_distance=Q("ge",distance(V("pointA"),V("pointB")),G(case,"/minimumHeldoutPairSeparationMetres"))
    supported_site=Q("eq",Len(Filter(surround,admissible_distance,"pointB")),
        Z("sub",Len(surround),C(1)))
    distinct_sites=Q("eq",Len(Filter(surround,supported_site,"pointA")),Len(surround))
    measured_orientation=Q("gt",Len(Filter(V("heldoutResults"),
        Q("ge",G(V("item"),"/distanceFromFitPlaneMetres"),G(case,"/minimumHeldoutOutOfPlaneMetres")))),C(0))
    source_receipt=lambda role:R(evidenceRoot=G(case,f"/{role}/evidenceRoot"),sourceMediaSha256=G(case,f"/{role}/sourceMediaSha256"),
        signedRecord=R(**{key:G(case,f"/{role}/witness/{key}") for key in ("namespace","revision","object")}))
    return Program(L([
        ("case",At(C(cases),I("/attachment"))),
        ("fitCapture",own("read",G(case,"/fit"),case,C("fit"))),
        ("heldoutCapture",own("read",G(case,"/heldout"),case,C("heldout"))),
        ("partition",Require(independent,C(True),"actual-independent-fit-and-heldout-attachment-sources-and-signed-pose")),
        ("bodyCall",invoke(pose_operation,R(mesh=G(case,"/bodyObject"),pose=G(fit,"/pose")))),
        ("elementCall",invoke(asset_operation,R(element=G(case,"/elementIdentity"),dimension=C("3d")))),
        ("body",G(runtime_body,"/native")),("element",G(runtime_asset,"/native")),
        ("assets",Require(case_assets,C(True),"actual-independent-rigid-element-and-protected-posed-body-source")),
        ("fit",Map(G(fit,"/anchors"),own("fit-input",V("item"),body,element,case))),
        ("sourceFrame",own("unit-frame",Map(V("fit"),G(V("item"),"/element")),case)),
        ("targetFrame",own("unit-frame",Map(V("fit"),G(V("item"),"/body")),case)),
        ("mapping",own("registration",source_frame,target_frame,case)),
        ("fitResults",Map(V("fit"),own("check-fit",V("item"),xform,case))),
        ("heldoutResults",Map(G(held,"/anchors"),own("check-heldout",V("item"),element,xform,V("fit"),source_frame,case))),
        ("heldoutSites",heldout_sites),
        ("supported",Both(all_valid(V("fitResults")),all_valid(V("heldoutResults")),distinct_sites,measured_orientation)),
    ],R(state=T(V("supported"),C("independently-supported-rigid-attachment-candidate"),C("unresolved-independent-attachment-evidence")),
        attachment=G(case,"/id"),body=R(source=G(runtime_body,"/source"),frame=G(case,"/bodyFrame"),pose=G(fit,"/pose"),
            poseDigest=G(case,"/poseDigest"),mountingPrimitive=G(case,"/bodyMountPart")),
        element=R(source=G(runtime_asset,"/source"),identity=G(case,"/elementIdentity"),localFrame=G(case,"/elementFrame"),
            geometryDigest=G(case,"/elementGeometryDigest")),
        placement=T(V("supported"),R(matrix=G(xform,"/affine"),matrixConvention=C("row-major"),
            localFrame=G(case,"/elementFrame"),worldFrame=G(case,"/bodyFrame"),units=C("m"),determinant=G(xform,"/determinant")),C(None)),
        placedElement=T(V("supported"),Merge(element,R(transform=G(xform,"/affine"),matrixConvention=C("row-major"),
            frame=G(case,"/bodyFrame"),sourceLocalFrame=G(case,"/elementFrame"),operation=C("rigid-attachment-transform-from-unchanged-local-geometry"))),C(None)),
        heldout=V("heldoutResults"),fit=V("fitResults"),
        evidence=R(fit=source_receipt("fit"),heldout=source_receipt("heldout"),independentSourceWorks=C(True),
            numericAllowanceMetres=G(case,"/numericAllowanceMetres")),
        bodyRequiredForIsolatedElement=C(False),bodyGeometryRetainedSeparately=C(True),receiverTrainingRequired=C(False),
        attachmentCollisionVerified=C(False),canonicalMutation=C(False))),functions)


def install_rigid_attachment(assembly,character,representations,authorized):
    cases=prepare_rigid_attachments(character.get("nativeRigidAttachments"),character,representations,authorized,assembly.records["objects"])
    if cases is None:
        return
    element=assembly.operation("character.element")
    pose=assembly.operation("character.pose-glb")
    assembly.program("character.attach-rigid-element",compile_rigid_attachment(cases,element,pose),
        ordinary_contract("character","attach-rigid-element",["attachment"],
            ["state","attachment","body","element","placement","placedElement","heldout","fit","evidence",
             "bodyRequiredForIsolatedElement","bodyGeometryRetainedSeparately","receiverTrainingRequired","attachmentCollisionVerified","canonicalMutation"],
            nullable=["placement","placedElement"]),
        dependencies=sorted({element,pose,*[case["bodyObject"] for case in cases.values()],*[case["elementObject"] for case in cases.values()]}))
