"""Future D08 signed normal K01 editing and independent media qualification."""
from copy import deepcopy
from hashlib import sha256
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_wp04_scenarios import observe_worked_scenario, validate_worked_request
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession, exact_pointer
from asterion.owned.wp04_d08_qualification import (
    EQUATIONS,METRICS,OUTPUT,build_d08_request,d08_measurement_input,seal_d08_task,
)


def _recipe():
    owner="b54231ac-5e08-4ce4-9632-0284b56784b5"
    scope={"namespace":owner,"revision":"a"*64,"signedManifestChunk":"b"*64,"closureDigest":"c"*64}
    sources={role:owner+":d835d190-60ba-481c-8a17-635eb26059a"+str(index)
             for index,role in enumerate(("feature","attachment","mesh","clinical","clothed","profile"))}
    guard={"id":sources["profile"],"pointer":"/payload/data/character/leftShoulder/u","expected":.20,"replacement":.32}
    side={"id":sources["profile"],"pointer":"/payload/data/character/leftShoulder/side","expected":"left","replacement":"right"}
    patch={"namespace":owner,"expected_revision":scope["revision"],"targets":[
        {**entry,"authority":owner,"kind":"objects","evidence":["owner-authored"]} for entry in (guard,side)],
        "preconditions":[],"protected":{},"reconciliation":["knowledge.reconcile"],"effects":["candidate.write"],
        "retention":"retained","interpreted_intent":"same chart edit and independently defined wrong-side control"}
    return dict(sources=sources,scope=scope,owner_command="Move this shoulder mark to 0.32 on its current chart.",
                locale="en",guard=guard,mirror={"patch":patch,"error":"E_ASSERT","sidePointer":side["pointer"]},
                media={},equation_tolerances={"corrected_chart_and_barycentric":1e-8,"clinical_anchor_pixels":.01},
                export_policy={},max_input_bytes=1<<20)


def test_d08_recipe_uses_the_real_contextual_resolver_and_native_versioned_history():
    args=_recipe()
    compiled=build_d08_request(**args)
    assert {descriptor["specification"]["metric"] for descriptor in compiled["independent_measurements"]}==set(METRICS.values())|set(EQUATIONS)
    for row in compiled["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(compiled["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    request=compiled["request"]
    assert validate_worked_request(request,{"profile":"K01","fixtures":["D08"]})["fixture"]=="D08"
    candidate=request["experiments"]["candidate"]
    assert candidate["immutableReceivers"]==["original"]
    by_id={row["id"]:row for row in candidate["steps"]}
    assert by_id["resolve"]["request"]["method"]=="conversationResolve"
    assert by_id["resolve"]["request"]["selection"]["object"]["observedStep"]=="before:0"
    assert by_id["mirror"]["expectedError"]=="E_ASSERT"
    assert by_id["stage"]["request"]["patch"]=={"observedStep":"resolve","pointer":"/patch"}
    assert by_id["commit"]["request"]["patchId"]=={"observedStep":"stage","pointer":"/patchId"}
    assert by_id["after:0"]["request"]["revision"]=={"observedStep":"commit","pointer":"/revision"}
    assert by_id["d08-signed-history"]["kind"]=="d08SignedHistory"
    changed=_recipe()
    changed["mirror"]["patch"]["targets"][1]["replacement"]="left"
    with pytest.raises(OwnedFault,match="only the wrong anatomical side"):
        build_d08_request(**changed)


def _bounded_clone(original,target,limit,fingerprint,budget):
    size=original.stat().st_size
    if not 0<size<=limit:
        raise OwnedFault("resource_exhausted","D08 physical private copy exceeds its original-source grant")
    actual=sha256()
    observed=0
    with original.open("rb") as source,target.open("xb") as destination:
        while raw:=source.read(1<<20):
            observed+=len(raw)
            budget.charge(work=len(raw),output=len(raw))
            if observed>size:
                raise OwnedFault("stale_receipt","D08 exact original file changed while copied")
            actual.update(raw)
            destination.write(raw)
    if observed!=size or actual.hexdigest()!=fingerprint:
        raise OwnedFault("stale_receipt","D08 private file did not preserve the exact enrolled original bytes")


def test_actual_d08_normal_signed_character_edit_and_retained_old_current_authority():
    envelope=os.environ.get("ASTERION_WP04_D08_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent held-out original K01 and signed native evaluators for D08.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d08-native-qualification/1" or not
            {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","Actual D08 native verification belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=build_d08_request(**case["recipe"])
    evaluator=case["instrumentFile"]
    original=case["character"]
    source=ExperimentFile(Path(original["path"]),original["namespace"],original["revision"],"K01",original["options"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d08-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(source.namespace,source.revision)},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_d08_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        clone=root/"mutable-character.astk"
        _bounded_clone(source.path,clone,case["maximumPackageBytes"],case["originalByteSha256"],budget)
        edit=case["privateCurrentOptions"]
        if not edit.get("signingKeyFile"):
            raise OwnedFault("unavailable_authority","D08 actual signed private candidate edit needs the host granted canonical signer.")
        private=ExperimentFile(clone,source.namespace,source.revision,"K01",{**source.options,**edit,"edit":True},
            writable_root=root,allowed_effects=frozenset({"nativeStagePatch","nativeCommitPatch"}))
        assert validate_worked_request(task["request"],row,truth=task["truth"])["fixture"]=="D08"
        with NativeExperimentSession(library,{"original":source,"character":private},primary="character",
            grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,phase_grants=grants) as runner:
            with runner.run(task["request"]["experiments"]["candidate"]) as executed:
                report=observe_worked_scenario("D08",executed.native_state,{},budget,truth=task["truth"])
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:report})
                actual_task,actual_product=d08_measurement_input(task,row,product)
                for key in row["instruments"]:
                    metric=row["instruments"][key]["identity"]
                    actual=instruments[metric].measure(actual_task,None,actual_product,budget)
                    assert actual["verdict"]=="true" and actual["receipt"]
