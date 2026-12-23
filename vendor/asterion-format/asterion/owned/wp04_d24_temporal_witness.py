"""Independent D24 original-video versus paired playable raster motion observation.

The protected evaluator fixture supplies small independent marker regions. Actual
centers are recovered with a bounded connected-component measurement, not the
producer's calibrated patch matcher, positions or claimed displacement.
"""
from base64 import b64decode
from binascii import Error
from fractions import Fraction
from hashlib import sha256

from .conformance import decode_video, rational, reserved
from .contracts import OwnedFault

SCHEMA="asterion.wp04-d24-independent-original-temporal-witness/1"
MEDIA={"video/quicktime","video/mp4","video/webm","video/x-ivf"}


def _fail(message):
    raise OwnedFault("incomplete_worked_fixture","D24 independently observed original motion: "+message)


def _sha(x):
    return isinstance(x,str) and len(x)==64 and all(c in "0123456789abcdef" for c in x)


def _label(x):
    return isinstance(x,str) and 0<len(x.encode("utf-8"))<=512


def _byte(x):
    return type(x) is int and 0<=x<=255


def _region(rect):
    return (isinstance(rect,list) and len(rect)==4 and all(type(v) is int for v in rect)
        and 0<=rect[0]<rect[2]<=1600 and 0<=rect[1]<rect[3]<=2400
        and 3<=rect[2]-rect[0]<=32 and 3<=rect[3]-rect[1]<=32)


def temporal_reference(truth):
    ref=(truth or {}).get("wp04OriginalTemporalAcceptance")
    if ref is None:
        return None
    required={"schema","id","capture","features"}
    if (not isinstance(ref,dict) or not required<=ref.keys()<=required|{"reappearingPaint","paintVisibilityCycles"} or ref["schema"]!=SCHEMA
            or not _label(ref["id"]) or ref["id"]=="none"):
        _fail("a distinct typed protected motion capture and bounded observed regions are required")
    capture=ref["capture"]
    if (not isinstance(capture,dict) or set(capture)!={"sha256","resource","mediaType","base64","maximumBytes"}
            or not _sha(capture["sha256"]) or not _label(capture["resource"]) or capture["mediaType"] not in MEDIA
            or type(capture["maximumBytes"]) is not int or not 33<=capture["maximumBytes"]<=16<<20
            or not isinstance(capture["base64"],str) or not 1<=len(capture["base64"])<=4*((capture["maximumBytes"]+2)//3)):
        _fail("the immutable unexported original video bytes and admission are required")
    rows=ref["features"]
    if not isinstance(rows,list) or not 2<=len(rows)<=16:
        _fail("bounded positive sample coverage of both ordinary Motion clips is required")
    seen=set()
    roles={}
    native_pairs=set()
    for row in rows:
        if (not isinstance(row,dict) or set(row)!={"role","nativeRole","fromFrame","toFrame","originalRegions","outputRegions",
                "marker","maximumChannelError","minimumAlpha","minimumPixels","maximumPixels","maximumDisplacementError"}
                or row["role"] not in ("hair","ribbon") or not _label(row["nativeRole"])
                or any(type(row[k]) is not int for k in ("fromFrame","toFrame","minimumPixels","maximumPixels","maximumDisplacementError"))
                or not 0<=row["fromFrame"]<row["toFrame"]<120 or not 1<=row["minimumPixels"]<=row["maximumPixels"]<=256
                or not 1<=row["maximumDisplacementError"]<=4 or not _byte(row["minimumAlpha"]) or row["minimumAlpha"]<128
                or not _byte(row["maximumChannelError"]) or row["maximumChannelError"]>12
                or not isinstance(row["marker"],list) or len(row["marker"])!=3 or not all(map(_byte,row["marker"]))):
            _fail("frozen marker bounds and exact endpoint frame indices are required")
        if any(not isinstance(row[k],list) or len(row[k])!=2 or not all(map(_region,row[k]))
               for k in ("originalRegions","outputRegions")):
            _fail("each actual observed endpoint needs a distinct bounded sampling neighborhood")
        key=(row["role"],row["fromFrame"],row["toFrame"])
        if key in seen:
            _fail("one signed marker transition is not repeated evidence")
        native=(row["nativeRole"],row["fromFrame"],row["toFrame"])
        if native in native_pairs or row["role"] in roles and roles[row["role"]]!=row["nativeRole"]:
            _fail("one calibrated native role cannot stand in for another real clip marker")
        seen.add(key)
        native_pairs.add(native)
        roles[row["role"]]=row["nativeRole"]
    if set(roles)!={"hair","ribbon"} or len(set(roles.values()))!=2:
        _fail("both simultaneously active Motion clips need independent original pigment markers")
    if "reappearingPaint" in ref:
        paint=ref["reappearingPaint"]
        if not isinstance(paint,list) or not 1<=len(paint)<=64:
            _fail("independent original reappearance must nominate a bounded nonempty set of actual sampled pixels")
        seen_ids=set();last=None
        for probe in paint:
            if (not isinstance(probe,dict) or set(probe)!={"id","region","originalOccluder","hiddenFrame","frame","pixelIndex",
                    "originalPixel","minimumOriginalColorChange","maximumVisibleRgbaError"}
                    or any(not _label(probe[k]) or len(probe[k].encode("utf-8"))>256 for k in ("id","region","originalOccluder"))
                    or probe["id"] in seen_ids or probe["region"]==probe["originalOccluder"]
                    or any(type(probe[k]) is not int for k in ("hiddenFrame","frame","pixelIndex","minimumOriginalColorChange","maximumVisibleRgbaError"))
                    or not 0<=probe["hiddenFrame"]<probe["frame"]<120 or not 0<=probe["pixelIndex"]<1600*2400
                    or not 0<=probe["maximumVisibleRgbaError"]<=32
                    or not probe["maximumVisibleRgbaError"]<probe["minimumOriginalColorChange"]<=255
                    or not isinstance(probe["originalPixel"],list) or len(probe["originalPixel"])!=2
                    or any(type(x) is not int for x in probe["originalPixel"])
                    or not 0<=probe["originalPixel"][0]<1600 or not 0<=probe["originalPixel"][1]<2400):
                _fail("exact independently frozen registered original and visible output pixels are required")
            address=(probe["frame"],probe["pixelIndex"])
            if last is not None and address<=last:
                _fail("independent reappearance checks need distinct ordered actual addresses")
            seen_ids.add(probe["id"]);last=address
    _visibility_cycles(ref)
    return ref


def _original_index(point):
    if (not isinstance(point,list) or len(point)!=2 or any(type(v) is not int for v in point)
            or not 0<=point[0]<1600 or not 0<=point[1]<2400):
        _fail("controlled visibility cycle needs a bounded independently chosen original pixel")
    return point[1]*1600+point[0]


def _visibility_cycles(reference):
    rows=reference.get("paintVisibilityCycles",())
    if not rows and "paintVisibilityCycles" not in reference:
        return ()
    known={row["id"]:row for row in reference.get("reappearingPaint",())}
    fields={"reappearanceId","openingFrame","openingOriginalPixel","openingOutputPixelIndex","knownPlatePixelIndex",
            "hiddenOutputPixelIndex","occluderOriginalPixel","occluderOutputPixelIndex","controlOriginalPixel",
            "controlOutputPixelIndex","maximumReturnRgbaDrift","maximumOccluderRgbaError","maximumControlRgbaError"}
    if not isinstance(rows,list) or not 2<=len(rows)<=64 or not known:
        _fail("nominate multiple controlled paint visibility cycles joined to actual native reappearances")
    originals=set();outputs=set();controls=set();regions=set();ids=set()
    for row in rows:
        if (not isinstance(row,dict) or set(row)!=fields or not _label(row["reappearanceId"])
                or row["reappearanceId"] not in known or row["reappearanceId"] in ids):
            _fail("each controlled visibility cycle must select one unique enrolled native material reappearance")
        probe=known[row["reappearanceId"]]
        u,v,w=row["openingFrame"],probe["hiddenFrame"],probe["frame"]
        if type(u) is not int or not 0<=u<v<w<120:
            _fail("known opening paint must precede its real disappearance and measured return")
        for key in ("openingOutputPixelIndex","hiddenOutputPixelIndex","controlOutputPixelIndex",
                    "knownPlatePixelIndex","occluderOutputPixelIndex"):
            if type(row[key]) is not int or not 0<=row[key]<1600*2400:
                _fail("bounded actual output/plate pixel is required for a controlled visibility cycle")
        for key in ("maximumReturnRgbaDrift","maximumOccluderRgbaError","maximumControlRgbaError"):
            if (type(row[key]) is not int or not 0<=row[key]<=32 or
                    2*row[key]>=probe["minimumOriginalColorChange"]):
                _fail("independent control tolerances must distinguish stable pigment from actual loss")
        original_control=_original_index(row["controlOriginalPixel"])
        output_control=row["controlOutputPixelIndex"]
        if output_control==row["knownPlatePixelIndex"]:
            _fail("the known opening pigment cannot substitute the protected control")
        source_samples=((u,_original_index(row["openingOriginalPixel"])),
            (v,_original_index(probe["originalPixel"])),(w,_original_index(probe["originalPixel"])),
            (v,_original_index(row["occluderOriginalPixel"])),*((t,original_control) for t in (u,v,w)))
        output_samples=((u,row["openingOutputPixelIndex"]),(v,row["hiddenOutputPixelIndex"]),
            (w,probe["pixelIndex"]),(v,row["occluderOutputPixelIndex"]),*((t,output_control) for t in (u,v,w)))
        if (len(set(source_samples))!=len(source_samples) or len(set(output_samples))!=len(output_samples)
                or originals.intersection(source_samples) or outputs.intersection(output_samples) or output_control in controls):
            _fail("opening, real occluder, return and unaffected controls need distinct observed sample addresses")
        originals.update(source_samples);outputs.update(output_samples);controls.add(output_control)
        regions.add(probe["region"]);ids.add(row["reappearanceId"])
    if len(regions)<2:
        _fail("one material role cannot substitute both independently affected source regions")
    return tuple((row,known[row["reappearanceId"]]) for row in rows)


def validate_visibility_cycle_mask(reference,mask):
    """Check actual independently decoded edit authority, not a producer mask."""
    for row,probe in _visibility_cycles(reference):
        allowed=(row["openingOutputPixelIndex"],row["hiddenOutputPixelIndex"],
                 row["occluderOutputPixelIndex"],probe["pixelIndex"])
        if (len(mask)!=1600*2400 or mask[row["controlOutputPixelIndex"]]
                or any(not mask[pixel] for pixel in allowed)):
            _fail("controlled reveal and occluder must be in the actual motion domain; untouched control must be protected")


def projector(reference,original,budget):
    """Project only the small independently nominated actual raster domains."""
    index={}
    for ordinal,row in enumerate(reference["features"]):
        for endpoint,key in enumerate(("fromFrame","toFrame")):
            regions=row["originalRegions"] if original else row["outputRegions"]
            index.setdefault(row[key],[]).append((ordinal,endpoint,regions[endpoint],row))
    def capture(frame_number,frame):
        if (frame["width"],frame["height"])!=(1600,2400):
            _fail("actual original and both exported motion rasters need the fixed D24 flat canvas")
        rgba=memoryview(frame["rgba"])
        if len(rgba)!=1600*2400*4:
            _fail("actual independent decoder omitted the observed RGBA raster")
        result={}
        for ordinal,endpoint,rect,row in index.get(frame_number,()):
            x0,y0,x1,y1=rect
            with reserved(budget,(x1-x0)*(y1-y0)*256):
                budget.charge(work=(x1-x0)*(y1-y0)*32)
                occupied=set()
                for y in range(y0,y1):
                    for x in range(x0,x1):
                        i=(y*1600+x)*4
                        if (rgba[i+3]>=row["minimumAlpha"] and all(
                                abs(rgba[i+k]-row["marker"][k])<=row["maximumChannelError"] for k in range(3))):
                            if x in (x0,x1-1) or y in (y0,y1-1):
                                _fail("an actual marker is cropped by its independently selected search region")
                            occupied.add((x,y))
                count=len(occupied)
                if not row["minimumPixels"]<=count<=row["maximumPixels"]:
                    _fail("the actual raster marker is missing or exceeds its calibrated isolated size")
                cx=sum(x for x,_ in occupied);cy=sum(y for _,y in occupied)
                frontier=[occupied.pop()]
                while frontier:
                    x,y=frontier.pop();budget.charge(work=4)
                    for neighbor in ((x-1,y),(x+1,y),(x,y-1),(x,y+1)):
                        if neighbor in occupied:
                            occupied.remove(neighbor);frontier.append(neighbor)
                if occupied:
                    _fail("multiple distinct pigment marks cannot substitute one visible endpoint")
                result[f"{ordinal}/{endpoint}"]=[cx,cy,count]
        return result
    return capture


def paint_projector(reference,original,budget):
    """Copy only actual selected conventional RGBA bytes, not producer pigment."""
    index={}
    for ordinal,row in enumerate(reference.get("reappearingPaint",())):
        if original:
            source=row["originalPixel"][1]*1600+row["originalPixel"][0]
            index.setdefault(row["hiddenFrame"],[]).append((f"{ordinal}/before",source))
            index.setdefault(row["frame"],[]).append((f"{ordinal}/visible",source))
        else:
            index.setdefault(row["frame"],[]).append((f"{ordinal}/visible",row["pixelIndex"]))
    for ordinal,(row,probe) in enumerate(_visibility_cycles(reference)):
        def add(t,key,p):
            index.setdefault(t,[]).append((f"cycle/{ordinal}/{key}",p))
        start,hidden,visible=row["openingFrame"],probe["hiddenFrame"],probe["frame"]
        if original:
            add(start,"opening",_original_index(row["openingOriginalPixel"]))
            add(hidden,"hidden",_original_index(probe["originalPixel"]))
            add(visible,"return",_original_index(probe["originalPixel"]))
            add(hidden,"occluder",_original_index(row["occluderOriginalPixel"]))
            control=_original_index(row["controlOriginalPixel"])
        else:
            add(start,"opening",row["openingOutputPixelIndex"])
            add(hidden,"hidden",row["hiddenOutputPixelIndex"])
            add(visible,"return",probe["pixelIndex"])
            add(hidden,"occluder",row["occluderOutputPixelIndex"])
            control=row["controlOutputPixelIndex"]
        for k,t in enumerate((start,hidden,visible)):
            add(t,f"control/{k}",control)
    def actual(frame_number,frame):
        nominated=index.get(frame_number,())
        if not nominated:
            return {}
        rgba=memoryview(frame["rgba"])
        if (frame["width"],frame["height"])!=(1600,2400) or len(rgba)!=1600*2400*4:
            _fail("reappearance checks need the actual full independent output raster at every nominated pixel")
        budget.charge(work=len(nominated)*12)
        return {key:list(rgba[4*pixel:4*pixel+4]) for key,pixel in nominated}
    return actual


def compare_reappearing_paint(reference,original,apng,ugoira,budget):
    def sample(frames,i,key):
        raw=frames[i].get("wp04ReappearingPaintRgba",{}).get(key)
        if not isinstance(raw,list) or len(raw)!=4 or not all(map(_byte,raw)):
            _fail("actual independently reopened reappearance pixel is missing")
        return raw
    result=[]
    for ordinal,row in enumerate(reference.get("reappearingPaint",())):
        budget.charge(work=48)
        frame=row["frame"]
        before=sample(original,row["hiddenFrame"],f"{ordinal}/before")
        visible=sample(original,frame,f"{ordinal}/visible")
        a,z=(sample(frames,frame,f"{ordinal}/visible") for frames in (apng,ugoira))
        contrast=max(abs(i-j) for i,j in zip(before[:3],visible[:3],strict=True))
        actual_error=max(abs(i-j) for i,j in zip(a,visible,strict=True))
        if (before[3]!=255 or visible[3]!=255 or a[3]!=255 or z[3]!=255
                or contrast<row["minimumOriginalColorChange"] or a!=z or actual_error>row["maximumVisibleRgbaError"]):
            _fail("both independently decoded exports must reproduce the actually visible original pigment, not the occluder")
        result.append({"id":row["id"],"frame":frame,"pixelIndex":row["pixelIndex"],"independentOriginalVisibleRgba":visible,
            "independentActualPlaybackRgba":a,"observedMaximumRgbaError":actual_error,
            "unseenMaterialRecovered":False,"canonicalAuthorityCreated":False})
    return result


def compare_visibility_cycles(reference,original,apng,ugoira,plate,budget):
    cycles=_visibility_cycles(reference)
    if not cycles:
        return []
    if (not isinstance(plate,dict) or (plate["width"],plate["height"])!=(1600,2400) or
            len(plate["rgba"])!=1600*2400*4):
        _fail("known opening paint must reopen from the actual accepted independent PNG")
    def sample(frames,frame,key):
        row=frames[frame].get("wp04ReappearingPaintRgba",{}).get(key)
        if not isinstance(row,list) or len(row)!=4 or not all(map(_byte,row)) or row[3]!=255:
            _fail("controlled visibility cycle did not independently observe opaque physical paint")
        return row
    distance=lambda a,b:max(abs(x-y) for x,y in zip(a,b,strict=True))
    observations=[]
    rgba=memoryview(plate["rgba"])
    for ordinal,(row,probe) in enumerate(cycles):
        budget.charge(work=384)
        opening,hidden,visible=row["openingFrame"],probe["hiddenFrame"],probe["frame"]
        sites=((opening,"opening"),(hidden,"hidden"),(visible,"return"),(hidden,"occluder"),
               *((t,f"control/{i}") for i,t in enumerate((opening,hidden,visible))))
        if any(len(frames)<=visible for frames in (original,apng,ugoira)):
            _fail("controlled visibility cycle fell outside the complete actual independent frame schedule")
        def capture(frames):
            return {k:sample(frames,t,f"cycle/{ordinal}/{k}") for t,k in sites}
        expected,a,z=(capture(frames) for frames in (original,apng,ugoira))
        known_at=4*row["knownPlatePixelIndex"]
        known=list(rgba[known_at:known_at+4])
        control_at=4*row["controlOutputPixelIndex"]
        protected=list(rgba[control_at:control_at+4])
        contrast=probe["minimumOriginalColorChange"]
        if (known[3]!=255 or protected[3]!=255 or
                max(distance(known,expected[k]) for k in ("opening","return"))>row["maximumReturnRgbaDrift"]
                or distance(expected["opening"],expected["return"])>row["maximumReturnRgbaDrift"]
                or min(distance(expected["hidden"],expected[k]) for k in ("opening","return"))<contrast
                or distance(expected["hidden"],expected["occluder"])>row["maximumOccluderRgbaError"]):
            _fail("original must really lose previously known paint to the independently observed occluder and recover it")
        if a!=z:
            _fail("actual APNG and Ugoira disagree during loss, return or protected control")
        if (distance(a["opening"],expected["opening"])>probe["maximumVisibleRgbaError"]
                or distance(a["return"],expected["return"])>probe["maximumVisibleRgbaError"]
                or distance(a["hidden"],expected["hidden"])>row["maximumOccluderRgbaError"]
                or distance(a["occluder"],expected["occluder"])>row["maximumOccluderRgbaError"]
                or distance(a["hidden"],a["occluder"])>2*row["maximumOccluderRgbaError"]
                or min(distance(a["hidden"],a[k]) for k in ("opening","return"))
                   < contrast-probe["maximumVisibleRgbaError"]-row["maximumOccluderRgbaError"]):
            _fail("actual decoded output did not reproduce both visibility loss and return")
        controls=tuple(f"control/{k}" for k in range(3))
        if (any(a[k]!=protected or distance(expected[k],protected)>row["maximumControlRgbaError"] for k in controls)
                or max(distance(expected[k],expected[controls[0]]) for k in controls)>row["maximumControlRgbaError"]):
            _fail("actual protected paint must remain byte-stable and agree with independent raw original controls")
        observations.append({"id":probe["id"],"region":probe["region"],"openingFrame":opening,
            "hiddenFrame":hidden,"returnFrame":visible,"actualProtectedControlRgba":protected,
            "actualOpeningRgba":a["opening"],"actualOccluderRgba":a["hidden"],"actualReturnedRgba":a["return"],
            "unseenMaterialRecovered":False,"canonicalAuthorityCreated":False})
    return observations


def observe_temporal_reference(reference,apng,ugoira,budget,*,plate=None):
    capture=reference["capture"]
    inspect=projector(reference,True,budget)
    paint=paint_projector(reference,True,budget)
    with reserved(budget,capture["maximumBytes"]*3+65536):
        try:
            raw=b64decode(capture["base64"],validate=True)
        except (Error,ValueError) as error:
            raise OwnedFault("incomplete_worked_fixture","D24 held-out original video has malformed octets") from error
        budget.charge(work=len(raw)*3)
        if not 1<=len(raw)<=capture["maximumBytes"] or sha256(raw).hexdigest()!=capture["sha256"]:
            _fail("actual independent original capture bytes differ from their protected pin")
        def retained(i,frame):
            return {**{k:v for k,v in frame.items() if k!="rgba"},"wp04TemporalMarks":inspect(i,frame),
                "wp04ReappearingPaintRgba":paint(i,frame)}
        with decode_video(raw,budget,maximum_frames=120,maximum_pixels=120*1600*2400,projector=retained) as original:
            if len(original)!=120 or any(rational(f["timestamp"])!=Fraction(i,20) or rational(f["duration"])!=Fraction(1,20)
                                        for i,f in enumerate(original)):
                _fail("the independent reader did not establish the original six-second 20 fps packet clock")
            evidence=[]
            def center(frames,frame,id):
                row=frames[frame].get("wp04TemporalMarks",{}).get(id)
                if not isinstance(row,list) or len(row)!=3 or any(type(v) is not int for v in row) or row[2]<=0:
                    _fail("an actual independently measured centroid is missing")
                return Fraction(row[0],row[2]),Fraction(row[1],row[2])
            for slot,row in enumerate(reference["features"]):
                budget.charge(work=512)
                def displacement(frames):
                    first=center(frames,row["fromFrame"],f"{slot}/0")
                    last=center(frames,row["toFrame"],f"{slot}/1")
                    return tuple(z-a for a,z in zip(first,last,strict=True))
                expected=displacement(original)
                a,z=map(displacement,(apng,ugoira))
                maximum=row["maximumDisplacementError"]**2
                distance=lambda x:sum(t*t for t in x)
                if (a!=z or distance(expected)<=maximum or sum(i*j for i,j in zip(a,expected,strict=True))<=0
                        or distance(i-j for i,j in zip(a,expected,strict=True))>maximum):
                    _fail("decoded Motion has no matching independent displacement or direction in both actual formats")
                evidence.append({"role":row["role"],"fromFrame":row["fromFrame"],"toFrame":row["toFrame"],
                    "originalDisplacement":[[v.numerator,v.denominator] for v in expected],
                    "bothPlaybackDisplacements":[[v.numerator,v.denominator] for v in a]})
            reappearance=compare_reappearing_paint(reference,original,apng,ugoira,budget)
            visibility=compare_visibility_cycles(reference,original,apng,ugoira,plate,budget)
    return {"witnessId":reference["id"],"captureSha256":capture["sha256"],"independentTransitions":evidence,
        "independentlyObservedReappearingPaint":reappearance,
        **({"independentlyObservedVisibilityCycles":visibility} if visibility else {})}
