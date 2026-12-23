"""G11 E09: predecessor-free replay of an actual admitted D23 successor trial.

The clean E09 session is read-only and never constructs a file. The durable
D23 trial separately authorizes actual held-out child construction before
the original producer closes. Its recorded native receipt is not enough:
this lane also observes the physical child package and reruns the frozen pure
successor operation on only the exact independently reopened published E09.
"""
from __future__ import annotations

from hashlib import sha256
import os
import stat
import time

from .conformance import Artifact, reserved
from .contracts import OwnedFault, digest
from .independent_package import IndependentPackageReader, Limits as ReaderLimits


KIND = "g11CleanCreator"
OUTPUT = "g11-independent-clean-creator"
TRUTH = "g11CreatorSuccessor"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_creator", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def _non_metadata_pointer(value):
    return (isinstance(value, str) and value.startswith("/") and len(value) <= 1024
            and not {"namespace", "owner", "revision", "sourceRevision", "receipt", "provenance",
                     "dependencies", "manifestChunk"}.intersection(value.split("/")))


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "successor"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean E09 needs exactly the independently captured Creator output")
    scope = step["successor"]
    if (not isinstance(scope, dict) or set(scope) != {"operation", "inputs", "seed", "bindRevisionInput",
                        "pointer", "evidenceStep", "trialId", "grandchildGrant"}
            or any(not _token(scope[key]) for key in ("operation", "evidenceStep", "trialId", "grandchildGrant"))
            or not isinstance(scope["inputs"], dict) or "revision" in scope["inputs"]
            or scope["seed"] is None or type(scope["bindRevisionInput"]) is not bool
            or not _non_metadata_pointer(scope["pointer"])):
        _fail("Clean E09 needs its exact held-out pure operation, D23 evidence step and separately granted child")
    return scope


def seal_case(truth, frozen, scope, preceding_steps, producer, job):
    actual = [step for step in preceding_steps if step.get("id") == scope["evidenceStep"]]
    if len(actual) != 1 or actual[0].get("kind", "request") != "request" or actual[0].get("file") != producer:
        _fail("The exact predecessor job must expose real retained successor evidence before it closes")
    call = actual[0].get("request")
    if (not isinstance(call, dict) or set(call) != {"method", "operation", "job", "hostBinding"}
            or call["method"] != "nativeCreator" or call["operation"] != "successorEvidence"
            or call["job"] != job or not _token(call["hostBinding"])):
        _fail("Read only the existing native successor evidence for the frozen outer Creator job")
    truth = truth.get(TRUTH) if isinstance(truth, dict) else None
    profiles = {f"K{i:02}" for i in range(1, 8)} | {f"E{i:02}" for i in range(1, 9)}
    trace_required = "D23" in frozen.get("fixtures", ())
    fields = {"evidence", "planDigest", "trialId", "grandchildNamespace", "grandchildProfile",
              "predecessorOperation", "expected"}
    if trace_required:
        fields.add("heldOutConstructor")
    if (not isinstance(truth, dict) or set(truth) != fields
            or trace_required and not _token(truth["heldOutConstructor"])
            or not frozen.get("evidence") or truth["evidence"] != frozen["evidence"]
            or not _pin(truth["planDigest"]) or truth["trialId"] != scope["trialId"]
            or not _token(truth["grandchildNamespace"]) or not isinstance(truth["grandchildProfile"], str)
            or truth["grandchildProfile"] not in profiles
            or not _token(truth["predecessorOperation"]) or not isinstance(truth["expected"], dict)
            or set(truth["expected"]) != {"predecessor", "successor"}
            or truth["expected"]["predecessor"] == truth["expected"]["successor"]):
        _fail("G11 E09 needs a separately frozen D23 behavioral contrast, scoped approval and distinct child")
    return {**truth, "nativeRequestDigest": digest(call), "hostBinding": call["hostBinding"],
            "productionTraceRequired": trace_required}


def request(scope, revision):
    inputs = {**scope["inputs"], **({"revision": revision} if scope["bindRevisionInput"] else {})}
    return {"method": "nativeInvoke", "operation": scope["operation"], "revision": revision,
            "seed": scope["seed"], "inputs": inputs}


def child_artifact_identity(clean_step):
    # Runtime output identity belongs to the exact terminal step, not a
    # producer-selected artifact label or ambient path.
    return "g11-held-out-child-" + digest({"terminal": clean_step})


def _exact_child(runner, creator, scope, produced, review, physical, artifacts, identity, deadline):
    target = creator.created_package_targets.get(scope["grandchildGrant"])
    revision = produced.get("revision")
    if (target is None or target.namespace != produced.get("namespace") or target.profile != produced.get("profile")
            or target.namespace in {creator.namespace, physical.namespace, review.get("verifierNamespace")}
            or not all(_pin(produced.get(k)) for k in ("revision", "sha256", "manifestChunk"))
            or review.get("candidateRevision") != revision or review.get("candidateSha256") != produced["sha256"]
            or not _pin(review.get("verifierRevision")) or not _token(review.get("verifierNamespace"))
            or review.get("independent") is not True or review.get("actualExecution") is not True):
        _fail("G11 E09 needs the distinct independently approved actual child and its separate physical grant")
    path = target.validate(creator.writable_root)
    if not any(path.is_relative_to(root) for root in runner.artifact_roots) or str(path) == physical.path:
        _fail("The separately granted child must not alias the actual clean E09")
    trust = creator.options.get("trustedKeys", {})
    if not isinstance(trust, dict) or not trust.get(target.namespace):
        _fail("No independent public trust for the actual distinguishing child")
    cap = min(target.maximum_bytes, runner.grant.read_bytes)
    if identity in artifacts:
        _fail("The held-out child must have its own unoccupied output identity")
    descriptor = os.open(path, os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0))
    with os.fdopen(descriptor, "rb") as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or not 0 < before.st_size <= cap or produced.get("bytes") != before.st_size:
            _fail("The admitted child escaped its observed physical extent")
        fingerprint = sha256()
        with reserved(runner.budget, 65536 * 2):
            raw_size = 0
            while block := stream.read(65536):
                runner.budget.charge(work=len(block))
                raw_size += len(block)
                if raw_size > before.st_size or time.monotonic() >= deadline:
                    _fail("Actual held-out child read escaped its frozen extent or time")
                fingerprint.update(block)
        if raw_size != before.st_size or fingerprint.hexdigest() != produced["sha256"]:
            _fail("D23 child no longer matches its authentic independently reviewed exact bytes")
        stream.seek(0)
        limits = ReaderLimits(read_bytes=cap, closure_bytes=cap)
        with IndependentPackageReader(stream, runner.budget, limits=limits, trusted_keys=trust,
                revoked_keys=creator.options.get("revokedKeys", ()), minimum_epoch=creator.options.get("minimumEpochs", {}),
                revision=revision) as reader:
            report = reader.report()
            closure = reader.closure(include_manifest_profiles=True)
            semantic = reader.verify_semantic_tables()
            reader.unchanged_source()
        after = os.fstat(stream.fileno())
        key = lambda st: (st.st_dev, st.st_ino, st.st_size, st.st_mtime_ns, st.st_ctime_ns)
        if key(before) != key(after) or time.monotonic() >= deadline:
            _fail("The independently reopened child changed during observation or exceeded its time authority")
    profiles = closure.get("reachableManifestProfiles", ())
    if (report.get("authority") != "authorized-for-observation" or report.get("ignoredTailBytes") != 0
            or report.get("signedManifestChunk") != produced["manifestChunk"]
            or (report.get("namespace"), report.get("revision"), report.get("profile")) != (target.namespace, revision, target.profile)
            or closure.get("complete") is not True or not _pin(closure.get("closureDigest")) or not semantic
            or not isinstance(profiles, list) or not all(isinstance(row, dict) for row in profiles)
            or not any(row.get("namespace") == target.namespace
                    and row.get("revision") == revision and row.get("profile") == target.profile for row in profiles)
            or any(row.get("namespace") in {creator.namespace, physical.namespace} for row in profiles)):
        _fail("Actual held-out output must be independently reopenable without either Creator")
    # The independent trial store now retains and re-verifies these actual
    # bytes with the other outputs. The successful observation is not only
    # a digested reference to a file outside the retained trial.
    artifacts[identity] = Artifact(identity, "application/x-asterion", produced["sha256"], before.st_size,
                                   target.namespace, revision, path=str(path))
    return {"namespace": target.namespace, "revision": revision, "profile": target.profile,
            "sha256": produced["sha256"], "bytes": before.st_size, "signedManifestChunk": produced["manifestChunk"],
            "requiredClosureDigest": closure["closureDigest"], "creatorRequired": False, "artifact": identity}


def capture_successor(dispatched, scope, runner, role, results, physical, artifacts, clean_step, deadline):
    # The actual child was constructed under the narrow D23-specific effect
    # authority. This entire ordinary probe uses only read-only sessions.
    from .native_experiments import exact_pointer
    if runner.sessions:
        _fail("The original Creator must be closed before replay or independent child examination")
    creator = runner.files[role]
    row = results.get(scope["evidenceStep"], {})
    evidence, receipt = row.get("result", {}), row.get("observation", {})
    behavior = evidence.get("behavior", {})
    child_pin = behavior.get("creator", {})
    predecessor, successor = behavior.get("predecessor", {}), behavior.get("successor", {})
    trial = evidence.get("trials", {}).get(scope["trialId"], {})
    if (receipt.get("operation") != "nativeCreator" or receipt.get("nativeOperation") != "successorEvidence"
            or receipt.get("resultDigest") != digest(evidence)
            or evidence.get("protocol") != "asterion.native-successor-evidence/1"
            or not _pin(evidence.get("planDigest"))
            or any(evidence.get(key) is not True for key in ("predecessorAbsent", "seedExecutableAbsent", "actualNewDerivativeConstruction"))
            or behavior.get("complete") is not True or behavior.get("pointer") != scope["pointer"]
            or behavior.get("operations", {}).get("successor") != scope["operation"]
            or (predecessor.get("namespace"), predecessor.get("revision")) != (creator.namespace, creator.revision)
            or (successor.get("namespace"), successor.get("revision")) != (physical.namespace, physical.revision)
            or (child_pin.get("namespace"), child_pin.get("revision"), child_pin.get("sha256")) !=
                (physical.namespace, physical.revision, physical.sha256)
            or not _pin(child_pin.get("manifestChunk")) or not _pin(successor.get("exportClosure"))
            or not isinstance(trial.get("produced"), dict) or not isinstance(trial.get("independentReview"), dict)
            or not isinstance(dispatched, dict) or not isinstance(dispatched.get("dependencies"), list)
            or any((dep.get("namespace"), dep.get("revision")) != (physical.namespace, physical.revision)
                   for dep in dispatched["dependencies"])):
        _fail("The existing D23 evidence, exact published E09 and freshly dispatched successor do not agree")
    value = exact_pointer(dispatched.get("result"), scope["pointer"])
    if value != successor.get("value") or value == predecessor.get("value"):
        _fail("Fresh E09 replay failed to reproduce the actual changed held-out behavior")
    child = _exact_child(runner, creator, scope, trial["produced"], trial["independentReview"], physical,
                         artifacts, child_artifact_identity(clean_step), deadline)
    trace = trial.get("productionTrace")
    if trace is not None:
        from .d23_successor_qualification import verify_production_trace
        verify_production_trace(trace, physical.namespace, physical.revision, budget=runner.budget)
    observed = {"planDigest": evidence["planDigest"], "requestDigest": receipt["requestDigest"],
                "hostBinding": receipt["hostBinding"], "recordedEvidenceDigest": receipt["resultDigest"],
                "predecessorOperation": behavior["operations"]["predecessor"], "creatorManifestChunk": child_pin["manifestChunk"],
                "expectedWitness": {"predecessor": predecessor["value"], "successor": value},
                "childTrial": scope["trialId"], "child": child, "creatorAbsent": True}
    if isinstance(behavior.get("workedProjector"), dict):
        projector = behavior["workedProjector"]
        if (projector.get("operation") != scope["operation"] or projector.get("exportClosure") != successor.get("exportClosure")):
            _fail("The exact guarded projector body proof differs from its clean newly dispatched export")
        observed["workedProjector"] = projector
    if trace is not None:
        observed["productionTrace"] = trace
        if isinstance(trial.get("actualRegisteredSources"), list) and isinstance(trial.get("heldOutOriginalRootClosure"), list):
            observed["actualRegisteredSources"] = trial["actualRegisteredSources"]
            observed["heldOutOriginalRootClosure"] = trial["heldOutOriginalRootClosure"]
    return observed


def require_retained_child(outputs, child, clean_step):
    identity = child_artifact_identity(clean_step)
    artifact = outputs.get(identity)
    if (child.get("artifact") != identity or not isinstance(artifact, Artifact)
            or artifact.identity != identity or artifact.media_type != "application/x-asterion"
            or artifact.path is None or artifact.resource is not None
            or type(artifact.size) is not int or artifact.size <= 0
            or (artifact.namespace, artifact.revision, artifact.sha256, artifact.size) !=
                tuple(child.get(key) for key in ("namespace", "revision", "sha256", "bytes"))):
        _fail("The retained trial does not include the independently observed exact held-out package")


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    scope, truth = route["successor"], route["successorTruth"]
    actual = result.get("successorObservation", {})
    child = actual.get("child", {})
    budget.charge(work=64)
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision") or result.get("profile") != "E09"
            or result.get("sourceSha256") != created.get("sha256") or result.get("creatorActive") is not False
            or result.get("ordinaryReadOnlyOpening") is not True or proof.get("operation") != KIND
            or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(scope, revision))
            or actual.get("planDigest") != truth["planDigest"] or actual.get("requestDigest") != truth["nativeRequestDigest"]
            or actual.get("hostBinding") != truth["hostBinding"] or actual.get("childTrial") != truth["trialId"]
            or actual.get("expectedWitness") != truth["expected"] or actual.get("predecessorOperation") != truth["predecessorOperation"]
            or actual.get("creatorManifestChunk") != created.get("report", {}).get("signedManifestChunk")
            or not _pin(actual.get("recordedEvidenceDigest")) or actual.get("creatorAbsent") is not True
            or (child.get("namespace"), child.get("profile")) != (truth["grandchildNamespace"], truth["grandchildProfile"])
            or child.get("creatorRequired") is not False
            or any(not _pin(child.get(key)) for key in ("revision", "sha256", "signedManifestChunk", "requiredClosureDigest"))):
        _fail("The admitted actual child or clean E09 replay differs from the independently frozen successor case")
    require_retained_child(outcome.outputs, child, route["clean"])
    if truth.get("productionTraceRequired"):
        from .d23_successor_qualification import verify_production_trace
        verify_production_trace(actual.get("productionTrace"), route["namespace"], revision,
                                truth["heldOutConstructor"], budget=budget)
    return {**result, "dispatch": proof, "independentSuccessionAndBehaviorReplayEstablished": True,
            **({"heldOutNativeCallTraceObserved": True} if actual.get("productionTrace") is not None else {}),
            "completeCreatorCompetenceEstablished": False}
