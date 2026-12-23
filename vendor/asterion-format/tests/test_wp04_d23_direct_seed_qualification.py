"""Authored future native D23 seed: no E09 package before the independent witness."""
from copy import deepcopy
from fractions import Fraction
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.knowledge_providers import FileEvidenceResolver
from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.checkpoint19_wp04_scenarios import observe_worked_scenario, validate_worked_request
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.creator import WorkItem
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.package import OwnedNeutralMaterializer
from asterion.owned.wp04_d23_direct_seed import prepare_d23_direct_motion_seed
from asterion.owned.wp04_d23_qualification import (
    OUTPUT, compile_d23_seed_qualification,d23_measurement_input,seal_d23_seed_task,
)
from asterion.owned.wp04_d23_seed_observation import D23_SCOPE, admit_precreator_host
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def _recipe():
    source={"namespace":"authored-motion","revision":"1"*64,"signedManifestChunk":"2"*64,"closureDigest":"3"*64,
            "profileObject":"authored-motion:profile","prototype":"authored-motion:prototype","loop":"authored-motion:loop",
            "resource":"authored-motion:captured-raw","captureSha256":"4"*64,"driver":"hinge",
            "operations":{name:"authored-motion:"+name for name in ("motion.evaluate","motion.trace","motion.sample-fields")}}
    original={"namespace":"held-out","revision":"5"*64,"signedManifestChunk":"6"*64,"closureDigest":"7"*64,
              "record":"held-out:calibration","resource":"held-out:measured","sha256":"8"*64}
    # Construction-only shape witness. The real case below reads original
    # bytes; these raw-source pins do not authorize any physical operation.
    calibrate={"pixelsToMetres":[[.002,0],[0,.002]],"pixelOrigin":[2.,2.],
        "markers":{name:{"rgba":[i*100,12,24,255],"rectangle":[0,0,500,500],"minimumPixels":1,"maximumPixels":16}
            for i,name in enumerate(("root","hinge","tip"))},"maximumLengthMetres":.004,"maximumAngleRadians":.008}
    independent=dict(original=original,capturedCalibration=deepcopy(calibrate),heldoutCalibration=deepcopy(calibrate),
        prototype={role:"/records/0/payload/vertices/"+str(i) for i,role in enumerate(("root","hinge","tip"))},
        seedLoopResourcePointer="/records/0/payload/resource",heldoutResourcePointer="/records/0/payload/resource",
        nativePositionMetres=.00001,nativeVelocityMetresPerSecond=.00001,nativeAngleRadians=.00001,
        nativeRateRadiansPerSecond=.00001,adverseError="E_ASSERT")
    provenance={"schema":"asterion.wp04.d23-direct-authoring/1","candidateSha256":"9"*64,"candidateDigest":"a"*64,
        "constructionEvidence":["c"*64],"capturedSourceRoot":"c"*64,"withheldOriginal":original["sha256"],
        "source":deepcopy(source),"candidatePublished":False}
    readers={name:{"mediaTypes":["image/apng"],"maximumBytes":1<<22,"maximumFrames":32,"maximumPixels":32*500*500}
             for name in ("seed-measured-loop","held-out-measured-loop")}
    return dict(source=source,independent=independent,original_provenance=provenance,readers=readers,
        equation_tolerances={key:.00002 for key in numerical_references("D23")},owner_policy={},max_input_bytes=1<<20)


def test_d23_normal_precreator_enrollment_uses_actual_owned_operator_and_native_phase_guard():
    args=_recipe()
    compiled=compile_d23_seed_qualification(**args)
    assert validate_worked_request(compiled["request"],{"profile":"K06","fixtures":["D23"]})["fixture"]=="D23"
    recipe=compiled["request"]["experiments"]["candidate"]
    assert recipe["executionScope"]==D23_SCOPE and recipe["immutableReceivers"]==["held-out-original","motion"]
    stages={step["id"]:step for step in recipe["steps"]}
    assert stages["sample"]["request"]["operation"]==stages["adverse"]["request"]["operation"]=="motion.sample-fields"
    assert stages["adverse"]["expectedError"]=="E_ASSERT"
    actual=stages["sample"]["request"]["inputs"]["times"]
    assert len(actual)==17 and Fraction(actual[1]["numerator"],actual[1]["denominator"])==Fraction(1,8)
    assert stages["adverse"]["request"]["inputs"]["times"][7:9]==[actual[7],actual[7]]
    args["original_provenance"]["constructionEvidence"].append(args["independent"]["original"]["sha256"])
    with pytest.raises(OwnedFault,match="genuinely withheld"):
        compile_d23_seed_qualification(**args)


def test_d23_closed_scope_does_not_allow_creator_as_a_hidden_opening_dependency():
    files={"motion":ExperimentFile(Path("/unused"),"authored-motion","1"*64,"K06",{}),
           "held-out-original":ExperimentFile(Path("/unused"),"held-out","2"*64,None,{})}
    budget=Budget(1<<20,100_000,0)
    with pytest.raises(OwnedFault,match="cannot invoke Creator"):
        admit_precreator_host(files,{"motion":{"dependencies":[{"namespace":"E09"}]},"held-out-original":{}},
                              {},set(files),budget,maximum_seed_bytes=1<<20)
    with pytest.raises(OwnedFault,match="only admitted packages"):
        admit_precreator_host(files|{"creator":ExperimentFile(Path("/unused"),"creator","3"*64,"E09",{})},{},
                              {},set(files),budget,maximum_seed_bytes=1<<20)


def test_actual_d23_seed_directly_signed_before_creator_then_qualified_against_raw_withheld_phases():
    locator=os.environ.get("ASTERION_WP04_D23_PRECREATOR_CASE")
    if not locator:
        raise OwnedFault("unacquired_acceptance_case",
            "Freeze the owner-authored ordinary Motion proposal, authorized captured loop, independent original, signed measurements and no Creator grant.")
    case=json.loads(Path(locator).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d23-native-precreator-case/1"
            or not {"product_execution","independent_evaluation","private_fixture_construction"}<=grants):
        raise OwnedFault("execution_not_authorized","The exact pre-Creator authoring and native trial are for the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    work=deepcopy(case["workItem"])
    for field in ("evidence_roots","obligations"):
        work[field]=tuple(work[field])
    item=WorkItem(**work)
    grants_by_source=deepcopy(case["constructionEvidence"]["approvedGrants"])
    def authorize(grant,record,scope):
        digest=record.get("sha256")
        if scope!="knowledge-construction" or grants_by_source.get(digest)!=grant:
            raise OwnedFault("permission_denied","Source has no independent actual ordinary construction grant")
    evidence=FileEvidenceResolver(case["constructionEvidence"]["manifests"],authorize,
                                  maximum_bytes=case["constructionEvidence"]["maximumRawBytes"])
    signed=case["instrumentFile"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d23-") as directory, library.open(
            signed["path"],**{**signed["openOptions"],"revision":signed["revision"]}) as inspection:
        root=Path(directory)
        publication={**case["privateNativeWriter"],"path":str(root/"unused-unpublished.asterion"),
                     "stagingPath":str(root/"motion-stage.asterion")}
        materializer=OwnedNeutralMaterializer(library,publication,None)
        selected=prepare_d23_direct_motion_seed(item,evidence,materializer,resolver=case["standaloneOwnerResolver"],
            driver=case["driver"],observed_root=case["observedRoot"],withheld_root=case["independent"]["original"]["sha256"],
            maximum_signed_bytes=case["maximumSignedSeedBytes"],open_options=case["seedOpenOptions"],budget=budget,phase_grants=grants)
        compiled=compile_d23_seed_qualification(source=selected.source,original_provenance=selected.authored,
            independent=case["independent"],readers=case["readers"],equation_tolerances=case["equationTolerances"],
            owner_policy=case["evaluatorExportPolicy"],max_input_bytes=case["maximumEvaluatorInputBytes"])
        original=case["heldOutNativePackage"]
        files={"motion":selected.file,"held-out-original":ExperimentFile(Path(original["path"]),original["namespace"],
                    original["revision"],original.get("profile"),original["options"])}
        backend=SessionBackend(inspection,expected_namespace=signed["namespace"],expected_revision=signed["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in signed["offers"])
        handle=NativeHandle(**signed["profileHandle"])
        context=backend.context(pins={signed["namespace"]:signed["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=signed["path"],trust=signed["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=signed["independentReadBytes"])
        row,task=seal_d23_seed_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        assert validate_worked_request(request,row)["fixture"]=="D23"
        assert not Path(publication["path"]).exists()
        with NativeExperimentSession(library,files,primary="motion",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants) as runner:
            with runner.run(request["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,request["outputObservations"]["candidate"],budget,scratch_root=root) as decoded:
                independent=observe_worked_scenario("D23",executed.native_state,decoded.records,budget,truth=task["truth"])
                assert independent["actualIndependentClosedHostFiles"]==["held-out-original","motion"]
                assert independent["actualNativeSampleCount"]==17
                actual=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:independent})
                scoped,observed=d23_measurement_input(task,row,actual)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]
