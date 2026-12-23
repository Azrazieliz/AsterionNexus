"""Exact-source portable music measurements and separate metrical hypotheses."""
from math import isfinite

from .contracts import OwnedFault
from .audio_window_native import complete_audio_request
from .production_native import length, native_invocation, resource_functions, scoped_request
from .resolver_native import at, bind, branch, call, compare, const, get, record, require, var


def observation_policy(profile, codec, sample_rate):
    """Bounds and statistical priors. Calibrated certainty is never implied."""
    override = profile.get("native_music_observation", {})
    if not isinstance(override, dict):
        raise OwnedFault("invalid_resource_profile", "Music observation policy must use typed source controls")
    frame = override.get("frameSamples", 1 << (max(16, sample_rate // 20) - 1).bit_length())
    if type(frame) is not int or frame < 16 or frame & (frame - 1):
        raise OwnedFault("invalid_resource_profile", "Music analysis frame length must be radix-two")
    hop = override.get("hopSamples", frame // 4)
    if type(hop) is not int or not 1 <= hop <= frame:
        raise OwnedFault("invalid_resource_profile", "Music analysis needs a positive hop no larger than its frame")
    max_samples = min(profile["maximum_output_samples"], codec["maximumFrames"])
    positives = {
        "frameSamples": frame, "hopSamples": hop, "maximumSamples": max_samples,
        "maximumChannels": codec["maximumChannels"],
        "maximumFrames": override.get("maximumFrames", max(1, max_samples // hop + 1)),
        "minimumPulseCycles": override.get("minimumPulseCycles", 4),
        "maximumHypotheses": override.get("maximumHypotheses", 6),
        "changeContextFrames": override.get("changeContextFrames", 8),
    }
    if any(type(value) is not int or value <= 0 for value in positives.values()):
        raise OwnedFault("invalid_resource_profile", "Music observation limits must be actual positive declared counts")
    adaptive=override.get("adaptivePulse")
    if adaptive is not None:
        counts={"maximumStatesPerAttack","maximumMissingPerLink","maximumPaths"}
        reals={"maximumLogTempoChange","tempoChangePenalty","missingPulsePenalty"}
        if (not isinstance(adaptive,dict) or set(adaptive)!=counts|reals or
                any(type(adaptive[key]) is not int or adaptive[key]<(0 if key=="maximumMissingPerLink" else 1) for key in counts) or
                any(type(adaptive[key]) not in (int,float) or not isfinite(adaptive[key]) or adaptive[key]<=0 for key in reals) or
                adaptive["maximumMissingPerLink"]>16):
            raise OwnedFault("invalid_resource_profile","Adaptive pulse needs explicit admitted path extents and timing penalties")
    recurrence=override.get("phraseRecurrence")
    if recurrence is not None:
        counts={"timeCells","maximumAnchors","maximumHypotheses","minimumPitchTransitions"}
        reals={"minimumSimilarity","minimumRelativeFluxVariation"}
        if (not isinstance(recurrence,dict) or set(recurrence)!=counts|reals|{"phraseFrames","tempoRatios"} or
                any(type(recurrence[k]) is not int or recurrence[k]<=0 for k in counts) or
                any(type(recurrence[k]) not in (int,float) or not isfinite(recurrence[k]) for k in reals) or
                not 4<=recurrence["timeCells"]<=32 or recurrence["maximumAnchors"]<2 or
                not 2<=recurrence["minimumPitchTransitions"]<recurrence["timeCells"] or
                not 0.7<=recurrence["minimumSimilarity"]<=1 or not 0<=recurrence["minimumRelativeFluxVariation"]<=1 or
                not isinstance(recurrence["phraseFrames"],list) or not 1<=len(recurrence["phraseFrames"])<=16 or
                any(type(x) is not int or x<recurrence["timeCells"] or x>positives["maximumFrames"] for x in recurrence["phraseFrames"]) or
                not isinstance(recurrence["tempoRatios"],list) or not 1<=len(recurrence["tempoRatios"])<=8 or
                any(not isinstance(x,dict) or set(x)!={"numerator","denominator"} or
                   any(type(v) is not int or not 1<=v<=16 for v in x.values()) or x["numerator"]>2*x["denominator"] or
                   x["denominator"]>2*x["numerator"] for x in recurrence["tempoRatios"])):
            raise OwnedFault("invalid_resource_profile","Phrase recurrence needs bounded time cells, actual movement and finite replay scope")
    return {**positives, "adaptivePulse":adaptive, "phraseRecurrence":recurrence, **{key: override.get(key, default) for key, default in {
        "minimumTempoBpm": 45.0, "maximumTempoBpm": 220.0, "minimumPulseCorrelation": 0.4,
        "minimumPulseMargin": 0.1, "minimumSpectralHz": 50.0, "maximumSpectralHz": 5500.0,
        "referenceA4Hz": 440.0, "minimumFlux": 0.001, "onsetMadMultiplier": 3.0, "minimumChangeContrast": 0.3,
    }.items()}}


def acquire_contract(operation):
    from ..knowledge_providers import ordinary_contract
    c = ordinary_contract("sound", operation, ["resource", "originalSha256", "track", "selectPulseHypothesis","selectAdaptivePulse"],
        ["observation", "source", "beatCalibration"], nullable=["track", "selectPulseHypothesis","selectAdaptivePulse"])
    c["outputs"]["observation"].update(semantic_id="asterion:sound/observed-musical-structure",
        native_type="asterion:native-musical-observation")
    c["outputs"]["beatCalibration"].update(semantic_id="asterion:sound/source-beat-clock",
        native_type="asterion:musical-clock-observation")
    return c


def original_audio_bindings(_namespace, plan, _decoder, inputs):
    """Admit the authorized source and retain complete PCM, not encoded bytes."""
    handle,sha=get(inputs,"/resource"),get(inputs,"/originalSha256")
    return [
        ("metadata",get({"op":"native.query","request":scoped_request(handle,operation=const("resourceInfo"),
            id=get(handle,"/object"))},"/info")),
        ("admission",require({"op":"and","items":[compare("eq",get(var("metadata"),"/sha256"),sha),
            compare("gt",get(var("metadata"),"/size"),const(0)),
            compare("le",get(var("metadata"),"/size"),const(plan["maximum_source_bytes"]))]},
            const(True),"exact-retained-authorized-source-size-and-revision")),
        ("decoded",complete_audio_request(handle,get(inputs,"/track",None),plan["source_audio_limits"],plan["maximum_source_bytes"])),
        ("decoded",require(compare("eq",get(var("decoded"),"/sourceSha256"),sha),var("decoded"),"decoder-observed-the-exact-original")),
    ]


def original_fingerprint_program(namespace,plan,operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    inputs={"op":"input","path":""}
    body=bind(original_audio_bindings(namespace,plan,entries["decode"],inputs)+[
        ("observed",get(native_invocation(namespace,entries["measure"],record(
            signal=get(var("decoded"),"/audio"),sampleRate=get(var("decoded"),"/sampleRate"),
            geometry=get(inputs,"/geometry"),amplitudeFloor=get(inputs,"/amplitudeFloor"))),"/result/fingerprint")),
    ],record(fingerprint=var("observed"),source=record(handle=get(inputs,"/resource"),
        sha256=get(inputs,"/originalSha256"),size=get(var("metadata"),"/size"),mime=get(var("metadata"),"/mime"),
        track=get(var("decoded"),"/native/track",None),scope=const("actual-original-PCM"),
        independentlyCalibrated=const(False),requiresIndependentEnrollment=const(True))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":resource_functions(),"body":body}


def observation_program(namespace, plan, operations):
    entries = {name: operations[operation] for name, operation in plan["entries"].items()}
    inputs = {"op":"input", "path":""}
    handle = get(inputs, "/resource")
    sha = get(inputs, "/originalSha256")
    hypotheses = get(var("observed"), "/pulse/hypotheses")
    selector = get(inputs, "/selectPulseHypothesis", None)
    adaptive=get(var("observed"),"/adaptivePulse/hypotheses",[])
    adaptive_selector=get(inputs,"/selectAdaptivePulse",None)
    calibration = branch(compare("eq", selector, const(None)), record(
        state=const("not-explicitly-selected"), hypotheses=hypotheses, selected=const(None),
        mayAssignTranscriptionFacts=const(False), musicalClockKnown=const(False)),
        require({"op":"and", "items":[compare("ge",selector,const(0)),compare("lt",selector,length(hypotheses))]},
            record(state=const("selected-observation-hypothesis"), hypotheses=hypotheses, selected=at(hypotheses,selector),
                sourceSha256=sha, coordinate=const("source-sample-index-from-first-decoded-frame"),
                musicalClockKnown=const(False), mayAssignTranscriptionFacts=const(False)),
            "pulse-alignment-must-select-an-actual-native-hypothesis"))
    calibration=branch(compare("eq",adaptive_selector,const(None)),calibration,
        require({"op":"and","items":[compare("eq",selector,const(None)),compare("ge",adaptive_selector,const(0)),
            compare("lt",adaptive_selector,length(adaptive))]},
            record(state=const("selected-observation-hypothesis"),mode=const("adaptive-pulse-trajectory"),hypotheses=adaptive,
                selected=at(adaptive,adaptive_selector),sourceSha256=sha,coordinate=const("source-sample-index-from-first-decoded-frame"),
                musicalClockKnown=const(False),mayAssignTranscriptionFacts=const(False)),"select-one-actual-adaptive-pulse-trajectory"))
    body = bind(original_audio_bindings(namespace,plan,entries["decode"],inputs)+[
        ("observed", get(native_invocation(namespace,entries["measure"],record(
            signal=get(var("decoded"),"/audio"),sampleRate=get(var("decoded"),"/sampleRate"))),"/result/observation")),
    ], record(observation=var("observed"),beatCalibration=calibration,source=record(handle=handle,sha256=sha,
        size=get(var("metadata"),"/size"),mime=get(var("metadata"),"/mime"),
        track=get(var("decoded"),"/native/track",None), containerClock=get(var("decoded"),"/native/timeBase",None),
        startTimestamp=get(var("decoded"),"/native/startTimestamp",None),
        encoderDelay=get(var("decoded"),"/native/encoderDelay",None),encoderPadding=get(var("decoded"),"/native/encoderPadding",None),
        scope=const("actual-original-independent-signal-observations"),
        readOnly=const(True))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":resource_functions(),"body":body}
