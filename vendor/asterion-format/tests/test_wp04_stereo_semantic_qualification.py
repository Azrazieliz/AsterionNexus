"""Future genuinely signed ordinary E03 stereo role and independent actual GLB reimport cohort."""
from copy import deepcopy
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
from asterion.owned.wp04_stereo_semantic_qualification import (
    METRIC,OUTPUT,compile_stereo_semantic_qualification,observe_stereo_semantic,seal_stereo_semantic_task,
    stereo_semantic_measurement_input,validate_stereo_semantic_request,
)


def test_future_signed_ordinary_stereo_semantic_surface_and_native_conventional_role_reopen():
    selected=os.environ.get("ASTERION_WP04_G06_E03_STEREO_SEMANTIC_CASE")
    if not selected:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual ordinary E03 stereo capture, separate signed raw original views and the exact independent operative evaluator")
    case=json.loads(Path(selected).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-stereo-semantic-native-enrollment/1"
    grants=frozenset(case["phaseGrants"])
    assert {"product_execution","independent_evaluation"}<=grants
    compiled=compile_stereo_semantic_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    producer,original=(case["files"][role] for role in ("producer","original"))
    assert len({producer["namespace"],original["namespace"],evaluator["namespace"]})==3
    assert not any(dep["revision"]==original["revision"] for dep in producer["options"].get("dependencies",[]))
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    files={role:ExperimentFile(Path(src["path"]),src["namespace"],src["revision"],src["profile"],{**src["options"],"edit":False})
        for role,src in (("producer",producer),("original",original))}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-signed-stereo-semantic-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as evaluation:
        root=Path(directory)
        backend=SessionBackend(evaluation,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**entry,"input_roles":tuple(entry["input_roles"]),"output_roles":tuple(entry["output_roles"]),
            "effects":frozenset(entry.get("effects",()))}) for entry in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(f.namespace,f.revision) for f in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_stereo_semantic_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        cohort=validate_stereo_semantic_request(request,row,task["truth"])
        assert row["profile"]=="E03" and row["observables"]==["held_out_views"]
        with NativeExperimentSession(library,files,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,
                phase_grants=grants,capture_root=root) as runner:
            with runner.run(request["experiments"]["candidate"]) as native, observe_outputs(native,request["outputObservations"]["candidate"],
                    budget,scratch_root=root) as observed:
                witness=observe_stereo_semantic(native.native_state,observed.records,cohort,budget)
                assert witness["actualHeldOutOrigins"]>=2 and len(witness["actualHeldOutRoles"])>=2
                assert witness["actualNativeReopenedSemanticFaces"]>0 and witness["taxonomyAuthority"] is False
                product=ObservedProduct(native.profile,native.native_state,native.outputs,native.receipts,{OUTPUT:witness})
                scoped,readback=stereo_semantic_measurement_input(task,row,product)
                signed=instruments[METRIC].measure(scoped,None,readback,budget)
                assert signed["verdict"]=="true" and signed["receipt"]
                # Change only one decoded role in a distinct untrusted copy:
                # actual binary face incidence and registered owner digest are unchanged.
                forged={**observed.records["semantic-glb"],"decoded":{**observed.records["semantic-glb"]["decoded"]}}
                document=deepcopy(forged["decoded"]["document"])
                document["extras"]["asterionStereoObservedRegions"]["faceLabels"][0]="wrong-heldout-region"
                forged["decoded"]["document"]=document
                with pytest.raises(OwnedFault,match="oriented uint32 surface"):
                    observe_stereo_semantic(native.native_state,{**observed.records,"semantic-glb":forged},cohort,budget)
