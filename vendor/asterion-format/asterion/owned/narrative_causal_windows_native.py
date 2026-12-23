"""Verify resource conditions across the exact story-time span of an event."""
from .construction_native import fold
from .identification_native import filter_
from .narrative_native import any_, both, negate, rational, rows
from .production_native import length
from .resolver_native import array, at, bind, branch, call, compare, concat, const, function, get, map_, merge, record, var


def causal_window_functions():
    requirement=var("requirement")
    fact=var("fact")
    actual=at(var("row"),const(1))
    start=var("start")
    end=var("end")
    fact_start=rational(get(actual,"/start",0))
    until=get(actual,"/end",None)
    window_part=both(call("narrative.same-property",fact,requirement),compare("lt",fact_start,end),
        branch(compare("eq",until,const(None)),const(True),both(compare("gt",rational(until),start),
            compare("gt",rational(until),fact_start))))
    extent=branch(compare("eq",until,const(None)),end,branch(compare("gt",rational(until),end),end,rational(until)))
    pair=var("pair")
    cursor=get(var("acc"),"/continuousUntil")
    advances=both(compare("le",get(pair,"/start"),cursor),compare("gt",get(pair,"/end"),cursor))
    extend=branch(advances,record(continuousUntil=get(pair,"/end"),supports=concat(get(var("acc"),"/supports"),array(get(pair,"/id")))),var("acc"))
    reach=fold(var("intervals"),"sweep",record(continuousUntil=start,supports=const([])),
        branch(compare("ge",cursor,end),var("acc"),fold(var("intervals"),"pair",var("acc"),extend)))
    match=both(compare("eq",get(fact,"/value"),get(requirement,"/value")),
        compare("eq",get(fact,"/polarity","positive"),get(requirement,"/polarity","positive")))
    opposition=any_(both(compare("eq",get(fact,"/value"),get(requirement,"/value")),negate(match)),
        both(compare("eq",get(fact,"/polarity","positive"),const("positive")),
            compare("eq",get(requirement,"/polarity","positive"),const("positive")),
            compare("ne",get(fact,"/value"),get(requirement,"/value"))))
    event=var("event")
    return {
        "narrative.same-property":function(["fact","requirement"],both(
            compare("eq",get(fact,"/entity"),get(requirement,"/entity")),
            compare("eq",get(fact,"/property"),get(requirement,"/property")))),
        "narrative.claim-match":function(["fact","requirement"],match),
        "narrative.claim-opposed":function(["fact","requirement"],opposition),
        "narrative.window":function(["event","requirement","assertions"],bind([
            ("start",rational(get(event,"/time"))),
            ("end",rational(get(event,"/time"),offset=get(event,"/duration"))),
            ("candidates",filter_(rows(var("assertions")),"row",bind([("fact",actual)],window_part))),
            ("threats",filter_(var("candidates"),"row",bind([("fact",actual)],any_(
                compare("eq",get(fact,"/status"),const("conflict")),both(
                    compare("in",get(fact,"/status"),const(["accepted","observed","inferred"])),
                    call("narrative.claim-opposed",fact,requirement)))))),
            ("intervals",map_(filter_(var("candidates"),"row",bind([("fact",actual)],both(
                compare("in",get(fact,"/status"),const(["accepted","observed","inferred"])),
                call("narrative.claim-match",fact,requirement)))),"row",record(id=at(var("row"),const(0)),start=fact_start,end=extent))),
            ("coverage",reach),
        ],record(
            valid=both(compare("ge",get(var("coverage"),"/continuousUntil"),end),compare("eq",length(var("threats")),const(0))),
            event=get(event,"/id"),requirement=requirement,
            window=record(start=start,end=end,endpoint=const("exclusive-end")),
            continuousUntil=get(var("coverage"),"/continuousUntil"),assertions=get(var("coverage"),"/supports"),
            threats=map_(var("threats"),"row",record(id=at(var("row"),const(0)),event=get(actual,"/source",None)))))),
        "narrative.window-witnesses":function(["trace","events","assertions"],map_(var("trace"),"step",bind([
            ("event",at(var("events"),get(var("step"),"/event"))),
            ("required",filter_(get(event,"/preconditions"),"requirement",both(compare("eq",
                get(requirement,"/holds","at-start"),const("through-end")),compare("gt",rational(get(event,"/duration")),const(0))))),
            ("windows",map_(var("required"),"requirement",call("narrative.window",event,requirement,var("assertions")))),
        ],merge(var("step"),record(supports=concat(get(var("step"),"/supports"),var("windows")),windows=var("windows")))))),
    }
