"""D18 reverse-impact evidence from existing independently executed product gates."""
from __future__ import annotations

import math

from .contracts import OwnedFault, digest
from . import d18_paired_impact as paired
from .d18_projector_native import OPERATION


SUMMARY = "d18-existing-gate-impact-observation"
REQUIRED = "D18ImpactRequirements"
WITNESS = "D18ImpactWitness"

# The established instruments remain responsible for their actual numerical,
# visual, audio and portable measurements. This joins them; it invents no fixture.
ROLES = {
    "contact": ("G06", ("between_sample_contact",)),
    "portable": ("G01", ("three_independent_readers", "materialized_closure")),
    "loop": ("G06", ("loop_derivatives",)),
    "appearance": ("G05", ("radiometric_response",)),
    "render": ("G05", ("independent_decode",)),
    "audio": ("G07", ("stems", "true_peak")),
}
AFFECTED = {"contact", "portable", "loop", "appearance"}
MEDIA = {"render": {"image/png", "image/apng"}, "audio": {"audio/wav", "audio/flac", "audio/x-wav"}}
APPEARANCE_FIELDS = {"artifact", "probe", "component", "triangle", "pixel", "referenceRgba",
                     "maximumChannelError", "minimumMovedMetres"}
APPEARANCE_MIME = "image/apng"
APPEARANCE_POINTER = "/result/artifacts/0"
ZERO_SECONDS = {"numerator": 0, "denominator": 1}


def fail(message):
    raise OwnedFault("incomplete_d18_impact", message)


def _pin(value):
    return isinstance(value, str) and len(value) == 64 and all(char in "0123456789abcdef" for char in value)


def _record(token):
    return isinstance(token, str) and bool(token) and len(token) <= 256


def requirements(truth, frozen, known, cutover):
    value = truth.get(REQUIRED)
    if cutover is None:
        if value is not None or paired.BASELINES in truth:
            fail("Only D18 can allocate its protected reverse-impact suite")
        return None
    if (not isinstance(value, dict) or set(value) != set(ROLES) or not all(_record(v) for v in value.values())
            or len(set(value.values())) != len(ROLES) or frozen["identity"] in value.values()):
        fail("Normal D18 needs the finite independent contact, portable, loop, appearance, rendering and audio allocations")
    for role, identity in value.items():
        linked = known.get(identity, {})
        gate, instruments = ROLES[role]
        if (linked.get("gate") != gate or any(linked.get("instruments", {}).get(name, {}).get("kind") != "exact"
                                             for name in instruments)):
            fail("D18 reverse-impact role is not allocated to its existing independent exact gate instruments")
    return {"tasks": dict(value), "baselines": paired.baselines(truth, frozen, known, value, ROLES),
            "namespace": cutover["namespace"], "baseline": cutover["baseline"], "candidate": cutover["candidate"]}


def _numbers(value, count):
    return isinstance(value, list) and len(value) == count and all(
        type(item) in (int, float) and abs(item) <= 1e6 and math.isfinite(item) for item in value)


def _octets(value):
    return isinstance(value, list) and len(value) == 4 and all(type(x) is int and 0 <= x <= 255 for x in value)


def _appearance_scope(value, step):
    if (not _record(value["artifact"]) or not _record(value["probe"]) or not _record(value["component"])
            or type(value["triangle"]) is not int or value["triangle"] < 0
            or not isinstance(value["pixel"], list) or len(value["pixel"]) != 2
            or any(type(x) is not int or x < 0 for x in value["pixel"])
            or not _octets(value["referenceRgba"]) or value["referenceRgba"][3] != 255
            or type(value["maximumChannelError"]) is not int or not 0 <= value["maximumChannelError"] < 255
            or not _numbers([value["minimumMovedMetres"]], 1) or not 0 < value["minimumMovedMetres"] <= .1):
        fail("D18 appearance needs a frozen opaque reference pixel and a finite visible-source displacement")
    request = step.get("request", {})
    operation, inputs = request.get("operation"), request.get("inputs")
    if (step.get("kind", "request") != "request" or not isinstance(operation, str)
            or not operation.startswith("produce/spatial/") or not isinstance(inputs, dict)
            or inputs.get("outputFormat", "apng") != "apng"):
        fail("D18 appearance requires the ordinary direct E04 spatial production and its actual APNG")
    dynamics, view = inputs.get("nativeDynamics"), inputs.get("view")
    if not isinstance(dynamics, dict) or not isinstance(view, dict) or view.get("includeActualMaterialCoordinates") is not True:
        fail("D18 appearance needs authored source dynamics and a posed material-coordinate readback")
    probes = view.get("nativeSurfacePointProbes")
    if not isinstance(probes, list) or len(probes) != 1 or not isinstance(probes[0], dict):
        fail("D18 appearance needs its independently frozen actual semantic surface probe")
    probe = probes[0]
    exports = step.get("artifacts", ())
    captures = [item for item in exports if isinstance(item, dict) and item.get("id") == value["artifact"]]
    if (any(probe.get(k) != value[k] for k in ("component", "triangle")) or probe.get("id") != value["probe"]
            or probe.get("schema") != "asterion.native-semantic-surface-raster-probe/1"
            or not _record(probe.get("role")) or not _numbers(probe.get("barycentric"), 3)
            or not _numbers(dynamics.get("initialCoordinates"), 2)
            or len(captures) != 1 or captures[0].get("kind") != "inline-codec"
            or captures[0].get("pointer") != APPEARANCE_POINTER or captures[0].get("mediaTypes") != [APPEARANCE_MIME]):
        fail("D18 appearance must bind the exact signed semantic original and the selected producer's primary codec bytes")
    return {"operation": operation, "probeInput": probe, "originalCoordinates": dynamics["initialCoordinates"]}


def selection(truth, frozen, experiments, known):
    value = truth.get(WITNESS)
    if value is None:
        return None
    fields = {"cutover", "role", "step", "producer", "namespace", "revision"}
    if (not isinstance(value, dict) or value.get("role") not in ROLES
            or set(value) != (fields | ({"artifact", "artifactSha256", "closureDigest"}
                                       if value["role"] in MEDIA else APPEARANCE_FIELDS
                                       if value["role"] == "appearance" else set()))
            or not all(_record(value[k]) for k in fields)
            or value["role"] in MEDIA and not _record(value["artifact"])
            or not _pin(value["revision"])
            or value["role"] in MEDIA and not all(_pin(value[k]) for k in ("artifactSha256", "closureDigest"))
            or "D18" not in known.get(value["cutover"], {}).get("fixtures", ())):
        fail("Existing gate has no exact independent D18 reverse-impact producer selection")
    gate, instruments = ROLES[value["role"]]
    if (gate != frozen["gate"] or any(frozen["instruments"].get(name, {}).get("kind") != "exact" for name in instruments)):
        fail("D18 cannot substitute an unrelated fixture or evaluator for the selected impact role")
    candidate = experiments["candidate"]
    roster = candidate.get("steps") if isinstance(candidate, dict) else None
    matches = ([step for step in roster if isinstance(step, dict) and step.get("id") == value["step"]
                and step.get("file") == value["producer"]] if isinstance(roster, list) else [])
    if (len(matches) != 1 or matches[0].get("kind", "request") not in {"request", "completeDerivativeTask", "g06Task"}
            or matches[0].get("kind", "request") == "request"
            and matches[0].get("request", {}).get("method") != "nativeInvoke"):
        fail("D18 must inspect actual ordinary invocation or the exact retained durable producer stage")
    if value["role"] in MEDIA and value["producer"] not in candidate.get("immutableReceivers", ()):
        fail("D18 cannot reuse an unaffected witness without immutable original producer readback")
    if value["role"] == "loop":
        from .spatial_contact_projector_native import LOOP_SEAM
        task = matches[0]
        request = task.get("recipe", {}).get("spec", {}).get("request", {})
        motion = request.get("nativeDynamics")
        if (task.get("kind") != "g06Task" or not isinstance(motion, dict) or motion.get("periodic") is not True
                or motion.get("affineProjectorConstraints", {}).get("periodicSeam") != LOOP_SEAM
                or not isinstance(request.get("affineProjectorSource"), dict)):
            fail("D18 loop must be the actual ordinary retained spatial task with a leased periodic position boundary")
    extra = _appearance_scope(value, matches[0]) if value["role"] == "appearance" else {}
    pair = paired.selection(truth, value, matches[0], APPEARANCE_FIELDS)
    return {**value, **extra, **pair, "kind": matches[0].get("kind", "request")}


def _producer_rows(outcome, binding, budget):
    native = outcome.native_state
    source = native.get("files", {}).get(binding["producer"], {})
    if any(source.get(k) != binding[k] for k in ("namespace", "revision")):
        fail("D18 existing gate must originate in the exact independently frozen producer")
    step = native.get("steps", {}).get(binding["step"], {})
    envelope, receipt = step.get("result", {}), step.get("observation", {})
    if not isinstance(envelope, dict) or not isinstance(receipt, dict):
        fail("D18 selected producer omitted its actual native result and receipt")
    if binding["kind"] == "g06Task":
        stages = envelope.get("d18ActualDependencyStages")
        if (receipt.get("actualDurableOutput") is not True or receipt.get("operation") != "nativeTask"
                or not isinstance(stages, list) or type(receipt.get("terminalStage")) is not int
                or len(stages) != receipt["terminalStage"]):
            fail("D18 native mechanics task must reopen all actual stage consumption receipts")
        groups = []
        for local, stage in enumerate(stages, 1):
            budget.charge(work=1)
            if (not isinstance(stage, dict) or stage.get("stage") != local or not _pin(stage.get("receiptDigest"))
                    or not isinstance(stage.get("dependencies"), list)):
                fail("D18 mechanical stage dependency receipt is missing or out of sequence")
            groups.extend(stage["dependencies"])
        return groups
    if binding["kind"] == "completeDerivativeTask":
        if (receipt.get("operation") != "completeDerivativeTask" or receipt.get("actualCompletedTask") is not True
                or envelope.get("taskCheckpoint", {}).get("recoveredActualBytes") is not True):
            fail("D18 portable/ordinary task readback is not an authenticated completed native state")
        receipt = receipt.get("resultObservation", {})
        method, operation = "derivativeTask", "result"
    else:
        method, operation = "nativeInvoke", None
    if (receipt.get("actualNativeDispatch") is not True or receipt.get("nativeRequestMethod") != method
            or method != receipt.get("operation") or operation is not None and receipt.get("nativeOperation") != operation
            or receipt.get("sourceNamespace") != binding["namespace"] or receipt.get("sourceRevision") != binding["revision"]
            or receipt.get("resultDigest") != digest(envelope) or not isinstance(envelope.get("dependencies"), list)):
        fail("D18 existing gate lacks the actual producer's complete native dependency envelope")
    return envelope["dependencies"]


def _loop(outcome, binding, uses, budget):
    native = outcome.native_state["steps"][binding["step"]]["result"]
    result = native.get("result", {})
    objects = result.get("objects", ())
    constructions = [row.get("payload") for row in objects
                     if isinstance(row, dict) and row.get("id") == result.get("construction")]
    budget.charge(work=len(objects))
    if len(constructions) != 1 or not isinstance(constructions[0], dict):
        fail("D18 actual ordinary loop has no unique retained native construction")
    construction = constructions[0]
    plan = construction.get("mechanicalPlan", {})
    mechanical = construction.get("mechanicalResult", {})
    solved = mechanical.get("solution", {})
    seam = solved.get("actualAffineProjectorSeam", {})
    projected = plan.get("actualAffineContactProjection", {})
    reopened = native.get("ordinaryTaskReplay", {})
    if (plan.get("periodic") is not True or mechanical.get("converged") is not True
            or solved.get("converged") is not True or solved.get("endpointBlending") is not False
            or seam.get("schema") != "asterion.spatial-leased-affine-loop-seam/1" or seam.get("operation") != OPERATION
            or seam.get("endpointBlending") is not False
            or any(seam.get(k) != projected.get(k) for k in ("namespace", "revision", "mechanism", "projected"))
            or not any(use["namespace"] == seam.get("namespace") and use["revision"] == seam.get("revision") for use in uses)
            or not _pin(reopened.get("actualReopenedCheckpoint")) or type(reopened.get("actualReopenedStage")) is not int
            or reopened["actualReopenedStage"] <= 0):
        fail("D18 loop did not retain the actual leased projection as a reopened and independently checked periodic boundary")
    def vector(value, count):
        if (not isinstance(value, list) or len(value) != count
                or any(type(v) not in (int, float) or not math.isfinite(v) for v in value)):
            fail("D18 actual loop position and derivative readback must be finite and complete")
        return value
    q0, q1 = (vector(solved.get(k, {}).get("coordinates"), 2) for k in ("initial", "final"))
    v0, v1 = (vector(solved.get(k, {}).get("velocity"), 2) for k in ("initial", "final"))
    expected = vector(seam.get("projected"), 2)
    if (seam.get("initial") != q0 or seam.get("final") != q1 or seam.get("initialVelocity") != v0 or seam.get("finalVelocity") != v1
            or max(abs(value - pin) for values in (q0, q1) for value, pin in zip(values, expected)) > 1e-8):
        fail("Actual D18 periodic boundary position differs from the leased projector solution")
    scales = vector(plan.get("stateScale"), 4)
    if any(v <= 0 for v in scales):
        fail("The original D18 loop phase scale must be positive")
    observed = [(right - left) / scale for left, right, scale in zip(q0 + v0, q1 + v1, scales)]
    reported = vector(solved.get("scaledClosureResidual"), 4)
    if (seam.get("scaledClosureResidual") != reported
            or any(abs(actual - value) > 1e-12 for actual, value in zip(observed, reported))):
        fail("D18 independent phase-space readback disagrees with the actual retained full seam")
    return {"actualReopenedCheckpoint": reopened["actualReopenedCheckpoint"],
            "projectedPosition": expected, "initialPosition": q0, "finalPosition": q1,
            "initialVelocity": v0, "finalVelocity": v1, "fullScaledSeam": observed}


def _appearance(outcome, decoded, binding, uses, budget):
    # Reopen the output from that exact invocation, not a second render nor
    # a color reported only by the producing renderer.
    budget.charge(work=64)
    state = outcome.native_state
    source = state["files"][binding["producer"]]
    step = state["steps"][binding["step"]]
    native = step["result"].get("result", {})
    construction = [obj.get("payload") for obj in native.get("objects", ())
                    if obj.get("id") == native.get("construction") and obj.get("type") == "owned:E04-construction"]
    if (source.get("profile") != "E04" or step["observation"].get("nativeOperation") != binding["operation"]
            or len(construction) != 1 or not isinstance(construction[0], dict) or not uses):
        fail("D18 appearance omitted its real ordinary E04 producer and exact projector consumption")
    actual = construction[0]
    motion = actual.get("mechanicalPlan", {})
    projection = motion.get("actualAffineContactProjection", {})
    trajectory = actual.get("scene", {}).get("timeline", {}).get("coordinatePath", {})
    states = trajectory.get("states", ())
    mechanics = actual.get("mechanicalResult", {})
    projected = projection.get("projected")
    projected_source = (projection.get("namespace"), projection.get("revision"))
    if (projection.get("operation") != OPERATION
            or not all((entry["namespace"], entry["revision"]) == projected_source for entry in uses)
            or projection.get("original") != binding["originalCoordinates"] or not _numbers(projected, 2)
            or projected != motion.get("initialCoordinates")
            or mechanics.get("initial", {}).get("coordinates") != projected or mechanics.get("converged") is not True
            or not states or states[0].get("coordinates") != projected
            or trajectory.get("bindings") != motion.get("bindings")
            or actual.get("samples", ())[:1] != [ZERO_SECONDS]):
        fail("D18 appearance has no actual exact projector-to-mechanical-to-posed trajectory lineage")

    frames = actual.get("renderMetadata", ())
    metadata = frames[0] if frames else {}
    observed = metadata.get("sampledSurfacePointObservation") or {}
    points = observed.get("points", ())
    probe = points[0] if len(points) == 1 else {}
    raster_binding = metadata.get("collisionPositionBinding") or {}
    requested = binding["probeInput"]
    indices = probe.get("orientedVertexIndices")
    corners = probe.get("orientedPosedWorldCornersMetres")
    winner = probe.get("winningFace", {})
    if (observed.get("schema") != "asterion.native-posed-semantic-raster-observation/1"
            or observed.get("clockSeconds") != 0 or raster_binding.get("state") != "observed-agreement"
            or raster_binding.get("sampleSeconds") != 0
            or probe.get("id") != binding["probe"] or probe.get("role") != requested["role"]
            or probe.get("component") != binding["component"] or probe.get("triangle") != binding["triangle"]
            or probe.get("barycentric") != requested["barycentric"] or probe.get("pixel") != binding["pixel"]
            or probe.get("state") != "observed-target-raster-fragment" or probe.get("winningFragmentOpacity8Bit") != 255
            or not isinstance(indices, list) or len(indices) != 3
            or any(type(i) is not int or i < 0 for i in indices) or len(set(indices)) != 3
            or not isinstance(corners, list) or len(corners) != 3 or not all(_numbers(q, 3) for q in corners)
            or not isinstance(winner, dict) or winner.get("component") != binding["component"]
            or winner.get("triangle") != binding["triangle"] or winner.get("orientedVertexIndices") != indices
            or winner.get("orientedPosedWorldCornersMetres") != corners):
        fail("D18 appearance must see the actual projector-posed, opaque semantic surface winning the renderer pixel")
    bindings = trajectory["bindings"]
    if not isinstance(bindings, list) or len(bindings) != 2:
        fail("D18 appearance independently binds exactly the ordinary two affine coordinates")
    displacement = [0., 0., 0.]
    for i, axis in enumerate(bindings):
        if (axis.get("kind") != "component" or axis.get("frame") != "world" or axis.get("unit") != "m"
                or axis.get("id") != binding["component"] or axis.get("vertex") not in indices):
            continue
        j, k = indices.index(axis["vertex"]), axis.get("axis")
        if type(k) is not int or not 0 <= k < 3 or abs(corners[j][k] - projected[i]) > 1e-5 + 4e-6 * abs(projected[i]):
            fail("D18 winning material face was not posed at the actual projected world-vertex coordinate")
        displacement[k] += (projected[i] - binding["originalCoordinates"][i]) * requested["barycentric"][j]
    observed_movement = max(map(abs, displacement))
    if observed_movement < binding["minimumMovedMetres"]:
        fail("D18 appearance cannot credit a projector unrelated to the visible material anchor")

    artifact = outcome.outputs.get(binding["artifact"])
    read = decoded.get(binding["artifact"], {})
    exports = native.get("artifacts", ())
    first = exports[0] if exports else {}
    image = read.get("decoded", {})
    frames = image.get("frames", ())
    frame = frames[0] if frames else {}
    x, y = binding["pixel"]
    width, height = frame.get("width"), frame.get("height")
    rgba = frame.get("rgba")
    if (artifact is None or artifact.media_type != APPEARANCE_MIME or read.get("mediaType") != APPEARANCE_MIME
            or (artifact.namespace, artifact.revision) != (binding["namespace"], binding["revision"])
            or first.get("mime") != APPEARANCE_MIME or first.get("construction") != native.get("construction")
            or first.get("sha256") != artifact.sha256 or read.get("sha256") != artifact.sha256 or read.get("size") != artifact.size
            or image.get("decoder") != "independent-pillow/1" or not (image.get("envelope") or {}).get("frames")
            or type(width) is not int or type(height) is not int or not (x < width and y < height)
            or [width, height] != [metadata.get("width"), metadata.get("height")]
            or not isinstance(rgba, bytes) or len(rgba) != 4 * width * height):
        fail("D18 appearance needs the independently reopened primary ordinary lossless image at its actual viewport")
    index = (y * width + x) * 4
    actual_rgba = list(rgba[index:index+4])
    error = max(abs(a - b) for a, b in zip(actual_rgba, binding["referenceRgba"]))
    if actual_rgba != probe.get("actualRgba") or actual_rgba[3] != 255 or error > binding["maximumChannelError"]:
        fail("D18 reopened actual surface color fails the frozen independent radiometric sample")
    return {"artifactSha256": artifact.sha256, "pixel": [x, y], "observedRgba": actual_rgba,
            "maximumChannelError": error, "component": binding["component"], "triangle": binding["triangle"],
            "largestObservedWeightedAxisMovementMetres": observed_movement, "poseClock": ZERO_SECONDS}


def observe(outcome, decoded, binding, budget):
    rows = _producer_rows(outcome, binding, budget)
    uses = []
    for row in rows:
        budget.charge(work=1)
        if not isinstance(row, dict):
            fail("D18 cannot classify a truncated or fabricated native dependency row")
        if row.get("operation") != OPERATION:
            continue
        if (row.get("leaseOperation") != "invoke" or row.get("consistency") != "historically_verified"
                or not all(_record(row.get(k)) for k in ("namespace", "revision", "caller", "consumerRevision", "lease"))
                or any(type(row.get(k)) is not int or row[k] < 0 for k in ("lease_epoch", "generation"))):
            fail("D18 affected classification requires actual historically verified leased native projector execution")
        uses.append({k: row[k] for k in ("namespace", "revision", "caller", "consumerRevision")})
    result = {"cutover": binding["cutover"], "role": binding["role"], "producer": binding["producer"],
              "namespace": binding["namespace"], "revision": binding["revision"], "actualProjectorUses": uses,
              "nativeDependencyDigest": digest(rows)}
    if binding["role"] in AFFECTED:
        result.update(arm=binding["arm"], workload=binding["workload"])
    if binding["role"] == "loop":
        result["actualPeriodicBoundary"] = _loop(outcome, binding, uses, budget)
    if binding["role"] == "appearance":
        result["appearanceReadback"] = _appearance(outcome, decoded, binding, uses, budget)
    if binding["role"] in MEDIA:
        artifact_id = binding["artifact"]
        reader = decoded.get(artifact_id, {})
        artifact = outcome.outputs.get(artifact_id)
        state = outcome.native_state
        before = state.get("receiversBefore", {}).get(binding["producer"], {})
        after = state.get("receiversAfter", {}).get(binding["producer"], {})
        if (artifact is None or artifact.media_type not in MEDIA[binding["role"]] or uses
                or artifact.sha256 != binding["artifactSha256"] or reader.get("sha256") != artifact.sha256
                or reader.get("mediaType") != artifact.media_type or reader.get("size") != artifact.size
                or not isinstance(reader.get("decoded"), dict) or not reader["decoded"]
                or (artifact.namespace, artifact.revision) != (binding["namespace"], binding["revision"])
                or before != after or before.get("authority") != "authorized-for-observation" or before.get("materialized") is not True
                or any(before.get(k) != binding[k] for k in ("namespace", "revision", "closureDigest"))):
            fail("D18 unaffected witness reuse requires unchanged opened production roots and actual independently decoded original artifact")
        result["retainedArtifact"] = {"identity": artifact_id, "sha256": artifact.sha256, "mediaType": artifact.media_type,
                                      "closureDigest": before["closureDigest"], "reopenedUnchanged": True}
    return result


def reconcile(allocations, observations, rows):
    reports = {}
    for cutover, allocation in allocations.items():
        accepted, failed = {}, {}
        for role, identity in allocation["tasks"].items():
            actual, row = observations.get(identity, {}), rows.get(identity, {})
            if (actual.get("cutover") != cutover or actual.get("role") != role or row.get("complete") is not True
                    or any(row.get("observations", {}).get(metric, {}).get("verdict") != "true" for metric in ROLES[role][1])):
                failed[role] = "existing_independent_gate_or_actual_witness_missing"
                continue
            uses = actual["actualProjectorUses"]
            if role in AFFECTED:
                if not uses or any((entry["namespace"], entry["revision"]) !=
                                   (allocation["namespace"], allocation["candidate"]) for entry in uses):
                    failed[role] = "gate_did_not_actually_use_exact_released_projector"
                    continue
            elif (uses or actual["namespace"] == allocation["namespace"]
                  or actual.get("retainedArtifact", {}).get("reopenedUnchanged") is not True):
                failed[role] = "retained_render_or_audio_is_not_proven_unaffected"
                continue
            accepted[role] = {"task": identity, "nativeDependencyDigest": actual["nativeDependencyDigest"],
                              **({"retainedArtifact": actual["retainedArtifact"]} if role in MEDIA else {}),
                              **({"appearanceReadback": actual["appearanceReadback"]} if role == "appearance" else {}),
                              **({"actualPeriodicBoundary": actual["actualPeriodicBoundary"]} if role == "loop" else {})}
        paired.matches(cutover, allocation, observations, rows, accepted, failed, ROLES)
        reports[cutover] = {"satisfied": not failed, "actualExistingGateWitnesses": accepted,
                            "unverified": failed, "releaseCandidate": allocation["candidate"]}
    return reports
