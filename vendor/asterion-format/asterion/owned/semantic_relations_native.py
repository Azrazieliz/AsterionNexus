"""File-owned open predicates used by actual Writing parse-back and repair.

The relational kernel provides inference. The existing acquired parser still
reads the completed literal text, and its independent calibration, ambiguity
checks, span coverage and correction loop remain authoritative.
"""
from __future__ import annotations

from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, merge, concat, require, function, schema_object
from .production_native import length, integer, scoped_request
from .identification_native import keys, filter_, all_
from .construction_native import flat


def relation_claim_schemas(label, scalar):
    signatures = get(var("memory"), "/relationMemory/signatures", {})
    predicate = var("relation_predicate")
    types = at(signatures, predicate)
    kind = var("relation_type")
    # The grammar permits only file-declared types and predicate names. The
    # kernel verifies exact role order and ground terms after decoding.
    term = record(oneOf=flat(map_({"op":"unique","value":types}, "relation_type", array(
        schema_object({"type": record(const=kind), "entity": label}),
        schema_object({"type": record(const=kind), "literal": scalar}),
        schema_object({"type": record(const=kind), "claim": const({"type": "string", "minLength": 64, "maxLength": 64})})))))
    arguments = branch(compare("eq", length(types), const(0)),
        const({"type": "array", "minItems": 0, "maxItems": 0, "items": {"type": "null"}}),
        record(type=const("array"), items=term, minItems=length(types), maxItems=length(types)))
    atom = schema_object({"predicate": record(const=predicate), "arguments": arguments,
                          "negative": const({"type": "boolean"}), "scope": label})
    return map_(keys(signatures), "relation_predicate", schema_object({"kind": const({"const": "relation"}), "atom": atom}))


def relation_functions():
    checks = {"op": "semantic.reason", "state": get(var("memory"), "/relationMemory"),
              "request": record(queries=array(get(var("claim"), "/atom")))}
    return {"semantic.relation": function(["claim", "memory", "clause"], bind([
        ("relational", checks),
        ("answer", at(get(var("relational"), "/answers"), const(0))),
        ("tier", branch(compare("eq",get(var("clause"),"/commitment"),const("quoted")),const("attributed"),const("established"))),
        ("evidence",at(var("answer"),var("tier"))),
        ("accepted", {"op": "and", "items": [get(var("relational"), "/complete"),
            compare("eq", get(var("evidence"), "/value"), const("supported"))]}),
    ], record(status=branch(var("accepted"), const("supported"), const("unsupported-relational-claim")),
              support=get(var("evidence"), "/supports"), relational=var("answer"),evidenceTier=var("tier"),
              worldFactEstablished=const(False),
              sourceMemoryRevision=get(var("relational"), "/memory/revision"), canonicalAcceptance=const(False))))}


def connect_claim_checker(functions):
    previous = functions["semantic.claim"]["body"]
    functions["semantic.claim"]["body"] = branch(
        compare("eq", get(var("claim"), "/kind"), const("relation")),
        merge(branch(compare("in", get(var("clause"), "/commitment"), const(["asserted","quoted"])),
                     call("semantic.relation", var("claim"), var("memory"),var("clause")),
                     const({"status": "nonasserted", "support": []})),
              record(claim=var("claim"), span=get(var("clause"), "/span"), canonicalAcceptance=const(False))), previous)


def coverage_functions():
    requirement = var("relation_requirement")
    clause = var("relation_clause")
    claim = var("relation_claim")
    commitment = get(requirement, "/commitment")
    relevant = filter_(get(var("reading"), "/clauses"), "relation_clause", {"op": "and", "items": [
        compare("eq", get(clause, "/commitment"), commitment),
        branch(compare("eq", commitment, const("quoted")),
            compare("eq", get(clause, "/speaker"), get(requirement, "/speaker", None)), const(True))]})
    facts = {"op": "unique", "value": flat(map_(relevant, "relation_clause",
        map_(filter_(get(clause, "/claims"), "relation_claim", compare("eq", get(claim, "/kind"), const("relation"))),
            "relation_claim", record(
                id={"op": "digest", "domain": "owned-E07-actual-literal-relation/1",
                    "value": record(text=var("relation_text_digest"), span=get(clause, "/span"), claim=claim)},
                origin=branch(compare("eq", commitment, const("hypothetical")), const("hypothesis"), const("source-assertion")),
                sources=array(var("relation_text_digest"), {"op": "digest", "domain": "owned-E07-actual-literal-span/1", "value": get(clause, "/span")}),
                atom=get(claim, "/atom")))))}
    return {"semantic.relation-coverage": function(["text", "reading", "memory"], bind([
        ("relation_text_digest", {"op": "digest", "domain": "owned-E07-actual-completed-text/1", "value": var("text")}),
    ], map_(get(var("memory"), "/relationRequirements", []), "relation_requirement", bind([
        ("relation_commitment", require(compare("in", commitment, const(["asserted", "quoted", "hypothetical"])),
            commitment, "explicit-desired-relational-commitment")),
        ("relation_observed", {"op": "semantic.reason", "state": const(None), "request": record(
            signatures=get(var("memory"), "/relationMemory/signatures"), addFacts=facts,
            addRules=get(var("memory"), "/relationMemory/rules", []), queries=array(get(requirement, "/atom")))}),
        ("relation_answer", at(get(var("relation_observed"), "/answers"), const(0))),
        ("relation_tier", branch(compare("eq", commitment, const("hypothetical")), const("hypothetical"), const("attributed"))),
    ], record(requirement=requirement, answer=var("relation_answer"),
        materialized={"op": "and", "items": [get(var("relation_observed"), "/complete"),
            compare("eq", get(at(var("relation_answer"), var("relation_tier")), "/value"), const("supported"))]},
        literalDigest=var("relation_text_digest"), observedFrom=const("actual-acquired-literal-parse"),
        independenceAuthenticated=const(False), independentAcceptance=const(False))))))}


def connect_output_coverage(functions):
    # Desired relations are queries only. They are never appended as observed
    # premises. This check sees completed literal clauses, so omission cannot
    # be disguised by a valid intended memory or construction plan.
    functions.update(coverage_functions())
    previous = functions["semantic.check"]["body"]
    wrapped = bind([
        ("literal_check", previous),
        ("relation_coverage", branch(get(var("literal_check"), "/completeLiteralCoverage"),
            call("semantic.relation-coverage", var("text"), var("reading"), var("memory")), const([]))),
        ("relation_errors", map_(filter_(var("relation_coverage"), "relation_result",
            {"op": "not", "value": get(var("relation_result"), "/materialized")}), "relation_result",
            record(code=const("unmaterialized-native-relation"),
                span=call("semantic.actual-span", var("text"), const(0), length(var("text"))),
                requirement=get(var("relation_result"), "/requirement"), observation=get(var("relation_result"), "/answer")))),
    ], merge(var("literal_check"), record(
        compatible={"op": "and", "items": [get(var("literal_check"), "/compatible"), compare("eq", length(var("relation_errors")), const(0))]},
        counterexamples=concat(get(var("literal_check"), "/counterexamples"), var("relation_errors")),
        relationalCoverage=var("relation_coverage"), independentAcceptance=const(False))))
    functions["semantic.check"]["body"] = branch(
        compare("gt", length(get(var("memory"), "/relationRequirements", [])), const(0)), wrapped, previous)


def document_coverage_functions():
    clause = var("relation_clause")
    claim = var("relation_claim")
    normalized = flat(map_(get(var("reading"), "/clauses"), "relation_clause",
        map_(filter_(get(clause, "/claims"), "relation_claim", compare("eq", get(claim, "/kind"), const("relation"))),
            "relation_claim", record(span=get(clause, "/span"), commitment=get(clause, "/commitment"),
                speaker=get(clause, "/speaker", None), claims=array(claim)))))
    passage = var("relation_passage")
    shared = filter_(call("semantic.literal-clauses", get(var("relation_first"), "/reading")), "relation_clause",
        all_(get(passage, "/semantic/readings"), "relation_reading", compare("in", clause,
            call("semantic.literal-clauses", get(var("relation_reading"), "/reading")))))
    shifted = merge(clause, record(span=merge(get(clause, "/span"), record(
        start=integer("add", get(passage, "/start"), get(clause, "/span/start")),
        end=integer("add", get(passage, "/start"), get(clause, "/span/end"))))))
    actual = flat(map_(get(var("document"), "/passages"), "relation_passage", bind([
        ("relation_first", require({"op": "and", "items": [compare("gt", length(get(passage, "/semantic/readings")), const(0)),
            all_(get(passage, "/semantic/readings"), "relation_reading", {"op": "and", "items": [
                get(var("relation_reading"), "/check/compatible"), get(var("relation_reading"), "/supportedInterpretation")]})]},
            at(get(passage, "/semantic/readings"), const(0)), "actual-completed-document-passage-readings")),
    ], map_(shared, "relation_clause", bind([
        ("relation_shifted", shifted),
    ], require(call("semantic.span", get(var("document"), "/text"), get(var("relation_shifted"), "/span")),
        var("relation_shifted"), "actual-complete-document-relational-span"))))))
    return {
        "semantic.literal-clauses": function(["reading"], normalized),
        "semantic.document-coverage": function(["document"], bind([
            ("relation_document_clauses", actual),
        ], call("semantic.relation-coverage", get(var("document"), "/text"),
            record(clauses=var("relation_document_clauses")), get(var("document"), "/memory")))),
    }


def source_functions():
    value = var("semantic_value")
    # These are retained container shapes, not a list of meanings. A caller
    # may select any direct semantic-memory object through its exact pointer.
    candidates = array(
        branch(compare("eq", get(value, "/schema", None), const("asterion.semantic-memory/1")), value, const(None)),
        get(value, "/relationMemory", None), get(value, "/semanticMemory", None),
        get(value, "/relations/semanticMemory", None))
    source = var("semantic_source")
    handle = get(source, "/handle")
    return {
        "semantic.select-memory": function(["semantic_value"], bind([
            ("semantic_candidates", {"op": "unique", "value": filter_(candidates, "semantic_candidate",
                compare("ne", var("semantic_candidate"), const(None)))}),
            ("semantic_memory", require(compare("eq", length(var("semantic_candidates")), const(1)),
                at(var("semantic_candidates"), const(0)), "exact-unambiguous-retained-semantic-memory")),
        ], require(compare("eq", get(var("semantic_memory"), "/schema"), const("asterion.semantic-memory/1")),
            var("semantic_memory"), "actual-retained-semantic-representation"))),
        "semantic.load-source": function(["semantic_source"], bind([
            ("semantic_selected", {"op": "native.query", "request": scoped_request(handle, operation=const("get"), kind=const("objects"),
                id=get(handle, "/object"), pointer=get(source, "/pointer"))}),
            ("semantic_record", get(require({"op": "and", "items": [get(var("semantic_selected"), "/complete"),
                compare("eq", length(get(var("semantic_selected"), "/records")), const(1))]},
                at(get(var("semantic_selected"), "/records"), const(0)), "actual-authorized-pinned-semantic-source"), "/value")),
            ("semantic_memory", call("semantic.select-memory", var("semantic_record"))),
        ], record(pin=record(namespace=get(handle, "/namespace"), revision=get(handle, "/revision"),
                    object=get(handle, "/object"), pointer=get(source, "/pointer")), memory=var("semantic_memory"),
                  retrieval=record(kind=const("authorized-native-query"),
                    selectedValueDigest={"op": "digest", "domain": "owned-semantic-selected-source/1", "value": var("semantic_record")}),
                  independentAcceptance=const(False)))),
    }


def connect_memory(functions):
    # This executes before planning. The actual revision-bound closure, with
    # provenance and unresolved contradictions, enters the acquired context.
    previous = functions["discourse.memory"]["body"]
    functions.update(source_functions())
    functions["discourse.memory"]["body"] = bind([
        ("relational_source_memory", previous),
        ("relational_context", branch({"op": "or", "items": [
                compare("ne", get(var("relational_source_memory"), "/relationMemory", None), const(None)),
                compare("ne", get(var("relational_source_memory"), "/semanticMemory", None), const(None)),
                compare("ne", get(var("relational_source_memory"), "/relations/semanticMemory", None), const(None))]},
                call("semantic.select-memory", var("relational_source_memory")), const(None))),
        ("relational_loaded", map_(get(var("relational_source_memory"), "/relationHandles", []), "semantic_source",
            call("semantic.load-source", var("semantic_source")))),
        ("relational_sources", concat(get(var("relational_source_memory"), "/relationSources", []), var("relational_loaded"))),
        ("relational_source_memory", branch(compare("eq", var("relational_context"), const(None)), var("relational_source_memory"),
            merge(var("relational_source_memory"), record(relationMemory=var("relational_context"))))),
        ("relational_source_memory", branch(compare("gt", length(var("relational_sources")), const(0)), bind([
            ("relational_composition", {"op":"semantic.compose", "state":var("relational_sources"),
                "request":record(context=var("relational_context"))}),
        ], merge(var("relational_source_memory"),record(relationMemory=get(var("relational_composition"),"/memory"),
            relationalSourcePins={"op":"unique", "value":concat(get(var("relational_source_memory"),"/relationalSourcePins",[]),
                get(var("relational_composition"),"/sourcePins"))},
            relationalSourceReads=map_(var("relational_loaded"),"semantic_loaded",record(pin=get(var("semantic_loaded"),"/pin"),
                retrieval=get(var("semantic_loaded"),"/retrieval")))))),var("relational_source_memory"))),
    ], branch(compare("eq", get(var("relational_source_memory"), "/relationMemory", None), const(None)),
        var("relational_source_memory"), bind([
            ("relational_reasoning", {"op": "semantic.reason", "state": get(var("relational_source_memory"), "/relationMemory"), "request": const({})}),
        ], merge(var("relational_source_memory"), record(relationMemory=get(var("relational_reasoning"), "/memory"),
            relationalReasoning=var("relational_reasoning"))))))
