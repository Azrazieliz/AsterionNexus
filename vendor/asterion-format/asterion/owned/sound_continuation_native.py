"""Authenticated long-form Sound construction and continuous acoustic output.

An acquired full-form mechanism owns global event/form decisions. Exact native
windows consume those decisions and earlier audio; the same causal processor
state crosses every window. Durable artifacts are actual lossless WAVE blocks,
and final mastering/export operates on their complete contiguous stream.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver import object_schema
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj
from .production_native import native_invocation,native_result


def long_form_profile(value,window_samples):
    counts=("maximumSamples","maximumBlocks","maximumSources","maximumEvents","maximumSections","maximumRecurrences",
        "maximumRelationEvents","maximumContextEvents","maximumLabelBytes","prefixSamples","boundarySamples","formTokenCapacity")
    controls=("boundaryTolerance","maximumBoundaryCorrection","maximumBoundaryEnergyRatio","minimumBoundaryReferenceEnergy")
    if not isinstance(value,dict) or set(value)!=set(counts)|set(controls)|{"formDecodePolicy"} or any(type(value[name]) is not int or value[name]<=0 for name in counts):
        raise OwnedFault("invalid_resource_profile","Long Sound needs its complete actual temporal, retained-state and construction limits")
    if any(type(value[name]) not in (int,float) or not math.isfinite(value[name]) or value[name]<=0 for name in controls):
        raise OwnedFault("invalid_resource_profile","Acoustic continuation needs actual finite positive boundary admission policy")
    if not isinstance(value["formDecodePolicy"],str) or not value["formDecodePolicy"] or value["prefixSamples"]<2 or value["boundarySamples"]<4 or window_samples-value["prefixSamples"]<max(value["prefixSamples"],value["boundarySamples"]):
        raise OwnedFault("invalid_resource_profile","Actual prior context and acoustic boundary extent must fit the owned inference window")
    return dict(value)


def long_form_schema(profile,window_samples,causal_graph,physical_acoustics=None):
    from .sound import structure_schema
    from .signal_graph_native import graph_schema
    p=long_form_profile(profile,window_samples)
    schema=structure_schema(maximum_events=p["maximumEvents"],maximum_sections=p["maximumSections"],maximum_sources=p["maximumSources"],
        text_bytes=p["maximumLabelBytes"],maximum_graph_nodes=causal_graph["maximumNodes"],maximum_graph_edges=causal_graph["maximumEdges"],causal_graph=causal_graph,physical_acoustics=physical_acoustics)
    schema["properties"]["signalGraph"]=graph_schema(maximum_nodes=causal_graph["maximumNodes"],maximum_edges=causal_graph["maximumEdges"],text_bytes=p["maximumLabelBytes"],policy=causal_graph)
    label={"type":"string","minLength":1,"maxLength":p["maximumLabelBytes"]};real={"type":"number","maxDigits":24}
    events={"type":"array","items":label,"minItems":2,"maxItems":p["maximumRelationEvents"]}
    relation=object_schema({"id":label,"sourceSection":label,"targetSection":label,"sourceEvents":events,"targetEvents":events,
        "transposeSemitones":real,"inversion":{"type":"boolean"},"timeRatio":{**real,"exclusiveMinimum":0},
        "pitchToleranceSemitones":{**real,"exclusiveMinimum":0},"timingToleranceSamples":{"type":"integer","minimum":0,"maximum":p["maximumSamples"]}})
    schema["properties"]["recurrences"]={"type":"array","items":relation,"maxItems":p["maximumRecurrences"]}
    schema["required"].append("recurrences")
    return schema


def _replace_inputs(value,replacement):
    if isinstance(value,list):return [_replace_inputs(item,replacement) for item in value]
    if not isinstance(value,dict) or value.get("op")=="const":return value
    if value.get("op")=="input":return G(replacement,value["path"]) if value.get("path") else replacement
    return {key:_replace_inputs(item,replacement) for key,item in value.items()}


def temporal_functions(functions,p,plan):
    rate=plan["sample_rate"];prefix=p["prefixSamples"];window=plan["samples"]
    call=lambda name,*args:Call("long-sound."+name,*args)
    define=lambda name,args,body:functions.update({"long-sound."+name:{"parameters":args,"body":body}})
    rat=lambda x:{"op":"rational","value":x}
    add=lambda a,b:{"op":"rational","value":a,"offset":b}
    neg=lambda x:{"op":"rational","value":x,"scale":C(-1)}
    subtract=lambda a,b:add(a,neg(b))
    scale=lambda a,b:{"op":"rational","value":a,"scale":b}
    maximum=lambda a,b:T(Q("gt",a,b),a,b)
    minimum=lambda a,b:T(Q("lt",a,b),a,b)
    seconds=lambda n:scale(n,C({"numerator":1,"denominator":rate}))
    define("sample-clock",["time"],L([("clock",scale(V("time"),C(rate)))],Require(Q("eq",G(V("clock"),"/denominator"),C(1)),G(V("clock"),"/numerator"),"exact-owned-global-audio-sample-clock")))
    define("event-end",["event"],add(G(V("event"),"/start"),G(V("event"),"/duration")))
    define("index",["rows"],Obj(Map(V("rows"),List(G(V("item"),"/id"),V("item")))))
    event_pair=L([("left",At(V("events"),At(G(V("relation"),"/sourceEvents"),V("index")))),
        ("right",At(V("events"),At(G(V("relation"),"/targetEvents"),V("index")))),
        ("expected",A("mul",G(V("source_anchor"),"/frequency_hz"),A("pow",C(2.),A("div",G(V("relation"),"/transposeSemitones"),C(12.))),
            A("pow",A("div",G(V("left"),"/frequency_hz"),G(V("source_anchor"),"/frequency_hz")),T(G(V("relation"),"/inversion"),C(-1.),C(1.))))),
        ("pitchError",A("abs",A("mul",C(12./math.log(2)),A("log",A("div",G(V("right"),"/frequency_hz"),V("expected")))))),
        ("onsetError",scale(subtract(subtract(G(V("right"),"/start"),G(V("target_anchor"),"/start")),
            scale(subtract(G(V("left"),"/start"),G(V("source_anchor"),"/start")),G(V("relation"),"/timeRatio"))),C(rate))),
        ("durationError",scale(subtract(G(V("right"),"/duration"),scale(G(V("left"),"/duration"),G(V("relation"),"/timeRatio"))),C(rate)))],
        Both(Q("ge",rat(G(V("left"),"/start")),rat(G(V("source_section"),"/start"))),Q("le",call("event-end",V("left")),call("event-end",V("source_section"))),
            Q("ge",rat(G(V("right"),"/start")),rat(G(V("target_section"),"/start"))),Q("le",call("event-end",V("right")),call("event-end",V("target_section"))),
            Q("le",V("pitchError"),G(V("relation"),"/pitchToleranceSemitones")),
            Q("le",V("onsetError"),rat(G(V("relation"),"/timingToleranceSamples"))),Q("ge",V("onsetError"),neg(G(V("relation"),"/timingToleranceSamples"))),
            Q("le",V("durationError"),rat(G(V("relation"),"/timingToleranceSamples"))),Q("ge",V("durationError"),neg(G(V("relation"),"/timingToleranceSamples")))))
    recurrence=L([("source_anchor",At(V("events"),G(V("relation"),"/sourceEvents/0"))),("target_anchor",At(V("events"),G(V("relation"),"/targetEvents/0"))),
        ("source_section",At(V("sections"),G(V("relation"),"/sourceSection"))),("target_section",At(V("sections"),G(V("relation"),"/targetSection")))],
        Require(Both(Q("ge",Len(G(V("relation"),"/sourceEvents")),C(2)),Q("le",Len(G(V("relation"),"/sourceEvents")),C(p["maximumRelationEvents"])),
            Q("eq",Len(G(V("relation"),"/sourceEvents")),Len(G(V("relation"),"/targetEvents"))),Q("gt",G(V("relation"),"/timeRatio"),C(0.)),
            *[Q("eq",Len({"op":"unique","value":G(V("relation"),"/"+field)}),Len(G(V("relation"),"/"+field))) for field in ("sourceEvents","targetEvents")],
            Q("gt",G(V("relation"),"/pitchToleranceSemitones"),C(0.)),Q("ge",G(V("relation"),"/timingToleranceSamples"),C(0)),
            Q("eq",Len(Filter(Range(C(0),Len(G(V("relation"),"/sourceEvents"))),event_pair,"index")),Len(G(V("relation"),"/sourceEvents")))),
            R(id=G(V("relation"),"/id"),actualEventRelation=C(True),scope=C("native-score-only; independent-audible-correspondence-pending")),"actual-long-span-motif-transformation-conflict"))
    define("admit",["score"],L([("formEnd",Fold(G(V("score"),"/sections"),seconds(C(0)),call("event-end",V("item")))),
        ("formSamples",call("sample-clock",V("formEnd"))),("tail",Fold(G(V("score"),"/sources"),G(V("score"),"/renderExtent/tailSamples",C(0)),
            T(Q("gt",G(V("item"),"/acoustic/tailSamples",C(0)),V("acc")),G(V("item"),"/acoustic/tailSamples"),V("acc")))),
        ("samples",Z("add",V("formSamples"),V("tail"))),
        ("score",Merge(V("score"),R(renderExtent=R(sampleRate=C(rate),formSamples=V("formSamples"),tailSamples=V("tail"),sampleCount=V("samples"))))),
        ("score",Call("score_clock",V("score"))),("events",call("index",G(V("score"),"/events"))),("sections",call("index",G(V("score"),"/sections"))),
        ("recurrences",G(V("score"),"/recurrences",C([]))),
        ("bounds",Require(Both(Q("gt",V("samples"),C(0)),Q("le",V("samples"),C(p["maximumSamples"])),
            Q("le",Len(G(V("score"),"/sources")),C(p["maximumSources"])),Q("le",Len(G(V("score"),"/events")),C(p["maximumEvents"])),
            Q("le",Len(G(V("score"),"/sections")),C(p["maximumSections"])),Q("le",Len(V("recurrences")),C(p["maximumRecurrences"])),
            Q("eq",Len({"op":"unique","value":Map(V("recurrences"),G(V("item"),"/id"))}),Len(V("recurrences"))),
            Q("eq",G(V("score"),"/signalGraph/schema"),C("asterion.signal-graph/2")),Q("eq",G(V("score"),"/signalGraph/sampleRate"),C(rate)),
            Q("ge",G(V("score"),"/signalGraph/tailSamples"),C(0)),Q("le",Z("add",V("samples"),G(V("score"),"/signalGraph/tailSamples")),C(p["maximumSamples"]))),C(True),"complete-owned-form-and-causal-production-resource-scope")),
        ("relations",Map(V("recurrences"),recurrence,"relation"))],Merge(V("score"),R(recurrenceVerification=V("relations")))))
    clipped=L([("left",maximum(rat(G(V("event"),"/start")),V("begin"))),("right",minimum(call("event-end",V("event")),V("end")))],
        Merge(V("event"),R(start=subtract(V("left"),V("begin")),duration=subtract(V("right"),V("left")),globalEvent=V("event"),
            causes=T(Q("le",rat(G(V("event"),"/start")),V("begin")),C([]),Filter(G(V("event"),"/causes"),Q("in",V("item"),V("event_ids")))))))
    define("window",["score","offset","samples"],L([
        ("begin",seconds(Z("sub",V("offset"),C(prefix)))),("end",seconds(Z("add",V("offset"),V("samples")))),
        ("events",Filter(G(V("score"),"/events"),Both(Q("lt",rat(G(V("item"),"/start")),V("end")),Q("gt",call("event-end",V("item")),V("begin"))))),
        ("event_ids",Map(V("events"),G(V("item"),"/id"))),
        ("sections",Filter(G(V("score"),"/sections"),Both(Q("lt",rat(G(V("item"),"/start")),V("end")),Q("gt",call("event-end",V("item")),V("begin"))))),
        ("section_ids",Map(V("sections"),G(V("item"),"/id"))),
        ("relations",Filter(G(V("score"),"/recurrences",C([])),Either(Q("in",G(V("item"),"/sourceSection"),V("section_ids")),Q("in",G(V("item"),"/targetSection"),V("section_ids"))))),
        ("related_ids",{"op":"unique","value":Fold(V("relations"),V("event_ids"),Concat(V("acc"),G(V("item"),"/sourceEvents"),G(V("item"),"/targetEvents")))}),
        ("related",Filter(G(V("score"),"/events"),Q("in",G(V("item"),"/id"),V("related_ids")))),
        ("related",Require(Q("le",Len(V("related")),C(p["maximumContextEvents"])),V("related"),"actual-long-range-event-cut-needs-more-context-resource")),
        ("windowSamples",Z("add",C(prefix),V("samples")))],R(sources=Map(G(V("score"),"/sources"),
                T(Q("eq",G(V("item"),"/vocal",C(None)),C(None)),V("item"),Merge(V("item"),R(vocal=C(None))))),events=Map(V("events"),clipped,"event"),
            sections=List(R(id=C("derived-audio-window"),start=seconds(C(0)),duration=seconds(V("windowSamples")),purpose=G(V("score"),"/intent"),
                meter_numerator=C(1),meter_denominator=C(4),tempo_bpm=C(60),tonal_context=C("exact-source-sections-retained-in-continuation-context"),motif_relations=C([]))),
            intent=G(V("score"),"/intent"),renderExtent=R(sampleRate=C(rate),formSamples=V("windowSamples"),tailSamples=C(0),sampleCount=V("windowSamples")),
            continuationContext=R(globalSampleOffset=V("offset"),sourceSections=V("sections"),relations=V("relations"),literalRelatedEvents=V("related"),
                form=Map(G(V("score"),"/sections"),R(id=G(V("item"),"/id"),start=G(V("item"),"/start"),duration=G(V("item"),"/duration"),purpose=G(V("item"),"/purpose"))),
                canonicalScoreChanged=C(False),derivedTemporalView=C(True)))))
    define("slice",["signal","start","samples"],Require(Both(Q("ge",V("start"),C(0)),Q("gt",V("samples"),C(0)),
        Q("le",Z("add",V("start"),V("samples")),G(V("signal"),"/shape/2"))),R(shape=List(C(1),G(V("signal"),"/shape/1"),V("samples")),dtype=C("float64"),
            values=Fold(Range(C(0),G(V("signal"),"/shape/1")),C([]),Concat(V("acc"),Map(Range(C(0),V("samples")),
                At(G(V("signal"),"/values"),Z("add",Z("mul",V("channel"),G(V("signal"),"/shape/2")),Z("add",V("start"),V("item")))))),"channel")),"actual-bounded-audio-window"))
    define("zeros",["channels","samples"],R(shape=List(C(1),V("channels"),V("samples")),dtype=C("float64"),values=Map(Range(C(0),Z("mul",V("channels"),V("samples"))),C(0.))))
    define("conditioning",["previous"],T(Q("eq",V("previous"),C(None)),call("zeros",C(plan["channels"]),C(window)),
        R(shape=C([1,plan["channels"],window]),dtype=C("float64"),values=Fold(Range(C(0),C(plan["channels"])),C([]),Concat(V("acc"),
            Map(Range(C(0),C(window)),T(Q("lt",V("item"),C(prefix)),At(G(V("previous"),"/values"),Z("add",Z("mul",V("channel"),C(prefix)),V("item"))),C(0.)))),"channel"))))
    tail_sample=L([("at",Z("add",Z("sub",G(V("signal"),"/shape/2"),C(prefix)),V("sample")))],
        T(Q("ge",V("at"),C(0)),At(G(V("signal"),"/values"),Z("add",Z("mul",V("channel"),G(V("signal"),"/shape/2")),V("at"))),
            T(Q("eq",V("previous"),C(None)),C(0.),At(G(V("previous"),"/values"),Z("add",Z("mul",V("channel"),C(prefix)),Z("add",C(prefix),V("at")))))))
    define("tail",["signal","previous"],R(shape=List(C(1),G(V("signal"),"/shape/1"),C(prefix)),dtype=C("float64"),
        values=Fold(Range(C(0),G(V("signal"),"/shape/1")),C([]),Concat(V("acc"),Map(Range(C(0),C(prefix)),tail_sample,"sample")),"channel")))


def boundary_functions(functions,p):
    call=lambda name,*args:Call("long-sound."+name,*args)
    define=lambda name,args,body:functions.update({"long-sound."+name:{"parameters":args,"body":body}})
    sample=lambda signal,index:At(G(signal,"/values"),Z("add",Z("mul",V("channel"),G(signal,"/shape/2")),index))
    # Four exact discrete endpoint constraints give one cubic correction. Its
    # first two samples continue the actual previous difference; its last two
    # return to the generated source. Short final blocks retain explicit order.
    x=V("sample");n=V("count")
    cubic=A("add",A("mul",V("delta0"),A("div",A("mul",A("sub",x,C(1)),A("sub",x,A("sub",n,C(2))),A("sub",x,A("sub",n,C(1)))),
        A("mul",C(-1.),A("sub",n,C(2)),A("sub",n,C(1))))),
        A("mul",V("delta1"),A("div",A("mul",x,A("sub",x,A("sub",n,C(2))),A("sub",x,A("sub",n,C(1)))),A("mul",A("sub",n,C(3)),A("sub",n,C(2))))))
    quadratic=A("add",A("mul",V("delta0"),C(.5),A("sub",x,C(1)),A("sub",x,C(2))),A("mul",V("delta1"),x,A("sub",C(2),x)))
    correction=T(Q("ge",x,n),C(0.),T(Q("ge",n,C(4)),cubic,T(Q("eq",n,C(3)),quadratic,T(Q("eq",x,C(0)),V("delta0"),V("delta1")))))
    row=L([("last",sample(V("previous"),Z("sub",G(V("previous"),"/shape/2"),C(1)))),
        ("prior",sample(V("previous"),Z("sub",G(V("previous"),"/shape/2"),C(2)))),("slope",A("sub",V("last"),V("prior"))),
        ("delta0",A("sub",A("add",V("last"),V("slope")),sample(V("signal"),C(0)))),
        ("delta1",T(Q("gt",G(V("signal"),"/shape/2"),C(1)),A("sub",A("add",V("last"),A("mul",C(2.),V("slope"))),sample(V("signal"),C(1))),C(0.)))],
        Map(Range(C(0),G(V("signal"),"/shape/2")),correction,"sample"))
    define("boundary",["signal","previous","foreign"],T(Q("eq",V("previous"),C(None)),R(signal=V("signal"),audit=R(correction=C("initial-window"))),L([
        ("clock",Require(Both(Q("eq",G(V("signal"),"/shape/1"),G(V("previous"),"/shape/1")),Q("ge",G(V("previous"),"/shape/2"),C(2))),C(True),"actual-acoustic-continuation-channel-and-history-domain")),
        ("count",T(Q("lt",G(V("signal"),"/shape/2"),C(p["boundarySamples"])),G(V("signal"),"/shape/2"),C(p["boundarySamples"]))),
        ("corrections",Fold(Range(C(0),G(V("signal"),"/shape/1")),C([]),Concat(V("acc"),row),"channel")),
        ("maximum",Fold(V("corrections"),C(0.),A("max",V("acc"),A("abs",V("item"))))),
        ("energy",G({"op":"numeric.sum","values":Map(V("corrections"),A("mul",V("item"),V("item")))},"/value")),
        ("reference",A("max",C(p["minimumBoundaryReferenceEnergy"]),G({"op":"numeric.sum","values":Map(G(V("signal"),"/values"),A("mul",V("item"),V("item")))},"/value"))),
        ("admit",Require(T(V("foreign"),Q("le",V("maximum"),C(p["boundaryTolerance"])),Both(Q("le",V("maximum"),C(p["maximumBoundaryCorrection"])),
            Q("le",A("div",V("energy"),V("reference")),C(p["maximumBoundaryEnergyRatio"])))),C(True),"actual-acoustic-boundary-conflict-needs-owned-repair-or-more-context"))],
        R(signal=T(V("foreign"),V("signal"),Merge(V("signal"),R(values=Map(Range(C(0),Len(G(V("signal"),"/values"))),
            A("add",At(G(V("signal"),"/values"),V("item")),At(V("corrections"),V("item"))))))),
            audit=R(method=T(V("foreign"),C("source-authority-preserved; measured-boundary-only"),C("localized-discrete-cubic-continuation")),maximumCorrection=V("maximum"),
                relativeCorrectionEnergy=A("div",V("energy"),V("reference")),samples=V("count"),independentAudibleContinuity=C("pending"))))))


def vocal_window_functions(namespace,plan,entries,functions,p):
    """Keep global passages intact; realize them once and read exact active slices."""
    from .sound_voice_native import source_functions
    functions.update(source_functions({"maximum_passages":p["maximumSections"],"maximum_events":p["maximumEvents"],
        "maximum_text_bytes":p["maximumLabelBytes"],"maximum_output_samples":p["maximumSamples"]}))
    call=lambda name,*args:Call("long-sound."+name,*args)
    define=lambda name,args,body:functions.update({"long-sound."+name:{"parameters":args,"body":body}})
    invoke=lambda name,fields:G(native_invocation(namespace,entries[name],fields),"/result")
    rate=plan["sample_rate"]
    seconds=lambda n:{"op":"rational","value":n,"scale":C({"numerator":1,"denominator":rate})}
    source=V("source");sid=G(source,"/id");score=V("score")
    src_events=V("sourceEvents")
    acoustic_edges=Fold(G(score,"/signalGraph/nodes"),C([]),Concat(V("acc"),G(V("item"),"/inputs")))
    edge_scope=Filter(acoustic_edges,Q("eq",G(V("item"),"/from"),sid))
    dimensions_match=Q("eq",Len(Filter(G(V("edge"),"/matrix"),Q("eq",Len(V("item")),V("channels")))),Len(G(V("edge"),"/matrix")))
    inconsistent=Filter(V("edges"),{"op":"not","value":dimensions_match},"edge")
    enforce_layout=L([("edges",edge_scope),
        ("edges",Require(Q("gt",Len(V("edges")),C(0)),V("edges"),"vocal-source-needs-an-actual-causal-graph-edge")),
        ("channels",Len(G(At(V("edges"),C(0)),"/matrix/0")))],
        Require(Both(Q("ge",V("channels"),C(1)),Q("le",V("channels"),C(8)),
            Q("eq",Len(inconsistent),C(0))),
            V("channels"),"exact-authored-vocal-source-channel-matrix-width"))
    descriptors=Map(V("passages"),Merge(V("item"),R(raw=At(V("original"),G(V("item"),"/id")),
        globalEvents=Map(G(V("item"),"/sourceEvents"),At(src_events,V("eventId")),"eventId"))))
    define("vocal-plan",["source","score","bindings"],L([
        ("admission",Require(Q("in",sid,{"op":"keys","value":V("bindings")}),C(True),"long-vocal-content-requires-an-actual-pinned-Voice-provider")),
        ("channels",enforce_layout),
        ("passages",Call("source.passages",R(source=source,realization=score,sampleRate=C(rate),sampleCount=G(score,"/renderExtent/formSamples")))),
        ("sourceEvents",call("index",Filter(G(score,"/events"),Q("eq",G(V("item"),"/source"),sid)))),
        ("original",call("index",G(source,"/vocal/passages"))),
    ],R(source=sid,channels=V("channels"),passages=descriptors)))
    define("vocal-plans",["score","bindings"],Obj(Map(Filter(G(score,"/sources"),Q("ne",G(V("item"),"/vocal",C(None)),C(None))),
        List(G(V("item"),"/id"),call("vocal-plan",V("item"),score,V("bindings"))))))
    define("vocal-active",["passages","start","end"],Filter(V("passages"),Both(Q("lt",G(V("item"),"/startSample"),V("end")),
        Q("gt",G(V("item"),"/endSample"),V("start")))))
    state=V("state");passage=V("passage");pid=G(passage,"/id")
    passage_start=G(passage,"/startSample");passage_end=G(passage,"/endSample")
    duration=Z("sub",passage_end,passage_start)
    local_event=Merge(V("item"),R(start=seconds(Z("sub",call("sample-clock",G(V("item"),"/start")),passage_start))))
    fresh_wave=G(V("actual"),"/signal")
    fresh_response=G(V("actual"),"/sourceResponse")
    has_read="retained_wave_window" in entries
    fresh=L([
        ("fullSource",Merge(source,R(vocal=R(passages=List(G(passage,"/raw")))))),
        ("events",Map(G(passage,"/globalEvents"),local_event)),
        ("clip",R(sources=List(V("fullSource")),events=V("events"),intent=G(state,"/score/intent"),
            sections=List(R(id=pid,start=seconds(C(0)),duration=seconds(duration))),
            renderExtent=R(sampleRate=C(rate),formSamples=duration,tailSamples=C(0),sampleCount=duration))),
        ("actual",Call("artist.source",V("binding"),G(state,"/nativeScore"),V("clip"),V("fullSource"),G(state,"/vocalSeed"))),
        ("observations",G(V("actual"),"/ownedWaveform/passages")),
        ("witness",Require(Both(Q("eq",G(V("actual"),"/ownedWaveform/nativeSoundEventsPreserved"),C(True)),
            Q("eq",G(V("actual"),"/ownedWaveform/receiverAdaptation"),C(False)),
            Q("eq",G(fresh_response,"/revision"),G(V("binding"),"/revision")),
            Q("eq",G(fresh_wave,"/shape/1"),V("channels")),
            Q("eq",Len(V("observations")),C(1)),Q("eq",G(At(V("observations"),C(0)),"/id"),pid),
            Q("eq",G(At(V("observations"),C(0)),"/passage/sourceEvents"),G(passage,"/sourceEvents"))),
            V("observations"),"actual-pinned-Voice-realization-of-this-complete-global-passage")),
        ("id",Call("identity",C(namespace),G(state,"/vocalSeed"),R(scope=V("scope"),role=C("owned-dry-vocal-passage"),source=sid,passage=pid))),
        ("encoded",invoke("chunk_export",R(media=fresh_wave))),
        ("artifact",R(id=V("id"),bytes=G(V("encoded"),"/bytes"),mime=G(V("encoded"),"/mime"),sha256=G(V("encoded"),"/sha256"),
            filename=C("Asterion-retained-complete-dry-vocal-passage.wav"),construction=V("scope"),sourceRole=sid,vocalPassage=pid,
            startSample=passage_start,sampleCount=duration)),
    ],R(signal=call("slice",fresh_wave,V("sourceOffset"),V("count")),artifact=V("artifact"),
        metadata=R(id=pid,artifact=V("id"),sha256=G(V("encoded"),"/sha256"),startSample=passage_start,endSample=passage_end,
            channels=V("channels"),binding=V("binding"),voiceReceipt=G(fresh_response,"/receipt"),
            sourceEvents=G(passage,"/sourceEvents"),lyricScope=G(passage,"/score"),
            voicePerformanceDigest={"op":"digest","domain":"owned-E05-vocal-passage-performance/1",
                "value":G(At(V("witness"),C(0)),"/performance")},exactRetainedWaveform=C(True))))
    saved=V("saved")
    prior_read=L([("handle",call("read-block",state,G(saved,"/artifact"),V("context"))),
        ("receipt",Require(Both(Q("eq",G(V("handle"),"/sha256"),G(saved,"/sha256")),
            Q("eq",G(saved,"/startSample"),passage_start),Q("eq",G(saved,"/endSample"),passage_end),Q("eq",G(saved,"/channels"),V("channels")),
            Q("eq",G(saved,"/binding"),V("binding"))),C(True),"authenticated-continuation-vocal-passage-clock-and-provider"))],
        R(signal=G(invoke("retained_wave_window",R(retained=V("handle"),sourceOffset=V("sourceOffset"),samples=V("count"),sourceSamples=duration,
            sampleRate=C(rate),channels=V("channels"))),"/signal"),artifact=C(None),metadata=saved)) if has_read else C(None)
    cached=V("cached")
    define("vocal-passage-window",["source","passage","channels","binding","state","start","end","scope","context","cached"],L([
        ("sourceOffset",Z("sub",T(Q("gt",V("start"),passage_start),V("start"),passage_start),passage_start)),
        ("outputOffset",Z("sub",T(Q("gt",V("start"),passage_start),V("start"),passage_start),V("start"))),
        ("right",T(Q("lt",V("end"),passage_end),V("end"),passage_end)),
        ("count",Z("sub",V("right"),Z("add",passage_start,V("sourceOffset")))),
        ("saved",T(Q("in",pid,{"op":"keys","value":cached}),At(cached,pid),C(None))),
        ("prior",Require(Both(Q("gt",V("count"),C(0)),
            T(Q("lt",passage_start,V("start")),Q("ne",saved,C(None)),Q("eq",saved,C(None))),
            T(C(has_read),C(True),Q("le",passage_end,V("end")))),C(True),
            "whole-vocal-passage-needs-exact-retained-window-reading-and-authenticated-predecessor")),
        ("realized",T(Q("eq",saved,C(None)),fresh,prior_read)),
    ],Merge(V("realized"),R(outputOffset=V("outputOffset")))))
    mix_args=R(stems=Map(V("picks"),R(id=G(V("item"),"/metadata/id"),signal=G(V("item"),"/signal"),
        startSample=G(V("item"),"/outputOffset"),gain=C(1.),matrix=V("matrix"))),
        sampleRate=C(rate),samples=V("count"),channels=V("channels"))
    cache_entries=Map(Filter(V("picks"),Q("gt",G(V("item"),"/metadata/endSample"),V("end"))),
        List(G(V("item"),"/metadata/id"),G(V("item"),"/metadata")))
    artifacts=Map(Filter(V("picks"),Q("ne",G(V("item"),"/artifact"),C(None))),G(V("item"),"/artifact"))
    receipts=Map(V("picks"),R(id=G(V("item"),"/metadata/id"),source=G(V("item"),"/metadata/artifact"),
        sha256=G(V("item"),"/metadata/sha256"),voiceReceipt=G(V("item"),"/metadata/voiceReceipt"),
        voicePerformanceDigest=G(V("item"),"/metadata/voicePerformanceDigest"),sourceEvents=G(V("item"),"/metadata/sourceEvents"),
        startSample=G(V("item"),"/metadata/startSample"),endSample=G(V("item"),"/metadata/endSample"),
        outputOffset=G(V("item"),"/outputOffset"),samples=G(V("item"),"/signal/shape/2")))
    only=At(V("picks"),C(0))
    mixed_view=T(Q("eq",Len(V("picks")),C(0)),call("zeros",V("channels"),V("count")),
        T(Both(Q("eq",Len(V("picks")),C(1)),Q("eq",G(only,"/outputOffset"),C(0)),Q("eq",G(only,"/signal/shape/2"),V("count"))),
            G(only,"/signal"),G(invoke("mix",mix_args),"/signal")))
    define("vocal-window",["source","state","plan","start","count","scope","context"],L([
        ("end",Z("add",V("start"),V("count"))),
        ("vocalPlan",V("plan")),
        ("active",call("vocal-active",G(V("vocalPlan"),"/passages"),V("start"),V("end"))),
        ("channels",G(V("vocalPlan"),"/channels")),("binding",At(G(state,"/bindings"),sid)),
        ("cached",T(Q("in",sid,{"op":"keys","value":G(state,"/vocalCache",C({}))}),At(G(state,"/vocalCache"),sid),C({}))),
        ("picks",Map(V("active"),call("vocal-passage-window",source,V("item"),V("channels"),V("binding"),state,
            V("start"),V("end"),V("scope"),V("context"),V("cached")))),
        ("matrix",Map(Range(C(0),V("channels")),Map(Range(C(0),V("channels")),T(Q("eq",V("i"),V("j")),C(1.),C(0.)),"j"),"i")),
        ("signal",mixed_view),
    ],R(signal=V("signal"),cache=Obj(cache_entries),artifacts=artifacts,passages=receipts)))


def sound_task_program(namespace,plan,entries,functions):
    from .sound_native import structural_functions,artist_functions
    from .construction_native import condition_bindings
    p=long_form_profile(plan["long_form"],plan["samples"]);hop=plan["samples"]-p["prefixSamples"]
    required={"long_form","source_codec","flow_source","signal_graph_block","chunk_export","block_master","blocks_wav","blocks_flac","mix"}
    if not required<=entries.keys() or not plan.get("mechanism_identity"):
        raise OwnedFault("incomplete_plan","Long Sound must own actual global planning, waveform continuation, continuous processing and complete output paths")
    functions=dict(functions)
    functions.update(structural_functions({**plan,"samples":p["maximumSamples"],"maximum_output_samples":p["maximumSamples"]}))
    functions.update(artist_functions(namespace,{**plan,"maximum_output_samples":p["maximumSamples"]}))
    if "music_fingerprint_verify_stream" in entries:
        from .music_originality_native import report_functions
        functions.update(report_functions(namespace,entries["music_fingerprint_verify_stream"],plan["sample_rate"]))
    temporal_functions(functions,p,plan);boundary_functions(functions,p);vocal_window_functions(namespace,plan,entries,functions,p)
    call=lambda name,*args:Call("long-sound."+name,*args)
    define=lambda name,args,body:functions.update({"long-sound."+name:{"parameters":args,"body":body}})
    invoke=lambda name,inputs:G(native_invocation(namespace,entries[name],inputs),"/result")
    context=V("taskContext");captured=I("/request")
    defaults={name:T(Q("eq",G(captured,"/"+name,C(None)),C(None)),C(value),G(captured,"/"+name)) for name,value in plan["request_defaults"].items()}
    define("request",[],Merge(captured,R(**defaults)));request=call("request")
    first=Q("eq",G(context,"/checkpoint/stage"),C(0));prior=G(context,"/continuation")
    scope={"op":"digest","domain":"owned-E05-authenticated-long-sound/v1","value":R(request=request,entry=G(context,"/entry"),context=G(context,"/context"),
        pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),numericPolicy=G(context,"/numericPolicy"))}
    source_score=G(V("request"),"/nativeScore",C(None))
    voice_lyrics=G(V("request"),"/voiceLyrics",C([]))
    owned_artist_score=Call("artist.realize-score",V("nativeScore"),G(V("item"),"/value"))
    projected=Call("sound.artist-lyrics",owned_artist_score,V("nativeScore"),voice_lyrics,V("voiceProvider")) if "sound.artist-lyrics" in functions else owned_artist_score
    proposal=T(V("artist"),projected,G(V("item"),"/value"))
    original_artist_ops=G(V("nativeScore"),"/score/arrangement/sourceOperators",C({}))
    artist_ops=Call("sound.artist-source-operators",V("score"),original_artist_ops) if "sound.artist-source-operators" in functions else original_artist_ops
    capture=R(instruction=G(V("request"),"/instruction"),voiceRequested=Q("ne",V("voiceProvider"),C(None)),purpose=C("complete-long-form-native-sound"))
    define("initialize",["request"],L([
        ("request",Require(Both(Q("eq",Len(Entries(G(V("request"),"/processing",C({})))),C(0)),
            Q("eq",Len(G(V("request"),"/nativeInputs/source",C([]))),C(0))),V("request"),"long-production-uses-its-actual-causal-graph-and-native-score; independent-raw-evidence-needs-acquisition-first")),
        ("nativeScore",source_score),("voiceProvider",T(Q("eq",G(V("request"),"/voiceProvider",C(None)),C(None)),G(V("request"),"/producer",C(None)),G(V("request"),"/voiceProvider"))),
        ("soundMode",Call("sound.mode",G(V("request"),"/soundMode",C(None)))),
        ("encoded",invoke("context",R(captured_context=T(Q("eq",V("soundMode"),C("auto")),capture,Merge(capture,R(soundMode=V("soundMode"))))))),
        *condition_bindings(R(nativeConstruction=V("nativeScore"))),
        ("artist",T(Q("eq",V("nativeScore"),C(None)),C(False),Q("in",C("ticksPerBeat"),{"op":"keys","value":G(V("nativeScore"),"/score")}))),
        ("lyricsScope",Require(Either(Q("eq",Len(voice_lyrics),C(0)),Both(V("artist"),C("sound.artist-lyrics" in functions))),
            C(True),"typed-Artist-lyrics-require-the-actual-Artist-owned-role-projection")),
        ("decoded",T(Either(Q("eq",V("nativeScore"),C(None)),V("artist")),invoke("long_form",R(context_tensor=G(V("encoded"),"/context"),context_mask=G(V("encoded"),"/mask"))),
            R(complete=C(True),values=List(R(value=G(V("nativeScore"),"/score"),tokens=C(None)))))),
        ("complete",Require(G(V("decoded"),"/complete"),C(True),"complete-owned-long-form-search-required")),
        ("trials",Map(G(V("decoded"),"/values"),R(proposal=V("item"),trial={"op":"attempt","value":L(
            [("realized",proposal)],Require(Call("sound.mode-matches",V("realized"),V("soundMode")),call("admit",V("realized")),
                           "native-sound-score-conflicts-with-selected-mode"))}))),
        ("values",Map(Filter(V("trials"),G(V("item"),"/trial/accepted")),Merge(G(V("item"),"/proposal"),R(value=G(V("item"),"/trial/value"))))),
        ("selected",Call("choose",R(complete=C(True),values=V("values")),G(V("request"),"/seed"),G(V("request"),"/deterministic",C(False)))),
        ("score",G(V("selected"),"/value")),("samples",Call("score_samples",V("score"))),
        ("total",Z("add",V("samples"),G(V("score"),"/signalGraph/tailSamples"))),
        ("blockCount",Z("add",Z("div",Z("add",V("samples"),C(hop-1)),C(hop)),Z("div",Z("add",G(V("score"),"/signalGraph/tailSamples"),C(hop-1)),C(hop)))),
        ("admission",Require(Q("le",V("blockCount"),C(p["maximumBlocks"])),C(True),"complete-long-form-retained-block-budget")),
        ("bindings",T(V("artist"),artist_ops,C({}))),
        ("bindings",Call("sound.source-bindings",V("score"),V("bindings"),V("voiceProvider"))),
        ("bindings",Call("processing.roles",V("score"),V("bindings"))),
        ("vocalPlans",call("vocal-plans",V("score"),V("bindings")))],
        R(schema=C("asterion.long-sound-state/1"),score=V("score"),soundMode=V("soundMode"),selected=V("selected"),rejected=Filter(V("trials"),{"op":"not","value":G(V("item"),"/trial/accepted")}),
            nativeScore=V("nativeScore"),voiceProvider=V("voiceProvider"),bindings=V("bindings"),context=G(V("encoded"),"/context"),mask=G(V("encoded"),"/mask"),
            sourceConditioning=G(V("construction_context"),"/retained"),samples=V("samples"),totalSamples=V("total"),offset=C(0),graphState=C(None),physicalState=C({}),
            sourceChannels=C({}),previous=C({}),chunks=C([]),artifacts=C([]),vocalPlans=V("vocalPlans"),vocalCache=C({}),vocalSeed=G(V("request"),"/seed"))))
    state=V("state")
    previous=T(Q("in",G(V("source"),"/id"),{"op":"keys","value":G(state,"/previous")}),At(G(state,"/previous"),G(V("source"),"/id")),C(None))
    vocal_plan=At(G(state,"/vocalPlans"),G(V("source"),"/id"))
    render=L([("previous",previous),("foreign",Q("in",G(V("source"),"/id"),{"op":"keys","value":G(state,"/bindings")})),
        ("vocal",Q("ne",G(V("source"),"/vocal",C(None)),C(None))),
        ("voiceWindow",T(Both(V("vocal"),{"op":"not","value":V("tail")}),
            call("vocal-window",V("source"),state,vocal_plan,G(state,"/offset"),V("count"),V("scope"),V("context")),C(None))),
        ("realized",T(Either(V("tail"),V("vocal")),C(None),Call("render_source",V("source"),V("window"),G(state,"/context"),G(state,"/mask"),V("seed"),C({}),G(state,"/nativeScore"),G(state,"/bindings"),
            T(V("foreign"),R(deferPhysical=C(True)),R(source=call("conditioning",V("previous")),deferPhysical=C(True)))))),
        ("signal",T(V("tail"),call("zeros",T(V("vocal"),G(vocal_plan,"/channels"),
            T(Q("eq",V("previous"),C(None)),C(plan["channels"]),G(V("previous"),"/shape/1"))),V("count")),
            T(V("vocal"),G(V("voiceWindow"),"/signal"),call("slice",G(V("realized"),"/signal"),C(p["prefixSamples"]),V("count"))))),
        ("boundary",T(V("tail"),R(signal=V("signal"),audit=R(method=C("declared-zero-excitation-response-tail"))),
            T(V("vocal"),R(signal=V("signal"),audit=R(method=C("exact-slices-of-retained-Voice-passage-no-seam-mutation"),
                passages=G(V("voiceWindow"),"/passages"))),call("boundary",V("signal"),V("previous"),V("foreign"))))),
        ("physical",Call("acoustic.realize",T(Q("eq",G(V("source"),"/acoustic",C(None)),C(None)),G(V("boundary"),"/signal"),
            Call("acoustic.force-window",G(V("boundary"),"/signal"),G(state,"/offset"),G(state,"/score/renderExtent/formSamples"))),
            G(V("source"),"/acoustic",C(None)),T(Q("in",G(V("source"),"/id"),{"op":"keys","value":G(state,"/physicalState",C({}))}),
                At(G(state,"/physicalState"),G(V("source"),"/id")),C(None)),G(state,"/offset")))],
        R(id=G(V("source"),"/id"),source=V("source"),signal=G(V("physical"),"/signal"),gain=G(V("source"),"/gain"),
            physicalState=G(V("physical"),"/state"),physicalMeasurement=G(V("physical"),"/measurement"),
            previous=T(V("vocal"),C(None),call("tail",G(V("boundary"),"/signal"),V("previous"))),boundary=G(V("boundary"),"/audit"),
            vocalCache=G(V("voiceWindow"),"/cache",C({})),vocalArtifacts=G(V("voiceWindow"),"/artifacts",C([])),
            sourceInvocation=T(Either(V("tail"),{"op":"not","value":V("foreign")}),C(None),
                T(V("vocal"),R(binding=At(G(state,"/bindings"),G(V("source"),"/id")),retainedPassages=G(V("voiceWindow"),"/passages")),
                    R(binding=G(V("realized"),"/nativeSource/sourceBinding"),receipt=G(V("realized"),"/nativeSource/sourceResponse/receipt"),
                        resultDigest={"op":"digest","domain":"owned-long-sound-source-result/v1","value":G(V("realized"),"/nativeSource/sourceResponse/result")})))))
    artifact=L([("encoded",invoke("chunk_export",R(media=V("signal")))),
        ("id",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),startSample=G(state,"/offset"),role=V("role"))))],
        R(id=V("id"),bytes=G(V("encoded"),"/bytes"),mime=G(V("encoded"),"/mime"),sha256=G(V("encoded"),"/sha256"),filename=C("Asterion-retained-audio-block.wav"),
            construction=V("scope"),sourceRole=V("role"),startSample=G(state,"/offset"),sampleCount=V("count")))
    define("artifact",["signal","role","state","scope","count"],artifact)
    define("step",["state","scope","seed","context"],L([
        ("tail",Q("ge",G(state,"/offset"),G(state,"/samples"))),
        ("remaining",Z("sub",T(V("tail"),G(state,"/totalSamples"),G(state,"/samples")),G(state,"/offset"))),
        ("count",T(Q("lt",V("remaining"),C(hop)),V("remaining"),C(hop))),
        ("window",T(V("tail"),C(None),call("window",G(state,"/score"),G(state,"/offset"),V("count")))),
        ("stems",Map(G(state,"/score/sources"),render,"source")),
        ("mix",invoke("signal_graph_block",R(stems=Map(V("stems"),R(id=G(V("item"),"/id"),signal=G(V("item"),"/signal"),gain=G(V("item"),"/gain"))),
            graph=G(state,"/score/signalGraph"),samples=V("count"),sampleRate=C(plan["sample_rate"]),sampleOffset=G(state,"/offset"),state=G(state,"/graphState")))),
        ("mixArtifact",call("artifact",G(V("mix"),"/signal"),C("complete-mix"),state,V("scope"),V("count"))),
        ("stemArtifacts",Map(V("stems"),call("artifact",G(V("item"),"/signal"),G(V("item"),"/id"),state,V("scope"),V("count"))))],
        Merge(state,R(offset=Z("add",G(state,"/offset"),V("count")),graphState=G(V("mix"),"/state"),
            physicalState=Obj(Map(V("stems"),List(G(V("item"),"/id"),G(V("item"),"/physicalState")))),
            sourceChannels=Obj(Map(V("stems"),List(G(V("item"),"/id"),G(V("item"),"/signal/shape/1")))),
            previous=Obj(Map(V("stems"),List(G(V("item"),"/id"),G(V("item"),"/previous")))),
            vocalCache=Obj(Map(V("stems"),List(G(V("item"),"/id"),G(V("item"),"/vocalCache")))),
            artifacts=Concat(G(state,"/artifacts"),List(V("mixArtifact")),V("stemArtifacts"),
                Fold(V("stems"),C([]),Concat(V("acc"),G(V("item"),"/vocalArtifacts")))),
            chunks=Concat(G(state,"/chunks"),List(R(startSample=G(state,"/offset"),samples=V("count"),mix=G(V("mixArtifact"),"/id"),
                stems=Obj(Map(V("stemArtifacts"),List(G(V("item"),"/sourceRole"),G(V("item"),"/id")))),
                acousticBoundaries=Map(V("stems"),R(source=G(V("item"),"/id"),audit=G(V("item"),"/boundary"),sourceInvocation=G(V("item"),"/sourceInvocation"),
                    physical=R(modal=G(V("item"),"/physicalMeasurement/modal",C(None)),convolution=G(V("item"),"/physicalMeasurement/convolution",C(None)),
                        algorithmicLatencySamples=G(V("item"),"/physicalMeasurement/algorithmicLatencySamples",C(0))))),
                processingReceipt=G(V("mix"),"/measurement"))))))))
    describe=G(context,"/artifacts/artifacts")
    function_describe=G(V("context"),"/artifacts/artifacts")
    define("read-block",["state","id","context"],L([
        ("matches",Filter(G(state,"/artifacts"),Q("eq",G(V("item"),"/id"),V("id")))),
        ("retained",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"exact-owned-retained-audio-identity"),C(0))),
        ("handles",Filter(function_describe,Both(Q("eq",G(V("item"),"/name"),G(V("retained"),"/taskArtifactName")),
            Q("eq",G(V("item"),"/sha256"),G(V("retained"),"/sha256")),Q("eq",G(V("item"),"/bytes"),G(V("retained"),"/size"))))),
        ("handle",At(Require(Q("eq",Len(V("handles")),C(1)),V("handles"),"journal-authenticated-exact-audio-block"),C(0)))],V("handle")))
    define("blocks",["state","source","context"],Map(G(state,"/chunks"),R(startSample=G(V("chunk"),"/startSample"),
        retained=call("read-block",state,T(Q("eq",V("source"),C(None)),G(V("chunk"),"/mix"),At(G(V("chunk"),"/stems"),V("source"))),V("context"))),"chunk"))
    def mastered_stem():
        return R(schema=C("asterion.audio-blocks/1"),sampleRate=C(plan["sample_rate"]),samples=G(state,"/totalSamples"),
            channels=At(G(state,"/sourceChannels"),G(V("source"),"/id")),gain=G(V("master"),"/measurement/masterGain"),blocks=G(V("source"),"/blocks"))
    score=G(state,"/nativeScore")
    define("fingerprints",["state"],L([("fingerprints",Filter(G(score,"/score/sourceFingerprints",C([])),Q("ne",G(V("item"),"/kind"),C("score")))),
        ("bound",Require(Q("eq",V("fingerprints"),G(score,"/score/arrangement/originality/acousticFingerprints",C([]))),
            V("fingerprints"),"exact-retained-long-Artist-acoustic-fingerprint-scope")),
        ("bound",{"op":"unique","value":Concat(C(plan.get("sound_fingerprints",[])),V("bound"))}),
        ("fingerprintIDs",Map(V("bound"),G(V("item"),"/id"))),
        ("uniqueScope",Require(Q("eq",Len(V("fingerprintIDs")),Len({"op":"unique","value":V("fingerprintIDs")})),C(True),
            "conflicting-protected-long-Sound-and-Artist-fingerprint-authority"))],V("bound")))
    define("sources",["state","context"],Map(G(state,"/score/sources"),
        R(id=G(V("item"),"/id"),blocks=call("blocks",state,G(V("item"),"/id"),V("context")))))
    define("prepare-finalization",["state","context"],L([
        ("blocks",call("blocks",state,C(None),V("context"))),
        ("sources",call("sources",state,V("context"))),
        ("master",invoke("block_master",R(blocks=V("blocks"),references=V("sources"),sampleRate=C(plan["sample_rate"]),ceiling=C(plan["master_ceiling"])))),
    ],Merge(state,R(finalization=R(measurement=G(V("master"),"/measurement"),
        channels=G(V("master"),"/signal/channels"),index=C(0),observations=C([]),
        exportIndex=C(0),artifacts=C([]))))))
    finalize=G(state,"/finalization")
    define("mastered",["state","context"],R(measurement=G(finalize,"/measurement"),
        signal=R(schema=C("asterion.audio-blocks/1"),sampleRate=C(plan["sample_rate"]),samples=G(state,"/totalSamples"),
            channels=G(finalize,"/channels"),gain=G(finalize,"/measurement/masterGain"),blocks=call("blocks",state,C(None),V("context")))))
    define("supported-fingerprints",["state"],Filter(call("fingerprints",state),Q("eq",G(V("item"),"/kind"),C("sample-fingerprint"))))
    audit_count=Z("mul",Z("add",C(1),Len(G(state,"/score/sources"))),Len(V("supported")))
    if "music_fingerprint_verify_stream" in entries:
        define("audit-next",["state","context","supported"],L([
            ("index",G(finalize,"/index")),
            ("row",Z("div",V("index"),Len(V("supported")))),
            ("reference",At(V("supported"),Z("rem",V("index"),Len(V("supported"))))),
            ("master",call("mastered",state,V("context"))),
            ("source",T(Q("eq",V("row"),C(0)),C(None),L([
                ("id",G(At(G(state,"/score/sources"),Z("sub",V("row"),C(1))),"/id"))],
                R(id=V("id"),blocks=call("blocks",state,V("id"),V("context")))))),
            ("role",T(Q("eq",V("source"),C(None)),C("mastered-mix"),G(V("source"),"/id"))),
            ("signal",T(Q("eq",V("source"),C(None)),G(V("master"),"/signal"),mastered_stem())),
            ("observation",G(invoke("music_fingerprint_verify_stream",R(signal=V("signal"),sampleRate=C(plan["sample_rate"]),
                references=List(V("reference")))),"/measurement")),
            ("clear",Require(Q("eq",G(V("observation"),"/veto"),C(False)),C(True),
                "actual-Sound-component-matches-a-calibrated-source-sample"))],
            Merge(state,R(finalization=Merge(finalize,R(index=Z("add",V("index"),C(1)),
                observations=Concat(G(finalize,"/observations"),List(Merge(V("observation"),R(role=V("role"),reference=G(V("reference"),"/id")))))))))))
    retained=R(score=G(state,"/score"),soundMode=Call("sound.mode",G(state,"/soundMode",C(None))),nativeScore=G(state,"/nativeScore"),sourceConditioning=G(state,"/sourceConditioning"),selected=G(state,"/selected"),
        chunks=G(state,"/chunks"),graphState=G(state,"/graphState"),physicalState=G(state,"/physicalState"),sourceChannels=G(state,"/sourceChannels"),
        vocalPassages=G(state,"/vocalPlans"),mastering=G(V("master"),"/measurement"),
        totalSamples=G(state,"/totalSamples"),sameTimeOrigin=C(True),sampleOriginality=V("sampleOriginality"),empiricalAcceptance=C("pending"),canonicalAcceptance=C(False))
    final=native_result("E05",namespace,plan,payload=R(sampleRate=C(plan["sample_rate"]),samples=G(state,"/totalSamples"),
        channelLayout=G(state,"/score/signalGraph/channelLayout"),score=G(state,"/score"),sampleOriginality=V("sampleOriginality"),complete=C(True)),
        construction=retained,medium="media:audio")
    final=_replace_inputs(final,request)
    define("encode-next",["state","context","scope"],L([
        ("index",G(finalize,"/exportIndex")),
        ("master",call("mastered",state,V("context"))),
        ("source",T(Q("lt",V("index"),C(2)),C(None),L([
            ("id",G(At(G(state,"/score/sources"),Z("sub",V("index"),C(2))),"/id"))],
            R(id=V("id"),blocks=call("blocks",state,V("id"),V("context")))))),
        ("media",T(Q("eq",V("source"),C(None)),G(V("master"),"/signal"),mastered_stem())),
        ("format",T(Q("eq",V("index"),C(1)),C("flac"),C("wav"))),
        ("encoded",T(Q("eq",V("format"),C("flac")),invoke("blocks_flac",R(media=V("media"))),invoke("blocks_wav",R(media=V("media"))))),
        ("construction",Call("identity",C(namespace),G(request,"/seed"),R(
            scope=R(operation=C(plan["operation"]),revision=G(request,"/revision"),input=request),role=C("construction")))),
        ("resource",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),role=C("complete-Sound-export"),index=V("index")))),
        ("artifact",R(id=V("resource"),bytes=G(V("encoded"),"/bytes"),mime=G(V("encoded"),"/mime"),sha256=G(V("encoded"),"/sha256"),
            filename=Concat(C("Asterion-complete-"),T(Q("lt",V("index"),C(2)),C("mix"),C("stem")),C("."),V("format")),
            construction=V("construction"),format=V("format"),index=V("index"),sourceRole=G(V("source"),"/id",C(None))))],
        Merge(state,R(finalization=Merge(finalize,R(exportIndex=Z("add",V("index"),C(1)),
            artifacts=Concat(G(finalize,"/artifacts"),List(V("artifact")))))))))
    def export_row(artifact):
        return R(format=G(artifact,"/format"),resource=G(artifact,"/id"),filename=G(artifact,"/filename"))
    stem_final=L([
        ("object",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),role=C("complete-stem"),source=G(V("artifact"),"/sourceRole"))))],
        R(id=V("object"),kind=C("Object"),type=C("media:audio"),payload=R(title=G(V("artifact"),"/sourceRole"),role=C("executable.results"),
            resource=G(V("artifact"),"/id"),mime=G(V("artifact"),"/mime"),sampleRate=C(plan["sample_rate"]),samples=G(state,"/totalSamples"),
            sourceRole=G(V("artifact"),"/sourceRole"),construction=G(V("result"),"/construction"),exports=List(export_row(V("artifact"))))))
    define("finish",["state","scope","context"],L([
        ("master",R(measurement=G(finalize,"/measurement"))),
        ("sampleOriginality",Call("sound.originality-report",call("fingerprints",state),G(finalize,"/observations"))
            if "music_fingerprint_verify_stream" in entries else R(state=C("not-enrolled"),perceptualOriginality=C("unverified"))),
        ("result",final),("exports",G(finalize,"/artifacts")),
        ("mix",Filter(V("exports"),Q("lt",G(V("item"),"/index"),C(2)))),
        ("primary",At(V("mix"),C(0))),
        ("stems",Map(Filter(V("exports"),Q("ge",G(V("item"),"/index"),C(2))),stem_final,"artifact"))],
        Merge(V("result"),R(
            artifacts=Concat(V("exports"),G(state,"/artifacts")),
            objects=Concat(Map(G(V("result"),"/objects"),T(Q("eq",G(V("item"),"/id"),At(G(V("result"),"/outputs"),C(0))),
                Merge(V("item"),R(payload=Merge(G(V("item"),"/payload"),R(sameTimeOrigin=C(True),mime=G(V("primary"),"/mime"),
                    resource=G(V("primary"),"/id"),exports=Map(V("mix"),export_row(V("item"))),
                    stems=Map(V("stems"),R(object=G(V("stem"),"/id"),id=G(V("stem"),"/payload/sourceRole")),"stem"))))),V("item"))),V("stems")),
            outputs=Concat(G(V("result"),"/outputs"),Map(V("stems"),G(V("item"),"/id")))))))
    retained_ids=Map(describe,G(V("item"),"/artifact"))
    audio_ready=Both({"op":"not","value":first},Q("eq",G(V("state"),"/offset"),G(V("state"),"/totalSamples")))
    progress=R(state=C("incomplete-long-sound-candidate"),sampleOffset=G(V("next"),"/offset"),totalSamples=G(V("next"),"/totalSamples"),
        artifacts=G(V("next"),"/artifacts"),objects=C([]),outputs=C([]),globalForm=G(V("next"),"/score/sections"),independentAcceptance=C("pending"))
    stage=L([("scope",scope),
        ("prior",T(first,C(None),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.long-sound-continuation/1")),Q("eq",G(prior,"/scope"),V("scope")),
            Q("eq",G(prior,"/sound/schema"),C("asterion.long-sound-state/1"))),G(prior,"/sound"),"authenticated-long-sound-state-and-dependency-scope"))),
        ("state",T(first,call("initialize",request),V("prior"))),
        ("audioReady",audio_ready),
        ("masterReady",Q("ne",G(V("state"),"/finalization",C(None)),C(None))),
        ("supported",T(V("masterReady"),call("supported-fingerprints",V("state")),C([]))
            if "music_fingerprint_verify_stream" in entries else C([])),
        ("exportCount",Z("add",C(2),Len(G(V("state"),"/score/sources")))),
        ("finalizationScope",Require(T(V("masterReady"),Both(V("audioReady"),
            Q("eq",G(V("state"),"/finalization/index"),Len(G(V("state"),"/finalization/observations"))),
            Q("le",G(V("state"),"/finalization/index"),audit_count),
            Q("eq",G(V("state"),"/finalization/exportIndex",C(0)),Len(G(V("state"),"/finalization/artifacts",C([])))),
            Q("le",G(V("state"),"/finalization/exportIndex",C(0)),V("exportCount"))),C(True)),C(True),
            "exact-contiguous-long-Sound-finalization-journal")),
        ("auditReady",Both(V("masterReady"),Q("eq",G(V("state"),"/finalization/index",C(0)),audit_count))),
        ("complete",Both(V("auditReady"),Q("eq",G(V("state"),"/finalization/exportIndex",C(0)),V("exportCount")))),
        ("next",T(first,V("state"),T(V("audioReady"),T(V("masterReady"),
            T(V("auditReady"),T(V("complete"),V("state"),call("encode-next",V("state"),context,V("scope"))),
                call("audit-next",V("state"),context,V("supported")) if "music_fingerprint_verify_stream" in entries else V("state")),
            call("prepare-finalization",V("state"),context)),call("step",V("state"),V("scope"),I("/operationSeed"),context)))),
        ("result",T(V("complete"),call("finish",V("state"),V("scope"),context),progress))],
        R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),
            phase=T(V("complete"),C("complete-mastered-long-sound-candidate"),T(first,C("retained-complete-form"),
                T(V("audioReady"),T(V("masterReady"),T(V("auditReady"),C("retained-one-conventional-export"),
                    C("retained-one-originality-comparison")),C("retained-complete-mastering")),
                    C("retained-continuous-acoustic-window")))),
            nativeState=V("result"),continuation=T(V("complete"),C(None),R(schema=C("asterion.long-sound-continuation/1"),scope=V("scope"),sound=V("next"))),retainedArtifacts=retained_ids))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),Q("eq",G(context,"/entry/namespace"),C(namespace)),
        Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),Q("eq",G(context,"/request"),captured),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+name),I("/task/"+name)) for name in ("id","stage","idempotenceKey")])
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,
        "body":L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],Require(authentic,stage,"live-host-authenticated-long-sound-task"))}
