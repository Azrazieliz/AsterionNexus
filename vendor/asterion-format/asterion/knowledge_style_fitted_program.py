"""Portable evaluation of measured Style laws, not a colour-only filter."""
from .knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Program,ordinary_contract
from .owned.knowledge_reconstruction_native import G,All,Sum,Unique


def style_prediction_contract():
    return ordinary_contract("style","measured-prediction",["role","features","arclength","scale","curvature","depth","band"],
        ["state","prediction","scope"],nullable=["features","arclength","scale","curvature","depth","band"])


def style_prediction_functions(policy):
    """The fitter embeds measured coefficients; the native operation evaluates
    the exact fitted basis, role-specific band or learned applicability tree."""
    model=V("model");kind=G(model,"/kind")
    value=G(model,"/value")
    features=I("/features")
    # The polynomial basis must match style.row exactly.
    stroke=Concat(List(C(1.0)),Map(C(list(range(1,policy["strokeDegree"]+1))),
        Fold(Range(C(0),V("power")),C(1.0),A("mul",V("acc"),I("/arclength"))),"power"),
        List(I("/scale"),I("/curvature"),I("/depth")))
    x=T(Q("eq",kind,C("stroke-width")),stroke,Concat(List(C(1.0)),features))
    funcs={}
    funcs["style.predict.classify"]={"parameters":["tree","features"],"body":
        T(Q("eq",G(V("tree"),"/kind"),C("leaf")),G(V("tree"),"/included"),
            Call("style.predict.classify",T(Q("le",At(V("features"),G(V("tree"),"/axis")),G(V("tree"),"/threshold")),
                G(V("tree"),"/left"),G(V("tree"),"/right")),V("features")))}
    coeff=V("row")
    regression=L([("x",x)],Require(All(G(value,"/coefficients"),Q("eq",Len(V("item")),Len(V("x")))),
        Map(G(value,"/coefficients"),Sum(Map(Range(C(0),Len(V("x"))),A("mul",At(coeff,V("item")),At(V("x"),V("item"))))),"row"),
        "exact-measured-style-basis"))
    palette=L([("matches",Filter(G(value,"/bands"),Q("eq",G(V("item"),"/role"),I("/band"))))],
        Require(Q("eq",Len(V("matches")),C(1)),G(At(V("matches"),C(0)),"/linearColor"),"actual-acquired-palette-band"))
    predicted=T(Q("eq",kind,C("material-palette")),palette,
        T(Q("eq",kind,C("rule-applicability")),Call("style.predict.classify",G(value,"/rule"),features),regression))
    query=Program(T(Q("in",I("/role"),G(model,"/roles")),
        L([("attempt",{"op":"attempt","value":predicted})],
            R(state=T(G(V("attempt"),"/accepted"),C("measured-style-prediction"),C("unresolved-feature-domain")),
                prediction=G(V("attempt"),"/value",None),scope=G(model,"/scope"))),
        R(state=C("unobserved-role"),prediction=C(None),scope=G(model,"/scope"))),funcs)
    # Construct a self-contained native program, not a lookup table or
    # textual style recommendation.
    define_model=lambda model:Merge(C(query),R(body=R(op=C("let"),bindings=List(R(name=C("model"),value=R(op=C("const"),value=model))),body=C(query["body"]))))
    return {"style.predict.program":{"parameters":["model"],"body":define_model(V("model"))}}
