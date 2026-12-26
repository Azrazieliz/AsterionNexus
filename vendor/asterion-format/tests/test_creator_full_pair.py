"""Independent behavior of the authored full-constructor transport exercises.

These are deliberately authored numerical teaching cases, not a claim that
the learned Creator has constructed or independently qualified a new K02.
"""
import json
from pathlib import Path
import unittest

from asterion.knowledge_providers import decode_native_candidate
from asterion.owned.contracts import Budget
from scripts.generate_creator_construction_pairs import build_bank
from tests import test_native_knowledge_reconstruction as support

class NativeFullPairExerciseTests(unittest.TestCase):
    setUp=support.NativeKnowledgeReconstruction.setUp
    invoke=support.NativeKnowledgeReconstruction.invoke

    def test_authored_operative_writing_rules_on_opposing_live_inputs(self):
        bank=build_bank()
        training=bank["construction"];sealed=bank["sealed"]
        self.assertTrue({row["work"] for row in training}.isdisjoint(row["work"] for row in sealed))
        for row in [row for row in training+sealed if row["pair"]["tree"]["derivative"]=="K02"]:
            with self.subTest(work=row["work"]):
                pair=row["pair"]
                proposal=decode_native_candidate(pair["tree"],Budget(1<<28,1_000_000_000,1<<28))
                minimum=proposal["data"]["methodology"]["minimum"]
                # There is no redundant bytecode in the semantic teacher.
                # Independently lower actual authored rules and bind the
                # original document through the compiler's real binder.
                from asterion.knowledge_providers import Program,ordinary_contract,L,I,R,V,Call
                from asterion.owned.closure_native import written_methodology_lowering,closure_functions
                from asterion.knowledge_written_methodology import compile_written_evaluation
                observed=pair["context"]["task"]["evidence"][0]
                text=observed["native"]["observations"][0]["selection"]["text"]
                policy={**proposal["data"]["methodology"]["writtenPolicy"],"source":text}
                evaluator=Program(compile_written_evaluation(policy))
                contract=ordinary_contract("methodology","evaluate-written",["native","context"],
                    ["schema","constraintsSatisfied","trace"])
                lower=Program(L([("proposal",I("/proposal")),*written_methodology_lowering()],R(proposal=V("proposal"))))
                lowered=self.invoke(lower,{"proposal":proposal,"objective":{"export_policy":{},"goals":{"writtenMethodology":True}}},
                    ordinary_contract("fixture","semantic-methodology",["proposal","objective"],["proposal"]))["proposal"]
                roles={item["key"]:item for item in lowered["mechanisms"]}
                self.assertIn("creator-native-written-evaluator",roles)
                self.assertIn("creator-native-methodology-validator",roles)
                binder=Program(R(program=Call("closure.bind-value",I("/program"),I("/ids"))),
                    closure_functions(self.namespace,asset_catalog={},maximum_input_bytes=1<<20,derivative="K02"))
                resolved=self.invoke(binder,{"program":proposal["data"]["methodology"],"ids":{"$profile":self.namespace+":11111111-1111-4111-8111-111111111111"},
                    "evidence":[observed]},ordinary_contract("fixture","bind-written-source",["program","ids","evidence"],["program"]))["program"]
                self.assertEqual(resolved["source"],observed["root"])
                self.assertEqual(resolved["purpose"]["text"],text)
                self.assertEqual(resolved["invariants"]["minimum"]["evidence"],[observed["root"]])
                bound={}
                for name in ("creator-native-written-evaluator","creator-native-methodology-validator"):
                    actual=roles[name]
                    bound[name]=self.invoke(binder,{"program":actual["program"],"ids":{"$profile":self.namespace+":11111111-1111-4111-8111-111111111111"},
                        "evidence":[observed]},ordinary_contract("fixture","bind-written-source",["program","ids","evidence"],["program"]))["program"]
                for n,expected in ((minimum-1,False),(minimum,True),(minimum+1,True)):
                    inputs={"native":{"count":n},"context":{}}
                    result=self.invoke(evaluator,inputs,contract)
                    self.assertIs(result["constraintsSatisfied"],expected)
                    self.assertEqual(self.invoke(bound["creator-native-written-evaluator"],inputs,contract),result)
                    checked=self.invoke(bound["creator-native-methodology-validator"],inputs,roles["creator-native-methodology-validator"]["contract"])
                    self.assertIs(checked["valid"],expected)

    def test_all_other_domain_exercises_run_actual_native_analytic_rules(self):
        from asterion.knowledge_providers import DOMAIN,Program,ordinary_contract
        from scripts.generate_creator_construction_pairs import domain_exercises
        seen=set()
        for row,positive,negative in domain_exercises(False)+domain_exercises(True):
            tree=row["pair"]["tree"]
            profile=tree["derivative"];seen.add(profile)
            proposal=decode_native_candidate(tree,Budget(1<<28,1_000_000_000,1<<28))
            law=proposal["data"][DOMAIN[profile]]["studyCase"]["predicate"]
            # The predicate is part of the actual taught typed semantic data,
            # and each independently authored contrary input must fail it.
            from asterion.knowledge_providers import R
            program=Program(R(satisfied=law))
            contract=ordinary_contract("fixture","domain-construction-exercise",["native"],["satisfied"])
            self.assertIs(self.invoke(program,{"native":positive},contract)["satisfied"],True)
            self.assertIs(self.invoke(program,{"native":negative},contract)["satisfied"],False)
        self.assertEqual(seen,{"K01","K03","K04","K05","K06"})

    def test_bundled_android_bank_is_the_exact_authored_source(self):
        root=Path(__file__).resolve().parents[3]
        asset=root/"app/src/main/assets/asterion/creator-construction-pairs-v1.json"
        if asset.is_file():
            self.assertEqual(json.loads(asset.read_text()),build_bank())
        # Standalone Files checkout still validates its own independent bank.
        self.assertEqual({row["pair"]["tree"]["derivative"] for row in build_bank()["sealed"]},{f"K{i:02}" for i in range(1,7)})
