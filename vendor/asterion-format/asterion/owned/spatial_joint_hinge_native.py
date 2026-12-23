"""Resolve a finite observed world hinge onto its actual stationary native bone chain."""
from ..knowledge_providers import A,At,Both,C,Call,Concat,Filter,G,L,Len,List,Q,R,Require,T,V
from .construction_native import kind_is


def functions():
    g=lambda value,path,default:G(value,path,C(default))
    lane=lambda value,index:At(value,C(index))
    def cross(a,b):
        return List(*(A("sub",A("mul",lane(a,(j+1)%3),lane(b,(j+2)%3)),
            A("mul",lane(a,(j+2)%3),lane(b,(j+1)%3))) for j in range(3)))
    def vector(a,b,op="add"):
        return List(*(A(op,lane(a,j),lane(b,j)) for j in range(3)))
    def scale(a,value):
        return List(*(A("mul",lane(a,j),value) for j in range(3)))
    def dot(a,b,n):
        return A("add",*(A("mul",lane(a,j),lane(b,j)) for j in range(n)))
    q,v=V("q"),V("v")
    xyz=List(*(lane(q,j) for j in range(3)))
    rotate=L([("cross",cross(xyz,v))],vector(v,scale(cross(xyz,vector(V("cross"),scale(v,lane(q,3)))),C(2))))
    j,js=V("joint"),V("joints")
    parent=g(j,"/parent",None)
    matches=Filter(js,Q("eq",G(V("item"),"/id"),parent))
    get_parent=T(Q("eq",parent,C(None)),C(None),
        T(kind_is(parent,"integer"),
            At(js,Require(Both(Q("ge",parent,C(0)),Q("lt",parent,Len(js))),parent,
                "original parent joint index must exist")),
            At(Require(Q("eq",Len(matches),C(1)),matches,"one exact stationary original parent joint"),C(0))))
    authored=g(j,"/rotation",None)
    angle=g(j,"/angle",None)
    angle_axis=L([("axis",G(j,"/axis")),("half",A("mul",angle,C(.5))),
        ("sine",A("div",A("sin",V("half")),A("sqrt",dot(V("axis"),V("axis"),3))))],
        Concat(scale(V("axis"),V("sine")),List(A("cos",V("half")))))
    raw=T(Q("ne",authored,C(None)),authored,T(Q("eq",angle,C(None)),C([0,0,0,1]),angle_axis))
    orientation=L([("raw",raw),("norm",A("sqrt",dot(V("raw"),V("raw"),4)))],
        Require(Q("gt",V("norm"),C(1e-12)),List(*(A("div",lane(V("raw"),i),V("norm")) for i in range(4))),
            "nonzero original stationary ancestor quaternion"))
    stage=V("hingeFrame")
    current=V("ancestor")
    rotation=V("parentRotation")
    translation=g(current,"/translation",[0,0,0])
    axes=G(stage,"/axis")
    point=G(stage,"/pivot")
    crossed=L([("ancestor",G(stage,"/parent")),
        ("rigid",Require(Both(*[Q("le",A("abs",A("sub",lane(g(current,"/scale",[1,1,1]),n),C(1))),C(0.0))
            for n in range(3)]),C(True),"original stationary hinge does not have a rigid parent coordinate frame")),
        ("parentRotation",Call("finite.joint-rest-orientation",current))],
        R(parent=Call("finite.joint-parent",current,js),
            axis=Call("finite.joint-rotate",rotation,axes),
            proximalArm=Call("finite.joint-rotate",rotation,G(stage,"/proximalArm")),
            pivot=vector(translation,Call("finite.joint-rotate",rotation,point)),
            ancestors=Concat(G(stage,"/ancestors"),List(G(current,"/id")))))
    axis=G(j,"/axis")
    unit_axis=L([("restAxisNorm",A("sqrt",dot(axis,axis,3)))],
        Require(Q("gt",V("restAxisNorm"),C(1e-12)),scale(axis,A("div",C(1),V("restAxisNorm"))),
            "actual native hinge axis must have nonzero length"))
    frame={"op":"iterate","stateName":"hingeFrame","maximum":Len(js),
        "initial":R(parent=Call("finite.joint-parent",j,js),axis=unit_axis,pivot=g(j,"/translation",[0,0,0]),
            proximalArm=g(j,"/translation",[0,0,0]),ancestors=C([])),
        "condition":Q("ne",G(stage,"/parent"),C(None)),"body":crossed}
    frame_body=L([("frame",frame)],
        Require(G(V("frame"),"/complete"),G(V("frame"),"/state"),"acyclic bounded stationary original joint chain"))
    return {
        "finite.joint-rotate":{"parameters":["q","v"],"body":rotate},
        "finite.joint-parent":{"parameters":["joint","joints"],"body":get_parent},
        "finite.joint-rest-orientation":{"parameters":["joint"],"body":orientation},
        "finite.joint-world-frame":{"parameters":["joint","joints"],"body":frame_body},
    }
