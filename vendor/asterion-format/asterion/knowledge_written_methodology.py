"""Lower reviewed written Methodology predicates into the signed native program.

The author document is evidence for E09 and exact source spans remain
inspectable. Only reviewed typed rules execute during construction.
"""
from __future__ import annotations

from hashlib import sha256
import re

from .knowledge_providers import At, Both, C, Either, Filter, G, I, L, Len, List, Q, R, Range, T, V, Z, fail


_SCHEMA = "asterion.written-method-rules/1"
_COMPOSED_SCHEMA = "asterion.written-method-rules/2"
_RATIO_SCHEMA = "asterion.written-method-rules/3"
_PROCEDURE_SCHEMA = "asterion.written-method-rules/4"
_RELATIONAL_SCHEMA = "asterion.written-method-rules/5"
_TYPED_RELATIONAL_SCHEMA = "asterion.written-method-rules/6"
_MAX_BOOLEAN_DEPTH = 16
_I64_MIN, _I64_MAX = -(1 << 63), (1 << 63) - 1
_ID = re.compile(r"[A-Za-z0-9._-]{1,128}")
_COMPARATORS = {"eq", "ne", "lt", "le", "gt", "ge"}


def _exact(value, required, optional=()):
    if not isinstance(value, dict) or not set(required) <= value.keys() or value.keys() - set(required) - set(optional):
        fail("invalid_written_rule", "Expected exact reviewed written-rule fields")


def _utf8(value):
    try:
        return value.encode("utf-8")
    except (AttributeError, UnicodeError):
        fail("invalid_written_rule", "Authored text and positions must use exact UTF-8")


def bind_written_source(method, evidence, *, budget=None):
    """Attach the verified writing; the decoder emits rules, not a document copy."""
    written = [row for row in evidence if row.get("role") == "written-methodology"]
    policy = method.get("writtenPolicy")
    if not written and policy is None:
        return
    if len(written) != 1:
        fail("unbound_written_methodology", "A first written Methodology requires one exact retained source and its reviewed rules")
    selected = written[0]
    if selected.get("mime") not in {"text/plain", "text/markdown"} or not isinstance(selected.get("text"), str):
        fail("unbound_written_methodology", "Written Methodology requires an authorized UTF-8 document")
    document = selected["text"]
    raw = _utf8(document)
    if type(selected.get("bytes")) is not int or len(raw) != selected["bytes"] or sha256(raw).hexdigest() != selected.get("sha256"):
        fail("unbound_written_methodology", "The retained writing no longer matches the original source bytes")
    if policy is None:
        declared = method.get("writtenObservationBindings", [])
        if not isinstance(declared, list):
            fail("unbound_written_observations", "Expected exact typed written observation bindings")
        fixed = {(row.get("from"), row.get("path")) for row in declared if isinstance(row, dict)
                 and isinstance(row.get("from"), str) and isinstance(row.get("path"), str)}
        bindings = [*declared, *(row for row in _procedure_bindings(method) if (row["from"], row["path"]) not in fixed)]
        if bindings:
            from .knowledge_written_induction import induce_written_rules
            policy = induce_written_rules(document, bindings, budget=budget)
    _exact(policy, {"schema", "rules"}, {"source"})
    if "source" in policy and policy["source"] != document:
        fail("unbound_written_methodology", "The reviewed rules must preserve the exact authorized writing")
    method["writtenPolicy"] = {**policy, "source": document}



def _procedure_bindings(method):
    """Derive a written procedure vocabulary from actual local construction steps."""
    from .knowledge_providers import keyed, pointer_segment
    entries = method.get("taxonomy", {}).get("entries", {})
    output = []
    for identity, entry in sorted(keyed(entries).items()):
        names = entry.get("constructionOperations", ())
        if len(set(names)) < 2:
            continue
        label = entry.get("name") or entry.get("title") or identity
        if not isinstance(label, str) or not label.strip():
            label = identity
        operation_labels = entry.get("constructionBindings", {})
        values = {name: name for name in names}
        # Use a label only when the owned operation's binding supplies it.
        for name in names:
            named = operation_labels.get(name, {}).get("label")
            if isinstance(named, str) and named.strip():
                if named in values and values[named] != name:
                    fail("ambiguous_written_observation", "An operation label names two steps in the same leaf", label=named)
                values[named] = name
        output.append({"name": identity, "aliases": [label] if label != identity else [],
                       "from": "native", "path": "/writtenProcedures/" + pointer_segment(identity),
                       "type": "sequence", "values": values})
    return output


def _leaf_orders(method):
    """Use only written conditions addressed to real selected leaf pipelines."""
    from .knowledge_providers import keyed, pointer_segment
    entries = keyed(method["taxonomy"]["entries"])
    paths = {"/writtenProcedures/" + pointer_segment(leaf): leaf for leaf in entries}
    edges = {}
    observed = set()
    for rule in method.get("writtenPolicy", {}).get("rules", ()):
        primary = rule["condition"]
        def walk(condition, compulsory=False):
            if "procedure" in condition:
                yield condition["procedure"], compulsory
            if "not" in condition:
                yield from walk(condition["not"])
            for name in ("any", "all"):
                for child in condition.get(name, ()):
                    yield from walk(child, compulsory and name == "all")
        hard = rule["kind"] == "constraint" and not rule.get("exceptions")
        clauses = [(primary, hard), *((exception, False) for exception in rule.get("exceptions", ()))]
        for condition, compulsory in clauses:
            for procedure, required in walk(condition, compulsory):
                trace = procedure["trace"]
                leaf = paths.get(trace["path"]) if trace["from"] == "native" else None
                if leaf is None:
                    continue
                names = entries[leaf]["constructionOperations"]
                before, after = procedure["before"], procedure["after"]
                if before not in names or after not in names or names.count(before) != 1 or names.count(after) != 1:
                    fail("unbound_written_procedure", "The written procedure does not refer to two unambiguous operations in this leaf", leaf=leaf)
                observed.add(leaf)
                # Every positive conjunct of an unconditional constraint
                # is necessary. A disjunction, negation, preference or
                # exception does not entail an unconditional ordering edge.
                if required:
                    edges.setdefault(leaf, set()).add((before, after))
    return observed, edges


def owned_procedure_leaves(method):
    return sorted(_leaf_orders(method)[0]) if "writtenPolicy" in method else []


def _owned_predecessors(entry, required, leaf):
    original = entry["constructionOperations"]
    if len(set(original)) != len(original):
        fail("unbound_written_procedure", "A reordered leaf must distinguish every actual step", leaf=leaf)
    bindings = entry.get("constructionBindings", {})
    predecessors = {name: set() for name in original}
    for before, after in required:
        predecessors[after].add(before)
    barrier, segment = None, []
    for name in original:
        declaration = bindings.get(name, {})
        earlier = declaration.get("after", [])
        if not isinstance(earlier, list) or not all(isinstance(step, str) for step in earlier):
            fail("unbound_written_procedure", "An owned step needs exact earlier operation names", leaf=leaf)
        for prior in earlier:
            if prior not in predecessors:
                fail("unbound_written_procedure", "A step dependency is outside its actual owned leaf", leaf=leaf)
            predecessors[name].add(prior)
        # Authored order cannot move any generator through an existing
        # invariant check. Adjacent segments and barriers retain the
        # original partial order without constructing quadratic edges.
        if barrier is not None:
            predecessors[name].add(barrier)
        if declaration.get("kind") == "validate":
            predecessors[name].update(segment)
            barrier, segment = name, []
        else:
            segment.append(name)
    return predecessors


def ordered_leaf_operations(method, entries):
    if "writtenPolicy" not in method:
        return {}
    _, edges = _leaf_orders(method)
    results = {}
    for leaf, required in edges.items():
        entry = entries[leaf]
        original = entry["constructionOperations"]
        predecessors = _owned_predecessors(entry, required, leaf)
        from heapq import heapify, heappop, heappush
        ordinal = {name: index for index, name in enumerate(original)}
        successors = {name: [] for name in original}
        for name, needed in predecessors.items():
            for prior in needed:
                successors[prior].append(name)
        extent = {name: len(needs) for name, needs in predecessors.items()}
        ready = [ordinal[name] for name, count in extent.items() if not count]
        heapify(ready)
        resolved = []
        while ready:
            item = original[heappop(ready)]
            resolved.append(item)
            for later in successors[item]:
                extent[later] -= 1
                if extent[later] == 0:
                    heappush(ready,ordinal[later])
        if len(resolved) != len(original):
            fail("conflicting_written_procedure", "The written order conflicts with another requirement or an owned validation boundary", leaf=leaf)
        results[leaf] = resolved
    return results

def _case_only(rule):
    if not isinstance(rule, dict):
        return False
    if len(rule) == 1:
        key, value = next(iter(rule.items()))
        if key in {"ratio", "compare"}:
            return value["left"]["from"] == value["right"]["from"] == "case"
        if key == "not":
            return _case_only(value)
        if key in {"all", "any"}:
            return isinstance(value, list) and bool(value) and all(_case_only(child) for child in value)
    return rule.get("from") == "case"


def guarded_leaf_orders(method, entries):
    """Only case observations can select execution order before a leaf runs.

    A condition on the finished output stays in post-construction validation.
    Positive conjunctions are necessary; alternatives and negations are not
    silently converted to precedence. Missing case evidence cannot grant an
    exception: constrain the provisional plan unless an exemption is proven.
    """
    from .knowledge_providers import pointer_segment
    policy = method.get("writtenPolicy", {})
    if policy.get("schema") not in (_PROCEDURE_SCHEMA, _RELATIONAL_SCHEMA, _TYPED_RELATIONAL_SCHEMA):
        return {}
    paths = {"/writtenProcedures/" + pointer_segment(leaf): leaf for leaf in entries}
    result = {}
    def direct(node):
        if "procedure" in node:
            yield node["procedure"]
        for child in node.get("all", ()):
            yield from direct(child)
    for rule in policy["rules"]:
        exceptions = rule.get("exceptions")
        if rule["kind"] != "constraint" or not exceptions or not all(_case_only(item) for item in exceptions):
            continue
        for procedure in direct(rule["condition"]):
            trace = procedure["trace"]
            leaf = paths.get(trace["path"]) if trace["from"] == "native" else None
            if leaf is not None:
                result.setdefault(leaf, []).append((procedure["before"], procedure["after"], exceptions))
    _, static = _leaf_orders(method) if result else (None, {})
    return {leaf: (_owned_predecessors(entries[leaf], static.get(leaf, ()), leaf), guards)
            for leaf, guards in result.items()}


def compile_guarded_order(steps, base, guards):
    """Plan a stable case-specific topological order without running effects."""
    from .knowledge_providers import Concat, Fold, Map
    ordinal = {name: index for index, name in enumerate(steps)}
    dependencies = [[ordinal[name] for name in sorted(base[step])] for step in steps]
    case = G(V("state"), "/writtenCase", C(None))
    edges = List(*(R(before=C(ordinal[before]), after=C(ordinal[after]),
        required=Q("eq", Q("in", C(True), List(*(_condition(item, 5, case=case) for item in exceptions))), C(False)))
        for before, after, exceptions in guards))
    table = Map(C(list(range(len(steps)))), R(step=V("stepOrdinal"), needed=Concat(
        At(C(dependencies), V("stepOrdinal")),
        Map(Filter(V("guardedEdges"), Both(G(V("edge"), "/required"),
            Q("eq", G(V("edge"), "/after"), V("stepOrdinal"))), "edge"), G(V("edge"), "/before"), "edge"))),
        "stepOrdinal")
    plan = Fold(V("stepTable"), R(remaining=V("stepTable"), order=C([])), L([("readySteps",
        Filter(G(V("orderState"), "/remaining"), Q("eq", Len(Filter(G(V("pendingStep"), "/needed"),
            Q("eq", Q("in", V("predecessor"), G(V("orderState"), "/order")), C(False)), "predecessor")), C(0)),
            "pendingStep"))],
        T(Q("gt", Len(V("readySteps")), C(0)), L([("nextStep", G(At(V("readySteps"), C(0)), "/step"))],
            R(order=Concat(G(V("orderState"), "/order"), List(V("nextStep"))),
              remaining=Filter(G(V("orderState"), "/remaining"), Q("ne", G(V("pendingStep"), "/step"), V("nextStep")), "pendingStep"))),
            V("orderState"))), name="planningTurn", accumulator="orderState")
    return L([("guardedEdges", edges), ("stepTable", table), ("casePlan", plan)], G(V("casePlan"), "/order"))


def _typed(value, name):
    return G({"op": "match", "value": value, "pattern": {"$var": "writtenTyped", "$type": name}}, "/matched")


def _predicate(rule, case=None):
    _exact(rule, {"from", "path", "op", "value"}, {"unit"})
    scope, path, op, expected = (rule[k] for k in ("from", "path", "op", "value"))
    if not isinstance(scope, str) or scope not in {"case", "native"} or not isinstance(path, str) or not path.startswith("/") \
            or len(_utf8(path)) > 2048 or re.search(r"~(?![01])", path) or not isinstance(op, str) or op not in _COMPARATORS:
        fail("invalid_written_rule", "An authored rule needs a typed evaluation path and comparator")
    if type(expected) is int and _I64_MIN <= expected <= _I64_MAX:
        kind = "integer"
    elif type(expected) is bool:
        kind = "boolean"
    elif isinstance(expected, str) and len(_utf8(expected)) <= 4096 and "\0" not in expected:
        kind = "string"
    else:
        fail("invalid_written_rule", "A rule operand must be an exact integer, boolean or bounded literal")
    if op not in {"eq", "ne"} and kind != "integer":
        fail("invalid_written_rule", "Only exact integer quantities have ordered written-rule comparators")

    observed = G((case if case is not None else I("/context")) if scope == "case" else I("/native"), path, C(None))
    if "unit" in rule:
        unit = rule["unit"]
        if kind != "integer" or not isinstance(unit, str) or not unit.strip() or len(_utf8(unit)) > 64:
            fail("invalid_written_rule", "A written quantity needs an exact integer threshold and unit")
        observed = L([("writtenQuantity", observed)],
            T(Q("eq", G(V("writtenQuantity"), "/unit", C(None)), C(unit)),
              G(V("writtenQuantity"), "/value", C(None)), C(None)))
    typed = _typed(V("writtenValue"), kind)
    if kind == "integer":
        typed = T(typed, Both(Q("ge", V("writtenValue"), C(_I64_MIN)),
                             Q("le", V("writtenValue"), C(_I64_MAX))), C(False))
    return L([("writtenValue", observed)], T(typed, Q(op, V("writtenValue"), C(expected)), C(None)))


def _dimension(address, unit, case=None):
    _exact(address, {"from", "path"})
    scope, path = address["from"], address["path"]
    if scope not in ("case", "native") or not isinstance(path, str) or not path.startswith("/") \
            or len(_utf8(path)) > 2048 or re.search(r"~(?![01])", path):
        fail("invalid_written_rule", "A ratio needs an exact observed dimension")
    raw = G((case if case is not None else I("/context")) if scope == "case" else I("/native"), path, C(None))
    if unit is None:
        return raw
    return L([("dimension", raw)], T(Q("eq", G(V("dimension"), "/unit", C(None)), C(unit)),
                                   G(V("dimension"), "/value", C(None)), C(None)))


def _compare(rule, case=None, version=5):
    """Compare two exact observations, in the same measured or categorical domain."""
    _exact(rule, {"left", "right", "op"}, {"unit", "type"} if version >= 6 else {"unit"})
    op = rule["op"]
    if not isinstance(op, str) or op not in _COMPARATORS:
        fail("invalid_written_rule", "A relational written rule needs a comparator")
    unit = rule.get("unit")
    if "unit" in rule and (not isinstance(unit, str) or not unit.strip() or len(_utf8(unit)) > 64):
        fail("invalid_written_rule", "A relational written rule needs a valid common unit")
    kind = rule.get("type", "integer")
    if kind not in ("integer", "boolean", "string") or (kind != "integer" and (op not in ("eq", "ne") or "unit" in rule)):
        fail("invalid_written_rule", "Categorical relations require exact equality or inequality without measurement units")
    def admitted(name):
        value = V(name)
        typed = _typed(value, kind)
        if kind != "integer":
            return typed
        return T(typed, Both(Q("ge", value, C(_I64_MIN)), Q("le", value, C(_I64_MAX))), C(False))
    return L([("compareLeft", _dimension(rule["left"], unit, case)),
              ("compareRight", _dimension(rule["right"], unit, case))],
             T(Both(admitted("compareLeft"), admitted("compareRight")),
               Q(op, V("compareLeft"), V("compareRight")), C(None)))


def _ratio(rule, case=None):
    _exact(rule, {"left", "right", "op", "numerator", "denominator"}, {"unit"})
    n, d, op = (rule[k] for k in ("numerator", "denominator", "op"))
    if type(n) is not int or type(d) is not int or not 1 <= n <= _I64_MAX or not 1 <= d <= _I64_MAX \
            or not isinstance(op, str) or op not in _COMPARATORS:
        fail("invalid_written_rule", "A written proportion needs a positive exact ratio and comparator")
    unit = rule.get("unit")
    if "unit" in rule and (not isinstance(unit, str) or not unit.strip() or len(_utf8(unit)) > 64):
        fail("invalid_written_rule", "A written proportion needs a valid common unit")

    # Compare left*d with right*n. Neither product need fit an i64 or a
    # JSON number. Carry base-2^31 limbs using only existing VM exact integers.
    mask = (1 << 31) - 1
    def product(term, multiplier, prefix):
        carry, bindings, digits = C(0), [], []
        scale = [(multiplier >> (31 * j)) & mask for j in range(3)]
        for position in range(5):
            accum = carry
            for j in range(3):
                k = position - j
                if 0 <= k < 3 and scale[k]:
                    piece = Z("and", Z("shr", term, C(31 * j)), C(mask))
                    accum = Z("add", accum, Z("mul", piece, C(scale[k])))
            key = prefix + str(position)
            bindings.append((key, accum))
            digits.append(Z("and", V(key), C(mask)))
            carry = Z("shr", V(key), C(31))
        return bindings, [*digits, carry]

    a, left = product(V("ratioLeft"), d, "ratioL")
    b, right = product(V("ratioRight"), n, "ratioR")
    order = C(0)
    for x, y in zip(left, right):
        order = T(Q("eq", x, y), order, T(Q("lt", x, y), C(-1), C(1)))
    def admitted(name, minimum):
        value = V(name)
        return T(_typed(value, "integer"), Both(Q("ge", value, C(minimum)),
                                               Q("le", value, C(_I64_MAX))), C(False))
    return L([("ratioLeft", _dimension(rule["left"], unit, case)), ("ratioRight", _dimension(rule["right"], unit, case))],
        T(Both(admitted("ratioLeft", 0), admitted("ratioRight", 1)),
            L([*a, *b], Q(op, order, C(0))), C(None)))


def _procedure(rule):
    _exact(rule, {"trace", "before", "after"})
    before, after = rule["before"], rule["after"]
    if not all(isinstance(step, str) and step.strip() and len(_utf8(step)) <= 4096 and "\0" not in step
               for step in (before, after)) or before == after:
        fail("invalid_written_rule", "Procedural order must refer to two distinct exact step identities")
    trace = _dimension(rule["trace"], None)
    def positions(step):
        return Filter(Range(C(0), Len(V("writtenOrder"))),
                      Q("eq", At(V("writtenOrder"), V("stepIndex")), C(step)), "stepIndex")
    # Require both steps to have been observed exactly once. Absence or a
    # repeated identity (for example a repair loop) is not evidence of order.
    return L([("writtenOrder", trace)],
        T(_typed(V("writtenOrder"), "array"),
          L([("invalidSteps", Filter(V("writtenOrder"), Q("eq", _typed(V("item"), "string"), C(False)))),
             ("beforeSteps", positions(before)), ("afterSteps", positions(after))],
            T(Both(Q("eq", Len(V("invalidSteps")), C(0)),
                   Q("eq", Len(V("beforeSteps")), C(1)), Q("eq", Len(V("afterSteps")), C(1))),
              Q("lt", At(V("beforeSteps"), C(0)), At(V("afterSteps"), C(0))), C(None))), C(None)))


def _condition(rule, version, depth=0, *, case=None):
    """Lower authored Boolean structure without treating missing facts as false."""
    if depth > _MAX_BOOLEAN_DEPTH:
        fail("invalid_written_rule", "Authored expression nesting exceeds the admitted depth")
    if version >= 2 and isinstance(rule, dict) and len(rule) == 1:
        key, value = next(iter(rule.items()))
        if key == "compare" and version >= 5:
            return _compare(value, case, version)
        if key == "ratio" and version >= 3:
            return _ratio(value, case)
        if key == "procedure" and version >= 4:
            return _procedure(value)
        if key == "not":
            child = _condition(value, version, depth + 1, case=case)
            return L([("writtenChild", child)],
                T(Q("eq", V("writtenChild"), C(None)), C(None), Q("eq", V("writtenChild"), C(False))))
        if key in {"all", "any"}:
            if not isinstance(value, list) or not value:
                fail("invalid_written_rule", "Authored Boolean groups must have operands")
            rows = List(*(_condition(child, version, depth + 1, case=case) for child in value))
            decisive = key == "any"
            return L([("writtenChildren", rows)], T(Q("in", C(decisive), V("writtenChildren")), C(decisive),
                T(Q("in", C(None), V("writtenChildren")), C(None), C(not decisive))))
    return _predicate(rule, case)


def compile_written_evaluation(policy):
    """Emit the real native VM expression used by production and Laboratory."""
    _exact(policy, {"schema", "source", "rules"})
    source = _utf8(policy["source"])
    rules = policy["rules"]
    schemas = (_SCHEMA, _COMPOSED_SCHEMA, _RATIO_SCHEMA, _PROCEDURE_SCHEMA, _RELATIONAL_SCHEMA, _TYPED_RELATIONAL_SCHEMA)
    if policy["schema"] not in schemas or not policy["source"].strip() or not isinstance(rules, list) or not 1 <= len(rules) <= 4096:
        fail("invalid_written_methodology", "Expected a written Methodology and an admitted rule collection")
    version = schemas.index(policy["schema"]) + 1
    seen, rows = set(), []
    for rule in rules:
        _exact(rule, {"id", "kind", "span", "condition"}, {"exceptions"})
        identity, kind, span = (rule[k] for k in ("id", "kind", "span"))
        if not isinstance(identity, str) or not _ID.fullmatch(identity) or identity in seen or kind not in ("constraint", "preference"):
            fail("invalid_written_rule", "An authored rule needs a unique identifier and an explicit obligation")
        seen.add(identity)
        _exact(span, {"startByte", "endByte"})
        start, end = span["startByte"], span["endByte"]
        if type(start) is not int or type(end) is not int or not 0 <= start < end <= len(source):
            fail("unanchored_written_rule", "Reviewed rules must address their exact source span")
        try:
            if not source[start:end].decode("utf-8").strip():
                fail("unanchored_written_rule", "A written rule cannot point to an empty source span")
        except UnicodeDecodeError:
            fail("unanchored_written_rule", "A written rule cannot split a source character")

        exceptions = rule.get("exceptions", [])
        if not isinstance(exceptions, list) or len(exceptions) > 64 or ("exceptions" in rule and not exceptions):
            fail("invalid_written_rule", "Written-rule exceptions require a nonempty admitted list")
        values = List(*(_condition(exception, version) for exception in exceptions))
        first = C(None)
        for index in reversed(range(len(exceptions))):
            first = T(Q("eq", {"op":"at","value":V("writtenExceptions"),"key":C(index)}, C(True)), C(index), first)
        condition = _condition(rule["condition"], version)
        status = T(Q("ne", V("writtenExemption"), C(None)), C("exempt"),
            T(Q("eq", V("writtenPrimary"), C(True)), C("satisfied"),
              T(Either(Q("eq", V("writtenPrimary"), C(None)), Q("in", C(None), V("writtenExceptions"))),
                C("insufficient-observation"), C("not-satisfied"))))
        rows.append(L([("writtenPrimary", condition), ("writtenExceptions", values), ("writtenExemption", first)],
            R(rule=C(identity), kind=C(kind), span=C(span), status=status, matchedException=V("writtenExemption"))))
    failures = Filter(V("writtenTrace"), Both(Q("eq", G(V("item"), "/kind"), C("constraint")),
        Q("ne", G(V("item"), "/status"), C("exempt")),
        Q("ne", G(V("item"), "/status"), C("satisfied"))))
    return L([("writtenTrace", List(*rows))], R(schema=C("asterion.written-method-evaluation/1"),
        constraintsSatisfied=Q("eq", Len(failures), C(0)), trace=V("writtenTrace")))
