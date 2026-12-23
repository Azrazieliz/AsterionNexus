"""Independent original depth reconstruction of the D09 held-out shaft pose."""
from math import atan2, cos, hypot, sin

from .conformance import reserved
from .native_experiments import exact_pointer
from .wp04_depth_observation import _original_capture, _pixel, cross, dot, fail, number, projection, sub, vec


def _norm(point):
    return hypot(*(float(v) for v in point))


def observe_original_bearing(native, frozen, hinge, budget, sources):
    """Check actual enrolled original pixels instead of trusting a producer receipt.

    The conventional pose is checked independently by the ordinary D09 GLB
    edit observer. Here the exact same axis and edit are additionally tied to
    independently enlarged held-out original evidence, read one source at a
    time. This does not certify the shaft's full motion envelope.
    """
    required={"joint","maximumOriginalPointErrorMetres","maximumPoseResidualMetres",
              "maximumOriginalAngleDifferenceRadians","originals","pairs","maximumBytes","maximumPixels","frame"}
    if not isinstance(frozen,dict) or set(frozen)!=required:
        fail("D09 calibrated bearing requires a complete independent original-pose scope")
    tolerance,position,angular=(number(frozen[k]) for k in ("maximumOriginalPointErrorMetres",
        "maximumPoseResidualMetres","maximumOriginalAngleDifferenceRadians"))
    if not (0<tolerance<=position and 0<angular<1) or any(
            type(frozen[k]) is not int or not 1<=frozen[k]<=2**31 for k in ("maximumBytes","maximumPixels")):
        fail("D09 bearing source, metric residuals, or angle comparison lack a finite independent bound")
    origin=vec(hinge["independentWorldAxisOriginMetres"],3)
    axis=vec(hinge["independentWorldAxis"],3)
    norm=_norm(axis)
    if not norm:
        fail("D09 independent original bearing axis is degenerate")
    axis=tuple(float(v)/norm for v in axis)
    angle=float(number(hinge["editRadians"]))
    co,si=cos(angle),sin(angle)
    pairs=frozen["pairs"]; originals=frozen["originals"]
    if (not isinstance(pairs,list) or not 1<=len(pairs)<=64 or not isinstance(originals,dict)
            or not 2<=len(originals)<=128):
        fail("D09 independent registered shaft evidence is missing")
    demands={}
    for pair in pairs:
        if not isinstance(pair,dict) or set(pair)!={"reference","alternate"}:
            fail("D09 held-out original pair lacks actual rest and moved selectors")
        for role,select in pair.items():
            if (not isinstance(select,dict) or set(select)!={"sha256","pixel"}
                    or not isinstance(select["sha256"],str) or select["sha256"] not in originals
                    or not isinstance(select["pixel"],list) or len(select["pixel"])!=2
                    or any(type(n) is not int for n in select["pixel"])):
                fail("D09 independent shaft selection did not identify original source hashes and pixels")
            demands.setdefault(select["sha256"],{}).setdefault(role,set()).add(tuple(select["pixel"]))
    if set(demands)!=set(originals) or any(len(group)!=1 for group in demands.values()):
        fail("D09 rest and moved source originals must remain disjoint")
    points={}
    groups={}
    with reserved(budget,65536+len(pairs)*4096):
        for digest,roles in demands.items():
            capture=originals[digest]
            if not isinstance(capture,dict) or capture.get("sha256")!=digest:
                fail("D09 bearing cannot substitute a different actual original")
            role,pixels=next(iter(roles.items()))
            with _original_capture(native,capture,frozen["maximumBytes"],budget,sources) as row:
                if (not isinstance(row,dict) or row.get("schema")!="asterion.depth-observations/1"
                        or row.get("measurementState")!="source-asserted-measured" or row.get("lengthUnit")!="m"
                        or row.get("imageOrigin")!="top-left-pixel-centers" or row.get("depthConvention")!="projective-denominator"
                        or row.get("frame")!=frozen["frame"] or not row.get("calibration")
                        or row.get("independentPartition",{}).get("role")!="heldout"
                        or row.get("bearingScope",{}).get("component")!=hinge["pinComponent"]):
                    fail("D09 held-out alternate shaft source needs its original calibrated metric scope")
                partition=row["independentPartition"]
                lineage=partition.get("captureLineage")
                if not isinstance(lineage,list) or not lineage:
                    fail("D09 bearing originals do not identify their acquisition lineage")
                groups[digest]=set()
                for identity in (row.get("sourceGroup"),partition.get("sourceWork"),*lineage):
                    if not isinstance(identity,str) or not identity:
                        fail("D09 bearing original source lineage must identify actual independent work")
                    groups[digest].add(identity)
                camera,inverse,_=projection(row["projection"])
                for pixel in pixels:
                    budget.charge(work=240)
                    value,sigma=_pixel(row,list(pixel),frozen["maximumPixels"])
                    ray=inverse((*pixel,1))
                    point=tuple(o+t*value for o,t in zip(camera,ray,strict=True))
                    points[(digest,pixel)]=(point,_norm(ray)*float(sigma),
                        row["bearingScope"].get("registeredPoseSha256"))
        body=exact_pointer(native["steps"]["reconstruct"]["result"],"/result/objects/1/payload")
        reported=body.get("measuredHingeBinding") if isinstance(body,dict) else None
        if not isinstance(reported,list) or len(reported)!=1 or not isinstance(reported[0],dict):
            fail("D09 actual reconstructed shaft lacks a native measured-bearing rig")
        actual=reported[0]
        if (actual.get("joint")!=frozen["joint"] or actual.get("pin")!=hinge["pinComponent"]
                or actual.get("independentlyReexpressedHeldoutPoses") is not True
                or actual.get("jointEnvelopeEmpiricallyQualified") is not False):
            fail("D09 actual bearing pose is not the independent original scoped movable shaft")
        actual_axis=vec(actual.get("worldAxis"),3)
        if dot(axis,actual_axis)<=0 or _norm(cross(axis,actual_axis))>float(angular):
            fail("D09 actual source-derived joint axis disagrees with independent calibration")
        delta=sub(vec(actual.get("actualMeasuredAxisOriginMetres"),3),origin)
        if _norm(cross(delta,axis))>float(position):
            fail("D09 native joint axis departs from its independent original line")
        def wrap(v):
            return atan2(sin(v),cos(v))
        if abs(wrap(float(number(actual.get("alternateMeasuredAngleRadians")))-angle))>float(angular):
            fail("D09 native recovered joint angle disagrees with the independently applied conventional edit")
        witnessed=actual.get("originalAlternatePoseObservations")
        if not isinstance(witnessed,list) or not 1<=len(witnessed)<=64:
            fail("D09 actual native rig construction lacks original pose comparisons")
        selected={}
        for row in witnessed:
            if not isinstance(row,dict) or row.get("role")!="heldout":
                continue
            before,after=row.get("originalRest"),row.get("originalAlternative")
            if not isinstance(before,dict) or not isinstance(after,dict):
                fail("D09 held-out fitter witness has no actual original selectors")
            key=tuple((item.get("originalSha256"),tuple(item.get("pixel",()))) for item in (before,after))
            if key in selected:
                fail("D09 repeated recovered original pose witness")
            selected[key]=(before,after)
        maximum=maximum_angle=0.
        consumed=set()
        for pair in pairs:
            key=tuple((pair[role]["sha256"],tuple(pair[role]["pixel"])) for role in ("reference","alternate"))
            if key not in selected or key in consumed:
                fail("D09 conventional edit cannot qualify without the exact independent producer witness")
            consumed.add(key)
            (p,u,state_p),(q,v,state_q)=map(points.__getitem__,key)
            if (not isinstance(state_p,str) or not state_p or not isinstance(state_q,str) or not state_q
                    or state_p==state_q or groups[key[0][0]]&groups[key[1][0]]):
                fail("D09 rest and moved original witnesses alias a capture or registered pose state")
            a,z=sub(p,origin),sub(q,origin)
            along=dot(a,axis)
            turned=cross(axis,a)
            prediction=tuple(co*x+si*y+(1.-co)*along*n for x,y,n in zip(a,turned,axis,strict=True))
            observed_error=_norm(sub(z,prediction))+u+v
            for point,source in zip((p,q),selected[key],strict=True):
                if _norm(sub(point,vec(source.get("actualObservedPointMetres"),3)))>float(tolerance):
                    fail("D09 native original calibration/readback differs from independent source pixels")
            radial_a=tuple(x-along*n for x,n in zip(a,axis,strict=True))
            radial_z=tuple(x-dot(z,axis)*n for x,n in zip(z,axis,strict=True))
            if min(_norm(radial_a),_norm(radial_z))<=4*(u+v):
                fail("D09 original marker cannot measure an angle on the observed axis")
            error_angle=abs(wrap(atan2(dot(axis,cross(radial_a,radial_z)),dot(radial_a,radial_z))-angle))
            maximum=max(maximum,observed_error)
            maximum_angle=max(maximum_angle,error_angle)
            if observed_error>float(position) or error_angle>float(angular):
                fail("D09 measured shaft pose contradicts actual held-out original motion")
        return {"actualOriginalsReopened":sorted(demands),
                "actualOriginalPosePairs":len(consumed),"maximumOriginalPoseResidualMetres":maximum,
                "maximumOriginalAngleDifferenceRadians":maximum_angle,"actualConventionalEditMatchesOriginalMotion":True}
