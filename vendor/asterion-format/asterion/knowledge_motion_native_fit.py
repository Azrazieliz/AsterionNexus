"""Portable periodic Motion reconstruction from actual attributed tracks.

Bounded spectral/lag search retains competing periods. Native track alignment
uses dynamic programming over actual visible samples. The fitted closed basis
owns position and derivative laws; occlusion and independent residuals are
preserved instead of silently filled by a proposed Motion description.
"""
from __future__ import annotations

import math

from .knowledge_providers import C,V,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj,finite,fail
from .owned.knowledge_reconstruction_native import G,All,Not,Unique,Sum,Max,Flat,regression_functions
from .owned.construction_native import kind_is


def motion_functions(policy):
    for field in ("phaseSamples","periodClock","minimumCompleteCycles"):
        if type(policy.get(field)) is not int or policy[field] <= 0:
            fail("invalid_motion_acquisition","Native periodic reconstruction needs an exact finite phase/time domain",field=field)
    for field in ("minimumPeriodSeparation","maximumAlignmentCost","coefficientBound","maximumInterpolationGap"):
        if finite(policy[field]) <= 0:
            fail("invalid_motion_acquisition","Native periodic reconstruction needs its observed uncertainty/work bounds",field=field)
    if policy["phaseSamples"] < 3 or policy["phaseSamples"]*policy["phaseSamples"] > policy["maximumWarpCells"]:
        fail("invalid_motion_acquisition","The admitted DTW workspace cannot contain the complete declared phase cycle")
    selection_separation=finite(policy.get("minimumSelectionPeriodSeparation",policy["minimumPeriodSeparation"]))
    if selection_separation<=0:
        fail("invalid_motion_acquisition","Period selection needs a positive calibrated independent alternative margin")
    basis_kind=policy.get("periodicBasis","harmonic")
    if basis_kind not in ("harmonic","periodic-cubic"):
        fail("invalid_motion_acquisition","An acquired temporal basis must have its actual owned numeric implementation")
    control_count=policy.get("cyclicCubicControls")
    if basis_kind=="periodic-cubic" and (type(control_count) is not int or not 4<=control_count<=policy["phaseSamples"]):
        fail("invalid_motion_acquisition","Periodic cubic needs identifiable independent control support on the admitted phase grid")
    width=1+2*policy["harmonics"] if basis_kind=="harmonic" else control_count
    f=regression_functions(policy)
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    define("motion.time",["clock"],T(kind_is(V("clock"),"object"),
        Require(Q("gt",G(V("clock"),"/denominator"),C(0)),A("div",G(V("clock"),"/numerator"),G(V("clock"),"/denominator")),"actual-motion-clock"),V("clock")))
    if basis_kind=="harmonic":
        angular=A("mul",C(2*math.pi),V("phase"),V("order"))
        define("motion.basis",["phase"],Concat(List(C(1.0)),Flat(Map(C(list(range(1,policy["harmonics"]+1))),
            List(A("sin",angular),A("cos",angular)),"order"))))
    else:
        u,u2,u3=(V(key) for key in ("fraction","square","cube"))
        coefficients=List(
            A("add",A("mul",C(-.5),u),u2,A("mul",C(-.5),u3)),
            A("add",C(1.),A("mul",C(-2.5),u2),A("mul",C(1.5),u3)),
            A("add",A("mul",C(.5),u),A("mul",C(2.),u2),A("mul",C(-1.5),u3)),
            A("add",A("mul",C(-.5),u2),A("mul",C(.5),u3)))
        define("motion.basis",["phase"],L([
            ("coordinate",A("mul",V("phase"),C(control_count))),
            ("integer",A("floor",V("coordinate"))),
            ("base",G({"op":"rational","value":V("integer")},"/numerator")),
            ("fraction",A("sub",V("coordinate"),V("integer"))),
            ("square",A("mul",u,u)),("cube",A("mul",u,u2)),("coefficients",coefficients)],
            Map(Range(C(0),C(control_count)),Sum(Map(C([0,1,2,3]),
                T(Q("eq",Z("rem",Z("add",V("base"),Z("sub",V("offset"),C(1))),C(control_count)),V("control")),
                    At(V("coefficients"),V("offset")),C(0.)),"offset")),"control")))
    track=V("track")
    samples=G(track,"/samples")
    define("motion.track",["track"],Require(Both(Q("ge",Len(samples),C(policy["minimumTrackSamples"])),
        Q("le",Len(samples),C(policy["maximumObservations"])),Q("in",G(track,"/representation"),C(["native-2d","native-3d","appearance"])),
        All(Range(C(0),Len(samples)),Both(Q("eq",Len(G(At(samples,V("i")),"/value")),Len(G(At(samples,C(0)),"/value"))),
            Q("eq",Len(G(At(samples,V("i")),"/visible")),Len(G(At(samples,C(0)),"/value"))),
            Q("gt",G(At(samples,V("i")),"/sigma"),C(0)),T(Q("eq",V("i"),C(0)),C(True),
                Q("gt",Call("motion.time",G(At(samples,V("i")),"/time")),Call("motion.time",G(At(samples,Z("sub",V("i"),C(1))),"/time"))))),"i")),
        Merge(track,R(samples=Map(samples,Merge(V("item"),R(time=Call("motion.time",G(V("item"),"/time"))))))),"actual-observed-motion-region-clock"))
    sample=V("sample")
    define("motion.rows",["track","period","offset"],Map(Filter(G(V("track"),"/samples"),All(G(V("item"),"/visible"),Q("eq",V("item"),C(True)))),
        Merge(sample,R(x=Call("motion.basis",A("sub",A("div",A("sub",G(sample,"/time"),Call("motion.time",G(V("track"),"/phaseOrigin"))),V("period")),V("offset"))),
            y=G(sample,"/value"),sourceWork=G(V("track"),"/sourceWork"))),"sample"))
    define("motion.regress",["rows"],L([("outputs",Len(G(At(V("rows"),C(0)),"/y")))],
        Require(Both(Q("ge",Len(V("rows")),C(max(width,policy["minimumTrackSamples"]))),Q("le",V("outputs"),C(policy["maximumDimensions"]))),
            Call("reg.fit",V("rows"),Map(Range(C(0),V("outputs")),C([[-policy["coefficientBound"],policy["coefficientBound"]]]*width)),
                Map(Range(C(0),V("outputs")),C([0.0]*width))),"identified-native-periodic-basis")))
    define("motion.predict",["beta","phase"],Map(V("beta"),Call("fit.dot",V("item"),Call("motion.basis",V("phase")))))
    # Interpolation cannot bridge a missing/occluded interval. The error stays
    # an explicit predicate, including independent selection tracks.
    before=Filter(G(V("track"),"/samples"),Q("le",G(V("item"),"/time"),V("time")))
    after=Filter(G(V("track"),"/samples"),Q("ge",G(V("item"),"/time"),V("time")))
    def lerp(a,z,t):
        return Map(Range(C(0),Len(a)),A("add",A("mul",A("sub",C(1.),t),At(a,V("axis"))),
            A("mul",t,At(z,V("axis")))),"axis")
    define("motion.unit-quaternion",["q"],L([
        ("norm",A("sqrt",Sum(Map(V("q"),A("mul",V("item"),V("item"))))))],
        Require(Both(Q("eq",Len(V("q")),C(4)),Q("gt",V("norm"),C(0.))),
            Map(V("q"),A("div",V("item"),V("norm"))),"actual-nonsingular-source-rotation")))
    define("motion.slerp",["first","last","fraction"],L([
        ("a",Call("motion.unit-quaternion",V("first"))),("q",Call("motion.unit-quaternion",V("last"))),
        ("dot",Call("fit.dot",V("a"),V("q"))),
        ("z",T(Q("lt",V("dot"),C(0.)),Map(V("q"),A("neg",V("item"))),V("q"))),
        ("angle",A("acos",A("min",C(1.),A("abs",V("dot"))))),
        ("sine",A("sin",V("angle"))),
    ],Call("motion.unit-quaternion",T(Q("eq",V("sine"),C(0.)),lerp(V("a"),V("z"),V("fraction")),
        Map(C([0,1,2,3]),A("div",A("add",
            A("mul",At(V("a"),V("axis")),A("sin",A("mul",A("sub",C(1.),V("fraction")),V("angle")))),
            A("mul",At(V("z"),V("axis")),A("sin",A("mul",V("fraction"),V("angle"))))),V("sine")),"axis")))))
    left_value,right_value=G(V("left"),"/value"),G(V("right"),"/value")
    u=V("fraction")
    u2=A("mul",u,u);u3=A("mul",u2,u)
    cubic_terms=[
        A("add",A("mul",C(2.),u3),A("mul",C(-3.),u2),C(1.)),
        A("mul",V("dt"),A("add",u3,A("mul",C(-2.),u2),u)),
        A("add",A("mul",C(-2.),u3),A("mul",C(3.),u2)),
        A("mul",V("dt"),A("sub",u3,u2)),
    ]
    cubic_fields=(left_value,G(V("left"),"/outgoing"),right_value,G(V("right"),"/incoming"))
    value_at_axis=A("add",*[A("mul",coefficient,At(value,V("axis"))) for coefficient,value in zip(cubic_terms,cubic_fields)])
    curve=Require(Both(Q("eq",Len(G(V("left"),"/outgoing")),Len(left_value)),
        Q("eq",Len(G(V("right"),"/incoming")),Len(right_value))),
        Map(Range(C(0),Len(left_value)),value_at_axis,"axis"),"exact-retained-source-cubic-tangent-pair")
    mode=G(V("track"),"/originalInterpolation",C("LINEAR"))
    rotation=Q("eq",G(V("track"),"/sourceChannelPath",C(None)),C("rotation"))
    produced=T(Either(Q("le",V("dt"),C(0.)),Q("eq",mode,C("STEP"))),left_value,
        T(Q("eq",mode,C("CUBICSPLINE")),curve,
            T(rotation,Call("motion.slerp",left_value,right_value,u),lerp(left_value,right_value,u))))
    define("motion.interpolate",["track","time"],L([("before",before),("after",after)],
        Require(Both(Q("gt",Len(V("before")),C(0)),Q("gt",Len(V("after")),C(0))),L([
            ("left",At(V("before"),Z("sub",Len(V("before")),C(1)))),("right",At(V("after"),C(0))),
            ("dt",A("sub",G(V("right"),"/time"),G(V("left"),"/time"))),
            ("fraction",T(Q("le",V("dt"),C(0.)),C(0.0),A("div",A("sub",V("time"),G(V("left"),"/time")),V("dt"))))],
            Require(Both(Q("in",mode,C(["LINEAR","STEP","CUBICSPLINE"])),
                Q("le",V("dt"),C(policy["maximumInterpolationGap"])),All(G(V("left"),"/visible"),Q("eq",V("item"),C(True))),
                All(G(V("right"),"/visible"),Q("eq",V("item"),C(True)))),R(time=V("time"),value=T(rotation,Call("motion.unit-quaternion",produced),produced),
                    sigma=A("max",G(V("left"),"/sigma"),G(V("right"),"/sigma")),support=List(G(V("left"),"/time"),G(V("right"),"/time")),sourceInterpolation=mode),
                "unobserved-native-motion-interpolation-interval")),"actual-motion-interpolation-extent")))
    define("motion.period-score",["track","period"],L([("completeCycles",Require(Q("ge",A("sub",
        G(At(G(V("track"),"/samples"),Z("sub",Len(G(V("track"),"/samples")),C(1))),"/time"),
        G(At(G(V("track"),"/samples"),C(0)),"/time")),A("mul",V("period"),C(policy["minimumCompleteCycles"]))),C(True),"native-period-needs-complete-observed-cycles")),
        ("rows",Call("motion.rows",V("track"),V("period"),C(0.0))),
        ("state",Call("motion.regress",V("rows"))),
        ("eligible",Filter(G(V("track"),"/samples"),Both(All(G(V("item"),"/visible"),Q("eq",V("item"),C(True))),
            Q("le",A("add",G(V("item"),"/time"),V("period")),
            G(At(G(V("track"),"/samples"),Z("sub",Len(G(V("track"),"/samples")),C(1))),"/time"))))),
        ("lagChecks",Map(V("eligible"),L([
            ("later",{"op":"attempt","value":Call("motion.interpolate",V("track"),A("add",G(V("sample"),"/time"),V("period")))}),
        ],T(G(V("later"),"/accepted"),L([("paired",G(V("later"),"/value"))],R(
            time=G(V("sample"),"/time"), support=G(V("paired"),"/support"),
            loss=Sum(Map(Range(C(0),Len(G(V("sample"),"/value"))),L([
                ("residual",A("div",A("sub",At(G(V("sample"),"/value"),V("i")),
                    At(G(V("paired"),"/value"),V("i"))),A("max",G(V("sample"),"/sigma"),G(V("paired"),"/sigma")))),
            ],A("mul",V("residual"),V("residual"))),"i")))),
            R(time=G(V("sample"),"/time"),loss=C(None),state=C("unobserved-lag-support")))), "sample")),
        ("lags",Filter(V("lagChecks"),Q("ne",G(V("item"),"/loss"),C(None)))),
        ("loss",T(Q("gt",Len(V("lags")),C(0)),A("div",Sum(Map(V("lags"),G(V("item"),"/loss"))),Len(V("lags"))),C(None)))],
        Require(Both(Q("gt",Len(V("lags")),C(0)),
            Q("ge",Len(V("lags")),A("min",Len(V("eligible")),C(policy["minimumTrackSamples"])))),
            R(period=V("period"),spectralLoss=G(V("state"),"/loss"),lagLoss=V("loss"),
              score=A("add",A("div",G(V("state"),"/loss"),Len(V("rows"))),V("loss")),state=V("state"),
              lagSupport=R(eligible=Len(V("eligible")),observed=Len(V("lags")),unknown=Filter(V("lagChecks"),Q("eq",G(V("item"),"/loss"),C(None))))),
            "period-needs-enough-actual-visible-lag-support")))
    # Dynamic programming permits monotone horizontal/vertical/diagonal steps
    # within the acquired warp band. Both endpoints are forced. Backtracking
    # returns actual sample correspondences, never a generated phase curve.
    define("motion.cost",["a","b"],Sum(Map(Range(C(0),Len(G(V("a"),"/value"))),L([
        ("r",A("div",A("sub",At(G(V("a"),"/value"),V("i")),At(G(V("b"),"/value"),V("i"))),
            A("max",G(V("a"),"/sigma"),G(V("b"),"/sigma"))))],A("mul",V("r"),V("r"))),"i")))
    predecessors=Filter(List(List(Z("sub",V("i"),C(1)),Z("sub",V("j"),C(1))),List(Z("sub",V("i"),C(1)),V("j")),List(V("i"),Z("sub",V("j"),C(1)))),
        Both(Q("ge",At(V("item"),C(0)),C(0)),Q("ge",At(V("item"),C(1)),C(0))))
    previous=Map(predecessors,L([("cell",At(V("cells"),Z("add",Z("mul",At(V("item"),C(0)),V("n")),At(V("item"),C(1)))))],
        Merge(V("cell"),R(index=Z("add",Z("mul",At(V("item"),C(0)),V("n")),At(V("item"),C(1)))))))
    cell=L([("i",Z("div",V("index"),V("n"))),("j",Z("rem",V("index"),V("n")))],
        T(Q("le",A("abs",Z("sub",V("i"),V("j"))),C(policy["maximumWarpBand"])),
          L([("options",T(Q("eq",V("index"),C(0)),List(R(cost=C(0.0),valid=C(True),index=C(-1))),Filter(previous,G(V("item"),"/valid"))))],
            T(Q("gt",Len(V("options")),C(0)),L([("best",Fold(V("options"),At(V("options"),C(0)),
                T(Q("lt",G(V("item"),"/cost"),G(V("best"),"/cost")),V("item"),V("best")),"item","best"))],
                R(valid=C(True),cost=A("add",G(V("best"),"/cost"),Call("motion.cost",At(V("reference"),V("i")),At(V("target"),V("j")))),
                    previous=G(V("best"),"/index"))),R(valid=C(False)))),R(valid=C(False))))
    define("motion.align",["reference","target"],L([("n",Len(V("reference"))),
        ("extent",Require(Q("eq",V("n"),Len(V("target"))),Z("mul",V("n"),V("n")),"equal-native-cycle-sampling-domain")),
        ("cells",Fold(Range(C(0),V("extent")),C([]),Concat(V("cells"),List(cell)),"index","cells")),
        ("last",At(V("cells"),Z("sub",V("extent"),C(1))))],Require(Both(G(V("last"),"/valid"),
            Q("le",A("div",G(V("last"),"/cost"),V("n")),C(policy["maximumAlignmentCost"]))),
            L([("walk",Fold(Range(C(0),Z("mul",V("n"),C(2))),R(index=Z("sub",V("extent"),C(1)),pairs=C([])),
                T(Q("lt",G(V("acc"),"/index"),C(0)),V("acc"),L([("i",G(V("acc"),"/index"))],
                    R(index=G(At(V("cells"),V("i")),"/previous"),pairs=Concat(List(List(Z("div",V("i"),V("n")),Z("rem",V("i"),V("n")))),G(V("acc"),"/pairs")))))))],
                R(cost=G(V("last"),"/cost"),pairs=G(V("walk"),"/pairs"),complete=Q("lt",G(V("walk"),"/index"),C(0)))),"unresolved-native-cycle-alignment")))
    # Checking only the phase-grid samples misses occlusion between ticks.
    # Enumerate every raw adjacent interval with positive overlap with the
    # chosen window before sampling or assigning independent cycle evidence.
    exists_overlap = Both(Q("lt",G(V("left"),"/time"),V("end")),Q("gt",G(V("right"),"/time"),V("start")))
    supported_interval = Both(
        Q("le",A("sub",G(V("right"),"/time"),G(V("left"),"/time")),C(policy["maximumInterpolationGap"])),
        All(G(V("left"),"/visible"),Q("eq",V("item"),C(True))),
        All(G(V("right"),"/visible"),Q("eq",V("item"),C(True))))
    interval = L([("left",At(V("samples"),Z("sub",V("index"),C(1)))),("right",At(V("samples"),V("index")))],
        T(exists_overlap,supported_interval,C(True)))
    window = L([("start",A("add",V("origin"),A("mul",V("offset"),V("period")))),
        ("end",A("add",V("start"),V("period"))),("samples",G(V("track"),"/samples"))],
        T(Both(Q("ge",V("start"),V("first")),Q("le",V("end"),V("last")),
            All(Range(C(1),Len(V("samples"))),interval,"index")),
            {"op":"attempt","value":Map(Range(C(0),C(policy["phaseSamples"])),Call("motion.interpolate",V("track"),
                A("add",V("start"),A("mul",V("period"),A("div",V("item"),C(policy["phaseSamples"]-1))))))},
            R(accepted=C(False),value=C(None))))
    define("motion.cycle-window",["track","period","origin","first","last","offset"],window)
    try_window = lambda offset: Call("motion.cycle-window",V("track"),V("period"),V("origin"),V("first"),V("last"),offset)
    search = Fold(Range(C(0),Len(V("samples"))),R(accepted=C(False),value=C(None)),
        T(G(V("acc"),"/accepted"),V("acc"),L([("forward",try_window(V("offset")))],
            T(Either(G(V("forward"),"/accepted"),Q("eq",V("offset"),C(0))),V("forward"),
                try_window(Z("sub",C(0),V("offset")))))),"offset")
    define("motion.cycle",["track","period"],L([
        ("samples",G(V("track"),"/samples")),("origin",Call("motion.time",G(V("track"),"/phaseOrigin"))),
        ("first",G(At(V("samples"),C(0)),"/time")),
        ("last",G(At(V("samples"),Z("sub",Len(V("samples")),C(1))),"/time")),
        ("selected",search),
    ],Require(G(V("selected"),"/accepted"),G(V("selected"),"/value"),"no-complete-visible-native-cycle-in-admitted-track")))
    # Candidate period clocks are exact admitted ticks. Estimated physical
    # time and phase uncertainty remain attached to the resulting driver.
    first=math.ceil(policy["minimumPeriod"]*policy["periodClock"])
    last=math.floor(policy["maximumPeriod"]*policy["periodClock"])
    ticks=sorted({first+(last-first)*i//(policy["periodGrid"]-1) for i in range(policy["periodGrid"])})
    if len(ticks)<2: fail("invalid_motion_acquisition","The native exact clock cannot resolve the requested period candidate grid")
    candidate=L([("clock",V("tick")),("period",A("div",V("tick"),C(policy["periodClock"]))),
        ("scores",Map(V("fit"),Call("motion.period-score",V("item"),V("period"))))],
        R(clock=R(numerator=V("clock"),denominator=C(policy["periodClock"])),period=V("period"),score=Sum(Map(V("scores"),G(V("item"),"/score"))),tracks=V("scores")))
    candidates=Map(C(ticks),L([("attempt",{"op":"attempt","value":candidate})],T(G(V("attempt"),"/accepted"),G(V("attempt"),"/value"),C(False))),"tick")
    ordered={"op":"sort","order":"numeric","value":Filter(candidates,Q("ne",V("item"),C(False))),"key":G(V("item"),"/score")}
    define("motion.compute",["rows"],L([("tracks",Map(V("rows"),Call("motion.track",V("item")))),
        ("fit",Filter(V("tracks"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("selection",Filter(V("tracks"),Q("eq",G(V("item"),"/partition"),C("selection")))),
        ("scope",G(At(V("tracks"),C(0)),"/domain")),
        ("independent",Require(Both(Q("ge",Len(Call("fit.works",V("fit"))),C(policy["minimumFitWorks"])),
            Q("ge",Len(Call("fit.works",V("selection"))),C(policy["minimumSelectionWorks"])),
            All(Call("fit.works",V("selection")),Not(Q("in",V("item"),Call("fit.works",V("fit"))))),
            All(Call("fit.roots",V("selection")),Not(Q("in",V("item"),Call("fit.roots",V("fit"))))),
            All(V("tracks"),Q("eq",G(V("item"),"/domain"),V("scope")))),C(True),"independent-compatible-native-motion-tracks")),
        ("candidates",ordered)],Require(Q("gt",Len(V("candidates")),C(0)),Call("motion.selected",V("fit"),V("selection"),V("candidates"),V("scope")),"no-identifiable-native-period")))
    aligned=L([("cycle",Call("motion.cycle",V("track"),V("period"))),("alignment",Call("motion.align",V("reference"),V("cycle")))],
        R(track=G(V("track"),"/id"),alignment=V("alignment"),rows=Map(G(V("alignment"),"/pairs"),L([
            ("measured",At(V("cycle"),At(V("pair"),C(1)))),("phase",A("div",At(V("pair"),C(0)),C(policy["phaseSamples"]-1)))],
            R(x=Call("motion.basis",V("phase")),y=G(V("measured"),"/value"),sigma=G(V("measured"),"/sigma"),sourceWork=G(V("track"),"/sourceWork"),
                sourceTimes=G(V("measured"),"/support"),phase=V("phase"))),"pair")))
    define("motion.fit-candidate",["fit","period"],L([
        ("reference",Call("motion.cycle",At(V("fit"),C(0)),V("period"))),
        ("aligned",Map(V("fit"),aligned,"track")),
        ("fitState",Call("motion.regress",Flat(Map(V("aligned"),G(V("item"),"/rows"))))),
    ],R(alignment=V("aligned"),fitState=V("fitState"))))
    original_check=L([
        ("time",G(V("sample"),"/time")),
        ("phase",A("div",A("sub",V("time"),V("origin")),V("period"))),
        ("phaseInCircle",A("sub",V("phase"),A("floor",V("phase")))),
        ("prediction",Call("motion.predict",V("beta"),V("phaseInCircle"))),
        ("actual",G(V("sample"),"/value")),
        ("visible",Filter(Range(C(0),Len(V("actual"))),At(G(V("sample"),"/visible"),V("item")))),
        ("shape",Require(Q("eq",Len(V("prediction")),Len(V("actual"))),C(True),"actual-independent-native-role-and-output-shape")),
        ("errors",Map(V("visible"),A("div",A("sub",At(V("prediction"),V("item")),At(V("actual"),V("item"))),G(V("sample"),"/sigma")))),
    ],R(time=V("time"),observedCoordinates=V("visible"),squaredResidual=Sum(Map(V("errors"),A("mul",V("item"),V("item"))))))
    define("motion.compare-original-track",["track","period","beta"],L([
        ("origin",Call("motion.time",G(V("track"),"/phaseOrigin"))),
        ("visibleSamples",Filter(G(V("track"),"/samples"),Q("in",C(True),G(V("item"),"/visible")))),
        ("admitted",Require(Q("ge",Len(V("visibleSamples")),C(policy["minimumTrackSamples"])),
            V("visibleSamples"),"actual-independent-source-period-comparison-coverage")),
        ("checks",Map(V("admitted"),original_check,"sample")),
    ],R(track=G(V("track"),"/id"),sourceWork=G(V("track"),"/sourceWork"),checks=V("checks"),
        meanSquare=A("div",Sum(Map(V("checks"),G(V("item"),"/squaredResidual"))),Len(V("checks"))))))
    define("motion.evaluate-candidate",["fit","selection","option"],L([
        ("period",G(V("option"),"/period")),
        ("fitted",Call("motion.fit-candidate",V("fit"),V("period"))),
        ("comparisons",Map(V("selection"),Call("motion.compare-original-track",V("item"),V("period"),G(V("fitted"),"/fitState/beta")))),
        ("works",Call("fit.works",V("comparisons"))),
        ("workMeans",Map(V("works"),L([
            ("rows",Filter(V("comparisons"),Q("eq",G(V("item"),"/sourceWork"),V("work")))),
        ],R(sourceWork=V("work"),meanSquare=A("div",Sum(Map(V("rows"),G(V("item"),"/meanSquare"))),Len(V("rows"))))),"work")),
        ("rms",A("sqrt",A("div",Sum(Map(V("workMeans"),G(V("item"),"/meanSquare"))),Len(V("workMeans"))))),
    ],R(candidate=V("option"),fitted=V("fitted"),selectionScore=V("rms"),workMeans=V("workMeans"),sourceChecks=V("comparisons"))))
    # Ambiguous candidate periods compete on the same untouched selection
    # values. Refitting or time-warping the selection track would let
    # different candidates redefine the comparison that selects them.
    summarize=lambda candidate: R(candidate=G(candidate,"/candidate/clock"),
        selectionScore=G(candidate,"/selectionScore"),workMeans=G(candidate,"/workMeans"))
    option_attempt={"op":"attempt","value":Call("motion.evaluate-candidate",V("fit"),V("selection"),V("option"))}
    # Retain only the actual current winner's fit and the runner-up's
    # score, not every candidate's aligned tensors and source checks.
    # A failed alternative still blocks a choice; it never disappears.
    check_option=L([("attempt",option_attempt)],T(G(V("attempt"),"/accepted"),L([
        ("actual",G(V("attempt"),"/value")),
        ("score",G(V("actual"),"/selectionScore")),
        ("knownBest",G(V("acc"),"/best")),
        ("previousScore",G(V("acc"),"/bestScore")),
        ("previousNext",G(V("acc"),"/secondScore")),
        ("wins",T(Q("eq",V("knownBest"),C(None)),C(True),Q("lt",V("score"),V("previousScore")))),
    ],R(best=T(V("wins"),V("actual"),V("knownBest")),
        bestScore=T(V("wins"),V("score"),V("previousScore")),
        secondScore=T(V("wins"),V("previousScore"),
            T(Q("eq",V("previousNext"),C(None)),V("score"),A("min",V("score"),V("previousNext")))),
        complete=G(V("acc"),"/complete"),
        evaluations=Concat(G(V("acc"),"/evaluations"),List(summarize(V("actual")))))),
        Merge(V("acc"),R(complete=C(False),evaluations=Concat(G(V("acc"),"/evaluations"),
            List(R(candidate=G(V("option"),"/clock"),state=C("unresolved-independent-original-coverage"))))))))
    select_with_actual_tracks=L([
        ("ranking",Fold(V("shortlist"),R(best=C(None),bestScore=C(None),secondScore=C(None),
            complete=C(True),evaluations=C([])),check_option,"option")),
        ("complete",Require(Both(G(V("ranking"),"/complete"),Q("ne",G(V("ranking"),"/best"),C(None)),
            Q("ne",G(V("ranking"),"/secondScore"),C(None))),V("ranking"),
            "ambiguous-period-alternative-lacks-independent-visible-support")),
    ],Require(Q("ge",A("sub",G(V("complete"),"/secondScore"),G(V("complete"),"/bestScore")),C(selection_separation)),
        R(chosen=G(V("complete"),"/best"),scope=C("independent-common-original-source-period-comparison"),
            evaluations=G(V("complete"),"/evaluations"),independentProducedCycleAcceptance=C(False)),"ambiguous-native-period-alternatives"))
    define("motion.select-period",["fit","candidates","selection"],L([
        ("leading",At(V("candidates"),C(0))),
        ("shortlist",Filter(V("candidates"),Q("lt",A("sub",G(V("item"),"/score"),G(V("leading"),"/score")),
            C(policy["minimumPeriodSeparation"]))))],
        T(Q("eq",Len(V("shortlist")),C(1)),R(chosen=Call("motion.evaluate-candidate",V("fit"),V("selection"),V("leading")),
            scope=C("separated-by-fit-source-checked-on-independent-originals"),
            evaluations=C([]),independentProducedCycleAcceptance=C(False)),select_with_actual_tracks)))
    fitted=G(V("fitState"),"/beta")
    basis_state=(R(offset=Map(fitted,At(V("item"),C(0))),
        harmonics=Map(C(list(range(1,policy["harmonics"]+1))),R(order=V("order"),
            sin=Map(fitted,At(V("item"),Z("sub",Z("mul",V("order"),C(2)),C(1)))),
            cos=Map(fitted,At(V("item"),Z("mul",V("order"),C(2))))),"order"))
        if basis_kind=="harmonic" else R(controls=Map(Range(C(0),C(control_count)),
            Map(fitted,At(V("item"),V("control"))),"control")))
    original_geometry=G(At(V("fit"),C(0)),"/extraction/measuredArticulation",None)
    corroborated_geometry=Both(Q("ne",original_geometry,C(None)),
        All(Concat(V("fit"),V("selection")),Both(
            Q("eq",G(V("item"),"/extraction/kind",None),C("actual-calibrated-original-stereo-hinge")),
            Q("eq",G(V("item"),"/extraction/measuredArticulation",None),original_geometry))))
    define("motion.selected",["fit","selection","candidates","scope"],L([
        ("ranking",Call("motion.select-period",V("fit"),V("candidates"),V("selection"))),
        ("evaluated",G(V("ranking"),"/chosen")),("chosen",G(V("evaluated"),"/candidate")),
        ("fitState",G(V("evaluated"),"/fitted/fitState")),("rms",G(V("evaluated"),"/selectionScore")),
    ],Require(Q("le",V("rms"),C(policy["maximumSelectionRms"])),Merge(R(
        schema=C("asterion.fitted-native-periodic-field/1"),kind=C(basis_kind),basis=C(basis_kind),
        period=G(V("chosen"),"/clock"),phase=C(0.),domain=V("scope"),
        alignment=G(V("evaluated"),"/fitted/alignment"),candidates=V("candidates"),
        periodSelection=R(scope=G(V("ranking"),"/scope"),evaluations=G(V("ranking"),"/evaluations"),
             independentProducedCycleAcceptance=C(False)),
        numericalWitness=V("fitState"),selectionRms=V("rms"),selectionOriginalChecks=G(V("evaluated"),"/sourceChecks"),
        phaseGauge=R(sourceWork=G(At(V("fit"),C(0)),"/sourceWork"),origin=G(At(V("fit"),C(0)),"/phaseOrigin")),
        knownObservedArticulation=T(corroborated_geometry,Merge(original_geometry,R(originalCameras=Map(Concat(V("fit"),V("selection")),
            R(sourceWork=G(V("item"),"/sourceWork"),roots=G(V("item"),"/sourceRoots"),
                sha256=G(V("item"),"/extraction/sourceSha256"),pixelOriginals=G(V("item"),"/extraction/pixelOriginals",[]))))),C(None)),
        hiddenGeometryAndForces=C("not-inferred-from-periodic-fields-alone"),wholeStateSeamAcceptance=C("required")),basis_state),
        "independent-native-motion-fit-not-supported")))
    define("fit.system",["system","rows"],L([("result",{"op":"attempt","value":Call("motion.compute",V("rows"))})],
        T(G(V("result"),"/accepted"),R(system=V("system"),state=C("fitted"),fit=Call("fit.envelope",V("rows"),C("periodic-field"),G(V("result"),"/value"),
            List(R(scope=C("native cyclic Motion reconstruction"),status=C("independent-whole-state-cycle-acceptance-required"),sourceUncertainty=Map(V("rows"),G(V("item"),"/uncertainty",[])))))),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(Call("fit.missing",V("system"),C("Motion reconstruction has unresolved periodicity, observation or cycle alignment")),R(predicate=G(V("result"),"/error")))))))
    # Closure semantics and operational observer equations are fitted through
    # their own actual source measurements, not through the periodic-value
    # regression. All domains still share the same source-work exclusion.
    from .knowledge_motion_native_closure_fit import closure_fit_functions
    f.update(closure_fit_functions(policy))
    from .knowledge_motion_native_physical_fit import physical_fit_functions
    f.update(physical_fit_functions(policy))
    f["motion.fit.periodic"]=f["fit.system"]
    kind=G(At(V("rows"),C(0)),"/kind","periodic-field")
    identified=T(Q("eq",V("kind"),C("closure-observation")),Call("motion.acquire.closure",V("rows")),
        T(Q("eq",V("kind"),C("physical-parameters")),Call("motion.physical.fit",V("rows")),
          Require(Q("eq",V("kind"),C("observation-plan")),Call("motion.acquire.observer",V("rows")),"implemented-native-Motion-acquisition-kind")))
    acquisition=L([("kind",kind),("homogeneous",Require(All(V("rows"),Q("eq",G(V("item"),"/kind","periodic-field"),V("kind"))),C(True),
        "actual-native-Motion-system-has-one-measurement-meaning")),("attempt",{"op":"attempt","value":identified})],
        T(G(V("attempt"),"/accepted"),R(system=V("system"),state=C("fitted"),fit=Call("fit.envelope",V("rows"),V("kind"),G(V("attempt"),"/value"),
            List(R(scope=C("complete source-owned Motion observation/closure semantics"),status=C("requires-independent-produced-cycle-acceptance"))))),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(Call("fit.missing",V("system"),C("Actual complete Motion observation evidence is unresolved")),R(predicate=G(V("attempt"),"/error"))))))
    from .knowledge_motion_native_finite import FIT_KIND,finite_motion_functions
    f.update(finite_motion_functions(policy))
    finite_window=L([
        ("homogeneous",Require(All(V("rows"),Q("eq",G(V("item"),"/kind"),C(FIT_KIND))),C(True),
                               "one-actual-finite-motion-measurement-domain")),
        ("attempt",{"op":"attempt","value":Call("motion.finite.reconstruct",V("rows"))})],
        T(G(V("attempt"),"/accepted"),R(system=V("system"),state=C("fitted"),
            fit=Call("fit.envelope",V("rows"),C(FIT_KIND),G(V("attempt"),"/value"),
                List(R(scope=C("finite original kinematic support only"),status=C("independent-candidate-verification-required"))))),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(
                Call("fit.missing",V("system"),C("No independently supported finite original interval")),
                R(predicate=G(V("attempt"),"/error"))))))
    define("fit.system",["system","rows"],T(Q("eq",kind,C(FIT_KIND)),finite_window,
        T(Q("in",kind,C(["closure-observation","observation-plan","physical-parameters"])),acquisition,
            Call("motion.fit.periodic",V("system"),V("rows")))))
    return f
