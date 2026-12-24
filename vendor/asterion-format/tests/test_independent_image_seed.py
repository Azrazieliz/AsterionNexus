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
        closure=next(p["program"] for p in seed["programs"] if p["operation"]==seed["construction"])
        assert "standalone-image-evolution" in json.dumps(closure)
        # No E09 provider/decoder operation is part of the actual source.
        assert "construct/file/E09" not in json.dumps(seed)
        assert "construct/architecture/E09" not in json.dumps(seed)
