"""Authenticated original video description and selected native windows.

No observation/preparation program materializes the complete original bytes
or complete decoded video tensor. The native source query preserves actual
presentation frames, rational clock, source hash and explicit padding.
"""
from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, require, function, map_, merge
from .production_native import integer, scoped_request, length
from .construction_native import and_, range_


def video_window_functions(plan):
    extent = plan["source_extent"]
    limits = plan["video_source_limits"]
    names = ("maximumFrames", "maximumPixels", "maximumFramePixels", "maximumMetadataBytes", "maximumEncodedFrameBytes")
    if (len(extent) != 4 or any(type(n) is not int or n <= 0 for n in extent)
            or extent[0] != 4 or any(type(limits.get(name)) is not int or limits[name] <= 0 for name in names)
            or extent[1] > limits["maximumFrames"] or extent[2]*extent[3] > limits["maximumFramePixels"]):
        raise OwnedFault("invalid_observation_profile", "Actual bounded video profile and RGBA/frame/spatial window extent required")
    handle = var("handle")
    def query(operation, **fields):
        return {"op":"native.query","request":scoped_request(handle, operation=const(operation), id=get(handle,"/object"), **fields)}
    def project(mode, track, schedule, **fields):
        return query("conditionVideo", mode=const(mode), track=track, schedule=schedule,
            maximumSourceBytes=const(plan["maximum_source_bytes"]), **{name:const(limits[name]) for name in names}, **({"platformVideoDecode":const(True)} if plan.get("animation_corpus_windows") is True else {}), **fields)
    def product(values):
        result = const(1)
        for value in values: result = integer("mul",result,value)
        return result
    info, probe = var("info"), var("probe")
    desc, ordinal = var("description"), var("ordinal")
    shape = get(desc,"/frames/shape")
    axes = [at(shape,const(i+1)) for i in range(4)]
    counts = [integer("div",integer("add",axis,const(size-1)),const(size)) for axis,size in zip(axes,extent)]
    origin_axes = [integer("mul",integer("rem",integer("div",ordinal,product(counts[i+1:])),counts[i]),const(extent[i])) for i in range(4)]
    if plan.get("animation_corpus_windows") is True:
        # The final temporal tile overlaps the preceding one rather than
        # presenting a synthetic still made of one real frame and padding.
        last = branch(compare("gt",axes[1],const(extent[1])),integer("sub",axes[1],const(extent[1])),const(0))
        origin_axes[1] = branch(compare("gt",origin_axes[1],last),last,origin_axes[1])
    overview = var("overview")
    if plan.get("animation_corpus_windows") is True:
        origin_axes[2]=branch(overview,const(0),origin_axes[2])
        origin_axes[3]=branch(overview,const(0),origin_axes[3])
    origin = array(*origin_axes)
    tile = var("tile")
    native = var("tileNative")
    valid = get(native,"/conditioning/validExtent")
    expected = []
    for axis, capacity in enumerate(extent):
        remaining = integer("sub", axes[axis], at(var("origin"), const(axis)))
        expected.append(branch(compare("lt", remaining, const(capacity)), remaining, const(capacity)))
    # Avoid copying source-sized schedule, GIF frame controls and declaration
    # arrays into every observation. They remain independently reachable by
    # the exact original/resource and full metadata digest.
    evidence = var("evidence")
    source_fields = ("container","codec","track","rate","scale","timestampScaleNanoseconds",
        "defaultDurationNanoseconds","declaredEnd","sourceCanvas","sourceOrientation","orientationApplied",
        "sourceOrientationsApplied","defaultImageExcludedFromTimeline","sampleExtent","presentation",
        "presentationTransforms","plays","loopRepeatCount","sourceVersion","backgroundIndex","pixelAspectByte",
        "zeroDelayMeaning","backgroundPolicy","pixelSpace","colorProfiles")
    scoped_metadata = record(**{name:get(evidence,"/"+name,None) for name in (
        "width","height","frameCount","pixelRepresentation","conversion","originalResourcePreserved",
        "canonicalRepresentationReplaced","sourceShape","frameClockDigest","implementation")},
        source=record(**{name:get(evidence,"/source/"+name,None) for name in source_fields}),
        sourceMetadataDigest=var("metadataDigest"))
    if plan.get("animation_corpus_windows") is True:
        # Match the native aspect-preserving placement; the remaining
        # lower/right cells are padding and can never become training truth.
        h=axes[2];w=axes[3];oh=const(extent[2]);ow=const(extent[3])
        wider=compare("ge",integer("mul",w,oh),integer("mul",h,ow))
        fit_h=branch(wider,integer("div",integer("mul",h,ow),w),oh)
        fit_w=branch(wider,ow,integer("div",integer("mul",w,oh),h))
        expected[2]=branch(overview,branch(compare("gt",fit_h,const(0)),fit_h,const(1)),expected[2])
        expected[3]=branch(overview,branch(compare("gt",fit_w,const(0)),fit_w,const(1)),expected[3])
    clip_count = at(valid,const(1))
    clip_index = integer("add",at(var("origin"),const(1)),var("clock_index"))
    return {
        "video.evidence-metadata":function(["evidence","metadataDigest"], scoped_metadata),
        "video.describe":function(["handle","track","schedule"],bind([
            ("info",get(query("resourceInfo"),"/info")),("probe",project("describe",var("track"),var("schedule"))),
        ],require(and_(compare("eq",get(probe,"/sourceSha256"),get(info,"/sha256")),
            compare("eq",get(probe,"/frames/shape"),get(probe,"/native/sourceShape")),
            compare("eq",length(get(probe,"/frames/shape")),const(5)),
            compare("eq",length(get(probe,"/positions")),at(get(probe,"/frames/shape"),const(2))),
            compare("eq",length(get(probe,"/durations")),at(get(probe,"/frames/shape"),const(2))),
            compare("eq",length(get(probe,"/native/declaredDurations")),at(get(probe,"/frames/shape"),const(2)))),
            record(metadata=info,sourceSha256=get(probe,"/sourceSha256"),native=get(probe,"/native"),
                frames=get(probe,"/frames"),positions=get(probe,"/positions"),durations=get(probe,"/durations"),
                metadataDigest={"op":"digest","domain":"asterion-original-video-source-metadata","value":get(probe,"/native/source")}),
            "authenticated-original-video-clock"))),
        "video.window":function(["handle","description","ordinal","wholeCanvas"] if plan.get("animation_corpus_windows") is True else ["handle","description","ordinal"],bind([
            ("ordinal",require(and_(compare("ge",ordinal,const(0)),compare("lt",ordinal,product(counts))),
                ordinal,"actual-video-window-ordinal")),
            ("overview",var("wholeCanvas") if plan.get("animation_corpus_windows") is True else const(False)),
            ("origin",origin),
            ("sourcePositions",get(desc,"/positions")),("sourceDurations",get(desc,"/durations")),
            ("sourceDeclared",get(desc,"/native/declaredDurations")),
            ("tile",project("window",get(desc,"/native/source/track",None),
                get(desc,"/native/source/schedule",None),origin=var("origin"),conditioningExtent=const(list(extent)),clockWindowOnly=const(True),
                **({"spatialProjection":branch(var("overview"),const("whole-canvas"),const("native-detail"))} if plan.get("animation_corpus_windows") is True else {}),
                observedWindowSource=record(sourceSha256=get(desc,"/sourceSha256"),
                    frameCount=at(shape,const(2)),frameClockDigest=get(desc,"/native/frameClockDigest")))),
            ("tileNative",get(tile,"/native")),
        ],require(and_(compare("eq",get(tile,"/sourceSha256"),get(desc,"/sourceSha256")),
            compare("eq",get(native,"/sourceShape"),shape),
            compare("eq",get(native,"/frameClockDigest"),get(desc,"/native/frameClockDigest")),
            compare("eq",get(native,"/source"),get(desc,"/native/source")),
            compare("eq",get(native,"/conditioning/origin"),var("origin")),
            compare("eq",valid,array(*expected)),
            compare("eq",get(native,"/clockWindow/firstFrame"),at(var("origin"),const(1))),
            compare("eq",get(native,"/clockWindow/frameCount"),clip_count),
            compare("eq",get(native,"/clockWindow/clockDigest"),get(desc,"/native/frameClockDigest")),
            compare("eq",get(native,"/clockWindow/digestCoversFullSource"),const(True)),
            compare("eq",get(tile,"/positions"),map_(range_(clip_count),"clock_index",at(var("sourcePositions"),clip_index))),
            compare("eq",get(tile,"/durations"),map_(range_(clip_count),"clock_index",at(var("sourceDurations"),clip_index))),
            compare("eq",get(native,"/declaredDurations"),map_(range_(clip_count),"clock_index",at(var("sourceDeclared"),clip_index))),
            compare("eq",get(tile,"/frames/shape"),const([1,*extent]))),
            record(tensor=get(tile,"/frames"),selection=record(start=var("origin"),
                validExtent=get(native,"/conditioning/validExtent"),viewExtent=const(list(extent)),sourceShape=shape,
                paddingIsObserved=const(False),coordinateSystem=branch(var("overview"),const("original-full-canvas-fit"),const("original-presented-frame-rgba-index"))),
                sourceSha256=get(tile,"/sourceSha256"),
                clock=record(positions=get(tile,"/positions"),durations=get(tile,"/durations"),
                    declaredDurations=get(native,"/declaredDurations"),firstFrame=at(var("origin"),const(1)),
                    sourceFrameCount=at(shape,const(2)),frameClockDigest=get(native,"/frameClockDigest"),
                    digestCoversFullSource=const(True),paddingIsObserved=const(False)),
                native=merge(call("video.evidence-metadata",native,get(desc,"/metadataDigest")),
                    record(conditioning=get(native,"/conditioning"),clockWindow=get(native,"/clockWindow"),
                        packetRasterObservation=get(native,"/packetRasterObservation",None)))),
            "authenticated-original-video-window"))),
    }
