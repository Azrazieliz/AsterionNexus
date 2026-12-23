"""Provisional harmonic phase-lift acquisition from authorized real sequences.

Actual packet-clock originals are encoded through E04's learned NCTHW codec.
Fit, residual calibration and final comparison use distinct capture lineages.
No output from this operation is signed or eligible for direct production.
"""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, Concat, Filter, Fold, G, I, L, Len, List, Map, Program, Q, R, Require, T, V
from .animation_loop_observation_native import CODEC_LIMITS
from .animation_phase_native import PHASE_TRANSITION_EVIDENCE, phase_fit_scope, phase_transition_keys
from .contracts import OwnedFault
from .production_native import native_invocation, resource_functions, scoped_request


PHASE_FIT_OUTPUTS = ("schema", "state", "candidateLift", "measurements", "fit", "enrollment",
            "sourceAcquisitionAuthorized", "productionQualification", "productionRepeatAuthorized")
FIT_OUTPUTS = ("state", "bias", "coefficients", "minimumPivotRatio", "calibratedRmse", "calibration", "checks",
               "partitionSizes", "distinctDecodedChangingFramePairs", "checkedOperator")
ROOTS = {"fit":"fittingEvidence", "calibrate":"calibrationEvidence", "check":"checkingEvidence"}
_COUNT_LIMITS = ("maximumHistories", "maximumCaptureLineage", "maximumSourceBytes",
                 "minimumFitHistories", "minimumCalibrationHistories", "minimumCheckHistories",
                 "miscoverageNumerator", "miscoverageDenominator")
_MAGNITUDES = ("maximumSourceMagnitude", "maximumObservedLatentMagnitude", "maximumCoefficientMagnitude",
               "minimumPivotRatio", "minimumShuffleImprovement", "maximumHeldoutRmse")


def phase_fit_enrollment(raw, phase, actual, namespace, maximum_input, extent, factor, latent):
    fields = {"schema", "revision", "alignmentGroup", "harmonics", "adjudicator", "policy", *ROOTS.values()}
    def name(value):
        return isinstance(value, str) and 0 < len(value) <= 512
    if not isinstance(raw,dict) or set(raw)!=fields or raw["schema"]!="asterion.planar-phase-fit-enrollment/1":
        raise OwnedFault("unacquired_planar_phase_fit", "An actual phase association and distinct evidence grants are required")
    if not name(raw["revision"]) or raw["revision"]=="self" or not name(raw["alignmentGroup"]):
        raise OwnedFault("unacquired_planar_phase_fit", "An exact enrollment revision and shared declared phase landmark are required")
    adjudicator=raw["adjudicator"]
    if not isinstance(adjudicator,dict) or set(adjudicator)!={"namespace","object"} or not all(map(name,adjudicator.values())) or adjudicator["namespace"]==namespace:
        raise OwnedFault("unacquired_planar_phase_fit", "Production enrollment needs a separate independently administered adjudicator")
    evidence=[]
    for field in ROOTS.values():
        roots=raw[field]
        if not isinstance(roots,list) or not roots or any(not name(x) or x not in actual for x in roots):
            raise OwnedFault("unacquired_planar_phase_fit", "Fit, calibration and check roots must be actually enrolled", partition=field)
        evidence.extend(roots)
    if len(set(evidence))!=len(evidence):
        raise OwnedFault("unacquired_planar_phase_fit", "Distinct original capture evidence is required across every partition")
    policy=raw["policy"]
    if not isinstance(policy,dict) or set(policy)!={"schema","codec",*_COUNT_LIMITS,*_MAGNITUDES} or policy["schema"]!="asterion.planar-phase-fit-policy/1":
        raise OwnedFault("invalid_planar_phase_fit_policy", "Exact source, numerical and independent comparison limits are required")
    if any(type(policy[k]) is not int or not 1<=policy[k]<2**31 for k in _COUNT_LIMITS):
        raise OwnedFault("invalid_planar_phase_fit_policy", "Phase evidence count and byte limits must be finite positive integers")
    finite_max=float.fromhex("0x1.fffffep+127")
    if any(type(policy[k]) not in (int,float) or not 0<policy[k]<=finite_max for k in _MAGNITUDES):
        raise OwnedFault("invalid_planar_phase_fit_policy", "Finite fitting and observation limits are required")
    if policy["miscoverageNumerator"]>=policy["miscoverageDenominator"] or policy["minimumPivotRatio"]>1 or len(evidence)>policy["maximumHistories"]:
        raise OwnedFault("invalid_planar_phase_fit_policy", "Independent phase fit has incompatible population or numerical limits")
    calibration_count=len(raw["calibrationEvidence"])
    if (calibration_count+1)*(policy["miscoverageDenominator"]-policy["miscoverageNumerator"])>calibration_count*policy["miscoverageDenominator"]:
        raise OwnedFault("invalid_planar_phase_fit_policy", "The enrolled untouched calibration captures cannot support the requested finite residual rank")
    if policy["maximumSourceBytes"]>maximum_input or any(len(raw[ROOTS[key]])<policy[minimum] for key,minimum in
        zip(ROOTS,("minimumFitHistories","minimumCalibrationHistories","minimumCheckHistories"))):
        raise OwnedFault("invalid_planar_phase_fit_policy", "Pre-enrolled evidence must satisfy each actual partition and source limit")
    codec=policy["codec"]
    if not isinstance(codec,dict) or set(codec)!=set(CODEC_LIMITS) or any(type(codec[k]) is not int or not 1<=codec[k]<2**63 for k in CODEC_LIMITS):
        raise OwnedFault("invalid_planar_phase_fit_policy", "The actual original decoder needs bounded frame, pixel, packet and metadata limits")
    window,height,width=extent
    if not window%factor==0 or not 2<=latent[2]<=phase["policy"]["maximumWindowSamples"] or codec["maximumFrames"]<window or codec["maximumFramePixels"]<width*height or codec["maximumPixels"]<width*height*window:
        raise OwnedFault("invalid_planar_phase_fit_policy", "The admitted original window must fit the actual source encoder's exact temporal canvas")
    if type(raw["harmonics"]) is not int or not 1<=raw["harmonics"]<=phase["policy"]["maximumHarmonics"] or 2*raw["harmonics"]+1>phase["policy"]["maximumPeriodFrames"]//factor:
        raise OwnedFault("invalid_planar_phase_fit_policy", "Phase feature count is outside the actual non-aliased acquisition lattice")
    return raw


def phase_capture_functions(namespace, plan, operations, *, allowed_partitions=tuple(ROOTS)):
    enrollment=plan["phase_fit"]
    policy=enrollment["policy"]
    entries={key:operations[name] for key,name in plan["entries"].items()}
    _,channels,times,_,_=plan["latent_shape"]
    factor=plan["codec_factor"]
    functions=resource_functions()
    define=lambda name,args,body:functions.update({"phaseFit."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("phaseFit."+name,*args)
    kind=lambda value,k:G({"op":"match","value":value,"pattern":{"$var":"x","$type":k}},"/matched")
    name=lambda value:T(kind(value,"string"),Both(Q("gt",Len(value),C(0)),Q("le",Len(value),C(512))),C(False))
    unique=lambda items:{"op":"unique","value":items}
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    def every(items,test):
        return Q("eq",Len(Filter(items,test)),Len(items))
    def invoke(key,**inputs):
        return G(native_invocation(namespace,entries[key],R(**inputs)),"/result")
    def query(handle,operation,**fields):
        return {"op":"native.query","request":scoped_request(handle,operation=C(operation),**fields)}
    def stable(handle):
        return R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(handle,"/object"))
    handle,reply,pointer=map(V,("handle","reply","pointer"))
    define("read-exact",["handle","table","pointer"],L([
        ("reply",query(handle,"get",kind=V("table"),id=G(handle,"/object"),pointer=pointer,limit=C(1))),
        ("row",At(Require(Both(G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1)),
            Q("eq",G(reply,"/namespace"),G(handle,"/namespace")),
            T(Q("eq",G(handle,"/revision"),C("self")),Q("ne",G(reply,"/revision"),C("self")),
                Q("eq",G(reply,"/revision"),G(handle,"/revision")))),G(reply,"/records"),"actual-exact-authorized-phase-fit-input"),C(0))),
    ],Require(Both(G(V("row"),"/present"),Q("eq",G(V("row"),"/id"),G(handle,"/object")),
        Q("eq",G(V("row"),"/pointer"),pointer)),G(V("row"),"/value"),"actual-signed-phase-input-record")))

    history,source,ref,descriptor,decision,identity=map(V,("history","source","ref","descriptor","decision","identity"))
    root=G(descriptor,"/root")
    partition=G(descriptor,"/partition")
    alignment=G(descriptor,"/alignment")
    lineage=G(descriptor,"/lineage")
    sha=G(descriptor,"/originalSha256")
    sha_wellformed=T(kind(sha,"string"),Q("eq",Len(sha),C(64)),C(False))
    define("history",["history"],L([
        ("source",G(history,"/capture")),("ref",G(history,"/alignmentWitness")),
        ("scopes",Require(Both(*[name(G(pin,"/"+key)) for pin in (source,ref) for key in ("namespace","revision","object")],
            Q("ne",G(source,"/revision"),C("self")),Q("ne",G(ref,"/revision"),C("self")),
            Q("ne",G(ref,"/namespace"),G(source,"/namespace")),Q("ne",G(ref,"/namespace"),C(namespace))),C(True),
            "phase-alignment-witness-must-be-independently-authorized-and-revision-pinned")),
        ("descriptor",call("read-exact",source,C("objects"),C("/payload/planarPhaseCapture"))),
        ("identity",digest("owned-E04-aligned-phase-capture/v1",descriptor)),
        ("decision",call("read-exact",ref,C("objects"),C("/payload/planarPhaseAlignment"))),
        ("admission",Require(Both(Q("eq",G(descriptor,"/schema"),C("asterion.planar-phase-capture/1")),
            Q("eq",G(descriptor,"/alignmentGroup"),C(enrollment["alignmentGroup"])),
            Q("eq",G(descriptor,"/alignmentAuthority"),R(namespace=G(ref,"/namespace"),object=G(ref,"/object"))),
            Q("eq",G(decision,"/schema"),C("asterion.planar-phase-alignment-witness/1")),
            Q("eq",G(decision,"/capture"),stable(source)),Q("eq",G(decision,"/captureDigest"),identity),
            Q("eq",G(decision,"/actualOriginalLandmarks"),C(True)),
            Q("eq",G(descriptor,"/terminalRole"),C("independently-observed-terminal")),
            Q("eq",G(descriptor,"/alignment/landmarkConvention"),C("aligned-start-and-one-observed-terminal")),
            name(root),Q("in",partition,C(list(allowed_partitions))),name(G(descriptor,"/work")),name(G(descriptor,"/captureRoot")),
            name(G(descriptor,"/originalResource")),sha_wellformed,kind(lineage,"array"),Q("gt",Len(lineage),C(0)),
            Q("le",Len(lineage),C(policy["maximumCaptureLineage"])),every(lineage,name(V("item"))),
            Q("eq",Len(lineage),Len(unique(lineage))),
            Q("le",G(alignment,"/periodFrames"),C(plan["phase_enrollment"]["policy"]["maximumPeriodFrames"]))),C(True),
            "actual-enrolled-phase-capture-with-independent-exact-landmarks")),
    ],R(scope=source,pin=stable(source),descriptor=descriptor,digest=identity,alignmentPin=stable(ref),
        alignmentDigest=digest("owned-E04-authorized-phase-alignment/v1",decision))))

    capture=V("capture")
    original=G(descriptor,"/originalResource")
    access=G(capture,"/scope")
    resource_handle=R(namespace=G(access,"/namespace"),revision=G(access,"/revision"),object=original,
        lease=G(access,"/lease",C(None)),lease_epoch=G(access,"/lease_epoch",C(None)),
        generation=G(access,"/generation",C(None)),selector=G(access,"/selector",C(None)),binding=G(access,"/binding",C(None)))
    define("open-window",["capture"],L([
        ("descriptor",G(capture,"/descriptor")),
        ("original",resource_handle),
        ("resourceInfo",G(query(V("original"),"resourceInfo",id=original),"/info")),
        ("sampleBytes",Require(Both(Q("eq",G(V("resourceInfo"),"/sha256"),sha),
            Q("in",G(V("resourceInfo"),"/mime"),C(["video/quicktime","video/mp4","video/webm","video/x-ivf"])),
            Q("gt",G(V("resourceInfo"),"/size"),C(0)),Q("le",G(V("resourceInfo"),"/size"),C(policy["maximumSourceBytes"]))),
            G(V("resourceInfo"),"/size"),"bounded-actually-authorized-original-video-for-phase-fitting")),
        ("window",query(V("original"),"conditionVideo",id=original,mode=C("phase-window"),
            **{key:C(value) for key,value in policy["codec"].items()},
            maximumSourceBytes=C(policy["maximumSourceBytes"]),expectedSourceSha256=sha,track=G(descriptor,"/track",C(None)),
            phaseAcquisition=C({"windowFrames":plan["extent"][0],"height":plan["extent"][1],
                "width":plan["extent"][2],"channels":plan["phase_input_channels"],"codecFactor":factor}),
            alignment=R(mime=G(V("resourceInfo"),"/mime"),startFrame=G(alignment,"/startFrame"),
                phaseZeroFrame=G(alignment,"/phaseZeroFrame"),terminalFrame=G(alignment,"/terminalFrame"),
                phaseZeroTime=G(alignment,"/phaseZeroTime"),terminalTime=G(alignment,"/terminalTime"),
                periodFrames=G(alignment,"/periodFrames"),cadence=G(alignment,"/cadence")))),
        ("observed",Require(Both(Q("eq",G(V("window"),"/observation/sourceSha256"),sha),G(V("window"),"/observation/actualPacketClock"),
            T(Q("eq",G(descriptor,"/track",C(None)),C(None)),C(True),
                Q("eq",G(V("window"),"/observation/track"),G(descriptor,"/track")))),
            G(V("window"),"/observation"),"same-original-packet-source-and-track-observed-for-phase-fit")),
    ],R(root=root,partition=partition,source=G(capture,"/pin"),sourceDescriptorDigest=G(capture,"/digest"),
        alignment=G(capture,"/alignmentPin"),alignmentDigest=G(capture,"/alignmentDigest"),
        original=R(namespace=G(access,"/namespace"),revision=G(access,"/revision"),object=original,
            sha256=G(V("observed"),"/sourceSha256")),observation=V("observed"),media=G(V("window"),"/media"),
        pixelWindowDigest=digest("owned-E04-original-decoded-phase-window/v1",G(V("window"),"/media")))))
    define("measure",["capture"],L([
        ("window",call("open-window",V("capture"))),
        ("observed",Require(G(V("window"),"/observation/temporalPixelsVary"),G(V("window"),"/observation"),
            "actual-changing-source-video-not-encoder-boundary-artifacts")),
        ("features",invoke("phase_input",periodFrames=G(V("observed"),"/periodFrames"),originFrame=G(V("observed"),"/originFrame"),
            strideFrames=C(factor),sampleCount=C(times),harmonics=C(enrollment["harmonics"]))),
        ("latent",G(invoke("phase_encode",media=G(V("window"),"/media")),"/outputs/latent")),
        ("moments",invoke("phase_moments",latent=V("latent"))),
    ],R(**{key:G(V("window"),"/"+key) for key in ("root","partition","source","sourceDescriptorDigest","alignment",
        "alignmentDigest","original","observation","pixelWindowDigest")},phase=V("features"),statistics=V("moments"),
        sourceLatentDigest=digest("owned-E04-exact-source-video-latent/v1",V("latent")))))

    define("identity-keys",["history"],L([("descriptor",G(history,"/descriptor"))],
        unique(Concat(List(R(kind=C("work"),value=G(descriptor,"/work")),R(kind=C("lineage"),value=G(descriptor,"/captureRoot")),
            R(kind=C("bytes"),value=sha)),Map(lineage,R(kind=C("lineage"),value=V("item")))))))
    return functions


def acquisition_program(namespace, plan, operations):
    enrollment=plan["phase_fit"]
    policy=enrollment["policy"]
    entries={key:operations[name] for key,name in plan["entries"].items()}
    _,channels,_,_,_=plan["latent_shape"]
    functions=phase_capture_functions(namespace,plan,operations)
    call=lambda name,*args:Call("phaseFit."+name,*args)
    kind=lambda value,k:G({"op":"match","value":value,"pattern":{"$var":"x","$type":k}},"/matched")
    unique=lambda items:{"op":"unique","value":items}
    def invoke(key,**inputs):
        return G(native_invocation(namespace,entries[key],R(**inputs)),"/result")
    def model(key):
        return call("read-exact",R(namespace=C(namespace),revision=C("self"),object=C(entries[key])),
            C("mechanisms"),C("/payload/nativeModelRevision"))
    fit=V("fit")
    body=L([
        ("sourceModel",model("phase_encode")),("baseModel",model("flow_source")),
        ("modelAuthority",Require(Both(kind(V("baseModel"),"string"),Q("eq",Len(V("baseModel")),C(64)),
            Q("eq",V("sourceModel"),V("baseModel"))),C(True),"actual-source-video-codec-and-production-field-share-owned-model-revision")),
        ("input",Require(Both(kind(I("/histories"),"array"),Q("gt",Len(I("/histories")),C(0)),
            Q("le",Len(I("/histories")),C(policy["maximumHistories"]))),I("/histories"),"bounded-typed-phase-acquisition-captures")),
        ("histories",Map(V("input"),call("history",V("item")))),
        ("partitions",Require(Both(*[Q("eq",Map(Filter(V("histories"),Q("eq",G(V("item"),"/descriptor/partition"),C(key))),
            G(V("item"),"/descriptor/root")),C(enrollment[field])) for key,field in ROOTS.items()]),C(True),
            "fit-calibration-and-evaluation-membership-is-fixed-before-observation")),
        ("keys",Fold(Map(V("histories"),call("identity-keys",V("item"))),C([]),Concat(V("acc"),V("item")))),
        ("disjoint",Require(Q("eq",Len(V("keys")),Len(unique(V("keys")))),C(True),
            "fit-calibration-and-evaluation-originals-works-and-lineages-are-source-disjoint")),
        ("measurements",Map(V("histories"),call("measure",V("item")))),
        ("noIdenticalDecodedWindows",Require(Q("eq",Len(unique(Map(V("measurements"),G(V("item"),"/pixelWindowDigest")))),
            Len(V("measurements"))),C(True),"identical-decoded-media-cannot-cross-phase-evidence-populations")),
        ("fit",invoke("phase_fit_kernel",observations=V("measurements"))),
        ("transitionKeys",phase_transition_keys(V("measurements"),"/observation/exactChangingNonuniformFramePairs")),
        ("transitionEvidence",Require(Q("eq",Len(V("transitionKeys")),G(fit,"/distinctDecodedChangingFramePairs")),
            C(True),"exact-decoded-transition-evidence-rebinds-fit-kernel-observation")),
        ("candidate",T(Q("ne",G(fit,"/coefficients"),C(None)),R(
            schema=C("asterion.planar-phase-lift/1"),kind=C("fitted-harmonic-to-learned-source-latent"),
            baseModelRevision=V("baseModel"),harmonics=C(enrollment["harmonics"]),latentChannels=C(channels),
            channelOrder=C("cos-then-sin-for-each-increasing-harmonic"),fitScope=C(phase_fit_scope(plan)),coefficients=G(fit,"/coefficients"),
            bias=G(fit,"/bias"),fittingEvidence=C(enrollment["fittingEvidence"]),calibrationAuthority=C(enrollment["adjudicator"]),
            fitExposure=R(enrollmentRevision=C(enrollment["revision"]),roots=C([root for k in ROOTS.values() for root in enrollment[k]]),
                captureIdentityKeys=V("keys"),decodedPixelWindows=Map(V("measurements"),G(V("item"),"/pixelWindowDigest")),
                transitionFingerprintSchema=C(PHASE_TRANSITION_EVIDENCE),exactChangingNonuniformFramePairs=V("transitionKeys"))),C(None))),
    ],R(schema=C("asterion.planar-phase-fit-candidate/1"),state=G(fit,"/state"),candidateLift=V("candidate"),
        measurements=V("measurements"),fit=fit,enrollment=R(revision=C(enrollment["revision"]),
            alignmentGroup=C(enrollment["alignmentGroup"]),baseModel=V("baseModel"),
            fittingEvidence=C(enrollment["fittingEvidence"]),calibrationEvidence=C(enrollment["calibrationEvidence"]),
            checkingEvidence=C(enrollment["checkingEvidence"]),targetCalibrationAuthority=C(enrollment["adjudicator"])),
        sourceAcquisitionAuthorized=C(True),productionQualification=C("requires-separately-signed-actual-production-adjudication"),
        productionRepeatAuthorized=C(False)))
    return Program(body,functions)
