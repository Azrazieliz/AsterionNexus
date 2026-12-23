"""Factories and authenticated observations of the two live D18 cache arms.

Call the admission route while each independently authorized E09 head is
actually current. It runs the existing bounded ordinary G06 producer, never
promotes, rolls back, fabricates Task Journal rows, or warms a private fork.
"""
from __future__ import annotations

from pathlib import Path
from time import monotonic

from .contracts import OwnedFault, digest
from .d18_projector_native import OPERATION
from .ownership import MemoryOwner
from .wp04_g06_native_task import _controller, run_one

KEY = "D18CacheEnrollment"
SCHEMA = "asterion.d18-live-cache-enrollment/1"
PHASES = ("promotion", "rollback")
FIELDS = {"task", "stage", "receiptDigest", "consumerNamespace", "consumerRevision", "projectorManifestChunk",
          "cacheKey", "targetKey", "ownerFileKey", "operandsDigest", "workload"}


def fail(message):
    raise OwnedFault("incomplete_d18_cache_enrollment", message)


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def _id(value):
    return isinstance(value, str) and 1 <= len(value) <= 160 and all(
        char in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._:-" for char in value)


def _workload(spec):
    entry = spec.get("entry", {})
    authored = spec.get("request", {})
    source = authored.get("affineProjectorSource", {})
    controls = authored.get("nativeDynamics", {}).get("affineProjectorConstraints", {})
    if (spec.get("continuation_protocol") != "asterion.continuation/1"
            or not entry.get("operation", "").startswith("produce/spatial-render-task/")
            or not isinstance(source, dict) or not source.get("lease")
            or controls.get("schema") != "asterion.spatial-hard-affine-contact-projection/1"):
        fail("D18 must enroll the actual ordinary E04 hard-affine spatial task")
    original = {key: value for key, value in authored.items() if key not in {"revision", "affineProjectorSource"}}
    return digest({"operation": entry["operation"], "inputs": original, "seed": spec.get("streams")})


def _uses(dependencies, *, projector, source, receiver, manifest):
    if not isinstance(dependencies, list):
        fail("D18 journal stage lacks actual native dependency receipts")
    for row in dependencies:
        if not isinstance(row, dict):
            fail("D18 journal stage has a malformed native dependency receipt")
        if (row.get("namespace"), row.get("revision"), row.get("caller"), row.get("consumerRevision")) != (
                projector, source, *receiver):
            continue
        if row.get("operation") != OPERATION or row.get("leaseOperation") != "invoke":
            continue
        head = row.get("liveProjectionHead", {})
        if (not isinstance(head, dict) or head.get("protocol") != "asterion.native-active-projection-head/1"
                or head.get("revision") != source or head.get("manifestChunk") != manifest
                or head.get("observedDuringOrdinaryLease") is not True or not _pin(head.get("ownerFileKey"))):
            continue
        memo = head.get("retainedProjection")
        if (head.get("retainedSymbolicResult") is True and isinstance(memo, dict)
                and set(memo) == {"cacheKey", "targetKey", "operandsDigest"} and all(_pin(value) for value in memo.values())):
            yield {"ownerFileKey": head["ownerFileKey"], **memo}


def enroll_current_arm(session, role, *, cold, warm, controller, projector, source, manifest):
    """Run cold and warm ordinary spatial jobs against one exact active head.

    Owner publication and rollback remain separate authorized operations.
    Freeze the returned task/stage references for later independent G12.
    """
    if ("d18_live_projection_enrollment" not in session.phase_grants or role != session.primary
            or set(session.files) != {role} or session.files[role].profile != "E04"
            or not all(_pin(pin) for pin in (source, manifest))):
        fail("D18 warm enrollment requires its own authorized exact ordinary E04 product work")
    mounted = session.options[role].get("taskRuntime", {})
    journal = _controller(session, role, controller)
    active = mounted.get("activeProjectionSource", {})
    file = active.get("file")
    if (mounted.get("activeProjectionCache") is not True or mounted.get("journal") != str(journal)
            or active.get("namespace") != projector or not isinstance(file, str)
            or not any(isinstance(pin, dict) and pin.get("path") == file and pin.get("revision") == source
                       for pin in session.options[role].get("dependencies", ()))):
        fail("This ordinary E04 controller is not the exact host-mounted shared Task Journal and current E09 path")
    workload = _workload(cold)
    receiver = (session.files[role].namespace, session.files[role].revision)
    if _workload(warm) != workload or cold.get("id") == warm.get("id"):
        fail("D18 warm enrollment must repeat the same authored work in a distinct ordinary task")
    for spec in (cold, warm):
        selected = spec["request"]["affineProjectorSource"]
        if ((selected.get("namespace"), selected.get("revision")) != (projector, source)
                or (spec["entry"].get("namespace"), spec["entry"].get("revision")) != receiver
                or not any(isinstance(pin, dict) and (pin.get("namespace"), pin.get("revision"), pin.get("manifest"))
                           == (projector, source, manifest) for pin in spec.get("pins", ()))):
            fail("D18 enrollment changed captured source, physical invocation contract, or the real E04 owner")
    # Two runs each consume at most one start and terminal state plus
    # run/state/receipt per admitted stage, and the bounded single recovery.
    if 2 * (3 * controller["maximumActivations"] + 8) > session.grant.maximum_steps:
        fail("The two actual G06 enrollment jobs exceed the independently granted native operation ceiling")
    deadline = monotonic() + session.grant.wall_seconds
    with MemoryOwner(session.budget) as retained:
        first = run_one(session, role, cold, controller, deadline, retained, mode="reopened", d18_dependencies=True)
        if not 0 < first["mechanicalReopenStage"] < first["stage"]:
            fail("D18 cold source did not cross its actual authenticated mechanical reopen boundary")
    with MemoryOwner(session.budget) as retained:
        result = run_one(session, role, warm, controller, deadline, retained, mode="reopened", d18_dependencies=True)
        if not 0 < result["mechanicalReopenStage"] < result["stage"]:
            fail("D18 warm source did not cross its actual authenticated mechanical reopen boundary")
        for stage in result["d18ActualDependencyStages"]:
            for memo in _uses(stage["dependencies"], projector=projector, source=source, receiver=receiver, manifest=manifest):
                return {"task": warm["id"], "stage": stage["stage"], "receiptDigest": stage["receiptDigest"],
                        "consumerNamespace": receiver[0], "consumerRevision": receiver[1],
                        "projectorManifestChunk": manifest, "workload": workload, **memo}
    fail("The ordinary projected workload never physically reopened an actual warm native row")


def binding(value):
    if (not isinstance(value, dict) or set(value) != {"schema", "receiptBinding", "specificationBinding", *PHASES}
            or value["schema"] != SCHEMA or not all(_id(value[key]) for key in ("receiptBinding", "specificationBinding"))
            or value["receiptBinding"] == value["specificationBinding"]):
        fail("G12 requires both exact current-head ordinary cache enrollments")
    for arm in PHASES:
        row = value[arm]
        if (not isinstance(row, dict) or set(row) != FIELDS or not _id(row["task"])
                or not _id(row["consumerNamespace"]) or type(row["stage"]) is not int or row["stage"] <= 0
                or any(not _pin(row[key]) for key in FIELDS - {"task", "stage", "consumerNamespace"})):
            fail("D18 requires a frozen actual native warm task, stage and cache key per authorized head")
    old, new = (value[arm] for arm in PHASES)
    if (any(old[key] != new[key] for key in ("ownerFileKey", "consumerNamespace", "workload", "operandsDigest"))
            or any(old[key] == new[key] for key in ("task", "receiptDigest", "cacheKey", "targetKey", "projectorManifestChunk"))):
        fail("D18 former and repaired warm receipts must exercise the same original operands and owner under two exact heads")
    return value


def receipt_steps(role, enrolled):
    result = []
    for phase in PHASES:
        result.extend([
            {"id": f"d18-{phase}-warm-specification", "kind": "request", "file": role,
             "request": {"method": "nativeTask", "operation": "specification", "hostBinding": enrolled["specificationBinding"],
                         "task": enrolled[phase]["task"]}},
            {"id": f"d18-{phase}-warm-receipt", "kind": "request", "file": role,
             "request": {"method": "nativeTask", "operation": "receipt", "hostBinding": enrolled["receiptBinding"],
                         "task": enrolled[phase]["task"], "stage": enrolled[phase]["stage"]}},
        ])
    return result


def admit(host, role, enrolled):
    options = host.options[role].get("taskRuntime", {})
    journal = options.get("journal")
    if not isinstance(journal, str) or Path(journal).resolve(strict=True) != Path(journal):
        fail("G12 needs the exact actual physical native Task Journal")
    for operation in ("receipt", "specification"):
        chosen = host.files[role].operation_capabilities.get(enrolled[operation + "Binding"])
        if (chosen is None or chosen.mutates or (chosen.method, chosen.operation) != ("nativeTask", operation)
                or chosen.bindings.get("/journal") != journal):
            fail("G12 must independently read the actual same physical native Task Journal, not a copied row or fixture")


def observe(native, cutover, enrolled, transitions, budget):
    role = cutover["role"]
    expected = {"promotion": cutover["baseline"], "rollback": cutover["candidate"]}
    steps = receipt_steps(role, enrolled)
    for position, phase in enumerate(PHASES):
        budget.charge(work=64)
        before = enrolled[phase]
        spec_step, step = steps[2 * position:2 * position + 2]
        opened = native.get("steps", {}).get(spec_step["id"], {})
        spec, spec_dispatch = opened.get("result", {}), opened.get("observation", {})
        if (not isinstance(spec, dict) or spec.get("id") != before["task"] or _workload(spec) != before["workload"]
                or (spec.get("entry", {}).get("namespace"), spec.get("entry", {}).get("revision"))
                   != (before["consumerNamespace"], before["consumerRevision"])
                or (spec["request"]["affineProjectorSource"].get("namespace"),
                    spec["request"]["affineProjectorSource"].get("revision")) != (cutover["namespace"], expected[phase])
                or not any(isinstance(pin, dict) and (pin.get("namespace"), pin.get("revision"), pin.get("manifest"))
                           == (cutover["namespace"], expected[phase], before["projectorManifestChunk"]) for pin in spec.get("pins", ()))
                or spec_dispatch.get("actualNativeDispatch") is not True
                or spec_dispatch.get("nativeRequestMethod") != "nativeTask" or spec_dispatch.get("nativeOperation") != "specification"
                or spec_dispatch.get("hostBinding") != enrolled["specificationBinding"]
                or spec_dispatch.get("requestDigest") != digest(spec_step["request"]) or spec_dispatch.get("resultDigest") != digest(spec)):
            fail("D18 cache evidence escaped the ordinary authenticated captured native G06 specification")
        slot = native.get("steps", {}).get(step["id"], {})
        row, dispatch = slot.get("result", {}), slot.get("observation", {})
        actual = row.get("receipt", {}).get("actual", {})
        if (not isinstance(actual, dict) or dispatch.get("actualNativeDispatch") is not True
                or dispatch.get("nativeRequestMethod") != "nativeTask" or dispatch.get("nativeOperation") != "receipt"
                or dispatch.get("hostBinding") != enrolled["receiptBinding"]
                or dispatch.get("requestDigest") != digest(step["request"]) or dispatch.get("resultDigest") != digest(row)
                or row.get("historical") is not True or row.get("task") != before["task"] or row.get("stage") != before["stage"]
                or row.get("receiptDigest") != before["receiptDigest"]
                or (actual.get("namespace"), actual.get("revision")) != (before["consumerNamespace"], before["consumerRevision"])):
            fail("D18 did not reopen the independently frozen actual warm E04 task stage")
        uses = _uses(actual.get("dependencies"), projector=cutover["namespace"], source=expected[phase],
                     receiver=(before["consumerNamespace"], before["consumerRevision"]), manifest=before["projectorManifestChunk"])
        match = {key: before[key] for key in ("cacheKey", "targetKey", "ownerFileKey", "operandsDigest")}
        transition = transitions.get(phase, {})
        if (not any(use == match for use in uses) or transition.get("scope", {}).get("ownerFileKey") != before["ownerFileKey"]
                or not any(row.get("key") == before["cacheKey"] and row.get("target") == before["targetKey"]
                           and row.get("historicalObservationRetained") is True for row in transition.get("affected", ()))):
            fail("D18 physical removal is not of the genuinely warmed projected result from the frozen ordinary predecessor")
    return True
