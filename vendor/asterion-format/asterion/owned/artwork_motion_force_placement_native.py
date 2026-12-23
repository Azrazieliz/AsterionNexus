"""Time-only external-force transport, signed C1 taper and independent readback."""
from __future__ import annotations

from ..knowledge_motion import _rational
from ..knowledge_motion_force_envelope import PORT as FORCE_ENVELOPE
from ..knowledge_providers import (
    A, At, Both, C, Call, Concat, Either, Filter, Fold, G, L, Len, List, Map, Merge, Q, R, Range, Require, T, V, Z,
)

from .artwork_motion_soft_placement_native import MIXED, soft_target


EXTERNAL="time-only-external-force"
DISPLACEMENT="additive-displacement"
SAFE_TIME_OPERATORS=("add","sub","mul","div","neg","sin","cos","min","max")


def all_(values, test, index="item"):
    return Q("eq",Len(Filter(values,test,index)),Len(values))


def external_force(field):
    driver=G(field,"/nativeDriver")
    return Both(Q("eq",G(field,"/effect"),C("force")),Q("eq",G(driver,"/composition",C("exclusive")),C("additive")),
        Q("in",G(driver,"/basis"),C(["harmonic","periodic-cubic"])),Q("eq",G(driver,"/stateLaw",C(None)),C(None)),
        Q("eq",G(field,"/observationPlan",C(None)),C(None)))


def force_placement_functions():
    f={}
    define=lambda name,args,body:f.update({"artwork.placeForce."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("artwork.placeForce."+name,*args)
    e=V("expression")
    shift=V("shift")
    number=lambda value:R(op=C("constant"),value=value)
    add=lambda *args:R(op=C("add"),args=List(*args))
    is_number=G({"op":"match","value":e,"pattern":{"$var":"scalar","$type":"number"}},"/matched")
    # The source provides the actual retimed force tree. Substitute only the
    # independent clock leaf, never q/v or a sampled approximation.
    define("shift",["expression","shift"],T(is_number,e,
        T(Q("eq",G(e,"/op"),C("constant")),e,T(Q("eq",G(e,"/op"),C("time")),
            add(e,number(shift)),Require(Q("in",G(e,"/op"),C(list(SAFE_TIME_OPERATORS))),
                Merge(e,R(args=Map(G(e,"/args"),call("shift",V("item"),shift)))),
                "external-force-tree-must-be-time-only-and-use-owned-continuous-basis")))))
    field,placement,times=map(V,("field","placement","times"))
    windowed=G(placement,"/windowedForce",C(False))
    phase=G(field,"/phaseExpressions")
    definition=V("part")
    multiply=lambda *xs:R(op=C("mul"),args=List(*xs))
    subtract=lambda a,z:R(op=C("sub"),args=List(a,z))
    divide=lambda a,z:R(op=C("div"),args=List(a,z))
    bound=lambda op,a,z:R(op=C(op),args=List(a,z),tieDerivative=C("left"))
    clamp=lambda x:bound("min",number(C(1.0)),bound("max",number(C(0.0)),x))
    seconds=lambda key:number(_rational(G(placement,"/"+key),floating=True))
    smooth=lambda u:multiply(u,u,subtract(number(C(3.0)),multiply(number(C(2.0)),u)))
    rate=lambda u:multiply(number(C(6.0)),u,subtract(number(C(1.0)),u))
    time_leaf=R(op=C("time"))
    gain=number(G(placement,"/strength"))
    define("window-tree",["placement"],L([
        ("in",clamp(divide(subtract(time_leaf,seconds("startSeconds")),seconds("fadeInSeconds")))),
        ("out",clamp(divide(subtract(seconds("stopSeconds"),time_leaf),seconds("fadeOutSeconds")))),
        ("a",smooth(V("in"))),("z",smooth(V("out"))),
        ("ad",divide(rate(V("in")),seconds("fadeInSeconds"))),
        ("zd",divide(rate(V("out")),seconds("fadeOutSeconds"))),
    ],R(value=multiply(gain,V("a"),V("z")),derivative=multiply(gain,
        subtract(multiply(V("ad"),V("z")),multiply(V("a"),V("zd")))))))
    envelope=V("envelope")
    translated=Map(phase,L([
        ("f",call("shift",G(definition,"/value"),shift)),
        ("fd",call("shift",G(definition,"/derivative"),shift)),
    ],Merge(definition,R(value=T(windowed,multiply(G(envelope,"/value"),V("f")),V("f")),
        derivative=T(windowed,add(multiply(G(envelope,"/value"),V("fd")),multiply(G(envelope,"/derivative"),V("f"))),V("fd")),
        domain=R(start=C(0.0),end=_rational(At(times,Z("sub",Len(times),C(1))),floating=True))))),"part")
    index=V("sampleIndex")
    raw=At(G(field,"/samples"),index)
    owner_window=G(placement,"/sourceForceEnvelopes")
    identity=G(field,"/id")
    define("project",["field","placement","times"],L([
        ("authority",Require(Both(external_force(field),Q("in",G(placement,"/effectScope"),C([EXTERNAL,MIXED])),
            Q("eq",G(field,"/coordinateBinding/scope"),C("receiver-native")),
            Q("gt",Len(phase),C(0)),Q("eq",Len(phase),Len(G(field,"/coordinateBinding/indices"))),
            Q("eq",G(field,"/forceExpressions"),Map(phase,G(V("item"),"/value"))),
            Q("eq",Len(G(field,"/samples")),Len(times)),
            T(windowed,Both(Q("in",identity,{"op":"keys","value":owner_window}),
                Q("eq",At(owner_window,identity),G(field,"/nativeDriver/"+FORCE_ENVELOPE,C(None)))),C(True))),C(True),
            "exact-receiver-native-exogenous-force-tree-and-owned-sample-clock")),
        ("shift",_rational(G(placement,"/sourceTimeShift"),floating=True)),
        ("envelope",T(windowed,call("window-tree",placement),C(None))),
        ("translated",translated),
    ],Merge(field,R(placement=placement,phaseExpressions=V("translated"),
        nativeDriver=Merge(G(field,"/nativeDriver"),R(phaseExpressions=V("translated"))),
        forceExpressions=Map(V("translated"),G(V("item"),"/value")),physicalTimeLawAvailable=C(True),
        sampleProjection=T(windowed,C("owner-enrolled-external-force-with-affine-phase-clock-and-C1-trim"),
            C("owner-enrolled-external-force-with-affine-phase-clock-and-unchanged-amplitude")),
        samples=Map(Range(C(0),Len(times)),T(windowed,Call("artwork.place.project-sample",raw,At(times,index),placement,index),L([
            ("sample",raw),("time",At(times,index)),
        ],Require(Q("eq",G(V("sample"),"/time"),_rational(V("time"),offset=G(placement,"/sourceTimeShift"))),
            Merge(V("sample"),R(time=V("time"),sourceTime=G(V("sample"),"/time"),gain=C(1.0),gainDerivative=C(0.0))),
            "externally-retimed-force-sample-must-keep-its-actual-source-phase"))),"sampleIndex")))))

    cycle=V("cycle")
    sampled=V("sampled")
    fields=G(sampled,"/fields")
    times=G(sampled,"/times")
    count_=V("coordinates")
    k=V("coordinate")
    given=G(V("chosenField"),"/placement",C(None))
    soft=G(sampled,"/softTrajectoryPlacement",C(False))
    external=G(sampled,"/externalForcePlacement",C(False))
    mixed=Both(soft,external)
    field_eligible=lambda field:Either(Both(soft,soft_target(field)),Both(external,external_force(field)))
    chosen_soft=Q("eq",G(V("chosenField"),"/effect"),C("soft-trajectory"))
    sample_step=V("step")
    into=Z("sub",sample_step,G(given,"/firstFrame"))
    until=Z("sub",G(given,"/lastFrameExclusive"),sample_step)
    ramp_in=G(given,"/fadeInFrames")
    ramp_out=G(given,"/fadeOutFrames")
    # Independent ordinal-space Bernstein basis. This does not evaluate the
    # generated mechanical expression or trust its published tapered samples.
    def bernstein(progress):
        return L([("u",progress),("v",A("sub",C(1.0),V("u")))],
            A("add",A("mul",C(3.0),V("v"),V("u"),V("u")),A("mul",V("u"),V("u"),V("u"))))
    windowed_soft=G(given,"/windowedSoft",C(False))
    windowed=T(chosen_soft,windowed_soft,G(given,"/windowedForce",C(False)))
    inside=Both(Q("gt",into,C(0)),Q("gt",until,C(0)))
    independently_expected_gain=T(windowed,
        T(inside,A("mul",G(given,"/strength"),
            T(Q("lt",into,ramp_in),bernstein(A("div",into,ramp_in)),
                T(Q("lt",until,ramp_out),bernstein(A("div",until,ramp_out)),C(1.0)))),C(0.0)),C(1.0))
    def bernstein_rate(remaining,ramp,key,sign):
        return L([("progress",A("div",remaining,ramp)),("span",_rational(G(given,"/"+key),floating=True))],
            A("div",A("mul",C(sign*6.0),G(given,"/strength"),V("progress"),A("sub",C(1.0),V("progress"))),V("span")))
    independently_expected_gain_rate=T(Both(windowed_soft,inside),
        T(Q("lt",into,ramp_in),bernstein_rate(into,ramp_in,"fadeInSeconds",1),
            T(Q("lt",until,ramp_out),bernstein_rate(until,ramp_out,"fadeOutSeconds",-1),C(0.0))),C(0.0))
    call_row=At(G(sampled,"/calls"),G(V("field"),"/sampleCallIndex",G(V("field"),"/sourceIndex")))
    placement_identity=G(V("field"),"/placementId",C(None))
    bind_instance=T(Q("eq",placement_identity,C(None)),C(True),Both(
        Q("eq",placement_identity,G(V("receipt"),"/placement/clipId")),
        Q("eq",G(V("field"),"/sampleCallIndex"),G(V("receipt"),"/sampleCallIndex")),
        Q("eq",G(V("field"),"/sourceIndex"),G(V("receipt"),"/sourceIndex")),
        Q("eq",G(V("field"),"/placement"),G(V("receipt"),"/placement"))))
    owners=Map(fields,L([
        ("receipt",call_row),
        ("sourceFields",G(V("receipt"),"/invocation/result/fields")),
        ("selected",Filter(V("sourceFields"),Q("eq",G(V("item"),"/id"),G(V("field"),"/id")))),
        ("sourceField",At(Require(Both(Q("eq",Len(V("selected")),C(1)),
            Q("eq",G(V("receipt"),"/invocation/result/source"),G(V("receipt"),"/pin")),
            Q("eq",G(V("field"),"/source"),G(V("receipt"),"/pin")),bind_instance),V("selected"),
            "exact-independently-sampled-owner-force-field-receipt"),C(0))),
    ],Require(Both(field_eligible(V("sourceField")),Q("eq",Len(G(V("sourceField"),"/samples")),Len(times)),
        Q("eq",G(V("sourceField"),"/effect"),G(V("field"),"/effect")),
        Q("eq",G(V("sourceField"),"/coordinateBinding"),G(V("field"),"/coordinateBinding"))),
        V("sourceField"),"unchanged-native-force-incidence-and-owner-clock")),"field")
    original_field = L([
        ("receipt",call_row),
        ("sourceFields",G(V("receipt"),"/invocation/result/fields")),
        ("selected",Filter(V("sourceFields"),Q("eq",G(V("item"),"/id"),G(V("field"),"/id")))),
        ("sourceField",At(Require(Both(Q("eq",Len(V("selected")),C(1)),
            Q("eq",G(V("receipt"),"/invocation/result/source"),G(V("receipt"),"/pin")),
            Q("eq",G(V("field"),"/source"),G(V("receipt"),"/pin")),bind_instance),V("selected"),
            "continuous-force-must-use-its-original-owner-invocation"),C(0))),
    ],Require(Both(external_force(V("sourceField")),
        Q("eq",G(V("sourceField"),"/coordinateBinding"),G(V("field"),"/coordinateBinding")),
        Q("eq",G(V("sourceField"),"/forceExpressions"),
            Map(G(V("sourceField"),"/phaseExpressions"),G(V("item"),"/value")))),
        V("sourceField"),"continuous-force-source-must-bind-exact-retargeted-incidence-and-value-law"))
    force_placement=G(V("field"),"/placement",C(None))
    project_seconds=lambda key:_rational(G(force_placement,"/"+key),floating=True)
    law_index=V("lawIndex")
    solver_ordinals=Map(G(V("owner"),"/coordinateBinding/indices"),
        Z("add",C(1),Len(Filter(Range(C(0),law_index),
            Q("in",V("incidence"),G(At(fields,V("item")),"/coordinateBinding/indices"))))),"incidence")
    selected=Filter(Range(C(0),Len(fields)),external_force(At(fields,V("item"))))
    def signed_cubic(source):
        return T(Q("eq",G(source,"/nativeDriver/basis"),C("periodic-cubic")),
            R(controls=G(source,"/nativeDriver/controls"),period=G(source,"/nativeDriver/period"),
                phase=G(source,"/nativeDriver/phase",C(0.0)),
                rationalShift=T(Q("eq",force_placement,C(None)),R(numerator=C(0),denominator=C(1)),
                    G(force_placement,"/sourceTimeShift")),
                sourceClock=R(start=G(call_row,"/invocation/result/clock/start"),end=G(call_row,"/invocation/result/clock/end")),
                derivatives=Map(G(source,"/phaseExpressions"),G(V("item"),"/derivative"))),C(None))
    define("window-input",["sampled","coupledForces"],R(times=times,coupledForces=V("coupledForces"),laws=Map(selected,L([
        ("field",At(fields,law_index)),("owner",original_field),
    ],Merge(R(source=G(V("owner"),"/forceExpressions"),indices=G(V("owner"),"/coordinateBinding/indices"),
        shift=T(Q("eq",force_placement,C(None)),C(0.0),project_seconds("sourceTimeShift")),
        identityClock=Q("eq",force_placement,C(None)),
        cubic=signed_cubic(V("owner")),
        window=T(G(force_placement,"/windowedForce",C(False)),R(start=project_seconds("startSeconds"),
            stop=project_seconds("stopSeconds"),fadeIn=project_seconds("fadeInSeconds"),fadeOut=project_seconds("fadeOutSeconds"),
            gain=G(force_placement,"/strength")),C(None))),
        T(soft,R(solverOrdinals=solver_ordinals),R()))),"lawIndex")))
    curve_source=V("curveSource")
    curve_soft=G(V("field"),"/effect")
    curve_soft=Q("eq",curve_soft,C("soft-trajectory"))
    curve_window=T(curve_soft,G(force_placement,"/windowedSoft",C(False)),G(force_placement,"/windowedForce",C(False)))
    curve_driver=G(curve_source,"/nativeDriver")
    read_state=lambda state:R(coordinates=G(state,"/coordinates"),velocity=G(state,"/velocity"))
    define("feedback-curve-input",["sampled","coupledForces","cycle"],L([
        ("owners",owners),
    ],R(times=times,coupledForces=V("coupledForces"),
        stepClocks=Map(G(cycle,"/frames"),G(V("item"),"/integration/sourceClock")),
        states=Concat(List(read_state(G(cycle,"/initial"))),
            Map(G(cycle,"/frames"),read_state(G(V("item"),"/state")))),
        laws=Map(Range(C(0),Len(fields)),L([
            ("field",At(fields,law_index)),("curveSource",At(V("owners"),law_index)),
        ],R(kind=T(curve_soft,C("soft"),C("external")),indices=G(curve_source,"/coordinateBinding/indices"),
            source=T(curve_soft,Map(G(curve_source,"/phaseExpressions"),G(V("item"),"/value")),G(curve_source,"/forceExpressions")),
            sourceRates=T(curve_soft,Map(G(curve_source,"/phaseExpressions"),G(V("item"),"/derivative")),C(None)),
            stiffness=T(curve_soft,G(curve_driver,"/stiffness"),C(None)),damping=T(curve_soft,G(curve_driver,"/damping"),C(None)),
            shift=T(Q("eq",force_placement,C(None)),C(0.0),project_seconds("sourceTimeShift")),
            identityClock=Q("eq",force_placement,C(None)),cubic=signed_cubic(curve_source),
            window=T(curve_window,R(start=project_seconds("startSeconds"),stop=project_seconds("stopSeconds"),
                fadeIn=project_seconds("fadeInSeconds"),fadeOut=project_seconds("fadeOutSeconds"),gain=G(force_placement,"/strength")),C(None)))),
            "lawIndex"))))
    driver_channels=G(At(fields,V("fieldIndex")),"/coordinateBinding/indices")
    bindings=Fold(Range(C(0),Len(fields)),C([]),L([
        ("own",driver_channels),
        ("entries",Map(Range(C(0),Len(V("own"))),R(field=V("fieldIndex"),local=V("local"),coordinate=At(V("own"),V("local")),
            effect=G(At(fields,V("fieldIndex")),"/effect")),"local")),
    ],Require(Both(Q("gt",Len(V("own")),C(0)),Q("eq",Len({"op":"unique","value":V("own")}),Len(V("own"))),
        all_(V("own"),Both(Q("ge",V("item"),C(0)),Q("lt",V("item"),count_)))),
        {"op":"concat","args":[V("acc"),V("entries")]},"unique-independent-external-force-coordinate-incidence")),"fieldIndex")
    by_coordinate=Map(Range(C(0),count_),Filter(V("bindings"),Q("eq",G(V("item"),"/coordinate"),k)),"coordinate")
    local=G(V("contribution"),"/local")
    owner_driver=G(V("sourceField"),"/nativeDriver")
    solved_force=L([
        ("targetRate",At(G(V("sourceSample"),"/derivative"),local)),
        ("q",At(G(V("frame"),"/state/coordinates"),k)),("v",At(G(V("frame"),"/state/velocity"),k)),
        ("k",G(owner_driver,"/stiffness")),("d",G(owner_driver,"/damping")),
        ("gainRate",independently_expected_gain_rate),
    ],Require(Both(Q("eq",At(G(V("sample"),"/derivative"),local),V("targetRate")),
        Q("eq",G(V("chosenField"),"/nativeDriver/stiffness"),V("k")),
        Q("eq",G(V("chosenField"),"/nativeDriver/damping"),V("d")),
        Q("le",A("abs",A("sub",G(V("sample"),"/gainDerivative",C(0.0)),V("gainRate"))),
            A("mul",C(1e-12),A("max",C(1.0),A("abs",V("gainRate")))))),
        R(force=A("mul",V("expectedGain"),A("add",A("mul",V("k"),A("sub",V("original"),V("q"))),
            A("mul",V("d"),A("sub",V("targetRate"),V("v"))))),
            # Compare at the scale of the actual attenuated feedback terms
            # before cancellation, not at an arbitrary unattenuated scale.
            scale=A("mul",V("expectedGain"),A("add",A("mul",V("k"),A("add",A("abs",V("original")),A("abs",V("q")))),
                A("mul",V("d"),A("add",A("abs",V("targetRate")),A("abs",V("v"))))))),
        "soft-feedback-readback-needs-owner-position-velocity-and-independently-attenuated-feedback-gains"))
    contribution=L([
        ("chosenField",At(fields,G(V("contribution"),"/field"))),
        ("sample",At(G(V("chosenField"),"/samples"),sample_step)),
        ("sourceField",At(V("owners"),G(V("contribution"),"/field"))),
        ("sourceSample",At(G(V("sourceField"),"/samples"),sample_step)),
        ("time",At(times,sample_step)),
        ("sourceTime",T(Q("eq",given,C(None)),V("time"),
            _rational(V("time"),offset=G(given,"/sourceTimeShift")))),
        ("sameClock",Require(Both(Q("eq",G(V("sample"),"/time"),V("time")),
            Q("eq",G(V("sourceSample"),"/time"),V("sourceTime"))),C(True),
            "owner-force-sample-must-share-the-actual-step-clock")),
        ("expectedGain",independently_expected_gain),
        ("original",At(G(V("sourceSample"),"/value"),G(V("contribution"),"/local"))),
        ("shown",At(G(V("sample"),"/value"),G(V("contribution"),"/local"))),
        ("expected",A("mul",V("original"),V("expectedGain"))),
    ],Require(Both(T(Both(chosen_soft,Q("eq",V("expectedGain"),C(0.0))),
            Q("eq",G(V("sample"),"/gain",C(1.0)),C(0.0)),
            Q("le",A("abs",A("sub",G(V("sample"),"/gain",C(1.0)),V("expectedGain"))),C(1e-12))),
        T(chosen_soft,Q("eq",V("shown"),V("original")),
            Q("le",A("abs",A("sub",V("shown"),V("expected"))),
                A("mul",C(1e-12),A("max",C(1e-12),A("abs",V("original"))))))),
        T(chosen_soft,solved_force,R(force=V("expected"),scale=A("abs",V("expected")))),
        "retained-force-or-soft-target-sample-agrees-with-its-raw-owner-value-and-admitted-gain"))
    expected=Map(Range(C(0),count_),L([
        ("summands",Map(At(V("byCoordinate"),k),contribution,"contribution")),
        ("base",At(V("signedActuation"),k)),
        ("total",Fold(V("summands"),V("base"),A("add",V("acc"),G(V("item"),"/force")))),
        ("scale",Fold(V("summands"),A("max",At(V("forceScales"),k),A("abs",V("base"))),
            A("add",V("acc"),G(V("item"),"/scale")))),
        ("residual",A("div",A("abs",A("sub",At(V("evaluated"),k),V("total"))),V("scale"))),
    ],R(generalizedCoordinate=k,scaledDifference=V("residual"))),"coordinate")
    actuation=Call("artwork.actual-correction-load-at-step",V("loads"),V("step"),count_)
    step=L([
        ("frame",At(G(cycle,"/frames"),Z("sub",V("step"),C(1)))),
        ("evaluated",Require(Both(Q("eq",G(V("frame"),"/step"),Z("sub",V("step"),C(1))),
            Q("eq",G(V("frame"),"/forceVerification/state"),C("converged")),
            T(soft,Both(Q("eq",Len(G(V("frame"),"/state/coordinates")),count_),
                Q("eq",Len(G(V("frame"),"/state/velocity")),count_),
                Q("eq",G(V("frame"),"/integration/sourceClock/start"),At(times,Z("sub",sample_step,C(1)))),
                Q("eq",G(V("frame"),"/integration/sourceClock/end"),At(times,sample_step))),C(True)),
            Q("eq",Len(G(V("frame"),"/forceVerification/evaluatedForces")),count_)),
            G(V("frame"),"/forceVerification/evaluatedForces"),"actual-native-coupled-force-balance-before-exogenous-readback")),
        ("signedActuation",actuation),
        ("channels",expected),
    ],Fold(V("channels"),C(0.0),A("max",V("acc"),G(V("item"),"/scaledDifference"))))
    shared=Filter(Range(C(0),count_),L([
        ("effects",Map(At(V("byCoordinate"),k),G(V("item"),"/effect"))),
    ],Both(Q("in",C("force"),V("effects")),Q("in",C("soft-trajectory"),V("effects")))),"coordinate")
    define("verify-cycle",["sampled","cycle","coordinates","forceScales","loads"],L([
        ("shape",Require(Both(Q("eq",Len(G(cycle,"/frames")),Z("sub",Len(times),C(1))),
            Q("eq",Len(V("forceScales")),count_),Q("gt",Len(fields),C(0)),all_(fields,field_eligible(V("item")))),C(True),
            "actual-physical-retimed-source-fields-full-cycle-and-positive-force-grant")),
        ("owners",owners),("bindings",bindings),("byCoordinate",by_coordinate),
        ("errors",Map(Range(C(1),Len(times)),step,"step")),
        ("largest",Fold(V("errors"),C(0.0),A("max",V("acc"),V("item")))),
        # Relative arithmetic allowance for mechanically evaluated trig and
        # source-clock rational-to-f64 ordering, not a physical tolerance or
        # substitute for the native balance/convergence checks above.
        ("verified",Require(Q("le",V("largest"),C(2e-10)),C(True),
            "coupled-forces-must-match-independently-source-sampled-physical-laws")),
    ],Merge(R(state=C("checked-native-force-at-every-solved-step"),sourcePins=Map(G(sampled,"/calls"),G(V("item"),"/pin")),
        maximumScaledDifference=V("largest"),perStepMaximumScaledDifference=V("errors"),
        independentlyReboundPlacedLaws=Map(Filter(fields,Q("ne",G(V("item"),"/placementId",C(None)),C(None))),
            R(clipId=G(V("item"),"/placementId"),callIndex=G(V("item"),"/sampleCallIndex"),
                source=G(V("item"),"/source"),driver=G(V("item"),"/id"),effect=G(V("item"),"/effect"))),
        forceEnvelopeVerification=T(mixed,C("separate-pinned-external-loads-and-target-jets-at-one-actual-receiver-state"),
            T(soft,C("raw-pinned-target-jets-and-actual-solved-receiver-state"),
                C("raw-pinned-owner-samples-and-independent-ordinal-Bernstein-taper"))),
        actuatorLoadsRetained=Q("ne",V("loads"),C(None)),continuousDiscretizationErrorProved=C(False)),
        T(soft,Merge(R(retimedTargetOnly=C(True),receiverFeedbackPreserved=C(True),betweenStepForceBalanceProved=C(False)),
            T(Q("gt",Len(Filter(fields,G(V("item"),"/placement/windowedSoft",C(False)))),C(0)),
                R(feedbackEnvelopeVerification=C("independent-ordinal-Bernstein-gain-and-gain-rate"),
                    targetJetAttenuated=C(False),attenuationAppliesToBothFeedbackTerms=C(True)),R())),R()),
        T(mixed,R(coupledPhysicalTerms=C("additive-external-loads-and-own-soft-feedback"),
            sharedGeneralizedCoordinates=shared,externallyRetimedTermsHaveNoReceiverFeedback=C(True)),R()))))

    return f
