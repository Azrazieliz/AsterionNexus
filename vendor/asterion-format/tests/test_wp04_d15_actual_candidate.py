"""Future D15 normal portable candidate workflow with actual existing providers."""
import json
import os
from pathlib import Path
import tempfile
from copy import deepcopy
import shutil
from dataclasses import replace

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget,NativeContext,NativeHandle,Offer,OwnedFault
from asterion.owned.creator import WorkItem
from asterion.owned.checkpoint19_wp04_scenarios import observe_worked_scenario,validate_worked_request
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession
from asterion.owned.package import OwnedNeutralMaterializer
from asterion.owned.portable_creator import NativeConstructionProvider
from asterion.owned.wp04_d15_candidate import bind_d15_stereo_originals,d15_replay_source_record,prepare_d15_candidate,validate_d15_attachment
from asterion.owned.wp04_d15_complete_qualification import OUTPUT,SECTIONS
from asterion.owned.wp04_spatial_qualification import (
    compile_spatial_qualification,seal_spatial_task,spatial_measurement_input,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def _generated_study_recipe(complete, fit_system):
    """Author a study camera, not any of the independent original evidence.

    The signed E09/K06 must derive the angles and validate the physical arm
    dimensions from the enrolled raw captures before producing either loop.
    """
    count=20
    origin=[20.5,35.5]
    root=[0,214,78,255]
    hinge=[0,63,231,255]
    tip=[234,19,62,255]
    def link(gain, marker):
        return {"lengthMetres":.30,"restDirectionRadians":0.0,"driverGain":gain,"radiusPixels":1.,
                "rgba":[30,40,52,255],"markerRadiusPixels":2.35,"markerRgba":marker}
    view={"width":164,"height":72,"originPixels":origin,"pixelsPerMetre":200.,
        "backgroundRgba":[249,250,251,255],"rootMarkerRadiusPixels":2.35,"rootMarkerRgba":root,
        "links":[link(0.,hinge),link(1.,tip)]}
    def marker(color, rectangle):
        return {"rgba":color,"rectangle":rectangle,"minimumPixels":8,"maximumPixels":26}
    independently_expected={
        "pixelsToMetres":[[.005,0.],[0.,-.005]],"pixelOrigin":origin,
        "markers":{"root":marker(root,[15,30,26,41]),"hinge":marker(hinge,[75,30,86,41]),
                   "tip":marker(tip,[132,23,148,49])},
        "maximumLengthMetres":.009,"maximumAngleRadians":.013,
    }
    if "calibration" in complete and complete["calibration"]!=independently_expected:
        raise OwnedFault("incompatible_validation","D15 study's independent authored viewport calibration changed.")
    if complete.get("studyFrameCount",count)!=count:
        raise OwnedFault("incompatible_validation","D15 study's independent authored frame clock changed.")
    complete.update(calibration=independently_expected,studyFrameCount=count)
    if complete["reader"]["maximumPixels"]<view["width"]*view["height"] or complete["reader"]["maximumFrames"]<count:
        raise OwnedFault("resource_exhausted","D15 independent displayed APNG reader needs the enrolled physical viewport and frame count.")
    second=deepcopy(view)
    second.update(pixelsPerMetre=160.,backgroundRgba=[245,247,233,255])
    return [{"schema":"asterion.native-motion-planar-study-request/1","name":name,
             "fitSystem":fit_system,"driver":complete["driver"],"frameCount":count,"view":camera}
            for name,camera in ((complete["loop"],view),(complete["loop"]+"-alternate",second))]


def test_actual_d15_creator_fit_materializes_and_enrolls_exact_signed_private_motion():
    config=os.environ.get("ASTERION_WP04_D15_PORTABLE_CANDIDATE_CASE")
    if not config:
        raise OwnedFault("unacquired_acceptance_case","D15 needs the actual enrolled stereo, K06 constructor and E09 file")
    case=json.loads(Path(config).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d15-portable-candidate/3" or not
            {"product_execution","independent_evaluation","private_fixture_construction"}<=grants):
        raise OwnedFault("execution_not_authorized","D15 actual private signed candidate preparation is a later qualification operation")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    creator=case["creator"]
    trial=deepcopy(case["trial"])
    if not isinstance(trial.get("d15_complete"),dict):
        raise OwnedFault("unacquired_acceptance_case","D15 complete K06 needs independently frozen signed amplitude and hinge probes.")
    requested_studies=_generated_study_recipe(trial["d15_complete"],case["system"])
    work=deepcopy(case["workItem"])
    objective=work["objective"]["portable_objective"]
    if "nativeMotionDemonstrations" in objective and objective["nativeMotionDemonstrations"]!=requested_studies:
        raise OwnedFault("incompatible_validation","D15 generated study objective cannot replace the authored measured panel study.")
    objective["nativeMotionDemonstrations"]=requested_studies
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d15-") as directory:
        scratch=Path(directory)
        replay=case["replayFiles"]
        assert set(replay)=={"creator","acquisition-original","original","receiver"}
        originals=replay["acquisition-original"]
        withheld=replay["original"]
        source_file=Path(originals["path"]).resolve(strict=True)
        assert source_file!=Path(withheld["path"]).resolve(strict=True)
        attachment=validate_d15_attachment(case["trial"]["d15_attachment"])
        assert (attachment["namespace"],attachment["revision"])==(originals["namespace"],originals["revision"])
        acquisition=[{"path":str(source_file),"revision":originals["revision"]}]
        creator_copy=scratch/"creator-private.asterion"
        shutil.copyfile(creator["path"],creator_copy)
        opening={**creator["opening"],"revision":creator["revision"],"dependencies":acquisition}
        assert opening.get("edit") is True
        with library.open(creator_copy,**opening) as session:
            backend=SessionBackend(session,expected_namespace=creator["namespace"],expected_revision=creator["revision"])
            context=NativeContext(backend,{creator["namespace"]:creator["revision"]},(),(),grants,budget)
            original_witness=trial["truth"]["wp04MotionAcquisition"]
            fitted_sources=bind_d15_stereo_originals(backend,case["fitSourceRecords"],original_witness,
                    case["stereoChart"],case["system"],attachment,budget)
            item=WorkItem(**work)
            provider=NativeConstructionProvider("K06",creator["fileOperation"],None,scratch/"copied",
                maximum_chunk_bytes=case["maximumChunkBytes"],authority=case["creatorAuthority"],
                acquired_assets=case.get("acquiredAssets"),acquired_graphs=case.get("acquiredGraphs"),
                reconstruction_operation=creator["fitOperation"],source_records=fitted_sources)
            publication={**case["privatePublication"],"namespace":item.authority,
                         "path":str(scratch/"not-published.asterion"),"stagingPath":str(scratch/"candidate.asterion")}
            materializer=OwnedNeutralMaterializer(library,publication,None,budget=budget)
            prepared=prepare_d15_candidate(provider,materializer,item,context,system=case["system"],
                fit_roots=case["fitCaptureDigests"],selection_roots=case["selectionCaptureDigests"],heldout_roots=case["heldoutCaptureDigests"],
                motion_options=case["readOnlyMotionOptions"],maximum_signed_bytes=case["maximumSignedBytes"],
                budget=budget,phase_grants=grants)
        native_truth=trial["truth"]["wp04MotionAcquisition"]
        original_reads={row["sha256"]:row["step"] for row in native_truth["fitViews"]+native_truth["selectionViews"]}
        trial["stages"]["reconstruct-motion"]=[{"request":{
            "method":"nativeInvoke","operation":creator["fitOperation"],"namespace":creator["namespace"],"revision":creator["revision"],
            "inputs":{"evidence":[d15_replay_source_record(row,original_reads[row["sha256"]]) for row in fitted_sources],
                      "objective":item.objective["portable_objective"],"seed":item.seed,"revision":creator["revision"]}}}]
        compiled=compile_spatial_qualification("D15",prepared_motion=prepared,**trial)
        assert compiled["truth"]["wp04PreparedD15Motion"]["revision"]==prepared.experiment_file.revision
        assert prepared.prepared["candidate"]["published"] is False
        assert prepared.experiment_file.allowed_effects==frozenset()
        assert not (scratch/"not-published.asterion").exists()

        # The original fitting session closed above; the independent replay
        # starts from a separate disposable exact E09 copy and same source lease.
        assert (replay["creator"]["namespace"], replay["creator"]["revision"])==(creator["namespace"],creator["revision"])
        files={role:ExperimentFile(Path(row["path"]),row["namespace"],row["revision"],row["profile"],row["opening"])
               for role,row in replay.items() if role!="creator"}
        creator_replay=scratch/"creator-replay.asterion"
        shutil.copyfile(replay["creator"]["path"],creator_replay)
        files["creator"]=ExperimentFile(creator_replay,creator["namespace"],creator["revision"],"E09",{**replay["creator"]["opening"],
            "dependencies":acquisition},writable_root=scratch,allowed_effects=frozenset({"clipAttach"}))
        files["motion"]=prepared.experiment_file
        trial_grant=ExperimentGrant(**case["experimentGrant"])
        evaluator=case["instrumentFile"]
        with library.open(evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as evaluation:
            backend=SessionBackend(evaluation,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
            offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
            handle=NativeHandle(**evaluator["profileHandle"])
            context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                handles=(handle,),offers=offers,grants=grants,budget=budget)
            instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
                candidates={(f.namespace,f.revision) for f in files.values()},budget=budget,
                read_bytes=evaluator["independentReadBytes"])
            row,task=seal_spatial_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
            request=task["request"]
            experiment=request["experiments"]["candidate"]
            assert validate_worked_request(request,row,truth=task["truth"])["primary"]=="motion"
            assert row["workedObservations"]["D15"]["complete_k06"]=="playback"
            with NativeExperimentSession(library,files,primary="motion",grant=trial_grant,
                                        phase_grants=grants,budget=budget) as runner, runner.run(experiment) as actual, observe_outputs(
                                            actual,request["outputObservations"]["candidate"],budget,scratch_root=scratch) as conventional:
                assert "creator" not in runner.sessions
                result=observe_worked_scenario("D15",actual.native_state,conventional.records,budget,truth=task["truth"],sources=actual.sources)
                assert result["actualPreparedMotion"]["actualCandidateManifest"]==prepared.enrollment["manifestChunk"]
                assert result["actualPreparedMotion"]["actualCreatorSessionRetired"] is True
                complete=result["actualCompleteMotion"]
                assert complete["actualSections"]==list(SECTIONS)
                assert complete["actualGeneratedLoopSha256"]==conventional.records[OUTPUT]["sha256"]
                assert complete["actualVariationRejections"]=={"variation-outside":"E_PREDICATE","variation-hinge-bound":"E_PREDICATE"}
                product=ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{"wp04-worked-observation":result})
                measure_task,observation=spatial_measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    answer=instruments[assignment["identity"]].measure(measure_task,None,observation,budget)
                    assert answer["verdict"]=="true" and answer["receipt"]
                forged={**conventional.records[OUTPUT],"sha256":prepared.enrollment["fitRoots"][0]}
                with pytest.raises(OwnedFault,match="copied original or unrelated native resource"):
                    observe_worked_scenario("D15",actual.native_state,{OUTPUT:forged},budget,truth=task["truth"],sources=actual.sources)

            # Even opening an apparently valid source clip with Creator
            # reachable as an ambient host dependency is not clean reuse.
            contaminated={**files,"motion":replace(files["motion"],options={**files["motion"].options,
                "dependencies":[{"path":str(files["creator"].path),"revision":files["creator"].revision}]})}
            with pytest.raises(OwnedFault,match="cannot mount dependencies"):
                NativeExperimentSession(library,contaminated,primary="motion",grant=trial_grant,
                                        phase_grants=grants,budget=budget)

            wrong={**files,"creator":replace(files["creator"],options={**files["creator"].options,
                "dependencies":[{"path":withheld["path"],"revision":withheld["revision"]}]})}
            with pytest.raises(OwnedFault,match="never the untouched acceptance originals"):
                NativeExperimentSession(library,wrong,primary="motion",grant=trial_grant,
                                        phase_grants=grants,budget=budget)
