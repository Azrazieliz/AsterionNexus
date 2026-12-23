"""Authored source regressions, not retained empirical calibration observations."""
import json

import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.identity_band_native import identity_band_program
from asterion.owned.recognition_calibration_native import joint_identity_prediction_program


def test_slate_extraction_is_independent_of_calibrator_installation_and_reads_retained_native_pages():
    declaration=identity_band_program("owned-e08","owned-json-decoder",1<<20)
    text=json.dumps(declaration,sort_keys=True)
    assert "readResource" in text
    assert "authenticated-original-resource-range" in text
    assert "owned:E08-construction" in text
    assert "recognition:identity-band-prediction" in text
    assert "exact-retained-candidate-page-bytes-and-full-scan-frontier" in text
    assert "joint_identity_calibration_pin" not in text
    assert "actual-distinct-leaders-and-complete-retained-examined-roster" in text
    assert "owned-json-decoder" in text


def test_apply_requires_external_exact_fit_pin_and_not_new_record_revision_equal_to_prior_producer():
    with pytest.raises(OwnedFault,match="separately authorized signed fitted artifact"):
        joint_identity_prediction_program(None)
    pin={"namespace":"author","revision":"a"*64,"object":"author:fit","fitRevision":"b"*64}
    program=json.dumps(joint_identity_prediction_program(pin),sort_keys=True)
    assert pin["fitRevision"] in program
    assert "/payload/retainedConstruction/revision" in program
    assert "/payload/slate/producer/revision" in program
    assert "statistics.apply-joint-identity-calibration" in program


def test_retained_identification_uses_exact_scoped_fit_and_actual_native_pages_without_slate_authoring():
    pin={"namespace":"author","revision":"a"*64,"object":"author:fit","fitRevision":"b"*64}
    declaration=identity_band_program("consumer-e08","owned-json-decoder",1<<20,calibration_pin=pin)
    text=json.dumps(declaration,sort_keys=True)
    assert pin["fitRevision"] in text
    assert "/interpretationState" in text
    assert "/calibrationSource" in text and "/constructionSource" in text and "/slateSource" not in text
    assert "actual-owned-signed-joint-fit" in text
    assert "exact-retained-candidate-page-bytes-and-full-scan-frontier" in text
    assert "/maximumExaminedCandidates" in text
    assert "retained-recognition-outside-exact-joint-fit-scope" in text
    assert "statistics.apply-joint-identity-calibration" in text
    assert "recognition:identity-band-prediction" not in text


def test_pregraph_fit_reopens_signed_reviewed_cases_and_never_uses_graph_or_posteriors():
    from asterion.owned.pregraph_identity_fit_native import pregraph_fit_program

    policy={"schema":"asterion.pregraph-group-likelihood-policy/1",
        "producer":{"namespace":"perception","revision":"a"*64,"mechanism":"identify/task/native"},
        "taxonomy":{"namespace":"canonical","revision":"b"*64},
        "reviewer":{"namespace":"independent-review","revision":"c"*64},
        "orderedFamilies":[{"family":"HC","calibration":"d"*64},{"family":"EC","calibration":"e"*64}],
        "maximumCases":1024,"maximumPatterns":16,"maximumFamilies":16,
        "minimumClassWorks":{"fit":32,"selection":32,"evaluation":32},
        "simultaneousErrorProbability":0.05,"maximumConditionalError":0.2}
    program=json.dumps(pregraph_fit_program(policy),sort_keys=True)
    assert "statistics.fit-pregraph-group-likelihood" in program
    assert "recognition:grouped-pregraph-case" in program
    assert "independently-authorized-exact-reviewer-pin" in program
    assert "/payload/partition" in program and "signedRecordDigest" in program
    assert "characterGraphMatch" not in program
    assert "/probability" not in program
    with pytest.raises(OwnedFault,match="Calibration reviewer cannot be the producer or K07"):
        pregraph_fit_program({**policy,"reviewer":policy["taxonomy"]})


def test_retained_pregraph_score_reads_canonical_trace_and_separately_approved_fit():
    from asterion.owned.pregraph_identity_fit_native import pregraph_score_program

    pin={"namespace":"review","revision":"a"*64,"object":"review:approved-fit","fitRevision":"b"*64}
    declaration=pregraph_score_program("consumer","native-page-decoder",1<<20,pin)
    text=json.dumps(declaration,sort_keys=True)
    assert "/comparison/candidates" in text
    assert "exact-retained-k07-candidate-trace-with-original-subject-scope" in text
    assert pin["fitRevision"] in text and "statistics.apply-pregraph-group-likelihood" in text
    assert "/payload/label" not in text and "characterGraphMatch" not in text
    assert "independentGeneralizationAsserted" in text and "identityAsserted" in text
