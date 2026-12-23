"""Future signed native G06 finite hinge from constructed K06 and untouched playback."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget,NativeHandle,Offer,OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession
from asterion.owned.wp04_finite_hinge_qualification import (
    LIVE,METRIC,OUTPUT,compile_finite_hinge,finite_hinge_measurement_input,observe_finite_hinge,
    seal_finite_hinge,validate_finite_hinge,validate_hinge_host,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_ordinary_exact_finite_hinge_holds_out_signed_original_playback():
    path=os.environ.get("ASTERION_WP04_G06_FINITE_HINGE_ENROLLMENT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual raw-stereo E09-constructed K06, ordinary E04, and independent held-out playback PNGs.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-finite-hinge-native-enrollment/1"
    grants=frozenset(case["phaseGrants"])
    assert {"product_execution","private_fixture_construction","independent_evaluation"}<=grants
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_finite_hinge(**case["recipe"])
    frozen=case["files"]
    evaluator=case["instrumentFile"]
    assert set(frozen)=={"producer","motion","original","conformance"}
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==5
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-finite-g06-") as temporary, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch=Path(temporary)
        producer=frozen["producer"]
        target=scratch/"fixture-e04.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"],target)
        files={role:ExperimentFile(Path(f["path"]),f["namespace"],f["revision"],f["profile"],f["opening"])
               for role,f in frozen.items() if role!="producer"}
        files["producer"]=ExperimentFile(target,producer["namespace"],producer["revision"],"E04",
            {**producer["opening"],"dependencies":[{"path":frozen[k]["path"],"revision":frozen[k]["revision"]} for k in ("motion","conformance")]},
            writable_root=scratch,allowed_effects=frozenset({"clipAttach"}))
        assert all(file.profile!="E09" for file in files.values())
        backend=SessionBackend(independent,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**entry,"input_roles":tuple(entry["input_roles"]),"output_roles":tuple(entry["output_roles"]),
            "effects":frozenset(entry.get("effects",()))}) for entry in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_finite_hinge(compiled,**case["allocation"],instruments=instruments,budget=budget)
        req=task["request"]
        b=validate_finite_hinge(req,row,task["truth"])
        assert row["profile"]=="E04" and row["observables"]==["playback"]
        with NativeExperimentSession(library,files,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,
                                     phase_grants=grants,capture_root=scratch) as runner:
            validate_hinge_host(runner,b)
            with runner.run(req["experiments"]["candidate"]) as actual,observe_outputs(
                actual,req["outputObservations"]["candidate"],budget,scratch_root=scratch) as decoded:
                summary=observe_finite_hinge(actual.native_state,decoded.records,budget,b)
                product=ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:summary})
                scoped,readback=finite_hinge_measurement_input(task,row,product)
                answer=instruments[METRIC].measure(scoped,None,readback,budget)
                assert answer["verdict"]=="true" and answer["receipt"]
                # A genuinely decoded but repeated first-frame sequence could
                # otherwise carry the original APNG clock and signed file pins.
                forged=deepcopy(decoded.records[LIVE])
                images=forged["decoded"]["frames"]
                for image in images[1:]:
                    image["rgba"]=images[0]["rgba"]
                with pytest.raises(OwnedFault,match="marker differs from"):
                    observe_finite_hinge(actual.native_state,{**decoded.records,LIVE:forged},budget,b)
