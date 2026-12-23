"""Future narrow K01 clinical witness source fixtures (not qualification)."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.g11_character_clinical import validate_truth, _owned_drawing, _views


def budget():
    return Budget(1<<20, 1<<20, 1<<20)


def fixture():
    scope = {"profileObject": "profile", "object": "clinical", "peer": "detail", "pair": "views",
             "feature": "shoulder", "artifact": "clinical-png", "maximumBytes": 1024, "maximumPixels": 256}
    locator = {"component": "body", "triangle": 0}
    views = {}
    for i, (role, obj) in enumerate((("fit", "clinical"), ("heldout", "detail"))):
        views[role] = {"studySource": {"namespace": "owner", "object": obj, "revision": "a"*64},
                       "studyPath": "/paths/0", "feature": "shoulder", "canonicalMutation": False,
                       "meshFace": locator, "studyNativeDigest": "b"*64,
                       "verification": {"sourceStudyModified": False, "complete": True, "checkedPatches": 1,
                          "method": "independently-observed-opaque-role-contribution-in-exact-study-composition"},
                       "registrationEvidence": [{"partition": role, "sourceMediaSha256": str(i+1)*64, "pixel": [7,7],
                          "radius": 1, "registrationEvidenceRoot": f"registration-{i}", "evidenceRoot": f"original-{i}"}]}
    body = {"state": "retained-original-bound-correspondence", "canonicalMutation": False, "receiverTrainingRequired": False,
            "matches": [{"pair": "views", "feature": "shoulder", "canonicalMutation": False,
                         "state": "independently-observed-editable-study-views", "nativeBodyLocator": locator,
                         "nativeBarycentricEnclosure": [[0,0.2],[0.2,0.4],[0.5,0.7]], "studies": views}],
            "nativeGeometry": {"components": [{"component": "body", "vertices": [[0,0,0],[1,0,0],[0,1,0]],
                                               "orientedTriangles": [[0,1,2]]}],
                               "role": "original-bound-editable-native-body-geometry", "units": "m"}}
    return scope, body


def test_clinical_landmark_is_observed_in_two_distinct_authored_paths_and_actual_body():
    scope, body = fixture()
    result = _views(body, scope, "owner", budget())
    assert result["triangle"] == 0
    assert result["views"]["heldout"]["path"] == "/paths/0"
    assert result["views"]["heldout"]["object"] == "detail"


@pytest.mark.parametrize("defect", ["same-original", "unknown-face", "occluded-or-inferred", "substituted-study"])
def test_clinical_landmark_cannot_be_substituted(defect):
    scope, body = fixture()
    pair = body["matches"][0]
    if defect == "same-original":
        pair["studies"]["heldout"]["registrationEvidence"][0]["sourceMediaSha256"] = "1"*64
    elif defect == "unknown-face":
        pair["nativeBodyLocator"]["triangle"] = 17
    elif defect == "occluded-or-inferred":
        pair["studies"]["fit"]["verification"]["complete"] = False
    else:
        pair["studies"]["heldout"]["studySource"]["object"] = "clinical"
    with pytest.raises(OwnedFault):
        _views(body, scope, "owner", budget())


def test_clinical_refuses_a_crop_and_an_original_used_for_construction_as_holdout():
    scope, _ = fixture()
    drawing = {"frame": "study", "units": "px", "width": 16, "height": 16, "palette": ["ink"],
               "legend": ["body"], "paths": [{"closed": True}], "exports": [
                   {"format": "png", "operation": "export/character/clinical/png"}]}
    _owned_drawing(drawing, scope, budget())
    b = deepcopy(drawing)
    b["construction"] = {"method": "crop"}
    with pytest.raises(OwnedFault):
        _owned_drawing(b, scope, budget())
    truth = {"fitOriginalSha256": "1"*64, "heldOutOriginalSha256": "2"*64, "component": "body",
             "triangle": 0, "fitPath": "/paths/0", "heldOutPath": "/paths/0", "clinicalRGBA": [24,22,44,255]}
    validate_truth(truth, scope, {"1"*64})
    with pytest.raises(OwnedFault):
        validate_truth(truth, scope, {"2"*64})
