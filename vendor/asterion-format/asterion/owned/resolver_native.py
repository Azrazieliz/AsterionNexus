"""Compile an actual file-owned deterministic request resolver program.

This module emits executable terms for the existing native symbolic VM. The
terms read the pinned file catalog, invoke its acquired language decoder, and
compile every surviving typed interpretation into guarded native operations.
Natural-language meaning is supplied by the file's learned sequence model.
The structural compiler has no keyword rules, stock answers or remote model.
"""
from __future__ import annotations

from copy import deepcopy

from .contracts import OwnedFault


def object_schema(fields):
    return {"type": "object", "properties": fields, "required": sorted(fields), "additionalProperties": False}


def const(value):
    return {"op": "const", "value": value}


def var(name):
    return {"op": "var", "name": name}


def record(**fields):
    return {"op": "record", "fields": fields}


def array(*items):
    return {"op": "array", "items": list(items)}


def get(value, path, default=...):
    result = {"op": "get", "value": value, "path": path}
    if default is not ...:
        result["default"] = const(default)
    return result


def at(value, key):
    return {"op": "at", "value": value, "key": key}


def bind(bindings, body):
    return {"op": "let", "bindings": [{"name": k, "value": v} for k, v in bindings], "body": body}


def call(name, *args):
    return {"op": "call", "name": name, "args": list(args)}


def compare(operator, left, right):
    result={"op": "compare", "operator": operator, "args": [left, right]}
    if operator in ("lt","le","gt","ge"):
        # Exact ordering uses the actual IEEE significand/exponent and integer
        # numerator/denominator; it does not round wide integers into floats.
        result["numeric"]="exact-real"
    return result


def branch(condition, yes, no):
    return {"op": "if", "condition": condition, "then": yes, "else": no}


def map_(value, name, body):
    return {"op": "map", "value": value, "itemName": name, "body": body}


def filter_(value, name, predicate):
    return {"op": "filter", "value": value, "itemName": name, "body": predicate}


def get_or(value, path, fallback):
    """Evaluate a native expression on absence; get's ordinary default is literal."""
    return {"op": "get", "value": value, "path": path, "default": fallback}


def concat(*args):
    return {"op": "concat", "args": list(args)}


def merge(*args):
    return {"op": "merge", "replace": True, "args": list(args)}


def unique(value):
    return {"op": "unique", "value": value}


def require(condition, value, code):
    return {"op": "assert", "condition": condition, "value": value, "code": code}


def function(parameters, body):
    return {"parameters": parameters, "body": body}


def schema_object(fields):
    properties = {"op": "record", "fields": fields}
    return record(type=const("object"), properties=properties,
                  required={"op": "keys", "value": properties}, additionalProperties=const(False))


def schema_const(value):
    return record(const=value)


def native_role(semantic_id, native_type):
    return {"semantic_id": semantic_id, "native_type": native_type, "schema_revision": "1",
            "shape": [], "unit": None, "frame": None, "orientation": None,
            "range": {"lower": None, "upper": None}, "statuses": ["actual"]}


def resolver_contract(*, decoder=False):
    """The private sequence head proposes values, not grounded operations.

    Only the outer resolver compiles these alternatives against the pinned
    catalog. The two contracts must not claim interchangeable ports.
    """
    identity = "asterion.request.decode/1" if decoder else "asterion.request.resolve/1"
    if decoder:
        inputs = {"captured_context": native_role("asterion:captured-context-and-catalog", "native:record"),
                  "value_schema": native_role("asterion:bounded-value-schema", "native:record")}
        outputs = {"complete": native_role("asterion:complete-search", "native:boolean"),
                   "values": native_role("asterion:scored-native-values", "native:array"),
                   "decode_policy": native_role("asterion:decode-policy-revision", "native:text"),
                   "bounded_search": native_role("asterion:bounded-search", "native:record")}
        pre = [{"op": "present", "value": {"path": "/" + k}} for k in inputs]
        post = [{"op": "present", "value": {"path": "/" + k}} for k in outputs]
        # Presence is not enough: a pruned frontier cannot be presented as
        # complete, including if either field has the wrong scalar type.
        post.append({"op": "or", "terms": [
            {"op": "and", "terms": [
                {"op": "eq", "left": {"path": "/complete"}, "right": {"literal": complete}},
                {"op": "eq", "left": {"path": "/bounded_search/truncated"}, "right": {"literal": not complete}},
            ]} for complete in (True, False)]})
    else:
        inputs = {"context": native_role("asterion:captured-context", "native:record")}
        outputs = {"interpretations": native_role("asterion:guarded-interpretations", "native:record")}
        pre, post = [], []
    return {"id": identity, "version": 1, "owner_revision": "self",
            "inputs": inputs, "outputs": outputs, "effects": [], "preconditions": pre, "postconditions": post,
            "numeric_policy": "strict-reference-v1", "fidelity": {},
            "reference_checks": ["captured-context", "native-grounding", "unchanged-parameters", "bounded-alternatives"],
            "applicability": "owned-native-request-decoding" if decoder else "owned-native-request-resolution"}


def normalize_catalog(catalog, namespace, records):
    """Require actual field contracts and identities before emitting a closure."""
    catalog = deepcopy(catalog)
    if catalog.get("namespace", namespace) != namespace:
        raise OwnedFault("authority_mismatch", "Resolver catalog belongs to another namespace")
    catalog["namespace"] = namespace
    # The concrete revision is supplied by the authenticated capture at runtime;
    # embedding a revision in its own hashed content would be circular.
    catalog.pop("revision", None)
    catalog.setdefault("query_pointers", [""])
    catalog.setdefault("traversal_roles", [])
    catalog.setdefault("creative_operations", {})
    catalog.setdefault("editable_fields", {})
    catalog.setdefault("protected", {})
    # This switch enables the existing machine-facing K07 catalog in the
    # ordinary owned conversational resolver; it does not create taxonomy UI.
    catalog.setdefault("canonical_maintenance", False)
    required = ("query_limit", "max_query_depth", "max_patch_changes", "permitted_effects", "retention")
    if any(key not in catalog for key in required):
        raise OwnedFault("incomplete_catalog", "Resolver lacks explicit query/edit authority limits")
    if not 0 < catalog["query_limit"] < 100_000 or catalog["max_query_depth"] < 1 or catalog["max_patch_changes"] < 1:
        raise OwnedFault("invalid_catalog", "Resolver query/edit limits")
    indexed = catalog.setdefault("records", {})
    for kind in ("objects", "assertions", "relations", "mechanisms"):
        indexed.setdefault(kind, [])
        for item in indexed[kind]:
            if item["id"] not in records[kind]:
                raise OwnedFault("incomplete_catalog", "Resolver declares an absent native record", kind=kind, id=item["id"])
    permitted = set(catalog["permitted_effects"])
    locations = set()
    for field, declaration in catalog["editable_fields"].items():
        required = ("schema", "kind", "id", "pointer", "authority", "effects", "reconciliation")
        if any(key not in declaration for key in required):
            raise OwnedFault("incomplete_catalog", "Native editable field lacks its actual contract", field=field)
        if declaration["kind"] not in records or declaration["id"] not in records[declaration["kind"]]:
            raise OwnedFault("incomplete_catalog", "Native editable field is absent", field=field)
        if not set(declaration["effects"]) <= permitted:
            raise OwnedFault("authority_mismatch", "Editable field exceeds file effects", field=field)
        pointer = declaration["pointer"]
        if pointer and not pointer.startswith("/"):
            raise OwnedFault("invalid_catalog", "Native field pointer is invalid", field=field)
        location = (declaration["kind"], declaration["id"], pointer)
        if location in locations:
            raise OwnedFault("invalid_catalog", "Two field names authorize the same native mutation", field=field)
        locations.add(location)
        declaration.setdefault("evidence", [])
        declaration.setdefault("preconditions", [])
        declaration.pop("current", None)
    if not any(indexed.values()) and not catalog["editable_fields"] and not catalog["creative_operations"] and not catalog["canonical_maintenance"]:
        raise OwnedFault("incomplete_catalog", "Resolver has no actual operational knowledge")
    return catalog


def request_program(namespace, catalog_id, decoder_id):
    """Concrete owned AST; only catalog/decoder semantic identities are bound."""
    functions = {}
    ns = const(namespace)
    ctx, cat, proposal = var("context"), var("catalog"), var("proposal")
    revision = at(get(ctx, "/revisions"), ns)

    def native_get(kind, identity, pointer, context):
        return {"op": "native.query", "request": record(namespace=ns,
            revision=at(get(context, "/revisions"), ns), operation=const("get"), kind=kind,
            id=identity, pointer=pointer, limit=const(1))}

    functions["read_field"] = function(["entry", "context"], bind([
        ("field", at(var("entry"), const(1))),
        ("query", native_get(get(var("field"), "/kind"), get(var("field"), "/id"), get(var("field"), "/pointer"), ctx)),
        ("selected", at(get(var("query"), "/records"), const(0))),
        ("current", branch(compare("eq", get(var("field"), "/pointer"), const("")), var("selected"),
            require(compare("eq", get(var("selected"), "/present"), const(True)), get(var("selected"), "/value"), "native-field-missing"))),
    ], array(at(var("entry"), const(0)), merge(var("field"), record(current=var("current"))))))

    # Read selected native content again under the resolver's existing query
    # capability. A field pointer (score event, rule, observation or literal
    # document range) carries its actual value into the language mechanism.
    # This adds read alternatives, never canonical editing authority.
    functions["selected_native_catalog"] = function(["context", "catalog"], branch(
        compare("eq", get(ctx, "/selection", None), const(None)), cat, bind([
            ("handle", get(ctx, "/selection")),
            ("selected", require({"op":"and","items":[compare("eq",get(var("handle"),"/namespace"),ns),
                compare("eq",get(var("handle"),"/revision"),revision)]},
                native_get(const("objects"), get(var("handle"), "/object"), const(""), ctx), "selected-native-owner-scope")),
            ("actual", at(require(compare("eq", {"op":"length","value":get(var("selected"),"/records")},const(1)),
                get(var("selected"),"/records"),"one-actual-selected-native-object"),const(0))),
            ("path", get(var("handle"), "/selector")),
            ("native", get(var("actual"), var("path"))),
            ("links", get(ctx, "/text_selection/links", [])),
            ("records", get(cat, "/records")),
            ("objects", get(var("records"), "/objects")),
            ("already", {"op": "filter", "value": var("objects"), "itemName": "record", "body": compare("eq", get(var("record"), "/id"), get(var("handle"), "/object"))}),
            ("selected_objects",branch(compare("gt",{"op":"length","value":var("already")},const(0)),var("objects"),
                concat(var("objects"),array(record(id=get(var("handle"),"/object"),queryable=const(True),type=get(var("actual"),"/type")))))),
            ("selected_record",record(object=get(var("handle"),"/object"),type=get(var("actual"),"/type"),path=var("path"),
                value=branch(compare("eq",get(ctx,"/text_selection",None),const(None)),var("native"),get(ctx,"/text_selection")))),
        ], require(compare("eq",get(var("actual"),"/id"),get(var("handle"),"/object")),
            merge(cat,record(records=merge(var("records"),record(objects=var("selected_objects"))),
                query_pointers=unique(concat(get(cat,"/query_pointers"),array(var("path")),map_(var("links"),"link",get(var("link"),"/path")))),
                selected_native=var("selected_record"))),"selected-native-object"))))

    functions["load_catalog"] = function(["context"], bind([
        ("query", native_get(const("objects"), const(catalog_id), const("/payload"), ctx)),
        ("stored", get(at(get(var("query"), "/records"), const(0)), "/value")),
        ("fields", {"op": "object", "entries": map_({"op": "entries", "value": get(var("stored"), "/editable_fields")},
                                                      "field", call("read_field", var("field"), ctx))}),
        ("canonical", branch(get(var("stored"), "/canonical_maintenance", False),
            {"op": "native.query", "request": record(namespace=ns, revision=revision,
                operation=const("canonicalCatalog"), mode=const("conversationSchema"))},
            const({"schemas": [], "namespaces": []}))),
    ], require(compare("eq", get(var("stored"), "/namespace"), ns),
        call("selected_native_catalog",ctx,merge(var("stored"), record(revision=revision, editable_fields=var("fields"), canonical=var("canonical")))), "catalog-owner-mismatch")))

    functions["query_schemas"] = function(["catalog"], {"op": "fold", "value": const(["objects", "assertions", "relations", "mechanisms"]),
        "itemName": "kind", "accumulatorName": "result", "initial": const([]), "body": bind([
            ("records", {"op": "filter", "value": at(get(cat, "/records"), var("kind")), "itemName": "entry",
                         "body": get(var("entry"), "/queryable", True)}),
            ("ids", map_(var("records"), "entry", get(var("entry"), "/id"))),
        ], branch(compare("gt", {"op": "length", "value": var("ids")}, const(0)),
            concat(var("result"), array(schema_object({"kind": schema_const(const("query")), "query": schema_object({
                "operation": schema_const(const("get")), "kind": schema_const(var("kind")),
                "id": record(enum=var("ids")), "pointer": record(enum=get(cat, "/query_pointers"))})}))), var("result")))})

    functions["make_schema"] = function(["context", "catalog"], bind([
        ("queries", call("query_schemas", cat)),
        ("ids", unique({"op": "fold", "value": {"op": "entries", "value": get(cat, "/records")}, "itemName": "table",
            "initial": const([]), "body": concat(var("acc"), map_(at(var("table"), const(1)), "entry", get(var("entry"), "/id")))})),
        ("traversals", branch({"op": "and", "items": [compare("gt", {"op": "length", "value": get(cat, "/traversal_roles")}, const(0)),
            compare("gt", {"op": "length", "value": var("ids")}, const(0))]}, array(schema_object({
                "kind": schema_const(const("query")), "query": schema_object({"operation": schema_const(const("traverse")),
                    "kind": schema_const(const("relations")), "id": record(enum=var("ids")),
                    "role": record(enum=get(cat, "/traversal_roles")), "depth": record(type=const("integer"), minimum=const(1),
                        maximum=get(cat, "/max_query_depth"), maxDigits=const(4))})})), const([]))),
        ("changes", map_({"op": "entries", "value": get(cat, "/editable_fields")}, "entry", schema_object({
            "field": schema_const(at(var("entry"), const(0))), "replacement": get(at(var("entry"), const(1)), "/schema")}))),
        ("edits", branch(compare("gt", {"op": "length", "value": var("changes")}, const(0)), array(schema_object({
            "kind": schema_const(const("edit")), "changes": record(type=const("array"), items=record(oneOf=var("changes")),
                minItems=const(1), maxItems=get(cat, "/max_patch_changes"))})), const([]))),
        ("creatives", branch(compare("ne", get(ctx, "/creative_authorization", None), const(None)),
            map_({"op": "entries", "value": get(cat, "/creative_operations")}, "entry", schema_object({
                "kind": schema_const(const("creative")), "operation": schema_const(at(var("entry"), const(0))),
                "inputs": get(at(var("entry"), const(1)), "/input_schema")})), const([]))),
        ("constructions", map_({"op":"entries", "value":get(ctx,"/construction_actions",{})},"entry",schema_object({
            "kind":schema_const(const("construction")),"action":schema_const(at(var("entry"),const(0))),
            "parameters":get(at(var("entry"),const(1)),"/input_schema")}))),
        ("alternatives", concat(var("queries"), var("traversals"), var("edits"), var("creatives"), var("constructions"), get(cat, "/canonical/schemas", []))),
    ], require(compare("gt", {"op": "length", "value": var("alternatives")}, const(0)),
               record(oneOf=var("alternatives")), "no-native-scope")))

    functions["compile_query"] = function(["proposal", "context", "catalog"], bind([
        ("query", merge(get(proposal, "/query"), record(revision=revision, limit=get(cat, "/query_limit")))),
    ], record(kind=const("query"), namespace=ns, query=var("query"), referents=array(get(var("query"), "/id")))))

    functions["compile_creative"] = function(["proposal", "context", "catalog"], require(
        compare("ne", get(ctx, "/creative_authorization", None), const(None)), bind([
            ("descriptor", at(get(cat, "/creative_operations"), get(proposal, "/operation"))),
        ], record(kind=const("creative"), namespace=ns, operation=get(proposal, "/operation"),
                  inputs=get(proposal, "/inputs"), referents=unique(get(var("descriptor"), "/referents", [])))), "creative-not-authorized"))

    functions["compile_change"] = function(["change", "catalog"], bind([
        ("field", at(get(cat, "/editable_fields"), get(var("change"), "/field"))),
        ("replacement", get(var("change"), "/replacement")),
        ("units", get(var("field"), "/unit_conversion", None)),
        ("converted", branch(compare("eq", var("units"), const(None)), var("replacement"), bind([
            ("conversion", at(var("units"), get(var("replacement"), "/unit"))),
        ], branch(get(var("field"), "/floating", False),
            {"op": "rational", "value": get(var("replacement"), "/value"), "scale": var("conversion"), "float": True},
            {"op": "rational", "value": get(var("replacement"), "/value"), "scale": var("conversion")})))),
    ], record(kind=get(var("field"), "/kind"), id=get(var("field"), "/id"), pointer=get(var("field"), "/pointer"),
              expected=get(var("field"), "/current"), replacement=var("converted"), authority=get(var("field"), "/authority"),
              evidence=unique(get(var("field"), "/evidence")))))

    functions["field_union"] = function(["changes", "catalog", "key"], unique({"op": "fold", "value": var("changes"),
        "itemName": "change", "initial": const([]), "body": concat(var("acc"),
            at(at(get(cat, "/editable_fields"), get(var("change"), "/field")), var("key")))}))
    functions["compile_edit"] = function(["proposal", "context", "catalog"], bind([
        ("changes", get(proposal, "/changes")),
        ("names", map_(var("changes"), "change", get(var("change"), "/field"))),
        ("targets", map_(var("changes"), "change", call("compile_change", var("change"), cat))),
        ("effects", call("field_union", var("changes"), cat, const("effects"))),
        ("allowed", {"op": "fold", "value": var("effects"), "itemName": "effect", "initial": const(True),
                     "body": {"op": "and", "items": [var("acc"), compare("in", var("effect"), get(cat, "/permitted_effects"))]}}),
    ], require({"op": "and", "items": [var("allowed"), compare("eq", {"op": "length", "value": var("names")},
        {"op": "length", "value": unique(var("names"))})]}, record(kind=const("edit"), patch=record(namespace=ns, expected_revision=revision,
            targets={"op": "sort", "value": var("targets"), "key": array(get(var("item"), "/kind"), get(var("item"), "/id"), get(var("item"), "/pointer"))},
            preconditions=call("field_union", var("changes"), cat, const("preconditions")), protected=get(cat, "/protected"),
            reconciliation=call("field_union", var("changes"), cat, const("reconciliation")), effects=var("effects"),
            retention=get(cat, "/retention"), interpreted_intent=get(ctx, "/utterance"))), "invalid-or-conflicting-edit")))

    functions["compile_canonical"] = function(["proposal", "context", "catalog"], bind([
        ("resolved", {"op": "native.query", "request": record(namespace=ns, revision=revision,
            operation=const("canonicalCatalog"), mode=const("prepare"), action=get(proposal, "/action"), context=ctx)}),
    ], require(compare("eq", get(var("resolved"), "/complete"), const(True)),
        get(var("resolved"), "/interpretations"), "canonical-resolution-incomplete")))

    functions["compile_construction"] = function(["proposal", "context", "catalog"], bind([
        ("descriptor",at(get(ctx,"/construction_actions"),get(proposal,"/action"))),
    ],require(compare("eq",get(proposal,"/parameters/instruction"),get(ctx,"/utterance")),
        record(kind=const("construction"),namespace=ns,action=get(proposal,"/action"),parameters=get(proposal,"/parameters"),
            referents=unique(get(var("descriptor"),"/referents"))),"exact-captured-native-construction-intent")))

    functions["compile"] = function(["proposal", "context", "catalog"], branch(compare("eq", get(proposal, "/kind"), const("canonical")),
        call("compile_canonical", proposal, ctx, cat), array(branch(compare("eq", get(proposal, "/kind"), const("query")),
        call("compile_query", proposal, ctx, cat), branch(compare("eq", get(proposal, "/kind"), const("edit")),
        call("compile_edit", proposal, ctx, cat), branch(compare("eq",get(proposal,"/kind"),const("construction")),
        call("compile_construction",proposal,ctx,cat),call("compile_creative", proposal, ctx, cat)))))))

    body = bind([
        ("context", {"op": "input", "path": "/context"}),
        ("catalog", call("load_catalog", ctx)),
        ("schema", call("make_schema", ctx, cat)),
        ("decoded", {"op": "native.invoke", "request": record(namespace=ns, revision=revision, operation=const(decoder_id),
            inputs=record(captured_context=record(context=ctx, native_catalog=cat), value_schema=var("schema")))}),
        ("result", get(var("decoded"), "/result")),
        ("interpretations", unique({"op": "fold", "value": get(var("result"), "/values"), "itemName": "candidate",
            "initial": const([]), "body": concat(var("acc"), call("compile", get(var("candidate"), "/value"), ctx, cat))})),
    ], require(compare("eq", get(ctx, "/numeric_policy"), const("strict-reference-v1")),
        record(complete=get(var("result"), "/complete"), interpretations=var("interpretations"),
               context_hash={"op": "digest", "domain": "resolved-context", "value": ctx},
               catalog_hash={"op": "digest", "domain": "owned-request-catalog", "value": cat},
               resolver=get(ctx, "/resolver_revision"), decode=get(var("result"), "/bounded_search")), "numeric-policy-mismatch"))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}
