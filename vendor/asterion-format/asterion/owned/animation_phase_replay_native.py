"""Owned E04 seek/render and seam observation against exact signed PNG keys."""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, G, I, L, Len, Map, Program, Q, R, Require, T, V
from .production_native import native_invocation, resource_functions, scoped_request


OUTPUTS = ("schema", "sourcePin", "frameKeys", "raster", "observation", "replayKind", "conventionalRepeatAuthorized")
CURVE = "bounded-symmetric-bernstein-premultiplied-srgb/1"
SCHEMA = "asterion.planar-authored-raster-replay/1"


def signed_replay_descriptor(frame_journal, total, delay, *, width, height, operation):
    """Declarative native state whose keys are actual emitted resource IDs."""
    row=V("replayKey")
    return R(schema=C(SCHEMA),curve=C(CURVE),operation=C(operation),
        frameCount=total,width=C(width),height=C(height),delay=delay,
        period={"op":"rational","value":delay,"scale":total},
        frames=Map(frame_journal,R(index=G(row,"/index"),resource=G(row,"/resource"),sha256=G(row,"/sha256")),"replayKey"),
        protected=C(None),authoredDerivedPresentation=C(True),learnedContinuousMotionVerified=C(False))


def phase_replay_resource_functions(limits):
    """Reuse the actual owner-scoped signed PNG read for both seek paths."""
    functions=resource_functions()
    handle,frame=V("handle"),V("frame")
    def query(handle,operation,resource,**extra):
        return {"op":"native.query","request":scoped_request(handle,operation=C(operation),id=resource,**extra)}
    functions["phaseRaster.read-key"]={"parameters":["handle","frame","index"],"body":L([
        ("admission",Require(Both(Q("eq",G(frame,"/index"),V("index")),
            Q("gt",Len(G(frame,"/resource")),C(0)),Q("eq",Len(G(frame,"/sha256")),C(64))),
            C(True),"actual-retained-phase-PNG-key-locator-and-index")),
        ("resourceHandle",R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(frame,"/resource"),
            lease=G(handle,"/lease",C(None)),lease_epoch=G(handle,"/lease_epoch",C(None)),
            generation=G(handle,"/generation",C(None)),selector=G(handle,"/selector",C(None)),binding=G(handle,"/binding",C(None)))),
        ("rawInfo",query(V("resourceHandle"),"resourceInfo",G(frame,"/resource"))),
        ("input",Require(Both(Q("eq",G(V("rawInfo"),"/namespace"),G(handle,"/namespace")),
            Q("eq",G(V("rawInfo"),"/revision"),G(handle,"/revision")),
            Q("eq",G(V("rawInfo"),"/info/sha256"),G(frame,"/sha256")),
            Q("eq",G(V("rawInfo"),"/info/mime"),C("image/png")),
            Q("gt",G(V("rawInfo"),"/info/size"),C(0)),
            Q("le",G(V("rawInfo"),"/info/size"),C(limits["maximumEncodedFrameBytes"]))),
            C(True),"authenticated-bounded-original-emitted-phase-PNG")),
        ("material",Call("read_bounded_animation_original",V("resourceHandle"),C(limits["maximumEncodedFrameBytes"]))),
    ],Require(Both(Q("eq",G(V("material"),"/resourcePin/sha256"),G(frame,"/sha256")),
        Q("eq",G(V("material"),"/resourcePin/revision"),G(handle,"/revision")),
        Q("eq",{"op":"bytes.length","bytes":G(V("material"),"/bytes")},G(V("rawInfo"),"/info/size"))),
        R(index=V("index"),sha256=G(frame,"/sha256"),bytes=G(V("material"),"/bytes")),"exact-reopened-phase-origin-bytes"))}
    return functions


def compile_phase_raster_replay(namespace, plan, operations):
    kernel=operations[plan["entries"]["replay_kernel"]]
    limits=plan["phase_replay"]
    functions=phase_replay_resource_functions(limits)
    handle,reply,witness,map_,clock_request=map(V,("handle","reply","witness","descriptor","clockRequest"))
    pointer=C("/payload/phaseRasterReplay")
    def query(handle,operation,resource,**extra):
        return {"op":"native.query","request":scoped_request(handle,operation=C(operation),id=resource,**extra)}
    def invoke(action,frames=C([])):
        return G(native_invocation(namespace,kernel,R(action=C(action),request=clock_request,frames=frames)),"/result")
    body=L([
        ("handle",I("/source")),
        ("pin",Require(Both(Q("ne",G(handle,"/revision"),C("self")),Q("gt",Len(G(handle,"/namespace")),C(0)),
            Q("gt",Len(G(handle,"/revision")),C(0)),Q("gt",Len(G(handle,"/object")),C(0))),
            R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=G(handle,"/object")),
            "exact-signed-authored-replay-revision")),
        ("reply",query(handle,"get",G(handle,"/object"),kind=C("objects"),pointer=pointer,limit=C(1))),
        ("witness",At(Require(Both(G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1)),
            Q("eq",G(reply,"/namespace"),G(handle,"/namespace")),Q("eq",G(reply,"/revision"),G(handle,"/revision"))),
            G(reply,"/records"),"actual-authorized-native-phase-replay-descriptor"),C(0))),
        ("descriptor",Require(Both(G(witness,"/present"),Q("eq",G(witness,"/id"),G(handle,"/object")),
            Q("eq",G(witness,"/pointer"),pointer)),G(witness,"/value"),"signed-emitted-phase-replay-index")),
        ("admission",Require(Both(Q("eq",G(map_,"/schema"),C(SCHEMA)),Q("eq",G(map_,"/curve"),C(CURVE)),
            Q("eq",G(map_,"/operation"),C(plan["operation"])),G(map_,"/authoredDerivedPresentation"),
            Q("eq",G(map_,"/learnedContinuousMotionVerified"),C(False)),
            Q("eq",G(map_,"/frameCount"),Len(G(map_,"/frames"))),
            Q("ge",G(map_,"/frameCount"),C(3)),Q("le",G(map_,"/frameCount"),C(limits["maximumFrames"]))),
            C(True),"authored-replay-not-a-learned-or-conventional-repeat-receipt")),
        ("clockRequest",R(frameCount=G(map_,"/frameCount"),delay=G(map_,"/delay"),period=G(map_,"/period"),
            width=G(map_,"/width"),height=G(map_,"/height"),protected=G(map_,"/protected",C(None)),
            seekKind=I("/mode"),time=T(Q("eq",I("/mode"),C("render")),I("/time"),C(None)))),
        ("keys",G(invoke("select"),"/selection/keys")),
        ("frames",Map(V("keys"),Call("phaseRaster.read-key",handle,At(G(map_,"/frames"),V("index")),V("index")),"index")),
        ("actual",invoke("materialize",V("frames"))),
    ],R(schema=C("asterion.planar-authored-phase-replay-result/1"),sourcePin=V("pin"),frameKeys=V("keys"),
        raster=G(V("actual"),"/raster"),observation=G(V("actual"),"/observation"),
        replayKind=C("authored-continuous-visible-raster-from-exact-retained-keys"),conventionalRepeatAuthorized=C(False)))
    return Program(body,functions)
