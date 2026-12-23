"""Evidence-bound synchronous grammar assets and native tree decoding schema."""
from .contracts import OwnedFault
from .resolver import object_schema


def admitted_grammar(grammar, available_evidence, *, maximum_document_bytes):
    if not isinstance(grammar, dict) or grammar.get("schema") != "asterion.synchronous-grammar/1":
        raise OwnedFault("invalid_grammar", "Expected an actual file-owned synchronous grammar")
    evidence = grammar.get("evidence")
    if not grammar.get("revision") or not isinstance(evidence, list) or not evidence or not set(evidence) <= set(available_evidence):
        raise OwnedFault("unavailable_evidence", "Grammar acquisition must retain its admitted actual evidence")
    limits = grammar.get("limits", {})
    for key in ("maximumNodes", "maximumStatesPerNode", "maximumCombinations", "maximumSegments", "maximumTextBytes"):
        if type(limits.get(key)) is not int or limits[key] <= 0:
            raise OwnedFault("invalid_grammar", "Positive complete grammar resource profile required")
    if limits["maximumTextBytes"] > maximum_document_bytes:
        raise OwnedFault("invalid_grammar", "Grammar yield exceeds the admitted document extent")
    categories = grammar.get("categories")
    if not isinstance(categories, list) or not categories or any(not isinstance(x, str) or not x for x in categories) or len(set(categories)) != len(categories):
        raise OwnedFault("invalid_grammar", "Unique acquired semantic categories required")
    domains = grammar.get("featureDomains")
    if not isinstance(domains, dict) or any(not isinstance(k, str) or not k or not isinstance(v, list) or not v or
            any(not isinstance(x, str) or not x for x in v) or len(set(v)) != len(v) for k, v in domains.items()):
        raise OwnedFault("invalid_grammar", "Acquired finite grammatical feature domains required")
    lexemes = grammar.get("lexemes")
    rules = grammar.get("rules")
    if not isinstance(lexemes, list) or not isinstance(rules, list) or not rules:
        raise OwnedFault("invalid_grammar", "Actual acquired rules and lexical paradigms required")
    for group in (lexemes, rules):
        if any(not isinstance(x, dict) or not isinstance(x.get("id"), str) or not x["id"] for x in group) or len({x["id"] for x in group}) != len(group):
            raise OwnedFault("invalid_grammar", "Unique grammar rule/paradigm identity required")
    return grammar


def tree_schema(grammar, *, maximum_label_bytes):
    label = {"type": "string", "minLength": 1, "maxLength": maximum_label_bytes}
    nullable = lambda values: {"oneOf": [{"type": "null"}, {"enum": values}]} if values else {"type": "null"}
    roles = sorted({child["role"] for rule in grammar["rules"] for child in rule["children"]})
    edge = object_schema({"role": {"enum": roles}, "id": label})
    node = object_schema({"id": label, "category": {"enum": grammar["categories"]},
        "features": object_schema({name: nullable(values) for name, values in grammar["featureDomains"].items()}),
        "children": {"type": "array", "maxItems": len(roles), "items": edge if roles else {"type": "null"}},
        "lexeme": nullable([row["id"] for row in grammar["lexemes"]]),
        "event": {"oneOf": [{"type": "null"}, label]}})
    return object_schema({"nodes": {"type": "array", "minItems": 1,
        "maxItems": grammar["limits"]["maximumNodes"], "items": node}, "root": label})
