"""Future E09 ordinary private K01 constructor → signed K01 → E03 and E04."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeContext, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.creator import WorkItem
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.package import OwnedNeutralMaterializer
from asterion.owned.portable_creator import NativeConstructionProvider
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.wp04_k01_measured_candidate import issue_measured_reuse_leases, prepare_measured_character
from asterion.owned.wp04_k01_measured_reuse import (
    OUTPUT, PINS, compile_k01_measured_reuse, k01_measured_reuse_measurement_input, measured_reuse_frame_projection,
    observe_k01_measured_reuse, seal_k01_measured_reuse_task, validate_k01_measured_reuse,
)


def test_future_actual_measured_k01_E09_signed_stage_then_ordinary_consumers():
    case_path=os.environ.get("ASTERION_WP04_G11_MEASURED_K01_REUSE_CASE")
    if not case_path:
        raise OwnedFault("unacquired_acceptance_case","Enroll the actual measured source bank, independent withheld captures, construction E09, and ordinary signed E03/E04.")
    case=json.loads(Path(case_path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.g11-native-k01-measured-reuse-cohort/1"
            or not {"product_execution","independent_evaluation","private_fixture_construction"}<=grants
            or set(case["files"])!={"geometry","animation","original"}):
        raise OwnedFault("execution_not_authorized","Fresh measured native acquisition and independent consumption belong to the later explicitly authorized phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    creator=case["creator"]
    item=WorkItem(**case["workItem"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-k01-g11-") as directory:
        scratch=Path(directory)
        with library.open(creator["path"],**{**creator["opening"],"revision":creator["revision"]}) as session:
            backend=SessionBackend(session,expected_namespace=creator["namespace"],expected_revision=creator["revision"])
            context=NativeContext(backend,{creator["namespace"]:creator["revision"]},(),(),grants,budget)
            provider=NativeConstructionProvider("K01",creator["fileOperation"],None,scratch/"copied",
                maximum_chunk_bytes=case["maximumChunkBytes"],authority=case["creatorAuthority"],
                acquired_assets=case.get("acquiredAssets"),acquired_graphs=case.get("acquiredGraphs"),
                reconstruction_operation=creator["fitOperation"],source_records=case["fitSourceRecords"])
            publication={**case["privatePublication"],"namespace":item.authority,
                         "path":str(scratch/"not-published.asterion"),"stagingPath":str(scratch/"measured.asterion")}
            materializer=OwnedNeutralMaterializer(library,publication,None,budget=budget)
            originals=case["trialBinding"]["observation"]
            heldout_bytes=[row["sha256"] for row in (*originals["depthOriginals"],*originals["opticalOriginals"])]
            prepared=prepare_measured_character(provider,materializer,item,context,fit_roots=case["fitCaptureEvidenceRoots"],
                heldout_roots=case["heldOutConsumerEvidenceRoots"],heldout_raw_sha256=heldout_bytes,options=case["readOnlyK01Options"],
                maximum_signed_bytes=case["maximumSignedBytes"],budget=budget,phase_grants=grants)
        assert prepared.prepared["candidate"]["published"] is False
        assert not (scratch/"not-published.asterion").exists()
        # The actual E09 session is closed before creating the fresh ordinary
        # consumer host, with only the newly produced portable K01 mounted.
        binding=deepcopy(case["trialBinding"])
        binding["enrollment"]=prepared.enrollment
        binding["sources"]["character"].update({k:prepared.enrollment[k] for k in (*PINS,"readerMechanism","fitReaderMechanism")})
        binding["attachments"]=issue_measured_reuse_leases(library,prepared,
            {role:binding["sources"][role] for role in ("geometry","animation")},authority=case["privateSourceLeaseAuthority"],
            budget=budget,phase_grants=grants)
        files={"character":prepared.experiment_file}
        for role,record in case["files"].items():
            opening={**record["opening"]}
            assert not opening.get("dependencies")
            effects=frozenset()
            path=Path(record["path"])
            writable=None
            if role in ("geometry","animation"):
                if opening.get("edit") is not True:
                    raise OwnedFault("execution_not_authorized","Private consumer clip attachment requires the host to grant edit on its disposable fixture.")
                opening["dependencies"]=[{"path":str(prepared.experiment_file.path),"revision":prepared.experiment_file.revision}]
                effects=frozenset({"clipAttach"})
                writable=scratch
                path=scratch/(role+"-private.asterion")
                shutil.copyfile(record["path"],path)
            files[role]=ExperimentFile(path,record["namespace"],record["revision"],record["profile"],opening,
                                       writable_root=writable,allowed_effects=effects)
        compiled=compile_k01_measured_reuse(binding=binding,**case["independentEvaluatorPolicy"])
        evaluator=case["instrumentFile"]
        with library.open(evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as evaluator_session:
            backend=SessionBackend(evaluator_session,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
            offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                                 "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
            handle=NativeHandle(**evaluator["profileHandle"])
            independent=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
            instruments=bind_wp04_instruments(compiled,independent,handle,path=evaluator["path"],trust=evaluator["openOptions"],
                candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
            row,task=seal_k01_measured_reuse_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
            request=task["request"]
            scope=validate_k01_measured_reuse(request,row,task["truth"])
            adverse=deepcopy(request)
            adverse["wp04MeasuredK01Reuse"]["sources"]["character"]["revision"]=creator["revision"]
            with pytest.raises(OwnedFault):
                validate_k01_measured_reuse(adverse,row,task["truth"])
            capture=scratch/"capture"
            capture.mkdir()
            with NativeExperimentSession(library,files,primary="character",grant=ExperimentGrant(**case["experimentGrant"]),
                                         phase_grants=grants,budget=budget,capture_root=capture) as runner:
                with runner.run(request["experiments"]["candidate"]) as actual,observe_outputs(actual,
                        request["outputObservations"]["candidate"],budget,scratch_root=scratch,
                        frame_projection=measured_reuse_frame_projection(scope,budget)) as decoded:
                    result=observe_k01_measured_reuse(actual.native_state,decoded.records,scope,budget)
                    assert {"actualReopenedRig","actualRigMotionObserved"}<=result.keys()
                    assert result["actualIndependentRecipients"]==2
                    product=ObservedProduct(actual.profile,actual.native_state,actual.outputs,actual.receipts,{OUTPUT:result})
                    native_task,observed=k01_measured_reuse_measurement_input(task,row,product)
                    for assignment in row["instruments"].values():
                        answer=instruments[assignment["identity"]].measure(native_task,None,observed,budget)
                        assert answer["verdict"]=="true" and answer["receipt"]


def test_portable_provider_uses_actual_matched_K01_and_K06_fit_enrollments(tmp_path):
    authority={"executionAuthorized":True,"constructionGrant":True}
    for derivative in ("K01","K06"):
        chosen=NativeConstructionProvider(derivative,"construct/file/"+derivative+"/ordinary",None,tmp_path,
            maximum_chunk_bytes=1,authority=authority,reconstruction_operation="reconstruct/native/"+derivative+"/ordinary")
        assert chosen.reconstruction_operation.endswith("/"+derivative+"/ordinary")
    for wrong in ("reconstruct/native/K06/ordinary","reconstruct/native/K01/different","reconstruct/native/K01/ordinary/other"):
        with pytest.raises(OwnedFault,match="must share their actual same E09 derivative enrollment"):
            NativeConstructionProvider("K01","construct/file/K01/ordinary",None,tmp_path,maximum_chunk_bytes=1,
                                       authority=authority,reconstruction_operation=wrong)
