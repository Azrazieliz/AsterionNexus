"""Future D05 independent request and observed source regressions."""
from copy import deepcopy

import pytest

from asterion.owned.checkpoint19_wp04_scenarios import compile_worked_scenario
from asterion.owned.contracts import OwnedFault
from asterion.owned.wp04_shared_motion_observation import _driver


def test_worked_d05_keeps_render_source_clock_and_real_third_motion_dependency():
    ref=lambda name:{"observedStep":name,"pointer":"/result"}
    query=[{"request":{"method":"nativeQuery"}}]
    stage={key:query for key in ("character","breathing","wind","conflicting")}
    stage["solve"]=[{"request":{"method":"nativeInvoke","inputs":{"character":ref("character"),
        "motionSources":[ref("breathing"),ref("wind")]}}}]
    for part,t,clock in (("opening",0,[0,1]),("closing",6,[6,1]),("inside",1.5,[3,2])):
        stage[part]=[{"request":{"method":"nativeInvoke","inputs":{"scene":ref("solve"),
                     "view":{"time":t,"loopAnimation":False,"cameraSourceTime":clock}}}}]
    stage["wrist"]=deepcopy(stage["solve"])
    stage["adverse"]=[{"request":{"method":"nativeInvoke","inputs":{"motionSources":[ref("breathing"),ref("wind"),ref("conflicting")]}},
                       "expectedError":"E_CONFLICT"}]
    fixture=compile_worked_scenario("D05",stages=stage,exports={},readers={})
    assert fixture["experiment"]["steps"][-1]["expectedError"]=="E_CONFLICT"
    for reject in ("aliased-final","missing-conflicting-source"):
        altered=deepcopy(stage)
        if reject=="aliased-final":
            altered["closing"][0]["request"]["inputs"]["view"]["cameraSourceTime"]=[0,1]
        else:
            altered["adverse"][0]["request"]["inputs"]["motionSources"].pop()
        with pytest.raises(OwnedFault):
            compile_worked_scenario("D05",stages=altered,exports={},readers={})


def test_original_d05_driver_cannot_be_substituted_by_same_duration_without_calibrated_axis():
    source={"basis":"harmonic","units":"m","period":[2,1],"offset":[0.],
            "harmonics":[{"order":1,"cos":[0.],"sin":[.008]}]}
    _driver(source,2,.008,"m")
    source["harmonics"][0]["sin"]=[0.]
    with pytest.raises(OwnedFault):
        _driver(source,2,.008,"m")


def _wrist_case():
    p={"op":"cos","args":[{"op":"coordinate","index":0}]}
    distant={"op":"add","args":[p,.25]}
    vertices=[{"position":[x,y,z]} for x in (p,distant) for y,z in ((0,0),(1,0),(0,1))]
    a,b={"component":"wrist","triangle":0},{"component":"garment","triangle":0}
    faces=[{"source":source,"vertices":indices,"thickness":.125} for source,indices in ((a,[0,1,2]),(b,[3,4,5]))]
    timeline={"times":[[0,1],[1,1]],"coordinatePath":{"interpolation":"cubic-hermite",
        "states":[{"coordinates":[0.],"velocity":[1.]},{"coordinates":[1.],"velocity":[1.]}]}}
    step={"continuousVerification":{"geometry":{"pairs":[{"triangles":[0,1],"coverageComplete":True,
        "intervals":[{"parameter":[0,1],"classification":"proved-admitted-moving-edge-contact",
                      "movingBoundaryContact":{"admittedConstraint":"original-wrist"}}]}]}},
          "forceVerification":{"state":"converged"},
          "residuals":[{"id":"original-wrist","multiplier":.25,"geometricallySatisfied":True}]}
    mechanics={"converged":True,"collisionGeometry":{"triangles":faces,"vertices":vertices},"frames":[step]}
    native={"steps":{"wrist":{"result":{"scene":timeline,"mechanics":mechanics}}}}
    truth={"timeline":"/scene","mechanics":"/mechanics","time":[1,2],"step":0,
           "anchors":[{"source":source,"weights":[1,1,0],"denominator":2} for source in (a,b)],
           "constraint":"original-wrist","maximumExpressionNodes":128,"maximumTriangles":12,
           "maximumAnchorDistanceErrorMetres":1e-6,"minimumAbsoluteDiscreteMultiplier":.05}
    return native,truth


@pytest.mark.parametrize("defect",(None,"zero-load","not-paired","visible-geometry-shift","only-endpoint"))
def test_d05_actual_non_linear_finite_contact_checks_original_world_geometry_and_native_load(defect):
    from asterion.owned.contracts import Budget
    from asterion.owned.wp04_shared_motion_observation import observe_wrist_contact
    native,truth=_wrist_case()
    actual=native["steps"]["wrist"]["result"]["mechanics"]
    if defect=="zero-load":
        actual["frames"][0]["residuals"][0]["multiplier"]=0.
    if defect=="not-paired":
        actual["frames"][0]["continuousVerification"]["geometry"]["pairs"][0]["triangles"]=[1,1]
    if defect=="visible-geometry-shift":
        actual["collisionGeometry"]["vertices"][3]["position"][0]={"op":"constant","value":2.}
    if defect=="only-endpoint":
        truth["time"]=[1,1]
    budget=Budget(1<<24,100_000,0)
    if defect is None:
        assert observe_wrist_contact(native,truth,budget)["actualDiscreteMultiplier"]==.25
    else:
        with pytest.raises(OwnedFault):
            observe_wrist_contact(native,truth,budget)
