"""Matched old/new ordinary D18 regressions on the same existing workload."""
from __future__ import annotations

from .contracts import OwnedFault, digest


AFFECTED = {"contact", "portable", "loop", "appearance"}
BASELINES = "D18MatchedBaselineRows"
ARM = "D18ImpactArm"


def fail(message):
    raise OwnedFault("incomplete_d18_paired_impact", message)


def baselines(truth, frozen, known, candidates, roles):
    rows = truth.get(BASELINES)
    if (not isinstance(rows, dict) or set(rows) != AFFECTED
            or any(not isinstance(value, str) or not value or value not in known for value in rows.values())
            or len(set(rows.values())) != len(AFFECTED) or frozen["identity"] in rows.values()
            or set(rows.values()) & set(candidates.values())):
        fail("Normal D18 needs four distinct independently frozen R_old affected trials paired with its R_new trials")
    for role, identity in rows.items():
        before, after = known[identity], known[candidates[role]]
        gate, instruments = roles[role]
        if (before["gate"] != gate or any(before[k] != after[k] for k in ("profile", "evidence", "independent_group", "stratum"))
                or any(before["instruments"].get(metric, {}).get("kind") != "exact"
                       or before["instruments"].get(metric) != after["instruments"].get(metric)
                       for metric in instruments)):
            fail("D18 old/new trials must use their exact matched original, stratum and existing independent instruments")
    return dict(rows)


def selection(truth, binding, step, appearance_fields):
    arm = truth.get(ARM)
    if binding["role"] not in AFFECTED:
        if arm is not None:
            fail("An unaffected D18 witness cannot be relabelled as a matched affected arm")
        return {}
    if arm not in {"baseline", "candidate"}:
        fail("The independently fixed D18 affected trial must state its real old or repaired arm")
    if step.get("kind") == "g06Task":
        recipe = step.get("recipe", {})
        spec = recipe.get("spec", {})
        authored = spec.get("request", {})
        operation = spec.get("entry", {}).get("operation")
        seed = spec.get("streams")
        stage_shape = {"exportLimit": recipe.get("exportLimit"), "pairedPlayback": recipe.get("paired", False)}
    elif step.get("kind", "request") == "request":
        call = step.get("request", {})
        operation, authored, seed = call.get("operation"), call.get("inputs"), call.get("seed")
        stage_shape = None
    else:
        fail("D18 cannot compare producer arms whose actual authored request is absent")
    if (not isinstance(operation, str) or not operation or not isinstance(authored, dict)
            or not isinstance(authored.get("nativeDynamics"), dict)
            or not isinstance(authored.get("affineProjectorSource"), dict)):
        fail("D18 needs the real same ordinary authored E04 workload; labels and source receipts alone cannot establish matching")
    # These are the only two authority slots expected to change when the
    # projector is replaced. Do not mask the original scene, equations,
    # motion controls, pose, clock, raster, materials or seed configuration.
    inputs = {key: value for key, value in authored.items() if key not in {"revision", "affineProjectorSource"}}
    reference = ({key: binding[key] for key in appearance_fields if key != "artifact"}
                 if binding["role"] == "appearance" else None)
    return {"arm": arm, "workload": digest({"operation": operation, "inputs": inputs, "seed": seed,
                                           "stageShape": stage_shape, "independentReference": reference})}


def matches(cutover, allocation, observations, rows, accepted, failed, roles):
    for role in sorted(AFFECTED & set(accepted)):
        old_id = allocation["baselines"][role]
        new_id = allocation["tasks"][role]
        before, after = observations.get(old_id, {}), observations.get(new_id, {})
        row = rows.get(old_id, {})
        baseline_uses = before.get("actualProjectorUses", ())
        if (before.get("cutover") != cutover or before.get("role") != role or before.get("arm") != "baseline"
                or after.get("arm") != "candidate" or not before.get("workload")
                or before.get("workload") != after.get("workload")
                or before.get("namespace") != after.get("namespace") or row.get("complete") is not True
                or any(row.get("observations", {}).get(metric, {}).get("verdict") != "true" for metric in roles[role][1])
                or not baseline_uses or any((entry.get("namespace"), entry.get("revision")) !=
                                            (allocation["namespace"], allocation["baseline"]) for entry in baseline_uses)):
            failed[role] = "missing_matched_actual_old_and_repaired_affected_gate"
            accepted.pop(role)
            continue
        accepted[role]["pairedBaselineTask"] = old_id
        accepted[role]["matchedOrdinaryWorkload"] = before["workload"]
        accepted[role]["baselineNativeDependencyDigest"] = before["nativeDependencyDigest"]
