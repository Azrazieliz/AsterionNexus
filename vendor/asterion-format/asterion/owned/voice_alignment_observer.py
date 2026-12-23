"""Fit-side phone alignment witnesses tied to exact transcript and audio bytes."""
from math import isfinite

from .contracts import OwnedFault
from .identification_native import all_,filter_
from .production_native import arithmetic,integer,length,native_invocation,scoped_request
from .resolver_native import at,bind,branch,call,compare,const,get,map_,record,require,var


def observer_policy(value,evidence):
    keys={"maximumTextBytes","maximumAudioBytes","minimumMeanLogitMargin","calibration"}
    if (not isinstance(value,dict) or set(value)!=keys or
            any(type(value[k]) is not int or value[k]<=0 for k in ("maximumTextBytes","maximumAudioBytes")) or
            type(value["minimumMeanLogitMargin"]) not in (int,float) or not isfinite(value["minimumMeanLogitMargin"]) or
            value["minimumMeanLogitMargin"]<0):
        raise OwnedFault("invalid_profile","Original phoneme observation requires actual input bounds and a calibrated logit margin")
    calibration=value["calibration"]
    if (not isinstance(calibration,dict) or calibration.get("independent") is not True or
            not calibration.get("revision") or not calibration.get("evidence") or not set(calibration["evidence"])<=set(evidence)):
        raise OwnedFault("unavailable_alignment_calibration","Vocal alignment needs actual source-pinned calibration")
    return value


def transcript_bindings(namespace,operation,inputs,maximum):
    source=get(inputs,"/transcriptResource")
    capture={"op":"native.query","request":scoped_request(source,operation=const("resourceInfo"),id=get(source,"/object"))}
    expected=get(inputs,"/transcriptSha256")
    def both(*items):return {"op":"and","items":list(items)}
    return [
        ("text_info",get(capture,"/info")),
        ("text_bound",require(both(compare("eq",get(var("text_info"),"/sha256"),expected),
            compare("le",get(var("text_info"),"/size"),const(maximum))),const(True),"bounded-exact-original-transcript")),
        ("text_bytes",get(call("read_resource",source),"/bytes")),
        ("literal_verified",require(compare("eq",{"op":"bytes.sha256","value":var("text_bytes")},expected),
            const(True),"verified-original-transcript")),
        ("literal",get(native_invocation(namespace,operation,record(bytes=var("text_bytes"))),"/result/text")),
        ("text",{"op":"text.slice","value":var("literal"),"start":get(inputs,"/transcriptSpan/0"),"end":get(inputs,"/transcriptSpan/1")}),
    ]


def output(inputs,policy):
    unit=get(var("row"),"/unit")
    support=get(var("row"),"/support")
    logits=get(var("source"),"/logits")
    selected=get(unit,"/phone")
    def range_(start,stop):return {"op":"range","start":start,"end":stop}
    rows=map_(range_(const(0),length(get(var("pronunciation"),"/units"))),"index",bind([
        ("row",record(unit=at(get(var("pronunciation"),"/units"),var("index")),
            support=at(get(var("alignment"),"/units"),var("index")))),
        ("meanMargin",get(support,"/meanLogitMargin")),
    ],record(phone=selected,start=get(unit,"/start"),end=get(unit,"/end"),
        stressMilli=integer("div",get({"op":"rational","value":arithmetic("floor",arithmetic("add",
            arithmetic("mul",get(unit,"/stress"),const(1000)),const(0.5)))},"/numerator"),const(1)),
        boundary=get(unit,"/boundary"),startSample=get(support,"/start_sample"),endSample=get(support,"/end_sample"),
        meanLogitMargin=var("meanMargin"),eligible=compare("ge",var("meanMargin"),const(policy["minimumMeanLogitMargin"])))))
    return bind([
        ("alignment",call("voice.ctc",logits,map_(get(var("pronunciation"),"/units"),"unit",get(var("unit"),"/phone")),
            get(var("source"),"/audio/shape/2"))),
        ("rows",rows),
        ("complete",all_(var("rows"),"row",get(var("row"),"/eligible"))),
    ],record(state={"op":"if","condition":var("complete"),"then":const("aligned-fit-side-hypothesis"),"else":const("underconstrained")},
        observation=record(schema=const("asterion.acoustic-pronunciation-observation/1"),
            clock=record(sampleRate=get(var("alignment"),"/sampleRate"),originalAudioRate=get(var("source"),"/originalClock"),
                observedSamples=get(var("alignment"),"/samples")),audioSource=get(var("source"),"/handle"),
            audioSha256=get(var("source"),"/sourceSha256"),transcriptSource=get(inputs,"/transcriptResource"),
            transcriptSha256=get(inputs,"/transcriptSha256"),transcriptSpan=get(inputs,"/transcriptSpan"),literal=var("text"),
            phonology=var("pronunciationAuthority"),units=var("rows"),calibrationRevision=const(policy["calibration"]["revision"]),
            partition=const("fit"),suitableForIndependentSelection=const(False),claimsCanonicalTruth=const(False)),
        fittedLexicalCandidate=branch({"op":"and","items":[var("complete"),
            compare("in",get(inputs,"/lexicalScope",None),const(["word","grapheme"])),
            compare("ne",get(inputs,"/sourceWork",None),const(None))]},
            record(id={"op":"digest","domain":"source-aligned-lexical-fit-candidate/1","value":record(
                    audio=get(inputs,"/audioSha256"),transcript=get(inputs,"/transcriptSha256"),
                    span=get(inputs,"/transcriptSpan"),locale=get(inputs,"/locale"))},
                sourceSpan=get(inputs,"/transcriptSpan"),sourceWork=get(inputs,"/sourceWork"),locale=get(inputs,"/locale"),
                audioSourceSha256=get(inputs,"/audioSha256"),scope=get(inputs,"/lexicalScope"),partition=const("fit"),units=var("rows")),
            const(None)),
        failedUnits=filter_(var("rows"),"row",compare("eq",get(var("row"),"/eligible"),const(False)))))
