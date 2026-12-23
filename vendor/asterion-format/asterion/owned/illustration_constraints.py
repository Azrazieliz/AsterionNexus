"""Intrinsic cubic shape bounds and exact conservative drawing clearances."""
from __future__ import annotations

from ..knowledge_providers import C,V,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Concat,Both,Either,Require,Range


def constraint_functions(functions,profile):
    p=profile
    call=lambda name,*args:Call("drawing."+name,*args)
    define=lambda name,args,body:functions.update({"drawing."+name:{"parameters":args,"body":body}})
    add=lambda a,b:Call("style.add",a,b)
    sub=lambda a,b:Call("style.sub",a,b)
    scale=lambda a,b:Call("style.scale",a,b)
    dot=lambda a,b:Call("style.dot",a,b)
    norm=lambda a:Call("style.norm",a)
    clamp=lambda x:A("min",C(1.),A("max",C(0.),x))
    scalar=lambda operand:call("scalar",operand,V("values"),V("state"))
    coefficients=Map(C(["radiusX","radiusZ","centerX","centerZ"]),List(V("field"),List(scalar(At(V("a"),V("field"))),
        A("add",scalar(At(V("a"),V("field"))),A("mul",A("div",V("h"),C(3.)),scalar(At(V("a"),Concat(V("field"),C("Slope")))))),
        A("sub",scalar(At(V("b"),V("field"))),A("mul",A("div",V("h"),C(3.)),scalar(At(V("b"),Concat(V("field"),C("Slope")))))),
        scalar(At(V("b"),V("field"))))),"field")
    define("profile-controls",["patch","values","state"],Map(Range(C(1),Len(G(V("patch"),"/profile"))),L([
        ("a",At(G(V("patch"),"/profile"),Z("sub",V("index"),C(1)))),("b",At(G(V("patch"),"/profile"),V("index"))),
        ("h",A("sub",G(V("b"),"/position"),G(V("a"),"/position")))],{"op":"object","entries":coefficients}),"index"))
    value=A("add",A("mul",At(V("controls"),C(0)),A("pow",A("sub",C(1.),V("u")),C(3.))),
        A("mul",C(3.),At(V("controls"),C(1)),V("u"),A("pow",A("sub",C(1.),V("u")),C(2.))),
        A("mul",C(3.),At(V("controls"),C(2)),V("u"),V("u"),A("sub",C(1.),V("u"))),
        A("mul",At(V("controls"),C(3)),V("u"),V("u"),V("u")))
    roots=T(Q("eq",V("a"),C(0.)),T(Q("eq",V("b"),C(0.)),C([]),List(A("div",A("neg",V("c")),V("b")))),
        T(Q("lt",V("discriminant"),C(0.)),C([]),List(A("div",A("sub",A("neg",V("b")),A("sqrt",V("discriminant"))),A("mul",C(2.),V("a"))),
            A("div",A("add",A("neg",V("b")),A("sqrt",V("discriminant"))),A("mul",C(2.),V("a"))))))
    define("cubic-extrema",["controls"],L([("a",A("mul",C(3.),A("add",A("neg",At(V("controls"),C(0))),A("mul",C(3.),At(V("controls"),C(1))),A("mul",C(-3.),At(V("controls"),C(2))),At(V("controls"),C(3))))),
        ("b",A("mul",C(6.),A("add",At(V("controls"),C(0)),A("mul",C(-2.),At(V("controls"),C(1))),At(V("controls"),C(2))))),
        ("c",A("mul",C(3.),A("sub",At(V("controls"),C(1)),At(V("controls"),C(0))))),
        ("discriminant",A("sub",A("mul",V("b"),V("b")),A("mul",C(4.),V("a"),V("c")))),
        ("roots",Filter(roots,Both(Q("gt",V("item"),C(0.)),Q("lt",V("item"),C(1.)))))],
        Map(Concat(C([0.,1.]),V("roots")),value,"u")))
    transverse=Map(V("sections"),Map(C([0,1,2,3]),A("add",norm(List(At(G(V("section"),"/centerX"),V("i")),At(G(V("section"),"/centerZ"),V("i")))),
        A("max",A("abs",At(G(V("section"),"/radiusX"),V("i"))),A("abs",At(G(V("section"),"/radiusZ"),V("i"))))),"i"),"section")
    define("capsule",["patch","joints","values","state"],L([("joint",At(V("joints"),G(V("patch"),"/joint"))),
        ("length",scalar(G(V("patch"),"/length"))),("sections",call("profile-controls",V("patch"),V("values"),V("state"))),
        ("bounds",Fold(transverse,C([]),Concat(V("acc"),V("item"))))],
        R(a=call("world",V("joint"),C([0.,0.,0.])),b=call("world",V("joint"),List(C(0.),V("length"),C(0.))),
            radius=Fold(V("bounds"),C(0.),A("max",V("acc"),V("item"))),bound=C("cubic-Bernstein-convex-hull-enclosure"))))
    s0=T(Q("gt",V("denominator"),A("mul",C(p["projectionTolerance"]),V("a"),V("e"))),clamp(A("div",A("sub",A("mul",V("b"),V("f")),A("mul",V("c"),V("e"))),V("denominator"))),C(0.))
    define("segment-distance",["left","right"],L([("d1",sub(G(V("left"),"/b"),G(V("left"),"/a"))),("d2",sub(G(V("right"),"/b"),G(V("right"),"/a"))),
        ("r",sub(G(V("left"),"/a"),G(V("right"),"/a"))),("a",dot(V("d1"),V("d1"))),("e",dot(V("d2"),V("d2"))),
        ("domain",Require(Both(Q("ge",V("a"),C(p["minimumLength"]**2)),Q("ge",V("e"),C(p["minimumLength"]**2))),C(True),"nondegenerate-actual-anatomical-support-intervals")),
        ("b",dot(V("d1"),V("d2"))),("c",dot(V("d1"),V("r"))),("f",dot(V("d2"),V("r"))),
        ("denominator",A("sub",A("mul",V("a"),V("e")),A("mul",V("b"),V("b")))),("s",s0),
        ("t",A("div",A("add",A("mul",V("b"),V("s")),V("f")),V("e"))),
        ("s",T(Q("lt",V("t"),C(0.)),clamp(A("div",A("neg",V("c")),V("a"))),T(Q("gt",V("t"),C(1.)),clamp(A("div",A("sub",V("b"),V("c")),V("a"))),V("s")))),
        ("t",clamp(V("t")))],norm(sub(add(V("r"),scale(V("d1"),V("s"))),scale(V("d2"),V("t"))))))
    define("clearance",["constraint","joints","values","state"],L([
        ("left",call("capsule",At(G(V("state"),"/patches"),G(V("constraint"),"/leftPatch")),V("joints"),V("values"),V("state"))),
        ("right",call("capsule",At(G(V("state"),"/patches"),G(V("constraint"),"/rightPatch")),V("joints"),V("values"),V("state"))),
        ("distance",call("segment-distance",V("left"),V("right")))],
        List(A("max",C(0.),A("sub",A("add",G(V("left"),"/radius"),G(V("right"),"/radius"),G(V("constraint"),"/margin")),V("distance"))))))
