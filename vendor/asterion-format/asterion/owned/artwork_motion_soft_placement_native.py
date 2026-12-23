"""E04 phase placement for an owned spring-damper target, not its feedback."""
from __future__ import annotations

from ..knowledge_motion import _rational
from ..knowledge_motion_force_envelope import SOFT_PORT, SOFT_SCHEMA, SOFT_METHOD
from ..knowledge_providers import (
    At, Both, C, Call, Either, G, L, Len, List, Map, Merge, Q, R, Range, Require, T, V, Z,
)


SOFT="time-only-soft-target"
MIXED="mixed-additive-physical-motion"


def soft_target(field):
    driver=G(field,"/nativeDriver")
    k=G(driver,"/stiffness",C(None))
    d=G(driver,"/damping",C(None))
    number=lambda value:G({"op":"match","value":value,"pattern":{"$var":"scalar","$type":"number"}},"/matched")
    return T(Q("eq",G(field,"/effect"),C("soft-trajectory")),Both(
        Q("eq",G(driver,"/representation"),C("native-2d")),
        Q("eq",G(driver,"/composition",C("exclusive")),C("additive")),
        Q("in",G(driver,"/basis"),C(["harmonic","periodic-cubic"])),
        Q("eq",G(driver,"/stateLaw",C(None)),C(None)),Q("eq",G(field,"/observationPlan",C(None)),C(None)),
        number(k),number(d),Q("ge",k,C(0.0)),Q("ge",d,C(0.0)),Either(Q("gt",k,C(0.0)),Q("gt",d,C(0.0)))),C(False))


def soft_placement_functions():
    field,placement,times=map(V,("field","placement","times"))
    driver=G(field,"/nativeDriver")
    phase=G(field,"/phaseExpressions")
    axes=G(field,"/coordinateBinding/indices")
    stiffness=G(driver,"/stiffness")
    damping=G(driver,"/damping")
    response=G(driver,"/responseRetarget",C(None))
    windowed=G(placement,"/windowedSoft",C(False))
    effect_gain=G(V("envelope"),"/value")
    identity=G(field,"/id")
    owner_envelopes=G(placement,"/sourceSoftTargetEnvelopes")
    grant=G(driver,"/"+SOFT_PORT,C(None))
    op=lambda name,*args:R(op=C(name),args=List(*args))
    constant=lambda x:R(op=C("constant"),value=x)
    def feedback(phase_terms, attenuation=False):
        k=V("index")
        p=At(phase_terms,k)
        q=R(op=C("coordinate"),index=At(axes,k))
        v=R(op=C("velocity"),index=At(axes,k))
        law=op("add",op("mul",constant(stiffness),op("sub",G(p,"/value"),q)),
            op("mul",constant(damping),op("sub",G(p,"/derivative"),v)))
        # Scaling the common force brackets attenuates K and D together.
        # Neither an absolute target nor its independently enrolled velocity
        # is shifted toward the origin or contaminated by the gain derivative.
        return Map(Range(C(0),Len(axes)),T(windowed,op("mul",effect_gain,law),law) if attenuation else law,"index")
    piece=V("piece")
    shifted=Map(phase,Merge(piece,R(value=Call("artwork.placeForce.shift",G(piece,"/value"),V("shift")),
        derivative=Call("artwork.placeForce.shift",G(piece,"/derivative"),V("shift")),
        domain=R(start=C(0.0),end=_rational(At(times,Z("sub",Len(times),C(1))),floating=True)))),"piece")
    index=V("sampleIndex")
    sample=L([("sourceSample",At(G(field,"/samples"),index)),("global",At(times,index)),
        ("gainJet",T(windowed,Call("artwork.place.envelope",placement,index),R(gain=C(1.0),derivative=C(0.0))))],
        Require(Both(Q("eq",G(V("sourceSample"),"/time"),_rational(V("global"),offset=G(placement,"/sourceTimeShift"))),
            Q("eq",Len(G(V("sourceSample"),"/value")),Len(axes)),Q("eq",Len(G(V("sourceSample"),"/derivative")),Len(axes))),
            Merge(V("sourceSample"),R(time=V("global"),sourceTime=G(V("sourceSample"),"/time"),
                gain=G(V("gainJet"),"/gain"),gainDerivative=G(V("gainJet"),"/derivative"))),
            "soft-target-samples-retain-the-actual-shifted-owner-clock-and-receiver-incidence"))
    projection=L([
        ("authority",Require(Both(soft_target(field),Q("in",G(placement,"/effectScope"),C([SOFT,MIXED])),
            T(windowed,Both(Q("ne",grant,C(None)),Q("in",identity,{"op":"keys","value":owner_envelopes}),
                Q("eq",G(grant,"/schema"),C(SOFT_SCHEMA)),Q("eq",G(grant,"/method"),C(SOFT_METHOD)),
                Q("eq",grant,At(owner_envelopes,identity))),
                Both(Q("eq",G(placement,"/firstFrame"),C(0)),Q("eq",G(placement,"/lastFrameExclusive"),Z("sub",Len(times),C(1))),
                    Q("eq",G(placement,"/fadeInFrames"),C(0)),Q("eq",G(placement,"/fadeOutFrames"),C(0)),
                    Q("eq",G(placement,"/strength"),C(1)))),
            Q("ne",G(driver,"/periodInterval",C(None)),C(None)),
            Q("eq",G(field,"/coordinateBinding/scope"),C("receiver-native")),Q("eq",G(field,"/units"),C("px")),
            Q("ne",response,C(None)),Q("gt",G(response,"/forceUnitScale"),C(0.0)),Q("gt",G(response,"/coordinateScale"),C(0.0)),
            Q("eq",Len(phase),Len(axes)),Q("gt",Len(axes),C(0)),Q("eq",Len(G(field,"/samples")),Len(times)),
            Q("eq",G(field,"/forceExpressions"),feedback(phase))),C(True),
            "exact-owned-complete-soft-target-cycle-and-unchanged-receiver-feedback-law")),
        ("shift",_rational(G(placement,"/sourceTimeShift"),floating=True)),
        ("envelope",T(windowed,Call("artwork.placeForce.window-tree",placement),C(None))),
        ("translated",shifted),
    ],Merge(field,R(placement=placement,phaseExpressions=V("translated"),
        nativeDriver=Merge(driver,R(phaseExpressions=V("translated"))),forceExpressions=feedback(V("translated"),attenuation=True),
        physicalTimeLawAvailable=C(True),softTargetPlacement=C(True),
        sampleProjection=T(windowed,C("owner-enrolled-affine-target-clock-and-C1-feedback-gain"),
            C("owner-enrolled-affine-target-clock-with-unchanged-soft-feedback")),
        samples=Map(Range(C(0),Len(times)),sample,"sampleIndex"))))
    return {"artwork.placeSoft.project":{"parameters":["field","placement","times"],"body":projection}}
