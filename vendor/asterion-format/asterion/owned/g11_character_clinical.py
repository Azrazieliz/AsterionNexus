"""Optional G11 K01 witness for an enrolled editable clinical landmark.

Uses the file-owned paired-study reader and clinical PNG export already
emitted by K01. It observes one explicitly supported correspondence, not
whole-body quality, inferred anatomy, textbook pose or artistic acceptance.
"""
from dataclasses import replace
from hashlib import sha256

from .conformance import decode_images, png_schedule, reserved
from .contracts import digest
from .g11_clean_character import _fail, _number, _sha, _token, request

_EXPORT = "export/character/clinical/png"
_READ = "character.surface.read-retained-reconstructed-semantics"
_PAIR = "independently-observed-editable-study-views"
_VISIBLE = "independently-observed-opaque-role-contribution-in-exact-study-composition"
_MIME = "image/png"


def validate_scope(clinical, mesh):
    if (not isinstance(clinical, dict) or set(clinical) != {"profileObject", "object", "peer", "feature",
            "artifact", "maximumBytes", "maximumPixels", "pair"}
            or any(not _token(clinical[key]) for key in ("profileObject", "object", "peer", "feature", "artifact", "pair"))
            or len({mesh, clinical["profileObject"], clinical["object"], clinical["peer"], clinical["feature"]}) != 5
            or any(type(clinical[key]) is not int or not 1 <= clinical[key] <= 2**31-1
                   for key in ("maximumBytes", "maximumPixels"))):
        _fail("Clinical witness needs exact separate object, study, feature and artifact selectors")


def validate_truth(truth, scope, construction):
    if (not isinstance(truth, dict) or set(truth) != {"fitOriginalSha256", "heldOutOriginalSha256", "component",
            "triangle", "fitPath", "heldOutPath", "clinicalRGBA"}
            or not all(_sha(truth[key]) for key in ("fitOriginalSha256", "heldOutOriginalSha256"))
            or truth["fitOriginalSha256"] == truth["heldOutOriginalSha256"]
            or truth["heldOutOriginalSha256"] in construction
            or not isinstance(truth["clinicalRGBA"], list) or len(truth["clinicalRGBA"]) != 4
            or any(type(c) is not int or not 0 <= c <= 255 for c in truth["clinicalRGBA"])
            or truth["clinicalRGBA"][3] != 255
            or not _token(truth["component"])
            or type(truth["triangle"]) is not int or truth["triangle"] < 0
            or any(not _token(truth[key]) or not truth[key].startswith("/") for key in ("fitPath", "heldOutPath"))):
        _fail("Clinical witness needs independently frozen fit/held-out originals and a specific 2D–3D landmark")


def _extra_requests(scope, namespace, revision):
    def get(object_id):
        return {"method": "nativeQuery", "operation": "get", "kind": "objects",
                "id": object_id, "revision": revision, "limit": 1}

    return {"clinical-profile": get(scope["profileObject"]), "clinical-native": get(scope["object"]),
            "clinical-pair": {"method": "nativeInvoke", "operation": _READ, "revision": revision,
                "inputs": {"request": {"mode": "study-view", "includeNativeGeometry": True,
                                       "studySource": {"namespace": namespace, "revision": "self", "object": scope["object"]}}}},
            "clinical-export": {"method": "nativeInvoke", "operation": _EXPORT, "revision": revision,
                "inputs": {"object": scope["object"], "format": "png", "revision": revision}}}


def requests(scope, namespace, revision):
    return {"operate": request(scope, revision), **_extra_requests(scope["clinical"], namespace, revision)}


def _receipt(record, call, namespace, revision):
    return (isinstance(record, dict) and record.get("operation") == call["method"]
            and record.get("requestDigest") == digest(call) and _sha(record.get("resultDigest"))
            and (call["method"] != "nativeInvoke" or (
                record.get("actualNativeDispatch") is True and record.get("sourceNamespace") == namespace
                and record.get("sourceRevision") == revision and record.get("nativeOperation") == call["operation"])))


def _page(value, identity, namespace, revision):
    rows = value.get("records")
    if (value.get("complete") is not True or value.get("namespace") != namespace or value.get("revision") != revision
            or not isinstance(rows, list) or len(rows) != 1 or not isinstance(rows[0], dict)
            or rows[0].get("id") != identity or not isinstance(rows[0].get("payload"), dict)):
        _fail("Exact signed clinical object was not actually reopened")
    return rows[0]


def _views(body, scope, namespace, budget):
    if not isinstance(body, dict):
        _fail("No original-bound editable clinical landmark result was retained")
    matches = body.get("matches")
    if (body.get("state") != "retained-original-bound-correspondence" or body.get("canonicalMutation") is not False
            or body.get("receiverTrainingRequired") is not False or not isinstance(matches, list) or not 1 <= len(matches) <= 64):
        _fail("No original-bound editable clinical landmark was retained by this file")
    pairs = [row for row in matches if isinstance(row, dict) and row.get("pair") == scope["pair"]]
    if len(pairs) != 1:
        _fail("Clinical equivalence requires the actual previously enrolled independent pair")
    pair = pairs[0]
    locator, encl, studies = (pair.get(k) for k in ("nativeBodyLocator", "nativeBarycentricEnclosure", "studies"))
    if (pair.get("state") != _PAIR or pair.get("feature") != scope["feature"] or pair.get("canonicalMutation") is not False
            or not isinstance(locator, dict) or not _token(locator.get("component"))
            or type(locator.get("triangle")) is not int or locator["triangle"] < 0
            or not isinstance(encl, list) or len(encl) != 3 or not isinstance(studies, dict) or set(studies) != {"fit", "heldout"}):
        _fail("An inferred or unresolved point cannot satisfy an observed clinical landmark")
    intervals = []
    for bounds in encl:
        if not isinstance(bounds, list) or len(bounds) != 2:
            _fail("Observed clinical correspondence lost native barycentric uncertainty")
        lo, hi = map(_number, bounds)
        if not 0 <= lo <= hi <= 1:
            _fail("Observed clinical correspondence lost native barycentric uncertainty")
        intervals.append((lo, hi))
    if not sum(lo for lo, _ in intervals) <= 1 <= sum(hi for _, hi in intervals):
        _fail("Observed clinical barycentric intervals have no common point in the native face")
    geometry = body.get("nativeGeometry")
    components = geometry.get("components") if isinstance(geometry, dict) else None
    if (not isinstance(components, list) or geometry.get("units") != "m"
            or geometry.get("role") != "original-bound-editable-native-body-geometry"):
        _fail("Clinical model correspondence must reopen its original-bound native body geometry")
    budget.charge(work=len(components)*32 + 512)
    chosen = [comp for comp in components if isinstance(comp, dict) and comp.get("component") == locator["component"]]
    if len(chosen) != 1:
        _fail("Clinical landmark names no actual reopened body component")
    faces, vertices = chosen[0].get("orientedTriangles"), chosen[0].get("vertices")
    if not isinstance(faces, list) or not isinstance(vertices, list) or locator["triangle"] >= len(faces):
        _fail("Clinical landmark lies outside actual editable native face incidence")
    face = faces[locator["triangle"]]
    if (not isinstance(face, list) or len(face) != 3
            or any(type(i) is not int or not 0 <= i < len(vertices) for i in face) or len(set(face)) != 3):
        _fail("Clinical landmark names malformed body triangle incidence")
    views = {}
    for role, view in studies.items():
        pin = view.get("studySource") if isinstance(view, dict) else None
        verification = view.get("verification") if isinstance(view, dict) else None
        registrations = view.get("registrationEvidence") if isinstance(view, dict) else None
        if (not isinstance(pin, dict) or pin.get("namespace") != namespace or not _sha(pin.get("revision"))
                or not _token(pin.get("object"))
                or view.get("feature") != scope["feature"] or view.get("meshFace") != locator
                or view.get("canonicalMutation") is not False or not _sha(view.get("studyNativeDigest"))
                or not _token(view.get("studyPath")) or not view["studyPath"].startswith("/")
                or not isinstance(verification, dict) or verification.get("method") != _VISIBLE
                or verification.get("complete") is not True or verification.get("sourceStudyModified") is not False
                or not isinstance(registrations, list) or len(registrations) != 1 or verification.get("checkedPatches") != 1):
            _fail("A registered editable path was not actually measured in its composed drawing")
        actual = registrations[0]
        if (not isinstance(actual, dict) or actual.get("partition") != role or not _sha(actual.get("sourceMediaSha256"))
                or not _token(actual.get("registrationEvidenceRoot")) or not _token(actual.get("evidenceRoot"))
                or actual["registrationEvidenceRoot"] == actual["evidenceRoot"]
                or not isinstance(actual.get("pixel"), list) or len(actual["pixel"]) != 2
                or any(type(i) is not int or i < 0 for i in actual["pixel"])
                or type(actual.get("radius")) is not int or actual["radius"] < 0):
            _fail("Clinical and peer drawing need actual independent registered source captures")
        views[role] = {"object": pin.get("object"), "path": view["studyPath"], "originalSha256": actual["sourceMediaSha256"],
                       "source": actual["evidenceRoot"], "registration": actual["registrationEvidenceRoot"],
                       "pixel": actual["pixel"], "radius": actual["radius"]}
    a, b = views["fit"], views["heldout"]
    if ({a["object"], b["object"]} != {scope["object"], scope["peer"]} or a["originalSha256"] == b["originalSha256"]
            or len({a["source"], a["registration"], b["source"], b["registration"]}) != 4):
        _fail("An original or registration may not substitute for the independently observed peer drawing")
    return {"views": views, "component": locator["component"], "triangle": locator["triangle"], "barycentricEnclosure": encl}


def _owned_drawing(plate, scope, budget):
    if (plate.get("units") != "px" or not _token(plate.get("frame")) or not plate.get("palette") or not plate.get("legend")
            or plate.get("resource") or plate.get("pixels") or plate.get("independent") is False
            or not (plate.get("paths") or plate.get("layers"))
            or any(type(plate.get(field)) is not int or plate[field] <= 0 for field in ("width", "height"))
            or plate["width"] * plate["height"] > scope["maximumPixels"]):
        _fail("Clinical readback needs bounded intrinsic editable drawing data, not a crop or relabelled raster")
    if not isinstance(plate.get("layers", []), list):
        _fail("Clinical drawing must preserve its actual editable layers")
    pending = list(plate.get("layers", []))
    while pending:
        budget.charge(work=64)
        layer = pending.pop()
        if not isinstance(layer, dict):
            _fail("Clinical drawing must preserve its actual editable layers")
        if any(layer.get(key) for key in ("image", "bitmap", "registeredBitmap", "registeredBitmapSource", "resource", "pixels")):
            _fail("A copied raster layer cannot qualify the independently authored clinical witness")
        if isinstance(layer.get("layers"), list):
            pending.extend(layer["layers"])
    maker = plate.get("construction")
    if isinstance(maker, dict) and maker.get("method") in ("crop", "project-3d", "render-3d"):
        _fail("A derived raster or mesh illustration is not an independent clinical study")
    if not any(isinstance(row, dict) and row.get("format") == "png" and row.get("operation") == _EXPORT
               and not row.get("resource") for row in plate.get("exports", ())):
        _fail("Clinical drawing must use its own actual signed composition exporter")


def capture(steps, scope, runner, role, artifacts, namespace, revision):
    values, receipts = {}, {}
    for name, call in _extra_requests(scope, namespace, revision).items():
        row = steps[name]
        value, proof = row["result"], row["observation"]
        # The admitted child runner already hashed the actual returned
        # response; do not duplicate large geometry or export wire trees.
        if not _receipt(proof, call, namespace, revision):
            _fail("Clinical evidence does not bind to the exact ordinary signed native operations")
        values[name], receipts[name] = value, proof
    profile = _page(values["clinical-profile"], scope["profileObject"], namespace, revision)
    domain = profile["payload"].get("data", {}).get("character", {})
    reps = domain.get("identity", {}).get("representations", {})
    if (profile.get("type") != "asterion:profile" or not isinstance(reps, dict)
            or reps.get("clinical") != scope["object"] or not _token(reps.get("canonical"))
            or reps["canonical"] == scope["object"] or scope["peer"] not in reps.values()):
        _fail("A canonical picture, copied crop or foreign object may not replace the signed clinical role")
    native_plate = _page(values["clinical-native"], scope["object"], namespace, revision)["payload"]
    _owned_drawing(native_plate, scope, runner.budget)
    measured = _views(values["clinical-pair"]["result"], scope, namespace, runner.budget)
    output = values["clinical-export"]["result"]
    artifact = output.get("artifacts")
    source = {"source": scope["object"], "revision": revision, "format": "png", "nativeStateRetained": True}
    if (output.get("construction") != source or output.get("mime") != _MIME or not isinstance(artifact, list)
            or len(artifact) != 1 or not isinstance(artifact[0], dict) or artifact[0].get("construction") != source
            or artifact[0].get("id") != output.get("resource") or artifact[0].get("mime") != _MIME):
        _fail("Clinical export bytes came from a substituted resource or revision")
    wire = artifact[0].get("bytes")
    octets = wire.get("nativeBytes") if isinstance(wire, dict) else None
    label = scope["artifact"]
    if (not isinstance(octets, list) or not 0 < len(octets) <= min(scope["maximumBytes"], runner.grant.read_bytes, runner.grant.output_bytes)
            or label in artifacts):
        _fail("Clinical export escaped its exact admitted physical artifact")
    runner.budget.charge(work=len(octets))
    if any(type(x) is not int or not 0 <= x <= 255 for x in octets):
        _fail("Clinical export wire bytes are not finite octets")
    with reserved(runner.budget, 4096 + 2 * len(octets)):
        raw = bytes(octets)
        if sha256(raw).hexdigest() != artifact[0].get("sha256"):
            _fail("Clinical export bytes differ from the actual signed drawing export")
        value = runner._capture(raw, identity=label, role=role, media_type=_MIME)
        artifacts[label] = replace(value, namespace=namespace, revision=revision)
    return {**measured, "extent": [native_plate["width"], native_plate["height"]],
            "artifact": label, "sha256": value.sha256, "size": value.size}, receipts


def observe_retained(outcome, scope, truth, measured, receipts, namespace, revision, budget):
    calls = _extra_requests(scope, namespace, revision)
    if (not isinstance(measured, dict) or not isinstance(receipts, dict) or set(receipts) != set(calls)
            or not all(_receipt(receipts[key], call, namespace, revision) for key, call in calls.items())):
        _fail("Clinical comparison has no retained exact-file operation provenance")
    seen = measured.get("views")
    if not isinstance(seen, dict) or set(seen) != {"fit", "heldout"}:
        _fail("Clinical observation lost its exact independently revisited drawings")
    for role, prefix in (("fit", "fit"), ("heldout", "heldOut")):
        row = seen.get(role)
        if (not isinstance(row, dict) or row.get("originalSha256") != truth[prefix+"OriginalSha256"]
                or row.get("path") != truth[prefix+"Path"]):
            _fail("Clinical evidence disagrees with the independently frozen original and study path")
    label = scope["artifact"]
    output = outcome.outputs.get(label)
    if (measured.get("component") != truth["component"] or measured.get("triangle") != truth["triangle"]
            or measured.get("artifact") != label or output is None or measured.get("sha256") != output.sha256
            or measured.get("size") != output.size or output.size > scope["maximumBytes"] or output.media_type != _MIME
            or (output.namespace, output.revision) != (namespace, revision)):
        _fail("Clinical artifact is not the measured signed drawing of the independently frozen body locus")
    with outcome.sources.read(output, budget) as data:
        header = png_schedule(data, budget, maximum_frames=1)
        if header["plays"] is not None or header["frames"] or [header["width"], header["height"]] != measured.get("extent"):
            _fail("Clinical native export must re-open as its own complete static canvas")
        with decode_images(data, budget, maximum_frames=1, maximum_pixels=scope["maximumPixels"]) as decoded:
            if len(decoded) != 1 or [decoded[0]["width"], decoded[0]["height"]] != measured["extent"]:
                _fail("Independent clinical decoder observed a different drawing extent")
            width, height = measured["extent"]
            rgba = decoded[0]["rgba"]
            view = next((row for row in seen.values() if row.get("object") == scope["object"]), None)
            if view is None or not isinstance(view.get("pixel"), list) or len(view["pixel"]) != 2:
                _fail("The independently read clinical canvas has no measured editable footprint")
            x, y = view["pixel"]
            r = view.get("radius")
            if (any(type(n) is not int for n in (x, y, r)) or r < 0 or not r <= x < width-r or not r <= y < height-r
                    or not isinstance(rgba, bytes) or len(rgba) != width*height*4):
                _fail("The measured editable footprint is outside the actual retained clinical canvas")
            expected = bytes(truth["clinicalRGBA"])
            for row in range(y-r, y+r+1):
                budget.charge(work=(2*r+1)*16)
                for col in range(x-r, x+r+1):
                    at = (row*width+col)*4
                    if rgba[at:at+4] != expected:
                        _fail("Physical clinical artwork does not reproduce the independent measured footprint")
            raster = decoded[0]["rgbaSha256"]
    return {**measured, "rgbaSha256": raster, "observedScopedLandmark": True,
            "inferredAnatomyQualified": False, "completeClinicalQualityEstablished": False}
