"""Phone-native high-resolution construction over durable generated tiles.

A complete owned overview establishes global composition. Every detail tile
uses the corresponding native overview latent, the same compatible Knowledge,
absolute coordinates and one globally indexed noise field. Actual overlap
disagreement is measured at export and cannot be hidden by blending. This is
an acquired multiscale construction route; it does not assert equivalence to a
monolithic inference graph or acquired high-resolution artistic competence.
"""
from __future__ import annotations
import math
from .contracts import OwnedFault
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Program
from .production_native import uuid_functions,resource_functions,native_invocation,native_result,scoped_request,bounded_image_codec
from .construction_native import native_functions


def tiling_policy(value,extent,factor):
    counts=("maximumPixels","maximumTiles","overlapPixels","cacheBlocks","compressionLevel")
    if not isinstance(value,dict) or set(value)-{"maximumSourceTilesPerStage"}!=set(counts)|{"bitDepth","maximumOverlapRms","maximumOverlapAbsolute"} or any(type(value[k]) is not int or value[k]<=0 for k in counts):
        raise OwnedFault("invalid_resource_profile","High-resolution construction needs actual complete resource and overlap bounds")
    if value["bitDepth"] not in (8,16) or value["compressionLevel"]>9 or value["overlapPixels"]>=min(extent) or any(n%factor for n in [*extent,value["overlapPixels"]]):
        raise OwnedFault("invalid_resource_profile","High-resolution tile incidence must match the actual codec scale and conventional precision")
    if any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<0 for k in ("maximumOverlapRms","maximumOverlapAbsolute")):
        raise OwnedFault("invalid_resource_profile","Actual independently calibrated overlap error must be finite and nonnegative")
    batch=value.get("maximumSourceTilesPerStage",2)
    if type(batch) is not int or not 1<=batch<=8:
        raise OwnedFault("invalid_resource_profile","Original-source tile batch must be between one and eight")
    return {**value,"maximumSourceTilesPerStage":batch}


def preferred_canvas_extent(policy,extent,factor):
    """Choose an admitted native canvas, independent of internal tile size.

    Keep the acquired aspect ratio and any larger admitted native default.
    Construction can still request 4096 or another admitted explicit size.
    """
    limits=tiling_policy(policy,extent,factor)
    height,width=extent
    longest=max(extent)
    overlap=limits["overlapPixels"]
    stride_x,stride_y=width-overlap,height-overlap

    def scaled(side):
        return (max(1,(height*side+longest//2)//longest),
                max(1,(width*side+longest//2)//longest))

    def admitted(side):
        h,w=scaled(side)
        columns=(max(1,w-overlap)+stride_x-1)//stride_x
        rows=(max(1,h-overlap)+stride_y-1)//stride_y
        return h*w<=limits["maximumPixels"] and columns*rows<=limits["maximumTiles"]

    lo,hi=1,max(longest,2048)
    while lo<hi:
        mid=(lo+hi+1)//2
        if admitted(mid):
            lo=mid
        else:
            hi=mid-1
    return scaled(lo)


def _reconstruction_canvas(preferred, admitted):
    """Compile the actual source-aspect plan, not a resampling filter.

    Sizes are exact oriented original pixels. A deliberate two-axis request
    is preserved; source aspect is inferred only for unspecified dimensions.
    The existing scaled native reader and learned detail still do the work.
    """
    pw, ph = map(C, preferred)
    sw, sh, width, height = (V(name) for name in ("sourceWidth", "sourceHeight", "requestedWidth", "requestedHeight"))
    choose_max = lambda a, b: T(Q("gt", a, b), a, b)
    scaled = lambda side, source, requested: choose_max(C(1),
        Z("div", Z("add", Z("mul", side, requested), Z("div", source, C(2))), source))
    result = lambda w, h, policy: R(width=w, height=h, policy=C(policy))
    aspect_admitted = lambda extent: admitted(G(extent, "/width"), G(extent, "/height"))
    ideal, original, fit = (V(name) for name in ("ideal", "original", "fit"))
    default = L([
        ("sourceLong", choose_max(sw, sh)),
        ("requestedLong", choose_max(V("sourceLong"), choose_max(pw, ph))),
        ("ideal", result(scaled(sw, V("sourceLong"), V("requestedLong")),
            scaled(sh, V("sourceLong"), V("requestedLong")), "oriented-source-aspect-native-preference")),
        ("original", result(sw, sh, "original-oriented-extent")),
        ("fit", T(Q("ge", Z("mul", sw, ph), Z("mul", sh, pw)),
            result(pw, scaled(sh, sw, pw), "oriented-source-aspect-bounded-fit"),
            result(scaled(sw, sh, ph), ph, "oriented-source-aspect-bounded-fit"))),
    ], T(aspect_admitted(ideal), ideal, T(Both(aspect_admitted(original),
        Q("ge", V("sourceLong"), choose_max(G(fit, "/width"), G(fit, "/height")))), original, fit)))
    return T(Q("ne", width, C(None)),
            T(Q("ne", height, C(None)), result(width, height, "explicit-two-axes"),
                result(width, scaled(sh, sw, width), "oriented-source-aspect-from-width")),
            T(Q("ne", height, C(None)),
                result(scaled(sw, sh, height), height, "oriented-source-aspect-from-height"), default))


def _request(value,replacement):
    if isinstance(value,list):return [_request(child,replacement) for child in value]
    if not isinstance(value,dict) or value.get("op")=="const":return value
    if value.get("op")=="input":return G(replacement,value["path"]) if value.get("path") else replacement
    return {key:_request(child,replacement) for key,child in value.items()}


def tiled_program(profile,namespace,plan,operations,*,embedded=False):
    p=tiling_policy(plan["high_resolution"],plan["extent"],plan["codec_factor"])
    entries={key:operations[name] for key,name in plan["entries"].items()}
    if not {"context","construction_labels","construction_fields","flow","flow_source","codec","tile_retain","edit_tile_retain","tiles_export","hires_source_decode","source_codec","edit_localization"}<=entries.keys():
        raise OwnedFault("incomplete_plan","Native multiscale construction needs its actual owned field, codec and streamed artifact path")
    from .visual_knowledge_native import visual_knowledge_functions
    functions={**uuid_functions(),**resource_functions(),**native_functions(namespace,plan,entries),**visual_knowledge_functions()}
    define=lambda name,args,body:functions.update({"hires."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("hires."+name,*args)
    invoke=lambda name,inputs:G(native_invocation(namespace,entries[name],inputs),"/result")
    height,width=plan["extent"];factor=plan["codec_factor"];overlap=p["overlapPixels"];sx,sy=width-overlap,height-overlap
    latent=plan["latent_shape"];channels,lh,lw=latent[1:];context=V("taskContext");captured=V("selectedRequest") if embedded else I("/request")
    # A compatible clipped or imported source is read through the existing
    # immutable resource grant. PNG/JPEG/WebP/GIF still conditioning transfers only the bounded
    # tensor and original digest, not a JSON tree of the compressed original.
    source_handle=V("handle")
    def resource(operation,**fields):
        return {"op":"native.query","request":scoped_request(source_handle,operation=C(operation),id=G(source_handle,"/object"),**fields)}
    def condition(codec,window):
        return resource("conditionImage",codec=codec,maximumSourceBytes=C(plan["maximum_source_bytes"]),
            maximumPixels=C(p["maximumPixels"]),conditioningExtent=C([width,height]),
            conditioningChannels=C(plan["source_conditioning_channels"]),window=window,
            fullSamplePrecision=Q("eq",codec,C("png")))
    def exact_tile(codec,origin,extent=None):
        return resource("conditionImage",codec=codec,mode=C("exact-source-tile"),
            maximumSourceBytes=C(plan["maximum_source_bytes"]),maximumPixels=C(p["maximumPixels"]),
            conditioningExtent=C([width,height]) if extent is None else extent,conditioningChannels=C(plan["source_conditioning_channels"]),
            window=C(None),origin=origin,fullSamplePrecision=C(True))
    # Never silently fall through to complete original decoding. The admitted
    # native source codecs have actual bounded resource implementations.
    codec_for=bounded_image_codec
    def scaled_tile(codec,origin,canvas,extent=None):
        return resource("conditionImage",codec=codec,mode=C("scaled-source-tile"),maximumSourceBytes=C(plan["maximum_source_bytes"]),
            maximumPixels=C(p["maximumPixels"]),conditioningExtent=C([width,height]) if extent is None else extent,conditioningChannels=C(plan["source_conditioning_channels"]),
            window=C(None),origin=origin,outputCanvas=canvas,
            fullSamplePrecision=Q("eq",codec,C("png")))

    incoming=V("captured")
    defaults={name:T(Q("eq",G(incoming,"/"+name,C(None)),C(None)),C(value),G(incoming,"/"+name)) for name,value in plan["request_defaults"].items()}
    define("request",["captured"],Merge(incoming,R(**defaults)));request=V("request")
    state=V("state");prior=V("selectedContinuation") if embedded else G(context,"/continuation",C(None));first=Q("eq",prior,C(None))
    scope={"op":"digest","domain":"owned-authenticated-native-high-resolution/v1","value":R(entry=G(context,"/entry"),operation=C(plan["operation"]),request=request,
        context=G(context,"/context"),pins=G(context,"/pins"),dependencies=G(context,"/dependencyFingerprints"),policy=C(p),numericPolicy=G(context,"/numericPolicy"),
        studySide=V("studySide") if embedded else C(None))}
    maximum=lambda a,b:T(Q("gt",a,b),a,b)
    minimum=lambda a,b:T(Q("lt",a,b),a,b)
    ceildiv=lambda n,d:Z("div",Z("add",n,Z("sub",d,C(1))),d)
    # Explicit native selections are half-open rectangles and weighted row runs
    # in the oriented source frame. Protected rectangles/runs always win.
    rect=V("rect")
    define("validRect",["rect","canvasWidth","canvasHeight"],Both(Q("eq",Len(rect),C(4)),
        Q("ge",At(rect,C(0)),C(0)),Q("ge",At(rect,C(1)),C(0)),
        Q("gt",At(rect,C(2)),C(0)),Q("gt",At(rect,C(3)),C(0)),
        Q("le",Z("add",At(rect,C(0)),At(rect,C(2))),V("canvasWidth")),
        Q("le",Z("add",At(rect,C(1)),At(rect,C(3))),V("canvasHeight"))))
    run=V("run")
    define("validRun",["run","canvasWidth","canvasHeight"],Both(Either(Q("eq",Len(run),C(3)),Q("eq",Len(run),C(4))),
        Q("ge",At(run,C(0)),C(0)),Q("lt",At(run,C(0)),V("canvasHeight")),
        Q("ge",At(run,C(1)),C(0)),Q("gt",At(run,C(2)),C(0)),
        Q("le",Z("add",At(run,C(1)),At(run,C(2))),V("canvasWidth")),
        T(Q("eq",Len(run),C(4)),Both(Q("gt",At(run,C(3)),C(0)),Q("le",At(run,C(3)),C(65535))),C(True))))
    region=V("item")
    valid_runs=lambda runs:Q("eq",Len(Filter(runs,call("validRun",region,V("width"),V("height")))),Len(runs))
    valid_regions=lambda regions:Q("eq",Len(Filter(regions,call("validRect",region,V("width"),V("height")))),Len(regions))
    selection_summary=lambda e:T(Q("eq",e,C(None)),C(None),R(schema=G(e,"/schema"),localization=G(e,"/localization"),feature=G(e,"/feature"),
        selectionDigest={"op":"digest","domain":"owned-native-image-selection/v1","value":e},regionCount=Len(G(e,"/regions")),maskRunCount=Len(G(e,"/maskRuns")),
        protectedRegionCount=Len(G(e,"/protected")),protectedRunCount=Len(G(e,"/protectedRuns")),featherPixels=G(e,"/featherPixels")))
    preferred_height,preferred_width=preferred_canvas_extent(p,plan["extent"],factor)
    def resolved_axis(axis,preferred):
        explicit=G(V("request"),"/"+axis,C(None))
        return T(Q("ne",explicit,C(None)),explicit,
            T(Both(Q("ne",V("edit"),C(None)),Q("ne",V("source"),C(None))),
                G(V("source"),"/native/"+axis),C(preferred)))
    def early_axis(axis,preferred):
        explicit=G(V("request"),"/"+axis,C(None))
        return T(Q("ne",explicit,C(None)),explicit,
            T(Q("eq",V("edit"),C(None)),C(preferred),C(None)))
    def single_axis_admitted(value):
        return T(Q("eq",value,C(None)),C(True),
            Both(Q("gt",value,C(0)),Q("le",value,C(p["maximumPixels"]))))
    def grid_width(value):
        return ceildiv(maximum(C(1),Z("sub",value,C(overlap))),C(sx))
    def grid_height(value):
        return ceildiv(maximum(C(1),Z("sub",value,C(overlap))),C(sy))
    def admitted_extent(w,h):
        return Both(Q("gt",w,C(0)),Q("gt",h,C(0)),Q("le",Z("mul",w,h),C(p["maximumPixels"])))
    def admitted_canvas(w,h):
        return Both(admitted_extent(w,h),Q("le",Z("mul",grid_width(w),grid_height(h)),C(p["maximumTiles"])))
    define("reconstructionCanvas",["sourceWidth","sourceHeight","requestedWidth","requestedHeight"],
        _reconstruction_canvas((preferred_width,preferred_height),admitted_canvas))
    initialize=L([("request",V("request")),
        ("protectionAdmission",Require(Q("eq",G(V("request"),"/nativeProtection",C(None)),C(None)),C(True),
            "high-resolution-protection-must-use-nativeEdit-protected-rectangles")),
        ("edit",G(V("request"),"/nativeEdit",C(None))),
        ("earlyWidth",early_axis("width",preferred_width)),("earlyHeight",early_axis("height",preferred_height)),
        ("explicitExtentAdmission",Require(Both(
            single_axis_admitted(V("earlyWidth")),single_axis_admitted(V("earlyHeight")),
            T(Both(Q("ne",V("earlyWidth"),C(None)),Q("ne",V("earlyHeight"),C(None))),
                Both(admitted_extent(V("earlyWidth"),V("earlyHeight")),
                    Q("le",Z("mul",grid_width(V("earlyWidth")),grid_height(V("earlyHeight"))),C(p["maximumTiles"]))),C(True))),
            C(True),"known-high-resolution-extent-must-fit-grant-before-original-decode")),
        ("sources",G(V("request"),"/nativeInputs/source",C([]))),
        ("source",T(Q("eq",Len(V("sources")),C(0)),C(None),L([
            ("handle",At(Require(Q("eq",Len(V("sources")),C(1)),V("sources"),"one-exact-native-reference-per-high-resolution-construction"),C(0))),
            ("info",G(resource("resourceInfo"),"/info")),
            ("sourceSize",Require(Q("le",G(V("info"),"/size"),C(plan["maximum_source_bytes"])),G(V("info"),"/size"),"exact-high-resolution-original-source-grant")),
            ("decoded",condition(codec_for(G(V("info"),"/mime")),C(None)))],
            R(handle=V("handle"),sha256=G(V("decoded"),"/sourceSha256"),native=G(V("decoded"),"/native"),pixels=G(V("decoded"),"/pixels"))))),
        ("referenceMode",G(V("request"),"/nativeReferenceMode",C("reconstruction"))),
        ("referenceAdmission",Require(Either(Q("eq",V("referenceMode"),C("reconstruction")),Q("eq",V("referenceMode"),C("creative-reference"))),C(True),"actual-native-reference-mode")),
        ("sourceCanvas",T(Both(Q("ne",V("source"),C(None)),Q("eq",V("edit"),C(None)),Q("eq",V("referenceMode"),C("reconstruction"))),
            call("reconstructionCanvas",G(V("source"),"/native/width"),G(V("source"),"/native/height"),
                G(V("request"),"/width",C(None)),G(V("request"),"/height",C(None))),C(None))),
        ("width",T(Q("eq",V("sourceCanvas"),C(None)),resolved_axis("width",preferred_width),G(V("sourceCanvas"),"/width"))),
        ("height",T(Q("eq",V("sourceCanvas"),C(None)),resolved_axis("height",preferred_height),G(V("sourceCanvas"),"/height"))),
        ("extent",Require(admitted_extent(V("width"),V("height")),C(True),"actual-high-resolution-output-pixel-grant")),
        ("edit",T(Q("eq",V("edit"),C(None)),C(None),Merge(C({"regions":[],"protected":[],"maskRuns":[],"protectedRuns":[],"featherPixels":0,"localization":"explicit","feature":None}),V("edit")))),
        ("editAdmission",T(Q("eq",V("edit"),C(None)),C(True),
            Require(Both(Q("eq",G(V("edit"),"/schema"),C("asterion.image-region-correction/1")),
                Either(Both(Q("eq",G(V("edit"),"/localization"),C("explicit")),
                    Q("gt",Z("add",Len(G(V("edit"),"/regions")),Len(G(V("edit"),"/maskRuns"))),C(0))),
                    Both(Q("eq",G(V("edit"),"/localization"),C("acquired-feature")),Q("ne",G(V("edit"),"/feature"),C(None)))),
                valid_regions(G(V("edit"),"/regions")),valid_regions(G(V("edit"),"/protected")),
                valid_runs(G(V("edit"),"/maskRuns")),valid_runs(G(V("edit"),"/protectedRuns")),
                G({"op":"match","value":G(V("edit"),"/preserveSourceAlpha",C(False)),
                    "pattern":{"$var":"preserveSourceAlpha","$type":"boolean"}},"/matched"),
                Q("ge",G(V("edit"),"/featherPixels"),C(0))),
                C(True),"actual-native-region-correction-selection"))),
        ("columns",grid_width(V("width"))),
        ("rows",grid_height(V("height"))),
        ("tiles",Require(Q("le",Z("mul",V("columns"),V("rows")),C(p["maximumTiles"])),Z("mul",V("columns"),V("rows")),"actual-complete-image-tile-grant")),
        ("editSourceAdmission",T(Q("eq",V("edit"),C(None)),C(True),
            Require(Both(Q("eq",Len(V("sources")),C(1)),Q("eq",V("referenceMode"),C("reconstruction")),
                Q("eq",G(V("source"),"/native/width"),V("width")),Q("eq",G(V("source"),"/native/height"),V("height"))),
                C(True),"exact-correction-needs-supported-native-decoded-source-and-original-oriented-extent"))),
        # The portfolio varies learned composition noise, not the actual
        # Theme/Style solution selected under its shared authored brief.
        ("knowledge",Call("visual.knowledge",
            Merge(V("request"),R(seed=G(context,"/request/seed"))) if plan.get("freeze_portfolio_knowledge_seed") is True else V("request"))),
        ("directAdmission",Require(Both(Q("eq",G(V("knowledge"),"/drawing"),C(None)),Q("eq",G(V("knowledge"),"/physical"),C(None))),
            C(True),"direct-native-drawing-or-physical-realization-requires-its-own-operation")),
        ("encoded",invoke("context",R(text=G(V("request"),"/instruction")))),
        ("condition",Call("construction.context",R(nativeConstruction=G(V("knowledge"),"/native"),
            imageConstruction=R(scope=C("complete-global-overview"),extent=List(V("width"),V("height")),
                referenceMode=V("referenceMode"),editSelection=selection_summary(V("edit")))),G(V("encoded"),"/context"),G(V("encoded"),"/mask"))),
        ("noise",{"op":"random","seed":G(V("request"),"/seed"),"stream":"owned-high-resolution-overview","shape":C(latent),"distribution":"normal"}),
        ("source",T(Q("eq",V("source"),C(None)),C(None),
            R(handle=G(V("source"),"/handle"),sha256=G(V("source"),"/sha256"),native=G(V("source"),"/native"),
                latent=G(invoke("source_codec",R(media=G(V("source"),"/pixels"))),"/outputs/latent")))),
        ("flowInputs",R(state=V("noise"),native=G(V("condition"),"/context"),native_mask=G(V("condition"),"/mask"),time=C({"shape":[1],"values":[0.]}))),
        ("overview",G(T(Q("eq",V("source"),C(None)),invoke("flow",V("flowInputs")),
            invoke("flow_source",Merge(V("flowInputs"),R(source=G(V("source"),"/latent"))))),"/outputs/state")),
        ("compositionSignature",{"op":"image.compositionSignature","tensor":G(invoke("codec",R(latent=V("overview"))),"/outputs/media")}
            if plan.get("retain_composition_signature") else C(None))],
        R(schema=C("asterion.high-resolution-state/1"),width=V("width"),height=V("height"),columns=V("columns"),rows=V("rows"),count=V("tiles"),index=C(0),
            encoded=V("encoded"),condition=V("condition"),knowledge=V("knowledge"),overview=V("overview"),compositionSignature=V("compositionSignature"),source=V("source"),referenceMode=V("referenceMode"),edit=V("edit"),editSource=C(None),
            sourceCanvasPolicy=G(V("sourceCanvas"),"/policy",C(None)),tiles=C([]),artifacts=C([])))
    define("initialize",["request"],initialize)
    # Sample the retained global latent in absolute output coordinates using
    # one bounded numerical traversal rather than copying the tensor per scalar.
    source_tile={"op":"image.latentTile","tensor":G(state,"/overview"),
        "origin":List(V("x"),V("y")),"canvas":List(G(state,"/width"),G(state,"/height")),
        "extent":C([lw,lh]),"factor":C(factor)}
    # Reconstruction and localized correction need their actual source band
    # as the primary learned source latent. Keep the retained global
    # composition numerically connected as well: use a bounded, positional
    # sample in the existing trainable typed field encoder. A digest is kept
    # for lineage below but cannot describe the composed visual signal.
    center=lambda origin,span,canvas:Z("add",origin,Z("div",Z("sub",minimum(C(span),Z("sub",canvas,origin)),C(1)),C(2)))
    overview_anchor={"op":"image.latentTile","tensor":G(state,"/overview"),
        "origin":List(center(V("x"),width,G(state,"/width")),center(V("y"),height,G(state,"/height"))),
        "canvas":List(G(state,"/width"),G(state,"/height")),"extent":C([1,1]),"factor":C(1)}
    # No new parameter family or inference step: select a compact set of
    # existing learned latent channels in their declared order and units.
    overview_fields=Map(Range(C(0),C(min(channels,4))),At(G(V("overviewAnchor"),"/values"),V("channel")),"channel")
    # Decode one contiguous band for several neighboring detail tiles.
    # This avoids reopening the entropy stream for every overlapping tile.
    # A band is admitted and used only within one authenticated task stage;
    # neither its decoded canvas nor a duplicate source authority persists.
    edit=G(state,"/edit",C(None))
    source=G(state,"/source",C(None))
    has_local_reference=Both(Q("ne",source,C(None)),Q("eq",G(state,"/referenceMode"),C("reconstruction")))
    same_extent=Both(Q("eq",G(source,"/native/width"),G(state,"/width")),Q("eq",G(source,"/native/height"),G(state,"/height")))
    band_width=Z("add",C(width),Z("mul",Z("sub",V("batchCount"),C(1)),C(sx)))
    band_origin=List(Z("mul",Z("rem",G(state,"/index"),G(state,"/columns")),C(sx)),Z("mul",Z("div",G(state,"/index"),G(state,"/columns")),C(sy)))
    band=L([("handle",G(source,"/handle")),
        ("origin",band_origin),("extent",List(band_width,C(height))),
        ("decoded",T(same_extent,exact_tile(codec_for(G(source,"/native/mime")),V("origin"),V("extent")),
            scaled_tile(codec_for(G(source,"/native/mime")),V("origin"),List(G(state,"/width"),G(state,"/height")),V("extent")))),
        ("decoded",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(source,"/sha256")),
            Q("eq",G(V("decoded"),"/native/width"),G(source,"/native/width")),
            Q("eq",G(V("decoded"),"/native/height"),G(source,"/native/height"))),
            V("decoded"),"authenticated-reference-local-source-band"))],
        R(origin=V("origin"),extent=V("extent"),decoded=V("decoded")))
    define("sourceBand",["state","batchCount"],T(has_local_reference,band,C(None)))

    # Split the actual channel-major native values using absolute coordinates,
    # including the identical replicated padding of the shared projection.
    tensor=V("tensor");source_band=V("sourceBand")
    offset=Z("sub",V("tileX"),At(G(source_band,"/origin"),C(0)))
    sliced={"op":"image.tileSlice","tensor":tensor,"origin":List(offset,C(0)),"extent":C([width,height])}
    define("sliceSourceBand",["tensor","sourceBand","tileX"],sliced)
    local_band=V("sourceBand")
    exact=Require(Both(Q("ne",local_band,C(None)),same_extent,
            Q("eq",G(local_band,"/decoded/native/otherColorMetadata"),C(False)),
            Q("le",G(local_band,"/decoded/native/sourceBitDepth"),C(16 if plan.get("preserve_original_bit_depth") is True else p["bitDepth"]))),
        R(sourceSha256=G(local_band,"/decoded/sourceSha256"),native=G(local_band,"/decoded/native"),
            pixels=call("sliceSourceBand",G(local_band,"/decoded/pixels"),local_band,V("x")),
            sourcePixels=call("sliceSourceBand",G(local_band,"/decoded/sourcePixels"),local_band,V("x"))),
        "authenticated-exact-source-samples-and-admitted-color-precision")
    detail_condition=T(Q("eq",local_band,C(None)),C(None),
        T(Q("eq",edit,C(None)),call("sliceSourceBand",G(local_band,"/decoded/pixels"),local_band,V("x")),G(V("exact"),"/pixels")))
    overlaps=Both(Q("lt",At(region,C(0)),Z("add",V("x"),C(width))),
        Q("lt",V("x"),Z("add",At(region,C(0)),At(region,C(2)))),
        Q("lt",At(region,C(1)),Z("add",V("y"),C(height))),
        Q("lt",V("y"),Z("add",At(region,C(1)),At(region,C(3)))))
    overlap_run=Both(Q("ge",At(region,C(0)),V("y")),Q("lt",At(region,C(0)),Z("add",V("y"),C(height))),
        Q("lt",At(region,C(1)),Z("add",V("x"),C(width))),Q("lt",V("x"),Z("add",At(region,C(1)),At(region,C(2)))))
    feature_mode=T(Q("eq",edit,C(None)),C(False),Q("eq",G(edit,"/localization"),C("acquired-feature")))
    edit_incidence=Either(Q("gt",Len(Filter(G(edit,"/regions"),overlaps)),C(0)),Q("gt",Len(Filter(G(edit,"/maskRuns"),overlap_run)),C(0)),
        Both(feature_mode,Q("eq",Len(G(edit,"/regions")),C(0)),Q("eq",Len(G(edit,"/maskRuns")),C(0))))
    metadata=R(sourceBitDepth=G(V("exact"),"/native/sourceBitDepth"),
        srgbIntent=G(V("exact"),"/native/srgbIntent"),iccProfile=G(V("exact"),"/native/iccProfile",C(None)),pngColor=G(V("exact"),"/native/pngColor",C(None)),
        otherColorMetadata=G(V("exact"),"/native/otherColorMetadata"))
    step=L([("x",Z("mul",Z("rem",G(state,"/index"),G(state,"/columns")),C(sx))),
        ("y",Z("mul",Z("div",G(state,"/index"),G(state,"/columns")),C(sy))),
        ("exact",T(Q("eq",edit,C(None)),C(None),exact)),
        ("editSource",T(Q("eq",edit,C(None)),C(None),L([("metadata",metadata)],
            Require(Either(Q("eq",G(state,"/editSource",C(None)),C(None)),Q("eq",G(state,"/editSource",C(None)),V("metadata"))),
                V("metadata"),"identical-original-color-metadata-across-source-tiles")))),
        ("active",T(Q("eq",edit,C(None)),C(True),edit_incidence)),
        ("localReference",T(V("active"),detail_condition,C(None))),
        ("overviewAnchor",T(Q("ne",V("localReference"),C(None)),overview_anchor,C(None))),
        ("condition",T(V("active"),Call("construction.context",R(nativeConstruction=G(state,"/knowledge/native"),
            imageConstruction=R(scope=C("native-detail-of-retained-global-composition"),extent=List(G(state,"/width"),G(state,"/height")),
                origin=List(V("x"),V("y")),tileExtent=C([width,height]),referenceMode=G(state,"/referenceMode"),editSelection=selection_summary(edit),
                overviewLocalLatent=T(Q("eq",V("overviewAnchor"),C(None)),C(None),overview_fields))),
            G(state,"/encoded/context"),G(state,"/encoded/mask")),C(None))),
        ("featureProbability",T(Both(V("active"),feature_mode),G(invoke("edit_localization",R(image=G(V("exact"),"/pixels"),native=G(V("condition"),"/context"),native_mask=G(V("condition"),"/mask"))),"/outputs/probability"),C(None))),
        ("sourceLatent",T(V("active"),T(Q("eq",V("localReference"),C(None)),source_tile,
            G(invoke("source_codec",R(media=V("localReference"))),"/outputs/latent")),C(None))),
        ("noise",T(V("active"),{"op":"random","seed":G(request,"/seed"),"stream":"owned-global-detail-noise","shape":C(latent),"distribution":"normal",
            "origin":List(C(0),C(0),Z("div",V("y"),C(factor)),Z("div",V("x"),C(factor))),
            "globalShape":List(C(1),C(channels),Z("add",Z("mul",Z("sub",G(state,"/rows"),C(1)),C(sy//factor)),C(lh)),Z("add",Z("mul",Z("sub",G(state,"/columns"),C(1)),C(sx//factor)),C(lw)))},C(None))),
        ("latent",T(V("active"),G(invoke("flow_source",R(state=V("noise"),source=V("sourceLatent"),native=G(V("condition"),"/context"),native_mask=G(V("condition"),"/mask"),time=C({"shape":[1],"values":[0.]}))),"/outputs/state"),C(None))),
        ("pixels",T(V("active"),G(invoke("codec",R(latent=V("latent"))),"/outputs/media"),C(None))),
        ("encoded",T(Q("eq",edit,C(None)),invoke("tile_retain",R(media=R(pixels=V("pixels"),origin=List(V("x"),V("y"))))),
            invoke("edit_tile_retain",R(media=R(pixels=V("pixels"),sourcePixels=G(V("exact"),"/sourcePixels"),featureMode=feature_mode,featureProbability=V("featureProbability"),origin=List(V("x"),V("y"))))))),
        ("id",Call("identity",C(namespace),G(request,"/seed"),R(scope=V("scope"),tile=G(state,"/index")))),
        ("name",Concat(C("generated-image-tile-"),{"op":"digest","domain":"owned-image-tile-name/v1","value":V("id")})),
        ("artifact",R(id=V("id"),bytes=G(V("encoded"),"/bytes"),mime=G(V("encoded"),"/mime"),sha256=G(V("encoded"),"/sha256"),filename=Concat(V("name"),C(".astile")),
            taskArtifactName=V("name"),construction=V("scope"),nativeRole=T(Q("eq",edit,C(None)),C("actual-owned-generated-detail-tile"),C("exact-source-and-owned-correction-candidate-tile")))),
        ("tile",R(id=V("id"),sha256=G(V("encoded"),"/sha256"),origin=List(V("x"),V("y")),extent=C([width,height]),
            overviewDigest={"op":"digest","domain":"owned-global-image-latent/v1","value":G(state,"/overview")},
            correctionCandidateConstructed=V("active"),featureLocalizationRetained=Both(V("active"),feature_mode),localReferenceConditioned=Q("ne",V("localReference"),C(None)),
            numericalGlobalOverviewConditioning=Q("ne",V("overviewAnchor"),C(None))))],
        R(state=Merge(state,R(index=Z("add",G(state,"/index"),C(1)),editSource=V("editSource"),tiles=Concat(G(state,"/tiles"),List(V("tile"))),
            artifacts=Concat(G(state,"/artifacts"),List(V("artifact"))))),artifact=V("artifact")))
    define("step",["state","scope","sourceBand","request"],step)
    handles=G(context,"/artifacts/artifacts")
    blocks=Map(G(state,"/tiles"),L([
        ("artifacts",Filter(G(state,"/artifacts"),Q("eq",G(V("item"),"/id"),G(V("tile"),"/id")))),
        ("artifact",At(Require(Q("eq",Len(V("artifacts")),C(1)),V("artifacts"),"actual-native-tile-output-identity"),C(0))),
        ("matches",Filter(handles,Both(Q("eq",G(V("item"),"/name"),G(V("artifact"),"/taskArtifactName")),
            Q("eq",G(V("item"),"/sha256"),G(V("tile"),"/sha256")),Q("eq",G(V("item"),"/bytes"),G(V("artifact"),"/size")))))],
        R(retained=At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),"journal-authenticated-exact-generated-image-tile"),C(0)))),"tile")
    raw_baseline=T(Q("eq",G(state,"/edit",C(None)),C(None)),C(None),
        R(source=G(state,"/source/handle"),sha256=G(state,"/source/sha256"),replacement=C("not-authorized")))
    final=native_result(profile,namespace,plan,payload=R(width=G(state,"/width"),height=G(state,"/height"),native2D=C(True),nativeTiles=G(state,"/tiles"),rawBaseline=raw_baseline),
        construction=R(schema=C("asterion.retained-tiled-visual-construction/1"),profile=C(profile),revision=G(request,"/revision"),
            scope=V("scope"),overview=G(state,"/overview"),compositionSignature=G(state,"/compositionSignature",C(None)),source=G(state,"/source"),tiles=G(state,"/tiles"),tileExtent=C([width,height]),sourceTraversal=C("bounded-horizontal-band-per-stage"),maximumSourceTilesPerStage=C(p["maximumSourceTilesPerStage"]),
            overlap=C(overlap),referenceMode=G(state,"/referenceMode"),editSelection=G(state,"/edit",C(None)),editSourceMetadata=G(state,"/editSource",C(None)),globalNativeConditioning=G(state,"/condition/retained"),knowledgeCooperation=G(state,"/knowledge/retained"),exportVerification=G(V("png"),"/metadata"),
            reconstructionCanvas=T(Q("eq",G(state,"/sourceCanvasPolicy",C(None)),C(None)),C(None),
                R(originalOrientedExtent=List(G(state,"/source/native/width"),G(state,"/source/native/height")),
                    outputExtent=List(G(state,"/width"),G(state,"/height")),policy=G(state,"/sourceCanvasPolicy"),
                    generatedDetailAuthority=C("learned-reconstruction-not-observed-source-detail"))),
            acquisition=C(plan["acquisition"]),monolithicInferenceEquivalenceAsserted=C(False),independentHighResolutionIdentityAndArtisticAcceptance=C("pending")),
        encoded=V("png"),format_="png",medium="media:image")
    finish=L([("blocks",blocks),("png",invoke("tiles_export",R(media=R(schema=C("asterion.image-tiles/1"),extent=List(G(state,"/width"),G(state,"/height")),
        tileExtent=C([width,height]),overlap=C(overlap),tiles=V("blocks"),
        edit=T(Q("eq",G(state,"/edit",C(None)),C(None)),C(None),Merge(G(state,"/edit"),G(state,"/editSource"))))))),
        ("result",_request(final,request))],Merge(V("result"),R(artifacts=Concat(G(V("result"),"/artifacts"),G(state,"/artifacts")))))
    stage=L([("request",call("request",captured)),("scope",scope),
        ("state",T(first,call("initialize",request),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.high-resolution-continuation/1")),Q("eq",G(prior,"/scope"),V("scope"))),
            G(prior,"/image"),"authenticated-image-continuation-and-exact-dependency-scope"))),
        ("complete",Both({"op":"not","value":first},Q("eq",G(state,"/index"),G(state,"/count")))),
        ("batchCount",T(Either(first,V("complete")),C(0),T(has_local_reference,
            minimum(C(p["maximumSourceTilesPerStage"]),minimum(Z("sub",G(state,"/columns"),Z("rem",G(state,"/index"),G(state,"/columns"))),
                maximum(C(1),Z("add",C(1),Z("div",maximum(C(0),Z("sub",Z("div",C(p["maximumPixels"]),C(height)),C(width))),C(sx)))))),C(1)))),
        ("sourceBand",T(Q("gt",V("batchCount"),C(0)),call("sourceBand",state,V("batchCount")),C(None))),
        ("step",Fold(Range(C(0),V("batchCount")),R(state=state,artifact=C(None)),
            call("step",G(V("acc"),"/state"),V("scope"),V("sourceBand"),request))),
        ("result",T(V("complete"),finish,R(state=C("high-resolution-candidate-in-progress"),objects=C([]),outputs=C([]),
            artifacts=G(V("step"),"/state/artifacts"),completedTiles=G(V("step"),"/state/index"),totalTiles=G(state,"/count"))))],
        R(protocol=C("asterion.continuation/1"),status=T(V("complete"),C("completed"),C("yielded")),
            phase=T(V("complete"),C("complete-native-tiled-image"),T(first,C("retained-global-image-composition"),C("retained-native-image-detail-band"))),
            nativeState=V("result"),continuation=T(V("complete"),C(None),R(schema=C("asterion.high-resolution-continuation/1"),scope=V("scope"),image=G(V("step"),"/state"))),
            retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    if embedded:
        # The outer study checks the one live task authority. Its selected
        # side, request and prior state are explicit inputs to this stage,
        # not a forged nested taskContext or a second scheduling service.
        return functions,stage
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(context,"/protocol"),C("asterion.task-context/1")),Q("eq",G(context,"/authenticated"),C(True)),
        Q("eq",G(context,"/entry/mechanism"),C(plan["mechanism_identity"])),Q("eq",G(context,"/entry/namespace"),C(namespace)),
        Q("eq",G(context,"/entry/revision"),G(captured,"/revision")),Q("eq",G(context,"/request"),I("/request")),Q("eq",G(context,"/context"),I("/context")),
        *[Q("eq",G(context,"/task/"+field),I("/task/"+field)) for field in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],Require(authentic,stage,"live-host-authenticated-native-high-resolution-task")),functions)
