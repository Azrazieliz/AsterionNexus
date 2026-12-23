"""Deferred real signed-original E04 phase acquisition qualification."""
from copy import deepcopy
from fractions import Fraction
from hashlib import file_digest
import json
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def test_actual_signed_capture_codec_split_and_independent_check_do_not_self_seal():
    filename = os.environ.get("ASTERION_WP04_PHASE_LIFT_ACQUISITION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04, actual phase-aligned capture sources and independent authorized grants required")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-lift-acquisition-case/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual product execution requires this fixture's explicit execution grant")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for pin in pins:
        with Path(pin["path"]).open("rb") as source:
            assert file_digest(source, "sha256").hexdigest() == pin["sha256"]
    request = deepcopy(case["request"])
    assert request["method"] == "nativeInvoke" and request["operation"].startswith("acquire/planar-phase-lift/")
    with library.open(executable, **case["openOptions"]) as session:
        for clip in case["clipRequests"]:
            assert clip["method"] == "clipAttach"
            assert session.request(clip)["receiverUnchanged"] is True
        result = session.request(request)["result"]
    assert result["schema"] == "asterion.planar-phase-fit-candidate/1"
    assert result["productionQualification"] == "requires-separately-signed-actual-production-adjudication"
    assert result["productionRepeatAuthorized"] is False
    assert result["candidateLift"]["baseModelRevision"] == case["expectedOwnedModelRevision"]
    fit_scope = result["candidateLift"]["fitScope"]
    assert fit_scope["schema"] == "asterion.planar-phase-lift-fit-scope/1"
    assert fit_scope["featureClock"] == "codec-cell-start-on-retained-original-packet-lattice"
    assert result["fit"]["checkedOperator"] is True
    assert len(result["fit"]["calibration"]) == len(result["enrollment"]["calibrationEvidence"])
    assert len(result["fit"]["checks"]) == len(result["enrollment"]["checkingEvidence"])
    independent = case["independentActualCaptureWitnesses"]
    assert len(independent) == len(result["measurements"])
    def rational(value):
        return Fraction(value["numerator"], value["denominator"])
    for row in result["measurements"]:
        observed = row["observation"]
        witness = independent[row["root"]]
        assert row["partition"] == witness["partition"]
        assert row["original"]["sha256"] == observed["sourceSha256"] == witness["sha256"]
        assert observed["temporalPixelsVary"] is True and observed["frameReuse"] is False
        assert observed["terminalFrame"] - observed["phaseZeroFrame"] == observed["periodFrames"]
        assert rational(observed["startTime"]) == rational(witness["startTime"])
        assert rational(observed["endTime"]) == rational(witness["endTime"])
        assert row["statistics"]["spatialResidualRetained"] is True
        assert row["statistics"]["latentShape"] == fit_scope["latentShape"]
        assert observed["endFrameInclusive"] - observed["startFrame"] + 1 == fit_scope["sourceShape"][2]
        assert row["phase"]["strideFrames"] == fit_scope["strideFrames"]
    assert len({item["pixelWindowDigest"] for item in result["measurements"]}) == len(independent)
    assert all(row["truePhaseError"] < row["shuffledPhaseError"] for row in result["fit"]["checks"])

    exposure = result["candidateLift"]["fitExposure"]
    groups = [{*row["observation"]["exactChangingNonuniformFramePairs"]} for row in result["measurements"]]
    all_pairs = set().union(*groups)
    assert len(all_pairs) == sum(map(len, groups))
    assert set(exposure["exactChangingNonuniformFramePairs"]) == all_pairs
    assert result["fit"]["distinctDecodedChangingFramePairs"] == len(all_pairs)
