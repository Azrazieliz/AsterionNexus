"""Future resume-integrity checks; not an empirical release gate."""
import copy
from types import SimpleNamespace
import unittest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.full_product_validation import bind_reopened_product, reobserve_measurement, validate_recovered_trial


class RecoveredTrialTests(unittest.TestCase):
    def setUp(self):
        binding = {"identity": "integrity", "owner": "independent-owner", "revision": "independent-revision", "kind": "exact"}
        self.frozen = {"identity": "trial", "gate": "G01", "profile": "K01", "stratum": "original",
                       "evidence": "original-evidence", "independent_group": "held-out",
                       "instruments": {"integrity": binding}}
        self.experiments = {"candidate": {}, "baseline": {}}
        observation = {"receipt": "retained-receipt", "inputDigest": "1" * 64,
                       "instrumentOwner": binding["owner"], "instrumentRevision": binding["revision"],
                       "kind": "exact", "metric": "integrity", "stratum": self.frozen["stratum"], "verdict": "true", "evidence": self.frozen["evidence"],
                       "independent_group": self.frozen["independent_group"]}
        self.row = {k: self.frozen[k] for k in ("gate", "profile", "stratum", "evidence", "independent_group")}
        self.row.update(task="trial", complete=True, finalFailure=False,
                        observations={"integrity": observation},
                        executionEvidence={side: {"retained": side} for side in self.experiments},
                        actualOutputs={side: "2" * 64 for side in self.experiments})

    def test_completed_requires_all_evidence(self):
        self.assertTrue(validate_recovered_trial(self.row, self.frozen, self.experiments))
        for field in ("observations", "executionEvidence", "actualOutputs"):
            with self.subTest(field=field):
                changed = copy.deepcopy(self.row)
                changed[field].clear()
                with self.assertRaises(OwnedFault):
                    validate_recovered_trial(changed, self.frozen, self.experiments)

    def test_rejects_changed_scope_and_instrument(self):
        for key in ("gate", "profile", "stratum", "evidence", "independent_group"):
            with self.subTest(key=key):
                changed = copy.deepcopy(self.row)
                changed[key] = "substitute"
                with self.assertRaises(OwnedFault):
                    validate_recovered_trial(changed, self.frozen, self.experiments)
        changed = copy.deepcopy(self.row)
        changed["observations"]["integrity"]["instrumentRevision"] = "substituted"
        with self.assertRaises(OwnedFault):
            validate_recovered_trial(changed, self.frozen, self.experiments)

    def test_resumable_nonterminal_without_all_sides(self):
        changed = copy.deepcopy(self.row)
        changed.update(complete=False, observations={}, actualOutputs={},
                       executionEvidence={"candidate": {"retained": "candidate"}})
        self.assertFalse(validate_recovered_trial(changed, self.frozen, self.experiments))
        changed["actualOutputs"]["baseline"] = "3" * 64
        with self.assertRaises(OwnedFault):
            validate_recovered_trial(changed, self.frozen, self.experiments)

    def test_retained_measurement_must_match_fresh_pure_instrument(self):
        actual = self.row["observations"]["integrity"]
        budget = Budget(1 << 20, 1 << 20, 1 << 20)
        reobserve_measurement(actual, {**actual, "receipt": "fresh-receipt"}, budget)
        for changes in ({"verdict": "false"}, {"inputDigest": "4" * 64},
                        {"measurementDetail": {"invented": True}}, {"metric": "other"}):
            with self.subTest(changes=changes):
                with self.assertRaises(OwnedFault):
                    reobserve_measurement({**actual, **changes}, actual, budget)

    def test_pure_reopen_digest_covers_clean_use_and_paired_witnesses(self):
        budget = Budget(1 << 20, 1 << 20, 1 << 20)
        state = {"experiment": "frozen", "files": {}, "steps": {}, "receiversBefore": {}, "receiversAfter": {}}
        result = SimpleNamespace(profile="E09", native_state=state, outputs={})
        records = {"g11-clean-use": {"rgbaSHA": "observed"}, "d14-paired-swap": {"outsideSceneStable": True}}
        row = {"actualOutputs": {}}
        bind_reopened_product(row, "candidate", result, SimpleNamespace(records=records), {}, budget)
        bind_reopened_product(row, "candidate", result, SimpleNamespace(records=records), {}, budget, completed=True)
        for key in records:
            with self.subTest(witness=key), self.assertRaises(OwnedFault) as raised:
                changed = {**records, key: {"substituted": True}}
                bind_reopened_product(row, "candidate", result, SimpleNamespace(records=changed), {}, budget, completed=True)
            self.assertEqual(raised.exception.code, "replay_changed")
