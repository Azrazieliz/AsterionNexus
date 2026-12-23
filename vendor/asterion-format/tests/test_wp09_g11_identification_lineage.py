"""Future guard regressions; no actual Creator or E08 artifact is qualified here."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.g11_clean_identification import _partition_subjects, acquired_request, check_acquired_partition, check_construction_partition


def fixture():
    held, trained = "a" * 64, "b" * 64
    scope = {"source": {"sha256": held, "workGroups": ["source:independent", "work:independent"]}}
    publication = {"job": "probe", "namespace": "target", "revision": "c" * 64}
    native = {"protocol": "asterion.native-creator/1", "phase": "complete", "derivative": "E08",
              "status": "independently_admitted_native_file", "published": True, **publication,
              "directConstructionLineage": {"schema": "asterion.e08-direct-construction-lineage/1",
                  **publication, "roots": [trained], "groups": ["work:training"],
                  "protectedGroups": [*scope["source"]["workGroups"], "native-measurement-root:" + held]}}
    return scope, native, {"constructionOriginals": [trained]}


def test_direct_observations_reconcile_to_independent_allocation():
    scope, publication, truth = fixture()
    budget = Budget(1 << 20, 1 << 20, 1 << 20)
    check_construction_partition(publication, scope, budget, expected=truth)
    with pytest.raises(OwnedFault, match="contradict"):
        check_construction_partition(publication, scope, budget,
                                     expected={"constructionOriginals": ["d" * 64]})


def test_same_work_group_different_bytes_is_still_overlap():
    scope, publication, truth = fixture()
    budget = Budget(1 << 20, 1 << 20, 1 << 20)
    publication["directConstructionLineage"]["groups"].append("work:independent")
    with pytest.raises(OwnedFault, match="contradict"):
        check_construction_partition(publication, scope, budget, expected=truth)


def test_absent_or_substituted_native_lineage_does_not_authorize_observation():
    scope, publication, truth = fixture()
    budget = Budget(1 << 20, 1 << 20, 1 << 20)
    no_receipt = deepcopy(publication)
    del no_receipt["directConstructionLineage"]
    with pytest.raises(OwnedFault, match="completed direct Creator lineage"):
        check_construction_partition(no_receipt, scope, budget, expected=truth)
    publication["directConstructionLineage"]["revision"] = "e" * 64
    with pytest.raises(OwnedFault, match="completed direct Creator lineage"):
        check_construction_partition(publication, scope, budget, expected=truth)

def grouped_observations():
    source, revision = {"sha256": "a" * 64}, "d" * 64
    status = "characterized-with-owned-default"
    subjects = [{"identity": k, "region": i, "source": source} for i, k in enumerate(("left", "right"))]
    readings = [
        {"subject": member["identity"], "identity": None, "status": status, "canonical_write": False,
         "corpusIdentityAuthority": False, "taxonomyRevision": revision,
         "characterization": {"subject": member["identity"], "state": "traversed", "canonicalFactsAssertedVisible": False,
             "corpusIdentityAuthority": False, "taxonomyRevision": revision, "rows": [
                 {"family": "visible", "subject": member["identity"], "observation": {"status": "unavailable"},
                  "authority": {"scope": "subject"}}]}}
        for member in reversed(subjects)
    ]
    groups = [{"identity": "whole", "regions": [0, 1], "members": deepcopy(subjects), "mask": [True, True, False],
               "source": source, "canonicalWrite": False}]
    decisions = [{"subject": "whole", "identity": None, "status": status, "canonical_write": False, "members": readings}]
    return subjects, groups, decisions, [[True, False, False], [False, True, False]], 3, revision, source, 8


def test_correlated_regions_preserve_one_independently_recomputed_subject():
    observed = _partition_subjects(*grouped_observations(), Budget(1 << 20, 1 << 20, 1 << 20))
    assert observed == [{"mask": [True, True, False], "order": ["visible"]}]


def test_subject_partition_rejects_an_invented_mask_and_duplicate_reading():
    inputs = grouped_observations()
    inputs[1][0]["mask"][-1] = True
    with pytest.raises(OwnedFault, match="independent union"):
        _partition_subjects(*inputs, Budget(1 << 20, 1 << 20, 1 << 20))
    inputs = grouped_observations()
    inputs[2][0]["members"][1] = deepcopy(inputs[2][0]["members"][0])
    with pytest.raises(OwnedFault, match="substituted an identity"):
        _partition_subjects(*inputs, Budget(1 << 20, 1 << 20, 1 << 20))

def acquired_fixture():
    scope, publication, _ = fixture()
    del publication["directConstructionLineage"]
    binding = {"step": "cohort-read", "hostBinding": "private-cohort-read"}
    scope["acquiredLineage"] = binding
    pins = {"acquisitionRequestDigest": "f" * 64, "sampleBankCommitment": "d" * 64,
            "schedulerCommitment": "e" * 64}
    native = {"schema": "asterion.e08-acquired-construction-lineage/1",
              **{key: publication[key] for key in ("job", "namespace", "revision")},
              "acquisitionJob": "acquisition", "acquisitionRequestDigest": pins["acquisitionRequestDigest"],
              "publicationSha256": "3" * 64, "constructionCommitment": "4" * 64, "auxiliary": {"proposalRows": 1, "fittingRows": 0},
              "cohort": {"schema": "asterion.consumed-corpus-independence/1", "root": "1" * 64, "checkpointDigest": "2" * 64, "steps": 64, "verifiedPages": 2,
                         **{key: pins[key] for key in ("sampleBankCommitment", "schedulerCommitment")}},
              "protectedGroups": [*scope["source"]["workGroups"], "native-measurement-root:" + scope["source"]["sha256"]]}
    call = acquired_request(binding, publication["job"], publication["namespace"], publication["revision"])
    return scope, publication, {"result": native, "observation": {
        "operation": "nativeCreator", "nativeOperation": call["operation"], "hostBinding": call["hostBinding"],
        "requestDigest": digest(call), "resultDigest": digest(native)}}, {"acquiredConstruction": pins}


def test_acquired_partition_matches_exact_native_observation_and_frozen_recipe():
    scope, publication, observation, truth = acquired_fixture()
    budget = Budget(1 << 20, 1 << 20, 1 << 20)
    check_acquired_partition(publication, observation, scope, budget, truth, "acquisition", "3" * 64)
    bad = deepcopy(truth)
    bad["acquiredConstruction"]["schedulerCommitment"] = "9" * 64
    with pytest.raises(OwnedFault, match="independently frozen acquisition"):
        check_acquired_partition(publication, observation, scope, budget, bad, "acquisition", "3" * 64)


def test_acquired_partition_rejects_relabelled_result_and_a_missing_protected_root():
    scope, publication, observation, truth = acquired_fixture()
    budget = Budget(1 << 20, 1 << 20, 1 << 20)
    observation["result"]["cohort"]["steps"] += 1
    with pytest.raises(OwnedFault, match="changed after"):
        check_acquired_partition(publication, observation, scope, budget, truth, package_sha="3" * 64)
    observation["result"]["protectedGroups"].pop()
    observation["observation"]["resultDigest"] = digest(observation["result"])
    with pytest.raises(OwnedFault, match="exact held-out byte root"):
        check_acquired_partition(publication, observation, scope, budget, truth, package_sha="3" * 64)
