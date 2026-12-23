"""Future native narrative/duplex checks. Not executed during code-only work."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault, canonical
from asterion.owned.narrative import LOCAL_AUTHORITY, revise_graph, temporal_closure
from asterion.owned.semantic import check_reading, repair_scope, rebase_spans


def budget():
    return Budget(max_bytes=32_000_000, max_work=10_000_000, max_outputs=4_000_000)


def memory():
    return {"entities": {"person": {"id": "person", "name": "Mira", "role": "traveller", "source": None, "authority": LOCAL_AUTHORITY},
                         "other": {"id": "other", "name": "Sol", "role": "traveller", "source": None, "authority": LOCAL_AUTHORITY}},
            "assertions": {"initial-place": {"entity": "person", "property": "location", "value": "home", "status": "inferred", "start": 0, "end": None, "authority": LOCAL_AUTHORITY}}, "events": {}}


def event(identity, time, before, after, *, causes=()):
    return {"id": identity, "time": time, "duration": 0, "viewpoint": "person", "participants": ["person"], "causes": list(causes),
            "preconditions": [{"entity": "person", "property": "location", "value": before}],
            "effects": [{"id": identity + "/location", "entity": "person", "property": "location", "value": after}],
            "purpose": "authored movement", "discourse": "asserted original event"}


def plan(*events, changes=(), temporal=()):
    return {"entities": [], "events": list(events), "changes": list(changes), "temporal": list(temporal), "structure": []}


def test_actual_graph_replay_preserves_history_and_rejects_threatened_later_preconditions():
    source = memory()
    initial = revise_graph(source, plan(event("leave", 1, "home", "harbor"), event("arrive", 2, "harbor", "ship", causes=["leave"])), protected=[], budget=budget())
    assert source == memory()
    actual = initial["memory"]
    assert actual["assertions"]["initial-place"]["end"] == 1
    assert actual["assertions"]["initial-place"]["priorEnd"] is None
    assert actual["assertions"]["initial-place"]["endSource"] == "leave"
    assert actual["assertions"]["leave/location"]["end"] == 2
    assert canonical(revise_graph(actual, plan(), protected=[], budget=budget())["memory"]) == canonical(actual)
    changed = deepcopy(actual["events"]["leave"])
    changed.pop("authority")
    changed["effects"][0]["value"] = "station"
    mutation = {"table": "events", "id": "leave", "before": actual["events"]["leave"], "after": changed}
    with pytest.raises(OwnedFault) as failure:
        revise_graph(actual, plan(changes=[mutation]), protected=[], budget=budget())
    assert failure.value.code == "unresolved_continuity"
    arrival = deepcopy(actual["events"]["arrive"])
    arrival.pop("authority")
    arrival["preconditions"][0]["value"] = "station"
    repaired = revise_graph(actual, plan(changes=[mutation, {"table": "events", "id": "arrive", "before": actual["events"]["arrive"], "after": arrival}]), protected=[], budget=budget())
    assert repaired["memory"]["assertions"]["leave/location"]["value"] == "station"
    assert repaired["memory"]["assertions"]["arrive/location"]["value"] == "ship"
    assert {"leave", "arrive", "leave/location", "arrive/location"} <= set(repaired["impact"])
    assert repaired["changes"][0]["before"] == actual["events"]["leave"]
    assert repaired["canonicalWrite"] is False


def test_independent_evidence_and_stale_mutations_never_gain_fictional_authority():
    source = memory()
    source["assertions"]["initial-place"].update(status="accepted", authority="independent-canonical-source")
    with pytest.raises(OwnedFault) as failure:
        revise_graph(source, plan(event("leave", 1, "home", "harbor")), protected=[], budget=budget())
    assert failure.value.code == "protected_continuity"
    before = deepcopy(source["entities"]["person"])
    before["name"] = "Someone else"
    with pytest.raises(OwnedFault) as stale:
        revise_graph(source, plan(changes=[{"table": "entities", "id": "person", "before": before, "after": None}]), protected=[], budget=budget())
    assert stale.value.code == "stale_receipt"


def test_temporal_closure_uses_exact_endpoint_relations_and_reports_negative_cycle():
    events = {"a": event("a", 1, "home", "harbor"), "b": event("b", 2, "harbor", "ship")}
    allowed = {"id": "ordered", "left": {"event": "a", "point": "end"}, "right": {"event": "b", "point": "start"}, "upper": -1, "source": "authored-order"}
    assert temporal_closure(events, [allowed], budget())["feasible"]
    with pytest.raises(OwnedFault) as conflict:
        temporal_closure(events, [{**allowed, "upper": -2}], budget())
    assert conflict.value.code == "temporal_conflict"
    assert conflict.value.details["cycle"]


def test_replayed_actions_distinguish_ongoing_from_required_completion():
    begun={**event("leave",1,"home","harbor"),"duration":2}
    gated={**event("arrive",2,"harbor","ship",causes=["leave"]),"completedCauses":["leave"]}
    with pytest.raises(OwnedFault) as ambiguous:
        revise_graph(memory(),plan(begun,gated),protected=[],budget=budget())
    assert ambiguous.value.code == "conflicting_causality"
    assert revise_graph(memory(),plan(begun,{**gated,"time":3}),protected=[],budget=budget())["temporal"]["feasible"]


def test_completion_effect_is_not_visible_to_an_intervening_action():
    begun={**event("leave",1,"home","harbor"),"duration":2}
    begun["effects"][0]["at"]="completion"
    too_soon=event("board",2,"harbor","ship",causes=["leave"])
    with pytest.raises(OwnedFault) as not_arrived:
        revise_graph(memory(),plan(begun,too_soon),protected=[],budget=budget())
    assert not_arrived.value.code == "unresolved_continuity"
    result=revise_graph(memory(),plan(begun,{**too_soon,"time":3}),protected=[],budget=budget())
    assert result["settledEffects"]==[{"event":"leave","time":3,"assertions":["leave/location"]}]
    assert result["memory"]["assertions"]["leave/location"]["start"]==3


def clause(text, claims, *, mentions=(), commitment="asserted"):
    return {"span": {"start": 0, "end": len(text), "text": text}, "commitment": commitment, "speaker": None, "claims": claims, "mentions": list(mentions)}


def test_duplex_checks_actual_commitments_unearned_causality_and_explicit_negation():
    state = revise_graph(memory(), plan(event("leave", 1, "home", "harbor"), event("arrive", 2, "harbor", "ship")), protected=[], budget=budget())["memory"]
    text = "Mira is on the ship."
    fact = {"kind": "state", "entity": "person", "property": "location", "value": "ship", "time": 2, "polarity": "positive", "reference": "arrive/location"}
    assert check_reading(text, {"clauses": [clause(text, [fact])]}, state, budget=budget())["compatible"]
    unsupported = check_reading(text, {"clauses": [clause(text, [{**fact, "polarity": "negative"}])]}, state, budget=budget())
    assert unsupported["counterexamples"][0]["code"] == "unsupported-native-state"
    causal = {"kind": "causal", "cause": "leave", "effect": "arrive", "polarity": "positive"}
    unearned = check_reading(text, {"clauses": [clause(text, [causal])]}, state, budget=budget())
    assert unearned["counterexamples"][0]["code"] == "unearned-native-causal-link"
    assert check_reading(text, {"clauses": [clause(text, [causal], commitment="hypothetical")]}, state, budget=budget())["compatible"]


def test_ambiguous_reference_requires_exact_deliberate_ambiguity_permission():
    text = "She left."
    mention = {"span": {"start": 0, "end": 3, "text": "She"}, "alternatives": ["person", "other"], "selected": "person"}
    reading = {"clauses": [clause(text, [], mentions=[mention])]}
    assert not check_reading(text, reading, memory(), budget=budget())["compatible"]
    permission = {"start": 0, "end": 3, "text": "She", "entities": ["other", "person"]}
    assert check_reading(text, reading, memory(), permitted_ambiguities=[permission], budget=budget())["compatible"]
    assert not check_reading(text, reading, memory(), permitted_ambiguities=[{**permission, "text": "He "}], budget=budget())["compatible"]


def test_semantic_coverage_and_repair_scope_preserve_exact_unaffected_unicode():
    text = "A\u0301da arrived. 雪 stayed."
    first_end = text.index(" 雪")
    incomplete = {"clauses": [{**clause(text[:first_end], []), "span": {"start": 0, "end": first_end, "text": text[:first_end]}}]}
    checked = check_reading(text, incomplete, memory(), budget=budget())
    assert not checked["completeLiteralCoverage"]
    allowed, preserved = repair_scope(text, [{"code": "unsupported-native-state", "span": {"start": 3, "end": first_end, "text": text[3:first_end]}}])
    assert allowed == [{"start": 3, "end": first_end, "source": text[3:first_end]}]
    assert [row["source"] for row in preserved] == [text[:3], text[first_end:]]
    assert rebase_spans([{"start": first_end, "end": len(text), "source": text[first_end:]}],
                        [{"source": [first_end, len(text)], "target": [first_end + 2, len(text) + 2], "kind": "unchanged"}])[0]["start"] == first_end + 2
