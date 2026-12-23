"""Independent native D19 mechanism replacement and exact clip consumer readback."""
from fractions import Fraction
import math
from .conformance import rational
from .contracts import OwnedFault
from .d19_numerical_certificate import SCHEMA as FIXED_CERTIFICATE, binary_points, certified_error, fixed_law, fixed_transform
from .native_experiments import exact_pointer


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def number(value):
    if (type(value) not in (int,float) or (type(value) is int and value.bit_length()>128)
            or not math.isfinite(value)):
        fail("D19 actual position, rate or tolerance is not a finite retained number")
    return float(value)


def vector(value):
    if not isinstance(value,list) or len(value)!=3:
        fail("D19 actual retained spatial state must have three coordinates")
    return tuple(map(number,value))


def vec_error(a,b):
    return math.hypot(*(x-y for x,y in zip(a,b,strict=True)))


def observe_motion_replacement(native,reference,budget):
    """Observe actual differential behavior rather than asking either backend for a verdict."""
    keys={"pointers","phase","maximumPositionError","maximumVelocityError","role","unfamiliar"}
    if not isinstance(reference,dict) or set(reference)!=keys:
        fail("D19 requires independently frozen old/new, compatible and adverse motion witnesses")
    selectors=reference["pointers"]
    names=("before","after","unfamiliar","history")
    if not isinstance(selectors,dict) or set(selectors)!=set(names):
        fail("D19 witnessed output selectors must name every actual receiver call")
    phase=rational(reference["phase"])
    if phase!=Fraction(1,8):
        fail("D19 actual original phase differs from the worked compatibility checkpoint")
    files=native["files"]
    creator,pre=files["animation"],files["predecessor"]
    first,other=files["motion"],files["unfamiliar"]
    if (creator.get("profile")!="E04" or pre.get("profile")!="E04" or creator.get("namespace")!=pre.get("namespace")
            or creator.get("revision")==pre.get("revision") or first.get("profile")!="K06" or other.get("profile")!="K06"
            or all(first.get(key)==other.get(key) for key in ("namespace","revision"))):
        fail("D19 actual receiver ancestry and independent unfamiliar Motion files were not preserved")
    closures=native["receiversBefore"]
    if (closures!=native["receiversAfter"] or native.get("receiverUnchanged") is not True
            or not {"animation","predecessor","motion","unfamiliar"}<=set(closures)):
        fail("D19 compatibility call mutated an actual enrolled receiver or clip revision")
    role=reference["role"]
    if not isinstance(role,str) or not role:
        fail("D19 independent witness requires the exact still-exported hinge role")
    q_limit,v_limit=map(number,(reference["maximumPositionError"],reference["maximumVelocityError"]))
    if not 0<q_limit<.028 or not 0<v_limit<.04:
        fail("D19 tolerance must independently resolve a real nonzero hinge effect")
    alternative=reference["unfamiliar"]
    if not isinstance(alternative,dict) or set(alternative)!={"phase","position","velocity","role"}:
        fail("D19 unfamiliar motion requires its own independent actual mechanical witness")
    # Exact independent enclosures for the stipulated fixed position and
    # derivative; neither production transform nor floating trig is reused.
    expected,expected_derivative=fixed_transform((.40,0.,0.),fixed_law(budget),budget)
    recorded={}
    max_position=0.
    max_velocity=0.
    steps=native["steps"]
    for name in names:
        budget.charge(work=100)
        pointer=selectors[name]
        if not isinstance(pointer,str) or not pointer:
            fail("D19 independently frozen selector must address the actual result path")
        record=exact_pointer(steps[name]["result"],pointer)
        if not isinstance(record,dict) or not isinstance(record.get("source"),dict):
            fail("D19 true retained receiver output lacks an actual pinned Motion source")
        # Clip identities and lease are inherited by the receiver and must
        # describe the same canonical source even when instructions differ.
        original_clip=other if name=="unfamiliar" else first
        support=record["source"]
        if any(support.get(field)!=original_clip[field] for field in ("namespace","revision")):
            fail("D19 receiver did not consume its actual independent pinned Motion source", step=name)
        if (not isinstance(support.get("object"),str) or not support["object"]
                or not isinstance(support.get("lease"),str) or not support["lease"]):
            fail("D19 actual retained native Motion object/lease was not recorded", step=name)
        actual_pos,actual_vel=vector(record.get("position")),vector(record.get("velocity"))
        if name=="unfamiliar":
            selected=alternative
            position_error=vec_error(actual_pos,vector(selected["position"]))
            velocity_error=vec_error(actual_vel,vector(selected["velocity"]))
        else:
            selected={"phase":reference["phase"],"role":role}
            position_error=certified_error(actual_pos,expected,q_limit,budget)
            velocity_error=certified_error(actual_vel,expected_derivative,v_limit,budget)
        if (rational(record.get("phase"))!=rational(selected["phase"]) or record.get("role")!=selected["role"]
                or position_error>q_limit or velocity_error>v_limit):
            fail("D19 actual receiver failed the independent compatibility witness", step=name)
        max_position=max(max_position,position_error)
        max_velocity=max(max_velocity,velocity_error)
        recorded[name]=(support,actual_pos,actual_vel)
    before,after,history=(recorded[name] for name in ("before","after","history"))
    if before[0]!=after[0] or before!=history:
        fail("D19 revision changed clip authority or exact predecessor replay")
    differential_position=certified_error(after[1],binary_points(before[1]),q_limit,budget)
    differential_velocity=certified_error(after[2],binary_points(before[2]),v_limit,budget)
    adverse=steps["adverse"]
    observation=adverse["observation"]
    result=adverse["result"]
    if (observation.get("expectedFailureObserved") is not True
            or result.get("actualError")!=observation.get("actualCode")
            or not any(word in result.get("message","").casefold() for word in ("role","incompatib","tolerance","contract","binding"))):
        fail("D19 purported rejection did not exercise the actual incompatible native operation")
    report={"actualCompatibleReceivers":2,"actualUnfamiliarMotionExercised":True,
            "actualPredecessorReplayUnchanged":True,"positionError":differential_position,
            "velocityError":differential_velocity,"actualAdverseRejection":result["actualError"],
            "actualD19FixedNumericalCertificate":FIXED_CERTIFICATE,
            "maximumActualIndependentPositionErrorMetres":max_position,
            "maximumActualIndependentVelocityErrorMetresPerSecond":max_velocity}
    if "d19-signed-replacement" in steps:
        from .wp04_d19_signed_replacement import observe_dispatched_replacement
        report["actualSignedMechanismReplacement"]=observe_dispatched_replacement(native,recorded,budget)
    return report
