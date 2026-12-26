"""Owned duplex passage interpretation and bounded exact-span correction.

The learned parser supplies linguistic readings. Native checks compare every
asserted commitment, causal link, reference and time against the retained world
state. Parse coverage and inference uncertainty remain explicit; syntax alone
does not certify prose meaning or external facts.
"""
from __future__ import annotations

from hashlib import sha256
import math


from .contracts import OwnedFault, canonical, digest
from .document_revision import apply_revision, revision_schema, revision_limits, protected_spans
from .narrative import time_value, SUPPORTED
from .resolver import object_schema
from .structured import DecodePolicy, decode_values, validate


WHITE_SPACE = "\t\n\v\f\r \u0085\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a\u2028\u2029\u202f\u205f\u3000"


def semantic_limits(record):
    keys = ("maximum_clauses", "maximum_claims", "maximum_references", "maximum_label_bytes", "maximum_text_bytes", "context_capacity", "maximum_repairs")
    if not isinstance(record, dict) or any(type(record.get(key)) is not int or record[key] <= 0 for key in keys):
        raise OwnedFault("unavailable_resource", "Duplex parsing requires its actual complete bounded profile", fields=keys)
    return {key: record[key] for key in keys}


def semantic_schema(text, memory, limits):
    limits = semantic_limits(limits)
    if not isinstance(text, str) or len(text.encode("utf-8")) > limits["maximum_text_bytes"]:
        raise OwnedFault("resumable_pause", "Complete passage is outside this admitted semantic extent")
    label = {"type": "string", "minLength": 1, "maxLength": limits["maximum_label_bytes"]}
    scalar = {"oneOf": [label, {"type": "number", "maxDigits": 20}, {"type": "boolean"}, {"type": "null"}]}
    nullable = lambda values: {"oneOf": [{"type": "null"}, {"enum": sorted(values)}]} if values else {"type": "null"}
    bounded = lambda value, count: {"type": "array", "maxItems": count, "items": value}
    position = {"type": "integer", "minimum": 0, "maximum": len(text), "maxDigits": 20}
    span = object_schema({"start": position, "end": position, "text": {"type": "string", "maxLength": limits["maximum_text_bytes"]}})
    state = object_schema({"kind": {"const": "state"}, "entity": nullable(memory["entities"]), "property": label, "value": scalar,
        "time": {"type": "number", "minimum": 0, "maxDigits": 20}, "polarity": {"enum": ["positive", "negative"]}, "reference": nullable(memory["assertions"])})
    event = object_schema({"kind": {"const": "event"}, "event": nullable(memory["events"]), "time": {"type": "number", "minimum": 0, "maxDigits": 20},
        "participants": bounded(nullable(memory["entities"]), limits["maximum_references"]), "polarity": {"enum": ["positive", "negative"]}})
    causal = object_schema({"kind": {"const": "causal"}, "cause": nullable(memory["events"]), "effect": nullable(memory["events"]), "polarity": {"enum": ["positive", "negative"]}})
    mention = object_schema({"span": span, "alternatives": bounded(nullable(memory["entities"]), limits["maximum_references"]), "selected": nullable(memory["entities"])})
    clause = object_schema({"span": span, "commitment": {"enum": ["asserted", "hypothetical", "questioned", "quoted", "nonpropositional"]},
        "speaker": nullable(memory["entities"]), "claims": bounded({"oneOf": [state, event, causal]}, limits["maximum_claims"]),
        "mentions": bounded(mention, limits["maximum_references"])})
    return object_schema({"clauses": bounded(clause, limits["maximum_clauses"])})


def actual_span(text, span):
    return (isinstance(span, dict) and type(span.get("start")) is int and type(span.get("end")) is int
            and 0 <= span["start"] <= span["end"] <= len(text) and span.get("text") == text[span["start"]:span["end"]])


def check_reading(text, reading, memory, *, permitted_ambiguities=(), budget):
    """Return reproducible counterexamples; no confidence changes canon."""
    cursor, failures, witnesses = 0, [], []
    permissions = {(row["start"], row["end"], tuple(sorted(row["entities"]))) for row in permitted_ambiguities
                   if actual_span(text, {**row, "text": row.get("text")})}
    for ordinal, clause in enumerate(reading["clauses"]):
        budget.charge(work=1)
        span = clause["span"]
        if not actual_span(text, span) or span["start"] < cursor:
            failures.append({"code": "literal-or-overlapping-semantic-span", "span": span, "clause": ordinal})
            continue
        if any(scalar not in WHITE_SPACE for scalar in text[cursor:span["start"]]):
            failures.append({"code": "unparsed-source-content", "span": {"start": cursor, "end": span["start"], "text": text[cursor:span["start"]]}})
        cursor = span["end"]
        if clause["commitment"] == "quoted" and clause["speaker"] not in memory["entities"]:
            failures.append({"code": "unavailable-quotation-speaker", "span": span})
        if clause["commitment"] == "nonpropositional" and clause["claims"]:
            failures.append({"code": "nonpropositional-claim-conflict", "span": span})
        for mention in clause["mentions"]:
            budget.charge(work=len(mention["alternatives"]) + 1)
            local = mention["span"]
            alternatives = mention["alternatives"]
            if not actual_span(text, local) or not span["start"] <= local["start"] <= local["end"] <= span["end"]:
                failures.append({"code": "ungrounded-reference-span", "span": span, "mention": mention})
                continue
            if len(set(alternatives)) != len(alternatives) or not alternatives or any(value not in memory["entities"] for value in alternatives):
                failures.append({"code": "unavailable-native-referent", "span": local, "mention": mention})
                continue
            admitted = (local["start"], local["end"], tuple(sorted(alternatives))) in permissions
            if len(alternatives) > 1 and not admitted or mention["selected"] not in alternatives:
                failures.append({"code": "unresolved-native-coreference", "span": local, "mention": mention})
        for claim in clause["claims"]:
            budget.charge(work=1)
            status, support = "nonasserted", []
            if clause["commitment"] != "asserted":
                witnesses.append({"span": span, "claim": claim, "status": status, "support": support, "canonicalAcceptance": False})
                continue
            kind = claim["kind"]
            if kind == "state":
                instant = time_value(claim["time"])
                conflicts = []
                if claim["entity"] in memory["entities"]:
                    for identity, fact in memory["assertions"].items():
                        budget.charge(work=1)
                        if fact["entity"] != claim["entity"] or fact["property"] != claim["property"] or fact.get("status") not in SUPPORTED:
                            continue
                        if time_value(fact.get("start", 0)) > instant or fact.get("end") is not None and time_value(fact["end"]) <= instant:
                            continue
                        if canonical(fact["value"]) == canonical(claim["value"]) and fact.get("polarity", "positive") == claim["polarity"]:
                            support.append(identity)
                        elif fact["status"] in ("accepted", "observed"):
                            conflicts.append(identity)
                status = "supported" if support and not conflicts and (claim["reference"] is None or claim["reference"] in support) else "unsupported-native-state"
            elif kind == "event":
                event = memory["events"].get(claim["event"])
                if event is not None and claim["polarity"] == event.get("polarity", "positive") and time_value(event["time"]) == time_value(claim["time"]) and set(claim["participants"]) <= set(event["participants"]):
                    status, support = "supported", [claim["event"]]
                else:
                    status = "unsupported-native-event"
            elif kind == "causal":
                event = memory["events"].get(claim["effect"])
                # The absence of a causal edge is not a proof of its negation.
                if event is not None and claim["cause"] in memory["events"] and claim["polarity"] == "positive" and claim["cause"] in event["causes"]:
                    status, support = "supported", [claim["cause"], claim["effect"]]
                elif event is not None and claim["cause"] in memory["events"] and claim["polarity"] == "negative" and claim["cause"] in event.get("excludedCauses", ()):
                    status, support = "supported", [claim["cause"], claim["effect"]]
                else:
                    status = "unearned-native-causal-link"
            else:
                raise OwnedFault("invalid_semantic_reading", "Unknown semantic claim type")
            witness = {"span": span, "claim": claim, "status": status, "support": support, "canonicalAcceptance": False}
            witnesses.append(witness)
            if status != "supported":
                failures.append({"code": status, "span": span, "claim": claim})
    if any(scalar not in WHITE_SPACE for scalar in text[cursor:]):
        failures.append({"code": "unparsed-source-content", "span": {"start": cursor, "end": len(text), "text": text[cursor:]}})
    return {"compatible": not failures, "counterexamples": failures, "witnesses": witnesses, "completeLiteralCoverage": not any(row["code"] == "unparsed-source-content" for row in failures),
            "sourceSha256": sha256(text.encode("utf-8")).hexdigest(), "nativeMemoryRevision": digest(memory), "canonicalWrite": False}


def parser_calibration(value):
    if not isinstance(value, dict) or not value.get("revision") or not value.get("evidence") or value.get("independent") is not True:
        raise OwnedFault("unacquired", "Duplex interpretation needs independent frozen calibration evidence")
    coefficients = value.get("length_normalized_log_probability_coefficients")
    if not isinstance(coefficients, list) or len(coefficients) != 2 or not all(type(number) in (int, float) and math.isfinite(number) for number in coefficients):
        raise OwnedFault("invalid_calibration", "Actual semantic parser calibration requires finite intercept/score coefficients")
    if not 0 < value.get("minimum_probability", 0) < 1:
        raise OwnedFault("invalid_calibration", "Semantic parsing decision threshold has no actual domain")
    return value


def parser_probability(proposal, calibration):
    intercept, slope = calibration["length_normalized_log_probability_coefficients"]
    score = proposal["log_probability"] / max(1, len(proposal["tokens"]))
    logit = max(-700., min(700., intercept + slope * score))
    return 1 / (1 + math.exp(-logit))


def parse_document(model, tokenizer, text, memory, native, *, assets, request, budget, retention):
    import torch  # Only the optional host learned-model path needs PyTorch.
    limits = semantic_limits(assets.get("semantic_limits"))
    calibration = parser_calibration(assets.get("semantic_parser_calibration"))
    policy_record = assets.get("semantic_parser_policy")
    if policy_record is None:
        raise OwnedFault("unacquired", "Owned semantic parser has no acquired decoding policy")
    policy = policy_record if isinstance(policy_record, DecodePolicy) else DecodePolicy(**policy_record)
    schema = semantic_schema(text, memory, limits)
    readings, rejected, attempts = [], [], []
    for iteration in range(limits["maximum_repairs"] + 1):
        captured = {"text": text, "nativeMemory": memory, "instruction": request.get("brief", ""),
                    "permittedAmbiguities": request.get("permitted_ambiguities", ()), "counterexamples": rejected}
        tokens = tokenizer.encode(canonical(captured).decode("utf-8"), bos=True, eos=True)
        if len(tokens) > limits["context_capacity"]:
            raise OwnedFault("resumable_pause", "Complete duplex text and authority require a larger captured context", tokens=len(tokens))
        budget.charge(work=len(tokens) * model.spec.context_width * 4)
        encoded = model.intent(torch.tensor([tokens], dtype=torch.long, device=native.device))
        context = torch.cat((native, encoded), 1)
        retention.claim((encoded, context))
        decoded = decode_values(model.semantic_parser, tokenizer, context, schema, policy, budget)
        if not decoded["complete"]:
            raise OwnedFault("resumable_pause", "Duplex semantic interpretation has an unclosed plausible frontier", decode=decoded)
        rejected = []
        for proposal in decoded["values"]:
            checked = check_reading(text, proposal["value"], memory, permitted_ambiguities=request.get("permitted_ambiguities", ()), budget=budget)
            malformed = [failure for failure in checked["counterexamples"] if failure["code"] in ("literal-or-overlapping-semantic-span", "ungrounded-reference-span")]
            if malformed:
                rejected.append({"reading": proposal["value"], "counterexamples": malformed})
                continue
            probability = parser_probability(proposal, calibration)
            readings.append({"reading": proposal["value"], "tokens": proposal["tokens"], "probability": probability,
                "check": checked, "calibration": calibration["revision"], "supportedInterpretation": probability >= calibration["minimum_probability"]})
        attempts.append({"iteration": iteration, "rejected": rejected, "readings": len(readings)})
        retention.claim(attempts)
        if readings:
            break
    if not readings:
        raise OwnedFault("unaccepted_candidate", "Owned parser produced no complete native reading")
    result = {"readings": readings, "complete": True, "compatible": all(row["check"]["compatible"] and row["supportedInterpretation"] for row in readings),
              "calibration": calibration["revision"], "modelScope": calibration.get("scope"), "canonicalAcceptance": False, "parseRepair": attempts}
    retention.claim(result)
    return result


def repair_scope(text, counterexamples):
    """Exact affected intervals; every other scalar remains protected."""
    spans = []
    for failure in counterexamples:
        span = failure.get("span")
        if not actual_span(text, span):
            raise OwnedFault("unresolved_correspondence", "Semantic repair lacks an actual pinned source span", counterexample=failure)
        spans.append((span["start"], span["end"]))
    merged = []
    for start, end in sorted(spans):
        if merged and start <= merged[-1][1]:
            merged[-1] = merged[-1][0], max(end, merged[-1][1])
        else:
            merged.append((start, end))
    cursor, protected = 0, []
    for start, end in merged:
        if start > cursor:
            protected.append({"start": cursor, "end": start, "source": text[cursor:start]})
        cursor = max(cursor, end)
    if cursor < len(text):
        protected.append({"start": cursor, "end": len(text), "source": text[cursor:]})
    return [{"start": start, "end": end, "source": text[start:end]} for start, end in merged], protected


def rebase_spans(spans, correspondence):
    result = []
    for source in spans:
        mapped = [span for span in correspondence if span["kind"] == "unchanged" and span["source"][0] <= source["start"] <= source["end"] <= span["source"][1]]
        if len(mapped) != 1:
            raise OwnedFault("protected_continuity", "Repair lost an independently protected text correspondence")
        delta = mapped[0]["target"][0] - mapped[0]["source"][0]
        result.append({**source, "start": source["start"] + delta, "end": source["end"] + delta})
    return result


def correct_document(model, tokenizer, text, memory, native, *, assets, request, budget, retention):
    """Bounded acquired revision, retaining each actual counterexample/recheck."""
    import torch  # Only the optional host learned-model path needs PyTorch.
    limits = semantic_limits(assets.get("semantic_limits"))
    revision_bounds = revision_limits(assets.get("revision_limits"))
    references = sorted(set(memory["entities"]) | set(memory["assertions"]) | set(memory["events"]))
    original, steps, history = text, [], set()
    protected = protected_spans(text, request.get("semantic_protected_spans", ()))
    permissions = list(request.get("permitted_ambiguities", ()))
    for permission in permissions:
        if not actual_span(text, permission):
            raise OwnedFault("unresolved_correspondence", "Deliberately ambiguous source requires its actual text span")
        protected.append({"start": permission["start"], "end": permission["end"], "source": permission["text"]})
    for iteration in range(limits["maximum_repairs"] + 1):
        parsed = parse_document(model, tokenizer, text, memory, native, assets=assets, request={**request, "permitted_ambiguities": permissions}, budget=budget, retention=retention)
        if parsed["compatible"]:
            return {"text": text, "originalText": original, "semantic": parsed, "repairs": steps, "sourceSha256": sha256(original.encode("utf-8")).hexdigest(),
                    "canonicalAcceptance": False, "state": "native-consistent-calibrated-language-candidate"}
        counterexamples = [failure for row in parsed["readings"] for failure in row["check"]["counterexamples"]]
        if not counterexamples or iteration == limits["maximum_repairs"]:
            raise OwnedFault("unresolved_semantics", "Owned passage correction remains indeterminate or inconsistent", text=text, semantic=parsed, repairs=steps)
        identity = digest({"text": text, "counterexamples": counterexamples})
        if identity in history:
            raise OwnedFault("unresolved_semantics", "Owned correction repeated its actual semantic state", text=text, semantic=parsed, repairs=steps)
        history.add(identity)
        scope, preserved = repair_scope(text, counterexamples)
        captured = {"instruction": request.get("brief", ""), "source": text, "nativeMemory": memory,
                    "counterexamples": counterexamples, "allowedSpans": scope, "protected": protected + preserved}
        tokens = tokenizer.encode(canonical(captured).decode("utf-8"), bos=True, eos=True)
        if len(tokens) > revision_bounds["context_capacity"]:
            raise OwnedFault("resumable_pause", "Complete counterexample and source context require a larger revision profile")
        encoded = model.intent(torch.tensor([tokens], dtype=torch.long, device=native.device))
        context = torch.cat((native, encoded), 1)
        retention.claim((encoded, context))
        declaration = assets.get("revision_policy")
        if declaration is None:
            raise OwnedFault("unacquired", "Owned semantic repair lacks its actual acquired revision policy")
        decoded = decode_values(model.revision, tokenizer, context, revision_schema(text, references, revision_bounds),
            declaration if isinstance(declaration, DecodePolicy) else DecodePolicy(**declaration), budget)
        if not decoded["complete"]:
            raise OwnedFault("resumable_pause", "Semantic repair has an unclosed proposed edit frontier", decode=decoded)
        candidates, rejected = [], []
        for proposal in decoded["values"]:
            try:
                if not proposal["value"]["edits"] or any(not any(span["start"] <= edit["start"] <= edit["end"] <= span["end"] for span in scope) for edit in proposal["value"]["edits"]):
                    raise OwnedFault("scope_mismatch", "Semantic correction extends outside its actual counterexample closure")
                revised = apply_revision(text, proposal["value"], references=references, protected=protected + preserved,
                    limits=revision_bounds, budget=budget, retention=retention)
                candidates.append((proposal, revised))
            except OwnedFault as failure:
                if failure.code not in {"scope_mismatch", "conflicting_revision", "unresolved_correspondence", "protected_continuity"}:
                    raise
                rejected.append({"code": failure.code, "details": failure.details})
        if not candidates:
            raise OwnedFault("unresolved_semantics", "No proposed repair preserves the exact unaffected source", semantic=parsed, rejected=rejected)
        # A repair is deterministic under the actual captured state. Creative
        # novelty belongs to the original authoring stage, not to truth repair.
        proposal, revised = min(candidates, key=lambda row: (-row[0]["log_probability"], canonical(row[0]["tokens"])))
        steps.append({"source": text, "counterexamples": counterexamples, "revision": revised, "tokens": proposal["tokens"], "rejected": rejected})
        permissions = rebase_spans(permissions, revised["correspondence"])
        protected, text = rebase_spans(protected, revised["correspondence"]), revised["text"]
        retention.claim(steps)
    raise OwnedFault("unresolved_semantics", "Owned semantic correction bound exhausted")
