"""Authored future source checks; this does not initialize a device or run a codec."""
from asterion.owned.animation_vector_continuation import vector_task_program


def _walk(value):
    if isinstance(value,dict):
        yield value
        for child in value.values():
            yield from _walk(child)
    elif isinstance(value,list):
        for child in value:
            yield from _walk(child)


def test_frame_journal_retains_source_lease_and_exact_independently_sampled_terminal():
    keys=("frame","png","apng","ugoira","mov")
    plan={"operation":"produce/planar-vector-task/main","entries":{name:name for name in keys},
        "mechanism_identity":"E04-private:8cda0c8a-fe23-49bd-8d3e-dc435fb21927","request_defaults":{},
        "vector_long_policy":{"maximumFrames":400,"maximumEncodedFrameBytes":4<<20},
        "vector_motion_policy":{"limits":{"drivers":8,"motion_sources":4},"maximumCycles":16}}
    terms=vector_task_program("E04-private",plan,{name:name for name in keys})
    functions=terms["functions"]
    checks=list(_walk(functions["vector.task.live"]["body"]))
    assert any(row.get("name")=="vector.motion.fields" for row in checks)
    assert any(row.get("code")=="live original vector authority before resuming" for row in checks)
    single=list(_walk(functions["vector.task.append"]["body"]))
    assert any(row.get("path")=="/observation/rawDigest" for row in single)
    assert any(row.get("path")=="/revisionRetainedOtherLayerLaws" for row in single)
    assert any(row.get("path")=="/protectedPixelSamplesExactlyRechecked" for row in single)
    body=functions["vector.task.initialize"]["body"]
    initialize=list(_walk(body))
    from asterion.knowledge_providers import C,G,V
    from asterion.owned.animation_vector_native import vector_prior_requested
    selected=next(binding["value"] for binding in body["bindings"] if binding["name"]=="saved")
    assert selected["condition"]==vector_prior_requested(G(V("captured"),"/previousVectorAnimation",C(None)))
    assert selected["else"]==C(None)
    assert any(row.get("path")=="/previousVectorAnimation" for row in initialize)
    assert any(row.get("path")=="/rendererObservation/terminalRasterDigest" for row in initialize)
    assert any(row.get("code")=="durable selective vector correction retains the exact original drawing, Motion laws and frame clock"
               for row in initialize)
    assert any(row.get("path")=="/continuousAppearance" for row in single)
    assert any(row.get("path")=="/uniformDisplacementIncluded" for row in single)
    assert any(row.get("path")=="/exactAnalyticSampleDerivativeBinding" for row in single)
    assert any(row.get("op")=="record" and "taskArtifactName" in row["fields"] for row in single)
    completion=list(_walk(functions["vector.task.finish"]["body"]))
    assert any(row.get("path")=="/observation/startRasterDigest" for row in completion)
    assert any(row.get("path")=="/continuousAppearance" for row in completion)
    assert any(row.get("path")=="/uniformDisplacementIncluded" for row in completion)
    assert any(row.get("path")=="/exactAnalyticSampleDerivativeBinding" for row in completion)
    assert any(row.get("path")=="/observation/closed" for row in completion)
    assert any(row.get("value")=="asterion.native-animation-frames/1" for row in completion)
    assert any(row.get("op")=="record" and "journal" in row.get("fields",{}) and
               {"index","duration"} <= row["fields"].keys() for row in completion)
    assert not any(row.get("op")=="record" and "retained" in row.get("fields",{}) and
                   {"index","duration"} <= row["fields"].keys() for row in completion)


def test_future_native_vector_journal_reopens_every_phase_and_retains_same_actual_playback():
    from contextlib import nullcontext
    from copy import deepcopy
    from fractions import Fraction
    from hashlib import sha256
    import json
    import os
    from pathlib import Path
    import tempfile

    from asterion.native_host import NativeLibrary
    from asterion.owned.conformance import decode_images,png_schedule
    from asterion.owned.contracts import Budget,OwnedFault

    path=os.environ.get("ASTERION_WP04_DURABLE_VECTOR_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll an exact signed E01/K06 clip set and the owned E04 vector task under independent execution authorization.")
    case=json.loads(Path(path).read_text("utf-8"))
    assert case["schema"]=="asterion.wp04.native-vector-interruption-cohort/1"
    assert case["executionAuthorized"] is True and case["independentEvaluationAuthorized"] is True
    spec=case["taskSpecification"]
    assert spec["continuation_protocol"]=="asterion.continuation/1"
    assert spec["entry"]["operation"].startswith("produce/planar-vector-task/")
    request=spec["request"]
    assert request["outputFormat"]=="apng" and not request.get("nativeInputs")
    assert request["drawingSource"] and request.get("motionSources")
    n=request["frameCount"];assert type(n) is int and 4<=n<=case["observer"]["maximumFrames"]
    paused=case["pauseAfterRetainedFrame"]
    assert type(paused) is int and 1<=paused<n
    library=NativeLibrary(case["nativeLibrary"])
    task=spec["id"]

    def connect(session):
        for clip in case["clipRequests"]:
            assert clip["method"]=="clipAttach"
            assert session.request(deepcopy(clip))["receiverUnchanged"] is True

    if form:=case.get("actionControl"):
        # Exercise the same signed recoverable form as the Android/web
        # production card, not the standalone journal-only fixture route.
        assert request.get("previousVectorAnimation")
        options={**case["openOptions"],"taskRuntime":form["host"]}
        port={"method":"derivativeTask","namespace":spec["entry"]["namespace"],"revision":spec["entry"]["revision"]}
        card={**port,"object":form["card"],"action":form.get("action","produce")}
        with library.open(case["executable"],**options) as session:
            connect(session)
            if baseline:=form.get("baselineTask"):
                restored=session.request({**port,"operation":"result","task":baseline})
                assert restored["construction"]==request["previousVectorAnimation"]
                # Read only actual retained source frames. Their exact clock
                # and pixels must match the independent predecessor decoding.
                output,=restored["outputs"]
                inspect={**port,"method":"nativeRetainedAnimationCorrection","operation":"inspect-frame",
                         "object":output["object"],"expected":port["revision"],"maxEdge":64}
                expected=case["revisionObserver"]["previousOrderedRgbaDigests"]
                duration=Fraction(**case["expectedDuration"])
                assert len(expected)==n
                for index,digest in enumerate(expected):
                    sample=session.request({**inspect,"frame":index})
                    assert sample["frame"]==index and sample["frameCount"]==n
                    assert sample["namespace"]==port["namespace"] and sample["revision"]==port["revision"]
                    assert sample["object"]==output["object"] and sample["conventionalExport"] is False
                    assert sample["decodedRgbaSha256"]==digest
                    assert len(sample["argb"])==sample["width"]*sample["height"]<=64*64
                    for key,tick in (("start",index),("end",index+1),("duration",n)):
                        assert Fraction(*map(int,sample["clock"][key]))==duration*tick/n
            prompt=session.request({**card,"operation":"prepare"})["taskPrompt"]
            control,=[row for row in prompt["parameterControls"] if row["id"]=="previousVectorAnimation"]
            offered={row["value"] for row in control["options"]}
            assert "" in offered and request["previousVectorAnimation"] in offered
            assert prompt["hideInstruction"] is True
            assert not offered.intersection(form.get("incompatibleConstructions",[]))
            submission={**card,"operation":"start","inputs":deepcopy(request),"selection":prompt["selection"]}
            import pytest
            with pytest.raises(Exception,match="actual saved editable vector construction|another producer"):
                session.request({**submission,"inputs":{**request,"previousVectorAnimation":form["unavailableConstruction"]}})
            queued=session.request(submission)
            task_id=queued["task"]["id"]
            actual=library.task({**case["hostOptions"],"journal":form["host"]["journal"],
                "operation":"specification","task":task_id})
            assert actual["entry"]["operation"]==spec["entry"]["operation"]
            assert actual["request"]["previousVectorAnimation"]==request["previousVectorAnimation"]
            assert actual["request"]["drawingSource"]==request["drawingSource"]
            session.request({**port,"operation":"run","task":task_id})
            observed=library.task({**case["hostOptions"],"journal":form["host"]["journal"],
                "operation":"state","task":task_id})
            assert observed["checkpoint"]["continuation"]["state"]["previous"]["id"]==request["previousVectorAnimation"]

    def one_run(journal_root,*,interrupt):
        host={**case["hostOptions"],"journal":str(journal_root)}
        library.task({**host,"operation":"submit","spec":deepcopy(spec)})
        previous=[]
        with (nullcontext() if interrupt else library.open(case["executable"],**case["openOptions"])) as uninterrupted:
            if not interrupt:connect(uninterrupted)
            for stage in range(n+2):
                run={**host,"method":"nativeTask","operation":"run","task":task}
                if interrupt:
                    with library.open(case["executable"],**case["openOptions"]) as live:
                        connect(live)
                        live.request(run)
                else:
                    uninterrupted.request(run)
                observed=library.task({**host,"operation":"state","task":task})
                check=observed["checkpoint"]
                if stage==n+1:
                    assert observed["task"]["status"]=="completed" and check["continuation"] is None
                    assert check["phase"]=="encoded-durable-native-vector-animation"
                    break
                assert observed["task"]["status"]=="queued" and check["native_state"]["completedFrames"]==stage
                assert not check["native_state"]["outputs"]
                stable=check["continuation"]["state"]
                rows=stable["journal"]
                assert [r["index"] for r in rows]==list(range(stage))
                assert rows[:len(previous)]==previous
                assert stable["pin"]["object"]==request["drawingObject"]
                if not request.get("previousVectorAnimation"):
                    assert stable["previous"] is None
                assert len(stable["law"])==64
                previous=deepcopy(rows)
                if interrupt and stage==paused:
                    library.task({**host,"operation":"pause","task":task,"reason":{"fixture":"interrupt-retained-vector-phase"}})
                    paused_state=library.task({**host,"operation":"state","task":task})
                    assert paused_state["task"]["status"]=="paused" and paused_state["checkpoint"]==check
                    library.task({**host,"operation":"resume","task":task})
            else:
                raise AssertionError("Task never published a terminal vector playback record")
        product=check["native_state"]
        artifact,=[row for row in product["artifacts"] if row["filename"].endswith(".apng")]
        address={**host,"task":task,"stage":observed["task"]["stage"]}
        resolved=library.task({**address,"operation":"resolveArtifact","name":artifact["taskArtifactName"],
                               "sha256":artifact["sha256"]})
        assert resolved["stage"]==address["stage"]
        address["artifact"]=resolved["artifact"]
        info=library.task({**address,"operation":"artifactInfo"})
        assert 0<info["bytes"]<=case["observer"]["maximumBytes"]
        raw=bytearray()
        for start in range(0,info["bytes"],65536):
            piece=library.task({**address,"operation":"readArtifact","start":start,"end":min(info["bytes"],start+65536)})
            assert piece["actual"] is True
            raw.extend(piece["bytes"])
        assert sha256(raw).hexdigest()==artifact["sha256"]
        meter=Budget(**case["observer"]["budget"])
        clock=png_schedule(bytes(raw),meter)
        with decode_images(bytes(raw),meter,maximum_frames=case["observer"]["maximumFrames"],
                maximum_pixels=case["observer"]["maximumPixels"]) as physical:
            hashes=[frame["rgbaSha256"] for frame in physical]
        assert len(hashes)==n and len(set(hashes))>1
        assert hashes==[row["rawDigest"] for row in previous]
        assert sum((Fraction(*r["duration"]) for r in clock["frames"]),Fraction())==Fraction(**case["expectedDuration"])
        if request.get("previousVectorAnimation"):
            # A correction cohort carries a separately decoded observation of
            # the previously saved conventional export and a frozen expected
            # changed/unchanged frame partition.
            independent=case["revisionObserver"]
            assert independent["previousConstruction"]==request["previousVectorAnimation"]
            assert independent["independentEvaluationAuthorized"] is True
            old=independent["previousOrderedRgbaDigests"]
            changed=set(independent["changedFrames"])
            assert len(old)==n and changed and changed<set(range(n))
            assert {i for i,(before,after) in enumerate(zip(old,hashes)) if before!=after}==changed
            for i,row in enumerate(previous):
                protection=row["selectiveCorrection"]
                assert protection["unaffectedPixelsRechecked"]>=independent["minimumProtectedPixels"][i]
                if protection["unaffectedFrameUnchanged"]:
                    assert hashes[i]==old[i]
            construction,=[o["payload"] for o in product["objects"] if o["id"]==product["construction"]]
            assert construction["revisedConstruction"]==request["previousVectorAnimation"]
            for layer in independent["protectedLayerLaws"]:
                assert layer in construction["vectorTimeline"]
        return (info["sha256"],hashes,previous)

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-vector-recovery-") as path:
        root=Path(path)
        assert one_run(root/"continuous",interrupt=False)==one_run(root/"reopened",interrupt=True)



def test_native_vector_paint_cohort_preserves_independent_witnesses_and_readback_contracts():
    from asterion.owned import animation_vector_paint_observation as paint
    from asterion.knowledge_providers import V
    from copy import deepcopy
    rows=[];actual={}
    for i,region in enumerate(("ink-a","ink-b")):
        root=f"root-{i}"
        probes=[{"id":f"{region}-{phase}","frame":phase+1,"pixelIndex":phase*4+i,
            "originalPixel":[i,phase],"region":region,"maximumVisibleRgbaError":1} for phase in range(2)]
        row={"id":root,"original":{"namespace":"independent-art","revision":"source-revision",
            "evidenceRoot":root,"mediaSha256":str(i+1)*64,"resource":"original-resource"},
            "frameCount":4,"frameDelay":{"numerator":1,"denominator":4},"reappearingPaint":probes}
        claim={"schema":"asterion.native-vector-paint-calibration/1","drawingDigest":"a"*64,
            "pigmentDrivers":[{"source":{"namespace":"owned-motion","revision":"motion-revision"},
                "driver":"pigment","nativeLawDigest":"b"*64}],
            "earlier":probes[0]["id"],"later":probes[1]["id"],"materialRegion":region,
            "restPixel":[i,0],"minimumColorChange":32}
        rows.append(row);actual[root]={"native":{"directVectorPaintCalibration":claim}}
    enrolled=paint.enroll_vector_paint(rows,actual,(4,4,4))
    assert len(enrolled)==2
    duplicate=deepcopy(rows[0]);duplicate["id"]="renamed"
    import pytest
    with pytest.raises(Exception,match="Renaming"):
        paint.enroll_vector_paint(rows+[duplicate],actual,(4,4,4))
    alias=deepcopy(rows[0]);alias["id"]="alias";alias["original"]["evidenceRoot"]="alias"
    claim=deepcopy(actual["root-0"]["native"]["directVectorPaintCalibration"])
    claim.update(materialRegion="alternate",restPixel=[3,3])
    for probe in alias["reappearingPaint"]:
        probe.update(region="alternate",pixelIndex=probe["pixelIndex"]+1)
    actual["alias"]={"native":{"directVectorPaintCalibration":claim}}
    with pytest.raises(Exception,match="Renaming"):
        paint.enroll_vector_paint(rows+[alias],actual,(4,4,4))
    # A separate physically decoded stream is not the same source observation.
    alias["original"]["track"]=2
    assert len(paint.enroll_vector_paint(rows+[alias],actual,(4,4,4)))==3
    checks=list(_walk(paint.reopened(V("receipt"),V("comparison"))))
    assert any(r.get("path")=="/actualOriginalPixel" for r in checks)
    assert any(r.get("path")=="/decodedOriginalTrack" for r in checks)
    assert any(r.get("value")=="asterion.native-conventional-playback-paint-cohort-observation/1" for r in checks)
    assert any(r.get("path")=="/reopenedRgba" for r in checks)
    assert any(r.get("path")=="/actualRgba" for r in checks)
    assert any(r.get("path")=="/maximumRgbaErrorObserved" for r in checks)
    assert any(r.get("path")=="/withoutTargetPigmentRgba" for r in checks)
    addresses=list(_walk(paint.addresses(V("witness"))))
    assert any(r.get("path")=="/witnesses" for r in addresses)
    assert any(r.get("path")=="/calibration/claim/materialRegion" for r in addresses)
    assert any(r.get("path")=="/calibration/claim/pigmentDrivers" for r in addresses)
