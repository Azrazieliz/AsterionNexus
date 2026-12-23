"""Direct 3D shape cooperation with a signed, compatible K04 file."""
from .construction_native import and_
from .production_native import scoped_request
from .resolver_native import bind, compare, const, function, get, record, require, var


def style_contract():
    from ..knowledge_providers import ordinary_contract
    return ordinary_contract("style","apply",["native","protectedFeatures","seed"],
        ["native","protectedFeatures","receiverModified"],nullable=["seed"])


def style_slot():
    return {"id":"styleSource","label":"3D-compatible Art Style","semanticRole":"asterion:style/native",
        "multiple":False,"required":False,"operation":"style.apply","requiredProfile":"K04","requiredContract":style_contract()}


def style_functions(namespace, preparation):
    style,asset,requirements,seed=map(var,("style","asset","requirements","seed"))
    projection=var("projection");reply=var("reply");result=get(reply,"/result")
    # A component cage needs eight controls. Actual available numeric work
    # and simultaneous native bytes are still subject to the shared grant.
    capacity=preparation["maximumComponents"]*8
    return {"geometry.style.construct":function(["style","asset","requirements","seed"],bind([
        ("admitted",require(and_(compare("ne",get(style,"/namespace"),const(namespace)),
            compare("ne",get(style,"/revision"),const("self")),
            compare("eq",get(style,"/operation"),const("style.apply"))),const(True),"exact independently owned K04 scope")),
        ("projection",{"op":"geometry.prepare-style-cage","asset":asset,"native":requirements,
            "argument":const({"maximumStyleControls":capacity})}),
        ("reply",{"op":"native.invoke","request":scoped_request(style,operation=const("style.apply"),
            expectedProfile=const("K04"),expectedRequiredContract=const(style_contract()),
            inputs=record(native=get(projection,"/native"),protectedFeatures=get(projection,"/protected"),seed=seed))}),
        ("witness",require(and_(compare("eq",get(reply,"/namespace"),get(style,"/namespace")),
            compare("eq",get(reply,"/revision"),get(style,"/revision")),
            compare("eq",get(result,"/protectedFeatures"),get(projection,"/protected")),
            compare("eq",get(result,"/receiverModified"),const(False))),
            record(namespace=get(reply,"/namespace"),revision=get(reply,"/revision"),mechanism=get(reply,"/mechanism"),
                receiverTrainingRequired=const(False)),"actual clipped K04 invocation does not change authorization or protected scope")),
        ("shaped",{"op":"geometry.apply-style-cage","asset":asset,"native":projection,"argument":get(result,"/native")}),
    ],record(asset=get(var("shaped"),"/asset"),changes=get(var("shaped"),"/changes"),source=var("witness"),
        derivedVertexNormals=get(var("shaped"),"/derivedVertexNormals"),
        canonicalWrite=const(False),sourceCaptureEquivalence=const(False))))}
