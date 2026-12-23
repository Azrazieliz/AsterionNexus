"""Portable owned causality, protected continuity and semantic parse-back."""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function,schema_object
from .production_native import length,arithmetic,integer,native_invocation,native_result,uuid_functions,value_functions
from .identification_native import filter_,all_,keys,object_,scoped_request,bounded_array


def discourse_program(namespace,plan,operations):
    from .document_exports import selected_export as document_export
    entries={key:operations[name] for key,name in plan["entries"].items()}
    required={"context","plan","plan_context","document","revision","semantic_parser","source_decode","claim_tokens","judge","export"}
    if not required<=entries.keys():
        raise OwnedFault("incomplete_plan","Native Writing requires its actual causal and entailment mechanisms")
    calibration=plan["semantic_calibration"]
    if not calibration.get("calibration_revision") or not calibration.get("evidence") or calibration.get("temperature",0)<=0 or not 0<calibration.get("acceptance_probability",0)<1:
        raise OwnedFault("unacquired","Native parse-back requires actual independent calibration")
    from .document_revision_native import revision_functions
    from .narrative_native import narrative_functions
    from .semantic_native import semantic_functions
    from .discourse_search_native import discourse_search_functions
    from .writing_language_native import writing_language_functions
    from .writing_factual_context_native import factual_writing_functions
    functions={**uuid_functions(),**value_functions(),**narrative_functions(plan["discourse_limits"]),**revision_functions(namespace,entries,plan["revision_limits"])}
    functions.update(semantic_functions(namespace,entries,plan))
    functions.update(discourse_search_functions(namespace,entries,plan))
    functions.update(writing_language_functions(namespace,plan))
    functions.update(factual_writing_functions(namespace,plan,operations))
    language_role=var("writing_language")
    locale=get(language_role,"/locale")
    language_profile=get(language_role,"/profile")
    language_trace=record(locale=locale,modelLanguage=get(language_profile,"/modelLanguage",None),
        calibrationRevision=get(language_profile,"/calibrationRevision",None),requested=get(language_role,"/explicit"))
    functions["discourse.memory"]=function(["inputs"],bind([
        ("handle",get(var("inputs"),"/memoryHandle",None)),
    ],branch(compare("eq",var("handle"),const(None)),
        get(var("inputs"),"/nativeMemory",{"entities":{},"assertions":{},"events":{}}),bind([
            ("selected",{"op":"native.query","request":scoped_request(var("handle"),operation=const("get"),kind=const("objects"),
                id=get(var("handle"),"/object"),pointer=get(var("inputs"),"/memoryPointer"))}),
        ],get(require({"op":"and","items":[get(var("selected"),"/complete"),compare("eq",length(get(var("selected"),"/records")),const(1))]},
            at(get(var("selected"),"/records"),const(0)),"actual-pinned-narrative-memory"),"/value")))))
    from .semantic_relations_native import connect_memory
    connect_memory(functions)
    functions["discourse.capture"]=function(["inputs","memory","source_document","perspective","language","facts"],
        record(instruction=get(var("inputs"),"/instruction"),nativeMemory=var("memory"),
            sourceText=branch(compare("eq",var("source_document"),const(None)),const(None),get(var("source_document"),"/text")),
            protected=get(var("inputs"),"/protectedAssertions",[]),protectedSpans=get(var("inputs"),"/protectedSpans",[]),
            revisionSelection=get(var("inputs"),"/revisionEditSpans",[]),
            documentContext=get(var("inputs"),"/documentContext",None),narrativePerspective=var("perspective"),writingLanguage=var("language"),
            factualContext=var("facts")))
    inputs={"op":"input","path":""}
    factual_context=call("writing.factual-context",get(inputs,"/factualSources",None))
    if plan.get("plans_only"):
        body=bind([
            ("source_document",call("revision.source",inputs)),
            ("memory",call("discourse.memory",inputs)),
            ("perspective",call("perspective.scope",var("memory"),get(inputs,"/narrativePerspective",None))),
            ("writing_language",call("writing.locale",get(inputs,"/writingLocale",None))),
            ("facts",factual_context),
            ("captured",call("discourse.capture",inputs,var("memory"),var("source_document"),var("perspective"),language_trace,var("facts"))),
            ("frontier",call("discourse.frontier",var("memory"),var("captured"),get(inputs,"/protectedAssertions",[]),const(True))),
            ("options",call("writing.distinct-plan-options",get(var("frontier"),"/options"))),
        ],record(
            state=branch(compare("gt",length(var("options")),const(1)),const("structurally-distinct-feasible-plans"),
                branch(compare("eq",length(var("options")),const(1)),const("one-distinct-feasible-plan"),const("unresolved-plan-frontier"))),
            alternatives=var("options"),trace=get(var("frontier"),"/trace"),
            literalProductionPerformed=const(False),canonicalWrite=const(False)))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
    if plan.get("reading_only"):
        body=bind([
            ("source",call("revision.source",inputs)),
            ("literal",get(require(compare("ne",var("source"),const(None)),var("source"),"reading-requires-an-actual-literal-source"),"/text")),
            ("literal_bound",require(compare("le",{"op":"text.byte-length","value":var("literal")},const(plan["semantic_limits"]["maximum_text_bytes"])),
                const(True),"bounded-complete-Writing-observation-literal")),
            ("literal_sha256",get(native_invocation(namespace,entries["export"],record(text=var("literal"))),"/result/sha256")),
            ("memory",call("discourse.memory",inputs)),
            ("perspective",call("perspective.scope",var("memory"),get(inputs,"/narrativePerspective",None))),
            ("writing_language",call("writing.locale",get(inputs,"/writingLocale",None))),
            ("facts",factual_context),
            ("scope",merge(var("memory"),record(narrativePerspective=var("perspective"),writingLanguage=language_trace,factualContext=var("facts")))),
            ("parse",call("semantic.parse",var("literal"),var("scope"),get(inputs,"/interpretationFocus",""),
                get(inputs,"/permittedAmbiguities",[]))),
        ],record(
            status=branch(compare("gt",get(var("parse"),"/ambiguity/distinctMeanings"),const(1)),const("multiple-supported-readings"),
                branch(get(var("parse"),"/compatible"),const("one-supported-reading"),const("insufficient-compatible-evidence"))),
            interpretation=var("parse"),perspective=var("perspective"),writingLanguage=language_trace,
            literalIdentity={"op":"digest","domain":"owned-E07-interpretation-literal","value":var("literal")},
            literalSha256=var("literal_sha256"),
            source=get(var("source"),"/source/handle",None),
            nativeMemoryRevision={"op":"digest","domain":"owned-E07-interpretation-memory","value":var("memory")},
            canonicalWrite=const(False),executedRequestedOperation=const(False)))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
    functions["plan_schema"]=function(["memory"],call("narrative.schema",var("memory")))
    functions["judge_claim"]=function(["text","claim","event","context","mask"],bind([
        ("tokens",get(native_invocation(namespace,entries["claim_tokens"],record(captured=record(text=var("text"),claim=var("claim"),time=get(var("event"),"/time")))),"/result/tokens")),
        ("logits",get(native_invocation(namespace,entries["judge"],record(tokens=var("tokens"),native=var("context"),native_mask=var("mask"))),"/result/outputs/logits/values")),
        ("maximum",{"op":"fold","value":var("logits"),"initial":at(var("logits"),const(0)),"body":arithmetic("max",var("acc"),var("item"))}),
        ("weights",map_(var("logits"),"value",arithmetic("exp",arithmetic("div",arithmetic("sub",var("value"),var("maximum")),const(calibration["temperature"]))))),
        ("total",{"op":"fold","value":var("weights"),"initial":const(0),"body":arithmetic("add",var("acc"),var("item"))}),
        ("probabilities",map_(var("weights"),"value",arithmetic("div",var("value"),var("total")))),
        ("winner",{"op":"fold","value":const([0,1,2]),"initial":const(0),"body":branch(compare("gt",at(var("probabilities"),var("item")),at(var("probabilities"),var("acc"))),var("item"),var("acc"))}),
    ],record(claim=var("claim"),event=get(var("event"),"/id"),probabilities=var("probabilities"),
        status=branch(compare("ge",at(var("probabilities"),var("winner")),const(calibration["acceptance_probability"])),at(const(["entailed","contradicted","unknown"]),var("winner")),const("unknown")),
        calibration=const(calibration["calibration_revision"]),canonical_acceptance=const(False),source=const("owned-semantic-inference"))))
    learned_document=bind([
        ("documents",get(native_invocation(namespace,entries["document"],record(context_tensor=get(var("condition"),"/context"),context_mask=get(var("condition"),"/mask"))),"/result")),
    ],call("choose",var("documents"),get(inputs,"/seed"),get(inputs,"/deterministic",False)))
    grammar_mode=compare("eq",get(inputs,"/realizationMode","learned"),const("synchronous-grammar"))
    original_document=learned_document
    localized=compare("ne",locale,const(None))
    can_localize=compare("ne",get(language_profile,"/grammarObject",None),const(None))
    grammar_variant=var("grammar_variant")
    local_grammar=call("writing.language-asset",get(language_profile,"/grammarObject"),locale,const("linguistics:synchronous-grammar"))
    local_morphology=branch(compare("eq",get(language_profile,"/morphologyObject",None),const(None)),const({}),
        record(morphology=get(call("writing.language-asset",get(language_profile,"/morphologyObject"),locale,
            const("linguistics:productive-morphology")),"/morphology")))
    if "grammar_tree" in entries or "grammar_tree_locale" in entries:
        conditioned=record(context_tensor=get(var("condition"),"/context"),context_mask=get(var("condition"),"/mask"))
        legacy_trees=get(native_invocation(namespace,entries["grammar_tree"],conditioned),"/result") if "grammar_tree" in entries else const(None)
        locale_trees=get(native_invocation(namespace,entries["grammar_tree_locale"],merge(conditioned,record(value_schema=get(grammar_variant,"/treeSchema")))),
            "/result") if "grammar_tree_locale" in entries else const(None)
        grammar_document=bind([
            ("grammar_variant",branch(localized,local_grammar,const(None))),
            ("grammar",branch(localized,merge(get(grammar_variant,"/grammar"),local_morphology),const(plan.get("synchronous_grammar")))),
            ("trees",branch(localized,locale_trees,legacy_trees)),
            ("tree",call("choose",var("trees"),get(inputs,"/seed"),get(inputs,"/deterministic",False))),
            ("realized",{"op":"text.realize-grammar","grammar":var("grammar"),"tree":get(var("tree"),"/value"),
                "events":map_(get(var("plan"),"/events"),"event",get(var("event"),"/id"))}),
        ],require(compare("eq",get(var("realized"),"/state"),const("realized")),
            record(value=record(text=get(var("realized"),"/text")),tokens=get(var("tree"),"/tokens"),grammar=var("realized"),semanticTree=get(var("tree"),"/value")),
            "complete-acquired-synchronous-grammar-realization"))
        original_document=branch(grammar_mode,grammar_document,learned_document)
    values=[
        ("source_document",call("revision.source",inputs)),
        ("revision_scope",get(inputs,"/revisionEditSpans",[])),
        ("revision_scope_admitted",require({"op":"or","items":[compare("eq",length(var("revision_scope")),const(0)),
            compare("ne",var("source_document"),const(None))]},const(True),"an-exact-revision-selection-needs-its-original-document")),
        ("writing_language",call("writing.locale",get(inputs,"/writingLocale",None))),
        ("realization_scope",require({"op":"or","items":[compare("eq",get(inputs,"/realizationMode","learned"),const("learned")),
            {"op":"and","items":[grammar_mode,branch(localized,can_localize,const("grammar_tree" in entries)),compare("eq",var("source_document"),const(None))]}]},const(True),
            "requested-owned-realization-mode-available")),

        ("memory",call("discourse.memory",inputs)),
        ("perspective",call("perspective.scope",var("memory"),get(inputs,"/narrativePerspective",None))),
        ("facts",factual_context),
        ("captured",call("discourse.capture",inputs,var("memory"),var("source_document"),var("perspective"),language_trace,var("facts"))),
        ("planning",call("discourse.search",var("memory"),var("captured"),get(inputs,"/protectedAssertions",[]),
            get(inputs,"/seed"),get(inputs,"/deterministic",False),get(inputs,"/writingPlanChoice",None))),
        ("encoded",get(var("planning"),"/encoded")),
        ("selected",get(var("planning"),"/selected")),
        ("plan",get(var("selected"),"/value")),
        ("causal",get(var("selected"),"/causal")),
        ("tokens",call("padded_tokens",get(var("selected"),"/tokens"),const(plan["plan_capacity"]))),
        ("condition",get(native_invocation(namespace,entries["plan_context"],record(tokens=var("tokens"),native=get(var("encoded"),"/context"),native_mask=get(var("encoded"),"/mask"))),"/result/outputs")),
        ("semantic_memory",merge(get(var("causal"),"/memory"),record(narrativePerspective=var("perspective"),writingLanguage=language_trace,factualContext=var("facts")))),
        ("revision",branch(compare("eq",var("source_document"),const(None)),const(None),call("revision.realize",get(var("source_document"),"/text"),var("semantic_memory"),var("plan"),
            get(inputs,"/protectedSpans",[]),var("revision_scope"),get(inputs,"/instruction"),get(inputs,"/seed"),get(inputs,"/deterministic",False)))),
        ("document",branch(compare("eq",var("revision"),const(None)),original_document,record(value=record(text=get(var("revision"),"/text")),tokens=get(var("revision"),"/tokens")))),
        ("text",get(var("document"),"/value/text")),
        ("semantic_protected",concat(get(inputs,"/semanticProtectedSpans",[]),branch(compare("eq",var("revision"),const(None)),const([]),
            call("semantic.rebase",get(var("revision"),"/protected"),get(var("revision"),"/correspondence"))))),
        ("semantic_selection",branch(compare("eq",var("revision"),const(None)),const([]),
            call("revision.shift-selection",var("revision_scope"),var("revision")))),
        ("corrected",call("semantic.correct",var("text"),var("semantic_memory"),get(inputs,"/instruction"),get(inputs,"/permittedAmbiguities",[]),
            var("semantic_protected"),var("semantic_selection"),get(inputs,"/seed"))),
        ("text",get(var("corrected"),"/text")),
        ("witnesses",{"op":"fold","value":get(var("plan"),"/events"),"itemName":"event","initial":const([]),
            "body":concat(var("acc"),map_(concat(get(var("event"),"/preconditions"),get(var("event"),"/effects")),"claim",
                call("judge_claim",var("text"),var("claim"),var("event"),get(var("condition"),"/context"),get(var("condition"),"/mask"))))}),
        ("consistent",require(all_(var("witnesses"),"witness",compare("ne",get(var("witness"),"/status"),const("contradicted"))),const(True),"semantic-parse-back-contradiction")),
        ("encoded_output",document_export(namespace,entries,inputs,var("text"))),
        ("result_extent",require(compare("le",{"op":"bytes.length","bytes":get(var("encoded_output"),"/bytes")},const(plan["revision_limits"]["maximum_result_bytes"])),const(True),"complete-document-result-resource-profile")),
    ]
    retained=record(text=var("text"),plan=var("plan"),planTokens=get(var("selected"),"/tokens"),tokens=get(var("document"),"/tokens"),
        narrativeMemory=get(var("causal"),"/memory"),sourceMemory=var("memory"),causalTrace=var("causal"),semanticWitnesses=var("witnesses"),
        narrativePerspective=var("perspective"),writingLanguage=language_trace,factualContext=var("facts"),
        revision=var("revision"),sourceDocument=var("source_document"),
        duplexSemantics=var("corrected"),grammarRealization=get(var("document"),"/grammar",None),semanticTree=get(var("document"),"/semanticTree",None),
        grammarSurfacePreserved=branch(grammar_mode,compare("eq",var("text"),get(var("document"),"/value/text")),const(None)),
        planSearch=get(var("planning"),"/trace"),writingPlanChoice=get(inputs,"/writingPlanChoice",None),
        comparedPlanAlternatives=get(var("planning"),"/alternatives"),
        seed=get(inputs,"/seed"),ownedOperations=const(entries),empiricalAcceptance=const("pending"))
    if plan.get("continuation_protocol") == "asterion.continuation/1":
        from .document_continuation_native import document_task_program
        return document_task_program(namespace,plan,entries,functions,bind(values,retained))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,
        "body":bind(values,native_result("E07",namespace,plan,payload=retained,construction=retained,encoded=var("encoded_output"),format_=get(var("encoded_output"),"/format"),medium="media:text"))}
