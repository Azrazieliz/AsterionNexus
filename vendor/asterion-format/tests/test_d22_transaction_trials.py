"""Authored D22 routing regression fixtures, never release evidence."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.d22_transaction_trials import d22_capabilities, d22_joint_recovery_trial
from asterion.owned.experiment_authority import OPERATIONS, READ_ONLY


CHARACTER="0a000000-1100-4000-8000-000000000001"
THEME="0a000000-1100-4000-8000-000000000002"
COORDINATOR="0a000000-1100-4000-8000-000000000003"


def proposal():
    initial={CHARACTER:"a"*64,THEME:"b"*64}
    return {"id":"joint-d22","parent":{"epoch":0,"heads":initial,"transaction":None},
            "heads":{CHARACTER:"c"*64,THEME:"d"*64},
            "reads":[{"namespace":owner,"revision":revision,"records":{},"ranges":{},"constraints":[]}
                     for owner,revision in initial.items()],
            "writes":{owner:[owner+":00000000-0000-4000-8000-000000000004"] for owner in initial},
            "obligations":[{"predicate":"unit-shape-only"}],"witnesses":["e"*64],"retention_roots":["f"*64],
            "authority":{"grants":[{"namespace":owner,"proof":{"not-real":"unit shape only"}} for owner in initial]},
            "coordinator":COORDINATOR}


def trial(signed=None,**options):
    return d22_joint_recovery_trial(participants={"character":"k01","theme":"k03"},
        owner_namespaces={"character":CHARACTER,"theme":THEME},signed_proposal=proposal() if signed is None else signed,
        export_policy={},max_input_bytes=1<<20,maximum_elements=128,**options)


def requests(value):
    return value["request"]["experiments"]["candidate"]["steps"]


def test_d22_signed_vote_delivery_and_historical_query_use_live_actual_result_paths():
    frozen=trial()
    steps={step["id"]:step for step in requests(frozen)}
    pending=[step for step in steps.values() if step.get("expectedError")=="E_PENDING"]
    assert {step["id"] for step in pending}=={"pending-no-decision","pending-after-decision","pending-before-recover",
                                              "pending-partial-publication"}
    assert steps["durable-outbox"]["request"]["record"]["prepareVotes"]["k01"]=={"observedStep":"vote-character","pointer":""}
    assert steps["durable-outbox"]["request"]["receipts"]["k03"]["signature"]=={"observedStep":"sign-receipt-theme","pointer":"/proof"}
    assert steps["stage-delivery-theme"]["request"]["delivery"]=={"observedStep":"read-delivery-theme","pointer":"/delivery"}
    assert steps["exact-history"]["request"]["commonDecisionDigest"]=={
        "observedStep":"coherent-current","pointer":"/commonDecisionDigest"}
    assert set(frozen["workedObservations"])=={"actual_joint_prepare","durable_common_decision","unresolved_prepare"}
    for step in steps.values():
        if step.get("request"):
            assert step["request"]["operation"] in OPERATIONS["nativeTransaction"]
    assert {"coherentHistorical","coordinatorDelivery","completion"}<=READ_ONLY["nativeTransaction"]
    assert {"attestPrepareVote","stageDecisionDelivery","recordCoordinatorOutbox"}.isdisjoint(READ_ONLY["nativeTransaction"])


def test_d22_does_not_accept_an_assumed_joint_owner_or_unchanged_signed_candidate():
    value=proposal()
    value["authority"]["grants"].pop()
    with pytest.raises(OwnedFault,match="independent signed owner grants"):
        trial(value)
    value=proposal()
    value["heads"][CHARACTER]=value["parent"]["heads"][CHARACTER]
    with pytest.raises(OwnedFault,match="initial and new"):
        trial(value)


def test_d22_host_journal_and_recipient_cannot_change_mid_recovery():
    frozen=trial()
    participants={"character":"k01","theme":"k03","coordinator":"coordinator"}
    files={CHARACTER:"/fixture/k01",THEME:"/fixture/k03"}
    journals={role:"/fixture/"+role+"-journal" for role in participants}
    vote_authorities=frozen["truth"]["D22"]["participantVoteAuthorities"]
    hosts={}
    for step in requests(frozen):
        request=step.get("request")
        if request is None:
            continue
        role,operation=step["file"],request["operation"]
        hosts[step["id"]]={"/journal":journals[role],"/files":files,
            "/participant":participants[step["id"].removeprefix("read-delivery-")] if operation=="coordinatorDelivery" else participants[role],
            "/coordinators":[COORDINATOR],"/trustedKeys":{},"/coordinatorJournal":journals["coordinator"],
            "/participants":{participants[x]:{"journal":journals[x],"files":files} for x in ("character","theme")},
            "/transactionGrant":True,"/signingKeyFile":"/fixture/"+role+"-key","/participantVoteAuthorities":vote_authorities}
    caps=d22_capabilities(frozen,hosts)
    assert caps["coordinator"]["exact-history"].operation=="coherentHistorical"
    assert caps["theme"]["recover-theme"].maximum_calls==1
    swapped=deepcopy(hosts)
    swapped["stage-delivery-character"]["/journal"]=journals["theme"]
    with pytest.raises(OwnedFault,match="cannot substitute a journal"):
        d22_capabilities(frozen,swapped)
    swapped=deepcopy(hosts)
    swapped["read-delivery-theme"]["/participant"]=participants["character"]
    with pytest.raises(OwnedFault,match="different participant"):
        d22_capabilities(frozen,swapped)


def test_d22_acceptance_needs_a_separate_live_participant_host_grant():
    coordinator_key="a1"*32
    frozen=trial(coordinator_revocation_key=coordinator_key)
    steps=requests(frozen)
    step_ids=[step["id"] for step in steps]
    assert "accept-delivery-theme" not in {step["id"] for step in requests(trial())}
    assert "attestDecisionAcceptance" in OPERATIONS["nativeTransaction"]
    assert "attestDecisionAcceptance" not in READ_ONLY["nativeTransaction"]
    for role in ("character","theme"):
        assert step_ids.index("stage-delivery-"+role)<step_ids.index("accept-delivery-"+role)<step_ids.index("reopen-"+role)
    assert frozen["truth"]["D22"]["coordinatorRevocationKey"]==coordinator_key
    for role in ("character","theme"):
        by_id={row["id"]:row for row in steps}
        for label in ("recover-","repeat-accepted-"):
            call=by_id[label+role]["request"]
            assert call["acceptedTransaction"]==proposal()["id"] and call["expectedRevokedCoordinatorKey"]==coordinator_key
        assert step_ids.index("completion-"+role)<step_ids.index("repeat-accepted-"+role)

    participants={"character":"k01","theme":"k03","coordinator":"coordinator"}
    files={CHARACTER:"/fixture/k01",THEME:"/fixture/k03"}
    journals={role:"/fixture/"+role+"-journal" for role in participants}
    vote_authorities=frozen["truth"]["D22"]["participantVoteAuthorities"]
    hosts={}
    for step in steps:
        if not step.get("request"):
            continue
        role,operation=step["file"],step["request"]["operation"]
        recipient=step["id"].removeprefix("read-delivery-")
        host={"/journal":journals[role],"/files":files,
              "/participant":participants[recipient] if operation=="coordinatorDelivery" else participants[role],
              "/coordinators":[COORDINATOR],"/trustedKeys":{COORDINATOR:[coordinator_key],CHARACTER:["b2"*32],THEME:["c3"*32]},
              "/coordinatorJournal":journals["coordinator"],"/participants":{
                participants[x]:{"journal":journals[x],"files":files} for x in ("character","theme")},
              "/transactionGrant":True,"/participantVoteAuthorities":vote_authorities}
        if operation in {"attestPrepareVote","signCoordinator","signDecision","attestDecisionAcceptance"}:
            host["/signingKeyFile"]="/fixture/"+role+"-key"
        if step["id"] in {"recover-"+role,"repeat-accepted-"+role}:
            host["/revokedKeys"]=[coordinator_key]
        hosts[step["id"]]=host
    caps=d22_capabilities(frozen,hosts)
    assert caps["theme"]["accept-delivery-theme"].mutates
    assert caps["theme"]["recover-theme"].bindings["/revokedKeys"]==[coordinator_key]
    assert "/signingKeyFile" not in caps["theme"]["recover-theme"].bindings
    without_grant=deepcopy(hosts)
    del without_grant["accept-delivery-theme"]["/signingKeyFile"]
    with pytest.raises(OwnedFault,match="authority"):
        d22_capabilities(frozen,without_grant)
    coordinator_grant=deepcopy(hosts)
    coordinator_grant["accept-delivery-theme"]["/signingKeyFile"]=hosts["sign-common"]["/signingKeyFile"]
    with pytest.raises(OwnedFault,match="independently granted"):
        d22_capabilities(frozen,coordinator_grant)
    fallback=deepcopy(hosts)
    del fallback["recover-theme"]["/revokedKeys"]
    with pytest.raises(OwnedFault,match="exactly the revoked coordinator"):
        d22_capabilities(frozen,fallback)
    mismatched=deepcopy(frozen)
    row=next(row for row in requests(mismatched) if row["id"]=="recover-theme")
    row["request"]["acceptedTransaction"]="unrelated-journal-entry"
    with pytest.raises(OwnedFault,match="exact accepted transaction"):
        d22_capabilities(mismatched,hosts)
    repeat_not_revoked=deepcopy(hosts)
    del repeat_not_revoked["repeat-accepted-theme"]["/revokedKeys"]
    with pytest.raises(OwnedFault,match="exactly the revoked coordinator"):
        d22_capabilities(frozen,repeat_not_revoked)
    expanded=deepcopy(hosts)
    expanded["stage-delivery-theme"]["/signingKeyFile"]=hosts["accept-delivery-theme"]["/signingKeyFile"]
    with pytest.raises(OwnedFault,match="staging and recovery"):
        d22_capabilities(frozen,expanded)


def conflict_proposal():
    from asterion.owned.d22_transaction_trials import d22_reach_obligations

    original=proposal()
    parent=original["heads"]
    return {"id":"rejected-c2","parent":{"epoch":1,"heads":parent,"transaction":original["id"]},
            "heads":{CHARACTER:"0"*64},
            "reads":[{"namespace":owner,"revision":revision,"records":{"objects/"+owner+":00000000-0000-4000-8000-000000000004":"b"*64},
                      "ranges":{},"constraints":[]} for owner,revision in parent.items()],
            "writes":{CHARACTER:[CHARACTER+":00000000-0000-4000-8000-000000000004"]},
            "obligations":d22_reach_obligations(parent[THEME]),"witnesses":["1"*64],"retention_roots":["2"*64],
            "authority":{"grants":[{"namespace":CHARACTER,"proof":{"not-real":"unit shape only"}}]},
            "coordinator":COORDINATOR}


def negative_trial(conflict=None, *, missing=False,
                   evaluator="0a000000-1100-4000-8000-000000000009"):
    return d22_joint_recovery_trial(participants={"character":"k01","theme":"k03"},
        owner_namespaces={"character":CHARACTER,"theme":THEME},signed_proposal=proposal(),
        export_policy={},max_input_bytes=1<<20,maximum_elements=128,
        conflict_proposal=conflict,conflict_evaluator=evaluator if conflict is not None else None,
        missing_parent_character=missing)


def test_d22_real_cross_owner_constraint_rejects_candidate_without_reserving_either_journal():
    built=negative_trial(conflict_proposal())
    steps={step["id"]:step for step in requests(built)}
    assert built["workedObservations"]["independent_authority_conflict"]=="interrupted_commit"
    for role in ("character","theme"):
        assert steps["reject-reach-"+role]["request"]["operation"]=="prepare"
        assert steps["reject-reach-"+role]["expectedError"]=="E_CONSTRAINT"
        assert steps["unprepared-conflict-"+role]["request"]["operation"]=="prepared"
        assert steps["unchanged-after-conflict-"+role]["request"]["operation"]=="state"
    assert steps["history-after-conflict"]["request"]["operation"]=="coherentHistorical"
    checks=built["instruments"]["interrupted_commit"]["specification"]["checks"]
    assert sum(check.get("literal")=="E_CONSTRAINT: mandatory predicate 4" for check in checks)==2

    changed=conflict_proposal()
    changed["obligations"][-1]=False
    with pytest.raises(OwnedFault,match="independently measured mandatory"):
        negative_trial(changed)
    changed=conflict_proposal()
    changed["obligations"][0]["right"]["literal"]="f"*64
    with pytest.raises(OwnedFault,match="independently measured mandatory"):
        negative_trial(changed)
    changed=conflict_proposal()
    changed["reads"]=[row for row in changed["reads"] if row["namespace"]!=THEME]
    with pytest.raises(OwnedFault,match="exact Theme reach records"):
        negative_trial(changed)
    with pytest.raises(OwnedFault,match="independently signed"):
        negative_trial(conflict_proposal(),evaluator=THEME)


def test_d22_missing_parent_bytes_have_same_signed_history_pin_and_no_fallback():
    from asterion.owned.d22_transaction_trials import MISSING_STEP, _restricted_historical_readers

    built=negative_trial(missing=True)
    steps={step["id"]:step for step in requests(built)}
    assert built["workedObservations"]["missing_bytes_unavailable"]=="unavailable_source"
    assert steps[MISSING_STEP]["request"]["commonDecisionDigest"]=={
        "observedStep":"exact-history","pointer":"/commonDecisionDigest"}
    assert steps[MISSING_STEP]["expectedError"]=="E_UNAVAILABLE"
    expected=f"E_UNAVAILABLE: historical replay needs retained bytes: E_UNAVAILABLE: transaction package revision absent {CHARACTER}@"+("a"*64)
    assert any(check.get("literal")==expected for check in built["instruments"]["unavailable_source"]["specification"]["checks"])

    original={key:{"journal":"/fixture/"+key,"files":{CHARACTER:"/fixture/full",THEME:"/fixture/theme"}} for key in ("k01","k03")}
    restricted=deepcopy(original)
    for row in restricted.values():
        row["files"][CHARACTER]="/fixture/only-c1"
    _restricted_historical_readers(restricted,original,CHARACTER)
    with pytest.raises(OwnedFault,match="separately retained Character package"):
        _restricted_historical_readers(original,original,CHARACTER)
    restricted["k03"]["files"][THEME]="/fixture/swapped-theme"
    with pytest.raises(OwnedFault,match="unchanged Theme bytes"):
        _restricted_historical_readers(restricted,original,CHARACTER)


def rollback_proposal():
    from asterion.owned.d22_transaction_trials import d22_rollback_obligation, d22_rollback_measurement_obligations

    original=proposal()
    old=original["parent"]["heads"]
    current=original["heads"]
    return {"id":"joint-d22-restoration","parent":{"epoch":1,"heads":current,"transaction":original["id"]},
            "heads":{CHARACTER:"3"*64,THEME:"4"*64},
            "reads":[{"namespace":owner,"revision":head,"records":{},"ranges":{"objects":"3"*64},"constraints":[]}
                     for owner,head in current.items()],
            "writes":original["writes"],
            "obligations":[d22_rollback_obligation(current,old),*d22_rollback_measurement_obligations()],
            "witnesses":["5"*64],"retention_roots":["6"*64],
            "authority":original["authority"],"coordinator":COORDINATOR}


def rollback_trial(signed):
    return d22_joint_recovery_trial(participants={"character":"k01","theme":"k03"},
        owner_namespaces={"character":CHARACTER,"theme":THEME},signed_proposal=proposal(),
        export_policy={},max_input_bytes=1<<20,maximum_elements=128,rollback_proposal=signed)


def test_d22_rollback_uses_fresh_votes_and_rechecks_prior_history_with_its_original_decision_pin():
    signed=rollback_proposal()
    built=rollback_trial(signed)
    steps={step["id"]:step for step in requests(built)}
    assert built["workedObservations"]["joint_rollback"]=="rollback"
    assert steps["rollback-prepare-theme"]["request"]["proposal"]==signed
    assert steps["rollback-durable-outbox"]["request"]["record"]["prepareVotes"]["k01"]=={
        "observedStep":"rollback-vote-character","pointer":""}
    assert steps["rollback-stage-delivery-theme"]["request"]["delivery"]=={
        "observedStep":"rollback-read-delivery-theme","pointer":"/delivery"}
    assert steps["rollback-pending-partial-publication"]["expectedError"]=="E_PENDING"
    assert steps["prior-decision-no-longer-current"]["expectedError"]=="E_PENDING"
    assert steps["prior-decision-still-historical"]["request"]["commonDecisionDigest"]=={
        "observedStep":"exact-history","pointer":"/commonDecisionDigest"}
    assert all(any(check["actual"].endswith("/participants/"+participant+"/rollback/verifiedPaths")
                   for check in built["instruments"]["rollback"]["specification"]["checks"])
               for participant in ("k01","k03"))


def test_d22_no_rollback_to_old_head_by_digest_or_without_comparable_retention_and_guards():
    signed=rollback_proposal()
    signed["heads"]=proposal()["parent"]["heads"]
    with pytest.raises(OwnedFault,match="not repoint"):
        rollback_trial(signed)
    signed=rollback_proposal()
    signed["obligations"][0]["right"]["literal"][THEME][1]="7"*64
    with pytest.raises(OwnedFault,match="native historical equivalence"):
        rollback_trial(signed)
    signed=rollback_proposal()
    signed["reads"][0]["ranges"]={}
    with pytest.raises(OwnedFault,match="guarded current records"):
        rollback_trial(signed)
    signed=rollback_proposal()
    signed["obligations"].pop()
    with pytest.raises(OwnedFault,match="independent acceptance"):
        rollback_trial(signed)


def history_binding():
    return {"mesh":CHARACTER+":00000000-0000-4000-8000-000000000004",
            "feature":CHARACTER+":00000000-0000-4000-8000-000000000005",
            "featureRole":"garment-buckle","frame":"char-canonical-metric","themeVersion":"contact-a","themeRule":"reach-buckle",
            "operations":{"geometry":CHARACTER+":00000000-0000-4000-8000-000000000006",
                          "correspondence":CHARACTER+":00000000-0000-4000-8000-000000000007",
                          "reach":THEME+":00000000-0000-4000-8000-000000000008"},
            "reachParameters":{"feature":"subject","frame":"frame","units":"units","interval":"xReach"}}


def test_d22_history_is_a_real_reopen_followed_by_native_recipe_not_a_predeclared_predicate():
    from asterion.owned.d22_history_geometry import KEY, OUTPUT, validate_history_geometry

    binding=history_binding()
    trial=d22_joint_recovery_trial(participants={"character":"k01","theme":"k03"},
        owner_namespaces={"character":CHARACTER,"theme":THEME},signed_proposal=proposal(), history_geometry=binding,
        export_policy={},max_input_bytes=1<<20,maximum_elements=128)
    frozen={"profile":"K01","fixtures":["D22"],"workedObservations":{"D22":trial["workedObservations"]}}
    assert validate_history_geometry(trial["request"],frozen,trial["truth"])==binding
    rows={row["id"]:row for row in requests(trial)}
    assert rows["history-reopen-historical-character"]["kind"]=="reopen"
    assert rows["history-closure-historical-theme"]["includeReplay"] is True
    assert rows["history-geometry-initial"]["request"]["operation"]=="character.geometry"
    assert rows["history-reach-committed"]["request"]["operation"]=="theme.resolve"
    assert requests(trial).index(rows["exact-history"])<requests(trial).index(rows["history-geometry-initial"])
    assert any("/conventional/"+OUTPUT+"/" in check["actual"]
               for check in trial["instruments"]["interrupted_commit"]["specification"]["checks"])
    forged=deepcopy(trial)
    forged["request"].pop(KEY)
    with pytest.raises(OwnedFault,match="without real geometry"):
        validate_history_geometry(forged["request"],frozen,forged["truth"])
    forged=deepcopy(trial)
    lookup={row["id"]:row for row in requests(forged)}
    lookup["history-geometry-initial"]["file"]="character"
    with pytest.raises(OwnedFault,match="differ from the frozen native recipe"):
        validate_history_geometry(forged["request"],frozen,forged["truth"])


def test_d22_buckle_sampling_uses_independent_triangle_arithmetic_instead_of_position_metadata():
    from fractions import Fraction
    from asterion.owned.conformance import Budget
    from asterion.owned.d22_history_geometry import reconstruct_buckle

    budget=Budget(1<<20,10000,1<<20)
    locator={"kind":"triangle-barycentric","triangle":0,"barycentric":[.25,.25,.5],"x":999}
    c0={"vertices":[[.08,0,0],[.28,1,0],[.18,0,1]],"faces":[[0,1,2]],"x":999}
    c1={"vertices":[[.13,0,0],[.33,1,0],[.23,0,1]],"faces":[[0,1,2]],"x":999}
    assert reconstruct_buckle(c0,locator,budget)[0]==Fraction(18,100)
    assert reconstruct_buckle(c1,locator,budget)[0]==Fraction(23,100)
    with pytest.raises(OwnedFault,match="does not lie"):
        reconstruct_buckle(c0,{**locator,"barycentric":[-1,1,1]},budget)
    with pytest.raises(OwnedFault,match="degenerate"):
        reconstruct_buckle({**c0,"vertices":[[.08,0,0],[.28,0,0],[.18,0,0]]},locator,budget)


def crash_fixture():
    p={"maximumAddressSpaceBytes":1<<28,"maximumRssBytes":1<<27,"maximumCpuNanoseconds":10**9,
       "maximumWallNanoseconds":2*10**9,"maximumRecordBytes":1<<22,"maximumWork":10**9,
       "maximumOutputBytes":1<<23,"requireCpuDispatch":False}
    return d22_joint_recovery_trial(participants={"character":"k01","theme":"k03"},
        owner_namespaces={"character":CHARACTER,"theme":THEME},signed_proposal=proposal(),crash_process_policies=[p,p,p],
        export_policy={},max_input_bytes=1<<20,maximum_elements=128)


def test_d22_process_crash_enrollment_requires_three_bounded_actual_workers_at_exact_native_boundaries():
    from asterion.owned.d22_crash_trials import KEY, OUTPUT, cut_recipe, verify_crash_request

    built=crash_fixture()
    frozen={"profile":"K01","fixtures":["D22"],"workedObservations":{"D22":built["workedObservations"]}}
    plan=verify_crash_request(built["request"],frozen)
    assert plan["boundaries"]==["prepare-theme","durable-outbox"]
    assert built["request"]["processTrials"]["candidate"]["maximumWork"]==3*10**9
    _,_,steps=cut_recipe(built["request"]["experiments"]["candidate"])
    assert [phase[-1]["id"] for phase in steps]==["prepare-theme","durable-outbox","completion-theme"]
    assert steps[1][0]["id"]=="pending-character"
    assert steps[2][0]["id"]=="pending-after-decision"
    assert any("/native_state/"+OUTPUT+"/" in check["actual"]
               for check in built["instruments"]["interrupted_commit"]["specification"]["checks"])
    broken=deepcopy(built)
    broken["request"].pop(KEY)
    with pytest.raises(OwnedFault,match="cannot be a session reopen"):
        verify_crash_request(broken["request"],frozen)
    broken=deepcopy(built)
    broken["request"]["processTrials"]["candidate"]["maximumWork"]-=1
    with pytest.raises(OwnedFault,match="aggregate process grant"):
        verify_crash_request(broken["request"],frozen)
    broken=deepcopy(built)
    requests(broken)[3]["request"]["operation"]="state"
    with pytest.raises(OwnedFault,match="exact signed native journal protocol"):
        verify_crash_request(broken["request"],frozen)


def test_d22_cross_process_selectors_only_resolve_previous_retained_observations():
    from asterion.owned.conformance import Budget
    from asterion.owned.d22_crash_trials import _cross_phase

    native={"durable":{"result":{"proof":"observed"}}}
    future={"observedStep":"later","pointer":"/body"}
    request={"earlier":{"observedStep":"durable","pointer":"/proof"},"future":future}
    assert _cross_phase(request,native,Budget(1<<20,100,100))=={"earlier":"observed","future":future}
