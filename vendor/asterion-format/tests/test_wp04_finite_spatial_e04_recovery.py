"""Future paired actual finite E04 journal recovery and all-frame conventional readback."""
from contextlib import ExitStack
from fractions import Fraction
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import decode_images,png_schedule,rational,reserved
from asterion.owned.contracts import Budget,OwnedFault
from asterion.owned.independent_glb import IndependentGLB


def _hash_frames(raw,budget,limits,*,png=False):
    timing=png_schedule(raw,budget)
    def project(_,frame):
        rgba=frame["rgba"]
        budget.charge(work=len(rgba))
        return frame["width"],frame["height"],sha256(rgba).hexdigest()
    with decode_images(raw,budget,maximum_frames=1 if png else limits["maximumFrames"],
                       maximum_pixels=limits["maximumPixels"],projector=project) as decoded:
        return list(decoded),timing


def _read(library,host,task,stage,identity,expected,maximum,budget,consume):
    request={**host,"task":task,"stage":stage,"artifact":identity}
    info=library.task({**request,"operation":"artifactInfo"})
    assert info["sha256"]==expected and 0<info["bytes"]<=maximum
    with reserved(budget,info["bytes"]*2+65536):
        data=bytearray()
        while len(data)<info["bytes"]:
            start=len(data)
            end=min(start+65536,info["bytes"])
            chunk=library.task({**request,"operation":"readArtifact","start":start,"end":end})
            assert chunk["actual"] and len(chunk["bytes"])==end-start
            budget.charge(work=end-start)
            data.extend(chunk["bytes"])
        assert sha256(data).hexdigest()==expected
        return consume(bytes(data))


def _observe_glb(raw,budget,case,timeline):
    proof=case["glbWitness"]
    actual=[]
    with IndependentGLB(raw,budget,**case["glbReaderLimits"]) as reader:
        assert len(reader.document["animations"])==1
        document=reader.document
        nodes=document["nodes"]
        clip=document["animations"][0]
        lanes={(nodes[row["target"]["node"]]["name"],row["target"]["path"]):row for row in clip["channels"]}
        assert len(lanes)==len(clip["channels"])==len(timeline["channels"])
        for lane in timeline["channels"]:
            actual_lane=lanes[(lane["target"]["id"],lane["path"])]
            definition=clip["samplers"][actual_lane["sampler"]]
            assert definition.get("interpolation","LINEAR")==lane["interpolation"]
            knots=[float(rational(k)) for k in lane.get("times",timeline["times"])]
            observed=[row[0] for row in reader.accessor(definition["input"])]
            assert len(observed)==len(knots) and all(a<b for a,b in zip(observed,observed[1:]))
            assert all(abs(a-b)<=proof["maximumClockErrorSeconds"] for a,b in zip(observed,knots,strict=True))
        if "componentScale" in case:
            expected=case["componentScale"]
            lane=lanes[(expected["component"],"scale")]
            definition=clip["samplers"][lane["sampler"]]
            keys=reader.accessor(definition["output"])
            assert len(keys)==len(expected["independentKeys"]) and all(len(row)==3 for row in keys)
            assert all(abs(actual-wanted)<=expected["maximumRatioError"] for row,reference in
                       zip(keys,expected["independentKeys"],strict=True) for actual,wanted in zip(row,reference,strict=True))
        assert len(proof["observedPoses"])>=3
        assert any(rational(p["time"]) not in {rational(k) for k in timeline["times"]} for p in proof["observedPoses"])
        for row in proof["observedPoses"]:
            time=float(rational(row["time"]))
            mesh=reader.pose(animation=0,time=time,include_geometry=True)
            primitive,=tuple(p for p in mesh["primitives"] if nodes[p["node"]]["name"]==row["node"]
                and p["primitive"]==row["primitive"])
            if row["skinned"]:
                assert primitive["skinJoints"]>0
            observed=primitive["actualPositions"][row["originalVertexOrdinal"]]
            assert math.dist(observed,row["independentlyMeasuredWorldMetres"])<=proof["maximumPoseErrorMetres"]
            actual.append(observed)
    return (sha256(raw).hexdigest(),actual)


def _observe(library,case,root,budget,*,interrupt):
    host={**case["hostOptions"],"journal":str(root)}
    specification=case["taskSpecification"]
    task=specification["id"]
    request=specification["request"]
    limits=case["limits"]
    assert specification["continuation_protocol"]=="asterion.continuation/1"
    assert specification["entry"]["operation"].startswith("produce/finite-spatial-motion-task/")
    assert request["outputFormat"]=="apng" and request["playback"]=="once"
    assert request["frameCount"]>=3
    assert request["finiteMotionSource"]["revision"]==case["independentlyEnrolledMotion"]["revision"]
    accepted=library.task({**host,"operation":"submit","spec":specification})["task"]
    assert accepted["status"]=="queued" and accepted["stage"]==0
    wants_glb=request.get("includeAnimatedGlb",False)
    paused=None
    with ExitStack() as stack:
        session=stack.enter_context(library.open(case["executable"],**case["openOptions"]))
        for stage in range(1,limits["maximumStages"]+1):
            run=session.request({**host,"method":"nativeTask","operation":"run","task":task})
            assert run["stageExecuted"] is True and not run.get("incomplete")
            current=library.task({**host,"operation":"state","task":task})
            assert current["task"]["stage"]==stage and current["task"]["spec"]==accepted["spec"]
            checkpoint=current["checkpoint"]
            product=checkpoint["native_state"]
            if current["task"]["status"]=="completed":
                break
            assert current["task"]["status"]=="queued" and product["outputs"]==[]
            if interrupt and paused is None and product["completedFrames"]==1:
                assert checkpoint["phase"]=="retained-one-finite-spatial-frame"
                assert checkpoint["continuation"]["frontier"]["prepared"]["scene"]["timeline"]["periodic"] is False
                library.task({**host,"operation":"pause","task":task,"reason":{"qualification":"retained-first-native-picture"}})
                stack.close()
                session=stack.enter_context(library.open(case["executable"],**case["openOptions"]))
                historical=library.task({**host,"operation":"checkpoint","task":task,"stage":stage})["checkpoint"]
                assert historical==checkpoint
                paused=stage
                library.task({**host,"operation":"resume","task":task})
        else:
            raise AssertionError("Finite staged playback exhausted its exact enrolled stage bound")
    assert (paused is not None)==interrupt
    construction,=(rec["payload"] for rec in product["objects"] if rec["id"]==product["construction"])
    artifact,=(row for row in product["artifacts"] if row["filename"].endswith(".apng"))
    assert construction["playback"]["repeat"] is False and construction["collisionClaimed"] is False
    timeline=construction["scene"]["timeline"]
    assert timeline["periodic"] is False
    if "componentScale" in case:
        expected=case["componentScale"]
        lane,=timeline["channels"]
        assert construction["motionInterpretation"]=="kinematic-observed-component-local-scale"
        assert lane["target"]=={"kind":"component","id":expected["component"]}
        assert lane["path"]=="scale" and lane["interpolation"]=="LINEAR"
        assert len(lane["samples"])==len(expected["independentKeys"])
        assert all(len(row)==3 and all(abs(a-w)<=expected["maximumRatioError"] for a,w in zip(row,truth,strict=True))
                   for row,truth in zip(lane["samples"],expected["independentKeys"],strict=True))
        assert wants_glb, "this cohort independently reopens the editable conventional scale animation"
    source,=construction["sourcePins"]
    assert source["revision"]==case["independentlyEnrolledMotion"]["revision"]
    assert source["namespace"]==case["independentlyEnrolledMotion"]["namespace"]
    if "characterInEnvironment" in case:
        authority=case["characterInEnvironment"]
        character=construction["characterSource"]
        environment=construction["retainedE03Scene"]
        assert (character["namespace"],character["revision"],character["bindingGeometryDigest"],character["rigCatalogDigest"])==(
            authority["characterNamespace"],authority["characterRevision"],authority["bodyDigest"],authority["rigDigest"])
        assert (environment["namespace"],environment["revision"],environment["object"])==(
            authority["environmentNamespace"],authority["environmentRevision"],authority["environmentConstruction"])
        assert character["namespace"]!=environment["namespace"] and request["nativeScene"] is None
        ret=construction["scene"]["nativeCharacterSupplement"]
        assert ret["nativeCharacterGeometryUnchanged"] is True and ret["nativeCharacterRigUnchanged"] is True
        assert set(ret["independentAdditionalComponentIds"])==set(authority["originalSceneComponentIds"])
        assert {"kind":"joint","id":authority["movingJoint"]} in [row["target"] for row in timeline["channels"]]
        if "measuredElement" in authority:
            element=authority["measuredElement"]
            assert request["nativeCharacterElements"] is not None
            receipt,=tuple(p for p in construction["characterElements"] if
                element["component"] in p["independentAdditionalComponentIds"])
            source=receipt["independentCharacterElementSource"]
            assert (source["namespace"],source["revision"])==(element["namespace"],element["revision"])
            assert receipt["measuredElementPoseProvenance"]["bodyRigCatalogDigest"]==authority["rigDigest"]
            assert receipt["nativeCharacterGeometryUnchanged"] is True and receipt["nativeCharacterRigUnchanged"] is True
            cloth,=tuple(p for p in construction["scene"]["components"] if p["id"]==element["component"])
            assert len(cloth["joint_indices"])==len(cloth["weights"])==len(cloth["vertices"])
        for frame in construction["frameJournal"]:
            points={p["id"]:p for p in frame["sampledSurfacePointObservation"]["points"]}
            original=points[authority["stationaryEnvironmentProbe"]]
            assert original["component"] in authority["originalSceneComponentIds"]
            assert math.dist(original["worldPositionMetres"],authority["stationaryIndependentWorldMetres"])<=authority["maximumPositionErrorMetres"]
    ids={}
    for identity in checkpoint["artifacts"]:
        info=library.task({**host,"operation":"artifactInfo","task":task,"stage":stage,"artifact":identity})
        assert info["name"] not in ids
        ids[info["name"]]=identity
    name=artifact.get("taskArtifactName",specification["entry"]["namespace"]+"@"+
                       specification["entry"]["revision"]+"/"+artifact["id"])
    playback,schedule=_read(library,host,task,stage,ids[name],artifact["sha256"],limits["maximumPlaybackBytes"],budget,
        lambda data:_hash_frames(data,budget,limits))
    assert schedule["plays"]==1
    assert len(playback)==len(construction["frameJournal"])==request["frameCount"]
    elapsed=Fraction(0)
    for index,(display,row,clock) in enumerate(zip(playback,construction["frameJournal"],schedule["frames"],strict=True)):
        assert row["index"]==index and rational(row["time"])==elapsed
        elapsed+=rational(clock["duration"])
        assert rational(clock["duration"])==rational(row["duration"])
        picture,_=_read(library,host,task,stage,ids[row["name"]],row["sha256"],limits["maximumFrameBytes"],budget,
            lambda data:_hash_frames(data,budget,limits,png=True))
        assert picture==[display]
    assert elapsed==rational(timeline["duration"])
    if wants_glb:
        glb,=tuple(row for row in product["artifacts"] if row["filename"].endswith(".glb"))
        assert construction["alternateExportStatus"]["glb"]["state"]=="available"
        assert checkpoint["native_state"]["outputs"]==product["outputs"]
        output,=tuple(row for row in product["objects"] if row["id"]==product["outputs"][0])
        assert {"format":"glb","resource":glb["id"],"filename":glb["filename"]} in output["payload"]["exports"]
        scene_file=_read(library,host,task,stage,ids[glb["taskArtifactName"]],glb["sha256"],limits["maximumGlbBytes"],budget,
            lambda data:_observe_glb(data,budget,case,timeline))
    else:
        scene_file=None
    return timeline,playback,construction["frameJournal"],scene_file


@pytest.mark.parametrize("environment",["ASTERION_WP04_FINITE_SPATIAL_RECOVERY_CASE","ASTERION_WP04_FINITE_GLB_RECOVERY_CASE",
    "ASTERION_WP04_FINITE_CHARACTER_ENVIRONMENT_RECOVERY_CASE"])
def test_recover_same_signed_finite_timeline_and_reopen_every_native_and_conventional_frame(environment):
    path=os.environ.get(environment)
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual E04, the exact signed finite K06 source and scoped private task lease.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    if (case["schema"]!="asterion.wp04.finite-spatial-recovery-cohort/1"
            or not {"product_execution","independent_evaluation","private_fixture_construction"}<=set(case["phaseGrants"])):
        raise OwnedFault("execution_not_authorized","Finite spatial recovery and readback belong only to later physical qualification.")
    assert case["taskSpecification"]["request"].get("includeAnimatedGlb",False)==(environment=="ASTERION_WP04_FINITE_GLB_RECOVERY_CASE")
    assert ("characterInEnvironment" in case)==(environment=="ASTERION_WP04_FINITE_CHARACTER_ENVIRONMENT_RECOVERY_CASE")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-finite-native-journal-") as directory:
        target=Path(directory)
        straight=_observe(library,case,target/"continuous",budget,interrupt=False)
        resumed=_observe(library,case,target/"resumed",budget,interrupt=True)
    assert straight==resumed
