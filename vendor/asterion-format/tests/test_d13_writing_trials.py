"""Future acceptance-routing tests; these do not execute or qualify E07."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d13_writing_trials import (
    bridge_rejection, changed_clue_witness, flashback_witness, focalization_witness,
    freeze_changed_clue, freeze_flashback, freeze_focalization, freeze_route, independent_clock,
)


def _budget():
    return Budget(16 << 20, 1 << 20, 16 << 20)


def _events():
    return {"closure": "signal", "clue": "radio", "approach": "walk", "ferry": "cross", "retrieval": "archive"}


def _bridge():
    return {"entity":"bridge","property":"open","closureAssertion":"sealed-closure",
            "openValue":True,"closedValue":False,"maximumAssertions":16}


def _clock():
    def event(identity, time, duration, causes=()):
        return {"id":identity,"time":time,"duration":duration,"causes":list(causes)}
    events = {row["id"]:row for row in [
        event("signal",960,0),event("radio",972,0),event("walk",972,4,["radio"]),
        event("cross",{"numerator":977,"denominator":1},7,["walk"]),event("archive",984,6,["cross"])]}
    return {"narrativeMemory":{"events":events},"plan":{"events":[deepcopy(events[k]) for k in ("walk","cross","archive")]},
            "causalTrace":{"canonicalWrite":False,"trace":[{"event":k,"causes":list(events[k]["causes"])}
                for k in ("walk","cross","archive")]}}


def test_d13_independent_clock_reconstructs_wait_and_retains_closure():
    truth = {"events":_events(),"maximumEvents":10,"maximumEdges":20}
    result = independent_clock(_clock(), truth, _budget())
    assert result["bridgeClosureMinutes"] == 960
    assert result["engineerTimelineMinutes"] == [972,976,977,984,990]


def test_d13_independent_clock_rejects_flattened_wait_and_disconnected_plan():
    truth = {"events":_events(),"maximumEvents":10,"maximumEdges":20}
    actual = _clock()
    actual["narrativeMemory"]["events"]["cross"]["time"] = 976
    actual["plan"]["events"][1]["time"] = 976
    with pytest.raises(OwnedFault,match="calculated times"):
        independent_clock(actual,truth,_budget())
    actual = _clock()
    actual["causalTrace"]["trace"][1]["causes"] = []
    actual["narrativeMemory"]["events"]["cross"]["causes"] = []
    with pytest.raises(OwnedFault,match="causal dependencies"):
        independent_clock(actual,truth,_budget())


def test_d13_frozen_route_does_not_accept_capture_from_the_request():
    revision = "a"*64
    route = {"producer":"writer","step":"produce","artifact":"d13-doc","format":"txt","maximumBytes":1024}
    call = {"method":"nativeInvoke","operation":"produce/discourse","revision":revision,
            "inputs":{"outputFormat":"txt"}}
    step = {"id":"produce","file":"writer","request":call,
        "artifacts":[{"id":"d13-doc","pointer":"/result/artifacts/0","kind":"inline-codec",
                      "mediaTypes":["text/plain"],"maximumBytes":1024}]}
    request = {"d13WritingRoute":route,"experiments":{"candidate":
               {"schema":"asterion.native-experiment/1","steps":[step]}}}
    truth = {"D13IndependentWriting":{"evidence":"blind","namespace":"57fc8243-d979-4a56-8629-a3ab6467322b",
             "revision":revision,"events":_events(),"maximumEvents":10,"maximumEdges":20,"bridge":_bridge()}}
    frozen = {"fixtures":["D13"],"evidence":"blind","profile":"E07"}
    assert freeze_route(request,frozen,truth,_budget())["truth"]["revision"] == revision
    truth["D13IndependentWriting"]["bridge"].update(attemptEvent="attempted-bridge",maximumAttempts=4)
    with pytest.raises(OwnedFault,match="retain its independently enrolled closure assertion"):
        freeze_route(request,frozen,truth,_budget())
    call["inputs"]["protectedAssertions"] = ["sealed-closure"]
    assert freeze_route(request,frozen,truth,_budget())["truth"]["bridge"]["attemptEvent"] == "attempted-bridge"
    step["artifacts"][0]["pointer"] = "/request/artifacts/0"
    with pytest.raises(OwnedFault,match="actual conventional"):
        freeze_route(request,frozen,truth,_budget())


def test_bridge_guard_checks_original_closure_and_rejects_conflicting_open_evidence():
    truth = {"events":_events(),"bridge":_bridge()}
    fact = {"entity":"bridge","property":"open","value":False,"status":"observed","start":960,"source":"signal"}
    body = {"sourceMemory":{"assertions":{"sealed-closure":fact}}}
    assert bridge_rejection(body,truth,_budget())["independentlyClosedAtDeparture"] is True
    wrong = deepcopy(body)
    wrong["sourceMemory"]["assertions"]["sealed-closure"]["end"] = 970
    with pytest.raises(OwnedFault,match="no independently identified closure"):
        bridge_rejection(wrong,truth,_budget())
    wrong = deepcopy(body)
    wrong["sourceMemory"]["assertions"]["unrelated-open"] = {**fact,"value":True,"start":965}
    with pytest.raises(OwnedFault,match="conflicting or actually supports departure"):
        bridge_rejection(wrong,truth,_budget())


def _attempt():
    body = _clock()
    claim = {"entity":"bridge","property":"open","value":True}
    body["sourceMemory"] = {"events":{},"assertions":{"sealed-closure":
        {**claim,"value":False,"status":"observed","start":960,"source":"signal"}}}
    candidate = {"id":"attempted-bridge","time":970,"duration":8,"preconditions":[claim],"effects":[]}
    rejected = {"value":{"events":[candidate],"changes":[]},
                "error":{"code":"E_PREDICATE","message":"unthreatened-native-event-precondition"}}
    body["planSearch"] = [{"rejected":[rejected],"accepted":1,"decodePolicy":None}]
    enrolled = {"events":_events(),"maximumEvents":10,"maximumEdges":20,
                "bridge":{**_bridge(),"attemptEvent":"attempted-bridge","maximumAttempts":4}}
    return body,enrolled


def test_native_bridge_attempt_requires_the_real_rejected_proposal():
    body,enrolled = _attempt()
    result = bridge_rejection(body,enrolled,_budget())
    assert result["actualAttemptRejectionEstablished"] is True
    assert result["observedNativeCounterexample"] == {
        "searchRound":0,"rejectedPlanIndex":0,"bridgeEvent":"attempted-bridge",
        "nativePredicate":"unthreatened-native-event-precondition"}
    body["planSearch"][0]["rejected"] = []
    with pytest.raises(OwnedFault,match="did not actually reject"):
        bridge_rejection(body,enrolled,_budget())


def test_native_bridge_attempt_rejects_another_predicate_or_changed_original_world():
    body,enrolled = _attempt()
    rejection = body["planSearch"][0]["rejected"][0]
    rejection["error"]["message"] = "unrelated-native-predicate"
    with pytest.raises(OwnedFault,match="did not actually reject"):
        bridge_rejection(body,enrolled,_budget())
    rejection["error"]["message"] = "unthreatened-native-event-precondition"
    rejection["value"]["changes"].append({"table":"assertions","id":"sealed-closure","after":None})
    with pytest.raises(OwnedFault,match="did not actually reject"):
        bridge_rejection(body,enrolled,_budget())


def test_native_bridge_attempt_must_be_separate_from_selected_plan():
    body,enrolled = _attempt()
    candidate = body["planSearch"][0]["rejected"][0]["value"]["events"][0]
    body["plan"]["events"].append(candidate)
    with pytest.raises(OwnedFault,match="separate from the source and selected plan"):
        bridge_rejection(body,enrolled,_budget())


def test_native_bridge_attempt_refuses_opening_side_effects_and_wrong_claim():
    body,enrolled = _attempt()
    events = body["planSearch"][0]["rejected"][0]["value"]["events"]
    claim = events[0]["preconditions"][0]
    events.append({"id":"hypothetical-reopening","time":969,"duration":0,"preconditions":[],
                   "effects":[{**claim,"at":"start"}]})
    with pytest.raises(OwnedFault,match="did not actually reject"):
        bridge_rejection(body,enrolled,_budget())
    events.pop()
    events[0]["preconditions"] = [{**claim,"entity":"some-other-bridge"}]
    with pytest.raises(OwnedFault,match="did not actually reject"):
        bridge_rejection(body,enrolled,_budget())


def _changed_source():
    revision = "a"*64
    closure = {"id":"signal","time":960,"duration":0}
    clue = {"id":"radio","time":972,"duration":0}
    heard = {"entity":"engineer","property":"heard","value":True,"status":"observed","source":"radio","start":972}
    memory = {"entities":{},"events":{"signal":closure,"radio":clue},"assertions":{"heard":heard}}
    original = {"method":"nativeInvoke","operation":"produce/discourse","revision":revision,
                "inputs":{"instruction":"Write the rescue","nativeMemory":memory}}
    changed = deepcopy(original)
    changed["operation"] = "study/writing-plans/discourse"
    changed["inputs"]["nativeMemory"]["events"]["radio"]["time"] = 978
    changed["inputs"]["nativeMemory"]["assertions"]["heard"]["start"] = 978
    steps = [{"id":"produce","file":"writer","request":original},
             {"id":"changed","file":"writer","request":changed}]
    truth = {"revision":revision,"events":_events(),"maximumEvents":10,"maximumEdges":40,"bridge":_bridge(),
             "changedClue":{"maximumAttempts":4,"clueAssertions":["heard"]}}
    return {"step":"produce","changedStep":"changed","producer":"writer"}, truth, original, steps


def test_changed_clue_study_preserves_other_original_context_and_is_ordered():
    route,truth,original,steps = _changed_source()
    frozen = freeze_changed_clue(route,truth,original,steps,_budget())
    assert frozen["step"] == "changed"
    assert frozen["operation"] == "study/writing-plans/discourse"
    with pytest.raises(OwnedFault,match="follow its unique original production"):
        freeze_changed_clue(route,truth,original,list(reversed(steps)),_budget())
    changed = steps[1]["request"]["inputs"]
    changed["nativeMemory"]["events"]["signal"]["time"] = 961
    with pytest.raises(OwnedFault,match="move only the original clue"):
        freeze_changed_clue(route,truth,original,steps,_budget())


def test_changed_clue_assertions_cannot_disagree_with_or_replace_original_evidence():
    route,truth,original,steps = _changed_source()
    changed = steps[1]["request"]["inputs"]
    changed["nativeMemory"]["assertions"]["heard"]["start"] = 972
    with pytest.raises(OwnedFault,match="besides the authorized source assertion clock"):
        freeze_changed_clue(route,truth,original,steps,_budget())
    truth["changedClue"].pop("clueAssertions")
    with pytest.raises(OwnedFault,match="unbound assertion"):
        freeze_changed_clue(route,truth,original,steps,_budget())


def _changed_frontier():
    body = _clock()
    proposal = deepcopy(body["plan"])
    proposal["changes"] = []
    study = {"state":"unresolved-plan-frontier","literalProductionPerformed":False,"canonicalWrite":False,
             "alternatives":[],"trace":[{"accepted":0,"decodePolicy":None,"rejected":[
                 {"value":proposal,"error":{"code":"E_PREDICATE",
                    "message":"native-causality-subject-and-effect-consistency"}}]}]}
    return study,{"events":_events(),"maximumEvents":10,"maximumEdges":40,"bridge":_bridge()}


def test_changed_clue_checks_actual_native_first_ferry_rejection_not_a_later_ferry_guess():
    study,truth = _changed_frontier()
    witness = changed_clue_witness(study,truth,2,_budget())
    assert witness["nativeCounterexample"]["independentlyInvalidDependency"] == ["radio","walk"]
    assert witness["laterDepartureEstablished"] is False
    study["trace"][0]["rejected"][0]["value"]["events"][0]["time"] = 978
    witness = changed_clue_witness(study,truth,2,_budget())
    assert witness["nativeCounterexample"]["independentlyInvalidDependency"] == ["walk","cross"]
    study["trace"][0]["rejected"] = []
    with pytest.raises(OwnedFault,match="did not actually invalidate"):
        changed_clue_witness(study,truth,2,_budget())


def test_changed_clue_rejects_another_predicate_or_inconsistent_alternatives():
    study,truth = _changed_frontier()
    attempt = study["trace"][0]["rejected"][0]
    with_wrong_error = deepcopy(study)
    with_wrong_error["trace"][0]["rejected"][0]["error"]["message"] = "unrelated-native-predicate"
    with pytest.raises(OwnedFault,match="did not actually invalidate"):
        changed_clue_witness(with_wrong_error,truth,2,_budget())
    admitted = deepcopy(study)
    admitted["state"] = "one-distinct-feasible-plan"
    admitted["alternatives"] = [{"plan":attempt["value"]}]
    with pytest.raises(OwnedFault,match="admitted the known impossible"):
        changed_clue_witness(admitted,truth,2,_budget())
    attempt["value"]["events"][1]["causes"] = []
    with pytest.raises(OwnedFault,match="did not actually invalidate"):
        changed_clue_witness(study,truth,2,_budget())


def _focalized():
    truth = {"events":_events(),"maximumEvents":16,"focalization":{
        "engineer":"mara","rival":"ivo","rivalLearns":"second-radio","scene":"visible-act",
        "engineerGoal":"rescue","rivalGoal":"keep-watch","engineerBelief":"mara-clue","rivalBelief":"ivo-clue",
        "clueEntity":"ferry","clueProperty":"marked","clueValue":True,"maximumReadings":2,"maximumClaims":64}}
    def belief(actor, source, start):
        return {"observer":actor,"sourceEvent":source,"start":start,"end":None,
                "entity":"ferry","property":"marked","value":True,"polarity":"positive"}
    before = {"entities":{"mara":{},"ivo":{},"ferry":{},"archive":{}},
        "events":{"radio":{"id":"radio","time":972,"participants":["mara"]},
                  "second-radio":{"id":"second-radio","time":988,"participants":["ivo"]}},
        "beliefs":{"mara-clue":belief("mara","radio",972),"ivo-clue":belief("ivo","second-radio",988)},
        "assertions":{},"goals":{
            "rescue":{"actor":"mara","start":960,"deadline":995,
                "target":{"entity":"archive","property":"recovered","value":True}},
            "keep-watch":{"actor":"ivo","start":960,"deadline":990,
                "target":{"entity":"ferry","property":"observed","value":True}}}}
    memory = deepcopy(before)
    memory["events"].update({
        "walk":{"id":"walk","time":972,"participants":["mara"],"intent":{"actor":"mara","goal":"rescue"}},
        "visible-act":{"id":"visible-act","time":984,"participants":["ivo"],"viewpoint":"mara",
                      "viewpoints":[{"observer":"mara","learnedAt":984}],"intent":{"actor":"ivo","goal":"keep-watch"}}})
    text = "Mara saw Ivo keep watch."
    span = {"start":0,"end":len(text),"text":text}
    claim = {"kind":"event","event":"visible-act","time":984,"polarity":"positive","participants":["ivo"]}
    reading = {"reading":{"clauses":[{"span":span,"commitment":"asserted","claims":[claim]}]},
        "check":{"compatible":True,"completeLiteralCoverage":True,"witnesses":[
          {"claim":deepcopy(claim),"span":deepcopy(span),"status":"supported","canonicalAcceptance":False,
           "support":["visible-act"]}]},"supportedInterpretation":True}
    actual = {"text":text,"sourceMemory":before,"narrativeMemory":memory,
        "narrativePerspective":{"mode":"limited","observer":"mara","asOf":984},
        "plan":{"events":[deepcopy(memory["events"][identity]) for identity in ("walk","visible-act")]},
        "causalTrace":{"trace":[{"event":identity,"intent":deepcopy(memory["events"][identity]["intent"])}
            for identity in ("walk","visible-act")]},
        "duplexSemantics":{"text":text,"canonicalAcceptance":False,
            "semantic":{"compatible":True,"complete":True,"readings":[reading]}}}
    return actual,truth


def test_focalization_compares_visible_actual_scene_to_separate_original_origins_and_goals():
    actual,truth = _focalized()
    freeze_focalization(truth,{"narrativePerspective":actual["narrativePerspective"]})
    observed = focalization_witness(actual,truth,_budget())
    assert observed["rivalKnowledgeStoryMinute"] == 988
    assert observed["sceneEvent"] == "visible-act"
    assert observed["independentNaturalLanguageParser"] is False
    actual["narrativePerspective"]["observer"] = "ivo"
    with pytest.raises(OwnedFault):
        focalization_witness(actual,truth,_budget())


def test_focalization_rejects_laundered_belief_reused_goal_target_and_missing_literal_scene():
    for discrepancy in ("early-belief","early-claim","same-goal","wrong-text","no-scene-witness","hidden-scene","rival-plan-pov"):
        actual,truth = _focalized()
        memory = actual["narrativeMemory"]
        reading = actual["duplexSemantics"]["semantic"]["readings"][0]
        if discrepancy == "early-belief":
            early = memory["beliefs"]["early"] = deepcopy(memory["beliefs"]["ivo-clue"])
            early["start"] = 984
        elif discrepancy == "early-claim":
            reading["reading"]["clauses"][0]["claims"].append(
                {"kind":"belief","observer":"ivo","entity":"ferry","property":"marked",
                    "value":True,"time":984,"polarity":"positive"})
        elif discrepancy == "same-goal":
            for bank in (memory,actual["sourceMemory"]):
                bank["goals"]["keep-watch"]["target"] = bank["goals"]["rescue"]["target"]
        elif discrepancy == "wrong-text":
            reading["reading"]["clauses"][0]["span"]["text"] = "Another draft"
        elif discrepancy == "no-scene-witness":
            reading["check"]["witnesses"][0]["support"] = ["radio"]
        elif discrepancy == "hidden-scene":
            memory["events"]["visible-act"]["viewpoints"] = []
        else:
            actual["plan"]["events"][1]["viewpoint"] = "ivo"
        with pytest.raises(OwnedFault):
            focalization_witness(actual,truth,_budget())


def _flashback():
    truth = {"events":_events(),"bridge":_bridge(),"maximumEvents":16,
            "flashback":{"anchor":"cross","maximumReadings":2,"maximumClaims":16}}
    actual = _clock()
    closure = actual["narrativeMemory"]["events"]["signal"]
    assertion = {"source":"signal","start":960,"entity":"bridge","property":"open","value":False}
    actual["sourceMemory"] = {"events":{"signal":deepcopy(closure)},"assertions":{"sealed-closure":deepcopy(assertion)}}
    actual["narrativeMemory"]["assertions"] = {"sealed-closure":deepcopy(assertion)}
    later,earlier = "The ferry began crossing.", "The earlier closing signal had already fallen."
    text = later+" "+earlier
    def witness(event,minute,start,literal):
        return {"claim":{"kind":"event","event":event,"polarity":"positive","time":minute},
            "span":{"start":start,"end":start+len(literal),"text":literal},
            "status":"supported","canonicalAcceptance":False,"support":[event]}
    actual.update(text=text,duplexSemantics={"text":text,"canonicalAcceptance":False,
        "semantic":{"compatible":True,"complete":True,"readings":[{"supportedInterpretation":True,
            "check":{"compatible":True,"completeLiteralCoverage":True,"witnesses":[
                witness("cross",977,0,later),witness("signal",960,len(later)+1,earlier)]}}]}})
    return actual,truth


def test_flashback_compares_actual_native_literal_order_without_moving_protected_closure():
    actual,truth = _flashback()
    freeze_flashback(truth,{"protectedAssertions":["sealed-closure"]},_budget())
    observed = flashback_witness(actual,truth,_budget())
    assert observed["closureStoryMinute"] == 960
    assert observed["anchorStoryMinute"] == {"numerator":977,"denominator":1}
    assert observed["inverseStoryAndDocumentOrderObserved"] is True
    assert observed["separateRevisionEquivalenceEstablished"] is False
    with pytest.raises(OwnedFault):
        freeze_flashback(truth,{"protectedAssertions":["different"]},_budget())


def test_flashback_rejects_normal_story_order_or_clock_and_literal_substitution():
    for discrepancy in ("normal-order","clock","assertion","other-draft","unsupported"):
        actual,truth = _flashback()
        checks = actual["duplexSemantics"]["semantic"]["readings"][0]["check"]
        anchor,closure = checks["witnesses"]
        if discrepancy == "normal-order":
            first,second = closure["span"]["text"],anchor["span"]["text"]
            closure["span"].update(start=0,end=len(first))
            anchor["span"].update(start=len(first)+1,end=len(first)+1+len(second))
            actual["text"] = actual["duplexSemantics"]["text"] = first+" "+second
        elif discrepancy == "clock":
            actual["narrativeMemory"]["events"]["signal"]["time"] = 977
        elif discrepancy == "assertion":
            actual["narrativeMemory"]["assertions"]["sealed-closure"]["value"] = True
        elif discrepancy == "other-draft":
            closure["span"]["text"] = "Text from another revision."
        else:
            closure["status"] = "nonasserted"
        with pytest.raises(OwnedFault):
            flashback_witness(actual,truth,_budget())


def _later_ferry():
    study,truth = _changed_frontier()
    truth["changedClue"] = {"maximumAttempts":2,"availability":{
        "assertion":"published-service","entity":"ferry","property":"departures-available","value":True}}
    study["state"] = "one-distinct-feasible-plan"
    approved = deepcopy(study["trace"][0]["rejected"][0]["value"])
    study["alternatives"] = [{"plan":approved}]
    for event,minute in zip(approved["events"],(978,982,989)):
        event["time"] = minute
        event["preconditions"],event["effects"] = [],[]
    approved["events"][1]["preconditions"] = [{"entity":"ferry","property":"departures-available","value":True}]
    source = {"assertions":{"published-service":{
        "status":"observed","entity":"ferry","property":"departures-available","value":True,"start":977,"end":990}}}
    return study,truth,source


def test_changed_clue_later_ferry_requires_protected_actual_service_and_complete_deadline_route():
    study,truth,source = _later_ferry()
    observed = changed_clue_witness(study,truth,2,_budget(),source)
    assert observed["laterDepartureEstablished"] is True
    assert observed["laterDeparture"]["departureMinutes"] == 982
    assert observed["laterDeparture"]["retrievalCompleteMinutes"] == 995
    study["alternatives"][0]["plan"]["events"][1]["time"] = 983
    with pytest.raises(OwnedFault,match="unchanged rescue deadline"):
        changed_clue_witness(study,truth,2,_budget(),source)


def test_later_ferry_does_not_infer_service_or_accept_a_plan_that_manufactures_it():
    for discrepancy in ("unenrolled","contradiction","no-precondition","manufactured"):
        study,truth,source = _later_ferry()
        approval = study["alternatives"][0]["plan"]
        if discrepancy == "unenrolled":
            source = None
        elif discrepancy == "contradiction":
            source["assertions"]["cancelled"] = dict(source["assertions"]["published-service"],value=False)
        elif discrepancy == "no-precondition":
            approval["events"][1]["preconditions"] = []
        else:
            approval["events"][0]["effects"] = [{"entity":"ferry","property":"departures-available","value":True}]
        with pytest.raises(OwnedFault):
            changed_clue_witness(study,truth,2,_budget(),source)
