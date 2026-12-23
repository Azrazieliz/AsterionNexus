"""Deferred authored geometry counterexamples for the actual native closures.

These fixtures are source, not observations, acquired competence, or acceptance
evidence. They require a separately authorized native build and are not run in
the Checkpoint 19 code-only phase. No sample media is created by this module.
"""
from copy import deepcopy
import math
import os
from pathlib import Path
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem
from asterion.knowledge_providers import Assembly, C, I, R, Call, Program, ordinary_contract
from asterion.knowledge_geometry import compile_character_pose
from asterion.knowledge_projection import compile_character_project_graph, projection_policy
from asterion.knowledge_articulated_projection import MODEL, articulated_functions


def policy():
    return {"model": MODEL, "independent": True, "revision": "authored-numerical-fixture-only",
        "evidence": ["authored-mathematical-counterexample"], "minimum_fit_anchors": 6,
        "minimum_heldout_anchors": 2, "holdout_stride": 5, "maximum_anchors": 128,
        "maximum_source_vertices": 128, "maximum_source_triangles": 128, "maximum_parameters": 8,
        "maximum_starts": 1, "maximum_sweeps": 24, "initial_step_fraction": .25,
        "minimum_step_fraction": 1e-5, "step_reduction": .5, "minimum_improvement": 1e-8,
        "maximum_fit_rms_sigma": .02, "maximum_heldout_rms_sigma": .02, "huber_sigma": 3.,
        "self_occlusion_penalty": 100., "minimum_camera_determinant": 1e-8,
        "ray_endpoint_fraction": 1e-8, "ambiguity_loss_tolerance": 1e-6,
        "minimum_solution_separation_fraction": .01,
        "camera": {"minimumFitAnchors": 6, "minimumDepth": 1e-8, "iterations": 4,
            "huberSigma": 3., "eigenSweeps": 96, "eigenTolerance": 1e-13, "rankTolerance": 1e-10}}


def articulation():
    return {"quaternionLinearThreshold": 1e-10, "barycentricSumTolerance": 1e-10,
        "rules": {"authored-child-hinge": {"representation": "authored-model", "node": 1,
            "authority": "authored-rig", "scope": "authored-mathematical-joint", "evidence": ["authored"],
            "kind": "hinge", "axis": [0., 0., 1.], "restQuaternion": [0., 0., 0., 1.],
            "minimumRadians": -.8, "maximumRadians": .8, "swingTolerance": 1e-10}}}


def node(index, mesh, children=(), translation=(0., 0., 0.)):
    return {"index": index, "name": "authored-node-" + str(index), "children": list(children), "mesh": mesh,
        "skin": None, "weights": None, "camera": None, "translation": list(translation),
        "rotation": [0., 0., 0., 1.], "scale": [1., 1., 1.], "matrixLayout": "column-major",
        "matrix": [[1., 0., 0., 0.], [0., 1., 0., 0.], [0., 0., 1., 0.], [*translation, 1.]]}


def primitive(mesh, vertices):
    return {"mesh": mesh, "primitive": 0, "vertices": vertices, "indices": [0, 1, 2],
        "normals": None, "tangents": None, "uv": None, "texcoords": {}, "colors": {},
        "jointSets": {}, "weightSets": {}, "morphTargets": [], "morphWeights": None,
        "mode": "Triangles", "material": 0}


def fixture(angle=.4):
    geometry = {"frame": "authored-world", "parts": [
        primitive(0, [[-.5, -.5, 2.], [.5, -.5, 2.], [0., .5, 2.]]),
        primitive(1, [[0., 0., 2.4], [.5, 0., 2.4], [0., .3, 2.4]])],
        "nodes": [node(0, 0, [1]), node(1, 1, translation=(.2, 0., 0.))],
        "skins": [], "animations": [], "images": [], "sourceSha256": "authored-numerical-source",
        "document": {"scene": 0, "scenes": [{"nodes": [0]}], "materials": [{"alphaMode": "OPAQUE"}]}}
    graph, observed, correspondences = {}, {}, []
    # These are semantic joint/local-frame anchors. Visibility of independently
    # authored surface locators is exercised by separate ray counterexamples.
    points = [(n, [x, y, z]) for n in (0, 1) for x in (-.4, 0., .4) for y in (-.4, 0., .4) for z in (2., 3.)]
    for index, (n, point) in enumerate(points):
        identity = "authored-feature-" + str(index)
        world = point if n == 0 else [math.cos(angle)*point[0]-math.sin(angle)*point[1]+.2,
            math.sin(angle)*point[0]+math.cos(angle)*point[1], point[2]]
        xy = [.5+world[0]/world[2], .5+world[1]/world[2]]
        graph[identity] = {"role": identity, "type": "authored-spatial-anchor", "side": "authored", "quantities": {}}
        correspondences.append({"feature": identity, "representation": "authored-model", "evidence": ["authored-local-frame"],
            "locator": {"kind": "node-point", "node": n, "point": point}})
        observed[identity] = {**graph[identity], "quantities": {"axis-" + str(axis): {
            "value": xy[axis], "uncertainty": .01, "units": "normalized-image", "frame": "authored-image",
            "source": "authored-image", "status": "observed-inferred",
            "support": {"path": ["landmarks", index, "position", axis]}} for axis in (0, 1)}}
    character = {"representations": {"model": "authored-model"}, "graph": {"nodes": graph, "relations": {}},
        "correspondences": correspondences, "articulation": articulation()}
    return geometry, character, {"source": "authored-image", "nodes": observed, "relations": {}}


class NativeArticulatedProjection(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "An explicitly authorized source build is required; a missing engine is not a pass.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.namespace = str(uuid.uuid4())
        self.key = self.root / "authored-signing-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust = {self.namespace: ["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def evaluate(self, expression=None, inputs=None, *, source=None, character=None):
        item = WorkItem("authored-projection-regression", "K01", "original", None, (), self.namespace,
            "authored-counterexample", ("authored-mathematics",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 1)
        assembly = Assembly(item, Budget(512 << 20, 10_000_000_000, 512 << 20), self.namespace)
        profile = assembly.identity("asterion.profile")
        dependencies = []
        if expression is None:
            geometry = assembly.program("geometry", Program(R(mesh=I("/mesh"), native=C(source),
                source=C({"revision": "authored-original", "sha256": "authored-fixture"}), semanticBindings=C([]), canonicalMutation=C(False))),
                ordinary_contract("character", "geometry", ["mesh"], ["mesh", "native", "source", "semanticBindings", "canonicalMutation"]))
            dependencies = [{"table": "objects", "id": profile}, {"table": "mechanisms", "id": geometry}]
            pose = assembly.program("pose", compile_character_pose(profile, geometry, articulation()),
                ordinary_contract("character", "pose", ["mesh", "pose"], ["mesh", "valid", "native", "anchors", "verification", "source", "scope", "canonicalMutation"]),
                dependencies=dependencies)
            program = compile_character_project_graph(profile, geometry, pose, articulation())
            outputs = ["graph", "projection"]
            dependencies = [*dependencies, {"table": "mechanisms", "id": pose}]
        else:
            program, outputs = Program(R(result=expression), articulated_functions(articulation())), ["result"]
        assembly.program("regression", program, ordinary_contract("regression", "articulated", (inputs or {}).keys(), outputs), dependencies=dependencies)
        assembly.object("asterion.profile", "asterion:profile", {"content": {}, "data": {"character": character or {}}, "operations": assembly.operations})
        native = assembly.finish()
        path = self.root / (str(uuid.uuid4()) + ".asterion")
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace, "profile": "K01",
            "signingKeyFile": str(self.key), "trustedKeys": self.trust, "records": native["records"], "chunks": native["chunks"],
            "exports": native["exports"], "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        with self.library.open(path, trustedKeys=self.trust, compute=True) as session:
            before = session.request({"method": "nativeQuery", "operation": "get", "kind": "objects", "id": profile})
            result = session.request({"method": "nativeInvoke", "operation": "regression", "inputs": inputs or {},
                "budget": {"work": 10_000_000_000, "read_bytes": 64 << 20, "memory_bytes": 512 << 20,
                    "output_bytes": 32 << 20, "depth": 256, "branches": 10_000_000}})["result"]
            after = session.request({"method": "nativeQuery", "operation": "get", "kind": "objects", "id": profile})
            self.assertEqual(before["revision"], after["revision"])
            self.assertEqual(before["records"], after["records"])
            return result

    def project(self, observed=None, selected_policy=None):
        source, character, original = fixture()
        return self.evaluate(inputs={"observed": observed or original, "policy": selected_policy or policy()}, source=source, character=character)

    def test_actual_joint_pose_is_fitted_with_fixed_native_identity_and_unused_holdouts(self):
        source, character, _ = fixture()
        before = deepcopy((source, character))
        result = self.project()
        projection = result["projection"]
        self.assertEqual(projection["state"], "heldout-projection")
        self.assertAlmostEqual(projection["parameters"][0], .4, places=3)
        self.assertTrue(projection["intrinsic"]["valid"])
        self.assertTrue(projection["articulationApplied"])
        self.assertFalse(projection["heldoutUsedForSelection"])
        self.assertFalse(projection["canonicalWrite"])
        self.assertEqual((source, character), before)
        for row in projection["fitCorrespondences"]:
            node_ = result["graph"]["nodes"][row["canonical"]]
            for key in row["image"]["keys"]:
                self.assertEqual(node_["quantities"][key]["status"], "unsupported")

    def test_changing_only_heldout_coordinates_cannot_change_camera_or_joint_search(self):
        _, _, observations = fixture()
        first = self.project(observations)
        changed = deepcopy(observations)
        for row in changed["nodes"].values():
            for quantity in row["quantities"].values():
                if quantity["support"]["path"][1] % policy()["holdout_stride"] == 0:
                    quantity["value"] += .12
        second = self.project(changed)
        self.assertEqual(first["projection"]["parameters"], second["projection"]["parameters"])
        self.assertEqual(first["projection"]["camera"], second["projection"]["camera"])
        self.assertFalse(second["projection"]["independentlyEvaluated"])
        self.assertGreater(second["projection"]["heldoutRmsSigma"], policy()["maximum_heldout_rms_sigma"])

    def test_truncated_search_does_not_authorize_projected_matching_quantities(self):
        selected = policy()
        selected["maximum_sweeps"] = 1
        result = self.project(selected_policy=selected)
        self.assertEqual(result["projection"]["state"], "partial-articulated-fit")
        self.assertFalse(result["projection"]["independentlyEvaluated"])
        self.assertFalse(any(q["status"] == "projected-inferred" for node_ in result["graph"]["nodes"].values() for q in node_["quantities"].values()))

    def visibility(self, alpha="OPAQUE", offset=0.):
        anchor = {"observed": "actual-point", "canonical": "actual-anchor", "image": {"index": 0, "keys": ["x", "y"], "point": [.5, .5], "sigma": [.01, .01]},
            "anchor": {"feature": "actual-anchor", "position": [0., 0., 2.], "source": {"locator": {
                "kind": "mesh-vertex", "node": 0, "mesh": 0, "primitive": 0, "vertex": 0}}}}
        target = {"node": 0, "mesh": 0, "primitive": 0, "material": 0, "vertices": [[0., 0., 2.], [.3, 0., 2.], [0., .3, 2.]], "faces": [[0, 1, 2]]}
        blocker = {"node": 1, "mesh": 1, "primitive": 0, "material": 1,
            "vertices": [[offset-.3, -.3, 1.], [offset+.3, -.3, 1.], [offset, .3, 1.]], "faces": [[0, 1, 2]]}
        posed = {"raw": False, "native": {"parts": [target, blocker], "document": {"materials": [{"alphaMode": "OPAQUE"}, {"alphaMode": alpha}]}}}
        matrix = [[1., 0., .5, 0.], [0., 1., .5, 0.], [0., 0., 1., 0.]]
        return self.evaluate(Call("articulated.visible", C([anchor]), C(matrix), C(posed), C(policy())))["result"][0]

    def test_actual_intervening_triangle_controls_visibility_with_exact_incident_exclusion(self):
        blocked = self.visibility()
        self.assertEqual(blocked["visibility"], "self-occluded")
        self.assertEqual(blocked["occlusion"]["opaqueHit"]["triangle"]["node"], 1)
        self.assertEqual(blocked["occlusion"]["ray"]["exclude"], [{"node": 0, "mesh": 0, "primitive": 0, "triangle": 0}])
        clear = self.visibility(offset=10.)
        self.assertEqual(clear["visibility"], "geometrically-unoccluded")
        self.assertIsNone(clear["occlusion"]["opaqueHit"])
        self.assertFalse(clear["occlusion"]["externalSceneVisibilityEstablished"])

    def test_alpha_mask_or_blend_is_not_invented_opaque_occlusion(self):
        for alpha in ("MASK", "BLEND"):
            observed = self.visibility(alpha)
            self.assertEqual(observed["visibility"], "uncertain-material-occlusion")
            self.assertIsNone(observed["occlusion"]["opaqueHit"])
            self.assertIsNotNone(observed["occlusion"]["uncertainMaterialHit"])

    def test_singular_projective_center_stays_unresolved(self):
        value = self.evaluate(Call("articulated.camera-center", C([[1., 0., 0., 0.], [0., 1., 0., 0.], [0., 0., 0., 1.]]), C(policy())))
        self.assertIsNone(value["result"])


class ProjectionPolicySource(unittest.TestCase):
    def test_no_default_or_claimed_independent_calibration_is_invented(self):
        self.assertEqual(projection_policy(policy()), policy())
        for field in ("maximum_sweeps", "minimum_step_fraction", "self_occlusion_penalty"):
            altered = policy()
            altered[field] = 0
            with self.assertRaises(OwnedFault):
                projection_policy(altered)
