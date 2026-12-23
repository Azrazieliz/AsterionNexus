"""Authored future signed D10/G06 scenario; this source creates no artifacts."""
from copy import deepcopy
from fractions import Fraction
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_wp04_scenarios import observe_worked_scenario, validate_worked_request
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_d10_frame_projection import MODE, d10_frame_projection
from asterion.owned.wp04_d10_native_trial import CLIPS, FORMAT, build_d10_native_trial
from asterion.owned.wp04_d10_qualification import d10_measurement_input, seal_d10_task
from asterion.owned.wp04_d10_style_observation import _triangle, _visible
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def _freeze_source_shape():
    # Construction-only test. Runtime qualification below cannot use any of
    # these unauthenticated pins, substitute numbers or source shape stubs.
    sources={role:{"namespace":role,"revision":str(i)*64,"signedManifestChunk":"a"*64,"closureDigest":"b"*64,
                   "operation":operation,"mechanism":"signed:"+role} for i,(role,operation) in enumerate((
        ("animation","produce/spatial/ordinary"),("breathing","motion.mechanical-fields"),
        ("wind","motion.mechanical-fields"),("art-style","style.highlight-visibility/ink")),1)}
    for role in CLIPS:
        sources[role]["lease"]="owner/"+role
        if role!="art-style":
            sources[role].update(object=role+":profile",drivers=[role+"/law"],verificationOperation="motion.verify-cycle",
                                 verificationMechanism=role+":cycle")
    attachments={role:{"method":"clipAttach","namespace":sources[role]["namespace"],"revision":sources[role]["revision"],
        "manifestChunk":sources[role]["signedManifestChunk"],"policy":{"activeLease":sources[role]["lease"]}} for role in CLIPS}
    times=[[0,1],[1,1],[2,1]]
    paints={name:[dict(frame=30*i,time=t,point=[7,7],visible=i!=1,
        expectedRgb=[[5,6]]*3,excludedRgb=[[40,45]]*3) for i,t in enumerate(times)] for name in FORMAT}
    target={"component":"dyed","role":"garment-highlight","triangle":0,"weights":[[.5,.25,.25],[.25,.25,.5]],"parameter":.5}
    truth={
        "wp04D10StyleCalibration":{"target":target,"times":times,"maximumProjectedPixelsError":.02,
                                   "maximumOcclusionParameterError":.00001,"maximumActualProbePositionErrorMetres":.00001},
        "wp04PaintedTrack":{"surfaceRole":"garment-highlight","track":"woven-highlight","exports":paints},
        "wp04PeriodicDynamics":{"linearStep":"solve","maximumScaledSeam":.0001},
        "wp04ContinuousModeCalibration":{"maximumPositionMetres":.00002,"maximumRateMetresPerSecond":.002},
        "wp04ContinuousMaterialContact":{"policy":{"pairs":[{"identity":"stitch"}]}},
        "wp04ContinuousClearance":{"policy":{"pairs":[{"negative":"garment","positive":"hair"}]}},
        "wp04BrightnessMaterial":{"scene":"/result/objects/1/payload/scene","component":"dyed","material":0,"channel":2},
        "wp04DecodedPlaybackAgreement":{"comparisonTimes":[[i,1] for i in range(6)],
            "regions":[{"identity":"dyed","rectangle":[0,0,9,9],"maximumVideoPixel":8},
                       {"identity":"locked","rectangle":[7,7,9,9],"maximumVideoPixel":4}]}}
    mimes=["image/apng","application/zip","video/quicktime"]
    return dict(sources=sources,attachments=attachments,
        spatial_inputs={"view":{},"nativeDynamics":{"duration":[6,1],"periodic":True}},
        projection={"maximumInstances":8,"maximumVertices":80,"maximumTriangles":80},depth_error=.00001,truth=truth,
        readers={key:dict(mediaTypes=[mime],maximumBytes=8<<20,maximumFrames=180,maximumPixels=1<<27,
                         retainFrames=MODE,maximumRetainedProjectionBytes=1<<20) for key,mime in zip(FORMAT,mimes,strict=True)},
        equation_tolerances={key:.000001 for key in numerical_references("D10")},owner_policy={},max_input_bytes=32<<20)


def test_d10_enrollment_uses_one_real_ordinary_operation_for_three_bounded_artifacts():
    recipe=_freeze_source_shape()
    compiled=build_d10_native_trial(**recipe)
    payload=compiled["request"]
    assert validate_worked_request(payload,{"profile":"E04","fixtures":["D10"]})["fixture"]=="D10"
    steps=payload["experiments"]["candidate"]["steps"]
    solve=steps[-1]
    assert [row["id"] for row in steps]==["breathing","wind",*["d10-attach-"+r for r in CLIPS],"solve"]
    assert [row["id"] for row in solve["artifacts"]]==list(FORMAT)
    assert [row["pointer"] for row in solve["artifacts"]]==[f"/result/artifacts/{i}" for i in range(3)]
    sources=solve["request"]["inputs"]["motionSources"]
    for row,role in zip(sources,CLIPS[:2],strict=True):
        assert row["object"]["observedStep"]==role
        assert row["verification"]["lease"]["observedStep"]=="d10-attach-"+role
    assert solve["request"]["inputs"]["nativeSpatialStyle"]["source"]["revision"]["observedStep"]=="d10-attach-art-style"
    tampered=deepcopy(recipe)
    tampered["attachments"]["art-style"]["policy"]["activeLease"]="substitute"
    with pytest.raises(OwnedFault,match="different actual signed file or lease"):
        build_d10_native_trial(**tampered)


def test_d10_independent_exact_view_triangle_detects_actual_occlusion_interval_interior():
    f=Fraction
    camera={"projection":"orthographic","origin":[0,0,0],"forward":[0,0,1],"right":[1,0,0],"up":[0,1,0],"near":.125}
    segment=((f(-2),f(0),f(2)),(f(2),f(0),f(2)))
    triangle=((f(-1),f(-1),f(1)),(f(1),f(-1),f(1)),(f(0),f(1),f(1)))
    budget=Budget(1<<20,10_000,0)
    assert _triangle(camera,segment,triangle,budget)==[(f(3,8),f(5,8))]
    assert _visible([(f(3,8),f(5,8))])==[(f(0),f(3,8)),(f(5,8),f(1))]
    behind=tuple((x,y,z+2) for x,y,z in triangle)
    assert _triangle(camera,segment,behind,budget)==[]


def test_actual_d10_shared_solve_decoded_exports_signed_motion_style_and_gate():
    envelope=os.environ.get("ASTERION_WP04_D10_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case",
            "Independently enroll the signed two K06 sources, authored E04 scene, K04, qualified native evaluators and protected D10 evidence.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d10-native-qualification/1"
            or not {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","The actual native source fixture belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=build_d10_native_trial(**case["recipe"])
    signed=case["instrumentFile"]
    original=case["files"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d10-") as directory, library.open(
            signed["path"],**{**signed["openOptions"],"revision":signed["revision"]}) as inspection:
        root=Path(directory)
        files={}
        for role,profile in (("animation","E04"),("breathing","K06"),("wind","K06"),("art-style","K04")):
            file=original[role]
            source=Path(file["path"])
            opts=deepcopy(file["options"])
            disposable=role=="animation"
            if disposable:
                source=root/"animation.asterion"
                shutil.copyfile(file["path"],source)
                opts["edit"]=True
                opts["dependencies"]=[{"path":original[clip]["path"],"revision":original[clip]["revision"]} for clip in CLIPS]
            files[role]=ExperimentFile(source,file["namespace"],file["revision"],profile,opts,writable_root=root if disposable else None,
                allowed_effects=frozenset({"clipAttach"}) if disposable else frozenset())
        backend=SessionBackend(inspection,expected_namespace=signed["namespace"],expected_revision=signed["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in signed["offers"])
        handle=NativeHandle(**signed["profileHandle"])
        context=backend.context(pins={signed["namespace"]:signed["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=signed["path"],trust=signed["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=signed["independentReadBytes"])
        row,task=seal_d10_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        assert validate_worked_request(request,row,truth=task["truth"])["fixture"]=="D10"
        readers=request["outputObservations"]["candidate"]
        projector=d10_frame_projection(readers,task["truth"],budget)
        native_grant=ExperimentGrant(**case["experimentGrant"])
        with NativeExperimentSession(library,files,primary="animation",grant=native_grant,budget=budget,phase_grants=grants,
                                     artifact_roots=(root,), capture_root=root) as runner:
            with runner.run(request["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,readers,budget,scratch_root=root,frame_projection=projector) as decoded:
                independent=observe_worked_scenario("D10",executed.native_state,decoded.records,budget,truth=task["truth"])
                proof=independent["actualNativeSignedStylePlayback"]
                assert proof["sampledVisible"]>=2 and proof["sampledOccluded"]>=1 and proof["actualSingleSolveMediaCount"]==3
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,
                                        {**decoded.records,"wp04-worked-observation":independent})
                actual_task,actual_product=d10_measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(actual_task,None,actual_product,budget)
                    assert result["verdict"]=="true" and result["receipt"]
