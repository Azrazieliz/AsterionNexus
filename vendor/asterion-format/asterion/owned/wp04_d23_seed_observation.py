"""Independently recover the small measured planar D23 seed mechanism."""
from fractions import Fraction
from hashlib import sha256
import math
import os
import stat

from .conformance import rational,reserved
from .contracts import OwnedFault
from .native_experiments import exact_pointer

D23_SCOPE="asterion.d23-precreator-motion-seed/1"
SOURCE_ROLES=frozenset({"motion","held-out-original"})


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","D23 pre-Creator Motion observation: "+message)


def admit_precreator_host(files,options,paths,fixed,budget,*,maximum_seed_bytes):
    if (set(files)!=set(fixed) or set(files)!=SOURCE_ROLES or files["motion"].profile!="K06"
            or files["held-out-original"].profile not in (None,"neutral")):
        fail("the exact ordinary seed and independent raw original are the only admitted packages")
    for role,opts in options.items():
        budget.charge(work=64)
        if (files[role].operation_capabilities or files[role].allowed_effects or
                any(opts.get(key) for key in ("dependencies","creator","edit","construct","taskRuntime","publication","signingKeyFile"))):
            fail("the standalone ordinary seed evaluation cannot invoke Creator, foreign sources or publication")
    fingerprint=sha256()
    fd=os.open(paths["motion"],os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    with os.fdopen(fd,"rb") as seed, reserved(budget,2<<20):
        initial=os.fstat(seed.fileno())
        if not stat.S_ISREG(initial.st_mode) or not 0<initial.st_size<=maximum_seed_bytes:
            fail("actual ordinary seed exceeds the independently bounded signed file digest grant")
        remaining=initial.st_size
        while remaining:
            raw=seed.read(min(1<<20,remaining))
            if not raw:
                fail("exact native seed ended before its measured signed byte extent")
            remaining-=len(raw)
            budget.charge(work=len(raw))
            fingerprint.update(raw)
        final=os.fstat(seed.fileno())
        if (initial.st_size,initial.st_dev,initial.st_ino,initial.st_mtime_ns,initial.st_ctime_ns)!=(
                final.st_size,final.st_dev,final.st_ino,final.st_mtime_ns,final.st_ctime_ns):
            fail("actual signed seed changed during independent immutable-byte observation")
    return {"immutableFileRoles":sorted(files),"actualSeedFileSha256":fingerprint.hexdigest(),
            "compute":"actual ordinary signed K06 evaluation without foreign package grants"}


def validate_calibration(reference):
    names=("root","hinge","tip")
    if (not isinstance(reference,dict) or set(reference)!={"pixelsToMetres","pixelOrigin","markers","maximumLengthMetres","maximumAngleRadians"}
            or not isinstance(reference["markers"],dict) or set(reference["markers"])!=set(names)):
        fail("actual raw loop needs independent calibrated camera and visible root/hinge/tip witnesses")
    matrix=reference["pixelsToMetres"]
    origin=reference["pixelOrigin"]
    if (not isinstance(matrix,list) or len(matrix)!=2 or not isinstance(origin,list) or len(origin)!=2
            or any(not isinstance(row,list) or len(row)!=2 for row in matrix)
            or any(type(v) not in (float,int) or not math.isfinite(v) for row in (*matrix,origin) for v in row)
            or matrix[0][0]*matrix[1][1]==matrix[0][1]*matrix[1][0]):
        fail("physical reference-plane calibration must retain an invertible, finite metric mapping")
    markers=set()
    for name in names:
        row=reference["markers"][name]
        if (not isinstance(row,dict) or set(row)!={"rgba","rectangle","minimumPixels","maximumPixels"}
                or not isinstance(row["rgba"],list) or len(row["rgba"])!=4 or row["rgba"][3]!=255
                or any(type(v) is not int or not 0<=v<=255 for v in row["rgba"])
                or not isinstance(row["rectangle"],list) or len(row["rectangle"])!=4
                or any(type(v) is not int for v in row["rectangle"])
                or any(type(row[k]) is not int for k in ("minimumPixels","maximumPixels"))
                or not 0<row["minimumPixels"]<=row["maximumPixels"]):
            fail("each marker needs an independently typed and bounded visible color raster region")
        markers.add(tuple(row["rgba"]))
    if (len(markers)!=3 or any(type(reference[key]) not in (float,int) or not math.isfinite(reference[key])
            or not 0<reference[key]<limit for key,limit in (("maximumLengthMetres",.03),("maximumAngleRadians",.025)))):
        fail("the independently frozen calibration must distinguish missing geometry and a static flap")
    return reference


def _loop_measure(record,reference,budget,*,require_repeat=False,reopened_law=None):
    validate_calibration(reference)
    decoded=record.get("decoded",{})
    frames=decoded.get("frames")
    if (record.get("mediaType")!="image/apng" or not isinstance(frames,list) or len(frames)<16
            or (require_repeat and decoded.get("envelope",{}).get("plays")!=0)):
        fail("actual original loop must be independently decoded as a true repeated APNG with nontrivial temporal samples")
    elapsed=Fraction(0)
    measured=[]
    for frame in frames:
        duration=rational(frame["duration"])
        if duration<=0 or elapsed+duration>2:
            fail("raw measured original source clock does not cover the exact two-second period")
        rgba=frame.get("rgba")
        width,height=frame["width"],frame["height"]
        if not isinstance(rgba,bytes) or len(rgba)!=4*width*height:
            fail("raw measured marker observations require full actual bounded decoded RGBA")
        points={}
        for name,scope in reference["markers"].items():
            x0,y0,x1,y1=scope["rectangle"]
            if not 0<=x0<x1<=width or not 0<=y0<y1<=height:
                fail("independently calibrated marker region leaves the original raw image")
            mark=bytes(scope["rgba"])
            count=sum_x=sum_y=0
            for y in range(y0,y1):
                budget.charge(work=(x1-x0)*8)
                for x in range(x0,x1):
                    at=(y*width+x)*4
                    if rgba[at:at+4]==mark:
                        count+=1
                        sum_x+=x
                        sum_y+=y
            if not scope["minimumPixels"]<=count<=scope["maximumPixels"]:
                fail("actual raw capture lost one uniquely calibrated movable or fixed marker")
            centred=(sum_x/count+.5-reference["pixelOrigin"][0],sum_y/count+.5-reference["pixelOrigin"][1])
            points[name]=[math.fsum(v*p for v,p in zip(row,centred,strict=True)) for row in reference["pixelsToMetres"]]
        a=[b-c for b,c in zip(points["hinge"],points["root"],strict=True)]
        b=[c-d for c,d in zip(points["tip"],points["hinge"],strict=True)]
        if (abs(math.hypot(*a)-.30)>reference["maximumLengthMetres"]
                or abs(math.hypot(*b)-.30)>reference["maximumLengthMetres"]):
            fail("the original two observed physical links do not keep their stated measured lengths")
        angle=math.atan2(a[0]*b[1]-a[1]*b[0],math.fsum(x*y for x,y in zip(a,b,strict=True)))
        if abs(angle-.1*math.sin(math.pi*float(elapsed)))>reference["maximumAngleRadians"]:
            fail("the absolute raw captured phase does not support the independently authored angular law")
        if reopened_law is not None and abs(angle-reopened_law(elapsed))>reference["maximumAngleRadians"]:
            fail("independent APNG pixels differ from the actual portable Motion at this exact phase")
        measured.append((elapsed,angle,points))
        elapsed+=duration
    if elapsed!=2 or not any(time not in {0,Fraction(1,2),1,Fraction(3,2)} for time,_,_ in measured):
        fail("raw source must cover one complete measured cycle including independent between-quarter phases")
    lo=min(angle for _,angle,_ in measured)
    hi=max(angle for _,angle,_ in measured)
    if lo>-.075 or hi<.075:
        fail("original measured images cannot establish both physical directions of the hinge loop")
    for _,_,points in measured:
        for role in ("root","hinge"):
            if math.dist(points[role],measured[0][2][role])>reference["maximumLengthMetres"]*2:
                fail("measured root or hinge slips through the physical reference plate")
    return {"actualDecodedFrames":len(frames),"angleRangeRadians":[lo,hi],
            "actualDistinctPhases":len({time for time,_,_ in measured}),"durationSeconds":elapsed.numerator}


def observe_d23_seed(native,records,truth,budget):
    source=truth["wp04D23Source"]
    val=truth["wp04D23Independent"]
    status=native.get("executionScope")
    if (not isinstance(status,dict) or status.get("schema")!=D23_SCOPE
            or status.get("immutableFileRoles")!=sorted(SOURCE_ROLES)
            or status.get("actualSeedFileSha256")!=truth["wp04D23OriginalAuthoring"]["candidateSha256"]):
        fail("native host did not enforce the independent pre-Creator file/operation boundary")
    opens=native["receiversBefore"]
    if native["receiversAfter"]!=opens:
        fail("ordinary native seed changed while it was independently evaluated")
    for role,selected in (("motion",source),("held-out-original",val["original"])):
        actual=opens[role]
        budget.charge(work=64)
        if (any(actual.get(key)!=selected[key] for key in ("namespace","revision","signedManifestChunk","closureDigest"))
                or actual.get("authority")!="authorized-for-observation" or actual.get("materialized") is not True
                or not actual.get("requiredManifestProfiles")
                or any(row.get("profile") not in {"K06",None,"neutral"} for row in actual["requiredManifestProfiles"])):
            fail("actual signed seed or independent original materialization includes an unexpected specialist dependency")
    steps=native["steps"]
    profile=exact_pointer(steps["seed-profile"]["result"],"/records/0/payload/data/motion")
    prototype=steps["prototype"]["result"]
    geometry=val["prototype"]
    if (profile["retargeting"]["prototypes"].get(source["driver"])!=source["prototype"]
            or source["loop"] not in profile["loopObjects"].values()
            or exact_pointer(prototype,"/records/0/id")!=source["prototype"]):
        fail("actual signed prototype/loop belongs to another operational Motion role")
    def point(path):
        value=exact_pointer(prototype,path)
        if (not isinstance(value,list) or len(value) not in (2,3) or
                any(type(v) not in (float,int) or not math.isfinite(v) for v in value) or
                (len(value)==3 and abs(value[2])>val["nativePositionMetres"])):
            fail("actual retained native seed geometry lacks an independently observed point on its metric reference plane")
        return value[:2]
    root,hinge,tip=(point(geometry[k]) for k in ("root","hinge","tip"))
    if (math.dist(root,[0,0])>val["nativePositionMetres"] or math.dist(hinge,[.3,0])>val["nativePositionMetres"] or
            math.dist(tip,[.6,0])>val["nativePositionMetres"]):
        fail("actual retained native prototype is not the independent two-link planar hinge geometry")
    loop=steps["seed-loop"]["result"]
    held=steps["held-out"]["result"]
    if (exact_pointer(loop,"/records/0/id")!=source["loop"] or
            exact_pointer(loop,val["seedLoopResourcePointer"])!=source["resource"] or
            exact_pointer(held,"/records/0/id")!=val["original"]["record"] or
            exact_pointer(held,val["heldoutResourcePointer"])!=val["original"]["resource"] or
            records["seed-measured-loop"]["sha256"]!=source["captureSha256"] or
            records["held-out-measured-loop"]["sha256"]!=val["original"]["sha256"]):
        fail("native seed and independent separately captured conventional loops must use exact signed resources and raw hashes")
    if any((records[name]["namespace"],records[name]["revision"])!=(pin["namespace"],pin["revision"])
           for name,pin in (("seed-measured-loop",source),("held-out-measured-loop",val["original"]))):
        fail("a raw original loop cannot borrow a different producer package")
    original=_loop_measure(records["seed-measured-loop"],val["capturedCalibration"],budget,require_repeat=True)
    independent=_loop_measure(records["held-out-measured-loop"],val["heldoutCalibration"],budget)
    receiver=source["profileObject"]
    calls={"trace":"motion.trace","sample":"motion.sample-fields"}
    outputs={}
    for role,name in calls.items():
        envelope=steps[role]["result"]
        if (any(envelope.get(k)!=source[k] for k in ("namespace","revision")) or
                envelope.get("mechanism")!=source["operations"][name] or
                envelope.get("dependencies")!=[] or envelope.get("validatedPure") is not True):
            fail("real source-owning ordinary K06 runtime invoked an external producer or different program")
        outputs[role]=envelope["result"]
    traced,sampled=outputs["trace"],outputs["sample"]
    fields=sampled["fields"]
    if (len(fields)!=1 or fields[0].get("id")!=source["driver"]
            or sampled.get("state")!="native-sampled-fields" or sampled["source"].get("object")!=receiver
            or rational(traced["period"])!=2 or traced["units"]!="rad" or fields[0]["units"]!="rad" or
            traced["frame"]!=fields[0]["frame"] or sampled["clock"].get("duplicatePlaybackEndpoint") is not False):
        fail("two actual native K06 mechanisms must share the exact same separately authored metric scope")
    samples=fields[0]["samples"]
    if len(samples)!=17 or len(traced["points"])!=len(samples):
        fail("ordinary native sample/trace series lacks the full phase audit from endpoints through off-grid evidence")
    positions=[]
    velocities=[]
    max_a=max_d=0.
    for i,(inspected,produced) in enumerate(zip(traced["points"],samples,strict=True)):
        budget.charge(work=1024)
        time=Fraction(i,8)
        if rational(inspected["sourceTime"])!=time or rational(produced["time"])!=time:
            fail("ordinary native mechanisms changed the exact independently frozen audit phase")
        values=(inspected.get("value"),produced.get("value"),inspected.get("derivative"),produced.get("derivative"))
        if any(not isinstance(entry,list) or len(entry)!=1 or type(entry[0]) not in (float,int) or not math.isfinite(entry[0]) for entry in values):
            fail("actual owned hinge program omitted a finite angular value or analytic rate")
        a,q,da,dq=(entry[0] for entry in values)
        exact=.1*math.sin(math.pi*float(time))
        rate=.1*math.pi*math.cos(math.pi*float(time))
        max_a=max(max_a,abs(a-exact),abs(q-exact))
        max_d=max(max_d,abs(da-rate),abs(dq-rate))
        x,y=tip[0]-hinge[0],tip[1]-hinge[1]
        rotation=(x*math.cos(q)-y*math.sin(q),x*math.sin(q)+y*math.cos(q))
        positions.append([hinge[0]+rotation[0],hinge[1]+rotation[1]])
        velocities.append([-rotation[1]*dq,rotation[0]*dq])
    if max_a>val["nativeAngleRadians"] or max_d>val["nativeRateRadiansPerSecond"]:
        fail("real owned Motion mechanism disagrees with independent unrounded phase and rate observations")
    if (math.dist(positions[0],positions[-1])>val["nativePositionMetres"] or
            math.dist(velocities[0],velocities[-1])>val["nativeVelocityMetresPerSecond"]):
        fail("actual K06 cannot close its independently reconstructed suspended flap")
    adverse=steps["adverse"]["observation"]
    if (adverse.get("actualNativeDispatch") is not True or adverse.get("actualCode")!=val["adverseError"]
            or adverse.get("sourceNamespace")!=source["namespace"] or adverse.get("sourceRevision")!=source["revision"]):
        fail("actual K06 phase guard must reject a duplicate native sample, not absent scope")
    return {"seed_tip_endpoint_metres":positions[0]+positions[-1],"seed_tip_endpoint_velocity_metres_per_second":velocities[0]+velocities[-1],
            "actualSeedScope":{k:source[k] for k in ("namespace","revision","closureDigest")},
            "actualIndependentSeed":True,"actualNativeSampleCount":len(samples),"actualIndependentClosedHostFiles":sorted(SOURCE_ROLES),
            "actualSeedFileSha256":status["actualSeedFileSha256"],
            "actualSeedOriginals":[records[name]["sha256"] for name in ("seed-measured-loop","held-out-measured-loop")],
            "actualMaximumAngularError":max_a,"actualMaximumAngularRateError":max_d,
            "actualNativeInvalidPhase":adverse["actualCode"],"actualSeedOriginal":original,"actualWithheldOriginal":independent}
