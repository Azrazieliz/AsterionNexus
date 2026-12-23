"""Future D29 source regressions and explicitly enrolled native qualification."""
from copy import deepcopy
import json
import os
import shutil
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession, exact_pointer
from asterion.owned.wp04_d29_equipment_qualification import (
    EQUATION, METRICS, OUTPUT, compile_equipment_qualification, equipment_measurement_input,
    observe_equipment_enrollment, seal_equipment_task,
)
from asterion.owned.wp04_equipment_view_observation import observe_equipment_views, validate_equipment_request
from asterion.owned.wp04_d29_equipment_edit import (
    ROLE as EDITABLE, METRIC as EDIT_METRIC, admit_resolved_patch, observe_equipment_edit,
)


def _staged_recipe():
    owner="293ef409-0774-426e-b38e-e2f83054d12d"
    ids=["e0f55c56-e299-4db4-b0cc-a53a5119960"+str(i) for i in range(1,7)]
    originals={case:{role:{"identity":owner+":"+ids[index*3+n],"payloadSha256":str(index*3+n+1)*64}
                     for n,role in enumerate(("card","plate","mesh"))} for index,case in enumerate(("first","second"))}
    return dict(card_pointers=["/sections/2/cards/4/id","/sections/2/cards/5/id"],
        picks={"first":[100,100,30,30],"second":[100,100,50,50]},
        image_picks={"first":[100,100,20,20],"second":[100,100,50,40]},
        source={"namespace":owner,"revision":"a"*64,"signedManifestChunk":"b"*64,"closureDigest":"c"*64,"objects":originals},
        views={case:{"feature":case,**{role:[100,100,[21,63,69,255]] for role in ("palette","plate","mesh","orbit")}}
               for case in ("first","second")},export_policy={},max_input_bytes=1<<20)


def test_d29_exact_recipe_stage_uses_actual_selected_originals_and_a_native_scope_failure():
    recipe=_staged_recipe()
    compiled=compile_equipment_qualification(**recipe)
    assert {descriptor["specification"]["metric"] for descriptor in compiled["independent_measurements"]}==set(METRICS.values())|{EQUATION}
    assert set(compiled["truth"]["worked"]["D29"])=={"independent_equipment_assets"}
    for row in compiled["independent_measurements"]:
        spec=row["specification"]
        subtree=exact_pointer(compiled["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(subtree,check["truth"]) is not None
    request=compiled["request"]
    frozen={"fixtures":["D29"],"profile":"K01"}
    assert validate_equipment_request(request,frozen,expected_binding=True)
    by_id={row["id"]:row for row in request["experiments"]["candidate"]["steps"]}
    adverse=by_id["d29-crossed-plate"]
    assert adverse["expectedError"]=="E_SCOPE"
    assert adverse["request"]["object"]==by_id["d29-signed-originals"]["objects"]["first"]["plate"]
    assert adverse["request"]["pairedAsset"]==by_id["d29-signed-originals"]["objects"]["second"]["card"]
    assert all(row["kind"] in {"request","captureFrame","d29SignedEquipment"} for row in by_id.values())
    modified=deepcopy(request)
    modified["experiments"]["candidate"]["steps"][-1]["objects"]["second"]["mesh"]=recipe["source"]["objects"]["second"]["mesh"]["identity"]
    with pytest.raises(OwnedFault,match="sequence was replaced"):
        validate_equipment_request(modified,frozen,expected_binding=True)


def test_d29_exact_editor_requires_genuine_native_resolution_before_any_authoritative_commit():
    arguments=_staged_recipe()
    target=arguments["source"]["objects"]["second"]["card"]["identity"]
    change={"id":target,"pointer":"/payload/data/character/independentEquipment/0/outline",
            "expected":"old","replacement":"new"}
    arguments.update(editing={"utterance":"Mark this edge with the new outline.","locale":"en",
                              "meshPick":[500,500,40,50],"platePick":[120,140,21,30]},
                     edit_truth={"patchChanges":[change],"afterFeatureLinks":{},"afterPlatePoint":[21,30],
                                 "editedProbes":{k:[100,100,[0,100,170,255]] for k in ("plate","palette","mesh")}})
    checked=compile_equipment_qualification(**arguments)
    stage={row["id"]:row for row in checked["request"]["experiments"]["candidate"]["steps"]}
    assert stage["d29-edit-resolve"]["request"]["method"]=="conversationResolve"
    assert "patch" not in stage["d29-edit-resolve"]["request"]
    assert stage["d29-edit-commit"]["kind"]=="d29CommitPrivateEdit"
    assert stage["d29-edit-commit"]["request"]["patch"]["observedStep"]=="d29-edit-resolve"
    assert any(row["specification"]["metric"]==EDIT_METRIC for row in checked["independent_measurements"])
    budget=Budget(1<<24,1<<24,1<<24)
    source=arguments["source"]
    request={"method":"conversationCommit","resolution":"exact-resolve",
        "patch":{"namespace":source["namespace"],"expected_revision":source["revision"],"reconciliation":["knowledge.reconcile"],
                 "targets":[{**change,"kind":"objects","authority":source["namespace"]}]}}
    admit_resolved_patch(request,[change],source["namespace"],source["revision"],budget)
    request["patch"]["targets"][0]["id"]=source["objects"]["first"]["card"]["identity"]
    with pytest.raises(OwnedFault,match="unrelated or unexpected actual edit"):
        admit_resolved_patch(request,[change],source["namespace"],source["revision"],budget)


def test_successful_d29_two_exact_signed_cards_on_actual_native_host_with_independent_instruments():
    envelope=os.environ.get("ASTERION_WP04_D29_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze two populated K01 equipment assets, independent original views, and exact signed evaluators for D29.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d29-native-qualification/1" or not
            {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","Actual D29 native verification belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_equipment_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    original=case["character"]
    source=ExperimentFile(Path(original["path"]),original["namespace"],original["revision"],"K01",original["options"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d29-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(source.namespace,source.revision)},budget=budget,read_bytes=evaluator["independentReadBytes"])
        files={"character":source}
        if compiled["request"].get("wp04EquipmentEdit"):
            edit_options=case.get("privateCharacterEditOptions")
            if not isinstance(edit_options,dict) or not edit_options.get("signingKeyFile"):
                raise OwnedFault("unavailable_authority","Actual D29 editing requires a host-granted disposable K01 signer.")
            clone=Path(directory)/"editable-character.astk"
            shutil.copyfile(source.path,clone)
            files[EDITABLE]=ExperimentFile(clone,source.namespace,source.revision,"K01",
                {**source.options,**edit_options,"edit":True},writable_root=Path(directory),
                allowed_effects=frozenset({"conversationCommit"}))
        row,task=seal_equipment_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        assert validate_equipment_request(task["request"],row,expected_binding=True)
        with NativeExperimentSession(library,files,primary="character",
                grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,phase_grants=grants,
                capture_root=Path(directory)) as runner:
            with runner.run(task["request"]["experiments"]["candidate"]) as executed, observe_outputs(
                    executed, task["request"]["outputObservations"]["candidate"],budget,scratch_root=directory) as decoded:
                report=observe_equipment_views(executed.native_state,decoded.records,task["truth"]["wp04EquipmentViews"],budget)
                enrolled=observe_equipment_enrollment(executed.native_state,report,task["truth"]["wp04EquipmentEnrollment"])
                if EDITABLE in files:
                    enrolled["actualConversationalEdit"]=observe_equipment_edit(executed.native_state,decoded.records,
                        task["truth"]["wp04EquipmentEditTruth"],enrolled,task["truth"]["wp04EquipmentViews"],budget)
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:enrolled})
                actual_task,actual_product=equipment_measurement_input(task,row,product)
                for key in row["instruments"]:
                    metric=row["instruments"][key]["identity"]
                    actual=instruments[metric].measure(actual_task,None,actual_product,budget)
                    assert actual["verdict"]=="true" and actual["receipt"]
