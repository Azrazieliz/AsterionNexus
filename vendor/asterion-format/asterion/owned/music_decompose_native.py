"""Owned blind audition components, directly from a pinned original Sound resource."""
from math import isfinite

from .contracts import OwnedFault
from .audio_window_native import complete_audio_request
from .production_native import length,native_invocation,resource_functions,scoped_request,uuid_functions
from .resolver_native import array,at,bind,branch,call,compare,concat,const,get,map_,record,require,var


def policy(value,codec):
    counts={"maximumRank","frameSamples","hopSamples","iterations","maximumFrames","maximumSamples","maximumChannels"}
    if (not isinstance(value,dict) or set(value)!=counts|{"minimumMagnitude"} or
            any(type(value[k]) is not int or value[k]<=0 for k in counts) or
            type(value["minimumMagnitude"]) not in (int,float) or not isfinite(value["minimumMagnitude"]) or value["minimumMagnitude"]<=0):
        raise OwnedFault("invalid_profile","Original sound decomposition needs an explicit numerical and resource envelope")
    frame=value["frameSamples"];hop=value["hopSamples"]
    if (frame<16 or frame&(frame-1) or hop>frame//2 or value["maximumRank"]>=value["maximumFrames"] or
            value["maximumSamples"]>codec["maximumFrames"] or value["maximumChannels"]>codec["maximumChannels"]):
        raise OwnedFault("invalid_profile","Decomposition frame, factor, codec and channel capacities are incompatible")
    return value


def decompose_program(namespace,plan,operations):
    inputs={"op":"input","path":""}
    entries={key:operations[name] for key,name in plan["entries"].items()}
    functions={**resource_functions(),**uuid_functions()}
    def invoke(key,**values):return get(native_invocation(namespace,entries[key],record(**values)),"/result")
    def both(*items):return {"op":"and","items":list(items)}
    original=var("handle");meter=get(var("decomposed"),"/measurement");signal=var("component")
    args=[const(namespace),get(inputs,"/seed")]
    output=bind([
        ("role",get(signal,"/kind","spectral-component")),
        ("identity",record(operation=const(plan["operation"]),source=original,originalSha256=var("digest"),
            rank=get(inputs,"/rank"),index=get(signal,"/index"),role=var("role"))),
        ("object",call("identity",*args,record(scope=var("identity"),artifact=const(False)))),
        ("resource",call("identity",*args,record(scope=var("identity"),artifact=const(True)))),
        ("scaled",invoke("gain",signal=get(signal,"/signal"),gain=get(meter,"/linearExportGain"),sampleRate=const(plan["sample_rate"]))),
        ("file",invoke("wav",media=get(var("scaled"),"/signal"))),
    ],record(id=var("object"),object=record(id=var("object"),kind=const("Object"),type=const("media:audio"),
        payload=record(role=const("executable.results"),title=branch(compare("eq",var("role"),const("recombination-residual")),
            const("Recombination residual"),const("Isolated spectral component")),
            resource=var("resource"),mime=const("audio/wav"),sampleRate=const(plan["sample_rate"]),
            sameTimeOrigin=const(True),originalSha256=var("digest"),componentIndex=get(signal,"/index"),attribution=const("unresolved"),
            representation=record(operation=const(plan["operation"]),scope=var("identity"),model=var("model"),measurement=meter),
            exports=array(record(format=const("wav"),resource=var("resource"),filename=const("Asterion-audition-component.wav"))))),
        artifact=record(id=var("resource"),bytes=get(var("file"),"/bytes"),sha256=get(var("file"),"/sha256"),mime=get(var("file"),"/mime"),
            filename=const("Asterion-audition-component.wav"))))
    direct=get(inputs,"/resource",None)
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":bind([
        ("selected",get(inputs,"/nativeInputs/source",[])),
        ("handle",branch(compare("eq",direct,const(None)),at(require(compare("eq",length(var("selected")),const(1)),
            var("selected"),"one-selected-original-sound-resource"),const(0)),direct)),
        ("metadata",get({"op":"native.query","request":scoped_request(original,operation=const("resourceInfo"),
            id=get(original,"/object"))},"/info")),
        ("digest",get(var("metadata"),"/sha256")),
        ("admission",require(both(compare("gt",get(var("metadata"),"/size"),const(0)),
            compare("le",get(var("metadata"),"/size"),const(plan["maximum_source_bytes"])),
            {"op":"or","items":[compare("eq",get(inputs,"/originalSha256",None),const(None)),
                compare("eq",get(inputs,"/originalSha256",None),var("digest"))]}),const(True),"bounded-exact-original-sound-resource")),
        ("decoded",complete_audio_request(original,get(inputs,"/track",None),plan["source_audio_limits"],plan["maximum_source_bytes"])),
        ("admitted_clock",require(both(compare("eq",get(var("decoded"),"/sourceSha256"),var("digest")),
            compare("eq",get(var("decoded"),"/sampleRate"),const(plan["sample_rate"]))),const(True),"exact-original-and-E05-profile-sample-clock")),
        ("decomposed",invoke("separate",signal=get(var("decoded"),"/audio"),sampleRate=const(plan["sample_rate"]),rank=get(inputs,"/rank"))),
        ("model",call("identity",*args,record(original=original,sha256=var("digest"),rank=get(inputs,"/rank"),role=const("spectral-decomposition-model")))),
        ("components",concat(get(var("decomposed"),"/components"),array(record(index=const(-1),kind=const("recombination-residual"),
            signal=get(var("decomposed"),"/residual"))))),
        ("rows",map_(var("components"),"component",output)),
    ],record(artifacts=map_(var("rows"),"row",get(var("row"),"/artifact")),objects=concat(map_(var("rows"),"row",get(var("row"),"/object")),
        array(record(id=var("model"),kind=const("Object"),type=const("owned:E05-source-decomposition"),
            payload=record(original=original,sha256=var("digest"),model=get(var("decomposed"),"/factorModel"),measurement=meter)))),
        outputs=map_(var("rows"),"row",get(var("row"),"/id")),source=record(original=original,sha256=var("digest"),sampleRate=const(plan["sample_rate"])),
        construction=var("model"),measurement=meter,state=const("unaccepted-original-source-decomposition")))}
