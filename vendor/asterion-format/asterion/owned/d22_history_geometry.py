"""Measure D22 historical geometry from real pinned native closure outputs."""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import re
from uuid import UUID

from .contracts import OwnedFault
from .wp03_visual_trials import eq, result_path


KEY="d22HistoricalGeometry"
OUTPUT="d22-independent-history-geometry"
PHASES={"initial":("historical-character","historical-theme"),"committed":("character","theme")}
OP_NAMES={"geometry":"character.geometry","correspondence":"character.correspondence","reach":"theme.resolve"}
HASH=re.compile(r"[0-9a-f]{64}")
LABEL=re.compile(r"[A-Za-z0-9_.:/ -]{1,160}")


def fail(message):
    raise OwnedFault("invalid_d22_history",message)


def _label(value):
    return isinstance(value,str) and LABEL.fullmatch(value) is not None


def _semantic(value,namespace):
    try:
        prefix,local=value.split(":")
        return prefix==namespace and str(UUID(local))==local
    except (AttributeError,TypeError,ValueError):
        return False


def _binding(binding,owners):
    fields={"mesh","feature","featureRole","frame","themeVersion","themeRule","operations","reachParameters"}
    if not isinstance(binding,dict) or set(binding)!=fields:
        fail("D22 historical replay needs exact existing metric geometry, feature and Theme bindings")
    operations=binding["operations"]
    if (not _semantic(binding["mesh"],owners["character"]) or not _semantic(binding["feature"],owners["character"])
            or any(not _label(binding[key]) for key in ("featureRole","frame","themeVersion","themeRule"))
            or not isinstance(operations,dict) or set(operations)!=set(OP_NAMES)
            or any(not _semantic(value,owners["theme" if key=="reach" else "character"])
                   for key,value in operations.items())):
        fail("D22 historical replay cannot substitute another owner or an unbound native feature")
    params=binding["reachParameters"]
    if (not isinstance(params,dict) or set(params)!={"feature","frame","units","interval"}
            or any(not _label(key) for key in params.values()) or len(set(params.values()))!=len(params)):
        fail("D22 needs the independently selected typed mandatory Theme reach parameters")
    return deepcopy(binding)


def history_recipe(binding,owners):
    binding=_binding(binding,owners)
    steps=[]
    for phase,(character,theme) in PHASES.items():
        for role in (character,theme):
            steps.extend([{"id":"history-reopen-"+role,"kind":"reopen","file":role},
                          {"id":"history-closure-"+role,"kind":"closure","file":role,"includeReplay":True}])
        for operation,role,inputs in (
                ("geometry",character,{"mesh":binding["mesh"]}),
                ("correspondence",character,{"feature":binding["feature"],"representation":binding["mesh"]}),
                ("reach",theme,{"version":binding["themeVersion"]})):
            steps.append({"id":"history-"+operation+"-"+phase,"file":role,
                          "request":{"method":"nativeInvoke","operation":OP_NAMES[operation],"inputs":inputs}})
    return steps


def history_checks():
    checks=[]
    for phase,expected in (("initial",.18),("committed",.23)):
        path="/conventional/"+OUTPUT+"/"+phase
        checks.extend([
            {"actual":path+"/bucklePositionMetres/0","literal":expected-1e-8,"relation":"greater-or-equal"},
            {"actual":path+"/bucklePositionMetres/0","literal":expected+1e-8,"relation":"less-or-equal"},
            eq(path+"/themeReachMetres",[.14,.24]),eq(path+"/withinThemeReach",True),
        ])
    # The independent sampler must use the exact signed historical decision,
    # even if a later rollback is part of the same experiment.
    checks.append(eq(result_path("exact-history","/claimsCurrent"),False))
    return checks


def validate_history_geometry(request,frozen,truth):
    declaration=request.get(KEY)
    observed=frozen.get("workedObservations",{}).get("D22",{})
    if declaration is None:
        if "retained_history" in observed:
            fail("D22 retained history cannot enroll without real geometry replay")
        return None
    d22=truth.get("D22",{})
    owners=d22.get("historyOwners",{})
    if (set(frozen.get("fixtures",()))!={"D22"} or frozen.get("profile")!="K01"
            or observed.get("retained_history")!="interrupted_commit"
            or set(request.get("experiments",{}))!={"candidate"} or set(owners)!={"character","theme"}
            or declaration!=d22.get("historyGeometry")):
        fail("D22 historical replay must use its single exact jointly enrolled source trial")
    expected=history_recipe(declaration,owners)
    experiment=request["experiments"]["candidate"]
    actual=experiment["steps"]
    ids=[row["id"] for row in actual]
    try:
        start=ids.index(expected[0]["id"])
        decision=ids.index("exact-history")
    except ValueError:
        fail("D22 must actually reopen historical sources after the durable common decision")
    if (start<=decision or actual[start:start+len(expected)]!=expected or len(ids)!=len(set(ids))
            or set(experiment.get("immutableReceivers",()))!={"character","theme","historical-character","historical-theme"}):
        fail("D22 historical reader/producer operations differ from the frozen native recipe")
    return declaration


def _number(value):
    if type(value) not in (int,float) or not -1e6<=value<=1e6:
        fail("D22 independent geometry requires a bounded finite metric quantity")
    return Fraction(str(value))


def reconstruct_buckle(native,locator,budget):
    """Use only the selected real face and signed barycentrics, not a reported x."""
    vertices,faces=native.get("vertices"),native.get("faces")
    face_index=locator.get("triangle")
    weights=locator.get("barycentric")
    if (not isinstance(vertices,list) or not isinstance(faces,list) or type(face_index) is not int
            or not 0<=face_index<len(faces) or locator.get("kind")!="triangle-barycentric"
            or not isinstance(weights,list) or len(weights)!=3):
        fail("D22 feature does not select an actual native mesh triangle")
    face=faces[face_index]
    if (not isinstance(face,list) or len(face)!=3 or any(type(index) is not int or not 0<=index<len(vertices) for index in face)
            or len(set(face))!=3):
        fail("D22 measured buckle triangle has invalid native incidence")
    budget.charge(work=240)
    w=tuple(_number(value) for value in weights)
    if min(w)<0 or max(w)>1 or abs(sum(w)-1)>Fraction(1,10**9):
        fail("D22 measured buckle does not lie on the independently read triangle")
    def vector(v):
        if not isinstance(v,list) or len(v)!=3:
            fail("D22 metric mesh vertex needs three actual coordinates")
        return tuple(_number(value) for value in v)
    a,b,c=(vector(vertices[index]) for index in face)
    ab=tuple(y-x for x,y in zip(a,b))
    ac=tuple(y-x for x,y in zip(a,c))
    normal=(ab[1]*ac[2]-ab[2]*ac[1],ab[2]*ac[0]-ab[0]*ac[2],ab[0]*ac[1]-ab[1]*ac[0])
    if not any(normal):
        fail("D22 calibrated triangle is geometrically degenerate")
    return tuple(sum(value*weight for value,weight in zip(axis,w)) for axis in zip(a,b,c))


def observe_history_geometry(native,truth,binding,budget):
    """Project actual pinned package and native query outputs to a measured receipt."""
    d22=truth["D22"]
    owners=d22["historyOwners"]
    steps=native["steps"]
    history=steps["exact-history"]["result"]
    observed_parent=steps["pending-character"]["result"]["recovery"][0]["historical"]
    if (native.get("receiverUnchanged") is not True or history.get("status")!="coherent_historical"
            or history.get("claimsCurrent") is not False or history.get("heads")!=d22["committedHeads"]
            or observed_parent.get("epoch")!=0 or observed_parent.get("heads")!=d22["initialHeads"]):
        fail("D22 replay lost the actual independently retained parent or exact historical joint decision")
    phases={}
    for phase,roles in PHASES.items():
        heads=d22[{"initial":"initialHeads","committed":"committedHeads"}[phase]]
        for owner_role,role,profile in zip(("character","theme"),roles,("K01","K03"),strict=True):
            owner=owners[owner_role]
            pin={"namespace":owner,"revision":heads[owner],"profile":profile}
            closure=steps["history-closure-"+role]
            result=closure["result"]
            if (native["files"].get(role)!=pin or steps["history-reopen-"+role]["observation"].get("actualSessionReplaced") is not True
                    or closure["observation"].get("operation")!="independent_closure_read"
                    or result.get("namespace")!=owner or result.get("revision")!=heads[owner]
                    or result.get("authority")!="authorized-for-observation" or result.get("materialized") is not True
                    or not isinstance(result.get("closureDigest"),str) or not HASH.fullmatch(result["closureDigest"])):
                fail("D22 requires independently reopened and physically verified exact historical closures, not digest labels")

        def measured(operation,owner_role):
            step=steps["history-"+operation+"-"+phase]
            outer=step["result"]
            o=step["observation"]
            owner=owners[owner_role]
            if (o.get("actualNativeDispatch") is not True or o.get("nativeRequestMethod")!="nativeInvoke"
                    or (outer.get("namespace"),outer.get("revision"))!=(owner,heads[owner])
                    or outer.get("mechanism")!=binding["operations"][operation]
                    or outer.get("dependencies")!=[] or outer.get("validatedPure") is not True):
                fail("D22 replay substituted an unrelated revision, mechanism or inference authority")
            return outer["result"]

        geo=measured("geometry","character")
        correspondence=measured("correspondence","character")
        mesh=geo.get("native",{})
        domain=geo.get("source",{})
        feature=correspondence.get("feature",{})
        links=correspondence.get("correspondences")
        if (geo.get("canonicalMutation") is not False or geo.get("mesh")!=binding["mesh"]
                or (domain.get("namespace"),domain.get("revision"),domain.get("object"))!=(
                    owners["character"],heads[owners["character"]],binding["mesh"])
                or (mesh.get("frame"),mesh.get("units"))!=(binding["frame"],"m")
                or correspondence.get("receiverModified") is not False or correspondence.get("authority")!=owners["character"]
                or (feature.get("id"),feature.get("role"))!=(binding["feature"],binding["featureRole"])
                or not isinstance(links,list) or len(links)!=1 or links[0].get("feature")!=binding["feature"]
                or links[0].get("representation")!=binding["mesh"]):
            fail("D22 replay did not actually recover the matching authored metric buckle and same native frame")
        point=reconstruct_buckle(mesh,links[0].get("locator",{}),budget)

        theme=measured("reach","theme")
        reach=theme.get("rules",{}).get(binding["themeRule"],{})
        params=reach.get("parameters",{})
        selectors=binding["reachParameters"]
        limits=params.get(selectors["interval"])
        if (theme.get("version")!=binding["themeVersion"] or theme.get("state")!="resolved"
                or reach.get("obligation")!="mandatory" or not reach.get("authority")
                or (params.get(selectors["feature"]),params.get(selectors["frame"]),params.get(selectors["units"]))!=(
                    binding["feature"],binding["frame"],"m") or not isinstance(limits,list) or len(limits)!=2):
            fail("D22 independently read Theme reach does not apply to the exact measured Character feature and frame")
        lower,upper=map(_number,limits)
        if lower>upper:
            fail("D22 actual Theme reach interval is inverted")
        phases[phase]={"bucklePositionMetres":[float(value) for value in point],"themeReachMetres":[float(lower),float(upper)],
                       "withinThemeReach":lower<=point[0]<=upper,"characterRevision":heads[owners["character"]],
                       "themeRevision":heads[owners["theme"]]}
    return phases
