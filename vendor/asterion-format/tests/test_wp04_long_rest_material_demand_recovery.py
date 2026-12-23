"""Future independent playback case for lazy native material across recovery."""
from contextlib import nullcontext
from copy import deepcopy
from fractions import Fraction
from hashlib import sha256
import json
import os
from pathlib import Path
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import decode_images, png_schedule, reserved
from asterion.owned.contracts import Budget, OwnedFault


def test_late_material_reveal_survives_a_closed_host_with_exact_original_protection():
    path=os.environ.get("ASTERION_WP04_DURABLE_REST_MATERIAL_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll a signed stable-v2 E04 window task plus real late original disocclusion and independent evaluation authorization.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.durable-rest-material-demand/1"
    assert case["executionAuthorized"] is True and case["independentEvaluationAuthorized"] is True
    task_specification=case["taskSpecification"]
    request=task_specification["request"]
    assert request["outputFormat"]=="apng" and request["playback"]=="once"
    assert task_specification["entry"]["operation"].startswith("produce/planar-animation-task/")
    assert task_specification["continuation_protocol"]=="asterion.continuation/1"
    assert request["nativeInputs"]["source"] and request["motionSources"]
    assert 2<=request["frameCount"]<=case["observer"]["maximumFrames"]
    observer=case["observer"]
    library=NativeLibrary(case["nativeLibrary"])
    task=task_specification["id"]

    def original_pixels(row,budget):
        path=Path(row["path"])
        extent=path.stat().st_size
        assert 0<extent<=observer["maximumBytes"]
        with reserved(budget,extent+1),path.open("rb") as stream:
            raw=stream.read(extent+1)
            assert len(raw)==extent and sha256(raw).hexdigest()==row["sha256"]
            return decode_images(raw,budget,maximum_frames=1,maximum_pixels=observer["maximumPixels"])

    def connect(session):
        for clip in case["clipRequests"]:
            assert clip["method"]=="clipAttach"
            assert session.request(deepcopy(clip))["receiverUnchanged"] is True

    def execute(journal_root, *, interrupt):
        host={**case["hostOptions"],"journal":str(journal_root)}
        library.task({**host,"operation":"submit","spec":deepcopy(task_specification)})
        previous=[]
        paused=False
        with (nullcontext() if interrupt else library.open(case["executable"],**case["openOptions"])) as uninterrupted:
            if not interrupt:connect(uninterrupted)
            for _ in range(observer["maximumActivations"]):
                action={**host,"method":"nativeTask","operation":"run","task":task}
                if interrupt:
                    with library.open(case["executable"],**case["openOptions"]) as session:
                        connect(session)
                        session.request(action)
                else:
                    uninterrupted.request(action)
                current=library.task({**host,"operation":"state","task":task})
                checkpoint=current["checkpoint"]
                if current["task"]["status"]=="completed":
                    assert checkpoint["continuation"] is None and checkpoint["phase"]=="assembled-planar-APNG"
                    break
                assert current["task"]["status"]=="queued" and not checkpoint["native_state"]["outputs"]
                frontier=checkpoint["continuation"]["planar"]
                actual=frontier["nativeWindows"]
                assert actual[:len(previous)]==previous
                previous=deepcopy(actual)
                if interrupt and not paused and len(actual)==1:
                    assert actual[0]["learnedRestMaterialRoster"]==[] and frontier["learnedRestBank"] is None
                    library.task({**host,"operation":"pause","task":task,"reason":{"fixture":"before-first-real-layer-reveal"}})
                    stopped=library.task({**host,"operation":"state","task":task})
                    assert stopped["task"]["status"]=="paused" and stopped["checkpoint"]==checkpoint
                    library.task({**host,"operation":"resume","task":task})
                    paused=True
            else:
                raise AssertionError("Signed native long E04 task did not finish in its frozen activation limit")
        assert not interrupt or paused
        product=checkpoint["native_state"]
        construction,=(obj["payload"] for obj in product["objects"] if obj["id"]==product["construction"]
            and obj["type"]=="owned:E04-construction")
        windows=construction["nativeWindows"]
        assert windows==previous and len(windows)>1
        known=[]
        for window in windows:
            demand=window["learnedRestMaterialDemand"]
            roster=window["learnedRestMaterialRoster"]
            assert roster[:len(known)]==known and roster[len(known):]==demand["introduced"]
            assert all(item in roster for item in demand["required"])
            assert 0<demand["checkedFrames"]<=case["maximumWindowFrames"]+1
            if known:
                assert window["committedLearnedLayerOverlap"]["anchorProbeExactlyCompared"]
                assert all(check["maximum"]==0 for check in window["committedLearnedLayerOverlap"]["checks"])
            known=roster
        assert 0<len(known)<case["actualOriginalLayerCount"] and windows[0]["learnedRestMaterialRoster"]==[]
        probe=case["lateWitness"]
        assert probe["layer"] in known
        assert any(row["firstFrame"]>0 and probe["layer"] in row["learnedRestMaterialDemand"]["introduced"] for row in windows)
        artifact,=[row for row in product["artifacts"] if row["filename"].endswith(".apng")]
        address={**host,"task":task,"stage":current["task"]["stage"]}
        resolved=library.task({**address,"operation":"resolveArtifact","name":artifact["taskArtifactName"],
                               "sha256":artifact["sha256"]})
        address["artifact"]=resolved["artifact"]
        info=library.task({**address,"operation":"artifactInfo"})
        assert 0<info["bytes"]<=observer["maximumBytes"]
        budget=Budget(**observer["budget"])
        with reserved(budget,2*info["bytes"]+65536):
            raw=bytearray()
            for start in range(0,info["bytes"],65536):
                end=min(info["bytes"],start+65536)
                part=library.task({**address,"operation":"readArtifact","start":start,"end":end})
                assert part["actual"] is True and len(part["bytes"])==end-start
                raw.extend(part["bytes"])
            assert sha256(raw).hexdigest()==artifact["sha256"]
            clock=png_schedule(bytes(raw),budget)
            assert clock["plays"]==1 and sum((Fraction(*k["duration"]) for k in clock["frames"]),Fraction())==Fraction(**case["expectedDuration"])
            source=case["originalPlate"]
            held_out=probe["independentOriginal"]
            material=construction["animationSourceState"]["learnedLayerCompletionSource"]
            assert source["sha256"]==construction["animationSourceState"]["sourceSha256"]
            assert len({source["sha256"],held_out["sha256"],material["policy"]["independentCalibration"]["mediaSha256"]})==3
            with decode_images(bytes(raw),budget,maximum_frames=observer["maximumFrames"],
                    maximum_pixels=observer["maximumPixels"]) as frames,original_pixels(source,budget) as plate,original_pixels(
                    held_out,budget) as witness:
                original,=plate
                observed_original,=witness
                assert len(frames)==request["frameCount"] and 0<probe["frame"]<len(frames)
                assert (original["width"],original["height"])==(observed_original["width"],observed_original["height"])
                assert all((frame["width"],frame["height"])==(original["width"],original["height"]) for frame in frames)
                pixel=probe["pixelIndex"]
                assert 0<=pixel<original["width"]*original["height"]
                start=pixel*4;stop=start+4
                target=observed_original["rgba"][start:stop]
                observed=frames[probe["frame"]]["rgba"][start:stop]
                limit=probe["maximumRgbaByteError"]
                assert max(abs(a-z) for a,z in zip(target,original["rgba"][start:stop],strict=True))>limit
                assert max(abs(a-z) for a,z in zip(target,observed,strict=True))<=limit
                protected=case["independentProtectedPixels"]
                assert protected and pixel not in protected and len(set(protected))==len(protected)
                for frame in frames:
                    budget.charge(work=4*len(protected))
                    for px in protected:
                        assert 0<=px<original["width"]*original["height"]
                        k=px*4
                        assert frame["rgba"][k:k+4]==original["rgba"][k:k+4]
                return (artifact["sha256"],[frame["rgbaSha256"] for frame in frames],windows)

    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="native-rest-demand-recovery-") as workdir:
        base=Path(workdir)
        assert execute(base/"without-interruption",interrupt=False)==execute(base/"paused-and-reopened",interrupt=True)
