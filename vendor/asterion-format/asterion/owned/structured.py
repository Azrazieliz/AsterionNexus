"""Constrained owned-model decoding of native typed values.

Grammar constrains representation and authorized native domains; the acquired
model supplies interpretation/construction. This is not a keyword interpreter
or a set of semantic response templates. Distinct supported interpretations are
retained and a finite decode cutoff is never reported as a complete parse.
"""
from __future__ import annotations

from dataclasses import dataclass
from functools import lru_cache
import json
import math

from .contracts import OwnedFault, canonical


@dataclass(frozen=True)
class Literal:
    value: bytes


@dataclass(frozen=True)
class Bytes:
    values: frozenset[int]


@dataclass(frozen=True)
class Text:
    """One raw UTF-8 scalar, potentially split over several token pieces."""
    pending: int = 0
    lo: int = 0x80
    hi: int = 0xBF

    def advance(self, byte, rest):
        # The enclosing Repeat has already deducted the first byte. Require
        # room for the entire scalar, not merely a syntactically valid lead.
        repeat = rest[0]
        if self.pending:
            if not self.lo <= byte <= self.hi or repeat.maximum < self.pending:
                return None
            repeat = Repeat(repeat.value, max(0, repeat.minimum - 1), repeat.maximum - 1)
            prefix = (Text(self.pending - 1),) if self.pending > 1 else ()
            return prefix + (repeat,) + rest[1:]
        if 32 <= byte <= 127 and byte not in (34, 92):
            return rest
        if 0xC2 <= byte <= 0xDF:
            step = Text(1)
        elif 0xE0 <= byte <= 0xEF:
            step = Text(2, 0xA0 if byte == 0xE0 else 0x80, 0x9F if byte == 0xED else 0xBF)
        elif 0xF0 <= byte <= 0xF4:
            step = Text(3, 0x90 if byte == 0xF0 else 0x80, 0x8F if byte == 0xF4 else 0xBF)
        else:
            return None
        return (step,) + rest if step.pending <= repeat.maximum else None


@dataclass(frozen=True)
class Choice:
    values: tuple[tuple, ...]


@dataclass(frozen=True)
class Repeat:
    value: tuple
    minimum: int
    maximum: int


@dataclass(frozen=True)
class ObjectFields:
    """One shared bounded field table, with explicit omission state.

    A nullable value and an absent native field have different meanings. The
    field cursor admits the latter without expanding every subset of optional
    fields into a separate grammar or inventing a value for an absent field.
    """
    fields: tuple[tuple, ...]
    required: tuple[bool, ...]
    index: int = 0
    nonempty: bool = False


def grammar(schema, *, max_depth=32):
    if max_depth <= 0:
        raise OwnedFault("invalid_schema", "Native schema nesting exceeds declared depth")
    if "const" in schema:
        return (Literal(canonical(schema["const"])),)
    if "enum" in schema:
        if not schema["enum"]:
            raise OwnedFault("invalid_schema", "Empty canonical value domain")
        return (Choice(tuple((Literal(canonical(v)),) for v in schema["enum"])),)
    if "oneOf" in schema:
        return (Choice(tuple(grammar(s, max_depth=max_depth - 1) for s in schema["oneOf"])),)
    type_ = schema.get("type")
    if type_ == "object":
        properties = schema.get("properties", {})
        if not isinstance(properties, dict):
            raise OwnedFault("invalid_schema", "Native object fields must be a named schema map")
        required = set(schema.get("required", properties.keys()))
        additional = schema.get("additionalProperties", False)
        if required - properties.keys():
            raise OwnedFault("invalid_schema", "Native typed objects require bounded declared fields")
        if isinstance(additional, dict):
            minimum, maximum = schema.get("minProperties", 0), schema.get("maxProperties")
            names = schema.get("propertyNames", {})
            if properties or required or type(minimum) is not int or type(maximum) is not int or not 0 <= minimum <= maximum:
                raise OwnedFault("invalid_schema", "Native map extent and exclusive typed value schema are required")
            if names.get("type") != "string":
                raise OwnedFault("invalid_schema", "Native map keys require a bounded string schema")
            element = (*grammar(names, max_depth=max_depth - 1), Literal(b":"),
                       *grammar(additional, max_depth=max_depth - 1))
            if maximum == 0:
                return (Literal(b"{}"),)
            nonempty = (*element, Repeat((Literal(b","), *element), max(0, minimum - 1), maximum - 1))
            middle = (Choice(((), nonempty)),) if minimum == 0 else nonempty
            return (Literal(b"{"), *middle, Literal(b"}"))
        if additional is not False:
            raise OwnedFault("invalid_schema", "Untyped additional native object fields are forbidden")
        fields = tuple((Literal(canonical(key) + b":"), *grammar(child, max_depth=max_depth - 1))
                       for key, child in sorted(properties.items()))
        return (Literal(b"{"), ObjectFields(fields, tuple(key in required for key in sorted(properties))), Literal(b"}"))
    if type_ == "array":
        minimum, maximum = schema.get("minItems", 0), schema.get("maxItems")
        if type(minimum) is not int or type(maximum) is not int or not 0 <= minimum <= maximum:
            raise OwnedFault("invalid_schema", "Native array bounds are mandatory")
        element = grammar(schema["items"], max_depth=max_depth - 1)
        if maximum == 0:
            return (Literal(b"[]"),)
        nonempty = (*element, Repeat((Literal(b","), *element), max(0, minimum - 1), maximum - 1))
        middle = (Choice(((), nonempty)),) if minimum == 0 else nonempty
        return (Literal(b"["), *middle, Literal(b"]"))
    if type_ == "string":
        minimum, maximum = schema.get("minLength", 0), schema.get("maxLength")
        if type(minimum) is not int or type(maximum) is not int or not 0 <= minimum <= maximum:
            raise OwnedFault("invalid_schema", "Native string byte bound is mandatory")
        if schema.get("format") == "canonical-uint64":
            if maximum < 1:
                raise OwnedFault("invalid_schema", "Canonical integer text requires positive extent")
            digits = Bytes(frozenset(b"0123456789"))
            return (Literal(b'"'), Choice(((Literal(b"0"),),
                    (Bytes(frozenset(b"123456789")), Repeat((digits,), 0, min(20, maximum) - 1)))), Literal(b'"'))
        if "format" in schema:
            raise OwnedFault("invalid_schema", "Unknown native string format", format=schema["format"])
        ordinary = Text()
        escaped = (Literal(b"\\"), Bytes(frozenset(b'"\\/bfnrt')))
        unicode_escape = (Literal(b"\\u"), *(Bytes(frozenset(b"0123456789abcdefABCDEF")) for _ in range(4)))
        return (Literal(b'"'), Repeat((Choice(((ordinary,), escaped, unicode_escape)),), minimum, maximum), Literal(b'"'))
    if type_ in ("integer", "number"):
        max_digits = schema.get("maxDigits", 20)
        if not 1 <= max_digits <= 128:
            raise OwnedFault("invalid_schema", "Native numeric lexical bound")
        digit = Bytes(frozenset(b"0123456789"))
        integer = Choice(((Literal(b"0"),), (Bytes(frozenset(b"123456789")), Repeat((digit,), 0, max_digits - 1))))
        value = [Choice(((), (Literal(b"-"),))), integer]
        if type_ == "number":
            value += [Choice(((), (Literal(b"."), Repeat((digit,), 1, max_digits))))]
            exponent = (Bytes(frozenset(b"eE")), Choice(((), (Literal(b"+"),), (Literal(b"-"),))),
                        Repeat((digit,), 1, max_digits))
            value += [Choice(((), exponent))]
        return tuple(value)
    if type_ == "boolean":
        return (Choice(((Literal(b"true"),), (Literal(b"false"),))),)
    if type_ == "null":
        return (Literal(b"null"),)
    raise OwnedFault("invalid_schema", "Unsupported or unconstrained native value grammar", type=type_)


class GrammarMachine:
    def __init__(self, schema, budget, *, max_states):
        self.budget, self.max_states = budget, max_states
        self.initial = self.closure(frozenset((grammar(schema),)))
        self.cache = {}

    def closure(self, states):
        queue, complete, seen = list(states), set(), set()
        while queue:
            state = queue.pop()
            if state in seen:
                continue
            seen.add(state)
            self.budget.charge(work=1)
            if len(seen) > self.max_states:
                raise OwnedFault("resource_exhausted", "Typed decoding grammar state budget")
            if not state:
                complete.add(())
                continue
            first, rest = state[0], state[1:]
            if isinstance(first, Choice):
                queue.extend(value + rest for value in first.values)
            elif isinstance(first, Repeat):
                if first.minimum == 0:
                    queue.append(rest)
                if first.maximum:
                    queue.append(first.value + (Repeat(first.value, max(0, first.minimum - 1), first.maximum - 1),) + rest)
            elif isinstance(first, ObjectFields):
                if first.index == len(first.fields):
                    queue.append(rest)
                else:
                    if not first.required[first.index]:
                        queue.append((ObjectFields(first.fields, first.required, first.index + 1, first.nonempty),) + rest)
                    prefix = (Literal(b","),) if first.nonempty else ()
                    queue.append(prefix + first.fields[first.index] +
                                 (ObjectFields(first.fields, first.required, first.index + 1, True),) + rest)
            elif isinstance(first, Literal) and not first.value:
                queue.append(rest)
            else:
                complete.add(state)
        return frozenset(complete)

    def step(self, states, byte):
        key = (states, byte)
        if key in self.cache:
            return self.cache[key]
        next_states = set()
        for state in states:
            if not state:
                continue
            first, rest = state[0], state[1:]
            if isinstance(first, Literal) and first.value[0] == byte:
                next_states.add((Literal(first.value[1:]),) + rest)
            elif isinstance(first, Bytes) and byte in first.values:
                next_states.add(rest)
            elif isinstance(first, Text):
                advanced = first.advance(byte, rest)
                if advanced is not None:
                    next_states.add(advanced)
        result = self.closure(frozenset(next_states))
        self.cache[key] = result
        return result

    def tokens(self, states, tokenizer):
        result = {}
        for token, piece in sorted(tokenizer.pieces.items()):
            current = states
            for byte in piece:
                current = self.step(current, byte)
                if not current:
                    break
            if current:
                result[token] = current
        if () in states:
            result[tokenizer.EOS] = frozenset(((),))
        return result


def validate(value, schema):
    if "const" in schema:
        return type(value) is type(schema["const"]) and value == schema["const"]
    if "enum" in schema:
        return any(type(value) is type(item) and value == item for item in schema["enum"])
    if "oneOf" in schema:
        return sum(validate(value, alternative) for alternative in schema["oneOf"]) == 1
    type_ = schema.get("type")
    if type_ == "object":
        if not isinstance(value, dict):
            return False
        properties = schema.get("properties", {})
        required = set(schema.get("required", properties.keys()))
        additional = schema.get("additionalProperties", False)
        if isinstance(additional, dict):
            return (not properties and not required and schema.get("minProperties", 0) <= len(value) <= schema["maxProperties"]
                    and all(validate(key, schema["propertyNames"]) and validate(child, additional) for key, child in value.items()))
        return (additional is False and required <= value.keys() <= properties.keys()
                and all(validate(child, properties[key]) for key, child in value.items()))
    if type_ == "array":
        return isinstance(value, list) and schema.get("minItems", 0) <= len(value) <= schema["maxItems"] and all(validate(v, schema["items"]) for v in value)
    if type_ == "string":
        if not isinstance(value, str):
            return False
        try:
            length = len(value.encode("utf-8"))
        except UnicodeEncodeError:  # Python JSON can return an isolated escaped surrogate.
            return False
        if not schema.get("minLength", 0) <= length <= schema["maxLength"]:
            return False
        if schema.get("format") == "canonical-uint64":
            return bool(value) and value.isascii() and value.isdecimal() and str(int(value)) == value and int(value) <= (1 << 64) - 1
        return "format" not in schema
    if type_ in ("integer", "number"):
        if type(value) not in ((int,) if type_ == "integer" else (int, float)) or not math.isfinite(value):
            return False
        return (schema.get("minimum", -math.inf) <= value <= schema.get("maximum", math.inf)
                and ("exclusiveMinimum" not in schema or value > schema["exclusiveMinimum"])
                and ("exclusiveMaximum" not in schema or value < schema["exclusiveMaximum"]))
    return type(value) is bool if type_ == "boolean" else value is None if type_ == "null" else False


@dataclass(frozen=True)
class DecodePolicy:
    beam_width: int
    max_tokens: int
    max_grammar_states: int
    plausibility_log_margin: float
    max_interpretations: int
    revision: str


def _unique_json_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate native structured key")
        result[key] = value
    return result


def decode_values(sequence, tokenizer, native_context, schema, policy, budget, *, prefix_tokens=(), native_mask=None):
    """Deterministic bounded constrained beam; all distinct surviving values remain."""
    import torch  # Offline reference execution only. The grammar itself needs no model backend.
    if min(policy.beam_width, policy.max_tokens, policy.max_grammar_states, policy.max_interpretations) <= 0:
        raise OwnedFault("invalid_policy", "Constrained decoder bounds")
    if next(sequence.parameters()).device.type != "cpu":
        raise OwnedFault("unsupported_numeric_policy", "Deterministic interpretation uses the strict CPU profile")
    machine = GrammarMachine(schema, budget, max_states=policy.max_grammar_states)
    initial = tuple(prefix_tokens) or (tokenizer.BOS,)
    beams = [(0.0, initial, machine.initial, b"")]
    finished = []
    truncated = False
    discarded_bound = -math.inf
    with torch.inference_mode():
        for _ in range(policy.max_tokens):
            expanded = []
            for score, tokens, states, raw in beams:
                budget.charge(work=len(tokens) * sequence.spec.width * sequence.spec.depth)
                allowed = machine.tokens(states, tokenizer)
                if not allowed:
                    continue
                tensor = torch.tensor([tokens], dtype=torch.long, device=native_context.device)
                log_probabilities = sequence(tensor, native_context, native_mask=native_mask)[0, -1].double().log_softmax(-1)
                order = sorted(allowed, key=lambda token: (-float(log_probabilities[token]), token))
                for token in order:
                    candidate_score = score + float(log_probabilities[token])
                    if token == tokenizer.EOS:
                        try:
                            value = json.loads(raw.decode("utf-8"), object_pairs_hook=_unique_json_object)
                        except (ValueError, UnicodeDecodeError):
                            continue
                        if validate(value, schema):
                            finished.append((candidate_score, canonical(value), value, tokens + (token,)))
                    else:
                        expanded.append((candidate_score, tokens + (token,), allowed[token], raw + tokenizer.pieces[token]))
            if not expanded:
                beams = []
                break
            expanded.sort(key=lambda item: (-item[0], item[1]))
            if finished:
                best_complete = max(item[0] for item in finished)
                # Continuations cannot increase log-probability. This is an
                # admissible numeric pruning bound under the pinned policy.
                expanded = [item for item in expanded if item[0] >= best_complete - policy.plausibility_log_margin]
            if len(expanded) > policy.beam_width:
                # A budgeted beam does not assert exhaustive semantic coverage.
                # Record if a discarded branch remains within plausible bounds.
                discarded_bound = max(discarded_bound, expanded[policy.beam_width][0])
            beams = expanded[:policy.beam_width]
            if not beams:
                break
        if beams:
            truncated = True
    best = max((item[0] for item in finished), default=-math.inf)
    truncated = truncated or (math.isfinite(discarded_bound)
                              and discarded_bound >= best - policy.plausibility_log_margin)
    unique = {}
    for score, key, value, tokens in sorted(finished, key=lambda item: (-item[0], item[1])):
        if score >= best - policy.plausibility_log_margin:
            unique.setdefault(key, {"value": value, "log_probability": score, "tokens": list(tokens)})
    if len(unique) > policy.max_interpretations:
        truncated = True
    values = [value for _, value in sorted(unique.items())][:policy.max_interpretations]
    return {"complete": not truncated, "values": values, "decode_policy": policy.revision,
            "bounded_search": {"beam": policy.beam_width, "tokens": policy.max_tokens, "truncated": truncated}}
