"""Compose explicit transcript locales before one native vocal performance.

Each span uses the existing acquired pronunciation route. Literal offsets,
neighboring text and source context stay bound to the complete transcript;
no language detection, pronunciation inventory or acoustic splice is added.
"""
from .construction_native import and_, fold, kind_is
from .production_native import integer, length, native_invocation
from .resolver_native import (array, at, bind, branch, call, compare, concat, const,
                              filter_, function, get, map_, merge, record, require, var)


def multilingual_functions(namespace, plan, entries, locales):
    functions = {}
    define = lambda name, args, body: functions.update({"voice." + name: function(args, body)})
    all_ = lambda values, name, predicate: compare("eq", length(filter_(values, name,
        {"op": "not", "value": predicate})), const(0))
    keys = lambda value: {"op": "keys", "value": value}
    chars = lambda value: {"op": "text.chars", "value": value}
    trimmed = lambda value: {"op": "normalize", "value": value, "trim": True}
    span = var("span")
    start, end = get(span, "/startScalar"), get(span, "/endScalar")
    locale = get(span, "/locale")
    names = ["startScalar", "endScalar", "locale"]
    ordered = fold(var("spans"), "span", const(0), bind([
        ("span", require(kind_is(span, "object"), span, "typed-transcript-language-span")),
        ("shape", require(and_(compare("eq", length(keys(span)), const(len(names))),
            all_(keys(span), "field", compare("in", var("field"), const(names)))),
            const(True), "exact-transcript-language-span-fields")),
    ], require(and_(kind_is(start, "integer"), kind_is(end, "integer"),
        compare("eq", start, var("acc")), compare("gt", end, start),
        compare("le", end, var("extent")), compare("in", locale, const(locales))),
        end, "complete-ordered-nonoverlapping-transcript-language-partition")))
    define("locale-spans", ["text", "spans"], bind([
        ("spans", require(kind_is(var("spans"), "array"), var("spans"), "ordered-transcript-language-map")),
        ("extent", length(chars(var("text")))),
        ("bounded", require(compare("le", length(var("spans")), const(plan["maximum_transcript_characters"])),
            const(True), "language-spans-fit-the-actual-transcript-resource-profile")),
        ("end", ordered),
        ("complete", require(branch(compare("eq", length(var("spans")), const(0)), const(True),
            compare("eq", var("end"), var("extent"))), const(True), "every-transcript-scalar-has-one-explicit-locale")),
    ], var("spans")))

    # Tags refer to exact source spans. A tag crossing a language boundary
    # cannot be silently clipped and reattributed to a different literal.
    row = var("contextRow")
    context_start, context_end = get(row, "/start"), get(row, "/end")
    valid_context = and_(kind_is(row, "object"), kind_is(context_start, "integer"), kind_is(context_end, "integer"),
        compare("ge", context_start, const(0)), compare("gt", context_end, context_start),
        compare("le", context_end, var("extent")), kind_is(get(row, "/provenance"), "string"),
        compare("gt", length(get(row, "/provenance")), const(0)), kind_is(get(row, "/tags"), "array"),
        all_(get(row, "/tags"), "tag", and_(kind_is(var("tag"), "string"), compare("gt", length(var("tag")), const(0)))))
    overlapping = filter_(var("context"), "contextRow", and_(compare("lt", context_start, end), compare("gt", context_end, start)))
    define("locale-context", ["text", "span", "context"], bind([
        ("context", require(kind_is(var("context"), "array"), var("context"), "actual-pronunciation-context-records")),
        ("extent", length(chars(var("text")))),
        ("valid", require(all_(var("context"), "contextRow", valid_context), const(True),
            "linguistic-tags-bound-to-the-complete-transcript")),
        ("retained", overlapping),
        ("contained", require(all_(var("retained"), "contextRow", and_(compare("ge", context_start, start),
            compare("le", context_end, end))), const(True), "linguistic-tag-crosses-an-explicit-language-boundary")),
    ], map_(var("retained"), "contextRow", merge(row, record(start=integer("sub", context_start, start),
        end=integer("sub", context_end, start))))))

    unit = var("unit")
    valid_unit = and_(kind_is(get(unit, "/start"), "integer"), kind_is(get(unit, "/end"), "integer"),
        compare("ge", get(unit, "/start"), const(0)), compare("gt", get(unit, "/end"), get(unit, "/start")),
        compare("le", get(unit, "/end"), var("literalExtent")))
    shifted = lambda rows: map_(rows, "unit", merge(unit, record(
        start=integer("add", start, get(unit, "/start")), end=integer("add", start, get(unit, "/end")))))
    literal_scope = record(text=var("text"), startScalar=start, endScalar=end)
    encoded = get(native_invocation(namespace, entries["context"], record(captured_context=merge(var("capture"), record(
        transcript=var("literal"), locale=locale, literalScope=literal_scope,
        pronunciationContext=var("localContext"))))), "/result")
    blank_route = record(decoded=record(complete=const(True), values=array(record(value=record(
        units=const([]), skipped=const([]), language=locale)))), authority=const("literal-whitespace-only"),
        latticeFallback=const(None), sourceRevision=const(None))
    define("pronunciation-span", ["text", "span", "capture", "context", "seed"], bind([
        ("literal", {"op": "text.slice", "value": var("text"), "start": start, "end": end}),
        ("literalExtent", integer("sub", end, start)),
        ("localContext", call("voice.locale-context", var("text"), span, var("context"))),
        ("blank", compare("eq", trimmed(var("literal")), const(""))),
        ("encoded", branch(var("blank"), const(None), encoded)),
        ("route", branch(var("blank"), blank_route, call("voice.pronunciation-route", var("literal"), var("encoded"),
            locale, var("localContext"), literal_scope))),
        ("choice", call("choose", get(var("route"), "/decoded"), var("seed"), const(True))),
        ("pronunciation", get(var("choice"), "/value")),
        ("units", get(var("pronunciation"), "/units")),
        ("skipped", get(var("pronunciation"), "/skipped", [])),
        ("grounded", require(and_(compare("eq", get(var("pronunciation"), "/language"), locale),
            compare("le", length(var("units")), const(plan["phone_capacity"])),
            all_(concat(var("units"), var("skipped")), "unit", valid_unit)), const(True),
            "span-pronunciation-keeps-its-actual-locale-and-literal-support")),
    ], record(units=shifted(var("units")), skipped=shifted(var("skipped")), locale=locale,
        authority=record(startScalar=start, endScalar=end, locale=locale,
            route=get(var("route"), "/authority"), fallback=get(var("route"), "/latticeFallback"),
            sourceRevision=get(var("route"), "/sourceRevision"), derivation=get(var("pronunciation"), "/derivation", []),
            phoneCount=length(var("units")), originalLiteralContextSupplied=branch(var("blank"), const(False), const(True))))))

    part = var("part")
    append = bind([
        ("part", call("voice.pronunciation-span", var("text"), span, var("capture"), var("context"), var("seed"))),
        ("count", integer("add", length(get(var("acc"), "/units")), length(get(part, "/units")))),
        ("bounded", require(compare("le", var("count"), const(plan["phone_capacity"])), const(True),
            "complete-multilingual-pronunciation-needs-more-owned-phone-capacity")),
    ], record(units=concat(get(var("acc"), "/units"), get(part, "/units")),
        skipped=concat(get(var("acc"), "/skipped"), get(part, "/skipped")),
        authorities=concat(get(var("acc"), "/authorities"), array(get(part, "/authority"))),
        languages={"op": "unique", "value": concat(get(var("acc"), "/languages"),
            branch(compare("gt", length(get(part, "/units")), const(0)), array(get(part, "/locale")), const([])))}))
    define("multilingual-pronunciation", ["text", "spans", "capture", "context", "seed"], bind([
        ("spans", call("voice.locale-spans", var("text"), var("spans"))),
        ("explicit", require(compare("gt", length(var("spans")), const(0)), const(True), "explicit-language-partition-required")),
        ("joined", fold(var("spans"), "span", record(units=const([]), skipped=const([]), authorities=const([]), languages=const([])), append)),
        ("complete", require(compare("gt", length(get(var("joined"), "/units")), const(0)), const(True),
            "multilingual-vocal-material-needs-grounded-phones")),
        ("languages", get(var("joined"), "/languages")),
    ], record(decoded=record(complete=const(True), values=array(record(value=record(
        units=get(var("joined"), "/units"), skipped=get(var("joined"), "/skipped"),
        language=branch(compare("eq", length(var("languages")), const(1)), at(var("languages"), const(0)), const(None)),
        languages=var("languages"), localeSpans=var("spans"), spanAuthorities=get(var("joined"), "/authorities"))))),
        authority=const("explicit-source-owned-transcript-locales"), latticeFallback=const(None), sourceRevision=const(None),
        spanAuthorities=get(var("joined"), "/authorities"), independentIntelligibility=const("unverified"))))
    return functions
