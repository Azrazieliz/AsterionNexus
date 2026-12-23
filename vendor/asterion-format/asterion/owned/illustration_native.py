"""Owned anatomical construction and independent planar drawing for E01.

This supplements the substantial image-native generator. Its acquired decoder
constructs variable-incidence joint trees, swept profiles and native curves;
the emitted equations then operate on those actual editable quantities. No
mesh, Character, Theme or Style file is a prerequisite for this producer.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver_native import object_schema
from ..knowledge_providers import C,V,I,G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,Require,Range,Entries,Obj
from ..knowledge_style import style_math,contour_functions,compile_contours
from ..knowledge_scene import compile_solver


def drawing_profile(value):
    counts=("maximumVariables","maximumJoints","maximumPatches","maximumStations","maximumCurves","maximumControls",
        "maximumMaterials","maximumLights","maximumConstraints","maximumCandidates","maximumLabelBytes","radialSamples","longitudinalSamples","maximumVisiblePieces","maximumCurveFitSteps")
    if not isinstance(value,dict) or any(type(value.get(name)) is not int or value[name]<=0 for name in counts):
        raise OwnedFault("invalid_resource_profile","Analytic drawing requires its complete actual structural/work bounds")
    if value["radialSamples"]<3 or value["longitudinalSamples"]<2 or value["maximumStations"]<2:
        raise OwnedFault("invalid_resource_profile","A swept anatomical profile needs actual circumferential and longitudinal support")
    for name in ("finiteDifferenceStep","minimumLength","minimumRadius","projectionTolerance","inverseDepthTolerance","orthographicDepthTolerance","minimumProjectedArea","curveFitTolerance",
            "anatomyAngleTolerance","anatomyLengthTolerance","anatomyRatioTolerance","softCostSlack","maximumContourCurvature"):
        if type(value.get(name)) not in (int,float) or not math.isfinite(value[name]) or value[name]<=0:
            raise OwnedFault("invalid_resource_profile","Analytic drawing requires actual finite positive geometric policy",field=name)
    if value["projectionTolerance"]>=1 or value["finiteDifferenceStep"]>=1:
        raise OwnedFault("invalid_resource_profile","Drawing numeric pivots and normalized finite differences need an explicit subunit domain")
    if not isinstance(value.get("anatomy"),dict) or not value["anatomy"].get("jointRules") or not value["anatomy"].get("shapeRules"):
        raise OwnedFault("unacquired_anatomy","The analytic producer must own actual joint and shape construction rules")
    if not value.get("decodePolicy") or not value.get("units") or not value.get("frame") or not value.get("defaultStyle"):
        raise OwnedFault("unacquired_drawing","Actual decoder, coordinate scope and intrinsic drawing operators are required")
    if not value["defaultStyle"].get("stroke",{}).get("color"):
        raise OwnedFault("unacquired_drawing","Intrinsic projected contours need their actual owned pigment assignment")
    for rule in value["anatomy"]["jointRules"]:
        if not isinstance(rule.get("roles"),list) or not isinstance(rule.get("parentRoles"),list) or type(rule.get("allowRoot")) is not bool or any(
                not isinstance(rule.get(name),list) or len(rule[name])!=3 or any(type(x) not in (int,float) or not math.isfinite(x) for x in rule[name]) for name in ("rotationMinimum","rotationMaximum")) or any(a>b for a,b in zip(rule["rotationMinimum"],rule["rotationMaximum"])):
            raise OwnedFault("unacquired_anatomy","Every actual anatomy joint rule must retain its parent and angular envelope")
    for rule in value["anatomy"]["shapeRules"]:
        if not isinstance(rule.get("roles"),list) or any(not isinstance(rule.get(name),list) or len(rule[name])!=2 or
                any(type(x) not in (int,float) or not math.isfinite(x) or x<=0 for x in rule[name]) or rule[name][0]>rule[name][1] for name in ("lengthRange","radiusRange","slendernessRange")):
            raise OwnedFault("unacquired_anatomy","Every actual anatomy shape rule must retain its size and proportion domain")
        if rule["lengthRange"][0]<value["minimumLength"] or rule["radiusRange"][0]<value["minimumRadius"]:
            raise OwnedFault("invalid_resource_profile","Anatomical shape ranges exceed their declared numerical resolution")
    return value


def drawing_schema(profile):
    return drawing_proposal_schema(drawing_profile(profile))


def drawing_proposal_schema(p):
    """Value grammar only; does not authorize or solve an anatomical study."""
    real={"type":"number","maxDigits":24};unit={**real,"minimum":0,"maximum":1}
    label={"type":"string","minLength":1,"maxLength":p["maximumLabelBytes"]}
    optional_label={"oneOf":[label,{"type":"null"}]}
    def array(item,minimum,maximum):return {"type":"array","items":item,"minItems":minimum,"maxItems":maximum}
    operand={"oneOf":[object_schema({"constant":real}),object_schema({"variable":{"type":"integer","minimum":0,"maximum":p["maximumVariables"]-1}})]}
    vector=lambda n:array(operand,n,n)
    joint_index={"type":"integer","minimum":0,"maximum":p["maximumJoints"]-1}
    anchor=object_schema({"joint":joint_index,"point":vector(3)})
    parameter=object_schema({"id":label,"initial":{**real,"minimum":-1,"maximum":1},"minimum":real,"maximum":real,"units":label,"frame":{"enum":[p["frame"]]}})
    joint=object_schema({"id":label,"role":label,"feature":optional_label,"parent":{**joint_index,"minimum":-1},"translation":vector(3),"rotation":vector(3)})
    station=object_schema({"position":unit,"radiusX":operand,"radiusZ":operand,"centerX":operand,"centerZ":operand,
        "radiusXSlope":operand,"radiusZSlope":operand,"centerXSlope":operand,"centerZSlope":operand})
    patch=object_schema({"id":label,"role":label,"feature":optional_label,"joint":joint_index,"length":operand,
        "profile":array(station,2,p["maximumStations"]),"material":{"type":"integer","minimum":0,"maximum":p["maximumMaterials"]-1},"caps":{"type":"boolean"}})
    color=array(unit,4,4)
    band=object_schema({"upper":real,"color":color,"role":label})
    material=object_schema({"id":label,"bands":array(band,1,p["maximumControls"]),"ambient":unit,"diffuse":unit,
        "specular":unit,"exponent":{**real,"minimum":1},"rim":unit,"rimExponent":{**real,"minimum":1},"opacity":unit})
    light=object_schema({"position":vector(3),"intensity":{**real,"minimum":0},"color":array(unit,3,3),"castsShadow":{"type":"boolean"}})
    command={"oneOf":[object_schema({"op":{"enum":["move","line"]},"point":vector(2)}),
        object_schema({"op":{"enum":["cubic"]},"control1":vector(2),"control2":vector(2),"point":vector(2)}),object_schema({"op":{"enum":["close"]}})]}
    curve=object_schema({"id":label,"role":label,"feature":optional_label,"commands":array(command,1,p["maximumControls"]),
        "fill":color,"strokeColor":color,"width":{**real,"minimum":0},"closed":{"type":"boolean"},"layer":{"type":"integer","minimum":0,"maximum":p["maximumCurves"]},"space":{"enum":["independent-planar"]}})
    motion_locator=object_schema({"command":{"type":"integer","minimum":0,"maximum":p["maximumControls"]-1},
        "coordinate":{"enum":["point","control1","control2"]}})
    curve["properties"]["motionAnchors"]=object_schema({"attachment":motion_locator,"distal":motion_locator})
    camera=object_schema({"projection":{"enum":["perspective","orthographic"]},"origin":vector(3),"rotation":vector(3),
        "focalPixels":operand,"pixelsPerUnit":operand,"principalPoint":vector(2),"near":{**real,"exclusiveMinimum":0},"far":{**real,"exclusiveMinimum":0}})
    common={"id":label,"hard":{"type":"boolean"},"tolerance":{**real,"exclusiveMinimum":0},"weight":{**real,"exclusiveMinimum":0},
        "authority":label,"scope":label,"frame":{"enum":[p["frame"]]}}
    constraints=[]
    for kind,fields in (
            ("contact",{"left":anchor,"right":anchor}),
            ("distance",{"left":anchor,"right":anchor,"minimum":{**real,"minimum":0},"maximum":{**real,"minimum":0}}),
            ("plane",{"anchor":anchor,"origin":vector(3),"normal":vector(3),"minimum":real,"maximum":real}),
            ("projected",{"anchor":anchor,"window":array(real,4,4),"pixelTolerance":{**real,"exclusiveMinimum":0},"depthTolerance":{**real,"exclusiveMinimum":0}}),
            ("angle",{"left":anchor,"middle":anchor,"right":anchor,"minimum":{**real,"minimum":0,"maximum":math.pi},"maximum":{**real,"minimum":0,"maximum":math.pi}}),
            ("clearance",{"leftPatch":{"type":"integer","minimum":0,"maximum":p["maximumPatches"]-1},
                "rightPatch":{"type":"integer","minimum":0,"maximum":p["maximumPatches"]-1},"margin":{**real,"minimum":0}}),
            ("scalar",{"value":operand,"minimum":real,"maximum":real})):
        constraints.append(object_schema({**common,"kind":{"enum":[kind]},**fields}))
    return object_schema({"parameters":array(parameter,0,p["maximumVariables"]),"joints":array(joint,0,p["maximumJoints"]),
        "patches":array(patch,0,p["maximumPatches"]),"materials":array(material,0,p["maximumMaterials"]),"lights":array(light,0,p["maximumLights"]),
        "curves":array(curve,0,p["maximumCurves"]),"camera":camera,"constraints":array({"oneOf":constraints},0,p["maximumConstraints"]),
        "background":color,"purpose":label})


def anatomy_functions(profile):
    p=drawing_profile(profile);f=style_math();contour_functions(f,"drawing.projective")
    call=lambda name,*args:Call("drawing."+name,*args)
    define=lambda name,args,body:f.update({"drawing."+name:{"parameters":args,"body":body}})
    add=lambda a,b:Call("style.add",a,b)
    sub=lambda a,b:Call("style.sub",a,b)
    scale=lambda a,b:Call("style.scale",a,b)
    dot=lambda a,b:Call("style.dot",a,b)
    define("scalar",["operand","values","state"],T(Q("in",C("constant"),{"op":"keys","value":V("operand")}),G(V("operand"),"/constant"),L([
        ("index",G(V("operand"),"/variable")),("parameter",At(G(V("state"),"/parameters"),V("index")))],
        Require(Both(Q("ge",V("index"),C(0)),Q("lt",V("index"),Len(G(V("state"),"/parameters"))),Q("le",G(V("parameter"),"/minimum"),G(V("parameter"),"/maximum"))),
            A("add",G(V("parameter"),"/minimum"),A("mul",C(.5),A("add",T(G(V("parameter"),"/locked",C(False)),G(V("parameter"),"/initial"),At(V("values"),V("index"))),C(1.)),
                A("sub",G(V("parameter"),"/maximum"),G(V("parameter"),"/minimum")))),"actual-owned-anatomy-parameter-domain"))))
    define("vector",["operands","values","state"],Map(V("operands"),call("scalar",V("item"),V("values"),V("state"))))
    define("matrix-vector",["matrix","vector"],Map(V("matrix"),dot(V("item"),V("vector"))))
    define("matrix-product",["left","right"],Map(V("left"),Map(C([0,1,2]),dot(V("row"),Map(V("right"),At(V("item"),V("axis")))),"axis"),"row"))
    # Intrinsic XYZ articulation: Rz Ry Rx with explicitly retained local axes.
    cx,sx,cy,sy,cz,sz=(V(name) for name in ("cx","sx","cy","sy","cz","sz"))
    rotation=List(List(A("mul",cz,cy),A("sub",A("mul",cz,sy,sx),A("mul",sz,cx)),A("add",A("mul",cz,sy,cx),A("mul",sz,sx))),
        List(A("mul",sz,cy),A("add",A("mul",sz,sy,sx),A("mul",cz,cx)),A("sub",A("mul",sz,sy,cx),A("mul",cz,sx))),
        List(A("neg",sy),A("mul",cy,sx),A("mul",cy,cx)))
    define("rotation",["angles"],L([(name,A(op,At(V("angles"),C(axis)))) for name,op,axis in
        (("cx","cos",0),("sx","sin",0),("cy","cos",1),("sy","sin",1),("cz","cos",2),("sz","sin",2))],rotation))
    identity=C([[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]])
    joint=L([("joint",At(G(V("state"),"/joints"),V("i"))),("parent",G(V("joint"),"/parent")),
        ("parent",Require(Both(Q("ge",V("parent"),C(-1)),Q("lt",V("parent"),V("i"))),V("parent"),"actual-acyclic-anatomical-parent-incidence")),
        ("base",T(Q("eq",V("parent"),C(-1)),R(origin=C([0.,0.,0.]),matrix=identity),At(V("acc"),V("parent")))),
        ("translation",call("vector",G(V("joint"),"/translation"),V("values"),V("state"))),
        ("angles",call("vector",G(V("joint"),"/rotation"),V("values"),V("state"))),
        ("matrix",call("matrix-product",G(V("base"),"/matrix"),call("rotation",V("angles"))))],
        Concat(V("acc"),List(R(id=G(V("joint"),"/id"),role=G(V("joint"),"/role"),feature=G(V("joint"),"/feature"),parent=V("parent"),angles=V("angles"),
            origin=add(G(V("base"),"/origin"),call("matrix-vector",G(V("base"),"/matrix"),V("translation"))),matrix=V("matrix")))))
    define("joints",["values","state"],Fold(Range(C(0),Len(G(V("state"),"/joints"))),C([]),joint,"i"))
    define("world",["joint","point"],add(G(V("joint"),"/origin"),call("matrix-vector",G(V("joint"),"/matrix"),V("point"))))
    define("anchor",["anchor","joints","values","state"],call("world",At(V("joints"),G(V("anchor"),"/joint")),call("vector",G(V("anchor"),"/point"),V("values"),V("state"))))
    define("camera",["values","state"],L([("camera",G(V("state"),"/camera")),("matrix",call("rotation",call("vector",G(V("camera"),"/rotation"),V("values"),V("state"))))],
        R(projection=G(V("camera"),"/projection"),origin=call("vector",G(V("camera"),"/origin"),V("values"),V("state")),
            right=call("matrix-vector",V("matrix"),C([1.,0.,0.])),up=call("matrix-vector",V("matrix"),C([0.,1.,0.])),forward=call("matrix-vector",V("matrix"),C([0.,0.,1.])),
            focalPixels=call("scalar",G(V("camera"),"/focalPixels"),V("values"),V("state")),pixelsPerUnit=call("scalar",G(V("camera"),"/pixelsPerUnit"),V("values"),V("state")),
            principalPoint=call("vector",G(V("camera"),"/principalPoint"),V("values"),V("state")),near=G(V("camera"),"/near"),far=G(V("camera"),"/far"),frame=C(p["frame"]),units=C(p["units"]))))
    # Shape is a retained, editable cubic-Hermite cross-section profile. Its
    # value and derivative controls are evaluated before sampling and remain
    # independent of the derived triangles and the view-specific drawing.
    hermite=A("add",A("mul",A("add",A("mul",C(2.),V("u"),V("u"),V("u")),A("mul",C(-3.),V("u"),V("u")),C(1.)),call("scalar",At(V("a"),V("field")),V("values"),V("state"))),
        A("mul",A("add",A("mul",V("u"),V("u"),V("u")),A("mul",C(-2.),V("u"),V("u")),V("u")),V("interval"),call("scalar",At(V("a"),Concat(V("field"),C("Slope"))),V("values"),V("state"))),
        A("mul",A("add",A("mul",C(-2.),V("u"),V("u"),V("u")),A("mul",C(3.),V("u"),V("u"))),call("scalar",At(V("b"),V("field")),V("values"),V("state"))),
        A("mul",A("sub",A("mul",V("u"),V("u"),V("u")),A("mul",V("u"),V("u"))),V("interval"),call("scalar",At(V("b"),Concat(V("field"),C("Slope"))),V("values"),V("state"))))
    station=L([("a",At(G(V("patch"),"/profile"),V("section"))),("b",At(G(V("patch"),"/profile"),Z("add",V("section"),C(1)))),
        ("interval",A("sub",G(V("b"),"/position"),G(V("a"),"/position"))),("u",A("div",A("sub",V("t"),G(V("a"),"/position")),V("interval")))],
        Obj(Map(C(["radiusX","radiusZ","centerX","centerZ"]),List(V("field"),hermite),"field")))
    define("profile",["patch","t","values","state"],L([("sections",Filter(Range(C(0),Z("sub",Len(G(V("patch"),"/profile")),C(1))),Both(
        Q("le",G(At(G(V("patch"),"/profile"),V("item")),"/position"),V("t")),Q("ge",G(At(G(V("patch"),"/profile"),Z("add",V("item"),C(1))),"/position"),V("t"))))),
        ("section",At(Require(Q("gt",Len(V("sections")),C(0)),V("sections"),"complete-intrinsic-shape-profile-domain"),C(0)))],station))
    radial,longitudinal=p["radialSamples"],p["longitudinalSamples"]
    vertex=L([("t",A("div",V("row"),C(longitudinal-1))),("theta",A("mul",C(2*math.pi/radial),V("column"))),
        ("profile",call("profile",V("patch"),V("t"),V("values"),V("state")))],
        call("world",V("joint"),List(A("add",G(V("profile"),"/centerX"),A("mul",G(V("profile"),"/radiusX"),A("cos",V("theta")))),
            A("mul",V("t"),V("length")),A("add",G(V("profile"),"/centerZ"),A("mul",G(V("profile"),"/radiusZ"),A("sin",V("theta")))))))
    vertices=Fold(Range(C(0),C(longitudinal)),C([]),Concat(V("acc"),Map(Range(C(0),C(radial)),vertex,"column")),"row")
    cell=L([("a",Z("add",Z("mul",V("row"),C(radial)),V("column"))),
        ("b",Z("add",Z("mul",V("row"),C(radial)),Z("rem",Z("add",V("column"),C(1)),C(radial)))),
        ("c",Z("add",V("a"),C(radial))),("d",Z("add",V("b"),C(radial)))],List(List(V("a"),V("d"),V("b")),List(V("a"),V("c"),V("d"))))
    faces=Fold(Range(C(0),C(longitudinal-1)),C([]),Concat(V("acc"),Fold(Range(C(0),C(radial)),C([]),Concat(V("acc"),cell),"column")),"row")
    caps=Concat(Map(Range(C(1),C(radial-1)),List(C(0),V("item"),Z("add",V("item"),C(1)))),
        Map(Range(C(1),C(radial-1)),List(C((longitudinal-1)*radial),Z("add",C((longitudinal-1)*radial+1),V("item")),Z("add",C((longitudinal-1)*radial),V("item")))))
    define("patch",["patch","joints","values","state"],L([("joint",At(V("joints"),G(V("patch"),"/joint"))),
        ("length",call("scalar",G(V("patch"),"/length"),V("values"),V("state"))),
        ("material",At(G(V("state"),"/materials"),G(V("patch"),"/material"))),
        ("vertices",vertices),("faces",Concat(faces,T(G(V("patch"),"/caps"),caps,C([]))))],
        R(id=G(V("patch"),"/id"),role=G(V("patch"),"/role"),feature=G(V("patch"),"/feature"),vertices=V("vertices"),faces=V("faces"),
            faceSemantics=Map(V("faces"),R(role=G(V("patch"),"/role"),feature=G(V("patch"),"/feature"),
                material=G(V("material"),"/id"),materialIndex=G(V("patch"),"/material"),opacity=G(V("material"),"/opacity"),
                occludes=Both(Q("eq",G(V("material"),"/opacity"),C(1.)),Q("eq",Len(Filter(G(V("material"),"/bands"),Q("eq",G(V("item"),"/color/3"),C(1.)))),Len(G(V("material"),"/bands")))))),
            nativeConstruction=R(profile=G(V("patch"),"/profile"),joint=V("joint"),length=V("length"),sampleResolution=C([longitudinal,radial]),
                samplingError=C("requires-independent-geometric-resolution-verification")))))
    define("curves",["values","state"],Map(G(V("state"),"/curves"),Merge(V("curve"),R(commands=Map(G(V("curve"),"/commands"),
        Merge(V("command"),Obj(Map(Filter(C(["point","control1","control2"]),Q("in",V("item"),{"op":"keys","value":V("command")})),
            List(V("field"),call("vector",At(V("command"),V("field")),V("values"),V("state"))),"field"))),"command"))),"curve"))
    from .illustration_constraints import constraint_functions
    constraint_functions(f,p)
    _residual_functions(f,p)
    return f


def _residual_functions(functions,p):
    """Physical, projective and intrinsic shape consequences of actual state."""
    call=lambda name,*args:Call("drawing."+name,*args)
    define=lambda name,args,body:functions.update({"drawing."+name:{"parameters":args,"body":body}})
    scalar=lambda value:call("scalar",value,V("values"),V("state"))
    vector=lambda value:call("vector",value,V("values"),V("state"))
    anchor=lambda name:call("anchor",G(V("constraint"),"/"+name),V("joints"),V("values"),V("state"))
    norm=lambda value:Call("style.norm",value)
    sub=lambda a,b:Call("style.sub",a,b)
    interval=lambda value,minimum,maximum:List(A("max",C(0.),A("sub",minimum,value)),A("max",C(0.),A("sub",value,maximum)))
    distance=norm(sub(anchor("left"),anchor("right")))
    plane=Call("style.dot",sub(anchor("anchor"),vector(G(V("constraint"),"/origin"))),Call("style.unit",vector(G(V("constraint"),"/normal"))))
    cosine=Call("style.dot",Call("style.unit",sub(anchor("left"),anchor("middle"))),Call("style.unit",sub(anchor("right"),anchor("middle"))))
    projected=L([("point",Call("drawing.projective.project",V("camera"),anchor("anchor"))),("window",G(V("constraint"),"/window"))],Concat(
        Map(Concat(interval(G(V("point"),"/point/0"),At(V("window"),C(0)),At(V("window"),C(1))),
            interval(G(V("point"),"/point/1"),At(V("window"),C(2)),At(V("window"),C(3)))),A("div",V("item"),G(V("constraint"),"/pixelTolerance"))),
        Map(interval(G(V("point"),"/depth"),G(V("camera"),"/near"),G(V("camera"),"/far")),A("div",V("item"),G(V("constraint"),"/depthTolerance")))))
    kind=G(V("constraint"),"/kind");minimum=G(V("constraint"),"/minimum");maximum=G(V("constraint"),"/maximum")
    residual=T(Q("eq",kind,C("contact")),sub(anchor("left"),anchor("right")),T(Q("eq",kind,C("distance")),interval(distance,minimum,maximum),
        T(Q("eq",kind,C("plane")),interval(plane,minimum,maximum),T(Q("eq",kind,C("projected")),projected,
            T(Q("eq",kind,C("angle")),interval(A("acos",A("max",C(-1.),A("min",C(1.),cosine))),minimum,maximum),
                T(Q("eq",kind,C("clearance")),call("clearance",V("constraint"),V("joints"),V("values"),V("state")),
                    Require(Q("eq",kind,C("scalar")),interval(scalar(G(V("constraint"),"/value")),minimum,maximum),"actual-analytic-drawing-residual-family")))))))
    define("constraint",["constraint","joints","camera","values","state"],L([("residual",residual),
        ("tolerance",Require(Q("gt",G(V("constraint"),"/tolerance"),C(0.)),G(V("constraint"),"/tolerance"),"actual-positive-drawing-constraint-tolerance"))],
        R(id=G(V("constraint"),"/id"),hard=G(V("constraint"),"/hard"),raw=V("residual"),authority=G(V("constraint"),"/authority"),scope=G(V("constraint"),"/scope"),
            normalized=Map(V("residual"),A("mul",T(G(V("constraint"),"/hard"),C(1.),A("sqrt",G(V("constraint"),"/weight"))),
                T(Q("eq",G(V("constraint"),"/kind"),C("projected")),V("item"),A("div",V("item"),V("tolerance"))))))))
    joint=G(V("state"),"/joints")
    # Every current joint and patch must match actual owned anatomy rules.
    joint_rows=Fold(Range(C(0),Len(V("joints"))),C([]),L([("actual",At(V("joints"),V("index"))),
        ("rules",Filter(C(p["anatomy"]["jointRules"]),Both(Either(Q("eq",Len(G(V("rule"),"/roles")),C(0)),Q("in",G(V("actual"),"/role"),G(V("rule"),"/roles"))),
            T(Q("eq",G(V("actual"),"/parent"),C(-1)),G(V("rule"),"/allowRoot"),Either(Q("eq",Len(G(V("rule"),"/parentRoles")),C(0)),
                Q("in",G(At(V("joints"),G(V("actual"),"/parent")),"/role"),G(V("rule"),"/parentRoles"))))),"rule")),
        ("rules",Require(Q("gt",Len(V("rules")),C(0)),V("rules"),"owned-anatomy-joint-parent-rule-required"))],
        Concat(V("acc"),Fold(V("rules"),C([]),Concat(V("acc"),Fold(C([0,1,2]),C([]),Concat(V("acc"),
            Map(interval(At(G(V("actual"),"/angles"),V("axis")),At(G(V("rule"),"/rotationMinimum"),V("axis")),At(G(V("rule"),"/rotationMaximum"),V("axis"))),
                A("div",V("item"),C(p["anatomyAngleTolerance"])))),"axis")),"rule"))),"index")
    radius_rows=L([("radius",V("ordinate"))],Concat(V("acc"),
        Map(interval(V("radius"),G(V("rule"),"/radiusRange/0"),G(V("rule"),"/radiusRange/1")),A("div",V("item"),C(p["anatomyLengthTolerance"]))),
        Map(interval(A("div",V("length"),A("mul",C(2.),A("max",C(p["minimumRadius"]),V("radius")))),
            G(V("rule"),"/slendernessRange/0"),G(V("rule"),"/slendernessRange/1")),A("div",V("item"),C(p["anatomyRatioTolerance"])))))
    station_rows=Fold(call("profile-controls",V("patch"),V("values"),V("state")),C([]),Concat(V("acc"),
        Fold(C(["radiusX","radiusZ"]),C([]),Concat(V("acc"),Fold(call("cubic-extrema",At(V("section"),V("axis"))),C([]),radius_rows,"ordinate")),"axis")),"section")
    rule_rows=Fold(V("rules"),C([]),Concat(V("acc"),
        Map(interval(V("length"),G(V("rule"),"/lengthRange/0"),G(V("rule"),"/lengthRange/1")),A("div",V("item"),C(p["anatomyLengthTolerance"]))),station_rows),"rule")
    shape_rows=Fold(G(V("state"),"/patches"),C([]),L([("length",scalar(G(V("patch"),"/length"))),
        ("rules",Filter(C(p["anatomy"]["shapeRules"]),Either(Q("eq",Len(G(V("item"),"/roles")),C(0)),Q("in",G(V("patch"),"/role"),G(V("item"),"/roles"))))),
        ("rules",Require(Q("gt",Len(V("rules")),C(0)),V("rules"),"owned-anatomical-shape-rule-required"))],
        Concat(V("acc"),rule_rows)),"patch")
    define("residual",["values","state","hard"],L([("joints",call("joints",V("values"),V("state"))),("camera",call("camera",V("values"),V("state"))),
        ("rows",Map(Filter(G(V("state"),"/constraints"),Q("eq",G(V("item"),"/hard"),V("hard"))),call("constraint",V("item"),V("joints"),V("camera"),V("values"),V("state"))))],
        Concat(T(V("hard"),Concat(joint_rows,shape_rows),C([])),
            Fold(V("rows"),C([]),Concat(V("acc"),G(V("item"),"/normalized"))))))


def _materialize_functions(functions,p,extent):
    call=lambda name,*args:Call("drawing."+name,*args)
    define=lambda name,args,body:functions.update({"drawing."+name:{"parameters":args,"body":body}})
    counts=(("parameters","maximumVariables"),("joints","maximumJoints"),("patches","maximumPatches"),("materials","maximumMaterials"),
        ("lights","maximumLights"),("curves","maximumCurves"),("constraints","maximumConstraints"))
    bounds=[Q("le",Len(G(V("state"),"/"+field)),C(p[limit])) for field,limit in counts]
    unique=[Q("eq",Len({"op":"unique","value":Map(G(V("state"),"/"+field),G(V("item"),"/id"))}),Len(G(V("state"),"/"+field))) for field in ("parameters","joints","patches","materials","curves","constraints")]
    profile_valid=Both(Q("ge",Len(G(V("patch"),"/profile")),C(2)),Q("le",Len(G(V("patch"),"/profile")),C(p["maximumStations"])),
        Q("eq",G(V("patch"),"/profile/0/position"),C(0)),Q("eq",G(At(G(V("patch"),"/profile"),Z("sub",Len(G(V("patch"),"/profile")),C(1))),"/position"),C(1)),
        Q("eq",Len(Filter(Range(C(1),Len(G(V("patch"),"/profile"))),Q("gt",G(At(G(V("patch"),"/profile"),V("item")),"/position"),
            G(At(G(V("patch"),"/profile"),Z("sub",V("item"),C(1))),"/position")))),Z("sub",Len(G(V("patch"),"/profile")),C(1))))
    geometry=Both(Q("gt",Z("add",Len(G(V("state"),"/patches")),Len(G(V("state"),"/curves"))),C(0)),
        Q("eq",Len(Filter(G(V("state"),"/patches"),Both(profile_valid,Q("ge",G(V("patch"),"/joint"),C(0)),Q("lt",G(V("patch"),"/joint"),Len(G(V("state"),"/joints"))),
            Q("ge",G(V("patch"),"/material"),C(0)),Q("lt",G(V("patch"),"/material"),Len(G(V("state"),"/materials")))),"patch")),Len(G(V("state"),"/patches"))))
    # Native edits pass through the same actual scope and pigment admission as
    # learned proposals. A syntactically valid label cannot change coordinate
    # authority, normalized parameter bounds or palette interval ordering.
    parameter_valid=Both(Q("eq",G(V("parameter"),"/frame"),C(p["frame"])),Q("le",G(V("parameter"),"/minimum"),G(V("parameter"),"/maximum")),
        Q("ge",G(V("parameter"),"/initial"),C(-1.)),Q("le",G(V("parameter"),"/initial"),C(1.)),Q("gt",Len(G(V("parameter"),"/units")),C(0)))
    scope=Both(Q("eq",Len(Filter(G(V("state"),"/parameters"),parameter_valid,"parameter")),Len(G(V("state"),"/parameters"))),
        Q("eq",Len(Filter(G(V("state"),"/constraints"),Both(Q("eq",G(V("item"),"/frame"),C(p["frame"])),Q("gt",G(V("item"),"/tolerance"),C(0.)),
            Q("gt",G(V("item"),"/weight"),C(0.)),Q("gt",Len(G(V("item"),"/authority")),C(0)),Q("gt",Len(G(V("item"),"/scope")),C(0))))),Len(G(V("state"),"/constraints"))))
    palette_valid=Both(Q("gt",Len(G(V("material"),"/bands")),C(0)),Q("le",Len(G(V("material"),"/bands")),C(p["maximumControls"])),
        Q("ge",G(V("material"),"/opacity"),C(0.)),Q("le",G(V("material"),"/opacity"),C(1.)),
        Q("eq",Len(Filter(Range(C(1),Len(G(V("material"),"/bands"))),Q("ge",G(At(G(V("material"),"/bands"),V("item")),"/upper"),
            G(At(G(V("material"),"/bands"),Z("sub",V("item"),C(1))),"/upper")))),Z("sub",Len(G(V("material"),"/bands")),C(1))))
    palette=Q("eq",Len(Filter(G(V("state"),"/materials"),palette_valid,"material")),Len(G(V("state"),"/materials")))
    authored_anchors=G(V("curve"),"/motionAnchors",C(None))
    commands=G(V("curve"),"/commands")
    def valid_anchor(name):
        locator=G(authored_anchors,"/"+name);index=G(locator,"/command")
        return T(Both(Q("ge",index,C(0)),Q("lt",index,Len(commands))),
            Q("in",G(locator,"/coordinate"),{"op":"keys","value":At(commands,index)}),C(False))
    valid_charts=T(Q("eq",authored_anchors,C(None)),C(True),Both(
        Q("ne",G(authored_anchors,"/attachment"),G(authored_anchors,"/distal")),valid_anchor("attachment"),valid_anchor("distal")))
    charts=Q("eq",Len(Filter(G(V("state"),"/curves"),valid_charts,"curve")),Len(G(V("state"),"/curves")))
    define("admit",["state"],Require(Both(*bounds,*unique,geometry,scope,palette,charts),V("state"),"complete-actual-editable-anatomy-and-planar-incidence-required"))
    curves=call("curves",V("values"),V("state"))
    materialize=L([("joints",call("joints",V("values"),V("state"))),("camera",call("camera",V("values"),V("state"))),
        ("camera",Require(Both(Q("gt",G(V("camera"),"/near"),C(0.)),Q("gt",G(V("camera"),"/far"),G(V("camera"),"/near")),
            Q("gt",G(V("camera"),"/focalPixels"),C(0.)),Q("gt",G(V("camera"),"/pixelsPerUnit"),C(0.))),V("camera"),"actual-anatomical-projection-domain")),
        ("parts",Map(G(V("state"),"/patches"),call("patch",V("item"),V("joints"),V("values"),V("state")))),
        ("curves",{"op":"sort","order":"numeric","value":curves,"key":G(V("item"),"/layer")})],
        R(width=C(extent[1]),height=C(extent[0]),background=G(V("state"),"/background"),colorSpace=C("srgb"),
            frame=C(p["frame"]),units=C(p["units"]),camera=V("camera"),joints=V("joints"),parts=V("parts"),materials=G(V("state"),"/materials"),
            lights=Map(G(V("state"),"/lights"),Merge(V("item"),R(position=call("vector",G(V("item"),"/position"),V("values"),V("state"))))),
            paths=C([]),regions=C([]),layers=Map(V("curves"),R(id=G(V("item"),"/id"),role=G(V("item"),"/role"),
                regions=T(Both(G(V("item"),"/closed"),Q("gt",G(V("item"),"/fill/3"),C(0.))),List(V("item")),C([])),
                paths=T(Q("gt",G(V("item"),"/width"),C(0.)),List(V("item")),C([])),independentPlanar=C(True),
                motionAnchors=G(V("item"),"/motionAnchors",C(None)))),
            semanticAnchors=Map(V("joints"),R(id=G(V("item"),"/id"),role=G(V("item"),"/role"),feature=G(V("item"),"/feature"),position=G(V("item"),"/origin"),frame=C(p["frame"]),units=C(p["units"]))),
            nativeConstruction=R(schema=C("asterion.analytic-drawing-state/1"),state=Merge(V("state"),R(parameters=Map(Range(C(0),Len(G(V("state"),"/parameters"))),
                L([("parameter",At(G(V("state"),"/parameters"),V("index")))],Merge(V("parameter"),R(initial=T(G(V("parameter"),"/locked",C(False)),
                    G(V("parameter"),"/initial"),At(V("values"),V("index")))))),"index"))),parameters=V("values"),
                independentPlanarCurves=V("curves"),authority=C("constructed-candidate"),canonicalWrite=C(False)) ))
    define("materialize",["values","state"],materialize)


def drawing_functions(profile,extent):
    p=drawing_profile(profile);functions=anatomy_functions(p);_materialize_functions(functions,p,extent)
    from .illustration_projection import projection_functions
    projection_functions(functions,p)
    parameters={str(i).zfill(8):{"minimum":-1.,"maximum":1.,"step":p["finiteDifferenceStep"],"units":"1","frame":"owned-normalized-drawing-parameters",
        "initial":G(V("state"),"/parameters/"+str(i)+"/initial",C(0.))} for i in range(p["maximumVariables"])}
    constraints={name:{"kind":"owned-residual","residual":{"expression":Call("drawing.residual",V("values"),V("state"),C(hard))},
        "obligation":"mandatory" if hard else "preferred","authority":"independently-owned-E01-construction","scope":"actual-current-anatomy-and-declared-drawing-obligations",
        "units":"1","frame":"individually-normalized-actual-residuals","scale":1.,"tolerance":1. if hard else 0.,"weight":1.}
        for name,hard in (("intrinsic-and-declared-hard-obligations",True),("declared-artistic-objectives",False))}
    construction={"variables":parameters,"constraints":constraints,"solver":p["solver"],"nativeInputs":{},
        "materialize":Call("drawing.materialize",V("values"),V("state"))}
    compile_solver("drawing.solve",construction,functions)
    return functions


def _clinical_pigment_attachments(native):
    """Card-ready, author-owned color keys, without an inferred identity promotion.

    Use the actual solved planar curves and material bands, not an image
    histogram or an external reference drawing. Keep unquantized sRGB and
    opacity as well as the fixed atlas' 8-bit display swatches.
    """
    curve, material, band = V("clinicalCurve"), V("clinicalMaterial"), V("clinicalBand")
    def swatch(kind, source, role, rgba, feature, opacity):
        def display(channel):
            quantized = A("floor", A("add", C(.5), A("mul", C(255.), At(rgba, C(channel)))))
            return G({"op":"rational", "value":quantized}, "/numerator")
        return R(source=source, kind=C(kind), label=role, rgba=rgba, opacity=opacity,
                 proposedFeature=feature, rgb=List(*(display(channel) for channel in range(3))))

    curves = G(native, "/nativeConstruction/independentPlanarCurves")
    def ink(key):
        return swatch(key, G(curve,"/id"), G(curve,"/role"), G(curve,"/"+key), G(curve,"/feature",C(None)), C(1.))
    fills = Map(Filter(curves, Both(G(curve,"/closed"), Q("gt",G(curve,"/fill/3"),C(0.))), "clinicalCurve"),
                ink("fill"), "clinicalCurve")
    strokes = Map(Filter(curves, Both(Q("gt",G(curve,"/width"),C(0.)), Q("gt",G(curve,"/strokeColor/3"),C(0.))), "clinicalCurve"),
                  ink("strokeColor"), "clinicalCurve")
    bands = Fold(G(native,"/materials"), C([]), Concat(V("acc"), Map(G(material,"/bands"),
        swatch("material-band", G(material,"/id"), G(band,"/role"), G(band,"/color"), C(None), G(material,"/opacity")),
        "clinicalBand")), "clinicalMaterial")
    key = V("clinicalKey")
    return L([("clinicalSwatches",Concat(fills,strokes,bands))], Merge(native,
        R(palette=R(swatches=V("clinicalSwatches"), colorSpace=C("srgb")),
          legend=R(entries=Map(V("clinicalSwatches"), R(text=G(key,"/label"), source=G(key,"/source"),
              kind=G(key,"/kind"), proposedFeature=G(key,"/proposedFeature")), "clinicalKey")))))


def drawing_program(namespace,plan,operations):
    from .production_native import uuid_functions,value_functions,native_invocation,native_result,scoped_request
    from .construction_native import native_functions,condition_bindings
    from .visual_knowledge_native import visual_knowledge_bindings,visual_knowledge_functions,clinical_morphology_functions,clinical_decoder_binding
    p=drawing_profile(plan["drawing_profile"]);entries={key:operations[name] for key,name in plan["entries"].items()}
    functions={**uuid_functions(),**value_functions(),**native_functions(namespace,plan,entries),**drawing_functions(p,plan["extent"]),**visual_knowledge_functions(direct_theme="drawing"),**clinical_morphology_functions(namespace)}
    if "drawing_pixel_decode" in entries:
        from .illustration_character_mark_native import character_mark_functions
        functions.update(character_mark_functions(namespace,entries,p))
    inputs=I("")
    # Foreign construction remains native computation. The source verifier is
    # invoked on this actual image state and the retained structural state,
    # within the same admitted namespace/revision/lease scope.
    protected=G(inputs,"/protectedFeatures",C([]))
    prepare=L([("state",Call("drawing.admit",G(V("proposal"),"/value"))),
        ("editable",G(inputs,"/editableParameters",C(None))),
        ("editable",Require(Either(Q("eq",V("editable"),C(None)),T(Q("eq",V("editable"),C(None)),C(True),Both(
            Q("eq",Len({"op":"unique","value":V("editable")}),Len(V("editable"))),
            Q("eq",Len(Filter(V("editable"),Q("in",V("item"),Map(G(V("state"),"/parameters"),G(V("parameter"),"/id"),"parameter")))),Len(V("editable")))))),
            V("editable"),"selective-drawing-correction-needs-exact-existing-parameter-identities")),
        ("state",Merge(V("state"),R(constraints=Concat(G(V("state"),"/constraints"),G(inputs,"/drawingConstraints",C([]))),
            parameters=Map(G(V("state"),"/parameters"),Merge(V("item"),R(locked=T(Q("eq",V("editable"),C(None)),
                G(V("item"),"/locked",C(False)),Either(G(V("item"),"/locked",C(False)),{"op":"not","value":Q("in",G(V("item"),"/id"),V("editable"))})))))))),
        ("state",Call("drawing.admit",V("state"))),
        ("attempt",{"op":"attempt","value":Call("drawing.solve/solve",V("state"),G(inputs,"/task",C({})))}),
        ("solution",T(G(V("attempt"),"/accepted"),G(V("attempt"),"/value"),R(state=C("unresolved-native-domain"),failure=G(V("attempt"),"/error"),originalState=V("state")))),
        ("visibility",T(Q("eq",G(V("solution"),"/state"),C("native-hard-obligations-satisfied")),
            Call("drawing.paint.visibility",G(V("solution"),"/native"),G(inputs,"/visibilityChecks",C([]))),R(accepted=C(False),rows=C([]))))],
        R(proposal=V("proposal"),solution=V("solution"),geometricVisibility=V("visibility")))
    supplied=G(inputs,"/nativeDrawing",C(None))
    source=V("drawingSource")
    values=[("encoded",G(native_invocation(namespace,entries["context"],R(text=G(inputs,"/instruction"))),"/result")),
        *visual_knowledge_bindings(inputs),
        ("clinicalMorphology",Call("visual.clinical.morphology",inputs)),
        ("construction_context",Call("construction.context",
            T(Q("eq",V("clinicalMorphology"),C(None)),G(V("visual_knowledge"),"/native"),
                R(base=G(V("visual_knowledge"),"/native"),clinicalMorphology=G(V("clinicalMorphology"),"/conditioning"))),
            G(V("encoded"),"/context"),G(V("encoded"),"/mask"))),
        ("encoded",Merge(V("encoded"),R(context=G(V("construction_context"),"/context"),mask=G(V("construction_context"),"/mask")))),
        ("drawingSource",Require(Both(Q("eq",G(V("visual_knowledge"),"/physical"),C(None)),
            Either(Q("eq",V("clinicalMorphology"),C(None)),Both(Q("eq",supplied,C(None)),
                Q("eq",G(V("visual_knowledge"),"/drawing"),C(None)),Q("eq",G(inputs,"/nativeCharacterMark",C(None)),C(None)))),
            Either(Q("eq",G(V("visual_knowledge"),"/drawing"),C(None)),Q("eq",supplied,C(None)))),
            T(Q("ne",G(V("visual_knowledge"),"/drawing"),C(None)),G(V("visual_knowledge"),"/drawing"),supplied),
            "one-actual-native-drawing-authority-and-no-incompatible-physical-scene")),
        ("decoderInputs",R(context_tensor=G(V("encoded"),"/context"),context_mask=G(V("encoded"),"/mask"))),
        ("decoderReply",T(Q("eq",source,C(None)),native_invocation(namespace,entries["drawing"],V("decoderInputs")),C(None))),
        ("clinicalDecoderBinding",clinical_decoder_binding(namespace,entries["drawing"],V("clinicalMorphology"),V("decoderInputs"),V("decoderReply"))),
        ("decoded",T(Q("eq",source,C(None)),G(V("decoderReply"),"/result"),
            R(complete=C(True),values=List(R(value=source,tokens=C([])))))),
        ("proposals",Require(Both(G(V("decoded"),"/complete"),Q("gt",Len(G(V("decoded"),"/values")),C(0)),
            Q("le",Len(G(V("decoded"),"/values")),C(p["maximumCandidates"]))),G(V("decoded"),"/values"),"complete-bounded-actual-drawing-proposal-domain")),
        ("trials",Map(V("proposals"),prepare,"proposal")),
        ("feasible",Filter(V("trials"),Both(Q("eq",G(V("item"),"/solution/state"),C("native-hard-obligations-satisfied")),G(V("item"),"/geometricVisibility/accepted")))),
        ("feasible",{"op":"sort","order":"numeric","value":V("feasible"),"key":G(V("item"),"/solution/verification/softCost")}),
        ("feasible",T(Q("eq",Len(V("feasible")),C(0)),V("feasible"),Filter(V("feasible"),Q("le",G(V("item"),"/solution/verification/softCost"),
            A("add",G(At(V("feasible"),C(0)),"/solution/verification/softCost"),C(p["softCostSlack"])))))),
    ]
    selected=L([("chosen",G(Call("choose",R(complete=C(True),values=Map(V("feasible"),R(value=V("item")))),G(inputs,"/seed"),G(inputs,"/deterministic",C(False))),"/value")),
        ("sourceNative",G(V("chosen"),"/solution/native")),
        ("markSpec",G(inputs,"/nativeCharacterMark",C(None))),
        ("mounted",T(Q("eq",V("markSpec"),C(None)),R(native=V("sourceNative"),claim=C(None)),
            Call("drawing.character-mark.mount",V("markSpec"),V("sourceNative")))),
        ("native",Call("drawing.paint.finish",G(V("mounted"),"/native"))),
        ("style",G(inputs,"/styleSource",C(None))),
        ("styled",T(Q("eq",V("style"),C(None)),C(None),{"op":"native.invoke","request":scoped_request(V("style"),operation=G(V("style"),"/operation"),expectedContract=C("asterion.style.apply/1"),
            inputs=R(native=V("native"),protectedFeatures=protected,seed=G(inputs,"/seed")))})),
        ("native",T(Q("eq",V("styled"),C(None)),V("native"),Require(Both(
            Q("eq",G(V("styled"),"/result/receiverModified"),C(False)),Q("eq",G(V("styled"),"/result/protectedFeatures"),protected)),
            G(V("styled"),"/result/native"),"actual-native-Art-Style-protected-feature-cooperation"))),
        ("native",T(Q("eq",V("clinicalMorphology"),C(None)),V("native"),_clinical_pigment_attachments(V("native")))),
        ("authority",Map(G(inputs,"/authorityChecks",C([])),L([("reply",{"op":"native.invoke","request":scoped_request(G(V("check"),"/source"),
            operation=G(V("check"),"/source/operation"),inputs=R(native=V("native"),construction=G(V("chosen"),"/solution"),protectedFeatures=protected))})],
            R(source=G(V("check"),"/source"),reply=V("reply"),accepted=Q("eq",At(G(V("reply"),"/result"),G(V("check"),"/acceptedRole")),C(True)))),"check")),
        ("admitted",Require(Q("eq",Len(Filter(V("authority"),G(V("item"),"/accepted"))),Len(V("authority"))),C(True),"actual-foreign-native-identity-authority-rejected-drawing")),
        ("encoded_output",G(native_invocation(namespace,entries["drawing_export"],R(media=V("native"))),"/result")),
        ("nativeCharacterAttribution",T(Q("eq",G(inputs,"/nativeCharacterMark",C(None)),C(None)),C(None),
            Call("drawing.character-mark.observe",G(V("mounted"),"/claim"),V("native"),V("encoded_output"))))],
        native_result("E01",namespace,plan,payload=Merge(V("native"),R(native2D=C(True),analyticConstruction=C(True),independentOutputVerification=C("pending"))),
            construction=R(native=V("native"),trials=V("trials"),selected=V("chosen"),styleInvocation=V("styled"),authorityInvocations=V("authority"),
                sourceNativeConstruction=G(V("construction_context"),"/retained"),knowledgeCooperation=G(V("visual_knowledge"),"/retained"),protectedFeatures=protected,
                nativeCharacterAttribution=V("nativeCharacterAttribution"),clinicalMorphologyEvidence=V("clinicalMorphology"),
                clinicalDecoderBinding=V("clinicalDecoderBinding"),independentAnatomyAppearanceAcceptance=C("pending")),
            encoded=V("encoded_output"),format_="png",medium="media:image"))
    unresolved=native_result("E01",namespace,plan,payload=R(state=C("unresolved-analytic-drawing"),globalInfeasibilityProved=C(False),
        reason=C("No proposed construction satisfied its actual anatomical and declared hard constraints.")),construction=R(trials=V("trials"),sourceNativeConstruction=G(V("construction_context"),"/retained"),knowledgeCooperation=G(V("visual_knowledge"),"/retained")))
    body=L(values,T(Q("gt",Len(V("feasible")),C(0)),selected,Merge(unresolved,R(state=C("unresolved-analytic-drawing")))))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":body}
