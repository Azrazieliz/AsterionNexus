"""Native acquisition of actual bounded PCM windows over the original resource.

The complete original and decoded audio clock are authenticated without retaining
the full compressed bytes or full PCM tensor. Windows preserve the source clock,
channel order and actual samples; unobserved padding is explicitly excluded.
"""
from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, require, function
from .production_native import integer, scoped_request
from .construction_native import and_


def observed_audio_source(description):
    """The producer's exact original, selected track and complete packet clock."""
    return record(sourceSha256=get(description,"/sourceSha256"),track=get(description,"/native/track"),
        channels=get(description,"/audio/shape/1"),frameCount=get(description,"/audio/shape/2"),
        sampleRate=get(description,"/sampleRate"),packetCount=get(description,"/native/packetCount"),
        packetClockDigest=get(description,"/native/packetClockDigest"))


def audio_window_functions(plan):
    channels, frames = plan["source_extent"]
    limits = plan["audio_source_limits"]
    if (any(type(n) is not int or n <= 0 for n in (channels, frames))
            or any(type(limits.get(key)) is not int or limits[key] <= 0 for key in ("maximumFrames","maximumChannels","maximumPacketFrames"))
            or channels > limits["maximumChannels"] or frames > limits["maximumFrames"]):
        raise OwnedFault("invalid_observation_profile", "Actual bounded audio profile and source-window extent required")
    handle = var("handle")
    def query(operation, **fields):
        return {"op":"native.query","request":scoped_request(handle, operation=const(operation), id=get(handle,"/object"), **fields)}
    def project(mode, track, **fields):
        return query("conditionAudio",mode=const(mode),track=track,maximumSourceBytes=const(plan["maximum_source_bytes"]),
            **{name:const(value) for name,value in limits.items()},**fields)
    info, probe = var("info"), var("probe")
    desc, ordinal = var("description"), var("ordinal")
    shape = get(desc,"/audio/shape")
    def ceildiv(n,d):
        return integer("div",integer("add",n,const(d-1)),const(d))
    channel_windows = ceildiv(at(shape,const(1)),channels)
    frame_windows = ceildiv(at(shape,const(2)),frames)
    origin = array(integer("mul",integer("div",ordinal,frame_windows),const(channels)),
                   integer("mul",integer("rem",ordinal,frame_windows),const(frames)))
    tile = var("tile")
    native = get(tile,"/native")
    valid = get(native,"/conditioning/validExtent")
    expected = []
    for axis, capacity in enumerate((channels, frames)):
        remaining = integer("sub", at(shape, const(axis+1)), at(var("origin"), const(axis)))
        expected.append(branch(compare("lt", remaining, const(capacity)), remaining, const(capacity)))
    return {
        "audio.describe":function(["handle","track"],bind([
            ("info",get(query("resourceInfo"),"/info")),("probe",project("describe",var("track"))),
        ],require(and_(compare("eq",get(probe,"/sourceSha256"),get(info,"/sha256")),
            compare("gt",get(probe,"/sampleRate"),const(0)),
            compare("gt",at(get(probe,"/audio/shape"),const(1)),const(0)),
            compare("gt",at(get(probe,"/audio/shape"),const(2)),const(0))),
            record(metadata=info,sourceSha256=get(probe,"/sourceSha256"),native=get(probe,"/native"),
                audio=get(probe,"/audio"),sampleRate=get(probe,"/sampleRate")),"authenticated-original-audio-clock"))),
        "audio.window":function(["handle","description","ordinal"],bind([
            ("ordinal",require(and_(compare("ge",ordinal,const(0)),compare("lt",ordinal,integer("mul",channel_windows,frame_windows))),
                ordinal,"actual-audio-window-ordinal")),
            ("origin",origin),("tile",project("window",get(desc,"/native/track"),origin=var("origin"),
                conditioningExtent=const([channels,frames]),observedWindowSource=observed_audio_source(desc))),
        ],require(and_(compare("eq",get(tile,"/sourceSha256"),get(desc,"/sourceSha256")),
            compare("eq",get(tile,"/sampleRate"),get(desc,"/sampleRate")),
            compare("eq",get(native,"/sourceShape"),shape),
            compare("eq",get(native,"/packetClockDigest"),get(desc,"/native/packetClockDigest")),
            compare("eq",get(native,"/packetCount"),get(desc,"/native/packetCount")),
            compare("eq",get(native,"/track"),get(desc,"/native/track")),
            compare("eq",get(native,"/conditioning/origin"),var("origin")),
            compare("eq",valid,array(*expected)),
            compare("eq",get(tile,"/audio/shape"),const([1,channels,frames]))),
            record(tensor=record(shape=get(tile,"/audio/shape"),values=get(tile,"/audio/values"),dtype=const("f32")),
                selection=record(start=var("origin"),validExtent=valid,viewExtent=const([channels,frames]),sourceShape=shape,
                    paddingIsObserved=const(False),coordinateSystem=const("original-decoded-sample-index")),
                sourceSha256=get(tile,"/sourceSha256"),native=native),"authenticated-original-audio-window"))),
    }


def complete_audio_request(handle, track, limits, maximum_source_bytes, *, standard_wave_impulse=False):
    """Bounded complete PCM for operations that actually consume all samples.

    The native query authenticates the source revision and clock by range,
    without ever materializing a compressed-octet projection.
    """
    required = ("maximumFrames", "maximumChannels", "maximumPacketFrames")
    if (type(maximum_source_bytes) is not int or maximum_source_bytes <= 0
            or any(type(limits.get(k)) is not int or limits[k] <= 0 for k in required)):
        raise OwnedFault("invalid_observation_profile", "Actual complete PCM source limits required")
    admitted = {k: const(limits[k]) for k in (*required, "maximumPacketBytes", "maximumMetadataBytes") if k in limits}
    return {"op":"native.query", "request":scoped_request(handle, operation=const("conditionAudio"),
        id=get(handle,"/object"), mode=const("complete-standard-wave-impulse" if standard_wave_impulse else "complete"), track=track,
        maximumSourceBytes=const(maximum_source_bytes), **admitted)}


def audio_interval_functions(limits, maximum_source_bytes):
    """Actual source-described rectangular PCM reads shared by specialists.

    The interval is never padded: the source clock and exact requested sample
    and channel extent must agree with the returned projection. Describe and
    read bind the same immutable lease, original digest and packet clock.
    """
    required = ("maximumFrames", "maximumChannels", "maximumPacketFrames")
    if (type(maximum_source_bytes) is not int or maximum_source_bytes <= 0
            or any(type(limits.get(k)) is not int or limits[k] <= 0 for k in required)):
        raise OwnedFault("invalid_observation_profile", "Actual specialist audio source limits required")
    limits = {k: limits[k] for k in (*required, "maximumPacketBytes", "maximumMetadataBytes") if k in limits}
    handle, description = var("handle"), var("description")
    shape = get(description, "/audio/shape")
    def query(operation, **fields):
        return {"op":"native.query", "request":scoped_request(handle, operation=const(operation),
            id=get(handle,"/object"), **fields)}
    def project(mode, track, **fields):
        return query("conditionAudio",mode=const(mode),track=track,maximumSourceBytes=const(maximum_source_bytes),
            **{name:const(value) for name,value in limits.items()}, **fields)
    info, desc, tile = var("info"), var("desc"), var("tile")
    channel, channels, start, end = (var(k) for k in ("channel","channels","start","end"))
    extent = array(channels,integer("sub",end,start))
    origin = array(channel,start)
    # Exact intervals do not need a preliminary full decode. The same
    # authorized native query verifies the entire resource and clock while
    # retaining only the requested sample span; zero channels requests all
    # actual channels from origin zero.
    observed_channels=branch(compare("eq",channels,const(0)),get(tile,"/native/sourceShape/1"),channels)
    observed_extent=array(observed_channels,integer("sub",end,start))
    return {
        "audio.resource.exact_interval":function(["handle","track","channel","channels","start","end"],bind([
            ("bounds",require(and_(compare("ge",channel,const(0)),compare("ge",channels,const(0)),
                branch(compare("eq",channels,const(0)),compare("eq",channel,const(0)),const(True)),
                compare("ge",start,const(0)),compare("gt",end,start)),
                const(True),"bounded-one-pass-original-audio-interval")),
            ("tile",project("exact-window",var("track"),origin=origin,conditioningExtent=extent)),
        ],require(and_(compare("gt",get(tile,"/sampleRate"),const(0)),
            compare("eq",get(tile,"/native/conditioning/origin"),origin),
            compare("eq",get(tile,"/native/conditioning/validExtent"),observed_extent),
            compare("eq",get(tile,"/audio/shape"),array(const(1),observed_channels,integer("sub",end,start)))),
            tile,"actual-unpadded-one-pass-source-interval"))),
        "audio.resource.describe":function(["handle","track"],bind([
            ("info",get(query("resourceInfo"),"/info")),("desc",project("describe",var("track"))),
        ],require(and_(compare("eq",get(desc,"/sourceSha256"),get(info,"/sha256")),
            compare("gt",get(desc,"/sampleRate"),const(0)),compare("gt",get(desc,"/audio/shape/1"),const(0)),
            compare("gt",get(desc,"/audio/shape/2"),const(0))),
            record(metadata=info,sourceSha256=get(desc,"/sourceSha256"),native=get(desc,"/native"),
                audio=get(desc,"/audio"),sampleRate=get(desc,"/sampleRate")),"exact-specialist-original-audio-description"))),
        "audio.resource.interval":function(["handle","description","channel","channels","start","end"],bind([
            ("bounds",require(and_(compare("ge",channel,const(0)),compare("gt",channels,const(0)),
                compare("le",integer("add",channel,channels),at(shape,const(1))),
                compare("ge",start,const(0)),compare("gt",end,start),compare("le",end,at(shape,const(2)))),
                const(True),"exact-specialist-source-interval")),
            ("tile",project("window",get(description,"/native/track"),origin=origin,conditioningExtent=extent,
                observedWindowSource=observed_audio_source(description))),
        ],require(and_(compare("eq",get(tile,"/sourceSha256"),get(description,"/sourceSha256")),
            compare("eq",get(tile,"/sampleRate"),get(description,"/sampleRate")),
            compare("eq",get(tile,"/native/packetClockDigest"),get(description,"/native/packetClockDigest")),
            compare("eq",get(tile,"/native/packetCount"),get(description,"/native/packetCount")),
            compare("eq",get(tile,"/native/track"),get(description,"/native/track")),
            compare("eq",get(tile,"/native/sourceShape"),shape),
            compare("eq",get(tile,"/native/conditioning/origin"),origin),
            compare("eq",get(tile,"/native/conditioning/validExtent"),extent),
            compare("eq",get(tile,"/audio/shape"),array(const(1),channels,integer("sub",end,start)))),
            tile,"actual-unpadded-specialist-source-interval"))),
    }
