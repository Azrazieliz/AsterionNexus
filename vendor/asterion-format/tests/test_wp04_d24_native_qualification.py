"""Authored future native D24 route; source inspection alone is not acceptance."""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.checkpoint19_wp04_scenarios import d24_frame_projection, observe_worked_scenario, validate_worked_request
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.experiment_authority import ExperimentCapability
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_d24_qualification import (
    ATTACH_AT, E04, OUTPUT, OUTPUTS, SOURCES, compile_d24_qualification, d24_measurement_input, seal_d24_task,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def _source_recipe():
    """Type/authority routing fixture only, never masquerades as real evidence."""
    def ref(step,pointer):
        return {"observedStep":step,"pointer":pointer}
    def live(slot):
        return {key:ref("d24-"+slot,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}
    sources={role:{"namespace":role,"revision":str(i)*64,"signedManifestChunk":"a"*64,"closureDigest":"b"*64}
             for i,role in enumerate(sorted(SOURCES),1)}
    sources["character"]["object"]="character:mark"
    for role,operation in (("theme","theme.construct"),("art-style","style.apply")):
        sources[role].update(operation=operation,mechanism=role+":actual-mechanism")
    for role in ("hair","ribbon"):
        sources[role].update(object=role+":motion",operation="motion.sample-fields",mechanism=role+":sample",
                             verifyOperation="motion.verify-cycle",verifyMechanism=role+":verify")
    attachments={}
    for slot in sum(ATTACH_AT.values(),()):
        source=sources[slot.split("-",1)[1]]
        attachments[slot]={"method":"clipAttach","namespace":source["namespace"],"revision":source["revision"],
                           "manifestChunk":source["signedManifestChunk"],"policy":{"activeLease":slot+":owner-lease"}}
        if slot in ("animation-hair","animation-ribbon"):
            conformance=sources["conformance"]
            attachments[slot]["policy"]["bindings"]={
                source[key]:{"evaluatorNamespace":conformance["namespace"],
                             "witness":{"evaluator_revision":conformance["revision"]}}
                for key in ("operation","verifyOperation")}
    original_media={role:{"witnessObject":"original:witness:"+role,"resource":"original:raw:"+role,"sha256":str(i)*64}
                    for i,role in enumerate(("original-plate","editable-mask","semantic-mark-mask","motion-mask"),1)}
    def query(object_id):
        return {"method":"nativeQuery","kind":"objects","operation":"get","id":object_id,"limit":1}
    def produce(name,inputs):
        return {"method":"nativeInvoke","operation":name,"inputs":inputs}
    stages={OUTPUTS[role]:[{"request":query(pin["witnessObject"])}] for role,pin in original_media.items()}
    for stage,role in (("character-feature","character"),("hair","hair"),("ribbon","ribbon")):
        stages[stage]=[{"request":query(sources[role]["object"])}]
    stages["theme-construction"]=[{"request":produce("theme.construct",{"version":"native-explicit-version"})}]
    stages["style-construction"]=[{"request":produce("style.apply",{"native":{"character":ref("character-feature","/records/0/payload"),
        "theme":ref("theme-construction","/result/solutions/0")}})}]
    products={name:{"operation":"produce/primary","mechanism":"ordinary-e01-body"} for name in ("new-flat","unclipped-flat","edit")}
    products.update({name:{"operation":"produce/planar-animation-task/primary","mechanism":"ordinary-e04-body"} for name in E04})
    stages["new-flat"]=[{"request":produce(products["new-flat"]["operation"],{"nativeConstruction":{
        "character":ref("character-feature","/records/0/payload"),"theme":ref("theme-construction","/result/solutions/0"),
        "style":ref("style-construction","/result/native")},"instruction":"purely flat nongeometric form","seed":44})}]
    stages["unclipped-flat"]=[{"request":produce(products["unclipped-flat"]["operation"],{"instruction":"different full original","seed":99})}]
    stages["edit"]=[{"request":produce(products["edit"]["operation"],{"nativeInputs":{"source":[{**live("artwork-original"),
        "object":ref("plate","/records/0/payload/resource")}]},"nativeProtection":ref("mask","/records/0/payload/editProtection"),
        "instruction":"a local ribbon change","seed":10})}]
    stages["accepted"]=[{"request":{"method":"nativeQuery","operation":"resourceInfo","id":"original:accepted",
                                    "edited":ref("edit","/result/artifacts/0"),"expectedSha256":"e"*64,"maximumBytes":1<<25}}]
    controllers={}
    for name,fmt in zip(E04,("apng","ugoira"),strict=True):
        temporal={"duration":{"numerator":6,"denominator":1},"frameCount":120,"outputFormat":fmt,"seed":44,
                  "nativeInputs":{"source":[{**live("animation-original"),"object":ref("accepted","/object")}]},
                  "nativeProtection":ref("motion-mask","/records/0/payload/motionProtection"),
                  "playback":"repeat" if fmt=="apng" else "auto",
                  "motionSources":[{**live("animation-"+clip),"object":ref(clip,"/records/0/id"),"operation":"motion.sample-fields",
                                    "verification":{**live("animation-"+clip),"operation":"motion.verify-cycle"}} for clip in ("hair","ribbon")]}
        stages[name]=[{"request":{"method":"nativeTask","operation":"submit","hostBinding":"d24-submit",
            "spec":{"id":"real-d24-"+name,"continuation_protocol":"asterion.continuation/1",
                "entry":{**products[name],"namespace":sources["animation"]["namespace"],"revision":sources["animation"]["revision"]},
                "request":temporal}}}]
        controllers[name]={**{op:"d24-"+op for op in ("run","state","receipt","artifactInfo","readArtifact")},"maximumActivations":512}
    exports={key:{"pointer":"/records/0/payload"} if key in original_media else
             {"pointer":"/result/artifacts/0","kind":"d24-task-codec" if key in ("apng","ugoira") else "inline-codec"}
             for key in OUTPUTS}
    mimes={"apng":"image/apng","ugoira":"application/zip"}
    readers={}
    for key in OUTPUTS:
        readers[key]={"mediaTypes":[mimes.get(key,"image/png")],"maximumBytes":1<<26,
                      "maximumFrames":120 if key in mimes else 1,"maximumPixels":1<<29}
        if key in mimes:
            readers[key]["retainFrames"]="d24-protected-and-sampled/1"
    protected={"schema":"asterion.wp04-d24-registered-paint-acceptance/1",
        "heldOutOriginal":{"sha256":"f"*64,"pngBase64":"A"*44,"maximumBytes":33,"maximumPixels":8},
        "probes":[{"frame":frame,"point":[2,1],"disposition":role,"referencePoint":[1,1] if role=="registered" else None,
                   "maximumByteDifference":1 if role=="registered" else 0,"contributors":["held-in"] if role=="registered" else []}
                  for frame,role in enumerate(("unsupported","registered","registered","protected"))]}
    native={"sources":sources,"products":products,"tasks":controllers,"attachments":attachments,
            "originalMedia":original_media,"acceptedObject":"original:accepted","acceptedSha256":"e"*64}
    return dict(native=native,stages=stages,exports=exports,readers=readers,
        truth={"wp04FlatMotionProbes":{},"wp04FlatMotionExecution":{},"wp04RegisteredPaintAcceptance":protected},
        equation_tolerances={key:.000001 for key in numerical_references("D24")},owner_policy={},max_input_bytes=32<<20)


def test_d24_native_recipe_binds_actual_accepted_edit_before_two_identical_native_plans_and_never_uses_spatial():
    case=_source_recipe()
    compiled=compile_d24_qualification(**case)
    request=compiled["request"]
    assert validate_worked_request(request,{"profile":"E04","fixtures":["D24"]})["fixture"]=="D24"
    steps={step["id"]:step for step in request["experiments"]["candidate"]["steps"]}
    assert steps["accepted"]["kind"]=="d24AcceptedPlate"
    assert steps["animate"]["kind"]==steps["ugoira"]["kind"]=="d24Task"
    assert steps["animate"]["artifacts"][0]["kind"]=="d24-task-codec"
    assert steps["animate"]["request"]["spec"]["request"]["nativeInputs"]["source"][0]["object"]["observedStep"]=="accepted"
    tampered=deepcopy(case)
    tampered["stages"]["ugoira"][0]["request"]["spec"]["request"]["seed"]=43
    with pytest.raises(OwnedFault,match="same enrolled actual input"):
        compile_d24_qualification(**tampered)
    tampered=deepcopy(case)
    tampered["stages"]["accepted"][0]["request"]["expectedSha256"]="c"*64
    with pytest.raises(OwnedFault,match="actual E01 output first"):
        compile_d24_qualification(**tampered)


def test_d24_exact_ribbon_core_has_independent_raw_source_and_euclidean_support():
    from asterion.owned.wp04_d24_local_edit_support import OUTPUT as CORE, STEP, maximum_band_distance_squared
    case=_source_recipe()
    scope={"witnessObject":"original:ribbon-core","resource":"original:ribbon-core-bytes","sha256":"9"*64,
           "maximumBytes":1<<25,"maximumBandRadiusPixels":3,"minimumChangedCorePixels":7,
           "markContrastProbes":[{"mark":42,"surround":44,"minimumRgbaContrast":30},
                                 {"mark":43,"surround":45,"minimumRgbaContrast":28}]}
    case["truth"]["wp04D24LocalEditSupport"]=scope
    compiled=compile_d24_qualification(**case)
    request=compiled["request"]
    steps={step["id"]:step for step in request["experiments"]["candidate"]["steps"]}
    assert steps[STEP]["file"]=="original" and steps[STEP]["request"]["id"]==scope["witnessObject"]
    assert steps[STEP]["artifacts"]==[{"id":CORE,"pointer":"/records/0/payload"}]
    assert compiled["truth"]["wp04D24Admission"]["ribbonMaximumSquaredBandRadius"]==9
    dirty=deepcopy(compiled["truth"])
    dirty["wp04D24LocalEditSupport"]["maximumBandRadiusPixels"]=4
    with pytest.raises(OwnedFault,match="ribbon-core selection differs"):
        validate_worked_request(request,{"profile":"E04","fixtures":["D24"]},truth=dirty)

    width,height=7,5
    for selected in ({(0,0)}, {(1,1),(4,1),(6,3)}, {(2,0),(0,4),(3,3),(6,1)}):
        area=bytearray((x,y) in selected for y in range(height) for x in range(width))
        allowed=bytearray([1]*len(area))
        expected=max(min((x-u)**2+(y-v)**2 for u,v in selected) for y in range(height) for x in range(width))
        budget=Budget(1<<24,1<<24,1<<24)
        assert maximum_band_distance_squared(area,allowed,width,height,budget)==(expected,len(area)-len(selected))
        index=area.index(1)
        allowed[index]=0
        with pytest.raises(OwnedFault,match="outside independently authorized"):
            maximum_band_distance_squared(area,allowed,width,height,budget)


def test_d24_rejects_a_motion_phase_witness_from_a_different_signed_evaluator_revision():
    case=_source_recipe()
    wrong=case["native"]["attachments"]["animation-ribbon"]["policy"]["bindings"]["motion.verify-cycle"]
    wrong["witness"]["evaluator_revision"]="0"*64
    with pytest.raises(OwnedFault,match="separately signed conformance"):
        compile_d24_qualification(**case)


def test_d24_actual_loss_and_return_observables_are_sealed_separately_from_producer_controls():
    from asterion.owned.wp04_d24_temporal_witness import SCHEMA

    case=_source_recipe()
    temporal={"schema":SCHEMA,"id":"signed-original-controlled-cycle",
        "capture":{"resource":"original:raw-temporal","mediaType":"video/quicktime",
                   "sha256":"9"*64,"base64":"A"*44,"maximumBytes":33},
        "features":[],"reappearingPaint":[],"paintVisibilityCycles":[]}
    for i,role in enumerate(("hair","ribbon")):
        pixel=i*20
        temporal["features"].append({"role":role,"nativeRole":role,"fromFrame":0,"toFrame":80,
            "originalRegions":[[5,5,11,11],[5,5,11,11]],"outputRegions":[[5,5,11,11],[5,5,11,11]],
            "marker":[20,140,220],"maximumChannelError":1,"minimumAlpha":255,"minimumPixels":2,
            "maximumPixels":4,"maximumDisplacementError":1})
        temporal["reappearingPaint"].append({"id":role,"region":role,"originalOccluder":"moving-plate",
            "hiddenFrame":20,"frame":80,"pixelIndex":pixel+4,"originalPixel":[pixel+1,0],
            "minimumOriginalColorChange":50,"maximumVisibleRgbaError":2})
        temporal["paintVisibilityCycles"].append({"reappearanceId":role,"openingFrame":0,"openingOriginalPixel":[pixel,0],
            "openingOutputPixelIndex":pixel+2,"knownPlatePixelIndex":pixel+5,"hiddenOutputPixelIndex":pixel+3,
            "occluderOriginalPixel":[pixel+6,0],"occluderOutputPixelIndex":pixel+7,
            "controlOriginalPixel":[pixel+8,0],"controlOutputPixelIndex":pixel+9,
            "maximumReturnRgbaDrift":2,"maximumOccluderRgbaError":2,"maximumControlRgbaError":2})
    for name in E04:
        case["stages"][name][0]["request"]["spec"]["request"]["temporalFlowWitness"]=temporal["id"]
    case["truth"]["wp04OriginalTemporalAcceptance"]=temporal
    compiled=compile_d24_qualification(**case)
    assert compiled["truth"]["wp04D24Admission"]["controlledVisibilityCycleIds"]==["hair","ribbon"]
    descriptors={i["specification"]["metric"]:i["specification"] for i in compiled["independent_measurements"]}
    assert any("verifiedVisibilityCycleIds" in r["actual"]
               for r in descriptors["G14/D24/new_disocclusion"]["checks"])
    assert any("verifiedProtectedVisibilityControlIds" in r["actual"]
               for r in descriptors["G14/D24/protected_pixels"]["checks"])
    candidate=compiled["request"]["experiments"]["candidate"]
    assert "paintVisibilityCycles" not in repr(candidate)
    dirty=deepcopy(case)
    cycle=dirty["truth"]["wp04OriginalTemporalAcceptance"]["paintVisibilityCycles"][0]
    cycle["controlOutputPixelIndex"]=cycle["hiddenOutputPixelIndex"]
    with pytest.raises(OwnedFault,match="distinct observed sample addresses"):
        compile_d24_qualification(**dirty)


def _hosts(original,case,root):
    locations={}
    for role,record in original.items():
        path=Path(record["path"]).resolve(strict=True)
        if role in {"artwork","animation"}:
            target=root/(role+".asterion")
            shutil.copyfile(path,target)
            path=target
        locations[role]=str(path)
    roster=[{"namespace":original[role]["namespace"],"revision":original[role]["revision"],"path":locations[role]}
            for role in sorted(original)]
    journal=root/"d24-native-tasks.sqlite"
    task_options=case["nativeScheduler"]
    files={}
    for role,record in original.items():
        options=deepcopy(record["options"])
        if role=="conformance":
            assert not any(options.get(key) for key in ("edit","construct","signingKeyFile","dependencies","taskRuntime","publication"))
        if role in {"artwork","animation"}:
            options["edit"]=True
            deps=("original",) if role=="artwork" else ("original","hair","ribbon","conformance")
            options["dependencies"]=[{"path":locations[dep],"revision":original[dep]["revision"]} for dep in deps]
        caps={}
        if role=="animation":
            for operation,allocation in task_options["maximumCalls"].items():
                bindings={"/journal":str(journal),"/files":roster,"/trustedKeys":deepcopy(options["trustedKeys"]),
                          "/schedulerPolicy":task_options["policy"],"/taskGrant":True,"/executionAuthorized":True,
                          "/worker":task_options["worker"]}
                for field in ("revokedKeys","minimumEpochs"):
                    if field in options:
                        bindings["/"+field]=deepcopy(options[field])
                caps["d24-"+operation]=ExperimentCapability("nativeTask",operation,bindings,allocation)
        scratch=role in {"artwork","animation"}
        files[role]=ExperimentFile(Path(locations[role]),record["namespace"],record["revision"],record.get("profile"),options,
            writable_root=root if scratch else None,allowed_effects=frozenset({"clipAttach"}) if scratch else frozenset(),
            operation_capabilities=caps)
    return files


@pytest.mark.parametrize(("environment","require_cycles"),[
    ("ASTERION_WP04_D24_NATIVE_QUALIFICATION_CASE",False),
    ("ASTERION_WP04_D24_CONTROLLED_VISIBILITY_CASE",True),
])
def test_actual_d24_signed_exact_case_replays_ordinarily_and_reopens_originals_and_both_playbacks(environment,require_cycles):
    envelope=os.environ.get(environment)
    if not envelope:
        raise OwnedFault("unacquired_acceptance_case","Freeze the actual original and masks, exact E01 edit reuse, both K06 files, K01/K03/K04, E04 and held-out registered paint evidence.")
    case=json.loads(Path(envelope).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d24-native-qualification/1" or
            not {"product_execution","independent_evaluation"}<=grants or set(case["files"])!=SOURCES):
        raise OwnedFault("execution_not_authorized","The exact ordinary D24 trial belongs to the later authorized qualification phase.")
    if "wp04D24LocalEditSupport" not in case["recipe"]["truth"]:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent raw ribbon-core mask and visible mark contrast, not only the editable union mask.")
    if require_cycles and not case["recipe"]["truth"].get("wp04OriginalTemporalAcceptance",{}).get("paintVisibilityCycles"):
        raise OwnedFault("unacquired_acceptance_case","Freeze actual separately witnessed opening, lost and returned material and untouched controls.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_d24_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-d24-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        files=_hosts(case["files"],case,root)
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_d24_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        assert validate_worked_request(request,row,truth=task["truth"])["fixture"]=="D24"
        readers=request["outputObservations"]["candidate"]
        projector=d24_frame_projection(readers,task["truth"],budget)
        with NativeExperimentSession(library,files,primary="animation",grant=ExperimentGrant(**case["experimentGrant"]),
                    budget=budget,phase_grants=grants,artifact_roots=(root,),capture_root=root) as runner:
            with runner.run(request["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,readers,budget,scratch_root=root,frame_projection=projector) as decoded:
                independent=observe_worked_scenario("D24",executed.native_state,decoded.records,budget,truth=task["truth"])
                proof=independent["actualD24SignedNative"]
                assert proof["actualIndependentPNGs"]==7 and proof["actualSampledMotionReceipts"]==4
                assert proof["actualDecodedMotionArtifacts"]==2
                assert proof["actualRegisteredInferredPaintSamples"]>0
                if require_cycles:
                    visibility=proof["independentOriginalTemporalMotion"]
                    ids=compiled["truth"]["wp04D24Admission"]["controlledVisibilityCycleIds"]
                    assert visibility["verifiedVisibilityCycleIds"]==visibility["verifiedProtectedVisibilityControlIds"]==ids
                    assert visibility["verifiedVisibilityCyclesAcrossWindows"]>=1
                    assert all(row["unseenMaterialRecovered"] is False and row["canonicalAuthorityCreated"] is False
                               for row in visibility["independentlyObservedVisibilityCycles"])
                locality=proof["independentRibbonSupport"]
                grant=case["recipe"]["truth"]["wp04D24LocalEditSupport"]
                assert locality["actualCoreMaskSha256"]==grant["sha256"]
                assert locality["actualChangedCorePixels"]>=grant["minimumChangedCorePixels"]
                assert locality["actualMaximumSquaredBandRadius"]<=grant["maximumBandRadiusPixels"]**2
                assert locality["actualPreservedMarkContrastSamples"]==len(grant["markContrastProbes"])
                actual=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:independent})
                scoped,observed=d24_measurement_input(task,row,actual)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]
