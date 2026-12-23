"""Future source fixtures for independently frozen complete-product strata."""
import pytest
from asterion.owned.conformance import validate_frozen_strata, validate_observation_binding
from asterion.owned.contracts import OwnedFault

def cell(stratum, observables):
    return {"gate": "G08", "profile": "E06", "stratum": stratum, "observables": observables}

def task(identity, row):
    return {"identity": identity, **row}

def test_global_union_cannot_hide_missing_stratum():
    rows = [cell("unseen-speech", ["phones", "unseen_text"]), cell("held-out-singing", ["notes", "registers"])]
    wrong = [task("speech", cell("unseen-speech", ["phones", "unseen_text", "notes", "registers"]))]
    with pytest.raises(OwnedFault):
        validate_frozen_strata(wrong, rows, rows)
    partial = [task("speech", rows[0]), task("singing", cell("held-out-singing", ["notes"]))]
    with pytest.raises(OwnedFault):
        validate_frozen_strata(partial, rows, rows)
    assert len(validate_frozen_strata([task("a", rows[0]), task("b", rows[1])], rows, rows)) == 2

def test_plan_cannot_drop_independently_allocated_scope():
    rows = [cell("speech", ["phones"]), cell("singing", ["notes"])]
    with pytest.raises(OwnedFault):
        validate_frozen_strata([task("speech", rows[0])], rows, rows[:1])

def test_construction_modes_with_same_stratum_are_distinct():
    original = {"gate": "G11", "profile": "K03", "stratum": "theme", "constructionMode": "original",
                "observables": ["all_sixteen_original"]}
    reconstruction = {**original, "constructionMode": "reconstruction", "observables": ["all_sixteen_reconstruction"]}
    rows = [original, reconstruction]
    with pytest.raises(OwnedFault):
        validate_frozen_strata([task("a", original)], rows, rows)
    assert len(validate_frozen_strata([task("a", original), task("b", reconstruction)], rows, rows)) == 2

def test_observation_cannot_use_another_group_stratum_or_nonfinite_loss():
    binding = {"identity": "speech-metric", "owner": "independent-owner", "revision": "1"*64, "kind": "empirical"}
    frozen = {"evidence": "original", "independent_group": "held-out", "stratum": "singing"}
    actual = {**frozen, "instrumentOwner": binding["owner"], "instrumentRevision": binding["revision"],
              "kind": "empirical", "metric": binding["identity"], "receipt": "mediated", "inputDigest": "2"*64,
              "baseline_loss": 1.0, "candidate_loss": 0.5}
    assert validate_observation_binding(actual, frozen, binding) is None
    for changes in ({"metric": "another-metric"}, {"independent_group": "training"}, {"stratum": "speech"}, {"inputDigest": "unbound"},
                    {"candidate_loss": float("inf")}, {"source_role": "candidate_generated_truth"}):
        assert validate_observation_binding({**actual, **changes}, frozen, binding) is not None

def test_exact_observation_must_match_stratum_and_metric():
    binding = {"identity": "clock", "owner": "independent", "revision": "1"*64, "kind": "exact"}
    frozen = {"evidence": "original", "independent_group": "held-out", "stratum": "actual-clock"}
    actual = {**frozen, "instrumentOwner": binding["owner"], "instrumentRevision": binding["revision"],
              "kind": "exact", "metric": "clock", "receipt": "actual", "inputDigest": "2"*64, "verdict": "true"}
    assert validate_observation_binding(actual, frozen, binding) is None
    for changes in ({"metric": "unrelated"}, {"stratum": "another-clock"}):
        assert validate_observation_binding({**actual, **changes}, frozen, binding) is not None
