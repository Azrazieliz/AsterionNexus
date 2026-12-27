"""Independently owned periodic, finite and continuously responsive motion.

Finite trajectories retain their actual interval and never wrap. Responsive
drivers have source-owned equations and an explicitly supplied context/state
timeline. They advance together on one clock, not as unrelated animation
presets. The consumer may render or retarget their native fields later.
"""
from copy import deepcopy
from .knowledge_providers import (C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,
    Require,Range,Entries,Obj,Program,keyed,finite,fail,ordinary_contract,owned_profile_domain)


CYCLIC=("harmonic","periodic-cubic")
FINITE=("finite-linear","finite-hermite")
RESPONSIVE=("responsive-state",)


def temporal_domain(driver):
    basis=driver.get("basis")
    if basis in CYCLIC:return "cyclic"
    if basis in FINITE:return "finite"
    if basis in RESPONSIVE:return "responsive"
    fail("unknown_motion_basis","Motion needs its actual temporal law",basis=basis)


def validate_temporal_driver(driver):
    """Check numerical structure only; there is no motion-category restriction."""
    result=deepcopy(driver)
    domain=temporal_domain(result)
    if result.get("timeDomain",domain)!=domain:
        fail("inconsistent_temporal_domain","Motion driver basis disagrees with its temporal domain")
    result["timeDomain"]=domain
    if domain=="finite":
        pieces=result.get("segments")
        if not isinstance(pieces,list) or not pieces:
            fail("unavailable_finite_motion","Finite motion needs its actual observed or authored intervals")
        previous=None;dimensions=None;prior=None;discontinuities=[]
        for piece in pieces:
            start,end=finite(piece["start"]),finite(piece["end"])
            if not start<end or previous is not None and start<previous:
                fail("invalid_finite_motion_clock","Actual finite intervals must have ordered non-overlapping clocks")
            a,b=piece["first"],piece["last"]
            if not isinstance(a,list) or not isinstance(b,list) or not a or len(a)!=len(b) or dimensions is not None and len(a)!=dimensions:
                fail("invalid_finite_motion_shape","Finite motion keeps one consistent actual native field")
            dimensions=len(a)
            for x in a+b:finite(x)
            if previous is not None and start==previous and prior!=a:
                discontinuities.append({"time":start,"left":deepcopy(prior),"right":deepcopy(a),
                    "state":"retained-discrete-transition"})
            if result["basis"]=="finite-hermite":
                for tangent in (piece.get("firstVelocity"),piece.get("lastVelocity")):
                    if not isinstance(tangent,list) or len(tangent)!=dimensions:
                        fail("invalid_finite_motion_tangent","Hermite motion requires its actual endpoint derivatives")
                    for x in tangent:finite(x)
            previous=end;prior=b
        result["interval"]=[pieces[0]["start"],pieces[-1]["end"]]
        result["discontinuities"]=discontinuities
    elif domain=="responsive":
        response=result.get("response")
        if not isinstance(response,dict) or not isinstance(response.get("initial"),list) or not response["initial"] or not isinstance(response.get("rate"),dict) or not response["rate"].get("op"):
            fail("unacquired_responsive_motion","Responsive motion requires an actual initial state and file-owned derivative law")
        for value in response["initial"]:finite(value)
        # Native expression validation belongs to the existing signed compiler.
        # Inputs can address time, context, this state or the coupled state map.
        from .knowledge_providers import _validate_program
        _validate_program(Program(response["rate"],response.get("functions",{})),set())
    return result


def validate_context_timeline(motion):
    """Preserve exact authored physical event times and context patches.
    Receiver rig/shot are supplied by the real consumer, not the file.
    Native responsive integration splits at events without inventing input."""
    timeline=motion.get("contextTimeline")
    if timeline is None:return
    if not isinstance(timeline,dict) or timeline.get("schema")!="asterion.motion-context-timeline/1" or not isinstance(timeline.get("events"),list):
        fail("invalid_motion_context_timeline","An authored Motion context timeline needs its exact event roster")
    prior=-1.
    for event in timeline["events"]:
        if not isinstance(event,dict) or "time" not in event or not isinstance(event["time"],(int,float)) or isinstance(event["time"],bool):
            fail("invalid_motion_context_event","A Motion context event needs an actual physical time")
        time=finite(event["time"])
        if time<0 or time<=prior or not isinstance(event.get("context"),dict):
            fail("invalid_motion_context_clock","Authored context events must have strictly increasing nonnegative physical times and input objects")
        if any(key in event["context"] for key in ("rig","shot")):
            fail("invalid_motion_context_receiver","Authored context cannot overwrite the actual receiver or shot clock")
        prior=time


def temporal_functions():
    from .knowledge_providers import motion_program_functions
    f=motion_program_functions()
    def define(name,parameters,body):f["temporal."+name]={"parameters":parameters,"body":body}
    d,t=V("driver"),V("time")
    piece=V("piece")
    u=V("u");span=V("span")
    p0,p1=V("a"),V("b")
    v0,v1=V("va"),V("vb")
    u2=A("mul",u,u);u3=A("mul",u2,u)
    linear=A("add",p0,A("mul",A("sub",p1,p0),u))
    linear_d=A("div",A("sub",p1,p0),span)
    hermite=A("add",A("mul",A("add",A("mul",C(2),u3),A("mul",C(-3),u2),C(1)),p0),
        A("mul",A("add",u3,A("mul",C(-2),u2),u),span,v0),
        A("mul",A("add",A("mul",C(-2),u3),A("mul",C(3),u2)),p1),
        A("mul",A("sub",u3,u2),span,v1))
    hermite_d=A("add",A("div",A("add",A("mul",A("sub",A("mul",C(6),u2),A("mul",C(6),u)),p0),
        A("mul",A("sub",A("mul",C(6),u),A("mul",C(6),u2)),p1)),span),
        A("mul",A("add",A("mul",C(3),u2),A("mul",C(-4),u),C(1)),v0),
        A("mul",A("sub",A("mul",C(3),u2),A("mul",C(2),u)),v1))
    coord=L([("a",At(G(piece,"/first"),V("i"))),("b",At(G(piece,"/last"),V("i")))],
        T(Q("eq",G(d,"/basis"),C("finite-hermite")),
            L([("va",At(G(piece,"/firstVelocity"),V("i"))),("vb",At(G(piece,"/lastVelocity"),V("i")))],
                R(value=hermite,derivative=hermite_d)),R(value=linear,derivative=linear_d)))
    sample=L([("piece",At(V("hits"),C(0))),("span",A("sub",G(piece,"/end"),G(piece,"/start"))),
        ("u",A("div",A("sub",t,G(piece,"/start")),span)),
        ("values",Map(Range(C(0),Len(G(piece,"/first"))),coord,"i"))],
        R(state=C("supported-finite-motion"),value=Map(V("values"),G(V("item"),"/value")),
            derivative=Map(V("values"),G(V("item"),"/derivative")),interval=List(G(piece,"/start"),G(piece,"/end")),wrap=C(False)))
    # When knots touch, select the right interval except at the terminal end.
    hits=Filter(G(d,"/segments"),Both(Q("ge",t,G(V("item"),"/start")),Q("lt",t,G(V("item"),"/end"))))
    endpoint=Filter(G(d,"/segments"),Q("eq",t,G(V("item"),"/end")))
    define("finite",["driver","time"],L([("interior",hits),
        ("hits",T(Q("gt",Len(V("interior")),C(0)),V("interior"),endpoint))],
        T(Q("gt",Len(V("hits")),C(0)),sample,
            R(state=C("out-of-observation-support"),value=C(None),derivative=C(None),interval=G(d,"/interval"),wrap=C(False)))))
    define("sample",["driver","time"],T(Q("in",G(d,"/basis"),C(list(CYCLIC))),
        Merge(Call("motion.field",d,t),R(state=C("cyclic-motion"),wrap=C(True))),
        T(Q("in",G(d,"/basis"),C(list(FINITE))),Call("temporal.finite",d,t),
            R(state=C("requires-context-and-state"),value=C(None),derivative=C(None),wrap=C(False)))))
    return f


def temporal_sample_program(profile_id):
    f=temporal_functions()
    row=R(id=At(V("entry"),C(0)),target=G(V("driver"),"/target"),frame=G(V("driver"),"/frame"),units=G(V("driver"),"/units"),
        samples=Map(I("/times"),Merge(R(time=V("item")),Call("temporal.sample",V("driver"),V("item")))))
    drivers=Map(Entries(G(V("motion"),"/drivers")),L([("driver",At(V("entry"),C(1)))],row),"entry")
    return Program(L([("motion",owned_profile_domain(profile_id,"motion"))],R(drivers=drivers,scope=C("task-state"),receiverModified=C(False))),f)


def temporal_sample_contract():
    return ordinary_contract("motion","sample-timeline",["times"],["drivers","scope","receiverModified"])


def response_program(motion,profile_id):
    """Coupled RK4 vector integration with an explicit input timeline.

    Driver laws use the source's native coordinates. Every derivative sees
    the same intermediate state map and physical time; source fields remain
    unchanged, and no contact or force claim is invented from the result.
    """
    drivers=keyed(motion["drivers"])
    responsive={name:driver for name,driver in drivers.items() if driver.get("basis") in RESPONSIVE}
    f={}
    for name,driver in responsive.items():
        law=driver["response"]
        # private function names are scoped; dependent helpers may be shared
        # only when they have exactly the same implementation.
        for helper,body in law.get("functions",{}).items():
            if helper in f and f[helper]!=body:fail("conflicting_motion_law","Responsive helpers have conflicting authority",helper=helper)
            f[helper]=deepcopy(body)
        f["temporal.rate/"+name]={"parameters":["state","context","time","drivers"],"body":deepcopy(law["rate"])}
    state=V("state")
    rates=R(**{name:Call("temporal.rate/"+name,At(state,C(name)),V("context"),V("time"),state) for name in responsive})
    f["temporal.rates"]={"parameters":["state","context","time"],"body":L([("rates",rates)],
        Require(Both(*[Q("eq",Len(At(V("rates"),C(name))),Len(At(state,C(name)))) for name in responsive]),V("rates"),
            "actual-responsive-state-derivative-shape"))}
    def add_scaled(base,delta,scale):
        return Obj(Map(Entries(base),List(At(V("entry"),C(0)),Map(Range(C(0),Len(At(V("entry"),C(1)))),
            A("add",At(At(V("entry"),C(1)),V("i")),A("mul",At(At(delta,At(V("entry"),C(0))),V("i")),scale)),"i")),"entry"))
    half=A("mul",V("dt"),C(.5))
    def rate(s,time):return Call("temporal.rates",s,V("context"),time)
    advanced=Obj(Map(Entries(state),List(At(V("entry"),C(0)),Map(Range(C(0),Len(At(V("entry"),C(1)))),
        A("add",At(At(V("entry"),C(1)),V("i")),A("mul",A("div",V("dt"),C(6)),
            A("add",At(At(V("k1"),At(V("entry"),C(0))),V("i")),
                A("mul",C(2),At(At(V("k2"),At(V("entry"),C(0))),V("i"))),
                A("mul",C(2),At(At(V("k3"),At(V("entry"),C(0))),V("i"))),
                At(At(V("k4"),At(V("entry"),C(0))),V("i"))))),"i")),"entry"))
    f["temporal.step"]={"parameters":["state","context","time","dt"],"body":L([
        ("k1",rate(state,V("time"))),("k2",rate(add_scaled(state,V("k1"),half),A("add",V("time"),half))),
        ("k3",rate(add_scaled(state,V("k2"),half),A("add",V("time"),half))),
        ("k4",rate(add_scaled(state,V("k3"),V("dt")),A("add",V("time"),V("dt"))))],advanced)}
    segment=V("segment")
    step=L([("next",Call("temporal.step",G(V("acc"),"/state"),G(segment,"/context"),G(V("acc"),"/time"),V("dt"))),
        ("time",A("add",G(V("acc"),"/time"),V("dt")))],
        R(state=V("next"),time=V("time"),frames=Concat(G(V("acc"),"/frames"),List(R(time=V("time"),state=V("next"),context=G(segment,"/context"))))))
    segment_run=Require(Both(Q("gt",G(segment,"/duration"),C(0.)),Q("gt",G(segment,"/steps"),C(0))),
        L([("dt",A("div",G(segment,"/duration"),G(segment,"/steps")))],
            Fold(Range(C(0),G(segment,"/steps")),V("acc"),step,"step")),"positive-real-responsive-clock")
    initial=C({name:driver["response"]["initial"] for name,driver in responsive.items()})
    incoming=T(Q("eq",I("/initialState"),C(None)),initial,I("/initialState"))
    checks=Both(Q("eq",Len(Entries(V("initial"))),C(len(responsive))),
        *[Q("eq",Len(At(V("initial"),C(name))),C(len(driver["response"]["initial"]))) for name,driver in responsive.items()])
    body=L([("motion",owned_profile_domain(profile_id,"motion")),("initial",incoming)],Require(
        Both(Q("eq",Obj(Filter(Entries(G(V("motion"),"/drivers")),Q("in",At(V("item"),C(0)),C(list(responsive))))),C(responsive)),checks),
        L([("result",Fold(I("/segments"),R(state=V("initial"),time=I("/start"),frames=List(R(time=I("/start"),state=V("initial")))),segment_run,"segment"))],
            R(final=G(V("result"),"/state"),time=G(V("result"),"/time"),frames=G(V("result"),"/frames"),scope=C("task-state"),
                receiverModified=C(False),empiricalAcceptance=C("required"))),"current-owned-responsive-motion-law-and-state"))
    return Program(body,f)


def response_contract():
    return ordinary_contract("motion","respond",["start","initialState","segments"],["final","time","frames","scope","receiverModified","empiricalAcceptance"],nullable=["initialState"])


def remap_program(profile_id):
    """Retarget evaluated fields by explicit compatible coordinate maps.

    Maps are supplied by the actual receiver correspondence (not identities
    invented by this file). Positions and derivatives use the same linear map,
    with translation applied only to points. Unmapped drivers stay explicit.
    """
    row=V("row");mapping=V("mapping");values=V("values")
    def mv(vector,affine):
        return Map(Range(C(0),Len(G(mapping,"/matrix"))),A("add",
            Fold(Range(C(0),Len(vector)),C(0.),A("add",V("acc"),
                A("mul",At(At(G(mapping,"/matrix"),V("axis")),V("j")),At(vector,V("j")))),"j"),
            T(Both(C(affine),Q("eq",G(mapping,"/valueKind"),C("point"))),At(G(mapping,"/offset"),V("axis")),C(0.))),"axis")
    fit=Require(Both(Q("eq",G(row,"/frame"),G(mapping,"/sourceFrame")),
        Q("eq",G(row,"/units"),G(mapping,"/sourceUnits")),Q("eq",G(row,"/target"),G(mapping,"/sourceTarget")),
        Q("in",G(mapping,"/valueKind"),C(["point","vector"])),Q("gt",Len(G(mapping,"/matrix")),C(0)),
        Q("eq",Len(G(mapping,"/offset")),Len(G(mapping,"/matrix"))),
        Q("eq",Len(Filter(G(mapping,"/matrix"),Q("eq",Len(V("item")),Len(values)))),Len(G(mapping,"/matrix")))),
        R(id=G(row,"/id"),target=G(mapping,"/receiverTarget"),frame=G(mapping,"/receiverFrame"),units=G(mapping,"/receiverUnits"),
            value=mv(values,True),derivative=T(Q("eq",G(row,"/derivative",C(None)),C(None)),C(None),mv(G(row,"/derivative"),False)),
            source=R(driver=G(row,"/id"),target=G(row,"/target"),frame=G(row,"/frame"))),"actual-compatible-motion-coordinate-map")
    # Exact map identity is the driver ID; At avoids concatenating a JSON
    # pointer with an arbitrary role label.
    mapped=L([("source",At(G(V("motion"),"/drivers"),G(row,"/id"))),("values",G(row,"/value"))],
        Require(Both(Q("eq",G(V("source"),"/frame"),G(row,"/frame")),
            Q("eq",G(V("source"),"/target"),G(row,"/target")),Q("eq",G(V("source"),"/units"),G(row,"/units"))),
            T(Q("in",G(row,"/id"),Map(Entries(I("/maps")),At(V("item"),C(0)))),
                L([("mapping",At(I("/maps"),G(row,"/id")))],fit),
                R(id=G(row,"/id"),state=C("unmapped"),source=G(row,"/target"))),
            "actual-owned-motion-field-scope"))
    return Program(L([("motion",owned_profile_domain(profile_id,"motion"))],
        R(fields=Map(I("/fields"),mapped,"row"),scope=C("task-state"),receiverModified=C(False))))


def remap_contract():
    return ordinary_contract("motion","remap-fields",["fields","maps"],["fields","scope","receiverModified"])


def timeline_study_program(namespace,operation,*,responsive=False,drivers=None):
    """Retain actual native field traces as result-owned study objects."""
    fields=["start","initialState","segments"] if responsive else ["times"]
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(operation),
        inputs=R(**{key:I("/"+key) for key in fields}))}
    if responsive:
        metadata=C({name:{key:driver[key] for key in ("target","frame","units")} for name,driver in drivers.items()
            if driver.get("basis") in RESPONSIVE})
        rows=Map(Entries(metadata),L([("id",At(V("entry"),C(0)))],
            Merge(At(V("entry"),C(1)),R(id=V("id"),samples=Map(G(V("actual"),"/result/frames"),
                R(time=G(V("item"),"/time"),value=At(G(V("item"),"/state"),V("id")),
                    context=G(V("item"),"/context",C(None)),state=C("integrated-responsive-motion")))))),"entry")
    else:
        rows=G(V("actual"),"/result/drivers")
    row=V("row")
    identifier={"op":"identity","namespace":C(namespace),"seed":R(source=row,operation=C(operation)),"stream":"K06-native-trajectory"}
    obj=R(id=identifier,kind=C("Object"),type=C("motion:trajectory-study"),authority=C(namespace),
        payload=Merge(row,R(title=Concat(C("Native trajectory · "),G(row,"/id")),role=C("executable.results"),
            constructionReceipt=G(V("actual"),"/receipt"),independentAcceptance=C("required"))))
    return Program(L([("actual",invoke),("objects",Map(rows,obj,"row"))],
        R(objects=V("objects"),outputs=Map(V("objects"),G(V("item"),"/id")),
            scope=C("task-state"),receiverModified=C(False))))


def timeline_study_contract(responsive=False):
    return ordinary_contract("motion","response-study" if responsive else "timeline-study",
        ["start","initialState","segments"] if responsive else ["times"],
        ["objects","outputs","scope","receiverModified"],nullable=["initialState"] if responsive else [])


def retained_motion_task(namespace, operation, task_operation):
    context={"op":"native.query","request":C({"operation":"taskContext"})}
    invoke={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),
        operation=C(operation),inputs=I("/request"))}
    return Program(L([("context",context)],Require(Both(
        Q("eq",G(V("context"),"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(V("context"),"/authenticated"),C(True)),
        Q("eq",G(V("context"),"/entry/mechanism"),C(task_operation)),
        Q("eq",G(V("context"),"/request"),I("/request"))),
        L([("actual",invoke)],R(protocol=C("asterion.continuation/1"),status=C("completed"),
            phase=C("actual-Motion-trajectory-retained"),nativeState=G(V("actual"),"/result"),
            continuation=C(None),retainedArtifacts=C([]))),"authenticated-Motion-study-task")))


def composite_timeline_program(namespace,respond_operation,sample_operation,drivers):
    """Use one actual input clock for all cyclic, finite and responsive fields."""
    respond={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(respond_operation),
        inputs=R(start=I("/start"),initialState=I("/initialState"),segments=I("/segments")))}
    frames=G(V("response"),"/result/frames")
    sample={"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(sample_operation),
        inputs=R(times=Map(frames,G(V("item"),"/time"))))}
    responsive=C([name for name,driver in drivers.items() if driver.get("basis") in RESPONSIVE])
    row=V("row")
    merged=Map(G(V("sample"),"/result/drivers"),T(Q("in",G(row,"/id"),responsive),
        Merge(row,R(samples=Map(frames,R(time=G(V("item"),"/time"),value=At(G(V("item"),"/state"),G(row,"/id")),
            context=G(V("item"),"/context",C(None)),state=C("integrated-responsive-motion"),wrap=C(False))))),row),"row")
    return Program(L([("response",respond),("sample",sample)],
        R(drivers=merged,time=G(V("response"),"/result/time"),finalState=G(V("response"),"/result/final"),
          sourceReceipts=List(G(V("response"),"/receipt"),G(V("sample"),"/receipt")),
          scope=C("task-state"),receiverModified=C(False))))


def composite_timeline_contract():
    return ordinary_contract("motion","composite-timeline",["start","initialState","segments"],
        ["drivers","time","finalState","sourceReceipts","scope","receiverModified"],nullable=["initialState"])


def file_physical_operations(assembly,motion,profile_id):
    """Expose the actual existing mechanics kernels with file-owned policies.

    Non-periodic constraints, inertia and fluid response do not require a
    period or periodic shooting configuration. The caller supplies real
    native state, constraints and collisions. No physical values are invented.
    """
    from .knowledge_providers import _validate_program
    composition=motion.get("compositionPolicy",{})
    policy=motion.get("mechanicalStepPolicy",composition.get("mechanics"))
    if policy is not None:
        program={**deepcopy(policy),"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
            "operation":"constrained-step","warmStart":False}
        _validate_program(program,set())
        inputs=["state","time","dt","damping","forces","forceExpressions","potentialExpression","coordinateUnits",
            "inverseMass","massMatrix","stateScale","forceScale","forceUnits","constraints","controlReceipts",
            "trajectory","collisionGeometry","clock","initialContactImpact","contactImpactBoundary","discoverContactImpact"]
        nullable=["forceExpressions","potentialExpression","inverseMass","massMatrix","forceUnits","initialContactImpact",
            "contactImpactBoundary","discoverContactImpact"]
        if policy.get("forceSolve",{}).get("allowMixedInertialViscousMetric") is True:
            inputs.append("viscousMetric");nullable.append("viscousMetric")
        outputs=["state","coordinateUnits","converged","residuals","trace","constraintVelocityChange","constraintGeneralizedImpulse",
            "forceVerification","continuousVerification","integration","segmentFrames"]
        assembly.program("motion.mechanical-step",program,ordinary_contract("motion","mechanical-step",inputs,outputs,nullable=nullable),
            dependencies=[profile_id])
    fluid=motion.get("fluidResponsePolicy")
    if fluid is not None:
        # The existing conserved-liquid kernel is reusable for actual native
        # channel systems, including one-shot flow and recurring trajectories.
        program={**deepcopy(fluid),"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
            "operation":"conserved-liquid-channel"}
        assembly.program("motion.fluid-response",program,ordinary_contract("motion","fluid-response",
            ["channel","times","trajectory","periodic","coordinates","bindings","initial","collisionGeometry","collidingNativeSurface","clippedForceWindows"],
            ["state","initial","frames","converged","conservation"]),dependencies=[profile_id])
