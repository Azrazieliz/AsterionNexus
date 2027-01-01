"""Future native Laboratory/continuation regressions; intentionally unexecuted.

These authored arithmetic constraints establish no artistic competence and use
no acquired corpus or model. They exercise the real signed file, portable VM,
native task journal, source authority, actual artifact bytes and restart paths.
Only the separately authorized execution phase may construct/run these fixtures.
"""
from copy import deepcopy
from hashlib import sha256
import os
from pathlib import Path
import tempfile
import unittest
import uuid

from asterion.knowledge_providers import (
    Assembly, Program, C, V, I, G, A, Q, R, L, T, At, List, Map, Filter,
    Len, Merge, Both, Fold, ordinary_contract, compile_selection, compile_controls,
    compile_methodology_validation, compile_methodology_integration, compile_methodology_population,
)
from asterion.knowledge_methodology import compile_role_fitting, compile_fitted_constructor
from asterion.knowledge_methodology_concepts import compile_concept_materialization, compile_specialist_constructor
from asterion.knowledge_laboratory import compile_laboratory, TASK_INPUTS, TASK_OUTPUTS, ROLE_OUTPUTS
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem


INTEGRATION_OUTPUTS = ["valid", "effects", "mixedInteraction", "jointWitness", "counterfactuals", "incompleteCounterfactuals",
    "allSubsetsResolved", "counterfactualIntegrity", "properSubsetExclusions", "independentArtisticEvaluation"]


class MethodologyLaboratoryTests(unittest.TestCase):
    # Public Ed25519 test-vector material, exclusively for future local fixtures.
    _seed = bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    _public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "The authorized execution phase must provide the actual compiled native library; no missing execution is a pass.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.namespace = str(uuid.uuid4())
        self.key = self.root / "mathematical-signing-key"
        self.key.write_bytes(self._seed)
        self.trust = {self.namespace: [self._public]}
        self.limits = {"work": 100_000_000, "read_bytes": 512 << 20, "output_bytes": 32 << 20,
            "memory_bytes": 256 << 20, "depth": 128, "branches": 1_000_000}
        self.resources = {"work": 80_000_000, "read_bytes": 256 << 20, "output_bytes": 16 << 20,
            "memory_bytes": 256 << 20, "wall_nanos": 120_000_000_000, "cpu_nanos": 120_000_000_000}

    def fixture(self, *, role_search=False, repair=False, assignments=8, materialize=False, reject_leaf=False, direct=False, semantic_probe=False):
        profile_code = "K02" if direct else "K07"
        item = WorkItem("authored-Laboratory-regression", profile_code, "original", None, (), self.namespace,
            "local-mathematical-fixture", ("native-law-regression",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 7)
        assembly = Assembly(item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        profile = assembly.identity("asterion.profile")
        laboratory = assembly.identity("mechanism/methodology.produce-task")
        independent = direct == "population"
        concepts = ["A","B","C"] if independent else [f"selected-{i}" for i in range(72)] if direct else ["A", "B"]
        taxonomy = {"roots": ["root"], "nodes": {"root": {"name": "Authored finite domain", "children": [], "leaves": concepts}},
            "entries": {name: {"id": name, "name": name, "fragment": {"role": name}, "constructionOperations": ["methodology.construct"]} for name in concepts}}
        validation = Q("eq", Len(Filter(G(I("/context"), "/bindings"),
            Q("in", G(V("item"), "/identity"), G(I("/native"), "/roles")))), Len(G(I("/context"), "/bindings")))
        methodology = {"authority": self.namespace, "taxonomy": taxonomy, "controls": {},
            "selectionPolicy": {"defaultPopulation": 2, "maximumRepairs": 1, "variationScope": "authored-native-number"},
            "invariants": {"required-roles": {"scope": "authored-native-concepts", "authority": self.namespace,
                "evidence": ["authored-subset-relation"], "predicate": validation}},
            "integration": {"statisticPath": "/statistic", "minimumEffect": 0.5, "minimumMixedInteraction": 0.5},
            "differentiation": {"minimumDistance": 0.5, "descriptors": {
                "native-ordinal": {"path": "/ordinal", "metric": "normalized-absolute", "scale": 1.0, "minimumDistinct": 1}}}}
        if direct:
            methodology["purpose"] = {"title": "Authored finite arithmetic"}
            methodology["selectionPolicy"] = {"fixedCount": 1, "allowedKinds": ["fixed"], "defaultPopulation": 1, "maximumRepairs": 0}
            methodology["integration"] = {"mode": "authored-validation"}
            methodology["differentiation"] = {}
            methodology["controls"] = {"scale": {"minimum": 150, "maximum": 300, "default": 200, "autonomous": False}}
            if independent:
                methodology["selectionPolicy"]={"allowedKinds":["fixed","constrained"],"minimumTerms":2,
                    "defaultPopulation":5,"maximumRepairs":0,"selectionOnly":True}
                methodology["integration"]={"mode":"authored-validation-population"}
                methodology["controls"]={}
        ordinal = G(I("/state"), "/seed/candidate")
        if repair:
            ordinal = T(Q("eq", G(I("/state"), "/seed/repair"), C(0)), C(0), ordinal)
        statistic = Len(G(I("/state"), "/selectedBindings"))
        if materialize:
            statistic = Fold(G(I("/state"), "/selectedBindings"), C(0.0), A("add", V("acc"), G(V("item"), "/native/fragment/materializedValue")))
        proposal = Program(R(native=R(roles=Map(G(I("/state"), "/selectedBindings"), G(V("item"), "/identity")),
            statistic=A("pow", statistic, C(2)), ordinal=ordinal,
            **({"scale": G(I("/state"), "/controls/scale/value")} if direct and not independent else {})), receiverModified=C(False)))
        if role_search:
            methodology["roleFitting"] = {
                "sourceRoles": C([{"id": "support", "index": 0}, {"id": "function", "index": 1}]),
                "targetRoles": C([{"id": "left", "index": 0}, {"id": "right", "index": 1}]), "compatible": C(True),
                "cost": At(At(C([[0, 1], [1, 0]]), G(V("sourceRole"), "/index")), G(V("targetRole"), "/index")),
                "jointPredicate": C(True), "scope": "authored-role-regression", "authority": self.namespace,
                "evidence": ["authored-role-inequality"],
                "search": {"maximumAssignments": assignments, "maximumPartitionNodes": 64, "maximumFrontierStates": 16},
                "continuous": {"variables": {}, "constraints": {"side": {"kind": "predicate",
                    "condition": {"expression": Q("eq", G(V("state"), "/roleBindings/0/target/id"), C("right"))},
                    "obligation": "mandatory", "scope": "authored-role-regression", "authority": self.namespace,
                    "units": "boolean", "frame": "native-role-incidence", "scale": 1.0, "weight": 1.0, "tolerance": 0.0}},
                    "solver": {"iterations": 2, "lineSearchSteps": 2, "damping": 0.01, "stepTolerance": 0.0},
                    "materialize": Merge(G(V("state"), "/native"), R(roleBindings=G(V("state"), "/roleBindings")))}}
            assembly.program("methodology.propose-native", proposal, ordinary_contract("methodology", "proposal", ["state"], ["native", "receiverModified"]))
            assembly.program("methodology.fit-roles", compile_role_fitting(methodology, profile),
                ordinary_contract("methodology", "fit", ["state", "native", "context"], ROLE_OUTPUTS), dependencies=[profile])
            assembly.program("methodology.construct", compile_fitted_constructor(assembly.operation("methodology.propose-native"), assembly.operation("methodology.fit-roles")),
                ordinary_contract("methodology", "construct", ["state"], ["native", "receiverModified"]),
                dependencies=[assembly.operation("methodology.propose-native"), assembly.operation("methodology.fit-roles")])
            role_task = assembly.identity("mechanism/methodology.fit-roles-task")
            assembly.program("methodology.fit-roles-task", compile_role_fitting(methodology, profile, task_operation=role_task),
                ordinary_contract("methodology", "role-task", TASK_INPUTS, TASK_OUTPUTS, nullable=["nativeState", "continuation"]), dependencies=[profile])
            assembly.records["mechanisms"][role_task]["payload"]["continuationProtocol"] = "asterion.continuation/1"
            assembly.program("methodology.fit-roles-stage", compile_role_fitting(methodology, profile, parent_task={"entry": laboratory,
                "requestPath": "/continuation/search/current/fitRequest", "continuationPath": "/continuation/search/current/fitting",
                "maximumStepsPath": "/request/maximumStageSteps"}),
                ordinary_contract("methodology", "role-stage", ["state", "native", "context"], [*ROLE_OUTPUTS, "terminal", "resourceLimit", "continuation"]), dependencies=[profile])
        else:
            assembly.program("methodology.construct", proposal, ordinary_contract("methodology", "construct", ["state"], ["native", "receiverModified"]))
        assembly.program("methodology.select", compile_selection(methodology), ordinary_contract("methodology", "select", ["selections", "count", "seed"],
            ["state", "candidates", "seed", "replacementAcrossCandidates", "taxonomyUnchanged", "producedArtwork", "selections"]))
        assembly.program("methodology.controls", compile_controls(methodology["controls"]), ordinary_contract("methodology", "controls", ["control", "score"],
            ["value", "input", "units", "calibrationOrigin", "historicalCalibrationRecovered"]))
        if not direct:
            assembly.program("methodology.literal", Program(R(fragment=R(role=I("/literal")), canonicalAdmission=C(False), evidence=C(["authored-literal-law"]))),
                ordinary_contract("methodology", "literal", ["literal", "context", "seed"], ["fragment", "canonicalAdmission", "evidence"]))
        assembly.program("methodology.validate", compile_methodology_validation(methodology), ordinary_contract("methodology", "validate", ["native", "context"],
            ["valid", "predicates", "authority", "independentArtisticEvaluation"]))
        assembly.program("methodology.integration", compile_methodology_integration(methodology), ordinary_contract("methodology", "integration", ["native", "counterfactuals", "requiredConcepts"], INTEGRATION_OUTPUTS))
        assembly.program("methodology.population", compile_methodology_population(methodology), ordinary_contract("methodology", "population", ["candidates", "requested"],
            ["state", "pairs", "dimensions", "failures", "accepted", "artisticDifferentiation"]))
        specialist = None
        if materialize:
            leaves = {}
            for name, factor in (("A", 2.), ("B", 3.)):
                operation = "leaf/" + name
                assembly.program(operation, Program(R(native=R(materializedValue=C(factor), role=C(name)), receiverModified=C(False))),
                    ordinary_contract("authored-leaf", name, ["state"], ["native", "receiverModified"]))
                validator = "leaf-check/" + name
                assembly.program(validator, Program(R(valid=Both(C(not reject_leaf or name != "A"), Q("eq", G(I("/fragment"), "/materializedValue"), C(factor))))),
                    ordinary_contract("authored-leaf", "check/" + name, ["fragment"], ["valid"]))
                taxonomy["entries"][name]["constructionOperations"] = [operation, validator]
                taxonomy["entries"][name]["constructionBindings"] = {validator: {
                    "kind": "validate", "inputs": {"fragment": V("fragment")}, "resultPath": "/valid"}}
                for item_ in (operation, validator):
                    leaves[item_] = (assembly.operation(item_), assembly.operation_contract(item_))
            activation = assembly.program("methodology.activate-concepts", compile_concept_materialization(methodology, profile, leaves),
                ordinary_contract("methodology", "activate-concepts", ["state"], ["state", "available", "contributions", "unavailable", "taxonomyUnchanged", "canonicalMutation"]),
                dependencies=[profile, *[operation for operation, _ in leaves.values()]])
            specialist = assembly.program("methodology.specialist-construct", compile_specialist_constructor(activation, assembly.operation("methodology.construct")),
                ordinary_contract("methodology", "specialist-construct", ["state"], ["native", "receiverModified", "concepts"]),
                dependencies=[profile, activation, assembly.operation("methodology.construct")])
            methodology["specialistConstructionOperation"] = "methodology.specialist-construct"
            # Selection itself must freeze the same actual complete taxonomy.
            selection_program = assembly.records["mechanisms"][assembly.operation("methodology.select")]["payload"]["program"]
            assembly.records["objects"][selection_program]["payload"] = compile_selection(methodology)
        operations = {name: assembly.operation(name) for name in assembly.operations}
        if specialist is not None:
            operations["methodology.construct"] = specialist
        if direct:
            from asterion.knowledge_providers import compile_methodology_production
            assembly.program("methodology.produce", compile_methodology_production(methodology, operations),
                ordinary_contract("methodology", "produce", ["instruction", "selections", "controls", "count", "context", "producer", "maximumRepairs", "seed"],
                    ["state", "population", "validation", "outputs", "journal", "receiverModified", "empiricalAcceptance"]), dependencies=[profile, *operations.values()])
        assembly.program("methodology.produce-task", compile_laboratory(methodology, operations, profile, laboratory),
            ordinary_contract("methodology", "laboratory-task", TASK_INPUTS, TASK_OUTPUTS, nullable=["nativeState", "continuation"]),
            dependencies=[profile, *operations.values()])
        assembly.records["mechanisms"][laboratory]["payload"]["continuationProtocol"] = "asterion.continuation/1"
        # Outputs are newly minted by the operative constructor. A literal
        # unmaterialized semantic ID in a signed source is rightly rejected
        # by native closure admission as a dangling dependency.
        def output_identity(stream):
            return {"op": "identity", "namespace": C(self.namespace), "seed": I("/seed"), "stream": stream}
        assembly.program("realize", Program(R(objects=List(R(id=output_identity("numeric-result"), kind=C("Object"),
            type=C("native:arithmetic-fixture"), authority=C(self.namespace), payload=G(I("/construction"), "/native"))),
            artifacts=List(R(id=output_identity("byte-result"), mime=C("application/octet-stream"),
                bytes=C({"nativeBytes": [7, 11]}), sha256=C(sha256(bytes([7, 11])).hexdigest()),
                construction=C({"kind": "authored-byte-fixture"}))))),
            ordinary_contract("regression", "actual-result", ["construction", "seed", "revision", "instruction"], ["objects", "artifacts"]))
        if direct:
            # The regression must admit as a complete K02, not borrow an
            # unrelated profile. Roles point to actual signed native source
            # definitions and the task operating on them.
            assembly.object("methodology/purpose", "methodology:purpose", {"title": "Authored finite arithmetic",
                "actions": {"Create": "methodology.produce"}}, role="methodology.purpose")
            assembly.object("methodology/rule", "methodology:production", {"mechanism": assembly.operation("methodology.construct"),
                "predicate": validation, "actions": {"Validate": "methodology.validate"}}, role="methodology.rules")
            assembly.object("methodology/controls", "methodology:controls", {"controls": methodology["controls"],
                "actions": {"Apply controls": "methodology.controls"}}, role="methodology.controls")
            assembly.object("methodology/taxonomy", "methodology:taxonomy", {**taxonomy,
                "actions": {"Resolve selection": "methodology.select"}}, role="methodology.taxonomy")
            assembly.object("methodology/laboratory", "methodology:laboratory", {"selectionPolicy": methodology["selectionPolicy"],
                "actions": {"Create": {"operation": "methodology.produce", "taskOperation": "methodology.produce-task"}}}, role="methodology.laboratory")
        if semantic_probe:
            # Exercise the actual signed portable instruction with an open
            # typed semantic request, rather than a host-side replacement.
            assembly.program("reason-probe", Program(R(result={"op": "semantic.reason",
                "state": I("/state"), "request": I("/request")})),
                ordinary_contract("semantic-probe", "reason", ["state", "request"], ["result"], nullable=["state"]))
        assembly.object("asterion.profile", "asterion:profile", {"content": assembly.content, "data": {"methodology": methodology}, "operations": assembly.operations})
        native = assembly.finish()
        exports = {**native["exports"], "asterion.profile": {"object": profile, "contract": ordinary_contract("regression", "profile", [], ["native"]),
            "policy": {}, "closureRoots": [{"table": "objects", "id": profile}]}}
        self.path = self.root / "native-Laboratory-arithmetic.asterion"
        # The signed writer independently charges the *logical* retained
        # record extent (including map/array allocation), not simply the
        # compressed file bytes. Grant the finite authored fixture actual
        # work for construction and reopening, without changing production
        # defaults or bypassing the native meter. Factor 64 allows the
        # native structural admission ×32 and an additional verification pass.
        def logical_extent(value):
            if isinstance(value, dict):
                return 32 + (1024 if value else 0) + sum(256 + len(key.encode()) + logical_extent(child) for key, child in value.items())
            if isinstance(value, list):
                return 32 + sum(32 + logical_extent(child) for child in value)
            if isinstance(value, str):
                return 32 + len(value.encode())
            return 32
        fixture_extent = logical_extent(native["records"])
        # A durable nested invocation holds the journal, continuation,
        # authenticated source, caller and child VM projections at once. The
        # constructor's structural grant alone does not reserve this live
        # workspace. Use the actual conservative authored tree extent for the
        # requested host memory (eight projection copies at up to eightfold
        # nested attenuation, plus the native scheduler's 8 MiB reservation).
        memory = max(self.limits["memory_bytes"], fixture_extent * 64 + (8 << 20))
        construction = {**self.limits, "work": self.limits["work"] + fixture_extent * 64, "memory_bytes": memory}
        # Preserve the measured grant throughout submission, every reopened
        # exact stage and ordinary invocation. Explicit scheduler capacity
        # agrees with the owner grant, rather than inheriting the unrelated
        # default 256 MiB while the task itself requests more.
        self.limits.update(work=construction["work"], memory_bytes=memory)
        self.resources.update(work=construction["work"], memory_bytes=memory)
        self.library.construct({"construct": True, "edit": True, "path": str(self.path), "namespace": self.namespace,
            "profile": profile_code, "signingKeyFile": str(self.key), "trustedKeys": self.trust, "records": native["records"],
            "chunks": native["chunks"], "exports": exports, "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": [], "budget": construction})
        with self.open() as session:
            self.revision = session.request({"method": "capabilities"})["revision"]
        self.host = {"journal": str(self.root / "journal"), "files": [{"namespace": self.namespace, "revision": self.revision, "path": str(self.path)}],
            "trustedKeys": self.trust, "budget": self.limits, "taskGrant": True, "executionAuthorized": True, "worker": "future-native-regression",
            "schedulerPolicy": {"max_tasks": 100000, "max_running": 16, "queue_scan": 128, "max_dependencies": 4096,
                "max_record_bytes": memory // 8, "max_store_bytes": 16 << 30, "capacity": dict(self.resources)}}
        self.request = {"instruction": "Authored finite arithmetic intervention", "selections": [{"kind": "fixed", "value": name} for name in concepts],
            "controls": {"scale": 225} if direct else {}, "count": 1 if direct else 2, "context": {}, "maximumRepairs": 0 if direct else 1, "seed": "recorded-authored-seed", "maximumStageSteps": 1,
            "producer": {"namespace": self.namespace, "revision": self.revision, "operation": "realize", "constructionRole": "construction", "inputs": {}}}
        if independent:
            self.request.update(instruction="",controls={},count=3,selections=[{"kind":"fixed","value":"A"},
                {"kind":"fixed","value":"A"},{"kind":"constrained","value":"root"}])
        return methodology

    def open(self):
        return self.library.open(self.path, trustedKeys=self.trust, compute=True, budget=self.limits)

    def submit(self, identity="laboratory", operation="methodology.produce-task", request=None):
        descriptor = self.library.task({**self.host, "operation": "describeExport", "namespace": self.namespace, "revision": self.revision, "export": operation})
        if operation == "methodology.produce-task":
            receiver = self.library.task({**self.host, "operation": "describeExport", "namespace": self.namespace, "revision": self.revision, "export": "realize"})
            descriptor["pin"]["roots"] = sorted(set(descriptor["pin"]["roots"] + receiver["pin"]["roots"]))
        spec = {"protocol": "asterion.task/1", "id": identity, "entry": descriptor["entry"], "request": self.request if request is None else request,
            "context": {"fixture": "authored-native-intervention"}, "pins": [descriptor["pin"]], "streams": {"entry": {"seed": "19" * 32, "counter": 0}},
            "numeric_policy": descriptor["numeric_policy"], "dependencies": [], "priority": 0, "resources": self.resources,
            "continuation_protocol": "asterion.continuation/1", "rebase": None}
        return self.library.task({**self.host, "operation": "submit", "spec": spec})

    def step(self, identity="laboratory"):
        # A fresh real session at each boundary exercises restart recovery of
        # native closures and journal state rather than a Python-held VM stack.
        with self.open() as session:
            result = session.request({**self.host, "method": "nativeTask", "operation": "run", "task": identity})
        self.assertNotIn("incomplete", result, result)
        return self.library.task({**self.host, "operation": "state", "task": identity})

    def finish(self, identity="laboratory", maximum=256):
        history = []
        for _ in range(maximum):
            result = self.step(identity)
            history.append(result["checkpoint"])
            if result["task"]["status"] in ("completed", "paused", "failed", "cancelled", "invalidated"):
                return result, history
        self.fail("The finite authored experiment did not reach its declared terminal or resource boundary")

    def test_direct_signed_methodology_constructs_over_64_concepts_and_reopens_once(self):
        methodology = self.fixture(direct=True)
        self.assertNotIn("archiveSearch", methodology)
        self.submit()
        first = self.step()
        self.library.task({**self.host, "operation": "pause", "task": "laboratory", "reason": {"owner": "authored interruption"}})
        self.assertEqual(self.library.task({**self.host, "operation": "state", "task": "laboratory"})["checkpoint"], first["checkpoint"])
        self.library.task({**self.host, "operation": "resume", "task": "laboratory"})
        result, history = self.finish()
        self.assertEqual(result["task"]["status"], "completed")
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "constructed-native-population")
        self.assertEqual(len(state["population"]), 1)
        self.assertEqual(len(state["outputs"]), 1)
        candidate = state["population"][0]
        self.assertEqual(candidate["native"]["roles"], [f"selected-{i}" for i in range(72)])
        self.assertEqual(candidate["native"]["scale"], 506.25)
        self.assertTrue(candidate["integrationEvidence"]["valid"])
        self.assertFalse(candidate["integrationEvidence"]["allSubsetsResolved"])
        self.assertIsNone(candidate["integrationEvidence"]["mixedInteraction"])
        self.assertLessEqual(len(history), 5)
        self.assertEqual(len(result["checkpoint"]["artifacts"]), 1)
        actual = self.library.task({**self.host, "operation": "readArtifact", "task": "laboratory", "artifact": result["checkpoint"]["artifacts"][0], "start": 0, "end": 2})
        self.assertEqual(actual["bytes"], [7, 11])
        with self.open() as session:
            request = {key: value for key, value in self.request.items() if key != "maximumStageSteps"}
            direct = session.request({"method": "nativeInvoke", "operation": "methodology.produce", "inputs": request})["result"]
            self.assertEqual(direct["population"][0]["native"], candidate["native"])
            self.assertEqual(len(direct["outputs"]), 1)

    def test_independent_signed_population_keeps_scoped_repeated_selections_and_exact_artifacts(self):
        self.fixture(direct="population")
        self.submit()
        # Setup, construct, validate, integrate and produce first index;
        # interrupt after a real artifact has been retained, not merely queued.
        checkpoint=None
        for _ in range(6):
            checkpoint=self.step()["checkpoint"]
        self.assertEqual(len(checkpoint["artifacts"]),1)
        self.library.task({**self.host,"operation":"pause","task":"laboratory","reason":{"owner":"population interruption"}})
        self.assertEqual(self.library.task({**self.host,"operation":"state","task":"laboratory"})["checkpoint"],checkpoint)
        self.library.task({**self.host,"operation":"resume","task":"laboratory"})
        result, history=self.finish()
        state=result["checkpoint"]["native_state"]
        self.assertEqual(result["task"]["status"],"completed")
        self.assertEqual(state["state"],"constructed-native-population")
        self.assertEqual([row["index"] for row in state["outputs"]],[0,1,2])
        self.assertEqual([row["native"]["ordinal"] for row in state["population"]],[0,1,2])
        for row in state["population"]:
            self.assertEqual(row["native"]["roles"][:2],["A","A"])
            self.assertIn(row["native"]["roles"][2],["A","B","C"])
        self.assertEqual(len(set(result["checkpoint"]["artifacts"])),3)
        for artifact in result["checkpoint"]["artifacts"]:
            actual=self.library.task({**self.host,"operation":"readArtifact","task":"laboratory","artifact":artifact,"start":0,"end":2})
            self.assertEqual(actual["bytes"],[7,11])
        with self.open() as session:
            request={k:v for k,v in self.request.items() if k!="maximumStageSteps"}
            direct=session.request({"method":"nativeInvoke","operation":"methodology.produce","inputs":request})["result"]
            self.assertEqual([r["native"] for r in direct["population"]],[r["native"] for r in state["population"]])
            request["count"]=5
            different=session.request({"method":"nativeInvoke","operation":"methodology.produce","inputs":request})["result"]
            self.assertEqual([r["index"] for r in different["outputs"]],list(range(5)))
            self.assertEqual([r["native"] for r in different["population"][:3]],[r["native"] for r in state["population"]])

    def test_complete_native_subset_lattice_survives_each_session_restart(self):
        self.fixture()
        self.submit()
        result, history = self.finish()
        self.assertEqual(result["task"]["status"], "completed")
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "constructed-native-population")
        self.assertEqual(len(state["outputs"]), 2)
        self.assertFalse(state["canonicalMutation"])
        self.assertEqual(state["empiricalAcceptance"], "pending-independent-finished-work-evaluation")
        for candidate in state["population"]:
            evidence = candidate["integrationEvidence"]
            self.assertTrue(evidence["valid"])
            self.assertTrue(evidence["allSubsetsResolved"])
            self.assertEqual([row["mask"] for row in evidence["counterfactuals"]], [0, 1, 2, 3])
            self.assertEqual(evidence["mixedInteraction"], 2.0)
            self.assertEqual(len(evidence["properSubsetExclusions"]), 3)
            self.assertTrue(all(row["seed"] == candidate["seed"] for row in evidence["counterfactuals"]))
        self.assertGreater(len(history), 10)
        self.assertEqual(len(result["checkpoint"]["artifacts"]), 2)
        for artifact in result["checkpoint"]["artifacts"]:
            actual = self.library.task({**self.host, "operation": "readArtifact", "task": "laboratory", "artifact": artifact, "start": 0, "end": 2})
            self.assertEqual(actual["bytes"], [7, 11])

    def test_leaf_generators_and_validators_supply_actual_joint_native_construction(self):
        self.fixture(materialize=True)
        self.submit()
        result, _ = self.finish()
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "constructed-native-population")
        for candidate in state["population"]:
            self.assertEqual(candidate["native"]["statistic"], 25.)
            materialized = candidate["native"]["conceptConstruction"]
            self.assertEqual([row["native"]["fragment"]["materializedValue"] for row in materialized["bindings"]], [2., 3.])
            self.assertTrue(all(len(row["contributions"]) == 2 for row in materialized["contributions"]))
            self.assertTrue(all(step["receipt"] for row in materialized["contributions"] for step in row["contributions"]))
            self.assertEqual(candidate["integrationEvidence"]["mixedInteraction"], 12.)
            self.assertEqual([row["identity"] for row in candidate["bindings"]], ["A", "B"])

    def test_leaf_materialization_remains_bound_to_the_authentic_resumed_role_fit(self):
        self.fixture(materialize=True, role_search=True)
        self.submit()
        result, history = self.finish()
        retained = [checkpoint["continuation"]["search"]["current"] for checkpoint in history
            if checkpoint["phase"] == "fit-subset" and checkpoint["continuation"]]
        self.assertTrue(retained)
        self.assertTrue(all(row["conceptMaterialization"]["receipt"] for row in retained))
        for candidate in result["checkpoint"]["native_state"]["population"]:
            self.assertEqual(candidate["native"]["statistic"], 25.)
            self.assertTrue(candidate["native"]["conceptConstruction"]["materializationReceipt"])
            self.assertTrue(candidate["native"]["conceptConstruction"]["fitReceipts"])

    def test_failed_actual_leaf_validator_cannot_be_replaced_with_a_descriptive_fragment(self):
        self.fixture(materialize=True, reject_leaf=True)
        self.submit()
        result, _ = self.finish()
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "native-population-repair-bound")
        self.assertEqual(state["outputs"], [])
        self.assertTrue(all(candidate["native"] is None for candidate in state["population"]))
        self.assertTrue(all(candidate["integrationEvidence"]["valid"] is False for candidate in state["population"]))

    def test_population_collision_repairs_only_affected_candidate_and_keeps_frozen_bindings(self):
        self.fixture(repair=True)
        self.submit()
        result, _ = self.finish()
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "constructed-native-population")
        self.assertEqual([candidate["seed"]["repair"] for candidate in state["population"]], [0, 1])
        self.assertEqual([candidate["native"]["ordinal"] for candidate in state["population"]], [0, 1])
        self.assertTrue(all([binding["identity"] for binding in candidate["bindings"]] == ["A", "B"] for candidate in state["population"]))
        self.assertEqual(sum(event["kind"] == "bound-selection" for event in state["journal"]), 1)
        self.assertEqual(sum(event["kind"] == "candidate-constructed-and-examined" for event in state["journal"]), 3)

    def test_role_frontier_continues_inside_actual_subset_construction(self):
        self.fixture(role_search=True)
        self.submit()
        result, history = self.finish()
        self.assertEqual(result["task"]["status"], "completed")
        self.assertTrue(any(checkpoint["phase"] == "fit-subset" and checkpoint["continuation"]["search"]["current"]["fitting"] is not None for checkpoint in history))
        for candidate in result["checkpoint"]["native_state"]["population"]:
            construction = candidate["native"]["jointRoleConstruction"]
            trace = construction["result"]["fit"]["search"]
            self.assertEqual(trace["examinedAssignments"], 2)
            self.assertEqual(len(trace["attempts"]), 2)
            self.assertEqual(trace["attempts"][0]["assignment"]["columns"], [0, 1])
            self.assertEqual(trace["attempts"][1]["assignment"]["columns"], [1, 0])
            self.assertGreater(len(construction["fitReceipts"]), 1)

    def test_bound_role_search_pauses_without_claiming_an_impossible_design(self):
        self.fixture(role_search=True, assignments=1)
        self.submit()
        result, _ = self.finish()
        self.assertEqual(result["task"]["status"], "paused")
        state = result["checkpoint"]["native_state"]
        self.assertEqual(state["state"], "joint-assignment-work-limit")
        self.assertFalse(state["outputs"])
        retained = result["checkpoint"]["continuation"]["search"]["current"]["fitting"]
        self.assertEqual(retained["search"]["assignments"], 1)
        self.assertEqual(retained["search"]["frontier"][0]["assignment"]["columns"], [1, 0])
        self.assertFalse(retained["search"]["attempts"][0]["globalInfeasibilityProved"])

    def test_independent_role_task_resumes_exact_partition_order(self):
        self.fixture(role_search=True)
        request = {"state": {}, "native": {"roles": ["A", "B"], "statistic": 4, "ordinal": 0}, "context": {}, "maximumSteps": 1}
        self.submit("roles", "methodology.fit-roles-task", request)
        result, history = self.finish("roles")
        self.assertEqual(result["task"]["status"], "completed")
        self.assertGreater(len(history), 1)
        fitted = result["checkpoint"]["native_state"]
        self.assertEqual(fitted["state"], "native-joint-role-obligations-satisfied")
        self.assertEqual(fitted["fit"]["search"]["examinedAssignments"], 2)
        self.assertEqual([row["assignment"]["columns"] for row in fitted["fit"]["search"]["attempts"]], [[0, 1], [1, 0]])
        self.assertFalse(fitted["fit"]["search"]["globalInfeasibilityProved"])
        self.assertIsNone(fitted["continuation"])

    def test_direct_caller_cannot_forge_the_scheduler_continuation(self):
        self.fixture()
        forged = {"protocol": "asterion.continuation/1", "request": self.request, "context": {}, "task": {"stage": 99},
            "nativeState": {"state": "constructed-native-population"}, "continuation": {"protocol": "asterion.methodology-laboratory/1", "search": {"phase": "finished"}},
            "streams": {}, "artifacts": {}, "operationSeed": 7}
        with self.open() as session:
            with self.assertRaisesRegex(Exception, "(?i)(task|capability|context|permission)"):
                session.request({"method": "nativeInvoke", "operation": "methodology.produce-task", "inputs": forged})

    def test_owner_pause_resume_preserves_the_exact_experiment_context(self):
        self.fixture()
        self.submit()
        first = self.step()
        self.library.task({**self.host, "operation": "pause", "task": "laboratory", "reason": {"owner": "authored pause"}})
        paused = self.library.task({**self.host, "operation": "state", "task": "laboratory"})
        self.assertEqual(paused["checkpoint"], first["checkpoint"])
        self.library.task({**self.host, "operation": "resume", "task": "laboratory"})
        result, _ = self.finish()
        self.assertEqual(result["task"]["status"], "completed")
        historical = self.library.task({**self.host, "operation": "checkpoint", "task": "laboratory", "stage": 1})
        self.assertEqual(historical["checkpoint"], first["checkpoint"])

    def test_missing_or_changed_counterfactual_cannot_certify_integration(self):
        self.fixture()
        self.submit()
        result, _ = self.finish()
        candidate = result["checkpoint"]["native_state"]["population"][0]
        complete = candidate["integrationEvidence"]["counterfactuals"]
        variants = [deepcopy(complete[:-1]), deepcopy(complete)]
        variants[1][1]["seed"] = "different-counterfactual-seed"
        with self.open() as session:
            for rows in variants:
                with self.assertRaisesRegex(Exception, "(?i)(intervention|lattice|predicate)"):
                    session.request({"method": "nativeInvoke", "operation": "methodology.integration", "inputs": {
                        "native": candidate["native"], "requiredConcepts": ["A", "B"], "counterfactuals": rows}})
            unobserved = deepcopy(complete)
            unobserved[0].update(state="unresolved-construction", native=None, subsetValidation=None, fullConjunctionValidation=None)
            evidence = session.request({"method": "nativeInvoke", "operation": "methodology.integration", "inputs": {
                "native": candidate["native"], "requiredConcepts": ["A", "B"], "counterfactuals": unobserved}})["result"]
            self.assertFalse(evidence["valid"])
            self.assertFalse(evidence["allSubsetsResolved"])
            self.assertIsNone(evidence["mixedInteraction"])
            self.assertEqual(evidence["incompleteCounterfactuals"][0]["mask"], 0)

    def test_signed_scoped_semantic_evidence_retracts_only_dependent_conclusions(self):
        # A relational arithmetic fixture isn't natural-language recognition.
        # It qualifies exact source custody, context and retraction on the
        # actual signed instruction from a reopened file.
        self.fixture(direct=True, semantic_probe=True)
        def entity(name):
            return {"type": "person", "entity": name}
        def atom(predicate, scope, left, right, negative=False):
            return {"predicate": predicate, "scope": scope, "negative": negative, "arguments": [left, right]}
        def source(identity, origin, observed):
            return {"id": identity, "origin": origin, "sources": ["passage:" + identity], "atom": observed}
        alias = atom("alias", "scene-one", entity("Neri"), entity("N-17"))
        relation = atom("knows", "scene-one", entity("N-17"), entity("Ivo"))
        wanted = atom("knows", "scene-one", entity("Neri"), entity("Ivo"))
        independent = atom("knows", "scene-two", entity("Neri"), entity("Ivo"))
        opposing = {**wanted, "negative": True}
        records = [source("alias-attestation-a", "observed", alias), source("alias-attestation-b", "observed", alias),
            source("alias-hypothesis", "hypothesis", alias), source("relation", "observed", relation),
            source("same-label-other-scope", "observed", independent), source("mistaken-attribution", "source-assertion", opposing)]
        for index in range(400):
            records.append(source(f"other-{index}", "observed", atom("knows", "unrelated", entity(f"person-{index}"), entity("Ivo"))))
        a, x, z = ({"var": label} for label in ("a", "x", "z"))
        rule = {"id": "scoped-alias-rule", "origin": "observed", "sources": ["authored:scope-rule"],
            "variables": {"a": "person", "x": "person", "z": "person"},
            "premises": [atom("alias", "scene-one", a, x), atom("knows", "scene-one", x, z)],
            "conclusion": atom("knows", "scene-one", a, z)}
        def call(state, request):
            with self.open() as session:
                return session.request({"method": "nativeInvoke", "operation": "reason-probe",
                    "inputs": {"state": state, "request": request}})["result"]["result"]
        initial = call(None, {"signatures": {"alias": ["person", "person"], "knows": ["person", "person"]},
            "addFacts": records, "addRules": [rule], "queries": [wanted, independent], "limits": {"joins": 64}})
        self.assertTrue(initial["complete"])
        self.assertEqual(initial["answers"][0]["established"]["value"], "supported")
        self.assertEqual(initial["answers"][0]["attributed"]["value"], "refuted")
        base = next(f for f in initial["conclusions"] if f["atom"] == alias and f["evidenceTier"] == 0)
        self.assertEqual(base["proof"]["record"], "alias-attestation-a")
        self.assertEqual(base["additionalSourceProofs"][0]["record"], "alias-attestation-b")
        inferred = next(f for f in initial["conclusions"] if f["atom"] == wanted and f["evidenceTier"] == 2)
        self.assertEqual(inferred["proof"]["premiseTiers"], [2, 0])
        first = call(initial["memory"], {"baseRevision": initial["memory"]["revision"],
            "removeFacts": ["alias-attestation-a"], "queries": [wanted, independent], "limits": {"joins": 64}})
        self.assertEqual(first["answers"], initial["answers"])
        next_revision = call(first["memory"], {"baseRevision": first["memory"]["revision"],
            "removeFacts": ["alias-attestation-b"], "queries": [wanted, independent], "limits": {"joins": 64}})
        self.assertEqual(next_revision["answers"][0]["established"]["value"], "unknown")
        self.assertEqual(next_revision["answers"][0]["hypothetical"]["value"], "supported")
        self.assertEqual(next_revision["answers"][1], initial["answers"][1])
