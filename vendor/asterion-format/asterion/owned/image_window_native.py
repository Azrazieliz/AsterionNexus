"""Authenticated, unresampled original image windows for native observation and acquisition.

The dimension probe is itself authenticated against the complete original byte
digest. Each subsequently selected window uses the same pinned resource and
checks the observed extent and digest. Only bounded native windows, not the
original compressed byte vector or decoded canvas, enter the portable program.
"""
from .contracts import OwnedFault
from .resolver_native import const, var, record, array, get, at, bind, call, compare, branch, require, function
from .production_native import integer, scoped_request, bounded_image_codec
from .construction_native import and_, or_


def image_window_functions(plan):
    channels, height, width = plan["source_extent"]
    maximum = plan["maximum_source_pixels"]
    if (channels not in (3, 4) or any(type(n) is not int or n <= 0 for n in (height, width, maximum))
            or maximum < height * width):
        raise OwnedFault("invalid_observation_profile", "Actual bounded image source and window extent required")
    handle = var("handle")
    def query(operation, **fields):
        return {"op": "native.query", "request": scoped_request(handle, operation=const(operation),
            id=get(handle, "/object"), **fields)}
    def project(info, origin, extent):
        return query("conditionImage", codec=bounded_image_codec(get(info, "/mime")),
            mode=const("native-source-window"), origin=origin, conditioningExtent=const(extent),
            conditioningChannels=const(channels), maximumPixels=const(maximum),
            maximumSourceBytes=const(plan["maximum_source_bytes"]), window=const(None),fullSamplePrecision=const(True))
    info = var("info")
    mime = get(info, "/mime")
    header_codec = bounded_image_codec(mime)
    header_supported = or_(*(compare("eq", mime, const(name))
                             for name in ("image/png", "image/jpeg", "image/tiff", "image/bmp", "image/x-ms-bmp", "image/gif", "image/webp")))
    header_probe = query("conditionImage", codec=header_codec, mode=const("native-source-extent"),
        conditioningExtent=const([1, 1]), conditioningChannels=const(channels), maximumPixels=const(maximum),
        maximumSourceBytes=const(plan["maximum_source_bytes"]), window=const(None))
    probe = var("probe")
    native = get(probe, "/native")
    description = var("description")
    shape = get(description, "/pixels/shape")
    source_h, source_w = at(shape, const(2)), at(shape, const(3))
    def ceildiv(n, d):
        return integer("div", integer("add", n, const(d-1)), const(d))
    columns, rows = ceildiv(source_w, width), ceildiv(source_h, height)
    ordinal = var("ordinal")
    x = integer("mul", integer("rem", ordinal, columns), const(width))
    y = integer("mul", integer("div", ordinal, columns), const(height))
    tile = var("tile")
    valid = get(tile, "/native/conditioning/validExtent")
    # Derive edge validity independently from the authenticated source extent.
    # A returned conditioning window cannot enlarge the observed region.
    def clipped(size, start, capacity):
        remaining = integer("sub", size, start)
        return branch(compare("lt", remaining, const(capacity)), remaining, const(capacity))
    expected_valid = array(clipped(source_w, x, width), clipped(source_h, y, height))
    pair=var("pair")
    target_canvas=get(pair,"/targetCanvas")
    target_w,target_h=at(target_canvas,const(0)),at(target_canvas,const(1))
    role=get(pair,"/role")
    target=compare("eq",role,const("target-original"))
    source_digest=get(description,"/sourceSha256")
    target_columns,target_rows=ceildiv(target_w,width),ceildiv(target_h,height)
    target_x=integer("mul",integer("rem",ordinal,target_columns),const(width))
    target_y=integer("mul",integer("div",ordinal,target_columns),const(height))
    paired_origin=array(target_x,target_y)
    paired_valid=array(const(channels),clipped(target_h,target_y,height),clipped(target_w,target_x,width))
    pair_admission=require(and_(compare("eq",get(pair,"/schema"),const("asterion.original-image-reconstruction-pair/1")),
        compare("eq",get(pair,"/sourceSha256"),source_digest),compare("ne",get(pair,"/counterpartSha256"),source_digest),
        compare("eq",{"op":"length","value":get(pair,"/counterpartSha256")},const(64)),
        compare("eq",{"op":"length","value":target_canvas},const(2)),
        compare("gt",target_w,const(0)),compare("gt",target_h,const(0)),
        compare("le",target_w,const(maximum)),compare("le",target_h,const(maximum)),
        compare("le",integer("mul",target_w,target_h),const(maximum)),
        branch(target,and_(compare("eq",source_w,target_w),compare("eq",source_h,target_h)),
            and_(compare("eq",role,const("conditioning-original")),compare("lt",source_w,target_w),compare("lt",source_h,target_h),
                compare("eq",integer("mul",source_w,target_h),integer("mul",source_h,target_w))))),
        integer("mul",target_columns,target_rows),"authenticated-compatible-grid-for-original-reconstruction-pair")
    pair_codec=bounded_image_codec(get(description,"/metadata/mime"))
    scaled=query("conditionImage",codec=pair_codec,
        mode=const("scaled-source-tile"),origin=var("paired_origin"),outputCanvas=target_canvas,
        conditioningExtent=const([width,height]),conditioningChannels=const(channels),maximumPixels=const(maximum),
        maximumSourceBytes=const(plan["maximum_source_bytes"]),window=const(None),
        fullSamplePrecision=compare("eq",pair_codec,const("png")))
    low=bind([("paired_origin",paired_origin),("projected",scaled)],require(and_(
        compare("eq",get(var("projected"),"/sourceSha256"),source_digest),
        compare("eq",get(var("projected"),"/native/width"),source_w),
        compare("eq",get(var("projected"),"/native/height"),source_h),
        compare("eq",get(var("projected"),"/native/conditioning/globalOutputGrid/origin"),var("paired_origin")),
        compare("eq",get(var("projected"),"/native/conditioning/globalOutputGrid/canvas"),target_canvas),
        compare("eq",get(var("projected"),"/pixels/shape"),const([1,channels,height,width]))),
        record(tensor=merge_dtype(get(var("projected"),"/pixels")),
            selection=record(start=array(const(0),target_y,target_x),validExtent=paired_valid,
                viewExtent=const([channels,height,width]),outputShape=array(const(1),const(channels),target_h,target_w),
                originalSourceShape=shape,paddingIsObserved=const(False),coordinateSystem=const("paired-target-oriented-pixel-index")),
            sourceSha256=source_digest,native=get(var("projected"),"/native")),
        "actual-low-original-projection-on-exact-paired-target-grid"))
    # The complete oriented original is independently projected into the
    # acquired composition grid. This is not a crop masquerading as a scene.
    # The same immutable original supplies both overview and native details.
    # Fit the whole source into the learned grid without changing its aspect.
    # The existing authenticated scaled-source tile path returns a padded
    # fixed tensor; only the real fitted rectangle is evidence. Use exact
    # integer rounding and independently bind the native output canvas.
    wide=compare("ge",integer("mul",source_w,const(height)),integer("mul",source_h,const(width)))
    def at_least_one(value):
        return branch(compare("gt",value,const(0)),value,const(1))
    fitted_w=branch(wide,const(width),at_least_one(integer("div",
        integer("add",integer("mul",source_w,const(height)),integer("div",source_h,const(2))),source_h)))
    fitted_h=branch(wide,at_least_one(integer("div",
        integer("add",integer("mul",source_h,const(width)),integer("div",source_w,const(2))),source_w)),const(height))
    fitted=array(fitted_w,fitted_h)
    overview_query=query("conditionImage", codec=bounded_image_codec(get(description,"/metadata/mime")),
        mode=const("scaled-source-tile"),origin=const([0,0]),outputCanvas=var("fitted"),
        conditioningExtent=const([width,height]),conditioningChannels=const(channels),
        maximumPixels=const(maximum),maximumSourceBytes=const(plan["maximum_source_bytes"]),window=const(None),
        fullSamplePrecision=compare("eq",get(description,"/metadata/mime"),const("image/png")))
    overview=var("overview")
    overview_body=bind([("fitted",fitted),("overview",overview_query)],require(and_(
        compare("eq",get(overview,"/sourceSha256"),get(description,"/sourceSha256")),
        compare("eq",get(overview,"/native/width"),source_w),compare("eq",get(overview,"/native/height"),source_h),
        compare("eq",get(overview,"/native/conditioning/sourceWindow"),array(const(0),const(0),source_w,source_h)),
        compare("eq",get(overview,"/native/conditioning/globalOutputGrid/canvas"),var("fitted")),
        compare("eq",get(overview,"/native/conditioning/globalOutputGrid/origin"),const([0,0])),
        compare("eq",get(overview,"/pixels/shape"),const([1,channels,height,width]))),
        record(tensor=merge_dtype(get(overview,"/pixels")),selection=record(start=const([0,0,0]),
            validExtent=array(const(channels),at(var("fitted"),const(1)),at(var("fitted"),const(0))),
            viewExtent=const([channels,height,width]),sourceShape=shape,outputCanvas=var("fitted"),
            paddingIsObserved=const(False),coordinateSystem=const("whole-original-aspect-preserving-projection")),
            sourceSha256=get(overview,"/sourceSha256"),native=get(overview,"/native")),
        "actual-original-full-frame-overview"))
    return {
        "image.overview":function(["handle","description"],overview_body),
        "image.describe": function(["handle"], bind([
            ("info", get(query("resourceInfo"), "/info")),
            # Authenticate oriented dimensions separately from raster
            # entropy when the selected original codec admits that mode.
            # Actual selected pixels are still validated by image.window.
            ("probe", branch(header_supported, header_probe, project(info, const([0, 0]), [1, 1]))),
        ], require(and_(compare("eq", get(probe, "/sourceSha256"), get(info, "/sha256")),
            compare("gt", get(native, "/width"), const(0)), compare("gt", get(native, "/height"), const(0))),
            record(metadata=info, sourceSha256=get(probe, "/sourceSha256"), native=native,
                pixels=record(shape=array(const(1), const(channels), get(native, "/height"), get(native, "/width")),
                    dtype=const("f32"))), "authenticated-original-image-extent"))),
        "image.reconstructionCount":function(["description","pair"],pair_admission),
        "image.reconstructionWindow":function(["handle","description","ordinal","pair"],require(and_(
            compare("ge",ordinal,const(0)),compare("lt",ordinal,call("image.reconstructionCount",description,pair))),
            branch(target,call("image.window",handle,description,ordinal),low),"actual-reconstruction-window-on-paired-target-grid")),
        "image.window": function(["handle", "description", "ordinal"], bind([
            ("ordinal", require(and_(compare("ge", ordinal, const(0)),
                compare("lt", ordinal, integer("mul", columns, rows))), ordinal, "actual-image-window-ordinal")),
            ("origin", array(x, y)),
            ("tile", project(get(description, "/metadata"), var("origin"), [width, height])),
        ], require(and_(compare("eq", get(tile, "/sourceSha256"), get(description, "/sourceSha256")),
            compare("eq", get(tile, "/native/width"), source_w), compare("eq", get(tile, "/native/height"), source_h),
            compare("eq", get(tile, "/native/conditioning/origin"), var("origin")),
            compare("eq", valid, expected_valid),
            compare("eq", get(tile, "/pixels/shape"), const([1, channels, height, width]))),
            record(tensor=merge_dtype(get(tile, "/pixels")), selection=record(
                start=array(const(0), y, x), validExtent=array(const(channels), at(valid, const(1)), at(valid, const(0))),
                viewExtent=const([channels, height, width]), sourceShape=shape, paddingIsObserved=const(False),
                coordinateSystem=const("original-source-index")),
                sourceSha256=get(tile, "/sourceSha256"), native=get(tile, "/native")),
            "authenticated-original-image-window")))
    }


def merge_dtype(tensor):
    # The native image query returns signed-unit f32 samples in NCHW order.
    return record(shape=get(tensor, "/shape"), values=get(tensor, "/values"), dtype=const("f32"))
