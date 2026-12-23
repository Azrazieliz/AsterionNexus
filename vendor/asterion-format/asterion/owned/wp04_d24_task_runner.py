"""Future D24 native journal driver. Only the authorized trial may call it."""
from hashlib import sha256
import os
from pathlib import Path
import tempfile
import time

from .conformance import Artifact, reserved
from .contracts import OwnedFault,digest
from .native_experiments import MeteredExperimentResources
from .ownership import MemoryOwner


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","D24 ordinary native task: "+message)


def run_durable(experiment,role,resolved,controller,deadline,owner):
    """Drive the existing durable scheduler, without importing output bytes.

    The native host alone admits producer/lease/journal paths. No fallback
    plan, direct Python production or unbounded retry is possible.
    """
    required={"run","state","receipt","artifactInfo","readArtifact","maximumActivations"}
    if (set(controller)!=required or set(resolved)!={"method","operation","hostBinding","spec"}
            or resolved["method"]!="nativeTask" or resolved["operation"]!="submit"
            or type(controller["maximumActivations"]) is not int
            or not 1<=controller["maximumActivations"]<=experiment.grant.maximum_steps
            or any(not isinstance(v,str) or not v for k,v in controller.items() if k!="maximumActivations")):
        fail("task control must be a bounded exact host-granted operation set")
    spec=resolved["spec"]
    task=spec["id"]
    session=experiment.files[role]
    entry=spec["entry"]
    if (not isinstance(task,str) or not task or spec.get("continuation_protocol")!="asterion.continuation/1"
            or (entry["namespace"],entry["revision"])!=(session.namespace,session.revision)):
        fail("durable task must execute the ordinary exact enrolled producer revision")
    submitted,_=experiment._invoke(role,resolved,deadline,owner)
    if not isinstance(submitted.get("task"),dict) or submitted["task"].get("id")!=task:
        fail("normal native scheduler did not admit the actual task")
    state=submitted["task"]
    # Queued immutable boundaries are retained by the real journal; do not
    # transfer and retain full intermediate state for each activation.
    for _ in range(controller["maximumActivations"]):
        if state.get("status")=="completed":
            break
        if state.get("status")!="queued" or time.monotonic()>=deadline:
            fail("ordinary native task did not remain runnable")
        with MemoryOwner(experiment.budget) as transient:
            row,_=experiment._invoke(role,{"method":"nativeTask","operation":"run",
                "hostBinding":controller["run"],"task":task},deadline,transient)
            if row.get("stageExecuted") is not True or row.get("incomplete") or row["task"].get("id")!=task:
                fail("ordinary scheduler did not observe a committed native stage")
            produced=row["task"]
            if produced.get("stage")!=state["stage"]+1 or produced["spec"]!=state["spec"]:
                fail("native task journal advanced a different immutable continuation")
            state={key:produced[key] for key in ("id","spec","stage","status","checkpoint")}
    if state.get("status")!="completed":
        fail("ordinary native task exceeded its independently allocated stage frontier")
    terminal,_=experiment._invoke(role,{"method":"nativeTask","operation":"state",
        "hostBinding":controller["state"],"task":task},deadline,owner)
    check=terminal.get("checkpoint",{})
    if (terminal.get("task",{}).get("id")!=task or check.get("execution_status")!="completed"
            or check.get("task_spec")!=state["spec"] or check.get("stage")!=state["stage"]):
        fail("ordinary terminal checkpoint changed before independent reopen")
    if not 1<=state["stage"]<=controller["maximumActivations"] or not isinstance(check.get("artifacts"),list):
        fail("completed journal stage frontier or artifact roster exceeded the actual frozen bound")
    lineage={}
    # Native router lineage is stage-local. Reopen every relevant actual
    # authenticated checkpoint rather than dropping the original/clip reads
    # performed before the final pure export activation.
    for index in range(1,state["stage"]+1):
        with MemoryOwner(experiment.budget) as transient:
            row,_=experiment._invoke(role,{"method":"nativeTask","operation":"receipt",
                "hostBinding":controller["receipt"],"task":task,"stage":index},deadline,transient)
            receipt=row["receipt"]
            invocation=receipt["actual"]
            if (receipt.get("spec")!=state["spec"] or invocation.get("taskBinding",{}).get("task")!=task
                    or invocation.get("taskBinding",{}).get("stage")!=index or
                    any(invocation.get(key)!=entry[key] for key in ("namespace","revision","mechanism"))):
                fail("an actual native task receipt escaped the exact committed source execution")
            actual=invocation.get("dependencies")
            if not isinstance(actual,list):
                fail("ordinary committed stage omitted its native dependency receipts")
            for item in actual:
                lineage[digest(item)]=item
            owner.claim(lineage)
    # Exclude volatile scheduler accounting. Native output numbers, artifact
    # metadata and actual dependencies remain complete.
    witness={"task":task,"spec":state["spec"],"stage":state["stage"],"operation":entry["operation"],
             **{k:entry[k] for k in ("namespace","revision","mechanism")},"dependencies":[lineage[key] for key in sorted(lineage)],
             "journalArtifacts":check["artifacts"]}
    result={"result":check["native_state"],"terminalNativeTask":witness}
    owner.claim(result)
    return result,{"operation":"nativeTask","terminalStage":state["stage"],"nativeOperation":entry["operation"],
                   "sourceNamespace":entry["namespace"],"sourceRevision":entry["revision"],"actualDurableOutput":True}


def capture_durable(experiment,role,output,handle,selector,controller,deadline):
    """Independently stream actual conventional bytes out of its journal."""
    if experiment.capture_root is None or experiment._capture_directory is None:
        fail("actual raw output needs a disposable bounded host capture root")
    witness=output["terminalNativeTask"]
    if (not isinstance(handle,dict) or handle.get("retainedBytes") is not True
            or handle.get("mime") not in selector["mediaTypes"]
            or type(handle.get("size")) is not int or not 0<handle["size"]<=selector["maximumBytes"]
            or any(handle.get(k)!=witness[k] for k in ("namespace","revision"))
            or handle.get("originMechanism")!=witness["mechanism"]):
        fail("actual signed retained task resource is missing or outside its separately granted extent")
    artifact_id=None
    for identity in witness["journalArtifacts"]:
        with MemoryOwner(experiment.budget) as transient:
            info,_=experiment._invoke(role,{"method":"nativeTask","operation":"artifactInfo","hostBinding":controller["artifactInfo"],
                "task":witness["task"],"stage":witness["stage"],"artifact":identity},deadline,transient)
            if info.get("name")!=handle["taskArtifactName"]:
                continue
            if (artifact_id is not None or info.get("sha256")!=handle["sha256"]
                    or info.get("bytes")!=handle["size"] or info.get("media_type")!=handle["mime"]):
                fail("actual retained artifact metadata differs from the native journal")
            receipt,_=experiment._invoke(role,{"method":"nativeTask","operation":"receipt",
                "hostBinding":controller["receipt"],"task":witness["task"],"stage":witness["stage"],"artifact":identity},deadline,transient)
            actual=receipt["receipt"]
            if (any(actual.get(key)!=witness[key] for key in ("namespace","revision","mechanism"))
                    or actual.get("artifact")!=handle["id"] or actual.get("sha256")!=handle["sha256"]
                    or actual.get("executionReceipt")!=handle["originReceipt"]):
                fail("retain exactly the actual scoped producing native task artifact")
            artifact_id=identity
    if artifact_id is None:
        fail("actual terminal export was not independently retained by the native journal")
    filename=None
    try:
        # Anonymous randomness is used for a discarded host file, not native
        # identity, physical output, replay digests or signed measurement.
        fd,filename=tempfile.mkstemp(prefix="asterion-d24-",suffix=".codec",dir=experiment.capture_root)
        hashed=sha256()
        with os.fdopen(fd,"wb",closefd=True) as destination, reserved(experiment.budget,65536):
            start=0
            while start<handle["size"]:
                free=experiment.budget.max_bytes-experiment.budget.reservations
                output=min(experiment.grant.output_bytes,experiment.budget.max_outputs-experiment.budget.output_bytes)
                width=min(65536,max(0,(free-(1<<20))//512),max(0,(output-4096)//4),
                          experiment.grant.memory_bytes//128)
                if width<=0:
                    fail("actual task artifact stream has no complete independent byte/reply workspace")
                stop=min(start+width,handle["size"])
                with MemoryOwner(experiment.budget) as transient:
                    page,_=experiment._invoke(role,{"method":"nativeTask","operation":"readArtifact","hostBinding":controller["readArtifact"],
                        "task":witness["task"],"stage":witness["stage"],"artifact":artifact_id,"start":start,"end":stop},deadline,transient)
                    values=page.get("bytes")
                    if (page.get("actual") is not True or not isinstance(values,list) or len(values)!=stop-start
                            or any(type(value) is not int or not 0<=value<=255 for value in values)):
                        fail("native checkpoint stream did not return its exact admitted octets")
                    raw=bytes(values)
                    experiment.budget.charge(work=len(raw)*2,output=len(raw))
                    hashed.update(raw)
                    destination.write(raw)
                start=stop
            destination.flush()
            os.fsync(destination.fileno())
        os.fsync(experiment._capture_directory)
        if hashed.hexdigest()!=handle["sha256"]:
            fail("actual asynchronously retained conventional content changed")
        return Artifact(selector["id"],handle["mime"],handle["sha256"],handle["size"],witness["namespace"],witness["revision"],path=filename)
    except BaseException:
        if filename is not None:
            Path(filename).unlink(missing_ok=True)
        raise


def bind_edited_plate(experiment,role,request,deadline,owner):
    """Check exact ordinary E01-produced bytes against its enrolled signed reuse."""
    if role!="original" or set(request)!={"method","operation","id","edited","maximumBytes","expectedSha256"}:
        fail("accepted plate must be the exact separately signed original-source resource")
    read={k:request[k] for k in ("method","operation","id")}
    if read["method"]!="nativeQuery" or read["operation"]!="resourceInfo":
        fail("the accepted plate must actually reopen its exact signed bytes")
    result,_=experiment._invoke(role,read,deadline,owner)
    handle=request["edited"]
    source=result["info"]
    if (source.get("sha256")!=request["expectedSha256"] or handle.get("sha256")!=source["sha256"]
            or handle.get("mime")!="image/png" or source.get("mime")!="image/png" or
            type(request["maximumBytes"]) is not int or type(source.get("size")) is not int or
            not 0<source["size"]<=request["maximumBytes"]):
        fail("prepared signed accepted edit does not match the output of this actual E01 solve")
    reader=MeteredExperimentResources(experiment,role,deadline)
    hashed=sha256()
    for block in reader.stream(read["id"],result["revision"]):
        experiment.budget.charge(work=len(block))
        hashed.update(block)
    if hashed.hexdigest()!=source["sha256"]:
        fail("independent raw accepted original bytes failed their actual signed color image digest")
    # The scoped lease for downstream consumption comes from the actual
    # distinct E04 clip admission, not from this immutable observation.
    admitted={"object":read["id"],"namespace":result["namespace"],"revision":result["revision"],
              "sha256":hashed.hexdigest(),"size":source["size"]}
    owner.claim(admitted)
    return admitted,{"operation":"independent_d24_e01_edited_plate_readback","actualPinnedRawBytes":source["size"]}
