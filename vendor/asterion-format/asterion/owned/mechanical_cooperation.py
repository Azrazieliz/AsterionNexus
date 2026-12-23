"""Owned E04 construction of actual K06 receiving state and correspondences.

Every source operation, native prototype, role record, unit, frame and channel
is retained. New task-local geometry is passed as a typed native value; this
compiler never mints a file revision or substitutes prompts for native laws.
"""
from __future__ import annotations

from .resolver import object_schema
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import arithmetic,integer,length
from .construction_native import range_,flat,fold,and_,or_,kind_is


def cooperation_schema(limits):
    number={"type":"number","maxDigits":20}
    positive={**number,"minimum":1e-12}
    integer_={"type":"integer","minimum":0,"maxDigits":20}
    label={"type":"string","minLength":1,"maxLength":limits["label_bytes"]}
    arr=lambda row,n,minimum=0:{"type":"array","items":row,"minItems":minimum,"maxItems":n}
    nullable=lambda row:{"oneOf":[{"type":"null"},row]}
    units={"oneOf":[label,arr(label,limits["coordinates"],1)]}
    period=object_schema({"numerator":{**integer_,"minimum":1},"denominator":{**integer_,"minimum":1}})
    state_units=object_schema({"coordinate":units,"velocity":units,"force":units})
    locator={"oneOf":[object_schema({"kind":{"const":"position"}}),
        object_schema({"kind":{"const":"point"},"index":integer_}),
        object_schema({"kind":{"const":"mesh-vertex"},"vertex":integer_}),
        object_schema({"kind":{"const":"command-control"},"command":integer_,"coordinate":{"enum":["point","control","control1","control2"]}}),
        object_schema({"kind":{"const":"triangle-barycentric"},"triangle":integer_,"barycentric":arr(number,3,3)})]}
    row={"oneOf":[object_schema({"sourceTriangle":integer_,"receiverVertex":integer_}),
        object_schema({"sourceTriangle":integer_,"barycentric":arr(number,3,3),"target":locator}),
        object_schema({"weights":arr(object_schema({"index":integer_,"weight":number}),limits["vertices"],1),"target":locator})]}
    role=object_schema({"id":label,"kind":{"enum":["component","joint"]},"source":label,"role":label,"units":units,
        "localFrame":object_schema({"basis":arr(arr(number,3,2),3,2),"layout":{"const":"columns"}}),
        "responseUnits":nullable(object_schema({"stiffness":units,"damping":units})),"stateLawUnits":nullable(state_units),
        "evidence":arr(label,limits["evidence"],1)})
    mapping=object_schema({"driver":label,"receiverRole":label,"sourceRecord":label,"sourceRole":label,
        "sourceUnits":units,"receiverUnits":units,"quantityUnitScale":positive,"positionUnitScale":positive,"forceUnitScale":nullable(positive),
        "sourceStateLawUnits":nullable(state_units),"receiverStateLawUnits":nullable(state_units),
        "sourceOrigin":nullable(locator),"receiverOrigin":nullable(locator),
        "sourceLengthAnchors":arr(locator,2),"receiverLengthAnchors":arr(locator,2),
        "receiverChannels":arr({**integer_,"maximum":limits["coordinates"]-1},limits["coordinates"],1),
        "method":{"enum":["basis","barycentric","uv","cage"]},"rows":arr(row,limits["vertices"]),
        "sourceUVSet":nullable(label),"receiverUVSet":nullable(label),"evidence":arr(label,limits["evidence"],1)})
    return {"velocityUnits":arr(label,limits["coordinates"],1),"forceUnits":arr(label,limits["coordinates"],1),
        "receiverRoles":arr(role,limits["receiver_roles"]),
        "motionCorrespondences":arr(object_schema({"source":{**integer_,"maximum":limits["motion_sources"]-1},
            "bindings":arr(mapping,limits["motion_drivers"],1),"periods":arr(object_schema({"driver":label,"period":period}),limits["motion_drivers"]),
            "evidence":arr(label,limits["evidence"],1)}),limits["motion_sources"])}


def scalar_functions():
    functions={}
    expression=var("expression")
    operations=("add","sub","mul","div","neg","sqrt","sin","cos","exp","log","atan2","min","max","sinc-sqrt","cos-sqrt")
    numerical=const(None)
    for operation in reversed(operations):
        if operation in ("add","mul","min","max"):
            initial=const(0.) if operation=="add" else const(1.) if operation=="mul" else at(var("arguments"),const(0))
            computed=fold(var("arguments"),"argument",initial,arithmetic(operation,var("acc"),var("argument")))
        else:
            arity=1 if operation in ("neg","sqrt","sin","cos","exp","log","sinc-sqrt","cos-sqrt") else 2
            computed=require(compare("eq",length(var("arguments")),const(arity)),
                arithmetic(operation,*(at(var("arguments"),const(i)) for i in range(arity))),"actual-source-mechanical-expression-arity")
        numerical=branch(compare("eq",get(expression,"/op"),const(operation)),computed,numerical)
    operation=bind([("arguments",map_(get(expression,"/args"),"argument",call("motion.scalar",var("argument"),var("q"),var("velocity"),var("time"))))],
        require(compare("in",get(expression,"/op"),const(list(operations))),numerical,"actual-source-mechanical-scalar-operator"))
    scalar=branch(kind_is(expression,"number"),expression,branch(compare("eq",get(expression,"/op"),const("constant")),get(expression,"/value"),
        branch(compare("eq",get(expression,"/op"),const("coordinate")),at(var("q"),get(expression,"/index")),
        branch(compare("eq",get(expression,"/op"),const("velocity")),at(var("velocity"),get(expression,"/index")),
        branch(compare("eq",get(expression,"/op"),const("time")),var("time"),operation)))))
    functions["motion.scalar"] = function(["expression","q","velocity","time"],scalar)
    return functions


def cooperation_functions(namespace,plan):
    functions=scalar_functions()
    expression=var("expression")
    source=var("source")
    def scope(handle):
        return {"op":"object","entries":{"op":"filter","value":{"op":"entries","value":handle},"itemName":"field",
            "body":and_(compare("in",at(var("field"),const(0)),const(["namespace","revision","lease","lease_epoch","generation","binding"])),
                compare("ne",at(var("field"),const(1)),const(None)))}}
    def foreign(operation,inputs):
        return {"op":"native.invoke","request":merge(scope(source),record(operation=operation,inputs=inputs))}
    def read(identity,handle=source):
        return {"op":"native.query","request":merge(scope(handle),record(operation=const("get"),kind=const("objects"),id=identity,limit=const(1)))}
    def one(page):
        return at(require(compare("eq",length(get(page,"/records")),const(1)),get(page,"/records"),"one-actual-pinned-Motion-native-record"),const(0))
    def native(record_):
        return {"op":"get","value":record_,"path":"/payload/native","default":get(record_,"/payload")}
    null_receivers=dict(receiver=const(None),correspondence=const(None),receiverState=const(None),correspondenceState=const(None))
    source_fields=foreign(get(source,"/operation"),record(start=const({"numerator":0,"denominator":1}),end=const({"numerator":1,"denominator":1}),
        drivers=get(source,"/drivers",None),periods=get(source,"/periods",None),intensities=get(source,"/intensities",None),**null_receivers))
    prototypes=map_({"op":"entries","value":get(var("profile"),"/payload/data/motion/retargeting/prototypes")},"entry",record(
        driver=at(var("entry"),const(0)),record=one(read(at(var("entry"),const(1))))))
    functions["motion.observe-source"] = function(["source"],bind([
        ("observed",source_fields),("pin",get(var("observed"),"/result/source")),
        ("pin_check",require(and_(compare("eq",get(var("pin"),"/namespace"),get(source,"/namespace")),
            compare("eq",get(var("pin"),"/revision"),get(source,"/revision"))),const(True),"exact-selected-Motion-profile-pin")),
        ("profile",one(read(get(var("pin"),"/object")))),("prototypes",prototypes),
    ],record(source=source,pin=var("pin"),profile=var("profile"),prototypes=var("prototypes"),observation=var("observed"),
        observationScope=const("native-law-query-on-explicit-unit-second-interval; no-scene-trajectory-accepted"))))
    functions["motion.observe-sources"] = function(["sources"],map_(var("sources"),"source",call("motion.observe-source",source)))

    scene,motion=var("scene"),var("motion")
    target=var("target")
    frame=branch(compare("eq",get(target,"/kind"),const("joint")),
        record(kind=const("joint-local"),joint=get(target,"/id"),scene=var("scene_digest"),sourceFrame=get(scene,"/frame")),
        record(kind=const("scene-world"),scene=var("scene_digest"),sourceFrame=get(scene,"/frame")))
    functions["motion.target-frame"] = function(["scene","scene_digest","target"],frame)
    annotation=var("annotation")
    selected={"op":"filter","value":branch(compare("eq",get(annotation,"/kind"),const("joint")),get(scene,"/joints",[]),get(scene,"/components")),
        "itemName":"candidate","body":compare("eq",get(var("candidate"),"/id"),get(annotation,"/source"))}
    source_key=lambda component,vertex:{"op":"digest","domain":"owned-Motion-receiver-vertex/v1","value":record(component=component,vertex=vertex)}
    joint_position=map_(range_(const(3)),"axis",call("motion.scalar",call("surface.coordinate",var("q_index"),
        record(kind=const("joint"),id=get(annotation,"/source"),path=const("translation"),axis=var("axis"),frame=const("local"),unit=const("m")),
        at(get(var("original"),"/translation"),var("axis"))),get(motion,"/initialCoordinates"),get(motion,"/initialVelocity"),const(0.)))
    geometry=branch(compare("eq",get(annotation,"/kind"),const("joint")),
        bind([("position",joint_position)],record(position=var("position"),points=array(var("position")))),
        record(vertices=map_(range_(length(get(var("original"),"/vertices"))),"vertex",at(var("world_vertices"),source_key(get(annotation,"/source"),var("vertex")))),faces=get(var("original"),"/triangles"),
            uvSets={"op":"get","value":var("original"),"path":"/texcoords","default":record(**{"0":get(var("original"),"/uv",[])})}))
    role=bind([("original",at(require(compare("eq",length(selected),const(1)),selected,"actual-receiving-role-source-identity"),const(0))),
        ("target",record(kind=get(annotation,"/kind"),id=get(annotation,"/source")))],
        merge(geometry,record(role=get(annotation,"/role"),frame=call("motion.target-frame",scene,var("scene_digest"),var("target")),
            units=get(annotation,"/units"),localFrame=get(annotation,"/localFrame"),channelCapacity=length(get(motion,"/bindings")),
            responseUnits=get(annotation,"/responseUnits"),stateLawUnits=get(annotation,"/stateLawUnits"),
            originalNative=var("original"),sourceBinding=var("target"),interpretationEvidence=get(annotation,"/evidence"),canonicalAuthority=const(False))))
    functions["motion.receiver-state"] = function(["scene","motion","provenance","geometry"],bind([
        ("scene_digest",{"op":"digest","domain":"owned-mechanical-scene/v1","value":scene}),
        ("q_index",call("surface.binding-index",get(motion,"/bindings"))),
        ("world_vertices",{"op":"object","entries":map_(get(var("geometry"),"/vertices"),"vertex",array(
            source_key(get(var("vertex"),"/source/component"),get(var("vertex"),"/source/vertex")),
            map_(get(var("vertex"),"/position"),"expression",call("motion.scalar",expression,get(motion,"/initialCoordinates"),get(motion,"/initialVelocity"),const(0.)))))}),
        ("role_ids",map_(get(motion,"/receiverRoles"),"role",get(var("role"),"/id"))),
        ("distinct",require(compare("eq",length({"op":"unique","value":var("role_ids")}),length(var("role_ids"))),const(True),"distinct-owned-receiver-role-identities")),
        ("roles",{"op":"object","entries":map_(get(motion,"/receiverRoles"),"annotation",array(
            {"op":"digest","domain":"owned-Motion-receiver-role/v1","value":get(annotation,"/id")},role))}),
        ("frames",map_(get(motion,"/bindings"),"target",call("motion.target-frame",scene,var("scene_digest"),target))),
    ],record(schema=const("asterion.motion-receiver-state/1"),native=record(sourceScene=scene,motionReceiver=record(roles=var("roles"),roleIds=var("role_ids"))),
        provenance=var("provenance"),qBinding=record(coordinates=get(motion,"/initialCoordinates"),velocity=get(motion,"/initialVelocity"),
            coordinateUnits=map_(get(motion,"/bindings"),"binding",get(var("binding"),"/unit")),
            velocityUnits=get(motion,"/velocityUnits"),forceUnits=get(motion,"/forceUnits"),frame=var("frames")))))

    mappings={"op":"filter","value":get(motion,"/motionCorrespondences"),"itemName":"mapping","body":compare("eq",get(var("mapping"),"/source"),var("source_index"))}
    role_matches={"op":"filter","value":range_(length(get(motion,"/receiverRoles"))),"itemName":"index",
        "body":compare("eq",get(at(get(motion,"/receiverRoles"),var("index")),"/id"),get(var("binding"),"/receiverRole"))}
    compiled=bind([("role_index",at(require(compare("eq",length(role_matches),const(1)),role_matches,"actual-Motion-correspondence-receiver-role"),const(0))),
        ("role",at(get(motion,"/receiverRoles"),var("role_index")))],
        merge(var("binding"),record(receiverRole=get(var("role"),"/role"),
            receiverRecord=concat(const("/motionReceiver/roles/"),
                {"op":"digest","domain":"owned-Motion-receiver-role/v1","value":get(var("role"),"/id")}))))
    functions["motion.correspondence-state"] = function(["motion","source_index","source_pin","receiver"],bind([
        ("mapping",at(require(compare("eq",length(mappings),const(1)),mappings,"one-actual-correspondence-per-selected-Motion"),const(0))),
        ("ids",map_(get(var("mapping"),"/bindings"),"binding",get(var("binding"),"/driver"))),
        ("distinct",require(compare("eq",length({"op":"unique","value":var("ids")}),length(var("ids"))),const(True),"distinct-Motion-correspondence-driver-identities")),
        ("bindings",{"op":"object","entries":map_(get(var("mapping"),"/bindings"),"binding",array(get(var("binding"),"/driver"),compiled))}),
    ],record(schema=const("asterion.motion-correspondence/1"),source=var("source_pin"),
        receiver=record(kind=const("supplied-native-state"),digest={"op":"digest","domain":"motion-receiver-state/v1","value":var("receiver")}),
        bindings=var("bindings"),provenance=record(receiver=get(var("receiver"),"/provenance"),evidence=get(var("mapping"),"/evidence")))))
    # Preserve the decoder's actual correspondence and automatic choices,
    # but bind the owner's exact period overrides before solving or verifying.
    selected_periods=get(at(var("sources"),get(var("mapping"),"/source")),"/source/periods",None)
    owner_rows=bind([("requested",selected_periods)],branch(compare("eq",var("requested"),const(None)),
        var("mapping"),merge(var("mapping"),record(periods=concat(
            {"op":"filter","value":get(var("mapping"),"/periods",[]),"itemName":"period",
                "body":{"op":"not","value":compare("in",get(var("period"),"/driver"),{"op":"keys","value":var("requested")})}},
            map_({"op":"entries","value":var("requested")},"entry",record(driver=at(var("entry"),const(0)),
                period=record(numerator=at(at(var("entry"),const(1)),const(0)),denominator=at(at(var("entry"),const(1)),const(1))))))))))
    functions["motion.bind-owner-periods"] = function(["motion","sources"],merge(motion,record(
        motionCorrespondences=map_(get(motion,"/motionCorrespondences"),"mapping",owner_rows))))
    functions["motion.selected-periods"] = function(["motion","source_index"],bind([
        ("mapping",at(require(compare("eq",length(mappings),const(1)),mappings,"one-actual-period-selection-per-Motion"),const(0))),
        ("periods",get(var("mapping"),"/periods",[])),("ids",map_(var("periods"),"period",get(var("period"),"/driver"))),
        ("distinct",require(compare("eq",length({"op":"unique","value":var("ids")}),length(var("ids"))),const(True),"one-actual-period-per-owned-driver")),
    ],branch(compare("eq",length(var("periods")),const(0)),const(None),{"op":"object","entries":map_(var("periods"),"period",
        array(get(var("period"),"/driver"),array(get(var("period"),"/period/numerator"),get(var("period"),"/period/denominator"))))})))

    request_inputs=record(start=var("start"),end=var("end"),drivers=get(source,"/drivers",None),periods=call("motion.selected-periods",motion,var("source_index")),intensities=get(source,"/intensities",None),receiver=const(None),correspondence=const(None),
        receiverState=var("receiver"),correspondenceState=call("motion.correspondence-state",motion,var("source_index"),var("source_pin"),var("receiver")))
    functions["motion.native-control"] = function(["source","source_index","source_pin","motion","receiver","start","end"],bind([
        ("called",foreign(get(source,"/operation"),request_inputs)),
        ("pin_check",require(compare("eq",get(var("called"),"/result/source"),var("source_pin")),const(True),"same-pinned-Motion-throughout-coupled-solve")),
    ],var("called")))
    functions["motion.controls"] = function(["motion","sources","receiver","start","end"],map_(range_(length(var("sources"))),"source_index",bind([
        ("observation",at(var("sources"),var("source_index"))),
    ],call("motion.native-control",get(var("observation"),"/source"),var("source_index"),get(var("observation"),"/pin"),motion,var("receiver"),var("start"),var("end")))))
    q=var("q")
    fields=flat(map_(var("controls"),"control",require(compare("eq",get(var("control"),"/result/state"),const("native-continuous-fields")),
        get(var("control"),"/result/fields"),"actual-Motion-retargeting-remains-in-domain")))
    dimension=length(get(motion,"/bindings"))
    field=var("field")
    channels=get(field,"/coordinateBinding/indices")
    receiver_id=record(kind=const("supplied-native-state"),digest={"op":"digest","domain":"motion-receiver-state/v1","value":var("receiver")})
    q_digest={"op":"digest","domain":"motion-receiver-q/v1","value":get(var("receiver"),"/qBinding")}
    force_rows=flat(map_(var("fields"),"field",map_(range_(length(get(field,"/forceExpressions"))),"axis",
        record(coordinate=at(channels,var("axis")),expression=at(get(field,"/forceExpressions"),var("axis"))))))
    forces=map_(range_(dimension),"coordinate",record(op=const("add"),args=concat(array(
        branch(compare("eq",var("base"),const(None)),record(op=const("constant"),value=const(0.)),at(var("base"),var("coordinate")))),
        map_({"op":"filter","value":var("rows"),"itemName":"row","body":compare("eq",get(var("row"),"/coordinate"),var("coordinate"))},"row",get(var("row"),"/expression")))))
    selected_units=lambda key: map_(channels,"channel",at(get(var("receiver"),"/qBinding/"+key),var("channel")))
    valid=and_(compare("eq",get(field,"/coordinateBinding/scope"),const("receiver-native")),compare("eq",get(field,"/receiver"),var("receiver_id")),
        compare("eq",get(field,"/coordinateBinding/sourceBinding/qBindingDigest"),var("q_digest")),
        compare("eq",get(field,"/coordinateBinding/sourceBinding/coordinateUnits"),selected_units("coordinateUnits")),
        compare("eq",get(field,"/coordinateBinding/sourceBinding/velocityUnits"),selected_units("velocityUnits")),
        compare("eq",get(field,"/coordinateBinding/sourceBinding/forceUnits"),selected_units("forceUnits")),
        compare("eq",length({"op":"unique","value":channels}),length(channels)),
        or_(compare("eq",length(get(field,"/forceExpressions")),const(0)),compare("eq",length(get(field,"/forceExpressions")),length(channels))))
    functions["motion.combine-fields"] = function(["motion","receiver","controls","base"],bind([
        ("receiver_id",receiver_id),("q_digest",q_digest),("fields",fields),
        ("fields",map_(var("fields"),"field",require(valid,field,"actual-receiver-q-scope-and-native-force-units"))),
        ("rows",force_rows),
    ],record(forceExpressions=forces,constraints=flat(map_(var("fields"),"field",get(field,"/constraints"))),fields=var("fields"))))
    return functions
