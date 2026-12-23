"""Normal signed D24 E01 creation/edit to E04 planar-motion qualification."""
from copy import deepcopy
from dataclasses import replace
from hashlib import sha256
import math

from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
from .conformance import NativeIndependentInstrument, rational
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer, resolve_observed
from .wp04_instrument_enrollment import _binding_evaluator
from .wp04_d24_registered_paint import d24_registered_paint_reference
from .wp04_d24_temporal_witness import temporal_reference, observe_temporal_reference, validate_visibility_cycle_mask

SCHEMA="asterion.wp04.d24-signed-native-qualification/1"
OUTPUT="wp04-worked-observation"
ROOT="/conventional/"+OUTPUT
PINS=("namespace","revision","signedManifestChunk","closureDigest")
SOURCES={"original","hair","ribbon","character","theme","art-style","artwork","animation","conformance"}
ATTACH_AT={"edit":("artwork-original",),
           "animate":("animation-original","animation-hair","animation-ribbon")}
E01=("new-flat","unclipped-flat","edit")
E04=("animate","ugoira")
OUTPUTS={"original-plate":"plate","editable-mask":"mask","semantic-mark-mask":"mark","motion-mask":"motion-mask",
         "new-flat":"new-flat","unclipped-flat":"unclipped-flat","edited-plate":"edit","apng":"animate","ugoira":"ugoira"}
WORKED={"native_flat_creation":"original_flat_art","local_edit":"direct_flat_edit",
        "exact_protected_pixels":"protected_pixels","two_native_motion_calls":"multi_motion",
        "region_occlusion":"multi_motion","inferred_disocclusion":"new_disocclusion",
        "decoded_apng_ugoira":"apng_ugoira","no_3d_dependency":"no_compulsory_3d"}
# Whole G14 nongeometric-form populations remain a separately allocated
# artistic competence stratum; a successful worked plate cannot replace it.
OBSERVABLES=("original_flat_art","direct_flat_edit","multi_motion","actual_masks","protected_pixels",
             "new_disocclusion","png","apng_ugoira","exact_timing","no_compulsory_3d")
METRICS={key:"G14/D24/"+key for key in OBSERVABLES}
CONSTRUCTION="/result/objects/1/payload"


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D24 ordinary signed qualification: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _scope(role):
    return {key:_ref("d24-"+role,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}


def _scope_subset(value,expected):
    return isinstance(value,dict) and all(value.get(key)==entry for key,entry in expected.items())


def _producer(role, name, product, request, tasks):
    if name in tasks:
        if request.get("method")!="nativeTask" or request.get("operation")!="submit":
            _fail("ordinary long output must submit its authentic owned durable operation")
        spec=request.get("spec",{})
        entry=spec.get("entry",{})
        if (spec.get("continuation_protocol")!="asterion.continuation/1" or not spec.get("id")
                or not _scope_subset(entry,{"namespace":role["namespace"],"revision":role["revision"],**product})):
            _fail("native durable declaration does not match the actual ordinary same-revision export")
        return spec["request"]
    if request.get("method")!="nativeInvoke" or request.get("operation")!=product["operation"]:
        _fail("actual E01 operation is not the separately enrolled ordinary signed method")
    return request["inputs"]


def validate_d24_native(native,stages):
    required={"sources","attachments","products","tasks","acceptedObject","acceptedSha256","originalMedia"}
    if (not isinstance(native,dict) or set(native)!=required or not isinstance(native["sources"],dict) or set(native["sources"])!=SOURCES
            or set(native["products"])!={*E01,*E04} or set(native["tasks"])!=set(E04)
            or set(native["attachments"])!=set(sum(ATTACH_AT.values(),()))):
        _fail("actual original, K01, K03, K04, E01, two K06, independent conformance and both durable E04 admissions are required")
    sources=native["sources"]
    for role,record in sources.items():
        fields=set(PINS)
        if role in ("hair","ribbon"):
            fields|={"object","operation","mechanism","verifyOperation","verifyMechanism"}
        if role in ("character","art-style","theme"):
            fields|={"object"} if role=="character" else {"operation","mechanism"}
        if (not isinstance(record,dict) or set(record)!=fields or any(not isinstance(value,str) or not value for value in record.values())
                or not all(_sha(record[key]) for key in PINS[1:]) or role in {"hair","ribbon","character"} and
                not record["object"].startswith(record["namespace"]+":")):
            _fail("one participating file lacks its exact independent signed source")
    if any(len({s[key] for s in sources.values()})!=len(sources) for key in ("namespace","revision")):
        _fail("the noncanonical original, all Knowledge and receiving files have independent owner namespaces")
    for slot,attachment in native["attachments"].items():
        receiver,role=slot.split("-",1)
        pin=sources[role]
        if (not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"}
                or attachment["method"]!="clipAttach" or any(attachment.get(key)!=pin[key] for key in PINS[:2])
                or attachment["manifestChunk"]!=pin["signedManifestChunk"] or not isinstance(attachment["policy"],dict)
                or not isinstance(attachment["policy"].get("activeLease"),str) or not attachment["policy"]["activeLease"]
                or receiver not in ("artwork","animation")):
            _fail("an owner grant cannot substitute another exact signed clip")
        if role in {"hair","ribbon"} and any(not _binding_evaluator(attachment,pin[key],sources["conformance"])
                for key in ("operation","verifyOperation")):
            _fail("both Motion sampling and phase verification must pin the separately signed conformance file")
    if (not isinstance(native["acceptedObject"],str) or not native["acceptedObject"].startswith(sources["original"]["namespace"]+":")
            or not _sha(native["acceptedSha256"])
            or set(native["originalMedia"])!={"original-plate","editable-mask","semantic-mark-mask","motion-mask"}
            or any(not isinstance(v,dict) or set(v)!={"witnessObject","resource","sha256"} or not _sha(v["sha256"])
                   or any(not isinstance(v[k],str) or not v[k].startswith(sources["original"]["namespace"]+":")
                          for k in ("witnessObject","resource")) for v in native["originalMedia"].values())
            or len({v["sha256"] for v in native["originalMedia"].values()}|{native["acceptedSha256"]})!=5):
        _fail("four distinct signed raw plates/masks and the actual accepted edit are required")
    if not isinstance(stages,dict) or set(stages)!={*OUTPUTS.values(),"accepted","hair","ribbon","character-feature","theme-construction","style-construction"}:
        _fail("freeze all exact source, creation, localized edit and temporal steps")
    controller_fields={"run","state","receipt","artifactInfo","readArtifact","maximumActivations"}
    for controller in native["tasks"].values():
        if (not isinstance(controller,dict) or set(controller)!=controller_fields
                or type(controller["maximumActivations"]) is not int or controller["maximumActivations"]<=0
                or any(not isinstance(value,str) or not value for key,value in controller.items() if key!="maximumActivations")):
            _fail("ordinary dynamic task execution needs exact independent bounded host controls")
    if any(not isinstance(rows,list) or len(rows)!=1 or not isinstance(rows[0],dict) or
           set(rows[0])!={"request"} or not isinstance(rows[0]["request"],dict) for rows in stages.values()):
        _fail("each enrolled source or production step must have one exact actual dispatch")
    requests={name:rows[0]["request"] for name,rows in stages.items()}
    for output,source in native["originalMedia"].items():
        if not _scope_subset(requests[OUTPUTS[output]],{"method":"nativeQuery","operation":"get","kind":"objects","id":source["witnessObject"]}):
            _fail("original artifact and separate measured masks must first reopen their signed references")
    for stage,source in (("character-feature","character"),("hair","hair"),("ribbon","ribbon")):
        if not _scope_subset(requests[stage],{"method":"nativeQuery","operation":"get","kind":"objects","id":sources[source]["object"]}):
            _fail("signed actual Character or Motion owner object was not selected")
    if not _scope_subset(requests["theme-construction"],{"method":"nativeInvoke","operation":sources["theme"]["operation"]}):
        _fail("the real native Theme relation operator must produce its actual construction")
    if not _scope_subset(requests["style-construction"],{"method":"nativeInvoke","operation":sources["art-style"]["operation"]}):
        _fail("real K04 planar drawing must execute its signed owned operator before conditioning E01")
    products=native["products"]
    for stage,product in products.items():
        prefix="produce/planar-animation-task/" if stage in E04 else "produce/"
        if (not isinstance(product,dict) or set(product)!={"operation","mechanism"}
                or not isinstance(product["mechanism"],str) or not product["mechanism"]
                or not isinstance(product["operation"],str) or not product["operation"].startswith(prefix)):
            _fail("specific installed ordinary image and planar task production exports are required")
    create=_producer(sources["artwork"],"new-flat",products["new-flat"],requests["new-flat"],native["tasks"])
    if (products["new-flat"]["operation"].count("/")!=1 or create.get("nativeInputs",{}).get("source")
            or any(create.get(k) is not None for k in ("nativeCharacterMark","nativeDrawing","styleSource"))
            or not isinstance(create.get("nativeConstruction"),dict)
            or set(create["nativeConstruction"])!={"character","theme","style"}
            or any(not _scope_subset(create["nativeConstruction"][key],{"observedStep":step})
                   for key,step in (("character","character-feature"),("theme","theme-construction"),("style","style-construction")))):
        _fail("normal E01 image-native learned composition must directly consume the three actual typed planar operands without camera or geometry")
    unclip=_producer(sources["artwork"],"unclipped-flat",products["unclipped-flat"],requests["unclipped-flat"],native["tasks"])
    if (products["unclipped-flat"]["operation"].count("/")!=1 or unclip.get("nativeInputs",{}).get("source")
            or any(unclip.get(key) is not None for key in
            ("nativeDrawing","nativeConstruction","nativeCharacterMark","styleSource"))):
        _fail("unclipped ordinary E01 creation must originate new 2D paint without a supplied original")
    edit=_producer(sources["artwork"],"edit",products["edit"],requests["edit"],native["tasks"])
    if (products["edit"]["operation"].count("/")!=1 or not isinstance(edit.get("nativeProtection"),dict)
            or edit["nativeProtection"].get("observedStep")!="mask"
            or not isinstance(edit.get("nativeInputs",{}).get("source"),list) or len(edit["nativeInputs"]["source"])!=1
            or not _scope_subset(edit["nativeInputs"]["source"][0],_scope("artwork-original"))
            or edit["nativeInputs"]["source"][0].get("object",{}).get("observedStep")!="plate"):
        _fail("normal E01 edit must read its exact original and independent mask authority, not precomputed edited bytes")
    accepted=requests["accepted"]
    if (accepted.get("method")!="nativeQuery" or accepted.get("operation")!="resourceInfo"
            or accepted.get("id")!=native["acceptedObject"] or accepted.get("expectedSha256")!=native["acceptedSha256"]
            or accepted.get("edited")!=_ref("edit","/result/artifacts/0")):
        _fail("accepted signed original must bind to actual E01 output first")
    paired=[]
    for stage,fmt in zip(E04,("apng","ugoira"),strict=True):
        p=_producer(sources["animation"],stage,products[stage],requests[stage],native["tasks"])
        if (rational(p.get("duration"))!=6 or p.get("frameCount")!=120 or p.get("outputFormat")!=fmt
                or p.get("nativeArtwork") is not None or p.get("nativeAnimationCorrection") is not None
                or p.get("nativeProtection",{}).get("observedStep")!="motion-mask"
                or p.get("nativeInputs",{}).get("source")!=[{**_scope("animation-original"),"object":_ref("accepted","/object")}]
                or p.get("playback")!=("repeat" if fmt=="apng" else "auto")
                or not isinstance(p.get("motionSources"),list) or len(p["motionSources"])!=2):
            _fail("actual ordinary E04 tasks need one accepted original, the exact 20 fps clock, source protection and both native Motion files")
        for actual,clip in zip(p["motionSources"],("hair","ribbon"),strict=True):
            source=sources[clip]
            if (not _scope_subset(actual,{**_scope("animation-"+clip),"operation":source["operation"],"object":_ref(clip,"/records/0/id")})
                    or not _scope_subset(actual.get("verification"),{**_scope("animation-"+clip),"operation":source["verifyOperation"]})):
                _fail("two real compatible K06 sample/verification grants are required throughout both native codecs")
        paired.append({k:v for k,v in p.items() if k not in {"outputFormat","playback"}})
    if paired[0]!=paired[1] or products["animate"]!=products["ugoira"] or requests["animate"]["spec"]["id"]==requests["ugoira"]["spec"]["id"]:
        _fail("lossless format comparisons must use the same enrolled actual input, seed and producing mechanism on distinct journal tasks")
    return native


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def compile_d24_qualification(*,native,stages,exports,readers,truth,equation_tolerances,owner_policy,max_input_bytes):
    from .checkpoint19_wp04_scenarios import bind_worked_request
    validate_d24_native(native,stages)
    if (not isinstance(truth,dict) or not {"wp04FlatMotionProbes","wp04FlatMotionExecution"}<=set(truth)
            or {"wp04D24Enrollment","wp04D24Admission","worked"}&set(truth) or d24_registered_paint_reference(truth) is None):
        _fail("require independently frozen original and acquired paint evidence; do not infer missing views")
    if (not isinstance(readers,dict) or set(readers)!=set(OUTPUTS) or any(
            readers[key].get("retainFrames")!="d24-protected-and-sampled/1" for key in ("apng","ugoira"))):
        _fail("the real paired media readers must retain only bounded calibrated protected and sampled outputs")
    temporal=temporal_reference(truth)
    if temporal is not None:
        capture=temporal["capture"]
        capture_source=native["sources"]["original"]["namespace"]
        if (not capture["resource"].startswith(capture_source+":")
                or capture["resource"]==native["acceptedObject"]
                or capture["sha256"] in {native["acceptedSha256"],d24_registered_paint_reference(truth)["heldOutOriginal"]["sha256"]}
                or any(capture[field]==row[field] for row in native["originalMedia"].values() for field in ("resource","sha256"))
                or any(stages[step][0]["request"]["spec"]["request"].get("temporalFlowWitness")!=temporal["id"] for step in E04)):
            _fail("both ordinary native multi-clip exports must select the same distinct independently held-out original recording")
    ribbon=truth.get("wp04D24LocalEditSupport")
    request=bind_worked_request("D24",stages=stages,exports=exports,readers=readers,d24_native=native,d24_local_edit=ribbon)
    request["wp04Qualification"]=SCHEMA
    path="/actualD24SignedNative"
    native_scope={role:{k:v[k] for k in PINS} for role,v in native["sources"].items()}
    admission={"nativeScope":native_scope,"originalMedia":{role:row["sha256"] for role,row in native["originalMedia"].items()},
               "accepted":native["acceptedSha256"],"drivers":[native["sources"][role]["operation"] for role in ("hair","ribbon")]}
    checks={
        "original_flat_art":[_assert(path+"/distinctDecodedOriginalCompositions","equal",literal=2),
                             _assert(path+"/actualNativeScope","equal",truth="/nativeScope"),
                             _assert(path+"/actualK01K03K04Operands","equal",literal=3)],
        "direct_flat_edit":[_assert(path+"/actualAcceptedPlateSha256","equal",truth="/accepted")],
        "multi_motion":[_assert(path+"/actualMotionOperations","equal",truth="/drivers"),
                         _assert(path+"/actualSampledMotionReceipts","equal",literal=4)],
        "actual_masks":[_assert(path+"/actualOriginalRaws","equal",truth="/originalMedia")],
        "protected_pixels":[_assert("/localEdit/changedProtectedPixels","equal",literal=0),
                            _assert("/protected_pixel_rgba","equal",literal=[28,44,72,255])],
        "new_disocclusion":[_assert(path+"/actualRegisteredInferredPaintSamples","greater-or-equal",literal=1),
                            _assert(path+"/actualUnobservedOrProtectedControlSamples","greater-or-equal",literal=2)],
        "png":[_assert(path+"/actualIndependentPNGs","equal",literal=7)],
        "apng_ugoira":[_assert("/decodedApngUgoiraFullPixelSha256Match","equal",literal=True),
                       _assert(path+"/actualDecodedMotionArtifacts","equal",literal=2)],
        "exact_timing":[_assert("/period_frame_count","equal",literal=[6,120])],
        "no_compulsory_3d":[_assert("/actualSampledMotionProbes/actualNativeDependencyScope/enrolledOrRequired3DSpecialist","equal",literal=False),
                            _assert("/actualSampledMotionProbes/actualNativeDependencyScope/actualHostFiles","equal",literal=len(SOURCES))]}
    if ribbon is not None:
        local=path+"/independentRibbonSupport"
        admission["ribbonCoreSha256"]=ribbon["sha256"]
        admission["ribbonMaximumSquaredBandRadius"]=ribbon["maximumBandRadiusPixels"]**2
        admission["ribbonMinimumChangedCorePixels"]=ribbon["minimumChangedCorePixels"]
        admission["independentMarkContrastCount"]=len(ribbon["markContrastProbes"])
        checks["actual_masks"].extend([
            _assert(local+"/actualCoreMaskSha256","equal",truth="/ribbonCoreSha256"),
            _assert(local+"/actualBandPixels","greater-or-equal",literal=1),
            _assert(local+"/actualMaximumSquaredBandRadius","less-or-equal",truth="/ribbonMaximumSquaredBandRadius")])
        checks["direct_flat_edit"].extend([
            _assert(local+"/actualChangedCorePixels","greater-or-equal",truth="/ribbonMinimumChangedCorePixels"),
            _assert(local+"/actualChangedAlphaPixels","equal",literal=0)])
        checks["protected_pixels"].append(_assert(local+"/actualPreservedMarkContrastSamples","equal",truth="/independentMarkContrastCount"))
    if temporal is not None:
        admission["temporalCaptureSha256"]=temporal["capture"]["sha256"]
        admission["temporalWitnessId"]=temporal["id"]
        admission["temporalTransitionCount"]=len(temporal["features"])
        checks["multi_motion"].extend([
            _assert(path+"/independentOriginalTemporalMotion/captureSha256","equal",truth="/temporalCaptureSha256"),
            _assert(path+"/independentOriginalTemporalMotion/witnessId","equal",truth="/temporalWitnessId"),
            _assert(path+"/independentOriginalTemporalMotion/actualTransitionCount","equal",truth="/temporalTransitionCount"),
            _assert(path+"/independentOriginalTemporalMotion/verifiedCrossWindowTransitionCount","greater-or-equal",literal=1)])
        if temporal.get("reappearingPaint"):
            admission["independentPaintReappearanceCount"]=len(temporal["reappearingPaint"])
            checks["new_disocclusion"].extend([
                _assert(path+"/independentOriginalTemporalMotion/captureSha256","equal",truth="/temporalCaptureSha256"),
                _assert(path+"/independentOriginalTemporalMotion/actualIndependentPaintProbeCount","equal",
                    truth="/independentPaintReappearanceCount"),
                _assert(path+"/independentOriginalTemporalMotion/unobservedAppearanceWasNotPromoted","equal",literal=True)])
        if temporal.get("paintVisibilityCycles"):
            admission["controlledVisibilityCycleIds"]=sorted(row["reappearanceId"] for row in temporal["paintVisibilityCycles"])
            checks["new_disocclusion"].extend([
                _assert(path+"/independentOriginalTemporalMotion/verifiedVisibilityCycleIds","exact-set",truth="/controlledVisibilityCycleIds"),
                _assert(path+"/independentOriginalTemporalMotion/verifiedVisibilityCyclesAcrossWindows","greater-or-equal",literal=1)])
            checks["protected_pixels"].append(_assert(
                path+"/independentOriginalTemporalMotion/verifiedProtectedVisibilityControlIds","exact-set",
                truth="/controlledVisibilityCycleIds"))
    instruments=[]
    for name in OBSERVABLES:
        descriptor={"operation":"evaluation.measure/"+METRICS[name],"export_policy":deepcopy(owner_policy),
            "max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":METRICS[name],"measure":"assertions","kind":"exact",
                "actual":ROOT,"truth":"/wp04D24Admission","maximumElements":4096,"maximumChecks":len(checks[name]),
                "maximumLoss":0,"checks":checks[name],"observationScope":"Actual D24 native signed production, independent exact raw media and planar motion scope"}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    equations=compile_worked_fixture("D24",selectors={name:ROOT+"/"+name for name in numerical_references("D24")},
        tolerances=equation_tolerances,export_policy=owner_policy,max_input_bytes=max_input_bytes,maximum_elements=4096,maximum_checks=64)
    selected={**deepcopy(native),"creationOperands":deepcopy(stages["new-flat"][0]["request"]["inputs"]["nativeConstruction"]),
              "rawSelectors":{key:exports[key]["pointer"] for key in native["originalMedia"]}}
    return {"schema":SCHEMA,"independent_measurements":[*instruments,*equations["independent_measurements"]],"request":request,
            "truth":{**deepcopy(truth),**equations["protectedTruth"],"wp04D24Admission":admission,"wp04D24Enrollment":selected}}


def _clip_receipt(native,name,source_role,consumer):
    attached=native["steps"]["d24-"+name]
    actual=attached["result"]
    source=native["files"][source_role]
    receiver=native["files"][consumer]
    if (attached["observation"].get("operation")!="clipAttach" or actual.get("attached") is not True
            or actual.get("receiverUnchanged") is not True
            or not _scope_subset(actual,{key:source[key] for key in PINS[:2]})
            or actual.get("recipient")!={key:receiver[key] for key in PINS[:2]}):
        _fail("real native clipped operation is outside independently frozen owner and receiver")
    return {key:actual[key] for key in ("namespace","revision","lease","lease_epoch","generation")}


def _actual_dependencies(envelope,scope,operation=None,object_id=None):
    rows=envelope.get("dependencies")
    return [row for row in rows if isinstance(row,dict) and _scope_subset(row,scope)
            and (operation is None or row.get("operation")==operation)
            and (object_id is None or row.get("object")==object_id)] if isinstance(rows,list) else []


def _measure_motion(motion,truth,budget):
    artwork=motion["artwork"]
    frames=motion["solved"]["frames"]
    probes=truth["wp04FlatMotionProbes"]
    execution=truth["wp04FlatMotionExecution"]
    samples=[]
    rates=[]
    for role in ("hair","ribbon"):
        budget.charge(work=64)
        scope=execution["roles"][role]
        rows=[row for row in artwork["regions"] if row["id"]==scope["region"]]
        if len(rows)!=1:
            _fail("independent numerical observer lost its exact source region")
        original=rows[0]
        anchor=original["pointOffset"]+scope["anchorPoint"]
        tip=original["pointOffset"]+scope["tipPoint"]
        axis=probes[role]["axis"]
        projection=lambda vector:math.fsum(a*b for a,b in zip(axis,vector,strict=True))
        if role=="hair":
            for index in (tip,anchor):
                samples.append(projection([x-y for x,y in zip(frames[10]["points"][index],frames[0]["points"][index],strict=True)]))
        opening=projection(frames[0]["velocity"][2*tip:2*tip+2])
        closing=projection(frames[-1]["velocity"][2*tip:2*tip+2])
        if abs(opening-closing)>execution["velocityTolerance"]:
            _fail("independently observed exact ordinary closing derivative does not match opening")
        rates.append(opening)
    return samples,rates


def _observe_original_temporal_task(construction,terminal,source_lease,reference,budget):
    observed=construction.get("independentOriginalTemporalMotion")
    capture=reference["capture"]
    if (not isinstance(observed,dict) or observed.get("id")!=reference["id"]
            or observed.get("sourceEvidenceKind")!="raw-pixels-reobserved"
            or observed.get("conditioningSha256")!=construction["animationSourceState"]["sourceSha256"]
            or not _actual_dependencies(terminal,source_lease,object_id=capture["resource"])):
        _fail("the ordinary native multi-clip task omitted actual leased original-stream verification")
    original=observed["original"]
    readback=observed.get("originalCaptureReadback") or {}
    actual=readback.get("observation") or {}
    original_counts=actual.get("actualSourceEndpointObservation") or {}
    source_pin=readback.get("sourcePin") or {}
    expected_pin={"namespace":source_lease["namespace"],"revision":source_lease["revision"],
        "object":capture["resource"],"sha256":capture["sha256"]}
    if (source_pin!=expected_pin or original.get("resource")!=capture["resource"] or original.get("mediaSha256")!=capture["sha256"]
            or readback.get("independentEvidenceRoot")!=original.get("evidenceRoot")
            or actual.get("witnessId")!=reference["id"] or actual.get("sourceSha256")!=capture["sha256"]
            or actual.get("sourceEndpointAuthorityCreated") is not False or actual.get("hiddenTrajectoryProved") is not False
            or actual.get("completeOriginalPacketClockVerified") is not True or actual.get("frameCount")!=120
            or rational(actual["frameDelay"])!=rational([1,20])
            or original_counts.get("observedTransitions")!=observed.get("observedTransitions")):
        _fail("the native task's actual original lease, source pixels, complete clock or result pin differ")
    paint=reference.get("reappearingPaint",())
    if paint:
        release=observed.get("reappearingPaint") or {}
        captured=actual.get("reappearingPaint")
        verified=release.get("actualVerifiedReappearances")
        expected_capture=[{k:item[k] for k in ("id","hiddenFrame","frame","originalPixel")} for item in paint]
        expected_exposed=[{k:item[k] for k in ("id","frame","pixelIndex","region","originalOccluder")} for item in paint]
        # Match only authoritatively retained scope and geometric reveal
        # identities. Neither native pigment values nor producer residuals
        # enter the separately decoded playback comparison.
        if (release.get("independentOriginalSha256")!=capture["sha256"]
                or release.get("unseenMaterialRecovered") is not False or release.get("canonicalAuthorityCreated") is not False
                or not isinstance(captured,list) or not isinstance(verified,list)
                or len(captured)!=len(expected_capture) or len(verified)!=len(expected_exposed)
                or any(not _scope_subset(actual_row,wanted) or actual_row.get("unseenMaterialRecovered") is not False
                    for actual_row,wanted in zip(captured,expected_capture,strict=True))
                or any(not _scope_subset(actual_row,wanted) or actual_row.get("unseenMaterialRecovered") is not False
                    or actual_row.get("canonicalAuthorityCreated") is not False
                    for actual_row,wanted in zip(verified,expected_exposed,strict=True))):
            _fail("actual original and inferred-material geometry must match the independently frozen ordinary reappearance scope")
    windows=construction["nativeWindows"]
    if not isinstance(windows,list) or not 2<=len(windows)<=120 or len(windows)!=observed.get("observedWindows"):
        _fail("an original temporal fixture needs actual separately sealed native windows")
    expected={(row["nativeRole"],row["fromFrame"],row["toFrame"]) for row in reference["features"]}
    checked=set();cross=set()
    end=0
    for window in windows:
        budget.charge(work=16)
        if (window["firstFrame"]!=end or type(window["frameCount"]) is not int
                or not 1<=window["frameCount"]<=120-end):
            _fail("sealed E04 windows do not exactly cover the actual committed playback clock")
        live=window.get("committedLocalFeatureObservation") or {}
        flow=live.get("heldOutTemporalFlow") or {}
        if (flow.get("id")!=reference["id"] or flow.get("original")!=original
                or flow.get("expectedTransitions")!=flow.get("observedTransitions")):
            _fail("every sealed native window must carry its actual original temporal comparison subset")
        for feature in live.get("features",()):
            for a,z in (feature.get("originalTemporalFlow") or {}).get("actualObservedFrameIntervals",()):
                budget.charge(work=4)
                key=(feature.get("role"),a,z)
                if key in expected:
                    if key in checked or not 0<=a<z or not end<=z<end+window["frameCount"]:
                        _fail("an observed native marker transition escaped its actual committed new-pixel window")
                    checked.add(key)
                    if a<end:
                        cross.add(key)
        end+=window["frameCount"]
    if end!=120 or checked!=expected or not cross:
        _fail("both real native marker tracks and at least one across-window transition must be checked in full")
    return cross


def observe_d24_enrollment(native,records,observed,enrolled,truth,budget):
    from .checkpoint19_wp04_scenarios import _frames,_mask
    from .conformance import reserved
    sources=enrolled["sources"]
    steps=native["steps"]
    scope={}
    for role,expected in sources.items():
        budget.charge(work=64)
        row=native["receiversBefore"][role]
        pin=scope[role]={key:row[key] for key in PINS}
        if (not _scope_subset(expected,pin) or row.get("authority")!="authorized-for-observation"
                or row.get("materialized") is not True):
            _fail("working source and both ordinary producers must match exact independently observed signed pin")
    grants=native["executionScope"]["hostGrants"]
    def authority(rows):
        return [(p["namespace"],p["revision"]) for p in rows]
    motion_mounts={(sources[role]["namespace"],sources[role]["revision"])
                   for role in ("original","hair","ribbon","conformance")}
    opened=authority(grants["animation"]["openingDependencies"])
    original=(sources["original"]["namespace"],sources["original"]["revision"])
    evaluator=(sources["conformance"]["namespace"],sources["conformance"]["revision"])
    if (len(opened)!=len(motion_mounts) or set(opened)!=motion_mounts
            or authority(grants["artwork"]["openingDependencies"])!=[original]
            or grants["conformance"]["openingDependencies"] or grants["conformance"]["taskFileGrants"]
            or not grants["animation"]["taskFileGrants"]
            or any(authority(rows).count(evaluator)!=1 for rows in grants["animation"]["taskFileGrants"].values())):
        _fail("draft E01 must remain separate from the exact read-only conformance mounted by both E04 runtimes")
    originals={key:records[key]["sha256"] for key in enrolled["originalMedia"]}
    if any(originals[key]!=entry["sha256"] for key,entry in enrolled["originalMedia"].items()):
        _fail("an independently decoded original/mask does not match its enrolled raw bytes")
    for key,entry in enrolled["originalMedia"].items():
        resource=exact_pointer(steps[OUTPUTS[key]]["result"],enrolled["rawSelectors"][key])
        if (any(records[key][k]!=sources["original"][k] for k in PINS[:2])
                or not isinstance(resource,dict) or resource.get("resource")!=entry["resource"]):
            _fail("actual original raw artifact could not be tied to its exact signed package and resource")
    for name in E01:
        value=steps[name]["result"]
        if not _scope_subset(value,{key:sources["artwork"][key] for key in PINS[:2]}|
                             {"mechanism":enrolled["products"][name]["mechanism"]}):
            _fail("each actual image artifact needs its exact signed E01 operation receipt")
    inputs=steps["theme-construction"]["result"]
    if not _scope_subset(inputs,{key:sources["theme"][key] for key in ("namespace","revision","mechanism")}):
        _fail("native K03 construction was substituted before consumption")
    character=steps["character-feature"]["result"]
    if exact_pointer(character,"/records/0/id")!=sources["character"]["object"]:
        _fail("independently enrolled K01 feature was not actually reopened")
    creation=steps["new-flat"]["result"]
    model=exact_pointer(creation,CONSTRUCTION)
    styled=steps["style-construction"]["result"]
    style=sources["art-style"]
    retained=model.get("nativeConstruction",{}).get("nativeConstruction")
    expected=resolve_observed(enrolled["creationOperands"],steps,budget)
    if (not _scope_subset(styled,{key:style[key] for key in ("namespace","revision","mechanism")})
            or not isinstance(retained,dict) or retained!=expected or not all(retained.values())
            or exact_pointer(creation,"/result/objects/0/payload/native2D") is not True):
        _fail("actual 2D E01 construction must consume both real typed K01/K03 projections and genuine signed K04 output")
    planar=retained["style"]
    if (not isinstance(planar,dict) or planar.get("camera") is not None or planar.get("parts") or planar.get("meshes")
            or not any(planar.get(key) for key in ("paths","regions","layers")) or not planar.get("styleConstruction")):
        _fail("signed K04 must actually construct editable non-projected native 2D artistic form")
    unclip=steps["unclipped-flat"]["result"]
    base=exact_pointer(unclip,CONSTRUCTION)
    if base.get("source") is not None or base.get("styleInvocation") is not None:
        _fail("standalone E01 unexpectedly depended on a selected plate or foreign Style")
    hashes=set()
    original_frame=_frames(records,"original-plate")[0]
    for name in ("new-flat","unclipped-flat","original-plate","edited-plate"):
        row=_frames(records,name)[0]
        budget.charge(work=len(row["rgba"]))
        hashes.add((row["width"],row["height"],sha256(row["rgba"]).hexdigest()))
    if len(hashes)!=4:
        _fail("both original novel 2D results and the scoped edit must be genuinely distinct decoded paint, not alternate encodings")
    edit=steps["edit"]["result"]
    source=exact_pointer(edit,CONSTRUCTION+"/source")
    pin=enrolled["originalMedia"]["original-plate"]
    if (source.get("sourceSha256")!=pin["sha256"]
            or not _actual_dependencies(edit,_clip_receipt(native,"artwork-original","original","artwork"),object_id=pin["resource"])):
        _fail("exact ordinary E01 edit did not decode its actual leased original")
    # Ensure the actual protected domain that E01 received is the exact
    # complement of the independently reopened mask, not a compatible mask
    # whose extra unobserved rights happen not to be exercised this time.
    width,height=original_frame["width"],original_frame["height"]
    with reserved(budget,width*height):
        editable=_mask(_frames(records,"editable-mask")[0],(width,height),budget)
        applied=source["locality"]["explicitProtection"]
        budget.charge(work=len(editable))
        if not isinstance(applied,list) or len(applied)!=len(editable) or any(
                type(actual) is not bool or actual==bool(allowed) for actual,allowed in zip(applied,editable,strict=True)):
            _fail("actual producer did not use the exact independent authorized edit/transition mask")
    accepted=steps["accepted"]["result"]
    if (steps["accepted"]["observation"].get("operation")!="independent_d24_e01_edited_plate_readback"
            or accepted.get("sha256")!=enrolled["acceptedSha256"] or accepted["sha256"]!=records["edited-plate"]["sha256"]
            or accepted.get("object")!=enrolled["acceptedObject"]):
        _fail("actual E01 PNG must match the independently reopened signed input to both E04 tasks")
    receipt_count=0
    trajectories=[]
    temporal=temporal_reference(truth)
    temporal_crossings=[]
    with reserved(budget,width*height):
        allowed_motion=_mask(_frames(records,"motion-mask")[0],(width,height),budget)
        if temporal is not None:
            validate_visibility_cycle_mask(temporal,allowed_motion)
        for name in E04:
            basis=exact_pointer(steps[name]["result"],CONSTRUCTION+"/animationSourceState/basisEditable")
            budget.charge(work=len(allowed_motion))
            if (not isinstance(basis,list) or len(basis)!=len(allowed_motion) or
                    any(type(value) is not bool or value and not allowed for value,allowed in zip(basis,allowed_motion,strict=True))):
                _fail("actual E04 ordinary source permissions must stay within the independently reopened native motion mask")
    for name in E04:
        envelope=steps[name]["result"]
        terminal=envelope.get("terminalNativeTask",{})
        expected=enrolled["products"][name]
        if (steps[name]["observation"].get("actualDurableOutput") is not True
                or not _scope_subset(terminal,expected|{k:sources["animation"][k] for k in PINS[:2]})
                or not _actual_dependencies(terminal,_clip_receipt(native,"animation-original","original","animation"),
                                             object_id=accepted["object"])):
            _fail("ordinary planar codec task must consume the actual independently reopened E01 plate")
        construction=exact_pointer(envelope,CONSTRUCTION)
        if temporal is not None:
            temporal_crossings.append(_observe_original_temporal_task(construction,terminal,
                _clip_receipt(native,"animation-original","original","animation"),temporal,budget))
        src=construction["animationSourceState"]
        if (src.get("sourceSha256")!=accepted["sha256"] or src.get("frameCount")!=120
                or not _scope_subset(src.get("originalResourcePin"),{k:accepted[k] for k in ("namespace","revision","object","sha256")})
                or exact_pointer(envelope,"/result/objects/0/payload/native2D") is not True):
            _fail("actual durable E04 source must be the same flat original and exact independently verified 20 fps frame count")
        motion=construction["motionConstruction"]
        calls=motion["sampled"]["calls"]
        verifiers=construction["motionVerification"]["sources"]
        if len(calls)!=2 or len(verifiers)!=2:
            _fail("both original signed Motion clips must sample and observe each produced animation")
        for i,role in enumerate(("hair","ribbon")):
            budget.charge(work=64)
            pin=sources[role]
            lease=_clip_receipt(native,"animation-"+role,role,"animation")
            call=calls[i]
            proof=verifiers[i]["receipt"]
            if (not _scope_subset(call["invocation"],{key:pin[key] for key in ("namespace","revision","mechanism")})
                    or call["pin"].get("object")!=pin["object"]
                    or not _actual_dependencies(terminal,lease,pin["operation"])
                    or not _scope_subset(proof,{"namespace":pin["namespace"],"revision":pin["revision"],"mechanism":pin["verifyMechanism"]})
                    or not _actual_dependencies(terminal,lease,pin["verifyOperation"])
                    or proof["result"].get("complete") is not True or proof["result"].get("localCoherent") is not True):
                _fail("ordinary K06 source invocation and its genuine native closure verifier were not observed")
            receipt_count+=1
        trajectories.append(motion["solved"])
    a,z=trajectories
    if a.get("sourceClock")!=z.get("sourceClock") or len(a["frames"])!=len(z["frames"]):
        _fail("the two resolved conventional codecs do not consume the same actual retained planar clock")
    for earlier,later in zip(a["frames"],z["frames"],strict=True):
        budget.charge(work=len(earlier["points"])*6)
        if any(earlier.get(key)!=later.get(key) for key in ("points","velocity","coordinates")):
            _fail("the two actual native codec tasks witnessed different solved material trajectories")
    shifts,rates=_measure_motion(exact_pointer(steps["animate"]["result"],CONSTRUCTION+"/motionConstruction"),truth,budget)
    paint=observed["actualSampledMotionProbes"]["actualRegisteredPaint"]["observed"]
    counts=[sum(row["status"]==status for row in paint) for status in ("registered","unsupported","protected")]
    if min(counts)<=0:
        _fail("measured paint acceptance must retain the positive inferred ray and both independent negative controls")
    temporal_value={}
    if temporal is not None:
        shared_crossings=set.intersection(*temporal_crossings)
        if not shared_crossings:
            _fail("both independent conventional exports must prove the same cross-window original Motion transitions")
        independent=observe_temporal_reference(temporal,_frames(records,"apng"),_frames(records,"ugoira"),budget,
                                               plate=_frames(records,"edited-plate")[0])
        paint=independent["independentlyObservedReappearingPaint"]
        visibility=independent.get("independentlyObservedVisibilityCycles",())
        visibility_scope={}
        if visibility:
            starts=[{window["firstFrame"] for window in exact_pointer(steps[name]["result"],CONSTRUCTION+"/nativeWindows")}
                    for name in E04]
            crossings=sum(all(any(row["hiddenFrame"]<start<=row["returnFrame"] for start in boundaries)
                              for boundaries in starts) for row in visibility)
            if not crossings:
                _fail("real disappear/return samples must span committed native windows in both actual codec tasks")
            ids=sorted(row["id"] for row in visibility)
            visibility_scope={"verifiedVisibilityCycleIds":ids,"verifiedProtectedVisibilityControlIds":ids,
                              "verifiedVisibilityCyclesAcrossWindows":crossings}
        temporal_value={"independentOriginalTemporalMotion":{
            **independent,**visibility_scope,"actualTransitionCount":len(independent["independentTransitions"]),
            "verifiedCrossWindowTransitionCount":len(shared_crossings),"actualIndependentPaintProbeCount":len(paint),
            "unobservedAppearanceWasNotPromoted":all(row["unseenMaterialRecovered"] is False
                and row["canonicalAuthorityCreated"] is False for row in (*paint,*visibility))}}
    ribbon=truth.get("wp04D24LocalEditSupport")
    local={}
    if ribbon is not None:
        from .wp04_d24_local_edit_support import observe_local_edit
        local["independentRibbonSupport"]=observe_local_edit(native,records,enrolled,ribbon,budget)
    return {"actualD24SignedNative":{**temporal_value,**local,"actualNativeScope":scope,"actualOriginalRaws":originals,"actualAcceptedPlateSha256":accepted["sha256"],
                "actualK01K03K04Operands":len((character,inputs,styled)),"distinctDecodedOriginalCompositions":len(hashes)-2,
                "actualMotionOperations":[sources[role]["operation"] for role in ("hair","ribbon")],
                "actualSampledMotionReceipts":receipt_count,"actualIndependentPNGs":sum(records[name]["mediaType"]=="image/png" for name in OUTPUTS),
                "actualDecodedMotionArtifacts":sum(name in records for name in ("apng","ugoira")),
                "actualRegisteredInferredPaintSamples":counts[0],"actualUnobservedOrProtectedControlSamples":counts[1]+counts[2]},
            "hair_tip_root_at_half_second_pixels":shifts,"hair_ribbon_endpoint_velocity_pixels_per_second":rates}


def seal_d24_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    equations=sorted("D24/"+name for name in numerical_references("D24"))
    expected=set(equations)|set(METRICS.values())
    if (compiled.get("schema")!=SCHEMA or not evidence or not all(isinstance(value,str) and value
            for value in (identity,independent_group,stratum)) or not isinstance(instruments,dict) or set(instruments)!=expected):
        _fail("actual case, protected sources and every independently signed exact instrument must enroll")
    def binding(identity):
        instance=instruments[identity]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=identity:
            _fail("an independently signed D24 measurement is unavailable")
        return {"identity":identity,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    assignments={key:binding(metric) for key,metric in METRICS.items()}
    assignments.update({metric:binding(metric) for metric in equations})
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E04",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G14",fixtures=["D24"],observables=list(OBSERVABLES),instruments=assignments,
               annexClauses=list(annex_clauses),workedObservations={"D24":WORKED},workedEquations=equations,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def has_exact_d24_native_route(request, frozen, truth):
    """Recognize the full literal trial without rejecting useful narrower D24 observations."""
    if "D24" not in frozen.get("fixtures", ()) or request.get("wp04Qualification") != SCHEMA:
        return False
    binding = request.get("wp04Scenario")
    native = binding.get("d24_native") if isinstance(binding, dict) else None
    if not isinstance(native, dict):
        _fail("complete D24 cannot substitute a legacy or partial visual recipe for signed native production")
    validate_d24_native(native,binding.get("stages"))
    enrolled=truth.get("wp04D24Enrollment")
    expected_equations={"D24/"+name for name in numerical_references("D24")}
    expected={**METRICS,**{key:key for key in expected_equations}}
    bindings=frozen["instruments"]
    expected_native={**deepcopy(native),"creationOperands":deepcopy(
        binding["stages"]["new-flat"][0]["request"]["inputs"]["nativeConstruction"]),
        "rawSelectors":{key:binding["exports"][key]["pointer"] for key in native["originalMedia"]}}
    if (frozen["gate"]!="G14" or frozen["profile"]!="E04" or frozen.get("fixtures")!=["D24"]
            or frozen.get("workedObservations")!={"D24":WORKED}
            or set(frozen.get("workedEquations",()))!=expected_equations
            or set(frozen.get("observables",()))!=set(OBSERVABLES)
            or set(bindings)!=set(expected) or enrolled!=expected_native
            or any(binding["identity"]!=expected[key] or binding["kind"]!="exact" for key,binding in bindings.items())):
        _fail("D24 exact native source, laws, independent dispositions and artifact identities differ from the frozen full trial")
    return True


def exact_d24_succeeded(row):
    measured=row.get("observations",{})
    expected=set(METRICS)|{"D24/"+name for name in numerical_references("D24")}
    return (row.get("complete") is True and row.get("finalFailure") is False
            and set(measured)==expected and all(item.get("kind")=="exact" and item.get("verdict")=="true"
                for item in measured.values()))


def d24_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="E04"
            or frozen.get("gate")!="G14" or frozen.get("fixtures")!=["D24"] or frozen.get("workedObservations")!={"D24":WORKED}
            or set(frozen.get("observables",()))!=set(OBSERVABLES)
            or any(frozen["instruments"].get(key,{}).get("identity")!=value for key,value in METRICS.items())
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        _fail("the widened reproduction must not invoke unrelated signed instruments or omit actual D24 dimensions")
    source=observed.conventional.get(OUTPUT)
    if not isinstance(source,dict) or "actualD24SignedNative" not in source:
        _fail("actual reopened signed and decoded D24 report is absent")
    context={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]},
             "truth":{key:task["truth"][key] for key in ("worked","wp04D24Admission")}}
    return context,replace(observed,native_state={"files":observed.native_state["files"],
        "receiversBefore":observed.native_state["receiversBefore"],"receiversAfter":observed.native_state["receiversAfter"]},
        receipts=[],conventional={OUTPUT:source})
