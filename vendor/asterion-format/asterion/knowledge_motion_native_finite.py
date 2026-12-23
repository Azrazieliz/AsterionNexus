"""Finite observed K06 fields. No modular phase, extrapolation or hidden motion."""
from .knowledge_providers import A,At,Both,C,Call,Filter,Fold,I,L,Len,List,Map
from .knowledge_providers import Concat,Merge,Program,Q,R,Range,Require,T,V,Z,ordinary_contract
from .knowledge_motion_component_scale import QUANTITY as COMPONENT_SCALE, UNITS as SCALE_UNITS, valid_scale
from .knowledge_motion import _rational
from .owned.knowledge_reconstruction_native import All,Flat,G as DefaultG,Max,Not,Unique
from .knowledge_motion_finite_rotation import QUANTITY as JOINT_ORIENTATION,functions as quaternion_functions,call as quaternion_call
from .knowledge_motion_native_orientation_fit import original_orientation_fit_functions,orientation_fit_call
from .knowledge_motion_native_affine_fit import affine_original_fit_functions,affine_call,delta,elapsed
from .owned.construction_native import kind_is

FIT_KIND="finite-observed-field"
OPERATION="motion.sample-observed-interval"
PROGRAM_ROLE="wp04:finite-motion-observed-interval"
SCHEMA="asterion.fitted-native-finite-motion/1"


def finite_clock(value):
    """Normalize the existing exact pair input and native rational clock."""
    pair=L([("clockPair",Require(Q("eq",Len(value),C(2)),value,"exact finite Motion numerator/denominator pair"))],
        _rational(R(numerator=At(V("clockPair"),C(0)),denominator=At(V("clockPair"),C(1)))))
    return T(kind_is(value,"array"),pair,_rational(value))


def finite_motion_functions(policy):
    """Use the actual original measurements already admitted to Motion fitting."""
    g=DefaultG
    f=quaternion_functions()
    f.update(original_orientation_fit_functions(policy))
    f.update(affine_original_fit_functions(policy))
    define=lambda name,args,body:f.update({"motion.finite."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.finite."+name,*args)
    fit,selection,segment,knot,time,coordinate=(V(v) for v in ("fit","selection","segment","knot","time","coordinate"))
    start,end=g(segment,"/startClock"),g(segment,"/endClock")
    p0,p1=g(segment,"/first"),g(segment,"/last")
    fraction=A("div",elapsed(start,time),elapsed(start,end))
    difference=A("sub",At(p1,coordinate),At(p0,coordinate))
    interp=A("add",At(p0,coordinate),A("mul",difference,fraction))
    # The exact original clock selects support; only the local elapsed ratio
    # enters binary64 interpolation. Stored endpoint values are returned verbatim.
    define("point",["segment","time"],T(Q("eq",time,start),p0,T(Q("eq",time,end),p1,
        T(Q("eq",g(segment,"/interpolation",None),C("quaternion-shortest-arc")),
            quaternion_call("slerp",p0,p1,fraction),Map(Range(C(0),Len(p0)),interp,"coordinate")))))
    define("visible",["knot"],Both(Q("gt",Len(g(knot,"/value")),C(0)),
        Q("eq",Len(g(knot,"/value")),Len(g(knot,"/visible"))),All(g(knot,"/visible"),Q("eq",V("item"),C(True)))))
    a,b=V("left"),V("right")
    ka,kb=g(a,"/exactTime"),g(b,"/exactTime")
    dt=elapsed(ka,kb)
    close=Q("le",delta(ka,kb),C(policy["maximumInterpolationGap"]))
    rotation=Q("eq",g(fit,"/domain/quantity",None),C(JOINT_ORIENTATION))
    speed=g(fit,"/domain/maximumAngularSpeedRadiansPerSecond",None)
    cap=g(fit,"/domain/maximumRestDeviationRadians",None)
    rest=g(fit,"/domain/restQuaternion",None)
    qa,qb=g(a,"/value"),g(b,"/value")
    safe_arc=Both(Q("gt",quaternion_call("dot",qa,qb),C(1e-6)),
        Q("le",A("add",quaternion_call("distance",rest,qa),g(a,"/sigma")),cap),
        Q("le",A("add",quaternion_call("distance",rest,qb),g(b,"/sigma")),cap),
        Q("le",A("add",quaternion_call("distance",qa,qb),g(a,"/sigma"),g(b,"/sigma")),A("mul",speed,dt)))
    # Scalar/vector intervals are piecewise affine. Unit rotations use a
    # shortest geodesic inside the admitted rest cap: nonnegative signed
    # endpoint dot and the convex spherical cap prove the intervening arc.
    original_support=lambda row:R(actualWorks=g(row,"/fitObservations",1),constrainedBetweenVisibleWorks=g(row,"/boundedFitWorks",0))
    intervals=Map(Range(C(1),Len(g(fit,"/samples"))),L([
        ("left",At(g(fit,"/samples"),Z("sub",V("i"),C(1)))),("right",At(g(fit,"/samples"),V("i")))],
        T(Both(call("visible",a),call("visible",b),Q("gt",kb,ka),close,T(rotation,safe_arc,C(True))),
            Merge(R(start=g(a,"/time"),end=g(b,"/time"),startClock=ka,endClock=kb,
                first=qa,last=qb,sigma=A("max",g(a,"/sigma"),g(b,"/sigma")),
                originalFitSupport=List(original_support(a),original_support(b))),
                T(rotation,R(interpolation=C("quaternion-shortest-arc")),C({}))),C(None))),"i")
    normalized=A("div",A("abs",A("sub",At(g(knot,"/value"),V("i")),At(V("prediction"),V("i")))),
                 A("max",g(knot,"/sigma"),g(segment,"/sigma")))
    residual=Fold(Range(C(0),Len(V("prediction"))),C(0.0),A("max",V("acc"),normalized),"i")
    # Boundary observations are real independent evidence, including when
    # their absolute binary64 time is indistinguishable from an interior key.
    # A boundary contradiction must invalidate the interval, but cannot by
    # itself supply the unseen between-knot coverage required for selection.
    exact_key=lambda row:g(row,"/exactTime")
    selected_knots=Filter(g(V("work"),"/samples"),Both(
        call("visible",V("item")),Q("ge",exact_key(V("item")),start),Q("le",exact_key(V("item")),end)))
    measured=L([("prediction",call("point",segment,g(knot,"/exactTime")))],
               R(work=g(V("work"),"/sourceWork"),time=g(knot,"/time"),exactTime=g(knot,"/exactTime"),kind=C("exact-original"),
                   maximumNormalizedError=T(Q("eq",g(segment,"/interpolation",None),C("quaternion-shortest-arc")),
                       A("div",quaternion_call("distance",g(knot,"/value"),V("prediction")),
                           A("max",g(knot,"/sigma"),g(segment,"/sigma"))),residual)))
    # For an actual decoded linear source, inspect the complete intervening
    # source curve, including both candidate endpoints and all crossed keys.
    # For other sources, only genuine independently visible samples count.
    affine_authored=lambda row:Both(Q("eq",g(segment,"/interpolation",None),C(None)),affine_call("authored",row))
    rotation_authored=lambda row:Both(Q("eq",g(segment,"/interpolation",None),C("quaternion-shortest-arc")),
        orientation_fit_call("authored",row))
    step_authored=lambda row:Both(Q("eq",g(segment,"/interpolation",None),C(None)),affine_call("authored-step",row))
    cubic_authored=lambda row:Both(Q("eq",g(segment,"/interpolation",None),C(None)),affine_call("authored-cubic",row))
    authored=lambda row:T(rotation_authored(row),C(True),T(affine_authored(row),C(True),
        T(step_authored(row),C(True),cubic_authored(row))))
    interior=Filter(V("checks"),Both(Q("gt",exact_key(V("item")),start),Q("lt",exact_key(V("item")),end)))
    ordinary=L([("checks",Map(selected_knots,measured,"knot"))],R(work=g(V("work"),"/sourceWork"),
        scope=C("independently-visible-original-samples"),complete=Q("gt",Len(interior),C(0)),checks=V("checks")))
    # Keep contradictory visible source samples even if an authored source
    # interval has a gap or an ambiguous rotation; they cannot make that
    # incomplete original count as a complete selection work.
    rotation_span=L([("span",orientation_fit_call("span",V("work"),segment))],
        T(g(V("span"),"/complete"),V("span"),Merge(V("span"),
            R(checks=Concat(g(V("span"),"/checks"),g(ordinary,"/checks"))))))
    step_span=L([("span",affine_call("step-span",V("work"),segment))],
        T(g(V("span"),"/complete"),V("span"),Merge(V("span"),
            R(checks=Concat(g(V("span"),"/checks"),g(ordinary,"/checks"))))))
    cubic_span=L([("span",affine_call("cubic-span",V("work"),segment))],
        T(g(V("span"),"/complete"),V("span"),Merge(V("span"),
            R(checks=Concat(g(V("span"),"/checks"),g(ordinary,"/checks"))))))
    observe_work=T(rotation_authored(V("work")),rotation_span,
        T(affine_authored(V("work")),affine_call("span",V("work"),segment),
            T(step_authored(V("work")),step_span,T(cubic_authored(V("work")),cubic_span,ordinary))))
    checks=lambda rows:Flat(Map(rows,g(V("item"),"/checks")))
    within=lambda rows:All(rows,Q("le",g(V("item"),"/maximumNormalizedError"),C(policy["maximumSelectionRms"])))
    # Even an incomplete selection source cannot have its known contradictory
    # observations ignored. It simply cannot count toward complete coverage.
    complete_selection=Filter(V("selectionSpans"),g(V("item"),"/complete"))
    selection_floor=Q("ge",Len(Unique(Map(complete_selection,g(V("item"),"/work")))),C(policy["minimumSelectionWorks"]))
    raw_fit=Filter(V("fitSpans"),g(V("item"),"/authoredCurve"))
    raw_fit_complete=All(raw_fit,Both(g(V("item"),"/complete"),
        All(g(V("item"),"/checks"),Q("le",g(V("item"),"/maximumSourceNormalizedError",2.),C(1.)))))
    other_fit_checks=checks(Filter(V("fitSpans"),Not(g(V("item"),"/authoredCurve"))))
    qualified=L([("selectionSpans",Map(selection,observe_work,"work")),
        ("fitSpans",Map(V("fits"),Merge(observe_work,R(authoredCurve=authored(V("work")))),"work")),
        ("checks",checks(V("selectionSpans"))),("fitChecks",checks(V("fitSpans")))],
        T(Both(selection_floor,within(V("checks")),within(other_fit_checks),raw_fit_complete),
            Merge(segment,R(selectionObservations=V("checks"),fitBetweenKnotObservations=V("fitChecks"),
                selectionSourceSpans=Map(V("selectionSpans"),R(work=g(V("item"),"/work"),scope=g(V("item"),"/scope"),complete=g(V("item"),"/complete"))))),C(None)))
    rows=V("rows")
    select=lambda partition:Filter(rows,Q("eq",g(V("item"),"/partition"),C(partition)))
    fits=V("fits")
    first_fit=At(fits,C(0))
    same_domain=lambda track:Both(Q("eq",g(track,"/domain"),g(first_fit,"/domain")),
        Q("eq",g(track,"/frame"),g(first_fit,"/frame")),Q("eq",g(track,"/representation"),g(first_fit,"/representation")),
        Q("eq",g(track,"/units"),g(first_fit,"/units")),
        Q("eq",Len(g(At(g(track,"/samples"),C(0)),"/value")),Len(g(At(g(first_fit,"/samples"),C(0)),"/value"))))
    separate_roots=lambda cohort:Q("eq",Len(Call("fit.roots",cohort)),Fold(cohort,C(0),Z("add",V("acc"),Len(Call("fit.roots",List(V("item")))))))
    independent=Both(Q("ge",Len(Call("fit.works",fits)),C(policy["minimumFitWorks"])),
        Q("eq",Len(Call("fit.works",fits)),Len(fits)),separate_roots(fits),
        Q("ge",Len(Call("fit.works",selection)),C(policy["minimumSelectionWorks"])),
        Q("eq",Len(Call("fit.works",selection)),Len(selection)),separate_roots(selection),
        All(Call("fit.works",selection),Not(Q("in",V("item"),Call("fit.works",fits)))),
        All(Call("fit.roots",selection),Not(Q("in",V("item"),Call("fit.roots",fits)))),
        All(fits,same_domain(V("item"))),All(selection,same_domain(V("item"))),
        Q("le",Len(Unique(Map(Filter(Concat(fits,selection),affine_call("authored",V("item"))),
            g(V("item"),"/sourceChannelPath")))),C(1)))
    # Intersect the actual independent uncertainty boxes. A raw curve may
    # constrain a knot from another work, never count as a new observation.
    matched=V("matched")
    earlier=At(matched,C(0))
    lower=lambda row:A("sub",At(g(row,"/value"),coordinate),g(row,"/sigma"))
    upper=lambda row:A("add",At(g(row,"/value"),coordinate),g(row,"/sigma"))
    overlap=R(lo=Fold(matched,lower(earlier),A("max",V("acc"),lower(V("item")))),
        hi=Fold(matched,upper(earlier),A("min",V("acc"),upper(V("item")))))
    dimensions=Len(g(At(g(first_fit,"/samples"),C(0)),"/value"))
    empty=R(time=time,exactTime=V("exactTime"),value=Map(Range(C(0),dimensions),C(0.)),
        visible=Map(Range(C(0),dimensions),C(False)),sigma=g(At(g(first_fit,"/samples"),C(0)),"/sigma"),
        originalFitState=C("unknown-or-conflicting-originals"))
    lo,hi=g(V("item"),"/lo"),g(V("item"),"/hi")
    centers=Map(V("enclosures"),A("mul",C(.5),A("add",lo,hi)))
    radii=Map(V("enclosures"),A("mul",C(.5),A("sub",hi,lo)))
    direct=Len(Filter(matched,Q("eq",g(V("item"),"/kind"),C("exact-original"))))
    combined=L([("enclosures",Map(Range(C(0),dimensions),overlap,"coordinate"))],
        T(All(V("enclosures"),Q("le",lo,hi)),
            R(time=time,exactTime=V("exactTime"),value=centers,visible=Map(V("enclosures"),C(True)),
                sigma=A("max",C(1e-12),Max(radii)),originalFitState=C("intersected-independent-originals"),
                fitObservations=direct,boundedFitWorks=Z("sub",Len(matched),direct)),empty))
    rotation_fit=Q("eq",g(first_fit,"/domain/quantity",None),C(JOINT_ORIENTATION))
    define("joint-knot",["fits","exactTime"],L([("time",_rational(V("exactTime"),floating=True))],
        T(rotation_fit,orientation_fit_call("knot",fits,V("exactTime"),empty),
            L([("matched",Map(fits,affine_call("support",V("item"),V("exactTime"))))],
                T(All(matched,Q("ne",V("item"),C(None))),
                    T(Both(Q("ge",Len(matched),C(policy["minimumFitWorks"])),Q("gt",direct,C(0))),combined,empty),empty)))))
    first_clock=Map(g(first_fit,"/samples"),g(V("item"),"/exactTime"))
    barriers=Flat(Map(fits,Map(Filter(g(V("track"),"/samples"),Not(call("visible",V("item")))),
        g(V("item"),"/exactTime")),"track"))
    clock={"op":"sort","order":"numeric","value":Unique(T(rotation_fit,Concat(first_clock,barriers),affine_call("clocks",fits))),
        "key":V("item")}
    joint=L([("clock",clock),("boundedClock",Require(Q("le",Len(V("clock")),C(policy["maximumObservations"])),C(True),"bounded actual union of finite Motion clocks"))],
        Merge(first_fit,R(samples=Map(V("clock"),call("joint-knot",fits,V("item"))))))
    fixed_hinge=Q("in",g(first_fit,"/domain/quantity",None),C(["component-hinge-angle","joint-hinge-angle","relative-joint-hinge-angle"]))
    hinge_proof=lambda track:Both(Q("in",g(track,"/extraction/fixedHingeWitness/state",None),C(["verified-original-fixed-hinge-binding","verified-original-relative-joint-binding"])),
        Q("eq",g(track,"/extraction/fixedHingeWitness/domain",None),g(track,"/domain")))
    fixed_sources=T(fixed_hinge,All(rows,hinge_proof(V("item"))),C(True))
    local_sources=T(rotation_fit,All(rows,Both(
            Q("eq",g(V("item"),"/extraction/state",None),C("actual-original-local-skeleton-orientation-reopened")),
            Q("eq",g(V("item"),"/extraction/signedLocalOrientationDomain",None),g(V("item"),"/domain")))),C(True))
    scale_fit=Q("eq",g(first_fit,"/domain/quantity",None),C(COMPONENT_SCALE))
    scale_sources=T(scale_fit,All(rows,Both(
        Q("eq",g(V("item"),"/extraction/state",None),C("actual-original-component-local-scale-reopened")),
        Q("eq",g(V("item"),"/sourceChannelPath",None),C("scale")),
        Q("eq",g(V("item"),"/extraction/signedComponentScaleDomain",None),g(V("item"),"/domain")),
        Q("eq",g(V("item"),"/units"),C(SCALE_UNITS)))),C(True))
    # Periodic fitting still needs a binary64 absolute-time representation,
    # but a finite field only needs exact source order and local elapsed
    # seconds. Do not reject distinct rational original keys merely because
    # their absolute binary64 projections coincide.
    raw_samples=g(V("track"),"/samples")
    exact_sample=L([("clock",finite_clock(g(V("item"),"/time")))],
        Merge(V("item"),R(exactTime=V("clock"),time=_rational(V("clock"),floating=True))))
    observed=V("samples")
    i=V("i")
    previous=At(observed,Z("sub",i,C(1)))
    current=At(observed,i)
    width=Len(g(At(observed,C(0)),"/value"))
    row_ok=Both(Q("eq",Len(g(current,"/value")),width),Q("eq",Len(g(current,"/visible")),width),
        Q("gt",g(current,"/sigma"),C(0)),T(Q("eq",i,C(0)),C(True),
            Q("gt",g(current,"/exactTime"),g(previous,"/exactTime"))))
    define("track",["track"],L([("samples",Map(Require(Both(Q("ge",Len(raw_samples),C(max(2,policy["minimumTrackSamples"]))),
            Q("le",Len(raw_samples),C(policy["maximumObservations"]))),raw_samples,
            "bounded actual finite Motion observation count"),exact_sample))],
        Require(Both(Q("in",g(V("track"),"/representation"),C(["native-2d","native-3d","appearance"])),
            Q("gt",width,C(0)),Q("le",width,C(policy["maximumDimensions"])),
            All(Range(C(0),Len(observed)),row_ok,"i")),Merge(V("track"),R(samples=observed)),
            "actual-observed-finite-motion-region-exact-clock")))
    exact_observations=Map(rows,call("track",V("track")),"track")
    define("reconstruct",["rows"],L([
        ("rows",exact_observations),("fits",select("fit")),("selection",select("selection")),
        ("admitted",Require(Both(independent,fixed_sources,local_sources,scale_sources),C(True),"finite-Motion-needs-separate-commensurable-observed-works")),
        ("fit",T(Q("eq",Len(V("fits")),C(1)),first_fit,joint)),
        ("pieces",Filter(intervals,Q("ne",V("item"),C(None)))),
        ("pieces",T(scale_fit,Filter(V("pieces"),Both(
            valid_scale(g(fit,"/domain/restScale"),g(V("item"),"/first")),
            valid_scale(g(fit,"/domain/restScale"),g(V("item"),"/last")))),V("pieces"))),
        ("pieces",Filter(Map(V("pieces"),qualified,"segment"),Q("ne",V("item"),C(None)))),
    ],Require(Q("gt",Len(V("pieces")),C(0)),R(schema=C(SCHEMA),basis=T(rotation_fit,C("observed-quaternion-shortest-arc"),C("observed-piecewise-affine")),starts=g(At(V("pieces"),C(0)),"/start"),
        ends=g(At(V("pieces"),Z("sub",Len(V("pieces")),C(1))),"/end"),segments=V("pieces"),
        domain=g(fit,"/domain"),frame=g(fit,"/frame"),units=g(fit,"/units"),period=C(None),
        fixedHingeOriginalWitnesses=T(fixed_hinge,Map(rows,g(V("item"),"/extraction/fixedHingeWitness")),C([])),
        localOrientationOriginalWitnesses=T(rotation_fit,Map(rows,R(work=g(V("item"),"/sourceWork"),
            partition=g(V("item"),"/partition"),root=g(V("item"),"/extraction/sourceRoot"),
            companionRoot=g(V("item"),"/extraction/companionRoot",None),
            cameraRoots=g(V("item"),"/extraction/cameraRoots",[]),
            orientationObservation=g(V("item"),"/extraction/orientationObservation",None),
            sha256=g(V("item"),"/extraction/sourceSha256"),pixelOriginals=g(V("item"),"/extraction/pixelOriginals",[]),
            target=g(V("item"),"/extraction/target"))),C([])),
        componentScaleOriginalWitnesses=T(scale_fit,Map(rows,R(work=g(V("item"),"/sourceWork"),
            partition=g(V("item"),"/partition"),root=g(V("item"),"/extraction/sourceRoot"),
            sha256=g(V("item"),"/extraction/sourceSha256"),target=g(V("item"),"/extraction/target"))),C([])),
        wrap=C(False),extrapolation=C(False),forceEvidence=C(False),clockUnits=C("s")),
        "finite-Motion-needs-actual-supported-unseen-between-knot-observations")))
    return f


def contract():
    return ordinary_contract("motion","sample-observed-interval",["system","times"],
        ["state","system","clockUnits","sourceInterval","supportedSegments","frame","units","domain","wrap","samples","receiverModified","empiricalAcceptance"])


def program(laws):
    """Portable normal operation. Exact owned law; receiver never fits it."""
    point,g=V("exactTime"),DefaultG
    segment=V("item")
    contains=lambda low,high:Both(Q(low,point,g(segment,"/startClock")),Q(high,point,g(segment,"/endClock")))
    slope=Map(Range(C(0),Len(g(V("segment"),"/first"))),A("div",A("sub",
        At(g(V("segment"),"/last"),V("i")),At(g(V("segment"),"/first"),V("i"))),
        elapsed(g(V("segment"),"/startClock"),g(V("segment"),"/endClock"))),"i")
    use=V("use")
    start,end=g(use,"/startClock"),g(use,"/endClock")
    p0,p1=g(use,"/first"),g(use,"/last")
    orientation=Q("eq",g(use,"/interpolation",None),C("quaternion-shortest-arc"))
    fraction=A("div",elapsed(start,point),elapsed(start,end))
    affine_point=Map(Range(C(0),Len(p0)),A("add",At(p0,V("i")),A("mul",A("sub",At(p1,V("i")),At(p0,V("i"))),fraction)),"i")
    position=T(Q("eq",point,start),p0,T(Q("eq",point,end),p1,T(orientation,quaternion_call("slerp",p0,p1,fraction),affine_point)))
    segments=g(V("law"),"/segments")
    def body_rate(key):
        chosen=At(V(key),C(0))
        return T(Q("eq",Len(V(key)),C(1)),quaternion_call("body-rate",g(chosen,"/first"),g(chosen,"/last"),
            elapsed(g(chosen,"/startClock"),g(chosen,"/endClock"))),C(None))
    supported=R(time=point,state=C("supported-finite-observation"),value=position,
        derivativeFromLeft=T(Both(Q("eq",orientation,C(False)),Q("eq",Len(V("fromLeft")),C(1))),
            Call("slope",At(V("fromLeft"),C(0))),C(None)),
        derivativeFromRight=T(Both(Q("eq",orientation,C(False)),Q("eq",Len(V("fromRight")),C(1))),
            Call("slope",At(V("fromRight"),C(0))),C(None)))
    rotational_rates=R(angularVelocityFromLeft=body_rate("fromLeft"),angularVelocityFromRight=body_rate("fromRight"),
        angularVelocityUnits=C("rad/s"),angularVelocityFrame=C("local-joint-body"))
    present=L([("use",At(V("hits"),C(0))),("fromLeft",Filter(segments,contains("gt","le"))),
        ("fromRight",Filter(segments,contains("ge","lt")))],
        Merge(supported,T(orientation,rotational_rates,C({}))))
    outside=R(time=point,state=C("out-of-observation-support"),value=C(None),
        derivativeFromLeft=C(None),derivativeFromRight=C(None))
    sample=L([("hits",Filter(segments,contains("ge","le")))],T(Q("gt",Len(V("hits")),C(0)),present,outside))
    monotone=T(Q("le",Len(V("times")),C(1)),C(True),All(Range(C(1),Len(V("times"))),
        Q("gt",At(V("times"),V("i")),At(V("times"),Z("sub",V("i"),C(1)))),"i"))
    result=R(state=C("native-finite-observation"),system=V("selected"),clockUnits=C("s"),
        sourceInterval=List(g(V("law"),"/starts"),g(V("law"),"/ends")),frame=g(V("law"),"/frame"),units=g(V("law"),"/units"),
        domain=g(V("law"),"/domain"),
        supportedSegments=T(Q("eq",Len(V("times")),C(0)),C([]),
            Map(segments,R(start=g(segment,"/startClock"),end=g(segment,"/endClock")))),
        wrap=C(False),samples=Map(V("times"),sample,"exactTime"),receiverModified=C(False),empiricalAcceptance=C("required"))
    keys={"op":"keys","value":V("laws")}
    selected=T(Q("eq",I("/system"),C("")),At(Require(Q("eq",Len(keys),C(1)),keys,
        "choose-one-actual-finite-Motion-system"),C(0)),I("/system"))
    body=L([("laws",laws),("selected",selected),("law",At(V("laws"),V("selected"))),
            ("times",Map(I("/times"),finite_clock(V("item"))))],
        Require(Both(Q("eq",g(V("law"),"/schema"),C(SCHEMA)),monotone),result,"ordered-real-finite-Motion-sample-clock"))
    return Program(body,{**quaternion_functions(),"slope":{"parameters":["segment"],"body":slope}})
