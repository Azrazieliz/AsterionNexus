"""File-owned imported geometry selection without replacing its source authority."""
from __future__ import annotations

from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function
from .production_native import length,native_invocation
from .construction_native import range_,and_,fold


def imported_geometry_functions(namespace,plan,entries):
    from ..knowledge_geometry import gltf_pose_functions
    if "geometry_decode" not in entries:
        raise OwnedFault("incomplete_plan","Native geometry import lacks its actual owned codec entry")
    functions=gltf_pose_functions("source-gltf")
    functions["geometry.import"] = function(["handles","pose"],branch(compare("eq",length(var("handles")),const(0)),const(None),bind([
        ("handle",at(require(compare("eq",length(var("handles")),const(1)),var("handles"),"one-explicit-source-geometry-per-operation"),const(0))),
        ("raw",call("read_bounded_animation_original",var("handle"),
            const(plan.get("maximum_original_geometry_bytes",plan.get("max_input_bytes",16<<20))))),
        ("decoded",get(native_invocation(namespace,entries["geometry_decode"],record(bytes=get(var("raw"),"/bytes"))),"/result")),
        ("actual_original",require(compare("eq",get(var("decoded"),"/sourceSha256"),get(var("raw"),"/resourcePin/sha256")),
            const(True),"actual posed geometry must retain its exact authorized GLB bytes")),
        ("posed",call("source-gltf.pose",var("decoded"),var("pose"))),
    ],record(source=var("handle"),resourcePin=get(var("raw"),"/resourcePin"),original=var("decoded"),posed=var("posed"),pose=var("pose"),sourcePreserved=const(True),canonicalMutation=const(False)))))
    part=var("part")
    identity=call("identity",const(namespace),const(0),record(resource=get(var("imported"),"/original/sourceSha256"),node=get(part,"/node"),
        mesh=get(part,"/mesh"),primitive=get(part,"/primitive"),role=const("posed-world-component")))
    component=merge(part,record(id=identity,triangles=require(compare("ne",get(part,"/faces"),const(None)),get(part,"/faces"),"this-physical-component-requires-actual-surface-incidence"),
        frame=get(var("imported"),"/posed/frame"),space=const("world"),deformation=const("final"),joint_indices=const([]),weights=const([]),
        originalSkin=get(part,"/appliedSkin"),source=record(resource=get(var("imported"),"/source"),node=get(part,"/node"),mesh=get(part,"/mesh"),primitive=get(part,"/primitive"))))
    source_roles=get(part,"/stereoSemanticAttachment",None)
    component=branch(compare("eq",get(source_roles,"/state",None),const("exact-original-face-label-incidence")),
        require(and_(compare("eq",length(get(source_roles,"/faceLabels")),length(get(part,"/faces"))),
            compare("eq",get(source_roles,"/taxonomyAuthority"),const(False)),
            compare("eq",get(source_roles,"/originalAcquisitionAuthorityEstablished"),const(False))),
            merge(component,record(faceLabels=get(source_roles,"/faceLabels"),editableRoleProvenance=source_roles)),
            "decoded exact editable source face labels carry no canonical authority"),component)
    material=var("material")
    materials=map_(get(var("imported"),"/original/document/materials",[]),"material",record(
        id=call("identity",const(namespace),const(0),record(resource=get(var("imported"),"/original/sourceSha256"),material=var("index"))),
        gltf=material,source=record(resource=get(var("imported"),"/source"),material=var("index")),
        # These are normative glTF material defaults, not acquired appearance.
        # Every authored texture/extension stays in the original glTF record.
        base_color=get(material,"/pbrMetallicRoughness/baseColorFactor",[1.,1.,1.,1.]),
        metallic=get(material,"/pbrMetallicRoughness/metallicFactor",1.),roughness=get(material,"/pbrMetallicRoughness/roughnessFactor",1.)))
    functions["geometry.world-scene"] = function(["imported"],record(components=map_(get(var("imported"),"/posed/parts"),"part",component),materials=materials,
        joints=const([]),inverse_bind_matrices=const([]),frame=get(var("imported"),"/posed/frame"),
        lengthUnit=const("m"),matrixConvention=const("row-major"),componentCoordinates=const("final-world"),skinConvention=const("already-posed-source-retained"),
        sourceGltf=record(document=get(var("imported"),"/original/document"),images=get(var("imported"),"/original/images")),
        originalGeometry=var("imported"),sourceRigRetainedIndependently=const(True),worldComponentsAreDerived=const(True)))
    return functions


def original_scene_edit_policy(profile, preparation):
    """Reuse the exact E03 source and preparation grants for imported edits."""
    n=profile["maximum_source_bytes"]
    if type(n) is not int or n<28:
        raise OwnedFault("invalid_resource_profile","Editable 3D resource must admit the original conventional GLB envelope")
    return {"schema":"asterion.e03-editable-original-glb-policy/1","maximumSourceBytes":n,
        "maximumSceneNodes":n//2,"maximumEdits":preparation["maximumOperations"],
        "maximumAccessorValues":n//4,"maximumChangedGeometryPairs":preparation["maximumPairChecks"]}


def proved_editable_source_reader(maximum):
    """Read each scoped original page once, after signed extent admission."""
    from .production_native import integer, scoped_request
    handle,pin,index=var("handle"),var("pin"),var("page_index")
    size,start,end=var("original_size"),var("start"),var("end")
    page_bytes=const(1<<20)
    def query(operation,**fields):
        return {"op":"native.query","request":scoped_request(handle,operation=const(operation),
            id=get(handle,"/object"),**fields)}
    page=var("page")
    fetch=bind([
        ("start",integer("mul",index,page_bytes)),
        ("end",branch(compare("lt",integer("add",start,page_bytes),size),integer("add",start,page_bytes),size)),
        ("page",query("readResource",start=start,end=end)),
    ],require(and_(compare("eq",get(page,"/namespace"),get(pin,"/namespace")),
        compare("eq",get(page,"/revision"),get(pin,"/revision")),compare("eq",get(page,"/resource"),get(pin,"/object")),
        compare("eq",get(page,"/sha256"),get(pin,"/sha256")),compare("eq",get(page,"/start"),start),
        compare("eq",get(page,"/end"),end),compare("eq",{"op":"bytes.length","bytes":get(page,"/bytes")},integer("sub",end,start))),
        get(page,"/bytes"),"exact-authorized-original-geometry-page"))
    reply,info=var("reply"),var("info")
    return function(["handle"],bind([
        ("reply",query("resourceInfo")),("info",get(reply,"/info")),
        ("original_size",require(and_(compare("ge",get(info,"/size"),const(28)),compare("le",get(info,"/size"),const(maximum))),
            get(info,"/size"),"bounded-signed-editable-original-source-extent")),
        ("pin",require(and_(compare("eq",get(reply,"/namespace"),get(handle,"/namespace")),compare("ne",get(reply,"/revision"),const("self")),
            branch(compare("eq",get(handle,"/revision"),const("self")),const(True),compare("eq",get(reply,"/revision"),get(handle,"/revision")))),
            record(namespace=get(reply,"/namespace"),revision=get(reply,"/revision"),object=get(handle,"/object"),sha256=get(info,"/sha256")),
            "resolved-exact-original-geometry-resource")),
        ("page_count",integer("div",integer("add",size,const((1<<20)-1)),page_bytes)),
        ("bytes",{"op":"bytes.concat","parts":map_(range_(var("page_count")),"page_index",fetch)}),
    ],record(bytes=var("bytes"),resourcePin=pin)))


def imported_scene_edit_program(namespace,plan,operations):
    from .production_native import native_result, uuid_functions, value_functions
    inputs={"op":"input","path":""}
    handles=get(inputs,"/nativeInputs/geometry",[])
    source=var("source")
    edit=var("edit")
    policy=plan["original_scene_edit"]
    functions={**uuid_functions(),**value_functions(),"read_editable_original":proved_editable_source_reader(policy["maximumSourceBytes"])}
    if plan.get("picked_finish"):
        picked=get(inputs,"/pickedSurface")
        original_binding=get(inputs,"/geometrySource")
        original_plan=record(schema=const("asterion.e03-edit-original-glb/1"),scene=get(picked,"/scene"),
            edits=array(record(action=const("set-source-pinned-roughness"),node=get(picked,"/node"),primitive=get(picked,"/primitive"),
                expected=get(picked,"/sourceSha256"),value=get(inputs,"/roughness"))))
    else:
        original_binding=at(require(and_(compare("eq",length(handles),const(1)),
            compare("eq",length(get(inputs,"/nativeInputs/source",[])),const(0)),
            compare("eq",length(get(inputs,"/nativeInputs/depth",[])),const(0))),
            handles,"exactly-one-original-geometry-without-a-competing-source"),const(0))
        original_plan=record(schema=const("asterion.e03-edit-original-glb/1"),scene=get(inputs,"/scene",None),
            edits=get(inputs,"/edits",[]))
    result=bind([
        ("source",original_binding),
        ("raw",call("read_editable_original",source)),
        ("edit",{"op":"geometry.edit-original-glb","bytes":get(var("raw"),"/bytes"),
            "sourceSha256":get(var("raw"),"/resourcePin/sha256"),"request":original_plan,
            "policy":const(policy)}),
    ],native_result("E03",namespace,plan,payload=record(nativeStateRetained=const(True),
        originalSceneGraph=get(edit,"/activeGraph"),scene=get(edit,"/scene"),source=get(edit,"/originalSha256"),revisedScene=get(edit,"/editedSha256"),
        originalRepresentationRetained=const(True),glbSurfaceFinishControl=const(plan.get("finish_control")),
        articulationAuthority=get(edit,"/catalogue/skins"),opticalAuthority=get(edit,"/reopenedNativeOpticalTracks")),
        construction=record(original=source,originalResourcePin=get(var("raw"),"/resourcePin"),request=original_plan,
            scene=get(edit,"/scene"),graph=get(edit,"/activeGraph"),catalogue=get(edit,"/catalogue"),
            changedLanes=get(edit,"/edits"),independentReopening=get(edit,"/proof"),retainedOpticalTracks=get(edit,"/reopenedNativeOpticalTracks"),
            semanticState=const("owned-editable-conventional-structure"),canonicalMutation=const(False),empiricalAcceptance=const("pending")),
        encoded=get(edit,"/artifact"),format_="glb",medium="media:mesh",acquisition_state=const("pinned-original-editable-geometry")))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":functions,"body":result}
