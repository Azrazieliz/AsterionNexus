"""Compare two Character-owned voice realizations of one actual vocal brief."""
from ..knowledge_providers import (
    At, Both, C, Call, Filter, G, I, L, Len, List, Merge, Program, Q, R,
    Require, T, V, ordinary_contract,
)


def study_contract():
    contract=ordinary_contract("voice","matched-character-study",
        ["referenceIdentity","candidateIdentity","transcript","deliveryMode","score","locale","localeSpans","pronunciationContext","seed"],
        ["artifacts","objects","outputs","studyObject","comparisonReceipt","state"],nullable=["score","locale","localeSpans","pronunciationContext"])
    for role in ("referenceIdentity","candidateIdentity"):
        contract["inputs"][role].update(semantic_id="asterion:voice/character-identity-provider",native_type="asterion:native-operation-handle")
    return contract


def study_program(namespace,profile_id,producer,defaults):
    def exact(items,reason):
        return At(Require(Q("eq",Len(items),C(1)),items,reason),C(0))
    owner={"op":"native.query","request":R(namespace=C(namespace),revision=C("self"),
        operation=C("get"),kind=C("objects"),id=C(profile_id),limit=C(1))}
    revision=G(V("owner"),"/revision")
    raw_spans=G(I(),"/localeSpans",C(None))
    locale_spans=T(Q("eq",raw_spans,C(None)),C([]),raw_spans)
    def realize(role):
        inputs=Merge(C(defaults),R(instruction=C("Matched Character voice study"),revision=revision,seed=I("/seed"),
            voiceIdentity=I("/"+role),transcript=I("/transcript"),deliveryMode=I("/deliveryMode"),
            score=I("/score"),locale=I("/locale"),localeSpans=locale_spans,
            pronunciationContext=T(Q("eq",I("/pronunciationContext"),C(None)),C([]),I("/pronunciationContext"))))
        return {"op":"native.invoke","request":R(namespace=C(namespace),revision=C("self"),operation=C(producer),inputs=inputs)}
    envelope=V("envelope");result=V("result");artifact=V("artifact")
    payload=G(V("object"),"/payload");objects=G(result,"/objects")
    role=V("identity")
    pin=lambda v:R(namespace=G(v,"/namespace"),revision=G(v,"/revision"),operation=G(v,"/operation"))
    unique=lambda items,key,expected:Filter(items,Q("eq",G(V("item"),key),expected))
    observation={"parameters":["envelope","identity","revision"],"body":L([
        ("result",G(envelope,"/result")),
        ("id",exact(G(result,"/outputs"),"one-actual-vocal-performance")),
        ("object",exact(unique(objects,"/id",V("id")),"resolved-actual-vocal-performance")),
        ("artifact",exact(unique(G(result,"/artifacts"),"/id",G(payload,"/resource")),"one-actual-playable-vocal-export")),
        ("construction",exact(unique(objects,"/id",G(payload,"/construction")),"one-actual-vocal-construction")),
        ("realization",G(V("construction"),"/payload/realization")),
    ],Require(Both(Q("eq",G(envelope,"/namespace"),C(namespace)),Q("eq",G(envelope,"/revision"),V("revision")),
        Q("eq",G(envelope,"/mechanism"),C(producer)),Q("eq",G(V("object"),"/type"),C("media:audio")),
        Q("eq",G(artifact,"/mime"),C("audio/wav")),Q("eq",pin(G(payload,"/identity")),pin(role)),
        Q("eq",pin(G(V("realization"),"/source")),pin(role)),
        Q("eq",G(V("realization"),"/receiverAdaptation"),C(False)),Q("gt",G(payload,"/samples"),C(0)),
        Q("eq",G(payload,"/transcript"),I("/transcript")),
        Q("eq",G(payload,"/pronunciation/localeSpans",C([])),locale_spans),Q("gt",G(payload,"/sampleRate"),C(0))),
        R(object=V("id"),owner=pin(role),sampleRate=G(payload,"/sampleRate"),samples=G(payload,"/samples"),
            waveformSha256=G(artifact,"/sha256"),clock=R(score=G(payload,"/score"),performanceDigest={
                "op":"digest","domain":"E06-matched-requested-vocal-performance/1","value":G(payload,"/performance")}),
            playbackEvidence=G(envelope,"/receipt"),measuredPitch=G(payload,"/pitchVerification",C(None))),
        "actual-identity-pinned-vocal-realization-and-export"))}
    left,right=V("reference"),V("candidate")
    published=R(id=V("studyID"),kind=C("Object"),type=C("owned:voice-study"),authority=C(namespace),payload=R(
        title=C("Matched Character voice comparison"),role=C("executable.results"),medium=C("audio-study"),
        comparisons=List(R(reference=G(left,"/object"),generated=G(right,"/object"),alignment=R(
            offsetSeconds=C({"numerator":0,"denominator":1})))),comparisonReceipt=V("receipt")))
    brief=R(transcript=I("/transcript"),score=I("/score"),locale=I("/locale"),localeSpans=locale_spans,deliveryMode=I("/deliveryMode"))
    return Program(L([("owner",owner)],Require(Both(Q("eq",Len(G(V("owner"),"/records")),C(1)),
        Q("ne",G(I("/referenceIdentity"),"/namespace"),G(I("/candidateIdentity"),"/namespace")),
        Q("gt",Len(I("/transcript")),C(0)),Q("in",I("/deliveryMode"),C(["auto","speech","singing"]))),
        L([("referenceTake",realize("referenceIdentity")),("candidateTake",realize("candidateIdentity")),
            ("reference",Call("study.vocal",V("referenceTake"),I("/referenceIdentity"),revision)),
            ("candidate",Call("study.vocal",V("candidateTake"),I("/candidateIdentity"),revision)),
        ],Require(Both(Q("eq",G(left,"/clock"),G(right,"/clock")),Q("eq",G(left,"/sampleRate"),G(right,"/sampleRate")),
            Q("eq",G(left,"/samples"),G(right,"/samples")),Q("ne",G(left,"/object"),G(right,"/object"))),
            L([("receipt",R(schema=C("asterion.matched-character-voice-study/1"),brief=brief,reference=left,candidate=right,
                identityAcceptance=C("pending-independent-blinded-listening"),receiverAdaptation=C(False))),
                ("studyID",{"op":"identity","namespace":C(namespace),"seed":R(seed=I("/seed"),actual=V("receipt")),
                    "stream":"matched-character-voice-study"})],
                R(artifacts=C([]),objects=List(published),outputs=List(V("studyID"),
                    R(index=C(0),production=V("referenceTake")),R(index=C(1),production=V("candidateTake"))),
                    studyObject=V("studyID"),comparisonReceipt=V("receipt"),state=C("unaccepted-matched-native-observation"))),
            "two-vocal-takes-on-the-identical-real-performance-clock")),
        "two-different-bound-Character-identities-and-one-explicit-vocal-brief")),{"study.vocal":observation})
