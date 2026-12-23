"""D29 native K01 equipment interaction and independent signed-source enrollment."""
from copy import deepcopy
from dataclasses import replace
import time

from .checkpoint19_worked_fixtures import compile_worked_fixture
from .conformance import NativeIndependentInstrument
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .independent_package import IndependentPackageReader, Limits
from .native_evaluation import observed_fingerprint
from .wp04_equipment_view_observation import decoded_comparison, equipment_observation_steps
from .wp04_d29_equipment_edit import (
    OBSERVABLE as EDIT_OBSERVABLE, METRIC as EDIT_METRIC, WORKED as EDIT_WORKED,
    equipment_edit_steps, validate_edit_truth,
)

SCHEMA="asterion.wp04.d29-equipment-qualification/1"
OUTPUT="wp04-d29-equipment-observation"
ROOT="/conventional/"+OUTPUT
CASES=("first","second")
ROLES=("card","plate","mesh")
WORKED={"equipment_content_selection":"actual_effects","per_plate_palette":"contextual_changes",
        "decoded_comparison":"actual_effects"}
METRICS={key:"G17/D29/K01/"+key for key in WORKED.values()}
EQUATION="D29/independent_equipment_assets"


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D29 K01 equipment: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _validate_sources(source):
    if (not isinstance(source,dict) or set(source)!={"namespace","revision","signedManifestChunk","closureDigest","objects"}
            or not isinstance(source["namespace"],str) or not source["namespace"]
            or not all(_sha(source[key]) for key in ("revision","signedManifestChunk","closureDigest"))
            or not isinstance(source["objects"],dict) or set(source["objects"])!=set(CASES)):
        _fail("a preregistered exact signed Character closure and two independent object triples are required")
    identities=set()
    for case in CASES:
        group=source["objects"][case]
        if not isinstance(group,dict) or set(group)!=set(ROLES):
            _fail("each exact atlas card requires a separate original plate and original mesh")
        for role in ROLES:
            row=group[role]
            if (not isinstance(row,dict) or set(row)!={"identity","payloadSha256"}
                    or not isinstance(row["identity"],str) or not row["identity"].startswith(source["namespace"]+":")
                    or row["identity"] in identities or not _sha(row["payloadSha256"])):
                _fail("actual signed original selections must be six individually pinned semantic objects")
            identities.add(row["identity"])


def read_equipment_originals(path,file,revision,objects,budget,read_bytes,deadline):
    """Independently reopen the exact live selections from the trusted package."""
    if (file.profile!="K01" or not isinstance(objects,dict) or set(objects)!=set(CASES)
            or any(not isinstance(group,dict) or set(group)!=set(ROLES) for group in objects.values())):
        _fail("signed original read escaped the actual granted Character role")
    with path.open("rb") as stream, IndependentPackageReader(stream,budget,revision=revision,
            trusted_keys=file.options["trustedKeys"],revoked_keys=file.options.get("revokedKeys",()),
            minimum_epoch=file.options.get("minimumEpochs",{}),
            limits=Limits(read_bytes=read_bytes,closure_bytes=read_bytes)) as reader:
        report=reader.report()
        if (report["authority"]!="authorized-for-observation" or report["profile"]!="K01"
                or report["revision"]!=revision or report["namespace"]!=file.namespace):
            _fail("the independent reader did not reopen the exact trusted K01 revision")
        observations={}
        for case in CASES:
            out=observations[case]={}
            for role in ROLES:
                if time.monotonic()>=deadline:
                    raise OwnedFault("resource_exhausted","D29 signed source read exceeded its wall grant")
                identity=objects[case][role]
                with reader.semantic_record("objects",identity,with_payload_digest=True) as selected:
                    if selected is None:
                        _fail("a live card selection points at an absent signed original object")
                    _,digest=selected
                    out[role]={"identity":identity,"payloadSha256":digest}
        reader.unchanged_source()
    return {key:report[key] for key in ("namespace","revision","signedManifestChunk")} | {"objects":observations}


def _metric(identity,path,expected_path,policy,max_input_bytes,*,additional=()):
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
            "actual":ROOT,"truth":"/wp04EquipmentEnrollment","maximumElements":4096,"maximumChecks":2+len(additional),"maximumLoss":0,
            "checks":[{"actual":path,"truth":"/"+expected_path,"relation":"equal"},
                      {"actual":"/signedOriginals","truth":"/source","relation":"equal"},*additional],
            "observationScope":"D29 independently selected, decoded and reopened K01 equipment only; not full G17"}}
    compile_instrument(descriptor)
    return descriptor


def compile_equipment_qualification(*,card_pointers,picks,image_picks,source,views,export_policy,max_input_bytes,
                                    editing=None,edit_truth=None):
    _validate_sources(source)
    if not isinstance(views,dict) or set(views)!=set(CASES):
        _fail("independent held-out calibrated equipment views are required")
    expected=[]
    for case in CASES:
        group=views[case]
        probes=("palette","plate","mesh","orbit")
        if (not isinstance(group,dict) or not isinstance(group.get("feature"),str) or not group["feature"]
                or any(not isinstance(group.get(field),list) or len(group[field])!=3 or
                       not isinstance(group[field][2],list) or len(group[field][2])!=4 for field in probes)):
            _fail("a frozen independent plate/mesh and physical feature witness is absent")
        expected.append({role:source["objects"][case][role]["identity"] for role in ROLES} | {
            "feature":group["feature"],**{field+"RGBA":group[field][2] for field in ("palette","plate","mesh","orbit")}})
    truth={"wp04EquipmentViews":deepcopy(views),"wp04EquipmentEnrollment":{
        "source":deepcopy(source),"selected":expected,"palettes":[item["paletteRGBA"] for item in expected],
        "decodedComparison":[decoded_comparison(case, {role:deepcopy(views[case][role][2])
            for role in ("plate","palette","mesh","orbit")}) for case in CASES]}}
    steps,readers=equipment_observation_steps(card_pointers,picks,image_picks,signed_originals=True)
    request={"wp04Qualification":SCHEMA,"wp04EquipmentObservation":{"cardPointers":deepcopy(card_pointers),
        "picks":deepcopy(picks),"imagePicks":deepcopy(image_picks),"signedOriginals":True},
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":["character"],"steps":steps}},
        "outputObservations":{"candidate":readers}}
    independent=[_metric(METRICS["actual_effects"],"/equipment_content_selection","selected",export_policy,max_input_bytes,
        additional=[{"actual":"/decoded_comparison","truth":"/decodedComparison","relation":"equal"}]),
        _metric(METRICS["contextual_changes"],"/per_plate_palette","palettes",export_policy,max_input_bytes)]
    if (editing is None)!=(edit_truth is None):
        _fail("an actual ordinary edit request and independent edit truth must both be enrolled")
    if editing is not None:
        validate_edit_truth(edit_truth)
        if not isinstance(editing,dict) or set(editing)!={"utterance","locale","meshPick","platePick"}:
            _fail("a preregistered ordinary contextual language command with exact edit readback is required")
        binding={**deepcopy(editing),"patchGuard":deepcopy(edit_truth["patchChanges"])}
        edit, edit_readers=equipment_edit_steps(binding)
        steps.extend(edit)
        readers.update(edit_readers)
        request["wp04EquipmentEdit"]=binding
        truth["wp04EquipmentEditTruth"]=deepcopy(edit_truth)
        truth["wp04EquipmentEnrollment"]["edited"]={
            "fields":sorted(deepcopy(edit_truth["patchChanges"]),key=lambda row:(row["id"],row["pointer"])),
            "changedPixels":{role:probe[2] for role,probe in edit_truth["editedProbes"].items()}}
        independent.append(_metric(EDIT_METRIC,"/actualConversationalEdit/actualFields","edited/fields",export_policy,max_input_bytes,
                                   additional=[{"actual":"/actualConversationalEdit/actualChangedPixels",
                                                "truth":"/edited/changedPixels","relation":"equal"}]))
    equation=compile_worked_fixture("D29",selectors={"independent_equipment_assets":ROOT+"/independent_equipment_assets",
        "required_knowledge_executable_counts":ROOT+"/required_knowledge_executable_counts"},
        tolerances={"independent_equipment_assets":0,"required_knowledge_executable_counts":0},export_policy=export_policy,
        max_input_bytes=max_input_bytes,maximum_elements=64,maximum_checks=2)
    independent += [item for item in equation["independent_measurements"] if item["specification"]["metric"]==EQUATION]
    # The complete-profile count needs a separate actual scenario; not shipped as part of this Character-only recipe.
    truth["worked"]={"D29":{"independent_equipment_assets":equation["protectedTruth"]["worked"]["D29"]["independent_equipment_assets"]}}
    return {"schema":SCHEMA,"request":request,"truth":truth,"independent_measurements":independent}


def observe_equipment_enrollment(native,report,truth):
    _validate_sources(truth.get("source"))
    before=native["receiversBefore"]["character"]
    original=native["steps"]["d29-signed-originals"]
    if (before["authority"]!="authorized-for-observation" or before["materialized"] is not True
            or original["observation"].get("operation")!="independent_signed_equipment_objects"
            or any(before[key]!=original["result"][key] for key in ("namespace","revision","signedManifestChunk"))):
        _fail("live native selection and independent original signatures do not share the authenticated Character scope")
    signed=original["result"]|{"closureDigest":before["closureDigest"]}
    if signed!=truth["source"]:
        _fail("independent signed originals differ from frozen original evidence")
    for case,selected in zip(CASES,report["equipment_content_selection"],strict=True):
        if any(selected[role]!=signed["objects"][case][role]["identity"] for role in ROLES):
            _fail("decoded view is not bound to the signed original card and both exact child representations")
    steps=native["steps"]
    adverse=steps["d29-crossed-plate"]
    observation=adverse["observation"]
    def stable_state(value):
        return {key:item for key,item in value.items() if key not in {"receipt","budget"}}
    if (adverse["result"].get("actualError")!="E_SCOPE" or observation.get("actualNativeDispatch") is not True
            or observation.get("nativeRequestMethod")!="imagePick" or observation.get("sourceNamespace")!=signed["namespace"]
            or observation.get("sourceRevision")!=signed["revision"] or not _sha(observation.get("requestDigest"))
            or stable_state(steps["d29-after-crossed-plate"]["result"])!=stable_state(steps["d29-second-state"]["result"])):
        _fail("the real cross-card alias was not rejected by native scope without changing the existing selection")
    return report|{"signedOriginals":signed,"rejectedNativeCrossedPlate":observation["requestDigest"]}


def _requirements(request):
    edit=request.get("wp04EquipmentEdit") is not None
    worked=dict(WORKED)|({EDIT_WORKED:EDIT_OBSERVABLE} if edit else {})
    measurements=dict(METRICS)|({EDIT_OBSERVABLE:EDIT_METRIC} if edit else {})
    return worked,measurements


def seal_equipment_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    worked,measurements=_requirements(compiled.get("request",{}))
    metrics=set(measurements.values())|{EQUATION}
    if (compiled.get("schema")!=SCHEMA or not evidence
            or not all(isinstance(value,str) and value for value in (identity,independent_group,stratum))
            or set(instruments)!=metrics):
        _fail("all assigned separate actual signed independent measurements must be enrolled")
    def binding(metric):
        instance=instruments[metric]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=metric:
            _fail("exact signed independent evaluator is absent")
        return {"identity":metric,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="K01",
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G17",fixtures=["D29"],observables=list(measurements),
               instruments={key:binding(metric) for key,metric in (measurements|{EQUATION:EQUATION}).items()},
               annexClauses=list(annex_clauses),workedObservations={"D29":worked},workedEquations=[EQUATION],
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def equipment_measurement_input(task,frozen,observed):
    worked,measurements=_requirements(task["request"])
    if (frozen["profile"]!="K01" or frozen["gate"]!="G17" or frozen.get("fixtures")!=["D29"]
            or frozen.get("workedObservations")!={"D29":worked} or frozen.get("workedEquations")!=[EQUATION]
            or set(frozen.get("observables",()))!=set(measurements)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric or
                   frozen["instruments"][key]["kind"]!="exact" for key,metric in (measurements|{EQUATION:EQUATION}).items())):
        _fail("narrow K01 equipment qualification cannot replace other D29 or G17 obligations")
    report=observed.conventional.get(OUTPUT)
    if (not isinstance(report,dict) or not report.get("signedOriginals") or not report.get("rejectedNativeCrossedPlate")
            or not isinstance(report.get("decoded_comparison"),list) or len(report["decoded_comparison"])!=len(CASES)
            or (EDIT_OBSERVABLE in measurements and not report.get("actualConversationalEdit"))):
        _fail("signed independent instruments require the native and independently decoded end-to-end report")
    scoped={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                             "fullTruthDigest":frozen["truthDigest"]},
            "truth":{key:task["truth"][key] for key in ("worked","wp04EquipmentEnrollment")}}
    compact=replace(observed,native_state={key:observed.native_state[key] for key in ("files","experiment")},
                    conventional={OUTPUT:report})
    return scoped,compact
