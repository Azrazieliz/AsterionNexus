"""Future native reduction and actual retained recognition-page counterexamples.

No product/library is loaded while authoring this source. Mathematical ranking
fixtures exercise the real portable runtime without claiming recognition
competence. Actual-file inspection requires separately acquired retained results.
"""
from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import json
import os
import unittest
import uuid

import pytest

from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from test_knowledge_portable import native_fixture_budget
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem
from asterion.owned.identification_native import candidate_priority_functions
from asterion.owned.identification_pages_native import page_functions, empty_scan
from asterion.owned.resolver_native import call, const, record
import test_owned_document_continuation_native as _document_fixture


class NativeRecognitionReductionTests(unittest.TestCase):
    # Reuse only source-built library setup; these are numerical policy cases.
    setUp = _document_fixture.NativeDocumentContinuationTests.setUp
    def invoke(self, expression, limits=None, extra_functions=None):
        item = WorkItem("authored-ranking-regression", "K07", "original", None, (), self.namespace,
            "local-test-fixture", ("numeric-ranking-only",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 7)
        assembly = Assembly(item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        policy = {"minimum_identity_probability": 0.9, "minimum_margin": 0.1, "maximum_unknown_probability": 0.2, "revision": "numeric-policy-only"}
        functions = page_functions(self.namespace, {"identity_calibration": policy}, {"recognition_page_encode": "unused-by-the-pure-ranking-case"})
        functions.pop("evidence.page")
        functions.update(extra_functions or {})
        assembly.program("numeric-ranking", Program(record(value=expression), functions), ordinary_contract("numeric-ranking", "scalar-policy", [], ["value"]))
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native = assembly.finish()
        native["exports"]["asterion.profile"]={**native["profile_export"],"object":profile}
        path = self.root / (str(uuid.uuid4()) + ".asterion")
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace, "profile": "K07", "budget": native_fixture_budget(),
            "signingKeyFile": str(self.key), "trustedKeys": self.trust, "records": native["records"], "chunks": native["chunks"],
            "exports": native["exports"], "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        with self.library.open(path, trustedKeys=self.trust, compute=True, budget=native_fixture_budget()) as session:
            return session.request({"method": "nativeInvoke", "operation": "numeric-ranking", "inputs": {}})["result"]["value"]

    def test_partition_solver_uses_late_actual_mask_and_landmark_evidence_to_settle_partial_views(self):
        import math
        from asterion.owned.identification_partitions_native import partition_functions
        from asterion.owned.resolver_native import var, get
        from asterion.owned.construction_native import range_
        policy={"revision":"fixture-only","evidence":["numeric-partition-fixture"],"independent":True,
                "logistic_coefficients":[-5.,10.,0.,0.,0.],"minimum_shared_landmarks":1,
                "maximum_frontier_states":1,"maximum_pairs_per_stage":6,
                "maximum_distinct_probability":.1,"minimum_duplicate_probability":.9}
        left=[True,True,False,False];right=[False,False,True,True]
        masks=[left,right,left,right]
        seen=[{0},{1},{0,2},{1,2}]
        measures=[{"landmarks":[{"status":"observed-inferred" if i in visible else "not-visible",
            "position":[.2,.3],"covariance":[[.01,0.],[0.,.01]]} for i in range(3)]} for visible in seen]
        subjects=[{"identity":f"source-crop-{i}","region":i} for i in range(4)]
        functions=partition_functions(policy)
        value=self.invoke(call("partition.all",const(subjects),const(masks),const(measures),
            const({"shape":[1,4,2],"values":[1.,0.]*4}),const({"sha256":"a"*64})),extra_functions=functions)
        self.assertTrue(value["complete"])
        pairs=value["pairs"]
        self.assertEqual(pairs[0]["state"],"ambiguous")
        self.assertIsNone(pairs[0]["duplicateProbability"])
        self.assertEqual([(p["left"],p["right"],p["state"]) for p in pairs if p["state"]!="ambiguous"],
                         [(0,2,"duplicate-inferred"),(1,3,"duplicate-inferred"),(2,3,"distinct-inferred")])
        self.assertEqual(len(value["alternatives"]),1)
        leaf=value["alternatives"][0]
        self.assertEqual(leaf["groups"],[[0,2],[1,3]])
        self.assertEqual([g["mask"] for g in leaf["subjects"]],[left,right])
        self.assertEqual(leaf["separations"],[[0,1],[0,3],[1,2],[2,3]])
        expected=sum(math.log(p["duplicateProbability"] if p["state"]=="duplicate-inferred" else 1-p["duplicateProbability"])
                     for p in pairs if p["duplicateProbability"] is not None)
        self.assertAlmostEqual(leaf["logProbability"],expected)
        self.assertFalse(value["canonicalWrite"])
        initial={"pairIndex":0,"paused":False,"reason":None,"frontier":[
            {"groups":[[i] for i in range(4)],"separations":[],"logProbability":0.0}]}
        def solve(search):
            return {"op":"fold","value":range_(const(len(pairs))),"initial":const(initial),
                    "body":call("partition.stage",var("acc"),search)}
        legacy=self.invoke(solve(const(pairs)),extra_functions=functions)
        self.assertEqual(legacy["pairIndex"],0)
        self.assertTrue(legacy["paused"])
        conflict=[dict(p,state="duplicate-inferred",duplicateProbability=.95) if (p["left"],p["right"])==(0,1) else p for p in pairs]
        # The transitive duplicate component now contradicts the measured 2–3 separation.
        contradicted=self.invoke(solve(call("partition.schedule",const(conflict))),extra_functions=functions)
        self.assertEqual(contradicted["frontier"],[])
        self.assertTrue(contradicted["paused"])
        unknown=[dict(p,state="ambiguous",duplicateProbability=.5) for p in pairs]
        blocked=self.invoke(solve(call("partition.schedule",const(unknown))),extra_functions=functions)
        self.assertEqual(blocked["pairIndex"],0)
        self.assertTrue(blocked["paused"])

    def test_decision_reduction_is_invariant_to_page_boundaries_and_retains_exact_best_evidence(self):
        values = [0.31, None, 0.95, 0.12, 0.72, 0.94, None]
        candidates = [{"identity": f"numeric-case-{index}", "probability": value, "status": "numeric-only", "graph": {"largeActualWitness": [index] * 100}}
            for index, value in enumerate(values)]
        for width in (1, 2, 4, len(candidates)):
            result = const(empty_scan()["summary"])
            for start in range(0, len(candidates), width):
                result = call("candidate.reduce-page", result, const(candidates[start:start + width]), const({"resource": f"actual-page-{start}"}))
            actual = self.invoke(result)
            order = sorted((index for index, p in enumerate(values) if p is not None), key=lambda index: -values[index])
            self.assertEqual((actual["count"], actual["scored"], actual["missing"]), (7, 5, 2))
            self.assertEqual([actual[key]["identity"] for key in ("best", "runner")], [f"numeric-case-{i}" for i in order[:2]])
            self.assertNotIn("graph", actual["best"])
            for key, index in zip(("best", "runner"), order):
                self.assertEqual(actual[key]["evidence"], {"resource": f"actual-page-{index // width * width}", "row": index % width, "field": "candidates"})

    def test_alternate_view_review_priority_never_changes_calibrated_margin_or_chooses_between_conflicts(self):
        def evaluate(candidate_views, complete=True):
            candidates=[{"identity":"leading","probability":.96,"status":"compared-inferred"},
                        {"identity":"alternate","probability":.94,"status":"compared-inferred"}]
            for i in candidate_views:
                candidates[i]["alternateViewEvidence"]={"state":"corroborated-review-priority"}
            summary=call("candidate.reduce-page",const(empty_scan()["summary"]),const(candidates),const({"resource":"actual-page"}))
            from asterion.owned.resolver_native import merge
            scan=merge(const({**empty_scan(),"complete":complete}),record(summary=summary))
            subject={"identity":"subject","knownness":{"permitsIdentity":True,"openSetUnknown":False,
                "supported":True,"probability":.99,"calibration":"fixture"}}
            return self.invoke(call("identity.paged-decision",scan,const(subject),const({"revision":"pinned"})))
        actual=evaluate([1])
        self.assertEqual(actual["rankSummary"]["best"]["identity"],"leading")
        self.assertEqual(actual["rankSummary"]["runner"]["identity"],"alternate")
        self.assertEqual(actual["status"],"ambiguous")
        self.assertIsNone(actual["identity"])
        self.assertEqual(actual["alternateViewReview"]["identity"],"alternate")
        self.assertEqual(actual["alternateViewReview"]["scope"],"review-first-not-identity")
        self.assertIsNone(evaluate([0,1])["alternateViewReview"])
        self.assertIsNone(evaluate([1],False)["alternateViewReview"])

    def test_absent_k01_review_requires_independent_index_evidence_and_held_contrast(self):
        def evaluate(association="unassociated",grade="owner",margin=.2,region=0,subject_id="actual",visibility="visible"):
            subject={"identity":"actual","region":0,"knownness":{"permitsIdentity":True},"reviewedConceptProposals":[{
                "term":"CH1","scope":"subject","subject":subject_id,"region":region,"status":"learned-positive-retrieval",
                "calibrated":False,"exclusionAuthority":False,"identityContrastEvidence":{"margin":margin,
                    "sourceDisjoint":True,"confidenceCalibrated":False,"exclusionAuthority":False}}]}
            candidate={"identity":"CH1","associationStatus":association,"character":None,
                "preGraphCuePriority":{"familyCount":1},"evidence":[{"family":"HC","state":"supported-alternative",
                    "observed":{"family":"HC","subject":"actual","status":"accepted","visibility":visibility,
                        "applicability":"applicable","calibration":"actual","values":["HCblue"]},
                    "canonical":{"status":"known","evidenceGrade":grade,"values":["HCblue"],"evidence":["owner"]}}]}
            return self.invoke(call("candidate.index-review-witness",const(subject),const(candidate)),extra_functions=candidate_priority_functions())
        actual=evaluate()
        self.assertEqual(actual["state"],"index-and-reviewed-contrast")
        self.assertEqual(actual["families"],["HC"])
        self.assertFalse(actual["calibrated"]);self.assertFalse(actual["identityClaim"])
        for bad in (evaluate(association="conflicted"),evaluate(grade="signed-character-identity"),evaluate(margin=-.1),
                    evaluate(region=1),evaluate(subject_id="foreign"),evaluate(visibility="occluded")):
            self.assertIsNone(bad)

    def test_absent_k01_index_review_after_full_scan_does_not_promote_or_override_other_witness(self):
        from asterion.owned.resolver_native import merge
        def evaluate(count=1, complete=True, incumbent=.7, geometry=False):
            candidates=[{"identity":"other","probability":incumbent,"status":"compared-inferred"}]
            for i in range(count):
                identity=f"CH{i}"
                candidates.append({"identity":identity,"probability":None,"status":"comparison-knowledge-unavailable",
                    "independentIndexEvidence":{"state":"index-and-reviewed-contrast","identity":identity,"subject":"subject","region":0,
                        "calibrated":False,"canonicalWrite":False,"identityClaim":False}})
            if geometry:candidates.append({"identity":"graph","probability":None,"status":"insufficient-comparable-evidence",
                "alternateViewEvidence":{"state":"unscored-reference-review-priority","reviewedCorroboration":{
                    "scope":"reviewed-retrieval-priority-not-probability","identity":"graph","independentProbabilities":False,"canonicalWrite":False}}})
            summary=call("candidate.reduce-page",const(empty_scan()["summary"]),const(candidates),const({"resource":"actual-page"}))
            scan=merge(const({**empty_scan(),"complete":complete}),record(summary=summary))
            subject={"identity":"subject","region":0,"knownness":{"permitsIdentity":True,"openSetUnknown":False,
                "supported":True,"probability":.99,"calibration":"fixture"}}
            return self.invoke(call("identity.paged-decision",scan,const(subject),const({"revision":"pinned"})))
        actual=evaluate()
        self.assertEqual(actual["status"],"unresolved");self.assertIsNone(actual["identity"])
        self.assertEqual(actual["rankSummary"]["best"]["probability"],.7)
        self.assertEqual(actual["alternateViewReview"]["basis"],"independent-index-and-reviewed-contrast")
        self.assertEqual(actual["alternateViewReview"]["evidence"]["row"],1)
        for bad in (evaluate(count=2),evaluate(complete=False),evaluate(incumbent=.95),evaluate(geometry=True)):
            self.assertIsNone(bad["alternateViewReview"]);self.assertIsNone(bad["identity"])

    def test_unscored_reference_witness_prioritizes_only_a_unique_exact_review_after_catalog_scan(self):
        from asterion.owned.resolver_native import merge
        def evaluate(witness_count=1, complete=True, best=.75, wrong_identity=False, permits=True):
            candidates=[{"identity":"other","probability":best,"status":"compared-inferred"}]
            for i in range(witness_count):
                identity=f"CH{i}"
                candidates.append({"identity":identity,"probability":None,"status":"insufficient-comparable-evidence",
                    "alternateViewEvidence":{"state":"unscored-reference-review-priority","reviewedCorroboration":{
                        "scope":"reviewed-retrieval-priority-not-probability","identity":"wrong" if wrong_identity else identity,
                        "independentProbabilities":False,"canonicalWrite":False}}})
            summary=call("candidate.reduce-page",const(empty_scan()["summary"]),const(candidates),const({"resource":"actual-page"}))
            scan=merge(const({**empty_scan(),"complete":complete}),record(summary=summary))
            subject={"identity":"subject","knownness":{"permitsIdentity":permits,"openSetUnknown":False,
                "supported":True,"probability":.99,"calibration":"fixture"}}
            return self.invoke(call("identity.paged-decision",scan,const(subject),const({"revision":"pinned"})))
        actual=evaluate()
        self.assertEqual(actual["status"],"unresolved")
        self.assertIsNone(actual["identity"])
        self.assertFalse(actual["complete"])
        self.assertTrue(actual["pageScanComplete"])
        self.assertEqual(actual["rankSummary"]["best"]["probability"],.75)
        self.assertEqual(actual["rankSummary"]["missing"],1)
        self.assertEqual(actual["alternateViewReview"],{"identity":"CH0","evidence":{"resource":"actual-page","row":1,"field":"candidates"},
            "basis":"unscored-reference-and-reviewed-retrieval","scope":"review-first-not-identity","canonicalWrite":False})
        for adverse in (evaluate(witness_count=2),evaluate(complete=False),evaluate(best=.95),evaluate(wrong_identity=True),evaluate(permits=False)):
            self.assertIsNone(adverse["alternateViewReview"])
            self.assertIsNone(adverse["identity"])

    def test_reviewed_identity_corroboration_orders_only_existing_ambiguous_graph_witnesses(self):
        def evaluate(reviewed,probabilities=(.96,.94),complete=True):
            candidates=[{"identity":"leading","probability":probabilities[0],"status":"compared-inferred"},
                        {"identity":"alternate","probability":probabilities[1],"status":"compared-inferred"}]
            for i,candidate in enumerate(candidates):
                candidate["alternateViewEvidence"]={"state":"corroborated-review-priority"}
                if i in reviewed:
                    candidate["alternateViewEvidence"]["reviewedCorroboration"]={"scope":"reviewed-retrieval-priority-not-probability",
                        "identity":candidate["identity"],"independentProbabilities":False,"canonicalWrite":False}
            summary=call("candidate.reduce-page",const(empty_scan()["summary"]),const(candidates),const({"resource":"actual-page"}))
            from asterion.owned.resolver_native import merge
            scan=merge(const({**empty_scan(),"complete":complete}),record(summary=summary))
            subject={"identity":"subject","knownness":{"permitsIdentity":True,"openSetUnknown":False,"supported":True,"probability":.99,"calibration":"fixture"}}
            return self.invoke(call("identity.paged-decision",scan,const(subject),const({"revision":"pinned"})))
        actual=evaluate({1})
        self.assertEqual(actual["rankSummary"]["best"]["identity"],"leading")
        self.assertEqual(actual["rankSummary"]["best"]["probability"],.96)
        self.assertEqual(actual["rankSummary"]["runner"]["probability"],.94)
        self.assertIsNone(actual["identity"])
        self.assertEqual(actual["alternateViewReview"]["identity"],"alternate")
        self.assertEqual(actual["alternateViewReview"]["basis"],"geometry-and-reviewed-retrieval")
        self.assertIsNone(evaluate({0,1})["alternateViewReview"])
        self.assertIsNone(evaluate({1},complete=False)["alternateViewReview"])
        accepted=evaluate({1},probabilities=(.97,.80))
        self.assertEqual(accepted["identity"],"leading")
        self.assertIsNone(accepted["alternateViewReview"])

    def test_reviewed_corroboration_excludes_wrong_region_and_competing_reviewed_counterevidence(self):
        subject={"identity":"first","region":0,"reviewedConceptProposals":[]}
        def proposal(code,region=0,**extra):return {"term":code,"scope":"subject","subject":"first","region":region,
            "status":"learned-positive-retrieval","calibrated":False,"exclusionAuthority":False,**extra}
        subject["reviewedConceptProposals"]=[
            proposal("CH1",retrievalBasis="held-out-reviewed-original-metric",descriptorPrioritySimilarity=.8),
            proposal("CH2",region=1,descriptorPrioritySimilarity=.9),
            proposal("CH3",aperturePrioritySimilarity=.9,competingNegativeEvidence=True),
            proposal("CH4",positiveSimilarity=.99)]
        value=self.invoke(record(good=call("candidate.reviewed-corroboration",const(subject),const("CH1")),
            wrongRegion=call("candidate.reviewed-corroboration",const(subject),const("CH2")),
            conflict=call("candidate.reviewed-corroboration",const(subject),const("CH3")),
            raw=call("candidate.reviewed-corroboration",const(subject),const("CH4"))),extra_functions=candidate_priority_functions())
        self.assertEqual(set(value["good"]["routes"]),{"held-reviewed-diagonal","held-reviewed-descriptor"})
        self.assertFalse(value["good"]["independentProbabilities"])
        self.assertIsNone(value["wrongRegion"]);self.assertIsNone(value["conflict"]);self.assertIsNone(value["raw"])

    def test_only_supported_subject_terms_prioritize_and_exact_fallback_keeps_unknowns(self):
        def observation(family, term, subject="observed-person", visibility="visible"):
            return {"family": family, "subject": subject, "status": "accepted", "visibility": visibility,
                    "applicability": "applicable", "calibration": "fixture-only", "values": [term]}
        taxonomy = {"canonicalIndex": {"namespaces": {"CH": {"state": "active"}}},
                    "subjectOrder": ["EX", "ET", "HC", "HL"],
                    "families": {"EX": {"scope": "image"}, "ET": {"scope": "subject"},
                                 "HC": {"scope": "subject"}, "HL": {"scope": "subject"}},
                    "terms": {"EX001": {"family": "EX"}, "ET001": {"family": "ET"}, "HC001": {"family": "HC"},
                              "HL001": {"family": "HL"}, "HL002": {"family": "HL", "lifecycle": "retired"}}}
        person = {"identity": "observed-person", "observations": {
            "EX": observation("EX", "EX001"), "ET": observation("ET", "ET001", "other-person"),
            "HC": observation("HC", "HC001", visibility="occluded"), "HL": observation("HL", "HL001")}}
        image_only = {**person, "observations": {"EX": person["observations"]["EX"]}}
        retired_only = {**person, "observations": {"HL": observation("HL", "HL002")}}
        first = {"identity": "CH000017", "character": {"revision": "independent-pin"}}
        legacy_unknown = {"identity": "CH000042", "character": None}
        unavailable = {"identity": "CH000021", "character": {"revision": "not-currently-admitted"}}
        expressions = record(
            term=call("candidate.priority-term", const(person), const(taxonomy)),
            imageOnly=call("candidate.priority-term", const(image_only), const(taxonomy)),
            retiredOnly=call("candidate.priority-term", const(retired_only), const(taxonomy)),
            fallback=call("candidate.unvisited", const([first, legacy_unknown, unavailable]), const(["CH000017"])))
        actual = self.invoke(expressions, extra_functions=candidate_priority_functions())
        self.assertEqual(actual, {"term": "HL001", "imageOnly": None, "retiredOnly": None,
                                  "fallback": [legacy_unknown, unavailable]})

    def test_visible_multivalued_observations_only_supply_collective_candidate_retrieval(self):
        taxonomy={"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},
            "subjectOrder":["HC","EC","SP"],"families":{k:{"scope":"subject"} for k in ("HC","EC","SP")},
            "terms":{"HCblue":{"family":"HC"},"HCwhite":{"family":"HC"},"HCold":{"family":"HC","lifecycle":"retired"},
                     "ECgreen":{"family":"EC"},"ECred":{"family":"EC"},"SPelf":{"family":"SP"}}}
        def observation(family, values, **extra):
            return {"family":family,"subject":"first","status":"accepted","visibility":"visible","applicability":"applicable",
                "calibration":"fixture","values":values,**extra}
        person={"identity":"first","region":0,"observations":{"HC":observation("HC",["HCblue","HCold","HCwhite","HCblue","SPelf"]),
                "EC":observation("EC",["ECgreen","ECred"],visibility="occluded"),"SP":observation("SP",["SPelf"])}}
        foreign={"identity":"second","region":1,"observations":person["observations"]}
        unknown={**person,"observations":{"HC":observation("HC",["HCblue","HCwhite"],calibration=None)}}
        actual=self.invoke(record(first=call("candidate.priority-groups",const(person),const(taxonomy)),
            foreign=call("candidate.priority-groups",const(foreign),const(taxonomy)),
            unknown=call("candidate.priority-groups",const(unknown),const(taxonomy))),
            extra_functions=candidate_priority_functions())
        self.assertEqual(actual["first"],{"observed":["SPelf"],"qualifiedLearned":[],"retrievalOnly":["HCblue","HCwhite"]})
        self.assertEqual(actual["foreign"],{"observed":[],"qualifiedLearned":[],"retrievalOnly":[]})
        self.assertEqual(actual["unknown"],{"observed":[],"qualifiedLearned":[],"retrievalOnly":[]})

    def test_reviewed_cross_attribute_retrieval_requires_current_distinct_subject_families(self):
        taxonomy={"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},"subjectOrder":["SP","ET"],
            "families":{"SP":{"scope":"subject"},"ET":{"scope":"subject"},"EX":{"scope":"image"}},
            "terms":{"SPelf":{"family":"SP"},"SPother":{"family":"SP"},"SPold":{"family":"SP","lifecycle":"retired"},
                "ETpointed":{"family":"ET"},"ETround":{"family":"ET"},"EXcue":{"family":"EX"}}}
        def cue(term,source,**extra):
            return {"term":term,"scope":"subject","subject":"first","region":0,
                "status":"learned-positive-retrieval","calibrated":False,"exclusionAuthority":False,
                "retrievalBasis":"held-reviewed-attribute-association","associationCue":source,**extra}
        person={"identity":"first","region":0,"observations":{},"reviewedConceptProposals":[
            cue("ETpointed","SPelf",attributeProjectionMargin=.9),
            cue("SPother","SPelf"),cue("ETround","SPold"),cue("ETround","EXcue"),cue("ETround","missing"),
            cue("ETround","SPelf",region=1)]}
        value=self.invoke(call("candidate.priority-groups",const(person),const(taxonomy)),extra_functions=candidate_priority_functions())
        self.assertEqual(value,{"observed":[],"qualifiedLearned":[],"retrievalOnly":["ETpointed"]})

    def test_multiple_subjects_keep_qualified_novel_attribute_and_weak_retrieval_separate(self):
        taxonomy={"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},
            "subjectOrder":["HC","SP","EC"],
            "families":{"HC":{"scope":"subject"},"SP":{"scope":"subject"},"EC":{"scope":"subject"},"EX":{"scope":"image"}},
            "terms":{"HCblue":{"family":"HC"},"HCwhite":{"family":"HC"},"SPelf":{"family":"SP"},
                "ECred":{"family":"EC"},"ECnew":{"family":"EC"},"ECinvalid":{"family":"EC"},"EX001":{"family":"EX"},"SPretired":{"family":"SP","lifecycle":"retired"}}}
        def proposal(term,subject,region,**extra):
            return {"term":term,"subject":subject,"region":region,"scope":"subject",
                "status":"learned-concept-proposal","calibrated":False,"exclusionAuthority":False,**extra}
        direct={"family":"HC","subject":"first","status":"accepted","visibility":"visible","applicability":"applicable",
            "calibration":"fixture","values":["HCblue"]}
        first={"identity":"first","region":0,"observations":{"HC":direct},"reviewedConceptProposals":[
            proposal("HCwhite","first",0,attributeProjectionMargin=.2,competingNegativeEvidence=True),
            proposal("SPelf","first",0,attributeApertureEvidence={"margin":.3,"support":"two-independent-reviewed-source-groups","confidenceCalibrated":False}),
            proposal("ECred","first",0,status="learned-positive-retrieval"),
            proposal("ECnew","first",0,attributeIdentityTransferEvidence={"margin":.3,"identityDisjoint":True,"confidenceCalibrated":False,"exclusionAuthority":False}),
            proposal("ECinvalid","first",0,attributeIdentityTransferEvidence={"margin":.3,"identityDisjoint":False,"confidenceCalibrated":False,"exclusionAuthority":False}),
            proposal("SPretired","first",0,attributeProjectionMargin=.9),
            proposal("EX001","first",0,attributeProjectionMargin=.9),
            proposal("ECred","second",1,attributeProjectionMargin=.9),
            proposal("CH000001","first",0),proposal("CH000002","second",1)]}
        second={"identity":"second","region":1,"observations":{"HC":direct},"reviewedConceptProposals":first["reviewedConceptProposals"]}
        actual=self.invoke(record(first=call("candidate.priority-groups",const(first),const(taxonomy)),
            second=call("candidate.priority-groups",const(second),const(taxonomy)),
            firstIds=call("candidate.priority-identities",const(first),const(taxonomy)),
            secondIds=call("candidate.priority-identities",const(second),const(taxonomy))),
            extra_functions=candidate_priority_functions())
        self.assertEqual(actual["first"],{"observed":["HCblue"],"qualifiedLearned":["HCwhite","SPelf","ECnew"],"retrievalOnly":["ECred","ECinvalid"]})
        self.assertEqual(actual["second"],{"observed":[],"qualifiedLearned":["ECred"],"retrievalOnly":[]})
        self.assertEqual(actual["firstIds"],["CH000001"]);self.assertEqual(actual["secondIds"],["CH000002"])

    def test_reviewed_association_requires_current_active_subject_cue(self):
        taxonomy={"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},
            "families":{"SP":{"scope":"subject"},"EX":{"scope":"image"}},
            "terms":{"SPnew":{"family":"SP"},"SPold":{"family":"SP","lifecycle":"retired"},"EX001":{"family":"EX"}}}
        def proposal(identity,cue,region=0):
            return {"term":identity,"associationCue":cue,"subject":"first","region":region,"scope":"subject",
                "status":"learned-positive-retrieval","calibrated":False,"exclusionAuthority":False,
                "retrievalBasis":"held-reviewed-cue-association"}
        subject={"identity":"first","region":0,"reviewedConceptProposals":[proposal("CH10","SPnew"),
            proposal("CH20","SPold"),proposal("CH30","EX001"),proposal("CH40","SPmissing"),proposal("CH50","SPnew",1)]}
        actual=self.invoke(call("candidate.priority-identities",const(subject),const(taxonomy)),
            extra_functions=candidate_priority_functions())
        self.assertEqual(actual,["CH10"])

    def test_held_identity_contrast_demotes_learned_priority_without_excluding_roster(self):
        taxonomy={"canonicalIndex":{"namespaces":{"CH":{"state":"active"}}},"terms":{},"families":{}}
        def proposal(identity,margin,qualified=True):
            return {"term":identity,"subject":"first","region":0,"scope":"subject","status":"learned-positive-retrieval",
                "calibrated":False,"exclusionAuthority":False,"retrievalBasis":"held-reviewed-identity-contrast",
                "identityContrastEvidence":{"margin":margin,"sourceDisjoint":qualified,"confidenceCalibrated":False,"exclusionAuthority":False}}
        subject={"identity":"first","region":0,"reviewedConceptProposals":[proposal("CH10",-0.2),proposal("CH20",0.3),proposal("CH30",-0.5,False)]}
        roster=[{"identity":"CH10"},{"identity":"CH20"},{"identity":"CH30"}]
        actual=self.invoke(record(priority=call("candidate.priority-identities",const(subject),const(taxonomy)),
            corroborated=call("candidate.reviewed-corroboration",const(subject),const("CH20")),
            remaining=call("candidate.unvisited",const(roster),const(["CH20","CH30"]))),extra_functions=candidate_priority_functions())
        self.assertEqual(actual["priority"],["CH20","CH30"])
        self.assertEqual(actual["remaining"],[{"identity":"CH10"}])
        self.assertEqual(actual["corroborated"]["routes"],["held-reviewed-identity-contrast"])

    def test_missing_comparison_prevents_an_identity_even_with_a_high_leading_score(self):
        scan = empty_scan()
        scan.update(complete=True, pages=[{"resource": "actual-retained-page"}], summary={"count": 2, "scored": 1, "missing": 1,
            "best": {"identity": "numeric-case", "probability": 0.999}, "runner": None})
        subject = {"identity": "actual-observed-subject", "knownness": {"permitsIdentity": True, "openSetUnknown": False, "supported": True, "probability": .99, "calibration": "fixture"}}
        actual = self.invoke(call("identity.paged-decision", const(scan), const(subject), const({"revision": "actual-taxonomy-pin"})))
        self.assertIsNone(actual["identity"])
        self.assertFalse(actual["complete"])
        self.assertEqual(actual["status"], "unresolved")
        self.assertEqual(actual["missing_comparison_knowledge"], {"count": 1, "pages": scan["pages"]})


@pytest.fixture
def actual_recognition_result():
    location = os.environ.get("ASTERION_RECOGNITION_PAGE_CASE")
    if not location:
        raise OwnedFault("unacquired_acceptance_case", "Future page inspection needs actual acquired E08 results and independent expected records")
    case = json.loads(Path(location).read_text("utf-8"))
    if case.get("schema") != "asterion.recognition-page-acceptance/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied", "Actual native recognition inspection is not authorized")
    digest = sha256()
    with Path(case["file"]).open("rb") as source:
        for block in iter(lambda: source.read(65536), b""):
            digest.update(block)
    assert digest.hexdigest() == case["sha256"]
    with NativeLibrary(case["nativeLibrary"]).open(case["file"], **case["options"]) as session:
        yield case, session


def test_actual_retained_page_can_be_read_selected_and_reopened_without_training(actual_recognition_result):
    case, session = actual_recognition_result
    pin = session.request({"method": "capabilities"})
    for expected in case["pages"]:
        query = {"method": "viewRecognitionEvidence", "object": case["object"], "operation": "read", "pagePath": expected["path"],
            "pointer": expected["pointer"], "namespace": pin["namespace"], "revision": pin["revision"], "expected": pin["revision"]}
        before = session.request({"method": "viewState"})
        actual = session.request(query)
        assert actual["value"] == expected["value"]
        assert actual["page"]["sha256"] == expected["sha256"]
        assert session.request({"method": "viewState"}) == before
        selected = session.request({**query, "operation": "open"})["selection"]
        assert selected["evidenceResource"] == {"object": actual["page"]["resource"], "sha256": expected["sha256"], "pointer": expected["pointer"]}
        wrong = deepcopy(query)
        wrong["pagePath"] = "/source"
        with pytest.raises(Exception):
            session.request(wrong)
        assert session.request(query)["value"] == actual["value"]
