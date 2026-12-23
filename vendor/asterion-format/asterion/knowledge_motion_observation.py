"""Owned observation laws and their actual receiver-channel lowering.

The equations describe what must be measured. Only the numerical observer of
the retained receiving trajectory supplies the measurements. Inverse retarget
substitution keeps storage, flux and event quantities in their original units;
it never relabels a receiver measurement as a source quantity.
"""
from __future__ import annotations

from .knowledge_providers import C,V,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Require,Range,Entries,Obj


def observation_plan_functions(functions):
    bind=lambda expression:Call("motion.rebind-law",expression,V("driver"),C(None))
    ledgers=Map(G(V("plan"),"/ledgers"),Merge(V("ledger"),R(
        storageExpressions=Map(G(V("ledger"),"/storageExpressions"),bind(V("item"))),
        channels=Map(G(V("ledger"),"/channels"),Merge(V("channel"),R(
            rateExpressions=Map(G(V("channel"),"/rateExpressions"),bind(V("item"))))),"channel"))),"ledger")
    events=T(Q("eq",G(V("plan"),"/events",C(None)),C(None)),C(None),
        Map(G(V("plan"),"/events"),Merge(V("event"),R(expression=bind(G(V("event"),"/expression")))),"event"))
    functions["motion.observation.bind"]={"parameters":["plan","driver"],"body":T(Q("eq",V("plan"),C(None)),C(None),
        Require(Both(Q("eq",G(V("plan"),"/schema"),C("asterion.motion-observation-plan/1")),
            Q("gt",Len(G(V("plan"),"/evidence")),C(0)),Q("eq",G(V("plan"),"/coordinateScope"),C("source-role-local"))),
            Merge(V("plan"),R(ledgers=ledgers,events=events,
                coordinateScope=T(Q("eq",G(V("driver"),"/receiver",C(None)),C(None)),C("source-native"),C("receiver-native")),
                source=G(V("driver"),"/source"),driver=G(V("driver"),"/id"),
                receiver=G(V("driver"),"/receiver",C(None)),sourceBinding=G(V("driver"),"/receiverBinding",C(None)))),
            "actual-owned-observation-equations-and-local-source-scope"))}


def retarget_observation_functions(functions, prefix="motion.retarget"):
    call=lambda name,*args:Call(prefix+"."+name,*args)
    transformed=lambda expression:call("law",expression,V("transform"),V("dimension"),G(V("plan"),"/coordinateKind"))
    ledgers=Map(G(V("plan"),"/ledgers"),Merge(V("ledger"),R(
        storageExpressions=Map(G(V("ledger"),"/storageExpressions"),transformed(V("item"))),
        channels=Map(G(V("ledger"),"/channels"),Merge(V("channel"),R(
            rateExpressions=Map(G(V("channel"),"/rateExpressions"),transformed(V("item"))))),"channel"))),"ledger")
    events=T(Q("eq",G(V("plan"),"/events",C(None)),C(None)),C(None),
        Map(G(V("plan"),"/events"),Merge(V("event"),R(expression=transformed(G(V("event"),"/expression")))),"event"))
    functions[prefix+".observation-plan"]={"parameters":["plan","transform","dimension"],"body":T(Q("eq",V("plan"),C(None)),C(None),
        Require(Both(Q("eq",G(V("plan"),"/schema"),C("asterion.motion-observation-plan/1")),
            Q("in",G(V("plan"),"/coordinateKind"),C(["point","offset"])),
            Q("eq",G(V("plan"),"/coordinateScope"),C("source-role-local")),Q("gt",Len(G(V("plan"),"/evidence")),C(0))),
            Merge(V("plan"),R(ledgers=ledgers,events=events,
                observationRetarget=R(method=C("actual-inverse-equation-substitution"),transform=V("transform"),
                    sourceUnitsPreserved=C(True),sourceFramePreserved=C(True)))),"actual-source-observation-change-of-variables"))}


def observation_collection_functions():
    """Join actual step records, retaining missing steps as unresolved scope."""
    f={}
    define=lambda name,args,body:f.update({"motion.observation."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.observation."+name,*args)
    flat=lambda values:Fold(values,C([]),Concat(V("acc"),V("item")))
    rows=Filter(G(V("frame"),"/integration/observations/fields",C([])),Q("eq",G(V("item"),"/source"),V("source")))
    define("steps",["frames","source"],Map(V("frames"),rows,"frame"))
    selected=Map(V("steps"),L([("found",Filter(V("step"),Q("eq",G(V("item"),"/driver"),V("driver"))))],
        Require(Q("eq",Len(V("found")),C(1)),At(V("found"),C(0)),"every-produced-step-must-retain-the-selected-Motion-observer")),"step")
    define("driver",["steps","driver"],selected)
    declarations=At(G(At(V("rows"),C(0)),"/ledgers"),V("key"))
    keys=lambda value:{"op":"keys","value":value}
    identities=lambda value:Map(G(value,"/value/channels"),List(G(V("item"),"/id"),G(V("item"),"/kind")))
    same_set=lambda left,right:Both(Q("eq",Len(left),Len(right)),Q("eq",Len(Filter(left,Q("in",V("item"),right))),Len(left)))
    # Channel ordering does not carry identity. Exact IDs, directions and clocks
    # are retained and checked again by the independent owning K06 verifier.
    channel=Merge(V("channel"),R(intervals=flat(Map(V("values"),L([
        ("matches",Filter(G(V("item"),"/value/channels"),Q("eq",G(V("candidate"),"/id"),G(V("channel"),"/id")),"candidate"))],
        G(Require(Both(Q("eq",Len(V("matches")),C(1)),Q("eq",G(At(V("matches"),C(0)),"/kind"),G(V("channel"),"/kind"))),
            At(V("matches"),C(0)),"every-conserved-channel-keeps-its-actual-source-direction"),"/intervals"))))))
    define("ledger",["rows","key"],L([("first",declarations),
        ("values",Map(V("rows"),At(G(V("item"),"/ledgers"),V("key")))),("last",At(V("values"),Z("sub",Len(V("values")),C(1))))],
        Require(Both(Q("eq",Len(Filter(V("values"),Both(Q("eq",G(V("item"),"/units"),G(V("first"),"/units")),
            Q("eq",G(V("item"),"/frame"),G(V("first"),"/frame")),Q("eq",G(V("item"),"/sourceLaw"),G(V("first"),"/sourceLaw")),
            same_set(identities(V("item")),identities(V("first")))))),Len(V("values"))),
            Q("eq",Len(Filter(Range(C(1),Len(V("rows"))),Both(
                Q("eq",G(At(V("rows"),Z("sub",V("index"),C(1))),"/endStateDigest"),G(At(V("rows"),V("index")),"/startStateDigest")),
                Q("eq",G(At(V("rows"),Z("sub",V("index"),C(1))),"/clock/end"),G(At(V("rows"),V("index")),"/clock/start"))),"index")),Z("sub",Len(V("rows")),C(1)))),
            Merge(V("first"),R(value=Merge(G(V("first"),"/value"),R(storedEnd=G(V("last"),"/value/storedEnd"),
                storedEndAbsoluteError=G(V("last"),"/value/storedEndAbsoluteError"),
                channels=Map(G(V("first"),"/value/channels"),channel,"channel"))),
                status=T(Q("eq",Len(Filter(V("values"),Q("eq",G(V("item"),"/status"),C("known")))),Len(V("values"))),C("known"),C("unknown")))),
            "actual-complete-cycle-ledger-units-and-frame")))
    per_driver=L([("parts",G(V("row"),"/rows")),("firstKeys",keys(G(At(V("parts"),C(0)),"/ledgers")))],
        Require(Q("eq",Len(Filter(V("parts"),same_set(keys(G(V("item"),"/ledgers")),V("firstKeys")))),Len(V("parts"))),
            List(G(V("row"),"/driver"),Obj(Map(V("firstKeys"),List(V("key"),call("ledger",V("parts"),V("key"))),"key"))),
            "no-conserved-quantity-disappears-between-actual-solved-intervals"))
    first_events=List(G(V("row"),"/driver"),R(events=G(At(G(V("row"),"/rows"),C(0)),"/events/start",C(None))))
    last_events=List(G(V("row"),"/driver"),R(events=G(At(G(V("row"),"/rows"),Z("sub",Len(G(V("row"),"/rows")),C(1))),"/events/end",C(None))))
    collected=R(ledgers=R(byDriver=Obj(Map(V("rows"),per_driver,"row"))),
        startByDriver=Obj(Map(V("rows"),first_events,"row")),endByDriver=Obj(Map(V("rows"),last_events,"row")),
        eventTimelines=Map(V("rows"),R(driver=G(V("row"),"/driver"),
            steps=Map(G(V("row"),"/rows"),G(V("item"),"/events/timeline",C(None)))),"row"),
        scope=C("all-retained-produced-native-intervals;no-invented-balance-channel"))
    define("collect",["frames","source"],L([("steps",call("steps",V("frames"),V("source"))),
        ("drivers",{"op":"unique","value":Map(flat(V("steps")),G(V("item"),"/driver"))}),
        ("rows",Map(V("drivers"),R(driver=V("driver"),rows=call("driver",V("steps"),V("driver"))),"driver"))],collected))
    selected_event=T(Q("in",At(V("item"),C(0)),{"op":"keys","value":V("events")}),At(V("events"),At(V("item"),C(0))),C({}))
    attached=Map(Entries(G(V("snapshot"),"/byDriver",C({}))),List(At(V("item"),C(0)),Merge(At(V("item"),C(1)),selected_event)))
    define("attach",["snapshot","events"],Merge(V("snapshot"),R(byDriver=Obj(attached))))
    return f
