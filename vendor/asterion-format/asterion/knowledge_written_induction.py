"""Ground source clauses in the actual constructor's typed observation symbols.

This is the deterministic, verifiable part of written K02 induction. The
acquirer supplies the mapping between prose concepts and native observations,
not values or finished rules. Unresolved writing cannot silently become a
signed complete method. The signed program executes without this parser.
"""
from __future__ import annotations

import re
import unicodedata
from fractions import Fraction

from .owned.contracts import OwnedFault

_CMP = {
    "at least": "ge", "no less than": "ge", "not less than": "ge", ">=": "ge", "≥": "ge",
    "at most": "le", "no more than": "le", "not more than": "le", "<=": "le", "≤": "le",
    "greater than": "gt", "more than": "gt", "above": "gt", ">": "gt",
    "less than": "lt", "below": "lt", "<": "lt",
    "is not": "ne", "must not be": "ne", "should not be": "ne", "shall not be": "ne", "!=": "ne", "≠": "ne",
    "equal to": "eq", "equals": "eq", "must equal": "eq", "shall equal": "eq", "should equal": "eq",
    "the same as": "eq", "same as": "eq", "must match": "eq", "should match": "eq", "matches": "eq", "match": "eq",
    "must not match": "ne", "should not match": "ne", "must differ from": "ne", "should differ from": "ne", "differs from": "ne", "different from": "ne", "exactly": "eq", "must be": "eq", "should be": "eq", "shall be": "eq",
    "is": "eq", "=": "eq",
}
_OP = re.compile(r"\s*(>=|<=|!=|[≥≤≠<>=])\s*|\s+(" + "|".join(
    re.escape(x) for x in sorted((x for x in _CMP if x[0].isalpha()), key=len, reverse=True)
) + r")\s+", re.IGNORECASE)
_PREFIX = re.compile(r"^(?:(?:the\s+)?(?:finished|proposed|resulting)\s+)?(?:the\s+)?", re.IGNORECASE)
_SIGNALS = re.compile(r"\b(?:and|or|unless|except\s+when|when|if|then)\b|[(),;]", re.IGNORECASE)
_ORDER = re.compile(
    r"^(.+?)\s+(?:(?:must|shall|should)\s+)?(?:(?:come|occur|happen)\s+)?"
    r"(?:(before|after|precede|precedes|follow|follows))\s+(.+)$", re.IGNORECASE)
_DOC_MARK = re.compile(r"^\s*(?:(?:[-*+]\s+)|(?:[0-9]+[.)]\s+))?")
_HEADINGS = {"rules", "requirements", "constraints", "preferences", "method", "methodology"}


def _key(value):
    return " ".join(unicodedata.normalize("NFC", value).casefold().split())


def _words(text):
    """Split only at unquoted, top-level expression delimiters."""
    depth, quote = 0, None
    for hit in re.finditer(r'["“”]|\(|\)|' + _SIGNALS.pattern, text, re.IGNORECASE):
        token = hit.group()
        if token in ('"', "“", "”"):
            if quote is not None and token == quote:
                quote = None
            elif quote is None:
                quote = "”" if token == "“" else token
            continue
        if quote is not None:
            continue
        if token == "(":
            depth += 1
        elif token == ")":
            depth -= 1
            if depth < 0:
                raise ValueError("An expression has an unmatched closing parenthesis.")
        elif depth == 0:
            yield _key(token), hit.start(), hit.end()
    if depth or quote is not None:
        raise ValueError("An expression has an unclosed group or quotation.")


def _symbols(bindings):
    if not isinstance(bindings, list) or not bindings:
        raise OwnedFault("unbound_written_observations", "This method has no observations mapped to its construction.")
    aliases = {}
    for symbol in bindings:
        if not isinstance(symbol, dict) or set(symbol) - {"name", "aliases", "from", "path", "type", "unit", "values"}:
            raise OwnedFault("unbound_written_observations", "An observation binding has unknown fields.")
        name, path = symbol.get("name"), symbol.get("path")
        typ = symbol.get("type")
        unit, values = symbol.get("unit"), symbol.get("values")
        if (not isinstance(name, str) or not _key(name) or not isinstance(path, str) or not path.startswith("/")
                or symbol.get("from") not in ("case", "native") or typ not in ("integer", "boolean", "string", "sequence")
                or (unit is not None and (typ != "integer" or not isinstance(unit, str) or not unit.strip()))
                or (values is not None and (typ not in ("string", "sequence") or not isinstance(values, dict)
                    or any(not isinstance(k, str) or not _key(k) or not isinstance(v, str) or not v.strip()
                           for k, v in values.items())))
                or (typ == "sequence" and not values)
                or not isinstance(symbol.get("aliases", []), list)):
            raise OwnedFault("unbound_written_observations", "An observation binding is not typed and addressable.")
        for alias in [name, *symbol.get("aliases", [])]:
            if not isinstance(alias, str) or not _key(alias):
                raise OwnedFault("unbound_written_observations", "An observation name is empty.")
            key = _key(alias)
            if key in aliases and aliases[key] != symbol:
                raise OwnedFault("ambiguous_written_observation", "An observation name refers to more than one place.", name=alias)
            aliases[key] = symbol
    return aliases


def _procedure(text, symbols):
    match = _ORDER.fullmatch(text)
    if not match:
        return None
    left, relation, right = match.groups()
    clean = lambda term: _key(_PREFIX.sub("", term.strip(), count=1))
    # A sequence binds natural names to machine identities. Never compare a
    # free-text action or pick the first of several matching process streams.
    traces = {symbol["name"]: symbol for symbol in symbols.values() if symbol["type"] == "sequence"}
    candidates = []
    interpretations = [(right, None)]
    interpretations.extend((right[:m.start()], right[m.end():]) for m in re.finditer(r"\s+in\s+", right, re.IGNORECASE))
    for target, scope in interpretations:
        selected = symbols.get(clean(scope)) if scope is not None else None
        for trace in traces.values():
            if scope is not None and trace != selected:
                continue
            values = trace["values"]
            aliases = {_key(k): v for k, v in values.items()}
            if len(aliases) != len(values):
                raise ValueError("This procedure has conflicting names for its observed actions.")
            first, second = aliases.get(clean(left)), aliases.get(clean(target))
            if first is None or second is None or first == second:
                continue
            if _key(relation) in ("after", "follow", "follows"):
                first, second = second, first
            candidate = {"trace": {"from": trace["from"], "path": trace["path"]}, "before": first, "after": second}
            if candidate not in candidates:
                candidates.append(candidate)
    if len(candidates) != 1:
        raise ValueError("Name the two distinct recorded steps and the process in which their order matters.")
    return {"procedure": candidates[0]}


def _atom(text, symbols):
    text = _PREFIX.sub("", text.strip(), count=1)
    # Match the entire registered name before looking for a comparator. A
    # multiword symbol may itself contain a comparison word.
    symbol = symbols.get(_key(text))
    if symbol and symbol["type"] == "boolean":
        return {"from": symbol["from"], "path": symbol["path"], "op": "eq", "value": True}
    for match in _OP.finditer(text):
        left = re.sub(r"\s+(?:must|shall|should)\s+(?:be|remain|measure)$", "", text[:match.start()], flags=re.IGNORECASE)
        left = re.sub(r"\s+(?:must|shall|should)$", "", left, flags=re.IGNORECASE)
        symbol = symbols.get(_key(left))
        if not symbol:
            continue
        op = _CMP[_key(match.group(1) or match.group(2))]
        raw = text[match.end():].strip()
        if op == "eq":
            # "must be at least" and "is ≥" describe one comparator,
            # not a literal value beginning with comparison language.
            for phrase in sorted(_CMP, key=len, reverse=True):
                if _CMP[phrase] == "eq" and phrase not in ("equal to", "the same as", "same as", "exactly"):
                    continue
                prefix = re.match(re.escape(phrase) + (r"\b" if phrase[-1].isalpha() else ""), raw, re.IGNORECASE)
                if prefix:
                    op, raw = _CMP[phrase], raw[prefix.end():].strip()
                    break
        typ, unit = symbol["type"], symbol.get("unit")
        if typ == "sequence":
            continue
        clean = lambda term: _key(_PREFIX.sub("", term.strip(), count=1))
        address = lambda observed: {"from": observed["from"], "path": observed["path"]}
        # Actual recorded properties can refer to each other. In particular,
        # a Methodology can express fidelity to a reference's observed
        # material, colour or other categorical property without copying its
        # value into the rule. Quoted values remain literals.
        other = symbols.get(clean(raw))
        if other is not None and typ in ("boolean", "string"):
            if other["type"] != typ or op not in ("eq", "ne"):
                raise ValueError("Both compared observations need the same categorical type and an equality comparator.")
            if typ == "string" and (symbol.get("values") or other.get("values")):
                if set((symbol.get("values") or {}).values()) != set((other.get("values") or {}).values()):
                    raise ValueError("Compared categorical observations need the same recorded value vocabulary.")
            return {"compare": {"left": address(symbol), "right": address(other), "op": op, "type": typ}}
        if typ == "integer":
            # An observed property is an operand, not a hardcoded threshold.
            # Unlike a physical proportion, direct ordering is meaningful
            # over zero and signed offsets as well as positive dimensions.
            if other is not None:
                if other["type"] != "integer" or other.get("unit") != unit:
                    raise ValueError("Both compared observations need the same measured unit.")
                return {"compare": {"left": address(symbol), "right": address(other), "op": op,
                                    **({"unit": unit} if unit is not None else {})}}
            ratio = re.fullmatch(r"(?:(twice|half)(?:\s+of)?|([0-9]{1,19})\s*/\s*([0-9]{1,19})\s+(?:of|times))\s+(.+)", raw, re.IGNORECASE)
            decimal = re.fullmatch(r"([0-9]{1,19}(?:\.[0-9]{1,19})?)\s+times\s+(?:of\s+)?(.+)", raw, re.IGNORECASE)
            if ratio or decimal:
                if ratio:
                    word, numerator, denominator, target = ratio.groups()
                    n, d = ((2, 1) if _key(word) == "twice" else (1, 2)) if word else (int(numerator), int(denominator))
                else:
                    amount, target = decimal.groups()
                    factor = Fraction(amount)
                    n, d = factor.numerator, factor.denominator
                other = symbols.get(clean(target))
                if not other or other["type"] != "integer" or other.get("unit") != unit:
                    raise ValueError("Both dimensions in the proportion need known observations with the same exact unit.")
                if not (1 <= n < 1 << 63 and 1 <= d < 1 << 63):
                    raise ValueError("Use a positive exact proportion between the two dimensions.")
                return {"ratio": {"left": {"from": symbol["from"], "path": symbol["path"]},
                                  "right": {"from": other["from"], "path": other["path"]},
                                  "op": op, "numerator": n, "denominator": d,
                                  **({"unit": unit} if unit is not None else {})}}
            quantity = re.fullmatch(r"([+-]?[0-9]+)\s*(\S(?:.*\S)?)?", raw)
            if not quantity or (quantity.group(2) or "") != (unit or ""):
                raise ValueError(f'Give {symbol["name"]} as a whole number' + (f" in {unit}." if unit else "."))
            digits = quantity.group(1)
            if len(digits.lstrip("+-")) > 19 or not -(1 << 63) <= (value := int(digits)) < (1 << 63):
                raise ValueError(f'The number for {symbol["name"]} does not fit its signed measurement.')
        elif typ == "boolean":
            if _key(raw) not in {"true", "false", "yes", "no"} or op not in ("eq", "ne"):
                raise ValueError(f'Clarify whether {symbol["name"]} must be true or false.')
            value = _key(raw) in {"true", "yes"}
        else:
            if op not in ("eq", "ne"):
                raise ValueError(f'{symbol["name"]} is categorical, not ordered.')
            if len(raw) >= 2 and (raw[0], raw[-1]) in {('"', '"'), ("“", "”")}:
                raw = raw[1:-1]
            values = symbol.get("values")
            if values is not None:
                normalized = {_key(k): v for k, v in values.items()}
                if len(normalized) != len(values) or _key(raw) not in normalized:
                    raise ValueError(f'Clarify which supported value of {symbol["name"]} this means.')
                value = normalized[_key(raw)]
            else:
                # A non-enumerated observation only accepts explicit exact
                # text. Do not equate inferred synonyms with literal data.
                if not raw or len(raw.split()) != 1:
                    raise ValueError(f'Clarify the exact value of {symbol["name"]}.')
                value = raw
        return {"from": symbol["from"], "path": symbol["path"], "op": op, "value": value,
                **({"unit": unit} if unit is not None else {})}
    procedure = _procedure(text, symbols)
    if procedure is not None:
        return procedure
    raise ValueError("I couldn’t match this statement to an observable property of the method.")


def _expression(text, symbols, remaining=15):
    text = text.strip().rstrip(",").strip()
    if not text or remaining <= 0:
        raise ValueError("This condition is incomplete or nested beyond its execution depth.")
    tokens = list(_words(text))
    operators = {token for token, _, _ in tokens}
    # A range clause contains one grammatical AND, not two unrelated
    # conditions. Lower the inclusive bounds into exact existing predicates.
    if len(tokens) == 1 and tokens[0][0] == "and":
        interval = re.fullmatch(r"(.+?)\s+(?:(?:must|shall|should)\s+)?(?:be|is)\s+between\s+(.+?)\s+and\s+(.+)", text, re.IGNORECASE)
        if interval:
            name, lower, upper = interval.groups()
            symbol = symbols.get(_key(_PREFIX.sub("", name.strip(), count=1)))
            if symbol is None or symbol["type"] != "integer":
                raise ValueError("A range requires an actual measured property.")
            low, high = _atom(name+" >= "+lower, symbols), _atom(name+" <= "+upper, symbols)
            if "value" in low and "value" in high and low["value"] > high["value"]:
                raise ValueError("The lower range bound exceeds the upper bound.")
            return {"all": [low, high]}
    if {"and", "or"} <= operators:
        raise ValueError("Group AND and OR conditions so their scope is explicit.")
    for marker, key in (("or", "any"), ("and", "all")):
        positions = [(begin, end) for token, begin, end in tokens if token == marker]
        if positions:
            starts = [0, *(end for _, end in positions)]
            ends = [*(begin for begin, _ in positions), len(text)]
            return {key: [_expression(text[a:b], symbols, remaining - 1) for a, b in zip(starts, ends)]}
    if tokens:
        raise ValueError("Clarify the scope of this condition or exception.")
    if text.startswith("(") and text.endswith(")"):
        return _expression(text[1:-1], symbols, remaining - 1)
    if re.match(r"^not\s+", text, re.IGNORECASE):
        return {"not": _expression(text[4:], symbols, remaining - 1)}
    return _atom(text, symbols)


def _preference_literal(text, symbols):
    # “Prefer oak” is grounded only when exactly one observed categorical
    # property admits that value; otherwise require the author to name it.
    key = _key(text.strip().removeprefix('"').removesuffix('"').removeprefix("“").removesuffix("”"))
    matches = []
    for symbol in symbols.values():
        if symbol["type"] != "string" or not symbol.get("values"):
            continue
        options = [value for label, value in symbol["values"].items() if _key(label) == key]
        if len(set(options)) > 1:
            raise ValueError("This preference names a value with conflicting recorded meanings.")
        if options:
            atom = {"from": symbol["from"], "path": symbol["path"], "op": "eq", "value": options[0]}
            if atom not in matches:
                matches.append(atom)
    return matches[0] if len(matches) == 1 else None


def _rule(text, symbols, default_kind=None):
    tokens = list(_words(text))
    exception = [(start, end) for token, start, end in tokens if token in ("unless", "except when")]
    if len(exception) > 1:
        raise ValueError("Group the exceptions so their relationship is unambiguous.")
    exceptions = []
    if exception:
        start, end = exception[0]
        exceptions.append(_expression(text[end:], symbols))
        text = text[:start].rstrip(", ")
    conditional = re.match(r"^(?:if|when)\s+", text, re.IGNORECASE)
    if conditional:
        separators = [(start, end, token) for token, start, end in _words(text) if token in (",", "then")]
        if not separators:
            raise ValueError("Say what applies when this condition is true.")
        start, end, _ = separators[0]
        antecedent = _expression(text[conditional.end():start], symbols)
        text = re.sub(r"^\s*then\s+", "", text[end:], flags=re.IGNORECASE).strip()
        exceptions.append({"not": antecedent})
    preferred = re.match(r"^(?:prefer|ideally|where possible)\b\s*[:,]?\s*", text, re.IGNORECASE)
    # Never let a nearby preference demote an explicit obligation.
    recommendation = preferred or re.search(r"\bshould\b", text, re.IGNORECASE)
    if recommendation and re.search(r"\b(?:must|shall|required|mandatory)\b", text, re.IGNORECASE):
        raise ValueError("Separate the preference from the requirement so neither loses its force.")
    explicit_required = re.search(r"\b(?:must|shall|required|mandatory)\b", text, re.IGNORECASE)
    kind = "preference" if recommendation or (default_kind == "preference" and not explicit_required) else "constraint"
    if preferred:
        text = text[preferred.end():]
    try:
        condition = _expression(text, symbols)
    except ValueError:
        condition = _preference_literal(text, symbols) if preferred else None
        if condition is None:
            raise
    return {"kind": kind, "condition": condition, **({"exceptions": exceptions} if exceptions else {})}


def _spans(source, document_index=None):
    # Source positions are measured in original bytes, not in normalized
    # token strings. Quoted punctuation and decimal points are not boundaries.
    offset = 0
    for line in source.splitlines(keepends=True):
        content = line.rstrip("\r\n")
        if not content.strip() or (document_index is not None and offset in document_index.headings) or _key(content.lstrip().lstrip("#").strip().rstrip(":")) in _HEADINGS:
            offset += len(line.encode("utf-8"))
            continue
        line_start = _DOC_MARK.match(content).end()
        start, depth, quote = line_start, 0, None
        cursor = offset + len(content[:line_start].encode("utf-8"))
        for index in range(line_start, len(content) + 1):
            char = content[index] if index < len(content) else "\n"
            if char in ('"', "“", "”"):
                if quote == char:
                    quote = None
                elif quote is None:
                    quote = "”" if char == "“" else char
            elif quote is None:
                depth += (char == "(") - (char == ")")
            at_end = index == len(content)
            period = char == "." and (index + 1 == len(content) or content[index + 1:index + 2].isspace())
            if at_end or (quote is None and depth == 0 and (period or char in ";?" or char == "!" and content[index + 1:index + 2] != "=")):
                left, right = start, index + (not at_end)
                while left < right and content[left].isspace():
                    left += 1
                while right > left and content[right - 1].isspace():
                    right -= 1
                if left < right:
                    begin = cursor + len(content[start:left].encode("utf-8"))
                    span = {"startByte": begin, "endByte": begin + len(content[left:right].encode("utf-8"))}
                    yield content[left:right].rstrip(".;!?").rstrip(), span
                cursor += len(content[start:index + 1].encode("utf-8"))
                start = index + 1
        offset += len(line.encode("utf-8"))


def review_written_rules(source, bindings, *, budget=None):
    """Prepare a grounded review, not an accepted complete Methodology.

    Heading hierarchy is author evidence. Unresolved prose retains its exact
    section and byte span so acquisition can resolve it without rewriting or
    silently discarding a complex document. Explicit obligations prevail over
    the inherited section's default.
    """
    from .knowledge_written_document import DocumentIndex
    symbols = _symbols(bindings)
    index = DocumentIndex(source, budget=budget)
    if budget is not None:
        budget.charge(work=len(source) * 16 + sum(len(k) for k in symbols))
    rules, unresolved = [], []
    for clause, span in _spans(source, index):
        section = index.at(span["startByte"])
        try:
            rule = _rule(clause, symbols, index.obligation(section))
        except ValueError as exc:
            unresolved.append({"span": span, "section": section["id"], "reason": str(exc)})
        else:
            rules.append({"id": "written-" + str(span["startByte"]), "span": span, **rule})
    return {"document": index.document, "rules": rules, "unresolved": unresolved}


def induce_written_rules(source, bindings, *, budget=None):
    review = review_written_rules(source, bindings, budget=budget)
    rules, unresolved = review["rules"], review["unresolved"]
    if unresolved or not rules:
        raise OwnedFault("unresolved_written_methodology", "Some writing cannot yet be turned into executable rules.",
                         unresolved=unresolved)
    def format_version(expr):
        if "compare" in expr:
            return 6 if "type" in expr["compare"] else 5
        if "procedure" in expr:
            return 4
        if "ratio" in expr:
            return 3
        if "not" in expr:
            return format_version(expr["not"])
        return max((format_version(child) for tag in ("all", "any") for child in expr.get(tag, ())), default=2)
    version = max(format_version(expr) for row in rules for expr in (row["condition"], *row.get("exceptions", ())))
    return {"schema": f"asterion.written-method-rules/{version}", "rules": rules}
