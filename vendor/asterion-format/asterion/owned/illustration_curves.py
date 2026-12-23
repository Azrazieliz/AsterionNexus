"""Bounded curvature-controlled cubic fitting over actual contour incidence."""
from __future__ import annotations

from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj


def curve_functions(functions,p):
    call=lambda name,*args:Call("drawing.curve."+name,*args)
    define=lambda name,args,body:functions.update({"drawing.curve."+name:{"parameters":args,"body":body}})
    add=lambda a,b:Call("style.add",a,b)
    sub=lambda a,b:Call("style.sub",a,b)
    scale=lambda a,b:Call("style.scale",a,b)
    norm=lambda a:Call("style.norm",a)
    dot=lambda a,b:Call("style.dot",a,b)
    maximum=lambda values:Fold(values,C(0.),A("max",V("acc"),V("item")))
    same=Both(*[Q("eq",G(V("candidate"),"/"+field,C(None)),G(V("path"),"/"+field,C(None))) for field in ("role","feature","material","class")])
    adjacent=Filter(V("paths"),Both(same,Q("ne",G(V("candidate"),"/id"),G(V("path"),"/id")),Q("eq",Len(G(V("candidate"),"/points")),C(2)),
        Either(Q("eq",G(V("candidate"),"/points/0"),V("point")),Q("eq",G(V("candidate"),"/points/1"),V("point")))),"candidate")
    define("neighbor",["path","paths","point","fallback"],L([("adjacent",adjacent)],
        T(Q("eq",Len(V("adjacent")),C(1)),L([("edge",At(V("adjacent"),C(0)))],
            T(Q("eq",G(V("edge"),"/points/0"),V("point")),G(V("edge"),"/points/1"),G(V("edge"),"/points/0"))),V("fallback"))))
    derivative=Map(C([0,1,2]),scale(sub(At(V("controls"),Z("add",V("item"),C(1))),At(V("controls"),V("item"))),C(3.)))
    define("bounds",["controls"],L([("chord",sub(At(V("controls"),C(3)),At(V("controls"),C(0)))),("length",norm(V("chord"))),
        ("direction",Call("style.unit",V("chord"))),("derivative",derivative),
        ("minimumSpeed",Fold(V("derivative"),V("length"),A("min",V("acc"),dot(V("item"),V("direction"))))),
        ("acceleration",Map(C([0,1]),norm(scale(sub(At(V("derivative"),Z("add",V("item"),C(1))),At(V("derivative"),V("item"))),C(2.))))),
        ("deviation",maximum(Map(V("controls"),L([("delta",sub(V("item"),At(V("controls"),C(0)))),
            ("projection",A("min",V("length"),A("max",C(0.),dot(V("delta"),V("direction")))))],norm(sub(V("delta"),scale(V("direction"),V("projection"))))))))],
        R(maximumDeviation=V("deviation"),minimumSpeed=V("minimumSpeed"),curvatureUpperBound=T(Q("gt",V("minimumSpeed"),C(0.)),
            A("div",maximum(V("acceleration")),A("mul",V("minimumSpeed"),V("minimumSpeed"))),C(None)),
            intervalCertified=C(False),bound=C("convex-control-hull-and-positive-hodograph-projection"))))
    fitted=Map(C([0,1,2,3]),add(At(V("straight"),V("item")),scale(sub(At(V("desired"),V("item")),At(V("straight"),V("item"))),V("amount"))))
    trial=L([("amount",A("pow",C(.5),V("step"))),("controls",fitted),("bounds",call("bounds",V("controls")))],
        T(Both(Q("gt",G(V("bounds"),"/minimumSpeed"),C(0.)),Q("le",G(V("bounds"),"/maximumDeviation"),C(p["curveFitTolerance"])),
            Q("le",G(V("bounds"),"/curvatureUpperBound"),C(p["maximumContourCurvature"]))),R(controls=V("controls"),bounds=V("bounds"),smooth=C(True)),C(None)))
    original=Obj(Filter(Entries(V("path")),{"op":"not","value":Q("in",At(V("item"),C(0)),C(["points","commands","widths"]))}))
    construct=L([("a",G(V("path"),"/points/0")),("b",G(V("path"),"/points/1")),("chord",sub(V("b"),V("a"))),
        ("length",norm(V("chord"))),("previous",call("neighbor",V("path"),V("paths"),V("a"),sub(V("a"),V("chord")))),
        ("following",call("neighbor",V("path"),V("paths"),V("b"),add(V("b"),V("chord")))),
        ("start",sub(V("b"),V("previous"))),("end",sub(V("following"),V("a"))),
        ("start",T(Q("gt",dot(V("start"),V("chord")),C(0.)),Call("style.unit",V("start")),Call("style.unit",V("chord")))),
        ("end",T(Q("gt",dot(V("end"),V("chord")),C(0.)),Call("style.unit",V("end")),Call("style.unit",V("chord")))),
        ("straight",List(V("a"),add(V("a"),scale(V("chord"),C(1/3))),add(V("a"),scale(V("chord"),C(2/3))),V("b"))),
        ("desired",List(V("a"),add(V("a"),scale(V("start"),A("div",V("length"),C(3.)))),sub(V("b"),scale(V("end"),A("div",V("length"),C(3.)))),V("b"))),
        ("selected",G({"op":"iterate","initial":C(None),"condition":Q("eq",V("fit"),C(None)),"body":trial,"maximum":C(p["maximumCurveFitSteps"]),"stateName":"fit","indexName":"step"},"/state")),
        ("selected",T(Q("eq",V("selected"),C(None)),R(controls=V("straight"),bounds=call("bounds",V("straight")),smooth=C(False)),V("selected"))),
        ("controls",G(V("selected"),"/controls"))],Merge(original,R(commands=List(R(op=C("move"),point=At(V("controls"),C(0))),
            R(op=C("cubic"),control1=At(V("controls"),C(1)),control2=At(V("controls"),C(2)),point=At(V("controls"),C(3)))),
            curveConstruction=R(sourcePath=V("path"),geometricBounds=G(V("selected"),"/bounds"),endpointContinuity=C("exact-source-endpoints"),
                tangentTransition=T(G(V("selected"),"/smooth"),C("bounded-native-cubic"),C("explicit-corner-fallback"))))))
    one=T(Both(Q("eq",Len(G(V("path"),"/points",C([]))),C(2)),Q("gt",norm(sub(G(V("path"),"/points/1"),G(V("path"),"/points/0"))),C(0.)),
        {"op":"not","value":Q("in",G(V("path"),"/feature",C(None)),I("/protectedFeatures"))}),construct,V("path"))
    define("one",["path","paths"],one)
    define("fit",["native"],L([("paths",G(V("native"),"/paths"))],Merge(V("native"),R(paths=Map(V("paths"),
        call("one",V("path"),V("paths")),"path")))))
