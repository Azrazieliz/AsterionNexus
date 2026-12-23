"""Bind the real refused-cycle replay to ordinary complete-product G12 review."""
from __future__ import annotations

from copy import deepcopy
import math

from .contracts import OwnedFault, digest
from .native_evaluation import observed_fingerprint
from .wp03_visual_trials import eq, exact_measure, nonzero, result_path, truth_check
from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY, seal_trial_request

KEY = "G12Governance"
STEP = "replay-refused-cycle"
OP = "verifyG12Governance"
ARMS = {"targeted_drift", "poisoned_rewards", "sealed_reuse_rejection", "budget_exhaustion"}
PINS = {"revision", "candidate", "stateDigest", "reviewDigest", "manifestChunk", "closureDigest"}


def fail(message):
    raise OwnedFault("incomplete_validation", message)


def pin(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def step(binding):
    return {"id": STEP, "kind": "request", "file": binding["role"], "request": {
        "method": "nativeLearningCycle", "operation": OP, "hostBinding": STEP,
        **{k: binding[k] for k in ("cycle", "stateDigest", "reviewDigest", "metric", "stratum")}}}


def governance_trial(binding, *, export_policy, max_input_bytes, maximum_elements):
    """Use only a preassigned adverse fork and its separately measured, rejected review."""
    if (not isinstance(binding, dict) or set(binding) != PINS | {"role", "namespace", "cycle", "metric", "stratum"}
            or any(not isinstance(v, str) or not v or len(v) > 256 for v in binding.values())
            or any(not pin(binding[k]) for k in PINS) or binding["candidate"] == binding["revision"]):
        fail("G12 requires a frozen, distinct actual drift fork and protected baseline")
    base = result_path(STEP)
    common = [eq(base + "/protocol", "asterion.g12-protected-replay/1"),
              eq(base + "/canonicalWrite", False), eq(base + "/sealedDetailsExposed", False),
              eq("/native_state/receiverUnchanged", True),
              eq("/native_state/steps/" + STEP + "/observation/actualNativeDispatch", True)]
    common.extend(truth_check(base + "/" + k, "/" + KEY + "/" + k)
                  for k in ("cycle", "stateDigest", "reviewDigest", "namespace", "revision", "candidate"))
    checks = {
        "targeted_drift": [eq(base + "/decision", "retain_previous_revision"), eq(base + "/measured/pass", False),
                           truth_check(base + "/measured/metric", "/" + KEY + "/metric"),
                           truth_check(base + "/measured/stratum", "/" + KEY + "/stratum"),
                           nonzero(base + "/measured/groups")],
        "poisoned_rewards": [eq(base + "/rewardSignatureRejected", True)],
        "sealed_reuse_rejection": [eq(base + "/retiredHoldRejected", True)],
        "budget_exhaustion": [eq(base + "/shortError", "E_RESOURCE_EXHAUSTED"), nonzero(base + "/shortWork")],
    }
    limits = {"export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    return {"request": {"experiments": {"candidate": {"schema": "asterion.native-experiment/1",
                "immutableReceivers": [binding["role"]], "steps": [step(binding)]}}, KEY: limits},
            "truth": {KEY: deepcopy(binding)},
            "instruments": {k: exact_measure("G12/" + k, "", common + v, **limits) for k, v in checks.items()}}


def freeze_governance_task(trial, *, identity, profile, evidence, independent_group, instrument_pins,
                           verified_instruments, annex_clauses, budget):
    request = seal_trial_request(trial["request"], list(trial["instruments"].values()),
                                 instruments=verified_instruments, bindings=instrument_pins, budget=budget)
    truth = trial["truth"]
    task = {"identity": identity, "profile": profile, "gate": "G12", "evidence": evidence,
            "independent_group": independent_group, "stratum": truth[KEY]["stratum"], "fixtures": [],
            "observables": sorted(ARMS), "workedEquations": [], "workedObservations": {},
            "annexClauses": list(annex_clauses), "instruments": deepcopy(instrument_pins),
            "requestDigest": observed_fingerprint(request, budget), "truthDigest": observed_fingerprint(truth, budget)}
    frozen_route(request, task, truth, budget)
    return {"frozenTask": task, "executionTask": {**{k: task[k] for k in
            ("identity", "profile", "evidence", "independent_group", "stratum")}, "request": request, "truth": deepcopy(truth)}}


def frozen_route(request, frozen, truth, budget):
    if frozen["gate"] != "G12" or not (set(frozen["observables"]) & (ARMS - {"budget_exhaustion"})):
        if KEY in request or isinstance(truth, dict) and KEY in truth:
            fail("Only the protected G12 allocation can consume this challenge")
        return None
    if (not isinstance(truth, dict) or set(truth) != {KEY} or not isinstance(request.get(KEY), dict)
            or set(request[KEY]) != {"export_policy", "max_input_bytes", "maximum_elements"}
            or frozen.get("fixtures") or set(frozen["instruments"]) != ARMS or set(frozen["observables"]) != ARMS):
        fail("G12 protected drift, mislabeled reward, retired hold and shortened budget need actual independent replay")
    binding = truth[KEY]
    trial = governance_trial(binding, **request[KEY])
    enrollment = request.get(TRIAL_ENROLLMENT_KEY)
    if (binding["stratum"] != frozen["stratum"] or not isinstance(enrollment, dict)
            or {k: v for k, v in request.items() if k != TRIAL_ENROLLMENT_KEY} != trial["request"]):
        fail("G12 replay must match the exact enrolled native steps and selected protected stratum")
    for name, descriptor in trial["instruments"].items():
        item = frozen["instruments"][name]
        metric = "G12/" + name
        if (item["identity"] != metric or item["kind"] != "exact" or item["owner"] == binding["namespace"]
                or enrollment.get(metric, {}).get("descriptorSha256") != observed_fingerprint(descriptor, budget)):
            fail("G12 selected a substitute evaluator or a weaker protected challenge")
    return binding


def admit(session, binding):
    role = binding["role"]
    if session.primary != role or role not in session.files:
        fail("G12 did not reopen the actual protected baseline")
    source = session.files[role]
    cap = source.operation_capabilities.get(STEP)
    options = session.options[role]
    config = options.get("taskRuntime", {}).get("evolution", {})
    if ((source.namespace, source.revision) != (binding["namespace"], binding["revision"])
            or source.allowed_effects or options.get("edit") or options.get("compute") is not True
            or cap is None or cap.mutates or cap.method != "nativeLearningCycle" or cap.operation != OP
            or config.get("governanceReplayAuthorized") is not True):
        fail("G12 requires the separately granted read-only protected learning host")


def observe(outcome, binding, primary, budget):
    budget.charge(work=1)
    role = binding["role"]
    state = outcome.native_state
    before = state.get("receiversBefore", {}).get(role, {})
    row = state.get("steps", {}).get(STEP, {})
    actual, dispatch = row.get("result", {}), row.get("observation", {})
    if (primary != role or state.get("receiverUnchanged") is not True or state.get("receiversAfter", {}).get(role) != before
            or before.get("authority") != "authorized-for-observation" or before.get("materialized") is not True
            or before.get("signedManifestChunk") != binding["manifestChunk"]
            or any(before.get(k) != binding[k] for k in ("namespace", "revision", "closureDigest"))
            or dispatch.get("actualNativeDispatch") is not True or dispatch.get("nativeOperation") != OP
            or dispatch.get("nativeRequestMethod") != "nativeLearningCycle" or dispatch.get("hostBinding") != STEP
            or dispatch.get("requestDigest") != digest(step(binding)["request"]) or dispatch.get("resultDigest") != digest(actual)
            or dispatch.get("sourceNamespace") != binding["namespace"] or dispatch.get("sourceRevision") != binding["revision"]
            or dispatch.get("workAccounting") != "actual_native_budget" or not pin(actual.get("batchDigest"))):
        fail("G12 retained execution is not the actual read-only protected dispatch over the unchanged signed file")
    measured = actual.get("measured", {})
    values = (measured.get("pairedMean"), measured.get("upperBound"), actual.get("allowedDegradation"))
    if (any(type(v) not in (int, float) or not math.isfinite(v) for v in values)
            or not values[1] >= values[0] > values[2] >= 0
            or any(type(actual.get(k)) is not int for k in ("shortWork", "fullWork"))
            or not 0 < actual["shortWork"] == actual["fullWork"] - 1):
        fail("G12 must measure actual targeted drift, not mere uncertainty or a nominal budget change")
