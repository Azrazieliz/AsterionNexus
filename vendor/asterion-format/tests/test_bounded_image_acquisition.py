"""Future code-only regression fixtures for actual bounded native-image consumers."""
from asterion.owned.preparation_native import learned_enlargement_preparations, protected_image_acquisition, source_program
from asterion.owned.observation_native import observation_program


def walk(value):
    yield value
    if isinstance(value, dict):
        for child in value.values():
            yield from walk(child)
    elif isinstance(value, list):
        for child in value:
            yield from walk(child)


def test_image_acquisition_binds_authenticated_native_window_and_no_full_source_read():
    plan = {"modality": "image", "entries": {"decode": "decode"}, "maximum_source_bytes": 1 << 30,
            "maximum_source_pixels": 40_000_000, "source_extent": [4, 64, 32]}
    program = source_program("owner", plan, {"decode": "owner:decode"})
    body = list(walk(program["body"]))
    assert any(isinstance(v, dict) and v.get("op") == "call" and v.get("name") == "image.describe" for v in body)
    assert any(isinstance(v, dict) and v.get("op") == "call" and v.get("name") == "image.window" for v in body)
    assert not any(isinstance(v, dict) and v.get("op") == "call" and v.get("name") == "read_resource" for v in body)
    actual = list(walk(program["functions"]["image.window"]))
    assert "native-source-window" in actual
    assert "authenticated-original-image-window" in actual
    assert "/native/conditioning/validExtent" in actual
    assert "/sourceSha256" in actual
    assert any(isinstance(v, dict) and v.get("op") == "image.protectedMask" for v in body)


def test_paired_enlargement_uses_distinct_exact_originals_and_shared_target_grid():
    low, high = learned_enlargement_preparations("acquire/prepare/observe/image/actual", "low", "registered target",
        window=4, low_sha256="b"*64, high_sha256="c"*64, target_canvas=[128, 256])
    assert low["selection"]["window"]==high["selection"]["window"]==4
    a,b=(side["selection"]["reconstructionPair"] for side in (low,high))
    assert a["sourceSha256"]==b["counterpartSha256"]=="b"*64
    assert b["sourceSha256"]==a["counterpartSha256"]=="c"*64
    assert a["targetCanvas"]==b["targetCanvas"]==[128,256]
    assert low["fields"]=={"enlargement.source":"/media"}
    assert high["fields"]=={"enlargement.target":"/media","enlargement.targetValid":"/valid"}
    plan={"modality":"image","entries":{"decode":"decode"},"maximum_source_bytes":1<<30,
          "maximum_source_pixels":40_000_000,"source_extent":[3,64,32]}
    program=source_program("owner",plan,{"decode":"owner:decode"})
    assert "scaled-source-tile" in list(walk(program["functions"]["image.reconstructionWindow"]))
    assert "actual-low-original-projection-on-exact-paired-target-grid" in list(walk(program["functions"]["image.reconstructionWindow"]))
    assert "authenticated-compatible-grid-for-original-reconstruction-pair" in list(walk(program["functions"]["image.reconstructionCount"]))


def test_protected_original_preparation_binds_operational_l1_fields():
    preparation, objective = protected_image_acquisition("acquire/prepare/observe/image/actual", "source",
        window=4, source_sha256="b" * 64, protected_runs=[[8, 2, 3]], output="actualDecodedMedia",
        field_prefix="protected/actual")
    assert preparation["selection"]["imageProtection"]["window"] == 4
    assert preparation["selection"]["imageProtection"]["sourceSha256"] == "b" * 64
    assert preparation["fields"] == {"protected/actual.original": "/media", "protected/actual.protected": "/protected"}
    assert objective == {"kind": "l1", "output": "actualDecodedMedia", "target": "/protected~1actual.original",
                         "validity": "/protected~1actual.protected", "validityTopology": "image-protection-nchw",
                         "weight": 1.0}


def test_same_original_texture_preparation_binds_actual_window_and_validity():
    from asterion.owned.preparation_native import artwork_texture_acquisition
    op="acquire/prepare/observe/image/actual/artwork-texture"
    prepare,losses=artwork_texture_acquisition(op,"source",window=4,scale=3,
        texture_output="actualTexture",residual_output="actualResidual",gradient_distances={2:.25})
    assert prepare["selection"]=={"window":4,"artworkScale":"detail","textureScale":3}
    assert prepare["fields"]["artworkTexture.target"]=="/media"
    assert prepare["fields"]["artworkTexture.source"]=="/textureSource"
    assert all(o["validity"]=="/artworkTexture.mask" for o in losses)
    plan={"modality":"image","entries":{"decode":"decode"},"maximum_source_bytes":1<<30,
          "maximum_source_pixels":40_000_000,"source_extent":[4,64,32],"artwork_multiscale":True}
    original=source_program("owner",plan,{"decode":"owner:decode"})
    texture=source_program("owner",{**plan,"artwork_texture":True},{"decode":"owner:decode"})
    nodes=[v for v in walk(texture["body"]) if isinstance(v,dict) and v.get("op")=="image.textureCondition"]
    assert len(nodes)==1
    assert "/selection/validExtent" in list(walk(nodes[0]["validExtent"]))
    assert "/sourceSha256" in list(walk(nodes[0]["sourceSha256"]))
    assert "/textureScale" in list(walk(nodes[0]["scale"]))
    assert not any(isinstance(v,dict) and v.get("op")=="image.textureCondition" for v in walk(original["body"]))


def test_full_artwork_original_does_not_supply_detached_targets():
    from asterion.owned.preparation_native import artwork_corpus_original
    actual=artwork_corpus_original("acquire/prepare/observe/image/actual/artwork-texture","actual",window=9,texture_scale=2)
    assert actual["selection"]=={"window":9,"artworkScale":"detail","textureScale":2}
    assert actual["fields"]=={"media":"/media","valid":"/valid","texture_source":"/textureSource",
        "texture_residual":"/textureResidual","texture_valid":"/textureValid"}
    assert not set(actual["fields"])&{"state","time","target_velocity","row_delta","column_delta","brief_tokens"}
