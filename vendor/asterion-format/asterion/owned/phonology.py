"""Owned learned text→phonology and waveform→alignment for E06.

Inventories and aligned training evidence are materialized by authorized
acquisition. This frontend neither imports a pretrained speech system nor
requires a person to enter phoneme tokens when producing Voice.
"""
from __future__ import annotations

from bisect import bisect_left, bisect_right
from dataclasses import asdict
from fractions import Fraction
import math
import torch

from .contracts import OwnedFault, canonical
from .resolver import object_schema
from .structured import DecodePolicy, decode_values


def inventory_record(values, vocabulary):
    result = {}
    for row in values:
        identity = row["id"]
        if type(identity) is not int or not 1 <= identity < vocabulary or identity in result:
            raise OwnedFault("invalid_inventory", "Owned phoneme identity is outside actual vocabulary")
        if not row.get("symbol") or not row.get("language") or not row.get("features"):
            raise OwnedFault("invalid_inventory", "Owned phonological symbol requires its actual articulatory contract")
        result[identity] = dict(row)
    if not result:
        raise OwnedFault("unacquired", "Owned phonology inventory is unavailable")
    return result


def frontend_schema(inventory, text, maximum_units):
    position = {"type": "integer", "minimum": 0, "maximum": len(text), "maxDigits": 20}
    unit = object_schema({"phone": {"enum": sorted(inventory)}, "start": position, "end": position,
        "stress": {"type": "number", "minimum": 0, "maximum": 1, "maxDigits": 12},
        "boundary": {"enum": ["none", "syllable", "word", "phrase", "sentence"]}})
    return object_schema({"units": {"type": "array", "items": unit, "minItems": 1, "maxItems": maximum_units},
                          "language": {"enum": sorted({row["language"] for row in inventory.values()})}})


def lexicon_profile(value, inventory, evidence, *, maximum_scalars):
    """Bind acquired pronunciation rules to this file's actual phone inventory and evidence."""
    model, policy = value.get("model", {}), value.get("policy", {})
    if model.get("schema") != "asterion.pronunciation-lattice/1" or not model.get("revision") or not model.get("locale"):
        raise OwnedFault("unacquired", "Weighted pronunciation requires actual versioned language knowledge")
    if not model.get("phones") or any(type(phone) is not int or phone not in inventory for phone in model["phones"]):
        raise OwnedFault("incompatible_inventory", "Weighted pronunciation has an unrelated phone inventory")
    rows = model.get("rows", ())
    if not rows or any(not row.get("evidence") or not set(row["evidence"]) <= set(evidence) for row in rows):
        raise OwnedFault("unacquired", "Weighted pronunciation edges need actual retained evidence")
    for name in ("maximumAlternatives", "maximumTransitions", "maximumScalars", "maximumEdges", "ambiguityCost"):
        if type(policy.get(name)) is not int or not (0 if name == "ambiguityCost" else 1) <= policy[name] <= (1 << 64)-1:
            raise OwnedFault("invalid_profile", "Weighted pronunciation requires its exact resource and ambiguity policy", field=name)
    if policy["maximumScalars"] > maximum_scalars or policy["maximumEdges"] < len(rows):
        raise OwnedFault("invalid_profile", "Weighted pronunciation domain does not match the admitted executable profile")
    return {"model": model, "policy": policy}


def lexicon_profiles(values, inventory, evidence, *, maximum_scalars):
    """Keep distinct acquired locale authorities, not a joined default lexicon."""
    if not isinstance(values, dict) or set(values) != {"defaultLocale", "locales"}:
        raise OwnedFault("invalid_profile", "Multilingual pronunciation needs an explicit default and locale map")
    locale_map = values["locales"]
    if (not isinstance(locale_map, dict) or not locale_map or not isinstance(values["defaultLocale"],str) or
            values["defaultLocale"] not in locale_map or any(not isinstance(locale,str) or not locale or
                not isinstance(entry,dict) or not isinstance(entry.get("model"),dict) or locale!=entry["model"].get("locale")
                for locale,entry in locale_map.items())):
        raise OwnedFault("invalid_profile", "Each lexical scope must match its actual acquired locale")
    return {"defaultLocale": values["defaultLocale"], "locales": {
        locale: lexicon_profile(entry, inventory, evidence, maximum_scalars=maximum_scalars)
        for locale, entry in locale_map.items()}}
def singing_alignment_profile(value, inventory, evidence, *, capacity, maximum_notes):
    if (not isinstance(value,dict) or value.get("schema")!="asterion.sung-phonetic-alignment/1" or not value.get("revision") or
            not value.get("evidence") or not set(value["evidence"])<=set(evidence)):
        raise OwnedFault("unacquired","Sung note alignment needs an actual revision and authorized rule evidence")
    for field in ("maximumTransitions","maximumSegments","maximumNotes","maximumOnsetSamples","maximumCodaSamples","unproposedPairPenalty"):
        if type(value.get(field)) is not int or not (0 if field=="unproposedPairPenalty" else 1)<=value[field] <= (1<<64)-1:
            raise OwnedFault("invalid_profile","Sung alignment needs its exact numeric and completion bounds",field=field)
    if value["maximumSegments"]>capacity or value["maximumNotes"]>maximum_notes:
        raise OwnedFault("invalid_profile","Sung alignment cannot exceed the actual phone and score extents")
    if any(type(value.get(k)) is not bool for k in ("allowConsonantalNotes","allowRestSustain")):
        raise OwnedFault("invalid_profile","Sung alignment requires explicit policies for consonantal notes and rest-separated melismas")
    if not value.get("phones") or any(type(rule.get("phone")) is not int or rule["phone"] not in inventory for rule in value["phones"]):
        raise OwnedFault("incompatible_inventory","Sung alignment phone laws must refer to the owner's phonetic inventory")
    return value


def score_schema(*, maximum_notes, maximum_text, label_bytes):
    integer = {"type": "integer", "minimum": 0, "maxDigits": 20}
    clock = object_schema({"numerator": integer, "denominator": {**integer, "minimum": 1}})
    number = {"type": "number", "maxDigits": 20}
    note = object_schema({"id": {"type": "string", "minLength": 1, "maxLength": label_bytes}, "start": clock, "duration": clock,
        "frequency_hz": {**number, "minimum": 1}, "text_start": {**integer, "maximum": maximum_text},
        "text_end": {**integer, "maximum": maximum_text}, "effort": {**number, "minimum": 0, "maximum": 1},
        "register": {"type": "string", "minLength": 1, "maxLength": label_bytes},
        "dynamics": {**number, "minimum": 0, "maximum": 1}})
    return object_schema({"kind": {"enum": ["speech", "singing"]}, "notes": {"type": "array", "items": note, "maxItems": maximum_notes}})


def singing_schema(notes, unit_count, maximum_segments):
    if not notes or unit_count <= 0:
        raise OwnedFault("invalid_performance", "Singing alignment requires actual notes and phonological units")
    return object_schema({"segments": {"type": "array", "minItems": 1, "maxItems": maximum_segments,
        "items": object_schema({"phone_index": {"type": "integer", "minimum": 0, "maximum": unit_count - 1, "maxDigits": 20},
            "note_id": {"enum": [note["id"] for note in notes]},
            "weight": {"type": "number", "minimum": 1e-12, "maxDigits": 20}})}})


def _clock(value):
    if isinstance(value, dict):
        value = Fraction(value["numerator"], value["denominator"])
    elif not isinstance(value, Fraction):
        value = Fraction(str(value))
    return value


def note_pitch_control(note, *, sample_rate, duration_samples):
    """Validate opt-in visual/machine note controls on the real sample clock.

    These are performance instructions, never assertions of speaker reach.
    """
    control = note.get("pitch_control", {})
    if not isinstance(control, dict) or set(control) - {"vibratoRateHz", "vibratoDepthCents", "legatoSamples"}:
        raise OwnedFault("invalid_performance", "Unknown sung pitch control")
    rate = control.get("vibratoRateHz", 0)
    depth = control.get("vibratoDepthCents", 0)
    legato = control.get("legatoSamples", 0)
    if (type(rate) not in (int, float) or type(depth) not in (int, float) or type(legato) is not int or
            not 0 <= rate < sample_rate/8 or not 0 <= depth <= 1200 or (rate == 0) != (depth == 0) or
            not 0 <= legato < duration_samples or note["frequency_hz"] * 2**(depth/1200) >= sample_rate/2):
        raise OwnedFault("invalid_performance", "Sung pitch control is outside the actual score and waveform domain")
    return {"vibratoRateHz": rate, "vibratoDepthCents": depth, "legatoSamples": legato}


def sung_pitch_knots(timeline, hop):
    """Independent literal note centers, rotations and same-nucleus legato."""
    notes, by_note = timeline["notes"], {}
    for i, part in enumerate(timeline["segments"]):
        by_note.setdefault(part["note"], []).append((i, part))
    result = []
    for note in notes:
        parts = by_note[note["id"]]
        first, start = parts[0][0], parts[0][1]["start_sample"]
        end = parts[-1][1]["end_sample"]
        control = note_pitch_control(note, sample_rate=timeline["sample_rate"], duration_samples=end-start)
        depth, rate, window = (control[k] for k in ("vibratoDepthCents", "vibratoRateHz", "legatoSamples"))
        center = note["frequency_hz"]
        previous = timeline["segments"][first-1] if first else None
        lead = (window if previous and previous["end_sample"] == start and previous["phone_index"] == parts[0][1]["phone_index"]
                and previous["register"] == note["register"] else 0)
        origin = previous["frequency_hz"] if lead else center
        # A step at most 1/8 vibrato period preserves its shape independent
        # of the acoustic conditioner hop. Boundary samples are mandatory.
        step = min(hop, max(1, int(timeline["sample_rate"]/(8*rate)))) if rate else hop
        times = set(range(start, end, step)) | {start, end-1, start+lead}
        times.update(part["start_sample"] for _, part in parts)
        for sample in sorted(times):
            elapsed = sample - start
            x = min(1.0, elapsed/lead) if lead else 1.0
            x = x*x*(3-2*x)
            center_at_sample = origin * (center/origin)**x
            position = elapsed / max(1,end-start-1)
            envelope = min(1.0, 4*position, 4*(1-position))
            cents = depth * envelope * math.sin(math.tau * rate * elapsed/timeline["sample_rate"])
            result.append({"sample":sample, "valueHz":center_at_sample * 2**(cents/1200)})
    return result


def contour_control_rows(timeline, pitch, *, maximum_controls, budget=None):
    """Project a frozen contour onto bounded subphone intervals, not a changed transcript."""
    if type(maximum_controls) is not int or maximum_controls < 1:
        raise OwnedFault("invalid_profile", "Voice continuous-control capacity must be positive")
    clocks = [row["sample"] for row in pitch]
    if not clocks or any(a >= b for a, b in zip(clocks, clocks[1:])):
        raise OwnedFault("clock_incompatibility", "Vocal pitch trajectory clock is not strictly increasing")
    result = []
    for row, segment in enumerate(timeline["segments"]):
        begin, end = segment["start_sample"], segment["end_sample"]
        a, b = bisect_right(clocks, begin), bisect_left(clocks, end)
        if len(result) + b-a+1 > maximum_controls:
            raise OwnedFault("resource_exhausted", "Complete continuous performance needs a larger explicit contour profile")
        cuts = [begin, *clocks[a:b], end]
        for start, stop in zip(cuts, cuts[1:]):
            midpoint = start + (stop-start)//2
            left = bisect_right(clocks, midpoint)-1
            if left < 0:
                raise OwnedFault("clock_incompatibility", "Vocal pitch trajectory has no support for the actual phonetic clock")
            right = min(left+1, len(clocks)-1)
            weight = 0 if left == right else (midpoint-clocks[left])/(clocks[right]-clocks[left])
            base, next_hz = pitch[left]["valueHz"], pitch[right]["valueHz"]
            result.append({"phoneRow":row, "startSample":start, "endSample":stop, "valueHz":base*(next_hz/base)**weight})
        if budget is not None:
            budget.charge(work=(b-a+1)*(len(clocks).bit_length()+32))
    return result


def singing_timeline(score, mapping, pronunciation, text, *, sample_rate, maximum_samples):
    """Realize the owned alignment under exact note, phone and sample clocks.

    The learned mapper chooses consonant/vowel allocation and melismas. This
    constructor validates that proposal and apportions its actual positive
    weights; it supplies no pronunciation rules or stock melody.
    """
    notes = score["notes"]
    units = pronunciation["units"]
    if score["kind"] != "singing" or not notes:
        raise OwnedFault("invalid_performance", "A sung performance needs an actual nonempty note construction")
    by_id, previous_end = {}, Fraction(0)
    for note in notes:
        start, duration = _clock(note["start"]), _clock(note["duration"])
        if note["id"] in by_id or start < previous_end or duration <= 0:
            raise OwnedFault("invalid_performance", "Sung note identity/order/clock conflict")
        if not 0 <= note["text_start"] < note["text_end"] <= len(text):
            raise OwnedFault("invalid_performance", "Sung note has no valid literal lyric span")
        if not math.isfinite(note["frequency_hz"]) or not 0 < note["frequency_hz"] < sample_rate / 2:
            raise OwnedFault("invalid_performance", "Sung pitch is outside the actual sample domain")
        if (start * sample_rate).denominator != 1 or ((start + duration) * sample_rate).denominator != 1:
            raise OwnedFault("clock_incompatibility", "Note boundaries require an explicit supported sample clock")
        note_pitch_control(note, sample_rate=sample_rate, duration_samples=int(duration*sample_rate))
        previous_end = start + duration
        by_id[note["id"]] = note
    if previous_end * sample_rate > maximum_samples:
        raise OwnedFault("resource_exhausted", "Sung construction exceeds the admitted complete waveform extent")
    index = {note["id"]: i for i, note in enumerate(notes)}
    previous_note = previous_phone = -1
    covered = set()
    grouped = {note["id"]: [] for note in notes}
    for segment in mapping["segments"]:
        phone_index, note_id = segment["phone_index"], segment["note_id"]
        if type(phone_index) is not int or not 0 <= phone_index < len(units) or note_id not in by_id:
            raise OwnedFault("invalid_performance", "Singing mapper refers to an absent actual phone/note")
        if index[note_id] < previous_note or phone_index < previous_phone:
            raise OwnedFault("invalid_performance", "Singing mapper reverses literal or temporal order")
        unit, note = units[phone_index], by_id[note_id]
        if max(unit["start"], note["text_start"]) >= min(unit["end"], note["text_end"]):
            raise OwnedFault("invalid_performance", "Sung phone is not grounded in its note's literal lyric span")
        weight = _clock(segment["weight"])
        if weight <= 0:
            raise OwnedFault("invalid_performance", "Sung phone timing weight must be positive")
        grouped[note_id].append((phone_index, weight))
        covered.add(phone_index)
        previous_phone, previous_note = phone_index, index[note_id]
    if covered != set(range(len(units))) or any(not values for values in grouped.values()):
        raise OwnedFault("incomplete_performance", "Sung construction omits an actual phone or note")
    result = []
    for note in notes:
        start, duration = _clock(note["start"]), _clock(note["duration"])
        start_sample, end_sample = int(start * sample_rate), int((start + duration) * sample_rate)
        group = grouped[note["id"]]
        total, accrued = sum(weight for _, weight in group), Fraction(0)
        boundary = start_sample
        for phone_index, weight in group:
            accrued += weight
            endpoint = start_sample + ((end_sample - start_sample) * accrued.numerator * total.denominator) // (accrued.denominator * total.numerator)
            if endpoint <= boundary:
                raise OwnedFault("clock_incompatibility", "Actual phone allocation is below one sample; request a supported realization")
            result.append({"phone_index": phone_index, "phone": units[phone_index]["phone"], "note": note["id"],
                "start_sample": boundary, "end_sample": endpoint, "sample_rate": sample_rate,
                "frequency_hz": note["frequency_hz"], "register": note["register"], "effort": note["effort"], "dynamics": note["dynamics"],
                "literal_span": [units[phone_index]["start"], units[phone_index]["end"]]})
            boundary = endpoint
    return {"segments": result, "samples": int(previous_end * sample_rate), "sample_rate": sample_rate,
            "notes": notes, "pronunciation": pronunciation, "mapping": mapping, "mode": "singing", "exact_note_boundaries": True}


def plan_singing(model, tokenizer, text, pronunciation, native, *, assets, request, budget):
    requested_mode = request.get("deliveryMode", "auto")
    if requested_mode not in ("auto", "speech", "singing"):
        raise OwnedFault("invalid_performance", "Voice has no such typed delivery mode")
    score = request.get("score")
    if requested_mode == "speech" and score is None:
        return {"mode": "speech", "score":{"kind": "speech", "notes": []}}
    if score is not None and requested_mode not in ("auto", score["kind"]):
        raise OwnedFault("invalid_performance", "Requested delivery mode disagrees with the actual score")
    device = next(model.parameters()).device
    policy = request.get("performance_policy", assets.get("performance_policy"))
    if not policy:
        raise OwnedFault("unacquired", "Owned speech/singing planning policy is unavailable")
    policy = policy if isinstance(policy, DecodePolicy) else DecodePolicy(**policy)
    capture = {"text": text, "instruction": request.get("brief", ""), "pronunciation": pronunciation, "source_score": score}
    if requested_mode != "auto":
        capture["deliveryMode"] = requested_mode
    tokens = tokenizer.encode(canonical(capture).decode("utf-8"), bos=True, eos=True)
    context = torch.cat((native, model.intent(torch.tensor([tokens], device=device, dtype=torch.long))), 1)
    if score is None:
        decoded = decode_values(model.voice_score, tokenizer, context, score_schema(**assets["voice_score_limits"]), policy, budget)
        if not decoded["complete"] or len(decoded["values"]) != 1:
            raise OwnedFault("ambiguous_performance", "Owned vocal plan needs a supported interpretation", alternatives=decoded)
        score = decoded["values"][0]["value"]
    if requested_mode not in ("auto", score["kind"]):
        raise OwnedFault("invalid_performance", "Owned planner did not produce the requested scored delivery mode")
    if score["kind"] == "speech":
        if score["notes"]:
            raise OwnedFault("invalid_performance", "Speech plan contains unbound sung notes")
        return {"mode": "speech", "score": score}
    schema = singing_schema(score["notes"], len(pronunciation["units"]), request["maximum_units"])
    encoded = tokenizer.encode(canonical({"pronunciation": pronunciation, "score": score}).decode("utf-8"), bos=True, eos=True)
    mapping_context = torch.cat((context, model.intent(torch.tensor([encoded], device=device, dtype=torch.long))), 1)
    decoded = decode_values(model.singing_alignment, tokenizer, mapping_context, schema, policy, budget)
    if not decoded["complete"] or len(decoded["values"]) != 1:
        raise OwnedFault("ambiguous_performance", "Sung phoneme/note mapping remains unresolved", alternatives=decoded)
    timeline = singing_timeline(score, decoded["values"][0]["value"], pronunciation, text,
        sample_rate=model.spec.sample_rate, maximum_samples=request["maximum_samples"])
    return {"mode": "singing", "score": score, "timeline": timeline}


def text_performance(model, tokenizer, text, native, *, assets, request, budget):
    if not isinstance(text, str) or not text:
        raise OwnedFault("invalid_input", "Voice requires actual text or an authorized source waveform transcript")
    inventory = inventory_record(assets.get("phone_inventory", ()), model.spec.vocabulary)
    policy_record = request.get("phonology_policy", assets.get("phonology_policy"))
    if not policy_record:
        raise OwnedFault("unacquired", "Owned pronunciation decoding policy is unavailable")
    policy = policy_record if isinstance(policy_record, DecodePolicy) else DecodePolicy(**policy_record)
    schema = frontend_schema(inventory, text, request["maximum_units"])
    encoded = tokenizer.encode(canonical({"text": text, "locale": request.get("locale", "und"),
        "pronunciation_overrides": request.get("pronunciation_overrides", {}), "singing": bool(request.get("singing"))}).decode("utf-8"), bos=True, eos=True)
    device = next(model.parameters()).device
    if device.type != "cpu":
        raise OwnedFault("unsupported_numeric_policy", "Grounded phonology uses strict native CPU decoding")
    encoded_tensor = torch.tensor([encoded], dtype=torch.long, device=device)
    encoded_native = model.intent(encoded_tensor)
    context = torch.cat((native, encoded_native), 1)
    result = decode_values(model.frontend, tokenizer, context, schema, policy, budget)
    if not result["complete"]:
        raise OwnedFault("resumable_pause", "Owned pronunciation frontier is incomplete", decode=result)
    valid, rejected = [], []
    for candidate in result["values"]:
        value = candidate["value"]
        previous = 0
        covered = set()
        consistent = True
        for unit in value["units"]:
            if not previous <= unit["start"] <= unit["end"] <= len(text):
                consistent = False
                break
            previous = unit["start"]
            covered.update(range(unit["start"], unit["end"]))
        missing = [i for i, character in enumerate(text) if not character.isspace() and i not in covered]
        if consistent and not missing:
            valid.append(value)
        else:
            rejected.append({"value": value, "uncovered_text": missing, "monotonic": consistent})
    if len(valid) != 1:
        raise OwnedFault("ambiguous_pronunciation" if valid else "incomplete_pronunciation",
            "Owned phonology needs a supported pronunciation choice", alternatives=valid, rejected=rejected)
    pronunciation = valid[0]
    phones = torch.tensor([[unit["phone"] for unit in pronunciation["units"]]], dtype=torch.long, device=device)
    pronunciation["inventory"] = {str(identity): inventory[identity] for identity in set(phones[0].tolist())}
    return phones, pronunciation, context


def forced_alignment(logits, phones, *, sample_count, sample_rate, budget, blank=0):
    """Exact CTC Viterbi path over the owned acoustic aligner's actual logits."""
    scores = logits.detach().double().log_softmax(-1).cpu()
    if scores.ndim != 2 or not torch.isfinite(scores).all() or sample_count <= 0 or sample_rate <= 0:
        raise OwnedFault("invalid_alignment", "Owned alignment logits/sample clock are invalid")
    symbols = [blank]
    for phone in phones:
        if phone == blank or type(phone) is not int or not 0 <= phone < scores.shape[1]:
            raise OwnedFault("invalid_alignment", "Phoneme lies outside owned acoustic alphabet")
        symbols.extend((phone, blank))
    time, states = scores.shape[0], len(symbols)
    if time < len(phones):
        raise OwnedFault("inapplicable_alignment", "Waveform has fewer acoustic steps than phonemes")
    budget.charge(work=time * states, reserve=time * states * 8)
    try:
        previous = [-math.inf] * states
        previous[0] = float(scores[0, blank])
        if states > 1:
            previous[1] = float(scores[0, symbols[1]])
        paths = [[-1] * states]
        for index in range(1, time):
            current, pointers = [-math.inf] * states, [-1] * states
            for state, symbol in enumerate(symbols):
                incoming = [state]
                if state:
                    incoming.append(state - 1)
                if state >= 2 and symbol != blank and symbol != symbols[state - 2]:
                    incoming.append(state - 2)
                predecessor = max(incoming, key=lambda x: (previous[x], -x))
                current[state] = previous[predecessor] + float(scores[index, symbol])
                pointers[state] = predecessor
            previous = current
            paths.append(pointers)
        final = max((states - 1, states - 2) if states > 1 else (0,), key=lambda x: (previous[x], -x))
        if not math.isfinite(previous[final]):
            raise OwnedFault("inapplicable_alignment", "No valid acoustic path covers the requested transcript")
        objective = previous[final]
        path = [final]
        for index in range(time - 1, 0, -1):
            final = paths[index][final]
            path.append(final)
        path.reverse()
        units = []
        for index, phone in enumerate(phones):
            locations = [i for i, state in enumerate(path) if state == 2 * index + 1]
            if not locations:
                raise OwnedFault("inapplicable_alignment", "An owned phoneme has no acoustic support")
            start = locations[0] * sample_count // time
            end = (locations[-1] + 1) * sample_count // time
            units.append({"phone": phone, "start_sample": start, "end_sample": end,
                          "start": Fraction(start, sample_rate), "end": Fraction(end, sample_rate)})
        return {"units": units, "sample_rate": sample_rate, "samples": sample_count,
                "log_path_probability": objective, "status": "inferred_requires_independent_alignment_evidence"}
    finally:
        budget.release(time * states * 8)
