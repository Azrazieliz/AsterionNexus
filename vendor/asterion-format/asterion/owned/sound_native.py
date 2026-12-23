"""Portable owned score, independently retained stems and numerical production."""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,arithmetic,integer,native_invocation,native_result,uuid_functions,value_functions,resource_functions,scoped_request
from .identification_native import filter_,all_,keys,object_
from .audio_window_native import complete_audio_request


def rational(value):return {"op":"rational","value":value}
def time_add(left,right):return {"op":"rational","value":left,"offset":right}


SOUND_MODES=("auto","music","acoustic","hybrid")


def sound_mode_functions():
    mode=var("mode")
    events=get(var("score"),"/events")
    kind=get(var("event"),"/kind")
    has_notes=compare("gt",length(filter_(events,"event",compare("eq",kind,const("note")))),const(0))
    has_sound=compare("gt",length(filter_(events,"event",{"op":"and","items":[
        compare("ne",kind,const("note")),compare("ne",kind,const("rest"))]})),const(0))
    return {
        "sound.mode":function(["mode"],branch(compare("eq",mode,const(None)),const("auto"),
            require(compare("in",mode,const(list(SOUND_MODES))),mode,"unsupported-native-sound-mode"))),
        "sound.mode-matches":function(["score","mode"],branch(compare("eq",mode,const("auto")),const(True),bind([
            ("notes",has_notes),("acoustic",has_sound)],
            {"op":"and","items":[compare("eq",var("notes"),compare("ne",mode,const("acoustic"))),
                                 compare("eq",var("acoustic"),compare("ne",mode,const("music")))]}))),
    }


def structural_functions(plan):
    # The VM validates every rational input *before* reducing an affine
    # expression. Supply the integer frame count and reduced reciprocal
    # separately; 0/rate and 48000/48000 are not canonical inputs.
    extent=branch(compare("eq",get(var("score"),"/renderExtent",None),const(None)),
        const(plan["samples"]),get(var("score"),"/renderExtent/formSamples"))
    end={"op":"rational","value":extent,"scale":const({"numerator":1,"denominator":plan["sample_rate"]})}
    zero=const({"numerator":0,"denominator":1})
    functions={}
    functions["score_clock"]=function(["score"],bind([
        ("actual_samples",require(compare("le",call("score_samples",var("score")),const(plan["maximum_output_samples"])),const(True),"complete-source-performance-clock")),
        ("source_ids",map_(get(var("score"),"/sources"),"source",get(var("source"),"/id"))),
        ("events",object_(get(var("score"),"/events"),"event",get(var("event"),"/id"),var("event"))),
        ("unique",require({"op":"and","items":[compare("eq",length(var("source_ids")),length({"op":"unique","value":var("source_ids")})),
            compare("eq",length(keys(var("events"))),length(get(var("score"),"/events")))]},const(True),"unique-sound-source-event-identities")),
        ("events_valid",require(all_(get(var("score"),"/events"),"event",{"op":"and","items":[
            compare("in",get(var("event"),"/source"),var("source_ids")),compare("ge",rational(get(var("event"),"/start")),zero),
            compare("gt",rational(get(var("event"),"/duration")),zero),compare("le",time_add(get(var("event"),"/start"),get(var("event"),"/duration")),end),
            branch(compare("eq",get(var("event"),"/frequency_hz"),const(None)),compare("ne",get(var("event"),"/kind"),const("note")),
                {"op":"and","items":[compare("gt",get(var("event"),"/frequency_hz"),const(0)),compare("lt",get(var("event"),"/frequency_hz"),const(plan["sample_rate"]/2))]}),
            all_(get(var("event"),"/causes"),"cause",branch(compare("in",var("cause"),keys(var("events"))),
                compare("lt",rational(get(at(var("events"),var("cause")),"/start")),rational(get(var("event"),"/start"))),const(False)))]}),const(True),"native-sound-causality-and-clock")),
        ("section_ids",map_(get(var("score"),"/sections"),"section",get(var("section"),"/id"))),
        ("unique_sections",require(compare("eq",length(var("section_ids")),length({"op":"unique","value":var("section_ids")})),const(True),"unique-form-section-identities")),
        ("form_end",{"op":"fold","value":get(var("score"),"/sections"),"itemName":"section","initial":zero,
            "body":require({"op":"and","items":[compare("eq",rational(get(var("section"),"/start")),var("acc")),compare("gt",rational(get(var("section"),"/duration")),zero),
                branch(compare("eq",get(var("section"),"/tempo_bpm"),const(None)),const(True),compare("gt",rational(get(var("section"),"/tempo_bpm")),zero)),
                branch(compare("eq",get(var("section"),"/meter_numerator"),const(None)),compare("eq",get(var("section"),"/meter_denominator"),const(None)),
                    {"op":"and","items":[compare("gt",get(var("section"),"/meter_numerator"),const(0)),compare("gt",get(var("section"),"/meter_denominator"),const(0))]})]},
                time_add(var("acc"),get(var("section"),"/duration")),"continuous-native-musical-form")}),
    ],require({"op":"and","items":[compare("gt",var("form_end"),zero),compare("eq",var("form_end"),rational(end))]},var("score"),"complete-source-form-within-admitted-clock")))
    functions["score_samples"]=function(["score"],bind([
        ("end",{"op":"fold","value":get(var("score"),"/sections"),"itemName":"section","initial":zero,
            "body":time_add(get(var("section"),"/start"),get(var("section"),"/duration"))}),
        ("clock",{"op":"rational","value":var("end"),"scale":const(plan["sample_rate"])}),
        ("form_samples",require(compare("eq",get(var("clock"),"/denominator"),const(1)),get(var("clock"),"/numerator"),"score-duration-on-exact-sample-clock")),
        ("extent",get(var("score"),"/renderExtent",None)),
    ],branch(compare("eq",var("extent"),const(None)),var("form_samples"),require({"op":"and","items":[
        compare("eq",get(var("extent"),"/sampleRate"),const(plan["sample_rate"])),compare("eq",get(var("extent"),"/formSamples"),var("form_samples")),
        compare("ge",get(var("extent"),"/tailSamples"),const(0)),compare("eq",get(var("extent"),"/sampleCount"),integer("add",var("form_samples"),get(var("extent"),"/tailSamples"))),
        compare("le",get(var("extent"),"/sampleCount"),const(plan["maximum_output_samples"]))]},get(var("extent"),"/sampleCount"),"explicit-native-source-tail-clock"))))
    functions["sound.crop"]=function(["signal","samples"],require({"op":"and","items":[compare("gt",var("samples"),const(0)),
        compare("le",var("samples"),get(var("signal"),"/shape/2"))]},
        record(shape=array(const(1),get(var("signal"),"/shape/1"),var("samples")),
            values={"op":"fold","value":{"op":"range","start":const(0),"end":get(var("signal"),"/shape/1")},"itemName":"channel","initial":const([]),
                "body":concat(var("acc"),map_({"op":"range","start":const(0),"end":var("samples")},"sample",
                    at(get(var("signal"),"/values"),integer("add",integer("mul",var("channel"),get(var("signal"),"/shape/2")),var("sample")))))}),
        "actual-sound-sample-extent"))
    return functions


def artist_functions(namespace,plan):
    """Compile an actual Artist tick/pitch authority into E05's native clock.

    The receiving model supplies actual source realization for declared roles.
    It cannot rewrite the Artist's original notes, form, metre or tuning.
    """
    functions={}
    native=var("native");score=get(native,"/score");clock=get(native,"/clock");pitch=get(native,"/pitch")
    functions["artist.seconds"]=function(["ticks","clock"],bind([
        ("tempo",rational(get(var("clock"),"/tempoBeatsPerMinute"))),
        ("beats",{"op":"rational","value":var("ticks"),"scale":record(
            numerator=const(1),denominator=get(var("clock"),"/ticksPerBeat"))}),
    ],{"op":"rational","value":var("beats"),"scale":{"op":"rational","value":const(60),
        "scale":record(numerator=get(var("tempo"),"/denominator"),denominator=get(var("tempo"),"/numerator"))}}))
    original_events=map_(get(score,"/events"),"event",record(
        id=call("identity",const(namespace),get(score,"/seed"),record(source=get(native,"/source"),event=var("event"),index=var("index"))),
        source=get(var("event"),"/role"),kind=const("note"),
        start=call("artist.seconds",get(var("event"),"/startTick"),clock),
        duration=call("artist.seconds",get(var("event"),"/durationTicks"),clock),
        frequency_hz=arithmetic("mul",get(pitch,"/referenceFrequencyHz"),arithmetic("exp",arithmetic("mul",const(math.log(2)),
            arithmetic("div",arithmetic("sub",get(var("event"),"/pitch"),get(pitch,"/referencePitch")),get(pitch,"/semitonesPerOctave"))))),
        amplitude=get(var("event"),"/velocity"),articulation=get(var("event"),"/articulation"),causes=const([]),
        harmonic_role=get(var("event"),"/role"),gesture=get(var("event"),"/articulation"),nativeArtistEvent=var("event")))
    sections=map_(get(score,"/sections"),"section",record(
        id=call("identity",const(namespace),get(score,"/seed"),record(source=get(native,"/source"),section=var("section"),ordinal=var("index"))),
        start=call("artist.seconds",integer("mul",integer("mul",get(var("section"),"/startBar"),get(score,"/metre/beatsPerBar")),get(clock,"/ticksPerBeat")),clock),
        duration=call("artist.seconds",integer("mul",integer("mul",get(var("section"),"/bars"),get(score,"/metre/beatsPerBar")),get(clock,"/ticksPerBeat")),clock),
        purpose=get(var("section"),"/state"),meter_numerator=integer("mul",get(score,"/metre/beatsPerBar"),at(get(clock,"/beatUnit"),const(0))),meter_denominator=at(get(clock,"/beatUnit"),const(1)),
        tempo_bpm=get(clock,"/tempoBeatsPerMinute"),tonal_context=get(score,"/era"),motif_relations=const([]),nativeArtistSection=var("section")))
    functions["artist.realize-score"]=function(["native","proposal"],bind([
        ("clock_valid",require({"op":"and","items":[compare("gt",get(clock,"/tempoBeatsPerMinute"),const(0)),compare("gt",get(clock,"/ticksPerBeat"),const(0)),
            compare("eq",get(clock,"/ticksPerBeat"),get(score,"/ticksPerBeat")),compare("gt",at(get(clock,"/beatUnit"),const(0)),const(0)),compare("gt",at(get(clock,"/beatUnit"),const(1)),const(0)),
            compare("eq",get(clock,"/beatUnit"),get(score,"/metre/beatUnit")),
            compare("gt",get(pitch,"/referenceFrequencyHz"),const(0)),compare("gt",get(pitch,"/semitonesPerOctave"),const(0))]},const(True),"explicit-Artist-clock-and-tuning")),
        ("roles",{"op":"unique","value":concat(map_(get(score,"/events"),"event",get(var("event"),"/role")),
            map_(get(score,"/arrangement/voices"),"voice",get(var("voice"),"/role")))}),
        ("source_operators",get(score,"/arrangement/sourceOperators",{})),
        ("owned_roles",require({"op":"and","items":[compare("eq",length(keys(var("source_operators"))),length(var("roles"))),
            all_(var("roles"),"role",compare("in",var("role"),keys(var("source_operators"))))]},const(True),"every-Artist-source-needs-its-admitted-owned-operation")),
        ("sources",get(var("proposal"),"/sources")),
        ("source_roles",map_(var("sources"),"source",get(var("source"),"/id"))),
        ("all_roles",require(all_(var("roles"),"role",compare("in",var("role"),var("source_roles"))),const(True),"Artist-native-role-needs-actual-owned-source-realization")),
        ("retained_events",original_events),
        ("sections",sections),
        ("form_end",{"op":"fold","value":var("sections"),"itemName":"section","initial":const({"numerator":0,"denominator":1}),
            "body":time_add(get(var("section"),"/start"),get(var("section"),"/duration"))}),
        ("form_clock",{"op":"rational","value":var("form_end"),"scale":const(plan["sample_rate"])}),
        ("tail_clock",{"op":"rational","value":get(clock,"/renderTailSeconds"),"scale":const(plan["sample_rate"])}),
        ("tail_samples",integer("div",integer("add",get(var("tail_clock"),"/numerator"),integer("sub",get(var("tail_clock"),"/denominator"),const(1))),get(var("tail_clock"),"/denominator"))),
        ("form_samples",require({"op":"and","items":[compare("eq",get(var("form_clock"),"/denominator"),const(1)),compare("gt",get(var("form_clock"),"/numerator"),const(0)),
            compare("ge",get(var("tail_clock"),"/numerator"),const(0))]},get(var("form_clock"),"/numerator"),"actual-Artist-form-and-tail-clock")),
        ("sample_count",require(compare("le",integer("add",var("form_samples"),var("tail_samples")),const(plan["maximum_output_samples"])),
            integer("add",var("form_samples"),var("tail_samples")),"complete-Artist-source-tail-resource-admission")),
        ("source_roles",filter_(get(var("proposal"),"/sources"),"source",compare("in",get(var("source"),"/id"),var("roles")))),
    ],merge(var("proposal"),record(events=var("retained_events"),sources=var("source_roles"),sections=var("sections"),
        renderExtent=record(sampleRate=const(plan["sample_rate"]),formSamples=var("form_samples"),tailSamples=var("tail_samples"),sampleCount=var("sample_count"),tailAuthority=clock),
        nativeArtistAuthority=native,artistVocalRoles=const([]),protectedArtistEventIds=map_(var("retained_events"),"event",get(var("event"),"/id")),
        signalGraph=branch(compare("eq",get(score,"/signalChains/graph",None),const(None)),get(var("proposal"),"/signalGraph",None),get(score,"/signalChains/graph")),
        canonicalAuthorityChanged=const(False),receiverAdaptation=const(False)))))
    return functions


def sound_program(namespace,plan,operations):
    from .construction_native import native_functions, condition_bindings
    from .sound_artist_vocal_native import artist_vocal_functions
    from .sound_voice_native import binding_functions
    entries={key:operations[name] for key,name in plan["entries"].items()}
    required={"context","structure","score_tokens","structure_context","flow","codec","export","export_flac","mix","master","gain","filter","convolve","resample","impulse_decode","signal_graph"}
    if not required<=entries.keys():raise OwnedFault("incomplete_plan","Sound requires actual owned score, stem and analytic production closures")
    if type(plan["channels"]) is not int or not 1<=plan["channels"]<=8:
        raise OwnedFault("incompatible_plan","Sound source profile needs an admitted 1–8 channel conventional output domain")
    functions={**uuid_functions(),**value_functions(),**resource_functions(),**structural_functions(plan),**sound_mode_functions(),
        **artist_functions(namespace,plan),**native_functions(namespace,plan,entries),**binding_functions(),**artist_vocal_functions()}
    from .acoustics_native import acoustic_functions
    functions.update(acoustic_functions(namespace,plan,entries))
    zero_state=array(map_({"op":"range","start":const(0),"end":get(var("state"),"/signal/shape/1")},"channel",const(0.)),
        map_({"op":"range","start":const(0),"end":get(var("state"),"/signal/shape/1")},"channel",const(0.)))
    impulse_source=get(var("effect"),"/impulse")
    impulse_track=get(impulse_source,"/track",None)
    impulse_limit=plan.get("impulse_source_limit")
    legacy_impulse=bind([
        ("raw",call("read_resource",impulse_source) if impulse_limit is None else
               call("read_resource_bounded",impulse_source,const(impulse_limit))),
    ],get(native_invocation(namespace,entries["impulse_decode"],
        record(bytes=get(var("raw"),"/bytes"),track=impulse_track)),"/result"))
    # A positive native admission cannot fall back on any hash, input,
    # cancellation or sample failure. Legacy profiles/layouts keep their
    # already signed conventional codec and resampling path.
    impulse_decode=legacy_impulse if impulse_limit is None else bind([
        ("bounded",complete_audio_request(impulse_source,impulse_track,plan["source_audio_limits"],impulse_limit,
             standard_wave_impulse=True)),
    ],branch(compare("eq",get(var("bounded"),"/rangeBackedImpulse"),const(True)),var("bounded"),legacy_impulse))
    functions["effect"]=function(["state","effect"],branch(compare("eq",get(var("effect"),"/operation"),const("gain")),
        get(native_invocation(namespace,entries["gain"],record(signal=get(var("state"),"/signal"),sampleRate=const(plan["sample_rate"]),gain=get(var("effect"),"/gain"))),"/result"),
        branch(compare("eq",get(var("effect"),"/operation"),const("biquad")),
        get(native_invocation(namespace,entries["filter"],record(signal=get(var("state"),"/signal"),sampleRate=const(plan["sample_rate"]),
            coefficients=get(var("effect"),"/coefficients"),state=branch(compare("eq",get(var("effect"),"/state",None),const(None)),zero_state,get(var("effect"),"/state")))),"/result"),
        require(compare("eq",get(var("effect"),"/operation"),const("convolution")),bind([
            ("decoded",impulse_decode),
            ("impulse",branch(compare("eq",get(var("decoded"),"/sampleRate"),const(plan["sample_rate"])),get(var("decoded"),"/audio"),
                get(native_invocation(namespace,entries["resample"],record(signal=get(var("decoded"),"/audio"),sourceRate=get(var("decoded"),"/sampleRate"),sampleRate=const(plan["sample_rate"]))),"/result/signal"))),
        ],get(native_invocation(namespace,entries["convolve"],record(signal=get(var("state"),"/signal"),impulse=var("impulse"),sampleRate=const(plan["sample_rate"]))),"/result")),"admitted-native-signal-effect"))))
    roles=map_(get(var("score"),"/sources"),"source",get(var("source"),"/id"))
    functions["processing.roles"]=function(["score","processing"],require(all_(keys(var("processing")),"role",compare("in",var("role"),roles)),var("processing"),"signal-processing-belongs-to-an-actual-source-role"))
    functions["artist.processing"]=function(["native","score","additional"],bind([
        ("chains",get(var("native"),"/score/signalChains")),
        ("identity",require({"op":"and","items":[compare("eq",get(var("chains"),"/schema"),const("asterion.signal-chains/1")),
            compare("eq",get(var("chains"),"/sampleRate"),const(plan["sample_rate"]))]},const(True),"native-artist-processing-clock-and-representation")),
        ("original",call("processing.roles",var("score"),get(var("chains"),"/roles"))),
        ("additional",call("processing.roles",var("score"),var("additional"))),
    ],object_(get(var("score"),"/sources"),"source",get(var("source"),"/id"),concat(
        branch(compare("in",get(var("source"),"/id"),keys(var("original"))),at(var("original"),get(var("source"),"/id")),const([])),
        branch(compare("in",get(var("source"),"/id"),keys(var("additional"))),at(var("additional"),get(var("source"),"/id")),const([]))))))
    source_binding=var("binding")
    external={"op":"native.invoke","request":scoped_request(source_binding,operation=get(source_binding,"/operation"),
        lease=get(source_binding,"/lease"),lease_epoch=get(source_binding,"/lease_epoch"),generation=get(source_binding,"/generation"),
        inputs={"op":"object","entries":array(array(get(source_binding,"/performanceRole"),record(score=var("native_score"),realization=var("score"),source=var("source"),
            sampleRate=const(plan["sample_rate"]),sampleCount=call("score_samples",var("score")),seed=var("seed"),
            receiverRevision=get(source_binding,"/revision"),voiceIdentity=get(source_binding,"/voiceIdentity",None),deterministic=get(source_binding,"/deterministic",False))))})}
    functions["artist.source"]=function(["binding","native_score","score","source","seed"],bind([
        ("response",external),("waveform",at(get(var("response"),"/result"),get(source_binding,"/signalRole"))),
        ("clock",require({"op":"and","items":[compare("eq",get(var("waveform"),"/sampleRate"),const(plan["sample_rate"])),
            compare("eq",get(var("waveform"),"/clock/sampleRate"),const(plan["sample_rate"])),compare("eq",get(var("waveform"),"/clock/sampleCount"),call("score_samples",var("score"))),
            compare("eq",length(get(var("waveform"),"/signal/shape")),const(3)),compare("eq",get(var("waveform"),"/signal/shape/0"),const(1)),
            compare("in",get(var("waveform"),"/signal/shape/1"),const(list(range(1,9)))),compare("eq",get(var("waveform"),"/signal/shape/2"),call("score_samples",var("score"))) ]},const(True),"actual-independent-Artist-waveform-clock")),
    ],record(signal=get(var("waveform"),"/signal"),latent=const(None),tokens=const(None),sourceBinding=source_binding,ownedWaveform=var("waveform"),sourceResponse=var("response"))))
    field_inputs=record(state=var("initial"),native=get(var("condition"),"/context"),native_mask=get(var("condition"),"/mask"),time=const({"shape":[1],"values":[0]}))
    field=get(native_invocation(namespace,entries["flow"],field_inputs),"/result/outputs/state")
    if {"flow_source","source_codec"}<=entries.keys():
        field=branch(compare("eq",var("continuation"),const(None)),field,bind([
            ("source_latent",branch(compare("ne",get(var("continuation"),"/sourceLatent",None),const(None)),
                get(var("continuation"),"/sourceLatent"),
                get(native_invocation(namespace,entries["source_codec"],record(media=get(var("continuation"),"/source"))),"/result/outputs/latent"))),
        ],get(native_invocation(namespace,entries["flow_source"],merge(field_inputs,record(source=var("source_latent")))),"/result/outputs/state")))
    generated=bind([
        ("tokens",get(native_invocation(namespace,entries["score_tokens"],record(captured=record(score=var("score"),source=get(var("source"),"/id")))),"/result/tokens")),
        ("condition",get(native_invocation(namespace,entries["structure_context"],record(tokens=var("tokens"),native=var("context"),native_mask=var("mask"))),"/result/outputs")),
        ("initial",{"op":"random","seed":record(seed=var("seed"),source=get(var("source"),"/id")),"stream":"owned-sound-source","shape":const(plan["latent_shape"]),"distribution":"normal"}),
        ("latent",field),
        ("signal",call("sound.crop",get(native_invocation(namespace,entries["codec"],record(latent=var("latent"))),"/result/outputs/media"),call("score_samples",var("score")))),
    ],record(signal=var("signal"),latent=var("latent"),tokens=var("tokens"),sourceBinding=const(None)))
    original = get(var("realized"),"/signal")
    excitation = get(var("source"),"/excitation",None)
    response = const(None)
    if "event_excitation" in entries and plan.get("kind") != "native-long-sound-task":
        # A bound Artist, Voice or independently selected recording already
        # owns its source. Only an original unbound E05 source selects this law.
        active = {"op":"and","items":[compare("eq",var("binding"),const(None)),
            compare("eq",var("continuation"),const(None)),compare("ne",excitation,const(None))]}
        notes = filter_(get(var("score"),"/events"),"strike",
            compare("eq",get(var("strike"),"/source"),get(var("source"),"/id")))
        response = branch(active,get(native_invocation(namespace,entries["event_excitation"],record(
            signal=original,sampleRate=const(plan["sample_rate"]),events=notes,law=excitation)),"/result"),const(None))
    driven = branch(compare("eq",var("excitation"),const(None)),original,get(var("excitation"),"/signal"))
    functions["render_source"]=function(["source","score","context","mask","seed","processing","native_score","source_bindings","continuation"],bind([
        ("binding",branch(compare("in",get(var("source"),"/id"),keys(var("source_bindings"))),at(var("source_bindings"),get(var("source"),"/id")),const(None))),
        ("realized",branch(compare("eq",var("binding"),const(None)),generated,call("artist.source",var("binding"),var("native_score"),var("score"),var("source"),var("seed")))),
        ("excitation",response),
        ("acoustic",get(var("source"),"/acoustic",None)),
        ("physical",branch({"op":"or","items":[compare("eq",var("acoustic"),const(None)),get(var("continuation"),"/deferPhysical",False)]},
            record(signal=driven,state=const(None),measurement=const(None)),
            call("acoustic.realize",call("acoustic.extend",call("acoustic.force-window",driven,const(0),
                branch(compare("eq",get(var("score"),"/renderExtent",None),const(None)),call("score_samples",var("score")),get(var("score"),"/renderExtent/formSamples"))),
                branch(compare("gt",get(var("acoustic"),"/tailSamples"),get(var("score"),"/renderExtent/tailSamples",0)),
                    integer("sub",get(var("acoustic"),"/tailSamples"),get(var("score"),"/renderExtent/tailSamples",0)),const(0))),var("acoustic"),const(None),const(0)))),
        ("realized",merge(var("realized"),record(excitation=var("excitation"),physicalConstruction=var("acoustic"),physicalState=get(var("physical"),"/state"),physicalMeasurement=get(var("physical"),"/measurement")))),
        ("signal",get(var("physical"),"/signal")),
        ("effects",branch(compare("in",get(var("source"),"/id"),keys(var("processing"))),at(var("processing"),get(var("source"),"/id")),const([]))),
        ("processed",{"op":"fold","value":var("effects"),"itemName":"effect","initial":record(signal=var("signal"),state=const(None),measurement=const(None),history=const([])),
            "body":bind([("result",call("effect",var("acc"),var("effect")))],merge(var("result"),record(history=concat(get(var("acc"),"/history"),
                array(record(effect=var("effect"),state=get(var("result"),"/state"),measurement=get(var("result"),"/measurement")))))))}),
    ],record(id=get(var("source"),"/id"),source=var("source"),signal=get(var("processed"),"/signal"),originalSignal=var("signal"),
        latent=get(var("realized"),"/latent"),tokens=get(var("realized"),"/tokens"),nativeSource=var("realized"),effects=var("effects"),processingState=get(var("processed"),"/state"),
        processingMeasurement=get(var("processed"),"/measurement"),processingHistory=get(var("processed"),"/history"))))
    factor=1
    left=arithmetic("mul",const(factor),arithmetic("cos",arithmetic("mul",arithmetic("add",get(var("source"),"/pan"),const(1)),const(math.pi/4))))
    right=arithmetic("mul",const(factor),arithmetic("sin",arithmetic("mul",arithmetic("add",get(var("source"),"/pan"),const(1)),const(math.pi/4))))
    matrix=branch(compare("eq",get(var("stem"),"/signal/shape/1"),const(2)),
        array(array(arithmetic("mul",const(math.sqrt(2)),left),const(0)),array(const(0),arithmetic("mul",const(math.sqrt(2)),right))),array(array(left),array(right)))
    functions["mix_source"]=function(["stem"],bind([("source",get(var("stem"),"/source"))],require(
        compare("in",get(var("stem"),"/signal/shape/1"),const([1,2])),
        record(id=get(var("stem"),"/id"),signal=get(var("stem"),"/signal"),startSample=const(0),gain=get(var("source"),"/gain"),matrix=matrix),
        "multichannel-sources-require-explicit-file-owned-routing")))
    functions["signal-graph.stem"]=function(["stem"],record(id=get(var("stem"),"/id"),signal=get(var("stem"),"/signal"),
        gain=get(var("stem"),"/source/gain")))
    if plan.get("kind")=="native-long-sound-task":
        from .sound_continuation_native import sound_task_program
        return sound_task_program(namespace,plan,entries,functions)
    from .sound_harmony_native import harmony_functions
    functions.update(harmony_functions())
    if "reference_window" in entries:
        from .sound_reference_native import reference_functions
        functions.update(reference_functions(namespace,plan,entries))
    if "music_fingerprint_verify" in entries:
        from .music_originality_native import report_functions
        functions.update(report_functions(namespace,entries["music_fingerprint_verify"],plan["sample_rate"]))
    graph_call=get(native_invocation(namespace,entries["signal_graph"],record(stems=map_(var("stems"),"stem",call("signal-graph.stem",var("stem"))),
        graph=var("signal_graph"),minimumSamples=var("output_samples"),sampleRate=const(plan["sample_rate"]))),"/result")
    if "signal_graph_block" in entries:
        graph_call=branch(compare("eq",get(var("signal_graph"),"/schema"),const("asterion.signal-graph/2")),
            get(native_invocation(namespace,entries["signal_graph_block"],record(stems=map_(var("stems"),"stem",call("signal-graph.stem",var("stem"))),
                graph=var("signal_graph"),samples=integer("add",var("output_samples"),get(var("signal_graph"),"/tailSamples")),
                sampleRate=const(plan["sample_rate"]),sampleOffset=const(0),state=const(None))),"/result"),graph_call)
    inputs={"op":"input","path":""}
    from .sound_reference_native import selected_references
    references=var("references")
    has_reference=compare("eq",length(references),const(1))
    reference_role=get(inputs,"/referenceRole",None)
    reference=var("reference")
    captured=record(instruction=get(inputs,"/instruction"),voiceRequested=compare("ne",var("voice_provider"),const(None)))
    captures=branch(has_reference,merge(captured,record(originalSoundReference=const(True),referenceRole=reference_role)),captured)
    candidate_score=get(var("candidate"),"/value")
    candidate_mode=call("sound.mode-matches",candidate_score,var("sound_mode"))
    candidate_reference=(call("sound.reference-admissible",candidate_score,has_reference,reference_role)
        if "reference_window" in entries else const(True))
    admitted_scores=filter_(get(var("decoded"),"/values"),"candidate",
        {"op":"and","items":[candidate_mode,candidate_reference]})
    onset=[
        ("references",selected_references(inputs)),
        ("reference_admission",require({"op":"or","items":[const("reference_window" in entries),
            compare("eq",length(references),const(0))]},const(True),"source-conditioned-Sound-profile-required")),
        ("sound_mode",call("sound.mode",get(inputs,"/soundMode",None))),
        ("voice_provider",branch(compare("eq",get(inputs,"/voiceProvider",None),const(None)),get(inputs,"/producer",None),get(inputs,"/voiceProvider"))),
        ("encoded",get(native_invocation(namespace,entries["context"],record(captured_context=branch(compare("eq",var("sound_mode"),const("auto")),
            captures,merge(captures,record(soundMode=var("sound_mode")))))),"/result")),
        *condition_bindings(record(nativeConstruction=get(inputs,"/nativeScore",None))),
        ("native_score",get(inputs,"/nativeScore",None)),
        ("artist_score",branch(compare("eq",var("native_score"),const(None)),const(False),compare("in",const("ticksPerBeat"),keys(get(var("native_score"),"/score"))))),
        ("decoded",branch({"op":"or","items":[compare("eq",var("native_score"),const(None)),var("artist_score")]},
            get(native_invocation(namespace,entries["structure"],record(context_tensor=get(var("encoded"),"/context"),context_mask=get(var("encoded"),"/mask"))),"/result"),const(None))),
        ("decoded",branch({"op":"or","items":[compare("eq",var("decoded"),const(None)),var("artist_score")]},
            var("decoded"),merge(var("decoded"),record(values=admitted_scores)))),
        ("selected",branch({"op":"or","items":[compare("eq",var("native_score"),const(None)),var("artist_score")]},
            call("choose",var("decoded"),get(inputs,"/seed"),get(inputs,"/deterministic",False)),
            record(value=get(var("native_score"),"/score"),tokens=const(None),origin=const("direct-independent-native-score")))),
        ("score",call("score_clock",branch(var("artist_score"),call("artist.realize-score",var("native_score"),get(var("selected"),"/value")),get(var("selected"),"/value")))),
        ("voice_plan",get(var("score"),"/voiceLeading",None)),
        ("score",branch({"op":"or","items":[compare("eq",var("decoded"),const(None)),
            compare("eq",var("voice_plan"),const(None))]},var("score"),
            call("score_clock",call("sound.voices.arrange",var("score"),var("voice_plan"),var("artist_score"))))),
        ("lyrics",get(inputs,"/voiceLyrics",[])),
        ("lyrics_scope",require({"op":"or","items":[var("artist_score"),compare("eq",var("lyrics"),const([]))]},const(True),"Artist-lyrics-require-direct-Artist-score")),
        ("score",call("sound.artist-lyrics",var("score"),var("native_score"),var("lyrics"),var("voice_provider"))),
        ("mode_admission",require(call("sound.mode-matches",var("score"),var("sound_mode")),const(True),"native-sound-score-conflicts-with-selected-mode")),
        ("processing",branch(var("artist_score"),call("artist.processing",var("native_score"),var("score"),get(inputs,"/processing",{})),call("processing.roles",var("score"),get(inputs,"/processing",{})))),
        ("source_bindings",branch(var("artist_score"),call("sound.artist-source-operators",var("score"),
            get(var("native_score"),"/score/arrangement/sourceOperators",{})),const({}))),
        ("source_bindings",call("sound.source-bindings",var("score"),var("source_bindings"),var("voice_provider"))),
        ("source_bindings",call("processing.roles",var("score"),var("source_bindings"))),
        ("reference",branch(has_reference,call("sound.reference-latent",at(references,const(0)),var("score"),reference_role,
            var("source_bindings"),get(inputs,"/referenceWindow",None)),const(None)) if "reference_window" in entries else const(None)),
        ("stems",map_(get(var("score"),"/sources"),"source",call("render_source",var("source"),var("score"),get(var("encoded"),"/context"),
            get(var("encoded"),"/mask"),get(inputs,"/seed"),var("processing"),var("native_score"),var("source_bindings"),
            branch(compare("eq",get(var("source"),"/id"),get(reference,"/sourceRole",None)),reference,const(None))))),
        ("render_scope",record(context=get(var("encoded"),"/context"),mask=get(var("encoded"),"/mask"),
            seed=get(inputs,"/seed"),processing=var("processing"),sourceBindings=var("source_bindings"),reference=reference)),
        ("mix_edit",const(None)),
    ]
    if plan.get("native_stem_correction"):
        from .sound_remix_native import bindings,event_bindings,region_bindings,functions as remix_functions
        functions.update(remix_functions(namespace,plan))
        edit_kind=plan["native_stem_correction"]
        if edit_kind=="region":onset=region_bindings(namespace,plan,inputs,entries["splice_sound_region"])
        elif edit_kind=="event":onset=event_bindings(inputs)
        else:onset=bindings(inputs)
    values=onset+[
        ("output_samples",{"op":"fold","value":var("stems"),"itemName":"stem","initial":call("score_samples",var("score")),
            "body":branch(compare("gt",get(var("stem"),"/signal/shape/2"),var("acc")),get(var("stem"),"/signal/shape/2"),var("acc"))}),
        ("output_samples",require(compare("le",var("output_samples"),const(plan["maximum_output_samples"])),var("output_samples"),"complete-acoustic-tail-resource-admission")),
        ("signal_graph",get(var("score"),"/signalGraph",None)),
        ("mix",branch(compare("eq",var("signal_graph"),const(None)),
            get(native_invocation(namespace,entries["mix"],record(stems=map_(var("stems"),"stem",call("mix_source",var("stem"))),
                samples=var("output_samples"),sampleRate=const(plan["sample_rate"]),channels=const(2))),"/result"),
            graph_call)),
        ("output_samples",get(var("mix"),"/signal/shape/2")),
        ("master",get(native_invocation(namespace,entries["master"],record(signal=get(var("mix"),"/signal"),sampleRate=const(plan["sample_rate"]),ceiling=const(plan["master_ceiling"]),
            references=map_(var("stems"),"stem",get(var("stem"),"/signal")))),"/result")),
        ("sample_originality",bind([
            ("fingerprints",filter_(get(var("native_score"),"/score/sourceFingerprints",[]),"fingerprint",
                compare("ne",get(var("fingerprint"),"/kind"),const("score")))),
            ("bound_fingerprints",require(compare("eq",var("fingerprints"),
                get(var("native_score"),"/score/arrangement/originality/acousticFingerprints",[])),
                var("fingerprints"),"exact-retained-Artist-acoustic-fingerprint-scope")),
            ("bound_fingerprints",{"op":"unique","value":concat(const(plan.get("sound_fingerprints",[])),var("bound_fingerprints"))}),
            ("fingerprint_ids",map_(var("bound_fingerprints"),"fingerprint",get(var("fingerprint"),"/id"))),
            ("distinct_fingerprints",require(compare("eq",length(var("fingerprint_ids")),length({"op":"unique","value":var("fingerprint_ids")})),
                const(True),"conflicting-protected-Sound-and-Artist-fingerprint-authority"))],
            call("sound.sample-originality",var("bound_fingerprints"),branch(
                compare("gt",length(filter_(var("bound_fingerprints"),"fingerprint", compare("eq",get(var("fingerprint"),"/kind"),const("sample-fingerprint")))),const(0)),
                concat(array(record(id=const("mastered-mix"),signal=get(var("master"),"/signal"))),
                    map_(var("stems"),"stem",record(id=get(var("stem"),"/id"),signal=get(var("stem"),"/signal")))),const([]))))
            if "music_fingerprint_verify" in entries else record(state=const("not-enrolled"),perceptualOriginality=const("unverified"))),
        ("encoded_output",get(native_invocation(namespace,entries["export"],record(media=get(var("master"),"/signal"))),"/result")),
        ("encoded_flac",get(native_invocation(namespace,entries["export_flac"],record(media=get(var("master"),"/signal"))),"/result")),
        ("stem_records",map_(var("stems"),"stem",bind([
            ("gained",get(native_invocation(namespace,entries["gain"],record(signal=get(var("stem"),"/signal"),sampleRate=const(plan["sample_rate"]),gain=get(var("master"),"/measurement/masterGain"))),"/result/signal")),
            ("encoded_stem",get(native_invocation(namespace,entries["export"],record(media=var("gained"))),"/result")),
            ("object",call("identity",const(namespace),get(inputs,"/seed"),record(operation=const(plan["operation"]),revision=get(inputs,"/revision"),input=inputs,source=get(var("stem"),"/id"),role=const("stem")))),
            ("resource",call("identity",const(namespace),get(inputs,"/seed"),record(operation=const(plan["operation"]),revision=get(inputs,"/revision"),input=inputs,source=get(var("stem"),"/id"),role=const("stem-resource")))),
        ],record(object=var("object"),resource=var("resource"),stem=merge(var("stem"),record(encoded=var("encoded_stem"),exportGain=get(var("master"),"/measurement/masterGain"))))))),
    ]
    retained=record(schema=const("asterion.retained-e05-stems/1"),score=var("score"),soundMode=var("sound_mode"),scoreTokens=get(var("selected"),"/tokens"),stems=var("stems"),mix=get(var("mix"),"/signal"),
        audio=get(var("master"),"/signal"),nativeScore=var("native_score"),voiceProvider=var("voice_provider"),nativeConditioning=get(var("construction_context"),"/retained"),
        mixEdit=var("mix_edit"),renderScope=var("render_scope"),
        signalGraph=var("signal_graph"),signalGraphState=get(var("mix"),"/state"),signalGraphReceipt=get(var("mix"),"/measurement"),mastering=get(var("master"),"/measurement"),
        sampleOriginality=var("sample_originality"),seed=get(inputs,"/seed"),ownedOperations=const(entries),empiricalAcceptance=const("pending"))
    output=native_result("E05",namespace,plan,payload=record(sampleRate=const(plan["sample_rate"]),samples=var("output_samples"),channels=get(var("master"),"/signal/shape/1"),
        channelLayout=branch(compare("eq",var("signal_graph"),const(None)),const(["FL","FR"]),get(var("signal_graph"),"/channelLayout")),
        score=var("score"),nativeScore=var("native_score"),sameTimeOrigin=const(True),mixEdit=var("mix_edit"),sampleOriginality=var("sample_originality"),
        stems=map_(var("stem_records"),"row",record(object=get(var("row"),"/object"),id=get(var("row"),"/stem/id")))),
        construction=retained,encoded=var("encoded_output"),format_="wav",medium="media:audio",alternate_exports=(("flac",var("encoded_flac")),))
    body=bind(values,bind([("result",output)],merge(var("result"),record(
        artifacts=concat(get(var("result"),"/artifacts"),map_(var("stem_records"),"row",record(id=get(var("row"),"/resource"),
            bytes=get(var("row"),"/stem/encoded/bytes"),mime=get(var("row"),"/stem/encoded/mime"),sha256=get(var("row"),"/stem/encoded/sha256"),
            filename=concat(const("Asterion-stem-"),get(var("row"),"/stem/id"),const(".wav")),construction=get(var("result"),"/construction")))),
        objects=concat(get(var("result"),"/objects"),map_(var("stem_records"),"row",record(id=get(var("row"),"/object"),kind=const("Object"),type=const("media:audio"),
            payload=record(title=get(var("row"),"/stem/id"),resource=get(var("row"),"/resource"),mime=const("audio/wav"),sampleRate=const(plan["sample_rate"]),
                nativeScore=var("native_score"),sourceRole=get(var("row"),"/stem/id"),score=var("score"),
                construction=get(var("result"),"/construction"),exports=array(record(format=const("wav"),resource=get(var("row"),"/resource"),filename=const("Asterion-stem.wav")))))))))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
