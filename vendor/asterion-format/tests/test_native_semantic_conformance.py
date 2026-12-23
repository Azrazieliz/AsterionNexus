"""Future actual lease → experiment → independent witness → cooperation tests.

These are source-only arithmetic/authority counterexamples, not populated
product demonstrations or evidence of any derivative's empirical quality.
They require an independently authorized native execution phase.
"""
from copy import deepcopy
from pathlib import Path
from hashlib import sha256
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly, Program, ordinary_contract, C, I, G, V, R, Map, Merge, native_request_scope
from asterion.owned.contracts import Budget, OwnedFault, canonical
from asterion.owned.creator import WorkItem
from asterion.owned.independent_metrics import compile_instrument
from asterion.owned.semantic_conformance import prepare_suite


def requirement():
    contract = ordinary_contract("conformance-probe", "sample", ["times"], ["values"])
    contract["inputs"]["times"].update(semantic_id="asterion:motion/sample-times", native_type="asterion:motion-sample-times")
    contract["reference_checks"] = ["actual-input-correspondence"]
    return contract


def descriptor():
    return {"id": "actual-roundtrip", "requiredContract": requirement(), "cases": [
        {"id": identity, "inputs": {"times": values}, "seed": [0] * 32, "truth": {"values": values},
         "evidence": [{"source": "authored-arithmetic-conformance-definition", "revision": "arithmetic-definition-v1", "sha256": sha256(canonical({"values": values})).hexdigest(),
                       "rights": {"evaluate": True}, "partition": "conformance"}],
         "independentGroup": "authored-algebra-not-product-quality", "stratum": "exact-values",
         "checks": [{"id": "actual-input-correspondence", "metric": "roundtrip", "operation": "evaluation.measure/roundtrip"}]}
        for identity, values in (("signed-values", [-0.5, 2.0]), ("zero-values", [0.0, 0.0]))]}


class FrozenConformanceSource(unittest.TestCase):
    def test_only_connected_exact_instruments_can_enter_a_suite(self):
        measurements = {"roundtrip": {"operation": "evaluation.measure/roundtrip", "kind": "exact"}}
        suite = prepare_suite(descriptor(), measurements)
        self.assertFalse(suite["conformanceExecuted"])
        self.assertIsNone(suite["witness"])
        for changed in ({}, {"roundtrip": {"operation": "not-the-instrument", "kind": "exact"}},
                        {"roundtrip": {"operation": "evaluation.measure/roundtrip", "kind": "empirical"}}):
            with self.assertRaises(OwnedFault):
                prepare_suite(descriptor(), changed)
        incomplete = descriptor()
        incomplete["requiredContract"]["reference_checks"].append("not-observed")
        with self.assertRaises(OwnedFault):
            prepare_suite(incomplete, measurements)


class ActualNativeConformance(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "Native regressions require an explicitly authorized source-built library.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.key = self.root / "test-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"
        self.owners = {name: str(uuid.uuid4()) for name in ("receiver", "first", "second", "wrong", "evaluator")}
        self.trust = {namespace: [self.public] for namespace in self.owners.values()}
        self.paths, self.cards, self.revisions = {}, {}, {}
        self.limits = {"work": 2_000_000_000, "read_bytes": 512 << 20, "output_bytes": 128 << 20,
                       "memory_bytes": 1024 << 20, "depth": 128, "branches": 1_000_000}
        for name in ("first", "second", "wrong"):
            assembly = self.assembly(name)
            assembly.program("motion.sample-fields", Program(R(values=C([99.0, 99.0]) if name == "wrong" else I("/times"))), requirement())
            self.write(name, assembly)
        evaluator = self.assembly("evaluator")
        compiled = compile_instrument({"operation": "evaluation.measure/roundtrip", "export_policy": {}, "max_input_bytes": 8 << 20,
            "specification": {"schema": "asterion.independent-measurement/1", "metric": "roundtrip", "measure": "numeric", "kind": "exact",
                "actual": "/values", "truth": "/values", "maximumElements": 32, "maximumChecks": 4, "maximumLoss": 0.0,
                "scale": 1.0, "aggregation": "maximum", "observationScope": "actual typed arithmetic output correspondence"}})
        evaluator.program(compiled["operation"], compiled["program"], compiled["contract"])
        self.suite = evaluator.object("independent-suite", "interop:conformance-suite", prepare_suite(descriptor(),
            {"roundtrip": {"operation": compiled["operation"], "kind": "exact"}}))
        self.write("evaluator", evaluator)
        receiver = self.assembly("receiver")
        actual_call = {"op": "native.invoke", "request": Merge(native_request_scope(V("item")), R(inputs=R(times=C([3.5, -1.0]))))}
        receiver.program("observe", Program(R(observation=Map(I("/motionSources"), G(actual_call, "/result/values")))),
            ordinary_contract("conformance-probe", "receiver", ["motionSources"], ["observation"]))
        self.card = receiver.object("actual-consumer", "owned:production-interface", {"title": "Native cooperation arithmetic probe",
            "actions": {"produce": {"operation": "observe"}}, "inputDefaults": {"motionSources": []},
            "cooperationSlots": [{"id": "motionSources", "label": "Motion probes", "semanticRole": "asterion:motion/sample-times",
                                  "multiple": True, "required": True, "requiresQuery": True, "requiredContract": requirement()}]},
            role="executable.production")
        self.write("receiver", receiver)
        for name, path in self.paths.items():
            with self.library.open(path, trustedKeys=self.trust, observedTime=10, budget=self.limits) as session:
                self.revisions[name] = session.request({"method": "capabilities"})["revision"]

    def assembly(self, name):
        item = WorkItem("authored-authority-probe-" + name, "K06", "original", None, (), self.owners[name], "test", ("input-authority",),
            {"export_policy": {}, "maximum_input_bytes": 8 << 20}, 1)
        return Assembly(item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.owners[name])

    def write(self, name, assembly):
        native = assembly.finish()
        path = self.root / (name + ".asterion")
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.owners[name], "profile": "K06",
            "signingKeyFile": str(self.key), "trustedKeys": self.trust, "records": native["records"], "chunks": native["chunks"],
            "exports": native["exports"], "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        self.paths[name] = path

    def receiver(self):
        return self.library.open(self.paths["receiver"], trustedKeys=self.trust, compute=True, observedTime=10,
            budget=self.limits, dependencies=[str(path) for name, path in self.paths.items() if name != "receiver"])

    def attach(self, receiver, name):
        lease = {"id": name + "-probe-lease", "namespace": self.owners[name], "revision": self.revisions[name], "caller": self.owners["receiver"],
            "purpose": "actual independent conformance", "operations": ["invoke", "query"], "selectors": [{"object": "*", "path": ""}],
            "effects": [], "not_before": 10, "expires": 100, "cost": 100_000_000_000, "retention": ["local"], "delegate": False,
            "epoch": 0, "parent": None, "issuer": self.owners[name]}
        with self.library.open(self.paths[name], trustedKeys=self.trust, edit=True, signingKeyFile=str(self.key), observedTime=10, budget=self.limits) as owner:
            issued = owner.request({"method": "clipIssue", "caller": self.owners["receiver"], "lease": lease})
        attached = receiver.request({"method": "clipAttach", "namespace": self.owners[name], "revision": self.revisions[name],
            "manifestChunk": issued["manifestChunk"], "policy": {"title": name, "purpose": lease["purpose"], "activeLease": lease["id"],
                "leases": [{"lease": issued["lease"], "proof": issued["proof"]}], "bindings": {}}})
        return {key: attached[key] for key in ("namespace", "revision", "lease", "lease_epoch", "generation")} | {"operation": "motion.sample-fields"}

    def evaluate(self, receiver, source, name):
        journal = self.root / ("observations-" + name)
        journal.mkdir(exist_ok=True)
        return receiver.request({"method": "nativeConformance", "operation": "evaluate", "executionAuthorized": True, "evaluationGrant": True,
            "object": self.card, "slot": "motionSources", "source": source, "suite": self.suite, "journal": str(journal),
            "evaluator": {"namespace": self.owners["evaluator"], "revision": self.revisions["evaluator"], "signingKeyFile": str(self.key)},
            "maximumCases": 8, "maximumRecordBytes": 4 << 20, "maximumInvocationWork": 200_000_000, "attach": True})

    def test_two_actual_sources_need_independent_executions_before_the_receiver_can_use_them(self):
        with self.receiver() as receiver:
            handles = [self.attach(receiver, name) for name in ("first", "second")]
            prepared = receiver.request({"method": "derivativeAction", "operation": "prepare", "object": self.card, "action": "produce"})
            self.assertEqual(prepared["actionPrompt"]["cooperationSlots"][0]["offers"], [])
            for name, source in zip(("first", "second"), handles):
                result = self.evaluate(receiver, source, name)
                self.assertTrue(result["complete"])
                self.assertFalse(result["generalQualityAcceptance"])
                self.assertEqual(len(result["binding"]["witness"]["evidence"]), 2)
                self.assertEqual(result["binding"], self.evaluate(receiver, source, name)["binding"])
            prepared = receiver.request({"method": "derivativeAction", "operation": "prepare", "object": self.card, "action": "produce"})
            offers = prepared["actionPrompt"]["cooperationSlots"][0]["offers"]
            self.assertEqual(len(offers), 2)
            selections = [{key: offer[key] for key in ("namespace", "revision", "operation", "lease", "lease_epoch", "generation", "binding")} for offer in offers]
            request = {"method": "derivativeAction", "operation": "invoke", "object": self.card, "action": "produce", "inputs": {"motionSources": selections}}
            actual = receiver.request(request)
            self.assertEqual(actual["observation"], [[3.5, -1.0], [3.5, -1.0]])
            for changed in ([selections[0], selections[0]], [{**selections[0], "binding": {"requirement": "forged"}}], []):
                with self.assertRaises(Exception):
                    receiver.request({**request, "inputs": {"motionSources": changed}})
            receiver.request({"method": "clipDetach", "namespace": handles[0]["namespace"], "revision": handles[0]["revision"]})
            with self.assertRaises(Exception):
                receiver.request(request)

    def test_actual_false_observation_never_creates_a_binding(self):
        with self.receiver() as receiver:
            source = self.attach(receiver, "wrong")
            result = self.evaluate(receiver, source, "wrong")
            self.assertFalse(result["complete"])
            self.assertNotIn("binding", result)
            self.assertTrue(any(check["measurement"]["verdict"] == "false" for case in result["observations"] for check in case["checks"]))
