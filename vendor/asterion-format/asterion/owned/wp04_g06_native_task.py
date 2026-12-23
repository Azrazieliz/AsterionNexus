"""Bounded host-controlled actual ordinary E04 task, pause/reopen and export."""
from pathlib import Path
from time import monotonic

from .contracts import digest
from .ownership import MemoryOwner
from .wp04_continuous_observation import fail
from .wp04_d24_task_runner import capture_durable


OPERATIONS={"submit","run","state","checkpoint","pause","resume","receipt","artifactInfo","readArtifact"}


def _controller(experiment,role,controller):
    if (not isinstance(controller,dict) or set(controller)!=OPERATIONS|{"maximumActivations"}
            or type(controller["maximumActivations"]) is not int
            or not 1<=controller["maximumActivations"]<=experiment.grant.maximum_steps):
        fail("G06 actual task controller needs an exact allocated finite stage frontier")
    if any(not isinstance(controller[k],str) or not controller[k] for k in OPERATIONS):
        fail("G06 ordinary task operations require actual distinct host capability identities")
    available=experiment.files[role].operation_capabilities
    journals=set()
    for operation in OPERATIONS:
        capability=available.get(controller[operation])
        if (capability is None or capability.method!="nativeTask" or capability.operation!=operation
                or not isinstance(capability.bindings.get("/journal"),str)):
            fail("G06 native journal operation was not actually independently authorized",operation=operation)
        journals.add(Path(capability.bindings["/journal"]).resolve())
    if len(journals)!=1:
        fail("G06 exact journal control cannot substitute another private scheduler")
    return next(iter(journals))


def _step(experiment,role,controller,operation,deadline,owner,**inputs):
    return experiment._invoke(role,{"method":"nativeTask","operation":operation,"hostBinding":controller[operation],**inputs},
                              deadline,owner)[0]


def _exact_view(checkpoint,spec,stage):
    if checkpoint.get("task_spec")!=spec or checkpoint.get("stage")!=stage:
        fail("G06 stage readback escaped the exact frozen native task")
    return digest(checkpoint)


def run_g06(experiment,role,recipe,deadline,retained,*,d18_dependencies=False):
    keys={"spec","controllers","adverseSpec","exportLimit"}
    paired=isinstance(recipe,dict) and recipe.get("paired") is True
    if (not isinstance(recipe,dict) or set(recipe)!=(keys|{"paired"} if paired else keys) or role!=experiment.primary
            or set(experiment.files)!=({role,"original"} if paired else {role}) or experiment.files[role].profile!="E04"):
        fail("G06 stage driver admits only one ordinary exact independent E04 producer")
    if paired:
        producer,original=experiment.files[role],experiment.files["original"]
        if (producer.namespace==original.namespace or producer.path.resolve()==original.path.resolve() or
                original.allowed_effects or original.operation_capabilities or original.options.get("edit") is True):
            fail("G06 paired playback must physically separate its immutable held-out producer and original reads")
        for dependency in experiment.options[role].get("dependencies",()):
            if (not isinstance(dependency,dict) or dependency.get("revision")==original.revision or
                    not isinstance(dependency.get("path"),str) or Path(dependency["path"]).resolve()==original.path.resolve()):
                fail("G06 producer must not be opened with its independent held-out originals mounted")
    spec=recipe["spec"]
    controllers=recipe["controllers"]
    modes={"uninterrupted","reopened"}|({"adverse"} if recipe["adverseSpec"] is not None else set())
    if not isinstance(controllers,dict) or set(controllers)!=modes:
        fail("G06 independently enrolled controls omit the real uninterrupted, reopened or adverse run")
    if len({_controller(experiment,role,controller) for controller in controllers.values()})!=len(controllers):
        fail("G06 comparisons must have mutually isolated private journals")
    if type(recipe["exportLimit"]) is not int or not 3<=recipe["exportLimit"]<=experiment.grant.maximum_steps:
        fail("G06 native frame and codec extent cannot exceed the actual task budget")
    pivot=run_one(experiment,role,spec,controllers["uninterrupted"],deadline,retained,mode="uninterrupted")
    resumed=run_one(experiment,role,spec,controllers["reopened"],deadline,retained,mode="reopened",
                    d18_dependencies=d18_dependencies)
    if (pivot["digest"]!=resumed["digest"] or pivot["spec"]!=resumed["spec"] or pivot["stage"]!=resumed["stage"]
            or not 0<resumed["mechanicalReopenStage"]<resumed["stage"]):
        fail("G06 authenticated stage recovery changed actual native mechanics, raster lineage, or emitted output")
    adverse=None
    if recipe["adverseSpec"] is not None:
        adverse=run_one(experiment,role,recipe["adverseSpec"],controllers["adverse"],deadline,retained,mode="adverse")
    catalog={}
    if not isinstance(resumed["journalArtifacts"],list) or not recipe["exportLimit"]+1<=len(resumed["journalArtifacts"])<=recipe["exportLimit"]+3:
        fail("G06 authentic terminal journal did not retain every expected PNG and the bounded complete conventional export")
    for identity in resumed["journalArtifacts"]:
        with MemoryOwner(experiment.budget) as transient:
            info=_step(experiment,role,controllers["reopened"],"artifactInfo",deadline,transient,
                       task=spec["id"],stage=resumed["stage"],artifact=identity)
            name=info.get("name")
            if not isinstance(name,str) or not name or name in catalog:
                fail("G06 ordinary opened archive retained an ambiguous raster attachment")
            catalog[name]=identity
            retained.claim(catalog)
    output={"result":resumed["result"],"terminalNativeTask":{"artifactJournalNames":catalog,
                "task":spec["id"],"stage":resumed["stage"],"operation":spec["entry"]["operation"],
                **{k:spec["entry"][k] for k in ("namespace","revision","mechanism")}},
            "ordinaryTaskReplay":{"stage":resumed["stage"],"spec":resumed["spec"],"terminalStateSha256":resumed["digest"],
                "actualReopenedStage":resumed["mechanicalReopenStage"],"actualReopenedCheckpoint":resumed["mechanicalReopenCheckpoint"]},
            "adverse":adverse}
    if d18_dependencies:
        output["d18ActualDependencyStages"]=resumed["d18ActualDependencyStages"]
    retained.claim(output)
    return output,{"operation":"nativeTask","terminalStage":resumed["stage"],"nativeOperation":spec["entry"]["operation"],
                   "sourceNamespace":spec["entry"]["namespace"],"sourceRevision":spec["entry"]["revision"],"actualDurableOutput":True}


def run_one(experiment,role,spec,controller,deadline,retained,*,mode,d18_dependencies=False):
    file=experiment.files[role]
    entry=spec["entry"]
    task=spec["id"]
    if (spec["continuation_protocol"]!="asterion.continuation/1" or not isinstance(task,str) or not task
            or not entry["operation"].startswith("produce/spatial-render-task/")
            or (entry["namespace"],entry["revision"])!=(file.namespace,file.revision)):
        fail("G06 must invoke the exact authored ordinary signed spatial render task")
    with MemoryOwner(experiment.budget) as transient:
        started=_step(experiment,role,controller,"submit",deadline,transient,spec=spec)
        state=started["task"]
        if state.get("id")!=task or state.get("stage")!=0 or state.get("status")!="queued":
            fail("G06 actual native scheduler must start on a fresh private unexecuted journal")
        fingerprint=state["spec"]
    from .spatial_contact_projector_native import LOOP_SEAM
    authored=spec["request"].get("nativeDynamics",{})
    d18_loop=(d18_dependencies and authored.get("periodic") is True
              and authored.get("affineProjectorConstraints",{}).get("periodicSeam")==LOOP_SEAM)
    stage=0
    reopened=0
    recovered_pin=None
    for _ in range(controller["maximumActivations"]):
        if monotonic()>=deadline:
            fail("G06 stage controller exhausted the independently frozen wall grant")
        with MemoryOwner(experiment.budget) as transient:
            row=_step(experiment,role,controller,"run",deadline,transient,task=task)
            result=row["task"]
            if (row.get("stageExecuted") is not True or row.get("incomplete") or result.get("id")!=task
                    or result.get("spec")!=fingerprint or result.get("stage")!=stage+1):
                fail("G06 natural ordinary E04 task did not advance its exact committed stage")
            stage+=1
            status=result["status"]
        if status in ("completed","failed"):
            break
        if status!="queued":
            fail("G06 ordinary source window stopped before finishing its exact work")
        if mode=="reopened" and not reopened:
            with MemoryOwner(experiment.budget) as transient:
                observed=_step(experiment,role,controller,"state",deadline,transient,task=task)
                check=observed["checkpoint"]
                frontier=check["native_state"]
                phase="retained-periodic-verified-interval" if d18_loop else "retained-native-solver-step"
                if check.get("phase")!=phase or frontier.get("completedMechanicalSteps",0)!=1:
                    continue
                spatial=check["continuation"]["spatial"]
                frames=spatial["frontier"]["replay"]["frames"] if d18_loop else spatial["frames"]
                if frontier["completedFrames"]!=0 or frontier["outputs"] or not frames:
                    fail("G06 pause must occur after actual mechanics and before any public render")
                if d18_loop and (len(frames)!=1 or spatial["planned"]["motion"]["actualAffineContactProjection"].get("periodicSeam")!=LOOP_SEAM):
                    fail("D18 must reopen a real verified periodic integration interval retaining its leased phase boundary")
                recovered_pin=_exact_view(check,fingerprint,stage)
            with MemoryOwner(experiment.budget) as transient:
                _step(experiment,role,controller,"pause",deadline,transient,task=task,reason={"qualification":"wp04-g06"})
            experiment._close_file(role)
            experiment._open(role)
            with MemoryOwner(experiment.budget) as transient:
                locked=_step(experiment,role,controller,"state",deadline,transient,task=task)
                retained_check=_step(experiment,role,controller,"checkpoint",deadline,transient,task=task,stage=stage)
                if (locked["task"]["status"]!="paused" or _exact_view(locked["checkpoint"],fingerprint,stage)!=recovered_pin
                        or _exact_view(retained_check["checkpoint"],fingerprint,stage)!=recovered_pin):
                    fail("G06 native session reopen cannot lose or replace the frozen mechanical boundary")
                archived=retained_check["checkpoint"]["continuation"]["spatial"]
                if spec["request"]["nativeDynamics"].get("liquidChannel") and (
                        archived["liquidFrontier"]["schema"]!="asterion.native-liquid-window-frontier/2"
                        or archived["liquidFrontier"]["state"]!=archived["current"]):
                    fail("G06 interrupted wet trajectory lost its actual conserved physical frontier")
            with MemoryOwner(experiment.budget) as transient:
                _step(experiment,role,controller,"resume",deadline,transient,task=task)
            reopened=stage
    else:
        fail("G06 ordinary spatial task exhausted its actual bounded number of activations")
    with MemoryOwner(experiment.budget) as transient:
        terminal=_step(experiment,role,controller,"state",deadline,transient,task=task)
        check=terminal["checkpoint"]
        _exact_view(check,fingerprint,stage)
        result=check["native_state"]
        if status=="failed":
            if mode!="adverse" or result["outputs"] or result["objects"] or result["artifacts"]:
                fail("G06 adverse solver may reject without output; ordinary approved scenes may not")
            evidence=result["mechanicalFailure"]["result"]["continuousVerification"]["geometry"]
            if evidence["state"] not in ("violating","unresolved"):
                fail("G06 adverse run must fail a real actual native continuous geometry check")
            answer={"terminal":"rejected","continuousEvidence":evidence}
        else:
            if check.get("execution_status")!="completed" or not result.get("outputs"):
                fail("G06 scheduler did not preserve an actual native terminal output")
            # Deliberately exclude volatile artifact execution receipt counters.
            proof={**result,"artifacts":[{k:v for k,v in a.items() if k!="originReceipt"} for a in result["artifacts"]]}
            answer={"terminal":"completed","digest":digest(proof),"stage":stage,"spec":fingerprint}
            if mode in ("reopened","adverse"):
                answer["result"]=result
            if mode=="reopened":
                answer.update(journalArtifacts=check["artifacts"],mechanicalReopenStage=reopened,mechanicalReopenCheckpoint=recovered_pin)
        retained.claim(answer)
        if d18_dependencies:
            if mode!="reopened" or answer["terminal"]!="completed":
                fail("D18 cannot use an incomplete or adverse G06 native journal as impact evidence")
            stages=[]
            for ordinal in range(1,stage+1):
                if monotonic()>=deadline:
                    fail("D18 authenticated mechanical dependency readback exceeded the frozen wall grant")
                with MemoryOwner(experiment.budget) as transient:
                    receipt=_step(experiment,role,controller,"receipt",deadline,transient,task=task,stage=ordinal)
                    actual=receipt.get("receipt",{}).get("actual",{})
                    observed=receipt.get("receiptDigest")
                    if (receipt.get("task")!=task or receipt.get("stage")!=ordinal or receipt.get("historical") is not True
                            or not isinstance(observed,str) or len(observed)!=64 or not isinstance(actual,dict)
                            or (actual.get("namespace"),actual.get("revision"),actual.get("mechanism"))!=
                               (entry["namespace"],entry["revision"],entry["mechanism"])
                            or not isinstance(actual.get("dependencies"),list)):
                        fail("D18 affected G06 case lacks its real complete ordinary native stage dependency receipt")
                    stages.append({"stage":ordinal,"receiptDigest":observed,"dependencies":actual["dependencies"]})
                    retained.claim(stages)
            answer["d18ActualDependencyStages"]=stages
            retained.claim(answer)
        return answer


def capture_g06(experiment,role,output,handle,selector,recipe,deadline):
    witness=output["terminalNativeTask"]
    name=handle.get("taskArtifactName") if isinstance(handle,dict) else None
    if name not in witness["artifactJournalNames"]:
        fail("G06 requested artifact did not come from the independently reopened retained journal")
    catalog=witness["artifactJournalNames"]
    return capture_durable(experiment,role,{"terminalNativeTask":{**witness,"journalArtifacts":[catalog[name]]}},
                           handle,{**selector,"kind":"g06-task-codec"},recipe["controllers"]["reopened"],deadline)
