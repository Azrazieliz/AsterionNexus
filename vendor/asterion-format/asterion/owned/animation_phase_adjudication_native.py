"""A/B native production observation under sealed independent assignment.

Only actual learned output and independently reopened conventional pixels
enter this observer. It emits no media or signing/production capability.
"""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, Concat, Filter, Fold, G, I, L, Len, Map, Program, Q, R, Require, T, V, Z
from .animation_phase_acquisition_native import ROOTS, phase_capture_functions
from .animation_phase_native import PHASE_TRANSITION_EVIDENCE, phase_execution_functions, phase_fit_scope, phase_transition_keys
from .contracts import OwnedFault
from .production_native import native_invocation


POLICY_FIELDS=("maximumConditionedRmse","maximumConditionedTransitionRmse","minimumPixelImprovement",
    "minimumTransitionImprovement","minimumOriginalTransitionRms","minimumDirectionSeparation")
OUTPUTS=("schema","state","assignment","liftPin","liftDigest","baseModelRevision","fitScope","comparison","checks",
    "transitionIndependence","independentlyAssigned","signedProductionAdjudication","productionRepeatAuthorized","automaticEnrollment")


def adjudication_enrollment(raw, fit, actual):
    fields={"schema","assignment","productionEvidence","pixelPolicy"}
    if not isinstance(raw,dict) or set(raw)!=fields or raw["schema"]!="asterion.planar-phase-production-adjudication-enrollment/1":
        raise OwnedFault("unacquired_planar_phase_adjudicator","An exact independently controlled A/B production assignment must be enrolled")
    assignment=raw["assignment"]
    if not isinstance(assignment,dict) or set(assignment)!={"namespace","revision","object"} or any(
        not isinstance(s,str) or not 0<len(s)<=512 for s in assignment.values()) or assignment["revision"]=="self":
        raise OwnedFault("unacquired_planar_phase_adjudicator","Actual exact signed independent assignment locator required")
    if {k:assignment[k] for k in ("namespace","object")}!=fit["adjudicator"]:
        raise OwnedFault("wrong_planar_phase_adjudicator","Only the independent authority enrolled for this lift can freeze its production checks")
    roots=raw["productionEvidence"]
    excluded={root for key in ROOTS.values() for root in fit[key]}
    if not isinstance(roots,list) or not 1<=len(roots)<=fit["policy"]["maximumHistories"] or any(
        not isinstance(root,str) or not root or root in excluded or root not in actual for root in roots) or len(roots)!=len(set(roots)):
        raise OwnedFault("invalid_planar_phase_production_partition","Production captures must be distinct from fitting, calibration and source-codec holdouts")
    p=raw["pixelPolicy"]
    if not isinstance(p,dict) or set(p)!=set(POLICY_FIELDS) or any(type(p[key]) not in (int,float) or not 0<p[key]<=2 for key in POLICY_FIELDS):
        raise OwnedFault("invalid_planar_phase_production_policy","Independent full raster, transition and orientation thresholds must be explicitly enrolled")
    return raw


def adjudication_functions(namespace, plan, operations):
    enrollment=plan["phase_adjudication"]
    fit=plan["phase_fit"]
    entries={k:operations[value] for k,value in plan["entries"].items()}
    fit_scope=phase_fit_scope(plan)
    functions=phase_capture_functions(namespace,plan,operations,allowed_partitions=("production-check",))
    functions.update(phase_execution_functions(namespace,plan,entries,harmonics=fit["harmonics"],
        maximum_source=fit["policy"]["maximumSourceMagnitude"],require_variation=False))
    open_=lambda op,*args:Call("phaseFit."+op,*args)
    shared=lambda op,*args:Call("planarShared."+op,*args)
    define=lambda name,args,body:functions.update({"adjudicatePhase."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("adjudicatePhase."+name,*args)
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    unique=lambda items:{"op":"unique","value":items}
    group=fit["alignmentGroup"]
    roots=C(enrollment["productionEvidence"])
    assignment_pin=C(enrollment["assignment"])
    _,channels,_,_,_=plan["latent_shape"]
    weights_len=2*fit["harmonics"]
    lift,assignment,case,capture,window,observed=map(V,("lift","assignment","case","capture","window","observed"))
    def is_a(value,kind):
        return G({"op":"match","value":value,"pattern":{"$var":"item","$type":kind}},"/matched")
    def every(items,predicate,name="item"):
        return Q("eq",Len(Filter(items,predicate,name)),Len(items))
    def stable(handle):
        return R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(handle,"/object"))
    def model(key):
        return open_("read-exact",R(namespace=C(namespace),revision=C("self"),object=C(entries[key])),
            C("mechanisms"),C("/payload/nativeModelRevision"))
    case_index=V("caseIndex")
    define("case-authority",["case","capture"],Require(Both(
        Q("eq",G(case,"/root"),G(capture,"/descriptor/root")),Q("eq",G(case,"/capture"),G(capture,"/pin")),
        Q("eq",G(case,"/alignmentWitness"),G(capture,"/alignmentPin")),Q("eq",G(case,"/roleScope"),C(group)),
        Q("eq",G(case,"/sourceDescriptorDigest"),G(capture,"/digest")),
        Q("eq",G(case,"/alignmentWitnessDigest"),G(capture,"/alignmentDigest")),
        Q("eq",G(case,"/expectedPixelClock"),G(capture,"/descriptor/alignment")),
        Q("eq",G(case,"/phaseDirection"),C("forward-actual-packet-presentation")),
        is_a(G(case,"/instruction"),"string"),Q("ne",G(case,"/seed",C(None)),C(None))),
        C(True),"independent-frozen-production-role-clock-source-and-identical-arm-controls"))
    phase=V("phase")
    control=V("controlPhase")
    true_=V("conditioned")
    wrong=V("control")
    fit_exposure=G(lift,"/fitExposure")
    define("measure",["case","capture","lift"],L([
        ("window",open_("open-window",capture)),
        ("observed",G(window,"/observation")),
        ("digestScope",Require(Q("eq",Q("in",G(window,"/pixelWindowDigest"),G(fit_exposure,"/decodedPixelWindows")),C(False)),
            C(True),"production-adjudication-original-window-was-never-used-before-freeze")),
        ("transitionScope",Require(every(G(observed,"/exactChangingNonuniformFramePairs"),Q("eq",
            Q("in",V("item"),G(fit_exposure,"/exactChangingNonuniformFramePairs")),C(False))),C(True),
            "production-adjudication-original-shares-no-exact-changing-frame-pair-with-training-or-calibration")),
        ("phase",shared("phase",G(observed,"/periodFrames"),G(observed,"/originFrame"))),
        ("controlPhase",shared("phase",G(observed,"/periodFrames"),Z("add",G(observed,"/originFrame"),C(plan["codec_factor"])))),
        ("locked",Require(Q("ne",G(phase,"/frameResidues"),G(control,"/frameResidues")),C(True),
            "observed-eligible-fixed-shuffled-phase-clock-not-a-noop")),
        ("noise",shared("noise",G(case,"/seed"),phase)),
        ("context",shared("context",G(case,"/instruction"),G(case,"/nativeConstruction",C(None)))),
        ("conditioned",shared("render",V("noise"),shared("source",lift,phase),V("context"))),
        ("control",shared("render",V("noise"),shared("source",lift,control),V("context"))),
        ("metrics",G(native_invocation(namespace,entries["phase_pixel_observer"],R(original=G(window,"/media"),clock=observed,
            conditioned=G(true_,"/media"),control=G(wrong,"/media"))),"/result")),
    ],R(root=G(case,"/root"),role=G(case,"/roleScope"),source=G(window,"/source"),original=G(window,"/original"),
        alignment=G(window,"/alignment"),sourceDescriptorDigest=G(window,"/sourceDescriptorDigest"),
        alignmentDigest=G(window,"/alignmentDigest"),originalPacketClock=observed,pixelWindowDigest=G(window,"/pixelWindowDigest"),
        trueResidues=G(phase,"/frameResidues"),controlResidues=G(control,"/frameResidues"),
        truePhaseError=G(V("metrics"),"/truePhaseError"),shuffledPhaseError=G(V("metrics"),"/shuffledPhaseError"),
        sharedInputDigest=digest("owned-E04-A-B-frozen-shared-input/v1",R(seed=G(case,"/seed"),context=V("context"),noise=V("noise"),
            clock=observed,projection=C(fit_scope))),
        observation=V("metrics"),admitted=G(V("metrics"),"/passed"))))
    handle=G(V("request"),"/lift")
    scoped_lift=stable(handle)
    cases=G(assignment,"/cases")
    captures=V("captures")
    beta=G(lift,"/coefficients")
    bias=G(lift,"/bias")
    define("authority",["request"],L([
        ("assignment",open_("read-exact",assignment_pin,C("objects"),C("/payload/planarPhaseProductionAssignment"))),
        ("base",model("flow_source")),
        ("separate",Require(Both(Q("ne",G(handle,"/revision"),C("self")),
            Q("ne",G(handle,"/namespace"),G(assignment_pin,"/namespace")),
            Q("eq",G(assignment,"/schema"),C("asterion.planar-phase-production-assignment/1")),
            Q("eq",G(assignment,"/lift"),scoped_lift),Q("eq",G(assignment,"/baseModelRevision"),V("base")),
            Q("eq",model("codec"),V("base")),Q("eq",model("context"),V("base")),
            Q("eq",G(assignment,"/fitScope"),C(fit_scope)),Q("eq",G(assignment,"/pixelPolicy"),C(enrollment["pixelPolicy"])),
            Q("eq",G(assignment,"/control"),C("fixed-forward-one-owned-codec-cell-phase-shift")),
            is_a(cases,"array"),Q("eq",Map(cases,G(V("item"),"/root")),roots)),C(True),
            "actual-separate-owner-froze-the-lift-model-metric-case-order-and-fixed-control")),
        ("lift",open_("read-exact",handle,C("objects"),C("/payload/planarPhaseLift"))),
        ("liftDigest",digest("owned-planar-phase-lift/v1",lift)),
        ("modelScope",Require(Both(Q("eq",G(assignment,"/liftDigest"),V("liftDigest")),
            Q("eq",G(lift,"/schema"),C("asterion.planar-phase-lift/1")),Q("eq",G(lift,"/kind"),C("fitted-harmonic-to-learned-source-latent")),
            Q("eq",G(lift,"/baseModelRevision"),V("base")),Q("eq",G(lift,"/fitScope"),C(fit_scope)),
            Q("eq",G(lift,"/channelOrder"),C("cos-then-sin-for-each-increasing-harmonic")),
            Q("eq",G(lift,"/harmonics"),C(fit["harmonics"])),Q("eq",G(lift,"/latentChannels"),C(channels)),
            Q("eq",G(lift,"/calibrationAuthority"),C(fit["adjudicator"])),
            Q("eq",G(lift,"/fittingEvidence"),C(fit["fittingEvidence"])),
            is_a(beta,"array"),is_a(bias,"array"),Q("eq",Len(beta),C(channels)),Q("eq",Len(bias),C(channels)),
            every(beta,Both(is_a(V("row"),"array"),Q("eq",Len(V("row")),C(weights_len)),every(V("row"),is_a(V("item"),"number"))),"row"),
            every(bias,is_a(V("item"),"number")),
            Q("eq",G(fit_exposure,"/enrollmentRevision"),C(fit["revision"])),
            Q("eq",G(fit_exposure,"/roots"),C([root for k in ROOTS.values() for root in fit[k]])),
            is_a(G(fit_exposure,"/captureIdentityKeys"),"array"),Q("gt",Len(G(fit_exposure,"/captureIdentityKeys")),C(0)),
            is_a(G(fit_exposure,"/decodedPixelWindows"),"array"),
            Q("eq",Len(G(fit_exposure,"/decodedPixelWindows")),Len(G(fit_exposure,"/roots"))),
            Q("eq",G(fit_exposure,"/transitionFingerprintSchema",C(None)),C(PHASE_TRANSITION_EVIDENCE)),
            is_a(G(fit_exposure,"/exactChangingNonuniformFramePairs",C(None)),"array"),
            Q("le",Len(G(fit_exposure,"/exactChangingNonuniformFramePairs")),C((plan["extent"][0]-1)*sum(len(fit[key]) for key in ROOTS.values()))),
            every(G(fit_exposure,"/exactChangingNonuniformFramePairs"),Both(is_a(V("item"),"string"),Q("eq",Len(V("item")),C(64)))),
            Q("eq",Len(G(fit_exposure,"/exactChangingNonuniformFramePairs")),Len(unique(G(fit_exposure,"/exactChangingNonuniformFramePairs"))))),C(True),
            "actual-source-fit-and-declared-capture-exposure-match-the-independently-pinned-lift")),
    ],R(assignment=assignment,lift=lift,baseModelRevision=V("base"),liftPin=scoped_lift,liftDigest=V("liftDigest"),
        assignmentDigest=digest("owned-E04-frozen-phase-production-assignment/v1",assignment))))
    authority=V("authority")
    fit_history=G(authority,"/lift/fitExposure")
    cases=G(authority,"/assignment/cases")
    define("inputs",["request"],Require(Both(is_a(G(V("request"),"/histories"),"array"),
        Q("eq",Len(G(V("request"),"/histories")),Len(roots))),G(V("request"),"/histories"),
        "only-fixed-untouched-production-histories-may-be-read"))
    define("case-envelope",["case","capture"],L([
        ("bound",call("case-authority",case,capture)),
    ],R(root=G(case,"/root"),capture=G(capture,"/pin"),alignment=G(capture,"/alignmentPin"),
        signedCaseDigest=digest("owned-E04-predeclared-phase-production-case/v1",case),
        sourceDescriptorDigest=G(capture,"/digest"),alignmentWitnessDigest=G(capture,"/alignmentDigest"))))
    define("admit-manifest",["request","authority"],L([
        ("inputs",call("inputs",V("request"))),
        ("captures",Map(V("inputs"),open_("history",V("item")))),
        ("manifest",Map({"op":"range","start":C(0),"end":Len(captures)},
            call("case-envelope",At(cases,case_index),At(captures,case_index)),"caseIndex")),
        ("used",Concat(G(fit_history,"/captureIdentityKeys"),
            Fold(Map(captures,open_("identity-keys",V("item"))),C([]),Concat(V("acc"),V("item"))))),
        ("disjoint",Require(Q("eq",Len(V("used")),Len(unique(V("used")))),C(True),
            "independent-production-captures-disjoint-by-byte-hash-work-and-capture-lineage")),
    ],R(manifest=V("manifest"),captures=captures,identityDigest=digest("owned-E04-frozen-production-partition/v1",V("used")))))
    define("verify-case",["request","authority","caseIndex","expected"],L([
        ("case",At(cases,case_index)),
        ("capture",open_("history",At(call("inputs",V("request")),case_index))),
        ("bound",Require(Q("eq",call("case-envelope",case,capture),V("expected")),C(True),
            "live-reopened-adjudication-case-must-equal-the-signed-frozen-capture-envelope")),
    ],call("measure",case,capture,G(authority,"/lift"))))
    define("finish",["authority","checks"],L([
        ("samePixels",Concat(G(fit_history,"/decodedPixelWindows"),Map(V("checks"),G(V("item"),"/pixelWindowDigest")))),
        ("pairedTransitions",Concat(G(fit_history,"/exactChangingNonuniformFramePairs"),
            phase_transition_keys(V("checks"),"/originalPacketClock/exactChangingNonuniformFramePairs"))),
        ("uniqueTransitions",Len(unique(V("pairedTransitions")))),
        ("uniquePairs",Q("eq",Len(V("pairedTransitions")),V("uniqueTransitions"))),
        ("independentOriginals",Both(Q("eq",Len(V("samePixels")),Len(unique(V("samePixels")))),V("uniquePairs"))),
        ("passed",Both(V("independentOriginals"),every(V("checks"),G(V("item"),"/admitted")))),
    ],R(schema=C("asterion.planar-phase-production-adjudication-draft/1"),
        state=T(V("independentOriginals"),T(V("passed"),C("all-paired-production-checks-observed"),C("negative-or-unresolved-production-checks")),
            C("duplicate-original-media-invalidates-independence")),assignment=assignment_pin,liftPin=G(authority,"/liftPin"),
        liftDigest=G(authority,"/liftDigest"),baseModelRevision=G(authority,"/baseModelRevision"),fitScope=C(fit_scope),
        comparison=C("true-vs-fixed-shuffled-phase-conditioned-independently-reopened-rgba8"),checks=V("checks"),
        transitionIndependence=R(schema=C(PHASE_TRANSITION_EVIDENCE),comparedUniquePairs=V("uniqueTransitions"),
            duplicateFound=Q("eq",V("uniquePairs"),C(False))),
        independentlyAssigned=C(True),signedProductionAdjudication=C(False),productionRepeatAuthorized=C(False),automaticEnrollment=C(False))))
    return functions


def adjudication_program(namespace, plan, operations):
    functions=adjudication_functions(namespace,plan,operations)
    call=lambda name,*args:Call("adjudicatePhase."+name,*args)
    ix=V("index")
    return Program(L([
        ("request",I("")),
        ("authority",call("authority",V("request"))),
        ("sources",call("admit-manifest",V("request"),V("authority"))),
        ("checks",Map({"op":"range","start":C(0),"end":Len(G(V("sources"),"/manifest"))},
            call("measure",At(G(V("authority"),"/assignment/cases"),ix),At(G(V("sources"),"/captures"),ix),
                G(V("authority"),"/lift")),"index")),
    ],call("finish",V("authority"),V("checks"))),functions)
