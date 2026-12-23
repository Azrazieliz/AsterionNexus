"""Future ordinary E04 + independently authored K06 and original enrolment.

The independent original package must export each actual PNG resource from
the signed observation object's ordinary payload, with capture={root,
captureLineage,clock,sha256}. No test fallback constructs that evidence from
the candidate. Run only with explicit later qualification authorization.
"""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, NativeHandle, Offer, OwnedFault
from asterion.owned.conventional_observation import observe_outputs
from asterion.owned.full_product_validation import ObservedProduct
from asterion.owned.native_backend import SessionBackend
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_finite_concurrent_qualification import (
    BIND, LIVE, METRIC, OUTPUT, compile_concurrent, frame_projection, measurement_input,
    observe, seal, validate_host, validate_request,
)
from asterion.owned.wp04_instrument_enrollment import bind_wp04_instruments


def test_future_ordinary_concurrent_e04_replays_each_original_and_untouched_signed_playback():
    path = os.environ.get("ASTERION_WP04_G06_FINITE_CONCURRENT_ENROLLMENT")
    if not path:
        raise OwnedFault("unacquired_acceptance_case", "Enroll the actual independently owned finite Motion laws, ordinary E04 and untouched signed playback originals.")
    case = json.loads(Path(path).read_text(encoding="utf-8"))
    assert case["schema"] == "asterion.wp04.g06-concurrent-finite-enrollment/1"
    grants = frozenset(case["phaseGrants"])
    assert {"product_execution", "private_fixture_construction", "independent_evaluation"} <= grants
    library = NativeLibrary(case["nativeLibrary"])
    budget = Budget(**case["observationBudget"])
    compiled = compile_concurrent(**case["recipe"])
    frozen, evaluator = case["files"], case["instrumentFile"]
    assert set(frozen) == set(compiled["request"][BIND]["sources"])
    assert len({row["namespace"] for row in [*frozen.values(), evaluator]}) == len(frozen)+1
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"], prefix="private-concurrent-g06-") as directory, library.open(
            evaluator["path"], **{**evaluator["openOptions"], "revision": evaluator["revision"], "edit": False}) as independent:
        scratch = Path(directory)
        producer = frozen["producer"]
        target = scratch/"ordinary-E04.asterion"
        assert producer["opening"].get("edit") is True and not producer["opening"].get("dependencies")
        shutil.copyfile(producer["path"], target)
        files = {role: ExperimentFile(Path(f["path"]), f["namespace"], f["revision"], f["profile"], f["opening"])
                 for role, f in frozen.items() if role != "producer"}
        dependencies = [{"path": f["path"], "revision": f["revision"]} for role, f in frozen.items() if role.startswith("motion-") or role=="conformance"]
        files["producer"] = ExperimentFile(target, producer["namespace"], producer["revision"], "E04",
            {**producer["opening"], "dependencies": dependencies}, writable_root=scratch, allowed_effects=frozenset({"clipAttach"}))
        backend = SessionBackend(independent, expected_namespace=evaluator["namespace"], expected_revision=evaluator["revision"])
        offers = tuple(Offer(**{**row, "input_roles": tuple(row["input_roles"]), "output_roles": tuple(row["output_roles"]),
            "effects": frozenset(row.get("effects", ()))}) for row in evaluator["offers"])
        handle = NativeHandle(**evaluator["profileHandle"])
        context = backend.context(pins={evaluator["namespace"]: evaluator["revision"]}, handles=(handle,), offers=offers,
                                  grants=grants, budget=budget)
        instruments = bind_wp04_instruments(compiled, context, handle, path=evaluator["path"], trust=evaluator["openOptions"],
            candidates={(f.namespace, f.revision) for f in files.values()}, budget=budget, read_bytes=evaluator["independentReadBytes"])
        row, task = seal(compiled, **case["allocation"], instruments=instruments, budget=budget)
        req = task["request"]
        binding = validate_request(req, row, task["truth"])
        with NativeExperimentSession(library, files, primary="producer", grant=ExperimentGrant(**case["experimentGrant"]),
                                      budget=budget, phase_grants=grants, capture_root=scratch) as runner:
            validate_host(runner, binding)
            with runner.run(req["experiments"]["candidate"]) as actual, observe_outputs(
                    actual, req["outputObservations"]["candidate"], budget, scratch_root=scratch,
                    frame_projection=frame_projection(binding, budget)) as decoded:
                summary = observe(actual.native_state, decoded.records, budget, binding)
                product = ObservedProduct(actual.profile, actual.native_state, actual.outputs, actual.receipts, {OUTPUT: summary})
                scoped, readback = measurement_input(task, row, product)
                answer = instruments[METRIC].measure(scoped, None, readback, budget)
                assert answer["verdict"] == "true" and answer["receipt"]
                assert summary["trackCount"] == len(binding["tracks"])
                assert all("rgba" not in frame for frame in decoded.records[LIVE]["decoded"]["frames"])

                # Replay hashes/pins and clocks alone must not accept a rendered
                # second track that never moves with the first real track.
                corrupted = deepcopy(decoded.records[LIVE])
                frames = corrupted["decoded"]["frames"]
                still = frames[0]["wp04MarkerMoments"][1]
                for frame in frames[1:]:
                    if "wp04MarkerMoments" in frame:
                        frame["wp04MarkerMoments"][1] = still
                with pytest.raises(OwnedFault, match="marker differs"):
                    observe(actual.native_state, {**decoded.records, LIVE: corrupted}, budget, binding)

                # Valid standard bytes do not conceal loss of an independent
                # editable knot clock or substitution of the original lineage.
                forged = deepcopy(actual.native_state)
                result = forged["steps"]["playback"]["result"]["result"]
                construction, = (r["payload"] for r in result["objects"] if r["id"] == result["construction"])
                from asterion.owned.conformance import rational
                channels = construction["scene"]["timeline"]["channels"]
                first = tuple(map(rational, channels[0]["times"]))
                secondary = next(lane for lane in channels[1:] if tuple(map(rational, lane["times"])) != first)
                secondary["times"] = channels[0]["times"]
                with pytest.raises(OwnedFault, match="preserve each exact independent"):
                    observe(forged, decoded.records, budget, binding)
                forged = deepcopy(actual.native_state)
                capture = forged["steps"]["original-0"]["result"]["records"][0]["payload"]["capture"]
                capture["clock"] = {"numerator": 1, "denominator": 1}
                with pytest.raises(OwnedFault, match="lineage and clock"):
                    observe(forged, decoded.records, budget, binding)
