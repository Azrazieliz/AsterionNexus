"""One exact external qualification trial for ordinary K06/K04/E04 cooperation."""
from copy import deepcopy
from fractions import Fraction

from .conformance import rational
from .contracts import OwnedFault, digest
from .native_experiments import exact_pointer, resolve_observed
from .wp04_depth_observation import number, vec

PINS=("namespace","revision","signedManifestChunk","closureDigest")
CLIPS=("breathing","wind","art-style")
FORMAT={"apng":"apng","ugoira":"ugoira","video":"mov"}
CONSTRUCTION="/result/objects/1/payload"


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D10 actual native spatial trial: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _clock(value):
    phase=rational(value)
    return {"numerator":phase.numerator,"denominator":phase.denominator}


def _check_sources(sources):
    if not isinstance(sources,dict) or set(sources)!={"animation",*CLIPS}:
        _fail("exact separately signed breathing, wind, E04 and K04 files are required")
    for role,source in sources.items():
        fields=set(PINS)|{"operation","mechanism"}
        prefix="produce/spatial/" if role=="animation" else "style.highlight-visibility/" if role=="art-style" else "motion."
        if role in CLIPS:
            fields.add("lease")
        if role in CLIPS[:2]:
            fields.update(("object","drivers","verificationOperation","verificationMechanism"))
        if (not isinstance(source,dict) or set(source)!=fields or not all(_sha(source[k]) for k in PINS[1:])
                or any(not isinstance(source[k],str) or not source[k]
                       for k in fields-{"drivers"})
                or not source["operation"].startswith(prefix) or len(source["operation"])<=len(prefix)):
            _fail("one frozen source has no actual stable native operation")
        if role in CLIPS[:2] and (not source["object"].startswith(source["namespace"]+":")
                or not isinstance(source["drivers"],list) or not source["drivers"]
                or any(not isinstance(v,str) or not v for v in source["drivers"])
                or len(set(source["drivers"]))!=len(source["drivers"])
                or not source["verificationOperation"].startswith("motion.verify-cycle")):
            _fail("two actual Motion receiver driver rosters are needed")
    if len({s["namespace"] for s in sources.values()})!=4 or len({sources[k]["lease"] for k in CLIPS})!=3:
        _fail("the scene, two Motion files and Art Style must preserve independent signed authority")


def _style_inputs(truth,projection,depth_error):
    if not isinstance(truth,dict):
        _fail("independent style and original media truth are required")
    calibration=truth.get("wp04D10StyleCalibration",{})
    paint=truth.get("wp04PaintedTrack",{})
    target=calibration.get("target",{})
    if (not isinstance(target,dict) or set(target)!={"component","triangle","role","weights","parameter"}
            or not isinstance(target["component"],str) or not target["component"]
            or type(target["triangle"]) is not int or target["triangle"]<0
            or not isinstance(target["role"],str) or target["role"]!=paint.get("surfaceRole")
            or not isinstance(paint.get("track"),str) or not paint["track"]
            or not isinstance(target["weights"],list) or len(target["weights"])!=2
            or not isinstance(projection,dict) or set(projection)!={"maximumInstances","maximumVertices","maximumTriangles"}
            or any(type(v) is not int or v<=0 for v in projection.values())
            or not 0<number(depth_error)<=Fraction(1,1000)):
        _fail("independently authored source face, track, weights and survey bounds are required")
    weights=[vec(row,3) for row in target["weights"]]
    parameter=number(target["parameter"])
    if any(abs(sum(row)-1)>Fraction(1,10**13) or min(row)<0 for row in weights) or not 0<parameter<1:
        _fail("actual sampled track must stay inside the source face")
    barycentric=[float((1-parameter)*a+parameter*b) for a,b in zip(*weights,strict=True)]
    phase_rows=calibration.get("times")
    if not isinstance(phase_rows,list) or not 3<=len(phase_rows)<=16:
        _fail("select the bounded independently calibrated changing visibility phases")
    phases=[rational(row) for row in phase_rows]
    if phases!=sorted(set(phases)) or any(not 0<=phase<6 or (phase*10).denominator!=1 for phase in phases):
        _fail("visibility observations must share exact enrolled 30 fps and distributed millisecond clock phases")
    if set(paint.get("exports",{}))!=set(FORMAT):
        _fail("all three independent media paint calibrations are required")
    for output,rows in paint["exports"].items():
        if (not isinstance(rows,list) or len(rows)!=len(phases) or
                any(rational(row["time"])!=phase or row["frame"]!=phase*30 for phase,row in zip(phases,rows,strict=True))):
            _fail("each raw media calibration must inspect the same actual sample phases: "+output)
    probe={"schema":"asterion.native-semantic-surface-raster-probe/1","id":paint["track"],
           "component":target["component"],"triangle":target["triangle"],"role":target["role"],
           "barycentric":barycentric,"maximumPixelDepthErrorMetres":depth_error}
    return calibration,probe


def build_d10_native_trial(*,sources,attachments,spatial_inputs,projection,depth_error,truth,readers,
                          equation_tolerances,owner_policy,max_input_bytes):
    from .wp04_d10_qualification import compile_d10_qualification
    _check_sources(sources)
    if not isinstance(attachments,dict) or set(attachments)!=set(CLIPS):
        _fail("the three actual owner-issued exact native clip admissions are required")
    for role,pin in ((role,sources[role]) for role in CLIPS):
        clip=attachments[role]
        if (not isinstance(clip,dict) or set(clip)!={"method","namespace","revision","manifestChunk","policy"}
                or clip["method"]!="clipAttach" or any(clip[k]!=pin[k] for k in PINS[:2])
                or clip["manifestChunk"]!=pin["signedManifestChunk"] or not isinstance(clip["policy"],dict)
                or clip["policy"].get("activeLease")!=pin["lease"]):
            _fail("a clip request cannot substitute a different actual signed file or lease")
    calibration,probe=_style_inputs(truth,projection,depth_error)
    if (not isinstance(spatial_inputs,dict) or not isinstance(spatial_inputs.get("view"),dict)
            or not isinstance(spatial_inputs.get("nativeDynamics"),dict)
            or rational(spatial_inputs["nativeDynamics"].get("duration"))!=6
            or spatial_inputs["nativeDynamics"].get("periodic") is not True
            or "nativeSurfacePointProbes" in spatial_inputs["view"]
            or set(spatial_inputs)&{"motionSources","nativeSpatialStyle","additionalOutputFormats","outputFormat","revision","playback"}):
        _fail("authored ordinary six-second metric native solve, not completed candidate outputs, is required")
    if truth["wp04PeriodicDynamics"].get("linearStep")!="solve":
        _fail("the one ordinary native solve must carry the independently calibrated linear mode as well")
    stages={role:[{"request":{"method":"nativeQuery","kind":"objects","operation":"get",
                              "id":sources[role]["object"],"limit":1}}] for role in CLIPS[:2]}
    def live(role):
        step="d10-attach-"+role
        return {key:_ref(step,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}
    inputs=deepcopy(spatial_inputs)
    inputs["view"]["nativeSurfacePointProbes"]=[probe]
    inputs.update(revision=sources["animation"]["revision"],outputFormat="apng",additionalOutputFormats=["ugoira","mov"],playback="repeat",
        motionSources=[{**live(role), "operation":sources[role]["operation"],"drivers":deepcopy(sources[role]["drivers"]),
                        "object":_ref(role,"/records/0/id"),
                        "verification":{**live(role),"operation":sources[role]["verificationOperation"]}} for role in CLIPS[:2]],
        nativeSpatialStyle={"source":live("art-style"),"operation":sources["art-style"]["operation"],
            "times":[_clock(value) for value in calibration["times"]],"projection":deepcopy(projection),"target":deepcopy(calibration["target"])})
    stages["solve"]=[{"request":{"method":"nativeInvoke","operation":sources["animation"]["operation"],"inputs":inputs}}]
    exports={key:{"pointer":f"/result/artifacts/{index}","kind":"inline-codec"} for index,key in enumerate(FORMAT)}
    enrolled={"sources":deepcopy(sources),"scope":{role:{key:pin[key] for key in PINS} for role,pin in sources.items()},
              "operation":sources["animation"]["operation"],"styleSampleCount":len(calibration["times"]),
              "actualTemplate":deepcopy(stages["solve"][0]["request"])}
    return compile_d10_qualification(stages=stages,exports=exports,readers=readers,truth=truth,
        equation_tolerances=equation_tolerances,owner_policy=owner_policy,max_input_bytes=max_input_bytes,
        d10_attachments=attachments,native_enrollment=enrolled)


def observe_d10_native_trial(native,records,enrolled,calibration,paint,budget):
    from .wp04_d10_style_observation import observe_projected_style
    sources=enrolled["sources"]
    _check_sources(sources)
    steps=native["steps"]
    solved=steps["solve"]["result"]
    producer=sources["animation"]
    if (any(solved.get(k)!=producer[k] for k in ("namespace","revision","mechanism"))
            or steps["solve"]["observation"].get("operation")!="nativeInvoke"
            or digest(resolve_observed(enrolled["actualTemplate"],steps,budget))!=steps["solve"]["observation"].get("requestDigest")):
        _fail("observed ordinary render must belong to the exact enrolled E04 file and mechanism")
    scope={}
    for role,expected in sources.items():
        budget.charge(work=64)
        before=native["receiversBefore"][role]
        pin=scope[role]={key:before[key] for key in PINS}
        if (pin!=enrolled["scope"][role] or before.get("authority")!="authorized-for-observation"
                or before.get("materialized") is not True):
            _fail("an independently reopened exact immutable owner closure was substituted")
        if role not in CLIPS:
            continue
        attach_step=steps["d10-attach-"+role]
        attached=attach_step["result"]
        if (attach_step["observation"].get("operation")!="clipAttach" or attached.get("attached") is not True
                or attached.get("receiverUnchanged") is not True or attached.get("lease")!=expected["lease"]
                or any(attached.get(k)!=expected[k] for k in PINS[:2])
                or attached.get("recipient")!={k:producer[k] for k in PINS[:2]}):
            _fail("actual E04 must attach the precise owner-preserving scoped clip")
        rows=[row for row in solved["dependencies"] if isinstance(row,dict)
              and row.get("operation")==expected["operation"] and row.get("consumerRevision")==producer["revision"]
              and all(row.get(k)==attached.get(k) for k in ("namespace","revision","lease","lease_epoch","generation"))]
        if not rows:
            _fail("actual operation dependencies must bind the leased signed mechanism, not merely its profile")
        if role in CLIPS[:2]:
            queries=[row for row in solved["dependencies"] if isinstance(row,dict) and row.get("operation")=="get"
                     and row.get("object")==expected["object"] and row.get("consumerRevision")==producer["revision"]
                     and all(row.get(k)==attached.get(k) for k in ("namespace","revision","lease","lease_epoch","generation"))]
            if (not queries or exact_pointer(steps[role]["result"],"/records/0/id")!=expected["object"]):
                _fail("actual native Motion object consumption lost its independently enrolled signed source")
    construction=exact_pointer(solved,CONSTRUCTION)
    definitions=construction["mechanicalResult"]["definitions"]
    checks=construction["motionVerification"]["sources"]
    if not definitions or len(checks)!=2:
        _fail("ordinary spatial production must retain every actual physical source application")
    cursor=Fraction(0)
    for definition in definitions:
        end=rational(definition["clock"]["end"])
        if rational(definition["clock"]["start"])!=cursor or end<=cursor or definition["clock"]["units"]!="s":
            _fail("coactive mechanical source applications must span one complete ordered cycle")
        controls=definition["controlReceipts"]
        if len(controls)!=2:
            _fail("both original owned Motion files must supply actual continuous fields in each solved interval")
        for i,(role,period) in enumerate(zip(CLIPS[:2],(2,3),strict=True)):
            budget.charge(work=64)
            actual=controls[i]
            expected=sources[role]
            value=actual["result"]
            fields=value["fields"]
            if (any(actual.get(key)!=expected[key] for key in ("namespace","revision","mechanism"))
                    or value.get("state")!="native-continuous-fields" or value["source"].get("object")!=expected["object"]
                    or rational(value["clock"]["start"])!=cursor or rational(value["clock"]["end"])!=end
                    or {field["id"] for field in fields}!=set(expected["drivers"])
                    or any(rational(field["nativeDriver"]["period"])!=period for field in fields)):
                _fail("actual coupled field, source object or original 2 s / 3 s driver clock was substituted")
        cursor=end
    if cursor!=6:
        _fail("actual coactive fields must span exactly one common six-second period")
    for role,check in zip(CLIPS[:2],checks,strict=True):
        expected=sources[role]
        receipt=check["receipt"]
        if (any(receipt.get(k)!=expected[k] for k in ("namespace","revision"))
                or receipt.get("mechanism")!=expected["verificationMechanism"]
                or receipt["result"].get("complete") is not True or receipt["result"].get("localCoherent") is not True):
            _fail("actual originating K06 must independently re-read its ordinary receiver's exact closed cycle")
    result=exact_pointer(solved,"/result")
    if (not isinstance(result.get("artifacts"),list) or len(result["artifacts"])<3
            or construction.get("exportFormat")!="apng"):
        _fail("one actual retained solved raster must produce the three exact conventional artifacts")
    bindings=construction.get("additionalConventionalEncodings")
    extras=[{"format":FORMAT[key],"mime":records[key]["mediaType"],"sha256":records[key]["sha256"]} for key in ("ugoira","video")]
    if (not isinstance(bindings,list) or len(bindings)!=len(extras)
            or any(any(row.get(k)!=expected[k] for k in expected) for row,expected in zip(bindings,extras,strict=True))
            or any((artifact.get("sha256"),artifact.get("mime"))!=(records[key]["sha256"],records[key]["mediaType"])
                   for key,artifact in zip(FORMAT,result["artifacts"][:3],strict=True))):
        _fail("independently reopened three media artifacts did not originate from this exact ordinary solve")
    style=sources["art-style"]
    if any(any(row.get(k)!=style[k] for k in ("namespace","revision","mechanism"))
           for row in construction["nativeStyleObservations"]):
        _fail("actual sampled highlight must be computed by the exact signed K04 operation")
    return {"actualNativeSignedScope":scope,"actualSignedOperation":enrolled["operation"],
            "actualSingleSolveMediaCount":len(FORMAT),**observe_projected_style(construction,calibration,paint,budget)}
