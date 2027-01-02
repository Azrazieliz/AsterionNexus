"""File-owned native speech/singing planning, alignment and vocal realization."""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .audio_window_native import complete_audio_request
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, map_, concat, merge, require, function
from .production_native import length, arithmetic, integer, native_invocation, native_result, uuid_functions, value_functions, resource_functions, scoped_request
from .construction_native import and_, or_, fold, range_, flat, kind_is


def filter_(values, name, condition):
    return {"op": "filter", "value": values, "itemName": name, "body": condition}


def all_(values, name, condition):
    return compare("eq", length(filter_(values, name, {"op": "not", "value": condition})), const(0))


def keys(value):
    return {"op": "keys", "value": value}


def clock(value):
    return {"op": "rational", "value": value}


def add_time(value, offset):
    return {"op": "rational", "value": value, "offset": offset}


def pad(values, capacity, default):
    return map_(range_(const(capacity)), "paddingIndex", branch(compare("lt", var("paddingIndex"), length(values)),
        at(values, var("paddingIndex")), const(default)))


def vector(values, capacity, default=0.0):
    return record(shape=const([1, capacity]), values=pad(values, capacity, default))


def tensor_functions(plan):
    capacity, channels, maximum = plan["phone_capacity"], plan["channels"], plan["samples"]
    functions = {}
    samples = get(var("signal"), "/shape/2")
    channels_value = get(var("signal"), "/shape/1")
    original = get(var("signal"), "/values")
    row = map_(range_(var("count")), "sample", at(original, integer("add", integer("mul", var("channel"), samples), var("sample"))))
    functions["voice.crop"] = function(["signal", "count"], require(and_(compare("gt", var("count"), const(0)), compare("le", var("count"), samples)),
        record(shape=array(const(1), channels_value, var("count")), values=flat(map_(range_(channels_value), "channel", row))), "voice-complete-output-clock"))
    source_channel = branch(compare("eq", channels_value, const(1)), const(0), var("channel"))
    padded_row = map_(range_(const(maximum)), "sample", branch(compare("lt", var("sample"), samples),
        at(original, integer("add", integer("mul", source_channel, samples), var("sample"))), const(0.0)))
    functions["voice.pad-source"] = function(["signal"], require(and_(compare("le", samples, const(maximum)),
        or_(compare("eq", channels_value, const(1)), compare("eq", channels_value, const(channels)))),
        record(shape=const([1, channels, maximum]), values=flat(map_(range_(const(channels)), "channel", padded_row))), "voice-source-resource-or-channel-profile"))
    functions["voice.sample"] = function(["time"], bind([
        ("time", clock(var("time"))),
        ("numerator", integer("mul", get(var("time"), "/numerator"), const(plan["sample_rate"]))),
    ], require(compare("eq", integer("rem", var("numerator"), get(var("time"), "/denominator")), const(0)),
        integer("div", var("numerator"), get(var("time"), "/denominator")), "exact-vocal-sample-clock")))
    functions["voice.sum"] = function(["values"], fold(var("values"), "number", const(0.0), arithmetic("add", var("acc"), var("number"))))
    functions["voice.pad-performance"] = function(["rows", "key", "default"], record(shape=const([1, capacity]),
        values=map_(range_(const(capacity)), "i", branch(compare("lt", var("i"), length(var("rows"))),
            at(at(var("rows"), var("i")), var("key")), var("default")))))
    return functions


def ctc_functions(plan):
    """Reuse the actual owned logit tensor without copying it per CTC cell."""
    return {"voice.ctc":function(["logits","phones","samples"],{
        "op":"signal.align-vocal-phones","request":record(logits=var("logits"),phones=var("phones"),samples=var("samples"),
            sourceFeatureFactor=const(plan["source_feature_factor"]),sampleRate=const(plan["sample_rate"]))})}


def singing_functions(plan):
    functions = {}
    score, pronunciation = var("score"), var("pronunciation")
    notes, units = get(score, "/notes"), get(pronunciation, "/units")
    rate = const(plan["sample_rate"])
    defined_control = get(var("note"), "/pitch_control", {})
    vibrato_rate = get(var("control"), "/vibratoRateHz", 0.0)
    depth = get(var("control"), "/vibratoDepthCents", 0.0)
    legato = get(var("control"), "/legatoSamples", 0)
    center = get(var("note"), "/frequency_hz")
    functions["voice.note-pitch-control"] = function(["note", "span"], bind([
        ("control", require(kind_is(defined_control, "object"), defined_control, "typed-note-pitch-control")),
    ], require(and_(all_(keys(var("control")), "field", compare("in", var("field"),
        const(["vibratoRateHz", "vibratoDepthCents", "legatoSamples"]))),
        compare("ge", vibrato_rate, const(0)), compare("lt", vibrato_rate, arithmetic("div", rate, const(8))),
        compare("ge", depth, const(0)), compare("le", depth, const(1200)), compare("eq", compare("eq", depth, const(0)), compare("eq", vibrato_rate, const(0))),
        kind_is(legato, "integer"), compare("ge", legato, const(0)), compare("lt", legato, var("span")),
        compare("lt", arithmetic("mul", center, arithmetic("pow", const(2), arithmetic("div", depth, const(1200)))), arithmetic("div", rate, const(2)))),
        record(vibratoRateHz=vibrato_rate, vibratoDepthCents=depth, legatoSamples=legato), "sung-pitch-control-domain")))
    functions["voice.validate-score"] = function(["score", "text"], bind([
        ("release_scope", require(or_(compare("eq", get(score,"/releaseEdit",None),const(None)),
            and_(const(bool(plan.get("singing_alignment_policy"))),compare("eq",get(score,"/kind"),const("singing")))),
            const(True), "release-edit-needs-the-owned-sung-duration-solver")),
        ("ids", map_(notes, "note", get(var("note"), "/id"))),
        ("unique", require(compare("eq", length(var("ids")), length({"op": "unique", "value": var("ids")})), const(True), "unique-vocal-note-identities")),
        ("end", fold(notes, "note", const(0), bind([
            ("start", call("voice.sample", get(var("note"), "/start"))),
            ("end", call("voice.sample", add_time(get(var("note"), "/start"), get(var("note"), "/duration")))),
            ("control", call("voice.note-pitch-control", var("note"), integer("sub", var("end"), var("start")))),
        ], require(and_(compare("ge", var("start"), var("acc")), compare("gt", var("end"), var("start")),
            compare("le", var("end"), const(plan["samples"])), compare("ge", get(var("note"), "/text_start"), const(0)),
            compare("lt", get(var("note"), "/text_start"), get(var("note"), "/text_end")),
            compare("le", get(var("note"), "/text_end"), length(var("text"))),
            compare("gt", get(var("note"), "/frequency_hz"), const(0)), compare("lt", get(var("note"), "/frequency_hz"), const(plan["sample_rate"] / 2))),
            var("end"), "actual-sung-note-clock-pitch-and-lyrics")))),
    ], require(branch(compare("eq", get(score, "/kind"), const("speech")), compare("eq", length(notes), const(0)),
               and_(compare("eq", get(score, "/kind"), const("singing")), compare("gt", length(notes), const(0)))), score, "vocal-performance-mode")))
    item_schema = record(type=const("object"), properties=record(
        phone_index=record(type=const("integer"), minimum=const(0), maximum=integer("sub", length(units), const(1)), maxDigits=const(20)),
        note_id=record(enum=map_(notes, "note", get(var("note"), "/id"))),
        weight=const({"type": "number", "minimum": 1e-12, "maxDigits": 20})),
        required=const(["phone_index", "note_id", "weight"]), additionalProperties=const(False))
    functions["voice.singing-schema"] = function(["score", "pronunciation"], record(type=const("object"),
        properties=record(segments=record(type=const("array"), minItems=const(1), maxItems=const(plan["phone_capacity"]), items=item_schema)),
        required=const(["segments"]), additionalProperties=const(False)))
    grouped = filter_(get(var("mapping"), "/segments"), "segment", compare("eq", get(var("segment"), "/note_id"), get(var("note"), "/id")))
    total = fold(var("group"), "segment", const({"numerator": 0, "denominator": 1}), add_time(var("acc"), get(var("segment"), "/weight")))
    ratio = {"op": "rational", "value": get(var("current"), "/weight"), "scale": record(
        numerator=get(var("total"), "/denominator"), denominator=get(var("total"), "/numerator"))}
    allocated = {"op": "rational", "value": ratio, "scale": integer("sub", var("end"), var("start"))}
    endpoint = integer("add", var("start"), integer("div", get(allocated, "/numerator"), get(allocated, "/denominator")))
    segments = fold(var("group"), "segment", record(weight=const({"numerator": 0, "denominator": 1}), boundary=var("start"), units=const([])), bind([
        ("current", record(weight=add_time(get(var("acc"), "/weight"), get(var("segment"), "/weight")))),
        ("endpoint", endpoint),
        ("phone", at(units, get(var("segment"), "/phone_index"))),
        ("supported", require(and_(compare("gt", var("endpoint"), get(var("acc"), "/boundary")),
            compare("lt", arithmetic("max", get(var("phone"), "/start"), get(var("note"), "/text_start")),
                            arithmetic("min", get(var("phone"), "/end"), get(var("note"), "/text_end")))), const(True), "sung-phone-literal-and-sample-support")),
    ], record(weight=get(var("current"), "/weight"), boundary=var("endpoint"), units=concat(get(var("acc"), "/units"), array(record(
        phone_index=get(var("segment"), "/phone_index"), phone=get(var("phone"), "/phone"), note=get(var("note"), "/id"),
        start_sample=get(var("acc"), "/boundary"), end_sample=var("endpoint"), frequency_hz=get(var("note"), "/frequency_hz"),
        register=get(var("note"), "/register"), effort=get(var("note"), "/effort"), dynamics=get(var("note"), "/dynamics")))))))
    note_units = map_(notes, "note", bind([
        ("group", require(compare("gt", length(grouped), const(0)), grouped, "every-sung-note-has-owned-phones")),
        ("total", total), ("start", call("voice.sample", get(var("note"), "/start"))),
        ("end", call("voice.sample", add_time(get(var("note"), "/start"), get(var("note"), "/duration")))),
        ("allocated", segments),
    ], get(var("allocated"), "/units")))
    functions["voice.singing-timeline"] = function(["score", "pronunciation", "mapping"], bind([
        ("rows", flat(note_units)),
        ("coverage", require(all_(range_(length(units)), "phone", compare("gt", length(filter_(var("rows"), "row", compare("eq", get(var("row"), "/phone_index"), var("phone")))), const(0))), const(True), "complete-sung-phone-coverage")),
        ("last_phone", fold(var("rows"), "row", const(-1), require(compare("ge", get(var("row"), "/phone_index"), var("acc")), get(var("row"), "/phone_index"), "monotone-sung-literal-order"))),
    ], record(segments=var("rows"), sampleRate=const(plan["sample_rate"]), samples=get(at(var("rows"), integer("sub", length(var("rows")), const(1))), "/end_sample"),
              score=score, mapping=var("mapping"), exactNoteBoundaries=const(True))))
    # Keep one literal score pitch center per note, even when a phone spans
    # multiple notes. Portamento is local to a contiguous phone and register.
    # A guard and taper preserve the unmodified end anchor.
    elapsed = integer("sub", var("sample"), var("start"))
    position = arithmetic("div", elapsed, arithmetic("max", const(1), integer("sub", var("span"), const(1))))
    envelope = arithmetic("min", const(1.0), arithmetic("mul", const(4.0), position),
        arithmetic("mul", const(4.0), arithmetic("sub", const(1.0), position)))
    x = var("ramp")
    smooth = arithmetic("mul", x, x, arithmetic("sub", const(3), arithmetic("mul", const(2), x)))
    hz_at_sample = bind([
        ("ramp", branch(compare("gt", var("lead"), const(0)), arithmetic("min", const(1.0), arithmetic("div", elapsed, var("lead"))), const(1.0))),
        ("sin", arithmetic("sin", arithmetic("div", arithmetic("mul", const(math.tau), vibrato_rate, elapsed), rate))),
        ("bend", arithmetic("div", arithmetic("mul", depth, envelope, var("sin")), const(1200))),
        ("base", arithmetic("mul", var("origin"), arithmetic("pow", arithmetic("div", center, var("origin")), smooth))),
    ], record(sample=var("sample"), valueHz=arithmetic("mul", var("base"), arithmetic("pow", const(2), var("bend")))))
    parts = filter_(range_(length(var("segments"))), "part", compare("eq",
        get(at(var("segments"), var("part")), "/note"), get(var("note"), "/id")))
    requested_hop = const(plan["acoustic_hop_samples"])
    vibrato_stride = arithmetic("floor", arithmetic("div", rate, arithmetic("mul", const(8), vibrato_rate)))
    admitted_stride = get(clock(arithmetic("max", const(1), arithmetic("min", requested_hop, vibrato_stride))), "/numerator")
    gap = integer("sub", var("span"), const(1))
    knot_count = integer("add", const(1), integer("div", gap, var("step")))
    regular = map_(range_(knot_count), "knot", integer("add", var("start"), integer("mul", var("knot"), var("step"))))
    times = {"op":"sort", "order":"numeric", "value":{"op":"unique", "value":concat(regular,
        array(var("start"), integer("add", var("start"), var("lead")), integer("sub", var("end"), const(1))),
        map_(var("parts"), "part", get(at(var("segments"), var("part")), "/start_sample")))}}
    pitch_knots = map_(get(var("timeline"), "/score/notes"), "note", bind([
        ("parts", require(compare("gt", length(parts), const(0)), parts, "sung-note-with-actual-phonetic-support")),
        ("firstIndex", at(var("parts"), const(0))),
        ("first", at(var("segments"), var("firstIndex"))),
        ("last", at(var("segments"), at(var("parts"), integer("sub", length(var("parts")), const(1))))),
        ("prior", branch(compare("gt", var("firstIndex"), const(0)), at(var("segments"), integer("sub", var("firstIndex"), const(1))), const(None))),
        ("start", get(var("first"), "/start_sample")), ("end", get(var("last"), "/end_sample")),
        ("span", integer("sub", var("end"), var("start"))),
        ("control", call("voice.note-pitch-control", var("note"), var("span"))),
        ("lead", branch(and_(compare("ne", var("prior"), const(None)), compare("eq", get(var("prior"), "/end_sample", None), var("start")),
            compare("eq", get(var("prior"), "/phone_index", None), get(var("first"), "/phone_index")),
            compare("eq", get(var("prior"), "/register", None), get(var("first"), "/register"))), legato, const(0))),
        ("origin", branch(compare("gt", var("lead"), const(0)), get(var("prior"), "/frequency_hz"), center)),
        ("step", branch(compare("gt", vibrato_rate, const(0)), admitted_stride, requested_hop)),
        ("times", times),
    ], map_(var("times"), "sample", hz_at_sample)))
    functions["voice.sung-pitch-knots"] = function(["timeline", "segments"], flat(pitch_knots))
    return functions


def identity_functions(namespace, plan, entries):
    functions = {}
    state = var("vocal")
    samples, rate = get(state, "/sampleCount"), get(state, "/sampleRate")
    direct = get(state, "/samples", None)
    values = branch(kind_is(direct, "array"), direct, get(direct, "/values"))
    channels = get(state, "/channels", 1)
    flat_tc = branch(kind_is(direct, "array"), flat(direct), values)
    reordered = flat(map_(range_(channels), "channel", map_(range_(samples), "sample",
        at(flat_tc, integer("add", integer("mul", var("sample"), channels), var("channel"))))))
    inline_signal = branch(compare("eq", get(state, "/layout"), const("NCT")), direct,
        branch(compare("eq", get(state, "/layout"), const("TC")), record(shape=array(const(1), channels, samples), values=reordered),
            require(compare("eq", get(state, "/layout"), const("mono")), record(shape=array(const(1), const(1), samples), values=values), "native-Character-waveform-layout")))
    resource = get(state, "/resource")
    claimed_digest = get(state, "/resource/sha256", None)
    declared_channels = get(state, "/channels", None)
    resource_signal = bind([
        ("decoded", complete_audio_request(resource, get(state, "/resource/track", None),
            plan["source_audio_limits"], plan["maximum_source_bytes"])),
    ], require(and_(compare("eq", get(var("decoded"), "/sampleRate"), rate),
        compare("eq", get(var("decoded"), "/audio/shape/2"), samples),
        branch(compare("eq", declared_channels, const(None)), const(True),
            compare("eq", get(var("decoded"), "/audio/shape/1"), declared_channels)),
        branch(compare("eq", claimed_digest, const(None)), const(True),
            compare("eq", get(var("decoded"), "/sourceSha256"), claimed_digest))),
        get(var("decoded"), "/audio"), "Character-waveform-exact-original-and-clock"))
    functions["voice.character-waveform"] = function(["vocal"], branch(compare("eq", get(state, "/resource", None), const(None)), inline_signal, resource_signal))
    frame = var("frame")
    mathematical = record(sample=get(frame, "/sample"), areas=get(frame, "/areas"), retention=get(frame, "/loss"),
        reflection=array(get(frame, "/glottalReflection"), get(frame, "/lipReflection")), frequency=get(frame, "/frequencyHz"),
        gain=arithmetic("mul", get(frame, "/glottal/amplitude"), get(frame, "/voiced")), harmonics=get(frame, "/glottal/pulseShape"),
        spectralExponent=get(frame, "/glottal/spectralTilt"), noiseGain=get(frame, "/noise/amplitude"), noiseIndex=get(frame, "/noise/location"),
        nasalReflection=get(frame, "/nasalReflection", None),noiseSources=get(frame,"/noiseSources",[]))
    functions["voice.character-filter"] = function(["vocal", "seed"], bind([
        ("units", require(and_(compare("eq", get(state, "/sectionLengthUnit"), const("m")),
            compare("in", get(state, "/areaUnit"), const(["m2", "cm2"])), compare("gt", get(state, "/propagationSpeed"), const(0))), const(True), "explicit-Character-physical-units")),
        ("noiseClock",array(const(1),integer("add",const(1),length(get(at(get(state,"/frames"),const(0)),"/noiseSources",[]))),samples)),
        ("uniform", {"op": "random", "seed": var("seed"), "stream": "owned-Character-turbulence", "shape": var("noiseClock"), "distribution": "uniform"}),
        ("noise", record(shape=var("noiseClock"), values=map_(get(var("uniform"), "/values"), "sample",
            arithmetic("mul", arithmetic("sub", arithmetic("mul", var("sample"), const(2.0)), const(1.0)), const(math.sqrt(3.0)))))),
    ], get(native_invocation(namespace, entries["waveguide"], record(sampleRate=rate, samples=samples,
        delaysSamples=map_(get(state, "/sectionLengths"), "length", arithmetic("div", arithmetic("mul", var("length"), rate), get(state, "/propagationSpeed"))),
        frames=map_(get(state, "/frames"), "frame", mathematical), noise=var("noise"), state=get(state, "/continuation", None),
        nasalBranch=get(state, "/nasalBranch", None))), "/result")))
    result = branch(compare("eq", get(state, "/mode"), const("waveform")), record(signal=call("voice.character-waveform", state), state=const(None), measurement=const(None)),
        require(compare("eq", get(state, "/mode"), const("articulatory-source-filter")), call("voice.character-filter", state, var("seed")), "actual-Character-vocal-realization-mode"))
    functions["voice.character"] = function(["binding", "performance", "seed"], bind([
        ("reply", {"op": "native.invoke", "request": scoped_request(var("binding"),
            operation=get(var("binding"), "/operation"), inputs=record(performance=var("performance")))}),
        ("vocal", get(var("reply"), "/result/vocalState")),
        ("same_clock", require(and_(compare("eq", rate, get(var("performance"), "/sampleRate")), compare("eq", samples, get(var("performance"), "/sampleCount"))),
            const(True), "Character-preserves-exact-performance-clock")),
        ("rendered", result),
        ("actual_clock", require(compare("eq", get(var("rendered"), "/signal/shape/2"), samples), const(True), "actual-playable-Character-waveform-extent")),
    ], merge(var("rendered"), record(vocalState=state, source=var("binding"), receipt=get(var("reply"), "/receipt", None), canonicalAuthorityChanged=const(False), receiverAdaptation=const(False)))))
    return functions


def performance_functions(plan):
    capacity, hop = plan["phone_capacity"], plan["acoustic_hop_samples"]
    functions = {}
    functions["voice.argmax"] = function(["values"], fold(range_(length(var("values"))), "i", const(0),
        branch(compare("gt", at(var("values"), var("i")), at(var("values"), var("acc"))), var("i"), var("acc"))))
    register_row = map_(range_(const(plan["register_count"])), "column", at(get(var("performance"), "/register_logits/values"),
        integer("add", integer("mul", var("index"), const(plan["register_count"])), var("column"))))
    register_pairs = const([[int(key), value] for key, value in plan["voice_registers"].items()])
    register_value = bind([
        ("register_index", call("voice.argmax", register_row)),
        ("registers", filter_(register_pairs, "register", compare("eq", at(var("register"), const(0)), var("register_index")))),
    ], at(at(require(compare("eq", length(var("registers")), const(1)), var("registers"), "acquired-native-vocal-register"), const(0)), const(1)))
    functions["voice.register"] = function(["performance", "index"], register_value)
    duration_values = map_(range_(length(var("units"))), "i", at(get(var("performance"), "/duration/values"), var("i")))
    duration_sum = call("voice.sum", duration_values)
    nominal = arithmetic("ceil", arithmetic("mul", duration_sum, const(hop)))
    # Convert the finite integral model result through the exact rational
    # representation; the admitted native sample extent bounds its magnitude.
    actual_samples = require(compare("le", nominal, const(plan["samples"])),
        get(clock(nominal), "/numerator"), "complete-vocal-duration-resource-profile")
    cumulative = fold(range_(integer("add", var("index"), const(1))), "i", const(0.0),
        arithmetic("add", var("acc"), at(get(var("performance"), "/duration/values"), var("i"))))
    end = branch(compare("eq", integer("add", var("index"), const(1)), length(var("units"))), var("samples"),
        get(clock(arithmetic("floor", arithmetic("mul", arithmetic("div", cumulative, duration_sum), var("samples")))), "/numerator"))
    interval_row = record(phone_index=var("index"), phone=get(var("unit"), "/phone"),
        start_sample=get(var("acc"), "/boundary"), end_sample=var("end"), frequency_hz=at(get(var("performance"), "/hz/values"), var("index")),
        effort=at(get(var("performance"), "/effort/values"), var("index")), register=call("voice.register", var("performance"), var("index")))
    interval_fold = fold(var("units"), "unit", record(boundary=const(0), rows=const([])), bind([
        ("end", end),
        ("unit", require(compare("gt", var("end"), get(var("acc"), "/boundary")), var("unit"), "actual-phone-sample-support")),
    ], record(boundary=var("end"), rows=concat(get(var("acc"), "/rows"), array(interval_row)))))
    functions["voice.speech-timeline"] = function(["units", "performance"], bind([
        ("samples", actual_samples), ("allocation", interval_fold),
    ], record(segments=get(var("allocation"), "/rows"), samples=var("samples"), sampleRate=const(plan["sample_rate"]))))
    unit_records = map_(var("segments"), "segment", bind([
        ("unit", at(get(var("pronunciation"), "/units"), get(var("segment"), "/phone_index"))),
        ("inventory", at(require(compare("eq", length(filter_(const(list(plan["inventory"].values())), "entry",
            compare("eq", get(var("entry"), "/id"), get(var("unit"), "/phone")))), const(1)),
            filter_(const(list(plan["inventory"].values())), "entry", compare("eq", get(var("entry"), "/id"), get(var("unit"), "/phone"))), "actual-owned-phoneme-inventory"), const(0))),
    ], record(symbol=get(var("inventory"), "/symbol"), phone=get(var("unit"), "/phone"), phonologicalUnit=get(var("segment"), "/phone_index"),
        language=get(var("inventory"), "/language"), features=get(var("inventory"), "/features"),
        startSample=get(var("segment"), "/start_sample"), endSample=get(var("segment"), "/end_sample"), literalSpan=array(get(var("unit"), "/start"), get(var("unit"), "/end")),
        boundary=get(var("unit"), "/boundary"), stress=get(var("unit"), "/stress"))))
    count_prior = length(var("acc"))
    prior_index = integer("sub", count_prior, const(1))
    prior_units = map_(range_(prior_index), "i", at(var("acc"), var("i")))
    joined_unit = merge(var("prior"), record(endSample=get(var("unit"), "/endSample")))
    gestures = fold(unit_records, "unit", const([]), bind([
        ("prior", branch(compare("gt", count_prior, const(0)), at(var("acc"), prior_index), const(None))),
    ], branch(and_(compare("ne", var("prior"), const(None)), compare("eq", get(var("prior"), "/endSample", None), get(var("unit"), "/startSample")),
        compare("eq", get(var("prior"), "/phonologicalUnit", None), get(var("unit"), "/phonologicalUnit"))),
        concat(prior_units, array(joined_unit)), concat(var("acc"), array(var("unit"))))))
    functions["voice.typed-performance"] = function(["timeline", "pronunciation", "performance", "mode"], bind([
        ("segments", get(var("timeline"), "/segments")),
    ], record(sampleRate=const(plan["sample_rate"]), sampleCount=get(var("timeline"), "/samples"), units=gestures,
        pitch=branch(compare("eq", var("mode"), const("singing")), call("voice.sung-pitch-knots", var("timeline"), var("segments")),
            map_(var("segments"), "segment", record(sample=get(var("segment"), "/start_sample"), valueHz=at(get(var("performance"), "/hz/values"), var("index"))))),
        voicing=map_(var("segments"), "segment", record(sample=get(var("segment"), "/start_sample"), value=at(get(var("performance"), "/voiced/values"), var("index")))),
        effort=map_(var("segments"), "segment", record(sample=get(var("segment"), "/start_sample"), value=get(var("segment"), "/effort"))),
        register=map_(var("segments"), "segment", record(sample=get(var("segment"), "/start_sample"), value=get(var("segment"), "/register"))),
        mode=var("mode"), clock=record(timeUnit=const("s"), sampleRate=const(plan["sample_rate"]), sampleCount=get(var("timeline"), "/samples")),
        pronunciation=var("pronunciation"), nativeTimeline=var("timeline"), canonicalIdentity=const(None))))
    return functions


def contour_functions(plan):
    """Direct subphone controls for the same learned context/flow projections."""
    capacity, width, registers = plan["voice_contour_capacity"], plan["voice_context_width"], plan["register_count"]
    hop = const(plan["acoustic_hop_samples"])
    sample = var("sample")
    pitch = var("pitch")
    prior = filter_(pitch, "k", compare("le", get(var("k"), "/sample"), sample))
    after = filter_(pitch, "k", compare("gt", get(var("k"), "/sample"), sample))
    fraction = branch(compare("eq", get(var("left"), "/sample"), get(var("right"), "/sample")), const(0),
        arithmetic("div", integer("sub", sample, get(var("left"), "/sample")), integer("sub", get(var("right"), "/sample"), get(var("left"), "/sample"))))
    weighted = arithmetic("mul", get(var("left"), "/valueHz"),
        arithmetic("pow", arithmetic("div", get(var("right"), "/valueHz"), get(var("left"), "/valueHz")), fraction))
    pitch_at = function(["pitch", "sample"], bind([
        ("prior", require(compare("gt", length(prior), const(0)), prior, "contour-supports-the-actual-phonetic-clock")),
        ("left", at(var("prior"), integer("sub", length(var("prior")), const(1)))),
        ("after", after),
        ("right", branch(compare("gt", length(var("after")), const(0)), at(var("after"), const(0)), var("left"))),
    ], weighted))
    start, end = get(var("segment"), "/start_sample"), get(var("segment"), "/end_sample")
    internal = filter_(pitch, "k", and_(compare("gt", get(var("k"), "/sample"), start), compare("lt", get(var("k"), "/sample"), end)))
    singleton = bind([
        ("knots", concat(array(start), map_(internal, "k", get(var("k"), "/sample")), array(end))),
        ("phoneRow", var("index")),
    ], map_(range_(integer("sub", length(var("knots")), const(1))), "i", bind([
        ("a", at(var("knots"), var("i"))),
        ("b", at(var("knots"), integer("add", var("i"), const(1)))),
        ("mid", integer("add", var("a"), integer("div", integer("sub", var("b"), var("a")), const(2)))),
    ], record(phoneRow=var("phoneRow"), startSample=var("a"), endSample=var("b"),
        valueHz=call("voice.pitch-trajectory-at", pitch, var("mid"))))))
    rows = flat(map_(get(var("timeline"), "/segments"), "segment", singleton))
    control_rows = function(["timeline", "pitch"], bind([("rows",rows)],
        require(compare("le", length(var("rows")), const(capacity)), var("rows"),
            "complete-continuous-performance-needs-a-larger-explicit-contour-profile")))
    active = var("active")
    parent_row = get(at(active, var("i")), "/phoneRow")
    performance = var("performance")
    clock_values=lambda name: map_(active,"row", arithmetic("div",get(var("row"), name),hop))
    voiced = map_(range_(length(active)), "i", at(get(performance, "/voiced/values"), parent_row))
    effort = map_(range_(length(active)), "i", at(get(performance, "/effort/values"), parent_row))
    def gather(name, columns):
        linear = at(get(performance, "/"+name+"/values"), integer("add", integer("mul", parent_row, const(columns)), var("c")))
        values = flat(map_(range_(const(capacity)), "i", map_(range_(const(columns)), "c",
            branch(compare("lt", var("i"), length(active)), linear, const(0.0)))))
        return record(shape=const([1, capacity, columns]), values=values)
    acoustic = gather("acoustic", width)
    user_pitch = map_(active, "row", get(var("row"), "/valueHz"))
    duration = map_(active,"row", arithmetic("div", integer("sub",get(var("row"),"/endSample"),get(var("row"),"/startSample")),hop))
    mask = record(shape=const([1,1,1,capacity]),values=map_(range_(const(capacity)),"i",
        branch(compare("lt",var("i"),length(active)),const(1),const(0))))
    tensor_inputs = function(["active", "performance"], record(duration=vector(duration,capacity,1.0),hz=vector(user_pitch,capacity,1.0),
        voiced=vector(voiced,capacity),effort=vector(effort,capacity),start=vector(clock_values("/startSample"),capacity),
        end=vector(clock_values("/endSample"),capacity),acoustic=acoustic,identity=acoustic,register_logits=gather("register_logits", registers), phone_mask=mask))
    return {"voice.pitch-trajectory-at":pitch_at,"voice.contour-control-rows":control_rows,"voice.contour-context-inputs":tensor_inputs}


def voice_program(namespace, plan, operations):
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    required = {"context", "phonology", "score", "singing", "performance", "singing_performance", "performance_context",
                "flow", "flow_source", "codec", "source_codec", "source_decode", "alignment", "speech_context", "transcription",
                "resample", "waveguide", "export", "export_flac"}
    if not required <= entries.keys():
        raise OwnedFault("incomplete_plan", "Voice lacks actual owned linguistic, sung, identity, acoustic or source mechanisms")
    functions = {**uuid_functions(), **value_functions(), **resource_functions(), **tensor_functions(plan),
                 **ctc_functions(plan), **singing_functions(plan), **identity_functions(namespace, plan, entries), **performance_functions(plan)}
    contour_available = {"contour_context","contour_flow","contour_flow_source"} <= entries.keys()
    if contour_available:
        functions.update(contour_functions(plan))
    transcript = var("transcript")
    transcript_chars = {"op": "text.chars", "value": get(transcript, "/text")}
    event = var("event")
    vocal = compare("in", get(event, "/kind"), const(["speech", "singing"]))
    spans = fold(get(transcript, "/events"), "event", const(0), require(and_(
        compare("ge", get(event, "/startSample"), var("acc")), compare("lt", get(event, "/startSample"), get(event, "/endSample")),
        compare("le", get(event, "/endSample"), var("source_samples")),
        compare("le", get(event, "/startCharacter"), get(event, "/endCharacter")), compare("le", get(event, "/endCharacter"), length(transcript_chars)),
        branch(vocal, compare("lt", get(event, "/startCharacter"), get(event, "/endCharacter")),
               compare("eq", get(event, "/startCharacter"), get(event, "/endCharacter")))), get(event, "/startSample"), "actual-acoustic-transcript-spans"))
    transcript_support = all_(range_(length(transcript_chars)), "character", branch(
        compare("eq", {"op":"normalize", "value":at(transcript_chars,var("character")),"trim":True}, const("")), const(True),
        compare("gt", length(filter_(get(transcript,"/events"), "event", and_(vocal,
            compare("le",get(event,"/startCharacter"),var("character")), compare("gt",get(event,"/endCharacter"),var("character"))))), const(0))))
    functions["voice.validate-transcription"] = function(["transcript", "source_samples"], bind([
        ("spans", spans), ("support", require(transcript_support, const(True), "every-transcribed-word-has-acoustic-support")),
    ], transcript))
    inputs = {"op": "input", "path": ""}
    observer=plan.get("pronunciation_observer")
    recognizer=plan.get("blind_voice_observer")
    phone_observation=recognizer is not None and "minimumPhoneMargin" in recognizer
    original_audio_policy=observer or recognizer
    capacity, hop = plan["phone_capacity"], plan["acoustic_hop_samples"]
    units = get(var("pronunciation"), "/units")
    chars = {"op": "text.chars", "value": var("text")}
    covered = all_(range_(length(chars)), "position", branch(
        compare("eq", {"op": "normalize", "value": at(chars, var("position")), "trim": True}, const("")), const(True),
        compare("gt", length(filter_(concat(units,get(var("pronunciation"), "/skipped", [])), "unit", and_(compare("le", get(var("unit"), "/start"), var("position")),
            compare("gt", get(var("unit"), "/end"), var("position"))))), const(0))))
    monotone = fold(units, "unit", const(0), require(and_(compare("ge", get(var("unit"), "/start"), var("acc")),
        compare("le", get(var("unit"), "/start"), get(var("unit"), "/end")), compare("le", get(var("unit"), "/end"), length(chars))),
        get(var("unit"), "/start"), "monotone-grounded-phonology-spans"))
    decoded_mapping = var("decoded_mapping")
    alignment_policy = plan.get("singing_alignment_policy")
    if alignment_policy:
        actual_clock_notes = map_(get(var("score"),"/notes"),"note",merge(var("note"),record(
            startSample=call("voice.sample",get(var("note"),"/start")),
            endSample=call("voice.sample",add_time(get(var("note"),"/start"),get(var("note"),"/duration"))))))
        admissible_proposals = branch(get(var("trained_mapping"),"/complete"),flat(map_(get(var("trained_mapping"),"/values"),
            "candidate",get(var("candidate"),"/value/segments"))),const([]))
        decoded_mapping = {"op":"text.align-singing","policy":const(alignment_policy),"request":record(
            units=units,notes=actual_clock_notes,proposals=admissible_proposals,
            releaseEdit=get(var("score"),"/releaseEdit",None))}
    sung = bind([
        ("schema", call("voice.singing-schema", var("score"), var("pronunciation"))),
        ("trained_mapping", get(native_invocation(namespace, entries["singing"], record(captured_context=record(
            transcript=var("text"), pronunciation=var("pronunciation"), score=var("score")), value_schema=var("schema"))), "/result")),
        ("decoded_mapping", decoded_mapping if alignment_policy else var("trained_mapping")),
        ("mapping", get(call("choose", var("decoded_mapping"), get(inputs, "/seed"), get(inputs, "/deterministic")), "/value")),
    ], call("voice.singing-timeline", var("score"), var("pronunciation"), var("mapping")))
    source_limit = plan["maximum_source_bytes"]
    source_admission=[]
    if original_audio_policy:
        source_limit = min(source_limit, original_audio_policy["maximumAudioBytes"])
        source_admission=[
            ("originalInfo",get({"op":"native.query","request":scoped_request(var("handle"),operation=const("resourceInfo"),
                id=get(var("handle"),"/object"))},"/info")),
            ("originalBound",require(and_(compare("eq",get(var("originalInfo"),"/sha256"),get(inputs,"/audioSha256")),
                compare("le",get(var("originalInfo"),"/size"),const(source_limit))),const(True),"bounded-exact-vocal-observation-source")),
        ]
    source_audio = bind([
        ("handle", require(compare("eq", length(var("source_handles")), const(1)), at(var("source_handles"), const(0)), "one-explicit-vocal-source")),
        *source_admission,
        ("decoded_source", complete_audio_request(var("handle"), get(var("handle"), "/track", None),
            plan["source_audio_limits"], source_limit)),
        *(([("decoded_source",require(compare("eq",get(var("decoded_source"),"/sourceSha256"),get(inputs,"/audioSha256")),
            var("decoded_source"),"vocal-observer-decoded-exact-source"))]) if original_audio_policy else []),
        ("signal", branch(compare("eq", get(var("decoded_source"), "/sampleRate"), const(plan["sample_rate"])), get(var("decoded_source"), "/audio"),
            get(native_invocation(namespace, entries["resample"], record(signal=get(var("decoded_source"), "/audio"), sourceRate=get(var("decoded_source"), "/sampleRate"),
                sampleRate=const(plan["sample_rate"]))), "/result/signal"))),
        ("padded", call("voice.pad-source", var("signal"))),
        ("logits", const(None) if recognizer and not phone_observation else get(native_invocation(namespace, entries["alignment"], record(media=var("padded"))), "/result/outputs/logits")),
        ("latent", const(None) if original_audio_policy else get(native_invocation(namespace, entries["source_codec"], record(media=var("padded"))), "/result/outputs/latent")),
    ], record(handle=var("handle"), originalClock=get(var("decoded_source"), "/sampleRate"), sourceSha256=get(var("decoded_source"), "/sourceSha256"),
              audio=var("signal"), padded=var("padded"), logits=var("logits"), latent=var("latent"), channelMap=branch(compare("eq", get(var("signal"), "/shape/1"), const(1)),
                const("lossless-mono-replication"), const("preserved-native-channels"))))
    transcription_bindings=[
        ("acoustic", get(native_invocation(namespace, entries["speech_context"], record(media=get(var("source"), "/padded"))), "/result/outputs/context")),
        ("acoustic_count", integer("div", integer("add", get(var("source"), "/audio/shape/2"), const(plan["source_feature_factor"]-1)), const(plan["source_feature_factor"]))),
        ("acoustic_mask", record(shape=const([1,1,1,plan["speech_context_capacity"]]), values=map_(range_(const(plan["speech_context_capacity"])), "frame",
            branch(compare("lt", var("frame"), var("acoustic_count")), const(1), const(0))))),
        ("acoustic_proposals", get(native_invocation(namespace, entries["transcription"], record(context_tensor=var("acoustic"), context_mask=var("acoustic_mask"))), "/result")),
    ]
    transcription = bind(transcription_bindings+[
        ("acoustic_choice", get(call("choose", var("acoustic_proposals"), get(inputs, "/seed"), const(True)), "/value")),
    ], call("voice.validate-transcription", var("acoustic_choice"), get(var("source"), "/audio/shape/2")))
    if recognizer:
        # A target transcript never enters either the contract or the acoustic
        # encoder. External, separately enrolled ownership is required before
        # this observed hypothesis can be used as independent acceptance.
        candidates=map_(get(var("acoustic_proposals"),"/values"),"candidate",{"op":"attempt","value":
            call("voice.validate-transcription",get(var("candidate"),"/value"),get(var("source"),"/audio/shape/2"))})
        accepted=map_(filter_(var("observations"),"row",get(var("row"),"/accepted")),"row",get(var("row"),"/value"))
        unique=and_(get(var("acoustic_proposals"),"/complete"),compare("eq",length(var("accepted")),const(1)))
        phones={"op":"signal.observe-vocal-phones","request":record(logits=get(var("source"),"/logits"),
            samples=get(var("source"),"/audio/shape/2"),sourceFeatureFactor=const(plan["source_feature_factor"]),
            sampleRate=const(plan["sample_rate"]),maximumUnits=const(plan["phone_capacity"]),
            minimumMargin=const(recognizer["minimumPhoneMargin"]))} if phone_observation else const(None)
        if phone_observation and "acousticPhoneModel" in recognizer:
            fit=recognizer["acousticPhoneModel"]
            # Proposed regions are acoustic CTC extents only, never the
            # transcript or expected phone. The independently source-fitted
            # observer sees only original PCM and its exact timing support.
            corroboration={"op":"signal.observe-vocal-phones","request":record(
                policy=const("asterion.voice-acoustic-phone-observer/1"),mode=const("observe"),
                model=const(fit["model"]),modelDigest=const(fit["modelDigest"]),
                sourceRoot=get(var("source"),"/sourceSha256"),sampleRate=const(plan["sample_rate"]),
                audio=get(var("source"),"/audio"),intervals=map_(get(var("ctcPhones"),"/units"),"region",
                    record(startSample=get(var("region"),"/startSample"),endSample=get(var("region"),"/endSample"))))}
            phones=bind([("ctcPhones",phones),("corroboration",corroboration)],merge(var("ctcPhones"),
                record(acousticEvidence=var("corroboration"))))
        recognizer_owner={"op":"native.query","request":record(operation=const("manifestMetadata"),namespace=const(namespace),revision=const("self"))}
        body=bind([("source_handles",array(get(inputs,"/audioResource"))),("source",source_audio),
            ("recognizer",recognizer_owner),*transcription_bindings,("observations",candidates),("accepted",accepted)],
            record(state=branch(get(var("acoustic_proposals"),"/complete"),
                    branch(compare("eq",length(var("accepted")),const(0)),const("unresolved"),
                        branch(unique,const("unambiguous-observation"),const("ambiguous"))),const("incomplete-frontier")),
                transcript=branch(unique,at(var("accepted"),const(0)),const(None)),alternatives=var("accepted"),
                phones=phones,recognizer=record(namespace=get(var("recognizer"),"/namespace"),revision=get(var("recognizer"),"/revision"),
                    phoneticInventory={"op":"digest","domain":"E06-native-acoustic-phonetic-inventory","value":const(plan["inventory"])}),
                source=record(resource=get(var("source"),"/handle"),sha256=get(var("source"),"/sourceSha256"),
                    originalSampleRate=get(var("source"),"/originalClock"),observationSampleRate=const(plan["sample_rate"]),
                    observedSamples=get(var("source"),"/audio/shape/2")),
                claimsIndependentAcceptance=const(False),requiresSeparatedEvaluator=const(True)))
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
    alignment_rows = map_(get(var("timeline"), "/segments"), "segment", bind([
        ("actual", at(get(var("source"), "/alignment/units"), var("index"))),
        ("compatible", require(branch(compare("eq", get(var("score"), "/kind"), const("singing")), and_(
            compare("eq", get(var("actual"), "/start_sample"), get(var("segment"), "/start_sample")),
            compare("eq", get(var("actual"), "/end_sample"), get(var("segment"), "/end_sample"))), const(True)), const(True), "source-timing-and-sung-note-conflict")),
    ], merge(var("segment"), record(start_sample=get(var("actual"), "/start_sample"), end_sample=get(var("actual"), "/end_sample")))))
    duration = vector(map_(get(var("timeline"), "/segments"), "segment", arithmetic("div",
        integer("sub", get(var("segment"), "/end_sample"), get(var("segment"), "/start_sample")), const(hop))), capacity, 1.0)
    start = vector(map_(get(var("timeline"), "/segments"), "segment", arithmetic("div", get(var("segment"), "/start_sample"), const(hop))), capacity)
    end = vector(map_(get(var("timeline"), "/segments"), "segment", arithmetic("div", get(var("segment"), "/end_sample"), const(hop))), capacity)
    lattice = plan.get("pronunciation_lattice")
    lattices = plan.get("pronunciation_lattices")
    if lattice:
        lattices = {"defaultLocale":lattice["model"]["locale"],"locales":{lattice["model"]["locale"]:lattice}}
    requested_locale=get(inputs,"/locale",None)
    lexical_profiles=lattices["locales"] if lattices else {}
    inventory_locales=sorted({row["language"] for row in plan["inventory"].values()})
    supported_locales=sorted(set(inventory_locales)|set(lexical_profiles))
    learned_pronunciation=get(native_invocation(namespace,entries["phonology"],record(
        context_tensor=get(var("encoded"),"/context"),context_mask=get(var("encoded"),"/mask"))),"/result")
    candidate=get(var("candidate"),"/value")
    matching_phone_ids=map_(filter_(const(list(plan["inventory"].values())),"entry",
        compare("eq",get(var("entry"),"/language"),var("requestedLocale"))),"entry",get(var("entry"),"/id"))
    explicit_learned=merge(var("learned"),record(values=filter_(get(var("learned"),"/values"),"candidate",
        and_(compare("eq",get(candidate,"/language"),var("requestedLocale")),
            all_(get(candidate,"/units"),"unit",compare("in",get(var("unit"),"/phone"),var("localePhones")))))))
    def learned_route(fallback):
        return bind([("learned",learned_pronunciation),
            ("admitted",branch(compare("eq",var("requestedLocale"),const(None)),var("learned"),
                bind([("localePhones",matching_phone_ids)],explicit_learned))),
            ("complete_locale",require(or_(compare("eq",var("requestedLocale"),const(None)),
                compare("eq",get(var("admitted"),"/complete"),const(False)),
                compare("gt",length(get(var("admitted"),"/values")),const(0))),const(True),
                "owned-learned-pronunciation-does-not-cover-requested-locale"))],
            record(decoded=var("admitted"),authority=branch(compare("eq",var("requestedLocale"),const(None)),
                const("owned-learned-auto"),const("owned-learned-exact-locale")),latticeFallback=const(fallback),
                sourceRevision=const(None)))
    pronunciation_decode=learned_route("no-lattice-for-selected-locale")
    if lattices:
        selected_locale=branch(compare("eq",var("requestedLocale"),const(None)),const(lattices["defaultLocale"]),var("requestedLocale"))
        raw_context=var("pronunciationContext")
        lexical_decode={"op":"text.resolve-pronunciation","model":get(var("localeProfile"),"/model"),"policy":get(var("localeProfile"),"/policy"),
            "request":merge(record(text=var("text"),locale=selected_locale,
                context=branch(compare("eq",raw_context,const(None)),const([]),raw_context)),
                branch(compare("eq",var("literalScope"),const(None)),const({}),record(literalScope=var("literalScope"))))}
        pronunciation_decode=branch(compare("in",selected_locale,const(list(lexical_profiles))),bind([
            ("localeProfile",at(const(lexical_profiles),selected_locale)),("lexicalCandidates",lexical_decode)],
            branch(and_(get(var("lexicalCandidates"), "/complete"), compare("eq", length(get(var("lexicalCandidates"), "/values")), const(0))),
                learned_route("owned-lattice-has-no-complete-literal-route"),record(decoded=var("lexicalCandidates"),
                    authority=const("source-owned-pronunciation-lattice"),latticeFallback=const(None),
                    sourceRevision=get(var("lexicalCandidates"),"/sourceRevision")))), pronunciation_decode)
    functions["voice.pronunciation-route"]=function(["text","encoded","requestedLocale","pronunciationContext","literalScope"],pronunciation_decode)
    from .voice_multilingual_native import multilingual_functions
    functions.update(multilingual_functions(namespace,plan,entries,supported_locales))
    capture=record(transcript=var("text"),instruction=const("") if observer else get(inputs,"/instruction"),sourceScore=get(inputs,"/score",None))
    capture=branch(compare("eq",length(var("localeSpans")),const(0)),capture,merge(capture,record(localeSpans=var("localeSpans"))))
    span_input=get(inputs,"/localeSpans",None)
    context_input=get(inputs,"/pronunciationContext",None)
    routed=branch(compare("eq",length(var("localeSpans")),const(0)),
        call("voice.pronunciation-route",var("text"),var("encoded"),var("requestedLocale"),context_input,const(None)),
        call("voice.multilingual-pronunciation",var("text"),var("localeSpans"),capture,
            branch(compare("eq",context_input,const(None)),const([]),context_input),get(inputs,"/seed")))
    supplied_transcript=get(inputs,"/transcript",None)
    transcript_unspecified=branch(compare("eq",supplied_transcript,const(None)),const(True),
        compare("eq",length(supplied_transcript),const(0)))
    text_inputs=[
        ("source_transcription", branch(and_(compare("ne", var("source"), const(None)),transcript_unspecified),transcription,const(None))),
        ("text", branch(transcript_unspecified,
            branch(compare("eq", var("source_transcription"), const(None)), get(inputs, "/instruction"), get(var("source_transcription"), "/text")),supplied_transcript)),
    ]
    if observer:
        from .voice_alignment_observer import transcript_bindings
        text_inputs=transcript_bindings(namespace,entries["transcript_decode"],inputs,observer["maximumTextBytes"])
    values = [
        ("requestedLocale",require(or_(compare("eq",requested_locale,const(None)),compare("in",requested_locale,const(supported_locales))),
            requested_locale,"requested-vocal-locale-has-no-admitted-phonological-route")),
        ("mode_input",get(inputs,"/deliveryMode",None)),
        ("deliveryMode",branch(compare("eq",var("mode_input"),const(None)),const("auto"),var("mode_input"))),
        ("deliveryMode", require(compare("in", var("deliveryMode"), const(["auto", "speech", "singing"])),
            var("deliveryMode"), "typed-E06-delivery-mode")),
        ("source_handles", array(get(inputs,"/audioResource")) if observer else get(inputs, "/nativeInputs/source", [])),
        ("source", branch(compare("eq", length(var("source_handles")), const(0)), const(None), source_audio)),
        *text_inputs,
        ("text", require(and_(compare("gt", length(var("text")), const(0)), compare("le", length(var("text")), const(plan["maximum_transcript_characters"]))), var("text"), "complete-vocal-transcript-resource-profile")),
        ("localeSpans",call("voice.locale-spans",var("text"),branch(compare("eq",span_input,const(None)),const([]),span_input))),
        ("encoded", get(native_invocation(namespace, entries["context"], record(captured_context=branch(or_(compare("eq",requested_locale,const(None)),
            compare("gt",length(var("localeSpans")),const(0))),
            capture,merge(capture,record(locale=requested_locale))))), "/result")),
        ("pronunciationRoute", routed),
        ("pronunciationChoice", call("choose",get(var("pronunciationRoute"),"/decoded"),get(inputs,"/seed"),const(True))),
        ("pronunciation", get(var("pronunciationChoice"),"/value")),
        ("pronunciationAuthority",merge(record(requestedLocale=var("requestedLocale"),effectiveLocale=get(var("pronunciation"),"/language"),
            route=get(var("pronunciationRoute"),"/authority"),fallback=get(var("pronunciationRoute"),"/latticeFallback"),
            sourceRevision=get(var("pronunciationRoute"),"/sourceRevision")),
            branch(compare("eq",length(var("localeSpans")),const(0)),const({}),record(localeSpans=var("localeSpans"),
                spanAuthorities=get(var("pronunciationRoute"),"/spanAuthorities",[]),effectiveLocales=get(var("pronunciation"),"/languages",[]))))),
        ("phonology_order", monotone),
        ("coverage", require(covered, const(True), "complete-literal-pronunciation-coverage")),
    ]
    if observer:
        from .voice_alignment_observer import output
        return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,
            "body":bind(values,output(inputs,observer))}
    values.extend([
        ("score", branch(compare("eq", get(inputs, "/score", None), const(None)),
            branch(compare("eq", var("deliveryMode"), const("speech")), const({"kind":"speech","notes":[]}),
                get(call("choose", get(native_invocation(namespace, entries["score"], record(captured_context=merge(
                    record(transcript=var("text"), instruction=get(inputs, "/instruction"), pronunciation=var("pronunciation")),
                    branch(compare("eq", var("deliveryMode"), const("auto")), const({}), record(deliveryMode=var("deliveryMode")))))), "/result"),
                    get(inputs, "/seed"), get(inputs, "/deterministic")), "/value")), get(inputs, "/score"))),
        ("score", call("voice.validate-score", var("score"), var("text"))),
        ("score", require(or_(compare("eq", var("deliveryMode"), const("auto")), compare("eq", var("deliveryMode"), get(var("score"), "/kind"))),
            var("score"), "requested-delivery-mode-must-match-the-actual-validated-score")),
        ("timeline", branch(compare("eq", get(var("score"), "/kind"), const("singing")), sung, const(None))),
        ("phone_values", branch(compare("eq", var("timeline"), const(None)), map_(units, "unit", get(var("unit"), "/phone")),
            map_(get(var("timeline"), "/segments"), "segment", get(var("segment"), "/phone")))),
        ("phones", call("padded_tokens", var("phone_values"), const(capacity))),
        ("performance_inputs", record(tokens=var("phones"), native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"))),
        ("performance", branch(compare("eq", var("timeline"), const(None)),
            get(native_invocation(namespace, entries["performance"], var("performance_inputs")), "/result/outputs"),
            get(native_invocation(namespace, entries["singing_performance"], merge(var("performance_inputs"), record(
                note_hz=vector(map_(get(var("timeline"), "/segments"), "segment", get(var("segment"), "/frequency_hz")), capacity, 30.0),
                note_frames=duration))), "/result/outputs"))),
        ("timeline", branch(compare("eq", var("timeline"), const(None)), call("voice.speech-timeline", units, var("performance")), var("timeline"))),
        ("source", branch(compare("eq", var("source"), const(None)), const(None), merge(var("source"), record(
            alignment=call("voice.ctc", get(var("source"), "/logits"), var("phone_values"), get(var("source"), "/audio/shape/2")), transcription=var("source_transcription"))))),
        ("timeline", branch(and_(compare("ne", var("source"), const(None)), get(inputs, "/preserveTiming")),
            merge(var("timeline"), record(segments=alignment_rows, samples=get(var("source"), "/alignment/samples"), sourceAlignment=get(var("source"), "/alignment"))), var("timeline"))),
        ("performance", merge(var("performance"), record(duration=duration, start=start, end=end))),
        ("typed_performance", call("voice.typed-performance", var("timeline"), var("pronunciation"), var("performance"), get(var("score"), "/kind"))),
        ("typed_performance", merge(var("typed_performance"), record(articulatoryTrajectory={"op":"signal.gesture-trajectory",
            "model":const(plan["gesture_model"]), "performance":var("typed_performance"), "policy":const(plan["gesture_policy"])}))),
        ("identity_binding", get(inputs, "/voiceIdentity", None)),
    ])
    mask = record(shape=const([1, 1, 1, capacity]), values=map_(range_(const(capacity)), "i",
        branch(compare("lt", var("i"), length(var("phone_values"))), const(1), const(0))))
    flow_inputs = record(state=var("initial"), native=get(var("condition"), "/context"), native_mask=get(var("condition"), "/mask"), time=const({"shape": [1], "values": [0]}))
    standalone = bind([
        ("condition", get(native_invocation(namespace, entries["performance_context"], merge(var("performance"), record(
            native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask"), identity=get(var("performance"), "/acoustic"), phone_mask=mask))), "/result/outputs")),
        ("initial", {"op": "random", "seed": get(inputs, "/seed"), "stream": "owned-vocal-waveform", "shape": const(plan["latent_shape"]), "distribution": "normal"}),
        ("latent", branch(compare("eq", var("source"), const(None)),
            get(native_invocation(namespace, entries["flow"], flow_inputs), "/result/outputs/state"),
            get(native_invocation(namespace, entries["flow_source"], merge(flow_inputs, record(source=get(var("source"), "/latent")))), "/result/outputs/state"))),
        ("decoded_audio", get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media")),
    ], record(signal=call("voice.crop", var("decoded_audio"), get(var("timeline"), "/samples")), latent=var("latent"), vocalState=const(None), canonicalIdentity=const(None)))
    controlled_request = {"op":"not", "value":all_(get(var("score"), "/notes"), "note", compare("eq",
        length(keys(get(var("note"), "/pitch_control", {}))), const(0)))}
    if contour_available:
        controlled = bind([
            ("active", call("voice.contour-control-rows", var("timeline"), get(var("typed_performance"), "/pitch"))),
            ("tensors", call("voice.contour-context-inputs", var("active"), var("performance"))),
            ("condition", get(native_invocation(namespace, entries["contour_context"], merge(var("tensors"), record(
                native=get(var("encoded"), "/context"), native_mask=get(var("encoded"), "/mask")))), "/result/outputs")),
            ("initial", {"op":"random","seed":get(inputs,"/seed"),"stream":"owned-vocal-waveform",
                "shape":const(plan["latent_shape"]),"distribution":"normal"}),
            ("latent", branch(compare("eq",var("source"),const(None)),
                get(native_invocation(namespace, entries["contour_flow"], flow_inputs), "/result/outputs/state"),
                get(native_invocation(namespace, entries["contour_flow_source"], merge(flow_inputs, record(source=get(var("source"), "/latent")))), "/result/outputs/state"))),
            ("decoded_audio", get(native_invocation(namespace, entries["codec"], record(latent=var("latent"))), "/result/outputs/media")),
        ], record(signal=call("voice.crop", var("decoded_audio"), get(var("timeline"), "/samples")), latent=var("latent"), vocalState=const(None),
            canonicalIdentity=const(None), contourConditioning=record(frames=var("active"), authority=const("requested-performance"),
                receiverAdaptation=const(False), pitchFidelity=const("independent-waveform-measurement-required"))))
        standalone = branch(controlled_request, controlled, standalone)
    else:
        standalone = require({"op":"not", "value":controlled_request}, standalone, "continuous-performance-must-be-bound-to-an-owned-contour-conditioned-flow")
    values.extend([
        ("realized", branch(compare("eq", var("identity_binding"), const(None)), standalone,
            call("voice.character", var("identity_binding"), var("typed_performance"), get(inputs, "/seed")))),
        ("encoded_output", get(native_invocation(namespace, entries["export"], record(media=get(var("realized"), "/signal"))), "/result")),
        ("encoded_flac", get(native_invocation(namespace, entries["export_flac"], record(media=get(var("realized"), "/signal"))), "/result")),
    ])
    pitch_observation = const({"state":"unavailable-no-calibrated-native-pitch-instrument"})
    if "pitch_observation" in entries:
        typed = var("typed_performance")
        observed = bind([
            ("observed_wav", get(native_invocation(namespace, entries["source_decode"],
                record(bytes=get(var("encoded_output"), "/bytes"),track=const(None))), "/result")),
            ("exact_export", require(and_(compare("eq",get(var("observed_wav"),"/sampleRate"),get(typed,"/sampleRate")),
                compare("eq",get(var("observed_wav"),"/audio/shape/2"),get(typed,"/sampleCount")),
                compare("eq",get(var("observed_wav"),"/sourceSha256"),get(var("encoded_output"),"/sha256"))),
                const(True),"independent-voice-observation-requires-the-actual-export-and-complete-sample-clock")),
            ("pitch_measurement", get(native_invocation(namespace, entries["pitch_observation"], record(
                audio=get(var("observed_wav"),"/audio"),sampleRate=get(var("observed_wav"),"/sampleRate"),pitch=get(typed,"/pitch"),
                voicing=get(typed,"/voicing"),units=get(typed,"/units"))), "/result/measurement")),
        ], merge(var("pitch_measurement"),record(decodedWaveformSha256=get(var("observed_wav"),"/sourceSha256"),
            evidenceScope=const("independently-observed-WAV-not-owner-or-identity-acceptance"))))
        pitch_observation = branch(or_(const(plan.get("measure_all_vocal_pitch",False)),controlled_request),observed,
            const({"state":"calibrated-instrument-available-not-requested"}))
    values.append(("pitchVerification",pitch_observation))
    retained = record(transcript=var("text"), pronunciation=var("pronunciation"),pronunciationAuthority=var("pronunciationAuthority"),
        # Preserve actual decoder evidence without interpreting a path cost as a calibrated probability.
        pronunciationChoice=var("pronunciationChoice"),
        deliveryMode=var("deliveryMode"), score=var("score"), timeline=var("timeline"),
        performance=var("typed_performance"), acousticPerformance=var("performance"), realization=var("realized"), source=var("source"),
        pitchVerification=var("pitchVerification"),seed=get(inputs, "/seed"), ownedOperations=const(entries), empiricalAcceptance=const("pending"))
    body = bind(values, native_result("E06", namespace, plan, payload=record(sampleRate=const(plan["sample_rate"]), samples=get(var("timeline"), "/samples"),
        transcript=var("text"), pronunciation=var("pronunciation"),pronunciationAuthority=var("pronunciationAuthority"), score=var("score"),
        performance=var("typed_performance"), identity=var("identity_binding"),
        pitchVerification=var("pitchVerification")),
        construction=retained, encoded=var("encoded_output"), format_="wav", medium="media:audio", alternate_exports=(("flac", var("encoded_flac")),)))
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": functions, "body": body}
