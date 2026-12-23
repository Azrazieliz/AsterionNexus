from hashlib import sha256
import unittest

from asterion.knowledge_providers import C, compile_methodology_validation
from asterion.knowledge_written_methodology import bind_written_source, compile_written_evaluation
from asterion.owned.contracts import OwnedFault


def model():
    source = "Clearance ≥ 900 mm. Prefer oak."
    return {
        "authority": "authored-method",
        "invariants": {"safe-base": {"scope": "graph", "authority": "authored-method", "predicate": C(True)}},
        "writtenPolicy": {"schema": "asterion.written-method-rules/1", "source": source, "rules": [
            {"id": "opening", "kind": "constraint", "span": {"startByte": 0, "endByte": 21},
             "condition": {"from": "native", "path": "/clearance", "op": "ge", "value": 900, "unit": "mm"},
             "exceptions": [{"from": "case", "path": "/shallow", "op": "eq", "value": True}]},
            {"id": "finish", "kind": "preference", "span": {"startByte": 22, "endByte": 33},
             "condition": {"from": "native", "path": "/material", "op": "eq", "value": "oak"}},
        ]},
    }


class WrittenMethodologyLowering(unittest.TestCase):
    def test_exact_source_is_required_before_case_rule_lowering(self):
        value = model()
        source = value["writtenPolicy"]["source"]
        raw = source.encode("utf-8")
        evidence = {"role": "written-methodology", "mime": "text/plain", "text": source,
                    "bytes": len(raw), "sha256": sha256(raw).hexdigest()}
        bind_written_source(value, [evidence])
        for bad in ([], [evidence, evidence], [{**evidence, "text": source + "\n"}]):
            with self.assertRaises(OwnedFault):
                bind_written_source(value, bad)
        with self.assertRaises(OwnedFault):
            bind_written_source({}, [evidence])
        value["writtenPolicy"].pop("source")
        bind_written_source(value, [evidence])
        self.assertEqual(value["writtenPolicy"]["source"], source)
        value["writtenPolicy"]["source"] += "\n"
        with self.assertRaises(OwnedFault):
            bind_written_source(value, [evidence])
        value["writtenPolicy"].pop("source")
        with self.assertRaises(OwnedFault):
            bind_written_source(value, [{**evidence, "sha256": "0" * 64}])

    def test_signed_validation_wires_written_constraints_without_changing_legacy_abi(self):
        value = model()
        compiled = compile_methodology_validation(value)["body"]
        evaluator = compiled["bindings"][-1]
        self.assertEqual(evaluator["name"], "writtenEvaluation")
        self.assertEqual(evaluator["value"], compile_written_evaluation(value["writtenPolicy"]))
        self.assertIn("writtenEvaluation", compiled["body"]["fields"])
        self.assertIn("/constraintsSatisfied", str(compiled["body"]["fields"]["valid"]))
        value.pop("writtenPolicy")
        legacy = compile_methodology_validation(value)["body"]
        self.assertNotIn("writtenEvaluation", legacy["body"]["fields"])

    def test_written_proportion_uses_two_observed_dimensions_without_pairs(self):
        text = "Width must be at least twice the height."
        source = text.encode("utf-8")
        bindings = [{"name": name, "from": "native", "path": "/" + name, "type": "integer", "unit": "mm"}
                    for name in ("width", "height")]
        method = {"writtenObservationBindings": bindings}
        bind_written_source(method, [{"role": "written-methodology", "mime": "text/plain", "text": text,
            "bytes": len(source), "sha256": sha256(source).hexdigest()}])
        policy = method["writtenPolicy"]
        self.assertEqual(policy["schema"], "asterion.written-method-rules/3")
        condition = policy["rules"][0]["condition"]["ratio"]
        self.assertEqual((condition["left"]["path"], condition["right"]["path"]), ("/width", "/height"))
        self.assertEqual((condition["numerator"], condition["denominator"], condition["op"]), (2, 1, "ge"))
        self.assertIn("ratioRight", str(compile_methodology_validation({**model(), **method})))
        with self.assertRaises(OwnedFault):
            compile_written_evaluation({**policy, "schema": "asterion.written-method-rules/2"})
        bindings[0]["unit"] = "cm"
        with self.assertRaises(OwnedFault):
            bind_written_source({"writtenObservationBindings": bindings}, [{"role": "written-methodology",
                "mime": "text/plain", "text": text, "bytes": len(source), "sha256": sha256(source).hexdigest()}])

    def test_procedure_uses_an_observed_trace_and_preserves_equivalent_order(self):
        surface = {"name": "surface preparation", "type": "sequence", "from": "native", "path": "/surfaceSteps",
                   "values": {"sanding": "sand", "finishing": "finish"}}
        def policy(text, bindings):
            raw = text.encode("utf-8")
            method = {"writtenObservationBindings": bindings}
            bind_written_source(method, [{"role": "written-methodology", "mime": "text/plain", "text": text,
                                          "bytes": len(raw), "sha256": sha256(raw).hexdigest()}])
            compile_written_evaluation(method["writtenPolicy"])
            return method["writtenPolicy"]
        first = policy("Sanding must come before finishing.", [surface])
        paraphrase = policy("Finishing must occur after sanding in surface preparation.", [surface])
        reverse = policy("Finishing must occur before sanding.", [surface])
        self.assertEqual(first["schema"], "asterion.written-method-rules/4")
        condition = first["rules"][0]["condition"]
        self.assertEqual(condition, paraphrase["rules"][0]["condition"])
        self.assertEqual(condition["procedure"]["before"], "sand")
        self.assertEqual(reverse["rules"][0]["condition"]["procedure"]["before"], "finish")
        rival = {**surface, "name": "repair", "path": "/repair"}
        with self.assertRaises(OwnedFault):
            policy("Sanding must come before finishing.", [surface, rival])
        self.assertEqual(condition, policy("Sanding must come before finishing in surface preparation.",
                                           [rival, surface])["rules"][0]["condition"])
        with self.assertRaises(OwnedFault):
            compile_written_evaluation({**first, "schema": "asterion.written-method-rules/3"})

    def test_owner_document_changes_the_actual_leaf_call_order_without_examples(self):
        from asterion.knowledge_methodology_concepts import compile_concept_materialization
        from asterion.knowledge_written_methodology import ordered_leaf_operations, owned_procedure_leaves
        def build(text, barrier=False):
            entry = {"name": "surface process", "fragment": {"initial": True},
                     "constructionOperations": ["finish", "sand"], "constructionBindings":
                     {"finish": {"label": "finishing"}, "sand": {"label": "sanding"}}}
            if barrier:
                entry["constructionBindings"]["finish"]["kind"] = "validate"
            else:
                for step in entry["constructionBindings"].values():
                    step.update(kind="construct", inputs={"state": C({})}, resultPath="/native")
            entries = {"surface-prep": entry}
            method = {"taxonomy": {"entries": entries}}
            source = text.encode("utf-8")
            bind_written_source(method,[{"role":"written-methodology","text":text,"mime":"text/plain",
                                         "bytes":len(source),"sha256":sha256(source).hexdigest()}])
            if barrier:
                return ordered_leaf_operations(method,entries)
            self.assertEqual(owned_procedure_leaves(method), ["surface-prep"])
            contract = {"inputs": {"state": {}}, "outputs": {"native":{}, "receiverModified":{}}}
            program = compile_concept_materialization(method,"profile",
                {"finish": ("finish-operation", contract), "sand": ("sand-operation", contract)})
            native_body = program["functions"]["methodology.leaf/surface-prep"]["body"]
            chain = next(row["value"] for row in native_body["value"]["bindings"] if row["name"] == "materialized")
            self.assertEqual(chain["op"], "fold")
            order = []
            for ordinal in chain["value"]["value"]:
                dispatch = chain["body"]["then"]
                while dispatch["op"] == "if":
                    split = dispatch["condition"]["args"][1]["value"]
                    dispatch = dispatch["then" if ordinal < split else "else"]
                self.assertEqual(dispatch["op"], "call")
                step = program["functions"][dispatch["name"]]["body"]
                operation = next(p["value"]["request"]["fields"]["operation"]["value"]
                    for p in step["bindings"] if p["name"] == "call")
                order.append(operation)
            return order
        self.assertEqual(build("Sanding must come before finishing in surface process."),
                         ["sand-operation","finish-operation"])
        self.assertEqual(build("Sanding must come after finishing in surface process."),
                         ["finish-operation","sand-operation"])
        self.assertEqual(build("Sanding must come before finishing in surface process and finishing must come after sanding in surface process."),
                         ["sand-operation","finish-operation"])
        self.assertEqual(build("Sanding must come before finishing in surface process or finishing must come before sanding in surface process."),
                         ["finish-operation","sand-operation"])
        with self.assertRaises(OwnedFault):
            build("Sanding must come before finishing in surface process.", barrier=True)

    def test_authored_procedures_and_dimensions_share_the_same_original(self):
        leaf = {"constructionOperations": ["sand", "finish"]}
        method = {"taxonomy": {"entries": {"surface": leaf}},
                  "writtenObservationBindings": [
                      {"name":"width","type":"integer","from":"native","path":"/width","unit":"mm"}]}
        # The same document can refer to an existing typed measurement and
        # use the separate procedure name derived from actual owned operations.
        source = "Width must be at least 3 mm. Sand must come before finish in surface."
        raw = source.encode("utf-8")
        bind_written_source(method,[{"role":"written-methodology","text":source,"mime":"text/plain",
                                     "bytes":len(raw),"sha256":sha256(raw).hexdigest()}])
        policy = method["writtenPolicy"]
        self.assertEqual(policy["rules"][0]["condition"]["path"], "/width")
        self.assertEqual(policy["rules"][1]["condition"]["procedure"]["trace"]["path"], "/writtenProcedures/surface")
        self.assertEqual(policy["schema"], "asterion.written-method-rules/4")
        compile_written_evaluation(policy)

    def test_written_reference_fidelity_compares_actual_categorical_observations(self):
        text = "Result material must match reference material. Result symmetry should match reference symmetry."
        options = {"amber": "material.amber", "wood": "material.wood"}
        bindings = [
            {"name": "result material", "from": "native", "path": "/material", "type": "string", "values": options},
            {"name": "reference material", "from": "case", "path": "/material", "type": "string", "values": options},
            {"name": "result symmetry", "from": "native", "path": "/symmetry", "type": "boolean"},
            {"name": "reference symmetry", "from": "case", "path": "/symmetry", "type": "boolean"},
        ]
        raw = text.encode("utf-8")
        method = {"writtenObservationBindings": bindings}
        bind_written_source(method,[{"role":"written-methodology","text":text,"mime":"text/plain",
            "bytes":len(raw),"sha256":sha256(raw).hexdigest()}])
        policy = method["writtenPolicy"]
        self.assertEqual(policy["schema"], "asterion.written-method-rules/6")
        self.assertEqual(policy["rules"][0]["condition"]["compare"], {
            "left":{"from":"native","path":"/material"}, "right":{"from":"case","path":"/material"},
            "op":"eq","type":"string"})
        self.assertEqual(policy["rules"][1]["kind"], "preference")
        self.assertEqual(policy["rules"][1]["condition"]["compare"]["type"], "boolean")
        program = compile_written_evaluation(policy)
        self.assertIn("compareRight", str(program))
        with self.assertRaises(OwnedFault):
            compile_written_evaluation({**policy, "schema":"asterion.written-method-rules/5"})
        bindings[1]["values"] = {"unrelated": "different.domain"}
        with self.assertRaises(OwnedFault):
            bind_written_source({"writtenObservationBindings":bindings},
                [{"role":"written-methodology","text":text,"mime":"text/plain",
                  "bytes":len(raw),"sha256":sha256(raw).hexdigest()}])

    def test_written_document_sections_ground_review_without_dropping_prose(self):
        from asterion.knowledge_written_document import DocumentIndex
        from asterion.knowledge_written_induction import review_written_rules, induce_written_rules
        text = "# Methodology \u03b1\r\n## Preferences\r\nMaterial is oak.\r\n### Detail\r\nClearance must be at least 900 mm.\r\n## Explanation\r\nThis is a contextual statement."
        bindings = [
            {"name":"material","from":"native","path":"/material","type":"string"},
            {"name":"clearance","from":"native","path":"/clearance","type":"integer","unit":"mm"},
        ]
        index=DocumentIndex(text)
        rows=review_written_rules(text,bindings)
        self.assertEqual(rows["document"],index.document)
        self.assertEqual([r["kind"] for r in rows["rules"]],["preference","constraint"])
        self.assertEqual(len(rows["unresolved"]),1)
        span=rows["unresolved"][0]["span"]
        self.assertEqual(text.encode()[span["startByte"]:span["endByte"]].decode(),"This is a contextual statement.")
        self.assertEqual(index.at(span["startByte"])["title"],"Explanation")
        self.assertEqual(index.document["sourceSha256"],sha256(text.encode()).hexdigest())
        with self.assertRaises(OwnedFault):
            induce_written_rules(text,bindings)
        self.assertEqual(induce_written_rules(text.split("## Explanation")[0],bindings)["rules"][0]["kind"],"preference")

    def test_split_unicode_span_is_not_authored_evidence(self):
        policy = model()["writtenPolicy"]
        policy["rules"][0]["span"]["startByte"] = 11
        with self.assertRaises(OwnedFault):
            compile_written_evaluation(policy)


if __name__ == "__main__":
    unittest.main()
