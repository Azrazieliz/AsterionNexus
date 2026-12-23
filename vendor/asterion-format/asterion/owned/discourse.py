"""Owned long-form discourse construction, causal memory and parse-back checks."""
from __future__ import annotations

from copy import deepcopy
from dataclasses import dataclass
from fractions import Fraction
import math
import random
import torch

from .contracts import OwnedFault, canonical, digest
from .resolver import object_schema
from .structured import DecodePolicy, decode_values, validate


@dataclass
class NarrativeMemory:
    entities: dict
    assertions: dict
    events: dict
    revision: str

    @classmethod
    def from_record(cls, record):
        value = deepcopy(record)
        expected = value.pop("revision", None)
        revision = digest(value)
        if expected is not None and revision != expected:
            raise OwnedFault("stale_receipt", "Native narrative memory revision differs")
        if set(value) != {"entities", "assertions", "events"}:
            raise OwnedFault("invalid_memory", "Narrative memory requires actual entity/assertion/event tables")
        for key, assertion in value["assertions"].items():
            if assertion["entity"] not in value["entities"] or assertion.get("status") not in ("accepted", "observed", "inferred", "unknown", "conflict"):
                raise OwnedFault("invalid_memory", "A narrative assertion has invalid native authority/status", assertion=key)
        return cls(value["entities"], value["assertions"], value["events"], revision)

    def record(self):
        value = {"entities": self.entities, "assertions": self.assertions, "events": self.events}
        return {**value, "revision": digest(value)}

    def facts_at(self, time, *, viewpoint=None):
        from .narrative import time_value
        time = time_value(time)
        selected = {}
        for key, fact in self.assertions.items():
            beginning = time_value(fact.get("start", 0))
            ending = None if fact.get("end") is None else time_value(fact["end"])
            if beginning <= time and (ending is None or time < ending) and (viewpoint is None or fact.get("viewpoints") is None or viewpoint in fact["viewpoints"]):
                selected[key] = fact
        return selected

    def apply(self, plan, *, protected, budget):
        from .narrative import revise_graph
        result = revise_graph(self.record(), plan, protected=protected, budget=budget)
        candidate = NarrativeMemory.from_record(result["memory"])
        return candidate, {key: value for key, value in result.items() if key != "memory"}


def plan_schema(memory, *, maximum_entities, maximum_events, maximum_claims, maximum_text_bytes):
    from .narrative import event_schema, mutation_schema, temporal_schema
    bounds = {"maximum_entities": maximum_entities, "maximum_events": maximum_events,
              "maximum_claims": maximum_claims, "maximum_text_bytes": maximum_text_bytes}
    label = {"type": "string", "minLength": 1, "maxLength": maximum_text_bytes}
    bounded = lambda item, count, minimum=0: {"type": "array", "items": item, "minItems": minimum, "maxItems": count}
    entity = object_schema({"id": label, "name": label, "role": label,
                            "source": {"oneOf": [{"type": "null"}, {"enum": sorted(memory.entities)}]} if memory.entities else {"type": "null"}})
    # A factual passage, a local linguistic correction or a viewpoint edit
    # need not invent a new world event. Empty additions preserve the actual
    # source graph while still allowing nonempty authored/revised prose.
    return object_schema({"entities": bounded(entity, maximum_entities), "events": bounded(event_schema(bounds), maximum_events),
                          "structure": bounded(label, maximum_events), "changes": mutation_schema(memory.record(), bounds),
                          "temporal": temporal_schema(bounds)})


def construct_plan(model, tokenizer, native, memory, *, assets, request, budget, retention):
    policy_record = request.get("planning_policy", assets.get("planning_policy"))
    if not policy_record:
        raise OwnedFault("unacquired", "Owned discourse decoding policy is unavailable")
    policy = policy_record if isinstance(policy_record, DecodePolicy) else DecodePolicy(**policy_record)
    bounds = request["discourse_limits"]
    schema = plan_schema(memory, **bounds)
    limits = assets.get("discourse_repair_limits")
    if not isinstance(limits, dict) or any(type(limits.get(key)) is not int or limits[key] <= 0 for key in ("maximum_revisions", "maximum_counterexamples", "context_capacity")):
        raise OwnedFault("unavailable_resource", "Discourse correction requires actual complete admitted bounds")
    accepted, rejected, search = [], [], []
    initial_context = native
    semantic_failures = {"invalid_time", "conflicting_plan", "stale_receipt", "authority_mismatch", "derived_assertion", "unavailable_referent", "unavailable_provenance",
        "temporal_conflict", "conflicting_causality", "unresolved_continuity", "conflicting_effect", "protected_continuity"}
    for iteration in range(limits["maximum_revisions"] + 1):
        result = decode_values(model.planner, tokenizer, native, schema, policy, budget)
        if not result["complete"]:
            raise OwnedFault("resumable_pause", "Discourse construction frontier is incomplete", decode=result, search=search)
        rejected = []
        for candidate in result["values"]:
            try:
                revised, trace = memory.apply(candidate["value"], protected=request.get("protected_assertions", ()), budget=budget)
                retention.claim((revised, trace, candidate))
                accepted.append((candidate, revised, trace))
            except OwnedFault as failure:
                if failure.code not in semantic_failures:
                    raise
                rejected.append({"value": candidate["value"], "code": failure.code, "details": failure.details})
        search.append({"iteration": iteration, "rejected": rejected, "accepted": len(accepted), "decode_policy": policy.revision})
        retention.claim(search)
        if accepted:
            break
        if iteration == limits["maximum_revisions"] or len(rejected) > limits["maximum_counterexamples"]:
            break
        captured = {"instruction": request.get("brief", ""), "nativeMemory": memory.record(), "sourceText": request.get("original_text"),
                    "protected": request.get("protected_assertions", ()), "protectedSpans": request.get("protected_spans", ()), "counterexamples": rejected}
        tokens = tokenizer.encode(canonical(captured).decode("utf-8"), bos=True, eos=True)
        if len(tokens) > limits["context_capacity"]:
            raise OwnedFault("resumable_pause", "Full causal counterexamples require a larger captured discourse context", search=search)
        budget.charge(work=len(tokens) * model.spec.context_width * 4)
        encoded = model.intent(torch.tensor([tokens], dtype=torch.long, device=native.device))
        native = torch.cat((initial_context, encoded), 1)
        retention.claim((encoded, native))
    if not accepted:
        raise OwnedFault("unaccepted_candidate", "Bounded owned discourse revision has no coherent native candidate", rejected=rejected, search=search)
    if request.get("deterministic") and len(accepted) > 1:
        raise OwnedFault("ambiguous", "Several coherent discourse structures require an explicit choice", plans=[a[0]["value"] for a in accepted])
    # Selection is between actual distinct model-proposed, structurally coherent
    # solutions. The recorded seed does not select a fixed canned narrative.
    random_source = random.Random(request["seed"])
    maximum = max(candidate[0]["log_probability"] for candidate in accepted)
    weights = [math.exp(candidate[0]["log_probability"] - maximum) for candidate in accepted]
    selected = random_source.choices(accepted, weights=weights, k=1)[0]
    proposal, revised, trace = selected
    tokens = torch.tensor([proposal["tokens"]], dtype=torch.long, device=native.device)
    hidden = model.planner.hidden(tokens, native)
    direct_plan_state = model.planner.state_projection(hidden)
    outcome = {"plan": proposal["value"], "memory": revised.record(), "causal_trace": trace,
            "native_context": torch.cat((native, direct_plan_state), 1), "rejected": rejected,
            "plan_tokens": proposal["tokens"], "search": search}
    retention.claim(outcome)
    return outcome


def parse_back(model, tokenizer, text, plan, native, *, policy, budget):
    """Acquired semantic entailment check with honest calibrated uncertainty."""
    if not policy or not policy.get("calibration_revision") or not policy.get("evidence"):
        raise OwnedFault("unacquired", "Semantic parse-back lacks independent calibration evidence")
    if not 0 < policy["acceptance_probability"] < 1:
        raise OwnedFault("invalid_policy", "Semantic parse-back decision domain")
    witnesses = []
    for event in plan["events"]:
        claims = [*event["preconditions"], *event["effects"]]
        for claim in claims:
            # This is local textual evidence and a typed predicted claim, not a
            # prompt sent to another file or a canonical override.
            tokens = tokenizer.encode(canonical({"text": text, "claim": claim, "time": event["time"]}).decode("utf-8"), bos=True, eos=True)
            budget.charge(work=len(tokens) * model.spec.width * model.spec.depth)
            values = model.judge(torch.tensor([tokens], dtype=torch.long, device=native.device), native)[0]
            probabilities = torch.softmax(values.double() / policy["temperature"], -1)
            labels = ("entailed", "contradicted", "unknown")
            selected = int(probabilities.argmax())
            status = labels[selected] if float(probabilities[selected]) >= policy["acceptance_probability"] else "unknown"
            witnesses.append({"claim": claim, "event": event["id"], "status": status,
                "probabilities": dict(zip(labels, probabilities.tolist())), "calibration": policy["calibration_revision"],
                "source": "owned-semantic-inference", "canonical_acceptance": False})
    return witnesses
