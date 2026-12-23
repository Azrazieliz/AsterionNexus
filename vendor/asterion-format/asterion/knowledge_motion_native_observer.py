"""Evaluate acquired observation equations against original native trajectories.

The source trajectory is reread from its admitted original by the surrounding
source adapter. Candidate equations are independently evaluated on every fit
and selection work. Only those resulting measurements enter observer fitting;
numbers emitted by a semantic reconstruction proposal are not measurements.
"""
from __future__ import annotations

from .knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Both,Require,Range
from .knowledge_motion import _rational
from .knowledge_motion_observation import observation_collection_functions
from .owned.knowledge_reconstruction_native import G,All
from .owned.production_native import native_invocation


def native_observer_functions(namespace,plan,operations):
    policy=plan["reconstruction_policy"]
    entry=operations[plan["entries"]["motion_observe"]]
    f=observation_collection_functions()
    def define(name,args,body):
        f["motion.source."+name]={"parameters":args,"body":body}

    first=At(V("states"),C(0))
    source_pin=R(root=G(V("source"),"/root"),sha256=G(V("source"),"/sha256"),
        sourceWork=G(V("row"),"/sourceWork"),extractorRevision=G(V("row"),"/extractorRevision"))
    bound_plan=Merge(G(V("row"),"/observationPlan"),R(coordinateScope=C("receiver-native"),
        source=V("sourcePin"),driver=G(V("row"),"/driver"),
        observationRetarget=R(method=C("actual-original-local-coordinate-identity"),sourceUnitsPreserved=C(True),sourceFramePreserved=C(True))))
    control=List(R(fields=List(R(id=G(V("row"),"/driver"),source=V("sourcePin"),
        nativeDriver=R(period=G(V("row"),"/period")),observationPlan=V("boundPlan")))))
    segment=L([
        ("start",At(V("times"),Z("sub",V("index"),C(1)))),
        ("end",At(V("times"),V("index"))),
        ("called",native_invocation(namespace,entry,R(
            previous=At(V("states"),Z("sub",V("index"),C(1))),current=At(V("states"),V("index")),
            time=_rational(V("start"),floating=True),
            dt=_rational(V("end"),offset=_rational(V("start"),scale=C(-1)),floating=True),
            clock=R(start=V("start"),end=V("end"),units=C("s")),
            trajectory=R(interpolation=G(V("trajectory"),"/interpolation")),controlReceipts=control)))],
        R(integration=R(observations=G(V("called"),"/result/observations")),
            executionReceipt=G(V("called"),"/receipt",None)))
    actual=R(schema=C("asterion.motion-source-observer-evaluation/1"),source=V("sourcePin"),
        clock=R(start=At(V("times"),C(0)),end=At(V("times"),Z("sub",Len(V("times")),C(1))),units=C("s")),
        observations=Call("motion.observation.collect",V("frames"),V("sourcePin")),frames=V("frames"),
        equationDigest={"op":"digest","domain":"actual-Motion-source-observer-program/v1","value":G(V("row"),"/observationPlan")},
        nativeNumerics=C(policy["observationNumerics"]),
        independentProductionAcceptance=C(False),physicalModelValidity=C("requires-independent-source-evaluation"))
    source_matches=Filter(I("/evidence"),Both(
        Q("in",G(V("item"),"/root"),G(V("row"),"/sourceRoots")),
        Q("eq",G(V("item"),"/root"),G(V("row"),"/extraction/sourceRoot"))))
    state_extent=Both(Q("eq",Len(G(V("item"),"/coordinates")),V("dimensions")),
        Q("eq",Len(G(V("item"),"/velocity")),V("dimensions")))
    valid=Both(
        Q("eq",Len(V("sources")),C(1)),
        Q("eq",G(V("row"),"/extraction/kind"),C("actual-original-or-signed-native-measurement")),
        Q("eq",G(V("row"),"/extraction/sourceValuesRecomputed"),C(True)),
        Q("in",G(V("row"),"/sourceWork"),G(V("source"),"/groups",G(G(V("source"),"/provenance",{}),"/groups",[]))),
        Q("ge",Len(V("states")),C(2)),Q("le",Len(V("states")),C(policy["maximumObservations"])),
        Q("eq",Len(V("states")),Len(V("times"))),Q("gt",V("dimensions"),C(0)),
        Q("le",V("dimensions"),C(policy["maximumDimensions"])),All(V("states"),state_extent),
        Q("in",G(V("trajectory"),"/interpolation"),C(["linear","cubic-hermite"])),
        Q("eq",G(V("row"),"/observationPlan/schema"),C("asterion.motion-observation-plan/1")),
        Q("eq",G(V("row"),"/observationPlan/coordinateScope"),C("source-role-local")),
        Q("gt",Len(G(V("row"),"/observationPlan/evidence")),C(0)),
        All(G(V("row"),"/observationPlan/evidence"),Q("in",V("item"),
            {"op":"unique","value":Call("motion.source.admitted-roots")}))
    )
    define("admitted-roots",[],{"op":"fold","value":I("/evidence"),"initial":C([]),
        "body":{"op":"concat","args":[V("acc"),Call("fit.source-roots",V("item"))]}})
    define("observe",["row"],L([
        ("sources",source_matches),("source",Require(Q("eq",Len(V("sources")),C(1)),At(V("sources"),C(0)),"exact-original-observer-trajectory-root")),
        ("trajectory",G(V("row"),"/trajectory")),("states",G(V("trajectory"),"/states")),("times",G(V("trajectory"),"/times")),
        ("dimensions",Len(G(first,"/coordinates")))],Require(valid,L([
            ("sourcePin",source_pin),("boundPlan",bound_plan),
            ("frames",Map(Range(C(1),Len(V("states"))),segment,"index"))],
            Merge(V("row"),R(actualObserver=actual))),"original-trajectory-and-independent-owned-observer-scope")))
    define("observe-rows",["rows"],Map(V("rows"),T(
        Q("eq",G(V("row"),"/kind","periodic-field"),C("observation-plan")),Call("motion.source.observe",V("row")),V("row")),"row"))
    return f
