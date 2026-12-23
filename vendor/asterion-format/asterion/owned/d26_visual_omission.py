"""D26: tie physical omissions to the admitted image task and learned Style.

Only the original signed file is inspected. No malformed variant is executed
and no ordinary host or evaluator input can supply a parameter/body witness.
"""
from hashlib import sha256

from .contracts import OwnedFault
from .independent_package import Allocation, expect, raw
from .wp04_g13_learned_closure import (_digest, _identity, _outputs_use_owned_parameters,
    _read_record, _verify_parameter_bytes)


def fail(message):
    raise OwnedFault("invalid_closure_variant", "D26: " + message)


def _export(reader, operation):
    selected = reader.selected.info["exports"].get(operation)
    if selected is None:
        fail("missing signed export: " + operation)
    return _identity(selected[0])


def _invocations(program, namespace, budget, allocation):
    """Follow executable local calls, not constants, metadata or unused functions."""
    if program.get("schema") != "asterion.program/1":
        fail("the actual producer must be a native program")
    pending, visited = [program["body"]], set()
    functions = program.get("functions", {})
    while pending:
        row = pending.pop()
        budget.charge(work=1)
        if isinstance(row, list):
            allocation.reserve(8 * len(row))
            pending.extend(row)
        elif isinstance(row, dict):
            op = row.get("op")
            if op == "const":
                continue
            if op == "if" and row.get("condition") in ({"op": "const", "value": False}, {"op": "const", "value": True}):
                pending.append(row["then" if row["condition"]["value"] else "else"])
                continue
            if op == "call" and row.get("name") in functions and row["name"] not in visited:
                allocation.reserve(192)
                visited.add(row["name"])
                pending.append(functions[row["name"]]["body"])
            if op == "native.invoke":
                request = row.get("request", {})
                fields = request.get("fields", {}) if request.get("op") == "record" else {}
                target = fields.get("operation", {})
                if (fields.get("revision") == {"op": "const", "value": "self"}
                        and ("namespace" not in fields or fields["namespace"] == {"op": "const", "value": namespace})
                        and target.get("op") == "const" and isinstance(target.get("value"), str)):
                    yield target["value"], fields.get("inputs")
            allocation.reserve(8 * len(row))
            pending.extend(row.values())


def _program(reader, identity, allocation, kind):
    body, _ = _read_record(reader, "mechanisms", identity, reader.budget, allocation, kind, kernel="native.program")
    if body["origin"] != "asterion-developed":
        fail("the dispatcher is not owned")
    graph, digest = _read_record(reader, "objects", body["program"], reader.budget, allocation, "owned:native-program")
    return body, graph, digest


def _learned(reader, identity, allocation, kernel):
    body, _ = _read_record(reader, "mechanisms", identity, reader.budget, allocation,
                           "owned:learned-closure", kernel=kernel)
    if (body["origin"] != "asterion-developed" or body["acquisitionState"] not in ("trained_candidate", "accepted")
            or not _digest(body["nativeModelRevision"]) or not body["evidence"]):
        fail("the connected learned mechanism lacks its actual acquisition lineage")
    kind = "owned:sequence-program" if kernel == "sequence.decode" else "owned:tensor-program"
    graph, digest = _read_record(reader, "objects", body["program"], reader.budget, allocation, kind)
    if graph.get("origin") != "asterion-developed":
        fail("the learned program is not owned")
    return body, graph, digest


def _flow_weight(reader, action, omitted, size):
    budget = reader.budget
    with reader.semantic_record("objects", action) as owner:
        if owner is None or expect(owner.field("type"), "text") != "owned:production-interface":
            fail("the selected visual action is absent")
        produce = owner.field("payload").field("actions").field("produce")
        operation = expect(produce.field("taskOperation"), "text")
        prefix = "produce/high-resolution-task/"
        label = operation.removeprefix(prefix)
        if (not operation.startswith(prefix) or not label or expect(produce.field("operation"), "text") != "produce/" + label
                or expect(produce.field("continuationProtocol"), "text") != "asterion.continuation/1"):
            fail("the deletion must exercise the selected global image-native action")
    producer = _export(reader, operation)
    with reader.semantic_record("objects", _export(reader, "asterion.profile")) as root:
        if root is None or expect(root.field("type"), "text") != "asterion:profile":
            fail("missing signed visual profile")
        operations = root.field("payload").field("operations")
        if expect(operations.field(operation), "text") != producer:
            fail("the signed task differs from the profile operation")
        flow = expect(operations.field("owned/" + label + "/flow"), "text")
    with Allocation(budget) as scratch:
        _, production, producer_hash = _program(reader, producer, scratch, "owned:program-closure")
        if not any(target == flow and inputs == {"op": "var", "name": "flowInputs"}
                   for target, inputs in _invocations(production, reader.report()["namespace"], budget, scratch)):
            fail("the selected task does not invoke its own source-free global flow")
        del production
    with Allocation(budget) as scratch:
        body, graph, graph_hash = _learned(reader, flow, scratch, "tensor.flow")
        schedule = graph.get("integration", {})
        if (schedule.get("velocity") != "velocity" or schedule.get("state") != "state"
                or schedule.get("time") != "time" or schedule.get("output") != "state"
                or type(schedule.get("steps")) is not int or schedule["steps"] < 1):
            fail("the actual image field is not integrated into a generated state")
        reachable = _outputs_use_owned_parameters(graph.get("field"), budget, scratch,
            output="velocity", required=("state", "native", "time"))
        for key, edge in reachable.items():
            spans = edge.get("chunks", ())
            budget.charge(work=1 + len(spans))
            if not any(chunk == {"chunk": omitted, "kind": 6, "bytes": size} for chunk in spans):
                continue
            roster = _verify_parameter_bytes(reader, body, {key: edge}, budget, {})
            name = edge["owned_name"]
            return {"profile": "E01", "producerOperation": operation, "producerMechanism": producer,
                    "directOperation": "produce/" + label, "directMechanism": _export(reader, "produce/" + label),
                    "producerProgramSha256": producer_hash, "flowMechanism": flow, "flowProgramSha256": graph_hash,
                    "model": body["nativeModelRevision"], "parameter": name, "parameterSha256": roster[name]["sha256"],
                    "parameterBytes": roster[name]["bytes"], "removedDigest": omitted, "reachableParameter": True}
    fail("the missing byte span is not on the trained image velocity path")


def _style_body(reader, omitted, size):
    budget, namespace = reader.budget, reader.report()["namespace"]
    entry = _export(reader, "style.apply")
    with Allocation(budget) as scratch:
        body, program, program_hash = _program(reader, entry, scratch, "owned:knowledge-closure")
        if (body["contract"] != "asterion.style.apply/1" or body["bodyDigest"] != omitted or body["bodyBytes"] != size):
            fail("the omitted chunk is not the signed style.apply dispatcher")
        with reader.semantic_record("objects", _export(reader, "asterion.profile")) as root:
            if root is None or expect(root.field("type"), "text") != "asterion:profile":
                fail("missing signed Style profile")
            profile = root.field("payload")
            operations = profile.field("operations")
            if expect(operations.field("style.apply"), "text") != entry:
                fail("the actual Style profile selects another mechanism")
            rules = expect(profile.field("data").field("style").field("rules"), "map")
            budget.charge(work=len(rules) * (1 + len(expect(operations, "map"))))
            scratch.reserve(384 * (len(rules) + 1))
            learned = {expect(operations.field(expect(rule.field("mechanism"), "text")), "text")
                       for _, rule in rules if expect(rule.field("kind"), "text") == "owned-learned"}
        for operator, inputs in _invocations(program, namespace, budget, scratch):
            if (operator not in learned or not isinstance(inputs, dict) or inputs.get("op") != "record"
                    or not {"native", "protectedFeatures"} <= inputs.get("fields", {}).keys()):
                continue
            # The existing Knowledge constructor may bind the learned operator
            # directly or via its native-value adapter to a captured decoder.
            with reader.semantic_record("mechanisms", operator) as route:
                if route is None:
                    fail("missing learned Style operation")
                kind = expect(route.field("type"), "text")
            if kind == "owned:knowledge-closure":
                _, adapter, _ = _program(reader, operator, scratch, kind)
                target = next((name for name, args in _invocations(adapter, namespace, budget, scratch)
                               if isinstance(args, dict) and "captured_context" in args.get("fields", {})), None)
                if target is None:
                    continue
                kernel = "sequence.decode"
            elif kind == "owned:learned-closure":
                target, kernel = operator, "tensor.program"
            else:
                continue
            child, graph, graph_hash = _learned(reader, target, scratch, kernel)
            if kernel == "sequence.decode":
                reachable = _outputs_use_owned_parameters(graph.get("forward"), budget, scratch)
            else:
                reachable = _outputs_use_owned_parameters(graph, budget, scratch, output="native", required=("native",))
            key = next(iter(reachable))
            proof = _verify_parameter_bytes(reader, child, {key: reachable[key]}, budget, {})
            return {"profile": "K04", "operation": "style.apply", "mechanism": entry,
                    "programSha256": program_hash, "bodySha256": body["bodySha256"], "removedDigest": omitted,
                    "operator": operator, "learnedMechanism": target, "learnedProgramSha256": graph_hash,
                    "model": child["nativeModelRevision"], "parameterBytes": next(iter(proof.values()))["bytes"],
                    "learnedStyle": True}
    fail("no signed learned Style drawing operator is connected to the protected subject")


def observe(reader, profile, omitted, kind, size, action=None):
    report = reader.report()
    if (report["profile"] != profile or report["authority"] != "authorized-for-observation"
            or kind != 6 or not size):
        fail("the actual signed learned closure and typed bytes are required")
    if profile == "E01" and isinstance(action, str) and action:
        witness = _flow_weight(reader, action, omitted, size)
    elif profile == "K04" and action is None:
        witness = _style_body(reader, omitted, size)
    else:
        fail("missing or substituted production role")
    signatures = expect(reader.selected.document.root.field(2), "array")
    reader.budget.charge(work=32 * len(signatures))
    witness["producerKeys"] = [sha256(raw(row.field(0), 32)).hexdigest() for row in signatures]
    return witness


CACHE_OUTPUT = "d26-independent-compiled-cache"
DELETIONS = {"owned_weight_deletion_rejected", "cache_deletion_survives"}


def _allocated(task):
    if task.get("profile") != "E01":
        return set()
    return DELETIONS.intersection(task.get("workedObservations", {}).get("D26", {}))


def validate_d26_plan(tasks):
    """The scalar and unrelated domains cannot discharge the image checks."""
    required = set(DELETIONS)
    for task in tasks:
        for name in _allocated(task):
            actual = task["workedObservations"]["D26"][name]
            binding = task.get("instruments", {}).get(actual, {})
            if (task.get("gate") != "G13" or "D26" not in task.get("fixtures", ())
                    or binding.get("kind") != "exact" or binding.get("identity") != "D26/" + name):
                fail("the G13 image observation must use its actual independent deletion measurement")
            required.discard(name)
    if required:
        fail("missing signed E01 weight/Style or deleted device acceleration cache allocation")


def cache_scope(scope):
    if (not isinstance(scope, dict) or set(scope) != {"backend", "caseNonce", "requestSha256", "verificationKey"}
            or scope["backend"] not in ("vulkan", "qnn-htp")
            or any(not _digest(scope[field]) for field in ("caseNonce", "requestSha256", "verificationKey"))):
        fail("freeze the actual phone backend, independent Ed25519 key, case nonce and ordinary request digest")
    return dict(scope)


def verify_route(request, truth, frozen):
    allocated = _allocated(frozen)
    claims = frozen.get("workedObservations", {}).get("D26", {})
    if not allocated and (frozen.get("profile") != "E01" or not claims):
        return
    if "heldout_quality" in claims:
        from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
        review = truth.get("ProtectedReview", {})
        policy = review.get("reviewPolicy", {})
        if (not isinstance(request.get(TRIAL_ENROLLMENT_KEY), dict)
                or policy.get("blinded") is not True
                or policy.get("requiredArtifactIds") != ["produced"]
                or policy.get("metric") != "D26/heldout_quality"
                or policy.get("task") != frozen["identity"] or policy.get("evidence") != frozen["evidence"]
                or policy.get("independentGroup") != frozen["independent_group"]):
            fail("held-out quality needs independent blinded presentation of the actual produced PNG")
    experiment = request.get("experiments", {}).get("candidate", {})
    steps = experiment.get("steps", [])
    ordered = ["owned-visual", "owned-visual-original", "owned-character", "owned-style", "flow-coordinate",
               "missing-weight", "missing-style-body", "missing-cache", "start", "complete", "output", "construction"]
    if "missing-cache" not in truth.get("D26Omissions", {}):
        ordered.remove("missing-cache")
    fixed = {"visual", "visual-original", "character", "style"}
    if (not isinstance(steps, list) or [row.get("id") for row in steps if row.get("id") in ordered] != ordered
            or not fixed <= set(experiment.get("immutableReceivers", ()))
            or experiment.get("recovery", {}).get("startStep") != "start"
            or experiment.get("recovery", {}).get("completeStep") != "complete"
            or request.get("visualImageObservations", {}).get("candidate", {}).get("flat", {}).get("artifact") != "produced"):
        fail("visual omissions must precede the recoverable immutable action and actual PNG reopening")
    rows = {step["id"]: step for step in steps}
    for role in fixed:
        key = "owned-" + role
        if rows[key] != {"id": key, "kind": "closure", "file": role}:
            fail("a substituted baseline cannot supply the actual signed closure")
    omissions = truth.get("D26Omissions", {})
    for key in ("missing-weight", "missing-style-body", "missing-cache"):
        if key == "missing-cache" and key not in omissions and key not in rows:
            continue
        digest = omissions.get(key)
        expected = {"id": key, "kind": "closureVariant", "file": "style" if key == "missing-style-body" else "visual-original",
                    "variant": key, "omittedDigest": digest}
        if key == "missing-cache":
            expected["executionFileRole"] = "visual"
        if not _digest(digest) or rows[key] != expected:
            fail("the physical deletion must be the frozen byte of the actual source role")
    start = rows["start"].get("request", {})
    inputs = start.get("inputs", {})
    protected = truth.get("D26ProtectedFeatures")
    if (not isinstance(protected, list) or not protected
            or any(not isinstance(value, str) or not value for value in protected) or len(set(protected)) != len(protected)
            or not isinstance(inputs.get("styleSelection"), dict)
            or inputs["styleSelection"].get("protectedFeatures") != protected
            or not inputs.get("characterSelections") or not inputs.get("characterSources")
            or not inputs.get("styleKnowledgeSource") or rows["complete"].get("kind") != "completeDerivativeTask"
            or rows["complete"].get("file") != "visual"
            or rows["complete"].get("task") != {"observedStep": "start", "pointer": "/task/id"}):
        fail("the actual pinned Character, protected Style or completed E01 task is absent")
    for step, pointer in (("construction", "/construction"), ("output", "/outputs/0/object")):
        row = rows[step]
        if (row.get("file") != "visual" or row.get("request") != {"method": "nativeQuery", "operation": "get",
                "kind": "objects", "id": {"observedStep": "complete", "pointer": pointer}}):
            fail("the observation is not the selected native output of the same completed action")
    if "cache_deletion_survives" in allocated:
        return cache_scope(truth.get("D26PhoneCache"))


def observe_cache(result, scope, host, budget):
    """Reopen the independent device's actual signed comparison on every replay."""
    steps = result.native_state["steps"]
    flow = steps["missing-weight"]["result"]["d26Omission"]
    style = steps["missing-style-body"]["result"]["d26Omission"]
    return verify_device(scope, host, budget, source=steps["owned-visual"]["result"], dispatch=flow,
                         producer_keys=flow["producerKeys"] + style["producerKeys"], mime="image/png")


def verify_device(scope, host, budget, *, source, dispatch, producer_keys, mime, actual=None):
    """Reopen an independently signed built/warm/cold comparison, never a cache flag."""
    from .conformance import reserved, strict_json
    from .independent_package import verify_signature
    import os
    import stat

    if (not isinstance(host, dict) or set(host) != {"path", "verificationKey"}
            or host.get("verificationKey") != scope["verificationKey"]):
        fail("the independent device host did not allocate the pre-enrolled verification key")
    public = bytes.fromhex(scope["verificationKey"])
    if sha256(public).hexdigest() in producer_keys:
        fail("the qualification key must not also sign the candidate or Style")
    with os.fdopen(os.open(host["path"], os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) |
                           getattr(os, "O_NONBLOCK", 0)), "rb") as stream:
        before = os.fstat(stream.fileno())
        if not stat.S_ISREG(before.st_mode) or not 64 < before.st_size <= 65536 + 64:
            fail("the actual independently retained observation is absent or over budget")
        with reserved(budget, before.st_size * 40 + 65536):
            signed = stream.read(before.st_size + 1)
            after = os.fstat(stream.fileno())
            if (len(signed) != before.st_size or before.st_size != after.st_size
                    or before.st_mtime_ns != after.st_mtime_ns or before.st_ctime_ns != after.st_ctime_ns):
                fail("the independent cache observation changed during readback")
            verify_signature(public, signed[:64], b"ASTERION/d26-phone-cache/v1\0" + signed[64:], budget)
            witness = strict_json(signed[64:], budget)
            expected = {key: source[key] for key in ("namespace", "revision", "signedManifestChunk", "closureDigest")}
            expected.update(profile=dispatch["profile"], operation=dispatch["directOperation"], mechanism=dispatch["directMechanism"])
            if (witness.get("schema") != "asterion.wp04.d26-phone-cold-cache-observation/1"
                    or witness.get("signedSource") != expected or witness.get("processCachesDiscarded") is not True
                    or any(witness.get(key) != scope[key] for key in ("caseNonce", "requestSha256", "backend"))
                    or witness.get("persistentCacheRequired") is not False):
                fail("the removed physical cache or comparison does not match the same selected receiver")
            cache = witness["actualRemovedCache"]
            if not _digest(cache.get("sha256")) or type(cache.get("bytes")) is not int or not 0 < cache["bytes"] <= 64 << 20:
                fail("empty or unbound accelerator cache")
            baseline = witness["built"]["actualOutput"]
            if (baseline.get("mediaType") != mime or not _digest(baseline.get("sha256"))
                    or actual is not None and baseline != actual
                    or type(baseline.get("bytes")) is not int or not 20 < baseline["bytes"] <= 64 << 20):
                fail("invalid complete device artifact identity")
            for phase in ("built", "warm", "cold"):
                row = witness[phase]
                if (row["sourceRevision"] != source["revision"] or row["actualOutput"] != baseline
                        or type(row["actualAcceleratorCalls"]) is not int or row["actualAcceleratorCalls"] < 1):
                    fail("production bytes, enrolled source or actual device dispatch changed after removal")
            return {**witness, "signedReceiptSha256": sha256(signed).hexdigest()}

