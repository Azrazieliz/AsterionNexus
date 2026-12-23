"""Future signed complementary measured K01 to native E03 and standard GLB."""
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
from asterion.owned.wp04_character_chart_bank_qualification import (
    GLB,METRIC,OUTPUT,character_bank_measurement_input,compile_character_bank,observe_character_bank,
    seal_character_bank,validate_character_bank,validate_host,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_signed_complementary_character_bank_matches_independent_original_depth():
    path=os.environ.get("ASTERION_WP04_G06_CHARACTER_CHART_BANK")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual signed measured K01 chart bank, E03, conformance and independent untouched original depth.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.g06-character-bank-native-cohort/1"
    grants=frozenset(case["phaseGrants"])
    assert {"product_execution","independent_evaluation","private_fixture_construction"}<=grants
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_character_bank(**case["recipe"])
    frozen=case["files"]
    producer=frozen["producer"]
    evaluator=case["instrumentFile"]
    assert set(frozen)=={"producer","character","original","conformance"}
    assert len({src["namespace"] for src in (*frozen.values(),evaluator)})==5
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-character-chart-bank-") as temporary, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as evaluation:
        scratch=Path(temporary)
        path=scratch/"editable-e03.asterion"
        shutil.copyfile(producer["path"],path)
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        files={role:ExperimentFile(Path(src["path"]),src["namespace"],src["revision"],src["profile"],src["opening"])
               for role,src in frozen.items() if role!="producer"}
        files["producer"]=ExperimentFile(path,producer["namespace"],producer["revision"],"E03",{**producer["opening"],
            "dependencies":[{"path":str(files[role].path),"revision":files[role].revision} for role in ("character","conformance")]},
            allowed_effects=frozenset({"clipAttach"}),writable_root=scratch)
        backend=SessionBackend(evaluation,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        handle=NativeHandle(**evaluator["profileHandle"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
            "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(f.namespace,f.revision) for f in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_character_bank(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        b=validate_character_bank(request,row,task["truth"])
        assert row["observables"]==["held_out_views"]
        with NativeExperimentSession(library,files,primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,
                phase_grants=grants,capture_root=scratch) as runner:
            validate_host(runner,b)
            with runner.run(request["experiments"]["candidate"]) as actual,observe_outputs(actual,
                    request["outputObservations"]["candidate"],budget,scratch_root=scratch) as observed:
                summary=observe_character_bank(actual,observed.records,b,budget)
                assert summary["actualSurfaceRays"]>=2 and summary["actualFreeSpaceRays"]>=2
                product=ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:summary})
                scoped,readback=character_bank_measurement_input(task,row,product)
                verdict=instruments[METRIC].measure(scoped,None,readback,budget)
                assert verdict["verdict"]=="true" and verdict["receipt"]
                # Keep actual signed source scopes and alter only the reopened
                # conventional triangle orientation: this must never look
                # like independently observed original geometry.
                forged=deepcopy(observed.records[GLB])
                triangle=forged["decoded"]["poses"][0]["primitives"][0]["actualIndices"]
                triangle[0],triangle[1]=triangle[1],triangle[0]
                with pytest.raises(OwnedFault,match="loses an original observed face"):
                    observe_character_bank(actual,{**observed.records,GLB:forged},b,budget)
