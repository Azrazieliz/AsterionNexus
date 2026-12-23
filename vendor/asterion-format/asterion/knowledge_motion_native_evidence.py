"""Phone-native Motion measurements from exact admitted originals.

An acquired observer chooses source roles and locators. Numerical positions,
pixel statistics, native animation samples and closure observations are then
read again from the actual original or signed prepared native record. Learned
target numbers cannot replace that read. Fit/selection source works remain
separate through the ordinary native reconstruction envelope.
"""
from __future__ import annotations

from .knowledge_providers import C,V,I,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Require,Range,Obj,fail
from .owned.knowledge_reconstruction_native import G,All,Flat,Sum,Unique
from .owned.construction_native import kind_is
from .knowledge_motion_finite_rotation import QUANTITY as JOINT_ORIENTATION,UNITS as QUATERNION,call as quaternion_call
from .knowledge_motion_component_scale import QUANTITY as COMPONENT_SCALE, UNITS as SCALE_UNITS, CHART_SCHEMA as SCALE_CHART, valid_scale
from .knowledge_motion import _rational
from .owned.production_native import resource_functions,native_invocation,scoped_request
from .owned.animation_loop_observation_native import CODEC_LIMITS


def motion_source_functions(namespace,plan,operations):
    policy=plan["reconstruction_policy"]
    for key in ("maximumNativeSourceBytes","maximumPixelsPerObservation"):
        if type(policy.get(key)) is not int or policy[key]<=0:
            fail("unbounded_motion_source","Native Motion acquisition needs bounded actual original measurements",field=key)
    video_limits=plan.get("motion_video_limits")
    if not isinstance(video_limits,dict) or set(video_limits)!=set(CODEC_LIMITS) or any(
            type(n) is not int or n<=0 for n in video_limits.values()):
        fail("unbounded_motion_video","Exact original Motion codec admission is required")
    entries={key:operations[value] for key,value in plan["entries"].items()}
    if not {"geometry_decode","video_decode","json_decode","motion_observe"}<=entries.keys():
        fail("unavailable_motion_source_decoder","Native Motion acquisition needs its actual geometry, animation and prepared-measurement decoders")
    f=resource_functions()
    angular=policy.get("angularSource")
    if angular is not None:
        from .knowledge_motion_native_angles import angle_source_functions
        f.update(angle_source_functions(policy))
    define=lambda name,args,body:f.update({"motion.source."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("motion.source."+name,*args)
    define("root",["row"],L([("pin",G(V("row"),"/originalMotion")),
        ("matches",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(V("pin"),"/sourceRoot"))))],
        Require(Both(Q("eq",Len(V("matches")),C(1)),Q("in",G(V("pin"),"/sourceRoot"),G(V("row"),"/sourceRoots"))),
            At(V("matches"),C(0)),"one-authorized-original-Motion-evidence-root")))
    invoke=lambda name,fields:G(native_invocation(namespace,entries[name],fields),"/result")
    companion=L([
        ("matches",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(V("clock"),"/root")))),
        ("original",Require(Q("eq",Len(V("matches")),C(1)),At(V("matches"),C(0)),"one-actual-Ugoira-clock-original")),
        ("descriptor",G(V("original"),"/native/nativeResource/descriptor")),
        ("scope",Require(Both(Q("in",G(V("clock"),"/root"),G(V("row"),"/sourceRoots")),
            Q("eq",G(V("descriptor"),"/sha256"),G(V("clock"),"/sha256")),
            Q("eq",G(V("original"),"/sha256"),G(V("clock"),"/sha256")),
            Q("le",G(V("descriptor"),"/size"),C(policy["maximumNativeSourceBytes"])),
            Q("in",G(V("row"),"/sourceWork"),G(V("original"),"/groups",G(G(V("original"),"/provenance",{}),"/groups",[])))),
            C(True),"Ugoira-clock-original-shares-the-actual-work-and-byte-pin")),
        ("read",Call("read_bounded_animation_original",G(V("original"),"/native/nativeResource/source"),C(policy["maximumNativeSourceBytes"]))),
        ("same",Require(Both(Q("eq",G(V("read"),"/metadata/size"),G(V("descriptor"),"/size")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("read"),"/bytes")},G(V("clock"),"/sha256"))),C(True),"original-Ugoira-timing-bytes-unchanged")),
        ("value",G(invoke("json_decode",R(bytes=G(V("read"),"/bytes"))),"/value"))],
        Require(Q("gt",Len(G(V("value"),"/frames")),C(0)),V("value"),"actual-original-Ugoira-frame-clock"))
    define("clock",["row","source","pin"],L([("clock",G(V("source"),"/native/clockEvidence",None))],
        Require(Q("eq",G(V("pin"),"/schedule",None),C(None)),
            # With no external companion, the native archive decoder itself
            # requires the actual embedded byte-authored frame schedule.
            T(Q("eq",V("clock"),C(None)),C(None),companion),
            "learned-schedule-values-cannot-replace-an-original-clock")))
    raw=G(V("read"),"/bytes")
    original=L([("descriptor",G(V("source"),"/native/nativeResource/descriptor")),
        ("bounded",Require(Both(Q("eq",G(V("descriptor"),"/sha256"),G(V("source"),"/sha256")),
            Q("eq",G(V("descriptor"),"/size"),G(V("source"),"/bytes")),Q("le",G(V("descriptor"),"/size"),C(policy["maximumNativeSourceBytes"]))),C(True),"bounded-actual-Motion-source-identity")),
        ("read",Call("read_bounded_animation_original",G(V("source"),"/native/nativeResource/source"),C(policy["maximumNativeSourceBytes"])))],
        Require(Both(Q("eq",G(V("read"),"/metadata/size"),G(V("source"),"/bytes")),
            Q("eq",G(V("read"),"/resourcePin/sha256"),G(V("source"),"/sha256")),
            Q("eq",{"op":"bytes.sha256","bytes":raw},G(V("source"),"/sha256"))),raw,"unchanged-original-Motion-bytes"))
    define("original-bytes",["source"],original)
    # Reuse the same signed evidence handle, clock companion and K06
    # measurement policy without constructing a whole encoded byte array.
    motion_resource=G(V("source"),"/native/nativeResource/source")
    motion_descriptor=G(V("source"),"/native/nativeResource/descriptor")
    define("video-regions",["source","track","schedule","regions"],Require(Both(
        Q("eq",G(motion_descriptor,"/sha256"),G(V("source"),"/sha256")),
        Q("eq",G(motion_descriptor,"/size"),G(V("source"),"/bytes")),
        Q("gt",G(motion_descriptor,"/size"),C(0)),
        Q("le",G(motion_descriptor,"/size"),C(policy["maximumNativeSourceBytes"]))),
        {"op":"native.query","request":scoped_request(motion_resource,operation=C("conditionVideo"),
            id=G(motion_resource,"/object"),mode=C("motion-regions"),maximumSourceBytes=C(policy["maximumNativeSourceBytes"]),
            expectedSourceSha256=G(V("source"),"/sha256"),expectedSourceBytes=G(V("source"),"/bytes"),
            **{name:C(extent) for name,extent in video_limits.items()},
            motionObservation=C({key:policy[key] for key in ("maximumObservations","maximumPixelsPerObservation")}),
            track=V("track"),schedule=V("schedule"),regions=V("regions"))},
        "bounded-actual-Motion-source-identity"))
    native=G(G(V("source"),"/native",{}),"/payload",G(V("source"),"/native",{}))
    source_for_row=L([("source",call("root",V("row")))],
        Require(Q("in",G(V("row"),"/sourceWork"),G(V("source"),"/groups",G(G(V("source"),"/provenance",{}),"/groups",[]))),
            V("source"),"same-actual-source-work-for-native-Motion-measurement"))
    define("validated-source",["row"],source_for_row)
    define("decode",["row"],L([("pin",G(V("row"),"/originalMotion")),("kind",G(V("pin"),"/kind")),
        ("source",call("validated-source",V("row")))],
        T(Q("eq",V("kind"),C("native-record")),Require(Both(Q("in",G(V("row"),"/epistemic"),C(["retained-signed-native-source","prepared-native-evidence"])),
            Q("eq",G(V("source"),"/native/nativeResource",None),C(None))),native,"inferred-observation-cannot-be-reread-as-independent-native-measurement"),
            L([("bytes",call("original-bytes",V("source")))],T(Q("eq",V("kind"),C("animation-channel")),
                L([("decoded",invoke("geometry_decode",R(bytes=V("bytes"))))],
                    Require(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("source"),"/sha256")),V("decoded"),
                        "actual native Motion GLB decoder retained the signed original SHA")),
                Require(Q("eq",V("kind"),C("native-json")),G(invoke("json_decode",R(bytes=V("bytes"))),"/value"),
                    "implemented-actual-Motion-original-kind"))))))


    stereo=policy.get("stereoHingeSource")
    stereo_world=policy.get("stereoWorldPointSource")
    stereo_orientation=policy.get("stereoOrientationSource")
    maximum_orientation_views=(stereo_orientation or {}).get("maximumCameraViews",2)
    texture_policy=policy.get("originalTextureTracking")
    natural_policy=texture_policy or {}
    texture_pin=natural_policy.get("independentCalibration",{})
    texture_pixel_error=.5/max(1,natural_policy.get("pixelSubdivisions",1))
    other_texture_original=lambda source:Both(C(texture_policy is not None),
        Q("ne",G(source,"/root"),C(texture_pin.get("evidenceRoot"))),
        Q("ne",G(source,"/sha256"),C(texture_pin.get("mediaSha256"))))
    texture_selector=lambda locator,role:Merge(C(natural_policy),R(firstFramePixel=G(locator,"/firstFramePixel",None),
        seedRegion=G(locator,"/seedRegion",None),role=role,feature=role))
    stereo_pin=G(V("row"),"/originalMotion")
    companion_root=G(stereo_pin,"/companionRoot",None)
    stereo_point=Q("eq",G(stereo_pin,"/kind",None),C("stereo-world-point"))
    stereo_rotation=Q("eq",G(stereo_pin,"/kind",None),C("stereo-local-orientation"))
    declared_views=G(stereo_pin,"/stereoViews",[])
    source_roots=G(V("row"),"/sourceRoots")
    observed_domain=G(V("observed"),"/fixedHingeDomain")
    view_ref=V("viewRef")
    fixed_hinge=Q("in",G(V("row"),"/domain/quantity",None),C(["component-hinge-angle","joint-hinge-angle","relative-joint-hinge-angle"]))
    fixed_pointer=G(view_ref,"/kinematicBindingPointer",None)
    video_root=G(view_ref,"/videoRoot",None)
    eye=V("videoEye")
    definition=V("observedMarkerDefinition")
    role=V("markerRole")
    observation=V("pixelMeasurements")
    clock_offset=G(definition,"/cameraOffsetSeconds",0)
    marker_tracks=G(definition,"/tracks")
    roles={"op":"keys","value":marker_tracks}
    measured=G(observation,"/rows")
    k=V("pictureIndex")
    sample_index=V("markerIndex")
    actual=At(At(measured,sample_index),k)
    track_select=At(marker_tracks,role)
    track_quantity=G(track_select,"/quantity","calibrated-marker")
    track_is_texture=Q("eq",track_quantity,C("tracked-position"))
    # Collect sparse role rows by their actual decoded original frame ordinal.
    # A camera does not need to register every role at every picture.
    observed_tracks=Flat(Map(Range(C(0),Len(roles)),
        Map(Range(C(0),Len(At(measured,sample_index))),
            R(role=At(roles,sample_index),sample=actual),"pictureIndex"),"markerIndex"))
    by_picture={"op":"group","value":observed_tracks,"key":G(V("item"),"/sample/sourceFrame")}
    pictures={"op":"sort","order":"numeric","value":by_picture,"key":G(V("item"),"/key")}
    picture=V("picture")
    sample=G(V("item"),"/sample")
    role_rows=G(picture,"/items")
    original_picture_time=G(At(role_rows,C(0)),"/sample/time")
    capture_identity=R(time=_rational(original_picture_time,offset=_rational(clock_offset)))
    supported_roles=Map(role_rows,List(G(V("item"),"/role"),
        T(All(G(sample,"/visible"),Q("eq",V("item"),C(True))),G(sample,"/value"),C(None))))
    captured_markers=Obj(supported_roles)
    # Both raw appearance and marker coordinates are nested for arbitrary
    # world-point roles. Neither can overwrite the authenticated clock.
    capture_frames=Map(pictures,Require(Both(
        Q("eq",Len(Unique(Map(role_rows,G(V("item"),"/role")))),Len(role_rows)),
        All(role_rows,Q("eq",G(sample,"/time"),original_picture_time))),
        Merge(capture_identity,T(stereo_point,R(points=captured_markers),captured_markers)),
        "unique-role-readbacks-on-the-same-actual-original-camera-clock"),"picture")
    hinge_roles=List(C("root"),C("hinge"),C("tip"))
    joint_roles=List(*(C(key) for key in ("origin","parentX","parentY","childX","childY")))
    valid_roles=T(stereo_point,Q("eq",roles,List(G(stereo_pin,"/stereoChart/featureRole"))),
        T(stereo_rotation,Both(Q("gt",Len(roles),C(0)),All(roles,Q("in",V("item"),joint_roles))),
            Both(All(hinge_roles,Q("in",V("item"),roles)),
                All(roles,Q("in",V("item"),C(["root","hinge","tip","axis"]))))))
    define("stereo-video-frames",["row","viewRef","values"],L([
        ("candidates",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),video_root))),
        ("videoEye",Require(Both(Q("in",video_root,G(V("row"),"/sourceRoots")),Q("eq",Len(V("candidates")),C(1))),
            At(V("candidates"),C(0)),"one exact independently authorized original video for this camera")),
        ("observedMarkerDefinition",{"op":"get","value":V("values"),"path":G(view_ref,"/videoObservationPointer")}),
        ("sourceBinding",Require(Both(Q("in",G(definition,"/schema"),
            C(["asterion.native-stereo-video-marker-selection/1","asterion.native-stereo-video-feature-selection/1"])),
            Q("eq",G(definition,"/sourceRoot"),video_root),Q("eq",G(definition,"/sourceSha256"),G(eye,"/sha256")),
            Q("in",G(V("row"),"/sourceWork"),G(eye,"/groups",G(eye,"/provenance/groups",[]))),
            valid_roles,T(Q("eq",G(eye,"/native/clockEvidence",None),C(None)),C(True),
                Q("in",G(eye,"/native/clockEvidence/root"),G(V("row"),"/sourceRoots")))),
            C(True),"actual original video and camera mask-work authority")),
        ("pixelMeasurements",call("video-regions",eye,G(definition,"/track",None),
            call("clock",V("row"),eye,definition),Map(roles,
                T(track_is_texture,
                    Require(Both(Q("eq",G(definition,"/schema"),C("asterion.native-stereo-video-feature-selection/1")),
                        Q("eq",G(track_select,"/seedRegion",None),C(None)),
                        other_texture_original(eye),T(stereo_rotation,
                            C((stereo_orientation or {}).get("maximumReprojectionPixels",0.)>=texture_pixel_error),
                            T(stereo_point,C((stereo_world or {}).get("maximumReprojectionPixels",0.)>=texture_pixel_error),
                                C((stereo or {}).get("maximumReprojectionPixels",0.)>=texture_pixel_error)))),
                        R(quantity=C("tracked-position"),minimumObservedAlphaMass=C(0.),samples=G(track_select,"/samples"),
                            textureTracking=texture_selector(track_select,role)),
                        "independent original camera texture policy, commonly registered material seed and calibrated reprojection precision"),
                    Require(Q("eq",track_quantity,C("calibrated-marker")),
                        Merge(track_select,R(quantity=C("calibrated-marker"))),"known original camera feature measurement kind")),"markerRole"))),
        ("complete",Require(Both(Q("eq",G(observation,"/sourceSha256"),G(eye,"/sha256")),
            G(observation,"/completeOriginalClockObserved"),G(observation,"/originalSourcePreserved"),
            Q("eq",Len(measured),Len(roles)),
            All(Range(C(0),Len(roles)),L([("expected",G(At(marker_tracks,At(roles,sample_index)),"/samples")),
                ("actualTrack",At(measured,sample_index))],
                Both(Q("eq",Len(V("expected")),Len(V("actualTrack"))),
                    All(Range(C(0),Len(V("expected"))),Q("eq",G(At(V("actualTrack"),V("item")),"/sourceFrame"),
                        G(At(V("expected"),V("item")),"/frame"))))),"markerIndex")),
            C(True),"use actual original picture pixels and complete native video packet clock")),
    ],R(frames=capture_frames,videoRoot=video_root,videoSha256=G(eye,"/sha256"),clockOffsetSeconds=clock_offset,
        originalTrackKinds=Map(roles,R(role=role,method=track_quantity,
            textureCalibration=T(track_is_texture,C(texture_pin),C(None)),
            seedMode=T(track_is_texture,C("exact-original-shared-material-seed"),C(None))),"markerRole"),
        originalClockPin=T(Q("eq",G(eye,"/native/clockEvidence",None),C(None)),C(None),
            R(root=G(eye,"/native/clockEvidence/root"),sha256=G(eye,"/native/clockEvidence/sha256"))))))
    observed_view=L([
        ("candidates",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(view_ref,"/root")))),
        ("source",Require(Both(Q("eq",Len(V("candidates")),C(1)),Q("in",G(view_ref,"/root"),G(V("row"),"/sourceRoots"))),
            At(V("candidates"),C(0)),"one exact authorized stereo-hinge camera original")),
        ("work",Require(Q("in",G(V("row"),"/sourceWork"),G(V("source"),"/groups",G(V("source"),"/provenance/groups",[]))),
            C(True),"both actual cameras belong to the same admitted original stereo work")),
        ("bytes",call("original-bytes",V("source"))),
        ("decoded",invoke("json_decode",R(bytes=V("bytes")))),
        ("values",Require(Q("eq",G(V("decoded"),"/sourceSha256"),G(V("source"),"/sha256")),
            G(V("decoded"),"/value"),"actual pinned original stereo hinge JSON byte digest")),
        ("recordedWork",{"op":"get","value":V("values"),"path":G(view_ref,"/workPointer")}),
        ("match",Require(Both(Q("eq",V("recordedWork"),G(view_ref,"/recordedWork")),
            Q("gt",Len(V("recordedWork")),C(0))),
            C(True),"actual named camera work must agree with the signed stereo frame selector")),
        ("readback",T(Q("eq",video_root,C(None)),
            R(frames={"op":"get","value":V("values"),"path":G(view_ref,"/framesPointer")}),
            call("stereo-video-frames",V("row"),view_ref,V("values")))),
    ],Merge(R(sourceRoot=G(V("source"),"/root"),sourceSha256=G(V("source"),"/sha256"),
        projection={"op":"get","value":V("values"),"path":G(view_ref,"/projectionPointer")},
        fixedHingeBinding=T(Q("eq",fixed_pointer,C(None)),C(None),
            {"op":"get","value":V("values"),"path":fixed_pointer})),V("readback")))
    pixel_views=Filter(V("originals"),Q("ne",G(V("item"),"/videoRoot",None),C(None)))
    camera_roots=Map(V("originals"),G(V("item"),"/sourceRoot"))
    camera_hashes=Map(V("originals"),G(V("item"),"/sourceSha256"))
    video_roots=Map(pixel_views,G(V("item"),"/videoRoot"))
    video_hashes=Map(pixel_views,G(V("item"),"/videoSha256"))
    unique=lambda values:Q("eq",Len(values),Len(Unique(values)))
    camera_count=lambda views,rotation:T(rotation,
        Both(Q("ge",Len(views),C(2)),Q("le",Len(views),C(maximum_orientation_views))),Q("eq",Len(views),C(2)))
    physical_clock=T(Q("eq",Len(pixel_views),C(0)),C(True),
            Both(Q("eq",Len(pixel_views),Len(V("originals"))),
                unique(Concat(camera_roots,video_roots)),unique(Concat(camera_hashes,video_hashes)),
                Q("eq",G(V("chart"),"/clockField","time"),C("time")),
                Q("eq",_rational(G(V("chart"),"/secondsPerClockUnit")),_rational(C(1)))))
    if stereo is not None or stereo_world is not None or stereo_orientation is not None:
        population={"maximumObservations":policy["maximumObservations"],"minimumTrackSamples":policy["minimumTrackSamples"]}
        define("stereo-view",["row","viewRef"],observed_view)
        define("stereo-key",["row"],R(work=G(V("row"),"/sourceWork"),views=declared_views,
            measurementKind=G(stereo_pin,"/kind"),featureRole=T(stereo_point,G(stereo_pin,"/stereoChart/featureRole"),C(None)),
            sourceRoot=G(stereo_pin,"/sourceRoot"),companionRoot=companion_root,localOrientation=stereo_rotation))
        define("stereo-row",["row","originals"],L([
            ("views",G(stereo_pin,"/stereoViews")),("chart",G(stereo_pin,"/stereoChart")),
            ("enrolled",Require(Both(camera_count(V("views"),stereo_rotation),unique(camera_roots),unique(camera_hashes),
                Q("eq",G(At(V("views"),C(0)),"/root"),G(stereo_pin,"/sourceRoot")),
                Q("eq",G(At(V("views"),C(1)),"/root"),companion_root),
                Q("ne",G(stereo_pin,"/sourceRoot"),companion_root),
                Q("in",G(stereo_pin,"/sourceRoot"),G(V("row"),"/sourceRoots")),
                Q("in",companion_root,G(V("row"),"/sourceRoots")),
                Q("eq",G(V("chart"),"/frame"),G(V("row"),"/frame")),physical_clock,
                T(stereo_point,Both(C(stereo_world is not None),Q("in",G(V("row"),"/units"),C(["m",["m","m","m"]]))),
                    T(stereo_rotation,Both(C(stereo_orientation is not None),Q("eq",G(V("row"),"/units"),C(QUATERNION)),
                        Q("eq",G(V("row"),"/domain/quantity",None),C(JOINT_ORIENTATION)),
                        Q("eq",G(V("row"),"/kind"),C("finite-observed-field"))),
                        Both(C(stereo is not None),Q("in",G(V("row"),"/units"),C(["rad",["rad"]])))))),
                C(True),"actual metric camera roster and motion clock on the selected source work")),
            ("observed",{"op":"geometry.observe-stereo-motion-hinge","request":R(chart=V("chart"),views=V("originals"),
                requireFixedHingeBinding=fixed_hinge),
                "policy":T(stereo_point,C({**(stereo_world or {}),**population}),
                    T(stereo_rotation,C({**(stereo_orientation or {}),**population}),C({**(stereo or {}),**population})))}),
        ],Require(Both(Q("eq",G(V("observed"),"/state"),T(stereo_point,
                C("actual-observed-stereo-world-point"),
                T(stereo_rotation,C("actual-observed-stereo-local-orientation"),C("actual-observed-stereo-hinge")))),
            T(stereo_rotation,Both(Q("eq",G(observed_domain,"/quantity"),C(JOINT_ORIENTATION)),
                Q("eq",G(V("observed"),"/orientationObservation/actualRegisteredRestCoobserved"),C(True)),
                Q("eq",G(V("observed"),"/orientationObservation/predictedMissingOrientations"),C(False))),C(True)),
            Q("eq",G(V("observed"),"/sourceRoots"),camera_roots),Q("eq",G(V("observed"),"/sourceSha256"),camera_hashes),
            Q("eq",G(V("observed"),"/forceEvidence"),C(False)),Q("eq",G(V("observed"),"/canonicalMutation"),C(False)),
            T(fixed_hinge,Both(Q("eq",stereo_point,C(False)),Q("eq",G(V("row"),"/kind"),C("finite-observed-field")),
                Q("in",G(V("observed"),"/fixedHingeWitness/state",None),C(["verified-original-fixed-hinge-binding","verified-original-relative-joint-binding"]))),C(True))),
            Merge(V("row"),T(T(stereo_rotation,C(True),fixed_hinge),R(domain=observed_domain),C({})),
                R(samples=G(V("observed"),"/samples"),phaseOrigin=G(V("observed"),"/phaseOrigin"),
                representation=C("native-3d"),originalInterpolation=C("LINEAR"),
                extraction=R(kind=T(stereo_point,C("actual-calibrated-original-stereo-world-point"),
                        T(stereo_rotation,C("actual-calibrated-original-stereo-local-orientation"),C("actual-calibrated-original-stereo-hinge"))),
                    state=T(stereo_rotation,C("actual-original-local-skeleton-orientation-reopened"),C(None)),
                    signedLocalOrientationDomain=T(stereo_rotation,observed_domain,C(None)),
                    orientationObservation=G(V("observed"),"/orientationObservation",None),
                    measuredArticulation=T(T(stereo_point,C(False),Q("eq",stereo_rotation,C(False))),
                        R(armLengthsMetres=G(V("chart"),"/armLengthsMetres"),frame=G(V("observed"),"/fixedHingeWitness/frame",G(V("chart"),"/frame")),
                            registeredTwoArmGeometry=C(True)),C(None)),
                    target=T(stereo_rotation,R(joint=G(observed_domain,"/joint"),parent=G(observed_domain,"/parent")),C(None)),
                    sourceRoot=G(stereo_pin,"/sourceRoot"),companionRoot=companion_root,cameraRoots=camera_roots,
                    sourceSha256=G(V("observed"),"/sourceSha256"),sourceValuesRecomputed=C(True),forceEvidence=C(False),
                    pixelOriginals=Map(pixel_views,R(root=G(V("item"),"/videoRoot"),sha256=G(V("item"),"/videoSha256"),
                        clockOffsetSeconds=G(V("item"),"/clockOffsetSeconds"),originalTrackKinds=G(V("item"),"/originalTrackKinds"),
                        originalClockPin=G(V("item"),"/originalClockPin",None))),
                    fixedHingeWitness=G(V("observed"),"/fixedHingeWitness",None),
                    usedActualMovingProximalArmReference=G(V("observed"),"/usedActualMovingProximalArmReference",C(False)),
                    usedActualMovingAxisMarker=G(V("observed"),"/usedActualMovingAxisMarker",C(False))))),
            "measured original cameras yield kinematic motion, not invented force or canonical authority")))
        # Multiple original material roles may share a camera bank.
        # Reuse its authenticated decode, not the measurements
        # for individual points or the signed chart/clock of each task row.
        define("stereo-batch",["rows"],L([
            ("first",At(V("rows"),C(0))),("key",call("stereo-key",V("first"))),
            ("boundedViews",Require(camera_count(G(V("key"),"/views"),G(V("key"),"/localOrientation")),
                G(V("key"),"/views"),"admitted-camera-count-before-opening-originals")),
            ("authorized",Require(All(V("rows"),Both(Q("eq",call("stereo-key",V("row")),V("key")),
                All(call("capture-roots",V("row")),Q("in",V("item"),source_roots))),"row"),
                C(True),"every-reused-camera-video-and-clock-original-must-be-in-each-Motion-row-scope")),
            ("originals",Map(V("boundedViews"),call("stereo-view",V("first"),V("item")))),
        ],Map(V("rows"),call("stereo-row",V("row"),V("originals")),"row")))
    else:
        define("stereo-key",["row"],Require(C(False),C(None),"actual original stereo is outside this signed reconstruction policy"))
        define("stereo-batch",["rows"],Require(C(False),C(None),"actual original stereo is outside this signed reconstruction policy"))

    # Retain exact authored controls for actual source-curve sampling.
    authored_clip=At(Require(Q("eq",Len(V("authoredClips")),C(1)),V("authoredClips"),
        "actual unique original conventional clip identity"),C(0))
    channel=At(G(authored_clip,"/channels"),G(V("pin"),"/channel"))
    cubic=Q("eq",G(V("channel"),"/interpolation"),C("CUBICSPLINE"))
    tangent_index=Z("mul",V("index"),C(3))
    animation_sample=R(time=At(G(V("channel"),"/times"),V("index")),
        value=At(G(V("channel"),"/samples"),T(cubic,Z("add",tangent_index,C(1)),V("index"))),
        incoming=T(cubic,At(G(V("channel"),"/samples"),tangent_index),C(None)),
        outgoing=T(cubic,At(G(V("channel"),"/samples"),Z("add",tangent_index,C(2))),C(None)),
        visible=Map(Range(C(0),G(V("channel"),"/sampleWidth")),C(True)),sigma=G(V("row"),"/measurementSigma"))
    angles=G(V("pin"),"/angularChart",None)
    fitted=V("curveSource")
    angular_body=C(None)
    if angular is not None:
        angular_body=L([
            ("selectedNode",At(G(V("decoded"),"/nodes"),G(V("channel"),"/target/node"))),
            ("axis",Require(Both(Q("eq",Len(G(angles,"/axis")),C(3)),
                Q("le",A("abs",A("sub",Call("style.dot",G(angles,"/axis"),G(angles,"/axis")),C(1.))),
                    C(angular["maximumQuaternionNormError"]))),
                Call("style.unit",G(angles,"/axis")),"actual angular Motion axis and original coordinate frame")),
            ("rest",Call("motion.angle.source-quaternion",G(V("selectedNode"),"/rotation"))),
            ("restInverse",List(*(A("neg",At(V("rest"),C(i))) for i in range(3)),At(V("rest"),C(3)))),
            ("state",Require(Both(Q("eq",G(angles,"/schema"),C("asterion.native-original-hinge-angle-chart/1")),
                Q("eq",G(V("channel"),"/target/path"),C("rotation")),Q("eq",G(V("channel"),"/sampleWidth"),C(4)),
                Q("eq",G(angles,"/frame"),G(V("row"),"/frame")),
                Q("eq",G(V("selectedNode"),"/index"),G(V("channel"),"/target/node")),
                Q("in",G(V("row"),"/units"),C(["rad",["rad"]]))),
                Fold(G(fitted,"/samples"),R(samples=C([]),last=C(None)),L([
                    ("entry",Call("motion.angle.measure",V("axis"),V("restInverse"),V("sample"),V("acc")))],
                    R(samples=Concat(G(V("acc"),"/samples"),List(G(V("entry"),"/sample"))),last=G(V("entry"),"/last"))),"sample"),
                "only actual original quaternion rotation in the selected native radian chart is admissible")),
        ],Merge(fitted,R(samples=G(V("state"),"/samples"),extraction=Merge(G(fitted,"/extraction"),R(
            angularChart=angles,actualOriginalRestRotation=G(V("selectedNode"),"/rotation"),coordinateUnits=C("rad"),
            originalQuaternionTangentsRebound=C(True))))))
    orientation_chart=G(V("pin"),"/localOrientationChart",None)
    decoded_node=At(G(V("decoded"),"/nodes"),G(V("channel"),"/target/node"))
    node_ordinal=G(V("selectedRigNode"),"/index")
    parents=Filter(G(V("decoded"),"/nodes"),Q("in",node_ordinal,G(V("item"),"/children")))
    skin_matches=Filter(G(V("decoded"),"/skins"),Q("in",node_ordinal,G(V("item"),"/joints")))
    orientation=L([
        ("selectedRigNode",decoded_node),("parents",parents),
        ("actualParent",T(Q("eq",Len(V("parents")),C(0)),C(None),G(At(Require(
            Q("eq",Len(V("parents")),C(1)),V("parents"),"actual rigged source node has one parent"),C(0)),"/name"))),
        ("rest",quaternion_call("canonical",quaternion_call("unit",G(V("selectedRigNode"),"/rotation")))),
        ("domain",R(quantity=C(JOINT_ORIENTATION),joint=G(V("selectedRigNode"),"/name"),parent=V("actualParent"),
            restQuaternion=V("rest"),receiverRigCatalogDigest=G(orientation_chart,"/receiverRigCatalogDigest"),
            maximumRestDeviationRadians=G(orientation_chart,"/maximumRestDeviationRadians"),
            maximumAngularSpeedRadiansPerSecond=G(orientation_chart,"/maximumAngularSpeedRadiansPerSecond"))),
        ("checked",Require(Both(Q("eq",G(orientation_chart,"/schema"),C("asterion.native-original-skeleton-orientation-chart/1")),
            Q("eq",G(orientation_chart,"/authority"),C("independently-registered-original-joint-orientation")),
            Q("eq",G(orientation_chart,"/frame"),G(V("row"),"/frame")),
            Q("eq",G(V("row"),"/kind"),C("finite-observed-field")),Q("eq",G(V("row"),"/units"),C(QUATERNION)),
            Q("eq",G(V("channel"),"/target/path"),C("rotation")),Q("eq",G(V("channel"),"/interpolation"),C("LINEAR")),
            Q("eq",G(V("channel"),"/sampleWidth"),C(4)),Q("eq",node_ordinal,G(V("channel"),"/target/node")),
            Q("gt",Len(skin_matches),C(0)),
            kind_is(G(V("domain"),"/joint"),"string"),Q("gt",Len(G(V("domain"),"/joint")),C(0)),
            Q("eq",G(V("domain"),"/joint"),G(orientation_chart,"/joint")),
            Q("eq",V("actualParent"),G(orientation_chart,"/parent")),Q("eq",G(V("selectedRigNode"),"/mesh"),C(None)),
            kind_is(G(V("domain"),"/receiverRigCatalogDigest"),"string"),Q("eq",Len(G(V("domain"),"/receiverRigCatalogDigest")),C(64)),
            Q("gt",G(V("domain"),"/maximumRestDeviationRadians"),C(0.)),
            Q("lt",G(V("domain"),"/maximumRestDeviationRadians"),C(3.141591653589793)),
            Q("gt",G(V("domain"),"/maximumAngularSpeedRadiansPerSecond"),C(0.)),
            Q("gt",G(V("row"),"/measurementSigma"),C(0.)),
            Q("lt",G(V("row"),"/measurementSigma"),G(V("domain"),"/maximumRestDeviationRadians"))),
            C(True),"actual named original skin node, shortest-arc clock, and signed receiver orientation envelope")),
    ],Merge(fitted,R(domain=V("domain"),
        samples=Map(G(fitted,"/samples"),Merge(V("item"),R(value=quaternion_call("align",V("rest"),
            quaternion_call("unit",G(V("item"),"/value")))))),
        extraction=Merge(G(fitted,"/extraction"),R(signedLocalOrientationDomain=V("domain"),
            state=C("actual-original-local-skeleton-orientation-reopened"))))))
    scale_chart=G(V("pin"),"/componentScaleChart",None)
    scale_node=V("selectedScaleNode")
    scale_fit=V("curveSource")
    scale_role=G(V("row"),"/domain/component")
    scale_domain=V("scaleDomain")
    scale=L([
        ("selectedScaleNode",decoded_node),
        ("scaleDomain",R(quantity=C(COMPONENT_SCALE),component=scale_role,originalNode=G(scale_node,"/name"),
            restScale=G(scale_node,"/scale"),restQuaternion=quaternion_call("canonical",
                quaternion_call("unit",G(scale_node,"/rotation"))))),
        ("scaleAuthority",Require(Both(Q("eq",G(scale_chart,"/schema"),C(SCALE_CHART)),
            Q("eq",G(scale_chart,"/authority"),C("independently-registered-original-component-local-scale")),
            Q("eq",G(scale_chart,"/component"),scale_role),kind_is(scale_role,"string"),Q("gt",Len(scale_role),C(0)),
            Q("eq",G(scale_chart,"/frame"),G(V("row"),"/frame")),
            Q("eq",G(scale_chart,"/originalNode"),G(scale_node,"/name")),
            kind_is(G(scale_node,"/name"),"string"),Q("gt",Len(G(scale_node,"/name")),C(0)),
            Q("eq",G(scale_node,"/index"),G(V("channel"),"/target/node")),Q("ne",G(scale_node,"/mesh"),C(None)),
            Q("eq",G(V("channel"),"/target/path"),C("scale")),Q("eq",G(V("channel"),"/interpolation"),C("LINEAR")),
            Q("eq",G(V("channel"),"/sampleWidth"),C(3)),Q("eq",G(V("row"),"/kind"),C("finite-observed-field")),
            Q("eq",G(V("row"),"/units"),C(SCALE_UNITS)),
            All(G(scale_fit,"/samples"),valid_scale(G(scale_domain,"/restScale"),G(V("item"),"/value"),
                G(V("item"),"/sigma")))),C(True),
            "actual-original-component-local-scale-mesh-node-clock-and-identified-handedness")),
    ],Merge(scale_fit,R(domain=scale_domain,extraction=Merge(G(scale_fit,"/extraction"),R(
        signedComponentScaleDomain=scale_domain,state=C("actual-original-component-local-scale-reopened"),
        forceEvidence=C(False))))))
    define("animation",["row","decoded"],L([("pin",G(V("row"),"/originalMotion")),
        ("authoredClips",Filter(G(V("decoded"),"/animations"),Q("eq",G(V("item"),"/index"),G(V("pin"),"/animation")))),
        ("channel",channel)],
        Require(Both(Q("eq",G(V("channel"),"/target"),G(V("pin"),"/target")),
            Q("le",Len(G(V("channel"),"/times")),C(policy["maximumObservations"])),Q("gt",G(V("row"),"/measurementSigma"),C(0.0)),
            T(Q("in",G(V("row"),"/domain/quantity",None),C(["translation-displacement","component-origin-translation"])),
                Q("eq",G(V("channel"),"/target/path"),C("translation")),C(True))),
            L([("curveSource",Merge(V("row"),R(samples=Map(Range(C(0),Len(G(V("channel"),"/times"))),animation_sample,"index"),
                representation=C("native-3d"),originalInterpolation=G(V("channel"),"/interpolation"),
                sourceChannelPath=G(V("channel"),"/target/path"),
                extraction=R(kind=C("actual-original-native-animation-accessors"),sourceRoot=G(V("pin"),"/sourceRoot"),
                    sourceSha256=G(V("decoded"),"/sourceSha256"),target=G(V("channel"),"/target"),sourceValuesRecomputed=C(True)))))],
                T(Q("eq",G(V("row"),"/domain/quantity",None),C(JOINT_ORIENTATION)),
                    Require(Both(Q("eq",angles,C(None)),Q("ne",orientation_chart,C(None))),orientation,
                        "signed original local orientation source cannot be replaced by an arbitrary target"),
                    T(Q("eq",G(V("row"),"/domain/quantity",None),C(COMPONENT_SCALE)),
                        Require(Both(Q("eq",angles,C(None)),Q("eq",orientation_chart,C(None)),Q("ne",scale_chart,C(None))),
                            scale,"original scale requires its exact independent local chart, not a rotation chart"),
                        T(Q("eq",angles,C(None)),fitted,Require(C(angular is not None),angular_body,
                            "actual original hinge chart is outside this signed Motion reconstruction policy"))))),
            "actual-native-animation-target-clock-and-measurement-resolution")))

    # Group all semantic selections on one admitted source and real track.
    # The native decoder now measures one display at a time and sends only the
    # compact observed positions/colors/opacity, never a full raster tensor.
    video_pin=G(V("row"),"/originalMotion")
    define("video-key",["row"],R(root=G(video_pin,"/sourceRoot"),track=G(video_pin,"/track",None)))
    selected_texture=Q("eq",G(video_pin,"/quantity"),C("tracked-position"))
    region=Merge(R(quantity=G(video_pin,"/quantity"),minimumObservedAlphaMass=G(V("row"),"/minimumObservedAlphaMass"),
        samples=G(video_pin,"/samples")),T(selected_texture,R(textureTracking=texture_selector(video_pin,G(V("row"),"/id"))),C({})))
    valid_texture=T(selected_texture,
        Both(other_texture_original(V("source")),Q("ge",G(V("row"),"/measurementSigma"),C(texture_pixel_error))),C(True))
    valid_region=Both(Q("in",G(video_pin,"/quantity"),C(["position","opacity","color","tracked-position"])),valid_texture,
        Q("eq",G(video_pin,"/sourceRoot"),G(V("source"),"/root")),Q("in",G(V("source"),"/root"),source_roots),
        Q("in",G(V("row"),"/sourceWork"),G(V("source"),"/groups",G(G(V("source"),"/provenance",{}),"/groups",[]))),
        Q("eq",G(video_pin,"/schedule",None),C(None)),
        T(Q("eq",G(V("source"),"/native/clockEvidence",None),C(None)),C(True),
            Q("in",G(V("source"),"/native/clockEvidence/root"),G(V("row"),"/sourceRoots"))),
        Q("gt",G(V("row"),"/measurementSigma"),C(0.)),
        Q("ge",G(V("row"),"/minimumObservedAlphaMass"),C(0.)))
    observed_row=L([("row",At(V("rows"),V("index"))),("samples",At(G(V("observed"),"/rows"),V("index"))),
        ("requested",G(video_pin,"/samples"))],
        Require(Both(Q("eq",Len(V("samples")),Len(V("requested"))),
            All(Range(C(0),Len(V("requested"))),Q("eq",G(At(V("samples"),V("item")),"/sourceFrame"),
                G(At(V("requested"),V("item")),"/frame")))),
            Merge(V("row"),R(samples=Map(V("samples"),Merge(V("item"),R(sigma=G(V("row"),"/measurementSigma")))),
                representation=T(Q("in",G(video_pin,"/quantity"),C(["position","tracked-position"])),C("native-2d"),C("appearance")),
                extraction=R(kind=T(selected_texture,C("actual-original-texture-motion-track"),C("actual-original-frame-pixels")),
                    textureCalibration=T(selected_texture,C(texture_pin),C(None)),
                    seedMode=T(selected_texture,T(Q("eq",G(video_pin,"/seedRegion",None),C(None)),
                        C("exact-original-seed"),C("automatic-bounded-original-region")),C(None)),hiddenTrajectoryObserved=C(False),
                    sourceRoot=G(video_pin,"/sourceRoot"),
                    sourceSha256=G(V("observed"),"/sourceSha256"),sourceValuesRecomputed=C(True),completeOriginalClockObserved=C(True)))),
            "compact Motion measurements must correspond to the same actual requested frame ordinals"))
    define("video-batch",["rows"],L([
        ("first",At(V("rows"),C(0))),("source",call("root",V("first"))),
        ("valid",Require(All(V("rows"),Both(valid_region,Q("eq",G(V("row"),"/sourceWork"),G(V("first"),"/sourceWork"))),"row"),
            C(True),"actual shared attributed work and selectors for each original Motion observation")),
        ("schedule",call("clock",V("first"),V("source"),G(V("first"),"/originalMotion"))),
        ("observed",call("video-regions",V("source"),G(G(V("first"),"/originalMotion"),"/track",None),
            V("schedule"),Map(V("rows"),region,"row")))],
        Require(Both(Q("eq",G(V("observed"),"/sourceSha256"),G(V("source"),"/sha256")),
            G(V("observed"),"/completeOriginalClockObserved"),G(V("observed"),"/originalSourcePreserved"),
            Q("eq",Len(G(V("observed"),"/rows")),Len(V("rows")))),
            Map(Range(C(0),Len(V("rows"))),observed_row,"index"),"actual bounded original Motion frame clock and source identity")))
    native_value={"op":"get","value":V("decoded"),"path":G(V("pin"),"/pointer")}
    native_row=L([("actual",native_value)],Require(Both(Q("eq",G(V("actual"),"/sourceWork"),G(V("row"),"/sourceWork")),
        Q("eq",G(V("actual"),"/schema"),C("asterion.motion-measurement/1"))),
        Merge(V("row"),G(V("actual"),"/measurement"),R(**{key:G(V("row"),"/"+key) for key in
            ("id","system","sourceWork","partition","sourceRoots","sourceMeasurementRoot","extractorRevision","epistemic")}),R(extraction=R(kind=C("actual-original-or-signed-native-measurement"),
            sourceRoot=G(V("pin"),"/sourceRoot"),sourcePath=G(V("pin"),"/pointer"),sourceValuesRecomputed=C(True)))),"actual-attributed-native-motion-observation"))
    define("native-row",["row","decoded"],L([("pin",G(V("row"),"/originalMotion"))],native_row))
    raw_pin=G(V("row"),"/originalMotion")
    define("raw-key",["row"],R(root=G(raw_pin,"/sourceRoot"),kind=G(raw_pin,"/kind")))
    same_key=Q("eq",call("raw-key",V("row")),call("raw-key",V("first")))
    common=R(root=G(V("source"),"/root"),sha256=G(V("source"),"/sha256",None),
        lease=G(V("source"),"/native/nativeResource/source",None))
    use_source=V("checkedSource")
    same_original=R(root=G(use_source,"/root"),sha256=G(use_source,"/sha256",None),
        lease=G(use_source,"/native/nativeResource/source",None))
    define("raw-batch",["rows"],L([
        ("first",At(V("rows"),C(0))),
        ("source",call("validated-source",V("first"))),
        ("kind",G(V("first"),"/originalMotion/kind")),
        ("authorized",Require(All(V("rows"),L([("checkedSource",call("validated-source",V("row")))],
            Both(same_key,Q("eq",same_original,common),T(Q("eq",V("kind"),C("native-record")),
                Q("in",G(V("row"),"/epistemic"),C(["retained-signed-native-source","prepared-native-evidence"])),C(True)))),"row"),
            C(True),"all observations independently admit the very same exact native source and scope")),
        ("decoded",call("decode",V("first"))),
    ],Map(V("rows"),T(Q("eq",V("kind"),C("animation-channel")),call("animation",V("row"),V("decoded")),
        call("native-row",V("row"),V("decoded"))),"row")))

    source_matches=Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(V("row"),"/sourceMeasurementRoot")))
    direct=L([("sources",source_matches),("source",Require(Q("eq",Len(V("sources")),C(1)),At(V("sources"),C(0)),"one-actual-prepared-Motion-source")),
        ("matches",Filter(G(native,"/reconstructionEvidence/observations"),Q("eq",G(V("item"),"/id"),G(V("row"),"/id"))))],
        Require(Both(Q("in",G(V("row"),"/epistemic"),C(["retained-signed-native-source","prepared-native-evidence"])),
            Q("eq",Len(V("matches")),C(1)),Q("eq",G(At(V("matches"),C(0)),"/sourceWork"),G(V("row"),"/sourceWork"))),
            Merge(V("row"),At(V("matches"),C(0)),R(**{key:G(V("row"),"/"+key) for key in
                ("id","system","sourceWork","partition","sourceRoots","sourceMeasurementRoot","extractorRevision","epistemic")}),
                R(extraction=R(kind=C("actual-original-or-signed-native-measurement"),sourceRoot=G(V("source"),"/root"),
                    sourcePath=C("/reconstructionEvidence/observations"),sourceValuesRecomputed=C(True)))),
            "inferred-Motion-targets-require-actual-original-source-extraction"))
    from .knowledge_motion_native_observer import native_observer_functions
    f.update(native_observer_functions(namespace,plan,operations))
    # Partition by the byte and capture lineage exposed by the actual
    # authorized evidence descriptors, not just by caller-defined work names.
    root=V("root")
    optional_keys=List(G(V("source"),"/sha256",None),G(V("source"),"/source_hash",None),
        G(V("source"),"/provenance/originalSha256",None))
    nonempty=lambda value:T(kind_is(value,"string"),Q("gt",Len(value),C(0)),C(False))
    define("capture-keys",["root"],L([
        ("matches",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),root))),
        ("source",Require(Q("eq",Len(V("matches")),C(1)),At(V("matches"),C(0)),"actual-pinned-Motion-capture-descriptor")),
        ("lineage",G(V("source"),"/provenance/captureLineage",[]))],
        Concat(List(R(kind=C("root"),value=root)),
            Map(Filter(optional_keys,nonempty(V("item"))),R(kind=C("original-byte-identity"),value=V("item"))),
            Map(Filter(V("lineage"),nonempty(V("item"))),R(kind=C("capture-lineage"),value=V("item"))))))
    primary_root=G(V("row"),"/originalMotion/sourceRoot",G(V("row"),"/sourceMeasurementRoot",None))
    define("camera-capture-roots",["view"],L([("videoRoot",G(V("view"),"/videoRoot",None))],
        Concat(List(G(V("view"),"/root")),T(Q("eq",V("videoRoot"),C(None)),C([]),
            L([("matches",Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),V("videoRoot")))),
                ("video",Require(Q("eq",Len(V("matches")),C(1)),At(V("matches"),C(0)),"one-actual-camera-video-capture")),
                ("clock",G(V("video"),"/native/clockEvidence",None))],
                T(Q("eq",V("clock"),C(None)),List(V("videoRoot")),List(V("videoRoot"),G(V("clock"),"/root"))))))))
    capture_roots=T(Q("eq",G(V("row"),"/originalMotion/kind",None),C("video-region")),
        L([("clock",G(call("root",V("row")),"/native/clockEvidence",None))],T(Q("eq",V("clock"),C(None)),List(primary_root),
            List(primary_root,G(V("clock"),"/root")))),
        T(Q("in",G(V("row"),"/originalMotion/kind",None),C(["stereo-hinge","stereo-world-point","stereo-local-orientation"])),
            L([("views",Require(camera_count(declared_views,stereo_rotation),declared_views,
                "admitted-camera-count-before-capture-lineage-traversal"))],
                Unique(Concat(List(primary_root,companion_root),
                    Flat(Map(V("views"),call("camera-capture-roots",V("item"))))))),List(primary_root)))
    define("capture-roots",["row"],capture_roots)
    links=Flat(Map(V("rows"),L([("captures",call("capture-roots",V("row")))],
        Require(All(V("captures"),Q("in",V("item"),source_roots)),
            Map(Flat(Map(V("captures"),call("capture-keys",V("item")))),
                R(key=V("item"),partition=G(V("row"),"/partition"),work=G(V("row"),"/sourceWork"))),
            "every-original-Motion-capture-is-authorized-in-its-own-measurement-row")),"row"))
    keys=Map(V("links"),G(V("item"),"/key"))
    define("disjoint-captures",["rows"],L([("links",links)],
        Require(Q("eq",Len(Unique(V("links"))),Len(Unique(keys))),V("rows"),
            "one-original-capture-or-lineage-cannot-count-as-separate-independent-Motion-works")))
    is_video=Q("eq",G(G(V("row"),"/originalMotion",{}),"/kind",None),C("video-region"))
    is_stereo=Q("in",G(G(V("row"),"/originalMotion",{}),"/kind",None),C(["stereo-hinge","stereo-world-point","stereo-local-orientation"]))
    define("prepare",["rows"],L([
        ("rows",call("disjoint-captures",V("rows"))),
        ("videos",Filter(V("rows"),is_video,"row")),
        ("videoKeys",Unique(Map(V("videos"),call("video-key",V("item"))))),
        ("videoRows",Flat(Map(V("videoKeys"),call("video-batch",Filter(V("videos"),
            Q("eq",call("video-key",V("item")),V("key")))),"key"))),
        ("videoById",Obj(Map(V("videoRows"),List(G(V("item"),"/id"),V("item"))))),
        ("stereoRows",Filter(V("rows"),is_stereo,"row")),
        ("stereoKeys",Unique(Map(V("stereoRows"),call("stereo-key",V("item"))))),
        ("stereoObserved",Flat(Map(V("stereoKeys"),call("stereo-batch",Filter(V("stereoRows"),
            Q("eq",call("stereo-key",V("item")),V("key")))),"key"))),
        ("stereoById",Obj(Map(V("stereoObserved"),List(G(V("item"),"/id"),V("item"))))),

        ("rawRows",Filter(V("rows"),Both(Q("ne",G(V("row"),"/originalMotion",None),C(None)),
            Q("eq",is_video,C(False)),Q("eq",is_stereo,C(False))),"row")),
        ("rawKeys",Unique(Map(V("rawRows"),call("raw-key",V("item"))))),
        ("rawObserved",Flat(Map(V("rawKeys"),call("raw-batch",Filter(V("rawRows"),
            Q("eq",call("raw-key",V("item")),V("key")))),"key"))),
        ("originalById",Obj(Map(V("rawObserved"),List(G(V("item"),"/id"),V("item")))))],
        Call("motion.source.observe-rows",Map(V("rows"),
            T(is_video,At(V("videoById"),G(V("row"),"/id")),T(is_stereo,At(V("stereoById"),G(V("row"),"/id")),
                T(Q("eq",G(V("row"),"/originalMotion",None),C(None)),direct,At(V("originalById"),G(V("row"),"/id"))))),"row"))))
    return f
