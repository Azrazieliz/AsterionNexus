"""Future static contracts for explicit signed Character choices in production."""
from asterion.owned.character_scene_cooperation import ROLE,character_scene_contract,character_slot,invoke_character_cooperation
from asterion.owned.character_reconstruction_native import metric_scene_contract
from asterion.owned.geometry_character_native import character_geometry_slots


def walk(value):
    if isinstance(value,dict):
        yield value
        for child in value.values():
            yield from walk(child)
    elif isinstance(value,list):
        for child in value:
            yield from walk(child)


def test_native_character_choices_bind_real_owner_exports_and_distinguish_frozen_and_rigged():
    assert character_geometry_slots()==[character_slot(),character_slot(frozen=True)]
    assert character_scene_contract()==metric_scene_contract()
    for frozen,required in [(False,"nativeMesh"),(True,"asset")]:
        choice=character_slot(frozen=frozen)
        contract=character_scene_contract(frozen=frozen)
        assert choice["semanticRole"]==contract["inputs"]["request"]["semantic_id"]==ROLE
        assert choice["requiredContract"]==contract and choice["requiredProfile"]=="K01"
        assert required in contract["outputs"]
        nodes=list(walk(invoke_character_cooperation(frozen)["body"]))
        assert any(n.get("op")=="native.invoke" for n in nodes)
        assert any(n.get("path")=="/"+required for n in nodes)
        assert any(n.get("code")=="actual sovereign K01 anatomy, material and articulation under exact signed scope" for n in nodes)
        assert not any(n.get("op")=="native.query" for n in nodes)


def test_measured_geometry_without_a_rig_uses_exact_owned_reader_and_diagnostic_appearance():
    from asterion.owned.character_reconstruction_native import (
        METRIC_FROZEN_OPERATION, METRIC_FROZEN_PATH, METRIC_FROZEN_SCHEMA, METRIC_FROZEN_DIFFUSE_SCHEMA, METRIC_OPERATION,
        metric_frozen_contract, portable_metric_frozen_program,
    )
    from asterion.owned.closure_native import full_file_program
    import inspect

    program=portable_metric_frozen_program()
    nodes=list(walk(program))
    assert metric_frozen_contract()==character_scene_contract(frozen=True)
    assert any(n.get("value")==METRIC_FROZEN_PATH for n in nodes)
    assert any(n.get("op")=="native.invoke" for n in nodes)
    assert any(n.get("value")==METRIC_OPERATION for n in nodes)
    assert any(n.get("domain")=="K01-measured-body-bind-geometry/v1" for n in nodes)
    assert any(n.get("domain")=="K01-retained-frozen-metric-no-attachment/v1" for n in nodes)
    assert any(n.get("value")=="k01-unobserved-appearance-diagnostic-only" for n in nodes)
    assert any(n.get("value")==[METRIC_FROZEN_SCHEMA,METRIC_FROZEN_DIFFUSE_SCHEMA] for n in nodes)
    assert "METRIC_FROZEN_OPERATION" in inspect.getsource(full_file_program)
    assert METRIC_FROZEN_OPERATION!=METRIC_OPERATION


def test_ordinary_spatial_character_composition_uses_exact_gear_roster_and_actual_K01_body_paths():
    from asterion.owned.motion_native import spatial_character_composition_function

    assembly = spatial_character_composition_function()
    assert assembly["parameters"] == ["rigged", "frozen", "elements", "legacySupplement"]
    terms = list(walk(assembly["body"]))
    calls = [term.get("name") for term in terms if term.get("op") == "call"]
    assert "motion.read-native-character-scene" in calls
    assert "motion.read-editable-character-scene" in calls
    assert calls.count("motion.compose-character-element-set") == 2
    assert any(term.get("value") == ["asterion.e04-k01-native-element-selection/1",
                                    "asterion.e04-k01-native-element-selection-set/1"] for term in terms)
