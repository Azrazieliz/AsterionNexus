"""G11 stand-alone K02 rule use after the producing E09 has closed.

This is a held-out operative predicate witness, not a population,
higher-order fusion, training, or artistic acceptance claim.
"""
from __future__ import annotations

import math
import re

from .contracts import OwnedFault, digest


KIND = "g11CleanMethodology"
OUTPUT = "g11-independent-clean-methodology"
TRUTH = "g11MethodologyRules"
OPERATION = "methodology.validate"
CASES = ("satisfying", "violating")


def _fail(message):
    raise OwnedFault("invalid_g11_clean_methodology", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _bounded(value):
    """Bound the independently allocated case or witness before hashing/deep comparison."""
    pending = [(value, 0)]
    units = 0
    while pending:
        node, depth = pending.pop()
        units += 1
        if depth > 24 or units > 131072:
            _fail("Methodology case or rule witness exceeds the independent observation grant")
        if type(node) is dict:
            if len(node) > 1024 or any(not _token(key) for key in node):
                _fail("Methodology case or rule witness has an invalid native key roster")
            units += sum(map(len, node))
            pending.extend((value, depth + 1) for value in node.values())
        elif type(node) is list:
            if len(node) > 1024:
                _fail("Methodology case or rule witness has too many native members")
            pending.extend((value, depth + 1) for value in node)
        elif type(node) is str:
            units += len(node)
        elif node is None or type(node) is bool:
            pass
        elif type(node) is int and node.bit_length() <= 53:
            pass
        elif type(node) is float and math.isfinite(node):
            pass
        else:
            _fail("Methodology case or rule witness is not finite native JSON")
    if units > 131072:
        _fail("Methodology case or rule witness exceeds the independent observation grant")
    return units


def _changed_leaf(left, right):
    """Return a single intervened value, not a wholesale replacement of construction inputs."""
    pending = [(left, right, "")]
    changed = None
    while pending:
        a, b, path = pending.pop()
        if type(a) is not type(b):
            _fail("A clean Methodology rule intervention must preserve the native input structure")
        if isinstance(a, dict):
            if a.keys() != b.keys():
                _fail("A clean Methodology rule intervention must keep the original fields")
            for key in a:
                segment = key.replace("~", "~0").replace("/", "~1")
                pending.append((a[key], b[key], path + "/" + segment))
        elif isinstance(a, list):
            if len(a) != len(b):
                _fail("A clean Methodology rule intervention must keep its native roster")
            pending.extend((x, y, f"{path}/{i}") for i, (x, y) in enumerate(zip(a, b, strict=True)))
        elif a != b:
            if changed is not None:
                _fail("A clean Methodology rule intervention must change one independently specified native value")
            changed = path
    if changed is None or not changed.startswith(("/native/", "/context/")):
        _fail("Clean Methodology needs a genuine changed native field")
    return changed


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "methodology"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Methodology selects only its independently captured Creator output")
    scope = step["methodology"]
    if (not isinstance(scope, dict) or set(scope) != {"operation", "cases", "maximumPredicates"}
            or scope["operation"] != OPERATION or type(scope["maximumPredicates"]) is not int
            or not 1 <= scope["maximumPredicates"] <= 256
            or not isinstance(scope["cases"], dict) or set(scope["cases"]) != set(CASES)):
        _fail("Clean Methodology requires its real ordinary validation operation and exactly two allocated cases")
    for inputs in scope["cases"].values():
        if (not isinstance(inputs, dict) or set(inputs) != {"native", "context"}
                or any(not isinstance(inputs[key], dict) for key in ("native", "context"))
                or not inputs["native"]):
            _fail("A Methodology probe requires typed native construction and context, not a result or predicate override")
        _bounded(inputs)
    _changed_leaf(*(scope["cases"][name] for name in CASES))
    return scope


def _witness(value, scope, budget=None):
    if (not isinstance(value, dict) or set(value) != {"authority", "valid", "predicates", "independentArtisticEvaluation"}
            or not _token(value["authority"]) or type(value["valid"]) is not bool
            or value["independentArtisticEvaluation"] != "required"
            or not isinstance(value["predicates"], list) or not 1 <= len(value["predicates"]) <= scope["maximumPredicates"]):
        _fail("K02 validation did not return the full owned predicate result and authority")
    units = _bounded(value)
    if budget is not None:
        budget.charge(work=64 + units * 4)
    seen = set()
    for row in value["predicates"]:
        if (not isinstance(row, dict) or set(row) != {"id", "valid", "scope", "authority", "evidence"}
                or any(not _token(row[key]) for key in ("id", "scope", "authority"))
                or type(row["valid"]) is not bool or not isinstance(row["evidence"], list)
                or row["id"] in seen):
            _fail("Actual K02 predicate provenance or unique decision is missing")
        seen.add(row["id"])
    if value["valid"] is not all(row["valid"] for row in value["predicates"]):
        _fail("Actual K02 conclusion disagrees with its per-rule decisions")
    return value


def validate_truth(truth, frozen, scope):
    sealed = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(sealed, dict)
            or set(sealed) != {"evidence", "changedPointer", "constructionInputDigests", "cases"}
            or not frozen.get("evidence") or sealed["evidence"] != frozen["evidence"]
            or not isinstance(sealed["constructionInputDigests"], list)
            or len(sealed["constructionInputDigests"]) > 65536
            or not all(_pin(pin) for pin in sealed["constructionInputDigests"])
            or not isinstance(sealed["cases"], dict) or set(sealed["cases"]) != set(CASES)
            or sealed["changedPointer"] != _changed_leaf(*(scope["cases"][name] for name in CASES))):
        _fail("K02 needs separate frozen evidence and its independently identified intervention")
    construction = set(sealed["constructionInputDigests"])
    if any(digest(scope["cases"][name]) in construction for name in CASES):
        _fail("The independent K02 rule cases must not repeat construction inputs")
    positive, negative = (_witness(sealed["cases"][name], scope) for name in CASES)
    if (positive["valid"] is not True or negative["valid"] is not False
            or positive["authority"] != negative["authority"]
            or [{k: v for k, v in row.items() if k != "valid"} for row in positive["predicates"]]
               != [{k: v for k, v in row.items() if k != "valid"} for row in negative["predicates"]]):
        _fail("A frozen K02 intervention must independently predict opposing actual decisions on the same rules")
    return sealed


def requests(scope, revision):
    return {name: {"method": "nativeInvoke", "operation": OPERATION, "revision": revision,
                   "inputs": scope["cases"][name]} for name in CASES}


def _verify_invocation(proof, call, namespace, revision):
    if (not isinstance(proof, dict) or proof.get("actualNativeDispatch") is not True
            or proof.get("nativeOperation") != OPERATION or proof.get("sourceNamespace") != namespace
            or proof.get("sourceRevision") != revision or proof.get("requestDigest") != digest(call)
            or not _pin(proof.get("resultDigest"))):
        _fail("K02 observed a different source, rule operation or held-out input")


def capture_methodology(trial, scope, namespace, revision, budget):
    steps = trial.native_state.get("steps", {})
    if set(steps) != set(CASES):
        _fail("Clean Methodology omitted an actual ordinary rule observation")
    observations, receipts = {}, {}
    for name, call in requests(scope, revision).items():
        row = steps[name]
        proof, result = row.get("observation"), row.get("result")
        _verify_invocation(proof, call, namespace, revision)
        if not isinstance(result, dict) or proof["resultDigest"] != digest(result):
            _fail("Clean Methodology native dispatch lost its returned rule observation")
        observations[name] = _witness(result.get("result"), scope, budget)
        receipts[name] = {key: proof[key] for key in ("nativeOperation", "sourceNamespace", "sourceRevision",
                         "requestDigest", "resultDigest", "actualNativeDispatch", "nativeReceipt", "nativeBudget", "wallNanoseconds")}
    return {"cases": observations, "artisticAcceptanceEstablished": False}, receipts


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual, receipts = result.get("methodologyObservation", {}), proof.get("invocations")
    sealed, scope = route["methodologyTruth"], route["methodology"]
    if (result.get("namespace") != route["namespace"] or not _pin(revision) or revision != created.get("revision")
            or result.get("profile") != "K02" or not _pin(created.get("sha256"))
            or result.get("sourceSha256") != created.get("sha256") or result.get("creatorActive") is not False
            or result.get("ordinaryReadOnlyOpening") is not True or proof.get("operation") != KIND
            or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or not isinstance(receipts, dict) or set(receipts) != set(CASES)
            or not isinstance(actual, dict) or actual.get("artisticAcceptanceEstablished") is not False
            or not isinstance(actual.get("cases"), dict) or set(actual["cases"]) != set(CASES)):
        _fail("Retained K02 use does not match the freshly opened native rule observations")
    for name, call in requests(scope, revision).items():
        budget.charge(work=64)
        _verify_invocation(receipts[name], call, route["namespace"], revision)
        if _witness(actual["cases"][name], scope, budget) != sealed["cases"][name]:
            _fail("Actual K02 rule decisions or provenance differ from independently frozen expectations")
    return {**result, "dispatch": proof, "independentRuleEvidence": sealed["evidence"],
            "fullProductionOrArtisticAcceptanceEstablished": False}
