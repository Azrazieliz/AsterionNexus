"""Normal D10/G06 enrollment for the existing native validation pipeline.

Compile the exact worked recipe, populate the independent file's existing
native instrument catalog, and seal the CompleteProductPlan row only after
the resulting signed, callable instruments have been reopened. Ground-truth
captures and enrolled product files remain separate inputs; no grant or
candidate output is constructed by this module.
"""
from copy import deepcopy
import math

from .contracts import OwnedFault
from .conformance import NativeIndependentInstrument, rational
from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request, d10_spatial_scopes
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint

ROOT="/conventional/wp04-worked-observation"
SCHEMA="asterion.wp04.d10-independent-qualification/1"
_OBSERVABLES=("between_sample_contact","loop_derivatives","playback")
_WORKED={"coupled_periodic_state":"loop_derivatives","continuous_contact":"between_sample_contact",
         "surface_highlight":"playback","decoded_apng":"playback","decoded_ugoira":"playback",
         "decoded_video":"playback","exact_clock":"playback"}
_METRICS={key:"G06/D10/"+key for key in _OBSERVABLES}


def _fail(message,**details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def _metric(identity,checks,scope,owner_policy,max_input_bytes):
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(owner_policy),
                "max_input_bytes":max_input_bytes,"specification":{
                    "schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
                    "actual":ROOT,"truth":"/wp04D10Admission","maximumElements":4096,
                    "maximumChecks":len(checks),"maximumLoss":0,"checks":checks,"observationScope":scope}}
    compile_instrument(descriptor)
    return descriptor


def observe_brightness_material(native,reference,budget):
    """Actual D10 native material-role incidence and analytic endpoint state."""
    from .native_experiments import exact_pointer
    if (not isinstance(reference,dict) or set(reference)!={"scene","component","material","channel"}
            or not isinstance(reference["component"],str) or not reference["component"]
            or type(reference["material"]) is not int or reference["material"]<0
            or type(reference["channel"]) is not int or not 0<=reference["channel"]<3):
        _fail("D10 actual brightness must select the frozen native surface material and channel")
    scene=exact_pointer(native["steps"]["solve"]["result"],reference["scene"])
    if not isinstance(scene,dict) or not isinstance(scene.get("timeline"),dict):
        _fail("D10 independently measured brightness lacks its actual solved retained native scene")
    name,material,channel=(reference[k] for k in ("component","material","channel"))
    timeline=scene["timeline"]
    source=timeline.get("materialChannels")
    if (not isinstance(source,dict) or source.get("schema")!="asterion.native-material-timeline/1"
            or not isinstance(source.get("channels"),list) or rational(timeline.get("duration"))!=6
            or source.get("times")!=timeline.get("times") or not isinstance(source["times"],list)
            or len(source["times"])<2 or rational(source["times"][0])!=0 or rational(source["times"][-1])!=6):
        _fail("D10 actual native brightness disagrees with the exact six-second retained clock")
    parts=scene.get("parts",scene.get("components"))
    materials=scene.get("materials")
    if not isinstance(parts,list) or not isinstance(materials,list) or material>=len(materials):
        _fail("D10 native brightness has no actual retained part/material catalog")
    selected=None
    for part in parts:
        budget.charge(work=64)
        if isinstance(part,dict) and part.get("id")==name:
            if selected is not None:
                _fail("D10 native brightness target is an ambiguous actual surface instance")
            selected=part
    if selected is None or not isinstance(selected.get("triangles"),list) or not selected["triangles"]:
        _fail("D10 actual brightness target is not an active triangle surface")
    faces=selected.get("faceMaterials")
    if faces is None:
        supports=selected.get("material")==material
    else:
        if not isinstance(faces,list) or len(faces)!=len(selected["triangles"]):
            _fail("D10 actual brightness material incidence does not match retained triangles")
        budget.charge(work=len(faces))
        supports=material in faces
    if not supports:
        _fail("D10 actual brightness channel does not act on the frozen surface faces")
    track=None
    for candidate in source["channels"]:
        budget.charge(work=64)
        if (isinstance(candidate,dict) and candidate.get("component")==name and candidate.get("material")==material
                and candidate.get("property")=="base-color-linear-rgb"):
            if track is not None:
                _fail("D10 actual brightness on the selected native material is ambiguous")
            track=candidate
    if (track is None or track.get("interpolation")!="harmonic-periodic" or rational(track.get("period"))!=3
            or not isinstance(track.get("terms"),list) or len(track["terms"])!=1):
        _fail("D10 selected actual material does not carry the independently defined three-second brightness law")
    term=track["terms"][0]
    if not isinstance(term,dict) or term.get("order")!=1:
        _fail("D10 material brightness lacks its actual independent first-harmonic component")
    def coordinate(v):
        if (not isinstance(v,list) or len(v)!=3 or any(type(x) not in (int,float) or not math.isfinite(x) or abs(x)>1 for x in v)):
            _fail("D10 actual native brightness requires bounded linear RGB coefficients")
        return float(v[channel])
    offset,sine,cosine=coordinate(track.get("offset")),coordinate(term.get("sin")),coordinate(term.get("cos"))
    value=offset+cosine
    derivative=math.tau/3*sine
    return {"component":name,"material":material,"channel":channel,"actualBrightnessCoefficients":[offset,sine,cosine],
            "actualEndpointState":[value,derivative,value,derivative]}


def compile_d10_qualification(*,stages,exports,readers,truth,equation_tolerances,owner_policy,
                              max_input_bytes,maximum_elements=4096,maximum_checks=64,
                              d10_attachments=None,native_enrollment=None):
    """Return concrete native instruments plus the immutable candidate trial."""
    from .wp04_d10_frame_projection import MODE,OUTPUTS
    required={"wp04PaintedTrack","wp04PeriodicDynamics","wp04ContinuousModeCalibration","wp04ContinuousMaterialContact",
              "wp04DecodedPlaybackAgreement","wp04BrightnessMaterial","wp04ContinuousClearance"}
    if not isinstance(truth,dict) or not required<=set(truth) or "wp04D10Admission" in truth or "worked" in truth:
        _fail("D10 normal qualification needs independent raw playback/contact/material truth before enrollment")
    if not isinstance(readers,dict) or set(readers)!=set(OUTPUTS) or any(
            not isinstance(row,dict) or row.get("retainFrames")!=MODE or type(row.get("maximumRetainedProjectionBytes")) is not int
            or row["maximumRetainedProjectionBytes"]<=0 for row in readers.values()):
        _fail("D10 normal qualification must use actual bounded decoded readback for all formats")
    if (native_enrollment is None)!=(d10_attachments is None) or "wp04D10NativeEnrollment" in truth:
        _fail("D10 exact ordinary scope and its actual clip sequence must enroll together")
    request=bind_worked_request("D10",stages=stages,exports=exports,readers=readers,d10_attachments=d10_attachments)
    request["wp04Qualification"]=SCHEMA
    points=truth["wp04DecodedPlaybackAgreement"]
    separation,contact=d10_spatial_scopes(truth)
    roster=contact.get("policy",{}).get("pairs",[]) if isinstance(contact,dict) else []
    # The independent contact kernel supplies the frozen roster and actual
    # per-pair verified interval counts; this native instrument does not
    # accept a producer's declared count or "verified" flag.
    if not isinstance(roster,list) or not roster or any(not isinstance(x,dict) or not isinstance(x.get("identity"),str) for x in roster):
        _fail("D10 normal contact trial needs every independently studied continuous material pair")
    identities=[x["identity"] for x in roster]
    if len(set(identities))!=len(identities):
        _fail("D10 independently enrolled contact scopes must be distinct")
    exclusions=separation.get("policy",{}).get("pairs") if isinstance(separation,dict) else None
    if not isinstance(exclusions,list) or not exclusions or any(not isinstance(row,dict)
            or not isinstance(row.get("negative"),str) or not row["negative"]
            or not isinstance(row.get("positive"),str) or not row["positive"]
            or row["negative"]==row["positive"] for row in exclusions):
        _fail("D10 normal trial must independently reconcile hazards outside its persistent material contacts")
    excluded=[[r["negative"],r["positive"]] for r in exclusions]
    if len({frozenset(pair) for pair in excluded})!=len(excluded):
        _fail("D10 independent continuous obstruction roster repeats a source pair")
    schedules=points.get("comparisonTimes")
    regions=points.get("regions")
    if not isinstance(schedules,list) or not isinstance(regions,list) or len(regions)<2 or any(
            not isinstance(region,dict) for region in regions):
        _fail("D10 independently enrolled motion playback requires exact shared phases and real regions")
    times=[]
    for entry in schedules:
        phase=rational(entry)
        times.append([phase.numerator,phase.denominator])
    admitted={"times":times,"regions":[],"contacts":identities,"obstructions":excluded,
              "seamTolerance":truth["wp04PeriodicDynamics"]["maximumScaledSeam"],
              "modePositionTolerance":truth["wp04ContinuousModeCalibration"]["maximumPositionMetres"],
              "modeRateTolerance":truth["wp04ContinuousModeCalibration"]["maximumRateMetresPerSecond"]}
    contact_checks=[]
    for i,name in enumerate(identities):
        at=f"/actualNativePeriodicDynamics/actualContinuousMaterialContact/observations/{i}"
        contact_checks.extend((_assert(at+"/contact","equal",truth=f"/contacts/{i}"),
                               _assert(at+"/verifiedCells","greater-or-equal",literal=1)))
    for i,_ in enumerate(excluded):
        at=f"/actualNativePeriodicDynamics/actualContinuousClearance/pairs/{i}"
        contact_checks.extend((_assert(at+"/negative","equal",truth=f"/obstructions/{i}/0"),
                               _assert(at+"/positive","equal",truth=f"/obstructions/{i}/1"),
                               _assert(at+"/actualCellsProved","greater-or-equal",literal=1)))
    loop_root="/actualNativePeriodicDynamics"
    # Endpoint brightness and velocity alone also admit a flat .68 channel.
    # Bind the actual selected three-second material law as well as its seam.
    loop=[_assert(loop_root+"/actualCoupledMaximumScaledSeam","less-or-equal",truth="/seamTolerance"),
          _assert("/actualNativeBrightnessMaterial/actualBrightnessCoefficients","equal",literal=[.60,0.,.08])]
    for model in ("Mode","Breathing"):
        for suffix,threshold in (("PositionMetres","modePositionTolerance"),("RateMetresPerSecond","modeRateTolerance")):
            loop.append(_assert(loop_root+"/actualContinuousCalibratedDynamics/maximum"+model+suffix,
                                "less-or-equal",truth="/"+threshold))
    playback=[_assert("/actualDecodedPlaybackAgreement/actualPairedPresentationTimes","equal",truth="/times")]
    for name in OUTPUTS:
        playback.extend((_assert("/actualPlaybackClocks/"+name+"/0","equal",literal=6),
                         _assert("/actualSampledPaintedTrack/samples/"+name+"/visible","greater-or-equal",literal=2),
                         _assert("/actualSampledPaintedTrack/samples/"+name+"/occluded","greater-or-equal",literal=1)))
    for i,region in enumerate(regions):
        rect=region.get("rectangle")
        if not isinstance(rect,list) or len(rect)!=4 or any(type(v) is not int for v in rect) or rect[0]>=rect[2] or rect[1]>=rect[3]:
            _fail("D10 independent playback enrollment requires actual nonempty ROIs")
        admitted["regions"].append({"identity":region["identity"],"pixels":(rect[2]-rect[0])*(rect[3]-rect[1])*len(times),
                                    "video":region["maximumVideoPixel"]})
        at=f"/actualDecodedPlaybackAgreement/actualComparedRegions/{i}"
        gate=f"/regions/{i}"
        playback.extend((_assert(at+"/identity","equal",truth=gate+"/identity"),
                         _assert(at+"/actualLosslessRgbaComparedPixels","equal",truth=gate+"/pixels"),
                         _assert(at+"/actualMaximumVideoAbsoluteChannelError","less-or-equal",truth=gate+"/video")))
    if native_enrollment is not None:
        admitted.update(nativeScope=deepcopy(native_enrollment["scope"]),nativeOperation=native_enrollment["operation"],
                        nativeStyleSampleCount=native_enrollment["styleSampleCount"])
        base="/actualNativeSignedStylePlayback"
        playback.extend((_assert(base+"/actualNativeSignedScope","equal",truth="/nativeScope"),
                         _assert(base+"/actualSignedOperation","equal",truth="/nativeOperation"),
                         _assert(base+"/actualSingleSolveMediaCount","equal",literal=3),
                         _assert(base+"/actualStyleSampleCount","equal",truth="/nativeStyleSampleCount"),
                         _assert(base+"/sampledVisible","greater-or-equal",literal=2),
                         _assert(base+"/sampledOccluded","greater-or-equal",literal=1)))
    groups=(contact_checks,loop,playback)
    if any(len(group)>maximum_checks for group in groups):
        _fail("D10 exact signed evaluator checks exceed the independently admitted extent")
    independent=[_metric(_METRICS[key],checks,scope,owner_policy,max_input_bytes)
                 for key,checks,scope in zip(_OBSERVABLES,groups,(
                     "Actual reopened material anchors across continuous retained cubic intervals.",
                     "Actual retained mode and breathing continuous errors and full nonlinear seam.",
                     "Actual independently decoded matched presentation clocks, appearance and RGB regions."),strict=True)]
    equations=compile_worked_fixture("D10",selectors={name:ROOT+"/"+name for name in equation_tolerances},
        tolerances=equation_tolerances,export_policy=owner_policy,max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements,maximum_checks=maximum_checks)
    frozen={**deepcopy(truth),**equations["protectedTruth"],"wp04D10Admission":admitted}
    if native_enrollment is not None:
        frozen["wp04D10NativeEnrollment"]=deepcopy(native_enrollment)
    return {"schema":SCHEMA,"independent_measurements":[*independent,*equations["independent_measurements"]],
            "request":request,"truth":frozen}


def seal_d10_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    """Use actual independently opened native instruments; emit the real plan row."""
    if (compiled.get("schema")!=SCHEMA or not all(isinstance(v,str) and v for v in (identity,independent_group,stratum))
            or not evidence or "wp04D10NativeEnrollment" not in compiled.get("truth",{})):
        _fail("D10 task seal needs actual native enrollment, frozen case, evidence and independent cohort")
    metrics={item["specification"]["metric"] for item in compiled["independent_measurements"]}
    if not isinstance(instruments,dict) or set(instruments)!=metrics:
        _fail("D10 actual signed instrument allocation is incomplete")
    def binding(metric):
        instance=instruments[metric]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=metric:
            _fail("D10 admission requires the actual enrolled signed computation",metric=metric)
        return {"identity":metric,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    equations=sorted(metrics-set(_METRICS.values()))
    assignments={key:binding(metric) for key,metric in _METRICS.items()}
    assignments.update({metric:binding(metric) for metric in equations})
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E04",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=["D10"],observables=list(_OBSERVABLES),instruments=assignments,
               annexClauses=list(annex_clauses),workedObservations={"D10":dict(_WORKED)},workedEquations=equations,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d10_measurement_input(task, frozen, observed):
    """Provide only the independently measured fields to signed exact instruments.

    The native evaluator needs no copy of raw frames or hundreds of native
    solver keys. The full request/truth and artifact/result fingerprints remain
    separately in the host journal and bind the compact measurement input.
    """
    if task["request"].get("wp04Qualification")!=SCHEMA:
        return task,observed
    if (frozen["profile"]!="E04" or frozen["gate"]!="G06" or frozen.get("fixtures")!=["D10"]
            or frozen.get("workedObservations")!={"D10":_WORKED}
            or set(frozen.get("observables",()))!=set(_OBSERVABLES)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric for key,metric in _METRICS.items())
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        _fail("D10 compact actual readback can feed only its frozen enrolled G06 measurements")
    record=observed.conventional.get("wp04-worked-observation")
    if not isinstance(record,dict):
        _fail("D10 native enrollment did not produce its actual independent worked observation")
    from dataclasses import replace
    scope={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                            "fullTruthDigest":frozen["truthDigest"]},
           "truth":{key:task["truth"][key] for key in ("worked","wp04D10Admission")}}
    return scope,replace(observed,native_state={"files":observed.native_state["files"],
                                                "experiment":observed.native_state["experiment"]},
                         conventional={"wp04-worked-observation":record})
