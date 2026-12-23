"""G06: exact signed measured K01 + acquired K06 original articulation in ordinary E04.

Read back an actual editable skin, independent stereo marker pixels, and the
conventional APNG. A software-reported joint transform is not accepted as a
replacement for an independently observed skinned surface.
"""
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math
from pathlib import Path
import re

from .character_reconstruction_native import METRIC_FIT, METRIC_SCENE_OPERATION, METRIC_SCENE_SCHEMA
from .conformance import NativeIndependentInstrument, rational, reserved
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator
from .native_experiments import exact_pointer
from .wp04_depth_observation import dot, projection, sub
from .wp04_finite_concurrent_qualification import _measure_markers, _numerical, _ref, _token
from .wp04_finite_hinge_qualification import PINS, SAMPLE, _positive, _sha
from .wp04_motion_fit_observation import intersect_stereo

SCHEMA = "asterion.wp04.g06-signed-skin-finite-playback/1"
BIND = "wp04SignedSkinFinitePlayback"
ADMISSION = "wp04SignedSkinFiniteAdmission"
OUTPUT = "wp04-g06-signed-skin-finite-motion"
LIVE = "skin-finite-output"
ROLES = ("producer", "character", "motion", "original", "conformance")
OBSERVABLES = ("new_rig_motion", "playback")
PROBE_SCHEMA = "asterion.native-semantic-surface-raster-probe/1"


def fail(message):
    raise OwnedFault("incomplete_worked_fixture", "G06 independent signed Character skin: " + message)


def _metric(key, mode="fixed-root"):
    scope = "root" if mode == "fixed-root" else "stationary-chain"
    return "G06/E04/signed-finite-"+scope+"-rig/" + key


def _owned(identity, pin):
    return _token(identity) and identity.startswith(pin["namespace"] + ":")


def _handle(step):
    return {key: _ref(step, "/" + key) for key in ("namespace", "revision", "lease", "lease_epoch", "generation")}


def _invoke(pin, operation, inputs):
    return {"method": "nativeInvoke", "namespace": pin["namespace"], "revision": pin["revision"], "operation": operation,
            "inputs": inputs}


def _attachment(a, pin, operation):
    return (isinstance(a, dict) and set(a) == {"method", "namespace", "revision", "manifestChunk", "policy"}
            and a["method"] == "clipAttach" and a["namespace"] == pin["namespace"] and a["revision"] == pin["revision"]
            and a["manifestChunk"] == pin["signedManifestChunk"] and isinstance(a["policy"], dict)
            and bool(a["policy"].get("activeLease")) and isinstance(a["policy"].get("bindings"), dict)
            and isinstance(a["policy"]["bindings"].get(operation), dict))


def _roots(roots, count):
    return isinstance(roots, list) and len(roots) >= count and all(map(_sha, roots)) and len(set(roots)) == len(roots)


def recipe(b):
    keys = {"sources", "character", "motion", "producer", "surfaceProbe", "originalPairs", "maximumOutputBytes",
            "maximumFrames", "maximumPixels", "maximumMarkerPixels", "maximumRayErrorMillimetres",
            "maximumPointErrorMillimetres", "maximumPixelError", "minimumTravelMillimetres"}
    bounds = {"maximumOutputBytes", "maximumFrames", "maximumPixels", "maximumMarkerPixels", "maximumRayErrorMillimetres",
              "maximumPointErrorMillimetres", "maximumPixelError", "minimumTravelMillimetres"}
    if (not isinstance(b, dict) or set(b) != keys or not all(_positive(b[k]) for k in bounds)
            or b["maximumFrames"] < 3 or b["minimumTravelMillimetres"] <= 3*b["maximumPointErrorMillimetres"]):
        fail("admit an independently bounded nonstatic capture with distinguishable physical displacement")
    sources = b["sources"]
    if (not isinstance(sources, dict) or set(sources) != set(ROLES) or any(
            not isinstance(p, dict) or set(p) != set(PINS) or not _token(p["namespace"]) or not all(_sha(p[k]) for k in PINS[1:])
            for p in sources.values()) or len({p["namespace"] for p in sources.values()}) != len(ROLES)
            or len({p["revision"] for p in sources.values()}) != len(ROLES)):
        fail("E04, K01, K06 and untouched originals each need distinct exact signed native authority")
    char, motion, prod = (b[k] for k in ("character", "motion", "producer"))
    if (not isinstance(char, dict) or set(char) != {"attachment", "profileObject", "candidateDigest", "constructionRoots"}
            or not _owned(char["profileObject"], sources["character"]) or not _sha(char["candidateDigest"])
            or not _roots(char["constructionRoots"], 2) or not _attachment(char["attachment"], sources["character"], METRIC_SCENE_OPERATION)
            or not isinstance(motion, dict)
            or set(motion)-{"mode"} != {"attachment", "profileObject", "system", "joint", "constructionRoots"}
            or motion.get("mode","fixed-root") not in ("fixed-root","stationary-world")
            or not _owned(motion["profileObject"], sources["motion"]) or not _token(motion["system"]) or not _token(motion["joint"])
            or not _roots(motion["constructionRoots"], 4) or not _attachment(motion["attachment"], sources["motion"], SAMPLE)):
        fail("ordinary producer requires exact live Character and finite original Motion grants, never inline rig data")
    if not (_binding_evaluator(char["attachment"],METRIC_SCENE_OPERATION,sources["conformance"])
            and _binding_evaluator(motion["attachment"],SAMPLE,sources["conformance"])):
        fail("the exact K01 and K06 compatibility witnesses must use the separately signed conformance file")
    fit_roots = set(char["constructionRoots"]) | set(motion["constructionRoots"])
    if (not isinstance(prod, dict) or set(prod) != {"operation", "card", "offerPath", "inputs"}
            or not _token(prod["operation"]) or not prod["operation"].startswith("produce/finite-spatial-motion/")
            or not _owned(prod["card"], sources["producer"]) or not isinstance(prod["offerPath"], str)
            or re.fullmatch(r"/actionPrompt/cooperationSlots/[0-9]{1,2}/offers/[0-9]{1,3}", prod["offerPath"]) is None):
        fail("choose the real finite-spatial production card and its exact owned K01 cooperation offer")
    inputs, probe = prod["inputs"], b["surfaceProbe"]
    if (not isinstance(inputs, dict) or set(inputs)!={"seed", "motionStartMillis", "motionDurationMillis", "view"}
            or type(inputs["motionStartMillis"]) is not int or inputs["motionStartMillis"] < 0
            or not _positive(inputs["motionDurationMillis"]) or not isinstance(inputs["view"], dict)
            or "nativeSurfacePointProbes" in inputs["view"] or "nativeStyleProjection" in inputs["view"]
            or not isinstance(probe, dict) or set(probe) != {"id", "component", "role", "triangle", "barycentric",
                                                           "maximumPixelDepthErrorMetres"}
            or not all(_token(probe[k]) for k in ("id", "component", "role")) or type(probe["triangle"]) is not int
            or probe["triangle"] < 0 or not _numerical(probe["barycentric"], 3)
            or any(not 0<x<1 for x in probe["barycentric"]) or abs(sum(probe["barycentric"])-1)>1e-12
            or not _numerical([probe["maximumPixelDepthErrorMetres"]], 1) or probe["maximumPixelDepthErrorMetres"] <= 0):
        fail("the actual renderer must observe one exact physical semantic material point in its measured viewport")
    producer = sources["producer"]
    offer = {**_handle("attach-character"), "binding": _ref("prepare", prod["offerPath"]+"/binding"),
             "operation": _ref("prepare", prod["offerPath"]+"/operation")}
    params = {**inputs, "nativeCharacterScene": offer, "finiteMotionSource": _handle("attach-motion"),
              "additionalFiniteMotionSources": [], "motionSystem": motion["system"], "motionComponent": motion["joint"],
              "outputFormat": "apng", "playback": "once", "revision": producer["revision"],
              "view": {**inputs["view"], "nativeSurfacePointProbes": [{"schema": PROBE_SCHEMA, **probe}],
                       "includeActualMaterialCoordinates": True}}
    call = _invoke(producer, prod["operation"], params)
    steps = [
        {"id": "character-profile", "file": "character", "request": {"method": "nativeQuery", "operation": "get", "kind": "objects",
            "id": char["profileObject"], "limit": 1}},
        {"id": "motion-profile", "file": "motion", "request": {"method": "nativeQuery", "operation": "get", "kind": "objects",
            "id": motion["profileObject"], "limit": 1}},
        {"id": "exact-skin", "file": "character", "request": _invoke(sources["character"], METRIC_SCENE_OPERATION,
            {"request": {"candidateDigest": char["candidateDigest"]}})},
        {"id": "attach-character", "file": "producer", "request": deepcopy(char["attachment"])},
        {"id": "attach-motion", "file": "producer", "request": deepcopy(motion["attachment"])},
        {"id": "prepare", "file": "producer", "request": {"method": "derivativeAction", "operation": "prepare",
            "object": prod["card"], "action": "produce", "namespace": producer["namespace"], "revision": producer["revision"]}},
        {"id": "playback", "file": "producer", "request": call, "artifacts": [{"id": LIVE, "kind": "inline-codec",
            "pointer": "/result/artifacts/0", "mediaTypes": ["image/apng"], "maximumBytes": b["maximumOutputBytes"]}]},
        {"id": "exact-motion", "file": "motion", "request": _invoke(sources["motion"], SAMPLE,
            {"system": motion["system"], "times": _ref("playback", "/result/objects/1/payload/sourceTimes")})},
        {"id": "reroute-to-root-object", "file": "producer", "request": {**call, "inputs": {**params,
            "motionComponent": probe["component"]}}, "expectedError": "E_ASSERT"},
        {"id": "unlicensed-repeat", "file": "producer", "request": {**call, "inputs": {**params, "playback": "repeat"}}, "expectedError": "E_ASSERT"},
    ]
    if probe["component"] == motion["joint"]:
        fail("negative control must select the real different body component, not alias the signed root joint")
    readers = {LIVE: {"mediaTypes": ["image/apng"], "maximumBytes": b["maximumOutputBytes"],
                     "maximumPixels": b["maximumPixels"], "maximumFrames": b["maximumFrames"]}}
    pairs = b["originalPairs"]
    if not isinstance(pairs, list) or not 3 <= len(pairs) <= min(16, b["maximumFrames"]):
        fail("enroll multiple untouched original stereo pairs across actual playback")
    objects, roots, hashes = set(), set(), set()
    frame, time = -1, Fraction(-1)
    original_schema = "asterion.wp04.signed-independent-rig-camera/1"
    for i, pair in enumerate(pairs):
        if (not isinstance(pair, dict) or set(pair) != {"frame", "clock", "views"} or type(pair["frame"]) is not int
                or not frame < pair["frame"] < b["maximumFrames"] or rational(pair["clock"]) <= time
                or not isinstance(pair["views"], list) or len(pair["views"]) != 2):
            fail("every independent stereo pair must have one exact increasing native presentation clock")
        frame, time = pair["frame"], rational(pair["clock"])
        for j, view in enumerate(pair["views"]):
            if (not isinstance(view, dict) or set(view)!={"object", "sha256", "maximumBytes", "capture"}
                    or not _owned(view["object"], sources["original"]) or view["object"] in objects
                    or not _sha(view["sha256"]) or view["sha256"] in hashes or view["sha256"] in fit_roots
                    or not _positive(view["maximumBytes"])):
                fail("an independently owned calibration cannot replace actual separately pinned original PNGs")
            capture = view["capture"]
            if (not isinstance(capture, dict) or set(capture)!={"schema", "root", "lineage", "camera", "projection", "clock", "sha256", "markerRGBA"}
                    or capture["schema"] != original_schema or capture["sha256"] != view["sha256"]
                    or rational(capture["clock"]) != time or not _sha(capture["root"]) or capture["root"] in fit_roots|roots
                    or not _roots(capture["lineage"], 1) or fit_roots.intersection(capture["lineage"])
                    or not _token(capture["camera"]) or not isinstance(capture["markerRGBA"], list) or len(capture["markerRGBA"]) != 4
                    or capture["markerRGBA"][3] != 255 or any(type(v) is not int or not 0<=v<=255 for v in capture["markerRGBA"])):
                fail("original evidence must bind untouched signed media, source lineage, calibrated camera and physical clock")
            projection(capture["projection"])
            objects.add(view["object"]); hashes.add(view["sha256"]); roots.add(capture["root"])
            name = f"skin-original-{i}-{j}"
            readers[name] = {"mediaTypes": ["image/png"], "maximumBytes": view["maximumBytes"],
                             "maximumPixels": b["maximumPixels"], "maximumFrames": 1}
            steps.append({"id": name, "file": "original", "request": {"method": "nativeQuery", "operation": "get", "kind": "objects",
                "id": view["object"], "limit": 1}, "artifacts": [{"id": name, "pointer": "/records/0/payload"}]})
        if pair["views"][0]["capture"]["camera"] == pair["views"][1]["capture"]["camera"]:
            fail("both independent original views cannot be from the same camera")
    start = Fraction(inputs["motionStartMillis"], 1000)
    times = [start+rational(pair["clock"]) for pair in pairs]
    steps.insert(8, {"id": "off-knot-motion", "file": "motion", "request": _invoke(sources["motion"], SAMPLE,
        {"system": motion["system"], "times": [{"numerator": t.numerator, "denominator": t.denominator} for t in times]})})
    if pairs[0]["frame"] != 0 or rational(pairs[0]["clock"]) != 0 or hashes.intersection(roots):
        fail("independent original cohort must include the first frame and carry distinct evidence roots and raw content")
    request = {"wp04Qualification": SCHEMA, BIND: deepcopy(b),
               "experiments": {"candidate": {"schema": "asterion.native-experiment/1", "immutableReceivers": list(ROLES), "steps": steps}},
               "outputObservations": {"candidate": readers}}
    return request, {"rawOriginalHashes": sorted(hashes), "samples": len(pairs), "minimumOffKnot": 1,
                     "pointErrorMicrometres": b["maximumPointErrorMillimetres"]*1000,
                     "minimumTravelMicrometres": b["minimumTravelMillimetres"]*1000,
                     "pixelErrorMilliPixels": b["maximumPixelError"]*1000}


def validate_host(session, binding):
    files, sources = session.files, binding["sources"]
    if session.primary != "producer" or set(files) != set(sources) or any(
            files[role].profile != profile for role, profile in (("producer", "E04"), ("character", "K01"), ("motion", "K06"))):
        fail("real native hosts must match signed K01, K06 and ordinary E04")
    paths = {role: file.path.resolve(strict=True) for role, file in files.items()}
    if len(set(paths.values())) != len(files) or files["original"].profile == "E09":
        fail("immutable originals, Motion, and Character must not alias each other or the receiver")
    for role, file in files.items():
        options = session.options[role]
        if ((file.namespace, file.revision) != (sources[role]["namespace"], sources[role]["revision"])
                or file.operation_capabilities or any(options.get(k) for k in ("construct", "signingKeyFile", "publication", "taskRuntime"))
                or (role != "producer" and (file.allowed_effects or options.get("edit") or options.get("dependencies")))):
            fail("no construction, training, publication or write authority may be mounted in the independent replay")
    dependencies = session.options["producer"].get("dependencies")
    if (files["producer"].allowed_effects != frozenset({"clipAttach"}) or not isinstance(dependencies, list) or len(dependencies) != 3
            or any(not isinstance(dep, dict) or not _token(dep.get("path")) for dep in dependencies)
            or {(Path(dep["path"]).resolve(strict=True), dep.get("revision")) for dep in dependencies}
            != {(paths[role], files[role].revision) for role in ("character", "motion", "conformance")}):
        fail("E04 may mount signed Character, Motion and their independent conformance authority, never the original evaluation cameras")


def _construction(native):
    result = native["steps"]["playback"]["result"]["result"]
    rows = [row for row in result["objects"] if row["type"] == "owned:E04-construction" and row["id"] == result["construction"]]
    if len(rows) != 1:
        fail("actual ordinary producer must retain the exact native editable skinned scene")
    return rows[0]["payload"]


def _probe(construction, index, spec):
    if not 0 <= index < len(construction["renderMetadata"]):
        fail("complete renderer metadata misses a measured actual phase")
    frame = construction["renderMetadata"][index]
    observations = frame.get("sampledSurfacePointObservation")
    points = observations.get("points", ()) if isinstance(observations, dict) else ()
    selected = [point for point in points if point.get("id") == spec["id"]]
    if len(selected) != 1:
        fail("the actual native renderer did not observe the selected original semantic surface")
    return selected[0]


def frame_projection(b, budget, native):
    construction = _construction(native)
    selected = {row["frame"]: (row["views"][0]["capture"]["markerRGBA"], _probe(construction, row["frame"], b["surfaceProbe"])["pixel"])
                for row in b["originalPairs"]}
    colors = {f"skin-original-{i}-{j}": view["capture"]["markerRGBA"]
              for i, pair in enumerate(b["originalPairs"]) for j, view in enumerate(pair["views"])}

    @contextmanager
    def open_projection(identity):
        with reserved(budget, 4096 + 512 * (len(selected)+len(colors))):
            def capture(index, frame):
                budget.charge(work=64)
                result = {k: v for k, v in frame.items() if k != "rgba"}
                if identity != LIVE or index in selected:
                    color, pixel = selected[index] if identity == LIVE else (colors[identity], None)
                    result["markerMoments"], = _measure_markers(frame, (bytes(color),), b["maximumMarkerPixels"], budget)
                    if identity == LIVE:
                        width, height = frame["width"], frame["height"]
                        if (not isinstance(pixel, list) or len(pixel) != 2 or any(type(v) is not int for v in pixel)
                                or not 0<=pixel[0]<width or not 0<=pixel[1]<height):
                            fail("rendered semantic probe is not independently sampleable in the actual APNG")
                        at = 4*(pixel[1]*width+pixel[0])
                        result["posedSurfacePixel"] = list(frame["rgba"][at:at+4])
                return result
            yield capture

    return lambda identity,_: open_projection(identity)


def _center(frame, cap):
    m = frame.get("markerMoments")
    if (not isinstance(m, list) or len(m)!=3 or any(type(v) is not int for v in m) or not 0<m[0]<=cap
            or not 0<=m[1]<=m[0]*(frame["width"]-1) or not 0<=m[2]<=m[0]*(frame["height"]-1)):
        fail("independent APNG/stereo reader did not produce bounded actual opaque-marker pixel evidence")
    n, x, y = m
    return Fraction(x,n), Fraction(y,n)


def _quat(axis, angle):
    if not _numerical(axis, 3) or not _numerical([angle], 1) or math.hypot(*axis) <= 1e-12:
        fail("actual native pose axis and angle must be physically valid")
    r = math.sin(angle/2)/math.hypot(*axis)
    return [*(a*r for a in axis), math.cos(angle/2)]


def _rotate(q, p):
    if not _numerical(q, 4) or math.hypot(*q) <= 1e-12:
        fail("retained native rig contains a degenerate rotation")
    x, y, z, w = (v/math.hypot(*q) for v in q)
    a, b, c = p
    tx, ty, tz = 2*(y*c-z*b), 2*(z*a-x*c), 2*(x*b-y*a)
    return a+w*tx+y*tz-z*ty, b+w*ty+z*tx-x*tz, c+w*tz+x*ty-y*tx



def _stationary_world_binding(scene, driven, domain, budget):
    """Independently map the unchanged rigid parent frame into the measured world."""
    joints = scene["joints"]
    with reserved(budget,4096+256*len(joints)):
        names = {row["id"]: i for i,row in enumerate(joints)}
        if len(names)!=len(joints):
            fail("stationary world frame cannot guess the owner of a duplicated joint id")
        row = joints[driven]
        pivot,axis = row.get("translation",[0,0,0]),row["axis"]
        if not _numerical(pivot,3) or not _numerical(axis,3) or not _numerical(domain["pivot"],3) or not _numerical(domain["axis"],3):
            fail("stationary world hinge frame needs finite source-local and source-world coordinates")
        parent = row.get("parent")
        seen, nonidentity = {driven}, False
        while parent is not None:
            budget.charge(work=384)
            i = names.get(parent,-1) if isinstance(parent,str) else parent
            if type(i) is not int or not 0<=i<len(joints) or i in seen:
                fail("the original stationary parent chain is dangling or cyclic")
            seen.add(i)
            row = joints[i]
            offset = row.get("translation",[0,0,0])
            if not _numerical(offset,3) or row.get("scale",[1,1,1]) != [1,1,1]:
                fail("measured world hinge requires an unchanged rigid parent chain")
            orientation = row.get("rotation")
            if orientation is None:
                orientation = _quat(row["axis"],row["angle"]) if "angle" in row else [0,0,0,1]
            axis = _rotate(orientation,axis)
            pivot = [a+b for a,b in zip(_rotate(orientation,pivot),offset,strict=True)]
            nonidentity |= (math.hypot(*offset)>1e-6 or
                min(math.dist(orientation,[0,0,0,1]),math.dist(orientation,[0,0,0,-1]))>1e-6)
            parent = row.get("parent")
        maximum = domain.get("maximumPivotErrorMetres")
        if (len(seen)<2 or not nonidentity or not _numerical([maximum],1) or maximum<=0
                or math.dist(pivot,domain["pivot"])>maximum or max(abs(a-z) for a,z in zip(axis,domain["axis"],strict=True))>1e-8):
            fail("real stationary-world signed hinge must independently resolve through a nontrivial retained parent transform")

def _desired_angle(row, root, reference):
    if row["state"] != "supported-finite-observation" or not _numerical(row["value"],1):
        fail("interpolated skin must be grounded in genuine observed finite source support")
    angle = root.get("angle", 0) + row["value"][0] - reference
    limits = root["limits"]
    if not _numerical(limits,2) or not limits[0] <= angle <= limits[1]:
        fail("observed actuation must stay within the original signed joint limits")
    return angle


def _skin_corners(scene, part, indices, root_index, angle, budget, *, orientation_overrides=None, exclude_index=None):
    """Independently apply inverse binds and retained local transforms to real vertex blends."""
    orientation_overrides = orientation_overrides or {}
    joints, inverse = scene["joints"], scene["inverse_bind_matrices"]
    if len(inverse) != len(joints) or scene["matrixConvention"] != "row-major" or part.get("morphWeights") or part.get("morph_weights"):
        fail("independent skin cohort requires the exact affine copied bind roster without extra unobserved morphs")
    by_name = {joint["id"]: i for i, joint in enumerate(joints)}
    if len(by_name)!=len(joints):
        fail("retain exact unique joint identities in the skin")
    chains = {}
    points = []
    observed_root_used = False
    with reserved(budget, 4096+512*len(joints)):
        for vertex in indices:
            if type(vertex) is not int or not 0<=vertex<len(part["vertices"]):
                fail("physical semantic triangle must name actual skinned vertices")
            p, ws, inds = (part[field][vertex] for field in ("vertices", "weights", "joint_indices"))
            if (not _numerical(p,3) or not _numerical(ws,len(inds)) or not ws or any(w<0 for w in ws)
                    or abs(sum(ws)-1)>1e-5 or any(type(i) is not int or not 0<=i<len(joints) for i in inds)):
                fail("the actual semantic point has no valid retained normalized skin influences")
            out = [0.,0.,0.]
            for j, w in zip(inds, ws, strict=True):
                budget.charge(work=256)
                if w == 0:
                    continue
                chain = chains.get(j)
                if chain is None:
                    chain, seen, child = [], set(), j
                    while child is not None:
                        budget.charge(work=256)
                        if type(child) is not int or not 0<=child<len(joints) or child in seen:
                            fail("independent skin hierarchy is cyclic or has a dangling parent")
                        seen.add(child); joint = joints[child]
                        t, s = joint.get("translation",[0,0,0]), joint.get("scale",[1,1,1])
                        if not _numerical(t,3) or not _numerical(s,3):
                            fail("signed joint must supply a finite local transform")
                        raw = joint.get("rotation")
                        q = (orientation_overrides[child] if child in orientation_overrides else
                             _quat(joint["axis"],angle) if child == root_index else raw if raw is not None else
                             _quat(joint["axis"],joint["angle"]) if joint.get("angle") is not None else [0,0,0,1])
                        chain.append((child,t,s,q))
                        parent = joint.get("parent")
                        child = by_name.get(parent, -1) if isinstance(parent,str) else parent
                    # Keep no joint/vertex cross-product cache: at most this
                    # single traversed chain is temporary and the source is
                    # already retained. Shared rooted paths need no refit.
                    chains.clear()
                    chains[j] = chain
                if exclude_index is not None and any(index == exclude_index for index,*_ in chain):
                    fail("parent-only control surface has a positive influence from the selected child")
                observed_root_used |= any(index == root_index for index,*_ in chain)
                bind = inverse[j]
                if (not isinstance(bind,list) or len(bind)!=4 or any(not _numerical(row,4) for row in bind)
                        or bind[3] != [0,0,0,1]):
                    fail("exact signed inverse-bind transform must be affine row-major")
                q = [sum(a*b for a,b in zip(row,(*p,1),strict=True)) for row in bind[:3]]
                for _, t, s, rotate in chain:
                    budget.charge(work=128)
                    q = [a+b for a,b in zip(_rotate(rotate, [a*b for a,b in zip(q,s,strict=True)]), t, strict=True)]
                for k, value in enumerate(q):
                    out[k] += w*value/sum(ws)
            points.append(out)
    if not observed_root_used:
        fail("the semantic point does not use any positively weighted joint under the preserved root")
    return points


def observe(native, records, budget, b):
    sources = b["sources"]
    before, after = native["receiversBefore"], native["receiversAfter"]
    if set(before)!=set(sources) or before!=after or any(before[role]["authority"]!="authorized-for-observation"
            or before[role]["materialized"] is not True or any(before[role][k]!=pin[k] for k in PINS) for role,pin in sources.items()):
        fail("all genuine signed native receivers and protected evidence must remain unchanged")
    steps = native["steps"]
    char, motion, prod, probe = (b[k] for k in ("character", "motion", "producer", "surfaceProbe"))
    for role, fit in (("character",METRIC_FIT),("motion",motion["system"])):
        actual, = steps[role+"-profile"]["result"]["records"]
        if actual["id"]!=b[role]["profileObject"] or actual["type"]!="asterion:profile":
            fail("actual portable source profile differs from its signed reconstruction selection")
        reconstruct = actual["payload"]["data"]["knowledgeReconstruction"]
        if (reconstruct["state"]!="fitted-unaccepted-native-knowledge"
                or sorted(reconstruct["sourceScopes"][fit]["sourceRoots"])!=sorted(b[role]["constructionRoots"])):
            fail("independent stereo captures must remain disjoint from the real K01/K06 construction source scopes")
    skin_reply = steps["exact-skin"]["result"]
    skin, source = skin_reply["result"], skin_reply["result"]["spatialSceneSource"]
    observed_offer = exact_pointer(steps["prepare"]["result"], prod["offerPath"])
    construction = _construction(native)
    scene = construction["scene"]
    retained = construction["characterSource"]
    if (retained!=scene["nativeCharacterSource"] or observed_offer["operation"]!=METRIC_SCENE_OPERATION
            or retained["providerOperation"]!=METRIC_SCENE_OPERATION or retained["providerMechanism"]!=skin_reply["mechanism"]
            or not all(retained[key]==sources["character"][key] for key in ("namespace","revision"))
            or not all(skin_reply[key]==sources["character"][key] for key in ("namespace","revision"))
            or source["schema"]!=METRIC_SCENE_SCHEMA or retained["candidateDigest"]!=char["candidateDigest"]
            or source["candidateDigest"]!=char["candidateDigest"] or retained["object"]!=source["handle"]["object"]
            or retained["bindingGeometryDigest"]!=skin["bindingGeometryDigest"] or retained["rigCatalogDigest"]!=skin["rigCatalogDigest"]
            or retained["receiverTrainingRequired"] is not False or skin["canonicalMutation"] is not False
            or scene["componentCoordinates"]!="bind-world" or scene["skinConvention"]!="world-joint-times-inverse-bind"
            or any(scene[k]!=skin["nativeMesh"][k] for k in ("components","joints","inverse_bind_matrices","matrixConvention","frame"))):
        fail("the actual renderer must keep the original K01-signed skin, geometry and hierarchy without adaptation")
    timeline = scene["timeline"]
    lane, = timeline["channels"]
    pin, = timeline["sourcePins"]
    track, = construction["cooperatingFiniteMotions"]
    target = {"kind": "joint", "id": motion["joint"]}
    mode = motion.get("mode","fixed-root")
    stationary = mode=="stationary-world"
    kind = "kinematic-stationary-chain-joint-hinge" if stationary else "kinematic-fixed-root-joint-hinge"
    native_binding = "observed-stationary-joint-skin" if stationary else "observed-root-joint-skin"
    actual_motion = steps["exact-motion"]["result"]
    off_knot = steps["off-knot-motion"]["result"]
    law = actual_motion["result"]
    prefix = {k: sources["motion"][k] for k in ("namespace","revision")}
    authored_pin = {**prefix, "operation": SAMPLE, "system": motion["system"]}
    if (pin != authored_pin or construction["sourcePins"] != [pin] or construction["characterSource"] is None
            or construction["motionInterpretation"]!=kind
            or track != {"source": pin, "component": None, "target": target, "kind": kind}
            or lane["target"]!=target or lane["nativeBinding"]!=native_binding or lane["path"]!="rotation"
            or lane["interpolation"]!="LINEAR" or construction["measuredFiniteMotion"]!=law
            or timeline["periodic"] is not False or timeline["duplicateEndpointFrame"] is not False
            or construction["playback"]["repeat"] is not False or construction["collisionClaimed"] is not False
            or any(actual_motion[k]!=v or off_knot[k]!=v for k,v in prefix.items())
            or any(law[k]!=off_knot["result"][k] for k in ("system","domain","frame","units","wrap","state","supportedSegments"))
            or law["system"]!=motion["system"] or law["frame"]!=scene["frame"] or law["wrap"] is not False
            or law["state"]!="native-finite-observation" or law["receiverModified"] is not False
            or law["domain"]["quantity"]!="joint-hinge-angle" or law["domain"]["joint"]!=motion["joint"]):
        fail("an arbitrary object animation cannot substitute the original root articulation")
    if any(not steps[key]["observation"].get("actualNativeDispatch") for key in ("reroute-to-root-object","unlicensed-repeat")):
        fail("actual ordinary E04 must reject changing the observed root into an unrelated object or repeating a finite source")
    root_index, = (i for i,joint in enumerate(scene["joints"]) if joint["id"]==motion["joint"])
    root = scene["joints"][root_index]
    domain = law["domain"]
    if root.get("rotation") is not None:
        fail("the original native joint must retain its exact authored angle/axis law")
    if stationary:
        _stationary_world_binding(scene,root_index,domain,budget)
    elif root.get("parent") is not None or math.dist(root["axis"],domain["axis"])>1e-8 or root["translation"]!=domain["pivot"]:
        fail("actual acquired root hinge pivot and direction must match the preserved Character hierarchy")
    reference = domain["referenceAngleRadians"]
    if not _numerical([reference],1):
        fail("signed root actuation must retain its physical reference angle")
    start = Fraction(prod["inputs"]["motionStartMillis"],1000)
    span = Fraction(prod["inputs"]["motionDurationMillis"],1000)
    knots = tuple(map(rational,construction["sourceTimes"]))
    relative = tuple(knot-start for knot in knots)
    if (not knots or relative[0]!=0 or relative[-1]!=span or rational(timeline["duration"])!=span
            or any(a>=z for a,z in zip(knots,knots[1:]))
            or relative!=tuple(map(rational,timeline["times"]))
            or knots!=tuple(rational(row["time"]) for row in law["samples"])
            or len(lane["samples"])!=len(knots)):
        fail("actual native playback must preserve every separately queried physical source knot")
    previous = None
    for sample, row in zip(lane["samples"], law["samples"], strict=True):
        budget.charge(work=256)
        angle = _desired_angle(row,root,reference)
        q = _quat(root["axis"],angle)
        if (previous is not None and abs(angle-previous)>=math.pi) or not _numerical(sample,4) or min(
                math.dist(sample,q),math.dist(sample,[-v for v in q]))>1e-8:
            fail("actual unwrapped arc cannot be replaced by a lossy or incorrect editable quaternion lane")
        previous=angle
    artifact = records[LIVE]["decoded"]
    images = artifact["frames"]
    clocks = tuple(map(rational,construction["samples"]))
    durations = tuple(map(rational,construction["durations"]))
    if artifact["envelope"]["plays"]!=1 or len(images)!=len(clocks) or len(images)!=len(durations):
        fail("conventional independent APNG must preserve the complete native once-only presentation")
    t = Fraction(0)
    for clock, delay, image in zip(clocks,durations,images,strict=True):
        budget.charge(work=16)
        if t!=clock or delay<=0 or delay!=rational(image["duration"]):
            fail("real conventional playback has drifted away from the unchanged signed pose clock")
        t += delay
    if t!=span or b["originalPairs"][-1]["frame"]!=len(images)-1:
        fail("the independent original witness cohort must cover both ends of actual conventional presentation")
    component, = (row for row in scene["components"] if row["id"]==probe["component"])
    indices = component["triangles"][probe["triangle"]]
    max_error = Fraction(b["maximumPointErrorMillimetres"],1000)
    raw_hashes, points = [], []
    off_grid, point_error, pixel_error = 0, 0., Fraction(0)
    for i, (observation, row) in enumerate(zip(b["originalPairs"],off_knot["result"]["samples"],strict=True)):
        index = observation["frame"]
        if rational(observation["clock"])!=clocks[index] or rational(row["time"])!=start+clocks[index]:
            fail("original stereo, raw K06 held-out-time sampling and native APNG must share the exact clock")
        off_grid += clocks[index] not in relative
        angle = _desired_angle(row,root,reference)
        actual = _probe(construction,index,probe)
        display = images[index]
        if (actual["state"]!="observed-target-raster-fragment" or actual["component"]!=probe["component"]
                or actual["triangle"]!=probe["triangle"] or actual["role"]!=probe["role"] or actual["barycentric"]!=probe["barycentric"]
                or actual["orientedVertexIndices"]!=indices or actual["winningFace"]["component"]!=probe["component"]
                or actual["winningFace"]["triangle"]!=probe["triangle"] or actual["winningFragmentOpacity8Bit"]!=255
                or actual["actualRgba"]!=display["posedSurfacePixel"] or actual["actualRgba"]!=observation["views"][0]["capture"]["markerRGBA"]):
            fail("actual APNG sample must reopen the originally selected visible indexed skin fragment, not an occluder")
        corners = _skin_corners(scene,component,indices,root_index,angle,budget)
        surface = [sum(w*corner[k] for w,corner in zip(probe["barycentric"],corners,strict=True)) for k in range(3)]
        corners_actual = actual["orientedPosedWorldCornersMetres"]
        if (not isinstance(corners_actual,list) or len(corners_actual)!=3 or not all(_numerical(c,3) for c in corners_actual)
                or not _numerical(actual["worldPositionMetres"],3)
                or max(math.dist(c,z) for c,z in zip(corners,corners_actual,strict=True))>max_error
                or math.dist(surface,actual["worldPositionMetres"])>max_error):
            fail("actual rendered skin must agree with independent evaluation of weighted real joint hierarchy and inverse binds")
        rays = []
        for j, witness in enumerate(observation["views"]):
            name = f"skin-original-{i}-{j}"
            raw, = steps[name]["result"]["records"]
            record, capture = records[name], witness["capture"]
            if raw["id"]!=witness["object"] or raw["payload"].get("capture")!=capture or record["sha256"]!=witness["sha256"]:
                fail("unaltered actual original calibration, lineage and capture digest must agree with the sealed case")
            image, = record["decoded"]["frames"]
            center = _center(image,b["maximumMarkerPixels"])
            if j==0:
                if (display["width"],display["height"])!=(image["width"],image["height"]):
                    fail("single direct output viewport must match the independent primary original chart")
                published = _center(display,b["maximumMarkerPixels"])
                pixel_error = max(pixel_error,max(abs(a-z) for a,z in zip(center,published,strict=True)))
            origin, inv, _ = projection(capture["projection"])
            # Calibrations are in the pixel-centre chart; raster samples occupy
            # integer-indexed cells, so use centroid coordinates plus half.
            rays.append((origin,inv((center[0]+Fraction(1,2),center[1]+Fraction(1,2),1))))
            raw_hashes.append(record["sha256"])
        o,d = rays[0]; p,e = rays[1]
        baseline = sub(o,p)
        if dot(baseline,baseline) <= Fraction(1,10_000) or dot(d,d)*dot(e,e)-dot(d,e)**2 <= dot(d,d)*dot(e,e)*Fraction(1,10_000):
            fail("independent stereo does not have a resolvable calibrated baseline")
        expected = intersect_stereo(*rays,Fraction(b["maximumRayErrorMillimetres"],1000))
        point_error = max(point_error,math.dist(surface,expected),math.dist(actual["worldPositionMetres"],expected))
        points.append(expected)
    travel = max(math.dist(a,z) for a in points for z in points)
    return {"rawOriginalHashes": sorted(raw_hashes), "samples": len(points), "offKnot": off_grid,
            "pointErrorMicrometres": math.ceil(point_error*1_000_000), "travelMicrometres": math.floor(travel*1_000_000),
            "pixelErrorMilliPixels": math.ceil(pixel_error*1000)}


def compile_finite_rig(*, binding, owner_policy, max_input_bytes):
    request, limits = recipe(binding)
    checks = {
        "new_rig_motion": [
            {"actual": "/rawOriginalHashes", "truth": "/rawOriginalHashes", "relation": "exact-set"},
            {"actual": "/samples", "truth": "/samples", "relation": "equal"},
            {"actual": "/offKnot", "truth": "/minimumOffKnot", "relation": "greater-or-equal"},
            {"actual": "/pointErrorMicrometres", "truth": "/pointErrorMicrometres", "relation": "less-or-equal"},
            {"actual": "/travelMicrometres", "truth": "/minimumTravelMicrometres", "relation": "greater-or-equal"},
        ],
        "playback": [
            {"actual": "/rawOriginalHashes", "truth": "/rawOriginalHashes", "relation": "exact-set"},
            {"actual": "/samples", "truth": "/samples", "relation": "equal"},
            {"actual": "/pixelErrorMilliPixels", "truth": "/pixelErrorMilliPixels", "relation": "less-or-equal"},
        ],
    }
    instruments = []
    mode = binding["motion"].get("mode","fixed-root")
    for key in OBSERVABLES:
        metric = _metric(key,mode)
        instrument = {"operation": "evaluation.measure/"+metric, "export_policy": deepcopy(owner_policy), "max_input_bytes": max_input_bytes,
            "specification": {"schema": "asterion.independent-measurement/1", "metric": metric, "measure": "assertions", "kind": "exact",
                "actual": "/conventional/"+OUTPUT, "truth": "/"+ADMISSION, "maximumElements": 4096, "maximumChecks": len(checks[key]),
                "maximumLoss": 0, "checks": checks[key],
                "observationScope": "Signed K01 skin and separately acquired native K06 "+("root" if mode=="fixed-root" else mode)
                +" articulation at actual held-out stereo and APNG samples."}}
        compile_instrument(instrument)
        instruments.append(instrument)
    return {"schema": SCHEMA, "request": request, "truth": {BIND: deepcopy(binding), ADMISSION: limits}, "independent_measurements": instruments}


def _scope(frozen,mode):
    return (frozen.get("profile") == "E04" and frozen.get("gate") == "G06" and frozen.get("fixtures") == []
            and frozen.get("observables") == list(OBSERVABLES) and set(frozen.get("instruments",{})) == set(OBSERVABLES)
            and all(frozen["instruments"][key].get("identity") == _metric(key,mode) for key in OBSERVABLES))


def validate_request(request, frozen, truth):
    binding = request.get(BIND)
    if binding is None:
        if request.get("wp04Qualification") == SCHEMA or BIND in truth:
            fail("retain the original signed owner and untouched physical observation allocation")
        return None
    expected, admission = recipe(binding)
    if (not _scope(frozen,binding["motion"].get("mode","fixed-root")) or binding != truth.get(BIND) or admission != truth.get(ADMISSION)
            or any(request.get(k) != v for k,v in expected.items())):
        fail("trial must run the same real producer, sources and independent captured original allocation")
    return binding


def seal(compiled, *, identity, evidence, independent_group, stratum, annex_clauses, instruments, budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request

    mode = compiled["truth"][BIND]["motion"].get("mode","fixed-root")
    if (compiled["schema"]!=SCHEMA or set(instruments)!={_metric(k,mode) for k in OBSERVABLES}
            or any(not isinstance(i,NativeIndependentInstrument) or i.metric!=k for k,i in instruments.items())
            or not all(map(_token,(identity,evidence,independent_group,stratum)))):
        fail("all specific exact independently owned and reopened instruments must be selected")
    task = {"identity":identity, "evidence":evidence, "independent_group":independent_group, "stratum":stratum, "profile":"E04",
            "request":seal_verified_wp04_request(compiled,instruments,budget), "truth":compiled["truth"]}
    row = {k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    frozen = {key:{"identity":i.metric,"owner":i.owner,"revision":i.revision,"kind":"exact"}
              for key,i in ((key,instruments[_metric(key,mode)]) for key in OBSERVABLES)}
    row.update(gate="G06",fixtures=[],observables=list(OBSERVABLES),annexClauses=list(annex_clauses),instruments=frozen,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def measurement_input(task, frozen, observed):
    item = observed.conventional.get(OUTPUT)
    mode = task["truth"][BIND]["motion"].get("mode","fixed-root")
    if task["request"].get("wp04Qualification") != SCHEMA or not _scope(frozen,mode) or not isinstance(item,dict):
        fail("actual finite root-skin measurements must not stand in for all of G06")
    return {**task,"truth":{ADMISSION:task["truth"][ADMISSION]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}}, replace(
        observed,native_state={k:observed.native_state[k] for k in ("files","receiversBefore","receiversAfter")},
        receipts=[],conventional={OUTPUT:item})
