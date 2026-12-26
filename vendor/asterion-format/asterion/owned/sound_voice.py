"""Exact musical/source authority for optional file-owned Voice cooperation.

No voice inference lives in this boundary. E05 owns its actual form/events and
literal lyrics; E06 realizes the corresponding bounded speech/singing passages
through its own linguistic, acoustic and applicable Character mechanisms.
"""
from __future__ import annotations

from fractions import Fraction
import math
from .contracts import OwnedFault
from .resolver import object_schema


def vocal_schema(*, maximum_events, maximum_sections, text_bytes=4096):
    label={"type":"string","minLength":1,"maxLength":text_bytes}
    index={"type":"integer","minimum":0,"maximum":text_bytes,"maxDigits":20}
    unit={"type":"number","minimum":0,"maximum":1,"maxDigits":20}
    lyric=object_schema({"event":label,"text_start":index,"text_end":index,"effort":unit,"register":label,"dynamics":unit})
    passage=object_schema({"id":label,"text":label,"instruction":label,"mode":{"enum":["speech","singing"]},
        "events":{"type":"array","items":label,"minItems":1,"maxItems":maximum_events},
        "lyrics":{"type":"array","items":lyric,"maxItems":maximum_events}})
    return object_schema({"passages":{"type":"array","items":passage,"minItems":1,"maxItems":maximum_sections}})


def source_bindings(score, artist_bindings, voice_provider):
    """Keep independently owned Artist choices; conflicting requests are explicit."""
    result=dict(artist_bindings)
    if voice_provider is None:
        return result
    if not isinstance(voice_provider,dict) or any(not isinstance(voice_provider.get(key),str) or not voice_provider[key]
            for key in ("namespace","revision","operation")):
        raise OwnedFault("unavailable_binding","Optional Voice needs an actual pinned native source-performance offer")
    binding={**voice_provider,"performanceRole":voice_provider.get("performanceRole") or voice_provider.get("constructionRole","performance"),
        "signalRole":voice_provider.get("signalRole","waveform")}
    selected=[source["id"] for source in score["sources"] if source.get("vocal") is not None]
    if not selected:
        raise OwnedFault("incomplete_performance","Selected Voice has no actual vocal source, literal text or score events")
    for role in selected:
        prior=result.get(role)
        if prior is not None and any(prior.get(key)!=binding.get(key) for key in ("namespace","revision","operation")):
            raise OwnedFault("constraint_conflict","A requested Voice may not silently replace an Artist-owned source operator",source=role)
        result[role]={**(prior or {}),**binding}
    return result


def clock(value):
    if isinstance(value,dict):
        return Fraction(value["numerator"],value["denominator"])
    return Fraction(str(value))


def prepare_passages(performance, *, maximum_passages, maximum_events, maximum_text_bytes, maximum_output_samples, budget):
    """Independent exact reference for the portable E06 source controller.

    Every audible source event is assigned once. A spoken window is a declared
    timing allowance; sung notes retain the actual E05 pitches and boundaries.
    Passages may overlap for independently realized polyphonic voices.
    """
    rate,samples=performance["sampleRate"],performance["sampleCount"]
    if type(rate) is not int or rate<=0 or type(samples) is not int or not 0<samples<=maximum_output_samples:
        raise OwnedFault("invalid_clock","Sound/Voice cooperation requires its exact bounded complete source clock")
    source=performance["source"];score=performance["realization"]
    actual=[row for row in score["sources"] if row["id"]==source["id"]]
    if len(actual)!=1 or actual[0]!=source:
        raise OwnedFault("invalid_native_scope","Voice source differs from the actual Sound realization")
    passages=source.get("vocal",{}).get("passages",())
    rows=[row for row in score["events"] if row["source"]==source["id"] and row["kind"]!="rest"]
    events={row["id"]:row for row in rows}
    if len(events)!=len(rows):
        raise OwnedFault("invalid_performance","Actual vocal source event identities must be unique")
    if not passages or len(passages)>maximum_passages or len(events)>maximum_events:
        raise OwnedFault("resource_exhausted","Voice cooperation exceeds its actual event/passage domain")
    used=set();identities=set();result=[]
    for passage in passages:
        budget.charge(work=1+len(passage["events"])+len(passage["lyrics"]))
        text=passage["text"];selected=passage["events"]
        locale=passage.get("locale");context=passage.get("pronunciationContext",[])
        if (locale is not None and (not isinstance(locale,str) or not locale or len(locale.encode())>128)) or not isinstance(context,list) or len(context)>maximum_events:
            raise OwnedFault("invalid_performance","Vocal passage locale or pronunciation context is invalid")
        if passage["id"] in identities or not isinstance(text,str) or not text or len(text.encode())>maximum_text_bytes or not selected:
            raise OwnedFault("invalid_performance","Vocal passage identity or complete literal text is invalid")
        identities.add(passage["id"])
        if len(set(selected))!=len(selected) or used.intersection(selected) or any(key not in events for key in selected):
            raise OwnedFault("invalid_performance","Vocal events must belong to this source and be consumed exactly once")
        selected_events=[events[key] for key in selected];used.update(selected)
        if selected_events!=sorted(selected_events,key=lambda row:clock(row["start"])):
            raise OwnedFault("invalid_performance","Vocal passage event order differs from its actual score clock")
        if any(clock(row["duration"])<=0 for row in selected_events):
            raise OwnedFault("invalid_performance","Every actual vocal source event has a positive duration")
        start=min(clock(row["start"]) for row in selected_events);end=max(clock(row["start"])+clock(row["duration"]) for row in selected_events)
        if start<0 or end<=start or end>Fraction(samples,rate) or (start*rate).denominator!=1 or (end*rate).denominator!=1:
            raise OwnedFault("invalid_clock","Vocal window is outside the actual complete Sound sample clock")
        lyrics={row["event"]:row for row in passage["lyrics"]};notes=[]
        if len(lyrics)!=len(passage["lyrics"]):
            raise OwnedFault("invalid_performance","A vocal note's literal lyric assignment is duplicated")
        if passage["mode"]=="singing":
            if set(lyrics)!=set(selected) or any(row["kind"]!="note" for row in selected_events):
                raise OwnedFault("invalid_performance","Singing must cover exactly its actual pitched source events")
            previous=start
            for event in selected_events:
                mapping=lyrics[event["id"]];onset=clock(event["start"]);duration=clock(event["duration"])
                if onset<previous or duration<=0 or type(mapping["text_start"]) is not int or type(mapping["text_end"]) is not int or not 0<=mapping["text_start"]<mapping["text_end"]<=len(text) or not 0<event["frequency_hz"]<rate/2:
                    raise OwnedFault("invalid_performance","Sung note order, pitch or literal lyric support is invalid")
                if any(type(mapping[key]) not in (int,float) or not math.isfinite(mapping[key]) or not 0<=mapping[key]<=1 for key in ("effort","dynamics")) or not isinstance(mapping["register"],str) or not mapping["register"]:
                    raise OwnedFault("invalid_performance","Actual sung effort, dynamics and register are required")
                previous=onset+duration
                def fraction(value):return {"numerator":value.numerator,"denominator":value.denominator}
                notes.append({"id":event["id"],"start":fraction(onset-start),"duration":fraction(duration),"frequency_hz":event["frequency_hz"],
                    **{key:mapping[key] for key in ("text_start","text_end","effort","register","dynamics")}})
        elif passage["mode"]!="speech" or lyrics or any(row["kind"]!="acoustic-event" for row in selected_events):
            raise OwnedFault("invalid_performance","Spoken source windows require actual unpitched acoustic events")
        result.append({"id":passage["id"],"text":text,"instruction":passage["instruction"],"score":{"kind":passage["mode"],"notes":notes},
            "locale":locale,"pronunciationContext":context,"startSample":int(start*rate),"endSample":int(end*rate),"sourceEvents":selected})
    if used!=set(events):
        raise OwnedFault("incomplete_performance","Voice cooperation omitted an audible source event")
    return result
