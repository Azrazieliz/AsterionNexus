"""Future fixtures for real phase inputs and independently measured cubic jets."""

import unittest
from copy import deepcopy
from pathlib import Path
import json
import os

from asterion.owned.animation_phase_native import compile_continuous_seam_observer, compile_phase_features
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
import test_knowledge_portable as portable_fixtures


POLICY = {"schema": "asterion.planar-phase-policy/1", "maximumPeriodFrames": 120,
    "maximumWindowSamples": 16, "maximumHarmonics": 8, "maximumCoordinates": 8, "maximumCells": 16}


def exact(numerator, denominator=1):
    return {"numerator": numerator, "denominator": denominator}


class NativePlanarPhase(unittest.TestCase):
    _seed = portable_fixtures.PortableKnowledgeTests._seed
    _public = portable_fixtures.PortableKnowledgeTests._public
    setUp = portable_fixtures.PortableKnowledgeTests.setUp
    invoke = portable_fixtures.PortableKnowledgeTests.invoke
    write_fixture = portable_fixtures.PortableKnowledgeTests.write_fixture

    def test_exact_overlap_after_crossing_the_cycle_has_the_same_phase_bits(self):
        body = compile_phase_features(POLICY)
        outputs = ["schema", "phase", "frameResidues", "channelOrder", "periodFrames", "strideFrames",
            "operatorEvidenceAcquired", "productionRepeatAuthorized"]
        request = {"periodFrames": 12, "strideFrames": 2, "sampleCount": 4, "harmonics": 2}
        a = self.invoke(body, {**request, "originFrame": -4}, outputs)
        b = self.invoke(body, {**request, "originFrame": 8}, outputs)
        c = self.invoke(body, {**request, "originFrame": 0}, outputs)
        self.assertEqual(a, b)
        self.assertEqual(a["frameResidues"], [8, 10, 0, 2])
        self.assertEqual(c["frameResidues"], [0, 2, 4, 6])
        self.assertEqual(a["phase"]["shape"], [1, 4, 4])
        for channel in range(4):
            self.assertEqual(a["phase"]["values"][4*channel+2:4*channel+4],
                c["phase"]["values"][4*channel:4*channel+2])
        self.assertFalse(a["productionRepeatAuthorized"])
        with self.assertRaisesRegex(Exception, "nonaliased-harmonic-admission"):
            self.invoke(body, {**request, "originFrame": 0, "harmonics": 3}, outputs)

    def test_equal_terminal_raster_values_are_not_equal_cubic_velocities(self):
        body = compile_continuous_seam_observer(POLICY)
        outputs = ["schema", "state", "distinctEndpointCells", "period", "startJet", "terminalJet", "seam",
            "interiorJoins", "exactInteriorC1", "nonconstant", "curveDigest", "signedSourceAuthorityVerified",
            "rasterBindingProved", "productionRepeatAuthorized"]
        source = {"schema": "asterion.planar-continuous-phase-trajectory/1", "clockUnit": "s",
            "period": exact(3), "coordinates": ["actual-planar-displacement"], "segments": [
                {"id": "early-generated-cell", "start": exact(0), "end": exact(1),
                    "controls": [[exact(0), exact(1,3), exact(1,3), exact(1)]]},
                {"id": "terminal-generated-cell", "start": exact(1), "end": exact(3),
                    "controls": [[exact(1), exact(7,3), exact(-2,3), exact(0)]]},
            ]}
        actual = self.invoke(body, {"trajectory": source}, outputs)
        self.assertEqual(actual["state"], "exact-moving-coordinate-C1-cycle")
        self.assertEqual(actual["seam"], {"positionExact": True, "velocityExact": True})
        self.assertEqual(actual["startJet"]["velocity"], [exact(1)])
        self.assertEqual(actual["terminalJet"]["velocity"], [exact(1)])
        self.assertTrue(actual["exactInteriorC1"])
        self.assertFalse(actual["productionRepeatAuthorized"])
        wrong = deepcopy(source)
        wrong["segments"][1]["controls"][0][2] = exact(2,3)
        open_seam = self.invoke(body, {"trajectory": wrong}, outputs)
        self.assertEqual(open_seam["terminalJet"]["velocity"], [exact(-1)])
        self.assertEqual(open_seam["seam"], {"positionExact": True, "velocityExact": False})
        self.assertTrue(open_seam["exactInteriorC1"])
        self.assertEqual(open_seam["state"], "not-qualified-as-moving-C1-cycle")
        wrong = deepcopy(source)
        wrong["segments"][1]["id"] = wrong["segments"][0]["id"]
        with self.assertRaisesRegex(Exception, "distinct-native-cells-cover"):
            self.invoke(body, {"trajectory": wrong}, outputs)


def test_frozen_independently_adjudicated_phase_lift_reaches_owned_flow_and_codec():
    location = os.environ.get("ASTERION_PHASE_LIFT_QUALIFICATION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Exact signed fitted phase lift, independent check and owned base field required")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-lift-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual learned phase execution requires the separately authorized phase")
    library = NativeLibrary(case["nativeLibrary"])
    with library.open(case["executable"], **case["openOptions"]) as session:
        for request in case["clipRequests"]:
            assert request["method"] == "clipAttach"
            assert session.request(request)["receiverUnchanged"] is True
        request = deepcopy(case["windowRequest"])
        assert request["method"] == "nativeInvoke" and request["operation"].startswith("produce/planar-phase-conditioned-window/")
        first = session.request(request)["result"]
        request["inputs"]["originFrame"] += request["inputs"]["periodFrames"]
        cycled = session.request(request)["result"]
        assert first["schema"] == "asterion.planar-phase-conditioned-window/1"
        assert first["state"] == "unaccepted-phase-conditioned-candidate"
        assert first["liftPin"] == case["liftPin"] and first["calibrationPin"] == case["calibrationPin"]
        assert first["liftPin"]["namespace"] != first["calibrationPin"]["namespace"]
        assert first["nativeModelRevision"] == case["baseModelRevision"]
        assert first["operatorEvidenceAcquired"] is True
        assert first["productionRepeatAuthorized"] is False and first["rasterBindingProved"] is False
        assert first["phase"] == cycled["phase"] and first["sourceLatent"] == cycled["sourceLatent"]
        assert first["latent"] == cycled["latent"] and first["media"] == cycled["media"]
        source = first["sourceLatent"]
        _, channels, frames, height, width = source["shape"]
        assert len(source["values"]) == channels*frames*height*width
        assert any(len({source["values"][(ch*frames+frame)*height*width] for frame in range(frames)})>1 for ch in range(channels))
        assert first["latent"]["shape"] == source["shape"]
        assert first["fitScope"]["latentShape"] == source["shape"]
        assert first["fitScope"]["sourceShape"] == first["media"]["shape"]
        assert first["fitScope"]["strideFrames"] == first["phase"]["strideFrames"]
        assert first["fitScope"]["sourceProjection"] == "temporal-owned-codec-encode-spatial-channel-mean"
        assert any(sample != first["media"]["values"][0] for sample in first["media"]["values"])


def test_frozen_long_phase_clip_reopens_exact_emitted_clock_and_one_pass_apng():
    from fractions import Fraction
    import struct
    from test_wp04_planar_correction_qualification import _resource, _value, _window, read_apng_clock

    location = os.environ.get("ASTERION_LONG_PHASE_QUALIFICATION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Exact signed long phase candidate and independently reopened conventional export required")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-long-phase-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual learned phase execution requires the separately authorized phase")
    source = case["candidate"]
    library = NativeLibrary(case["nativeLibrary"])
    with library.open(source["package"], **source["openOptions"]) as session:
        phase = _value(session, source, "/payload/standalonePhaseCandidate")
        timeline = _value(session, source, "/payload/animationSourceState")
        journal = _value(session, source, "/payload/frameJournal")
        lay = phase["sampledCyclicCut"]
        rows = timeline["nativeWindows"]
        duration = Fraction(timeline["delay"]["numerator"], timeline["delay"]["denominator"])
        total = timeline["frameCount"]
        assert timeline["operation"].startswith("produce/planar-phase-conditioned-animation-task/")
        assert [row["index"] for row in journal] == list(range(total))
        assert timeline["motionBound"] is False
        assert all(row["duration"] == timeline["delay"] for row in journal)
        assert phase["authority"] == case["expectedAuthority"] == lay["phaseAuthority"]
        assert lay["preTerminalComparison"]["passed"] and lay["postTerminalComparison"]["passed"]
        assert lay["entryWindow"] == rows[0]["sampleDigest"] and lay["exitWindow"] == rows[-1]["sampleDigest"]
        assert lay["firstContextResidues"] != lay["terminalContextResidues"]
        assert lay["exitContextOrigin"] != lay["terminalOrigin"]
        assert lay["terminalFrameIsEmitted"] is False
        assert lay["continuousDecodedVisibleStateProved"] is False and lay["productionRepeatAuthorized"] is False
        assert phase["repeatingOutput"] is False
        assert Fraction(lay["terminalTime"]["numerator"], lay["terminalTime"]["denominator"]) == total*duration
        first, prep = _window(session, source, rows[0], case["maximumWindowBytes"])
        last, final = _window(session, source, rows[-1], case["maximumWindowBytes"])
        assert first["firstFrame"] == 0 and prep["originFrame"] < 0
        assert last["firstFrame"] + last["shape"][2] == total
        assert final["originFrame"] == lay["exitContextOrigin"]
        playable = _resource(session, source, source["playableResource"], source["playableSha256"], case["maximumPlayableBytes"])
    assert read_apng_clock(playable) == [duration]*total
    cursor = 8
    animation_chunks = []
    while cursor < len(playable):
        size = struct.unpack_from(">I", playable, cursor)[0]
        assert cursor + 12 + size <= len(playable)
        if playable[cursor+4:cursor+8] == b"acTL":
            animation_chunks.append(struct.unpack_from(">II", playable, cursor+8))
        cursor += size+12
    assert cursor == len(playable) and animation_chunks == [(total,1)]
