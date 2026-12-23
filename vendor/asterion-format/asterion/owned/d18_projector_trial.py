"""Ordinary signed D18 adversarial and repaired native projector qualification.

Construction/evaluation code only. Only an independently authorized, later
host may stage the two disposable forks or execute either operator.
"""
from __future__ import annotations

from dataclasses import replace
from fractions import Fraction
import math
import os
from pathlib import Path

from ..store import Fault
from .conformance import NativeIndependentInstrument
from .contracts import OwnedFault, digest
from .d18_projector_native import OPERATION, staged_publication_request
from .full_product_validation import ObservedProduct
from .independent_package import IndependentPackageReader, Limits
from .native_evaluation import NativeEvolutionAuthority, observed_fingerprint, save_evaluation_record
from .native_experiments import ExperimentFile, NativeExperimentSession
from .wp04_d19_rejected_activation import _file_pin
from .wp04_d19_signed_replacement import _signed_export


SCHEMA = "asterion.d18-signed-projector-trial/1"
OUTPUT = "d18-independent-projector"
METRIC = "D18/near-singular-position-fidelity"
REQUIRED_PHASES = {"disposable_candidate_staging", "product_execution", "independent_evaluation"}
STABLE = "rank-aware-row-basis"
FAST = "guarded-schur-cholesky"
UNSAFE = "unprotected-normal-equations"


def fail(message):
    raise OwnedFault("incomplete_d18_projector_trial", message)


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def _number(value):
    if type(value) not in (int, float) or not math.isfinite(value) or abs(value) > 1e6:
        fail("D18 requires a finite bounded actual affine operand")
    return value


def _inputs(mode):
    if mode == "near":
        return {"matrix": [[1.0, -1.0], [1.0, -.99999999]], "rightHand": [0.0, 1e-9], "weightMatrix": None}
    if mode == "well":
        return {"matrix": [[2.0, 0.0], [0.0, 1.0]], "rightHand": [.4, .3], "weightMatrix": None}
    fail("D18 trial cannot silently substitute another coefficient matrix")


def _recipe(arms, modes):
    steps = []
    for mode in modes:
        for arm in arms:
            steps.append({"id": mode + "-" + arm, "kind": "request", "file": arm, "request": {
                "method": "nativeInvoke", "operation": OPERATION, "inputs": _inputs(mode), "seed": 0}})
    return {"schema": "asterion.native-experiment/1", "immutableReceivers": list(arms), "steps": steps}


def _reader(file, budget, read_cap, revision):
    with file.path.open("rb") as source, IndependentPackageReader(source, budget,
            limits=Limits(read_bytes=read_cap, closure_bytes=read_cap), revision=revision,
            trusted_keys=file.options["trustedKeys"], revoked_keys=file.options.get("revokedKeys", ()),
            minimum_epoch=file.options.get("minimumEpochs", {})) as reader:
        return _signed_export(reader, OPERATION, budget, expected_profile="E09")


def _stage(library, predecessor, signed, authoring, stage, variant, maximum, budget, grant):
    request = staged_publication_request(authoring, predecessor.revision, predecessor.path, variant)
    request.update(baseFile=str(predecessor.path), stagingPath=str(stage), maximumCandidateBytes=maximum)
    result = library.stage_candidate(request)
    revision = result.get("revision")
    if (result.get("state") != "private_unpublished_candidate" or result.get("published") is not False
            or result.get("namespace") != predecessor.namespace or result.get("profile") != "E09"
            or not _pin(revision) or revision == predecessor.revision or result.get("candidateFile") != str(stage)
            or result.get("targetPath") != str(predecessor.path)
            or _file_pin(stage, maximum, budget) != (result.get("candidateSha256"), result.get("candidateBytes"))):
        fail("D18 authored native stage must be a distinct private signed fork on the actual stable projector")
    fork = replace(predecessor, path=stage, revision=revision, options={**predecessor.options, "revision": revision})
    native = _reader(fork, budget, grant.read_bytes, revision)
    if (native["parents"] != [signed["revision"]] or native["signedManifestChunk"] != result.get("manifestChunk")
            or any(native[key] != signed[key] for key in ("genesis", "namespace", "mechanism", "contract", "accessPolicySha256"))
            or not native["programPayloadSha256"] or native["programPayloadSha256"] == signed["programPayloadSha256"]):
        fail("D18 staged fork did not preserve stable applicability while replacing the actual signed operative program")
    return fork, native


def _measure(native, arm, mode, signed, expected_branch, budget):
    budget.charge(work=64)
    pin = native["receiversBefore"][arm]
    actual = native["steps"][mode + "-" + arm]
    dispatch = actual["observation"]
    envelope = actual["result"]
    observed = envelope.get("result", {})
    if (native["receiversAfter"][arm] != pin or pin.get("authority") != "authorized-for-observation"
            or pin.get("materialized") is not True or any(pin[key] != signed[key] for key in ("namespace", "revision", "signedManifestChunk"))
            or dispatch.get("actualNativeDispatch") is not True or dispatch.get("nativeRequestMethod") != "nativeInvoke"
            or dispatch.get("nativeOperation") != OPERATION or dispatch.get("sourceNamespace") != signed["namespace"]
            or dispatch.get("sourceRevision") != signed["revision"] or dispatch.get("resultDigest") != digest(envelope)
            or envelope.get("mechanism") != signed["mechanism"] or envelope.get("validatedPure") is not True
            or observed.get("state") != "solved" or observed.get("branch") != expected_branch):
        fail("D18 numerical output was not generated by actual ordinary dispatch of the requested signed projector")
    values = observed.get("solution")
    if not isinstance(values, list) or len(values) != 2:
        fail("D18 actual projector did not emit two finite position coordinates")
    values = [_number(v) for v in values]
    work = _inputs(mode)
    # Exact decimal interpretation of the original worked input. This
    # determinant is deliberately not formed from rounded normal equations.
    a, z = [[Fraction(str(v)) for v in row] for row in work["matrix"]]
    p, q = (Fraction(str(v)) for v in work["rightHand"])
    det = a[0]*z[1] - a[1]*z[0]
    target = [(p*z[1] - a[1]*q)/det, (a[0]*q - p*z[0])/det]
    x, y = [Fraction.from_float(float(v)) for v in values]
    error = max(abs(x - target[0]), abs(y - target[1]))
    residual = max(abs(a[0]*x + a[1]*y - p), abs(z[0]*x + z[1]*y - q))
    reported = _number(observed.get("maximumResidual"))
    if abs(float(residual) - reported) > 1e-12:
        fail("D18 returned residual differs from independently measured original-equation residual")
    if expected_branch == FAST:
        certificate = observed.get("conditionWitness", {})
        if not isinstance(certificate, dict) or certificate.get("method") != "outward-gershgorin":
            fail("D18 fast arm has no actual outward conditioning certificate")
        lo = Fraction.from_float(float(_number(certificate.get("gramEigenLower"))))
        hi = Fraction.from_float(float(_number(certificate.get("gramEigenUpper"))))
        original = [[Fraction.from_float(v) for v in row] for row in work["matrix"]]
        g00 = sum(v*v for v in original[0]); g11 = sum(v*v for v in original[1])
        g01 = sum(v*z for v, z in zip(*original))
        psd = lambda x, y: x >= 0 and y >= 0 and x*y >= g01*g01
        if not (certificate.get("minimumGramReciprocalCondition") == .001 and lo > hi/1000 > 0
                and psd(g00-lo, g11-lo) and psd(hi-g00, hi-g11)):
            fail("D18 reported condition bound does not enclose the actual signed input Gram operator")
    elif observed.get("conditionWitness") is not None:
        fail("D18 fallback or adverse result cannot masquerade as certified fast-path applicability")
    return {"revision": signed["revision"], "manifestChunk": signed["signedManifestChunk"],
            "actualInvocation": dispatch["resultDigest"], "position": values, "independentReference": [float(v) for v in target],
            "positionErrorMetres": float(error), "originalResidual": float(residual),
            "withinIndependentLimit": error <= Fraction(1, 10000), "branch": expected_branch}


def _learned_binding(plan, learned_operation, archive_object):
    if (not isinstance(plan, dict) or plan.get("schema") != "asterion.learning-plan/1"
            or not isinstance(learned_operation, str) or not learned_operation or len(learned_operation) > 256
            or learned_operation in (OPERATION, "asterion.profile") or not isinstance(archive_object, str)
            or not archive_object.startswith(str(plan.get("ownerNamespace")) + ":")):
        fail("The private independent plan must bind the ordinary learned operation and a local retained induction record")
    return {"learnedOperation": learned_operation, "archiveObject": archive_object}


def bind_d17_projector_authoring(plan, *, learned_operation, archive_object):
    """Prepare an exact private plan before its evaluator signs, never sign it here."""
    from copy import deepcopy
    pin = _learned_binding(plan, learned_operation, archive_object)
    if "workedD17" not in plan or "workedD17ProjectorBridge" in plan or "d18InducedProjector" in plan:
        fail("Only the separately frozen D17 measured induction plan can enroll its owned operative bridge")
    result = deepcopy(plan)
    result["workedD17ProjectorBridge"] = pin
    return result


def bind_d18_protected_authoring(plan, *, learned_operation, archive_object, d17_release, regression_metrics):
    """Prepare the exact same-owner substitution plan for independent sealing."""
    from copy import deepcopy
    pin = _learned_binding(plan, learned_operation, archive_object)
    if ("workedD17" in plan or "workedD17ProjectorBridge" in plan or "d18InducedProjector" in plan
            or "d18ProtectedRegression" in plan or not isinstance(d17_release, dict)
            or d17_release.get("namespace") != plan["ownerNamespace"] or d17_release.get("phase") != "published"
            or d17_release.get("published") is not True or not _pin(d17_release.get("revision"))
            or not _pin(d17_release.get("stateDigest")) or not isinstance(d17_release.get("cycle"), str)
            or not isinstance(regression_metrics, dict) or set(regression_metrics) != {"quality", "completion", "contact"}
            or any(not isinstance(metric, str) or not metric for metric in regression_metrics.values())
            or len(set(regression_metrics.values())) != 3):
        fail("D18 authoring requires actual previously published D17 and distinct protected matched regressions")
    if not {"native-d18-alternative-projector", "native-weighted-projection-optimality"} <= set(
            plan.get("releasePolicy", {}).get("exact_checks", ())):
        fail("D18 must preserve independent paired learned projection optimality and the actual guarded alternative")
    for phase in ("development", "sealed"):
        if not any(isinstance(case, dict) and case.get("operation") == learned_operation
                   and isinstance(case.get("projectionOptimality"), dict) for case in plan.get(phase, {}).get("cases", ())):
            fail("The independent plan must exercise the actual learned D17 wrapper in both matched D18 phases")
    result = deepcopy(plan)
    result["d18InducedProjector"] = {**pin, "d17Cycle": d17_release["cycle"], "d17StateDigest": d17_release["stateDigest"]}
    result["d18ProtectedRegression"] = dict(regression_metrics)
    return result


def run_d18_projector_trials(library, *, predecessor, authoring, unsafe_path, repaired_path,
                             release, authority, instrument, task, journal, grant, budget, phase_grants):
    """Refuse the real adverse fork; compare the repaired fork without activating it."""
    if not REQUIRED_PHASES <= set(phase_grants) or not isinstance(authority, NativeEvolutionAuthority) or authority.library is not library:
        fail("D18 staging, native execution, and independent evaluation require separate grants")
    if (not isinstance(predecessor, ExperimentFile) or predecessor.profile != "E09"
            or predecessor.allowed_effects or predecessor.operation_capabilities or predecessor.writable_root is None
            or authoring.get("namespace") != predecessor.namespace
            or not isinstance(instrument, NativeIndependentInstrument) or instrument.owner == predecessor.namespace
            or instrument.owner != authority.envelope["evaluatorNamespace"] or instrument.metric != METRIC
            or instrument.revision != release["policy"]["evaluator_revision"] or release["policy"]["exact_checks"] != [METRIC]
            or set(task) != {"identity", "evidence", "independent_group", "stratum"}
            or task["evidence"] not in release["evidence_files"] or release["independent_groups"] != [task["independent_group"]]):
        fail("D18 independently assigned adverse review lacks the stable owner, frozen evidence or operative evaluator")
    active = predecessor.validate()
    root = predecessor.writable_root.resolve(strict=True)
    unsafe_path, repaired_path, journal = (Path(value) for value in (unsafe_path, repaired_path, journal))
    outputs = {unsafe_path, repaired_path, journal}
    if (predecessor.path != active or len(outputs) != 3 or active in outputs or not active.is_relative_to(root)
            or any(not p.is_absolute() or p.resolve(strict=False) != p or not p.is_relative_to(root)
                   or os.path.lexists(p) for p in outputs)):
        fail("D18 requires three distinct unused host-created disposable destinations")
    maximum = release["maximumCandidateBytes"]
    if type(maximum) is not int or maximum <= 0:
        fail("D18 requires a bounded staged package extent")
    stable = _reader(predecessor, budget, grant.read_bytes, None)
    if stable["revision"] != predecessor.revision or stable["mechanism"] != authoring["mechanismObject"]:
        fail("D18 stable derivative is no longer the actual active predecessor")
    unsafe, bad = _stage(library, predecessor, stable, authoring, unsafe_path, "unsafe", maximum, budget, grant)
    # Commit the bad candidate before any protected observations are read.
    target = {"namespace": predecessor.namespace, "baseline": predecessor.revision, "candidate": unsafe.revision,
              "baselineFile": str(active), "candidateFile": str(unsafe_path)}
    allocation = authority.allocate(target=target, **{key: value for key, value in release.items()
        if key in {"policy", "partition", "evaluator_file", "truth_file", "scope", "allocation", "evidence_files", "independent_groups"}})
    if (allocation["body"]["baseline"], allocation["body"]["candidate"]) != (predecessor.revision, unsafe.revision):
        fail("D18 protected allocation differs from its actual signed staged candidate")
    adverse = _recipe(("stable", "unsafe"), ("near",))
    with NativeExperimentSession(library, {"stable": predecessor, "unsafe": unsafe},
            primary="stable", grant=grant, budget=budget, phase_grants=phase_grants) as session:
        with session.run(adverse) as executed:
            old = _measure(executed.native_state, "stable", "near", stable, STABLE, budget)
            rejected = _measure(executed.native_state, "unsafe", "near", bad, UNSAFE, budget)
            if (not old["withinIndependentLimit"] or rejected["withinIndependentLimit"]
                    or rejected["originalResidual"] > 1e-8 or rejected["position"] != [0., 0.]):
                fail("D18 native adverse fork did not demonstrate actual misleading residual and failed position fidelity")
            measured = {"stable": old, "adverse": rejected, "independentlyWithinPositionLimit": False}
            product = ObservedProduct("E09", executed.native_state, executed.outputs, executed.receipts, {OUTPUT: measured})
            scored = instrument.measure({**task, "request": {"scope": SCHEMA, "allocation": allocation["body"]["id"]},
                 "truth": {"positionToleranceMetres": .0001, "blindOriginalResidualCeiling": 1e-8}},
                 None, product, budget)
            if scored.get("verdict") != "false" or not scored.get("receipt"):
                fail("D18 actual independent position observer did not reject the unsafe ordinary projector")
            observation = observed_fingerprint({"allocation": allocation, "native": measured, "score": scored}, budget)
    review = authority.submit(allocation, [], {METRIC: scored["verdict"] == "true"}, attempted=1, completed=1)
    body = review["review"]["body"]
    decision = body["decision"]
    if ((body.get("baseline"), body.get("candidate")) != (predecessor.revision, unsafe.revision)
            or decision.get("status") != "retain_previous_revision"
            or {"exact": METRIC, "reason": "failed_or_unverified"} not in decision.get("failures", ())):
        fail("D18 protected decision did not retain the old operative projector after actual independent error")
    try:
        authority.promotion_witness(allocation["body"]["id"], None, allocation["body"]["id"],
                                    {predecessor.namespace: unsafe.revision})
    except Fault as error:
        if error.code != "E_EVALUATION" or str(error) != "E_EVALUATION: retain previous operational revision":
            raise
    else:
        fail("D18 known numerically unsafe candidate unexpectedly received a promotion witness")
    if _reader(predecessor, budget, grant.read_bytes, None) != stable:
        fail("D18 unsafe fork refusal must preserve its actual active stable file")
    repaired, fixed = _stage(library, predecessor, stable, authoring, repaired_path, "adaptive", maximum, budget, grant)
    if fixed["revision"] == bad["revision"] or fixed["programPayloadSha256"] == bad["programPayloadSha256"]:
        fail("D18 repaired guarded candidate must be a distinct actual operative fork")
    compare = _recipe(("stable", "repaired"), ("near", "well"))
    with NativeExperimentSession(library, {"stable": predecessor, "repaired": repaired},
            primary="stable", grant=grant, budget=budget, phase_grants=phase_grants) as session:
        with session.run(compare) as executed:
            native = executed.native_state
            pairs = {mode: {"stable": _measure(native, "stable", mode, stable, STABLE, budget),
                            "repaired": _measure(native, "repaired", mode, fixed,
                                                 STABLE if mode == "near" else FAST, budget)} for mode in ("near", "well")}
    if not all(measurement["withinIndependentLimit"] for pair in pairs.values() for measurement in pair.values()):
        fail("D18 actual repaired guard and fallback do not preserve the checked positional contract")
    if _reader(predecessor, budget, grant.read_bytes, None) != stable:
        fail("D18 private repaired trial cannot activate over the retained stable projector")
    result = {"schema": SCHEMA, "activeStable": stable, "unsafe": bad, "repaired": fixed,
              "independentNegativeObservation": observation, "unsafeObservation": rejected, "pairs": pairs,
              "reviewDigest": review["reviewDigest"], "allocation": allocation["body"]["id"],
              "unsafePromotionWitnessIssued": False, "repairedProtectedReleaseEstablished": False,
              "published": False}
    save_evaluation_record(journal, result, budget)
    return result
