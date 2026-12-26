"""Future native graph-cut and retained-document regressions; not executed here.

These authored counterexamples exercise the real portable runtime. They do not
instantiate trained writing competence or count as literary quality evidence.
"""
from copy import deepcopy
from pathlib import Path
import os
import tempfile
import unittest
import uuid

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget
from asterion.owned.creator import WorkItem
from asterion.owned.document_continuation_native import document_functions
from asterion.owned.resolver_native import call, const, get, record
from asterion.knowledge_providers import Assembly, Program, ordinary_contract
from test_knowledge_portable import native_fixture_budget


LIMITS = dict(maximum_units=8, maximum_obligations=8, maximum_references=32,
    maximum_label_bytes=128, maximum_instruction_bytes=512,
    maximum_document_bytes=8192, maximum_passage_bytes=1024,
    maximum_context_passages=3, maximum_context_bytes=2048)


class NativeDocumentContinuationTests(unittest.TestCase):
    def setUp(self):
        self.assertIn("ASTERION_NATIVE_LIBRARY", os.environ,
            "An explicitly authorized validation environment must supply its source-built native library.")
        self.library = NativeLibrary(os.environ["ASTERION_NATIVE_LIBRARY"])
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.namespace = str(uuid.uuid4())
        # Published Ed25519 test vector, never an owner credential.
        self.key = self.root / "test-signing-key"
        self.key.write_bytes(bytes.fromhex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        self.trust = {self.namespace: ["d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"]}

    def invoke(self, expression, limits=None, extra_functions=None, inputs=None):
        item = WorkItem("authored-document-regression", "K07", "original", None, (), self.namespace,
            "local-test-fixture", ("native-mathematical-regression",), {"export_policy": {}, "maximum_input_bytes": 32 << 20}, 7)
        assembly = Assembly(item, Budget(512 << 20, 1_000_000_000, 512 << 20), self.namespace)
        functions = document_functions(limits or LIMITS)
        # This fixture covers pure graph/continuity terms; the independently
        # acquired semantic-parser closure belongs to the later E07 fixture.
        functions.pop("document.recheck")
        functions.update(extra_functions or {})
        assembly.program("regression", Program(record(value=expression), functions),
            ordinary_contract("regression", "document-state", list((inputs or {}).keys()), ["value"]))
        profile=assembly.object("asterion.profile","asterion:profile",{"content":{},"data":{"taxonomy":{"families":{},"terms":{},"candidates":{}}},"operations":assembly.operations})
        native = assembly.finish()
        native["exports"]["asterion.profile"]={**native["profile_export"],"object":profile}
        path = self.root / (str(uuid.uuid4()) + ".asterion")
        self.library.construct({"construct": True, "edit": True, "path": str(path), "namespace": self.namespace,
            "profile": "K07", "budget": native_fixture_budget(), "signingKeyFile": str(self.key), "trustedKeys": self.trust,
            "records": native["records"], "chunks": native["chunks"], "exports": native["exports"],
            "ownedRoots": native["ownedRoots"], "evidenceRoots": [], "validationReceipts": []})
        with self.library.open(path, trustedKeys=self.trust, compute=True, budget=native_fixture_budget()) as session:
            return session.request({"method": "nativeInvoke", "operation": "regression", "inputs": inputs or {}})["result"]["value"]

    def memory(self):
        def event(identity, who):
            return {"id": identity, "participants": [who], "viewpoint": who, "causes": [], "preconditions": []}
        return {"entities": {"mira": {"name": "Mira", "source": None}, "sol": {"name": "Sol", "source": None},
                "unrelated": {"name": "Other", "source": None}},
            "assertions": {"mira/location": {"entity": "mira", "property": "location", "source": "arrival", "viewpoints": None}},
            "events": {"arrival": event("arrival", "mira"), "departure": event("departure", "sol"), "unrelated": event("unrelated", "unrelated")}}

    def test_exact_slice_closes_over_source_assertions_and_cross_passage_temporal_endpoints(self):
        memory = self.memory()
        relation = {"id": "before", "left": {"event": "arrival", "point": "end"},
            "right": {"event": "departure", "point": "start"}, "upper": -1, "source": "authored-order"}
        result = self.invoke(call("document.cut", const(memory), const([{"table": "entities", "id": "mira"}]), const([relation])))
        self.assertTrue(result["complete"])
        self.assertEqual(set(result["memory"]["entities"]), {"mira", "sol"})
        self.assertEqual(set(result["memory"]["events"]), {"arrival", "departure"})
        self.assertEqual(result["temporal"], [relation])
        self.assertEqual(memory, self.memory())

    def test_slice_exhaustion_is_an_explicit_failure_without_dropping_required_context(self):
        with self.assertRaises(Exception) as failed:
            self.invoke(call("document.cut", const(self.memory()), const([{"table": "entities", "id": "mira"}]), const([])),
                {**LIMITS, "maximum_references": 1})
        self.assertIn("document-dependency-slice-resource-profile", str(failed.exception))

    def test_prior_temporal_identity_cannot_silently_change_on_continuation(self):
        previous = {"id": "causal-order", "upper": 0, "left": {"event": "a", "point": "end"},
            "right": {"event": "b", "point": "start"}, "source": "authored"}
        self.assertEqual(self.invoke(call("document.temporal", const([previous]), const([previous]))), [previous])
        with self.assertRaises(Exception) as failed:
            self.invoke(call("document.temporal", const([previous]), const([{**previous, "upper": 1}])))
        self.assertIn("retained-cross-passage-temporal-constraint-identity", str(failed.exception))

    def test_literal_dependency_context_is_whole_unicode_and_not_a_lossy_summary(self):
        passages = [{"id": "first", "index": 0, "text": "A\u0301da arrived. 雪 stayed."},
                    {"id": "middle", "index": 1, "text": "Unselected passage."},
                    {"id": "previous", "index": 2, "text": "The preceding passage."}]
        unit = {"dependsOn": ["first"], "parent": None}
        result = self.invoke(call("document.context-passages", {"op":"input","path":"/passages"}, const(unit)),inputs={"passages":passages})
        self.assertEqual(result, [passages[0], passages[2]])
        with self.assertRaises(Exception) as failed:
            self.invoke(call("document.context-passages", {"op":"input","path":"/passages"}, const(unit)), {**LIMITS, "maximum_context_bytes": 5},inputs={"passages":passages})
        self.assertIn("all-required-literal-context-must-fit-without-truncation", str(failed.exception))

    def test_outline_rejects_forward_dependencies_and_missing_native_obligation_evidence(self):
        unit = {"id": "scene", "parent": None, "kind": "scene", "title": "Arrival", "instruction": "Describe the arrival.",
            "dependsOn": [], "references": [{"table": "entities", "id": "mira"}], "requiredEvidence": []}
        outline = {"units": [unit], "obligations": []}
        self.assertEqual(self.invoke(call("document.validate-outline", const(outline), const(self.memory()))), outline)
        bad = deepcopy(outline)
        bad["units"][0]["dependsOn"] = ["not-yet-written"]
        with self.assertRaises(Exception):
            self.invoke(call("document.validate-outline", const(bad), const(self.memory())))
        bad = deepcopy(outline)
        bad["obligations"] = [{"id": "missing", "instruction": "Resolve an unsupported fact.", "openedAt": "scene", "dueAt": "scene",
            "requiredEvidence": [{"table": "assertions", "id": "not-observed"}]}]
        with self.assertRaises(Exception):
            self.invoke(call("document.validate-outline", const(bad), const(self.memory())))

    def test_exact_focalizer_clock_is_not_story_access_for_everyone(self):
        from asterion.owned.narrative_perspective_native import perspective_functions
        functions=perspective_functions({"maximum_claims":16})
        fact={"viewpoints":[{"observer":"mira","learnedAt":12,"until":None},{"observer":"sol","learnedAt":28,"until":None}]}
        def visible(observer,time):
            return call("perspective.visible",const(fact),const({"mode":"limited","observer":observer,"asOf":time}),const(12))
        observed=self.invoke(record(mira=visible("mira",24),sol=visible("sol",24),later=visible("sol",28),
            unspecified=call("perspective.visible",const(fact),const(None),const(28))),extra_functions=functions)
        self.assertEqual(observed,{"mira":True,"sol":False,"later":True,"unspecified":False})

    def test_attributed_belief_keeps_its_observed_source_without_establishing_world_truth(self):
        from asterion.owned.narrative_native import narrative_functions
        from asterion.owned.resolver_native import bind,var
        memory=self.memory()
        memory["events"]["arrival"]["time"]=12
        memory["beliefs"]={"bridge-belief":{"observer":"mira","entity":"sol","property":"location","value":"bridge",
            "polarity":"positive","start":12,"end":None,"sourceEvent":"arrival"}}
        functions=narrative_functions({"maximum_claims":16,"maximum_events":8,"maximum_entities":8,"maximum_text_bytes":128})
        scope={"mode":"limited","observer":"mira","asOf":24}
        claim={"observer":"mira","entity":"sol","property":"location","value":"bridge","polarity":"positive","time":24}
        result=self.invoke(bind([
            ("roots",call("document.perspective-roots",const(memory),const(scope))),
            ("cut",call("document.cut",const(memory),var("roots"),const([]))),
        ],call("perspective.belief-check",get(var("cut"),"/memory"),const(claim))),extra_functions=functions)
        self.assertEqual(result["status"],"supported-attributed-belief")
        self.assertEqual(result["beliefIds"],["bridge-belief"])
        self.assertFalse(result["worldFactEstablished"])
        self.assertEqual(result["support"],[])

    def test_exact_causal_window_checks_middle_threats_and_touching_boundaries(self):
        from asterion.owned.narrative_causal_windows_native import causal_window_functions
        functions=causal_window_functions()
        requirement={"entity":"bridge","property":"open","value":True,"holds":"through-end"}
        crossing={"id":"cross","time":10,"duration":8}
        initial={"entity":"bridge","property":"open","value":True,"status":"observed","start":0,"end":14}
        def verify(extra):
            return self.invoke(call("narrative.window",const(crossing),const(requirement),
                const({"first":initial,**extra})),extra_functions=functions)
        admitted=verify({"refresh":{**initial,"start":14,"end":18},"closure":{**initial,"start":18,"end":None,"value":False}})
        self.assertTrue(admitted["valid"])
        self.assertEqual(admitted["assertions"],["first","refresh"])
        threatened=verify({"reopen":{**initial,"start":16,"end":18},
            "closure":{**initial,"start":14,"end":16,"value":False,"source":"tide"}})
        self.assertFalse(threatened["valid"])
        self.assertEqual(threatened["threats"],[{"id":"closure","event":"tide"}])
        self.assertFalse(verify({"unobserved-gap":{**initial,"start":15,"end":18}})["valid"])

    def test_goal_fulfillment_needs_real_causal_route_and_actor_evidence(self):
        from asterion.owned.narrative_native import narrative_functions
        functions=narrative_functions({"maximum_claims":16,"maximum_events":8,"maximum_entities":8,"maximum_text_bytes":128})
        memory=self.memory()
        memory["events"]={}
        memory["assertions"]={"hint":{"entity":"mira","property":"has-map","value":True,"status":"observed",
            "start":0,"end":None,"viewpoints":[{"observer":"mira","learnedAt":4,"until":None}]}}
        memory["goals"]={"crossing":{"actor":"mira","target":{"entity":"mira","property":"location","value":"east-bank"},"start":3,"deadline":24}}
        def action(id,time,causes=(),effects=()):
            return {"id":id,"time":time,"duration":2,"viewpoint":"mira","participants":["mira"],"causes":list(causes),
                "preconditions":[],"effects":list(effects),"purpose":"reach the east bank","discourse":"scene"}
        start=action("follow-map",8)
        start["intent"]={"actor":"mira","goal":"crossing","reasons":[{"kind":"perceived-world","entity":"mira",
            "property":"has-map","value":True,"polarity":"positive","assertion":"hint"}]}
        end=action("cross",19,["follow-map"],[{"id":"east","entity":"mira","property":"location","value":"east-bank"}])
        def replay(events):
            return self.invoke(call("narrative.apply",const(memory),const({"entities":[],"events":events,"temporal":[]}),const([])),
                extra_functions=functions)
        outcome=replay([start,end])["trace"][0]["intentOutcome"]
        self.assertEqual(outcome["state"],"actual-causal-fulfillment")
        self.assertEqual(outcome["witnesses"],[{"assertion":"east","sourceEvent":"cross"}])
        self.assertEqual(replay([start,{**end,"causes":[]}])["trace"][0]["intentOutcome"]["state"],"pending-authored-horizon")
        with self.assertRaises(Exception) as failed:
            replay([{**start,"time":3},end])
        self.assertIn("actor-visible-reasons",str(failed.exception))

    def test_material_ambiguity_is_not_decoder_order_or_deliberate_ambiguity(self):
        from asterion.owned.semantic_ambiguity_native import ambiguity_functions
        from asterion.owned.semantic_native import semantic_source_functions
        functions={**semantic_source_functions({"length_normalized_log_probability_coefficients":[0.,1.]}),**ambiguity_functions()}
        text="She left."
        literal={"start":0,"end":3,"text":"She"}
        def candidate(identity,order):
            return {"supportedInterpretation":True,"check":{"compatible":True},"reading":{"clauses":[{
                "span":{"start":0,"end":len(text),"text":text},"commitment":"asserted","speaker":None,
                "claims":[],"mentions":[{"span":literal,"alternatives":order,"selected":identity}]}]}}
        def compare(left,right,permissions=()):
            return self.invoke(call("semantic.material-ambiguity",const(text),const([left,right]),const(list(permissions))),
                extra_functions=functions)
        first=candidate("mira",["mira","sol"])
        self.assertEqual(compare(first,candidate("mira",["sol","mira"]))["distinctMeanings"],1)
        other=candidate("sol",["sol","mira"])
        ambiguous=compare(first,other)
        self.assertEqual(ambiguous["distinctMeanings"],2)
        self.assertTrue(all(row["span"]==literal for row in ambiguous["counterexamples"]))
        self.assertEqual(compare(first,other,[{**literal,"entities":["sol","mira"]}])["distinctMeanings"],1)

    def test_selected_unicode_literal_only_admits_scoped_edits_and_rebases_growth(self):
        from asterion.owned.document_revision_native import revision_functions
        from asterion.owned.resolver_native import bind,var
        limits={"maximum_edits":8,"maximum_source_scalars":128,"maximum_source_bytes":512,"maximum_result_bytes":512,
            "maximum_replacement_bytes":512,"maximum_references":8,"maximum_reference_bytes":128,"context_capacity":128}
        functions=revision_functions(self.namespace,{"source_decode":"unused","export":"unused","revision":"unused"},limits)
        original="Áda 雪 stayed."
        spans=[{"start":5,"end":6,"source":"雪"}]
        edit={"start":5,"end":6,"source":"雪","replacement":"風雨","references":[]}
        outside={"start":0,"end":0,"source":"","replacement":"changed ","references":[]}
        result=self.invoke(bind([
            ("scope",call("revision.selection",{"op":"input","path":"/literal"},const(spans))),
            ("revised",call("revision.apply",{"op":"input","path":"/literal"},const({"edits":[edit]}),const([]),get(var("scope"),"/guards"))),
        ],record(
            outside=call("revision.in-selection",const({"edits":[outside]}),const(spans)),
            text=get(var("revised"),"/text"),
            shifted=call("revision.shift-selection",const(spans),var("revised")))),extra_functions=functions,inputs={"literal":original})
        self.assertEqual(result["text"],"Áda 風雨 stayed.")
        self.assertEqual(result["shifted"],[{"start":5,"end":7,"source":"風雨"}])
        self.assertFalse(result["outside"])
        with self.assertRaises(Exception) as failed:
            self.invoke(call("revision.selection",{"op":"input","path":"/literal"},const([{**spans[0],"source":"wrong"}])),extra_functions=functions,inputs={"literal":original})
        self.assertIn("fresh-exact-selected-text",str(failed.exception))

    def test_explicit_locale_does_not_borrow_another_languages_default(self):
        from asterion.owned.writing_language_native import writing_language_functions
        directory={"default":"fr-FR","profiles":{
            "fr-FR":{"modelLanguage":"fr","calibrationRevision":"held-out-fr","grammarObject":"fr-grammar","morphologyObject":None},
            "ja-JP":{"modelLanguage":"ja","calibrationRevision":"held-out-ja","grammarObject":None,"morphologyObject":"ja-morphology"}}}
        functions=writing_language_functions(self.namespace,{"writing_languages":directory})
        default=self.invoke(call("writing.locale",const(None)),extra_functions=functions)
        exact=self.invoke(call("writing.locale",const("ja-JP")),extra_functions=functions)
        self.assertEqual(default["locale"],"fr-FR")
        self.assertFalse(default["explicit"])
        self.assertEqual(exact["profile"]["morphologyObject"],"ja-morphology")
        self.assertIsNone(exact["profile"]["grammarObject"])
        with self.assertRaises(Exception) as failed:
            self.invoke(call("writing.locale",const("ja")),extra_functions=functions)
        self.assertIn("requested-Writing-locale-needs-its-own-acquired-language",str(failed.exception))

    def test_variation_catalog_does_not_count_renaming_as_different_story(self):
        from asterion.owned.writing_variations_native import writing_variation_functions
        functions=writing_variation_functions()
        def candidate(temporary, place):
            event={"id":"temporarily-authored-"+temporary,"time":12,"duration":2,"viewpoint":temporary,"participants":[temporary],
                "preconditions":[],"effects":[{"id":"effect-"+temporary,"entity":temporary,"property":"location","value":place}],
                "causes":[]}
            return {"value":{"events":[event],"entities":[{"id":temporary,"name":"Camille","role":"courier"}],
                "structure":["arrival"],"changes":[]},"tokens":[1,2]}
        body=call("writing.distinct-plan-options",call("writing.plan-options",
            const([candidate("draft1","harbor"),candidate("draft2","harbor"),candidate("draft3","station")]),
            const(self.memory()),const({"instruction":"Use one of the feasible arrivals."})))
        options=self.invoke(body,extra_functions=functions)
        self.assertEqual(len(options),2)
        self.assertNotEqual(options[0]["semanticSignature"],options[1]["semanticSignature"])
        self.assertEqual([o["plan"]["events"][0]["effects"][0]["value"] for o in options],["harbor","station"])

class NativeDocumentStructuralTests(NativeDocumentContinuationTests):
    """Independent literal/correspondence checks; not literary acceptance."""
    def structure(self, expression, state):
        from asterion.owned.document_structural_native import structural_functions
        all_functions=structural_functions(self.namespace,{"document_continuation":LIMITS},{"document_outline":"authored-unused-outline"})
        pure={name:all_functions[name] for name in ("structure.pack","structure.local-guards","structure.guard-pieces","structure.protected")}
        return self.invoke(expression,extra_functions=pure,inputs={"state":state})

    def document(self, *, moved=False, cross=False):
        first="A\u0301da.";second="雪."
        text=first+"\n\n"+second
        def unit(identity,title):
            return {"id":identity,"parent":None,"kind":"scene","title":title,"instruction":title,"dependsOn":[],"references":[],"requiredEvidence":[]}
        units=[unit("a","First"),unit("b","Second")]
        source=[{"id":"a","start":0,"end":len(first),"text":first},
                {"id":"b","start":len(first)+2,"end":len(text),"text":second}]
        start,end=(3,len(first)+3) if cross else (0,2)
        guard={"start":start,"end":end,"source":text[start:end],"guardId":0}
        passages=[]
        for p in source:
            a=max(start,p["start"]);z=min(end,p["end"])
            pieces=[] if a>=z else [{"start":a-p["start"],"end":z-p["start"],"originalStart":a,"originalEnd":z,"source":text[a:z],"guardId":0}]
            passages.append({**p,"sourceGuards":pieces,"references":[],"originSpan":[p["start"],p["end"]],"revisionHistory":[]})
        return {"outline":{"units":list(reversed(units)) if moved else units,"obligations":[]},"passages":passages,
                "sourceDocument":{"text":text,"passages":source},"guards":[guard]}

    def test_move_preserves_exact_unicode_source_and_rebases_protected_scalar_range(self):
        from asterion.owned.resolver_native import bind,var
        state=self.document(moved=True)
        result=self.structure(bind([("packed",call("structure.pack",{"op":"input","path":"/state"}))],record(
            document=var("packed"),protected=call("structure.protected",{"op":"input","path":"/state"},var("packed")))),state)
        self.assertEqual(result["document"]["text"],"雪.\n\nA\u0301da.")
        self.assertEqual((result["protected"][0]["start"],result["protected"][0]["end"]),(4,6))
        self.assertEqual(result["document"]["passages"][1]["originSpan"],[0,5])

    def test_protected_range_across_two_passages_includes_exact_original_separator(self):
        from asterion.owned.resolver_native import bind,var
        state=self.document(cross=True)
        result=self.structure(bind([("packed",call("structure.pack",{"op":"input","path":"/state"}))],call("structure.protected",{"op":"input","path":"/state"},var("packed"))),state)
        self.assertEqual(result[0]["source"],"a.\n\n雪")
        self.assertEqual((result[0]["start"],result[0]["end"]),(3,8))
        moved=self.document(moved=True,cross=True)
        with self.assertRaises(Exception):
            self.structure(bind([("packed",call("structure.pack",{"op":"input","path":"/state"}))],call("structure.protected",{"op":"input","path":"/state"},var("packed"))),moved)

    def test_deleting_a_protected_passage_cannot_succeed_through_repacking(self):
        from asterion.owned.resolver_native import bind,var
        state=self.document();state["outline"]["units"]=state["outline"]["units"][1:]
        with self.assertRaises(Exception) as failed:
            self.structure(bind([("packed",call("structure.pack",{"op":"input","path":"/state"}))],call("structure.protected",{"op":"input","path":"/state"},var("packed"))),state)
        self.assertIn("protected-source-span-was-removed",str(failed.exception))

    def test_retained_protected_piece_must_match_the_actual_revised_text(self):
        from asterion.owned.resolver_native import bind,var
        state=self.document();state["passages"][0]["text"]="Ada changed."
        with self.assertRaises(Exception):
            self.structure(bind([("packed",call("structure.pack",{"op":"input","path":"/state"}))],call("structure.protected",{"op":"input","path":"/state"},var("packed"))),state)
