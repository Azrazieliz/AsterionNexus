"""D23 successor reader source. The actual case is for later qualification."""
import json
import os
from pathlib import Path

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d23_successor_qualification import freeze_d23_successor_scope, read_d23_successor_witness


def test_freeze_binds_authorized_behavior_without_claiming_execution():
    probe={"operation":"owned-projection","pointer":"/projected/width","inputs":{"width":4},
           "seed":1,"expected":{"predecessor":4,"successor":5}}
    request={"derivative":"K02","operation":"construct/file/K02",
             "evidence":["scope-bound-held-out"],"obligations":["profile_valid"]}
    plan=freeze_d23_successor_scope(reviewer_plan={"nativeCandidateQueries":True,"tasks":[{}],"inspections":[{}]},
        successor_plan={"derivative":"K02","request":request},behavior_delta=probe,
        host_authority={"behaviorProbeGrant":True,"behaviorDelta":probe,"request":request})
    assert plan["verifier"]=="self" and plan["successor"]["behaviorDelta"]==probe
    assert "observed" not in plan and "receipt" not in plan
    with pytest.raises(OwnedFault):
        freeze_d23_successor_scope(reviewer_plan=plan,successor_plan=plan["successor"],behavior_delta=probe,
            host_authority={"behaviorProbeGrant":False,"behaviorDelta":probe,"request":request})


def test_trace_distinguishes_native_knowledge_access_from_external_executable_calls():
    from copy import deepcopy
    from asterion.owned.d23_successor_qualification import verify_production_trace
    root="11111111-1111-4111-8111-111111111111"
    child="22222222-2222-4222-8222-222222222222"
    revision="1"*64
    operation="construct/file/K02"
    trace={"schema":"asterion.native-successor-construction-trace/1","namespace":root,"revision":revision,
           "operation":operation,"exportClosure":"2"*64,"receiptDigest":"3"*64,
           "foreignCalls":[{"namespace":child,"revision":"4"*64,"profile":"K03","caller":root,
                            "consumerRevision":revision,"access":"invoke","operation":"theme-constraints"}]}
    budget=Budget(max_bytes=1<<20,max_work=1<<20,max_outputs=1<<20)
    assert verify_production_trace(trace,root,revision,operation,budget=budget)==trace
    for profile in (None,"E09","E01"):
        wrong=deepcopy(trace)
        wrong["foreignCalls"][0]["profile"]=profile
        with pytest.raises(OwnedFault,match="foreign executable work"):
            verify_production_trace(wrong,root,revision,operation,budget=budget)
    with pytest.raises(OwnedFault,match="dispatch trace"):
        verify_production_trace(trace,root,revision,"different-operation",budget=budget)


def test_actual_d23_successor_review_reads_changed_behavior_and_clean_new_file():
    locator=os.environ.get("ASTERION_WP09_D23_SUCCESSOR_CASE")
    if not locator:
        pytest.skip("Set ASTERION_WP09_D23_SUCCESSOR_CASE to run this empirical readback; global D23/G11 still require actual evidence.")
    case=json.loads(Path(locator).read_text(encoding="utf-8"))
    if (case.get("schema")!="asterion.wp09.d23-successor-case/1"
            or "independent_evaluation" not in case.get("phaseGrants",())):
        raise OwnedFault("execution_not_authorized", "Actual successor readback belongs to a later authorized phase.")
    library=NativeLibrary(case["nativeLibrary"])
    plan=freeze_d23_successor_scope(**case["freeze"])
    with library.open(case["predecessor"]["file"], **case["predecessor"]["openingOptions"]) as session:
        readback=read_d23_successor_witness(session,case["creatorJob"],plan,
            approval_digest=case["approvedPlanDigest"],budget=Budget(**case["observationBudget"]))
    assert readback["predecessorAbsent"] and readback["actualNewDerivativeConstruction"]
