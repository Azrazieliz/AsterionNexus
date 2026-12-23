"""Future signed G06 nested joint motion; no external evidence is manufactured.

Requires adopted acquisitions, private evaluation ownership and execution grants.
Actual E04 APNG and standard re-import must agree with separate stereo originals.
"""
from copy import deepcopy
from dataclasses import replace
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
from asterion.owned.wp04_nested_orientation_qualification import (
    BIND, LIVE, OBSERVABLES, OUTPUT, _metric, compile_nested_orientation, frame_projection, measurement_input,
    observe, seal, validate_host, validate_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_actual_nested_k06_quaternion_clocks_with_untouched_stereo_and_edited_glb():
    enrollment = os.environ.get("ASTERION_WP04_G06_NESTED_ORIENTATION_ENROLLMENT")
    if not enrollment:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll signed K01, two independently acquired parent/child K06s, ordinary E04 and untouched calibrated stereo PNGs.")
    case = json.loads(Path(enrollment).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-nested-local-orientation-enrollment/1"
    grants = frozenset(case["phaseGrants"])
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=grants
    library = NativeLibrary(case["nativeLibrary"])
    budget = Budget(**case["observationBudget"])
    compiled = compile_nested_orientation(**case["recipe"])
    frozen, evaluator = case["files"], case["instrumentFile"]
    assert set(frozen)==set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="nested-k01-orientation-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch = Path(directory)
        producer = frozen["producer"]
        target = scratch/"ordinary-E04.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"],target)
        files = {role:ExperimentFile(Path(f["path"]),f["namespace"],f["revision"],f["profile"],f["opening"])
                 for role,f in frozen.items() if role!="producer"}
        dependencies = [{"path":frozen[role]["path"],"revision":frozen[role]["revision"]} for role in ("character","parent","child","conformance")]
        files["producer"] = ExperimentFile(target,producer["namespace"],producer["revision"],"E04",
            {**producer["opening"],"dependencies":dependencies},writable_root=scratch,allowed_effects=frozenset({"clipAttach"}))
        backend = SessionBackend(independent,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers = tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
            "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle = NativeHandle(**evaluator["profileHandle"])
        context = backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments = bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(f.namespace,f.revision) for f in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task = seal(compiled,**case["allocation"],instruments=instruments,budget=budget)
        req = task["request"]
        binding = validate_request(req,row,task["truth"])
        with NativeExperimentSession(library,files,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants,capture_root=scratch) as runner:
            validate_host(runner,binding)
            with runner.run(req["experiments"]["candidate"]) as actual, observe_outputs(
                    actual,req["outputObservations"]["candidate"],budget,scratch_root=scratch,
                    frame_projection=frame_projection(binding,budget,actual.native_state)) as decoded:
                summary = observe(actual,decoded.records,budget,binding)
                assert summary["offKnot"] >= 1
                product = ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:summary})
                task_input,readback = measurement_input(task,row,product)
                for key in OBSERVABLES:
                    decision = instruments[_metric(key)].measure(task_input,None,readback,budget)
                    assert decision["verdict"]=="true" and decision["receipt"]

                assert summary["independentEditApplied"] is True

                forged = deepcopy(decoded.records[LIVE])
                pixels = forged["decoded"]["frames"][binding["originalPairs"][0]["frame"]]
                pixels["probePixels"][1][0] ^= 0x80
                with pytest.raises(OwnedFault,match="unchanged material role"):
                    observe(actual,{**decoded.records,LIVE:forged},budget,binding)

                # Valid published bytes cannot hide a retained E04 child
                # that dropped its parent or copied a different owner's clock.
                forged = deepcopy(actual.native_state)
                result = forged["steps"]["playback"]["result"]["result"]
                construction, = (r["payload"] for r in result["objects"] if r["id"]==result["construction"])
                construction["scene"]["timeline"]["channels"][1]["times"] = construction["scene"]["timeline"]["channels"][0]["times"]
                with pytest.raises(OwnedFault,match="source knots"):
                    observe(replace(actual,native_state=forged),decoded.records,budget,binding)
