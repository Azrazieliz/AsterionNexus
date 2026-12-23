"""Future source fixtures only; native acquisition is separately authorized."""
import copy
import itertools
import pytest
from asterion.owned.contracts import OwnedFault
from asterion.owned.native_corpus import corpus_pages
from asterion.owned.portable_acquisition import compile_architecture_acquisition


def source_sample():
    return {"partition": "construction", "rightsReceipt": "actual-source-grant", "groups": ["actual-source-group"],
        "canonicalAssetId": "existing-owner-media-identity", "ownerCorrections": {"state": "approved", "selection": "retained"},
        "sources": {"image": {"kind": "original-media", "resource": {"namespace": "owner", "revision": "pin", "object": "owner:actual-source"},
                              "sha256": "a" * 64, "bytes": 4, "mime": "image/png"}},
        "preparations": [{"operation": "acquire/prepare/observe/image/actual", "source": "image", "selection": {"window": 0}, "fields": {"media": "/media"}}]}


def test_native_corpus_pages_preserve_existing_identity_corrections_and_bounded_streaming():
    names = ("owner:" + str(index) for index in itertools.count())
    sample = source_sample()
    original = copy.deepcopy(sample)
    seen = []
    def sources():
        for index in range(5):
            seen.append(index)
            yield sample
    pages = corpus_pages("owner", "owner:corpus", sources(), count=5, page_size=2, mint_identity=lambda: next(names))
    first = next(pages)
    assert seen == [0, 1]
    assert len(first["payload"]["rows"]) == 2
    assert first["payload"]["rows"][1]["canonicalAssetId"] == original["canonicalAssetId"]
    assert first["payload"]["rows"][1]["ownerCorrections"] == original["ownerCorrections"]
    rest = list(pages)
    assert rest[-1]["type"] == "acquisition:corpus"
    assert rest[-1]["payload"]["count"] == 5
    assert len(rest[-1]["payload"]["pages"]) == 3
    assert sample == original


def test_interrupted_or_overlong_source_enumeration_cannot_emit_a_complete_corpus_header():
    for actual in (1, 3):
        names = ("owner:" + str(index) for index in itertools.count())
        emitted = []
        with pytest.raises(OwnedFault):
            for record in corpus_pages("owner", "owner:corpus", (source_sample() for _ in range(actual)), count=2, page_size=1, mint_identity=lambda: next(names)):
                emitted.append(record)
        assert all(record["type"] != "acquisition:corpus" for record in emitted)


def test_independent_sealed_truth_cannot_enter_native_training_index():
    sample = source_sample()
    sample["partition"] = "sealed"
    with pytest.raises(OwnedFault):
        list(corpus_pages("owner", "owner:corpus", [sample], count=1, page_size=1, mint_identity=lambda: "owner:page"))


def test_native_topology_acquisition_enrolls_only_actual_owned_architecture_providers():
    assert compile_architecture_acquisition([]) is None
    limits = {"maximum_nodes": 128, "maximum_parameters": 32, "maximum_tensor_elements": 4096, "maximum_total_elements": 32768}
    actual = compile_architecture_acquisition([{"kind": "native-architecture-synthesis", "operation": "construct/architecture/E07/actual",
                                               "derivative": "E07", "architecture_limits": limits}])
    assert actual["program"]["architectureProviders"] == {"E07": ["construct/architecture/E07/actual"]}
    assert actual["program"]["derivatives"] == ["E07"]
    assert actual["contract"]["effects"] == ["candidate:parameters"]
    assert "parameters" not in actual["program"]


def test_work_item_resolver_preserves_actual_roots_in_native_request():
    from types import SimpleNamespace
    from asterion.owned.native_corpus import NativeCorpusResolver
    original, paired = "1" * 64, "2" * 64
    item = SimpleNamespace(identity="actual", grant="owner", evidence_roots=(original, paired))
    selection = {"corpus": "pinned", "ordinal": 4, "evidenceRoots": [paired, original]}
    resolver = NativeCorpusResolver(grant_identity="owner", selections={"actual": [selection]})
    assert resolver.native_evidence(item) == [{"corpus": "pinned", "ordinal": 4, "evidenceRoots": [original, paired]}]
    for roots in ([], [original, original], ["3" * 64]):
        bad = NativeCorpusResolver(grant_identity="owner", selections={"actual": [{**selection, "evidenceRoots": roots}]})
        with pytest.raises(OwnedFault):
            bad.native_evidence(item)


def test_k01_calibrated_reconstruction_partition_preserves_native_and_media_sources():
    from types import SimpleNamespace
    from asterion.owned.native_corpus import NativeCorpusResolver

    ordinary = source_sample()
    metric = {**copy.deepcopy(ordinary), "partition": "character-metric", "preparations": [],
              "rightsReceipt": "calibrated-construction-grant", "groups": ["metric-source-cohort"]}
    metric["sources"]["signed-camera"] = {"kind": "native-record", "digest": "4" * 64,
        "resource": {"namespace": "owner", "revision": "camera-native-pin", "object": "owner:camera"}}
    page, header = corpus_pages("owner", "owner:metric", [metric], count=1, page_size=1,
                                mint_identity=lambda: "owner:page")
    assert header["payload"]["partitionPolicy"] == "character-metric-only-with-live-rights-and-independent-group-exclusion"
    assert page["payload"]["rows"][0]["sources"] == metric["sources"]
    selected = {"CH000017": [{"corpus": "training", "ordinal": 0, "evidenceRoots": ["3" * 64]},
                             {"corpus": "metric", "ordinal": 0, "use": "character-metric",
                              "evidenceRoots": ["4" * 64, "a" * 64]}]}
    resolver = NativeCorpusResolver(grant_identity="approved", selections=selected)
    item = SimpleNamespace(grant="approved", identity="CH000017", derivative="K01",
                           evidence_roots=["3" * 64, "4" * 64, "a" * 64])
    assert resolver.native_evidence(item)[1]["use"] == "character-metric"
    with pytest.raises(OwnedFault):
        resolver.native_evidence(SimpleNamespace(**{**vars(item), "derivative": "E03"}))
    with pytest.raises(OwnedFault):
        list(corpus_pages("owner", "owner:mixed", [ordinary, metric], count=2, page_size=2,
                          mint_identity=lambda: "owner:page"))
    with pytest.raises(OwnedFault):
        list(corpus_pages("owner", "owner:metric", [{**metric, "preparations": ordinary["preparations"]}],
                          count=1, page_size=1, mint_identity=lambda: "owner:page"))
