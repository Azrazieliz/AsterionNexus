"""Future signed original multi-axis K06/K01 replay; assertion source only."""
import json
import math
import os
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import rational
from asterion.owned.contracts import OwnedFault
from asterion.owned.independent_glb import IndependentGLB


def _quaternion_error(a,b):
    joint_dot=abs(sum(x*y for x,y in zip(a,b,strict=True)))
    return 2*math.acos(min(1.,joint_dot/(math.hypot(*a)*math.hypot(*b))))


def test_future_actual_original_orientation_reaches_owned_joint_and_portable_pose():
    """Only a later separately authorized phase may supply and execute the fixture."""
    from hashlib import sha256
    from asterion.owned.contracts import Budget
    from asterion.owned.conformance import reserved

    path=os.environ.get("ASTERION_WP04_FINITE_ORIGINAL_ORIENTATION_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual signed K01/K06 and disjoint original K06 fit, selection and independent playback sources.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.original-native-orientation-playback/1"
    assert {"product_execution","independent_evaluation"}<=set(case["phaseGrants"])
    target=case["originalJoint"]
    library=NativeLibrary(case["nativeLibrary"])
    inputs=dict(case["ordinaryInputs"],includeAnimatedGlb=True,playback="once")
    source={**case["files"]}
    assert len({row["namespace"] for row in source.values()})==3
    assert inputs["nativeScene"] is None and inputs["retainedSceneSource"] is None
    budget=Budget(**case["observationBudget"])
    glb_limit=case["maximumGlbBytes"]
    with library.open(source["animation"]["path"],**source["animation"]["opening"]) as session:
        for role,field in (("motion","finiteMotionSource"),("character","nativeCharacterScene")):
            attach=case["attachments"][role]
            assert attach["method"]=="clipAttach" and attach["namespace"]==source[role]["namespace"] and attach["revision"]==source[role]["revision"]
            granted=session.request(attach)
            inputs[field]={**case["offers"][role],
                **{k:granted[k] for k in ("namespace","revision","lease","lease_epoch","generation")}}
        outcome=session.request({"method":"nativeInvoke","namespace":source["animation"]["namespace"],
            "revision":source["animation"]["revision"],"operation":case["operation"],"inputs":inputs})["result"]
        construction,=tuple(row["payload"] for row in outcome["objects"] if row["id"]==outcome["construction"])
        assert construction["motionInterpretation"]=="kinematic-observed-local-joint-orientation"
        assert construction["characterSource"]["rigCatalogDigest"]==case["originalRigCatalogDigest"]
        lane,=construction["scene"]["timeline"]["channels"]
        assert lane["nativeBinding"]=="observed-local-orientation-skin"
        assert lane["target"]=={"kind":"joint","id":target}
        rates=construction["measuredFiniteMotion"]["samples"]
        assert all(row["angularVelocityUnits"]=="rad/s" and row["angularVelocityFrame"]=="local-joint-body"
                   and row["derivativeFromLeft"] is None and row["derivativeFromRight"] is None for row in rates)
        moving_rates=[row["angularVelocityFromRight"] for row in rates[:-1]]
        assert all(rate is not None and math.hypot(*rate)>0 for rate in moving_rates)
        assert any(math.dist(a,b)>case["minimumIndependentAngularRateChange"] for a,b in zip(moving_rates,moving_rates[1:]))
        original=case["independentOrientationOriginal"]
        assert original["sha256"] not in case["fitAndSelectionOriginalSha256"]
        path=Path(original["path"])
        size=path.stat().st_size
        assert 32<=size<=case["maximumGlbBytes"]
        with reserved(budget,size+65536):
            with path.open("rb") as stream:
                raw_truth=stream.read(size+1)
            assert len(raw_truth)==size and sha256(raw_truth).hexdigest()==original["sha256"]
            with IndependentGLB(raw_truth,budget,**case["glbReaderLimits"]) as heldout:
                node,=tuple(i for i,row in enumerate(heldout.document["nodes"]) if row.get("name")==original["targetJoint"])
                truth=[]
                for sample,key in zip(lane["samples"],construction["sourceTimes"],strict=True):
                    expected=heldout._channels(original["animation"],float(rational(key)))[node]["rotation"]
                    truth.append(expected)
                    assert _quaternion_error(sample,expected)<=case["maximumOrientationErrorRadians"]
                base=truth[0]
                def multiply(a,b):
                    x,y,z,w=a
                    X,Y,Z,W=b
                    return (w*X+x*W+y*Z-z*Y,w*Y-x*Z+y*W+z*X,w*Z+x*Y-y*X+z*W,w*W-x*X-y*Y-z*Z)
                vectors=[multiply((*(-v for v in base[:3]),base[3]),q)[:3] for q in truth[1:]]
                directions=[tuple(x/math.hypot(*v) for x in v) for v in vectors if math.hypot(*v)>0.05]
                assert any(math.sqrt(max(0.,1.-sum(x*y for x,y in zip(a,b,strict=True))**2))>0.1
                    for a in directions for b in directions)  # real nonparallel local orientation, not a hinge
        artifact,=tuple(row for row in outcome["artifacts"] if row["mime"]=="model/gltf-binary")
        raw=artifact["bytes"]
        raw=raw["nativeBytes"] if isinstance(raw,dict) else raw
        assert len(raw)<=glb_limit
        with reserved(budget,len(raw)*2+65536):
            raw=bytes(raw)
            assert sha256(raw).hexdigest()==artifact["sha256"]
            with IndependentGLB(raw,budget,**case["glbReaderLimits"]) as observer:
                rig=observer.document["nodes"]
                heldout=case["independentObservedPoses"]
                native_times={rational(t) for t in construction["scene"]["timeline"]["times"]}
                assert len(heldout)>=3 and any(rational(p["time"]) not in native_times for p in heldout)
                for item in heldout:
                    posed=observer.pose(animation=0,time=float(rational(item["time"])),include_geometry=True)
                    mesh,=tuple(p for p in posed["primitives"] if rig[p["node"]]["name"]==item["component"]
                        and p["primitive"]==item["primitive"])
                    assert mesh["skinJoints"]>0
                    assert math.dist(mesh["actualPositions"][item["vertexOrdinal"]],
                        item["separatelyMeasuredPositionMetres"])<=case["maximumWorldErrorMetres"]
