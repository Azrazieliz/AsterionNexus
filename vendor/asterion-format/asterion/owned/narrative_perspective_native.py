"""Exact story-world observation clocks and separate attributed beliefs.

Perspective is bound by the authored scene, not by a decoder's choice of
speaker. These are literary access rules, not host authorization controls.
"""
from .construction_native import kind_is
from .identification_native import all_, filter_, keys
from .narrative_native import any_, both, negate, rational, rows
from .production_native import length
from .resolver_native import at, bind, branch, call, compare, const, function, get, map_, record, require, var


def perspective_functions(bounds):
    memory,scope=var("memory"),var("scope")
    observer=get(scope,"/observer",None)
    viewers=var("viewers")
    sight=var("viewer")
    from_time=get(sight,"/learnedAt")
    until=get(sight,"/until",None)
    current_time=var("time")
    exact_time=rational(current_time)
    in_lifetime=both(compare("ge",exact_time,rational(from_time)),
        branch(compare("eq",until,const(None)),const(True),compare("lt",exact_time,rational(until))))
    same_viewer=branch(kind_is(sight,"string"),compare("eq",sight,var("observer")),
        both(compare("eq",get(sight,"/observer"),var("observer")),in_lifetime))
    absent=compare("eq",viewers,const(None))
    scope_at=branch(compare("eq",get(scope,"/asOf",None),const(None)),current_time,get(scope,"/asOf"))
    assertion=var("assertion")
    claim=var("claim")
    value=at(var("row"),const(1))
    beliefs=get(memory,"/beliefs",{})
    belief_time=get(claim,"/time")
    se=get(value,"/sourceEvent")
    valid_belief=both(compare("in",get(value,"/observer"),keys(get(memory,"/entities"))),
        compare("in",get(value,"/entity"),keys(get(memory,"/entities"))),
        compare("in",get(value,"/polarity","positive"),const(["positive","negative"])),
        compare("in",se,keys(get(memory,"/events"))),
        compare("ge",rational(get(value,"/start")),const(0)),
        branch(compare("eq",get(value,"/end",None),const(None)),const(True),
            compare("gt",rational(get(value,"/end")),rational(get(value,"/start")))))
    ev=at(get(memory,"/events"),se)
    event_viewers=get(ev,"/viewpoints",None)
    by_own_witness=any_(
        compare("in",get(value,"/observer"),get(ev,"/participants",[])),
        compare("gt",length(filter_(branch(compare("eq",event_viewers,const(None)),const([]),event_viewers),"viewer",branch(kind_is(sight,"string"),
            compare("eq",sight,get(value,"/observer")),both(compare("eq",get(sight,"/observer"),get(value,"/observer")),
                compare("le",rational(get(sight,"/learnedAt")),rational(get(value,"/start"))),
                branch(compare("eq",get(sight,"/until",None),const(None)),const(True),
                    compare("gt",rational(get(sight,"/until")),rational(get(value,"/start")))))))),const(0)))
    supported_origin=both(compare("le",rational(get(ev,"/time")),rational(get(value,"/start"))),by_own_witness)
    matching=both(
        compare("eq",get(value,"/observer"),get(claim,"/observer")),
        compare("eq",get(value,"/entity"),get(claim,"/entity")),
        compare("eq",get(value,"/property"),get(claim,"/property")),
        call("narrative.active",value,belief_time))
    agreeing=both(compare("eq",get(value,"/value"),get(claim,"/value")),
        compare("eq",get(value,"/polarity","positive"),get(claim,"/polarity")))
    scope_defined=compare("ne",scope,const(None))
    return {
        "perspective.scope":function(["memory","scope"],branch(negate(scope_defined),scope,require(both(
            compare("in",get(scope,"/mode"),const(["limited","omniscient"])),
            branch(compare("eq",get(scope,"/mode"),const("limited")),
                compare("in",observer,keys(get(memory,"/entities"))),compare("eq",observer,const(None))),
            branch(compare("eq",get(scope,"/asOf",None),const(None)),const(True),compare("ge",rational(get(scope,"/asOf")),const(0)))),
            scope,"exact-authored-narrator-and-story-clock"))),
        "perspective.viewers":function(["viewers","observer","time"],branch(absent,const(True),
            compare("gt",length(filter_(viewers,"viewer",same_viewer)),const(0)))),
        "perspective.visible":function(["assertion","scope","time"],bind([
            ("viewers",get(assertion,"/viewpoints",None)),
        ],branch(compare("eq",get(scope,"/mode",None),const("omniscient")),const(True),
            both(compare("le",exact_time,rational(scope_at)),call("perspective.viewers",viewers,observer,scope_at))))),
        "perspective.belief-sources":function(["memory"],require(both(
            compare("le",length(keys(beliefs)),const(bounds["maximum_claims"])),
            all_(rows(beliefs),"row",branch(valid_belief,supported_origin,const(False)))),
            const(True),"immutable-observed-source-for-each-attributed-belief")),
        "perspective.belief-check":function(["memory","claim"],bind([
            ("bounds",require(compare("le",length(keys(beliefs)),const(bounds["maximum_claims"])),
                const(True),"bounded-separate-story-belief-store")),
            ("matches",filter_(rows(beliefs),"row",matching)),
            ("supported",filter_(var("matches"),"row",branch(valid_belief,supported_origin,const(False)))),
            ("support",filter_(var("supported"),"row",agreeing)),
            ("conflicts",filter_(var("supported"),"row",negate(agreeing))),
        ],record(
            status=branch(both(compare("gt",length(var("support")),const(0)),compare("eq",length(var("conflicts")),const(0))),
                const("supported-attributed-belief"),const("unresolved-attributed-belief")),
            beliefIds=map_(var("support"),"row",at(var("row"),const(0))),
            support=const([]),worldFactEstablished=const(False),observer=get(claim,"/observer")))),
        "perspective.can-report-belief":function(["scope","claim"],branch(negate(scope_defined),const(False),
            any_(compare("eq",get(scope,"/mode"),const("omniscient")),
                both(compare("eq",observer,get(claim,"/observer")),
                    compare("le",rational(get(claim,"/time")),rational(scope_at_claim(scope,claim))))))),
    }


def scope_at_claim(scope,claim):
    return branch(compare("eq",get(scope,"/asOf",None),const(None)),get(claim,"/time"),get(scope,"/asOf"))
