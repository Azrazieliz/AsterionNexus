"""Future D02 enrollment and independent source observations; no production."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.d02_drawing_trials import TRUTH, compile_route, freeze_route, _style_observation
from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY


def _case():
    route={"roles":{"original":"character","style":"style","artwork":"artwork"},"maximumRecords":128,
           "maximumPixels":128*128,"maximumBytes":1<<20,"seed":3}
    enrolled={"evidence":"held-out-signed-drawing",
        "sources":{"original":{"namespace":"character-owner","revision":"1"*64},
                   "style":{"namespace":"style-owner","revision":"2"*64,"mechanism":"signed-style","operation":"style.apply"},
                   "artwork":{"namespace":"art-owner","revision":"3"*64,"mechanism":"signed-raster","operation":"produce/vector"}},
        "original":{"id":"character-owner:drawing","pointer":"/payload/native","sha256":"4"*64},
        "protectedFeatures":["eye"],"jawControls":["left","right"],"cageRule":"cage",
        "stroke":{"rule":"ink","sourcePath":"p1","coordinate":.25},
        "selection":{"rule":"gate","candidates":["p1","p2","p3","p4"]},
        "palette":{"rule":"palette","region":"plate","pixel":[4,4],"rgba":[64,128,64,255]},
        "protectedPixels":[[0,0],[1,1]],"changedPixels":[[5,5]]}
    values=("jaw_controls_metres","stroke_width_pixels","admitted_curve_count","rough_palette_band_index")
    return {"route":route,"enrolled":enrolled,"tolerances":{key:1e-8 for key in values},
            "export_policy":{},"max_input_bytes":16<<20}


def _admission(compiled):
    request=deepcopy(compiled["request"])
    request[TRIAL_ENROLLMENT_KEY]={}  # Real dispatcher separately verifies every live signed definition.
    frozen={"gate":"G05","profile":"E01","fixtures":["D02"],"evidence":compiled["truth"][TRUTH]["evidence"],
            "instruments":{"one":{"owner":"independent"}}}
    return request,frozen


def test_d02_exact_ordinary_native_sequence_and_signed_measurement_descriptors():
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    accepted=freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))
    assert [step["id"] for step in accepted["steps"]]==["original","before","style","after"]
    assert accepted["steps"][1]["request"]["inputs"]["nativeIllustration"]=={"observedStep":"original","pointer":"/records/0/value"}
    assert accepted["steps"][3]["request"]["inputs"]["nativeIllustration"]=={"observedStep":"style","pointer":"/result/native"}
    assert len(compiled["independent_measurements"])==7
    assert request["experiments"]["candidate"]["immutableReceivers"]==["character","style","artwork"]


@pytest.mark.parametrize("defect",("detached-drawing","protected-role-substitution","codec-substitution","style-rates-itself"))
def test_d02_rejects_replaced_request_before_actual_execution(defect):
    compiled=compile_route(**_case())
    request,frozen=_admission(compiled)
    steps=request["experiments"]["candidate"]["steps"]
    if defect=="detached-drawing":
        steps[3]["request"]["inputs"]["nativeIllustration"]={"observedStep":"original","pointer":"/records/0/value"}
    elif defect=="protected-role-substitution":
        steps[2]["request"]["inputs"]["protectedFeatures"]=[]
    elif defect=="codec-substitution":
        request["outputObservations"]["candidate"]["after-png"]["mediaTypes"]=["image/jpeg"]
    else:
        frozen["instruments"]["one"]["owner"]="style-owner"
    with pytest.raises(OwnedFault):
        freeze_route(request,frozen,compiled["truth"],Budget(1<<20,1<<20,0))


def _constructions():
    original={"units":"m","frame":"face-plane","orientationCells":[{"controls":["left","right","up"]}],
        "controlPoints":[{"id":"left","position":[-.08,0]},{"id":"right","position":[.08,0]},{"id":"up","position":[0,.1]}],
        "semanticAnchors":[{"id":"eye-anchor","feature":"eye","position":[0,.08]}]}
    styled=deepcopy(original)
    styled["controlPoints"][0]["position"][0]=-.068
    styled["controlPoints"][1]["position"][0]=.068
    styled["paths"]=[{"id":{"source":"p1"},"styleRule":"ink","sourceCorrespondence":{"path":"p1","samples":[{"coordinate":.25}]},
                      "widths":[.87]},{"id":"p2"},{"id":"p3"}]
    bands=[{"upper":.25,"role":"dark","color":[.1,.1,.1,1]},{"upper":.65,"role":"mid","color":[.3,.5,.3,1]},
           {"upper":1.,"role":"light","color":[1.,1.,1.,1]}]
    styled["regions"]=[{"id":"plate","styleRule":"palette","paletteRole":"mid","color":bands[1]["color"],"fill":bands[1]["color"]}]
    styled["styleConstruction"]=[
        {"rule":"cage","kind":"constrained-cage-displacement","sourceControlPoints":original["controlPoints"],
         "orientationCells":original["orientationCells"],"displacements":[[.012,0],[-.012,0],[0,0]],
         "frame":"face-plane","units":"m"},
        {"rule":"ink","kind":"native-arclength-stroke"},
        {"rule":"gate","kind":"role-material-contour-selection","sourcePaths":[{"id":x} for x in ("p1","p2","p3","p4")],
         "retained":["p1","p2","p3"]},
        {"rule":"palette","kind":"role-conditioned-palette-bands","sourceRegions":[{"id":"plate","illumination":.34}],
         "bands":bands}]
    return original,styled


@pytest.mark.parametrize("defect",(None,"fold","moved-anchor","phantom-curve","wrong-material"))
def test_d02_independently_recomputes_actual_scoped_style_incidences(defect):
    original,styled=_constructions()
    enrolled=_case()["enrolled"]
    if defect=="fold":
        styled["controlPoints"][2]["position"][1]=-.1
    elif defect=="moved-anchor":
        styled["semanticAnchors"][0]["position"][0]=.001
    elif defect=="phantom-curve":
        styled["paths"].pop()
    elif defect=="wrong-material":
        styled["regions"][0]["paletteRole"]="light"
    budget=Budget(1<<20,1<<20,0)
    if defect is not None:
        with pytest.raises(OwnedFault):
            _style_observation(original,styled,enrolled,128,budget)
    else:
        measured=_style_observation(original,styled,enrolled,128,budget)
        assert measured["jaw_controls_metres"]==pytest.approx([-.068,.068])
        assert measured["stroke_width_pixels"]==pytest.approx([.87])
        assert measured["admitted_curve_count"]==[3]
        assert measured["rough_palette_band_index"]==[1]
