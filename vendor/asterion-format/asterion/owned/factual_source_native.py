"""Reusable E07 reading of authorized source windows without canonical writes.

The existing duplex decoder proposes interpretations. Native guards enforce
literal Unicode evidence, same-reading mention references, attribution, and
coverage before a factual source assertion can become a candidate.
"""
from __future__ import annotations

from math import isfinite

from .construction_native import and_, fold, kind_is
from .contracts import OwnedFault
from .document_revision_native import text_slice
from .identification_native import all_, filter_
from .narrative_native import any_
from .production_native import integer, length, native_invocation, resource_functions, scoped_request
from .resolver_native import array, at, bind, branch, call, compare, concat, const, function, get, map_, record, require, schema_object, var
from .semantic import parser_calibration
from .semantic_native import semantic_source_functions


def factual_policy(profile, limits, evidence):
    required = {"maximumSourceBytes", "maximumWindowBytes", "maximumMentions", "maximumRelations",
                "locales", "calibration", "minimumProbability"}
    counts = required - {"locales", "calibration", "minimumProbability"}
    if (not isinstance(profile, dict) or set(profile) != required
            or any(type(profile[key]) is not int or profile[key] <= 0 for key in counts)
            or profile["maximumWindowBytes"] > min(profile["maximumSourceBytes"], limits["maximum_text_bytes"])
            or type(profile["minimumProbability"]) not in (int,float) or not isfinite(profile["minimumProbability"])
            or not 0 < profile["minimumProbability"] < 1
            or not isinstance(profile["locales"], list) or not profile["locales"]
            or any(not isinstance(row, str) or not row for row in profile["locales"])
            or len(set(profile["locales"])) != len(profile["locales"])):
        raise OwnedFault("invalid_profile", "Factual extraction needs exact locale and source/reading bounds")
    calibration = profile["calibration"]
    if (not isinstance(calibration, dict) or not calibration.get("revision") or calibration.get("independent") is not True
            or not calibration.get("evidence") or not set(calibration["evidence"]) <= set(evidence)):
        raise OwnedFault("unavailable_factual_parser_calibration", "Factual extraction needs grounded held-out source evidence")
    return profile


def bounded(row, maximum, minimum=0):
    return record(type=const("array"), items=row, minItems=const(minimum), maxItems=const(maximum))


def extraction_functions(policy, limits):
    text = var("text")
    pos = record(type=const("integer"), minimum=const(0), maximum=length(text), maxDigits=const(20))
    span = schema_object({"start":pos, "end":pos, "text":const({"type":"string","maxLength":policy["maximumWindowBytes"]})})
    identifier = const({"type":"string","minLength":1,"maxLength":limits["maximum_label_bytes"]})
    nullable = lambda item:record(oneOf=array(item,const({"type":"null"})))
    mention = schema_object({"id":identifier,"span":span,"kind":const({"enum":["entity","event","quotation-source","unresolved"]})})
    endpoint = record(oneOf=array(schema_object({"mention":identifier}),schema_object({"literal":span})))
    relation = schema_object({"subject":identifier,"predicate":identifier,"object":endpoint,"evidence":span,
        "commitment":const({"enum":["asserted","attributed","hypothetical","questioned","inferred"]}),
        "polarity":const({"enum":["positive","negative"]}),"speaker":nullable(identifier),
        "temporalEvidence":nullable(span),"references":bounded(identifier,limits["maximum_references"])})
    clause = schema_object({"span":span,"classification":const({"enum":["propositional","nonpropositional","unresolved"]}),
        "mentions":bounded(mention,policy["maximumMentions"]),"relations":bounded(relation,policy["maximumRelations"])})
    signature = schema_object({"clauses":bounded(clause,limits["maximum_clauses"],1)})
    evidence = var("span")
    containing = var("containing")
    mention_row = var("mention")
    rel = var("relation")
    within = and_(call("semantic.span",text,evidence),compare("lt",get(evidence,"/start"),get(evidence,"/end")),
        compare("le",get(containing,"/start"),get(evidence,"/start")),compare("le",get(evidence,"/end"),get(containing,"/end")))
    scope_ids = var("ids")
    clauses = get(var("reading"),"/clauses")
    local_span = get(var("clause"),"/span")
    mention_rows = fold(clauses,"clause",const([]),concat(var("acc"),
        map_(get(var("clause"),"/mentions"),"mention",require(call("factual.within",text,get(mention_row,"/span"),local_span),
            mention_row,"exact-source-local-mention-span"))))
    time = get(rel,"/temporalEvidence")
    literal = get(rel,"/object/literal",None)
    speakers = var("speakers")
    relation_valid = and_(call("factual.within",text,get(rel,"/evidence"),local_span),
        compare("in",get(rel,"/subject"),scope_ids),
        branch(compare("eq",literal,const(None)),compare("in",get(rel,"/object/mention"),scope_ids),
            call("factual.within",text,literal,get(rel,"/evidence"))),
        all_(get(rel,"/references"),"ref",compare("in",var("ref"),scope_ids)),
        branch(compare("eq",time,const(None)),const(True),call("factual.within",text,time,get(rel,"/evidence"))),
        branch(compare("eq",get(rel,"/commitment"),const("attributed")),
            compare("in",get(rel,"/speaker"),speakers),compare("eq",get(rel,"/speaker"),const(None))))
    checked_clauses = fold(clauses,"clause",record(cursor=const(0),unresolved=const([]),relations=const([])),bind([
        ("span",local_span),
        ("ordered",require(and_(call("semantic.span",text,var("span")),
            compare("ge",get(var("span"),"/start"),get(var("acc"),"/cursor")),
            compare("lt",get(var("span"),"/start"),get(var("span"),"/end"))),const(True),"ordered-exact-original-source-clauses")),
        ("gap",call("semantic.actual-span",text,get(var("acc"),"/cursor"),get(var("span"),"/start"))),
        ("kind",get(var("clause"),"/classification")),
        ("relations",get(var("clause"),"/relations")),
        ("clause_admitted",require(branch(compare("eq",var("kind"),const("propositional")),
            compare("gt",length(var("relations")),const(0)),compare("eq",length(var("relations")),const(0))),const(True),
            "propositional-content-is-typed-or-explicitly-unresolved")),
        ("valid",map_(var("relations"),"relation",require(relation_valid,rel,"literal-same-reading-source-claim-support"))),
    ],record(cursor=get(var("span"),"/end"),relations=concat(get(var("acc"),"/relations"),var("valid")),
        unresolved=concat(get(var("acc"),"/unresolved"),
            branch(call("semantic.blank",get(var("gap"),"/text")),const([]),array(var("gap"))),
            branch(compare("eq",var("kind"),const("unresolved")),array(var("span")),const([]))))))
    return {
        "factual.schema":function(["text"],signature),
        "factual.within":function(["text","span","containing"],within),
        "factual.verify":function(["text","reading","locale"],bind([
            ("mentions",mention_rows),
            ("ids",map_(var("mentions"),"mention",get(mention_row,"/id"))),
            ("speakers",map_(filter_(var("mentions"),"mention",any_(compare("eq",get(mention_row,"/kind"),const("entity")),
                compare("eq",get(mention_row,"/kind"),const("quotation-source")))),"mention",get(mention_row,"/id"))),
            ("unique",require(and_(compare("le",length(scope_ids),const(policy["maximumMentions"])),
                compare("eq",length(scope_ids),length({"op":"unique","value":scope_ids}))),const(True),"unique-bounded-reading-local-mentions")),
            ("checked",checked_clauses),
            ("relations",require(compare("le",length(get(var("checked"),"/relations")),const(policy["maximumRelations"])),
                get(var("checked"),"/relations"),"bounded-literal-source-relations")),
            ("tail",call("semantic.actual-span",text,get(var("checked"),"/cursor"),length(text))),
        ],record(mentions=var("mentions"),relations=var("relations"),unresolved=concat(get(var("checked"),"/unresolved"),
            branch(call("semantic.blank",get(var("tail"),"/text")),const([]),array(var("tail")))),locale=var("locale")))),
    }


def factual_source_program(namespace, plan, operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    policy=plan["factual_source_observation"]
    limits=plan["semantic_limits"]
    inputs={"op":"input","path":""}
    source=get(inputs,"/source")
    digest=get(inputs,"/sourceSha256")
    locale=get(inputs,"/locale")
    read={"op":"native.query","request":scoped_request(source,operation=const("resourceInfo"),id=get(source,"/object"))}
    extract=extraction_functions(policy,limits)
    functions={**resource_functions(),**semantic_source_functions(parser_calibration(plan["semantic_parser_calibration"])),**extract}
    proposal=var("proposal")
    checked=map_(get(var("decoded"),"/values"),"proposal",record(
        validation={"op":"attempt","value":call("factual.verify",var("window"),get(proposal,"/value"),var("locale"))},
        modelProbability=call("semantic.probability",proposal)))
    alternatives=map_(filter_(var("checked"),"row",get(var("row"),"/validation/accepted")),"row",
        record(reading=get(var("row"),"/validation/value"),modelProbability=get(var("row"),"/modelProbability"),
            supported=compare("ge",get(var("row"),"/modelProbability"),const(policy["minimumProbability"]))))
    complete=and_(get(var("decoded"),"/complete"),compare("eq",length(var("checked")),length(var("alternatives"))),
        compare("gt",length(var("alternatives")),const(0)),
        all_(var("alternatives"),"reading",compare("eq",length(get(var("reading"),"/reading/unresolved")),const(0))))
    interpreter=record(text=var("window"),locale=var("locale"),mode=const("fact-source-evidence"),
        context=get(inputs,"/linguisticContext",{}))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,
        "body":bind([
            ("locale",require(compare("in",locale,const(policy["locales"])),locale,"admitted-factual-source-locale")),
            ("info",get(read,"/info")),
            ("admitted",require(and_(compare("eq",get(var("info"),"/sha256"),digest),
                compare("le",get(var("info"),"/size"),const(policy["maximumSourceBytes"]))),const(True),"exact-bounded-original-factual-document")),
            ("raw",get(call("read_resource_bounded",source,const(policy["maximumSourceBytes"])),"/bytes")),
            ("verified",require(compare("eq",{"op":"bytes.sha256","bytes":var("raw")},digest),const(True),"verified-factual-document-bytes")),
            ("literal",get(native_invocation(namespace,entries["source_decode"],record(bytes=var("raw"))),"/result/text")),
            ("start",get(inputs,"/startScalar")),
            ("end",get(inputs,"/endScalar")),
            ("span",require(and_(kind_is(var("start"),"integer"),kind_is(var("end"),"integer"),
                compare("ge",var("start"),const(0)),compare("lt",var("start"),var("end")),
                compare("le",var("end"),length(var("literal")))),const(True),"exact-original-source-scalar-window")),
            ("window",text_slice(var("literal"),var("start"),var("end"))),
            ("window_admission",require(compare("le",{"op":"text.byte-length","value":var("window")},const(policy["maximumWindowBytes"])),
                const(True),"bounded-no-truncation-factual-reading-window")),
            ("decoded",get(native_invocation(namespace,entries["semantic_parser"],record(captured_context=interpreter,
                value_schema=call("factual.schema",var("window")))),"/result")),
            ("checked",checked),
            ("alternatives",alternatives),
            ("source_coverage",complete),
            ("supported",filter_(var("alternatives"),"reading",get(var("reading"),"/supported"))),
            ("distinct",{"op":"unique","value":map_(var("supported"),"reading",get(var("reading"),"/reading"))}),
        ],record(schema=const("asterion.factual-reading/1"),source=source,sourceSha256=digest,locale=var("locale"),
            literalWindow=record(startScalar=var("start"),endScalar=var("end"),text=var("window"),spanOrigin=const("window-local-unicode-scalars")),
            alternatives=var("alternatives"),complete=var("source_coverage"),
            resolution=branch(negate_source(var("source_coverage")),const("incomplete-source-reading"),
                branch(compare("eq",length(var("distinct")),const(0)),const("insufficient-independent-calibration"),
                    branch(compare("eq",length(var("distinct")),const(1)),const("one-supported-source-reading"),const("ambiguous-source-readings")))),
            rejectedAlternatives=integer("sub",length(var("checked")),length(var("alternatives"))),
            calibration=const(policy["calibration"]["revision"]),canonicalWrite=const(False),externalTruthAsserted=const(False)))}


def negate_source(condition):
    return {"op":"not","value":condition}
