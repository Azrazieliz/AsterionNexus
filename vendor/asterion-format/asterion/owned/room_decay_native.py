"""Authorized original-IR acquisition for E05's typed room feedback model."""
from __future__ import annotations

from copy import deepcopy
from math import isfinite

from ..knowledge_providers import C,V,I,G,Q,R,L,T,Call,Map,Len,Both,Require,Program
from .contracts import OwnedFault
from .production_native import resource_functions
from .audio_window_native import complete_audio_request


def room_decay_policy(value,physical,rate):
    counts=("maximumCaptures","maximumSourceBytes","maximumSamples","maximumChannels","maximumBands",
        "minimumRegressionPoints","minimumFitWorks","minimumSelectionWorks")
    numbers=("minimumR2","maximumSelectionDecayRatio","maximumSelectionEnergyRatio")
    fields=set(counts)|set(numbers)
    if not isinstance(value,dict) or set(value) not in (fields,fields|{"specularCalibration"}) or any(type(value[k]) is not int or value[k]<=0 for k in counts):
        raise OwnedFault("invalid_room_decay_policy","Original room decay capture and estimation extents must be explicit")
    if any(type(value[k]) not in (int,float) or not isfinite(value[k]) for k in numbers) or not 0<value["minimumR2"]<=1 or any(value[k]<1 for k in numbers[1:]):
        raise OwnedFault("invalid_room_decay_policy","Actual room decay independent selection needs finite relative limits")
    if ("maximumCalibrationGain" not in physical.get("generalRoom",{}).get("lateField",{})
        or value["maximumBands"]>physical["generalRoom"]["lateField"]["maximumBands"]
        or value["maximumChannels"]>physical["maximumChannels"] or type(rate) is not int or rate<=0
        or value["minimumFitWorks"]+value["minimumSelectionWorks"]>value["maximumCaptures"]):
        raise OwnedFault("invalid_room_decay_policy","Measured bands and receiver layout must have a compatible E05 production operation")
    result=deepcopy(value)
    if "specularCalibration" in result:
        reflection=result["specularCalibration"]
        counts=("maximumCaptureSupport",)
        numbers=("maximumResidualFraction","maximumHeldOutAbsolutePressureError","minimumDirectPressure")
        base=set(counts)|set(numbers)
        spectral={"minimumSpectralRelativePivot","maximumHeldOutWaveformResidual"}
        if (not isinstance(reflection,dict) or set(reflection) not in (base,base|spectral)
            or type(reflection["maximumCaptureSupport"]) is not int or not 1<=reflection["maximumCaptureSupport"]<=physical["fractionalSupport"]
            or any(type(reflection[k]) not in (int,float) or not isfinite(reflection[k]) or reflection[k]<=0 for k in numbers)
            or any(reflection[k]>1 for k in numbers[:2])):
            raise OwnedFault("invalid_room_decay_policy","Fitting measured early reflection needs bounded clock, pressure and residual policy")
        reflection.update(maximumFacets=physical["generalRoom"]["maximumFacets"],maximumReflectionOrder=physical["maximumReflectionOrder"],
            maximumPaths=physical["maximumPaths"])
        if spectral<=reflection.keys():
            mesh=physical["generalRoom"]
            if ("maximumSpectralDegree" not in mesh
                or any(type(reflection[k]) not in (int,float) or not isfinite(reflection[k]) for k in spectral)
                or not 1e-12<=reflection["minimumSpectralRelativePivot"]<=1e-2
                or not 0<reflection["maximumHeldOutWaveformResidual"]<=1):
                raise OwnedFault("invalid_room_decay_policy","Broadband material identification needs a ranked bounded production-compatible calibration")
            reflection.update(maximumSpectralDegree=mesh["maximumSpectralDegree"],maximumSpectralDelaySamples=mesh["maximumSpectralDelaySamples"])
    return result


def compile_room_decay(_namespace,plan,_operations):
    p=plan["room_decay_policy"]
    limits=dict(plan["source_audio_limits"])
    limits["maximumFrames"]=min(limits["maximumFrames"],p["maximumSamples"])
    limits["maximumChannels"]=min(limits["maximumChannels"],p["maximumChannels"])
    functions=resource_functions()
    source=V("source")
    calibration=I("/calibration")
    specular=G(calibration,"/specularCalibration",C(None))
    def define(name,parameters,body): functions[name]={"parameters":parameters,"body":body}
    define("room-decay.capture",["source"],L([
        ("measurement",G(source,"/native/roomImpulse")),
        ("native",G(source,"/native/nativeResource")),
        ("descriptor",G(V("native"),"/descriptor")),
        ("original",Require(Both(Q("eq",G(V("measurement"),"/schema"),C("asterion.measured-room-impulse/1")),
            Q("eq",G(V("measurement"),"/roomRevision"),G(calibration,"/roomRevision")),
            Q("eq",G(V("measurement"),"/receiverLayout"),G(calibration,"/receiverLayout")),
            Q("eq",G(V("measurement"),"/excitationRevision"),G(calibration,"/excitationRevision")),
            T(Q("eq",G(specular,"/spectralCalibrationDegree",C(None)),C(None)),C(True),
                Q("eq",G(V("measurement"),"/excitationReference",C(None)),C("isolated-direct-window-same-original"))),
            Q("in",G(V("measurement"),"/sourceWork"),G(source,"/groups",G(source,"/provenance/groups",C([])))),
            Q("eq",G(V("descriptor"),"/sha256"),G(source,"/sha256")),
            Q("eq",G(V("measurement"),"/sourceSha256"),G(source,"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(p["maximumSourceBytes"]))),C(True),"scoped-measured-room-impulse-origin")),
        ("decoded",complete_audio_request(G(V("native"),"/source"),G(source,"/native/track",C(None)),limits,p["maximumSourceBytes"])),
        ("clock",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(source,"/sha256")),
            Q("eq",G(V("decoded"),"/sampleRate"),C(plan["sample_rate"])),
            Q("eq",G(V("decoded"),"/audio/shape/1"),Len(G(calibration,"/receiverLayout")))),C(True),
            "exact-measured-room-clock-and-ordered-receiver-map"))],
        R(id=G(source,"/root"),sourceWork=G(V("measurement"),"/sourceWork"),sourceRevision=G(source,"/sha256"),
            partition=G(V("measurement"),"/partition"),roomRevision=G(V("measurement"),"/roomRevision"),
            sampleRate=G(V("decoded"),"/sampleRate"),signal=G(V("decoded"),"/audio"))))
    model=R(schema=C("asterion.room-decay-fit/1"),sampleRate=C(plan["sample_rate"]),roomRevision=G(calibration,"/roomRevision"),
        startSample=G(calibration,"/startSample"),endSample=G(calibration,"/endSample"),noiseStartSample=G(calibration,"/noiseStartSample"),
        splitHz=G(calibration,"/splitHz"),dropDb=G(calibration,"/dropDb"),specularCalibration=T(Q("eq",specular,C(None)),C(None),
            Require(Both(C("specularCalibration" in p),
                Q("eq",G(specular,"/room/roomRevision"),G(calibration,"/roomRevision")),
                Q("eq",G(specular,"/room/receiverLayout"),G(calibration,"/receiverLayout"))),
                specular,"admitted-measured-specular-calibration-on-exact-room-and-ordered-receiver-geometry")))
    fit={"op":"signal.fit-room-decay","model":model,"observations":V("captures"),"policy":C(p)}
    body=L([
        ("frontier",Require(Both(Q("gt",Len(I("/evidence")),C(0)),Q("le",Len(I("/evidence")),C(p["maximumCaptures"])),
            Q("gt",Len(G(calibration,"/receiverLayout")),C(0)),Q("le",Len(G(calibration,"/receiverLayout")),C(p["maximumChannels"])),
            Q("eq",Len(G(calibration,"/receiverLayout")),Len({"op":"unique","value":G(calibration,"/receiverLayout")}))),
            C(True),"bounded-room-decay-originals-and-unique-receiver-layout")),
        ("captures",Map(I("/evidence"),Call("room-decay.capture",V("item")))),
        ("fit",fit),
        ("sourceScope",R(roomRevision=G(calibration,"/roomRevision"),receiverLayout=G(calibration,"/receiverLayout"),
            excitationRevision=G(calibration,"/excitationRevision"),originalRoots=Map(V("captures"),G(V("item"),"/id")),
            originalSha256=Map(V("captures"),G(V("item"),"/sourceRevision")))),
        ],R(state=G(V("fit"),"/state"),measurement=V("fit"),sourceScope=V("sourceScope"),independentlyAccepted=C(False),
            lateFieldFit=T(Q("eq",G(V("fit"),"/state"),C("fitted")),
                R(schema=C("asterion.room-decay-fit-result/1"),state=C("fitted"),
                    roomRevision=G(V("fit"),"/roomRevision"),receiverLayout=G(calibration,"/receiverLayout"),sampleRate=G(V("fit"),"/sampleRate"),
                    analysisStartSample=G(V("fit"),"/analysisStartSample"),analysisEndSample=G(V("fit"),"/analysisEndSample"),
                    splitHz=G(V("fit"),"/splitHz"),decaySeconds=G(V("fit"),"/decaySeconds"),receiverBandEnergy=G(V("fit"),"/receiverBandEnergy")),C(None))))
    return Program(body,functions)
