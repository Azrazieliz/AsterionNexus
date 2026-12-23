"""Exact prototype-to-curve correspondence for K06's existing owned retarget op."""
from ..knowledge_providers import (
    A,At,Both,C,Call,Concat,Either,Filter,Fold,G,L,Len,List,Map,Obj,Q,R,Range,Require,T,V,Z,
)
from .production_native import scoped_request


def vector_retarget_functions():
    f={}
    define=lambda name,parameters,body:f.update({"vector.motion."+name:{"parameters":parameters,"body":body}})
    field=V("field");clip=V("clip");source=V("source");pin=V("pin");layer=V("layer")
    driver=G(field,"/nativeDriver");role=G(field,"/target")
    def read(identity):
        return {"op":"native.query","request":scoped_request(clip,operation=C("get"),kind=C("objects"),id=identity,limit=C(1))}
    def one(reply):
        return At(Require(Both(G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1)),
                Q("eq",G(reply,"/namespace"),G(pin,"/namespace")),Q("eq",G(reply,"/revision"),G(pin,"/revision"))),
            G(reply,"/records"),"one-actual-authorized-K06-prototype-or-profile"),C(0))
    digest=lambda domain,value:{"op":"digest","domain":domain,"value":value}
    pos=lambda i:R(kind=C("point"),index=i)
    scalar=Q("eq",G(driver,"/retarget/valueKind"),C("scalar"))
    geometry=V("geometry")
    locators=G(V("chart"),"/locators",C(None))
    def vector(curve, anchors, name):
        locator=G(anchors,"/"+name)
        command=At(G(curve,"/commands"),G(locator,"/command"))
        return At(command,G(locator,"/coordinate"))
    def anchors(curve, descriptors):
        return R(root=vector(curve,descriptors,"attachment"),tip=vector(curve,descriptors,"distal"),
            locators=descriptors,curve=G(curve,"/id",C(None)))
    whole=Either(Q("eq",G(layer,"/id"),role),Q("eq",G(layer,"/role",C(None)),role))
    all_curves=Concat(G(layer,"/regions",C([])),G(layer,"/paths",C([])))
    targeted=V("targeted")
    legacy=G(layer,"/motionAnchors",C(None))
    first=At(all_curves,C(0))
    admitted_legacy=Both(Q("ne",legacy,C(None)),Q("in",first,targeted))
    independent=Map(Filter(targeted,Q("ne",G(V("item"),"/motionAnchors",C(None)),C(None))),
        anchors(V("item"),G(V("item"),"/motionAnchors")))
    explicit=V("explicit")
    original_chart=T(Both(whole,admitted_legacy),anchors(first,legacy),
        L([("explicit",independent)],T(Q("gt",Len(explicit),C(0)),Require(
            Q("eq",Len({"op":"unique","value":Map(explicit,List(G(V("item"),"/root"),G(V("item"),"/tip")))}),C(1)),
            At(explicit,C(0)),"actual-receiving-curves-have-conflicting-signed-attachment-charts"),
            T(admitted_legacy,anchors(first,legacy),C(None)))))
    shape=L([("targeted",Call("vector.motion.curves",layer,role)),("geometry",At(targeted,C(0))),
        ("originalChart",T(scalar,C(None),original_chart)),
        ("chart",T(scalar,C(None),Require(Q("ne",V("originalChart"),C(None)),V("originalChart"),
            "a-retargeted-K06-displacement-needs-true-signed-E01-attachment-and-distal-command-anchors"))),
        ("root",T(scalar,G(At(G(geometry,"/commands"),C(0)),"/point"),G(V("chart"),"/root"))),
    ],R(layer=G(layer,"/id"),root=V("root"),tip=T(scalar,V("root"),G(V("chart"),"/tip")),
        locators=locators,curve=G(V("chart"),"/curve",C(None))))
    define("retarget-shape",["layer","field"],shape)
    def leaf(field,index):
        return At(V(field),C(index))

    source_points=G(V("prototype"),"/points",G(V("prototype"),"/vertices",C([])))
    explicit=G(V("prototype"),"/anchors",C([]))
    source_anchors=T(Q("eq",Len(explicit),C(2)),explicit,
        Require(Q("eq",Len(source_points),C(2)),C([0,1]),"actual-signed-K06-prototype-must-have-two-explicit-chart-anchors"))
    measured_axis=Require(Q("gt",V("size"),C(0.)),Map(V("delta"),A("div",V("item"),V("size"))),
        "actual-nondegenerate-signed-receiving-vector-frame")
    vector_scope=Both(Q("eq",G(driver,"/retarget/valueKind"),C("offset")),
        Q("eq",G(field,"/units"),C("px")),Q("eq",G(V("prototype"),"/units"),C("px")),
        Q("ne",At(V("anchors"),C(0)),At(V("anchors"),C(1))))
    compatible=Both(Q("eq",G(V("prototype"),"/role"),role),
        Q("eq",G(V("prototype"),"/frame"),G(field,"/frame")),
        T(scalar,T(Q("eq",G(field,"/effect"),C("pigment")),
            Q("in",G(field,"/units"),C(["linear-rgb","srgb-unit"])),
            Q("in",G(field,"/units"),C(["1","ratio","unit","unitless","opacity","coverage","normalized","normalized-opacity","opacity-factor"]))),
            vector_scope))
    supports=V("supports");canonical=At(supports,C(0))
    same_chart=Q("eq",Len({"op":"unique","value":Map(supports,
        List(G(V("item"),"/root"),G(V("item"),"/tip")))}),C(1))
    layers=Map(supports,G(V("item"),"/layer"))
    evidence=R(source=V("sourcePin"),layers=layers,targetRole=role,curveCharts=supports,
        sourcePrototype=V("prototypeID"),authority=C("signed-vector-curves-and-signed-Motion-prototype"))
    mapped=R(driver=G(field,"/id"),key=digest("E04-direct-vector-Motion-chart/v1",R(layers=layers,
        source=V("sourcePin"),driver=G(field,"/id"))),role=role,prototype=V("prototypeID"),
        units=G(field,"/units"),scalar=scalar,points=T(scalar,List(V("root")),List(V("root"),V("tip"))),
        anchors=V("anchors"),basis=List(V("axis"),List(A("neg",leaf("axis",1)),leaf("axis",0))),nativeEvidence=evidence)
    candidates=Call("vector.motion.layers",source,field)
    restriction=V("selectedLayers")
    restricted=T(Q("eq",restriction,C(None)),candidates,Require(
        Q("eq",Len(Filter(candidates,Q("in",G(V("item"),"/id"),restriction))),Len(restriction)),
        Filter(candidates,Q("in",G(V("item"),"/id"),restriction)),"exact-layer-subset-of-original-signed-Motion-target"))
    row=L([
        ("supports",Map(restricted,Call("vector.motion.retarget-shape",V("item"),field))),
        ("claim",Require(T(scalar,C(True),same_chart),C(True),
            "one-actual-shared-signed-material-chart-across-the-receiving-layers")),
        ("prototypeID",At(V("prototypes"),G(field,"/id"))),
        ("prototypeRead",read(V("prototypeID"))),
        ("record",G(one(V("prototypeRead")),"/payload")),
        ("prototype",G(V("record"),"/native",V("record"))),
        ("root",G(canonical,"/root")),("tip",G(canonical,"/tip")),
        ("delta",List(A("sub",leaf("tip",0),leaf("root",0)),A("sub",leaf("tip",1),leaf("root",1)))),
        ("size",A("sqrt",A("add",A("mul",leaf("delta",0),leaf("delta",0)),A("mul",leaf("delta",1),leaf("delta",1))))),
        ("axis",T(scalar,C([1.,0.]),measured_axis)),("anchors",T(scalar,C([]),source_anchors)),
    ],Require(compatible,mapped,"typed-planar-source-geometry-and-actual-K06-role-frame-prototype-correspondence"))
    define("retarget-row",["source","sourcePin","clip","pin","field","prototypes","selectedLayers"],row)
    rows=V("rows")
    keyed=lambda fields:Obj(Map(rows,List(G(V("row"),"/key"),fields),"row"))
    coordinates=Fold(Map(rows,G(V("item"),"/points")),C([]),Concat(V("acc"),
        Fold(V("item"),C([]),Concat(V("acc"),V("point")),"point")))
    extent=Len(V("coordinates"))
    receipts=Map(rows,G(V("item"),"/nativeEvidence"))
    native=R(regions=keyed(R(role=G(V("row"),"/role"),frame=G(source,"/frame"),units=C("px"),
        points=G(V("row"),"/points"),localFrame=R(basis=G(V("row"),"/basis"),layout=C("columns")),channelCapacity=extent)))
    receiver=R(schema=C("asterion.motion-receiver-state/1"),native=native,provenance=receipts,qBinding=R(
        coordinates=V("coordinates"),velocity=Map(Range(C(0),extent),C(0.)),coordinateUnits=Map(Range(C(0),extent),C("px")),
        velocityUnits=Map(Range(C(0),extent),C("px/s")),forceUnits=Map(Range(C(0),extent),C("image-coordinate-load")),
        frame=G(source,"/frame")))
    item=V("row");is_scalar=G(item,"/scalar");point_refs=Map(G(item,"/anchors"),pos(V("item")))
    binding=R(method=C("basis"),sourceRole=G(item,"/role"),receiverRole=G(item,"/role"),sourceRecord=C(""),
        receiverRecord=Concat(C("/regions/"),G(item,"/key")),sourceUnits=G(item,"/units"),receiverUnits=G(item,"/units"),
        positionUnitScale=C(1.),quantityUnitScale=C(1.),receiverChannels=C(None),
        sourceOrigin=T(is_scalar,C(None),At(point_refs,C(0))),receiverOrigin=T(is_scalar,C(None),pos(C(0))),
        sourceLengthAnchors=point_refs,receiverLengthAnchors=T(is_scalar,C([]),List(pos(C(0)),pos(C(1)))),
        evidence=List(G(item,"/nativeEvidence")))
    profile=read(G(pin,"/object"))
    define("retarget",["source","sourcePin","clip","pin","fields","selectedLayers"],L([
        ("profile",profile),("prototypes",G(one(V("profile")),"/payload/data/motion/retargeting/prototypes")),
        ("rows",Map(V("fields"),Call("vector.motion.retarget-row",source,V("sourcePin"),clip,pin,V("item"),V("prototypes"),V("selectedLayers")))),
        ("coordinates",coordinates),("receiver",receiver),
        ("identity",R(kind=C("supplied-native-state"),digest=digest("motion-receiver-state/v1",V("receiver")))),
        ("correspondence",R(schema=C("asterion.motion-correspondence/1"),source=pin,receiver=V("identity"),
            provenance=receipts,bindings=Obj(Map(rows,List(G(item,"/driver"),binding),"row")))),
    ],R(receiver=V("receiver"),correspondence=V("correspondence"))))
    return f
