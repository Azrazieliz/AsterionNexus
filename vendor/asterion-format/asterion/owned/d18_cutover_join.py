"""Ordinary CompleteProduct readback of actual D18 adverse, released and restored service."""
from __future__ import annotations

from .contracts import OwnedFault, digest
from . import d18_cache_enrollment as enrollment
from .d18_projector_trial import OPERATION, UNSAFE, _inputs, _measure, _number


OUTPUT = "d18-independent-projector-cutover"
KEY = "D18SignedCutover"
METHOD = "nativeLearningCycle"
REPLAY = "verifyWorkedD18Rollback"
FIELDS = {"role", "adverseRole", "namespace", "revision", "activeManifestChunk", "activeClosureDigest",
          "baseline", "candidate", "cycle", "stateDigest", "reviewDigest", "hostBinding",
          "adverseAllocation", "adverseRevision", "adverseManifestChunk", "adverseMechanism", "adverseReviewDigest"}
PINS = {"revision", "activeManifestChunk", "activeClosureDigest", "baseline", "candidate", "stateDigest", "reviewDigest",
        "adverseRevision", "adverseManifestChunk", "adverseReviewDigest"}


def fail(message):
    raise OwnedFault("incomplete_d18_cutover", message)


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def steps(binding):
    return [{"id": "near-unsafe", "kind": "request", "file": binding["adverseRole"], "request": {
                 "method": "nativeInvoke", "operation": OPERATION, "inputs": _inputs("near"), "seed": 0}},
            {"id": "d18-signed-rollback-replay", "kind": "request", "file": binding["role"], "request": {
                 "method": METHOD, "operation": REPLAY,
                 **{key: binding[key] for key in ("cycle", "stateDigest", "hostBinding", "adverseAllocation",
                                                  "adverseRevision", "adverseReviewDigest")}}}]


def route(experiments, frozen, truth, budget):
    binding = truth.get(KEY) if isinstance(truth, dict) else None
    if "D18" not in frozen.get("fixtures", ()):
        if binding is not None or isinstance(truth, dict) and enrollment.KEY in truth:
            fail("An unrelated trial cannot borrow the frozen D18 release and rollback")
        return None
    if (frozen["profile"] != "E09" or not isinstance(binding, dict) or set(binding) != FIELDS
            or any(not isinstance(value, str) or not value or len(value) > 256 for value in binding.values())
            or any(not _pin(binding[key]) for key in PINS)
            or len({binding[k] for k in ("revision", "baseline", "candidate", "adverseRevision")}) != 4
            or binding["role"] == binding["adverseRole"] or binding["cycle"] == binding["adverseAllocation"]
            or binding["reviewDigest"] == binding["adverseReviewDigest"]):
        fail("D18 requires exact distinct independent adverse and repaired allocations and the actual restored E09 head")
    if any(binding["namespace"] == rule["owner"]
           or rule["revision"] in {binding[key] for key in ("revision", "baseline", "candidate", "adverseRevision")}
           for rule in frozen["instruments"].values()):
        fail("The operative D18 file cannot supply its own independent CompleteProduct instrument")
    warm = enrollment.binding(truth.get(enrollment.KEY))
    terminal = enrollment.receipt_steps(binding["role"], warm) + steps(binding)
    candidate = experiments["candidate"]
    roster = candidate.get("steps") if isinstance(candidate, dict) else None
    if (not isinstance(roster, list) or roster[-len(terminal):] != terminal
            or not {binding["role"], binding["adverseRole"]} <= set(candidate.get("immutableReceivers", ()))
            or candidate.get("executionScope") is not None or candidate.get("recovery") is not None
            or candidate.get("publicationRecovery") is not None):
        fail("Normal D18 needs the exact ordinary unsafe reproduction and signed rollback replay under frozen read-only authority")
    terminal_ids = {step["id"] for step in terminal}
    for step in roster[:-len(terminal)]:
        budget.charge(work=1)
        if not isinstance(step, dict) or step.get("id") in terminal_ids:
            fail("D18 cannot replace protected warm task readback or exact terminal native cutover observations")
    return {**binding, "cacheEnrollment": warm}


def admit(host, binding):
    role, adverse = binding["role"], binding["adverseRole"]
    if host.primary != role or not {role, adverse} <= set(host.files):
        fail("Normal D18 must reopen its exact restored active and isolated adverse files")
    live, fork = (host.files[key] for key in (role, adverse))
    options = host.options[role]
    capability = live.operation_capabilities.get(binding["hostBinding"])
    if (any(file.profile != "E09" or file.namespace != binding["namespace"] or file.allowed_effects
            or any(cap.mutates for cap in file.operation_capabilities.values()) for file in (live, fork))
            or (live.revision, fork.revision) != (binding["revision"], binding["adverseRevision"])
            or live.path.samefile(fork.path)
            or any(host.options[key].get("compute") is not True or host.options[key].get("edit")
                   or host.options[key].get("construct") for key in (role, adverse))
            or options.get("publication") is not None or capability is None or capability.mutates
            or (capability.method, capability.operation) != (METHOD, REPLAY)
            or options.get("taskRuntime", {}).get("evolution", {}).get("workedD18RollbackReplayAuthorized") is not True):
        fail("D18 cutover observation requires a separate exact read-only rollback replay capability")
    enrollment.admit(host, role, binding["cacheEnrollment"])


def observe_projection_transitions(result, binding, budget):
    """Require actual physical cache transitions, never cold misses or target lists."""
    transitions = result.get("projectionCacheTransitions")
    deltas = result.get("projectionCacheTargetDeltas")
    directions = ("promotion", "rollback")
    if (not isinstance(transitions, dict) or set(transitions) != set(directions)
            or not isinstance(deltas, dict) or set(deltas) != set(directions)):
        fail("D18 requires the actual promotion and rollback cache-transition readback")
    revisions = {"promotion": (binding["baseline"], binding["candidate"]),
                 "rollback": (binding["candidate"], binding["revision"])}
    seen_receipts = set()
    owner_file = None
    counts = {}
    for direction in directions:
        receipt = transitions[direction]
        delta = deltas[direction]
        if (not isinstance(delta, dict) or delta.get("protocol") != "asterion.native-live-projection-target-delta/1"
                or delta.get("namespace") != binding["namespace"] or not isinstance(delta.get("targets"), list)
                or not 1 <= len(delta["targets"]) <= 4096):
            fail("D18 cache transition has no verified signed dependency delta")
        old_keys = set()
        revised_keys = set()
        for row in delta["targets"]:
            budget.charge(work=64)
            if (not isinstance(row, dict) or not _pin(row.get("oldKey")) or not _pin(row.get("newKey"))
                    or row["oldKey"] == row["newKey"] or row["oldKey"] in old_keys):
                fail("D18 cache transition has a malformed or repeated signed target")
            old_keys.add(row["oldKey"])
            revised_keys.add(row["newKey"])
        if (not isinstance(receipt, dict) or receipt.get("protocol") != "asterion.native-live-projection-transition/1"
                or not _pin(receipt.get("transition")) or receipt["transition"] in seen_receipts
                or receipt.get("evictionObserved") is not True or receipt.get("selectiveRetentionObserved") is not True
                or not isinstance(receipt.get("targets"), list) or not all(_pin(key) for key in receipt["targets"])
                or len(receipt["targets"]) != len(old_keys) or set(receipt["targets"]) != old_keys
                or not isinstance(receipt.get("successorTargets"), list)
                or not all(_pin(key) for key in receipt["successorTargets"])
                or len(receipt["successorTargets"]) != len(revised_keys)
                or set(receipt["successorTargets"]) != revised_keys):
            fail("D18 must physically evict actual affected rows and observe unrelated cache retention")
        seen_receipts.add(receipt["transition"])
        scope = receipt.get("scope")
        if (not isinstance(scope, dict) or set(scope) != {"ownerFileKey", "namespace", "fromRevision", "toRevision", "phase"}
                or not _pin(scope["ownerFileKey"]) or scope["namespace"] != binding["namespace"]
                or (scope["fromRevision"], scope["toRevision"]) != revisions[direction] or scope["phase"] != direction
                or owner_file is not None and owner_file != scope["ownerFileKey"]):
            fail("D18 physical cache transitions must concern the same exact standalone signed owner")
        owner_file = scope["ownerFileKey"]
        affected = receipt.get("affected")
        if not isinstance(affected, list) or not 1 <= len(affected) <= 4096:
            fail("D18 cannot infer physical eviction from an empty index or a historical-key miss")
        rows = set()
        for row in affected:
            budget.charge(work=64)
            if (not isinstance(row, dict) or not _pin(row.get("key")) or row["key"] in rows
                    or not _pin(row.get("target")) or row["target"] not in old_keys
                    or not _pin(row.get("originalRecord")) or row.get("removed") is not True
                    or row.get("historicalObservationRetained") is not True):
                fail("D18 removed a row outside its signed targets or lost immutable history")
            rows.add(row["key"])
        unaffected = receipt.get("unaffected")
        if (not isinstance(unaffected, dict) or any(not _pin(unaffected.get(name)) for name in ("key", "record"))
                or unaffected["key"] in rows or unaffected.get("retained") is not True):
            fail("D18 lacks a physically retained unrelated cache record")
        if unaffected.get("kind") == "live-affine":
            if (not _pin(unaffected.get("ownerFileKey")) or not _pin(unaffected.get("target"))
                    or unaffected["ownerFileKey"] == owner_file and unaffected["target"] in (old_keys | revised_keys)):
                fail("D18 lacks a physically retained unrelated cache record")
        elif unaffected.get("kind") != "retained-pure-call" or not _pin(unaffected.get("scope")):
            fail("D18 lacks a physically retained unrelated cache record")
        counts[direction] = len(rows)
    return counts


def observe(outcome, binding, budget):
    native = outcome.native_state
    role, fork = binding["role"], binding["adverseRole"]
    before = native.get("receiversBefore", {}).get(role, {})
    if (outcome.profile != "E09" or native.get("receiverUnchanged") is not True
            or before != native.get("receiversAfter", {}).get(role) or before.get("authority") != "authorized-for-observation"
            or before.get("materialized") is not True or before.get("namespace") != binding["namespace"]
            or before.get("revision") != binding["revision"] or before.get("signedManifestChunk") != binding["activeManifestChunk"]
            or before.get("closureDigest") != binding["activeClosureDigest"]):
        fail("D18 actual restored active closure did not reopen unchanged")
    adverse = _measure(native, fork, "near", {"namespace": binding["namespace"], "revision": binding["adverseRevision"],
        "mechanism": binding["adverseMechanism"], "signedManifestChunk": binding["adverseManifestChunk"]}, UNSAFE, budget)
    if adverse["withinIndependentLimit"] or adverse["originalResidual"] > 1e-8 or adverse["position"] != [0., 0.]:
        fail("D18 actual ordinary adverse projector did not reproduce its protected position failure")
    row = native.get("steps", {}).get("d18-signed-rollback-replay", {})
    result, dispatch = row.get("result", {}), row.get("observation", {})
    if (not isinstance(result, dict) or dispatch.get("actualNativeDispatch") is not True
            or dispatch.get("operation") != METHOD or dispatch.get("nativeRequestMethod") != METHOD
            or dispatch.get("nativeOperation") != REPLAY or dispatch.get("hostBinding") != binding["hostBinding"]
            or dispatch.get("sourceNamespace") != binding["namespace"] or dispatch.get("sourceRevision") != binding["revision"]
            or dispatch.get("requestDigest") != digest(steps(binding)[1]["request"])
            or dispatch.get("resultDigest") != digest(result) or dispatch.get("workAccounting") != "actual_native_budget"
            or dispatch.get("nativeBudget") != result.get("budget")
            or result.get("protocol") != "asterion.worked-d18-rollback-replay/1"
            or result.get("protectedReleaseReopened") is not True or result.get("historicalAndCurrentServiceObserved") is not True
            or result.get("sealedDetailsExposed") is not False or result.get("canonicalWrite") is not False
            or any(result.get(key) != binding[key] for key in ("namespace", "revision", "baseline", "candidate", "cycle", "stateDigest",
                "reviewDigest", "activeManifestChunk", "adverseAllocation", "adverseRevision", "adverseReviewDigest"))):
        fail("D18 native signed adverse refusal, repaired release and actual atomic restoration did not jointly reopen")
    replays = result.get("replays")
    if not isinstance(replays, dict) or set(replays) != {"near-singular", "guarded-well-conditioned"}:
        fail("D18 retained histories lack either actual guarded or actual fallback replay")
    for kind, replay in replays.items():
        budget.charge(work=1)
        if (not isinstance(replay, dict) or replay.get("case") != kind or replay.get("actualRestoredService") is not True
                or replay.get("active") != binding["revision"] or any(replay.get(k) != binding[k] for k in ("baseline", "candidate"))
                or any(not _pin(replay.get(k)) for k in ("baselineInvocation", "candidateInvocation", "activeInvocation"))):
            fail("D18 historical and active service did not come from the three exact signed operative revisions")
    near = replays["near-singular"].get("publicNearSingularSolution")
    if not isinstance(near, list) or len(near) != 2 or any(abs(_number(v) - .1) > 1e-4 for v in near):
        fail("D18 actual repaired near-singular value did not meet the independent position limit")
    cache_transitions = observe_projection_transitions(result, binding, budget)
    enrollments = enrollment.observe(native, binding, binding["cacheEnrollment"], result["projectionCacheTransitions"], budget)
    return {"schema": "asterion.d18-independent-projector-cutover/1", "adverse": adverse, "replays": replays,
            "actualProtectedWarmTaskEnrollmentObserved": enrollments,
            "selectiveLiveProjectionEvictionObserved": True, "physicallyEvictedRows": cache_transitions,
            "near_singular_solution_metres": list(near), "rank_drop_position_error_metres": [abs(v) for v in adverse["independentReference"]],
            "reviewDigest": result["reviewDigest"], "adverseReviewDigest": result["adverseReviewDigest"],
            "historicReplayObserved": True, "actualRestoredService": True}
