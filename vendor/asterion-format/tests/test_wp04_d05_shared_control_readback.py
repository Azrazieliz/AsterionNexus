"""Future D05: independent reduced physics and real K01/K06/E04 readback.

The authorized acquisition case supplies exact immutable packages, the actual
producer/render operations and geometry addresses fixed before inspection.
This source does not generate an acceptance result in the code-only phase.
"""
from fractions import Fraction
import json
import math
import os
from pathlib import Path

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_d24_native_artwork_readback import qtime
from test_wp04_planar_correction_qualification import _value


PERIOD = Fraction(6)
WIND = 2. * math.pi / 3.
ROOT = math.pi


def reduced(time):
    t = float(time)
    root = .008 * math.sin(ROOT * t)
    root_rate = .008 * ROOT * math.cos(ROOT * t)
    extension = .12 * (2. * math.sin(WIND * t) - WIND * math.cos(WIND * t)) / (4. + WIND * WIND)
    extension_rate = .12 * WIND * (2. * math.cos(WIND * t) + WIND * math.sin(WIND * t)) / (4. + WIND * WIND)
    return root, root_rate, extension, extension_rate


def close(actual, expected, tolerance):
    assert isinstance(actual, (float, int)) and math.isfinite(actual)
    assert math.isclose(actual, expected, abs_tol=tolerance, rel_tol=0.)


def affine(node, dimension, available, depth=0):
    """Independent affine reader. Reject nonlinear geometry in this reduced case."""
    assert depth < 24 and available[0] > 0
    available[0] -= 1
    zero = [Fraction(0)] * dimension
    if isinstance(node, (int, float)):
        return Fraction(node), zero
    op = node["op"]
    if op == "constant":
        return Fraction(node["value"]), zero
    if op == "coordinate":
        index = node["index"]
        assert isinstance(index, int) and 0 <= index < dimension
        zero[index] = Fraction(1)
        return Fraction(0), zero
    args = [affine(child, dimension, available, depth+1) for child in node["args"]]
    if op in ("add", "sub", "neg"):
        assert args and (op == "add" or len(args) == (1 if op == "neg" else 2))
        weights = {"add":[1]*len(args), "sub":[1,-1], "neg":[-1]}[op]
        c = sum(w*a for w,(a,_) in zip(weights,args,strict=True))
        return c, [sum(w*a[i] for w,(_,a) in zip(weights,args,strict=True)) for i in range(dimension)]
    assert op == "mul" and args
    variable = [(a,vec) for a,vec in args if any(vec)]
    assert len(variable) <= 1
    scale = math.prod(a for a,vec in args if not any(vec))
    c,vec = variable[0] if variable else (Fraction(1),zero)
    return scale*c, [scale*k for k in vec]


def controls(expression, values, rate, following, following_rate, step):
    constant, vector = expression
    evaluate = lambda v: sum(a*Fraction(z) for a,z in zip(vector,v,strict=True))
    a,z = constant+evaluate(values), constant+evaluate(following)
    return a, a+step*evaluate(rate)/3, z-step*evaluate(following_rate)/3, z


def source_vertex(source, pin, axis, dimension, available):
    (row,) = [row for row in source["vertices"] if row["source"] == pin]
    return affine(row["position"][axis], dimension, available)


def native_role_check(library, pin, expected):
    with library.open(pin["package"], **pin["openOptions"]) as session:
        value = _value(session, pin, pin["driverPointer"])
        assert value == pin["signedNativeDriver"]
        assert value["basis"] == "harmonic"
        period, amount, unit = expected
        assert Fraction(*value["period"]) == period and value["units"] == unit
        assert not any(value["offset"])
        (term,) = value["harmonics"]
        assert term["order"] == 1 and not any(term["cos"]) and amount in term["sin"]
        return {key:pin[key] for key in ("namespace","revision","object")}



def spatial_scalar(node, coordinates, velocity, time, available, depth=0):
    """Independent finite original contact expression evaluator for the fixture."""
    assert depth < 32 and available[0]>0
    available[0]-=1
    if isinstance(node,(int,float)):
        return node
    op=node["op"]
    if op=="coordinate":
        return coordinates[node["index"]]
    if op=="velocity":
        return velocity[node["index"]]
    if op=="time":
        return time
    if op=="constant":
        return node["value"]
    rows=[spatial_scalar(child,coordinates,velocity,time,available,depth+1) for child in node["args"]]
    functions={"add":lambda v:math.fsum(v),"mul":lambda v:math.prod(v),
        "sub":lambda v:v[0]-v[1],"div":lambda v:v[0]/v[1],"neg":lambda v:-v[0],
        "sqrt":lambda v:math.sqrt(v[0]),"sin":lambda v:math.sin(v[0]),"cos":lambda v:math.cos(v[0]),
        "exp":lambda v:math.exp(v[0]),"atan2":lambda v:math.atan2(v[0],v[1]),
        "cos-sqrt":lambda v:math.cos(math.sqrt(v[0])),
        "sinc-sqrt":lambda v:math.sin(math.sqrt(v[0]))/math.sqrt(v[0]) if v[0] else 1.}
    return functions[op](rows)


def hermite(previous, following, duration, u):
    p,q=previous["coordinates"],following["coordinates"]
    v,w=previous["velocity"],following["velocity"]
    s,t=u*u,u*u*u
    position=[(2*t-3*s+1)*a+(t-2*s+u)*duration*b+(-2*t+3*s)*z+(t-s)*duration*c
        for a,b,z,c in zip(p,v,q,w,strict=True)]
    rates=[(6*s-6*u)*a/duration+(3*s-4*u+1)*b+(-6*s+6*u)*z/duration+(3*s-2*u)*c
        for a,b,z,c in zip(p,v,q,w,strict=True)]
    return position,rates


def independently_observe_wrist_contact(library, case):
    pin=case["wristContactProduction"]
    witness=case["truth"]["wristContact"]
    with library.open(pin["package"],**pin["openOptions"]) as session:
        scene=_value(session,pin,"/payload/scene")
        physical=_value(session,pin,"/payload/mechanicalResult")
    assert physical["converged"] is True
    key=list(map(qtime,scene["timeline"]["times"]))
    at=qtime(witness["time"])
    step=witness["nativeStep"]
    assert isinstance(step,int) and 0<=step<len(key)-1
    assert key[step]<at<key[step+1]
    states=scene["timeline"]["coordinatePath"]["states"]
    assert scene["timeline"]["coordinatePath"]["interpolation"]=="cubic-hermite"
    u=(at-key[step])/(key[step+1]-key[step])
    position,velocity=hermite(states[step],states[step+1],float(key[step+1]-key[step]),float(u))
    source=physical["collisionGeometry"]
    assert len(source["triangles"])<=case["maximumIndependentGeometryTriangles"]
    assert len(source["vertices"])<=case["maximumIndependentGeometryVertices"]
    ids=[next(i for i,row in enumerate(source["triangles"]) if row["source"]==source_id) for source_id in witness["triangles"]]
    assert ids[0]!=ids[1] and witness["triangles"][0]["component"]!=witness["triangles"][1]["component"]
    weights=witness["materialBarycentric"]
    available=[case["maximumVerificationExpressionNodes"]]
    contact=[]
    total_radius=0.
    for ordinal,row in zip(ids,weights,strict=True):
        assert len(row)==3 and all(k>=0 for k in row) and sum(map(Fraction,row))==1
        triangle=source["triangles"][ordinal]
        total_radius+=triangle["thickness"]
        vertex_positions=[[spatial_scalar(x,position,velocity,float(at),available)
            for x in source["vertices"][vertex]["position"]] for vertex in triangle["vertices"]]
        point=[math.fsum(weight*v[axis] for weight,v in zip(row,vertex_positions,strict=True)) for axis in range(3)]
        contact.append(point)
    close(math.dist(*contact),total_radius,witness["maximumAnchorDistanceErrorMetres"])
    step_result=physical["frames"][step]
    report=step_result["continuousVerification"]["geometry"]
    (pair,)= [row for row in report["pairs"] if sorted(row["triangles"])==sorted(ids)]
    assert pair["coverageComplete"] is True
    movable={
        "proved-admitted-moving-vertex-open-face-contact":"movingVertexFaceContact",
        "proved-admitted-unique-moving-edge-crossing-contact":"movingAnchoredEdgeContact",
        "proved-admitted-normal-only-finite-sliding-edge-contact":"normalOnlySlidingEdgeContact",
        "proved-admitted-moving-edge-contact":"movingBoundaryContact",
    }
    selected=[row for row in pair["intervals"] if Fraction(row["parameter"][0])<=u<=Fraction(row["parameter"][1])
        and row["classification"] in movable and row[movable[row["classification"]]]["admittedConstraint"]==witness["constraint"]]
    assert selected, "The real moving wrist edge must be coupled by a signed finite-surface constraint"
    (solved,)= [row for row in step_result["residuals"] if row["id"]==witness["constraint"]]
    assert solved["geometricallySatisfied"] is True
    assert abs(solved["multiplier"])>=witness["minimumAbsoluteDiscreteMultiplier"]
    assert step_result["forceVerification"]["state"]=="converged"


def test_d05_real_character_body_cloth_and_two_motion_files_keep_one_coupled_native_path():
    filename = os.environ.get("ASTERION_WP04_D05_SHARED_CONTROL_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent K01/K06 originals and actual D05 production")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-d05-shared-control-readback/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","D05 source is authored; empirical execution requires separate authorization")
    library = NativeLibrary(case["nativeLibrary"])
    breathing,wind = case["motions"]
    pins = [native_role_check(library,breathing,(2,.008,"m")),native_role_check(library,wind,(3,.24,"N"))]
    assert pins[0]["namespace"] != pins[1]["namespace"]
    frozen = case["truth"]
    character = case["character"]
    with library.open(character["package"], **character["openOptions"]) as session:
        original = _value(session,character,character["matchedBodyPointer"])
        assert original["canonicalMutation"] is False
        assert original["bindingGeometryDigest"] == character["bindingGeometryDigest"]

    pin = case["production"]
    with library.open(pin["package"], **pin["openOptions"]) as session:
        scene = _value(session,pin,"/payload/scene")
        revisions = _value(session,pin,"/payload/spatialRevision")
        rest = revisions["restScene"]
        authority = rest["nativeCharacterSource"]
        assert all(authority[key] == character[key] for key in ("namespace","revision","object","bindingGeometryDigest","candidateDigest"))
        assert authority["receiverTrainingRequired"] is False
        assert authority["appearanceCoverage"] == {
            "independentlySupportedFaces": original["supportedNativeFaces"],
            "unresolvedFaces": original["unresolvedNativeFaces"],
            "unresolvedFacesUseDiagnosticAppearanceOnly": original["unresolvedNativeFaces"] > 0,
            "wholeCharacterAppearanceCertified": False,
        }
        original_body = original["nativeRiggedAppearanceBody"]
        assert rest["joints"] == original_body["joints"]
        assert rest["components"][:len(original_body["components"])] == original_body["components"]
        assert rest["materials"][:len(original_body["materials"])] == original_body["materials"]
        assert frozen["clothComponent"] in rest["nativeCharacterSupplement"]["independentAdditionalComponentIds"]
        assert revisions["motionPins"] == pins
        verification = _value(session,pin,"/payload/motionVerification")
        assert verification["complete"] is True and verification["coherent"] is True
        assert [row["source"] for row in verification["sources"]] == pins
        for row,origin,period in zip(verification["sources"],(breathing,wind),(2,3),strict=True):
            actual_periods=row["observation"]["periods"]
            assert Fraction(*actual_periods[origin["driverId"]])==period
            assert PERIOD%period==0
        assert [int(PERIOD/Fraction(*row["observation"]["periods"][origin["driverId"]]))
                for row,origin in zip(verification["sources"],(breathing,wind),strict=True)]==[3,2]

        timeline = scene["timeline"]
        keys = list(map(qtime,timeline["times"]))
        assert 1 < len(keys) <= case["maximumNativeKeys"] and keys[0]==0 and keys[-1]==PERIOD
        assert keys == sorted(set(keys)) and Fraction(3,2) in keys
        trajectory = timeline["coordinatePath"]
        assert trajectory["interpolation"] == "cubic-hermite"
        states = trajectory["states"]
        assert len(states)==len(keys)
        axis = frozen["attachmentAxis"]
        root,extension = frozen["rootCoordinate"],frozen["relativeExtensionCoordinate"]
        assert root!=extension and all(trajectory["bindings"][i]["unit"]=="m" for i in (root,extension))
        solved = _value(session,pin,"/payload/mechanicalResult")
        assert solved["converged"] is True and len(solved["frames"])==len(keys)-1
        source = solved["collisionGeometry"]
        dimension = len(trajectory["bindings"])
        assert dimension <= case["maximumCoordinateCount"]
        assert len(source["vertices"]) <= case["maximumIndependentGeometryVertices"]
        available = [case["maximumVerificationExpressionNodes"]]
        root_point = source_vertex(source,frozen["bodyRootVertex"],axis,dimension,available)
        tail_point = source_vertex(source,frozen["clothTipVertex"],axis,dimension,available)
        assert frozen["bodyRootVertex"]["component"]!=frozen["clothTipVertex"]["component"]==frozen["clothComponent"]
        close_world = lambda expression,state,offset: float(expression[0]+sum(
            a*Fraction(z) for a,z in zip(expression[1],state["coordinates"],strict=True))) - offset
        for time,state in zip(keys,states,strict=True):
            qr,vr,x,vx = reduced(time)
            close(state["coordinates"][root],qr,frozen["maximumPositionErrorMetres"])
            close(state["coordinates"][extension],x,frozen["maximumPositionErrorMetres"])
            close(state["velocity"][root],vr,frozen["maximumRateErrorMetresPerSecond"])
            close(state["velocity"][extension],vx,frozen["maximumRateErrorMetresPerSecond"])
            close(close_world(root_point,state,frozen["rootRestMetres"]),qr,frozen["maximumPositionErrorMetres"])
            close(close_world(tail_point,state,frozen["tipRestMetres"]),qr+x,frozen["maximumPositionErrorMetres"])
        assert abs(states[0]["coordinates"][extension])>0.02, "Zero-state transient is not a periodic solution"

        clearance_axis=frozen["clearanceAxis"]
        left,right=frozen["clearanceComponents"]
        assert left != right and right==frozen["clothComponent"]
        parts = []
        for component in (left,right):
            own=[row for row in source["vertices"] if row["source"]["component"]==component]
            assert own
            parts.append([affine(row["position"][clearance_axis],dimension,available) for row in own])
        clearance=Fraction(frozen["minimumWorldClearanceMetres"])
        triangle_catalog=source["triangles"]
        assert len(triangle_catalog) <= case["maximumIndependentGeometryTriangles"]
        radii=[max(Fraction(triangle["thickness"]) for triangle in triangle_catalog
            if triangle["source"]["component"]==component) for component in (left,right)]
        assert clearance>=sum(radii)>=0
        for first,end,old,new,row in zip(keys[:-1],keys[1:],states[:-1],states[1:],solved["frames"],strict=True):
            report=row["continuousVerification"]
            assert report["state"]=="proved" and report["geometry"]["coverageComplete"] is True
            mixed=row["integration"]["viscousMetric"]
            assert mixed["artificialMassAdded"] is False
            assert mixed["physicalInertialMassKg"][extension]==0.
            assert mixed["physicalViscousDragKgPerSecond"][extension]>0.
            balance=row["integration"]["independentViscousContinuousBalance"]
            assert balance["wholeIntervalCovered"] is True
            assert any(item["coordinate"]==extension and item["completePartition"] for item in balance["actualCoordinateReports"])
            root_reaction=balance["independentlyReconstructedEquality"]
            assert root_reaction["constraint"]==frozen["rootConstraintId"] and root_reaction["forcePivotCoordinate"]==root
            stroke=[]
            for vertices in parts:
                columns=[controls(expr,old["coordinates"],old["velocity"],new["coordinates"],new["velocity"],end-first)
                    for expr in vertices]
                stroke.append(list(zip(*columns,strict=True)))
            # The signed fixture's actual oriented separator must keep all
            # independent source vertices on their side for every instant.
            for a,z in zip(*stroke,strict=True):
                assert min(z)-max(a)>=clearance

        view = _value(session,pin,"/payload/view")
        def observe(clock):
            rgba=session.request({"method":"nativeInvoke","operation":case["readOnlySpatialRenderOperation"],
                "inputs":{"scene":scene,"extent":case["extent"],"collisionGeometry":source,
                    "view":{**view,"animation":0,"time":float(clock),"loopAnimation":False,
                        "cameraSourceTime":{"numerator":clock.numerator,"denominator":clock.denominator}}},
                "seed":case["seed"],"budget":case["budget"]})["result"]["rgba"]
            if isinstance(rgba,dict):
                rgba=rgba["nativeBytes"]
            assert isinstance(rgba,list) and len(rgba)==4*math.prod(case["extent"])
            return rgba
        opening,closing=observe(Fraction(0)),observe(PERIOD)
        assert opening==closing
        changed=observe(Fraction(3,2))
        width,height=case["extent"]
        for witness in frozen["semanticClothPixels"]:
            x,y=witness["pixel"]
            assert 0<=x<width and 0<=y<height
            at=4*(width*y+x)
            assert opening[at:at+4]==witness["openingRGBA"]
            assert changed[at:at+4]==witness["insideCycleRGBA"]

        adversarial=case["thirdMotionConflict"]
        adversarial_sources=adversarial["inputs"]["motionSources"]
        assert len(adversarial_sources)==3
        assert [{key:row[key] for key in ("namespace","revision")} for row in adversarial_sources[:2]] == [
            {key:row[key] for key in ("namespace","revision")} for row in pins]
        assert adversarial_sources[2]["namespace"] not in {row["namespace"] for row in pins}
        with pytest.raises(Exception,match="(?i)(contradictory.*contact|hard.*constraint.*inconsistent|conflicting.*root|clipped hard assignments.*cannot share native coordinate)"):
            session.request({"method":"nativeInvoke","operation":case["productionOperation"],"inputs":adversarial["inputs"],
                "seed":case["seed"],"budget":case["budget"]})
    independently_observe_wrist_contact(library,case)
