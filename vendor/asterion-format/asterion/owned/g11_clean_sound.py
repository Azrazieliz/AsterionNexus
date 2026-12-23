"""Independent G11 clean-use route for owned E05 score, mix and WAV."""
from __future__ import annotations

from fractions import Fraction

from .contracts import OwnedFault, digest
from .conformance import decode_audio, reserved
from .g11_clean_voice import MIME, retain_wav
from .g11_pcm import pcm24_digest


KIND = "g11CleanSound"
OUTPUT = "g11-independent-clean-sound"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_sound", message)


def validate_step(step, capture, producer):
    if (not isinstance(step,dict) or set(step)!={"id","file","kind","created","sound"}
            or step["kind"]!=KIND or step["file"]!=producer
            or step["created"]!={"observedStep":capture,"pointer":""}):
        _fail("Clean Sound selects only its independently captured Creator output")
    sound=step["sound"]
    if not isinstance(sound,dict) or set(sound)!={"operation","inputs","seed","wavArtifact","maximumFrames","maximumAudioBytes","maximumChannels"}:
        _fail("Clean Sound requires a frozen ordinary operation, brief and independent WAV bounds")
    inputs,operation,label=sound["inputs"],sound["operation"],sound["wavArtifact"]
    if (not isinstance(operation,str) or not operation.startswith("produce/") or operation=="produce/"
            or operation.count("/")!=1 or len(operation)>256 or not isinstance(label,str) or not 0<len(label)<=256
            or not all(type(sound[name]) is int and sound[name]>0 for name in ("maximumFrames","maximumAudioBytes","maximumChannels"))
            or sound["maximumChannels"]>8 or not isinstance(inputs,dict)
            or not isinstance(inputs.get("instruction"),str) or not inputs["instruction"].strip()
            or inputs.get("soundMode") not in ("acoustic","music","hybrid")
            or any(key in inputs for key in ("revision","namespace","seed"))
            or any(inputs.get(key) is not None for key in ("nativeScore","voiceProvider","producer","selection","referenceRole","referenceWindow"))
            or any(inputs.get(key) not in (None,{},[]) for key in ("nativeInputs","processing","voiceLyrics"))):
        _fail("Clean E05 uses its own standalone score, source construction, mix and mastering")
    return sound


def request(sound, revision):
    return {"method":"nativeInvoke","operation":sound["operation"],"revision":revision,"seed":sound["seed"],
        "inputs":{**sound["inputs"],"revision":revision,"seed":sound["seed"]}}


def _time(value):
    # Direct E05 decoded score fields are decimal numbers; an Artist score
    # supplies the exact rational record. Do not quantize either to milliseconds.
    if type(value) in (int, float):
        try:
            native = Fraction(str(value))
        except (ValueError, OverflowError):
            _fail("Native score timing is not a finite decimal")
        value = {"numerator": native.numerator, "denominator": native.denominator}
    if not isinstance(value,dict):
        _fail("Native score timing is not an exact rational")
    n,d=value.get("numerator"),value.get("denominator")
    if type(n) is not int or type(d) is not int or d<=0 or max(n.bit_length(),d.bit_length())>127:
        _fail("Native score timing exceeds independently admitted exact arithmetic")
    return Fraction(n,d)


def score_clock(score, rate, frames, mode, budget):
    if not isinstance(score,dict):
        _fail("Actual E05 output omitted the persistent score")
    sections,events,sources=(score.get(key) for key in ("sections","events","sources"))
    if not all(isinstance(rows,list) and rows for rows in (sections,events,sources)):
        _fail("Actual E05 needs its form, events and source construction")
    budget.charge(work=64*(len(sections)+len(events)+len(sources)))
    with reserved(budget,4096+512*(len(sections)+len(events)+len(sources))):
        def roster(rows):
            members={}
            for row in rows:
                key=row.get("id") if isinstance(row,dict) else None
                if not isinstance(key,str) or not key or key in members:
                    _fail("Native E05 score contains absent or reused event/source identities")
                members[key]=row
            return members

        form=Fraction(0)
        roster(sections)
        for row in sections:
            start,duration=_time(row.get("start")),_time(row.get("duration"))
            if start!=form or duration<=0:
                _fail("Native E05 form clock has a gap, overlap or empty section")
            form=start+duration
        in_samples=form*rate
        if in_samples.denominator!=1 or not 0<in_samples<=frames:
            _fail("Native E05 form does not fit the actual playable sample clock")
        source_roster=roster(sources)
        event_roster=roster(events)
        starts={key:_time(row.get("start")) for key,row in event_roster.items()}
        notes,acoustic=False,False
        for key,row in event_roster.items():
            duration,kind,causes=_time(row.get("duration")),row.get("kind"),row.get("causes")
            if (not isinstance(kind,str) or not isinstance(causes,list) or not isinstance(row.get("source"),str)
                    or row["source"] not in source_roster or starts[key]<0 or duration<=0 or starts[key]+duration>form):
                _fail("Native E05 event does not fit the independently observed form and source roster")
            for cause in causes:
                budget.charge(work=8)
                if not isinstance(cause,str) or cause not in starts or starts[cause]>=starts[key]:
                    _fail("Native E05 event does not follow its actual causal precedents")
            notes |= kind=="note"
            acoustic |= kind not in {"note","rest"}
        if (notes,acoustic)!=(mode!="acoustic",mode!="music"):
            _fail("Native E05 events do not satisfy the frozen production mode")
        return {"formSamples":int(in_samples),"tailSamples":frames-int(in_samples),
                "sourceCount":len(source_roster),"eventCount":len(event_roster),"sectionCount":len(sections)}


def pcm_digest(frames, channels, get_sample, budget, *, native):
    return pcm24_digest(frames, channels, get_sample, budget, native=native,
                        domain=b"ASTERION/G11/clean-E05-pcm24/v1\0", fail=_fail)


def capture_sound(native, sound, runner, role, artifacts, source_pin):
    result=native.get("result")
    if not isinstance(result,dict) or result.get("state")!="unaccepted-candidate":
        _fail("No actual ordinary E05 construction was returned")
    assets,objects,outputs=(result.get(key) for key in ("artifacts","objects","outputs"))
    if (not isinstance(assets,list) or not isinstance(objects,list) or not isinstance(outputs,list) or len(outputs)!=1
            or not all(isinstance(row,dict) for row in assets) or not all(isinstance(row,dict) for row in objects)):
        _fail("Ordinary E05 must report its actual native and conventional outputs")
    construction=next((row for row in objects if row.get("id")==result.get("construction")
                       and row.get("type")=="owned:E05-construction"),None)
    output=next((row for row in objects if row.get("id")==outputs[0] and row.get("type")=="media:audio"),None)
    if output is None or construction is None or not isinstance(output.get("payload"),dict) or not isinstance(construction.get("payload"),dict):
        _fail("Actual Sound output must preserve its separate owned score, mix and conventional export")
    shown,body=output["payload"],construction["payload"]
    rate,frames,channels=(shown.get(key) for key in ("sampleRate","samples","channels"))
    if (type(rate) is not int or rate<=0 or type(frames) is not int or not 0<frames<=sound["maximumFrames"]
            or type(channels) is not int or not 0<channels<=sound["maximumChannels"]
            or shown.get("score")!=body.get("score") or shown.get("sameTimeOrigin") is not True
            or shown.get("construction")!=construction["id"] or body.get("schema")!="asterion.retained-e05-stems/1"
            or body.get("soundMode")!=sound["inputs"]["soundMode"] or body.get("nativeScore") is not None
            or body.get("voiceProvider") is not None or not isinstance(body.get("stems"),list) or not body["stems"]
            or not isinstance(body.get("mastering"),dict)):
        _fail("Actual Sound must disclose the standalone score, master and owned stems on one native clock")
    waveforms=[row for row in assets if row.get("id")==shown.get("resource") and row.get("mime")==MIME
               and row.get("construction")==construction["id"]]
    if len(waveforms)!=1:
        _fail("Sound comparison must use its actual mastered WAV rather than an arbitrary stem")
    master=body.get("audio",{})
    if not isinstance(master,dict) or master.get("shape")!=[1,channels,frames] or not isinstance(master.get("values"),list) or len(master["values"])!=channels*frames:
        _fail("Actual mastered signal does not match the advertised channel/time extent")
    independent_clock=score_clock(body["score"],rate,frames,body["soundMode"],runner.budget)
    waveform=pcm_digest(frames,channels,lambda frame,channel:master["values"][channel*frames+frame],runner.budget,native=True)
    artifact=retain_wav(waveforms[0],sound,runner,role,artifacts,source_pin,require_pcm24=True)
    return {**artifact,"sampleRate":rate,"sampleCount":frames,"channels":channels,"nativePcm24Digest":waveform,
            "scoreClock":independent_clock,"soundMode":body["soundMode"],"instruction":sound["inputs"]["instruction"],
            "artisticAcceptanceEstablished":False}


def observe_retained(outcome, route, budget):
    sound=route["sound"]
    row=outcome.native_state.get("steps",{}).get(route["clean"],{})
    created=outcome.native_state.get("steps",{}).get(route["capture"],{}).get("result",{})
    result,proof=row.get("result",{}),row.get("observation",{})
    observed=result.get("soundObservation",{})
    revision=result.get("revision")
    audio=outcome.outputs.get(sound["wavArtifact"])
    if (result.get("namespace")!=route["namespace"] or revision!=created.get("revision")
            or result.get("profile")!="E05" or result.get("sourceSha256")!=created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation")!=KIND or proof.get("source")!=route["capture"]
            or proof.get("actualNativeDispatch") is not True or proof.get("requestDigest")!=digest(request(sound,revision))
            or audio is None or audio.media_type!=MIME or (audio.namespace,audio.revision)!=(route["namespace"],revision)
            or observed.get("artifact")!=sound["wavArtifact"] or observed.get("sha256")!=audio.sha256
            or observed.get("bytes")!=audio.size or not 0<audio.size<=sound["maximumAudioBytes"]
            or observed.get("instruction")!=sound["inputs"]["instruction"] or observed.get("soundMode")!=sound["inputs"]["soundMode"]
            or observed.get("artisticAcceptanceEstablished") is not False):
        _fail("Retained Sound does not match the actual captured new producer and frozen held-out brief")
    with outcome.sources.read(audio,budget) as raw:
        with decode_audio(raw,budget,maximum_frames=sound["maximumFrames"],maximum_channels=sound["maximumChannels"]) as decoded:
            channels,frames=decoded["channels"],decoded["frames"]
            if (frames!=observed.get("sampleCount") or decoded["sampleRate"]!=observed.get("sampleRate")
                    or channels!=observed.get("channels") or decoded["samplePeak"]<=0):
                _fail("Independent mastered playback does not match the actual sound extent, time origin and signal")
            waveform=pcm_digest(frames,channels,lambda frame,channel:float(decoded["audio"][frame,channel]),budget,native=False)
            if waveform!=observed.get("nativePcm24Digest"):
                _fail("Independent full WAV waveform differs from the native mastered signal")
            playback={key:decoded[key] for key in ("frames","sampleRate","channels","duration","samplePeak")}
            playback["pcm24Digest"]=waveform
    return {**result,"dispatch":proof,"independentPlayback":playback}
