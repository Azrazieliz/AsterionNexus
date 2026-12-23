"""Future real native fixture; no trained model or outputs are bundled/replayed."""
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
from asterion.owned.independent_package import Allocation
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_g13_learned_closure import _outputs_use_owned_parameters
from asterion.owned.wp04_g13_learned_observation import observe_learned_production, g13_frame_projection
from asterion.owned.wp04_g13_learned_qualification import (
    OUTPUT, compile_g13_learned_qualification, g13_learned_measurement_input, seal_g13_learned_task, validate_g13_learned_host, validate_g13_learned_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_independent_owned_graph_observer_rejects_connected_but_unused_weight():
    # Structural counterexample only: this is not a product model or a quality result.
    graph={"origin":"asterion-developed","inputs":{"tokens":{},"native":{}},"parameters":{"weight":{"owned_name":"linear"}},
           "outputs":{"logits":"result"},"nodes":[{"id":"observed","inputs":["tokens","native"]},
                                                  {"id":"result","inputs":["observed","weight"]}]}
    budget=Budget(max_work=100000,max_bytes=100000,max_outputs=10000)
    with Allocation(budget) as allocation:
        assert set(_outputs_use_owned_parameters(graph,budget,allocation))=={"weight"}
    adverse=deepcopy(graph)
    adverse["nodes"][1]["inputs"]=["observed"]
    with Allocation(budget) as allocation, pytest.raises(OwnedFault,match="does not actually depend"):
        _outputs_use_owned_parameters(adverse,budget,allocation)


@pytest.mark.parametrize(("profile","case_name"),[("E03","E03"),("E04","E04"),("E04","E04_MOTION")])
def test_future_actual_g13_learned_native_product_against_independent_originals(profile,case_name):
    path=os.environ.get("ASTERION_WP04_G13_"+case_name+"_COHORT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Independently enroll the actual ordinary trained producer, protected original cohort, "
            "exact instrument contract and (for E04) unfamiliar separately signed K06.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    required={"producer","original"}|({"motion","conformance"} if case_name=="E04_MOTION" else set())
    if (case.get("schema")!="asterion.wp04.g13-native-production-cohort/1"
            or not {"product_execution","independent_evaluation"}<=grants
            or set(case["files"])!=required or case["recipe"]["binding"]["profile"]!=profile):
        raise OwnedFault("execution_not_authorized","The exact G13 ordinary producer fixture belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_g13_learned_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-g13-wp04-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        files={role:ExperimentFile(Path(r["path"]),r["namespace"],r["revision"],r["profile"],r["options"])
               for role,r in case["files"].items()}
        if case_name=="E04_MOTION":
            assert "private_fixture_construction" in grants
            scratch=Path(directory)
            producer=files["producer"]
            probe=scratch/"actual-e04.asterion"
            shutil.copyfile(producer.path,probe)
            deps=[{"path":str(files[k].path.resolve(strict=True)),"revision":files[k].revision}
                  for k in ("motion","conformance")]
            assert not producer.options.get("dependencies")
            files["producer"]=ExperimentFile(probe,producer.namespace,producer.revision,producer.profile,
                {**producer.options,"edit":True,"dependencies":deps},writable_root=scratch,
                allowed_effects=frozenset({"clipAttach"}))
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_g13_learned_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        binding=validate_g13_learned_request(request,row,task["truth"])
        with NativeExperimentSession(library,files,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants) as runner:
            validate_g13_learned_host(runner,binding)
            with runner.run(request["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,request["outputObservations"]["candidate"],budget,scratch_root=Path(directory),
                    frame_projection=g13_frame_projection(binding,budget)) as decoded:
                independent=observe_learned_production(executed.native_state,decoded.records,binding,budget)
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:independent})
                scoped,observed=g13_learned_measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]
