"""Require the actual read-only native D17 release witness in ordinary acceptance."""
from __future__ import annotations

import math

from .contracts import OwnedFault, digest


OUTPUT = "d17-independent-released-work"
TRUTH = "D17ReleasedWork"
METHOD = "nativeLearningCycle"
OPERATION = "verifyWorkedD17Reuse"
PROTOCOL = "asterion.worked-d17-reuse/1"
FIELDS = {"role", "namespace", "revision", "manifestChunk", "closureDigest",
          "cycle", "stateDigest", "reviewDigest", "workOperation", "mechanism", "hostBinding"}


def fail(message):
    raise OwnedFault("incomplete_worked_fixture", message)


def pin(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def candidate_step(binding):
    return {"id": "d17-released-work", "kind": "request", "file": binding["role"], "request": {
        "method": METHOD, "operation": OPERATION, "cycle": binding["cycle"],
        "stateDigest": binding["stateDigest"], "hostBinding": binding["hostBinding"],
    }}


def frozen_route(experiments, frozen, truth, budget):
    binding = truth.get(TRUTH) if isinstance(truth, dict) else None
    d17 = "D17" in frozen.get("fixtures", ())
    if not d17:
        if binding is not None:
            fail("An unrelated trial cannot borrow a D17 sealed release witness")
        return None
    if (frozen["profile"] != "E09" or not isinstance(binding, dict) or set(binding) != FIELDS
            or any(not isinstance(value, str) or not value or len(value) > 256 for value in binding.values())
            or any(not pin(binding[key]) for key in ("revision", "manifestChunk", "closureDigest", "stateDigest", "reviewDigest"))):
        fail("Normal D17 acceptance needs an exact independently frozen native E09 release, activity and callable role")
    if any(binding["namespace"] == instrument["owner"] or binding["revision"] == instrument["revision"]
           for instrument in frozen["instruments"].values()):
        fail("The released D17 producer cannot serve as its own CompleteProduct instrument")
    candidate = experiments["candidate"]
    if not isinstance(candidate, dict) or candidate.get("schema") != "asterion.native-experiment/1":
        fail("Normal D17 acceptance requires the actual native experiment")
    steps = candidate.get("steps")
    if (not isinstance(steps, list) or not steps or steps[-1] != candidate_step(binding)
            or binding["role"] not in candidate.get("immutableReceivers", ())
            or candidate.get("executionScope") is not None or candidate.get("recovery") is not None
            or candidate.get("publicationRecovery") is not None):
        fail("An exact capability-bound, immutable native D17 reuse must terminate its ordinary candidate experiment")
    for step in steps[:-1]:
        budget.charge(work=1)
        if not isinstance(step, dict) or (step.get("id") == "d17-released-work"
                or isinstance(step.get("request"), dict) and step["request"].get("method") == METHOD):
            fail("D17 reuse cannot be substituted by another learning action in its acceptance experiment")
    return dict(binding)


def admit(native, binding):
    role = binding["role"]
    if native.primary != role or role not in native.files:
        fail("D17 must reopen the independently frozen released E09 through its actual primary host")
    file = native.files[role]
    capability = file.operation_capabilities.get(binding["hostBinding"])
    options = native.options[role]
    config = options.get("taskRuntime", {}).get("evolution", {})
    if ((file.namespace, file.revision, file.profile) != (binding["namespace"], binding["revision"], "E09")
            or file.allowed_effects or any(cap.mutates for cap in file.operation_capabilities.values())
            or options.get("edit") or options.get("construct")
            or options.get("compute") is not True or capability is None or capability.mutates
            or (capability.method, capability.operation) != (METHOD, OPERATION)
            or not isinstance(config, dict) or config.get("workedD17ReuseAuthorized") is not True):
        fail("D17 host did not supply the separately authorized exact read-only learning-cycle capability")


def observe(outcome, binding, budget):
    budget.charge(work=1)
    role = binding["role"]
    state = outcome.native_state
    source = state.get("files", {}).get(role, {})
    before = state.get("receiversBefore", {}).get(role, {})
    after = state.get("receiversAfter", {}).get(role, {})
    if (outcome.profile != "E09" or source != {"namespace": binding["namespace"], "revision": binding["revision"], "profile": "E09"}
            or before != after or state.get("receiverUnchanged") is not True
            or before.get("authority") != "authorized-for-observation" or before.get("materialized") is not True
            or any(before.get(key) != binding[key] for key in ("namespace", "revision", "closureDigest"))
            or before.get("signedManifestChunk") != binding["manifestChunk"]):
        fail("D17 must independently reopen and preserve the same actual signed released closure")
    step = state.get("steps", {}).get("d17-released-work", {})
    actual = step.get("result", {})
    dispatch = step.get("observation", {})
    if (not isinstance(actual, dict) or dispatch.get("actualNativeDispatch") is not True
            or dispatch.get("operation") != METHOD or dispatch.get("nativeRequestMethod") != METHOD
            or dispatch.get("nativeOperation") != OPERATION or dispatch.get("hostBinding") != binding["hostBinding"]
            or dispatch.get("sourceNamespace") != binding["namespace"] or dispatch.get("sourceRevision") != binding["revision"]
            or dispatch.get("requestDigest") != digest(candidate_step(binding)["request"])
            or dispatch.get("resultDigest") != digest(actual) or dispatch.get("workAccounting") != "actual_native_budget"
            or dispatch.get("nativeBudget") != actual.get("budget")
            or actual.get("protocol") != PROTOCOL or actual.get("performed") is not True
            or actual.get("canonicalWrite") is not False or actual.get("sealedDetailsExposed") is not False
            or actual.get("independentWeightedOptimality") is not True or not pin(actual.get("actualInvocationDigest"))
            or type(actual.get("work")) is not int or actual["work"] <= 0
            or any(actual.get(key) != binding[key] for key in ("namespace", "revision", "manifestChunk", "cycle",
                                                               "stateDigest", "reviewDigest", "mechanism"))
            or actual.get("operation") != binding["workOperation"]):
        fail("D17 actual protected-review readback and released owned invocation do not match the frozen authority")
    sample = actual.get("workedExample")
    expected = {"weighted_contact_solution_metres": (.028, .018), "weighted_change_cost": (.00004,)}
    if not isinstance(sample, dict) or set(sample) != set(expected) | {"worked_multiplier"}:
        fail("D17 independently accepted native cycle did not measure the public worked projection")
    for name, reference in expected.items():
        values = sample[name]
        if (not isinstance(values, list) or len(values) != len(reference)
                or any(type(a) not in (int, float) or not math.isfinite(a) or abs(a - b) > 1e-10
                       for a, b in zip(values, reference))):
            fail("D17 actual worked projection differs from the independent coordinate or weighted cost")
    multiplier = sample["worked_multiplier"]
    if type(multiplier) not in (int, float) or not math.isfinite(multiplier) or abs(multiplier - .008) > 1e-10:
        fail("D17 actual worked multiplier differs from the independent result")
    return {"schema": "asterion.d17-independent-released-work/1",
            "released": {key: actual[key] for key in ("namespace", "revision", "manifestChunk", "reviewDigest",
                "stateDigest", "actualInvocationDigest", "operation", "mechanism", "work")},
            "preserved": True, "independentWeightedOptimality": True,
            **{name: list(sample[name]) for name in expected}, "worked_multiplier": multiplier}
