"""Authored future native D01 enrollment and held-out candidate trial."""
from copy import deepcopy
import json
import math
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_wp04_scenarios import validate_worked_request, observe_worked_scenario
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession, exact_pointer
from asterion.owned.wp04_d01_qualification import (
    ARTIFACT,EQUATIONS,METRICS,OUTPUT,compile_d01_qualification,d01_measurement_input,seal_d01_task,
)


def _ordinary_projective_fixture():
    # The canonical posed triangle lies in the world x=.07 plane. Looking
    # along -X rather than Z is essential; Z would collapse the face to a line.
    constant=lambda x:{"constant":x}
    def vector(values):
        return [constant(x) for x in values]
    camera={"projection":"orthographic","origin":vector((1.,0.,0.)),"rotation":vector((0.,-math.pi/2,0.)),
        "focalPixels":constant(1000.),"pixelsPerUnit":constant(1000.),"principalPoint":vector((128.,224.)),
        "near":.1,"far":5.}
    # Independent existing 2D content keeps the ordinary scene usable while
    # the explicit K01 clip contributes its actual anchored fragment.
    rule={"id":"static-background-line","role":"annotation","feature":None,"space":"independent-planar",
          "commands":[{"op":"move","point":vector((12.,200.))},{"op":"line","point":vector((42.,207.))}],
          "fill":[0.,0.,0.,0.],"strokeColor":[.15,.22,.35,1.],"width":2.,"closed":False,"layer":0}
    native={"camera":camera,"parameters":[],"joints":[],"patches":[],"materials":[],"lights":[],"curves":[rule],
            "constraints":[],"background":[0.,0.,0.,0.],"purpose":"D01 independently authorized native projection"}
    visible=[[0,0,1000,128],[0,-1000,0,224],[0,0,0,1]]
    cropped=[[0,0,1000,-128],[0,-1000,0,224],[0,0,0,1]]
    return native,visible,cropped


def _recipe():
    owner="b54231ac-5e08-4ce4-9632-0284b56784b5"
    artist="cc526eb6-3211-4d34-a1cf-e8ffda40cbfe"
    source={"namespace":owner,"revision":"a"*64,"signedManifestChunk":"b"*64,"closureDigest":"c"*64,"lease":"actual-lease",
            "mesh":owner+":d835d190-60ba-481c-8a17-635eb26059a1","feature":owner+":d835d190-60ba-481c-8a17-635eb26059a2",
            "study":owner+":d835d190-60ba-481c-8a17-635eb26059a3"}
    receiver={"namespace":artist,"revision":"d"*64,"signedManifestChunk":"e"*64,"closureDigest":"f"*64,
              "operation":"produce/drawing/edition","mechanism":artist+":3956abab-6308-4c8c-89c9-3e230aba4df3"}
    readers={f"{kind}-png":{"mediaTypes":["image/png"],"maximumBytes":1<<20,"maximumFrames":1,"maximumPixels":512*512}
             for kind in ("visible","cropped")}
    native,visible,cropped=_ordinary_projective_fixture()
    calibrate={"frame":"drawing-world","restTriangle":0,"studyPath":"m4-path","studyPointPixels":[80,40],
        "studyTolerancePixels":.02,"palette":"violet/1","rgba":[80,40,120,255],
        "transforms":[[[0,0,1,.05],[0,1,0,0],[-1,0,0,0],[0,0,0,1]]],
        "maximumErrorMetres":1e-8,"camera":visible,"croppedCamera":cropped}
    return dict(sources={"character":source,"artwork":receiver},draw_settings={"instruction":"Draw this Character in the requested pose.",
            "seed":5,"nativeDrawing":native},
        cropped_principal_point=[-128,224],calibration=calibrate,readers=readers,
        clip_attachment={"method":"clipAttach","namespace":owner,"revision":source["revision"],
                         "manifestChunk":source["signedManifestChunk"],"policy":{"activeLease":source["lease"]}},
        equation_tolerances={"anchor_metres":1e-9,"posed_anchor_metres":1e-9},export_policy={},max_input_bytes=2<<20)


def test_d01_exact_normal_clip_pose_and_actual_png_adverse_camera():
    args=_recipe()
    enrollment=compile_d01_qualification(**args)
    assert {row["specification"]["metric"] for row in enrollment["independent_measurements"]}==set(METRICS.values())|set(EQUATIONS)
    for row in enrollment["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(enrollment["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    trial=enrollment["request"]
    assert validate_worked_request(trial,{"profile":"E01","fixtures":["D01"]})["fixture"]=="D01"
    stages={row["id"]:row for row in trial["experiments"]["candidate"]["steps"]}
    assert stages["d01-attach-character"]["request"]["method"]=="clipAttach"
    assert stages["probe"]["request"]["operation"]=="character.deform"
    positive=deepcopy(stages["visible"]["request"]["inputs"])
    adverse=deepcopy(stages["cropped"]["request"]["inputs"])
    assert positive["nativeDrawing"]["camera"].pop("principalPoint")!=adverse["nativeDrawing"]["camera"].pop("principalPoint")
    assert positive==adverse
    assert stages["visible"]["artifacts"][0]["pointer"]==stages["cropped"]["artifacts"][0]["pointer"]==ARTIFACT
    changed=_recipe()
    changed["clip_attachment"]["policy"]["activeLease"]="unrelated"
    with pytest.raises(OwnedFault,match="actual owner-issued exact native K01 clip"):
        compile_d01_qualification(**changed)


def test_actual_d01_signed_ordinary_e01_production_and_independent_native_instruments():
    envelope=os.environ.get("ASTERION_WP04_D01_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent held-out signed K01, exact trained E01, and signed native evaluators for D01.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d01-native-qualification/1" or not
            {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","Actual D01 native verification belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    recipe=deepcopy(case["recipe"])
    if case.get("useAuthoredStandardProjection") is True:
        native,visible,cropped=_ordinary_projective_fixture()
        recipe["draw_settings"]={**recipe["draw_settings"],"nativeDrawing":native}
        recipe["calibration"].update(camera=visible,croppedCamera=cropped)
        recipe["cropped_principal_point"]=[-128,224]
    compiled=compile_d01_qualification(**recipe)
    evaluator=case["instrumentFile"]
    original=case["files"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d01-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        files={}
        for role,profile in (("character","K01"),("artwork","E01")):
            file=original[role]
            source=Path(file["path"])
            options=deepcopy(file["options"])
            if role=="artwork":
                # Real clip admission is session-local; only a separate copy
                # is capable of the native attach effect, never source edits.
                source=root/"artwork.asterion"
                shutil.copyfile(file["path"],source)
                options["edit"]=True
                options["dependencies"]=[{"path":original["character"]["path"],"revision":original["character"]["revision"]}]
            files[role]=ExperimentFile(source,file["namespace"],file["revision"],profile,options,
                writable_root=root if role=="artwork" else None,
                allowed_effects=frozenset({"clipAttach"}) if role=="artwork" else frozenset())
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_d01_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        assert validate_worked_request(task["request"],row)["fixture"]=="D01"
        with NativeExperimentSession(library,files,primary="artwork",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants,capture_root=root) as runner:
            with runner.run(task["request"]["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,task["request"]["outputObservations"]["candidate"],budget,scratch_root=directory) as decoded:
                actual_report=observe_worked_scenario("D01",executed.native_state,decoded.records,budget,truth=task["truth"])
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:actual_report})
                actual_task,actual_product=d01_measurement_input(task,row,product)
                for key in row["instruments"]:
                    metric=row["instruments"][key]["identity"]
                    actual=instruments[metric].measure(actual_task,None,actual_product,budget)
                    assert actual["verdict"]=="true" and actual["receipt"]
