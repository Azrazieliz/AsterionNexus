"""D05 independently observed shared-root native motion, actual colors and rejection."""
from fractions import Fraction
import math
import re
from .conformance import rational
from .contracts import OwnedFault
from .native_experiments import exact_pointer
from .wp04_continuous_observation import observe_spatial_contact, observe_spatial_separation


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _values(row,expected,bound):
    if (not isinstance(row,list) or len(row)!=len(expected) or
            any(type(v) not in (int,float) or not math.isfinite(v) or abs(v-z)>bound
                for v,z in zip(row,expected,strict=True))):
        fail("D05 actual original Motion coefficient does not match the independent calibration")


def _driver(row,period,amount,units):
    if (not isinstance(row,dict) or row.get("basis")!="harmonic" or row.get("units")!=units
            or rational(row.get("period"))!=period or not isinstance(row.get("harmonics"),list)
            or len(row["harmonics"])!=1):
        fail("D05 exact retained Motion evidence does not expose the original typed harmonic driver")
    term=row["harmonics"][0]
    vector=term.get("sin") if isinstance(term,dict) else None
    if not isinstance(vector,list) or not vector or term.get("order")!=1:
        fail("D05 actual source Motion harmonic is absent")
    _values(row.get("offset"),[0.]*len(vector),1e-12)
    _values(term.get("cos"),[0.]*len(vector),1e-12)
    if not any(type(v) in (float,int) and math.isclose(v,amount,rel_tol=0.,abs_tol=1e-12) for v in vector):
        fail("D05 original independent Motion amplitude differs from its calibrated source")


def _rgba(native,name,pointer,width,height,budget):
    value=exact_pointer(native["steps"][name]["result"],pointer)
    if isinstance(value,dict):
        value=value.get("nativeBytes")
    if not isinstance(value,list) or len(value)!=width*height*4:
        fail("D05 actual scoped renderer did not return the original bounded RGBA canvas", step=name)
    budget.charge(work=len(value))
    if any(type(n) is not int or not 0<=n<=255 for n in value):
        fail("D05 native renderer returned non-byte channels", step=name)
    return value


def observe_shared_motion(native,truth,budget,*,enrollment=None):
    from .checkpoint19_wp04_scenarios import _d10_timeline
    keys={"breath","wind","restScene","timeline","geometry","motionVerification","indices","tolerances",
          "raster","surfaceWitnesses","wrist"}
    if not isinstance(truth,dict) or set(truth)!=keys:
        fail("D05 needs independently frozen Character, motion, contact and renderer observations")
    steps=native["steps"]
    files=native["files"]
    required={"character":"K01","breathing":"K06","wind":"K06","conflicting":"K06","animation":"E04"}
    for role,profile in required.items():
        budget.charge(work=1)
        if files.get(role,{}).get("profile")!=profile:
            fail("D05 independently enrolled actual file has the wrong derivative", role=role)
    if len({(files[role]["namespace"],files[role]["revision"]) for role in ("breathing","wind","conflicting")})!=3:
        fail("D05 the third source must not alias either actual independent Motion original")
    if (native.get("receiverUnchanged") is not True or native["receiversBefore"]!=native["receiversAfter"]
            or not required.keys()<=native["receiversBefore"].keys()):
        fail("D05 native receiver and clipped sources were not independently observed unchanged")
    _driver(exact_pointer(steps["breathing"]["result"],truth["breath"]),2,.008,"m")
    _driver(exact_pointer(steps["wind"]["result"],truth["wind"]),3,.24,"N")
    solve=steps["solve"]["result"]
    rest=exact_pointer(solve,truth["restScene"])
    anchor=rest.get("nativeCharacterSource",{})
    if (any(anchor.get(f)!=files["character"][f] for f in ("namespace","revision"))
            or anchor.get("receiverTrainingRequired") is not False):
        fail("D05 actual native body does not come from the enrolled compatible Character")
    verified=exact_pointer(solve,truth["motionVerification"])
    sources=verified.get("sources")
    if not isinstance(sources,list) or len(sources)!=2:
        fail("D05 actual solved trajectory did not retain both distinct Motion calls")
    for item,role in zip(sources,("breathing","wind"),strict=True):
        if any(item.get("source",{}).get(f)!=files[role][f] for f in ("namespace","revision")):
            fail("D05 actual Motion result did not consume the exact independent source", role=role)
    if verified.get("complete") is not True or verified.get("coherent") is not True:
        fail("D05 native Motion production did not resolve both source bindings")

    timeline=exact_pointer(solve,truth["timeline"])
    times,states,bindings=_d10_timeline(timeline,budget,(6,))
    indices=truth["indices"]
    tolerances=truth["tolerances"]
    if (not isinstance(indices,list) or len(indices)!=2 or any(type(i) is not int or not 0<=i<len(bindings) for i in indices)
            or indices[0]==indices[1] or any(bindings[i].get("unit")!="m" for i in indices)
            or not isinstance(tolerances,list) or len(tolerances)!=2
            or any(type(q) not in (int,float) or not math.isfinite(q) or not 0<q<.007 for q in tolerances)):
        fail("D05 independent reduced observations do not bind two actual metric channels")
    if Fraction(3,2) not in times:
        fail("D05 actual shared native trajectory lacks the controlled interior clock key")
    omega=2*math.pi/3
    interior=None
    for time,state in zip(times,states,strict=True):
        budget.charge(work=96)
        t=float(time)
        q=.008*math.sin(math.pi*t)
        x=.12*(2*math.sin(omega*t)-omega*math.cos(omega*t))/(4+omega**2)
        qd=.008*math.pi*math.cos(math.pi*t)
        xd=.12*omega*(2*math.cos(omega*t)+omega*math.sin(omega*t))/(4+omega**2)
        actual_pos=[state["coordinates"][i] for i in indices]
        _values(actual_pos,[q,x],tolerances[0])
        _values([state["velocity"][i] for i in indices],[qd,xd],tolerances[1])
        if time==Fraction(3,2):
            interior=[*actual_pos,sum(actual_pos)]
    geom=exact_pointer(solve,truth["geometry"])
    policy=truth["surfaceWitnesses"]
    if not isinstance(policy,dict) or set(policy)!={"clearance","attachment"}:
        fail("D05 independent material contact and nonpenetration policies are both required")
    gap=observe_spatial_separation(geom,times,states,bindings,policy["clearance"],budget)
    contact=observe_spatial_contact(geom,times,states,bindings,policy["attachment"],budget)

    raster=truth["raster"]
    if (not isinstance(raster,dict) or set(raster)!={"width","height","pointer","samples"}
            or any(type(raster[k]) is not int or raster[k]<=0 for k in ("width","height"))
            or not isinstance(raster["samples"],list) or not raster["samples"]):
        fail("D05 needs independently frozen semantic cloth raster readback")
    w,h=raster["width"],raster["height"]
    opening,closing,inside=(_rgba(native,name,raster["pointer"],w,h,budget) for name in ("opening","closing","inside"))
    budget.charge(work=4*w*h)
    if opening!=closing:
        fail("D05 actual independently requested rendered seam is not closed")
    changed=0
    for row in raster["samples"]:
        budget.charge(work=12)
        if not isinstance(row,dict) or set(row)!={"pixel","openingRGBA","insideCycleRGBA"}:
            fail("D05 independent measured semantic cloth pixel is malformed")
        pixel=row["pixel"]
        if (not isinstance(pixel,list) or len(pixel)!=2 or any(type(n) is not int for n in pixel)
                or not 0<=pixel[0]<w or not 0<=pixel[1]<h):
            fail("D05 independent cloth raster pixel falls outside the actual scene")
        at=4*(w*pixel[1]+pixel[0])
        if opening[at:at+4]!=row["openingRGBA"] or inside[at:at+4]!=row["insideCycleRGBA"]:
            fail("D05 actual semantic cloth or shadow color disagrees with original held-out observation")
        changed+=row["openingRGBA"]!=row["insideCycleRGBA"]
    if not changed:
        fail("D05 independent raster observation did not distinguish the original cloth motion")
    failure=steps["adverse"]
    if (failure["observation"].get("expectedFailureObserved") is not True or not failure["result"].get("actualError")
            or failure["result"]["actualError"]!=failure["observation"].get("actualCode")
            or re.search(r"contradictory.*contact|hard.*constraint.*inconsistent|conflicting.*root|clipped hard assignments.*cannot share native coordinate",
                         failure["result"].get("message",""),re.IGNORECASE) is None):
        fail("D05 third Motion did not reach actual incompatible same-root physical constraints")
    def endpoints(index):
        values=[]
        for row in (states[0],states[-1]):
            value, rate=row["coordinates"][index],row["velocity"][index]
            outgoing=row.get("outgoingVelocity",row["velocity"])
            if not isinstance(outgoing,list) or len(outgoing)!=len(bindings) or outgoing[index]!=rate:
                fail("D05 actual shared trajectory has an undeclared opening/closing tangent discontinuity")
            values.extend((value,rate))
        return values
    result={"period_seconds_and_cycles":[int(times[-1]),int(times[-1]/2),int(times[-1]/3)],
            "root_relative_world_at_1_5_metres":interior,"root_endpoint_state":endpoints(indices[0]),
            "relative_endpoint_state":endpoints(indices[1]),"actualNonpenetration":gap,"actualMaterialAttachment":contact,
            "actualNonlinearWristContact":observe_wrist_contact(native,truth["wrist"],budget),"actualRenderedSeam":True,
            "actualChangedSemanticSamples":changed,"thirdSourceConflict":failure["result"]["actualError"]}
    if enrollment is not None:
        from .wp04_d05_qualification import observe_enrolled_d05
        result["actualNativeSharedEnrollment"]=observe_enrolled_d05(native,anchor,sources,enrollment,budget)
    return result


def _finite_scalar(value):
    if (type(value) not in (int,float) or (type(value) is int and value.bit_length()>128)
            or not math.isfinite(value)):
        fail("D05 finite-contact observation requires bounded finite native coefficients")
    return float(value)


def _evaluate_pose_expression(node,q,dq,clock,remaining,budget,depth=0):
    remaining[0]-=1
    budget.charge(work=64)
    if depth>32 or remaining[0]<0:
        fail("D05 independent original wrist expression exceeded the frozen grant")
    if type(node) in (int,float):
        return _finite_scalar(node)
    if not isinstance(node,dict):
        fail("D05 original wrist position is not a retained supported expression")
    op=node.get("op")
    if op=="constant":
        return _finite_scalar(node.get("value"))
    if op=="time":
        return clock
    if op in ("coordinate","velocity"):
        array=q if op=="coordinate" else dq
        index=node.get("index")
        if type(index) is not int or not 0<=index<len(array):
            fail("D05 actual wrist geometry references an absent retained coordinate")
        return array[index]
    args=node.get("args")
    arity={"sub":2,"div":2,"atan2":2,"neg":1,"sqrt":1,"sin":1,"cos":1,"exp":1,"cos-sqrt":1,"sinc-sqrt":1}
    if not isinstance(args,list) or not args or (op not in ("add","mul") and arity.get(op)!=len(args)):
        fail("D05 independent instrument does not admit this native wrist position expression", operation=op)
    vals=[_evaluate_pose_expression(a,q,dq,clock,remaining,budget,depth+1) for a in args]
    try:
        if op=="add":
            value=math.fsum(vals)
        elif op=="mul":
            value=math.prod(vals)
        elif op=="sub":
            value=vals[0]-vals[1]
        elif op=="div":
            value=vals[0]/vals[1]
        elif op=="atan2":
            value=math.atan2(*vals)
        elif op=="neg":
            value=-vals[0]
        elif op in ("cos-sqrt","sinc-sqrt"):
            x=math.sqrt(vals[0])
            value=math.cos(x) if op=="cos-sqrt" else math.sin(x)/x if x else 1.
        else:
            value={"sqrt":math.sqrt,"sin":math.sin,"cos":math.cos,"exp":math.exp}[op](vals[0])
    except (ValueError,ZeroDivisionError,OverflowError):
        fail("D05 actual independent wrist expression has a singular admissible phase", operation=op)
    return _finite_scalar(value)


def observe_wrist_contact(native,reference,budget):
    """Observe actual nonlinear finite-face constraints, not only a saved pass flag."""
    required={"timeline","mechanics","time","step","anchors","constraint","maximumExpressionNodes",
              "maximumTriangles","maximumAnchorDistanceErrorMetres","minimumAbsoluteDiscreteMultiplier"}
    if not isinstance(reference,dict) or set(reference)!=required:
        fail("D05 needs independent nonlinear wrist contact source, clock and physical load limits")
    actual=native["steps"]["wrist"]["result"]
    timeline=exact_pointer(actual,reference["timeline"])
    mechanical=exact_pointer(actual,reference["mechanics"])
    if not isinstance(timeline,dict) or not isinstance(mechanical,dict):
        fail("D05 native wrist stage did not retain timeline and solver state")
    path=timeline.get("coordinatePath",{})
    times=timeline.get("times")
    states=path.get("states")
    history=mechanical.get("frames")
    index=reference["step"]
    if (path.get("interpolation")!="cubic-hermite" or not isinstance(times,list) or not isinstance(states,list)
            or not isinstance(history,list) or mechanical.get("converged") is not True
            or len(states)!=len(times) or len(history)!=len(times)-1 or type(index) is not int or not 0<=index<len(history)):
        fail("D05 contact must select actual retained Hermite geometry and claimed solver cell")
    start,end=map(rational,times[index:index+2])
    clock=rational(reference["time"])
    if not start<clock<end:
        fail("D05 actual independently observed wrist edge must contact between original playback keys")
    old,new=states[index:index+2]
    a,b,c,d=(old.get("coordinates"),old.get("outgoingVelocity",old.get("velocity")),new.get("coordinates"),new.get("velocity"))
    if not all(isinstance(row,list) and row for row in (a,b,c,d)) or len({len(a),len(b),len(c),len(d)})!=1:
        fail("D05 actual nonlinear wrist state does not preserve its coordinate binding")
    u_source=(clock-start)/(end-start)
    u,dt=float(u_source),float(end-start)
    if not math.isfinite(dt) or dt<=0 or not 0<u<1:
        fail("D05 exact enclosed wrist source time collapses at observation precision")
    u2,u3=u*u,u*u*u
    budget.charge(work=384*len(a))
    q,dq=[],[]
    for x,v,z,w in zip(a,b,c,d,strict=True):
        x,v,z,w=map(_finite_scalar,(x,v,z,w))
        q.append((2*u3-3*u2+1)*x+(u3-2*u2+u)*dt*v+(-2*u3+3*u2)*z+(u3-u2)*dt*w)
        dq.append((6*u2-6*u)*x/dt+(3*u2-4*u+1)*v+(-6*u2+6*u)*z/dt+(3*u2-2*u)*w)
    geometry=mechanical.get("collisionGeometry",{})
    bank,vertices=geometry.get("triangles"),geometry.get("vertices")
    cap=reference["maximumTriangles"]
    expressions=reference["maximumExpressionNodes"]
    witnesses=reference["anchors"]
    if (not isinstance(bank,list) or not isinstance(vertices,list) or type(cap) is not int or not 0<len(bank)<=cap
            or type(expressions) is not int or not 0<expressions<=2**31 or not isinstance(witnesses,list) or len(witnesses)!=2):
        fail("D05 independent nonlinear wrist evaluation requires a frozen geometry/work and anchor roster")
    remaining=[expressions]
    points=[]
    faces=[]
    radii=[]
    for witness in witnesses:
        if not isinstance(witness,dict) or set(witness)!={"source","weights","denominator"}:
            fail("D05 wrist contact requires exact original oriented finite material anchors")
        budget.charge(work=len(bank))
        matches=[(i,row) for i,row in enumerate(bank) if isinstance(row,dict) and row.get("source")==witness["source"]]
        if len(matches)!=1:
            fail("D05 actual original wrist face identity does not uniquely bind its collision geometry")
        face,row=matches[0]
        indices=row.get("vertices")
        weights=witness["weights"]
        denom=witness["denominator"]
        if (not isinstance(indices,list) or len(indices)!=3 or any(type(i) is not int or not 0<=i<len(vertices) for i in indices)
                or len(set(indices))!=3 or not isinstance(weights,list) or len(weights)!=3 or type(denom) is not int or not 0<denom<=2**32
                or any(type(w) is not int or not 0<=w<=denom for w in weights) or sum(weights)!=denom):
            fail("D05 actual nonlinear wrist point has invalid finite incidence or barycentric weights")
        output=[]
        for i in indices:
            position=vertices[i].get("position")
            if not isinstance(position,list) or len(position)!=3:
                fail("D05 actual original wrist geometry does not contain its native position expression")
            output.append([_evaluate_pose_expression(node,q,dq,float(clock),remaining,budget) for node in position])
        points.append([math.fsum(v[k]*w/denom for v,w in zip(output,weights,strict=True)) for k in range(3)])
        faces.append(face)
        radii.append(_finite_scalar(row.get("thickness")))
    if faces[0]==faces[1] or min(radii)<0 or not all(isinstance(w.get("source"),dict) for w in witnesses):
        fail("D05 nonlinear wrist anchors must bind distinct actual surfaces")
    if witnesses[0]["source"].get("component")==witnesses[1]["source"].get("component"):
        fail("D05 selected original finite wrist contact must involve independently named components")
    error=abs(math.dist(*points)-sum(radii))
    tolerance=_finite_scalar(reference["maximumAnchorDistanceErrorMetres"])
    minimum=_finite_scalar(reference["minimumAbsoluteDiscreteMultiplier"])
    if not 0<tolerance<.003 or minimum<=0 or error>tolerance:
        fail("D05 actual independently reconstructed nonlinear wrist contact misses its true surface offset")
    step=history[index]
    independent=step.get("continuousVerification",{}).get("geometry",{})
    pairs=independent.get("pairs")
    if not isinstance(pairs,list):
        fail("D05 actual nonlinear wrist cell did not qualify original finite pair geometry")
    budget.charge(work=len(pairs))
    values=[row for row in pairs if isinstance(row,dict) and isinstance(row.get("triangles"),list)
            and sorted(row["triangles"])==sorted(faces) and row.get("coverageComplete") is True]
    if len(values)!=1 or not isinstance(values[0].get("intervals"),list):
        fail("D05 native wrist constraint did not bind its actual independently observed triangle pair")
    modes={"proved-admitted-moving-vertex-open-face-contact":"movingVertexFaceContact",
           "proved-admitted-unique-moving-edge-crossing-contact":"movingAnchoredEdgeContact",
           "proved-admitted-normal-only-finite-sliding-edge-contact":"normalOnlySlidingEdgeContact",
           "proved-admitted-moving-edge-contact":"movingBoundaryContact"}
    identity=reference["constraint"]
    if not isinstance(identity,str) or not identity:
        fail("D05 independent finite wrist witness needs the exact native physical constraint")
    supported=False
    for interval in values[0]["intervals"]:
        budget.charge(work=32)
        mode=modes.get(interval.get("classification"))
        interval_u=interval.get("parameter")
        if mode and isinstance(interval_u,list) and len(interval_u)==2:
            if Fraction(interval_u[0])<=u_source<=Fraction(interval_u[1]) and interval.get(mode,{}).get("admittedConstraint")==identity:
                supported=True
    residuals=step.get("residuals")
    if not isinstance(residuals,list):
        fail("D05 actual finite wrist cell has no independently inspectable constraint residuals")
    budget.charge(work=len(residuals))
    loads=[row for row in residuals if isinstance(row,dict) and row.get("id")==identity]
    if (not supported or len(loads)!=1 or loads[0].get("geometricallySatisfied") is not True
            or abs(_finite_scalar(loads[0].get("multiplier")))<minimum
            or step.get("forceVerification",{}).get("state")!="converged"):
        fail("D05 independently observed actual geometry was not coupled to its native finite wrist load")
    return {"actualSourceClock":[clock.numerator,clock.denominator],"actualFiniteFaces":faces,
            "actualAnchorDistanceErrorMetres":error,"actualDiscreteMultiplier":loads[0]["multiplier"],
            "actualAbsoluteDiscreteMultiplier":abs(loads[0]["multiplier"]),"actualOriginalConstraint":identity}
