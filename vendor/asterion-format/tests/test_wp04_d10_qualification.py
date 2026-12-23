"""Future D10/G06 enrollment source checks; no qualification is run here."""
from copy import deepcopy
import pytest

from asterion.owned.native_experiments import exact_pointer
from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.checkpoint19_wp04_scenarios import validate_worked_request
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.wp04_d10_frame_projection import MODE,OUTPUTS
from asterion.owned.wp04_d10_qualification import compile_d10_qualification,observe_brightness_material


def _enrollment():
    def observed(identity):
        return {"observedStep":identity,"pointer":"/result"}
    stages={
        "breathing":[{"request":{"method":"nativeQuery","kind":"objects","operation":"get"}}],
        "wind":[{"request":{"method":"nativeQuery","kind":"objects","operation":"get"}}],
        "solve":[{"request":{"method":"nativeInvoke","operation":"animation.solve",
                             "inputs":{"breathing":observed("breathing"),"wind":observed("wind")}}}],
    }
    for name in OUTPUTS:
        stages[name]=[{"request":{"method":"nativeInvoke","operation":"animation.render",
                                  "inputs":{"solve":observed("solve"),"format":name}}}]
    mime=dict(apng="image/apng",ugoira="application/x-ugoira",video="video/quicktime")
    readers={name:dict(mediaTypes=[mime[name]],maximumBytes=8<<20,maximumFrames=180,maximumPixels=1<<27,
                       retainFrames=MODE,maximumRetainedProjectionBytes=1<<20) for name in OUTPUTS}
    truth=dict(wp04PaintedTrack=dict(surfaceRole="dye"),
               wp04PeriodicDynamics=dict(maximumScaledSeam=.0001,nonlinearTimeline="/scene/timeline"),
               wp04ContinuousModeCalibration=dict(maximumPositionMetres=.00002,maximumRateMetresPerSecond=.002),
               wp04ContinuousMaterialContact=dict(timeline="/scene/timeline",geometry="/materialGeometry",
                    policy=dict(pairs=[dict(identity="fixed-stitch")])),
               wp04ContinuousClearance=dict(timeline="/scene/timeline",geometry="/geometry",
                    policy=dict(pairs=[dict(negative="head",positive="hair",axis=[0.,0.,1.],minimumClearance=.002)])),
               wp04DecodedPlaybackAgreement=dict(comparisonTimes=[[i,1] for i in range(6)],
                    regions=[dict(identity="swatch",rectangle=[0,0,10,10],maximumVideoPixel=8),
                             dict(identity="locked",rectangle=[20,0,24,8],maximumVideoPixel=4)]),
               wp04BrightnessMaterial=dict(scene="/result/scene",component="dyed",material=0,channel=2))
    return dict(stages=stages,exports={name:{"pointer":"/result/artifact"} for name in OUTPUTS},readers=readers,
                truth=truth,equation_tolerances={key:.000001 for key in numerical_references("D10")},owner_policy={},
                max_input_bytes=32<<20)


def test_d10_enrollment_uses_actual_worked_outputs_for_native_signed_metric_construction():
    compiled=compile_d10_qualification(**_enrollment())
    assert compiled["request"]["experiments"]["candidate"]["steps"][-1]["artifacts"][0]["id"]=="video"
    rows={row["specification"]["metric"]:row["specification"] for row in compiled["independent_measurements"]}
    assert len(rows)==7
    for row in compiled["independent_measurements"]:
        spec=row["specification"]
        branch=exact_pointer(compiled["truth"],spec["truth"])
        for check in spec.get("checks",()):
            if "truth" in check:
                assert exact_pointer(branch,check["truth"]) is not None
    assert rows["D10/brightness_endpoint_state"]["actual"].endswith("/brightness_endpoint_state")
    assert rows["G06/D10/between_sample_contact"]["checks"][0]["actual"].endswith("/observations/0/contact")
    assert compiled["truth"]["wp04D10Admission"]["regions"][0]["pixels"]==600
    assert compiled["truth"]["wp04D10Admission"]["obstructions"]==[["head","hair"]]
    assert any("/actualContinuousClearance/" in row["actual"]
               for row in rows["G06/D10/between_sample_contact"]["checks"])
    assert all(row["actual"].startswith("/conventional/wp04-worked-observation") for row in rows.values())


def test_d10_enrollment_refuses_unbounded_reader_and_missing_independent_contact():
    case=_enrollment()
    case["readers"]["video"].pop("maximumRetainedProjectionBytes")
    with pytest.raises(OwnedFault,match="actual bounded decoded readback"):
        compile_d10_qualification(**case)
    case=_enrollment()
    case["truth"]["wp04ContinuousMaterialContact"]["policy"]["pairs"]=[]
    with pytest.raises(OwnedFault,match="continuous material pair"):
        compile_d10_qualification(**case)
    case=_enrollment()
    case["truth"]["wp04ContinuousClearance"]["policy"]["pairs"]=[]
    with pytest.raises(OwnedFault,match="hazards outside"):
        compile_d10_qualification(**case)


@pytest.mark.parametrize("key",("wp04ContinuousMaterialContact","wp04ContinuousClearance"))
def test_d10_spatial_instrument_rejects_another_retained_six_second_timeline(key):
    case=_enrollment()
    compiled=compile_d10_qualification(**case)
    # A separately pinned truth must also be checked at actual route admission,
    # even if it did not come through the normal qualification compiler.
    frozen={"fixtures":["D10"],"profile":"E04"}
    assert validate_worked_request(compiled["request"],frozen,truth=compiled["truth"])
    compiled["truth"][key]["timeline"]="/detached/timeline"
    with pytest.raises(OwnedFault,match="same actual coupled solve timeline"):
        validate_worked_request(compiled["request"],frozen,truth=compiled["truth"])
    case["truth"][key]["timeline"]="/detached/timeline"
    with pytest.raises(OwnedFault,match="same actual coupled solve timeline"):
        compile_d10_qualification(**case)


def _brightness():
    duration={"numerator":6,"denominator":1}
    clock=[{"numerator":0,"denominator":1},duration]
    track=dict(component="dyed",material=0,property="base-color-linear-rgb",interpolation="harmonic-periodic",
               period={"numerator":3,"denominator":1},offset=[.25,.25,.60],
               terms=[{"order":1,"cos":[0.,0.,.08],"sin":[0.,0.,0.]}])
    scene={"parts":[{"id":"dyed","triangles":[[0,1,2]],"faceMaterials":[0]}],"materials":[{}],
           "timeline":{"times":clock,"duration":duration,"materialChannels":{
               "schema":"asterion.native-material-timeline/1","times":clock,"channels":[track]}}}
    return {"steps":{"solve":{"result":{"scene":scene}}}},dict(scene="/scene",component="dyed",material=0,channel=2)


def test_d10_native_endpoint_numbers_come_from_actual_bound_material():
    source,scope=_brightness()
    budget=Budget(1<<20,10_000,0)
    report=observe_brightness_material(source,scope,budget)
    assert report["actualEndpointState"]==pytest.approx([.68,0,.68,0])
    altered=deepcopy(source)
    altered["steps"]["solve"]["result"]["scene"]["timeline"]["materialChannels"]["channels"][0]["terms"][0]["sin"][2]=.04
    actual=observe_brightness_material(altered,scope,budget)
    assert actual["actualEndpointState"][1] != 0
    altered["steps"]["solve"]["result"]["scene"]["parts"][0]["faceMaterials"][0]=1
    with pytest.raises(OwnedFault,match="actual brightness channel does not act"):
        observe_brightness_material(altered,scope,budget)
