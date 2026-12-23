"""Independent observation of a fitted K06 hinge from two original views."""
from fractions import Fraction
from hashlib import sha256
import math
from .conformance import rational, reserved, strict_json
from .contracts import OwnedFault
from .native_experiments import exact_pointer
from .wp04_depth_observation import projection, sub, dot, vec


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def finite(value):
    if type(value) not in (int,float) or (type(value) is int and value.bit_length()>128) or not math.isfinite(value):
        fail("D15 requires actual finite measured values and tolerances")
    return float(value)


def intersect_stereo(left,right,maximum_error):
    """Use actual two-ray geometry; reject rank loss and unseen extrapolation."""
    o,d=left
    p,e=right
    w=sub(o,p)
    a,b,c=dot(d,d),dot(d,e),dot(e,e)
    v,u=dot(d,w),dot(e,w)
    denominator=a*c-b*b
    if denominator<=0:
        fail("D15 actual stereo cameras do not triangulate the selected native anchor")
    t=(b*u-c*v)/denominator
    s=(a*u-b*v)/denominator
    if t<=0 or s<=0:
        fail("D15 independently triangulated actual anchor lies behind an observed camera")
    x=tuple(q+t*k for q,k in zip(o,d,strict=True))
    y=tuple(q+s*k for q,k in zip(p,e,strict=True))
    if dot(sub(x,y),sub(x,y))>Fraction(maximum_error)**2:
        fail("D15 actual stereo rays disagree beyond independently measured uncertainty")
    return tuple((q+k)/2 for q,k in zip(x,y,strict=True))


def _capture(native,item,budget,maxbytes,*,seconds_clock=False):
    if (not isinstance(item,dict) or set(item)!={"step","pointer","sha256","projectionPointer","framesPointer","workPointer"}
            or not isinstance(item["step"],str) or not (item["step"]=="evidence" or item["step"].startswith("evidence:"))
            or not isinstance(item["sha256"],str) or len(item["sha256"])!=64):
        fail("D15 exact original calibrated capture selector is invalid")
    step=native["steps"].get(item["step"])
    if not isinstance(step,dict) or step.get("observation",{}).get("operation")!="nativeResourceRead":
        fail("D15 independent stereo uses actual original native resource bytes")
    raw=exact_pointer(step["result"],item["pointer"])
    if not isinstance(raw,list) or not 0<len(raw)<=maxbytes:
        fail("D15 original stereo bytes exceed the independently granted extent")
    budget.charge(work=2*len(raw))
    if any(type(n) is not int or not 0<=n<=255 for n in raw):
        fail("D15 actual immutable original capture did not return byte values")
    encoded=bytes(raw)
    if sha256(encoded).hexdigest()!=item["sha256"]:
        fail("D15 actual original calibrated capture does not match the independent source pin")
    capture=strict_json(encoded,budget)
    work=exact_pointer(capture,item["workPointer"])
    if not isinstance(work,str) or not work:
        fail("D15 actual original stereo capture has no acquisition source work")
    origin,inverse,_=projection(exact_pointer(capture,item["projectionPointer"]))
    rows=exact_pointer(capture,item["framesPointer"])
    if not isinstance(rows,list) or not rows:
        fail("D15 original calibrated capture lacks actual observed hinge frames")
    phases={}
    for row in rows:
        budget.charge(work=15)
        if not isinstance(row,dict):
            fail("D15 original stereo key needs a phase and measured image correspondences")
        time=rational(row.get("time" if seconds_clock else "phase"))
        if seconds_clock:
            time/=2
        if (time<0 or (not seconds_clock and time>1)) or time in phases:
            fail("D15 original capture contains an ambiguous measured phase")
        refs={}
        for name in ("root","hinge","tip"):
            marker=row.get(name)
            if marker is not None:
                u,v=vec(marker,2)
                refs[name]=(origin,inverse((u,v,1)))
            elif not seconds_clock:
                fail("D15 untouched original did not resolve one of the actual measured hinge markers")
        phases[time]=refs
    return work,phases


def observe_motion_acquisition(native,reference,budget,*,enrollment=None,receiving_state_pointer=None):
    """Original stereo fits, off-grid independent selection, and actual K06 retargeting."""
    keys={"fitViews","heldoutViews","frame","maximumBytes","maximumRayError","maximumLengthError",
          "maximumAngleError","maximumPositionError","maximumVelocityError","fitPointer","samplePointer","retargetPointer","driver","receiverPoints"}
    if enrollment is not None:
        keys.add("selectionViews")
    if not isinstance(reference,dict) or set(reference)!=keys:
        fail("D15 needs a separately frozen stereo and native Motion acquisition witness")
    maximum_bytes=reference["maximumBytes"]
    frame=reference["frame"]
    if (type(maximum_bytes) is not int or not 0<maximum_bytes<=2**31 or not isinstance(frame,dict)
            or set(frame)!={"forward","lateral","normal"}):
        fail("D15 needs a bounded original acquisition grant and independent hinge frame")
    error=finite(reference["maximumRayError"])
    length_error=finite(reference["maximumLengthError"])
    angle_error=finite(reference["maximumAngleError"])
    position_error=finite(reference["maximumPositionError"])
    velocity_error=finite(reference["maximumVelocityError"])
    if not (0<error<.03 and 0<length_error<.1 and 0<angle_error<=.004 and 0<position_error<.02 and 0<velocity_error<.025):
        fail("D15 tolerances do not distinguish the independent measured alternatives")
    axis=tuple(tuple(map(float,vec(frame[name],3))) for name in ("forward","lateral","normal"))
    a,b,n=axis
    if (any(abs(dot(v,v)-1.)>1e-8 for v in axis)
            or any(abs(dot(x,y))>1e-8 for x,y in ((a,b),(a,n),(b,n)))
            or a[1]*b[2]*n[0]-a[2]*b[1]*n[0]+a[2]*b[0]*n[1]-a[0]*b[2]*n[1]+a[0]*b[1]*n[2]-a[1]*b[0]*n[2]<.999999):
        fail("D15 frozen anatomical hinge frame is not a right-handed calibrated basis")
    work_sets={}
    read_hashes=set()
    fit_angles={}
    heldout_angle=heldout_tip=None
    roots={}
    original_rows=[("fit",reference["fitViews"],tuple(Fraction(k,4) for k in range(5))),
                   ("heldout",reference["heldoutViews"],(Fraction(0),Fraction(1,16),Fraction(1)))]
    if enrollment is not None:
        original_rows.insert(1,("selection",reference["selectionViews"],(Fraction(0),Fraction(1,8),Fraction(1,4),Fraction(1))))
    for label,request,phases in original_rows:
        if not isinstance(request,list) or len(request)!=2:
            fail("D15 fit and held-out motion each require actual stereo originals")
        with reserved(budget,2*maximum_bytes*64+8192):
            pair=[]
            work=[]
            roots[label]=[]
            for item in request:
                if not isinstance(item,dict) or item.get("sha256") in read_hashes:
                    fail("D15 fitting and held-out stereo may not reuse original bytes")
                actual,values=_capture(native,item,budget,maximum_bytes,
                    seconds_clock=enrollment is not None and label in {"fit","selection"})
                read_hashes.add(item["sha256"])
                roots[label].append(item["sha256"])
                work.append(actual)
                pair.append(values)
            if any(set(work)&seen for seen in work_sets.values()):
                fail("D15 fit, selection and untouched original stereo must not reuse actual captured works")
            work_sets[label]=set(work)
            for phase in phases:
                if any(phase not in capture or set(capture[phase])!={"root","hinge","tip"} for capture in pair):
                    fail("D15 actual original stereo lacks an independently controlling visible phase")
                root,hinge,tip=[intersect_stereo(pair[0][phase][name],pair[1][phase][name],error)
                                for name in ("root","hinge","tip")]
                first,second=sub(hinge,root),sub(tip,hinge)
                for arm in (first,second):
                    if abs(math.sqrt(float(dot(arm,arm)))-.30)>length_error or abs(dot(n,arm))>length_error:
                        fail("D15 actual triangulated articulated edges violate the original measured hinge geometry")
                if dot(a,first)<=0 or abs(dot(b,first))>length_error:
                    fail("D15 actual first articulated edge does not retain its calibrated root-frame direction")
                angle=math.atan2(dot(b,second),dot(a,second))
                target=.1*math.sin(2*math.pi*float(phase))
                if abs(angle-target)>angle_error:
                    fail("D15 independent measured stereo phase contradicts the selected physical flap law")
                if label=="fit":
                    fit_angles[phase]=angle
                elif label=="heldout" and phase==Fraction(1,16):
                    rival=target+.025*math.sin(8*math.pi*float(phase))
                    if abs(angle-rival)<=angle_error:
                        fail("D15 actual off-grid stereo observation does not resolve the competing alias")
                    heldout_angle=angle
                    local_tip=sub(tip,root)
                    heldout_tip=[float(dot(axis,local_tip)) for axis in (a,b)]
    # Independent least squares on the four independent basis rows. The
    # closing endpoint is observed above and deliberately not counted twice.
    bias=sum(fit_angles[Fraction(i,4)] for i in range(4))/4.
    cos=(fit_angles[Fraction(0)]-fit_angles[Fraction(1,2)])/2.
    sin=(fit_angles[Fraction(1,4)]-fit_angles[Fraction(3,4)])/2.
    steps=native["steps"]
    fit=exact_pointer(steps["reconstruct-motion"]["result"],reference["fitPointer"])
    if (not isinstance(fit,dict) or fit.get("derivative")!="K06" or fit.get("kind")!="periodic-field"
            or fit.get("independentlyAccepted") is not False):
        fail("D15 reconstruction did not yield an actual unaccepted operative K06 fit")
    law=fit.get("value")
    if (not isinstance(law,dict) or law.get("schema")!="asterion.fitted-native-periodic-field/1"
            or law.get("basis")!="harmonic" or rational(law.get("period"))!=2
            or law.get("hiddenGeometryAndForces")!="not-inferred-from-periodic-fields-alone"
            or not isinstance(law.get("offset"),list) or len(law["offset"])!=1
            or not isinstance(law.get("harmonics"),list) or not law["harmonics"]):
        fail("D15 actual fitted Motion must retain unknown forces and the original operative periodic law")
    if abs(finite(law["offset"][0])-bias)>angle_error:
        fail("D15 fitted position offset disagrees with independently triangulated motion")
    harmonics={}
    for term in law["harmonics"]:
        budget.charge(work=64)
        if (not isinstance(term,dict) or type(term.get("order")) is not int or term["order"]<=0
                or term["order"] in harmonics or any(not isinstance(term.get(f),list) or len(term[f])!=1 for f in ("sin","cos"))):
            fail("D15 actual operative fitted coefficients have invalid scalar hinge scope")
        harmonics[term["order"]]=(finite(term["sin"][0]),finite(term["cos"][0]))
    if (1 not in harmonics or abs(harmonics[1][0]-sin)>angle_error or abs(harmonics[1][1]-cos)>angle_error
            or sum(math.hypot(*term) for n,term in harmonics.items() if n!=1)>angle_error):
        fail("D15 actual fit contains an unresolved or independently contradicted alias")
    admitted=fit.get("sourceScope")
    if (not isinstance(admitted,dict) or not isinstance(admitted.get("sourceRoots"),list) or not set(roots["fit"]+roots.get("selection",[]))<=set(admitted["sourceRoots"])
            or set(roots["heldout"])&set(admitted["sourceRoots"])):
        fail("D15 native K06 fit does not cite its actual original fitting stereo roots")

    driver=reference["driver"]
    if not isinstance(driver,str) or not driver:
        fail("D15 requires the exact actual K06 driver selected for independent replay")
    def field(step,pointer):
        result=exact_pointer(steps[step]["result"],pointer)
        if (not isinstance(result,dict) or result.get("state")!="native-sampled-fields"
                or result.get("receiverModified") is not False or result.get("sourceAuthorityUnchanged") is not True
                or not isinstance(result.get("fields"),list)):
            fail("D15 independent observation did not reopen the actual K06 sampled role contract")
        selected=[]
        for row in result["fields"]:
            budget.charge(work=1)
            if isinstance(row,dict) and row.get("id")==driver:
                selected.append(row)
        if len(selected)!=1:
            fail("D15 actual scoped K06 output does not bind the selected native driver")
        row=selected[0]
        if (rational(row.get("nativeDriver",{}).get("period"))!=2 or not isinstance(row.get("samples"),list) or not row["samples"]):
            fail("D15 actual reconstructed native driver does not retain its two-second phase law")
        return result,row

    def sampled(row):
        phases={}
        for sample in row["samples"]:
            budget.charge(work=80)
            if not isinstance(sample,dict):
                fail("D15 actual native Motion clock lacks typed retained samples")
            phase=rational(sample.get("time"))/2
            q,dq=sample.get("value"),sample.get("derivative")
            if (phase in phases or not 0<=phase<=1 or not isinstance(q,list) or len(q)!=1
                    or not isinstance(dq,list) or len(dq)!=1):
                fail("D15 actual native rotational sample repeats or has invalid dimension")
            phases[phase]=(finite(q[0]),finite(dq[0]))
        return phases
    actual,captured=field("sample-motion",reference["samplePointer"])
    native_file=native["files"]["motion"]
    if not all(actual.get("source",{}).get(k)==native_file.get(k) for k in ("namespace","revision")):
        fail("D15 actual native driver sample came from a substituted K06 file")
    samples=sampled(captured)
    for phase,(q,dq) in samples.items():
        budget.charge(work=96)
        angle=2*math.pi*float(phase)
        predicted=bias+cos*math.cos(angle)+sin*math.sin(angle)
        velocity=math.pi*(-cos*math.sin(angle)+sin*math.cos(angle))
        if abs(q-predicted)>angle_error or abs(dq-velocity)>velocity_error:
            fail("D15 actual native sampled K06 differs from independent reconstructed phase or derivative")
    if not {Fraction(0),Fraction(1,16),Fraction(1)}<=samples.keys():
        fail("D15 actual reopened K06 did not permit independent endpoint and off-grid sampling")
    transfer,mapped=field("retarget-motion",reference["retargetPointer"])
    mapped_samples=sampled(mapped)
    band=mapped_samples.get(Fraction(1,8))
    receiver_port=transfer.get("retargeting")
    if (band is None or not isinstance(receiver_port,dict) or receiver_port.get("state")!="native-retarget-candidate"
            or not isinstance(mapped.get("transfer"),dict) or abs(band[0]-.1/math.sqrt(2))>angle_error
            or not all(transfer.get("source",{}).get(k)==native_file.get(k) for k in ("namespace","revision"))):
        fail("D15 actual retargeted native channel did not preserve the source hinge law")
    bound=receiver_port.get("receiver",{})
    receiver=native["files"]["receiver"]
    if enrollment is None:
        if not isinstance(bound,dict) or not all(bound.get(k)==receiver.get(k) for k in ("namespace","revision")):
            fail("D15 actual measured segment was not bound to the independent receiver")
    else:
        from .wp04_d15_candidate import observe_independent_receiver_state
        observe_independent_receiver_state(steps["receiver"],receiving_state_pointer,bound,receiver,budget)
    pointers=reference["receiverPoints"]
    if not isinstance(pointers,dict) or set(pointers)!={"hinge","tip"}:
        fail("D15 independent observer needs the actual enrolled receiver segment points")
    receiver_result=steps["receiver"]["result"]
    hinge,tip=(vec(exact_pointer(receiver_result,pointers[name]),3) for name in ("hinge","tip"))
    if enrollment is not None and not all(pointers[k].startswith(receiving_state_pointer+"/native/") for k in pointers):
        fail("D15 the independently measured receiving arm must come from the exact bound state, not unrelated receiver metadata")
    segment=math.sqrt(float(dot(sub(tip,hinge),sub(tip,hinge))))
    lateral=segment*math.sin(band[0])
    if abs(segment-.4)>length_error or abs(lateral-.4*math.sin(.1/math.sqrt(2)))>position_error:
        fail("D15 retargeting did not preserve actual independently measured receiver dimensions")
    # NativeExperimentSession independently reopens and fingerprints actual
    # signed package closures before and after the enrolled native requests.
    before, after = native.get("receiversBefore"), native.get("receiversAfter")
    if not isinstance(before,dict) or before!=after or native_file.get("profile")!="K06":
        fail("D15 native K06 and novel receiver revisions lack independently reopened immutable closures")
    for role, expected in (("motion",native_file),("receiver",receiver)):
        reopened=before.get(role)
        def sha(value):
            return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)
        if (not isinstance(reopened,dict) or reopened.get("materialized") is not True
                or not all(reopened.get(k)==expected.get(k) for k in ("namespace","revision"))
                or not all(sha(reopened.get(k)) for k in ("signedManifestChunk","closureDigest"))):
            fail("D15 independently reopened closure does not bind the actual complete package",role=role)
    if enrollment is not None:
        from .wp04_d15_candidate import observe_prepared_d15
        prepared=observe_prepared_d15(native,fit,actual.get("source"),enrollment,budget)
    else:
        prepared=None
    from .wp04_d15_hinge_authority import observe_hinge_authority
    authority=observe_hinge_authority(law,captured,mapped,actual.get("source"),transfer.get("source"),bound,
                                     samples,mapped_samples,segment,angle_error,velocity_error,budget)
    return {"actualFitBiasCosSin":[bias,cos,sin],"independentSourceWorksDisjoint":True,
            "actualSampledPhases":len(samples),"actualRetargetLateralMetres":lateral,
            "forceIdentification":"not-established-by-kinematic-evidence",
            "actualReopenedHingeAuthority":authority,"actualPreparedMotion":prepared,
            "actualVerifiedFitCaptureRoots":sorted(roots["fit"]),"actualVerifiedHeldoutCaptureRoots":sorted(roots["heldout"]),
            **({"actualVerifiedSelectionCaptureRoots":sorted(roots["selection"])} if "selection" in roots else {}),
            "observed_quarter_angles_radians":[fit_angles[Fraction(i,4)] for i in range(5)],
            "periodic_coefficients":[finite(law["offset"][0]),harmonics[1][1],harmonics[1][0]],
            "heldout_angle_alternatives_radians":[heldout_angle,heldout_angle+.025],
            "heldout_tip_metres":heldout_tip}
