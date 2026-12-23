"""Ground deliberate action in an attributed goal and an actual causal route."""
from .construction_native import fold
from .identification_native import all_, filter_, keys
from .narrative_native import any_, both, rational, rows
from .production_native import length
from .resolver_native import array, at, bind, branch, call, compare, concat, const, function, get, map_, record, require, var


def intentional_action_functions(bounds):
    memory,event,intent,goal=var("memory"),var("event"),var("intent"),var("goal")
    actor=get(intent,"/actor")
    time=get(event,"/time")
    reason=var("reason")
    fact=var("fact")
    reason_ref=get(reason,"/assertion",None)
    held=call("narrative.claim-match",fact,reason)
    world_reason=branch(compare("in",reason_ref,keys(get(memory,"/assertions"))),bind([
        ("fact",at(get(memory,"/assertions"),reason_ref)),
        ("world_support",call("narrative.support",reason,get(memory,"/assertions"),time)),
    ],both(call("narrative.same-property",fact,reason),held,call("narrative.active",fact,time),
        compare("in",reason_ref,get(var("world_support"),"/assertions")),
        compare("in",get(fact,"/status"),const(["accepted","observed","inferred"])),
        call("perspective.visible",fact,record(mode=const("limited"),observer=actor,asOf=time),time))),const(False))
    belief_reason=bind([
        ("evidence",call("perspective.belief-check",memory,merge_reason(reason,actor,time))),
    ],both(compare("eq",get(var("evidence"),"/status"),const("supported-attributed-belief")),
        branch(compare("eq",reason_ref,const(None)),const(True),compare("in",reason_ref,get(var("evidence"),"/beliefIds")))))
    ev_id=var("event_id")
    ev_specific=at(var("events"),ev_id)
    descendants={"op":"unique","value":concat(var("acc"),
        filter_(keys(var("events")),"event_id",compare("gt",length(filter_(get(ev_specific,"/causes"),"cause",
            compare("in",var("cause"),var("acc")))),const(0))))}
    actual=at(var("row"),const(1))
    target=get(goal,"/target")
    proposition=both(call("narrative.same-property",actual,target),call("narrative.claim-match",actual,target),
        compare("in",get(actual,"/status"),const(["accepted","observed","inferred"])),
        compare("in",get(actual,"/source",None),var("reachable")),
        compare("ge",rational(get(actual,"/start",0)),rational(time)),
        compare("le",rational(get(actual,"/start",0)),rational(get(goal,"/deadline"))))
    future=fold(keys(var("events")),"event_id",rational(time),bind([
        ("end",rational(get(ev_specific,"/time"),offset=get(ev_specific,"/duration"))),
    ],branch(compare("gt",var("end"),var("acc")),var("end"),var("acc"))))
    return {
        "narrative.goal-store":function(["memory"],bind([
            ("goals",get(memory,"/goals",{})),
            ("bound",require(compare("le",length(keys(var("goals"))),const(bounds["maximum_claims"])),const(True),"bounded-authored-intent-goals")),
        ],require(all_(rows(var("goals")),"row",both(
            compare("in",get(actual,"/actor"),keys(get(memory,"/entities"))),
            compare("in",get(actual,"/target/entity"),keys(get(memory,"/entities"))),
            compare("in",get(actual,"/target/polarity","positive"),const(["positive","negative"])),
            compare("ge",rational(get(actual,"/start")),const(0)),
            compare("gt",rational(get(actual,"/deadline")),rational(get(actual,"/start"))))),
            var("goals"),"actual-actor-goal-clock-and-target"))),
        "narrative.intentional-reason":function(["memory","event","intent","reason"],branch(
            compare("eq",get(reason,"/kind"),const("perceived-world")),world_reason,
            branch(compare("eq",get(reason,"/kind"),const("attributed-belief")),belief_reason,const(False)))),
        "narrative.intentional-action":function(["event","memory","goals"],branch(
            compare("eq",get(event,"/intent",None),const(None)),const(None),bind([
                ("intent",get(event,"/intent")),
                ("goal",at(var("goals"),get(intent,"/goal"))),
                ("actual",require(both(compare("eq",get(goal,"/actor"),actor),compare("in",actor,get(event,"/participants")),
                    compare("le",rational(get(goal,"/start")),rational(time)),compare("lt",rational(time),rational(get(goal,"/deadline"))),
                    compare("gt",length(get(intent,"/reasons")),const(0)),
                    compare("le",length(get(intent,"/reasons")),const(bounds["maximum_claims"])),
                    all_(get(intent,"/reasons"),"reason",call("narrative.intentional-reason",memory,event,intent,reason))),
                    const(True),"intentional-action-requires-actual-active-goal-and-actor-visible-reasons")),
            ],record(actor=actor,goal=get(intent,"/goal"),reasons=get(intent,"/reasons"),chosenAs=const("author-attributed-intent"))))),
        "narrative.intent-outcome":function(["event","intent","memory","goals"],bind([
            ("events",get(memory,"/events")),
            ("goal",at(var("goals"),get(intent,"/goal"))),
            ("reachable",fold(keys(var("events")),"sweep",array(get(event,"/id")),descendants)),
            ("supported",filter_(rows(get(memory,"/assertions")),"row",proposition)),
            ("last",future),
            ("state",branch(compare("gt",length(var("supported")),const(0)),const("actual-causal-fulfillment"),
                branch(compare("lt",var("last"),rational(get(goal,"/deadline"))),const("pending-authored-horizon"),const("not-fulfilled-by-deadline")))),
        ],record(state=var("state"),actor=get(intent,"/actor"),goal=get(intent,"/goal"),
            witnesses=map_(var("supported"),"row",record(assertion=at(var("row"),const(0)),sourceEvent=get(actual,"/source"))),
            assertedOutcomeFollowsFromPurpose=const(False)))),
    }


def merge_reason(reason,actor,time):
    return record(observer=actor,entity=get(reason,"/entity"),property=get(reason,"/property"),
        value=get(reason,"/value"),polarity=get(reason,"/polarity","positive"),time=time)
