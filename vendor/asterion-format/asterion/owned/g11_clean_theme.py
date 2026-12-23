"""G11 stand-alone K03 version resolution against independently sealed Theme semantics.

This observer uses the normal live resolver, neither the construction provider nor
its Python reference resolver. It does not certify artwork quality or Theme edits.
"""
from __future__ import annotations

import re

from .contracts import OwnedFault, digest
from .conformance import reserved
from .ownership import inventory


KIND = "g11CleanTheme"
OUTPUT = "g11-independent-clean-theme"
TRUTH = "g11ThemeVersions"
OPERATION = "theme.resolve"
ROLE_IDS = ("theme.identity", "theme.representations", "theme.systems", "theme.relations", "theme.versions")
ORIGINS = {"shared", "shared-with-permitted-refinement", "explicit-local-preference-override", "local"}
VARIATION_ORIGINS = {"shared-with-permitted-refinement", "explicit-local-preference-override", "local"}
SYSTEM_FIELDS = {"requirements", "dependencies", "variation", "interaction", "verification"}
RECEIPT_FIELDS = ("nativeOperation", "sourceNamespace", "sourceRevision", "requestDigest", "resultDigest",
                  "actualNativeDispatch", "nativeReceipt", "nativeBudget", "wallNanoseconds")


def _fail(message):
    raise OwnedFault("invalid_g11_clean_theme", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _unique(values, maximum, *, nonempty=False):
    return (isinstance(values, list) and int(nonempty) <= len(values) <= maximum
            and all(_token(value) for value in values) and len(set(values)) == len(values))


def validate_step(step, capture, producer):
    fields = {"id", "kind", "file", "created", "theme"}
    if (not isinstance(step, dict) or set(step) not in (fields, fields | {"d16Continuation"})
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Theme selects only its independently captured Creator output")
    scope = step["theme"]
    if (not isinstance(scope, dict) or set(scope) != {"versions", "maximumRules", "maximumComponents", "maximumSemanticBytes"}
            or not _unique(scope["versions"], 2, nonempty=True) or len(scope["versions"]) != 2
            or type(scope["maximumRules"]) is not int or not 1 <= scope["maximumRules"] <= 4096
            or type(scope["maximumComponents"]) is not int or not 2 <= scope["maximumComponents"] <= 4096
            or type(scope["maximumSemanticBytes"]) is not int or not 4096 <= scope["maximumSemanticBytes"] <= 64 << 20):
        _fail("Clean Theme requires two distinct held-out versions and bounded independent read grants")
    return scope


def validate_truth(truth, frozen, scope):
    sealed = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(sealed, dict) or set(sealed) != {"evidence", "sharedRule", "variedRule", "versions"}
            or not frozen.get("evidence") or sealed["evidence"] != frozen["evidence"]
            or not _token(sealed["sharedRule"]) or not _token(sealed["variedRule"])
            or sealed["sharedRule"] == sealed["variedRule"] or not isinstance(sealed["versions"], dict)
            or set(sealed["versions"]) != set(scope["versions"])):
        _fail("Clean Theme requires independently frozen inheritance and version-specific outcomes")
    shared, varied, versions = (sealed[key] for key in ("sharedRule", "variedRule", "versions"))
    for row in versions.values():
        if (not isinstance(row, dict) or set(row) != {"identitySha256", "rules", "origins", "order", "systems", "relations"}
                or not _pin(row["identitySha256"]) or not isinstance(row["rules"], dict)
                or not _unique(row["order"], scope["maximumRules"], nonempty=True)
                or set(row["rules"]) != set(row["order"]) or not isinstance(row["origins"], dict)
                or set(row["origins"]) != set(row["rules"]) or shared not in row["rules"]
                or not _unique(row["systems"], scope["maximumComponents"], nonempty=True)
                or not _unique(row["relations"], scope["maximumComponents"])
                or row["systems"] != sorted(row["systems"]) or row["relations"] != sorted(row["relations"])
                or any(not _pin(value) for value in row["rules"].values())
                or any(not isinstance(value, str) or value not in ORIGINS for value in row["origins"].values())
                or row["origins"][shared] != "shared"):
            _fail("A frozen version needs exact rules, origins, structural roles and dependency order")
    first, second = (versions[key] for key in scope["versions"])
    if (first["rules"][shared] != second["rules"][shared]
            or first["rules"].get(varied) == second["rules"].get(varied)
            or not any(row["origins"].get(varied) in VARIATION_ORIGINS for row in (first, second))):
        _fail("The independent brief must distinguish version-local variation from a common unchanged rule")
    return sealed


def requests(scope, revision):
    return {f"resolve-{index}": {"method": "nativeInvoke", "operation": OPERATION, "revision": revision,
                                "inputs": {"version": version}}
            for index, version in enumerate(scope["versions"])}


def _receipt(proof, call, namespace, revision):
    if (not isinstance(proof, dict) or proof.get("actualNativeDispatch") is not True
            or proof.get("nativeOperation") != OPERATION or proof.get("sourceNamespace") != namespace
            or proof.get("sourceRevision") != revision or proof.get("requestDigest") != digest(call)
            or not _pin(proof.get("resultDigest")) or any(field not in proof for field in RECEIPT_FIELDS)):
        _fail("Actual Theme resolve did not originate from the exact freshly opened file and requested version")
    return {field: proof[field] for field in RECEIPT_FIELDS}


def _resolved(value, scope, version, budget):
    if (not isinstance(value, dict) or value.get("state") != "resolved" or value.get("version") != version
            or not isinstance(value.get("identity"), dict) or not value["identity"]
            or any(not isinstance(value.get(key), dict) for key in ("rules", "origins", "content", "objects", "systems", "relations"))):
        _fail("The ordinary Theme resolver did not return an actual complete version")
    rules, origins, order, content, objects, systems, relations = (
        value.get(key) for key in ("rules", "origins", "order", "content", "objects", "systems", "relations"))
    bound = scope["maximumComponents"]
    if (not _unique(order, scope["maximumRules"], nonempty=True) or set(order) != set(rules)
            or not len(rules) <= len(origins) <= scope["maximumRules"] or not set(rules) <= origins.keys()
            or any(not 0 < len(group) <= bound for group in (objects, systems)) or len(relations) > bound
            or any(not isinstance(system, dict) or not SYSTEM_FIELDS <= system.keys() for system in systems.values())
            or any(not isinstance(relation, dict) or not _token(relation.get("type"))
                   or not isinstance(relation.get("ports"), dict) or not relation["ports"] for relation in relations.values())
            or any(not _unique(content.get(role), bound, nonempty=role != "theme.relations") for role in ROLE_IDS)
            or len(content["theme.versions"]) < 2 or len(content["theme.identity"]) != 1
            or len(content["theme.systems"]) != len(systems) or len(content["theme.relations"]) != len(relations)):
        _fail("Actual Theme resolution lacks its live native roles or exceeds the frozen extent")
    budget.charge(work=64 * (len(origins) + len(objects) + len(systems) + len(relations)))
    origin_names, indices = {}, {key: index for index, key in enumerate(order)}
    for key, origin in origins.items():
        name = origin.get("origin") if isinstance(origin, dict) else None
        if not isinstance(name, str) or name not in ORIGINS:
            _fail("Actual Theme resolution omitted rule provenance")
        if key not in rules:
            if origin != {"origin": "shared", "rule": key, "state": "inapplicable"}:
                _fail("An absent effective Theme rule is not a recorded inapplicable inherited rule")
        else:
            if (name != "local" and origin.get("rule") != key
                    or name == "explicit-local-preference-override" and not (
                        _token(origin.get("authority")) or isinstance(origin.get("authority"), dict) and origin["authority"])):
                _fail("Actual Theme rule provenance does not identify its authority")
            origin_names[key] = name
    for key, rule in rules.items():
        dependencies = rule.get("dependencies", []) if isinstance(rule, dict) else None
        if (not _unique(dependencies, scope["maximumRules"])
                or any(indices.get(dependency, len(order)) >= indices[key] for dependency in dependencies)):
            _fail("Actual Theme rule order is not a complete dependency order")
        budget.charge(work=1 + len(dependencies))
    semantic = (value["identity"], rules)
    size = sum(inventory(semantic).values())
    if not 0 < size <= scope["maximumSemanticBytes"]:
        _fail("Independent Theme semantics exceed the frozen digesting allowance")
    budget.charge(work=size)
    with reserved(budget, max(4096, size * 4)):
        return {"identitySha256": digest(value["identity"]), "rules": {key: digest(rule) for key, rule in rules.items()},
                "origins": origin_names, "order": order, "systems": sorted(systems), "relations": sorted(relations),
                "selectors": {role: content[role] for role in ROLE_IDS}}


def _version_selectors(first, second):
    if (first["theme.versions"] != second["theme.versions"]
            or first["theme.identity"] == second["theme.identity"]
            or set(first["theme.representations"]) & set(second["theme.representations"])):
        _fail("Resolving distinct Theme versions did not preserve the catalogue while selecting distinct native works")


def capture_theme(trial, scope, namespace, revision, budget):
    steps = trial.native_state.get("steps", {})
    calls = requests(scope, revision)
    if set(steps) != set(calls):
        _fail("Clean Theme did not perform both actual ordinary version reads")
    versions, receipts = {}, {}
    for key, call in calls.items():
        row, version = steps[key], call["inputs"]["version"]
        receipts[key] = _receipt(row.get("observation"), call, namespace, revision)
        response = row.get("result")
        versions[version] = _resolved(response.get("result") if isinstance(response, dict) else None,
                                      scope, version, budget)
    _version_selectors(*(versions[version]["selectors"] for version in scope["versions"]))
    return {"versions": versions, "mutationPerformed": False}, receipts


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual, receipts = result.get("themeObservation", {}), proof.get("invocations")
    sealed, scope = route["themeTruth"], route["theme"]
    calls = requests(scope, revision)
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K03" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or not isinstance(receipts, dict) or set(receipts) != set(calls)
            or not isinstance(actual, dict) or actual.get("mutationPerformed") is not False
            or not isinstance(actual.get("versions"), dict) or set(actual["versions"]) != set(scope["versions"])):
        _fail("Retained Theme reads do not come from the exact independently reopened native file")
    for key, call in calls.items():
        _receipt(receipts[key], call, route["namespace"], revision)
    selectors = []
    for version, expected in sealed["versions"].items():
        observed = actual["versions"][version]
        if (not isinstance(observed, dict) or set(observed) != {*expected, "selectors"}
                or not isinstance(observed["selectors"], dict) or set(observed["selectors"]) != set(ROLE_IDS)):
            _fail("Retained Theme read has no actual version-specific semantic result")
        budget.charge(work=64 * (len(expected["rules"]) + len(expected["systems"]) + len(expected["relations"])))
        if any(observed[key] != value for key, value in expected.items()):
            _fail("Actual Theme resolution differs from independently frozen inheritance, variation or native roles")
        selectors.append(observed["selectors"])
    _version_selectors(*selectors)
    return {**result, "dispatch": proof, "independentThemeEvidence": sealed["evidence"],
            "visualAcceptanceEstablished": False, "mutationAcceptanceEstablished": False}
