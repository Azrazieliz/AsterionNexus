"""Future actual native ordinary-operation/journal regressions, not executed.

The authorized acceptance host supplies an actual independently authored
scalar mechanism and its owner file. This fixture is about exact call/restart
semantics; a successful arithmetic witness is not domain competence evidence.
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
def native_direct_case():
    location = os.environ.get("ASTERION_DIRECT_EXPERIENCE_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Future execution needs its actual frozen direct-operation case")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.direct-experience-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "No execution phase grant for the ordinary operation fixture")
    original = Path(case["ownerFile"])
    state = sha256()
    with original.open("rb") as source:
        for block in iter(lambda: source.read(65536), b""):
            state.update(block)
    assert state.hexdigest() == case["ownerSha256"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="direct-experience-") as temporary:
        directory = Path(temporary)
        owner = directory / "owner.asterion"
        shutil.copyfile(original, owner)
        options = deepcopy(case["ownerOptions"])
        policy = {"schema": "asterion.direct-experience-policy/1",
            "trigger": "frozen exact-call regression", "publishMemory": False,
            "learning": {"partition": "construction", "family": "exact-call-regression",
                "evidence": {}, "evidenceArtifacts": {}, "retainArtifacts": []}}
        options["taskRuntime"] = {"journal": str(directory / "tasks.sqlite"), "worker": "future-direct-call",
            "resources": case["resources"], "executionAuthorized": True, "taskGrant": True, "experienceGrant": True,
            "directExperience": {case["operation"]: policy}}
        yield {**case, "owner": owner, "options": options, "library": NativeLibrary(case["nativeLibrary"])}


def invocation(case):
    return {"operation": case["operation"], "inputs": deepcopy(case["inputs"]), "seed": case["seedHex"]}


def test_observed_ordinary_call_keeps_exact_inputs_seed_and_actual_checkpoint(native_direct_case):
    case = native_direct_case
    with case["library"].open(case["owner"], **case["options"]) as session:
        before = session.request({"method": "capabilities"})
        direct = session.request({"method": "nativeInvoke", **invocation(case)})
        assert direct["result"] == case["independentExpectedResult"]
        assert not direct["result"].get("artifacts"), "This exact-call fixture uses scalar native output"
        observed = session.request({"method": "nativeExperience", "operation": "observe", "invocation": invocation(case)})
        memory = observed["operationalMemory"]
        assert memory["assignedBeforeExecution"] is True and memory["independentAcceptance"] is False
        retained = session.request({"method": "nativeExperience", "operation": "observeState", "task": memory["task"]})
        assert retained["task"]["stage"] == 1 and retained["task"]["status"] == "completed"
        assert retained["checkpoint"]["native_state"] == direct["result"]
        assert session.request({"method": "capabilities"})["revision"] == before["revision"]
        task = memory["task"]
    # This opens a fresh native session. No old generated-object map or VM
    # stack is available; actual historical outputs come from the journal.
    with case["library"].open(case["owner"], **case["options"]) as reopened:
        restored = reopened.request({"method": "nativeExperience", "operation": "observeResult", "task": task})
        assert restored["taskCheckpoint"]["newExecution"] is False
        assert restored["taskCheckpoint"]["stage"] == 1
        for key, value in case["independentExpectedResult"].items():
            assert restored[key] == value


def test_a_reopened_host_cannot_reclassify_an_observed_call(native_direct_case):
    case = native_direct_case
    with case["library"].open(case["owner"], **case["options"]) as session:
        observed = session.request({"method": "nativeExperience", "operation": "observe", "invocation": invocation(case)})
        task = observed["operationalMemory"]["task"]
    changed = deepcopy(case["options"])
    changed["taskRuntime"]["directExperience"][case["operation"]]["learning"]["partition"] = "development"
    with case["library"].open(case["owner"], **changed) as reopened:
        with pytest.raises(Fault):
            reopened.request({"method": "nativeExperience", "operation": "observeResult", "task": task})


def test_request_cannot_supply_an_ungranted_memory_trigger(native_direct_case):
    case = native_direct_case
    options = deepcopy(case["options"])
    options["taskRuntime"]["directExperience"] = {}
    with case["library"].open(case["owner"], **options) as session:
        with pytest.raises(Fault):
            session.request({"method": "nativeExperience", "operation": "observe", "invocation": invocation(case),
                "directExperience": case["options"]["taskRuntime"]["directExperience"], "experienceGrant": True})
