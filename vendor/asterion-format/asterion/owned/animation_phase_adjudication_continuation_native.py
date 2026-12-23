"""Authenticated, nonpublishing E04 production adjudication by capture.

The checkpoint contains signed capture locators/fingerprints and bounded
numeric comparison receipts, never source samples, latent tensors or leases.
An interrupted paired capture may be retried; a committed one is never rendered
again by this continuation. No provisional check leaves the task as a result.
"""
from __future__ import annotations

from ..knowledge_providers import At, Both, C, Call, Concat, Filter, G, I, L, Len, List, Map, Merge, Program, Q, R, Require, T, V, Z
from .animation_phase_adjudication_native import adjudication_functions
from .contracts import OwnedFault
from .production_native import scoped_request


CHECKPOINT_SCHEMA="asterion.planar-phase-production-adjudication-checkpoint/1"
OUTPUTS=("protocol","status","phase","nativeState","continuation","retainedArtifacts")


def adjudication_task_program(namespace, plan, operations):
    if not plan.get("mechanism_identity"):
        raise OwnedFault("incomplete_plan","Recoverable phase adjudication needs an actual signed task entry")
    functions=adjudication_functions(namespace,plan,operations)
    shared=lambda name,*args:Call("adjudicatePhase."+name,*args)
    own=lambda name,*args:Call("adjudicateTask."+name,*args)
    define=lambda name,args,body:functions.update({"adjudicateTask."+name:{"parameters":args,"body":body}})
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    interval=lambda end:{"op":"range","start":C(0),"end":end}

    context=V("taskContext")
    request=V("request")
    prior=G(context,"/continuation",C(None))
    first=Q("eq",prior,C(None))
    authority=V("authority")
    state=V("state")
    frozen=G(state,"/manifest")
    processed=G(state,"/receipts")
    ordinal=V("ordinal")
    checkpoint=V("next")
    count=C(len(plan["phase_adjudication"]["productionEvidence"]))
    scope=digest("owned-E04-authenticated-production-adjudication-task/v1",
        R(entry=G(context,"/entry"),task=G(context,"/task/id"),request=request,
          context=G(context,"/context"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),
          numericPolicy=G(context,"/numericPolicy"),assignment=C(plan["phase_adjudication"]["assignment"])))
    fingerprint=R(assignmentDigest=G(authority,"/assignmentDigest"),liftDigest=G(authority,"/liftDigest"),
        liftPin=G(authority,"/liftPin"),baseModelRevision=G(authority,"/baseModelRevision"))
    case_record=At(frozen,ordinal)
    retained=At(processed,ordinal)

    define("receipt-in-scope",["received","bound"],Both(
        Q("eq",G(V("received"),"/root"),G(V("bound"),"/root")),
        Q("eq",G(V("received"),"/source"),G(V("bound"),"/capture")),
        Q("eq",G(V("received"),"/sourceDescriptorDigest"),G(V("bound"),"/sourceDescriptorDigest")),
        Q("eq",G(V("received"),"/alignment"),G(V("bound"),"/alignment")),
        Q("eq",G(V("received"),"/alignmentDigest"),G(V("bound"),"/alignmentWitnessDigest")),
        Q("eq",G(V("received"),"/original/namespace"),G(V("bound"),"/capture/namespace")),
        Q("eq",G(V("received"),"/original/revision"),G(V("bound"),"/capture/revision")),
        Q("eq",G(V("received"),"/original/sha256"),G(V("received"),"/originalPacketClock/sourceSha256")),
        G(V("received"),"/originalPacketClock/actualPacketClock"),
    ))
    define("valid-retained-row",["state","ordinal"],Both(Q("eq",G(retained,"/ordinal"),ordinal),
        Q("eq",G(retained,"/caseDigest"),G(case_record,"/signedCaseDigest")),
        Q("eq",G(retained,"/receiptDigest"),digest("owned-E04-retained-production-comparison/v1",G(retained,"/receipt"))),
        own("receipt-in-scope",G(retained,"/receipt"),case_record)))
    define("validate-prefix",["state","scope","authority"],Require(Both(
        Q("eq",G(state,"/schema"),C(CHECKPOINT_SCHEMA)),Q("eq",G(state,"/scope"),V("scope")),
        Q("eq",G(state,"/authority"),fingerprint),Q("eq",Len(frozen),count),
        Q("eq",Map(frozen,G(V("item"),"/root")),C(plan["phase_adjudication"]["productionEvidence"])),
        Q("eq",Len(processed),G(state,"/nextOrdinal")),
        Q("le",Len(processed),count),
        # The task journal authenticates the checkpoint, including the entire
        # previously committed prefix. Recheck the retained frontier here;
        # only final release walks every saved receipt and its live grant.
        T(Q("eq",Len(processed),C(0)),C(True),
            own("valid-retained-row",state,Z("sub",Len(processed),C(1))))),
        state,"authenticated-contiguous-phase-adjudication-prefix-and-live-exact-task-authority"))

    define("initialize",["request","scope","authority"],L([
        ("verified",shared("admit-manifest",request,authority)),
    ],R(schema=C(CHECKPOINT_SCHEMA),scope=V("scope"),authority=fingerprint,
        manifest=G(V("verified"),"/manifest"),identityDigest=G(V("verified"),"/identityDigest"),nextOrdinal=C(0),receipts=C([]))))

    define("advance",["state","request","authority"],L([
        ("ordinal",G(state,"/nextOrdinal")),
        ("receipt",Require(Q("lt",ordinal,count),
            shared("verify-case",request,authority,ordinal,case_record),"next-frozen-authenticated-phase-capture-only")),
        ("bound",Require(own("receipt-in-scope",V("receipt"),case_record),C(True),"actual-comparison-receipt-matches-frozen-capture-and-clock")),
        ("record",R(ordinal=ordinal,caseDigest=G(case_record,"/signedCaseDigest"),
            receiptDigest=digest("owned-E04-retained-production-comparison/v1",V("receipt")),receipt=V("receipt"))),
    ],Merge(state,R(nextOrdinal=Z("add",ordinal,C(1)),receipts=Concat(processed,List(V("record")))))))

    capture=V("capture")
    original=G(V("receipt"),"/original")
    source_scope=G(capture,"/scope")
    resource=R(namespace=G(source_scope,"/namespace"),revision=G(source_scope,"/revision"),object=G(original,"/object"),
        lease=G(source_scope,"/lease",C(None)),lease_epoch=G(source_scope,"/lease_epoch",C(None)),
        generation=G(source_scope,"/generation",C(None)),selector=G(source_scope,"/selector",C(None)),binding=G(source_scope,"/binding",C(None)))
    define("current-resource",["capture","receipt"],L([
        ("resource",resource),
        ("info",{"op":"native.query","request":scoped_request(V("resource"),operation=C("resourceInfo"),
            id=G(original,"/object"))}),
    ],Require(Both(Q("eq",G(original,"/object"),G(capture,"/descriptor/originalResource")),
        Q("eq",G(original,"/sha256"),G(capture,"/descriptor/originalSha256")),
        Q("eq",G(V("info"),"/namespace"),G(original,"/namespace")),Q("eq",G(V("info"),"/revision"),G(original,"/revision")),
        Q("eq",G(V("info"),"/info/sha256"),G(original,"/sha256"))),
        C(True),"final-adjudication-rechecks-live-original-permission-without-rereading-pixels")))

    define("finish",["state","request","authority"],L([
        ("verified",shared("admit-manifest",request,authority)),
        ("live",Require(Both(Q("eq",G(state,"/nextOrdinal"),count),Q("eq",G(V("verified"),"/manifest"),frozen),
            Q("eq",G(V("verified"),"/identityDigest"),G(state,"/identityDigest")),
            Q("eq",Len(Filter(interval(count),own("valid-retained-row",state,ordinal),"ordinal")),count)),C(True),
            "complete-current-frozen-source-and-alignment-manifest-required-to-release-provisional-report")),
        ("grants",Map(interval(count),own("current-resource",At(G(V("verified"),"/captures"),ordinal),G(retained,"/receipt")),"ordinal")),
    ],shared("finish",authority,Map(processed,G(V("item"),"/receipt")))))

    active=L([
        ("request",I("/request")),
        ("scope",scope),
        ("authority",shared("authority",request)),
        ("state",T(first,own("initialize",request,V("scope"),authority),own("validate-prefix",prior,V("scope"),authority))),
        ("complete",Q("eq",G(state,"/nextOrdinal"),count)),
        ("next",T(first,state,T(V("complete"),state,own("advance",state,request,authority)))),
        ("result",T(V("complete"),own("finish",state,request,authority),R(state=C("unpublished-phase-adjudication-in-progress"),
            completedCaptures=G(checkpoint,"/nextOrdinal"),totalCaptures=count,artifacts=C([]),objects=C([]),outputs=C([])))),
    ],R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),
        phase=T(V("complete"),C("completed-unpublished-phase-comparison-draft"),
            T(first,C("frozen-independent-phase-production-manifest"),C("retained-one-paired-phase-capture"))),
        nativeState=V("result"),continuation=T(V("complete"),C(None),checkpoint),retainedArtifacts=C([])))
    authenticated=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(context,"/authenticated"),C(True)),Q("eq",G(context,"/entry/namespace"),C(namespace)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(context,"/entry/operation"),C(plan["operation"])),
        Q("eq",G(context,"/request"),I("/request")),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authenticated,active,"live-host-authenticated-standalone-production-adjudication-task")),functions)
