"""Future D05 native committed-source qualification; no execution in source phase."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.owned.native_experiments import exact_pointer
from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.contracts import Budget,NativeHandle,Offer,OwnedFault
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile,ExperimentGrant,NativeExperimentSession
from asterion.owned.wp04_d05_qualification import (
    _conflicting_coordinate, compile_d05_qualification, d05_measurement_input, seal_d05_task,
)
from asterion.owned.wp04_shared_motion_observation import observe_shared_motion


def _case():
    roles=("character","breathing","wind","conflicting","animation")
    pins={role:dict(namespace=role,revision=str(i)*64,manifestChunk="b"*64,object=role+"/object")
          for i,role in enumerate(roles)}
    pins["character"].update(lease="character-lease",bindingGeometryDigest="e"*64,candidateDigest="f"*64)
    pins.update({role:{**pins[role],"operation":"motion.mechanical-fields","lease":role+"-lease"}
                 for role in ("breathing","wind","conflicting")})
    attachments={role:{"method":"clipAttach",**{k:pins[role][k] for k in ("namespace","revision","manifestChunk")},
                       "policy":{"activeLease":pins[role]["lease"]}} for role in roles if role!="animation"}
    stages={role:[{"request":{"method":"nativeQuery","operation":"get"}}] for role in roles[:-1]}
    def ref(step):
        return {"observedStep":step,"pointer":"/result"}
    def action(operation,**fields):
        return [{"request":{"method":"nativeInvoke","operation":operation,"inputs":fields}}]
    base_mapping=[{"source":0,"bindings":[{"receiverRole":"chest","receiverChannels":[0]}]},
                  {"source":1,"bindings":[{"receiverRole":"cloth-tip","receiverChannels":[1]}]}]
    stages["solve"]=action("produce/spatial/main",nativeCharacterScene=ref("character"),motionSources=[
        ref("breathing"),ref("wind")],nativeDynamics={"motionCorrespondences":base_mapping})
    for i,stage in enumerate(("opening","closing","inside")):
        clock=({"numerator":0,"denominator":1},{"numerator":6,"denominator":1},{"numerator":3,"denominator":2})[i]
        stages[stage]=action("animation.study",solution=ref("solve"),view={"loopAnimation":False,
            "cameraSourceTime":clock,"time":clock["numerator"]/clock["denominator"]})
    stages["wrist"]=action("produce/spatial/main",nativeCharacterScene=ref("character"),
                           motionSources=[ref("breathing"),ref("wind")])
    truth={"wp04SharedMotion":{"indices":[0,1],"surfaceWitnesses":{"attachment":{"pairs":[{"identity":"stitch"}]}},
                               "wrist":{"maximumAnchorDistanceErrorMetres":1e-5,"minimumAbsoluteDiscreteMultiplier":.01},
                               "raster":{"samples":[{"pixel":[1,2],"openingRGBA":[1,2,3,255],"insideCycleRGBA":[4,5,6,255]}]}}}
    return dict(stages=stages,truth=truth,source_pins=pins,clip_attachments=attachments,
                third_motion_pointer="/result",third_correspondence={"source":2,"bindings":[{"receiverRole":"chest","receiverChannels":[0]}]},
                rejection_code="E_CONFLICT",equation_tolerances={k:.00001 for k in numerical_references("D05")},
                owner_policy={},max_input_bytes=32<<20)


def test_d05_workflow_does_not_accept_prepared_result_or_unrelated_negative_control():
    kwargs=_case()
    compiled=compile_d05_qualification(**kwargs)
    artifacts=compiled["request"]["experiments"]["candidate"]["steps"]
    solved=next(row for row in artifacts if row["id"]=="solve")
    rejected=next(row for row in artifacts if row["id"]=="adverse")
    assert [row["request"]["method"] for row in artifacts if row["id"].startswith("d05-attach-")]==["clipAttach"]*4
    negative=deepcopy(rejected["request"])
    assert negative["inputs"]["motionSources"].pop()=={"observedStep":"conflicting","pointer":"/result"}
    assert negative["inputs"]["nativeDynamics"]["motionCorrespondences"].pop()==kwargs["third_correspondence"]
    assert negative==solved["request"]
    assert solved["request"]["inputs"]["nativeCharacterScene"]=={"observedStep":"character","pointer":"/result"}
    changed=_case()
    bogus=changed["stages"]["solve"][-1]["request"]["inputs"]
    bogus["character"]=bogus.pop("nativeCharacterScene")
    with pytest.raises(OwnedFault,match="actual rigged nativeCharacterScene"):
        compile_d05_qualification(**changed)
    assert len(compiled["independent_measurements"])==7
    for row in compiled["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(compiled["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    changed=_case()
    changed["third_correspondence"]["bindings"][0]["receiverChannels"]=[9]
    with pytest.raises(OwnedFault,match="same actual authored Character root"):
        compile_d05_qualification(**changed)


def test_d05_character_binding_needs_the_actual_foreign_k01_receipt():
    from asterion.owned.wp04_d05_qualification import _verify_character_consumption

    pin={"namespace":"character","revision":"exact","lease":"scoped","object":"rig"}
    active={"namespace":"animation","revision":"receiver"}
    call={"namespace":"character","revision":"exact","lease":"scoped","caller":"animation",
          "consumerRevision":"receiver","leaseOperation":"invoke","operation":"carry-rig"}
    selected={**pin,"operation":"carry-rig"}
    anchor={"providerOperation":"carry-rig","providerMechanism":"actual"}
    budget=Budget(1<<20,1_000_000,1<<20)
    _verify_character_consumption(selected,anchor,[call],pin,active,budget)
    with pytest.raises(OwnedFault,match="no foreign K01"):
        _verify_character_consumption(selected,anchor,[{**call,"lease":"expired"}],pin,active,budget)
    _verify_character_consumption({"handle":pin},{},[{**call,"leaseOperation":"query","object":"rig"}],pin,active,budget)
    with pytest.raises(OwnedFault,match="no foreign K01"):
        _verify_character_consumption({"handle":pin},{},[{**call,"leaseOperation":"query","object":"other"}],pin,active,budget)


def test_d05_conflict_must_be_native_hard_assignment_on_the_coincident_coordinate():
    assert _conflicting_coordinate(
        "E_CONFLICT: clipped hard assignments breath and adverse cannot share native coordinate 2",2)==2
    for message in (
        "E_CONFLICT: clipped hard assignments breath and adverse cannot share native coordinate 20",
        "E_CONFLICT: clipped hard assignments breath and breath cannot share native coordinate 2",
        "E_CONFLICT: contradictory contact on an unrelated support",
    ):
        with pytest.raises(OwnedFault,match="enrolled coordinate"):
            _conflicting_coordinate(message,2)
    case=_case()
    case["rejection_code"]="E_TYPE"
    with pytest.raises(OwnedFault,match="hard-assignment conflict code"):
        compile_d05_qualification(**case)


def test_actual_d05_normal_native_workflow_with_independently_signed_instruments():
    envelope=os.environ.get("ASTERION_WP04_D05_NATIVE_QUALIFICATION_CASE")
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze the real K01, three K06, E04 and independent evaluator files for D05")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d05-native-qualification/1" or not
            {"product_execution","independent_evaluation"}<=grants):
        raise OwnedFault("execution_not_authorized","Actual D05 native verification belongs to the later authorized qualification phase")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_d05_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d05-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        files={}
        for role,original in case["files"].items():
            options=deepcopy(original["options"])
            fixture=Path(original["path"])
            if role=="animation":
                # clipAttach can affect the private native session but may
                # never authorize a change to the original owner's package.
                fixture=root/"receiver.asterion"
                shutil.copyfile(original["path"],fixture)
                options["edit"]=True
                options["dependencies"]=[{"path":case["files"][clip]["path"],
                                           "revision":case["files"][clip]["revision"]}
                                          for clip in ("character","breathing","wind","conflicting")]
            files[role]=ExperimentFile(fixture,original["namespace"],original["revision"],original["profile"],options,
                writable_root=root if role=="animation" else None,
                allowed_effects=frozenset({"clipAttach"}) if role=="animation" else frozenset())
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},
                                handles=(handle,),offers=offers,grants=grants,budget=budget)
        pins={(file.namespace,file.revision) for file in files.values()}
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_d05_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants) as runner:
            with runner.run(task["request"]["experiments"]["candidate"]) as executed:
                report=observe_shared_motion(executed.native_state,task["truth"]["wp04SharedMotion"],budget,
                                               enrollment=task["truth"]["wp04D05Admission"])
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,
                                        {"wp04-worked-observation":report})
                actual_task,actual_product=d05_measurement_input(task,row,product)
                for key in row["instruments"]:
                    metric=row["instruments"][key]["identity"]
                    actual=instruments[metric].measure(actual_task,None,actual_product,budget)
                    assert actual["verdict"]=="true" and actual["receipt"]
