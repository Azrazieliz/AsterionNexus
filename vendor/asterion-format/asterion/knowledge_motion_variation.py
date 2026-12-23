"""Read-only, owner-bounded amplitude variations of actual native cyclic angles."""
from .knowledge_motion import _rational
from .knowledge_providers import (A,At,Both,C,Call,Filter,Fold,G,I,L,Len,List,Map,Program,Q,R,Range,Require,
    T,V,Z,finite,fail,motion_program_functions,ordinary_contract)

OPERATION="motion.sample-variation"
ROLE="wp04:motion-owned-amplitude-variation"
FIELDS={"minimumAmplitudeScale","maximumAmplitudeScale","maximumAbsoluteAngleRadians"}


def contract():
    return ordinary_contract("motion","sample-variation",["driver","amplitudeScale","times"],
        ["driver","scale","period","samples","source","receiverModified"])


def validate_variation(bounds):
    if (not isinstance(bounds,dict) or set(bounds)!=FIELDS
            or not 0<=finite(bounds["minimumAmplitudeScale"])<=1.<=finite(bounds["maximumAmplitudeScale"])
            or finite(bounds["maximumAbsoluteAngleRadians"])<=0.):
        fail("invalid_motion_variation","A signed scalar angle variation must preserve its nominal source and physical envelope")
    return bounds


def phase_functions():
    full=motion_program_functions()
    return {name:full[name] for name in ("motion.gcd","motion.period","motion.field-by-phase","motion.field-rational")}


def program(profile):
    d,b,scale=(V(v) for v in ("driver","bounds","scale"))
    harmonic=Q("eq",G(d,"/basis"),C("harmonic"))
    i,term=V("i"),V("term")
    controls=G(d,"/controls")
    width=Len(controls)
    def x(offset):
        return At(At(controls,Z("rem",Z("add",Z("add",i,width),C(offset)),width)),C(0))
    def squared(x):
        return A("mul",x,x)
    harmonic_amplitude=A("sqrt",A("add",squared(At(G(term,"/sin"),C(0))),squared(At(G(term,"/cos"),C(0)))))
    amplitude=Fold(G(d,"/harmonics"),C(0.0),A("add",V("acc"),harmonic_amplitude),"term")
    anchor=T(harmonic,At(G(d,"/offset"),C(0)),
        A("div",Fold(controls,C(0.0),A("add",V("acc"),At(V("item"),C(0)))),width))
    # Bound every Catmull–Rom segment by its equivalent cubic Bernstein
    # convex hull; sample times cannot hide an intervening overshoot.
    box=List(x(0),A("add",x(0),A("div",A("sub",x(1),x(-1)),C(6.))),
        A("sub",x(1),A("div",A("sub",x(2),x(0)),C(6.))),x(1))
    changed=lambda value:A("add",V("anchor"),A("mul",scale,A("sub",value,V("anchor"))))
    cubic_extreme=Fold(Range(C(0),width),C(0.0),
        A("max",V("acc"),Fold(box,C(0.0),A("max",V("acc"),A("abs",changed(V("item")))))),"i")
    continuous_bound=T(harmonic,A("add",A("abs",V("anchor")),A("mul",scale,amplitude)),cubic_extreme)
    minimum=G(b,"/minimumAmplitudeScale");maximum=G(b,"/maximumAmplitudeScale")
    ceiling=G(b,"/maximumAbsoluteAngleRadians")
    bounds=Both(Q("in",G(d,"/basis"),C(["harmonic","periodic-cubic"])),
        Q("in",G(d,"/units"),C(["rad",["rad"]])),Q("ge",minimum,C(0)),Q("le",minimum,C(1)),
        Q("ge",maximum,C(1)),Q("gt",ceiling,C(0)),Q("ge",scale,minimum),Q("le",scale,maximum),
        T(harmonic,Q("eq",Len(G(d,"/offset")),C(1)),
            Both(Q("ge",width,C(4)),Q("eq",Len(Filter(controls,Q("eq",Len(V("item")),C(1)))),width))))
    query={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=C(profile),limit=C(1))}
    page=V("page")
    clocks=V("clocks")
    sample_time=V("time")
    samples=Map(clocks,L([("field",Call("motion.field-rational",d,sample_time))],
        R(time=sample_time,value=List(changed(At(G(V("field"),"/value"),C(0)))),
            derivative=List(A("mul",scale,At(G(V("field"),"/derivative"),C(0)))))),"time")
    monotone=Q("eq",Len(Filter(Range(C(1),Len(clocks)),Q("gt",At(clocks,i),
        At(clocks,Z("sub",i,C(1)))),"i")),Z("sub",Len(clocks),C(1)))
    return Program(L([("page",query),("domain",G(At(Require(Q("eq",Len(G(page,"/records")),C(1)),G(page,"/records"),
            "one exact original Motion owner profile"),C(0)),"/payload/data/motion")),
        ("driver",At(G(V("domain"),"/drivers"),I("/driver"))),
        ("bounds",Require(Q("ne",G(d,"/variationBounds",C(None)),C(None)),G(d,"/variationBounds"),
            "selected Motion driver has no signed amplitude variation")),
        ("scale",I("/amplitudeScale")),("admissible",Require(bounds,C(True),"signed amplitude scale or directed angular domain")),
        ("anchor",anchor),("continuous",Require(Q("le",continuous_bound,ceiling),C(True),
            "complete-cycle authored angle envelope; not an endpoint-only check")),
        ("clocks",Map(I("/times"),_rational(V("item"))))],
        Require(Both(Q("gt",Len(clocks),C(0)),monotone),
            R(driver=I("/driver"),scale=scale,period=Call("motion.period",G(d,"/period")),samples=samples,
                source=R(namespace=G(page,"/namespace"),revision=G(page,"/revision"),object=C(profile)),receiverModified=C(False)),
            "ordered exact source variation clock")),
        phase_functions())
