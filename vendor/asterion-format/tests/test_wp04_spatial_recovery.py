"""Deferred real E04 authored-path journal fixture; never run in code-only phase."""
from copy import deepcopy
from fractions import Fraction
from hashlib import file_digest, sha256
import os
from pathlib import Path
import tempfile

import json

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_artwork_motion_native import read_apng_clock


def test_reopen_authored_nonperiodic_mechanics_before_rendering_the_same_path():
    path = os.environ.get("ASTERION_WP04_SPATIAL_RECOVERY_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04 and authorized native recovery case are required")
    case = json.loads(Path(path).read_text("utf-8"))
    if case.get("schema") != "asterion.wp04-spatial-recovery-case/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual product execution requires this fixture's explicit execution grant")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for entry in pins:
        with Path(entry["path"]).open("rb") as source:
            assert file_digest(source,"sha256").hexdigest() == entry["sha256"]
    spec = deepcopy(case["specification"])
    task = spec["id"]
    request = spec["request"]
    assert spec["continuation_protocol"] == "asterion.continuation/1"
    assert request["outputFormat"] == "apng" and request["nativeDynamics"]["periodic"] is False
    expected_steps = len(request["nativeDynamics"]["steps"])
    assert expected_steps >= 2
    style_request = request.get("nativeSpatialStyle")
    def clock(value):
        return Fraction(value["numerator"], value["denominator"]) if isinstance(value, dict) else Fraction(str(value))
    style_times = {clock(value) for value in style_request["times"]} if style_request else set()
    if style_request:
        assert style_times and len(style_times) == len(style_request["times"])
        reference = {clock(row["time"]): row for row in case["independentStyleWitnesses"]}
        assert set(reference) == style_times
    expected_frames = request["frameCount"]
    assert expected_frames >= 2
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="wp04-spatial-") as scratch:
        host = {**case["hostOptions"], "journal": str(Path(scratch) / "journal")}
        library.task({**host, "operation": "submit", "spec": spec})
        mechanics, raster, historical, scene_archives = [], [], [], []
        paused = False
        style_paused = False
        for _ in range(expected_steps + expected_frames + 7):
            # Do not keep an invocation, cache or solver object alive between steps.
            with library.open(executable, **case["openOptions"]) as session:
                result = session.request({**host, "method": "nativeTask", "operation": "run", "task": task})
                assert "incomplete" not in result, result
            observed = library.task({**host, "operation": "state", "task": task})
            checkpoint = observed["checkpoint"]
            state = checkpoint["native_state"]
            stage_number = observed["task"]["stage"]
            historical.append((stage_number, checkpoint))
            status = observed["task"]["status"]
            if status == "completed":
                break
            assert status == "queued", observed
            assert not state["outputs"]
            if checkpoint["phase"] == "retained-native-solver-step":
                assert state["completedFrames"] == 0
                mechanics.append(state["completedMechanicalSteps"])
                native = checkpoint["continuation"]["spatial"]
                assert native["schema"] == "asterion.spatial-solve-state/3"
                assert len(native["frames"]) == mechanics[-1] == len(native["definitions"])
                assert native["clock"] == (native["definitions"][-1]["clock"]["end"] if native["definitions"] else
                    {"numerator": 0, "denominator": 1})
                if native["frames"]:
                    assert native["definitions"][-1]["collisionGeometry"] is None
                    assert native["current"] == native["frames"][-1]["state"]
                    assert native["frames"][-1]["continuousVerification"] is not None
                if mechanics[-1] == 1 and not paused:
                    library.task({**host, "operation": "pause", "task": task, "reason": {"fixture": "mid-mechanical-solve"}})
                    frozen = library.task({**host, "operation": "state", "task": task})
                    assert frozen["checkpoint"] == checkpoint
                    library.task({**host, "operation": "resume", "task": task})
                    paused = True
            elif checkpoint["phase"] == "retained-one-spatial-frame":
                assert state["completedMechanicalSteps"] == expected_steps
                raster.append(state["completedFrames"])
                frame = checkpoint["continuation"]["spatial"]["frames"][-1]
                witness = frame.get("nativeStyleObservation")
                assert (witness is not None) == (clock(frame["time"]) in style_times)
                if witness is not None:
                    assert clock(witness["clock"]) == clock(frame["time"])
                    assert witness["namespace"] == style_request["source"]["namespace"]
                    assert witness["revision"] == style_request["source"]["revision"]
                    if not style_paused:
                        library.task({**host, "operation": "pause", "task": task,
                                      "reason": {"fixture": "after-actual-K04-observation"}})
                        assert library.task({**host, "operation": "state", "task": task})["checkpoint"] == checkpoint
                        library.task({**host, "operation": "resume", "task": task})
                        style_paused = True
            elif checkpoint["phase"] == "retained-native-spatial-alternate":
                assert state["completedFrames"] == expected_frames
                record = checkpoint["continuation"]["spatial"]["conventionalScene"]
                assert record["state"] in {"available", "unavailable"}
                scene_archives.append((stage_number, record))
                if record["state"] == "available":
                    pin = record["pin"]
                    selected = library.task({**host, "operation": "resolveArtifact", "task": task,
                                             "name": pin["name"], "sha256": pin["sha256"], "stage": stage_number})
                    details = library.task({**host, "operation": "artifactInfo", "task": task,
                                           "artifact": selected["artifact"], "stage": selected["stage"]})
                    assert details["bytes"] > 20
                else:
                    assert record["pin"] is None
        else:
            raise AssertionError("Native continuation did not reach its declared terminal stage")
        assert paused and mechanics == list(range(expected_steps + 1))
        assert raster == list(range(1, expected_frames + 1))
        assert len(scene_archives) == 1
        _, scene_archive = scene_archives[0]
        if case.get("expectIndependentSceneAlternate"):
            assert scene_archive["state"] == "available"
        output = next(row["payload"] for row in state["objects"] if row["id"] in state["outputs"])
        if scene_archive["state"] == "available":
            assert next(item["resource"] for item in output["exports"] if item["format"] == "glb") == scene_archive["pin"]["id"]
        else:
            assert not any(item["format"] == "glb" for item in output["exports"])
        for number, old in historical:
            reopened = library.task({**host, "operation": "checkpoint", "task": task, "stage": number})
            assert reopened["checkpoint"] == old
        construction = next(row["payload"] for row in state["objects"] if row["id"] == state["construction"])
        gear_choice = request.get("nativeCharacterElements")
        if gear_choice:
            witness = case["independentEquipmentWitness"]
            assert request.get("nativeScene") is None, "exercise the explicit input, not a legacy supplement"
            rest_scene = construction["spatialRevision"]["restScene"]
            animated = construction["scene"]
            assert rest_scene["nativeCharacterSource"]["bindingGeometryDigest"] == witness["bodyBindingGeometryDigest"]
            assert animated["nativeCharacterSource"] == rest_scene["nativeCharacterSource"]
            def elements_in(scene):
                return [row for row in scene["nativeCharacterSupplements"]
                        if isinstance(row.get("originalIsolation"), dict)
                        and row["originalIsolation"].get("schema") == "asterion.element-isolation/1"]
            carried = elements_in(animated)
            assert carried == elements_in(rest_scene)
            if request.get("retainedSceneSource"):
                assert animated["nativeRetainedScene"] == rest_scene["nativeRetainedScene"]
                assert all(animated["nativeRetainedScene"][key] == request["retainedSceneSource"][key]
                           for key in ("namespace", "revision"))
            keyed = {row["independentCharacterElementSource"]["object"]: row for row in carried}
            assert len(keyed) == len(carried) == len(witness["elements"])
            assert set(keyed) == {element["object"] for element in witness["elements"]}
            scene_components = {part["id"] for part in animated["components"]}
            for element in witness["elements"]:
                row = keyed[element["object"]]
                pin = row["independentCharacterElementSource"]
                assert all(pin[key] == element[key] for key in ("namespace", "revision"))
                assert row["nativeCharacterGeometryUnchanged"] is True
                assert row["nativeCharacterRigUnchanged"] is True
                assert row["canonicalMutation"] is False
                assert set(row["independentAdditionalComponentIds"]) == set(element["componentIds"])
                assert set(element["componentIds"]) <= scene_components
        observations = construction["nativeStyleObservations"]
        assert {clock(row["clock"]) for row in observations} == style_times
        assert len(observations) == len(style_times)
        if style_request:
            assert style_paused
            assert observations == [frame["nativeStyleObservation"] for frame in construction["frameJournal"]
                                    if frame.get("nativeStyleObservation") is not None]
            for row in observations:
                expected = reference[clock(row["clock"])]
                assert row["result"]["sourceComponent"] == expected["sourceComponent"]
                assert row["result"]["role"] == expected["role"]
                assert row["result"]["probeVisibility"] == expected["probeVisibility"]
        assert construction["mechanicalResult"]["frames"] == historical[expected_steps][1]["continuation"]["spatial"]["frames"]
        assert all(definition["collisionGeometry"] == construction["mechanicalResult"]["collisionGeometry"]
                   for definition in construction["mechanicalResult"]["definitions"])
        exported = next(row for row in state["artifacts"] if row["filename"].endswith(".apng"))
        artifact = exported["taskArtifactName"] if "taskArtifactName" in exported else (
            spec["entry"]["namespace"] + "@" + spec["entry"]["revision"] + "/" + exported["id"])
        selected = library.task({**host, "operation": "resolveArtifact", "task": task,
                                 "name": artifact, "sha256": exported["sha256"], "stage": stage_number})
        query = {**host, "task": task, "artifact": selected["artifact"], "stage": selected["stage"]}
        info = library.task({**query, "operation": "artifactInfo"})
        size = info["bytes"]
        data = bytearray()
        for start in range(0, size, 65536):
            part = library.task({**query, "operation": "readArtifact", "start": start, "end": min(size, start + 65536)})
            assert part["actual"]
            data.extend(part["bytes"])
        assert sha256(data).hexdigest() == exported["sha256"]
        clock = read_apng_clock(data)
        assert len(clock) == expected_frames
        assert sum(clock) == Fraction(*case["expectedDuration"])
