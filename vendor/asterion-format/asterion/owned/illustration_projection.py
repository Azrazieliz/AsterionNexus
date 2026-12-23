"""Owned planar visibility, pigment and contour construction from native parts.

Projected triangles are an explicitly bounded approximation to independently
retained profile surfaces. Occlusion subtracts actual convex front-depth
halfspaces; painter ordering never substitutes for the geometric comparison.
Independent planar artwork is composed afterwards in its authored order.
"""
from __future__ import annotations

from ..knowledge_providers import C,V,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range
from ..knowledge_style import compile_contours,compile_stroke,compile_selection


def projection_functions(functions,profile):
    p=profile
    call=lambda name,*args:Call("drawing.paint."+name,*args)
    define=lambda name,args,body:functions.update({"drawing.paint."+name:{"parameters":args,"body":body}})
    dot=lambda a,b:Call("style.dot",a,b)
    sub=lambda a,b:Call("style.sub",a,b)
    add=lambda a,b:Call("style.add",a,b)
    scale=lambda a,b:Call("style.scale",a,b)
    lerp=lambda a,b,t:add(a,scale(sub(b,a),t))
    total=lambda values:G({"op":"numeric.sum","values":values},"/value")
    define("cross2",["a","b"],A("sub",A("mul",At(V("a"),C(0)),At(V("b"),C(1))),A("mul",At(V("a"),C(1)),At(V("b"),C(0)))))
    define("plane-value",["plane","point"],A("add",At(V("plane"),C(2)),A("mul",At(V("plane"),C(0)),At(V("point"),C(0))),A("mul",At(V("plane"),C(1)),At(V("point"),C(1)))))
    segment=L([("a",At(V("polygon"),V("index"))),("b",At(V("polygon"),Z("rem",Z("add",V("index"),C(1)),Len(V("polygon"))))),
        ("qa",A("mul",V("sign"),call("plane-value",V("plane"),V("a")))),("qb",A("mul",V("sign"),call("plane-value",V("plane"),V("b"))))],
        Concat(V("acc"),T(Q("ge",V("qa"),C(0.)),List(V("a")),C([])),
            T(Q("lt",A("mul",V("qa"),V("qb")),C(0.)),List(lerp(V("a"),V("b"),A("div",V("qa"),A("sub",V("qa"),V("qb"))))),C([]))))
    define("clip",["polygon","plane","sign"],Fold(Range(C(0),Len(V("polygon"))),C([]),segment,"index"))
    define("area",["polygon"],T(Q("lt",Len(V("polygon")),C(3)),C(0.),A("mul",C(.5),A("abs",total(Map(Range(C(0),Len(V("polygon"))),
        call("cross2",At(V("polygon"),V("item")),At(V("polygon"),Z("rem",Z("add",V("item"),C(1)),Len(V("polygon")))))))))))
    subtract_step=L([("inside",call("clip",G(V("acc"),"/inside"),V("plane"),C(1.))),
        ("outside",call("clip",G(V("acc"),"/inside"),V("plane"),C(-1.)))],
        R(inside=V("inside"),pieces=Concat(G(V("acc"),"/pieces"),T(Q("gt",call("area",V("outside")),C(p["minimumProjectedArea"])),List(V("outside")),C([])))))
    define("subtract",["polygon","planes"],G(Fold(V("planes"),R(inside=V("polygon"),pieces=C([])),subtract_step,"plane"),"/pieces"))
    face=L([("indices",At(G(V("part"),"/faces"),V("index"))),("vertices",Map(V("indices"),At(G(V("part"),"/vertices"),V("item")))),
        ("normal",Call("style.unit",Call("style.cross",sub(At(V("vertices"),C(1)),At(V("vertices"),C(0))),sub(At(V("vertices"),C(2)),At(V("vertices"),C(0))))))],
        R(id=R(part=G(V("part"),"/id"),face=V("index")),original=R(part=G(V("part"),"/id"),face=V("index")),
            vertices=V("vertices"),normal=V("normal"),
            role=G(At(G(V("part"),"/faceSemantics"),V("index")),"/role",G(V("part"),"/role")),
            feature=G(At(G(V("part"),"/faceSemantics"),V("index")),"/feature",G(V("part"),"/feature")),
            material=G(At(G(V("part"),"/faceSemantics"),V("index")),"/material"),
            materialIndex=G(At(G(V("part"),"/faceSemantics"),V("index")),"/materialIndex"),
            opacity=G(At(G(V("part"),"/faceSemantics"),V("index")),"/opacity"),occludes=G(At(G(V("part"),"/faceSemantics"),V("index")),"/occludes")))
    define("faces",["native"],Fold(G(V("native"),"/parts"),C([]),Concat(V("acc"),Map(Range(C(0),Len(G(V("part"),"/faces"))),face,"index")),"part"))
    projected=Map(G(V("face"),"/vertices"),Call("drawing.projective.project",V("camera"),V("item")))
    # 1/z is affine across a projected planar triangle; orthographic depth is
    # affine directly. This is the actual front-depth predicate over a region.
    plane=L([("matrix",Map(V("points"),Concat(V("item"),C([1.])))),("right",Map(V("projected"),
        T(Q("eq",G(V("camera"),"/projection"),C("perspective")),A("div",C(1.),G(V("item"),"/depth")),A("neg",G(V("item"),"/depth")))))],
        {"op":"linear.solve","matrix":V("matrix"),"right":V("right"),"pivotTolerance":p["projectionTolerance"]})
    # Bounds are computed once for the real projected polygon. Cut only
    # geometrically disjoint candidate pairs before doing exact plane clipping.
    # Touching boundaries are retained, as are all translucent overlaps.
    def extent(axis):
        return [Fold(V("polygon"),At(At(V("polygon"),C(0)),C(axis)),
                     A(op,V("acc"),At(V("item"),C(axis)))) for op in ("min","max")]
    define("bounds",["polygon"],List(*extent(0),*extent(1)))
    define("project-face",["face","camera"],L([("projected",projected),("points",Map(V("projected"),G(V("item"),"/point")))],
        T(Q("le",call("area",V("points")),C(p["minimumProjectedArea"])),C(None),Merge(V("face"),R(polygon=V("points"),screenBounds=call("bounds",V("points")),depthPlane=plane,projected=V("projected"),
            depthDomain=T(Q("eq",G(V("camera"),"/projection"),C("perspective")),C("inverse-depth"),C("orthographic-depth")))))))
    define("project-world-face",["face","camera"],Filter(Map(Call("drawing.projective.clip-face",V("camera"),V("face")),
        call("project-face",V("item"),V("camera"))),Q("ne",V("item"),C(None))))
    edge_plane=L([("a",At(G(V("occluder"),"/polygon"),V("i"))),("b",At(G(V("occluder"),"/polygon"),Z("rem",Z("add",V("i"),C(1)),C(3)))),
        ("edge",sub(V("b"),V("a"))),("direction",T(Q("gt",call("cross2",sub(G(V("occluder"),"/polygon/1"),G(V("occluder"),"/polygon/0")),
            sub(G(V("occluder"),"/polygon/2"),G(V("occluder"),"/polygon/0"))),C(0.)),C(1.),C(-1.)))],
        scale(List(A("neg",At(V("edge"),C(1))),At(V("edge"),C(0)),
            A("sub",A("mul",At(V("edge"),C(1)),At(V("a"),C(0))),A("mul",At(V("edge"),C(0)),At(V("a"),C(1))))),V("direction")))
    front_plane=L([("difference",sub(G(V("occluder"),"/depthPlane"),G(V("face"),"/depthPlane")))],
        List(At(V("difference"),C(0)),At(V("difference"),C(1)),A("sub",At(V("difference"),C(2)),
            T(Q("eq",G(V("face"),"/depthDomain",C("inverse-depth")),C("inverse-depth")),C(p["inverseDepthTolerance"]),C(p["orthographicDepthTolerance"])))))
    define("occlusion-planes",["face","occluder"],Concat(Map(C([0,1,2]),edge_plane,"i"),List(front_plane)))
    split=L([("outside",call("subtract",G(V("piece"),"/polygon"),V("planes"))),
        ("inside",Fold(V("planes"),G(V("piece"),"/polygon"),call("clip",V("acc"),V("item"),C(1.))))],
        Concat(Map(V("outside"),R(polygon=V("item"),frontCount=G(V("piece"),"/frontCount"))),
            T(Both({"op":"not","value":G(V("occluder"),"/occludes",C(True))},Q("gt",call("area",V("inside")),C(p["minimumProjectedArea"]))),
                List(R(polygon=V("inside"),frontCount=Z("add",G(V("piece"),"/frontCount"),C(1)))),C([]))))
    visible_step=L([("planes",call("occlusion-planes",V("face"),V("occluder"))),
        ("pieces",Fold(V("pieces"),C([]),Concat(V("acc"),split),"piece"))],
        Require(Q("le",Len(V("pieces")),C(p["maximumVisiblePieces"])),V("pieces"),"actual-planar-visibility-needs-a-larger-explicit-piece-budget"))
    overlap=L([("other",G(V("item"),"/screenBounds",call("bounds",G(V("item"),"/polygon"))))],
        Both(*(Q("le",At(left,C(i)),At(right,C(i+1)))
               for i in (0,2) for left,right in ((V("bounds"),V("other")),(V("other"),V("bounds"))))))
    define("partition",["face","faces"],L([
        ("bounds",G(V("face"),"/screenBounds",call("bounds",G(V("face"),"/polygon"))))],
        Fold(Filter(V("faces"),Both(Q("ne",G(V("item"),"/id"),G(V("face"),"/id")),
            Q("gt",G(V("item"),"/opacity",C(1.)),C(0.)),overlap)),
            List(R(polygon=G(V("face"),"/polygon"),frontCount=C(0))),visible_step,"occluder","pieces")))
    define("visible",["face","faces"],Map(call("partition",V("face"),V("faces")),G(V("item"),"/polygon")))
    center=scale(Fold(G(V("face"),"/vertices"),C([0.,0.,0.]),add(V("acc"),V("item"))),C(1/3))
    # Light blockers are tested against the actual retained triangle set; no
    # painted darkness or a material name counts as a cast-shadow test.
    contribution=L([("offset",sub(G(V("light"),"/position"),V("center"))),("distanceSquared",dot(V("offset"),V("offset"))),
        ("direction",Call("style.unit",V("offset"))),("diffuse",A("max",C(0.),dot(V("normal"),V("direction")))),
        ("half",add(V("direction"),V("view"))),("half",T(Q("gt",dot(V("half"),V("half")),C(0.)),Call("style.unit",V("half")),C([0.,0.,0.]))),
        ("specular",A("pow",A("max",C(0.),dot(V("normal"),V("half"))),G(V("material"),"/exponent"))),
        ("ray",R(origin=V("center"),direction=V("offset"),minimum=C(p["projectionTolerance"]),maximum=C(1.),exclude=List(G(V("face"),"/original")))),
        ("occlusion",T(G(V("light"),"/castsShadow"),At({"op":"geometry.ray-query","triangles":Map(V("worldFaces"),R(id=G(V("item"),"/original"),vertices=G(V("item"),"/vertices"))),"rays":List(V("ray"))},C(0)),C(None))),
        ("exposure",T(Q("eq",V("occlusion"),C(None)),A("mul",A("div",G(V("light"),"/intensity"),V("distanceSquared")),dot(G(V("light"),"/color"),C([.2126,.7152,.0722])),
            A("add",A("mul",G(V("material"),"/diffuse"),V("diffuse")),A("mul",G(V("material"),"/specular"),V("specular")))),C(0.)))],
        R(exposure=V("exposure"),color=G(V("light"),"/color"),shadow=V("occlusion"),source=V("light")))
    define("illumination",["face","native","worldFaces"],L([("center",center),("material",At(G(V("native"),"/materials"),G(V("face"),"/materialIndex"))),
        ("view",T(Q("eq",G(V("native"),"/camera/projection"),C("perspective")),Call("style.unit",sub(G(V("native"),"/camera/origin"),V("center"))),scale(G(V("native"),"/camera/forward"),C(-1.)))),
        ("normal",T(Q("lt",dot(G(V("face"),"/normal"),V("view")),C(0.)),scale(G(V("face"),"/normal"),C(-1.)),G(V("face"),"/normal"))),
        ("lights",Map(G(V("native"),"/lights"),contribution,"light")),
        ("rim",A("mul",G(V("material"),"/rim"),A("pow",A("max",C(0.),A("sub",C(1.),dot(V("normal"),V("view")))),G(V("material"),"/rimExponent")))),
        ("exposure",A("add",G(V("material"),"/ambient"),V("rim"),total(Map(V("lights"),G(V("item"),"/exposure"))))),
        ("bands",Filter(G(V("material"),"/bands"),Q("ge",G(V("item"),"/upper"),V("exposure")))),
        ("band",T(Q("gt",Len(V("bands")),C(0)),At(V("bands"),C(0)),At(G(V("material"),"/bands"),Z("sub",Len(G(V("material"),"/bands")),C(1)))))],
        R(color=G(V("band"),"/color"),paletteRole=G(V("band"),"/role"),illumination=V("exposure"),lights=V("lights"),opacity=G(V("material"),"/opacity"))))
    region=L([("pieces",call("partition",V("face"),V("faces"))),("paint",call("illumination",V("face"),V("native"),V("worldFaces")))],
        Map(V("pieces"),Merge(V("paint"),R(id=R(source=G(V("face"),"/id"),piece=V("index")),role=G(V("face"),"/role"),feature=G(V("face"),"/feature"),
            material=G(V("face"),"/material"),points=G(V("item"),"/polygon"),frontCount=G(V("item"),"/frontCount"),closed=C(True),fill=G(V("paint"),"/color"),sourceFace=G(V("face"),"/id"),
            depthPlane=G(V("face"),"/depthPlane"),visible=C(True),included=C(True)))))
    define("face-regions",["native","worldFaces","faces","face"],region)
    define("regions",["native"],L([("worldFaces",call("faces",V("native"))),
        ("clipped",Fold(V("worldFaces"),C([]),Concat(V("acc"),Call("drawing.projective.clip-face",G(V("native"),"/camera"),V("item"))))),
        ("faces",Filter(Map(V("clipped"),call("project-face",V("item"),G(V("native"),"/camera"))),Q("ne",V("item"),C(None))))],
        {"op":"sort","order":"numeric","value":Fold(V("faces"),C([]),Concat(V("acc"),region),"face"),"key":A("neg",G(V("item"),"/frontCount"))}))
    visibility_row=L([("point",Call("drawing.anchor",G(V("check"),"/anchor"),G(V("native"),"/joints"),
        G(V("native"),"/nativeConstruction/parameters"),G(V("native"),"/nativeConstruction/state"))),
        ("depth",Call("drawing.projective.depth",G(V("native"),"/camera"),V("point"))),
        ("inDepth",Both(Q("ge",V("depth"),G(V("native"),"/camera/near")),Q("le",V("depth"),G(V("native"),"/camera/far")))),
        ("projected",T(V("inDepth"),Call("drawing.projective.project",G(V("native"),"/camera"),V("point")),C(None))),
        ("inView",T(V("inDepth"),Both(Q("ge",G(V("projected"),"/point/0"),C(0.)),Q("lt",G(V("projected"),"/point/0"),G(V("native"),"/width")),
            Q("ge",G(V("projected"),"/point/1"),C(0.)),Q("lt",G(V("projected"),"/point/1"),G(V("native"),"/height"))),C(False))),
        ("origin",T(Q("eq",G(V("native"),"/camera/projection"),C("perspective")),G(V("native"),"/camera/origin"),
            sub(V("point"),scale(G(V("native"),"/camera/forward"),A("sub",V("depth"),G(V("native"),"/camera/near")))))),
        ("hit",T(V("inView"),At({"op":"geometry.ray-query","triangles":V("triangles"),"rays":List(R(origin=V("origin"),direction=sub(V("point"),V("origin")),
            minimum=C(0.),maximum=C(1.-p["projectionTolerance"]),exclude=C([])))},C(0)),C(None))),
        ("visible",Both(V("inView"),Q("eq",V("hit"),C(None))))],
        R(id=G(V("check"),"/id"),required=G(V("check"),"/visible"),observedGeometricVisibility=V("visible"),sourceAnchor=G(V("check"),"/anchor"),
            projected=V("projected"),occluder=V("hit"),authority=G(V("check"),"/authority"),scope=G(V("check"),"/scope"),
            satisfied=Q("eq",V("visible"),G(V("check"),"/visible")),finalPixelEvidence=C("requires-independent-decoded-output-inspection")))
    define("visibility",["native","checks"],Require(Q("le",Len(V("checks")),C(p["maximumConstraints"])),L([
        ("triangles",Map(call("faces",V("native")),R(id=G(V("item"),"/original"),vertices=G(V("item"),"/vertices")))),
        ("rows",Map(V("checks"),visibility_row,"check"))],R(rows=V("rows"),accepted=Q("eq",Len(Filter(V("rows"),G(V("item"),"/satisfied"))),Len(V("rows"))))),
        "actual-geometric-visibility-inspection-bound"))
    default=p["defaultStyle"]
    from .illustration_curves import curve_functions
    curve_functions(functions,p)
    # These are E01-owned intrinsic operators with their own actual acquired
    # parameters. Reusing the algebra introduces no dependency on a K04 file.
    contour=compile_contours(default["contours"],"intrinsic-anime-contours",functions)
    styled=L([("native",V("native")),("native",contour)],Call("drawing.curve.fit",V("native")))
    define("select",["native"],compile_selection(default["selection"],"intrinsic-anime-selection") if default.get("selection") else V("native"))
    if default.get("selection"):
        styled=L([("native",styled)],call("select",V("native")))
    styled=L([("native",styled)],compile_stroke(default["stroke"],"intrinsic-anime-stroke",functions))
    define("finish",["native"],L([("native",Merge(V("native"),R(regions=call("regions",V("native"))))),("native",styled)],V("native")))
