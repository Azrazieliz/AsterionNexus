"""Bind signed calibrated observations to native K01 metric reconstruction."""
from .knowledge_providers import (At, Both, C, Call, G, I, L, Len, Map, Merge, Program, Q, R, Require, V,
    fail, finite, ordinary_contract)
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


def triangulation_program(policy, witnesses):
    view, req=V("view"),V("request")
    resolve=L([
        ("handle",At(C(witnesses),G(view,"/evidence"))),
        ("result",{"op":"native.query","request":scoped_request(V("handle"),operation=const("get"),kind=const("objects"),
            id=get(V("handle"),"/object"),pointer=const("/payload"))}),
        ("only",Require(Both(G(V("result"),"/complete"),Q("eq",Len(G(V("result"),"/records")),C(1))),
            At(G(V("result"),"/records"),C(0)),"actual-exact-calibrated-landmark-source")),
        ("bound",G(V("only"),"/value")),
    ],Require(Both(Q("eq",G(V("bound"),"/evidenceRoot"),G(view,"/evidence")),
        Q("eq",G(V("bound"),"/frame"),G(req,"/frame")),Q("in",G(view,"/partition"),C(["fit","heldout"]))),
        Merge(V("bound"),R(partition=G(view,"/partition"))),"actual-same-registered-Character-landmark-scope"))
    functions={"triangulation.resolve":{"parameters":["view","request"],"body":resolve}}
    return Program(L([
        ("request",I("/request")),
        ("sources",Require(Both(Q("ge",Len(G(req,"/sources")),C(3)),Q("le",Len(G(req,"/sources")),C(policy["maximumViews"])),
            Q("eq",Len({"op":"unique","value":Map(G(req,"/sources"),G(V("item"),"/evidence"))}),Len(G(req,"/sources")))),
            G(req,"/sources"),"distinct-registered-fitting-and-heldout-Character-views")),
        ("views",Map(V("sources"),Call("triangulation.resolve",V("item"),req))),
        ("candidate",{"op":"geometry.triangulate-character-landmarks","request":Merge(req,R(views=V("views"))),"policy":C(policy)}),
    ],R(state=G(V("candidate"),"/state"),landmarks=G(V("candidate"),"/landmarks"),
        diagnostics=V("candidate"),canonicalMutation=C(False))),functions)


def install_metric_triangulation(assembly,character,authorized):
    source=character.get("nativeMetricTriangulation")
    if source is None:
        return
    if not isinstance(source,dict) or source.get("schema")!="asterion.character-metric-triangulation-policy/1":
        fail("invalid_character_triangulation","Metric triangulation needs the owned Character camera and fit policy")
    handles=source.get("witnesses")
    if not isinstance(handles,dict) or len(handles)<3 or not set(handles)<=set(authorized):
        fail("unscoped_character_triangulation","Metric triangulation requires distinct authorized signed camera observations")
    pins={}
    for root,selector in handles.items():
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(selector,dict) or any(not isinstance(selector.get(key),str) or not selector[key] for key in required)
                or selector["revision"]=="self" or not selector["object"].startswith(selector["namespace"]+":")):
            fail("unscoped_character_triangulation","Retain the complete signed landmark observation authority")
        pins[root]={key:selector[key] for key in required+optional if selector.get(key) is not None}
    policy={}
    for key in ("maximumViews","maximumLandmarks"):
        value=source.get(key)
        if type(value) is not int or value<=0 or key=="maximumViews" and value<3:
            fail("invalid_character_triangulation","Metric correspondence needs bounded actual view and landmark extents")
        policy[key]=value
    for key in ("minimumRelativePivot","minimumDepth","maximumFitErrorSigma","maximumHeldoutErrorSigma"):
        value=finite(source.get(key))
        if value<=0 or key=="minimumRelativePivot" and value>=1:
            fail("invalid_character_triangulation","Metric correspondence needs actual rank, depth and verification tolerances")
        policy[key]=value
    if source.get("reprojection") is not None:
        declared=source["reprojection"]
        if not isinstance(declared,dict) or declared.get("schema")!="asterion.character-geometric-reprojection-policy/1":
            fail("invalid_character_triangulation","A nonlinear metric fit requires its owned calibrated reprojection profile")
        geometry={}
        for key in ("maximumIterations","maximumBacktracks"):
            value=declared.get(key)
            if type(value) is not int or value<=0:
                fail("invalid_character_triangulation","The nonlinear solve needs explicit iteration and line-search bounds")
            geometry[key]=value
        for key in ("huberRadiusSigma","relativeDamping","minimumStepMetres","maximumStepMetres","maximumConditionalStdMetres"):
            value=finite(declared.get(key))
            if value<=0 or key=="relativeDamping" and value>=1:
                fail("invalid_character_triangulation","Metric step control, Huber scale and uncertainty must be calibrated")
            geometry[key]=value
        if geometry["maximumStepMetres"]<=geometry["minimumStepMetres"]:
            fail("invalid_character_triangulation","A metric trust step must extend beyond the declared numerical resolution")
        policy["reprojection"]=geometry
    assembly.program("character.surface.triangulate-landmarks",triangulation_program(policy,pins),
        ordinary_contract("character","surface-triangulate-landmarks",["request"],["state","landmarks","diagnostics","canonicalMutation"]))
