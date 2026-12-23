"""Lossless registration of grant-resolved isolated E04 layer originals.

Only exact measured planar maps whose grid lands on observed original
texels are admitted. No novel view, unseen paint, or identity is inferred.
"""
from __future__ import annotations

from fractions import Fraction
from hashlib import sha256
from math import lcm,sqrt
import itertools
from pathlib import Path
import struct
from zlib import crc32

from .animation_view_radiometry import correct_premultiplied, fit_view_radiometry, to_linear
from .contracts import OwnedFault
from .resources import image_pixels


def _fail(message):
    raise OwnedFault("unacquired_registered_material",message)


def _point(value):
    return isinstance(value,list) and len(value)==2 and all(type(v) is int and 0<=v<2**31 for v in value)


def _digest(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


def _pin(record):
    source=record.get("source")
    digest=record.get("sha256")
    revision=source.get("revision") if isinstance(source,dict) else None
    root=record.get("root")
    if (not isinstance(revision,str) or not 0<len(revision.encode("utf-8"))<=256 or revision=="self"
            or not isinstance(root,str) or not 0<len(root.encode("utf-8"))<=256 or root=="self" or not _digest(digest)):
        _fail("Raw observations and registration calibration need independent immutable provenance")
    return {"evidenceRoot":root,"revision":revision,"mediaSha256":digest}


def _corners(rect):
    x,y,w,h=rect
    return {(x,y),(x+w-1,y),(x,y+h-1),(x+w-1,y+h-1)}


def _inside(point,rect):
    return rect[0]<=point[0]<rect[0]+rect[2] and rect[1]<=point[1]<rect[1]+rect[3]


def _landmark_pairs(row,observed,target,budget,*,inverse=False):
    if min(*observed[2:],*target[2:])<2:
        _fail("Planar registration needs an actual two-dimensional observed patch")
    anchors=row.get("landmarks")
    if not isinstance(anchors,list) or not 4<=len(anchors)<=64:
        _fail("Lossless registration needs bounded independent fit and check landmarks")
    fit=[]; checks=[]; names=set(); seen=set(); seen_target=set()
    for anchor in anchors:
        budget.charge(work=24)
        if (not isinstance(anchor,dict) or set(anchor)!={"id","capture","target","partition"}
                or not isinstance(anchor["id"],str) or not 0<len(anchor["id"].encode("utf-8"))<=256
                or anchor["id"] in names or not _point(anchor["capture"]) or not _point(anchor["target"])
                or not _inside(anchor["capture"],observed) or not _inside(anchor["target"],target)
                or tuple(anchor["capture"]) in seen or tuple(anchor["target"]) in seen_target
                or anchor["partition"] not in ("fit","check")):
            _fail("Landmarks must identify distinct exact source and target lattice positions")
        at=tuple(anchor["capture"]); expected=tuple(anchor["target"])
        (fit if anchor["partition"]=="fit" else checks).append((expected,at) if inverse else (at,expected))
        names.add(anchor["id"]); seen.add(at); seen_target.add(expected)
    # No extrapolation beyond actual witnessed chart corners. The reserved
    # corner is independently checked and not used to fit any coefficient.
    corners=_corners(target if inverse else observed)
    if len(fit)<3 or not (corners&{a for a,_ in checks}) or corners-(seen_target if inverse else seen):
        _fail("Original patch lacks full corner coverage and an independent corner check")
    return fit,checks


def _anchors(row, observed, target, budget):
    fit,checks=_landmark_pairs(row,observed,target,budget)
    a=fit[0][0]
    b=fit[1][0]
    if not any((b[0]-a[0])*(c[1]-a[1])!=(b[1]-a[1])*(c[0]-a[0]) for c,_ in fit[2:]):
        _fail("Collinear registration landmarks do not determine artwork orientation")
    found=[]
    # These are exact maps of integer decoded texels, not arbitrary 3D views,
    # fitted fractional color, or interpolation across outside support.
    for axes in ((0,1),(1,0)):
        for sign in itertools.product((-1,1),repeat=2):
            budget.charge(work=len(fit)*4)
            offset=tuple(fit[0][1][i]-sign[i]*a[axes[i]] for i in range(2))
            if all(tuple(offset[i]+sign[i]*p[axes[i]] for i in range(2))==q for p,q in fit):
                found.append((axes,sign,offset))
    if len(found)!=1:
        _fail("Original registration is inconsistent or geometrically ambiguous")
    axes,sign,offset=found[0]
    convert=lambda p:tuple(offset[i]+sign[i]*p[axes[i]] for i in range(2))
    if {convert(p) for p in _corners(observed)}!=_corners(target) or any(convert(p)!=q for p,q in checks):
        _fail("Reserved direct landmarks contradict the fitted original tile or its exact extent")
    return convert


def _affine_capture_sampler(row,observed,target,budget):
    """Fit exact integer target→capture positions, never interpolated texels."""
    fit,checks=_landmark_pairs(row,observed,target,budget,inverse=True)
    (a,image_a),(b,image_b)=fit[:2]
    bx,by=b[0]-a[0],b[1]-a[1]
    third=next(((c,m) for c,m in fit[2:] if bx*(c[1]-a[1])!=by*(c[0]-a[0])),None)
    if third is None:
        _fail("Collinear observations cannot fit an affine chart registration")
    c,image_c=third
    cx,cy=c[0]-a[0],c[1]-a[1]
    determinant=bx*cy-by*cx
    matrix=[]; offset=[]
    for i in range(2):
        u,v=image_b[i]-image_a[i],image_c[i]-image_a[i]
        m0,n0=divmod(u*cy-v*by,determinant)
        m1,n1=divmod(bx*v-cx*u,determinant)
        shift=image_a[i]-m0*a[0]-m1*a[1]
        if n0 or n1 or any(not -(2**31)<=v<2**31 for v in (m0,m1,shift)):
            _fail("Affine evidence does not land on the exact measured capture lattice")
        matrix.append([m0,m1]);offset.append(shift)
    if matrix[0][0]*matrix[1][1]==matrix[0][1]*matrix[1][0]:
        _fail("Singular affine capture mapping cannot preserve distinct texels")
    sample=lambda p:tuple(m[0]*p[0]+m[1]*p[1]+delta for m,delta in zip(matrix,offset,strict=True))
    budget.charge(work=16*(len(fit)+len(checks)))
    if any(sample(p)!=q for p,q in fit) or any(sample(p)!=q for p,q in checks):
        _fail("Affine fit contradicts a measured original or reserved registration witness")
    if any(not _inside(sample(p),observed) for p in _corners(target)):
        _fail("At least one affine patch corner would extrapolate into unseen material")
    return sample,{"matrix":matrix,"offset":offset,"captureBounds":observed,"maximumResamplingError":0}


def _projective_capture_sampler(row,observed,target,budget,*,fractional=False):
    """Fit a real, bounded perspective map but admit only measured pixels."""
    fit,checks=_landmark_pairs(row,observed,target,budget,inverse=True)
    if len(fit)<4:
        _fail("Perspective needs four independent fit anchors and a separate check")
    x0,y0=target[:2]
    # Normalize denominator to one at the top-left target anchor. That point
    # must be observed and therefore cannot be a projective pole.
    # Bounded exact arithmetic can retain both old and newly eliminated
    # row objects at once; admit them before creating the Fraction matrix.
    temporary=2*len(fit)*9*1024
    budget.charge(reserve=temporary)
    try:
        equations=[]
        for (x,y),(u,v) in fit:
            x-=x0;y-=y0
            equations.append(list(map(Fraction,(x,y,1,0,0,0,-u*x,-u*y,u))))
            equations.append(list(map(Fraction,(0,0,0,x,y,1,-v*x,-v*y,v))))
        budget.charge(work=64*len(equations))
        for k in range(8):
            pivot=next((i for i in range(k,len(equations)) if equations[i][k]),None)
            if pivot is None:
                _fail("Measured fit landmarks do not identify a unique projective map")
            equations[k],equations[pivot]=equations[pivot],equations[k]
            factor=equations[k][k]
            equations[k]=[q/factor for q in equations[k]]
            for i,eq in enumerate(equations):
                budget.charge(work=10)
                if i!=k and eq[k]:
                    equations[i]=[a-eq[k]*b for a,b in zip(eq,equations[k],strict=True)]
        if any(eq[-1] for eq in equations[8:]):
            _fail("Measured fit anchors disagree on the actual source perspective")
        a,b,u,c,d,v,f,g=(eq[-1] for eq in equations[:8])
    finally:
        budget.release(temporary)
    if not fractional and not (f or g):
        _fail("An affine capture should use the existing affine evidence contract")
    u-=a*x0+b*y0;v-=c*x0+d*y0
    e=1-f*x0-g*y0
    coeffs=(a,b,u,c,d,v,f,g,e)
    common=lcm(*(q.denominator for q in coeffs))
    out=[int(q*common) for q in coeffs]
    if any(not -(2**31)<=q<2**31 for q in out):
        _fail("Exact projective coefficients exceed their bounded playback contract")
    a,b,u,c,d,v,f,g,e=out
    if a*(d*e-v*g)-b*(c*e-v*f)+u*(c*g-d*f)==0:
        _fail("A singular perspective cannot identify distinct observed material positions")
    def sample(p):
        x,y=p
        denominator=f*x+g*y+e
        if denominator<=0:
            _fail("A projective pole would cross the measured capture's support")
        numerators=(a*x+b*y+u,c*x+d*y+v)
        if fractional:
            return tuple(Fraction(n,denominator) for n in numerators)
        (px,rx),(py,ry)=(divmod(n,denominator) for n in numerators)
        if rx or ry:
            _fail("Projective sample needs unmeasured fractional reconstruction")
        if not _inside((px,py),observed):
            _fail("Projective sample falls outside the measured original")
        return px,py
    budget.charge(work=16*(len(fit)+len(checks)))
    if any(sample(p)!=q for p,q in fit) or any(sample(p)!=q for p,q in checks):
        _fail("Measured original or held-out registration landmark contradicts the projective fit")
    return sample,{"matrix":[[a,b],[c,d]],"offset":[u,v],"denominator":[f,g,e],
                   "captureBounds":observed,"maximumResamplingError":0}


def _rect(value):
    return isinstance(value,list) and len(value)==4 and all(type(v) is int and 0<=v<2**31 for v in value) and min(value[2:])>0


def _read_capture(record,maximum_bytes,maximum_pixels,budget):
    size=record.get("bytes")
    if (record.get("mime")!="image/png" or not isinstance(record.get("path"),str)
            or type(size) is not int or not 33<=size<=maximum_bytes):
        _fail("Original registration requires a bounded grant-resolved still PNG")
    # Keep the byte and decoded allocations accounted until materialization.
    budget.charge(reserve=size*3+1)
    retained=size*3+1
    try:
        try:
            with Path(record["path"]).open("rb") as f:
                raw=f.read(size+1)
        except OSError as err:
            raise OwnedFault("unavailable_evidence","Authorized isolated original became unavailable") from err
        budget.charge(work=len(raw))
        if (len(raw)!=size or sha256(raw).hexdigest()!=record["sha256"]
                or raw[:16]!=b"\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR"):
            _fail("Authorized isolated source byte identity changed before registration")
        width,height,depth,kind=struct.unpack_from(">IIBB",raw,16)
        if depth!=8 or kind not in (2,6) or min(width,height)<=0 or width*height>maximum_pixels:
            _fail("Exact original registration requires bounded truecolor byte samples")
        # Strip no color profile or multiframe timing by assumption: the
        # certificate is explicitly for the shared native sRGB byte domain.
        # Inspect actual chunks before requesting the shared image decoder.
        start=8
        seen_end=False
        while start+12<=size:
            budget.charge(work=1)
            length,tag=struct.unpack_from(">I4s",raw,start)
            if start+12+length>size:
                _fail("Original PNG chunk length exceeds its byte identity")
            budget.charge(work=length)
            if crc32(memoryview(raw)[start+4:start+8+length])!=struct.unpack_from(">I",raw,start+8+length)[0]:
                _fail("Original PNG chunk differs from its stored CRC")
            if tag in (b"acTL",b"fcTL",b"fdAT",b"iCCP",b"cICP",b"eXIf",b"gAMA",b"cHRM",b"tRNS"):
                _fail("Color-transformed, animated or differently oriented evidence is not lossless sRGB registration")
            start+=12+length
            if tag==b"IEND":
                seen_end=length==0 and start==size
                break
        if not seen_end:
            _fail("Original isolated PNG lacks its exact still-image boundary")
        decoded_bytes=width*height*24
        budget.charge(work=width*height*12,reserve=decoded_bytes)
        retained+=decoded_bytes
        try:
            decoded=image_pixels(raw,maximum_pixels=maximum_pixels,maximum_frames=1)
        except (OSError,ValueError) as err:
            raise OwnedFault("invalid_evidence","Authorized original could not be decoded exactly") from err
        if (decoded["format"]!="PNG" or decoded["size"]!=[width,height] or decoded["orientation"]!=1
                or decoded["icc_profile"] is not None or decoded["mode"] not in ("RGB","RGBA")):
            _fail("Decoded original differs from the measured byte-lattice convention")
        return decoded["pixels"],retained
    except BaseException:
        budget.release(retained)
        raise


def enroll_lattice_backing(calibration, actual, authorized, *, maximum_bytes, maximum_pixels, maximum_samples, budget):
    native=calibration.get("native",{})
    witness=native.get("isolatedMaterialLatticeCalibration")
    schema=witness.get("schema") if isinstance(witness,dict) else None
    projective=schema=="asterion.native-isolated-material-lattice-calibration/3"
    affine=schema=="asterion.native-isolated-material-lattice-calibration/2"
    inverse=affine or projective
    fields={"schema","derivative","partition","observationKind","captureOriginal",
        "artworkSha256","backingId","region","frontRegion","originalOccluder","captureRect","sourceRect",
        "landmarks","channels","sampling"}
    if inverse:
        fields.add("maximumResamplingError")
    if (calibration.get("mime")!="application/asterion-native+json" or not isinstance(witness,dict)
            or set(witness)!=fields
            or schema not in ("asterion.native-isolated-material-lattice-calibration/1",
                "asterion.native-isolated-material-lattice-calibration/2","asterion.native-isolated-material-lattice-calibration/3")
            or witness["derivative"]!="E04"
            or inverse and (type(witness["maximumResamplingError"]) is not int or witness["maximumResamplingError"]!=0)
            or witness["partition"]!="protected-independent" or witness["observationKind"]!="direct-isolated-srgb-layer-original"
            or not _digest(witness["artworkSha256"]) or not _rect(witness["captureRect"]) or not _rect(witness["sourceRect"])
            or witness["channels"] not in (3,4) or type(witness["channels"]) is not int):
        _fail("Raw original registration lacks its exact direct-isolated-layer calibration")
    cap=witness["captureOriginal"]
    key=cap.get("evidenceRoot") if isinstance(cap,dict) else None
    if not isinstance(key,str) or key not in authorized or key not in actual:
        _fail("Raw original is outside the current authorized E04 evidence roster")
    record=actual[key]
    if (not isinstance(record,dict) or record.get("root")!=key or _pin(record)!=cap
            or cap["mediaSha256"] in (calibration["sha256"],witness["artworkSha256"])):
        _fail("Raw capture, independent registration and animated artwork must be separate exact sources")
    sx,sy,sw,sh=witness["sourceRect"]
    cx,cy,cw,ch=witness["captureRect"]
    channels=witness["channels"]
    samples=sw*sh*channels
    if samples>maximum_samples or not inverse and cw*ch!=sw*sh:
        _fail("Registered capture does not fit the complete measured sample budget")
    provenance=_pin(calibration)
    if projective:
        transform,lattice=_projective_capture_sampler(witness,witness["captureRect"],witness["sourceRect"],budget)
        provenance["sourceLattice"]=lattice
    elif affine:
        transform,lattice=_affine_capture_sampler(witness,witness["captureRect"],witness["sourceRect"],budget)
        provenance["sourceLattice"]=lattice
    else:
        transform=_anchors(witness,witness["captureRect"],witness["sourceRect"],budget)
    pixels,retained=_read_capture(record,maximum_bytes,maximum_pixels,budget)
    output=0
    try:
        if cy+ch>pixels.shape[0] or cx+cw>pixels.shape[1]:
            _fail("A registered crop extends into unobserved capture pixels")
        budget.charge(reserve=samples*40,work=samples)
        output=samples*40
        values=[None]*samples
        plane=sw*sh
        x0,y0,w,h=(sx,sy,sw,sh) if inverse else (cx,cy,cw,ch)
        for y in range(y0,y0+h):
            budget.charge(work=1+16*w if projective else 1)
            for x in range(x0,x0+w):
                first,second=transform((x,y))
                tx,ty=x,y
                px,py=first,second
                if not inverse:
                    tx,ty=first,second
                    px,py=x,y
                index=(ty-sy)*sw+(tx-sx)
                original=pixels[py,px]
                if channels==3 and int(original[3])!=255:
                    _fail("An observed transparent source cannot be turned into opaque RGB paint")
                for c in range(channels):
                    values[c*plane+index]=int(original[c])/127.5-1.
        return {**{k:witness[k] for k in ("backingId","region","frontRegion","originalOccluder","artworkSha256",
                                        "sourceRect","channels","sampling")},"samples":values,
                "independentCalibration":{**cap,"partition":"protected-independent",
                                          "registrationCalibration":provenance}}
    except BaseException:
        if output:
            budget.release(output)
        raise
    finally:
        budget.release(retained)


def calibrated_paint_pins(calibration, actual, authorized, evaluation_pins):
    """Resolve the separate conditioning, evaluation and geometric authorities."""
    witness=calibration.get("native",{}).get("inferredMaterialViewCalibration")
    version=witness.get("schema") if isinstance(witness,dict) else None
    composite=version=="asterion.native-inferred-material-view-calibration/3"
    discovered=composite or version=="asterion.native-inferred-material-view-calibration/2"
    fields={"schema","derivative","partition","observationKind","captureOriginal","heldOutOriginal",
        "artworkSha256","chartId","region","originalOccluder","captureRect","sourceRect","heldOutRect",
        "channels","maximumTapContrast","maximumHeldOutDifference","minimumCoverage"}
    fields|={"registrationOriginal","registrationRect","registrationPolicy"} if discovered else {"landmarks"}
    if composite:
        fields.add("visibilityOriginal")
    if (calibration.get("mime")!="application/asterion-native+json" or not isinstance(witness,dict)
            or set(witness)!=fields
            or version not in ("asterion.native-inferred-material-view-calibration/1",
                               "asterion.native-inferred-material-view-calibration/2",
                               "asterion.native-inferred-material-view-calibration/3") or witness["derivative"]!="E04"
            or witness["partition"]!="protected-independent" or witness["observationKind"]!="separately-observed-isolated-srgb-views"
            or not _digest(witness["artworkSha256"]) or any(not _rect(witness[k]) for k in ("captureRect","sourceRect","heldOutRect"))
            or witness["heldOutRect"][2:]!=witness["sourceRect"][2:]
            or type(witness["channels"]) is not int or witness["channels"] not in (3,4)
            or any(not isinstance(witness[k],str) or not 0<len(witness[k].encode("utf-8"))<=256
                   for k in ("chartId","region","originalOccluder")) or witness["region"]==witness["originalOccluder"]
            or any(type(witness[k]) not in (int,float) or not 0<witness[k]<=maximum
                   for k,maximum in (("maximumTapContrast",2.),("maximumHeldOutDifference",0.25),("minimumCoverage",1.)))):
        _fail("Registered inferred paint needs separate original views, bounded acceptance and actual calibration")
    permitted=set(authorized)
    def admit(name):
        pin=witness[name]
        key=pin.get("evidenceRoot") if isinstance(pin,dict) else None
        if not isinstance(key,str) or key not in permitted or key not in actual:
            _fail("One of the registered color views lacks its actual current source grant")
        record=actual[key]
        if _pin(record)!=pin:
            _fail("Registered color view differs from its calibrated original")
        if any(pin["evidenceRoot"]==p["evidenceRoot"] or pin["mediaSha256"]==p["mediaSha256"] for p in evaluation_pins):
            _fail("Solved-ray and learned evaluation originals cannot become color inputs")
        return record,pin
    capture,capture_pin=admit("captureOriginal")
    check,check_pin=admit("heldOutOriginal")
    calibration_pin=_pin(calibration)
    pins={"capture":capture_pin,"heldOut":check_pin,"calibration":calibration_pin}
    registration=None
    visibility=None
    if discovered:
        from .animation_view_registration import validate_discovery
        if not _rect(witness["registrationRect"]) or witness["registrationRect"][2:]!=witness["sourceRect"][2:]:
            _fail("The registration original must provide a directly measured target-coordinate layer crop")
        validate_discovery(witness["registrationPolicy"])
        registration,pins["registration"]=admit("registrationOriginal")
    if composite:
        if pins["registration"]["mediaSha256"]!=witness["artworkSha256"] or witness["registrationRect"]!=witness["sourceRect"]:
            _fail("Masked composite registration must use the exact original chart coordinates")
        visibility,pins["visibility"]=admit("visibilityOriginal")
        native=visibility.get("native")
        field=native.get("visibleMaterialChart") if isinstance(native,dict) else None
        schema=field.get("schema") if isinstance(field,dict) else None
        native_artwork=schema=="asterion.native-visible-material-chart/2"
        content_key="artwork" if native_artwork else "runs"
        observation="original-enrolled-editable-planar-layer-ownership" if native_artwork else "measured-opaque-visible-material-ownership"
        if (visibility.get("mime")!="application/asterion-native+json" or not isinstance(field,dict)
                or set(field)!={"schema","derivative","partition","observationKind","artworkSha256","region","sourceRect",content_key}
                or schema not in ("asterion.native-visible-material-chart/1","asterion.native-visible-material-chart/2")
                or field["derivative"]!="E04" or field["partition"]!="protected-independent" or field["observationKind"]!=observation
                or any(field[key]!=witness[key] for key in ("artworkSha256","region","sourceRect"))):
            _fail("Composite fit may only use independently witnessed visible ownership of the exact source layer")
    all_digests={witness["artworkSha256"],*(p["mediaSha256"] for p in pins.values())}
    if (len({p["evidenceRoot"] for p in pins.values()})!=len(pins)
            or len({p["mediaSha256"] for p in pins.values()})!=len(pins)
            or len(all_digests)!=len(pins)+(0 if composite else 1)):
        _fail("Calibration, color holdout, active artwork and construction captures must not alias")
    return witness,capture,check,pins,registration,visibility


def _premultiplied(byte,channels,*,linear=False):
    alpha=int(byte[3])/255.
    if channels==3 and alpha!=1.:
        return None
    if linear:
        return tuple(to_linear(int(byte[c])/255.)*alpha for c in range(3))+(alpha,)
    return tuple((int(byte[c])/127.5-1.)*alpha for c in range(3))+(alpha,)


def _filtered_paint(pixels,p,crop,channels,contrast,*,linear=False):
    # The transform was recovered from measured landmarks using rational
    # arithmetic. Zero-weight taps do not read nonexistent or unseen pixels.
    x,y=p;x0,y0=x.numerator//x.denominator,y.numerator//y.denominator
    x_fraction,y_fraction=x-x0,y-y0
    taps=[]
    linear_taps=[]
    for dx,wx in ((0,1-x_fraction),(1,x_fraction)):
        for dy,wy in ((0,1-y_fraction),(1,y_fraction)):
            weight=wx*wy
            if weight:
                if not _inside((x0+dx,y0+dy),crop):
                    return None
                texel=pixels[y0+dy,x0+dx]
                color=_premultiplied(texel,channels)
                if color is None:
                    return None
                taps.append((float(weight),color))
                if linear:
                    linear_taps.append((float(weight),_premultiplied(texel,channels,linear=True)))
    if not taps or any(max(c[i] for _,c in taps)-min(c[i] for _,c in taps)>contrast for i in range(4)):
        return None
    use=linear_taps if linear else taps
    return tuple(sum(w*c[i] for w,c in use) for i in range(4))


def _calibrate_registered_color(reference,capture,visibility,witness,transform,budget):
    policy=witness["registrationPolicy"]["radiometry"]
    rx,ry,width,height=witness["registrationRect"]
    sx,sy=witness["sourceRect"][:2]
    maximum=policy["maximumSamples"]
    columns=max(1,min(width,int(sqrt(maximum*width/height))))
    rows=max(1,min(height,maximum//columns))
    reserved=maximum*384
    budget.charge(reserve=reserved)
    try:
        combined=[]
        for j in range(rows):
            budget.charge(work=columns*128)
            y=(2*j+1)*height//(2*rows)
            for i in range(columns):
                x=(2*i+1)*width//(2*columns)
                if visibility is not None and not visibility[y*width+x]:
                    continue
                target=_premultiplied(reference[ry+y,rx+x],witness["channels"],linear=True)
                source_point=transform((sx+x,sy+y))
                if target is None or target[3]!=1. or source_point is None:
                    continue
                actual=_filtered_paint(capture,source_point,witness["captureRect"],witness["channels"],
                    witness["maximumTapContrast"],linear=True)
                if actual is None or actual[3]<1.-1.e-12:
                    continue
                source=tuple(v/actual[3] for v in actual[:3])
                if any(not 0.001<=v<=0.999 for v in (*source,*target[:3])):
                    continue
                split="check" if (i+2*j)%5==0 else "fit"
                combined.append((split,source,target[:3]))
        return fit_view_radiometry(combined,policy,budget)
    finally:
        budget.release(reserved)


def _visible_mask(evidence,pixels,rect,budget):
    """Expand only bounded observed membership, without inspecting hidden pixels."""
    field=evidence["native"]["visibleMaterialChart"]
    if field["schema"]=="asterion.native-visible-material-chart/2":
        from .animation_visibility_raster import raster_visible_ownership
        return raster_visible_ownership(field["artwork"],field["region"],rect,pixels,budget)
    x0,y0,width,height=rect
    rows=field["runs"]
    if (x0+width>pixels.shape[1] or y0+height>pixels.shape[0]
            or not isinstance(rows,list) or not 1<=len(rows)<=min(width*height,65536)):
        _fail("Visible-layer crop or actual run population lies outside its admitted original")
    amount=width*height
    budget.charge(reserve=amount+width)
    try:
        # Raster runs are exact right-open intervals in native original
        # coordinates; overlapping runs cannot inflate coverage.
        mask=bytearray(amount)
        previous_row=y0;end=x0; supported=0
        for row in rows:
            budget.charge(work=1)
            if (not isinstance(row,list) or len(row)!=3 or any(type(v) is not int for v in row)
                    or not y0<=row[0]<y0+height or not x0<=row[1]<row[2]<=x0+width
                    or row[0]<previous_row or row[0]==previous_row and row[1]<end):
                _fail("Original visibility lacks ordered exact non-overlapping measured pixel runs")
            y,start,stop=row
            budget.charge(work=stop-start)
            if any(alpha!=255 for alpha in pixels[y,start:stop,3]):
                _fail("A masked opaque ownership run contradicts original alpha")
            first=(y-y0)*width+start-x0
            mask[first:first+stop-start]=b"\x01"*(stop-start)
            supported+=stop-start
            previous_row=y;end=stop
        if not supported:
            _fail("Composite registration has no independently observed material")
        return mask,amount+width
    except BaseException:
        budget.release(amount+width)
        raise


def infer_material_paint(admission, *, maximum_bytes, maximum_pixels, maximum_samples,budget):
    witness,capture,check,pins,registration,visibility=admission
    sx,sy,sw,sh=witness["sourceRect"]; cx,cy,cw,ch=witness["captureRect"]; hx,hy,hw,hh=witness["heldOutRect"]
    channels=witness["channels"]; plane=sw*sh; count=plane*(channels+1)
    if count>maximum_samples:
        _fail("Inferred material chart exceeds its complete support and sample budget")
    pixels,retained=_read_capture(capture,maximum_bytes,maximum_pixels,budget)
    output=0
    transfer=None
    try:
        if registration is None:
            transform,lattice=_projective_capture_sampler(witness,witness["captureRect"],witness["sourceRect"],budget,fractional=True)
        else:
            from .animation_view_registration import auto_register_views
            reference,reference_bytes=_read_capture(registration,maximum_bytes,maximum_pixels,budget)
            mask=None
            occupied=0
            try:
                if visibility is not None:
                    mask,occupied=_visible_mask(visibility,reference,witness["registrationRect"],budget)
                transform,lattice=auto_register_views(reference,witness["registrationRect"],pixels,
                    witness["captureRect"],witness["sourceRect"],witness["registrationPolicy"],budget,visibility=mask)
                if "radiometry" in witness["registrationPolicy"]:
                    transfer=_calibrate_registered_color(reference,pixels,mask,witness,transform,budget)
                    lattice["appearanceTransfer"]=transfer
                if mask is not None:
                    budget.charge(work=len(mask))
                    lattice["measuredVisibleReferenceTexels"]=sum(mask)
            finally:
                del reference,mask
                budget.release(reference_bytes+occupied)
        # Reopen holdout only after correspondence selection is irrevocably
        # complete, so its colors never affect matching or fit selection.
        targets,holdout_bytes=_read_capture(check,maximum_bytes,maximum_pixels,budget)
        retained+=holdout_bytes
        if cy+ch>pixels.shape[0] or cx+cw>pixels.shape[1] or hy+hh>targets.shape[0] or hx+hw>targets.shape[1]:
            _fail("Registered color support extends outside an actually observed source")
        budget.charge(reserve=count*40)
        output=count*40
        values=[0.]* (plane*channels)
        support=[False]*plane
        matched=0;worst=0.
        per_sample=64+len(lattice.get("supportedHull",()))+(64 if transfer is not None else 0)
        for y in range(sh):
            budget.charge(work=per_sample*sw)
            for x in range(sw):
                projected=transform((sx+x,sy+y))
                if projected is None:
                    continue
                inferred=_filtered_paint(pixels,projected,witness["captureRect"],channels,
                    witness["maximumTapContrast"],linear=transfer is not None)
                if inferred is not None and transfer is not None:
                    inferred=correct_premultiplied(inferred,transfer)
                reference=_premultiplied(targets[hy+y,hx+x],channels)
                if inferred is None or reference is None or inferred[3]<=0. or reference[3]<=0.:
                    continue
                mismatch=max(abs(a-b) for a,b in zip(inferred,reference,strict=True))
                if mismatch>witness["maximumHeldOutDifference"]:
                    continue
                i=y*sw+x
                support[i]=True
                matched+=1;worst=max(worst,mismatch)
                for c in range(channels):
                    value=2.*inferred[3]-1. if c==3 else inferred[c]/inferred[3]
                    values[c*plane+i]=max(-1.,min(1.,value))
        if not matched or matched<plane*witness["minimumCoverage"]:
            _fail("Independently reopened color evidence does not support enough inferred source paint")
        # A hold-out original's colors are never inserted into output; it
        # only verifies the inferred proposal and limits where it applies.
        return {**{k:witness[k] for k in ("chartId","region","originalOccluder","artworkSha256","sourceRect","channels")},
                "values":values,"support":support,"pins":pins,"observedCoverage":matched/plane,
                "maximumHeldOutDifference":worst,"sourceTransform":{k:v for k,v in lattice.items() if k!="maximumResamplingError"}}
    except BaseException:
        if output:
            budget.release(output)
        raise
    finally:
        budget.release(retained)
