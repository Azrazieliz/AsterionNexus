"""Future numerical/source-boundary checks, not acquired calibration evidence.

These fixed boundary values exercise the actual algorithms. They are never
installed in a constructed file as learned parameters or accepted policies.
No test in this module was executed during the code-only phase.
"""
from copy import deepcopy
import numpy as np
import pytest

from asterion.owned.contracts import Budget,OwnedFault
from asterion.owned.ownership import MemoryOwner
from asterion.owned.perceptual_measurements import measure,measurement_catalog
from asterion.owned.identification import grounded_quantities,observation_schema,_knownness
from asterion.owned.identification_default import acquired_default_taxonomy
from asterion.owned.identification_partitions import partitions,grouped_decisions


def budget():
    return Budget(max_bytes=32_000_000,max_work=8_000_000,max_outputs=8_000_000)


def measurement_policy():
    return {"revision":"boundary-fixture-only","evidence":["test-source"],"independent":True,
        "maximum_pixels":256,"maximum_regions":8,"maximum_landmarks":4,"minimum_pixels":1,"erosion_radius":0,
        "opacity_threshold":.5,"minimum_chromatic_sum":.01,"quantiles":[0.,.5,1.],
        "landmark":{"temperature":1.,"offset":0.,"coordinate_sigma":[.001,.001],"minimum_visibility":.8},
        "uncertainty_floors":{"code_value":1/255,"chromaticity":.01,"area":.01,"centroid":.01,"boundary_length":.02},
        "ratios":[{"id":"pair-length","numerator":[0,1],"denominator":[2,3],"minimum_denominator":.1,"perspective_uncertainty":.02}]}


def pixels_masks():
    pixels=np.full((1,4,4,4),-1.,dtype=np.float32)
    pixels[:,3]=1
    pixels[0,0,:,:2]=1
    pixels[0,2,:,2:]=1
    masks=np.zeros((2,4,4),dtype=np.bool_)
    masks[0,:,:3]=True
    masks[1,:,2:]=True
    landmarks=np.array([[[.125,.125,12],[.375,.125,12],[.125,.625,12],[.375,.625,12]],
                        [[.625,.125,12],[.875,.125,12],[.625,.625,12],[.875,.625,12]]],dtype=np.float32)
    return pixels,masks,landmarks


def test_actual_colors_exclude_overlapping_other_subject_pixels_and_keep_sources():
    b=budget();source={"namespace":"source","revision":"actual-revision","object":"image"}
    pixels,masks,landmarks=pixels_masks()
    with MemoryOwner(b) as owner:
        rows=measure(pixels,masks,landmarks,source=source,policy=measurement_policy(),budget=b,retention=owner)
        assert rows[0]["support"]["sourcePixelIndices"]==[0,1,4,5,8,9,12,13]
        assert rows[1]["support"]["sourcePixelIndices"]==[3,7,11,15]
        assert rows[0]["color"]["channels"][0]["median"]==1
        assert rows[0]["color"]["channels"][2]["median"]==0
        assert rows[1]["color"]["channels"][2]["median"]==1
        assert rows[0]["source"]==source
        assert rows[0]["ratios"]["pair-length"]["value"]==pytest.approx(1)
        assert not rows[0]["ratios"]["pair-length"]["perspectiveResolved"]
        assert b.reservations>0
    assert b.reservations==0


def test_measurement_binding_cannot_invent_values_or_transfer_another_subject():
    b=budget();pixels,masks,landmarks=pixels_masks()
    with MemoryOwner(b) as owner:
        rows=measure(pixels,masks,landmarks,source={"object":"actual-image"},policy=measurement_policy(),budget=b,retention=owner)
        catalog=measurement_catalog(rows,measurement_policy())
        bound=grounded_quantities([{"id":"observed-hair-code-red","measurement":"region/0/color/channels/0"}],catalog,0)
        assert bound["observed-hair-code-red"]["value"]==1
        with pytest.raises(OwnedFault):
            grounded_quantities([{"id":"red","measurement":"region/1/color/channels/2"}],catalog,0)
        schema=observation_schema({},instances=2,maximum_nodes=4,maximum_relations=4,maximum_quantities=4,measurements=catalog)
        quantity=schema["properties"]["subjects"]["items"]["properties"]["nodes"]["items"]["properties"]["quantities"]["items"]
        assert set(quantity["properties"])=={"id","measurement"}


def test_occluded_landmarks_do_not_supply_ratios_or_false_measured_support():
    b=budget();pixels,masks,landmarks=pixels_masks();landmarks[0,3,2]=-12
    with MemoryOwner(b) as owner:
        rows=measure(pixels,masks,landmarks,source={"object":"actual-image"},policy=measurement_policy(),budget=b,retention=owner)
        assert rows[0]["ratios"]["pair-length"]=={"status":"insufficient-evidence","value":None}
        assert "region/0/ratio/pair-length" not in measurement_catalog(rows,measurement_policy())


def test_missing_default_is_an_acquisition_dependency_and_knownness_is_not_identity():
    with pytest.raises(OwnedFault) as failure:
        acquired_default_taxonomy(None)
    assert failure.value.code=="unacquired"
    policy={"revision":"fixture-only","evidence":["test"],"independent":True,"temperature":1.,"offset":0.,
        "minimum_known_probability":.9,"maximum_unknown_probability":.1,"minimum_visible_fraction":.1}
    result=_knownness(-12,np.ones((4,4),dtype=np.bool_),policy)
    assert result["openSetUnknown"] and not result["permitsIdentity"] and "identity" not in result


def test_ambiguous_partitions_retain_both_splits_and_do_not_claim_pruned_completeness():
    b=budget();pixels,masks,landmarks=pixels_masks()
    subjects=[{"region":i,"identity":f"source-region-{i}"} for i in range(2)]
    policy={"revision":"fixture-only","evidence":["test"],"independent":True,"logistic_coefficients":[0.,0.,0.,0.,0.],
        "minimum_shared_landmarks":2,"maximum_frontier_states":4,"maximum_pairs_per_stage":4,
        "maximum_distinct_probability":.1,"minimum_duplicate_probability":.9}
    with MemoryOwner(b) as owner:
        rows=measure(pixels,masks,landmarks,source={"object":"actual-image"},policy=measurement_policy(),budget=b,retention=owner)
        result=partitions(subjects,masks,rows,np.ones((2,4)),source={"object":"actual-image"},policy=policy,budget=b,retention=owner)
        assert result["complete"] and sorted(len(p["groups"]) for p in result["alternatives"])==[1,2]
        blocked=partitions(subjects,masks,rows,np.ones((2,4)),source={"object":"actual-image"},policy={**policy,"maximum_frontier_states":1},budget=b,retention=owner)
        assert not blocked["complete"] and blocked["continuation"]["pairIndex"]==0
        assert len(blocked["continuation"]["frontier"])==1 and not blocked["alternatives"]
        merged=next(p for p in result["alternatives"] if len(p["groups"])==1)
        decision=grouped_decisions(merged,[{"subject":subjects[0]["identity"],"identity":"one","status":"identified-inferred"},
                                          {"subject":subjects[1]["identity"],"identity":"two","status":"identified-inferred"}])
        assert decision[0]["identity"] is None


def test_legacy_identification_admits_subject_families_before_candidate_pages(monkeypatch):
    from dataclasses import dataclass
    from types import SimpleNamespace
    from asterion.owned import identification

    @dataclass
    class Taxonomy:
        revision: str = "fixture-k07-revision"

    rows = [{"family": "EC", "observation": {"status": "not-visible"}}]
    calls = []

    class Context:
        offers = [SimpleNamespace(contract="page", input_roles=("revision", "limit", "cursor"))]
        def invoke(self, contract, inputs):
            calls.append((contract, inputs))
            if contract == "traverse":
                return {"rows": rows}
            if contract == "page":
                return {"revision": "fixture-k07-revision", "entries": [], "next_cursor": None}
            if contract == "compare":
                return {"candidates": []}
            raise AssertionError(contract)

    policy={"revision":"fixture-only","minimum_identity_probability":0.9,
            "maximum_unknown_probability":0.1,"minimum_margin":0.2,"projection":None}
    monkeypatch.setattr(identification,"require_calibration",lambda policy,_:policy)
    obs={"EC":{"subject":"subject-A","family":"EC","status":"not-visible","values":[]}}
    request={"taxonomy_traverse_contract":"traverse","taxonomy_page_contract":"page",
             "taxonomy_compare_contract":"compare","taxonomy_page_inputs":{},"taxonomy_compare_inputs":{},
             "candidate_page_size":4,"maximum_candidate_pages":1}
    result=identification.compare_collection(Context(),{"identity":"subject-A","observations":obs,
        "knownness":{"openSetUnknown":False,"supported":False,"calibration":"fixture-knownness"}},
        Taxonomy(),request,{"identity_calibration":policy})
    assert [contract for contract,_ in calls]==["traverse","page","compare"]
    assert calls[0][1]=={"subject":"subject-A","observations":obs,"sceneryOnly":False}
    assert result["characterization"]["rows"]==rows
    assert result["pageScanComplete"] and not result["classificationComplete"] and not result["complete"]
    assert result["identity"] is None


def test_unmounted_comparison_is_not_a_waiver_of_graph_authority(monkeypatch):
    from types import SimpleNamespace
    from asterion.owned import identification
    from asterion.owned.contracts import NativeHandle

    taxonomy = NativeHandle("taxonomy","pinned","root","taxonomy","asterion.profile","selected")
    character = NativeHandle("owner","exact","profile","character-comparison","asterion.profile","approved")
    link = {"namespace":"owner","revision":"exact","object":"profile"}
    candidate = {"identity":"CH000001","associationStatus":"associated","character":link}
    class Context:
        handles = ()
        offers = [SimpleNamespace(contract="page",input_roles=("revision","limit","cursor"))]
        def invoke(self, contract, inputs):
            if contract == "traverse":
                return {"rows":[]}
            if contract == "page":
                return {"revision":taxonomy.revision,"entries":[candidate],"next_cursor":None}
            assert contract == "compare"
            return {"candidates":[candidate]}
        def query(self, handle, request):
            if request["operation"] == "get":
                return {"complete":True,"records":[{"payload":{"operations":{},"data":{
                    "character":{"identity":{"canonicalForm":"CH000001"}}}}}]}
            raise OwnedFault("permission_denied","graph authority revoked")
    policy={"revision":"fixture-only","minimum_identity_probability":0.9,
            "maximum_unknown_probability":0.1,"minimum_margin":0.2,"projection":None,
            "unmatched_cost":1,"relation_missing_cost":1,"relation_conflict_cost":1}
    monkeypatch.setattr(identification,"require_calibration",lambda policy,_:policy)
    request={"taxonomy_traverse_contract":"traverse","taxonomy_page_contract":"page",
             "taxonomy_compare_contract":"compare","taxonomy_page_inputs":{},"taxonomy_compare_inputs":{},
             "candidate_page_size":4,"maximum_candidate_pages":1,"graph_work_per_candidate":100}
    subject={"identity":"subject-A","observations":{},"nodes":[],"relations":[],"source":{},
             "knownness":{"openSetUnknown":False,"supported":False,"calibration":"fixture-knownness"}}
    context=Context()
    compare=lambda:identification.compare_collection(context,subject,taxonomy,request,{"identity_calibration":policy})
    unresolved=compare()
    assert unresolved["identity"] is None and not unresolved["complete"]
    assert unresolved["candidates"][0]["comparisonSource"]["state"] == "no-selected-profile"
    assert unresolved["candidates"][0]["probability"] is None
    context.handles=(character,)
    with pytest.raises(OwnedFault,match="graph authority revoked"):
        compare()


def test_pregraph_schedule_uses_read_only_cue_strength_and_keeps_canonical_ties():
    from asterion.owned.identification import _pregraph_cue_sort_key

    def cue(character, strength, **overrides):
        return {"identity":character, "preGraphCuePriority":{
            "scope":"same-subject-calibrated-positive-cue-priority-only",
            "posterior":False,"exclusionAuthority":False,
            "maximumObservationSupport":strength,**overrides}}

    ordered=[{"identity":"CH000001"},
             cue("CH000002",0.8),cue("CH000003",0.95),
             cue("CH000004",0.95),cue("CH000005",1.01),
             cue("CH000006",0.99,posterior=True),
             cue("CH000007",0.99,exclusionAuthority=True)]
    assert [row["identity"] for row in sorted(ordered,key=_pregraph_cue_sort_key)] == [
        "CH000003","CH000004","CH000002","CH000001","CH000005","CH000006","CH000007"]
