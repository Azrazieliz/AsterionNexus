"""Actual signed K06 specialist seed slice of D23; WP09 owns E09 succession."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math

from .checkpoint19_worked_fixtures import compile_worked_fixture, numerical_references
from .conformance import NativeIndependentInstrument
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_d23_seed_observation import fail,validate_calibration

SCHEMA="asterion.wp04.d23-precreator-motion-qualification/1"
OUTPUT="wp04-worked-observation"
ROOT="/conventional/"+OUTPUT
OBSERVABLES=("analytic_mechanisms","honest_entry_status")
WORKED={"precreator_seed":"honest_entry_status","independent_seed_witness":"analytic_mechanisms"}
METRICS={key:"G11/D23/K06/"+key for key in OBSERVABLES}
_PINS=("namespace","revision","signedManifestChunk","closureDigest")
_OPERATIONS={"motion.evaluate","motion.trace","motion.sample-fields"}


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _pointer(value):
    return isinstance(value,str) and value.startswith("/") and "\x00" not in value


def _clock(value):
    phase=Fraction(value)
    return {"numerator":phase.numerator,"denominator":phase.denominator}


def _q(identity):
    return {"request":{"method":"nativeQuery","kind":"objects","operation":"get","id":identity,"limit":1}}


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def compile_d23_seed_qualification(*,source,independent,original_provenance,readers,equation_tolerances,
                                   owner_policy,max_input_bytes):
    from .checkpoint19_wp04_scenarios import bind_worked_request
    required=set(_PINS)|{"profileObject","prototype","loop","resource","captureSha256","driver","operations"}
    if (not isinstance(source,dict) or set(source)!=required or not all(_sha(source[k]) for k in _PINS[1:]+("captureSha256",))
            or not isinstance(source["namespace"],str) or not source["namespace"]
            or any(not isinstance(source[k],str) or not source[k].startswith(source["namespace"]+":") for k in
                ("profileObject","prototype","loop","resource")) or not source["driver"]
            or not isinstance(source["operations"],dict) or set(source["operations"])!=_OPERATIONS
            or any(not isinstance(v,str) or not v.startswith(source["namespace"]+":") for v in source["operations"].values())):
        fail("exact actual signed ordinary K06 roles, visual capture resources and native mechanisms are required")
    keys={"original","capturedCalibration","heldoutCalibration","prototype","seedLoopResourcePointer","heldoutResourcePointer",
          "nativePositionMetres","nativeVelocityMetresPerSecond","nativeAngleRadians","nativeRateRadiansPerSecond","adverseError"}
    if not isinstance(independent,dict) or set(independent)!=keys:
        fail("exact actual source-derived geometry, raw original pair and independently calibrated witness are required")
    original=independent["original"]
    if (not isinstance(original,dict) or set(original)!=set(_PINS)|{"record","resource","sha256"}
            or not all(_sha(original[k]) for k in _PINS[1:]+("sha256",)) or not isinstance(original["namespace"],str)
            or original["namespace"]==source["namespace"] or original["sha256"]==source["captureSha256"]
            or any(not isinstance(original[k],str) or not original[k].startswith(original["namespace"]+":") for k in ("record","resource"))):
        fail("the original held-out witness must retain its independent exact signed package and raw capture hash")
    if (not isinstance(original_provenance,dict) or original_provenance.get("schema")!="asterion.wp04.d23-direct-authoring/1"
            or original_provenance.get("candidatePublished") is not False or original_provenance.get("source")!=source
            or not all(_sha(original_provenance.get(k)) for k in ("candidateSha256","candidateDigest")) or
            original_provenance.get("withheldOriginal")!=original["sha256"]
            or not _sha(original_provenance.get("capturedSourceRoot"))
            or original_provenance["capturedSourceRoot"] not in original_provenance.get("constructionEvidence",())
            or original["sha256"] in original_provenance["constructionEvidence"]):
        fail("private ordinary direct authoring and genuinely withheld capture evidence are required before E09 interpretation")
    for key in ("capturedCalibration","heldoutCalibration"):
        validate_calibration(independent[key])
    points=independent["prototype"]
    if (not isinstance(points,dict) or set(points)!={"root","hinge","tip"} or not all(_pointer(p) for p in points.values())
            or len(set(points.values()))!=3 or not all(_pointer(independent[k]) for k in ("seedLoopResourcePointer","heldoutResourcePointer"))
            or independent["adverseError"]!="E_ASSERT"
            or any(type(independent[k]) not in (int,float) or not math.isfinite(independent[k]) or not 0<independent[k]<=limit for k,limit in
                  (("nativePositionMetres",.0001),("nativeVelocityMetresPerSecond",.0001),
                   ("nativeAngleRadians",.0001),("nativeRateRadiansPerSecond",.0001)))):
        fail("actual ordinary seed witness needs three exact metric point selectors, tight phase/rate errors and an adverse native assertion")
    if (not isinstance(readers,dict) or set(readers)!={"seed-measured-loop","held-out-measured-loop"}
            or any(not isinstance(row,dict) or row.get("mediaTypes")!=["image/apng"] or row.get("retainFrames") is not None
                   for row in readers.values())):
        fail("both two-second conventional loops need actual independently decoded bounded RGBA")
    times=[_clock(Fraction(i,8)) for i in range(17)]
    trace={"driver":source["driver"],"samples":17,"start":times[0],"end":times[-1]}
    fields={"times":times,"start":times[0],"end":times[-1],"receiver":None,"correspondence":None,"receiverState":None,
            "correspondenceState":None,"periods":None,"drivers":[source["driver"]]}
    adverse=deepcopy(fields)
    adverse["times"][8]=deepcopy(adverse["times"][7])
    stages={"seed-profile":[_q(source["profileObject"])],"prototype":[_q(source["prototype"])],"seed-loop":[_q(source["loop"])],
            "held-out":[_q(original["record"])],
            "trace":[{"request":{"method":"nativeInvoke","operation":"motion.trace","inputs":trace}}],
            "sample":[{"request":{"method":"nativeInvoke","operation":"motion.sample-fields","inputs":fields}}],
            "adverse":[{"request":{"method":"nativeInvoke","operation":"motion.sample-fields","inputs":adverse},"expectedError":"E_ASSERT"}]}
    # Output selection consumes the actual raw handle chosen by the signed
    # source query. Separate independent resource pointers verify identity.
    exports={"seed-measured-loop":{"pointer":independent["seedLoopResourcePointer"].rsplit("/",1)[0]},
             "held-out-measured-loop":{"pointer":independent["heldoutResourcePointer"].rsplit("/",1)[0]}}
    request=bind_worked_request("D23",stages=stages,exports=exports,readers=readers)
    request["wp04Qualification"]=SCHEMA
    checks={
        "analytic_mechanisms":[_assert("/actualNativeSampleCount","equal",literal=17),
                              _assert("/actualMaximumAngularError","less-or-equal",truth="/angle"),
                              _assert("/actualMaximumAngularRateError","less-or-equal",truth="/rate"),
                              _assert("/actualSeedOriginal/actualDecodedFrames","greater-or-equal",literal=16),
                              _assert("/actualWithheldOriginal/actualDecodedFrames","greater-or-equal",literal=16),
                              _assert("/actualSeedOriginal/durationSeconds","equal",literal=2),
                              _assert("/actualWithheldOriginal/durationSeconds","equal",literal=2)],
        "honest_entry_status":[_assert("/actualSeedScope","equal",truth="/scope"),
                               _assert("/actualIndependentClosedHostFiles","equal",literal=["held-out-original","motion"]),
                               _assert("/actualNativeInvalidPhase","equal",truth="/adverse"),
                               _assert("/actualIndependentSeed","equal",literal=True)],
    }
    instruments=[]
    for key in OBSERVABLES:
        descriptor={"operation":"evaluation.measure/"+METRICS[key],"export_policy":deepcopy(owner_policy),
            "max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":METRICS[key],"measure":"assertions","kind":"exact",
                "actual":ROOT,"truth":"/wp04D23Admission","maximumElements":4096,"maximumChecks":len(checks[key]),
                "maximumLoss":0,"checks":checks[key],"observationScope":"Actual portable direct-authored K06 before Creator, independent measured hinge geometry, analytic rates and raw loop clocks."}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    equations=compile_worked_fixture("D23",selectors={name:ROOT+"/"+name for name in numerical_references("D23")},
        tolerances=equation_tolerances,export_policy=owner_policy,max_input_bytes=max_input_bytes,maximum_elements=64,maximum_checks=2)
    admission={"angle":independent["nativeAngleRadians"],"rate":independent["nativeRateRadiansPerSecond"],
               "adverse":independent["adverseError"],"scope":{key:source[key] for key in ("namespace","revision","closureDigest")}}
    return {"schema":SCHEMA,"independent_measurements":[*instruments,*equations["independent_measurements"]],
            "request":request,"truth":{"wp04D23Source":deepcopy(source),"wp04D23Independent":deepcopy(independent),
                "wp04D23OriginalAuthoring":deepcopy(original_provenance),"wp04D23Admission":admission,**equations["protectedTruth"]}}


def seal_d23_seed_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    equations=sorted("D23/"+name for name in numerical_references("D23"))
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(value,str) and value for value in (identity,independent_group,stratum))
            or set(instruments)!=set(equations)|set(METRICS.values())):
        fail("actual independent signed Motion seed, cohort and all operative instruments are required")
    def binding(identity):
        instance=instruments[identity]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=identity:
            fail("an independently signed actual native K06 seed measurement is unavailable")
        return {"identity":identity,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    assignments={key:binding(metric) for key,metric in METRICS.items()}
    assignments.update({metric:binding(metric) for metric in equations})
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"K06",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G11",fixtures=["D23"],observables=list(OBSERVABLES),instruments=assignments,
               annexClauses=list(annex_clauses),workedObservations={"D23":WORKED},workedEquations=equations,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d23_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="K06"
            or frozen.get("gate")!="G11" or frozen.get("fixtures")!=["D23"] or frozen.get("workedObservations")!={"D23":WORKED}
            or set(frozen.get("observables",()))!=set(OBSERVABLES)
            or any(frozen["instruments"].get(key,{}).get("identity")!=value for key,value in METRICS.items())
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        fail("D23 pre-Creator measurements cannot substitute global E09 bootstrap or successor validation")
    source=observed.conventional.get(OUTPUT)
    if not isinstance(source,dict) or source.get("actualIndependentSeed") is not True:
        fail("actual independently decoded native Motion seed report was not retained")
    context={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
            "fullTruthDigest":frozen["truthDigest"]},"truth":{key:task["truth"][key] for key in ("worked","wp04D23Admission")}}
    return context,replace(observed,native_state={"files":observed.native_state["files"],
        "receiversBefore":observed.native_state["receiversBefore"],"receiversAfter":observed.native_state["receiversAfter"]},
        receipts=[],conventional={OUTPUT:source})
