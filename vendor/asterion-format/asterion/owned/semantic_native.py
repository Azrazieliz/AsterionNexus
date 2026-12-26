"""Portable owned duplex parsing, exact commitments and local text repair."""
from __future__ import annotations

import unicodedata

from .semantic import WHITE_SPACE, semantic_limits, parser_calibration
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function, schema_object
from .production_native import length, integer, arithmetic, native_invocation
from .identification_native import filter_, all_, keys, object_, bounded_array
from .narrative_native import both, any_, negate, rows, rational
from .document_revision_native import text_slice


def optional_enum(values):
    return branch(compare("eq", length(values), const(0)), const({"type": "null"}), record(oneOf=array(const({"type": "null"}), record(enum=values))))


def failure(code, span, **fields):
    return record(code=const(code), span=span, **fields)


def when(condition, value):
    return branch(condition, array(value), const([]))


def semantic_source_functions(calibration):
    """Shared literal-coverage and calibrated reading mechanics."""
    f = {}
    f["semantic.blank"] = function(["text"], all_({"op": "text.chars", "value": var("text")}, "character", compare("in", {"op":"normalize","value":var("character")}, const(list(dict.fromkeys(unicodedata.normalize("NFC",char) for char in WHITE_SPACE))))))
    f["semantic.span"] = function(["text", "span"], branch(both(compare("ge", get(var("span"), "/start"), const(0)), compare("le", get(var("span"), "/start"), get(var("span"), "/end")),
        compare("le", get(var("span"), "/end"), length(var("text")))), compare("eq", get(var("span"), "/text"), text_slice(var("text"), get(var("span"), "/start"), get(var("span"), "/end"))), const(False)))
    f["semantic.actual-span"] = function(["text", "start", "end"], record(start=var("start"), end=var("end"), text=text_slice(var("text"), var("start"), var("end"))))
    intercept, slope = calibration["length_normalized_log_probability_coefficients"]
    f["semantic.probability"] = function(["proposal"], bind([
        ("score", arithmetic("div", get(var("proposal"), "/log_probability"), arithmetic("max", const(1), length(get(var("proposal"), "/tokens"))))),
        ("logit", arithmetic("max", const(-700), arithmetic("min", const(700), arithmetic("add", const(intercept), arithmetic("mul", const(slope), var("score")))))),
    ], arithmetic("div", const(1), arithmetic("add", const(1), arithmetic("exp", arithmetic("neg", var("logit")))))))
    return f


def semantic_functions(namespace, entries, plan):
    limits = semantic_limits(plan["semantic_limits"])
    calibration = parser_calibration(plan["semantic_parser_calibration"])
    f = semantic_source_functions(calibration)
    from .semantic_ambiguity_native import ambiguity_functions
    from .writing_factual_context_native import factual_claim_functions
    f.update(ambiguity_functions())
    f.update(factual_claim_functions())
    from .semantic_relations_native import relation_claim_schemas, relation_functions, connect_claim_checker, connect_output_coverage
    f.update(relation_functions())
    label = const({"type": "string", "minLength": 1, "maxLength": limits["maximum_label_bytes"]})
    scalar = record(oneOf=array(label, const({"type": "number", "maxDigits": 20}), const({"type": "boolean"}), const({"type": "null"})))
    position = record(type=const("integer"), minimum=const(0), maximum=length(var("text")), maxDigits=const(20))
    span = schema_object({"start": position, "end": position, "text": const({"type": "string", "maxLength": limits["maximum_text_bytes"]})})
    entities, events, assertions = keys(get(var("memory"), "/entities")), keys(get(var("memory"), "/events")), keys(get(var("memory"), "/assertions"))
    time = const({"type": "number", "minimum": 0, "maxDigits": 20})
    polarity = const({"enum": ["positive", "negative"]})
    legacy_claims = array(
        schema_object({"kind": const({"const": "state"}), "entity": optional_enum(entities), "property": label, "value": scalar,
            "time": time, "polarity": polarity, "reference": optional_enum(assertions)}),
        schema_object({"kind": const({"const": "event"}), "event": optional_enum(events), "time": time,
            "participants": bounded_array(optional_enum(entities), const(limits["maximum_references"])), "polarity": polarity}),
        schema_object({"kind": const({"const": "causal"}), "cause": optional_enum(events), "effect": optional_enum(events), "polarity": polarity}))
    belief_claim = schema_object({"kind":const({"const":"belief"}),"observer":optional_enum(entities),
        "entity":optional_enum(entities),"property":label,"value":scalar,"time":time,"polarity":polarity})
    source_claims=get(var("memory"),"/factualContext/assertions",{})
    conditional_claims=get(var("memory"),"/factualContext/conclusions",{})
    source_ref=var("source_ref")
    decl=lambda table:at(table,source_ref)
    source_schema=map_(keys(source_claims),"source_ref",schema_object({"kind":const({"const":"source-assertion"}),
        "reference":record(const=source_ref),"predicate":record(const=get(decl(source_claims),"/predicate/property")),
        "polarity":polarity,"subject":record(const=get(decl(source_claims),"/subject")),"object":record(const=get(decl(source_claims),"/object"))}))
    conclusion_schema=map_(keys(conditional_claims),"source_ref",schema_object({"kind":const({"const":"conditional-source"}),
        "reference":record(const=source_ref),"predicate":record(const=get(decl(conditional_claims),"/property")),
        "subject":record(const=get(decl(conditional_claims),"/subject")),"object":record(const=get(decl(conditional_claims),"/object"))}))
    claim = record(oneOf=concat(legacy_claims,branch(compare("eq",get(var("memory"),"/narrativePerspective",None),const(None)),
        const([]),array(belief_claim)),source_schema,conclusion_schema,relation_claim_schemas(label,scalar)))
    mention = schema_object({"span": span, "alternatives": bounded_array(optional_enum(entities), const(limits["maximum_references"])), "selected": optional_enum(entities)})
    clause = schema_object({"span": span, "commitment": const({"enum": ["asserted", "hypothetical", "questioned", "quoted", "nonpropositional"]}),
        "speaker": optional_enum(entities), "claims": bounded_array(claim, const(limits["maximum_claims"])), "mentions": bounded_array(mention, const(limits["maximum_references"]))})
    f["semantic.schema"] = function(["text", "memory"],require(compare("le",{"op":"text.byte-length","value":var("text")},const(limits["maximum_text_bytes"])),
        schema_object({"clauses": bounded_array(clause, const(limits["maximum_clauses"]))}),"complete-semantic-source-byte-extent"))
    f["semantic.mention"] = function(["mention", "clause", "text", "memory", "permissions"], bind([
        ("span", get(var("mention"), "/span")), ("choices", get(var("mention"), "/alternatives")),
        ("literal", require(both(call("semantic.span", var("text"), var("span")), compare("ge", get(var("span"), "/start"), get(var("clause"), "/span/start")),
            compare("le", get(var("span"), "/end"), get(var("clause"), "/span/end"))), const(True), "actual-semantic-reference-span")),
        ("available", both(compare("gt", length(var("choices")), const(0)), compare("eq", length(var("choices")), length({"op": "unique", "value": var("choices")})),
            all_(var("choices"), "entity", compare("in", var("entity"), keys(get(var("memory"), "/entities")))))),
        ("permissions", filter_(var("permissions"), "permission", both(
            call("semantic.span", var("text"), var("permission")), compare("eq", get(var("permission"), "/start"), get(var("span"), "/start")),
            compare("eq", get(var("permission"), "/end"), get(var("span"), "/end")), compare("eq", {"op": "sort", "value": get(var("permission"), "/entities")}, {"op": "sort", "value": var("choices")})))),
    ], branch(negate(var("available")), array(failure("unavailable-native-referent", var("span"), mention=var("mention"))),
        when(any_(both(compare("gt", length(var("choices")), const(1)), compare("eq", length(var("permissions")), const(0))), negate(compare("in", get(var("mention"), "/selected"), var("choices")))),
            failure("unresolved-native-coreference", var("span"), mention=var("mention"))))))
    fact = at(var("row"), const(1))
    current = both(call("narrative.active", fact, get(var("claim"), "/time")), compare("eq", get(fact, "/entity"), get(var("claim"), "/entity")),
        compare("eq", get(fact, "/property"), get(var("claim"), "/property")), compare("in", get(fact, "/status"), const(["accepted", "observed", "inferred"])))
    supporting = both(compare("eq", get(fact, "/value"), get(var("claim"), "/value")), compare("eq", get(fact, "/polarity", "positive"), get(var("claim"), "/polarity")))
    f["semantic.state"] = function(["claim", "memory"], bind([
        ("known", filter_(rows(get(var("memory"), "/assertions")), "row", current)),
        ("support", map_(filter_(var("known"), "row", both(supporting,call("perspective.visible",fact,
            get(var("memory"),"/narrativePerspective",None),get(var("claim"),"/time")))), "row", at(var("row"), const(0)))),
        ("conflicts", filter_(var("known"), "row", both(compare("in", get(fact, "/status"), const(["accepted", "observed"])), negate(supporting)))),
        ("valid", both(compare("in", get(var("claim"), "/entity"), keys(get(var("memory"), "/entities"))), compare("gt", length(var("support")), const(0)),
            compare("eq", length(var("conflicts")), const(0)), any_(compare("eq", get(var("claim"), "/reference"), const(None)), compare("in", get(var("claim"), "/reference"), var("support"))))),
    ], record(status=branch(var("valid"), const("supported"), const("unsupported-native-state")), support=var("support"))))
    f["semantic.event"] = function(["claim", "memory"], branch(compare("in", get(var("claim"), "/event"), keys(get(var("memory"), "/events"))), bind([
        ("event", at(get(var("memory"), "/events"), get(var("claim"), "/event"))),
        ("valid", both(call("perspective.visible",var("event"),get(var("memory"),"/narrativePerspective",None),get(var("claim"),"/time")),
            compare("eq", get(var("claim"), "/polarity"), get(var("event"), "/polarity", "positive")),
            compare("eq", rational(get(var("claim"), "/time")), rational(get(var("event"), "/time"))),
            all_(get(var("claim"), "/participants"), "participant", compare("in", var("participant"), get(var("event"), "/participants"))))),
    ], record(status=branch(var("valid"), const("supported"), const("unsupported-native-event")), support=branch(var("valid"), array(get(var("claim"), "/event")), const([])))),
        const({"status": "unsupported-native-event", "support": []})))
    f["semantic.causal"] = function(["claim", "memory"], branch(both(compare("in", get(var("claim"), "/cause"), keys(get(var("memory"), "/events"))),
        compare("in", get(var("claim"), "/effect"), keys(get(var("memory"), "/events")))), bind([
        ("event", at(get(var("memory"), "/events"), get(var("claim"), "/effect"))),
        ("cause_event",at(get(var("memory"),"/events"),get(var("claim"),"/cause"))),
        ("visible",both(call("perspective.visible",var("event"),get(var("memory"),"/narrativePerspective",None),get(var("event"),"/time")),
            call("perspective.visible",var("cause_event"),get(var("memory"),"/narrativePerspective",None),get(var("event"),"/time")))),
        ("valid", both(var("visible"),branch(compare("eq", get(var("claim"), "/polarity"), const("positive")), compare("in", get(var("claim"), "/cause"), get(var("event"), "/causes")),
            compare("in", get(var("claim"), "/cause"), get(var("event"), "/excludedCauses", []))))),
    ], record(status=branch(var("valid"), const("supported"), const("unearned-native-causal-link")),
        support=branch(var("valid"), array(get(var("claim"), "/cause"), get(var("claim"), "/effect")), const([])))), const({"status": "unearned-native-causal-link", "support": []})))
    f["semantic.claim"] = function(["claim", "clause", "memory"], bind([
        ("checked", branch(compare("eq",get(var("claim"),"/kind"),const("source-assertion")),
            call("semantic.check-source-assertion",var("claim"),var("clause"),var("memory")),
          branch(compare("eq",get(var("claim"),"/kind"),const("conditional-source")),
            call("semantic.check-conditional-source",var("claim"),var("clause"),var("memory")),
          branch(compare("ne", get(var("clause"), "/commitment"), const("asserted")), const({"status": "nonasserted", "support": []}),
            branch(compare("eq", get(var("claim"), "/kind"), const("state")), call("semantic.state", var("claim"), var("memory")),
                branch(compare("eq", get(var("claim"), "/kind"), const("event")), call("semantic.event", var("claim"), var("memory")),
                    branch(compare("eq",get(var("claim"),"/kind"),const("belief")),
                        branch(call("perspective.can-report-belief",get(var("memory"),"/narrativePerspective",None),var("claim")),
                            call("perspective.belief-check",var("memory"),var("claim")),
                            const({"status":"unavailable-focalized-belief","support":[]})),
                        call("semantic.causal", var("claim"), var("memory"))))))))),
    ], merge(var("checked"), record(span=get(var("clause"), "/span"), claim=var("claim"), canonicalAcceptance=const(False)))))
    f["semantic.clause"] = function(["state", "clause", "text", "memory", "permissions"], bind([
        ("span", get(var("clause"), "/span")),
        ("literal", require(both(call("semantic.span", var("text"), var("span")), compare("ge", get(var("span"), "/start"), get(var("state"), "/cursor"))), const(True), "ordered-literal-semantic-clauses")),
        ("gap", call("semantic.actual-span", var("text"), get(var("state"), "/cursor"), get(var("span"), "/start"))),
        ("witnesses", map_(get(var("clause"), "/claims"), "claim", call("semantic.claim", var("claim"), var("clause"), var("memory")))),
        ("mentions", {"op": "fold", "value": get(var("clause"), "/mentions"), "itemName": "mention", "initial": const([]),
            "body": concat(var("acc"), call("semantic.mention", var("mention"), var("clause"), var("text"), var("memory"), var("permissions")))}),
        ("errors", concat(var("mentions"), when(negate(call("semantic.blank", get(var("gap"), "/text"))), failure("unparsed-source-content", var("gap"))),
            when(both(compare("eq", get(var("clause"), "/commitment"), const("quoted")), negate(compare("in", get(var("clause"), "/speaker"), keys(get(var("memory"), "/entities"))))), failure("unavailable-quotation-speaker", var("span"))),
            when(both(compare("eq", get(var("clause"), "/commitment"), const("nonpropositional")), compare("gt", length(get(var("clause"), "/claims")), const(0))), failure("nonpropositional-claim-conflict", var("span"))),
            map_(filter_(var("witnesses"), "witness", negate(compare("in", get(var("witness"), "/status"),
                const(["supported","nonasserted","supported-attributed-belief","supported-attributed-source","supported-conditional-source"])))),
                "witness",record(code=get(var("witness"),"/status"),span=var("span"),claim=get(var("witness"),"/claim"))))),
    ], record(cursor=get(var("span"), "/end"), errors=concat(get(var("state"), "/errors"), var("errors")), witnesses=concat(get(var("state"), "/witnesses"), var("witnesses")))))
    f["semantic.check"] = function(["text", "reading", "memory", "permissions"], bind([
        ("state", {"op": "fold", "value": get(var("reading"), "/clauses"), "itemName": "clause", "initial": const({"cursor": 0, "errors": [], "witnesses": []}),
            "body": call("semantic.clause", var("acc"), var("clause"), var("text"), var("memory"), var("permissions"))}),
        ("suffix", call("semantic.actual-span", var("text"), get(var("state"), "/cursor"), length(var("text")))),
        ("errors", concat(get(var("state"), "/errors"), when(negate(call("semantic.blank", get(var("suffix"), "/text"))), failure("unparsed-source-content", var("suffix"))))),
    ], record(compatible=compare("eq", length(var("errors")), const(0)), counterexamples=var("errors"), witnesses=get(var("state"), "/witnesses"),
        completeLiteralCoverage=all_(var("errors"), "error", compare("ne", get(var("error"), "/code"), const("unparsed-source-content"))), canonicalWrite=const(False))))
    f["semantic.parse-step"] = function(["state", "text", "memory", "instruction", "permissions"], branch(compare("gt", length(get(var("state"), "/readings")), const(0)), var("state"), bind([
        ("decoded", get(native_invocation(namespace, entries["semantic_parser"], record(captured_context=record(text=var("text"), nativeMemory=var("memory"),
            instruction=var("instruction"), writingLanguage=get(var("memory"),"/writingLanguage",None),
            permittedAmbiguities=var("permissions"), counterexamples=get(var("state"), "/counterexamples")), value_schema=call("semantic.schema", var("text"), var("memory")))), "/result")),
        ("complete", require(both(get(var("decoded"), "/complete"), compare("gt", length(get(var("decoded"), "/values")), const(0))), const(True), "complete-plausible-duplex-interpretation-frontier")),
        ("attempts", map_(get(var("decoded"), "/values"), "proposal", record(proposal=var("proposal"), result={"op":"attempt", "value":call("semantic.check", var("text"), get(var("proposal"), "/value"), var("memory"), var("permissions"))}))),
        ("rejected", map_(filter_(var("attempts"), "attempt", negate(get(var("attempt"), "/result/accepted"))), "attempt", record(reading=get(var("attempt"), "/proposal/value"), error=get(var("attempt"), "/result/error")))),
        ("readings", map_(filter_(var("attempts"), "attempt", get(var("attempt"), "/result/accepted")), "attempt", bind([
            ("proposal", get(var("attempt"), "/proposal")), ("check", get(var("attempt"), "/result/value")),
            ("probability", call("semantic.probability", var("proposal"))),
        ], record(reading=get(var("proposal"), "/value"), tokens=get(var("proposal"), "/tokens"), check=var("check"), probability=var("probability"),
            supportedInterpretation=compare("ge", var("probability"), const(calibration["minimum_probability"])), calibration=const(calibration["revision"]))))),
    ], record(readings=var("readings"), counterexamples=var("rejected"), trace=concat(get(var("state"), "/trace"), array(record(rejected=var("rejected"), readings=length(var("readings")))))))))
    f["semantic.parse"] = function(["text", "memory", "instruction", "permissions"], bind([
        ("state", {"op":"fold", "value":{"op":"range", "start":const(0), "end":const(limits["maximum_repairs"]+1)}, "itemName":"iteration",
            "initial":const({"readings":[],"counterexamples":[],"trace":[]}),
            "body":call("semantic.parse-step",var("acc"),var("text"),var("memory"),var("instruction"),var("permissions"))}),
        ("readings", require(compare("gt",length(get(var("state"),"/readings")),const(0)),get(var("state"),"/readings"),"actual-source-grounded-duplex-reading-unavailable")),
        ("ambiguity",call("semantic.material-ambiguity",var("text"),var("readings"),var("permissions"))),
    ], record(readings=var("readings"),complete=const(True),ambiguity=var("ambiguity"),compatible=both(
        compare("eq",get(var("ambiguity"),"/distinctMeanings"),const(1)),
        all_(var("readings"),"reading",both(get(var("reading"),"/check/compatible"),get(var("reading"),"/supportedInterpretation")))),
        calibration=const(calibration["revision"]),modelScope=const(calibration.get("scope")),canonicalAcceptance=const(False),parseRepair=get(var("state"),"/trace"))))
    f.update(repair_functions(namespace, entries, limits))
    connect_claim_checker(f)
    connect_output_coverage(f)
    return f


def repair_functions(namespace, entries, limits):
    f = {}
    # Truth repair uses a deterministic scored proposal, not a random creative
    # choice and not a requirement that every licensed paraphrase be identical.
    # Canonical token-array order is the exact tie break in both native paths.
    f["semantic.choose-repair"] = function(["decoded"], bind([
        ("complete", require(get(var("decoded"), "/complete"), const(True), "complete-semantic-repair-frontier")),
        ("tokens", {"op":"sort", "value":get(var("decoded"), "/values"), "key":get(var("item"), "/tokens")}),
        ("ranked", {"op":"sort", "order":"numeric", "value":var("tokens"), "key":arithmetic("neg",get(var("item"), "/log_probability"))}),
    ], require(compare("gt",length(var("ranked")),const(0)),at(var("ranked"),const(0)),"actual-compatible-semantic-repair-unavailable")))
    f["semantic.scope"] = function(["text", "counterexamples"], bind([
        ("spans", {"op": "sort", "order": "numeric", "value": map_(var("counterexamples"), "error", require(call("semantic.span", var("text"), get(var("error"), "/span")), get(var("error"), "/span"), "actual-semantic-repair-correspondence")), "key": get(var("item"), "/start")}),
        ("state", {"op": "fold", "value": var("spans"), "itemName": "span", "initial": const({"current": None, "closed": []}),
            "body": branch(compare("eq", get(var("acc"), "/current"), const(None)), merge(var("acc"), record(current=var("span"))),
                branch(compare("le", get(var("span"), "/start"), get(var("acc"), "/current/end")), merge(var("acc"), record(current=call("semantic.actual-span", var("text"), get(var("acc"), "/current/start"),
                    branch(compare("gt", get(var("span"), "/end"), get(var("acc"), "/current/end")), get(var("span"), "/end"), get(var("acc"), "/current/end"))))),
                    record(current=var("span"), closed=concat(get(var("acc"), "/closed"), array(get(var("acc"), "/current"))))))}),
        ("allowed", concat(get(var("state"), "/closed"), branch(compare("eq", get(var("state"), "/current"), const(None)), const([]), array(get(var("state"), "/current"))))),
        ("preserved", {"op": "fold", "value": var("allowed"), "itemName": "span", "initial": const({"cursor": 0, "spans": []}),
            "body": record(cursor=get(var("span"), "/end"), spans=concat(get(var("acc"), "/spans"), when(compare("gt", get(var("span"), "/start"), get(var("acc"), "/cursor")),
                record(start=get(var("acc"), "/cursor"), end=get(var("span"), "/start"), source=text_slice(var("text"), get(var("acc"), "/cursor"), get(var("span"), "/start"))))))}),
    ], record(allowed=var("allowed"), protected=concat(get(var("preserved"), "/spans"), when(compare("lt", get(var("preserved"), "/cursor"), length(var("text"))),
        record(start=get(var("preserved"), "/cursor"), end=length(var("text")), source=text_slice(var("text"), get(var("preserved"), "/cursor"), length(var("text")))))))))
    f["semantic.rebase"] = function(["spans", "correspondence"], map_(var("spans"), "span", bind([
        ("mapped", filter_(var("correspondence"), "mapping", both(compare("eq", get(var("mapping"), "/kind"), const("unchanged")),
            compare("le", at(get(var("mapping"), "/source"), const(0)), get(var("span"), "/start")), compare("ge", at(get(var("mapping"), "/source"), const(1)), get(var("span"), "/end"))))),
        ("mapping", require(compare("eq", length(var("mapped")), const(1)), at(var("mapped"), const(0)), "unchanged-protected-semantic-correspondence")),
        ("delta", integer("sub", at(get(var("mapping"), "/target"), const(0)), at(get(var("mapping"), "/source"), const(0)))),
    ], merge(var("span"), record(start=integer("add", get(var("span"), "/start"), var("delta")), end=integer("add", get(var("span"), "/end"), var("delta")))))))
    f["semantic.repair"] = function(["state", "memory", "instruction", "seed"], bind([
        ("text", get(var("state"), "/text")), ("semantic", get(var("state"), "/semantic")),
        ("counterexamples", {"op": "fold", "value": get(var("semantic"), "/readings"), "itemName": "reading",
            "initial": get(var("semantic"),"/ambiguity/counterexamples",[]), "body": concat(var("acc"), get(var("reading"), "/check/counterexamples"))}),
        ("actual", require(compare("gt", length(var("counterexamples")), const(0)), const(True), "semantic-uncertainty-needs-evidence-not-text-fabrication")),
        ("stateIdentity", {"op":"digest", "domain":"owned-semantic-correction-state", "value":record(text=var("text"),counterexamples=var("counterexamples"))}),
        ("progress", require(negate(compare("in",var("stateIdentity"),get(var("state"),"/history"))),const(True),"semantic-correction-repeated-its-actual-state")),
        ("scope", call("semantic.scope", var("text"), var("counterexamples"))),
        ("references", {"op": "unique", "value": concat(keys(get(var("memory"), "/entities")), keys(get(var("memory"), "/assertions")), keys(get(var("memory"), "/events")))}),
        ("guards", concat(get(var("state"), "/protected"), get(var("scope"), "/protected"))),
        ("decoded", get(native_invocation(namespace, entries["revision"], record(captured_context=record(instruction=var("instruction"), source=var("text"), nativeMemory=var("memory"),
            counterexamples=var("counterexamples"), allowedSpans=get(var("scope"), "/allowed"), protected=var("guards")), value_schema=call("revision.schema", var("text"), var("references")))), "/result")),
        ("eligible", filter_(get(var("decoded"), "/values"), "proposal", both(compare("gt", length(get(var("proposal"), "/value/edits")), const(0)),
            call("revision.valid", var("text"), get(var("proposal"), "/value"), var("references"), var("guards")),
            call("revision.in-selection",get(var("proposal"),"/value"),get(var("state"),"/selection",[])),
            all_(get(var("proposal"), "/value/edits"), "edit", compare("gt", length(filter_(get(var("scope"), "/allowed"), "span", both(
                compare("le", get(var("span"), "/start"), get(var("edit"), "/start")), compare("ge", get(var("span"), "/end"), get(var("edit"), "/end"))))), const(0)))))),
        ("selected", call("semantic.choose-repair", merge(var("decoded"), record(values=var("eligible"))))),
        ("revised", call("revision.apply", var("text"), get(var("selected"), "/value"), var("references"), var("guards"))),
        ("changed", require(compare("ne", var("text"), get(var("revised"), "/text")), const(True), "semantic-repair-makes-an-actual-source-change")),
        ("permissions", call("semantic.rebase", get(var("state"), "/permissions"), get(var("revised"), "/correspondence"))),
        ("protected", call("semantic.rebase", get(var("state"), "/protected"), get(var("revised"), "/correspondence"))),
        ("reparsed", call("semantic.parse", get(var("revised"), "/text"), var("memory"), var("instruction"), var("permissions"))),
    ], record(text=get(var("revised"), "/text"), semantic=var("reparsed"), permissions=var("permissions"), protected=var("protected"),
        selection=call("revision.shift-selection",get(var("state"),"/selection",[]),var("revised")),
        history=concat(get(var("state"),"/history"),array(var("stateIdentity"))),
        repairs=concat(get(var("state"), "/repairs"), array(record(source=var("text"), counterexamples=var("counterexamples"), revision=var("revised"), tokens=get(var("selected"), "/tokens")))))))
    f["semantic.correct"] = function(["text", "memory", "instruction", "permissions", "protected", "selection", "seed"], bind([
        ("protected", concat(call("revision.guards",var("text"),var("protected")), map_(var("permissions"), "permission", require(call("semantic.span", var("text"), var("permission")),
            record(start=get(var("permission"), "/start"), end=get(var("permission"), "/end"), source=get(var("permission"), "/text")), "actual-deliberately-ambiguous-source")))),
        ("initial", call("semantic.parse", var("text"), var("memory"), var("instruction"), var("permissions"))),
        ("state", {"op": "fold", "value": {"op": "range", "start": const(0), "end": const(limits["maximum_repairs"])}, "itemName": "iteration",
            "initial": record(text=var("text"), semantic=var("initial"), permissions=var("permissions"), protected=var("protected"),
                selection=var("selection"),repairs=const([]),history=const([])),
            "body": branch(get(var("acc"), "/semantic/compatible"), var("acc"), call("semantic.repair", var("acc"), var("memory"), var("instruction"), var("seed")))}),
    ], require(get(var("state"), "/semantic/compatible"), merge(var("state"), record(originalText=var("text"), canonicalAcceptance=const(False), state=const("native-consistent-calibrated-language-candidate"))),
        "bounded-owned-semantic-correction-remains-unresolved")))
    return f
