"""Independent D06 worked three-source analytic drawing and repair.

The actual E01 receiver uses native K01, direct K03, and post-solve K04.
The original and repaired drawings are independently reopened; neither a
solver verdict nor a declared paint or visibility label stands for evidence.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
from pathlib import Path
import re

from .contracts import OwnedFault
from .native_evaluation import observed_fingerprint

REQUEST="d06DrawingRepair"
TRUTH="D06IndependentDrawing"
OUTPUT="d06-independent-repaired-drawing"
ROOT="/conventional/"+OUTPUT
ROLES={"artwork":"E01","character":"K01","theme":"K03","style":"K04"}
OPERATIONS={"character":"character.correspondence","theme":"theme.construct","style":"style.apply"}
GATES={name:"G05/D06/"+name for name in ("native_2d","independent_decode")}
WORKED={"three_native_knowledge_calls":"native_2d","no_methodology_grant":"native_2d",
        "contact_repair":"native_2d","occlusion_repair":"native_2d","mark_raster":"independent_decode",
        "independent_png":"independent_decode"}
MIME="image/png"


def fail(message):
    raise OwnedFault("invalid_d06_drawing",message)


def _token(v):
    return isinstance(v,str) and 0<len(v)<=256


def _pin(v):
    return isinstance(v,str) and re.fullmatch(r"[a-f0-9]{64}",v) is not None


def _num(v):
    return type(v) in (int,float) and (type(v) is float or v.bit_length()<=53) and math.isfinite(v)


def _vec(v,n):
    return isinstance(v,list) and len(v)==n and all(_num(x) for x in v)


def _tokens(v,minimum,maximum):
    return (isinstance(v,list) and minimum<=len(v)<=maximum
            and all(_token(x) for x in v) and len(set(v))==len(v))


def _anchor(v):
    return (isinstance(v,dict) and set(v)=={"joint","point"} and type(v["joint"]) is int and v["joint"]>=0
            and _vec(v["point"],3))


def _native_anchor(v):
    return {"joint":v["joint"],"point":[{"constant":float(x)} for x in v["point"]]}


def _scope(route,brief,truth,evidence):
    if (not isinstance(route,dict) or set(route)!={"roles","maximumJoints","maximumTriangles","maximumPixels","maximumBytes"}
            or not isinstance(route["roles"],dict) or set(route["roles"])!=set(ROLES)
            or not _tokens(list(route["roles"].values()),4,4)
            or any(type(route[k]) is not int or route[k]<=0 for k in ("maximumJoints","maximumTriangles","maximumPixels","maximumBytes"))):
        fail("D06 needs its exact four native source roles and bounded independent geometry and image reads")
    if (not isinstance(truth,dict) or set(truth)!={"evidence","sources","contact","marks","occlusion"}
            or not _token(evidence) or truth["evidence"]!=evidence or not isinstance(truth["sources"],dict)
            or set(truth["sources"])!=set(ROLES)):
        fail("D06 requires separately enrolled evidence and a complete actual native owner roster")
    for role,source in truth["sources"].items():
        if (not isinstance(source,dict) or set(source)!={"namespace","revision","mechanism","operation"}
                or not all(_token(v) for v in source.values()) or not _pin(source["revision"])
                or (role=="artwork" and not source["operation"].startswith("produce/drawing/"))
                or (role!="artwork" and source["operation"]!=OPERATIONS[role])):
            fail("D06 actual scoped native role does not select the independently enrolled production/knowledge operation")
    if len({s["namespace"] for s in truth["sources"].values()})!=len(ROLES):
        fail("D06 must preserve every separately signed original owner")
    contact,marks,occlusion=truth["contact"],truth["marks"],truth["occlusion"]
    if (not isinstance(contact,dict) or set(contact)!={"id","left","right","maximumRepairedMetres"}
            or not _token(contact["id"]) or not _anchor(contact["left"]) or not _anchor(contact["right"])
            or contact["left"]==contact["right"] or not _num(contact["maximumRepairedMetres"])
            or not 0<contact["maximumRepairedMetres"]<.02):
        fail("D06 needs distinct independently held contact anchors and actual repair tolerance")
    if (not isinstance(marks,list) or len(marks)!=3 or any(not isinstance(mark,dict)
            or set(mark)!={"id","anchor","pixel","rgba","maximumPixelError"}
            or not _token(mark["id"]) or not _anchor(mark["anchor"])
            or not _vec(mark["pixel"],2) or any(type(v) is not int or v<0 for v in mark["pixel"])
            or not _vec(mark["rgba"],4) or any(type(v) is not int or not 0<=v<=255 for v in mark["rgba"])
            or not _num(mark["maximumPixelError"]) or not 0<mark["maximumPixelError"]<=1 for mark in marks)
            or len({mark["id"] for mark in marks})!=3 or len({tuple(mark["pixel"]) for mark in marks})!=3
            or not isinstance(occlusion,dict) or set(occlusion)!={"mark","originalOccluder","endpointExclusion"}
            or occlusion["mark"] not in [mark["id"] for mark in marks] or not _token(occlusion["originalOccluder"])
            or not _num(occlusion["endpointExclusion"]) or not 0<occlusion["endpointExclusion"]<=1e-4):
        fail("D06 requires three independently frozen visible marks and a specific original occluder")
    if (not isinstance(brief,dict) or set(brief)!={"instruction","seed","characterSelection","themeSelection","protectedFeatures",
              "repairParameters","constraints","visibilityChecks"}
            or not isinstance(brief["instruction"],str) or not brief["instruction"].strip()
            or type(brief["seed"]) not in (int,str) or not _tokens(brief["protectedFeatures"],1,route["maximumJoints"])
            or not _tokens(brief["repairParameters"],1,route["maximumJoints"])
            or not isinstance(brief["constraints"],list) or not 1<=len(brief["constraints"])<=route["maximumJoints"]
            or not isinstance(brief["visibilityChecks"],list) or len(brief["visibilityChecks"])!=3):
        fail("D06 requires a single scoped ordinary brief and exact repair interventions")
    person,theme=brief["characterSelection"],brief["themeSelection"]
    source=truth["sources"]["character"]
    if (not isinstance(person,dict) or set(person)!={"namespace","revision","feature","representation"}
            or any(person[k]!=source[k] for k in ("namespace","revision")) or not _token(person["feature"])
            or not isinstance(theme,dict) or set(theme)!={"version","context","maximumBranches","maximumSolutions","maximumFrontierStates",
                "solutionIndex","directRealization"} or not _token(theme["version"]) or not isinstance(theme["context"],dict)
            or "characterKnowledge" in theme["context"] or theme["directRealization"]!="drawing"
            or any(type(theme[k]) is not int or theme[k]<=0 for k in ("maximumBranches","maximumSolutions","maximumFrontierStates"))
            or type(theme["solutionIndex"]) is not int or not 0<=theme["solutionIndex"]<theme["maximumSolutions"]):
        fail("D06 needs exactly one actual K01 correspondence and an actual complete K03 direct drawing solution")
    constraints=brief["constraints"]
    if (any(not isinstance(row,dict) or not _token(row.get("id")) or row.get("hard") is not True
            or row.get("kind") not in {"contact","projected"} for row in constraints)
            or len({row["id"] for row in constraints})!=len(constraints)):
        fail("D06 repair must consist of distinct actual hard contact/projective constraints")
    contacts=[row for row in constraints if row["kind"]=="contact"]
    if (len(contacts)!=1 or contacts[0]["id"]!=contact["id"]
            or any(contacts[0].get(k)!=_native_anchor(contact[k]) for k in ("left","right"))):
        fail("D06 independently specified target must match the one actual native contact repair")
    for row,mark in zip(brief["visibilityChecks"],marks,strict=True):
        if (not isinstance(row,dict) or row.get("id")!=mark["id"] or row.get("visible") is not True
                or row.get("anchor")!=_native_anchor(mark["anchor"])
                or not _token(row.get("authority")) or not _token(row.get("scope"))):
            fail("D06 must apply its exact originally enrolled mark-visibility checks to the repaired production")


def _make_request(route,brief,truth):
    sources,roles=truth["sources"],route["roles"]
    artwork=sources["artwork"]
    def handle(role):
        return {key:sources[role][key] for key in ("namespace","revision","operation")}
    base={"instruction":brief["instruction"],"seed":brief["seed"],"revision":artwork["revision"],"deterministic":True,
          "characterSources":[handle("character")],"characterSelections":[brief["characterSelection"]],
          "themeSource":handle("theme"),"themeSelection":brief["themeSelection"],"styleSource":handle("style"),
          "protectedFeatures":brief["protectedFeatures"]}
    steps=[]
    readers={}
    for mode in ("original","repaired"):
        repair=mode=="repaired"
        recipe={**deepcopy(base),"editableParameters":deepcopy(brief["repairParameters"]) if repair else [],
                "drawingConstraints":deepcopy(brief["constraints"]) if repair else [],
                "visibilityChecks":deepcopy(brief["visibilityChecks"]) if repair else []}
        artifact=mode+"-png"
        steps.append({"id":mode,"file":roles["artwork"],
            "request":{"method":"nativeInvoke","operation":artwork["operation"],"revision":artwork["revision"],
                       "seed":brief["seed"],"inputs":recipe},
            "artifacts":[{"id":artifact,"pointer":"/result/artifacts/0","kind":"inline-codec","mediaTypes":[MIME],
                          "maximumBytes":route["maximumBytes"]}]})
        readers[artifact]={"mediaTypes":[MIME],"maximumBytes":route["maximumBytes"],
                           "maximumPixels":route["maximumPixels"],"maximumFrames":1}
    return {REQUEST:{"route":deepcopy(route),"brief":deepcopy(brief)},
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1",
            "immutableReceivers":[roles[key] for key in ROLES],"steps":steps}},
        "outputObservations":{"candidate":readers}}


def compile_route(*,route,brief,truth,tolerances,export_policy,max_input_bytes):
    from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
    from .independent_metrics import compile_instrument
    _scope(route,brief,truth,truth.get("evidence") if isinstance(truth,dict) else None)
    request=_make_request(route,brief,truth)
    fields=numerical_references("D06")
    reference=compile_worked_fixture("D06",selectors={name:ROOT+"/"+name for name in fields},
        tolerances=tolerances,export_policy=export_policy,max_input_bytes=max_input_bytes,
        maximum_elements=4,maximum_checks=4)
    descriptors=reference["independent_measurements"]
    for observable,checks in (
            ("native_2d",("/actualContactRepair","/actualOcclusionRepair",
                          "/actualThreeScopedNativeKnowledgeOperations","/actualNoMethodologyScope")),
            ("independent_decode",("/actualIndependentlyReopenedPNGs","/actualRepairedRasterMarks"))):
        name=GATES[observable]
        descriptor={"operation":"evaluation.measure/"+name,"export_policy":deepcopy(export_policy),
            "max_input_bytes":max_input_bytes,"specification":{"schema":"asterion.independent-measurement/1","metric":name,
                "measure":"assertions","kind":"exact","actual":ROOT,"truth":"/"+TRUTH,"maximumElements":4096,
                "maximumChecks":len(checks),"maximumLoss":0,
                "checks":[{"actual":value,"relation":"equal","literal":True} for value in checks],
                "observationScope":"D06 actual same-owner analytic repair and independently measured conventional marks"}}
        compile_instrument(descriptor)
        descriptors.append(descriptor)
    return {"request":request,"truth":{TRUTH:deepcopy(truth),**reference["protectedTruth"]},
            "independent_measurements":descriptors}


def seal_task(compiled,*,identity,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_trial_request
    if not all(_token(v) for v in (identity,independent_group,stratum)):
        fail("D06 seal must independently allocate its trial, cohort and stratum")
    descriptors=compiled["independent_measurements"]
    metrics={item["specification"]["metric"] for item in descriptors}
    equations=sorted(metrics-set(GATES.values()))
    assignments={**GATES,**{name:name for name in equations}}
    if not isinstance(instruments,dict) or set(instruments)!=metrics or set(assignments.values())!=metrics:
        fail("D06 actual separately reopened independent signed evaluator definitions are required")
    bindings={key:{"identity":name,"owner":instruments[name].owner,"revision":instruments[name].revision,"kind":"exact"}
              for key,name in assignments.items()}
    request=seal_trial_request(compiled["request"],descriptors,instruments=instruments,bindings=bindings,budget=budget)
    truth=compiled["truth"]
    evidence=truth[TRUTH]["evidence"]
    frozen={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,
        "profile":"E01","gate":"G05","fixtures":["D06"],"observables":list(GATES),"instruments":bindings,
        "annexClauses":list(annex_clauses),"workedObservations":{"D06":dict(WORKED)},"workedEquations":equations,
        "requestDigest":observed_fingerprint(request,budget),"truthDigest":observed_fingerprint(truth,budget)}
    freeze_route(request,frozen,truth,budget)
    return frozen,{**{key:frozen[key] for key in ("identity","evidence","independent_group","stratum","profile")},
                   "request":request,"truth":truth}


def freeze_route(request,frozen,truth,budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    case,held=request.get(REQUEST),truth.get(TRUTH)
    if "D06" not in frozen.get("fixtures",()):
        if case is not None or held is not None:
            fail("An unrelated trial cannot borrow a D06 direct knowledge repair")
        return None
    if case is None and held is None and not (set(frozen.get("workedObservations",{}).get("D06",())) & set(WORKED)
            or any(name.startswith("D06/") for name in frozen.get("workedEquations",()))):
        return None
    if (frozen.get("gate")!="G05" or frozen.get("profile")!="E01" or not isinstance(case,dict)
            or set(case)!={"route","brief"} or not isinstance(request.get(TRIAL_ENROLLMENT_KEY),dict) or request.get("processTrials")):
        fail("D06 needs actual independently enrolled E01/G05 and a native direct repair route")
    route,brief=case["route"],case["brief"]
    _scope(route,brief,held,frozen.get("evidence"))
    namespace={owner["namespace"] for owner in held["sources"].values()}
    if any(row.get("owner") in namespace for row in frozen["instruments"].values()):
        fail("D06 actual Knowledge/Artwork owners cannot serve as their own independent reviewer")
    expected=_make_request(route,brief,held)
    if any(request.get(key)!=expected[key] for key in ("experiments","outputObservations")):
        fail("D06 sealed source, actual same-brief intervention or PNG reader was substituted")
    budget.charge(work=64+len(brief["constraints"]))
    return {"route":route,"brief":brief,"held":held,"steps":expected["experiments"]["candidate"]["steps"]}


def validate_session(session,binding):
    roles,sources=binding["route"]["roles"],binding["held"]["sources"]
    if session.primary!=roles["artwork"] or set(session.files)!=set(roles.values()):
        fail("D06 must have only the frozen E01 plus K01, K03 and K04, without a Methodology file")
    allowed={}
    for name,profile in ROLES.items():
        key=roles[name]
        file,source=session.files[key],sources[name]
        if ((file.namespace,file.revision,file.profile)!=(source["namespace"],source["revision"],profile)
                or file.allowed_effects or file.operation_capabilities or file.created_package_targets):
            fail("D06 actual host substituted a source or admitted mutable or excess capabilities")
        allowed[session.paths[key].resolve(strict=True)]=source["revision"]
    for role in roles.values():
        for dep in session.options[role].get("dependencies",()):
            if (not isinstance(dep,dict) or not isinstance(dep.get("path"),str)
                    or Path(dep["path"]).resolve() not in allowed
                    or dep.get("revision")!=allowed[Path(dep["path"]).resolve()]):
                fail("D06 actual native reader grants must not expose any foreign or Methodology dependency")


def _dot(a,b):
    return sum(x*y for x,y in zip(a,b,strict=True))


def _diff(a,b):
    return tuple(x-y for x,y in zip(a,b,strict=True))


def _cross(a,b):
    return (a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0])


def _coords(v):
    if not _vec(v,3):
        fail("D06 actual native vector is invalid or nonfinite")
    return tuple(Fraction(x) for x in v)


def _world(native,anchor,maximum):
    joints=native.get("joints")
    if (not isinstance(joints,list) or not 1<=len(joints)<=maximum or anchor["joint"]>=len(joints)):
        fail("D06 independent anchor does not select an actual materialized joint")
    joint=joints[anchor["joint"]]
    matrix=joint.get("matrix") if isinstance(joint,dict) else None
    if not isinstance(matrix,list) or len(matrix)!=3:
        fail("D06 actual joint transform escaped the independent anchor scope")
    point,origin=_coords(anchor["point"]),_coords(joint.get("origin"))
    return tuple(origin[i]+_dot(_coords(row),point) for i,row in enumerate(matrix))


def _segment_hit(origin,point,sites,endpoint):
    direction=_diff(point,origin)
    a,b,c=sites
    e1,e2=_diff(b,a),_diff(c,a)
    p=_cross(direction,e2)
    det=_dot(e1,p)
    if not det:
        normal=_cross(e1,e2)
        if not any(normal) or not _dot(normal,_diff(origin,a)):
            fail("D06 independent occlusion cannot certify a degenerate or coplanar opaque triangle")
        return None
    delta=_diff(origin,a)
    u=_dot(delta,p)/det
    q=_cross(delta,e1)
    v=_dot(direction,q)/det
    t=_dot(e2,q)/det
    return t if 0<=u and 0<=v and u+v<=1 and 0<t<1-endpoint else None


def _occluder(native,point,bound,endpoint,budget):
    camera,parts=native.get("camera"),native.get("parts")
    if not isinstance(camera,dict) or camera.get("projection")!="perspective" or not isinstance(parts,list):
        fail("D06 independent geometric ray needs its actual perspective source camera and native faces")
    origin=_coords(camera.get("origin"))
    best=None
    count=0
    for part in parts:
        if not isinstance(part,dict) or not _token(part.get("id")):
            fail("D06 actual geometry part is unidentified")
        vertices,faces,semantics=(part.get(key) for key in ("vertices","faces","faceSemantics"))
        if (not isinstance(vertices,list) or len(vertices)>3*bound or not isinstance(faces,list)
                or not isinstance(semantics,list) or len(faces)!=len(semantics)
                or count+len(faces)>bound):
            fail("D06 complete independently reopened triangle scope exceeds its grant")
        count+=len(faces)
        for indices,scope in zip(faces,semantics,strict=True):
            budget.charge(work=128)
            if (not isinstance(indices,list) or len(indices)!=3
                    or any(type(i) is not int or not 0<=i<len(vertices) for i in indices)
                    or len(set(indices))!=3 or not isinstance(scope,dict)):
                fail("D06 actual triangle incidence is malformed")
            if scope.get("occludes") is not True:
                continue
            sites=[_coords(vertices[i]) for i in indices]
            distance=_segment_hit(origin,point,sites,endpoint)
            if distance is not None and (best is None or distance<best[0]):
                best=(distance,part["id"])
    return None if best is None else best[1]


def _take(outcome,records,step,binding,budget):
    route,held=binding["route"],binding["held"]
    sources=held["sources"]
    mode,call=step["id"],step["request"]
    row=outcome.native_state.get("steps",{}).get(mode,{})
    value,proof=row.get("result"),row.get("observation",{})
    artwork=sources["artwork"]
    if (not isinstance(value,dict) or any(value.get(key)!=artwork[key] for key in ("namespace","revision","mechanism"))
            or proof.get("actualNativeDispatch") is not True or proof.get("nativeRequestMethod")!="nativeInvoke"
            or proof.get("nativeOperation")!=artwork["operation"] or proof.get("sourceNamespace")!=artwork["namespace"]
            or proof.get("sourceRevision")!=artwork["revision"] or proof.get("requestDigest")!=observed_fingerprint(call,budget)
            or proof.get("resultDigest")!=observed_fingerprint(value,budget)):
        fail("D06 independently retained E01 did not actually execute the exact original/repair request")
    roster=value.get("dependencies")
    permitted={(pin["namespace"],pin["revision"]) for pin in sources.values()}
    if (not isinstance(roster,list) or any(not isinstance(item,dict) or
            (item.get("namespace"),item.get("revision")) not in permitted for item in roster)):
        fail("D06 actual dependency closure includes a foreign or unadmitted Methodology source")
    for key in OPERATIONS:
        pin=sources[key]
        if not any(all(item.get(k)==pin[k] for k in ("namespace","revision","operation"))
                   and item.get("consumerRevision")==artwork["revision"] for item in roster):
            fail("D06 actual source did not consume every independently scoped native Knowledge operator")
    result=value.get("result")
    if (not isinstance(result,dict) or result.get("state")!="unaccepted-candidate"
            or not isinstance(result.get("objects"),list) or len(result["objects"])!=2
            or not isinstance(result.get("outputs"),list) or len(result["outputs"])!=1
            or not isinstance(result.get("artifacts"),list) or len(result["artifacts"])!=1
            or any(not isinstance(item,dict) for item in (*result["objects"],*result["artifacts"]))):
        fail("D06 actual solver did not materialize an owned analytic construction and PNG")
    con=next((item.get("payload") for item in result["objects"] if item.get("id")==result.get("construction")
              and item.get("type")=="owned:E01-construction"),None)
    shown=next((item.get("payload") for item in result["objects"] if item.get("id")==result["outputs"][0]
                and item.get("type")=="media:image"),None)
    if not isinstance(con,dict) or not isinstance(shown,dict) or shown.get("analyticConstruction") is not True:
        fail("D06 did not actually traverse the ordinary E01 analytical drawing source")
    k,selected,styled,native=(con.get(key) for key in ("knowledgeCooperation","selected","styleInvocation","native"))
    if not all(isinstance(item,dict) for item in (k,selected,styled,native)):
        fail("D06 actual E01 did not retain the operative knowledge and native drawable result")
    chars,theme=k.get("characters"),k.get("theme")
    if (not isinstance(chars,list) or len(chars)!=1 or not isinstance(chars[0],dict) or not isinstance(theme,dict)
            or not isinstance(chars[0].get("native"),dict) or not chars[0]["native"].get("correspondences")
            or k.get("style") is not None or k.get("canonicalMutation") is not False
            or k.get("receiverTrainingRequired") is not False or theme.get("direct")!="drawing"
            or not isinstance(theme.get("native"),dict)):
        fail("D06 did not retain actual K01 correspondence and direct K03 construction")
    for owner,invocation,contract in (("character",chars[0].get("invocation"),"asterion.character.correspondence/1"),
                                      ("theme",theme.get("invocation"),"asterion.theme.construct/1")):
        if (not isinstance(invocation,dict) or not invocation.get("receipt") or invocation.get("contract")!=contract
                or invocation.get("source")!={key:sources[owner][key] for key in ("namespace","revision","operation")}):
            fail("D06 actual Character or Theme native contribution was substituted")
    proposal,solution,style_reply=selected.get("proposal",{}),selected.get("solution",{}),styled.get("result")
    if (proposal.get("value")!=theme["native"] or solution.get("state")!="native-hard-obligations-satisfied"
            or not isinstance(solution.get("native"),dict) or not isinstance(style_reply,dict)
            or any(styled.get(key)!=sources["style"][key] for key in ("namespace","revision","mechanism"))
            or not styled.get("receipt") or style_reply.get("receiverModified") is not False
            or style_reply.get("protectedFeatures")!=binding["brief"]["protectedFeatures"] or style_reply.get("native")!=native
            or shown.get("construction")!=result["construction"] or shown.get("camera")!=native.get("camera")):
        fail("D06 actual drawing is not the selected native Theme solution repaired and consumed by the actual K04/E01 output")
    label=mode+"-png"
    asset,art,observed=result["artifacts"][0],outcome.outputs.get(label),records.get(label,{})
    frames=observed.get("decoded",{}).get("frames")
    if (art is None or art.media_type!=MIME or art.resource is not None or art.sha256!=asset.get("sha256")
            or actual_owner(art)!=(artwork["namespace"],artwork["revision"])
            or art.sha256!=observed.get("sha256") or not 0<art.size<=route["maximumBytes"]
            or shown.get("resource")!=asset.get("id") or asset.get("construction")!=result["construction"]
            or observed.get("decoded",{}).get("decoder")!="independent-pillow/1"
            or not isinstance(frames,list) or len(frames)!=1 or not isinstance(frames[0],dict)):
        fail("D06 actual independent PNG must be the exact E01-native output of the retained construction")
    frame=frames[0]
    width,height=frame.get("width"),frame.get("height")
    if (type(width) is not int or type(height) is not int or min(width,height)<=0 or width*height>route["maximumPixels"]
            or not isinstance(frame.get("rgba"),bytes) or len(frame["rgba"])!=4*width*height):
        fail("D06 independent PNG exceeded its frozen real pixel grant")
    return native,solution["native"],proposal["value"],frame


def actual_owner(artifact):
    return artifact.namespace,artifact.revision


def observe_trial(outcome,records,binding,budget):
    from .wp04_d01_qualification import _viewport
    route,brief,held,state=binding["route"],binding["brief"],binding["held"],outcome.native_state
    roles,sources=route["roles"],held["sources"]
    before=state.get("receiversBefore")
    if (outcome.profile!="E01" or set(state.get("files",{}))!=set(roles.values())
            or not isinstance(before,dict) or set(before)!=set(roles.values()) or before!=state.get("receiversAfter")):
        fail("D06 exact native owner set must remain intact, without any Methodology scope")
    for name,role in roles.items():
        source=sources[name]
        pin={key:source[key] for key in ("namespace","revision")}
        closure=before[role]
        if (state["files"].get(role)!={**pin,"profile":ROLES[name]} or not isinstance(closure,dict)
                or any(closure.get(key)!=v for key,v in pin.items()) or not _pin(closure.get("signedManifestChunk"))
                or not _pin(closure.get("closureDigest")) or closure.get("materialized") is not True
                or closure.get("authority")!="authorized-for-observation"):
            fail("D06 actual independently reopened native closure differs from the frozen source")
    original,original_solve,original_raw,original_png=_take(outcome,records,binding["steps"][0],binding,budget)
    repaired,repaired_solve,repaired_raw,repaired_png=_take(outcome,records,binding["steps"][1],binding,budget)
    if (observed_fingerprint(original_raw,budget)!=observed_fingerprint(repaired_raw,budget)
            or any(original_png[key]!=repaired_png[key] for key in ("width","height"))):
        fail("D06 repair must preserve the identical actual Theme proposal and independent output extent")
    # The retained effective values "initial" are materialized by the
    # actual solver for editable parameters, and preserved for locked ones.
    # Do not mistake unrelated normalized solver-vector slots for an edit.
    state0,state1=(native.get("nativeConstruction",{}).get("state",{}).get("parameters")
                   for native in (original_solve,repaired_solve))
    fields=original_raw.get("parameters")
    if (not isinstance(fields,list) or not 0<len(fields)<=route["maximumJoints"]
            or not isinstance(state0,list) or not isinstance(state1,list)
            or len(state0)!=len(state1) or len(fields)!=len(state0)):
        fail("D06 actual repair parameter incidence is not retained")
    changed=set()
    for original_field,old,new in zip(fields,state0,state1,strict=True):
        budget.charge(work=1)
        if (not all(isinstance(field,dict) for field in (original_field,old,new))
                or not _token(original_field.get("id")) or old.get("id")!=original_field["id"]
                or new.get("id")!=original_field["id"] or not _num(old.get("initial")) or not _num(new.get("initial"))):
            fail("D06 actual drawing parameter identity or value is malformed")
        if old["initial"]!=new["initial"]:
            changed.add(original_field["id"])
    if not changed or not changed<=set(brief["repairParameters"]):
        fail("D06 detached repair or changed protected parameters cannot substitute for the actual scoped solve")
    contact=held["contact"]
    def gap(native):
        left,right=(_world(native,contact[key],route["maximumJoints"]) for key in ("left","right"))
        budget.charge(work=32)
        return math.hypot(*(float(x) for x in _diff(left,right)))
    initial=gap(original)
    if not initial>contact["maximumRepairedMetres"] or any(
            gap(value)>contact["maximumRepairedMetres"] for value in (repaired_solve,repaired)):
        fail("D06 independent native anchors do not establish an actual contact repair")
    target=next(mark for mark in held["marks"] if mark["id"]==held["occlusion"]["mark"])
    exclusion=Fraction(held["occlusion"]["endpointExclusion"])
    if _occluder(original,_world(original,target["anchor"],route["maximumJoints"]),route["maximumTriangles"],
                 exclusion,budget)!=held["occlusion"]["originalOccluder"]:
        fail("D06 original native ray does not hit the independently selected actual blocker")
    pixels=[]
    for mark in held["marks"]:
        anchor=_world(repaired,mark["anchor"],route["maximumJoints"])
        if _occluder(repaired,anchor,route["maximumTriangles"],exclusion,budget) is not None:
            fail("D06 actual repaired markup still fails independent geometric visibility")
        x,y=(float(v) for v in _viewport(repaired["camera"],anchor))
        px,py=mark["pixel"]
        width,height=repaired_png["width"],repaired_png["height"]
        if not (0<=px<width and 0<=py<height) or math.hypot(x-px,y-py)>mark["maximumPixelError"]:
            fail("D06 independently projected native mark misses its actual enrolled raster location")
        offset=4*(py*width+px)
        budget.charge(work=4)
        if list(repaired_png["rgba"][offset:offset+4])!=mark["rgba"]:
            fail("D06 repaired actual mark colour is not observed in the independently reopened PNG")
        pixels.append(x)
    return {"schema":"asterion.d06-independent-repaired-drawing/1","initial_contact_error_metres":[initial],
            "projected_mark_pixels":pixels,"actualContactRepair":True,"actualOcclusionRepair":True,
            "actualThreeScopedNativeKnowledgeOperations":True,"actualNoMethodologyScope":True,
            "actualIndependentlyReopenedPNGs":True,"actualRepairedRasterMarks":True,"artisticQualityEstablished":False}
