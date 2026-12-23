"""Typed E04 anchor event gate shared by finite and journaled production."""
from .construction_native import all_, and_, or_
from .production_native import length, native_invocation
from .resolver_native import bind, branch, call, compare, const, function, get, get_or, map_, record, require, var


def event_functions(namespace, entry):
    requested, prior = var("requested"), var("prior")
    requirements, animated, solved = var("requirements"), var("animated"), var("solved")
    part=var("nativeVisibilityPart")
    appearance=record(components=map_(get_or(animated,"/components",get(animated,"/parts",[])),"nativeVisibilityPart",
        record(id=get(part,"/id"),material=get(part,"/material",None),faceMaterials=get(part,"/faceMaterials",None),
            faces=get_or(part,"/triangles",get(part,"/faces",[])),colors=get(part,"/colors",None),
            uv=get(part,"/uv",None),texcoords=get(part,"/texcoords",None),
            faceCount=length(get_or(part,"/triangles",get(part,"/faces",[]))))),materials=get(animated,"/materials",[]))
    certificate = get(native_invocation(namespace, entry, record(
        requirements=requirements, timeline=get(animated, "/timeline"),
        geometry=get(solved, "/collisionGeometry"), certified=get(solved, "/frames"), view=var("view"), viewport=var("viewport"),
        appearance=appearance)), "/result")
    ratio=lambda value:{"op":"rational","value":value}
    complete_window=lambda endpoint:{"op":"not","value":all_(var("times"),"clock",compare("ne",
        ratio(var("clock")),ratio(get(var("window"),"/"+endpoint))))}
    return {
        "spatial.events.schedule": function(["requirements", "times"],branch(compare("eq", requirements, const(None)),const(True),
            all_(requirements,"event",branch(compare("eq",get(var("event"),"/schema"),const("asterion.spatial-anchor-action-program/1")),
                all_(get(var("event"),"/actions"),"action",bind([("window",get(var("action"),"/window"))],
                    and_(complete_window("start"),complete_window("end")))),
                all_(get(var("event"),"/windows"),"window",and_(complete_window("start"),complete_window("end"))))))),
        "spatial.events.requirements": function(["requested", "prior"],
            branch(compare("eq", prior, const(None)), requested, bind([
                ("old", get(prior, "/spatialEvents/requirements", None)),
                ("preserved", require(or_(compare("eq", requested, const(None)),
                    compare("eq", requested, var("old"))), const(True),
                    "spatial-correction-cannot-replace-retained-event-obligations")),
            ], var("old")))),
        "spatial.events.observe": function(["requirements", "animated", "solved", "view", "viewport"],
            branch(compare("eq", requirements, const(None)), const(None), bind([
                ("nonempty", require(and_(compare("gt", length(requirements), const(0)),
                    compare("eq", get(animated, "/timeline/coordinateProofBinding/complete"), const(True))),
                    const(True), "typed-spatial-events-need-actual-complete-renderer-trajectory")),
                ("observed", certificate),
            ], record(schema=const("asterion.spatial-event-observation/1"),
                requirements=requirements, observation=var("observed"),
                bindingDigest={"op":"digest", "domain":"owned-E04-spatial-typed-events/v1", "value":record(
                    coordinatePath=get(animated, "/timeline/coordinatePath"), clocks=get(animated, "/timeline/times"),
                    geometry=get(solved, "/collisionGeometry"), requirements=requirements, view=var("view"), viewport=var("viewport"),
                    appearance=appearance, observed=var("observed"))})))),
        "spatial.events.complete": function(["events"], branch(compare("eq", var("events"), const(None)), const(True),
            get(var("events"), "/observation/complete"))),
    }
