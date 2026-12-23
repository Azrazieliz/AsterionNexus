"""Portable E06 source realization under E05's actual event authority."""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,integer,native_invocation,uuid_functions,value_functions
from .construction_native import and_,or_,fold,range_,flat,kind_is
from .identification_native import filter_,all_,keys,object_


def limits(value):
    names={"maximum_passages","maximum_events","maximum_text_bytes","maximum_output_samples"}
    if not isinstance(value,dict) or set(value)!=names or any(type(value[name]) is not int or value[name]<=0 for name in names):
        raise OwnedFault("invalid_resource_profile","Voice source cooperation needs explicit complete passage/event/text/sample bounds")
    return value


def clock(value):return {"op":"rational","value":value}
def add(left,right):return {"op":"rational","value":left,"offset":right}
def subtract(left,right):return add(left,{"op":"rational","value":right,"scale":const(-1)})


def binding_functions():
    source=var("source");provider=var("provider")
    binding=merge(provider,record(performanceRole=get(provider,"/performanceRole",None),signalRole=get(provider,"/signalRole","waveform")))
    bound=merge(var("binding"),record(performanceRole=branch(compare("eq",get(var("binding"),"/performanceRole"),const(None)),
        get(provider,"/constructionRole","performance"),get(var("binding"),"/performanceRole"))))
    return {"sound.source-bindings":function(["score","original","provider"],branch(compare("eq",provider,const(None)),var("original"),bind([
        ("sources",filter_(get(var("score"),"/sources"),"source",compare("ne",get(source,"/vocal",None),const(None)))),
        ("actual",require(compare("gt",length(var("sources")),const(0)),const(True),"selected-Voice-requires-actual-vocal-source-content")),
        ("binding",binding),("binding",bound),
    ],merge(var("original"),object_(var("sources"),"source",get(source,"/id"),bind([
        ("prior",branch(compare("in",get(source,"/id"),keys(var("original"))),at(var("original"),get(source,"/id")),const(None))),
        ("authority",require(branch(compare("eq",var("prior"),const(None)),const(True),and_(
            compare("eq",get(var("prior"),"/namespace"),get(provider,"/namespace")),compare("eq",get(var("prior"),"/revision"),get(provider,"/revision")),
            compare("eq",get(var("prior"),"/operation"),get(provider,"/operation")))),const(True),"requested-Voice-does-not-overwrite-Artist-source-authority")),
    ],merge(branch(compare("eq",var("prior"),const(None)),const({}),var("prior")),var("binding"))))))))}


def source_functions(policy):
    policy=limits(policy);functions={}
    functions["source.sample"]=function(["time","rate"],bind([
        ("sample",{"op":"rational","value":var("time"),"scale":var("rate")}),
    ],require(and_(compare("eq",get(var("sample"),"/denominator"),const(1)),compare("ge",get(var("sample"),"/numerator"),const(0))),
        get(var("sample"),"/numerator"),"vocal-window-on-actual-Sound-sample-clock")))
    selected=map_(get(var("passage"),"/events"),"id",at(var("events"),var("id")))
    functions["source.passage"]=function(["passage","events","rate","samples"],bind([
        ("ids",get(var("passage"),"/events")),
        ("event_scope",require(and_(compare("gt",length(var("ids")),const(0)),compare("eq",length(var("ids")),length({"op":"unique","value":var("ids")})),
            all_(var("ids"),"id",compare("in",var("id"),keys(var("events"))))),const(True),"every-vocal-event-is-actual-and-unique")),
        ("selected",selected),
        ("text",require(and_(compare("gt",length(get(var("passage"),"/text")),const(0)),
            compare("le",{"op":"text.byte-length","value":get(var("passage"),"/text")},const(policy["maximum_text_bytes"]))),get(var("passage"),"/text"),"complete-literal-vocal-passage")),
        ("locale",get(var("passage"),"/locale",None)),
        ("pronunciation_context",get(var("passage"),"/pronunciationContext",[])),
        ("linguistic_scope",require(and_(branch(compare("eq",var("locale"),const(None)),const(True),
            and_(kind_is(var("locale"),"string"),compare("gt",length(var("locale")),const(0)),
                compare("le",{"op":"text.byte-length","value":var("locale")},const(128)))),
            kind_is(var("pronunciation_context"),"array"),compare("le",length(var("pronunciation_context")),const(policy["maximum_events"]))),
            const(True),"bounded-explicit-vocal-passage-locale-and-context")),
        ("start",fold(var("selected"),"event",{"op":"rational","value":var("samples"),"scale":record(numerator=const(1),denominator=var("rate"))},
            branch(compare("lt",clock(get(var("event"),"/start")),var("acc")),clock(get(var("event"),"/start")),var("acc")))),
        ("end",fold(var("selected"),"event",const({"numerator":0,"denominator":1}),bind([
            ("end",add(get(var("event"),"/start"),get(var("event"),"/duration"))),
            ("positive",require(compare("gt",clock(get(var("event"),"/duration")),const(0)),const(True),"actual-positive-vocal-event-duration")),
        ],branch(compare("gt",var("end"),var("acc")),var("end"),var("acc"))))),
        ("start_sample",call("source.sample",var("start"),var("rate"))),
        ("end_sample",call("source.sample",var("end"),var("rate"))),
        ("extent",require(and_(compare("lt",var("start_sample"),var("end_sample")),compare("le",var("end_sample"),var("samples"))),const(True),"actual-vocal-source-window")),
        ("lyrics",object_(get(var("passage"),"/lyrics"),"lyric",get(var("lyric"),"/event"),var("lyric"))),
        ("lyric_identity",require(compare("eq",length(keys(var("lyrics"))),length(get(var("passage"),"/lyrics"))),const(True),"unique-vocal-lyric-assignment")),
        ("singing",compare("eq",get(var("passage"),"/mode"),const("singing"))),
        ("scope",require(branch(var("singing"),and_(compare("eq",length(keys(var("lyrics"))),length(var("ids"))),
            all_(var("ids"),"id",compare("in",var("id"),keys(var("lyrics"))))),
            and_(compare("eq",get(var("passage"),"/mode"),const("speech")),compare("eq",length(keys(var("lyrics"))),const(0)))),const(True),"literal-vocal-lyric-and-mode-authority")),
        ("ordered",fold(var("selected"),"event",var("start"),require(and_(
            compare("ge",clock(get(var("event"),"/start")),var("acc")),
            compare("eq",get(var("event"),"/kind"),branch(var("singing"),const("note"),const("acoustic-event")))),
            branch(var("singing"),add(get(var("event"),"/start"),get(var("event"),"/duration")),clock(get(var("event"),"/start"))),"actual-ordered-vocal-event-kind"))),
        ("notes",branch(var("singing"),map_(var("selected"),"event",bind([
            ("lyric",at(var("lyrics"),get(var("event"),"/id"))),
            ("literal",require(and_(kind_is(get(var("lyric"),"/text_start"),"integer"),kind_is(get(var("lyric"),"/text_end"),"integer"),
                compare("ge",get(var("lyric"),"/text_start"),const(0)),compare("lt",get(var("lyric"),"/text_start"),get(var("lyric"),"/text_end")),
                compare("le",get(var("lyric"),"/text_end"),length({"op":"text.chars","value":var("text")})),
                compare("gt",get(var("event"),"/frequency_hz"),const(0)),compare("lt",get(var("event"),"/frequency_hz"),{"op":"arithmetic","operator":"div","args":[var("rate"),const(2)]}),
                kind_is(get(var("lyric"),"/effort"),"number"),compare("ge",get(var("lyric"),"/effort"),const(0)),compare("le",get(var("lyric"),"/effort"),const(1)),
                kind_is(get(var("lyric"),"/dynamics"),"number"),compare("ge",get(var("lyric"),"/dynamics"),const(0)),compare("le",get(var("lyric"),"/dynamics"),const(1)),
                kind_is(get(var("lyric"),"/register"),"string"),compare("gt",length(get(var("lyric"),"/register")),const(0))),const(True),"literal-sung-note-support")),
        ],record(id=get(var("event"),"/id"),start=subtract(get(var("event"),"/start"),var("start")),duration=clock(get(var("event"),"/duration")),
            frequency_hz=get(var("event"),"/frequency_hz"),text_start=get(var("lyric"),"/text_start"),text_end=get(var("lyric"),"/text_end"),
            effort=get(var("lyric"),"/effort"),register=get(var("lyric"),"/register"),dynamics=get(var("lyric"),"/dynamics")))),const([]))),
    ],record(id=get(var("passage"),"/id"),text=var("text"),instruction=get(var("passage"),"/instruction"),
        locale=var("locale"),pronunciationContext=var("pronunciation_context"),
        score=record(kind=get(var("passage"),"/mode"),notes=var("notes")),startSample=var("start_sample"),endSample=var("end_sample"),sourceEvents=var("ids"))))
    functions["source.passages"]=function(["performance"],bind([
        ("source",get(var("performance"),"/source")),("score",get(var("performance"),"/realization")),
        ("actual",filter_(get(var("score"),"/sources"),"source",compare("eq",get(var("source"),"/id"),get(var("performance"),"/source/id")))),
        ("same_source",require(and_(compare("eq",length(var("actual")),const(1)),compare("eq",at(var("actual"),const(0)),var("source"))),const(True),"Voice-receives-actual-Sound-source")),
        ("rate",get(var("performance"),"/sampleRate")),("samples",get(var("performance"),"/sampleCount")),
        ("clock",require(and_(kind_is(var("rate"),"integer"),kind_is(var("samples"),"integer"),compare("gt",var("rate"),const(0)),compare("gt",var("samples"),const(0)),compare("le",var("samples"),const(policy["maximum_output_samples"]))),const(True),"complete-bounded-Sound-source-clock")),
        ("rows",filter_(get(var("score"),"/events"),"event",and_(compare("eq",get(var("event"),"/source"),get(var("source"),"/id")),compare("ne",get(var("event"),"/kind"),const("rest"))))),
        ("events",object_(var("rows"),"event",get(var("event"),"/id"),var("event"))),
        ("passages",get(var("source"),"/vocal/passages")),
        ("bounded",require(and_(compare("gt",length(var("passages")),const(0)),compare("le",length(var("passages")),const(policy["maximum_passages"])),
            compare("le",length(var("rows")),const(policy["maximum_events"])),compare("eq",length(var("rows")),length(keys(var("events"))))),const(True),"bounded-actual-vocal-events-and-passages")),
        ("ids",map_(var("passages"),"passage",get(var("passage"),"/id"))),
        ("unique",require(compare("eq",length(var("ids")),length({"op":"unique","value":var("ids")})),const(True),"unique-vocal-passages")),
        ("used",flat(map_(var("passages"),"passage",get(var("passage"),"/events")))),
        ("coverage",require(and_(compare("eq",length(var("used")),length(keys(var("events")))),compare("eq",length(var("used")),length({"op":"unique","value":var("used")})),
            all_(var("used"),"id",compare("in",var("id"),keys(var("events"))))),const(True),"complete-exactly-once-vocal-event-coverage")),
    ],map_(var("passages"),"passage",call("source.passage",var("passage"),var("events"),var("rate"),var("samples")))))
    return functions


def voice_source_program(namespace,plan,operations):
    policy=limits(plan["sound_source_limits"])
    required={"source_decode","resample","source_mix"}
    if not required<=plan["entries"].keys() or plan["production_operation"] not in operations:
        raise OwnedFault("incomplete_plan","Sound cooperation requires the actual E06 producer, decoder, resampler and mixer")
    entries={key:operations[name] for key,name in plan["entries"].items()}
    producer=operations[plan["production_operation"]]
    functions={**uuid_functions(),**value_functions(),**source_functions(policy)}
    performance=var("performance");passage=var("passage")
    functions["source.realize"]=function(["performance","passage"],bind([
        ("seed",{"op":"digest","domain":"owned-vocal-source-passage","value":record(seed=get(performance,"/seed"),source=get(performance,"/source/id"),passage=passage)}),
        ("inputs",record(instruction=get(passage,"/instruction"),transcript=get(passage,"/text"),score=get(passage,"/score"),
            namespace=const(namespace),revision=get(performance,"/receiverRevision"),seed=var("seed"),deterministic=get(performance,"/deterministic",False),
            task=record(source=get(performance,"/source/id"),passage=get(passage,"/id")),selection=const(None),nativeInputs=const({}),preserveTiming=const(True),
            deliveryMode=get(passage,"/score/kind"),locale=get(passage,"/locale"),pronunciationContext=get(passage,"/pronunciationContext"),
            voiceIdentity=get(performance,"/voiceIdentity",None))),
        ("response",native_invocation(namespace,producer,var("inputs"))),
        ("same_revision",require(compare("eq",get(var("response"),"/revision"),get(performance,"/receiverRevision")),const(True),"actual-pinned-Voice-production-revision")),
        ("result",get(var("response"),"/result")),
        ("outputs",require(compare("eq",length(get(var("result"),"/outputs")),const(1)),get(var("result"),"/outputs"),"one-actual-vocal-passage-output")),
        ("objects",filter_(get(var("result"),"/objects"),"object",compare("eq",get(var("object"),"/id"),at(var("outputs"),const(0))))),
        ("object",at(require(compare("eq",length(var("objects")),const(1)),var("objects"),"actual-vocal-output-object"),const(0))),
        ("content",get(var("object"),"/payload")),
        ("literal",require(and_(compare("eq",get(var("object"),"/type"),const("media:audio")),compare("eq",get(var("content"),"/transcript"),get(passage,"/text")),
            compare("eq",get(var("content"),"/score"),get(passage,"/score"))),const(True),"Voice-preserves-literal-text-and-musical-authority")),
        ("states",filter_(get(var("result"),"/objects"),"object",compare("eq",get(var("object"),"/id"),get(var("content"),"/construction")))),
        ("state",at(require(compare("eq",length(var("states")),const(1)),var("states"),"actual-owned-vocal-construction"),const(0))),
        ("native_signal",require(and_(compare("eq",get(var("state"),"/type"),const("owned:E06-construction")),
            compare("eq",get(var("state"),"/payload/transcript"),get(passage,"/text")),compare("eq",get(var("state"),"/payload/score"),get(passage,"/score"))),
            get(var("state"),"/payload/realization/signal"),"Voice-source-is-its-actual-owned-computational-waveform")),
        ("artifacts",filter_(get(var("result"),"/artifacts"),"artifact",compare("eq",get(var("artifact"),"/id"),get(var("content"),"/resource")))),
        ("artifact",at(require(compare("eq",length(var("artifacts")),const(1)),var("artifacts"),"actual-vocal-output-resource"),const(0))),
        ("decoded",get(native_invocation(namespace,entries["source_decode"],record(bytes=get(var("artifact"),"/bytes"),track=const(None))),"/result")),
        ("extent",require(and_(compare("eq",get(var("decoded"),"/sampleRate"),get(var("content"),"/sampleRate")),compare("eq",get(var("decoded"),"/audio/shape/2"),get(var("content"),"/samples")),
            compare("eq",get(var("decoded"),"/audio/shape"),get(var("native_signal"),"/shape"))),const(True),"actual-native-and-conventional-vocal-clock")),
        ("signal",branch(compare("eq",get(var("decoded"),"/sampleRate"),get(performance,"/sampleRate")),var("native_signal"),
            get(native_invocation(namespace,entries["resample"],record(signal=var("native_signal"),sourceRate=get(var("decoded"),"/sampleRate"),sampleRate=get(performance,"/sampleRate"))),"/result/signal"))),
        ("window",integer("sub",get(passage,"/endSample"),get(passage,"/startSample"))),
        ("aligned",require(and_(compare("le",get(var("signal"),"/shape/2"),var("window")),branch(compare("eq",get(passage,"/score/kind"),const("singing")),
            compare("eq",get(var("signal"),"/shape/2"),var("window")),const(True))),const(True),"realized-vocal-content-fits-exact-Sound-window")),
    ],record(id=get(passage,"/id"),signal=var("signal"),startSample=get(passage,"/startSample"),endSample=get(passage,"/endSample"),passage=passage,
        sourceClock=get(var("decoded"),"/sampleRate"),conventionalSourceHash=get(var("decoded"),"/sourceSha256"),nativeSignalPreserved=const(True),
        performance=get(var("content"),"/performance"),nativeResponse=var("response"))))
    inputs={"op":"input","path":""}
    body=bind([
        ("performance",get(inputs,"/performance")),
        ("passages",call("source.passages",var("performance"))),
        ("realized",map_(var("passages"),"passage",call("source.realize",var("performance"),var("passage")))),
        ("channels",get(at(var("realized"),const(0)),"/signal/shape/1")),
        ("channels",require(all_(var("realized"),"row",compare("eq",get(var("row"),"/signal/shape/1"),var("channels"))),var("channels"),"consistent-native-vocal-channel-layout")),
        ("matrix",map_(range_(var("channels")),"out",map_(range_(var("channels")),"in",branch(compare("eq",var("out"),var("in")),const(1.),const(0.))))),
        ("mixed",get(native_invocation(namespace,entries["source_mix"],record(stems=map_(var("realized"),"row",record(id=get(var("row"),"/id"),signal=get(var("row"),"/signal"),
            startSample=get(var("row"),"/startSample"),gain=const(1.),matrix=var("matrix"))),sampleRate=get(var("performance"),"/sampleRate"),
            samples=get(var("performance"),"/sampleCount"),channels=var("channels"))),"/result")),
        ("clock",require(and_(compare("eq",get(var("mixed"),"/clock/rate"),get(var("performance"),"/sampleRate")),
            compare("eq",get(var("mixed"),"/clock/samples"),get(var("performance"),"/sampleCount"))),get(var("mixed"),"/clock"),
            "exact-vocal-provider-waveform-clock")),
    ],record(waveform=record(signal=get(var("mixed"),"/signal"),sampleRate=get(var("clock"),"/rate"),
        clock=record(start=get(var("clock"),"/start"),sampleRate=get(var("clock"),"/rate"),sampleCount=get(var("clock"),"/samples")),
        passages=var("realized"),source=get(var("performance"),"/source/id"),voiceIdentity=get(var("performance"),"/voiceIdentity",None),
        nativeSoundEventsPreserved=const(True),receiverAdaptation=const(False),empiricalAcceptance=const("pending"))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
