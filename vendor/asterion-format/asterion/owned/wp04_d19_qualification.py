"""Normal D19 signed E04 stable mechanism replacement and actual K06 use."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math

from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request
from .conformance import NativeIndependentInstrument, rational
from .contracts import OwnedFault, digest
from .d19_numerical_certificate import SCHEMA as FIXED_CERTIFICATE, binary_points, certified_error, fixed_law, fixed_transform
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import resolve_observed
from .wp04_d19_signed_replacement import valid_export

SCHEMA="asterion.wp04.d19-signed-qualification/1"
OUTPUT="wp04-worked-observation"
ROOT="/conventional/"+OUTPUT
WORKED={"new_executable_revision":"compatible_replacement","unchanged_motion_file":"receiver_unchanged",
        "positions_velocities":"compatible_replacement","new_unfamiliar_motion":"unfamiliar_knowledge",
        "incompatibility_rejection":"effects","immutable_receiver_during_consumption":"receiver_unchanged"}
METRICS={key:"G01/D19/"+key for key in dict.fromkeys(WORKED.values())}
EQUATIONS=("D19/retargeted_tip_metres","D19/retargeted_tip_velocity_metres_per_second")
RAW_STAGES={"before":("predecessor","motion"),"after":("animation","motion"),"unfamiliar":("animation","unfamiliar"),
            "adverse":("animation","motion"),"history":("historical-reopen","motion")}
ATTACHMENTS=("before","after","unfamiliar","adverse","history")
_KNOWN_PHASE={"numerator":1,"denominator":8}
_KNOWN_TIME={"numerator":1,"denominator":4}
_KNOWN_BATCH=((.40,0.,0.),(0.,.20,0.),(.08,-.13,.11),(0.,0.,.15))
ANGLE_LIMITS={"within":.070711,"outside":.070710}
ANGLE_REJECTION="E_PREDICATE"
ANGLE_FAILURE="D19-hinge-angle-out-of-range"
ANGLE_PAIRS={f"angle-{arm}-{kind}":(arm,kind) for arm in ("before","after") for kind in ANGLE_LIMITS}
_PINS=("namespace","revision","signedManifestChunk","closureDigest")


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D19 signed E04 compatibility: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _angle_certificate(position_tolerance):
    """Enclose |.1 sin(pi/4)| = sqrt(1/200) in exact rational arithmetic."""
    scale=10**12
    lower_num=math.isqrt(scale**2//200)
    lower=Fraction(lower_num,scale)
    upper=Fraction(lower_num+1,scale)
    if (type(position_tolerance) not in (int,float) or not math.isfinite(position_tolerance)
            or not 0<position_tolerance<.028):
        _fail("angle limit needs a finite independent position tolerance")
    # At .40 m, the angle-equivalent of that chord error is bounded by
    # pi*error/(2*.40) < 4*error on the principal branch. Check the exact
    # binary64 values that are actually submitted to the native operator.
    guard=4*Fraction(str(position_tolerance))
    if (not lower*lower<Fraction(1,200)<upper*upper
            or not Fraction.from_float(ANGLE_LIMITS["outside"])+guard<lower<=upper
                    <Fraction.from_float(ANGLE_LIMITS["within"])-guard):
        _fail("signed-fidelity budget cannot independently separate the two near-angle probes")
    return {"lower":{"numerator":lower.numerator,"denominator":lower.denominator},
            "upper":{"numerator":upper.numerator,"denominator":upper.denominator},
            **ANGLE_LIMITS,"outsideError":ANGLE_REJECTION}


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _scope(sources):
    if not isinstance(sources,dict) or set(sources)!={"motion","unfamiliar","predecessor","animation"}:
        _fail("exact original, unfamiliar, predecessor and successor source pins are required")
    for role,record in sources.items():
        fields=set(_PINS)|({"operation","lease","object"} if role in ("motion","unfamiliar") else set())
        if (not isinstance(record,dict) or set(record)!=fields or any(not isinstance(value,str) or not value for value in record.values())
                or not all(_sha(record[key]) for key in _PINS[1:])
                or (role in ("motion","unfamiliar") and (not valid_export(record["operation"])
                    or not record["object"].startswith(record["namespace"]+":")))):
            _fail("one necessary source file or actual portable Motion mechanism was not pinned")
    old,new=sources["predecessor"],sources["animation"]
    if (old["namespace"]!=new["namespace"] or old["revision"]==new["revision"]
            or len({new["namespace"],sources["motion"]["namespace"],sources["unfamiliar"]["namespace"]})!=3):
        _fail("same-owner executable supersession and independently sourced unfamiliar Motion are required")


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def _metric(observable,checks,policy,max_input_bytes):
    identity=METRICS[observable]
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
            "actual":ROOT,"truth":"/wp04D19Enrollment","maximumElements":4096,"maximumChecks":len(checks),"maximumLoss":0,
            "checks":checks,"observationScope":"D19 actual standalone signed mechanism and true compatibility across exact unchanged Motion closures"}}
    compile_instrument(descriptor)
    return descriptor


def build_d19_request(*,sources,attachments,operation,known,unfamiliar,reference,adverse_role,adverse_error,
                       equation_tolerances,export_policy,max_input_bytes,protected_cutovers=None):
    _scope(sources)
    if (not valid_export(operation) or not operation.startswith("animation.d19-hinge-transform/")
            or not isinstance(attachments,dict) or set(attachments)!=set(ATTACHMENTS)):
        _fail("same stable export and one actual signed clip attachment per native dispatch transition are required")
    for stage,attachment in attachments.items():
        role=RAW_STAGES[stage][1]
        pin=sources[role]
        if (not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"}
                or attachment["method"]!="clipAttach" or any(attachment[key]!=pin[key] for key in ("namespace","revision"))
                or attachment["manifestChunk"]!=pin["signedManifestChunk"] or not isinstance(attachment["policy"],dict)
                or attachment["policy"].get("activeLease")!=pin["lease"]):
            _fail("the exact original owner-issued motion authorization cannot change between receiver versions")
    fields={"phase","time","role","driver","axis","point","translation","angleLimitRadians"}
    if (not isinstance(known,dict) or not isinstance(unfamiliar,dict) or set(known)!=fields or set(unfamiliar)!=fields
            or known["role"]!="hinge" or rational(known["phase"])!=rational(_KNOWN_PHASE)
            or rational(known["time"])!=rational(_KNOWN_TIME)
            or known["axis"]!=[0,0,1] or known["point"]!=[.4,0,0] or known["translation"]!=[0,0,0]
            or rational(unfamiliar["time"])<0 or not 0<=rational(unfamiliar["phase"])<1):
        _fail("the native evaluation must use the exact stipulated flap hinge geometry and independent novel scope")
    if (not isinstance(adverse_role,str) or not adverse_role or adverse_role==known["role"]
            or not isinstance(adverse_error,str) or not adverse_error.startswith("E_")
            or adverse_error in {"E_PERMISSION","E_CONFLICT","E_AUTHORITY","E_UNAVAILABLE","E_CANCELLED","E_RESOURCE_EXHAUSTED"}):
        _fail("the negative trial must reject actual incompatibility, not access or resources")
    if (not isinstance(reference,dict) or set(reference)!={"maximumPositionError","maximumVelocityError","unfamiliar"}
            or not isinstance(reference["unfamiliar"],dict) or rational(reference["unfamiliar"]["phase"])!=rational(unfamiliar["phase"])
            or reference["unfamiliar"]["role"]!=unfamiliar["role"]):
        _fail("independently authored nonzero derivative and unfamiliar hinge references are required")
    def query(role):
        return [{"request":{"method":"nativeQuery","operation":"get","kind":"objects","id":sources[role]["object"],"limit":1}}]
    stages={"clip":query("motion"),"other-clip":query("unfamiliar")}
    for stage,(_,role) in RAW_STAGES.items():
        actual="other-clip" if role=="unfamiliar" else "clip"
        attach="d19-attach-"+stage
        scope=dict(operation=sources[role]["operation"],object=_ref(actual,"/records/0/id"),
                   **{key:_ref(attach,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")})
        inputs={**deepcopy(unfamiliar if role=="unfamiliar" else known),"motion":scope}
        if stage in ("before","after","history"):
            inputs["points"]=[list(row) for row in _KNOWN_BATCH]
        for key in ("phase","time"):
            clock=rational(inputs[key])
            inputs[key]={"numerator":clock.numerator,"denominator":clock.denominator}
        row={"request":{"method":"nativeInvoke","operation":operation,"inputs":inputs}}
        if stage=="adverse":
            inputs["role"]=adverse_role
            row["expectedError"]=adverse_error
        stages[stage]=[row]
    angle=_angle_certificate(reference["maximumPositionError"])
    for stage,(base,kind) in ANGLE_PAIRS.items():
        row=deepcopy(stages[base][0])
        row["request"]["inputs"]["angleLimitRadians"]=ANGLE_LIMITS[kind]
        if kind=="outside":
            row["expectedError"]=ANGLE_REJECTION
        stages[stage]=[row]
    request=bind_worked_request("D19",stages=stages,exports={},readers={},replacement_export=operation,
                                d19_attachments=attachments)
    request["wp04Qualification"]=SCHEMA
    witness={"pointers":{stage:"/result" for stage in RAW_STAGES if stage!="adverse"},
             "phase":deepcopy(_KNOWN_PHASE),"role":"hinge",**deepcopy(reference)}
    enrolled={"sources":deepcopy(sources),"scope":{role:{key:pin[key] for key in _PINS} for role,pin in sources.items()},
              "operation":operation,"adverseError":adverse_error,"adverseRole":adverse_role,
              "adverseTemplate":deepcopy(stages["adverse"][0]["request"]),
              "angleCertificate":angle,
              "angleTemplates":{stage:deepcopy(stages[stage][0]["request"]) for stage in ANGLE_PAIRS},
              "knownDriver":known["driver"],
              "knownBatchPoints":[list(row) for row in _KNOWN_BATCH],
              "positionTolerance":reference["maximumPositionError"],"velocityTolerance":reference["maximumVelocityError"],
              "equationTolerances":deepcopy(equation_tolerances)}
    if protected_cutovers is not None:
        from .d19_protected_gate_join import KEY,freeze_cutovers
        enrolled[KEY]=freeze_cutovers(protected_cutovers,sources,known["driver"])
    checks={
        "compatible_replacement":[_assert("/actualSignedMechanismReplacement/actualNativeDispatchComparisons","equal",literal=4),
                                  _assert("/actualD19FixedNumericalCertificate","equal",literal=FIXED_CERTIFICATE),
                                  _assert("/d19IndependentlyMeasuredBatchPoints","equal",literal=len(_KNOWN_BATCH)),
                                  _assert("/maximumDifferentialBatchPositionMetres","less-or-equal",truth="/positionTolerance"),
                                  _assert("/maximumDifferentialBatchVelocityMetresPerSecond","less-or-equal",truth="/velocityTolerance"),
                                  _assert("/maximumBatchPositionErrorMetres","less-or-equal",truth="/positionTolerance"),
                                  _assert("/maximumBatchVelocityErrorMetresPerSecond","less-or-equal",truth="/velocityTolerance"),
                                  _assert("/actualSignedOperation","equal",truth="/operation"),
                                  _assert("/positionError","less-or-equal",truth="/positionTolerance"),
                                  _assert("/velocityError","less-or-equal",truth="/velocityTolerance"),
                                  _assert("/maximumActualIndependentPositionErrorMetres","less-or-equal",truth="/positionTolerance"),
                                  _assert("/maximumActualIndependentVelocityErrorMetresPerSecond","less-or-equal",truth="/velocityTolerance")],
        "receiver_unchanged":[_assert("/actualNativeSignedScope","equal",truth="/scope"),
                              _assert("/actualPredecessorReplayUnchanged","equal",literal=True)],
        "unfamiliar_knowledge":[_assert("/actualUnfamiliarMotionExercised","equal",literal=True),
                               _assert("/actualUnfamiliarSource","equal",truth="/scope/unfamiliar")],
        "effects":[_assert("/actualAdverseRejection","equal",truth="/adverseError"),
                   _assert("/actualRejectedIncompatibleRole","equal",truth="/adverseRole"),
                   _assert("/actualAngleCertificate","equal",truth="/angleCertificate"),
                   _assert("/actualNearLimitAccepted","equal",literal=2),
                   _assert("/actualOutOfRangeRejected","equal",literal=2),
                   _assert("/angleCasesPreservePredecessor","equal",literal=True)]}
    # Full D19 sealing requires the appended protected effects predicates.
    from .d19_protected_gate_join import KEY,MODES,SCHEMA as JOIN_SCHEMA
    if protected_cutovers is not None:
        checks["effects"].extend([_assert("/protectedCutover/schema","equal",literal=JOIN_SCHEMA),
            _assert("/protectedCutover/role","equal",truth="/"+KEY+"/retainedRole")])
        for mode in MODES:
            base="/protectedCutover/forks/"+mode
            truth="/"+KEY+"/forks/"+mode
            checks["effects"].extend([_assert(base+"/reviewDigest","equal",truth=truth+"/reviewDigest"),
                                      _assert(base+"/candidate","equal",truth=truth+"/candidate/revision"),
                                      _assert(base+"/operationalRevision","equal",truth="/"+KEY+"/predecessor/revision")])
        checks["effects"].append({"actual":"/protectedCutover/forks/role/actualPredecessorRoleDigest",
                                      "otherActual":"/protectedCutover/forks/fidelity/actualPredecessorRoleDigest","relation":"equal"})
    instruments=[_metric(observable,rows,export_policy,max_input_bytes) for observable,rows in checks.items()]
    equations=compile_worked_fixture("D19",selectors={name:ROOT+"/"+name for name in
        ("retargeted_tip_metres","retargeted_tip_velocity_metres_per_second")},tolerances=equation_tolerances,
        export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=64,maximum_checks=2)
    return {"schema":SCHEMA,"request":request,"truth":{"wp04MotionReplacement":witness,"wp04D19Enrollment":enrolled,
            **equations["protectedTruth"]},"independent_measurements":[*instruments,*equations["independent_measurements"]]}


def require_signed_fidelity(signed,enrolled,report):
    """Do not let independent trial policy loosen the portable owner contract."""
    law=signed["active"].get("fidelity")
    if not isinstance(law,dict) or any(row.get("fidelity")!=law for row in (signed["predecessor"],signed["history"])):
        _fail("both deployed editions and historical replay need the same actual signed output tolerances")
    roster=(("position_error_m","positionTolerance","retargeted_tip_metres","positionError","maximumActualIndependentPositionErrorMetres"),
            ("velocity_error_m_per_s","velocityTolerance","retargeted_tip_velocity_metres_per_second","velocityError",
             "maximumActualIndependentVelocityErrorMetresPerSecond"))
    for name,policy,equation,interchange,against_reference in roster:
        entry=law.get(name)
        if not isinstance(entry,dict) or set(entry)!={"lower","upper"} or rational(entry["lower"])!=0:
            _fail("ordinary signed output fidelity lacks an exact nonnegative error interval")
        upper=rational(entry["upper"])
        values=(enrolled[policy],enrolled["equationTolerances"][equation],report[interchange],report[against_reference])
        if upper<=0 or any(type(value) not in (int,float) or not math.isfinite(value) or
                not 0<=Fraction(str(value))<=upper for value in values):
            _fail("selected fixture tolerance or actual numerical error exceeds the signed portable contract")
    return law


def _observe_angle_cases(native,signed,enrolled,budget):
    certificate=_angle_certificate(enrolled["positionTolerance"])
    if enrolled.get("angleCertificate")!=certificate:
        _fail("the near-angle independent rational certificate changed")
    steps=native["steps"]
    templates=enrolled.get("angleTemplates",{})
    if set(templates)!=set(ANGLE_PAIRS):
        _fail("both signed editions must exercise the certified inside and outside limits")
    resolved={}
    for identity,(base,kind) in ANGLE_PAIRS.items():
        budget.charge(work=64)
        version=signed["predecessor" if base=="before" else "active"]
        row=steps.get(identity,{})
        observation,result=row.get("observation",{}),row.get("result",{})
        req=resolved[identity]=resolve_observed(templates[identity],steps,budget)
        if (req.get("operation")!=enrolled["operation"] or req["inputs"]["angleLimitRadians"]!=certificate[kind]
                or observation.get("actualNativeDispatch") is not True
                or observation.get("nativeRequestMethod")!="nativeInvoke"
                or observation.get("requestDigest")!=digest(req)
                or (observation.get("sourceNamespace"),observation.get("sourceRevision"))!=(version["namespace"],version["revision"])):
            _fail("angle limits must reach actual frozen native dispatch on both signed E04 bodies")
        if kind=="outside":
            if (observation.get("expectedFailureObserved") is not True
                    or observation.get("actualCode")!=ANGLE_REJECTION or result.get("actualError")!=ANGLE_REJECTION
                    or ANGLE_FAILURE not in result.get("message","")):
                _fail("out-of-range must fail at the owned numerical angle predicate, not at an unrelated authority or resource guard")
            continue
        receipt=result.get("receipt")
        baseline=steps[base]["result"]
        if (observation.get("operation")!="nativeInvoke" or result.get("mechanism")!=version["mechanism"]
                or not isinstance(receipt,dict) or type(receipt.get("fuel")) is not int or receipt["fuel"]<=0
                or observation.get("nativeReceipt")!=receipt or result.get("result")!=baseline.get("result")
                or result.get("dependencies")!=baseline.get("dependencies")):
            _fail("near-limit acceptance changed the independently measured position, derivative, batch or live Motion authority")
    for base in ("before","after"):
        within,outside=resolved[f"angle-{base}-within"],resolved[f"angle-{base}-outside"]
        if {**within,"inputs":{**within["inputs"],"angleLimitRadians":certificate["outside"]}}!=outside:
            _fail("out-of-range trial may change only the certified angular limit")
    if (native.get("receiverUnchanged") is not True or native.get("receiversBefore")!=native.get("receiversAfter")
            or steps["before"]["result"].get("result")!=steps["history"]["result"].get("result")
            or signed.get("historicalSamePhysicalReceiver") is not True):
        _fail("angle rejection must leave the exact predecessor available through the active physical history")
    return {"actualAngleCertificate":certificate,"actualNearLimitAccepted":2,"actualOutOfRangeRejected":2,
            "angleCasesPreservePredecessor":True}


def observe_d19_enrollment(native,report,enrolled,budget):
    sources=enrolled["sources"]
    _scope(sources)
    steps=native["steps"]
    witnesses=steps["d19-signed-replacement"]
    signed=witnesses["result"]
    closure_pins={}
    signed_fidelity=require_signed_fidelity(signed,enrolled,report)
    if (witnesses["observation"].get("operation")!="independent_signed_export_replacement"
            or signed["operation"]!=enrolled["operation"] or not report.get("actualSignedMechanismReplacement")):
        _fail("native dispatch must belong to both independently reopened versions of the unchanged portable export")
    for role,expected in sources.items():
        closure=native["receiversBefore"][role]
        pin=closure_pins[role]={key:closure[key] for key in _PINS}
        if (any(pin[key]!=expected[key] for key in _PINS) or closure.get("authority")!="authorized-for-observation"
                or closure.get("materialized") is not True):
            _fail("every participating signed K06/E04 closure must remain exactly materialized")
        if role in {"animation","predecessor"}:
            reopened=signed["active" if role=="animation" else "predecessor"]
            if any(reopened[key]!=pin[key] for key in ("namespace","revision","signedManifestChunk")):
                _fail("actual invoked body has the wrong independently authenticated owner revision")
    historical=native["receiversBefore"].get("historical-reopen",{})
    if (historical.get("authority")!="authorized-for-observation" or historical.get("materialized") is not True
            or any(historical.get(key)!=closure_pins["predecessor"][key] for key in _PINS)
            or signed.get("historicalSamePhysicalReceiver") is not True):
        _fail("historical dispatch must reopen the predecessor from the actual active physical publication")
    actual_sources={}
    rejected_role=None
    for stage,(role,clip) in RAW_STAGES.items():
        budget.charge(work=64)
        source=sources[clip]
        receiver=sources["predecessor" if role=="historical-reopen" else role]
        attach=steps["d19-attach-"+stage]
        admitted=attach["result"]
        if (attach["observation"].get("operation")!="clipAttach" or admitted.get("attached") is not True
                or admitted.get("receiverUnchanged") is not True or admitted.get("lease")!=source["lease"]
                or any(admitted.get(key)!=source[key] for key in ("namespace","revision"))
                or admitted.get("recipient")!={key:receiver[key] for key in ("namespace","revision")}):
            _fail("the exact actual leased Motion source was not attached to this receiving edition")
        if stage=="adverse":
            rejected=steps[stage]["observation"]
            resolved=resolve_observed(enrolled["adverseTemplate"],steps,budget)
            rejected_role=resolved["inputs"]["role"]
            if (rejected_role!=enrolled["adverseRole"] or digest(resolved)!=rejected.get("requestDigest")
                    or rejected.get("actualNativeDispatch") is not True or rejected.get("nativeRequestMethod")!="nativeInvoke"
                    or rejected.get("actualCode")!=enrolled["adverseError"] or
                    rejected.get("sourceNamespace")!=receiver["namespace"] or rejected.get("sourceRevision")!=receiver["revision"]
                    or not _sha(rejected.get("requestDigest"))):
                _fail("the incompatible role must reach actual native dispatch rather than local scope rejection")
            continue
        envelope=steps[stage]["result"]
        consumed=[row for row in envelope["dependencies"] if isinstance(row,dict) and row.get("object")==source["object"]
                  and row.get("operation")==source["operation"] and row.get("consumerRevision")==receiver["revision"]]
        actual=envelope["result"]["source"]
        if (len(consumed)!=1 or any(consumed[0].get(key)!=source[key] for key in ("namespace","revision","lease"))
                or consumed[0].get("generation")!=admitted.get("generation")
                or consumed[0].get("lease_epoch")!=admitted.get("lease_epoch")
                or any(actual.get(key)!=source[key] for key in ("namespace","revision","object","lease"))):
            _fail("rebound Motion output must match the one exact genuine native lease receipt")
        actual_sources[stage]={key:closure_pins[clip][key] for key in _PINS}
    # Recompute the fixed 3D point batch without calling either E04
    # implementation. Check every signed arm and exact historical repetition.
    points=enrolled.get("knownBatchPoints")
    if points!=[list(row) for row in _KNOWN_BATCH]:
        _fail("exact independently frozen portable batch scope differs")
    law=fixed_law(budget)
    bounds=[fixed_transform(point,law,budget) for point in points]
    raw={}
    max_batch_pos=max_batch_vel=0.
    from .wp04_replacement_observation import vector
    for stage in ("before","after","history"):
        actual=steps[stage]["result"]["result"].get("pointTransforms")
        if not isinstance(actual,list) or len(actual)!=len(points):
            _fail("actual E04 ordinary invocation did not produce the complete portable point batch")
        raw[stage]=actual
        for (position,velocity),sample in zip(bounds,actual,strict=True):
            budget.charge(work=64)
            if not isinstance(sample,dict) or set(sample)!={"position","velocity"}:
                _fail("one actual retained batch sample has no position and derivative")
            max_batch_pos=max(max_batch_pos,certified_error(vector(sample["position"]),position,enrolled["positionTolerance"],budget))
            max_batch_vel=max(max_batch_vel,certified_error(vector(sample["velocity"]),velocity,enrolled["velocityTolerance"],budget))
    if (raw["before"]!=raw["history"] or max_batch_pos>enrolled["positionTolerance"]
            or max_batch_vel>enrolled["velocityTolerance"]):
        _fail("actual portable batch disagrees with independent positions, derivatives, or exact historical replay")
    difference_pos=difference_vel=0.
    for old,new in zip(raw["before"],raw["after"],strict=True):
        difference_pos=max(difference_pos,certified_error(vector(new["position"]),binary_points(vector(old["position"])),
                                                            enrolled["positionTolerance"],budget))
        difference_vel=max(difference_vel,certified_error(vector(new["velocity"]),binary_points(vector(old["velocity"])),
                                                            enrolled["velocityTolerance"],budget))
    actual_after=steps["after"]["result"]["result"]
    angles=_observe_angle_cases(native,signed,enrolled,budget)
    return report|angles|{"actualNativeSignedScope":closure_pins,"actualSignedOperation":signed["operation"],
        "d19IndependentlyMeasuredBatchPoints":len(points),"maximumBatchPositionErrorMetres":max_batch_pos,
        "maximumBatchVelocityErrorMetresPerSecond":max_batch_vel,
        "maximumDifferentialBatchPositionMetres":difference_pos,
        "maximumDifferentialBatchVelocityMetresPerSecond":difference_vel,
        "actualSignedContractFidelity":signed_fidelity,
        "actualUnfamiliarSource":actual_sources["unfamiliar"],"actualRejectedIncompatibleRole":rejected_role,
        "retargeted_tip_metres":actual_after["position"],
        "retargeted_tip_velocity_metres_per_second":actual_after["velocity"]}


def seal_d19_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .d19_protected_gate_join import require_frozen_cutovers
    require_frozen_cutovers(compiled["truth"])
    metrics=set(METRICS.values())|set(EQUATIONS)
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(value,str) and value for value in (identity,independent_group,stratum))
            or set(instruments)!=metrics):
        _fail("independently signed scoped native input and all exact authored evaluators must actually enroll")
    def binding(identity):
        instance=instruments[identity]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=identity:
            _fail("an independently signed native measurement is unavailable")
        return {"identity":identity,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="E04",
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G01",fixtures=["D19"],observables=list(METRICS),workedObservations={"D19":dict(WORKED)},
               workedEquations=list(EQUATIONS),annexClauses=list(annex_clauses),
               instruments={key:binding(instrument) for key,instrument in (METRICS|{eq:eq for eq in EQUATIONS}).items()},
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d19_measurement_input(task,frozen,observed):
    if (frozen["profile"]!="E04" or frozen["gate"]!="G01" or frozen.get("fixtures")!=["D19"]
            or frozen.get("workedObservations")!={"D19":WORKED} or frozen.get("workedEquations")!=list(EQUATIONS)
            or set(frozen.get("observables",()))!=set(METRICS)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric or frozen["instruments"][key]["kind"]!="exact"
                   for key,metric in (METRICS|{eq:eq for eq in EQUATIONS}).items())):
        _fail("a compact D19 signed replacement instrument cannot imply unobserved G01 strata")
    report=observed.conventional.get(OUTPUT)
    if not isinstance(report,dict) or not report.get("actualNativeSignedScope") or not report.get("actualUnfamiliarSource"):
        _fail("independently observed exact old/new E04 and original/unfamiliar K06 actual compatibility is absent")
    from .d19_protected_gate_join import require_frozen_cutovers, require_join
    require_join(require_frozen_cutovers(task["truth"]),report.get("protectedCutover"))
    scoped={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                             "fullTruthDigest":frozen["truthDigest"]},
            "truth":{"worked":task["truth"]["worked"],
                     "wp04D19Enrollment":{key:value for key,value in task["truth"]["wp04D19Enrollment"].items()
                                           if key not in {"adverseTemplate","angleTemplates","sources"}}}}
    compact=replace(observed,native_state={key:observed.native_state[key] for key in ("files","experiment")},
                    conventional={OUTPUT:report})
    return scoped,compact
