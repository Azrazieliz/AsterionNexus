"""Future exact semantic/authority probes, not empirical parser qualification."""
from copy import deepcopy
from pathlib import Path
import os
import tempfile
import unittest
import uuid

from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.factual_reconciliation_native import reconciliation_functions
from asterion.owned.factual_source_native import extraction_functions
from asterion.owned.resolver_native import call, const, get
from asterion.owned.semantic_native import semantic_source_functions
from asterion.owned.writing_factual_context_native import factual_claim_functions


class FactualSourceNative(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "Run only in an explicitly authorized native validation phase.")
        self.library=NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name)
        self.namespace=str(uuid.uuid4())
        self.key=self.root/"authored-public-test-vector"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust={self.namespace:["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}
        item=WorkItem("authored-factual-check","E07","original",None,(),self.namespace,"fixture",("source-fixture",),
            {"export_policy":{},"maximum_input_bytes":1<<20},1)
        assembly=Assembly(item,Budget(32<<20,2_000_000,8<<20),self.namespace)
        profile={"maximumWindowBytes":1024,"maximumMentions":8,"maximumRelations":8}
        limits={"maximum_label_bytes":128,"maximum_references":8,"maximum_clauses":8}
        rules={"relationSemantics":{},"inferenceRules":[{"id":"contained-in-transitivity","leftProperty":"inside",
            "rightProperty":"inside","conclusionProperty":"inside","distinctEndpoints":True}],"maximumConclusions":4}
        functions={**semantic_source_functions({"length_normalized_log_probability_coefficients":[0.,1.]}),
            **extraction_functions(profile,limits),**reconciliation_functions(rules),**factual_claim_functions()}
        parameters={"op":"input","path":""}
        assembly.program("fixture.observe",Program(call("factual.verify",get(parameters,"/literal"),get(parameters,"/reading"),const("fr")),functions),
            ordinary_contract("fixture","literal-grounding",["literal","reading"],["mentions","relations","unresolved","locale"]))
        assembly.program("fixture.compare",Program({"op":"record","fields":{"result":call("factual.reconcile-pair",
            get(parameters,"/left"),get(parameters,"/right"))}},functions),
            ordinary_contract("fixture","factual-comparison",["left","right"],["result"]))
        assembly.program("fixture.infer",Program({"op":"record","fields":{"result":call("factual.derive-grounded",
            get(parameters,"/claims"),get(parameters,"/comparisons"))}},functions),
            ordinary_contract("fixture","conditional-relation-inference",["claims","comparisons"],["result"]))
        assembly.program("fixture.attribution",Program(call("semantic.check-source-assertion",
            get(parameters,"/claim"),get(parameters,"/clause"),get(parameters,"/memory")),functions),
            ordinary_contract("fixture","source-is-not-canon",["claim","clause","memory"],["status","support"]))
        packed=assembly.finish()
        self.path=self.root/"fixture.asterion"
        self.library.construct({"construct":True,"edit":True,"path":str(self.path),"namespace":self.namespace,"profile":"E07",
            "signingKeyFile":str(self.key),"trustedKeys":self.trust,"records":packed["records"],"chunks":packed["chunks"],
            "exports":packed["exports"],"ownedRoots":packed["ownedRoots"],"evidenceRoots":[],"validationReceipts":[]})

    def invoke(self,operation,inputs):
        with self.library.open(self.path,trustedKeys=self.trust,compute=True) as session:
            return session.request({"method":"nativeInvoke","operation":operation,"inputs":inputs})["result"]

    def test_literal_unicode_span_and_missing_suffix(self):
        literal="Zoë won. ?"
        reading={"clauses":[{"span":{"start":0,"end":8,"text":"Zoë won."},"classification":"propositional",
            "mentions":[{"id":"local","kind":"entity","span":{"start":0,"end":3,"text":"Zoë"}}],
            "relations":[{"subject":"local","predicate":"result","object":{"literal":{"start":4,"end":7,"text":"won"}},
                "evidence":{"start":0,"end":8,"text":"Zoë won."},"commitment":"asserted","polarity":"positive",
                "speaker":None,"temporalEvidence":None,"references":[]}]}]}
        result=self.invoke("fixture.observe",{"literal":literal,"reading":reading})
        self.assertEqual(result["mentions"][0]["span"]["text"],"Zoë")
        self.assertEqual(result["relations"][0]["object"]["literal"]["text"],"won")
        self.assertEqual(result["unresolved"],[{"start":8,"end":10,"text":" ?"}])

    def test_opposite_assertions_remain_potential_and_quotations_do_not_enter_support(self):
        left={"eligible":True,"subject":{"kind":"proposed-correspondence","id":"same-provisional"},
            "predicate":{"property":"winner","cardinality":"single"},"object":{"kind":"exact-literal","value":"won"},
            "assertion":{"polarity":"positive","commitment":"asserted"},
            "source":{"original":{"sha256":"first"}},"position":{"start":0,"end":8}}
        right=deepcopy(left)
        right["source"]["original"]["sha256"]="second"
        right["assertion"]["polarity"]="negative"
        result=self.invoke("fixture.compare",{"left":left,"right":right})["result"]
        self.assertEqual(result["kind"],"potential-source-contradiction")
        self.assertFalse(result["temporalOverlapEstablished"])
        right["eligible"]=False
        right["assertion"]["commitment"]="attributed"
        self.assertIsNone(self.invoke("fixture.compare",{"left":left,"right":right})["result"])

    def test_strong_source_conflict_needs_typed_alignment_and_demonstrated_overlap(self):
        def claim(sha, start, end, value, work, lineage):
            return {"eligible":True,"subject":{"kind":"pinned-correspondence","namespace":"fixture","id":"resolved"},
                "predicate":{"property":"count","cardinality":"single"},"object":{"kind":"pinned-typed-value","value":value,
                    "unit":"count","valueType":"number"},"assertion":{"polarity":"positive","commitment":"asserted"},
                "source":{"original":{"sha256":sha}},"position":{"start":0,"end":10},
                "timeEvidence":{"status":"pinned","evidence":{"interval":{"timeline":"fixture","clock":"gregorian-day","start":start,"end":end}}},
                "lineageEvidence":{"status":"pinned","evidence":{"lineage":lineage,"work":work}}}
        left=claim("one",0,10,2,"capture-one","published-origin")
        right=claim("two",8,15,3,"capture-two","published-origin")
        overlap=self.invoke("fixture.compare",{"left":left,"right":right})["result"]
        self.assertEqual(overlap["kind"],"contradictory-source-assertions")
        self.assertTrue(overlap["temporalOverlapEstablished"])
        self.assertFalse(overlap["evidenceIndependenceEstablished"])
        right=claim("two",10,15,3,"capture-two","separate-origin")
        separate=self.invoke("fixture.compare",{"left":left,"right":right})["result"]
        self.assertEqual(separate["kind"],"distinct-pinned-times")
        self.assertFalse(separate["temporalOverlapEstablished"])
        self.assertTrue(separate["evidenceIndependenceEstablished"])

    def test_inference_retains_both_premises_and_is_suppressed_by_a_contested_source(self):
        def claim(sub,obj,mark,start,end):
            def identity(value):return {"kind":"pinned-correspondence","namespace":"fixture","id":value}
            return {"eligible":True,"subject":identity(sub),"object":identity(obj),
                "predicate":{"property":"inside"},"assertion":{"polarity":"positive"},"anchor":{"sha256":mark},
                "timeEvidence":{"status":"pinned","evidence":{"interval":{"timeline":"fixture","clock":"gregorian-day","start":start,"end":end}}}}
        first=claim("a","b","a",0,10)
        second=claim("b","c","b",6,14)
        established=self.invoke("fixture.infer",{"claims":[first,second],"comparisons":[]})["result"]
        self.assertEqual(len(established),1)
        self.assertEqual(established[0]["premises"],[first,second])
        self.assertEqual(established[0]["interval"]["start"],{"numerator":6,"denominator":1})
        self.assertFalse(established[0]["externalTruthAsserted"])
        self.assertEqual(self.invoke("fixture.infer",{"claims":[first,second],
            "comparisons":[{"kind":"potential-source-contradiction","left":first,"right":{**first,"anchor":{"sha256":"third"}}}]})["result"],[])

    def test_writer_cannot_swap_the_subject_or_promote_an_attributed_source_to_world_fact(self):
        subject={"kind":"pinned-correspondence","namespace":"fixture","id":"original-subject"}
        object_={"kind":"exact-literal","value":"won"}
        evidence={"subject":subject,"object":object_,"predicate":{"property":"winner"},
            "assertion":{"polarity":"positive"},"anchor":{"sha256":"original","startScalar":0,"endScalar":8}}
        claim={"kind":"source-assertion","reference":"named-source","subject":subject,"object":object_,
            "predicate":"winner","polarity":"positive"}
        args={"claim":claim,"clause":{"commitment":"asserted"},
            "memory":{"factualContext":{"assertions":{"named-source":evidence}}}}
        result=self.invoke("fixture.attribution",args)
        self.assertEqual(result["status"],"supported-attributed-source")
        self.assertEqual(result["support"],[])
        self.assertFalse(result["worldFactEstablished"])
        args["claim"]={**claim,"subject":{**subject,"id":"substituted-subject"}}
        self.assertEqual(self.invoke("fixture.attribution",args)["status"],"changed-attributed-source-assertion")
