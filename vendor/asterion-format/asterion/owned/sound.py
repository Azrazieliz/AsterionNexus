"""Owned sound structure, musical form, causal events and acoustic operators.

Learned proposals and waveforms remain E05-owned. Exact score clocks, modal
responses and room propagation act on those actual native proposals/signals;
they do not provide canned audio in place of acquired production competence.
"""
from __future__ import annotations

from fractions import Fraction
from itertools import product
import math
import random
import numpy as np
import torch

from .contracts import OwnedFault, canonical, digest
from .resolver import object_schema
from .structured import DecodePolicy, decode_values, validate
from . import dsp


def clock(value):
    if isinstance(value, dict):
        value = Fraction(value["numerator"], value["denominator"])
    return Fraction(str(value)) if isinstance(value, float) else Fraction(value)


CHANNEL_LAYOUTS = (("M",), ("FL","FR"), ("FL","FR","FC"), ("FL","FR","BL","BR"),
                   ("FL","FR","FC","BL","BR"), ("FL","FR","FC","LFE","BL","BR"),
                   ("FL","FR","FC","LFE","BC","SL","SR"), ("FL","FR","FC","LFE","BL","BR","SL","SR"))


def signal_graph_schema(*, maximum_nodes, maximum_edges, text_bytes=4096):
    """The owned score decoder may construct this actual executable routing graph."""
    label = {"type":"string","minLength":1,"maxLength":text_bytes}
    number = {"type":"number","maxDigits":20}
    positive = {**number,"minimum":0}
    count = {"type":"integer","minimum":0,"maxDigits":18}
    channels = {**count,"minimum":1,"maximum":8}
    array = lambda item,maximum,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":maximum}
    coefficients = object_schema({"a":array(number,3,3),"b":array(number,3,3)})
    effect = {"oneOf":[object_schema({"kind":{"const":"sum"}}),
        object_schema({"kind":{"const":"biquad"},"coefficients":coefficients}),
        object_schema({"kind":{"const":"tanh"},"drive":positive,"ceiling":positive}),
        object_schema({"kind":{"const":"compressor"},"threshold":positive,"ratio":{**number,"minimum":1},
                       "attackSeconds":positive,"releaseSeconds":positive,"makeupGain":positive})]}
    edge = object_schema({"from":label,"delaySamples":count,"gain":positive,
                          "matrix":array(array(number,8,1),8,1)})
    node = object_schema({"id":label,"channels":channels,"inputs":array(edge,maximum_edges,1),
                          "tailSamples":count,"effect":effect})
    return object_schema({"schema":{"const":"asterion.signal-graph/1"},"sampleRate":{**count,"minimum":1},
                          "channelLayout":{"enum":[list(layout) for layout in CHANNEL_LAYOUTS]},
                          "nodes":array(node,maximum_nodes,1),"output":label})


def structure_schema(*, maximum_events, maximum_sections, maximum_sources, text_bytes=4096,
                     maximum_graph_nodes=None, maximum_graph_edges=None,causal_graph=None,physical_acoustics=None,event_excitation=False):
    label = {"type": "string", "minLength": 1, "maxLength": text_bytes}
    number = {"type": "number", "maxDigits": 20}
    positive = {**number, "minimum": 0}
    array = lambda item, count, minimum=0: {"type": "array", "items": item, "minItems": minimum, "maxItems": count}
    vector = array(number, 3, 3)
    control = object_schema({"time": positive, "gain": positive})
    source = object_schema({"id": label, "kind": label, "description": label,
                            "position": vector, "pan": {**number, "minimum": -1, "maximum": 1},
                            "gain": array(control, maximum_events, 1)})
    from .sound_voice import vocal_schema
    source["properties"]["vocal"]={"oneOf":[{"type":"null"},vocal_schema(maximum_events=maximum_events,maximum_sections=maximum_sections,text_bytes=text_bytes)]}
    if physical_acoustics is not None:
        from .acoustics_native import acoustic_schema
        source["properties"]["acoustic"]={"oneOf":[{"type":"null"},acoustic_schema(physical_acoustics,text_bytes)]}
    if event_excitation:
        # A one-shot event law belongs to this score's actual source, not a
        # host prompt or recorded exemplar. Existing source grammars remain valid.
        source["properties"]["excitation"] = {"oneOf": [{"type":"null"},
            object_schema({"kind":{"const":"fractional-pluck"},
                "retention":{**number,"exclusiveMinimum":0,"exclusiveMaximum":1}}),
            object_schema({"kind":{"const":"damped-strike"}, "frequencyHz":{**number,"exclusiveMinimum":0},
                "decaySeconds":{**number,"exclusiveMinimum":0}, "phaseRadians":number})]}
    # Event identity remains extensible. The established "note" kind retains
    # its actual pitch invariant; a physical/nonmusical event need not pretend
    # to be a member of a fixed creative taxonomy.
    event = object_schema({"id": label, "source": label, "kind": label,
        "start": positive, "duration": positive, "frequency_hz": {"oneOf": [{"type": "null"}, positive]},
        "amplitude": positive, "articulation": label, "causes": array(label, maximum_events),
        "harmonic_role": label, "gesture": label})
    optional=lambda value:{"oneOf":[{"type":"null"},value]}
    section = object_schema({"id": label, "start": positive, "duration": positive, "purpose": label,
                             "meter_numerator": optional({"type": "integer", "minimum": 1, "maxDigits": 18}),
                             "meter_denominator": optional({"type": "integer", "minimum": 1, "maxDigits": 18}),
                             "tempo_bpm": optional({**number,"exclusiveMinimum":0}), "tonal_context": optional(label),
                             "motif_relations": array(label, maximum_sections)})
    schema = object_schema({"sources": array(source, maximum_sources, 1), "events": array(event, maximum_events, 1),
                          "sections": array(section, maximum_sections, 1), "intent": label})
    if event_excitation:
        from .sound_harmony_native import harmony_schema
        schema["properties"]["voiceLeading"]={"oneOf":[{"type":"null"},harmony_schema(maximum_events,label)]}
    graph_nodes = maximum_events if maximum_graph_nodes is None else maximum_graph_nodes
    graph_edges = maximum_events + maximum_sources if maximum_graph_edges is None else maximum_graph_edges
    schema["properties"]["signalGraph"] = signal_graph_schema(maximum_nodes=graph_nodes, maximum_edges=graph_edges, text_bytes=text_bytes)
    if causal_graph is not None:
        from .signal_graph_native import graph_schema
        schema["properties"]["signalGraph"]={"oneOf":[schema["properties"]["signalGraph"],graph_schema(
            maximum_nodes=graph_nodes,maximum_edges=graph_edges,text_bytes=text_bytes,policy=causal_graph)]}
    return schema


def verify_structure(score, *, samples, sample_rate, budget):
    if type(samples) is not int or type(sample_rate) is not int or samples <= 0 or sample_rate <= 0:
        raise OwnedFault("invalid_clock", "Sound duration and sample clock are mandatory")
    extent = score.get("renderExtent")
    if extent is not None:
        if extent.get("sampleRate") != sample_rate or extent.get("sampleCount") != samples or any(type(extent.get(key)) is not int for key in ("formSamples", "tailSamples", "sampleCount")) or extent["tailSamples"] < 0 or extent["formSamples"] <= 0 or extent["formSamples"] + extent["tailSamples"] != samples:
            raise OwnedFault("invalid_clock", "Native source-tail extent differs from its actual form/sample clock")
    end = Fraction(samples if extent is None else extent["formSamples"], sample_rate)
    source_ids = [source["id"] for source in score["sources"]]
    event_ids = [event["id"] for event in score["events"]]
    if len(set(source_ids)) != len(source_ids) or len(set(event_ids)) != len(event_ids):
        raise OwnedFault("conflicting_score", "Sound source/event identity is duplicated")
    event_by_id = {event["id"]: event for event in score["events"]}
    trace = []
    for event in score["events"]:
        budget.charge(work=1 + len(event["causes"]))
        start, duration = clock(event["start"]), clock(event["duration"])
        if event["source"] not in source_ids or start < 0 or duration <= 0 or start + duration > end:
            raise OwnedFault("invalid_score", "Sound event lies outside its actual source/time domain", event=event["id"])
        if event["frequency_hz"] is not None and not 0 < event["frequency_hz"] < sample_rate / 2:
            raise OwnedFault("invalid_score", "Source pitch exceeds the native sampled bandwidth", event=event["id"])
        if event["kind"] == "note" and event["frequency_hz"] is None:
            raise OwnedFault("invalid_score", "Musical note has no actual pitch")
        for cause in event["causes"]:
            if cause == event["id"] or cause not in event_by_id or clock(event_by_id[cause]["start"]) >= start:
                raise OwnedFault("conflicting_causality", "Sound cause must be an earlier actual event", event=event["id"], cause=cause)
        trace.append({"event": event["id"], "sample_start": [*(start * sample_rate).as_integer_ratio()],
                      "sample_duration": [*(duration * sample_rate).as_integer_ratio()], "causes": event["causes"]})
    sections = sorted(score["sections"], key=lambda s: (clock(s["start"]), s["id"]))
    if len({s["id"] for s in sections}) != len(sections):
        raise OwnedFault("conflicting_score", "Musical/form section identity is duplicated")
    cursor = Fraction(0)
    for section in sections:
        metre=(section["meter_numerator"],section["meter_denominator"])
        if (metre[0] is None)!=(metre[1] is None) or any(value is not None and (type(value) is not int or value<=0) for value in metre):
            raise OwnedFault("invalid_clock", "A metrical section needs its actual complete metre; nonmetrical sources may declare neither")
        if clock(section["start"]) != cursor or clock(section["duration"]) <= 0 or section["tempo_bpm"] is not None and clock(section["tempo_bpm"]) <= 0:
            raise OwnedFault("incomplete_structure", "Long-form source sections must continuously cover the admitted interval")
        cursor += clock(section["duration"])
    if cursor != end:
        raise OwnedFault("incomplete_structure", "Native form does not cover the exact requested duration")
    return trace


def artist_score(native, proposal, *, sample_rate, maximum_samples, budget):
    """Preserve actual Artist notes/form while E05 realizes native sources."""
    from copy import deepcopy
    score, timing, tuning = native["score"], native["clock"], native["pitch"]
    tempo, ticks = clock(timing["tempoBeatsPerMinute"]), timing["ticksPerBeat"]
    unit = timing["beatUnit"]
    if tempo <= 0 or type(ticks) is not int or ticks <= 0 or ticks != score["ticksPerBeat"] or not isinstance(unit, (list, tuple)) or len(unit) != 2 or any(type(x) is not int or x <= 0 for x in unit):
        raise OwnedFault("invalid_clock", "Artist has no complete explicit tempo/beat/tick clock")
    beat = Fraction(*unit)
    if list(beat.as_integer_ratio()) != list(unit) or list(score["metre"]["beatUnit"]) != list(unit):
        raise OwnedFault("semantic_incompatibility", "Artist source metre and tempo beat authority disagree")
    if tuning["referenceFrequencyHz"] <= 0 or tuning["semitonesPerOctave"] <= 0 or not all(math.isfinite(float(tuning[key])) for key in ("referencePitch", "referenceFrequencyHz", "semitonesPerOctave")):
        raise OwnedFault("invalid_tuning", "Artist native pitch convention is incomplete")
    seconds = lambda value: clock(value) * 60 / (tempo * ticks)
    exact = lambda value: {"numerator": value.numerator, "denominator": value.denominator}
    result = deepcopy(proposal)
    roles = {event["role"] for event in score["events"]} | {voice["role"] for voice in score["arrangement"]["voices"]}
    if not roles <= {source["id"] for source in result["sources"]}:
        raise OwnedFault("unaccepted_candidate", "The learned source proposal does not realize every actual Artist role", roles=sorted(roles))
    source_operators = score["arrangement"].get("sourceOperators", {})
    if set(source_operators) != roles:
        raise OwnedFault("unavailable_binding", "Every actual Artist instrument role requires its admitted owned source realization", roles=sorted(roles))
    if "renderTailSeconds" not in timing:
        raise OwnedFault("unknown_extent", "Artist source tails require their actual explicit clock allowance")
    tail = clock(timing["renderTailSeconds"])
    if tail < 0:
        raise OwnedFault("invalid_clock", "Artist source-tail allowance cannot be negative")
    events = []
    for index, event in enumerate(score["events"]):
        budget.charge(work=1)
        frequency = tuning["referenceFrequencyHz"] * 2 ** ((event["pitch"] - tuning["referencePitch"]) / tuning["semitonesPerOctave"])
        events.append({"id": digest({"source": native["source"], "event": event, "index": index}),
            "source": event["role"], "kind": "note", "start": exact(seconds(event["startTick"])), "duration": exact(seconds(event["durationTicks"])),
            "frequency_hz": frequency, "amplitude": event["velocity"], "articulation": event["articulation"],
            "causes": [], "harmonic_role": event["role"], "gesture": event["articulation"], "nativeArtistEvent": deepcopy(event)})
    sections = []
    for ordinal,section in enumerate(score["sections"]):
        sections.append({"id": digest({"source": native["source"], "section": section,"ordinal":ordinal}),
            "start": exact(seconds(section["startBar"] * score["metre"]["beatsPerBar"] * ticks)),
            "duration": exact(seconds(section["bars"] * score["metre"]["beatsPerBar"] * ticks)), "purpose": section["state"],
            "meter_numerator": score["metre"]["beatsPerBar"] * beat.numerator, "meter_denominator": beat.denominator,
            "tempo_bpm": exact(tempo), "tonal_context": score["era"], "motif_relations": [], "nativeArtistSection": deepcopy(section)})
    if not sections:
        raise OwnedFault("invalid_score", "Artist has no actual temporal form")
    form_samples = (clock(sections[-1]["start"]) + clock(sections[-1]["duration"])) * sample_rate
    tail_samples = math.ceil(tail * sample_rate)
    samples = form_samples + tail_samples
    if form_samples.denominator != 1 or not 0 < form_samples or samples > maximum_samples:
        raise OwnedFault("resource_exhausted", "Complete Artist passage needs a compatible admitted sample extent", samples=str(samples))
    # Artist-owned routing remains authoritative when present. A learned
    # receiver proposal may supply its own graph only if the Artist has none.
    artist_graph=score["signalChains"].get("graph")
    if artist_graph is not None:
        result["signalGraph"]=deepcopy(artist_graph)
    result.update(events=events,sources=[source for source in result["sources"] if source["id"] in roles], sections=sections,
                  nativeArtistAuthority=deepcopy(native), protectedArtistEventIds=[event["id"] for event in events],
                  renderExtent={"sampleRate":sample_rate,"formSamples":int(form_samples),"tailSamples":tail_samples,"sampleCount":int(samples),"tailAuthority":deepcopy(timing)},
                  canonicalAuthorityChanged=False, receiverAdaptation=False)
    return result, int(samples)


def processing_chains(native,score,additional,*,sample_rate):
    """Bind every authored Artist stage to the actual exact source role."""
    roles={source["id"] for source in score["sources"]}
    if not set(additional)<=roles:
        raise OwnedFault("invalid_audio_control","A requested processing role is not an actual source")
    original={}
    if native is not None and "ticksPerBeat" in native["score"]:
        chains=native["score"]["signalChains"]
        if chains["schema"]!="asterion.signal-chains/1" or chains["sampleRate"]!=sample_rate or not set(chains["roles"])<=roles:
            raise OwnedFault("semantic_incompatibility","Actual Artist processing representation/clock/roles differ")
        original=chains["roles"]
    return {role:[*original.get(role,()),*additional.get(role,())] for role in roles}


def plan(model, tokenizer, native, *, assets, request, budget, native_mask=None):
    limits = request.get("structure_limits", assets.get("sound_structure_limits"))
    policy = request.get("structure_policy", assets.get("sound_structure_policy"))
    if not limits or not policy:
        raise OwnedFault("unacquired", "Owned sound structure grammar/resource policy is absent")
    schema = structure_schema(**limits)
    if "score" in request:
        score = request["score"]
        if not validate(score, schema):
            raise OwnedFault("invalid_score", "Supplied native sound structure violates the exact owned value grammar")
        trace = verify_structure(score, samples=request["samples"], sample_rate=model.spec.sample_rate, budget=budget)
        tokens = tokenizer.encode(canonical(score).decode(), bos=True, eos=True)
        return {"score": score, "tokens": tokens, "causal_trace": trace, "origin": "pinned-native-score"}
    policy = policy if isinstance(policy, DecodePolicy) else DecodePolicy(**policy)
    decoded = decode_values(model.structure, tokenizer, native, schema, policy, budget, native_mask=native_mask)
    if not decoded["complete"]:
        raise OwnedFault("resumable_pause", "Sound structural decode frontier remains incomplete", decode=decoded)
    candidates, rejected = [], []
    for candidate in decoded["values"]:
        try:
            value, samples = candidate["value"], request["samples"]
            if request.get("nativeScore") is not None and "ticksPerBeat" in request["nativeScore"]["score"]:
                value, samples = artist_score(request["nativeScore"], value, sample_rate=model.spec.sample_rate, maximum_samples=request["maximum_output_samples"], budget=budget)
            trace = verify_structure(value, samples=samples, sample_rate=model.spec.sample_rate, budget=budget)
            candidates.append(({**candidate, "value": value, "samples": samples}, trace))
        except OwnedFault as failure:
            rejected.append({"value": candidate["value"], "code": failure.code, "details": failure.details})
    if not candidates:
        raise OwnedFault("unaccepted_candidate", "Owned sound proposals did not satisfy their native clock/causality", rejected=rejected)
    if request.get("deterministic") and len(candidates) != 1:
        raise OwnedFault("ambiguous", "Distinct actual sound forms require an explicit selection", choices=[c[0]["value"] for c in candidates])
    best = max(c[0]["log_probability"] for c in candidates)
    candidate, trace = random.Random(request["seed"]).choices(candidates, [math.exp(c[0]["log_probability"] - best) for c in candidates])[0]
    return {"score": candidate["value"], "tokens": candidate["tokens"], "samples": candidate["samples"], "causal_trace": trace,
            "origin": "owned-structural-inference", "rejected": rejected}


def modal_response(excitation, modes, sample_rate, budget, *, state=None):
    """Damped physical eigenmodes, driven by actual native contact/excitation.

    Each second-order oscillator is exactly discretized at the sample clock.
    Frequencies, damping, participation and mass belong to the source file; no
    named instrument is replaced by a fixed timbre preset.
    """
    excitation = dsp.waveform(excitation)
    if excitation.shape[1] != 1 or sample_rate <= 0 or not modes:
        raise OwnedFault("invalid_acoustics", "Modal construction needs a mono excitation and actual material eigenmodes")
    memory = np.zeros((len(modes), 2)) if state is None else np.asarray(state, dtype=np.float64).copy()
    if memory.shape != (len(modes), 2) or not np.isfinite(memory).all():
        raise OwnedFault("invalid_acoustics", "Modal continuation state differs")
    response = np.zeros(len(excitation), dtype=np.float64)
    budget.charge(work=len(excitation) * len(modes) * 12, reserve=len(excitation) * 8)
    try:
        for index, mode in enumerate(modes):
            frequency, damping, mass, coupling = (float(mode[k]) for k in ("frequency_hz", "damping_ratio", "effective_mass", "participation"))
            if not all(map(math.isfinite, (frequency, damping, mass, coupling))) or not 0 < frequency < sample_rate / 2 or not 0 <= damping < 1 or mass <= 0:
                raise OwnedFault("invalid_acoustics", "Underdamped modal parameters violate their physical domain")
            omega = 2 * math.pi * frequency
            wd, alpha = omega * math.sqrt(1 - damping * damping), damping * omega
            decay, angle = math.exp(-alpha / sample_rate), wd / sample_rate
            cs, sn = math.cos(angle), math.sin(angle)
            a00, a01 = decay * (cs + alpha / wd * sn), decay * sn / wd
            a10, a11 = -decay * omega * omega * sn / wd, decay * (cs - alpha / wd * sn)
            # Constant-force input integral A^-1(exp(Ah)-I)B.
            b1 = -a10 / (omega * omega * mass)
            b0 = (1 - a11 - 2 * alpha * b1 * mass) / (omega * omega * mass)
            position, velocity = memory[index]
            for sample, force in enumerate(excitation[:, 0]):
                position, velocity = a00 * position + a01 * velocity + b0 * force, a10 * position + a11 * velocity + b1 * force
                response[sample] += coupling * position
            memory[index] = (position, velocity)
        return response[:, None].astype(np.float32), memory
    finally:
        budget.release(len(excitation) * 8)


def room_response(dimensions, source, receivers, walls, sample_rate, duration, budget, *, order, sound_speed=343.0, air_absorption=0.0, fractional_support=16):
    """Image-source propagation for an actual rectangular physical room.

    Six independent reflection coefficients and fractional sample delays retain
    direct/early reflection paths. Every path and omitted-order boundary is
    reported, allowing the acquired residual model to represent diffuse tails.
    """
    dimensions, source, receivers = np.asarray(dimensions, dtype=float), np.asarray(source, dtype=float), np.asarray(receivers, dtype=float)
    if dimensions.shape != (3,) or source.shape != (3,) or receivers.ndim != 2 or receivers.shape[1] != 3 or len(walls) != 6:
        raise OwnedFault("invalid_acoustics", "Room/source/receiver frames differ")
    if not all(np.isfinite(v).all() for v in (dimensions, source, receivers)) or np.any(dimensions <= 0) or np.any(source <= 0) or np.any(source >= dimensions) or np.any(receivers <= 0) or np.any(receivers >= dimensions):
        raise OwnedFault("invalid_acoustics", "Actual source/receivers must lie within the declared room")
    if order < 0 or sound_speed <= 0 or air_absorption < 0 or fractional_support <= 0 or any(not 0 <= wall <= 1 for wall in walls):
        raise OwnedFault("invalid_acoustics", "Propagation controls violate the admitted physical domain")
    count = math.ceil(clock(duration) * sample_rate)
    if count <= 0:
        raise OwnedFault("invalid_clock", "Room response has no retained time interval")
    impulse = np.zeros((count, len(receivers)), dtype=np.float64)
    paths = []
    budget.charge(work=(2 * order + 1) ** 3 * 8, reserve=count * len(receivers) * 8)
    for image_index in product(range(-order, order + 1), repeat=3):
        for parity in product((0, 1), repeat=3):
            reflections = [abs(2 * image_index[a] - parity[a]) for a in range(3)]
            if sum(reflections) > order:
                continue
            image = 2 * dimensions * np.asarray(image_index) + (1 - 2 * np.asarray(parity)) * source
            reflection = math.prod(walls[2*a] ** abs(image_index[a] - parity[a]) * walls[2*a+1] ** abs(image_index[a]) for a in range(3))
            for channel, receiver in enumerate(receivers):
                distance = float(np.linalg.norm(receiver - image))
                if distance <= 0:
                    raise OwnedFault("singular_acoustics", "Coincident point source and receiver require a finite-source model")
                delay = distance * sample_rate / sound_speed
                amplitude = reflection * math.exp(-air_absorption * distance) / (4 * math.pi * distance)
                center = math.floor(delay)
                indices = np.arange(center - fractional_support, center + fractional_support + 1)
                x = indices - delay
                taps = np.sinc(x) * np.where(abs(x) < fractional_support, 0.5 + 0.5 * np.cos(np.pi * x / fractional_support), 0)
                normalization = taps.sum()
                if abs(normalization) <= 1e-14:
                    raise OwnedFault("numerical_domain", "Fractional acoustic delay is singular")
                valid = (indices >= 0) & (indices < count)
                impulse[indices[valid], channel] += amplitude * taps[valid] / normalization
                budget.charge(work=len(indices))
                paths.append({"image": list(image_index), "parity": list(parity), "receiver": channel,
                              "distance": distance, "delay_samples": delay, "gain": amplitude})
    budget.release(count * len(receivers) * 8)
    return impulse.astype(np.float32), {"paths": paths, "maximum_reflection_order": order,
                                       "unmodeled": "higher-order and non-specular response"}
