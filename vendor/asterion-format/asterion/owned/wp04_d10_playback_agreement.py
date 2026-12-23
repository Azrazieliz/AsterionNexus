"""Independently compare actual conventional E04 playback over frozen regions.

Lossless exports must agree at the *same* actual presentation times. Lossy
video has independent byte error bounds. Protected and moving regions have
different temporal predicates. No decoded pixel is substituted by a hash.
The protected scope must also survive every independently decoded presentation
frame; these finite checks do not establish continuous raster visibility.
"""
from fractions import Fraction
import math

from .conformance import rational, reserved
from .contracts import OwnedFault

_DECODERS = {"apng": "independent-pillow/1", "ugoira": "independent-zip-pillow/1",
             "video": "independent-libav/1"}
_DURATION = Fraction(6)


def _fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _wire_time(value):
    time = rational(value)
    if time.denominator.bit_length() > 64 or not 0 <= time <= _DURATION:
        _fail("D10 decoded playback exceeds the bounded six-second source clock")
    return time


def _bound(value, *, limit=255):
    if (type(value) not in (int, float)
            or (type(value) is int and value.bit_length() > 53)
            or (type(value) is float and not math.isfinite(value))
            or not 0 <= value <= limit):
        _fail("D10 playback needs a frozen finite calibrated pixel-error bound")
    return Fraction(value)


def _selected_frames(records, identity, times, extent, maximum_count, budget):
    actual = records.get(identity)
    decoded = actual.get("decoded") if isinstance(actual, dict) else None
    if not isinstance(decoded, dict) or decoded.get("decoder") != _DECODERS[identity]:
        _fail("D10 playback agreement must compare the actual independent format reader", output=identity)
    frames = decoded.get("frames")
    if not isinstance(frames, list) or not 0 < len(frames) <= maximum_count:
        _fail("D10 playback reader exceeded its frozen clock grant", output=identity)
    selected, additional, clock, cursor = [], [], Fraction(0), 0
    for frame in frames:
        budget.charge(work=64)
        if not isinstance(frame, dict) or [frame.get("width"), frame.get("height")] != extent:
            _fail("D10 decoded playback changes the frozen raster canvas", output=identity)
        delay = _wire_time(frame.get("duration"))
        if delay <= 0 or ("timestamp" in frame and _wire_time(frame["timestamp"]) != clock):
            _fail("D10 independent decode cannot establish actual presentation order", output=identity)
        raster=frame.get("rgba")
        if not isinstance(raster,(bytes,bytearray)) or len(raster)!=extent[0]*extent[1]*4:
            raster=frame.get("wp04D10Regions")
            if not isinstance(raster,dict) or not raster:
                _fail("D10 presentation frame has no actual independently decoded protected pixels",output=identity)
        if cursor < len(times) and clock == times[cursor]:
            selected.append(raster)
            cursor += 1
        else:
            additional.append((clock,raster))
        clock += delay
        if clock.denominator.bit_length() > 64 or clock > _DURATION:
            _fail("D10 decoded playback exceeds the bounded six-second source clock", output=identity)
    if clock != _DURATION or cursor != len(times):
        _fail("D10 independently decoded exports do not contain the frozen common presentation phases", output=identity)
    return selected, additional


def _read_agreement(a, u, v, previous, first, width, rectangle, budget, *,
                    lossless_error="D10 actual APNG and Ugoira pixels differ at the same presentation time"):
    left, top, right, bottom = rectangle
    count = (right-left)*(bottom-top)*3
    total_lossy = max_lossy = prior = opening = 0
    for y in range(top, bottom):
        budget.charge(work=16+(right-left)*24)
        for i in range((y*width+left)*4, (y*width+right)*4, 4):
            if a[i+3] != 255 or u[i+3] != 255 or v[i+3] != 255:
                _fail("D10 enrolled playback ROI must be actual opaque decoded pixels for RGB comparison")
            for channel in range(i,i+3):
                value = a[channel]
                if value != u[channel]:
                    _fail(lossless_error)
                error = abs(value-v[channel])
                total_lossy += error
                max_lossy = max(max_lossy, error)
                if previous is not None:
                    prior += abs(value-previous[channel])
                if first is not None:
                    opening += abs(value-first[channel])
    return Fraction(total_lossy,count), max_lossy, Fraction(prior,count), Fraction(opening,count)


def _ratio(value):
    return [value.numerator, value.denominator]


def _observe_region(frames, additional, times, area, extent, budget):
    rectangle = area.get("rectangle")
    fields = {"identity", "rectangle", "scope", "maximumVideoMean", "maximumVideoPixel",
              "minimumTemporalMean", "maximumStepMean", "maximumWrapMean"}
    if (set(area) != fields or not isinstance(area["identity"],str) or not area["identity"]
            or area["scope"] not in ("moving", "protected")
            or not isinstance(rectangle,list) or len(rectangle)!=4
            or any(type(v) is not int for v in rectangle)
            or not 0 <= rectangle[0] < rectangle[2] <= extent[0]
            or not 0 <= rectangle[1] < rectangle[3] <= extent[1]):
        _fail("D10 playback agreement needs a frozen named physical pixel ROI and scope")
    mean_limit, pixel_limit, min_motion, max_step, max_wrap = map(
        _bound,(area["maximumVideoMean"],area["maximumVideoPixel"],area["minimumTemporalMean"],
                area["maximumStepMean"],area["maximumWrapMean"]))
    # The independent fixture must distinguish loss of source pixels, a large
    # incorrectly phased video region, a frozen movement, and a bad loop wrap.
    if (mean_limit >= pixel_limit or pixel_limit >= 255 or
            (area["scope"]=="protected" and (min_motion or max_step or max_wrap)) or
            (area["scope"]=="moving" and (not 0 < max_wrap < min_motion or max_step <= 0))):
        _fail("D10 playback policy cannot distinguish protected content, actual motion and wrap")
    first=frames["apng"][0]
    packed=type(first) is dict
    if packed:
        width,height=rectangle[2]-rectangle[0],rectangle[3]-rectangle[1]
        local=[0,0,width,height]
        expected=width*height*4
        def rgb(frame):
            value=frame.get(area["identity"]) if isinstance(frame,dict) else None
            if not isinstance(value,bytes) or len(value)!=expected:
                _fail("D10 bounded independently decoded region does not retain every actual ROI pixel",region=area["identity"])
            return value
    else:
        width,local=extent[0],rectangle
        def rgb(frame):
            if not isinstance(frame,(bytes,bytearray)):
                _fail("D10 aligned artifacts disagree about the frozen projection and actual raster extent")
            return frame
    first=rgb(first)
    max_motion = max_mean = max_pixel = max_prior = wrap = 0
    previous = None
    for index,raw in enumerate(zip(*(frames[name] for name in _DECODERS),strict=True)):
        a,u,v=map(rgb,raw)
        mean,pixel,step,opening=_read_agreement(a,u,v,previous,first,width,local,budget)
        if mean > mean_limit or pixel > pixel_limit:
            _fail("D10 actual video color disagrees with same-clock lossless playback",
                  region=area["identity"], time=_ratio(times[index]))
        if step > max_step:
            _fail("D10 decoded playback contains an unallowed regional phase-to-phase jump",
                  region=area["identity"], time=_ratio(times[index]))
        max_motion, max_mean = max(max_motion,opening), max(max_mean,mean)
        max_pixel, max_prior = max(max_pixel,pixel), max(max_prior,step)
        previous, wrap = a,opening
    if max_motion < min_motion:
        _fail("D10 actual decoded regional motion is only a static presentation impostor", region=area["identity"])
    if wrap > max_wrap:
        _fail("D10 independently decoded playback contradicts its bounded wrap seam", region=area["identity"])
    if area["scope"]=="protected":
        # The opening APNG bytes are the same source baseline independently
        # verified against the opening Ugoira frame above. Each additional
        # actual lossless presentation must match exactly; every additional
        # lossy presentation retains the same calibrated limits as paired
        # video. Checking their own previous frames would permit slow drift.
        for identity,rows in additional.items():
            for clock,raw in rows:
                current=rgb(raw)
                if identity=="video":
                    mean,pixel,_,_=_read_agreement(first,first,current,None,None,width,local,budget)
                    if mean>mean_limit or pixel>pixel_limit:
                        _fail("D10 actual video color disagrees with protected opening raster between paired phases",
                              region=area["identity"],time=_ratio(clock))
                    max_mean,max_pixel=max(max_mean,mean),max(max_pixel,pixel)
                else:
                    _read_agreement(first,current,first,None,None,width,local,budget,
                                    lossless_error="D10 actual lossless protected pixels changed between paired phases")
    return {"identity": area["identity"], "scope": area["scope"],
            "actualLosslessRgbaComparedPixels": (rectangle[2]-rectangle[0])*(rectangle[3]-rectangle[1])*len(times),
            "actualMaximumVideoMeanAbsoluteRgb": _ratio(max_mean),
            "actualMaximumVideoAbsoluteChannelError": max_pixel,
            "actualMaximumDeviationFromStartRgb": _ratio(max_motion),
            "actualMaximumAdjacentMeanRgb": _ratio(max_prior), "actualWrapMeanRgb": _ratio(wrap),
            **({"actualProtectedPresentationFrames":{name:len(times)+len(rows) for name,rows in additional.items()}}
               if area["scope"]=="protected" else {})}


def observe_decoded_playback(records, truth, budget):
    """Match actual timestamps and compare actual RGB bytes region by region."""
    if not isinstance(truth,dict) or set(truth) != {"extent","comparisonTimes","maximumGap","maximumFrameCount","regions"}:
        _fail("D10 requires independently frozen decoded playback agreement")
    extent, times, areas, maximum = (truth[x] for x in ("extent","comparisonTimes","regions","maximumFrameCount"))
    if (not isinstance(extent,list) or len(extent)!=2 or any(type(v) is not int or not 0 < v <= 16384 for v in extent)
            or type(maximum) is not int or not 0 < maximum <= 4096
            or not isinstance(times,list) or not 5 <= len(times) <= maximum
            or not isinstance(areas,list) or not 2 <= len(areas) <= 64
            or any(not isinstance(row,dict) or not isinstance(row.get("identity"),str) for row in areas)):
        _fail("D10 playback needs bounded nonempty clocks, canvas and independently measured regions")
    with reserved(budget,4096+len(times)*4096+len(areas)*4096+maximum*len(_DECODERS)*256):
        times = [_wire_time(t) for t in times]
        gap = _wire_time(truth["maximumGap"])
        if (not 0 < gap <= Fraction(3,2) or times[0] != 0 or not 0 < _DURATION-times[-1] <= gap
                or any(not 0 < z-a <= gap for a,z in zip(times,times[1:]))):
            _fail("D10 paired playback schedule does not span the actual six-second loop and wrap")
        identities = {row["identity"] for row in areas}
        if len(identities)!=len(areas) or not any(row.get("scope")=="moving" for row in areas) or not any(
                row.get("scope")=="protected" for row in areas):
            _fail("D10 playback needs distinct moving and protected region identities")
        timelines = {identity: _selected_frames(records,identity,times,extent,maximum,budget) for identity in _DECODERS}
        framed = {identity: rows[0] for identity,rows in timelines.items()}
        additional = {identity: rows[1] for identity,rows in timelines.items()}
        output = [_observe_region(framed,additional,times,area,extent,budget) for area in areas]
        return {"actualPairedPresentationTimes":list(map(_ratio,times)), "actualWrapInterval":_ratio(_DURATION-times[-1]),
                "actualComparedRegions":output, "empiricalAcceptance":False}
