"""E02's natural-image acquisition does not replace labelled physical studies."""
from asterion.owned.bootstrap_image import radiometric_template
from asterion.owned.contracts import Architecture
from asterion.owned.tokenization import ByteTokenizer

def test_realistic_corpus_uses_real_e02_graphs_and_shared_texture():
    spec = Architecture("E02", width=256, depth=8, heads=8, codec_widths=(64,128,256),
                        input_channels=4, latent_channels=16, context_width=128,
                        vocabulary=ByteTokenizer([]).vocabulary, window=64, memory_slots=32)
    roles = ("codec", "realistic-image-flow", "native-conditioning", "edit-localization")
    profile = {"id":"realistic-corpus-384", "extent":[384,384],
               "context_capacity":96, "token_capacity":256, "construction":{"nodes":32,"label_tokens":256},
               "steps":24,"maximum_steps":64,
               "architectureLimits":{"maximum_nodes":15000,"maximum_parameters":12000,
                                     "maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20},
               "artworkTextureCurriculum":{"scale":2,"reconstructionWeight":1.0,
                                            "residualWeight":.5,"gradients":[{"distance":2,"weight":.25}]},
               "corpusFlowProjection":{"schema":"asterion.e02-native-corpus-codec-flow/1",
                                       "allowUnlabeled":True,"corpora":dict.fromkeys(roles,"actual-originals")}}
    actual = radiometric_template(spec, profile)
    arch = actual["architecture"]
    assert arch["profile"] == "E02" and set(arch["programs"]) == set(roles)
    assert [s["entry"] for s in actual["stages"]] == list(roles)
    assert all(s["corpus"] == "actual-originals" for s in actual["stages"])
    assert "texture_reconstruction" in arch["programs"]["codec"]["outputs"]
    assert "radiometric-inverse" not in arch["programs"]
    assert any(o["validity"] == "latent_valid" for o in actual["stages"][1]["objectives"])
