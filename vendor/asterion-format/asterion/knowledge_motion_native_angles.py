"""Extract actual scalar hinge motion from original GLB quaternion samples.

A selected axis is a hypothesis, not a replacement measurement. The live
original node rest transform and all sampled quaternion/tangent components
must support it. Unwrapping is explicit and bounded by observability.
"""
from __future__ import annotations

import math

from .knowledge_providers import A,At,Both,C,Call,Fold,G,L,Len,List,Map,Merge,Q,R,Require,T,V
from .knowledge_style import style_math


def angle_source_functions(policy):
    p=policy["angularSource"]
    functions=style_math()
    define=lambda name,args,body:functions.update({"motion.angle."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.angle."+name,*args)
    st=lambda name,*args:Call("style."+name,*args)
    vector=lambda value:List(*(At(value,C(i)) for i in range(3)))
    w=lambda value:At(value,C(3))
    qa,qb=V("a"),V("b")
    va,vb=vector(qa),vector(qb)
    define("quaternion-product",["a","b"],L([
        ("v",st("add",st("add",st("scale",vb,w(qa)),st("scale",va,w(qb))),st("cross",va,vb)))],
        List(*(At(V("v"),C(i)) for i in range(3)),A("sub",A("mul",w(qa),w(qb)),st("dot",va,vb)))))
    span=V("q")
    define("source-quaternion",["q"],Require(Both(Q("eq",Len(span),C(4)),
        Q("le",A("abs",A("sub",st("dot",span,span),C(1.))),C(p["maximumQuaternionNormError"]))),
        st("scale",span,A("div",C(1.),st("norm",span))),"actual original angular source must have unit quaternion keys"))

    relative=V("relative")
    axis=V("axis")
    tangent=V("tangent")
    sine=V("axisProjection")
    cosine=w(relative)
    rate=L([
        ("local",call("quaternion-product",V("restInverse"),tangent)),
        ("projected",st("dot",axis,vector(V("local")))),
        ("perpendicular",st("sub",vector(V("local")),st("scale",axis,V("projected")))),
        ("checked",Require(Q("le",st("norm",V("perpendicular")),C(p["maximumPerpendicularTangent"])),
            C(True),"actual cubic quaternion tangent leaves the admitted hinge axis")),
    ],List(A("div",A("mul",C(2.),A("sub",A("mul",cosine,V("projected")),A("mul",sine,w(V("local"))))),
        A("add",A("mul",cosine,cosine),A("mul",sine,sine)))))
    define("rate",["restInverse","axis","relative","axisProjection","tangent"],rate)
    principal=A("mul",C(2.),A("atan2",sine,cosine))
    nearest_turn=A("floor",A("add",C(.5),A("div",A("sub",V("prior"),V("raw")),C(math.tau))))
    row=V("sample")
    prior=G(V("acc"),"/last",C(None))
    measured=L([
        ("relative",call("quaternion-product",V("restInverse"),call("source-quaternion",G(row,"/value")))),
        ("axisProjection",st("dot",axis,vector(relative))),
        ("outside",st("norm",st("sub",vector(relative),st("scale",axis,sine)))),
        ("raw",principal),
        ("prior",prior),
        ("raw",T(Q("eq",V("prior"),C(None)),A("sub",V("raw"),A("mul",C(math.tau),
            A("floor",A("div",A("add",V("raw"),C(math.pi)),C(math.tau))))),
            A("add",V("raw"),A("mul",C(math.tau),nearest_turn)))),
        ("angle",Require(Both(Q("le",V("outside"),C(p["maximumPerpendicularQuaternion"])),
            T(Q("eq",V("prior"),C(None)),C(True),
                Q("le",A("abs",A("sub",V("raw"),V("prior"))),C(p["maximumUnaliasedAnglePerKnot"])))),
            V("raw"),"actual pin, quaternion and observed clock do not support this unique hinge chart")),
        ("normalization",A("div",C(1.),st("norm",G(row,"/value")))),
        ("out",T(Q("eq",G(row,"/outgoing"),C(None)),C(None),
            call("rate",V("restInverse"),axis,relative,sine,st("scale",G(row,"/outgoing"),V("normalization"))))),
        ("in",T(Q("eq",G(row,"/incoming"),C(None)),C(None),
            call("rate",V("restInverse"),axis,relative,sine,st("scale",G(row,"/incoming"),V("normalization"))))),
    ],R(sample=Merge(row,R(value=List(V("angle")),visible=List(C(True)),incoming=V("in"),outgoing=V("out"))),
        last=V("angle")))
    define("measure",["axis","restInverse","sample","acc"],measured)
    return functions
