"""Authored future native held-out Character geometry and rival scene cohort."""
from copy import deepcopy
from fractions import Fraction
import json
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_g02_geometry_observation import _aabb,_first,_rays,_tree,g02_frame_projection,observe_g02_geometry_cohort
from asterion.owned.wp04_g02_geometry_qualification import (
    OUTPUT, compile_g02_geometry_qualification,g02_geometry_measurement_input,seal_g02_geometry_task,validate_g02_geometry_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def _recipe():
    roles={"left":"left","right":"right","girdle":"centre","torso":"centre"}
    semantics={key:{"role":"native/"+key,"side":side} for key,side in roles.items()}
    policy=dict(maximumBodyAnchorErrorMetres=.004,maximumRayAgreementMetres=.001,
        maximumReprojectionPixels=2.,maximumSurfaceTraceMetres=.001,minimumSquaredStereoSine=.025,
        minimumOccludingClearanceMetres=.01,minimumRivalDistanceMarginMetres=.012,minimumMeasuredPoseTravelMetres=.02)
    sources={role:{"namespace":role,"revision":str(i)*64,"signedManifestChunk":"a"*64,"closureDigest":"b"*64}
             for i,role in enumerate(("character","rival","original"),1)}
    for role in ("character","rival"):
        sources[role].update(frame="known-body",mesh=role+":mesh",profileObject=role+":profile",canonicalForm=role+":identity",maximumEvidenceScanRecords=512,
            features={n:role+":"+n for n in roles},operations={name:role+":"+name for name in
                ("character.geometry","character.deform","character.correspondence")})
    copies=[]
    # These are construction-only pins, not purported held-out originals or
    # a renderer; the ordinary future native case opens the actual files.
    for pose in (1,2):
        marker=lambda visible:{"visible":visible,"rectangle":[0,0,20,20],
            "rgba":[[10,12],[30,32],[50,52],[255,255]],"minimumPixels":2,"maximumPixels":18}
        views=[]
        for i in (0,1,2):
            views.append({"id":"camera"+str(i),"object":f"original:record{pose}-{i}","resource":f"original:bytes{pose}-{i}",
                "sha256":hex(pose*3+i)[2:]*64,"projection":[[1,0,0,i],[0,1,0,0],[0,0,1,1]],
                "maximumBytes":1<<22,"maximumPixels":1<<20,
                "markers":{name:marker(name!="left" or i<2) for name in roles}})
        transforms={role:[[[1,0,0,0],[0,1,0,pose/4],[0,0,1,0],[0,0,0,1]]] for role in ("character","rival")}
        copies.append({"id":"pose"+str(pose),"views":views,"transforms":transforms})
    return {"sources":sources,"semantics":semantics,"policy":policy,"poses":copies,"constructionEvidence":["c"*64],
            "orientation":[{"negative":"left","positive":"right","axis":[1,0,0],"minimumMetres":.15}]}


def test_g02_ordinary_bound_body_cohort_freezes_actual_signed_roles_and_unread_originals():
    binding=_recipe()
    compiled=compile_g02_geometry_qualification(binding=binding,owner_policy={},max_input_bytes=1<<20)
    request=compiled["request"]
    row={"profile":"K01","gate":"G02","fixtures":[]}
    assert validate_g02_geometry_request(request,row,compiled["truth"])==binding
    assert len(request["outputObservations"]["candidate"])==6
    stages={step["id"]:step for step in request["experiments"]["candidate"]["steps"]}
    assert stages["pose:character:pose1"]["request"]["operation"]=="character.deform"
    assert stages["pose:rival:pose2"]["file"]=="rival"
    assert stages["correspondence:character:left"]["request"]["operation"]=="character.correspondence"
    assert request["experiments"]["candidate"]["immutableReceivers"]==sorted(binding["sources"])
    altered=deepcopy(binding)
    altered["constructionEvidence"].append(binding["poses"][0]["views"][0]["sha256"])
    with pytest.raises(OwnedFault,match="distinct signed held-out"):
        compile_g02_geometry_qualification(binding=altered,owner_policy={},max_input_bytes=1<<20)
    altered=deepcopy(binding)
    altered["poses"][0]["views"][1]["projection"]=deepcopy(altered["poses"][0]["views"][0]["projection"])
    with pytest.raises(OwnedFault,match="distinct visible source rays"):
        compile_g02_geometry_qualification(binding=altered,owner_policy={},max_input_bytes=1<<20)


def test_g02_exact_independent_first_pose_ray_distinguishes_nearest_opaque_anatomical_triangle():
    f=Fraction
    triangles=[tuple((f(x),f(y),f(z)) for x,y,z in ((-1,-1,h),(1,-1,h),(0,1,h))) for h in (2,1)]
    budget=Budget(1<<20,100_000,0)
    tree=_tree([(i,*_aabb(row)) for i,row in enumerate(triangles)],budget)
    assert _first(tree,(f(0),f(0),f(0)),(f(0),f(0),f(1)),triangles,budget)==(f(1),{1})
    assert _first(tree,(f(0),f(0),f(0)),(f(1),f(2),f(0)),triangles,budget)==(None,set())


def test_g02_hidden_candidate_anchor_cannot_replace_the_independently_measured_sightline():
    # The candidate is only 3 mm from the measured marker, within the
    # position tolerance, but its ray alone goes through the thin cover.
    rendered={"native":{"vertices":[[-1,-1,2],[1,-1,2],[0,1,2],
                                   [-.001,-.001,1],[.001,-.001,1],[0,.001,1]],
                        "faces":[[0,1,2],[3,4,5]]}}
    cameras=[{"projection":[[1,0,0,0],[0,1,0,0],[0,0,1,0]],
              "observations":{"marker":(None,False)}}]
    targets={"marker":((Fraction(0),Fraction(0),Fraction(2)),0)}
    policy={"minimumOccludingClearanceMetres":.01}
    budget=Budget(1<<20,100_000,0)
    assert _rays(rendered,targets,{"marker":targets["marker"][0]},cameras,policy,budget)==(0,1)
    with pytest.raises(OwnedFault,match="independently measured hidden sightline"):
        _rays(rendered,targets,{"marker":(Fraction(3,1000),Fraction(0),Fraction(2))},cameras,policy,budget)


def test_actual_g02_signed_native_character_bodies_against_held_out_original_views():
    path=os.environ.get("ASTERION_WP04_G02_NATIVE_CHARACTER_COHORT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case",
            "Independently enroll two compatible complete K01 bodies, signed held-out calibrated photos and the actual G02 evaluators.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.g02-native-character-cohort/1"
            or not {"product_execution","independent_evaluation"}<=grants or
            set(case["files"])!={"character","rival","original"}):
        raise OwnedFault("execution_not_authorized","The exact native G02 cohort belongs to the later authorized qualification phase.")
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    compiled=compile_g02_geometry_qualification(**case["recipe"])
    evaluator=case["instrumentFile"]
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-g02-k01-") as directory, library.open(
            evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"]}) as inspection:
        root=Path(directory)
        files={role:ExperimentFile(Path(record["path"]),record["namespace"],record["revision"],record.get("profile"),record["options"])
               for role,record in case["files"].items()}
        backend=SessionBackend(inspection,expected_namespace=evaluator["namespace"],expected_revision=evaluator["revision"])
        offers=tuple(Offer(**{**row,"input_roles":tuple(row["input_roles"]),"output_roles":tuple(row["output_roles"]),
                             "effects":frozenset(row.get("effects",()))}) for row in evaluator["offers"])
        handle=NativeHandle(**evaluator["profileHandle"])
        context=backend.context(pins={evaluator["namespace"]:evaluator["revision"]},handles=(handle,),offers=offers,grants=grants,budget=budget)
        instruments=bind_wp04_instruments(compiled,context,handle,path=evaluator["path"],trust=evaluator["openOptions"],
            candidates={(file.namespace,file.revision) for file in files.values()},budget=budget,read_bytes=evaluator["independentReadBytes"])
        row,task=seal_g02_geometry_task(compiled,**case["allocation"],instruments=instruments,budget=budget)
        request=task["request"]
        binding=validate_g02_geometry_request(request,row,task["truth"])
        with NativeExperimentSession(library,files,primary="character",grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget,phase_grants=grants) as runner:
            with runner.run(request["experiments"]["candidate"]) as executed, observe_outputs(
                    executed,request["outputObservations"]["candidate"],budget,scratch_root=root,
                    frame_projection=g02_frame_projection(binding,budget)) as decoded:
                independent=observe_g02_geometry_cohort(executed.native_state,decoded.records,binding,budget)
                assert independent["actualPoseCount"]>=2 and independent["actualOccludedSourceTriangleRays"]>=1
                assert independent["actualMinimumRivalMarginMetres"]>=binding["policy"]["minimumRivalDistanceMarginMetres"]
                product=ObservedProduct(executed.profile,executed.native_state,executed.outputs,executed.receipts,{OUTPUT:independent})
                scoped,observed=g02_geometry_measurement_input(task,row,product)
                for assignment in row["instruments"].values():
                    result=instruments[assignment["identity"]].measure(scoped,None,observed,budget)
                    assert result["verdict"]=="true" and result["receipt"]
