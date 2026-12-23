"""Stable ordinary E04 point-transform operations over a live K06 angular field.

The producer owns a replaceable transform, not the phase or its derivative.
The signed E04 numerical policy bounds the admitted points and certified
agreement of two independent algebraic paths. Output is native metric
kinematics; it is not a claim of rigid-body collision or physical acceptance.
"""
from __future__ import annotations

import math
from copy import deepcopy
from fractions import Fraction

from ..knowledge_motion import _rational
from ..knowledge_providers import (
    A,At,Both,C,Call,Either,Filter,G,I,L,Len,List,Map,Program,Q,R,Require,T,V,Z,
    ordinary_contract,
)
from ..knowledge_style import style_math
from .contracts import OwnedFault
from .production_native import scoped_request

SINGLE_INPUTS=("motion","driver","time","phase","axis","point","translation","angleLimitRadians","role")
SINGLE_OUTPUTS=("source","phase","role","position","velocity")
BATCH_INPUTS=("motion","driver","times","start","end","axis","points","translation",
              "translationVelocity","angleLimitRadians","role","frame")
BATCH_OUTPUTS=("source","role","frame","samples","comparison")


def hinge_policy(spatial, extent):
    """Defaults allow ordinary metric hinges; external numerical claims need an explicit profile."""
    vertices=spatial["surface_limits"]["vertices"]
    frames=extent[0]
    value={
        "algorithm":"rodrigues","maximumSamples":frames,"maximumPoints":vertices,
        "maximumTransformedPoints":frames*vertices,"maximumCoordinateMetres":1.e6,
        "maximumAngleRateRadiansPerSecond":1.e6,"unitTolerance":1.e-12,"phaseToleranceCycles":1.e-12,
        "positionToleranceMetres":1.e-8,"velocityToleranceMetresPerSecond":1.e-7,"roleFrames":None,
    }
    value.update(deepcopy(spatial.get("hinge_transform",{})))
    counts=("maximumSamples","maximumPoints","maximumTransformedPoints")
    tolerances=("unitTolerance","phaseToleranceCycles","positionToleranceMetres","velocityToleranceMetresPerSecond")
    magnitudes=("maximumCoordinateMetres","maximumAngleRateRadiansPerSecond")
    known={"algorithm","roleFrames",*counts,*tolerances,*magnitudes}
    frame_map=value.get("roleFrames")
    if (set(value)!=known or value["algorithm"] not in ("matrix","rodrigues")
            or any(type(value[key]) is not int or value[key]<=0 for key in counts)
            or any(type(value[key]) not in (int,float) or not math.isfinite(value[key]) or value[key]<=0
                   for key in (*tolerances,*magnitudes))
            or value["unitTolerance"]>=1. or value["phaseToleranceCycles"]>=.5
            or frame_map is not None and (not isinstance(frame_map,dict) or not frame_map
                or any(not isinstance(role,str) or not role or not isinstance(frames,list) or not frames
                    or any(not isinstance(frame,str) or not frame for frame in frames) or len(set(frames))!=len(frames)
                    for role,frames in frame_map.items()))):
        raise OwnedFault("invalid_hinge_transformation","Ordinary E04 hinge transforms need an explicit bounded signed numerical policy")
    return value


def _exact(value):
    ratio=Fraction(str(value))
    if ratio.numerator>=2**63 or ratio.denominator>=2**64:
        raise OwnedFault("invalid_hinge_transformation","Signed numerical tolerance is outside the native exact-rational representation")
    return {"numerator":ratio.numerator,"denominator":ratio.denominator}


def hinge_contract(policy, *, batch=False):
    value=ordinary_contract("animation","hinge-point-batch" if batch else "d19-hinge-transform",
        BATCH_INPUTS if batch else SINGLE_INPUTS,BATCH_OUTPUTS if batch else SINGLE_OUTPUTS)
    value["fidelity"]={field:{"lower":_exact(0),"upper":_exact(policy[key])}
        for field,key in (("position_error_m","positionToleranceMetres"),("velocity_error_m_per_s","velocityToleranceMetresPerSecond"))}
    # These are part of the signed stable offer, not just branches in its
    # implementation. Dropping an admitted role frame changes the offer.
    from urllib.parse import quote
    coverage=policy["roleFrames"]
    value["reference_checks"]=["hinge-exact-k06-position-and-velocity"]+(
        ["hinge-all-signed-compatible-role-frames"] if coverage is None else
        ["hinge-role-frame/"+quote(role,safe="")+"/"+quote(frame,safe="")
         for role in sorted(coverage) for frame in sorted(coverage[role])])
    return value


def _for_all(rows,test):
    return Q("eq",Len(Filter(rows,test)),Len(rows))


def hinge_transform_program(namespace, policy, *, batch=False):
    f=style_math()
    def define(name,parameters,body):
        f["hinge."+name]={"parameters":parameters,"body":body}
    h=lambda name,*args:Call("hinge."+name,*args)
    st=lambda name,*args:Call("style."+name,*args)
    sum_=lambda *args:A("add",*args)
    mul=lambda *args:A("mul",*args)
    dot=lambda a,b:st("dot",a,b)
    add=lambda a,b:st("add",a,b)
    cross=lambda a,b:st("cross",a,b)
    scale=lambda a,b:st("scale",a,b)
    v=lambda term,index:At(term,C(index))
    vector3=lambda value,maximum:Both(Q("eq",Len(value),C(3)),_for_all(value,Q("le",A("abs",V("item")),C(maximum))))
    nonempty=lambda value:T(G({"op":"match","value":value,"pattern":{"$var":"s","$type":"string"}},"/matched"),
        Q("gt",Len(value),C(0)),C(False))
    role=I("/role")
    frame=G(V("field"),"/frame")
    k,p,t=V("k"),V("p"),V("t")
    cos,sin,minus=V("cos"),V("sin"),V("oneMinusCos")
    rodrigues=add(add(scale(p,cos),scale(cross(k,p),sin)),scale(k,mul(dot(k,p),minus)))
    define("rodrigues",["k","p","cos","sin","oneMinusCos"],rodrigues)
    x,y,z=[v(k,i) for i in range(3)]
    skew=((C(0.),A("neg",z),y),(z,C(0.),A("neg",x)),(A("neg",y),x,C(0.)))
    matrix=List(*(List(*(sum_(mul(cos,C(float(i==j))),mul(minus,v(k,i),v(k,j)),mul(sin,skew[i][j]))
                        for j in range(3))) for i in range(3)))
    define("homogeneous-matrix",["k","t","cos","sin","oneMinusCos"],L([("linear",matrix)],
        List(*(List(v(v(V("linear"),i),0),v(v(V("linear"),i),1),v(v(V("linear"),i),2),v(t,i)) for i in range(3)),
             C([0.,0.,0.,1.]))))
    matrix_apply=Map(C([0,1,2]),dot(At(V("matrix"),V("item")),List(v(p,0),v(p,1),v(p,2),V("w"))))
    define("apply-homogeneous",["matrix","p","w"],matrix_apply)
    define("matrix-position",["matrix","p"],h("apply-homogeneous",V("matrix"),p,C(1.)))
    define("matrix-velocity",["matrix","k","p","rate","translationRate"],
        add(scale(h("apply-homogeneous",V("matrix"),cross(k,p),C(0.)),V("rate")),V("translationRate")))
    rotated=V("rotated")
    selected=("vector" if policy["algorithm"]=="rodrigues" else "matrix")
    position="vectorPosition" if selected=="vector" else "matrixPosition"
    velocity="vectorVelocity" if selected=="vector" else "matrixVelocity"
    abs_difference=lambda a,b:st("norm",st("sub",a,b))
    point=L([
        ("rotated",h("rodrigues",k,p,cos,sin,minus)),
        ("vectorPosition",add(rotated,t)),("vectorVelocity",add(scale(cross(k,rotated),V("rate")),V("translationRate"))),
        ("matrixPosition",h("matrix-position",V("matrix"),p)),
        ("matrixVelocity",h("matrix-velocity",V("matrix"),k,p,V("rate"),V("translationRate"))),
        ("positionResidual",abs_difference(V("vectorPosition"),V("matrixPosition"))),
        ("velocityResidual",abs_difference(V("vectorVelocity"),V("matrixVelocity")))],
        Require(Both(Q("le",V("positionResidual"),C(_exact(policy["positionToleranceMetres"]))),
            Q("le",V("velocityResidual"),C(_exact(policy["velocityToleranceMetresPerSecond"])))),
            R(position=V(position),velocity=V(velocity),
                positionResidualMetres=V("positionResidual"),velocityResidualMetresPerSecond=V("velocityResidual")),
            "owned hinge implementation does not match the stable position and velocity tolerance"))
    define("point",["k","p","t","cos","sin","oneMinusCos","rate","translationRate","matrix"],point)

    motion=I("/motion")
    source=G(V("reply"),"/result/source")
    call_scope=R(namespace=G(motion,"/namespace"),revision=G(motion,"/revision"),
                  object=G(motion,"/object"),lease=G(motion,"/lease"))
    invocation={"op":"native.invoke","request":scoped_request(motion,operation=G(motion,"/operation"),
        id=G(motion,"/object"),inputs=R(times=V("times"),start=V("start"),end=V("end"),receiver=C(None),
            correspondence=C(None),receiverState=C(None),correspondenceState=C(None),drivers=List(I("/driver")),periods=C(None)))}
    fields=G(V("reply"),"/result/fields")
    target=G(V("field"),"/target",C(None))
    role_map=C(policy["roleFrames"])
    permitted_frames=(T(Q("in",role,{"op":"keys","value":role_map}),Q("in",frame,At(role_map,role)),C(False))
        if policy["roleFrames"] is not None else C(True))
    maximum=policy["maximumCoordinateMetres"]
    start=_rational(I("/start")) if batch else _rational(C(0))
    single_time=_rational(I("/time"))
    end=_rational(I("/end")) if batch else T(Q("gt",single_time,C(1)),single_time,_rational(C(1)))
    axis=I("/axis")
    limit=I("/angleLimitRadians")
    period=V("period")
    cycle_q={"op":"rational","value":G(V("sample"),"/time"),"phasePeriod":period,"float":True}
    phase_formula=L([("cycle",sum_(cycle_q,A("sub",V("offset"),A("floor",V("offset")))))],A("sub",V("cycle"),A("floor",V("cycle"))))
    phase_check=(C(True) if batch else Both(Q("ge",V("claimedPhase"),C(0.)),Q("lt",V("claimedPhase"),C(1.)),
        Q("le",A("abs",A("sub",V("phase"),V("claimedPhase"))),C(policy["phaseToleranceCycles"]))))
    evaluated=L([
        ("angle",At(G(V("sample"),"/value"),C(0))),("rate",At(G(V("sample"),"/derivative"),C(0))),
        ("phase",phase_formula),
        *([] if batch else [("claimedPhase",_rational(I("/phase"),floating=True))]),
        ("valid",Require(Both(Q("eq",Len(G(V("sample"),"/value")),C(1)),Q("eq",Len(G(V("sample"),"/derivative")),C(1)),
            Q("le",A("abs",V("angle")),limit),Q("le",A("abs",V("rate")),C(policy["maximumAngleRateRadiansPerSecond"])),phase_check),
            C(True),"actual K06 angular sample must satisfy phase, rate and hinge limits")),
        ("cos",A("cos",V("angle"))),("sin",A("sin",V("angle"))),("oneMinusCos",A("sub",C(1.),cos)),
        ("matrix",h("homogeneous-matrix",axis,I("/translation"),cos,sin,minus)),
        ("points",Map(V("points"),h("point",axis,V("item"),I("/translation"),cos,sin,minus,
            V("rate"),V("translationRate"),V("matrix"))))],
        R(time=G(V("sample"),"/time"),phase=V("phase"),angle=V("angle"),
            angleDerivative=V("rate"),points=V("points")))
    body=L([
        ("times",Map(I("/times"),_rational(V("item"))) if batch else List(single_time)),
        ("start",start),("end",end),("points",I("/points") if batch else List(I("/point"))),
        ("translationRate",I("/translationVelocity") if batch else C([0.,0.,0.])),
        ("scope",Require(Both(nonempty(role),nonempty(I("/driver")),nonempty(G(motion,"/namespace")),nonempty(G(motion,"/revision")),
            nonempty(G(motion,"/lease")),nonempty(G(motion,"/object")),nonempty(G(motion,"/operation")),
            Q("ne",G(motion,"/namespace"),C(namespace)),Q("ne",G(motion,"/revision"),C("self")),
            Q("gt",Len(V("times")),C(0)),Q("le",Len(V("times")),C(policy["maximumSamples"])),
            Q("gt",Len(V("points")),C(0)),Q("le",Len(V("points")),C(policy["maximumPoints"])),
            Q("le",Z("mul",Len(V("times")),Len(V("points"))),C(policy["maximumTransformedPoints"])),
            vector3(axis,1.+policy["unitTolerance"]),Q("le",A("abs",A("sub",dot(axis,axis),C(1.))),C(policy["unitTolerance"])),
            vector3(I("/translation"),maximum),vector3(V("translationRate"),maximum),_for_all(V("points"),vector3(V("item"),maximum)),
            Q("gt",limit,C(0.))),C(True),"qualified bounded E04 native hinge request")),
        ("reply",invocation),
        ("field",Require(Both(Q("eq",G(V("reply"),"/result/state"),C("native-sampled-fields")),Q("eq",Len(fields),C(1)),
            Q("eq",G(V("reply"),"/namespace"),G(motion,"/namespace")),Q("eq",G(V("reply"),"/revision"),G(motion,"/revision")),
            Q("eq",G(source,"/namespace"),G(motion,"/namespace")),Q("eq",G(source,"/revision"),G(motion,"/revision")),
            Q("eq",G(source,"/object"),G(motion,"/object")),G(V("reply"),"/result/sourceAuthorityUnchanged"),
            Q("eq",G(V("reply"),"/result/receiverModified"),C(False))),At(fields,C(0)),"actual live K06 native phase invocation")),
        ("binding",Require(Both(Q("eq",G(V("field"),"/id"),I("/driver")),nonempty(frame),permitted_frames,
            *([Q("eq",frame,I("/frame"))] if batch else []),
            Either(Q("eq",G(V("field"),"/units"),C("rad")),Q("eq",G(V("field"),"/units"),C(["rad"]))),
            Either(Q("eq",target,role),Q("eq",G(target,"/role",C(None)),role)),
            Q("eq",Map(G(V("field"),"/samples"),G(V("item"),"/time")),V("times"))),
            C(True),"signed Motion role, metric frame, angular units and exact request clock")),
        ("periodPair",G(V("field"),"/nativeDriver/period")),
        ("period",_rational(R(numerator=v(V("periodPair"),0),denominator=v(V("periodPair"),1)))),
        ("offset",G(V("field"),"/nativeDriver/phase",C(0.))),
        ("samples",Map(G(V("field"),"/samples"),evaluated,"sample"))],
        R(source=call_scope,role=role,frame=frame,samples=V("samples"),comparison=R(
            mathematicalScope=C("position-and-velocity-differential-matrix-and-rodrigues"),
            maximumPositionResidualMetres=C(policy["positionToleranceMetres"]),
            maximumVelocityResidualMetresPerSecond=C(policy["velocityToleranceMetresPerSecond"]),
            empiricalAcceptance=C("required"))) if batch else
        L([("pointResult",G(V("samples"),"/0/points/0"))],R(source=call_scope,role=role,phase=I("/phase"),
            position=G(V("pointResult"),"/position"),velocity=G(V("pointResult"),"/velocity"))))
    return Program(body,f)
