"""Enroll original RGB and registered first-hit depth for editable hidden patches."""
from .knowledge_providers import (At, Both, C, Call, Fold, G, L, Len, Map, Merge, Q, R, Require, T, V, Z, fail, finite)
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


_SCHEMA = "asterion.character-hidden-patch-texture-policy/1"


def prepare_hidden_texture(source, authorized, geometry_roots, occlusion, *, source_schema=_SCHEMA, assembled_body=False):
    if source is None:
        return None, None
    if occlusion is None or not isinstance(source, dict) or source.get("schema") != source_schema:
        fail("unscoped_hidden_patch_texture", "Authorize same-state appearance originals separately from the hidden-patch geometry and target occluder")

    def natural(record, key, low, high):
        value = record.get(key)
        if type(value) is not int or not low <= value <= high:
            fail("invalid_hidden_patch_texture", "Provide a bounded native hidden-patch texture grant", field=key)
        return value

    def real(record, key, low, high, *, strict_low=True):
        value = finite(record.get(key))
        if not (low < value <= high if strict_low else low <= value <= high):
            fail("invalid_hidden_patch_texture", "Provide a finite calibrated texture allowance", field=key)
        return value

    def digest(value):
        if not isinstance(value, str) or len(value) != 64 or any(c not in "0123456789abcdef" for c in value):
            fail("unscoped_hidden_patch_texture", "Require an exact digest for each original and its common linear calibration")
        return value

    def live_handle(value):
        required = ("namespace", "revision", "object")
        optional = ("lease", "lease_epoch", "generation", "selector", "binding")
        if (not isinstance(value, dict) or any(not isinstance(value.get(key), str) or not value[key] for key in required)
                or value["revision"] == "self" or not value["object"].startswith(value["namespace"] + ":")):
            fail("unscoped_hidden_patch_texture", "Require immutable exact authorized capture and original resource handles")
        return {key: value[key] for key in required + optional if value.get(key) is not None}

    policy = {
        "schema": source_schema,
        "characterForm": occlusion["characterForm"],
        "registeredStateSha256": occlusion["registeredStateSha256"],
        "calibrationSha256": digest(source.get("calibrationSha256")),
        "maximumPixelsPerView": natural(source, "maximumPixelsPerView", 1, 16_777_216),
        "maximumAggregatePixels": natural(source, "maximumAggregatePixels", 3, 67_108_864),
        "maximumAggregateEncodedBytes": natural(source, "maximumAggregateEncodedBytes", 6, 128 << 20),
        "coverageSubdivisions": natural(source, "coverageSubdivisions", 2, 12),
        "minimumSamplesPerCell": natural(source, "minimumSamplesPerCell", 1, 16),
        "maximumChartQueries": natural(source, "maximumChartQueries", 1, 65536),
        "maximumSharedEdgeChannelDifference": real(source, "maximumSharedEdgeChannelDifference", 0., 1.),
        "maximumRegistrationErrorMetres": real(source, "maximumRegistrationErrorMetres", 0., 0.1),
        "maximumDepthIntervalMetres": real(source, "maximumDepthIntervalMetres", 0., 0.2),
        "maximumPixelLocalizationError": real(source, "maximumPixelLocalizationError", 0., 0.499),
        "maximumCalibratedChannelUncertainty": real(source, "maximumCalibratedChannelUncertainty", 0., 0.1),
    }
    fit = source.get("texture")
    if not isinstance(fit, dict):
        fail("invalid_hidden_patch_texture", "Require the actual owned nonuniform face-chart fit bounds")
    settings = {
        "degree": natural(fit, "degree", 2, 6),
        "maximumControlPoints": natural(fit, "maximumControlPoints", 6, 28),
        "maximumSamples": natural(fit, "maximumSamples", 6, 2_000_000),
        "minimumFitViews": natural(fit, "minimumFitViews", 2, 12),
        "minimumHeldoutViews": natural(fit, "minimumHeldoutViews", 1, 8),
        "minimumPixelsPerFacePerView": natural(fit, "minimumPixelsPerFacePerView", 3, 65_536),
        "minimumRelativePivot": real(fit, "minimumRelativePivot", 0., 0.99),
        "maximumFitChannelError": real(fit, "maximumFitChannelError", 0., 1.),
        "maximumHeldoutChannelError": real(fit, "maximumHeldoutChannelError", 0., 1.),
    }
    controls = (settings["degree"]+1)*(settings["degree"]+2)//2
    coverage = policy["coverageSubdivisions"]**2 * policy["minimumSamplesPerCell"]
    if (controls > settings["maximumControlPoints"] or max(controls, coverage, settings["minimumPixelsPerFacePerView"])
            > min(settings["maximumSamples"], policy["maximumPixelsPerView"])
            or policy["maximumCalibratedChannelUncertainty"] >= min(settings["maximumFitChannelError"], settings["maximumHeldoutChannelError"])):
        fail("invalid_hidden_patch_texture", "Require real covered chart rank and residual tolerances larger than the measurement uncertainty")
    mode = source.get("independentCoverageMode", "whole-face-per-view")
    if mode not in ("whole-face-per-view", "each-cell-across-views"):
        fail("invalid_hidden_patch_texture", "Select whole-face or per-cell independent original appearance coverage")
    if mode == "each-cell-across-views":
        settings["complementaryIndependentCoverage"] = {
            "coverageSubdivisions": policy["coverageSubdivisions"],
            "minimumSamplesPerCell": policy["minimumSamplesPerCell"],
        }
    policy["texture"] = settings

    preview = source.get("preview")
    if preview is not None:
        if not isinstance(preview, dict):
            fail("invalid_hidden_patch_texture", "Require an admitted native view when requesting editable geometry/color preview")
        policy["preview"] = {
            "maximumSubdivisions": natural(preview, "maximumSubdivisions", 1, 128),
            "maximumTriangles": natural(preview, "maximumTriangles", 1, 1_000_000),
            "maximumVertices": natural(preview, "maximumVertices", 1, 1_000_000),
            "maximumLinearColorError": real(preview, "maximumLinearColorError", 0., 1.),
            "maximumCoordinateErrorMetres": real(preview, "maximumCoordinateErrorMetres", 0., 0.1),
        }

    seen = {*geometry_roots, policy["calibrationSha256"]}
    if not assembled_body:
        seen.update(occlusion[key] for key in ("evidenceRoot", "originalDepthRoot", "sha256"))
    handles = {key for key in geometry_roots if isinstance(key,tuple) and len(key)==3}
    captures = source.get("captures")
    if not isinstance(captures, list) or not 3 <= len(captures) <= 24:
        fail("unscoped_hidden_patch_texture", "Require separately captured fit and held-out appearance originals")
    enrolled, roots, partitions = [], {}, {"fit": 0, "heldout": 0}
    total = 0

    def use_identity(name, *, root):
        if not isinstance(name, str) or not 0 < len(name) <= 256 or name in seen or root and name not in authorized:
            fail("unscoped_hidden_patch_texture", "Do not repeat or silently extend any authorized capture, original, or byte identity")
        seen.add(name)

    def enroll_handle(value):
        handle = live_handle(value)
        identity = tuple(handle[key] for key in ("namespace", "revision", "object"))
        if identity in handles:
            fail("unscoped_hidden_patch_texture", "Capture records, color and depth need distinct original handles")
        handles.add(identity)
        return handle

    for raw in captures:
        if not isinstance(raw, dict) or raw.get("partition") not in ("fit", "heldout"):
            fail("unscoped_hidden_patch_texture", "Each signed capture needs a separate exact fitting or held-out role")
        root, partition = raw.get("evidenceRoot"), raw["partition"]
        use_identity(root, root=True)
        partitions[partition] += 1
        capture = {"evidenceRoot": root, "partition": partition, "witness": enroll_handle(raw.get("witness"))}
        pin = {"partition": partition}
        for name in ("color", "depth"):
            record = raw.get(name)
            if not isinstance(record, dict):
                fail("unscoped_hidden_patch_texture", "Every appearance capture needs independently pinned RGB16 and first-hit depth originals")
            media, sha = record.get("sourceRoot"), digest(record.get("sha256"))
            use_identity(media, root=True)
            use_identity(sha, root=False)
            size = natural(record, "encodedBytes", 1, min(64 << 20, policy["maximumAggregateEncodedBytes"]))
            total += size
            pin[name] = {"sourceRoot": media, "sha256": sha, "encodedBytes": size}
            capture[name] = {**pin[name], **enroll_handle(record.get("handle"))}
        enrolled.append(capture)
        roots[root] = pin
    if (total > policy["maximumAggregateEncodedBytes"] or partitions["fit"] < settings["minimumFitViews"]
            or partitions["heldout"] < settings["minimumHeldoutViews"]):
        fail("unscoped_hidden_patch_texture", "Require actual independent capture partitions within the aggregate original byte admission")
    policy["capturePins"] = roots
    return policy, enrolled


def hidden_texture_functions(policy, capture_specs, *, capture_schema="asterion.character-hidden-patch-texture-capture/1"):
    """Read exact enrolled resources; the caller can request a view, not supply texels."""
    pin, info, read = map(V, ("texturePin", "textureInfo", "textureRead"))
    def query(handle, operation, **extra):
        return {"op": "native.query", "request": scoped_request(handle, operation=const(operation), id=get(handle, "/object"), **extra)}

    cap, target, req = map(V, ("textureCapture", "textureRecord", "textureRequest"))
    one = {
        "parameters": ["texturePin"],
        "body": L([
            ("textureInfo", G(query(pin, "resourceInfo"), "/info")),
            ("textureExtent", Require(Both(Q("eq", G(info, "/size"), G(pin, "/encodedBytes")), Q("eq", G(info, "/sha256"), G(pin, "/sha256"))),
                C(True), "exact-calibrated-original-hidden-patch-resource-before-read")),
            ("textureRead", Call("read_animation_original", pin)),
        ], Require(Both(Q("eq", G(read, "/resourcePin/sha256"), G(pin, "/sha256")),
            Q("eq", {"op": "bytes.sha256", "bytes": G(read, "/bytes")}, G(pin, "/sha256")),
            Q("eq", G(read, "/metadata/size"), G(pin, "/encodedBytes"))), G(read, "/bytes"),
            "actual-original-hidden-patch-raster-byte-pin")),
    }
    from_meta = lambda name, field: G(target, f"/native{name.title()}/{field}", C(None))
    exact_pins = [Q("eq", from_meta(name, field), G(cap, f"/{name}/{field}"))
        for name in ("color", "depth") for field in ("sourceRoot", "sha256", "encodedBytes")]
    bare_scope = [
        Q("eq", G(target, "/bareConfigurationSha256", C(None)), C(policy["bareConfigurationSha256"])),
        Q("eq", G(target, "/captureSurfaceScope", C(None)), C("observed-opaque-bare-body-first-hit")),
    ] if "bareConfigurationSha256" in policy else []
    record = {
        "parameters": ["textureCapture", "textureRequest"],
        "body": L([
            ("textureReply", query(G(cap, "/witness"), "get", kind=const("objects"), pointer=const("/payload"))),
            ("textureRecord", G(At(Require(Both(G(V("textureReply"), "/complete"), Q("eq", Len(G(V("textureReply"), "/records")), C(1))),
                G(V("textureReply"), "/records"), "exact-signed-hidden-patch-capture-record"), C(0)), "/value")),
        ], Require(Both(
            Q("eq", G(target, "/schema", C(None)), C(capture_schema)),
            Q("eq", G(target, "/evidenceRoot", C(None)), G(cap, "/evidenceRoot")),
            Q("eq", G(target, "/partition", C(None)), G(cap, "/partition")),
            Q("eq", G(target, "/characterForm", C(None)), C(policy["characterForm"])),
            Q("eq", G(target, "/registeredStateSha256", C(None)), C(policy["registeredStateSha256"])),
            Q("eq", G(target, "/nativeColor/calibrationSha256", C(None)), C(policy["calibrationSha256"])),
            Q("eq", G(target, "/frame", C(None)), G(req, "/frame")),
            Q("eq", G(target, "/component", C(None)), G(req, "/component")),
            Q("eq", G(target, "/nativeColorInput", C(None)), C(None)),
            Q("eq", G(target, "/nativeDepthInput", C(None)), C(None)),
            Q("eq", Len(G(target, "/extent")), C(2)),
            Q("ge", At(G(target, "/extent"), C(0)), C(1)), Q("ge", At(G(target, "/extent"), C(1)), C(1)),
            Q("le", Z("mul", At(G(target, "/extent"), C(0)), At(G(target, "/extent"), C(1))), C(policy["maximumPixelsPerView"])),
            *bare_scope, *exact_pins), R(record=target, capturePin=G(cap, "/witness"), color=G(cap, "/color"), depth=G(cap, "/depth")),
            "exact-scoped-hidden-patch-color-depth-capture")),
    }
    pair = V("registeredPair")
    load = {
        "parameters": ["registeredPair"],
        "body": Merge(G(pair, "/record"), R(signedCapturePin=G(pair,"/capturePin"),
            nativeColorInput=Call("completion.texture.read", G(pair, "/color")),
            nativeDepthInput=Call("completion.texture.read", G(pair, "/depth")))),
    }
    pairs = V("texturePairs")
    extent = G(V("item"), "/record/extent")
    pixels = Z("mul", At(extent, C(0)), At(extent, C(1)))
    aggregate = Fold(pairs, C(0), Z("add", V("acc"), pixels))
    call_all = {
        "parameters": ["textureRequest"],
        "body": L([
            ("texturePairs", Map(C(capture_specs), Call("completion.texture.record", V("item"), req))),
            ("textureAggregate", Require(Q("le", aggregate, C(policy["maximumAggregatePixels"])),
                C(True), "admit-all-original-hidden-patch-raster-pixels-before-reads")),
        ], Map(pairs, Call("completion.texture.load", V("item")))),
    }
    return {"completion.texture.read": one, "completion.texture.record": record,
        "completion.texture.load": load, "completion.texture.all": call_all}
