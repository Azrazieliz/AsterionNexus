"""Source fixtures for the K02 clean-use observer, not executed product evidence."""
from copy import deepcopy
from types import SimpleNamespace
import unittest

from asterion.owned import g11_clean_methodology as clean
from asterion.owned.contracts import Budget, OwnedFault, digest


class G11CleanMethodologySourceTest(unittest.TestCase):
    def allocation(self):
        scope = {"operation": clean.OPERATION, "maximumPredicates": 8, "cases": {
            "satisfying": {"native": {"interiorSpan": 0.75}, "context": {"units": "m"}},
            "violating": {"native": {"interiorSpan": 0.25}, "context": {"units": "m"}},
        }}
        step = {"id": "use", "kind": clean.KIND, "file": "creator",
                "created": {"observedStep": "capture", "pointer": ""}, "methodology": scope}
        frozen = {"evidence": ["separately frozen span limits"]}
        cases = {}
        for case in clean.CASES:
            valid = case == "satisfying"
            cases[case] = {"authority": "owned-method", "valid": valid,
                           "independentArtisticEvaluation": "required", "predicates": [
                               {"id": "span", "valid": valid, "scope": "native interior",
                                "authority": "owned-method", "evidence": ["dimensional rule"]}]}
        truth = {clean.TRUTH: {"evidence": frozen["evidence"], "changedPointer": "/native/interiorSpan",
                               "constructionInputDigests": [], "cases": cases}}
        return step, frozen, truth

    def test_intervention_rejects_repeated_construction_and_unrelated_mutation(self):
        step, frozen, truth = self.allocation()
        scope = clean.validate_step(step, "capture", "creator")
        self.assertIs(clean.validate_truth(truth, frozen, scope), truth[clean.TRUTH])
        truth[clean.TRUTH]["constructionInputDigests"] = [digest(scope["cases"]["satisfying"])]
        with self.assertRaises(OwnedFault):
            clean.validate_truth(truth, frozen, scope)
        step["methodology"]["cases"]["violating"]["context"]["units"] = "cm"
        with self.assertRaises(OwnedFault):
            clean.validate_step(step, "capture", "creator")

    def test_clean_observer_rejects_wrong_pinned_dispatch_and_wrong_rule_authority(self):
        step, frozen, truth = self.allocation()
        scope = clean.validate_step(step, "capture", "creator")
        namespace, revision, source = "owned-method", "a" * 64, "b" * 64
        sealed = clean.validate_truth(truth, frozen, scope)
        rows = {}
        for name, request in clean.requests(scope, revision).items():
            returned = {"result": deepcopy(sealed["cases"][name])}
            rows[name] = {"result": returned, "observation": {
                "nativeOperation": clean.OPERATION, "sourceNamespace": namespace, "sourceRevision": revision,
                "requestDigest": digest(request), "resultDigest": digest(returned), "actualNativeDispatch": True,
                "nativeReceipt": {}, "nativeBudget": {}, "wallNanoseconds": 1}}
        trial = SimpleNamespace(native_state={"steps": rows})
        budget = Budget(4 << 20, 1_000_000, 4 << 20)
        observation, invocations = clean.capture_methodology(trial, scope, namespace, revision, budget)
        outcome = SimpleNamespace(native_state={"steps": {
            "capture": {"result": {"revision": revision, "sha256": source}},
            "use": {"result": {"namespace": namespace, "revision": revision, "profile": "K02",
                               "sourceSha256": source, "creatorActive": False, "ordinaryReadOnlyOpening": True,
                               "methodologyObservation": observation},
                    "observation": {"operation": clean.KIND, "source": "capture", "actualNativeDispatch": True,
                                    "invocations": invocations}},
        }})
        route = {"clean": "use", "capture": "capture", "namespace": namespace, "methodology": scope,
                 "methodologyTruth": sealed}
        self.assertFalse(clean.observe_retained(outcome, route, budget)["fullProductionOrArtisticAcceptanceEstablished"])
        observation["cases"]["violating"]["predicates"][0]["authority"] = "substitute"
        with self.assertRaises(OwnedFault):
            clean.observe_retained(outcome, route, budget)
        rows["satisfying"]["observation"]["sourceRevision"] = "c" * 64
        with self.assertRaises(OwnedFault):
            clean.capture_methodology(trial, scope, namespace, revision, budget)
