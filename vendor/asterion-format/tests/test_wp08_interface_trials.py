"""Future D29 allocation regressions; no product execution in coding."""
import unittest
from asterion.owned.contracts import OwnedFault
from asterion.owned.wp08_interface_trials import PROFILES, freeze_layout_trials, native_device_review_instrument

class NativeInterfaceAllocation(unittest.TestCase):
    def files(self):
        return {p: {"namespace": f"00000000-0000-4000-8000-{i+1:012x}", "revision": f"{i+1:064x}"} for i,p in enumerate(PROFILES)}

    def allocate(self, files):
        return freeze_layout_trials(files=files, viewport=(1080, 1920), export_policy={},
                                    max_input_bytes=1<<20, maximum_elements=100000)

    def test_all_derivatives_and_machine_only_taxonomy(self):
        trial=self.allocate(self.files())
        self.assertEqual(set(trial["profiles"]), set(PROFILES))
        self.assertEqual(trial["profiles"]["K07"]["reviewArtifactIds"], [])
        self.assertFalse(any(s.get("kind")=="captureFrame" for s in trial["profiles"]["K07"]["experiment"]["steps"]))
        for p in set(PROFILES)-{"K07"}:
            self.assertTrue(trial["profiles"][p]["reviewArtifactIds"])
            self.assertTrue(any(s.get("kind")=="captureFrame" for s in trial["profiles"][p]["experiment"]["steps"]))
            steps=trial["profiles"][p]["experiment"]["steps"]
            for index,step in enumerate(steps):
                if step.get("kind")=="captureFrame":
                    self.assertIsNone(step.get("view"))
                    request=steps[index-1]["request"]
                    self.assertEqual(request["method"],"viewSection")
                    self.assertEqual(step["id"],"frame-"+request["section"])

    def test_missing_and_duplicate_actual_files_fail(self):
        files=self.files()
        del files["E09"]
        with self.assertRaises(OwnedFault): self.allocate(files)
        files=self.files();files["E09"]=files["E08"]
        with self.assertRaises(OwnedFault): self.allocate(files)

    def test_d29_palettes_must_belong_to_both_equipment_cards(self):
        from asterion.owned.wp08_interface_trials import freeze_character_theme_trial
        files = self.files()
        equipment = [{"object": f"equipment-{i}", "illustration": f"equipment-plate-{i}", "mesh": f"mesh-{i}"} for i in range(2)]
        plates = [{"object": row["illustration"], "nativePath": "/palette", "palette": ["#7f7961"]} for row in equipment]
        voice = {"object": "voice", "attributionPath": "/content/attribution", "attribution": "owner-attested",
                 "resourcePointer": "/content/sample"}
        versions = [{"version": f"version-{i}", "system": f"system-{i}", "nativePath": "/dependency", "value": f"role-{i}"} for i in range(2)]
        def allocate(plate_rows):
            return freeze_character_theme_trial(files={p: files[p] for p in ("K01", "K03")}, equipment=equipment,
                plates=plate_rows, voice=voice, version_systems=versions, export_policy={}, max_input_bytes=1<<20,
                maximum_elements=1000, maximum_checks=100)
        wrong = {**plates[1], "object": "unrelated-portrait"}
        with self.assertRaisesRegex(OwnedFault, "actual linked plate"):
            allocate([plates[0], wrong])
        sealed = allocate([wrong, *plates])
        self.assertEqual({row["object"] for row in sealed["protectedTruth"]["plates"]},
                         {"unrelated-portrait", "equipment-plate-0", "equipment-plate-1"})

    def test_native_review_cannot_be_substituted_by_candidate_claim(self):
        descriptor=native_device_review_instrument(metric="D29/native-review",reviewer_namespace="e5ae8a98-6c8c-498d-ac7b-8cfb09eaf187",
            reviewer_keys=["a"*64],criterion="Actual contextual selection",export_policy={},max_input_bytes=1<<20,maximum_elements=64)
        spec=descriptor["specification"]
        self.assertEqual(spec["measure"],"owner-review")
        self.assertTrue(spec["requireNativeInspection"])
        self.assertFalse(spec["requireBlinded"])

    def test_g17_requires_all_native_content_roles_and_actions(self):
        from asterion.owned.wp08_g17_allocation import freeze_annex_profile
        with self.assertRaises(OwnedFault):
            freeze_annex_profile(profile="K01",file=self.files()["K01"],roles={},actions={},
                export_policy={},max_input_bytes=1<<20,maximum_elements=64)

    def test_g17_rejects_status_only_observation(self):
        from asterion.owned.wp08_g17_allocation import _semantic
        for field in ("/status","/available","/request/operation","/revision"):
            with self.assertRaises(OwnedFault): _semantic(field)
        self.assertEqual(_semantic("/content/native/geometry"),"/content/native/geometry")

    def test_g17_rejects_incomplete_release_allocation(self):
        from asterion.owned.wp08_g17_allocation import require_g17_coverage
        with self.assertRaises(OwnedFault):
            require_g17_coverage([],annex_clauses=["actual-annex-clause"])

    def test_creator_and_research_authority_are_not_implicitly_read_only(self):
        from asterion.owned.experiment_authority import ExperimentCapability, OPERATIONS
        for method,operation in (("nativeCreator","advance"),("nativeOriginalCharacter","start"),
                                 ("nativeCollection","advance"),("nativeResearch","select")):
            cap=ExperimentCapability(method,operation,{},1)
            self.assertTrue(cap.mutates)
            with self.assertRaises(OwnedFault): cap.validate(None)
        self.assertFalse(ExperimentCapability("nativeCreator","inspect",{},1).mutates)
        self.assertFalse(ExperimentCapability("nativeResearch","inspect",{},1).mutates)
        self.assertNotIn("admit",OPERATIONS["nativeResearch"])
        self.assertNotIn("submit",OPERATIONS["nativeResearch"])

    def test_annex_registry_requires_each_actual_profile_action_and_target(self):
        from asterion.owned.wp08_g17_allocation import annex_clause_registry,clause,action_matches
        registry=annex_clause_registry()
        for profile in PROFILES:
            self.assertIn(clause(profile,"layout","fixed"),registry)
        self.assertIn(clause("E03","action","diagonal-replacement"),registry)
        self.assertIn(clause("E04","effect","long-planar-correction"),registry)
        self.assertIn(clause("E08","effect","scoped-reinspection"),registry)
        self.assertIn(clause("K01","coverage","all-derivatives"),registry)
        self.assertNotIn(clause("K07","device","SM-S948B-native"),registry)
        self.assertFalse(action_matches("diagonal-replacement",{"method":"nativeRetainedSurfaceCorrection","operation":"invoke","mode":"material"},{"nativeRetainedSurfaceCorrection"}))
        self.assertTrue(action_matches("diagonal-replacement",{"method":"nativeRetainedSurfaceCorrection","operation":"invoke","mode":"retriangulate"},{"nativeRetainedSurfaceCorrection"}))
        self.assertFalse(action_matches("scoped-reinspection",{"method":"derivativeTask","operation":"reinspect"},{"derivativeTask"}))

    def test_e08_annex_actions_reject_acknowledgements_and_crossed_retained_pages(self):
        from asterion.owned.wp08_g17_allocation import profile_actions, action_matches, e08_witness_path
        methods = profile_actions("E08")
        partition = {"method": "viewRecognitionEvidence", "object": "retained-result",
                     "pagePath": "/interpretations/0/partitions/alternativePages/2",
                     "pointer": "/content/alternatives/1", "operation": "open"}
        overlay = {**partition, "pointer": "/content/alternatives/1/subjects/3"}
        comparison = {**partition, "pagePath": "/interpretations/0/identifications/1/candidatePages/3",
                      "pointer": "/content/candidates/2/graph/assignments", "operation": "read"}
        self.assertTrue(action_matches("hypotheses", partition, methods["hypotheses"]))
        self.assertTrue(action_matches("source-region-overlay", overlay, methods["source-region-overlay"]))
        self.assertTrue(action_matches("cross-reference", comparison, methods["cross-reference"]))
        self.assertFalse(action_matches("cross-reference", partition, methods["cross-reference"]))
        self.assertFalse(action_matches("hypotheses", {**partition, "operation": "close"}, methods["hypotheses"]))
        self.assertFalse(action_matches("hypotheses", {**partition, "operation": []}, methods["hypotheses"]))
        self.assertFalse(action_matches("source-region-overlay", {**overlay, "operation": "read"}, methods["source-region-overlay"]))
        self.assertFalse(action_matches("source-region-overlay", {"method": "viewImage"}, methods["source-region-overlay"]))
        self.assertFalse(action_matches("cross-reference", {"method": "nativeQuery", "operation": "get"}, methods["cross-reference"]))
        pointer = "/selection/evidenceResource/pointer"
        self.assertTrue(e08_witness_path("source-region-overlay", overlay, pointer, overlay["pointer"]))
        self.assertFalse(e08_witness_path("source-region-overlay", overlay, pointer, partition["pointer"]))
        self.assertFalse(e08_witness_path("source-region-overlay", overlay, "/readOnly", True))
        self.assertTrue(e08_witness_path("cross-reference", comparison, "/value/0/state", "assigned"))
        self.assertFalse(e08_witness_path("cross-reference", comparison, "/selection/evidenceResource/object", "retained-page"))

    def test_review_requires_actual_capture_binding(self):
        from asterion.owned.wp08_g17_allocation import attach_native_device_review
        args=dict(profile="K01",target="SM-S948B-native",reviewer_namespace="e5ae8a98-6c8c-498d-ac7b-8cfb09eaf187",reviewer_keys=["a"*64],export_policy={},max_input_bytes=1<<20,maximum_elements=64)
        with self.assertRaises(OwnedFault):
            attach_native_device_review({"reviewArtifactIds":["invented"],"experiment":{"steps":[]},"instruments":[]},**args)

    def test_role_inventory_checks_all_actual_members_and_optional_absence(self):
        from asterion.owned.wp08_g17_allocation import role_inventory_observation, ROLES
        class Meter:
            def charge(self, **kw): pass
        roles = ROLES["K04"]
        cards = [{"role": role, "id": role, "native": {"actual": role}, "handle": {"object": role}}
                 for role in roles]
        sections = ("overview", "grammar", "studies", "variation")
        result = {}
        for i, section in enumerate(sections):
            rows = cards[:2] if i == 0 else [cards[i+1]]
            result[section] = {"observation": {"operation": "derivativeDescribe"}, "result": {
                "profile": "K04", "missing": [], "sections": [
                    {"id": other, "loaded": i == j, "cards": rows if i == j else []}
                    for j, other in enumerate(sections)]}}
        for card in cards:
            result[card["id"]] = {"observation": {"operation": "derivativeSelect"}, "result": {"content": card}}
        step = {"id": "inventory", "kind": "interfaceRoleInventory", "file": "K04",
                "sections": list(sections), "selections": {role: [role] for role in roles}}
        self.assertEqual(role_inventory_observation(step, result, Meter())["nativeCardCount"], len(roles))
        step["selections"][roles[-1]] = []
        with self.assertRaises(OwnedFault):
            role_inventory_observation(step, result, Meter())

    def test_g17_writing_passage_needs_a_literal_read_and_live_context_change(self):
        from asterion.owned.wp08_g17_allocation import profile_actions, action_matches, _e07_passage_witness
        authority=self.files()["E07"];path="/payload/text";digest="d"*64;literal="🦉e\u0301"
        select={"method":"nativeText","operation":"select","object":"retained-work","textPath":path,
                "sha256":digest,"start":1,"end":4,"text":literal}
        methods=profile_actions("E07")["passage-selection"]
        self.assertTrue(action_matches("passage-selection",select,methods))
        self.assertFalse(action_matches("passage-selection",{**select,"method":"derivativeSelect"},methods))
        self.assertFalse(action_matches("passage-selection",{**select,"text":"🦉é"},methods))
        read={"method":"nativeText","operation":"read","object":"retained-work","textPath":path,"sha256":digest}
        requests={"before":{"method":"viewState"},"read":read,"select":select,"after":{"method":"viewState"}}
        handle={**authority,"object":"retained-work","textRange":{"path":path,"sha256":digest,"start":1,"end":4,"text":literal,
                 "links":[{"path":"/payload/passages/0","kind":"passage","start":0,"end":5,"native":{"speaker":"Narrator"}}]}}
        page={"object":"retained-work","textPath":path,"sha256":digest,"offsetUnit":"unicode-scalar","start":0,"end":5,
              "text":"A"+literal+"B"}
        observations=[{"step":"read","path":"/"+key,"value":value} for key,value in page.items()]
        observations.append({"step":"select","path":"/selection","value":handle})
        changes=[{"before":"before","after":"after","path":"/selected","beforeValue":None,"afterValue":handle}]
        def witness(obs=observations, delta=changes):
            return _e07_passage_witness("select",requests,requests,obs,delta,authority,authority["revision"])
        self.assertTrue(witness())
        self.assertFalse(witness(delta=[]))
        self.assertFalse(witness(obs=observations[-1:]))
        self.assertFalse(witness(delta=[{**changes[0],"beforeValue":handle}]))
        self.assertFalse(witness(obs=observations[:-1]+[{**observations[-1],"value":{**handle,
            "textRange":{**handle["textRange"],"links":[]}}}]))

    def test_interface_media_membership_rejects_repeated_actual_handle(self):
        from asterion.owned.conformance import Artifact
        from asterion.owned.wp08_interface_trials import actual_artifact_membership
        class Meter:
            def charge(self, **kw): pass
        rows = {"first": Artifact("first", "image/png", "a"*64, 32, "owner", "b"*64, resource="one"),
                "second": Artifact("second", "image/png", "c"*64, 32, "owner", "b"*64, resource="two")}
        step = {"id": "actual", "file": "E01", "kind": "interfaceArtifactMembership", "artifacts": ["first", "second"]}
        self.assertEqual(actual_artifact_membership(step, rows, Meter())["count"], 2)
        rows["second"] = Artifact("second", "image/png", "a"*64, 32, "owner", "b"*64, resource="one")
        with self.assertRaises(OwnedFault):
            actual_artifact_membership(step, rows, Meter())
