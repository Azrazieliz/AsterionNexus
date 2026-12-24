"""Future signed corpus fixture: orientation and extent come from actual GLB."""
import pytest

from asterion.owned.contracts import OwnedFault
from asterion.owned.preparation_native import source_program, spatial_patch_policy, spatial_patch_preparation, spatial_auto_patch_preparation


def test_native_spatial_preparation_enrolls_actual_source_and_named_mask_fields():
    limits={"maximumVertices":1024,"maximumFaces":256,"maximumNodes":64}
    accepted=spatial_patch_policy(limits)
    operation="acquire/prepare/observe/geometry/full"
    plan={"modality":"geometry","maximum_source_bytes":1<<20,"entries":{"decode":"glb"},"geometry_patch":accepted}
    program=source_program("owner",plan,{"glb":"owner:actual-glb"})
    nodes=program["body"]["bindings"]
    selected=spatial_patch_preparation(operation,"original-glb",node=2,primitive=0,first_face=3,
        face_count=128,frame="original-accessor")
    assert nodes[0]["name"]=="original_info"
    assert nodes[1]["name"]=="bounded"
    assert nodes[2]["name"]=="read"
    assert selected["selection"]["geometryPatch"]["node"]==2
    assert selected["fields"]["geometry.positionValid"]=="/positionValid"
    assert selected["fields"]["geometry.topology"]=="/topology"
    assert "tensors" not in selected


def test_spatial_preparation_rejects_nonoriginal_frame_and_missing_bounded_capacity():
    with pytest.raises(OwnedFault):
        spatial_patch_policy({"maximumVertices":1,"maximumFaces":256,"maximumNodes":64})
    with pytest.raises(OwnedFault):
        spatial_patch_preparation("acquire/prepare/observe/geometry/full","source",node=0,primitive=0,
            first_face=0,face_count=1,frame="canonical-character-facts")


def test_automatic_geometry_recipe_selects_real_windows_over_corpus_visits():
    recipe=spatial_auto_patch_preparation("acquire/prepare/observe/geometry/full","source",first_window=2)
    assert recipe["selection"]["geometryPatch"]=={"schema":"asterion.original-spatial-patch-auto/1","window":2}
    assert recipe["selection"]["geometryVisitSchedule"]=="per-corpus-epoch"
    assert recipe["fields"]["geometry.topology"]=="/topology"
    assert "tensors" not in recipe


def test_geometry_event_recipe_projects_actual_graph_learning_fields():
    from asterion.owned.preparation_native import geometry_event_policy, geometry_event_preparation
    limits=geometry_event_policy({"maximumVertices":256,"maximumFaces":128,"maximumNodes":1024,
        "tokenCapacity":1024,"jointCapacity":64,"briefCapacity":128})
    operation="acquire/prepare/observe/geometry/full"
    plan={"modality":"geometry","maximum_source_bytes":1<<20,"entries":{"decode":"glb"},"geometry_events":limits}
    recipe=geometry_event_preparation(operation,"original-glb")
    assert recipe["selection"]["geometryEvents"]["window"]==0
    assert recipe["fields"]["targets"]=="/targets"
    assert recipe["fields"]["skin_weights_valid"]=="/skin_weights_valid"
    body=source_program("owner",plan,{"glb":"owner:actual-glb"})
    assert '"geometry.prepare-acquisition-events"' in __import__("json").dumps(body)
    assert '"geometryEvents"' in __import__("json").dumps(body)
    assert "tensors" not in recipe


def test_geometry_view_study_is_separate_derived_preparation():
    from asterion.owned.preparation_native import geometry_event_policy, geometry_view_policy, geometry_view_preparation
    events=geometry_event_policy({"maximumVertices":256,"maximumFaces":128,"maximumNodes":1024,
        "tokenCapacity":1024,"jointCapacity":64,"briefCapacity":128})
    policy=geometry_view_policy({"events":events,"reference":{"height":128,"width":128,"views":4,"channels":4},
        "depth":{"height":128,"width":128,"views":4},"render":{"resourceBytes":1<<27,"decodedBytes":1<<28}})
    operation="acquire/prepare/observe/geometry/full"
    plan={"modality":"geometry","maximum_source_bytes":1<<20,"entries":{"decode":"glb"},"geometry_events":events,"geometry_views":policy}
    recipe=geometry_view_preparation(operation,"original-glb",kind="reference")
    assert recipe["selection"]["geometryViewStudy"]["window"]==0
    assert set(recipe["fields"])=={"reference_images","reference_valid"}
    body=source_program("owner",plan,{"glb":"owner:actual-glb"})
    assert '"geometry.prepare-acquisition-views"' in __import__("json").dumps(body)


def test_geometry_surface_teacher_requires_real_complete_sequence_extent():
    from asterion.owned.preparation_native import geometry_surface_policy,geometry_surface_preparation
    policy=geometry_surface_policy({"events":{"maximumVertices":256,"maximumFaces":128,"maximumNodes":1024,
        "tokenCapacity":4096,"jointCapacity":64,"briefCapacity":128}})
    operation="acquire/prepare/observe/geometry/full"
    plan={"modality":"geometry","maximum_source_bytes":1<<20,"entries":{"decode":"glb"},"geometry_surface":policy}
    recipe=geometry_surface_preparation(operation,"original-glb")
    assert set(recipe["fields"])=={"brief_tokens","tokens","targets"}
    body=source_program("owner",plan,{"glb":"owner:actual-glb"})
    assert '"geometry.prepare-acquisition-surface"' in __import__("json").dumps(body)
