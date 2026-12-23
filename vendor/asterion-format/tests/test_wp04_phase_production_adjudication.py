"""Deferred exact independently signed E04 A/B original evaluation."""
from hashlib import file_digest
import json
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def test_a_b_uses_independent_packet_capture_and_preserves_a_negative_without_self_sealing():
    filename = os.environ.get("ASTERION_WP04_PHASE_PRODUCTION_ADJUDICATION_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04, signed frozen assignment, provisional lift, and actual held-out video are required")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-production-adjudication-case/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual product execution requires this fixture's explicit execution grant")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for pin in pins:
        with Path(pin["path"]).open("rb") as source:
            assert file_digest(source, "sha256").hexdigest() == pin["sha256"]
    request = case["request"]
    assert request["method"] == "nativeInvoke" and request["operation"].startswith("observe/planar-phase-production-ab/")
    with library.open(executable, **case["openOptions"]) as session:
        for clip in case["clipRequests"]:
            assert clip["method"] == "clipAttach"
            assert session.request(clip)["receiverUnchanged"] is True
        actual = session.request(request)["result"]
    assert actual["schema"] == "asterion.planar-phase-production-adjudication-draft/1"
    assert actual["state"] == "negative-or-unresolved-production-checks"
    assert actual["assignment"] == case["expectedIndependentAssignment"]
    assert actual["baseModelRevision"] == case["expectedModelRevision"]
    assert actual["assignment"]["namespace"] != actual["liftPin"]["namespace"]
    assert actual["signedProductionAdjudication"] is False
    assert actual["productionRepeatAuthorized"] is False and actual["automaticEnrollment"] is False
    assert not any(key in actual for key in ("artifacts", "objects", "outputs", "media", "bytes"))
    checks = actual["checks"]
    independent = case["independentActualCaptureWitnesses"]
    assert [row["root"] for row in checks] == [row["root"] for row in independent]
    assert len({row["pixelWindowDigest"] for row in checks}) == len(checks)
    observed_pairs = [set(row["originalPacketClock"]["exactChangingNonuniformFramePairs"]) for row in checks]
    assert len(set().union(*observed_pairs)) == sum(map(len, observed_pairs))
    assert actual["transitionIndependence"]["schema"] == "asterion.native-decoded-changing-frame-pairs/1"
    assert actual["transitionIndependence"]["duplicateFound"] is False
    assert actual["transitionIndependence"]["comparedUniquePairs"] >= sum(map(len, observed_pairs))
    assert any(row["admitted"] for row in checks) and any(not row["admitted"] for row in checks)
    for current, witness in zip(checks, independent, strict=True):
        report = current["observation"]
        assert current["original"]["sha256"] == witness["sha256"]
        assert current["originalPacketClock"]["actualPacketClock"] is True
        assert report["framesIndependentlyReopenedPerArm"] == actual["fitScope"]["sourceShape"][2]
        assert report["state"] == witness["expectedState"]
        assert report["continuousTrajectoryOrCreativeQualityQualified"] is False
        period = current["originalPacketClock"]["periodFrames"]
        assert current["controlResidues"] == [(frame + actual["fitScope"]["strideFrames"]) % period
            for frame in current["trueResidues"]]
