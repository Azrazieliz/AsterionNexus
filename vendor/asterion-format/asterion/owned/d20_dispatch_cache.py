"""D20's independently bound physical ordinary native dispatch-cache intervention."""
from copy import deepcopy
import re

from .contracts import OwnedFault
from .experiment_authority import ExperimentCapability
from .wp03_visual_trials import step,ref,eq

KEY="D20DispatchCache"
PREPARE="d20-dispatch-admit"
OUTPUT="d20-independent-dispatch-cache"
IDS=("d20-dispatch-receipt-before","d20-dispatch-cache-before","d20-dispatch-cache-evict",
     "d20-dispatch-cache-after","d20-dispatch-receipt-after")
OPS=("receipt","cacheState","evictCache","cacheState","receipt")
DIGEST=re.compile(r"[0-9a-f]{64}").fullmatch


def fail(message):
    raise OwnedFault("incomplete_d20_dispatch_cache",message)


def canonical(scope):
    if (not isinstance(scope,dict) or set(scope)!={"role","task","stage","producer","bindings"}
            or scope["role"] not in {"recognition","taxonomy"}
            or not isinstance(scope["task"],str) or not re.fullmatch(r"[a-zA-Z0-9._:-]{1,128}",scope["task"])
            or type(scope["stage"]) is not int or scope["stage"]<=0
            or not isinstance(scope["producer"],dict) or set(scope["producer"])!={"namespace","revision"}
            or not isinstance(scope["producer"]["namespace"],str) or not scope["producer"]["namespace"]
            or not isinstance(scope["producer"]["revision"],str) or not DIGEST(scope["producer"]["revision"])
            or not isinstance(scope["bindings"],dict) or set(scope["bindings"])!=set(OPS)
            or len(set(scope["bindings"].values()))!=len(set(OPS))
            or any(not isinstance(value,str) or not value for value in scope["bindings"].values())):
        fail("An exact previously executed signed ordinary task, stage and three independent operation bindings are required")
    return deepcopy(scope)


def fragment(scope):
    scope=canonical(scope)
    key=ref(IDS[0],"/receipt/actual/cache/key")
    args=({"task":scope["task"],"stage":scope["stage"]},{"cacheKey":key},
          {"cacheKey":key,"expectedRecord":ref(IDS[1],"/record")},{"cacheKey":key},
          {"task":scope["task"],"stage":scope["stage"]})
    return [step(identity,scope["role"],"nativeTask",operation=operation,hostBinding=scope["bindings"][operation],**fields)
            for identity,operation,fields in zip(IDS,OPS,args)]


def extend(steps,scope):
    indices=[i for i,row in enumerate(steps) if row["id"]=="deleted"]
    if len(indices)!=1:
        fail("Ordinary dispatch-cache intervention must follow actual physical posting-cache deletion")
    i=indices[0]+1
    return steps[:i]+[{"id":PREPARE,"kind":"d20DispatchAdmit","file":scope["role"],"scope":deepcopy(scope)}]+fragment(scope)+steps[i:]


def verify_route(request,frozen,truth):
    if KEY not in request and KEY not in truth:
        return None
    if frozen.get("profile")!="E08" or frozen.get("gate")!="G10" or frozen.get("fixtures")!=["D20"] or request.get(KEY) is not True:
        fail("A dispatch-cache witness cannot escape its D20 E08 independent gate")
    scope=canonical(truth.get(KEY))
    experiment=request.get("experiments",{}).get("candidate",{})
    steps=experiment.get("steps",[])
    if scope["role"] not in experiment.get("immutableReceivers",[]) or steps!=extend([row for row in steps if row["id"] not in (*IDS,PREPARE)],scope):
        fail("Frozen D20 must physically intervene using the exact ordinary dispatch cache, not supplied witness bytes")
    return scope


def admit(scope,capabilities):
    journals=set()
    for operation in set(OPS):
        c=capabilities.get(scope["bindings"][operation])
        if not isinstance(c,ExperimentCapability) or c.method!="nativeTask" or c.operation!=operation or not isinstance(c.bindings.get("/journal"),str):
            fail("D20 actual dispatch controls need host-bound native journal operations")
        journals.add(c.bindings["/journal"])
    if len(journals)!=1:
        fail("D20 must reopen and delete from the exact same ordinary native dispatch journal")


def observe(result,scope,budget):
    budget.charge(work=64)
    native=result.native_state
    steps=native["steps"]
    observed=[steps[identity] for identity in IDS]
    if steps[PREPARE]["observation"].get("operation")!="independent_d20_dispatch_admission" or steps[PREPARE]["result"]!={"admitted":True}:
        fail("D20 requires same-journal host admission before the actual dispatch intervention")
    pin=scope["producer"]
    if native.get("receiverUnchanged") is not True or any(
        item["observation"].get("actualNativeDispatch") is not True
        or item["observation"].get("nativeRequestMethod")!="nativeTask"
        or item["observation"].get("nativeOperation")!=op
        or item["observation"].get("hostBinding")!=scope["bindings"][op]
        or item["observation"].get("sourceNamespace")!=pin["namespace"]
        or item["observation"].get("sourceRevision")!=pin["revision"]
        for item,op in zip(observed,OPS)):
        fail("D20 actual native dispatch intervention escaped the frozen source or host operations")
    first,before,eviction,after,last=[row["result"] for row in observed]
    actual=first.get("receipt",{}).get("actual",{})
    bind=actual.get("taskBinding",{})
    cache=actual.get("cache",{})
    key=cache.get("key")
    if (not isinstance(key,str) or not DIGEST(key) or cache.get("status")!="stored-actual-pure-result"
            or cache.get("newNativeExecution") is not True or actual.get("validatedPure") is not True
            or any(actual.get(k)!=v for k,v in pin.items()) or first.get("task")!=scope["task"] or first.get("stage")!=scope["stage"]
            or first.get("historical") is not True or bind.get("task")!=scope["task"] or bind.get("stage")!=scope["stage"]
            or not isinstance(first.get("receiptDigest"),str) or not DIGEST(first["receiptDigest"])):
        fail("D20 cache key must come from an actual signed-revision producer's committed native work, not a candidate or caller label")
    keys=("cacheKey","record","scope","semanticResultDigest","historicalObservation","conflicted")
    view=lambda row:{key:row.get(key) for key in keys}
    before,after=view(before),view(after)
    if (before["cacheKey"]!=key or any(not isinstance(before[k],str) or not DIGEST(before[k])
                                     for k in ("record","scope","semanticResultDigest","historicalObservation"))
            or before["conflicted"] is not False or eviction.get("operation")!="evict-pure-call-index"
            or eviction.get("cacheKey")!=key or type(eviction.get("removedRows")) is not int or eviction["removedRows"]!=1
            or eviction.get("before")!=before or eviction.get("after")!=after
            or after!={**before,"record":None,"scope":None,"semanticResultDigest":None}
            or {k:v for k,v in first.items() if k!="budget"}!={k:v for k,v in last.items() if k!="budget"}):
        fail("D20 must physically delete one real dispatch-index row while leaving retained execution and source untouched")
    return {"actualPhysicalDispatchIndexEvicted":True,"retainedNativeExecutionUnchanged":True,
            "cacheKey":key,"nativeExecutionReceiptDigest":first["receiptDigest"]}


def checks():
    root="/conventional/"+OUTPUT
    return [eq(root+"/actualPhysicalDispatchIndexEvicted",True),eq(root+"/retainedNativeExecutionUnchanged",True)]
