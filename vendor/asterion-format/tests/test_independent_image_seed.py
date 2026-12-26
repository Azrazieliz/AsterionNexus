import gzip
import json
from pathlib import Path

def test_independent_seed_contains_only_native_source_programs():
    data=json.loads(gzip.decompress((Path(__file__).parents[1]/"native/src/image_training_seeds.json.gz").read_bytes()))
    assert set(data)=={"E01","E02"}
    for profile,seed in data.items():
        assert seed["profile"]==profile
        assert seed["sourceExtent"][0]==4 and min(seed["sourceExtent"][1:])>=384
        assert set(p["kernel"] for p in seed["programs"])=={"native.program","tensor.acquire"}
        assert len(seed["programs"])==5
        enroll=next(p["program"] for p in seed["programs"] if p["kernel"]=="tensor.acquire")
        assert enroll["derivatives"]==[profile]
        assert enroll["architectureProviders"]=={profile:[seed["architecture"]]}
        assert enroll["source"]=="owned-architecture-corpus" and enroll["canonicalWrite"] is False
        # The signed source offer is an interoperable representational bound,
        # not the initial architecture or a host numerical allocation.
        base=seed["imageProfile"]["architectureLimits"]
        assert base=={"maximum_nodes":15000,"maximum_parameters":12000,"maximum_tensor_elements":64<<20,"maximum_total_elements":512<<20}
        assert set(enroll["architectureLimits"])==set(base)
        assert all(value==(1<<53)-1 for value in enroll["architectureLimits"].values())
        architecture=next(p["program"] for p in seed["programs"] if p["operation"]==seed["architecture"])
        assert architecture["body"]["bindings"][2]["value"]["args"][0]["value"]["limits"]==base
        closure=next(p["program"] for p in seed["programs"] if p["operation"]==seed["construction"])
        assert "standalone-image-evolution" in json.dumps(closure)
        # No E09 provider/decoder operation is part of the actual source.
        assert "construct/file/E09" not in json.dumps(seed)
        assert "construct/architecture/E09" not in json.dumps(seed)


def test_fresh_larger_source_tiers_retain_real_native_heads_and_exact_resource_counts():
    from math import prod
    root=Path(__file__).parents[1]/"native/src"
    base=json.loads(gzip.decompress((root/"image_training_seeds.json.gz").read_bytes()))
    for tier,minimum in [("wide",600_000_000),("deep",1_500_000_000)]:
        definitions=json.loads(gzip.decompress((root/f"image_training_{tier}_seeds.json.gz").read_bytes()))
        for profile,seed in definitions.items():
            program=seed["programs"][0]["program"]
            arch=program["body"]["bindings"][2]["value"]["args"][0]["value"]
            source=program["body"]["bindings"][1]["value"]["args"][0]["value"]
            capacity=seed["capacity"]
            parameters=sum(prod(row["shape"]) for row in arch["parameters"].values())
            assert parameters>minimum and capacity["actualDeclaredParameters"]==parameters
            assert capacity["minimumTrialStoreBytes"]==40*parameters
            assert capacity["workEstimate"]==parameters*1024*8
            assert seed["sourceExtent"]==base[profile]["sourceExtent"]==[4,512,512]
            assert seed["imageProfile"]["architectureLimits"]==arch["limits"]
            assert source["ownedArchitecture"]["codec_widths"]==[64,128,256,384]
            assert source["ownedArchitecture"]["latent_channels"]==16
            assert all(row["initializer"]["kind"] in ("normal","constant") for row in arch["parameters"].values())
            assert capacity["numericalAllocation"] is False and capacity["qualityVerified"] is False
            # The signed fresh source uses the real high topology directly,
            # without a learned predecessor or smaller training graph.
            assert seed["programs"][-1]["program"]["derivatives"]==[profile]
            assert seed["programs"][-1]["program"]["architectureLimits"]["maximum_total_elements"]==(1<<53)-1
