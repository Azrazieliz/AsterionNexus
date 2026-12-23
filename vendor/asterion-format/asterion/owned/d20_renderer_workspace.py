"""D20's ordinary CPU-native renderer preparation eviction and replay."""
from copy import deepcopy
import re

from .contracts import OwnedFault
from .d14_identification_trials import _identity as semantic_id
from .wp03_visual_trials import step,eq

KEY="D20RendererWorkspace"
OUTPUT="d20-independent-renderer-workspace"
IDS=("d20-render-warm","d20-render-resident","d20-render-evict","d20-render-empty","d20-render-replay","d20-render-rebuilt")


def fail(message):
    raise OwnedFault("incomplete_d20_renderer_workspace",message)


def canonical(scope):
    if (not isinstance(scope,dict) or set(scope)!={"role","namespace","revision","object","viewport","pick","stateBinding","evictBinding"}
            or not isinstance(scope["role"],str) or not re.fullmatch(r"d20-character-[0-3]",scope["role"])
            or not isinstance(scope["namespace"],str) or not scope["namespace"]
            or not isinstance(scope["revision"],str) or not re.fullmatch(r"[0-9a-f]{64}",scope["revision"])
            or not semantic_id(scope["object"],scope["namespace"])
            or not isinstance(scope["viewport"],list) or len(scope["viewport"])!=2
            or any(type(n) is not int or not 1<=n<=1024 for n in scope["viewport"])
            or not isinstance(scope["pick"],list) or len(scope["pick"])!=2
            or any(type(n) is not int or not 0<=n<d for n,d in zip(scope["pick"],scope["viewport"]))
            or any(not isinstance(scope[key],str) or not scope[key] for key in ("stateBinding","evictBinding"))
            or scope["stateBinding"]==scope["evictBinding"]):
        fail("Exact enrolled Character, signed mesh, viewport and independently bound CPU cache controls required")
    return deepcopy(scope)


def fragment(scope):
    s=canonical(scope)
    role=s["role"]
    pin={k:s[k] for k in ("namespace","revision")}
    scene={**pin,"object":s["object"],"width":s["viewport"][0],"height":s["viewport"][1],"x":s["pick"][0],"y":s["pick"][1],"view":{"object":s["object"],"feature":None}}
    def cache(identity,op):
        return step(identity,role,"nativeRendererCache",operation=op,hostBinding=s["evictBinding" if op=="evict" else "stateBinding"],**pin)
    return [step(IDS[0],role,"scenePick",**scene),cache(IDS[1],"state"),cache(IDS[2],"evict"),cache(IDS[3],"state"),
            step(IDS[4],role,"scenePick",**scene),cache(IDS[5],"state")]


def extend(steps,scope):
    indices=[i for i,row in enumerate(steps) if row["id"]=="rebuilt-files"]
    if len(indices)!=1:
        fail("D20 renderer intervention must share the actual K07 posting-cache/reopened scope")
    i=indices[0]+1
    return steps[:i]+fragment(scope)+steps[i:]


def verify_route(request,frozen,truth):
    if KEY not in request and KEY not in truth:
        return None
    if frozen.get("profile")!="E08" or frozen.get("gate")!="G10" or frozen.get("fixtures")!=["D20"] or request.get(KEY) is not True:
        fail("A D20 CPU renderer workspace observation cannot escape its exact independent gate")
    scope=canonical(truth.get(KEY))
    role=truth.get("D20Graph",{}).get("roles",{}).get(scope["role"],{})
    exp=request.get("experiments",{}).get("candidate",{})
    steps=exp.get("steps",[])
    if (any(role.get(k)!=scope[k] for k in ("namespace","revision")) or scope["role"] not in exp.get("immutableReceivers",[])
            or steps!=extend([row for row in steps if row["id"] not in IDS],scope)):
        fail("Renderer deletion and pixel-selection replay must use the exact signed Character in the ordinary D20 graph cohort")
    return scope


def observe(result,scope,budget):
    budget.charge(work=64)
    native=result.native_state
    steps=native["steps"]
    pins={k:scope[k] for k in ("namespace","revision")}
    warm,resident,evict,empty,replay,rebuilt=(steps[key] for key in IDS)
    if (native.get("receiverUnchanged") is not True
            or any(row["observation"].get("operation")!="scenePick" for row in (warm,replay))
            or any(row["observation"].get("operation")!="nativeRendererCache"
                   or row["observation"].get("hostBinding")!=scope["stateBinding"] for row in (resident,empty,rebuilt))
            or evict["observation"].get("operation")!="nativeRendererCache"
            or evict["observation"].get("hostBinding")!=scope["evictBinding"]):
        fail("D20 must call the actual renderer workspace and pixel-selection operations")
    prepared={"compiledScene":True,"rasterFrame":True}
    cleared={"compiledScene":False,"rasterFrame":False}
    for row,pair,operation in ((resident,prepared,"state"),(empty,cleared,"state"),(rebuilt,prepared,"state"),(evict,cleared,"evict")):
        report=row["result"]
        if (any(report.get(k)!=v for k,v in pins.items()) or report.get("backend")!="native-cpu-scene"
                or report.get("operation")!=operation or report.get("after")!=pair
                or report.get("before")!=(prepared if operation=="evict" else pair) or report.get("canonicalWrite") is not False):
            fail("D20 must physically discard the real prepared scene and native raster, then reconstruct both")
    a,b=warm["result"],replay["result"]
    if (any(a.get(k)!=v for k,v in pins.items()) or a.get("object")!=scope["object"]
            or not isinstance(a.get("selection"),dict) or {k:v for k,v in a.items() if k!="budget"}!={k:v for k,v in b.items() if k!="budget"}):
        fail("No actual matched pixel-selection result was reproduced across renderer preparation deletion")
    workspace=resident["result"].get("workspaceAfter")
    empty_workspace={"compiledSource":None,"raster":None}
    raster=workspace.get("raster") if isinstance(workspace,dict) else None
    hashes=("rgbaSha256","depthF32LeSha256","faceU32LeSha256","frontOpacitySha256")
    if (not isinstance(raster,dict) or set(raster)!={"extent",*hashes}
            or raster["extent"]!=scope["viewport"] or a.get("viewport")!=scope["viewport"]
            or workspace.get("compiledSource")!=a.get("source")
            or not isinstance(a.get("source"),str) or not re.fullmatch(r"[0-9a-f]{64}",a["source"])
            or any(not isinstance(raster[key],str) or not re.fullmatch(r"[0-9a-f]{64}",raster[key]) for key in hashes)
            or resident["result"].get("workspaceBefore")!=workspace
            or evict["result"].get("workspaceBefore")!=workspace
            or evict["result"].get("workspaceAfter")!=empty_workspace
            or any(empty["result"].get(key)!=empty_workspace for key in ("workspaceBefore","workspaceAfter"))
            or any(rebuilt["result"].get(key)!=workspace for key in ("workspaceBefore","workspaceAfter"))):
        fail("The actual ordinary native RGBA, depth, face and opacity planes must rebuild unchanged from the same signed scene")
    return {"actualCpuPreparationEvictedAndRebuilt":True,"matchedOrdinaryPixelSelection":True,
            "matchedOrdinaryRasterPlanes":True,"acceleratorPipelineCacheObserved":False}


def checks():
    root="/conventional/"+OUTPUT
    return [eq(root+"/actualCpuPreparationEvictedAndRebuilt",True),eq(root+"/matchedOrdinaryPixelSelection",True),
            eq(root+"/matchedOrdinaryRasterPlanes",True)]
