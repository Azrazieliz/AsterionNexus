"""Actual native compiler-owned written rule lowering, not predicted bytecode."""
from copy import deepcopy
import unittest
from asterion.knowledge_providers import Program,R,L,I,V,C,ordinary_contract
from asterion.knowledge_written_methodology import compile_written_evaluation
from asterion.owned.closure_native import written_methodology_lowering
from tests import test_native_knowledge_reconstruction as support

def policy():
    text="Dialogue lines ≥ 2. Prefer short lines."
    first="Dialogue lines ≥ 2.".encode()
    return {"schema":"asterion.written-method-rules/1","source":text,
            "rules":[{"id":"length","kind":"constraint","span":{"startByte":0,"endByte":len(first)},
                      "condition":{"from":"native","path":"/count","op":"ge","value":2},
                      "exceptions":[{"from":"case","path":"/singleLine","op":"eq","value":True}]},
                     {"id":"brevity","kind":"preference","span":{"startByte":len(first)+1,"endByte":len(text.encode())},
                      "condition":{"from":"native","path":"/short","op":"eq","value":True}}]}

class NativeWrittenCompilerLowering(unittest.TestCase):
    setUp=support.NativeKnowledgeReconstruction.setUp
    invoke=support.NativeKnowledgeReconstruction.invoke

    def test_compiler_installs_only_missing_actual_standard_evaluator(self):
        method=policy(); method.pop("source")
        proposal={"data":{"methodology":{"writtenPolicy":method}},"operations":{},"mechanisms":[],"exports":{}}
        input={"proposal":proposal,"objective":{"goals":{"writtenMethodology":True},"export_policy":{}}}
        program=Program(L([("proposal",I("/proposal")),*written_methodology_lowering()],R(proposal=V("proposal"))))
        contract=ordinary_contract("fixture","written-lowering",["proposal","objective"],["proposal"])
        actual=self.invoke(program,input,contract)["proposal"]
        self.assertEqual(actual["data"]["methodology"]["writtenPolicy"]["source"],{"authoredMethodSource":True})
        self.assertEqual(actual["operations"]["methodology.evaluate-written"],{"nativeRef":"creator-native-written-evaluator"})
        evaluator=actual["mechanisms"][0]
        self.assertEqual(evaluator["program"]["body"]["op"],"knowledge.evaluate-written")
        self.assertEqual(evaluator["program"]["body"]["policy"]["value"],actual["data"]["methodology"]["writtenPolicy"])
        self.assertEqual(evaluator["contract"],actual["exports"]["methodology.evaluate-written"]["contract"])
        document=[row for row in actual["objects"] if row["type"]=="methodology:written-source"]
        self.assertEqual(len(document),1)
        self.assertEqual(document[0]["payload"]["sourceSha256"],{"authoredMethodSourceSha256":True})
        self.assertIn({"nativeRef":document[0]["key"]},actual["content"]["methodology.rules"])
        self.assertEqual(self.invoke(program,{"proposal":actual,"objective":input["objective"]},contract)["proposal"],actual)
        explicit=deepcopy(proposal);explicit["data"]["methodology"]["writtenPolicy"]["source"]="Explicit authored content"
        result=self.invoke(program,{"proposal":explicit,"objective":input["objective"]},contract)["proposal"]
        self.assertEqual(result["data"]["methodology"]["writtenPolicy"]["source"],"Explicit authored content")

    def test_invariant_validator_is_compiled_from_actual_predicates(self):
        from asterion.knowledge_providers import Q,G,compile_methodology_validation
        method={"authority":self.namespace,"invariants":{"minimum":{"scope":"draft","authority":self.namespace,
            "predicate":Q("ge",G(I("/native"),"/count"),C(2)),"evidence":["authored"]}}}
        proposal={"data":{"methodology":method},"operations":{},"mechanisms":[],"exports":{}}
        source=Program(L([("proposal",I("/proposal")),*written_methodology_lowering()],R(proposal=V("proposal"))))
        contract=ordinary_contract("fixture","written-lowering",["proposal","objective"],["proposal"])
        actual=self.invoke(source,{"proposal":proposal,"objective":{"export_policy":{}}},contract)["proposal"]
        validation=actual["mechanisms"][0]
        self.assertEqual(validation["key"],"creator-native-methodology-validator")
        reference=compile_methodology_validation(method)
        for count in (1,2,3):
            inputs={"native":{"count":count},"context":{}}
            self.assertEqual(self.invoke(validation["program"],inputs,validation["contract"]),
                self.invoke(reference,inputs,validation["contract"]))
        self.assertEqual(self.invoke(source,{"proposal":actual,"objective":{"export_policy":{}}},contract)["proposal"],actual)

    def test_standard_views_derive_from_semantic_data_not_placeholders(self):
        method={"purpose":{"title":"Actual authored purpose","text":"Measure the actual draft."},
            "controls":{},"taxonomy":{"roots":["root"],"nodes":{"root":{"name":"Draft","children":[],"leaves":[]}},"entries":{}}}
        proposal={"data":{"methodology":method},"operations":{},"mechanisms":[],"exports":{},"objects":[],
                  "content":{"methodology.purpose":[{"nativeRef":"existing-authored-purpose"}]}}
        source=Program(L([("proposal",I("/proposal")),*written_methodology_lowering()],R(proposal=V("proposal"))))
        contract=ordinary_contract("fixture","written-lowering",["proposal","objective"],["proposal"])
        actual=self.invoke(source,{"proposal":proposal,"objective":{"export_policy":{}}},contract)["proposal"]
        self.assertEqual(actual["content"]["methodology.purpose"],proposal["content"]["methodology.purpose"])
        by_key={row["key"]:row for row in actual["objects"]}
        self.assertEqual(by_key["creator-native-methodology-taxonomy"]["payload"]["roots"],method["taxonomy"]["roots"])
        self.assertEqual(by_key["creator-native-methodology-control-view"]["payload"]["controls"],{})
        self.assertNotIn("methodology.laboratory",actual["content"])
        self.assertEqual(self.invoke(source,{"proposal":actual,"objective":{"export_policy":{}}},contract)["proposal"],actual)

    def test_control_compiler_preserves_authored_laws_and_autonomous_X(self):
        from asterion.knowledge_providers import compile_controls
        controls={"expressiveness":{"units":"score","calibration":{"kind":"signed-parabolic"}},
            "flow":{"units":"points","calibration":{"kind":"source-polynomial","sourceRevision":"authored",
            "coefficients":[0.02,-0.5,2.0]}}}
        proposal={"data":{"methodology":{"controls":controls}},"operations":{},"mechanisms":[],"exports":{}}
        source=Program(L([("proposal",I("/proposal")),*written_methodology_lowering()],R(proposal=V("proposal"))))
        contract=ordinary_contract("fixture","written-lowering",["proposal","objective"],["proposal"])
        actual=self.invoke(source,{"proposal":proposal,"objective":{"export_policy":{}}},contract)["proposal"]
        generated=actual["mechanisms"][0]
        self.assertEqual(generated["key"],"creator-native-methodology-controls")
        old=compile_controls(controls)
        for name in controls:
            for score in ("X",-100,-50,0,50,100):
                with self.subTest(name=name,score=score):
                    input={"control":name,"score":score}
                    self.assertEqual(self.invoke(old,input,generated["contract"]),
                        self.invoke(generated["program"],input,generated["contract"]))

    def test_native_written_evaluator_matches_existing_compiled_rule_program(self):
        source=policy()
        old=Program(compile_written_evaluation(source))
        new=Program({"op":"knowledge.evaluate-written","policy":C(source),"native":I("/native"),"case":I("/context")})
        contract=ordinary_contract("methodology","evaluate-written",["native","context"],["schema","constraintsSatisfied","trace"])
        for native,context in [({"count":1,"short":True},{}),({"count":2,"short":False},{}),
            ({"count":1,"short":True},{"singleLine":True}),({},{}),({"count":3},{})]:
            with self.subTest(native=native,context=context):
                inputs={"native":native,"context":context}
                self.assertEqual(self.invoke(old,inputs,contract),self.invoke(new,inputs,contract))
