"""Future native-closure regressions; never an artistic acceptance substitute.

Run only in the separately authorized execution/validation phase, against the
explicitly installed source-built native library. The fixtures are authored
mathematical counterexamples, not acquired Character/Methodology intelligence.
No learned checkpoint is initialized or substituted by these tests.
"""
import math
import os
import tempfile
import unittest
import uuid
from copy import deepcopy
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem
from asterion.knowledge_providers import (
    Assembly, Program, C, V, I, G, R, Q, A, At, List, Require, Call, L, Map,
    ordinary_contract, compile_character_fit, compile_character_deform, compile_character_graph_match,
    compile_motion, motion_program_functions, compile_methodology_population,
    compile_knowledge_reconciliation, compile_artist, compile_style, native_request_scope,
)
from asterion.knowledge_scene import scene_math, compile_solver, compile_theme_construction
from asterion.knowledge_geometry import gltf_pose_functions, articulation_functions
from asterion.knowledge_character import compile_shape_reconstruction, compile_shape_verification
from asterion.knowledge_motion import period_functions, continuous_driver_functions, native_law_functions
from asterion.knowledge_methodology import compile_role_fitting
from asterion.knowledge_motion_retarget import retarget_functions, receiver_state_functions, compile_motion_retarget
from asterion.knowledge_motion_closure import closure_functions, compile_motion_cycle_verification, CATEGORIES as MOTION_CLOSURE_CATEGORIES
from asterion.knowledge_music import musical_math, compile_form, compile_originality, motif_transform_functions, compile_artist_articulate, compile_whole_form_search, fit_artist_native_structure, compile_arrangement
from asterion.knowledge_music_form import fit_form_history
from asterion.knowledge_music_orchestration import fit_performance_responses
from asterion.knowledge_music_placement import fit_section_placements
from asterion.knowledge_music_evidence import grounded_artist_observations
from asterion.knowledge_music_mix import fit_artist_mix
from asterion.knowledge_style import style_math, contour_functions
from asterion.knowledge_style_acquisition import robust_regression, induce_rule_tree, acquire_style_rules


def authored_musical_factors():
    """Mathematical native constraints, never a trained Artist or demo asset."""
    articulation = [{"value": "authored-held", "weight": 1}]
    velocity = [{"value": 0.5, "weight": 1}]
    notes = {"bass": (48, "harmonic", 0), "inner": (52, "harmonic", 1), "upper": (55, "harmonic", 2), "lead": (60, "melody", 0)}
    roles = {role: {"kind": kind, "minimum": pitch, "maximum": pitch, "initialPitch": pitch,
        "preferredPitch": pitch, "maximumLeap": 0, "movementWeight": 1.0, "centreWeight": 0.0,
        "slots": [role], "articulations": deepcopy(articulation), "velocities": deepcopy(velocity),
        "chordToneIndices": [tone], "phraseFunctions": ["authored-phrase"]} for role, (pitch, kind, tone) in notes.items()}
    slots = {role: {"instrument": "authored-instrument", "channel": index, "minimum": pitch, "maximum": pitch,
        "roleCosts": {role: 0.0}, "articulations": ["authored-held"]} for index, (role, (pitch, _, _)) in enumerate(notes.items())}
    family = {"role": "lead", "rhythms": [{"value": 4, "weight": 1}], "intervals": [{"value": 0, "weight": 1}],
        "initialDegrees": [{"value": 0, "weight": 1}], "articulations": articulation, "velocities": velocity,
        "minimumEvents": 1, "maximumEvents": 1, "anchors": [{"position": "first", "mode": "hard"}],
        "factors": {"unresolvedAnchor": 1.0, "movement": 1.0, "contour": 0.0, "syncopation": 0.0},
        "metricAccent": [0.0, 0.0, 0.0, 0.0], "metricGridPolicy": "exact", "tessitura": [60, 60], "contour": [0.0, 0.0]}
    era = {"form": {"states": {"return": {"functions": ["return"], "durations": [1], "next": ["return"], "phraseGrammar": "authored"}},
            "startStates": ["return"], "endStates": ["return"], "requiredFunctions": ["return"], "sampling": "uniform-feasible"},
        "metre": {"beatsPerBar": 1, "beatUnit": [1, 4]}, "rhythmTicksPerBeat": 4,
        "pitch": {"scale": [0, 2, 4, 5, 7, 9, 11], "tuning": {"semitonesPerOctave": 12, "referencePitch": 69, "referenceFrequencyHz": 440.0}},
        "arrangement": {"roles": roles, "slots": slots, "instruments": {"authored-instrument": {"maximumPolyphony": 4,
            "minimum": 48, "maximum": 60, "articulations": ["authored-held"]}}, "voiceOrder": ["bass", "inner", "upper", "lead"],
            "separation": [{"lower": "bass", "upper": "inner", "minimum": 4, "maximum": 4},
                {"lower": "inner", "upper": "upper", "minimum": 3, "maximum": 3}, {"lower": "upper", "upper": "lead", "minimum": 5, "maximum": 5}],
            "parallelIntervals": [], "coverageIncludesMelody": True, "density": {"minimum": 4, "maximum": 4}},
        "construction": {"search": {"beamWidth": 4, "temperature": 0.0,
            "formSearch": {"maximumBranches": 64, "maximumCandidates": 16, "maximumFrontierStates": 32,
                "beamWidths": [4, 8], "priorityTemperature": 0.0}},
            "phraseGrammars": {"authored": {"starts": [{"value": "phrase", "weight": 1}], "ends": ["phrase"],
                "states": {"phrase": {"function": "authored-phrase", "durations": [{"value": 4, "weight": 1}], "next": [],
                    "harmonyGrammar": "authored", "material": {"family": "authored", "key": "authored-motif", "mode": "develop-or-introduce",
                        "transformations": [{"weight": 1, "steps": [{"kind": "retain"}]}]}}}}},
            "harmonyGrammars": {"authored": {"starts": [{"value": "tonic", "weight": 1}], "ends": ["tonic"],
                "states": {"tonic": {"pitchClasses": [0, 4, 7], "requiredPitchClasses": [0, 4, 7], "durations": [{"value": 4, "weight": 1}], "next": []}}}},
            "motifFamilies": {"authored": family}},
        "signalChains": {"schema": "asterion.signal-chains/1", "sampleRate": 48000,
            "roles": {role: [{"operation": "gain", "gain": 1.0}] for role in roles}}}
    return {"eras": {"authored": era}, "sourceFingerprints": [],
        "originality": {"kind": "transposition-tempo-relative", "calibration": "authored-mathematical-policy"}}


def native_fixture_budget():
    """Explicit host grant for the existing bounded authored regression assembly.

    Production defaults and explicit smaller negative-test budgets are not
    modified. Construction and subsequent native reads are separately metered.
    """
    return {"work": 1_000_000_000, "read_bytes": 512 << 20,
            "output_bytes": 512 << 20, "memory_bytes": 512 << 20,
            "depth": 128, "branches": 1_000_000}


class PortableKnowledgeTests(unittest.TestCase):
    # Published Ed25519 test-vector material, exclusively for local test files.
    # It is never a user credential or a production authority.
    _seed = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    _public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "The authorized validation environment must provide its actual built native library; missing execution is not a pass.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.namespace = str(uuid.uuid4())
        key = self.root / "test-signing-key"
        key.write_bytes(self._seed)
        self.key = key
        item = WorkItem("authored-native-regression", "K07", "original", None, (), self.namespace,
            "local-test-fixture", ("native-mathematical-regression",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 7)
        self.assembly = Assembly(item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        self.profile_id = self.assembly.identity("asterion.profile")

    def invoke(self, program, inputs, outputs, *, data=None, setup=None, nullable=()):
        # Each independent future call starts from the actual authored source
        # fixture, not a mutable previously published package with a reused
        # "regression" operation. Stable IDs are retained where tests pin them.
        assembly = Assembly(self.assembly.item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        for field in ("identities", "records", "content", "data", "operations", "pending_operations", "owned_models", "native_bindings",
                "chunks", "owned_roots", "exports", "uncertainty", "dependencies"):
            setattr(assembly, field, deepcopy(getattr(self.assembly, field)))
        if setup:
            setup(assembly)
        dependencies = [{"table": kind, "id": identity} for kind, records in assembly.records.items() for identity in records]
        dependencies.append({"table": "objects", "id": self.profile_id})
        assembly.program("regression", program, ordinary_contract("regression", "law", inputs.keys(), outputs, nullable=nullable), dependencies=dependencies)
        path, trust = self.write_fixture(data, assembly=assembly)
        with self.library.open(path, trustedKeys=trust, compute=True, budget=native_fixture_budget()) as session:
            return session.request({"method": "nativeInvoke", "operation": "regression", "inputs": inputs})["result"]

    def write_fixture(self, data=None, *, assembly=None, construction_budget=None, use_default_budget=False,
                      export_contract=None):
        assembly = assembly or self.assembly
        # An empty synthetic machine-facing carrier, not acquired competence.
        fixture_data = {"taxonomy": {"families": {}, "terms": {}, "candidates": {}}, **(data or {})}
        assembly.object("asterion.profile", "asterion:profile", {"content": {}, "data": fixture_data, "operations": assembly.operations})
        native = assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": self.profile_id,
            "contract": ordinary_contract("regression", "profile", [], ["native"]), "policy": {},
            "closureRoots": [{"table": "objects", "id": self.profile_id}]}}
        if export_contract is not None:
            exports["regression"] = {**exports["regression"], "contract": deepcopy(export_contract)}
        path = self.root / ("mathematical-regression-" + str(uuid.uuid4()) + ".asterion")
        trust = {self.namespace: [self._public]}
        request = {"construct": True, "edit": True, "path": str(path), "namespace": self.namespace,
            "profile": "K07", "signingKeyFile": str(self.key), "trustedKeys": trust,
            "records": native["records"], "chunks": native["chunks"], "exports": exports,
            "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []}
        if not use_default_budget:
            request["budget"] = construction_budget if construction_budget is not None else native_fixture_budget()
        self.library.construct(request)
        return path, trust

    def test_signed_construction_explicit_small_grant(self):
        before = set(self.root.glob("*.asterion"))
        budget = native_fixture_budget()
        budget["work"] = 1_000_000
        with self.assertRaisesRegex(Exception, "E_RESOURCE_EXHAUSTED"):
            self.write_fixture(construction_budget=budget)
        self.assertEqual(set(self.root.glob("*.asterion")), before)

    def test_signed_construction_default_grant(self):
        path, trust = self.write_fixture(use_default_budget=True)
        self.assertTrue(path.is_file())
        with self.library.open(path, trustedKeys=trust, budget=native_fixture_budget()) as session:
            self.assertTrue(session.request({"method": "capabilities"})["revision"])

    def test_signed_constructor_preserves_exact_owned_contract_and_rejects_divergence(self):
        contract = ordinary_contract("regression", "identity", ["value"], ["value"])
        self.assembly.program("regression", Program(R(value=I("/value"))), contract)
        path, trust = self.write_fixture()
        with self.library.open(path, trustedKeys=trust, compute=True, budget=native_fixture_budget()) as session:
            result = session.request({"method": "nativeInvoke", "operation": "regression",
                                      "inputs": {"value": 7}})["result"]
            self.assertEqual(result, {"value": 7})
        before = set(self.root.glob("*.asterion"))
        forged = deepcopy(contract)
        forged["inputs"]["value"]["statuses"] = ["known"]
        with self.assertRaisesRegex(Exception, "E_INTEGRITY: export contract differs"):
            self.write_fixture(export_contract=forged)
        self.assertEqual(set(self.root.glob("*.asterion")), before)

    def test_exact_container_is_read_by_three_independent_implementations(self):
        from asterion.owned.package_observation import ReaderGrant, observe_three_readers

        self.assertIn("ASTERION_JAVASCRIPT_RUNTIME", os.environ,
            "The authorized validation host must supply its actual installed JavaScript runtime; a missing reader cannot be skipped.")
        self.assembly.object("wide-native-value", "native:exact-value", {
            "value": (1 << 63) + 1, "text": "Independent native identity", "bytes": {"nativeBytes": [0, 127, 128, 255]}})
        self.assembly.program("regression", Program(R(value=I("/value"))),
            ordinary_contract("regression", "identity", ["value"], ["value"]))
        path, trust = self.write_fixture()
        verification = Path(__file__).resolve().parents[1] / "native" / "verification"
        worker = verification / "independent_worker.mjs"
        reader = verification / "independent_reader.mjs"
        # Freeze the actual selected source immediately before the future
        # observation; the observer verifies these same bytes before and after.
        worker_digest = sha256(worker.read_bytes()).hexdigest()
        reader_digest = sha256(reader.read_bytes()).hexdigest()
        grants = {name: ReaderGrant(memory_bytes=256 << 20, work=100_000_000,
            read_bytes=128 << 20, output_bytes=4 << 20, wall_seconds=30)
            for name in ("native", "python", "javascript")}
        result = observe_three_readers(path, native_library=self.library,
            javascript_binary=os.environ["ASTERION_JAVASCRIPT_RUNTIME"], worker_path=worker,
            worker_digest=worker_digest, reader_digest=reader_digest, grants=grants,
            phase_grants={"product_execution", "independent_evaluation"}, trusted_keys=trust)
        self.assertEqual(result["comparison"]["verdict"], "true", result["comparison"]["failures"])
        self.assertEqual(result["comparison"]["namespace"], self.namespace)
        self.assertEqual({row["report"]["implementation"] for row in result["observations"]}, {
            "asterion.native-rust-reader/1", "asterion.independent-python-reader/1", "asterion.independent-javascript-reader/1"})
        for observed in result["observations"]:
            self.assertTrue(observed["closure"]["complete"])
            self.assertFalse(observed["report"]["mechanismsExecuted"])
            self.assertFalse(observed["report"]["domainCompetenceObserved"])
        self.assertFalse(result["productAccepted"])

    def test_calibrated_native_landmarks_recover_actual_position(self):
        cameras = [[[1, 0, 0, 0], [0, 1, 0, 0], [0, 0, 1, 0]],
                   [[1, 0, 0, -1], [0, 1, 0, 0], [0, 0, 1, 0]]]
        observations = [{"feature": "authored-point", "projection": camera, "pixel": pixel,
            "frame": "calibrated-world", "sigmaPixels": 0.1, "depthSign": 1,
            "visibility": "visible", "evidence": {"revision": f"authored-view-{index}"}}
            for index, (camera, pixel) in enumerate(zip(cameras, ([0.2, 0.4], [0.0, 0.4])))]
        result = self.invoke(compile_character_fit(), {"observations": observations, "iterations": 8,
            "tolerance": 1e-10, "robustThreshold": 2.5}, ["features", "scope", "canonicalMutation", "hiddenFeaturesInferred"])
        for actual, expected in zip(result["features"][0]["position"], (1, 2, 5)):
            self.assertAlmostEqual(actual, expected, places=8)
        self.assertFalse(result["canonicalMutation"])
        self.assertFalse(result["hiddenFeaturesInferred"])

    def test_underobserved_native_feature_remains_unknown(self):
        result = self.invoke(compile_character_fit(), {"observations": [{"feature": "hidden",
            "visibility": "occluded", "evidence": {"revision": "authored-occlusion"}}],
            "iterations": 8, "tolerance": 1e-10, "robustThreshold": 2.5},
            ["features", "scope", "canonicalMutation", "hiddenFeaturesInferred"])
        self.assertEqual(result["features"][0]["state"], "underdetermined")
        self.assertNotIn("position", result["features"][0])

    def test_occluded_landmark_stays_inferred_and_requires_heldout_geometry(self):
        hypotheses = [{"id":"licensed","feature":"hidden","anchors":["a","b","c"],"heldoutFeature":"check",
            "frame":"world","units":"m","evidence":["prior-pin"],"targetLocal":[.25,.25,.5],"heldoutLocal":[1.,1.,0.],
            "minAnchorExtentMetres":.5,"maxAnchorExtentMetres":2.,"minimumRelativeArea":.1,
            "maximumAnchorResidualSigma":2.,"maximumHeldoutErrorMetres":.01,"priorUncertaintyMetres":.05}]
        cameras = [[[1,0,0,0],[0,1,0,0],[0,0,1,0]],[[1,0,0,-1],[0,1,0,0],[0,0,1,0]]]
        def observe(check):
            points = {"a":(0,0,4),"b":(1,0,4),"c":(0,1,4),"check":check}
            return [{"feature":name,"visibility":"visible","frame":"world","worldUnits":"m",
                "sigmaPixels":.01,"depthSign":1,"projection":camera,"evidence":{"revision":f"view-{k}"},
                "pixel":[(x-k)/z,y/z]} for name,(x,y,z) in points.items() for k,camera in enumerate(cameras)]+[
                {"feature":"hidden","visibility":"occluded","evidence":{"revision":"occlusion-pin"}}]
        def fit(check):
            result=self.invoke(compile_character_fit(hypotheses),{"observations":observe(check),"iterations":8,
                "tolerance":1e-10,"robustThreshold":2.5},["features","scope","canonicalMutation","hiddenFeaturesInferred"])
            self.assertFalse(result["canonicalMutation"])
            return next(row for row in result["features"] if row["feature"]=="hidden")
        inferred=fit((1,1,4))
        self.assertEqual(inferred["state"],"inferred-occluded")
        self.assertNotIn("position",inferred)
        result=inferred["completionCandidates"][0]
        self.assertEqual(result["epistemic"],"inferred-not-observed")
        for actual,desired in zip(result["position"],(.25,.25,4.5)):
            self.assertAlmostEqual(actual,desired,places=7)
        self.assertEqual(fit((1.2,1,4))["state"],"underdetermined")

    def test_independent_character_plate_recovers_editable_cubic_and_rejects_bad_holdout(self):
        from asterion.knowledge_character_plate_fit import compile_plate_fit
        policy={"evidence":["fit","check"],"maximumRegions":2,"maximumSegments":4,"maximumSamples":8,
            "minimumNormalDeterminant":1e-10,"maximumHoldoutError":1e-8}
        def sample(t,partition):
            return {"parameter":t,"point":[3*t,3*t*(1-t)],"sigma":.1,"visibility":"visible",
                "partition":partition,"evidence":partition,"frame":"study"}
        segment={"start":[0.,0.],"end":[3.,0.],"startEvidence":"fit","endEvidence":"fit",
            "samples":[sample(.25,"fit"),sample(.75,"fit"),sample(.5,"check")]}
        request={"width":4,"height":3,"frame":"study","units":"px","palette":["black"],"legend":["profile"],
            "regions":[{"id":"outline","role":"profile","fill":None,"closed":False,"segments":[segment]}]}
        def invoke():
            return self.invoke(compile_plate_fit(policy),{"request":request},["representation","diagnostics","canonicalMutation"])
        result=invoke()
        self.assertFalse(result["canonicalMutation"])
        curve=result["representation"]["paths"][0]["commands"][1]
        for field,needed in [("control1",[1.,1.]),("control2",[2.,1.])]:
            for actual,desired in zip(curve[field],needed):
                self.assertAlmostEqual(actual,desired,places=7)
        from asterion.knowledge_character_plate_fit import plate_assembly_functions
        draft=[{"id":"plate-1","payload":{}},{"id":"unrelated","payload":{"kept":True}}]
        build={"objects":draft,"content":{"character.details":["plate-1"]},"roots":["fit","check"],
               "data":{"character":{"nativePlateRequests":[{"object":"plate-1","request":request}],
                                    "nativePlateAcquisition":policy}}}
        work=Program(R(objects=Call("plate.materialize",I("/objects"),I("/content"),I("/data"),I("/roots"),C([]))),
                     plate_assembly_functions())
        fitted=self.invoke(work,build,["objects"])["objects"]
        self.assertEqual(fitted[0]["id"],"plate-1")
        self.assertEqual(fitted[0]["payload"]["paths"],result["representation"]["paths"])
        self.assertEqual(fitted[1],draft[1])
        draft[0]["payload"]["resource"]="existing-plate"
        with self.assertRaisesRegex(Exception,"initial-plate-fit-cannot-overwrite-independent-content"):
            self.invoke(work,build,["objects"])
        segment["samples"][-1]["point"][1]+=.2
        bad=invoke()
        self.assertIsNone(bad["representation"])
        self.assertEqual(bad["diagnostics"][0]["checks"][0]["state"],"heldout-disagreement")

    def test_owned_skinning_preserves_bind_geometry_and_updates_surface_and_anchor(self):
        mesh_id = self.assembly.identity("body")
        bind = {"vertices": [[0, 0, 0], [1, 0, 0], [0, 1, 0]], "faces": [[0, 1, 2]],
            "vertexFaces": [[0], [0], [0]], "frame": "body-local", "units": "m",
            "skinWeights": [[{"joint": "root", "weight": 1.0}] for _ in range(3)]}
        articulation = {"barycentricSumTolerance": 1e-12, "rules": {"authored-bone": {
            "encoding": "native-buffer", "kind": "vertex-distance", "representation": mesh_id,
            "authority": self.namespace, "scope": "authored-mathematical-envelope", "evidence": ["authored-length-law"],
            "left": {"kind": "mesh-vertex", "vertex": 0}, "right": {"kind": "mesh-vertex", "vertex": 1},
            "minimum": 1.0, "maximum": 1.0, "frame": "body-local", "units": "m"}}}
        correspondence = {"feature": "authored-anchor", "representation": mesh_id,
            "locator": {"kind": "triangle-barycentric", "triangle": 0, "barycentric": [0.5, 0.25, 0.25]}}
        result = self.invoke(compile_character_deform(self.profile_id, articulation), {"mesh": mesh_id, "frame": "body-local",
            "transforms": {"root": [[1.0, 0.0, 0.0, 2.0], [0.0, 1.0, 0.0, 3.0], [0.0, 0.0, 1.0, 4.0], [0.0, 0.0, 0.0, 1.0]]}},
            ["mesh", "native", "anchors", "scope", "receiverModified"],
            data={"character": {"correspondences": [correspondence], "articulation": articulation}},
            setup=lambda assembly: assembly.object("body", "native:mesh", bind))
        self.assertEqual(bind["vertices"][0], [0, 0, 0])
        self.assertEqual(result["native"]["vertices"][0], [2, 3, 4])
        self.assertEqual(result["native"]["normals"], [[0, 0, 1]] * 3)
        self.assertEqual(result["anchors"][0]["position"], [2.25, 3.25, 4])
        self.assertFalse(result["receiverModified"])
        self.assertTrue(result["native"]["intrinsicVerification"]["valid"])
        self.assertFalse(result["native"]["intrinsicVerification"]["empiricalIdentityAccepted"])

    def test_native_shape_reconciliation_rebuilds_correctives_and_rejects_an_unrelated_mesh(self):
        mesh_id, base_id = self.assembly.identity("body"), self.assembly.identity("body-reference")
        bind = {"vertices": [[0, 0, 0], [1, 0, 0], [0, 1, 0]], "faces": [[0, 1, 2]],
            "frame": "body-local", "units": "m", "vertexFaces": [[0], [0], [0]], "material": "authored-material"}
        articulation = {"barycentricSumTolerance": 1e-12, "rules": {"authored-orientation": {
            "encoding": "native-buffer", "kind": "triangle-orientation", "representation": mesh_id,
            "authority": self.namespace, "scope": "authored-shape-envelope", "evidence": ["authored-orientation-law"],
            "triangles": [0], "minimumAreaRatio": 0.1, "minimumNormalCosine": 0.9}}}
        shape = {"models": {"authored": {"representation": mesh_id, "baseObject": base_id,
            "frame": "body-local", "units": "m", "evidence": ["authored-corrective-law"],
            "normalPolicy": "derived-area-weighted-native-surface", "verificationTolerance": 1e-12,
            "controls": {"bend": {"path": "/shapeControl", "reference": 0.0, "minimum": -1.0, "maximum": 1.0, "units": "1"}},
            "modes": {"quadratic": {"powers": {"bend": 2}, "deltas": [[0, 0, 0], [0, 0, 0], [0, 1, 0]],
                "evidence": ["authored-quadratic-law"]}}}}}
        self.assembly.object("body", "native:mesh", deepcopy(bind))
        self.assembly.object("body-reference", "native:mesh", deepcopy(bind))
        self.assembly.program("shape-rebuild", compile_shape_reconstruction(self.namespace, shape, articulation),
            ordinary_contract("regression", "shape-rebuild", ["before", "candidate", "records", "affected", "allocated", "seed"],
                ["knowledge", "records", "chunks", "witnesses", "uncertainty"]))
        self.assembly.program("shape-verify", compile_shape_verification(self.namespace, shape, articulation),
            ordinary_contract("regression", "shape-verify", ["before", "candidate", "knowledge", "affected", "witnesses"],
                ["complete", "valid", "checks", "scope", "empiricalIdentityAccepted"]))
        before_records = deepcopy(self.assembly.records["objects"])
        old_knowledge = {"shapeControl": 0.0, "nativeShape": shape, "articulation": articulation, "correspondences": []}
        changed_knowledge = {**old_knowledge, "shapeControl": 0.5}
        path, trust = self.write_fixture({"character": old_knowledge})
        with self.library.open(path, trustedKeys=trust, compute=True, budget=native_fixture_budget()) as session:
            proposal = session.request({"method": "nativeInvoke", "operation": "shape-rebuild", "inputs": {
                "before": old_knowledge, "candidate": changed_knowledge, "records": list(before_records.values()),
                "affected": ["/shapeControl"], "allocated": {}, "seed": 7}})["result"]
            rebuilt = proposal["records"]["objects"][mesh_id]["payload"]
            self.assertEqual(rebuilt["vertices"][2], [0, 1.25, 0])
            self.assertEqual(rebuilt["faces"], bind["faces"])
            self.assertEqual(rebuilt["material"], bind["material"])
            candidate_records = {**before_records, **proposal["records"]["objects"]}
            inputs = {"before": {"objects": before_records}, "candidate": {"objects": candidate_records},
                "knowledge": changed_knowledge, "affected": ["/shapeControl"], "witnesses": proposal["witnesses"]}
            checked = session.request({"method": "nativeInvoke", "operation": "shape-verify", "inputs": inputs})["result"]
            self.assertTrue(checked["valid"])
            self.assertFalse(checked["empiricalIdentityAccepted"])
            corrupted = deepcopy(inputs)
            corrupted["candidate"]["objects"][mesh_id]["payload"]["vertices"][2][1] = 1.5
            checked = session.request({"method": "nativeInvoke", "operation": "shape-verify", "inputs": corrupted})["result"]
            self.assertFalse(checked["valid"], "A plausible but unrelated surface cannot pass the declared source equation")

    def _graph_inputs(self, maximum_work):
        def node(value):
            return {"role": "measured-joint", "quantities": {"local/position": {
                "value": value, "uncertainty": 1.0, "units": "m", "frame": "authored-world", "status": "known"}}}
        canonical = {"nodes": {"u": node(0.0), "v": node(1.0)},
            "relations": {"edge": {"type": "supports", "ports": {"from": "v", "to": "u"}}},
            "closedRelationTypes": ["supports"]}
        inputs = {"observed": {"nodes": {"a": node(0.0), "b": node(1.0)},
            "relations": {"observed-edge": {"type": "supports", "ports": {"from": "a", "to": "b"}}}},
            "unmatchedCost": 5.0, "relationMismatchCost": 10.0, "unmatchedRelationCost": 0.0,
            "maximumSearchWork": maximum_work, "maximumFrontierStates": 32}
        return canonical, inputs

    def _graph_result(self, maximum_work):
        graph, inputs = self._graph_inputs(maximum_work)
        return self.invoke(compile_character_graph_match(self.profile_id), inputs,
            ["assignments", "relations", "unaryLowerBound", "bestCost", "costBounds", "exactCost", "searchWork", "unexpandedStates", "state", "identityEstablished",
             "equivalentMappingsEnumerated", "globalOptimumWithinTolerance", "numericTolerance", "completeness", "resourceLimit", "continuation", "source", "receiverModified"],
            data={"character": {"graph": graph}})

    def test_owned_graph_relation_changes_the_unary_best_correspondence(self):
        result = self._graph_result(200)
        self.assertEqual({row["observed"]: row["canonical"] for row in result["assignments"]}, {"a": "v", "b": "u"})
        self.assertEqual(result["bestCost"], 2.0)
        self.assertEqual(result["unaryLowerBound"], 0.0)
        self.assertTrue(result["globalOptimumWithinTolerance"])
        self.assertFalse(result["identityEstablished"])
        self.assertIsNone(result["continuation"])

    def test_owned_graph_bounded_search_preserves_unaccepted_frontier(self):
        result = self._graph_result(1)
        self.assertFalse(result["globalOptimumWithinTolerance"])
        self.assertEqual(result["state"], "bounded-partial-correspondence")
        self.assertGreater(result["unexpandedStates"], 0)
        self.assertEqual(result["continuation"]["coverage"], "requires-authorized-pinned-task-state")

    def test_owned_graph_reports_exact_symmetric_alternatives_without_forcing_anatomical_identity(self):
        node={"role":"unresolved-paired-feature","quantities":{}}
        candidates={"nodes":{"x":node,"y":node},"relations":{},"closedRelationTypes":[]}
        inputs={"observed":{"nodes":{"a":node,"b":node},"relations":{}},
            "unmatchedCost":2.0,"relationMismatchCost":10.0,"unmatchedRelationCost":0.0,
            "maximumSearchWork":200,"maximumFrontierStates":32}
        fields=["assignments","relations","unaryLowerBound","bestCost","costBounds","exactCost","searchWork","unexpandedStates","state",
            "identityEstablished","equivalentMappingsEnumerated","globalOptimumWithinTolerance","numericTolerance","completeness",
            "resourceLimit","continuation","source","receiverModified"]
        def compute(graph):
            return self.invoke(compile_character_graph_match(self.profile_id), inputs, fields,
                data={"character":{"graph":graph}})
        actual=compute(candidates)
        self.assertTrue(actual["globalOptimumWithinTolerance"])
        self.assertEqual(actual["bestCost"],0.0)
        self.assertEqual(actual["source"]["nodeMinimumUniqueness"],"exact-equivalent-node-mappings-found")
        for row in actual["assignments"]:
            self.assertIsNone(row["canonical"])
            self.assertEqual(set(row["alternatives"]),{"x","y"})
            self.assertEqual(row["state"],"ambiguous-minimum-correspondence")
        # Dummy column permutations do not constitute evidence of an
        # alternate observed role or canonical identity.
        absent=compute({"nodes":{"z":{"role":"incompatible","quantities":{}}},"relations":{},"closedRelationTypes":[]})
        self.assertEqual(absent["source"]["nodeMinimumUniqueness"],"unique-under-signed-cost")
        self.assertTrue(all(row["state"]=="unmatched-observation" and not row["alternatives"] for row in absent["assignments"]))

    def test_canonical_occluded_mark_retests_actual_opaque_clothing_without_editing_art(self):
        from asterion.knowledge_character_studies import compile_study_reconstruction,prepare_occluded_model

        def feature(u,side="left"):
            return {"extent":u,"sigma":0.03,"side":side,"orientation":"outward","frame":"signed-shoulder","units":"unit"}
        def shape(name,a,z,fill):
            return {"id":name,"points":[a,[z[0],a[1]],z,[a[0],z[1]]],"closed":True,"fill":fill}
        canvas={"width":160,"height":60,"frame":"measured-plate","units":"px","paths":[
            shape("torso",[90,7],[147,52],"#8899aaff"),shape("cloth",[105,10],[130,44],"#304050ff")]}
        model={"kind":"occluded-native-illustration","representation":"cloth-study","feature":"mark","scope":"heldout-clothed-view",
            "frame":"measured-plate","units":"px","evidence":["signed-garment-occlusion"],"minimumPixelMargin":1.,
            "foreground":{"index":1,"id":"cloth"},"underlying":{"index":0,"id":"torso"},
            "projection":{"kind":"scoped-affine-scalar","sourcePath":"/features/mark/extent",
                "uncertaintyPath":"/features/mark/sigma","sidePath":"/features/mark/side","orientationPath":"/features/mark/orientation",
                "sourceFramePath":"/features/mark/frame","sourceUnitsPath":"/features/mark/units","side":"left","orientation":"outward",
                "sourceFrame":"signed-shoulder","sourceUnits":"unit","scale":[60.,0.],"offset":[100.,22.]}}
        old={"features":{"mark":feature(0.20)}}
        class Admission:
            def charge(self,**amount):
                pass
        prepared=prepare_occluded_model(model,canvas,old,{},{"signed-garment-occlusion"},Admission())
        specification={"models":{"clothed":prepared},"profileObject":"existing-character-profile"}
        old["nativeStudies"]=specification
        current={"features":{"mark":feature(0.32)},"nativeStudies":specification}
        record={"id":"cloth-study","authority":self.namespace,"kind":"object","type":"character:study","payload":canvas}
        def edit(candidate,record):
            return self.invoke(compile_study_reconstruction(self.namespace,specification),
                {"before":old,"candidate":candidate,"records":[record],"affected":["/features/mark/extent"],"allocated":[],"seed":5},
                ["knowledge","records","chunks","witnesses","uncertainty"])["records"]["objects"]["cloth-study"]["payload"]
        output=edit(current,record)
        proof=output["studyOcclusion"]["proof"]
        self.assertAlmostEqual(proof["projectedNativePoint"][0],119.2)
        self.assertEqual(proof["state"],"occluded-under-actual-opaque-study-paint")
        self.assertEqual({key:value for key,value in output.items() if key!="studyOcclusion"},canvas)
        with self.assertRaisesRegex(Exception,"(?i)mirror|side"):
            edit({**current,"features":{"mark":feature(0.32,"right")}},record)
        with self.assertRaisesRegex(Exception,"(?i)behind-independent-garment"):
            edit({**current,"features":{"mark":feature(0.50)}},record)
        translucent=deepcopy(record)
        translucent["payload"]["paths"][1]["fill"]="#3040507f"
        with self.assertRaisesRegex(Exception,"(?i)behind-independent-garment"):
            edit(current,translucent)

    def test_d08_native_marking_chart_keeps_mesh_and_stable_relation_while_moving_real_anchor(self):
        from asterion.knowledge_character_marking import (
            compile_attachment_reconstruction,compile_attachment_verification,prepare_attachment,
        )

        def feature(u,side="left"):
            return {"extent":u,"sigma":0.03,"side":side,"orientation":"outward","frame":"shoulder-chart","units":"unit"}
        mesh={"frame":"world","units":"m","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"faces":[[0,1,2]]}
        edge={"feature":"mark","scope":"observed-original-shoulder","representation":"native-body","frame":"world",
            "evidence":["signed-measured-shoulder"],"locator":{"kind":"triangle-barycentric","triangle":0,"barycentric":[0.75,0.25,0.]}}
        old={"features":{"mark":feature(0.20)},"correspondences":[edge]}
        model={"feature":"mark","scope":edge["scope"],"representation":"native-body","frame":"world","evidence":edge["evidence"],
            "triangle":0,"orderedEdgeCorners":[0,1],"endpointChartCoordinates":[.1,.5],"positiveSideNormal":[0,0,1],
            "minimumOrientedArea":0.5,"maximumChartResidual":1e-10,
            "source":{"coordinatePath":"/features/mark/extent","uncertaintyPath":"/features/mark/sigma",
                "sidePath":"/features/mark/side","orientationPath":"/features/mark/orientation","framePath":"/features/mark/frame",
                "unitsPath":"/features/mark/units","side":"left","orientation":"outward","frame":"shoulder-chart","units":"unit"}}
        prepared=prepare_attachment(model,mesh,old,{},set(edge["evidence"]))
        prepared["relation"]="real-stable-mark"
        specification={"schema":"asterion.character-native-marking-charts/1","models":{"mark-chart":prepared}}
        old["nativeAttachmentCharts"]=specification
        current={**old,"features":{"mark":feature(0.32)}}
        source={"id":"native-body","kind":"Object","type":"character:native-mesh","authority":self.namespace,"payload":mesh}
        relation={"id":"real-stable-mark","kind":"Relation","type":"character:semantic-correspondence","authority":self.namespace,
            "payload":{"locator":edge["locator"],"ports":{"feature":"mark","representation":"native-body"}}}
        def edit(candidate):
            return self.invoke(compile_attachment_reconstruction(self.namespace,specification),
                {"before":old,"candidate":candidate,"records":[source,relation],"affected":["/features/mark/extent"],"allocated":[],"seed":5},
                ["knowledge","records","chunks","witnesses","uncertainty"])
        edited=edit(current)
        new_relation=edited["records"]["relations"]["real-stable-mark"]
        self.assertEqual(edited["records"]["objects"],{})
        self.assertEqual(new_relation["id"],relation["id"])
        self.assertAlmostEqual(new_relation["payload"]["locator"]["barycentric"][1],0.55)
        self.assertAlmostEqual(edited["witnesses"][0]["location"][0],0.55)
        self.assertEqual(edited["knowledge"]["correspondences"][0]["locator"],new_relation["payload"]["locator"])
        before={"objects":[source],"relations":[relation]}
        def verify(new_source,new_relation,knowledge):
            return self.invoke(compile_attachment_verification(self.namespace,specification),
                {"before":before,"candidate":{"objects":[new_source],"relations":[new_relation]},"knowledge":knowledge,
                    "affected":["/features/mark/extent"],"witnesses":edited["witnesses"]},
                ["complete","valid","checks","scope","empiricalIdentityAccepted"])
        self.assertTrue(verify(source,new_relation,edited["knowledge"])["valid"])
        substituted=deepcopy(edited["knowledge"])
        substituted["correspondences"][0]["locator"]["barycentric"]=[0.6,0.4,0.]
        rerouted=deepcopy(new_relation)
        rerouted["payload"]["locator"]=substituted["correspondences"][0]["locator"]
        self.assertFalse(verify(source,rerouted,substituted)["valid"])
        with self.assertRaisesRegex(Exception,"marking-side"):
            edit({**current,"features":{"mark":feature(0.32,"right")}})

    def test_graph_task_rejects_caller_asserted_checkpoint_authority(self):
        graph, request = self._graph_inputs(1)
        mechanism = self.assembly.identity("mechanism/regression")
        with self.assertRaisesRegex(Exception, "(?i)task"):
            self.invoke(compile_character_graph_match(self.profile_id, task_operation=mechanism),
                {"protocol": "asterion.continuation/1", "request": request, "context": {}, "task": {"id": "caller-assertion", "stage": 1},
                 "nativeState": {"authenticated": True}, "continuation": {"authenticated": True, "frontier": []},
                 "streams": {}, "artifacts": {}, "operationSeed": 7},
                ["protocol", "status", "phase", "nativeState", "continuation", "retainedArtifacts"], data={"character": {"graph": graph}})

    def test_motion_phase_is_read_from_actual_revision(self):
        original = {"drivers": {"hair": {"target": "hair-region", "effect": "displacement", "frame": "art", "units": "px",
            "basis": "harmonic", "period": [2, 1], "phase": 0.0, "offset": [0.0], "harmonics": [{"order": 1, "sin": [6.0], "cos": [0.0]}]}}}
        updated = deepcopy(original)
        updated["drivers"]["hair"]["phase"] = 0.25
        result = self.invoke(compile_motion(original, self.profile_id), {"time": 0.0},
            ["time", "drivers", "scope", "receiverModified"], data={"motion": updated})
        self.assertAlmostEqual(result["drivers"][0]["value"][0], 6.0, places=9)
        self.assertAlmostEqual(result["drivers"][0]["derivative"][0], 0.0, places=9)

    def test_motion_numeric_seam_preserves_exact_wide_integer_difference(self):
        functions = {}
        closure_functions(functions)
        result = self.invoke(Program(R(comparison=Call("motion.closure.numeric", I("/left"), I("/right"), C(0.0), C(0.0), C([]))), functions),
            {"left": [[(1 << 63) + 1]], "right": [[1 << 63]]}, ["comparison"])
        self.assertFalse(result["comparison"]["passed"])
        self.assertEqual(result["comparison"]["compared"], 1)
        self.assertEqual(result["comparison"]["differences"][0]["left"], (1 << 63) + 1)
        tolerant = Program(R(comparison=Call("motion.closure.numeric", I("/left"), I("/right"), C(1.0), C(0.0), C([]))), functions)
        for delta, expected in ((1, True), (2, False)):
            with self.subTest(delta=delta):
                observed = self.invoke(tolerant, {"left": [[(1 << 63) + delta]], "right": [[1 << 63]]}, ["comparison"])
                self.assertEqual(observed["comparison"]["passed"], expected)

    def test_motion_seam_inverse_map_transforms_real_values_before_source_comparison(self):
        functions = {}
        closure_functions(functions)
        transform = {"rotation": [[0.0, -1.0], [1.0, 0.0]], "positionFactor": 2.0, "factor": 1.0,
            "sourceOrigin": [1.0, 2.0], "receiverOrigin": [10.0, 20.0]}
        result = self.invoke(Program(R(position=Call("motion.closure.inverse-field", I("/points"), C(transform), C("position")),
            velocity=Call("motion.closure.inverse-field", I("/velocity"), C(transform), C("velocity")),
            force=Call("motion.closure.inverse-field", I("/velocity"), C(transform), C("vector"))), functions),
            {"points": [[10.0, 22.0], [8.0, 20.0]], "velocity": [0.0, 2.0]}, ["position", "velocity", "force"])
        self.assertEqual(result["position"], [[2.0, 2.0], [1.0, 3.0]])
        self.assertEqual(result["velocity"], [1.0, 0.0])
        self.assertEqual(result["force"], [2.0, 0.0])

    def test_optional_null_scope_is_not_sent_as_a_fabricated_native_assertion(self):
        echo = self.assembly.identity("mechanism/scoped-echo")
        def setup(assembly):
            assembly.program("scoped-echo", Program(R(value=I("/value"))), ordinary_contract("regression", "echo", ["value"], ["value"]))
        page = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(self.profile_id), limit=C(1))}
        target = R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), operation=C(echo),
            lease=C(None), lease_epoch=C(None), generation=C(None), binding=C(None))
        body = L([("page", page), ("target", target), ("scope", native_request_scope(V("target")))],
            R(value=G(G({"op": "native.invoke", "request": {"op": "merge", "replace": True, "args": [V("scope"), R(inputs=R(value=I("/value")))]}}, "/result"), "/value"),
                scope=V("scope"), explicitZero=native_request_scope(R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"),
                    operation=C(echo), lease_epoch=C(0), generation=C(0)))))
        result = self.invoke(Program(body), {"value": "actual-bound-operation"}, ["value", "scope", "explicitZero"], setup=setup)
        self.assertEqual(result["value"], "actual-bound-operation")
        self.assertEqual(set(result["scope"]), {"namespace", "revision", "operation"})
        self.assertEqual(result["explicitZero"]["lease_epoch"], 0)
        self.assertEqual(result["explicitZero"]["generation"], 0)

    def test_motion_event_cycle_preserves_multiplicity_and_periodic_phase(self):
        functions = {}
        closure_functions(functions)
        policy = {"keyPaths": ["/role", "/transition"], "phasePath": "/phase", "modulus": 1.0, "absoluteTolerance": 0.03}
        program = Program(R(comparison=Call("motion.closure.events", I("/left"), I("/right"), C(policy))), functions)
        left = [{"role": "actual-layer", "transition": "visible", "phase": 0.99}, {"role": "actual-layer", "transition": "visible", "phase": 0.4}]
        right = [{"role": "actual-layer", "transition": "visible", "phase": 0.4}, {"role": "actual-layer", "transition": "visible", "phase": 0.01}]
        result = self.invoke(program, {"left": left, "right": right}, ["comparison"])
        self.assertTrue(result["comparison"]["passed"])
        self.assertTrue(result["comparison"]["multiplicityPreserved"])
        missing = self.invoke(program, {"left": left, "right": right[:1]}, ["comparison"])
        self.assertFalse(missing["comparison"]["passed"])
        self.assertIsNotNone(missing["comparison"]["matching"]["deficiency"])

    def test_motion_conserved_observable_flow_uses_complete_integrated_ledger(self):
        functions = {}
        closure_functions(functions)
        rule = {"units": "m3", "frame": "art-observation-region", "absoluteTolerance": 0.0,
            "channels": [{"id": "upstream", "kind": "inflow"}, {"id": "downstream", "kind": "outflow"}]}
        def channel(identity, kind, amount):
            return {"id": identity, "kind": kind, "intervals": [{"start": {"numerator": 0, "denominator": 1}, "end": {"numerator": 1, "denominator": 1},
                "quantity": "integrated", "units": "m3", "frame": "art-observation-region", "status": "observed", "amount": [amount]}]}
        observed = {"storedStart": [4.0], "storedEnd": [4.0], "units": "m3", "frame": "art-observation-region",
            "channels": [channel("upstream", "inflow", 2.0), channel("downstream", "outflow", 2.0)]}
        program = Program(R(comparison=Call("motion.closure.conservation", I("/value"), C(rule),
            C({"numerator": 0, "denominator": 1}), C({"numerator": 1, "denominator": 1}))), functions)
        result = self.invoke(program, {"value": observed}, ["comparison"])
        self.assertTrue(result["comparison"]["passed"])
        self.assertFalse(result["comparison"]["materialParticleIdentityRequired"])
        observed["storedEnd"] = [4.125]
        failed = self.invoke(program, {"value": observed}, ["comparison"])
        self.assertFalse(failed["comparison"]["passed"])
        observed["channels"][0]["intervals"][0]["end"] = {"numerator": 1, "denominator": 2}
        with self.assertRaisesRegex(Exception, "full-required-loop"):
            self.invoke(program, {"value": observed}, ["comparison"])

    def test_motion_owned_closure_checks_native_clock_even_if_supplied_values_repeat(self):
        requirements = [{"id": category, "category": category, "operator": "exact", "selector": "/actual", "units": "native",
            "frame": "authored-mathematical-frame", "applicability": C(category == "pose")} for category in sorted(MOTION_CLOSURE_CATEGORIES)]
        motion = {"drivers": {"authored": {"period": [2, 1]}},
            "closure": {"schema": "asterion.motion-closure/1", "evidence": ["authored-mathematical-obligation"], "requirements": requirements}}
        program = compile_motion_cycle_verification(motion, self.profile_id)
        # The wrapper binds the actual immutable fixture revision at execution;
        # no caller string is accepted as its canonical source revision.
        body = program["body"]
        body["bindings"][2]["value"] = {"op": "merge", "replace": True, "args": [I("/observation"),
            R(motions=List(R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=C(self.profile_id))),
                receiver=R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=C(self.profile_id)))]}
        state = {"actual": {"status": "observed", "value": {"retained-native-role": "same"}, "units": "native", "frame": "authored-mathematical-frame"}}
        observation = {"schema": "asterion.motion-cycle-observation/1", "drivers": ["authored"], "periods": None,
            "provenance": [{"kind": "authored-native-mathematics"}],
            "clock": {"start": {"numerator": 0, "denominator": 1}, "end": {"numerator": 4, "denominator": 1}, "units": "s"}, "start": state, "end": deepcopy(state)}
        outputs = ["state", "complete", "localCoherent", "obligations", "phaseClocks", "source", "receiver", "observationDigest", "clock", "inputAuthority", "canonicalAdmission", "empiricalAcceptance"]
        first = self.invoke(program, {"observation": observation}, outputs, data={"motion": motion})
        self.assertTrue(first["localCoherent"])
        self.assertFalse(first["canonicalAdmission"])
        observation["clock"]["end"] = {"numerator": 3, "denominator": 1}
        partial = self.invoke(program, {"observation": observation}, outputs, data={"motion": motion})
        self.assertFalse(partial["localCoherent"])
        self.assertEqual(partial["phaseClocks"][0]["exactCycleRatio"], {"numerator": 3, "denominator": 2})
        observation["clock"]["end"] = {"numerator": 4, "denominator": 1}
        observation["end"]["actual"]["status"] = "unknown"
        unknown = self.invoke(program, {"observation": observation}, outputs, data={"motion": motion})
        self.assertFalse(unknown["complete"])
        self.assertEqual(unknown["state"], "unresolved-native-cycle-obligations")

    def test_motion_supplied_receiver_digest_binds_actual_state_and_not_canonical_authority(self):
        functions = {}
        receiver_state_functions(functions)
        state = {"schema": "asterion.motion-receiver-state/1", "native": {"points": [[0.0, 0.0]]},
            "provenance": [{"kind": "authored-mathematical-state", "namespace": self.namespace}],
            "qBinding": {"coordinates": [0.0, 0.0], "velocity": [0.0, 0.0],
                "coordinateUnits": ["m", "m"], "velocityUnits": ["m/s", "m/s"], "forceUnits": ["N", "N"], "frame": "world"}}
        body = L([("state", Call("motion.receiver.state", I("/state"))),
            ("identity", Call("motion.receiver.identity", V("state")))],
            R(identity=V("identity"), frames=Call("motion.receiver.frames", G(V("state"), "/qBinding/frame"), C(2))))
        first = self.invoke(Program(body, functions), {"state": state}, ["identity", "frames"])
        self.assertEqual(first["identity"]["kind"], "supplied-native-state")
        self.assertNotIn("namespace", first["identity"])
        self.assertNotIn("revision", first["identity"])
        self.assertEqual(first["frames"], ["world", "world"])
        changed = deepcopy(state)
        changed["qBinding"]["coordinates"][1] = 0.125
        second = self.invoke(Program(body, functions), {"state": changed}, ["identity", "frames"])
        self.assertNotEqual(first["identity"]["digest"], second["identity"]["digest"])
        source = {"namespace": self.namespace, "revision": "mathematical-source-pin", "object": self.profile_id}
        correspondence = {"schema": "asterion.motion-correspondence/1", "source": source,
            "receiver": first["identity"], "bindings": {}, "provenance": [{"kind": "authored-mathematical-map"}]}
        checking = Program(L([("state", Call("motion.receiver.state", I("/state")))],
            R(value=Call("motion.receiver.correspondence", I("/correspondence"), C(source), Call("motion.receiver.identity", V("state"))))), functions)
        with self.assertRaisesRegex(Exception, "(?i)receiver-digest"):
            self.invoke(checking, {"state": changed, "correspondence": correspondence}, ["value"])
        malformed = deepcopy(state)
        malformed["qBinding"]["forceUnits"] = ["N"]
        with self.assertRaisesRegex(Exception, "(?i)unit-vector"):
            self.invoke(Program(body, functions), {"state": malformed}, ["identity", "frames"])

    def test_motion_actual_owned_retarget_accepts_state_without_fabricated_receiver_object(self):
        prototype = self.assembly.object("regression-motion-prototype", "native:illustration", {
            "role": "source-region", "frame": "world", "units": "m", "points": [[0.0, 0.0], [1.0, 0.0]],
            "localFrame": {"basis": [[1.0, 0.0], [0.0, 1.0]], "layout": "columns"}})
        motion = {"drivers": {"force": {"target": "source-region", "effect": "force", "frame": "world", "units": "N",
            "basis": "harmonic", "period": [2, 1], "phase": 0.0, "offset": [1.0, 0.0], "harmonics": [],
            "retarget": {"required": True, "valueKind": "offset", "scaleBehavior": "invariant", "dimension": 2, "admittedScale": [1.0, 3.0]}}},
            "retargeting": {"schema": "asterion.motion-retargeting/1", "evidence": ["authored-mathematical-source"],
                "basisTolerance": 1e-12, "weightSumTolerance": 1e-12, "fidelityTolerance": 1e-12,
                "methods": ["basis"], "applicability": C(True), "prototypes": {"force": prototype}}}
        state = {"schema": "asterion.motion-receiver-state/1", "native": {"role": "receiver-region", "frame": "world", "units": "m",
            "points": [[0.0, 0.0], [0.0, 2.0]], "localFrame": {"basis": [[0.0, 1.0], [-1.0, 0.0]], "layout": "columns"}, "channelCapacity": 2},
            "provenance": [{"kind": "authored-mathematical-state", "namespace": self.namespace}],
            "qBinding": {"coordinates": [0.0, 0.0], "velocity": [0.0, 0.0], "coordinateUnits": ["m", "m"],
                "velocityUnits": ["m/s", "m/s"], "forceUnits": ["N", "N"], "frame": "world"}}
        binding = {"method": "basis", "sourceRole": "source-region", "receiverRole": "receiver-region", "sourceRecord": "", "receiverRecord": "",
            "sourceOrigin": {"kind": "point", "index": 0}, "receiverOrigin": {"kind": "point", "index": 0},
            "sourceLengthAnchors": [{"kind": "point", "index": 0}, {"kind": "point", "index": 1}],
            "receiverLengthAnchors": [{"kind": "point", "index": 0}, {"kind": "point", "index": 1}],
            "sourceUnits": "N", "receiverUnits": "N", "quantityUnitScale": 1.0, "positionUnitScale": 1.0,
            "receiverChannels": [0, 1], "evidence": ["authored-mathematical-correspondence"]}
        outputs = ["state", "mapped", "missing", "missingDependencies", "source", "receiver", "correspondence", "receiverModified", "sourceAuthorityUnchanged", "empiricalMorphologyAcceptance"]
        def setup(assembly):
            assembly.program("motion.retarget", compile_motion_retarget(motion, self.profile_id), ordinary_contract("motion", "retarget",
                ["receiver", "correspondence", "receiverState", "correspondenceState", "drivers"], outputs,
                nullable=["receiver", "correspondence", "receiverState", "correspondenceState", "drivers"]), dependencies=[prototype, self.profile_id])
        query = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(self.profile_id), limit=C(1))}
        program = Program(L([("page", query), ("pin", R(namespace=G(V("page"), "/namespace"), revision=G(V("page"), "/revision"), object=C(self.profile_id))),
            ("receiver", R(kind=C("supplied-native-state"), digest={"op": "digest", "domain": "motion-receiver-state/v1", "value": I("/receiverState")})),
            ("correspondence", R(schema=C("asterion.motion-correspondence/1"), source=V("pin"), receiver=V("receiver"),
                bindings=C({"force": binding}), provenance=C([{"kind": "authored-mathematical-correspondence"}])))], C(None)))
        program["body"]["body"] = G({"op": "native.invoke", "request": R(operation=C(self.assembly.identity("mechanism/motion.retarget")), revision=C("self"),
            inputs=R(receiver=C(None), correspondence=C(None), receiverState=I("/receiverState"), correspondenceState=V("correspondence"), drivers=C(None)))}, "/result")
        result = self.invoke(program, {"receiverState": state}, outputs, data={"motion": motion}, setup=setup)
        self.assertEqual(result["state"], "native-retarget-candidate")
        self.assertEqual(result["mapped"][0]["driver"]["offset"], [0.0, 1.0])
        self.assertEqual(result["mapped"][0]["driver"]["receiverBinding"]["coordinateUnits"], ["m", "m"])
        self.assertFalse(result["mapped"][0]["driver"]["receiverBinding"]["canonicalAuthority"])
        self.assertEqual(result["receiver"]["kind"], "supplied-native-state")
        self.assertNotIn("namespace", result["receiver"])
        self.assertFalse(result["receiverModified"])
        incompatible = deepcopy(state)
        incompatible["qBinding"]["forceUnits"] = ["N", "Pa"]
        rejected = self.invoke(program, {"receiverState": incompatible}, outputs, data={"motion": motion}, setup=setup)
        self.assertEqual(rejected["state"], "out-of-domain")
        self.assertIn("channel-incidence", str(rejected["mapped"][0]["counterexample"]))
        self.assertFalse(rejected["mapped"][0]["receiverModified"])

    def test_motion_retarget_uses_actual_rotated_basis_and_preserves_nonlength_quantity(self):
        functions = {}
        retarget_functions(functions, {"basisTolerance": 1e-12, "weightSumTolerance": 1e-12, "fidelityTolerance": 1e-12})
        body = L([("source", Call("motion.retarget.basis", I("/source"), C(2), C(1e-12))),
            ("receiver", Call("motion.retarget.basis", I("/receiver"), C(2), C(1e-12))),
            ("rotation", Call("motion.retarget.rotation", V("source"), V("receiver"), C(2)))],
            R(displacement=Call("motion.retarget.linear", C([1.0, 0.0]), R(rotation=V("rotation"), factor=C(2.0))),
                force=Call("motion.retarget.linear", C([1.0, 0.0]), R(rotation=V("rotation"), factor=C(1.0))),
                point=Call("motion.retarget.point", C([2.0, 0.0]), R(rotation=V("rotation"), factor=C(1.0), positionFactor=C(2.0),
                    sourceOrigin=C([1.0, 0.0]), receiverOrigin=C([10.0, 20.0])))))
        result = self.invoke(Program(body, functions), {"source": {"localFrame": {"basis": [[1, 0], [0, 1]], "layout": "columns"}},
            "receiver": {"localFrame": {"basis": [[0, 1], [-1, 0]], "layout": "columns"}}}, ["displacement", "force", "point"])
        self.assertEqual(result["displacement"], [0.0, 2.0])
        self.assertEqual(result["force"], [0.0, 1.0])
        self.assertEqual(result["point"], [10.0, 22.0])

    def test_motion_uv_field_transfer_uses_actual_chart_incidence_without_replacing_native_geometry(self):
        functions = {}
        retarget_functions(functions, {"basisTolerance": 1e-12, "weightSumTolerance": 1e-12, "fidelityTolerance": 1e-12, "uvTolerance": 1e-12})
        transform = {"rotation": [[0, -1], [1, 0]], "factor": 2.0, "positionFactor": 2.0, "sourceCount": 3,
            "sourceOrigin": [0, 0], "receiverOrigin": [2, 3]}
        body = L([("row", Call("motion.retarget.transfer-row", I("/row"), I("/binding"), I("/source"), I("/receiver"), C(transform), C(2)))],
            R(transfer=V("row"), field=Call("motion.retarget.field", C([0, 0, 2, 0, 0, 2]), C(False),
                C({"valueKind": "regional-offset"}), C(transform), List(V("row")), C(2))))
        source = {"points": [[0, 0], [1, 0], [0, 1]], "faces": [[0, 1, 2]], "uvSets": {"authored": [[0, 0], [1, 0], [0, 1]]}, "units": "px"}
        receiver = {"vertices": [[50, 60]], "uvSets": {"authored": [[0.25, 0.25]]}, "units": "px"}
        result = self.invoke(Program(body, functions), {"row": {"sourceTriangle": 0, "receiverVertex": 0},
            "binding": {"method": "uv", "sourceUVSet": "authored", "receiverUVSet": "authored"}, "source": source, "receiver": receiver}, ["transfer", "field"])
        self.assertEqual(result["transfer"]["weights"], [0.5, 0.25, 0.25])
        self.assertEqual(result["field"], [-1.0, 1.0])
        self.assertEqual(result["transfer"]["fidelity"]["targetPoint"], [50, 60])
        self.assertGreater(result["transfer"]["fidelity"]["residual"], 1.0)
        self.assertLessEqual(result["transfer"]["chart"]["residual"], 1e-12)

    def test_motion_reduced_projection_rejects_lost_required_native_components(self):
        functions = {}
        retarget_functions(functions, {"basisTolerance": 1e-12, "weightSumTolerance": 1e-12, "fidelityTolerance": 1e-12})
        program = Program(R(projection=Call("motion.retarget.project", I("/field"), I("/basis"))), functions)
        basis = {"basis": [[1.0], [0.0]], "weights": [1.0, 1.0], "maximumResidual": 0.0}
        result = self.invoke(program, {"field": [2.0, 0.0], "basis": basis}, ["projection"])["projection"]
        self.assertEqual(result["coordinates"], [2.0]); self.assertEqual(result["originalField"], [2.0, 0.0])
        with self.assertRaisesRegex(Exception, "(?i)fidelity"):
            self.invoke(program, {"field": [2.0, 1.0], "basis": basis}, ["projection"])

    def test_motion_state_dependent_force_retargets_its_actual_coordinate_arguments(self):
        functions = {}
        retarget_functions(functions, {"basisTolerance": 1e-12, "weightSumTolerance": 1e-12, "fidelityTolerance": 1e-12})
        native_law_functions(functions)
        gradient_id = self.assembly.identity("mechanism/authored-force-gradient")
        original = [
            {"op": "add", "args": [{"op": "neg", "args": [{"op": "coordinate", "index": 0}]},
                {"op": "mul", "args": [{"op": "constant", "value": -2.0}, {"op": "velocity", "index": 0}]},
                {"op": "mul", "args": [{"op": "constant", "value": 3.0}, {"op": "field", "index": 0}]}]},
            {"op": "sub", "args": [{"op": "field", "index": 1}, {"op": "coordinate", "index": 1}]}]
        transform = {"rotation": [[0, -1], [1, 0]], "factor": 1.0, "positionFactor": 2.0,
            "sourceOrigin": [1.0, 2.0], "receiverOrigin": [10.0, 20.0]}
        actual_driver = {"channels": [0, 1], "phaseExpressions": [
            {"value": {"op": "constant", "value": value}, "derivative": {"op": "constant", "value": 0.0}}
            for value in (-5.0, 3.0)]}
        body = L([("laws", Call("motion.retarget.laws", C(original), C(transform), C(2), C("point"))),
            ("bound", Map(V("laws"), Call("motion.rebind-law", V("item"), C(actual_driver), C(None))))],
            R(evaluated=Map(V("bound"), G({"op": "native.invoke", "request": R(operation=C(gradient_id), revision=C("self"),
                inputs=R(expression=V("item"), coordinates=C([6.0, 26.0]), velocity=C([-2.0, 4.0]), time=C(0.0)))}, "/result")),
                original=C(original), laws=V("laws")))
        def setup(assembly):
            assembly.program("authored-force-gradient", {"schema": "asterion.mechanics/1", "numericPolicy": "strict-reference-v1",
                "operation": "expression-gradient", "maximumExpressionNodes": 4096, "maximumExpressionDepth": 64},
                ordinary_contract("motion", "authored-gradient", ["expression", "coordinates", "velocity", "time"], ["value", "gradient"]))
        result = self.invoke(Program(body, functions), {}, ["evaluated", "original", "laws"], setup=setup)
        self.assertEqual([row["value"] for row in result["evaluated"]], [-1.0, 1.0])
        self.assertEqual(result["evaluated"][0]["gradient"], [-0.5, 0.0])
        self.assertEqual(result["evaluated"][1]["gradient"], [0.0, -0.5])
        self.assertEqual(result["original"], original)

    def _authored_role_fitting(self, maximum_assignments=8):
        """An explicit incompatible cheapest binding, not artistic knowledge."""
        return {"roleFitting": {
            "sourceRoles": C([{"id": "support", "index": 0}, {"id": "function", "index": 1}]),
            "targetRoles": C([{"id": "left", "index": 0}, {"id": "right", "index": 1}]),
            "compatible": C(True), "cost": At(At(C([[0, 1], [1, 0]]), G(V("sourceRole"), "/index")), G(V("targetRole"), "/index")),
            "jointPredicate": C(True), "scope": "authored-role-regression", "authority": self.namespace,
            "evidence": ["authored-mathematical-constraint"],
            "search": {"maximumAssignments": maximum_assignments, "maximumPartitionNodes": 64, "maximumFrontierStates": 16},
            "continuous": {"variables": {}, "constraints": {"actual-support-side": {
                "kind": "predicate", "condition": {"expression": Q("eq", G(V("state"), "/roleBindings/0/target/id"), C("right"))},
                "obligation": "mandatory", "scope": "authored-role-regression", "authority": self.namespace,
                "units": "boolean", "frame": "native-role-incidence", "scale": 1.0, "weight": 1.0, "tolerance": 0.0}},
                "solver": {"iterations": 2, "lineSearchSteps": 2, "damping": 0.01, "stepTolerance": 0.0},
                "materialize": R(roleBindings=G(V("state"), "/roleBindings"), original=G(V("state"), "/native"))}}}

    def _fit_roles(self, specification):
        return self.invoke(compile_role_fitting(specification), {"state": {}, "native": {"retained": "independent-source"}, "context": {}},
            ["native", "roleBindings", "fit", "state", "source", "canonicalMutation", "artisticAcceptance"])

    def test_methodology_fits_an_alternate_role_assignment_after_a_real_joint_failure(self):
        result = self._fit_roles(self._authored_role_fitting())
        self.assertEqual(result["state"], "native-joint-role-obligations-satisfied")
        self.assertEqual([row["target"]["id"] for row in result["roleBindings"]], ["right", "left"])
        self.assertEqual(result["native"]["original"], {"retained": "independent-source"})
        trace = result["fit"]["search"]
        self.assertEqual(trace["examinedAssignments"], 2)
        self.assertFalse(trace["attempts"][0]["fit"]["verification"]["hardValid"])
        self.assertTrue(trace["attempts"][1]["fit"]["verification"]["hardValid"])
        self.assertEqual(trace["attempts"][0]["assignment"]["columns"], [0, 1])
        self.assertFalse(trace["globalInfeasibilityProved"])
        self.assertFalse(trace["globalOptimalityProved"])
        self.assertFalse(result["canonicalMutation"])

    def test_methodology_assignment_work_limit_retains_the_actual_unaccepted_frontier(self):
        result = self._fit_roles(self._authored_role_fitting(maximum_assignments=1))
        self.assertEqual(result["state"], "unresolved-native-role-construction")
        self.assertIsNone(result["native"])
        trace = result["fit"]["search"]
        self.assertEqual(trace["blocked"], "joint-assignment-work-limit")
        self.assertEqual(trace["examinedAssignments"], 1)
        self.assertEqual(trace["frontier"][0]["assignment"]["columns"], [1, 0])
        self.assertFalse(trace["assignmentEnumerationComplete"])
        self.assertFalse(trace["globalInfeasibilityProved"])

    def test_methodology_incompatible_roles_return_an_actual_hall_witness(self):
        specification = self._authored_role_fitting()
        specification["roleFitting"]["compatible"] = Q("eq", G(V("targetRole"), "/id"), C("left"))
        result = self._fit_roles(specification)
        self.assertEqual(result["state"], "incompatible-native-role-incidence")
        self.assertFalse(result["fit"]["continuousSolvePerformed"])
        witness = result["fit"]["feasibility"]["deficiency"]
        self.assertEqual(set(witness["roles"]), {0, 1})
        self.assertEqual(witness["targets"], [0])
        self.assertGreater(len(witness["roles"]), len(witness["targets"]))

    def test_methodology_rectangular_partition_enumerates_all_bindings_without_claiming_global_infeasibility(self):
        specification = self._authored_role_fitting(maximum_assignments=16)
        fitting = specification["roleFitting"]
        fitting["targetRoles"] = C([{"id": name, "index": index} for index, name in enumerate(("left", "right", "centre"))])
        fitting["cost"] = At(At(C([[0, 1, 2], [1, 0, 2]]), G(V("sourceRole"), "/index")), G(V("targetRole"), "/index"))
        fitting["continuous"]["constraints"] = {}
        fitting["jointPredicate"] = C(False)
        result = self._fit_roles(specification)
        trace = result["fit"]["search"]
        self.assertEqual(trace["examinedAssignments"], 6)
        self.assertEqual(len({tuple(row["assignment"]["columns"]) for row in trace["attempts"]}), 6)
        self.assertTrue(trace["assignmentEnumerationComplete"])
        self.assertFalse(trace["globalInfeasibilityProved"])
        self.assertEqual(trace["frontier"], [])
        self.assertIsNone(trace["expansion"])

    def test_periodic_force_and_contact_keep_distinct_units_in_one_solve(self):
        system = {"rest": [0.0], "mass": [[1.0]], "damping": [[0.4]], "stiffness": [[20.0]],
            "stateUnits": "m", "forceUnits": "N", "frame": "world", "authority": self.namespace, "residualTolerance": 1e-7}
        drivers = [{"target": "panel", "effect": effect, "frame": "world", "units": units, "basis": "harmonic",
            "period": [2, 1], "offset": [0.0], "harmonics": [{"order": 1, "sin": [amplitude], "cos": [0.0]}]}
            for effect, units, amplitude in (("force", "N", 1.0), ("hard-contact", "m", 0.1))]
        program = Program(R(solution=Call("motion.periodic-response", I("/system"), I("/drivers"), I("/frames"), I("/duration"))), motion_program_functions())
        result = self.invoke(program, {"system": system, "drivers": drivers, "frames": 15, "duration": 2.0}, ["solution"])["solution"]
        self.assertEqual(result["state"], "periodic-boundary-solved")
        self.assertEqual(len(result["trajectory"]), 15)
        for index, sample in enumerate(result["trajectory"]):
            self.assertAlmostEqual(sample["value"][0], 0.1 * math.sin(math.tau * index / 15), places=8)
        self.assertGreater(max(abs(row["contactReaction"][0]) for row in result["trajectory"]), 0.01)

    def test_spatial_character_body_keeps_its_rig_and_material_authority_when_cloth_is_added(self):
        from asterion.owned.motion_native import character_scene_supplement_function

        body={"frame":"world","units":"m","space":"rig-bind-world","nativeCharacterSource":{
            "bindingGeometryDigest":"measured-body","rigCatalogDigest":"measured-rig"},"joints":[{"id":"torso"}],
            "materials":[{"id":"original-skin"}],
            "components":[{"id":"body","material":0,"vertices":[[0,0,0],[1,0,0],[0,1,0]],"triangles":[[0,1,2]]}]}
        cloth={"schema":"asterion.e04-native-character-scene-supplement/1","bindingGeometryDigest":"measured-body",
            "frame":"world","units":"m","space":"rig-bind-world","materials":[{"id":"woven"},{"id":"edge"}],
            "components":[{"id":"cloth","material":0,"faceMaterials":[1],"vertices":[[0,0,1],[1,0,1],[0,1,1]],
                "triangles":[[0,1,2]]}]}
        program=Program(R(composed=Call("combine",I("/body"),I("/cloth"))),
            {"combine":character_scene_supplement_function({"components":3,"materials":4,"vertices":10,"faces":6})})
        result=self.invoke(program,{"body":body,"cloth":cloth},["composed"])["composed"]
        self.assertEqual(result["joints"],body["joints"])
        self.assertEqual(result["components"][0],body["components"][0])
        self.assertEqual(result["materials"][0],body["materials"][0])
        self.assertEqual(result["components"][1]["material"],1)
        self.assertEqual(result["components"][1]["faceMaterials"],[2])
        self.assertEqual(result["nativeCharacterSupplement"]["independentAdditionalComponentIds"],["cloth"])
        self.assertFalse(result["nativeCharacterSupplement"]["canonicalMutation"])
        self.assertEqual(self.invoke(program,{"body":body,"cloth":None},["composed"],nullable=("cloth",))["composed"],body)
        accessory=deepcopy(cloth)
        accessory["components"][0]["id"]="equipment"
        accessory["materials"][0]["id"]="equipment-shell"
        accessory["materials"][1]["id"]="equipment-edge"
        bigger=Program(R(composed=Call("combine",Call("combine",I("/body"),I("/cloth")),I("/equipment"))),
            {"combine":character_scene_supplement_function({"components":3,"materials":5,"vertices":10,"faces":6})})
        assembled=self.invoke(bigger,{"body":body,"cloth":cloth,"equipment":accessory},["composed"])["composed"]
        self.assertEqual([x["independentAdditionalComponentIds"] for x in assembled["nativeCharacterSupplements"]],
            [["cloth"],["equipment"]])
        self.assertEqual([x["material"] for x in assembled["components"]],[0,1,3])
        self.assertEqual(assembled["components"][2]["faceMaterials"],[4])
        self.assertEqual(assembled["joints"],body["joints"])
        for key,value in (("bindingGeometryDigest","unrelated-body"),("joints",[{"id":"false-root"}])):
            substituted=deepcopy(cloth)
            substituted[key]=value
            with self.assertRaisesRegex(Exception,"native-character-supplement"):
                self.invoke(program,{"body":body,"cloth":substituted},["composed"])
        duplicate=deepcopy(cloth)
        duplicate["components"][0]["id"]="body"
        with self.assertRaisesRegex(Exception,"unique-native-character-supplement"):
            self.invoke(program,{"body":body,"cloth":duplicate},["composed"])

    def test_independent_element_bind_palette_remaps_by_measured_joint_and_preserves_weights(self):
        from asterion.owned.motion_native import retained_character_element_functions

        joints=[{"id":"torso","parent":None},{"id":"wrist","parent":0},{"id":"chest","parent":0}]
        identity=[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]
        body={"joints":joints,"inverse_bind_matrices":[identity]*3,"matrixConvention":"row-major"}
        item={"joints":[joints[0],joints[2]],"inverse_bind_matrices":[identity]*2,"matrixConvention":"row-major",
            "space":"rig-bind-world","vertices":[[0,0,0],[1,0,0],[0,1,0]],"joint_indices":[[0,1],[1],[1]],
            "weights":[[0.2,0.8],[1.0],[1.0]]}
        functions=retained_character_element_functions()
        program=Program(R(skin=Call("motion.rebind-retained-element-skin",I("/body"),I("/element"))),
            {"motion.rebind-retained-element-skin":functions["motion.rebind-retained-element-skin"]})
        result=self.invoke(program,{"body":body,"element":item},["skin"])["skin"]
        self.assertEqual(result["joint_indices"],[[0,2],[2],[2]])
        self.assertEqual(result["weights"],item["weights"])
        altered=deepcopy(item)
        altered["inverse_bind_matrices"][1][0][3]=.1
        with self.assertRaisesRegex(Exception,"exact-shared-original-joint"):
            self.invoke(program,{"body":body,"element":altered},["skin"])

    def test_d05_reduced_motion_response_keeps_the_root_and_advances_the_relative_fabric_field(self):
        functions=motion_program_functions()
        period_functions(functions)
        program=Program(R(
            schedule=Call("motion.schedule",I("/drivers"),C([4,1]),C(6),C(None)),
            response=Call("motion.periodic-response",I("/system"),I("/drivers"),C(24),C(6.))),functions)
        def proven_field(key,channel,period,amplitude,role,unit):
            return {"id":key,"source":{"namespace":key,"revision":"owner-immutable-test-source"},"target":"torso-and-cloth",
                "channels":[channel],"effect":role,"units":unit,"frame":"registered-world","period":[period,1],"basis":"harmonic",
                "offset":[0.],"harmonics":[{"order":1,"sin":[amplitude],"cos":[0.]}]}
        breathing=proven_field("breathing",0,2,.008,"hard-contact","m")
        wind=proven_field("wind",1,3,.24,"force","N")
        # The inventoried D05 reduced model deliberately has zero
        # inertia on the relative mode: 2*x' + 4*x = .24*sin(w*t).
        system={"rest":[0.,0.],"mass":[[0.,0.],[0.,0.]],"damping":[[0.,0.],[0.,2.]],
            "stiffness":[[0.,0.],[0.,4.]],"stateUnits":"m","forceUnits":"N",
            "frame":"registered-world","authority":self.namespace,"residualTolerance":1e-8}
        request={"drivers":[breathing,wind],"system":system}
        result=self.invoke(program,request,["schedule","response"])
        schedule=result["schedule"]
        self.assertEqual(schedule["period"],[6,1])
        self.assertEqual([row["periodSelection"]["cycles"] for row in schedule["drivers"]],[3,2])
        self.assertEqual(result["response"]["state"],"periodic-boundary-solved")
        trajectory=result["response"]["trajectory"]
        self.assertEqual(len(trajectory),24)
        omega=math.tau/3
        gain=.12/(4+omega**2)
        for index,row in enumerate(trajectory):
            time=index/4
            expected_root=.008*math.sin(math.pi*time)
            expected_extension=gain*(2*math.sin(omega*time)-omega*math.cos(omega*time))
            expected_derivative=gain*omega*(2*math.cos(omega*time)+omega*math.sin(omega*time))
            a,z=row["value"]
            self.assertAlmostEqual(a,expected_root,places=8)
            self.assertAlmostEqual(z,expected_extension,places=8)
            self.assertAlmostEqual(a+z,expected_root+expected_extension,places=8)
            self.assertAlmostEqual(row["derivative"][1],expected_derivative,places=8)
        conflicting=proven_field("third-file",0,2,.031,"hard-contact","m")
        request["drivers"].append(conflicting)
        with self.assertRaisesRegex(Exception,"contradictory-periodic-native-contact"):
            self.invoke(program,request,["schedule","response"])

    def test_spatial_event_alternate_face_arrays_are_evaluated_not_emitted_as_syntax(self):
        from asterion.owned.construction_native import all_
        from asterion.owned.resolver_native import const, get, get_or, var

        parts=get_or(I(""),"/components",get(I(""),"/parts",[]))
        faces=Map(parts,get_or(var("item"),"/triangles",get(var("item"),"/faces",[])))
        positive=all_(I("/eventVerifications"),"observed",Q("eq",var("observed"),const(True)))
        program=Program(R(faces=faces,allEventsVerified=positive))
        result=self.invoke(program,{"parts":[{"faces":[[0,1,2]]}],"eventVerifications":[True,False]},
            ["faces","allEventsVerified"])
        self.assertEqual(result,{"faces":[[[0,1,2]]],"allEventsVerified":False})
        result=self.invoke(program,{"components":[{"triangles":[[0,2,1]]}],"parts":[{"faces":[[0,1,2]]}],
            "eventVerifications":[True]},["faces","allEventsVerified"])
        self.assertEqual(result,{"faces":[[[0,2,1]]],"allEventsVerified":True})

    def test_metric_character_rig_binding_digest_tracks_geometry_not_unrelated_appearance(self):
        from asterion.knowledge_character_metric_surface import metric_rig_geometry_digest

        program=Program(R(rig=metric_rig_geometry_digest(I("/scope"),I("/surface"))),{})
        scope={"frame":"registered-metric-frame","component":"character-body"}
        surface={"units":"m","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],
            "triangles":[[0,1,2]],"appearance":None,"rig":None}
        def current(candidate):
            return self.invoke(program,{"scope":scope,"surface":candidate},["rig"])["rig"]
        original=current(surface)
        assert len(original)==64
        self.assertEqual(current({**surface,"appearance":{"color":[1.,0.5,0.]}}),original)
        self.assertNotEqual(current({**surface,"vertices":[[0.,0.,0.],[1.1,0.,0.],[0.,1.,0.]]}),original)

    def test_exact_native_harmonic_response_does_not_alias_high_order_load_to_frame_clock(self):
        from asterion.knowledge_motion_harmonic_response import harmonic_response_functions

        functions=motion_program_functions()
        functions.update(harmonic_response_functions())
        program=Program(R(response=Call("harmonic.response",I("/system"),I("/drivers"),I("/frames"),I("/period"))),functions)
        system={"rest":[0.],"mass":[[1.]],"damping":[[.4]],"stiffness":[[20.]],
            "frame":"registered-world","forceUnits":"N","stateUnits":"m","residualTolerance":1e-8}
        source={"id":"measured-actuator","source":{"revision":"test-pinned-original"},
            "frame":"registered-world","effect":"force","units":"N","period":[2,1],"channels":[0],
            "basis":"harmonic","offset":[0.],"harmonics":[{"order":9,"cos":[1.],"sin":[0.]}]}
        request={"system":system,"drivers":[source],"frames":5,"period":[2,1]}
        response=self.invoke(program,request,["response"])["response"]
        self.assertEqual(response["exactModeOrders"],[0,9])
        self.assertEqual(response["state"],"periodic-boundary-solved")
        self.assertLess(response["dynamicResidual"],1e-8)
        self.assertEqual(response["continuousAppearanceVerification"],"required")
        omega=9*math.pi
        stiffness=20-omega**2
        denominator=stiffness**2+(.4*omega)**2
        a=stiffness/denominator
        b=.4*omega/denominator
        for i,row in enumerate(response["trajectory"]):
            phase=omega*(2*i/5)
            expected=a*math.cos(phase)+b*math.sin(phase)
            derivative=omega*(-a*math.sin(phase)+b*math.cos(phase))
            self.assertAlmostEqual(row["value"][0],expected,places=10)
            self.assertAlmostEqual(row["derivative"][0],derivative,places=10)
            self.assertAlmostEqual(row["acceleration"][0],-omega**2*expected,places=9)
            self.assertEqual(row["contactReaction"],[0.])
        hard={**source,"id":"hard-a","effect":"hard-contact","units":"m"}
        conflict={**hard,"id":"hard-b","harmonics":[{"order":9,"cos":[-1.],"sin":[0.]}]}
        with self.assertRaisesRegex(Exception,"contradictory-exact-native-harmonic-contact-coefficients"):
            self.invoke(program,{**request,"drivers":[source,hard,conflict]},["response"])

    def test_motion_period_intervals_choose_an_exact_compatible_cycle_without_changing_canon(self):
        functions = motion_program_functions(); period_functions(functions)
        program = Program(R(schedule=Call("motion.schedule", I("/drivers"), I("/rate"), I("/maximum"), I("/policy"))), functions)
        drivers = [{"id": "fixed", "period": [2, 1]}, {"id": "variable", "period": [4, 1], "periodInterval": [[3, 1], [5, 1]]}]
        result = self.invoke(program, {"drivers": drivers, "rate": [30, 1], "maximum": 10,
            "policy": {"maximumCycles": 8, "maximumCandidates": 64}}, ["schedule"])["schedule"]
        self.assertTrue(result["found"])
        self.assertEqual(result["period"], [4, 1]); self.assertEqual(result["frames"], 120)
        self.assertEqual([driver["periodSelection"]["cycles"] for driver in result["drivers"]], [2, 1])
        self.assertEqual(result["originalDrivers"], drivers)
        self.assertTrue(result["sourceAuthorityUnchanged"])
        self.assertFalse(result["empiricalSeamAccepted"])

    def test_motion_period_work_exhaustion_remains_incomplete_instead_of_incompatible(self):
        functions = motion_program_functions(); period_functions(functions)
        program = Program(R(unfinished=Call("motion.schedule", I("/drivers"), I("/rate"), I("/maximum"), C({"maximumCycles": 8, "maximumCandidates": 7})),
            found=Call("motion.schedule", I("/drivers"), I("/rate"), I("/maximum"), C({"maximumCycles": 8, "maximumCandidates": 8}))), functions)
        request = {"drivers": [{"id": "native-field", "period": [1, 1], "periodInterval": [[4, 5], [6, 5]]}],
            "rate": [10, 1], "maximum": 2}
        result = self.invoke(program, request, ["unfinished", "found"])
        unfinished = result["unfinished"]
        self.assertFalse(unfinished["found"]); self.assertFalse(unfinished["searchComplete"])
        self.assertEqual(unfinished["reason"], "period-search-work-limit")
        found = result["found"]
        self.assertTrue(found["found"]); self.assertTrue(found["searchComplete"])
        self.assertEqual(found["period"], [4, 5]); self.assertEqual(found["frames"], 8)
        self.assertEqual(found["drivers"][0]["periodSelection"]["originalPeriod"], [1, 1])

    def test_motion_continuous_cubic_law_preserves_value_and_velocity_across_wraps(self):
        mechanism = self.assembly.identity("mechanism/continuous-law-calculus")
        def setup(assembly):
            assembly.program("continuous-law-calculus", {"schema": "asterion.mechanics/1", "numericPolicy": "strict-reference-v1",
                "operation": "expression-gradient", "maximumExpressionNodes": 65536, "maximumExpressionDepth": 96},
                ordinary_contract("regression", "calculus", ["coordinates", "velocity", "time", "expression"], ["value", "gradient"]))
        functions = motion_program_functions(); continuous_driver_functions(functions)
        driver = {"id": "authored-cyclic-field", "source": {"namespace": self.namespace, "revision": "2" * 64},
            "basis": "periodic-cubic", "period": [2, 1], "phase": 0.125, "controls": [[0.0], [1.0], [-0.5], [0.25], [0.75]]}
        evaluate = lambda field: G({"op": "native.invoke", "request": R(operation=C(mechanism), revision=C("self"), inputs=R(
            coordinates=C([0.0]), velocity=C([0.0]), time=V("time"), expression=G(V("law"), "/" + field)))}, "/result")
        rows = Map(I("/times"), L([("law", Call("motion.continuous-driver", C(driver), C(0), A("sub", V("time"), C(0.05)), A("add", V("time"), C(0.05)))),
            ("field", Call("motion.field", C(driver), V("time")))], R(time=V("time"), value=evaluate("value"), derivative=evaluate("derivative"), expected=V("field"))), "time")
        result = self.invoke(Program(R(rows=rows), functions), {"times": [-0.25, 0.0, 0.125, 0.6, 1.9, 2.0, 2.1, 6.0]}, ["rows"], setup=setup)
        for row in result["rows"]:
            self.assertAlmostEqual(row["value"]["value"], row["expected"]["value"][0], places=9)
            self.assertAlmostEqual(row["derivative"]["value"], row["expected"]["derivative"][0], places=8)
            self.assertEqual(row["value"]["gradient"], [0.0])

    def test_frozen_local_draw_reserves_later_singletons_and_excludes_noncanonical_material(self):
        from asterion.knowledge_providers import compile_selection
        entries = {name: {"name": name, "fragment": {"local": name}, "canonical": name != "variant"}
                   for name in ("A", "B", "C", "excluded", "variant")}
        method = {"taxonomy": {"roots": ["branch"], "nodes": {
            "branch": {"name": "All", "leaves": list(entries)}}, "entries": entries,
            "aliases": [{"name": "Narrow", "targets": ["A", "B"]}]},
            "selectionPolicy": {"excludedLeaves": ["excluded"], "maximumTerms": 3,
                                "distinctWithinCandidate": True}}
        program = compile_selection(method)
        inputs = {"selections": [{"kind": "wildcard"}, {"kind": "constrained", "value": "Narrow"},
                                 {"kind": "fixed", "value": "A"}], "count": 2, "seed": 71}
        outputs = ["state", "candidates", "seed", "replacementAcrossCandidates",
                   "taxonomyUnchanged", "producedArtwork", "selections"]
        selected = self.invoke(program, inputs, outputs)
        self.assertEqual(selected["state"], "bound-selection")
        self.assertEqual(selected["selections"][0]["pool"], ["A", "B", "C"])
        for candidate in selected["candidates"]:
            self.assertEqual([x["identity"] for x in candidate["bindings"]], ["C", "B", "A"])
            self.assertEqual(candidate["bindings"][0]["selection"]["eligiblePool"], ["C"])
            self.assertTrue(candidate["frozen"])
        for value in ("A", "excluded", "variant"):
            inputs["selections"][0] = {"kind": "fixed", "value": value}
            conflict = self.invoke(program, inputs, outputs)
            self.assertEqual(conflict["state"], "clarification-required")
            self.assertEqual(conflict["candidates"], [])
        method["selectionPolicy"] = {"phaseOnePopulation": 15}
        broad = compile_selection(method)
        inputs = {"selections": [{"kind": "wildcard"}], "count": 15, "seed": 71}
        with self.assertRaisesRegex(Exception, "source-phase-one-fifteen-candidates-two-or-more-explicit-primaries"):
            self.invoke(broad, inputs, outputs)
        inputs["selections"] = [{"kind": "fixed", "value": "A"}] * 5
        selected = self.invoke(broad, inputs, outputs)
        self.assertEqual([x["identity"] for x in selected["candidates"][0]["bindings"]], ["A"] * 5)

    def test_authored_fixed_only_selection_does_not_draw_or_materialize_unknown_input(self):
        from asterion.knowledge_providers import compile_selection
        method = {"taxonomy": {"roots": ["branch"], "nodes": {"branch": {"name": "Branch", "leaves": ["A", "B"]}},
            "entries": {"A": {"name": "A", "fragment": {"value": 7}}, "B": {"name": "B", "fragment": {"value": 11}}},
            "aliases": [{"name": "ambiguous", "kind": "leaf", "targets": ["A", "B"]}]},
            "selectionPolicy": {"allowedKinds": ["fixed"], "minimumTerms": 1, "maximumTerms": 1, "fixedCount": 1}}
        program = compile_selection(method)
        outputs = ["state", "candidates", "seed", "replacementAcrossCandidates", "taxonomyUnchanged", "producedArtwork", "selections"]
        def select(row, seed):
            return self.invoke(program, {"selections": [row], "count": 1, "seed": seed}, outputs)
        for seed in (2, 71):
            yes = select({"kind": "fixed", "value": "B"}, seed)
            self.assertEqual(yes["state"], "bound-selection")
            self.assertEqual(yes["candidates"][0]["bindings"][0]["identity"], "B")
            self.assertEqual(yes["candidates"][0]["bindings"][0]["native"]["fragment"], {"value": 11})
        for row in ({"kind": "wildcard", "value": "X"}, {"kind": "constrained", "value": "branch"},
                    {"kind": "fixed", "value": "unknown"}, {"kind": "fixed", "value": "branch"},
                    {"kind": "fixed", "value": "ambiguous"}, {"kind": "fixed", "openLiteral": True, "value": "unknown"}):
            no = select(row, 71)
            self.assertEqual(no["state"], "clarification-required")
            self.assertEqual(no["candidates"], [])
        method["selectionPolicy"]["allowedKinds"] = ["literal"]
        program = compile_selection(method)
        temporary = select({"kind": "fixed", "openLiteral": True, "value": "new"}, 71)
        self.assertEqual(temporary["state"], "bound-selection")
        self.assertEqual(temporary["selections"][0]["kind"], "temporary-literal")
        self.assertEqual(select({"kind": "fixed", "openLiteral": True, "value": "A"}, 71)["state"], "clarification-required")

    def test_grand_convergence_rejects_names_without_readable_predecessor_forms(self):
        from asterion.knowledge_methodology_concepts import PREDECESSORS, predecessor_slots, with_predecessors
        spec = {"familyPath": "/baseIdentity", "formPath": "/form",
                "definingRoles": {key: ["motif"] for key in PREDECESSORS}}
        method = {"selectionPolicy": {"grandConvergence": spec}}
        slots = predecessor_slots(method)
        self.assertEqual(predecessor_slots({"selectionPolicy": {}}), [])
        self.assertEqual([slot["id"] for slot in slots], ["grandBase", "grandAlter", "grandAwakened", "grandBerserker"])
        self.assertTrue(all(slot["required"] and slot["requiresQuery"] and slot["profileObject"] and
                            slot["requiredProfile"] == "K01" and slot["requiredOperation"] == "character.correspondence"
                            for slot in slots))
        forged = {}
        for role, slot in zip(PREDECESSORS, slots):
            namespace = str(uuid.uuid4())
            forged[slot["id"]] = {"namespace": namespace, "revision": "a" * 64, "object": namespace + ":" + str(uuid.uuid4()),
                "operation": "character.correspondence", "native": {"fragment": {"role": role, "family": "invented"}}}
        program = Program(R(selected=with_predecessors(method, C(None))))
        with self.assertRaises(Exception):
            self.invoke(program, {"selections": [], "seed": 7, "count": 3, **forged}, ["selected"])
        del spec["definingRoles"]["Alter"]
        with self.assertRaises(OwnedFault):
            predecessor_slots(method)

    def test_purpose_control_laws_round_trip_both_signs_and_preserve_ambiguous_source_branches(self):
        from asterion.knowledge_providers import control_calibration_rules, compile_controls
        controls = {"contrast": {"units": "local"}, "paint": {"units": "area", "calibration": {
            "kind": "source-polynomial", "sourceRevision": "published-coefficients",
            "coefficients": [0.01, 0., 0.]}}}
        rules = control_calibration_rules(controls)
        self.assertEqual(rules["contrast"]["origin"], "checkpoint19-symmetric-default")
        self.assertEqual(rules["paint"]["sourceRevision"], "published-coefficients")
        self.assertEqual(rules["paint"]["tests"][1]["inverseScores"], [-50., 50.])
        closure = compile_controls(controls)
        for key, rule in rules.items():
            for case in rule["tests"]:
                for inverse in case["inverseScores"]:
                    result = self.invoke(closure, {"control": key, "score": inverse},
                        ["value", "input", "units", "calibrationOrigin", "historicalCalibrationRecovered"])
                    self.assertAlmostEqual(result["value"], case["expected"])
                    self.assertEqual(result["units"], rule["units"])
                    if key == "contrast":
                        self.assertAlmostEqual(math.copysign(10. * math.sqrt(abs(result["value"])), result["value"]), inverse)
        del controls["paint"]["calibration"]["sourceRevision"]
        with self.assertRaises(OwnedFault):
            compile_controls(controls)

    def test_free_methodology_score_is_not_numeric_zero_or_forced_retention(self):
        from asterion.knowledge_providers import compile_controls, methodology_control_entries
        method = {"controls": {"power": {"units": "expression"}, "retention": {}, "legacy": {"default": 70}}}
        prepared = Program(R(rows=methodology_control_entries(method)))
        choices = dict(self.invoke(prepared, {"controls": {"power": 0}}, ["rows"])["rows"])
        self.assertEqual(choices, {"power": 0, "retention": "X", "legacy": 70})
        signed = compile_controls(method["controls"])
        def calibrate(key, score):
            return self.invoke(signed, {"control": key, "score": score},
                ["value", "input", "units", "calibrationOrigin", "historicalCalibrationRecovered"])
        automatic = calibrate("power", "X")
        self.assertEqual(automatic["value"], "X")
        self.assertEqual(automatic["calibrationOrigin"], "autonomous-native-construction")
        self.assertFalse(automatic["historicalCalibrationRecovered"])
        for score, expected in ((-100, -100), (-50, -25), (0, 0), (50, 25), (100, 100)):
            self.assertEqual(calibrate("power", score)["value"], expected)
        with self.assertRaises(Exception):
            calibrate("undeclared", "X")

    def test_broad_preparation_replays_the_actual_winning_direction_and_rejects_recolouring(self):
        from asterion.knowledge_providers import T, Len, Concat
        from asterion.knowledge_methodology_phase_one import ROLES, compile_phase_one_preparation
        descriptors = {key: {"path": "/shape/" + key, "metric": "categorical"} for key in ROLES}
        descriptors["chassis"].update(metric="normalized-l2", scale=1., minimumDifference=0.25,
                                       mirrorPermutation=[0, 1], negatedCoordinates=[0])
        method = {"selectionPolicy": {"phaseOnePopulation": 15},
            "differentiation": {"minimumDistance": 0.1, "descriptors": descriptors},
            "archiveSearch": {"axes": {"outline": {"path": "/shape/torso",
                "kind": "native-signature", "family": "silhouette"}},
                "quality": {"direction": "maximize", "expression": G(V("native"), "/measurement")}}}
        mechanism = self.assembly.identity("mechanism/owned-branch")
        program = compile_phase_one_preparation(method, mechanism, self.profile_id)
        def setup(assembly):
            stage = I("/state/phaseOne/stage")
            direction = I("/state/phaseOne/direction")
            form = T(I("/state/recolour"), C(0), direction)
            prior = G(I("/state"), "/previousNative/trace", C([]))
            trace = Concat(prior, List(stage))
            fields = {key: form for key in ROLES}
            fields.update(colourArchitecture=direction, chassis=List(form, C(1.)),
                          identityFinish=Len(trace))
            native = R(shape=R(**fields), trace=trace, active=Map(I("/state/selectedBindings"), G(V("item"), "/identity")),
                       measurement=A("add", A("mul", form, C(10.)), Len(trace)))
            assembly.program("owned-branch", Program(R(native=native, receiverModified=C(False))),
                ordinary_contract("regression", "branch", ["state"], ["native", "receiverModified"]), creative=True)
        state = {"frozenSlots": [0, 1], "seed": {"seed": 77, "candidate": 3, "repair": 0},
            "selectedBindings": [{"slot": 0, "identity": "A"}, {"slot": 1, "identity": "B"}],
            "controls": {}, "recolour": False}
        def run():
            return self.invoke(program, {"state": state}, ["native", "receiverModified", "preparation"],
                               setup=setup, data={"methodology": method})
        original = run()
        proof = original["preparation"]
        self.assertEqual((len(proof["directions"]), len(proof["comparisons"]), proof["direction"]), (3, 3, 2))
        self.assertEqual(original["native"]["trace"],
                         ["direction", "macro", "individual-identity", "material-composition", "polish"])
        self.assertFalse(proof["independentAcceptance"])
        full = state["selectedBindings"]
        state.update(selectedBindings=full[1:], replayDirection=proof["direction"])
        replay = run()
        self.assertEqual(replay["native"]["active"], ["B"])
        self.assertTrue(replay["preparation"]["replay"])
        self.assertEqual([x["stream"] for x in replay["preparation"]["passes"]], [x["stream"] for x in proof["passes"]])
        state.update(selectedBindings=full, recolour=True)
        failed = run()
        self.assertIsNone(failed["native"])
        self.assertEqual(failed["preparation"]["state"], "unresolved-native-direction")

    def test_broad_specialist_local_floors_clusters_and_cross_sheet_reflection(self):
        from asterion.knowledge_methodology_phase_one import ROLES
        descriptors = {key: {"path": "/shape/" + key, "metric": "categorical"} for key in ROLES}
        descriptors["chassis"].update(metric="normalized-l2", scale=1., minimumDifference=0.25,
                                       mirrorPermutation=[2, 3, 0, 1], negatedCoordinates=[0, 2])
        method = {"selectionPolicy": {"phaseOnePopulation": 15},
                  "differentiation": {"minimumDistance": 0.1, "descriptors": descriptors}}
        def body(i):
            return {**{key: [key, i] for key in ROLES}, "chassis": [i + 1., 1., i + 2., 2.],
                    "pairInteractions": [[pair, i] for pair in ("AB", "AC", "BC")]}
        rows = [{"native": {"shape": body(i)}, "validation": {"valid": True},
                 "bindings": [{"identity": role} for role in "ABC"],
                 "integrationEvidence": {"valid": True, "effects": [{"concept": role} for role in "ABC"]}}
                for i in range(15)]
        program = compile_methodology_population(method)
        def run(history=()):
            return self.invoke(program, {"candidates": rows, "requested": 15, "comparisonHistory": list(history)},
                ["state", "pairs", "dimensions", "failures", "accepted", "artisticDifferentiation"])
        result = run()
        self.assertEqual(result["state"], "native-predicates-satisfied")
        self.assertFalse(result["accepted"])
        self.assertEqual(sum(pair["phaseOne"]["withinSheet"] for pair in result["pairs"]), 30)
        self.assertEqual([x["count"] for x in result["dimensions"][-3:]], [10, 10, 10])
        # Reuse the actual first two five-way matrix sets. The third
        # generation pays 450 new plus 105 current pairs; its previous
        # 435 remain bound, not silently resampled by a nearest-k pass.
        history = []
        for generation in (1, 2):
            for sheet in result["dimensions"][-3:]:
                history.extend({**point, "origin": {"generation": generation, "candidate": point["candidate"]}}
                               for point in sheet["rows"])
            for index, row in enumerate(rows):
                row["native"]["shape"] = body(generation * 15 + index)
            result = run(history)
            self.assertEqual(result["state"], "native-predicates-satisfied")
        proof = result["dimensions"][-4]
        self.assertEqual([proof[k] for k in ("observations", "currentPairs", "retainedPairs", "totalRequiredPairs")],
                         [450, 105, 435, 990])
        # Far-away oldest point still collides despite other differences:
        # only two of six causal axes changed (material and substrate count
        # once). Repair the new member, never mutate the old checkpoint.
        for key in ("primaryLocus", "appendageRoots", "wholeInteraction", "concentration"):
            rows[14]["native"]["shape"][key] = body(0)[key]
        failed = run(history)["failures"]
        self.assertTrue(any(f.get("candidate") == 14 and f.get("historical") == {"generation": 1, "candidate": 0}
                            and f["witness"]["phaseOne"]["fusionCoreDifferences"] == 2 for f in failed))
        for index, row in enumerate(rows):
            row["native"]["shape"] = body(index)
        # Cosmetic/other variation cannot compensate for only two changed
        # central systems. A second sheet repeats one dominant strategy.
        for key in ("shoulders", "torso", "waist", "hips"):
            rows[1]["native"]["shape"][key] = body(0)[key]
        for i in (5, 6, 7):
            rows[i]["native"]["shape"]["dominantStrategy"] = ["same", 1]
        rows[10]["native"]["shape"]["chassis"] = [-2., 2., -1., 1.]
        rows[12]["native"]["shape"]["pairInteractions"] = [["AB", 12]]
        result = run()
        self.assertEqual(result["state"], "incomplete")
        failures = result["failures"]
        self.assertTrue(any(f.get("pair") == [0, 1] and f["code"] == "phase-one-sheet-divergence" for f in failures))
        self.assertTrue(any(f.get("pair") == [0, 10] and f["code"] == "phase-one-severe-reuse" for f in failures))
        self.assertTrue(any(f["code"] == "unobserved-phase-one-matrix" for f in failures))
        self.assertEqual({f["candidate"] for f in failures if f["code"] == "phase-one-strategy-cluster"}, {5, 6, 7})

    def test_population_pairwise_difference_does_not_replace_whole_population_coverage(self):
        method = {"differentiation": {"minimumDistance": 0.1, "descriptors": {
            "torso": {"path": "/torso", "metric": "categorical", "weight": 1.0, "minimumDistinct": 3},
            "silhouette": {"path": "/silhouette", "metric": "categorical", "weight": 1.0, "minimumDistinct": 3}}}}
        candidates = [{"native": {"torso": "same-actual-structure", "silhouette": f"different-{index}"},
            "validation": {"valid": True}, "integrationEvidence": {"valid": True}} for index in range(3)]
        result = self.invoke(compile_methodology_population(method), {"candidates": candidates, "requested": 3},
            ["state", "pairs", "dimensions", "failures", "accepted", "artisticDifferentiation"])
        self.assertEqual(len(result["pairs"]), 3)
        self.assertTrue(all(row["state"] == "distinct-under-native-metric" for row in result["pairs"]))
        self.assertEqual(result["state"], "incomplete")
        self.assertTrue(any(row.get("descriptor") == "torso" for row in result["failures"]))
        self.assertFalse(result["accepted"])

    def test_theme_projective_camera_and_actual_light_ratio_match_analytic_observations(self):
        camera = [[1.2, 0.0, 0.0, 0.0], [0.0, 1.2, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0]]
        result = self.invoke(Program(R(
            giver=Call("scene.project", C(camera), C([-1.0, 0.0, 3.0]), C(1), C(0.1)),
            receiver=Call("scene.project", C(camera), C([1.0, 0.0, 3.0]), C(1), C(0.1)),
            key=Call("scene.illuminance", C([0.0, 0.0, 2.0]), C([0.0, 0.0, 0.0]), C([0.0, 0.0, 1.0]), C(80.0)),
            fill=Call("scene.illuminance", C([0.0, 0.0, 2.0]), C([0.0, 0.0, 0.0]), C([0.0, 0.0, 1.0]), C(40.0))), scene_math()), {},
            ["giver", "receiver", "key", "fill"])
        self.assertAlmostEqual(result["giver"]["screen"][0], -0.4)
        self.assertAlmostEqual(result["receiver"]["screen"][0], 0.4)
        self.assertAlmostEqual(result["key"] / result["fill"], 2.0)
        self.assertEqual(result["giver"]["depthResidual"], 0.0)

    def test_theme_visibility_handles_actual_crossing_and_distant_coplanar_geometry(self):
        origin, target = C([0.0, 0.0, 0.0]), C([0.0, 0.0, 2.0])
        hit = lambda triangle: Call("scene.ray-obstructed", origin, target, C(triangle), C(1e-12), C(1e-12), C(1e-12), C(0.0), C(1.0))
        result = self.invoke(Program(R(
            crossing=hit([[-1.0, -1.0, 1.0], [1.0, -1.0, 1.0], [0.0, 1.0, 1.0]]),
            coplanarCrossing=hit([[-1.0, 0.0, 0.5], [1.0, 0.0, 0.5], [0.0, 0.0, 1.5]]),
            coplanarSeparate=hit([[5.0, 0.0, 0.5], [7.0, 0.0, 0.5], [6.0, 0.0, 1.5]])), scene_math()), {},
            ["crossing", "coplanarCrossing", "coplanarSeparate"])
        self.assertTrue(result["crossing"])
        self.assertTrue(result["coplanarCrossing"])
        self.assertFalse(result["coplanarSeparate"])

    def test_theme_soft_improvement_cannot_erase_a_hard_contact(self):
        construction = {"variables": {"x": {"units": "m", "frame": "authored-world", "minimum": -3.0, "maximum": 3.0,
            "step": 0.01, "initial": C(0.0)}}, "constraints": {},
            "solver": {"iterations": 24, "lineSearchSteps": 16, "damping": 1e-6, "stepTolerance": 1e-12},
            "materialize": R(position=V("values"))}
        for identity, target, obligation in (("hard-contact", 1.0, "mandatory"), ("soft-staging", -2.0, "preferred")):
            construction["constraints"][identity] = {"kind": "vector-equality", "obligation": obligation,
                "authority": self.namespace, "scope": "authored-contact", "units": "m", "frame": "authored-world",
                "scale": 1.0, "tolerance": 1e-8, "weight": 1.0,
                "left": {"vector": [{"variable": "x"}]}, "right": {"value": [target]}}
        functions = scene_math()
        compile_solver("contact", construction, functions)
        result = self.invoke(Program(R(solution=Call("contact/solve", C({"native": {}}), C({}))), functions), {}, ["solution"])["solution"]
        self.assertTrue(result["verification"]["hardValid"])
        self.assertLessEqual(abs(result["parameters"]["x"] - 1.0), 1e-8)
        self.assertGreater(result["verification"]["softCost"], 8.9)
        self.assertFalse(result["globalInfeasibilityProved"])

    def test_theme_uses_an_actual_admissible_one_sided_derivative_at_a_native_domain(self):
        value = At(V("values"), C(0))
        construction = {"variables": {"x": {"units": "m", "frame": "authored-world", "minimum": -2.0, "maximum": 3.0,
            "step": 0.5, "initial": C(0.25)}}, "constraints": {"positive-domain": {
                "kind": "owned-residual", "obligation": "mandatory", "authority": self.namespace, "scope": "authored-log-domain",
                "units": "log-ratio", "frame": "authored-world", "scale": 1.0, "tolerance": 1e-8, "weight": 1.0,
                "residual": {"expression": Require(Q("gt", value, C(0.0)),
                    List(A("sub", A("log", value), C(math.log(1.5)))), "actual-positive-logarithm-domain")}}},
            "solver": {"iterations": 96, "lineSearchSteps": 24, "damping": 1e-6, "stepTolerance": 1e-12},
            "materialize": R(position=V("values"))}
        functions = scene_math(); compile_solver("bounded-domain", construction, functions)
        result = self.invoke(Program(R(solution=Call("bounded-domain/solve", C({"native": {}}), C({}))), functions), {}, ["solution"])["solution"]
        self.assertTrue(result["verification"]["hardValid"])
        self.assertAlmostEqual(result["parameters"]["x"], 1.5, places=7)
        witnesses = [witness for iteration in result["numericalTrace"] for witness in iteration.get("differenceWitnesses", [])]
        self.assertTrue(any(witness.get("highAccepted") and not witness.get("lowAccepted") for witness in witnesses))
        self.assertTrue(any(witness.get("lowFailure", {}).get("code") == "E_PREDICATE" for witness in witnesses if witness.get("lowFailure")))
        self.assertFalse(result["globalInfeasibilityProved"])

    def _theme_branch_fixture(self):
        metadata = {"obligation": "mandatory", "authority": self.namespace, "scope": "authored-attention"}
        construction = {
            "initial": C({"relations": {}}), "slots": {"partition": {"minimum": 1, "maximum": 1, "nativeType": "native:partition", "dependencies": [],
                "candidates": C([{"id": "blocked", "nativeType": "native:partition", "object": "partition-blocked", "authority": self.namespace,
                    "triangles": [[[-1.0, -1.0, 1.0], [1.0, -1.0, 1.0], [0.0, 1.0, 1.0]]]},
                    {"id": "clear", "nativeType": "native:partition", "object": "partition-clear", "authority": self.namespace,
                    "triangles": [[[4.0, -1.0, 1.0], [6.0, -1.0, 1.0], [5.0, 1.0, 1.0]]]}])}},
            "productions": {"place-partition": {"slot": "partition", "guard": C(True), "apply": R(relations=C({}), triangles=G(V("candidate"), "/triangles"))}},
            "variables": {}, "constraints": {"attention-ray": {**metadata, "kind": "ray-visibility", "units": "boolean-obstruction", "frame": "authored-world",
                "scale": 1.0, "tolerance": 0.0, "weight": 1.0, "origin": {"value": [0.0, 0.0, 0.0]}, "target": {"value": [0.0, 0.0, 2.0]},
                "triangles": {"expression": G(V("state"), "/native/triangles")}, "determinantTolerance": 1e-12, "planeTolerance": 1e-12,
                "barycentricTolerance": 1e-12, "startFraction": 0.0, "endFraction": 1.0}},
            "ruleBindings": {"unobstructed-attention": ["attention-ray"]},
            "solver": {"iterations": 2, "lineSearchSteps": 2, "damping": 1e-4, "stepTolerance": 0.0},
            "materialize": G(V("state"), "/native"), "authorityChecks": {},
            "support": {"rootRoles": [], "requiredRoles": [], "relations": [], "scope": "authored-noncontact-ray-case"}}
        theme = {"authority": self.namespace, "shared": {"rules": {"unobstructed-attention": metadata}},
            "versions": {"authored": {"identity": {"title": "Authored geometric counterexample"}, "construction": construction}}}
        request = {"version": "authored", "context": {}, "seed": 7, "maximumBranches": 32, "maximumSolutions": 2, "maximumFrontierStates": 16}
        outputs = ["version", "solutions", "unresolved", "rejected", "explored", "remainingBranches", "completeDiscreteSearch", "requestedSolutionsReached",
            "globalContinuousInfeasibilityProved", "state", "source", "receiverModified", "resourceLimit", "continuation", "requiredAcceptance"]
        return theme, request, outputs

    def test_theme_retries_an_actual_structural_branch_after_hard_visibility_failure(self):
        theme, request, outputs = self._theme_branch_fixture()
        result = self.invoke(compile_theme_construction(theme, self.profile_id), request, outputs, data={"theme": theme})
        self.assertEqual(len(result["solutions"]), 1)
        self.assertEqual(result["solutions"][0]["bindings"]["partition"][0]["candidate"]["id"], "clear")
        self.assertEqual(len(result["unresolved"]), 1)
        self.assertTrue(result["completeDiscreteSearch"])
        self.assertFalse(result["globalContinuousInfeasibilityProved"])
        self.assertFalse(result["receiverModified"])

    def test_theme_expressive_relation_changes_actual_owned_water_light_construction(self):
        from asterion.knowledge_providers import T, Len, Filter, Both
        theme, request, outputs = self._theme_branch_fixture()
        version=theme["versions"]["authored"]
        atoms={"lantern":{"id":"lantern","native":{"role":"light"}},"wall":{"id":"wall","native":{"role":"surface"}},
               "water":{"id":"water","native":{"role":"liquid"}}}
        relations=[{"id":"light-wall","type":"illuminates","ports":{"source":"lantern","target":"wall"}},
                   {"id":"wall-water","type":"illumination-spill","ports":{"source":"wall","target":"water"}}]
        reflected={"id":"light-water","type":"reflects","ports":{"source":"lantern","target":"water"}}
        version["composition"]={"atoms":atoms,"heavyAtoms":{},"scores":{"BAD":4,"DYN":6},
            "molecule":{"components":["lantern","wall","water"],"relations":relations}}
        construction=version["construction"]
        reflection=Q("gt",Len(Filter(G(V("context"),"/themeComposition/molecule/relations"),Both(
            Q("eq",G(V("item"),"/type"),C("reflects")),Q("eq",G(V("item"),"/ports/source"),C("lantern")),
            Q("eq",G(V("item"),"/ports/target"),C("water"))))),C(0))
        # A visible contribution, not a copied relation label. This actual
        # authored native scene computes incident illuminance and applies
        # the material's authored half-reflectance only where the relation
        # is present. The same geometry, camera and owner scores are fixed.
        construction["initial"]=R(relations=C({}),waterIlluminance=T(reflection,
            A("mul",C(.5),Call("scene.illuminance",C([0.,0.,2.]),C([0.,0.,0.]),C([0.,0.,1.]),C(80.))),C(0.)))
        construction["productions"]["place-partition"]["apply"]=R(relations=C({}),triangles=G(V("candidate"),"/triangles"),
            waterIlluminance=G(V("state"),"/native/waterIlluminance"))
        baseline=self.invoke(compile_theme_construction(theme,self.profile_id),request,outputs,data={"theme":theme})["solutions"][0]
        refined=deepcopy(theme);refined["versions"]["authored"]["composition"]["molecule"]["relations"].append(reflected)
        actual=self.invoke(compile_theme_construction(refined,self.profile_id),request,outputs,data={"theme":refined})["solutions"][0]
        self.assertTrue(baseline["verification"]["hardValid"] and actual["verification"]["hardValid"])
        self.assertEqual(baseline["native"]["triangles"],actual["native"]["triangles"])
        self.assertEqual(baseline["native"]["waterIlluminance"],0.)
        self.assertAlmostEqual(actual["native"]["waterIlluminance"],10.)
        renamed=deepcopy(refined);renamed_composition=renamed["versions"]["authored"]["composition"]
        for i,row in enumerate(renamed_composition["molecule"]["relations"]):row["id"]=f"renamed-{i}"
        same=self.invoke(compile_theme_construction(renamed,self.profile_id),request,outputs,data={"theme":renamed})["solutions"][0]
        self.assertEqual(actual["native"],same["native"])

    def test_theme_owned_geometric_domain_failure_keeps_other_structural_branches_reachable(self):
        theme, request, outputs = self._theme_branch_fixture()
        candidates = theme["versions"]["authored"]["construction"]["slots"]["partition"]["candidates"]["value"]
        candidates[0]["triangles"] = [[[0.0, 0.0, 1.0], [0.0, 0.0, 1.0], [0.0, 0.0, 1.0]]]
        result = self.invoke(compile_theme_construction(theme, self.profile_id), request, outputs, data={"theme": theme})
        self.assertEqual(len(result["solutions"]), 1)
        self.assertEqual(result["solutions"][0]["bindings"]["partition"][0]["candidate"]["id"], "clear")
        self.assertEqual(len(result["unresolved"]), 1)
        self.assertIsNone(result["unresolved"][0]["verification"])
        self.assertEqual(result["unresolved"][0]["failure"]["code"], "E_PREDICATE")
        self.assertEqual(result["unresolved"][0]["originalState"]["bindings"]["partition"][0]["candidate"]["id"], "blocked")
        self.assertFalse(result["globalContinuousInfeasibilityProved"])

    def test_theme_stale_compiled_rule_cannot_be_relabelled_as_current_knowledge(self):
        theme, request, outputs = self._theme_branch_fixture()
        program = compile_theme_construction(theme, self.profile_id)
        changed = deepcopy(theme)
        changed["shared"]["rules"]["unobstructed-attention"]["scope"] = "different-canonical-scope"
        with self.assertRaisesRegex(Exception, "Theme-construction-closure-must-match"):
            self.invoke(program, request, outputs, data={"theme": changed})

    @staticmethod
    def _gltf_node(index, *, translation=(0.0, 0.0, 0.0), mesh=None, skin=None, children=()):
        return {"index": index, "name": f"authored-node-{index}", "translation": list(translation), "rotation": [0.0, 0.0, 0.0, 1.0],
            "scale": [1.0, 1.0, 1.0], "matrix": [[1.0, 0.0, 0.0, 0.0], [0.0, 1.0, 0.0, 0.0], [0.0, 0.0, 1.0, 0.0], [*translation, 1.0]],
            "matrixLayout": "column-major", "children": list(children), "mesh": mesh, "skin": skin, "weights": None, "camera": None}

    @staticmethod
    def _gltf_pose():
        return {"frame": "authored-world", "scene": None, "rootNodes": None, "animation": None, "time": 0.0, "loop": False,
            "nodes": [], "quaternionLinearThreshold": 1e-10}

    @staticmethod
    def _gltf_part():
        return {"mesh": 0, "primitive": 0, "vertices": [[0.0, 0.0, 0.0], [2.0, 0.0, 0.0], [0.0, 2.0, 0.0]],
            "indices": [0, 1, 2], "normals": [[0.0, 0.0, 1.0]] * 3, "tangents": None,
            "uv": [[0.0, 0.0], [1.0, 0.0], [0.0, 1.0]], "texcoords": {"0": [[0.0, 0.0], [1.0, 0.0], [0.0, 1.0]]}, "colors": {},
            "jointSets": {}, "weightSets": {}, "morphTargets": [], "morphWeights": None, "mode": "Triangles", "material": 0}

    def test_authored_glb_morph_precedes_all_skin_sets_without_double_mesh_transform(self):
        part = self._gltf_part()
        part.update(jointSets={"0": [[0, 0, 0, 0]] * 3, "1": [[1, 0, 0, 0]] * 3},
            weightSets={"0": [[0.25, 0.0, 0.0, 0.0]] * 3, "1": [[0.75, 0.0, 0.0, 0.0]] * 3},
            morphTargets=[{"positions": [[2.0, 0.0, 0.0], [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]], "normals": None, "tangents": None}], morphWeights=[0.5])
        inverse = lambda x: [1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, x, 0.0, 0.0, 1.0]
        geometry = {"parts": [part], "nodes": [self._gltf_node(0, translation=(99.0, 0.0, 0.0), mesh=0, skin=0),
            self._gltf_node(1, translation=(1.0, 2.0, 0.0)), self._gltf_node(2, translation=(3.0, 4.0, 0.0))],
            "skins": [{"index": 0, "joints": [1, 2], "inverseBindMatrices": [inverse(-1.0), inverse(-3.0)],
                "inverseBindMatricesImplicitIdentity": False, "matrixLayout": "column-major"}],
            "animations": [], "images": [], "document": {"scene": 0, "scenes": [{"nodes": [0, 1, 2]}]}, "sourceSha256": None}
        result = self.invoke(Program(R(pose=Call("gltf.pose", I("/geometry"), I("/pose"))), gltf_pose_functions()),
            {"geometry": geometry, "pose": self._gltf_pose()}, ["pose"])["pose"]
        posed = result["parts"][0]
        self.assertEqual(posed["vertices"][0], [1.0, 3.5, 0.0])
        self.assertEqual(posed["normals"], [[0.0, 0.0, 1.0]] * 3)
        self.assertEqual(posed["sourcePrimitive"]["vertices"][0], [0.0, 0.0, 0.0])
        self.assertEqual(posed["texcoords"], part["texcoords"])
        self.assertEqual(posed["faces"], [[0, 1, 2]])
        self.assertFalse(result["canonicalMutation"])

    def test_authored_animation_preserves_spherical_rotation_and_cubic_time_units(self):
        rotation = {"target": {"node": 0, "path": "rotation"}, "times": [0.0, 2.0], "sampleWidth": 4, "interpolation": "LINEAR",
            "samples": [[0.0, 0.0, 0.0, 1.0], [0.0, 0.0, math.sqrt(0.5), math.sqrt(0.5)]]}
        cubic = {"target": {"node": 0, "path": "translation"}, "times": [0.0, 2.0], "sampleWidth": 3, "interpolation": "CUBICSPLINE",
            "samples": [[0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [1.0, 0.0, 0.0],
                [0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [0.0, 0.0, 0.0]]}
        result = self.invoke(Program(R(rotation=Call("gltf.sample", C(rotation), C(1.0), C(1e-10)),
            translation=Call("gltf.sample", C(cubic), C(1.0), C(1e-10))), gltf_pose_functions()), {}, ["rotation", "translation"])
        self.assertAlmostEqual(result["rotation"][2], math.sin(math.pi / 8.0), places=10)
        self.assertAlmostEqual(result["rotation"][3], math.cos(math.pi / 8.0), places=10)
        self.assertEqual(result["translation"], [0.25, 0.0, 0.0])

    def test_explicit_scene_root_does_not_inherit_an_unselected_scene_parent(self):
        geometry = {"parts": [self._gltf_part()], "nodes": [self._gltf_node(0, translation=(100.0, 0.0, 0.0), children=[1]),
            self._gltf_node(1, translation=(2.0, 0.0, 0.0), mesh=0)], "skins": [], "animations": [], "images": [],
            "document": {"scene": 0, "scenes": [{"nodes": [1]}, {"nodes": [0]}]}, "sourceSha256": None}
        result = self.invoke(Program(R(pose=Call("gltf.pose", I("/geometry"), I("/pose"))), gltf_pose_functions()),
            {"geometry": geometry, "pose": self._gltf_pose()}, ["pose"])["pose"]
        self.assertEqual(result["parts"][0]["vertices"][0], [2.0, 0.0, 0.0])
        self.assertEqual(result["selectedNodes"], [1])
        self.assertEqual(result["nodes"][1]["original"]["translation"], [2.0, 0.0, 0.0])

    def test_character_hinge_rejects_transverse_half_turn_without_an_invented_angle(self):
        articulation = {"rules": {"authored-hinge": {"representation": "authored-mesh", "authority": self.namespace, "scope": "authored-rig", "kind": "hinge",
            "node": 0, "axis": [0.0, 0.0, 1.0], "restQuaternion": [0.0, 0.0, 0.0, 1.0], "minimumRadians": -0.5, "maximumRadians": 0.5,
            "swingTolerance": 1e-8}}}
        posed = {"nodes": [{"rotation": [1.0, 0.0, 0.0, 0.0]}]}
        result = self.invoke(Program(R(verification=Call("character.articulation", C("authored-mesh"), C(posed), C({}), C({}))),
            articulation_functions(articulation)), {}, ["verification"])["verification"]
        self.assertFalse(result["valid"])
        self.assertIsNone(result["rules"][0]["observation"]["angle"])
        self.assertEqual(result["rules"][0]["observation"]["transverse"], 1.0)

    def test_artist_constructs_actual_polyphony_and_retains_motif_event_correspondence(self):
        artist = authored_musical_factors()
        result = self.invoke(compile_artist(artist), {"era": "authored", "bars": 2, "tonic": 60, "ticksPerBeat": 4, "seed": 13},
            ["era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"])
        self.assertEqual(len(result["events"]), 8)
        self.assertEqual([section["ordinal"] for section in result["sections"]], [0, 1])
        for start in (0, 4):
            notes = {event["role"]: event["pitch"] for event in result["events"] if event["startTick"] == start}
            self.assertEqual(notes, {"bass": 48, "inner": 52, "upper": 55, "lead": 60})
        motifs = result["arrangement"]["motifs"]
        self.assertEqual(motifs[1]["relation"]["source"], motifs[0]["identity"])
        self.assertEqual(motifs[1]["eventCorrespondence"][0]["source"], motifs[0]["events"][0]["identity"])
        published_ids = {event["identity"] for event in result["events"]}
        self.assertTrue(all(event["identity"] in published_ids for motif in motifs for event in motif["events"]))
        self.assertFalse(result["arrangement"]["search"]["globalOptimumClaimed"])
        self.assertFalse(result["arrangement"]["signalChainsRealized"])
        self.assertEqual(result["arrangement"]["originality"]["perceptualOriginality"], "unverified")

    def test_artist_enrolls_only_measured_heldout_mix_gains_and_preserves_owned_effects(self):
        artist = authored_musical_factors()
        era = artist["eras"]["authored"]
        chain = era["signalChains"]["roles"]["lead"]
        chain.insert(0, {"operation":"biquad", "coefficients":[1.,0.,0.,0.,0.], "state":None})
        originals, selected = [], []
        from hashlib import sha256

        def enroll(work, partition, gain):
            root, stem_root = "mix-" + work, "stem-" + work
            mix_sha, stem_sha = [sha256(label.encode()).hexdigest() for label in (root, stem_root)]
            timing = {"sampleRate":48000, "frames":128, "channels":2}
            actual = {"id":"observed-" + work, "era":"authored", "sourceWork":work, "session":"session-" + work,
                "evidence":[root,stem_root], "gains":[{"role":"lead","gain":gain}],
                "source":{"mix":{"sha256":mix_sha,**timing},"stems":[{"role":"lead","sha256":stem_sha,"startSample":0,**timing}],
                    "windows":[{"startSample":0,"endSample":64,"partition":"fit"},
                               {"startSample":64,"endSample":128,"partition":"selection"}]},
                "measurement":{"state":"measured","scope":"aligned-original-mix-and-isolated-stems","sampleRate":48000,
                    "fitFrames":64,"selectionFrames":64,"selectionNormalizedRms":0.02,"baselineNormalizedRms":0.3}}
            measurement = {"schema":"asterion.artist-mix-observation/1","sourceWork":work, "extractorRevision":"pinned-signal-solver",
                "sourceRoots":[root,stem_root], "observation":deepcopy(actual)}
            originals.extend([{"root":root,"sha256":mix_sha,"nativeMeasurements":{actual["id"]:measurement}},
                              {"root":stem_root,"sha256":stem_sha}])
            actual.update(partition=partition,measurementProvenance={"sourceRoot":root,"nativeObject":actual["id"],
                "extractorRevision":"pinned-signal-solver"})
            selected.append(actual)

        enroll("a","fit",0.5)
        enroll("b","fit",0.7)
        enroll("c","selection",0.65)
        provision = Budget(4 << 20, 1_000_000, 1 << 20)
        grounded = grounded_artist_observations({"mixObservations":selected}, originals, context=None,budget=provision)
        outcomes = fit_artist_mix(artist,grounded["mixObservations"],originals,budget=provision)
        fitted = outcomes["authored"]
        self.assertEqual(chain[1]["gain"],1.0)
        self.assertEqual(fitted["roles"]["lead"][0],chain[0])
        self.assertAlmostEqual(fitted["roles"]["lead"][1]["gain"],0.6)
        self.assertEqual(fitted["roles"]["upper"],era["signalChains"]["roles"]["upper"])
        self.assertEqual(fitted["mixAcquisition"]["lead"]["selectionWorks"],["c"])
        self.assertEqual(len(fitted["mixAcquisition"]["lead"]["sourceMeasurements"]),3)
        replica = deepcopy(artist)
        replica["eras"]["authored"]["signalChains"] = fitted
        score = self.invoke(compile_artist(replica),{"era":"authored","bars":2,"tonic":60,"ticksPerBeat":4,"seed":13},
            ["era","sections","events","ticksPerBeat","metre","arrangement","signalChains","seed","sourceFingerprints","acceptance"])
        self.assertEqual(score["signalChains"],fitted)
        bad = deepcopy(grounded["mixObservations"])
        bad[-1]["source"]["stems"][0]["sha256"] = "0"*64
        with self.assertRaisesRegex(Exception,"differs from selected actual original evidence"):
            fit_artist_mix(artist,bad,originals,budget=provision)
        leaked = deepcopy(grounded["mixObservations"])
        leaked[-1]["session"] = leaked[0]["session"]
        with self.assertRaisesRegex(Exception,"recording session cannot cross"):
            fit_artist_mix(artist,leaked,originals,budget=provision)
        incomparable = deepcopy(grounded["mixObservations"])
        incomparable[-1]["gains"][0]["gain"] = 1.0
        self.assertEqual(fit_artist_mix(artist,incomparable,originals,budget=provision),{})

    def test_artist_learns_heldout_role_motion_and_velocity_into_actual_native_voicing(self):
        era = authored_musical_factors()["eras"]["authored"]
        arrangement = era["arrangement"]
        arrangement["roles"]["bass"].update(minimum=36, maximumLeap=12, movementWeight=0.1)
        arrangement["slots"]["bass"]["minimum"] = 36
        arrangement["instruments"]["authored-instrument"]["minimum"] = 36
        arrangement["separation"][0]["maximum"] = 16
        harmony = era["construction"]["harmonyGrammars"]["authored"]["states"]
        harmony["preparation"] = deepcopy(harmony["tonic"])
        def alignment(name, partition, held_velocity):
            events = [{"role": "bass", "pitch": pitch, "startTick": i * 4,
                       "velocity": velocity, "articulation": "authored-held"}
                      for i, (pitch, velocity) in enumerate(((48, 0.8), (36, held_velocity), (48, 0.8)))]
            harmonic = [{"function": function, "startTick": 4 * i, "durationTicks": 4, "pitchClasses": [0, 4, 7]}
                        for i, function in enumerate(("preparation", "tonic", "preparation"))]
            return {"source": "signed-score-" + name, "audio": "original-audio-" + name, "sourceWork": name,
                    "session": "original-session-" + name, "metre": era["metre"], "ticksPerBeat": 4,
                    "posteriorWeight": 1, "partition": partition, "events": events,
                    "sections": [{"function": "return", "phrases": [{"function": "phrase", "harmonies": harmonic}]}]}
        fit = [alignment("work-a", "fit", 0.2), alignment("work-b", "fit", 0.4)]
        heldout = [alignment("work-c", "selection", 0.3)]
        estimator = lambda selection: fit_performance_responses(era, fit, selection, budget=Budget(1 << 20, 1_000_000, 1 << 20))
        results = estimator(heldout)
        self.assertEqual(estimator([]), {})
        with self.assertRaisesRegex(Exception, "recording sessions"):
            contaminated = deepcopy(heldout)
            contaminated[0]["session"] = fit[0]["session"]
            estimator(contaminated)
        for role, rows in results.items():
            arrangement["roles"][role]["performanceResponses"] = rows
        functions = musical_math()
        compile_arrangement(era, functions, "test-orchestration")
        chord = {"state": "tonic", "startTick": 0, "durationTicks": 4, "native": {"pitchClasses": [0, 4, 7],
                                                                                  "requiredPitchClasses": [0, 4, 7]}}
        program = Program(R(voicings=Call("test-orchestration.voicing", C(chord),
            C([{"role": "lead", "pitch": 60, "startTick": 0, "durationTicks": 4}]),
            C({"bass": 48}), C("authored-phrase"), C(60), C(8), C(4))), functions)
        actual = self.invoke(program, {}, ["voicings"])["voicings"][0]
        self.assertEqual(actual["pitches"], {"bass": 36, "inner": 52, "upper": 55, "lead": 60})
        bass = next(event for event in actual["events"] if event["role"] == "bass")
        self.assertAlmostEqual(bass["velocity"], 0.3)
        self.assertNotIn(bass["velocity"], (0.2, 0.4))  # learned response, never a copied input event
        self.assertEqual(bass["performanceResponse"]["dimensions"], ["motion", "velocity"])
        self.assertEqual(bass["performanceResponse"]["actualSignedMovement"], -12)
        self.assertTrue(bass["performanceResponse"]["responsePin"])
        accepted = next(row for row in results["bass"] if row["harmonicState"] == "tonic")
        self.assertEqual(accepted["heldOut"]["motion"]["selectionWorks"], ["work-c"])

    def test_artist_develops_supplied_motif_on_a_different_clock_and_arranges_it(self):
        artist = authored_musical_factors()
        era = artist["eras"]["authored"]
        construction = era["construction"]
        family = construction["motifFamilies"]["authored"]
        family.update(maximumEvents=2, tessitura=[60, 64])
        era["arrangement"]["roles"]["lead"].update(maximum=64, maximumLeap=4)
        era["arrangement"]["slots"]["lead"]["maximum"] = 64
        era["arrangement"]["instruments"]["authored-instrument"]["maximum"] = 64
        era["arrangement"]["separation"][-1]["maximum"] = 9
        phrase = construction["phraseGrammars"]["authored"]["states"]["phrase"]
        phrase["material"]["transformations"] = [
            {"weight": 4, "steps": [{"kind": "invert", "pivotDegree": -1}]},
            {"weight": 1, "steps": [{"kind": "retain"}]},
        ]
        motif = {"key": "authored-motif", "family": "authored", "ticksPerBeat": 8, "events": [
            {"degree": -2, "startTick": 0, "durationTicks": 4, "anchor": True},
            {"degree": -4, "startTick": 4, "durationTicks": 4, "anchor": False},
        ]}
        result = self.invoke(compile_artist(artist, supplied_motif=True), {
            "era": "authored", "bars": 2, "tonic": 60, "ticksPerBeat": 4, "seed": 13, "motif": motif,
        }, ["era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"])
        lead = [event for event in result["events"] if event["role"] == "lead"]
        self.assertEqual([(event["pitch"], event["startTick"], event["durationTicks"]) for event in lead],
                         [(60, 0, 2), (64, 2, 2), (60, 4, 2), (64, 6, 2)])
        self.assertEqual(len(result["events"]), 10)  # independently arranged bass and both harmonic voices
        first, second = result["arrangement"]["motifs"]
        self.assertEqual(first["relation"]["sourceKind"], "caller-supplied-motif")
        self.assertEqual(first["relation"]["transformation"]["steps"][0]["kind"], "invert")
        self.assertEqual(first["eventCorrespondence"][0]["source"], first["relation"]["sourceEvents"][0]["identity"])
        self.assertEqual(second["relation"]["source"], first["identity"])
        self.assertTrue(all(mapping["target"] in {event["identity"] for event in lead} for mapping in first["eventCorrespondence"]))

    def test_artist_induced_motif_operator_constructs_from_unseen_material(self):
        artist = authored_musical_factors()
        era = artist["eras"]["authored"]
        family = era["construction"]["motifFamilies"]["authored"]
        family["tessitura"] = [60, 64]
        era["arrangement"]["roles"]["lead"]["maximum"] = 64
        era["arrangement"]["slots"]["lead"]["maximum"] = 64
        era["arrangement"]["instruments"]["authored-instrument"]["maximum"] = 64
        era["arrangement"]["separation"][-1]["maximum"] = 9
        # An authorized structural alignment in the future source fixture
        # observes +2 in scale degrees. No transposition exists in the prior.
        event = lambda i, pitch, degree: {"id": f"note-{i}", "pitch": pitch, "degree": degree,
            "role": "lead", "startTick": 4 * i, "durationTicks": 4, "articulation": "authored-held", "velocity": 0.5}
        section = lambda i: {"function": "return", "phrases": [
            {"function": "phrase", "startTick": 4 * i, "durationTicks": 4,
             "harmonies": [{"function": "tonic", "startTick": 4 * i, "durationTicks": 4,
                            "pitchClasses": [0, 4, 7], "requiredPitchClasses": [0, 4, 7]}], "motifs": [f"motif-{i}"]}]}
        observation = {"source": "fixture-score-pin", "audio": "fixture-alignment-audio-pin", "sourceWork": "fit-work",
            "partition": "fit", "session": "fit-session", "productionRegime": "fixture", "era": "authored",
            "ticksPerBeat": 4, "metre": era["metre"], "posteriorWeight": 3, "uncertainty": {},
            "sections": [section(0), section(1)], "events": [event(0, 60, 0), event(1, 64, 2)],
            "motifs": {"motif-0": {"id": "motif-0", "family": "authored", "events": ["note-0"]},
                       "motif-1": {"id": "motif-1", "family": "authored", "events": ["note-1"], "derivedFrom": "motif-0", "uncertainty": {}}}}
        fit = lambda prior: fit_artist_native_structure([observation], "authored", prior, budget=Budget(1 << 20, 1_000_000, 1 << 20))
        artist["eras"]["authored"] = fitted = fit(era)
        transforms = lambda selected: selected["construction"]["phraseGrammars"]["authored"]["states"]["phrase"]["material"]["transformations"]
        self.assertEqual(transforms(fitted), transforms(fit(fitted)))  # retries don't double-count fit evidence
        self.assertEqual(next(row["weight"] for row in transforms(fitted) if row["steps"][0]["kind"] == "transpose"), 3)
        inputs = {"era": "authored", "bars": 1, "tonic": 60, "ticksPerBeat": 4, "seed": 13,
            "motif": {"key": "authored-motif", "family": "authored", "ticksPerBeat": 4,
                "events": [{"degree": -2, "startTick": 0, "durationTicks": 4, "anchor": True}]}}
        result = self.invoke(compile_artist(artist, supplied_motif=True), inputs,
            ["era", "sections", "events", "ticksPerBeat", "metre", "arrangement", "signalChains", "seed", "sourceFingerprints", "acceptance"])
        rendered = [row for row in result["events"] if row["role"] == "lead"]
        self.assertEqual([row["pitch"] for row in rendered], [60])  # degree -2 input transformed by observed +2
        relation = result["arrangement"]["motifs"][0]["relation"]
        self.assertEqual(relation["transformation"]["steps"], [{"kind": "transpose", "degrees": 2}])
        self.assertEqual(relation["transformation"]["fittedSupport"]["sourceWorks"], ["fit-work"])

    def test_artist_sparse_form_retains_more_than_twenty_actual_obligations(self):
        functions = musical_math()
        obligations = ["authored-function-" + str(index) for index in range(25)]
        form = {"states": {"all": {"functions": obligations, "durations": [1], "next": ["all"]}},
            "startStates": ["all"], "endStates": ["all"], "requiredFunctions": obligations, "sampling": "uniform-feasible"}
        program = Program(R(form=compile_form("authored", form, functions)), functions)
        result = self.invoke(program, {"bars": 2, "seed": 3}, ["form"])["form"]
        self.assertEqual(result["requiredFunctions"], sorted(obligations))
        self.assertEqual([section["startBar"] for section in result["sections"]], [0, 1])
        self.assertEqual(result["retainedStates"], 3)

    def test_artist_fitted_form_history_conditions_distinct_returns_without_forcing_a_work(self):
        examples = [
            {"partition": "fit", "sourceWork": work, "posteriorWeight": 9,
             "sections": [{"function": function, "bars": 1} for function in sequence]}
            for work, sequence in (("aligned-work-left", ("A", "B", "C")), ("aligned-work-right", ("D", "B", "E")))
        ]
        fitted = fit_form_history(examples, maximum_order=2, budget=Budget(1 << 20, 1_000_000, 1 << 20))
        form = {"states": {name: {"functions": ["resolution"] if not after else [], "durations": [1], "next": after}
                           for name, after in (("A", ["B"]), ("D", ["B"]), ("B", ["C", "E"]), ("C", []), ("E", []))},
            "startStates": ["A", "D"], "endStates": ["C", "E"], "requiredFunctions": ["resolution"],
            "sampling": "uniform-feasible", "learnedHistory": fitted}
        functions = musical_math()
        program = Program(R(form=compile_form("learned", form, functions, retain_graph=True)), functions)
        actual = self.invoke(program, {"bars": 3, "seed": 77}, ["form"])["form"]
        nodes = {node["key"]: node for node in actual["nodes"]}
        self.assertEqual(actual["sampling"], "history-conditioned-sparse-log-mass")
        # An independent marginal over the graph's *actual retained edges*:
        # A→B and D→B reach identical bar/B/obligation counts, but must not be
        # merged because the Arrow scores after those contexts are different.
        masses = {}
        for endpoint in actual["endings"]:
            for edge in endpoint["parents"]:
                middle = nodes[edge["fromKey"]]
                origin = nodes[middle["parents"][0]["fromKey"]]["parents"][0]["choice"]["state"]
                masses[(origin, edge["choice"]["state"])] = math.exp(edge["choice"]["logWeight"])
                self.assertEqual(edge["choice"]["historyOrderUsed"], 2)
        self.assertEqual(len([node for node in nodes.values() if node["elapsed"] == 2]), 2)
        for origin, preferred, alternate in (("A", "C", "E"), ("D", "E", "C")):
            self.assertAlmostEqual(masses[(origin, preferred)], 0.95)
            self.assertAlmostEqual(masses[(origin, alternate)], 0.05)
        self.assertEqual(actual["requiredFunctions"], ["resolution"])

    def test_artist_source_veto_detects_transposed_tempo_scaled_salient_material(self):
        functions = musical_math()
        # Two common notes are explicitly exempted; the longer observed phrase
        # remains salient under the actual authored calibration.
        source = {"kind": "score", "id": "authored-source-phrase", "source": "authored-exact-source", "role": "lead",
            "events": [{"pitch": pitch, "startTick": index * 2, "durationTicks": 2} for index, pitch in enumerate((60, 64, 67))],
            "calibration": "authored-mathematical-threshold", "minimumSalientEvents": 3, "relativePitchTolerance": 0.0,
            "relativeDurationTolerance": 0.0, "relativeOnsetTolerance": 0.0, "maximumMismatches": 0,
            "commonRanges": [{"start": 0, "end": 2, "evidence": "authored-common-pair"}], "transformations": ["transposition"]}
        compile_originality("authored", [source], {"kind": "transposition-tempo-relative", "calibration": "authored-mathematical-policy"}, functions)
        candidate = [{"role": "lead", "pitch": pitch, "startTick": index * 4, "durationTicks": 4} for index, pitch in enumerate((62, 66, 69))]
        # The same source-native ordering helper is included through a complete
        # real compiler, rather than a host callback that performs the check.
        from asterion.knowledge_music import _native_event_order
        _native_event_order(functions)
        result = self.invoke(Program(R(comparison=Call("authored.originality", I("/events"))), functions), {"events": candidate}, ["comparison"])["comparison"]
        self.assertFalse(result["clear"])
        self.assertEqual(result["matches"][0]["events"], 3)
        self.assertEqual(result["matches"][0]["source"], "authored-exact-source")
        self.assertEqual(result["perceptualOriginality"], "unverified")

    def test_artist_motif_development_rechecks_actual_target_harmonic_anchors(self):
        artist = authored_musical_factors()
        era = artist["eras"]["authored"]
        family = deepcopy(era["construction"]["motifFamilies"]["authored"])
        family["tessitura"] = [60, 72]
        functions = musical_math()
        motif_transform_functions(era, functions, "authored")
        motif = {"identity": "authored-motif", "events": [{"identity": "authored-note", "degree": 0, "pitch": 60, "role": "lead",
            "startTick": 0, "durationTicks": 4, "anchor": True, "articulation": "authored-held", "velocity": 0.5}]}
        harmony = [{"state": "tonic", "startTick": 0, "durationTicks": 4, "native": {"pitchClasses": [0, 4, 7]}}]
        body = R(candidates=Call("authored.develop", C(motif), C([{"weight": 1, "steps": [{"kind": "transpose", "degrees": 1}]}]),
            C(family), C(4), C(60), C(4), C(harmony), C(9), C(0.0)))
        result = self.invoke(Program(body, functions), {}, ["candidates"])
        self.assertEqual(result["candidates"], [])

    def test_artist_motif_search_skips_infeasible_rewrites_without_losing_valid_branches(self):
        era = authored_musical_factors()["eras"]["authored"]
        family = deepcopy(era["construction"]["motifFamilies"]["authored"])
        family["tessitura"] = [60, 72]
        functions = musical_math()
        motif_transform_functions(era, functions, "authored")
        motif = {"identity": "authored-motif", "events": [{
            "identity": "authored-note", "degree": 0, "pitch": 60, "role": "lead",
            "startTick": 0, "durationTicks": 4, "anchor": True,
            "articulation": "authored-held", "velocity": 0.5,
        }]}
        harmony = [{"state": "tonic", "startTick": 0, "durationTicks": 4,
                    "native": {"pitchClasses": [0, 4, 7]}}]
        choices = [
            {"weight": 100, "steps": [{"kind": "augment", "numerator": 1, "denominator": 3},
                                      {"kind": "retain"}]},
            {"weight": 100, "steps": [{"kind": "fragment", "indices": [1]}]},
            {"weight": 100, "steps": [{"kind": "closure", "indices": [0], "minimumDegree": 1, "maximumDegree": 1}]},
            {"weight": 1, "steps": [{"kind": "retain"}]},
        ]
        body = R(candidates=Call("authored.develop", C(motif), C(choices), C(family), C(4),
                                C(60), C(4), C(harmony), C(9), C(0.0)))
        candidates = self.invoke(Program(body, functions), {}, ["candidates"])["candidates"]
        self.assertEqual(len(candidates), 1)
        candidate = candidates[0]
        self.assertEqual(candidate["relation"]["transformation"], choices[-1])
        self.assertEqual(candidate["relation"]["source"], "authored-motif")
        self.assertEqual(candidate["events"][0]["pitch"], 60)
        self.assertEqual(candidate["events"][0]["durationTicks"], 4)

    def test_artist_owned_source_window_retains_absolute_phase_and_float64_samples(self):
        artist = authored_musical_factors()
        artist["identity"] = {"name": "Authored mathematical source"}
        instrument = artist["eras"]["authored"]["arrangement"]["instruments"]["authored-instrument"]
        instrument["articulationModels"] = {"authored-held": {"kind": "harmonic", "frequencyPolicy": "absolute-hz",
            "phasePolicy": "fixed", "partials": [{"frequency": 8.0, "amplitude": 1.0, "phaseRadians": 0.0,
                "decayPerSecond": 0.0, "risePerSecond": 0.0}], "channels": [{"gain": 1.0, "delaySeconds": 0.0}],
            "tailSeconds": 0.0, "envelope": {"domain": "seconds", "after": "zero", "knots": [{"time": 0.0, "gain": 1.0}, {"time": 0.25, "gain": 0.0}]},
            "velocityCurve": [{"time": 0.0, "gain": 0.0}, {"time": 1.0, "gain": 1.0}],
            "evidence": ["authored-sinusoidal-law"], "uncertainty": {"scope": "mathematical-regression-only"}}}
        performance = {"score": {"score": {"era": "authored", "arrangement": {"voices": [{"role": "lead", "slot": "lead", "instrument": "authored-instrument"}]}}},
            "realization": {"events": [{"id": "authored-note", "source": "lead", "start": {"numerator": 0, "denominator": 1},
                "duration": {"numerator": 1, "denominator": 4}, "nativeArtistEvent": {"pitch": 60, "velocity": 1.0, "articulation": "authored-held"}}]},
            "source": {"id": "lead"}, "sampleRate": 64, "sampleCount": 16, "seed": 1, "window": {"startFrame": 3, "frameCount": 4}}
        result = self.invoke(compile_artist_articulate(artist, self.profile_id), {"performance": performance}, ["waveform"], data={"artist": artist})["waveform"]
        self.assertEqual(result["signal"]["shape"], [1, 1, 4])
        self.assertEqual(result["signal"]["dtype"], "float64")
        self.assertEqual(result["clock"], {"sampleRate": 64, "sampleCount": 4, "startFrame": 3, "totalSampleCount": 16})
        for sample, frame in zip(result["signal"]["values"], range(3, 7)):
            expected = (1 - frame / 16) * math.sin(math.tau * 8 * frame / 64)
            self.assertAlmostEqual(sample, expected, places=14)
        self.assertFalse(result["canonicalMutation"])

    def test_artist_learns_different_source_instruments_for_sections_and_actually_renders_them(self):
        artist = authored_musical_factors()
        artist["identity"] = {"name": "Mathematical placement fixture"}
        era = artist["eras"]["authored"]
        arrangement = era["arrangement"]
        basic = arrangement["instruments"]["authored-instrument"]
        basic["articulationModels"] = {"authored-held": {"kind": "harmonic", "frequencyPolicy": "absolute-hz",
            "phasePolicy": "fixed", "partials": [{"frequency": 8.0, "amplitude": 1.0, "phaseRadians": 0.0,
                "decayPerSecond": 0.0, "risePerSecond": 0.0}], "channels": [{"gain": 1.0, "delaySeconds": 0.0}],
            "tailSeconds": 0.0, "envelope": {"domain": "seconds", "after": "zero", "knots": [{"time": 0.0, "gain": 1.0}, {"time": 0.25, "gain": 0.0}]},
            "velocityCurve": [{"time": 0.0, "gain": 0.0}, {"time": 1.0, "gain": 1.0}],
            "evidence": ["authored-frequency-fixture"], "uncertainty": {"scope": "mathematical-regression-only"}}}
        alternative = deepcopy(basic)
        alternative["maximumPolyphony"] = 1
        alternative["articulationModels"]["authored-held"]["partials"][0]["frequency"] = 16.0
        arrangement["instruments"]["alternate-instrument"] = alternative
        arrangement["slots"]["z-alternate"] = {**arrangement["slots"]["lead"], "instrument": "alternate-instrument", "channel": 0}
        arrangement["roles"]["lead"]["slots"].append("z-alternate")
        era["form"]["states"]["opening"] = {**era["form"]["states"]["return"], "next": ["return"]}
        era["form"]["startStates"] = ["opening"]

        def observed(work, partition):
            return {"source": "signed-placement-" + work, "audio": "original-track-" + work,
                "sourceWork": work, "session": "original-session-" + work, "partition": partition, "posteriorWeight": 1,
                "sections": [{"function": "opening", "instrumentPlacements": [
                    {"role":"lead", "slot":"lead", "instrument":"authored-instrument"}]},
                    {"function": "return", "instrumentPlacements": [
                    {"role":"lead", "slot":"z-alternate", "instrument":"alternate-instrument"}]}]}

        fits = [observed("a", "fit"), observed("b", "fit")]
        heldout = [observed("c", "selection")]
        fenced = lambda where: fit_section_placements(era, fits, where, budget=Budget(1 << 20, 1_000_000, 1 << 20))
        self.assertIsNone(fenced([]))
        bad = deepcopy(heldout)
        bad[0]["session"] = fits[0]["session"]
        with self.assertRaisesRegex(Exception, "recording sessions"):
            fenced(bad)
        arrangement["sectionPlacementLearning"] = fenced(heldout)
        score = self.invoke(compile_artist(artist), {"era":"authored","bars":2,"tonic":60,"ticksPerBeat":4,"seed":13},
            ["era","sections","events","ticksPerBeat","metre","arrangement","signalChains","seed","sourceFingerprints","acceptance"])
        lead = [event for event in score["events"] if event["role"] == "lead"]
        self.assertEqual([event["instrumentPlacement"]["instrument"] for event in lead],
                         ["authored-instrument", "alternate-instrument"])
        self.assertTrue(all(len({voice["slot"] for voice in row["voices"]}) == 4 for row in score["arrangement"]["sectionPlacements"]))
        actual = [{"id": event["identity"], "source": "lead", "nativeArtistEvent": event,
            "start": {"numerator": index, "denominator": 4 if index else 1},
            "duration": {"numerator": 1, "denominator": 4}} for index,event in enumerate(lead)]
        performance = {"score":{"score":score}, "realization":{"events":actual}, "source":{"id":"lead"},
            "sampleRate":64, "sampleCount":32, "seed":13}
        rendered = self.invoke(compile_artist_articulate(artist,self.profile_id),{"performance":performance},
            ["waveform"],data={"artist":artist})["waveform"]
        self.assertEqual([event["instrument"] for event in rendered["construction"]], ["authored-instrument", "alternate-instrument"])
        for sample, local, frequency in ((1,1,8),(17,1,16)):
            expected = 0.5 * (1 - local / 16) * math.sin(math.tau * frequency * local / 64)
            self.assertAlmostEqual(rendered["signal"]["values"][sample],expected)
        tampered = deepcopy(performance)
        tampered["realization"]["events"][1]["nativeArtistEvent"]["instrumentPlacement"]["instrument"] = "authored-instrument"
        with self.assertRaisesRegex(Exception, "actual-assigned-section-instrument"):
            self.invoke(compile_artist_articulate(artist,self.profile_id),{"performance":tampered},
                ["waveform"],data={"artist":artist})

    def test_staged_candidate_executes_its_changed_program_before_activation(self):
        old_program = Program(R(complete=C(True), valid=C(True), candidate=I("/candidate")))
        self.assembly.program("coherence", old_program, ordinary_contract("regression", "coherence", ["before", "candidate", "affected"], ["complete", "valid", "candidate"]))
        data = {"mandatoryReconciliation": ["coherence"],
            "taxonomy": {"families": {"authored-kind": {"role": "mathematical-regression"}}, "terms": {"authored-term": {"family": "authored-kind"}},
                "candidates": {"authored-entry": {"canonical": {"authored-kind": "authored-term"}, "authority": self.namespace}}}}
        path, trust = self.write_fixture(data)
        program_id = self.assembly.identity("program/coherence")
        with self.library.open(path, trustedKeys=trust, compute=True, budget=native_fixture_budget(), edit=True, signingKeyFile=str(self.key)) as session:
            original_revision = session.request({"method": "capabilities"})["revision"]
            old_result = session.request({"method": "nativeInvoke", "operation": "coherence", "inputs": {"before": {}, "candidate": {}, "affected": []}})["result"]
            self.assertTrue(old_result["valid"])
            patch = {"namespace": self.namespace, "expected_revision": original_revision,
                "targets": [{"kind": "objects", "id": program_id, "pointer": "/payload", "expected": old_program,
                    "replacement": Program(R(complete=C(True), valid=C(False), candidate=I("/candidate"))), "authority": self.namespace, "evidence": []}],
                "preconditions": [], "protected": {}, "reconciliation": ["coherence"], "effects": ["canonical"],
                "retention": "local-test-fixture", "interpreted_intent": "Authored regression: reject the candidate's actual changed validator"}
            with self.assertRaisesRegex(Exception, "changed native program failed its staged coherence"):
                session.request({"method": "nativeStagePatch", "patch": patch})
            self.assertEqual(session.request({"method": "capabilities"})["revision"], original_revision)
            current = session.request({"method": "nativeQuery", "operation": "get", "kind": "objects", "id": program_id,
                "revision": original_revision, "limit": 1})
            self.assertEqual(current["records"][0]["payload"], old_program)

    def test_native_production_admission_is_atomic_across_objects_and_artifacts(self):
        producer = Program(R(objects=I("/objects"), artifacts=I("/artifacts"), outputs=I("/outputs")))
        self.assembly.program("produce-regression", producer,
            ordinary_contract("regression", "produce", ["objects", "artifacts", "outputs"], ["objects", "artifacts", "outputs"]))
        object_id = self.assembly.identity("produced-object")
        invalid_id = self.assembly.identity("invalid-later-object")
        artifact_id = self.assembly.identity("produced-resource")
        valid = {"id": object_id, "kind": "Object", "type": "native:text", "authority": self.namespace,
            "payload": {"title": "Authored retained-state regression", "text": "abc", "state": "candidate"}}
        invalid = {"id": invalid_id, "kind": "Assertion", "type": "native:text", "payload": {"text": "invalid object kind"}}
        artifact = {"id": artifact_id, "bytes": {"nativeBytes": [97, 98, 99]}, "mime": "text/plain",
            "filename": "authored-retention-regression.txt", "sha256": "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            "construction": {"scope": "future-mathematical-regression"}}
        path, trust = self.write_fixture()
        with self.library.open(path, trustedKeys=trust, compute=True, budget=native_fixture_budget()) as session:
            revision = session.request({"method": "capabilities"})["revision"]

            def observed(identity):
                return session.request({"method": "nativeQuery", "operation": "get", "kind": "objects", "id": identity,
                    "revision": revision, "limit": 1})["records"]

            for identity in (object_id, invalid_id, artifact_id):
                self.assertEqual(observed(identity), [])
            with self.assertRaisesRegex(Exception, "actual produced native object"):
                session.request({"method": "derivativeInvoke", "operation": "produce-regression", "inputs": {
                    "objects": [valid, invalid], "artifacts": [], "outputs": [object_id]}})
            for identity in (object_id, invalid_id, artifact_id):
                self.assertEqual(observed(identity), [], "A later invalid object cannot leave an earlier output visible")
            with self.assertRaisesRegex(Exception, "duplicate output identity"):
                session.request({"method": "derivativeInvoke", "operation": "produce-regression", "inputs": {
                    "objects": [valid], "artifacts": [artifact, artifact], "outputs": [object_id, artifact_id]}})
            for identity in (object_id, invalid_id, artifact_id):
                self.assertEqual(observed(identity), [], "A rejected artifact set cannot leak a retained resource")
            accepted = session.request({"method": "derivativeInvoke", "operation": "produce-regression", "inputs": {
                "objects": [valid], "artifacts": [artifact], "outputs": [object_id, artifact_id]}})
            self.assertFalse(accepted["published"])
            self.assertEqual({row["object"] for row in accepted["outputs"]}, {object_id, artifact_id})
            for handle in accepted["outputs"]:
                self.assertEqual((handle["namespace"], handle["revision"]), (self.namespace, revision))
                self.assertIn("outputView", handle)
            self.assertEqual(observed(object_id)[0]["payload"]["text"], "abc")
            self.assertEqual(observed(artifact_id)[0]["payload"]["sha256"], artifact["sha256"])
            actual_bytes = session.request({"method": "nativeResourceRead", "id": artifact_id, "revision": revision, "start": 0, "end": 3})
            self.assertEqual(actual_bytes["bytes"], [97, 98, 99])
            self.assertEqual(session.request({"method": "capabilities"})["revision"], revision)

    def test_plain_byte_digest_is_distinct_from_typed_neutral_chunk_identity(self):
        result = self.invoke(Program(R(plain={"op": "bytes.sha256", "bytes": I("/bytes")},
            chunk={"op": "chunk.digest", "kind": C(6), "bytes": I("/bytes")})),
            {"bytes": {"nativeBytes": [97, 98, 99]}}, ["plain", "chunk"])
        self.assertEqual(result["plain"], "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        self.assertNotEqual(result["plain"], result["chunk"])

    def test_plain_byte_digest_rejects_non_octet_native_values(self):
        with self.assertRaises(Exception):
            self.invoke(Program(R(plain={"op": "bytes.sha256", "bytes": I("/bytes")})),
                {"bytes": {"nativeBytes": [97, 256, 99]}}, ["plain"])

    def test_owned_style_cage_reconnects_neighbors_and_preserves_a_protected_anchor(self):
        rule = {"kind": "morphology-cage", "dimension": 2, "frame": "authored-plane", "units": "px",
            "fidelityWeight": 1.0, "smoothnessWeight": 1.0, "constraintTolerance": 1e-10,
            "constraintRankTolerance": 1e-12, "bindingTolerance": 1e-12, "minimumOrientationRatio": 0.1,
            "pivotTolerance": 1e-12, "targets": [{"roles": ["movable"], "mode": "hard",
                "matrix": [[1, 0], [0, 1]], "offset": [1, 0], "reference": [0, 0]}]}
        native = {"frame": "authored-plane", "units": "px", "width": 8, "height": 8,
            "controlPoints": [{"id": "a", "position": [0, 0], "role": "fixed", "feature": "anchor"},
                {"id": "b", "position": [2, 0], "role": "movable"}, {"id": "c", "position": [0, 2], "role": "neighbor"}],
            "controlEdges": [{"a": "a", "b": "b", "weight": 1.0}, {"a": "b", "b": "c", "weight": 1.0}, {"a": "c", "b": "a", "weight": 1.0}],
            "orientationCells": [{"id": "cell", "controls": ["a", "b", "c"]}],
            "semanticAnchors": [{"id": "anchored-point", "feature": "anchor", "position": [0, 0], "binding": [{"control": "a", "weight": 1.0}]}],
            "paths": [{"id": "outline", "role": "outline", "points": [[0, 0], [2, 0], [0, 2]],
                "pointBindings": [[{"control": identity, "weight": 1.0}] for identity in ("a", "b", "c")]}]}
        original = deepcopy(native)
        result = self.invoke(compile_style({"rules": {"authored-cage": rule}}),
            {"native": native, "protectedFeatures": ["anchor"], "seed": None}, ["native", "protectedFeatures", "receiverModified"], nullable=("seed",))
        self.assertEqual(native, original)
        self.assertEqual(result["native"]["controlPoints"][0], native["controlPoints"][0])
        self.assertEqual(result["native"]["semanticAnchors"], native["semanticAnchors"])
        self.assertAlmostEqual(result["native"]["controlPoints"][1]["position"][0], 3.0, places=10)
        self.assertAlmostEqual(result["native"]["controlPoints"][2]["position"][0], 1 / 3, places=10)
        self.assertEqual(result["native"]["paths"][0]["points"], [point["position"] for point in result["native"]["controlPoints"]])
        self.assertFalse(result["receiverModified"])

    def test_native_contour_visibility_clips_the_complete_segment_behind_a_foreground_surface(self):
        functions = style_math(); contour_functions(functions, "authored-contour")
        camera = {"projection": "orthographic", "origin": [0, 0, 0], "forward": [0, 0, 1], "right": [1, 0, 0], "up": [0, 1, 0],
            "near": 0.125, "far": 8.0, "pixelsPerUnit": 1.0, "principalPoint": [0, 0]}
        faces = [{"original": "first", "vertices": [[-0.5, -1, 1], [0.5, -1, 1], [0.5, 1, 1]], "occludes": True},
                 {"original": "second", "vertices": [[-0.5, -1, 1], [0.5, 1, 1], [-0.5, 1, 1]], "occludes": True}]
        result = self.invoke(Program(Call("authored-contour.visible", I("/camera"), I("/segment"), I("/faces")), functions),
            {"camera": camera, "segment": {"a": [-2, 0, 2], "b": [2, 0, 2], "adjacent": []}, "faces": faces}, ["intervals", "occlusionIntervals"])
        self.assertEqual([(row["minimum"], row["maximum"]) for row in result["intervals"]], [(0.0, 0.375), (0.625, 1.0)])
        self.assertTrue(all(row["visible"] for row in result["intervals"]))

    def test_native_stroke_spline_and_interruption_keep_exact_protected_endpoints(self):
        rule = {"kind": "stroke", "widthInterpolation": "hermite", "widthKnots": [[0, 1, 0], [0.5, 2, 0], [1, 1, 0]],
            "color": "#112233", "interruptions": [{"start": 0.4, "end": 0.6}],
            "roughness": {"phasePolicy": "fixed", "harmonics": [{"cycles": 3, "amplitude": 0.2, "phase": 0.5}],
                "envelope": [[0, 1], [1, 1]], "interpolation": "linear", "maximumSpacingPixels": 1.0}}
        native = {"width": 16, "height": 8, "paths": [{"id": "curve", "role": "outline", "points": [[0, 0], [12, 0]], "protectedEndpoints": [0, 1]}]}
        result = self.invoke(compile_style({"rules": {"authored-stroke": rule}}),
            {"native": native, "protectedFeatures": [], "seed": 1}, ["native", "protectedFeatures", "receiverModified"])
        paths = result["native"]["paths"]
        self.assertEqual(len(paths), 2)
        self.assertEqual(paths[0]["points"][0], [0, 0]); self.assertEqual(paths[1]["points"][-1], [12, 0])
        self.assertAlmostEqual(paths[0]["sourceCorrespondence"]["samples"][-1]["coordinate"], 0.4)
        self.assertAlmostEqual(paths[1]["sourceCorrespondence"]["samples"][0]["coordinate"], 0.6)
        self.assertTrue(any(point[1] != 0 for path in paths for point in path["points"][1:-1]))
        self.assertTrue(all(len(path["points"]) == len(path["widths"]) for path in paths))

    def test_native_bezier_stroke_retains_controls_and_emits_one_unambiguous_width_path(self):
        controls = [{"op": "move", "point": [0, 0]},
            {"op": "cubic", "control1": [0, 2], "control2": [2, 2], "point": [2, 0]}]
        rule = {"kind": "stroke", "widthKnots": [[0, 0.25], [1, 0.75]], "color": "#22334480",
            "curveSampling": {"positionTolerance": 1e-4, "arcLengthTolerancePerCurve": 1e-4,
                "maximumSubdivisions": 4096, "maximumDepth": 24}}
        native = {"width": 4, "height": 4, "paths": [{"id": "actual-cubic", "commands": controls,
            "role": "outline", "protectedEndpoints": [0, 1]}]}
        result = self.invoke(compile_style({"rules": {"curve-width": rule}}),
            {"native": native, "protectedFeatures": [], "seed": None}, ["native", "protectedFeatures", "receiverModified"], nullable=("seed",))
        paths = result["native"]["paths"]
        self.assertEqual(len(paths), 1)
        path = paths[0]
        self.assertNotIn("commands", path)
        self.assertNotIn("d", path)
        self.assertEqual(len(path["points"]), len(path["widths"]))
        self.assertEqual(path["points"][0], [0, 0]); self.assertEqual(path["points"][-1], [2, 0])
        self.assertAlmostEqual(max(point[1] for point in path["points"]), 1.5, places=4)
        self.assertEqual(path["curveSource"]["projection"][0]["source"]["controls"], [[0, 0], [0, 2], [2, 2], [2, 0]])
        self.assertEqual(result["native"]["styleConstruction"][0]["sourcePaths"][0]["commands"], controls)
        self.assertTrue(path["curveSource"]["projection"][0]["originalCurveAuthority"])
        self.assertFalse(path["curveSource"]["projection"][0]["intervalCertified"])

    def test_native_affine_morphology_moves_actual_bezier_controls_without_flattening(self):
        rule = {"kind": "morphology-affine", "matrix": [[2, 0, 0, 3], [0, 0.5, 0, -1], [0, 0, 1, 0], [0, 0, 0, 1]]}
        commands = [{"op": "move", "point": [0, 0]},
            {"op": "quadratic", "control": [1, 4], "point": [2, 0]}, {"op": "close"}]
        native = {"width": 16, "height": 8, "paths": [{"id": "curve", "commands": commands}],
            "regions": [{"id": "region", "commands": commands, "fill": "#224466"}]}
        result = self.invoke(compile_style({"rules": {"authored-affine": rule}}),
            {"native": native, "protectedFeatures": [], "seed": None}, ["native", "protectedFeatures", "receiverModified"], nullable=("seed",))
        expected = [{"op": "move", "point": [3, -1]},
            {"op": "quadratic", "control": [5, 1], "point": [7, -1]}, {"op": "close"}]
        self.assertEqual(result["native"]["paths"][0]["commands"], expected)
        self.assertEqual(result["native"]["regions"][0]["commands"], expected)
        self.assertNotIn("points", result["native"]["paths"][0])
        self.assertEqual(result["native"]["styleConstruction"][0]["sourcePaths"][0]["commands"], commands)

    def test_native_bezier_projection_exhaustion_does_not_return_a_coarse_success(self):
        rule = {"kind": "stroke", "widthKnots": [[0, 1], [1, 1]], "color": "#112233",
            "curveSampling": {"positionTolerance": 1e-12, "arcLengthTolerancePerCurve": 1e-12,
                "maximumSubdivisions": 1, "maximumDepth": 24}}
        native = {"width": 4, "height": 4, "paths": [{"id": "curve", "commands": [
            {"op": "move", "point": [0, 0]}, {"op": "quadratic", "control": [1, 2], "point": [2, 0]}]}]}
        with self.assertRaises(Exception):
            self.invoke(compile_style({"rules": {"authored-curve": rule}}),
                {"native": native, "protectedFeatures": [], "seed": None}, ["native", "protectedFeatures", "receiverModified"], nullable=("seed",))

    def test_acquired_rule_tree_controls_the_same_native_role_predicate(self):
        fit = [{"sourceWork": f"fit-{index}", "applicable": bool(index % 2), "features": {"salience": float(index % 2)}} for index in range(8)]
        selection = [{"sourceWork": f"selection-{index}", "applicable": bool(index % 2), "features": {"salience": float(index % 2)}} for index in range(64)]
        tree, evidence = induce_rule_tree(fit, selection, {"salience": {"kind": "numeric", "path": "/salience"}},
            {"maximumDepth": 1, "maximumCandidates": 4, "minimumLeafWorks": 1, "probabilityPrior": 0.1,
             "leafDescriptionBits": 1.0, "splitDescriptionBits": 1.0, "acceptanceProbability": 0.5},
            budget=Budget(32 << 20, 1_000_000, 32 << 20))
        self.assertEqual(tree["kind"], "split")
        self.assertFalse(evidence["globalOptimality"])
        result = self.invoke(Program(R(accepted=Call("style.matches", C({"role": "outline", "salience": 1.0}), C({"roles": ["outline"], "decisionTree": tree})),
            omitted=Call("style.matches", C({"role": "outline", "salience": 0.0}), C({"roles": ["outline"], "decisionTree": tree})),
            unknown=Call("style.matches", C({"role": "outline"}), C({"roles": ["outline"], "decisionTree": tree}))), style_math()),
            {}, ["accepted", "omitted", "unknown"])
        self.assertTrue(result["accepted"])
        self.assertFalse(result["omitted"])
        self.assertFalse(result["unknown"])

    def test_whole_form_repair_leaves_the_failed_sample_and_explores_a_distinct_legal_form(self):
        # This is an exact search counterexample: the first actual sampled form
        # violates the authored material law, the other legal form satisfies it.
        # It is not a miniature Artist intelligence or a musical quality gate.
        from asterion.knowledge_providers import T, Len
        form = {"states": {name: {"functions": ["ending"], "durations": [1], "next": []} for name in ("a", "b")},
            "startStates": ["a", "b"], "endStates": ["a", "b"], "requiredFunctions": ["ending"], "sampling": "uniform-feasible"}
        era = {"form": form, "construction": {"search": {"beamWidth": 1,
            "formSearch": {"maximumBranches": 16, "maximumCandidates": 4, "maximumFrontierStates": 8,
                "beamWidths": [1, 2], "priorityTemperature": 0.0}}}}
        functions = musical_math()
        functions["authored.first-form"] = {"parameters": [], "body": compile_form("authored", form, functions)}
        valid = Q("ne", G(V("form"), "/sections/0/state"), G(Call("authored.first-form"), "/sections/0/state"))
        functions["authored.material-law"] = {"parameters": ["form", "seed", "capacity"], "body": R(found=valid,
            score=T(valid, R(sections=G(V("form"), "/sections"), mathematicalLaw=C("first-sampled-form-excluded")), C(None)),
            candidatesBeforeOriginality=T(valid, C(1), C(0)), candidatesAfterOriginality=T(valid, C(1), C(0)),
            reason=C("authored-native-search-counterexample"), globalMaterialInfeasibilityProved=C(False))}
        source = compile_whole_form_search("authored", era, functions, "authored.material-law")
        result = self.invoke(Program(source, functions), {"bars": 1, "tonic": 60, "ticksPerBeat": 4, "seed": 13},
            ["found", "score", "winningForm", "attempts", "candidates", "branches", "wholeFormGraphExhausted", "globalMaterialInfeasibilityProved",
             "resourceLimit", "frontier", "seenForms", "retainedFormStates", "sourcePolicy", "scope", "continuation"])
        self.assertTrue(result["found"])
        self.assertEqual(result["candidates"], 2)
        self.assertNotEqual(result["attempts"][0]["digest"], result["attempts"][1]["digest"])
        self.assertEqual([attempt["beamWidth"] for attempt in result["attempts"][0]["construction"]], [1, 2])
        self.assertTrue(all(not attempt["found"] for attempt in result["attempts"][0]["construction"]))
        self.assertEqual(result["score"]["sections"], result["winningForm"]["sections"])
        self.assertFalse(result["globalMaterialInfeasibilityProved"])
        self.assertIsNone(result["continuation"])


class StyleAcquisitionSourceTests(unittest.TestCase):
    """Later-phase numerical regressions; no source is fitted on import."""

    def policy(self):
        return {"maximumIterations": 128, "maximumActiveSetIterations": 64, "maximumConditionNumber": 1e10,
            "rankTolerance": 1e-12, "coefficientTolerance": 1e-10, "kktTolerance": 1e-9, "huberThreshold": 1.0, "lossTolerance": 1e-10}

    def test_source_balanced_huber_fit_retains_the_actual_outlier_residual(self):
        coefficients, fitted = robust_regression([[1.0]] * 5, [[1.0], [1.0], [1.0], [1.0], [100.0]], [1.0] * 5,
            [f"independent-work-{index}" for index in range(5)], [[[0.0, 10.0]]], [[1.0]], self.policy(),
            budget=Budget(32 << 20, 1_000_000, 32 << 20))
        self.assertAlmostEqual(coefficients[0][0], 1.25, places=8)
        self.assertLess(fitted["residuals"][-1][0], -98.0)
        self.assertFalse(fitted["independentArtisticAcceptance"])

    def test_actual_parameter_envelope_is_enforced_by_stationarity(self):
        coefficients, fitted = robust_regression([[-2.0], [-1.0], [1.0], [2.0]], [[-6.0], [-3.0], [3.0], [6.0]],
            [1.0] * 4, [f"work-{index}" for index in range(4)], [[[0.0, 2.0]]], [[1.0]], self.policy(),
            budget=Budget(32 << 20, 1_000_000, 32 << 20))
        self.assertEqual(coefficients, [[2.0]])
        self.assertEqual(fitted["activeSet"][0]["active"], [1])

    def test_style_acquisition_refuses_untouched_test_measurement_values(self):
        style = {"acquisitionPolicy": {"minimumFitWorks": 1, "minimumSelectionWorks": 1, "minimumUntouchedTestWorks": 1},
            "observations": [{"id": "sealed-entry", "sourceWork": "held-out-work", "partition": "test", "evidence": ["root"], "target": [1.0]}]}
        with self.assertRaisesRegex(Exception, "Untouched test works may expose only"):
            acquire_style_rules(style, [{"id": "root"}], budget=Budget(1 << 20, 1000, 1 << 20))


class MotionAcquisitionSourceTests(unittest.TestCase):
    """Actual later-phase numerical/evidence regressions, never demonstrations."""

    def test_native_creator_preserves_only_the_admitted_original_work_roster(self):
        from asterion.owned.contracts import Budget, OwnedFault
        from asterion.owned.portable_creator import _native_motion_original_groups
        budget=Budget(1<<20,1000,1<<20)
        fit=["owned-original-fit-work"]
        self.assertEqual(_native_motion_original_groups({"groups":fit},budget),{"groups":fit})
        self.assertEqual(_native_motion_original_groups({"groups":fit,"provenance":{"groups":fit}},budget),{"groups":fit})
        self.assertEqual(_native_motion_original_groups({"provenance":{"groups":fit}},budget),{})
        self.assertEqual(_native_motion_original_groups({"work_group":"unbound-hint"},budget),{})
        with self.assertRaisesRegex(OwnedFault,"differs from its retained provenance"):
            _native_motion_original_groups({"groups":fit,"provenance":{"groups":["held-out-work"]}},budget)
        with self.assertRaisesRegex(OwnedFault,"typed roster"):
            _native_motion_original_groups({"groups":"not-a-roster"},budget)

    def test_alignment_retains_real_monotone_path_and_cannot_bridge_missing_visibility(self):
        from asterion.knowledge_motion_acquisition import bounded_cycle_alignment
        def rows(values):
            return [{"value": [value], "sigma": [0.1], "visible": [True], "support": [{"observation": index, "weight": 1.0}]}
                for index, value in enumerate(values)]
        reference, observed = rows([0.0, 0.5, 1.0, 0.0]), rows([0.0, 0.0, 1.0, 0.0])
        policy = {"maximumRepeatedSteps": 1, "maximumCells": 1024, "maximumPhaseDeviation": 0.5, "minimumSharedDimensions": 1}
        result = bounded_cycle_alignment(reference, observed, policy, budget=Budget(2 << 20, 100000, 2 << 20))
        self.assertEqual(result["state"], "bounded-native-cycle-alignment")
        self.assertEqual(result["path"][0], [0, 0])
        self.assertEqual(result["path"][-1], [3, 3])
        self.assertTrue(all((b[0] - a[0], b[1] - a[1]) in ((0, 1), (1, 0), (1, 1)) for a, b in zip(result["path"], result["path"][1:])))
        invisible = deepcopy(observed)
        invisible[0]["visible"] = [False]
        rejected = bounded_cycle_alignment(reference, invisible, policy, budget=Budget(2 << 20, 100000, 2 << 20))
        self.assertEqual(rejected["state"], "out-of-domain")
        self.assertEqual(rejected["path"], [])

    def test_native_harmonic_acquisition_uses_masked_actual_coordinate_observations(self):
        from asterion.knowledge_motion_acquisition import fit_aligned_motion_basis
        rows = [{"phase": index / 32, "value": [1 + 2*math.sin(math.tau*index/32), -3 + 0.5*math.cos(2*math.tau*index/32)],
            "sigma": [0.1, 0.2], "visible": [index % 5 != 0, index % 7 != 0], "track": "authored-track",
            "sourceWork": "authored-independent-work", "condition": "authored-condition", "support": [{"observation": index, "weight": 1.0}]} for index in range(32)]
        policy = {"rankTolerance": 1e-12, "maximumConditionNumber": 1e8}
        result = fit_aligned_motion_basis(rows, {"kind": "harmonic", "order": 2, "regularization": 0.0}, policy,
            budget=Budget(16 << 20, 1000000, 16 << 20))
        self.assertEqual(result["state"], "native-coefficients-fitted")
        self.assertAlmostEqual(result["native"]["offset"][0], 1.0, places=10)
        self.assertAlmostEqual(result["native"]["harmonics"][0]["sin"][0], 2.0, places=10)
        self.assertAlmostEqual(result["native"]["harmonics"][1]["cos"][1], 0.5, places=10)
        self.assertEqual(result["heldoutAmplitudeMorphologyInteractionAndSeamAcceptance"], "required")
        for row in rows:
            row["phase"] = 0.0
        rank_failure = fit_aligned_motion_basis(rows, {"kind": "harmonic", "order": 2, "regularization": 100.0}, policy,
            budget=Budget(16 << 20, 1000000, 16 << 20))
        self.assertEqual(rank_failure["state"], "unidentified-native-field")
        self.assertNotIn("native", rank_failure)

    def test_period_inference_combines_actual_spectral_and_lag_support(self):
        from asterion.knowledge_motion_acquisition import _normalize_tracks, infer_motion_periods
        track = {"id": "authored-period-track", "source": {"record": "authored-native-mathematical-evidence"}, "sourceWork": "authored-work",
            "partition": "fit", "condition": "authored-clock", "representation": "native-2d", "frame": "art", "units": "px",
            "evidence": ["authored-source"], "maximumInterpolationGap": 0.1, "interpolationSigma": [0.01],
            "observations": [{"time": {"numerator": index, "denominator": 16}, "value": [math.sin(math.tau*index/32)], "sigma": 0.01,
                "status": "observed", "evidence": ["authored-source"]} for index in range(97)]}
        policy = {"maximumObservations": 128, "minimumTrackSamples": 16, "minimumPeriod": 1, "maximumPeriod": 4,
            "spectralBins": 7, "spectralOrder": 1, "maximumCandidates": 8, "minimumObservedCycles": 2,
            "spectralWeight": 1.0, "autocorrelationWeight": 1.0, "rankTolerance": 1e-12, "maximumConditionNumber": 1e8,
            "minimumSpectralVariance": 1e-12, "minimumLagPairs": 16, "minimumPeakSeparation": 0.01}
        budget = Budget(32 << 20, 10000000, 32 << 20)
        normalized = _normalize_tracks([track], policy, budget)
        result = infer_motion_periods(normalized, policy, budget=budget)
        best = result["candidates"][0]
        self.assertEqual(best["period"], {"numerator": 2, "denominator": 1})
        self.assertGreater(best["sources"][0]["spectral"]["score"], 0.99)
        self.assertGreater(best["sources"][0]["autocorrelation"]["score"], 0.99)
        self.assertTrue(best["sources"][0]["autocorrelation"]["support"][0]["sourceIndices"])

    def test_confounded_physical_force_and_response_remain_an_actual_nullspace(self):
        from asterion.knowledge_motion_acquisition import fit_motion_physical_parameters
        parameters = [{"id": identity, "units": "kg", "bounds": [0.1, 10.0], "initial": 1.0,
            "terms": [{"equation": 0, "signal": "acceleration", "component": 0, "signalUnits": "m/s2", "factor": 1.0}]}
            for identity in ("mass", "indistinguishable-mass")]
        observations = [{"kind": "observed", "condition": f"condition-{index}", "sourceWork": f"work-{index}", "source": {"id": index},
            "evidence": ["authored-measurement"], "frame": "world", "equationUnits": ["N"], "right": [2.0 * acceleration], "sigma": [0.1],
            "signals": {"acceleration": {"value": [acceleration], "units": "m/s2", "evidence": ["authored-derivative"]}}}
            for index, acceleration in enumerate((1.0, 2.0, 3.0))]
        result = fit_motion_physical_parameters(observations, {"parameters": parameters, "minimumIndependentObservedConditions": 2,
            "equationUnits": ["N"], "frame": "world"}, {"rankTolerance": 1e-12, "maximumConditionNumber": 1e8},
            budget=Budget(4 << 20, 1000000, 4 << 20))
        self.assertEqual(result["state"], "unidentified-physical-parameters")
        self.assertEqual(result["rank"], 1)
        self.assertEqual(len(result["nullspace"]), 1)
        self.assertAlmostEqual(sum(result["nullspace"][0]), 0.0, places=10)

    def test_simulation_cannot_supply_rank_and_heldout_calibration_cannot_fit_itself(self):
        from asterion.knowledge_motion_acquisition import fit_motion_physical_parameters, observe_heldout_motion_physics
        from asterion.owned.contracts import OwnedFault
        parameters = [{"id": role, "units": "kg" if role == "mass" else "N s/m", "bounds": [.1, 10.], "initial": 1.,
            "terms": [{"equation": 0, "signal": signal, "component": 0, "signalUnits": units, "factor": 1.}]}
            for role, signal, units in (("mass", "acceleration", "m/s2"), ("damping", "velocity", "m/s"))]
        model = {"parameters": parameters, "minimumIndependentObservedConditions": 2, "equationUnits": ["N"], "frame": "world"}
        def row(name, acceleration, velocity, right, kind="observed"):
            return {"id":name,"sourceWork":name,"source":{"id":name},"condition":name,"kind":kind,
                "frame":"world","equationUnits":["N"],"evidence":[name],"right":[right],"sigma":[.1],
                "signals":{"acceleration":{"value":[acceleration],"units":"m/s2","evidence":[name]},
                           "velocity":{"value":[velocity],"units":"m/s","evidence":[name]}}}
        fitting = [row("fit1", 1., 1., 3.), row("fit2", 2., 2., 6.), row("simulation", 0., 1., 1., "simulated")]
        budget = Budget(4 << 20, 1000000, 4 << 20)
        policy = {"rankTolerance": 1e-12, "maximumConditionNumber": 1e8, "maximumPhysicalSelectionResidualSigma": 1.}
        candidate = fit_motion_physical_parameters(fitting, model, policy, budget=budget)
        self.assertEqual(candidate["rank"], 1)
        self.assertEqual(candidate["state"], "unidentified-physical-parameters")
        frozen = {"model":model,"parameters":{"mass":{"value":2.},"damping":{"value":1.}}}
        actual = row("hold", 1., .5, 2.5)
        self.assertEqual(observe_heldout_motion_physics(frozen, fitting, [actual], policy, budget=budget)["state"],
                         "verified-heldout-force-equations")
        actual["right"] = [5.]
        self.assertEqual(observe_heldout_motion_physics(frozen, fitting, [actual], policy, budget=budget)["state"], "violating")
        actual["evidence"] = ["fit1"]
        with self.assertRaises(OwnedFault):
            observe_heldout_motion_physics(frozen, fitting, [actual], policy, budget=budget)

    def test_motion_measurement_cannot_claim_altered_values_or_open_untouched_test_work(self):
        from asterion.knowledge_motion_acquisition import grounded_motion_evidence
        record = {"id": "observed-region", "sourceWork": "source-work", "partition": "fit", "evidence": ["root"], "value": [1.0],
            "measurementProvenance": {"sourceRoot": "root", "nativeObject": "actual-measurement", "extractorRevision": "actual-extractor-pin"}}
        original = {key: value for key, value in record.items() if key not in ("partition", "measurementProvenance")}
        evidence = [{"id": "root", "nativeMeasurements": {"actual-measurement": {"schema": "asterion.motion-observation/1", "sourceWork": "source-work",
            "extractorRevision": "actual-extractor-pin", "sourceRoots": ["root"], "observation": original}}}]
        record["value"] = [2.0]
        with self.assertRaisesRegex(Exception, "Proposed Motion values differ"):
            grounded_motion_evidence([record], evidence, schema="asterion.motion-observation/1", context=None, budget=Budget(1 << 20, 1000, 1 << 20))
        record["partition"] = "test"
        with self.assertRaisesRegex(Exception, "Untouched test works expose only"):
            grounded_motion_evidence([record], evidence, schema="asterion.motion-observation/1", context=None, budget=Budget(1 << 20, 1000, 1 << 20))


    def test_motion_partitions_cannot_label_one_captured_original_as_two_works(self):
        from asterion.knowledge_motion_acquisition import grounded_motion_evidence
        record = {"id":"region","sourceWork":"fit-work","partition":"fit","evidence":["fit-alias"],"value":[1.],
            "measurementProvenance":{"sourceRoot":"fit-alias","nativeObject":"record","extractorRevision":"observer"}}
        observation = {key:value for key,value in record.items() if key not in ("partition","measurementProvenance")}
        evidence = [{"id":"fit-alias","sha256":"same-actual-original","nativeMeasurements":{"record":{
            "schema":"asterion.motion-observation/1","sourceWork":"fit-work","extractorRevision":"observer",
            "sourceRoots":["fit-alias"],"observation":observation}}},
            {"id":"test-alias","sha256":"same-actual-original"}]
        test = {"id":"heldout","sourceWork":"claimed-different-work","partition":"test","evidence":["test-alias"]}
        # Either the duplicate evidence identity is rejected during admission
        # or its conflicting partition is rejected at the independence gate.
        with self.assertRaisesRegex(OwnedFault, "One original capture cannot cross|One evidence identity addresses different actual sources"):
            grounded_motion_evidence([record,test], evidence, schema="asterion.motion-observation/1",
                                     context=None, budget=Budget(1 << 20, 1000, 1 << 20))


if __name__ == "__main__":
    unittest.main()
