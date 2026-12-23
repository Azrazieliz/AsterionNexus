"""Future independently signed mixed solid/open E03 qualification source.

This fixture never interprets a test house or operator-curated mesh as raw
reconstruction evidence. It requires separately enrolled cameras and rights.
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
from asterion.owned.wp04_mixed_scene_qualification import (
    BIND, OBSERVABLES, OUTPUT, _metric, compile_mixed_scene, measurement_input,
    observe, seal, validate_host, validate_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_mixed_scene_reconstructs_real_solid_and_thin_parts_and_preserves_a_scoped_edit():
    enrollment = os.environ.get("ASTERION_WP04_G06_MIXED_SCENE_ENROLLMENT")
    if not enrollment:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll signed E03, separate fit/selection depth acquisition and untouched external mixed-scene RGB-D captures.")
    case = json.loads(Path(enrollment).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-mixed-depth-scene-enrollment/1"
    grants = frozenset(case["phaseGrants"])
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=grants
    library = NativeLibrary(case["nativeLibrary"])
    budget = Budget(**case["observationBudget"])
    compiled = compile_mixed_scene(**case["recipe"])
    frozen, evaluator = case["files"], case["instrumentFile"]
    assert set(frozen)==set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="e03-mixed-scene-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch = Path(directory)
        producer = frozen["producer"]
        target = scratch/"ordinary-E03.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"],target)
        files = {role:ExperimentFile(Path(f["path"]),f["namespace"],f["revision"],f["profile"],f["opening"])
                 for role,f in frozen.items() if role!="producer"}
        dependencies = [{"path":frozen[role]["path"],"revision":frozen[role]["revision"]} for role in ("acquisition",)]
        files["producer"] = ExperimentFile(target,producer["namespace"],producer["revision"],"E03",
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
                    actual,req["outputObservations"]["candidate"],budget,scratch_root=scratch) as decoded:
                summary = observe(actual,decoded.records,budget,binding)
                assert summary["editApplied"] and summary["protectedPartsUnchanged"] and summary["openParts"]
                product = ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:summary})
                task_input,readback = measurement_input(task,row,product)
                for key in OBSERVABLES:
                    decision = instruments[_metric(key)].measure(task_input,None,readback,budget)
                    assert decision["verdict"]=="true" and decision["receipt"]

                # Even an independently correct standard export cannot
                # stand in for a tampered retained native scene.
                forged = deepcopy(actual.native_state)
                construct = forged["steps"]["produce"]["result"]["result"]
                payload, = (r["payload"] for r in construct["objects"] if r["id"] == construct["construction"])
                part = payload["asset"]["components"][0]
                origin = part["triangles"][0][0]
                part["vertices"][origin][0] += 0.125
                with pytest.raises(OwnedFault,match="oriented actual reconstructed native faces"):
                    observe(replace(actual,native_state=forged),decoded.records,budget,binding)

                # Copied footage metadata cannot give one acquisition
                # camera the authority of the protected evaluation camera.
                forged_binding = deepcopy(binding)
                forged_binding["heldOutOriginals"][0]["sourceWork"] = binding["constructionOriginals"][0]["sourceWork"]
                with pytest.raises(OwnedFault,match="capture lineage"):
                    compile_mixed_scene(binding=forged_binding,owner_policy=case["recipe"]["owner_policy"],
                                        max_input_bytes=case["recipe"]["max_input_bytes"])
