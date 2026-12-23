"""Pinned spatial trajectory correction without replacing unaffected native intervals."""
from .construction_native import and_
from .production_native import length, scoped_request
from .resolver_native import at, bind, compare, const, function, get, map_, record, require, var


def spatial_correction_functions(namespace, operation):
    edit, handle, prior, solved = map(var, ("edit", "handle", "prior", "solved"))
    loaded = bind([
        ("schema", require(compare("eq", get(edit,"/schema"), const("asterion.spatial-animation-correction/1")),
            const(True),"typed-spatial-animation-correction")),
        ("handle", get(edit,"/source")),
        ("scope", require(and_(compare("eq",get(handle,"/namespace"),const(namespace)),
            compare("ne",get(handle,"/revision"),const("self"))), const(True),"exact-spatial-producer-revision")),
        ("result", {"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const("/payload"))}),
        ("prior", get(at(require(and_(get(var("result"),"/complete"),compare("eq",length(get(var("result"),"/records")),const(1))),
            get(var("result"),"/records"),"exact-retained-spatial-result"),const(0)),"/value")),
    ], require(and_(compare("eq",get(prior,"/spatialRevision/schema"),const("asterion.spatial-animation-native-state/1")),
        compare("eq",get(prior,"/spatialRevision/producer"),const(operation)),get(prior,"/mechanicalResult/converged")),
        prior,"compatible-converged-spatial-correction-source"))
    gate = bind([
        ("pins",map_(var("observations"),"source",get(var("source"),"/pin"))),
        ("same_sources",require(compare("eq",var("pins"),get(prior,"/spatialRevision/motionPins")),const(True),
            "spatial-correction-must-preserve-the-actual-Motion-source-revisions")),
        ("view",require(compare("eq",var("view"),get(prior,"/view")),const(True),"temporal-correction-cannot-replace-the-camera")),
        ("observed",{"op":"geometry.verify-spatial-edit","request":record(
            previous=get(prior,"/mechanicalResult"),proposal=solved,oldMotion=get(prior,"/mechanicalPlan"),
            motion=var("motion"),firstStep=get(edit,"/firstStep"),lastStepExclusive=get(edit,"/lastStepExclusive"))}),
    ],record(source=get(edit,"/source"),verified=var("observed")))
    return {"spatial.edit.source":function(["edit"],loaded),
        "spatial.edit.verify":function(["edit","prior","solved","motion","observations","view"],gate)}
