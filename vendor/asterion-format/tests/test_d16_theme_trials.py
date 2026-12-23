"""D16 independent scope and physical readback source regressions, no native execution."""
from copy import deepcopy
import math

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d16_theme_trials import (
    TRUTH, COORDINATES, SCENE_COORDINATES, STAGING_ROLES, _actual_roles, _geometry,
    _intervene, _measure, _revised, compile_route, freeze_route,
)
from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY


def _case():
    versions=["lit","dark"]
    route={"roles":{"theme":"theme","artwork":"artwork"},"versions":versions,"maximumRules":32,
           "maximumComponents":64,"maximumSemanticBytes":1<<20,"maximumPixels":512*1024,"maximumBytes":1<<20}
    paths={key:"/"+key for key in SCENE_COORDINATES}
    sides=[{"version":key,"context":{"room":"guide-scene","lights":value,"guide":{"eyeHeight":1.55},
            "beacon":{"radius":.12}},"solutionIndex":0} for key,value in zip(versions,("central","lateral"),strict=True)]
    source={"theme":{"namespace":"theme-owner","revision":"1"*64,"manifestChunk":"2"*64,"closureDigest":"3"*64,
                     "resolveMechanism":"actual-resolve-id","studyMechanism":"actual-study-id",
                     "constructMechanism":"actual-construct-id"},
            "artwork":{"namespace":"art-owner","revision":"4"*64,"manifestChunk":"5"*64,"closureDigest":"6"*64,
                       "operation":"produce/visual","mechanism":"actual-artwork-id"}}
    role_pins={key:{role:[key+"-"+role] if role=="key" else [role] for role in sorted(STAGING_ROLES)}
               for key in versions}
    staging={key:{"slots":{name:name for name in sorted(STAGING_ROLES)},"window":[-.5,.5,-.5,.5],
                  "occluderCount":0,"expectedRevision":"valid"} for key in versions}
    def semantics(key,digest):
        return {"identitySha256":digest*64,"rules":{"guide":"a"*64,"light":digest*64},
                "origins":{"guide":"shared","light":"local"},"order":["guide","light"],
                "systems":["scene"],"relations":["attention"]}
    truth={"evidence":"independent-original-theme","sources":source,"semantics":{"evidence":"independent-original-theme",
          "sharedRule":"guide","variedRule":"light","versions":{"lit":semantics("lit","b"),"dark":semantics("dark","c")}},
          "roles":role_pins,"changedRoles":["key"],"coordinates":{key:paths for key in versions},"staging":staging,
          "gazeCosine":.99,"contactMetres":.001}
    brief={"title":"Matched ordinary study","sides":sides,"controlledPaths":["/room"],"changedPaths":["/lights"],
           "seed":"a"*64,"maximumBranches":8,"maximumSolutions":2,"maximumFrontierStates":16,
           "interventions":{v:{"heightPath":"/guide/eyeHeight","height":1.68,"radiusPath":"/beacon/radius","radius":.15}
                             for v in versions},
           "instruction":"Use each independently signed guide scene","producerInputs":{}}
    return {"route":route,"brief":brief,"truth":truth,"illuminance_tolerance":.001,"export_policy":{},"max_input_bytes":32<<20}


def _admission(compiled):
    request=deepcopy(compiled["request"])
    request[TRIAL_ENROLLMENT_KEY]={}  # Real dispatcher independently verifies actual live signed evaluators.
    frozen={"gate":"G04","profile":"K03","fixtures":["D16"],"evidence":compiled["truth"][TRUTH]["evidence"],
            "instruments":{"one":{"owner":"independent-study-observer"}}}
    return request,frozen


def test_d16_launches_existing_two_version_study_on_exact_nested_native_producer():
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    accepted=freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))
    assert [row["request"]["operation"] for row in accepted["steps"]]==[
        "theme.resolve","theme.resolve","theme.study","theme.construct","theme.construct"]
    study=accepted["steps"][2]
    assert "interventions" not in study["request"]["inputs"]
    for side,step in zip(study["request"]["inputs"]["sides"],accepted["steps"][3:],strict=True):
        inputs=step["request"]["inputs"]
        assert inputs["version"]==side["version"]
        assert inputs["context"]=={**side["context"],"guide":{"eyeHeight":1.68},"beacon":{"radius":.15}}
        assert side["context"]["guide"]["eyeHeight"]==1.55
    assert study["request"]["inputs"]["producer"]["constructionRole"]=="nativeConstruction"
    assert [row["pointer"] for row in study["artifacts"]]==["/result/artifacts/0","/result/artifacts/1"]
    assert len(compiled["independent_measurements"])==4


@pytest.mark.parametrize("defect",("suppressed-version","external-artwork","false-immutable","substituted-case","owner-observer","ignored-radius"))
def test_d16_refuses_unbound_original_scope_before_dispatch(defect):
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    candidate=request["experiments"]["candidate"]
    if defect=="suppressed-version":
        candidate["steps"].pop(0)
    elif defect=="external-artwork":
        candidate["steps"][2]["request"]["inputs"]["producer"]["revision"]="9"*64
    elif defect=="false-immutable":
        candidate["immutableReceivers"]=["artwork"]
    elif defect=="substituted-case":
        candidate["steps"][2]["request"]["inputs"]["changedPaths"]=[]
    elif defect=="ignored-radius":
        candidate["steps"][-1]["request"]["inputs"]["context"]["beacon"]["radius"]=.12
    else:
        frozen["instruments"]["one"]["owner"]="theme-owner"
    with pytest.raises(OwnedFault):
        freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))


@pytest.mark.parametrize("candela,lux",((480,120),(40,10)))
def test_d16_independent_light_gaze_contact_and_exact_native_role_selection(candela,lux):
    native={"light":[0,0,2],"sample":[0,0,0],"normal":[0,0,1],"candela":candela,
            "eye":[1,0,0],"gaze":[1,0,0],"target":[2,0,0],
            "contactLeft":[0,0,0],"contactRight":[0,0,.0001]}
    budget=Budget(1<<20,1<<20,0)
    paths={key:"/"+key for key in COORDINATES}
    measured,detail=_measure(native,paths,.99,.001,budget)
    assert measured==pytest.approx(lux)
    assert detail["observedContactMetres"]==pytest.approx(.0001)
    actual={"guide":[{"production":"guide-work","candidate":{"id":"moon-guide"}}]}
    assert _actual_roles(actual,{"guide":["moon-guide"]},4,budget)=={"guide":["moon-guide"]}
    with pytest.raises(OwnedFault):
        _actual_roles(actual,{"guide":["lantern-guide"]},4,budget)
    native["gaze"]=[0,0,1]
    with pytest.raises(OwnedFault):
        _measure(native,paths,.99,.001,budget)


def test_d16_measures_both_lamps_in_one_scene_and_requires_actual_changed_geometry():
    case=_case()
    held,brief,route=case["truth"],case["brief"],case["route"]
    context=brief["sides"][0]["context"]
    change=brief["interventions"]["lit"]
    revised=_intervene(context,change)
    def look(x,z):
        return [v/math.hypot(x,z) for v in (x,0,z)]
    native={"light":[1.2,-4,1.6],"sample":[0,-4,0],"normal":[0,0,1],"candela":600,
            "fillLight":[0,-4-math.sqrt(6.75),1.5],"fillCandela":180,
            "eye":[-.75,0,1.55],"gaze":look(.75,-.20),"target":[0,0,1.35],
            "contactLeft":[-.75,0,0],"contactRight":[-.75,0,0],"guideRadius":.25,
            "visitorEye":[.75,0,1.20],"visitorGaze":look(-.75,.15),"visitorRadius":.25,
            "visitorFoot":[.75,0,0],"visitorSupport":[.75,0,0],"beaconRadius":.12,
            "camera":[0,-4,1.3],"focalLength":1,"easeSeconds":.3,"easePolynomial":[0,0,3,-2],"occluders":[]}
    budget=Budget(1<<20,1<<20,0)
    actual=_geometry(native,held,"lit",0,context,change,budget,initial=True)
    assert actual["keyFillLux"]==pytest.approx([120,10])
    assert not actual["geometryFailures"]
    with pytest.raises(OwnedFault):
        _geometry(native,held,"lit",0,revised,change,budget,initial=False)
    moved={**native,"eye":[-.75,0,1.68],"gaze":look(.75,-.33),"beaconRadius":.15}
    assert not _geometry(moved,held,"lit",0,revised,change,budget,initial=False)["geometryFailures"]
    held["staging"]["lit"].update(occluderCount=1,expectedRevision="occlusion")
    moved["occluders"]=[[[-.5,-1,1],[-.5,1,1],[-.5,0,2]]]
    failed={"native":moved,"parameters":{},"verification":{"hardValid":False}}
    raw={"revision":"1"*64,"result":{"version":"lit","source":{"revision":"1"*64,"version":"lit"},
         "receiverModified":False,"state":"infeasible-enumerated-native-construction","solutions":[],
         "completeDiscreteSearch":True,"globalContinuousInfeasibilityProved":False,"remainingBranches":0,"rejected":[],"unresolved":[failed]}}
    assert _revised(raw,"lit",0,revised,change,held,route,budget)["alternativesMeasured"]==1
    raw["result"]["completeDiscreteSearch"]=False
    with pytest.raises(OwnedFault):
        _revised(raw,"lit",0,revised,change,held,route,budget)
