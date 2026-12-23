"""Independent D24 registered-paint observations from actual exported frames."""
from __future__ import annotations

import base64
import binascii
from hashlib import sha256
import math

from .conformance import decode_images, png_schedule, reserved
from .contracts import OwnedFault
from .native_experiments import exact_pointer


def _fail(detail, **what):
    raise OwnedFault("incomplete_worked_fixture",detail,**what)


def _digest(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


def _point(value):
    return isinstance(value,list) and len(value)==2 and all(type(v) is int and v>=0 for v in value)


def d24_registered_paint_reference(truth):
    """Validate the sealed evaluator-only registered-paint trial extension."""
    value=(truth or {}).get("wp04RegisteredPaintAcceptance")
    if value is None:
        return None
    if (not isinstance(value,dict) or set(value)!={"schema","heldOutOriginal","probes"}
            or value["schema"]!="asterion.wp04-d24-registered-paint-acceptance/1"
            or not isinstance(value["probes"],list) or not 4<=len(value["probes"])<=128):
        _fail("D24 needs a bounded separately frozen registered-paint reference")
    image=value["heldOutOriginal"]
    if (not isinstance(image,dict) or set(image)!={"sha256","pngBase64","maximumBytes","maximumPixels"}
            or not _digest(image["sha256"]) or type(image["maximumBytes"]) is not int
            or not 33<=image["maximumBytes"]<=4<<20 or type(image["maximumPixels"]) is not int
            or not 1<=image["maximumPixels"]<=1_048_576 or not isinstance(image["pngBase64"],str)
            or not 1<=len(image["pngBase64"])<=4*((image["maximumBytes"]+2)//3)):
        _fail("D24 requires the actual pinned bounded original held out from paint production")
    keys=set()
    accepted=0
    modes=set()
    accepted_clocks=set()
    for row in value["probes"]:
        if (not isinstance(row,dict) or set(row)!={"frame","point","disposition","referencePoint","maximumByteDifference","contributors"}
                or row["disposition"] not in ("registered","unsupported","protected")
                or type(row["frame"]) is not int or not 0<=row["frame"]<120 or not _point(row["point"])
                or not isinstance(row["contributors"],list) or len(row["contributors"])>8
                or any(not isinstance(v,str) or not 0<len(v.encode("utf-8"))<=256 for v in row["contributors"])
                or len(set(row["contributors"]))!=len(row["contributors"])
                or type(row["maximumByteDifference"]) is not int or not 0<=row["maximumByteDifference"]<=24):
            _fail("D24 registered-paint probe lacks typed independent color or provenance bounds")
        mode=row["disposition"]
        key=(row["frame"],*row["point"])
        if key in keys:
            _fail("D24 paint probes must identify distinct retained output rays")
        if mode=="registered":
            if not _point(row["referencePoint"]) or not row["contributors"] or row["frame"]==0:
                _fail("Qualified paint needs an independently located original target color and actual contributing views")
            accepted+=1
            accepted_clocks.add(row["frame"])
        elif row["referencePoint"] is not None or row["maximumByteDifference"]!=0 or row["contributors"]:
            _fail("A protected or unsupported ray cannot claim an accepted view")
        keys.add(key)
        modes.add(mode)
    if accepted<2 or len(accepted_clocks)<2 or modes!={"registered","unsupported","protected"}:
        _fail("D24 paint acceptance requires independent accepted, unsupported and protected probes")
    return value


def _read_point(frame,p,budget):
    w,h=frame["width"],frame["height"]
    if not _point(p) or p[0]>=w or p[1]>=h:
        _fail("D24 paint probe leaves its independently decoded source or output")
    i=p[1]*w+p[0]
    budget.charge(work=4)
    if "rgba" in frame:
        if len(frame["rgba"])!=w*h*4:
            _fail("D24 paint probe has an incomplete independently decoded raster")
        return i,tuple(frame["rgba"][i*4:i*4+4])
    rgba=frame.get("wp04SampledRgba",{}).get(str(i))
    if not isinstance(rgba,list) or len(rgba)!=4 or any(type(v) is not int or not 0<=v<=255 for v in rgba):
        _fail("D24 projected readback is missing the actual retained paint sample")
    return i,tuple(rgba)


def _retained_paint(native_state,pointer,frames,requested,budget):
    windows=exact_pointer(native_state["steps"]["animate"]["result"],pointer)
    if not isinstance(windows,list) or not 1<=len(windows)<=len(frames):
        _fail("D24 registered paint requires actual native continuation windows")
    observed={}
    end=0
    for window in windows:
        budget.charge(work=1)
        if not isinstance(window,dict) or window.get("firstFrame")!=end:
            _fail("D24 registered-paint provenance is not the committed nonoverlapping sequence")
        count=window.get("frameCount")
        entries=window.get("artworkFrameProvenance")
        if type(count) is not int or not 0<count<=len(frames)-end or not isinstance(entries,list) or len(entries)!=count:
            _fail("D24 registered-paint window is unverified at its actual retained extent")
        for absolute,row in enumerate(entries,end):
            budget.charge(work=1)
            if absolute not in requested:
                continue
            if (not isinstance(row,dict) or row.get("frame")!=absolute
                    or row.get("schema")!="asterion.native-artwork-frame-provenance/1"
                    or row.get("completionIsCanonicalObservation") is not False
                    or not isinstance(row.get("registeredPaintProbes"),list) or not 1<=len(row["registeredPaintProbes"])<=128):
                _fail("D24 lacks bounded retained per-pixel registered paint witnesses",frame=absolute)
            seen=set()
            for probe in row["registeredPaintProbes"]:
                budget.charge(work=1)
                pixel=probe.get("pixelIndex") if isinstance(probe,dict) else None
                if type(pixel) is not int or not 0<=pixel<frames[absolute]["width"]*frames[absolute]["height"] or pixel in seen:
                    _fail("D24 retained paint pixels are not unique native raster addresses")
                seen.add(pixel)
                if pixel in requested[absolute]:
                    observed[absolute,pixel]=probe
        end+=count
    if end!=len(frames) or len(observed)!=sum(map(len,requested.values())):
        _fail("D24 retained exact probe addresses do not cover the frozen observations")
    return observed


def _native_rgba(probe):
    values=probe.get("values")
    if (not isinstance(values,list) or len(values) not in (3,4)
            or any(type(v) not in (int,float) or not math.isfinite(v) or not -1.<=v<=1. for v in values)):
        _fail("D24 retained paint witness does not contain actual native channel values")
    rgba=tuple(round((v+1.)*127.5) for v in values)
    return rgba if len(rgba)==4 else rgba+(255,)


def observe_d24_registered_paint(native_state,apng,ugoira,plate,mask,pointer,reference,budget,*,source_sha256):
    if reference is None:
        return None
    if len(apng)!=120 or len(ugoira)!=120 or len(mask)!=plate["width"]*plate["height"] or not _digest(source_sha256):
        _fail("D24 registered-paint evaluation requires both full actual lossless timelines and their exact source")
    photo=reference["heldOutOriginal"]
    if photo["sha256"]==source_sha256:
        _fail("D24 independent paint target is an alias of the animated original")
    requested={}
    for row in reference["probes"]:
        i,_=_read_point(plate,row["point"],budget)
        requested.setdefault(row["frame"],set()).add(i)
    retained=_retained_paint(native_state,pointer,apng,requested,budget)
    text=photo["pngBase64"]
    observed=[]
    with reserved(budget,len(text)*2+65536):
        budget.charge(work=len(text))
        try:
            raw=base64.b64decode(text,validate=True)
        except (ValueError,binascii.Error) as err:
            raise OwnedFault("incomplete_worked_fixture","Invalid encoding of the independently pinned paint original") from err
        if not 33<=len(raw)<=photo["maximumBytes"] or sha256(raw).hexdigest()!=photo["sha256"]:
            _fail("D24 external reference bytes differ from their independently enrolled original")
        envelope=png_schedule(raw,budget)
        if envelope["frames"] or envelope["plays"] is not None:
            _fail("D24 inferred-paint original is not an independent still image")
        with decode_images(raw,budget,maximum_frames=1,maximum_pixels=photo["maximumPixels"]) as originals:
            for row in reference["probes"]:
                k=row["frame"]
                point=row["point"]
                pixel,original=_read_point(plate,point,budget)
                _,actual=_read_point(apng[k],point,budget)
                if _read_point(ugoira[k],point,budget)[1]!=actual:
                    _fail("D24 selected paint differs between actual independent conventional decoders",frame=k,pixel=pixel)
                witness=retained[k,pixel]
                if (witness.get("isOriginalObservation") is not False or _native_rgba(witness)!=actual
                        or not isinstance(witness.get("materials"),list) or len(witness["materials"])>1024
                        or not isinstance(witness.get("evidenceSha256"),list) or len(witness["evidenceSha256"])>4096
                        or any(not _digest(d) for d in witness["evidenceSha256"])
                        or len(set(witness["evidenceSha256"]))!=len(witness["evidenceSha256"])):
                    _fail("D24 native paint provenance differs from committed actual output or overclaims original evidence",frame=k,pixel=pixel)
                views=set()
                for material in witness["materials"]:
                    budget.charge(work=1)
                    if (not isinstance(material,dict) or material.get("isOriginalObservation") is not False
                            or not isinstance(material.get("contributingViews"),list) or not 1<=len(material["contributingViews"])<=8
                            or any(not isinstance(v,str) or not v for v in material["contributingViews"])):
                        _fail("D24 did not preserve the actual inferred atlas membership",frame=k,pixel=pixel)
                    views.update(material["contributingViews"])
                mode=row["disposition"]
                if mode=="registered":
                    if (not mask[pixel] or witness.get("protectedOriginal") is not False or witness.get("inferred") is not True
                            or views!=set(row["contributors"]) or not witness["evidenceSha256"]
                            or photo["sha256"] in witness["evidenceSha256"] or actual==original):
                        _fail("D24 actual generated paint does not use exclusively the expected independently held views",frame=k,pixel=pixel)
                    _,target=_read_point(originals[0],row["referencePoint"],budget)
                    error=max(abs(v-u) for v,u in zip(actual,target,strict=True))
                    if not target[3] or not actual[3] or error>row["maximumByteDifference"]:
                        _fail("D24 actual composited inferred paint does not match the independent original color",frame=k,pixel=pixel)
                else:
                    error=None
                    if views or witness["evidenceSha256"]:
                        _fail("D24 unsupported or protected pixel nevertheless used inferred registered-view paint",frame=k,pixel=pixel)
                    if mode=="protected":
                        if mask[pixel] or witness.get("protectedOriginal") is not True or witness.get("inferred") is not False or actual!=original:
                            _fail("D24 a protected pixel changed during ordinary inferred paint production",frame=k,pixel=pixel)
                    elif not mask[pixel] or witness.get("protectedOriginal") is not False:
                        _fail("D24 negative paint probe does not exercise an editable unsupported ray",frame=k,pixel=pixel)
                observed.append({"frame":k,"pixel":pixel,"status":mode,"observedRgba":list(actual),
                                 "maximumIndependentByteDifference":error,"actualViews":sorted(views)})
    return {"schema":"asterion.wp04-d24-observed-registered-paint/1","originalSha256":source_sha256,
            "independentOriginalSha256":photo["sha256"],"observed":observed,"provenanceIsCanonical":False}
