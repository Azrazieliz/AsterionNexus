"""Pure owned applicability predicates evaluated on actual source evidence.

This interpreter is used during acquisition only. The resulting predicate is
ordinary native program source in the constructed Motion. Missing observation
state never establishes inapplicability.
"""
from .knowledge_providers import C,V,A,Q,R,L,T,At,List,Call,Map,Filter,Len,Both,Require
from .owned.knowledge_reconstruction_native import G,All


def applicability_functions():
    f={}
    call=lambda value:Call("motion.acquire.applicability",value,V("scope"))
    expression=V("expression");op=G(expression,"/op")
    arguments=Map(G(expression,"/args"),call(V("item")))
    comparison=C(None)
    for relation in ("eq","ne","lt","le","gt","ge","in"):
        comparison=T(Q("eq",G(expression,"/operator"),C(relation)),Q(relation,At(V("arguments"),C(0)),At(V("arguments"),C(1))),comparison)
    comparing=L([("arguments",arguments)],Require(Both(Q("eq",Len(V("arguments")),C(2)),
        Q("in",G(expression,"/operator"),C(["eq","ne","lt","le","gt","ge","in"]))),comparison,"actual-owned-applicability-comparison"))
    conjunction=L([("items",Map(G(expression,"/items"),call(V("item"))))],
        Require(All(V("items"),Q("in",V("item"),C([True,False]))),
            T(Q("eq",op,C("and")),All(V("items"),V("item")),Q("gt",Len(Filter(V("items"),V("item"))),C(0))),
            "applicability-operands-are-actual-booleans"))
    getter={"op":"get","value":call(G(expression,"/value")),"path":G(expression,"/path"),
        "default":T(Q("eq",G(expression,"/default",None),C(None)),C(None),call(G(expression,"/default")))}
    cases={
        "const":G(expression,"/value"),
        "var":At(V("scope"),G(expression,"/name")),
        "get":getter,
        "at":At(call(G(expression,"/value")),call(G(expression,"/key"))),
        "length":Len(call(G(expression,"/value"))),
        "array":Map(G(expression,"/items"),call(V("item"))),
        "compare":comparing,
        "and":conjunction,"or":conjunction,
        "not":Q("eq",Require(Q("in",call(G(expression,"/value")),C([True,False])),call(G(expression,"/value")),"actual-boolean-applicability-negation"),C(False)),
        "if":T(Require(Q("in",call(G(expression,"/condition")),C([True,False])),call(G(expression,"/condition")),"actual-boolean-applicability-condition"),
            call(G(expression,"/then")),call(G(expression,"/else"))),
    }
    body=C(None)
    for name,value in reversed(tuple(cases.items())):
        body=T(Q("eq",op,C(name)),value,body)
    f["motion.acquire.applicability"]={"parameters":["expression","scope"],"body":
        Require(Q("in",op,C(list(cases))),body,"owned-data-applicability-expression-has-an-actual-implementation")}
    return f
