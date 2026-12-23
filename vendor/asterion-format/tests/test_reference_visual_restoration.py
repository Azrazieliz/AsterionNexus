"""Future independent restoration fidelity regressions; no empirical qualification."""
from copy import deepcopy
from unittest import TestCase
from unittest.mock import patch
from types import SimpleNamespace

import numpy as np

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.visual_observation import observe_visual_edits, proportional_enlargement_grid, refinement_policy_statement


class ExactReferenceRestoration(TestCase):
    def setUp(self):
        self.budget = Budget(32 << 20, 1_000_000, 16 << 20)
        self.policy = {"restoration": {
            "original": "raw", "edited": "detail", "truthKey": "reference", "pairStep": "actual-pair",
            "reader": {"maximumFrames": 1, "maximumPixels": 3, "sampleFormat": "rgba16-expanded"}}}
        self.truth = {"reference": {"extent": [3, 1], "editableRuns": [[0, 0, 2]],
            "protectedPoints": {"preserved": [2, 0]}, "restoration": {
                "referenceSha256": "c" * 64, "minimumCodeImprovement": 300,
                "referenceSamples": [[0, 0, 50, 50, 50, 65535], [0, 1, 100, 100, 100, 65535]]}}}

    def observe(self, candidate, truth=None, *, stale_pair=False, original=None, reference=None):
        def rgba(codes):
            return np.array([[[code, code, code, 65535] for code in codes]], dtype="<u2")

        def output(which, hash_character, pixels):
            return {"identity": which, "sha256": hash_character * 64, "mediaType": "image/png",
                "decoded": {"decoder": "fixture",
                    "frames": [{"width": pixels.shape[1], "height": pixels.shape[0], "sampleFormat": "rgba16-expanded", "bitDepth": 16,
                                "colorAuthority": "fixed", "rgbaSha256": hash_character * 64, "rgba": pixels}]}}

        records = {"raw": output("raw", "a", rgba([0, 0, 65535]) if original is None else original),
                   "detail": output("detail", "b", candidate if isinstance(candidate, np.ndarray) else rgba(candidate))}
        def member(which):
            return {"object": which, "sha256": records[which]["sha256"], "resource": which+"-png",
                    "namespace": "producer", "revision": "immutable"}

        pair = {"schema": "asterion.retained-raster-refinement-comparison/1", "profile": "E01", "extent": [3, 1],
            "rawBaseline": member("raw"), "candidate": member("detail"), "selected": member("raw"),
            "candidatePromoted": False, "canonicalPublication": False, "comparisonState": "requires-independent-measurement"}
        if stale_pair:
            pair["candidate"]["resource"] = "another-png"
        policies=deepcopy(self.policy)
        if reference is not None:
            frame=records["detail"]["decoded"]["frames"][0]
            raw_frame=records["raw"]["decoded"]["frames"][0]
            pair["extent"]=[frame["width"],frame["height"]]
            pair["comparisonGrid"]=proportional_enlargement_grid([raw_frame["width"],raw_frame["height"]],pair["extent"])
            policies["restoration"]["reader"]["maximumPixels"]=frame["width"]*frame["height"]
            policies["restoration"]["reference"]="withheld"
        observed = {"operation": "nativeRefinementComparison", "nativeRequestMethod": "nativeRefinementComparison",
            "nativeOperation": "prepareIndependentComparison", "actualNativeDispatch": True, "sourceNamespace": "producer",
            "sourceRevision": "immutable", "resultDigest": digest(pair)}
        outputs = {key: SimpleNamespace(media_type="image/png", **member(key)) for key in records}
        if reference is not None:
            records["withheld"]={**output("withheld","c",reference),"namespace":"reviewer","revision":"held-out"}
            outputs["withheld"]=SimpleNamespace(resource="withheld-png",media_type="image/png",
                sha256="c"*64,namespace="reviewer",revision="held-out")
        outcome = SimpleNamespace(profile="E01", outputs=outputs,
            native_state={"steps": {"actual-pair": {"result": pair, "observation": observed}}})
        from contextlib import nullcontext
        def exact_reads(unused,roles,budget):
            return nullcontext(SimpleNamespace(records={key:records[key] for key in roles}))
        with patch("asterion.owned.visual_observation.observe_outputs", side_effect=exact_reads) as reader:
            measured = observe_visual_edits(outcome, policies,
                                            truth if truth is not None else self.truth, self.budget)
        self.assertEqual(set(reader.call_args.args[1]), {"raw", "detail"})
        return measured["restoration"]["restoration"]

    def test_strict_improvement_selects_exact_candidate_not_an_owner_rating(self):
        measured = self.observe([50, 100, 65535])
        self.assertEqual((measured["rawError"], measured["candidateError"], measured["improvement"]), (450, 0, 450))
        self.assertEqual(measured["selectedArtifact"], "detail")
        self.assertEqual(measured["selectedSha256"], "b" * 64)
        self.assertEqual(measured["ownerAcceptance"], "not-observed")

    def test_tie_loss_threshold_and_changed_protection_keep_exact_raw(self):
        for candidate in ([0, 0, 65535], [65535, 65535, 65535], [10, 10, 65535], [50, 100, 0]):
            with self.subTest(candidate=candidate):
                result = self.observe(candidate)
                self.assertEqual(result["selectedArtifact"], "raw")
                self.assertEqual(result["selectedSha256"], "a" * 64)
        altered_alpha = np.array([[[50, 50, 50, 60000], [100, 100, 100, 65535],
                                  [65535, 65535, 65535, 65535]]], dtype="<u2")
        self.assertEqual(self.observe(altered_alpha)["selectedArtifact"], "raw")

    def test_same_pixels_under_another_resource_cannot_reuse_comparison(self):
        with self.assertRaises(OwnedFault):
            self.observe([50, 100, 65535], stale_pair=True)

    def test_refinement_authority_preparation_freezes_exact_pixels_before_candidate(self):
        frozen = self.truth["reference"]
        raw = {"object": "immutable-result", "sha256": "a" * 64, "resource": "actual-png",
               "namespace": "producer", "revision": "immutable", "replacement": "not-authorized"}
        prepared = {"rawBaseline": raw, "width": 3, "height": 1}
        def statement(objective):
            return refinement_policy_statement(prepared, profile="E01", frozen=objective,
                reviewer_namespace="independent", reviewer_key="f"*64, reviewer_epoch=3, valid_from=1, expires_at=5)
        first = statement(frozen)
        self.assertEqual(first["body"]["rawBaseline"], raw)
        self.assertNotIn("candidate", first["body"])
        modified = deepcopy(frozen)
        modified["restoration"]["referenceSamples"][0][2] = 51
        self.assertNotEqual(first["signingDigest"], statement(modified)["signingDigest"])
        modified["extent"] = [4, 1]
        with self.assertRaises(OwnedFault):
            statement(modified)

    def test_unchanged_unobservable_color_does_not_block_visible_restoration(self):
        original=np.array([[[17,31,42,0],[0,0,0,65535],[65535,65535,65535,65535]]],dtype="<u2")
        candidate=original.copy()
        candidate[0,1,:3]=100
        truth=deepcopy(self.truth)
        truth["reference"]["restoration"]["referenceSamples"]=[[0,1,100,100,100,65535]]
        actual=self.observe(candidate,truth,original=original)
        self.assertEqual(actual["selectedArtifact"],"detail")
        self.assertEqual(actual["transparentEditablePixels"],1)
        self.assertTrue(actual["preservesTransparentSourceCodes"])
        candidate[0,0,0]=18
        actual=self.observe(candidate,truth,original=original)
        self.assertEqual(actual["selectedArtifact"],"raw")
        self.assertEqual(actual["reason"],"transparent_source_codes_changed")

    def test_proportional_enlargement_reuses_actual_raw_codes_and_separately_reopened_reference(self):
        raw=np.array([[[0,0,0,65535],[400,400,400,65535]]],dtype="<u2")
        candidate=np.repeat(np.repeat(raw,2,axis=1),2,axis=0)
        candidate[0,0,:3]=70
        candidate[0,1,:3]=100
        reference=candidate.copy()
        grid=proportional_enlargement_grid([2,1],[4,2])
        frozen={"reference":{"extent":[4,2],"comparisonGrid":grid,"editableRuns":[[0,0,2]],
            "protectedPoints":{"mirrors_actual_raw_right":[3,1]},"restoration":{
                "referenceSha256":"c"*64,"minimumCodeImprovement":300,
                "referenceSamples":[[0,0,70,70,70,65535],[0,1,100,100,100,65535]]}}}
        measured=self.observe(candidate,frozen,original=raw,reference=reference)
        self.assertEqual((measured["rawError"],measured["candidateError"],measured["selectedArtifact"]),(510,0,"detail"))
        self.assertEqual(measured["referenceReadback"]["extent"],[4,2])
        prepared={"rawBaseline":{"replacement":"not-authorized"},"width":2,"height":1}
        owner=refinement_policy_statement(prepared,profile="E01",frozen=frozen["reference"],
            reviewer_namespace="independent",reviewer_key="f"*64,reviewer_epoch=3,valid_from=1,expires_at=5)
        self.assertEqual(owner["body"]["comparisonGrid"],grid)
        damaged=candidate.copy()
        damaged[1,3,0]=401
        self.assertEqual(self.observe(damaged,frozen,original=raw,reference=reference)["selectedArtifact"],"raw")
        with self.assertRaises(OwnedFault):
            self.observe(candidate,frozen,original=raw,reference=None)
        with self.assertRaises(OwnedFault):
            proportional_enlargement_grid([2,1],[5,2])

    def test_incomplete_or_unbound_reference_never_promotes(self):
        truth = deepcopy(self.truth)
        spec = truth["reference"]["restoration"]
        spec["referenceSamples"] = [[0, 1, 100, 100, 100, 65535]]
        self.assertEqual(self.observe([0, 100, 65535], truth)["reason"], "incomplete_withheld_reference_coverage")
        spec["referenceSamples"] = [[0, 2, 0, 0, 0, 65535]]
        with self.assertRaises(OwnedFault):
            self.observe([50, 100, 65535], truth)
