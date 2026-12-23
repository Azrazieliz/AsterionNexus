"""Future native study-refit counterexamples; no execution in code-only work.

These are controlled polynomial/colour cases written as source. They inspect
actual signed-file operation results and separately decoded raster output;
they do not stand in for acquired Character fidelity or held-out evidence.
"""
from copy import deepcopy
from hashlib import sha256
import io
import os
from pathlib import Path
import tempfile
import unittest
import uuid

from asterion.knowledge_character_studies import (install_studies, prepare_model, compile_study_reconstruction,
    compile_study_verification, compile_study_local_correction)
from asterion.knowledge_character_study_binding import study_binding_functions
from asterion.knowledge_providers import Assembly, Call, L, List, Program, R, I, G, C, V, ordinary_contract, KnowledgeProvider
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem


def budget():
    return Budget(512 << 20, 1_000_000_000, 512 << 20)


def authored_study(feature="anchor"):
    root = sha256(b"authored-native-study-polynomial-counterexample").hexdigest()
    native = {"width":8, "height":8, "frame":"independent-authored-study", "units":"px",
        "paths":[{"id":"actual-cubic-study", "commands":[{"op":"M", "point":[0.0, 0.0]},
            {"op":"C", "control1":[1.0, 0.0], "control2":[2.0, 0.0], "point":[3.0, 0.0]}],
            "stroke":[.2, .3, .4, 1.0], "width":1.0, "authoredHistory":{"retained":"independent drawing"}},
            {"id":"unaffected-equipment-detail", "points":[[6, 6], [7, 7]], "stroke":[0.0, 0.0, 0.0, 1.0], "width":1.0}],
        "palette":{"swatches":[{"feature":feature, "rgb":[51, 77, 102]}]},
        "legend":{"entries":[{"feature":feature, "text":"Exact independent source feature"}]},
        "sourceAuthorship":{"scope":"authored mathematical test", "canonicalObservation":False}}
    locator = lambda command, parameter: {"kind":"bezier-parameter", "path":"/paths/0", "id":"actual-cubic-study", "command":command, "parameter":parameter}
    target = {"kind":"affine", "sourceDimensions":2, "sourcePath":f"/features/{feature}/native/position",
        "sourceFrame":"canonical-authored-planar", "sourceUnits":"px", "sourceFramePath":f"/features/{feature}/native/frame",
        "sourceUnitsPath":f"/features/{feature}/native/units",
        "side":"left", "sidePath":f"/features/{feature}/native/side",
        "orientation":"outward", "orientationPath":f"/features/{feature}/native/orientation",
        "matrix":[[1.0, 0.0], [0.0, 1.0]], "offset":[0.0, 0.0]}
    model = {"representation":"canonical", "frame":native["frame"], "units":native["units"], "evidence":[root],
        "paths":[{"pointer":"/paths/0", "id":"actual-cubic-study"}],
        "policy":{"editWeight":1.0, "curvatureWeight":1.0, "constraintTolerance":1e-8, "stationarityTolerance":1e-8,
            "rankTolerance":1e-10, "pivotTolerance":1e-12, "maximumDisplacement":4.0, "maximumControls":16},
        "anchors":{"end":{"feature":feature, "locator":locator(1, 1.0), "target":target, "mode":"hard",
            "tolerance":1e-8, "scope":"actual independently authored drawing", "evidence":[root]}},
        "protected":{"start":{"locator":locator(0, 0.0), "tolerance":1e-8, "scope":"retained drawing origin", "evidence":[root]}},
        "adjacency":{}, "orientation":{},
        "appearance":{"paint":{"feature":feature, "sourcePath":f"/features/{feature}/native/colour",
            "colorSpace":"srgb", "colorSpacePath":f"/features/{feature}/native/colorSpace", "scope":"independent study colour convention", "evidence":[root],
            "sites":[{"pointer":"/paths/0/stroke", "encoding":"unit", "role":"paint", "matrix":[[1, 0, 0], [0, 1, 0], [0, 0, 1], [0, 0, 0]],
                "offset":[0, 0, 0, 1], "tolerance":1e-8},
                {"pointer":"/palette/swatches/0/rgb", "encoding":"byte", "role":"palette", "matrix":[[255, 0, 0], [0, 255, 0], [0, 0, 255]],
                    "offset":[0, 0, 0], "tolerance":0}]}}}
    feature_value = {"role":"authored-test-anchor", "native":{"position":[3.0, 0.0], "frame":"canonical-authored-planar", "units":"px",
        "colour":[.2, .3, .4], "colorSpace":"srgb", "side":"left", "orientation":"outward"}, "evidence":[root]}
    return root, native, model, feature_value


class NativeCharacterStudyTests(unittest.TestCase):
    _seed = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    _public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "Separately authorized tests require the actual built native library; missing execution is not a pass.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.key = self.root/"authored-test-key"
        self.key.write_bytes(self._seed)
        self.namespace = str(uuid.uuid4())
        self.trust = {self.namespace:[self._public]}
        root, native, model, feature = authored_study()
        self.evidence = root
        item = WorkItem("CH000001", "K01", "original", None, (root,), self.namespace,
            "authored-mathematical-fixture", ("controlled-native-study-equations",), {"export_policy":{}, "maximum_input_bytes":32 << 20}, 19)
        self.assembly = Assembly(item, budget(), self.namespace)
        self.feature = self.assembly.object("character/feature/anchor", "character:feature", feature, evidence=[root])
        self.study = self.assembly.asset("character/canonical", {"native":native, "palette":native["palette"], "legend":native["legend"], "evidence":[root]})
        self.knowledge = {"features":{self.feature:feature}, "correspondences":[],
            "nativeStudies":{"schema":"asterion.character-studies/1", "models":{"canonical":model}},
            "nativeReconciliation":{"validator":"independent-whole-Character-obligation-not-claimed-by-this-fixture", "rules":{}}}
        install_studies(self.assembly, self.knowledge, {"canonical":self.study}, {"anchor":self.feature}, [root])
        self.specification = self.knowledge["nativeStudies"]
        self.original = deepcopy(self.assembly.records["objects"][self.study])

    def invoke(self, program, inputs, outputs, *, knowledge=None, pin_local_source=False):
        # A fresh package per invocation makes the current signed canonical
        # source explicit, including the independent verifier's profile query.
        assembly = Assembly(self.assembly.item, budget(), self.namespace)
        for field in ("identities", "records", "content", "data", "operations", "pending_operations", "owned_models", "native_bindings",
                "chunks", "owned_roots", "exports", "uncertainty", "dependencies"):
            setattr(assembly, field, deepcopy(getattr(self.assembly, field)))
        profile = assembly.object("asterion.profile", "asterion:profile", {"content":assembly.content,
            "data":{"character":deepcopy(knowledge or self.knowledge)}, "operations":assembly.operations})
        roots = [{"table":table, "id":identity} for table, records in assembly.records.items() for identity in records]
        assembly.program("controlled-study-regression", program, ordinary_contract("regression", "native-study", inputs.keys(), outputs), dependencies=roots)
        state = assembly.finish()
        exports = {**state["exports"], "asterion.profile":{"object":profile, "contract":ordinary_contract("character", "profile", [], ["native"]),
            "policy":{}, "closureRoots":[{"table":"objects", "id":profile}]}}
        path = self.root/("native-study-"+str(uuid.uuid4())+".asterion")
        created = self.library.construct({"construct":True, "edit":True, "path":str(path), "namespace":self.namespace, "profile":"K01",
            "signingKeyFile":str(self.key), "trustedKeys":self.trust, "records":state["records"], "chunks":state["chunks"],
            "exports":exports, "ownedRoots":state["ownedRoots"], "evidenceRoots":[self.evidence], "validationReceipts":[]})
        if pin_local_source:
            inputs=deepcopy(inputs)
            inputs["request"]["source"]["revision"]=created["revision"]
        with self.library.open(path, trustedKeys=self.trust, compute=True) as session:
            return session.request({"method":"nativeInvoke", "operation":"controlled-study-regression", "inputs":inputs})["result"]

    def reconstruct(self, candidate):
        return self.invoke(compile_study_reconstruction(self.namespace, self.specification), {
            "before":self.knowledge, "candidate":candidate, "records":[self.original], "affected":[self.feature], "allocated":{}, "seed":19},
            ["knowledge", "records", "chunks", "witnesses", "uncertainty"])

    def verify(self, candidate, record, *, before_override=None, source_override=None):
        before = {"objects":{self.study:self.original if source_override is None else source_override}}
        if before_override is not None:
            before["objects"][self.specification["profileObject"]] = before_override
        return self.invoke(compile_study_verification(self.namespace, self.specification), {
            "before":before, "candidate":{"objects":{self.study:record}}, "knowledge":candidate, "affected":[self.feature], "witnesses":[]},
            ["complete", "valid", "checks", "scope", "empiricalIdentityAccepted"])

    def test_actual_cubic_refit_equals_independent_polynomial_minimum(self):
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["position"] = [3.0, 1.0]
        result = self.reconstruct(candidate)
        record = result["records"]["objects"][self.study]
        commands = record["payload"]["paths"][0]["commands"]
        # With d0=0,d3=1, the exact independent objective is
        # 37*a*a-36*a*b+37*b*b-36*b+13. Its unique critical point
        # is a=324/1045, b=666/1045. No producer matrices are reused.
        self.assertEqual(commands[0]["point"], [0.0, 0.0])
        self.assertAlmostEqual(commands[1]["control1"][1], 324/1045, places=10)
        self.assertAlmostEqual(commands[1]["control2"][1], 666/1045, places=10)
        self.assertAlmostEqual(commands[1]["point"][1], 1.0, places=10)
        self.assertEqual([commands[1][key][0] for key in ("control1", "control2", "point")], [1.0, 2.0, 3.0])
        self.assertEqual(record["payload"]["paths"][1], self.original["payload"]["paths"][1])
        self.assertEqual(record["payload"]["legend"], self.original["payload"]["legend"])
        self.assertEqual(record["id"], self.study)
        self.assertEqual(set(result["records"]["objects"]), {self.study})
        check = self.verify(candidate, record)
        self.assertTrue(check["valid"])
        self.assertFalse(check["empiricalIdentityAccepted"])

    def test_canonical_source_cannot_be_forged_in_the_candidate_before_snapshot(self):
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["position"] = [3.0, 1.0]
        record = self.reconstruct(candidate)["records"]["objects"][self.study]
        forged_profile = {"id":self.specification["profileObject"], "payload":{"data":{"character":candidate}}}
        self.assertTrue(self.verify(candidate, record, before_override=forged_profile)["valid"],
            "The verifier must use the current actual signed canonical source, as reconciliation already projects the candidate profile.")
        tampered = deepcopy(record)
        tampered["payload"]["paths"][0]["commands"][1]["control1"][1] += .2
        self.assertFalse(self.verify(candidate, tampered, before_override=forged_profile)["valid"])

    def test_actual_signed_study_cannot_be_substituted_in_the_staged_before_snapshot(self):
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["position"] = [3.0, 1.0]
        record = self.reconstruct(candidate)["records"]["objects"][self.study]
        self.assertTrue(self.verify(candidate, record)["valid"])
        forged_source = deepcopy(self.original)
        forged_candidate = deepcopy(record)
        for media in (forged_source, forged_candidate):
            # Changing both snapshots identically used to make the
            # independent-field comparison certify substituted artwork.
            media["payload"]["paths"][1]["points"][0][0] += 1
        self.assertFalse(self.verify(candidate, forged_candidate, source_override=forged_source)["valid"])
        self.assertFalse(self.verify(self.knowledge, forged_source, source_override=forged_source)["valid"])

    def test_signed_same_sided_native_study_refuses_mirrored_canonical_anchor(self):
        for key, value in (("side", "right"), ("orientation", "inward")):
            candidate = deepcopy(self.knowledge)
            candidate["features"][self.feature]["native"][key] = value
            # Unchanged numeric coordinates cannot disguise altered
            # anatomical authority as an unaffected independent drawing.
            with self.assertRaisesRegex(Exception, "(?i)(actual-canonical-feature-dimension|native|require)"):
                self.reconstruct(candidate)
            with self.assertRaises(Exception):
                self.verify(candidate, self.original)

    def test_independent_verification_rejects_unrelated_edit_and_forged_minimum(self):
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["position"] = [3.0, 1.0]
        record = self.reconstruct(candidate)["records"]["objects"][self.study]
        for pointer in ("unrelated", "identity", "history", "minimum"):
            tampered = deepcopy(record)
            if pointer == "unrelated":
                tampered["payload"]["paths"][1]["points"][0][0] += 1
            elif pointer == "identity":
                tampered["id"] = str(uuid.uuid4())
            elif pointer == "history":
                tampered["payload"]["paths"][0]["authoredHistory"] = {"retained":"replaced"}
            else:
                tampered["payload"]["paths"][0]["commands"][1]["control2"][1] += .1
            try:
                accepted = self.verify(candidate, tampered)["valid"]
            except Exception:
                accepted = False
            self.assertFalse(accepted, pointer)

    def test_actual_paint_palette_and_decoded_native_raster_change_together(self):
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["colour"] = [.32, .32, .32]
        record = self.reconstruct(candidate)["records"]["objects"][self.study]
        native = record["payload"]
        for actual in native["paths"][0]["stroke"][:3]:
            self.assertAlmostEqual(actual, .32)
        self.assertEqual(native["palette"]["swatches"][0]["rgb"], [82, 82, 82])
        self.assertEqual(native["paths"][0]["commands"], self.original["payload"]["paths"][0]["commands"])
        self.assertTrue(self.verify(candidate, record)["valid"])
        self.assembly.program("controlled-native-study-png", {"schema":"asterion.codec/1", "format":"png", "input":"media", "layout":"native-illustration"},
            ordinary_contract("codec", "png", ["media"], ["bytes", "mime", "sha256", "format"]))
        code = Program(G({"op":"native.invoke", "request":R(operation=C(self.assembly.operation("controlled-native-study-png")), revision=C("self"), inputs=R(media=I("/native")))}, "/result"))
        actual = self.invoke(code, {"native":native}, ["bytes", "mime", "sha256", "format"])
        raw = actual["bytes"]
        if isinstance(raw, dict):
            raw = raw["nativeBytes"]
        raw = bytes(raw)
        self.assertEqual(actual["mime"], "image/png")
        self.assertEqual(actual["sha256"], sha256(raw).hexdigest())
        from PIL import Image
        image = Image.open(io.BytesIO(raw)).convert("RGBA")
        self.assertEqual(image.size, (8, 8))
        samples = [image.getpixel((x, y)) for y in range(2) for x in range(4) if image.getpixel((x, y))[3]]
        self.assertTrue(samples, "Inspect actual raster pixels, not the producer's correspondence metadata.")
        self.assertTrue(all(max(pixel[:3])-min(pixel[:3]) <= 1 for pixel in samples))

    def test_repeated_contradictory_anchor_cannot_disappear_in_rank_selection(self):
        specification = deepcopy(self.specification)
        model = specification["models"]["canonical"]
        extra = deepcopy(model["boundAnchors"][0])
        extra["id"] = "anchor/conflicting"
        extra["target"]["matrix"] = [[2.0, 0.0], [0.0, 2.0]]
        model["boundAnchors"].append(extra)
        self.specification = specification
        self.knowledge["nativeStudies"] = deepcopy(specification)
        candidate = deepcopy(self.knowledge)
        candidate["features"][self.feature]["native"]["position"] = [3.0, 1.0]
        with self.assertRaises(Exception):
            self.reconstruct(candidate)

    def test_unit_reinterpretation_and_out_of_gamut_are_explicit_conflicts(self):
        for field, value in (("units", "m"), ("colour", [1.2, .3, .4])):
            candidate = deepcopy(self.knowledge)
            candidate["features"][self.feature]["native"][field] = value
            with self.assertRaises(Exception):
                self.reconstruct(candidate)

    def test_direct_signed_local_study_gesture_keeps_other_controls_paint_and_heldout_membership(self):
        root,native,model,_=authored_study()
        hold=sha256(b"independent pre-enrolled study interior observation").hexdigest()
        path=native["paths"][0]
        path["commands"]=[{"op":"M","point":[1.0,1.0]},
            {"op":"C","control1":[3.,6.],"control2":[5.,6.],"point":[7.,1.]},{"op":"Z"}]
        path["closed"]=True
        def locator(command,parameter):
            return {"kind":"bezier-parameter","path":"/paths/0","id":path["id"],"command":command,"parameter":parameter}
        model["orientation"]={"curve-area":{"locators":[locator(0,0.),locator(1,.5),locator(1,1.)],
            "minimumAreaRatio":0.5,"minimumDoubleArea":0.5,"scope":"measured local handedness grid","evidence":[root]}}
        model["localCorrection"]={"schema":"asterion.character-study-local-edit-policy/1","anchors":["anchor/end"],
            "maximumTargets":1,"maximumDisplacement":1.0,"protectedInterior":[{
                "path":"/paths/0","scope":"held-out retained nonempty and empty pixel membership","evidence":[hold],
                "witnesses":[{"pixel":[3,2],"radius":0},{"pixel":[7,7],"radius":0,"membership":"outside"}]}],
            "protectedExterior":{"schema":"asterion.character-study-exterior-protection/1","scope":"retained independent study bottom row",
                "editableRectangle":[0,0,8,7],"evidence":[hold]}}
        model["representation"]=self.study
        prepared=prepare_model(model,native,self.knowledge,{"anchor":self.feature},[root,hold],self.assembly.budget)
        self.assembly.records["objects"][self.study]["payload"]=deepcopy(native)
        program=compile_study_local_correction(self.namespace,{"models":{"canonical":prepared}})
        request={"schema":"asterion.character-study-local-correction/1","model":"canonical","frame":native["frame"],"units":"px",
            "source":{"namespace":self.namespace,"revision":"self","object":self.study},
            "targets":[{"anchor":"anchor/end","displacement":[0.0,0.25]}]}
        outputs=["state","source","candidate","checks","canonicalMutation","scope"]
        result=self.invoke(program,{"request":request},outputs,pin_local_source=True)
        changed=result["candidate"]["payload"]
        end=changed["paths"][0]["commands"][1]["point"]
        self.assertAlmostEqual(end[0],7.)
        self.assertAlmostEqual(end[1],1.25)
        self.assertEqual(changed["paths"][0]["commands"][1]["control1"],path["commands"][1]["control1"])
        self.assertEqual(changed["paths"][0]["commands"][1]["control2"],path["commands"][1]["control2"])
        self.assertEqual(changed["paths"][1],native["paths"][1])
        self.assertEqual(changed["palette"],native["palette"])
        self.assertTrue(result["checks"]["heldoutInterior"][0]["valid"])
        self.assertTrue(result["checks"]["heldoutExterior"]["complete"])
        self.assertEqual(result["checks"]["heldoutExterior"]["checkedExteriorPixels"],8)
        self.assertFalse(result["canonicalMutation"])
        self.assertFalse(changed["studyLocalCorrection"]["published"])
        with self.assertRaises(Exception):
            self.invoke(program,{"request":request},outputs)
        narrow=deepcopy(prepared)
        narrow["localCorrection"]["protectedExterior"]["editableRectangle"]=[0,0,1,1]
        narrow_program=compile_study_local_correction(self.namespace,{"models":{"canonical":narrow}})
        escaped=deepcopy(request)
        escaped["targets"][0]["displacement"]=[0.,0.8]
        with self.assertRaises(Exception):
            self.invoke(narrow_program,{"request":escaped},outputs,pin_local_source=True)
        bad=deepcopy(request)
        bad["targets"].append({"anchor":"anchor/end","displacement":[0.0,0.5]})
        with self.assertRaises(Exception):
            self.invoke(program,{"request":bad},outputs,pin_local_source=True)

    def test_registered_original_cell_uses_entire_error_patch_in_native_independent_study(self):
        # The correspondence path first authenticates an immutable source/target
        # registration. This future fixture isolates its actual numerical
        # mapping and the separately rasterized derived membership check, not
        # third-party calibration, artifact publication, or owner acceptance.
        profile={"maximumBindings":2,"maximumMappedRaysPerBinding":6,"maximumPatchRadiusPixels":4,
            "minimumAbsoluteDeterminant":1e-8,"maximumRegisteredErrorPixels":1.,
            "bindings":{}}
        functions=study_binding_functions(self.namespace,profile)
        program=Program(L([
            ("mapped",Call("hull.study.map-ray",I("/ray"),I("/registration"),I("/view"))),
            ("proof",{"op":"media.verify-plate-coverage","request":R(path=I("/path"),width=C(8),height=C(8),
                witnesses=List(V("mapped")))}),
        ],R(mapped=V("mapped"),proof=V("proof"))),functions)
        original={"ray":{"pixel":[3,3],"barycentricEnclosure":[[.4,.6],[.1,.3],[.1,.3]]},
            "registration":{"matrix":[[1.,0.,0.],[0.,1.,0.]],"maximumErrorPixels":0.1,"evidenceRoot":"signed-registration-fixture"},
            "view":{"root":"independent-original-fixture","sourceMediaSha256":"a"*64,"partition":"heldout"},
            "path":{"points":[[0.,0.],[8.,0.],[8.,8.],[0.,8.]],"closed":True}}
        result=self.invoke(program,original,["mapped","proof"])
        self.assertEqual(result["mapped"]["pixel"],[3,3])
        self.assertEqual(result["mapped"]["radius"],2)
        self.assertTrue(result["proof"]["complete"])
        narrower=deepcopy(original)
        narrower["path"]["points"]=[[2.,2.],[5.,2.],[5.,5.],[2.,5.]]
        self.assertFalse(self.invoke(program,narrower,["mapped","proof"])["proof"]["complete"])

    def test_no_canonical_change_preserves_exact_independent_record(self):
        record = self.reconstruct(deepcopy(self.knowledge))["records"]["objects"][self.study]
        self.assertEqual(record, self.original)
        self.assertTrue(self.verify(self.knowledge, record)["valid"])


class CharacterStudyProviderSourceTests(unittest.TestCase):
    def test_ordinary_K01_provider_installs_scoped_real_reconstruction_and_verifier(self):
        root, native, model, feature = authored_study()
        namespace = str(uuid.uuid4())
        item = WorkItem("CH000001", "K01", "original", None, (root,), namespace, "authored-future-test",
            ("controlled-source-integration",), {"export_policy":{}, "maximum_input_bytes":32 << 20}, 19)
        assembly = Assembly(item, budget(), namespace)
        character = {"identity":{"canonicalForm":"CH000001", "name":"Authored source integration"}, "features":{"anchor":feature},
            "graph":{"nodes":{"anchor":{"type":"native-anchor", "role":"authored-test-anchor"}}, "relations":{}},
            "voice":{}, "correspondences":[], "detailRoles":["anchor"],
            "articulation":{"quaternionLinearThreshold":1e-8, "barycentricSumTolerance":1e-9, "rules":{}},
            "nativeStudies":{"schema":"asterion.character-studies/1", "models":{"canonical":model}},
            "nativeReconciliation":{"validator":"separately-owned-whole-Character-verifier-required", "rules":{}}}
        representations = {"model":{"frame":"authored-native-3d", "units":"m", "evidence":[root],
            "native":{"vertices":[[0, 0, 0], [1, 0, 0], [0, 1, 0]], "faces":[[0, 1, 2]]}}}
        for label in ("canonical", "clinical", "detail/anchor"):
            value = deepcopy(native)
            value["paths"][0]["authoredHistory"]["retained"] = label
            representations[label] = {"native":value, "palette":value["palette"], "legend":value["legend"], "evidence":[root]}
        KnowledgeProvider("K01", None)._character(assembly, character, representations, item, (), None, assembly.budget)
        repair = character["nativeReconciliation"]["rules"]["native-independent-studies"]
        self.assertEqual(repair["operation"], "character.studies.reconstruct")
        self.assertEqual(repair["validator"], "character.studies.verify")
        self.assertIn(repair["operation"], assembly.exports)
        self.assertIn(repair["validator"], assembly.exports)
        self.assertEqual(repair["writes"], [{"table":"objects", "id":character["representations"]["canonical"]}])
        self.assertTrue(character["correspondences"])
        self.assertNotEqual(character["representations"]["canonical"], character["representations"]["clinical"])
        self.assertFalse(character["voice"]["availability"]["constructionComplete"])
        self.assertNotEqual(character["nativeReconciliation"]["validator"], repair["validator"])
