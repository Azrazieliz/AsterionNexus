"""Future independent native/standard playback qualification of finite K06 → E04."""
from fractions import Fraction
import json
import math
import os
from pathlib import Path

import pytest
import shutil
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import rational
from asterion.owned.contracts import Budget,OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession
from asterion.owned.spatial_finite_motion_native import defaults


@pytest.mark.parametrize(("environment","angular","multiple","joint","child","relative"),[
    ("ASTERION_WP04_FINITE_E04_CASE",False,False,False,False,False),("ASTERION_WP04_FINITE_HINGE_E04_CASE",True,False,False,False,False),
    ("ASTERION_WP04_FINITE_CONCURRENT_E04_CASE",True,True,False,False,False),
    ("ASTERION_WP04_FINITE_SKIN_HINGE_E04_CASE",True,False,True,False,False),
    ("ASTERION_WP04_FINITE_CHILD_HINGE_E04_CASE",True,False,True,True,False),
    ("ASTERION_WP04_FINITE_RELATIVE_JOINT_E04_CASE",True,True,True,True,True)])
def test_signed_finite_ordinary_e04_renders_one_shot_apng_and_refuses_gaps_and_loops(environment,angular,multiple,joint,child,relative):
    path=os.environ.get(environment)
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll independently the owned nonperiodic K06 and ordinary E04 playback files.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    if case["schema"]!="asterion.wp04.finite-k06-e04-playback/1":
        raise OwnedFault("incomplete_worked_fixture","Expected the exact independently measured finite replay cohort.")
    grants=frozenset(case["phaseGrants"])
    receiver,motion=(case[role] for role in ("animation","motion"))
    attach=case["attachment"]
    assert attach["method"]=="clipAttach" and (attach["namespace"],attach["revision"])==(motion["namespace"],motion["revision"])
    assert receiver["namespace"]!=motion["namespace"] and receiver["opening"].get("edit") is True
    assert not (receiver["opening"].get("dependencies") or motion["opening"].get("dependencies"))
    assert not any(motion["opening"].get(key) for key in ("signingKeyFile","edit","construct","publication"))
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    ref=lambda step,pointer:{"observedStep":step,"pointer":pointer}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="wp04-finite-spatial-") as directory:
        scratch=Path(directory)
        animation=scratch/"animation.asterion"
        shutil.copyfile(receiver["path"],animation)
        fetched=[motion]+([case["secondMotion"]] if multiple else [])
        assert len({row["namespace"] for row in fetched})==len(fetched)
        assert all(row["namespace"]!=receiver["namespace"] and not any(row["opening"].get(key)
            for key in ("signingKeyFile","edit","construct","publication")) for row in fetched)
        receiver_options={**receiver["opening"],"dependencies":[{"path":row["path"],"revision":row["revision"]} for row in fetched]}
        files={"animation":ExperimentFile(animation,receiver["namespace"],receiver["revision"],"E04",receiver_options,
                    writable_root=scratch,allowed_effects=frozenset({"clipAttach"})),
               "motion":ExperimentFile(Path(motion["path"]),motion["namespace"],motion["revision"],"K06",motion["opening"])}
        pin=lambda label:{key:ref(label,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}
        handle=pin("attach")
        extra=[]
        attach_steps=[{"id":"attach","file":"animation","request":attach}]
        if multiple:
            other=fetched[1]
            files["secondMotion"]=ExperimentFile(Path(other["path"]),other["namespace"],other["revision"],"K06",other["opening"])
            attached=case["secondAttachment"]
            assert attached["method"]=="clipAttach" and (attached["namespace"],attached["revision"])==(other["namespace"],other["revision"])
            attach_steps.append({"id":"attach-second","file":"animation","request":attached})
            extra.append(pin("attach-second"))
        inputs={**defaults(),**case["ordinaryInputs"],"finiteMotionSource":handle,"playback":"once","outputFormat":"apng",
                "revision":receiver["revision"],"additionalFiniteMotionSources":extra}
        invocation={"method":"nativeInvoke","namespace":receiver["namespace"],"revision":receiver["revision"],
            "operation":case["operation"],"inputs":inputs}
        trial={"schema":"asterion.native-experiment/1","immutableReceivers":list(files),"steps":[*attach_steps,
            {"id":"play-once","request":invocation,"artifacts":[{
                "id":"actual-once","pointer":"/result/artifacts/0","kind":"inline-codec",
                "mediaTypes":["image/apng"],"maximumBytes":case["reader"]["maximumBytes"]}]},
            {"id":"wrong-loop","request":{**invocation,"inputs":{**inputs,"playback":"repeat"}},"expectedError":"E_ASSERT"},
            {"id":"missing-original-interval","request":{**invocation,"inputs":{**inputs,**case["gapControls"]}},"expectedError":"E_ASSERT"},
        ]}
        if multiple:
            trial["steps"].append({"id":"same-target-twice","request":{**invocation,
                "inputs":{**inputs,"additionalFiniteMotionSources":[handle]}},"expectedError":"E_ASSERT"})
        if joint:
            independent=case["independentJointMarker"]
            assert set(independent["originalCameraSha256"]).isdisjoint(case["fitAndSelectionOriginalSha256"])
            assert len(set(independent["originalCameraSha256"]))>=2
            assert case["joint"]!=case["unselectedComponent"]
            if child:
                assert math.dist(independent["localAxis"],independent["worldAxis"])>0.1
                assert math.dist(independent["localPivot"],independent["worldPivot"])>0.1
                trial["steps"].append({"id":"nonrigid-original-parent","request":{**invocation,
                    "inputs":{**inputs,"nativeScene":case["nonrigidParentScene"]}},"expectedError":"E_ASSERT"})
            trial["steps"].extend([
                {"id":"outside-retained-joint-envelope","request":{**invocation,
                 "inputs":{**inputs,"nativeScene":case["narrowEnvelopeScene"]}},"expectedError":"E_ASSERT"},
                {"id":"unsupported-joint-is-not-an-object","request":{**invocation,
                 "inputs":{**inputs,"nativeScene":case["objectInsteadOfJointScene"]}},"expectedError":"E_ASSERT"}])
        if angular:
            trial["steps"].extend([
                {"id":"wrong-original-pivot","request":{**invocation,
                 "inputs":{**inputs,"nativeScene":case["offPivotScene"]}},"expectedError":"E_ASSERT"},
                {"id":"wrong-pinned-component","request":{**invocation,
                 "inputs":{**inputs,"motionComponent":case["unselectedComponent"]}},"expectedError":"E_ASSERT"},
                {"id":"automatic-pinned-component","request":{**invocation,
                 "inputs":{**inputs,"motionComponent":""}}}])
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
                budget=budget,phase_grants=grants,capture_root=scratch) as runner,runner.run(trial) as observed,observe_outputs(observed,
                {"actual-once":{**case["reader"],"mediaTypes":["image/apng"]}},budget,scratch_root=scratch) as conventional:
            rows=observed.native_state["steps"]
            actual=rows["play-once"]["result"]["result"]
            authored,=(row["payload"] for row in actual["objects"]
                        if row["id"]==actual["construction"] and row["type"]=="owned:E04-construction")
            timeline=authored["scene"]["timeline"]
            assert authored["collisionClaimed"] is False and authored["playback"]["repeat"] is False
            assert timeline["periodic"] is False
            assert (timeline["sourcePins"][0]["namespace"],timeline["sourcePins"][0]["revision"])==(motion["namespace"],motion["revision"])
            assert len(timeline["channels"])==(2 if multiple else 1)
            lane=timeline["channels"][0]
            assert lane["target"]==({"kind":"joint","id":case["joint"]} if joint else {"kind":"component","id":case["component"]})
            assert lane["path"]==("rotation" if angular else "translation")
            assert [rational(key) for key in lane.get("times",timeline["times"])]==[rational(key) for key in case["measuredKnots"]]
            if multiple:
                assert authored["motionInterpretation"]==("kinematic-concurrent-independent-rig-and-object-targets"
                    if relative else "kinematic-concurrent-independent-components")
                assert rows["same-target-twice"]["observation"]["actualNativeDispatch"]
                secondary=timeline["channels"][1]
                if relative:
                    assert secondary["target"]=={"kind":"joint","id":case["movingParentJoint"]}
                    assert secondary["path"]=="rotation" and secondary["nativeBinding"]=="observed-root-joint-skin"
                    assert len({tuple(q) for q in secondary["samples"]})>=2
                    assert authored["cooperatingFiniteMotions"][0]["kind"]=="kinematic-measured-parent-relative-joint-hinge"
                    scene_joints={row["id"]:row for row in authored["scene"]["joints"]}
                    assert scene_joints[case["joint"]]["parent"]==case["movingParentJoint"]
                else:
                    assert secondary["target"]=={"kind":"component","id":case["secondComponent"]}
                    assert secondary["path"]=="translation"
                    assert all(math.dist(a,b)<=case["secondMaximumErrorMetres"] for a,b in
                        zip(secondary["samples"],case["secondOriginalTranslations"],strict=True))
                assert [rational(t) for t in secondary["times"]]==[rational(t) for t in case["secondMotionKnots"]]
                assert (timeline["sourcePins"][1]["namespace"],timeline["sourcePins"][1]["revision"])==(
                    case["secondMotion"]["namespace"],case["secondMotion"]["revision"])
            if joint:
                assert lane["nativeBinding"]==("observed-relative-joint-skin" if relative else
                    "observed-stationary-joint-skin" if child else "observed-root-joint-skin")
                if not relative:
                    assert authored["motionInterpretation"]==("kinematic-stationary-chain-joint-hinge"
                        if child else "kinematic-fixed-root-joint-hinge")
                else:
                    domain=authored["measuredFiniteMotion"]["domain"]
                    assert domain["quantity"]=="relative-joint-hinge-angle"
                    assert math.isclose(math.hypot(*domain["restParentForward"]),1.0,abs_tol=1e-7)
                    assert math.isclose(math.hypot(*scene_joints[case["joint"]]["translation"]),
                        domain["restParentLengthMetres"],abs_tol=domain["maximumRestParentGeometryErrorMetres"])
                    assert {rational(t) for t in lane["times"]}!={rational(t) for t in timeline["channels"][1]["times"]}
                if child:
                    assert rows["nonrigid-original-parent"]["observation"]["actualNativeDispatch"]
                assert authored["scene"]["joints"]==inputs["nativeScene"]["joints"]
                assert authored["scene"]["components"]==inputs["nativeScene"]["components"]
                assert authored["scene"]["inverse_bind_matrices"]==inputs["nativeScene"]["inverse_bind_matrices"]
                for key in ("outside-retained-joint-envelope","unsupported-joint-is-not-an-object","wrong-original-pivot"):
                    assert rows[key]["observation"]["actualNativeDispatch"]
                observations=authored["renderMetadata"]
                times=[rational(t) for t in authored["samples"]]
                keys={rational(t) for t in lane.get("times",timeline["times"])}
                truth={rational(row["time"]):row for row in independent["observations"]}
                assert len(truth)>=3 and set(truth)<=set(times) and set(truth)-keys
                points=[]
                for index,time in enumerate(times):
                    if time not in truth: continue
                    sample,=tuple(p for p in observations[index]["sampledSurfacePointObservation"]["points"]
                        if p["id"]==independent["surfaceProbe"])
                    assert sample["component"]==independent["skinnedComponent"]
                    assert sample["state"]=="observed-target-raster-fragment"
                    actual=sample["worldPositionMetres"]
                    points.append(actual)
                    assert math.dist(actual,truth[time]["actualWorldPositionMetres"])<=independent["maximumErrorMetres"]
                assert max(math.dist(points[0],p) for p in points[1:])>3*independent["maximumErrorMetres"]
            elif angular:
                if not multiple: assert authored["motionInterpretation"]=="kinematic-fixed-origin-hinge"
                # Independent original world-space markers are sampled on a
                # receiver with a documented identity rest orientation.
                axis=case["originalUnitAxis"]
                source,pivot=case["originalRestMarker"],case["originalWorldPivot"]
                relative=[p-o for p,o in zip(source,pivot,strict=True)]
                def cross(a,b):
                    return [a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]
                for q,measurement in zip(lane["samples"],case["independentMarkerAtKnots"],strict=True):
                    assert abs(sum(v*v for v in q)-1)<1e-6
                    t=[2*v for v in cross(q[:3],relative)]
                    out=[o+p+q[3]*a+b for o,p,a,b in zip(pivot,relative,t,cross(q[:3],t),strict=True)]
                    assert math.dist(out,measurement)<=case["maximumMarkerErrorMetres"]
                assert all(abs(a-b)<=1e-8 for a,b in zip(
                    timeline["channels"][0]["samples"][-1][:3],
                    [a*math.sin(case["originalFinalAngleRadians"]/2) for a in axis],strict=True))
                assert all(rows[key]["observation"]["actualNativeDispatch"] for key in ("wrong-original-pivot","wrong-pinned-component"))
                implicit=rows["automatic-pinned-component"]["result"]["result"]
                observation,=(row["payload"] for row in implicit["objects"] if row["id"]==implicit["construction"])
                assert observation["scene"]["timeline"]==timeline
                rest={part["id"]:part for part in inputs["nativeScene"]["components"]}
                assert len(rest)>1
                assert {part["id"]:part for part in observation["scene"]["components"]}==rest
            else:
                tracks=case["measuredTranslationsMetres"]
                assert len(tracks)==len(lane["samples"])
                assert all(abs(a-b)<=case["maximumErrorMetres"] for observed,expected in zip(lane["samples"],tracks,strict=True)
                            for a,b in zip(observed,expected,strict=True))
            reopened=conventional.records["actual-once"]["decoded"]
            assert reopened["envelope"]["plays"]==1
            assert len(reopened["frames"])==len(authored["samples"])
            assert sum((rational(frame["duration"]) for frame in reopened["frames"]),Fraction(0))==rational(timeline["duration"])
            assert all(rows[key]["observation"]["actualNativeDispatch"] for key in ("wrong-loop","missing-original-interval"))
