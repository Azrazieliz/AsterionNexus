"""Owned source-audio transcription and exact native acoustic evidence.

The model is learned from separately authorized paired evidence. This module
does not download a recognizer, import third-party weights, infer from a user
instruction, or pretend an unacquired decoder can transcribe a recording.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver import object_schema
from .structured import DecodePolicy, decode_values


def transcription_schema(*, maximum_characters, maximum_events, maximum_samples, language_bytes=128):
    if min(maximum_characters, maximum_events, maximum_samples, language_bytes) <= 0:
        raise OwnedFault("invalid_resource_profile", "Complete speech transcription needs explicit bounds")
    sample = {"type": "integer", "minimum": 0, "maximum": maximum_samples, "maxDigits": 20}
    return object_schema({
        "text": {"type": "string", "maxLength": maximum_characters},
        "language": {"type": "string", "minLength": 1, "maxLength": language_bytes},
        "uncertainty": {"type": "number", "minimum": 0, "maximum": 1, "maxDigits": 20},
        "events": {"type": "array", "maxItems": maximum_events, "items": object_schema({
            "kind": {"enum": ["speech", "singing", "music", "noise", "silence", "unknown"]},
            "startSample": sample, "endSample": sample,
            "startCharacter": {"type": "integer", "minimum": 0, "maximum": maximum_characters, "maxDigits": 20},
            "endCharacter": {"type": "integer", "minimum": 0, "maximum": maximum_characters, "maxDigits": 20},
            "uncertainty": {"type": "number", "minimum": 0, "maximum": 1, "maxDigits": 20},
        })},
    })


def validate_transcription(value, sample_count):
    text = value["text"]
    previous = 0
    support = [False] * len(text)
    for event in value["events"]:
        start, end = event["startSample"], event["endSample"]
        first, last = event["startCharacter"], event["endCharacter"]
        if not (0 <= start < end <= sample_count and start >= previous and 0 <= first <= last <= len(text)):
            raise OwnedFault("unaccepted_transcription", "Acoustic events violate the actual source clock or text spans")
        previous = start
        if event["kind"] in ("speech", "singing"):
            if first == last:
                raise OwnedFault("unaccepted_transcription", "A claimed vocal event has no actual literal span")
            support[first:last] = [True] * (last-first)
        elif first != last:
            raise OwnedFault("unaccepted_transcription", "Non-vocal evidence cannot assert transcribed words")
    if any(not marked and not character.isspace() for marked, character in zip(support, text)):
        raise OwnedFault("unaccepted_transcription", "A literal transcript contains unsupported acoustic spans")
    return value


def transcribe(model, tokenizer, waveform, *, assets, request, budget):
    limits = assets["speech_transcription_limits"]
    if waveform.ndim != 3 or waveform.shape[0] != 1 or waveform.shape[-1] > limits["maximum_samples"]:
        raise OwnedFault("resource_exhausted", "Complete source speech exceeds the admitted acoustic context")
    context, mask = model.speech_context(waveform)
    schema = transcription_schema(**limits)
    result = decode_values(model.transcription, tokenizer, context, schema,
        DecodePolicy(**assets["speech_transcription_decode"]), budget, native_mask=mask)
    if not result["complete"]:
        raise OwnedFault("resource_exhausted", "Source transcription alternatives are not complete", frontier=result)
    accepted, rejected = [], []
    for candidate in result["values"]:
        try:
            accepted.append({**candidate, "value": validate_transcription(candidate["value"], waveform.shape[-1])})
        except OwnedFault as failure:
            rejected.append({"candidate": candidate, "code": failure.code, "reason": str(failure)})
    if len(accepted) != 1:
        raise OwnedFault("clarification_required" if accepted else "unaccepted_transcription",
            "Actual source audio has no unique grounded transcription", alternatives=accepted, rejected=rejected)
    return {**accepted[0]["value"], "tokens": accepted[0]["tokens"], "sourceSampleCount": waveform.shape[-1],
            "sampleRate": model.spec.sample_rate, "rejected": rejected, "acousticInterpretation": "derived",
            "empiricalAcceptance": "pending"}
