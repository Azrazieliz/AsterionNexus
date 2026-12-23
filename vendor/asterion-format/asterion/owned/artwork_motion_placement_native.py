"""Owned E04 scheduling of additive drivers from exact clipped Motion sources."""
from __future__ import annotations

from ..knowledge_motion import _rational
from ..knowledge_providers import (
    A, At, Both, C, Call, Either, Filter, G, L, Len, List, Map, Merge, Obj, Q, R, Require, T, V, Z,
)
from ..knowledge_motion_force_envelope import (
    PORT as FORCE_ENVELOPE, SCHEMA as FORCE_ENVELOPE_SCHEMA, METHOD as FORCE_ENVELOPE_METHOD,
    SOFT_PORT as SOFT_ENVELOPE, SOFT_SCHEMA as SOFT_ENVELOPE_SCHEMA, SOFT_METHOD as SOFT_ENVELOPE_METHOD,
    KEYS as ENVELOPE_KEYS,
)
from .contracts import OwnedFault
from .artwork_motion_force_placement_native import DISPLACEMENT, EXTERNAL, external_force, force_placement_functions
from .artwork_motion_soft_placement_native import SOFT, MIXED, soft_target, soft_placement_functions


PORT="nativeMotionPlacements"
SCHEMA="asterion.planar-motion-placement/1"
_PLACEMENT_KEYS=("schema","sourceIndex","source","firstFrame","lastFrameExclusive","fadeInFrames","fadeOutFrames",
    "phaseOffset","speed","strength")
_SOURCE_KEYS=("namespace","revision","operation")


def _each(array,condition,index="item"):
    return Q("eq",Len(Filter(array,condition,index)),Len(array))


def _keys(value,names):
    keys={"op":"keys","value":value}
    return Both(Q("eq",Len(keys),C(len(names))),*(Q("in",C(name),keys) for name in names))


def _kind(value,kind):
    return G({"op":"match","value":value,"pattern":{"$var":"typed","$type":kind}},"/matched")


def _exact(value):
    return Both(_keys(value,("numerator","denominator")),_kind(G(value,"/numerator"),"integer"),
        _kind(G(value,"/denominator"),"integer"),Q("gt",G(value,"/denominator"),C(0)))


def placement_functions(policy):
    f={**force_placement_functions(),**soft_placement_functions()}
    define=lambda name,args,body:f.update({"artwork.place."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("artwork.place."+name,*args)
    row=V("row")
    art=V("artwork")
    sources,duration,count,delay=map(V,("sources","duration","count","delay"))
    placement=V("placement")
    source_index=G(row,"/sourceIndex")
    source_handle=G(At(sources,source_index),"/source")
    source_fields=G(At(sources,source_index),"/observation/result/fields")
    owner=G(row,"/source")
    first=G(row,"/firstFrame");last=G(row,"/lastFrameExclusive")
    fade_in=G(row,"/fadeInFrames");fade_out=G(row,"/fadeOutFrames")
    phase=G(row,"/phaseOffset");speed=G(row,"/speed");gain=G(row,"/strength")
    clip=G(row,"/clipId",C(None))
    has_clip=Q("in",C("clipId"),{"op":"keys","value":row})
    clip_shape=T(has_clip,Both(_keys(row,(*_PLACEMENT_KEYS,"clipId")),_kind(clip,"string"),
        Q("gt",Len(clip),C(0)),Q("le",Len(clip),C(policy.get("limits",{}).get("label_bytes",256)))),_keys(row,_PLACEMENT_KEYS))
    clip_key=T(has_clip,clip,{"op":"digest","domain":"owned-E04-placed-Motion-instance/v1","value":row})
    normalized=lambda value:Require(_exact(value),_rational(value),"exact-positive-denominator-planar-placement-clock")
    plain=Both(Q("eq",first,C(0)),Q("eq",last,count),Q("eq",fade_in,C(0)),Q("eq",fade_out,C(0)),
        Q("ge",gain,C(1)),Q("le",gain,C(1)))
    taper=Both(Q("gt",fade_in,C(0)),Q("gt",fade_out,C(0)),Q("le",Z("add",fade_in,fade_out),Z("sub",last,first)))
    signed_drivers=G(At(sources,source_index),"/profile/payload/data/motion/drivers")
    sampled_field=V("sampledField")
    driver_id=G(sampled_field,"/id")
    grant=V("ownerEnvelope")
    grant_roots=G(grant,"/evidence")
    min_in=G(grant,"/minimumFadeIn")
    min_out=G(grant,"/minimumFadeOut")
    def enrolled(port,schema,method,in_scope,code):
        return Map(Filter(source_fields,in_scope(V("item"))),L([
            ("ownerEnvelope",G(At(signed_drivers,driver_id),"/"+port,C(None))),
        ],Require(Both(Q("ne",grant,C(None)),_keys(grant,ENVELOPE_KEYS),
            Q("eq",G(grant,"/schema"),C(schema)),Q("eq",G(grant,"/method"),C(method)),
            Q("eq",grant,G(sampled_field,"/nativeDriver/"+port,C(None))),
            Q("gt",Len(grant_roots),C(0)),Q("eq",Len({"op":"unique","value":grant_roots}),Len(grant_roots)),
            _each(grant_roots,Both(_kind(V("item"),"string"),Q("gt",Len(V("item")),C(0)))),
            _exact(min_in),_exact(min_out),Q("gt",G(min_in,"/numerator"),C(0)),Q("gt",G(min_out,"/numerator"),C(0)),
            Q("ge",V("fadeInSeconds"),_rational(min_in)),Q("ge",V("fadeOutSeconds"),_rational(min_out)),
            _kind(G(grant,"/maximumGain"),"number"),Q("le",G(grant,"/maximumGain"),C(1)),Q("le",gain,G(grant,"/maximumGain"))),
            List(driver_id,grant),code)),"sampledField")
    define("admit-row",["row","sources","duration","count","delay"],L([
        ("shape",Require(Both(clip_shape,Q("eq",G(row,"/schema"),C(SCHEMA)),_keys(owner,_SOURCE_KEYS),
            *[_kind(v,"integer") for v in (source_index,first,last,fade_in,fade_out)],
            Q("ge",source_index,C(0)),Q("lt",source_index,Len(sources)),Q("ge",first,C(0)),Q("le",last,count),
            Q("gt",last,first),Q("ge",fade_in,C(0)),Q("ge",fade_out,C(0)),
            _kind(gain,"number"),Q("gt",gain,C(0)),Q("le",gain,C(1))),
            C(True),"actual-clip-source-and-frame-aligned-nonempty-C1-gain-envelope")),
        ("source",Require(Both(*(Q("eq",G(owner,"/"+key),G(source_handle,"/"+key)) for key in _SOURCE_KEYS),
            Q("ne",G(owner,"/revision"),C("self"))),owner,"planar-placement-binds-the-exact-selected-independent-Motion")),
        ("physical",Both(Q("gt",Len(source_fields),C(0)),
            _each(source_fields,Either(external_force(V("item")),soft_target(V("item")))))),
        ("force",Both(V("physical"),Q("gt",Len(Filter(source_fields,external_force(V("item")))),C(0)))),
        ("soft",Both(V("physical"),Q("gt",Len(Filter(source_fields,soft_target(V("item")))),C(0)))),
        ("windowedForce",Both(V("force"),Q("eq",plain,C(False)))),
        ("windowedSoft",Both(V("soft"),Q("eq",plain,C(False)))),
        ("envelope",Require(T(Both(V("physical"),plain),C(True),taper),C(True),
            "actual-trimmed-clip-needs-nonoverlapping-positive-C1-fades")),
        ("fadeInSeconds",_rational(delay,scale=fade_in)),("fadeOutSeconds",_rational(delay,scale=fade_out)),
        ("sourceEnvelopes",T(V("windowedForce"),Obj(enrolled(FORCE_ENVELOPE,FORCE_ENVELOPE_SCHEMA,FORCE_ENVELOPE_METHOD,external_force,
            "every-trimmed-force-driver-needs-the-same-pinned-canonical-and-sampled-source-envelope")),C({}))),
        ("softEnvelopes",T(V("windowedSoft"),Obj(enrolled(SOFT_ENVELOPE,SOFT_ENVELOPE_SCHEMA,SOFT_ENVELOPE_METHOD,soft_target,
            "every-trimmed-soft-target-needs-an-exact-pinned-feedback-gain-envelope")),C({}))),
        ("phase",normalized(phase)),("speed",normalized(speed)),
        ("valid",Require(Both(Q("ge",G(V("phase"),"/numerator"),C(0)),Q("lt",V("phase"),duration),
            Q("gt",G(V("speed"),"/numerator"),C(0))),C(True),"positive-exact-receiver-speed-and-in-period-phase-origin")),
        ("offset",_rational(duration,offset=_rational(delay,scale=Z("sub",C(0),first)))),
    ],Merge(row,R(clipId=clip_key,source=V("source"),sourcePin=G(At(sources,source_index),"/pin"),phaseOffset=V("phase"),speed=V("speed"),
        effectScope=T(V("force"),T(V("soft"),C(MIXED),C(EXTERNAL)),T(V("soft"),C(SOFT),C(DISPLACEMENT))),
        sourceTimeShift=_rational(V("offset"),offset=V("phase")),fadeInSeconds=V("fadeInSeconds"),fadeOutSeconds=V("fadeOutSeconds"),
        phaseOriginConvention=C("shifted-effective-source-seconds-at-activation-plus-one-complete-global-cycle"),
        receiverAuthorityChanged=C(False)),T(V("windowedForce"),R(windowedForce=C(True),sourceForceEnvelopes=V("sourceEnvelopes"),
            startSeconds=_rational(delay,scale=first),stopSeconds=_rational(delay,scale=last)),R()),
        T(V("windowedSoft"),R(windowedSoft=C(True),sourceSoftTargetEnvelopes=V("softEnvelopes"),
            startSeconds=_rational(delay,scale=first),stopSeconds=_rational(delay,scale=last)),R()))))
    placements=V("placements")
    sources_have_no_physics=_each(sources,_each(G(V("source"),"/observation/result/fields"),Both(
        Q("eq",Q("in",G(V("driver"),"/effect"),C(["force","soft-trajectory","hard-contact"])),C(False)),
        Q("eq",G(V("driver"),"/nativeDriver/stateLaw",C(None)),C(None))),"driver"),"source")
    physical_scopes=C([EXTERNAL,SOFT,MIXED])
    all_physical=_each(sources,_each(G(V("source"),"/observation/result/fields"),
        Either(external_force(V("driver")),soft_target(V("driver"))),"driver"),"source")
    limit=policy.get("maximumPlacements")
    if limit is not None and (type(limit) is not int or limit<1):
        raise OwnedFault("invalid_resource_profile","An explicit native placement resource grant must be positive")
    define("admit",["placements","artwork","sources","duration","count","delay"],L([
        ("amount",Require(C(True) if limit is None else Q("le",Len(placements),C(limit)),
            Len(placements),"explicit native placement work grant")),
        ("rows",Map(placements,call("admit-row",row,sources,duration,count,delay),"row")),
        ("physicalPlacements",Len(Filter(V("rows"),Q("in",G(V("item"),"/effectScope"),physical_scopes)))),
        ("physicalScope",Require(T(Q("eq",V("amount"),C(0)),C(True),
            T(Q("gt",V("physicalPlacements"),C(0)),Both(Q("eq",V("physicalPlacements"),V("amount")),
                Q("ne",G(art,"/dynamics",C(None)),C(None)),all_physical),
                Both(Q("eq",G(art,"/dynamics",C(None)),C(None)),sources_have_no_physics))),C(True),
            "owned-additive-physical-placement-cannot-admit-a-hard-contact-or-hidden-state-law")),
    ],Require(Q("eq",Len({"op":"unique","value":Map(V("rows"),G(V("item"),"/clipId"))}),Len(V("rows"))),
        V("rows"),"distinct-native-clip-identities-for-exact-source-law-receipts")))
    define("for-source",["placements","sourceIndex"],Filter(placements,
        Q("eq",G(V("item"),"/sourceIndex"),V("sourceIndex"))))

    field=V("field")
    driver=G(field,"/nativeDriver")
    interval=G(driver,"/periodInterval",C(None))
    period=lambda time:Call("motion.rational-period",time)
    define("period-choice",["field","duration","placement"],L([
        ("eligible",Require(T(Q("in",G(placement,"/effectScope"),physical_scopes),
            Both(Q("ne",interval,C(None)),Either(
                Both(Q("in",G(placement,"/effectScope"),C([EXTERNAL,MIXED])),external_force(field)),
                Both(Q("in",G(placement,"/effectScope"),C([SOFT,MIXED])),soft_target(field)))),
            Both(Q("eq",G(field,"/effect"),C("displacement")),
            Q("eq",G(driver,"/composition",C("exclusive")),C("additive")),Q("eq",G(driver,"/stateLaw",C(None)),C(None)),
            Q("eq",G(field,"/observationPlan",C(None)),C(None)))),C(True),
            "placement-requires-enrolled-additive-displacement-or-explicit-physical-target-period-authority")),
        ("original",period(G(driver,"/period"))),
        ("effective",Call("motion.ratio",V("original"),G(placement,"/speed"))),
        ("cycles",Call("motion.ratio",duration,V("effective"))),
        ("admitted",T(Q("eq",interval,C(None)),Q("eq",V("effective"),V("original")),Both(
            Q("eq",Len(interval),C(2)),Q("ge",V("effective"),period(At(interval,C(0)))),
            Q("le",V("effective"),period(At(interval,C(1))))))),
    ],R(valid=Both(V("admitted"),Q("eq",G(V("cycles"),"/denominator"),C(1)),
        Q("ge",G(V("cycles"),"/numerator"),C(1)),Q("le",G(V("cycles"),"/numerator"),C(policy["maximumCycles"]))),
        cycles=G(V("cycles"),"/numerator"),period=Call("motion.pair",V("effective")),admittedInterval=interval,
        originalPeriod=G(driver,"/period"),scope=C("owner-enrolled-receiver-period-with-exact-global-cycle"))))

    p=placement
    index=V("index")
    start,stop=G(p,"/firstFrame"),G(p,"/lastFrameExclusive")
    in_frames,out_frames=G(p,"/fadeInFrames"),G(p,"/fadeOutFrames")
    strength=G(p,"/strength")
    def fade(proportion,span,direction):
        x=V("u")
        return L([("u",proportion)],R(gain=A("mul",strength,x,x,A("sub",C(3.0),A("mul",C(2.0),x))),
            derivative=A("div",A("mul",C(6.0*direction),strength,x,A("sub",C(1.0),x)),_rational(span,floating=True))))
    define("envelope",["placement","index"],T(Both(Q("gt",index,start),Q("lt",index,stop)),
        T(Q("lt",index,Z("add",start,in_frames)),fade(A("div",Z("sub",index,start),in_frames),G(p,"/fadeInSeconds"),1),
            T(Q("gt",index,Z("sub",stop,out_frames)),fade(A("div",Z("sub",stop,index),out_frames),G(p,"/fadeOutSeconds"),-1),
                R(gain=strength,derivative=C(0.0)))),R(gain=C(0.0),derivative=C(0.0))))
    sample=V("sample")
    gate=V("gate")
    gain_=G(gate,"/gain")
    gain_dot=G(gate,"/derivative")
    define("project-sample",["sample","globalTime","placement","index"],L([
        ("gate",call("envelope",p,index)),
        ("sourceTime",G(sample,"/time")),
        ("admitted",Require(Both(Q("eq",V("sourceTime"),_rational(V("globalTime"),offset=G(p,"/sourceTimeShift"))),
            Q("gt",Len(G(sample,"/value")),C(0)),Q("eq",Len(G(sample,"/value")),Len(G(sample,"/derivative")))),
            C(True),"actual-same-source-phase-and-analytic-sampled-velocity")),
    ],R(time=V("globalTime"),sourceTime=V("sourceTime"),gain=gain_,gainDerivative=gain_dot,
        value=Map(G(sample,"/value"),A("mul",gain_,V("item"))),
        derivative=Map({"op":"range","start":C(0),"end":Len(G(sample,"/value"))},A("add",
            A("mul",gain_,At(G(sample,"/derivative"),V("item"))),
            A("mul",gain_dot,At(G(sample,"/value"),V("item"))))))))
    define("project-field",["field","placement","times"],L([
        ("sourceSamples",Require(Q("eq",Len(G(field,"/samples")),Len(V("times"))),G(field,"/samples"),
            "all-prescribed-owner-phase-samples-present")),
    ],Merge(field,R(samples=Map({"op":"range","start":C(0),"end":Len(V("times"))},
        call("project-sample",At(V("sourceSamples"),index),At(V("times"),index),p,index),"index"),
        placement=p,phaseExpressions=C([]),nativeDriver=Merge(driver,R(phaseExpressions=C([]))),
        physicalTimeLawAvailable=C(False),
        sampleProjection=C("native-retimed-clipped-phase-with-C1-gain-and-analytic-product-rule-velocity")))))
    return f
