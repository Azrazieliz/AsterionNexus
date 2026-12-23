"""Future signed ordinary short E04 cohort; no mock source or generated truth."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.wp04_short_layer_qualification import (
    BIND,LIVE,OUTPUT,compile_short_layer,frame_projection,measurement_input,observe,seal,validate_host,validate_request,
)


def test_future_actual_short_signed_layer_reveals_from_untouched_originals_and_protects_source():
    path=os.environ.get("ASTERION_WP04_G05_SHORT_LAYER_ENROLLMENT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual short E04 rest-material models, separately clipped original plate and Motion, and signed hidden/reveal original frames.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case["phaseGrants"])
    assert case["schema"]=="asterion.wp04.g05-short-layer-native-enrollment/1"
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=grants
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_short_layer(**case["recipe"])
    frozen,evaluator=case["files"],case["instrumentFile"]
    assert set(frozen)==set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="native-short-layer-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch=Path(directory)
        producer=frozen["animation"]
        target=scratch/"actual-E04.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"],target)
        files={role:ExperimentFile(Path(f["path"]),f["namespace"],f["revision"],f["profile"],f["opening"])
               for role,f in frozen.items() if role!="animation"}
        dependencies=[{"path":frozen[k]["path"],"revision":frozen[k]["revision"]} for k in ("plate","motion","conformance")]
        files["animation"]=ExperimentFile(target,producer["namespace"],producer["revision"],"E04",
            {**producer["opening"],"dependencies":dependencies},writable_root=scratch,allowed_effects=frozenset({"clipAttach"}))
        backend=SessionBackend(independent,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
            "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(f.namespace,f.revision) for f in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal(compiled,**case["allocation"],instruments=instruments,budget=budget)
        req=task["request"]
        binding=validate_request(req,row,task["truth"])
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants,capture_root=scratch) as runner:
            validate_host(runner,binding)
            with runner.run(req["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,req["outputObservations"]["candidate"],budget,scratch_root=scratch,
                    frame_projection=frame_projection(binding,budget)) as decoded:
                measured=observe(executed.native_state,decoded.records,binding,budget)
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:measured})
                scoped,observed=measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]

                forged=deepcopy(executed.native_state)
                forged["steps"]["produce"]["observation"]["nativeOperation"]="produce/not-the-selected-operation"
                with pytest.raises(OwnedFault,match="actual ordinary native E04 dispatch"):
                    observe(forged,decoded.records,binding,budget)

                forged=deepcopy(decoded.records[LIVE])
                forged["decoded"]["frames"][0]["shortLayerObservation"]["protected"]="0"*64
                with pytest.raises(OwnedFault,match="altered protected original paint"):
                    observe(executed.native_state,{**decoded.records,LIVE:forged},binding,budget)

                row=next(row for row in binding["heldout"] if any(probe["visible"] for probe in row["probes"]))
                probe=next(probe for probe in row["probes"] if probe["visible"])
                forged=deepcopy(executed.native_state)
                produced=forged["steps"]["produce"]["result"]["result"]
                construction,=(entry["payload"] for entry in produced["objects"] if entry["id"]==produced["construction"])
                reveal,=(w for w in construction["nativeRaster"]["frameProvenance"][row["frame"]]["revealedMaterialWitnesses"]
                         if w["pixelIndex"]==probe["pixelIndex"])
                reveal["separatelyConditionedLayerCandidate"]=False
                with pytest.raises(OwnedFault,match="separately conditioned reveal"):
                    observe(forged,decoded.records,binding,budget)
