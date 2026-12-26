"""Distinguish actual E07 plan choices without treating renamed IDs as novelty."""
from .construction_native import fold
from .identification_native import filter_, keys, object_
from .narrative_native import rational, without
from .production_native import length
from .resolver_native import array, at, bind, branch, call, compare, concat, const, function, get, map_, merge, record, require, var


def writing_variation_functions():
    plan,memory,entities=var("plan"),var("memory"),var("entities")
    event=var("event")
    fact=var("fact")
    value=var("value")
    resolved=at(entities,var("id"))
    known=compare("in",var("id"),keys(entities))
    entity_role=branch(known,record(name=get(resolved,"/name",None),role=get(resolved,"/role",None),
        anchored=branch(compare("in",var("id"),keys(get(memory,"/entities"))),var("id"),const(None))),
        record(unresolved=var("id")))
    claim=record(entity=call("writing.plan-entity",get(fact,"/entity"),entities,memory),property=get(fact,"/property"),
        value=get(fact,"/value"),polarity=get(fact,"/polarity","positive"),holds=get(fact,"/holds","at-start"))
    event_key=record(time=rational(get(event,"/time")),duration=rational(get(event,"/duration")),
        viewpoint=call("writing.plan-entity",get(event,"/viewpoint"),entities,memory),
        participants={"op":"sort","value":map_(get(event,"/participants"),"id",call("writing.plan-entity",var("id"),entities,memory))},
        conditions={"op":"sort","value":map_(get(event,"/preconditions"),"fact",call("writing.plan-claim",fact,entities,memory))},
        effects={"op":"sort","value":map_(get(event,"/effects"),"fact",call("writing.plan-claim",fact,entities,memory))},
        intentGoal=get(event,"/intent/goal",None),intentActor=branch(compare("eq",get(event,"/intent",None),const(None)),const(None),
            call("writing.plan-entity",get(event,"/intent/actor"),entities,memory)))
    signature=bind([
        ("entities",merge(get(memory,"/entities"),object_(get(plan,"/entities"),"value",get(value,"/id"),value))),
        ("fingerprints",object_(get(plan,"/events"),"event",get(event,"/id"),call("writing.plan-event",event,entities,memory))),
    ],record(
        events={"op":"sort","value":map_(get(plan,"/events"),"event",record(
            semantics=at(var("fingerprints"),get(event,"/id")),
            causes={"op":"sort","value":map_(get(event,"/causes"),"id",branch(compare("in",var("id"),keys(var("fingerprints"))),
                at(var("fingerprints"),var("id")),record(anchoredEvent=var("id"))))},
            completedCauses={"op":"sort","value":map_(get(event,"/completedCauses",[]),"id",branch(compare("in",var("id"),keys(var("fingerprints"))),
                at(var("fingerprints"),var("id")),record(anchoredEvent=var("id"))))}))},
        authoredChanges=get(plan,"/changes",[]),orderedDiscourse=get(plan,"/structure",[])))
    candidate=var("candidate")
    return {
        "writing.plan-entity":function(["id","entities","memory"],entity_role),
        "writing.plan-claim":function(["fact","entities","memory"],claim),
        "writing.plan-event":function(["event","entities","memory"],event_key),
        "writing.plan-signature":function(["plan","memory"],signature),
        "writing.plan-option":function(["candidate","memory","captured"],bind([
            ("signature",call("writing.plan-signature",get(candidate,"/value"),memory)),
            ("scope",{"op":"digest","domain":"owned-writing-plan-choice-scope/1","value":record(memory=memory,captured=var("captured"))}),
        ],record(
            choice={"op":"digest","domain":"owned-writing-plan-choice/1","value":record(scope=var("scope"),actual=get(candidate,"/value"))},
            semanticSignature={"op":"digest","domain":"owned-writing-variation-semantics/1","value":var("signature")},
            sourceScope=var("scope"),semanticShape=var("signature"),plan=get(candidate,"/value"),candidate=candidate))),
        "writing.plan-options":function(["candidates","memory","captured"],map_(var("candidates"),"candidate",
            call("writing.plan-option",candidate,memory,var("captured")))),
        "writing.distinct-plan-options":function(["options"],fold(var("options"),"option",const([]),branch(
            compare("in",get(var("option"),"/semanticSignature"),map_(var("acc"),"saved",get(var("saved"),"/semanticSignature"))),
            var("acc"),concat(var("acc"),array(without(var("option"),const(["candidate"]))))))),
        "writing.select-plan":function(["options","choice"],bind([
            ("matches",filter_(var("options"),"option",compare("eq",get(var("option"),"/choice"),var("choice")))),
            ("valid",require(compare("gt",length(var("matches")),const(0)),const(True),
                "chosen-Writing-variation-is-stale-or-not-an-actual-feasible-plan")),
            ("ordered",{"op":"sort","value":var("matches"),"key":get(var("item"),"/candidate/tokens")}),
        ],get(at(var("ordered"),const(0)),"/candidate"))),
    }
