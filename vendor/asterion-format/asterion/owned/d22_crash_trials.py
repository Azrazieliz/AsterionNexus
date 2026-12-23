"""Opt-in D22 failure injection with killed local workers and exact durable state."""
from __future__ import annotations

from pathlib import Path
import os
import re
import signal
import time

from .contracts import OwnedFault, digest
from .conformance import reserved
from .native_evaluation import observed_fingerprint
from .native_experiments import resolve_observed
from .ownership import MemoryOwner
from .wp03_visual_trials import eq, result_path


KEY="d22Crash"
SCHEMA="asterion.d22-observed-process-crash/1"
OUTPUT="d22ProcessCrashes"
BOUNDARIES=("prepare-theme","durable-outbox")
COUNTERS=("maximumWork","maximumOutputBytes","maximumCpuNanoseconds","maximumWallNanoseconds")
ID=re.compile(r"[A-Za-z0-9_-]{1,160}")


def fail(message,**details):
    raise OwnedFault("incomplete_d22_crash",message,**details)


def crash_plan(policies):
    from .process_trial import process_policy

    if not isinstance(policies,list) or len(policies)!=3:
        fail("D22 crash trial needs separately admitted bounds for all three actual workers")
    phases=[process_policy(policy) for policy in policies]
    if any(phase["requireCpuDispatch"] for phase in phases):
        fail("D22 crash measures durable native transactions, not accelerator dispatch")
    aggregate={key:sum(phase[key] for phase in phases) if key in COUNTERS else max(phase[key] for phase in phases)
               for key in phases[0] if key!="requireCpuDispatch"}
    aggregate["requireCpuDispatch"]=False
    process_policy(aggregate)
    return {"schema":SCHEMA,"phases":phases,"boundaries":list(BOUNDARIES)},aggregate


def verify_crash_request(request,frozen):
    plan=request.get(KEY)
    observed=frozen.get("workedObservations",{}).get("D22",{})
    if plan is None:
        if "crash_recovery" in observed:
            fail("D22 crash evidence cannot be a session reopen or ordinary transaction success")
        return None
    if (not isinstance(plan,dict) or set(plan)!={"schema","phases","boundaries"}
            or plan["schema"]!=SCHEMA or plan["boundaries"]!=list(BOUNDARIES)
            or set(frozen.get("fixtures",()))!={"D22"} or frozen.get("profile")!="K01"
            or observed.get("crash_recovery")!="interrupted_commit"
            or set(request.get("experiments",{}))!={"candidate"}):
        fail("Only the separately frozen D22 actual transaction may admit a protected crash")
    regenerated,aggregate=crash_plan(plan["phases"])
    if plan!=regenerated or request.get("processTrials")!={"candidate":aggregate}:
        fail("D22 crash workers exceed the exact aggregate process grant")
    cut_recipe(request["experiments"]["candidate"])
    return plan


def cut_recipe(experiment):
    """Precisely slice existing protocol steps; never crash at a generic step."""
    from .d22_transaction_trials import _joint_steps, _step, ROLES

    steps=experiment.get("steps")
    if (set(experiment)!={"schema","immutableReceivers","steps"} or not isinstance(steps,list)
            or len(steps)<8 or set(experiment.get("immutableReceivers",()))!=set(ROLES)):
        fail("D22 crash is restricted to the enrolled two-participant transaction alone")
    rows={step["id"]:step for step in steps}
    if not {"prepare-character","vote-character","vote-theme","sign-common",*BOUNDARIES}<=set(rows):
        fail("D22 crash recipe lacks its durable native prepare/vote/outbox boundaries")
    proposal=rows["prepare-character"]["request"]["proposal"]
    owners={role:rows["vote-"+role]["request"]["namespace"] for role in ROLES}
    authorities=rows["sign-common"]["request"]["body"]["participantVoteAuthorities"]
    participants={role:next((key for key,owner in authorities.items() if owner==owners[role]),None) for role in ROLES}
    transaction=proposal["id"]
    if (not isinstance(transaction,str) or not ID.fullmatch(transaction)
            or any(not isinstance(value,str) or not ID.fullmatch(value) for value in participants.values())
            or len(set(participants.values()))!=2 or len(set(owners.values()))!=2):
        fail("D22 crash requires two exact distinct bounded native participants and transaction identity")
    expected=[_step("initialize-"+role,role,"initialize",heads=proposal["parent"]["heads"]) for role in ROLES]
    expected.extend(_joint_steps(proposal,participants,owners))
    if steps!=expected:
        fail("D22 crash cannot alter the exact signed native journal protocol or add other operations")
    ids=[row["id"] for row in steps]
    boundaries=[0,*[ids.index(name)+1 for name in BOUNDARIES],len(steps)]
    return proposal,participants,[steps[lo:hi] for lo,hi in zip(boundaries,boundaries[1:])]


def _cross_phase(value,prior,budget,depth=0):
    budget.charge(work=1)
    if depth>128:
        fail("D22 cross-worker reference depth exceeded")
    if isinstance(value,dict):
        if set(value)=={"observedStep","pointer"}:
            return resolve_observed(value,prior,budget) if value["observedStep"] in prior else dict(value)
        return {key:_cross_phase(item,prior,budget,depth+1) for key,item in value.items()}
    if isinstance(value,list):
        return [_cross_phase(item,prior,budget,depth+1) for item in value]
    return value


def journal_bindings(config,participants):
    files=config["files"]
    directories={}
    for role,step in (("character","initialize-character"),("theme","initialize-theme"),("coordinator","durable-outbox")):
        file=files[role]
        cap=file["operation_capabilities"][step]
        value=cap["bindings"]
        path=Path(value["/journal"])
        root=Path(file["writable_root"])
        resolved=path.resolve(strict=False)
        if not resolved.is_relative_to(root) or (role in participants and value["/participant"]!=participants[role]):
            fail("D22 crash targets only the exact independently granted native journal paths",role=role)
        directories[role]=resolved
    if len(set(directories.values()))!=3:
        fail("D22 crash participant and coordinator journals must be independently allocated")
    # Native read-only coherent admission opens the existing coordinator
    # journal lock even before a decision exists. The host must allocate
    # that actual empty journal; the observer must not manufacture one.
    lock=directories["coordinator"]/"LOCK"
    if lock.is_symlink() or not lock.is_file():
        fail("D22 first pending read needs an independently initialized empty native coordinator journal lock")
    return directories


def checkpoint_proof(name,stage,prior,proposal,journals,maximum,budget):
    """Observe actual immutable journal records before interrupting the worker."""
    from .process_trial import read_record

    tx=proposal["id"]
    if name not in BOUNDARIES:
        fail("Unrecognized protected D22 crash frontier")
    observed=stage["native"]["steps"]
    common=journals["coordinator"]/("coordinator-"+tx+".json")
    if name==BOUNDARIES[0]:
        hashes={}
        for role in ("character","theme"):
            row=observed["prepare-"+role]
            raw=read_record(journals[role]/("prepare-"+tx+".json"),maximum,budget)
            retained=read_record(journals[role]/("retain-"+tx+".json"),maximum,budget)
            if (raw!=proposal or row["observation"].get("operation")!="nativeTransaction"
                    or row["observation"].get("nativeOperation")!="prepare" or row["result"].get("status")!="prepared"
                    or row["result"].get("published") is not False or retained!={"roots":raw["retention_roots"]}):
                fail("No actual durable exact participant prepare/retention to interrupt")
            if os.path.lexists(journals[role]/("decision-"+tx+".json")):
                fail("D22 prepare-only frontier already has a participant decision")
            hashes[role]={"prepareDigest":digest(raw),"retentionDigest":digest(retained)}
        if os.path.lexists(common):
            fail("No-decision D22 crash cannot observe a previously durable common decision")
        return {"boundary":name,"transaction":tx,"prepared":hashes,"commonDecisionPresent":False}
    steps={**prior,**observed}
    row=observed["durable-outbox"]
    actual=read_record(common,maximum,budget)
    expected=stage["experimentRecipe"]["steps"][-1]
    expected=resolve_observed(expected["request"]["record"],steps,budget)
    if (actual!=expected or actual["body"]["transaction"]!=tx or actual["body"]["decision"]!="commit"
            or row["observation"].get("operation")!="nativeTransaction"
            or row["observation"].get("nativeOperation")!="recordCoordinatorOutbox"
            or row["result"].get("status")!="coordinator_outbox_staged" or row["result"].get("deliveries")!=2
            or row["result"].get("claimsCommonCurrent") is not False
            or any(os.path.lexists(journals[role]/("decision-"+tx+".json")) for role in ("character","theme"))):
        fail("No actual exact durable signed common decision before participant publication")
    return {"boundary":name,"transaction":tx,"commonDecisionPresent":True,"commonRecordDigest":digest(actual)}


def recovery_checks():
    root="/native_state/"+OUTPUT
    checks=[]
    for index,name in enumerate(BOUNDARIES):
        pos=root+"/phases/"+str(index)
        checks.extend([eq(pos+"/boundary",name),eq(pos+"/signal",int(signal.SIGKILL)),
                       eq(pos+"/terminationObserved",True),eq(pos+"/proof/commonDecisionPresent",index==1)])
    checks.extend([eq(root+"/allDistinctProcessLifetimes",True),eq(root+"/sameNativeJournalAllocation",True),
                   eq(root+"/finalWorkerExit",0),eq(result_path("coherent-current","/claimsCurrent"),True)])
    return checks


def _patch_progress(path,record,maximum,budget):
    from .process_trial import atomic_record

    with reserved(budget,maximum*4+65536):
        atomic_record(path,record,maximum)


def run_crash(host,identity,side,experiment,plan,*,store,budget,grants,config):
    """Persist each acknowledged SIGKILL before the next fresh worker. An
    interrupted controller cannot invent a missing wait status or rerun a
    potentially effectful partially observed phase."""
    import fcntl
    from .process_trial import read_record

    if side!="candidate":
        fail("D22 crash comparison is the exact isolated candidate only")
    from .d22_transaction_trials import d22_capabilities

    proposal,participants,chunks=cut_recipe(experiment)
    rows={step["id"]:step for step in experiment["steps"]}
    binding_truth={"participants":participants,"participantVoteAuthorities":{
        participant:rows["vote-"+role]["request"]["namespace"] for role,participant in participants.items()}}
    bindings={}
    for step in rows.values():
        if step.get("request",{}).get("method")!="nativeTransaction":
            continue
        capability=config["files"][step["file"]]["operation_capabilities"].get(step["id"])
        if (not isinstance(capability,dict) or capability["method"]!="nativeTransaction"
                or capability["operation"]!=step["request"]["operation"] or capability["maximum_calls"]!=1):
            fail("D22 crash allocation differs from its single exact native call endpoints")
        bindings[step["id"]]=capability["bindings"]
    d22_capabilities({"truth":{"D22":binding_truth},"request":{"experiments":{"candidate":experiment}}},bindings)
    journals=journal_bindings(config,participants)
    key=digest({"schema":SCHEMA,"identity":identity,"side":side,"experiment":digest(experiment),
                "plan":plan,"allocation":digest(config)})
    root=store.root()/("d22-crash-"+key)
    root.mkdir(exist_ok=True,mode=0o700)
    if root.is_symlink() or not root.is_dir():
        fail("D22 crash observer requires its own protected retained directory")
    lock=os.open(root/"lock",os.O_RDWR|os.O_CREAT|os.O_NOFOLLOW,0o600)
    maximum=max(phase["maximumRecordBytes"] for phase in plan["phases"])
    try:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            fail("A D22 crash observer is already active for this exact trial")
        with MemoryOwner(budget) as retained:
            prior,receipts,processes={},[],[]
            pins=None
            deadline=time.monotonic_ns()+sum(phase["maximumWallNanoseconds"] for phase in plan["phases"])
            for index,(chunk,policy) in enumerate(zip(chunks,plan["phases"],strict=True)):
                boundary=BOUNDARIES[index] if index<len(BOUNDARIES) else None
                path=root/("phase-"+str(index)+".json")
                with MemoryOwner(budget) as stage_owner:
                    actual_experiment={**experiment,"steps":_cross_phase(chunk,prior,budget)}
                    stage_owner.claim(actual_experiment)
                    stage_digest=digest(actual_experiment)
                    if os.path.lexists(path):
                        saved=read_record(path,maximum,budget)
                        stage_owner.claim(saved)
                        if (saved.get("key")!=key or saved.get("index")!=index or saved.get("experiment")!=stage_digest
                                or saved.get("status")!="observed"):
                            fail("D22 controller interruption lacks a retained observed phase; no unverified replay or success",phase=index)
                        stage=saved["evidence"]
                    else:
                        if index==0 and any(os.path.lexists(directory/name) for directory in journals.values()
                                for name in ("CURRENT","prepare-"+proposal["id"]+".json","coordinator-"+proposal["id"]+".json")):
                            fail("D22 first worker requires fresh isolated journals, not previously prepared or decided state")
                        _patch_progress(path,{"key":key,"index":index,"experiment":stage_digest,"status":"admitted"},maximum,budget)
                        remaining=deadline-time.monotonic_ns()
                        if remaining<=0:
                            fail("D22 crash choreography exhausted its aggregate wall-clock grant")
                        def proof(evidence):
                            return checkpoint_proof(boundary,{**evidence,"experimentRecipe":actual_experiment},
                                                    prior,proposal,journals,policy["maximumRecordBytes"],budget)
                        stage=host._run_phase(actual_experiment,{**policy,"maximumWallNanoseconds":min(remaining,policy["maximumWallNanoseconds"])},
                            store=store,budget=budget,grants=grants,config=config,
                            crash_boundary=boundary,prove_boundary=proof if boundary is not None else None,
                            d22_parent=os.getpid())
                        stage_owner.claim(stage)
                        _patch_progress(path,{"key":key,"index":index,"experiment":stage_digest,"status":"observed","evidence":stage},maximum,budget)
                    actual={name:value for name,value in stage.items() if name!="retainedDigest"}
                    state=stage["native"]
                    process=state["processObservation"]
                    folded={k:state[k] for k in ("files","receiversBefore","receiversAfter","receiverUnchanged")}
                    if (observed_fingerprint(actual,budget)!=stage["retainedDigest"] or stage["experiment"]!=stage_digest
                            or stage["artifacts"] or set(state["steps"])!={step["id"] for step in chunk}
                            or [row["step"] for row in stage["receipts"]]!=[step["id"] for step in chunk]
                            or (pins is not None and pins!=folded) or folded["receiverUnchanged"] is not True
                            or process.get("exitCode")!=(0 if boundary is None else -int(signal.SIGKILL))
                            or process.get("resourceLimitsSatisfied") is not True):
                        fail("D22 surviving phase did not reopen the exact same sources and immutable execution evidence")
                    stopped=state.get("d22Stop")
                    if boundary is not None and (not isinstance(stopped,dict) or stopped.get("boundary")!=boundary
                            or stopped.get("terminationObserved") is not True):
                        fail("D22 scope lacks positive kernel observation of the exact interrupted child")
                    if boundary is None and stopped is not None:
                        fail("D22 final phase must finish in a fresh normal process")
                    processes.append({"pid":process["kernelConfinement"]["pid"],"elapsed":process["wallNanoseconds"],
                        "cpu":process["cpuNanoseconds"],"exit":process["exitCode"],"stop":stopped})
                    pins=folded
                    prior.update(state["steps"])
                    receipts.extend(stage["receipts"])
                    retained.claim([prior,receipts,processes,pins])
            if (len({item["pid"] for item in processes})!=3
                    or any(sum(item[field] for item in processes)>sum(phase[limit] for phase in plan["phases"])
                        for field,limit in (("elapsed","maximumWallNanoseconds"),("cpu","maximumCpuNanoseconds")))):
                fail("D22 did not observe three independent protected process lifetimes under the aggregate grant")
            observed={"experiment":digest(experiment),**pins,"steps":prior,
                OUTPUT:{"schema":SCHEMA,"phases":[process["stop"] for process in processes[:-1]],
                        "allDistinctProcessLifetimes":True,"sameNativeJournalAllocation":True,"finalWorkerExit":processes[-1]["exit"]}}
            evidence={"schema":"asterion.retained-native-trial/1","phase":"complete","profile":config["files"][config["primary"]]["profile"],
                      "experiment":digest(experiment),"native":observed,"receipts":receipts,"artifacts":{}}
            retained.claim(evidence)
            evidence["retainedDigest"]=observed_fingerprint(evidence,budget)
            return evidence
    finally:
        os.close(lock)
