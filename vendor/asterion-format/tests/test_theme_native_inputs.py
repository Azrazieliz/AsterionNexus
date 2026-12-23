"""Future Theme source/solve/inheritance regressions, intentionally unrun.

These are mathematical native fixtures. They do not create or certify a
populated production Theme, learned model, artistic example or acquired asset.
The execution phase must explicitly provide the actual compiled native library.
"""
from copy import deepcopy
import os
from pathlib import Path
import tempfile
import unittest
import uuid

from asterion.knowledge_providers import (
    Assembly, Program, C, V, I, G, R, Q, L, Call, At,
    ordinary_contract, resolve_theme, compile_theme,
)
from asterion.knowledge_scene import compile_solver, constraint_terms, scene_math, _live_light_policy
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.creator import WorkItem


def theme_authority():
    return {"shared": {"rules": {
        "interaction": {"obligation": "mandatory", "scope": "contact", "authority": "theme-owner",
            "roles": ["host"], "value": "shared-contact", "dependencies": [], "verification": "actual-contact",
            "parameters": {"minimum": 1.0, "maximum": 3.0},
            "variation": {"mode": "extend-role", "roles": ["visitor"],
                "parameters": {"minimum": {"mode": "range", "minimum": 1.0, "maximum": 2.0}}}}}},
        "systems": {"shared-system": {"interaction": "actual-contact"}},
        "relations": {"shared-contact": {"type": "contact", "ports": {"left": "host", "right": "support"}}},
        "versions": {"one": {"identity": {"title": "Authored role scope"}, "delta": {
            "refinements": {"interaction": {"roles": ["visitor"], "parameters": {"minimum": 2.0}}}}}}}


class ThemeInheritanceSourceTests(unittest.TestCase):
    def test_partial_refinement_keeps_shared_parameters_and_required_roles(self):
        result = resolve_theme(theme_authority())["one"]
        self.assertEqual(result["rules"]["interaction"]["roles"], ["host", "visitor"])
        self.assertEqual(result["rules"]["interaction"]["parameters"], {"minimum": 2.0, "maximum": 3.0})
        self.assertEqual(result["order"], ["interaction"])

    def test_local_system_and_relation_cannot_shadow_shared_authority(self):
        for field in ("systems", "relations"):
            theme = theme_authority()
            key = next(iter(theme[field]))
            theme["versions"]["one"][field] = {key: {"altered": True}}
            with self.assertRaises(OwnedFault) as raised:
                resolve_theme(theme)
            self.assertEqual(raised.exception.code, "shared_Theme_component_collision")

    def test_constraint_rejects_an_undeclared_native_source(self):
        specification = {"variables": {}, "nativeInputs": {}, "constraints": {"source": {
            "kind": "semantic-equality", "left": {"nativeInput": "missing"}, "right": {"value": "expected"}}}}
        with self.assertRaises(OwnedFault) as raised:
            compile_solver("unbound", specification, scene_math())
        self.assertEqual(raised.exception.code, "unbound_Theme_native_operand")


class NativeThemeInputTests(unittest.TestCase):
    _seed = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    _public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "The separately authorized execution phase must provide the actual built library.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.namespace = str(uuid.uuid4())
        self.key = self.root / "mathematical-signing-key"
        self.key.write_bytes(self._seed)
        self.item = WorkItem("authored-native-Theme-regression", "K07", "original", None, (), self.namespace,
            "local-mathematical-fixture", ("native-law-regression",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 7)
        self.assembly = Assembly(self.item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        self.profile = self.assembly.identity("asterion.profile")

    def invoke(self, program, *, data=None, inputs=None):
        inputs = inputs or {}
        dependencies = [{"table": kind, "id": identity} for kind, records in self.assembly.records.items() for identity in records]
        dependencies.append({"table": "objects", "id": self.profile})
        self.assembly.program("regression", program, ordinary_contract("regression", "Theme-law", list(inputs), ["result"]), dependencies=dependencies)
        fixture_data = {"taxonomy": {"families": {}, "terms": {}, "candidates": {}}, **(data or {})}
        self.assembly.object("asterion.profile", "asterion:profile", {"content": {}, "data": fixture_data, "operations": self.assembly.operations})
        native = self.assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": self.profile,
            "contract": ordinary_contract("regression", "profile", [], ["native"]), "policy": {},
            "closureRoots": [{"table": "objects", "id": self.profile}]}}
        path = self.root / "native-Theme-arithmetic.asterion"
        trust = {self.namespace: [self._public]}
        limits = {"work": 1_000_000_000, "read_bytes": 64 << 20, "memory_bytes": 512 << 20,
                  "output_bytes": 64 << 20, "depth": 128, "branches": 1_000_000}
        staged = self.library.stage_candidate({"construct": True, "edit": True,
            "path": str(self.root / "unpublished-target.asterion"), "stagingPath": str(path), "namespace": self.namespace,
            "profile": "K07", "signingKeyFile": str(self.key), "trustedKeys": trust,
            "records": native["records"], "chunks": native["chunks"], "exports": exports,
            "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": [], "budget": limits})
        self.assertFalse(staged["published"])
        with self.library.open(path, trustedKeys=trust, compute=True, budget=limits) as session:
            return session.request({"method": "nativeInvoke", "operation": "regression", "inputs": inputs, "budget": limits})["result"]["result"]

    def native_construction(self, *, status="supported", units="m", mode="object"):
        measurement = {"value": [2.0], "role": "contact-position", "nativeType": "native:point-1D",
            "units": units, "frame": "authored-world", "status": status,
            "evidence": ["authored-mathematical-measurement"], "uncertainty": None}
        if mode == "object":
            identity = self.assembly.object("measurement", "native:measurement", {"measurement": measurement})
            request = R(namespace=G(V("context"), "/namespace"), revision=G(V("context"), "/revision"), id=C(identity))
        else:
            self.assembly.program("measure-native", Program(R(measurement=C(measurement))),
                ordinary_contract("regression", "measure-native", [], ["measurement"]))
            request = R(namespace=G(V("context"), "/namespace"), revision=G(V("context"), "/revision"),
                operation=C(self.assembly.operation("measure-native")), inputs=C({}))
        binding = {"mode": mode, "request": request, "required": True, "dependencies": [],
            "meaning": {"role": "contact-position", "nativeType": "native:point-1D", "units": "m", "frame": "authored-world"},
            "paths": {field: "/measurement/" + field for field in measurement}, "acceptedStatuses": ["supported"],
            "shape": [1], "valueType": "number"}
        construction = {"nativeInputs": {"contact": binding},
            "variables": {"x": {"units": "m", "frame": "authored-world", "minimum": -3.0, "maximum": 3.0,
                "step": 0.01, "initial": C(0.0)}},
            "constraints": {"contact": {"kind": "vector-equality", "obligation": "mandatory", "authority": self.namespace,
                "scope": "authored-contact", "units": "m", "frame": "authored-world", "scale": 1.0, "tolerance": 1e-8, "weight": 1.0,
                "left": {"vector": [{"variable": "x"}]}, "right": {"nativeInput": "contact"}}},
            "solver": {"iterations": 24, "lineSearchSteps": 16, "damping": 1e-6, "stepTolerance": 1e-12},
            "materialize": R(position=V("values"))}
        functions = scene_math()
        compile_solver("measured-contact", construction, functions)
        source = {"op": "native.query", "request": R(operation=C("get"), kind=C("objects"), revision=C("self"), id=C(self.profile), limit=C(1))}
        return Program(L([("source", source)], R(result=Call("measured-contact/solve", C({"native": {}}),
            R(namespace=G(V("source"), "/namespace"), revision=G(V("source"), "/revision"))))), functions)

    def test_geometry_animation_theme_preserves_pinned_scene_and_does_not_repeat_the_solve(self):
        # Exercise only projection of an authenticated predecessor and negative
        # selectors. This is not a substitute for foreign K03 production.
        from asterion.owned.visual_knowledge_native import production_theme_functions, production_theme_controls
        slot,controls=production_theme_controls()
        self.assertEqual((slot["requiredProfile"],slot["requiredOperation"]),("K03","theme.construct"))
        self.assertEqual(controls["themeSelection"]["directRealizationChoices"],["conditioning"])
        design={"parts":[{"id":"frame","width":2.5,"unit":"m"}]}
        theme={"native":{"wind":[0.0,1.0,0.0]},"source":{"version":"autumn","revision":"r1"},
               "constraints":{"hardValid":True},"retainedBindings":{"surface":"frame"}}
        binding={"source":{"namespace":"owner","revision":"r1","operation":"theme.construct"},
                 "selection":{"version":"autumn"},"base":design,"theme":theme}
        plain={"nativeConstruction":design,"seed":5}
        changed={"themeSource":binding["source"],"themeSelection":{"version":"spring"}}
        selected=lambda request:Call("construction.resolve-theme",C(request),C(False),C(binding))
        apply=lambda request,prior:Call("construction.themed-input",C(request),prior)
        attempt=lambda body:{"op":"attempt","value":body}
        functions=production_theme_functions()
        # This is explicitly a pure retained-input check, not a fresh foreign
        # invocation. The sentinel fails if the retained path redispatches.
        functions["visual.knowledge.theme"]["body"]={"op":"assert","condition":C(False),
            "value":C(None),"code":"unexpected-fresh-theme-in-retained-check"}
        result=self.invoke(Program(R(result=R(
            noClip=apply(plain,Call("construction.resolve-theme",C(plain),C(True),C(None))),
            retained=apply(plain,selected(plain)),
            changed=attempt(selected(changed)),
            swapped=attempt(apply({"nativeConstruction":{"width":9}},C(binding))))),
            functions))
        self.assertEqual(result["noClip"],plain)
        self.assertEqual(result["retained"]["nativeConstruction"],{"base":design,"theme":theme})
        self.assertFalse(result["changed"]["accepted"])
        self.assertFalse(result["swapped"]["accepted"])

    def test_native_object_measurement_drives_actual_fitted_construction(self):
        result = self.invoke(self.native_construction())
        self.assertTrue(result["verification"]["hardValid"])
        self.assertAlmostEqual(result["native"]["position"][0], 2.0, places=7)
        self.assertTrue(result["nativeInputs"]["contact"]["available"])
        self.assertEqual(result["nativeInputs"]["contact"]["receipt"]["kind"], "native-object-read")

    def test_actual_owned_producer_is_invoked_before_the_pure_solve(self):
        result = self.invoke(self.native_construction(mode="invoke"))
        self.assertTrue(result["verification"]["hardValid"])
        self.assertAlmostEqual(result["parameters"]["x"], 2.0, places=7)
        self.assertTrue(result["nativeInputs"]["contact"]["receipt"])

    def test_unknown_native_measurement_cannot_be_substituted_by_a_success_value(self):
        result = self.invoke(self.native_construction(status="unknown"))
        self.assertEqual(result["state"], "unresolved-native-inputs")
        self.assertIsNone(result["native"])
        self.assertIsNone(result["verification"])
        self.assertEqual(result["missingInputs"], ["contact"])
        self.assertEqual(result["nativeInputs"]["contact"]["status"], "unknown")
        self.assertFalse(result["globalInfeasibilityProved"])

    def test_same_numeric_value_in_wrong_units_remains_unresolved(self):
        result = self.invoke(self.native_construction(units="cm"))
        self.assertEqual(result["state"], "unresolved-native-inputs")
        self.assertFalse(result["nativeInputs"]["contact"]["observations"]["semanticMatch"])
        self.assertIsNone(result["nativeInputs"]["contact"]["value"])

    def test_portable_theme_refinement_matches_shared_role_and_parameter_authority(self):
        theme = theme_authority()
        compiled = compile_theme(theme)
        result = self.invoke(Program(R(result=Call("theme_resolve", C(theme), C("one"))), compiled["functions"]))
        self.assertEqual(result, resolve_theme(theme)["one"])

    def test_resolved_owned_theme_rejects_empty_primary_display_but_permits_no_relations(self):
        theme = theme_authority()
        compiled = compile_theme(theme)
        view = {"content": {"theme.identity": ["identity-one"], "theme.representations": [],
            "theme.systems": ["system-one"], "theme.relations": [], "theme.versions": ["version-one"]}}
        invalid = deepcopy(view)
        view["content"]["theme.representations"] = ["plate-one"]
        guarded = lambda case: {"op": "attempt", "value": Call("theme.require_complete_view", C(case))}
        observed = self.invoke(Program(R(result=R(valid=guarded(view), invalid=guarded(invalid))), compiled["functions"]))
        self.assertTrue(observed["valid"]["accepted"])
        self.assertFalse(observed["invalid"]["accepted"])

    def test_preferred_light_edits_reach_actual_residual_without_rebinding_mandatory_rules(self):
        def rules(value, bound):
            return {"focal": {"obligation": "mandatory"}, "light": {
                "authority": "owned", "scope": "key-fill", "obligation": "preferred",
                "parameters": {"ratio": value}, "variation": {"mode": "range", "minimum": 2.0,
                    "maximum": bound, "parameters": {"ratio": {"mode": "range", "minimum": 2.0, "maximum": bound}}}}}
        lamp = {"kind": "light-ratio", "obligation": "preferred", "authority": "owned", "scope": "key-fill",
                "minimum": 3.5, "maximum": 3.5, "minimumFillLux": 0.1, "keyCandela": {"value": 3.0},
                "fillCandela": {"value": 1.0}, "keyPosition": {"value": [0., 0., 1.]},
                "fillPosition": {"value": [0., 0., 1.]}, "sample": {"value": [0., 0., 0.]},
                "normal": {"value": [0., 0., 1.]}}
        linked, targets, guard = _live_light_policy(rules(3.5, 4.), {"lamp": lamp}, {"light": ["lamp"]})
        residual = constraint_terms(lamp, [], ratio_target=At(targets, C(linked["lamp"])))
        def observe(current):
            return L([("resolved", C({"rules": current}))], R(valid=guard, measured=residual))
        removed = rules(3., 3.)
        del removed["focal"]
        result = self.invoke(Program(R(result=R(original=observe(rules(3.5, 4.)), local=observe(rules(3., 4.)),
            shared=observe(rules(3., 3.)), conflict=observe(rules(3.5, 3.)), lost=observe(removed),
            expanded=observe(rules(3., 5.)))), scene_math()))
        self.assertEqual(result["original"], {"valid": True, "measured": [0.5, 0., 0.]})
        for case in ("local", "shared"):
            self.assertEqual(result[case], {"valid": True, "measured": [0., 0., 0.]})
        for case in ("conflict", "lost", "expanded"):
            self.assertFalse(result[case]["valid"])

    def test_projected_theme_framing_moves_camera_for_unfamiliar_geometry(self):
        from asterion.knowledge_scene import _live_scene_policies

        def vertices(x, y):
            return [[i*x, j*y, z] for i in (-1, 1) for j in (-1, 1) for z in (0., .3)]

        def camera(depth):
            return {"vector": [{"value": [1.,0.,0.,0.]}, {"value": [0.,1.,0.,0.]},
                {"vector": [{"value": 0.}, {"value": 0.}, {"value": 1.}, depth]}]}

        def bounds(subject):
            return {"kind": "projected-bounds", "obligation": "mandatory", "authority": self.namespace,
                "scope": "camera-window", "components": [
                    {"units": units, "frame": "camera", "scale": 1., "tolerance": 1e-6, "weight": 1.}
                    for units in ["screen"]*6 + ["near-plane-ratio"]],
                "window": [-1.,1.,-1.,1.], "minimumSpan": [.1,.1], "frameInset": .05,
                "minimumDepth": .1, "depthSign": 1, "camera": camera({"variable": "distance"}), "vertices": subject}

        original = {"obligation": "mandatory", "authority": self.namespace, "scope": "camera-window",
                    "parameters": {"frameInset": .05},
                    "variation": {"parameters": {"frameInset": {"mode": "range", "minimum": 0., "maximum": .3}}}}
        constraint = bounds({"expression": G(V("context"), "/vertices")})
        specification = {"variables": {"distance": {"units": "m", "frame": "camera",
                "initial": C(1.), "minimum": .1, "maximum": 8., "step": 1e-5}},
            "constraints": {"whole-subject": constraint},
            "materialize": R(distance=At(V("values"), C(0)), vertices=G(V("context"), "/vertices")),
            "solver": {"iterations": 10, "lineSearchSteps": 4, "damping": 1e-7, "stepTolerance": 1e-10}}
        functions = scene_math()
        live, targets, guard = _live_scene_policies({"keep": original}, specification["constraints"], {"keep": ["whole-subject"]})
        compile_solver("full-subject", specification, functions, live_framing=live["frameInset"])
        def solve(x, y, inset, cap=.3):
            revised = deepcopy(original)
            revised["parameters"]["frameInset"] = inset
            revised["variation"]["parameters"]["frameInset"]["maximum"] = cap
            return L([("resolved", C({"rules":{"keep": revised}}))],
                R(admitted=guard, constructed=Call("full-subject/solve", R(native=C({}), frameInsets=targets["frameInset"]),
                    C({"vertices": vertices(x, y)}))))
        invalid = bounds({"value": vertices(.15, .12)})
        invalid["camera"] = camera({"value": -.15})
        report = self.invoke(Program(R(result=R(tall=solve(.26, .95, .15), wide=solve(1.3, .31, .15),
            local=solve(1.3, .31, .05), expanded=solve(.26, .95, .15, .35),
            behind=constraint_terms(invalid, []))), functions))

        for label, inset in (("tall", .15),("wide", .15),("local", .05)):
            self.assertTrue(report[label]["admitted"])
            actual = report[label]["constructed"]
            self.assertTrue(actual["verification"]["hardValid"])
            native = actual["native"]
            # Reproject the emitted native construction independently of the
            # solver's residuals. Screen bounds use both faces, not a center.
            projected = [(x/(z+native["distance"]), y/(z+native["distance"])) for x,y,z in native["vertices"]]
            self.assertLessEqual(max(abs(v) for p in projected for v in p), 1-2*inset+1e-6)
            self.assertGreater(native["distance"], 1.)
            self.assertGreaterEqual(min(z+native["distance"] for _,_,z in native["vertices"]), .1)
        self.assertGreater(report["wide"]["constructed"]["native"]["distance"],
                           report["local"]["constructed"]["native"]["distance"])
        self.assertFalse(report["expanded"]["admitted"])
        self.assertGreater(report["behind"][6], 1.)

    def test_theme_applicability_comes_from_reopened_evidence_not_caller_context(self):
        switch = {"nativeInput":"contact-applies", "equals":True}
        objects = {}
        for name, value, status in (("applicable",True,"supported"), ("inapplicable",False,"supported"), ("unknown",False,"unknown")):
            objects[name] = self.assembly.object("measurement/"+name,"native:measurement",{
                "value":value,"status":status,"evidence":["retained-contact-observation"],
                "role":"contact-applicability","nativeType":"case:boolean","units":"1","frame":"world"})
        binding = {"mode":"object","request":R(id=G(V("context"),"/object"),namespace=G(V("context"),"/namespace"),
                revision=G(V("context"),"/revision")),
            "meaning":{"role":"contact-applicability","nativeType":"case:boolean","units":"1","frame":"world"},
            "paths":{x:"/"+x for x in ("value","status","evidence","role","nativeType","units","frame")},
            "acceptedStatuses":["supported"],"shape":[],"valueType":"boolean"}
        measurements = {"units":"m","frame":"world","scale":1.,"tolerance":1e-7,"weight":1.}
        specification = {"nativeInputs":{"contact-applies":binding},
            "variables":{"x":{"units":"m","frame":"world","initial":C(0.),"minimum":0.,"maximum":3.,"step":1e-5}},
            "constraints":{"contact":{"kind":"contact","left":{"vector":[{"variable":"x"}]},"right":{"value":[2.]},
                "scope":"observed support","authority":self.namespace,"obligation":"mandatory","components":[measurements],
                "activation":switch}},
            "solver":{"iterations":8,"lineSearchSteps":4,"damping":1e-7,"stepTolerance":1e-12},
            "materialize":R(position=V("values"))}
        functions = scene_math()
        compile_solver("themed-contact", specification, functions,
            activation_rules={"environment":{"activation":switch}, "engage":{"activation":switch,"dependencies":["environment"]}})
        compile_solver("missing-support", specification, functions,
            activation_rules={"environment":{"activation":switch}, "engage":{"dependencies":["environment"]}})
        root={"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),id=C(self.profile),limit=C(1))}
        def case(name, operation="themed-contact"):
            # Inactive and unknown cases carry the same misleading caller
            # flag. Only the authoritative original can select this branch.
            return Call(operation+"/solve", C({"native":{}}), R(object=C(objects[name]),contactApplies=C(True),
                namespace=G(V("root"),"/namespace"),revision=G(V("root"),"/revision")))
        report=self.invoke(Program(L([("root",root)],R(result=R(active=case("applicable"),
            inactive=case("inapplicable"), unknown=case("unknown"), invalid=case("inapplicable", "missing-support")))),functions))
        self.assertAlmostEqual(report["active"]["native"]["position"][0],2.,places=7)
        self.assertTrue(report["active"]["verification"]["rows"][0]["applicable"])
        self.assertEqual(report["inactive"]["native"]["position"],[0.])
        self.assertFalse(report["inactive"]["verification"]["rows"][0]["applicable"])
        self.assertEqual(report["unknown"]["state"],"unresolved-native-inputs")
        self.assertEqual(report["invalid"]["state"],"unresolved-continuous-construction")
        self.assertIsNone(report["invalid"]["native"])

    def test_native_2D_window_and_semantic_distinction_are_actual_predicates(self):
        functions = scene_math()
        window = constraint_terms({"kind": "screen-window", "window": [-1.0, 1.0, -2.0, 2.0], "point": {"value": [2.0, 0.0]}}, [])
        distinct = constraint_terms({"kind": "semantic-distinct", "obligation": "mandatory", "values": {"value": ["same", "same"]}}, [])
        result = self.invoke(Program(R(result=R(window=window, distinct=distinct)), functions))
        self.assertEqual(result, {"window": [0.0, 1.0, 0.0, 0.0], "distinct": [1.0]})


if __name__ == "__main__":
    unittest.main()
