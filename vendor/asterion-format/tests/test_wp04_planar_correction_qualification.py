"""Deferred independent readback of two real, signed long E04 revisions.

Freeze the actual predecessor produced by the eligible long task and the actual
successor produced through a scoped correction grant. This fixture is not a
production path and does not create, rerun or substitute either revision.
"""
import io
import json
import math
import os
import struct
from fractions import Fraction
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_artwork_motion_native import read_apng_clock


def _value(session, source, pointer):
    result = session.request({"method": "nativeQuery", "operation": "get", "kind": "objects",
                              "id": source["construction"], "pointer": pointer, "revision": source["revision"]})
    assert result["complete"] is True and len(result["records"]) == 1
    return result["records"][0]["value"]


def _resource(session, source, identity, expected_digest, maximum):
    pin = source["revision"]
    descriptor = session.request({"method": "nativeQuery", "operation": "resourceInfo", "id": identity, "revision": pin})
    assert descriptor["revision"] == pin and descriptor["namespace"] == source["namespace"]
    info = descriptor["info"]
    count = info["size"]
    assert 0 < count <= maximum and info["sha256"] == expected_digest
    buffer = bytearray()
    for start in range(0, count, 1 << 16):
        stop = min(start + (1 << 16), count)
        page = session.request({"method": "nativeResourceRead", "id": identity, "revision": pin, "start": start, "end": stop})
        assert (page["namespace"], page["revision"], page["resource"], page["start"], page["end"], page["sha256"]) == (
            source["namespace"], pin, identity, start, stop, expected_digest)
        values = page["bytes"]
        raw = bytes(values.get("nativeBytes", []) if isinstance(values, dict) else values)
        assert len(raw) == stop - start
        buffer.extend(raw)
    assert sha256(buffer).hexdigest() == expected_digest
    return bytes(buffer)


def _window(session, source, row, maximum):
    raw = _resource(session, source, row["id"], row["sha256"], maximum)
    structure = json.loads(raw)
    assert structure["schema"] == "asterion.native-animation-window-state/1"
    one, channels, frames, height, width = structure["shape"]
    assert one == 1 and (structure["firstFrame"], frames) == (row["firstFrame"], row["frameCount"])
    samples = structure["values"]
    assert len(samples) == channels * frames * height * width
    proof = sha256(b"asterion:planar-window-samples:b64:v1\0")
    proof.update(struct.pack("<QQQQQ", width, height, channels, row["firstFrame"], frames))
    for sample in samples:
        assert math.isfinite(sample)
        proof.update(struct.pack("<d", sample))
    assert proof.hexdigest() == row["sampleDigest"]
    latent_clock = row["latentClock"]
    start, end = latent_clock["byteRange"]
    assert 0 <= start < end <= len(raw)
    latent = json.loads(raw[start:end])
    assert latent == structure["productionLatent"]
    assert latent["schema"] == "asterion.animation-window-latent/1"
    assert (latent["originFrame"], latent["codecFactor"], latent["shape"]) == (
        latent_clock["originFrame"], latent_clock["codecFactor"], latent_clock["shape"])
    assert len(latent["values"]) == math.prod(latent["shape"])
    if "sampleClock" in row:
        sample_clock = row["sampleClock"]
        low, high = sample_clock["byteRange"]
        assert 0 < sample_clock["samplesStart"] < sample_clock["samplesEnd"] < low < high <= len(raw)
        index = json.loads(raw[low:high])
        assert index == structure["sampleIndex"]
        assert index["schema"] == "asterion.animation-native-sample-index/1"
        assert (index["width"], index["height"], index["channels"], index["firstFrame"], index["frameCount"]) == (
            width, height, channels, row["firstFrame"], frames)
        size = index["blockSize"]
        assert size == sample_clock["blockSize"] == 4096
        plane = width * height
        expected = [(channel, frame, first) for channel in range(channels)
                    for frame in range(row["firstFrame"], row["firstFrame"] + frames) for first in range(0, plane, size)]
        assert len(expected) == sample_clock["blockCount"]
        for (channel, frame, first), block in zip(expected, index["blocks"], strict=True):
            assert (block["channel"], block["frame"], block["firstPixel"]) == (channel, frame, first)
            count = min(size, plane - first)
            assert block["count"] == count
            assert sample_clock["samplesStart"] <= block["start"] < block["end"] <= sample_clock["samplesEnd"]
            actual = json.loads(b"[" + raw[block["start"]:block["end"]] + b"]")
            origin = (channel * frames + frame - row["firstFrame"]) * plane + first
            expected_values = samples[origin:origin+count]
            proof = sha256(b"asterion:planar-window-sample-block:b64:v1\0")
            proof.update(struct.pack("<QQQQ", channel, frame, first, count))
            for a, b in zip(actual, expected_values, strict=True):
                assert struct.pack("<d", a) == struct.pack("<d", b)
                proof.update(struct.pack("<d", a))
            assert proof.hexdigest() == block["digest"]
    return structure, latent


def test_frozen_signed_long_planar_correction_readback():
    path = os.environ.get("ASTERION_LONG_PLANAR_CORRECTION_QUALIFICATION_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case", "Freeze the real signed E04 predecessor and corrected successor")
    case = json.loads(Path(path).read_text("utf-8"))
    if case.get("schema") != "asterion.long-planar-correction-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Independent E04 readback requires its separately authorized execution phase")
    prior, revised = case["prior"], case["revised"]
    assert prior["namespace"] == revised["namespace"] and prior["revision"] != revised["revision"]
    library = NativeLibrary(case["nativeLibrary"])
    with (library.open(prior["package"], **prior["openOptions"]) as before,
          library.open(revised["package"], **revised["openOptions"]) as after):
        old = _value(before, prior, "/payload/animationSourceState")
        new = _value(after, revised, "/payload/animationSourceState")
        assert old["schema"] == new["schema"] == "asterion.native-planar-animation-source/1"
        for key in ("operation", "frameCount", "delay", "extent", "sourceSha256", "basisEditable", "motionBound"):
            assert old[key] == new[key]
        correction = new["correction"]
        appearance_only = correction.get("mode") == "standalone-appearance-splice"
        if appearance_only:
            assert old["motionBound"] is False
            assert new["replayableFromLatent"] is False and correction["nativeLatentsReused"] is False
            uses_signed_replay = not old.get("replayableFromLatent", True)
            assert correction["priorLatentsReopened"] is not uses_signed_replay
            if uses_signed_replay:
                assert correction["priorAppearanceAuthority"] == "signed-native-sample-blocks-with-exact-overlap"
                assert all(row.get("sampleClock") is not None for row in old["nativeWindows"])
                assert all(row["priorMode"] == "signed-native-sample-blocks-with-exact-overlap"
                           for row in correction["observations"])
        assert correction["source"]["revision"] == prior["revision"]
        assert correction["source"]["namespace"] == prior["namespace"]
        assert correction["source"]["object"] == prior["construction"]
        first, stop = case["firstFrame"], case["lastFrameExclusive"]
        assert (first, stop) == (correction["firstFrame"], correction["lastFrameExclusive"])
        height, width = new["extent"]
        region = case["region"]
        assert all(type(pixel) is bool for pixel in region) and len(region) == width * height
        editable = new["editable"]
        assert all(not now or earlier for earlier, now in zip(old["editable"], editable, strict=True))
        permitted = [inside and writable for inside, writable in zip(region, editable, strict=True)]
        changed = 0
        latent_changed = False
        frontier = 0
        rows = zip(old["nativeWindows"], new["nativeWindows"], correction["observations"], strict=True)
        for previous_window, changed_window, observation in rows:
            previous, original_latent = _window(before, prior, previous_window, case["maximumWindowBytes"])
            actual, retained_latent = _window(after, revised, changed_window, case["maximumWindowBytes"])
            assert previous["firstFrame"] == actual["firstFrame"] == frontier
            assert previous["shape"] == actual["shape"]
            for key in ("schema", "originFrame", "codecFactor", "shape"):
                assert original_latent[key] == retained_latent[key]
            replayed_latent = all(struct.pack("<d", earlier) == struct.pack("<d", later)
                for earlier, later in zip(original_latent["values"], retained_latent["values"], strict=True))
            if appearance_only:
                latent_changed |= not replayed_latent
            else:
                assert replayed_latent
            count = actual["shape"][2]
            window_changes = 0
            for index, (original, observed) in enumerate(zip(previous["values"], actual["values"], strict=True)):
                if struct.pack("<d", original) == struct.pack("<d", observed):
                    continue
                frame = frontier + (index // (width * height)) % count
                pixel = index % (width * height)
                assert first <= frame < stop and permitted[pixel]
                window_changes += 1
            assert observation["priorSampleDigest"] == previous_window["sampleDigest"]
            assert observation["changedSignedUnitSamples"] == window_changes
            changed += window_changes
            frontier += count
        assert changed > 0 and frontier == new["frameCount"]
        if appearance_only:
            assert latent_changed
        if case.get("requireNonlinearInverseReplay") is True:
            assert not appearance_only and old["motionBound"] is True
            previous_motion = _value(before, prior, "/payload/motionConstruction")
            actual_motion = _value(after, revised, "/payload/motionConstruction")
            actual_solve = actual_motion["solved"]
            inverse = actual_solve["physicalCorrection"]["inverseSearch"]
            trials = inverse["completedTrials"]
            assert 2 <= len(trials) <= 12
            measured = [row for row in trials if row["measuredScore"] is not None]
            assert len(measured) >= 2  # actual replay, not only preflight force-limit backtracking
            assert trials[-1]["state"] == "accepted-after-complete-actual-replay"
            assert inverse["exactSignedExteriorObserved"] is True and inverse["nonlinearConvergenceGuaranteed"] is False
            assert actual_solve["converged"] is True and actual_solve["nativeMechanicalCycle"]["converged"] is True
            controls = actual_motion["kinematicControls"]
            envelopes = {(item["region"], item["point"]): item
                for item in actual_motion["artwork"]["dynamics"]["correctionActuators"]}
            def score(poses):
                maximum = 0.0
                for target in controls:
                    authority = envelopes[target["region"], target["point"]]
                    point = target["globalPoint"]
                    frame = poses[target["frame"]]
                    maximum = max(maximum, math.dist(frame["points"][point],target["position"])/authority["positionTolerance"],
                        math.dist(frame["velocity"][2*point:2*point+2],target["velocity"])/authority["velocityTolerance"])
                return maximum
            old_score, final_score = score(previous_motion["solved"]["frames"]), score(actual_solve["frames"])
            assert final_score < old_score and final_score <= 1
            assert math.isclose(trials[-1]["measuredScore"], final_score, rel_tol=1e-10, abs_tol=1e-10)
            accepted = [row["measuredScore"] for row in measured if row["state"] in
                ("improved-but-unresolved", "accepted-after-complete-actual-replay")]
            assert all(a > b for a,b in zip([old_score,*accepted],accepted))
        data = _resource(after, revised, revised["playableResource"], revised["playableSha256"], case["maximumPlayableBytes"])
    from PIL import Image, ImageSequence
    timeline = read_apng_clock(data)
    assert timeline == [Fraction(new["delay"]["numerator"], new["delay"]["denominator"])] * frontier
    with Image.open(io.BytesIO(data)) as decoded:
        assert decoded.size == (width, height)
        assert sum(1 for _ in ImageSequence.Iterator(decoded)) == frontier


def _read_short_inverse_trials(case, before, after, prior, revised, old, new):
    motion = _value(after, revised, "/payload/motionConstruction")
    previous_motion = _value(before, prior, "/payload/motionConstruction")
    solve = motion["solved"]
    inverse = new["physicalCorrection"]["inverseSearch"]
    assert solve["physicalCorrection"] == new["physicalCorrection"]
    assert solve["converged"] is True and solve["nativeMechanicalCycle"]["converged"] is True
    dynamics = motion["artwork"]["dynamics"]
    assert dynamics["elasticEdges"]  # this fixture must exercise the actual coupled length constraints
    enrolled = {(row["region"], row["point"]): row for row in dynamics["correctionActuators"]}
    focus_keys = {(target["region"], target["point"], target["frame"]) for target in new["correction"]["kinematicTargets"]}
    focused = [target for target in new["kinematicControls"] if (target["region"], target["point"], target["frame"]) in focus_keys]
    assert focus_keys and len(focused) == len(focus_keys)

    def normalized_error(poses, targets):
        error = 0.0
        for target in targets:
            scope = enrolled[target["region"], target["point"]]
            row = poses[target["frame"]]
            point = target["globalPoint"]
            error = max(error, math.dist(row["points"][point], target["position"]) / scope["positionTolerance"],
                        math.dist(row["velocity"][2*point:2*point+2], target["velocity"]) / scope["velocityTolerance"])
        return error

    previous = normalized_error(previous_motion["solved"]["frames"], focused)
    final = normalized_error(solve["frames"], focused)
    all_targets = normalized_error(solve["frames"], new["kinematicControls"])
    assert final < previous and all_targets <= 1
    assert inverse["exactSignedExteriorObserved"] is True
    assert inverse["nonlinearConvergenceGuaranteed"] is False
    assert math.isclose(inverse["initialMeasuredScore"], previous, rel_tol=1e-10, abs_tol=1e-10)
    trials = inverse["completedTrials"]
    assert 2 <= len(trials) <= 12
    assert sum(row["measuredScore"] is not None and row["replayedLoadDigest"] is not None for row in trials) >= 2
    assert trials[-1]["state"] == "accepted-after-complete-actual-replay"
    assert math.isclose(trials[-1]["measuredScore"], final, rel_tol=1e-10, abs_tol=1e-10)
    assert math.isclose(trials[-1]["allTargetScore"], all_targets, rel_tol=1e-10, abs_tol=1e-10)
    best = previous
    for row in trials:
        if row["state"] in ("improved-but-unresolved", "accepted-after-complete-actual-replay"):
            assert row["exactSignedExteriorObserved"] is True and row["measuredScore"] < best
            best = row["measuredScore"]
    assert inverse["signedPriorLoadDigest"] and trials[-1]["replayedLoadDigest"]

    previous_loads = (old.get("physicalCorrection") or {}).get("loads")
    actual_loads = new["physicalCorrection"]["loads"]
    controlled = {target["globalPoint"] for target in focused}
    masks = {target["globalPoint"]: enrolled[target["region"], target["point"]] for target in new["kinematicControls"]}
    extent = 2*len(new["motionBoundary"]["pointRegions"])
    first, stop = new["correction"]["firstFrame"], new["correction"]["lastFrameExclusive"]

    def commands(loads, step):
        if loads is None or not loads["firstStep"] <= step <= loads["lastStep"]:
            return [0.0]*extent
        row = loads["values"][step-loads["firstStep"]]
        assert len(row) == extent
        return row

    changed_load = False
    for step in range(1, len(new["motionBoundary"]["frames"])):
        base_force, new_force = commands(previous_loads, step), commands(actual_loads, step)
        for point in range(extent//2):
            older, now = base_force[2*point:2*point+2], new_force[2*point:2*point+2]
            if point not in controlled or not first < step <= stop:
                assert struct.pack("<dd", *older) == struct.pack("<dd", *now)
            else:
                changed_load |= older != now
            if point in masks:
                assert math.hypot(*now) <= masks[point]["maximumForce"]
            else:
                assert now == [0.0, 0.0]
    assert changed_load


def test_frozen_signed_short_physical_planar_correction_readback():
    path = os.environ.get("ASTERION_SHORT_PHYSICAL_PLANAR_CORRECTION_QUALIFICATION_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case", "Freeze the real signed E04 short physical predecessor and successor")
    case = json.loads(Path(path).read_text("utf-8"))
    if case.get("schema") != "asterion.short-physical-planar-correction-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Independent E04 readback requires its separately authorized execution phase")
    prior, revised = case["prior"], case["revised"]
    assert prior["namespace"] == revised["namespace"] and prior["revision"] != revised["revision"]
    library = NativeLibrary(case["nativeLibrary"])
    with library.open(prior["package"], **prior["openOptions"]) as before,             library.open(revised["package"], **revised["openOptions"]) as after:
        old = _value(before, prior, "/payload/animationSourceState")
        new = _value(after, revised, "/payload/animationSourceState")
        original_latent = _value(before, prior, "/payload/latent")
        current_latent = _value(after, revised, "/payload/latent")
        assert original_latent["shape"] == current_latent["shape"]
        for original, actual in zip(original_latent["values"], current_latent["values"], strict=True):
            assert struct.pack("<d", original) == struct.pack("<d", actual)
        assert old["schema"] == new["schema"] == "asterion.native-animation-state/1"
        assert old["motionBound"] is True and new["motionBound"] is True
        assert old["sourceBinding"] == new["sourceBinding"]
        assert old["sourceBinding"]["kind"] == "original-artwork"
        original_pin = old["sourceBinding"]["resource"]
        assert set(original_pin) == {"namespace", "revision", "object", "sha256"}
        assert original_pin["revision"] != "self"
        assert old["durations"] == new["durations"]
        correction = new["correction"]
        assert correction["source"]["revision"] == prior["revision"]
        assert correction["source"]["object"] == prior["construction"]
        first, stop = case["firstFrame"], case["lastFrameExclusive"]
        assert (first, stop) == (correction["firstFrame"], correction["lastFrameExclusive"])
        old_boundary, actual_boundary = old["motionBoundary"], new["motionBoundary"]
        assert old_boundary["authority"] == actual_boundary["authority"]
        assert old_boundary["pointRegions"] == actual_boundary["pointRegions"]
        selected = {target["region"] for target in correction["kinematicTargets"]}
        for sample, (original, observed) in enumerate(zip(old_boundary["frames"], actual_boundary["frames"], strict=True)):
            assert original["constraintDigest"] == observed["constraintDigest"]
            for point, region in enumerate(actual_boundary["pointRegions"]):
                if first < sample < stop and region in selected:
                    continue
                assert original["points"][point] == observed["points"][point]
                assert original["velocity"][2*point:2*point+2] == observed["velocity"][2*point:2*point+2]
        checked = new["physicalCorrection"]
        assert checked["discreteCoupledMechanicsVerified"] is True
        assert checked["continuousLoadTransferProved"] is False
        assert len(checked["targetChecks"]) == len(new["kinematicControls"])
        assert all(row["passed"] is True for row in checked["targetChecks"])
        if case.get("requireNonlinearInverseReplay") is True:
            _read_short_inverse_trials(case, before, after, prior, revised, old, new)
        assert old["media"]["shape"] == new["media"]["shape"]
        _, _, frames, height, width = new["media"]["shape"]
        region = case["region"]
        editable = new["editable"]
        assert len(region) == len(editable) == height * width
        assert all(not now or earlier for earlier, now in zip(old["editable"], editable, strict=True))
        permitted = [inside and writable for inside, writable in zip(region, editable, strict=True)]
        changed = 0
        for index, (original, observed) in enumerate(zip(old["media"]["values"], new["media"]["values"], strict=True)):
            if struct.pack("<d", observed) != struct.pack("<d", original):
                frame = (index // (height * width)) % frames
                assert first <= frame < stop and permitted[index % (height * width)]
                changed += 1
        assert changed > 0
        data = _resource(after, revised, revised["playableResource"], revised["playableSha256"], case["maximumPlayableBytes"])
    assert read_apng_clock(data) == [Fraction(row["numerator"], row["denominator"]) for row in new["durations"]]
