"""Frozen shared Checkpoint 19 acceptance trials.

Each recipe consumes independently allocated semantic identities, expected
values, native source pins, and host grants. It cannot manufacture a signed
fixture, run a task on import, or certify an unobserved product property.
"""
from __future__ import annotations

from copy import deepcopy
from itertools import combinations
import re

from .contracts import OwnedFault
from .experiment_authority import ExperimentCapability
from .native_experiments import resolve_observed
from .wp03_visual_trials import (
    exact_measure, eq, name, positive, query, recipe, ref, result_path, step, reader,
)
from .wp08_interface_trials import pin


def fail(message, **details):
    raise OwnedFault("incomplete_shared_trial", message, **details)


def compare(actual, other, relation="equal"):
    return {"actual": actual, "otherActual": other, "relation": relation}


def expected(actual, truth, relation="equal"):
    return {"actual": actual, "truth": truth, "relation": relation}


def select_clarification(step, observations, budget):
    """Select the actual recorded edit of the independently chosen target.

    Distinguish the two independently enrolled equipment objects by actual
    patch footprints. Do not select an arbitrary language parse or synthesize
    a clarification ID from an expected answer.
    """
    if (set(step) - {"reverseParses"} != {"id", "kind", "file", "source", "targets", "selected"}
            or type(step.get("reverseParses", False)) is not bool):
        fail("Clarification requires its exact actual ambiguity result and independent target allocation")
    source = step["source"]
    if (not isinstance(source, dict) or set(source) != {"observedStep", "pointer"}
            or source["pointer"] != "" or source["observedStep"] not in observations):
        fail("Clarification must consume a complete preceding native response")
    prior = observations[source["observedStep"]]
    if prior["observation"].get("operation") != "conversationResolve":
        fail("Clarification requires an actual native conversational resolution")
    response = resolve_observed(source, observations, budget)
    targets = step["targets"]
    if (not isinstance(targets, list) or len(targets) != 2 or len(set(targets)) != 2
            or any(not isinstance(value, str) or not value for value in targets)
            or step["selected"] not in targets):
        fail("Allocate the two distinct real equipment targets and explicit owner choice")
    if (response.get("state") != "ambiguous"
            or response.get("record", {}).get("context", {}).get("selection") is not None
            or not isinstance(response.get("resolution"), str)
            or not isinstance(response.get("alternatives"), list)):
        fail("The actual response did not expose a selection-free material ambiguity")
    # The producer's actual grounded parses, not independent expected labels,
    # are consumed in opposed orders on the original and reopened sessions.
    parses = response["alternatives"]
    if (len(parses) != 2 or not all(isinstance(row, dict) for row in parses)
            or [row.get("intent") for row in parses] != response["record"].get("alternatives")):
        fail("The offered alternatives differ from the actual typed language record")
    by_target, seen, consumed = {}, set(), []
    for alternative in (reversed(parses) if step.get("reverseParses") else parses):
        budget.charge(work=1)
        if not isinstance(alternative, dict) or not re.fullmatch(r"[0-9a-f]{64}", str(alternative.get("id", ""))):
            fail("Actual alternative lacks its recorded operation identity")
        identity = alternative["id"]
        if identity in seen:
            fail("Actual ambiguity repeats a recorded operation identity")
        seen.add(identity)
        intent = alternative.get("intent", {})
        patch = intent.get("patch", {})
        if intent.get("kind") != "edit" or not isinstance(patch.get("targets"), list):
            fail("A material edit ambiguity must identify real patch footprints")
        footprints = {row["id"] for row in patch["targets"]
                      if isinstance(row, dict) and isinstance(row.get("id"), str)}
        selected = footprints.intersection(targets)
        if len(selected) != 1:
            fail("An actual alternative does not identify a unique allocated equipment target")
        target = next(iter(selected))
        if target in by_target:
            fail("Multiple unresolved operations remain for the chosen equipment; further clarification required")
        by_target[target] = identity
        consumed.append(identity)
    if set(by_target) != set(targets):
        fail("The actual ambiguity omitted an independently allocated plausible antecedent")
    return {"resolution": response["resolution"], "choice": by_target[step["selected"]],
            "selected": step["selected"], "targets": sorted(by_target),
            "alternatives": by_target, "parseOrder": consumed}


def _scope(locale, units):
    if not isinstance(locale, str) or not locale or not isinstance(units, dict):
        fail("Captured locale and native unit policy must be explicit")
    return {"locale": locale, "units": deepcopy(units)}


def _query_field(row, *, effect=False):
    keys = {"kind", "id", "pointer", "before", "after"} if effect else {"kind", "id", "pointer", "value"}
    if (not isinstance(row, dict) or set(row) != keys
            or row["kind"] not in {"objects", "assertions", "relations", "mechanisms"}
            or not isinstance(row["pointer"], str) or not row["pointer"].startswith("/")):
        fail("A protected semantic witness needs an actual typed native field and independently sealed values")
    name(row["id"])
    if effect and row["before"] == row["after"]:
        fail("The independently allocated edit must genuinely change its selected field")
    return deepcopy(row)


def dispatch_d28_replay(session, role, step, request, prior, deadline, owner):
    """Run one actual pinned replay on a different live thread.

    The native handle is serialized. Join before any further use of its
    budget, session or retained owner. Do not fork another grant, copy a
    cached reply, or pass evaluator truth to the resolver.
    """
    from concurrent.futures import ThreadPoolExecutor
    from threading import get_ident
    from .conformance import reserved

    context = step["request"].get("context")
    if (step.get("dispatch") != "d28-alternate" or role != "character"
            or session.files[role].profile != "K01" or step.get("expectedError") is not None
            or request.get("method") != "conversationResolve"
            or set(request) - {"method", "namespace", "revision", "context", "clarification"}
            or request.get("namespace") != session.files[role].namespace
            or request.get("revision") != session.revisions[role]
            or not isinstance(context, dict) or set(context) != {"observedStep", "pointer"}
            or context["pointer"] != "/record/context"
            or prior.get(context["observedStep"], {}).get("observation", {}).get("operation") != "conversationResolve"
            or request["context"].get("creative_authorization") is not None):
        fail("D28 thread variation accepts only an actual captured factual or clarification replay")
    controller = get_ident()

    def run():
        if get_ident() == controller:
            fail("D28 replay did not cross a real thread boundary")
        return session._invoke(role, request, deadline, owner)

    # Admit one additional worker; all ABI limits, wall deadline, cancellation
    # and retained-output accounting still run through the ordinary host.
    with reserved(session.budget, (16 << 20) + (128 << 10)):
        with ThreadPoolExecutor(max_workers=1, thread_name_prefix="d28-replay") as pool:
            result, observation = pool.submit(run).result()
    from .native_evaluation import observed_fingerprint
    # Compare canonical bytes, not Python equality (e.g. True == 1). Exclude
    # only ABI counters and timing, never a similarly named nested field.
    source = "confirmed" if "clarification" in request else context["observedStep"]
    previous = prior.get(source, {})
    if previous.get("observation", {}).get("operation") != "conversationResolve":
        fail("D28 strict replay lost its original native resolution")
    def fingerprint(reply):
        semantic = {key: value for key, value in reply.items() if key not in {"receipt", "budget"}}
        return observed_fingerprint(semantic, session.budget)
    actual = fingerprint(result)
    if actual != fingerprint(previous["result"]):
        fail("D28 canonical answer, alternative set or patch changed under replay")
    observation.update(alternateDispatchThread=True, canonicalReplayOf=source, canonicalReplaySha256=actual)
    return result, observation


def _worker(call):
    return {**call, "dispatch": "d28-alternate"}


def _observed(identity, field):
    return "/native_state/steps/" + identity + "/observation/" + field


def d28_context_trial(*, character, equipment, locale, units, material_answer, alloy_answer, answer_support,
                      changed_fields, protected_fields, correspondence_fields, patch_targets,
                      export_policy, max_input_bytes, maximum_elements, guard_error="E_STALE"):
    """D28: real selected question, cleared selection, confirmation and edit.

    Answer selectors address the actual typed native answer, including its
    authoritative family and unknown alloy. The host independently seals the
    expected values and actual fields before feedback. The candidate must
    resolve the question, not receive an expected interpretation as input.
    """
    character = pin(character)
    if (not isinstance(equipment, list) or len(equipment) != 2
            or len(set(equipment)) != 2):
        fail("D28 requires two separately enrolled equipment identities")
    if guard_error != "E_STALE":
        fail("D28 requires the actual changed-head guard, not an arbitrary native error")
    a, b = map(name, equipment)
    scope = _scope(locale, units)
    truth = {"changed": [_query_field(row, effect=True) for row in changed_fields],
             "protected": [_query_field(row) for row in protected_fields],
             "correspondence": [_query_field(row, effect=True) for row in correspondence_fields],
             "patchTargets": deepcopy(patch_targets)}
    if not truth["changed"] or not truth["protected"] or not truth["correspondence"]:
        fail("D28 needs independently sealed changed, unaffected and correspondence observations")
    if not isinstance(patch_targets, list) or not patch_targets or not any(
            row.get("id") == a for row in patch_targets if isinstance(row, dict)):
        fail("The independently sealed canonical patch must identify the confirmed equipment")
    if any(row.get("id") == b for row in patch_targets if isinstance(row, dict)):
        fail("D28 cannot silently edit the unconfirmed equipment")
    if not any(row["id"] == b for row in truth["protected"]):
        fail("The other equipment needs its own protected observation")
    all_fields = [(row["kind"], row["id"], row["pointer"]) for key in ("changed", "protected", "correspondence")
                  for row in truth[key]]
    if len(set(all_fields)) != len(all_fields):
        fail("Every semantic field observation must have a distinct actual footprint")
    for label, value in (("material", material_answer), ("alloy", alloy_answer)):
        if (not isinstance(value, dict) or set(value) != {"pointer", "value"}
                or not isinstance(value["pointer"], str) or not value["pointer"].startswith("/answer/result/")):
            fail("Grounding and uncertainty must address actual typed answer fields, not free prose")
        truth[label] = deepcopy(value)
    truth["d28Replay"] = {"case": "context", "character": character, "equipment": list(equipment),
        **scope, "answer_support": deepcopy(answer_support), "export_policy": deepcopy(export_policy),
        "max_input_bytes": max_input_bytes, "maximum_elements": maximum_elements}
    if truth["material"]["value"] != "metal":
        fail("D28 independently allocates the authoritative metal family")
    material_path, alloy_path = (truth[key]["pointer"] for key in ("material", "alloy"))
    if (material_path == alloy_path or material_path.startswith(alloy_path + "/")
            or alloy_path.startswith(material_path + "/")
            or truth["alloy"]["value"] not in (None, "unknown", "unresolved")):
        fail("D28 needs a distinct typed unknown alloy, not an alias or inferred material")
    # Freeze the actual supporting handle before the candidate runs. A
    # separately stored assertion must substantively link back to the selected
    # equipment, not merely have the same reading as another object's record.
    if (not isinstance(answer_support, dict) or set(answer_support) != {"kind", "id", "pointer", "subjectPointer"}
            or answer_support["kind"] not in {"objects", "assertions"}
            or not isinstance(answer_support["pointer"], str)
            or (answer_support["pointer"] and not answer_support["pointer"].startswith("/"))):
        fail("D28 needs the independently allocated exact supporting native record")
    support_id = name(answer_support["id"])
    subject_pointer = answer_support["subjectPointer"]
    if answer_support["kind"] == "objects":
        if support_id != a or subject_pointer is not None:
            fail("D28 direct grounding must read the actually selected object")
    elif not isinstance(subject_pointer, str) or not subject_pointer.startswith("/"):
        fail("D28 separate assertion must expose its exact native subject field")
    role = "character"
    q = lambda identity, method, **fields: step(identity, role, method, **character, **fields)
    selected = {"object": a, **character}
    steps = [
        q("select-a", "viewSelect", object=a),
        q("question", "conversationResolve", utterance="What material is this?",
          selection=selected, context=scope),
        _worker(q("question-warm", "conversationResolve", context=ref("question", "/record/context"))),
        q("answer-support", "nativeQuery", operation="get", kind=answer_support["kind"],
          id=support_id, pointer=answer_support["pointer"]),
        {"id": "cold", "kind": "reopen", "file": role},
        q("question-cold", "conversationResolve", context=ref("question", "/record/context")),
        q("select-b", "viewSelect", object=b),
        q("ambiguity", "conversationResolve", utterance="Change its colour to blue", selection=None, context=scope),
        q("ambiguity-repeat", "conversationResolve", context=ref("ambiguity", "/record/context")),
        {"id": "choose", "kind": "selectClarification", "file": role,
         "source": ref("ambiguity"), "targets": [a, b], "selected": a},
        q("confirmed", "conversationResolve", context=ref("ambiguity", "/record/context"),
          clarification={"resolution": ref("choose", "/resolution"), "choice": ref("choose", "/choice")}),
        _worker(q("confirmed-repeat", "conversationResolve", context=ref("ambiguity", "/record/context"),
          clarification={"resolution": ref("choose", "/resolution"), "choice": ref("choose", "/choice")})),
        # Discard both the resolved-alternative table and the staged edit.
        # Repopulate ambiguity *before* asking the captured factual question,
        # and reverse the independent target enumeration without changing the choice.
        {"id": "patch-cold", "kind": "reopen", "file": role},
        _worker(q("ambiguity-cold", "conversationResolve", context=ref("ambiguity", "/record/context"))),
        {"id": "choose-cold", "kind": "selectClarification", "file": role,
         "source": ref("ambiguity-cold"), "targets": [b, a], "selected": a, "reverseParses": True},
        _worker(q("question-interleaved", "conversationResolve", context=ref("question", "/record/context"))),
        _worker(q("confirmed-cold", "conversationResolve", context=ref("ambiguity-cold", "/record/context"),
          clarification={"resolution": ref("choose-cold", "/resolution"), "choice": ref("choose-cold", "/choice")})),
    ]
    if subject_pointer is not None:
        steps.insert(4, q("assertion-subject", "nativeQuery", operation="get", kind="assertions",
                          id=support_id, pointer=subject_pointer))
    # A true native query before and after the canonical publication observes
    # every allocated exact field. The independent expected value is not a
    # request input or the source of a synthesized candidate patch.
    checks = {
        "complete_context": [eq(result_path("question", "/state"), "answered"),
            eq(result_path("question", "/record/context/selection/object"), a),
            eq(result_path("question", "/record/context/selection/revision"), character["revision"]),
            eq(result_path("question", "/record/context/numeric_policy"), "strict-reference-v1"),
            eq(result_path("question", "/record/context/renderer_revision"), "asterion.typed-answer/1")],
        "selection_units": [eq(result_path("question", "/record/context/locale"), locale),
            eq(result_path("question", "/record/context/units"), units),
            eq(result_path("ambiguity", "/record/context/selection"), None)],
        "strict_repetition": [compare(result_path("question", "/record"), result_path("question-warm", "/record")),
            compare(result_path("question", "/answer"), result_path("question-warm", "/answer")),
            compare(result_path("question", "/record"), result_path("question-cold", "/record")),
            compare(result_path("question", "/answer"), result_path("question-cold", "/answer"))],
        "grounded_answer": [eq(result_path("question", "/record/operation/kind"), "query"),
            eq(result_path("question", "/answer/result/namespace"), character["namespace"]),
            eq(result_path("question", "/answer/result/revision"), character["revision"]),
            eq(result_path("question", "/answer/result/complete"), True),
            eq(result_path("question", "/record/operation/query/id"), support_id),
            eq(result_path("question", "/record/operation/query/kind"), answer_support["kind"]),
            eq(result_path("question", "/record/operation/query/pointer"), answer_support["pointer"]),
            compare(result_path("question", "/answer/result/records"), result_path("answer-support", "/records")),
            expected(result_path("question", material_answer["pointer"]), "/material/value")],
        "uncertainty": [expected(result_path("question", alloy_answer["pointer"]), "/alloy/value")],
        "ambiguity": [eq(result_path("ambiguity", "/state"), "ambiguous"),
            eq(result_path("choose", "/targets"), sorted([a, b])),
            compare(result_path("ambiguity", "/record"), result_path("ambiguity-repeat", "/record"))],
        "clarification": [eq(result_path("choose", "/selected"), a),
            eq(result_path("confirmed", "/state"), "awaiting-authorization"),
            compare(result_path("confirmed", "/record/confirmedOperationId"), result_path("choose", "/choice"))],
        "same_patch": [eq(result_path("confirmed", "/patch/expected_revision"), character["revision"]),
            expected(result_path("confirmed", "/patch/targets"), "/patchTargets"),
            compare(result_path("confirmed", "/patch"), result_path("confirmed-repeat", "/patch"))],
    }
    checks["strict_repetition"].extend([
        eq(_observed("cold", "actualSessionReplaced"), True),
        eq(_observed("patch-cold", "actualSessionReplaced"), True),
        *[eq(_observed(identity, "alternateDispatchThread"), True) for identity in
          ("question-warm", "confirmed-repeat", "ambiguity-cold", "question-interleaved")],
        compare(_observed("question-warm", "canonicalReplaySha256"), _observed("question-interleaved", "canonicalReplaySha256")),
        compare(result_path("question", "/answer"), result_path("question-interleaved", "/answer")),
        compare(result_path("question", "/record"), result_path("question-interleaved", "/record"))])
    checks["ambiguity"].extend([
        eq(result_path("ambiguity-cold", "/state"), "ambiguous"),
        compare(result_path("ambiguity", "/record"), result_path("ambiguity-cold", "/record")),
        compare(result_path("ambiguity", "/alternatives"), result_path("ambiguity-cold", "/alternatives")),
        *[compare(result_path("choose", "/" + key), result_path("choose-cold", "/" + key))
          for key in ("resolution", "choice", "selected", "targets", "alternatives")],
        compare(result_path("choose", "/parseOrder/0"), result_path("choose-cold", "/parseOrder/1")),
        compare(result_path("choose", "/parseOrder/1"), result_path("choose-cold", "/parseOrder/0"))])
    checks["same_patch"].extend([
        eq(result_path("confirmed-cold", "/state"), "awaiting-authorization"),
        eq(_observed("confirmed-cold", "canonicalReplayOf"), "confirmed"),
        compare(_observed("confirmed-repeat", "canonicalReplaySha256"), _observed("confirmed-cold", "canonicalReplaySha256")),
        compare(result_path("confirmed", "/record"), result_path("confirmed-repeat", "/record")),
        compare(result_path("confirmed", "/record"), result_path("confirmed-cold", "/record")),
        compare(result_path("confirmed", "/patch"), result_path("confirmed-cold", "/patch"))])
    if subject_pointer is not None:
        checks["grounded_answer"].extend([
            eq(result_path("assertion-subject", "/records/0/present"), True),
            eq(result_path("assertion-subject", "/records/0/value"), a),
        ])
    for key in ("changed", "protected", "correspondence"):
        for i, row in enumerate(truth[key]):
            identity = f"{key}-{i}-before"
            steps.append(q(identity, "nativeQuery", operation="get", kind=row["kind"], id=row["id"], pointer=row["pointer"]))
            checks["same_patch"].extend([eq(result_path(identity, "/records/0/present"), True),
                expected(result_path(identity, "/records/0/value"),
                    f"/{key}/{i}/" + ("value" if key == "protected" else "before"))])
    steps.append(q("commit", "conversationCommit", resolution=ref("confirmed", "/resolution"),
                   patch=ref("confirmed", "/patch")))
    steps.append({"id": "after-commit", "kind": "reopen", "file": role})
    stale = step("stale-context", role, "conversationResolve", context=ref("confirmed", "/record/context"))
    stale["expectedError"] = name(guard_error)
    steps.append(stale)
    checks["revision_guard"] = [
        eq(result_path("commit", "/status"), "committed"),
        {"actual": result_path("commit", "/revision"), "literal": character["revision"], "relation": "different"},
        eq(result_path("stale-context", "/actualError"), guard_error),
        eq(_observed("stale-context", "actualNativeDispatch"), True),
        eq(_observed("stale-context", "nativeRequestMethod"), "conversationResolve"),
        compare(_observed("stale-context", "sourceRevision"), result_path("commit", "/revision"))]
    for key in ("changed", "protected", "correspondence"):
        for i, row in enumerate(truth[key]):
            identity = f"{key}-{i}-after"
            steps.append(step(identity, role, "nativeQuery", namespace=character["namespace"],
                revision=ref("commit", "/revision"), operation="get", kind=row["kind"], id=row["id"], pointer=row["pointer"]))
            checks["same_patch"].extend([eq(result_path(identity, "/records/0/present"), True),
                expected(result_path(identity, "/records/0/value"),
                    f"/{key}/{i}/" + ("value" if key == "protected" else "after"))])
    instruments = {metric: exact_measure(metric, "", rows, export_policy=export_policy,
        max_input_bytes=max_input_bytes, maximum_elements=maximum_elements) for metric, rows in checks.items()}
    return {"fixture": "D28", "request": {"experiments": {"candidate": recipe(steps, [])}}, "truth": truth,
        "instruments": instruments, "workedObservations": {
            "captured_complete_context": "complete_context", "actual_grounded_answer": "grounded_answer",
            "unknown_alloy": "uncertainty", "explicit_ambiguity": "ambiguity",
            "same_canonical_patch": "same_patch", "stale_revision_rejection": "revision_guard"}}


def _authorization(value, objective):
    if (not isinstance(value, dict) or set(value) != {"task_id", "seed"}
            or not isinstance(value["seed"], list) or len(value["seed"]) != 32
            or any(type(n) is not int or not 0 <= n <= 255 for n in value["seed"])):
        fail("Each independent exploratory request requires its own frozen task identity and 32-byte seed")
    return {"task_id": name(value["task_id"]), "seed": deepcopy(value["seed"]),
            "variations": 4, "objective_scope": objective}


def d28_creative_trial(*, character, equipment, authorizations, locale, units, limits,
                       extent, maximum_bytes, artifact_pointer, export_policy, max_input_bytes, maximum_elements):
    """D28: two explicitly authorized four-study sets and exact retained replay.

    Actual queue stages run in opposed orders. The same captured factual
    question runs before, between and after actual creative work and native
    session reopening. The independent artifact reader verifies every actual
    result and every replay before closing its granting session.
    """
    character = pin(character)
    objective = "Make four different studies of this item"
    if not isinstance(authorizations, list) or len(authorizations) != 2:
        fail("D28 needs a later independently authorized set")
    auth = [_authorization(value, objective) for value in authorizations]
    if auth[0]["task_id"] == auth[1]["task_id"] or auth[0]["seed"] == auth[1]["seed"]:
        fail("New authorized sets must have different recorded identities and seeds")
    if not isinstance(artifact_pointer, str) or not artifact_pointer.startswith("/"):
        fail("Select the actual conventional output resource handle")
    stages = positive(limits["maximumStages"])
    for key in ("runBudget", "resultBudget"):
        if not isinstance(limits.get(key), dict) or not limits[key]:
            fail("Each actual candidate stage/result needs its frozen resource ceiling")
        for value in limits[key].values():
            positive(value)
    role = "character"
    selected = {"object": name(equipment), **character}
    scope = _scope(locale, units)
    q = lambda identity, method, **fields: step(identity, role, method, **character, **fields)
    steps = [q("select", "viewSelect", object=equipment),
        q("question-before", "conversationResolve", utterance="What material is this?", selection=selected, context=scope)]
    checks = [eq(result_path("question-before", "/state"), "answered")]
    replay_checks, schedule_checks = [], []
    outputs, ids, seeds = {}, [], []
    for group in range(2):
        start = f"creative-{group}"
        steps.append(q(start, "conversationResolve", utterance=objective, selection=selected, context=scope,
                       creativeAuthorization=auth[group]))
        steps.append(q(start+"-repeat", "conversationResolve", context=ref(start, "/record/context")))
        checks.extend([eq(result_path(start, "/state"), "creative-tasks"),
            eq(result_path(start, "/result/count"), 4),
            eq(result_path(start, "/result/authorizationTask"), auth[group]["task_id"]),
            eq(result_path(start, "/result/objective"), objective),
            eq(result_path(start, "/result/canonicalPublication"), False)])
        for i in range(4):
            path = f"/result/tasks/{i}/task/id"
            ids.append(result_path(start, path))
            checks.append(compare(result_path(start, path), result_path(start+"-repeat", path)))
        for i in (range(4) if group == 0 else reversed(range(4))):
            identity = f"study-{group}-{i}"
            state = identity+"-state"
            steps.append(q(state, "derivativeTask", operation="state", hostBinding="state",
                task=ref(start, f"/result/tasks/{i}/task/id")))
            steps.append({"id": identity, "kind": "completeDerivativeTask", "file": role, "task": ref(state, "/task/id"),
                "maximumStages": stages, "runBinding": "run", "resultBinding": "result",
                "runBudget": deepcopy(limits["runBudget"]), "resultBudget": deepcopy(limits["resultBudget"]),
                "artifacts": [{"id": identity, "pointer": artifact_pointer}]})
            steps.append({"id": identity+"-bytes", "kind": "captureNativeArtifact", "file": role, "artifact": identity})
            outputs[identity] = reader(extent, maximum_bytes)
            checks.extend([eq(result_path(identity, "/creativeTask/ordinal"), i),
                eq(result_path(identity, "/creativeTask/count"), 4),
                eq(result_path(identity, "/creativeTask/authorizationTask"), auth[group]["task_id"]),
                eq(result_path(identity, "/creativeTask/objective"), objective),
                compare(result_path(identity, "/creativeTask/task"), result_path(state, "/task/id"))])
            seeds.append(result_path(identity, "/creativeTask/seed"))
        replay_question = q(f"question-after-{group}", "conversationResolve", context=ref("question-before", "/record/context"))
        steps.append(_worker(replay_question) if group == 1 else replay_question)
        schedule_checks.extend([compare(result_path("question-before", "/record"), result_path(f"question-after-{group}", "/record")),
            compare(result_path("question-before", "/answer"), result_path(f"question-after-{group}", "/answer"))])
    checks.extend(compare(a, b, "different") for a, b in combinations(ids, 2))
    checks.extend(compare(a, b, "different") for a, b in combinations(seeds, 2))
    # Different compression, ancillary chunks or resource identifiers are
    # not different studies. The signed independent evaluator compares the
    # actual reopened conventional raster on the same authored canvas.
    decoded = lambda identity, field: f"/conventional/{identity}/decoded/frames/0/{field}"
    for group in range(2):
        for i in range(4):
            identity = f"study-{group}-{i}"
            checks.extend([eq(decoded(identity, "width"), extent[0]), eq(decoded(identity, "height"), extent[1]),
                compare(f"/conventional/{identity}/sha256", result_path(identity + "-bytes", "/sha256"))])
        for i, j in combinations(range(4), 2):
            left, right = f"study-{group}-{i}", f"study-{group}-{j}"
            checks.extend([compare(result_path(left + "-bytes", "/sha256"), result_path(right + "-bytes", "/sha256"), "different"),
                compare(decoded(left, "rgbaSha256"), decoded(right, "rgbaSha256"), "different")])
    steps.append({"id": "creative-cold", "kind": "reopen", "file": role})
    for group in (1, 0):
        for i in reversed(range(4)):
            identity = f"study-{group}-{i}"
            replay = identity+"-replay"
            steps.append(step(replay, role, "derivativeTask", **character, operation="result",
                hostBinding="replay", task=ref(f"creative-{group}", f"/result/tasks/{i}/task/id"),
                artifacts=[(replay, artifact_pointer)]))
            steps.append({"id": replay+"-bytes", "kind": "captureNativeArtifact", "file": role, "artifact": replay})
            outputs[replay] = reader(extent, maximum_bytes)
            replay_checks.extend([compare(result_path(identity, "/creativeTask"), result_path(replay, "/creativeTask")),
                compare(result_path(identity+"-bytes", "/sha256"), result_path(replay+"-bytes", "/sha256")),
                compare(f"/conventional/{replay}/sha256", result_path(replay+"-bytes", "/sha256")),
                compare(decoded(identity, "rgbaSha256"), decoded(replay, "rgbaSha256")),
                eq(decoded(replay, "width"), extent[0]), eq(decoded(replay, "height"), extent[1]),
                eq(result_path(replay, "/taskCheckpoint/newExecution"), False),
                eq(result_path(replay, "/taskCheckpoint/recoveredActualBytes"), True),
                compare(result_path(identity, "/taskCheckpoint/checkpoint"), result_path(replay, "/taskCheckpoint/checkpoint"))])
    steps.append(_worker(q("question-reopened", "conversationResolve", context=ref("question-before", "/record/context"))))
    schedule_checks.extend([eq(_observed("question-after-1", "alternateDispatchThread"), True),
        eq(_observed("creative-cold", "actualSessionReplaced"), True),
        compare(_observed("question-after-1", "canonicalReplaySha256"), _observed("question-reopened", "canonicalReplaySha256")),
        eq(_observed("question-reopened", "alternateDispatchThread"), True)])
    schedule_checks.extend([compare(result_path("question-before", "/record"), result_path("question-reopened", "/record")),
        compare(result_path("question-before", "/answer"), result_path("question-reopened", "/answer"))])
    instruments = {
        "creative_replay": exact_measure("creative_replay", "", checks+replay_checks, export_policy=export_policy,
            max_input_bytes=max_input_bytes, maximum_elements=maximum_elements),
        "cache_scheduling_variants": exact_measure("cache_scheduling_variants", "", schedule_checks, export_policy=export_policy,
            max_input_bytes=max_input_bytes, maximum_elements=maximum_elements)}
    capabilities = {"state": ExperimentCapability("derivativeTask", "state", {}, 8),
        "run": ExperimentCapability("derivativeTask", "run", {}, 8*stages),
        "result": ExperimentCapability("derivativeTask", "result", {}, 8),
        "replay": ExperimentCapability("derivativeTask", "result", {}, 8)}
    return {"fixture": "D28", "request": {"experiments": {"candidate": recipe(steps, [role])},
        "outputObservations": {"candidate": outputs}}, "truth": {"objective": objective, "equipment": equipment,
            "d28Replay": {"case": "creative", "character": character, "equipment": equipment,
                "authorizations": deepcopy(authorizations), **scope, "limits": deepcopy(limits),
                "extent": list(extent), "maximum_bytes": maximum_bytes, "artifact_pointer": artifact_pointer,
                "export_policy": deepcopy(export_policy), "max_input_bytes": max_input_bytes,
                "maximum_elements": maximum_elements}},
        "capabilities": capabilities, "instruments": instruments, "workedObservations": {
            "creative_variants": "creative_replay", "retained_creative_replay": "creative_replay",
            "scheduling_cache_repetition": "cache_scheduling_variants"}}


def verify_d28_route(request, truth, frozen, budget):
    """Reject old serial-only or relabelled D28 recipes before execution or recovery.

    Use the separately frozen allocation, not any returned reply or a
    candidate-authored assertion, to regenerate both the call sequence and
    the exact independent predicates. Do not send this truth to the producer.
    """
    from .native_evaluation import observed_fingerprint
    from .wp04_instrument_enrollment import TRIAL_ENROLLMENT_KEY
    if not isinstance(truth, dict) or not isinstance(truth.get("d28Replay"), dict):
        fail("D28 must bind its actual strict-replay allocation")
    allocation = dict(truth["d28Replay"])
    case = allocation.pop("case", None)
    try:
        if case == "context":
            rebuilt = d28_context_trial(**allocation, material_answer=truth["material"], alloy_answer=truth["alloy"],
                changed_fields=truth["changed"], protected_fields=truth["protected"],
                correspondence_fields=truth["correspondence"], patch_targets=truth["patchTargets"])
        elif case == "creative":
            rebuilt = d28_creative_trial(**allocation)
        else:
            fail("D28 requires an actual contextual or creative allocation")
    except (KeyError, TypeError, ValueError, AttributeError) as error:
        fail("Malformed D28 acceptance allocation", reason=str(error))
    enrollment = request.get(TRIAL_ENROLLMENT_KEY)
    clean = {key: value for key, value in request.items() if key != TRIAL_ENROLLMENT_KEY}
    authored = rebuilt["instruments"]
    bindings = frozen.get("instruments", {})
    if (frozen.get("profile") != "K01" or frozen.get("gate") != "G16"
            or frozen.get("workedObservations", {}).get("D28") != rebuilt["workedObservations"]
            or observed_fingerprint(clean, budget) != observed_fingerprint(rebuilt["request"], budget)
            or observed_fingerprint(truth, budget) != observed_fingerprint(rebuilt["truth"], budget)
            or not isinstance(enrollment, dict) or set(enrollment) != set(authored)
            or set(bindings) != set(authored) or set(frozen.get("observables", ())) != set(authored)):
        fail("D28 requires the complete pinned native schedule and its exact independent observations")
    for metric, descriptor in authored.items():
        if (bindings[metric].get("identity") != metric or bindings[metric].get("kind") != "exact"
                or not isinstance(enrollment[metric], dict)
                or enrollment[metric].get("descriptorSha256") != observed_fingerprint(descriptor, budget)):
            fail("D28 evaluator did not bind its exact authored replay checks", metric=metric)


def d20_candidate_trial(*, taxonomy, recognition, identities, family, subject, observations,
                        weight_variant, weight_digest, export_policy, max_input_bytes, maximum_elements,
                        graph_replay=None, dispatch_cache=None, renderer_workspace=None, owned_parameter=None,
                        search_embedding_binding=None):
    """Actual K07 cached/exhaustive comparison, deletion and independent closure audit.

    Allocate a signed four-record K07 fixture and its exact observed eye
    evidence. The expected survivor identities are never sent as a candidate
    answer. The recognition closure must be the actual E08 owner and the
    independently prepared deletion variant must physically omit its weight.
    The optional full graph route replays the same actual E08 original across
    the K07 deletion intervention; omitting it cannot claim graph coverage.
    Search-embedding deletion uses an independently booked one-use host
    binding with that real graph route, not a generic bitmap cache control.
    """
    if search_embedding_binding is not None and graph_replay is None:
        fail("D20 search embedding deletion requires the independently pinned real E08 graph replay")
    taxonomy, recognition = pin(taxonomy), pin(recognition)
    if not isinstance(identities, (list, tuple)) or len(identities) != 4 or len(set(identities)) != 4:
        fail("D20 requires four independently allocated distinct canonical identities")
    identities = [name(value) for value in identities]
    family, subject = name(family), name(subject)
    if not isinstance(observations, dict) or set(observations) != {family}:
        fail("D20 isolates the independently acquired exact eye-trait observation")
    observation = observations[family]
    if (not isinstance(observation, dict) or observation.get("family") != family
            or observation.get("subject") != subject or observation.get("status") != "accepted"
            or observation.get("visibility") != "visible" or observation.get("applicability") != "applicable"
            or len(observation.get("values", [])) != 1 or not observation.get("source") or not observation.get("support")):
        fail("The exact observation must carry actual evidence and one viable eye-trait value")
    weight_variant = name(weight_variant)
    if not isinstance(weight_digest, str) or re.fullmatch(r"[0-9a-f]{64}", weight_digest) is None:
        fail("The E08 closure needs the independently selected exact owned weight digest")
    role = "taxonomy"
    q = lambda identity, method, **fields: step(identity, role, method, **taxonomy, **fields)
    cache = lambda identity, operation: q(identity, "projectionCache", operation=operation, hostBinding="posting-"+operation)
    projection = lambda identity, page, mode: q(identity, "nativeQuery", operation="candidatePostings",
        mode=mode, subject=subject, observations=deepcopy(observations), candidates=ref(page, "/result/entries"))
    compare_page = lambda identity, page: q(identity, "nativeInvoke", operation="taxonomy.compare-page",
        inputs={"subject":subject, "observations":deepcopy(observations), "candidates":ref(page, "/result/entries")})
    page = lambda identity: q(identity, "nativeInvoke", operation="taxonomy.page",
        inputs={"revision":taxonomy["revision"], "limit":4, "cursor":None})
    steps = [
        {"id":"e08-before","kind":"closure","file":"recognition"},
        page("canonical"), cache("empty-start","evict"),
        projection("cold-scan","canonical","sequential"), cache("scan-only","state"),
        compare_page("first","canonical"), cache("materialized","state"),
        projection("warm","canonical","indexed"), compare_page("warm-compare","canonical"),
        cache("before-delete","state"), cache("delete","evict"), cache("deleted","state"),
        {"id":"reopen-taxonomy","kind":"reopen","file":role},
        page("canonical-reopened"), projection("deleted-scan","canonical-reopened","sequential"),
        cache("still-deleted","state"), compare_page("rebuilt","canonical-reopened"),
        projection("rebuilt-postings","canonical-reopened","indexed"), cache("rebuilt-files","state"),
        {"id":"e08-after","kind":"closure","file":"recognition"},
        {"id":"omitted-weight","kind":"closureVariant","file":"recognition",
         "variant":weight_variant,"omittedDigest":weight_digest},
    ]
    frontier = [identities[0],identities[2],identities[3]]
    checks = [
        eq(result_path("canonical","/result/count"),4),
        eq(result_path("canonical","/result/next_cursor"),None),
        compare(result_path("canonical","/result/entries"),result_path("canonical-reopened","/result/entries")),
        eq(result_path("cold-scan","/candidateOrder"),identities),
        eq(result_path("cold-scan","/frontier"),frontier),
        eq(result_path("cold-scan","/families/0/family"),family),
        eq(result_path("cold-scan","/families/0/supportedWords"),[9]),
        eq(result_path("cold-scan","/families/0/unknownWords"),[4]),
        eq(result_path("cold-scan","/families/0/viableWords"),[13]),
        eq(result_path("cold-scan","/families/0/hardExclusionAuthorized"),True),
        eq(result_path("cold-scan","/eliminated/0/identity"),identities[1]),
        eq(result_path("cold-scan","/unknownKnowledgeDoesNotEliminate"),True),
        eq(result_path("cold-scan","/graphComparisonRequired"),True),
        eq(result_path("scan-only","/bitmapFiles"),0),
        {"actual":result_path("materialized","/bitmapFiles"),"literal":2,"relation":"greater-or-equal"},
        {"actual":result_path("before-delete","/bitmapFiles"),"literal":2,"relation":"greater-or-equal"},
        {"actual":result_path("before-delete","/bitmapBytes"),"literal":1,"relation":"greater-or-equal"},
        compare(result_path("before-delete","/bitmapFiles"),result_path("delete","/deletedBitmapFiles")),
        compare(result_path("before-delete","/bitmapBytes"),result_path("delete","/deletedBitmapBytes")),
        eq(result_path("delete","/canonicalBytesDeleted"),0),
        eq(result_path("deleted","/bitmapFiles"),0),
        eq(result_path("deleted","/bitmapBytes"),0),
        eq(result_path("still-deleted","/bitmapFiles"),0),
        eq(result_path("still-deleted","/bitmapBytes"),0),
        {"actual":result_path("rebuilt-files","/bitmapFiles"),"literal":2,"relation":"greater-or-equal"},
        *[compare(result_path("cold-scan"),result_path(identity))
          for identity in ("warm","deleted-scan","rebuilt-postings")],
        *[compare(result_path("first","/result"),result_path(identity,"/result"))
          for identity in ("warm-compare","rebuilt")],
        *[eq(result_path("first",f"/result/candidates/{i}/identity"),value) for i,value in enumerate(frontier)],
        eq(result_path("first","/result/eliminated/0/identity"),identities[1]),
    ]
    closure = [eq(result_path("e08-before","/materialized"),True),
        compare(result_path("e08-before"),result_path("e08-after")),
        eq(result_path("omitted-weight","/omittedDigest"),weight_digest),
        eq(result_path("omitted-weight","/actualLocatorAbsent"),True),
        eq(result_path("omitted-weight","/requiredClosureRejected"),True),
        eq(result_path("omitted-weight","/requiredClosureUnchanged"),False),
        compare(result_path("e08-before","/closureDigest"),result_path("omitted-weight","/baselineClosureDigest"))]
    roles=["taxonomy","recognition"]
    extras={}
    truth={"candidateOrder":identities,"frontier":frontier,"missingOwnedWeight":weight_digest}
    worked={"reconstructed_postings":"indexed_exhaustive_equivalence"}
    if owned_parameter is not None:
        from .d20_weight_observation import KEY as WEIGHT_KEY, canonical, checks as weight_checks
        owned_parameter=canonical(owned_parameter,recognition["namespace"],weight_digest)
        truth[WEIGHT_KEY]=owned_parameter
        steps[-1]["ownedParameter"]=owned_parameter
        checks+=weight_checks(owned_parameter)
        worked.update(owned_weight_deletion_rejected="indexed_exhaustive_equivalence",empty_store_closure="indexed_exhaustive_equivalence")
    # Bitmap deletion alone is not the complete four-part D20 intervention.
    if graph_replay is not None:
        from .d20_graph_replay import KEY, ORIGINAL, checks as graph_checks, extend, graph_scope, reader_policy
        scoped=graph_scope(graph_replay,recognition,taxonomy,frontier,
                           search_embedding_binding=search_embedding_binding)
        steps=extend(steps,scoped)
        roles.extend(scoped["roles"])
        extras={KEY:True,"outputObservations":{"candidate":{ORIGINAL:reader_policy(scoped)}}}
        truth["D20Graph"]=scoped
        checks+=graph_checks(search_embeddings=search_embedding_binding is not None)
        worked["unchanged_graph_calls"]="indexed_exhaustive_equivalence"
    if dispatch_cache is not None:
        from .d20_dispatch_cache import KEY as DISPATCH_KEY, canonical, extend as dispatch_steps, checks as dispatch_checks
        dispatch_cache=canonical(dispatch_cache)
        if dispatch_cache["producer"]!={k:{"recognition":recognition,"taxonomy":taxonomy}[dispatch_cache["role"]][k]
                                        for k in ("namespace","revision")}:
            fail("D20 dispatch provenance must belong to the exact enrolled immutable fixture")
        steps=dispatch_steps(steps,dispatch_cache)
        extras[DISPATCH_KEY]=True
        truth[DISPATCH_KEY]=dispatch_cache
        checks+=dispatch_checks()
    if renderer_workspace is not None:
        from .d20_renderer_workspace import KEY as RENDERER_KEY, canonical, extend as renderer_steps, checks as renderer_checks
        renderer_workspace=canonical(renderer_workspace)
        renderer_pin=truth.get("D20Graph",{}).get("roles",{}).get(renderer_workspace["role"],{})
        if any(renderer_pin.get(k)!=renderer_workspace[k] for k in ("namespace","revision")):
            fail("D20 ordinary renderer must work from an exact already allocated Character graph role")
        steps=renderer_steps(steps,renderer_workspace)
        extras[RENDERER_KEY]=True
        truth[RENDERER_KEY]=renderer_workspace
        checks+=renderer_checks()
    if (graph_replay is not None and search_embedding_binding is not None and dispatch_cache is not None
            and renderer_workspace is not None and owned_parameter is not None):
        # The exact signed instrument below includes the distinct physical
        # posting, embedding, dispatch and native renderer witnesses, plus the
        # independently selected lost-owned-weight comparison.
        worked["actual_deleted_disposable_state"]="indexed_exhaustive_equivalence"
    instruments = {
        "indexed_exhaustive_equivalence":exact_measure("indexed_exhaustive_equivalence","",checks+closure,
            export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=maximum_elements)}
    return {"fixture":"D20", "request":{"experiments":{"candidate":recipe(steps,roles)},**extras},
            "truth":truth,"instruments":instruments,"workedObservations":worked}


def freeze_shared_task(trial, *, identity, profile, gate, evidence, independent_group, stratum,
                       instrument_pins, verified_instruments, annex_clauses, budget):
    """Bind the concrete recipe and independent truth to CompleteProductPlan."""
    from .conformance import GATE_OBSERVABLES, PROFILES
    from .checkpoint19_worked_fixtures import REQUIRED_OBSERVATIONS
    from .native_evaluation import observed_fingerprint
    fixture = trial["fixture"]
    observables = sorted(trial["instruments"])
    worked = trial["workedObservations"]
    if (profile not in PROFILES or gate not in GATE_OBSERVABLES or fixture not in REQUIRED_OBSERVATIONS
            or not observables or not set(observables) <= GATE_OBSERVABLES[gate]
            or set(instrument_pins) != set(observables)
            or not set(worked) <= set(REQUIRED_OBSERVATIONS[fixture])
            or not set(worked.values()) <= set(observables)):
        fail("The concrete shared recipe must match the controlling fixture and exact independent gate allocation")
    for metric, binding in instrument_pins.items():
        if (not isinstance(binding, dict) or set(binding) != {"identity", "owner", "revision", "kind"}
                or not re.fullmatch(r"[0-9a-f]{64}", str(binding["revision"]))
                or binding["kind"] != "exact" or not binding["identity"] or not binding["owner"]):
            fail("Each independently compiled actual instrument needs its immutable signed owner pin")
    from .wp04_instrument_enrollment import seal_trial_request
    request=seal_trial_request(trial["request"],list(trial["instruments"].values()),instruments=verified_instruments,
                               bindings=instrument_pins,budget=budget)
    task = {"identity": name(identity), "profile": profile, "gate": gate, "evidence": name(evidence),
        "independent_group": name(independent_group), "stratum": name(stratum),
        "fixtures": [fixture], "observables": observables, "workedEquations": [],
        "workedObservations": {fixture: deepcopy(worked)}, "annexClauses": list(annex_clauses),
        "instruments": deepcopy(instrument_pins), "requestDigest": observed_fingerprint(request, budget),
        "truthDigest": observed_fingerprint(trial["truth"], budget)}
    if fixture == "D28":
        verify_d28_route(request, trial["truth"], task, budget)
    return {"frozenTask": task, "executionTask": {
        **{key: task[key] for key in ("identity", "profile", "evidence", "independent_group", "stratum")},
        "request": deepcopy(request), "truth": deepcopy(trial["truth"])}}
