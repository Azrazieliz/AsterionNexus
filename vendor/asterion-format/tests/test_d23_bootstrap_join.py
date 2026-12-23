"""Source regressions for exact D23 continuity; these are not qualification runs."""
from copy import deepcopy
from unittest import TestCase

from asterion.owned.d23_bootstrap_join import GLOBAL, reconcile


class OrderedD23Bindings(TestCase):
    def setUp(self):
        identities = ("seed", "motion", "theme", "successor")
        requirements = {"seed": ("D23", ("precreator_seed", "independent_seed_witness")),
                        "motion": ("D15", ("owned_operator_fit", "complete_k06")),
                        "theme": ("D16", ("original_complete_theme", "independent_versions", "canonical_publication")),
                        "successor": ("D23", GLOBAL)}
        self.known = {i: {"workedObservations": {requirements[i][0]: {key: key for key in requirements[i][1]}}}
                      for i in identities}
        self.rows = {i: {"complete": True, "observations": {key: {"verdict": "true"} for key in requirements[i][1]}}
                     for i in identities}
        self.roster = {"K06": {"namespace": "first-motion", "revision": "1"*64, "sha256": "2"*64,
                               "closureDigest": "3"*64},
                       "K03": {"namespace": "first-theme", "revision": "4"*64, "sha256": "5"*64},
                       "E09": {"namespace": "first-creator", "revision": "6"*64, "sha256": "7"*64}}
        source = {"namespace": "first-creator", "revision": "6"*64}
        self.actual = {"seed": {"seed": {"pin": self.roster["K06"], "reportDigest": "8"*64, "originals": ["9"*64]}},
                       "motion": {"motion": {**source, "outputNamespace": "new-motion", "outputSha256": "a"*64,
                                             "sourceRoots": ["b"*64]}},
                       "theme": {"theme": {**source, "outputNamespace": "new-theme", "outputSha256": "c"*64}},
                       "successor": {"successor": {**source, "outputNamespace": "next-creator", "childNamespace": "child",
                                                   "childSha256": "d"*64, "heldOutRoots": ["e"*64],
                                                   "actualSourceNamespaces": ["unrelated-approved"], "ownedGuardedProjector": True}}}
        scope = {"manifestDigest": "f"*64, "tasks": {"seed": "seed", "motion": "motion", "theme": "theme"}}
        self.alloc = {"successor": (scope, (self.roster, "8"*64))}

    def result(self, actual=None):
        return reconcile(self.alloc, self.actual if actual is None else actual, self.rows, self.known)["successor"]

    def test_exact_identity_sequence_has_no_cross_gate_rejection(self):
        self.assertEqual(self.result()["failures"], [])

    def test_a_later_creator_or_different_earlier_measurement_cannot_count(self):
        rebound = deepcopy(self.actual)
        rebound["motion"]["motion"]["revision"] = "0"*64
        rebound["seed"]["seed"]["reportDigest"] = "0"*64
        outcome = self.result(rebound)
        self.assertFalse(outcome["satisfied"])
        self.assertIn("D15_D16_and_succession_must_use_the_exact_initial_E09", outcome["failures"])
        self.assertIn("independent_garment_seed_is_not_the_exact_initial_K06", outcome["failures"])

    def test_knowledge_seed_mount_and_raw_source_reuse_reject(self):
        rebound = deepcopy(self.actual)
        successor = rebound["successor"]["successor"]
        successor["actualSourceNamespaces"].append("first-theme")
        successor["heldOutRoots"] = ["b"*64]
        outcome = self.result(rebound)
        self.assertIn("predecessor_or_first_seed_in_clean_successor_sources", outcome["failures"])
        self.assertIn("successor_original_work_is_not_separately_held_out", outcome["failures"])
