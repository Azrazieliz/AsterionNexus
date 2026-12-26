"""Owned contextual prose revision with exact source-span correspondence.

The acquired revision network proposes grounded Unicode edits. The structural
compiler preserves every untouched scalar and enforces actual protected spans
and native reference identities. It cannot certify literary quality or turn a
textual proposal into an external fact. Its caller rechecks the resulting text
against the actual causal plan and independent source authorities.
"""
from __future__ import annotations

from hashlib import sha256
import math
import random


from .contracts import OwnedFault, canonical
from .resolver import object_schema
from .structured import DecodePolicy, decode_values, validate


def revision_limits(value):
    names = ("maximum_source_scalars", "maximum_source_bytes", "maximum_edits",
             "maximum_replacement_bytes", "maximum_result_bytes", "maximum_references",
             "maximum_reference_bytes", "context_capacity")
    if not isinstance(value, dict) or any(type(value.get(name)) is not int or value[name] <= 0 for name in names):
        raise OwnedFault("unavailable_resource", "Writing revision requires explicit complete native bounds", fields=names)
    return {name: value[name] for name in names}


def actual_references(memory, plan):
    """References are actual entities, facts and events, never lexical guesses."""
    result = set(memory.entities) | set(memory.assertions) | set(memory.events)
    result.update(value["id"] for value in plan["entities"])
    result.update(value["id"] for value in plan["events"])
    return sorted(result)


def revision_schema(source, references, limits):
    limits = revision_limits(limits)
    if not isinstance(source, str) or len(source) > limits["maximum_source_scalars"] or len(source.encode("utf-8")) > limits["maximum_source_bytes"]:
        raise OwnedFault("resumable_pause", "Complete source text exceeds this admitted revision extent")
    references = sorted(set(references))
    if len(references) > limits["maximum_references"] or any(not isinstance(value, str) or len(value.encode("utf-8")) > limits["maximum_reference_bytes"] for value in references):
        raise OwnedFault("resumable_pause", "Actual native reference scope exceeds the admitted revision extent")
    index = {"type": "integer", "minimum": 0, "maximum": len(source), "maxDigits": len(str(len(source))) + 1}
    link = {"enum": references} if references else {"type": "null"}
    edit = object_schema({
        "start": index, "end": index,
        "source": {"type": "string", "maxLength": limits["maximum_source_bytes"]},
        "replacement": {"type": "string", "maxLength": limits["maximum_replacement_bytes"]},
        "references": {"type": "array", "items": link, "maxItems": limits["maximum_references"] if references else 0},
    })
    return object_schema({"edits": {"type": "array", "items": edit, "maxItems": limits["maximum_edits"]}})


def protected_spans(source, values):
    intervals = []
    for value in values:
        if not isinstance(value, dict) or any(type(value.get(key)) is not int for key in ("start", "end")):
            raise OwnedFault("invalid_input", "Protected text requires exact Unicode scalar spans")
        start, end = value["start"], value["end"]
        if not 0 <= start <= end <= len(source):
            raise OwnedFault("invalid_input", "Protected text span is outside the actual source")
        if "source" in value and value["source"] != source[start:end]:
            raise OwnedFault("stale_receipt", "Protected text no longer matches its pinned source")
        intervals.append({**value, "source": source[start:end]})
    return intervals


def source_context(model, tokenizer, source, native, memory, *, assets, request, budget, retention):
    """Condition planning on the entire selected text and its real memory.

    The resource frontier is explicit. No suffix of the document or protected
    native obligation is dropped to make a bounded shape appear successful.
    """
    import torch  # Only the optional host learned-model path needs PyTorch.
    limits = revision_limits(request.get("revision_limits", assets.get("revision_limits")))
    revision_schema(source, sorted(set(memory.entities) | set(memory.assertions) | set(memory.events)), limits)
    captured = {"instruction": request.get("brief", ""), "sourceText": source, "nativeMemory": memory.record(),
                "protected": request.get("protected_assertions", ()), "protectedSpans": protected_spans(source, request.get("protected_spans", ()))}
    tokens = tokenizer.encode(canonical(captured).decode("utf-8"), bos=True, eos=True)
    if len(tokens) > limits["context_capacity"]:
        raise OwnedFault("resumable_pause", "Complete source document and obligations exceed the admitted planning context", tokens=len(tokens))
    budget.charge(work=len(tokens) * model.spec.context_width * 4)
    encoded = model.intent(torch.tensor([tokens], dtype=torch.long, device=native.device))
    complete = torch.cat((native, encoded), 1)
    retention.claim((encoded, complete))
    return complete


def apply_revision(source, value, *, references, protected, limits, budget, retention):
    """Apply one actual proposal atomically; offsets always name the old text."""
    limits = revision_limits(limits)
    schema = revision_schema(source, references, limits)
    if not validate(value, schema):
        raise OwnedFault("invalid_revision", "Owned revision is outside its actual typed source grammar")
    protected = protected_spans(source, protected)
    cursor, target, previous_start = 0, 0, -1
    fragments, edits, correspondence = [], [], []
    admitted = limits["maximum_result_bytes"] * 8 + len(source.encode("utf-8")) * 4
    budget.charge(reserve=admitted)
    transferred = False
    try:
        for index, edit in enumerate(value["edits"]):
            start, end = edit["start"], edit["end"]
            budget.charge(work=1 + len(edit["source"]) + len(edit["replacement"]))
            if not cursor <= start <= end <= len(source) or start == previous_start:
                raise OwnedFault("conflicting_revision", "Text edits overlap, repeat an insertion anchor, or change source ordering", index=index)
            if edit["source"] != source[start:end]:
                raise OwnedFault("unresolved_correspondence", "Proposed source span does not contain its exact claimed text", index=index)
            if len(edit["replacement"].encode("utf-8")) > limits["maximum_replacement_bytes"]:
                raise OwnedFault("resource_exhausted", "Replacement text exceeds its explicit byte budget")
            for protected_ in protected:
                left, right = protected_["start"], protected_["end"]
                overlap = start < right and end > left
                interior_insertion = start == end and left < start < right
                if overlap or interior_insertion:
                    raise OwnedFault("protected_continuity", "Owned revision touches protected exact source text", index=index, protected=protected_)
            unchanged = source[cursor:start]
            fragments.append(unchanged)
            if unchanged:
                correspondence.append({"source": [cursor, start], "target": [target, target + len(unchanged)], "kind": "unchanged"})
            target += len(unchanged)
            replacement = edit["replacement"]
            fragments.append(replacement)
            output = {**edit, "sourceSpan": [start, end], "targetSpan": [target, target + len(replacement)]}
            edits.append(output)
            correspondence.append({"source": [start, end], "target": output["targetSpan"], "kind": "replaced", "references": edit["references"]})
            target += len(replacement)
            cursor, previous_start = end, start
        suffix = source[cursor:]
        fragments.append(suffix)
        if suffix:
            correspondence.append({"source": [cursor, len(source)], "target": [target, target + len(suffix)], "kind": "unchanged"})
        text = "".join(fragments)
        if len(text.encode("utf-8")) > limits["maximum_result_bytes"]:
            raise OwnedFault("resumable_pause", "Revised document exceeds its admitted result byte extent")
        result = {"text": text, "originalText": source, "edits": edits, "correspondence": correspondence,
                "coordinateSystem": "unicode-scalar", "sourceSha256": sha256(source.encode("utf-8")).hexdigest(),
                "protected": protected, "nativeReferences": sorted(set(references)), "semanticAcceptance": "requires-actual-parse-back"}
        retention.claim(result, credit=admitted)
        transferred = True
        return result
    finally:
        if not transferred:
            budget.release(admitted)


def revise_document(model, tokenizer, source, native, memory, planning, *, assets, request, budget, retention):
    import torch  # Only the optional host learned-model path needs PyTorch.
    limits = revision_limits(request.get("revision_limits", assets.get("revision_limits")))
    references = actual_references(memory, planning["plan"])
    schema = revision_schema(source, references, limits)
    protected = protected_spans(source, request.get("protected_spans", ()))
    captured = {"instruction": request.get("brief", ""), "source": source, "nativeMemory": memory.record(),
                "plan": planning["plan"], "protected": protected, "nativeReferences": references}
    tokens = tokenizer.encode(canonical(captured).decode("utf-8"), bos=True, eos=True)
    if len(tokens) > limits["context_capacity"]:
        raise OwnedFault("resumable_pause", "Complete revision source and native obligations require a larger admitted context", tokens=len(tokens))
    budget.charge(work=len(tokens) * model.spec.context_width * 4)
    source_context = model.intent(torch.tensor([tokens], dtype=torch.long, device=native.device))
    context = torch.cat((native, source_context), 1)
    retention.claim((source_context, context))
    declaration = request.get("revision_policy", assets.get("revision_policy"))
    if declaration is None:
        raise OwnedFault("unacquired", "Owned document revision has no acquired decoding policy")
    policy = declaration if isinstance(declaration, DecodePolicy) else DecodePolicy(**declaration)
    decoded = decode_values(model.revision, tokenizer, context, schema, policy, budget)
    if not decoded["complete"]:
        raise OwnedFault("resumable_pause", "Owned document revision frontier is incomplete", decode=decoded)
    surviving, rejected = [], []
    for proposal in decoded["values"]:
        try:
            revised = apply_revision(source, proposal["value"], references=references, protected=protected, limits=limits, budget=budget, retention=retention)
            surviving.append((proposal, revised))
        except OwnedFault as failure:
            rejected.append({"value": proposal["value"], "code": failure.code, "details": failure.details})
    if not surviving:
        raise OwnedFault("unaccepted_candidate", "No owned revision preserves the actual source constraints", rejected=rejected)
    if request.get("deterministic") and len(surviving) != 1:
        raise OwnedFault("ambiguous", "Multiple source-grounded revisions require a choice", alternatives=[value for _, value in surviving])
    maximum = max(proposal["log_probability"] for proposal, _ in surviving)
    selected, revision = random.Random(request["seed"]).choices(surviving, weights=[math.exp(proposal["log_probability"] - maximum) for proposal, _ in surviving], k=1)[0]
    return {**revision, "tokens": selected["tokens"], "rejected": rejected,
            "alternatives": [value for proposal, value in surviving if proposal is not selected], "nativeContext": context}
