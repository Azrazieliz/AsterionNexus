"""Future independent D01 source fixtures; no empirical acceptance is implied."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_unfamiliar_character_observation import observe_unfamiliar_character


def case(defect):
    pin={"namespace":"original-k01","revision":"exact-unfamiliar-revision"}
    file={**pin,"profile":"K01"}
    art={"namespace":"receiver-e01","revision":"immutable-receiver","profile":"E01"}
    closures={"character":file["revision"],"artwork":art["revision"]}
    face=[0,1,2]
    triangle=[[-.08,.14,.02],[-.04,.14,.02],[-.08,.20,.02]]
    position=[.07,.155,.06]
    edge={"feature":"owned-feature","representation":"owned-head","locator":{"kind":"triangle-barycentric",
        "triangle":0,"barycentric":[.25,.5,.25]}}
    study_edge={"feature":"owned-feature","representation":"independent-study",
                "locator":{"kind":"bezier-parameter","id":"original-path"}}
    pixel=[119,37,206,255]
    mark={"semanticMark":"m4","anatomicalSide":"left","orientation":"positive","paletteId":"owned-violet",
          "paletteLabel":"violet","feature":"owned-feature","rgba":pixel.copy()}
    study={"id":"independent-study","viewOrientation":"right-facing","paths":[{"id":"original-path"}]}
    visible={"source":pin.copy(),"feature":"owned-feature","material":"owned-violet","visibility":"visible","mesh":"owned-head",
             "pixel":[1,1],"rgba":pixel.copy()}
    cropped={key:value for key,value in visible.items() if key not in ("pixel","rgba")}
    cropped.update(visibility="occluded",occlusionCause="outside-frame")
    values={"geometry":{"source":{**pin,"object":"owned-head"},"canonicalMutation":False,"mesh":"owned-head",
                         "native":{"units":"m","faces":[face],"vertices":triangle}},
            "marking":mark,"study":study,"correspondence":{"feature":"owned-feature","receiverModified":False,
                "correspondences":[edge,study_edge]},
            "probe":{"mesh":"owned-head","receiverModified":False,
                     "native":{"vertices":[[.05+v[2],v[1],-v[0]] for v in triangle],
                               "faces":[face],"deformation":{"sourceRevision":pin["revision"]}},
                     "anchors":[{"feature":"owned-feature","source":edge,"position":position}]},
            "visible":visible,"cropped":cropped}
    native={"files":{"character":file,"artwork":art},"steps":{key:{"result":{"observation":value}} for key,value in values.items()},
            "receiversBefore":closures,"receiversAfter":deepcopy(closures),"receiverUnchanged":True}
    truth={key:"/observation" for key in ("geometry","correspondence","probe")}
    truth.update({key:{f:"/observation/"+f for f in values[key]} for key in ("marking","study","visible","cropped")})
    truth.update(camera=[[1.,0.,0.,-.01],[0.,1.,0.,-.095],[0.,0.,1.,0.]],maximumErrorMetres=1e-8)
    rgba=bytearray(16)
    rgba[12:16]=bytes(pixel)
    if defect=="wrong-side":
        mark["anatomicalSide"]="right"
    elif defect=="wrong-color":
        rgba[12]=128
    elif defect=="fake-posed-anchor":
        position[0]=.08
    elif defect=="hidden":
        cropped["occlusionCause"]="unknown"
    elif defect=="mutated-receiver":
        native["receiversAfter"]["artwork"]="updated"
    decoded={"visible-png":{"decoded":{"frames":[{"width":2,"height":2,"rgba":bytes(rgba)}]}}}
    return native,decoded,truth


@pytest.mark.parametrize("defect",(None,"wrong-side","wrong-color","fake-posed-anchor","hidden","mutated-receiver"))
def test_d01_actual_character_deformation_and_raster_attribution_reject_unbound_witnesses(defect):
    native,decoded,truth=case(defect)
    budget=Budget(1<<20,100_000,0)
    if defect is None:
        result=observe_unfamiliar_character(native,decoded,truth,budget)
        assert result["actualPosedAnchorMetres"]==[.07,.155,.06]
        assert result["actualVisiblePixel"]==[1,1]
    else:
        with pytest.raises(OwnedFault):
            observe_unfamiliar_character(native,decoded,truth,budget)
