"""Direct file-owned physical sound construction on the native phone runtime."""
from __future__ import annotations

from copy import deepcopy
from math import isfinite
from .contracts import OwnedFault
from .resolver import object_schema
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,merge,require,function
from .production_native import length,integer,arithmetic,native_invocation


def acoustic_policy(value):
    keys=("maximumModes","maximumSamples","maximumTotalSamples","maximumImpulseSamples","maximumChannels","maximumReflectionOrder",
          "maximumPaths","fractionalSupport","blockSize","maximumTailSamples")
    if not isinstance(value,dict) or set(value) not in (set(keys),set(keys)|{"generalRoom"}) or any(type(value[k]) is not int or value[k]<=0 for k in keys):
        raise OwnedFault("invalid_resource_profile","Physical Sound requires its actual complete modal, room, transform and retained-state bounds")
    if value["blockSize"]&(value["blockSize"]-1) or value["maximumSamples"]>value["maximumTotalSamples"]:
        raise OwnedFault("invalid_resource_profile","The actual acoustic partition and total sample clocks are incompatible")
    if "generalRoom" in value:
        mesh=value["generalRoom"]
        keys=("maximumFacets","maximumDiffuseRays","maximumDiffuseBounces")
        spectral={"maximumSpectralDegree","maximumSpectralDelaySamples"}
        if not isinstance(mesh,dict) or not set(keys)<=mesh.keys() or set(mesh)-set(keys)-spectral-{"lateField"} or any(type(mesh[k]) is not int or mesh[k]<=0 for k in keys):
            raise OwnedFault("invalid_resource_profile","General acoustic reconstruction needs explicit finite facet and ray-frontier bounds")
        if set(mesh)&spectral and (not spectral<=mesh.keys() or any(type(mesh[k]) is not int or mesh[k]<=0 for k in spectral)
                or mesh["maximumSpectralDegree"]>24 or mesh["maximumSpectralDelaySamples"]>=value["maximumImpulseSamples"]):
            raise OwnedFault("invalid_resource_profile","Acoustic spectral filters need finite precision and frame-delay bounds")
        if "lateField" in mesh:
            late=mesh["lateField"]
            keys=("maximumLines","maximumBands","maximumLineDelaySamples")
            if not isinstance(late,dict) or set(late) not in (set(keys),set(keys)|{"maximumCalibrationGain"}) or any(type(late[k]) is not int or late[k]<=0 for k in keys) or late["maximumLines"]<2:
                raise OwnedFault("invalid_resource_profile","Room decay requires bounded strictly delayed feedback lines and bands")
            if "maximumCalibrationGain" in late and (type(late["maximumCalibrationGain"]) not in (int,float)
                    or not isfinite(late["maximumCalibrationGain"]) or late["maximumCalibrationGain"]<1):
                raise OwnedFault("invalid_resource_profile","Measured room calibration needs a bounded finite projection correction")
    return deepcopy(value)


def acoustic_schema(policy,text_bytes):
    p=acoustic_policy(policy)
    real={"type":"number","maxDigits":24};positive={**real,"minimum":0};strict={**real,"exclusiveMinimum":0}
    label={"type":"string","minLength":1,"maxLength":text_bytes}
    count={"type":"integer","minimum":0,"maxDigits":20}
    arr=lambda item,maximum,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":maximum}
    vector=arr(real,3,3)
    mode=object_schema({"frequency_hz":strict,"damping_ratio":{**positive,"exclusiveMaximum":1},"effective_mass":strict,"participation":real})
    clock={"source":vector,"receivers":arr(vector,p["maximumChannels"],1),"samples":{**count,"minimum":1,"maximum":p["maximumImpulseSamples"]},
        "reflectionOrder":{**count,"maximum":p["maximumReflectionOrder"]},"soundSpeed":strict,"airAbsorption":positive,
        "sourceUnit":label,"outputUnit":label}
    room=object_schema({**clock,"dimensions":arr(strict,3,3),"walls":arr({**real,"minimum":-1,"maximum":1},6,6)})
    rooms=[{"type":"null"},room]
    if "generalRoom" in p:
        mesh=p["generalRoom"]
        facet=object_schema({"vertices":arr(vector,3,3),"pressureReflection":{**real,"minimum":-1,"maximum":1},
            "scatteringEnergy":{**positive,"maximum":1}})
        facet["properties"]["effectiveSpecularPressureReflection"]={**real,"minimum":-1,"maximum":1}
        fields={**clock,"schema":{"const":"asterion.acoustic-room-facets/1"},
            "facets":arr(facet,mesh["maximumFacets"],1),"geometricToleranceM":strict,
            "diffuseRays":{**count,"maximum":mesh["maximumDiffuseRays"]},
            "diffuseBounces":{**count,"maximum":mesh["maximumDiffuseBounces"]},
            "seed":{**count,"maximum":2**64-1}}
        room_mesh=object_schema(fields)
        if "maximumSpectralDegree" in mesh:
            order=mesh["maximumSpectralDegree"]
            facet["properties"]["spectralSpecularPressure"]=arr({**real,"minimum":-1,"maximum":1},order+1,2)
            room_mesh["properties"]["spectralReflectionDegree"]={**count,"minimum":1,"maximum":order}
        if "lateField" in mesh:
            late=mesh["lateField"]
            mix=arr({**real,"minimum":-1,"maximum":1},late["maximumLines"],2)
            room_mesh["properties"]["lateField"]=object_schema({
                "delaySamples":arr({**count,"minimum":1,"maximum":late["maximumLineDelaySamples"]},late["maximumLines"],2),
                "startSample":{**count,"maximum":p["maximumImpulseSamples"]-1},
                "fadeInSamples":{**count,"maximum":p["maximumImpulseSamples"]-1},
                "splitHz":arr(strict,late["maximumBands"]-1),"decaySeconds":arr(strict,late["maximumBands"],1),
                "sourceMix":mix,"receiverMix":arr(mix,p["maximumChannels"],1)})
            if "maximumCalibrationGain" in late:
                layout=arr(label,p["maximumChannels"],1)
                room_mesh["properties"].update(roomRevision=label,receiverLayout=layout)
                room_mesh["properties"]["lateField"]["properties"]["calibration"]=object_schema({
                    "schema":{"const":"asterion.room-decay-fit-result/1"},"state":{"const":"fitted"},
                    "roomRevision":label,"sampleRate":{**count,"minimum":1},"receiverLayout":layout,
                    "analysisStartSample":{**count,"maximum":p["maximumImpulseSamples"]-1},
                    "analysisEndSample":{**count,"minimum":1,"maximum":p["maximumImpulseSamples"]},
                    "splitHz":arr(strict,late["maximumBands"]-1),"decaySeconds":arr(strict,late["maximumBands"],1),
                    "receiverBandEnergy":arr(arr(strict,late["maximumBands"],1),p["maximumChannels"],1)})
        rooms.append(room_mesh)
    return object_schema({"excitationChannel":{**count,"maximum":p["maximumChannels"]-1},"forceScale":real,"observationGain":real,
        "sourceUnit":label,"outputUnit":label,"modes":arr(mode,p["maximumModes"]),"room":{"oneOf":rooms},
        "tailSamples":{**count,"maximum":p["maximumTailSamples"]}})


def acoustic_functions(namespace,plan,entries):
    p=acoustic_policy(plan["physical_acoustics"])
    required={"modal_source","room_impulse","acoustic_convolution"}
    if not required<=entries.keys():raise OwnedFault("incomplete_plan","Sound physical construction lacks actual native modal/room/streaming response operations")
    f={}
    signal,construction,state,offset=var("signal"),var("construction"),var("state"),var("offset")
    range_=lambda n:{"op":"range","start":const(0),"end":n}
    both=lambda *items:{"op":"and","items":list(items)}
    invoke=lambda name,value:get(native_invocation(namespace,entries[name],value),"/result")
    f["acoustic.force-window"]=function(["signal","offset","end"],merge(signal,record(values=map_(get(signal,"/values"),"sample",branch(
        compare("lt",integer("add",offset,integer("rem",var("index"),get(signal,"/shape/2"))),var("end")),var("sample"),const(0.))))))
    f["acoustic.extend"]=function(["signal","tail"],bind([
        ("samples",integer("add",get(signal,"/shape/2"),var("tail"))),
        ("bound",require(both(compare("ge",var("tail"),const(0)),compare("le",var("tail"),const(p["maximumTailSamples"])),
            compare("le",var("samples"),const(p["maximumSamples"]))),const(True),"complete-native-source-and-response-tail"))],
        record(shape=array(const(1),get(signal,"/shape/1"),var("samples")),dtype=const("float64"),values={"op":"fold","value":range_(get(signal,"/shape/1")),"itemName":"channel","initial":const([]),
            "body":{"op":"concat","args":[var("acc"),map_(range_(var("samples")),"sample",branch(compare("lt",var("sample"),get(signal,"/shape/2")),
                at(get(signal,"/values"),integer("add",integer("mul",var("channel"),get(signal,"/shape/2")),var("sample"))),const(0.)))]}})))
    selected=record(shape=array(const(1),const(1),get(signal,"/shape/2")),dtype=const("float64"),values=map_(range_(get(signal,"/shape/2")),"sample",
        arithmetic("mul",get(construction,"/forceScale"),at(get(signal,"/values"),integer("add",integer("mul",get(construction,"/excitationChannel"),get(signal,"/shape/2")),var("sample"))))))
    f["acoustic.realize"]=function(["signal","construction","state","offset"],branch(compare("eq",construction,const(None)),
        record(signal=signal,state=const(None),measurement=const(None)),bind([
            ("identity",{"op":"digest","domain":"owned-physical-source-construction/v1","value":construction}),
            ("tail",require(both(compare("ge",get(construction,"/tailSamples"),const(0)),compare("le",get(construction,"/tailSamples"),const(p["maximumTailSamples"])),
                branch(compare("eq",get(construction,"/room"),const(None)),const(True),compare("ge",get(construction,"/tailSamples"),
                    integer("sub",get(construction,"/room/samples"),const(1))))),const(True),
                "declared-physical-response-tail-covers-complete-finite-room-filter-and-processing-latency")),
            ("clock",require(both(compare("ge",get(construction,"/excitationChannel"),const(0)),compare("lt",get(construction,"/excitationChannel"),get(signal,"/shape/1")),
                branch(compare("eq",state,const(None)),compare("eq",offset,const(0)),both(compare("eq",get(state,"/schema"),const("asterion.physical-source-state/1")),
                    compare("eq",get(state,"/construction"),var("identity")),compare("eq",get(state,"/nextSample"),offset)))),const(True),"actual-physical-source-state-and-force-channel")),
            ("excitation",selected),
            ("modal",branch(compare("eq",length(get(construction,"/modes")),const(0)),record(signal=var("excitation"),state=const(None),measurement=const(None)),
                invoke("modal_source",record(signal=var("excitation"),modes=get(construction,"/modes"),sampleRate=const(plan["sample_rate"]),sampleOffset=offset,
                    outputUnit=get(construction,"/outputUnit"),state=get(state,"/modal",None))))),
            ("radiated",merge(get(var("modal"),"/signal"),record(values=map_(get(var("modal"),"/signal/values"),"sample",arithmetic("mul",var("sample"),get(construction,"/observationGain")))))),
            ("room",branch(compare("eq",get(construction,"/room"),const(None)),const(None),branch(compare("eq",state,const(None)),
                invoke("room_impulse",record(sampleRate=const(plan["sample_rate"]),room=get(construction,"/room"))),get(state,"/room")))),
            ("propagated",branch(compare("eq",var("room"),const(None)),record(signal=var("radiated"),state=const(None),measurement=const(None)),
                invoke("acoustic_convolution",record(signal=var("radiated"),impulse=get(var("room"),"/signal"),sampleRate=const(plan["sample_rate"]),sampleOffset=offset,state=get(state,"/convolution",None))))),
        ],record(signal=get(var("propagated"),"/signal"),state=record(schema=const("asterion.physical-source-state/1"),construction=var("identity"),
            nextSample=integer("add",offset,get(signal,"/shape/2")),modal=get(var("modal"),"/state"),room=var("room"),convolution=get(var("propagated"),"/state")),
            measurement=record(modal=get(var("modal"),"/measurement"),propagation=get(var("room"),"/measurement",None),convolution=get(var("propagated"),"/measurement"),
                sourceUnit=get(construction,"/sourceUnit"),outputUnit=get(construction,"/outputUnit"),forceScale=get(construction,"/forceScale"),observationGain=get(construction,"/observationGain"),
                declaredTailSamples=get(construction,"/tailSamples"),remainingMechanicalEnergyJ=get(var("modal"),"/measurement/finalMechanicalEnergyJ",None),
                modalResidualRetained=compare("ne",get(var("modal"),"/state"),const(None)),
                algorithmicLatencySamples=branch(compare("eq",var("room"),const(None)),const(0),
                    get(var("room"),"/measurement/algorithmicLatencySamples",p["fractionalSupport"])),
                independentAcousticAcceptance=const("required"))))))
    return f
