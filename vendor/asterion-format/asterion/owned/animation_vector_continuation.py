"""Recoverable native vector playback, retaining actual framed PNGs, not a tensor."""
from ..knowledge_providers import At,Both,C,Call,Concat,Filter,G,I,L,Len,List,Map,Merge,Program,Q,R,Range,Require,T,V,Z
from ..knowledge_motion import _rational
from .animation_exports import admitted_ugoira_task_clock,playback_functions
from .animation_vector_native import read_functions,vector_prior_requested
from .animation_vector_motion import vector_motion_functions
from . import animation_vector_paint_observation as paint, animation_vector_finite_hinge as finite_hinge
from .visual_tiling_native import _request
from .production_native import native_invocation,native_result,scoped_request,uuid_functions,resource_functions


def vector_task_program(namespace,plan,operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    evidence=paint.functions(namespace,entries,plan)
    hinge=finite_hinge.functions(plan.get("vector_hinge_calibrations"))
    functions={**uuid_functions(),**playback_functions(),**read_functions(),**vector_motion_functions(plan["vector_motion_policy"]),
        **(resource_functions() if evidence else {}),**evidence,**hinge}
    def define(name,args,body):functions["vector.task."+name]={"parameters":args,"body":body}
    def call(name,*args):return Call("vector.task."+name,*args)
    def invoke(name,media):return G(native_invocation(namespace,entries[name],media),"/result")
    context=V("taskContext")
    captured=V("captured")
    request=Merge(C({k:v for k,v in plan["request_defaults"].items() if k!="previousVectorAnimation"}),I("/request"))
    old=G(context,"/continuation",C(None))
    first=Q("eq",old,C(None))
    policy=plan["vector_long_policy"]
    state=V("state")
    duration=_rational(G(captured,"/duration"))
    scope=V("scope")
    schedule=G(state,"/journal")
    witness=G(state,"/paintWitness",C(None))
    count=G(state,"/frameCount")
    delay=G(state,"/delay")
    format_=G(captured,"/outputFormat")
    format_apng=Q("eq",format_,C("apng"))
    format_ugoira=Q("eq",format_,C("ugoira"))
    handle=G(captured,"/drawingSource")
    clocks=V("clocks")
    clips=G(captured,"/motionSources",C([]))
    pin=G(state,"/pin")
    dig=lambda v:{"op":"digest","domain":"E01-direct-planar-source/v1","value":v}
    law_digest=lambda v:{"op":"digest","domain":"E04-durable-vector-clock-and-laws/v1","value":v}
    motion_digest=lambda v:{"op":"digest","domain":"E04-durable-vector-clipped-motion/v1","value":v}
    previous_id=G(captured,"/previousVectorAnimation",C(None))
    previous=V("previous")
    prior=G(state,"/previous",C(None))
    prior_requested=vector_prior_requested(previous_id)
    fields_pin=lambda v:Map(v,R(source=G(V("item"),"/source"),driver=G(V("item"),"/driver"),
        layer=G(V("item"),"/layer"),targetRole=G(V("item"),"/targetRole",C(None)),nativeLawDigest=G(V("item"),"/nativeLawDigest"),
        correspondenceDigest=G(V("item"),"/correspondenceDigest"),calibratedHinge=G(V("item"),"/hingeCalibration",C(None))))
    saved=V("saved")
    reply=V("reply")
    record=At(G(reply,"/records"),C(0))
    saved_load=L([
        ("reply",{"op":"native.query","request":R(namespace=C(namespace),revision=C("self"),
            kind=C("objects"),id=previous_id,operation=C("get"),limit=C(1),pointer=C("/payload"))}),
    ],Require(Both(G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1)),
        Q("eq",G(reply,"/namespace"),C(namespace)),Q("eq",G(record,"/id"),previous_id),
        G(record,"/present"),Q("eq",G(record,"/pointer"),C("/payload"))),
        G(record,"/value"),"exact saved durable vector animation construction"))
    saved_row=At(G(saved,"/frameJournal"),V("frameIndex"))
    saved_digests=Map(Range(C(0),V("total")),Require(Both(
        Q("eq",G(saved_row,"/index"),V("frameIndex")),Q("eq",G(saved_row,"/duration"),V("delay")),
        Q("eq",Len(G(saved_row,"/rawDigest")),C(64))),G(saved_row,"/rawDigest"),
        "exact saved durable vector frame digest and clock"),"frameIndex")
    previous_state=Require(Both(
        Q("eq",G(saved,"/schema"),C("asterion.native-vector-animation-state/2")),
        Q("eq",G(saved,"/producer"),C(plan["operation"])),
        Q("eq",G(saved,"/sourcePin"),V("pin")),Q("eq",G(saved,"/clock"),V("delay")),
        Q("eq",Len(G(saved,"/frameJournal")),V("total")),
        Q("eq",G(saved,"/motionClips"),fields_pin(V("motion"))),
        Q("eq",G(saved,"/motionBinding",V("motionBinding")),V("motionBinding")),
        Q("eq",G(saved,"/rendererObservation/digestCodec"),C("raw-straight-rgba8-row-major-sha256")),
        Q("eq",G(saved,"/rendererObservation/frame"),V("total")),
        Q("eq",G(saved,"/rendererObservation/frameCount"),V("total")),
        Q("eq",G(saved,"/rendererObservation/startRasterDigest"),G(At(G(saved,"/frameJournal"),C(0)),"/rawDigest")),
        Q("eq",Len(G(saved,"/rendererObservation/terminalRasterDigest")),C(64))),
        R(id=previous_id,timeline=G(saved,"/vectorTimeline"),rawDigests=saved_digests,
          terminalDigest=G(saved,"/rendererObservation/terminalRasterDigest")),
        "durable selective vector correction retains the exact original drawing, Motion laws and frame clock")

    authored=G(captured,"/vectorActions",C([]))
    fields=R(offset=R(x=G(captured,"/vectorReachX"),y=G(captured,"/vectorReachY")),
        angle=G(captured,"/vectorAngle"),
        opacity={"op":"arithmetic","operator":"div","args":[G(captured,"/vectorOpacity"),C(100.)]})
    rest=C({"offset":{"x":0.,"y":0.},"angle":0.,"opacity":1.})
    chosen=V("total")
    control=R(layer=G(captured,"/vectorLayer"),start=C(0),reach=Z("div",chosen,C(4)),
        release=Z("div",Z("mul",chosen,C(3)),C(4)),end=chosen,target=fields,
        terminal=T(Q("eq",G(captured,"/vectorEnd"),C("hold")),fields,rest))
    no_authored=Both(*(q for name,value in (("vectorReachX",0),("vectorReachY",0),("vectorAngle",0),("vectorOpacity",100))
        for q in (Q("ge",G(captured,"/"+name),C(value)),Q("le",G(captured,"/"+name),C(value)))))
    sampled_source=V("observed")
    define("initialize",["captured"],L([
        ("total",Require(Both(Q("ge",G(captured,"/frameCount"),C(4)),
            Q("le",G(captured,"/frameCount"),C(policy["maximumFrames"])),
            T(format_ugoira,Q("le",G(captured,"/frameCount"),C(65533)),C(True)),
            Q("in",format_,C(["apng","ugoira","mov"])),
            T(format_apng,C(True),Q("ne",G(captured,"/playback"),C("repeat")))),
            G(captured,"/frameCount"),"bounded durable editable vector frame and codec grant")),
        ("saved",T(prior_requested,saved_load,C(None))),
        ("selected",Call("vector.read",handle,T(Both(prior_requested,
            Q("in",G(captured,"/drawingObject",C(None)),C([None,""]))),
            G(saved,"/sourcePin/object"),G(captured,"/drawingObject",C(None))))),
        ("observed",G(V("selected"),"/source")),
        ("pin",Require(Both(Q("eq",G(V("selected"),"/pin/namespace"),G(handle,"/namespace")),
            Q("eq",G(V("selected"),"/pin/revision"),G(handle,"/revision")),
            Q("eq",G(V("selected"),"/pin/sourceDigest"),dig(sampled_source))),
            G(V("selected"),"/pin"),"durable vector work names the actual signed artwork")),
        ("delay",_rational(duration,scale=R(numerator=C(1),denominator=chosen))),
        ("clockPolicy",Require(Both(Q("gt",G(V("delay"),"/numerator"),C(0)),
            T(format_ugoira,admitted_ugoira_task_clock(V("delay"),duration,plan.get("ugoira_clock","exact")),
                T(format_apng,Both(Q("le",G(V("delay"),"/numerator"),C(65535)),
                    Q("le",G(V("delay"),"/denominator"),C(65535))),C(True)))),
            C(True),"exact durable editable vector frame clock")),
        ("clocks",Map(Range(C(0),Z("add",chosen,C(1))),_rational(V("delay"),scale=V("item")))),
        ("motion",Concat(Call("vector.motion.fields",clips,sampled_source,V("pin"),clocks,duration),
            Call("vector.motion.finite-hinge",captured,sampled_source,V("pin"),clocks,duration) if hinge else C([]))),
        ("motionBinding",motion_digest(V("motion"))),
        ("previous",T(prior_requested,previous_state,C(None))),
        ("paintWitness",Call("vector.paint.observe",V("pin"),V("motion"),chosen,V("delay")) if evidence else C(None)),
        ("actions",T(Q("gt",Len(authored),C(0)),authored,T(prior_requested,
            Require(Q("eq",no_authored,C(False)),List(control),"select a real native layer adjustment for revision"),
            T(Both(Q("gt",Len(V("motion")),C(0)),no_authored),C([]),List(control))))),
        ("law",law_digest(Merge(R(actions=V("actions"),motion=V("motion"),delay=V("delay"),frameCount=chosen),
            T(prior_requested,R(previous=previous),C({}))))),
    ],R(source=sampled_source,pin=V("pin"),actions=V("actions"),motion=V("motion"),motionBinding=V("motionBinding"),
        previous=previous,law=V("law"),frameCount=chosen,
        delay=V("delay"),journal=C([]),timeline=C(None),terminal=C(None),
        paintWitness=V("paintWitness"),paintSamples=C([]))))
    scene_renew={"op":"native.query","request":scoped_request(handle,kind=C("objects"),operation=C("get"),id=G(pin,"/object"),
        pointer=C("/payload/native/nativeConstruction/schema"),limit=C(1))}
    original=At(G(V("renew"),"/records"),C(0))
    clip_pins=fields_pin(G(state,"/motion"))
    define("live",["state","captured"],L([
        ("offer",Call("vector.verify-offer",handle,G(pin,"/object"))),
        ("renew",scene_renew),
        ("actual",Require(Both(G(V("renew"),"/complete"),Q("eq",Len(G(V("renew"),"/records")),C(1)),
            Q("eq",G(V("renew"),"/namespace"),G(pin,"/namespace")),Q("eq",G(V("renew"),"/revision"),G(pin,"/revision")),
            Q("eq",G(original,"/id"),G(pin,"/object")),G(original,"/present"),
            Q("eq",G(original,"/value"),C("asterion.analytic-drawing-state/1"))),
            C(True),"live original vector authority before resuming")),
        ("renewedClock",List(C({"numerator":0,"denominator":1}),duration)),
        ("motions",Concat(Call("vector.motion.fields",clips,G(state,"/source"),pin,V("renewedClock"),duration),
            Call("vector.motion.finite-hinge",captured,G(state,"/source"),pin,V("renewedClock"),duration) if hinge else C([]))),
        ("paintLive",T(Q("eq",witness,C(None)),C(True),Call("vector.paint.live",witness)) if evidence else C(True)),
    ],Require(Q("eq",fields_pin(V("motions")),clip_pins),C(True),"live original K06 permissions and law remain exact during vector resume")))
    at=Len(schedule)
    sampled=V("sample")
    raw=G(sampled,"/observation/rawDigest")
    timeline=G(sampled,"/timeline")
    proof=lambda reply:G(reply,"/observation/continuousPaint")
    proof_schema=C("asterion.native-vector-continuous-paint/1")
    proof_ok=lambda value,a,z:Both(Q("eq",G(value,"/schema"),proof_schema),
        Q("eq",G(value,"/uniformDisplacementIncluded",C(False)),C(True)),
        Q("eq",G(value,"/exactAnalyticSampleDerivativeBinding",C(False)),C(True)),
        Q("ne",G(value,"/continuousAppearance",C(None)),C(None)),
        Q("eq",G(value,"/startInterval"),a),Q("eq",G(value,"/endInterval"),z))
    revising=Q("ne",prior,C(None))
    previous_sample=T(revising,R(timeline=G(prior,"/timeline"),render=R(
        digestCodec=C("raw-straight-rgba8-row-major-sha256"),frame=at,
        rawDigest=T(Q("eq",at,count),G(prior,"/terminalDigest"),At(G(prior,"/rawDigests"),at)))),C(None))
    sample=invoke("frame",R(source=G(state,"/source"),actions=G(state,"/actions"),motion=G(state,"/motion"),
        previous=previous_sample,frame=at,frameCount=count,paintObservation=paint.addresses(witness)))
    rechecked=lambda observation:Q("eq",G(observation,"/revisionRetainedOtherLayerLaws"),revising)
    observation=lambda sample_:G(sample_,"/observation")
    protection=lambda sample_:R(
        unaffectedFrameUnchanged=G(observation(sample_),"/unchangedClockSampleExactlyRechecked"),
        unaffectedPixelsRechecked=G(observation(sample_),"/protectedPixelSamplesExactlyRechecked"))
    png=V("png")
    identity_scope=R(operation=C(plan["operation"]),revision=G(captured,"/revision"),input=captured)
    define("append",["state","captured","scope","taskContext"],L([
        ("sample",sample),
        ("lawOk",Require(Both(Q("eq",G(sampled,"/observation/frame"),at),Q("eq",G(sampled,"/observation/frameCount"),count),
            Q("eq",Len(raw),C(64)),rechecked(observation(sampled)),proof_ok(proof(sampled),at,Z("add",at,C(1))),
            T(Q("eq",G(state,"/timeline"),C(None)),C(True),Q("eq",timeline,G(state,"/timeline")))),
            C(True),"real native vector frame and same owned edit laws")),
        ("png",invoke("png",R(media=G(sampled,"/media")))),
        ("limit",Require(Both(Q("eq",G(png,"/mime"),C("image/png")),
            Q("le",{"op":"bytes.length","bytes":G(png,"/bytes")},C(policy["maximumEncodedFrameBytes"]))),
            C(True),"bounded actual durable PNG frame")),
        ("id",Call("identity",C(namespace),G(captured,"/seed"),R(scope=scope,frame=at,role=C("native-vector-raster-frame")))),
        ("file",Concat(C(namespace),C("@"),G(context,"/entry/revision"),C("/"),V("id"))),
        ("owner",Call("identity",C(namespace),G(captured,"/seed"),R(scope=identity_scope,role=C("construction")))),
        ("record",R(index=at,rawDigest=raw,sha256=G(png,"/sha256"),name=V("file"),duration=delay,
            continuousPaint=proof(sampled),selectiveCorrection=T(revising,protection(sampled),C(None)))),
    ],R(state=Merge(state,R(journal=Concat(schedule,List(V("record"))),timeline=timeline,
        paintSamples=Concat(G(state,"/paintSamples",C([])),G(sampled,"/observation/paintSamples",C([]))))),
        artifact=R(id=V("id"),construction=V("owner"),bytes=G(png,"/bytes"),mime=G(png,"/mime"),
            sha256=G(png,"/sha256"),filename=Concat(V("id"),C(".png")),taskArtifactName=V("file"),nativeRole=C("retained-native-vector-frame")))))
    # The terminal time is observed but never exported as a duplicate frame.
    # The Rust sampler independently evaluates both actual endpoint pixels and
    # source-owned authored/retargeted value and derivative closure.
    terminal=V("terminal")
    handles=G(context,"/artifacts/artifacts")
    prior_artifacts=G(context,"/nativeState/artifacts",C([]))
    frame=V("frame")
    # The native encoder indexes the authenticated checkpoint roster once.
    # Preserve the ordered exact frame identity without copying and scanning
    # every retained artifact for every animation frame.
    bound=R(index=G(frame,"/index"),duration=G(frame,"/duration"),
        journal=R(name=G(frame,"/name"),sha256=G(frame,"/sha256")))
    encoded=V("encoded")
    payload=R(native2D=C(True),vectorAnimation=C(True),vectorProducer=C(plan["operation"]),frameCount=count,
        width=G(terminal,"/observation/width"),height=G(terminal,"/observation/height"),
        timeline=G(state,"/timeline"),playback=V("playback"))
    construction=R(schema=C("asterion.native-vector-animation-state/2"),sourcePin=pin,producer=C(plan["operation"]),
        sourceRepresentation=C("immutable-foreign-editable-paths-by-reference"),motionClips=clip_pins,clock=delay,
        motionBinding=G(state,"/motionBinding",motion_digest(G(state,"/motion"))),
        revisedConstruction=G(prior,"/id",C(None)),
        finiteHingeTimeline=Filter(G(state,"/motion"),Q("eq",G(V("item"),"/effect"),C("observed-hinge"))),
        vectorTimeline=G(state,"/timeline"),frameJournal=schedule,playback=V("playback"),lawDigest=G(state,"/law"),
        rendererObservation=G(terminal,"/observation"),independentOriginalVectorPigment=V("paintRelease"),
        empiricalAcceptance=C("pending"))
    final=native_result("E04",namespace,plan,payload=payload,construction=construction,encoded=encoded,format_=format_,
        medium="media:animation",acquisition_state=C("direct-native-construction"))
    define("finish",["state","captured","taskContext"],L([
        ("terminal",sample),
        ("intervals",Require(Q("eq",Len(Filter(schedule,L([("index",G(V("item"),"/index"))],
            proof_ok(G(V("item"),"/continuousPaint"),V("index"),Z("add",V("index"),C(1)))))),count),
            C(True),"authenticated contiguous native paint interval proofs for every emitted frame")),
        ("ends",Require(Both(proof_ok(proof(terminal),count,count),
            Q("eq",G(terminal,"/observation/frame"),count),Q("eq",timeline,G(state,"/timeline")),
            rechecked(observation(terminal)),
            Q("eq",G(terminal,"/observation/startRasterDigest"),G(At(schedule,C(0)),"/rawDigest")),
            Q("eq",G(terminal,"/observation/terminalRasterDigest"),raw)),C(True),"reopened exact vector seam and frame-zero materialization")),
        ("playback",Call("animation.loop",G(captured,"/playback"),Both(format_apng,G(terminal,"/observation/closed")))),
        ("paintComparison",T(Q("eq",witness,C(None)),C(None),Call("vector.paint.compare",witness,
            G(state,"/paintSamples"))) if evidence else C(None)),
        ("manifest",R(media=R(schema=C("asterion.native-animation-frames/1"),width=G(terminal,"/observation/width"),
            height=G(terminal,"/observation/height"),frames=Map(schedule,bound,"frame"),plays=T(G(V("playback"),"/repeat"),C(0),C(1)),
            temporalPaintComparison=V("paintComparison")))),
        ("encoded",T(format_apng,invoke("apng",V("manifest")),
            T(format_ugoira,invoke("ugoira",V("manifest")),invoke("mov",V("manifest"))))),
        ("paintRelease",T(Q("eq",V("paintComparison"),C(None)),C(None),L([
            ("receipt",G(encoded,"/metadata/byteObservation/temporalPaint")),
        ],Require(paint.reopened(V("receipt"),V("paintComparison")),
            R(observed=V("paintComparison"),conventional=V("receipt")),
            "reopened-conventional-vector-paint-retains-every-originally-observed-phase")))),
        ("final",_request(final,captured)),
    ],Merge(V("final"),R(artifacts=Concat(G(V("final"),"/artifacts"),prior_artifacts)))))

    updated=G(V("step"),"/state")
    complete=Both(Q("eq",Len(schedule),count),Q("eq",first,C(False)))
    stage=L([
        ("captured",request),
        ("scope",{"op":"digest","domain":"E04-durable-native-vector-task/v1","value":R(request=captured,
            entry=G(context,"/entry"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"))}),
        ("state",T(first,call("initialize",captured),Require(Both(
            Q("eq",G(old,"/schema"),C("asterion.native-vector-continuation/1")),Q("eq",G(old,"/scope"),scope),
            Q("le",Len(G(old,"/state/journal")),G(old,"/state/frameCount"))),
            G(old,"/state"),"authenticated exact editable vector continuation"))),
        ("live",T(first,C(True),call("live",state,captured))),
        ("complete",complete),
        ("step",T(T(first,C(True),V("complete")),R(state=state,artifact=C(None)),
            call("append",state,captured,scope,context))),
        ("result",T(V("complete"),call("finish",state,captured,context),
            R(state=C("native-vector-render-in-progress"),objects=C([]),outputs=C([]),
                completedFrames=Len(G(updated,"/journal")),totalFrames=count,
                artifacts=T(Q("eq",G(V("step"),"/artifact"),C(None)),prior_artifacts,
                    Concat(prior_artifacts,List(G(V("step"),"/artifact"))))))),
    ],R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),
        phase=T(V("complete"),C("encoded-durable-native-vector-animation"),
            T(first,C("sealed-editable-vector-law"),C("retained-one-editable-vector-frame"))),
        nativeState=V("result"),continuation=T(V("complete"),C(None),R(schema=C("asterion.native-vector-continuation/1"),scope=scope,state=updated)),
        retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(context,"/entry/namespace"),C(namespace)),Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(context,"/entry/revision"),G(I("/request"),"/revision")),
        Q("eq",G(context,"/request"),I("/request")),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authentic,stage,"live host-authenticated editable vector animation task")),functions)
