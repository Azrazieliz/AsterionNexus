"""Enroll independent original temporal motion witnesses for ordinary E04."""
from copy import deepcopy
from math import gcd

from .contracts import OwnedFault

SCHEMA = "asterion.native-heldout-temporal-flow/1"
CALIBRATION = "asterion.native-original-raster-temporal-flow/1"


def enrolled_temporal_flow(value,tracks,actual,evidence,*,extent,maximum_frames,namespace,budget):
    """Seal exact sparse motions; never promote source clips to trained content."""
    rows=value if isinstance(value,list) else []
    if not rows or not tracks:
        raise OwnedFault("unacquired_planar_temporal_flow","Actual raster feature enrollment and distinct temporal holdouts are required")
    by_role={row["role"]:row for row in tracks}
    draft_ids=set()
    tested_inputs=set()
    # Reject reuse of the very pixels that supplied a track's identity patch.
    patch_roots={row["independentCalibration"]["evidenceRoot"] for row in tracks}
    patch_digests={row["independentCalibration"]["mediaSha256"] for row in tracks}
    width,height=extent[-1],extent[-2]
    def sha(x):return isinstance(x,str) and len(x)==64 and all(c in "0123456789abcdef" for c in x)
    def label(x):return isinstance(x,str) and 0<len(x.encode("utf-8"))<=512 and x!="self"
    checked=[]
    observation_digests=set()
    estimated=0
    for row in rows:
        budget.charge(1)
        keys={"schema","id","label","conditioningSha256","original","frameCount","frameDelay","witnesses"}
        if not isinstance(row,dict) or set(row) not in (keys,keys|{"reappearingPaint"}) or row["schema"]!=SCHEMA or not label(row["id"]) or row["id"]=="none" or not label(row["label"]):
            raise OwnedFault("invalid_planar_temporal_flow","Typed original temporal evidence registration is required")
        digest=row["conditioningSha256"];count=row["frameCount"];delay=row["frameDelay"]
        if not sha(digest) or type(count) is not int or not 2<=count<=maximum_frames or not isinstance(delay,dict) or set(delay)!={"numerator","denominator"} or any(type(n) is not int or not 0<n<2**53 for n in delay.values()) or gcd(delay["numerator"],delay["denominator"])!=1:
            raise OwnedFault("invalid_planar_temporal_flow","The held-out motion must bind the exact original raster and canonical playback clock")
        pin=row["original"]
        pin_fields={"evidenceRoot","namespace","revision","mediaSha256","partition"}
        if not isinstance(pin,dict) or set(pin) not in (pin_fields,pin_fields|{"resource"},pin_fields|{"resource","track"}) or pin["partition"]!="protected-independent" or not sha(pin["mediaSha256"]) or any(not label(pin[n]) for n in ("evidenceRoot","namespace","revision")) or pin["namespace"]==namespace or pin["mediaSha256"]==digest:
            raise OwnedFault("unacquired_planar_temporal_flow","Temporal targets require a separately owned original recording, not the inference source itself")
        resource=pin.get("resource");track_index=pin.get("track")
        if ("resource" in pin and not label(resource) or "track" in pin and
                (type(track_index) is not int or not 0<=track_index<2**32)):
            raise OwnedFault("invalid_planar_temporal_flow","Exact original capture resource and optional track identity are required")
        paint=row.get("reappearingPaint")
        if "reappearingPaint" in row:
            if resource is None or not isinstance(paint,list) or not 1<=len(paint)<=64:
                raise OwnedFault("unacquired_planar_temporal_flow","Reappearing pigment must have bounded exact independently readable source video")
            seen_ids=set();last_address=None
            for probe in paint:
                budget.charge(4)
                if (not isinstance(probe,dict) or set(probe)!={"id","region","originalOccluder","hiddenFrame","frame","pixelIndex",
                        "originalPixel","minimumOriginalColorChange","maximumVisibleRgbaError"}
                        or any(not label(probe[k]) or len(probe[k].encode())>256 for k in ("id","region","originalOccluder"))
                        or probe["region"]==probe["originalOccluder"] or probe["id"] in seen_ids
                        or any(type(probe[k]) is not int for k in ("hiddenFrame","frame","pixelIndex","minimumOriginalColorChange","maximumVisibleRgbaError"))
                        or not 0<=probe["hiddenFrame"]<probe["frame"]<count or not 0<=probe["pixelIndex"]<width*height
                        or not 0<=probe["maximumVisibleRgbaError"]<=32
                        or not probe["maximumVisibleRgbaError"]<probe["minimumOriginalColorChange"]<=255
                        or not isinstance(probe["originalPixel"],list) or len(probe["originalPixel"])!=2
                        or any(type(x) is not int for x in probe["originalPixel"])
                        or not 0<=probe["originalPixel"][0]<width or not 0<=probe["originalPixel"][1]<height):
                    raise OwnedFault("invalid_planar_temporal_flow","Distinct actual original reappearance colors require signed region, occluder, ray and exact clock")
                address=(probe["frame"],probe["pixelIndex"])
                if last_address is not None and address<=last_address:
                    raise OwnedFault("invalid_planar_temporal_flow","Reappearance pixels need distinct sorted retained frame addresses")
                seen_ids.add(probe["id"]);last_address=address
        root=pin["evidenceRoot"]
        admitted=actual.get(root)
        owner=admitted.get("source") if isinstance(admitted,dict) else None
        calibration=admitted.get("native",{}).get("rasterTemporalFlowCalibration") if isinstance(admitted,dict) and isinstance(admitted.get("native"),dict) else None
        if (root not in evidence or root in patch_roots or pin["mediaSha256"] in patch_digests
                or not isinstance(owner,dict) or owner.get("namespace")!=pin["namespace"] or owner.get("revision")!=pin["revision"]
                or admitted.get("sha256")!=pin["mediaSha256"] or not isinstance(calibration,dict)
                or calibration.get("schema")!=CALIBRATION or calibration.get("partition")!="protected-independent"
                or calibration.get("derivative")!="E04" or calibration.get("width")!=width or calibration.get("height")!=height
                or calibration.get("sourceSha256")!=pin["mediaSha256"]
                or calibration.get("originalResource")!=(None if resource is None else {"object":resource,"track":track_index})
                or calibration.get("comparison")!={key:row[key] for key in
                    ("conditioningSha256","frameCount","frameDelay","witnesses","reappearingPaint") if key in row}):
            raise OwnedFault("unacquired_planar_temporal_flow","No actually authorized held-out original binds the precise signed temporal witness set")
        if row["id"] in draft_ids or (digest,count,delay["numerator"],delay["denominator"],pin["mediaSha256"]) in tested_inputs:
            raise OwnedFault("invalid_planar_temporal_flow","Distinct native temporal comparison identities are required")
        draft_ids.add(row["id"]);tested_inputs.add((digest,count,delay["numerator"],delay["denominator"],pin["mediaSha256"]))
        witnesses=row["witnesses"]
        if not isinstance(witnesses,list) or not witnesses:
            raise OwnedFault("invalid_planar_temporal_flow","At least one actual tracked transition must be identified")
        seen=set();nonzero=0;last=None
        for w in witnesses:
            budget.charge(1)
            required={"role","toFrame","priorLattice","nextLattice","maximumDisplacementErrorTicks"}
            if not isinstance(w,dict) or set(w) not in (required,required|{"fromFrame"}):
                raise OwnedFault("invalid_planar_temporal_flow","Flow witnesses need actual corresponding original feature positions, time and calibrated error")
            role=w["role"];frame=w["toFrame"];err=w["maximumDisplacementErrorTicks"]
            track=by_role.get(role) if isinstance(role,str) else None
            if not track or type(frame) is not int or not 1<=frame<count or type(err) is not int or not 1<=err<2**53:
                raise OwnedFault("invalid_planar_temporal_flow","Independently observable roles must use the real retained frame clock")
            first=w.get("fromFrame",frame-1)
            recovery=track.get("visibilityRecovery")
            if type(first) is not int or not 0<=first<frame or frame-first-1>(recovery["maximumUnobservedFrames"] if recovery else 0):
                raise OwnedFault("invalid_planar_temporal_flow","An observed motion interval may span only the signed feature visibility recovery grant")
            q=track.get("pixelSubdivisions",1)
            def point(a):return isinstance(a,list) and len(a)==2 and all(type(x) is int for x in a) and 0<=a[0]<q*width and 0<=a[1]<q*height
            a,z=w["priorLattice"],w["nextLattice"]
            if not point(a) or not point(z) or (role,frame) in seen or last is not None and last>(role,frame):
                raise OwnedFault("invalid_planar_temporal_flow","Distinct ordered temporal witnesses need in-domain independently observed positions")
            seen.add((role,frame));last=(role,frame)
            if (z[0]-a[0])**2+(z[1]-a[1])**2>err**2:nonzero+=1
        if nonzero==0:
            raise OwnedFault("invalid_planar_temporal_flow","Source motion must clear its independently signed uncertainty at a genuine timed witness")
        observation_key=(pin["mediaSha256"],tuple((w["role"],w["toFrame"]) for w in witnesses))
        if observation_key in observation_digests:
            raise OwnedFault("invalid_planar_temporal_flow","A renamed witness does not become separate observed motion evidence")
        observation_digests.add(observation_key)
        estimated+=8192+sum(1024+len(w["role"].encode("utf-8")) for w in witnesses)+8192*len(paint or ())
        checked.append(row)
    budget.charge(work=len(checked),reserve=estimated)
    try:
        return deepcopy(checked)
    except BaseException:
        budget.release(estimated)
        raise


def capture_program(policy,width,height,bounded):
    """The same owned policy serves portable and live retained callers."""
    roster=policy["heldOutTemporalFlow"]
    frames=max(row["frameCount"] for row in roster)
    pixels=width*height
    return {"schema":"asterion.codec/1","format":"video","input":"bytes","layout":"animation-original-temporal-flow",
        "maximumFrames":frames,"maximumPixels":frames*pixels,"maximumFramePixels":pixels,
        "maximumEncodedFrameBytes":bounded,"maximumMetadataBytes":bounded,"width":width,"height":height,
        "heldOutTemporalFlow":roster,"committedFeatureTracking":policy["committedFeatureTracking"]}


def observation_expression(program,bounded,expected,source,track):
    """Read and measure through the same authority and kernel in both callers."""
    from ..knowledge_providers import Both, C, G, L, Q, R, Require, T, V
    from .production_native import scoped_request
    handle=V("temporalCaptureAuthority")
    descriptor=V("temporalCaptureDescriptor")
    info=G(descriptor,"/info")
    mime=G(info,"/mime")
    pin=R(namespace=G(descriptor,"/namespace"),revision=G(descriptor,"/revision"),
        object=G(handle,"/object"),sha256=G(info,"/sha256"))
    def query(operation,**fields):
        return {"op":"native.query","request":scoped_request(handle,operation=C(operation),id=G(handle,"/object"),**fields)}
    sha=G(expected,"/original/mediaSha256")
    declared=G(expected,"/original/resource",C(None))
    requested_track=G(expected,"/original/track",C(None))
    observed=V("temporalCaptureObservation")
    return L([
        ("temporalCaptureAuthority",Require(Both(
            Q("eq",G(source,"/namespace"),G(expected,"/original/namespace")),
            Q("eq",G(source,"/revision"),G(expected,"/original/revision")),
            Q("ne",G(source,"/revision"),C("self")),
            T(Q("eq",declared,C(None)),C(True),Both(Q("eq",G(source,"/object"),declared),
               Q("eq",track,requested_track)))),source,
            "exact-independent-temporal-capture-owner-revision-and-declared-resource")),
        ("temporalCaptureDescriptor",query("resourceInfo")),
        ("temporalCaptureLimit",Require(Both(Q("eq",G(descriptor,"/namespace"),G(handle,"/namespace")),
            Q("eq",G(descriptor,"/revision"),G(handle,"/revision")),Q("eq",G(info,"/sha256"),sha),
            Q("gt",G(info,"/size"),C(0)),Q("le",G(info,"/size"),C(bounded)),
            Q("in",mime,C(["video/quicktime","video/mp4","video/webm","video/x-ivf"]))),
            C(bounded),"actual-reopened-original-video-digest-and-packet-timed-mime")),
        ("temporalCaptureObservation",G(query("conditionVideo",mode=C("temporal-flow"),captureProgram=C(program),
            expectedSourceSha256=sha,maximumSourceBytes=V("temporalCaptureLimit"),track=track,witnessId=G(expected,"/id"),
            **{k:C(v) for k,v in program.items() if k.startswith("maximum")}),"/observation")),
    ],Require(Both(Q("eq",G(observed,"/sourceSha256"),sha),Q("eq",G(observed,"/witnessId"),G(expected,"/id"))),
        R(observation=observed,sourcePin=pin,independentEvidenceRoot=G(expected,"/original/evidenceRoot"),
            calibrationCreated=C(False)),
        "actual-independent-original-motion-readback-kept-separate-from-calibration-authority"))


def observation_program(namespace,plan,operations):
    from ..knowledge_providers import At, C, Filter, G, I, L, Len, Program, Q, Require, V
    from .production_native import resource_functions
    raw=I()
    body=L([
        ("captureRoster",Filter(C(plan["original_flow_roster"]),Q("eq",G(V("item"),"/id"),G(raw,"/witnessId")))),
        ("captureWitness",At(Require(Q("eq",Len(V("captureRoster")),C(1)),V("captureRoster"),
            "one-admitted-protected-independent-original-temporal-witness"),C(0))),
    ],observation_expression(plan["original_flow_capture_program"],
        plan["original_flow_maximum_input"],V("captureWitness"),G(raw,"/source"),G(raw,"/track",C(None))))
    return Program(body,resource_functions())
