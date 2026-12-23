"""D06 route and independent geometry counterexamples, no product execution."""
from copy import deepcopy
from fractions import Fraction

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d06_drawing_trials import (TRUTH, _native_anchor, _occluder, _world,
                                             compile_route, freeze_route)
from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY


def _case():
    roles={key:key for key in ("artwork","character","theme","style")}
    route={"roles":roles,"maximumJoints":16,"maximumTriangles":32,"maximumPixels":512*1024,"maximumBytes":1<<20}
    operations={"artwork":"produce/drawing/native","character":"character.correspondence",
                "theme":"theme.construct","style":"style.apply"}
    sources={key:{"namespace":key+"-owner","revision":str(i+1)*64,"mechanism":key+"-signed","operation":operation}
             for i,(key,operation) in enumerate(operations.items())}
    left={"joint":0,"point":[0,0,0]}
    right={"joint":1,"point":[0,0,0]}
    marks=[{"id":key,"anchor":{"joint":idx,"point":[0,0,0]},"pixel":[512+idx,256],
            "rgba":[208,32,12,255],"maximumPixelError":.8}
           for key,idx in (("near",0),("middle",1),("far",2))]
    truth={"evidence":"held-out-scoped-drawing","sources":sources,
           "contact":{"id":"repair-contact","left":left,"right":right,"maximumRepairedMetres":.001},
           "marks":marks,"occlusion":{"mark":"near","originalOccluder":"screen","endpointExclusion":1e-6}}
    brief={"instruction":"Use the actual scoped drawing","seed":3,
           "characterSelection":{"namespace":sources["character"]["namespace"],"revision":sources["character"]["revision"],
                            "feature":"character-owner:feature","representation":None},
           "themeSelection":{"version":"scene","context":{},"maximumBranches":4,"maximumSolutions":2,
                            "maximumFrontierStates":8,"solutionIndex":0,"directRealization":"drawing"},
           "protectedFeatures":["canonical-feature"],"repairParameters":["hand-offset"],
           "constraints":[{"id":"repair-contact","kind":"contact","hard":True,"authority":"owner",
                           "scope":"worked-case","tolerance":.001,"weight":1.,"frame":"measured",
                           "left":_native_anchor(left),"right":_native_anchor(right)}],
           "visibilityChecks":[{"id":row["id"],"anchor":_native_anchor(row["anchor"]),"visible":True,
                              "authority":"independent-owner","scope":"held-out"} for row in marks]}
    return {"route":route,"brief":brief,"truth":truth,"tolerances":
            {"initial_contact_error_metres":1e-8,"projected_mark_pixels":.001},"export_policy":{},"max_input_bytes":32<<20}


def _admission(compiled):
    request=deepcopy(compiled["request"])
    request[TRIAL_ENROLLMENT_KEY]={}  # Real dispatcher checks actual independent native signed definitions.
    frozen={"gate":"G05","profile":"E01","fixtures":["D06"],"evidence":compiled["truth"][TRUTH]["evidence"],
            "instruments":{"one":{"owner":"independent-reviewer"}}}
    return request,frozen


def test_d06_actual_ordinary_original_and_repair_are_separately_frozen():
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    accepted=freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))
    original,repaired=(step["request"]["inputs"] for step in accepted["steps"])
    assert original["themeSelection"]["directRealization"]=="drawing"
    assert original["editableParameters"]==[] and original["drawingConstraints"]==[]
    assert repaired["editableParameters"]==["hand-offset"]
    assert repaired["drawingConstraints"][0]["id"]=="repair-contact"
    assert len(compiled["independent_measurements"])==4
    assert request["experiments"]["candidate"]["immutableReceivers"]==["artwork","character","theme","style"]


@pytest.mark.parametrize("defect",("methodology","changed-theme","missing-contact","changed-png","self-rating"))
def test_d06_rejects_an_unrelated_producer_or_intervention_before_native_dispatch(defect):
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    candidate=request["experiments"]["candidate"]
    if defect=="methodology":
        candidate["immutableReceivers"].append("methodology")
    elif defect=="changed-theme":
        candidate["steps"][1]["request"]["inputs"]["themeSelection"]["version"]="foreign"
    elif defect=="missing-contact":
        candidate["steps"][1]["request"]["inputs"]["drawingConstraints"]=[]
    elif defect=="changed-png":
        request["outputObservations"]["candidate"]["repaired-png"]["mediaTypes"]=["image/jpeg"]
    else:
        frozen["instruments"]["one"]["owner"]="theme-owner"
    with pytest.raises(OwnedFault):
        freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))


def test_d06_independent_bounded_ray_detects_actual_occlusion_repair_not_flags():
    native={"camera":{"projection":"perspective","origin":[0,0,0]},
        "joints":[{"matrix":[[1,0,0],[0,1,0],[0,0,1]],"origin":[0,0,2]}],
        "parts":[{"id":"screen","vertices":[[-1,-1,1],[1,-1,1],[0,1,1]],
                  "faces":[[0,1,2]],"faceSemantics":[{"occludes":True}]}]}
    observer=Budget(1<<20,1<<20,0)
    target=_world(native,{"joint":0,"point":[0,0,0]},4)
    assert _occluder(native,target,4,Fraction(1,1_000_000),observer)=="screen"
    for point in native["parts"][0]["vertices"]:
        point[0]+=3
    assert _occluder(native,target,4,Fraction(1,1_000_000),observer) is None
