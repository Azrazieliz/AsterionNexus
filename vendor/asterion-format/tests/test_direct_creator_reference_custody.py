"""Direct E09 source custody: source packaging and actual native predicates."""
import gzip
import json
from pathlib import Path
import unittest

from asterion.knowledge_providers import C,I,R,Call,Program,ordinary_contract
from asterion.owned.closure_native import direct_reference_custody_functions
from asterion.store import Fault
from scripts.generate_creator_knowledge_providers import build


class ReferenceProviderPackaging(unittest.TestCase):
    def test_exact_provider_generation(self):
        root=Path(__file__).resolve().parents[1]/"native/src"
        for profile in ("K01","K02","K03","K04","K05","K06"):
            with self.subTest(profile=profile):
                bundle=json.loads(gzip.decompress((root/f"creator_provider_{profile.lower()}.json.gz").read_bytes()))
                self.assertEqual(bundle,build(profile))
                functions=bundle["compiler"]["functions"]
                self.assertEqual("closure.direct-references" in functions,profile in ("K01","K04","K05"))
                self.assertEqual("closure.direct-reference-object" in functions,profile in ("K01","K04","K05"))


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

    # Do not import every unrelated native reconstruction test into this module.
    class NativeDirectReferenceCustody(unittest.TestCase):
        setUp=NativeKnowledgeReconstruction.setUp
        invoke=NativeKnowledgeReconstruction.invoke
        test_exact_custody_and_rejected_mismatches=test_direct_reference_custody

    return NativeDirectReferenceCustody


NativeDirectReferenceCustody=install_native_tests()
