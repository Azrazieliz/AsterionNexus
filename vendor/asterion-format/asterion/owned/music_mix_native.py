"""Verify exact original mix/stem media before coupled level inversion."""
from math import isfinite

from .contracts import OwnedFault
from .music_acquisition_native import original_audio_bindings
from .production_native import length,native_invocation,resource_functions
from .resolver_native import bind,call,compare,const,function,get,map_,record,require,var


def policy(value,codec):
    counts={"maximumStems","maximumFrames","maximumChannels","maximumWindows","minimumFitFrames","minimumSelectionFrames"}
    reals={"relativeRankFloor","minimumRms","maximumGain","minimumSelectionImprovement","maximumSelectionNormalizedRms"}
    if not isinstance(value,dict) or set(value)!=counts|reals or any(type(value[k]) is not int or value[k]<=0 for k in counts) or any(
        type(value[k]) not in (int,float) or not isfinite(value[k]) or value[k]<=0 for k in reals):
        raise OwnedFault("invalid_profile","Original mix inversion needs its explicitly bounded numerical observation policy")
    if (value["maximumChannels"]>codec["maximumChannels"] or value["maximumFrames"]>codec["maximumFrames"]
            or value["minimumFitFrames"]+value["minimumSelectionFrames"]>value["maximumFrames"]
            or value["maximumWindows"]<2 or value["relativeRankFloor"]>=1):
        raise OwnedFault("invalid_profile","Original mix decoder and held-out inversion extents differ")
    return value


def observe_program(namespace,plan,operations):
    io={"op":"input","path":""}
    funcs=resource_functions()
    entries={key:operations[name] for key,name in plan["entries"].items()}
    item=var("item")
    aliases=record(resource=get(item,"/resource"),originalSha256=get(item,"/sha256"),track=get(item,"/track",None))
    decoded=var("decoded")
    funcs["mix-observe.load"]=function(["item"],bind(original_audio_bindings(namespace,plan,entries["decode"],aliases),
        record(
            signal=get(decoded,"/audio"),
            source=record(handle=get(item,"/resource"),sha256=get(item,"/sha256"),sampleRate=get(decoded,"/sampleRate"),
                frames=get(decoded,"/audio/shape/2"),channels=get(decoded,"/audio/shape/1"),startSample=const(0),
                track=get(decoded,"/native/track",None)),
        )))
    stem=var("stem")
    bodies=map_(get(io,"/stems"),"input",bind([
        ("stem",call("mix-observe.load",var("input"))),
    ],record(signal=get(stem,"/signal"),role=get(var("input"),"/role"),startSample=get(var("input"),"/startSample"),
        source=record(role=get(var("input"),"/role"),handle=get(stem,"/source/handle"),sha256=get(stem,"/source/sha256"),
            sampleRate=get(stem,"/source/sampleRate"),frames=get(stem,"/source/frames"),channels=get(stem,"/source/channels"),
            track=get(stem,"/source/track"),startSample=get(var("input"),"/startSample")))))
    mix=var("mix")
    body=bind([
        ("bounded",require({"op":"and","items":[compare("gt",length(get(io,"/stems")),const(0)),
            compare("le",length(get(io,"/stems")),const(plan["maximum_mix_stems"]))]},const(True),"bounded-actual-isolated-stems")),
        ("mix",call("mix-observe.load",get(io,"/mix"))),
        ("stems",bodies),
        ("fit",get(native_invocation(namespace,entries["measure"],record(mix=get(mix,"/signal"),sampleRate=get(mix,"/source/sampleRate"),
            windows=get(io,"/windows"),stems=map_(var("stems"),"stem",record(role=get(stem,"/role"),
                signal=get(stem,"/signal"),sampleRate=get(stem,"/source/sampleRate"),startSample=get(stem,"/startSample"))))),"/result")),
    ],record(gains=get(var("fit"),"/gains"),measurement=get(var("fit"),"/measurement"),
        source=record(mix=get(mix,"/source"),stems=map_(var("stems"),"stem",get(stem,"/source")),windows=get(io,"/windows")),
        state=get(var("fit"),"/state"),independentlyCalibratedAcrossWorks=const(False),requiresIndependentEnrollment=const(True)))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":funcs,"body":body}
