"""Exact frame/region composition against an authorized earlier native E04 result."""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, Concat, Either, Fold, Filter, G, L, Len, Map, Merge, Q, R, Range, Require, T, V, Z
from .construction_native import and_
from .production_native import length, scoped_request
from .resolver_native import at, bind, compare, const, function, get, record, require, var


def animation_correction_functions(namespace, plan):
    duration = var("durations")
    edit, handle, prior, proposed = map(var, ("edit", "handle", "prior", "proposed"))
    # Geometry/source laws are immutable in this mode. Exact outside-scope
    # positions and first derivatives also preserve the Hermite intervals
    # adjoining the edit, not just their visible pixel samples.
    current, old = V("boundary"), V("old")
    regions = G(current,"/pointRegions")
    frames = G(current,"/frames")
    old_frames = G(old,"/frames")
    targets = G(edit,"/kinematicTargets",C([]))
    def point_state(frame):
        return R(point=At(G(frame,"/points"),V("point")),velocity=Map(C([0,1]),
            At(G(frame,"/velocity"),Z("add",Z("mul",V("point"),C(2)),V("axis"))),"axis"))
    unaffected = L([
        ("currentFrame",At(frames,V("sample"))),("previousFrame",At(old_frames,V("sample"))),
        ("inside",Both(Q("gt",V("sample"),G(edit,"/firstFrame")),Q("lt",V("sample"),G(edit,"/lastFrameExclusive")))),
        ("changed",Filter(Range(C(0),Len(regions)),Q("ne",point_state(V("currentFrame")),point_state(V("previousFrame"))),"point"))],
        Both(Q("eq",G(V("currentFrame"),"/constraintDigest"),G(V("previousFrame"),"/constraintDigest")),
            Q("eq",Len(Filter(V("changed"),Either(Q("eq",V("inside"),C(False)),
                Q("eq",Q("in",At(regions,V("point")),V("selected")),C(False))),"point")),C(0))))
    boundary_check = L([
        ("selected",Map(targets,G(V("item"),"/region"))),
        ("shape",Require(Both(Q("ne",current,C(None)),Q("ne",old,C(None)),
            Q("eq",G(current,"/authority"),G(old,"/authority")),Q("eq",regions,G(old,"/pointRegions")),
            Q("eq",Len(frames),Len(old_frames))),C(True),"same-pinned-artwork-correspondences-Motion-laws-and-clock")),
        ("checks",Map(Range(C(0),Len(frames)),unaffected,"sample"))],
        Both(Q("eq",Len(Filter(V("checks"),Q("eq",V("item"),C(False)))),C(0)),Q("ne",frames,old_frames)))
    protection=V("protection")
    height,width=plan["extent"][-2:]
    pixels=C(height*width)
    original_editable=V("nativeEditable")
    default_permissions=Map(Range(C(0),pixels),C(True))
    permissions=T(Q("ne",original_editable,C(None)),original_editable,
        T(Q("eq",protection,C(None)),default_permissions,
            Require(Both(Q("eq",G(protection,"/shape"),C([height,width])),
                Q("eq",Len(G(protection,"/values")),pixels)),
                Map(G(protection,"/values"),{"op":"not","value":V("item")}),
                "complete-native-short-animation-protection-domain")))
    # An explicit correction can only make the old protected scope narrower.
    # No write to the source object is needed; query uses the exact admitted
    # source namespace/revision/lease and the canonical pointer for this type.
    def read_at(pointer, contract):
        return bind([
            ("schema", require(compare("eq", get(edit, "/schema"), const("asterion.animation-correction/1")), const(True),
                "typed-native-animation-correction")),
            ("handle", get(edit, "/source")),
            ("scope", require(and_(compare("eq", get(handle, "/namespace"), const(namespace)),
                compare("ne", get(handle, "/revision"), const("self"))), const(True), "exact-producing-namespace-and-revision")),
            ("query", {"op": "native.query", "request": scoped_request(handle, operation=const("get"), kind=const("objects"),
                id=get(handle, "/object"), pointer=const(pointer))}),
        ],get(at(require(and_(get(var("query"), "/complete"),
            compare("eq", length(get(var("query"), "/records")), const(1))), get(var("query"), "/records"),
            contract), const(0)), "/value"))

    motion = V("motion")
    authority = R(artwork=G(motion,"/artwork"),sourceSha256=V("digest"),
        motionPins=Map(G(motion,"/sources"),G(V("item"),"/pin")),
        times=G(motion,"/sampled/times"),fields=G(motion,"/sampled/fields"))
    motion_boundary_header = R(
        authority={"op":"digest","domain":"owned-planar-correction-motion-authority/v1","value":authority},
        pointRegions=Fold(Map(G(motion,"/artwork/regions"),
            Map(G(V("region"),"/points"),G(V("region"),"/id")),"region"),C([]),Concat(V("acc"),V("item"))))
    motion_boundary = Merge(Call("animation.motion-boundary-header",motion,V("digest")),
        R(frames=Map(G(motion,"/solved/frames"),R(points=G(V("pose"),"/points"),velocity=G(V("pose"),"/velocity"),
            constraintDigest={"op":"digest","domain":"owned-planar-correction-motion-constraints/v1",
                "value":G(V("pose"),"/constraints",C([]))}),"pose")))
    parsed = bind([
        ("handle",get(edit,"/source")),
        ("extent", require(and_(
            compare("eq", get(prior, "/schema"), const("asterion.native-animation-state/1")),
            compare("eq", get(prior, "/operation"), const(plan["operation"])),
            compare("eq", get(prior, "/motionBound"), compare("ne",var("motion"),const(None))),
            compare("eq", get(prior, "/sourceBinding", None), var("sourceBinding")),
            compare("eq", get(prior, "/durations"), duration),
            compare("eq", get(prior, "/media/shape"), get(proposed, "/shape")),
            compare("eq", length(get(prior, "/media/values")), length(get(proposed, "/values")))),
            const(True), "compatible-independent-native-presentation-and-exact-clock")),
        ("targets",targets),
        ("kinematic",compare("gt",length(var("targets")),const(0))),
        ("authoritative",T(var("kinematic"),Call("animation.check-kinematic",current,G(prior,"/motionBoundary",C(None)),edit),
            require(compare("eq",get(prior,"/motionSignature",None),var("motion")),const(True),
                "appearance-only-correction-preserves-the-actual-Motion-trajectory"))),
        ("spliced", {"op": "media.splice-animation", "request": record(proposed=proposed, previous=get(prior,"/media"),
            firstFrame=get(edit,"/firstFrame"), lastFrameExclusive=get(edit,"/lastFrameExclusive"),
            region=get(edit,"/region"), earlierEditable=get(prior,"/editable",None), currentEditable=var("currentEditable"),
            requirePriorEditable=const(True),
            protection=var("protection"), observeOnly=compare("ne",var("motion"),const(None)))}),
    ], record(media=get(var("spliced"),"/media"), scope=record(source=handle, firstFrame=get(edit, "/firstFrame"),
        lastFrameExclusive=get(edit, "/lastFrameExclusive"), retainedOutsideScope=const("exact-native-input-samples"),
        computedProposalScope=const("full-model-window"), kinematicTargets=var("targets"), motionBound=compare("ne",var("motion"),const(None)),
        boundaryQuality=const("not-empirically-qualified")),
        editable=get(var("spliced"),"/editable")))
    return {"animation.correct": function(["proposed", "durations", "edit", "currentEditable", "protection", "motion", "boundary", "prior", "sourceBinding"], parsed),
        "animation.short-permissions": function(["nativeEditable","protection"],permissions),
        "animation.source-state": function(["edit"],read_at("/payload/animationSourceState","complete-pinned-animation-state")),
        "animation.source-motion": function(["edit"],read_at("/payload/motionConstruction","complete-pinned-animation-motion")),
        "animation.source-artwork": function(["edit"],read_at("/payload/motionConstruction/artwork","complete-pinned-short-animation-artwork")),
        "animation.source-latent": function(["edit"],read_at("/payload/latent","complete-pinned-short-animation-latent")),
        "animation.motion-boundary-header": function(["motion","digest"],motion_boundary_header),
        "animation.motion-boundary": function(["motion","digest"],motion_boundary),
        "animation.kinematic-scope": function(["boundary","old","edit"],boundary_check),
        "animation.check-kinematic": function(["boundary","old","edit"],
            Require(Call("animation.kinematic-scope",current,old,edit),
                C(True),"actual-nonempty-planar-kinematic-change-preserves-outside-path-and-cut-derivatives"))}
