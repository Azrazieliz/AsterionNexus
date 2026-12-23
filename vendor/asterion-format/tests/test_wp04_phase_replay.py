"""Deferred native seek against actual emitted signed E04 phase PNG keys."""
import json
import os
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_planar_correction_qualification import _resource, _value


def test_frozen_signed_authored_replay_preserves_exact_keys_and_reopens_a_true_fractional_seek():
    location = os.environ.get("ASTERION_PHASE_RASTER_REPLAY_QUALIFICATION_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Exact emitted phase candidate and an admitted replay contract are required")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-raster-replay-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual retained raster replay requires the separate execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    candidate = case["candidate"]
    with (
        library.open(case["executable"], **case["openOptions"]) as session,
        library.open(candidate["package"], **candidate["openOptions"]) as output,
    ):
        for clip in case.get("clipRequests", []):
            assert clip["method"] == "clipAttach"
            assert session.request(clip)["receiverUnchanged"] is True
        authored = _value(output, candidate, "/payload/phaseRasterReplay")
        first = authored["frames"][0]
        first_bytes = _resource(output, candidate, first["resource"], first["sha256"], case["maximumPngBytes"])
        delay = Fraction(authored["delay"]["numerator"], authored["delay"]["denominator"])
        period = authored["period"]
        request = deepcopy(case["replayRequest"])
        assert request["method"] == "nativeInvoke" and request["operation"] == authored["operation"]
        seek = request["inputs"]
        for time in ({"numerator": 0, "denominator": 1}, period):
            seek.update(mode="render", time=time)
            exact = session.request(request)["result"]
            original = bytes(exact["raster"]["bytes"]["nativeBytes"])
            assert original == first_bytes
            assert exact["raster"]["sha256"] == sha256(first_bytes).hexdigest()
            assert exact["observation"]["sourcePngByteExact"] is True
            assert exact["frameKeys"] == [0]
        time = -delay / 2
        seek.update(mode="render", time={"numerator": time.numerator, "denominator": time.denominator})
        actual = session.request(request)["result"]
        assert actual["observation"]["sourcePngByteExact"] is False
        assert actual["observation"]["seek"]["leftFrame"] == authored["frameCount"] - 1
        assert actual["observation"]["seek"]["segmentPhase"] == {"numerator": "1", "denominator": "2"}
        assert 3 <= len(actual["frameKeys"]) <= 4
        seek.update(mode="observe-cut", time=None)
        observation = session.request(request)["result"]
        proof = observation["observation"]
        assert proof["independentlyMaterializedCells"] == [[authored["frameCount"] - 1, 0], [0, 1]]
        assert proof["allComparedPremultipliedVisibleJetsExact"] is True
        assert proof["pixels"] == authored["width"] * authored["height"]
        assert proof["positionMismatches"] == proof["firstDerivativeMismatches"] == 0
        assert proof["learnedTemporalSemanticEquivalence"] is False
        assert observation["conventionalRepeatAuthorized"] is False
