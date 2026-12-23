"""Future independent ordinary short E04 rest-material playback qualification."""
import json
import os
from hashlib import sha256
from pathlib import Path
import shutil
import tempfile

from asterion.native_host import NativeLibrary
from asterion.owned.conformance import decode_images, rational, reserved
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_instrument_enrollment import _binding_evaluator
from asterion.owned.wp04_short_layer_qualification import MOTION_OPERATIONS


def test_short_e04_owned_rest_material_appears_only_at_real_reveals_and_reopens_as_apng():
    path=os.environ.get("ASTERION_WP04_SHORT_REST_LAYER_CASE")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Enroll the actual short E04 stable-rest model, exact original K06/showing plate, and separately observed reveal.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"]=="asterion.wp04.short-original-rest-material/1"
    files={}
    receiver=case["receiver"]
    budget=Budget(**case["observationBudget"])
    library=NativeLibrary(case["nativeLibrary"])
    reader=case["reader"]
    operation=case["operation"]
    assert operation.startswith("produce/") and not operation.startswith(("produce/planar-animation-task/","produce/vector-"))
    originals=case["sourceFiles"]
    assert set(originals)=={"plate","motion","conformance"}
    assert len({row["namespace"] for row in originals.values()})==len(originals)
    assert receiver["namespace"] not in {row["namespace"] for row in originals.values()}
    def open_raster(label):
        row=case[label]
        path=Path(row["path"])
        extent=path.stat().st_size
        assert 0<extent<=reader["maximumBytes"]
        with reserved(budget,extent+1),path.open("rb") as stream:
            raw=stream.read(extent+1)
            assert len(raw)==extent and sha256(raw).hexdigest()==row["sha256"]
            return decode_images(raw,budget,maximum_frames=1,maximum_pixels=reader["maximumPixels"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="short-rest-material-") as workdir:
        scratch=Path(workdir)
        working=scratch/"actual-e04.asterion"
        shutil.copyfile(receiver["path"],working)
        options={**receiver["opening"],"dependencies":[
            {"path":row["path"],"revision":row["revision"]} for row in originals.values()]}
        files["animation"]=ExperimentFile(working,receiver["namespace"],receiver["revision"],"E04",options,
            writable_root=scratch,allowed_effects=frozenset({"clipAttach"}))
        steps=[]
        handles={}
        for name,row in originals.items():
            assert not any(row["opening"].get(key) for key in ("signingKeyFile","edit","construct","publication","dependencies"))
            files[name]=ExperimentFile(Path(row["path"]),row["namespace"],row["revision"],row["profile"],row["opening"])
            if name=="conformance":
                continue
            attach=row["attachment"]
            assert attach["method"]=="clipAttach" and (attach["namespace"],attach["revision"])==(row["namespace"],row["revision"])
            step="attach-"+name
            steps.append({"id":step,"file":"animation","request":attach})
            handles[name]={key:{"observedStep":step,"pointer":"/"+key}
                for key in ("namespace","revision","lease","lease_epoch","generation")}
        assert all(_binding_evaluator(originals["motion"]["attachment"],op,originals["conformance"]) for op in MOTION_OPERATIONS)
        sample,verify=MOTION_OPERATIONS
        motion={**handles["motion"],"object":originals["motion"]["object"],"operation":sample}
        motion["verification"]={**handles["motion"],"operation":verify}
        references=[{**handles["plate"],"object":originals["plate"]["object"]}]
        inputs={**case["ordinaryInputs"],"revision":receiver["revision"],"motionSources":[motion],
            "nativeInputs":{"source":references},"playback":"once","outputFormat":"apng"}
        steps.append({"id":"produce","request":{"method":"nativeInvoke","namespace":receiver["namespace"],
            "revision":receiver["revision"],"operation":operation,"inputs":inputs},"artifacts":[{
                "id":"actual-ordinary-apng","pointer":"/result/artifacts/0","kind":"inline-codec",
                "mediaTypes":["image/apng"],"maximumBytes":reader["maximumBytes"]}]})
        trial={"schema":"asterion.native-experiment/1","immutableReceivers":list(files),"steps":steps}
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
            budget=budget,phase_grants=frozenset(case["phaseGrants"]),capture_root=scratch) as runner,runner.run(trial) as actual,observe_outputs(
            actual,{"actual-ordinary-apng":{**reader,"mediaTypes":["image/apng"]}},budget,scratch_root=scratch) as reopened:
            row=actual.native_state["steps"]["produce"]
            assert row["observation"]["actualNativeDispatch"]
            output=row["result"]["result"]
            retained,=(obj["payload"] for obj in output["objects"] if obj["id"]==output["construction"]
                and obj["type"]=="owned:E04-construction")
            source=retained["animationSourceState"]["learnedLayerCompletionSource"]
            authority=source["contract"]
            assert source["canonicalObservation"] is False and len(source["bankDigest"])==64
            assert authority["sourceSha256"]==retained["nativeRaster"]["sourceSha256"]==case["sourceRaster"]["sha256"]
            assert authority["independentCalibration"]["mediaSha256"]==case["independentCalibrationSha256"]
            assert len(authority["pins"])==3 and all(len(pin["modelRevision"])==64 for pin in authority["pins"])
            demand=source["requiredNativeLayers"]
            assert source["demandObservation"]["checkedFrames"]==authority["frames"]+1
            assert 0<len(demand)<case["actualOriginalLayerCount"]
            assert len(demand)==len(source["regionDigests"]) and {
                (item["region"],item["layer"]) for item in demand}=={
                (item["region"],item["layer"]) for item in source["regionDigests"]}
            assert len({case["sourceRaster"]["sha256"],case["independentCalibrationSha256"],case["heldOutRaster"]["sha256"]})==3
            production=retained["nativeRaster"]["frameProvenance"]
            decoded=reopened.records["actual-ordinary-apng"]["decoded"]
            frames=decoded["frames"]
            assert decoded["envelope"]["plays"]==1 and len(frames)==len(production)==authority["frames"]
            assert all(rational(frame["duration"])==rational(authority["delay"]) for frame in frames)
            with open_raster("sourceRaster") as full_original,open_raster("heldOutRaster") as actual_reveal:
                original,=full_original
                witness,=actual_reveal
                assert (witness["width"],witness["height"])==(original["width"],original["height"])
                baseline=original["rgba"]
                assert all((frame["width"],frame["height"])==(original["width"],original["height"]) for frame in frames)
                mask=inputs["nativeProtection"]
                assert mask["shape"]==[original["height"],original["width"]] and len(mask["values"])*4==len(baseline)
                assert any(mask["values"]) and all(type(value) is bool for value in mask["values"])
                for frame in frames:
                    budget.charge(work=len(baseline))
                    for px,protected in enumerate(mask["values"]):
                        if protected:
                            assert frame["rgba"][4*px:4*px+4]==baseline[4*px:4*px+4]
                probe=case["heldOutProbe"]
                index=probe["frame"];pixel=probe["pixelIndex"]
                assert 0<index<len(frames) and 0<=pixel<len(baseline)//4 and not mask["values"][pixel]
                match,=(item for item in production[index]["revealedMaterialWitnesses"] if item["pixelIndex"]==pixel)
                assert match["region"]==probe["region"] and match["originalOccluder"]==probe["occluder"]
                assert match["completionWasGenerated"] and match["separatelyConditionedLayerCandidate"]
                assert {"region":match["region"],"layer":match["currentLayer"]} in demand
                assert not match["sourceChartMaterialHypothesis"] and production[index]["completionIsCanonicalObservation"] is False
                sample=frames[index]["rgba"][4*pixel:4*pixel+4]
                original_pixel=baseline[4*pixel:4*pixel+4]
                target=witness["rgba"][4*pixel:4*pixel+4]
                assert max(abs(a-b) for a,b in zip(target,original_pixel,strict=True))>probe["maximumRgbaByteError"]
                assert max(abs(a-b) for a,b in zip(target,sample,strict=True))<=probe["maximumRgbaByteError"]
