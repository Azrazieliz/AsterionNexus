"""Future native Creator-memory acceptance against actual admitted files.

This source is not executed during code-only implementation. The independently
prepared case supplies real signed E09/evaluator files, original source grants,
and the expected source/work allocation; it supplies no mock Creator result.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import json
import os
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from asterion.store import Fault


@pytest.fixture
def actual_creator_memory():
    location = os.environ.get("ASTERION_CREATOR_EXPERIENCE_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Future execution requires the actual frozen Creator experience case")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.creator-experience-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "The independent Creator memory acceptance run is not authorized")
    original = Path(case["ownerFile"])
    checksum = sha256()
    with original.open("rb") as source:
        for block in iter(lambda: source.read(65536), b""):
            checksum.update(block)
    assert checksum.hexdigest() == case["ownerSha256"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="creator-memory-") as temporary:
        directory = Path(temporary)
        owner = directory / "owner.asterion"
        shutil.copyfile(original, owner)
        options = deepcopy(case["ownerOptions"])
        options.pop("revision", None)
        runtime = options["taskRuntime"]
        runtime["journal"] = str(directory / "tasks.sqlite")
        runtime["experienceGrant"] = True
        creator = runtime["creator"]
        creator["journal"] = str(directory / "creator")
        for index, target in enumerate(creator["targets"].values()):
            destination = directory / ("target-" + str(index) + ".asterion")
            existing = Path(target["path"])
            if existing.exists():
                shutil.copyfile(existing, destination)
            target["path"] = str(destination)
        assert creator["experience"]["publishMemory"] is True
        assert creator["experience"]["preserveFrozenJobs"] is True
        yield {**case, "owner": owner, "options": options, "library": NativeLibrary(case["nativeLibrary"])}


def command(operation, job, request=None):
    value = {"method": "nativeCreator", "operation": operation, "job": job}
    if request is not None:
        value["request"] = deepcopy(request)
    return value


def remembered(case):
    """Read the actual latest signed owner memory through its public lease."""
    rows = []
    with case["library"].open(case["owner"], **case["options"]) as session:
        owner = session.request({"method": "capabilities"})
        request = {"method": "nativeQuery", "operation": "experience", "mode": "page",
                   "namespace": owner["namespace"], "revision": owner["revision"], "limit": 64}
        while True:
            page = session.request(request)
            rows.extend(page["episodes"])
            if page["complete"]:
                return owner, rows
            request["cursor"] = page["cursor"]


def test_original_partition_is_reserved_before_any_observer_and_active_code_stays_pinned(actual_creator_memory):
    case = actual_creator_memory
    with case["library"].open(case["owner"], **case["options"]) as session:
        original = session.request({"method": "capabilities"})
        started = session.request(command("start", "preassigned", case["request"]))
        assert started["operationalMemory"]["remembered"] == 1
        assert started["producerRevision"] == original["revision"]
        assert session.request({"method": "capabilities"})["revision"] == original["revision"]
        observed = session.request(command("advance", "preassigned"))
        assert observed["producerRevision"] == original["revision"]
    current, rows = remembered(case)
    assert current["revision"] != original["revision"]
    allocation = [row for row in rows if row["payload"]["statistics"].get("creatorEvent", {}).get("phase") == "assignment"]
    assert len(allocation) == 1
    statistics = allocation[0]["payload"]["statistics"]
    assert statistics["learningAllowed"] is False
    assert statistics["experience"]["mechanisms"] == {}
    assert statistics["after"]["native_state"]["sourceObservationPerformed"] is False
    assert statistics["evidence"] == case["independentExpectedEvidence"]
    # A fresh host opens the later memory revision, then rechecks actual
    # immutable code/records and resumes this original frozen work revision.
    with case["library"].open(case["owner"], **case["options"]) as reopened:
        recovered = reopened.request(command("inspect", "preassigned"))
        assert recovered["producerRevision"] == original["revision"]
        assert recovered["phase"] == observed["phase"]


def test_protected_review_is_an_audit_and_never_candidate_learning(actual_creator_memory):
    case = actual_creator_memory
    with case["library"].open(case["owner"], **case["options"]) as session:
        result = session.request(command("start", "protected-review", case["request"]))
        for _ in range(case["maximumStages"]):
            if result["phase"] in ("complete", "rejected", "cancelled") and result["operationalMemory"].get("pending", 0) == 0:
                break
            result = session.request(command("advance", "protected-review"))
        else:
            raise AssertionError("Actual Creator construction and retained memory did not finish inside the frozen case grant")
    _, rows = remembered(case)
    selected = [row for row in rows if row["payload"]["statistics"].get("creatorEvent", {}).get("job") == "protected-review"]
    assert selected
    for row in selected:
        encoded = json.dumps(row, ensure_ascii=False)
        assert not any(marker in encoded for marker in case["protectedMarkers"])
        assert "plan" not in row["payload"]["statistics"]["assignmentAnchor"]
    audits = [row for row in selected if row["payload"]["statistics"]["creatorEvent"]["phase"] in ("verification", "review")]
    assert audits, "The actual independent observer and reviewer must run in this case"
    assert all(row["payload"]["statistics"]["learningAllowed"] is False for row in audits)
    with case["library"].open(case["owner"], **case["options"]) as reopened:
        current = reopened.request({"method": "capabilities"})
        with pytest.raises(Fault):
            reopened.request({"method": "nativeExperience", "operation": "learn", "expected": current["revision"],
                              "episodes": [audits[0]["payload"]["episodeId"]]})


def test_another_job_cannot_reassign_the_reserved_original_work(actual_creator_memory):
    case = actual_creator_memory
    with case["library"].open(case["owner"], **case["options"]) as session:
        assigned = session.request(command("start", "first-allocation", case["request"]))
        assert assigned["operationalMemory"]["remembered"] == 1
    changed = deepcopy(case["options"])
    policy = changed["taskRuntime"]["creator"]["experience"]
    policy["partition"] = "development" if policy["partition"] == "construction" else "construction"
    with case["library"].open(case["owner"], **changed) as reopened:
        with pytest.raises(Fault):
            reopened.request(command("start", "conflicting-allocation", case["request"]))
    _, rows = remembered(case)
    assert not any(row["payload"]["statistics"].get("creatorEvent", {}).get("job") == "conflicting-allocation" for row in rows)


def test_a_denied_stage_grant_preserves_the_original_checkpoint(actual_creator_memory):
    case = actual_creator_memory
    with case["library"].open(case["owner"], **case["options"]) as session:
        original = session.request(command("start", "interrupted", case["request"]))
        denied = command("advance", "interrupted")
        denied["budget"] = {**case["options"]["budget"], "work": 1}
        with pytest.raises(Fault):
            session.request(denied)
    with case["library"].open(case["owner"], **case["options"]) as recovered:
        retained = recovered.request(command("inspect", "interrupted"))
        assert retained["producerRevision"] == original["producerRevision"]
        assert retained["phase"] == original["phase"]
        actual = recovered.request(command("advance", "interrupted"))
        assert actual["producerRevision"] == original["producerRevision"]
