"""Future stage-binding regression for the actual owned D09 preparation route."""
from copy import deepcopy

import pytest

from asterion.owned.checkpoint19_worked_fixtures import numerical_references
from asterion.owned.contracts import OwnedFault
from asterion.owned.wp04_d09_axis_trial import ordinary_d09_trial


def _case():
    group="independent-depth"
    captures=[
        {"object":group+":fit","sha256":"a"*64,"bytes":700000,"role":"fit"},
        {"object":group+":check","sha256":"b"*64,"bytes":700000,"role":"heldout"},
        {"object":group+":interior","sha256":"c"*64,"bytes":2<<20,"role":"heldout"},
    ]
    assembly={"schema":"asterion.native-axis-assembly/1","frame":"metric","axisDirection":[0,0,1],
              "axisOriginMetres":[0,0,0],"radialReference":[1,0,0],"hinge":"joint",
              "materials":[{"id":"base","base_color":[1.,1.,1.,1.],"roughness":0.5,"metallic":0.0}],
              "components":[
                  {"shape":"box","id":"plate","dimensionsMetres":[.24,.1,.01],"centerMetres":[.15,0,-.01],
                   "material":0,"attachedToHinge":False},
                  {"shape":"sleeve","id":"bore","outerRadiusMetres":.022,"innerRadiusMetres":.014,
                   "startMetres":0.,"endMetres":.08,"segments":32,"material":0,"attachedToHinge":False},
                  {"shape":"shaft","id":"pin","radiusMetres":.010,
                   "startMetres":.001,"endMetres":.079,"segments":32,"material":0,"attachedToHinge":True}],
              "radialInterfaces":[{"outerComponent":"bore","innerComponent":"pin","minimumRadialClearanceMetres":.003}]}
    params={"mediaTypes":["model/gltf-binary"],"maximumBytes":16<<20,"maximumNodes":64,"maximumVertices":16384,
            "maximumTriangles":16384,"maximumPoses":2,"maximumTexturePixels":256,"includeGeometry":True,
            "uvGeometrySets":["TEXCOORD_0"]}
    readers={"constructed-glb":{**params,"poses":[{}]},
             "reconstructed-glb":{**params,"poses":[{},{"overrides":{"1":{"rotation":[0.,0.,0.6,0.8]}}}]}}
    return {"authority":{"originalNamespace":group,"originalRevision":"d"*64,"originalManifest":"e"*64,
             "surfaceNamespace":"surface","surfaceRevision":"f"*64,"constructOperation":"produce/axis-assembly/scene",
             "reconstructOperation":"produce/scene"},
        "attachment":{"method":"clipAttach","namespace":group,"revision":"d"*64,"manifestChunk":"e"*64,
            "policy":{"activeLease":"fixture-record-will-be-replaced-by-actual-authenticated-lease"}},
        "captures":captures,"accepted_assembly":assembly,"construct_settings":{"seed":42},
        "reconstruction_settings":{"seed":43,"directDepthPreset":"actual-resolved"},
        "provisional_reconstruction":{"preset":"actual-provisional","withheldSourceObjects":[group+":interior"]},
        "bearing_verification":{"joint":"joint","maximumOriginalPointErrorMetres":1e-6,
            "maximumPoseResidualMetres":1e-3,"maximumOriginalAngleDifferenceRadians":.01,
            "originals":[{"object":group+":moved","sha256":"9"*64,"bytes":2<<20}],
            "pairs":[{"reference":{"sha256":"b"*64,"pixel":[101,102]},"alternate":{"sha256":"9"*64,"pixel":[108,95]}}]},
        "readers":readers,"truth":{
            "wp04Geometry":{"hinge":{"maximumDecodedPoseErrorMetres":1e-5,"minimumRealPinMovementMetres":.001}},
            "wp04DepthReconstruction":{"frame":"metric","captures":[{k:source[k] for k in ("role","sha256")} for source in captures],
                "maximumBytes":4<<20,"maximumPixels":16384},
            "wp04HiddenDepthAlternatives":{},"wp04FEMFieldCrossing":{},
            "wp04SurfaceTopology":{"constructed-glb":[{"uvSet":"TEXCOORD_0","eulerCharacteristic":0,
                "thinSheet":{"maximumThicknessMetres":0.02,"minimumProjectedAreaMetresSquared":0.01}}]}},
        "equation_tolerances":{key:1e-6 for key in numerical_references("D09")},
        "owner_policy":{},"max_input_bytes":32<<20}


def test_ordinary_d09_locks_original_source_read_provisional_boundary_and_nonzero_bearing():
    outcome=ordinary_d09_trial(**_case())
    chain=outcome["request"]["wp04Scenario"]["stages"]
    assert [stage["request"]["operation"] for stage in chain["depth"]]==["resourceInfo"]*4
    assert all("bytes" not in stage["request"] for stage in chain["depth"])
    before,after=(v["request"]["inputs"] for v in chain["reconstruct"])
    assert before["directDepthPreset"]=="actual-provisional"
    assert after["directDepthPreset"]=="actual-resolved"
    assert [x["object"].split(":")[-1] for x in before["nativeInputs"]["depth"]]==["fit","check"]
    assert [x["object"].split(":")[-1] for x in after["nativeInputs"]["depth"]]==["fit","check","interior"]
    assert after["nativeInputs"]["depth"][2]["lease"]["observedStep"]=="d09-attach-depth"
    assert outcome["truth"]["wp04DepthReconstruction"]["captures"][2]["originalBytes"]==2<<20
    assert outcome["truth"]["wp04HiddenDepthAlternatives"]["provisionalStep"]=="reconstruct:0"
    assert sorted(outcome["truth"]["wp04SpatialAdmission"]["bearingOriginals"])==["9"*64,"b"*64]
    assert outcome["truth"]["wp04Geometry"]["hinge"]["joint"]=="joint"
    assert chain["adverse"][0]["request"]["inputs"]["assembly"]["components"][1]["innerRadiusMetres"]==.012
    assert chain["adverse"][0]["expectedError"]=="E_EVIDENCE"


def test_ordinary_d09_does_not_allow_fit_evidence_withholding_or_silent_original_aliasing():
    case=_case()
    bad=deepcopy(case)
    bad["provisional_reconstruction"]["withheldSourceObjects"]=["independent-depth:fit"]
    with pytest.raises(OwnedFault,match="withheld interior evidence"):
        ordinary_d09_trial(**bad)
    bad=deepcopy(case)
    bad["bearing_verification"]["originals"][0]["sha256"]="b"*64
    with pytest.raises(OwnedFault,match="separate original signed resource"):
        ordinary_d09_trial(**bad)



def test_ordinary_d09_rejects_unscoped_or_substituted_hinge_intervention():
    from asterion.owned.checkpoint19_wp04_scenarios import _hinge_edit

    case=_case()
    case["readers"]["reconstructed-glb"]["poses"][1]["overrides"]={
        "1":{"rotation":[0.,0.,0.6,0.8]},"2":{"translation":[0.01,0.,0.]}}
    with pytest.raises(OwnedFault,match="exactly one independently reimported hinge rotation"):
        ordinary_d09_trial(**case)
    start={"scene":0,"animation":None,"time":0.0,"independentEditApplied":False}
    after={**start,"independentEditApplied":True,"independentEditNodes":[
        {"node":2,"name":"pin-mesh","active":True,"activeNameMatches":1,"properties":["rotation"]}]}
    with pytest.raises(OwnedFault,match="actual uniquely named active hinge"):
        _hinge_edit({},start,after,{"joint":"joint"},None)
    after["independentEditNodes"][0]["name"]="joint"
    after["time"]=1.0
    with pytest.raises(OwnedFault,match="same active scene and animation sample"):
        _hinge_edit({},start,after,{"joint":"joint"},None)
