"""G06: separately acquired local orientations of a moving parent and child.

Two held-out original cameras see the actual parent-only and child-bound
physical marks. Neither capture is mounted in E04. The independent reader
poses the actual edited GLB at those clocks, including between source knots.
"""
from contextlib import contextmanager
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math
from pathlib import Path
import re
import struct

from ..knowledge_motion_finite_rotation import QUANTITY, UNITS
from .character_reconstruction_native import METRIC_FIT, METRIC_SCENE_OPERATION, METRIC_SCENE_SCHEMA
from .conformance import NativeIndependentInstrument, rational, reserved
from .contracts import OwnedFault
from .independent_glb import IndependentGLB
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_instrument_enrollment import _binding_evaluator
from .native_experiments import exact_pointer
from .wp04_depth_observation import dot, projection, sub
from .wp04_finite_concurrent_qualification import _numerical, _ref, _token
from .wp04_finite_hinge_qualification import PINS, SAMPLE, _positive, _sha
from .wp04_finite_rig_qualification import (
    PROBE_SCHEMA, _attachment, _construction, _handle, _invoke, _owned, _probe, _roots, _skin_corners,
)
from .wp04_motion_fit_observation import intersect_stereo

SCHEMA = "asterion.wp04.g06-nested-local-orientation/1"
BIND = "wp04NestedLocalOrientation"
ADMISSION = "wp04NestedOrientationAdmission"
OUTPUT = "wp04-g06-nested-orientation-observation"
GLB, LIVE = "nested-actual-glb", "nested-actual-apng"
ROLES = ("producer", "character", "parent", "child", "original", "conformance")
TRACKS = ("parent", "child")
OBSERVABLES = ("new_rig_motion", "editable_reimport", "playback")
CAMERA_SCHEMA = "asterion.wp04.independent-nested-rig-camera/1"


def check(ok, message):
    if not ok:
        raise OwnedFault("incomplete_worked_fixture", "G06 nested signed local orientations: " + message)


def _metric(key):
    return "G06/E04/nested-local-orientation/" + key


def _rgba(color):
    return (isinstance(color, list) and len(color) == 4 and color[3] == 255 and
            all(type(v) is int and 0 <= v <= 255 for v in color))


def _unit(values, tolerance=1e-4):
    check(_numerical(values, 4), "actual local rotation must be a finite quaternion")
    length = math.hypot(*values)
    check(abs(length-1) <= tolerance, "actual quaternion must retain unit scale")
    return [v/length for v in values]


def _difference(a, b):
    a, b = _unit(list(a)), _unit(list(b))
    return min(math.dist(a, b), math.dist(a, [-v for v in b]))


def recipe(b):
    sizes = {"maximumOutputBytes", "maximumFrames", "maximumPixels", "maximumMarkerPixels",
             "maximumRayErrorMillimetres", "maximumPointErrorMillimetres", "maximumPixelError",
             "minimumTravelMillimetres"}
    check(isinstance(b, dict) and set(b) == sizes | {
        "sources", "character", "tracks", "producer", "originalPairs", "glbLimits", "editRotation"}
        and all(_positive(b[k]) for k in sizes) and b["maximumFrames"] >= 4
        and b["minimumTravelMillimetres"] > 3*b["maximumPointErrorMillimetres"],
        "freeze exact independently distinguishable spatial and bounded media criteria")
    sources = b["sources"]
    check(isinstance(sources, dict) and set(sources) == set(ROLES) and all(
        isinstance(p, dict) and set(p) == set(PINS) and _token(p["namespace"]) and all(_sha(p[k]) for k in PINS[1:])
        for p in sources.values()) and all(len({p[k] for p in sources.values()}) == len(ROLES)
        for k in ("namespace", "revision")), "assign distinct signed source and evaluation owners")
    character, prod, tracks = b["character"], b["producer"], b["tracks"]
    check(isinstance(character, dict) and set(character) == {"attachment", "profileObject", "candidateDigest", "constructionRoots"}
        and _owned(character["profileObject"], sources["character"]) and _sha(character["candidateDigest"])
        and _roots(character["constructionRoots"], 2) and
        _attachment(character["attachment"], sources["character"], METRIC_SCENE_OPERATION)
        and isinstance(tracks, dict) and set(tracks) == set(TRACKS), "use the actual K01 metric skin and two independent K06s")
    fit_roots = set(character["constructionRoots"])
    for role in TRACKS:
        row = tracks[role]
        check(isinstance(row, dict) and set(row) == {"attachment", "profileObject", "constructionRoots", "system", "joint", "probe", "markerRGBA"}
            and _owned(row["profileObject"], sources[role]) and _roots(row["constructionRoots"], 4)
            and not fit_roots.intersection(row["constructionRoots"]) and _attachment(row["attachment"], sources[role], SAMPLE)
            and _token(row["system"]) and _token(row["joint"]) and _rgba(row["markerRGBA"]),
            "select each distinct original Motion and independently trackable semantic surface")
        fit_roots.update(row["constructionRoots"])
        p = row["probe"]
        check(isinstance(p, dict) and set(p) == {"id", "component", "role", "triangle", "barycentric", "maximumPixelDepthErrorMetres"}
            and all(_token(p[k]) for k in ("id", "component", "role")) and type(p["triangle"]) is int and p["triangle"] >= 0
            and _numerical(p["barycentric"], 3) and all(0 < v < 1 for v in p["barycentric"])
            and abs(sum(p["barycentric"])-1) <= 1e-12 and _numerical([p["maximumPixelDepthErrorMetres"]], 1)
            and p["maximumPixelDepthErrorMetres"] > 0, "probe two genuine role-bound surface interiors")
    check(_binding_evaluator(character["attachment"],METRIC_SCENE_OPERATION,sources["conformance"])
          and all(_binding_evaluator(tracks[r]["attachment"],SAMPLE,sources["conformance"]) for r in TRACKS),
          "all three exact K01/K06 witness bindings must refer to the distinct signed conformance dependency")
    a, z = (tracks[r] for r in TRACKS)
    check(a["joint"] != z["joint"] and a["markerRGBA"] != z["markerRGBA"] and a["probe"]["id"] != z["probe"]["id"]
        and (a["probe"]["component"], a["probe"]["triangle"]) != (z["probe"]["component"], z["probe"]["triangle"]),
        "parent-only and child markers must not alias")
    check(isinstance(prod, dict) and set(prod) == {"operation", "card", "offerPath", "inputs"}
        and _token(prod["operation"]) and prod["operation"].startswith("produce/finite-spatial-motion/")
        and _owned(prod["card"], sources["producer"]) and isinstance(prod["offerPath"], str)
        and re.fullmatch(r"/actionPrompt/cooperationSlots/[0-9]{1,2}/offers/[0-9]{1,3}", prod["offerPath"]),
        "prepare the original contextual E04 operation and its exact Character offer")
    inputs = prod["inputs"]
    check(isinstance(inputs, dict) and set(inputs) == {"seed", "motionStartMillis", "motionDurationMillis", "view"}
        and type(inputs["motionStartMillis"]) is int and inputs["motionStartMillis"] >= 0 and _positive(inputs["motionDurationMillis"])
        and isinstance(inputs["view"], dict) and not {"nativeSurfacePointProbes", "nativeStyleProjection"}.intersection(inputs["view"]),
        "evaluation must bind, not accept a replacement for, the ordinary view and source clocks")
    limits = b["glbLimits"]
    check(isinstance(limits, dict) and set(limits) == {"maximumBytes", "maximumNodes", "maximumVertices", "maximumTriangles"}
        and all(map(_positive, limits.values())), "freeze actual independently reopenable GLB bounds")
    _unit(b["editRotation"])
    offer = {**_handle("attach-character"), "binding": _ref("prepare", prod["offerPath"]+"/binding"),
             "operation": _ref("prepare", prod["offerPath"]+"/operation")}
    params = {**inputs, "nativeCharacterScene": offer, "finiteMotionSource": _handle("attach-parent"),
              "additionalFiniteMotionSources": [_handle("attach-child")], "motionSystem": a["system"],
              "motionComponent": a["joint"], "outputFormat": "apng", "playback": "once", "includeAnimatedGlb": True,
              "revision": sources["producer"]["revision"], "view": {**inputs["view"], "includeActualMaterialCoordinates": True,
                  "nativeSurfacePointProbes": [{"schema": PROBE_SCHEMA, **tracks[r]["probe"]} for r in TRACKS]}}
    call = _invoke(sources["producer"], prod["operation"], params)
    steps = [{"id": role+"-profile", "file": role, "request": {"method": "nativeQuery", "operation": "get",
             "kind": "objects", "id": spec["profileObject"], "limit": 1}}
             for role, spec in (("character", character), *((r, tracks[r]) for r in TRACKS))]
    steps += [{"id": "exact-skin", "file": "character", "request": _invoke(sources["character"], METRIC_SCENE_OPERATION,
               {"request": {"candidateDigest": character["candidateDigest"]}})}]
    steps += [{"id": "attach-"+role, "file": "producer", "request": deepcopy(spec["attachment"])}
              for role, spec in (("character", character), *((r, tracks[r]) for r in TRACKS))]
    steps += [{"id": "prepare", "file": "producer", "request": {"method": "derivativeAction", "operation": "prepare",
               "object": prod["card"], "action": "produce", **{k: sources["producer"][k] for k in ("namespace", "revision")}}},
              {"id": "playback", "file": "producer", "request": call, "artifacts": [
                  {"id": LIVE, "kind": "inline-codec", "pointer": "/result/artifacts/0", "mediaTypes": ["image/apng"],
                   "maximumBytes": b["maximumOutputBytes"]},
                  {"id": GLB, "kind": "inline-codec", "pointer": "/result/artifacts/1", "mediaTypes": ["model/gltf-binary"],
                   "maximumBytes": limits["maximumBytes"]}]},
              {"id": "duplicate-target", "file": "producer", "request": {**call, "inputs": {**params,
                   "additionalFiniteMotionSources": [_handle("attach-parent")]}}, "expectedError": "E_ASSERT"},
              {"id": "forced-repeat", "file": "producer", "request": {**call, "inputs": {**params, "playback": "repeat"}},
                   "expectedError": "E_ASSERT"}]
    readers = {LIVE: {"mediaTypes": ["image/apng"], "maximumBytes": b["maximumOutputBytes"],
                       "maximumPixels": b["maximumPixels"], "maximumFrames": b["maximumFrames"]}}
    pairs = b["originalPairs"]
    check(isinstance(pairs, list) and 4 <= len(pairs) <= min(16, b["maximumFrames"]),
          "require start, jointly off-knot interior, and final independently observed display phases")
    objects, roots, hashes = set(), set(), set()
    frame, time = -1, Fraction(-1)
    start, span = (Fraction(inputs[k],1000) for k in ("motionStartMillis", "motionDurationMillis"))
    times = []
    for i, pair in enumerate(pairs):
        check(isinstance(pair, dict) and set(pair) == {"frame", "clock", "views"}
            and type(pair["frame"]) is int and frame < pair["frame"] < b["maximumFrames"] and time < rational(pair["clock"]) < span
            and rational(pair["clock"]) >= 0 and isinstance(pair["views"], list) and len(pair["views"]) == 2,
            "original stereo must follow exact distinct authored presentation phases")
        frame, time = pair["frame"], rational(pair["clock"])
        t = start+time
        times.append({"numerator": t.numerator, "denominator": t.denominator})
        for j, view in enumerate(pair["views"]):
            check(isinstance(view, dict) and set(view) == {"object", "sha256", "maximumBytes", "capture"}
                and _owned(view["object"], sources["original"]) and view["object"] not in objects and _sha(view["sha256"])
                and view["sha256"] not in fit_roots|hashes and _positive(view["maximumBytes"]),
                "read each untouched original itself from its separately signed owner")
            c = view["capture"]
            check(isinstance(c, dict) and set(c) == {"schema", "root", "lineage", "camera", "projection", "clock", "sha256", "markerRGBA"}
                and c["schema"] == CAMERA_SCHEMA and c["sha256"] == view["sha256"] and rational(c["clock"]) == time
                and _sha(c["root"]) and c["root"] not in fit_roots|roots and _roots(c["lineage"], 1)
                and not (fit_roots|hashes).intersection(c["lineage"]) and _token(c["camera"])
                and c["markerRGBA"] == [tracks[r]["markerRGBA"] for r in TRACKS], "seal real distinct calibrated original captures")
            projection(c["projection"])
            objects.add(view["object"]); hashes.add(view["sha256"]); roots.add(c["root"])
            name = f"nested-original-{i}-{j}"
            readers[name] = {"mediaTypes": ["image/png"], "maximumBytes": view["maximumBytes"],
                             "maximumPixels": b["maximumPixels"], "maximumFrames": 1}
            steps.append({"id": name, "file": "original", "request": {"method": "nativeQuery", "operation": "get",
                          "kind": "objects", "id": view["object"], "limit": 1}, "artifacts": [{"id": name, "pointer": "/records/0/payload"}]})
        check(pair["views"][0]["capture"]["camera"] != pair["views"][1]["capture"]["camera"], "stereo cameras must be distinct")
    check(pairs[0]["frame"] == 0 and rational(pairs[0]["clock"]) == 0 and not hashes.intersection(roots),
          "stereo must include the first frame and separately identify root and raw bytes")
    for i, role in enumerate(TRACKS):
        for label, when in (("keys", _ref("playback", f"/result/objects/1/payload/sourceClocks/{i}/sourceTimes")), ("held-out", times)):
            steps.append({"id": f"{role}-{label}", "file": role, "request": _invoke(sources[role], SAMPLE,
                          {"system": tracks[role]["system"], "times": when})})
    request = {"wp04Qualification": SCHEMA, BIND: deepcopy(b),
               "experiments": {"candidate": {"schema": "asterion.native-experiment/1", "immutableReceivers": list(ROLES), "steps": steps}},
               "outputObservations": {"candidate": readers}}
    return request, {"originalHashes": sorted(hashes), "samples": len(pairs), "minimumOffKnot": 1,
                     "pointErrorMicrometres": b["maximumPointErrorMillimetres"]*1000,
                     "minimumTravelMicrometres": b["minimumTravelMillimetres"]*1000,
                     "pixelErrorMilliPixels": b["maximumPixelError"]*1000}


def validate_host(session, binding):
    files, sources = session.files, binding["sources"]
    check(session.primary == "producer" and set(files) == set(ROLES) and
          all(files[r].profile == p for r, p in (("producer", "E04"), ("character", "K01"), ("parent", "K06"), ("child", "K06")))
          and files["original"].profile != "E09", "use actual native E04, K01 and K06 plus independent read-only originals")
    paths = {r: f.path.resolve(strict=True) for r, f in files.items()}
    check(len(set(paths.values())) == len(ROLES), "original and producer cannot share a physical file")
    for role, f in files.items():
        options = session.options[role]
        check((f.namespace, f.revision) == (sources[role]["namespace"], sources[role]["revision"])
              and not f.operation_capabilities and not any(options.get(k) for k in ("construct", "signingKeyFile", "publication", "taskRuntime"))
              and (role == "producer" or not (f.allowed_effects or options.get("edit") or options.get("dependencies"))),
              "no evaluation/original file may be writable or mounted as a producer dependency")
    dependencies = session.options["producer"].get("dependencies")
    check(files["producer"].allowed_effects == frozenset({"clipAttach"}) and isinstance(dependencies, list)
          and len(dependencies) == 4 and all(isinstance(d, dict) and _token(d.get("path")) for d in dependencies)
          and {(Path(d["path"]).resolve(strict=True), d.get("revision")) for d in dependencies}
              == {(paths[r], files[r].revision) for r in ("character", *TRACKS, "conformance")},
          "mount exact producer inputs and read-only compatibility evaluator, never held-out camera evidence")


def _measure_markers(frame, colors, maximum, budget):
    width, height, rgba = frame["width"], frame["height"], frame["rgba"]
    check(len(rgba) == 4*width*height, "independent decoded RGBA extent differs")
    with reserved(budget,4096+512*len(colors)*min(maximum,width*height)):
        locations = {color: set() for color in colors}
        for y in range(height):
            budget.charge(work=32*width)
            for x in range(width):
                offset = 4*(y*width+x)
                members = locations.get(rgba[offset:offset+4])
                if members is not None:
                    check(len(members)<maximum,"original semantic marker exceeds its enrolled extent")
                    members.add((x,y))
        moments = []
        for members in locations.values():
            check(members,"signed original semantic marker vanished")
            n = len(members)
            x, y = sum(p[0] for p in members), sum(p[1] for p in members)
            pending = [members.pop()]
            while pending:
                budget.charge(work=96)
                a, b = pending.pop()
                for neighbor in ((a-1,b),(a+1,b),(a,b-1),(a,b+1)):
                    if neighbor in members:
                        members.remove(neighbor)
                        pending.append(neighbor)
            check(not members,"multiple same-colored fragments cannot identify one independent semantic marker")
            moments.append([n,x,y])
        return moments


def frame_projection(b, budget, native):
    construction = _construction(native)
    selected = {row["frame"] for row in b["originalPairs"]}
    colors = tuple(bytes(b["tracks"][r]["markerRGBA"]) for r in TRACKS)
    @contextmanager
    def projector(identity):
        with reserved(budget, 4096):
            def capture(index, frame):
                result = {k: v for k, v in frame.items() if k != "rgba"}
                if identity != LIVE or index in selected:
                    result["markerMoments"] = _measure_markers(frame, colors, b["maximumMarkerPixels"], budget)
                    if identity == LIVE:
                        point_pixels = []
                        for role in TRACKS:
                            x, y = _probe(construction, index, b["tracks"][role]["probe"])["pixel"]
                            check(type(x) is int and type(y) is int and 0 <= x < frame["width"] and 0 <= y < frame["height"],
                                  "renderer did not identify an actual decoded APNG probe pixel")
                            at = 4*(y*frame["width"]+x)
                            point_pixels.append(list(frame["rgba"][at:at+4]))
                        result["probePixels"] = point_pixels
                return result
            yield capture
    return lambda identity, _: projector(identity)


def _signed_source(reply, pin):
    return all(reply[k] == pin[k] for k in ("namespace", "revision"))


def _barycentric(corners, weights):
    return tuple(math.fsum(w*p[axis] for w,p in zip(weights,corners,strict=True)) for axis in range(3))


def _f32(value):
    return struct.unpack("<f",struct.pack("<f",float(value)))[0]


def _verify_bind(reader,scene,component_specs,budget):
    nodes,doc = reader.document["nodes"],reader.document
    by_name = {row["id"]: i for i,row in enumerate(scene["joints"])}
    seen = set()
    for _,component,indices in component_specs:
        matches = [node for node in nodes if node.get("name") == component["id"] and "mesh" in node]
        check(len(matches) == 1 and "skin" in matches[0],"observed conventional mesh must keep its actual editable skin")
        node, = matches
        skin = doc["skins"][node["skin"]]
        names = [nodes[ind].get("name") for ind in skin["joints"]]
        check(len(names) == len(by_name) and set(names) == set(by_name),
              "editable GLB cannot change the signed skin joint roster")
        if node["skin"] not in seen:
            seen.add(node["skin"])
            rows = reader.accessor(skin["inverseBindMatrices"])
            check(len(rows) == len(names),"conventional inverse binds need one actual matrix per joint")
            for name,m in zip(names,rows,strict=True):
                budget.charge(work=64)
                want = scene["inverse_bind_matrices"][by_name[name]]
                check(tuple(m) == tuple(_f32(want[r][c]) for c in range(4) for r in range(4)),
                      "independent GLB inverse-bind matrix changed its signed affine coordinates")
        # Exporter shares one actual skinned vertex domain across materials.
        for primitive in doc["meshes"][node["mesh"]]["primitives"]:
            attributes = primitive["attributes"]
            sets = sorted(int(k[7:]) for k in attributes if k.startswith("JOINTS_"))
            check(sets == list(range(len(sets))) and sets, "conventional skin loses normalized weight sets")
            for vertex in indices:
                got, want = {}, {}
                for n in sets:
                    js = reader.accessor(attributes[f"JOINTS_{n}"])[vertex]
                    ws = reader.accessor(attributes[f"WEIGHTS_{n}"])[vertex]
                    for j,w in zip(js,ws,strict=True):
                        budget.charge(work=16)
                        check(type(j) is int and 0 <= j < len(names) and w >= 0,"invalid decoded skin influence")
                        if w:
                            key = names[j]
                            got[key] = got.get(key,0.)+w
                for j,w in zip(component["joint_indices"][vertex],component["weights"][vertex],strict=True):
                    if w:
                        key = scene["joints"][j]["id"]
                        want[key] = want.get(key,0.) + _f32(w)
                check(got == want, "conventional surface changed the vertex's independently read signed skin weights")


def _pose_point(reader, pose, probe, indices, budget):
    doc = reader.document
    # Standard export may separate one native face table into material
    # primitives. Never assume a native face ordinal is a GLB-local ordinal.
    found = None
    for p in pose["primitives"]:
        if doc["nodes"][p["node"]].get("name") != probe["component"] or p["mode"] != 4 or p["skinJoints"] < 2:
            continue
        actual = p["actualIndices"]
        for first in range(0,len(actual),3):
            budget.charge(work=24)
            if actual[first:first+3] != list(indices):
                continue
            check(found is None,"ambiguous duplicate GLB oriented semantic face")
            found = p
    check(found is not None,"conventional animation changes the actual ordered original semantic face")
    corners = [found["actualPositions"][i] for i in indices]
    return corners, _barycentric(corners,probe["barycentric"])


def _ray(image, moments, camera):
    n, x, y = moments
    check(0<n and 0<=x<=n*(image["width"]-1) and 0<=y<=n*(image["height"]-1), "decoded marker moment escapes original viewport")
    center = Fraction(x,n), Fraction(y,n)
    origin, inverse, _ = projection(camera)
    return (origin, inverse((center[0]+Fraction(1,2), center[1]+Fraction(1,2), 1))), center


def observe(outcome, records, budget, b):
    native = outcome.native_state
    before, after = native["receiversBefore"], native["receiversAfter"]
    src, tracks, character, prod = (b[k] for k in ("sources", "tracks", "character", "producer"))
    check(set(before) == set(src) and before == after and all(before[r]["authority"] == "authorized-for-observation"
          and before[r]["materialized"] is True and all(before[r][k] == pin[k] for k in PINS) for r,pin in src.items()),
          "actual signed source closures, originals and receiver must remain immutable")
    steps = native["steps"]
    check(all(steps[k]["observation"].get("actualNativeDispatch") for k in ("duplicate-target", "forced-repeat")),
          "ordinary production must reject duplicate joint drive and counterfeit cyclicity")
    for role, spec, fit in (("character", character, METRIC_FIT), *((r, tracks[r], tracks[r]["system"]) for r in TRACKS)):
        profile, = steps[role+"-profile"]["result"]["records"]
        check(profile["id"] == spec["profileObject"] and profile["type"] == "asterion:profile", "signed owner profile differs from enrollment")
        recovery = profile["payload"]["data"]["knowledgeReconstruction"]
        check(recovery["state"] == "fitted-unaccepted-native-knowledge"
              and sorted(recovery["sourceScopes"][fit]["sourceRoots"]) == sorted(spec["constructionRoots"]),
              "actual construction and selection source roots must be excluded from independent captures")
    skin_reply = steps["exact-skin"]["result"]
    skin, source = skin_reply["result"], skin_reply["result"]["spatialSceneSource"]
    construction = _construction(native)
    scene = construction["scene"]
    retained = construction["characterSource"]
    check(retained == scene["nativeCharacterSource"] and _signed_source(skin_reply,src["character"])
          and _signed_source(retained,src["character"]) and retained["providerOperation"] == METRIC_SCENE_OPERATION
          and exact_pointer(steps["prepare"]["result"], prod["offerPath"])["operation"] == METRIC_SCENE_OPERATION
          and retained["providerMechanism"] == skin_reply["mechanism"] and source["schema"] == METRIC_SCENE_SCHEMA
          and source["candidateDigest"] == retained["candidateDigest"] == character["candidateDigest"]
          and retained["object"] == source["handle"]["object"]
          and retained["bindingGeometryDigest"] == skin["bindingGeometryDigest"]
          and retained["rigCatalogDigest"] == skin["rigCatalogDigest"] and retained["receiverTrainingRequired"] is False
          and skin["canonicalMutation"] is False and scene["componentCoordinates"] == "bind-world"
          and scene["skinConvention"] == "world-joint-times-inverse-bind"
          and all(scene[k] == skin["nativeMesh"][k] for k in ("components","joints","inverse_bind_matrices","matrixConvention","frame")),
          "actual E04 must preserve the admitted existing skin, geometry and joint hierarchy")
    joints = {joint["id"]: i for i,joint in enumerate(scene["joints"])}
    selected = {role: joints[tracks[role]["joint"]] for role in TRACKS}
    parent_name, child_name = (tracks[r]["joint"] for r in TRACKS)
    parent = scene["joints"][selected["child"]].get("parent")
    check(parent in (selected["parent"], parent_name), "the two sources must drive an actual parent and its direct child")
    start, span = (Fraction(prod["inputs"][k],1000) for k in ("motionStartMillis", "motionDurationMillis"))
    timeline = scene["timeline"]
    lanes, pins, clips = (timeline["channels"], timeline["sourcePins"], construction["sourceClocks"])
    check(all(len(rows) == 2 for rows in (lanes, pins, clips, construction["cooperatingFiniteMotions"]))
          and pins == construction["sourcePins"] and construction["motionInterpretation"] == "kinematic-concurrent-independent-rig-and-object-targets"
          and construction["collisionClaimed"] is False and construction["playback"]["repeat"] is False
          and timeline["periodic"] is False and timeline["duplicateEndpointFrame"] is False
          and list(map(rational,timeline["times"])) == [0,span] and rational(timeline["duration"]) == span,
          "actual ordinary playable, noncyclic native timeline must retain both distinct joint tracks")
    clocks, off = {}, {}
    for i,role in enumerate(TRACKS):
        spec, lane = tracks[role], lanes[i]
        pin = {**{k: src[role][k] for k in ("namespace","revision")}, "system": spec["system"], "operation": SAMPLE}
        target = {"kind": "joint", "id": spec["joint"]}
        check(pins[i] == clips[i]["source"] == pin and lane["target"] == target
              and lane["nativeBinding"] == "observed-local-orientation-skin" and lane["path"] == "rotation"
              and lane["interpolation"] == "LINEAR" and construction["cooperatingFiniteMotions"][i] ==
              {"source": pin, "component": None, "target": target, "kind": "kinematic-observed-local-joint-orientation"},
              "a generic angular or object animation cannot substitute bound K06 3D local rotations")
        exact, held = (steps[f"{role}-{label}"]["result"] for label in ("keys","held-out"))
        law, off[role] = exact["result"], held["result"]["samples"]
        parent = scene["joints"][selected[role]].get("parent")
        if type(parent) is int:
            parent = scene["joints"][parent]["id"]
        domain = law["domain"]
        check(_signed_source(exact,src[role]) and _signed_source(held,src[role])
              and all(law[k] == held["result"][k] for k in ("system","domain","frame","units","wrap","state","supportedSegments"))
              and law["system"] == spec["system"] and law["frame"] == scene["frame"] and law["units"] == UNITS
              and law["state"] == "native-finite-observation" and law["wrap"] is False and law["receiverModified"] is False
              and domain["quantity"] == QUANTITY and domain["joint"] == spec["joint"] and domain["parent"] == parent
              and domain["receiverRigCatalogDigest"] == skin["rigCatalogDigest"],
              "fresh independent K06 calls must reopen the same exact geometry-related original law")
        times = tuple(rational(t) for t in clips[i]["sourceTimes"])
        values = list(lane["samples"])
        check(len(times) >= 2 and times[0] == start and times[-1] == start+span and len(values) == len(times)
              and all(a<z for a,z in zip(times,times[1:]))
              and times == tuple(rational(row["time"]) for row in law["samples"])
              and tuple(t-start for t in times) == tuple(map(rational,lane["times"]))
              and all(_difference(value,row["value"]) < 1e-6 for value,row in zip(values,law["samples"],strict=True))
              and any(_difference(values[0],value) > 1e-3 for value in values[1:]),
              "reopen exact changing local source knots of both signed tracks")
        clocks[role] = tuple(t-start for t in times)
    check(clocks["parent"] != clocks["child"], "held-out test must exercise distinct real rational clocks")
    frames = records[LIVE]["decoded"]
    images = frames["frames"]
    presentation = tuple(map(rational,construction["samples"]))
    durations = tuple(map(rational,construction["durations"]))
    check(frames["envelope"]["plays"] == 1 and len(images) == len(presentation) == len(durations)
          and b["originalPairs"][-1]["frame"] == len(images)-1, "conventional APNG must preserve the native first through last actual presentation")
    next_ = Fraction(0)
    for clock, delay, image in zip(presentation,durations,images,strict=True):
        check(clock == next_ and delay > 0 and delay == rational(image["duration"]), "actual APNG control times drift from native rational schedule")
        next_ += delay
    check(next_ == span, "decoded native and conventional playback span differ")
    component_specs = []
    for role in TRACKS:
        probe = tracks[role]["probe"]
        component, = (row for row in scene["components"] if row["id"] == probe["component"])
        indices = component["triangles"][probe["triangle"]]
        component_specs.append((probe,component,indices))
    artifact = outcome.outputs[GLB]
    limits = b["glbLimits"]
    check(artifact.media_type == "model/gltf-binary" and 0 < artifact.size <= limits["maximumBytes"],
          "must independently reopen the actual bounded standard animation bytes, not a producer report")
    maximum = Fraction(b["maximumPointErrorMillimetres"],1000)
    minimum = Fraction(b["minimumTravelMillimetres"],1000)
    ray_error = Fraction(b["maximumRayErrorMillimetres"],1000)
    raw_hashes, motion_points = [], [[],[]]
    point_error = 0.
    pixel_error = Fraction(0)
    off_grid, edit_valid = 0, False
    reader_keys = dict(maximum_nodes=limits["maximumNodes"], maximum_vertices=limits["maximumVertices"],
                       maximum_triangles=limits["maximumTriangles"])
    with outcome.sources.read(artifact,budget) as raw:
        for i,pair in enumerate(b["originalPairs"]):
            budget.charge(work=256)
            index, when = pair["frame"], rational(pair["clock"])
            check(when == presentation[index], "held-out raw pixels and E04 sample must share exact phase")
            off_phase = all(when not in clocks[r] for r in TRACKS)
            off_grid += off_phase
            originals = []
            for j, view in enumerate(pair["views"]):
                name = f"nested-original-{i}-{j}"
                actual, = steps[name]["result"]["records"]
                record, capture = records[name], view["capture"]
                check(actual["id"] == view["object"] and actual["payload"].get("capture") == capture
                      and record["sha256"] == view["sha256"], "actual signed untouched calibration and original bytes differ")
                image, = record["decoded"]["frames"]
                originals.append((image,capture))
                raw_hashes.append(record["sha256"])
            orientations = {}
            for role in TRACKS:
                row = off[role][i]
                check(rational(row["time"]) == start+when, "fresh independently sampled K06 pair must retain exact held-out presentation time")
                orientations[selected[role]] = _unit(row["value"])
            # Admit one fully decoded pose at a time; signed source bytes
            # stay pinned but no phase-by-mesh decoded geometry bank is kept.
            with IndependentGLB(raw,budget,**reader_keys) as reader:
                doc = reader.document
                nodes = {role: [j for j,n in enumerate(doc["nodes"]) if n.get("name") == tracks[role]["joint"]] for role in TRACKS}
                check(all(len(n)==1 for n in nodes.values()) and reader.parents.get(nodes["child"][0]) == nodes["parent"][0]
                      and len(doc.get("animations",[])) == 1,
                      "conventional re-import must retain actual parent edge and both native rotation targets")
                clip = doc["animations"][0]
                by_target = {(c["target"].get("node"),c["target"]["path"]): clip["samplers"][c["sampler"]] for c in clip["channels"]}
                rig_targets = {(j,p) for j,p in by_target if type(j) is int and 0 <= j < len(doc["nodes"])
                               and doc["nodes"][j].get("name") in joints}
                check(rig_targets == {(nodes[r][0],"rotation") for r in TRACKS}, "conventional file added or removed a driven rig lane")
                if i == 0:
                    _verify_bind(reader,scene,component_specs,budget)
                for j,role in enumerate(TRACKS):
                    sampler = by_target.get((nodes[role][0],"rotation"))
                    check(isinstance(sampler,dict) and sampler.get("interpolation","LINEAR") == "LINEAR",
                          "standard export must retain separately editable LINEAR hierarchy tracks")
                    if i == 0:
                        t = reader.accessor(sampler["input"])
                        v = reader.accessor(sampler["output"])
                        # glTF time is Float32. Compare to the nearest
                        # representable clock, never widen to a frame-sized slack.
                        clock = tuple((_f32(a),) for a in clocks[role])
                        check(tuple(t) == clock and len(v) == len(lanes[j]["samples"])
                              and all(_difference(q,s) < 1e-6 for q,s in zip(v,lanes[j]["samples"],strict=True)),
                              "actual standard sampler changed the signed keys or clock")
                posed = reader.pose(animation=0,time=float(when),include_geometry=True)
                retained_points = []
                for j,(role,(probe,component,indices)) in enumerate(zip(TRACKS,component_specs,strict=True)):
                    hit = _probe(construction,index,probe)
                    color = tracks[role]["markerRGBA"]
                    display = images[index]
                    check(hit["state"] == "observed-target-raster-fragment" and hit["component"] == probe["component"]
                          and hit["triangle"] == probe["triangle"] and hit["role"] == probe["role"]
                          and hit["barycentric"] == probe["barycentric"] and hit["orientedVertexIndices"] == indices
                          and hit["winningFace"]["component"] == probe["component"] and hit["winningFace"]["triangle"] == probe["triangle"]
                          and hit["winningFragmentOpacity8Bit"] == 255 and hit["actualRgba"] == display["probePixels"][j] == color,
                          "actual APNG did not reopen the independently identified visible unchanged material role")
                    corners = _skin_corners(scene,component,indices,selected[role],None,budget,
                              orientation_overrides=orientations,exclude_index=selected["child"] if role=="parent" else None)
                    glb_corners, glb_point = _pose_point(reader,posed,probe,indices,budget)
                    independent_point = _barycentric(corners,probe["barycentric"])
                    retained_points.append(glb_point)
                    check(max(math.dist(p,q) for p,q in zip(corners,glb_corners,strict=True)) <= maximum
                          and max(math.dist(p,q) for p,q in zip(corners,hit["orientedPosedWorldCornersMetres"],strict=True)) <= maximum,
                          "independent measured native hierarchy and actual conventional skin corners disagree")
                    (p,c0),(q,_) = (_ray(image,image["markerMoments"][j],c["projection"]) for image,c in originals)
                    baseline = sub(p[0],q[0])
                    check(dot(baseline,baseline) > Fraction(1,10000)
                          and dot(p[1],p[1])*dot(q[1],q[1])-dot(p[1],q[1])**2 >
                          dot(p[1],p[1])*dot(q[1],q[1])*Fraction(1,10000), "independent stereo is geometrically unresolved")
                    measured = intersect_stereo(p,q,ray_error)
                    motion_points[j].append(measured)
                    point_error = max(point_error,*(math.dist(measured,x) for x in (glb_point,independent_point,hit["worldPositionMetres"])))
                    image = originals[0][0]
                    check((display["width"],display["height"]) == (image["width"],image["height"]),
                          "conventional output must match the independent primary original viewport")
                    _,centroid = _ray(display,display["markerMoments"][j],originals[0][1]["projection"])
                    pixel_error = max(pixel_error,*(abs(x-y) for x,y in zip(c0,centroid,strict=True)))
                del posed
                if off_phase and not edit_valid:
                    edited = reader.pose(animation=0,time=float(when),overrides={nodes["child"][0]: {"rotation": b["editRotation"]}},
                                         include_geometry=True)
                    check(edited["independentEditApplied"] is True and
                          math.dist(retained_points[0],_pose_point(reader,edited,component_specs[0][0],component_specs[0][2],budget)[1]) <= maximum,
                          "editing the child in the actual reopened standard file must not move its parent-only region")
                    edit_valid = math.dist(retained_points[1],_pose_point(reader,edited,component_specs[1][0],component_specs[1][2],budget)[1]) >= minimum
                    del edited
    check(edit_valid, "at least one held-out off-key phase must support an independently chosen visible child-only edit")
    travel = min(max(math.dist(x,y) for x in points for y in points) for points in motion_points)
    return {"originalHashes": sorted(raw_hashes),"samples": len(b["originalPairs"]), "offKnot": off_grid,
            "pointErrorMicrometres": math.ceil(point_error*1_000_000), "travelMicrometres": math.floor(travel*1_000_000),
            "pixelErrorMilliPixels": math.ceil(pixel_error*1000), "independentEditApplied": edit_valid}


def compile_nested_orientation(*, binding, owner_policy, max_input_bytes):
    request, limits = recipe(binding)
    limits["independentEditApplied"] = True
    pairs = {
        "new_rig_motion": [("offKnot","minimumOffKnot","greater-or-equal"),
                           ("pointErrorMicrometres","pointErrorMicrometres","less-or-equal"),
                           ("travelMicrometres","minimumTravelMicrometres","greater-or-equal")],
        "editable_reimport": [("independentEditApplied","independentEditApplied","equal")],
        "playback": [("pixelErrorMilliPixels","pixelErrorMilliPixels","less-or-equal")],
    }
    instruments = []
    for key in OBSERVABLES:
        metric = _metric(key)
        checks = [("originalHashes","originalHashes","exact-set"),("samples","samples","equal"),*pairs[key]]
        descriptor = {"operation": "evaluation.measure/"+metric,"export_policy": deepcopy(owner_policy),"max_input_bytes": max_input_bytes,
            "specification": {"schema": "asterion.independent-measurement/1","metric": metric,"measure": "assertions","kind": "exact",
                "actual": "/conventional/"+OUTPUT,"truth": "/"+ADMISSION,"maximumElements": 4096,"maximumChecks": len(checks),
                "maximumLoss": 0,"checks": [{"actual": "/"+a,"truth": "/"+t,"relation": r} for a,t,r in checks],
                "observationScope": "Signed parent and child K06 original clocks, unchanged K01 skin, and independent stereo/APNG/edited GLB."}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    return {"schema": SCHEMA,"request": request,"truth": {BIND: deepcopy(binding),ADMISSION: limits},"independent_measurements": instruments}


def _scope(frozen):
    return (frozen.get("profile") == "E04" and frozen.get("gate") == "G06" and frozen.get("fixtures") == []
            and frozen.get("observables") == list(OBSERVABLES) and set(frozen.get("instruments",{})) == set(OBSERVABLES)
            and all(frozen["instruments"][k].get("identity") == _metric(k) for k in OBSERVABLES))


def validate_request(request, frozen, truth):
    binding = request.get(BIND)
    if binding is None:
        check(request.get("wp04Qualification") != SCHEMA and BIND not in truth, "keep the independently frozen original allocations")
        return None
    expected, limits = recipe(binding)
    check(_scope(frozen) and binding == truth.get(BIND) and truth.get(ADMISSION) == {**limits,"independentEditApplied": True}
          and all(request.get(k) == v for k,v in expected.items()), "original sources or actual connected qualification recipe changed")
    return binding


def seal(compiled, *, identity, evidence, independent_group, stratum, annex_clauses, instruments, budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request

    check(compiled["schema"] == SCHEMA and set(instruments) == {_metric(k) for k in OBSERVABLES}
          and all(isinstance(i,NativeIndependentInstrument) and i.metric == k for k,i in instruments.items())
          and all(map(_token,(identity,evidence,independent_group,stratum))),
          "independently authored exact signed measurement closure must be retained")
    task = dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="E04",
                request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row = {k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    frozen = {key: {"identity": i.metric,"owner": i.owner,"revision": i.revision,"kind": "exact"}
              for key,i in ((k,instruments[_metric(k)]) for k in OBSERVABLES)}
    row.update(gate="G06",fixtures=[],observables=list(OBSERVABLES),annexClauses=list(annex_clauses),instruments=frozen,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def measurement_input(task, frozen, observed):
    item = observed.conventional.get(OUTPUT)
    check(task["request"].get("wp04Qualification") == SCHEMA and _scope(frozen) and isinstance(item,dict),
          "this specific nested-skin instrument cannot replace the rest of G06")
    return {**task,"truth": {ADMISSION: task["truth"][ADMISSION]},
            "request": {"qualification": SCHEMA,"fullRequestDigest": frozen["requestDigest"],"fullTruthDigest": frozen["truthDigest"]}}, replace(
        observed,native_state={k: observed.native_state[k] for k in ("files","receiversBefore","receiversAfter")},
        receipts=[],conventional={OUTPUT: item})
