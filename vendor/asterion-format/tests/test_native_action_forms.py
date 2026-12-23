"""Future signed-form/ordinary-native-action regressions; never run in coding.

This structural operator is not an acquired production model or quality
fixture. It observes actual named input binding through the native host.
"""
from pathlib import Path
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.resolver_native import record


class NativeActionForms(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY",os.environ,
            "Native regressions require an explicitly authorized source-built library.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory=tempfile.TemporaryDirectory();self.addCleanup(self.directory.cleanup);self.root=Path(self.directory.name)
        self.namespace=str(uuid.uuid4());self.key=self.root/"test-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}
        item=WorkItem("authored-native-form","E07","original",None,(),self.namespace,"test",("input-authority",),
            {"export_policy":{},"maximum_input_bytes":8<<20},1)
        assembly=Assembly(item,Budget(512<<20,1_000_000_000,512<<20),self.namespace)
        inputs=["instruction","choice","seed","namespace","revision","selection"]
        assembly.program("observe",Program(record(observation={"op":"input","path":""})),
            ordinary_contract("observe","native-action",inputs,["observation"]))
        self.card=assembly.object("action/ordinary","owned:production-interface",{
            "title":"Named input authority","actions":{"produce":{"operation":"observe","inputs":{"choice":"fixed-identity"}}},
            "inputDefaults":{"instruction":"Default request"},"inputSlots":[],"parameterControls":[]},role="executable.production")
        native=assembly.finish();self.path=self.root/"action.asterion"
        self.library.construct({"construct":True,"edit":True,"path":str(self.path),"namespace":self.namespace,"profile":"E07",
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":native["records"],"chunks":native["chunks"],
            "exports":native["exports"],"ownedRoots":native["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})

    def test_native_view_opens_actual_signed_ordinary_form_without_compute(self):
        with self.library.open(self.path,trustedKeys=self.trust,compute=False) as session:
            result=session.request({"method":"viewOperation","object":self.card,"action":"produce"})
            prompt=result["actionPrompt"]
            self.assertEqual(prompt["execution"],"single")
            self.assertEqual(prompt["inputDefaults"]["choice"],"fixed-identity")
            self.assertEqual(set(prompt["contract"]["inputs"]),{"instruction","choice","seed","namespace","revision","selection"})
            with self.assertRaises(Exception):
                session.request({"method":"derivativeAction","operation":"invoke","object":self.card,"action":"produce","inputs":{"instruction":"Request"}})

    def test_signed_binding_complete_context_and_deterministic_seed_reach_native_call(self):
        with self.library.open(self.path,trustedKeys=self.trust,compute=True) as session:
            request={"method":"derivativeAction","operation":"invoke","object":self.card,"action":"produce",
                "selection":{"object":self.card,"feature":"text"},"inputs":{"instruction":"Whole request","unrelatedHostField":"ignored"}}
            first=session.request(request);second=session.request(request)
            self.assertEqual(first["observation"],second["observation"])
            self.assertEqual(first["observation"]["namespace"],self.namespace)
            self.assertEqual(first["observation"]["choice"],"fixed-identity")
            self.assertEqual(first["observation"]["selection"],request["selection"])
            self.assertNotIn("unrelatedHostField",first["observation"])
            self.assertFalse(first["actionResult"]["canonicalPublication"])
            changed={**request,"inputs":{"instruction":"Whole request","choice":"another-identity"}}
            with self.assertRaises(Exception) as failed:session.request(changed)
            self.assertIn("signed action binding",str(failed.exception))
            changed={**request,"selection":{"object":self.card,"feature":"different"}}
            self.assertNotEqual(first["inputBinding"]["seed"],session.request(changed)["inputBinding"]["seed"])
