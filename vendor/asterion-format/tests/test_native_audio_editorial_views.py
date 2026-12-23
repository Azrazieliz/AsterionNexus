"""Future actual-file acceptance of musical and editorial native interaction.

No product or device execution is performed while writing this source. An
independent authority supplies the signed retained artifacts and expectations;
the test does not substitute synthesized media or mock native answers.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import json
import math
import os

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from asterion.store import Fault


@pytest.fixture
def actual_views():
    location = os.environ.get("ASTERION_MUSICAL_EDITORIAL_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Future execution needs actual independently prepared musical/editorial source artifacts")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.musical-editorial-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual native interaction acceptance has not been authorized")
    digest = sha256()
    with Path(case["file"]).open("rb") as source:
        for block in iter(lambda: source.read(65536), b""):
            digest.update(block)
    assert digest.hexdigest() == case["sha256"]
    with NativeLibrary(case["nativeLibrary"]).open(case["file"], **case["options"]) as session:
        yield case, session


def bound(session, object_id, method, **fields):
    capabilities = session.request({"method": "capabilities"})
    return {"method": method, "object": object_id, "namespace": capabilities["namespace"],
            "revision": capabilities["revision"], "expected": capabilities["revision"], **fields}


def test_actual_retained_revisions_share_units_without_inventing_text_alignment(actual_views):
    case, session = actual_views
    entry = case["editorial"]
    query = bound(session, entry["object"], "nativeText", operation="compare", unit=entry["unit"], maximumCharacters=entry["pageCharacters"])
    actual = session.request(query)["comparison"]
    assert actual["unitIdentity"] == entry["unitIdentity"]
    assert actual["sourceIdentity"] == entry["sourceIdentity"]
    for side in ("source", "target"):
        row = actual[side]
        expected = entry[side]
        assert row["sha256"] == sha256(expected["wholeText"].encode()).hexdigest()
        assert row["text"] == expected["wholeText"][row["start"]:row["end"]]
        assert row["text"] == expected["pageText"]
        assert row["end"] - row["start"] == len(row["text"])
        if row["text"]:
            selection = session.request(bound(session, entry["object"], "nativeText", operation="select", textPath=row["textPath"],
                                              sha256=row["sha256"], start=row["start"], end=row["end"], text=row["text"], ask=False))["selection"]["textRange"]
            assert selection["text"] == row["text"]
            kind = "original-revision-unit" if side == "source" else "revised-unit"
            assert any(link["kind"] == kind and link["native"]["unit"] == entry["unitIdentity"] for link in selection["links"])
    assert actual["difference"]["semanticEquivalenceClaimed"] is False
    assert actual["difference"]["minimalEditClaimed"] is False
    wrong = deepcopy(query)
    wrong["sourceOffset"] = actual["source"]["unitEnd"] - actual["source"]["unitStart"] + 1
    with pytest.raises(Fault):
        session.request(wrong)


def test_deleted_original_text_remains_inspectable(actual_views):
    case, session = actual_views
    entry = case["deletedUnit"]
    actual = session.request(bound(session, case["editorial"]["object"], "nativeText", operation="compare", unit=entry["index"]))["comparison"]
    assert actual["kind"] == "deleted"
    assert actual["source"]["text"] == entry["literal"]
    assert actual["target"] is None


def test_acoustic_power_is_computed_from_the_independent_actual_recording(actual_views):
    case, session = actual_views
    entry = case["acoustic"]
    actual = session.request(bound(session, entry["object"], "viewScore", operation="spectrum", **entry["window"]))
    assert actual["sourceRequantization"] is False
    assert actual["sourceBits"] == entry["sourceBits"]
    assert actual["sampleRate"] == entry["sampleRate"]
    assert len(actual["tracks"]) == len(entry["independentPowerPerHz"])
    for row, expected in zip(actual["tracks"], entry["independentPowerPerHz"], strict=True):
        assert len(row["powerPerHz"]) == len(expected)
        assert all(math.isclose(left, right, rel_tol=entry["relativeTolerance"], abs_tol=entry["absoluteTolerance"])
                   for left, right in zip(row["powerPerHz"], expected, strict=True))
    assert actual["semanticOrPerceptualInference"] is False


def test_phrase_loop_and_counterpart_keep_original_sample_anchors(actual_views):
    case, session = actual_views
    entry = case["phraseLoop"]
    actual = session.request(bound(session, entry["object"], "viewScore", operation="phraseLoop", panel="phrases", index=entry["phrase"]))
    span = actual["playbackRange"]
    assert (span["startFrame"], span["endFrame"], span["sampleRate"]) == tuple(entry["sourceSamples"])
    original = deepcopy(span)
    for _ in range(entry["switches"]):
        right = session.request(bound(session, entry["study"], "mediaCompare", index=entry["comparison"], side="candidate", matchTime=True))
        assert (right["playbackRange"]["startFrame"], right["playbackRange"]["endFrame"], right["playbackRange"]["sampleRate"]) == tuple(entry["targetSamples"])
        left = session.request(bound(session, entry["study"], "mediaCompare", index=entry["comparison"], side="reference", matchTime=True))
        assert left["playbackRange"]["startFrame"] == original["startFrame"]
        assert left["playbackRange"]["endFrame"] == original["endFrame"]
        assert "mappedFrom" not in left["playbackRange"]["mappedFrom"]
    session.request(bound(session, entry["object"], "mediaSelect", playing=False))
    state = session.request({"method": "viewState"})
    assert state.get("mediaRange") is None
