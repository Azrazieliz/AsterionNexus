"""Exact owned narrative graph revision and causal replay.

Language models propose these typed changes. This compiler applies only the
declared original narrative authority, replays the complete affected causal
state, and retains exact before/after records. An observed or accepted external
assertion is never rewritten by a prose proposal.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math

from .contracts import OwnedFault, canonical, digest
from .resolver import object_schema


LOCAL_AUTHORITY = "original-narrative-construction"
SUPPORTED = frozenset(("accepted", "observed", "inferred"))


def time_value(value):
    if isinstance(value, dict) and set(value) == {"numerator", "denominator"}:
        if type(value["numerator"]) is not int or type(value["denominator"]) is not int or value["denominator"] <= 0:
            raise OwnedFault("invalid_time", "Native narrative clock requires an exact reduced rational")
        result = Fraction(value["numerator"], value["denominator"])
    elif type(value) is int or type(value) is float and math.isfinite(value):
        result = Fraction(str(value))
    else:
        raise OwnedFault("invalid_time", "Native narrative clock is not finite numeric state")
    return result


def local_record(table, value):
    return value.get("authority") == LOCAL_AUTHORITY and (table != "assertions" or value.get("status") == "inferred")


def claim_matches(fact, requirement):
    return (canonical(fact["value"]) == canonical(requirement["value"])
            and fact.get("polarity","positive") == requirement.get("polarity","positive"))


def claim_opposes(fact, requirement):
    identical_value = canonical(fact["value"]) == canonical(requirement["value"])
    return (not claim_matches(fact,requirement) if identical_value else
            fact.get("polarity","positive") == requirement.get("polarity","positive") == "positive")


def continuous_support(event, requirement, assertions, budget):
    start = time_value(event["time"])
    end = start + time_value(event["duration"])
    intervals, threats = [], []
    for key, fact in assertions.items():
        budget.charge(work=1)
        if (fact["entity"],fact["property"]) != (requirement["entity"],requirement["property"]):
            continue
        begin = time_value(fact.get("start",0))
        finish = end if fact.get("end") is None else min(end,time_value(fact["end"]))
        if begin >= end or finish <= max(begin,start):
            continue
        if fact["status"] == "conflict" or fact["status"] in SUPPORTED and claim_opposes(fact,requirement):
            threats.append({"id":key,"event":fact.get("source")})
        elif fact["status"] in SUPPORTED and claim_matches(fact,requirement):
            intervals.append((begin,finish,key))
    budget.charge(work=len(intervals)*max(1,len(intervals).bit_length()))
    cursor, supporting = start, []
    for begin, finish, key in sorted(intervals):
        if begin > cursor:
            break
        if finish > cursor:
            cursor=finish
            supporting.append(key)
    if threats or cursor < end:
        raise OwnedFault("unresolved_continuity","A replayed event threatens or leaves a gap in continuous support",event=event["id"],
            requirement=requirement,continuousUntil=list(cursor.as_integer_ratio()),threats=threats)
    rational_record=lambda value:{"numerator":value.numerator,"denominator":value.denominator}
    return {"valid":True,"event":event["id"],"requirement":requirement,
        "window":{"start":rational_record(start),"end":rational_record(end),"endpoint":"exclusive-end"},
        "continuousUntil":rational_record(cursor),"assertions":supporting,"threats":[]}


def event_schema(bounds, *, with_intent=False):
    label = {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}
    scalar = {"oneOf": [label, {"type": "number", "maxDigits": 20}, {"type": "boolean"}, {"type": "null"}]}
    assertion = object_schema({"entity": label, "property": label, "value": scalar})
    assertion["properties"]["holds"] = {"enum":["at-start","through-end"]}
    assertion["properties"]["polarity"] = {"enum":["positive","negative"]}
    effect = object_schema({"id": label, "entity": label, "property": label, "value": scalar})
    effect["properties"]["polarity"] = {"enum":["positive","negative"]}
    effect["properties"]["at"] = {"enum":["start","completion"]}
    bounded = lambda item, count, minimum=0: {"type": "array", "items": item, "minItems": minimum, "maxItems": count}
    schema = object_schema({"id": label, "time": {"type": "number", "minimum": 0, "maxDigits": 20},
        "duration": {"type": "number", "minimum": 0, "maxDigits": 20}, "viewpoint": label,
        "participants": bounded(label, bounds["maximum_entities"], 1), "causes": bounded(label, bounds["maximum_events"]),
        "preconditions": bounded(assertion, bounds["maximum_claims"]),
        "effects": bounded(effect, bounds["maximum_claims"]),
        "purpose": label, "discourse": label})
    schema["properties"]["completedCauses"] = bounded(label,bounds["maximum_events"])
    if with_intent:
        reason = object_schema({"kind":{"enum":["perceived-world","attributed-belief"]},
            "entity":label,"property":label,"value":scalar,
            "polarity":{"enum":["positive","negative"]},"assertion":{"oneOf":[{"type":"null"},label]}})
        schema["properties"]["intent"] = object_schema({"actor":label,"goal":label,"reasons":bounded(reason,bounds["maximum_claims"],1)})
    return schema


def mutation_schema(memory, bounds):
    """The decoder sees actual immutable old records, not guessed versions."""
    label = {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}
    scalar = {"oneOf": [label, {"type": "number", "maxDigits": 20}, {"type": "boolean"}, {"type": "null"}]}
    variants = []
    replacements = {
        "entities": object_schema({"id": label, "name": label, "role": label,
            "source": {"oneOf": [{"type": "null"}, {"enum": sorted(memory["entities"])}]} if memory["entities"] else {"type": "null"}}),
        "events": event_schema(bounds),
        "assertions": object_schema({"entity": label, "property": label, "value": scalar,
            "start": {"type": "number", "minimum": 0, "maxDigits": 20},
            "end": {"oneOf": [{"type": "null"}, {"type": "number", "minimum": 0, "maxDigits": 20}]}}),
    }
    for table in ("entities", "assertions", "events"):
        for identity, before in sorted(memory[table].items()):
            if not local_record(table, before) or table == "assertions" and before.get("source") in memory["events"]:
                continue
            replacement = deepcopy(replacements[table])
            if table != "assertions":
                replacement["properties"]["id"] = {"const": identity}
            variants.append(object_schema({"table": {"const": table}, "id": {"const": identity},
                "before": {"const": before}, "after": {"oneOf": [{"type": "null"}, replacement]}}))
    return {"type": "array", "items": {"oneOf": variants} if variants else {"type": "null"},
            "maxItems": bounds["maximum_entities"] + bounds["maximum_events"] + bounds["maximum_claims"] if variants else 0}


def temporal_schema(bounds):
    label = {"type": "string", "minLength": 1, "maxLength": bounds["maximum_text_bytes"]}
    point = object_schema({"event": label, "point": {"enum": ["start", "end"]}})
    return {"type": "array", "maxItems": bounds["maximum_claims"], "items": object_schema({
        "id": label, "left": point, "right": point,
        "upper": {"type": "number", "maxDigits": 20}, "source": label})}


def temporal_closure(events, constraints, budget):
    """Verify native difference constraints with exact Bellman--Ford closure.

    All authored event endpoints remain pinned. Constraint edges and fixed
    endpoint edges share the same graph, so a purported ordering cannot move an
    existing event behind the author's back. A negative cycle is a conflict.
    """
    points = {"origin": Fraction(0)}
    for identity, event in events.items():
        beginning, duration = time_value(event["time"]), time_value(event["duration"])
        if beginning < 0 or duration < 0:
            raise OwnedFault("invalid_time", "Narrative event has a negative clock or extent", event=identity)
        points[(identity, "start")], points[(identity, "end")] = beginning, beginning + duration
    edges = []
    for point, value in points.items():
        if point != "origin":
            edges.extend((("origin", point, value, {"fixed": point}), (point, "origin", -value, {"fixed": point})))
    for constraint in constraints:
        left, right = tuple(constraint["left"][key] for key in ("event", "point")), tuple(constraint["right"][key] for key in ("event", "point"))
        if left not in points or right not in points:
            raise OwnedFault("unavailable_referent", "Temporal relation names an absent native event endpoint", constraint=constraint)
        edges.append((right, left, time_value(constraint["upper"]), constraint))
    distances, predecessor = dict.fromkeys(points, Fraction(0)), {}
    changed = None
    for iteration in range(len(points)):
        changed = None
        for source, target, upper, witness in edges:
            budget.charge(work=1)
            candidate = distances[source] + upper
            if candidate < distances[target]:
                distances[target], predecessor[target], changed = candidate, (source, witness), target
        if changed is None:
            break
    if changed is not None:
        node = changed
        for _ in points:
            node = predecessor[node][0]
        cycle, first = [], node
        while True:
            source, witness = predecessor[node]
            cycle.append({"from": source, "to": node, "constraint": witness})
            node = source
            if node == first:
                break
        raise OwnedFault("temporal_conflict", "Native temporal closure has an exact negative cycle", cycle=cycle)
    return {"algorithm": "exact-rational-bellman-ford", "constraints": deepcopy(constraints),
            "points": [{"event": key[0], "point": key[1], "time": {"numerator": value.numerator, "denominator": value.denominator}}
                       for key, value in points.items() if key != "origin"], "feasible": True}


def _facts(assertions, instant):
    return {key: fact for key, fact in assertions.items() if time_value(fact.get("start", 0)) <= instant
            and (fact.get("end") is None or instant < time_value(fact["end"]))}


def revise_graph(memory, plan, *, protected, budget):
    """Produce a private native candidate and complete dependency impact trace."""
    old = {table: deepcopy(memory[table]) for table in ("entities", "assertions", "events")}
    candidate, changes, changed_ids = deepcopy(old), [], set()
    protected = set(protected)
    if not protected <= old["assertions"].keys():
        raise OwnedFault("unavailable_referent", "Protected native assertion is absent")
    touched = set()
    for mutation in plan.get("changes", ()):
        table, identity = mutation["table"], mutation["id"]
        key = table, identity
        if table not in candidate or key in touched or identity not in candidate[table]:
            raise OwnedFault("conflicting_plan", "Narrative mutation repeats or lacks its native target", target=key)
        touched.add(key)
        before, after = candidate[table][identity], mutation["after"]
        if canonical(before) != canonical(mutation["before"]):
            raise OwnedFault("stale_receipt", "Narrative mutation does not match the complete old record", target=key)
        if not local_record(table, before) or identity in protected:
            raise OwnedFault("authority_mismatch", "A local prose plan cannot revise independent canonical evidence", target=key)
        if table == "assertions" and before.get("source") in old["events"]:
            raise OwnedFault("derived_assertion", "Revise the actual event that owns this derived assertion", target=key)
        if after is None:
            del candidate[table][identity]
        else:
            if table != "assertions" and after["id"] != identity:
                raise OwnedFault("authority_mismatch", "Narrative revision cannot relabel independent identity", target=key)
            candidate[table][identity] = {**deepcopy(after), "authority": LOCAL_AUTHORITY}
            if table == "assertions":
                candidate[table][identity]["status"] = "inferred"
        changed_ids.add(identity)
        changes.append({"table": table, "id": identity, "before": deepcopy(before), "after": deepcopy(candidate[table].get(identity))})
    for table, rows in (("entities", plan["entities"]), ("events", plan["events"])):
        seen = set()
        for row in rows:
            budget.charge(work=1)
            identity = row["id"]
            if identity in seen or identity in candidate[table]:
                raise OwnedFault("conflicting_plan", "New native narrative identity already exists", table=table, identity=identity)
            seen.add(identity)
            candidate[table][identity] = {**deepcopy(row), "authority": LOCAL_AUTHORITY}
            changed_ids.add(identity)
            changes.append({"table": table, "id": identity, "before": None, "after": deepcopy(candidate[table][identity])})
    events, entities = candidate["events"], candidate["entities"]
    all_event_ids = set(old["events"]) | set(events)
    effect_owners = {}
    for event_id, event in events.items():
        if not local_record("events", event):
            continue
        for effect in event["effects"]:
            identity = effect.get("id")
            if not isinstance(identity, str) or not identity or identity in effect_owners:
                raise OwnedFault("conflicting_plan", "Every constructed effect needs its own stable native identity", event=event_id, assertion=identity)
            effect_owners[identity] = event_id
            old_fact = candidate["assertions"].get(identity)
            if old_fact is not None and (old_fact.get("source") != event_id or not local_record("assertions", old_fact)):
                raise OwnedFault("authority_mismatch", "An event effect would overwrite another assertion authority", assertion=identity)
    base = {}
    for key, fact in candidate["assertions"].items():
        budget.charge(work=1)
        if fact["entity"] not in entities or fact.get("status") not in (*SUPPORTED, "unknown", "conflict"):
            raise OwnedFault("unavailable_referent", "Native fact lost its actual subject/status", assertion=key)
        if fact.get("source") in all_event_ids and fact.get("authority") == LOCAL_AUTHORITY:
            if key in protected:
                base[key] = deepcopy(fact)
            continue
        value = deepcopy(fact)
        if value.get("endSource") in all_event_ids:
            if "priorEnd" not in value:
                raise OwnedFault("unavailable_provenance", "Replaying this interval requires its actual pre-effect end", assertion=key)
            value["end"] = value.pop("priorEnd")
            value.pop("endSource")
        if value.get("end") is not None and time_value(value["end"]) < time_value(value.get("start", 0)):
            raise OwnedFault("temporal_conflict", "Native fact has an inverted lifetime", assertion=key)
        base[key] = value
    assertions, trace = base, []
    pending = {key for key, event in events.items() if local_record("events", event)}
    # Independent canonical events keep their own already-admitted assertions.
    # Their presence can support a causal edge; replay cannot relabel them as
    # locally invented fiction or synthesize replacement canonical assertions.
    complete = set(events) - pending
    def settle_effects(event, selected, instant, clock):
        identity = event["id"]
        effects = {}
        for index, effect in enumerate(selected):
            budget.charge(work=len(assertions) + 1)
            if effect.get("polarity","positive") not in ("positive","negative"):
                raise OwnedFault("invalid_effect","An exact causal effect needs valid polarity",event=identity)
            if effect["entity"] not in entities:
                raise OwnedFault("unavailable_referent", "Narrative effect has no actual subject", event=identity)
            slot = effect["entity"], effect["property"]
            if any(claim_opposes(prior,effect) for prior in effects.get(slot,())):
                raise OwnedFault("conflicting_effect", "One event assigns incompatible simultaneous values", event=identity, slot=slot)
            effects.setdefault(slot,[]).append(effect)
            for key, fact in list(assertions.items()):
                if (fact["entity"], fact["property"]) != slot or not claim_opposes(fact,effect):
                    continue
                if time_value(fact.get("start", 0)) > instant or fact.get("end") is not None and time_value(fact["end"]) <= instant:
                    continue
                if key in protected or fact.get("authority") != LOCAL_AUTHORITY or fact.get("status") in ("accepted", "observed"):
                    raise OwnedFault("protected_continuity", "A fictional event contradicts protected or independent canonical state", event=identity, assertion=key)
                if time_value(fact.get("start", 0)) == instant and fact.get("source") in complete:
                    raise OwnedFault("conflicting_effect", "Distinct events assert incompatible state at the same native instant", event=identity, assertion=key)
                assertions[key] = {**fact, "priorEnd": fact.get("end"), "end": clock, "endSource": identity}
            key = effect["id"]
            emitted = {**deepcopy(effect), "status": "inferred", "source": identity, "start": clock, "end": None, "authority": LOCAL_AUTHORITY}
            if "viewpoints" in event:
                emitted["viewpoints"] = deepcopy(event["viewpoints"])
            assertions[key] = emitted

    completions, settled = {}, []
    while pending or completions:
        ready = [key for key in sorted(pending) if set(events[key]["causes"]) <= complete]
        identity = min(ready, key=lambda key: (time_value(events[key]["time"]), key)) if ready else None
        due = min(completions,key=lambda key:(completions[key],key)) if completions else None
        if due is not None and (identity is None or completions[due] <= time_value(events[identity]["time"])):
            finish = completions.pop(due)
            event = events[due]
            effects = [effect for effect in event["effects"] if effect.get("at","start")=="completion"]
            clock = finish.numerator if finish.denominator==1 else {"numerator":finish.numerator,"denominator":finish.denominator}
            settle_effects(event,effects,finish,clock)
            settled.append({"event":due,"time":clock,"assertions":[effect["id"] for effect in effects]})
            continue
        if identity is None:
            raise OwnedFault("conflicting_causality", "Native causes are unavailable or cyclic", pending=sorted(pending))
        event, instant = events[identity], time_value(events[identity]["time"])
        if any(time_value(events[cause]["time"]) > instant for cause in event["causes"]):
            raise OwnedFault("conflicting_causality", "An actual causal support lies after its consequence", event=identity)
        completed_causes=event.get("completedCauses",[])
        if (len(set(completed_causes)) != len(completed_causes) or not set(completed_causes) <= set(event["causes"])
                or any(time_value(events[cause]["time"])+time_value(events[cause]["duration"]) > instant for cause in completed_causes)):
            raise OwnedFault("conflicting_causality","A prerequisite requiring completion has not ended",event=identity)
        if not set(event["participants"]) <= entities.keys() or event["viewpoint"] not in entities:
            raise OwnedFault("unavailable_referent", "Narrative event lost a participant or viewpoint", event=identity)
        current = _facts(assertions, instant)
        supports = []
        for requirement in event["preconditions"]:
            budget.charge(work=len(current) + 1)
            if requirement.get("holds","at-start") not in ("at-start","through-end") or requirement.get("polarity","positive") not in ("positive","negative"):
                raise OwnedFault("invalid_precondition","An exact causal precondition needs valid scope and polarity",event=identity)
            known = {key: fact for key, fact in current.items() if fact["entity"] == requirement["entity"] and fact["property"] == requirement["property"]}
            supporting = [key for key, fact in known.items() if fact["status"] in SUPPORTED and claim_matches(fact,requirement)]
            conflicting = [key for key, fact in known.items() if fact["status"] == "conflict" or fact["status"] in SUPPORTED and claim_opposes(fact,requirement)]
            if not supporting or conflicting:
                raise OwnedFault("unresolved_continuity", "Graph revision threatens an actual event precondition", event=identity,
                    requirement=requirement, support=supporting, contradictions=conflicting)
            supports.append({"requirement": requirement, "assertions": supporting})
        if any(effect.get("at","start") not in ("start","completion") for effect in event["effects"]):
            raise OwnedFault("invalid_effect","An effect needs an actual start or completion clock",event=identity)
        settle_effects(event,[effect for effect in event["effects"] if effect.get("at","start")=="start"],instant,event["time"])
        if any(effect.get("at","start")=="completion" for effect in event["effects"]):
            completions[identity] = instant + time_value(event["duration"])
        complete.add(identity)
        pending.remove(identity)
        trace.append({"event": identity, "causes": list(event["causes"]), "supports": supports, "effects": deepcopy(event["effects"])})
    candidate["assertions"] = assertions
    for step in trace:
        event = events[step["event"]]
        windows = [continuous_support(event,requirement,assertions,budget) for requirement in event["preconditions"]
                   if requirement.get("holds","at-start") == "through-end" and time_value(event["duration"]) > 0]
        step["windows"] = windows
        step["supports"].extend(windows)
    temporal = temporal_closure(events, plan.get("temporal", ()), budget)
    for key in protected:
        if key not in assertions or canonical(assertions[key]) != canonical(old["assertions"][key]):
            raise OwnedFault("protected_continuity", "Causal replay altered a protected source assertion", assertion=key)
    impact = set(changed_ids)
    for _ in range(len(events) + len(assertions) + len(entities) + 1):
        additional = {key for key, event in events.items() if set(event["causes"]) & impact or set(event["participants"]) & impact
                      or any(set(row["assertions"]) & impact for item in trace if item["event"] == key for row in item["supports"])}
        additional.update(key for key, fact in assertions.items() if fact.get("source") in impact)
        if additional <= impact:
            break
        impact |= additional
    return {"memory": candidate, "trace": trace, "changes": changes, "impact": sorted(impact), "temporal": temporal,
            "sourceRevision": digest(old), "candidateRevision": digest(candidate), "canonicalWrite": False,
            "effectClock": "exact-event-start-or-completion", "settledEffects": settled, "authority": LOCAL_AUTHORITY}
