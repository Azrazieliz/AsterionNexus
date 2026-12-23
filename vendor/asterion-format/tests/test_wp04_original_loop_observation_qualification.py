"""Deferred actual signed-capture E04 sampled loop acquisition witness."""
import json
import os
from copy import deepcopy
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def test_frozen_original_loop_histories_fit_and_hold_out_real_terminal_stencils():
    case_path = os.environ.get("ASTERION_ORIGINAL_LOOP_OBSERVATION_QUALIFICATION_CASE")
    if not case_path:
        raise OwnedFault("unacquired_acceptance_case", "Independent E04 original captures and signed adjudications are required")
    case = json.loads(Path(case_path).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-original-loop-observation-qualification/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Original E04 loop observation needs its separately authorized execution phase")
    library = NativeLibrary(case["nativeLibrary"])
    with library.open(case["executable"], **case["openOptions"]) as session:
        for declaration in case["clipRequests"]:
            assert declaration["method"] == "clipAttach"
            assert session.request(declaration)["receiverUnchanged"] is True
        request = deepcopy(case["observationRequest"])
        assert request["method"] == "nativeInvoke" and request["operation"].startswith("acquire/planar-loop-observation/")
        histories = request["inputs"]["histories"]
        witness = session.request(request)["result"]
        assert witness["schema"] == "asterion.planar-loop-observation-acquisition/1"
        assert witness["state"] == "independently-observed-sampled-envelope"
        assert witness["admittedEnvelope"] == witness["candidateEnvelope"]
        assert witness["fittedOnlyFromPositiveHistories"] is True
        assert witness["continuousDerivativeProved"] is False
        assert witness["learnedPeriodicConditioningAcquired"] is False
        assert witness["productionRepeatAuthorized"] is False
        observations = witness["observations"]
        assert len(observations) == len(histories)
        assert len({item["originalSha256"] for item in observations}) == len(histories)
        assert all(item["capturePin"]["namespace"] != item["referencePin"]["namespace"] for item in observations)
        for row in observations:
            observed = row["observation"]
            clock = observed["clock"]
            assert clock["terminalDistinctSample"] is True
            assert len(set(clock["sourceFrameIndices"])) == 6
            assert clock["start"] != clock["terminal"]
            assert observed["playbackRepeatAuthorized"] is False
        check = witness["heldoutChecks"]
        assert any(row["referenceClassification"] == "closed" for row in check)
        open_checks = [row for row in check if row["referenceClassification"] == "open"]
        assert open_checks and all(row["stencilsResolved"] and row["withinFittedEnvelope"] is False for row in open_checks)
        assert all(row["passes"] for row in check)
        # Reusing a real signed observation in both inputs cannot be made
        # independent by a new transport request or a different array slot.
        request["inputs"]["histories"] = [*histories[:-1], deepcopy(histories[0])]
        try:
            session.request(request)
        except Exception as error:
            assert "distinct" in str(error)
        else:
            raise AssertionError("A duplicated original was admitted as independent calibration evidence")
