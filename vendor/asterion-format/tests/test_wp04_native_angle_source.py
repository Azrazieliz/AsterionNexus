"""Future source checks for original angular Motion chart acquisition."""
from asterion.knowledge_motion_native_angles import angle_source_functions


def walk(term):
    if isinstance(term,dict):
        yield term
        for child in term.values():
            yield from walk(child)
    elif isinstance(term,list):
        for child in term:
            yield from walk(child)


def test_quaternion_to_angular_track_owns_the_phase_chart_and_derivative_measurement():
    functions=angle_source_functions({"angularSource":{"maximumQuaternionNormError":1.e-6,
        "maximumPerpendicularQuaternion":1.e-5,"maximumPerpendicularTangent":1.e-4,
        "maximumUnaliasedAnglePerKnot":1.8}})
    measure=list(walk(functions["motion.angle.measure"]))
    rate=list(walk(functions["motion.angle.rate"]))
    assert any(node.get("operator")=="atan2" for node in measure)
    assert any(node.get("path")=="/incoming" for node in measure)
    assert any(node.get("path")=="/outgoing" for node in measure)
    assert any(node.get("path")=="/last" for node in measure)
    assert any(node.get("code")=="actual cubic quaternion tangent leaves the admitted hinge axis" for node in rate)
    assert any(node.get("name")=="motion.angle.quaternion-product" for node in rate)


def test_motion_video_measurement_uses_original_clock_not_candidate_schedules():
    from asterion.knowledge_motion_native_evidence import motion_source_functions
    entries={"geometry_decode":"geometry","video_decode":"bounded-video","json_decode":"clock","motion_observe":"trajectory"}
    terms=motion_source_functions("creator",{"entries":entries,"reconstruction_policy":{
        "maximumNativeSourceBytes":4096,"maximumPixelsPerObservation":32,"maximumObservations":20,
        "maximumDimensions":32,"observationNumerics":{"maximumExpressionNodes":4096,"maximumExpressionDepth":64,
            "continuous":{"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1e-8,"scaledTolerance":1e-8}}}},
        {value:value for value in entries.values()})
    whole=list(walk(terms["motion.source.video-batch"]["body"]))
    assert any(node.get("name")=="motion.source.original-bytes" for node in whole)
    assert any(node.get("path")=="/completeOriginalClockObserved" for node in whole)
    assert not any(node.get("path")=="/frames/values" for node in whole)


def test_original_motion_preflight_checks_each_row_and_keeps_one_decode_per_source_kind():
    from asterion.knowledge_motion_native_evidence import motion_source_functions
    entries={"geometry_decode":"geometry","video_decode":"bounded-video","json_decode":"clock","motion_observe":"trajectory"}
    terms=motion_source_functions("creator",{"entries":entries,"reconstruction_policy":{
        "maximumNativeSourceBytes":4096,"maximumPixelsPerObservation":32,"maximumObservations":20,
        "maximumDimensions":32,"observationNumerics":{"maximumExpressionNodes":4096,"maximumExpressionDepth":64,
            "continuous":{"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1e-8,"scaledTolerance":1e-8}}}},
        {value:value for value in entries.values()})
    batch=list(walk(terms["motion.source.raw-batch"]["body"]))
    assert sum(node.get("name")=="motion.source.decode" for node in batch)==1
    assert sum(node.get("name")=="motion.source.validated-source" for node in batch)==2
    assert any(node.get("code")=="all observations independently admit the very same exact native source and scope" for node in batch)
    assert any(node.get("path")=="/index" for node in walk(terms["motion.source.animation"]["body"]))
    prepare=terms["motion.source.prepare"]["body"]
    assert prepare["bindings"][0]["value"]["name"]=="motion.source.disjoint-captures"
    assert any(node.get("name")=="motion.source.capture-roots" for node in walk(terms["motion.source.disjoint-captures"]["body"]))
    assert any(node.get("path")=="/native/clockEvidence" for node in walk(terms["motion.source.capture-roots"]["body"]))


def test_stereo_reuse_preflights_every_rows_original_authority_before_opening_a_camera_bank():
    from asterion.knowledge_motion_native_evidence import motion_source_functions
    entries={"geometry_decode":"geometry","video_decode":"bounded-video","json_decode":"clock","motion_observe":"trajectory"}
    terms=motion_source_functions("creator",{"entries":entries,"reconstruction_policy":{
        "maximumNativeSourceBytes":4096,"maximumPixelsPerObservation":32,"maximumObservations":20,
        "maximumDimensions":32,"observationNumerics":{"maximumExpressionNodes":4096,"maximumExpressionDepth":64,
            "continuous":{"maximumIntervals":4096,"maximumDepth":24,"minimumParameterWidth":1e-8,"scaledTolerance":1e-8}},
        "minimumTrackSamples":4,"stereoOrientationSource":{"maximumCameraViews":4}}},
        {value:value for value in entries.values()})
    batch=terms["motion.source.stereo-batch"]["body"]["bindings"]
    steps=[item["name"] for item in batch]
    assert steps.index("authorized")<steps.index("originals")
    guard=list(walk(batch[steps.index("authorized")]))
    assert any(node.get("name")=="motion.source.capture-roots" for node in guard)
    assert any(node.get("path")=="/sourceRoots" for node in guard)
    key=terms["motion.source.stereo-key"]["body"]["fields"]
    assert key["measurementKind"]["path"]=="/kind"
    assert key["featureRole"]["then"]["path"]=="/stereoChart/featureRole"
    lineage=list(walk(terms["motion.source.capture-roots"]["body"]))
    assert any(node.get("code")=="admitted-camera-count-before-capture-lineage-traversal" for node in lineage)
