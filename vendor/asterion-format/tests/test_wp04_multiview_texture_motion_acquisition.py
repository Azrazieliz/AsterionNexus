"""Future raw-original, sparse unmarked-camera K06 fit acceptance.

The opt-in case must enroll actual clips and signed calibrated image-space
feature selectors. It is not a recorded fixture result or an empirical pass.
"""
import json
import math
import os
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import rational
from asterion.owned.contracts import OwnedFault


def test_future_unmarked_camera_banks_reconstruct_and_reuse_only_actually_supported_motion():
    path=os.environ.get("ASTERION_WP04_ORIGINAL_TEXTURE_RIG_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll distinctly authorized unmarked-camera fit, selection and independent original pose works.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.original-texture-rig-acquisition/1"
    assert {"product_execution","independent_evaluation"}<=set(case["phaseGrants"])
    source=case["creator"]
    inputs=dict(case["inputs"])
    library=NativeLibrary(case["nativeLibrary"])
    with library.open(source["path"],**source["opening"]) as session:
        # Capability receipts must be fresh. No fixture-supplied recording is
        # materialized as a guessed quaternion or synthetic camera track.
        evidence=[dict(item) for item in inputs["evidence"]]
        for attachment in case["originalAttachments"]:
            item=evidence[attachment["evidenceOrdinal"]]
            request=attachment["clipAttach"]
            assert request["method"]=="clipAttach"
            lease=session.request(request)
            native=dict(item["native"])
            resource=dict(native["nativeResource"])
            binding=dict(resource["source"])
            assert binding["namespace"]==lease["namespace"] and binding["revision"]==lease["revision"]
            binding.update({k:lease[k] for k in ("lease","lease_epoch","generation")})
            resource["source"]=binding
            native["nativeResource"]=resource
            item["native"]=native
        inputs["evidence"]=evidence
        result=session.request({"method":"nativeInvoke","namespace":source["namespace"],"revision":source["revision"],
            "operation":case["fitOperation"],"inputs":inputs})["result"]

    assert result["state"]=="fitted-unaccepted-native-knowledge"
    assert result["canonicalWrite"] is False
    fitted=result["fittedKnowledge"][case["system"]]
    assert fitted["independentlyAccepted"] is False
    motion=fitted["value"]
    assert motion["domain"]["receiverRigCatalogDigest"]==case["originalRigCatalogDigest"]
    witnesses=motion["localOrientationOriginalWitnesses"]
    assert {"fit","selection"}=={row["partition"] for row in witnesses}
    originals=[]
    for row in witnesses:
        support=row["orientationObservation"]
        assert support["cameraCount"]>=3
        assert support["complementaryOcclusionSamples"]>0
        assert support["partialCameraClockSamples"]>0
        assert support["predictedMissingOrientations"] is False
        assert len(row["cameraRoots"])==support["cameraCount"]
        assert len(set(row["sha256"]))==support["cameraCount"]
        by_video={item["sha256"]:item["originalTrackKinds"] for item in row["pixelOriginals"]}
        assert len(by_video)==support["cameraCount"]
        assert all(any(track["method"]=="tracked-position" for track in tracks) for tracks in by_video.values())
        originals.extend((*row["sha256"],*by_video))
    assert len(set(originals))==len(originals)

    holdout=case["independentJointOriginal"]
    assert holdout["sha256"] not in originals
    with Path(holdout["path"]).open("rb") as stream:
        raw=stream.read(case["maximumIndependentOriginalBytes"]+1)
    assert len(raw)<=case["maximumIndependentOriginalBytes"]
    assert sha256(raw).hexdigest()==holdout["sha256"]
    measured=json.loads(raw)
    assert measured["authority"]=="independent-original-measured-local-joint-pose"
    assert measured["joint"]==motion["domain"]["joint"]
    samples={rational(row["time"]):row["localQuaternion"] for row in measured["observations"]}
    assert samples
    intervals=[(rational(s["startClock"]),rational(s["endClock"])) for s in motion["segments"]]
    assert intervals
    if case.get("requireAsynchronousFitWorkClock"):
        fit_works={row["work"] for row in witnesses if row["partition"]=="fit"}
        selection_works={row["work"] for row in witnesses if row["partition"]=="selection"}
        assert len(fit_works)>=2
        corroborated=[entry for segment in motion["segments"] for entry in segment["originalFitSupport"]
            if entry["constrainedBetweenVisibleWorks"]>0]
        assert corroborated and all(0<entry["actualWorks"]<len(fit_works) for entry in corroborated)
        assert any(segment["fitBetweenKnotObservations"] for segment in motion["segments"])
        assert all({p["work"] for p in segment["fitBetweenKnotObservations"]}<=fit_works and
            {p["work"] for p in segment["selectionObservations"]}<=selection_works for segment in motion["segments"])
    for gap in case["fullyHiddenClocks"]:
        t=rational(gap)
        assert not any(start<t<end for start,end in intervals)
    def angular_distance(a,b):
        dot=abs(sum(x*y for x,y in zip(a,b,strict=True)))
        return 2*math.acos(min(1.,dot/(math.hypot(*a)*math.hypot(*b))))
    compared=0
    for segment,(start,end) in zip(motion["segments"],intervals,strict=True):
        assert segment["interpolation"]=="quaternion-shortest-arc"
        for t,field in ((start,"first"),(end,"last")):
            if t in samples:
                assert angular_distance(segment[field],samples[t])<=case["maximumIndependentAngularErrorRad"]
                compared+=1
    assert compared>=case["minimumIndependentComparedKnots"]
