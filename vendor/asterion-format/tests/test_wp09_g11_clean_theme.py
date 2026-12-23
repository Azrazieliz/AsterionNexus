"""Source fixtures for G11 K03 request and held-out Theme verification.

These synthetic records exercise rejection paths only. Actual acceptance opens
the constructed package through NativeExperimentSession and seals real authority.
"""
from copy import deepcopy
from types import SimpleNamespace
import unittest

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned import g11_clean_theme as theme


class G11CleanThemeSourceTests(unittest.TestCase):
    def setUp(self):
        self.scope = {"versions": ["blue", "silver"], "maximumRules": 8, "maximumComponents": 8,
                      "maximumSemanticBytes": 1 << 20}
        self.evidence = ["opaque-independent-evidence"]
        self.namespace = "theme-subject"
        self.revision = "d" * 64
        self.sha = "b" * 64

    def fake_resolution(self, version, depth):
        shared = {"obligation": "required", "value": "foreground", "dependencies": []}
        variable = {"obligation": "preference", "value": depth, "dependencies": ["common"]}
        authority = {"requirements": [], "dependencies": [], "variation": {}, "interaction": {}, "verification": {}}
        native = {"state": "resolved", "version": version, "identity": {"title": version},
                  "rules": {"common": shared, "dependent": variable},
                  "origins": {"common": {"origin": "shared", "rule": "common"},
                              "dependent": {"origin": "shared-with-permitted-refinement", "rule": "dependent"}},
                  "order": ["common", "dependent"], "objects": {version: {"kind": "placeholder"}},
                  "systems": {"depth": authority}, "relations": {},
                  "content": {"theme.identity": [version], "theme.representations": [version+"-plate"],
                              "theme.systems": ["depth"], "theme.relations": [], "theme.versions": ["i-blue","i-silver"]}}
        reference = {"identitySha256": digest({"title": version}), "rules": {"common": digest(shared), "dependent": digest(variable)},
                     "origins": {"common": "shared", "dependent": "shared-with-permitted-refinement"},
                     "order": ["common", "dependent"], "systems": ["depth"], "relations": []}
        return native, reference

    def pair(self):
        source, expected = {}, {}
        calls = theme.requests(self.scope,self.revision)
        for key,(name,depth) in zip(calls,(("blue",.5),("silver",.75)),strict=True):
            actual, expected[name] = self.fake_resolution(name,depth)
            source[key] = {"result": {"result": actual}, "observation": {
                "actualNativeDispatch": True, "nativeOperation": theme.OPERATION, "sourceNamespace": self.namespace,
                "sourceRevision": self.revision, "requestDigest": digest(calls[key]), "resultDigest": digest(actual),
                "nativeReceipt": {}, "nativeBudget": {}, "wallNanoseconds": 1}}
        truth = {theme.TRUTH: {"evidence": self.evidence, "sharedRule": "common", "variedRule": "dependent",
                              "versions": expected}}
        return SimpleNamespace(native_state={"steps": source}), truth

    def test_trial_refuses_same_version_and_equal_effective_variation(self):
        step = {"id": "theme", "kind": theme.KIND, "file": "creator",
                "created": {"observedStep": "package", "pointer": ""}, "theme": self.scope}
        self.assertEqual(theme.validate_step(step,"package","creator"),self.scope)
        with self.assertRaises(OwnedFault):
            theme.validate_step({**step, "theme": {**self.scope, "versions": ["blue","blue"]}},"package","creator")
        _, truth = self.pair()
        sealed = truth[theme.TRUTH]
        sealed["versions"]["silver"]["rules"]["dependent"] = sealed["versions"]["blue"]["rules"]["dependent"]
        with self.assertRaises(OwnedFault):
            theme.validate_truth(truth,{"evidence":self.evidence},self.scope)

    def test_interpreter_outputs_cannot_claim_wrong_revision_or_previous_plate(self):
        trial, _ = self.pair()
        steps = trial.native_state["steps"]
        steps["resolve-1"]["observation"]["sourceRevision"] = "e" * 64
        with self.assertRaises(OwnedFault):
            theme.capture_theme(trial,self.scope,self.namespace,self.revision,Budget(32<<20,1_000_000,32<<20))
        steps["resolve-1"]["observation"]["sourceRevision"] = self.revision
        steps["resolve-1"]["result"]["result"]["content"]["theme.representations"] = ["blue-plate"]
        with self.assertRaises(OwnedFault):
            theme.capture_theme(trial,self.scope,self.namespace,self.revision,Budget(32<<20,1_000_000,32<<20))

    def test_sealed_semantics_refuse_swapped_independent_local_result(self):
        trial, truth = self.pair()
        budget = Budget(32<<20,1_000_000,32<<20)
        sealed = theme.validate_truth(truth,{"evidence":self.evidence},self.scope)
        actual, receipts = theme.capture_theme(trial,self.scope,self.namespace,self.revision,budget)
        row = {"namespace":self.namespace,"revision":self.revision,"profile":"K03","sourceSha256":self.sha,
               "creatorActive":False,"ordinaryReadOnlyOpening":True,"themeObservation":actual}
        proof = {"operation":theme.KIND,"source":"package","actualNativeDispatch":True,"invocations":receipts}
        outcome = SimpleNamespace(native_state={"steps":{"theme":{"result":row,"observation":proof},
            "package":{"result":{"revision":self.revision,"sha256":self.sha}}}})
        route = {"clean":"theme","capture":"package","namespace":self.namespace,"theme":self.scope,"themeTruth":sealed}
        self.assertFalse(theme.observe_retained(outcome,route,budget)["visualAcceptanceEstablished"])
        forged = deepcopy(actual)
        forged["versions"]["silver"]["rules"]["dependent"] = forged["versions"]["blue"]["rules"]["dependent"]
        row["themeObservation"] = forged
        with self.assertRaises(OwnedFault):
            theme.observe_retained(outcome,route,budget)
