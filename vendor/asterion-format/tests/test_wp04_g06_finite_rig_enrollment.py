"""Future independently signed K01/K06/ordinary E04 stereo and APNG cohort.

Enrol actual adopted Character and Motion profiles and untouched signed PNG
captures, not produced candidate images. Each raw original stores its signed
capture descriptor beside its resource handle, and its calibrated projective
matrix uses pixel centres. No build/execution is required to author this file.
"""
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
from asterion.owned.wp04_finite_rig_qualification import (
    BIND, LIVE, OBSERVABLES, OUTPUT, _metric, compile_finite_rig, frame_projection, measurement_input,
    observe, seal, validate_host, validate_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


@pytest.mark.parametrize(("environment","mode"),[
    ("ASTERION_WP04_G06_SIGNED_FINITE_RIG_ENROLLMENT","fixed-root"),
    ("ASTERION_WP04_G06_SIGNED_STATIONARY_CHAIN_ENROLLMENT","stationary-world"),
])
def test_future_actual_finite_k06_hinge_poses_independent_k01_skin_under_untouched_stereo(environment,mode):
    enrollment = os.environ.get(environment)
    if not enrollment:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll signed independently fitted K01, independent original K06 root Motion, ordinary E04 and untouched calibrated stereo PNGs.")
    case = json.loads(Path(enrollment).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-signed-skin-finite-enrollment/1"
    grants = frozenset(case["phaseGrants"])
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=grants
    library = NativeLibrary(case["nativeLibrary"])
    budget = Budget(**case["observationBudget"])
    compiled = compile_finite_rig(**case["recipe"])
    assert compiled["truth"][BIND]["motion"].get("mode","fixed-root")==mode
    frozen, evaluator = case["files"], case["instrumentFile"]
    assert set(frozen)==set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="signed-k01-finite-rig-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch = Path(directory)
        producer = frozen["producer"]
        target = scratch/"ordinary-E04.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"],target)
        files = {role:ExperimentFile(Path(f["path"]),f["namespace"],f["revision"],f["profile"],f["opening"])
                 for role,f in frozen.items() if role!="producer"}
        dependencies = [{"path":frozen[role]["path"],"revision":frozen[role]["revision"]} for role in ("character","motion","conformance")]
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
                summary = observe(actual.native_state,decoded.records,budget,binding)
                assert summary["offKnot"] >= 1
                product = ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:summary})
                task_input,readback = measurement_input(task,row,product)
                for key in OBSERVABLES:
                    decision = instruments[_metric(key,mode)].measure(task_input,None,readback,budget)
                    assert decision["verdict"]=="true" and decision["receipt"]

                # A plausible animator pose and unchanged PNG byte digests
                # cannot stand in for the actual independently reopened pixel.
                forged = deepcopy(decoded.records[LIVE])
                pixels = forged["decoded"]["frames"][binding["originalPairs"][0]["frame"]]
                pixels["posedSurfacePixel"][0] ^= 0x80
                with pytest.raises(OwnedFault,match="indexed skin fragment"):
                    observe(actual.native_state,{**decoded.records,LIVE:forged},budget,binding)

                # Valid joint states and conventional pictures cannot conceal
                # mutation of actual original retained inverse-bind data.
                forged = deepcopy(actual.native_state)
                result = forged["steps"]["playback"]["result"]["result"]
                construction, = (r["payload"] for r in result["objects"] if r["id"]==result["construction"])
                construction["scene"]["inverse_bind_matrices"][0][0][3] += 0.125
                with pytest.raises(OwnedFault,match="original K01-signed skin"):
                    observe(forged,decoded.records,budget,binding)

                # An exact original media hash alone cannot enroll a
                # different camera calibration or source provenance.
                forged = deepcopy(actual.native_state)
                original = forged["steps"]["skin-original-0-0"]["result"]["records"][0]
                original["payload"]["capture"]["projection"][0][3] += 0.125
                with pytest.raises(OwnedFault,match="calibration, lineage"):
                    observe(forged,decoded.records,budget,binding)


                if mode=="stationary-world":
                    forged = deepcopy(actual.native_state)
                    result = forged["steps"]["playback"]["result"]["result"]
                    construction, = (r["payload"] for r in result["objects"] if r["id"]==result["construction"])
                    driven, = (j for j in construction["scene"]["joints"] if j["id"]==binding["motion"]["joint"])
                    driven["parent"] = None
                    with pytest.raises(OwnedFault,match="original K01-signed skin"):
                        observe(forged,decoded.records,budget,binding)
