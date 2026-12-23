"""Future genuine G02 source-owned frozen geometry and sparse garment reuse in clean signed receivers."""
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.contracts import Budget,NativeHandle,Offer,OwnedFault
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.wp04_g02_retained_character import (
    METRICS,OUTPUT,ROLES,compile_retained_character_qualification,observe_retained_character,
    retained_character_measurement_input,seal_retained_character_task,validate_retained_character_request,
)


def test_future_g02_actual_frozen_geometry_and_original_partial_garment_are_clipped_without_receiver_retraining():
    selected=os.environ.get("ASTERION_WP04_G02_RETAINED_CHARACTER_CASE")
    if not selected:
        raise OwnedFault("unacquired_acceptance_case","Enroll measured geometry-only K01, observed garment, clean signed recipients and held-out original poses")
    case=json.loads(Path(selected).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g02-retained-character-native-enrollment/1"
    grants=frozenset(case["phaseGrants"])
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=grants
    compiled=compile_retained_character_qualification(**case["recipe"])
    independent=case["instrumentFile"]
    inputs=case["files"]
    assert set(inputs)==ROLES and len({row["namespace"] for row in inputs.values()}|{independent["namespace"]})==len(ROLES)+1
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-signed-g02-native-character-") as tmp, library.open(
            independent["path"],**{**independent["openOptions"],"revision":independent["revision"],"edit":False}) as owner:
        root=Path(tmp);roles={}
        for role,data in inputs.items():
            dock=Path(data["path"])
            mutable=role in ("geometry","animation")
            if mutable:
                local=root/(role+".asterion")
                copied=0
                with dock.open("rb") as src, local.open("xb") as dst:
                    while raw:=src.read(1<<20):
                        copied+=len(raw)
                        assert copied<=case["maximumClosureBytes"]
                        budget.charge(work=len(raw),output=len(raw))
                        dst.write(raw)
                dock=local
            roles[role]=ExperimentFile(dock,data["namespace"],data["revision"],data["profile"],{**data["options"],"edit":False},
                writable_root=root if mutable else None,allowed_effects=frozenset({"clipAttach"} if mutable else ()))
        backend=SessionBackend(owner,expected_namespace=independent["namespace"],expected_revision=independent["revision"])
        offers=tuple(Offer(**{**p,"input_roles":tuple(p["input_roles"]),"output_roles":tuple(p["output_roles"]),
            "effects":frozenset(p.get("effects",()))}) for p in independent["offers"])
        handle=NativeHandle(**independent["profileHandle"])
        context=backend.context(pins={independent["namespace"]:independent["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=independent["path"],trust=independent["openOptions"],
            candidates={(f.namespace,f.revision) for f in roles.values()},budget=budget,read_bytes=independent["independentReadBytes"])
        row,task=seal_retained_character_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        cohort=validate_retained_character_request(request,row,task["truth"])
        with NativeExperimentSession(library,roles,primary="character",grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,
                phase_grants=grants,capture_root=root) as runner:
            with runner.run(request["experiments"]["candidate"]) as native, observe_outputs(
                    native,request["outputObservations"]["candidate"],budget,scratch_root=root) as conventional:
                actual=observe_retained_character(native.native_state,conventional.records,cohort,budget)
                assert actual["actualFrozenConventionalFaces"] and actual["actualObservedGarmentFaces"]
                assert actual["actualPairedOriginalPoseCount"]>=2 and actual["actualCleanReceivers"]==2
                projected=ObservedProduct(native.profile,native.native_state,native.outputs,native.receipts,{OUTPUT:actual})
                scoped,observed=retained_character_measurement_input(task,row,projected)
                for metric in METRICS.values():
                    verdict=instruments[metric].measure(scoped,None,observed,budget)
                    assert verdict["verdict"]=="true" and verdict["receipt"]
    # Challenging a consumer authorization must not require opening a replacement or held-out authority.
    altered=json.loads(json.dumps(case["recipe"]))
    changed=altered["binding"]["attachments"]["animation"]["policy"]["bindings"]["character.element.measured"]
    changed["evaluatorNamespace"]=inputs["character"]["namespace"]
    with pytest.raises(OwnedFault,match="separately signed admitted conformance"):
        compile_retained_character_qualification(**altered)
