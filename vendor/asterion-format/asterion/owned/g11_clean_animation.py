"""G11 ordinary E04 playback from a newly made file, with an independent APNG decoder.

A finite lossless media witness, not evidence of spatial mechanics, artistic
quality, interoperating Motion, or the whole G11 acceptance gate.
"""
from __future__ import annotations

from dataclasses import replace
from fractions import Fraction
from hashlib import sha256
import math

from .contracts import OwnedFault, digest
from .conformance import decode_images, png_schedule, reserved


KIND = "g11CleanAnimation"
OUTPUT = "g11-independent-clean-animation"
MIME = "image/apng"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_animation", message)


def _delay(value):
    if (not isinstance(value, dict) or set(value) != {"numerator", "denominator"}
            or any(type(value[key]) is not int or not 0 < value[key] < 2**64 for key in value)):
        _fail("E04 clean use requires a bounded positive exact native clock")
    return Fraction(value["numerator"], value["denominator"])


def _ordinary_apng_delay(animation, frames):
    # The short standalone E04 operation draws a uniformly sampled native
    # timeline: every frame delay is the requested duration / frame count.
    # An equal total alone lets a forged variable clock pass the witness.
    expected = _delay(animation["inputs"]["duration"]) / frames
    if expected.numerator > 65535 or expected.denominator > 65535:
        _fail("Requested uniform ordinary E04 clock is not exactly representable in APNG")
    return expected


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "file", "kind", "created", "animation"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Animation selects its own independently captured E09 output")
    animation = step["animation"]
    if not isinstance(animation, dict) or set(animation) != {
            "operation", "inputs", "seed", "apngArtifact", "maximumFrames", "maximumPixels", "maximumBytes"}:
        _fail("Clean Animation needs an ordinary operation, held-out brief and independent APNG grant")
    operation, inputs, label = (animation[key] for key in ("operation", "inputs", "apngArtifact"))
    if (not isinstance(operation, str) or not operation.startswith("produce/") or operation == "produce/"
            or operation.count("/") != 1 or len(operation) > 256 or not isinstance(label, str) or not 0 < len(label) <= 256
            or any(type(animation[key]) is not int or animation[key] <= 0
                   for key in ("maximumFrames", "maximumPixels", "maximumBytes"))
            or not 2 <= animation["maximumFrames"] <= 4096
            or not isinstance(inputs, dict) or set(inputs) != {"instruction", "duration"}
            or not isinstance(inputs["instruction"], str) or not inputs["instruction"].strip()):
        _fail("Clean E04 uses standalone learned planar creation without any borrowed artwork, Motion or source")
    _delay(inputs["duration"])
    return animation


def request(animation, revision):
    return {"method": "nativeInvoke", "operation": animation["operation"], "revision": revision, "seed": animation["seed"],
            "inputs": {**animation["inputs"], "revision": revision, "seed": animation["seed"],
                       "outputFormat": "apng", "playback": "once"}}


def native_frame_fingerprints(media, frames, width, height, budget):
    shape = media.get("shape") if isinstance(media, dict) else None
    values = media.get("values") if isinstance(media, dict) else None
    pixels = width * height
    if (not isinstance(shape, list) or len(shape) != 5 or any(type(n) is not int for n in shape)
            or shape[:1] != [1] or shape[1] not in (1, 3, 4) or shape[2:] != [frames, height, width]
            or not isinstance(values, list) or len(values) != pixels * frames * shape[1]):
        _fail("Actual E04 native timeline has no complete NCTHW raster")
    channels = shape[1]
    result = []
    budget.charge(work=pixels * frames * 16)
    with reserved(budget, pixels * 4 + 4096 + frames * 128):
        rgba = bytearray(pixels * 4)
        for t in range(frames):
            for i in range(pixels):
                for channel in range(4):
                    if channel == 3 and channels < 4:
                        rgba[4 * i + channel] = 255
                    else:
                        source_channel = 0 if channels == 1 else channel
                        value = values[(source_channel * frames + t) * pixels + i]
                        if type(value) not in (int, float) or (type(value) is int and value.bit_length() > 53) or not math.isfinite(value):
                            _fail("E04 raster sample is not a finite signed-domain value")
                        rgba[4 * i + channel] = round((max(-1.0, min(1.0, value)) + 1.0) * 127.5)
            result.append(sha256(rgba).hexdigest())
    return result


def capture_animation(native, animation, runner, role, artifacts, source_pin):
    result = native.get("result")
    if not isinstance(result, dict) or result.get("state") != "unaccepted-candidate":
        _fail("No actual ordinary E04 construction was returned")
    assets, objects, outputs = (result.get(key) for key in ("artifacts", "objects", "outputs"))
    if (not isinstance(assets, list) or len(assets) != 1 or not isinstance(objects, list) or len(objects) != 2
            or not isinstance(outputs, list) or len(outputs) != 1
            or not all(isinstance(row, dict) for row in [*objects, *assets])):
        _fail("Actual E04 must return separate native animation, construction and one conventional APNG")
    output = next((row for row in objects if row.get("id") == outputs[0] and row.get("type") == "media:animation"), None)
    construction = next((row for row in objects if row.get("id") == result.get("construction")
                         and row.get("type") == "owned:E04-construction"), None)
    if output is None or construction is None or not isinstance(output.get("payload"), dict) or not isinstance(construction.get("payload"), dict):
        _fail("Actual E04 native output and construction were not independently identifiable")
    shown, body, export = output["payload"], construction["payload"], assets[0]
    state = body.get("animationSourceState")
    width, height, frames = (shown.get(key) for key in ("width", "height", "frameCount"))
    if (not all(type(n) is int and n > 0 for n in (width, height, frames))
            or not 2 <= frames <= animation["maximumFrames"] or width * height * frames > animation["maximumPixels"]
            or not isinstance(state, dict) or state.get("schema") != "asterion.native-animation-state/1"
            or body.get("profile") != "E04" or body.get("revision") != source_pin[1]
            or body.get("instruction") != animation["inputs"]["instruction"] or body.get("seed") != animation["seed"]
            or state.get("operation") != animation["operation"] or state.get("motionBound") is not False
            or state.get("sourceBinding") != {"kind": "standalone"}
            or shown.get("native2D") is not True or shown.get("source") is not None
            or shown.get("construction") != construction["id"] or export.get("construction") != construction["id"]
            or shown.get("resource") != export.get("id") or shown.get("mime") != MIME or export.get("mime") != MIME
            or body.get("exportFormat") != "apng" or not isinstance(body.get("playback"), dict)
            or body["playback"].get("repeat") is not False or body["playback"].get("requested") != "once"):
        _fail("Actual E04 package did not construct the requested standalone planar playback")
    delays = state.get("durations")
    if not isinstance(delays, list) or len(delays) != frames or delays != shown.get("durations") or delays != body.get("durations"):
        _fail("Native E04 frame clock is missing or diverges from its displayed clock")
    clock = _ordinary_apng_delay(animation, frames)
    runner.budget.charge(work=frames * 64)
    if any(_delay(delay) != clock for delay in delays):
        _fail("Actual E04 native frame delays differ from the uniform held-out clock")
    hashes = native_frame_fingerprints(state.get("media"), frames, width, height, runner.budget)
    encoded = export.get("bytes")
    octets = encoded.get("nativeBytes") if isinstance(encoded, dict) else None
    identity = animation["apngArtifact"]
    maximum = min(animation["maximumBytes"], runner.grant.output_bytes, runner.grant.read_bytes)
    if not isinstance(octets, list) or not 0 < len(octets) <= maximum or identity in artifacts:
        _fail("Actual APNG escaped the exact independent artifact grant")
    runner.budget.charge(work=len(octets))
    if any(type(octet) is not int or not 0 <= octet <= 255 for octet in octets):
        _fail("Actual APNG codec returned malformed bytes")
    with reserved(runner.budget, len(octets) * 2 + 4096):
        raw = bytes(octets)
        fingerprint = sha256(raw).hexdigest()
        if fingerprint != export.get("sha256"):
            _fail("Actual APNG differs from the original E04 export identity")
        physical = runner._capture(raw, identity=identity, role=role, media_type=MIME)
        artifacts[identity] = replace(physical, namespace=source_pin[0], revision=source_pin[1])
    return {"artifact": identity, "sha256": fingerprint, "bytes": len(octets), "frameCount": frames,
            "width": width, "height": height, "nativeRgbaFrameSha256": hashes,
            "nativeDelays": [[clock.numerator, clock.denominator] for _ in range(frames)],
            "instruction": animation["inputs"]["instruction"], "artisticAcceptanceEstablished": False}


def independently_observe_playback(raw, observed, animation, budget):
    width, height, frames = (observed.get(key) for key in ("width", "height", "frameCount"))
    if (not all(type(n) is int and n > 0 for n in (width, height, frames))
            or not 2 <= frames <= animation["maximumFrames"] or width * height * frames > animation["maximumPixels"]):
        _fail("Retained APNG escaped the frozen native extent")
    with reserved(budget, 4096 + 512 * frames):
        clock = _ordinary_apng_delay(animation, frames)
        expected = [clock.numerator, clock.denominator]
        schedule = png_schedule(raw, budget, maximum_frames=frames)
        delays = [control["duration"] for control in schedule["frames"]]
        budget.charge(work=frames * 8)
        if ((schedule["width"], schedule["height"], schedule["depth"], schedule["colorType"], schedule["plays"])
                != (width, height, 8, 6, 1) or len(delays) != frames or delays != observed.get("nativeDelays")
                or any(delay != expected for delay in delays)
                or any(row["rect"] != [0, 0, width, height] or row["blend"] != 0 or row["dispose"] != 0
                       for row in schedule["frames"])):
            _fail("Independent APNG clock, frame count, canvas or complete-replacement operations differ from the native timeline")
        first = None
        changed = False
        frame_hashes = []
        def check(index, row):
            nonlocal first, changed
            rgba = row["rgba"]
            if [row["width"], row["height"]] != [width, height] or len(rgba) != width * height * 4:
                _fail("Independently decoded animation frame differs from the exact complete canvas")
            budget.charge(work=len(rgba))
            if index == 0:
                first = rgba
            elif not changed:
                for i in range(0, len(rgba), 4):
                    a, b = first[i + 3], rgba[i + 3]
                    if a != b or (a != 0 and any(first[i + c] != rgba[i + c] for c in range(3))):
                        changed = True
                        break
            frame_hashes.append(row["rgbaSha256"])
            return {"rgbaSha256": row["rgbaSha256"]}
        with reserved(budget, width * height * 4):
            with decode_images(raw, budget, maximum_frames=animation["maximumFrames"],
                               maximum_pixels=animation["maximumPixels"], projector=check) as decoded:
                if len(decoded) != frames or frame_hashes != observed.get("nativeRgbaFrameSha256") or not changed:
                    _fail("Independent APNG playback lacks visible motion or differs from a native frame")
            first = None
        return {"frameRgbaSha256": frame_hashes, "frameDurations": delays, "frameCount": frames,
                "width": width, "height": height, "playCount": 1, "visibleFrameChange": True}


def observe_retained(outcome, route, budget):
    animation = route["animation"]
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    observed, revision = result.get("animationObservation", {}), result.get("revision")
    artifact = outcome.outputs.get(animation["apngArtifact"])
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "E04" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"]
            or proof.get("actualNativeDispatch") is not True or proof.get("requestDigest") != digest(request(animation, revision))
            or artifact is None or artifact.media_type != MIME or (artifact.namespace, artifact.revision) != (route["namespace"], revision)
            or observed.get("artifact") != animation["apngArtifact"] or observed.get("sha256") != artifact.sha256
            or observed.get("bytes") != artifact.size or not 0 < artifact.size <= animation["maximumBytes"]
            or observed.get("instruction") != animation["inputs"]["instruction"]
            or observed.get("artisticAcceptanceEstablished") is not False):
        _fail("Retained Animation does not match the actual captured producer and frozen held-out brief")
    with outcome.sources.read(artifact, budget) as raw:
        playback = independently_observe_playback(raw, observed, animation, budget)
    return {**result, "dispatch": proof, "independentPlayback": playback}
