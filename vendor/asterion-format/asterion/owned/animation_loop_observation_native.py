"""E04 source-disjoint, read-only qualification of original raster seams.

No sample from an exported playback loop or invented terminal tensor enters
the observer. The independently marked capture terminal must be a distinct
decoded presentation sample on the same recorded clock as both inward
velocity stencils. This enrolls a bounded *sampled* instrument, not a phase
conditioner or authorization to emit repeat-capable productions.
"""
from __future__ import annotations

from copy import deepcopy

from ..knowledge_providers import A, At, Both, C, Call, Concat, Filter, Fold, G, I, L, Len, List, Map, Program, Q, R, Require, T, V
from .contracts import OwnedFault
from .production_native import scoped_request


CODEC_LIMITS=("maximumFrames","maximumPixels","maximumFramePixels","maximumEncodedFrameBytes","maximumMetadataBytes")
METRICS={
    "positionMaximum":"/positionDifference/maximum",
    "positionRms":"/positionDifference/rms",
    "velocityMaximum":"/velocityDifference/maximum",
    "velocityRms":"/velocityDifference/rms",
}


def observation_policy(raw):
    if not isinstance(raw,dict) or raw.get("schema")!="asterion.planar-loop-observation-policy/1":
        raise OwnedFault("unacquired_loop_observation_policy","Asterion needs an actual independently enrolled original-raster loop policy")
    policy=deepcopy(raw)
    for name in ("maximumHistories","maximumSourceBytes","minimumFitHistories","minimumPositiveCheckHistories",
                 "minimumNegativeCheckHistories","maximumCaptureLineage"):
        if type(policy.get(name)) is not int or policy[name]<1:
            raise OwnedFault("invalid_loop_observation_policy","An actual finite source/partition extent is required",field=name)
    minimum=sum(policy[name] for name in ("minimumFitHistories","minimumPositiveCheckHistories","minimumNegativeCheckHistories"))
    if minimum>policy["maximumHistories"]:
        raise OwnedFault("invalid_loop_observation_policy","Admitted histories cannot cover all independent partitions")
    codec=policy.get("codec",{})
    if not isinstance(codec,dict) or set(codec)!=set(CODEC_LIMITS) or any(type(codec[n]) is not int or codec[n]<1 for n in CODEC_LIMITS):
        raise OwnedFault("invalid_loop_observation_policy","Actual original decoder pixel, packet and metadata caps are mandatory")
    if codec["maximumFrames"]<6 or codec["maximumFramePixels"]>codec["maximumPixels"]:
        raise OwnedFault("invalid_loop_observation_policy","Video admission cannot contain both disjoint endpoint probes")
    def metric(value):
        # Reject malformed enormous JSON integers without leaking a host
        # OverflowError from their float conversion.
        return type(value) in (int,float) and 0<=value<=float.fromhex("0x1.fffffffffffffp+1023")
    for name in ("minimumProbeSeconds","maximumProbeSeconds","maximumStencilCondition",
                 "maximumStencilDisagreement","minimumObservedActivity"):
        if not metric(policy.get(name)):
            raise OwnedFault("invalid_loop_observation_policy","Actual measured clock, stencil, and activity bounds are required",field=name)
    if not 0<policy["minimumProbeSeconds"]<policy["maximumProbeSeconds"] or policy["maximumStencilCondition"]<1 or not 0<policy["minimumObservedActivity"]<=2:
        raise OwnedFault("invalid_loop_observation_policy","Actual original-raster witness time or normalized sample domain differs")
    for key in ("maximumEnvelope","fitSlack"):
        table=policy.get(key,{})
        if not isinstance(table,dict) or set(table)!=set(METRICS) or any(not metric(table[n]) for n in METRICS):
            raise OwnedFault("invalid_loop_observation_policy","All sampled seam calibration metrics require explicit bounds",field=key)
    if any(policy["fitSlack"][n]>policy["maximumEnvelope"][n] for n in METRICS):
        raise OwnedFault("invalid_loop_observation_policy","Fit slack cannot exceed the enrolled maximum envelope")
    return policy


def acquisition_program(namespace,plan,operations):
    policy=observation_policy(plan["loop_observation_policy"])
    functions={}
    define=lambda name,args,body:functions.update({"loop.acquire."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("loop.acquire."+name,*args)
    kind=lambda value,base:G({"op":"match","value":value,"pattern":{"$var":"value","$type":base}},"/matched")
    unique=lambda items:{"op":"unique","value":items}
    def every(items,predicate,name="item"):
        return Q("eq",Len(Filter(items,predicate,name)),Len(items))
    def label(value):
        return T(kind(value,"string"),Both(Q("gt",Len(value),C(0)),Q("le",Len(value),C(512))),C(False))
    def hash_id(value):
        return T(kind(value,"string"),Q("eq",Len(value),C(64)),C(False))
    handle=V("handle")
    descriptor=V("descriptor")
    capture=V("capture")
    clip_sha=G(descriptor,"/originalSha256")
    lineage=G(descriptor,"/captureLineage")
    partition=G(descriptor,"/partition")
    classification=G(descriptor,"/referenceClassification")
    def record_read(source,pointer):
        return {"op":"native.query","request":scoped_request(source,operation=C("get"),kind=C("objects"),
            id=G(source,"/object"),pointer=C(pointer))}
    def signed_payload(payload,code):
        return Require(Both(G(payload,"/complete"),Q("eq",Len(G(payload,"/records")),C(1))),
            G(At(G(payload,"/records"),C(0)),"/value"),code)
    reference=V("reference")
    decision=V("decision")
    define("read-history",["historyInput"],L([
        ("handle",G(V("historyInput"),"/capture")),("reference",G(V("historyInput"),"/reference")),
        ("direct",Require(Both(Q("ne",G(handle,"/revision"),C("self")),label(G(handle,"/namespace")),
            label(G(handle,"/revision")),label(G(handle,"/object")),
            Q("ne",G(reference,"/revision"),C("self")),Q("ne",G(reference,"/namespace"),G(handle,"/namespace")),
            label(G(reference,"/namespace")),label(G(reference,"/revision")),label(G(reference,"/object"))),
            C(True),"explicit-capture-and-independent-adjudicator-signed-revisions")),
        ("query",record_read(handle,"/payload/planarLoopHistory")),
        ("descriptor",signed_payload(V("query"),"one-actual-signed-planar-history-record")),
        ("capturePin",R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(handle,"/object"))),
        ("referencePin",R(namespace=G(reference,"/namespace"),revision=G(reference,"/revision"),object=G(reference,"/object"))),
        ("referenceQuery",record_read(reference,"/payload/planarLoopReference")),
        ("decision",signed_payload(V("referenceQuery"),"one-independent-signed-planar-loop-adjudication")),
        ("admission",Require(Both(Q("eq",G(descriptor,"/schema"),C("asterion.planar-loop-capture-history/1")),
            Q("eq",G(descriptor,"/kind"),C("independent-original-boundary-capture")),
            Q("eq",G(descriptor,"/terminalRole"),C("independently-observed-terminal")),
            Q("eq",G(descriptor,"/rasterDomain"),C("actual-source-signed-unit-RGBA")),
            # A capture names the authorized independent adjudicator and
            # stable decision ID, never its future content hash. Only the
            # later signed decision pins the exact completed capture revision.
            Q("eq",G(descriptor,"/reference"),R(namespace=G(reference,"/namespace"),object=G(reference,"/object"))),
            Q("eq",G(decision,"/schema"),C("asterion.planar-loop-reference/1")),
            Q("eq",G(decision,"/capture"),V("capturePin")),
            Q("eq",G(decision,"/originalSha256"),clip_sha),
            Q("eq",G(decision,"/captureRoot"),G(descriptor,"/captureRoot")),
            Q("eq",G(decision,"/firstFrame"),G(descriptor,"/firstFrame")),
            Q("eq",G(decision,"/terminalFrame"),G(descriptor,"/terminalFrame")),
            Q("eq",G(decision,"/firstTime"),G(descriptor,"/firstTime")),
            Q("eq",G(decision,"/terminalTime"),G(descriptor,"/terminalTime")),
            Q("eq",G(decision,"/partition"),partition),Q("eq",G(decision,"/classification"),classification),
            Q("in",partition,C(["fit","check"])),Q("in",classification,C(["closed","open"])),
            T(Q("eq",partition,C("fit")),Q("eq",classification,C("closed")),C(True)),
            label(G(descriptor,"/captureWork")),label(G(descriptor,"/captureRoot")),
            hash_id(clip_sha),label(G(descriptor,"/originalResource")),
            Q("gt",Len(lineage),C(0)),Q("le",Len(lineage),C(policy["maximumCaptureLineage"])),
            every(lineage,label(V("item"))),Q("eq",Len(lineage),Len(unique(lineage)))),
            C(True),"typed-independent-original-and-separately-adjudicated-seam-history")),
    ],R(scope=handle,descriptor=descriptor,capturePin=V("capturePin"),referencePin=V("referencePin"),
        decisionDigest={"op":"digest","domain":"asterion-original-planar-loop-adjudication/v1","value":decision},
        recordDigest={"op":"digest","domain":"asterion-original-planar-loop-history/v1","value":descriptor})))

    pin=G(capture,"/scope")
    resource=G(descriptor,"/originalResource")
    access=lambda operation,**fields: {"op":"native.query","request":scoped_request(pin,operation=C(operation),id=resource,**fields)}
    decoded_container=G(V("observation"),"/decode/container")
    declared_mime=G(V("metadata"),"/mime")
    requested_track=G(descriptor,"/track",C(None))
    # The general shared decoder also accepts APNG, GIF and owner-timed Ugoira.
    # None can enter this captured-video clock simply by carrying a video MIME.
    same_container=T(Q("eq",decoded_container,C("quicktime")),Q("in",declared_mime,C(["video/quicktime","video/mp4"])),
        T(Q("eq",decoded_container,C("webm")),Q("eq",declared_mime,C("video/webm")),
            Both(Q("eq",decoded_container,C("ivf")),Q("eq",declared_mime,C("video/x-ivf")))))
    define("observe-history",["capture"],L([
        ("descriptor",G(capture,"/descriptor")),
        ("metadata",G(access("resourceInfo"),"/info")),
        ("size",Require(Both(Q("eq",G(V("metadata"),"/sha256"),clip_sha),
            Q("in",G(V("metadata"),"/mime"),C(["video/quicktime","video/mp4","video/webm","video/x-ivf"])),
            Q("gt",G(V("metadata"),"/size"),C(0)),Q("le",G(V("metadata"),"/size"),C(policy["maximumSourceBytes"]))),
            G(V("metadata"),"/size"),"bounded-actual-signed-original-video-source")),
        ("observation",G(access("conditionVideo",mode=C("loop-window"),expectedSourceSha256=clip_sha,
            maximumSourceBytes=C(policy["maximumSourceBytes"]),track=requested_track,
            **{key:C(value) for key,value in policy["codec"].items()},
            loopObservation=C({key:policy[key] for key in ("minimumProbeSeconds","maximumProbeSeconds","maximumStencilCondition")}),
            loopWitness=R(schema=C("asterion.planar-loop-boundary-observation/1"),
                terminalRole=G(descriptor,"/terminalRole"),height=G(descriptor,"/height"),width=G(descriptor,"/width"),
                firstFrame=G(descriptor,"/firstFrame"),terminalFrame=G(descriptor,"/terminalFrame"),
                firstTime=G(descriptor,"/firstTime"),terminalTime=G(descriptor,"/terminalTime"))),"/observation")),
    ],Require(Both(Q("eq",G(V("observation"),"/sourceSha256"),clip_sha),same_container,
        T(Q("eq",requested_track,C(None)),C(True),Q("eq",G(V("observation"),"/decode/track"),requested_track))),
        R(capturePin=G(capture,"/capturePin"),descriptorDigest=G(capture,"/recordDigest"),
            partition=partition,referenceClassification=classification,referencePin=G(capture,"/referencePin"),
            referenceDecisionDigest=G(capture,"/decisionDigest"),originalSha256=clip_sha,observation=V("observation")),
        "actual-video-container-track-and-render-observation-bound-to-original-history")))

    history=V("history")
    identity_keys=List(R(kind=C("work"),value=G(descriptor,"/captureWork")),
        R(kind=C("lineage"),value=G(descriptor,"/captureRoot")),R(kind=C("bytes"),value=clip_sha))
    define("identity-keys",["history"],L([("descriptor",G(history,"/descriptor"))],
        unique(Concat(identity_keys,Map(lineage,R(kind=C("lineage"),value=V("item")))))))
    flatten=lambda values:Fold(values,C([]),Concat(V("acc"),V("item")))
    fit=V("fit")
    def fitted(key,path):
        return A("add",Fold(Map(fit,G(V("item"),"/observation"+path)),C(0.0),A("max",V("acc"),V("item"))),
            C(policy["fitSlack"][key]))
    nondegenerate=lambda row:Both(Q("le",G(row,"/observation/startStencilDifference/maximum"),C(policy["maximumStencilDisagreement"])),
        Q("le",G(row,"/observation/terminalStencilDifference/maximum"),C(policy["maximumStencilDisagreement"])),
        Q("ge",G(row,"/observation/maximumObservedInteriorSampleChange"),C(policy["minimumObservedActivity"])))
    within=lambda row:Both(*[Q("le",G(row,"/observation"+path),G(V("envelope"),"/"+key)) for key,path in METRICS.items()])
    body=L([
        ("captured",Require(Both(Q("gt",Len(I("/histories")),C(0)),Q("le",Len(I("/histories")),C(policy["maximumHistories"]))),
            I("/histories"),"bounded-distinct-original-loop-histories")),
        ("histories",Map(V("captured"),call("read-history",V("item")))),
        ("keys",flatten(Map(V("histories"),call("identity-keys",V("item"))))),
        ("independent",Require(Q("eq",Len(V("keys")),Len(unique(V("keys")))),C(True),
            "fit-and-check-capture-work-original-bytes-and-lineage-must-all-be-distinct")),
        ("fitHistories",Filter(V("histories"),Q("eq",G(V("item"),"/descriptor/partition"),C("fit")))),
        ("checkHistories",Filter(V("histories"),Q("eq",G(V("item"),"/descriptor/partition"),C("check")))),
        ("counts",Require(Both(Q("ge",Len(V("fitHistories")),C(policy["minimumFitHistories"])),
            Q("ge",Len(Filter(V("checkHistories"),Q("eq",G(V("item"),"/descriptor/referenceClassification"),C("closed")))),C(policy["minimumPositiveCheckHistories"])),
            Q("ge",Len(Filter(V("checkHistories"),Q("eq",G(V("item"),"/descriptor/referenceClassification"),C("open")))),C(policy["minimumNegativeCheckHistories"]))),
            C(True),"independent-positive-fit-and-held-out-positive-and-counterexample-histories")),
        ("observations",Map(V("histories"),call("observe-history",V("item")))),
        ("fit",Filter(V("observations"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("check",Filter(V("observations"),Q("eq",G(V("item"),"/partition"),C("check")))),
        ("envelope",R(**{key:fitted(key,path) for key,path in METRICS.items()})),
        ("candidateSupported",Both(every(fit,nondegenerate(V("item"))),
            *[Q("le",G(V("envelope"),"/"+key),C(policy["maximumEnvelope"][key])) for key in METRICS])),
        ("evaluation",Map(V("check"),R(capturePin=G(V("item"),"/capturePin"),
            referenceClassification=G(V("item"),"/referenceClassification"),stencilsResolved=nondegenerate(V("item")),
            withinFittedEnvelope=within(V("item")),
            passes=Both(nondegenerate(V("item")),Q("eq",within(V("item")),Q("eq",G(V("item"),"/referenceClassification"),C("closed"))))))),
        ("verified",Both(V("candidateSupported"),every(V("evaluation"),G(V("item"),"/passes")))),
    ],R(schema=C("asterion.planar-loop-observation-acquisition/1"),state=T(V("verified"),C("independently-observed-sampled-envelope"),
            C("unresolved-sampled-envelope")),candidateEnvelope=V("envelope"),
        admittedEnvelope=T(V("verified"),V("envelope"),C(None)),observations=V("observations"),heldoutChecks=V("evaluation"),
        fittedOnlyFromPositiveHistories=C(True),numericPolicy=C(policy),acquisitionEvidence=C(plan["loop_observation_evidence"]),
        continuousDerivativeProved=C(False),learnedPeriodicConditioningAcquired=C(False),productionRepeatAuthorized=C(False)))
    return Program(body,functions)
