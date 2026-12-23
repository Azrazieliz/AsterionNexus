"""Future D10 scope: actual authored spatial loop and three published formats.

A signed execution case pins the acquired E04 constructors and their already
produced artifacts. This instrument never fabricates the sources, input
knowledge, retained trajectory or terminal appearance.
"""
from fractions import Fraction
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import tempfile
import zipfile

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_d24_native_artwork_readback import independent_apng_clock, pinned_bytes_to_file, qtime
from test_wp04_planar_correction_qualification import _value

CADENCE = Fraction(1, 30)
COUNT = 180
DURATION = Fraction(6)
KEYS = [i * CADENCE for i in range(COUNT + 1)]
OMEGA = math.pi
PHASE = math.atan2(0.7 * OMEGA, 40 - OMEGA**2)
AMPLITUDE = 2. / math.hypot(40 - OMEGA**2, 0.7 * OMEGA)


def _close(a, z, tolerance):
    assert math.isfinite(float(a)) and math.isclose(a, z, rel_tol=0., abs_tol=tolerance)


def _field(scene, spec):
    fields = scene["timeline"]["materialChannels"]["channels"]
    matches = [row for row in fields if all(row.get(key) == spec[key] for key in ("component", "material", "property"))]
    assert len(matches) == 1
    return matches[0]


def _signature(scene, solved, truth, maximum_extent):
    assert len(scene["components"]) <= maximum_extent
    timeline = scene["timeline"]
    assert qtime(timeline["duration"]) == DURATION
    track = timeline["coordinatePath"]
    keys = list(map(qtime, timeline["times"]))
    assert len(keys) <= maximum_extent
    assert keys[0] == 0 and keys[-1] == DURATION
    assert keys == sorted(set(keys))
    assert track["interpolation"] == "cubic-hermite"
    assert solved["converged"] and len(solved["frames"]) == len(keys) - 1
    states = track["states"]
    assert len(states) == len(keys)
    assert len(track["bindings"]) <= maximum_extent
    for i, bind in enumerate(track["bindings"]):
        _close(states[0]["coordinates"][i],states[-1]["coordinates"][i],truth["maximumPositionSeamError"])
        _close(states[0]["velocity"][i],states[-1]["velocity"][i],truth["maximumVelocitySeamError"])
    assert solved["initial"]["coordinates"] == states[0]["coordinates"]
    assert solved["frames"][-1]["state"]["coordinates"] == states[-1]["coordinates"]
    mode = truth["reducedModeCoordinate"]
    assert track["bindings"][mode]["unit"] == "m"
    for time, state in zip(keys, states, strict=True):
        angle = OMEGA * float(time) - PHASE
        _close(state["coordinates"][mode], AMPLITUDE * math.cos(angle), truth["maximumModeErrorMetres"])
        _close(state["velocity"][mode], -OMEGA * AMPLITUDE * math.sin(angle),truth["maximumModeRateError"])
    assert abs(states[0]["coordinates"][mode]) > 0.05, "Transient zero-state is not a periodic solution"
    highlight = _field(scene, truth["highlight"])
    assert highlight["property"] == "base-color-linear-rgb"
    mat_times = list(map(qtime, timeline["materialChannels"]["times"]))
    assert mat_times[0] == 0 and mat_times[-1] == DURATION
    assert mat_times == sorted(set(mat_times)) and len(mat_times) <= maximum_extent
    channel = truth["highlight"]["channel"]
    if highlight["interpolation"] == "harmonic-periodic":
        assert qtime(highlight["period"]) == 3
        (term,) = highlight["terms"]
        assert term["order"] == 1
        _close(highlight["offset"][channel],0.60,truth["maximumHighlightError"])
        _close(term["sin"][channel],0.,truth["maximumHighlightError"])
        _close(term["cos"][channel],0.08,truth["maximumHighlightError"])
    else:
        for time, values in zip(mat_times, highlight["values"], strict=True):
            _close(values[channel], 0.60+0.08*math.cos(2. * math.pi * float(time)/3.), truth["maximumHighlightError"])
        left = highlight["values"][0]
        for a,z in zip(left,highlight["values"][-1],strict=True):
            _close(a,z,truth["maximumHighlightError"])
    return highlight


def _check_sampled_target_depth(point, maximum_visible_error, minimum_occlusion_gap):
    # A midpoint cannot support a visibility claim if either end of the
    # independently reopened original-triangle depth interval disagrees.
    assert math.isfinite(maximum_visible_error) and maximum_visible_error > 0
    assert math.isfinite(minimum_occlusion_gap) and minimum_occlusion_gap > 0
    low, high = map(float, point["targetDepthAtPixelCentreBoundsMetres"])
    shown, actual = map(float, (point["targetDepthAtPixelCentreMetres"], point["actualDepthMetres"]))
    assert all(map(math.isfinite, (low, high, shown, actual))) and 0 < low <= shown <= high
    low, high, actual = map(Fraction.from_float, (low, high, actual))
    opacity = point["winningFragmentOpacity8Bit"]
    assert type(opacity) is int and 0 < opacity <= 255
    if point["state"] == "observed-target-raster-fragment":
        assert max(abs(low-actual), abs(high-actual)) <= Fraction(maximum_visible_error)
    else:
        assert point["state"] == "observed-opaque-foreground-raster-occlusion"
        # Composited alpha may be 255 even if the front contributor was
        # translucent. Never let the rendered image's alpha prove its claim.
        assert opacity == 255 and low-actual >= Fraction(minimum_occlusion_gap)


def test_d10_interval_consumer_rejects_a_scalar_midpoint_that_hides_a_bad_depth_bound():
    import pytest
    point = {"state":"observed-target-raster-fragment","targetDepthAtPixelCentreBoundsMetres":[1.,1.125],
             "targetDepthAtPixelCentreMetres":1.0625,"actualDepthMetres":1.0625,"winningFragmentOpacity8Bit":255}
    with pytest.raises(AssertionError):
        _check_sampled_target_depth(point,0.03125,0.125)
    _check_sampled_target_depth(point,0.0625,0.125)
    point.update(state="observed-opaque-foreground-raster-occlusion",actualDepthMetres=0.9375)
    with pytest.raises(AssertionError):
        _check_sampled_target_depth(point,0.0625,0.125)
    point.update(actualDepthMetres=0.5,winningFragmentOpacity8Bit=128,actualRgba=[0,0,0,255])
    with pytest.raises(AssertionError):
        _check_sampled_target_depth(point,0.0625,0.125)
    point.update(winningFragmentOpacity8Bit=255)
    _check_sampled_target_depth(point,0.0625,0.125)


def _semantic_probe_rows(session,pin,case,view):
    proof=case["truth"]["trackedSurfaceProbe"]
    (probe,)=tuple(row for row in view["nativeSurfacePointProbes"] if row["id"]==proof["id"])
    for key in ("component","role","triangle","barycentric"):
        assert probe[key]==proof[key]
    maximum, gap = float(probe["maximumPixelDepthErrorMetres"]), float(proof["minimumIndependentDepthGapMetres"])
    rows=_value(session,pin,"/payload/frameJournal")
    assert len(rows)==COUNT and [qtime(row["time"]) for row in rows]==KEYS[:-1]
    result=[]
    for row in rows:
        authored=row["sampledSurfacePointObservation"]
        assert authored["schema"]=="asterion.native-posed-semantic-raster-observation/1"
        assert authored["continuousOcclusionProved"] is False
        (point,)=tuple(q for q in authored["points"] if q["id"]==proof["id"])
        for key in ("component","role","triangle","barycentric"):
            assert point[key]==proof[key]
        for coordinate in point["worldPositionMetres"]:
            assert math.isfinite(coordinate)
        time=float(qtime(row["time"]))
        _close(point["evaluatedLinearBaseColor"][case["truth"]["highlight"]["channel"]],
            0.60+0.08*math.cos(2.*math.pi*time/3.),case["truth"]["maximumHighlightError"])
        result.append(point)
    visible=proof["independentlyVisibleFrames"]
    occluded=proof["independentlyOccludedFrames"]
    assert visible and occluded and set(visible).isdisjoint(occluded)
    assert all(type(index) is int and 0<=index<COUNT for index in visible+occluded)
    for index in visible:
        point=result[index]
        assert point["state"]=="observed-target-raster-fragment"
        assert point["winningFace"]=={"component":proof["component"],"triangle":proof["triangle"]}
        _check_sampled_target_depth(point,maximum,gap)
    for index in occluded:
        point=result[index]
        assert point["state"]=="observed-opaque-foreground-raster-occlusion"
        assert point["winningFace"]["component"] in proof["independentForegroundComponents"]
        _check_sampled_target_depth(point,maximum,gap)
    return result

def _load(library, pin, artifact, case, observe_endpoint):
    with library.open(pin["package"], **pin["openOptions"]) as session:
        pinned_bytes_to_file(session, pin, artifact, case["maximumEncodedBytes"])
        scene = _value(session, pin, "/payload/scene")
        solved = _value(session, pin, "/payload/mechanicalResult")
        playback = _value(session, pin, "/payload/playback")
        encoding = _value(session, pin, "/payload/conventionalEncoding")
        assert playback["repeat"] is observe_endpoint
        owners = _value(session, pin, "/payload/spatialRevision/motionPins")
        assert len(owners) == 2 and owners[0] != owners[1]
        assert owners == case["motionPins"]
        observations = _value(session, pin, "/payload/motionVerification")
        assert observations["complete"] and observations["coherent"]
        highlight = _signature(scene, solved, case["truth"], case["maximumNativeExtent"])
        view = _value(session, pin, "/payload/view")
        probes=_semantic_probe_rows(session,pin,case,view)
        event=_value(session,pin,"/payload/spatialEvents/observation")
        scope=case["truth"]["trackedSurfaceProbe"]
        (continuous,)=tuple(row for row in event["sequences"] if row["id"]==scope["visibilityEvent"])
        assert continuous["complete"] is True
        assert continuous["sourceProbeId"]==scope["id"] and continuous["semanticRole"]==scope["role"]
        assert [(qtime(row["clock"]["start"]),qtime(row["clock"]["end"]),row["expectedState"])
                for row in continuous["observed"]]==[(Fraction(start),Fraction(end),state)
                    for start,end,state in scope["independentContinuousIntervals"]]
        for row in continuous["observed"]:
            proof=row["continuousGeometricAndMaterialObservation"]
            assert proof["complete"] and proof["rasterPixelVisibilityProved"] is False
            lo,hi=(qtime(row["clock"][key]) for key in ("start","end"))
            samples=[point for t,point in zip(KEYS[:-1],probes,strict=True) if lo<=t<=hi]
            assert samples
            expected="observed-target-raster-fragment" if row["expectedState"]=="visible" else "observed-opaque-foreground-raster-occlusion"
            assert all(point["state"]==expected for point in samples)
        if not observe_endpoint:
            return scene["timeline"], encoding, highlight, None, probes
        terminal = {"numerator": 6, "denominator": 1}
        view = {**view, "animation": 0, "time": 6., "cameraSourceTime": terminal, "loopAnimation": False}
        # A separate read-only invocation renders the actual retained
        # construction at the exact terminal key. It is not a duplicate
        # playback sample and is not substituted with a producer flag.
        rendering = session.request({"method": "nativeInvoke", "operation": case["readOnlySpatialRenderOperation"],
            "inputs": {"scene": scene, "extent": case["extent"], "collisionGeometry": solved["collisionGeometry"],
                       "view": view}, "seed": case["seed"], "budget": case["budget"]})["result"]
        endpoint=rendering["metadata"]["sampledSurfacePointObservation"]["points"]
        (point,)=tuple(q for q in endpoint if q["id"]==case["truth"]["trackedSurfaceProbe"]["id"])
        for key in ("component","role","triangle","barycentric","state","pixel","winningFace"):
            assert point[key]==probes[0][key]
        if operation := case.get("readOnlySpatialOpacityOperation"):
            from struct import unpack_from
            inspected = session.request({"method":"nativeInvoke","operation":operation,
               "inputs":{"scene":scene,"extent":case["extent"],"collisionGeometry":solved["collisionGeometry"],
                         "view":view},"seed":case["seed"],"budget":case["budget"]})["result"]
            assert "rgba" not in inspected
            assert inspected["metadata"]["sampledSurfacePointObservation"] == rendering["metadata"]["sampledSurfacePointObservation"]
            w,h = case["extent"]
            lane = inspected["frontFragmentOpacity"]
            assert lane["shape"] == [h,w] and lane["dtype"] == "u8" and lane["uncovered"] == 0
            front = bytes(lane["bytes"]["nativeBytes"])
            ids = bytes(inspected["faceIds"]["bytes"]["nativeBytes"])
            depth = bytes(inspected["depth"]["bytes"]["nativeBytes"])
            assert len(front) == w*h and len(ids) == len(depth) == w*h*4
            if point["pixel"] is not None and point["winningFace"] is not None:
                x,y = point["pixel"];index=y*w+x
                assert front[index] == point["winningFragmentOpacity8Bit"]
                assert unpack_from("<f",depth,index*4)[0] == point["actualDepthMetres"]
                assert unpack_from("<I",ids,index*4)[0] != 0xffffffff
        return scene["timeline"], encoding, highlight, rendering["rgba"], probes


def test_actual_spatial_cycle_has_exact_native_and_conventional_six_second_clocks():
    import av
    import numpy as np
    from PIL import Image, ImageChops

    filename = os.environ.get("ASTERION_WP04_D10_READBACK_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "D10 requires original pinned E04 inputs and all three actual artifacts")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-d10-spatial-readback/2" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "D10 requires its separately authorized execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"]) as scratch:
        root = Path(scratch)
        apng, ugo, mov = root / "cycle.apng", root / "cycle.zip", root / "cycle.mov"
        source, _, highlight, terminal, points = _load(library,case["apng"],apng,case,True)
        source_ugo, timing, light_ugo, _, points_ugo = _load(library,case["ugoira"],ugo,case,False)
        source_mov, _, light_mov, _, points_mov = _load(library,case["mov"],mov,case,False)
        assert source == source_ugo == source_mov and highlight == light_ugo == light_mov
        assert points==points_ugo==points_mov
        assert timing["sourcePlaybackClock"]["exactSourceTotalMilliseconds"] == 6000
        assert timing["sourcePlaybackClock"]["exactPerFrameDelay"] is False
        assert timing["embeddedRepeat"] is False
        size = tuple(case["extent"])
        independent_apng_clock(apng,size=size,frame_count=COUNT,delay=CADENCE,plays=0)
        names = [f"{i:08}.png" for i in range(COUNT)]
        with Image.open(apng) as animation,zipfile.ZipFile(ugo) as archive,av.open(str(mov)) as video:
            assert animation.size == size and animation.n_frames == COUNT
            terminal = np.asarray(terminal,dtype=np.uint8).reshape((size[1],size[0],4))
            assert np.array_equal(np.asarray(animation.convert("RGBA")),terminal)
            assert archive.namelist() == [*names,"animation.json"]
            assert archive.getinfo("animation.json").file_size <= case["maximumTimingBytes"]
            delays = json.loads(archive.read("animation.json"))["frames"]
            assert len(delays) == COUNT
            encoded_prefix = 0
            assert len(video.streams.video) == 1
            stream = video.streams.video[0]
            assert Fraction(stream.time_base) * stream.duration == DURATION
            frames = video.decode(stream)
            for i, (name, delay) in enumerate(zip(names,delays,strict=True)):
                assert delay["file"] == name and delay["delay"] in (33,34)
                encoded_prefix += delay["delay"]
                assert abs(Fraction(encoded_prefix,1000)-(i+1)*CADENCE) <= Fraction(1,2000)
                assert 0 < archive.getinfo(name).file_size <= case["maximumEncodedFrameBytes"]
                animation.seek(i)
                rgba = animation.convert("RGBA")
                point=points[i]
                if point["pixel"] is not None:
                    assert tuple(point["actualRgba"])==rgba.getpixel(tuple(point["pixel"]))
                with archive.open(name) as blob,Image.open(blob) as independent:
                    assert independent.size == size and independent.n_frames == 1
                    assert all(channel.getbbox() is None for channel in ImageChops.difference(rgba,independent.convert("RGBA")).split())
                frame = next(frames)
                assert Fraction(frame.pts) * Fraction(frame.time_base) == KEYS[i]
                assert np.array_equal(frame.to_ndarray(format="rgba"),np.asarray(rgba))
            assert encoded_prefix == 6000
            assert next(frames,None) is None
