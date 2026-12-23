"""Play-once E04 native spatial motion driven by a clipped finite K06."""
from ..knowledge_motion import _rational, _constructed_fraction
from ..knowledge_motion_finite_rotation import (QUANTITY as JOINT_ORIENTATION,UNITS as QUATERNION,
    functions as quaternion_functions,call as quaternion_call)
from ..knowledge_motion_component_scale import (QUANTITY as COMPONENT_SCALE, UNITS as SCALE_UNITS,
    valid_scale, exact_rest_scale)
from ..knowledge_motion_native_finite import OPERATION as SAMPLE,contract as sample_contract
from ..knowledge_providers import A,At,Both,C,Call,Concat,Filter,Fold,G,I,L,Len,List,Map,Merge,Q,R,Range,Require,T,V,Z
from .animation_exports import selected_export
from .character_scene_cooperation import invoke_character_cooperation
from .spatial_joint_hinge_native import functions as joint_functions
from .production_native import native_invocation,native_result,scoped_request,uuid_functions
from .spatial_retained_scene_native import INPUT as SAVED,OBJECT as SAVED_OBJECT,environment_function,source_functions

CLIP="finiteMotionSource"
EXTRA="additionalFiniteMotionSources"
CHARACTER="nativeCharacterScene"
ELEMENTS="nativeCharacterElements"
GLB_OPTION="includeAnimatedGlb"
KIND="native-finite-spatial-motion"
TASK="native-finite-spatial-motion-task"
HINGE="component-hinge-angle"
JOINT_HINGE="joint-hinge-angle"
RELATIVE_HINGE="relative-joint-hinge-angle"


def clip_slot(*,additional=False):
    return {"id":EXTRA if additional else CLIP,
        "label":"Additional observed Motion" if additional else "Observed Motion (play once)",
        "semanticRole":"asterion:motion/system","multiple":additional,"required":not additional,"operation":SAMPLE,"requiredProfile":"K06","requiredContract":sample_contract()}


def defaults():
    return {CLIP:None,EXTRA:[],SAVED:None,SAVED_OBJECT:"",CHARACTER:None,ELEMENTS:None,GLB_OPTION:False,"nativeScene":None,"motionSystem":"","motionComponent":"",
        "motionStartMillis":0,"motionDurationMillis":1000,"outputFormat":"apng","playback":"once","view":None}


def build(namespace,plan,operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    frames,height,width=plan["extent"]
    f={**uuid_functions(),**source_functions(allow_native_optical=True),**joint_functions(),**quaternion_functions()}
    f["finite.read-character"]=invoke_character_cooperation()
    environment_limits=plan.get("character_scene_limits")
    if environment_limits is not None:
        from .motion_native import (character_element_selection_set_function,character_scene_supplement_function,
            retained_character_element_functions)
        f["motion.compose-character-supplement"]=character_scene_supplement_function(environment_limits)
        f["motion.compose-character-element-set"]=character_element_selection_set_function(environment_limits["components"])
        f.update(retained_character_element_functions())
        f["retained-scene.environment"]=environment_function()
    selection=V("elements")
    clipped_body=V("clippedBody")
    owned_elements=Require(Q("in",G(selection,"/schema",C(None)),C([
        "asterion.e04-k01-native-element-selection/1","asterion.e04-k01-native-element-selection-set/1"])),
        selection,"finite E04 accepts only actual clipped independently owned Character elements")
    f["finite.character-and-elements"]={"parameters":["clip","elements"],"body":
        L([("clippedBody",Call("finite.read-character",V("clip")))],
            T(Q("eq",selection,C(None)),clipped_body,
                Call("motion.compose-character-element-set",clipped_body,owned_elements) if environment_limits is not None else
                Require(C(False),C(None),"this older finite E04 file does not publish an isolated element grant")))}
    f["finite.element-receipts"]={"parameters":["scene"],"body":
        Filter(G(V("scene"),"/nativeCharacterSupplements",C([])),
            Q("eq",G(V("item"),"/originalIsolation/schema",C(None)),C("asterion.element-isolation/1")))}
    if "spatial_finite_glb" in entries:
        archive_view=V("archiveView")
        f["finite.scene-file"]={"parameters":["archiveScene","archiveView"],"body":
            G(native_invocation(namespace,entries["spatial_finite_glb"],R(media=Merge(V("archiveScene"),
                R(explicitNativeViewLighting=G(archive_view,"/lighting",C(None)),
                    explicitNativeViewCamera=R(camera=G(archive_view,"/camera",C(None)),width=C(width),height=C(height),
                        background=G(archive_view,"/background",C(None)),dolly=G(archive_view,"/cameraDolly",C(None))))))),"/result")}

    g=lambda value,path,default=None:G(value,path,C(default))
    row,time=V("item"),V("time")
    motion=V("driver")
    primary=I("/"+CLIP)
    additional=I("/"+EXTRA)
    inputs=I()
    view=I("/view")
    scene=V("sourceScene")
    start,end,span=V("start"),V("end"),V("span")
    output_component=V("component")
    target=G(output_component,"/id")
    zero=C({"numerator":0,"denominator":1})
    every=lambda rows,p:Q("eq",Len(Filter(rows,p)),Len(rows))
    actual_ordinary=lambda times,system:{"op":"native.invoke","request":scoped_request(motion,
        operation=C(SAMPLE),expectedProfile=C("K06"),expectedRequiredContract=C(sample_contract()),inputs=R(times=times,system=system))}
    def admitted(reply):
        r=G(reply,"/result")
        return Require(Both(Q("eq",G(reply,"/namespace"),G(motion,"/namespace")),Q("eq",G(reply,"/revision"),G(motion,"/revision")),
            Q("eq",G(r,"/state"),C("native-finite-observation")),Q("eq",G(r,"/clockUnits"),C("s")),
            Q("in",G(r,"/units"),C(["m",["m","m","m"],"rad",["rad"],QUATERNION,SCALE_UNITS])),Q("eq",G(r,"/wrap"),C(False)),Q("eq",G(r,"/receiverModified"),C(False))),
            r,"actual pinned K06 finite metric source")
    clip_response=V("sample")
    selected=Filter(G(clip_response,"/supportedSegments"),Both(Q("gt",G(row,"/end"),start),Q("lt",G(row,"/start"),end)))
    parts=G(scene,"/components")
    on_joint=Q("in",g(clip_response,"/domain/quantity"),C([JOINT_HINGE,RELATIVE_HINGE,JOINT_ORIENTATION]))
    orientation=Q("eq",g(clip_response,"/domain/quantity"),C(JOINT_ORIENTATION))
    relative_joint=Q("eq",g(clip_response,"/domain/quantity"),C(RELATIVE_HINGE))
    joints=T(Q("eq",g(scene,"/joints"),C(None)),C([]),G(scene,"/joints"))
    signed_target=T(on_joint,g(clip_response,"/domain/joint"),g(clip_response,"/domain/component"))
    selected_target=T(Q("eq",V("requestedTarget"),C("")),signed_target,
        Require(T(Q("eq",signed_target,C(None)),C(True),Q("eq",signed_target,V("requestedTarget"))),
            V("requestedTarget"),"selected E04 target must match the pinned original K06 target"))
    candidate=Filter(T(on_joint,joints,parts),T(Q("eq",V("targetId"),C(None)),C(True),Q("eq",G(row,"/id"),V("targetId"))))
    unanimated=Q("eq",g(scene,"/timeline"),C(None))
    character=g(inputs,"/"+CHARACTER)
    elements=g(inputs,"/"+ELEMENTS)
    raw_scene=g(inputs,"/nativeScene")
    saved_scene=g(inputs,"/"+SAVED)
    has_character=Q("ne",character,C(None))
    has_saved=Q("ne",saved_scene,C(None))
    has_raw=Q("ne",raw_scene,C(None))
    character_scene=Call("finite.character-and-elements",character,elements)
    environment_scene=G(Call("retained-scene.read",saved_scene,g(inputs,"/"+SAVED_OBJECT,"")),"/scene")
    combined=Call("retained-scene.environment",character_scene,environment_scene) if environment_limits is not None else Require(
        C(False),C(None),"this older finite E04 file does not publish an authorized composed-scene grant")
    scene_choice=Require(Both(T(Q("eq",elements,C(None)),C(True),has_character),
        T(has_raw,Both(Q("eq",has_character,C(False)),Q("eq",has_saved,C(False))),T(has_character,C(True),has_saved))),
        T(has_raw,raw_scene,T(has_character,T(has_saved,combined,character_scene),environment_scene)),
        "use one explicit raw scene or exact signed K01 and/or E03 spatial sources")
    from_clock=G(V("range"),"/last")
    span_row=V("spanRow")
    proof={"op":"fold","value":V("supports"),"initial":R(valid=C(True),last=start),
        "itemName":"spanRow","accumulatorName":"range","body":R(
            valid=Both(G(V("range"),"/valid"),Q("le",G(span_row,"/start"),from_clock),
                       Q("gt",G(span_row,"/end"),from_clock)),last=G(span_row,"/end"))}
    knots=Concat(List(start),Map(Filter(V("supports"),Q("lt",G(row,"/end"),end)),G(row,"/end")),List(end))
    relative=lambda t:_rational(t,offset=_rational(start,scale=C(-1)))
    plot=G(V("sampled"),"/samples")
    rest=T(Q("eq",G(V("sampled"),"/domain/quantity"),C("translation-displacement")),
        g(output_component,"/nodeTransform/translation",[0,0,0]),C([0,0,0]))
    xyz=V("xyz")
    translation=Map(plot,L([("point",G(row,"/value"))],
        Map(Range(C(0),C(3)),A("add",At(rest,xyz),At(V("point"),xyz)),"xyz")))
    frame_domain=G(V("sampled"),"/domain")
    angular=Q("in",G(frame_domain,"/quantity"),C([HINGE,JOINT_HINGE,RELATIVE_HINGE]))
    signed_axis=V("signedAxis")
    axis_norm=lambda axis:Fold(Range(C(0),C(3)),C(0.0),
        A("add",V("acc"),A("mul",At(axis,V("lane")),At(axis,V("lane")))),"lane")
    angle=lambda item:At(G(item,"/value"),C(0))
    angular_angles=V("angularAngles")
    # The source supplies an unwrapped affine angle. Each observed segment
    # must stay inside one shortest quaternion arc; held-out samples cannot
    # silently change its turn count. Bind the real object origin, not a
    # substitute pivot obtained by moving surface vertices.
    bounded_arc=every(Range(C(1),Len(plot)),Q("lt",A("abs",A("sub",At(angular_angles,row),
        At(angular_angles,Z("sub",row,C(1))))),C(3.141591653589793)))
    joint_frame=V("jointFrame")
    ancestors=g(joint_frame,"/ancestors",[])
    root_joint=Q("eq",Len(ancestors),C(0))
    rest_pivot=T(on_joint,G(joint_frame,"/pivot"),
        g(output_component,"/nodeTransform/translation",[0,0,0]))
    joint_axis=g(output_component,"/axis",[])
    joint_rest=g(output_component,"/angle",0)
    joint_limits=g(output_component,"/limits",[])
    joint_zero=G(frame_domain,"/referenceAngleRadians")
    absolute_joint_angle=lambda item:A("add",joint_rest,A("sub",angle(item),joint_zero))
    same_axis=every(Range(C(0),C(3)),Q("le",
        A("abs",A("sub",At(G(joint_frame,"/axis"),row),At(signed_axis,row))),C(1e-8)))
    def in_limits(value):
        return Both(Q("ge",value,At(joint_limits,C(0))),Q("le",value,At(joint_limits,C(1))))
    joint_scope=Both(T(relative_joint,Q("eq",root_joint,C(False)),C(True)),Q("eq",g(output_component,"/rotation"),C(None)),
        T(Both(Q("eq",Len(joint_axis),C(3)),Q("eq",Len(signed_axis),C(3))),same_axis,C(False)),
        T(Q("eq",Len(joint_limits),C(2)),Both(in_limits(joint_rest),
            every(plot,in_limits(absolute_joint_angle(row)))),C(False)))
    source_pivot=V("sourcePivot")
    exact_pivot=every(Range(C(0),C(3)),Both(Q("ge",At(source_pivot,row),At(rest_pivot,row)),
        Q("le",At(source_pivot,row),At(rest_pivot,row))))
    residual=Fold(Range(C(0),C(3)),C(0.0),L([("delta",A("sub",At(source_pivot,V("k")),At(rest_pivot,V("k"))))],
        A("add",V("acc"),A("mul",V("delta"),V("delta")))),"k")
    pivot_tolerance=g(frame_domain,"/maximumPivotErrorMetres")
    same_pivot=T(Q("eq",source_pivot,C(None)),C(False),T(Q("eq",Len(source_pivot),C(3)),
        T(T(on_joint,Q("eq",root_joint,C(False)),C(False)),Both(Q("ne",pivot_tolerance,C(None)),
            Q("le",A("sqrt",residual),pivot_tolerance)),exact_pivot),C(False)))
    # A world pivot and axis alone do not identify the original parent
    # arm: different native parent origins can leave that same pivot.
    original_forward=g(frame_domain,"/restParentForward")
    original_arm_length=g(frame_domain,"/restParentLengthMetres")
    parent_tolerance=g(frame_domain,"/maximumRestParentGeometryErrorMetres")
    native_arm=G(joint_frame,"/proximalArm")
    def parent_cross(i):
        a,b=(i+1)%3,(i+2)%3
        return A("sub",A("mul",At(original_forward,C(a)),At(native_arm,C(b))),
            A("mul",At(original_forward,C(b)),At(native_arm,C(a))))
    relative_parent_binding=T(Both(Q("ne",original_forward,C(None)),Q("ne",original_arm_length,C(None)),
        Q("ne",parent_tolerance,C(None))),T(Q("eq",Len(original_forward),C(3)),L([
        ("parentDot",A("add",*(A("mul",At(original_forward,C(i)),At(native_arm,C(i))) for i in range(3)))),
        ("parentCross",List(*(parent_cross(i) for i in range(3)))),
    ],Both(Q("gt",original_arm_length,C(0.)),Q("gt",parent_tolerance,C(0.)),
        Q("le",A("mul",C(4.),parent_tolerance),original_arm_length),Q("gt",V("parentDot"),C(0.)),
        Q("le",A("abs",A("sub",A("sqrt",axis_norm(native_arm)),original_arm_length)),parent_tolerance),
        Q("le",A("sqrt",axis_norm(V("parentCross"))),parent_tolerance))),C(False)),C(False))
    angular_domain=L([("signedAxis",g(frame_domain,"/axis")),("sourcePivot",g(frame_domain,"/pivot")),
                      ("angularAngles",Map(plot,angle(row)))],
        Both(Q("in",G(V("sampled"),"/units"),C(["rad",["rad"]])),
             Q("eq",signed_target,target),T(on_joint,joint_scope,C(True)),
             T(relative_joint,relative_parent_binding,C(True)),same_pivot,
             T(Q("eq",signed_axis,C(None)),C(False),T(Q("eq",Len(signed_axis),C(3)),
                 Q("le",A("abs",A("sub",axis_norm(signed_axis),C(1.0))),C(1e-8)),C(False))),
             bounded_arc))
    def lane(v,i): return At(v,C(i))
    def mul(a,b):
        x,y,z,w=(lane(a,i) for i in range(4))
        X,Y,Z_,W=(lane(b,i) for i in range(4))
        term=lambda p,q:A("mul",p,q)
        return List(A("add",term(w,X),term(x,W),term(y,Z_),A("neg",term(z,Y))),
            A("add",term(w,Y),A("neg",term(x,Z_)),term(y,W),term(z,X)),
            A("add",term(w,Z_),term(x,Y),A("neg",term(y,X)),term(z,W)),
            A("sub",A("sub",A("sub",term(w,W),term(x,X)),term(y,Y)),term(z,Z_)))
    receiver_parent=V("receiverParent")
    receiver_orientation=V("receiverOrientation")
    rotation_signature=g(frame_domain,"/restQuaternion")
    maximum_speed=g(output_component,"/jointEnvelope/maximumAngularSpeedRadiansPerSecond")
    maximum_radius=g(output_component,"/jointEnvelope/maximumRestDeviationRadians")
    maximum_acceleration=g(output_component,"/jointEnvelope/maximumAngularAccelerationRadiansPerSecondSquared")
    observed_rates=every(plot,Both(Q("eq",G(row,"/angularVelocityUnits"),C("rad/s")),
        Q("eq",G(row,"/angularVelocityFrame"),C("local-joint-body"))))
    # A piecewise geodesic can change angular rate discontinuously at a
    # knot. An acceleration-constrained joint is admissible only when its
    # two regular body rates coincide at every interior boundary.
    smooth_bound=T(Q("eq",maximum_acceleration,C(None)),C(True),
        Both(Q("ge",maximum_acceleration,C(0.)),
            every(Range(C(1),Z("sub",Len(plot),C(1))),L([
                ("join",At(plot,row)),("incoming",G(V("join"),"/angularVelocityFromLeft")),
                ("outgoing",G(V("join"),"/angularVelocityFromRight")),
            ],Both(Q("ne",V("incoming"),C(None)),Q("eq",V("incoming"),V("outgoing")))))))
    orientation_binding=L([("receiverParent",Call("finite.joint-parent",output_component,joints)),
        ("receiverOrientation",Call("finite.joint-rest-orientation",output_component))],
        Both(V("selectedSignedCharacter"),Q("eq",G(V("sampled"),"/units"),C(QUATERNION)),
            Q("eq",g(frame_domain,"/receiverRigCatalogDigest"),g(scene,"/nativeCharacterSource/rigCatalogDigest")),
            Q("eq",g(frame_domain,"/joint"),target),
            Q("eq",g(frame_domain,"/parent"),T(Q("eq",receiver_parent,C(None)),C(None),G(receiver_parent,"/id"))),
            Q("le",quaternion_call("distance",rotation_signature,receiver_orientation),C(1e-6)),
            Q("eq",g(output_component,"/angle"),C(None)),Q("eq",g(output_component,"/limits"),C(None)),
            observed_rates,smooth_bound,
            T(Q("eq",maximum_speed,C(None)),C(True),
                Q("le",G(frame_domain,"/maximumAngularSpeedRadiansPerSecond"),maximum_speed)),
            T(Q("eq",maximum_radius,C(None)),C(True),
                Q("le",G(frame_domain,"/maximumRestDeviationRadians"),maximum_radius))))
    rest_quaternion=g(output_component,"/nodeTransform/rotation",[0,0,0,1])
    # Components apply the world-axis delta over their existing orientation.
    # A joint reads the calibrated offset from the native angle-axis rest
    # state and lets the actual rig propagate it through skin bindings.
    rotation=Map(plot,L([("halfAngle",A("mul",C(0.5),T(on_joint,absolute_joint_angle(row),angle(row)))),
                        ("signedAxis",T(on_joint,joint_axis,G(frame_domain,"/axis"))),
                        ("sineScale",A("div",A("sin",V("halfAngle")),A("sqrt",axis_norm(signed_axis))))],
        mul(List(*(A("mul",lane(signed_axis,i),V("sineScale")) for i in range(3)),
                 A("cos",V("halfAngle"))),T(on_joint,C([0,0,0,1]),rest_quaternion))))
    scale=Q("eq",G(frame_domain,"/quantity"),C(COMPONENT_SCALE))
    held_scale=G(frame_domain,"/restScale")
    actual_rest_scale=g(output_component,"/nodeTransform/scale",[1,1,1])
    scale_binding=Both(Q("eq",G(frame_domain,"/component"),target),
        Q("eq",G(V("sampled"),"/units"),C(SCALE_UNITS)),
        exact_rest_scale(actual_rest_scale,held_scale),
        Q("le",quaternion_call("distance",G(frame_domain,"/restQuaternion"),rest_quaternion),C(1e-6)),
        Q("eq",g(output_component,"/finalWorldDeformation"),C(None)),
        *[Q("in",g(output_component,"/"+key),C([None,[]])) for key in ("joints","weights","joint_indices")],
        Q("eq",g(output_component,"/skin"),C(None)),
        every(plot,valid_scale(held_scale,G(row,"/value"))))
    motion_kind=T(scale,C("kinematic-observed-component-local-scale"),T(orientation,C("kinematic-observed-local-joint-orientation"),T(on_joint,T(relative_joint,C("kinematic-measured-parent-relative-joint-hinge"),
        T(root_joint,C("kinematic-fixed-root-joint-hinge"),C("kinematic-stationary-chain-joint-hinge"))),
        T(angular,C("kinematic-fixed-origin-hinge"),C("kinematic-translation-only")))))
    channel=Merge(R(target=R(kind=T(on_joint,C("joint"),C("component")),id=target),
        path=T(scale,C("scale"),T(T(orientation,C(True),angular),C("rotation"),C("translation"))),
        interpolation=C("LINEAR"),samples=T(T(scale,C(True),orientation),Map(plot,G(row,"/value")),T(angular,rotation,translation))),
        T(on_joint,R(nativeBinding=T(orientation,C("observed-local-orientation-skin"),
            T(relative_joint,C("observed-relative-joint-skin"),
                T(root_joint,C("observed-root-joint-skin"),C("observed-stationary-joint-skin"))))),C({})))
    source_pin=R(namespace=G(motion,"/namespace"),revision=G(motion,"/revision"),operation=C(SAMPLE),system=G(V("sampled"),"/system"))
    tracks=V("tracks")
    first=At(tracks,C(0))
    multiple=Q("gt",Len(tracks),C(1))
    primary_knots=G(first,"/knots")
    # Each source retains its exact rational knots. The shared clock
    # supplies the presentation extent, not a resampled or rounded union.
    main_clock=T(multiple,List(start,end),primary_knots)
    original_clocks=Map(tracks,R(source=G(row,"/pin"),sourceTimes=G(row,"/knots")))
    channels=T(multiple,Map(tracks,Merge(G(row,"/channel"),R(times=Map(G(row,"/knots"),relative(V("knot")),"knot"),
        clock=C({"timeUnit":"s","encoding":"rational"})))),List(G(first,"/channel")))
    timeline=R(duration=span,times=Map(V("knots"),relative(row)),units=C({"position":"m","time":"s","rotation":"unit-quaternion-xyzw"}),
        timeUnit=C("s"),encoding=C("rational"),periodic=C(False),duplicateEndpointFrame=C(False),cloth=C([]),
        channels=channels,sourcePins=Map(tracks,G(row,"/pin")))
    interpretation=T(multiple,T(Q("gt",Len(Filter(tracks,Q("eq",G(row,"/channel/target/kind"),C("joint")))),C(0)),
        C("kinematic-concurrent-independent-rig-and-object-targets"),C("kinematic-concurrent-independent-components")),
        G(first,"/interpretation"))
    render_view=lambda key:Merge(T(Q("eq",view,C(None)),C({}),view),
        R(animation=C(0),time=_rational(key,floating=True),cameraSourceTime=key,loopAnimation=C(False)))
    def render(key):
        return G(native_invocation(namespace,entries["spatial_render"],R(scene=V("animated"),extent=C([width,height]),
            view=render_view(key),collisionGeometry=C(None))),"/result")
    first_key=_rational(I("/motionStartMillis"),scale=C({"numerator":1,"denominator":1000}))
    duration=_rational(I("/motionDurationMillis"),scale=C({"numerator":1,"denominator":1000}))
    staged=plan.get("kind")==TASK
    controls=Both(Q("in",I("/playback"),C(["once","auto"])),Q("ne",primary,C(None)),
        Q("in",I("/outputFormat"),C(["apng","mov"] if staged else ["apng","gif","mov"])),
        Q("ge",I("/motionStartMillis"),C(0)),Q("gt",I("/motionDurationMillis"),C(0)),
        Q("eq",Z("rem",I("/motionStartMillis"),C(1)),C(0)),Q("eq",Z("rem",I("/motionDurationMillis"),C(1)),C(0)))
    glb_requested=Q("eq",g(inputs,"/"+GLB_OPTION,False),C(True))
    if not staged:
        def result(alternates=()):
            return native_result("E04",namespace,plan,payload=R(native3D=C(True),complete=C(True),width=C(width),height=C(height),
        frameCount=C(frames),duration=span,scene=V("animated")),construction=R(scene=V("animated"),sourcePins=G(V("timeline"),"/sourcePins"),
        samples=V("renderTimes"),sourceTimes=primary_knots,sourceClocks=original_clocks,characterSource=g(V("sourceScene"),"/nativeCharacterSource"),
        retainedE03Scene=g(V("sourceScene"),"/nativeRetainedScene"),
        characterElements=T(has_character,Call("finite.element-receipts",V("sourceScene")),C([])),durations=V("durations"),renderMetadata=Map(V("rendered"),G(row,"/metadata")),
        trialEndpoint=G(V("endpoint"),"/metadata"),measuredFiniteMotion=G(first,"/sampled"),motionInterpretation=interpretation,
        cooperatingFiniteMotions=Map(tracks,R(source=G(row,"/pin"),component=T(Q("eq",G(row,"/channel/target/kind"),C("component")),G(row,"/channel/target/id"),C(None)),
            target=G(row,"/channel/target"),kind=G(row,"/interpretation"))),
        collisionClaimed=C(False),playback=R(repeat=C(False),requested=I("/playback")),
        alternateExportStatus=R(glb=R(state=G(V("portable"),"/state"),detail=G(V("portable"),"/status"))),
        empiricalAcceptance=C("pending")),
        encoded=V("encoded"),format_=G(V("encoded"),"/format"),medium="media:animation",alternate_exports=alternates,
        acquisition_state=C("finite-observed-kinematic-candidate"))
    track=L([
        ("sample",admitted(actual_ordinary(List(start,end),V("requestedSystem")))),
        ("targetId",selected_target),
        ("candidates",candidate),
        ("component",At(Require(Q("eq",Len(V("candidates")),C(1)),V("candidates"),
            "use the pinned original target or select exactly one actual native scene component or joint"),C(0))),
        ("targetScope",Require(T(on_joint,T(orientation,C(True),Q("eq",Len(joint_axis),C(3))),Both(Q("eq",g(output_component,"/parentComponent"),C(None)),
            Q("eq",g(output_component,"/transform"),C(None)),Q("eq",g(output_component,"/flatNodeMatrix"),C(None)))),
            C(True),"the finite metric frame must select the actual parentless component or an exact native hinge axis")),
        ("jointFrame",T(Both(on_joint,Q("eq",orientation,C(False))),Call("finite.joint-world-frame",output_component,joints),C(None))),
        ("supports",selected),("cover",proof),
        ("knots",Require(Both(G(V("cover"),"/valid"),Q("ge",G(V("cover"),"/last"),end),
            Q("le",Len(V("supports")),C(plan["maximum_finite_spatial_knots"]-1))),knots,"actual finite source has a continuous observed support window")),
        ("sampled",admitted(actual_ordinary(V("knots"),G(clip_response,"/system")))),
        ("validated",Require(Both(Q("eq",G(V("sampled"),"/system"),G(clip_response,"/system")),
            Q("eq",G(V("sampled"),"/frame"),G(scene,"/frame")),
            Q("eq",G(V("sampled"),"/domain"),G(clip_response,"/domain")),Q("eq",G(V("sampled"),"/units"),G(clip_response,"/units")),
            Q("eq",Map(plot,G(row,"/time")),V("knots")),every(plot,Both(
            Q("eq",G(row,"/state"),C("supported-finite-observation")),Q("eq",Len(G(row,"/value")),T(orientation,C(4),T(angular,C(1),C(3)))))),
            T(scale,scale_binding,T(orientation,orientation_binding,T(angular,angular_domain,
                Both(Q("in",G(frame_domain,"/quantity"),C(["translation-displacement","component-origin-translation"])),
                    Q("in",G(V("sampled"),"/units"),C(["m",["m","m","m"]]))))))),
            C(True),"compatible original translation, component local scale, hinge, or native joint orientation in the exact scene frame and clock")),
    ],R(knots=V("knots"),sampled=V("sampled"),channel=channel,pin=source_pin,interpretation=motion_kind,stationaryAncestors=T(relative_joint,C([]),ancestors)))
    f["finite.observe-track"]={"parameters":["driver","requestedSystem","requestedTarget","sourceScene","start","end","selectedSignedCharacter"],"body":track}
    f["finite.read-authority"]={"parameters":["driver","system"],"body":admitted(actual_ordinary(C([]),V("system")))}
    setup=[
        ("controls",Require(controls,C(True),"finite observed Motion cannot be forced to loop or use an invalid clip clock")),
        ("start",first_key),("span",duration),("end",_rational(start,offset=span)),
        ("sourceScene",scene_choice),
        ("sceneProof",Require(Both(unanimated,Q("eq",G(scene,"/lengthUnit"),C("m"))),C(True),"one editable metric rest scene without conflicting animation")),
        ("extraSources",Require(Q("le",Len(additional),Z("sub",Z("add",Len(parts),Len(joints)),C(1))),additional,
            "each concurrent finite source needs its own actual editable target")),
        ("primaryTrack",Call("finite.observe-track",primary,I("/motionSystem"),I("/motionComponent"),scene,start,end,has_character)),
        ("secondaryTracks",Map(V("extraSources"),Call("finite.observe-track",row,C(""),C(""),scene,start,end,has_character))),
        ("tracks",Concat(List(V("primaryTrack")),V("secondaryTracks"))),
        ("targets",Map(tracks,G(row,"/channel/target"))),
        ("separate",Require(Q("eq",Len({"op":"unique","value":V("targets")}),Len(tracks)),C(True),
            "concurrent finite clips must target different original parentless scene targets")),
        ("jointTargets",Map(Filter(V("targets"),Q("eq",G(row,"/kind"),C("joint"))),G(row,"/id"))),
        ("stationary",Require(every(tracks,
            Q("eq",Len(Filter(G(row,"/stationaryAncestors"),Q("in",row,V("jointTargets")))),C(0))),
            C(True),"a stationary original hinge reference cannot be moved by another clip")),
        ("knots",main_clock),
        ("timeline",timeline),("animated",Merge(scene,R(timeline=V("timeline")))),
    ]
    if staged:
        from .spatial_finite_motion_continuation import continuation
        prepared=L(setup,R(scene=V("animated"),scenePin=g(V("sourceScene"),"/nativeRetainedScene"),
            characterSource=T(has_character,g(V("sourceScene"),"/nativeCharacterSource"),C(None)),
            characterElements=T(has_character,Call("finite.element-receipts",V("sourceScene")),C([])),knots=primary_knots,sourceClocks=original_clocks,duration=span,
            system=G(first,"/sampled/system"),frame=G(first,"/sampled/frame"),
            units=G(first,"/sampled/units"),domain=G(first,"/sampled/domain"),motionInterpretation=interpretation,
            sourceAuthorities=Map(tracks,R(system=G(row,"/sampled/system"),frame=G(row,"/sampled/frame"),
                units=G(row,"/sampled/units"),domain=G(row,"/sampled/domain"))),view=view))
        renew=Call("finite.read-authority",primary,V("system"))
        return continuation(namespace,plan,entries,f,prepared,renew)
    body=L(setup+[
        ("renderTimes",Map(Range(C(0),C(frames)),_rational(span,scale=_constructed_fraction(row,C(frames))))),
        ("rendered",Map(V("renderTimes"),render(row))),("endpoint",render(span)),
        ("durations",Map(Range(C(0),C(frames)),_rational(span,scale=C({"numerator":1,"denominator":frames})))),
        ("encoded",selected_export(namespace,entries,inputs,
            R(width=C(width),height=C(height),frames=Map(V("rendered"),G(row,"/rgba"))),V("durations"),spatial=True,periodic=C(False))),
        ("portable",T(glb_requested,Call("finite.scene-file",V("animated"),view),
            C({"state":"not-requested","status":None})) if "spatial_finite_glb" in entries else
            C({"state":"unavailable","status":{"reason":"no-owned-finite-glb-operation"}})),
    ],T(Q("eq",G(V("portable"),"/state"),C("available")),result((("glb",G(V("portable"),"/artifact")),)),result()))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":f,"body":body}
