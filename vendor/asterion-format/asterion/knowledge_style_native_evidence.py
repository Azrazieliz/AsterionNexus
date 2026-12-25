"""Phone-native paired Style evidence extraction from exact original sources.

An observation may identify roles, applicability and source locators. It cannot
supply the measured paint. This closure resolves the authorized source records,
computes uniquely supported role correspondence, decodes original media and
measures actual pixels/paths/native coordinates. Ambiguous roles remain missing.
"""
from __future__ import annotations

from .knowledge_providers import C, V, I, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len, Merge, Concat, Both, Either, Require, Range, Entries, Obj, fail
from .owned.knowledge_reconstruction_native import G, All, Sum, Unique
from .owned.production_native import resource_functions, scoped_request, bounded_image_projection


def style_source_functions(namespace, plan, operations):
    policy = plan["reconstruction_policy"]
    # These are capability-local grants. A signed native measurement
    # needs no image decoder, a direct image needs no GLB decoder, and
    # a geometric role measurement need not allocate a raster. Missing
    # grants never authorize their associated original-source operations.
    bounds = {}
    for field in ("maximumNativeSourceBytes", "maximumColorSamples", "maximumRoleFeatures", "maximumRoleRelations", "maximumStrokePoints"):
        if field in policy and (type(policy[field]) is not int or policy[field] <= 0):
            fail("unbounded_style_source", "Native paired-source extraction requires its actual source and role bounds", field=field)
        bounds[field] = policy.get(field, 0)
    requested = plan.get("entries", {})
    if not isinstance(requested, dict) or any(operation not in operations for operation in requested.values()):
        fail("unavailable_style_source_decoder", "An enrolled Style source operation must resolve to an actual owned entry")
    entries = {name: operations[operation] for name, operation in requested.items()}
    f = resource_functions()
    def define(name, args, body):
        f["style.source." + name] = {"parameters": args, "body": body}
    call = lambda name, *args: Call("style.source." + name, *args)
    def decode(name, raw):
        if name not in entries:
            return Require(C(False), C(None), "actual-owned-style-" + name.replace("_", "-") + "-required")
        return G({"op": "native.invoke", "request": R(namespace=C(namespace), revision=C("self"),
            operation=C(entries[name]), inputs=R(bytes=raw))}, "/result")
    pointer = lambda native, path: {"op": "get", "value": native, "path": path}
    define("source", ["root"], L([("sources", Filter(I("/evidence"), Q("eq", G(V("item"), "/root"), V("root"))))],
        Require(Q("eq", Len(V("sources")), C(1)), At(V("sources"), C(0)), "unique-actual-authorized-style-source")))
    define("record", ["binding"], L([("source", call("source", G(V("binding"), "/sourceRoot"))),
        ("native", G(G(V("source"), "/native"), "/payload", G(V("source"), "/native")))],
        pointer(V("native"), G(V("binding"), "/pointer"))))

    # A wrapper binds independently attributed neutral state to observed native
    # roles. Original image authority remains in the host-minted capability.
    source = V("source")
    shape = G(V("decoded"), "/pixels/shape")
    embedded = L([("geometry", decode("geometry_decode", G(V("read"), "/bytes"))),
        ("image", At(G(V("geometry"), "/images"), G(V("wrapper"), "/originalMedia/embeddedImage")))],
        Require(Both(Q("eq", G(V("geometry"), "/sourceSha256"), G(source, "/sha256")),
            Q("eq", G(V("image"), "/state"), C("materialized"))), G(V("image"), "/bytes"), "actual-owned-embedded-style-image"))
    image = L([("source", call("source", G(V("wrapper"), "/originalMedia/sourceRoot"))),
        ("handle", G(G(G(source, "/native"), "/nativeResource"), "/source")),
        ("info", G({"op": "native.query", "request": scoped_request(V("handle"), operation=C("resourceInfo"), id=G(V("handle"), "/object"))}, "/info")),
        ("bounded", Require(Both(Q("eq", G(V("info"), "/sha256"), G(source, "/sha256")),
            Q("eq", G(V("info"), "/size"), G(source, "/bytes")), Q("le", G(V("info"), "/size"), C(bounds["maximumNativeSourceBytes"])),
            Q("in", G(V("wrapper"), "/sourceWork"), G(source, "/groups"))), C(True), "actual-style-original-byte-bound")),
        ("read", Call("read_resource", V("handle"))),
        ("raw", T(Q("eq", G(V("wrapper"), "/originalMedia/embeddedImage", None), C(None)), G(V("read"), "/bytes"), embedded)),
        ("decoded", decode("image_decode", V("raw")))],
        Require(Both(Q("eq", Len(shape), C(4)), Q("eq", At(shape, C(0)), C(1)), Q("eq", At(shape, C(1)), C(4)),
            Q("eq", G(V("decoded"), "/native/conditioning/filter"), C("identity")),
            Q("eq", G(V("decoded"), "/native/conditioning/width"), G(V("decoded"), "/native/width")),
            Q("eq", G(V("decoded"), "/native/conditioning/height"), G(V("decoded"), "/native/height")),
            T(Q("eq", G(V("wrapper"), "/originalMedia/embeddedImage", None), C(None)),
                Q("eq", G(V("decoded"), "/sourceSha256"), G(source, "/sha256")), C(True))),
            R(pixels=G(V("decoded"), "/pixels"), sourceRoot=G(source, "/root"), sourceSha256=G(source, "/sha256"),
                decodedImageSha256=G(V("decoded"), "/sourceSha256"), colorEncoding=G(V("wrapper"), "/colorEncoding")),
            "actual-complete-unresized-style-image"))
    define("image", ["wrapper"], image)

    fields = ("role", "type", "side")
    semantic = lambda feature: R(**{name: G(feature, "/" + name) for name in fields})
    annotation = G(V("wrapper"), "/roleAnnotation")
    valid_feature = Both(Q("gt", Len(G(V("item"), "/id")), C(0)), *[Q("gt", Len(G(V("item"), "/" + name)), C(0)) for name in fields])
    define("features", ["wrapper"], L([("annotation", annotation), ("features", G(V("annotation"), "/features")),
        ("relations", G(V("annotation"), "/relations"))], Require(Both(
        Q("eq", G(V("annotation"), "/schema"), C("asterion.native-style-roles/1")),
        Q("eq", G(V("annotation"), "/source"), R(identity=G(V("wrapper"), "/identity"), revision=G(V("wrapper"), "/revision"))),
        Q("gt", C(bounds["maximumRoleFeatures"]), C(0)), Q("gt", C(bounds["maximumRoleRelations"]), C(0)),
        Q("le", Len(V("features")), C(bounds["maximumRoleFeatures"])), Q("le", Len(V("relations")), C(bounds["maximumRoleRelations"])),
        Q("eq", Len(Unique(Map(V("features"), G(V("item"), "/id")))), Len(V("features"))), All(V("features"), valid_feature)),
        V("features"), "actual-style-source-role-incidence")))
    peers = Map(Filter(Entries(G(V("relation"), "/ports")), Q("ne", At(V("item"), C(1)), V("feature"))),
        L([("matches", Filter(V("features"), Q("eq", G(V("item"), "/id"), At(V("port"), C(1)))))],
            Require(Q("eq", Len(V("matches")), C(1)), R(port=At(V("port"), C(0)), semantic=semantic(At(V("matches"), C(0)))),
                "actual-style-role-relation-target")), "port")
    context = Map(Filter(G(V("wrapper"), "/roleAnnotation/relations"), Both(
        Q("in", G(V("item"), "/state"), C(["observed", "observed-inferred"])),
        Q("in", V("feature"), Map(Entries(G(V("item"), "/ports")), At(V("item"), C(1)))))),
        R(type=G(V("relation"), "/type"), ownPorts=Unique(Map(Filter(Entries(G(V("relation"), "/ports")), Q("eq", At(V("item"), C(1)), V("feature"))), At(V("item"), C(0)))),
            peers=Unique(peers)), "relation")
    define("context", ["wrapper", "features", "feature"], Unique(context))
    observed = lambda feature: Both(Q("in", G(feature, "/state"), C(["observed", "observed-inferred"])),
        Q("ne", G(feature, "/side"), C("unknown")), Q("gt", G(feature, "/uncertainty/sigma"), C(0.0)),
        Q("ne", G(feature, "/uncertainty/calibration", None), C(None)), Q("gt", Len(G(feature, "/evidence")), C(0)))
    compatible = Both(observed(V("item")), Q("eq", semantic(V("item")), semantic(V("neutralFeature"))))
    refine = Filter(V("candidates"), Q("eq", call("context", V("target"), V("targetFeatures"), G(V("item"), "/id")), V("context")))
    define("pair", ["neutral", "target", "feature"], L([
        ("neutralFeatures", call("features", V("neutral"))), ("targetFeatures", call("features", V("target"))),
        ("chosen", Filter(V("neutralFeatures"), Q("eq", G(V("item"), "/id"), V("feature")))),
        ("neutralFeature", Require(Q("eq", Len(V("chosen")), C(1)), At(V("chosen"), C(0)), "actual-neutral-style-feature")),
        ("context", call("context", V("neutral"), V("neutralFeatures"), V("feature"))),
        ("candidates", Filter(V("targetFeatures"), compatible)),
        ("candidates", T(Both(Q("gt", Len(V("candidates")), C(1)), Q("gt", Len(V("context")), C(0))), refine, V("candidates")))],
        Require(Both(observed(V("neutralFeature")), Q("eq", Len(V("candidates")), C(1))),
            R(neutral=V("neutralFeature"), target=At(V("candidates"), C(0)),
                sigma=A("sqrt", A("add", A("pow", G(V("neutralFeature"), "/uncertainty/sigma"), C(2)),
                    A("pow", G(At(V("candidates"), C(0)), "/uncertainty/sigma"), C(2))))),
            "uniquely-observed-style-role-correspondence")))

    # Pixel coordinates are interpreted in the original decoded presentation
    # frame. Samples contribute alpha-weighted linear light, never captions or
    # proposed RGB values from the constructor.
    rgba = Map(C([0, 1, 2, 3]), A("div", A("add", C(1.0), At(G(V("image"), "/pixels/values"),
        Z("add", Z("mul", V("channel"), Z("mul", V("height"), V("width"))), Z("add", Z("mul", At(V("coordinate"), C(1)), V("width")), At(V("coordinate"), C(0)))))), C(2.0)), "channel")
    linear = Map(C([0, 1, 2]), T(Q("eq", G(V("image"), "/colorEncoding"), C("linear-srgb")), At(V("rgba"), V("channel")),
        T(Q("le", At(V("rgba"), V("channel")), C(0.04045)), A("div", At(V("rgba"), V("channel")), C(12.92)),
            A("pow", A("div", A("add", At(V("rgba"), V("channel")), C(0.055)), C(1.055)), C(2.4)))), "channel")
    pixel = Require(Both(Q("eq", Len(V("coordinate")), C(2)), All(V("coordinate"), Both(Q("ge", V("item"), C(0)), Q("eq", Z("rem", V("item"), C(1)), C(0)))),
        Q("lt", At(V("coordinate"), C(0)), V("width")), Q("lt", At(V("coordinate"), C(1)), V("height"))),
        L([("rgba", rgba), ("linear", linear)], Require(All(V("rgba"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(1.0)))),
            R(total=Map(C([0, 1, 2]), A("add", At(G(V("sum"), "/total"), V("axis")), A("mul", At(V("linear"), V("axis")), At(V("rgba"), C(3)))), "axis"),
                mass=A("add", G(V("sum"), "/mass"), At(V("rgba"), C(3)))), "actual-decoded-style-colour-range")), "actual-style-original-pixel-selection")
    define("embeddedColor", ["wrapper", "measurements"], L([
        ("image", call("image", V("wrapper"))),
        ("coordinates", pointer(G(V("wrapper"), "/native"), G(V("measurements"), "/samples"))),
        ("width", At(G(V("image"), "/pixels/shape"), C(3))), ("height", At(G(V("image"), "/pixels/shape"), C(2)))],
        Require(Both(Q("gt", Len(V("coordinates")), C(0)), Q("le", Len(V("coordinates")), C(bounds["maximumColorSamples"])),
            Q("in", G(V("image"), "/colorEncoding"), C(["srgb", "linear-srgb"]))),
            L([("sum", Fold(Unique(V("coordinates")), R(total=C([0.0, 0.0, 0.0]), mass=C(0.0)), pixel, "coordinate", "sum"))],
                Require(Q("gt", G(V("sum"), "/mass"), C(0.0)), Map(G(V("sum"), "/total"), A("div", V("item"), G(V("sum"), "/mass"))),
                    "actual-visible-paint-required")), "bounded-actual-style-pixel-measurement")))

    # Standalone originals are sampled from authenticated bounded tiles.
    # Grouping by tile avoids rescanning an original once per selected pixel.
    tile_side=64
    original_pixels=policy.get("maximumOriginalPixels",bounds["maximumNativeSourceBytes"])
    if "maximumOriginalPixels" in policy and (type(original_pixels) is not int or original_pixels<=0):
        fail("unbounded_style_source","Actual original image pixel cap must be positive")
    # Older policies retain their byte-bound numeric ceiling conservatively
    # as a pixel-count cap. Acquired policies can declare a distinct extent.
    tile_plan={"extent":[tile_side,tile_side],"source_conditioning_channels":4,
        "maximum_source_pixels":original_pixels,"maximum_source_bytes":bounds["maximumNativeSourceBytes"]}
    coordinate=V("coordinate")
    define("tileOrigin",["coordinate"],Map(C([0,1]),Z("mul",Z("div",At(coordinate,V("item")),C(tile_side)),C(tile_side))))
    info_query={"op":"native.query","request":scoped_request(V("handle"),operation=C("resourceInfo"),id=G(V("handle"),"/object"))}
    define("colorResource",["wrapper"],L([
        ("source",call("source",G(V("wrapper"),"/originalMedia/sourceRoot"))),
        ("handle",G(V("source"),"/native/nativeResource/source")),
        ("info",G(info_query,"/info"))],
        Require(Both(Q("eq",G(V("info"),"/sha256"),G(V("source"),"/sha256")),
            Q("eq",G(V("info"),"/size"),G(V("source"),"/bytes")),
            Q("le",G(V("info"),"/size"),C(bounds["maximumNativeSourceBytes"])),
            Q("in",G(V("wrapper"),"/sourceWork"),G(V("source"),"/groups"))),
            R(handle=V("handle"),sha256=G(V("source"),"/sha256")),"actual-authorized-paired-style-original")))
    index=Z("add",Z("mul",V("channel"),C(tile_side*tile_side)),
        Z("add",Z("mul",Z("sub",At(coordinate,C(1)),At(V("origin"),C(1))),C(tile_side)),
            Z("sub",At(coordinate,C(0)),At(V("origin"),C(0)))))
    rgba=Map(C([0,1,2,3]),A("div",At(G(V("tile"),"/sourcePixels/values"),index),C(65535.)),"channel")
    linear=Map(C([0,1,2]),T(Q("ne",G(V("tile"),"/linearSourcePixels",C(None)),C(None)),
        At(G(V("tile"),"/linearSourcePixels/values"),index),T(Q("eq",V("encoding"),C("linear-srgb")),At(V("rgba"),V("channel")),
        T(Q("le",At(V("rgba"),V("channel")),C(0.04045)),A("div",At(V("rgba"),V("channel")),C(12.92)),
            A("pow",A("div",A("add",At(V("rgba"),V("channel")),C(0.055)),C(1.055)),C(2.4))))),"channel")
    sample=L([
        ("rgba",Require(Both(Q("lt",At(coordinate,C(0)),G(V("tile"),"/native/width")),
            Q("lt",At(coordinate,C(1)),G(V("tile"),"/native/height"))),rgba,"style-source-coordinate-excludes-padding")),
        ("linear",linear)],
        R(total=Map(C([0,1,2]),A("add",At(G(V("sum"),"/total"),V("axis")),
            A("mul",At(V("linear"),V("axis")),At(V("rgba"),C(3)))),"axis"),
          mass=A("add",G(V("sum"),"/mass"),At(V("rgba"),C(3)))))
    metadata=R(sourceBitDepth=G(V("tile"),"/native/sourceBitDepth"),srgbIntent=G(V("tile"),"/native/srgbIntent"),
        otherColorMetadata=G(V("tile"),"/native/otherColorMetadata"),iccProfileSha256=G(V("tile"),"/native/iccProfileSha256",C(None)),pngColorSha256=G(V("tile"),"/native/pngColorSha256",C(None)))
    calibration=Both(Q("eq",G(V("wrapper"),"/sourceColorMetadata",None),V("metadata")),
        Q("in",G(V("wrapper"),"/colorCalibrationEvidence",None),Map(I("/evidence"),G(V("item"),"/root"))))
    tile_admission=Both(Q("eq",G(V("tile"),"/sourceSha256"),G(V("resource"),"/sha256")),
        Q("eq",G(V("tile"),"/sourcePixels/sampleFormat"),C("uint16-expanded-rgba")),
        Q("eq",G(V("tile"),"/sourcePixels/shape"),C([1,4,tile_side,tile_side])),
        Either(Both(Q("eq",G(V("metadata"),"/iccProfileSha256"),C(None)),Q("eq",G(V("metadata"),"/pngColorSha256"),C(None)),Q("in",V("encoding"),C(["srgb","linear-srgb"])),
            Either(Q("eq",G(V("metadata"),"/srgbIntent"),C(None)),Q("eq",V("encoding"),C("srgb")))),
            Both(Either(Both(Q("ne",G(V("metadata"),"/iccProfileSha256"),C(None)),Q("eq",V("encoding"),C("icc"))),Both(Q("ne",G(V("metadata"),"/pngColorSha256"),C(None)),Q("eq",V("encoding"),C("png-color")))),
                Q("eq",G(V("tile"),"/linearSourcePixels/sampleFormat",C(None)),C("extended-linear-srgb")),
                Q("eq",G(V("tile"),"/linearSourcePixels/shape",C(None)),C([1,3,tile_side,tile_side])))),
        Q("eq",G(V("metadata"),"/otherColorMetadata"),C(False)))
    define("tileColor",["resource","origin","coordinates","wrapper","encoding","sum"],L([
        ("tile",bounded_image_projection(G(V("resource"),"/handle"),tile_plan,extent=[tile_side,tile_side],channels=4,
            exact_origin=V("origin"),linear_source=True)),
        ("metadata",metadata),
        ("admission",Require(tile_admission,C(True),"actual-style-color-encoding-and-exact-original-digest"))],
        Fold(Filter(V("coordinates"),Q("eq",call("tileOrigin",V("item")),V("origin"))),V("sum"),sample,"coordinate","sum")))
    valid_coord=Both(Q("eq",Len(V("item")),C(2)),All(V("item"),Both(Q("ge",V("item"),C(0)),Q("eq",Z("rem",V("item"),C(1)),C(0)))))
    define("boundedColor",["wrapper","measurements"],L([
        ("resource",call("colorResource",V("wrapper"))),
        ("coordinates",pointer(G(V("wrapper"),"/native"),G(V("measurements"),"/samples"))),
        ("coordinates",Require(Both(Q("gt",Len(V("coordinates")),C(0)),
            Q("le",Len(V("coordinates")),C(bounds["maximumColorSamples"])),All(V("coordinates"),valid_coord)),
            Unique(V("coordinates")),"bounded-exact-style-source-coordinate-selection")),
        ("encoding",Require(Q("in",G(V("wrapper"),"/colorEncoding"),C(["srgb","linear-srgb","icc","png-color"])),
            G(V("wrapper"),"/colorEncoding"),"actual-style-source-color-transfer")),
        ("tiles",Unique(Map(V("coordinates"),call("tileOrigin",V("item"))))),
        ("sum",Fold(V("tiles"),R(total=C([0.,0.,0.]),mass=C(0.)),
            call("tileColor",V("resource"),V("item"),V("coordinates"),V("wrapper"),V("encoding"),V("sum")),"item","sum"))],
        Require(Q("gt",G(V("sum"),"/mass"),C(0.)),Map(G(V("sum"),"/total"),A("div",V("item"),G(V("sum"),"/mass"))),
            "actual-visible-paint-required")))
    define("color",["wrapper","measurements"],T(Q("eq",G(V("wrapper"),"/originalMedia/embeddedImage",None),C(None)),
        call("boundedColor",V("wrapper"),V("measurements")),call("embeddedColor",V("wrapper"),V("measurements"))))

    # Retained native path widths are measured along actual arclength.
    segment = L([("a", At(G(V("path"), "/points"), V("segment"))),
        ("b", At(G(V("path"), "/points"), Z("rem", Z("add", V("segment"), C(1)), Len(G(V("path"), "/points")))))],
        A("sqrt", Sum(Map(Range(C(0), Len(V("a"))), A("pow", A("sub", At(V("a"), V("axis")), At(V("b"), V("axis"))), C(2)), "axis"))))
    define("segment", ["path", "segment"], segment)
    define("width", ["path", "index"], T(Q("eq", G(V("path"), "/widths", None), C(None)), G(V("path"), "/width"),
        At(G(V("path"), "/widths"), Z("rem", V("index"), Len(G(V("path"), "/points"))))))
    selected_width = L([("extent", call("segment", V("path"), V("segment"))), ("end", A("add", G(V("walk"), "/distance"), V("extent")))],
        T(Q("ne", G(V("walk"), "/width"), C(None)), V("walk"),
            T(Both(Q("gt", V("extent"), C(0.0)), Q("le", V("position"), V("end"))),
                L([("t", A("div", A("sub", V("position"), G(V("walk"), "/distance")), V("extent")))],
                    R(distance=V("end"), width=A("add", A("mul", A("sub", C(1.0), V("t")), call("width", V("path"), V("segment"))),
                        A("mul", V("t"), call("width", V("path"), Z("add", V("segment"), C(1))))))),
                R(distance=V("end"), width=C(None)))))
    define("stroke", ["path", "coordinate"], Require(Both(Q("ge", Len(G(V("path"), "/points")), C(2)),
        Q("le", Len(G(V("path"), "/points")), C(bounds["maximumStrokePoints"])), Q("ge", V("coordinate"), C(0.0)), Q("le", V("coordinate"), C(1.0)),
        Q("ne", G(V("path"), "/included", True), C(False)), Q("ne", G(V("path"), "/visible", True), C(False))), L([
        ("segments", Z("sub", Len(G(V("path"), "/points")), T(G(V("path"), "/closed", False), C(0), C(1)))),
        ("length", Sum(Map(Range(C(0), V("segments")), call("segment", V("path"), V("item"))))),
        ("position", A("mul", V("coordinate"), V("length"))),
        ("walk", Fold(Range(C(0), V("segments")), R(distance=C(0.0), width=C(None)), selected_width, "segment", "walk"))],
        Require(Both(Q("gt", V("length"), C(0.0)), Q("ne", G(V("walk"), "/width"), C(None)), Q("ge", G(V("walk"), "/width"), C(0.0))),
            G(V("walk"), "/width"), "actual-nondegenerate-native-stroke-measurement")), "observed-bounded-native-stroke"))

    _extraction(f, call, define, pointer, bounds, entries)
    return f


def _extraction(functions, call, define, pointer, bounds, entries):
    neutral = G(V("pair"), "/neutral/measurements")
    target = G(V("pair"), "/target/measurements")
    coordinate = lambda side, selector: pointer(G(V(side), "/native"), G(selector, "/position"))
    morphology = R(neutral=coordinate("neutral", neutral), target=coordinate("target", target))
    colors = R(target=call("color", V("target"), target), colorSpace=C("linear-srgb"),
        band=G(V("pair"), "/target/materialBand", None),
        neutral=Map(Entries(G(neutral, "/features", {})), pointer(G(V("neutral"), "/native"), At(V("item"), C(1)))))
    conditioned = Obj(Map(Entries(G(neutral, "/conditioners", {})), List(At(V("item"), C(0)), pointer(G(V("neutral"), "/native"), At(V("item"), C(1))))))
    stroke = Merge(conditioned, R(target=call("stroke", pointer(G(V("target"), "/native"), G(target, "/path")),
        pointer(G(V("target"), "/native"), G(target, "/arclength"))), arclength=pointer(G(V("neutral"), "/native"), G(neutral, "/arclength"))))
    applicability = R(neutral=Map(Entries(G(neutral, "/features")), pointer(G(V("neutral"), "/native"), At(V("item"), C(1)))),
        target=pointer(G(V("target"), "/native"), G(target, "/included")))
    measurements = Require(C(False), C(None), "actual-native-style-measurement-kind")
    for kinds, body in reversed([(["morphometry", "hierarchy", "composition"], morphology),
        (["material-palette", "color-response"], colors), (["stroke-width"], stroke), (["rule-applicability"], applicability)]):
        measurements = T(Q("in", G(V("row"), "/kind"), C(kinds)), body, measurements)
    # Resolve source identity, actual role correspondence and attribution in a
    # pure admission phase. The native resource read/decoder stays outside
    # that phase: a rejected predicate is recoverable, a failed host authority
    # check, cancellation or decoder failure is not a fitting counterexample.
    binding = G(V("row"), "/pairedNative")
    locators = Both(*[Both(Q("ne", G(binding, "/" + side + "/sourceRoot", None), C(None)),
        Q("ne", G(binding, "/" + side + "/pointer", None), C(None))) for side in ("neutral", "target", "alignment")],
        Q("ne", G(binding, "/feature", None), C(None)))
    image_granted = Both(C("image_decode" in entries and bounds["maximumNativeSourceBytes"] > 0 and bounds["maximumColorSamples"] > 0 and original_pixels > 0),
        T(Q("ne", G(V("target"), "/originalMedia/embeddedImage", None), C(None)), C("geometry_decode" in entries), C(True)))
    bind = Require(locators, L([("binding", binding),
        ("neutral", call("record", G(V("binding"), "/neutral"))), ("target", call("record", G(V("binding"), "/target"))),
        ("alignment", call("record", G(V("binding"), "/alignment")))],
        Require(Both(Q("eq", G(V("alignment"), "/schema"), C("asterion.style-alignment/1")),
            Q("eq", G(V("alignment"), "/independent"), C(True)), Q("gt", Len(G(V("alignment"), "/evidence")), C(0)),
            Q("ne", G(V("alignment"), "/verifierRevision", None), C(None)),
            *[Q("eq", G(V("alignment"), "/" + side), R(identity=G(V(side), "/identity"), revision=G(V(side), "/revision"))) for side in ("neutral", "target")],
            Q("eq", G(V("neutral"), "/controlState"), G(V("target"), "/controlState")),
            Q("eq", G(V("target"), "/sourceWork"), G(V("row"), "/sourceWork")),
            Q("eq", G(V("alignment"), "/controlState"), G(V("neutral"), "/controlState")),
            Q("eq", G(V("neutral"), "/frame"), G(V("target"), "/frame")), Q("eq", G(V("neutral"), "/units"), G(V("target"), "/units")),
            T(Q("in", G(V("row"), "/kind"), C(["material-palette", "color-response"])), image_granted, C(True)),
            T(Q("eq", G(V("row"), "/kind"), C("stroke-width")), C(bounds["maximumStrokePoints"] > 0), C(True))),
            R(paired=C(True), row=V("row"), binding=V("binding"), neutral=V("neutral"), target=V("target"), alignment=V("alignment"),
                pair=call("pair", V("neutral"), V("target"), G(V("binding"), "/feature"))),
            "independent-actual-neutral-treatment-attribution")), "actual-complete-style-source-locators")
    direct = Require(Q("in", G(V("row"), "/epistemic"), C(["retained-signed-native-source", "prepared-native-evidence"])),
        R(paired=C(False), row=V("row")), "inferred-style-targets-require-actual-source-extraction")
    define("bind", ["rows"], Map(V("rows"), T(Q("eq", G(V("row"), "/pairedNative", None), C(None)), direct, bind), "row"))

    measured = L([(name, G(V("bound"), "/" + name)) for name in ("row", "binding", "neutral", "target", "alignment", "pair")] +
        [("measurements", measurements)],
        Merge(V("row"), V("measurements"), R(sigma=G(V("pair"), "/sigma"), role=G(V("pair"), "/neutral/role"),
            sourceRoots=Unique(Concat(G(V("row"), "/sourceRoots"),
                Map(C(["neutral", "target", "alignment"]), G(At(V("binding"), V("item")), "/sourceRoot")),
                Filter(List(G(V("neutral"), "/originalMedia/sourceRoot", None), G(V("target"), "/originalMedia/sourceRoot", None)), Q("ne", V("item"), C(None))))),
            neutralFrame=G(V("neutral"), "/frame"), targetFrame=G(V("target"), "/frame"), neutralUnits=G(V("neutral"), "/units"), targetUnits=G(V("target"), "/units"),
            controls=R(independent=C(True), evidence=G(V("alignment"), "/evidence"), neutral=G(V("neutral"), "/controlState"),
                treated=G(V("target"), "/controlState"), attribution=G(V("alignment"), "/attribution")),
            extraction=R(kind=C("actual-original-pixels-and-native-role-correspondence"), pair=V("pair"), sourceBindings=V("binding"),
                sourceMeasurementsRecomputed=C(True), canonicalWrite=C(False)))))
    define("measure", ["boundRows"], Map(V("boundRows"), T(G(V("bound"), "/paired"), measured, G(V("bound"), "/row")), "bound"))
    define("prepare", ["rows"], call("measure", call("bind", V("rows"))))
