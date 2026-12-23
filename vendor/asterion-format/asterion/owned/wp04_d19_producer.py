"""Reusable source authoring for the D19 private signed E04 replacement.

This module only constructs the native publication request. It never grants
permission, writes an owner file, or claims execution or acceptance.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import re
from uuid import UUID

from ..knowledge_motion import _rational
from ..knowledge_providers import (C,V,I,G,A,Q,R,L,At,List,Len,Map,Require,Program,Both,ordinary_contract)
from .contracts import OwnedFault
from .package import native_dispatch_body, construct_digest
from .production_native import scoped_request


OPERATION="animation.d19-hinge-transform/ordinary"
ROLE_REJECTION="D19-unsupported-hinge-role-frame"

def _sum(*values):
    return A("add",*values)


def _mul(*values):
    return A("mul",*values)


def _vector(value):
    return [At(value,C(i)) for i in range(3)]


def _dot(left,right):
    return _sum(*(_mul(a,b) for a,b in zip(left,right,strict=True)))


def _cross(a,b):
    return [A("sub",_mul(a[j],b[k]),_mul(a[k],b[j])) for j,k in ((1,2),(2,0),(0,1))]


def _rotate(axis,point,variant):
    c,s,d=V("cos"),V("sin"),V("oneMinusCos")
    if variant=="matrix":
        x,y,z=axis
        skew=((C(0.),A("neg",z),y),(z,C(0.),A("neg",x)),(A("neg",y),x,C(0.)))
        matrix=List(*(List(*(_sum(_mul(c,C(float(i==j))),_mul(d,axis[i],axis[j]),_mul(s,skew[i][j]))
                            for j in range(3))) for i in range(3)))
        return L([("matrix",matrix)],List(*(_dot(_vector(At(V("matrix"),C(i))),point) for i in range(3))))
    assert variant=="rodrigues"
    return L([("cross",List(*_cross(axis,point))),("dot",_dot(axis,point))],
             List(*(_sum(_mul(c,point[i]),_mul(s,At(V("cross"),C(i))),_mul(d,axis[i],V("dot"))) for i in range(3))))


def owned_program(variant, *, retained_role_frame=None, adverse_fidelity_frame=None):
    motion=I("/motion")
    present_time=_rational(I("/time"))
    phase_time=_rational(I("/phase"),scale=R(numerator=C(2),denominator=C(1)))
    invocation={"op":"native.invoke","request":scoped_request(motion,operation=G(motion,"/operation"),
        id=G(motion,"/object"),inputs=R(times=List(present_time),start=C(0),end=C(2),receiver=C(None),
         correspondence=C(None),receiverState=C(None),correspondenceState=C(None),
         drivers=List(I("/driver")),periods=C(None)))}
    k,t=map(_vector,(I("/axis"),I("/translation")))
    posed=_vector(V("rotated"))
    def transform(point):
        return L([("rotated",_rotate(k,_vector(Require(Q("eq",Len(point),C(3)),point,
                    "D19-three-axis-portable-point")),variant))],R(
            position=List(*(translated(index,x,z) for index,(x,z) in enumerate(zip(posed,t,strict=True)))),
            velocity=List(*(_mul(component,V("rate")) for component in _cross(k,posed)))))
    # Owner-authorized private negative candidate, never the default operator.
    if adverse_fidelity_frame is not None and (adverse_fidelity_frame!=retained_role_frame or variant!="rodrigues"):
        raise OwnedFault("incomplete_worked_fixture","D19 bias must be isolated to the protected retained frame of a staged replacement")
    def translated(index,axis,offset):
        point=_sum(axis,offset)
        return point if index!=0 or adverse_fidelity_frame is None else {"op":"if",
            "condition":Q("eq",I("/role"),C(adverse_fidelity_frame)),
            "then":_sum(axis,offset,C(.001)),"else":point}
    # Share the actual K06 phase, derivative and trigonometric terms across
    # every element. No separate call/rebinding for each point and no
    # external numerical provider needed for the portable batch.
    points=G(I(),"/points",C([]))
    apply=L([("primary",transform(I("/point")))],R(
        source=R(namespace=G(motion,"/namespace"),revision=G(motion,"/revision"),
                 object=G(motion,"/object"),lease=G(motion,"/lease")),
        phase=I("/phase"),role=I("/role"),position=G(V("primary"),"/position"),velocity=G(V("primary"),"/velocity"),
        pointTransforms=Map(Require(Q("le",Len(points),C(128)),points,"D19-bounded-portable-point-batch"),
                            transform(V("pointInput")),"pointInput")))
    # A real legacy E04 can admit one separately owner-selected frame in
    # addition to the normal hinge. The negative candidate omits it.
    if retained_role_frame is not None and (not isinstance(retained_role_frame,str)
            or not re.fullmatch(r"[A-Za-z0-9._:/-]{1,120}",retained_role_frame) or retained_role_frame=="hinge"):
        raise OwnedFault("incomplete_worked_fixture","D19 legacy role frame must be a distinct bounded owner label")
    role_guard=Q("eq",I("/role"),C("hinge"))
    if retained_role_frame is not None:
        role_guard={"op":"or","items":[role_guard,Q("eq",I("/role"),C(retained_role_frame))]}
    validate=Both(*(Q("eq",Len(I("/"+field)),C(3)) for field in ("axis","point","translation")),
                  Q("gt",I("/angleLimitRadians"),C(0.)),Q("eq",present_time,phase_time))
    table=G(V("call"),"/result/fields")
    return Program(Require(role_guard,Require(validate,Require(Q("le",A("abs",A("sub",_dot(k,k),C(1.))),C(1e-12)),
        L([("call",invocation),("field",Require(Both(Q("eq",Len(table),C(1)),
            Q("eq",G(V("call"),"/result/state"),C("native-sampled-fields"))),At(table,C(0)),"D19-linked-K06-hinge")),
            ("row",Require(Q("eq",Len(G(V("field"),"/samples")),C(1)),At(G(V("field"),"/samples"),C(0)),"D19-one-native-phase")),
            ("angle",At(G(V("row"),"/value"),C(0))),("rate",At(G(V("row"),"/derivative"),C(0))),
            ("cos",A("cos",V("angle"))),("sin",A("sin",V("angle"))),("oneMinusCos",A("sub",C(1.),V("cos")))],
          Require(Both(Q("eq",G(V("field"),"/id"),I("/driver")),
                       Q("eq",G(V("call"),"/result/source/namespace"),G(motion,"/namespace")),
                       Q("eq",G(V("call"),"/result/source/revision"),G(motion,"/revision")),
                       Q("eq",G(V("call"),"/result/source/object"),G(motion,"/object")),
                       Q("eq",Len(G(V("row"),"/value")),C(1)),Q("eq",Len(G(V("row"),"/derivative")),C(1))),
                  Require(Q("le",A("abs",V("angle")),I("/angleLimitRadians")),apply,
                          "D19-hinge-angle-out-of-range"),"D19-compatible-hinge-contract")),
        "D19-calibrated-unit-hinge-axis"),"D19-compatible-hinge-role-and-phase"),ROLE_REJECTION))


def d19_publication_request(configuration, expected, target, variant, *, retained_role_frame=None, adverse_fidelity_frame=None):
    """Build one ordinary signed replacement, for an explicitly authorized host."""
    if variant not in {"matrix","rodrigues"}:
        raise OwnedFault("incomplete_worked_fixture","D19 requires one of the two actual compatible ordinary programs")
    target=Path(target)
    if not target.is_absolute() or not isinstance(expected,str) or len(expected)!=64 or any(c not in "0123456789abcdef" for c in expected):
        raise OwnedFault("incomplete_worked_fixture","D19 publication requires an exact existing revision and host-selected absolute file")
    namespace=configuration["namespace"]
    mechanism=configuration["mechanismObject"]
    program=configuration["programObject"]
    try:
        owner=UUID(namespace)
        named=[value.split(":") for value in (mechanism,program)]
        if (owner.version!=4 or str(owner)!=namespace or mechanism==program
                or any(len(parts)!=2 or parts[0]!=namespace or UUID(parts[1]).version!=4
                       or str(UUID(parts[1]))!=parts[1] for parts in named)):
            raise ValueError("foreign or noncanonical identity")
    except (ValueError,TypeError,AttributeError) as error:
        raise OwnedFault("incomplete_worked_fixture","D19 must sign distinct owned native mechanism and program identities") from error
    contract=ordinary_contract("animation","d19-hinge-transform",
        ["motion","driver","time","phase","axis","point","translation","angleLimitRadians","role","points"],
        ["source","phase","role","position","velocity","pointTransforms"],nullable=["points"])
    # Both editions publish one identical calibrated positive error law. The
    # independent evaluator may enroll narrower bounds, never wider ones.
    contract["fidelity"]={name:{"lower":{"numerator":0,"denominator":1},
                                "upper":{"numerator":1,"denominator":denominator}}
                          for name,denominator in (("position_error_m",10**8),("velocity_error_m_per_s",10**7))}
    module=native_dispatch_body(program,max_input_bytes=65536,kernel="native.program")
    body={"chunk":construct_digest(6,module),"kind":6,"bytes":len(module)}
    record={"id":mechanism,"kind":"Mechanism","type":"owned:knowledge-closure",
            "payload":{"contract":contract,"body":body,"program":program,"entry":"run","abi":"asterion.native/1",
                       "imports":["length","read","allocate","write","request"],"mode":"deterministic",
                       "origin":"asterion-developed","effects":[],"acquisitionState":"constructed-native-operator"}}
    addressed={"id":program,"kind":"Object","type":"owned:native-program",
               "payload":owned_program(variant,retained_role_frame=retained_role_frame,adverse_fidelity_frame=adverse_fidelity_frame)}
    request=deepcopy(configuration["publication"])
    request.update(path=str(target),namespace=namespace,profile="E04",expectedRevision=expected,
        records={"objects":{program:addressed},"mechanisms":{mechanism:record}},
        chunks=[{"kind":6,"bytes":list(module),"expectedSha256":sha256(module).hexdigest()}],
        ownedRoots=[body["chunk"]],evidenceRoots=[],validationReceipts=[],
        exports={OPERATION:{"object":mechanism,"contract":contract,"policy":deepcopy(configuration["exportPolicy"]),
                            "closureRoots":[{"table":"objects","id":program}]}})
    return request
