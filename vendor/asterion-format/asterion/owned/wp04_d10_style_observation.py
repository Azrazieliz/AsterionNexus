"""Independent exact posed-face camera occlusion of an enrolled highlight.

Uses line/triangle determinants and rational inequalities over the material
segment. It does not call either the file-owned K04 contour calculation or the
E04 renderer to justify the same intervals.
"""
from fractions import Fraction
import math

from .contracts import OwnedFault
from .conformance import rational, reserved
from .wp04_depth_observation import cross,dot,number,sub,vec


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D10 independent posed K04 highlight: "+detail)


def _blend(weights,vertices):
    return tuple(dot(weights,axis) for axis in zip(*vertices,strict=True))


def _scale(value,scalar):
    return tuple(x*scalar for x in value)


def _union(values):
    result=[]
    for lower,upper in sorted(values):
        if lower>=upper:
            continue
        if result and lower<=result[-1][1]:
            result[-1]=(result[-1][0],max(result[-1][1],upper))
        else:
            result.append((lower,upper))
    return result


def _visible(blocked):
    cursor=Fraction(0)
    result=[]
    for start,stop in blocked:
        if start>cursor:
            result.append((cursor,start))
        cursor=stop
    if cursor<1:
        result.append((cursor,Fraction(1)))
    return result


def _interval(values):
    lower,upper=Fraction(0),Fraction(1)
    for a,b in zip(*values,strict=True):
        if a<0 and b<0:
            return None
        if a<0:
            lower=max(lower,-a/(b-a))
        elif b<0:
            upper=min(upper,-a/(b-a))
    return (lower,upper) if lower<upper else None


def _triangle(camera,segment,corners,budget):
    projection=camera["projection"]
    eye,forward=vec(camera["origin"],3),vec(camera["forward"],3)
    near=number(camera["near"])
    if projection=="orthographic":
        # Affine projection is defined by the exact rounded renderer axes.
        # Its view-depth direction is the inverse-basis column, not the
        # floating forward vector presumed exactly perpendicular to both.
        direction=cross(vec(camera["right"],3),vec(camera["up"],3))
        depth_scale=dot(forward,direction)
        if depth_scale==0:
            _fail("actual orthographic camera basis is singular")
        ortho_axis=_scale(direction,1/depth_scale)
    origin=corners[0]
    e1,e2=sub(corners[1],origin),sub(corners[2],origin)
    def determinant(target):
        depth=dot(sub(target,eye),forward)
        if projection=="perspective":
            start,direction=eye,sub(target,eye)
        elif projection=="orthographic":
            direction=ortho_axis
            length=depth-near
            start=sub(target,_scale(direction,length))
        else:
            _fail("actual viewport has no admissible projective ray construction")
        p=cross(direction,e2)
        t=sub(start,origin)
        cross_t=cross(t,e1)
        denominator=dot(e1,p)
        u=dot(t,p)
        v=dot(direction,cross_t)
        ray=dot(e2,cross_t)
        if projection=="perspective":
            # Depth lower bound is rational but the equivalent signed
            # numerator is affine in the material segment coordinate.
            low=ray*depth-near*denominator
            high=denominator-ray
        else:
            low=ray
            high=length*denominator-ray
        return denominator,u,v,denominator-u-v,low,high
    budget.charge(work=192)
    values=tuple(map(determinant,segment))
    if values[0][0]==values[1][0]==0 or values[0][5]==values[1][5]==0:
        # Parallel boundaries and exact coincident target surfaces do not
        # create a strictly nearer opaque hit interval.
        return []
    out=[]
    for sign in (-1,1):
        chosen=_interval(tuple(tuple(sign*x for x in endpoint) for endpoint in values))
        if chosen is not None:
            out.append(chosen)
    return out


def _rows(intervals,budget):
    if not isinstance(intervals,list):
        _fail("signed Style result lacks actual split visible or occluded intervals")
    values=[]
    for item in intervals:
        budget.charge(work=64)
        if not isinstance(item,dict) or not {"minimum","maximum"}<=set(item):
            _fail("K04 projected interval has no typed finite bounds")
        lower,upper=(number(item[key]) for key in ("minimum","maximum"))
        if not 0<=lower<upper<=1:
            _fail("K04 projected interval escaped the admitted material segment")
        values.append((lower,upper))
    return _union(values)


def _when_intervals_match(observed,independent,tolerance):
    return len(observed)==len(independent) and all(abs(x-y)<=tolerance
        for a,b in zip(observed,independent,strict=True) for x,y in zip(a,b,strict=True))


def _projection(camera,point):
    origin=vec(camera["origin"],3)
    displacement=sub(point,origin)
    relative=dot(displacement,vec(camera["forward"],3))
    if not number(camera["near"])<relative<number(camera["far"]):
        _fail("actual material point leaves the measured admitted camera depth")
    factor=(number(camera["focalPixels"])/relative if camera["projection"]=="perspective"
        else number(camera["pixelsPerUnit"]))
    cx,cy=vec(camera["principalPoint"],2)
    return (cx+factor*dot(displacement,vec(camera["right"],3)),cy-factor*dot(displacement,vec(camera["up"],3)))


def observe_projected_style(construction,calibration,paint,budget):
    rows=construction.get("nativeStyleObservations")
    renders=construction.get("renderMetadata")
    times=construction.get("samples")
    if not isinstance(rows,list) or not isinstance(renders,list) or not isinstance(times,list) or len(renders)!=len(times):
        _fail("ordinary spatial output lacks actual signed style and retained renderer observations")
    required={"target","times","maximumProjectedPixelsError","maximumOcclusionParameterError",
              "maximumActualProbePositionErrorMetres"}
    if not isinstance(calibration,dict) or set(calibration)!=required:
        _fail("independently frozen original style sample scope and tolerances are required")
    target=calibration["target"]
    signed_times=[rational(row) for row in calibration["times"]]
    if len(set(signed_times))<3 or len(rows)!=len(signed_times) or sorted(signed_times)!=signed_times:
        _fail("signed style samples must exactly cover the independent distinct visibility-change witnesses")
    thresholds=tuple(number(calibration[key]) for key in ("maximumProjectedPixelsError","maximumOcclusionParameterError",
                                                           "maximumActualProbePositionErrorMetres"))
    if not all(0<value<=limit for value,limit in zip(thresholds,(Fraction(".25"),Fraction(".0001"),Fraction(".0001")),strict=True)):
        _fail("independent style tolerance cannot obscure genuine coverage and attached material-point changes")
    by_clock={}
    for index,key in enumerate(times):
        budget.charge(work=8)
        phase=rational(key)
        if phase in signed_times:
            by_clock[phase]=(index,renders[index])
    samples={}
    for codec,probes in paint["exports"].items():
        samples[codec]={rational(probe["time"]):probe for probe in probes}
    marks=[]
    visible=0
    occluded=0
    for phase,row in zip(signed_times,rows,strict=True):
        if rational(row.get("clock"))!=phase or phase not in by_clock:
            _fail("K04 actual operative visibility did not run at the exact independent source raster phase")
        index,render=by_clock[phase]
        result=row["result"]
        native=render.get("posedStyleProjection")
        surface=render.get("sampledSurfacePointObservation")
        if (not isinstance(native,dict) or native.get("schema")!="asterion.native-style-projection/1"
                or rational(native["sourceClock"])!=phase or rational(result["sourceClock"])!=phase
                or result.get("sourceComponent")!=target["component"] or result.get("triangle")!=target["triangle"]
                or result.get("role")!=paint["surfaceRole"] or result.get("receiverModified") is not False
                or not isinstance(surface,dict) or not isinstance(surface.get("points"),list)):
            _fail("actual style/render operation changed the owned material-point role or projected geometry")
        native_parts=native["parts"]
        # At most two rational intersections per face. Reserve the complete
        # exact interval/frontier and ordering workspace before any casts.
        maximum=sum(len(part["faces"]) for part in native_parts)
        with reserved(budget,32768+8192*maximum):
            selected=[part for part in native_parts if part.get("sourceComponent")==target["component"]]
            if len(selected)!=1:
                _fail("actual renderer poses ambiguous native highlight components")
            part=selected[0]
            face=part["faces"][target["triangle"]]
            semantics=part["faceSemantics"][target["triangle"]]
            if result["nativeRenderedFace"]!=semantics["nativeRenderedFace"] or semantics["role"]!=paint["surfaceRole"]:
                _fail("signed K04 highlight doesn't trace the native oriented source face")
            corners=tuple(vec(part["vertices"][i],3) for i in face)
            anchor_weights=tuple(vec(entry,3) for entry in target["weights"])
            if len(anchor_weights)!=2 or any(abs(sum(row)-1)>Fraction(1,10**13) or min(row)<0 for row in anchor_weights):
                _fail("independently calibrated highlight segment must remain inside that same source triangle")
            endpoints=tuple(_blend(row,corners) for row in anchor_weights)
            parameter=number(target["parameter"])
            if not 0<parameter<1 or number(result["probeParameter"])!=parameter:
                _fail("current K04 recovered a different tracked material position")
            tracked=_blend((1-parameter,parameter),endpoints)
            camera=native["camera"]
            actual=vec(result["actualProbePositionMetres"],3)
            if any(abs(actual[axis]-tracked[axis])>thresholds[2] for axis in range(3)):
                _fail("actual signed K04 highlight left the evaluated native material point")
            blockers=[]
            for draw in native_parts:
                indices=draw["faces"]
                classes=draw["faceSemantics"]
                if len(indices)!=len(classes):
                    _fail("actual projected geometry loses the complete visible-index roster")
                for ordinal,(triangle,properties) in enumerate(zip(indices,classes,strict=True)):
                    budget.charge(work=8)
                    if properties.get("occludes") is not True or (draw is part and ordinal==target["triangle"]):
                        continue
                    candidate=tuple(vec(draw["vertices"][i],3) for i in triangle)
                    blockers.extend(_triangle(camera,endpoints,candidate,budget))
            blocked=_union(blockers)
            unblocked=_visible(blocked)
            style_visible=_rows(result["visibleIntervals"],budget)
            style_hidden=_rows(result["occludedIntervals"],budget)
            if (not _when_intervals_match(style_visible,unblocked,thresholds[1])
                    or not _when_intervals_match(style_hidden,blocked,thresholds[1])
                    or any(abs(parameter-q)<=thresholds[1] for a,b in (*blocked,*unblocked) for q in (a,b))):
                _fail("reopened K04 result differs from the independent exact posed geometry interval calculation")
            is_visible=any(a<parameter<b for a,b in unblocked)
            name="visible" if is_visible else "occluded"
            if result.get("probeVisibility")!=name:
                _fail("K04 classified the independently projected actual material sample incorrectly")
            projected=_projection(camera,tracked)
            actual_pixel=list(map(math.floor,projected))
            if any(abs(a-b)>thresholds[0] for a,b in zip(projected,vec(result["projectedProbe"]["point"],2),strict=True)):
                _fail("signed K04 view and independent exact projection disagree")
            matches=[probe for probe in surface["points"] if probe.get("id")==paint["track"]]
            if (len(matches)!=1 or matches[0].get("component")!=target["component"] or matches[0].get("triangle")!=target["triangle"]
                    or matches[0].get("pixel")!=actual_pixel or matches[0].get("role")!=paint["surfaceRole"]
                    or matches[0].get("state")!=("observed-target-raster-fragment" if is_visible
                                               else "observed-opaque-foreground-raster-occlusion")):
                _fail("actual E04 shader pixel/opaque winner does not agree with the independent style interval")
            for codec,probes in samples.items():
                probe=probes.get(phase)
                if (probe is None or probe["frame"]!=index or probe["point"]!=actual_pixel or probe["visible"]!=is_visible):
                    _fail("the three independently decoded media paint probes must all bind to this verified native interval and phase")
            visible+=is_visible
            occluded+=not is_visible
            marks.append({"sourceClock":[phase.numerator,phase.denominator],"actualPixel":actual_pixel,
                "actualVisibleIntervals":len(unblocked),"actualOccludedIntervals":len(blocked),"state":name})
    if visible<2 or occluded<1:
        _fail("actual independent projection did not distinguish recurring visible and occluded highlight phases")
    return {"actualStylesOnIndependentlyObservedFrames":marks,"actualStyleSampleCount":len(marks),"sampledVisible":visible,"sampledOccluded":occluded,
            "surfaceRole":paint["surfaceRole"],"actualTrack":paint["track"]}
