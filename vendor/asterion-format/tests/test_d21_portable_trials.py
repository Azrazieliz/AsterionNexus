"""Authored source regressions only, not D21 evidence or empirical qualification."""
from copy import deepcopy

import pytest

from asterion.owned.contracts import Budget, OwnedFault, digest
from asterion.owned.d21_portable_trials import (
    OFFLINE_SCOPE, OUTPUT, PACKAGES, d21_offline_trial, d21_package_trial, observe_d21_pixel,
)


def pins(roles):
    return {role: {"namespace": "fixture-" + role, "revision": digest(role + "-revision"),
                   "signedManifestChunk": digest(role + "-manifest"), "closureDigest": digest(role + "-closure")}
            for role in roles}


def transfers(roles):
    return {role:{"sha256":digest("D21 portable physical bytes "+role),"size":4096} for role in roles}


def limits():
    return {"maximumStages": 4, "maximumAttempts": 8, "runBudget": {"work": 1}, "resultBudget": {"work": 1},
            "recoveryBudget": {"work": 1}, "maximumEventPages": 4, "eventPageSize": 2}


def process(cpu=True):
    return {**{field: 1 << 20 for field in ("maximumAddressSpaceBytes", "maximumRssBytes", "maximumCpuNanoseconds",
              "maximumWallNanoseconds", "maximumRecordBytes", "maximumWork", "maximumOutputBytes")},
            "requireCpuDispatch": cpu}


def knowledge():
    return {"characterSources": [{"native": "separate-character"}], "characterSelections": [{"form": "test-form"}],
            "themeSource": {"native": "separate-theme"}, "themeSelection": {"version": "test-theme"},
            "styleKnowledgeSource": {"native": "separate-style"}, "styleSelection": {"directRealization": "drawing"}}


def clipped(**changes):
    args = {"pins": pins(PACKAGES), "policy": process(), "library_sha256": "a" * 64, "instruction": "composition",
            "seed": 7, "extent": [640, 480], "pixel": [7, 11], "limits": limits(), "maximum_bytes": 1 << 20,
            "knowledge": knowledge()}
    args.update(changes)
    return d21_offline_trial("ordinary-visual", **args)


def test_d21_reads_actual_packages_separately_from_isolated_product():
    selected = pins(PACKAGES)
    packaged = d21_package_trial(pins=selected, essential_omissions={"visual": "b" * 64})
    assert "processTrials" not in packaged["request"]
    psteps = packaged["request"]["experiments"]["candidate"]["steps"]
    assert {row["file"] for row in psteps if row["kind"] == "threeReaders"} == set(PACKAGES)
    assert [row["variant"] for row in psteps if row["kind"] == "d21MalformedPortable"] == ["d21-essential-visual"]
    offline = clipped(pins=selected)
    request = offline["request"]
    actual = request["experiments"]["candidate"]
    assert actual["executionScope"] == OFFLINE_SCOPE
    assert actual["d21PortablePins"] == packaged["truth"]["D21PackagePins"]
    assert all(row.get("kind") != "threeReaders" for row in actual["steps"])
    assert request["processTrials"]["candidate"]["requireCpuDispatch"] is True
    assert set(request["outputObservations"]["candidate"]) == {OUTPUT}
    assert offline["truth"]["processObservation"]["experiment"] == digest(actual)


def test_d21_unclipped_defaults_do_not_borrow_knowledge_or_pixel():
    trial = clipped(pins=pins(["visual"]), knowledge=None, pixel=None)
    experiment = trial["request"]["experiments"]["candidate"]
    assert experiment["immutableReceivers"] == ["visual"]
    assert "D21OfflineSample" not in trial["truth"]
    assert "characterSources" not in experiment["steps"][0]["request"]["inputs"]
    visual=trial["truth"]["D21PackagePins"]["visual"]
    assert trial["truth"]["D21CapturedSources"]==[{"namespace":visual["namespace"],"revision":visual["revision"],"profile":"E01"}]
    with pytest.raises(OwnedFault):
        clipped(pins=pins(["visual"]), knowledge=None)


def test_d21_rejects_allocation_substitutions():
    with pytest.raises(OwnedFault):
        clipped(policy=process(False))
    with pytest.raises(OwnedFault):
        clipped(pins=pins(["visual", "theme", "style"]))
    with pytest.raises(OwnedFault):
        clipped(pixel=[640, 0])
    duplicate = pins(PACKAGES)
    duplicate["style"]["revision"] = duplicate["theme"]["revision"]
    with pytest.raises(OwnedFault):
        clipped(pins=duplicate)


def test_d21_independent_code_uses_actual_pixel_and_rejects_changed_transfer_and_authority():
    np = pytest.importorskip("numpy")
    actual_codes = np.array([[[154 * 257, 116 * 257, 89 * 257, 65535]]], dtype="<u2")
    record = {"mediaType": "image/png", "namespace": "visual", "revision": "a" * 64, "sha256": "b" * 64,
              "decoded": {"decoder": "independent-still-expanded-rgba16/1",
                          "frames": [{"width": 1, "height": 1, "sampleFormat": "rgba16-expanded",
                                      "decodedSourceBitDepth": 8, "colorAuthority": {"kind": "srgb"}, "rgba": actual_codes}]}}
    sample = {"extent": [1, 1], "pixel": [0, 0]}
    pin = {"namespace": "visual", "revision": "a" * 64}
    budget = Budget(4 << 20, 1 << 20, 1 << 20)
    assert observe_d21_pixel(record, sample, source_pin=pin, budget=budget)["exactEncodedComposite"] is True
    alternative = deepcopy(record)
    alternative["decoded"]["frames"][0]["rgba"][0, 0, 0] += 257
    result = observe_d21_pixel(alternative, sample, source_pin=pin, budget=budget)
    assert result["exactEncodedComposite"] is False
    alternative["decoded"]["frames"][0]["colorAuthority"] = {"kind": "untagged"}
    with pytest.raises(OwnedFault):
        observe_d21_pixel(alternative, sample, source_pin=pin, budget=budget)
    with pytest.raises(OwnedFault):
        observe_d21_pixel(record, sample, source_pin={**pin, "revision": "c" * 64}, budget=budget)


def _instrument_policy():
    return {"export_policy": {}, "max_input_bytes": 1 << 20, "maximum_elements": 128, "maximum_checks": 64}


def _frozen_case(trial):
    from asterion.owned.d21_portable_trials import D21_REQUEST_KEY, _allocations, _rebuild_trial, d21_acceptance_definitions
    from asterion.owned.native_evaluation import observed_fingerprint
    from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    case = _rebuild_trial(trial["request"], trial["truth"])
    expected, worked, equations = _allocations(case)
    # This authored unit shape probes the definition-digest boundary only.
    # It does not claim that a real file has been signed or reopened.
    budget = Budget(4 << 20, 1 << 20, 1 << 20)
    policy = _instrument_policy()
    definitions = d21_acceptance_definitions(trial, instrument_policy=policy)
    request = deepcopy(trial["request"])
    request[D21_REQUEST_KEY] = {"case": case, "instrumentPolicy": policy}
    request[TRIAL_ENROLLMENT_KEY] = {row["specification"]["metric"]:
        {"descriptorSha256": observed_fingerprint(row, budget)} for row in definitions}
    row = {"gate": "G01", "profile": "E01", "fixtures": ["D21"], "d21Case": case,
           "workedObservations": {"D21": worked}, "workedEquations": equations,
           "instruments": {key: {"identity": metric, "kind": "exact"} for key, metric in expected.items()}}
    return request, row, budget


def test_d21_process_witness_checks_exact_retained_producer_and_source_roster():
    from asterion.owned.d21_portable_trials import d21_acceptance_definitions, verify_d21_frozen_route
    for trial,key in ((clipped(), "clipped_effect"),
                      (clipped(pins=pins(["visual"]),knowledge=None,pixel=None), "unclipped_generation")):
        raw=trial["truth"]["D21CapturedSources"]
        expected=set(PACKAGES.values()) if key=="clipped_effect" else {"E01"}
        assert len(raw)==len(expected) and {row["profile"] for row in raw}==expected
        assert raw==sorted(raw,key=lambda row:(row["namespace"],row["revision"]))
        desc=next(row["specification"] for row in d21_acceptance_definitions(trial,instrument_policy=_instrument_policy())
                  if row["specification"]["metric"]=="D21/"+key)
        bindings={row["actual"]:row for row in desc["checks"]}
        assert next(row for path,row in bindings.items() if path.endswith("/capturedSourceProfiles"))["truth"]=="/D21CapturedSources"
        assert next(row for path,row in bindings.items() if path.endswith("/capturedEntry/revision"))["truth"]=="/D21PackagePins/visual/revision"
        assert next(row for path,row in bindings.items() if path.endswith("/capturedInputScope/nativeInputRoles"))["literal"]==[]
        assert next(row for path,row in bindings.items() if path.endswith("/capturedInputScope/spatialInputPresent"))["literal"] is False
        request,row,budget=_frozen_case(trial)
        with pytest.raises(OwnedFault,match="exact frozen portable packages"):
            bad=deepcopy(trial["truth"])
            bad["D21CapturedSources"]=[]
            verify_d21_frozen_route(request,bad,row,budget)


def test_d21_package_instrument_requires_actual_native_prepreview_denial_not_only_locator_absence():
    from asterion.owned.d21_portable_trials import d21_acceptance_definitions, verify_d21_frozen_route
    trial=d21_package_trial(pins=pins(PACKAGES),essential_omissions={"visual":"d"*64})
    definitions=d21_acceptance_definitions(trial,instrument_policy=_instrument_policy())
    checks=next(row["specification"]["checks"] for row in definitions
                if row["specification"]["metric"]=="D21/materialized_closure")
    by_suffix={row["actual"].split("/nativeValidation/")[1]:row for row in checks if "/nativeValidation/" in row["actual"]}
    assert by_suffix["method"]["literal"]=="verifyClosure" and by_suffix["code"]["literal"]=="E_UNAVAILABLE"
    assert by_suffix["missingDigest"]["truth"]=="/D21Essential/visual" and by_suffix["previewAdmitted"]["literal"] is False
    request,row,budget=_frozen_case(trial)
    missing=next(step for step in request["experiments"]["candidate"]["steps"] if step["id"]=="missing-visual")
    missing["kind"]="closureVariant"
    with pytest.raises(OwnedFault,match="exact frozen portable packages"):
        verify_d21_frozen_route(request,trial["truth"],row,budget)


def test_d21_rebuild_rejects_replaced_native_step_or_same_label_predicate():
    from asterion.owned.d21_portable_trials import d21_acceptance_definitions, verify_d21_frozen_route
    from asterion.owned.native_evaluation import observed_fingerprint
    from asterion.owned.wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    trial = clipped()
    request, row, budget = _frozen_case(trial)
    verify_d21_frozen_route(request, trial["truth"], row, budget)
    wrong = deepcopy(request)
    wrong["experiments"]["candidate"]["steps"][2]["request"]["method"] = "capabilities"
    with pytest.raises(OwnedFault, match="exact frozen portable packages"):
        verify_d21_frozen_route(wrong, trial["truth"], row, budget)
    descriptors = d21_acceptance_definitions(trial, instrument_policy=_instrument_policy())
    decoy = next(item for item in descriptors if item["specification"]["metric"] == "D21/clipped_effect")
    decoy["specification"]["checks"][0]["literal"] = False
    wrong = deepcopy(request)
    wrong[TRIAL_ENROLLMENT_KEY]["D21/clipped_effect"]["descriptorSha256"] = observed_fingerprint(decoy, budget)
    with pytest.raises(OwnedFault, match="controlling authored definition"):
        verify_d21_frozen_route(wrong, trial["truth"], row, budget)


def test_d21_native_materialization_cannot_be_substituted_by_existing_package_inspection():
    from asterion.owned.d21_portable_trials import d21_acceptance_definitions, verify_d21_frozen_route
    trial=d21_package_trial(pins=pins(PACKAGES),essential_omissions={"visual":"d"*64},transfers=transfers(PACKAGES))
    request,row,budget=_frozen_case(trial)
    verify_d21_frozen_route(request,trial["truth"],row,budget)
    steps=request["experiments"]["candidate"]["steps"]
    for role in PACKAGES:
        source=next(step for step in steps if step["id"]=="materialize-"+role)
        reopened=next(step for step in steps if step["id"]=="readers-"+role)
        assert source["request"]["method"]=="nativeMaterializePortable" and "path" not in source["request"]
        assert reopened["portableMaterialization"]=={"step":source["id"],"bytes":transfers(PACKAGES)[role]}
    independent=d21_acceptance_definitions(trial,instrument_policy=_instrument_policy())
    checks=next(item["specification"]["checks"] for item in independent
                if item["specification"]["metric"]=="D21/materialized_closure")
    assert any(item.get("truth")=="/D21PortableTransfers/visual" for item in checks)
    altered=deepcopy(request)
    altered["experiments"]["candidate"]["steps"].pop(next(i for i,step in enumerate(steps) if step["id"]=="materialize-theme"))
    with pytest.raises(OwnedFault,match="exact frozen portable packages"):
        verify_d21_frozen_route(altered,trial["truth"],row,budget)


def test_d21_plan_links_physical_package_pins_to_both_cpu_cases():
    from asterion.owned.d21_portable_trials import validate_d21_plan
    package = d21_package_trial(pins=pins(PACKAGES), essential_omissions={"visual": "d" * 64},transfers=transfers(PACKAGES))
    _, package_row, _ = _frozen_case(package)
    _, clipped_row, _ = _frozen_case(clipped(transfers=transfers(PACKAGES)))
    _, default_row, _ = _frozen_case(clipped(pins=pins(["visual"]), knowledge=None, pixel=None,transfers=transfers(["visual"])))
    validate_d21_plan([package_row, clipped_row, default_row])
    with pytest.raises(OwnedFault, match="separate package, clipped CPU and unclipped CPU"):
        validate_d21_plan([package_row, clipped_row])
    unrelated = deepcopy(package_row)
    unrelated["d21Case"]["portablePins"]["style"]["closureDigest"] = "f" * 64
    with pytest.raises(OwnedFault, match="same enrolled producer"):
        validate_d21_plan([unrelated, clipped_row, default_row])
    unrelated = deepcopy(default_row)
    unrelated["d21Case"]["portableTransfers"]["visual"]["sha256"] = "e" * 64
    with pytest.raises(OwnedFault, match="same enrolled producer"):
        validate_d21_plan([package_row, clipped_row, unrelated])
