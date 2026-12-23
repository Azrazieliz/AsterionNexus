"""Finite E04 journals ordinary frames through the existing native task protocol."""
from ..knowledge_motion import _rational, _constructed_fraction
from ..knowledge_providers import A,At,Both,C,Call,Concat,Either,Filter,Fold,G,I,L,Len,List,Map,Merge,Program,Q,R,Range,Require,T,V,Z
from .production_native import native_invocation,native_result
from .spatial_finite_motion_native import CHARACTER,ELEMENTS,EXTRA,GLB_OPTION
from .spatial_retained_scene_native import INPUT as SAVED
from .visual_tiling_native import _request

PROTOCOL="asterion.continuation/1"
STATE="asterion.finite-spatial-raster-frontier/1"
ZERO={"numerator":0,"denominator":1}


def continuation(namespace,plan,entries,functions,prepared,renew):
    context,captured,state=map(V,("taskContext","captured","state"))
    envelope=I("/request")
    prior=G(context,"/continuation",C(None))
    first=Q("eq",prior,C(None))
    operation=plan["operation"]
    _,height,width=plan["extent"]
    policy=plan["spatial_long_render"]
    request=Merge(C(plan["request_defaults"]),envelope)
    typed_scope=R(entry=G(context,"/entry"),request=captured,context=G(context,"/context"),pins=G(context,"/pins"),
        dependencies=G(context,"/dependencyFingerprints"),numeric=G(context,"/numericPolicy"),policy=C(policy))
    scope={"op":"digest","domain":"owned-E04-finite-spatial-playback-task/v1","value":typed_scope}
    invoke=lambda key,fields:G(native_invocation(namespace,entries[key],fields),"/result")
    pose_time=V("time")
    render=invoke("spatial_render",R(scene=G(state,"/prepared/scene"),extent=C([width,height]),collisionGeometry=C(None),
        view=Merge(T(Q("eq",G(state,"/prepared/view"),C(None)),C({}),G(state,"/prepared/view")),
            R(animation=C(0),time=_rational(pose_time,floating=True),cameraSourceTime=pose_time,loopAnimation=C(False)))))
    functions={name:{**item,"body":_request(item["body"],captured)} for name,item in functions.items()}
    functions["finite.render"]={"parameters":["state","time"],"body":render}
    png=lambda rendered:invoke("spatial_frame_png",R(media=R(width=C(width),height=C(height),frames=List(G(rendered,"/rgba")))))
    mov=Q("eq",G(captured,"/outputFormat"),C("mov"))
    clock_limit=T(mov,C(2**32-1),C(65535))
    count=G(captured,"/frameCount")
    extent=G(V("prepared"),"/duration")
    delay=_rational(extent,scale=R(numerator=C(1),denominator=count))
    positive_count=Both(Q("ge",count,C(2)),Q("le",count,C(policy["maximumFrames"])),Q("eq",Z("rem",count,C(1)),C(0)))
    front=L([("frameGrant",Require(positive_count,C(True),"actual finite E04 frame grant")),
             ("prepared",_request(prepared,captured)),("delay",delay)],
        Require(Both(Q("gt",G(V("delay"),"/numerator"),C(0)),
                     Q("le",G(V("delay"),"/numerator"),clock_limit),Q("le",G(V("delay"),"/denominator"),clock_limit)),
            R(schema=C(STATE),prepared=V("prepared"),frameCount=count,delay=V("delay"),frames=C([])),
            "exact conventional finite frame clock cannot be rounded to fit this format"))
    checks=("system","frame","units","domain")
    old_lease=L([("system",G(state,"/prepared/system")),("renewed",_request(renew,captured))],
        Require(Both(*[Q("eq",G(V("renewed"),"/"+key),G(state,"/prepared/"+key)) for key in checks]),
            C(True),"retained finite K06 source and contract must remain live on every resumed stage"))
    current_sources=Concat(List(G(captured,"/finiteMotionSource")),G(captured,"/"+EXTRA,C([])))
    authorities=G(state,"/prepared/sourceAuthorities",C(None))
    lane=V("lane")
    comparable=L([("pinned",At(authorities,lane)),("renewed",Call("finite.read-authority",At(current_sources,lane),G(V("pinned"),"/system")))],
        Both(*[Q("eq",G(V("renewed"),"/"+key),G(V("pinned"),"/"+key)) for key in checks]))
    lease=T(Q("eq",authorities,C(None)),old_lease,
        L([("scope",Require(Q("eq",Len(current_sources),Len(authorities)),C(True),"exact retained finite Motion roster"))],
            Require(Q("eq",Len(Filter(Range(C(0),Len(authorities)),comparable,"lane")),Len(authorities)),
                C(True),"every exact concurrent finite original Motion authority must remain live on resume")))
    character_pin=G(state,"/prepared/characterSource",C(None))
    character_selection=G(captured,"/"+CHARACTER,C(None))
    element_selection=G(captured,"/"+ELEMENTS,C(None))
    element_pins=G(state,"/prepared/characterElements",C([]))
    character_renewal=L([("renewedCharacter",Call("finite.character-and-elements",character_selection,element_selection))],
        Require(Both(Q("eq",G(V("renewedCharacter"),"/nativeCharacterSource"),character_pin),
            Q("eq",Call("finite.element-receipts",V("renewedCharacter")),element_pins)),
            C(True),"same live Character body, rig and original element ownership on every resumed stage"))
    character_lease=T(Q("eq",first,C(True)),C(True),
        T(Q("eq",character_selection,C(None)),Require(Q("eq",character_pin,C(None)),C(True),
            "same Character authority roster while finite E04 was suspended"),
            Require(Q("ne",character_pin,C(None)),character_renewal,"retained finite Character source provenance")))
    saved_pin=G(state,"/prepared/scenePin",G(state,"/prepared/restScene/nativeRetainedScene",C(None)))
    render_duration=G(state,"/prepared/duration")
    journal_rows=G(state,"/frames")
    index=Len(journal_rows)
    local=_rational(render_duration,scale=_constructed_fraction(index,G(state,"/frameCount")))
    identity_scope=R(operation=C(operation),revision=G(captured,"/revision"),input=captured)
    construction_id=Call("identity",C(namespace),G(captured,"/seed"),R(scope=identity_scope,role=C("construction")))
    step=L([
        ("local",local),("frame",Call("finite.render",state,V("local"))),("png",png(V("frame"))),
        ("boundedFrame",Require(Q("le",{"op":"bytes.length","bytes":G(V("png"),"/bytes")},
            C(policy["maximumEncodedFrameBytes"])),C(True),"actual finite native PNG fits its signed journal frame allowance")),
        ("id",Call("identity",C(namespace),G(captured,"/seed"),R(scope=V("scope"),frame=index))),
        ("name",Concat(C(namespace),C("@"),G(context,"/entry/revision"),C("/"),V("id"))),
        ("artifact",R(id=V("id"),construction=construction_id,bytes=G(V("png"),"/bytes"),mime=G(V("png"),"/mime"),
            sha256=G(V("png"),"/sha256"),filename=C("finite-spatial-frame.png"),taskArtifactName=V("name"),
            nativeRole=C("retained-native-spatial-frame"))),
        ("record",R(index=index,time=V("local"),duration=G(state,"/delay"),name=V("name"),sha256=G(V("png"),"/sha256"),
            sampledSurfacePointObservation=G(V("frame"),"/metadata/sampledSurfacePointObservation",C(None)))),
    ],R(state=Merge(state,R(frames=Concat(journal_rows,List(V("record"))))),artifact=V("artifact")))
    wants_scene=Both(C("spatial_finite_glb" in entries),Q("eq",G(captured,"/"+GLB_OPTION,C(False)),C(True)))
    portable=G(state,"/portableScene",C(None))
    animated=G(state,"/prepared/scene")
    keys=G(animated,"/timeline/times")
    key_count=Fold(G(animated,"/timeline/channels"),Len(keys),
        A("max",V("acc"),Len(G(V("item"),"/times",keys))))
    key_limit=policy.get("maximumConventionalSceneKeys")
    archive_admitted=C(True) if key_limit is None else Q("le",key_count,C(key_limit))
    id_=Call("identity",C(namespace),G(captured,"/seed"),R(scope=identity_scope,role=C("alternate-export"),format=C("glb")))
    name=Concat(C(namespace),C("@"),G(context,"/entry/revision"),C("/"),id_)
    retained_glb=G(V("glb"),"/artifact")
    archive=L([
        ("glb",T(archive_admitted,Call("finite.scene-file",animated,G(state,"/prepared/view")),
            C({"state":"unavailable","status":{"reason":"native-clock-exceeds-the-owned-long-output-grant"},"artifact":None}))),
        ("available",Q("eq",G(V("glb"),"/state"),C("available"))),
        ("pin",T(V("available"),R(id=id_,name=name,sha256=G(retained_glb,"/sha256")),C(None))),
    ],R(state=Merge(state,R(portableScene=R(state=G(V("glb"),"/state"),status=G(V("glb"),"/status"),pin=V("pin")))),
        artifact=T(V("available"),R(id=id_,taskArtifactName=name,construction=construction_id,
            bytes=G(retained_glb,"/bytes"),mime=G(retained_glb,"/mime"),sha256=G(retained_glb,"/sha256"),
            filename=C("Asterion-output.glb"),nativeRole=C("retained-native-spatial-glb")),C(None))))
    handles=G(context,"/artifacts/artifacts")
    prior_artifacts=G(context,"/nativeState/artifacts",C([]))
    frame=V("frame")
    bound=Map(journal_rows,R(index=G(frame,"/index"),duration=G(frame,"/duration"),
        journal=R(name=G(frame,"/name"),sha256=G(frame,"/sha256"))),"frame")
    manifest=R(media=R(schema=C("asterion.native-animation-frames/1"),width=C(width),height=C(height),frames=bound,plays=C(1)))
    playback=R(repeat=C(False),requested=G(captured,"/playback"))
    out=native_result("E04",namespace,plan,payload=R(native3D=C(True),complete=C(True),width=C(width),height=C(height),
        frameCount=G(state,"/frameCount"),duration=render_duration),
        construction=R(scene=G(state,"/prepared/scene"),sourceTimes=G(state,"/prepared/knots"),
            sourceClocks=G(state,"/prepared/sourceClocks",C([])),
            characterSource=G(state,"/prepared/scene/nativeCharacterSource",C(None)),
            retainedE03Scene=saved_pin,characterElements=element_pins,frameJournal=journal_rows,
            sourcePins=G(state,"/prepared/scene/timeline/sourcePins"),playback=playback,collisionClaimed=C(False),
            motionInterpretation=G(state,"/prepared/motionInterpretation",C("kinematic-translation-only")),empiricalAcceptance=C("pending"),
            alternateExportStatus=R(glb=R(state=G(portable,"/state",C("not-requested")),detail=G(portable,"/status",C(None)))),
            inspectionEndpoint=G(V("terminal"),"/metadata"),conventionalEncoding=G(V("encoded"),"/metadata")),
        encoded=V("encoded"),format_=G(V("encoded"),"/format"),medium="media:animation",
        acquisition_state=C("finite-observed-kinematic-candidate"))
    available=Q("eq",G(portable,"/state",C(None)),C("available"))
    saved=G(portable,"/pin")
    verified_scene=T(available,Both(
        Q("eq",Len(Filter(handles,Both(Q("eq",G(V("item"),"/name"),G(saved,"/name")),
            Q("eq",G(V("item"),"/sha256"),G(saved,"/sha256"))))),C(1)),
        Q("eq",Len(Filter(prior_artifacts,Both(Q("eq",G(V("item"),"/id"),G(saved,"/id")),
            Q("eq",G(V("item"),"/sha256"),G(saved,"/sha256"))))),C(1))),C(True))
    obj=V("object")
    output_objects=Map(G(V("out"),"/objects"),T(Both(available,Q("eq",G(obj,"/type"),C("media:animation"))),
        Merge(obj,R(payload=Merge(G(obj,"/payload"),R(exports=Concat(G(obj,"/payload/exports"),
            List(R(format=C("glb"),resource=G(saved,"/id"),filename=C("Asterion-output.glb")))))))),obj),"object")
    finish=L([
        ("reopened",png(Call("finite.render",state,C(ZERO)))),
        ("readback",Require(Q("eq",G(V("reopened"),"/sha256"),G(At(journal_rows,C(0)),"/sha256")),C(True),
            "reopened finite native timeline produced the actual first retained frame")),
        ("terminal",Call("finite.render",state,render_duration)),
        ("encoded",T(mov,invoke("spatial_frames_mov",manifest),invoke("spatial_frames_apng",manifest))),
        ("verifiedScene",Require(verified_scene,C(True),"actual retained GLB alternate must survive the authenticated journal")),
        ("out",_request(out,captured)),
    ],Merge(V("out"),R(objects=output_objects,artifacts=Concat(G(V("out"),"/artifacts"),prior_artifacts))))
    rest=V("next")
    staged=L([
        ("captured",request),("scope",scope),
        ("state",T(first,front,Require(Both(Q("eq",G(prior,"/scope"),V("scope")),Q("eq",G(prior,"/frontier/schema"),C(STATE)),
            Q("eq",G(prior,"/frontier/frameCount"),count),Q("le",Len(G(prior,"/frontier/frames")),count)),
            G(prior,"/frontier"),"exact authenticated finite spatial continuation frontier"))),
        ("lease",T(first,C(True),lease)),("characterLease",character_lease),
        ("sceneLease",T(Both(Q("eq",first,C(False)),Q("ne",G(captured,"/"+SAVED,C(None)),C(None))),
            Call("retained-scene.renew",G(captured,"/"+SAVED),saved_pin),C(True))),
        ("rasterReady",Both(Q("eq",first,C(False)),Q("eq",index,count))),
        ("archivePending",Both(V("rasterReady"),wants_scene,Q("eq",portable,C(None)))),
        ("complete",Both(V("rasterReady"),Either(Q("eq",wants_scene,C(False)),Q("ne",portable,C(None))))),
        ("step",T(Either(first,V("complete")),R(state=state,artifact=C(None)),T(V("archivePending"),archive,step))),
        ("next",G(V("step"),"/state")),
        ("artifacts",T(Q("eq",G(V("step"),"/artifact"),C(None)),prior_artifacts,
            Concat(prior_artifacts,List(G(V("step"),"/artifact"))))),
        ("result",T(V("complete"),finish,R(state=C("finite-spatial-playback-in-progress"),outputs=C([]),objects=C([]),
            artifacts=V("artifacts"),completedFrames=Len(G(rest,"/frames")),totalFrames=count))),
    ],R(protocol=C(PROTOCOL),status=T(V("complete"),C("completed"),C("yielded")),
        phase=T(V("complete"),C("encoded-complete-finite-spatial-animation"),T(first,C("retained-finite-native-timeline"),T(V("archivePending"),C("retained-finite-animated-glb-decision"),C("retained-one-finite-spatial-frame")))),
        nativeState=V("result"),continuation=T(V("complete"),C(None),R(scope=V("scope"),frontier=rest)),
        retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    authentic=Both(Q("eq",I("/protocol"),C(PROTOCOL)),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(context,"/authenticated"),C(True)),Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(context,"/entry/namespace"),C(namespace)),Q("eq",G(context,"/entry/revision"),G(envelope,"/revision")),
        Q("eq",G(context,"/request"),envelope),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authentic,staged,"live host-authenticated finite spatial animation task")),functions)
