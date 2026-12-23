"""Short Sound production conditioned on actual authorized original audio."""
from .identification_native import filter_,keys
from .production_native import integer,length,native_invocation,scoped_request
from .audio_window_native import audio_interval_functions,complete_audio_request
from .resolver_native import const,var,record,get,at,bind,branch,call,compare,map_,require,function,merge


def both(*items):return {"op":"and","items":list(items)}


def reference_functions(namespace,plan,entries):
    source=var("handle")
    def invoke(key,**values):return get(native_invocation(namespace,entries[key],record(**values)),"/result")
    def source_roles(score):return map_(get(score,"/sources"),"source",get(var("source"),"/id"))
    role=var("requestedRole")
    available=source_roles(var("score"))
    return {**audio_interval_functions(plan["source_audio_limits"],plan["maximum_source_bytes"]),
        "sound.reference-admissible":function(["score","hasReference","requestedRole"],
            branch(var("hasReference"),branch(compare("eq",role,const(None)),
                compare("eq",length(available),const(1)),compare("in",role,available)),const(True))),
        "sound.reference-latent":function(["handle","score","requestedRole","bindings","window"],bind([
            ("admitted",require(call("sound.reference-admissible",var("score"),const(True),role),const(True),
                "select-the-exact-sound-source-role-to-condition")),
            ("role",branch(compare("eq",role,const(None)),at(available,const(0)),role)),
            ("local",require({"op":"not","value":compare("in",var("role"),keys(var("bindings")))},const(True),
                "reference-condition-an-owned-Sound-role-not-a-clipped-producer")),
            ("start",branch(compare("eq",var("window"),const(None)),const(0),get(var("window"),"/startSample"))),
            ("audio",branch(compare("eq",var("window"),const(None)),
                complete_audio_request(source,get(source,"/track",None),plan["source_audio_limits"],plan["maximum_source_bytes"]),
                call("audio.resource.exact_interval",source,get(source,"/track",None),const(0),const(0),
                    var("start"),get(var("window"),"/endSample")))),
            ("end",branch(compare("eq",var("window"),const(None)),get(var("audio"),"/native/sourceShape/2"),get(var("window"),"/endSample"))),
            ("padded",invoke("reference_window",signal=get(var("audio"),"/audio"),sampleRate=get(var("audio"),"/sampleRate"),
                window=const(None))),
            ("resampled",branch(compare("eq",get(var("audio"),"/sampleRate"),const(plan["sample_rate"])),get(var("padded"),"/signal"),
                get(invoke("resample",signal=get(var("padded"),"/signal"),sourceRate=get(var("audio"),"/sampleRate"),
                    sampleRate=const(plan["sample_rate"])),"/signal"))),
            ("native",invoke("reference_pad",signal=var("resampled"),sampleRate=const(plan["sample_rate"]),window=const(None))),
            ("latent",get(invoke("source_codec",media=get(var("native"),"/signal")),"/outputs/latent")),
        ],record(owner=source,sourceRole=var("role"),sourceSha256=get(var("audio"),"/sourceSha256"),originalRate=get(var("audio"),"/sampleRate"),
            originalSelection=merge(get(var("padded"),"/measurement"),record(startSample=var("start"),endSample=var("end"),
                originalPacketClockDigest=get(var("audio"),"/native/packetClockDigest"))),codecSelection=get(var("native"),"/measurement"),sourceLatent=var("latent")))),
    }


def selected_references(inputs):
    """Caller handles stay exact; scope is selected before using any original."""
    sources=get(inputs,"/nativeInputs/source",[])
    return require(compare("le",length(sources),const(1)),sources,"one-explicit-original-Sound-reference-per-conditioned-role")
