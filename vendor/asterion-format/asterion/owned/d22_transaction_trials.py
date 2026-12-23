"""Actual D22 durable joint-transaction admission and recovery instrument.

The owners supply existing independent, signed package revisions and their
signed full-scope prepare proposal. The recipe requests genuine live participant
attestations, coordinator signing, durable delivery, recovery and readback
through the standard native experiment host. Historical and pending are kept
distinct. Optional independently allocated branches verify an actual rejected
cross-owner reach change and a signed historical pin with missing package bytes.
A rollback branch additionally verifies a newly signed joint restore without
repointing the immutable history. Historical replay can independently reconstruct
the buckle from the actual old and committed triangles. The separate opt-in
crash allocation observes two actual killed workers and a fresh recovery process.
"""
from __future__ import annotations

from copy import deepcopy
import re
from uuid import UUID

from .contracts import OwnedFault
from .experiment_authority import ExperimentCapability
from .wp03_visual_trials import eq, exact_measure, ref, relative_equal, result_path, truth_check
from .wp09_shared_trials import freeze_shared_task


ROLES=("character","theme")
IDENTIFIER=re.compile(r"[A-Za-z0-9_-]{1,160}")
HEX64=re.compile(r"[0-9a-f]{64}")
PROPOSAL_FIELDS={"id","parent","heads","reads","writes","obligations","witnesses",
                 "authority","retention_roots","coordinator"}
STAGE_METRIC="D22/joint_durable_recovery"
MISSING_METRIC="D22/missing_historical_source"
ROLLBACK_METRIC="D22/guarded_joint_rollback"
MISSING_STEP="history-missing-parent-character"


def d22_reach_obligations(theme_revision):
    """Exact millimetre quantities supplied by the signed contact witness."""
    def check(name):
        return {"path":"/checks/"+name}
    if not _sha(theme_revision):
        fail("D22 reach witness requires the exact independent Theme revision")
    fields={"themeRevision":theme_revision,"buckleXMm":280,"themeReachLowerMm":140,"themeReachUpperMm":240}
    return [{"op":"eq","left":check(name),"right":{"literal":value}}
            for name,value in fields.items()]+[
        {"op":"le","left":check("buckleXMm"),"right":check("themeReachUpperMm")}]


def _conflict_proposal(proposal,parent,owners):
    character,theme=owners["character"],owners["theme"]
    if not isinstance(proposal,dict) or set(proposal)!=PROPOSAL_FIELDS:
        fail("D22 conflict requires the actual Character-owner signed candidate")
    if (_identity(proposal["id"],"conflict transaction")==parent["id"]
            or proposal["parent"]!={"epoch":1,"heads":parent["heads"],"transaction":parent["id"]}
            or proposal["coordinator"]!=parent["coordinator"]
            or not isinstance(proposal["heads"],dict) or set(proposal["heads"])!={character}
            or not _sha(proposal["heads"][character])
            or proposal["heads"][character] in {parent["heads"][character],parent["parent"]["heads"][character]}):
        fail("D22 conflict must be a new Character-only proposal guarded by the actual committed joint vector")
    authority=proposal["authority"]
    grants=authority.get("grants") if isinstance(authority,dict) else None
    if not isinstance(grants,list) or len(grants)!=1 or not isinstance(grants[0],dict) or grants[0].get("namespace")!=character:
        fail("D22 conflict must not acquire independent Theme write authority")
    writes=proposal["writes"]
    if (not isinstance(writes,dict) or set(writes)!={character} or not isinstance(writes[character],list)
            or not writes[character] or any(not isinstance(value,str) or not value.startswith(character+":")
                                            for value in writes[character])):
        fail("D22 conflict requires the real Character-only semantic change footprint")
    for field in ("witnesses","retention_roots"):
        values=proposal[field]
        if not isinstance(values,list) or not values or any(not _sha(value) for value in values):
            fail("D22 conflict requires retained signed measurement and closure bytes",field=field)
    reads=proposal["reads"]
    if (not isinstance(reads,list) or any(not isinstance(row,dict) for row in reads)
            or not {character,theme}<={row.get("namespace") for row in reads
                    if row.get("revision")==parent["heads"].get(row.get("namespace"))}
            or not any(row.get("namespace")==theme and row.get("revision")==parent["heads"][theme]
                       and (row.get("records") or row.get("ranges")) for row in reads)
            or proposal["obligations"]!=d22_reach_obligations(parent["heads"][theme])):
        fail("D22 conflict must guard the exact Theme reach records and independently measured mandatory reach inequalities")
    return deepcopy(proposal)



def fail(message,**details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def _identity(value,field):
    if not isinstance(value,str) or not IDENTIFIER.fullmatch(value):
        fail("D22 requires an exact bounded transaction or participant identity",field=field)
    return value


def _namespace(value):
    try:
        if str(UUID(value))!=value:
            raise ValueError
    except (AttributeError,TypeError,ValueError) as error:
        raise OwnedFault("incomplete_worked_fixture","D22 requires an exact canonical signed package namespace") from error
    return value


def _sha(value):
    return isinstance(value,str) and HEX64.fullmatch(value) is not None


def d22_rollback_obligation(current_heads,restore_heads):
    return {"op":"eq","left":{"path":"/nativeRollback/verifiedPaths"},
            "right":{"literal":{owner:[current_heads[owner],restore_heads[owner]] for owner in current_heads}}}


def d22_rollback_measurement_obligations():
    return [{"op":"eq","left":{"path":"/checks/"+field},"right":{"literal":value}}
            for field,value in (("buckleXMm",180),("contactWithinTolerance",True))]


def _rollback_proposal(proposal,parent,owners):
    if not isinstance(proposal,dict) or set(proposal)!=PROPOSAL_FIELDS:
        fail("D22 rollback requires a new fully signed joint proposal")
    if (proposal["parent"]!={"epoch":1,"heads":parent["heads"],"transaction":parent["id"]}
            or proposal["coordinator"]!=parent["coordinator"] or proposal["id"]==parent["id"]
            or not isinstance(proposal["heads"],dict) or set(proposal["heads"])!=set(owners)
            or any(proposal["heads"][owner]==parent["parent"]["heads"][owner] for owner in owners)):
        fail("D22 rollback must be a fresh joint descendant, not repoint to historical revisions")
    body=_proposal(proposal,owners,expected_epoch=1,expected_parent=parent["id"])
    paths=d22_rollback_obligation(parent["heads"],parent["parent"]["heads"])
    if (body["obligations"].count(paths)!=1
            or any(body["obligations"].count(check)!=1 for check in d22_rollback_measurement_obligations())
            or not all(
            any(row.get("namespace")==owner and row.get("revision")==parent["heads"][owner]
                and (row.get("records") or row.get("ranges")) for row in body["reads"]) for owner in owners)):
        fail("D22 rollback requires native historical equivalence, independent acceptance and guarded current records")
    return body


def _proposal(proposal,owners,*,expected_epoch=0,expected_parent=None):
    if not isinstance(proposal,dict) or set(proposal)!=PROPOSAL_FIELDS:
        fail("D22 needs the actual signed full-scope prepare proposal")
    parent=proposal["parent"]
    heads=proposal["heads"]
    names=set(owners)
    if (not isinstance(parent,dict) or set(parent)!={"epoch","heads","transaction"}
            or type(parent["epoch"]) is not int or parent["epoch"]!=expected_epoch or parent["transaction"]!=expected_parent
            or not isinstance(parent["heads"],dict) or not isinstance(heads,dict)
            or set(parent["heads"])!=names or set(heads)!=names
            or any(not _sha(heads[owner]) or not _sha(parent["heads"][owner])
                   or heads[owner]==parent["heads"][owner] for owner in names)):
        fail("D22 needs the exact initial and new Character/Theme revisions in both participants")
    authority=proposal["authority"]
    grants=authority.get("grants") if isinstance(authority,dict) else None
    if (not isinstance(grants,list) or len(grants)!=2 or any(not isinstance(item,dict) for item in grants)
            or {item.get("namespace") for item in grants}!=names):
        fail("D22 needs both actual independent signed owner grants, not a joined or assumed owner")
    writes=proposal["writes"]
    if (not isinstance(writes,dict) or set(writes)!=names or any(not isinstance(writes[owner],list)
            or not writes[owner] or any(not isinstance(value,str) or not value.startswith(owner+":")
                                        for value in writes[owner]) for owner in names)):
        fail("D22 requires the nonempty native write footprint of each participant")
    for key in ("witnesses","retention_roots"):
        values=proposal[key]
        if not isinstance(values,list) or not values or any(not _sha(value) for value in values):
            fail("D22 requires the actual retained independent witness and required closure roots",field=key)
    if not isinstance(proposal["obligations"],list) or not proposal["obligations"]:
        fail("D22 must verify the actual protected contact and correspondence before joint publication")
    reads=proposal["reads"]
    if (not isinstance(reads,list) or not all(isinstance(row,dict) for row in reads)
            or not names<={row.get("namespace") for row in reads
                           if row.get("revision")==parent["heads"].get(row.get("namespace"))}):
        fail("D22 must carry an exact unchanged parent read guard from both signed owners")
    _namespace(proposal["coordinator"])
    _identity(proposal["id"],"transaction")
    return deepcopy(proposal)


def _step(identity,role,operation,*,expected_error=None,**arguments):
    row={"id":identity,"file":role,"request":{"method":"nativeTransaction","operation":operation,
                                               "hostBinding":identity,**deepcopy(arguments)}}
    if expected_error is not None:
        row["expectedError"]=expected_error
    return row


def _joint_steps(proposal,ids,owners,*,prefix="",coordinator_revocation_key=None):
    """Drive the same live signed protocol for the original edit and the rollback."""
    i=lambda name:prefix+name
    transaction,coordinator=proposal["id"],proposal["coordinator"]
    steps=[_step(i("prepare-"+role),role,"prepare",proposal=proposal) for role in ROLES]
    steps.extend(_step(i("pending-"+role),role,"recover") for role in ROLES)
    steps.append(_step(i("pending-no-decision"),"coordinator","coherentState",transaction=transaction,expected_error="E_PENDING"))
    steps.extend(_step(i("vote-"+role),role,"attestPrepareVote",transaction=transaction,namespace=owners[role]) for role in ROLES)
    votes={ids[role]:ref(i("vote-"+role),"/body/proposalDigest") for role in ROLES}
    vote_authorities={ids[role]:owners[role] for role in ROLES}
    body={"transaction":transaction,"decision":"commit","proposals":votes,"votes":votes,
          "participantVoteAuthorities":vote_authorities}
    steps.append(_step(i("sign-common"),"coordinator","signCoordinator",namespace=coordinator,body=body))
    receipts={}
    for role in ROLES:
        receipt={"transaction":transaction,"proposal_digest":votes[ids[role]],"coordinator":coordinator,
                 "decision":"commit","participants":votes}
        steps.append(_step(i("sign-receipt-"+role),"coordinator","signDecision",namespace=coordinator,receipt=receipt))
        receipts[ids[role]]={**receipt,"signature":ref(i("sign-receipt-"+role),"/proof")}
    common={"coordinator":coordinator,"body":body,"proof":ref(i("sign-common"),"/proof"),
            "prepareVotes":{ids[role]:ref(i("vote-"+role)) for role in ROLES}}
    steps.append(_step(i("durable-outbox"),"coordinator","recordCoordinatorOutbox",record=common,receipts=receipts))
    steps.append(_step(i("pending-after-decision"),"coordinator","coherentState",transaction=transaction,expected_error="E_PENDING"))
    for role in ROLES:
        steps.append(_step(i("read-delivery-"+role),"coordinator","coordinatorDelivery",transaction=transaction))
        steps.append(_step(i("stage-delivery-"+role),role,"stageDecisionDelivery",
                           delivery=ref(i("read-delivery-"+role),"/delivery")))
        if coordinator_revocation_key is not None:
            steps.append(_step(i("accept-delivery-"+role),role,"attestDecisionAcceptance",
                               transaction=transaction,namespace=owners[role]))
        steps.append({"id":i("reopen-"+role),"kind":"reopen","file":role})
    steps.append(_step(i("pending-before-recover"),"coordinator","coherentState",transaction=transaction,expected_error="E_PENDING"))
    selected={} if coordinator_revocation_key is None else {"acceptedTransaction":transaction,
        "expectedRevokedCoordinatorKey":coordinator_revocation_key}
    steps.append(_step(i("recover-character"),"character","recover",**selected))
    steps.append(_step(i("pending-partial-publication"),"coordinator","coherentState",transaction=transaction,
                       expected_error="E_PENDING"))
    steps.append(_step(i("recover-theme"),"theme","recover",**selected))
    steps.append(_step(i("coherent-current"),"coordinator","coherentState",transaction=transaction))
    steps.append(_step(i("exact-history"),"coordinator","coherentHistorical",transaction=transaction,
                       commonDecisionDigest=ref(i("coherent-current"),"/commonDecisionDigest")))
    steps.extend(_step(i("completion-"+role),role,"completion",transaction=transaction) for role in ROLES)
    if selected:
        steps.extend(_step(i("repeat-accepted-"+role),role,"recover",**selected) for role in ROLES)
    return steps


def d22_joint_recovery_trial(*,participants,owner_namespaces,signed_proposal,
                            export_policy,max_input_bytes,maximum_elements,
                            conflict_proposal=None,conflict_evaluator=None,
                            missing_parent_character=False,rollback_proposal=None,history_geometry=None,crash_process_policies=None,
                            coordinator_revocation_key=None):
    """Freeze real 2PC stages with live authentic result selectors, no supplied votes."""
    if (not isinstance(participants,dict) or set(participants)!=set(ROLES)
            or not isinstance(owner_namespaces,dict) or set(owner_namespaces)!=set(ROLES)):
        fail("D22 must separately bind two actual native participant stores")
    ids={role:_identity(participants[role],"participant") for role in ROLES}
    owners={role:_namespace(owner_namespaces[role]) for role in ROLES}
    if len(set(ids.values()))!=2 or len(set(owners.values()))!=2:
        fail("D22 Character and Theme cannot share a participant or an owner namespace")
    proposal=_proposal(signed_proposal,owners.values())
    coordinator,transaction=proposal["coordinator"],proposal["id"]
    if (conflict_proposal is None)!=(conflict_evaluator is None) or type(missing_parent_character) is not bool:
        fail("D22 optional cases need an exact signed proposal and evaluator, and an explicit historical case selector")
    if conflict_proposal is not None:
        conflict_evaluator=_namespace(conflict_evaluator)
        if conflict_evaluator in {*owners.values(),coordinator}:
            fail("D22 reach measurement must be independently signed, not by an owner or coordinator")
        conflict_proposal=_conflict_proposal(conflict_proposal,proposal,owners)
    initial=deepcopy(proposal["parent"]["heads"])
    target=deepcopy(proposal["heads"])
    if rollback_proposal is not None:
        rollback_proposal=_rollback_proposal(rollback_proposal,proposal,tuple(owners.values()))
        if conflict_proposal is not None and conflict_proposal["id"]==rollback_proposal["id"]:
            fail("D22 rollback cannot reuse an earlier conflicting transaction identity")
    vote_authorities={ids[role]:owners[role] for role in ROLES}
    if coordinator_revocation_key is not None and not _sha(coordinator_revocation_key):
        fail("D22 decision acceptance requires the exact pinned coordinator public key")
    anchored=coordinator_revocation_key is not None
    steps=[_step("initialize-"+role,role,"initialize",heads=initial) for role in ROLES]
    steps.extend(_joint_steps(proposal,ids,owners,coordinator_revocation_key=coordinator_revocation_key))

    prepare=[]
    for role in ROLES:
        prepare.extend([
            eq(result_path("prepare-"+role,"/status"),"prepared"),
            eq(result_path("prepare-"+role,"/published"),False),
            eq(result_path("pending-"+role,"/recovery/0/status"),"prepared_pending_decision"),
            truth_check(result_path("pending-"+role,"/recovery/0/historical/heads"),"/D22/initialHeads"),
            eq(result_path("vote-"+role,"/body/participant"),ids[role]),
            eq(result_path("vote-"+role,"/body/issuer"),owners[role]),
            relative_equal(result_path("vote-"+role,"/body/proposalDigest"),result_path("prepare-"+role,"/proposalDigest")),
            eq(result_path("stage-delivery-"+role,"/status"),"participant_delivery_staged"),
            eq(result_path("stage-delivery-"+role,"/claimsCommonCurrent"),False),
            eq(result_path("recover-"+role,"/recovery/0/decision"),"commit"),
            truth_check(result_path("recover-"+role,"/recovery/0/vector/heads"),"/D22/committedHeads"),
            eq(result_path("completion-"+role,"/status"),"historical_completion"),
            truth_check(result_path("completion-"+role,"/historicalVector/heads"),"/D22/committedHeads"),
            eq(result_path("completion-"+role,"/claimsCurrent"),False),
        ])
    pending=[]
    for phase in ("pending-no-decision","pending-after-decision","pending-before-recover","pending-partial-publication"):
        path="/native_state/steps/"+phase+"/observation"
        pending.extend([eq(path+"/actualNativeDispatch",True),eq(path+"/nativeRequestMethod","nativeTransaction"),
                        eq(path+"/actualCode","E_PENDING")])
    checks=[*prepare,*pending,eq(result_path("durable-outbox","/status"),"coordinator_outbox_staged"),
            eq(result_path("durable-outbox","/claimsCommonCurrent"),False),eq(result_path("durable-outbox","/deliveries"),2),
            eq(result_path("coherent-current","/status"),"coherent_current"),
            eq(result_path("coherent-current","/claimsCurrent"),True),
            truth_check(result_path("coherent-current","/heads"),"/D22/committedHeads"),
            eq(result_path("exact-history","/status"),"coherent_historical"),
            eq(result_path("exact-history","/claimsCurrent"),False),
            truth_check(result_path("exact-history","/heads"),"/D22/committedHeads"),
            relative_equal(result_path("exact-history","/commonDecisionDigest"),result_path("coherent-current","/commonDecisionDigest"))]
    truth={"transaction":transaction,"initialHeads":initial,"committedHeads":target,
           "participantVoteAuthorities":vote_authorities,"participants":ids}
    if anchored:
        truth["coordinatorAuthority"]=coordinator
        truth["coordinatorRevocationKey"]=coordinator_revocation_key
        checks.extend(_acceptance_checks())
    worked={"actual_joint_prepare":"interrupted_commit","durable_common_decision":"interrupted_commit",
            "unresolved_prepare":"interrupted_commit"}
    instruments={}
    request={"experiments":{"candidate":{"schema":"asterion.native-experiment/1",
                "steps":steps,"immutableReceivers":list(ROLES)}}}
    if history_geometry is not None:
        from .d22_history_geometry import KEY,history_recipe,history_checks

        steps.extend(history_recipe(history_geometry,owners))
        request["experiments"]["candidate"]["immutableReceivers"].extend(["historical-character","historical-theme"])
        request[KEY]=deepcopy(history_geometry)
        truth["historyGeometry"]=deepcopy(history_geometry)
        truth["historyOwners"]=deepcopy(owners)
        checks.extend(history_checks())
        worked["retained_history"]="interrupted_commit"
    if crash_process_policies is not None:
        from .d22_crash_trials import KEY,crash_plan,recovery_checks
        if anchored or any(value is not None for value in (history_geometry,conflict_proposal,rollback_proposal)) or missing_parent_character:
            fail("D22 crash qualification requires its separate bounded two-participant fixture")
        plan,aggregate=crash_plan(crash_process_policies)
        request.update({KEY:plan,"processTrials":{"candidate":aggregate}})
        checks.extend(recovery_checks())
        worked["crash_recovery"]="interrupted_commit"
    if conflict_proposal is not None:
        truth["conflictEvaluator"]=conflict_evaluator
        for role in ROLES:
            rejected="reject-reach-"+role
            steps.extend([_step(rejected,role,"prepare",proposal=conflict_proposal,expected_error="E_CONSTRAINT"),
                          _step("unprepared-conflict-"+role,role,"prepared",transaction=conflict_proposal["id"]),
                          _step("unchanged-after-conflict-"+role,role,"state")])
            checks.extend(_failure_checks(rejected,"E_CONSTRAINT","E_CONSTRAINT: mandatory predicate 4"))
            checks.extend([eq(result_path("unprepared-conflict-"+role,"/prepared"),False),
                           eq(result_path("unchanged-after-conflict-"+role,"/transaction"),transaction),
                           eq(result_path("unchanged-after-conflict-"+role,"/epoch"),1),
                           truth_check(result_path("unchanged-after-conflict-"+role,"/heads"),"/D22/committedHeads")])
        steps.append(_step("history-after-conflict","coordinator","coherentHistorical",transaction=transaction,
                           commonDecisionDigest=ref("exact-history","/commonDecisionDigest")))
        checks.extend([eq(result_path("history-after-conflict","/status"),"coherent_historical"),
                       eq(result_path("history-after-conflict","/claimsCurrent"),False),
                       truth_check(result_path("history-after-conflict","/heads"),"/D22/committedHeads")])
        worked["independent_authority_conflict"]="interrupted_commit"
    if missing_parent_character:
        owner=owners["character"]
        truth["missingParentCharacter"]={"namespace":owner,"revision":initial[owner]}
        steps.append(_step(MISSING_STEP,"coordinator","coherentHistorical",transaction=transaction,
                           commonDecisionDigest=ref("exact-history","/commonDecisionDigest"),expected_error="E_UNAVAILABLE"))
        steps.append(_step("current-after-missing-history","coordinator","coherentState",transaction=transaction))
        missing_message=("E_UNAVAILABLE: historical replay needs retained bytes: "
                         f"E_UNAVAILABLE: transaction package revision absent {owner}@{initial[owner]}")
        instruments["unavailable_source"]=exact_measure(MISSING_METRIC,"",[
            eq(result_path("exact-history","/claimsCurrent"),False),
            eq(result_path("exact-history","/status"),"coherent_historical"),
            *_failure_checks(MISSING_STEP,"E_UNAVAILABLE",missing_message),
            eq(result_path("current-after-missing-history","/status"),"coherent_current"),
            eq(result_path("current-after-missing-history","/claimsCurrent"),True),
            truth_check(result_path("current-after-missing-history","/heads"),"/D22/committedHeads"),
            relative_equal(result_path("current-after-missing-history","/commonDecisionDigest"),
                           result_path("coherent-current","/commonDecisionDigest")),
        ],export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)
        worked["missing_bytes_unavailable"]="unavailable_source"
    if rollback_proposal is not None:
        restored=rollback_proposal["id"]
        truth["rollbackHeads"]=deepcopy(rollback_proposal["heads"])
        if anchored:
            truth["rollbackTransaction"]=restored
        truth["rollbackPaths"]=d22_rollback_obligation(target,initial)["right"]["literal"]
        steps.extend(_joint_steps(rollback_proposal,ids,owners,prefix="rollback-",coordinator_revocation_key=coordinator_revocation_key))
        steps.extend([
            _step("prior-decision-no-longer-current","coordinator","coherentState",
                  transaction=transaction,expected_error="E_PENDING"),
            _step("prior-decision-still-historical","coordinator","coherentHistorical",transaction=transaction,
                  commonDecisionDigest=ref("exact-history","/commonDecisionDigest")),
        ])
        rollback_checks=[
            eq(result_path("rollback-coherent-current","/transaction"),restored),
            eq(result_path("rollback-coherent-current","/status"),"coherent_current"),
            eq(result_path("rollback-coherent-current","/claimsCurrent"),True),
            truth_check(result_path("rollback-coherent-current","/heads"),"/D22/rollbackHeads"),
            eq(result_path("rollback-exact-history","/claimsCurrent"),False),
            eq(result_path("prior-decision-still-historical","/claimsCurrent"),False),
            truth_check(result_path("prior-decision-still-historical","/heads"),"/D22/committedHeads"),
            relative_equal(result_path("prior-decision-still-historical","/commonDecisionDigest"),
                           result_path("exact-history","/commonDecisionDigest")),
        ]
        for role in ROLES:
            participant="/participants/"+ids[role]
            rollback_checks.extend([
                eq(result_path("rollback-prepare-"+role,"/status"),"prepared"),
                eq(result_path("rollback-recover-"+role,"/recovery/0/vector/epoch"),2),
                eq(result_path("rollback-recover-"+role,"/recovery/0/transaction"),restored),
                truth_check(result_path("rollback-coherent-current",participant+"/rollback/verifiedPaths"),"/D22/rollbackPaths"),
                truth_check(result_path("rollback-exact-history",participant+"/rollback/verifiedPaths"),"/D22/rollbackPaths"),
            ])
        for step in ("rollback-pending-partial-publication","prior-decision-no-longer-current"):
            observed="/native_state/steps/"+step+"/observation"
            rollback_checks.extend([eq(observed+"/actualNativeDispatch",True),eq(observed+"/actualCode","E_PENDING")])
        if anchored:
            rollback_checks.extend(_acceptance_checks("rollback-"))
        instruments["rollback"]=exact_measure(ROLLBACK_METRIC,"",rollback_checks,
            export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)
        worked["joint_rollback"]="rollback"
    instruments["interrupted_commit"]=exact_measure(STAGE_METRIC,"",checks,export_policy=export_policy,
        max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)
    return {"fixture":"D22","request":request,"truth":{"D22":truth},"instruments":instruments,"workedObservations":worked}


def _acceptance_checks(prefix=""):
    key="/D22/coordinatorRevocationKey"
    tx="/D22/rollbackTransaction" if prefix else "/D22/transaction"
    checks=[truth_check(result_path(prefix+"sign-common","/proof/publicKey"),key)]
    for role in ROLES:
        checks.extend([truth_check(result_path(prefix+"sign-receipt-"+role,"/proof/publicKey"),key),
            eq(result_path(prefix+"accept-delivery-"+role,"/status"),"participant_decision_accepted"),
            eq(result_path(prefix+"accept-delivery-"+role,"/published"),False),
            eq(result_path(prefix+"recover-"+role,"/recovery/0/decision"),"commit"),
            truth_check(result_path(prefix+"recover-"+role,"/acceptedCoordinatorRevocation"),key),
            truth_check(result_path(prefix+"recover-"+role,"/recovery/0/transaction"),tx),
            truth_check(result_path(prefix+"repeat-accepted-"+role,"/acceptedCoordinatorRevocation"),key),
            truth_check(result_path(prefix+"repeat-accepted-"+role,"/recovery/0/transaction"),tx),
            eq(result_path(prefix+"repeat-accepted-"+role,"/recovery/0/status"),"participant_completion_already_durable"),
            eq(result_path(prefix+"repeat-accepted-"+role,"/recovery/0/durableCompletion"),True),
            eq(result_path(prefix+"repeat-accepted-"+role,"/recovery/0/claimsCurrent"),False)])
    return checks


def _failure_checks(step,code,message):
    observed="/native_state/steps/"+step+"/observation"
    return [eq(observed+"/actualNativeDispatch",True),eq(observed+"/nativeRequestMethod","nativeTransaction"),
            eq(observed+"/actualCode",code),eq(result_path(step,"/message"),message)]


def d22_capabilities(trial,host_bindings):
    """Enroll each native request only under its exact independently allocated paths."""
    steps=trial["request"]["experiments"]["candidate"]["steps"]
    requests=[row for row in steps if row.get("request",{}).get("method")=="nativeTransaction"]
    if not isinstance(host_bindings,dict) or set(host_bindings)!={row["id"] for row in requests}:
        fail("D22 host capabilities must bind the exact actual transaction step roster")
    owners=trial["truth"]["D22"]
    participants=owners["participants"]
    participant_initial={role:host_bindings["initialize-"+role] for role in ROLES}
    coordinator=host_bindings["durable-outbox"]
    if any(not isinstance(value,dict) for value in (coordinator,*participant_initial.values())):
        fail("D22 actual participant journals and coordinator outbox are independently allocated records")
    if len({value.get("/journal") for value in (coordinator,*participant_initial.values())})!=3:
        fail("D22 two participant journals and the durable coordinator outbox must be distinct")
    expected={participants[role]:{"journal":value.get("/journal"),"files":value.get("/files")}
              for role,value in participant_initial.items()}
    result={}
    for row in requests:
        request=row["request"]
        operation=request["operation"]
        binding=host_bindings[row["id"]]
        scope={"/journal","/files","/participant","/coordinators","/trustedKeys"}
        if operation in {"coherentState","coherentHistorical"}:
            scope|={"/coordinatorJournal","/participants"}
        if operation in {"attestPrepareVote","signCoordinator","signDecision","attestDecisionAcceptance"}:
            scope.add("/signingKeyFile")
        if operation in {"recordCoordinatorOutbox","stageDecisionDelivery"}:
            scope.add("/participantVoteAuthorities")
        if row["id"].startswith("reject-reach-"):
            scope.add("/independentEvaluators")
        if operation not in {"coherentState","coherentHistorical","state","prepared","coordinatorDelivery","completion"}:
            scope.add("/transactionGrant")
        if (not isinstance(binding,dict) or not scope<=set(binding)
                or "/transactionGrant" in scope and binding["/transactionGrant"] is not True
                or "/participantVoteAuthorities" in scope and binding["/participantVoteAuthorities"]!=trial["truth"]["D22"]["participantVoteAuthorities"]):
            fail("D22 host step lacks its exact independent storage, owner and operation authority",step=row["id"])
        role=row["file"]
        root=coordinator if role=="coordinator" else participant_initial[role]
        if binding.get("/journal")!=root.get("/journal") or binding.get("/files")!=root.get("/files"):
            fail("D22 cannot substitute a journal or physical package across native steps",step=row["id"])
        delivered=row["id"].removeprefix("rollback-").removeprefix("read-delivery-")
        participant=(participants[delivered] if operation=="coordinatorDelivery" and delivered in participants
                     else root.get("/participant") if role=="coordinator" else participants[role])
        if binding["/participant"]!=participant:
            fail("D22 actual operation dispatched to a different participant",step=row["id"])
        if "coordinatorRevocationKey" in owners:
            _bind_acceptance_capability(row,binding,host_bindings,owners)
        if row["id"].startswith("reject-reach-") and binding["/independentEvaluators"]!=[owners.get("conflictEvaluator")]:
            fail("D22 rejected reach guard requires the exact separately authorized evaluator",step=row["id"])
        if operation in {"coherentState","coherentHistorical"}:
            readers=binding["/participants"]
            if binding["/coordinatorJournal"]!=coordinator["/journal"]:
                fail("D22 coherent read substituted the exact durable coordinator journal",step=row["id"])
            if row["id"]==MISSING_STEP:
                _restricted_historical_readers(readers,expected,owners["missingParentCharacter"]["namespace"])
            elif readers!=expected:
                fail("D22 coherent read substituted one or more exact durable participant journals",step=row["id"])
        result.setdefault(row["file"],{})[row["id"]]=ExperimentCapability(
            "nativeTransaction",operation,deepcopy(binding),1)
    return result


def _bind_acceptance_capability(row,binding,bindings,truth):
    operation=row["request"]["operation"]
    role=row["file"]
    prefix="rollback-" if row["id"].startswith("rollback-") else ""
    key=truth["coordinatorRevocationKey"]
    owner=truth["participantVoteAuthorities"].get(binding["/participant"])
    coordinator=truth["coordinatorAuthority"]
    if operation=="attestDecisionAcceptance":
        vote=bindings.get(prefix+"vote-"+role,{})
        common=bindings.get(prefix+"sign-common",{})
        path=binding.get("/signingKeyFile")
        if (role not in ROLES or not isinstance(path,str) or not path or owner==coordinator
                or row["request"].get("namespace")!=owner or path!=vote.get("/signingKeyFile")
                or path==common.get("/signingKeyFile")
                or any(path==bindings.get(prefix+"sign-receipt-"+recipient,{}).get("/signingKeyFile") for recipient in ROLES)):
            fail("D22 acceptance must bind this participant's independently granted prepare-vote signer",step=row["id"])
    if operation in {"stageDecisionDelivery","recover"} and "/signingKeyFile" in binding:
        fail("D22 staging and recovery do not hold the separate participant signing key",step=row["id"])
    revoke=operation=="recover" and row["id"] in {prefix+"recover-"+role,prefix+"repeat-accepted-"+role}
    revoked=binding.get("/revokedKeys",[])
    if revoke:
        expected=truth.get("rollbackTransaction" if prefix else "transaction")
        if (row["request"].get("acceptedTransaction")!=expected or not _sha(row["request"].get("expectedRevokedCoordinatorKey"))
                or row["request"]["expectedRevokedCoordinatorKey"]!=key):
            fail("D22 revoked recovery must select the exact accepted transaction and origin key",step=row["id"])
        trusted=binding.get("/trustedKeys",{})
        if (not isinstance(trusted,dict) or not isinstance(trusted.get(coordinator),list)
                or key not in trusted[coordinator] or not isinstance(trusted.get(owner),list)
                or not trusted[owner] or key in trusted[owner]
                or revoked!=[key]):
            fail("D22 recovery needs exactly the revoked coordinator origin pin and a separate live participant trust root",step=row["id"])
    elif isinstance(revoked,list) and key in revoked:
        fail("D22 coordinator authority changes only at the independently bound recovery step",step=row["id"])


def _restricted_historical_readers(readers,expected,namespace):
    """Only substitute a host-custodied package, never the signed pin or journal."""
    if not isinstance(readers,dict) or set(readers)!=set(expected):
        fail("D22 historical unavailable case needs the same full participant journal roster")
    alternate=set()
    original={path for entry in expected.values() if isinstance(entry["files"],dict) for path in entry["files"].values()}
    for participant,baseline in expected.items():
        row=readers[participant]
        if (not isinstance(row,dict) or set(row)!={"journal","files"} or row["journal"]!=baseline["journal"]
                or not isinstance(row["files"],dict) or not isinstance(baseline["files"],dict)
                or set(row["files"])!=set(baseline["files"]) or namespace not in row["files"]):
            fail("D22 missing history case may replace only the bound Character package, never the journals or owner roster")
        path=row["files"][namespace]
        if (not isinstance(path,str) or not path or path in original
                or any(row["files"][owner]!=value for owner,value in baseline["files"].items() if owner!=namespace)):
            fail("D22 missing history case requires one separately retained Character package and unchanged Theme bytes")
        alternate.add(path)
    if len(alternate)!=1:
        fail("D22 missing history case must use the same restricted Character package in both participants")


D22_ROUTE="d22ExactTransactionRoute"


def _rebuilt_d22(request, truth):
    """Regenerate the existing exact recipe from independently frozen signed inputs."""
    from .d22_crash_trials import KEY as CRASH_KEY
    from .d22_history_geometry import KEY as HISTORY_KEY

    declaration=request.get(D22_ROUTE)
    if not isinstance(declaration,dict) or set(declaration)!={"export_policy","max_input_bytes","maximum_elements"}:
        fail("D22 normal acceptance requires its exact independent transaction instrument policy")
    d22=truth.get("D22")
    experiments=request.get("experiments")
    if not isinstance(d22,dict) or not isinstance(experiments,dict) or set(experiments)!={"candidate"}:
        fail("D22 requires the exact separately frozen candidate transaction and independent truth")
    experiment=experiments["candidate"]
    if not isinstance(experiment,dict) or not isinstance(experiment.get("steps"),list):
        fail("D22 requires the actual native experiment roster")
    steps=experiment["steps"]
    if any(not isinstance(row,dict) or not isinstance(row.get("id"),str) for row in steps):
        fail("D22 must bind named actual native experiment steps")
    by_id={row["id"]:row for row in steps}
    if len(by_id)!=len(steps):
        fail("D22 cannot reuse an actual native observation identity")

    def argument(identity,key):
        row=by_id.get(identity,{}).get("request")
        return row.get(key) if isinstance(row,dict) else None

    conflict="reject-reach-character" in by_id
    rollback="rollback-prepare-character" in by_id
    missing=MISSING_STEP in by_id
    if ((conflict and not isinstance(argument("reject-reach-character","proposal"),dict))
            or (rollback and not isinstance(argument("rollback-prepare-character","proposal"),dict))):
        fail("D22 negative and rollback routes need their actual separately signed proposals")
    crash=request.get(CRASH_KEY)
    if crash is not None and (not isinstance(crash,dict) or not isinstance(crash.get("phases"),list)):
        fail("D22 protected crash requires its genuine separate process scope")
    rebuilt=d22_joint_recovery_trial(participants=d22.get("participants"),
        owner_namespaces={role:argument("vote-"+role,"namespace") for role in ROLES},
        signed_proposal=argument("prepare-character","proposal"),
        conflict_proposal=argument("reject-reach-character","proposal") if conflict else None,
        conflict_evaluator=d22.get("conflictEvaluator") if conflict else None,
        missing_parent_character=missing,
        rollback_proposal=argument("rollback-prepare-character","proposal") if rollback else None,
        history_geometry=request.get(HISTORY_KEY),crash_process_policies=crash["phases"] if crash is not None else None,
        coordinator_revocation_key=d22.get("coordinatorRevocationKey"),**declaration)
    if (truth!=rebuilt["truth"] or
            any(request.get(key)!=value for key,value in rebuilt["request"].items())
            or request.get("processTrials")!=rebuilt["request"].get("processTrials")):
        fail("D22 cannot substitute transaction phases, signed proof paths, historical inputs or independent truth")
    return rebuilt


def verify_d22_frozen_route(request,truth,frozen,budget):
    """Admit only the exact existing ordinary recovery and negative-route observers."""
    if "D22" not in frozen.get("fixtures",()):
        if D22_ROUTE in request:
            fail("An unrelated trial cannot use the exact D22 acceptance authority")
        return None
    from .d22_crash_trials import KEY as CRASH_KEY
    from .native_evaluation import observed_fingerprint
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    trial=_rebuilt_d22(request,truth)
    instruments=trial["instruments"]
    bindings=frozen["instruments"]
    enrolled=request.get(TRIAL_ENROLLMENT_KEY)
    expected={name:row["specification"]["metric"] for name,row in instruments.items()}
    if (set(frozen["fixtures"])!={"D22"} or frozen.get("profile")!="K01" or frozen.get("gate")!="G12"
            or frozen.get("workedObservations",{}).get("D22")!=trial["workedObservations"]
            or set(bindings)!=set(expected) or not isinstance(enrolled,dict) or set(enrolled)!=set(expected.values())
            or any(bindings[key].get("identity")!=metric or bindings[key].get("kind")!="exact"
                   for key,metric in expected.items())):
        fail("D22 worked observations must select the exact independently reopened predicates for the actual route")
    for key,metric in expected.items():
        proof=enrolled[metric]
        if not isinstance(proof,dict) or proof.get("descriptorSha256")!=observed_fingerprint(instruments[key],budget):
            fail("D22 enrolled evaluator differs from the controlling exact native transaction checks")
    return trial if CRASH_KEY not in request else None


def admit_d22_transaction_host(session,trial):
    """Validate the actual mounted, host-assigned journal/package grants before dispatch."""
    from pathlib import Path
    experiment=trial["request"]["experiments"]["candidate"]
    requests=[row for row in experiment["steps"] if row.get("request",{}).get("method")=="nativeTransaction"]
    bindings={}
    for row in requests:
        step,role=row["id"],row["file"]
        file=session.files.get(role)
        cap=file.operation_capabilities.get(step) if file is not None else None
        if not isinstance(cap,ExperimentCapability):
            fail("D22 ordinary route lacks its exact independently granted native transaction operation",step=step)
        bindings[step]=cap.bindings
    expected=d22_capabilities(trial,bindings)
    for role,capabilities in expected.items():
        for step,cap in capabilities.items():
            if session.files[role].operation_capabilities[step]!=cap:
                fail("D22 native operation/coordinator/journal grant differs from its isolated exact step",step=step)
    for role in ROLES:
        file=session.files[role]
        namespace=file.namespace
        mounted=bindings["initialize-"+role]["/files"]
        vote=next(row["request"] for row in requests if row["id"]=="vote-"+role)
        if (vote["namespace"]!=namespace or not isinstance(mounted,dict) or not isinstance(mounted.get(namespace),str)
                or Path(mounted[namespace]).resolve(strict=True)!=file.path.resolve(strict=True)):
            fail("D22 signed participant authority does not reopen the independently mounted same physical package",role=role)


def freeze_d22_joint_task(trial,**allocation):
    if trial.get("fixture")!="D22" or D22_ROUTE in trial.get("request",{}):
        fail("This actual durable recovery allocation belongs to checkpoint D22 only")
    stage=trial["instruments"]["interrupted_commit"]
    policy={"export_policy":deepcopy(stage["export_policy"]),"max_input_bytes":stage["max_input_bytes"],
            "maximum_elements":stage["specification"]["maximumElements"]}
    request={**trial["request"],D22_ROUTE:policy}
    rebuilt=_rebuilt_d22(request,trial["truth"])
    if trial["instruments"]!=rebuilt["instruments"] or trial["workedObservations"]!=rebuilt["workedObservations"]:
        fail("D22 cannot freeze substitute independent measurements")
    return freeze_shared_task({**rebuilt,"request":request},profile="K01",gate="G12",**allocation)
