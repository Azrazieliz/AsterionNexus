"""Independent G11 clean-use enrollment for ordinary owned E06 speech exports."""
from __future__ import annotations

from dataclasses import replace
from hashlib import sha256

from .contracts import OwnedFault, digest
from .conformance import decode_audio, reserved
from .g11_pcm import pcm24_digest


KIND = "g11CleanVoice"
OUTPUT = "g11-independent-clean-voice"
MIME = "audio/wav"
FLAC_MIME = "audio/flac"
PCM_DOMAIN = b"ASTERION/G11/clean-E06-pcm24/v1\0"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_voice", message)


def validate_step(step, capture, producer):
    if (not isinstance(step,dict) or set(step)!={"id","file","kind","created","voice"}
            or step["kind"]!=KIND or step["file"]!=producer
            or step["created"]!={"observedStep":capture,"pointer":""}):
        _fail("Clean Voice selects only its independently captured Creator output")
    voice = step["voice"]
    if not isinstance(voice,dict) or set(voice)!={"operation","inputs","seed","wavArtifact","maximumFrames","maximumAudioBytes"}:
        _fail("Clean Voice requires the exact operation, held-out transcript and independent WAV bounds")
    inputs, operation, label = voice["inputs"], voice["operation"], voice["wavArtifact"]
    if (not isinstance(operation,str) or not operation.startswith("produce/") or operation.count("/")!=1
            or operation=="produce/" or len(operation)>256 or not isinstance(label,str) or not 0<len(label)<=256
            or not all(type(voice[key]) is int and voice[key]>0 for key in ("maximumFrames","maximumAudioBytes"))
            or not isinstance(inputs,dict) or not isinstance(inputs.get("transcript"),str) or not inputs["transcript"].strip()
            or any(key in inputs for key in ("revision","namespace","seed"))
            or inputs.get("deliveryMode","speech")!="speech"
            or any(inputs.get(key) is not None for key in ("voiceIdentity","referenceSource","source","score"))
            or inputs.get("nativeInputs") not in (None,{},[])):
        _fail("Clean E06 uses an ordinary standalone speech brief without borrowed source or identity")
    return voice


def flac_artifact(voice):
    return voice["wavArtifact"] + ":flac"


def request(voice, revision):
    return {"method":"nativeInvoke","operation":voice["operation"],"revision":revision,"seed":voice["seed"],
        "inputs":{"instruction":"",**voice["inputs"],"revision":revision,"seed":voice["seed"],"deliveryMode":"speech"}}


def capture_voice(native, voice, runner, role, artifacts, source_pin):
    result=native.get("result")
    if not isinstance(result,dict) or result.get("state")!="unaccepted-candidate":
        _fail("No actual ordinary E06 speech construction was returned")
    assets, objects, outputs = (result.get(key) for key in ("artifacts","objects","outputs"))
    if (not isinstance(assets,list) or len(assets)!=2 or not isinstance(objects,list) or len(objects)!=2
            or not isinstance(outputs,list) or len(outputs)!=1 or not all(isinstance(row,dict) for row in [*assets,*objects])):
        _fail("Ordinary E06 must return distinct native speech objects and the actual WAV/FLAC artifacts")
    by_mime={row.get("mime"):row for row in assets if isinstance(row.get("mime"),str)}
    construction=next((row for row in objects if row.get("id")==result.get("construction")
                       and row.get("type")=="owned:E06-construction"),None)
    output=next((row for row in objects if row.get("id")==outputs[0] and row.get("type")=="media:audio"),None)
    if set(by_mime)!={MIME,FLAC_MIME} or construction is None or output is None:
        _fail("Actual E06 dispatch did not produce the native speech with its exact WAV and FLAC pair")
    waveform, lossless = by_mime[MIME], by_mime[FLAC_MIME]
    shown, body = output.get("payload"), construction.get("payload")
    if not isinstance(shown,dict) or not isinstance(body,dict):
        _fail("Actual speech construction and native output must both be available")
    performance, timeline = body.get("performance"), body.get("timeline")
    transcript=voice["inputs"]["transcript"]
    if (not isinstance(performance,dict) or not isinstance(timeline,dict) or body.get("deliveryMode")!="speech"
            or shown.get("transcript")!=transcript or body.get("transcript")!=transcript or shown.get("identity") is not None
            or shown.get("performance")!=performance or shown.get("construction")!=construction["id"]
            or waveform.get("id")!=shown.get("resource")
            or any(row.get("construction")!=construction["id"] or not isinstance(row.get("id"),str)
                   or not row["id"] for row in (waveform,lossless))
            or waveform["id"]==lossless["id"]):
        _fail("Native speech and its conventional output are not the exact held-out transcript")
    # Use the actual native output's export roster, not just two MIME claims.
    exports=shown.get("exports")
    expected_exports={("wav",waveform["id"]),("flac",lossless["id"])}
    if (not isinstance(exports,list) or len(exports)!=2
            or any(not isinstance(row,dict) or not isinstance(row.get("format"),str)
                   or not isinstance(row.get("resource"),str) for row in exports)
            or {(row["format"],row["resource"]) for row in exports}!=expected_exports):
        _fail("The exact E06 output did not authorize both retained export resources")
    rate,frames=shown.get("sampleRate"),shown.get("samples")
    if (type(rate) is not int or rate<=0 or type(frames) is not int or not 0<frames<=voice["maximumFrames"]
            or performance.get("sampleRate")!=rate or performance.get("sampleCount")!=frames
            or timeline.get("sampleRate")!=rate or timeline.get("samples")!=frames):
        _fail("Actual E06 native performance clock escaped the independently frozen playback scope")
    units=performance.get("units")
    if not isinstance(units,list) or not units:
        _fail("Actual E06 speech must disclose its operative timed articulation")
    frontier=0
    for unit in units:
        runner.budget.charge(work=1)
        if (not isinstance(unit,dict) or type(unit.get("startSample")) is not int
                or type(unit.get("endSample")) is not int
                or not frontier<=unit["startSample"]<unit["endSample"]<=frames):
            _fail("Actual E06 timed articulation escaped the native sample clock")
        frontier=unit["endSample"]
    realization = body.get("realization")
    signal = realization.get("signal") if isinstance(realization,dict) else None
    if (not isinstance(signal,dict) or signal.get("shape")!=[1,1,frames]
            or not isinstance(signal.get("values"),list) or len(signal["values"])!=frames):
        _fail("The actual E06 realized waveform is absent or not on the native mono sample clock")
    fingerprint=pcm24_digest(frames,1,lambda frame, _:signal["values"][frame],runner.budget,
                             native=True,domain=PCM_DOMAIN,fail=_fail)
    if voice["wavArtifact"] in artifacts or flac_artifact(voice) in artifacts:
        _fail("Clean speech artifacts must not replace an earlier observation")
    artifact=retain_wav(waveform,voice,runner,role,artifacts,source_pin,require_pcm24=True)
    flac=retain_codec(lossless,voice,runner,role,artifacts,source_pin,identity=flac_artifact(voice),
                      media_type=FLAC_MIME)
    return {**artifact,"flac":flac,"nativePcm24Digest":fingerprint,"sampleRate":rate,"sampleCount":frames,
            "transcript":transcript,"timedArticulation":units,
            "speechQualityEstablished":False,"identityEstablished":False}


def retain_wav(waveform, voice, runner, role, artifacts, source_pin, *, require_pcm24=False):
    return retain_codec(waveform,voice,runner,role,artifacts,source_pin,identity=voice["wavArtifact"],
                        media_type=MIME,require_pcm24=require_pcm24)


def retain_codec(waveform, voice, runner, role, artifacts, source_pin, *, identity, media_type,
                 require_pcm24=False):
    """Retain actual export bytes under the exact output capability and revision."""
    encoded=waveform.get("bytes")
    octets=encoded.get("nativeBytes") if isinstance(encoded,dict) else None
    maximum=min(voice["maximumAudioBytes"],runner.grant.output_bytes,runner.grant.read_bytes)
    if not isinstance(octets,list) or not 0<len(octets)<=maximum or identity in artifacts:
        _fail("Ordinary audio escaped its exact independent artifact grant")
    runner.budget.charge(work=len(octets))
    if any(type(octet) is not int or not 0<=octet<=255 for octet in octets):
        _fail("Malformed actual conventional audio byte stream")
    with reserved(runner.budget,len(octets)*2+4096):
        raw=bytes(octets)
        fingerprint=sha256(raw).hexdigest()
        signature = (raw[:4]==b"RIFF" and raw[8:12]==b"WAVE" if media_type==MIME
                     else media_type==FLAC_MIME and raw[:4]==b"fLaC")
        if not signature or fingerprint!=waveform.get("sha256"):
            _fail("Actual captured export is not the exact conventional audio stream")
        if require_pcm24 and (raw[12:16]!=b"fmt " or len(raw)<36 or int.from_bytes(raw[34:36],"little")!=24):
            _fail("Actual mastered WAV is not in its declared conventional PCM24 profile")
        physical=runner._capture(raw,identity=identity,role=role,media_type=media_type)
        artifacts[identity]=replace(physical,namespace=source_pin[0],revision=source_pin[1])
    return {"artifact":identity,"sha256":fingerprint,"bytes":len(octets)}


def observe_retained(outcome, route, budget):
    voice=route["voice"]
    row=outcome.native_state.get("steps",{}).get(route["clean"],{})
    created=outcome.native_state.get("steps",{}).get(route["capture"],{}).get("result",{})
    result,proof=row.get("result",{}),row.get("observation",{})
    vocal=result.get("voiceObservation",{})
    revision=result.get("revision")
    audio=outcome.outputs.get(voice["wavArtifact"])
    lossless=outcome.outputs.get(flac_artifact(voice))
    flac=vocal.get("flac")
    if (result.get("namespace")!=route["namespace"] or revision!=created.get("revision")
            or result.get("profile")!="E06" or result.get("sourceSha256")!=created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation")!=KIND or proof.get("source")!=route["capture"]
            or proof.get("actualNativeDispatch") is not True or proof.get("requestDigest")!=digest(request(voice,revision))
            or audio is None or audio.media_type!=MIME or (audio.namespace,audio.revision)!=(route["namespace"],revision)
            or vocal.get("artifact")!=voice["wavArtifact"] or vocal.get("sha256")!=audio.sha256
            or vocal.get("bytes")!=audio.size or not 0<audio.size<=voice["maximumAudioBytes"]
            or lossless is None or lossless.media_type!=FLAC_MIME
            or (lossless.namespace,lossless.revision)!=(route["namespace"],revision)
            or not 0<lossless.size<=voice["maximumAudioBytes"]
            or flac!={"artifact":flac_artifact(voice),"sha256":lossless.sha256,"bytes":lossless.size}
            or lossless.sha256==audio.sha256
            or vocal.get("transcript")!=voice["inputs"]["transcript"]
            or vocal.get("speechQualityEstablished") is not False or vocal.get("identityEstablished") is not False):
        _fail("Retained voice does not match the exact captured source and frozen held-out E06 operation")
    observations={}
    for format_, artifact, containers in (("wav",audio,{"WAV","WAVEX"}),("flac",lossless,{"FLAC"})):
        with outcome.sources.read(artifact,budget) as raw:
            observations[format_]=independently_observe_waveform(raw,vocal,voice,budget,containers=containers)
    return {**result,"dispatch":proof,"independentPlayback":observations["wav"],
            "independentLosslessPlayback":observations["flac"]}


def independently_observe_waveform(raw, vocal, voice, budget, *, containers):
    with decode_audio(raw,budget,maximum_frames=voice["maximumFrames"],maximum_channels=1,
                      containers=containers,subtype="PCM_24") as decoded:
        if (decoded["frames"]!=vocal.get("sampleCount") or decoded["sampleRate"]!=vocal.get("sampleRate")
                or decoded["channels"]!=1 or decoded["samplePeak"]<=0):
            _fail("Independently playable waveform does not match the native speech extent, clock and live signal")
        measured=pcm24_digest(decoded["frames"],1,lambda frame,channel:float(decoded["audio"][frame,channel]),
                              budget,native=False,domain=PCM_DOMAIN,fail=_fail)
        if measured!=vocal.get("nativePcm24Digest"):
            _fail("Independent complete speech waveform differs from the native realized signal")
        return {**{key:decoded[key] for key in ("frames","sampleRate","channels","duration","samplePeak")},
                "pcm24Digest":measured}
