"""Future signed E04 event integration qualification; never run code-only."""
from copy import deepcopy
from fractions import Fraction
from hashlib import file_digest
import json
import os
from pathlib import Path
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def test_reopened_spatial_event_gates_precede_every_journaled_raster():
    filename = os.environ.get("ASTERION_WP04_SPATIAL_EVENTS_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case", "Exact source-built E04 and authorized positive and counterexample event schedules are required")
    case = json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema") != "asterion.wp04-spatial-events-case/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual product execution requires this fixture's explicit execution grant")
    library = NativeLibrary(case["nativeLibrary"])
    executable = Path(case["executable"])
    pins = case["sourceFiles"]
    assert any(Path(entry["path"]).resolve() == executable.resolve() for entry in pins)
    for entry in pins:
        with Path(entry["path"]).open("rb") as source:
            assert file_digest(source, "sha256").hexdigest() == entry["sha256"]

    def fraction(clock):
        return Fraction(clock["numerator"], clock["denominator"])

    def run(spec, scratch, *, expected):
        host = {**case["hostOptions"], "journal": str(Path(scratch) / "journal")}
        task = spec["id"]
        request = spec["request"]
        assert spec["continuation_protocol"] == "asterion.continuation/1"
        assert request["nativeSpatialEvents"] and request["nativeDynamics"] is not None
        assert request["nativeDynamics"]["periodic"] is False
        library.task({**host, "operation": "submit", "spec": spec})
        for _ in range(len(request["nativeDynamics"]["steps"]) + request["frameCount"] + 5):
            with library.open(executable, **case["openOptions"]) as session:
                session.request({**host, "method": "nativeTask", "operation": "run", "task": task})
            current = library.task({**host, "operation": "state", "task": task})
            checkpoint = current["checkpoint"]
            state = checkpoint["native_state"]
            task_status = current["task"]["status"]
            if task_status in ("failed", "completed"):
                break
            assert task_status == "queued", current
            assert state["outputs"] == []
            staged = checkpoint["continuation"]["spatial"]
            if staged["schema"] == "asterion.spatial-render-state/1":
                assert staged["spatialEvents"]["observation"]["complete"] is True
                retained = library.task({**host, "operation": "checkpoint", "task": task,
                    "stage": current["task"]["stage"]})
                assert retained["checkpoint"] == checkpoint
        else:
            raise AssertionError("Native spatial event journal did not terminate")
        if not expected:
            assert task_status == "failed"
            assert state["state"] == "spatial-event-obligations-unresolved"
            assert state["completedFrames"] == 0 and state["artifacts"] == [] and state["outputs"] == []
            return state["mechanicalFailure"]["spatialEvents"]
        assert task_status == "completed" and state["outputs"]
        construction = next(row["payload"] for row in state["objects"] if row["id"] == state["construction"])
        assert construction["mechanicalResult"]["converged"] is True
        assert len(construction["frameJournal"]) == request["frameCount"]
        return construction["spatialEvents"]

    positive = case["specification"]
    negative = deepcopy(positive)
    negative["id"] = case["negativeTaskId"]
    assert negative["id"] != positive["id"]
    negative["request"]["nativeSpatialEvents"] = case["counterexampleRequirements"]
    assert negative["request"]["nativeSpatialEvents"] != positive["request"]["nativeSpatialEvents"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="wp04-events-") as one, \
         tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="wp04-events-") as two:
        admitted = run(positive, one, expected=True)
        unresolved = run(negative, two, expected=False)
    assert admitted["observation"]["complete"] is True and unresolved["observation"]["complete"] is False
    assert admitted["bindingDigest"] != unresolved["bindingDigest"]
    assert admitted["observation"]["contactLoadOrGraspProved"] is False
    assert admitted["requirements"] == positive["request"]["nativeSpatialEvents"]
    expected = case["observedExactWindows"]
    for row in admitted["observation"]["sequences"]:
        assert [event["kind"] for event in row["observed"]] == ["reach", "hold", "release", "recover", "rest"]
        for actual, independent in zip(row["observed"], expected[row["id"]], strict=True):
            assert actual["state"] == "proved" and actual["solverIntervals"] > 0
            assert fraction(actual["clock"]["start"]) == fraction(independent["start"])
            assert fraction(actual["clock"]["end"]) == fraction(independent["end"])
    witness = case["counterexampleWitness"]
    actual = next(event for row in unresolved["observation"]["sequences"] if row["id"] == witness["id"]
        for event in row["observed"] if event["kind"] == witness["kind"])
    assert actual["state"] == "unresolved"
    assert actual[witness["failedPredicate"]] is False


def test_packaging_admits_read_only_original_algebraic_coulomb_source_observation():
    from asterion.knowledge_providers import _validate_program

    program={"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1",
        "operation":"observe-original-algebraic-coulomb-branches","warmStart":False,
        "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumIterations":16,
        "residualTolerance":1e-8}
    _validate_program(program,set())
