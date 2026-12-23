"""Deferred signed actual learned-phase rational subframe witnesses."""
from copy import deepcopy
from fractions import Fraction
from hashlib import file_digest, sha256
import json
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_planar_correction_qualification import _value


def test_seeks_actual_fractional_learned_raster_and_refuses_a_mismatched_learned_anchor():
    filename = os.environ.get("ASTERION_WP04_LEARNED_SUBFRAME_QUALIFICATION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04, enrolled phase lift and signed emitted animation are required")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-learned-subframe-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual learned phase execution requires the separately authorized phase")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for pin in pins:
        with Path(pin["path"]).open("rb") as source:
            assert file_digest(source, "sha256").hexdigest() == pin["sha256"]

    def fraction(expr):
        return Fraction(expr["numerator"], expr["denominator"])

    candidate = case["candidate"]
    request = deepcopy(case["seekRequest"])
    assert request["method"] == "nativeInvoke" and request["operation"].startswith("seek/planar-phase-learned-subframe/")
    assert request["inputs"]["fraction"] == {"numerator":1,"denominator":2}
    with library.open(executable, **case["openOptions"]) as session, \
         library.open(candidate["package"], **candidate["openOptions"]) as source:
        for clip in case["clipRequests"]:
            assert clip["method"] == "clipAttach"
            assert session.request(clip)["receiverUnchanged"] is True
        signed = _value(source,candidate,"/payload/phaseLearnedSubframe")
        original = _value(source,candidate,"/payload/phaseRasterReplay")
        assert signed["operation"] == request["operation"]
        assert signed["exactOriginalsRequired"] is True
        assert signed["rasterReplayOperation"] == original["operation"]
        measured = session.request(request)["result"]
        request["inputs"]["fraction"] = {"numerator":2,"denominator":4}
        equivalent = session.request(request)["result"]
        assert measured == equivalent
        assert measured["state"] == "sampled-learned-interior-bound-to-retained-anchors"
        assert measured["phaseAuthority"] == signed["authority"]
        assert measured["leftFrame"] == request["inputs"]["leftFrame"]
        assert measured["rightFrame"] == (measured["leftFrame"] + 1) % original["frameCount"]
        assert fraction(measured["exactTime"]) == fraction(signed["delay"])*(Fraction(measured["leftFrame"]) + Fraction(1,2))
        raster = measured["raster"]
        assert sha256(bytes(raster["bytes"]["nativeBytes"])).hexdigest() == raster["sha256"]
        assert raster["sha256"] == measured["observation"]["sampleSha256"]
        assert measured["observation"]["leftDecodedPixelsExact"] is True
        assert measured["observation"]["rightDecodedEndpointWithinPolicy"] is True
        assert measured["observation"]["interiorDifferenceFromLinearReference"]["rms"] > case["minimumDirectedActualDifference"]
        assert measured["learnedContinuousTrajectoryProved"] is False
        assert measured["conventionalRepeatAuthorized"] is False
        adverse = session.request(case["negativeSeekRequest"])["result"]
        assert adverse["state"] == case["expectedNegativeState"]
        assert adverse["raster"] is None and adverse["observation"]["passed"] is False
