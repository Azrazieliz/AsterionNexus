"""Direct K01 authority on a painted E01 feature and its actual exported pixel."""
from ..knowledge_providers import (A,At,Both,C,Call,Concat,Either,Filter,Fold,G,L,Len,List,Map,Merge,Q,R,Range,Require,T,V,Z)
from .production_native import native_invocation, scoped_request


def character_mark_functions(namespace,operations,p):
    def op(name):return "drawing.character-mark."+name
    def invoke(ident,inputs):
        return G(native_invocation(namespace,operations[ident],inputs),"/result")
    source=V("source")
    spec=V("spec")
    native=V("native")
    anchor=V("ownedAnchor")
    scoped=lambda method,inputs:{"op":"native.invoke","request":scoped_request(source,operation=C(method),inputs=inputs)}
    same=lambda reply:Both(Q("eq",G(reply,"/namespace"),G(source,"/namespace")),
                          Q("eq",G(reply,"/revision"),G(source,"/revision")))
    source_mesh=G(spec,"/mesh")
    feature=G(spec,"/feature")
    color=G(V("mark"),"/rgba")
    pose=R(mesh=source_mesh,transforms=G(spec,"/transforms"),frame=G(spec,"/frame"))
    face=V("face")
    required_body=G(V("posed"),"/result/native")
    byte_channel=Both(Q("ge",V("item"),C(0)),Q("le",V("item"),C(255)),Q("eq",G({"op":"rational","value":V("item")},"/denominator"),C(1)))
    provenance=L([
        ("source",G(spec,"/source")),
        ("sameFrame",Require(Both(Q("ne",G(source,"/namespace"),C(namespace)),Q("ne",G(source,"/revision"),C("self")),
            Q("eq",G(native,"/frame"),G(spec,"/frame")),Q("eq",G(native,"/units"),C("m"))),C(True),
            "E01-character-mark-needs-a-distinct-read-only-K01-revision-and-same-metric-frame")),
        ("original",scoped("character.geometry",R(mesh=source_mesh))),
        ("posed",scoped("character.deform",pose)),
        ("correspondence",scoped("character.correspondence",R(feature=feature,representation=source_mesh))),
        ("pins",Require(Both(same(V("original")),same(V("posed")),same(V("correspondence")),
            Q("eq",G(V("original"),"/result/mesh"),source_mesh),Q("eq",G(V("posed"),"/result/mesh"),source_mesh),
            Q("eq",G(V("original"),"/result/native/units"),C("m")),
            Q("eq",G(V("original"),"/result/canonicalMutation"),C(False)),
            Q("eq",G(V("posed"),"/result/receiverModified"),C(False)),
            Q("eq",G(V("correspondence"),"/result/receiverModified"),C(False)),
            Q("eq",G(required_body,"/deformation/sourceRevision"),G(source,"/revision")),
            Q("eq",G(required_body,"/faces"),G(V("original"),"/result/native/faces")),
            T(Q("eq",G(spec,"/surfaceCoverage",C("marked-face")),C("complete-authored-skin")),Both(
                Q("eq",G(required_body,"/faceMaterials",C([])),G(V("original"),"/result/native/faceMaterials",C([]))),
                Q("eq",G(required_body,"/materials",C([])),G(V("original"),"/result/native/materials",C([])))),C(True))),C(True),
            "E01-character-mark-cannot-substitute-a-receiver-or-new-mesh-for-the-owned-deformation")),
        ("markRead",{"op":"native.query","request":scoped_request(source,operation=C("get"),kind=C("objects"),
            id=G(spec,"/markingObject"),pointer=C("/payload"))}),
        ("sourceMark",At(Require(Both(G(V("markRead"),"/complete"),same(V("markRead")),
            Q("eq",Len(G(V("markRead"),"/records")),C(1))),G(V("markRead"),"/records"),
                "exact-read-only-K01-mark-and-palette-record"),C(0))),
        ("mark",G(V("sourceMark"),"/value")),
        ("material",Require(Both(Q("eq",G(V("sourceMark"),"/id"),G(spec,"/markingObject")),
            Q("eq",G(V("mark"),"/feature",G(V("sourceMark"),"/id")),feature),
            Q("eq",G(V("correspondence"),"/result/feature/id"),feature),
            Q("ne",G(V("mark"),"/paletteId"),C("")),Q("eq",Len(color),C(4)),Q("eq",Len(Filter(color,byte_channel)),C(4))),
            G(V("mark"),"/paletteId"),"source-owned-four-channel-character-palette")),
        ("anchors",Filter(G(V("posed"),"/result/anchors"),Both(Q("eq",G(V("item"),"/feature"),feature),
            Q("in",G(V("item"),"/source"),G(V("correspondence"),"/result/correspondences"))))),
        ("ownedAnchor",At(Require(Q("eq",Len(V("anchors")),C(1)),V("anchors"),
            "E01-consumes-one-actual-pinned-K01-anchor-not-its-own-latent-substitute"),C(0))),
        ("faceOrdinal",G(anchor,"/source/locator/triangle")),
        ("paintScope",G(V("mark"),"/paintScope")),
        ("signedFace",Require(Both(Q("eq",G(V("paintScope"),"/schema"),C("asterion.character-oriented-face-paint/1")),
            Q("eq",G(V("paintScope"),"/mesh"),source_mesh),Q("eq",G(V("paintScope"),"/triangle"),V("faceOrdinal")),
            Q("eq",G(V("paintScope"),"/feature"),feature),Q("eq",G(V("paintScope"),"/paletteId"),V("material"))),
            V("faceOrdinal"),"E01 cannot invent a painted footprint from a point-only K01 assertion")),
        ("originalTriangle",At(G(required_body,"/faces"),V("signedFace"))),
        ("positions",Map(V("originalTriangle"),At(G(required_body,"/vertices"),V("item")))),
    ],R(claim=R(source=R(namespace=G(source,"/namespace"),revision=G(source,"/revision")),feature=feature,mesh=source_mesh,
        material=V("material"),rgba=color,pose=G(anchor,"/position"),vertices=V("positions"),sourceAnatomicalSide=G(V("mark"),"/anatomicalSide"),
        originalCorrespondence=G(anchor,"/source"),firstFaceOrdinal=V("signedFace"),sourcePaintScope=V("paintScope"),receiverModified=C(False)),
        nativeSkin=T(Q("eq",G(spec,"/surfaceCoverage",C("marked-face")),C("complete-authored-skin")),
            R(faces=G(required_body,"/faces"),vertices=G(required_body,"/vertices"),
              faceMaterials=G(required_body,"/faceMaterials",C([])),materials=G(required_body,"/materials",C([]))),C(None))))
    pixel_round=L([("nearest",A("floor",V("v"))),("whole",G({"op":"rational","value":V("nearest")},"/numerator")),
        ("fraction",A("sub",V("v"),V("nearest")))],
        T(Either(Q("gt",V("fraction"),C(.5)),Both(Q("eq",V("fraction"),C(.5)),Q("ne",Z("rem",V("whole"),C(2)),C(0)))),
            Z("add",V("whole"),C(1)),V("whole")))
    base=V("claim")
    coordinate=V("coordinate")
    actual_match=Either(*[Q("eq",G(face,"/vertices"),List(*[At(G(base,"/vertices"),C((i+offset)%3)) for i in range(3)])) for offset in range(3)])
    # Palette colors authored as sRGB remain in that space. Standard
    # glTF base-color factors are linear; conversion here is for planar paint,
    # not a claim that the planar profile reproduces a full PBR shader.
    skin=V("skin")
    unit=Both(Q("ge",V("item"),C(0.)),Q("le",V("item"),C(1.)))
    linear=V("linear")
    srgb=T(Q("le",V("channel"),C(.0031308)),A("mul",C(12.92),V("channel")),
        A("sub",A("mul",C(1.055),A("pow",V("channel"),C(1/2.4))),C(.055)))
    input_material=V("row")
    source_color=L([
        ("srgb",G(input_material,"/baseColorSrgb",C(None))),
        ("nativeCanonical",G(input_material,"/baseColor",C(None))),
        ("nativeAlternate",G(input_material,"/base_color",C(None))),
        ("nativeLinear",T(Q("ne",V("nativeCanonical"),C(None)),V("nativeCanonical"),V("nativeAlternate"))),
        ("portableLinear",G(input_material,"/gltf/pbrMetallicRoughness/baseColorFactor",C(None))),
        ("linear",T(Q("ne",V("nativeLinear"),C(None)),V("nativeLinear"),V("portableLinear"))),
        ("supported",Require(Both(Q("ne",G(input_material,"/id",C("")),C("")),
            Either(Q("eq",V("nativeCanonical"),C(None)),Q("eq",V("nativeAlternate"),C(None)),
                Q("eq",V("nativeCanonical"),V("nativeAlternate"))),
            Either(Q("eq",V("nativeLinear"),C(None)),Q("eq",V("portableLinear"),C(None)),
                Q("eq",V("nativeLinear"),V("portableLinear"))),
            *[Q("eq",G(input_material,path,C(None)),C(None)) for path in (
                "/texture_rgba","/baseTexture","/nativeTexture","/gltf/pbrMetallicRoughness/baseColorTexture")],
            Q("eq",G(input_material,"/alphaMode",C("OPAQUE")),C("OPAQUE")),
            Q("eq",G(input_material,"/gltf/alphaMode",C("OPAQUE")),C("OPAQUE")),
            Either(Both(Q("ne",V("srgb"),C(None)),Q("eq",linear,C(None))),
                   Both(Q("eq",V("srgb"),C(None)),Q("ne",linear,C(None))))),C(True),
            "complete Character drawing requires source-owned opaque flat pigment, not an approximated unknown texture")),
        ("color",T(Q("ne",V("srgb"),C(None)),V("srgb"),linear)),
        ("color",Require(Both(Q("eq",Len(V("color")),C(4)),Q("eq",Len(Filter(V("color"),unit)),C(4)),
            Q("ge",G(V("color"),"/3"),C(1.))),V("color"),"complete Character skin face pigments must be bounded and opaque")),
    ],T(Q("ne",V("srgb"),C(None)),V("color"),
            Concat(Map(Range(C(0),C(3)),L([("channel",At(V("color"),V("item")))],srgb)),List(C(1.)))))
    def flat_palette(identity,color,role):
        return R(id=identity,bands=List(R(upper=C(1.),color=color,role=C(role))),
            ambient=C(1.),diffuse=C(0.),specular=C(0.),exponent=C(1.),rim=C(0.),rimExponent=C(1.),opacity=C(1.))
    complete_skin=L([
        ("materials",G(skin,"/materials")),("roster",G(skin,"/faceMaterials")),("faces",G(skin,"/faces")),
        ("bound",Require(Both(Q("gt",Len(V("materials")),C(0)),Q("eq",Len(V("roster")),Len(V("faces"))),
            Q("le",Z("add",V("paletteStart"),Len(V("materials"))),C(p["maximumMaterials"])),
            Q("le",Z("add",V("ordinaryFaces"),Len(V("faces"))),C(p["maximumPatches"]*p.get("radialSamples",3)*p.get("longitudinalSamples",2)*2)),
            Q("le",Len(G(skin,"/vertices")),Z("mul",Len(V("faces")),C(3))),
            Q("eq",Len(Filter(V("roster"),Both(Q("ge",V("item"),C(0)),Q("lt",V("item"),Len(V("materials")))))),Len(V("faces")))),
            C(True),"actual posed Character face/material roster bounded for ordinary E01")),
        ("pigments",Map(V("materials"),flat_palette(G(V("row"),"/id"),source_color,"owned-character-skin"),"row")),
        ("semantics",Map(Range(C(0),Len(V("faces"))),L([
            ("sourceIndex",At(V("roster"),V("item"))),
            ("isMark",Q("eq",V("item"),G(base,"/firstFaceOrdinal"))),
        ],T(V("isMark"),V("markSemantics"),R(role=C("owned-character-skin"),feature=C(None),
            material=G(At(V("materials"),V("sourceIndex")),"/id"),materialIndex=Z("add",V("paletteStart"),V("sourceIndex")),
            opacity=C(1.),occludes=C(True)))))),
    ],R(vertices=G(skin,"/vertices"),faces=V("faces"),semantics=V("semantics"),pigments=V("pigments"),
        markedIndex=G(base,"/firstFaceOrdinal"),scope=C("complete-authored-skin")))
    # The complete path uses the same posed mesh vertex and triangle arrays
    # for the skin, the anchor and visibility; the minimal path uses only the
    # separately authorized marked original face.
    mounted=L([
        ("coverage",Require(Q("in",G(spec,"/surfaceCoverage",C("marked-face")),C(["marked-face","complete-authored-skin"])),
            G(spec,"/surfaceCoverage",C("marked-face")),"recognized Character drawing coverage")),
        ("source",Call(op("authority"),V("spec"),native)),("claim",G(V("source"),"/claim")),("skin",G(V("source"),"/nativeSkin")),
        ("partId",Concat(C("owned-character-mark/"),G(base,"/feature"))),
        ("materialIndex",Len(G(native,"/materials"))),("paletteStart",Z("add",V("materialIndex"),C(1))),
        ("ordinaryFaces",Fold(G(native,"/parts"),C(0),Z("add",V("acc"),Len(G(V("item"),"/faces"))))),
        ("pigment",Map(G(base,"/rgba"),A("div",V("item"),C(255.)))),
        ("capacity",Require(Both(Q("lt",V("materialIndex"),C(p["maximumMaterials"])),
            Q("lt",Len(G(native,"/parts")),C(p["maximumPatches"])),
            Q("eq",Len(Filter(G(native,"/parts"),Q("eq",G(V("item"),"/id"),V("partId")))),C(0))),
            C(True),"actual-character-painted-face-must-fit-the-owned-E01-scene-capacity")),
        ("material",flat_palette(G(base,"/material"),V("pigment"),"owned-character-palette")),
        ("markSemantics",R(role=C("owned-character-mark"),feature=G(base,"/feature"),material=G(base,"/material"),
            materialIndex=V("materialIndex"),opacity=C(1.),occludes=Q("eq",G(V("pigment"),"/3"),C(1.)))),
        ("surface",T(Q("eq",V("coverage"),C("complete-authored-skin")),complete_skin,
            R(vertices=G(base,"/vertices"),faces=C([[0,1,2]]),semantics=List(V("markSemantics")),pigments=C([]),
                markedIndex=C(0),scope=V("coverage")))),
        ("part",R(id=V("partId"),role=T(Q("eq",V("coverage"),C("marked-face")),C("owned-character-mark"),C("owned-character-skin")),
            feature=T(Q("eq",V("coverage"),C("marked-face")),G(base,"/feature"),C(None)),vertices=G(V("surface"),"/vertices"),
            faces=G(V("surface"),"/faces"),faceSemantics=G(V("surface"),"/semantics"),originalSource=G(base,"/source"))),
    ],R(native=Merge(native,R(parts=Concat(G(native,"/parts"),List(V("part"))),
        materials=Concat(G(native,"/materials"),List(V("material")),G(V("surface"),"/pigments")))),
        claim=Merge(base,R(mountedPart=V("partId"),mountedFace=G(V("surface"),"/markedIndex"),renderedSurfaceCoverage=G(V("surface"),"/scope")))))
    raster_pixels=L([
        ("image",invoke("drawing_pixel_decode",R(bytes=G(V("encoded"),"/bytes"),points=V("coordinates")))),
        ("matches",Require(Both(Q("eq",G(V("image"),"/sourceSha256"),G(V("encoded"),"/sha256")),
            Q("eq",G(V("image"),"/width"),G(native,"/width")),Q("eq",G(V("image"),"/height"),G(native,"/height")),
            Q("eq",Map(G(V("image"),"/samples"),G(V("item"),"/point")),V("coordinates"))),C(True),
            "E01-only-observes-the-actual-encoded-drawing-and-native-frame")),
    ],Map(G(V("image"),"/samples"),G(V("item"),"/rgba")))
    rest=V("triangles")
    included=V("submitted")
    row=V("region")
    # Plane clipping names each projected fragment by {source: full native
    # face ID, piece: ordinal}. Binding the full wrapped ID to the original
    # native face would leave every region in the counterfactual.
    selected=Both(Q("eq",G(row,"/feature",C(None)),G(base,"/feature")),Q("eq",G(row,"/material",C(None)),G(base,"/material")),
        Q("in",G(row,"/sourceFace/source",C(None)),included))
    term=lambda name,*args:Call("drawing.paint."+name,*args)
    viewport=List(C([1.,0.,0.]),List(C(-1.),C(0.),G(native,"/width")),
        C([0.,1.,0.]),List(C(0.),C(-1.),G(native,"/height")))
    clip=lambda polygon:Fold(viewport,polygon,term("clip",V("acc"),V("item"),C(1.)))
    area=lambda value:G({"op":"numeric.sum","values":Map(value,term("area",V("item")))},"/value")
    min_area=C(p.get("minimumProjectedArea",1e-8))
    max_probes=C(min(64,p.get("maximumVisiblePieces",64)))
    direct_clip=Map(V("projectedFaces"),clip(G(V("item"),"/polygon")))
    actual_visible=Filter(Map(V("sourceRegions"),L([("points",clip(G(V("item"),"/points")))],
        R(points=V("points"),frontCount=G(V("item"),"/frontCount",C(0)),area=term("area",V("points"))))),
        Q("gt",G(V("item"),"/area"),min_area))
    coverage=L([
        ("triangles",term("faces",native)),
        ("faces",Filter(rest,Both(Q("eq",G(face,"/original/part"),G(base,"/mountedPart")),
            Q("eq",G(face,"/original/face"),G(base,"/mountedFace")),Q("eq",G(face,"/feature"),G(base,"/feature")),
            Q("eq",G(face,"/material"),G(base,"/material")),actual_match),"face")),
        ("face",At(Require(Q("eq",Len(V("faces")),C(1)),V("faces"),
            "E01 mark must retain its exact original posed triangle and material"),C(0))),
        ("submitted",List(G(face,"/id"))),
        ("projectedFaces",term("project-world-face",face,G(native,"/camera"))),
        ("numerator",area(Map(V("projectedFaces"),G(V("item"),"/polygon")))),
        ("inRaster",area(direct_clip)),
        ("sourceRegions",Filter(G(native,"/regions"),selected,"region")),
        ("fragments",actual_visible),
        ("visible",area(Map(V("fragments"),G(V("item"),"/points")))),
        ("someBehindDepth",Q("ne",Len(Filter(G(base,"/vertices"),L([
            ("z",Call("drawing.projective.depth",G(native,"/camera"),V("item")))],
            Both(Q("ge",V("z"),G(native,"/camera/near")),Q("le",V("z"),G(native,"/camera/far")))))),C(3))),
        ("otherwiseMixed",Q("gt",Len(Filter(V("fragments"),Q("gt",G(V("item"),"/frontCount"),C(0)))),C(0))),
    ],R(sourceFace=G(face,"/id"),projectedArea=V("numerator"),inRasterArea=V("inRaster"),visibleArea=V("visible"),
        fragments=V("fragments"),clippedByDepth=V("someBehindDepth"),partiallyCovered=Either(V("otherwiseMixed"),V("someBehindDepth"),
            Q("gt",A("sub",V("numerator"),V("visible")),A("max",min_area,A("mul",C(1e-12),V("numerator")))))))
    span=V("coverage")
    polygon=G(V("fragment"),"/points")
    center=Call("style.scale",Fold(polygon,C([0.,0.]),Call("style.add",V("acc"),V("item"))),
        A("div",C(1.),Len(polygon)))
    center_probe=Map(G(span,"/fragments"),center,"fragment")
    in_raster=Both(Q("ge",G(coordinate,"/0"),C(0)),Q("lt",G(coordinate,"/0"),G(native,"/width")),
        Q("ge",G(coordinate,"/1"),C(0)),Q("lt",G(coordinate,"/1"),G(native,"/height")))
    wrong=R(confirmed=C(False),pixel=C(None),rgba=C(None),without=C(None))
    pixel_trial=L([
        ("coordinate",At(V("coordinates"),V("index"))),
        ("actual",At(V("sourceSamples"),V("index"))),
        ("counterfactual",At(V("withoutSamples"),V("index"))),
    ],R(confirmed=Both(Q("ne",V("actual"),V("counterfactual")),
        Either(Q("eq",V("actual"),G(base,"/rgba")),G(span,"/partiallyCovered"),Q("lt",G(base,"/rgba/3"),C(255)))),
        pixel=coordinate,rgba=V("actual"),without=V("counterfactual")))
    visible=L([
        ("submitted",List(G(span,"/sourceFace"))),
        ("regions",G(native,"/regions")),
        ("remaining",Filter(V("regions"),Q("eq",selected,C(False)),"region")),
        ("removed",Require(Q("lt",Len(V("remaining")),Len(V("regions"))),V("remaining"),
            "visible-K01-marker-must-be-an-actual-owned-planar-geometry-contribution")),
        ("control",invoke("drawing_export",R(media=Merge(native,R(regions=V("removed")))))),
        ("points",Concat(T(Q("eq",V("point"),C(None)),C([]),List(V("point"))),center_probe)),
        ("probes",Map(Range(C(0),T(Q("le",Len(V("points")),max_probes),Len(V("points")),max_probes)),
            At(V("points"),V("item")))),
        ("coordinates",Require(Q("gt",Len(Filter(Map(V("probes"),Map(V("probe"),Call(op("integer-pixel"),V("item")),"probe")),
            in_raster,"coordinate")),C(0)),
            {"op":"unique","value":Filter(Map(V("probes"),Map(V("probe"),Call(op("integer-pixel"),V("item")),"probe")),
                in_raster,"coordinate")},"visible Character fragment has no bounded interior sample in the actual raster")),
        ("sourceSamples",Call(op("read-pixels"),native,V("encoded"),V("coordinates"))),
        ("withoutSamples",Call(op("read-pixels"),native,V("control"),V("coordinates"))),
        ("proof",Fold(Range(C(0),Len(V("coordinates"))),wrong,T(G(V("acc"),"/confirmed"),V("acc"),pixel_trial),"index")),
    ],Require(G(V("proof"),"/confirmed"),Merge(base,R(
        visibility=T(G(span,"/partiallyCovered"),C("partially-visible"),C("visible")),
        pixel=G(V("proof"),"/pixel"),rgba=G(V("proof"),"/rgba"),withoutOwnedFragment=G(V("proof"),"/without"),
        independentlyDecodedPngSha256=G(V("encoded"),"/sha256"),sameBuffersUsedForFeatureAndSkin=C(True),
        physicallyObservedProjectedArea=G(span,"/projectedArea"),inRasterArea=G(span,"/inRasterArea"),
        unoccludedPaintArea=G(span,"/visibleArea"))),
        "actual-E01-pixel-must-come-from-the-bound-original-character-feature"))
    observed=L([
        ("depth",Call("drawing.projective.depth",G(native,"/camera"),G(base,"/pose"))),
        ("inDepth",Both(Q("ge",V("depth"),G(native,"/camera/near")),Q("le",V("depth"),G(native,"/camera/far")))),
        ("projected",T(V("inDepth"),G(Call("drawing.projective.project",G(native,"/camera"),G(base,"/pose")),"/point"),C(None))),
        ("coverage",Call(op("coverage"),base,native)),
    ],T(Q("gt",G(span,"/visibleArea"),min_area),
        Call(op("painted"),base,native,V("projected"),V("encoded"),span),
        Merge(base,R(visibility=C("occluded"),pixel=C(None),physicallyObservedProjectedArea=G(span,"/projectedArea"),
            inRasterArea=G(span,"/inRasterArea"),unoccludedPaintArea=G(span,"/visibleArea"),
            occlusionCause=T(Q("le",G(span,"/projectedArea"),min_area),C("camera-depth-plane"),
                T(Q("le",G(span,"/inRasterArea"),min_area),C("outside-frame"),C("owned-geometric-or-planar-occluder")))))))
    return {
        op("authority"):{"parameters":["spec","native"],"body":provenance},
        op("integer-pixel"):{"parameters":["v"],"body":pixel_round},
        op("read-pixels"):{"parameters":["native","encoded","coordinates"],"body":raster_pixels},
        op("coverage"):{"parameters":["claim","native"],"body":coverage},
        op("painted"):{"parameters":["claim","native","point","encoded","coverage"],"body":visible},
        op("mount"):{"parameters":["spec","native"],"body":mounted},
        op("observe"):{"parameters":["claim","native","encoded"],"body":observed},
    }
