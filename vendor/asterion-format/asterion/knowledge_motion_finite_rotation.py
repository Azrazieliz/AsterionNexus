"""Portable bounded local rotations observed in actual signed native rig animation."""
from .knowledge_providers import A,At,Both,C,Call,Fold,L,Len,List,Map,Q,Range,Require,T,V,Z

QUANTITY="joint-local-quaternion"
UNITS="unit-quaternion-xyzw"


def functions():
    f={}
    def define(name,parameters,body):
        f["motion.finite.q-"+name]={"parameters":parameters,"body":body}
    def call(name,*args):
        return Call("motion.finite.q-"+name,*args)
    left,right=V("left"),V("right")
    k=V("qLane")
    axis=Range(C(0),C(4))
    dot=Fold(axis,C(0.0),A("add",V("acc"),A("mul",At(left,k),At(right,k))),"qLane")
    define("dot",["left","right"],dot)
    q=V("q")
    scaled=lambda value,num:Map(axis,A("mul",At(value,k),num),"qLane")
    define("unit",["q"],L([("norm",A("sqrt",call("dot",q,q)))],
        Require(Both(Q("eq",Len(q),C(4)),Q("ge",V("norm"),C(.999)),Q("le",V("norm"),C(1.001))),
            scaled(q,A("div",C(1.),V("norm"))),"actual original unit quaternion")))
    dominant=Fold(Range(C(1),C(4)),C(0),
        T(Q("gt",A("abs",At(q,k)),A("abs",At(q,V("acc")))),k,V("acc")),"qLane")
    define("canonical",["q"],L([("dominant",dominant)],
        T(Q("lt",At(q,V("dominant")),C(0.)),scaled(q,C(-1.)),q)))
    define("align",["left","right"],T(Q("lt",call("dot",left,right),C(0.)),scaled(right,C(-1.)),right))
    cosine=A("max",C(0.),A("min",C(1.),A("abs",call("dot",left,right))))
    define("distance",["left","right"],A("mul",C(2.),A("acos",cosine)))
    angle=V("angle")
    da=V("dq")
    fraction=V("fraction")
    direction=Map(axis,A("sub",At(V("z"),k),A("mul",da,At(left,k))),"qLane")
    slerp=Map(axis,A("add",A("mul",At(left,k),A("cos",A("mul",angle,fraction))),
        A("mul",At(V("delta"),k),A("div",A("sin",A("mul",angle,fraction)),V("sine")))),"qLane")
    lerp=Map(axis,A("add",At(left,k),A("mul",fraction,A("sub",At(V("z"),k),At(left,k)))),"qLane")
    unit_safe=L([("norm",A("sqrt",call("dot",V("raw"),V("raw"))))],
        scaled(V("raw"),A("div",C(1.),V("norm"))))
    define("slerp",["left","right","fraction"],L([
        ("z",call("align",left,right)),("dq",cosine),("angle",A("acos",da)),("sine",A("sin",angle)),
        ("delta",direction),("raw",T(Q("le",V("sine"),C(1e-8)),lerp,slerp)),
    ],unit_safe))
    duration=V("duration")
    a,b,w,z=(At(left,C(i)) for i in range(4))
    A0,B0,W0,Z0=(At(V("z"),C(i)) for i in range(4))
    first=(a,b,w);second=(A0,B0,W0)
    j,l=V("j"),V("l")
    u,v=V("first"),V("second")
    cross_product=A("sub",A("mul",At(u,j),At(v,l)),A("mul",At(u,l),At(v,j)))
    vector_product=A("sub",A("sub",A("mul",z,At(v,k)),A("mul",Z0,At(u,k))),cross_product)
    local=Map(Range(C(0),C(3)),L([
        ("j",Z("rem",Z("add",k,C(1)),C(3))),("l",Z("rem",Z("add",k,C(2)),C(3))),
    ],vector_product),"qLane")
    axis_value=V("axisVector")
    axis_length=A("sqrt",Fold(Range(C(0),C(3)),C(0.),A("add",V("acc"),
        A("mul",At(axis_value,k),At(axis_value,k))),"qLane"))
    # q(t) = a exp(t log(a^-1 z)).  The spatial receiver can use
    # this constant right-trivialized body rate without quaternion-coordinate
    # derivatives or conflating parent movement with local rotation.
    gain=A("div",A("mul",C(2.),A("atan2",V("magnitude"),cosine)),A("mul",duration,V("magnitude")))
    rate=L([("gain",gain)],Map(Range(C(0),C(3)),A("mul",At(axis_value,k),V("gain")),"qLane"))
    define("body-rate",["left","right","duration"],L([
        ("z",call("align",left,right)),("first",List(*first)),("second",List(*second)),
        ("axisVector",local),("magnitude",axis_length),
    ],T(Q("eq",V("magnitude"),C(0.)),C([0.,0.,0.]),rate)))
    return f


def call(name,*args):
    return Call("motion.finite.q-"+name,*args)
