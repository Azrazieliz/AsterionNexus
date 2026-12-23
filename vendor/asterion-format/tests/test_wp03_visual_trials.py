"""Future WP03 source regressions; not executed acceptance evidence."""
from copy import deepcopy
from fractions import Fraction
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.native_experiments import NativeExperimentSession, artifact_selections
from asterion.owned.ownership import MemoryOwner
from asterion.owned.radiometric_observation import covered_area, tensor_values
from asterion.owned.retained_trial import RetainedTrialStore, RetainedTrial
from asterion.owned.visual_observation import selection_rows
from asterion.owned.wp03_visual_trials import (
    d03_theme_trial, d24_ribbon_edit, d26_learned_visual_trial, d27_theme_edits, d27_instruments,
    d27_focal_proof, d27_measurements, _d27_target, _d27_subjects,
    factorial_visual_cells, matched_visual_study, visual_source_scope,
)


def budget():
    return Budget(32 << 20, 10_000_000, 16 << 20)


LIMITS = {"maximumStages": 4, "maximumAttempts": 8, "maximumEventPages": 8,
          "eventPageSize": 64, "runBudget": {"work": 1000}, "resultBudget": {"work": 1000},
          "recoveryBudget": {"work": 1000}}


class ActualVisualMembership(unittest.TestCase):
    def setUp(self):
        self.policy = {"prefix": "image", "pointer": "/artifacts", "mediaType": "image/png",
                       "minimumCount": 2, "maximumCount": 2}
        self.tile = {"resource": "tile", "mime": "application/x-asterion-tile"}
        self.a = {"resource": "image-a", "mime": "image/png"}
        self.b = {"resource": "image-b", "mime": "image/png"}

    def test_collection_selects_actual_pngs_not_internal_tiles(self):
        rows = list(artifact_selections({"artifactSets": [self.policy]},
                                       {"artifacts": [self.tile, self.b, self.a]}, budget()))
        self.assertEqual(rows, [("image-0", self.b, "image/png"), ("image-1", self.a, "image/png")])

    def test_collection_rejects_duplicate_partial_and_extra_members(self):
        for handles in ([self.a, self.a], [self.tile, self.a],
                        [self.a, self.b, {"resource": "extra", "mime": "image/png"}]):
            with self.subTest(handles=handles), self.assertRaises(OwnedFault):
                list(artifact_selections({"artifactSets": [self.policy]}, {"artifacts": handles}, budget()))

    def test_sensor_coverage_is_union_not_sum(self):
        self.assertEqual(covered_area([(0, 0, 4, 4), (2, 0, 4, 4)], [5, 3], budget()), 15)
        self.assertEqual(covered_area([(0, 0, 2, 3), (3, 0, 2, 3)], [5, 3], budget()), 12)
        with self.assertRaises(OwnedFault):
            covered_area([(5, 0, 1, 1)], [5, 3], budget())

    def test_tensor_extent_must_be_materialized(self):
        self.assertEqual(tensor_values({"shape": [1, 2], "values": [0.2, 0.3]}, [1, 2]), [0.2, 0.3])
        for bad in ({"shape": [2, 1], "values": [0.2, 0.3]}, {"shape": [1, 2], "values": [0.2]}):
            with self.assertRaises(OwnedFault):
                tensor_values(bad, [1, 2])

    def test_exact_selection_requires_a_protected_complement(self):
        self.assertEqual(selection_rows(4, 2, [[0, 1, 2], [1, 0, 1]]), 3)
        for runs in ([[0, 0, 4], [1, 0, 4]], [[0, 0, 3], [0, 2, 2]], [[1, 0, 1], [0, 0, 1]]):
            with self.assertRaises(OwnedFault):
                selection_rows(4, 2, runs)


class FrozenVisualRecipes(unittest.TestCase):
    def test_matched_controls_are_complete(self):
        before = {"seed": 12, "width": 40, "height": 30, "instruction": "first direction", "styleSelection": None}
        after = {**before, "instruction": "second direction"}
        kwargs = dict(instruction="study", seed=12, baseline=before, candidate=after,
                      changed_roles=["instruction"], extent=[40, 30], grid=[4, 3],
                      minimum_distance=0.01, limits=LIMITS, maximum_bytes=65536)
        trial = matched_visual_study("actual-action", **kwargs)
        steps = trial["request"]["experiments"]["candidate"]["steps"]
        start = steps[0]["request"]
        self.assertEqual(start["action"], "compare")
        self.assertEqual(start["inputs"]["seed"], 12)
        self.assertIn("styleSelection", start["inputs"])
        self.assertIsNone(start["inputs"]["styleSelection"])
        for side in ("baselineInputs","candidateInputs"):
            self.assertNotIn("seed", start["inputs"][side])
            self.assertNotIn("styleSelection", start["inputs"][side])
        self.assertEqual(steps[1]["artifactSets"][0]["minimumCount"], 2)
        with self.assertRaises(OwnedFault):
            matched_visual_study("actual-action", **{**kwargs, "candidate": {**after, "width": 39}})
        with self.assertRaises(OwnedFault):
            matched_visual_study("actual-action", **{**kwargs,
                "candidate": {**after, "styleSelection": {"subject": "changed"}},
                "changed_roles": ["instruction", "styleSelection"]})

    def test_factorial_cells_have_all_independent_combinations(self):
        base = {"seed": 7, "width": 8, "height": 8, "character": 0, "theme": 0, "style": 0}
        levels = {key: [{"/" + key: 0}, {"/" + key: 1}] for key in ("character", "theme", "style")}
        rows = factorial_visual_cells(base, levels, maximum_cells=8)
        self.assertEqual(len(rows), 8)
        self.assertEqual(len({(r["inputs"]["character"], r["inputs"]["theme"], r["inputs"]["style"]) for r in rows}), 8)
        self.assertTrue(all(r["inputs"]["seed"] == 7 for r in rows))
        with self.assertRaises(OwnedFault):
            factorial_visual_cells(base, levels, maximum_cells=7)
        overlapping = {**levels, "style": [{"/theme": 0}, {"/theme": 1}]}
        with self.assertRaises(OwnedFault):
            factorial_visual_cells(base, overlapping, maximum_cells=8)

    def test_d24_rejects_overwriting_exact_protected_point(self):
        with self.assertRaises(OwnedFault):
            d24_ribbon_edit("action", instruction="ribbon", seed=1,
                original={"filename": "plate.png", "size": 20, "sha256": "a" * 64},
                editable_runs=[[600, 399, 3]], mark_region={"runs": [[1, 1, 1]]},
                limits=LIMITS, maximum_bytes=100)

    def test_native_authority_records_are_canonical_and_entry_is_e01(self):
        rows = [{"namespace": "visual", "revision": "a" * 64, "profile": "E01"},
                {"namespace": "character", "revision": "b" * 64, "profile": "K01"},
                {"namespace": "style", "revision": "c" * 64, "profile": "K04"},
                {"namespace": "theme", "revision": "d" * 64, "profile": "K03"}]
        entry = {"namespace": "visual", "revision": "a" * 64, "operation": "produce"}
        result = visual_source_scope({"sourceProfiles": rows, "entry": entry}, require_knowledge=True)
        self.assertEqual([r["namespace"] for r in result["sourceProfiles"]],
                         ["character", "style", "theme", "visual"])
        with self.assertRaises(OwnedFault):
            visual_source_scope({"sourceProfiles": rows, "entry": {**entry, "namespace": "theme",
                "revision": "d" * 64}}, require_knowledge=True)
        with self.assertRaises(OwnedFault):
            visual_source_scope({"sourceProfiles": rows + [rows[0]], "entry": entry}, require_knowledge=True)

    def test_d03_observes_both_actual_resolved_versions(self):
        trial = d03_theme_trial(version="a", contexts={key: {} for key in
            ("frontal", "occluded", "blocked-light", "repaired")},
            sides=[{"version": "a"}, {"version": "b"}], controlled_paths=["/same"],
            changed_paths=["/varied"], seed=4,
            search={"maximumBranches": 2, "maximumSolutions": 2, "maximumFrontierStates": 4},
            producer={}, extent=[4, 4], regions={"version-a": {}, "version-b": {}}, maximum_bytes=4096)
        steps = trial["request"]["experiments"]["candidate"]["steps"]
        resolves = [s for s in steps if s["id"] in {"resolve-a", "resolve-b"}]
        self.assertEqual([s["request"]["inputs"]["version"] for s in resolves], ["a", "b"])
        self.assertEqual(trial["truth"]["D03Versions"], {"a": "a", "b": "b"})

    def test_d27_initial_local_shared_and_historical_studies_are_all_frozen(self):
        namespace = "02020202-0202-4202-8202-020202020202"
        def make(pointer, before, after):
            return {"namespace":namespace, "expected_revision":"a"*64, "targets":[{"kind":"objects",
                "id":"profile", "pointer":"/payload/data/theme/"+pointer,"expected":before,"replacement":after,
                "authority":namespace, "evidence":["independent signed change"]}],"preconditions":[], "protected":{},
                "reconciliation":["knowledge.reconcile"],"effects":[],"retention":"retain","interpreted_intent":"edit"}
        local=make("versions/b/delta/refinements/light/parameters/ratio",3.5,3.0)
        shared=make("shared/rules/light/variation/parameters/ratio/maximum",4.0,3.0)
        with self.assertRaises(OwnedFault):
            _d27_target(namespace,"b",local,shared,local)
        with self.assertRaises(OwnedFault):
            _d27_target(namespace,"a",local,shared,shared)
        with self.assertRaises(OwnedFault):
            _d27_subjects({"a":{"lead":["1"]},"b":{"lead":["1","1"]}})
        phases = ("initial", "local", "shared", "historical")
        trial = d27_theme_edits(namespace=namespace, initial_revision="a" * 64, version_a="a", version_b="b",
            local_patch=local, shared_patch=shared, failing_patch=shared, failure_code="E_CONFLICT",
            initial_a_context={"same":"room","varied":1}, initial_b_context={"same":"room","varied":2},
            local_b_context={"same":"room","varied":2}, seed="1"*64,
            search={"maximumBranches": 2, "maximumSolutions": 2, "maximumFrontierStates": 4},
            render_producer={"namespace":"renderer","revision":"b"*64,"operation":"produce/image",
                             "inputs":{},"constructionRole":"scene"},
            subject_bindings={"a":{"lead":["1"]},"b":{"lead":["1","2"]}},focal_rule_id="focal",
            render_extent=[4, 4], render_maximum_bytes=4096,
            render_regions={p: {"a": {"mark": {}}, "b": {"mark": {}}} for p in phases},
            controlled_paths=["/same"], changed_paths=["/varied"],
            solution_indices={p: [0, 0] for p in phases}, system_objects={"a": "sys-a", "b": "sys-b"})
        steps = trial["request"]["experiments"]["candidate"]["steps"]
        self.assertEqual([s["id"] for s in steps if s["id"].startswith("study-")],
                         ["study-" + p for p in phases])
        self.assertEqual(len(trial["request"]["visualImageObservations"]["candidate"]), 8)
        self.assertEqual(trial["truth"]["D27FailureCode"],"E_CONFLICT")
        for method in ("derivativeDescribe","derivativeSelect"):
            self.assertEqual(sum(row.get("request",{}).get("method")==method for row in steps),8)
        self.assertEqual(sum(row.get("request",{}).get("operation")=="theme.construct" for row in steps),8)
        self.assertIn("reopen-failure-final", [step["id"] for step in steps])
        self.assertEqual(trial["truth"]["D27Renderer"], {"namespace": "renderer", "revision": "b" * 64,
                                                        "operation": "produce/image"})
        roles=[phase+"-"+side for phase in phases for side in ("a","b")]
        policy={"requireNativeInspection":False,"blinded":False,"reviewerRole":"owner","requiredArtifactIds":roles,
                "criteria":[{"id":"visible","kind":"approval"}],"d27FocalProof":d27_focal_proof(trial),
                "task":"d27","evidence":"held","independentGroup":"sealed","metric":"D27/complete_versions"}
        review={key:policy[key] for key in ("task","evidence","independentGroup","metric")}
        review.update(reviewPolicy=policy,policyDigest="b"*64)
        allocated=dict(focal_rule={"obligation":"mandatory","authority":"owner","verification":"visible"},
            review=review, reviewer_namespace="04040404-0404-4404-8404-040404040404", reviewer_keys=["f"*64],
            review_criterion="visible",export_policy={},max_input_bytes=1<<20,maximum_elements=4096,maximum_checks=1024)
        measured = d27_measurements(trial,**allocated)
        self.assertEqual(len(measured),9)
        self.assertIn("D27/obligation_variability", {row["specification"]["metric"] for row in measured})
        ranges=next(row["specification"] for row in measured if row["specification"]["metric"]=="D27/shared_ratio_interval")
        self.assertEqual([row["pointers"][0].split("/")[-1] for row in ranges["actualComponents"]],["minimum","maximum"])
        roles.pop()
        with self.assertRaises(OwnedFault):
            d27_measurements(trial,**allocated)
        imagery = next(row["specification"] for row in measured if row["specification"]["metric"]=="D27/local_theme_rules")
        self.assertIn({"actual": "/independentVisual/images/historical-b/sourceSha256",
                       "otherActual": "/native_state/steps/study-historical/result/artifacts/1/sha256",
                       "relation": "equal"}, imagery["checks"])

    def test_d26_cache_omission_is_the_actual_producing_file(self):
        trial = d26_learned_visual_trial("action", knowledge={"characterSources": ["character"],
                "characterSelections": [{"id": "feature"}], "styleKnowledgeSource": {"id": "style"},
                "styleSelection": {"id": "learned", "protectedFeatures": ["feature"]}},
            instruction="unfamiliar", seed=1, extent=[4, 4], regions={}, limits=LIMITS, maximum_bytes=4096,
            model_weight="a" * 64, style_body="b" * 64, optional_cache="c" * 64,
            phone_cache={"backend": "vulkan", "caseNonce": "1" * 64,
                         "requestSha256": "2" * 64, "verificationKey": "3" * 64},
            source_pins={"character": {"namespace": "character", "revision": "d" * 64},
                         "style": {"namespace": "style", "revision": "e" * 64}})
        exp = trial["request"]["experiments"]["candidate"]
        steps = {s["id"]: s for s in exp["steps"]}
        self.assertEqual(steps["missing-cache"]["file"], "visual-original")
        self.assertEqual(steps["missing-cache"]["executionFileRole"], "visual")
        self.assertEqual(steps["start"]["file"], "visual")
        self.assertIn("visual-original", exp["immutableReceivers"])
        self.assertEqual(steps["flow-coordinate"]["kind"], "flowTrainingCoordinate")
        self.assertEqual(steps["missing-style-body"]["omittedDigest"], "b" * 64)
        from asterion.owned.d26_visual_omission import validate_d26_plan, verify_route
        from asterion.owned.wp03_visual_trials import d26_visual_instruments
        frozen = {"gate": "G13", "profile": "E01", "fixtures": ["D26"],
                  "workedObservations": {"D26": {"owned_weight_deletion_rejected": "actual_parameters",
                                                "cache_deletion_survives": "portable_inference"}},
                  "instruments": {"actual_parameters": {"kind": "exact", "identity": "D26/owned_weight_deletion_rejected"},
                                  "portable_inference": {"kind": "exact", "identity": "D26/cache_deletion_survives"}}}
        validate_d26_plan([frozen])
        self.assertEqual(verify_route(trial["request"], trial["truth"], frozen), trial["truth"]["D26PhoneCache"])
        no_package_cache = deepcopy(trial)
        no_package_cache["truth"]["D26Omissions"].pop("missing-cache")
        no_package_cache["request"]["experiments"]["candidate"]["steps"].remove(steps["missing-cache"])
        verify_route(no_package_cache["request"], no_package_cache["truth"], frozen)
        no_package_cache["truth"].pop("D26PhoneCache")
        with self.assertRaises(OwnedFault):
            verify_route(no_package_cache["request"], no_package_cache["truth"], frozen)
        substituted = deepcopy(frozen)
        substituted["instruments"]["actual_parameters"]["identity"] = "D26/actual_complete_png"
        with self.assertRaises(OwnedFault):
            validate_d26_plan([substituted])
        steps["missing-weight"]["variant"] = "missing-cache"
        with self.assertRaises(OwnedFault):
            verify_route(trial["request"], trial["truth"], frozen)
        metrics = d26_visual_instruments(extent=[4, 4], regions={}, export_policy={},
                                         max_input_bytes=1 << 20, maximum_elements=4096)
        deletion = next(row["specification"] for row in metrics
                        if row["specification"]["metric"] == "D26/owned_weight_deletion_rejected")
        self.assertIn({"actual": "/native_state/steps/missing-style-body/result/d26Omission/bodySha256",
                       "otherActual": "/native_state/steps/construction/result/records/0/payload/knowledgeCooperation/style/invocation/receipt/body",
                       "relation": "equal"}, deletion["checks"])

    def test_d26_only_reachable_flow_weights_and_real_typed_spans(self):
        from asterion.owned.independent_package import Allocation, Node
        from asterion.owned.wp04_g13_learned_closure import _outputs_use_owned_parameters, _project, _SignedChunk
        meter = budget()
        graph = {"origin": "asterion-developed", "inputs": {"state": {}, "time": {}, "native": {}},
                 "nodes": [{"id": "velocity-result", "inputs": ["state", "time", "native", "active"]}],
                 "parameters": {"active": {}, "unused": {}}, "outputs": {"velocity": "velocity-result"}}
        with Allocation(meter) as scratch:
            selected = _outputs_use_owned_parameters(graph, meter, scratch, output="velocity", required=("state", "native", "time"))
            self.assertEqual(list(selected), ["active"])
            graph["nodes"][0]["inputs"].remove("time")
            with self.assertRaises(OwnedFault):
                _outputs_use_owned_parameters(graph, meter, scratch, output="velocity", required=("state", "native", "time"))
            node = lambda kind, value: Node(kind, value, 0, 0)
            span = node("tag", (60003, node("array", [
                node("tag", (60001, node("bytes", bytes(32)))), node("uint", 6), node("uint", 4)])))
            actual = _project(node("array", [span]), meter, scratch)[0]
            self.assertIsInstance(actual, _SignedChunk)
            self.assertEqual(actual, {"chunk": "00" * 32, "kind": 6, "bytes": 4})
            equivalent = node("map", [(node("text", key), node("text" if key == "chunk" else "uint", value))
                                      for key, value in actual.items()])
            self.assertNotIsInstance(_project(equivalent, meter, scratch), _SignedChunk)

    def test_d26_readback_recovers_only_dispatch_bound_and_rejects_constant_invocations(self):
        from asterion.owned.d26_visual_omission import _invocations
        from asterion.owned.independent_package import Allocation
        from asterion.owned.package import native_dispatch_body
        from asterion.owned.wp04_g13_learned_closure import _signed_bound
        for limit in (1, 63, 64, 127, 128, 65536, 8 << 20):
            self.assertEqual(_signed_bound(native_dispatch_body("program", max_input_bytes=limit, kernel="tensor.flow")), limit)
        call = {"op": "native.invoke", "request": {"op": "record", "fields": {
            "operation": {"op": "const", "value": "flow"}, "revision": {"op": "const", "value": "self"}}}}
        program = {"schema": "asterion.program/1", "body": {"op": "const", "value": call},
                   "functions": {"not-called": {"body": call}}}
        meter = budget()
        with Allocation(meter) as scratch:
            self.assertEqual(list(_invocations(program, "owner", meter, scratch)), [])
            program["body"] = {"op": "call", "name": "not-called", "args": []}
            self.assertEqual(list(_invocations(program, "owner", meter, scratch)), [("flow", None)])

    def test_d26_cache_receipt_rejects_another_case_or_forged_bytes(self):
        # Structural signature and observation binding only, never device evidence.
        import json
        from types import SimpleNamespace
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
        from asterion.owned.d26_visual_omission import observe_cache
        signer = Ed25519PrivateKey.generate()
        key = signer.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw).hex()
        scope = {"caseNonce": "1" * 64, "backend": "vulkan", "requestSha256": "2" * 64, "verificationKey": key}
        source = {"namespace": "fixture", "revision": "3" * 64, "signedManifestChunk": "4" * 64, "closureDigest": "5" * 64}
        phase = {"actualOutput": {"mediaType": "image/png", "sha256": "6" * 64, "bytes": 200},
                 "actualAcceleratorCalls": 4, "sourceRevision": source["revision"]}
        witness = {"schema": "asterion.wp04.d26-phone-cold-cache-observation/1",
            "signedSource": {**source, "profile": "E01", "operation": "produce/visual", "mechanism": "signed"},
            "processCachesDiscarded": True, "persistentCacheRequired": False,
            "actualRemovedCache": {"sha256": "7" * 64, "bytes": 128}, "built": phase, "warm": phase, "cold": phase,
            **{name: scope[name] for name in ("backend", "caseNonce", "requestSha256")}}
        raw = json.dumps(witness).encode()
        envelope = signer.sign(b"ASTERION/d26-phone-cache/v1\0" + raw) + raw
        flow = {"profile":"E01", "producerKeys": [], "directOperation": "produce/visual", "directMechanism": "signed"}
        result = SimpleNamespace(native_state={"steps": {
            "missing-weight": {"result": {"d26Omission": flow}},
            "missing-style-body": {"result": {"d26Omission": {"producerKeys": []}}},
            "owned-visual": {"result": source}}})
        with tempfile.TemporaryDirectory() as root:
            path = Path(root) / "independent.bin"
            host = {"path": path, "verificationKey": key}
            path.write_bytes(envelope)
            self.assertEqual(observe_cache(result, scope, host, budget())["cold"], phase)
            with self.assertRaises(OwnedFault):
                observe_cache(result, {**scope, "caseNonce": "9" * 64}, host, budget())
            path.write_bytes(envelope[:-1] + b" ")
            with self.assertRaises(OwnedFault):
                observe_cache(result, scope, host, budget())

    def test_d26_separate_ordinary_domains_and_callable_successor(self):
        from asterion.owned.d26_domain_omission import DOMAIN, CREATED, validate_domains
        from asterion.owned.d11_sound_trials import GATES as sound
        from asterion.owned.d12_voice_trials import GATES as voice
        def route(profile, gate, fixture, observable, metrics):
            return {"profile":profile,"gate":gate,"fixtures":[fixture,"D26"],
                    "observables":list(metrics),"workedObservations":{"D26":{
                        CREATED if gate=="G11" else DOMAIN:observable}},
                    "instruments":{k:{"kind":"exact","identity":v} for k,v in metrics.items()}}
        rows = [route("E05","G07","D11","complete_form",sound),
                route("E06","G08","D12","character_identity_invoked",voice),
                route("E07","G09","D13","long_document",{"long_document":"long"}),
                route("E07","G11","D16","learned_closures",
                      {"all_sixteen_original":"create","learned_closures":"operate"})]
        validate_domains(rows)
        for i in range(len(rows)):
            with self.assertRaises(OwnedFault):
                validate_domains(rows[:i]+rows[i+1:])
        rows[1]["instruments"]["notes"]["identity"]="unrelated"
        with self.assertRaises(OwnedFault):
            validate_domains(rows)

    def test_d26_sung_identity_uses_voicing_not_score_pitch_or_mask(self):
        from asterion.owned.d26_domain_omission import _active_adjoints, LEARNERS, selection
        payload={"ownedOperations":{"singing_performance":"perform"},"deliveryMode":"singing",
                 "timeline":{"segments":[{"start_sample":0}]},
                 "acousticPerformance":{"voiced":{"values":[0.8]},"hz":{"values":[218]}},
                 "performance":{"voicing":[{"sample":0,"value":0.8}],"pitch":[{"sample":0,"valueHz":220}]}}
        actual={"result":{"construction":"v","objects":[{"id":"v","type":"owned:E06-construction","payload":payload}]},
                "mechanism":"voice","receipt":{"body":"body"}}
        role=selection(actual,"E06","singing")["role"]
        self.assertEqual(LEARNERS[role][2],"voiced")
        payload["performance"]["voicing"][0]["value"]=0.25
        with self.assertRaises(OwnedFault):
            selection(actual,"E06","singing")
        graph={"outputs":{"voiced":"head"},"nodes":[
            {"op":"embedding","id":"phones","inputs":["labels","table"]},
            {"op":"attention","id":"head","inputs":["phones","k","v","mask"]}]}
        path=_active_adjoints(graph,"voiced",Mock(),Mock())
        self.assertIn("table",path)
        self.assertFalse(path.intersection({"labels","mask"}))

    def test_d26_does_not_substitute_supplied_text_or_audio_for_learned_operation(self):
        from asterion.owned.d26_domain_omission import selection
        for profile,mode,payload in [
                ("E07","document",{"tokens":[1],"sourceDocument":{"text":"edited"}}),
                ("E05","music",{"scoreTokens":[1],"stems":[{"latent":1,"tokens":[1],
                   "nativeSource":{"sourceBinding":"external"}}]})]:
            with self.assertRaises(OwnedFault):
                selection({"result":{"construction":"x","objects":[{"id":"x",
                    "type":"owned:"+profile+"-construction","payload":payload}]}},profile,mode)

    def test_recovery_keeps_d20_parameter_selection(self):
        session = object.__new__(NativeExperimentSession)
        session.closure_variant_observation = Mock(return_value={})
        selected = {"mechanism": "real", "parameter": "stem", "model": "a" * 64, "span": 0}
        step = {"id": "omitted-weight", "kind": "closureVariant", "file": "recognition", "variant": "without",
                "omittedDigest": "b" * 64, "ownedParameter": selected}
        session._observe_closure_step(step, [step])
        self.assertEqual(session.closure_variant_observation.call_args.kwargs["owned_parameter"], selected)



class PublicationRecovery(unittest.TestCase):
    def fixture(self):
        session = object.__new__(NativeExperimentSession)
        parent, candidate = "a" * 64, "b" * 64
        session.revisions = {"theme": parent}
        session.options = {"theme": {"revision": parent}}
        session._reopen_required = set()
        session._invoke = Mock()
        session._actual_publication_head = Mock()
        staged = {"status": "staged", "published": False, "patchId": "patch",
                  "patch": {"expected_revision": parent}, "snapshot": {"stagedBehaviorAdmission": {
                    "protocol": "asterion.staged-coherence/1", "baseline": parent,
                    "candidate": candidate, "localCoherence": True}}}
        return session, staged, parent, candidate

    def test_lost_receipt_recovers_signed_head_without_second_commit(self):
        session, staged, parent, candidate = self.fixture()
        session._actual_publication_head.return_value = {"revision": candidate, "parents": [parent], "namespace": "theme"}
        with MemoryOwner(budget()) as owner:
            result, witness = session._resume_publication("theme", {"patchId": "patch"}, staged, {}, 10, owner)
        self.assertEqual(result["revision"], candidate)
        self.assertFalse(witness["nativeReceiptRecovered"])
        self.assertFalse(witness["newExecution"])
        self.assertIn("theme", session._reopen_required)
        session._invoke.assert_not_called()

    def test_unrelated_head_or_wrong_parent_cannot_publish(self):
        for actual, parents in (("c" * 64, ["a" * 64]), ("b" * 64, ["c" * 64])):
            session, staged, _, _ = self.fixture()
            session._actual_publication_head.return_value = {"revision": actual, "parents": parents, "namespace": "theme"}
            with MemoryOwner(budget()) as owner, self.assertRaises(OwnedFault):
                session._resume_publication("theme", {"patchId": "patch"}, staged, {}, 10, owner)
            session._invoke.assert_not_called()

    def test_unchanged_head_restages_exact_candidate_before_committing(self):
        session, staged, parent, candidate = self.fixture()
        session._actual_publication_head.return_value = {"revision": parent, "parents": [], "namespace": "theme"}
        session._invoke.side_effect = [(deepcopy(staged), {"operation": "nativeStagePatch"}),
            ({"revision": candidate, "published": True}, {"operation": "nativeCommitPatch"})]
        with MemoryOwner(budget()) as owner:
            result, witness = session._resume_publication("theme", {"patchId": "patch"}, staged, {"patch": {}}, 10, owner)
        self.assertEqual(result["revision"], candidate)
        self.assertEqual(witness["restagingWitness"]["operation"], "nativeStagePatch")
        self.assertEqual(session._invoke.call_count, 2)

    def test_publication_frontier_rejects_a_gap(self):
        with tempfile.TemporaryDirectory() as root:
            store = RetainedTrialStore(Path(root) / "evidence.json")
            binding = {"key": "a" * 64, "recipeDigest": "b" * 64}
            row = {"schema": "asterion.publication-trial-checkpoint/1", "submission": binding,
                   "index": 2, "prefix": "c" * 64, "previous": None}
            store._read_checkpoint_pointer = Mock(side_effect=[None, row])
            with MemoryOwner(budget()) as owner, self.assertRaises(OwnedFault):
                store.publication_checkpoint(binding, {}, 2, budget(), owner)

    def test_retained_prefix_cannot_be_substituted(self):
        with tempfile.TemporaryDirectory() as root:
            store = RetainedTrialStore(Path(root) / "evidence.json")
            experiment = {"schema": "asterion.native-experiment/1", "steps": []}
            allocation = budget()
            original = RetainedTrial("K03", {"experiment": digest(experiment), "steps": {}}, {}, [], None)
            prefix = store.capture_prefix(original, experiment, allocation)
            with MemoryOwner(allocation) as owner:
                actual = store.restore_prefix(prefix, experiment, allocation, owner)
                self.assertEqual(actual.native_state, original.native_state)
                with self.assertRaises(OwnedFault):
                    store.restore_prefix(prefix, {"other": True}, allocation, owner)


class ActualTrainingCoordinate(unittest.TestCase):
    def test_d26_actual_training_helper_matches_independent_rational_reference(self):
        from asterion.owned.flow_objective import flow_training_coordinates
        state, velocity = flow_training_coordinates(Fraction(4, 5), Fraction(-1, 5), Fraction(1, 4))
        self.assertEqual(state, Fraction(1, 20))
        self.assertEqual(velocity, Fraction(1, 1))


if __name__ == "__main__":
    unittest.main()
