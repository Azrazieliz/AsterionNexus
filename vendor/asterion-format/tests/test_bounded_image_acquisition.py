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
    # The costly actual texture kernel and all derived fields are in the
    # true branch only. Role-masked media-only preparation is lazy.
    guarded = [v for v in walk(texture["body"]) if isinstance(v,dict) and v.get("op")=="if" and
        "/artworkTextureRequired" in list(walk(v.get("condition",v.get("test"))))]
    assert guarded and any(any(isinstance(n,dict) and n.get("op")=="image.textureCondition" for n in walk(v)) for v in guarded)
    assert not any(isinstance(v,dict) and v.get("op")=="image.textureCondition" for v in walk(original["body"]))


def test_full_artwork_original_does_not_supply_detached_targets():
    from asterion.owned.preparation_native import artwork_corpus_original
    actual=artwork_corpus_original("acquire/prepare/observe/image/actual/artwork-texture","actual",window=9,texture_scale=2)
    assert actual["selection"]=={"window":9,"artworkScale":"detail","textureScale":2}
    assert actual["fields"]=={"media":"/media","valid":"/valid","texture_source":"/textureSource",
        "texture_residual":"/textureResidual","texture_valid":"/textureValid"}
    assert not set(actual["fields"])&{"state","time","target_velocity","row_delta","column_delta","brief_tokens"}


def test_artwork_corpus_uses_exact_topology_grid_and_mixed_original_windows():
    from asterion.owned.preparation_native import artwork_corpus_preparation_profiles, artwork_corpus_original
    from asterion.owned.synthesis_native import artwork_corpus_template, artwork_corpus_architecture_program
    from asterion.owned.tokenization import ByteTokenizer
    profile={"architecture_limits":{"maximum_nodes":15000,"maximum_parameters":12000,
              "maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20}}
    topology=artwork_corpus_template(profile,ByteTokenizer([]))
    assert topology is not None
    plan={"kind":"native-architecture-synthesis","derivative":"E01","operation":"construct/architecture/E01/main/artwork-corpus",
          "artwork_corpus_template":topology}
    image={"kind":"native-source-observation","modality":"image","operation":"observe/image/main","source_extent":[3,64,32],
           "maximum_source_pixels":40_000_000,"maximum_source_bytes":1<<30,"entries":{"decode":"decode"}}
    rows=artwork_corpus_preparation_profiles([image,plan]);assert len(rows)==1
    operation,descriptor,base,selected=rows[0];assert operation==plan["operation"]
    assert descriptor["source_extent"]==topology["architecture"]["programs"]["codec"]["inputs"]["media"]["shape"][1:]==[4,512,512]
    assert image["source_extent"]==[3,64,32]
    assert artwork_corpus_preparation_profiles([{**image,"maximum_source_pixels":64*32},plan])==[]
    actual=artwork_corpus_original(base+"/artwork-texture","original",window=0,texture_scale=2,artwork_scale="mixed",visit_seed=17,separate_extent=True,repeat_visits=True)
    assert actual["selection"]=={"window":0,"artworkScale":"mixed","artworkVisitSeed":17,"artworkVisitSchedule":"per-corpus-epoch","textureScale":2}
    assert actual["fields"]["media_extent_valid"]=="/valid" and "valid" not in actual["fields"]
    source=source_program("owner",{**descriptor,"artwork_texture":True},{"decode":"owner:decode"})
    overview=list(walk(source["functions"]["image.overview"]))
    assert "scaled-source-tile" in overview and "whole-original-aspect-preserving-projection" in overview
    assert "/native/conditioning/globalOutputGrid/canvas" in overview
    nodes=list(walk(source["body"]))
    assert "/artworkVisitEpoch" in nodes and "role-scale-rotation/1" in nodes
    assert "asterion.e01-original-multiscale-visit/1" in nodes and "targetIsObservedProjection" in [key for n in nodes if isinstance(n,dict) for key in n]
    assert sum(isinstance(v,dict) and v.get("op")=="image.extentMask" for v in nodes)==1
    assert not any(isinstance(v,dict) and v.get("name")=="global" for v in nodes)
    architecture_program=artwork_corpus_architecture_program("owner",plan)
    # The real native acquisition request has an objective envelope; only
    # its goals contain the selected corpus schedule. No new host fields.
    assert any(isinstance(v,dict) and v.get("op")=="get" and v.get("path")=="/goals" for v in walk(architecture_program["body"]))


def test_local_detail_priority_is_explicit_and_needs_actual_texture_curriculum():
    from asterion.owned.bootstrap_image import _corpus_curriculum
    from asterion.owned.contracts import OwnedFault
    for profile,roles in [("E01",("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")),
                          ("E02",("codec","realistic-image-flow","native-conditioning","edit-localization"))]:
        marker={"schema":f"asterion.{profile.lower()}-native-corpus-codec-flow/1","allowUnlabeled":True,
            "corpora":{r:"artwork" for r in roles},"selfSupervision":{
                "schema":f"asterion.{profile.lower()}-same-original-interventions/1","regions":True,"contours":profile=="E01",
                "localDetail":"observed-texture-residual-priority/1"}}
        selected={"artworkTextureCurriculum":{},"corpusFlowProjection":marker}
        assert _corpus_curriculum(selected,profile)==marker
        for invalid in [{"corpusFlowProjection":marker},
                        {**selected,"corpusFlowProjection":{**marker,"selfSupervision":{**marker["selfSupervision"],"localDetail":"invented-labels"}}}]:
            try: _corpus_curriculum(invalid,profile)
            except OwnedFault: pass
            else: raise AssertionError("local detail cannot be silently applied without actual same-original texture evidence")


def test_local_orientation_is_exact_optional_codec_policy_not_a_new_objective():
    from asterion.owned.bootstrap_image import _corpus_curriculum
    from asterion.owned.contracts import OwnedFault
    for profile,roles in [("E01",("codec","image-flow","analytic-drawing","native-conditioning","edit-localization")),
                          ("E02",("codec","realistic-image-flow","native-conditioning","edit-localization"))]:
        policy={"schema":f"asterion.{profile.lower()}-same-original-interventions/1","regions":True,
                "contours":profile=="E01","localDetail":"observed-texture-residual-priority/1",
                "orientedDetail":"exact-observed-grid-dihedral/1"}
        marker={"schema":f"asterion.{profile.lower()}-native-corpus-codec-flow/1","allowUnlabeled":True,
                "corpora":{r:"artwork" for r in roles},"selfSupervision":policy}
        selected={"artworkTextureCurriculum":{},"corpusFlowProjection":marker}
        assert _corpus_curriculum(selected,profile)==marker
        for bad in [{k:v for k,v in policy.items() if k!="localDetail"},{**policy,"orientedDetail":"random-semantic-label-transform"}]:
            try:_corpus_curriculum({**selected,"corpusFlowProjection":{**marker,"selfSupervision":bad}},profile)
            except OwnedFault:pass
            else:raise AssertionError("orientation without exact underlying native observation is not the signed policy")
