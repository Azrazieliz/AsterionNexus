"""Bounded independent D10 playback observations from every actual decode."""

from contextlib import contextmanager
from fractions import Fraction

from .conformance import rational, reserved
from .contracts import OwnedFault

MODE="d10-paired-clock-observations/1"
OUTPUTS=("apng","ugoira","video")


def _fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def d10_frame_projection(reader_requests,truth,budget):
    modes=[reader_requests[name].get("retainFrames") for name in OUTPUTS]
    if modes==[None]*len(OUTPUTS):
        return None
    if modes!=[MODE]*len(OUTPUTS):
        _fail("D10 bounded observation must use the same enrolled reader policy for all three formats")
    paint=truth.get("wp04PaintedTrack")
    agreement=truth.get("wp04DecodedPlaybackAgreement")
    if (not isinstance(paint,dict) or not isinstance(paint.get("exports"),dict)
            or set(paint["exports"])!=set(OUTPUTS) or not isinstance(agreement,dict)):
        _fail("D10 bounded decode needs frozen paint probes and independent paired playback truth")
    extent=agreement.get("extent")
    regions=agreement.get("regions")
    times=agreement.get("comparisonTimes")
    if (not isinstance(extent,list) or len(extent)!=2 or any(type(v) is not int or not 0<v<=16384 for v in extent)
            or not isinstance(regions,list) or not 2<=len(regions)<=64
            or not isinstance(times,list) or not 5<=len(times)<=4096):
        _fail("D10 bounded decode requires actual pinned canvas, phases and compared regions")
    width,height=extent
    pixels=protected_pixels=0
    by_region={}
    protected={}
    for region in regions:
        budget.charge(work=64)
        if not isinstance(region,dict):
            _fail("D10 frozen playback region is not a named rectangle")
        name,rectangle=region.get("identity"),region.get("rectangle")
        if (not isinstance(name,str) or not 0<len(name)<=4096 or name in by_region or not isinstance(rectangle,list)
                or len(rectangle)!=4 or any(type(v) is not int for v in rectangle)
                or not 0<=rectangle[0]<rectangle[2]<=width or not 0<=rectangle[1]<rectangle[3]<=height):
            _fail("D10 complete frozen playback rectangle falls outside the actual viewport")
        by_region[name]=rectangle
        area=(rectangle[2]-rectangle[0])*(rectangle[3]-rectangle[1])
        pixels+=area
        if region.get("scope")=="protected":
            protected[name]=rectangle
            protected_pixels+=area
    if not protected:
        _fail("D10 bounded decode needs the actual protected pixel scope")
    phase_set=set(map(rational,times))
    if (len(phase_set)!=len(times) or any(t.denominator.bit_length()>64 or not 0<=t<6 for t in phase_set)):
        _fail("D10 frozen bounded decode needs distinct exact comparison phases")
    by_output={}
    for name in OUTPUTS:
        bounds=reader_requests[name]
        probes=paint["exports"][name]
        maximum=bounds.get("maximumRetainedProjectionBytes")
        frame_count=bounds.get("maximumFrames")
        if (type(maximum) is not int or maximum<=0 or type(frame_count) is not int or frame_count<=0 or
                not isinstance(probes,list) or not 3<=len(probes)<=frame_count or not len(times)<=frame_count):
            _fail("D10 independently measured pixels need an explicit retained-output projection grant",output=name)
        # All compared phases retain every ROI; other presentation frames
        # retain only protected pixels, within the signed frame-count bound.
        ceiling=(len(times)*(pixels*4+len(regions)*256+1024)+len(probes)*1024
                 +(frame_count-len(times))*(protected_pixels*4+len(protected)*256+1024))
        if ceiling>maximum:
            _fail("D10 frozen compared phase pixels exceed the actual bounded allocation",output=name)
        target={}
        for probe in probes:
            budget.charge(work=64)
            if not isinstance(probe,dict):
                _fail("D10 actual freeze lacks an independent paint point")
            point,index=probe.get("point"),probe.get("frame")
            if (type(index) is not int or not 0<=index<frame_count or index in target or not isinstance(point,list)
                    or len(point)!=2 or any(type(v) is not int for v in point)
                    or not 0<=point[0]<width or not 0<=point[1]<height):
                _fail("D10 paint probe has no actual in-frame selective sample",output=name)
            target[index]=4*(point[1]*width+point[0])
        by_output[name]=target

    @contextmanager
    def open_projection(name):
        elapsed=Fraction(0)
        target=by_output[name]
        with reserved(budget,4096+512*(len(target)+len(phase_set)+len(by_region))):
            def capture(index,frame):
                nonlocal elapsed
                budget.charge(work=64)
                if [frame.get("width"),frame.get("height")]!=extent:
                    _fail("D10 actual frame changes the independently frozen viewport",output=name)
                if "timestamp" in frame:
                    clock=rational(frame["timestamp"])
                else:
                    clock=elapsed
                    delay=rational(frame.get("duration"))
                    if delay<=0 or delay.denominator.bit_length()>64:
                        _fail("D10 decoded actual lossless frame lacks a bounded presentation duration",output=name)
                    elapsed+=delay
                    if elapsed.denominator.bit_length()>64 or elapsed>6:
                        _fail("D10 lossless projection exceeds its exact retained presentation clock",output=name)
                measurement={k:v for k,v in frame.items() if k!="rgba"}
                rgba=frame.get("rgba")
                if not isinstance(rgba,bytes) or len(rgba)!=width*height*4:
                    _fail("D10 bounded observer requires the actual current independently decoded RGBA frame")
                if index in target:
                    at=target[index]
                    measurement["wp04D10PaintPixel"]={"offset":at,"rgba":list(rgba[at:at+4])}
                paired=clock in phase_set
                compared=by_region if paired else protected
                compared_pixels=pixels if paired else protected_pixels
                cropped={}
                with reserved(budget,compared_pixels*12+len(compared)*1024+65536):
                    for region,(x0,y0,x1,y1) in compared.items():
                        budget.charge(work=(x1-x0)*(y1-y0)*4+y1-y0)
                        cropped[region]=b"".join(memoryview(rgba)[(y*width+x0)*4:(y*width+x1)*4] for y in range(y0,y1))
                measurement["wp04D10Regions"]=cropped
                return measurement
            yield capture

    return lambda identity,_previous: open_projection(identity) if identity in OUTPUTS else None
