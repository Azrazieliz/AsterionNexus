"""Linear relocation retains exact old signed-reference semantics."""
import unittest
from asterion.knowledge_providers import Program,R,I,Call,ordinary_contract
from asterion.owned.closure_native import closure_functions
from tests import test_native_knowledge_reconstruction as support

class NativeMarkerRelocation(unittest.TestCase):
    setUp=support.NativeKnowledgeReconstruction.setUp
    invoke=support.NativeKnowledgeReconstruction.invoke
    def bind(self,value,ids,derivative="K02",evidence=()):
        program=Program(R(value=Call("closure.bind-value",I("/value"),I("/ids"))),
            closure_functions(self.namespace,asset_catalog={},maximum_input_bytes=1<<20,derivative=derivative))
        return self.invoke(program,{"value":value,"ids":ids,"evidence":list(evidence)},
            ordinary_contract("fixture","actual-marker-relocate",["value","ids","evidence"],["value"]))["value"]

    def test_deep_native_body_relocation_and_opaque_replacement(self):
        original={"nativeRef":"target"}
        expected={"nativeRef":"opaque-returned-fragment"}
        for n in range(25):
            original={"literal":{"op":"const","value":original},"layer":n}
            expected={"literal":{"op":"const","value":expected},"layer":n}
        self.assertEqual(self.bind(original,{"target":{"nativeRef":"opaque-returned-fragment"}}),expected)

    def test_exact_key_and_profile_scope(self):
        literal={"nativeRef":"target","literal":True}
        original=[literal,{"nativeOwner":False},{"nativeOwner":True},{"authoredMethodSource":True}]
        ids={"$profile":self.namespace+":11111111-1111-4111-8111-111111111111"}
        self.assertEqual(self.bind(original,ids,"K03"),[literal,{"nativeOwner":False},self.namespace,{"authoredMethodSource":True}])
        with self.assertRaises(Exception):
            self.bind({"authoredMethodSource":True},ids,"K02")
        with self.assertRaises(Exception):
            self.bind({"nativeRef":"missing"},ids)

if __name__=="__main__":
    unittest.main()
