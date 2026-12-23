"""Re-export a selected E06 take after one bounded native pitch correction."""
from math import isfinite

from .contracts import OwnedFault
from .resolver_native import const,var,record,get,bind,at,call,compare,require,branch,function
from .production_native import length,native_invocation,native_result,scoped_request,uuid_functions


def correction_policy(value,calibration,maximum_samples):
    keys={"maximumEditSamples","edgeFadeSamples","maximumCorrectionCents","maximumErrorCents","maximumSourceDriftCents"}
    if (not isinstance(value,dict) or set(value)!=keys or
            any(type(value[k]) is not int or not 1<=value[k]<=maximum_samples for k in ("maximumEditSamples","edgeFadeSamples")) or
            any(type(value[k]) not in (int,float) or not isfinite(value[k]) or value[k]<=0 for k in keys-{"maximumEditSamples","edgeFadeSamples"})):
        raise OwnedFault("invalid_profile","Voice pitch repair needs exact admitted sample, fade and cents limits")
    if value["maximumEditSamples"]<=2*value["edgeFadeSamples"] or value["maximumCorrectionCents"]>900:
        raise OwnedFault("invalid_profile","Local voiced phase correction exceeds its supported overlap domain")
    observed=("analysisChannel","minimumFrequencyHz","maximumFrequencyHz","minimumRms","maximumNormalizedTrough","calibration")
    return {**value,**{key:calibration[key] for key in observed}}


def correction_program(namespace,plan,operations):
    if "splice_correct" in plan["entries"]:
        return scoped_correction_program(namespace,plan,operations)
    entries={key:operations[name] for key,name in plan["entries"].items()}
    inputs={"op":"input","path":""}
    handle=var("handle")
    def both(*items):return {"op":"and","items":list(items)}
    def load(identity):
        return get({"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=identity,limit=const(1))},"/records")
    def single(identity,reason):
        return bind([("rows",load(identity))],at(require(compare("eq",length(var("rows")),const(1)),var("rows"),reason),const(0)))
    args=record(signal=get(var("prior"),"/realization/signal"),sampleRate=const(plan["sample_rate"]),
        startSample=get(inputs,"/startSample"),endSample=get(inputs,"/endSample"),targetHz=get(inputs,"/targetHz"))
    body=bind([
        ("handle",require(both(compare("eq",get(inputs,"/voiceSource/namespace"),const(namespace)),
            compare("eq",get(inputs,"/voiceSource/revision"),get(inputs,"/revision"))),get(inputs,"/voiceSource"),"local-pinned-voice-correction-only")),
        ("audio",single(get(handle,"/object"),"exact-retained-vocal-take")),
        ("reference",require(both(compare("eq",get(var("audio"),"/type"),const("media:audio")),
            compare("eq",get(var("audio"),"/payload/sampleRate"),const(plan["sample_rate"])),
            compare("ne",get(var("audio"),"/payload/performance",None),const(None))),
            get(var("audio"),"/payload"),"select-an-actual-vocal-take-not-music-or-a-study")),
        ("source",single(get(var("reference"),"/construction"),"exact-retained-vocal-construction")),
        ("prior",require(compare("eq",get(var("source"),"/type"),const("owned:E06-construction")),
            get(var("source"),"/payload"),"actual-E06-operational-voice-state")),
        ("repair",get(native_invocation(namespace,entries["pitch_correct"],args),"/result")),
        ("wav",get(native_invocation(namespace,entries["export"],record(media=get(var("repair"),"/signal"))),"/result")),
        ("flac",get(native_invocation(namespace,entries["export_flac"],record(media=get(var("repair"),"/signal"))),"/result")),
        ("pitchRepair",record(source=handle,priorConstruction=get(var("reference"),"/construction"),
            correction=get(var("repair"),"/measurement"),scorePitchAuthorityRetained=const(True))),
    ],native_result("E06",namespace,plan,payload=record(sampleRate=const(plan["sample_rate"]),samples=get(var("repair"),"/clock/samples"),
        transcript=get(var("reference"),"/transcript"),pronunciation=get(var("reference"),"/pronunciation"),
        pronunciationAuthority=get(var("reference"),"/pronunciationAuthority",None),
        score=get(var("reference"),"/score"),performance=get(var("reference"),"/performance"),identity=get(var("reference"),"/identity",None),
        pitchRepair=var("pitchRepair")),construction=record(transcript=get(var("prior"),"/transcript"),
            pronunciation=get(var("prior"),"/pronunciation"),pronunciationAuthority=get(var("prior"),"/pronunciationAuthority",None),
            score=get(var("prior"),"/score"),performance=get(var("prior"),"/performance"),
            timeline=get(var("prior"),"/timeline"),realization=record(signal=get(var("repair"),"/signal"),source=get(var("reference"),"/identity",None)),
            pitchRepair=var("pitchRepair"),empiricalAcceptance=const("pending")),
        encoded=var("wav"),format_="wav",medium="media:audio",alternate_exports=(("flac",var("flac")),)))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":uuid_functions(),"body":body}


def scoped_edit_policy(value,maximum_samples):
    integer={"maximumEditSamples","edgeFadeSamples","maximumUnits","maximumControlPoints"}
    real={"maximumBoundaryRmsDelta","minimumInteriorRmsChange"}
    if (not isinstance(value,dict) or set(value)!=integer|real or
            any(type(value[k]) is not int or not 1<=value[k]<=maximum_samples for k in integer) or
            any(type(value[k]) not in (int,float) or not isfinite(value[k]) or not 0<value[k]<=2 for k in real) or
            value["edgeFadeSamples"]<2 or value["maximumEditSamples"]<=2*value["edgeFadeSamples"]):
        raise OwnedFault("invalid_profile","Scoped vocal correction needs admitted alignment extents, fades and audible-difference bounds")
    return value


def scoped_correction_program(namespace,plan,operations):
    """Bind the same-revision base and audition take, then apply one edit."""
    entries={key:operations[name] for key,name in plan["entries"].items()}
    inputs={"op":"input","path":""}
    handle=var("handle")
    def both(*items):return {"op":"and","items":list(items)}
    def single(identity,reason):
        request=scoped_request(handle,operation=const("get"),kind=const("objects"),id=identity,limit=const(1))
        return bind([("rows",get({"op":"native.query","request":request},"/records"))],
            at(require(compare("eq",length(var("rows")),const(1)),var("rows"),reason),const(0)))
    clipped=get(var("audioPayload"),"/identity",None)
    owner=branch(compare("eq",clipped,const(None)),record(namespace=const(namespace),revision=var("revision"),kind=const("owned-E06-autonomous")),
        record(namespace=get(clipped,"/namespace"),revision=get(clipped,"/revision"),operation=get(clipped,"/operation"),
            kind=const("clipped-Character-owned-identity")))
    functions=uuid_functions()
    functions["voice.scoped-take"]=function(["handle","revision"],bind([
        ("handle",require(both(compare("eq",get(handle,"/namespace"),const(namespace)),compare("eq",get(handle,"/revision"),var("revision"))),
            handle,"exact-current-retained-E06-take-scope")),
        ("audio",single(get(handle,"/object"),"one-exact-retained-E06-audio-take")),
        ("audioPayload",require(both(compare("eq",get(var("audio"),"/type"),const("media:audio")),
            compare("eq",get(var("audio"),"/payload/sampleRate"),const(plan["sample_rate"])),
            compare("ne",get(var("audio"),"/payload/performance",None),const(None))),get(var("audio"),"/payload"),
            "select-an-actual-retained-E06-voice-not-a-sound-or-study")),
        ("object",single(get(var("audioPayload"),"/construction"),"one-exact-retained-vocal-construction")),
        ("prior",require(both(compare("eq",get(var("object"),"/type"),const("owned:E06-construction")),
            compare("eq",get(var("audioPayload"),"/performance"),get(var("object"),"/payload/performance")),
            compare("eq",get(var("audioPayload"),"/transcript"),get(var("object"),"/payload/transcript")),
            compare("eq",get(var("audioPayload"),"/score"),get(var("object"),"/payload/score"))),
            get(var("object"),"/payload"),"pinned-owned-E06-operational-samples-and-semantics")),
    ],record(signal=get(var("prior"),"/realization/signal"),take=handle,construction=get(var("object"),"/id"),
        transcript=get(var("prior"),"/transcript"),performance=get(var("prior"),"/performance"),score=get(var("prior"),"/score"),
        pronunciation=get(var("prior"),"/pronunciation"),pronunciationAuthority=get(var("prior"),"/pronunciationAuthority",None),
        identity=get(var("audioPayload"),"/identity",None),identityOwner=owner)))
    def scope(take):
        return record(**{key:get(take,"/"+key) for key in ("transcript","performance","score","pronunciation","identityOwner")})
    a,z=var("base"),var("candidate")
    repair=var("scopedRepair")
    body=bind([
        ("distinct",require(compare("ne",get(inputs,"/voiceSource/object"),get(inputs,"/revisionCandidate/object")),
            const(True),"base-and-audition-must-be-distinct-actually-realized-takes")),
        ("base",call("voice.scoped-take",get(inputs,"/voiceSource"),get(inputs,"/revision"))),
        ("candidate",call("voice.scoped-take",get(inputs,"/revisionCandidate"),get(inputs,"/revision"))),
        ("edited",get(native_invocation(namespace,entries["splice_correct"],record(signal=get(a,"/signal"),candidateSignal=get(z,"/signal"),
            sampleRate=const(plan["sample_rate"]),base=scope(a),candidate=scope(z),correctionKind=get(inputs,"/correctionKind"),
            startSample=get(inputs,"/startSample"),endSample=get(inputs,"/endSample"))),"/result")),
        ("wav",get(native_invocation(namespace,entries["export"],record(media=get(var("edited"),"/signal"))),"/result")),
        ("flac",get(native_invocation(namespace,entries["export_flac"],record(media=get(var("edited"),"/signal"))),"/result")),
        ("scopedRepair",record(schema=const("asterion.voice-selected-correction/1"),
            base=record(take=get(a,"/take"),construction=get(a,"/construction"),pronunciationAuthority=get(a,"/pronunciationAuthority")),
            candidate=record(take=get(z,"/take"),construction=get(z,"/construction"),pronunciationAuthority=get(z,"/pronunciationAuthority")),
            measurement=get(var("edited"),"/measurement"),canonicalAuthorityChanged=const(False),receiverAdaptation=const(False))),
    ],native_result("E06",namespace,plan,payload=record(sampleRate=const(plan["sample_rate"]),samples=get(var("edited"),"/performance/sampleCount"),
        transcript=get(a,"/transcript"),pronunciation=get(var("edited"),"/pronunciation"),
        pronunciationAuthority=record(kind=const("pinned-selected-composite"),witness=repair),
        score=get(var("edited"),"/score"),performance=get(var("edited"),"/performance"),identity=get(a,"/identity"),scopedRepair=repair),
        construction=record(transcript=get(a,"/transcript"),pronunciation=get(var("edited"),"/pronunciation"),
            pronunciationAuthority=record(kind=const("pinned-selected-composite"),witness=repair),
            score=get(var("edited"),"/score"),performance=get(var("edited"),"/performance"),
            timeline=record(sampleRate=const(plan["sample_rate"]),samples=get(var("edited"),"/performance/sampleCount"),
                units=get(var("edited"),"/performance/units"),scopedFrom=repair),
            realization=record(signal=get(var("edited"),"/signal"),source=get(a,"/identity"),receiverAdaptation=const(False)),
            scopedRepair=repair,empiricalAcceptance=const("pending")),
        encoded=var("wav"),format_="wav",medium="media:audio",alternate_exports=(("flac",var("flac")),)))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
