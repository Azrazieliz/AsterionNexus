"""Independent G11 use of a fresh K04 on a separately frozen native subject.

This is an actual rule-pass probe, not proof of artistic quality or every
supported Style operation. Native subjects, rules and assessment are not
synthesized here, and the producing E09 is already closed by the runner.
"""
from __future__ import annotations

import math
import re

from .contracts import OwnedFault, canonical, digest
from .conformance import reserved
from .ownership import inventory


KIND = "g11CleanStyle"
OUTPUT = "g11-independent-clean-style"
OPERATION = "style.construct-passes"
TRUTH = "g11StyleStudy"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_style", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _number(value):
    return type(value) in (int, float) and (type(value) is not int or value.bit_length() <= 53) and math.isfinite(value)


def _scalar(value):
    return value is None or type(value) is bool or _number(value) or _token(value)


def _path(value):
    return (_token(value) and value.startswith("/") and value.count("/") <= 32
            and re.search(r"~(?:[^01]|$)", value) is None)


def _at(value, pointer):
    try:
        for encoded in pointer[1:].split("/"):
            key = encoded.replace("~1", "/").replace("~0", "~")
            if isinstance(value, list):
                if re.fullmatch(r"0|[1-9][0-9]{0,8}", key) is None:
                    _fail("Style measurements require exact native list addresses")
                value = value[int(key)]
            elif isinstance(value, dict):
                value = value[key]
            else:
                _fail("Style measurement cannot traverse a native scalar")
    except (IndexError, KeyError):
        _fail("Actual Style study omitted a frozen native measurement")
    return value


def _paths(values):
    return (isinstance(values, list) and 0 < len(values) <= 128 and all(_path(value) for value in values)
            and len(set(values)) == len(values))


def _subject_pin(native, limit, budget=None):
    if not isinstance(native, dict):
        _fail("Style study needs its exact native subject or rule stage")
    extent = sum(inventory(native).values())
    if not 0 < extent <= limit:
        _fail("Actual Style representation exceeds its independent native memory grant")
    def fingerprint():
        try:
            return digest(native)
        except (ValueError, RecursionError, TypeError):
            _fail("Style subject or rule stage is not exact finite native data")
    if budget is None:
        return fingerprint()
    budget.charge(work=extent)
    with reserved(budget, extent * 8 + 4096):
        return fingerprint()


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "style"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Style selects only its independently captured Creator output")
    scope = step["style"]
    if (not isinstance(scope, dict) or set(scope) != {"operation", "inputs", "maximumNativeBytes", "maximumPasses",
            "measurements", "protectedPaths"} or scope["operation"] != OPERATION
            or type(scope["maximumNativeBytes"]) is not int or not 1 <= scope["maximumNativeBytes"] <= 1 << 28
            or type(scope["maximumPasses"]) is not int or not 1 <= scope["maximumPasses"] <= 1024
            or not _paths(scope["measurements"]) or not _paths(scope["protectedPaths"])
            or set(scope["measurements"]) & set(scope["protectedPaths"])):
        _fail("Clean Style requires bounded actual native rule-pass measurements and separate preserved paths")
    inputs = scope["inputs"]
    if not isinstance(inputs, dict) or set(inputs) != {"native", "protectedFeatures", "seed"}:
        _fail("Style study accepts only its independently supplied native subject, features and seed")
    features, seed = inputs["protectedFeatures"], inputs["seed"]
    if (not isinstance(features, list) or not 0 < len(features) <= 128 or not all(_token(v) for v in features)
            or len(set(features)) != len(features)
            or (seed is not None and (type(seed) is not int or not 0 <= seed < 2**53))):
        _fail("Style study requires explicit native feature preservation and a bounded seed or explicit null")
    return scope


def request(scope, revision):
    return {"method": "nativeInvoke", "operation": OPERATION, "revision": revision, "inputs": scope["inputs"]}


def _measure(native, paths):
    values = [_at(native, path) for path in paths]
    if not all(_scalar(value) for value in values):
        _fail("These independently allocated Style measurements must be bounded finite scalars")
    return values


def _matches(actual, expected, tolerance):
    if tolerance is None:
        return canonical(actual) == canonical(expected)
    return _number(actual) and abs(actual - expected) <= tolerance


def validate_truth(truth, frozen, scope):
    study = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(study, dict) or set(study) != {"evidence", "subjectSha256", "constructionSubjects", "passes", "tolerances"}
            or not frozen.get("evidence") or study["evidence"] != frozen["evidence"]
            or not _pin(study["subjectSha256"])):
        _fail("Style study requires separately frozen measured evidence and exact subject lineage")
    seen, passes, tolerances = (study[key] for key in ("constructionSubjects", "passes", "tolerances"))
    if (not isinstance(seen, list) or len(seen) > 65536 or not all(_pin(value) for value in seen)
            or study["subjectSha256"] in seen or not isinstance(passes, list)
            or not 0 < len(passes) <= scope["maximumPasses"] or not isinstance(tolerances, list)
            or len(tolerances) != len(scope["measurements"])
            or any(tol is not None and (not _number(tol) or tol < 0) for tol in tolerances)):
        _fail("Style study requires disjoint construction-subject identities and frozen pass/tolerance limits")
    source = scope["inputs"]["native"]
    if _subject_pin(source, scope["maximumNativeBytes"]) != study["subjectSha256"]:
        _fail("Held-out Style subject differs from its independent original")
    initial = _measure(source, scope["measurements"])
    for pointer in scope["protectedPaths"]:
        _at(source, pointer)
    for row in passes:
        if (not isinstance(row, dict) or set(row) != {"rule", "kind", "applied", "values"}
                or not _token(row["rule"]) or not _token(row["kind"]) or type(row["applied"]) is not bool
                or not isinstance(row["values"], list) or len(row["values"]) != len(tolerances)
                or any(not _scalar(value) or (tol is not None and not _number(value))
                       for value, tol in zip(row["values"], tolerances, strict=True))):
            _fail("Each frozen Style pass needs an ordered exact rule and independently measured values")
    if (len({value["rule"] for value in passes}) != len(passes) or not any(row["applied"] for row in passes)
            or not any(not _matches(before, after, tolerance)
                       for before, after, tolerance in zip(initial, passes[-1]["values"], tolerances, strict=True))):
        _fail("Frozen Style observations cannot be satisfied by an unchanged native subject")
    return study


def _protected(native, paths, extent, budget):
    values = {"protected": [_at(native, pointer) for pointer in paths]}
    return _subject_pin(values, extent, budget)


def capture_style(dispatched, scope, budget):
    value = dispatched.get("result") if isinstance(dispatched, dict) else None
    inputs, extent = scope["inputs"], scope["maximumNativeBytes"]
    if (not isinstance(value, dict) or value.get("receiverModified") is not False
            or value.get("protectedFeatures") != inputs["protectedFeatures"] or not isinstance(value.get("passes"), list)
            or not 0 < len(value["passes"]) <= scope["maximumPasses"]):
        _fail("Actual K04 must return ordinary native rule stages without modifying the receiver")
    source = inputs["native"]
    subject = _subject_pin(source, extent, budget)
    protected = _protected(source, scope["protectedPaths"], extent, budget)
    passes, previous, prior_native = [], None, subject
    for stage in value["passes"]:
        budget.charge(work=128 + 32 * (len(scope["measurements"]) + len(scope["protectedPaths"])))
        if (not isinstance(stage, dict) or not _token(stage.get("rule")) or not _token(stage.get("kind"))
                or type(stage.get("applied")) is not bool or not _pin(stage.get("sourceDigest"))
                or not _pin(stage.get("nativeDigest"))
                or (previous is not None and stage["sourceDigest"] != previous)):
            _fail("Actual native K04 stage order or source revision chain is missing")
        native = stage.get("native")
        stage_pin = _subject_pin(native, extent, budget)
        if (_protected(native, scope["protectedPaths"], extent, budget) != protected
                or (stage["applied"] is False and stage_pin != prior_native)):
            _fail("Actual K04 stage changed a protected field or rewrote an inactive rule")
        passes.append({"rule": stage["rule"], "kind": stage["kind"], "applied": stage["applied"],
                       "values": _measure(native, scope["measurements"]), "nativeSha256": stage_pin})
        prior_native, previous = stage_pin, stage["nativeDigest"]
    if _subject_pin(value.get("native"), extent, budget) != prior_native or subject == prior_native:
        _fail("Actual K04 final native style must be a nontrivial result of its last observed rule stage")
    return {"subjectSha256": subject, "protectedSha256": protected, "passes": passes,
            "artisticAcceptanceEstablished": False}


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    actual, truth = result.get("styleObservation", {}), route["styleTruth"]
    scope = route["style"]
    revision = result.get("revision")
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K04" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(scope, revision))
            or actual.get("subjectSha256") != truth["subjectSha256"]
            or actual.get("protectedSha256") != _protected(scope["inputs"]["native"], scope["protectedPaths"],
                                                           scope["maximumNativeBytes"], budget)
            or actual.get("artisticAcceptanceEstablished") is not False
            or not isinstance(actual.get("passes"), list) or len(actual["passes"]) != len(truth["passes"])):
        _fail("Retained K04 differs from the exact published file and frozen independent use")
    for seen, expected in zip(actual["passes"], truth["passes"], strict=True):
        budget.charge(work=128 + 32 * len(truth["tolerances"]))
        if (not isinstance(seen, dict) or not _pin(seen.get("nativeSha256"))
                or any(seen.get(key) != expected[key] for key in ("rule", "kind", "applied"))
                or not isinstance(seen.get("values"), list) or len(seen["values"]) != len(expected["values"])
                or any(not _scalar(value) or not _matches(value, target, tolerance)
                       for value, target, tolerance in zip(seen["values"], expected["values"], truth["tolerances"], strict=True))):
            _fail("Actual K04 rule order, applicability or measured native output disagrees with held-out evidence")
    if actual["passes"][-1]["nativeSha256"] == actual["subjectSha256"]:
        _fail("Retained K04 output did not change its held-out subject")
    return {**result, "dispatch": proof, "independentNativeRulePasses": len(truth["passes"])}
