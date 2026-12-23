"""Typed vocal performance and actual source/filter realization.

Canonical vocal identity is the supplying Character's mechanism and native
controls. E06 supplies linguistic/music timing and renders those controls on
their declared clock. No speaker embedding is treated as an identity contract.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault


def performance_record(pronunciation, performance, *, sample_rate, sample_count, hop, registers, timeline=None, mode="speech"):
    import numpy as np
    duration = performance["duration"].detach().double().cpu().numpy()[0]
    hz = performance["hz"].detach().double().cpu().numpy()[0]
    voiced_values = performance["voiced"].detach().double().cpu().numpy()[0]
    effort_values = performance["effort"].detach().double().cpu().numpy()[0]
    register_values = performance["register_logits"].detach().double().cpu().numpy()[0].argmax(-1)
    if any(str(int(index)) not in registers for index in register_values):
        raise OwnedFault("unresolved_register", "The owned register classifier selected an unacquired native register")
    if timeline is None:
        if "start" in performance and "end" in performance:
            source_starts = performance["start"].detach().double().cpu().numpy()[0] * hop
            source_ends = performance["end"].detach().double().cpu().numpy()[0] * hop
            starts, boundaries = np.rint(source_starts).astype(np.int64), np.rint(source_ends).astype(np.int64)
            if not np.allclose(source_starts, starts, rtol=0, atol=1e-5) or not np.allclose(source_ends, boundaries, rtol=0, atol=1e-5):
                raise OwnedFault("clock_incompatibility", "Retained vocal timing is not representable on the actual sample clock")
        else:
            cumulative = np.cumsum(duration)
            if not len(cumulative) or not np.isfinite(cumulative).all() or cumulative[-1] <= 0:
                raise OwnedFault("invalid_performance", "Owned vocal timing is nonfinite or empty")
            boundaries = np.floor(cumulative / cumulative[-1] * sample_count).astype(np.int64)
            boundaries[-1] = sample_count
            starts = np.concatenate(([0], boundaries[:-1]))
        if (boundaries <= starts).any():
            raise OwnedFault("clock_incompatibility", "Vocal phone intervals cannot be represented on this sample clock")
        segments = [{"phone_index": i, "start_sample": int(start), "end_sample": int(end),
                     "frequency_hz": float(hz[i]), "register": registers[str(int(register_values[i]))], "effort": float(effort_values[i])}
                    for i, (start, end) in enumerate(zip(starts, boundaries))]
    else:
        segments = timeline["segments"]
    inventory = pronunciation["inventory"]
    units, pitch, voicing, effort, register = [], [], [], [], []
    for index, segment in enumerate(segments):
        unit = pronunciation["units"][segment["phone_index"]]
        phoneme = inventory[str(unit["phone"])]
        typed_unit = {"symbol": phoneme["symbol"], "phone": unit["phone"], "phonologicalUnit": segment["phone_index"], "features": phoneme["features"],
            "language": phoneme["language"], "startSample": segment["start_sample"], "endSample": segment["end_sample"],
            "literalSpan": [unit["start"], unit["end"]], "boundary": unit["boundary"], "stress": unit["stress"]}
        if units and units[-1]["phonologicalUnit"] == segment["phone_index"] and units[-1]["endSample"] == segment["start_sample"]:
            units[-1]["endSample"] = segment["end_sample"]
        else:
            units.append(typed_unit)
        pitch.append({"sample": segment["start_sample"], "valueHz": float(hz[index])})
        voicing.append({"sample": segment["start_sample"], "value": float(voiced_values[index])})
        effort.append({"sample": segment["start_sample"], "value": segment["effort"]})
        register.append({"sample": segment["start_sample"], "value": segment["register"]})
    if not units or units[-1]["endSample"] > sample_count:
        raise OwnedFault("invalid_performance", "Typed vocal intervals do not fit their retained clock")
    if mode == "singing":
        from .phonology import sung_pitch_knots
        pitch = sung_pitch_knots(timeline, hop)
    return {"sampleRate": sample_rate, "sampleCount": sample_count, "units": units, "pitch": pitch,
            "voicing": voicing, "effort": effort, "register": register, "mode": mode, "acousticHopSamples": hop,
            "clock": {"timeUnit": "s", "sampleRate": sample_rate, "origin": {"numerator": 0, "denominator": 1}},
            "pronunciation": pronunciation, "nativeTimeline": timeline, "canonicalIdentity": None}


def _interpolated(frames, index, left, key):
    while left + 1 < len(frames) and frames[left + 1]["sample"] <= index:
        left += 1
    right = min(left + 1, len(frames) - 1)
    a, b = frames[left], frames[right]
    fraction = 0.0 if a["sample"] == b["sample"] else (index - a["sample"]) / (b["sample"] - a["sample"])
    def field(row):
        value = row
        for component in key:
            value = value[component]
        return value
    import numpy as np
    return np.asarray(field(a), dtype=np.float64) * (1 - fraction) + np.asarray(field(b), dtype=np.float64) * fraction, left


def source_filter(state, *, seed, budget, speed_of_sound, solve_tolerance):
    """Travelling pressure waves with actual variable-area junction scattering.

    Each section has the Character-declared physical length. Fractional delays
    use first-order Thiran all-pass sections and integer circular delay lines;
    frame/sample state and losses are retained for exact continuation review.
    """
    import numpy as np
    rate, count, sections = state["sampleRate"], state["sampleCount"], state["sectionCount"]
    frames, lengths = state["frames"], np.asarray(state["sectionLengths"], dtype=np.float64)
    if type(rate) is not int or type(count) is not int or min(rate, count, sections) <= 0 or lengths.shape != (sections,):
        raise OwnedFault("invalid_vocal_state", "Character source/filter clock/section extent")
    if not math.isfinite(speed_of_sound) or speed_of_sound <= 0 or not np.isfinite(lengths).all() or (lengths <= 0).any():
        raise OwnedFault("invalid_vocal_state", "Character tract needs actual positive lengths and propagation speed")
    if state.get("sectionLengthUnit") != "m" or state.get("areaUnit") not in ("m2", "cm2"):
        raise OwnedFault("semantic_incompatibility", "Character tract units are not explicitly bound")
    branch = state.get("nasalBranch")
    oral, split = sections, None
    if branch is not None:
        oral, split = branch.get("oralSectionCount"), branch.get("afterOralSection")
        if type(oral) is not int or type(split) is not int or not 2 <= oral < sections or not 0 <= split < oral - 1:
            raise OwnedFault("invalid_vocal_state", "Character branch needs connected native oral and nasal tubes")
    if not frames or frames[0]["sample"] != 0 or frames[-1]["sample"] != count - 1:
        raise OwnedFault("invalid_vocal_state", "Character trajectories must cover the complete sample interval")
    previous = -1
    topology = [(route["id"],route["kind"]) for route in frames[0].get("noiseSources", ())]
    if len({name for name,_ in topology}) != len(topology):
        raise OwnedFault("invalid_vocal_state", "Vocal excitation source IDs must stay distinct")
    for frame in frames:
        if type(frame["sample"]) is not int or not previous < frame["sample"] < count:
            raise OwnedFault("invalid_vocal_state", "Character frame clock is not strictly ordered")
        previous = frame["sample"]
        areas = np.asarray(frame["areas"], dtype=np.float64)
        loss = np.broadcast_to(np.asarray(frame["loss"], dtype=np.float64), (sections,))
        controls = [frame["frequencyHz"], frame["voiced"], frame["glottal"]["amplitude"], frame["glottal"]["openQuotient"],
                    frame["glottal"]["spectralTilt"], frame["noise"]["amplitude"], frame["lipReflection"], frame["glottalReflection"]]
        if areas.shape != (sections,) or not np.isfinite(areas).all() or (areas <= 0).any() or not np.isfinite(controls).all():
            raise OwnedFault("invalid_vocal_state", "Character has an absent/nonfinite physical trajectory")
        if not 0 < controls[0] < rate / 2 or not 0 <= controls[1] <= 1 or not 0 < controls[3] < 1:
            raise OwnedFault("invalid_vocal_state", "Character source pitch/voicing/open quotient domain")
        if any(abs(x) >= 1 for x in controls[-2:]) or (loss < 0).any() or (loss > 1).any() or controls[2] < 0 or controls[5] < 0:
            raise OwnedFault("invalid_vocal_state", "Character waveguide passivity/source amplitude constraint")
        nasal = frame.get("nasalReflection")
        if (branch is None) != (nasal is None) or (nasal is not None and (not math.isfinite(nasal) or abs(nasal) >= 1)):
            raise OwnedFault("invalid_vocal_state", "Character nasal termination must be scoped and passive")
        if type(frame["noise"]["location"]) is not int or not 0 <= frame["noise"]["location"] < sections:
            raise OwnedFault("invalid_vocal_state", "Character turbulence location is outside the actual tract")
        route_states = frame.get("noiseSources", ())
        if [(route["id"],route["kind"]) for route in route_states] != topology:
            raise OwnedFault("invalid_vocal_state", "Vocal noise source topology changed within the same clock")
        for route in route_states:
            k, site, gain = route["kind"], route["location"], route["amplitude"]
            if (not route["id"] or k not in ("frication","release","aspiration") or type(site) is not int or
                not 0 <= site < sections or (k == "aspiration" and site != 0) or not math.isfinite(gain) or gain < 0):
                raise OwnedFault("invalid_vocal_state", "Vocal excitation route is outside its real domain")
        pulse_shape = frame["glottal"]["pulseShape"]
        if not isinstance(pulse_shape, list) and pulse_shape not in ("rosenberg", "harmonic"):
            raise OwnedFault("unavailable_native_operator", "Actual declared glottal source has no bound realization")
        if (isinstance(pulse_shape, list) and (not pulse_shape or not np.isfinite(pulse_shape).all())) or (pulse_shape == "harmonic" and not frame["glottal"].get("coefficients")):
            raise OwnedFault("unavailable_native_operator", "Harmonic vocal excitation requires actual owned pulse coefficients")
    if not math.isfinite(solve_tolerance) or not 0 < solve_tolerance < 1:
        raise OwnedFault("invalid_solver", "Waveguide numerical solve tolerance must be explicitly admitted")
    delays = lengths * rate / speed_of_sound
    integer_delays = np.floor(delays).astype(np.int64)
    fractions = delays - integer_delays
    coefficient = (1 - fractions) / (1 + fractions)
    instantaneous = bool((integer_delays == 0).any())
    network_size = 2 * sections
    memory = int(2 * integer_delays.sum() * 8 + count * 8 + sections * 128 + 2 * network_size * network_size * 8)
    budget.charge(reserve=memory)
    buffers = [[np.zeros(int(delay), dtype=np.float64) for delay in integer_delays] for _ in range(2)]
    positions = np.zeros((2, sections), dtype=np.int64)
    previous_input = np.zeros((2, sections), dtype=np.float64)
    previous_output = np.zeros((2, sections), dtype=np.float64)
    generator = np.random.default_rng(seed)
    output = np.empty((count, 1), dtype=np.float64)
    phase = 0.0
    left = 0
    previous_lip = 0.0
    if state.get("continuation") is not None:
        retained = state["continuation"]
        if (retained.get("noiseRouteIds",[]) != [name for name,_ in topology] or retained.get("noiseRouteKinds",[]) != [kind for _,kind in topology]
                or retained.get("nasalBranch") != branch) or (("sectionLengths" in retained or branch is not None) and (
                retained.get("sectionLengths") != state["sectionLengths"] or retained.get("sampleRate") != rate or
                retained.get("propagationSpeed") != speed_of_sound)):
            raise OwnedFault("invalid_continuation", "Retained vocal tract topology or propagation changed")
        phase, previous_lip = float(retained["phase"]), float(retained["radiation"])
        if not math.isfinite(phase) or not math.isfinite(previous_lip) or not 0 <= phase < 1:
            raise OwnedFault("invalid_continuation", "Retained vocal oscillator is outside its actual numerical domain")
        positions = np.asarray(retained["positions"], dtype=np.int64)
        previous_input = np.asarray(retained["allpass_input"], dtype=np.float64)
        previous_output = np.asarray(retained["allpass_output"], dtype=np.float64)
        if positions.shape != (2, sections) or previous_input.shape != (2, sections) or previous_output.shape != (2, sections):
            raise OwnedFault("invalid_continuation", "Retained vocal waveguide state extent changed")
        for direction in range(2):
            for section in range(sections):
                values = np.asarray(retained["buffers"][direction][section], dtype=np.float64)
                if values.shape != (integer_delays[section],) or not np.isfinite(values).all() or not 0 <= positions[direction, section] < max(1, integer_delays[section]):
                    raise OwnedFault("invalid_continuation", "Retained delay line differs from the native tract")
                buffers[direction][section] = values.copy()
        generator.bit_generator.state = retained["random_state"]
    try:
        for sample in range(count):
            budget.charge(work=sections * 32)
            areas, left = _interpolated(frames, sample, left, ("areas",))
            loss, _ = _interpolated(frames, sample, left, ("loss",))
            frequency, _ = _interpolated(frames, sample, left, ("frequencyHz",))
            voiced, _ = _interpolated(frames, sample, left, ("voiced",))
            amplitude, _ = _interpolated(frames, sample, left, ("glottal", "amplitude"))
            quotient, _ = _interpolated(frames, sample, left, ("glottal", "openQuotient"))
            tilt, _ = _interpolated(frames, sample, left, ("glottal", "spectralTilt"))
            noise_amplitude, _ = _interpolated(frames, sample, left, ("noise", "amplitude"))
            lip, _ = _interpolated(frames, sample, left, ("lipReflection",))
            glottis, _ = _interpolated(frames, sample, left, ("glottalReflection",))
            nasal, _ = _interpolated(frames, sample, left, ("nasalReflection",)) if branch is not None else (0.0, left)
            phase = (phase + float(frequency) / rate) % 1.0
            native = frames[left]
            if native["glottal"]["pulseShape"] == "rosenberg":
                # The actual Character controls the open/return phases. This
                # compact source is an analytic option, not a vocal model.
                opening = float(quotient) * 2 / 3
                pulse = 0.5 * (1 - math.cos(math.pi * phase / opening)) if phase < opening else (
                    math.cos(math.pi * (phase - opening) / (2 * (float(quotient) - opening))) if phase < quotient else 0.0)
            else:
                coefficients = native["glottal"]["pulseShape"] if isinstance(native["glottal"]["pulseShape"], list) else native["glottal"]["coefficients"]
                pulse = sum(float(value) * math.sin(2 * math.pi * (harmonic + 1) * phase) / (harmonic + 1) ** float(tilt)
                            for harmonic, value in enumerate(coefficients) if (harmonic + 1) * float(frequency) < rate / 2)
            known = np.empty((2, sections), dtype=np.float64)
            direct = np.zeros((2, sections), dtype=np.float64)
            for direction in range(2):
                for section in range(sections):
                    if integer_delays[section] == 0:
                        direct[direction, section] = coefficient[section]
                        known[direction, section] = previous_input[direction, section] - coefficient[section] * previous_output[direction, section]
                        continue
                    delayed = buffers[direction][section][positions[direction, section]]
                    if fractions[section] > 1e-14:
                        current = coefficient[section] * delayed + previous_input[direction, section] - coefficient[section] * previous_output[direction, section]
                        previous_input[direction, section], previous_output[direction, section] = delayed, current
                    else:
                        current = delayed
                    known[direction, section] = current
            scattering = np.zeros((network_size, network_size), dtype=np.float64)
            scattering[0, sections] = float(glottis)
            scattering[sections + oral - 1, oral - 1] = float(lip)
            if branch is not None:
                scattering[-1, sections - 1] = float(nasal)
            for section in range(sections - 1):
                if section == oral - 1:
                    continue
                if section == split:
                    incoming_areas = areas[[section, section + 1, oral]]
                    weights = incoming_areas / incoming_areas.max()
                    weights *= 2 / weights.sum()
                    scattering[np.ix_([sections + section, section + 1, oral], [section, sections + section + 1, sections + oral])] = weights[None, :] - np.eye(3)
                    continue
                reflection = (areas[section] - areas[section + 1]) / (areas[section] + areas[section + 1])
                scattering[sections + section, section] = reflection
                scattering[sections + section, sections + section + 1] = 1 - reflection
                scattering[section + 1, section] = 1 + reflection
                scattering[section + 1, sections + section + 1] = -reflection
            injection = np.zeros(network_size, dtype=np.float64)
            injection[0] = float(amplitude * voiced) * pulse
            location = native["noise"]["location"]
            turbulence = float(noise_amplitude) * generator.uniform(-math.sqrt(3), math.sqrt(3))
            injection[location] += turbulence
            injection[sections + location] -= turbulence
            if topology:
                right_frame = frames[min(left+1,len(frames)-1)]
                interval = right_frame["sample"]-native["sample"]
                weight = (sample-native["sample"])/interval if interval else 0
                for old,new in zip(native["noiseSources"],right_frame["noiseSources"]):
                    noise = generator.uniform(-math.sqrt(3),math.sqrt(3))
                    for route,fraction in ((old,1-weight),(new,weight)):
                        gain = noise*fraction*route["amplitude"]
                        injection[route["location"]] += gain
                        if route["kind"] != "aspiration":
                            injection[sections+route["location"]] -= gain
            retention = np.tile(np.broadcast_to(loss, (sections,)), 2)
            right_hand = (scattering @ known.ravel() + injection) * retention
            if instantaneous:
                budget.charge(work=network_size ** 3)
                system = np.eye(network_size) - retention[:, None] * scattering * direct.ravel()[None, :]
                try:
                    incoming = np.linalg.solve(system, right_hand)
                except np.linalg.LinAlgError as error:
                    raise OwnedFault("singular_constraint", "Actual waveguide has unsatisfied instantaneous scattering constraints") from error
                residual = np.linalg.norm(system @ incoming - right_hand, ord=np.inf)
                if residual > solve_tolerance * max(1.0, float(np.linalg.norm(right_hand, ord=np.inf))):
                    raise OwnedFault("unaccepted_candidate", "Waveguide linear solve does not satisfy its declared residual tolerance", residual=float(residual))
            else:
                incoming = right_hand
            travelling = known + direct * incoming.reshape(2, sections)
            incoming = incoming.reshape(2, sections)
            radiation = (1 + float(lip)) * travelling[0, oral - 1]
            if branch is not None:
                radiation += (1 + float(nasal)) * travelling[0, -1]
            output[sample, 0] = radiation - previous_lip
            previous_lip = radiation
            if not np.isfinite(incoming).all() or not math.isfinite(float(output[sample, 0])):
                raise OwnedFault("nonfinite_inference", "Actual Character waveguide left its numerical domain")
            for direction in range(2):
                for section in range(sections):
                    if integer_delays[section] == 0:
                        previous_input[direction, section] = incoming[direction, section]
                        previous_output[direction, section] = travelling[direction, section]
                        continue
                    buffers[direction][section][positions[direction, section]] = incoming[direction, section]
                    positions[direction, section] = (positions[direction, section] + 1) % integer_delays[section]
        return {"samples": output.astype(np.float32), "sample_rate": rate, "vocalState": state,
                "continuation": {"phase": phase, "buffers": [[row.tolist() for row in direction] for direction in buffers],
                    "positions": positions.tolist(), "allpass_input": previous_input.tolist(), "allpass_output": previous_output.tolist(),
                    "radiation": previous_lip, "random_state": generator.bit_generator.state, "nasalBranch": branch,
                    "noiseRouteIds": [name for name,_ in topology], "noiseRouteKinds": [kind for _,kind in topology],
                    "sectionLengths": state["sectionLengths"], "sampleRate": rate, "propagationSpeed": speed_of_sound},
                "identity": state["identity"], "coverage": state["coverage"], "uncertainty": state["uncertainty"]}
    finally:
        budget.release(memory)


def realize(vocal_state, context, *, seed, maximum_bytes, maximum_samples, solve_tolerance):
    import numpy as np
    from .resources import handle_from_record, audio_samples
    state = vocal_state
    if state["sampleCount"] > maximum_samples or state["sampleCount"] <= 0:
        raise OwnedFault("resource_exhausted", "Actual vocal identity realization exceeds the admitted sample extent")
    if state["mode"] == "articulatory-source-filter":
        return source_filter(state, seed=seed, budget=context.budget, speed_of_sound=state["propagationSpeed"], solve_tolerance=solve_tolerance)
    if state["mode"] != "waveform":
        raise OwnedFault("unavailable_native_operator", "Actual Character vocal mode has no realization")
    if state.get("resource"):
        handle = handle_from_record(state["resource"], role="vocal-realization")
        selected = next((candidate for candidate in context.handles if candidate == handle), None)
        if selected is None:
            raise OwnedFault("permission_denied", "Vocal resource is outside the actual pinned dependency context")
        source = context.backend.resource(selected, context.budget, maximum_bytes=maximum_bytes)
        decoded = audio_samples(source["bytes"], maximum_samples=maximum_samples)
        samples, rate = decoded["samples"], decoded["sample_rate"]
        retained = {"resource": state["resource"], "sha256": source["sha256"]}
    else:
        declared = state["samples"]
        if isinstance(declared, dict):
            samples = np.asarray(declared["values"], dtype=np.float64).reshape(declared["shape"])
        else:
            samples = np.asarray(declared, dtype=np.float64)
        if state["layout"] == "NCT":
            if samples.ndim != 3 or samples.shape[0] != 1:
                raise OwnedFault("invalid_vocal_state", "Character waveform tensor batch extent")
            samples = samples[0].T
        elif state["layout"] == "TC":
            if samples.ndim != 2:
                raise OwnedFault("invalid_vocal_state", "Character waveform channel/time extent")
        elif state["layout"] == "mono":
            if samples.ndim != 1:
                raise OwnedFault("invalid_vocal_state", "Character mono waveform extent")
            samples = samples[:, None]
        else:
            raise OwnedFault("semantic_incompatibility", "Character waveform layout is not explicitly bound")
        rate, retained = state["sampleRate"], {"nativeSamples": declared, "layout": state["layout"]}
    if rate != state["sampleRate"] or samples.shape[0] != state["sampleCount"] or samples.shape[1] != state["channels"] or not np.isfinite(samples).all():
        raise OwnedFault("invalid_vocal_state", "Actual playable vocal samples differ from their owned clock/channel contract")
    context.budget.charge(work=samples.size, reserve=samples.size * 4)
    return {"samples": samples.astype(np.float32), "sample_rate": rate, "vocalState": state,
            "nativeSource": retained, "identity": state["identity"], "coverage": state["coverage"], "uncertainty": state["uncertainty"]}
