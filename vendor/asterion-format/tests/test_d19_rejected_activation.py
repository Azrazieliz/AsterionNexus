"""D19 role-loss route assertions and later opt-in actual protected native entry."""
from copy import deepcopy
import json
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_evaluation import NativeEvolutionAuthority
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant
from asterion.owned.wp04_d19_producer import OPERATION, ROLE_REJECTION, owned_program
from asterion.owned.wp04_d19_rejected_activation import (
    FIDELITY_METRIC, METRIC, REQUIRED_PHASES, _numerical_incompatibility, _recipe, role_evaluator, run_d19_rejected_activation,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_d19_signed_role_loss_keeps_healthy_control_and_removes_only_the_disputed_role_in_the_negative_call():
    role="owner-selected-flap-frame"
    old=owned_program("matrix",retained_role_frame=role)
    new=owned_program("rodrigues")
    assert role in json.dumps(old) and role not in json.dumps(new)
    assert ROLE_REJECTION in json.dumps(new)
    motion={"operation":"motion.mechanical-fields","object":"bounded-test-source","driver":"hinge/flap"}
    recipe=_recipe(role,motion,{"method":"clipAttach"},paired=True)
    control,negative=recipe["steps"][-2:]
    assert control["request"]["operation"]==negative["request"]["operation"]==OPERATION
    expected=deepcopy(control["request"])
    expected["inputs"]["role"]=role
    assert negative["request"]==expected and negative["expectedError"]=="E_PREDICATE"
    assert recipe["immutableReceivers"]==["predecessor","rejected","motion"]


def test_d19_fidelity_negative_has_a_live_output_and_proves_actual_excess_error():
    import pytest
    role="owner-selected-flap-frame"
    motion={"operation":"motion.mechanical-fields","object":"bounded-test-source","driver":"hinge/flap"}
    recipe=_recipe(role,motion,{"method":"clipAttach"},paired=True,mode="fidelity")
    assert recipe["steps"][-1]["request"]["inputs"]["role"]==role and "expectedError" not in recipe["steps"][-1]
    signed={"position_error_m":{"lower":{"numerator":0,"denominator":1},"upper":{"numerator":1,"denominator":10**8}}}
    budget=Budget(8<<20,1<<20,1<<20)
    from asterion.owned.d19_numerical_certificate import fixed_law, fixed_transform
    position,_=fixed_transform((.4,0,0),fixed_law(budget),budget)
    accurate=[float((lo+hi)/2) for lo,hi in position]
    with pytest.raises(OwnedFault,match="conclusively exceed"):
        _numerical_incompatibility({"position":accurate},signed,budget)
    actual=[accurate[0]+.001,*accurate[1:]]
    measured=_numerical_incompatibility({"position":actual},signed,budget)
    assert measured["kind"]=="certified-position-outside-signed-fidelity" and measured["actualPosition"]==actual


def test_actual_detached_d19_role_loss_is_ineligible_and_current_predecessor_still_serves_the_removed_role():
    location=os.environ.get("ASTERION_WP09_D19_PROTECTED_ROLE_CUTOVER_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case","D19 requires a real multi-role baseline, independent signed evaluator and original K06.")
    case=json.loads(Path(location).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if case.get("schema")!="asterion.d19-protected-role-cutover-case/1" or not REQUIRED_PHASES<=grants:
        raise OwnedFault("execution_not_authorized","The exact disposable staging, native execution and evaluator grants are required.")
    mode=case.get("mode","role")
    identity=FIDELITY_METRIC if mode=="fidelity" else METRIC
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    old,motion,evaluator=(case[key] for key in ("predecessor","motionFile","evaluator"))
    workspace=Path(case["privateRoot"])
    predecessor=ExperimentFile(Path(old["path"]),old["namespace"],old["revision"],"E04",old["opening"],
                               writable_root=workspace,allowed_effects=frozenset({"clipAttach"}))
    motion_file=ExperimentFile(Path(motion["path"]),motion["namespace"],motion["revision"],"K06",motion["opening"])
    with library.open(evaluator["path"],**{**evaluator["opening"],"revision":evaluator["revision"]}) as inspection:
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,
                                grants=grants,budget=budget)
        instrument=bind_wp04_instruments(role_evaluator(**case["instrumentPolicy"],mode=mode),context,handle,
            path=evaluator["path"],trust=evaluator["opening"],candidates={(old["namespace"],old["revision"]),
            (motion["namespace"],motion["revision"])},budget=budget,read_bytes=evaluator["independentReadBytes"])[identity]
        actual=run_d19_rejected_activation(library,predecessor=predecessor,motion_file=motion_file,authoring=case["ownerStage"],
            staging_path=workspace/"stage-role-loss.asterion",role=case["retainedRole"],motion=case["motion"],
            attachment=case["attachment"],release=case["release"],authority=NativeEvolutionAuthority(library,case["authority"]),
            metric=instrument,metric_recipe=case["instrumentPolicy"],task=case["task"],journal=workspace/"protected-role-result.json",
            grant=ExperimentGrant(**case["experimentGrant"]),budget=budget,phase_grants=grants,mode=mode)
    assert actual["operationalRevision"]==predecessor.revision and actual["predecessorActuallyServesProtectedRole"]
    assert not actual["promotionWitnessIssued"] and not actual["published"]
