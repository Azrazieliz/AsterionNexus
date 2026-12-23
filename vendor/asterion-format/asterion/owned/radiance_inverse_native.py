"""E02-owned original-observation fitting and retained physical alternatives.

This is a calibrated spatial production route. The separate image-native
generator remains usable without measured cameras, spectral materials or a
metric scene. An acquired proposal head constructs the actual variable scene
and its editable physical parameters; original pixels drive the subsequent
bounded inverse transport, rather than a description of a desired fit.
"""
from __future__ import annotations

import math
from copy import deepcopy
from .contracts import OwnedFault
from .resolver_native import object_schema
from .radiance_native import physical_schema
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require
from .production_native import native_invocation,native_result,uuid_functions,value_functions,resource_functions,scoped_request,bounded_image_projection
from .construction_native import native_functions,range_ as Range


def inverse_profile(value):
    counts=("maximumHypotheses","maximumParameters","maximumDirections","maximumRounds","maximumEvaluations","maximumStageSteps",
        "maximumDirectStages","maximumTargets","maximumConstraints","maximumConstraintTerms","maximumPathBytes","maximumViews",
        "maximumMeasurements","maximumObservationPixels","minimumViewMeasurements","maximumCalibrationBytes","tokenCapacity")
    positive=("initialStep","minimumStep","contraction","huberDelta","maximumFitRms","maximumHeldOutRms","maximumMonteCarloVarianceRatio")
    nonnegative=("minimumImprovement","equivalenceLoss")
    if not isinstance(value,dict) or set(value)!=set(counts)|set(positive)|set(nonnegative)|{"decodePolicy"}:
        raise OwnedFault("invalid_resource_profile","Inverse transport requires all actual bounded construction, evidence and search controls")
    if any(type(value[key]) is not int or value[key]<=0 for key in counts):
        raise OwnedFault("invalid_resource_profile","Inverse transport extents must be explicit positive integers")
    if any(type(value[key]) not in (int,float) or not math.isfinite(value[key]) or value[key]<=0 for key in positive) or any(
        type(value[key]) not in (int,float) or not math.isfinite(value[key]) or value[key]<0 for key in nonnegative):
        raise OwnedFault("invalid_resource_profile","Inverse transport needs actual finite physical and numerical tolerances")
    if not value["minimumStep"]<=value["initialStep"]<=1 or value["contraction"]>=1 or value["maximumViews"]<2 or not isinstance(value["decodePolicy"],str) or not value["decodePolicy"]:
        raise OwnedFault("invalid_resource_profile","Inverse fitting needs disjoint original views and a contracting bounded search")
    return deepcopy(value)


def radiometric_calibration(value,transport,evidence):
    required={"schema","id","evidence","wavelengthsNm","quadratureWeightsNm","sensorResponse","encoding","sensorToLinear",
        "blackOffset","readNoiseVariance","shotNoiseCoefficient","minimumVariance","clippedLow","clippedHigh"}
    if not isinstance(value,dict) or set(value)!=required or value["schema"]!="asterion.radiometric-calibration/1" or not isinstance(value["id"],str) or not value["id"] or not isinstance(value["evidence"],list) or not value["evidence"] or any(not isinstance(root,str) or not root for root in value["evidence"]) or not set(value["evidence"])<=set(evidence):
        raise OwnedFault("unavailable_calibration","The actual radiometric sensor/noise policy must retain its authorized acquired evidence")
    if any(value[key]!=transport[key] for key in ("wavelengthsNm","quadratureWeightsNm","sensorResponse")):
        raise OwnedFault("incompatible_calibration","The original sensor calibration differs from the actual forward spectral transport")
    if value["encoding"] not in ("linear","sRGB"):
        raise OwnedFault("incompatible_calibration","This calibrated route needs a supported declared source transfer function")
    triples=[value[key] for key in ("blackOffset","readNoiseVariance","shotNoiseCoefficient")]
    if not isinstance(value["sensorToLinear"],list) or len(value["sensorToLinear"])!=3:
        raise OwnedFault("invalid_calibration","The actual sensor transform has three output channels")
    triples+=value["sensorToLinear"]
    if any(not isinstance(row,list) or len(row)!=3 or any(type(n) not in (int,float) or not math.isfinite(n) for n in row) for row in triples):
        raise OwnedFault("invalid_calibration","Complete finite sensor transform and noise coefficients are required")
    if any(n<0 for key in ("readNoiseVariance","shotNoiseCoefficient") for n in value[key]) or type(value["minimumVariance"]) not in (int,float) or not math.isfinite(value["minimumVariance"]) or value["minimumVariance"]<=0:
        raise OwnedFault("invalid_calibration","Actual observation variance cannot be absent or negative")
    if any(type(value[key]) not in (int,float) or not math.isfinite(value[key]) for key in ("clippedLow","clippedHigh")) or not 0<=value["clippedLow"]<value["clippedHigh"]<=1:
        raise OwnedFault("invalid_calibration","Actual calibrated source clipping interval")
    return deepcopy(value)


def acquired_radiometric_calibration(assets,transport,evidence,item,budget):
    """Use the exact measured candidate artifact during an authorized revision.

    The evidence resolver has already checked source bytes and the host grant.
    This adapter never publishes a calibration: the ordinary private candidate
    materializer, independent verifier and expected-head publication remain
    the only promotion path. An internal fitted residual is not a witness.
    """
    root=assets.get("radiometric_calibration_candidate_root")
    if root is None:
        return radiometric_calibration(assets["radiometric_calibration"],transport,evidence),None
    if not isinstance(root,str) or root not in evidence or root not in item.evidence_roots:
        raise OwnedFault("unavailable_calibration","Select the actual authorized retained calibration-candidate artifact")
    if not item.expected_revision or "radiometric_calibration" not in item.obligations:
        raise OwnedFault("unaccepted_calibration","Calibration revision requires the actual expected head and an independent radiometric_calibration witness")
    row=evidence[root]
    if row.get("mime") not in ("application/json","application/asterion-native+json"):
        raise OwnedFault("invalid_calibration","Measured candidate requires actual bounded native JSON evidence")
    try:
        if row.get("mime")=="application/json":
            import json
            candidate=json.loads(row["text"])
        else:
            candidate=row["native"]
    except (ValueError,TypeError,KeyError) as error:
        raise OwnedFault("invalid_calibration","Actual measured calibration-candidate bytes are unavailable") from error
    if not isinstance(candidate,dict) or candidate.get("schema")!="asterion.sensor-calibration-candidate/1" or candidate.get("canonicalWrite") is not False or candidate.get("conditionalResidualChecksPassed") is not True:
        raise OwnedFault("unaccepted_calibration","Only an actual conditionally admissible measured candidate may enter revision construction")
    asset=radiometric_calibration(candidate.get("calibration"),transport,evidence)
    declared=assets.get("radiometric_calibration")
    if declared is not None and declared!=asset:
        raise OwnedFault("conflicting_calibration","A caller-supplied calibration cannot replace the exact measured candidate")
    metrics=candidate.get("metrics")
    policy=candidate.get("fitPolicy")
    limits={"fitResponseRms":"maximumFitResponseRms","heldResponseRms":"maximumHeldResponseRms",
        "fitNoiseRms":"maximumFitNoiseRms","heldNoiseRms":"maximumHeldNoiseRms"}
    if not isinstance(metrics,list) or len(metrics)!=3 or not isinstance(policy,dict):
        raise OwnedFault("invalid_calibration","Complete measured three-channel fit and held-out statistics are mandatory")
    for result in metrics:
        budget.charge(work=1)
        if not isinstance(result,dict):
            raise OwnedFault("invalid_calibration","Actual measured channel residual record")
        for field,limit in limits.items():
            value,maximum=result.get(field),policy.get(limit)
            if type(value) not in (int,float) or type(maximum) not in (int,float) or not math.isfinite(value) or not math.isfinite(maximum) or not 0<=value<=maximum or maximum<=0:
                raise OwnedFault("unaccepted_calibration","Measured candidate residual violates its declared admission policy",metric=field)
    observations=candidate.get("observations")
    if not isinstance(observations,list) or len(observations)<8:
        raise OwnedFault("unavailable_calibration","Actual registered and disjoint source-work measurements are required")
    fit,held,digests=set(),set(),set()
    available_hashes={record["sha256"] for key,record in evidence.items() if key in asset["evidence"] and isinstance(record.get("sha256"),str)}
    for observation in observations:
        budget.charge(work=1)
        if not isinstance(observation,dict) or observation.get("partition") not in ("fit","held-out") or not isinstance(observation.get("sourceWork"),str) or not observation["sourceWork"]:
            raise OwnedFault("invalid_calibration","Actual source-work observation and partition identity required")
        sources=observation.get("sourceDigests")
        if not isinstance(sources,list) or len(sources)!=2 or any(not isinstance(value,str) or value not in available_hashes for value in sources) or sources[0]==sources[1] or set(sources)&digests:
            raise OwnedFault("conflicting_calibration","Candidate repeat captures must bind unique actual authorized source bytes")
        digests.update(sources)
        (fit if observation["partition"]=="fit" else held).add(observation["sourceWork"])
        if any(observation.get(key) not in asset["evidence"] for key in ("referenceEvidence","conditionEvidence")):
            raise OwnedFault("unavailable_calibration","Measured reference and capture conditions must remain in the acquired evidence")
    if len(fit)<4 or len(held)<4 or fit&held:
        raise OwnedFault("conflicting_calibration","Measured fit and held-out source works must be disjoint")
    document=candidate.get("document")
    if not isinstance(document,dict) or document.get("sha256") not in available_hashes:
        raise OwnedFault("unavailable_calibration","The measured spectral reference document is not retained in the authorized evidence")
    return asset,{"candidateRoot":root,"candidateSha256":row["sha256"],"calibrationId":asset["id"],
        "previousRevision":item.expected_revision,"fitSourceWorks":sorted(fit),"heldOutSourceWorks":sorted(held),
        "requiredIndependentObligation":"radiometric_calibration","conditionalResidualChecksPassed":True,
        "independentAcceptance":"pending","canonicalWrite":False}

def inverse_schema(profile,physical_limits,spectral_count):
    return inverse_proposal_schema(inverse_profile(profile),physical_limits,spectral_count)


def inverse_proposal_schema(p,physical_limits,spectral_count):
    """Value grammar only. Never assume transport or calibration for a proposal.

    A fit still requires inverse_profile(), the acquired sensor policy,
    immutable original observations and its independent held-out evidence.
    """
    physical=physical_schema(physical_limits,spectral_count)["properties"]
    scalar={"type":"number","maxDigits":24};positive={**scalar,"exclusiveMinimum":0}
    integer={"type":"integer","minimum":0,"maxDigits":20};path={"type":"string","minLength":1,"maxLength":p["maximumPathBytes"]}
    arr=lambda row,n,minimum=0:{"type":"array","items":row,"minItems":minimum,"maxItems":n}
    target=object_schema({"path":path,"scale":scalar,"offset":scalar})
    parameter=object_schema({"id":path,"value":scalar,"lower":scalar,"upper":scalar,"targets":arr(target,p["maximumTargets"],1)})
    constraint_base={"relation":{"enum":["eq","le","ge"]},"target":scalar,"tolerance":{**scalar,"minimum":0}}
    linear=object_schema({**constraint_base,"kind":{"const":"linear"},"constant":scalar,
        "terms":arr(object_schema({"parameter":{**integer,"maximum":p["maximumParameters"]-1},"coefficient":scalar}),p["maximumConstraintTerms"])})
    distance=object_schema({**constraint_base,"kind":{"const":"distance"},"left":arr(path,3,3),"right":arr(path,3,3)})
    return object_schema({"native":object_schema({"scene":physical["scene"],"cameras":arr(physical["camera"],p["maximumViews"],2),
        "exposures":arr(positive,p["maximumViews"],2),"unobserved":physical["unobserved"]}),
        "parameters":arr(parameter,p["maximumParameters"]),"directions":arr(arr(scalar,p["maximumParameters"]),p["maximumDirections"]),
        "constraints":arr({"oneOf":[linear,distance]},p["maximumConstraints"])})


def _replace_inputs(value,replacement):
    if isinstance(value,list):return [_replace_inputs(item,replacement) for item in value]
    if not isinstance(value,dict) or value.get("op")=="const":return value
    if value.get("op")=="input":return G(replacement,value["path"]) if value.get("path") else replacement
    return {key:_replace_inputs(item,replacement) for key,item in value.items()}


def inverse_program(namespace,plan,operations):
    from .visual_knowledge_native import visual_knowledge_functions
    p=inverse_profile(plan["inverse_profile"]);entries={key:operations[name] for key,name in plan["entries"].items()}
    required={"context","construction_labels","construction_fields","physical_source","inverse_context_decode","inverse_original_decode",
        "inverse_calibration_decode","inverse_scene","inverse_fit","transport","physical_export"}
    if not required<=entries.keys():raise OwnedFault("incomplete_plan","Inverse reconstruction lacks actual observation, owned proposal, fit, transport or output mechanisms")
    task=plan.get("continuation_protocol")=="asterion.continuation/1"
    if not plan.get("checkpoint_input") or task and not plan.get("mechanism_identity"):
        raise OwnedFault("incomplete_plan","Inverse construction requires the actual retained forward-transport checkpoint role")
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**native_functions(namespace,plan,entries),**visual_knowledge_functions()}
    functions["inverse.request"]={"parameters":[],"body":I("/request") if task else I("")}
    if task:
        original=I("/request")
        functions["inverse.request"]["body"]=Merge(original,R(**{key:T(Q("eq",G(original,"/"+key,C(None)),C(None)),C(value),G(original,"/"+key))
            for key,value in plan["request_defaults"].items()}))
    request=Call("inverse.request")
    calibration=G(request,"/calibration",C(None))
    functions["inverse.calibration"]={"parameters":[],"body":T(Q("ne",calibration,C(None)),R(value=calibration,source=C(None)),L([
        ("handles",G(request,"/nativeInputs/calibration",C([]))),
        ("handle",Require(Q("eq",Len(V("handles")),C(1)),At(V("handles"),C(0)),"one-actual-source-calibration-document")),
        ("raw",Call("read_resource",V("handle"))),
        ("decoded",G(native_invocation(namespace,entries["inverse_calibration_decode"],R(bytes=G(V("raw"),"/bytes"))),"/result"))],
        R(value=G(V("decoded"),"/value"),source=R(handle=V("handle"),sha256=G(V("decoded"),"/sourceSha256"))))) }
    source_count=plan["physical_context_count"];native_count=plan["context_shape"][1]+plan["construction_profile"]["nodes"]
    no_context=C({"shape":[1,source_count,plan["context_width"]],"values":[0.]*(source_count*plan["context_width"])})
    # Resolve the original immutable resource and its presentation extent.
    # Held-out images supply no acquired proposal features; the tiny probe is
    # only an authenticated source/extent read, not an optimization operand.
    width,height=plan["extent"][1],plan["extent"][0]
    min_=lambda a,b:T(Q("lt",a,b),a,b)
    ceildiv=lambda n,d:Z("div",Z("add",n,C(d-1)),C(d))
    full=V("fullExtent")
    row=V("row")
    origin=G(row,"/origin")
    extent=G(row,"/extent")
    valid_window=Both(Q("eq",Len(origin),C(2)),Q("eq",Len(extent),C(2)),
        Q("ge",At(origin,C(0)),C(0)),Q("ge",At(origin,C(1)),C(0)),
        Q("gt",At(extent,C(0)),C(0)),Q("gt",At(extent,C(1)),C(0)),
        Q("le",At(extent,C(0)),C(width)),Q("le",At(extent,C(1)),C(height)),
        Q("le",Z("add",At(origin,C(0)),At(extent,C(0))),At(full,C(0))),
        Q("le",Z("add",At(origin,C(1)),At(extent,C(1))),At(full,C(1))))
    # No automatic downsampling or concealed measurement selection. When all
    # original pixels fit the admitted measurement budget, form a complete
    # disjoint exact tile partition. Otherwise require declared original windows.
    all_windows=Map(Range(Z("mul",ceildiv(At(full,C(0)),width),ceildiv(At(full,C(1)),height))),L([
        ("x",Z("mul",Z("rem",V("item"),ceildiv(At(full,C(0)),width)),C(width))),
        ("y",Z("mul",Z("div",V("item"),ceildiv(At(full,C(0)),width)),C(height)))],
        R(origin=List(V("x"),V("y")),extent=List(min_(C(width),Z("sub",At(full,C(0)),V("x"))),
            min_(C(height),Z("sub",At(full,C(1)),V("y")))),mask=C(None))))
    local_width=At(extent,C(0));local_height=At(extent,C(1))
    window_body=L([
        ("decoded",bounded_image_projection(V("handle"),plan,extent=extent,channels=4,
            maximum_pixels=plan["maximum_source_pixels"],exact_origin=origin)),
        ("source",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("view"),"/sourceSha256")),
            Q("eq",G(V("decoded"),"/native/width"),At(full,C(0))),Q("eq",G(V("decoded"),"/native/height"),At(full,C(1))),
            Q("eq",G(V("decoded"),"/sourcePixels/sampleFormat"),C("uint16-expanded-rgba")),
            Q("eq",G(V("decoded"),"/sourcePixels/shape"),List(C(1),C(4),local_height,local_width))),
            G(V("decoded"),"/sourcePixels/values"),"exact-unresampled-original-sensor-codes")),
        ("pixels",Z("mul",local_width,local_height)),
        ("metadata",R(sourceBitDepth=G(V("decoded"),"/native/sourceBitDepth"),srgbIntent=G(V("decoded"),"/native/srgbIntent"),
            otherColorMetadata=G(V("decoded"),"/native/otherColorMetadata"),iccProfileSha256=G(V("decoded"),"/native/iccProfileSha256",C(None)),pngColorSha256=G(V("decoded"),"/native/pngColorSha256",C(None)))),
        ("colorAdmission",Require(Either(Both(Q("eq",G(V("metadata"),"/otherColorMetadata"),C(False)),Q("eq",G(V("metadata"),"/iccProfileSha256"),C(None)),Q("eq",G(V("metadata"),"/pngColorSha256"),C(None))),Both(
            Q("eq",G(V("view"),"/sourceColorMetadata",C(None)),V("metadata")),
            Q("in",G(V("view"),"/colorCalibrationEvidence",C(None)),C(plan["radiometric_calibration"]["evidence"])))),
            C(True),"nontrivial-original-color-metadata-needs-explicit-acquired-calibration-binding")),
        ("mask",G(row,"/mask",C(None))),
        ("mask",T(Q("eq",V("mask"),C(None)),Map(Range(V("pixels")),C(True)),
            Require(Q("eq",Len(V("mask")),V("pixels")),V("mask"),"exact-local-original-observation-mask"))),
        ("globalMask",G(V("view"),"/mask",C(None))),
        ("globalMask",T(Q("eq",V("globalMask"),C(None)),C(None),
            Require(Q("eq",Len(V("globalMask")),Z("mul",At(full,C(0)),At(full,C(1)))),V("globalMask"),"complete-original-view-mask")))],
        R(origin=origin,sourceSha256=G(V("decoded"),"/sourceSha256"),sourceColorMetadata=V("metadata"),
          pixels=R(shape=List(C(1),C(3),local_height,local_width),sampleFormat=C("uint16-expanded-rgb"),
            values=Map(Range(Z("mul",V("pixels"),C(3))),At(V("source"),V("item")))),
          mask=Map(Range(V("pixels")),Both(At(V("mask"),V("item")),
            T(Q("eq",V("globalMask"),C(None)),C(True),At(V("globalMask"),Z("add",
                Z("mul",Z("add",At(origin,C(1)),Z("div",V("item"),local_width)),At(full,C(0))),
                Z("add",At(origin,C(0)),Z("rem",V("item"),local_width))))),
            Q("eq",At(V("source"),Z("add",Z("mul",C(3),V("pixels")),V("item"))),C(65535))))))
    functions["inverse.window"]={"parameters":["handle","view","fullExtent","row"],"body":window_body}
    info={"op":"native.query","request":scoped_request(V("handle"),operation=C("resourceInfo"),id=G(V("handle"),"/object"))}
    observe=L([
        ("info",G(info,"/info")),
        ("matches",Filter(G(V("calibration"),"/views"),Q("eq",G(V("item"),"/sourceSha256"),G(V("info"),"/sha256")))),
        ("view",Require(Q("eq",Len(V("matches")),C(1)),At(V("matches"),C(0)),"exact-original-digest-calibration-correspondence")),
        ("held_out",Q("eq",G(V("view"),"/partition"),C("held-out"))),
        ("measured",Require(Either({"op":"not","value":V("held_out")},Both(Q("ne",G(V("view"),"/camera",C(None)),C(None)),Q("ne",G(V("view"),"/exposure",C(None)),C(None)))),C(True),
            "held-out-originals-need-independent-camera-and-exposure-calibration")),
        # Only fit originals contribute learned scene/material features.
        # Their PNG reference tensor retains native sample precision; exact
        # measurement windows below still carry raw codes independently.
        ("probe",T(V("held_out"),bounded_image_projection(V("handle"),plan,extent=[1,1]),
            bounded_image_projection(V("handle"),plan,full_sample_precision=True))),
        ("fullExtent",Require(Q("eq",G(V("probe"),"/sourceSha256"),G(V("view"),"/sourceSha256")),
            List(G(V("probe"),"/native/width"),G(V("probe"),"/native/height")),"authenticated-original-oriented-sensor-extent")),
        ("extentAdmission",Require(Either(Q("eq",G(V("view"),"/sourceExtent",C(None)),C(None)),Q("eq",G(V("view"),"/sourceExtent"),full)),
            C(True),"calibration-original-sensor-extent-mismatch")),
        ("windows",G(V("view"),"/windows",C(None))),
        ("windows",T(Q("eq",V("windows"),C(None)),Require(Q("le",Z("mul",At(full,C(0)),At(full,C(1))),C(p["maximumObservationPixels"])),
            all_windows,"large-original-needs-declared-independent-exact-sensor-windows"),V("windows"))),
        ("windows",Require(Both(Q("gt",Len(V("windows")),C(0)),
            Q("eq",Len(Filter(V("windows"),valid_window,"row")),Len(V("windows"))),
            Q("le",Fold(V("windows"),C(0),Z("add",V("acc"),Z("mul",At(G(V("item"),"/extent"),C(0)),At(G(V("item"),"/extent"),C(1))))),C(p["maximumObservationPixels"]))),
            V("windows"),"bounded-complete-actual-original-sensor-window-selection")),
        ("samples",Map(V("windows"),Call("inverse.window",V("handle"),V("view"),full,V("item")))),
        ("context",T(V("held_out"),no_context,G(native_invocation(namespace,entries["physical_source"],
            R(media=G(V("probe"),"/pixels"))),"/result/outputs/context")))],
        R(observation=R(windows=V("samples"),fullExtent=full,sourceSha256=G(V("probe"),"/sourceSha256"),
            source=V("handle"),partition=G(V("view"),"/partition"),calibrationId=G(V("calibration"),"/calibrationId"),
            sourceBound=C(True),resampled=C(False),sourceMetadata=G(V("probe"),"/native"),
            camera=G(V("view"),"/camera",C(None)),exposure=G(V("view"),"/exposure",C(None))),
          context=V("context"),mask=Map(Range(C(source_count)),T(V("held_out"),C(0.),C(1.)))))
    functions["inverse.observe"]={"parameters":["handle","calibration"],"body":observe}
    functions["inverse.bind-hypothesis"]={"parameters":["hypothesis","observations"],"body":L([
        ("native",G(V("hypothesis"),"/native")),
        ("cameras",Map(Range(Len(V("observations"))),T(Q("eq",G(At(V("observations"),V("item")),"/camera"),C(None)),
            At(G(V("native"),"/cameras"),V("item")),G(At(V("observations"),V("item")),"/camera")))),
        ("exposures",Map(Range(Len(V("observations"))),T(Q("eq",G(At(V("observations"),V("item")),"/exposure"),C(None)),
            At(G(V("native"),"/exposures"),V("item")),G(At(V("observations"),V("item")),"/exposure"))))],
        Merge(V("hypothesis"),R(native=Merge(V("native"),R(cameras=V("cameras"),exposures=V("exposures"))),
            constraints=Concat(G(V("hypothesis"),"/constraints"),G(request,"/physicalConstraints",C([]))))))}
    flat=lambda value:Fold(value,C([]),Concat(V("acc"),V("item")))
    prepared=L([
        ("calibration",Call("inverse.calibration")),
        ("document",Require(Both(Q("eq",G(V("calibration"),"/value/schema"),C("asterion.radiometric-observations/1")),
            Q("eq",G(V("calibration"),"/value/calibrationId"),C(plan["radiometric_calibration"]["id"]))),G(V("calibration"),"/value"),"actual-acquired-sensor-calibration-selection")),
        ("handles",G(request,"/nativeInputs/source",C([]))),
        ("count",Require(Both(Q("ge",Len(V("handles")),C(2)),Q("le",Len(V("handles")),C(p["maximumViews"])),
            Q("eq",Len(V("handles")),Len(G(V("document"),"/views")))),Len(V("handles")),"complete-bounded-disjoint-original-calibration-selection")),
        ("sources",Map(V("handles"),Call("inverse.observe",V("item"),V("document")))),
        ("observations",Map(V("sources"),G(V("item"),"/observation"))),
        ("encoded",G(native_invocation(namespace,entries["context"],R(text=G(request,"/instruction"))),"/result")),
        ("visual_knowledge",Call("visual.knowledge",request)),
        ("knowledgeAdmission",Require(Both(Q("eq",G(V("visual_knowledge"),"/drawing"),C(None)),Q("eq",G(V("visual_knowledge"),"/physical"),C(None))),
            C(True),"inverse-fit-requires-actual-hypotheses-not-an-unbound-direct-scene")),
        ("construction_context",Call("construction.context",R(source=G(V("visual_knowledge"),"/native"),calibration=R(calibrationId=G(V("document"),"/calibrationId"),views=Map(V("observations"),
            R(sourceSha256=T(Q("eq",G(V("item"),"/partition"),C("fit")),G(V("item"),"/sourceSha256"),C(None)),
                partition=G(V("item"),"/partition"),camera=G(V("item"),"/camera"),exposure=G(V("item"),"/exposure"))))),
            G(V("encoded"),"/context"),G(V("encoded"),"/mask"))),
        ("image_fields",Map(Range(C(p["maximumViews"])),T(Q("lt",V("item"),V("count")),G(At(V("sources"),V("item")),"/context/values"),G(no_context,"/values")))),
        ("image_masks",Map(Range(C(p["maximumViews"])),T(Q("lt",V("item"),V("count")),G(At(V("sources"),V("item")),"/mask"),C([0.]*source_count)))),
        ("decoded",T(Q("eq",G(request,"/initialHypotheses",C(None)),C(None)),G(native_invocation(namespace,entries["inverse_scene"],R(
            context_tensor=R(shape=C([1,native_count+source_count*p["maximumViews"],plan["context_width"]]),
                values=Concat(G(V("construction_context"),"/context/values"),flat(V("image_fields")))),
            context_mask=R(shape=C([1,1,1,native_count+source_count*p["maximumViews"]]),
                values=Concat(G(V("construction_context"),"/mask/values"),flat(V("image_masks")))))),"/result"),
            R(complete=C(True),values=Map(G(request,"/initialHypotheses"),R(value=V("item")))))),
        ("proposals",Require(Both(G(V("decoded"),"/complete"),Q("gt",Len(G(V("decoded"),"/values")),C(0)),Q("le",Len(G(V("decoded"),"/values")),C(p["maximumHypotheses"]))),
            G(V("decoded"),"/values"),"complete-bounded-actual-inverse-hypotheses")),
        ("hypotheses",Map(V("proposals"),Call("inverse.bind-hypothesis",G(V("item"),"/value"),V("observations")))),
        ("fixed",flat(Map(Range(V("count")),Concat(T(Q("eq",G(At(V("observations"),V("item")),"/camera"),C(None)),C([]),List(At(C(["/cameras/"+str(i) for i in range(p["maximumViews"])]),V("item")))),
            T(Q("eq",G(At(V("observations"),V("item")),"/exposure"),C(None)),C([]),List(At(C(["/exposures/"+str(i) for i in range(p["maximumViews"])]),V("item")))))))),
        ("seed",{"op":"digest","domain":"owned-E02-inverse-transport","bytes":True,"value":R(seed=G(request,"/seed"),revision=G(request,"/revision"))})],
        R(hypotheses=V("hypotheses"),observations=V("observations"),protectedPaths=Concat(G(request,"/protectedPaths",C([])),V("fixed")),
            calibrationDocument=V("calibration"),nativeConstruction=G(V("construction_context"),"/retained"),knowledgeCooperation=G(V("visual_knowledge"),"/retained"),seed=V("seed")))
    functions["inverse.prepare"]={"parameters":[],"body":prepared}
    functions["inverse.fit"]={"parameters":["prepared","state"],"body":G(native_invocation(namespace,entries["inverse_fit"],R(
        hypotheses=G(V("prepared"),"/hypotheses"),observations=G(V("prepared"),"/observations"),protectedPaths=G(V("prepared"),"/protectedPaths"),
        seed=G(V("prepared"),"/seed"),state=V("state"))),"/result")}
    selected=At(G(V("fit"),"/result/alternatives"),G(V("fit"),"/result/selected"))
    functions["inverse.render"]={"parameters":["prepared","fit","checkpoint"],"body":L([
        ("selected",selected),
        ("camera",T(Q("eq",G(request,"/outputCamera",C(None)),C(None)),At(G(V("selected"),"/native/cameras"),C(0)),G(request,"/outputCamera")))],
        G(native_invocation(namespace,entries["transport"],R(scene=G(V("selected"),"/native/scene"),camera=V("camera"),extent=C([plan["extent"][1],plan["extent"][0]]),
            seed=G(V("prepared"),"/seed"),**{plan["checkpoint_input"]:V("checkpoint")})),"/result"))}
    linear=A("max",C(0.),V("sample"))
    tone=T(Q("eq",G(request,"/toneMapping"),C("linear")),linear,Require(Q("eq",G(request,"/toneMapping"),C("reinhard")),A("div",linear,A("add",C(1.),linear)),"explicit-physical-display-transfer"))
    functions["inverse.display"]={"parameters":["sample"],"body":L([("linear",tone)],T(Q("le",V("linear"),C(0.0031308)),A("mul",V("linear"),C(12.92)),
        A("sub",A("mul",C(1.055),A("pow",V("linear"),C(1/2.4))),C(0.055))))}
    pixels=plan["extent"][0]*plan["extent"][1]
    functions["inverse.sensor"]={"parameters":["rendered","element"],"body":L([
        ("channel",Z("div",V("element"),C(pixels))),("pixel",Z("rem",V("element"),C(pixels))),
        ("sensor",Fold(Range(C(3)),C(0.),A("add",V("acc"),A("mul",At(At(C(plan["radiometric_calibration"]["sensorToLinear"]),V("channel")),V("item")),
            At(G(V("rendered"),"/radiance/values"),Z("add",Z("mul",V("item"),C(pixels)),V("pixel")))))))],
        Call("inverse.display",A("add",At(C(plan["radiometric_calibration"]["blackOffset"]),V("channel")),A("mul",V("sensor"),G(request,"/exposure"))))) }
    if plan.get("kind")=="native-inverse-tiled-task":
        from .radiance_tiling_native import tiled_physical_task
        return tiled_physical_task(namespace,plan,entries,functions,Call("inverse.prepare"),request,inverse=True)
    construction=R(inverse=G(V("fit"),"/result"),calibration=C(plan["radiometric_calibration"]),sourceCalibration=G(V("prepared"),"/calibrationDocument"),
        observations=Map(G(V("prepared"),"/observations"),R(source=G(V("item"),"/source"),sha256=G(V("item"),"/sourceSha256"),partition=G(V("item"),"/partition"),
            fullExtent=G(V("item"),"/fullExtent"),windows=Map(G(V("item"),"/windows"),R(origin=G(V("item"),"/origin"),mask=G(V("item"),"/mask"),shape=G(V("item"),"/pixels/shape"))),sourceMetadata=G(V("item"),"/sourceMetadata"))),nativeConstruction=G(V("prepared"),"/nativeConstruction"),knowledgeCooperation=G(V("prepared"),"/knowledgeCooperation"),
        forward=V("rendered"),display=R(exposure=G(request,"/exposure"),toneMapping=G(request,"/toneMapping"),encoding=C("sRGB")),
        ownedOperations=C(entries),acquisition=C(plan["inverse_acquisition"]),independentOutputVerification=C("pending"))
    finished=L([
        ("exposure",Require(Q("gt",G(request,"/exposure"),C(0)),C(True),"positive-physical-display-exposure")),
        ("display",R(shape=G(V("rendered"),"/radiance/shape"),values=Map(Range(C(3*pixels)),Call("inverse.sensor",V("rendered"),V("item"))))),
        ("authority",Map(G(request,"/authorityChecks",C([])),L([("reply",{"op":"native.invoke","request":scoped_request(G(V("check"),"/source"),operation=G(V("check"),"/source/operation"),
            inputs=R(native=G(At(G(V("fit"),"/result/alternatives"),G(V("fit"),"/result/selected")),"/native"),construction=construction,protectedFeatures=G(request,"/protectedPaths",C([]))))})],
            R(source=G(V("check"),"/source"),reply=V("reply"),accepted=Q("eq",At(G(V("reply"),"/result"),G(V("check"),"/acceptedRole")),C(True)))) ,"check")),
        ("admitted",Require(Q("eq",Len(Filter(V("authority"),G(V("item"),"/accepted"))),Len(V("authority"))),C(True),"source-native-physical-authority-rejected-result")),
        ("output",G(native_invocation(namespace,entries["physical_export"],R(media=V("display"))),"/result"))],
        _replace_inputs(native_result("E02",namespace,plan,payload=R(width=C(plan["extent"][1]),height=C(plan["extent"][0]),
            physicalReconstruction=C(True),conditionalResidualChecksPassed=G(V("fit"),"/result/conditionalResidualChecksPassed"),empiricalAcceptance=C("pending")),
            construction=Merge(construction,R(authorityInvocations=V("authority"))),encoded=V("output"),format_="png",medium="media:image"),request))
    functions["inverse.finish"]={"parameters":["prepared","fit","rendered"],"body":finished}
    preview=lambda state,phase:_replace_inputs(native_result("E02",namespace,plan,payload=R(state=phase,empiricalAcceptance=C("pending")),
        construction=R(continuation=state,actualSources=Map(G(V("prepared"),"/observations"),R(source=G(V("item"),"/source"),sha256=G(V("item"),"/sourceSha256")))),medium="owned:inverse-radiometric-state"),request)
    if not task:
        fit_loop={"op":"iterate","stateName":"iteration","indexName":"index","maximum":C(p["maximumDirectStages"]),"initial":R(state=C(None),complete=C(False)),
            "condition":{"op":"not","value":G(V("iteration"),"/complete")},"body":Call("inverse.fit",V("prepared"),G(V("iteration"),"/state"))}
        render_loop={"op":"iterate","stateName":"iteration","indexName":"index","maximum":C(p["maximumDirectStages"]),"initial":R(checkpoint=C(None),transport=R(samplingComplete=C(False))),
            "condition":{"op":"not","value":G(V("iteration"),"/transport/samplingComplete")},"body":Call("inverse.render",V("prepared"),V("fit"),G(V("iteration"),"/checkpoint"))}
        body=L([("prepared",Call("inverse.prepare")),("fit",G(fit_loop,"/state"))],T(G(V("fit"),"/complete"),L([("rendered",G(render_loop,"/state"))],
            T(G(V("rendered"),"/transport/complete",C(False)),Call("inverse.finish",V("prepared"),V("fit"),V("rendered")),preview(V("rendered"),C("incomplete-forward-transport")))),preview(V("fit"),C("resume-as-authenticated-inverse-task"))))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
    context=V("taskContext");captured=I("/request");prior=G(context,"/continuation");first=Q("eq",G(context,"/checkpoint/stage"),C(0))
    scope={"op":"digest","domain":"owned-E02-authenticated-inverse/v1","value":R(request=request,entry=G(context,"/entry"),context=G(context,"/context"),
        pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),numericPolicy=G(context,"/numericPolicy"))}
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),Q("eq",G(context,"/entry/namespace"),C(namespace)),
        Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    state=L([("scope",scope),
        ("prior",T(first,C(None),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.inverse-continuation/1")),Q("eq",G(prior,"/scope"),V("scope"))),prior,"actual-authenticated-inverse-task-scope"))),
        ("prepared",T(first,Call("inverse.prepare"),G(V("prior"),"/prepared"))),
        ("fitting",T(first,C(True),Q("eq",G(V("prior"),"/phase"),C("fit")))),
        ("fit",T(V("fitting"),Call("inverse.fit",V("prepared"),T(first,C(None),G(V("prior"),"/fit/state"))),G(V("prior"),"/fit"))),
        ("rendered",T(V("fitting"),C(None),Call("inverse.render",V("prepared"),V("fit"),G(V("prior"),"/renderCheckpoint",C(None))))),
        ("complete",T(V("fitting"),C(False),G(V("rendered"),"/transport/complete"))),
        ("paused",T(V("fitting"),C(False),Both(G(V("rendered"),"/transport/samplingComplete"),{"op":"not","value":V("complete")}))),
        ("phase",T(V("fitting"),T(G(V("fit"),"/complete"),C("render"),C("fit")),C("render"))),
        ("continuation",R(schema=C("asterion.inverse-continuation/1"),scope=V("scope"),phase=V("phase"),prepared=V("prepared"),fit=V("fit"),
            renderCheckpoint=T(V("fitting"),C(None),G(V("rendered"),"/checkpoint"))))],
        R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),T(V("paused"),C("paused"),C("yielded"))),phase=V("phase"),
            nativeState=T(V("complete"),Call("inverse.finish",V("prepared"),V("fit"),V("rendered")),preview(V("continuation"),V("phase"))),
            continuation=T(V("complete"),C(None),V("continuation")),retainedArtifacts=C([])))
    body=L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],Require(authentic,state,"live-host-authenticated-inverse-transport"))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
