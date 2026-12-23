"""Independent D02 worked original cage/style/direct PNG case.

An authoritative K01 drawing is actually reopened, K04 runs its ordinary
native rules, and E01 rasterizes the exact original and styled constructions.
The case does not invent raster samples, carve out new derivative capabilities
or establish aesthetic quality.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math
import re

from .contracts import OwnedFault
from .native_evaluation import observed_fingerprint
from .native_experiments import resolve_observed

REQUEST = "d02NativeDrawingRoute"
TRUTH = "D02IndependentDrawing"
OUTPUT = "d02-independent-native-drawing"
ROOT = "/conventional/" + OUTPUT
GATES = {name:"G05/D02/" + name for name in ("native_2d", "protected_edits", "independent_decode")}
WORKED = {"cage_edit":"native_2d", "curve_gating":"native_2d", "material_bands":"native_2d",
          "protected_anchors":"protected_edits", "immutable_receiver":"protected_edits",
          "actual_raster":"independent_decode"}
ROLES = {"original":"K01", "style":"K04", "artwork":"E01"}
MIME = "image/png"


def fail(message):
    raise OwnedFault("invalid_d02_drawing", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _num(value):
    if type(value) not in (int, float):
        return False
    try:
        return math.isfinite(value)
    except OverflowError:
        return False


def _tokens(values, minimum, maximum):
    return (isinstance(values,list) and minimum <= len(values) <= maximum
            and all(_token(value) for value in values) and len(set(values)) == len(values))


def _position(value, n):
    return isinstance(value, list) and len(value) == n and all(_num(v) for v in value)


def _point(value):
    return isinstance(value,list) and len(value) == 2 and all(type(v) is int and v >= 0 for v in value)


def _rgba(value):
    return isinstance(value,list) and len(value) == 4 and all(type(v) is int and 0 <= v <= 255 for v in value)


def _validate(route, enrolled, evidence):
    if (not isinstance(route,dict) or set(route) != {"roles","maximumRecords","maximumPixels","maximumBytes","seed"}
            or not isinstance(route["roles"],dict) or set(route["roles"]) != set(ROLES)
            or not _tokens(list(route["roles"].values()),3,3)
            or any(type(route[k]) is not int or route[k] <= 0 for k in ("maximumRecords","maximumPixels","maximumBytes"))
            or route["maximumRecords"] > 4096 or type(route["seed"]) not in (int,str)):
        fail("D02 needs distinct K01, K04 and E01 roles and bounded independent readout")
    if (not isinstance(enrolled,dict) or set(enrolled) != {"evidence","sources","original","protectedFeatures",
            "jawControls","cageRule","stroke","selection","palette","protectedPixels","changedPixels"}
            or not _token(evidence) or enrolled["evidence"] != evidence or not isinstance(enrolled["sources"],dict)
            or set(enrolled["sources"]) != set(ROLES)):
        fail("D02 needs independently enrolled original scope and actual intervention selectors")
    for role, value in enrolled["sources"].items():
        fields = {"namespace","revision"} if role == "original" else {"namespace","revision","mechanism","operation"}
        if (not isinstance(value,dict) or set(value) != fields or not all(_token(v) for v in value.values())
                or not _pin(value["revision"])
                or (role == "style" and value["operation"] != "style.apply")
                or (role == "artwork" and not value["operation"].startswith("produce/"))):
            fail("D02 sources must name actual immutable native identities and ordinary exports")
    if len({v["namespace"] for v in enrolled["sources"].values()}) != len(ROLES):
        fail("D02 must not merge separately owned Character, Style and Artwork source authority")
    original = enrolled["original"]
    if (not isinstance(original,dict) or set(original) != {"id","pointer","sha256"} or not _token(original["id"])
            or not original["id"].startswith(enrolled["sources"]["original"]["namespace"]+":")
            or not _token(original["pointer"]) or not original["pointer"].startswith("/") or not _pin(original["sha256"])
            or not _tokens(enrolled["protectedFeatures"],1,route["maximumRecords"])
            or not _tokens(enrolled["jawControls"],2,2) or not _token(enrolled["cageRule"])):
        fail("D02 needs one exact original native drawing and separately enrolled protected and moved anchors")
    stroke, selection, palette = (enrolled[k] for k in ("stroke","selection","palette"))
    if (not isinstance(stroke,dict) or set(stroke) != {"rule","sourcePath","coordinate"}
            or not all(_token(stroke[k]) for k in ("rule","sourcePath"))
            or not _num(stroke["coordinate"]) or not 0 <= stroke["coordinate"] <= 1
            or not isinstance(selection,dict) or set(selection) != {"rule","candidates"} or not _token(selection["rule"])
            or not _tokens(selection["candidates"],4,route["maximumRecords"])
            or not isinstance(palette,dict) or set(palette) != {"rule","region","pixel","rgba"}
            or not _token(palette["rule"]) or not _token(palette["region"]) or not _point(palette["pixel"])
            or not _rgba(palette["rgba"])):
        fail("D02 independent stroke coordinate, admitted/rejected curve population and palette pixel must be exact")
    if len({enrolled["cageRule"],stroke["rule"],selection["rule"],palette["rule"]}) != 4:
        fail("D02 distinct native operators cannot replace one another's scoped evidence")
    protected, changed = enrolled["protectedPixels"], enrolled["changedPixels"]
    if (any(not isinstance(points,list) or not 1 <= len(points) <= route["maximumRecords"]
            or any(not _point(p) for p in points) or len({tuple(p) for p in points}) != len(points)
            for points in (protected,changed))
            or set(map(tuple,protected)) & set(map(tuple,changed))
            or palette["pixel"] in protected):
        fail("D02 independent protected and changed raster probes must be distinct actual pixels")


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _reader(route):
    return {"mediaTypes":[MIME], "maximumFrames":1, "maximumPixels":route["maximumPixels"], "maximumBytes":route["maximumBytes"]}


def _request(route,enrolled):
    roles,sources = route["roles"], enrolled["sources"]
    original = {"method":"nativeQuery","kind":"objects","operation":"get","id":enrolled["original"]["id"],
                "pointer":enrolled["original"]["pointer"],"limit":1}
    base = _ref("original","/records/0/value")
    style = {"method":"nativeInvoke","revision":sources["style"]["revision"],"operation":sources["style"]["operation"],
             "inputs":{"native":base,"protectedFeatures":deepcopy(enrolled["protectedFeatures"]),"seed":route["seed"]}}

    def raster(stage,native):
        pin=sources["artwork"]
        return {"id":stage,"file":roles["artwork"],
                "request":{"method":"nativeInvoke","revision":pin["revision"],"operation":pin["operation"],"seed":route["seed"],
                           "inputs":{"nativeIllustration":native,"revision":pin["revision"],"seed":route["seed"]}},
                "artifacts":[{"id":stage+"-png","pointer":"/result/artifacts/0","kind":"inline-codec",
                              "mediaTypes":[MIME],"maximumBytes":route["maximumBytes"]}]}

    steps=[{"id":"original","file":roles["original"],"request":original}, raster("before",base),
           {"id":"style","file":roles["style"],"request":style}, raster("after",_ref("style","/result/native"))]
    return {REQUEST: deepcopy(route), "experiments":{"candidate":{"schema":"asterion.native-experiment/1",
            "immutableReceivers":[roles[key] for key in ROLES],"steps":steps}},
            "outputObservations":{"candidate":{name+"-png":_reader(route) for name in ("before","after")}}}


def compile_route(*,route,enrolled,tolerances,export_policy,max_input_bytes):
    from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
    from .independent_metrics import compile_instrument

    _validate(route,enrolled,enrolled.get("evidence") if isinstance(enrolled,dict) else None)
    request=_request(route,enrolled)
    fields=numerical_references("D02")
    reference=compile_worked_fixture("D02",selectors={name:ROOT+"/"+name for name in fields},
        tolerances=tolerances,export_policy=export_policy,max_input_bytes=max_input_bytes,
        maximum_elements=4,maximum_checks=4)
    descriptors=reference["independent_measurements"]
    for observable,checks in (
            ("native_2d", ("/actualNativeCage", "/actualStrokeAndGate", "/actualPaletteChoice")),
            ("protected_edits", ("/actualProtectedNativeAnchors", "/actualProtectedPixels", "/actualImmutableOwners")),
            ("independent_decode", ("/actualSameCanvasNativeReimport", "/actualChangedPixels"))):
        identity=GATES[observable]
        descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(export_policy),
            "max_input_bytes":max_input_bytes,"specification":{"schema":"asterion.independent-measurement/1","metric":identity,
            "measure":"assertions","kind":"exact","actual":ROOT,"truth":"/"+TRUTH,"maximumElements":4096,
            "maximumChecks":len(checks),"maximumLoss":0,
            "checks":[{"actual":value,"relation":"equal","literal":True} for value in checks],
            "observationScope":"D02 actual immutable native drawing, scoped K04 intervention and independently reopened E01 PNG"}}
        compile_instrument(descriptor)
        descriptors.append(descriptor)
    return {"request":request,"truth":{TRUTH:deepcopy(enrolled),**reference["protectedTruth"]},
            "independent_measurements":descriptors}


def seal_task(compiled,*,identity,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_trial_request
    if not all(_token(v) for v in (identity,independent_group,stratum)):
        fail("D02 seal requires a held-out task, group and stratum")
    descriptors=compiled["independent_measurements"]
    metrics={row["specification"]["metric"] for row in descriptors}
    equations=sorted(metrics-set(GATES.values()))
    assignments={**GATES,**{name:name for name in equations}}
    if not isinstance(instruments,dict) or set(instruments) != metrics or set(assignments.values()) != metrics:
        fail("D02 requires its actual independently opened native evaluator definitions")
    bindings={key:{"identity":name,"owner":instruments[name].owner,"revision":instruments[name].revision,"kind":"exact"}
              for key,name in assignments.items()}
    request=seal_trial_request(compiled["request"],descriptors,instruments=instruments,bindings=bindings,budget=budget)
    truth=compiled["truth"]
    evidence=truth[TRUTH]["evidence"]
    frozen={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,
        "profile":"E01","gate":"G05","fixtures":["D02"],"observables":list(GATES),"instruments":bindings,
        "annexClauses":list(annex_clauses),"workedObservations":{"D02":dict(WORKED)},"workedEquations":equations,
        "requestDigest":observed_fingerprint(request,budget),"truthDigest":observed_fingerprint(truth,budget)}
    freeze_route(request,frozen,truth,budget)
    return frozen,{**{key:frozen[key] for key in ("identity","evidence","independent_group","stratum","profile")},
                   "request":request,"truth":truth}


def freeze_route(request,frozen,truth,budget):
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    route,enrolled=request.get(REQUEST),truth.get(TRUTH)
    if "D02" not in frozen.get("fixtures",()):
        if route is not None or enrolled is not None:
            fail("An unrelated trial cannot borrow a D02 independent drawing route")
        return None
    if route is None and enrolled is None and not (
            set(frozen.get("workedObservations",{}).get("D02",())) & set(WORKED)
            or any(name.startswith("D02/") for name in frozen.get("workedEquations",()))):
        return None
    if (frozen.get("gate") != "G05" or frozen.get("profile") != "E01"
            or not isinstance(request.get(TRIAL_ENROLLMENT_KEY),dict) or request.get("processTrials")):
        fail("D02 requires its actual E01/G05 allocation and signed independent evaluator definitions")
    _validate(route,enrolled,frozen.get("evidence"))
    participants={row["namespace"] for row in enrolled["sources"].values()}
    if any(row.get("owner") in participants for row in frozen["instruments"].values()):
        fail("D02 evaluator cannot be owned by an original, style or artwork participant")
    expected=_request(route,enrolled)
    if any(request.get(key) != expected[key] for key in ("experiments","outputObservations")):
        fail("D02 sealed native source, style intervention or independent PNG roles were substituted")
    budget.charge(work=64 + sum(len(enrolled[key]) for key in ("protectedPixels","changedPixels","protectedFeatures")))
    return {"route":route,"enrolled":enrolled,"steps":expected["experiments"]["candidate"]["steps"]}


def validate_session(session,binding):
    roles,sources=(binding["route"]["roles"],binding["enrolled"]["sources"])
    if session.primary != roles["artwork"]:
        fail("D02 must run the exact E01 vector raster primary")
    for name,profile in ROLES.items():
        actor,source=session.files.get(roles[name]),sources[name]
        if actor is None or (actor.namespace,actor.revision,actor.profile) != (source["namespace"],source["revision"],profile):
            fail("D02 native host actual original, style or drawing owner differs from the frozen source")


def _roster(rows,bound,budget):
    if not isinstance(rows,list) or not 0 < len(rows) <= bound:
        fail("D02 actual native roster escaped the independently allocated extent")
    budget.charge(work=len(rows))
    table={}
    for row in rows:
        key=row.get("id") if isinstance(row,dict) else None
        if not _token(key) or key in table:
            fail("D02 actual source contains ambiguous or absent exact identities")
        table[key]=row
    return table


def _record(rows,rule,kind,bound,budget):
    if not isinstance(rows,list) or not 1 <= len(rows) <= bound:
        fail("D02 actual retained Style computation roster is missing or unbounded")
    budget.charge(work=len(rows))
    selected=[row for row in rows if isinstance(row,dict) and row.get("rule")==rule and row.get("kind")==kind]
    if len(selected)!=1:
        fail("D02 actual enrolled native Style computation is absent or ambiguous")
    return selected[0]


def _lineage(value):
    for _ in range(8):
        if _token(value):
            return value
        if not isinstance(value,dict):
            break
        value=value.get("source")
    return None  # Not an independently selected candidate's exact source incidence.


def _orientation(rows, ids, dimension, budget):
    points=[]
    for identity in ids:
        position=rows.get(identity,{}).get("position")
        if not _position(position,dimension):
            fail("D02 actual original or styled orientation control is absent")
        points.append(tuple(Fraction(value) for value in position))
    budget.charge(work=192)
    delta=[tuple(v-o for v,o in zip(point,points[0],strict=True)) for point in points[1:]]
    if dimension==2:
        a,b=delta
        return a[0]*b[1]-a[1]*b[0]
    a,b,c=delta
    return (a[0]*(b[1]*c[2]-b[2]*c[1])-a[1]*(b[0]*c[2]-b[2]*c[0])+a[2]*(b[0]*c[1]-b[1]*c[0]))


def _style_observation(original,styled,enrolled,bound,budget):
    trail=styled.get("styleConstruction")
    cage=_record(trail,enrolled["cageRule"],"constrained-cage-displacement",bound,budget)
    base=_roster(original.get("controlPoints"),bound,budget)
    current=_roster(styled.get("controlPoints"),bound,budget)
    cage_rows=cage.get("sourceControlPoints")
    if (not isinstance(cage_rows,list) or _roster(cage_rows,bound,budget)!=base or set(current)!=set(base)
            or cage.get("units")!="m" or original.get("units")!="m" or styled.get("units")!="m"
            or not _token(original.get("frame")) or cage.get("frame")!=original["frame"] or styled.get("frame")!=original["frame"]
            or not isinstance(cage.get("orientationCells"),list) or not 0 < len(cage["orientationCells"]) <= bound
            or original.get("orientationCells")!=cage["orientationCells"] or styled.get("orientationCells")!=cage["orientationCells"]
            or not isinstance(cage.get("displacements"),list) or len(cage["displacements"])!=len(base)):
        fail("D02 actual constrained cage must retain exact original metric incidence and orientation cells")
    for cell in cage["orientationCells"]:
        ids=cell.get("controls") if isinstance(cell,dict) else None
        if not _tokens(ids,3,4) or not set(ids)<=set(base):
            fail("D02 actual orientation incidence selects absent or repeated controls")
        dim=len(ids)-1
        left,right=_orientation(base,ids,dim,budget),_orientation(current,ids,dim,budget)
        if not left or not right or (left>0)!=(right>0):
            fail("D02 actual styled cage reverses or collapses an original orientation cell")
    moves={row["id"]:delta for row,delta in zip(cage_rows,cage["displacements"],strict=True)}
    jaw=[]
    for identity, x in zip(enrolled["jawControls"],(-.080,.080),strict=True):
        budget.charge(work=12)
        old,new,delta=base.get(identity,{}).get("position"),current.get(identity,{}).get("position"),moves.get(identity)
        if (not isinstance(old,list) or len(old) not in (2,3) or not _position(old,len(old)) or not _position(new,len(old))
                or not _position(delta,len(old)) or abs(old[0]-x)>1e-12
                or any(abs((a+d)-b)>1e-12 for a,b,d in zip(old,new,delta,strict=True)) or abs(new[0]-old[0])<1e-6):
            fail("D02 actual styled jaw must move the exact independently enrolled original cage controls")
        jaw.append(new[0])
    before=_roster(original.get("semanticAnchors"),bound,budget)
    after=_roster(styled.get("semanticAnchors"),bound,budget)
    for feature in enrolled["protectedFeatures"]:
        budget.charge(work=len(before)+len(after))
        left={key:row for key,row in before.items() if row.get("feature")==feature}
        right={key:row for key,row in after.items() if row.get("feature")==feature}
        if not left or left!=right or any(not isinstance(row.get("position"),list)
                or len(row["position"]) not in (2,3) or not _position(row["position"],len(row["position"])) for row in left.values()):
            fail("D02 scoped cage or later Style rule moved the actual protected anchors")
    paths=styled.get("paths")
    if not isinstance(paths,list) or not 0 < len(paths) <= bound or any(not isinstance(row,dict) for row in paths):
        fail("D02 actual selected and styled curve extent is not retained")
    budget.charge(work=len(paths))
    stroke=enrolled["stroke"]
    _record(trail,stroke["rule"],"native-arclength-stroke",bound,budget)
    widths=[]
    for row in paths:
        correspondence=row.get("sourceCorrespondence")
        if (row.get("styleRule")!=stroke["rule"] or not isinstance(correspondence,dict)
                or _lineage(correspondence.get("path"))!=stroke["sourcePath"]):
            continue
        samples,values=correspondence.get("samples"),row.get("widths")
        if (not isinstance(samples,list) or not 0 < len(samples) <= bound or not isinstance(values,list) or len(values)!=len(samples)):
            fail("D02 actual emitted stroke lost its sampled width correspondence")
        budget.charge(work=len(samples))
        for sample,value in zip(samples,values,strict=True):
            if (isinstance(sample,dict) and _num(sample.get("coordinate"))
                    and sample["coordinate"]==stroke["coordinate"]):
                if not _num(value) or value <= 0:
                    fail("D02 matched realized stroke width is not finite and positive")
                widths.append(value)
    if len(widths)!=1:
        fail("D02 exact arclength width must name one actual emitted native sample")
    selection=enrolled["selection"]
    gate=_record(trail,selection["rule"],"role-material-contour-selection",bound,budget)
    candidates=set(selection["candidates"])
    sources,retained=gate.get("sourcePaths"),gate.get("retained")
    if (not isinstance(sources,list) or not 0 < len(sources) <= bound or not isinstance(retained,list)
            or len(retained)>bound or any(not isinstance(row,dict) for row in sources)):
        fail("D02 actual contour selection lacks bounded original and retained incidence")
    budget.charge(work=len(sources)+len(retained))
    source_ids={_lineage(row.get("id")) for row in sources}
    admitted={_lineage(value) for value in retained} & candidates
    final={_lineage(row.get("id")) for row in paths} & candidates
    if not candidates <= source_ids or not admitted or admitted==candidates or admitted!=final:
        fail("D02 nominal contour list differs from the actual source and emitted native curve population")
    selection_count=len(admitted)
    palette=enrolled["palette"]
    branch=_record(trail,palette["rule"],"role-conditioned-palette-bands",bound,budget)
    raw=_roster(branch.get("sourceRegions"),bound,budget).get(palette["region"],{})
    final_region=_roster(styled.get("regions"),bound,budget).get(palette["region"],{})
    illumination,bands=raw.get("illumination"),branch.get("bands")
    if (not _num(illumination) or not isinstance(bands,list) or not 2 <= len(bands) <= bound
            or any(not isinstance(row,dict) or not _num(row.get("upper")) or not _token(row.get("role"))
                   or not _position(row.get("color"),4) for row in bands)
            or any(a["upper"]>=b["upper"] for a,b in zip(bands,bands[1:]))):
        fail("D02 palette material readout lacks the actual ordered native thresholds and illumination")
    budget.charge(work=len(bands))
    band=next((i for i,row in enumerate(bands[:-1]) if illumination<=row["upper"]),len(bands)-1)
    if (final_region.get("styleRule")!=palette["rule"] or final_region.get("paletteRole")!=bands[band]["role"]
            or final_region.get("fill")!=bands[band]["color"] or final_region.get("color")!=bands[band]["color"]):
        fail("D02 direct native palette band does not match the actual styled region")
    return {"jaw_controls_metres":jaw,"stroke_width_pixels":widths,"admitted_curve_count":[selection_count],
            "rough_palette_band_index":[band]}


def _envelope(state,step,budget,source=None):
    rows=state["steps"]
    row=rows.get(step["id"],{})
    result,proof=row.get("result"),row.get("observation",{})
    call=resolve_observed(step["request"],rows,budget)
    if (not isinstance(result,dict) or proof.get("operation")!=call["method"]
            or proof.get("requestDigest")!=observed_fingerprint(call,budget)
            or proof.get("resultDigest")!=observed_fingerprint(result,budget)):
        fail("D02 actual retained native response differs from the frozen consumed source")
    if source is not None and (proof.get("actualNativeDispatch") is not True
            or proof.get("nativeRequestMethod")!="nativeInvoke" or proof.get("nativeOperation")!=source["operation"]
            or proof.get("sourceNamespace")!=source["namespace"] or proof.get("sourceRevision")!=source["revision"]
            or any(result.get(key)!=source[key] for key in ("namespace","revision","mechanism"))):
        fail("D02 native response did not come from the actual frozen source owner and mechanism")
    return result


def _frame(outcome,records,envelope,stage,native,source,route,budget):
    result=envelope.get("result")
    if (not isinstance(result,dict) or result.get("state")!="unaccepted-candidate"
            or not isinstance(result.get("artifacts"),list) or len(result["artifacts"])!=1
            or not isinstance(result.get("objects"),list) or len(result["objects"])!=2
            or not isinstance(result.get("outputs"),list) or len(result["outputs"])!=1
            or any(not isinstance(row,dict) for row in (*result["objects"], *result["artifacts"]))):
        fail("D02 E01 must actually export the direct retained native vector construction")
    body=next((row.get("payload") for row in result["objects"] if row.get("id")==result.get("construction")
               and row.get("type")=="owned:E01-construction"),None)
    shown=next((row.get("payload") for row in result["objects"] if row.get("id")==result["outputs"][0]
                and row.get("type")=="media:image"),None)
    if (not isinstance(body,dict) or not isinstance(shown,dict) or body.get("realization")!="direct-native-vector-paint"
            or observed_fingerprint(body.get("native"),budget)!=observed_fingerprint(native,budget)
            or shown.get("native2D") is not True or shown.get("construction")!=result["construction"]):
        fail("D02 E01 rasterization did not consume the exact original or actual styled native construction")
    artifact=result["artifacts"][0]
    key=stage+"-png"
    actual,decoded=outcome.outputs.get(key),records.get(key,{})
    image=decoded.get("decoded",{})
    frames=image.get("frames")
    if (actual is None or actual.resource is not None or actual.media_type!=MIME or artifact.get("mime")!=MIME
            or shown.get("resource")!=artifact.get("id") or artifact.get("construction")!=result["construction"]
            or actual.sha256!=artifact.get("sha256") or decoded.get("sha256")!=actual.sha256
            or (actual.namespace,actual.revision)!=(source["namespace"],source["revision"])
            or not 0 < actual.size <= route["maximumBytes"] or image.get("decoder")!="independent-pillow/1"
            or not isinstance(frames,list) or len(frames)!=1 or not isinstance(frames[0],dict)):
        fail("D02 requires the independently reopened exact actual native PNG")
    frame=frames[0]
    width,height=frame.get("width"),frame.get("height")
    if (type(width) is not int or type(height) is not int or min(width,height)<=0 or width*height>route["maximumPixels"]
            or not isinstance(frame.get("rgba"),bytes) or len(frame["rgba"])!=width*height*4):
        fail("D02 actual PNG escaped the independently frozen complete raster scope")
    return frame


def _sample(frame,point,budget):
    x,y=point
    width,height=frame["width"],frame["height"]
    if not (0 <= x < width and 0 <= y < height):
        fail("D02 protected, changed or palette probe lies outside the actual reopened raster")
    budget.charge(work=4)
    i=4*(y*width+x)
    return list(frame["rgba"][i:i+4])


def observe_trial(outcome,records,binding,budget):
    route,enrolled,steps=binding["route"],binding["enrolled"],binding["steps"]
    state,sources=outcome.native_state,enrolled["sources"]
    before=state.get("receiversBefore")
    if (outcome.profile!="E01" or not isinstance(before,dict) or before!=state.get("receiversAfter")
            or set(before)!=set(route["roles"].values())):
        fail("D02 actual independently opened source closures must remain identical")
    for key,role in route["roles"].items():
        source=sources[key]
        pin={k:source[k] for k in ("namespace","revision")}
        closure=before[role]
        if (state.get("files",{}).get(role)!={**pin,"profile":ROLES[key]} or not isinstance(closure,dict)
                or any(closure.get(k)!=v for k,v in pin.items()) or not _pin(closure.get("signedManifestChunk"))
                or not _pin(closure.get("closureDigest")) or closure.get("materialized") is not True
                or closure.get("authority")!="authorized-for-observation"):
            fail("D02 actual source closure differs from the independently pinned file")
    original=_envelope(state,steps[0],budget)
    selected=original.get("records")
    if (not isinstance(selected,list) or len(selected)!=1 or not isinstance(selected[0],dict)
            or selected[0].get("id")!=enrolled["original"]["id"] or not isinstance(selected[0].get("value"),dict)
            or observed_fingerprint(selected[0]["value"],budget)!=enrolled["original"]["sha256"]):
        fail("D02 actual K01 record does not match the independently frozen original native drawing")
    native=selected[0]["value"]
    style=_envelope(state,steps[2],budget,sources["style"]).get("result")
    if (not isinstance(style,dict) or not isinstance(style.get("native"),dict) or style.get("receiverModified") is not False
            or style.get("protectedFeatures")!=enrolled["protectedFeatures"]):
        fail("D02 actual scoped K04 intervention lost protected scope or used an alternate source")
    styled=style["native"]
    readings=_style_observation(native,styled,enrolled,route["maximumRecords"],budget)
    original_png=_frame(outcome,records,_envelope(state,steps[1],budget,sources["artwork"]),
                        "before",native,sources["artwork"],route,budget)
    styled_png=_frame(outcome,records,_envelope(state,steps[3],budget,sources["artwork"]),
                      "after",styled,sources["artwork"],route,budget)
    if any(original_png[key]!=styled_png[key] for key in ("width","height")):
        fail("D02 independently reopened actual PNG canvas changed under local Style intervention")
    if any(_sample(original_png,p,budget)!=_sample(styled_png,p,budget) for p in enrolled["protectedPixels"]):
        fail("D02 actual scoped protected raster probes changed")
    if any(_sample(original_png,p,budget)==_sample(styled_png,p,budget) for p in enrolled["changedPixels"]):
        fail("D02 unchanged raster cannot substitute for the independently observed intervention")
    palette=enrolled["palette"]
    if _sample(styled_png,palette["pixel"],budget)!=palette["rgba"]:
        fail("D02 actual palette choice did not survive the independent conventional PNG readout")
    return {"schema":"asterion.d02-independent-drawing/1",**readings,
            "actualNativeCage":True,"actualStrokeAndGate":True,"actualPaletteChoice":True,
            "actualProtectedNativeAnchors":True,"actualProtectedPixels":True,"actualImmutableOwners":True,
            "actualSameCanvasNativeReimport":True,"actualChangedPixels":True,"aestheticQualityEstablished":False}
