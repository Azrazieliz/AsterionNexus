"""Induce reusable Theme relationships from source-bound scene observations.

Unlike a colour/layout transfer, each observation has an actual semantic
relationship, participant roles, contextual conditions and measurable native
value. Spatial measures are recomputed from observed role bounds. Continuous
and categorical variation are retained separately; an unseen context is not
silently treated as a supported mandatory condition.
"""
from .knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj,Program,ordinary_contract
from .owned.knowledge_reconstruction_native import G,All,Unique,Sum


def theme_relation_contract():
    return ordinary_contract("theme","observed-relation",["context"],["state","estimates","sourceScope"])


def theme_functions(policy):
    f={}
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    row=V("row")
    bounds=V("bounds")
    valid=Both(Q("eq",Len(bounds),C(4)),All(bounds,Both(Q("ge",V("item"),C(0.)),Q("le",V("item"),C(1.)))),
        Q("lt",At(bounds,C(0)),At(bounds,C(2))),Q("lt",At(bounds,C(1)),At(bounds,C(3))))
    define("theme.box",["bounds"],Require(valid,
        R(x=A("div",A("add",At(bounds,C(0)),At(bounds,C(2))),C(2.)),
          y=A("div",A("add",At(bounds,C(1)),At(bounds,C(3))),C(2.)),
          width=A("sub",At(bounds,C(2)),At(bounds,C(0))),height=A("sub",At(bounds,C(3)),At(bounds,C(1))),bounds=bounds),
         "actual-normalized-observed-participant-bounds"))
    left,right=V("first"),V("second")
    dx=A("sub",G(right,"/x"),G(left,"/x"));dy=A("sub",G(right,"/y"),G(left,"/y"))
    overlapx=A("max",C(0.),A("sub",A("min",At(G(left,"/bounds"),C(2)),At(G(right,"/bounds"),C(2))),
        A("max",At(G(left,"/bounds"),C(0)),At(G(right,"/bounds"),C(0)))))
    overlapy=A("max",C(0.),A("sub",A("min",At(G(left,"/bounds"),C(3)),At(G(right,"/bounds"),C(3))),
        A("max",At(G(left,"/bounds"),C(1)),At(G(right,"/bounds"),C(1)))))
    measures={
        "horizontal-displacement":dx,"vertical-displacement":dy,
        "distance":A("sqrt",A("add",A("mul",dx,dx),A("mul",dy,dy))),
        "width-ratio":A("div",G(right,"/width"),G(left,"/width")),
        "height-ratio":A("div",G(right,"/height"),G(left,"/height")),
        "overlap":A("mul",overlapx,overlapy),
        "relative-order":T(Q("lt",G(left,"/x"),G(right,"/x")),C("first-left"),T(Q("gt",G(left,"/x"),G(right,"/x")),C("first-right"),C("aligned"))),
        "area-ratio":A("div",A("mul",G(right,"/width"),G(right,"/height")),A("mul",G(left,"/width"),G(left,"/height"))),
    }
    dispatch=Require(C(False),C(None),"unavailable-observed-spatial-measure")
    for kind,body in reversed(list(measures.items())):
        dispatch=T(Q("eq",V("measure"),C(kind)),body,dispatch)
    define("theme.spatial",["measure","participants"],Require(Q("eq",Len(V("participants")),C(2)),
        L([("first",Call("theme.box",G(At(V("participants"),C(0)),"/bounds"))),
           ("second",Call("theme.box",G(At(V("participants"),C(1)),"/bounds")))],dispatch),
        "two-actual-ordered-native-participants"))
    # Broader artistic relationships (intention, emotion, material, light,
    # physical conditions and interaction) retain the declared typed observed
    # value, not invented geometry or a predefined thematic category.
    observed=G(row,"/observed")
    normalized=T(Q("eq",G(row,"/kind"),C("spatial")),
        Call("theme.spatial",G(row,"/measure"),G(row,"/participants")),observed)
    define("theme.normalize",["row"],Require(Both(Q("gt",Len(G(row,"/relation")),C(0)),
        Q("gt",Len(G(row,"/participants")),C(0)),All(G(row,"/participants"),Q("gt",Len(G(V("item"),"/role")),C(0))),
        Q("in",G(row,"/kind"),C(["spatial","continuous","categorical","boolean"])),
        Q("in",G(row,"/valueType"),C(["number","category","boolean"]))),
        Merge(row,R(value=normalized,roles=Map(G(row,"/participants"),G(V("item"),"/role")))),
        "actual-Theme-role-relationship-observation"))
    rows=V("rows")
    vals=Map(rows,G(V("item"),"/value"))
    lo=Fold(vals,At(vals,C(0)),A("min",V("acc"),V("item")))
    hi=Fold(vals,At(vals,C(0)),A("max",V("acc"),V("item")))
    frequencies=Map(Unique(vals),R(value=V("category"),count=Len(Filter(vals,Q("eq",V("item"),V("category"))))),"category")
    numeric=R(minimum=lo,maximum=hi,mean=A("div",Sum(vals),Len(vals)))
    define("theme.summary",["rows","valueType"],Require(Q("gt",Len(rows),C(0)),R(
        continuous=T(Q("eq",V("valueType"),C("number")),numeric,C(None)),
        alternatives=T(Q("eq",V("valueType"),C("number")),C([]),frequencies),
        workCount=Len(Call("fit.works",rows)),sourceRoots=Call("fit.roots",rows)), "actual-observed-context-variation"))
    group=V("group")
    predicate=Q("eq",G(V("item"),"/context",{}),V("context"))
    fit=Filter(group,Q("eq",G(V("item"),"/partition"),C("fit")))
    selection=Filter(group,Q("eq",G(V("item"),"/partition"),C("selection")))
    comparison=T(Both(Q("gt",Len(V("fitting")),C(0)),Q("gt",Len(V("independent")),C(0))),
        T(Q("eq",V("valueType"),C("number")),
            Both(Q("ge",G(V("heldout"),"/continuous/minimum"),G(V("training"),"/continuous/minimum")),
                Q("le",G(V("heldout"),"/continuous/maximum"),G(V("training"),"/continuous/maximum"))),
            All(Map(V("independent"),G(V("item"),"/value")),
                Q("in",V("item"),Map(V("fitting"),G(V("item"),"/value"))))),C(None))
    define("theme.group",["group","context","valueType"],L([
        ("fitting",fit),("independent",selection),
        ("training",T(Q("gt",Len(V("fitting")),C(0)),Call("theme.summary",V("fitting"),V("valueType")),C(None))),
        ("heldout",T(Q("gt",Len(V("independent")),C(0)),Call("theme.summary",V("independent"),V("valueType")),C(None)))],
        R(context=V("context"),fitting=V("training"),independent=V("heldout"),
          observed=Call("theme.summary",group,V("valueType")),
          independentComparisonAvailable=Both(Q("gt",Len(V("fitting")),C(0)),Q("gt",Len(V("independent")),C(0))),
          independentAgreement=comparison,
          authority=C("observed-tendency-not-mandatory-rule"))))
    model=V("model")
    query=Program(L([("compatible",Filter(G(model,"/contexts"),Q("eq",G(V("item"),"/context"),I("/context"))))],
        R(state=T(Q("gt",Len(V("compatible")),C(0)),C("observed-context"),C("unseen-context")),
          estimates=V("compatible"),sourceScope=G(model,"/sourceScope"))))
    # The returned owned mechanism executes the measured context lookup over
    # the exact fitted parameters. The neutral compiler can also reference
    # the same value inside Theme construction predicates.
    program=lambda value:Merge(C(query),R(body=R(op=C("let"),bindings=List(R(name=C("model"),value=R(op=C("const"),value=value))),body=C(query["body"]))))
    compute=L([("normalized",Map(rows,Call("theme.normalize",V("item")))),
        ("first",At(V("normalized"),C(0))),
        ("compatible",Require(All(V("normalized"),Both(Q("eq",G(V("item"),"/relation"),G(V("first"),"/relation")),
            Q("eq",G(V("item"),"/roles"),G(V("first"),"/roles")),Q("eq",G(V("item"),"/valueType"),G(V("first"),"/valueType")),
            Q("eq",G(V("item"),"/measure",None),G(V("first"),"/measure",None)))),C(True),"comparable-Theme-relation-and-participant-scope")),
        ("contexts",Unique(Map(V("normalized"),G(V("item"),"/context",{})))),
        ("value",R(relation=G(V("first"),"/relation"),roles=G(V("first"),"/roles"),measure=G(V("first"),"/measure",None),
            valueType=G(V("first"),"/valueType"),contexts=Map(V("contexts"),Call("theme.group",Filter(V("normalized"),predicate),V("context"),G(V("first"),"/valueType")),"context"),sourceScope=Call("fit.scope",V("normalized"))))],
        Merge(Call("fit.envelope",V("normalized"),C("theme-contextual-relation"),V("value"),List(R(scope=C("Theme relation"),
            status=C("independent-artistic-acceptance-required"),preservedSourceUncertainty=Map(V("normalized"),G(V("item"),"/uncertainty",[]))))),
            R(program=program(V("value")),contract=C(theme_relation_contract()))))
    define("fit.system",["system","rows"],L([("result",{"op":"attempt","value":compute})],
        T(G(V("result"),"/accepted"),R(system=V("system"),state=C("fitted"),fit=G(V("result"),"/value")),
            R(system=V("system"),state=C("unresolved"),uncertainty=Merge(Call("fit.missing",V("system"),C("Theme relation lacks comparable actual native observations")),R(predicate=G(V("result"),"/error")))))))
    return f
