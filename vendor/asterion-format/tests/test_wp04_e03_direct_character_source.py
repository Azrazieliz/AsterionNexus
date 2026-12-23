"""Future source checks for the ordinary directly clipped E03 scene."""
from asterion.owned.geometry_character_native import (
    character_geometry_slots,inherited_character_geometry_program,
)


def terms(value):
    if isinstance(value,dict):
        yield value
        for child in value.values():
            yield from terms(child)
    elif isinstance(value,list):
        for child in value:
            yield from terms(child)


def _fixture_surface_policy():
    return dict(maximumVertices=128,maximumFaces=256,maximumComponents=16,maximumOperations=64,maximumSweeps=16,
        maximumCharts=32,maximumChartFaces=256,maximumPairChecks=8192,maximumConstraintEdges=512,
        maximumVertexSources=8,maximumFaceSources=8,maximumSkinInfluences=8,maximumSolverIterations=64,
        maximumOutputVertices=256,maximumLabelBytes=64,maximumEditTrials=8,minimumDoubleArea=1e-10,
        splitRatio=1.5,collapseRatio=.4,uvTolerance=1e-10,uvSolverTolerance=1e-9,maximumConformalStretch=10.,
        maximumAreaRatio=10.,exportEditRatio=.02,maximumSurfaceDeviation=.01,maximumSkinWeightChange=.2,
        minimumFlipImprovement=0.,maximumSeamLength=10.,atlasPadding=.04,maximumExportCoordinateError=1e-5,
        maximumExportNormalError=1e-5,maximumExportUVError=1e-5,maximumExportWeightError=1e-5,
        minimumFaceNormalCosine=.5,creaseCosine=.5,requireTargetBand=False,requireUniqueUV=True,
        requirePositiveUV=True,maximumSeamEdges=256)


def test_native_character_scene_uses_same_owned_provider_and_preserves_its_observed_mesh():
    program=inherited_character_geometry_program("editable-e03",{
        "operation":"produce/from-character/ordinary","surface_limits":{
            "components":16,"materials":32,"joints":128,"vertices":4000,"faces":8000},
        "surface_preparation":_fixture_surface_policy(),
        "entries":{"export":"write","export_decode":"read"},
    },{"write":"signed-glb-writer","read":"signed-independent-glb-reader"})
    body=list(terms(program["body"]))
    assert any(node.get("name")=="motion.read-native-character-scene" for node in body)
    assert any(node.get("name")=="motion.read-editable-character-scene" for node in body)
    assert any(node.get("name")=="motion.compose-character-element-set" for node in body)
    assert any(node.get("op")=="geometry.prepare-retained-surface" for node in body)
    assert any(node.get("op")=="geometry.verify-export" for node in body)
    assert not any(node.get("op") in ("geometry.fit-skin","geometry.fit-surface","geometry.prepare-surface") for node in body)
    assert {row["id"] for row in character_geometry_slots()}=={"nativeCharacterScene","nativeEditableCharacterScene"}


def test_e09_measured_scene_exports_the_exact_e03_e04_contract_and_clipped_owner():
    from asterion.owned.character_reconstruction_native import (
        METRIC_SCENE_DOMAIN,METRIC_SCENE_OPERATION,METRIC_SCENE_PATH,
        metric_scene_contract,portable_metric_scene_program,
    )
    from asterion.owned.motion_native import character_scene_function

    assert METRIC_SCENE_OPERATION=="character.surface.read-measured-metric-scene"
    assert metric_scene_contract()==character_geometry_slots()[0]["requiredContract"]
    nodes=list(terms(portable_metric_scene_program()))
    queries=[node for node in nodes if node.get("op")=="native.query"]
    assert len(queries)==2
    assert {q["request"]["fields"]["pointer"]["value"] for q in queries}=={METRIC_SCENE_PATH,"/payload"}
    assert all(q["request"]["fields"]["revision"]["value"]=="self" for q in queries)
    assert any(node.get("domain")==METRIC_SCENE_DOMAIN for node in nodes)
    consumer=list(terms(character_scene_function()))
    assert any(node.get("domain")==METRIC_SCENE_DOMAIN for node in consumer)
    assert any(node.get("path")=="/revision" for node in nodes)
    assert any(node.get("path")=="/unknownAppearanceUsesNeutralDiagnosticOnly" for node in nodes)
    assert not any(node.get("op") in ("native.invoke","geometry.fit-skin","geometry.fit-surface") for node in nodes)
