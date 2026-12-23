"""E05 joint register and suspension decisions over its own decoded choices.

Only score-native event ordinals are referenced. A compatible Artist stays
immutable: solve without reading its proposed support pitches, then require that
the optimum agrees with the protected performance. Independently originated
Sound writes the optimum into its editable events before source conditioning.
"""
from __future__ import annotations

import math


def harmony_schema(maximum_events, label):
    from .resolver import object_schema
    def count(low=0,high=None):
        return {"type":"integer","minimum":low,"maxDigits":10,**({"maximum":high} if high is not None else {})}
    def rows(item):
        return {"type":"array","items":item,"minItems":1,"maxItems":maximum_events}
    pitch = {"type":"integer","maxDigits":8}
    ordinal = count(0,maximum_events-1)
    choice = object_schema({"low":pitch,"upper":pitch,"penalty":count()})
    frame = object_schema({"lowIndex":ordinal,"upperIndex":ordinal,"leadIndex":ordinal,
        "chordClasses":rows(count()),"suspended":{"type":"boolean"},"choices":rows(choice)})
    register = object_schema({"minimum":pitch,"maximum":pitch,"initial":pitch})
    return object_schema({"lead":label,"low":label,"upper":label,"bassRange":register,"upperRange":register,
        "minimumGap":count(1),"maximumLeap":count(1),"resolutionStep":count(1),
        "referencePitch":pitch,"referenceFrequencyHz":{"type":"number","exclusiveMinimum":0,"maxDigits":20},
        "semitonesPerOctave":count(1),"frames":rows(frame)})


def harmony_functions():
    from ..knowledge_providers import (C,V,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,
                                       Concat,Both,Either,Require,Obj)
    functions = {}
    def define(key,args,body):
        functions["sound.voices."+key] = {"parameters":args,"body":body}
    def fun(key,*args):
        return Call("sound.voices."+key,*args)
    def f(name,key):
        return G(V(name),"/"+key)
    policy = lambda k:f("policy",k)
    row = lambda k:f("frame",k)
    choice = lambda k:f("choice",k)
    old = lambda k:f("prior",k)
    def unit(x):
        return T(Q("lt",x,C(0)),Z("sub",C(0),x),x)
    def ratio(p):
        return A("exp",A("mul",C(math.log(2.)),A("div",p,policy("semitonesPerOctave"))))
    def hz(p):
        return A("mul",policy("referenceFrequencyHz"),ratio(Z("sub",p,policy("referencePitch"))))
    def tick(note):
        return {"op":"rational","value":f(note,"start")}
    def end(note):
        return {"op":"rational","value":f(note,"start"),"offset":f(note,"duration")}
    define("minimum",["frontier"],Fold(V("frontier"),C(None),
        T(Q("eq",V("best"),C(None)),V("state"),
          T(Q("lt",f("state","cost"),f("best","cost")),V("state"),V("best"))),"state","best"))
    # Keep the minimum-cost predecessor per pair. Future feasibility depends
    # only on this pair and the current frame, not the rest of its path.
    transition = L([
        ("left",unit(Z("sub",choice("low"),old("low")))),
        ("right",unit(Z("sub",choice("upper"),old("upper"))))],
        T(Both(Q("le",V("left"),policy("maximumLeap")),Q("le",V("right"),policy("maximumLeap")),
               Q("le",old("end"),tick("bass")),
               Either(Q("eq",old("suspended"),C(False)),
                      Both(Q("eq",old("end"),tick("bass")),Q("ge",V("right"),C(1)),
                           Q("le",V("right"),policy("resolutionStep")),Q("eq",row("suspended"),C(False))))),
          List(R(low=choice("low"),upper=choice("upper"),end=end("bass"),suspended=row("suspended"),
                 cost=Z("add",old("cost"),Z("add",choice("penalty"),Z("add",V("left"),V("right")))),
                 path=Concat(old("path"),List(V("choice"))))),C([])))
    def member(name):
        return Q("in",Z("rem",Z("add",Z("rem",choice(name),policy("semitonesPerOctave")),
                               policy("semitonesPerOctave")),policy("semitonesPerOctave")),row("chordClasses"))
    admissible = Both(
        Q("ge",choice("low"),policy("bassRange/minimum")),Q("le",choice("low"),policy("bassRange/maximum")),
        Q("ge",choice("upper"),policy("upperRange/minimum")),Q("le",choice("upper"),policy("upperRange/maximum")),
        Q("ge",Z("sub",choice("upper"),choice("low")),policy("minimumGap")),
        Q("le",hz(Z("add",choice("upper"),policy("minimumGap"))),A("mul",f("lead","frequency_hz"),C(1.000000000001))),
        member("low"),Q("ne",member("upper"),row("suspended")))
    possible = Fold(V("frontier"),C([]),Concat(V("incoming"),transition),"prior","incoming")
    candidates = Fold(Filter(row("choices"),admissible,"choice"),C([]),
        L([("winner",fun("minimum",possible))],
          T(Q("eq",V("winner"),C(None)),V("rows"),Concat(V("rows"),List(V("winner"))))),"choice","rows")
    def matches(note,part):
        return Both(Q("eq",f(note,"source"),policy(part)),Q("eq",f(note,"kind"),C("note")))
    define("advance",["policy","events","frontier","frame"],L([
        ("bass",At(V("events"),row("lowIndex"))),("high",At(V("events"),row("upperIndex"))),
        ("lead",At(V("events"),row("leadIndex")))],
        Require(Both(matches("bass","low"),matches("high","upper"),matches("lead","lead"),
                     Q("eq",tick("bass"),tick("high")),Q("eq",end("bass"),end("high")),
                     Q("le",tick("lead"),tick("bass")),Q("gt",end("lead"),tick("bass"))),
                candidates,"same-origin-nonoverlapping-support-under-sounding-lead")))
    initial = List(R(low=policy("bassRange/initial"),upper=policy("upperRange/initial"),
                     cost=C(0),path=C([]),suspended=C(False),end=C({"numerator":0,"denominator":1})))
    solution = Fold(policy("frames"),initial,
                    fun("advance",V("policy"),V("events"),V("previous"),V("frame")),"frame","previous")
    def emitted(key):
        event = At(V("events"),row(key+"Index"))
        return List(G(event,"/id"),choice(key))
    pairs = Fold(policy("frames"),C([]),L([("choice",At(f("winner","path"),V("index")))],
        Concat(V("pairs"),List(emitted("low"),emitted("upper")))),"frame","pairs")
    note = V("note")
    # The candidate's pitch is computed before any Artist equality test.
    arranged = Map(V("events"),T(Q("in",f("note","id"),{"op":"keys","value":V("pitches")}),
        L([("pitch",At(V("pitches"),f("note","id")))],
          Require(T(V("protected"),Q("eq",f("note","nativeArtistEvent/pitch"),V("pitch")),C(True)),
                  Merge(note,R(frequency_hz=hz(V("pitch")),voicedPitch=V("pitch"))),
                  "Sound-support-conflicts-with-original-Artist-authority")),note),"note")
    tuning = Both(*(Q("le",A("abs",A("sub",policy(key),f("score","nativeArtistAuthority/pitch/"+key))),C(1e-12))
                    for key in ("referencePitch","referenceFrequencyHz","semitonesPerOctave")))
    define("arrange",["score","policy","protected"],L([
        ("events",f("score","events")),
        ("scope",Require(Both(Q("ne",policy("low"),policy("upper")),Q("ne",policy("lead"),policy("upper")),
                              Q("ne",policy("lead"),policy("low")),T(V("protected"),tuning,C(True))),
                         C(True),"distinct-actual-supports-and-original-tuning")),
        ("winner",fun("minimum",Filter(solution,Q("eq",f("final","suspended"),C(False)),"final"))),
        ("found",Require(Q("ne",V("winner"),C(None)),C(True),"no-feasible-Sound-register-and-resolution-path")),
        ("pitches",Obj(pairs))],
        Merge(V("score"),R(events=arranged,voiceSolution=R(
            path=f("winner","path"),cost=f("winner","cost"),protected=V("protected"),
            algorithm=C("owned-joint-register-resolution-dp/1"))))))
    return functions
