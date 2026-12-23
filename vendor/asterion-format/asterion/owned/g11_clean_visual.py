"""G11 ordinary E01/E02 standalone clean use with independent full PNG decoding."""
from __future__ import annotations

from dataclasses import replace
from hashlib import sha256

from .contracts import OwnedFault, digest
from .conformance import decode_images, png_schedule, reserved


KIND = "g11CleanVisual"
OUTPUT = "g11-independent-clean-visual"
MIME = "image/png"
RASTER = "asterion.owned-native-rgba8-raster/1"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_visual", message)


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "file", "kind", "created", "visual"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Visual selects only its independently captured Creator output")
    visual = step["visual"]
    if not isinstance(visual, dict) or set(visual) != {
            "profile", "operation", "inputs", "seed", "pngArtifact", "maximumBytes", "maximumPixels"}:
        _fail("Clean Visual needs a frozen derivative, operation, held-out brief and independent PNG limits")
    operation, inputs, label = (visual[key] for key in ("operation", "inputs", "pngArtifact"))
    if (visual["profile"] not in ("E01", "E02") or not isinstance(operation, str)
            or not operation.startswith("produce/") or operation == "produce/" or operation.count("/") != 1
            or len(operation) > 256 or not isinstance(label, str) or not 0 < len(label) <= 256
            or any(type(visual[key]) is not int or visual[key] <= 0 for key in ("maximumBytes", "maximumPixels"))
            or not isinstance(inputs, dict) or set(inputs) != {"instruction"}
            or not isinstance(inputs["instruction"], str) or not inputs["instruction"].strip()):
        _fail("Clean Visual uses ordinary standalone learned construction without any borrowed art or Knowledge")
    return visual


def request(visual, revision):
    return {"method": "nativeInvoke", "operation": visual["operation"], "revision": revision, "seed": visual["seed"],
            "inputs": {**visual["inputs"], "revision": revision, "seed": visual["seed"]}}


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def raster_extent(raster, visual):
    if not isinstance(raster, dict) or set(raster) != {"schema", "width", "height", "rgbaSha256"}:
        _fail("Ordinary Visual construction must expose its actual native pre-PNG raster identity")
    width, height = raster["width"], raster["height"]
    if (raster["schema"] != RASTER or type(width) is not int or type(height) is not int
            or min(width, height) <= 0 or width * height > visual["maximumPixels"] or not _pin(raster["rgbaSha256"])):
        _fail("Actual native raster identity escaped its independent complete-pixel grant")
    return width, height


def capture_visual(native, visual, runner, role, artifacts, source_pin):
    result = native.get("result")
    if not isinstance(result, dict) or result.get("state") != "unaccepted-candidate":
        _fail("No actual ordinary owned native visual construction was returned")
    assets, objects, outputs = (result.get(key) for key in ("artifacts", "objects", "outputs"))
    if (not isinstance(assets, list) or len(assets) != 1 or not isinstance(objects, list) or len(objects) != 2
            or not isinstance(outputs, list) or len(outputs) != 1 or not all(isinstance(row, dict) for row in [*objects, *assets])):
        _fail("Ordinary Visual must expose its actual native construction and one conventional PNG")
    output = next((row for row in objects if row.get("id") == outputs[0] and row.get("type") == "media:image"), None)
    construction = next((row for row in objects if row.get("id") == result.get("construction")
                         and row.get("type") == "owned:visual-construction"), None)
    if output is None or construction is None or not isinstance(output.get("payload"), dict) or not isinstance(construction.get("payload"), dict):
        _fail("Actual Visual lacks the owned native construction bound to its retained image")
    shown, body, export = output["payload"], construction["payload"], assets[0]
    raster = body.get("nativeRasterObservation")
    width, height = raster_extent(raster, visual)
    latent = body.get("latent")
    if (body.get("profile") != visual["profile"] or body.get("revision") != source_pin[1]
            or body.get("seed") != visual["seed"] or body.get("instruction") != visual["inputs"]["instruction"]
            or body.get("source") is not None or shown.get("source") is not None or body.get("exactCorrection") is not None
            or not isinstance(latent, dict) or not isinstance(latent.get("values"), list) or not latent["values"]
            or shown.get("native2D") is not True or shown.get("acquisitionState") != "trained_candidate"
            or shown.get("width") != width or shown.get("height") != height or shown.get("mime") != MIME
            or shown.get("construction") != construction["id"] or export.get("construction") != construction["id"]
            or shown.get("resource") != export.get("id") or export.get("mime") != MIME):
        _fail("Actual owned visual production failed to establish the exact learned standalone raster")
    encoded = export.get("bytes")
    octets = encoded.get("nativeBytes") if isinstance(encoded, dict) else None
    maximum = min(visual["maximumBytes"], runner.grant.output_bytes, runner.grant.read_bytes)
    identity = visual["pngArtifact"]
    if not isinstance(octets, list) or not 0 < len(octets) <= maximum or identity in artifacts:
        _fail("Actual PNG escaped its independent artifact grant")
    runner.budget.charge(work=len(octets))
    if any(type(octet) is not int or not 0 <= octet <= 255 for octet in octets):
        _fail("Actual PNG output returned malformed byte values")
    with reserved(runner.budget, 4096 + len(octets) * 2):
        raw = bytes(octets)
        fingerprint = sha256(raw).hexdigest()
        if fingerprint != export.get("sha256"):
            _fail("Actual PNG differs from the native export digest")
        physical = runner._capture(raw, identity=identity, role=role, media_type=MIME)
        artifacts[identity] = replace(physical, namespace=source_pin[0], revision=source_pin[1])
    return {"artifact": identity, "sha256": fingerprint, "bytes": len(octets), "nativeRaster": raster,
            "instruction": visual["inputs"]["instruction"], "artisticAcceptanceEstablished": False}


def independently_observe_png(raw, native_raster, visual, budget):
    width, height = raster_extent(native_raster, visual)
    # Inspect the actual envelope before the independent image decoder so a
    # mislabeled or multi-frame artifact cannot enter this still-image route.
    details = png_schedule(raw, budget, maximum_frames=1)
    if ((details["width"], details["height"], details["depth"], details["colorType"]) != (width, height, 8, 6)
            or details["plays"] is not None or details["frames"]):
        _fail("Actual independently read PNG differs from the admitted single RGBA8 canvas")
    with decode_images(raw, budget, maximum_frames=1, maximum_pixels=visual["maximumPixels"]) as decoded:
        if len(decoded) != 1:
            _fail("Independent codec produced no unique complete still")
        row = decoded[0]
        if ((row["width"], row["height"]) != (width, height) or row["rgbaSha256"] != native_raster["rgbaSha256"]
                or len(row["rgba"]) != width * height * 4):
            _fail("Actual decoded PNG differs from the complete native pre-encoding raster")
        raw_pixels = row["rgba"]
        ref = None
        different = False
        for i in range(0, len(raw_pixels), 4):
            if i % 4096 == 0:
                budget.charge(work=min(4096, len(raw_pixels) - i))
            r, g, b, a = raw_pixels[i:i + 4]
            visible = (r * a, g * a, b * a, a)
            if ref is None:
                ref = visible
            elif visible != ref:
                different = True
                break
        if not different:
            _fail("Actual decoded output is blank, constant or differs only in hidden RGB")
        return {"width": width, "height": height, "rgbaSha256": row["rgbaSha256"],
                "nonconstantVisibleRaster": True, "artisticAcceptanceEstablished": False}


def observe_retained(outcome, route, budget):
    visual = route["visual"]
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    observed, revision = result.get("visualObservation", {}), result.get("revision")
    artifact = outcome.outputs.get(visual["pngArtifact"])
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != route["profile"] or result.get("profile") != visual["profile"]
            or result.get("sourceSha256") != created.get("sha256") or result.get("creatorActive") is not False
            or result.get("ordinaryReadOnlyOpening") is not True or proof.get("operation") != KIND
            or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(visual, revision)) or artifact is None or artifact.media_type != MIME
            or (artifact.namespace, artifact.revision) != (route["namespace"], revision)
            or observed.get("artifact") != visual["pngArtifact"] or observed.get("sha256") != artifact.sha256
            or observed.get("bytes") != artifact.size or not 0 < artifact.size <= visual["maximumBytes"]
            or observed.get("instruction") != visual["inputs"]["instruction"] or observed.get("artisticAcceptanceEstablished") is not False):
        _fail("Retained PNG differs from the exact published file and held-out construction")
    with outcome.sources.read(artifact, budget) as raw:
        independent_image = independently_observe_png(raw, observed.get("nativeRaster"), visual, budget)
    return {**result, "dispatch": proof, "independentImage": independent_image}
