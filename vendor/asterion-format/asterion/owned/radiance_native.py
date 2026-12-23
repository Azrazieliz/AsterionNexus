"""E02-owned calibrated construction, transport and display realization.

Native image generation remains a separate complete path. This optional spatial
route constructs an actual independent spectral scene with E02's own model,
uses real camera/material/light transport, and preserves both the radiometric
state and the exact display conversion. It does not substitute a viewer's
approximate lights for physical inference or silently accept Monte Carlo noise.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import object_schema
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import arithmetic,integer,length,native_invocation,native_result,uuid_functions,value_functions,resource_functions
from .construction_native import native_functions,condition_bindings,range_,flat,and_


def physical_schema(limits, spectral_count):
    """The actual bounded transport representation, including native fields.

    Optional source fields remain absent. Spectral arrays, arbitrary declared UV
    set identities, independently sampled volume lattices and motion clocks are
    retained in their own representations; none is flattened into a learned
    universal appearance vector or silently replaced by a scalar material.
    Cross-record references, coefficient domains and exact extents are checked
    by the actual transport kernel before any path is admitted.
    """
    required_limits=("objects","materials","media","triangles","point_lights","lens_iterations","evidence_bytes",
        "evidence_roots","unobserved_regions","textures","texture_width","texture_height","texture_channels",
        "texture_values","uv_sets","volume_dimension","volume_values","motion_keys")
    if type(spectral_count) is not int or spectral_count<=0 or any(type(limits.get(name)) is not int or limits[name]<=0 for name in required_limits):
        raise OwnedFault("invalid_resource_profile","Physical scene decoding requires explicit positive native extents",fields=required_limits)
    number={"type":"number","maxDigits":20}
    positive={**number,"exclusiveMinimum":0}
    nonnegative={**number,"minimum":0}
    integer_={"type":"integer","minimum":0,"maxDigits":20}
    arr=lambda row,n,minimum=0:{"type":"array","items":row,"minItems":minimum,"maxItems":n}
    vector=lambda n:arr(number,n,n)
    spectral=lambda row:arr(row,spectral_count,spectral_count)
    def fields(required, optional=None):
        return {"type":"object","properties":{**required,**(optional or {})},"required":sorted(required),"additionalProperties":False}
    anisotropy={**number,"exclusiveMinimum":-1,"exclusiveMaximum":1}
    grid=fields({"bounds":arr(vector(3),2,2),"dimensions":arr({**integer_,"minimum":2,"maximum":limits["volume_dimension"]},3,3),
        "interpolation":{"const":"trilinear"},"outside":{"const":"vacuum"},
        "absorptionPerMeter":arr(nonnegative,limits["volume_values"],8*spectral_count),
        "scatteringPerMeter":arr(nonnegative,limits["volume_values"],8*spectral_count),
        "anisotropy":arr(anisotropy,limits["volume_values"],8*spectral_count)},
        {"emissionRadiancePerMeter":arr(nonnegative,limits["volume_values"],8*spectral_count)})
    medium={"oneOf":[fields({"absorptionPerMeter":spectral(nonnegative),"scatteringPerMeter":spectral(nonnegative),
        "anisotropy":spectral(anisotropy),"refractiveIndex":spectral(positive)}, {"emissionRadiancePerMeter":spectral(nonnegative)}),
        object_schema({"grid":grid,"refractiveIndex":spectral(positive)})]}
    texture=object_schema({"width":{**integer_,"minimum":1,"maximum":limits["texture_width"]},
        "height":{**integer_,"minimum":1,"maximum":limits["texture_height"]},
        "channels":{**integer_,"minimum":1,"maximum":limits["texture_channels"]},"encoding":{"const":"linear"},
        "filter":{"enum":["nearest","bilinear"]},"wrapU":{"enum":["repeat","clamp","mirror"]},
        "wrapV":{"enum":["repeat","clamp","mirror"]},"values":arr(number,limits["texture_values"],1)})
    texture_binding={"texture":{**integer_,"maximum":limits["textures"]-1},"uvSet":integer_,"transform":vector(6),
        "combine":{"enum":["replace","multiply"]}}
    native_fields={name:object_schema(texture_binding) for name in ("albedo","roughness","refractiveIndex","extinctionCoefficient","emissionRadiance")}
    native_fields["normal"]=object_schema({**texture_binding,"combine":{"const":"replace"},"encoding":{"const":"tangent-signed"}})
    base_material={"albedo":spectral({**number,"minimum":0,"maximum":1}),
        "refractiveIndex":spectral(positive),"extinctionCoefficient":spectral(nonnegative),"emissionRadiance":spectral(nonnegative),
        "roughness":{**number,"minimum":0,"maximum":1},"twoSidedEmission":{"type":"boolean"},
        "interiorMedium":{"oneOf":[{"type":"null"},{**integer_,"maximum":limits["media"]-1}]}}
    material={"oneOf":[fields({**base_material,"kind":{"enum":["diffuse","conductor"]}},{"fields":fields({},native_fields)}),
        fields({**base_material,"kind":{"const":"dielectric"}},
            {"fields":fields({},{key:value for key,value in native_fields.items() if key!="refractiveIndex"})})]}
    def motion(name,value):
        return object_schema({"timeUnit":{"const":"s"},"interpolation":{"const":"linear"},
            "timesSeconds":arr(number,limits["motion_keys"],1),name:arr(value,limits["motion_keys"],1)})
    triangle=fields({"vertices":arr(vector(3),3,3),"material":{**integer_,"maximum":limits["materials"]-1},
        "object":{**integer_,"maximum":limits["objects"]-1}},
        {"uvSets":{"type":"object","additionalProperties":arr(vector(2),3,3),"minProperties":0,"maxProperties":limits["uv_sets"],
            "propertyNames":{"type":"string","format":"canonical-uint64","minLength":1,"maxLength":20}},
         "motion":motion("vertices",arr(vector(3),3,3))})
    camera_pose=object_schema({"position":vector(3),"target":vector(3),"up":vector(3)})
    camera=fields({"lengthUnit":{"const":"m"},"projection":{"const":"thin-lens"},"position":vector(3),"target":vector(3),"up":vector(3),
        "focalLength":positive,"sensorWidth":positive,"sensorHeight":positive,"focusDistance":positive,"apertureRadius":nonnegative,
        "principalPoint":vector(2),"radialDistortion":vector(3),"tangentialDistortion":vector(2),
        "inverseDistortionTolerance":positive,"inverseDistortionIterations":{**integer_,"minimum":1,"maximum":limits["lens_iterations"]},
        "containingMedia":arr(object_schema({"object":{**integer_,"maximum":limits["objects"]-1},"medium":{**integer_,"maximum":limits["media"]-1}}),limits["media"])},
        {"shutterSeconds":vector(2),"motion":motion("poses",camera_pose)})
    point=fields({"position":vector(3),"spectralIntensity":spectral(nonnegative)},{"motion":motion("positions",vector(3))})
    scene=fields({"lengthUnit":{"const":"m"},"spectralUnit":{"const":"per-nm"},
        "triangles":arr(triangle,limits["triangles"]),"materials":arr(material,limits["materials"]),"media":arr(medium,limits["media"]),
        "environmentRadiance":spectral(nonnegative),"pointLights":arr(point,limits["point_lights"])},
        {"textures":arr(texture,limits["textures"])})
    return object_schema({"scene":scene,"camera":camera,"uncertainty":nonnegative,
        "evidence":arr({"type":"string","minLength":1,"maxLength":limits["evidence_bytes"]},limits["evidence_roots"]),
        "unobserved":arr({"type":"string","minLength":1,"maxLength":limits["evidence_bytes"]},limits["unobserved_regions"])})


def radiance_program(namespace,plan,operations):
    from .production_native import bounded_image_projection
    from .visual_knowledge_native import visual_knowledge_functions
    entries={name:operations[operation] for name,operation in plan["entries"].items()}
    required={"context","construction_labels","construction_fields","physical_scene","physical_source","source_decode","transport","physical_export"}
    if not required<=entries.keys():
        raise OwnedFault("incomplete_plan","Physical realization lacks an actual owned scene, optics or transport closure")
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**native_functions(namespace,plan,entries),**visual_knowledge_functions(direct_theme="physical-scene")}
    inputs={"op":"input","path":""}
    task=plan.get("continuation_protocol")=="asterion.continuation/1"
    checkpoint_role=plan.get("checkpoint_input")
    if task and (not isinstance(checkpoint_role,str) or not checkpoint_role or not plan.get("mechanism_identity")):
        raise OwnedFault("incomplete_plan","Radiometric task requires its actual checkpoint role and reserved owned mechanism")
    height,width=plan["extent"]
    source_count=plan["physical_context_count"]
    native_count=plan["context_shape"][1]+plan["construction_profile"]["nodes"]
    actual_source=bind([
        ("handle",require(compare("eq",length(var("source_handles")),const(1)),at(var("source_handles"),const(0)),"one-calibrated-source-image")),
        # Preserve native PNG precision before the actual E02 material /
        # illumination proposal encoder. The display PNG is not its input.
        ("image",bounded_image_projection(var("handle"),plan,full_sample_precision=True)),
        ("fields",get(native_invocation(namespace,entries["physical_source"],record(media=get(var("image"),"/pixels"))),"/result/outputs/context")),
    ],record(context=var("fields"),mask=const([1.0]*source_count),source=var("handle"),sourceSha256=get(var("image"),"/sourceSha256"),
        observedSource=get(var("image"),"/native")))
    # Masked zero fields mean no supplied reference. They are never presented
    # as acquired content or a substitute for any materialized parameter.
    no_source=record(context=const({"shape":[1,source_count,plan["context_width"]],"values":[0.0]*(source_count*plan["context_width"])}),
        mask=const([0.0]*source_count),source=const(None),sourceSha256=const(None),observedSource=const(None))
    inference=bind([
        ("proposals",get(native_invocation(namespace,entries["physical_scene"],record(
            context_tensor=record(shape=const([1,native_count+source_count,plan["context_width"]]),
                values=concat(get(var("encoded"),"/context/values"),get(var("source"),"/context/values"))),
            context_mask=record(shape=const([1,1,1,native_count+source_count]),values=concat(get(var("encoded"),"/mask/values"),get(var("source"),"/mask"))))),"/result")),
    ],get(call("choose",var("proposals"),get(inputs,"/seed"),get(inputs,"/deterministic")),"/value"))
    linear=arithmetic("max",const(0.0),arithmetic("mul",var("sample"),var("exposure")))
    tone=branch(compare("eq",var("toneMapping"),const("linear")),linear,
        require(compare("eq",var("toneMapping"),const("reinhard")),arithmetic("div",linear,arithmetic("add",const(1.),linear)),"owned-explicit-display-transfer"))
    srgb=branch(compare("le",var("linear"),const(0.0031308)),arithmetic("mul",var("linear"),const(12.92)),
        arithmetic("sub",arithmetic("mul",const(1.055),arithmetic("pow",var("linear"),const(1/2.4))),const(0.055)))
    functions["radiance.display"] = function(["sample","exposure","toneMapping"],bind([("linear",tone)],srgb))
    preparation=[
        ("encoded",get(native_invocation(namespace,entries["context"],record(text=get(inputs,"/instruction"))),"/result")),
        *condition_bindings(inputs,visual=True),
        ("direct_admission",require(and_(compare("eq",get(var("visual_knowledge"),"/drawing"),const(None)),
            {"op":"or","items":[compare("eq",get(var("visual_knowledge"),"/physical"),const(None)),
                compare("eq",get(inputs,"/physicalScene",None),const(None))]}),const(True),
            "one-actual-physical-scene-authority-and-no-incompatible-drawing")),
        ("source_handles",get(inputs,"/nativeInputs/source",[])),
        ("source",branch(compare("eq",length(var("source_handles")),const(0)),no_source,actual_source)),
        ("physical",branch(compare("ne",get(var("visual_knowledge"),"/physical"),const(None)),
            get(var("visual_knowledge"),"/physical"),
            branch(compare("eq",get(inputs,"/physicalScene",None),const(None)),inference,get(inputs,"/physicalScene")))),
    ]
    prepared=bind(preparation,record(physical=var("physical"),reference=var("source"),nativeConstruction=get(var("construction_context"),"/retained"),knowledgeCooperation=get(var("visual_knowledge"),"/retained"),
        seedBytes={"op":"digest","domain":"owned-E02-spectral-transport","bytes":True,
            "value":record(seed=get(inputs,"/seed"),scene=var("physical"),revision=get(inputs,"/revision"))}))
    transport_inputs=record(scene=get(var("prepared"),"/physical/scene"),camera=get(var("prepared"),"/physical/camera"),
        extent=const([width,height]),seed=get(var("prepared"),"/seedBytes"))
    if checkpoint_role:
        transport_inputs=merge(transport_inputs,record(**{checkpoint_role:var("previous_checkpoint")}))
    transport=get(native_invocation(namespace,entries["transport"],transport_inputs),"/result")
    construction=record(physical=get(var("prepared"),"/physical"),radiance=get(var("transport"),"/radiance"),varianceOfMean=get(var("transport"),"/varianceOfMean"),
        sampleCounts=get(var("transport"),"/sampleCounts"),transport=get(var("transport"),"/transport"),clock=get(var("transport"),"/clock"),reference=get(var("prepared"),"/reference"),
        nativeConstruction=get(var("prepared"),"/nativeConstruction"),knowledgeCooperation=get(var("prepared"),"/knowledgeCooperation"),display=record(exposure=get(inputs,"/exposure"),toneMapping=get(inputs,"/toneMapping"),encoding=const("sRGB")),
        ownedOperations=const(entries),seed=get(inputs,"/seed"),empiricalAcceptance=const("pending"))
    complete=get(var("transport"),"/transport/complete")
    sampling_complete=get(var("transport"),"/transport/samplingComplete")
    phase=branch(complete,const("computed-unaccepted-radiometric-image"),
        branch(sampling_complete,const("radiometric-depth-incomplete"),const("radiometric-sampling-incomplete")))
    payload=record(width=const(width),height=const(height),radiometricConstruction=get(var("prepared"),"/physical"),
        transport=get(var("transport"),"/transport"),samplingComplete=sampling_complete,complete=complete,
        sampleCounts=get(var("transport"),"/sampleCounts"),empiricalAcceptance=const("pending"))
    completed=bind([
        ("display_policy",require(compare("gt",get(inputs,"/exposure"),const(0)),const(True),"positive-explicit-sensor-display-exposure")),
        ("display",record(shape=const([1,3,height,width]),values=map_(get(var("transport"),"/radiance/values"),"sample",
            call("radiance.display",var("sample"),get(inputs,"/exposure"),get(inputs,"/toneMapping"))))),
        ("output",get(native_invocation(namespace,entries["physical_export"],record(media=var("display"))),"/result")),
    ],native_result("E02",namespace,plan,payload=payload,construction=construction,encoded=var("output"),format_="png",medium="media:image"))
    partial=merge(native_result("E02",namespace,plan,payload=merge(payload,record(
        requiredAction=branch(sampling_complete,const("new-admitted-transport-policy-required"),
            const("resume-authenticated-radiometric-task" if checkpoint_role else "new-admitted-sampling-policy-required")))),
        construction=construction,medium="owned:radiometric-state"),record(state=phase))
    result=branch(complete,completed,partial)
    if not task:
        body=bind([("prepared",prepared),("previous_checkpoint",const(None)),("transport",transport)],result)
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}

    # The task envelope is not a trusted checkpoint. taskContext resolves the
    # journal's immutable prior stage under its live execution fence. Only that
    # actual state supplies moments and the previously constructed scene.
    def request_inputs(value):
        if isinstance(value,list):
            return [request_inputs(child) for child in value]
        if not isinstance(value,dict) or value.get("op")=="const":
            return value
        if value.get("op")=="input":
            actual=call("radiance.request")
            return get(actual,value["path"]) if value.get("path") else actual
        return {key:request_inputs(child) for key,child in value.items()}
    functions=request_inputs(functions)
    captured=get(inputs,"/request")
    defaults=plan["request_defaults"]
    normalized={name:branch(compare("eq",get(captured,"/"+name,None),const(None)),const(default),get(captured,"/"+name))
        for name,default in defaults.items()}
    functions["radiance.request"]=function([],merge(captured,record(**normalized)))
    request=call("radiance.request")
    if plan.get("kind")=="native-spectral-tiled-task":
        from .radiance_tiling_native import tiled_physical_task
        return tiled_physical_task(namespace,plan,entries,functions,request_inputs(prepared),request)
    frozen_scope={"op":"digest","domain":"owned-E02-authenticated-radiometry/v1","value":record(
        request=request,entry=get(var("taskContext"),"/entry"),context=get(var("taskContext"),"/context"),
        pins=get(var("taskContext"),"/pins"),dependencies=get(var("taskContext"),"/dependencyFingerprints"),
        numericPolicy=get(var("taskContext"),"/numericPolicy"))}
    first=compare("eq",get(var("taskContext"),"/checkpoint/stage"),const(0))
    prior=get(var("taskContext"),"/continuation")
    prior_valid=and_(compare("eq",get(prior,"/schema"),const("asterion.radiance-continuation/1")),
        compare("eq",get(prior,"/scope"),var("scope")),compare("eq",get(prior,"/extent"),const([width,height])),
        compare("eq",get(prior,"/checkpoint/schema"),const("asterion.radiometric-checkpoint/1")))
    stage=bind([
        ("scope",frozen_scope),
        ("prior_valid",branch(first,const(True),require(prior_valid,const(True),"authenticated-radiometric-scene-checkpoint-scope"))),
        ("prepared",branch(first,request_inputs(prepared),get(prior,"/prepared"))),
        ("previous_checkpoint",branch(first,const(None),get(prior,"/checkpoint"))),
        ("transport",transport),
        ("result",request_inputs(result)),
    ],record(protocol=const("asterion.continuation/1"),status=branch(complete,const("completed"),branch(sampling_complete,const("paused"),const("yielded"))),
        phase=phase,nativeState=var("result"),continuation=branch(complete,const(None),record(
            schema=const("asterion.radiance-continuation/1"),scope=var("scope"),extent=const([width,height]),
            prepared=var("prepared"),checkpoint=get(var("transport"),"/checkpoint"),requiresNewPolicy=sampling_complete,
            authority=const("live-authenticated-owned-task-state"))),retainedArtifacts=const([])))
    authentic=and_(compare("eq",get(inputs,"/protocol"),const("asterion.continuation/1")),
        compare("eq",get(var("taskContext"),"/protocol"),const("asterion.task-context/1")),
        compare("eq",get(var("taskContext"),"/authenticated"),const(True)),
        compare("eq",get(var("taskContext"),"/entry/mechanism"),const(plan["mechanism_identity"])),
        compare("eq",get(var("taskContext"),"/entry/namespace"),const(namespace)),
        compare("eq",get(var("taskContext"),"/entry/revision"),get(captured,"/revision")),
        compare("eq",get(var("taskContext"),"/request"),captured),
        compare("eq",get(var("taskContext"),"/context"),get(inputs,"/context")),
        compare("eq",get(var("taskContext"),"/task"),get(inputs,"/task")))
    # TaskContext also carries specDigest; compare its actual task identity
    # fields individually, because the invocation envelope omits that digest.
    authentic["items"][-1]=and_(*[compare("eq",get(var("taskContext"),"/task/"+key),get(inputs,"/task/"+key))
        for key in ("id","stage","idempotenceKey")])
    body=bind([("taskContext",{"op":"native.query","request":const({"operation":"taskContext"})})],
        require(authentic,stage,"live-host-authenticated-radiometric-task"))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
