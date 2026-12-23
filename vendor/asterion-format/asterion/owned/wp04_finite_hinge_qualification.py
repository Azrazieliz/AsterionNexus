"""Independent G06 play-once finite hinge playback, not mechanical closure."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math

from .conformance import NativeIndependentInstrument,rational
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator
from .native_experiments import exact_pointer
from ..knowledge_motion_native_finite import OPERATION as SAMPLE

SCHEMA="asterion.wp04.g06-finite-hinge-playback/1"
BIND="wp04FiniteHingePlayback"
OUTPUT="wp04-g06-finite-hinge-playback"
METRIC="G06/E04/finite-observed-hinge/playback"
PRIMARY="producer"
LIVE="actual-finite-apng"
PINS=("namespace","revision","signedManifestChunk","closureDigest")
ROLES={PRIMARY,"motion","original","conformance"}


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","G06 independently observed finite hinge playback: "+message)


def _sha(v):
    return isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v)


def _positive(v):
    return type(v) is int and 0<v<=2**31


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _number(x):
    return type(x) in (int,float) and (type(x) is not int or x.bit_length()<=53) and math.isfinite(x)


def recipe(b):
    fields={"sources","attachment","operation","inputs","system","component","originals","constructionRoots",
        "maximumOutputBytes","maximumFrames","maximumPixels","maximumMarkerPixels","minimumMarkerTravel","motionProfile"}
    if not isinstance(b,dict) or set(b)!=fields or not isinstance(b["sources"],dict) or set(b["sources"])!=ROLES:
        fail("exact separately signed producer, newly constructed K06, independent conformance and withheld original roles are mandatory")
    sources=b["sources"]
    if (any(not isinstance(row,dict) or set(row)!=set(PINS) or not row["namespace"] or not all(_sha(row[k]) for k in PINS[1:])
            for row in sources.values()) or len({r["namespace"] for r in sources.values()})!=len(ROLES)
            or len({r["revision"] for r in sources.values()})!=len(ROLES)):
        fail("signed owner/revision/manifest/complete closure pins cannot name equivalent-role aliases")
    fit=b["constructionRoots"]
    if not isinstance(fit,list) or len(fit)<4 or len(set(fit))!=len(fit) or not all(map(_sha,fit)):
        fail("finite hinge must retain the raw stereo fit and independent selection originals")
    motion=sources["motion"];producer=sources[PRIMARY]
    if not isinstance(b["motionProfile"],str) or not b["motionProfile"].startswith(motion["namespace"]+":"):
        fail("the newly constructed K06 must name its own actual signed profile object")
    a=b["attachment"]
    if (not isinstance(a,dict) or set(a)!={"method","namespace","revision","manifestChunk","policy"} or a["method"]!="clipAttach"
            or a["namespace"]!=motion["namespace"] or a["revision"]!=motion["revision"] or a["manifestChunk"]!=motion["signedManifestChunk"]
            or not isinstance(a["policy"],dict) or not a["policy"].get("activeLease")):
        fail("ordinary E04 must adopt the actual exact signed Motion offer")
    if not _binding_evaluator(a,SAMPLE,sources["conformance"]):
        fail("Motion sampling must pin the separately owned signed conformance file")
    if (not isinstance(b["operation"],str) or not b["operation"].startswith("produce/finite-spatial-motion/")
            or not all(isinstance(b[k],str) and b[k] for k in ("component","system"))
            or not isinstance(b["inputs"],dict) or "finiteMotionSource" in b["inputs"]
            or b["inputs"].get("motionSystem",b["system"])!=b["system"]
            or b["inputs"].get("motionComponent",b["component"])!=b["component"]
            or not all(_positive(b[k]) for k in ("maximumOutputBytes","maximumFrames","maximumPixels","maximumMarkerPixels","minimumMarkerTravel"))
            or b["maximumFrames"]<3):
        fail("only actual ordinary nonlooping native finite hinge production is authorized")
    handle={key:_ref("attach",f"/{key}") for key in ("namespace","revision","lease","lease_epoch","generation")}
    args={**b["inputs"],"finiteMotionSource":handle,"motionSystem":b["system"],"motionComponent":b["component"],
          "outputFormat":"apng","playback":"once","revision":producer["revision"]}
    call={"method":"nativeInvoke","namespace":producer["namespace"],"revision":producer["revision"],"operation":b["operation"],"inputs":args}
    originals=b["originals"]
    if not isinstance(originals,list) or not 3<=len(originals)<=min(32,b["maximumFrames"]):
        fail("an independent nonstatic hinge needs multiple separately observed original playback times")
    images={LIVE:{"mediaTypes":["image/apng"],"maximumBytes":b["maximumOutputBytes"],"maximumFrames":b["maximumFrames"],"maximumPixels":b["maximumPixels"]}}
    steps=[]
    raw_set=set()
    clocks=[]
    for i,original in enumerate(originals):
        if (not isinstance(original,dict) or set(original)!={"object","sha256","root","captureLineage","frame","maximumBytes","markerRGBA"}
                or not isinstance(original["object"],str) or not original["object"].startswith(sources["original"]["namespace"]+":")
                or not all(_sha(original[k]) and original[k] not in fit and original[k] not in raw_set for k in ("sha256","root"))
                or not isinstance(original["captureLineage"],list) or not original["captureLineage"]
                or any(not _sha(x) or x in fit for x in original["captureLineage"])
                or type(original["frame"]) is not int or not 0<=original["frame"]<b["maximumFrames"]
                or not _positive(original["maximumBytes"]) or not isinstance(original["markerRGBA"],list)
                or len(original["markerRGBA"])!=4 or original["markerRGBA"][3]!=255
                or not all(type(v) is int and 0<=v<=255 for v in original["markerRGBA"])):
            fail("untouched actual original marker pictures must be byte-pinned and disjoint from all construction evidence")
        raw_set.update((original["root"],original["sha256"]))
        clocks.append(original["frame"])
        name=f"finite-original-{i}"
        images[name]={"mediaTypes":["image/png"],"maximumBytes":original["maximumBytes"],"maximumPixels":b["maximumPixels"],"maximumFrames":1}
        steps.append({"id":name,"file":"original","request":{"method":"nativeQuery","operation":"get","kind":"objects","id":original["object"],"limit":1},
                      "artifacts":[{"id":name,"pointer":"/records/0/payload"}]})
    if sorted(set(clocks))!=clocks:
        fail("actual held-out playback clocks must be distinct and chronological")
    steps+= [
        {"id":"motion-profile","file":"motion","request":{"method":"nativeQuery","operation":"get","kind":"objects","id":b["motionProfile"],"limit":1}},
        {"id":"attach","file":PRIMARY,"request":deepcopy(a)},
        {"id":"playback","file":PRIMARY,"request":call,"artifacts":[{"id":LIVE,"kind":"inline-codec",
            "pointer":"/result/artifacts/0","mediaTypes":["image/apng"],"maximumBytes":b["maximumOutputBytes"]}]},
        {"id":"exact-motion","file":"motion","request":{"method":"nativeInvoke","operation":SAMPLE,
            "namespace":motion["namespace"],"revision":motion["revision"],
            "inputs":{"system":b["system"],"times":_ref("playback","/result/objects/1/payload/sourceTimes")}}},
        {"id":"forced-loop","file":PRIMARY,"request":{**call,"inputs":{**args,"playback":"repeat"}},"expectedError":"E_ASSERT"},
    ]
    req={"wp04Qualification":SCHEMA,BIND:deepcopy(b),
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":sorted(sources),"steps":steps}},
        "outputObservations":{"candidate":images}}
    truth={"originalHashes":sorted(r["sha256"] for r in originals),"minimumTravel":b["minimumMarkerTravel"],
           "zero":0,"frameWitnesses":len(clocks)}
    return req,truth


def _centroid(frame,rgba,maximum,budget):
    width,height=frame["width"],frame["height"]
    pixels=frame["rgba"]
    if len(pixels)!=width*height*4:
        fail("independent original/published RGBA has a wrong physical extent")
    marker=bytes(rgba)
    n=sx=sy=0
    for y in range(height):
        budget.charge(work=width*8)
        for x in range(width):
            at=4*(y*width+x)
            if pixels[at:at+4]==marker:
                n+=1;sx+=x;sy+=y
    if not 1<=n<=maximum:
        fail("the exact calibrated opaque marker is absent, ambiguous or outside the independently admitted region size")
    return Fraction(sx,n),Fraction(sy,n)


def observe_finite_hinge(native,records,budget,b):
    before,after=native["receiversBefore"],native["receiversAfter"]
    if before!=after or any(before[role]["authority"]!="authorized-for-observation" or before[role]["materialized"] is not True
            or any(before[role][k]!=pin[k] for k in PINS) for role,pin in b["sources"].items()):
        fail("the real signed source, receiver, and untouched original closures must remain exact and immutable")
    dispatch=native["steps"]["playback"]["result"]
    actual=dispatch["result"]
    construction,=(row["payload"] for row in actual["objects"] if row["id"]==actual["construction"] and row["type"]=="owned:E04-construction")
    native_scene=construction["scene"]
    timeline=native_scene["timeline"]
    source,=timeline["sourcePins"]
    sampled=construction["measuredFiniteMotion"]
    signed_profile,=native["steps"]["motion-profile"]["result"]["records"]
    if (signed_profile["id"]!=b["motionProfile"] or signed_profile["type"]!="asterion:profile"
            or signed_profile["payload"]["data"]["knowledgeReconstruction"]["state"]!="fitted-unaccepted-native-knowledge"
            or sorted(signed_profile["payload"]["data"]["knowledgeReconstruction"]["sourceScopes"][b["system"]]["sourceRoots"])!=sorted(b["constructionRoots"])):
        fail("the actual K06 signed profile is not the finite owned E09 construction over these raw stereo original roots")
    direct=native["steps"]["exact-motion"]["result"]
    if direct["result"]!=sampled or any(direct[k]!=b["sources"]["motion"][k] for k in ("namespace","revision")):
        fail("ordinary E04 did not consume the exact same source-owned native finite law sampled on clean K06")
    if (construction["motionInterpretation"]!="kinematic-fixed-origin-hinge" or construction["playback"]["repeat"] is not False
            or construction["collisionClaimed"] is not False or timeline["periodic"] is not False
            or source!={"namespace":b["sources"]["motion"]["namespace"],"revision":b["sources"]["motion"]["revision"],"operation":SAMPLE,"system":b["system"]}
            or sampled["domain"]["quantity"]!="component-hinge-angle" or sampled["domain"]["component"]!=b["component"]):
        fail("the actual native finite receiver must preserve the K06 source, component and no-wrap authority")
    artifact=records[LIVE]["decoded"]
    images=artifact["frames"]
    clocks=list(map(rational,construction["samples"]))
    durations=list(map(rational,construction["durations"]))
    if artifact["envelope"]["plays"]!=1 or len(images)!=len(clocks) or len(images)!=len(durations):
        fail("actual conventional bytes must reopen every native replay frame with exactly one play")
    t=Fraction(0)
    for clock,delay,image in zip(clocks,durations,images,strict=True):
        if t!=clock or delay<=0 or rational(image["duration"])!=delay:
            fail("actual conventional frame duration mismatches the exact native playback clock")
        t+=delay
    if t!=rational(timeline["duration"]):
        fail("actual conventional playback did not preserve the full native finite window")
    if not native["steps"]["forced-loop"]["observation"].get("actualNativeDispatch"):
        fail("loop prohibition must reject an otherwise actual native dispatch")
    native_lane,=timeline["channels"]
    if native_lane["target"]!={"kind":"component","id":b["component"]} or native_lane["path"]!="rotation":
        fail("actual finite angle never reached the native rotated component")
    component,=(row for row in native_scene["components"] if row["id"]==b["component"])
    rest=component.get("nodeTransform",{}).get("rotation",[0.,0.,0.,1.])
    pivot=component.get("nodeTransform",{}).get("translation",[0.,0.,0.])
    axis=sampled["domain"]["axis"]
    if sampled["domain"]["pivot"]!=pivot or abs(sum(a*a for a in axis)-1)>1e-8:
        fail("actual source and preserved component must agree on the calibrated fixed pivot and axis")
    source_knots=list(map(rational,construction["sourceTimes"]))
    actual_angles=sampled["samples"]
    if (not source_knots or list(map(rational,timeline["times"]))!=[key-source_knots[0] for key in source_knots]
            or [rational(row["time"]) for row in actual_angles]!=source_knots):
        fail("native finite timeline smoothed over or moved the actual acquired source knots")
    for knot,quaternion in zip(actual_angles,native_lane["samples"],strict=True):
        angle,=knot["value"]
        a,bx,c=(x*math.sin(angle/2) for x in axis)
        d=math.cos(angle/2)
        x,y,z,w=rest
        predicted=(d*x+a*w+bx*z-c*y,d*y-a*z+bx*w+c*x,d*z+a*y-bx*x+c*w,d*w-a*x-bx*y-c*z)
        budget.charge(work=256)
        if abs(abs(sum(u*v for u,v in zip(quaternion,predicted,strict=True)))-1)>1e-7:
            fail("actual rotated native component is inconsistent with independently recomputed signed hinge action")
    centroids=[]
    hashes=[]
    error=Fraction(0)
    for i,reference in enumerate(b["originals"]):
        evidence=records[f"finite-original-{i}"]
        if evidence["sha256"]!=reference["sha256"]:
            fail("author text cannot substitute the actual independently captured original PNG")
        original,=evidence["decoded"]["frames"]
        display=images[reference["frame"]]
        if (original["width"],original["height"])!=(display["width"],display["height"]):
            fail("raw held-out original and actual published playback do not share the measured display chart")
        actual=_centroid(display,reference["markerRGBA"],b["maximumMarkerPixels"],budget)
        expected=_centroid(original,reference["markerRGBA"],b["maximumMarkerPixels"],budget)
        error=max(error,max(abs(x-y) for x,y in zip(actual,expected,strict=True)))
        centroids.append(actual)
        hashes.append(evidence["sha256"])
    travel=max(max(abs(x-y) for x,y in zip(a,z,strict=True)) for a in centroids for z in centroids)
    if error:
        fail("actual reopened finite playback's exact opaque marker differs from the separately signed held-out capture")
    return {"originalHashes":sorted(hashes),"frameWitnesses":len(centroids),"maximumMarkerError":0,
            "actualMarkerTravel":int(travel)}


def compile_finite_hinge(*,binding,owner_policy,max_input_bytes):
    req,truth=recipe(binding)
    checks=[{"actual":"/originalHashes","truth":"/originalHashes","relation":"exact-set"},
        {"actual":"/frameWitnesses","truth":"/frameWitnesses","relation":"equal"},
        {"actual":"/maximumMarkerError","truth":"/zero","relation":"equal"},
        {"actual":"/actualMarkerTravel","truth":"/minimumTravel","relation":"greater-or-equal"}]
    instrument={"operation":"evaluation.measure/"+METRIC,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":METRIC,"measure":"assertions","kind":"exact",
            "actual":"/conventional/"+OUTPUT,"truth":"/wp04FiniteHingeAdmission","maximumElements":4096,"maximumChecks":len(checks),
            "maximumLoss":0,"checks":checks,"observationScope":"Bounded exact raw original and reopened actual one-shot finite hinge playback."}}
    compile_instrument(instrument)
    return {"schema":SCHEMA,"request":req,"truth":{BIND:deepcopy(binding),"wp04FiniteHingeAdmission":truth},"independent_measurements":[instrument]}


def _scope(frozen):
    return (frozen.get("profile")=="E04" and frozen.get("gate")=="G06" and frozen.get("fixtures")==[]
        and frozen.get("observables")==["playback"] and frozen["instruments"]["playback"].get("identity")==METRIC)


def validate_finite_hinge(request,frozen,truth):
    b=request.get(BIND)
    if b is None:
        if request.get("wp04Qualification")==SCHEMA or BIND in truth:
            fail("G06 finite hinge must retain its independently signed playback scope")
        return None
    expected,admission=recipe(b)
    if not _scope(frozen) or b!=truth.get(BIND) or admission!=truth.get("wp04FiniteHingeAdmission") or any(request.get(k)!=v for k,v in expected.items()):
        fail("actual ordinary finite native request differs from the signed independent playback allocation")
    return b


def seal_finite_hinge(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    instrument=instruments.get(METRIC)
    if (compiled["schema"]!=SCHEMA or set(instruments)!={METRIC} or not isinstance(instrument,NativeIndependentInstrument)
            or instrument.metric!=METRIC or not all(isinstance(v,str) and v for v in (identity,evidence,independent_group,stratum))):
        fail("finite playback needs an independently signed exactly scoped native instrument")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E04",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=[],observables=["playback"],annexClauses=list(annex_clauses),
        instruments={"playback":{"identity":METRIC,"owner":instrument.owner,"revision":instrument.revision,"kind":"exact"}},
        requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def finite_hinge_measurement_input(task,frozen,observed):
    item=observed.conventional.get(OUTPUT)
    if task["request"].get("wp04Qualification")!=SCHEMA or not _scope(frozen) or not isinstance(item,dict):
        fail("finite hinge playback scope cannot stand in for the complete G06")
    return {**task,"truth":{"wp04FiniteHingeAdmission":task["truth"]["wp04FiniteHingeAdmission"]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}},replace(
        observed,native_state={key:observed.native_state[key] for key in ("files","receiversBefore","receiversAfter")},receipts=[],
        conventional={OUTPUT:item})


def validate_hinge_host(session,binding):
    from pathlib import Path
    files=session.files
    if (session.primary!=PRIMARY or set(files)!=ROLES or files[PRIMARY].profile!="E04" or
            files["motion"].profile!="K06" or files["original"].profile=="E09"):
        fail("producer/portable Motion/untouched original must use their actual distinct native host roles")
    if len({file.path.resolve() for file in files.values()})!=len(ROLES):
        fail("immutable signed originals and playable producer must be genuinely distinct files")
    for role,file in files.items():
        if (file.namespace,file.revision)!=(binding["sources"][role]["namespace"],binding["sources"][role]["revision"]):
            fail("host-provided profile differs from the actual signed frozen case")
        options=session.options[role]
        if file.operation_capabilities or any(options.get(key) for key in ("construct","signingKeyFile","publication","taskRuntime")):
            fail("this G06 playback scope cannot construct, publish or train")
        if role!=PRIMARY and (file.allowed_effects or options.get("edit") or options.get("dependencies")):
            fail("the exact K06 and original must be immutable clean standalone sources")
    deps=session.options[PRIMARY].get("dependencies")
    if (files[PRIMARY].allowed_effects!=frozenset({"clipAttach"}) or not isinstance(deps,list) or len(deps)!=2 or
            any(not isinstance(dep,dict) or not isinstance(dep.get("path"),str) for dep in deps)
            or {(Path(dep["path"]).resolve(strict=True),dep.get("revision")) for dep in deps}
                != {(files[k].path.resolve(strict=True),files[k].revision) for k in ("motion","conformance")}):
        fail("E04 must mount only K06 and its exact independent conformance file, never the held-out source")
