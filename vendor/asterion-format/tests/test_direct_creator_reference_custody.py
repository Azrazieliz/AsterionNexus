"""Direct E09 source custody: source packaging and actual native predicates."""
import gzip
import json
from pathlib import Path
import unittest

from asterion.knowledge_providers import C,I,R,Call,Program,ordinary_contract
from asterion.owned.closure_native import direct_reference_custody_functions,direct_constructor_context,file_candidate_schema
from asterion.store import Fault
from scripts.generate_creator_knowledge_providers import build


class ReferenceProviderPackaging(unittest.TestCase):
    def test_observation_transport_is_not_given_complete_file_constraints(self):
        schema=file_candidate_schema("E09")
        self.assertEqual(schema["properties"]["root"], {"const": 0})
        self.assertEqual(schema["properties"]["nodes"]["minItems"],1)
        self.assertNotIn("prefixItems",schema["properties"]["nodes"])
        self.assertTrue(schema["nativeTree"])
        self.assertNotIn("semanticBlueprintTree",schema)

    def test_exact_provider_generation(self):
        root=Path(__file__).resolve().parents[1]/"native/src"
        for profile in ("K01","K02","K03","K04","K05","K06"):
            with self.subTest(profile=profile):
                bundle=json.loads(gzip.decompress((root/f"creator_provider_{profile.lower()}.json.gz").read_bytes()))
                self.assertEqual(bundle,build(profile))
                functions=bundle["compiler"]["functions"]
                self.assertEqual("closure.direct-references" in functions,profile in ("K01","K03","K04","K05"))
                self.assertEqual("closure.direct-reference-object" in functions,profile in ("K01","K03","K04","K05"))
                self.assertIn("closure.direct-context",functions)
                self.assertTrue(bundle["value_schema"]["compactNativeTree"])
                self.assertNotIn("root",bundle["value_schema"]["properties"])
                self.assertTrue(bundle["value_schema"]["semanticBlueprintTree"])
                self.assertEqual(bundle["value_schema"]["properties"]["nodes"]["minItems"],3)
                first=bundle["value_schema"]["properties"]["nodes"]["prefixItems"][0]["properties"]["o"]
                self.assertEqual(first["minItems"],2)
                self.assertEqual([row["const"] for row in first["prefixItems"]],["data","derivative"])
                bindings=bundle["compiler"]["body"]["bindings"]
                capture=next(row for row in bindings if row["name"]=="captured_context")
                self.assertIn("task",capture["value"]["fields"])
                decode=next(row for row in bindings if row["name"]=="decoded")
                self.assertIn('"name": "captured_context"',str(json.dumps(decode)))


def install_native_tests():
    from tests.test_native_knowledge_reconstruction import NativeKnowledgeReconstruction

    def test_direct_reference_custody(self):
        sha="a"*64; pages=[{"chunk":"b"*64,"kind":6,"bytes":3},{"chunk":"c"*64,"kind":6,"bytes":5}]
        row={"root":sha,"sha256":sha,"mime":"image/png","bytes":8,"provenance":{"kind":"fixture"},
             "native":{"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":sha,
                 "size":8,"mime":"image/png","title":"Synthetic source","chunks":pages}}}
        inputs={"objective":{"namespace":self.namespace},"evidence":[row]}
        program=Program(R(kept=Call("closure.direct-references"),
            resource=Call("closure.direct-reference-object",C(sha),C("resource"))),direct_reference_custody_functions())
        result=self.invoke(program,inputs,ordinary_contract("fixture","direct-source-custody",list(inputs),["kept","resource"]))
        actual=result["kept"][0]
        self.assertEqual(actual["source"],sha)
        self.assertEqual(actual["roots"],["b"*64,"c"*64])
        self.assertEqual(actual["resource"],result["resource"])
        self.assertEqual(actual["records"][0]["payload"]["chunks"],pages)
        self.assertTrue(actual["records"][1]["payload"]["referenceOnly"])
        self.assertFalse(actual["records"][1]["payload"]["claimsCanonicalTruth"])
        from copy import deepcopy
        wrong=deepcopy(inputs);wrong["evidence"][0]["native"]["referenceCustody"]["size"]=7
        with self.assertRaises(Fault):self.invoke(program,wrong,ordinary_contract("fixture","direct-source-custody",list(inputs),["kept","resource"]))
        wrong=deepcopy(inputs);wrong["evidence"].append(deepcopy(row))
        with self.assertRaises(Fault):self.invoke(program,wrong,ordinary_contract("fixture","direct-source-custody",list(inputs),["kept","resource"]))

    def test_signed_native_resource_reopens_original(self):
        from asterion.knowledge_providers import Assembly
        from asterion.owned.contracts import Budget
        from asterion.owned.creator import WorkItem
        from asterion.owned.package import construct_digest
        from hashlib import sha256
        from tests.test_native_knowledge_reconstruction import native_fixture_budget
        import uuid
        original=b"neutral reference bytes"
        blobs=[original[:7],original[7:]]
        sha=sha256(original).hexdigest()
        pages=[{"chunk":construct_digest(6,part),"kind":6,"bytes":len(part)} for part in blobs]
        source={"root":sha,"sha256":sha,"mime":"application/octet-stream","bytes":len(original),
            "provenance":{"kind":"authored-fixture"},
            "native":{"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":sha,
                "size":len(original),"mime":"application/octet-stream","title":"Fixture","chunks":pages}}}
        answer=self.invoke(Program(R(kept=Call("closure.direct-references")),direct_reference_custody_functions()),
            {"objective":{"namespace":self.namespace},"evidence":[source]},
            ordinary_contract("fixture","direct-source-custody",["objective","evidence"],["kept"]))["kept"][0]
        item=WorkItem("authored-reference-readback","K07","original",None,(),self.namespace,"authored-readback",("native-custody-fixture",),
            {"export_policy":{},"maximum_input_bytes":64<<20},7)
        assembly=Assembly(item,Budget(1<<30,10_000_000_000,1<<30),self.namespace)
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}},
            "referenceCustody":[{"source":sha,"resource":answer["resource"],"reference":answer["reference"],"independentlyAccepted":False}]},"operations":{}})
        native=assembly.finish()
        for row in answer["records"]:native["records"]["objects"][row["id"]]=row
        for part,page in zip(blobs,pages):
            native["chunks"].append({"kind":6,"bytes":list(part),"expectedDigest":page["chunk"],"expectedSha256":sha256(part).hexdigest()})
            native["ownedRoots"].append(page["chunk"])
        exports={"asterion.profile":{"object":profile,"contract":ordinary_contract("fixture","reference-profile",[],["native"]),
            "policy":{},"closureRoots":[{"table":"objects","id":identity} for identity in (profile,answer["resource"],answer["reference"])]}}
        path=self.root/(str(uuid.uuid4())+".asterion")
        self.library.construct({"construct":True,"edit":True,"budget":native_fixture_budget(),"path":str(path),
            "namespace":self.namespace,"profile":"K07","signingKeyFile":str(self.key),"trustedKeys":self.trust,
            "records":native["records"],"chunks":native["chunks"],"exports":exports,"ownedRoots":native["ownedRoots"],
            "evidenceRoots":[page["chunk"] for page in pages],"validationReceipts":[]})
        with self.library.open(path,trustedKeys=self.trust,compute=False,budget=native_fixture_budget()) as session:
            revision=session.request({"method":"capabilities"})["revision"]
            info=session.request({"method":"nativeQuery","operation":"resourceInfo","id":answer["resource"],"revision":revision})["info"]
            self.assertEqual(info["sha256"],sha)
            self.assertEqual(info["chunks"],pages)
            raw=session.request({"method":"nativeResourceRead","id":answer["resource"],"revision":revision,"start":0,"end":len(original)})
            self.assertEqual(bytes(raw["bytes"]),original)

    def test_learned_projection_retains_actual_observation_without_duplicate_custody(self):
        observed={"observations":[{"selection":{"text":"Compare the observed width."}}],"referenceCustody":{"chunks":[{"chunk":"a"*64,"bytes":42}]}}
        src={"root":"a"*64,"sha256":"a"*64,"mime":"text/plain","bytes":42,"rightsReceipt":"host-proof",
             "provenance":{"kind":"fixture"},"native":observed}
        inputs={"objective":{"identity":"Test method","goals":{"writtenMethodology":True},"constraints":{},"profile_contract":{"host":"exact"}},
            "evidence":[src],"seed":"unused-by-semantic-context","acquiredAssets":{"large":"duplicated"}}
        result=self.invoke(Program(R(projected=Call("closure.direct-context")),{"closure.direct-context":direct_constructor_context()}),
            inputs,ordinary_contract("fixture","direct-context",list(inputs),["projected"]))["projected"]
        self.assertEqual(result["objective"]["identity"],"Test method")
        self.assertEqual(result["evidence"][0]["native"]["observations"],observed["observations"])
        self.assertNotIn("referenceCustody",result["evidence"][0]["native"])
        self.assertNotIn("acquiredAssets",result)
        self.assertNotIn("rightsReceipt",result["evidence"][0])
        self.assertEqual(inputs["evidence"][0]["native"]["referenceCustody"],observed["referenceCustody"])

    # Do not import every unrelated native reconstruction test into this module.
    class NativeDirectReferenceCustody(unittest.TestCase):
        setUp=NativeKnowledgeReconstruction.setUp
        invoke=NativeKnowledgeReconstruction.invoke
        test_exact_custody_and_rejected_mismatches=test_direct_reference_custody
        test_original_bytes_reopen=test_signed_native_resource_reopens_original
        test_context_projection=test_learned_projection_retains_actual_observation_without_duplicate_custody

    return NativeDirectReferenceCustody


NativeDirectReferenceCustody=install_native_tests()
