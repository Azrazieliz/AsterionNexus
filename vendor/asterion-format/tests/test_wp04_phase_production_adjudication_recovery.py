"""Deferred independent A/B journal, authority and deterministic replay qualification."""
from copy import deepcopy
from hashlib import file_digest
import json
import os
from pathlib import Path
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def test_reopen_after_one_pair_preserves_receipts_without_exposing_or_repeating_a_capture():
    filename = os.environ.get("ASTERION_WP04_PHASE_PRODUCTION_ADJUDICATION_RECOVERY_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04, signed A/B task and genuine held-out video are required")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.e04-phase-production-adjudication-recovery-case/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual product execution requires this fixture's explicit execution grant")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for pin in pins:
        with Path(pin["path"]).open("rb") as source:
            assert file_digest(source, "sha256").hexdigest() == pin["sha256"]
    task_spec = deepcopy(case["taskSpecification"])
    task = task_spec["id"]
    expected = case["independentActualCaptureWitnesses"]
    assert len(expected) >= 2
    assert task_spec["continuation_protocol"] == "asterion.continuation/1"
    assert task_spec["entry"]["operation"].startswith("observe/planar-phase-production-ab-task/")
    assert len(task_spec["request"]["histories"]) == len(expected)
    clips = case["clipRequests"]

    def connect(session):
        for clip in clips:
            assert clip["method"] == "clipAttach"
            assert session.request(clip)["receiverUnchanged"] is True

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="wp04-phase-production-recovery-") as directory:
        host = {**case["hostOptions"], "journal": str(Path(directory) / "journal")}
        library.task({**host, "operation": "submit", "spec": task_spec})
        previous = []
        committed = []
        frozen = None
        for cursor in range(len(expected) + 2):
            # No native process/session or computed raster survives the stage.
            with library.open(executable, **case["openOptions"]) as session:
                connect(session)
                session.request({**host, "method": "nativeTask", "operation": "run", "task": task})
            observed = library.task({**host, "operation": "state", "task": task})
            snapshot = observed["checkpoint"]
            state = snapshot["native_state"]
            stage_number = observed["task"]["stage"]
            if cursor == len(expected) + 1:
                assert observed["task"]["status"] == "completed"
                assert snapshot.get("continuation") is None
                assert state["schema"] == "asterion.planar-phase-production-adjudication-draft/1"
                assert state["state"] == case["expectedDraftState"]
                assert all(state[field] is False for field in ("signedProductionAdjudication","productionRepeatAuthorized","automaticEnrollment"))
                assert state["checks"] == [item["receipt"] for item in previous]
                assert not any(key in state for key in ("artifacts","objects","outputs","conditioned","control","originalMedia"))
                break
            assert observed["task"]["status"] == "queued"
            assert state["state"] == "unpublished-phase-adjudication-in-progress"
            assert state["completedCaptures"] == cursor
            assert state["artifacts"] == state["objects"] == state["outputs"] == []
            assert "checks" not in state
            frontier = snapshot["continuation"]
            assert frontier["schema"] == "asterion.planar-phase-production-adjudication-checkpoint/1"
            assert frontier["nextOrdinal"] == cursor
            assert len(frontier["receipts"]) == cursor
            if frozen is None:
                frozen = {key:frontier[key] for key in ("scope","authority","identityDigest","manifest")}
                assert frozen["authority"]["liftDigest"] == case["expectedExactLiftDigest"]
                assert frozen["authority"]["assignmentDigest"] == case["expectedExactAssignmentDigest"]
            assert all(frontier[key] == value for key,value in frozen.items())
            assert frontier["receipts"][:len(previous)] == previous
            if cursor:
                row = frontier["receipts"][-1]
                witness = expected[cursor-1]
                assert row["ordinal"] == cursor-1
                assert row["receipt"]["root"] == witness["root"]
                assert row["receipt"]["original"]["sha256"] == witness["sha256"]
                assert row["receipt"]["observation"]["state"] == witness["expectedState"]
            previous = frontier["receipts"]
            committed.append((stage_number,snapshot))
            if cursor == 1:
                library.task({**host, "operation": "pause", "task": task, "reason": {"fixture": "after-atomic-A-B-comparison"}})
                assert library.task({**host, "operation": "state", "task": task})["checkpoint"] == snapshot
                library.task({**host, "operation": "resume", "task": task})
        else:
            raise AssertionError("No exact terminal phase adjudication report")
        for stage_number, snapshot in committed:
            reopened = library.task({**host, "operation": "checkpoint", "task": task, "stage": stage_number})
            assert reopened["checkpoint"] == snapshot
