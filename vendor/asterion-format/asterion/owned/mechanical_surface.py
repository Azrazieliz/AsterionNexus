"""Compile file-owned surface/rig correspondence into actual mechanics terms.

Every emitted world-position expression comes from the actual native mesh,
complete skin influences, morph state and coordinate bindings. No collision
proxy or unverified caller triangle replaces the original surface. This is
source construction of the portable owned program, not a host scene model.
"""
from __future__ import annotations

import math

from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,filter_,concat,merge,require,function
from .production_native import arithmetic,integer,length
from .construction_native import range_,flat,fold,and_,kind_is


def scalar(value):
    return record(op=const("constant"),value=value)


def term(op,*args):
    return record(op=const(op),args=array(*args))


def keyed(value):
    return {"op":"digest","domain":"actual-mechanical-binding-v1","value":value}


def optional(table,key):
    return {"op":"get","value":table,"path":concat(const("/"),key),"default":const(None)}


def surface_functions():
    functions={}
    binding=var("binding")
    normalized=branch(compare("eq",get(binding,"/kind"),const("component")),
        record(kind=get(binding,"/kind"),id=get(binding,"/id"),vertex=get(binding,"/vertex"),axis=get(binding,"/axis"),frame=get(binding,"/frame"),unit=get(binding,"/unit")),
        branch(compare("eq",get(binding,"/path"),const("rotation-axis-lift")),
            record(kind=get(binding,"/kind"),id=get(binding,"/id"),path=get(binding,"/path"),axis=get(binding,"/axis"),
                frame=get(binding,"/frame"),unit=get(binding,"/unit"),maximumAbsRadians=get(binding,"/maximumAbsRadians")),
            branch(compare("eq",get(binding,"/path"),const("rotation-log-factor")),
                record(kind=get(binding,"/kind"),id=get(binding,"/id"),path=get(binding,"/path"),axis=get(binding,"/axis"),
                    frame=get(binding,"/frame"),unit=get(binding,"/unit"),factor=get(binding,"/factor"),maximumRadiusRadians=get(binding,"/maximumRadiusRadians")),
                record(kind=get(binding,"/kind"),id=get(binding,"/id"),path=get(binding,"/path"),axis=get(binding,"/axis"),frame=get(binding,"/frame"),unit=get(binding,"/unit")))))
    functions["surface.binding-normalized"] = function(["binding"],normalized)
    functions["surface.binding-key"] = function(["binding"],keyed(normalized))
    functions["surface.binding-index"] = function(["bindings"],{"op":"object","entries":map_(range_(length(var("bindings"))),"index",
        array(call("surface.binding-key",at(var("bindings"),var("index"))),record(binding=call("surface.binding-normalized",at(var("bindings"),var("index"))),sourceBinding=at(var("bindings"),var("index")),index=var("index"))))})
    functions["surface.coordinate"] = function(["index","requested","original"],bind([
        ("found",optional(var("index"),call("surface.binding-key",var("requested")))),
    ],branch(compare("eq",var("found"),const(None)),scalar(var("original")),
        require(compare("eq",get(var("found"),"/binding"),var("requested")),record(op=const("coordinate"),index=get(var("found"),"/index")),"exact-native-coordinate-identity-after-key-lookup"))))
    matrix_value=branch(var("column_major"),at(at(var("actual"),var("column")),var("row")),at(at(var("actual"),var("row")),var("column")))
    matrix_rows=map_(range_(const(4)),"row",map_(range_(const(4)),"column",scalar(matrix_value)))
    functions["surface.matrix"] = function(["actual","column_major"],matrix_rows)
    functions["surface.identity"] = function([],const([[{"op":"constant","value":float(row==column)} for column in range(4)] for row in range(4)]))
    functions["surface.multiply"] = function(["left","right"],map_(range_(const(4)),"row",map_(range_(const(4)),"column",
        record(op=const("add"),args=map_(range_(const(4)),"k",term("mul",at(at(var("left"),var("row")),var("k")),at(at(var("right"),var("k")),var("column"))))))))
    linear=map_(range_(const(3)),"axis",term("mul",at(at(var("matrix"),var("row")),var("axis")),at(var("point"),var("axis"))))
    homogeneous=at(at(var("matrix"),var("row")),const(3))
    transformed=record(op=const("add"),args=concat(linear,array(homogeneous)))
    functions["surface.transform"] = function(["matrix","point"],map_(range_(const(3)),"row",transformed))
    joint=var("joint")
    angle_rotation=bind([("axis",get(joint,"/axis")),("angle",get(joint,"/angle")),
        ("norm",arithmetic("sqrt",fold(var("axis"),"value",const(0.),arithmetic("add",var("acc"),arithmetic("mul",var("value"),var("value")))))),
        ("axis_valid",require(and_(compare("eq",length(var("axis")),const(3)),compare("gt",var("norm"),const(0.))),const(True),"actual-native-angle-axis")),
        ("limits",get(joint,"/limits",None)),
        ("limits_valid",require(branch(compare("eq",var("limits"),const(None)),const(True),and_(compare("eq",length(var("limits")),const(2)),
            compare("ge",var("angle"),at(var("limits"),const(0))),compare("le",var("angle"),at(var("limits"),const(1))))),const(True),"actual-original-joint-limit")),
        ("half",arithmetic("mul",var("angle"),const(0.5)))],
        concat(map_(var("axis"),"value",arithmetic("mul",arithmetic("div",var("value"),var("norm")),arithmetic("sin",var("half")))),array(arithmetic("cos",var("half")))))
    functions["surface.rotation"] = function(["joint"],branch(compare("ne",get(joint,"/rotation",None),const(None)),get(joint,"/rotation"),
        branch(compare("ne",get(joint,"/angle",None),const(None)),angle_rotation,const([0.,0.,0.,1.]))))
    def joint_value(path,axis,unit):
        original=call("surface.rotation",joint) if path=="rotation" else get(joint,"/"+path,[0.,0.,0.] if path=="translation" else [1.,1.,1.])
        return call("surface.coordinate",var("index"),record(kind=const("joint"),id=get(joint,"/id"),path=const(path),axis=const(axis),frame=const("local"),unit=const(unit)),
            at(original,const(axis)))
    log=array(*(call("surface.coordinate",var("index"),record(kind=const("joint"),id=get(joint,"/id"),
        path=const("rotation-log"),axis=const(axis),frame=const("local"),unit=const("rad")),const(0.)) for axis in range(3)))
    raw=array(*(joint_value("rotation",axis,"unit") for axis in range(4)))
    coordinate_terms=lambda value:{"op":"filter","value":value,"itemName":"value",
        "body":compare("eq",get(var("value"),"/op"),const("coordinate"))}
    has_log=compare("gt",length(coordinate_terms(var("log"))),const(0))
    lift=get(joint,"/rotationAxisLift",None)
    lifted_binding=record(kind=const("joint"),id=get(joint,"/id"),path=const("rotation-axis-lift"),axis=get(var("lift"),"/axis"),
        frame=const("local"),unit=const("rad"),maximumAbsRadians=get(var("lift"),"/maximumAbsRadians"))
    functions["surface.rotation-lift"]=function(["joint","index"],bind([("lift",lift)],branch(
        compare("eq",var("lift"),const(None)),const(None),bind([
            ("coordinate",call("surface.coordinate",var("index"),lifted_binding,const(0.))),
        ],branch(compare("eq",get(var("coordinate"),"/op"),const("coordinate")),
            record(scope=var("lift"),coordinate=var("coordinate"),referenceQuaternion=call("surface.rotation",joint)),const(None))))))
    grants=get(joint,"/rotationLogFactors",None)
    factor=var("factor")
    factor_index=get(factor,"/factor")
    chart_log=map_(range_(const(3)),"axis",call("surface.coordinate",var("index"),record(
        kind=const("joint"),id=get(joint,"/id"),path=const("rotation-log-factor"),factor=factor_index,axis=var("axis"),
        frame=const("local"),unit=const("rad"),maximumRadiusRadians=get(factor,"/maximumRadiusRadians")),const(0.)))
    functions["surface.rotation-chain"]=function(["joint","index"],bind([("grants",grants)],branch(
        compare("eq",var("grants"),const(None)),const(None),bind([
            ("factors",map_(var("grants"),"factor",record(scope=factor,log=chart_log))),
            ("bound",fold(var("factors"),"factor",const(0),integer("add",var("acc"),length(coordinate_terms(get(factor,"/log")))))),
        ],branch(compare("gt",var("bound"),const(0)),
            require(and_(compare("eq",length(var("factors")),const(2)),compare("eq",get(at(var("factors"),const(0)),"/scope/factor"),const(0)),
                compare("eq",get(at(var("factors"),const(1)),"/scope/factor"),const(1)),compare("eq",get(joint,"/limits",None),const(None))),
                record(factors=var("factors"),referenceQuaternion=call("surface.rotation",joint)),"actual-bounded-ordered-native-local-rotation-factors"),
            const(None))))))
    zero_rotation=const([0.,0.,0.,1.])
    functions["surface.rotation-log"]=function(["joint","index"],bind([
        ("log",log),("lifted",call("surface.rotation-lift",joint,var("index"))),
    ],branch(compare("ne",var("lifted"),const(None)),
        require(compare("eq",has_log,const(False)),map_(range_(const(3)),"axis",
            branch(compare("eq",var("axis"),get(var("lifted"),"/scope/axis")),get(var("lifted"),"/coordinate"),scalar(const(0.)))),
            "separate-principal-chart-and-unwrapped-joint-coordinate-ownership"),
        branch(has_log,var("log"),const(None)))))
    a0,a1,a2,a3=(at(var("reference"),const(i)) for i in range(4))
    x0,x1,x2,x3=(at(var("increment"),const(i)) for i in range(4))
    mul=lambda a,z:term("mul",a,z)
    plus=lambda *args:term("add",*args)
    neg=lambda v:term("neg",v)
    product=array(plus(mul(a3,x0),mul(a0,x3),mul(a1,x2),neg(mul(a2,x1))),
        plus(mul(a3,x1),mul(a1,x3),mul(a2,x0),neg(mul(a0,x2))),
        plus(mul(a3,x2),mul(a2,x3),mul(a0,x1),neg(mul(a1,x0))),
        plus(mul(a3,x3),neg(mul(a0,x0)),neg(mul(a1,x1)),neg(mul(a2,x2))))
    functions["surface.rotation-product"]=function(["reference","increment"],product)
    functions["surface.local-log-increment"]=function(["log"],bind([
        ("half",map_(var("log"),"coordinate",mul(scalar(const(0.5)),var("coordinate")))),
        ("norm2",record(op=const("add"),args=map_(var("half"),"coordinate",mul(var("coordinate"),var("coordinate"))))),
    ],concat(map_(var("half"),"coordinate",mul(var("coordinate"),term("sinc-sqrt",var("norm2")))),
            array(term("cos-sqrt",var("norm2"))))))
    from_chain=bind([
        ("exclusive",require(and_(compare("eq",var("log"),const(None)),compare("eq",var("lifted"),const(None)),
            compare("eq",length(coordinate_terms(var("raw"))),const(0))),const(True),"one-ordered-native-rotation-authority-per-joint")),
        ("base",map_(get(var("chain"),"/referenceQuaternion"),"coordinate",scalar(var("coordinate")))),
        ("factors",get(var("chain"),"/factors")),
        ("intermediate",call("surface.rotation-product",var("base"),
            call("surface.local-log-increment",get(at(var("factors"),const(0)),"/log")))),
    ],call("surface.rotation-product",var("intermediate"),
        call("surface.local-log-increment",get(at(var("factors"),const(1)),"/log"))))
    from_log=bind([
        ("distinct",require(compare("eq",length(coordinate_terms(var("raw"))),const(0)),const(True),
            "one-local-joint-rotation-representation-per-retained-track")),
        ("half",map_(var("log"),"coordinate",mul(scalar(const(0.5)),var("coordinate")))),
        ("norm2",record(op=const("add"),args=map_(var("half"),"coordinate",mul(var("coordinate"),var("coordinate"))))),
        ("increment",concat(map_(var("half"),"coordinate",mul(var("coordinate"),term("sinc-sqrt",var("norm2")))),
            array(term("cos-sqrt",var("norm2"))))),
        ("rotation",call("surface.rotation",joint)),
        ("reference",map_(var("rotation"),"coordinate",scalar(var("coordinate")))),
    ],branch(compare("eq",var("rotation"),zero_rotation),var("increment"),product))
    from_lift=bind([
        ("distinct",require(compare("eq",length(coordinate_terms(var("raw"))),const(0)),const(True),
            "one-rotation-authority-with-unwrapped-native-axis")),
        ("half",mul(scalar(const(0.5)),get(var("lifted"),"/coordinate"))),
        ("increment",concat(map_(range_(const(3)),"axis",branch(compare("eq",var("axis"),get(var("lifted"),"/scope/axis")),
            term("sin",var("half")),scalar(const(0.)))),array(term("cos",var("half"))))),
        ("rotation",get(var("lifted"),"/referenceQuaternion")),
        ("reference",map_(var("rotation"),"coordinate",scalar(var("coordinate")))),
    ],branch(compare("eq",var("rotation"),zero_rotation),var("increment"),product))
    functions["surface.raw-joint-rotation"]=function(["joint","index"],bind([
        ("log",call("surface.rotation-log",joint,var("index"))),("raw",raw),
        ("lifted",call("surface.rotation-lift",joint,var("index"))),
        ("chain",call("surface.rotation-chain",joint,var("index"))),
    ],branch(compare("ne",var("chain"),const(None)),from_chain,
        branch(compare("ne",var("lifted"),const(None)),from_lift,
            branch(compare("ne",var("log"),const(None)),from_log,var("raw"))))))
    functions["surface.joint-envelope"] = function(["joint","index"],record(
        id=get(joint,"/id"),rawRotation=call("surface.raw-joint-rotation",joint,var("index")),
        rotationLog=call("surface.rotation-log",joint,var("index")),
        rotationLift=call("surface.rotation-lift",joint,var("index")),
        rotationChain=call("surface.rotation-chain",joint,var("index")),
        rotationLogMaximumRadians=get(joint,"/rotationChartLimitRadians",math.pi),
        scale=array(*(joint_value("scale",axis,"unit") for axis in range(3))),
        translation=array(*(joint_value("translation",axis,"m") for axis in range(3))),
        hingeAxis=get(joint,"/axis",None),hingeLimits=get(joint,"/limits",None),
        authoredEnvelope=get(joint,"/jointEnvelope",None)))
    q=var("q")
    x,y,z,w=(at(q,const(axis)) for axis in range(4))
    two,one,zero=scalar(const(2.)),scalar(const(1.)),scalar(const(0.))
    rotation=array(
        array(term("sub",one,term("mul",two,term("add",term("mul",y,y),term("mul",z,z)))),term("mul",two,term("sub",term("mul",x,y),term("mul",z,w))),term("mul",two,term("add",term("mul",x,z),term("mul",y,w)))),
        array(term("mul",two,term("add",term("mul",x,y),term("mul",z,w))),term("sub",one,term("mul",two,term("add",term("mul",x,x),term("mul",z,z)))),term("mul",two,term("sub",term("mul",y,z),term("mul",x,w)))),
        array(term("mul",two,term("sub",term("mul",x,z),term("mul",y,w))),term("mul",two,term("add",term("mul",y,z),term("mul",x,w))),term("sub",one,term("mul",two,term("add",term("mul",x,x),term("mul",y,y))))))
    functions["surface.local-joint"] = function(["joint","index"],bind([
        ("raw",call("surface.raw-joint-rotation",joint,var("index"))),
        ("norm",term("sqrt",record(op=const("add"),args=map_(var("raw"),"item",term("mul",var("item"),var("item")))))),
        ("q",map_(var("raw"),"item",term("div",var("item"),var("norm")))),
        ("rotation",rotation),("scale",array(*(joint_value("scale",axis,"unit") for axis in range(3)))),
        ("translation",array(*(joint_value("translation",axis,"m") for axis in range(3)))),
    ],concat(map_(range_(const(3)),"row",concat(map_(range_(const(3)),"column",term("mul",at(at(var("rotation"),var("row")),var("column")),at(var("scale"),var("column")))),
        array(at(var("translation"),var("row"))))),array(array(zero,zero,zero,one)))))
    parent=get(joint,"/parent",None)
    functions["surface.parent"] = function(["joint","joints"],branch(compare("eq",parent,const(None)),const(None),
        branch(kind_is(parent,"integer"),parent,
            at(require(compare("eq",length({"op":"filter","value":range_(length(var("joints"))),"itemName":"j","body":compare("eq",get(at(var("joints"),var("j")),"/id"),parent)}),const(1)),
                {"op":"filter","value":range_(length(var("joints"))),"itemName":"j","body":compare("eq",get(at(var("joints"),var("j")),"/id"),parent)},"actual-parent-joint-identity"),const(0)))))
    slot=var("slot")
    next_world=map_(range_(length(var("joints"))),"slot",branch(compare("ne",at(get(var("state"),"/world"),slot),const(None)),at(get(var("state"),"/world"),slot),bind([
        ("joint",at(var("joints"),slot)),("parent",call("surface.parent",joint,var("joints"))),
        ("ready",branch(compare("eq",var("parent"),const(None)),const(True),compare("ne",at(get(var("state"),"/world"),var("parent")),const(None)))),
    ],branch(var("ready"),bind([("local",call("surface.local-joint",joint,var("index")))],
        branch(compare("eq",var("parent"),const(None)),var("local"),call("surface.multiply",at(get(var("state"),"/world"),var("parent")),var("local")))),const(None)))))
    incomplete=lambda value:{"op":"filter","value":value,"itemName":"matrix","body":compare("eq",var("matrix"),const(None))}
    iteration={"op":"iterate","stateName":"state","initial":record(world=map_(var("joints"),"joint",const(None))),"maximum":length(var("joints")),
        "condition":compare("gt",length(incomplete(get(var("state"),"/world"))),const(0)),"body":record(world=next_world)}
    functions["surface.world-joints"] = function(["joints","index"],bind([("resolved",iteration)],
        require(get(var("resolved"),"/complete"),get(var("resolved"),"/state/world"),"actual-native-rig-is-acyclic-and-complete")))
    component=var("component")
    # `get` defaults below are actual expressions, not literal schema objects.
    final_world=and_(compare("eq",get(component,"/space",None),const("world")),compare("eq",get(component,"/deformation",None),const("final")))
    targets=branch(final_world,const([]),{"op":"get","value":component,"path":"/morphTargets","default":get(component,"/morph_targets",[])})
    weights=branch(final_world,const([]),{"op":"get","value":component,"path":"/morphWeights","default":{"op":"get","value":component,"path":"/morph_weights","default":map_(var("targets"),"target",const(0.))}})
    morphed=map_(range_(const(3)),"axis",record(op=const("add"),args=concat(array(scalar(at(at(get(component,"/vertices"),var("vertex")),var("axis")))),
        map_(range_(length(var("targets"))),"morph",branch(compare("eq",get(at(var("targets"),var("morph")),"/positions",None),const(None)),zero,
            term("mul",scalar(at(var("morph_weights"),var("morph"))),scalar(at(at(get(at(var("targets"),var("morph")),"/positions"),var("vertex")),var("axis")))))))))
    weighted_matrix=map_(range_(const(4)),"row",map_(range_(const(4)),"column",term("div",
        record(op=const("add"),args=map_(range_(length(var("weights"))),"influence",term("mul",scalar(at(var("weights"),var("influence"))),
            at(at(at(var("skin_matrices"),at(var("palette"),var("influence"))),var("row")),var("column"))))),scalar(var("weight_total")))))
    requested=record(kind=const("component"),id=get(component,"/id"),vertex=var("vertex"),axis=var("axis"),frame=const("world"),unit=const("m"))
    functions["surface.vertex"] = function(["component","vertex","index","skin_matrices"],bind([
        ("targets",targets),("morph_weights",weights),
        ("morph_extent",require(compare("eq",length(var("targets")),length(var("morph_weights"))),const(True),"complete-original-morph-weights")),
        ("point",morphed),
        ("skin",get(component,"/weights",[])),
        ("skin_extent",require(and_(compare("eq",length(get(component,"/joint_indices",[])),length(var("skin"))),
            {"op":"or","items":[compare("eq",length(var("skin")),const(0)),compare("eq",length(var("skin")),length(get(component,"/vertices")))]}),const(True),"complete-original-skin-attribute-rows")),
        ("matrix",branch(compare("eq",length(var("skin")),const(0)),
            branch(compare("eq",get(component,"/transform",None),const(None)),call("surface.identity"),call("surface.matrix",get(component,"/transform"),compare("eq",get(component,"/matrixConvention",None),const("column-major")))),
            bind([("weights",at(var("skin"),var("vertex"))),("palette",at(get(component,"/joint_indices"),var("vertex"))),
                ("paired",require(compare("eq",length(var("weights")),length(var("palette"))),const(True),"complete-actual-skin-influences")),
                ("nonnegative",require(compare("eq",length({"op":"filter","value":var("weights"),"itemName":"weight","body":
                    {"op":"not","value":and_(compare("ge",var("weight"),const(0.)),compare("le",var("weight"),const(1.)))}}),const(0)),const(True),"actual-skin-influences-are-nonnegative")),
                ("weight_total",fold(var("weights"),"weight",const(0.),arithmetic("add",var("acc"),var("weight")))),
                ("positive",require(and_(compare("gt",var("weight_total"),const(0.)),compare("le",arithmetic("abs",arithmetic("sub",var("weight_total"),const(1.))),const(1e-5))),const(True),"complete-skin-weight-normalization-with-native-display-admission")),
            ],weighted_matrix))),
        ("world",call("surface.transform",var("matrix"),var("point"))),
    ],map_(range_(const(3)),"axis",bind([("found",optional(var("index"),call("surface.binding-key",requested)))],
        branch(compare("eq",var("found"),const(None)),at(var("world"),var("axis")),
            require(compare("eq",get(var("found"),"/binding"),requested),record(op=const("coordinate"),index=get(var("found"),"/index")),"exact-final-surface-coordinate-after-key-lookup"))))))
    authored=get(var("motion"),"/expressionSurfaces",[])
    selected=filter_(authored,"entry",compare("eq",get(var("entry"),"/component"),get(component,"/id")))
    functions["surface.expression-source"]=function(["motion","component"],bind([
        ("rows",selected),
    ],branch(compare("eq",length(var("rows")),const(0)),const(None),
        require(compare("eq",length(var("rows")),const(1)),get(at(var("rows"),const(0)),"/positions"),
            "unique-authored-original-expression-surface"))))
    functions["surface.geometry"] = function(["scene","motion"],bind([
        ("units",require(and_(compare("eq",get(var("scene"),"/lengthUnit"),const("m")),
            compare("in",get(var("scene"),"/matrixConvention"),const(["row-major","column-major"])),
            compare("in",get(var("scene"),"/componentCoordinates"),const(["bind-world","final-world"])),
            compare("in",get(var("scene"),"/skinConvention"),const(["world-joint-times-inverse-bind","already-posed-source-retained"]))),const(True),"actual-source-coordinate-and-skin-convention")),
        ("index",call("surface.binding-index",get(var("motion"),"/bindings"))),
        ("joints",get(var("scene"),"/joints",[])),("world",call("surface.world-joints",var("joints"),var("index"))),
        ("inverse",get(var("scene"),"/inverse_bind_matrices",[])),
        ("complete_inverse",require(compare("eq",length(var("world")),length(var("inverse"))),const(True),"all-original-inverse-bind-matrices-retained")),
        ("skin_matrices",map_(range_(length(var("world"))),"joint",call("surface.multiply",at(var("world"),var("joint")),
            call("surface.matrix",at(var("inverse"),var("joint")),compare("eq",get(var("scene"),"/matrixConvention",None),const("column-major")))))),
        ("assembled",fold(get(var("scene"),"/components"),"component",record(vertices=const([]),triangles=const([])),bind([
            ("offset",length(get(var("acc"),"/vertices"))),
            ("physics",at(get(var("motion"),"/surfacePhysics"),get(component,"/id"))),
            ("expression",call("surface.expression-source",var("motion"),component)),
            ("expression_extent",require(branch(compare("eq",var("expression"),const(None)),const(True),
                compare("eq",length(var("expression")),length(get(component,"/vertices")))),const(True),
                "complete-original-expression-surface-incidence")),
            ("thickness",require(compare("ge",get(var("physics"),"/thickness"),const(0.)),get(var("physics"),"/thickness"),"actual-owned-surface-thickness")),
            ("vertices",map_(range_(length(get(component,"/vertices"))),"vertex",record(id=record(component=get(component,"/id"),vertex=var("vertex")),
                source=record(component=get(component,"/id"),vertex=var("vertex")),position=branch(compare("eq",var("expression"),const(None)),call("surface.vertex",component,var("vertex"),
                    var("index"),var("skin_matrices")),at(var("expression"),var("vertex")))))),
            ("triangles",map_(range_(length(get(component,"/triangles"))),"primitive",merge(record(id=record(component=get(component,"/id"),triangle=var("primitive")),
                source=record(component=get(component,"/id"),triangle=var("primitive")),thickness=var("thickness"),
                vertices=map_(at(get(component,"/triangles"),var("primitive")),"vertex",require(compare("lt",var("vertex"),length(get(component,"/vertices"))),
                    integer("add",var("offset"),var("vertex")),"actual-native-face-vertex-index"))),
                branch(and_({"op":"or","items":[compare("ne",get(var("motion"),"/liquidChannel/materialIncidence",None),const(None)),
                    compare("ne",get(var("motion"),"/liquidChannel/wetTopology",None),const(None))]},
                    compare("eq",get(component,"/id"),get(var("motion"),"/liquidChannel/component",None))),
                    record(sourceMaterial=branch(compare("eq",get(component,"/faceMaterials",None),const(None)),
                        get(component,"/material",None),at(get(component,"/faceMaterials"),var("primitive")))),const({}))))),
        ],record(vertices=concat(get(var("acc"),"/vertices"),var("vertices")),triangles=concat(get(var("acc"),"/triangles"),var("triangles")))))),
    ],merge(record(schema=const("asterion.mechanical-collision-geometry/1"),positionUnit=const("m"),frame=const("world"),
        sourceBindings=get(var("motion"),"/bindings"),surfacePhysics=get(var("motion"),"/surfacePhysics"),
        jointEnvelopes=map_(var("joints"),"joint",call("surface.joint-envelope",var("joint"),var("index"))),
        sourceFrame=get(var("scene"),"/frame"),sourceLengthUnit=get(var("scene"),"/lengthUnit"),
        sourceSkinConvention=get(var("scene"),"/skinConvention"),worldMapping=const("identity-on-the-declared-native-scene-world-coordinates")),
        merge(var("assembled"),branch(compare("eq",length(authored),const(0)),const({}),
            record(expressionPoseComponents=map_(authored,"entry",get(var("entry"),"/component"))))))))
    return functions
