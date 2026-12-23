"""Normal D05 native Character + two Motion clip qualification.

The accepted and conflicting E04 requests differ only by one actual Motion clip and its exact receiving correspondence. Compare their dispatch receipts as well as native geometry, state,
independently observed surface bounds and rendered output.
"""
from copy import deepcopy
from dataclasses import replace
import re

from .contracts import OwnedFault
from .conformance import NativeIndependentInstrument
from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer, resolve_observed
from .ownership import MemoryOwner

ROOT="/conventional/wp04-worked-observation"
SCHEMA="asterion.wp04.d05-independent-qualification/1"
_OBSERVABLES=("new_rig_motion","between_sample_contact","loop_derivatives")
_METRICS={key:"G06/D05/"+key for key in _OBSERVABLES}
_WORKED={"two_native_motion_calls":"new_rig_motion","coupled_root_force":"new_rig_motion",
         "continuous_contact":"between_sample_contact","appearance_seam":"loop_derivatives",
         "third_source_conflict":"new_rig_motion"}
_ROLES=("character","breathing","wind","conflicting","animation")


def _fail(message,**details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


def _pins(value):
    if not isinstance(value,dict) or set(value)!=set(_ROLES):
        _fail("D05 qualification needs exact independent K01, K06 and E04 signed file enrollment")
    expected={"namespace","revision","manifestChunk","object"}
    for role, pin in value.items():
        fields=expected|(
            {"operation","lease"} if role in ("breathing","wind","conflicting") else
            {"lease","bindingGeometryDigest","candidateDigest"} if role=="character" else set())
        if (not isinstance(pin,dict) or set(pin)!=fields or not all(isinstance(v,str) and v for v in pin.values())
                or not _sha(pin["revision"]) or not _sha(pin["manifestChunk"])
                or (role=="character" and not all(_sha(pin[k]) for k in ("bindingGeometryDigest","candidateDigest")))):
            _fail("D05 signed native authority scope is not an exact materialized pin",role=role)
    if len({value[role]["namespace"] for role in ("breathing","wind","conflicting")})!=3:
        _fail("D05 controls require three independently owned Motion clips")
    return value


def _character_stage_reference(selection):
    # A separate Character read somewhere in an unrelated input is not the
    # actual rigged K01 receiver binding.
    pending=[selection]
    for _ in range(256):
        if not pending:
            return False
        value=pending.pop()
        if not isinstance(value,dict):
            continue
        if set(value)=={"observedStep","pointer"}:
            step=value["observedStep"]
            if (isinstance(step,str) and (step=="character" or re.fullmatch(r"character:[0-9]+",step))
                    and isinstance(value["pointer"],str) and value["pointer"].startswith("/")):
                return True
        pending.extend(item for item in value.values() if isinstance(item,dict))
        if len(pending)>256:
            return False
    return False


def _check(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":"/"+truth} if truth is not None
                                                   else {"literal":literal})}


def _metric(identity,checks,scope,owner_policy,max_input_bytes):
    value={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(owner_policy),
           "max_input_bytes":max_input_bytes,"specification":{
               "schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
               "actual":ROOT,"truth":"/wp04D05Admission","maximumElements":4096,
               "maximumChecks":len(checks),"maximumLoss":0,"checks":checks,"observationScope":scope}}
    compile_instrument(value)
    return value


def compile_d05_qualification(*,stages,truth,source_pins,clip_attachments,third_motion_pointer,third_correspondence,
                              rejection_code,equation_tolerances,owner_policy,max_input_bytes,maximum_elements=4096,maximum_checks=64):
    if (not isinstance(stages,dict) or "adverse" in stages or not isinstance(truth,dict)
            or set(truth)&{"wp04D05Admission","worked"} or "wp04SharedMotion" not in truth):
        _fail("D05 normal qualification requires actual shared scene stages; an unrelated adverse request is not admitted")
    pins=_pins(source_pins)
    if not isinstance(clip_attachments,dict) or set(clip_attachments)!=set(_ROLES)-{"animation"}:
        _fail("D05 normal E04 requires all four actual owner-issued independent clips")
    for clip,attachment in clip_attachments.items():
        pin=pins[clip]
        if (not isinstance(attachment,dict) or not isinstance(attachment.get("policy"),dict)
                or any(attachment.get(key)!=pin[key] for key in ("namespace","revision","manifestChunk"))
                or attachment["policy"].get("activeLease")!=pin["lease"]):
            _fail("D05 clip attachment does not agree with the exact frozen signed dependency",role=clip)
    if (not isinstance(third_motion_pointer,str) or not third_motion_pointer.startswith("/")
            or rejection_code!="E_CONFLICT"):
        _fail("D05 needs an exact third native source selector and the hard-assignment conflict code")
    solve_rows=stages.get("solve")
    if not isinstance(solve_rows,list) or not solve_rows or not isinstance(solve_rows[-1],dict):
        _fail("D05 native enrolled solve stage is absent")
    solved=solve_rows[-1].get("request")
    if (not isinstance(solved,dict) or solved.get("method")!="nativeInvoke"
            or not isinstance(solved.get("operation"),str) or not solved["operation"].startswith("produce/spatial/")):
        _fail("D05 compact signed qualification requires actual owned native E04 spatial invocation")
    solve_inputs=solved.get("inputs")
    if (not isinstance(solve_inputs,dict) or not _character_stage_reference(solve_inputs.get("nativeCharacterScene"))
            or solve_inputs.get("nativeEditableCharacterScene") is not None
            or solve_inputs.get("nativeSpatialCorrection") is not None):
        _fail("D05 the actual rigged nativeCharacterScene input must bind the enrolled independent Character stage")
    sources=exact_pointer(solved,"/inputs/motionSources")
    if not isinstance(sources,list) or len(sources)!=2:
        _fail("D05 normal E04 solve must take exactly two actual K06 source operands")
    base_correspondence=exact_pointer(solved,"/inputs/nativeDynamics/motionCorrespondences")
    if (not isinstance(base_correspondence,list) or len(base_correspondence)!=2 or not isinstance(third_correspondence,dict)
            or third_correspondence.get("source")!=2 or not isinstance(third_correspondence.get("bindings"),list)
            or len(third_correspondence["bindings"])!=1):
        _fail("D05 adverse case requires the actual third hard-motion receiving correspondence")
    binding=third_correspondence["bindings"][0]
    root=truth["wp04SharedMotion"]["indices"][0]
    if (type(root) is not int or root<0 or not isinstance(binding,dict)
            or not isinstance(binding.get("receiverRole"),str) or not binding["receiverRole"]
            or binding.get("receiverChannels")!=[root]
            or not any(isinstance(row,dict) and row.get("receiverRole")==binding.get("receiverRole")
             and isinstance(row.get("receiverChannels"),list) and root in row["receiverChannels"]
             for mapping in base_correspondence if isinstance(mapping,dict) for row in mapping.get("bindings",()))):
        _fail("D05 added clip must address the same actual authored Character root coordinate")
    adverse=deepcopy(solved)
    exact_pointer(adverse,"/inputs/motionSources").append({"observedStep":"conflicting","pointer":third_motion_pointer})
    exact_pointer(adverse,"/inputs/nativeDynamics/motionCorrespondences").append(deepcopy(third_correspondence))
    all_stages={**stages,"adverse":[{"request":adverse,"expectedError":rejection_code}]}
    request=bind_worked_request("D05",stages=all_stages,exports={},readers={},d05_attachments=clip_attachments)
    request["wp04Qualification"]=SCHEMA
    source=truth["wp04SharedMotion"]
    attachment=source.get("surfaceWitnesses",{}).get("attachment",{}).get("pairs")
    if not isinstance(attachment,list) or not attachment or any(not isinstance(row,dict) or not row.get("identity") for row in attachment):
        _fail("D05 continuous contact needs an exact independently set material-anchor roster")
    wrist=source.get("wrist")
    if not isinstance(wrist,dict):
        _fail("D05 actual independently frozen nonlinear wrist case is missing")
    appearance=source.get("raster",{}).get("samples")
    if not isinstance(appearance,list) or not appearance:
        _fail("D05 independently observed material seam must retain actual semantic pixel probes")
    weakest=[row["identity"] for row in attachment]
    limits={"compatibleManifestPins":[pins[role]["manifestChunk"] for role in _ROLES],
            "anchorRoster":weakest,"wristMaximumError":wrist["maximumAnchorDistanceErrorMetres"],
            "wristMinimumLoad":wrist["minimumAbsoluteDiscreteMultiplier"],"rejectionCode":rejection_code,
            "conflictingCoordinate":root,
            "positiveTemplate":deepcopy(solved),"negativeTemplate":adverse,"sourcePins":deepcopy(pins)}
    checks={
        "new_rig_motion":[_check("/actualNativeSharedEnrollment/actualSignedManifests","equal",truth="compatibleManifestPins"),
                          _check("/actualNativeSharedEnrollment/actualIndependentCharacterConsumption","equal",literal=True),
                          _check("/actualNativeSharedEnrollment/actualIndependentMotionInvocations","equal",literal=2),
                          _check("/thirdSourceConflict","equal",truth="rejectionCode"),
                          _check("/actualNativeSharedEnrollment/actualConflictingCoordinate","equal",truth="conflictingCoordinate")],
        "between_sample_contact":[_check("/actualNonpenetration/visitedCells","greater-or-equal",literal=1),
                                 _check("/actualNonlinearWristContact/actualAnchorDistanceErrorMetres","less-or-equal",truth="wristMaximumError"),
                                 _check("/actualNonlinearWristContact/actualAbsoluteDiscreteMultiplier","greater-or-equal",truth="wristMinimumLoad")],
        "loop_derivatives":[_check("/actualRenderedSeam","equal",literal=True),
                            _check("/actualChangedSemanticSamples","greater-or-equal",literal=1)],
    }
    for i,name in enumerate(weakest):
        prefix=f"/actualMaterialAttachment/observations/{i}"
        checks["between_sample_contact"].extend((_check(prefix+"/contact","equal",truth=f"anchorRoster/{i}"),
                                                  _check(prefix+"/verifiedCells","greater-or-equal",literal=1)))
    scopes=("Actual E04 dispatch using two immutable signed K06 controls and shared native K01 body, plus exact third-source rejection.",
            "Actual shared-root material-point attachment, continuous separation and finite nonlinear wrist load.",
            "Actual retained mode endpoint derivatives, painted region and exact sampled seam.")
    if any(len(checks[k])>maximum_checks for k in _OBSERVABLES):
        _fail("D05 independently signed contact roster exceeds its verification grant")
    measured=[_metric(_METRICS[key],checks[key],scope,owner_policy,max_input_bytes)
              for key,scope in zip(_OBSERVABLES,scopes,strict=True)]
    equations=compile_worked_fixture("D05",selectors={name:ROOT+"/"+name for name in equation_tolerances},
        tolerances=equation_tolerances,export_policy=owner_policy,max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements,maximum_checks=maximum_checks)
    return {"schema":SCHEMA,"independent_measurements":[*measured,*equations["independent_measurements"]],
            "request":request,"truth":{**deepcopy(truth),**equations["protectedTruth"],"wp04D05Admission":limits}}


def _conflicting_coordinate(message,expected):
    # The native joint solver emits this only for disjoint prescribed
    # position bands on the same coordinate, before the projection.
    if not isinstance(message,str):
        _fail("D05 did not retain the actual hard-assignment diagnostic")
    detail=re.search(r"E_CONFLICT: clipped hard assignments (.+?) and (.+?) cannot share native coordinate ([0-9]+)(?![0-9])",message)
    if detail is None or detail[1]==detail[2] or detail[3]!=str(expected):
        _fail("D05 native rejection did not identify contradictory assignments on the enrolled coordinate")
    return expected


def _verify_character_consumption(selection,anchor,deps,pin,active,budget):
    if not isinstance(selection,dict):
        _fail("D05 actual E04 request has no final rigged K01 selection")
    operation=selection.get("operation")
    if isinstance(operation,str) and operation:
        scoped=selection
        receipt_kind="invoke"
        if anchor.get("providerOperation")!=operation or not anchor.get("providerMechanism"):
            _fail("D05 retained native geometry is not the result of the selected K01 operation")
    else:
        source=selection.get("spatialSceneSource",selection)
        scoped=source.get("handle") if isinstance(source,dict) else None
        receipt_kind="query"
        if not isinstance(scoped,dict) or scoped.get("object")!=pin["object"]:
            _fail("D05 exact K01 query selection does not name the enrolled Character object")
    if any(scoped.get(key)!=pin[key] for key in ("namespace","revision","lease")):
        _fail("D05 native source selection did not preserve the exact K01 grant and revision")
    for row in deps:
        budget.charge(work=64)
        if (isinstance(row,dict) and row.get("consumerRevision")==active["revision"]
                and row.get("caller")==active["namespace"] and row.get("leaseOperation")==receipt_kind
                and all(row.get(key)==pin[key] for key in ("namespace","revision","lease"))
                and (row.get("operation")==operation if receipt_kind=="invoke" else row.get("object")==pin["object"])):
            return
    _fail("D05 actual solve has no foreign K01 invocation or query under its exact enrolled grant")


def observe_enrolled_d05(native,anchor,motion,admission,budget):
    pins=_pins(admission["sourcePins"])
    before,after=native["receiversBefore"],native["receiversAfter"]
    manifests=[]
    for role in _ROLES:
        budget.charge(work=64)
        pin=pins[role]
        current=before.get(role,{})
        if (current!=after.get(role) or current.get("authority")!="authorized-for-observation"
                or current.get("materialized") is not True or not _sha(current.get("closureDigest"))
                or any(current.get(key)!=pin[key] for key in ("namespace","revision"))
                or current.get("signedManifestChunk")!=pin["manifestChunk"]):
            _fail("D05 enrolled original was not actually reopened under its unchanged signed authority",role=role)
        manifests.append(current["signedManifestChunk"])
    if any(anchor.get(key)!=pins["character"][key] for key in ("namespace","revision","object","bindingGeometryDigest","candidateDigest")):
        _fail("D05 translated E04 anatomy does not use the exact enrolled original K01 geometry")
    steps=native["steps"]
    solve=steps["solve"]
    active=pins["animation"]
    for clip in ("character","breathing","wind","conflicting"):
        step=steps.get("d05-attach-"+clip,{})
        attached=step.get("result")
        if (step.get("observation",{}).get("operation")!="clipAttach" or not isinstance(attached,dict)
                or attached.get("attached") is not True or attached.get("receiverUnchanged") is not True
                or any(attached.get(k)!=pins[clip][k] for k in ("namespace","revision","lease"))
                or any(attached.get("recipient",{}).get(k)!=active[k] for k in ("namespace","revision"))):
            _fail("D05 actual host did not attach the frozen owner-issued clip to the exact E04 session",role=clip)
    deps=solve["result"].get("dependencies")
    if (solve["observation"].get("operation")!="nativeInvoke" or not isinstance(deps,list)
            or any(solve["result"].get(k)!=active[k] for k in ("namespace","revision"))
            or solve["result"].get("mechanism")!=active["object"]):
        _fail("D05 K06 data must come from the actual mediated E04 solve")
    for item,role in zip(motion,("breathing","wind"),strict=True):
        pin=pins[role]
        if item.get("source",{}).get("object")!=pin["object"]:
            _fail("D05 actual consumed control uses a different original Motion object",role=role)
        calls, reads=False,False
        for row in deps:
            budget.charge(work=48)
            if (not isinstance(row,dict) or row.get("consumerRevision")!=active["revision"]
                    or row.get("caller")!=active["namespace"] or any(row.get(k)!=pin[k] for k in ("namespace","revision","lease"))):
                continue
            calls=calls or (row.get("leaseOperation")=="invoke" and row.get("operation")==pin["operation"])
            reads=reads or (row.get("leaseOperation")=="query" and row.get("object")==pin["object"])
        if not calls or not reads:
            _fail("D05 both actual foreign K06 invocation and signed profile read are required",role=role)
    adverse=steps["adverse"]
    negative=adverse["observation"]
    coordinate=_conflicting_coordinate(adverse["result"].get("message"),admission["conflictingCoordinate"])
    with MemoryOwner(budget) as transient:
        positive=transient.claim(resolve_observed(admission["positiveTemplate"],steps,budget))
        rejected=transient.claim(resolve_observed(admission["negativeTemplate"],steps,budget))
        if (solve["observation"].get("requestDigest")!=observed_fingerprint(positive,budget)
                or negative.get("actualNativeDispatch") is not True
                or negative.get("nativeRequestMethod")!="nativeInvoke"
                or negative.get("requestDigest")!=observed_fingerprint(rejected,budget)
                or negative.get("sourceNamespace")!=active["namespace"] or negative.get("sourceRevision")!=active["revision"]
                or negative.get("actualCode")!=admission["rejectionCode"]):
            _fail("D05 actual adverse dispatch is not the frozen third-clip counterfactual on the same E04")
        selected=exact_pointer(positive,"/inputs/nativeCharacterScene")
        if selected!=exact_pointer(rejected,"/inputs/nativeCharacterScene"):
            _fail("D05 actual third-source rejection substituted the enrolled Character")
        _verify_character_consumption(selected,anchor,deps,pins["character"],active,budget)
        original=exact_pointer(positive,"/inputs/motionSources")
        expanded=exact_pointer(rejected,"/inputs/motionSources")
        third=pins["conflicting"]
        accepted_mappings=exact_pointer(positive,"/inputs/nativeDynamics/motionCorrespondences")
        rejected_mappings=exact_pointer(rejected,"/inputs/nativeDynamics/motionCorrespondences")
        if (not isinstance(original,list) or len(original)!=2 or not isinstance(expanded,list)
                or expanded[:-1]!=original or len(expanded)!=3 or not isinstance(expanded[-1],dict)
                or not isinstance(accepted_mappings,list) or not isinstance(rejected_mappings,list)
                or len(rejected_mappings)!=3 or rejected_mappings[:-1]!=accepted_mappings
                or any(expanded[-1].get(k)!=third[k] for k in ("namespace","revision","lease","operation"))):
            _fail("D05 third-source conflict was not isolated to the actual independent K06 source addition")
        del positive,rejected
    return {"actualSignedManifests":manifests,"actualIndependentCharacterConsumption":True,"actualIndependentMotionInvocations":2,
            "actualConflictingCoordinate":coordinate,"exactAdverseRequestDigest":negative["requestDigest"]}


def seal_d05_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    if (compiled.get("schema")!=SCHEMA or not evidence
            or not all(isinstance(v,str) and v for v in (identity,independent_group,stratum))):
        _fail("D05 task seal needs actual authored source case and independent cohort")
    metrics={item["specification"]["metric"] for item in compiled["independent_measurements"]}
    if not isinstance(instruments,dict) or set(instruments)!=metrics:
        _fail("D05 independently signed exact evaluators must actually reopen before allocation")
    def binding(metric):
        instance=instruments[metric]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=metric:
            _fail("D05 the exact signed native evaluator is unavailable",metric=metric)
        return dict(identity=metric,owner=instance.owner,revision=instance.revision,kind="exact")
    equations=sorted(metrics-set(_METRICS.values()))
    assignments={key:binding(metric) for key,metric in _METRICS.items()}
    assignments.update({metric:binding(metric) for metric in equations})
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="E04",
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=["D05"],observables=list(_OBSERVABLES),instruments=assignments,
               annexClauses=list(annex_clauses),workedObservations={"D05":dict(_WORKED)},workedEquations=equations,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d05_measurement_input(task,frozen,observed):
    if (frozen["profile"]!="E04" or frozen["gate"]!="G06" or frozen.get("fixtures")!=["D05"]
            or frozen.get("workedObservations")!={"D05":_WORKED} or set(frozen.get("observables",()))!=set(_OBSERVABLES)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric for key,metric in _METRICS.items())
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        _fail("D05 compact qualification cannot replace separately authored acceptance")
    report=observed.conventional.get("wp04-worked-observation")
    if not isinstance(report,dict) or not isinstance(report.get("actualNativeSharedEnrollment"),dict):
        _fail("D05 frozen native instruments need actual signed and independently observed execution evidence")
    limits={key:value for key,value in task["truth"]["wp04D05Admission"].items()
            if key not in {"positiveTemplate","negativeTemplate","sourcePins"}}
    scope={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                            "fullTruthDigest":frozen["truthDigest"]},
           "truth":{"worked":task["truth"]["worked"],"wp04D05Admission":limits}}
    return scope,replace(observed,native_state={"files":observed.native_state["files"],
                                                "experiment":observed.native_state["experiment"]},
                         conventional={"wp04-worked-observation":report})
