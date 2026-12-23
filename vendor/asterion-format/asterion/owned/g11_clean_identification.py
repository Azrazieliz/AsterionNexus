"""G11 stand-alone E08 on a held-out, host-authorized untouched original.

This checks the file-owned perception and generic taxonomy path, not K07
corpus identity, candidate coverage or calibrated open-set recognition.
"""
from __future__ import annotations

from dataclasses import replace
from fractions import Fraction
import re
import time

from .contracts import OwnedFault, digest
from .conformance import decode_images, png_schedule, reserved
from .d14_identification_trials import _identity, _label, _mask, _owner, _runs
from .experiment_authority import ExperimentCapability

KIND = "g11CleanIdentification"
OUTPUT = "g11-independent-clean-identification"
TRUTH = "g11IdentificationAnnotation"
ORIGINAL = "g11-held-out-identification-original"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_identification", message)


def _sha(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _extent(value):
    return (isinstance(value, list) and len(value) == 2
            and all(type(n) is int and 0 < n <= 65536 for n in value))


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "identification"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Identification selects only the independently captured Creator output")
    scope = step["identification"]
    fields = {"operation", "hostBinding", "seed", "source", "grid", "maximumGridPixels", "maximumSubjects", "maximumFamilies"}
    if (not isinstance(scope, dict) or set(scope) not in (fields, fields | {"acquiredLineage"})
            or not isinstance(scope["operation"], str)
            or re.fullmatch(r"produce/[A-Za-z0-9_.-]{1,160}", scope["operation"]) is None
            or not _label(scope["hostBinding"]) or type(scope["seed"]) is not int
            or not 0 <= scope["seed"] < 2**64 or not _extent(scope["grid"])
            or type(scope["maximumGridPixels"]) is not int or not 0 < scope["maximumGridPixels"] <= 4_194_304
            or scope["grid"][0] * scope["grid"][1] > scope["maximumGridPixels"]
            or type(scope["maximumSubjects"]) is not int or not 1 <= scope["maximumSubjects"] <= 32
            or type(scope["maximumFamilies"]) is not int or not 1 <= scope["maximumFamilies"] <= 4096):
        _fail("Clean E08 requires a bounded ordinary learned operation and a frozen mask grid")
    if "acquiredLineage" in scope:
        binding = scope["acquiredLineage"]
        if (not isinstance(binding, dict) or set(binding) != {"step", "hostBinding"}
                or not all(_label(value) for value in binding.values())):
            _fail("Acquired E08 requires a separately granted native evidence observation")
    source = scope["source"]
    if (not isinstance(source, dict) or set(source) != {"filename", "size", "sha256", "extent", "maximumBytes", "maximumPixels", "workGroups"}
            or not _label(source["filename"]) or "/" in source["filename"] or not _sha(source["sha256"])
            or not isinstance(source["workGroups"], list) or not 1 <= len(source["workGroups"]) <= 64
            or any(not isinstance(group, str) or not 0 < len(group.encode("utf-8")) <= 1024
                   for group in source["workGroups"]) or len(set(source["workGroups"])) != len(source["workGroups"])
            or not _extent(source["extent"]) or any(type(source[k]) is not int or source[k] <= 0
                for k in ("size", "maximumBytes", "maximumPixels"))
            or source["size"] > source["maximumBytes"] or source["extent"][0] * source["extent"][1] > source["maximumPixels"]):
        _fail("Clean E08 needs a separately admitted immutable, independently decodable original")
    return scope


def validate_truth(truth, frozen, scope):
    sealed = truth.get(TRUTH) if isinstance(truth, dict) else None
    lineage = "acquiredConstruction" if "acquiredLineage" in scope else "constructionOriginals"
    if (not isinstance(sealed, dict) or set(sealed) != {"evidence", "originalSha256", lineage,
                "subjects", "excludedImageSupport", "familyOrders", "minimumIoU", "heldOutWorkGroups"}
            or not frozen.get("evidence") or sealed["evidence"] != frozen["evidence"]
            or sealed["originalSha256"] != scope["source"]["sha256"]
            or sealed["heldOutWorkGroups"] != scope["source"]["workGroups"]):
        _fail("Identification requires independent support tied to the exact held-out original")
    seen, subjects, orders, threshold = (sealed[key] for key in (lineage, "subjects", "familyOrders", "minimumIoU"))
    if lineage == "acquiredConstruction":
        if (not isinstance(seen, dict) or set(seen) !=
                {"acquisitionRequestDigest", "sampleBankCommitment", "schedulerCommitment"}
                or not all(_sha(value) for value in seen.values())):
            _fail("Acquired E08 requires independently frozen acquisition request, sampler and scheduler pins")
    elif (not isinstance(seen, list) or not seen or len(seen) > 65536 or not all(_sha(value) for value in seen)
            or len(set(seen)) != len(seen) or sealed["originalSha256"] in seen):
        _fail("Direct E08 needs a separately frozen construction partition")
    if (not isinstance(subjects, list) or not 0 < len(subjects) <= scope["maximumSubjects"]
            or type(threshold) not in (int, float) or not .5 < threshold <= 1
            or not isinstance(orders, dict) or set(orders) != {"subject", "image"}):
        _fail("Clean E08 requires a separately frozen construction partition, blinded masks and ordered cue authority")
    for mode in orders:
        if (not isinstance(orders[mode], list) or not 0 < len(orders[mode]) <= scope["maximumFamilies"]
                or not all(_label(value) for value in orders[mode]) or len(set(orders[mode])) != len(orders[mode])):
            _fail("The independent generic taxonomy order contains invalid or repeated families")
    if set(orders["subject"]) & set(orders["image"]):
        _fail("Independent subject and image families must be distinct")
    pixels = scope["grid"][0] * scope["grid"][1]
    for rows in [*subjects, sealed["excludedImageSupport"]]:
        _runs(rows, pixels)
    return sealed


def check_construction_partition(finish, scope, budget, expected=None):
    """Check actual signed job observations before native sees the holdout.

    SHA identifies the observed bytes. Independently allocated protected work
    and source groups are also mandatory so sibling renders and re-encodes
    cannot qualify simply by changing the source SHA.
    """
    source = scope["source"]
    receipt = finish.get("directConstructionLineage") if isinstance(finish, dict) else None
    if (not isinstance(receipt, dict) or set(receipt) !=
            {"schema", "job", "namespace", "revision", "roots", "groups", "protectedGroups"}
            or receipt["schema"] != "asterion.e08-direct-construction-lineage/1"
            or finish.get("protocol") != "asterion.native-creator/1"
            or finish.get("phase") != "complete" or finish.get("derivative") != "E08"
            or finish.get("status") != "independently_admitted_native_file" or finish.get("published") is not True
            or any(receipt[key] != finish.get(key) for key in ("job", "namespace", "revision"))):
        _fail("Clean E08 requires actual completed direct Creator lineage; an acquired cohort needs its own complete receipt")
    def roster(key, maximum, valid):
        values = receipt[key]
        if (not isinstance(values, list) or not 0 < len(values) <= maximum
                or not all(valid(value) for value in values) or len(set(values)) != len(values)):
            _fail("Invalid actual E08 construction roster")
        budget.charge(work=len(values))
        return set(values)
    roots = roster("roots", 1024, _sha)
    token = lambda value: isinstance(value, str) and 0 < len(value.encode("utf-8")) <= 1024
    groups, protected = roster("groups", 65536, token), roster("protectedGroups", 4096, token)
    excluded = set(source["workGroups"]) | {"native-measurement-root:" + source["sha256"]}
    if (source["sha256"] in roots or groups & protected or not excluded <= protected
            or (expected is not None and roots != set(expected["constructionOriginals"]))):
        _fail("Actual Creator roots or source-work groups contradict the independently frozen holdout")
    return receipt


def acquired_request(binding, job, namespace, revision):
    return {"method": "nativeCreator", "operation": "acquiredConstructionEvidence",
            "hostBinding": binding["hostBinding"], "job": job, "namespace": namespace, "revision": revision}


def check_acquired_partition(finish, record, scope, budget, expected=None, acquisition_job=None, package_sha=None):
    """Match the native observation for the created revision, never prospective rows."""
    binding, source = scope["acquiredLineage"], scope["source"]
    receipt = record.get("result") if isinstance(record, dict) else None
    observation = record.get("observation") if isinstance(record, dict) else None
    if (not isinstance(finish, dict) or finish.get("protocol") != "asterion.native-creator/1"
            or finish.get("phase") != "complete" or finish.get("derivative") != "E08"
            or finish.get("status") != "independently_admitted_native_file" or finish.get("published") is not True
            or not _sha(finish.get("revision"))
            or not isinstance(receipt, dict) or receipt.get("schema") != "asterion.e08-acquired-construction-lineage/1"
            or any(receipt.get(key) != finish.get(key) for key in ("job", "namespace", "revision"))
            or not _sha(receipt.get("publicationSha256")) or receipt["publicationSha256"] != package_sha
            or not _sha(receipt.get("constructionCommitment"))
            or not _label(receipt.get("acquisitionJob")) or not _sha(receipt.get("acquisitionRequestDigest"))
            or (acquisition_job is not None and receipt["acquisitionJob"] != acquisition_job)
            or not isinstance(observation, dict) or observation.get("operation") != "nativeCreator"
            or observation.get("nativeOperation") != "acquiredConstructionEvidence"
            or observation.get("hostBinding") != binding["hostBinding"]
            or observation.get("requestDigest") != digest(acquired_request(binding, finish["job"], finish["namespace"], finish["revision"]))):
        _fail("Acquired E08 needs exact signed cohort observation for the captured Creator revision")
    groups, cohort, auxiliary = (receipt.get(key) for key in ("protectedGroups", "cohort", "auxiliary"))
    if (not isinstance(groups, list) or not 0 < len(groups) <= 4096
            or any(not isinstance(group, str) or not 0 < len(group.encode("utf-8")) <= 1024 for group in groups)
            or len(set(groups)) != len(groups)
            or not isinstance(auxiliary, dict) or set(auxiliary) != {"proposalRows", "fittingRows"}
            or any(type(n) is not int or not 0 <= n < 2**64 for n in auxiliary.values())
            or not isinstance(cohort, dict) or cohort.get("schema") != "asterion.consumed-corpus-independence/1"
            or not all(_sha(cohort.get(key)) for key in ("root", "checkpointDigest", "sampleBankCommitment", "schedulerCommitment"))
            or type(cohort.get("steps")) is not int or not 0 < cohort["steps"] < 2**64
            or type(cohort.get("verifiedPages")) is not int or not 0 < cohort["verifiedPages"] <= cohort["steps"]):
        _fail("Acquired E08 is missing complete optimizer membership and protected roots")
    budget.charge(work=len(groups) + sum(len(group) for group in groups))
    if observation.get("resultDigest") != digest(receipt):
        _fail("Retained acquisition observation changed after native inspection")
    if not (set(source["workGroups"]) | {"native-measurement-root:" + source["sha256"]}) <= set(groups):
        _fail("Acquired E08 did not independently protect the exact held-out byte root and work groups")
    if expected is not None:
        enrolled = expected["acquiredConstruction"]
        if (receipt["acquisitionRequestDigest"] != enrolled["acquisitionRequestDigest"]
                or any(cohort[key] != enrolled[key] for key in ("sampleBankCommitment", "schedulerCommitment"))):
            _fail("Acquired E08 consumed lineage differs from the independently frozen acquisition")
    return receipt


def check_lineage(finish, records, scope, budget, expected=None, acquisition_job=None, package_sha=None):
    if "acquiredLineage" in scope:
        return check_acquired_partition(finish, records.get(scope["acquiredLineage"]["step"]),
                                        scope, budget, expected, acquisition_job, package_sha)
    return check_construction_partition(finish, scope, budget, expected)


def _import(scope):
    source = scope["source"]
    return {"method": "nativeImport", "hostBinding": scope["hostBinding"], "mime": "image/png",
            "filename": source["filename"], "expectedBytes": source["size"], "maximumBytes": source["maximumBytes"],
            "expectedSha256": source["sha256"]}


def _request(scope, revision, source):
    return {"method": "nativeInvoke", "operation": scope["operation"], "revision": revision, "seed": scope["seed"],
            "inputs": {"instruction": "Characterize the visible subjects and scene evidence.", "revision": revision,
                       "seed": scope["seed"], "deterministic": True, "nativeInputs": {"source": [source]}}}


def _order(traversal, subject, expected_scope, revision, source, maximum, budget):
    if (not isinstance(traversal, dict) or traversal.get("subject") != subject
            or traversal.get("state") != "traversed" or traversal.get("canonicalFactsAssertedVisible") is not False
            or traversal.get("corpusIdentityAuthority") is not False or traversal.get("taxonomyRevision") != revision
            or not isinstance(traversal.get("rows"), list) or not 0 < len(traversal["rows"]) <= maximum):
        _fail("E08 lacks its actual scope-specific traversal of the acquired default")
    order = []
    for row in traversal["rows"]:
        budget.charge(work=64)
        if not isinstance(row, dict):
            _fail("Native traversal row lacks evidence authority")
        family, evidence, authority = row.get("family"), row.get("observation"), row.get("authority")
        if (not _label(family) or row.get("subject") != subject or not isinstance(evidence, dict)
                or not isinstance(authority, dict) or authority.get("scope") != expected_scope):
            _fail("Native E08 mixed generic subject and image evidence")
        if evidence.get("status") == "accepted" and (
                evidence.get("subject") != subject or evidence.get("source") != source
                or evidence.get("visibility") != "visible" or evidence.get("applicability") != "applicable"):
            _fail("E08 claimed observed cues from another source, another subject or an occluded region")
        order.append(family)
    if len(set(order)) != len(order):
        _fail("Native E08 repeated a generic taxonomy family")
    return order


def _partition_subjects(region_rows, groups, decisions, masks, pixels, revision, source, limit, budget):
    """Independently verify the physical support of each unique subject."""
    if not isinstance(region_rows, list) or not 0 < len(region_rows) <= len(masks):
        _fail("Clean E08 is missing its native region observations")
    with reserved(budget, 4096 + 384 * len(region_rows)):
        regions_by_number, region_ids = {}, set()
        for row in region_rows:
            budget.charge(work=64)
            if not isinstance(row, dict):
                _fail("Standalone E08 has an invalid native region")
            index, identity = row.get("region"), row.get("identity")
            if (type(index) is not int or not 0 <= index < len(masks) or index in regions_by_number
                    or not _label(identity) or identity in region_ids or row.get("source") != source):
                _fail("Standalone E08 lost exact source-local region identity")
            regions_by_number[index] = identity
            region_ids.add(identity)

        observed, seen, used = [], set(), set()
        for group, decision in zip(groups, decisions, strict=True):
            if not isinstance(group, dict) or not isinstance(decision, dict):
                _fail("Standalone E08 group lacks a native decision")
            identity, regions, mask = group.get("identity"), group.get("regions"), group.get("mask")
            members, readings = group.get("members"), decision.get("members")
            if (not _label(identity) or identity in seen or group.get("source") != source
                    or group.get("canonicalWrite") is not False
                    or decision.get("subject") != identity or decision.get("identity") is not None
                    or decision.get("status") != "characterized-with-owned-default"
                    or decision.get("canonical_write") is not False
                    or not isinstance(regions, list) or not 1 <= len(regions) <= len(regions_by_number)
                    or any(type(index) is not int or index not in regions_by_number for index in regions)
                    or not isinstance(members, list) or len(members) != len(regions)
                    or not isinstance(readings, list) or len(readings) != len(regions)):
                _fail("Standalone E08 fabricated an identity or lost the actual subject source")
            region_set = set(regions)
            if len(region_set) != len(regions) or not used.isdisjoint(region_set):
                _fail("An observed region contributes to multiple subject slots")
            member_regions = set()
            for member in members:
                if not isinstance(member, dict):
                    _fail("Standalone E08 subject member lacks native evidence")
                index = member.get("region")
                if (type(index) is not int or index not in region_set or index in member_regions
                        or member.get("source") != source or member.get("identity") != regions_by_number[index]):
                    _fail("Standalone E08 changed a subject's member identity or source")
                member_regions.add(index)
            expected_members = {regions_by_number[index] for index in regions}
            read_members = set()
            order = None
            for reading in readings:
                budget.charge(work=64)
                if not isinstance(reading, dict):
                    _fail("Standalone E08 group member lacks native characterization")
                member = reading.get("subject")
                if (not _label(member) or member not in expected_members or member in read_members
                        or reading.get("identity") is not None or reading.get("canonical_write") is not False
                        or reading.get("status") != "characterized-with-owned-default"
                        or reading.get("corpusIdentityAuthority") is not False or reading.get("taxonomyRevision") != revision):
                    _fail("Standalone E08 group member substituted an identity or cue authority")
                read_members.add(member)
                measured = _order(reading.get("characterization"), member, "subject", revision, source, limit, budget)
                if order is not None and measured != order:
                    _fail("Same-subject regions disagree on ordered cue authority")
                order = measured
            _mask(mask, pixels, budget)
            for index in regions:
                _mask(masks[index], pixels, budget)
            # Do not reuse the producer's union function or count correlated
            # member observations as independent subjects.
            budget.charge(work=pixels*len(regions))
            if any(value != any(masks[index][pixel] for index in regions) for pixel, value in enumerate(mask)):
                _fail("Actual subject mask is not the independent union of its native regions")
            observed.append({"mask": mask, "order": order})
            seen.add(identity)
            used.update(region_set)
        if used != set(regions_by_number):
            _fail("Standalone E08 dropped native observations from its final subject partition")
        return observed


def _observe(dispatched, namespace, scope, source, budget):
    native = dispatched.get("result")
    if (not isinstance(native, dict) or native.get("state") != "unaccepted-candidate"
            or native.get("artifacts") != [] or not _identity(native.get("construction"), namespace)
            or not isinstance(native.get("objects"), list) or len(native["objects"]) != 2):
        _fail("No actual ordinary E08 construction was returned")
    rows = [item for item in native["objects"] if isinstance(item, dict)
            and item.get("id") == native["construction"] and item.get("type") == "owned:E08-construction"]
    if len(rows) != 1 or not isinstance(rows[0].get("payload"), dict):
        _fail("Native E08 did not return its actual perception evidence")
    body = rows[0]["payload"]
    pixels, owned, observations = (body.get(key) for key in ("pixels", "ownedDefault", "observations"))
    if (not isinstance(pixels, dict) or pixels.get("sourceSha256") != scope["source"]["sha256"]
            or body.get("source") != source or body.get("taxonomy") is not None
            or body.get("canonical_write") is not False or body.get("interpretationState") != "grounded-interpretation"
            or not isinstance(owned, dict) or not _sha(owned.get("revision"))
            or owned.get("corpusIdentityAuthority") is not False or not isinstance(observations, dict)):
        _fail("Standalone E08 did not process the exact original using its acquired own perception and taxonomy")
    logits = observations.get("mask_logits")
    shape = logits.get("shape") if isinstance(logits, dict) else None
    masks, groups, decisions = (body.get(key) for key in ("masks", "subjects", "identifications"))
    width, height = scope["grid"]
    if (not isinstance(shape, list) or len(shape) != 4 or any(type(n) is not int for n in shape)
            or shape[0] != 1 or shape[2:] != [height, width] or not isinstance(masks, list)
            or len(masks) != shape[1] or not isinstance(groups, list) or not 0 < len(groups) <= scope["maximumSubjects"]
            or not isinstance(decisions, list) or len(decisions) != len(groups)):
        _fail("Retained E08 native mask and subject roster escaped the held-out grid")
    revision = owned["revision"]
    scene_order = _order(body.get("scene"), None, "image", revision, source, scope["maximumFamilies"], budget)
    observed = _partition_subjects(body.get("regionSubjects"), groups, decisions, masks, width*height,
                                   revision, source, scope["maximumFamilies"], budget)
    return {"subjects": observed, "imageOrder": scene_order, "genericTaxonomyRevision": revision,
            "canonicalIdentityAcceptanceEstablished": False}


def execute_identification(runner, child_file, scope, deadline, artifacts):
    from .native_experiments import NativeExperimentSession
    if ORIGINAL in artifacts or runner.sessions or child_file.allowed_effects or child_file.profile != "E08" or child_file.options.get("dependencies"):
        _fail("G11 E08 must reopen without the producing Creator or a borrowed Knowledge clip")
    capability = child_file.operation_capabilities.get(scope["hostBinding"])
    if (not isinstance(capability, ExperimentCapability) or capability.method != "nativeImport"
            or capability.mutates or scope["source"]["maximumBytes"] > runner.grant.read_bytes):
        _fail("No independent read-only grant covers the untouched original")
    left = int(deadline - time.monotonic())
    if runner.grant.maximum_steps < 2 or left <= 0:
        _fail("Clean E08 requires a bounded later import and native invocation")
    role = "created"
    grant = replace(runner.grant, wall_seconds=min(left, runner.grant.wall_seconds), maximum_steps=2)
    recipe = {"schema": "asterion.native-experiment/1", "steps": [
        {"id": "original", "file": role, "request": _import(scope), "artifacts": [{"id": ORIGINAL, "pointer": ""}]},
        {"id": "operate", "file": role, "request": _request(scope, child_file.revision, {"observedStep": "original", "pointer": ""})}]}
    with NativeExperimentSession(runner.library, {role: child_file}, primary=role, grant=grant,
                                 budget=runner.budget, phase_grants=runner.phase_grants) as child:
        with child.run(recipe) as trial:
            steps = trial.native_state["steps"]
            source = steps["original"]["result"]
            imported = steps["original"]["observation"]
            dispatched = steps["operate"]["observation"]
            image = trial.outputs.get(ORIGINAL)
            pin = scope["source"]
            if (not isinstance(source, dict) or not _owner(source.get("namespace")) or source["namespace"] == child_file.namespace
                    or not _sha(source.get("revision")) or not _identity(source.get("resource"), source["namespace"])
                    or source.get("state") != "observed_input" or source.get("sha256") != pin["sha256"] or source.get("size") != pin["size"]
                    or image is None or image.media_type != "image/png" or image.size != pin["size"] or image.sha256 != pin["sha256"]
                    or (image.namespace, image.revision) != (source["namespace"], source["revision"])
                    or imported.get("hostBinding") != scope["hostBinding"] or imported.get("requestDigest") != digest(_import(scope))
                    or imported.get("resultDigest") != digest(source) or dispatched.get("actualNativeDispatch") is not True
                    or dispatched.get("nativeOperation") != scope["operation"] or dispatched.get("sourceNamespace") != child_file.namespace
                    or dispatched.get("sourceRevision") != child_file.revision
                    or dispatched.get("requestDigest") != digest(_request(scope, child_file.revision, source))
                    or not _sha(dispatched.get("resultDigest"))):
                _fail("Fresh E08 did not import and actually dispatch on the exact held-out bytes")
            with trial.sources.read(image, runner.budget) as raw:
                physical = runner._capture(raw, identity=ORIGINAL, role=runner.primary, media_type="image/png")
                if physical.sha256 != pin["sha256"] or physical.size != pin["size"]:
                    _fail("Retained E08 original does not match the actual native source read")
                artifacts[ORIGINAL] = replace(physical, namespace=source["namespace"], revision=source["revision"])
            observed = _observe(steps["operate"]["result"], child_file.namespace, scope, source, runner.budget)
            return {**observed, "originalArtifact": ORIGINAL, "sourceHandle": source}, {"import": imported, "operate": dispatched}


def observe_retained(outcome, route, budget):
    scope, truth = route["identification"], route["identificationTruth"]
    steps = outcome.native_state.get("steps", {})
    row = steps.get(route["clean"], {})
    created = steps.get(route["capture"], {}).get("result", {})
    check_lineage(steps.get(route["finish"], {}).get("result"), steps, scope, budget,
                  expected=truth, acquisition_job=route.get("acquisitionJob"), package_sha=created.get("sha256"))
    result, proof = row.get("result", {}), row.get("observation", {})
    actual, receipts = result.get("identificationObservation"), proof.get("invocations")
    revision, namespace = result.get("revision"), result.get("namespace")
    if (namespace != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "E08" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or not isinstance(actual, dict) or not isinstance(receipts, dict) or set(receipts) != {"import", "operate"}
            or any(not isinstance(row, dict) or not _sha(row.get("resultDigest")) for row in receipts.values())):
        _fail("Retained E08 does not establish exact source and actual clean dispatch")
    source = actual.get("sourceHandle")
    imported, dispatched = (receipts[key] for key in ("import", "operate"))
    if (not isinstance(source, dict) or not _owner(source.get("namespace")) or source["namespace"] == namespace
            or not _sha(source.get("revision")) or not _identity(source.get("resource"), source["namespace"])
            or source.get("state") != "observed_input" or source.get("sha256") != scope["source"]["sha256"]
            or source.get("size") != scope["source"]["size"] or imported.get("hostBinding") != scope["hostBinding"] or imported.get("requestDigest") != digest(_import(scope))
            or imported.get("resultDigest") != digest(source) or dispatched.get("actualNativeDispatch") is not True or dispatched.get("nativeOperation") != scope["operation"]
            or dispatched.get("sourceNamespace") != namespace or dispatched.get("sourceRevision") != revision
            or dispatched.get("requestDigest") != digest(_request(scope, revision, source))):
        _fail("Retained E08 substituted the pinned original or native source")
    original, pin = outcome.outputs.get(ORIGINAL), scope["source"]
    groups = actual.get("subjects")
    if (original is None or actual.get("originalArtifact") != ORIGINAL or original.sha256 != pin["sha256"]
            or original.size != pin["size"] or original.media_type != "image/png"
            or (original.namespace, original.revision) != (source["namespace"], source["revision"])
            or actual.get("canonicalIdentityAcceptanceEstablished") is not False
            or actual.get("imageOrder") != truth["familyOrders"]["image"]
            or not isinstance(groups, list) or len(groups) != len(truth["subjects"])):
        _fail("Standalone E08 original, family scope or independently annotated subject count changed")
    with outcome.sources.read(original, budget) as raw:
        envelope = png_schedule(raw, budget, maximum_frames=1)
        if envelope["plays"] is not None or envelope["frames"]:
            _fail("Held-out E08 original must be a true still image")
        with decode_images(raw, budget, maximum_frames=1, maximum_pixels=pin["maximumPixels"]) as decoded:
            if len(decoded) != 1 or [decoded[0]["width"], decoded[0]["height"]] != pin["extent"]:
                _fail("Independent original decoder does not match the held-out extent")
            original_observation = {"extent": pin["extent"], "rgbaSha256": decoded[0]["rgbaSha256"],
                                    "sha256": original.sha256, "size": original.size}
    pixels = scope["grid"][0] * scope["grid"][1]
    threshold = Fraction(str(truth["minimumIoU"]))
    supports = [*truth["subjects"], truth["excludedImageSupport"]]
    with reserved(budget, pixels + 4096):
        owner = bytearray(pixels)
        sizes = []
        for label, runs in enumerate(supports, 1):
            sizes.append(_runs(runs, pixels, budget))
            for start, count in runs:
                budget.charge(work=count+1)
                for index in range(start, start+count):
                    if owner[index]:
                        _fail("Independent subject and background supports overlap")
                    owner[index] = label
        matched = {}
        for group in groups:
            if not isinstance(group, dict) or group.get("order") != truth["familyOrders"]["subject"]:
                _fail("Generic subject evidence violates independent cue order")
            mask = group.get("mask")
            _mask(mask, pixels, budget)
            counts = [0] * (len(supports)+1)
            budget.charge(work=pixels)
            for index, value in enumerate(mask):
                if value:
                    counts[owner[index]] += 1
            if counts[-1]:
                _fail("An individually observed subject contains excluded scene support")
            area = sum(counts)
            matches = [(index, Fraction(counts[index], sizes[index-1]+area-counts[index]))
                       for index in range(1, len(supports))]
            qualifying = [(index, score) for index, score in matches if score >= threshold]
            if len(qualifying) != 1 or qualifying[0][0] in matched:
                _fail("E08 masks fail blinded held-out subject assignment or the independent IoU floor")
            index, score = qualifying[0]
            matched[index] = [score.numerator, score.denominator]
    summary = {k: v for k, v in actual.items() if k not in ("subjects", "sourceHandle")}
    return {**result, "identificationObservation": {**summary, "subjectCount": len(groups),
            "heldOutIoU": [matched[index] for index in sorted(matched)], "original": original_observation},
            "dispatch": proof, "independentEvidence": truth["evidence"]}
