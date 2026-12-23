"""Future original-backed ordinary K01 ambiguity/selection acceptance.

One independently owned K01 has two immutable scope entries over the same
base calibration, with the second adding real informative selection views.
The additional independent measured depth archive must be inaccessible to
both scopes until the future signed evaluator reads it.
"""
from copy import deepcopy
from dataclasses import replace
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_g06_occluded_character_qualification import (
    BIND, OUTPUT, compile_occluded_character, measurement_input, observe, seal, validate_host, validate_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_actual_hidden_character_abstains_then_selects_against_separate_original_depth():
    path=os.environ.get("ASTERION_WP04_G06_OCCLUDED_CHARACTER_ENROLLMENT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll one exact ordinary signed K01 with competing original geometries, the separate fit/selection archive and independent held-out original depth.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case["phaseGrants"])
    assert case["schema"]=="asterion.wp04.g06-occluded-character-enrollment/1"
    assert {"product_execution","independent_evaluation"}<=grants
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_occluded_character(**case["recipe"])
    frozen,evaluator=case["files"],case["instrumentFile"]
    assert set(frozen)==set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(),evaluator]})==len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="signed-hidden-k01-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as independent:
        scratch=Path(directory)
        files={}
        for role,file in frozen.items():
            options=dict(file["opening"])
            assert not options.get("dependencies")
            if role=="character":
                acquisition=frozen["acquisition"]
                options["dependencies"]=[{"path":acquisition["path"],"revision":acquisition["revision"]}]
            files[role]=ExperimentFile(Path(file["path"]),file["namespace"],file["revision"],file["profile"],options)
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
        with NativeExperimentSession(library,files,primary="character",grant=ExperimentGrant(**case["experimentGrant"]),
                                     budget=budget,phase_grants=grants,capture_root=scratch) as runner:
            validate_host(runner,binding)
            with runner.run(req["experiments"]["candidate"]) as executed:
                measured=observe(executed,binding,budget)
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:measured})
                scoped,observed=measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]

                # Even a geometrically plausible further-selected mesh may
                # not leak into the earlier fit-only ambiguous scope.
                forged=deepcopy(executed.native_state)
                forged["steps"]["ambiguous"]["result"]["result"]["representation"]=forged["steps"]["selected"]["result"]["result"]["representation"]
                with pytest.raises(OwnedFault,match="genuinely ambiguous scope must abstain"):
                    observe(replace(executed,native_state=forged),binding,budget)

                # If only the actual protected depth resource grant is
                # altered, the ordinary procedure cannot claim an unchanged
                # independent source-backed result.
                forged=deepcopy(executed.native_state)
                forged["steps"]["protected-depth-0"]["result"]["info"]["sha256"]="0"*64
                with pytest.raises(OwnedFault,match="actual original metadata changed"):
                    observe(replace(executed,native_state=forged),binding,budget)
