"""Lower verified native face anchors to real world gap/friction equations."""
from .construction_native import and_, range_
from .production_native import arithmetic, length
from .resolver_native import array, at, bind, branch, call, compare, const, filter_, function, get, map_, record, require, var


def binding_functions():
    definitions={}
    define=lambda name,args,body:definitions.update({"contact."+name:function(args,body)})
    expr=lambda op,*args:record(op=const(op),args=array(*args))
    a,z,i=map(var,("a","z","axis"))
    define("dot",["a","z"],record(op=const("add"),args=map_(range_(const(3)),"axis",expr("mul",at(a,i),at(z,i)))))
    define("diff",["a","z"],map_(range_(const(3)),"axis",expr("sub",at(a,i),at(z,i))))
    ai=lambda v,j:at(v,const(j))
    define("cross",["a","z"],array(*[expr("sub",expr("mul",ai(a,j),ai(z,k)),expr("mul",ai(a,k),ai(z,j)))
        for j,k in ((1,2),(2,0),(0,1))]))
    anchor=var("anchor"); geometry=var("geometry"); corners=var("corners"); weights=var("weights")
    chosen=filter_(get(geometry,"/triangles"),"face",and_(compare("eq",get(var("face"),"/source/component"),get(anchor,"/component")),
        compare("eq",get(var("face"),"/source/triangle"),get(anchor,"/triangle"))))
    weight=at(weights,var("corner"))
    point=map_(range_(const(3)),"axis",record(op=const("add"),args=map_(range_(const(3)),"corner",
        expr("mul",record(op=const("constant"),value=weight),at(at(corners,var("corner")),i)))))
    define("anchor",["geometry","anchor"],bind([
        ("matches",chosen),
        ("face",at(require(compare("eq",length(var("matches")),const(1)),var("matches"),
            "actual-independent-contact-face-incidence"),const(0))),
        ("weights",get(anchor,"/barycentric")),
        ("admission",require(and_(compare("eq",length(weights),const(3)),
            *[compare("ge",at(weights,const(j)),const(0.)) for j in range(3)],
            compare("le",arithmetic("abs",arithmetic("sub",arithmetic("add",*[at(weights,const(j)) for j in range(3)]),const(1.))),
                const(1e-12))),const(True),"actual-nonnegative-contact-barycentric-partition")),
        ("corners",map_(get(var("face"),"/vertices"),"vertex",get(at(get(geometry,"/vertices"),var("vertex")),"/position")))],
        record(point=point,corners=corners,radius=get(var("face"),"/thickness"),selected=get(var("face"),"/source"))))
    fixed_normal=var("edge_normal")
    fixed=compare("ne",fixed_normal,const(None))
    define("geometry-with-edge-policy",["geometry","anchors","edge_normal","axial"],bind([
        ("first",call("contact.anchor",geometry,get(var("anchors"),"/first"))),
        ("second",call("contact.anchor",geometry,get(var("anchors"),"/second"))),
        ("independent",require(compare("ne",get(var("first"),"/selected"),get(var("second"),"/selected")),
            const(True),"actual-two-distinct-native-contact-faces")),
        ("triangle",get(var("second"),"/corners")),
        ("e1",call("contact.diff",ai(var("triangle"),1),ai(var("triangle"),0))),
        ("e2",call("contact.diff",ai(var("triangle"),2),ai(var("triangle"),0))),
        ("cross",call("contact.cross",var("e1"),var("e2"))),
        ("magnitude",expr("sqrt",call("contact.dot",var("cross"),var("cross"))))],
        record(normal=branch(fixed,map_(fixed_normal,"axisValue",record(op=const("constant"),value=var("axisValue"))),
            map_(var("cross"),"axisValue",expr("div",var("axisValue"),var("magnitude")))),
            displacement=call("contact.diff",get(var("first"),"/point"),get(var("second"),"/point")),
            offset=record(op=const("constant"),value=arithmetic("neg",arithmetic("add",get(var("first"),"/radius"),get(var("second"),"/radius")))),
            scope=record(first=get(var("first"),"/selected"),second=get(var("second"),"/selected"),
                anchors=var("anchors"),frame=const("world"),units=const("m"),
                normal=branch(fixed,branch(var("axial"),const("oriented-first-cross-second-edge-in-prescribed-axial-frame"),
                    const("oriented-first-cross-second-edge")),const("oriented-second-face"))))))
    define("geometry",["geometry","anchors"],call("contact.geometry-with-edge-policy",
        geometry,var("anchors"),const(None),const(False)))

    # Rotating impact rows are one-shot event templates, not sustained
    # constraints. A discovery child receives exactly the transient rows
    # named by its signed law. Ordinary rows are NEVER dropped to make
    # discovery fit: the native solver rejects unsupported simultaneous
    # constraints instead. With no new discovery, original geometry rows
    # remain available for separately checked departure from a prior hit.
    catalog=var("catalog");discovery=var("discovery");row=var("row")
    schema=get(row,"/friction/frame/schema",None)
    transient=compare("in",schema,const(["asterion.native-proper-carrier-finite-impact/1",
        "asterion.native-independent-axial-finite-impact/1","asterion.native-independent-pivot-finite-impact/1"]))
    named=branch(compare("eq",get(discovery,"/constraint",None),const(None)),
        map_(get(discovery,"/contacts",[]),"member",get(var("member"),"/constraint")),array(get(discovery,"/constraint")))
    keep=branch(transient,compare("in",get(row,"/id"),named),const(True))
    define("scope-discovery-catalog",["catalog","discovery"],branch(
        compare("eq",discovery,const(None)),catalog,filter_(catalog,"row",keep)))
    return definitions
