"""Independent G06 acceptance for simultaneous nonperiodic, separately owned Motion.

The receiver gets only the exact K06 dependencies and their signed conformance. A separate observer opens
held-out original display evidence after production and checks every native
knot against the corresponding standalone source's real native operation.
This does not certify mechanical interaction or cyclic D05 coupling.
"""
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math
from pathlib import Path

from ..knowledge_motion_native_finite import OPERATION
from .conformance import NativeIndependentInstrument, rational, reserved
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator
from .spatial_retained_scene_native import INPUT as RETAINED_SCENE
from .wp04_finite_hinge_qualification import PINS, _positive, _sha

SCHEMA = "asterion.wp04.g06-concurrent-finite-playback/1"
BIND = "wp04ConcurrentFinitePlayback"
ADMISSION = "wp04ConcurrentFiniteAdmission"
OUTPUT = "wp04-g06-concurrent-finite-playback"
METRIC = "G06/E04/concurrent-observed-motion/playback"
LIVE = "concurrent-actual-apng"
PRODUCER = "producer"
ORIGINALS = "original"


def fail(message):
    raise OwnedFault("incomplete_worked_fixture", "G06 independent concurrent Motion: " + message)


def _token(value):
    return isinstance(value, str) and bool(value)


def _ref(step, pointer):
    return {"observedStep": step, "pointer": pointer}


def _pin(role, system, sources):
    return {"namespace": sources[role]["namespace"], "revision": sources[role]["revision"],
            "operation": OPERATION, "system": system}


def _role(i):
    return f"motion-{i}"


def recipe(b):
    keys = {"sources", "tracks", "operation", "inputs", "originals", "maximumOutputBytes", "maximumFrames",
            "maximumPixels", "maximumMarkerPixels", "minimumMarkerTravel"}
    caps = {"maximumOutputBytes", "maximumFrames", "maximumPixels", "maximumMarkerPixels", "minimumMarkerTravel"}
    if (not isinstance(b, dict) or set(b) != keys or not isinstance(b["tracks"], list)
            or not 2 <= len(b["tracks"]) <= 16 or not isinstance(b["sources"], dict)
            or not all(_positive(b[k]) for k in caps) or b["maximumFrames"] < 3):
        fail("a bounded independently captured allocation with at least two signed Motion tracks is required")
    tracks, sources = b["tracks"], b["sources"]
    roles = [_role(i) for i in range(len(tracks))]
    if (set(sources) != {PRODUCER, ORIGINALS, "conformance", *roles} or any(not isinstance(p, dict) or set(p) != set(PINS)
            or not _token(p["namespace"]) or not all(_sha(p[k]) for k in PINS[1:]) for p in sources.values())
            or len({p["namespace"] for p in sources.values()}) != len(sources)
            or len({p["revision"] for p in sources.values()}) != len(sources)):
        fail("producer, original authority and actual portable Motions need distinct exact signed closures")
    used_roots, used_components, used_colors = set(), set(), set()
    attachments, handles = [], []
    for i, (role, track) in enumerate(zip(roles, tracks, strict=True)):
        if (not isinstance(track, dict) or set(track) != {"attachment", "component", "system", "quantity",
                "motionProfile", "constructionRoots", "markerRGBA"}
                or not all(_token(track[k]) for k in ("component", "system", "motionProfile"))
                or not track["motionProfile"].startswith(sources[role]["namespace"] + ":")
                or track["quantity"] not in ("translation-displacement", "component-origin-translation", "component-hinge-angle")
                or track["component"] in used_components):
            fail("each signed Motion needs its own real component, supported quantity and source-owned system")
        roots, color = track["constructionRoots"], track["markerRGBA"]
        if (not isinstance(roots, list) or len(roots) < 4 or not all(map(_sha, roots))
                or len(set(roots)) != len(roots) or used_roots.intersection(roots)
                or not isinstance(color, list) or len(color) != 4 or color[3] != 255
                or not all(type(v) is int and 0 <= v <= 255 for v in color) or tuple(color) in used_colors):
            fail("each admitted track needs distinct fit/selection originals and an independently separable opaque marker")
        attachment = track["attachment"]
        pin = sources[role]
        if (not isinstance(attachment, dict) or set(attachment) != {"method", "namespace", "revision", "manifestChunk", "policy"}
                or attachment["method"] != "clipAttach" or attachment["namespace"] != pin["namespace"]
                or attachment["revision"] != pin["revision"] or attachment["manifestChunk"] != pin["signedManifestChunk"]
                or not isinstance(attachment["policy"], dict) or not attachment["policy"].get("activeLease")):
            fail("each receiver clip must use the sealed exact Motion grant")
        if not _binding_evaluator(attachment, OPERATION, sources["conformance"]):
            fail("each signed Motion binding must pin the independent conformance file")
        used_components.add(track["component"])
        used_roots.update(roots)
        used_colors.add(tuple(color))
        step = f"attach-{i}"
        attachments.append({"id": step, "file": PRODUCER, "request": deepcopy(attachment)})
        handles.append({key: _ref(step, "/" + key) for key in ("namespace", "revision", "lease", "lease_epoch", "generation")})
    operation, inputs = b["operation"], b["inputs"]
    reserved = {"finiteMotionSource", "additionalFiniteMotionSources", "motionSystem", "motionComponent", "outputFormat", "playback", "revision"}
    if (not _token(operation) or not operation.startswith("produce/finite-spatial-motion/")
            or not isinstance(inputs, dict) or reserved.intersection(inputs)
            or not isinstance(inputs.get("nativeScene"), dict)
            or inputs.get(RETAINED_SCENE) is not None
            or type(inputs.get("motionStartMillis")) is not int or inputs["motionStartMillis"] < 0
            or not _positive(inputs.get("motionDurationMillis"))):
        fail("use the ordinary finite producer with an explicit editable source scene and exact presentation window")
    args = {**inputs, "finiteMotionSource": handles[0], "additionalFiniteMotionSources": handles[1:],
            "motionSystem": tracks[0]["system"], "motionComponent": tracks[0]["component"],
            "outputFormat": "apng", "playback": "once", "revision": sources[PRODUCER]["revision"]}
    call = {"method": "nativeInvoke", "operation": operation, "namespace": sources[PRODUCER]["namespace"],
            "revision": sources[PRODUCER]["revision"], "inputs": args}
    evidence = b["originals"]
    if not isinstance(evidence, list) or not 3 <= len(evidence) <= min(32, b["maximumFrames"]):
        fail("a nonstatic observed motion needs independently held-out pictures across the presentation")
    steps = [*attachments, {"id": "playback", "file": PRODUCER, "request": call, "artifacts": [{
        "id": LIVE, "kind": "inline-codec", "pointer": "/result/artifacts/0", "mediaTypes": ["image/apng"],
        "maximumBytes": b["maximumOutputBytes"]}]}]
    for i, (role, spec) in enumerate(zip(roles, tracks, strict=True)):
        steps.extend([
            {"id": f"profile-{i}", "file": role, "request": {"method": "nativeQuery", "operation": "get", "kind": "objects",
                "id": spec["motionProfile"], "limit": 1}},
            {"id": f"exact-motion-{i}", "file": role, "request": {"method": "nativeInvoke", "operation": OPERATION,
                "namespace": sources[role]["namespace"], "revision": sources[role]["revision"],
                "inputs": {"system": spec["system"], "times": _ref("playback", f"/result/objects/1/payload/sourceClocks/{i}/sourceTimes")}}},
        ])
    steps.extend([
        {"id": "forced-repeat", "file": PRODUCER, "request": {**call, "inputs": {**args, "playback": "repeat"}}, "expectedError": "E_ASSERT"},
        {"id": "duplicate-target", "file": PRODUCER, "request": {**call, "inputs": {**args, "additionalFiniteMotionSources": [handles[0]]}},
            "expectedError": "E_ASSERT"},
    ])
    observations = {LIVE: {"mediaTypes": ["image/apng"], "maximumBytes": b["maximumOutputBytes"],
        "maximumFrames": b["maximumFrames"], "maximumPixels": b["maximumPixels"]}}
    frames, private_objects, private_hashes = [], set(), set()
    for i, row in enumerate(evidence):
        if (not isinstance(row, dict) or set(row) != {"object", "sha256", "root", "captureLineage", "frame", "maximumBytes", "clock"}
                or not _token(row["object"]) or not row["object"].startswith(sources[ORIGINALS]["namespace"] + ":")
                or row["object"] in private_objects or not all(_sha(row[k]) and row[k] not in used_roots and row[k] not in private_hashes
                    for k in ("sha256", "root")) or not isinstance(row["captureLineage"], list) or not row["captureLineage"]
                or any(not _sha(root) or root in used_roots for root in row["captureLineage"])
                or type(row["frame"]) is not int or not 0 <= row["frame"] < b["maximumFrames"]
                or not _positive(row["maximumBytes"]) or rational(row["clock"]) < 0):
            fail("untouched originals must have exact byte and clock pins, disjoint from every construction source")
        private_objects.add(row["object"])
        private_hashes.update((row["sha256"], row["root"]))
        frames.append((row["frame"], rational(row["clock"])))
        artifact = f"original-{i}"
        observations[artifact] = {"mediaTypes": ["image/png"], "maximumBytes": row["maximumBytes"], "maximumFrames": 1,
                                  "maximumPixels": b["maximumPixels"]}
        steps.append({"id": artifact, "file": ORIGINALS, "request": {"method": "nativeQuery", "operation": "get", "kind": "objects",
                     "id": row["object"], "limit": 1}, "artifacts": [{"id": artifact, "pointer": "/records/0/payload"}]})
    if (any(a[0] >= z[0] or a[1] >= z[1] for a, z in zip(frames, frames[1:]))
            or frames[0] != (0, Fraction(0))):
        fail("held-out originals must cover exact chronological render times starting at the first frame")
    request = {"wp04Qualification": SCHEMA, BIND: deepcopy(b),
               "experiments": {"candidate": {"schema": "asterion.native-experiment/1", "immutableReceivers": sorted(sources), "steps": steps}},
               "outputObservations": {"candidate": observations}}
    return request, {"originalHashes": sorted(row["sha256"] for row in evidence),
                     "trackCount": len(tracks), "frameWitnesses": len(frames), "zero": 0, "minimumTravel": b["minimumMarkerTravel"]}


def validate_host(session, binding):
    files, sources = session.files, binding["sources"]
    if session.primary != PRODUCER or set(files) != set(sources) or files[PRODUCER].profile != "E04" or files[ORIGINALS].profile == "E09":
        fail("ordinary E04 and the independent source hosts must match the frozen roles")
    paths = {role: file.path.resolve(strict=True) for role, file in files.items()}
    if len(set(paths.values())) != len(files):
        fail("distinct sources and receiver cannot alias the same physical file")
    for role, file in files.items():
        options = session.options[role]
        if ((file.namespace, file.revision) != (sources[role]["namespace"], sources[role]["revision"])
                or file.operation_capabilities or any(options.get(k) for k in ("construct", "signingKeyFile", "publication", "taskRuntime"))):
            fail("actual files must match the signed frozen authority, with no construction or signing")
        if role != PRODUCER and (file.allowed_effects or options.get("edit") or options.get("dependencies")
                or (role not in (ORIGINALS, "conformance") and file.profile != "K06")):
            fail("independent Motion and original sources must be clean immutable standalone files")
    dependencies = session.options[PRODUCER].get("dependencies")
    if (not isinstance(dependencies, list) or len(dependencies) != len(binding["tracks"]) + 1
            or any(not isinstance(dep, dict) or not _token(dep.get("path")) for dep in dependencies)
            or files[PRODUCER].allowed_effects != frozenset({"clipAttach"})
            or {(Path(dep["path"]).resolve(strict=True), dep.get("revision")) for dep in dependencies}
            != {(paths[role], files[role].revision) for role in sources if role not in (PRODUCER, ORIGINALS)}):
        fail("receiver may access only the exact Motion clips and conformance, never the independent originals")


def _numerical(values, n):
    return (isinstance(values, list) and len(values) == n
            and all(type(x) in (float, int) and (type(x) is not int or x.bit_length() <= 53)
                    and math.isfinite(x) for x in values))


def _close(vector, expected, tolerance=1e-8):
    return _numerical(vector, len(expected)) and max(abs(x - y) for x, y in zip(vector, expected, strict=True)) <= tolerance


def _check_action(lane, law, component, quantity, budget):
    angular = quantity == "component-hinge-angle"
    if lane["path"] != ("rotation" if angular else "translation") or lane["interpolation"] != "LINEAR":
        fail("native action is not the independently authorized channel and interpolation")
    transform = component.get("nodeTransform", {})
    rest = transform.get("translation", [0, 0, 0])
    if not _numerical(rest, 3):
        fail("a real metric local component rest origin must survive production")
    if angular:
        axis, pivot = (law["domain"][k] for k in ("axis", "pivot"))
        orient = transform.get("rotation", [0, 0, 0, 1])
        if (not _numerical(axis, 3) or abs(math.hypot(*axis)-1) > 1e-8 or not _close(pivot, rest, 0)
                or not _numerical(orient, 4) or abs(math.hypot(*orient)-1) > 1e-7):
            fail("source hinge pivot, axis and retained component bind orientation must agree")
        x, y, z, w = orient
        axis = [a/math.hypot(*axis) for a in axis]
    if len(lane["samples"]) != len(law["samples"]):
        fail("native lane omitted an actual source sample")
    previous = None
    for sample, row in zip(lane["samples"], law["samples"], strict=True):
        budget.charge(work=256)
        if row["state"] != "supported-finite-observation" or not _numerical(row["value"], 1 if angular else 3):
            fail("no inferred or missing source sample can support this clock")
        if angular:
            angle, = row["value"]
            if previous is not None and abs(angle - previous) >= math.pi:
                fail("shortest-arc quaternion export cannot represent the actual observed winding")
            previous = angle
            a, b, c = (d * math.sin(angle/2) for d in axis)
            d = math.cos(angle/2)
            predicted = [d*x+a*w+b*z-c*y, d*y-a*z+b*w+c*x, d*z+a*y-b*x+c*w, d*w-a*x-b*y-c*z]
            if not (_close(sample, predicted) or _close(sample, [-q for q in predicted])):
                fail("retained native quaternion differs from independently recomputed K06 action")
        else:
            predicted = row["value"]
            if quantity == "translation-displacement":
                predicted = [a + b for a, b in zip(rest, predicted, strict=True)]
            if not _close(sample, predicted):
                fail("retained native translation differs from independently queried K06 action")


def _measure_markers(frame, colors, maximum, budget):
    width, height, rgba = frame["width"], frame["height"], frame["rgba"]
    if len(rgba) != width * height * 4:
        fail("decoded RGBA has the wrong physical extent")
    with reserved(budget, 512 * len(colors) + 4096):
        accum = {color: [0, 0, 0] for color in colors}
        for y in range(height):
            budget.charge(work=width * 16)
            for x in range(width):
                start = 4 * (y * width + x)
                entry = accum.get(rgba[start:start+4])
                if entry is not None:
                    entry[0] += 1
                    entry[1] += x
                    entry[2] += y
        result = []
        for n, x, y in accum.values():
            if not 1 <= n <= maximum:
                fail("an independently admitted opaque marker is absent or larger than its measured region")
            # Preserve exact integer numerators so replay fingerprints do not
            # depend on host Float arithmetic or JSON Fraction support.
            result.append([n, x, y])
        return result


def frame_projection(b, budget):
    """Retain the complete clock and only the observed marker moment tuples."""
    colors = tuple(bytes(track["markerRGBA"]) for track in b["tracks"])
    selected = frozenset(row["frame"] for row in b["originals"])

    @contextmanager
    def open_projection(identity):
        with reserved(budget, 4096 + 512 * (len(colors) + len(selected))):
            def capture(index, frame):
                budget.charge(work=64)
                result = {k: v for k, v in frame.items() if k != "rgba"}
                if identity != LIVE or index in selected:
                    result["wp04MarkerMoments"] = _measure_markers(frame, colors, b["maximumMarkerPixels"], budget)
                return result
            yield capture

    return lambda identity, _: open_projection(identity)


def _centers(frame, b, budget):
    moments = frame.get("wp04MarkerMoments")
    if moments is None:
        moments = _measure_markers(frame, tuple(bytes(track["markerRGBA"]) for track in b["tracks"]),
                                   b["maximumMarkerPixels"], budget)
    if not isinstance(moments, list) or len(moments) != len(b["tracks"]):
        fail("projected playback omitted an independently required track marker")
    centers = []
    for value in moments:
        if (not isinstance(value, list) or len(value) != 3 or any(type(v) is not int for v in value)
                or not 1 <= value[0] <= b["maximumMarkerPixels"]
                or not 0 <= value[1] <= value[0]*(frame["width"]-1)
                or not 0 <= value[2] <= value[0]*(frame["height"]-1)):
            fail("independent marker moments are outside the observed canvas")
        n, x, y = value
        centers.append((Fraction(x, n), Fraction(y, n)))
    return centers


def observe(native, records, budget, b):
    sources = b["sources"]
    before, after = native["receiversBefore"], native["receiversAfter"]
    if set(before) != set(sources) or before != after or any(
            before[role]["authority"] != "authorized-for-observation" or before[role]["materialized"] is not True
            or any(before[role][k] != pin[k] for k in PINS) for role, pin in sources.items()):
        fail("exact signed source, receiver, original manifests and complete closures must remain immutable")
    steps = native["steps"]
    result = steps["playback"]["result"]["result"]
    by_id = [row for row in result["objects"] if row["id"] == result["construction"] and row["type"] == "owned:E04-construction"]
    if len(by_id) != 1:
        fail("the actual ordinary producer must retain one native animation construction")
    construction = by_id[0]["payload"]
    scene, ntracks = construction["scene"], len(b["tracks"])
    timeline = scene["timeline"]
    clips = construction["sourceClocks"]
    start, span = Fraction(b["inputs"]["motionStartMillis"], 1000), Fraction(b["inputs"]["motionDurationMillis"], 1000)
    if (construction["motionInterpretation"] != "kinematic-concurrent-independent-components"
            or construction["playback"]["repeat"] is not False or construction["collisionClaimed"] is not False
            or timeline["periodic"] is not False or timeline["duplicateEndpointFrame"] is not False
            or rational(timeline["duration"]) != span or list(map(rational, timeline["times"])) != [0, span]
            or any(len(m) != ntracks for m in (clips, timeline["sourcePins"], timeline["channels"],
                                               construction["cooperatingFiniteMotions"]))):
        fail("native result must retain every concurrent clip under one nonlooping shared presentation")
    rest = b["inputs"]["nativeScene"]
    if {k: v for k, v in scene.items() if k != "timeline"} != {k: v for k, v in rest.items() if k != "timeline"}:
        fail("selected and unselected rest geometry and material cannot be rebuilt as a substitute for native motion")
    components = {part["id"]: part for part in scene["components"]}
    distinct_clocks = set()
    for i, spec in enumerate(b["tracks"]):
        role = _role(i)
        pin = _pin(role, spec["system"], sources)
        profile, = steps[f"profile-{i}"]["result"]["records"]
        if profile["id"] != spec["motionProfile"] or profile["type"] != "asterion:profile":
            fail("the actual native Motion profile differs from allocation")
        reconstruction = profile["payload"]["data"]["knowledgeReconstruction"]
        if (reconstruction["state"] != "fitted-unaccepted-native-knowledge"
                or sorted(reconstruction["sourceScopes"][spec["system"]]["sourceRoots"]) != sorted(spec["constructionRoots"])):
            fail("each actual signed Motion must trace to its disjoint original fit and selection roots")
        expected_kind = "kinematic-fixed-origin-hinge" if spec["quantity"] == "component-hinge-angle" else "kinematic-translation-only"
        actual_kind = construction["cooperatingFiniteMotions"][i]
        lane, exact = timeline["channels"][i], steps[f"exact-motion-{i}"]["result"]
        law = exact["result"]
        target = {"kind": "component", "id": spec["component"]}
        expected = {"source": pin, "component": spec["component"], "kind": expected_kind}
        if (actual_kind not in (expected, {**expected, "target": target})
                or timeline["sourcePins"][i] != pin or clips[i]["source"] != pin
                or lane["target"] != {"kind": "component", "id": spec["component"]}
                or spec["component"] not in components
                or any(exact[k] != pin[k] for k in ("namespace", "revision"))
                or law["system"] != spec["system"] or law["clockUnits"] != "s" or law["wrap"] is not False
                or law["frame"] != scene["frame"] or law["domain"]["component"] != spec["component"]
                or law["domain"]["quantity"] != spec["quantity"]
                or law["state"] != "native-finite-observation" or law["receiverModified"] is not False
                or (i == 0 and law != construction["measuredFiniteMotion"])):
            fail("an independently owned Motion, native target, original authority or physical domain was substituted")
        knots = tuple(map(rational, clips[i]["sourceTimes"]))
        if (not knots or knots[0] != start or knots[-1] != start + span
                or any(a >= z for a, z in zip(knots, knots[1:]))
                or tuple(rational(row["time"]) for row in law["samples"]) != knots
                or tuple(map(rational, lane["times"])) != tuple(t-start for t in knots)
                or lane["clock"] != {"timeUnit": "s", "encoding": "rational"}):
            fail("the real native action must preserve each exact independent nonuniform source clock")
        distinct_clocks.add(knots)
        _check_action(lane, law, components[spec["component"]], spec["quantity"], budget)
    if len(distinct_clocks) < 2:
        fail("a shared resampled grid cannot demonstrate preservation of distinct original clocks")
    if any(not steps[key]["observation"].get("actualNativeDispatch") for key in ("forced-repeat", "duplicate-target")):
        fail("the actual producer must reject both a loop and overlapping signed target authority")
    artifact = records[LIVE]["decoded"]
    images = artifact["frames"]
    clocks = list(map(rational, construction["samples"]))
    durations = list(map(rational, construction["durations"]))
    if artifact["envelope"]["plays"] != 1 or len(images) != len(clocks) or len(images) != len(durations):
        fail("independent APNG must reopen every frame for exactly one playback")
    clock = Fraction(0)
    for expected, delay, image in zip(clocks, durations, images, strict=True):
        budget.charge(work=8)
        if clock != expected or delay <= 0 or rational(image["duration"]) != delay:
            fail("reopened standard clock differs from actual native presentation")
        clock += delay
    if clock != span or b["originals"][-1]["frame"] != len(images)-1:
        fail("independent observations must span the whole actual presentation")
    tracks = [[] for _ in b["tracks"]]
    hashes = []
    for i, ref in enumerate(b["originals"]):
        evidence = records[f"original-{i}"]
        index = ref["frame"]
        if evidence["sha256"] != ref["sha256"] or rational(ref["clock"]) != clocks[index]:
            fail("independent original picture must match its exact sealed bytes and physical clock")
        raw_record, = steps[f"original-{i}"]["result"]["records"]
        if (raw_record["id"] != ref["object"] or raw_record["payload"].get("capture") !=
                {key: ref[key] for key in ("root", "captureLineage", "clock", "sha256")}):
            fail("signed source observation metadata does not bind actual held-out bytes to their lineage and clock")
        original, = evidence["decoded"]["frames"]
        exported = images[index]
        if (original["width"], original["height"]) != (exported["width"], exported["height"]):
            fail("actual original and independently reopened playback must share the measured display chart")
        current = _centers(exported, b, budget)
        expected = _centers(original, b, budget)
        for travel, measured, reference in zip(tracks, current, expected, strict=True):
            if measured != reference:
                fail("an actual independently reopened track's opaque marker differs from held-out original display evidence")
            travel.append(measured)
        hashes.append(evidence["sha256"])
    minimum = min(max(max(values)-min(values) for values in zip(*track, strict=True)) for track in tracks)
    return {"originalHashes": sorted(hashes), "trackCount": ntracks, "frameWitnesses": len(hashes),
            "maximumMarkerError": 0, "minimumTrackTravel": int(minimum)}


def compile_concurrent(*, binding, owner_policy, max_input_bytes):
    request, admission = recipe(binding)
    checks = [
        {"actual": "/originalHashes", "truth": "/originalHashes", "relation": "exact-set"},
        {"actual": "/trackCount", "truth": "/trackCount", "relation": "equal"},
        {"actual": "/frameWitnesses", "truth": "/frameWitnesses", "relation": "equal"},
        {"actual": "/maximumMarkerError", "truth": "/zero", "relation": "equal"},
        {"actual": "/minimumTrackTravel", "truth": "/minimumTravel", "relation": "greater-or-equal"},
    ]
    instrument = {"operation": "evaluation.measure/"+METRIC, "export_policy": deepcopy(owner_policy), "max_input_bytes": max_input_bytes,
        "specification": {"schema": "asterion.independent-measurement/1", "metric": METRIC,
            "measure": "assertions", "kind": "exact", "actual": "/conventional/"+OUTPUT, "truth": "/"+ADMISSION,
            "maximumElements": 4096, "maximumChecks": len(checks), "maximumLoss": 0, "checks": checks,
            "observationScope": "Independent raw reference and ordinary finite multi-Motion playback; no mechanical closure."}}
    compile_instrument(instrument)
    return {"schema": SCHEMA, "request": request, "truth": {BIND: deepcopy(binding), ADMISSION: admission},
            "independent_measurements": [instrument]}


def _scope(frozen):
    return (frozen.get("profile") == "E04" and frozen.get("gate") == "G06" and frozen.get("fixtures") == []
            and frozen.get("observables") == ["playback"] and frozen["instruments"]["playback"].get("identity") == METRIC)


def validate_request(request, frozen, truth):
    binding = request.get(BIND)
    if binding is None:
        if request.get("wp04Qualification") == SCHEMA or BIND in truth:
            fail("concurrent Motion must retain the exact independent source allocation")
        return None
    expected, admission = recipe(binding)
    if not _scope(frozen) or binding != truth.get(BIND) or admission != truth.get(ADMISSION) or any(
            request.get(k) != v for k, v in expected.items()):
        fail("source, experiment, independent measurement or protection changed after allocation")
    return binding


def seal(compiled, *, identity, evidence, independent_group, stratum, annex_clauses, instruments, budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request

    instrument = instruments.get(METRIC)
    if (compiled["schema"] != SCHEMA or set(instruments) != {METRIC} or not isinstance(instrument, NativeIndependentInstrument)
            or instrument.metric != METRIC or not all(map(_token, (identity, evidence, independent_group, stratum)))):
        fail("a separately signed and exact independently verified native instrument is required")
    task = {"identity": identity, "evidence": evidence, "independent_group": independent_group, "stratum": stratum, "profile": "E04",
            "request": seal_verified_wp04_request(compiled, instruments, budget), "truth": compiled["truth"]}
    row = {k: task[k] for k in ("identity", "evidence", "independent_group", "stratum", "profile")}
    row.update(gate="G06", fixtures=[], observables=["playback"], annexClauses=list(annex_clauses),
               instruments={"playback": {"identity": METRIC, "owner": instrument.owner, "revision": instrument.revision, "kind": "exact"}},
               requestDigest=observed_fingerprint(task["request"], budget), truthDigest=observed_fingerprint(task["truth"], budget))
    return row, task


def measurement_input(task, frozen, observed):
    item = observed.conventional.get(OUTPUT)
    if task["request"].get("wp04Qualification") != SCHEMA or not _scope(frozen) or not isinstance(item, dict):
        fail("actual bounded concurrent playback evidence cannot stand in for all of G06")
    return {**task, "truth": {ADMISSION: task["truth"][ADMISSION]},
            "request": {"qualification": SCHEMA, "fullRequestDigest": frozen["requestDigest"], "fullTruthDigest": frozen["truthDigest"]}}, replace(
        observed, native_state={k: observed.native_state[k] for k in ("files", "receiversBefore", "receiversAfter")},
        receipts=[], conventional={OUTPUT: item})
