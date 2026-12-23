"""Future regression: a matching metric name must not authorize wrong code."""
from copy import deepcopy
from types import SimpleNamespace
import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_instrument_enrollment import (
    VerifiedDefinition, add_wp04_evaluators, seal_verified_wp04_request, verify_wp04_request_enrollment,
    verify_wp04_runtime_independence,
)


def descriptor():
    name="D01/anchor_metres"
    return {"operation":"evaluation.measure/"+name,"export_policy":{},"max_input_bytes":1<<20,
        "specification":{"schema":"asterion.independent-measurement/1","metric":name,"measure":"numeric","kind":"exact",
            "actual":"/conventional/wp04-worked-observation/actualRestAnchorMetres",
            "truth":"/worked/D01/anchor_metres","maximumElements":64,"maximumChecks":2,"maximumLoss":1e-8,
            "scale":1,"aggregation":"maximum","observationScope":"independent actual exact anchor arithmetic"}}


def recipe():
    return {"schema":"asterion.wp04.d01-qualification/1","request":{"wp04Qualification":"asterion.wp04.d01-qualification/1"},
            "independent_measurements":[descriptor()]}


def test_only_mechanism_source_is_attached_to_the_independent_ordinary_neutral_candidate():
    candidate={"content":{},"data":{},"operations":{},"records":{},"namespace":"independent"}
    budget=Budget(1<<24,1<<24,1<<24)
    compiled=recipe()
    compiled["truth"]={"privateOriginal":"does not enter the file"}
    result=add_wp04_evaluators(candidate,[compiled],budget)
    assert "privateOriginal" not in repr(result)
    assert result["independent_measurements"]==compiled["independent_measurements"]
    assert result["independent_measurements"][0] is not compiled["independent_measurements"][0]
    altered=deepcopy(compiled)
    altered["independent_measurements"][0]["specification"]["maximumLoss"]=1.
    with pytest.raises(OwnedFault,match="two different actual definitions"):
        add_wp04_evaluators(candidate,[compiled,altered],budget)


def test_nominal_name_and_signer_do_not_stand_in_for_reopened_owned_operating_definition():
    name=descriptor()["specification"]["metric"]
    fake=SimpleNamespace(metric=name,owner="independent",revision="a"*64)
    budget=Budget(1<<24,1<<24,1<<24)
    with pytest.raises(OwnedFault,match="independently verify"):
        seal_verified_wp04_request(recipe(),{name:fake},budget)
    fake.wp04_verified_definition=VerifiedDefinition(name,"x","independent","a"*64,"n","p","c","q","b")
    with pytest.raises(OwnedFault,match="live instrument differs"):
        verify_wp04_request_enrollment({"wp04VerifiedInstrumentBindings":{name:fake.wp04_verified_definition.binding()}},
                                       {"instruments":{name:{"identity":name}}},{name:fake})


def test_actual_session_owner_or_revision_cannot_reuse_the_enrolled_evaluator():
    frozen={"instruments":{"playback":{"identity":"G06/E04/playback","owner":"independent","revision":"a"*64}}}
    legitimate=SimpleNamespace(namespace="candidate",revision="b"*64)
    verify_wp04_runtime_independence(frozen,{"animation":legitimate})
    for source in (SimpleNamespace(namespace="candidate",revision="a"*64),
                   SimpleNamespace(namespace="independent",revision="c"*64)):
        with pytest.raises(OwnedFault,match="overlaps the independently signed evaluator"):
            verify_wp04_runtime_independence(frozen,{"animation":legitimate,"supplied-original":source})


def test_actual_signed_same_metric_decoy_cannot_replace_the_authored_native_predicate():
    import json
    import os
    from pathlib import Path
    from asterion.native_host import NativeLibrary
    from asterion.owned.contracts import NativeHandle, Offer
    from asterion.owned.native_backend import SessionBackend
    from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments

    named=os.environ.get("ASTERION_WP04_AUTHENTICATED_INSTRUMENT_CASE")
    if not named:
        raise OwnedFault("unacquired_acceptance_case","Freeze two actual independently signed evaluator files with the same declared metric and different operative predicates.")
    case=json.loads(Path(named).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.instrument-definition-native-qualification/1"
            or "independent_evaluation" not in grants):
        raise OwnedFault("execution_not_authorized","Actual signed native evaluator proof belongs to later authorized qualification.")
    library=NativeLibrary(case["nativeLibrary"])
    compiled=case["compiled"]
    budget=Budget(**case["observationBudget"])
    eligible={tuple(source) for source in case["nonEvaluatorCandidatePins"]}
    for kind in ("authentic","sameMetricDecoy"):
        evaluator=case["evaluators"][kind]
        with library.open(evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
            backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
            offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                                 "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
            handle=NativeHandle(**evaluator["profileHandle"])
            context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                    handles=(handle,),offers=offers,grants=grants,budget=budget)
            def bind():
                return bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
                    candidates=eligible,budget=budget,read_bytes=evaluator["independentReadBytes"])
            if kind=="sameMetricDecoy":
                with pytest.raises(OwnedFault,match="actual signed measurement predicate is not the authored"):
                    bind()
            else:
                instruments=bind()
                request=seal_verified_wp04_request(compiled,instruments,budget)
                row={"instruments":{name:{"identity":name} for name in instruments}}
                verify_wp04_request_enrollment(request,row,instruments)
