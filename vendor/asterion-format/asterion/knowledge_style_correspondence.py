"""Automatic native role correspondence for evidence-grounded Style fitting.

Actual owned source observation supplies typed features and their locators in
the retained image/vector/geometry state. Correspondence is computed from those
roles and their native relation neighborhoods. It neither guesses labels from
filenames nor resolves a symmetric/occluded role by proximity or array order.
Independent neutral/control attribution is separate retained source authority.
"""
from __future__ import annotations

from collections import Counter, defaultdict
from copy import deepcopy
import math

from .knowledge_providers import canonical, digest, fail, finite


def _pointer(value, path):
    if not isinstance(path, str) or not path.startswith("/"):
        fail("unbound_style_source", "Automatic role alignment requires actual retained native locators")
    for token in path.split("/")[1:]:
        token = token.replace("~1", "/").replace("~0", "~")
        if isinstance(value, dict) and token in value:
            value = value[token]
        elif isinstance(value, list) and token.isdecimal() and token == str(int(token)) and int(token) < len(value):
            value = value[int(token)]
        else:
            fail("unobserved_style_source", "A computed role correspondence refers to an absent actual source field", path=path)
    return value


def _rows(value, maximum, kind):
    if not isinstance(value, list) or len(value) > maximum or any(not isinstance(row, dict) or not isinstance(row.get("id"), str) or not row["id"] for row in value):
        fail("invalid_style_roles", "Observed native role records exceed their actual admitted structure", kind=kind)
    indexed = {row["id"]: row for row in value}
    if len(indexed) != len(value):
        fail("ambiguous_style_roles", "An actual source repeats a native feature/relation identity", kind=kind)
    return indexed


def _semantic(feature):
    # Subject-specific canonical identity is deliberately not a matching key:
    # corresponding neutral studies may depict unfamiliar independent subjects.
    fields = tuple(feature.get(name) for name in ("role", "type", "side"))
    if any(not isinstance(value, str) or not value for value in fields):
        fail("unobserved_style_roles", "Actual native feature alignment lacks a typed role, kind or explicit side")
    return fields


def _annotations(source, policy, budget):
    annotation = source["roleAnnotation"]
    if not isinstance(annotation, dict) or annotation.get("schema") != "asterion.native-style-roles/1" \
            or annotation.get("source") != {key: source[key] for key in ("identity", "revision")}:
        fail("unbound_style_roles", "Automatic correspondence requires actual role observations bound to this exact source revision")
    features = _rows(annotation["features"], policy["maximumFeatures"], "features")
    relations = _rows(annotation["relations"], policy["maximumRelations"], "relations")
    neighborhoods = defaultdict(list)
    for identity, feature in features.items():
        budget.charge(work=1)
        _semantic(feature)
        if feature.get("state") not in ("observed", "observed-inferred", "occluded", "missing", "uncertain", "inapplicable"):
            fail("unobserved_style_roles", "Native feature correspondence must distinguish actual evidence states", feature=identity)
        if feature["state"] in ("observed", "observed-inferred"):
            uncertainty = feature.get("uncertainty", {})
            if not uncertainty.get("calibration") or finite(uncertainty["sigma"]) <= 0 or not feature.get("evidence"):
                fail("uncalibrated_style_roles", "An observed role requires its actual source evidence and calibrated uncertainty", feature=identity)
            if not isinstance(feature.get("measurements"), dict):
                fail("unobserved_style_roles", "The observed role has no actual native measurement locators", feature=identity)
    for identity, relation in relations.items():
        budget.charge(work=1)
        ports = relation.get("ports")
        if not relation.get("type") or not isinstance(ports, dict) or not ports or not set(ports.values()) <= set(features):
            fail("unbound_style_relations", "Native role context must refer to actual existing feature identities", relation=identity)
        if relation.get("state") not in ("observed", "observed-inferred"):
            # Unknown or occluded relation context cannot identify a side.
            continue
        for port, feature in ports.items():
            peers = tuple(sorted((role, _semantic(features[target])) for role, target in ports.items() if role != port))
            neighborhoods[feature].append((relation["type"], port, peers))
    signatures = {identity: tuple(sorted(neighborhoods[identity])) for identity in features}
    return features, signatures


def align_style_sources(neutral, target, declaration, kind, budget):
    """Compute exact evidence-supported pairs, leaving symmetry unresolved.

    The independently retained alignment declaration names exact source
    revisions, neutral controls/attribution, required observed features and
    finite resource bounds. It contains no pair table or measured targets.
    Feature candidates are narrowed by typed roles and, only when needed,
    independently observed native relation context. A required role must have
    exactly one mutually compatible target; hidden/missing evidence is explicit.
    """
    if declaration.get("schema") != "asterion.style-alignment/1" or declaration.get("independent") is not True \
            or not declaration.get("verifierRevision") or not declaration.get("evidence"):
        fail("unverified_style_alignment", "Automatic source alignment needs its actual independent neutral/control attribution")
    for name, source in (("neutral", neutral), ("target", target)):
        if declaration.get(name) != {key: source[key] for key in ("identity", "revision")}:
            fail("stale_style_alignment", "Automatic correspondence belongs to another actual source revision", source=name)
    if neutral["controlState"] != target["controlState"] or declaration.get("controlState") != neutral["controlState"] \
            or neutral["frame"] != target["frame"] or neutral["units"] != target["units"]:
        fail("confounded_style_source", "Role alignment cannot remove an actual pose, camera, light, unit or coordinate-frame difference")
    policy = declaration["policy"]
    for field in ("maximumFeatures", "maximumRelations", "maximumPairs", "maximumAnnotationBytes"):
        if type(policy.get(field)) is not int or policy[field] <= 0:
            fail("invalid_style_alignment", "Automatic source correspondence requires actual finite work/memory extents", field=field)
    annotations = [neutral["roleAnnotation"], target["roleAnnotation"]]
    sizes = [len(canonical(value)) for value in annotations]
    if any(size > policy["maximumAnnotationBytes"] for size in sizes):
        fail("resource_exhausted", "Actual source role observations exceed their retained alignment grant")
    allocation = sum(sizes) * 96 + policy["maximumFeatures"] ** 2 * 32 + policy["maximumRelations"] * 1024 + 8192
    budget.charge(reserve=allocation)
    try:
        left, left_context = _annotations(neutral, policy, budget)
        right, right_context = _annotations(target, policy, budget)
        required = declaration["requiredFeatures"]
        if not isinstance(required, list) or not required or len(set(required)) != len(required) or not set(required) <= set(left):
            fail("unbound_style_alignment", "Independent source alignment must name its actual required neutral feature set")
        candidates, unresolved, matching = {}, [], {}
        admitted_states = ("observed", "observed-inferred")
        for identity in required:
            budget.charge(work=len(right) + 1)
            feature = left[identity]
            if feature["state"] not in admitted_states or feature["side"] == "unknown":
                unresolved.append({"neutral": identity, "state": feature["state"], "reason": "neutral-role-not-observed"})
                continue
            same = [name for name, value in right.items() if _semantic(feature) == _semantic(value)]
            observed = [name for name in same if right[name]["state"] in admitted_states]
            if len(observed) > 1 and left_context[identity]:
                observed = [name for name in observed if right_context[name] == left_context[identity]]
            candidates[identity] = observed
            if not observed:
                unresolved.append({"neutral": identity, "state": "missing" if not same else "unobserved",
                    "reason": "no-observed-compatible-treated-role", "possible": [{"id": name, "state": right[name]["state"]} for name in same]})
        remaining = {identity: list(options) for identity, options in candidates.items() if options}
        while remaining:
            budget.charge(work=len(remaining) * (len(right) + 1))
            singles = Counter(options[0] for options in remaining.values() if len(options) == 1)
            forced = {identity: options[0] for identity, options in remaining.items() if len(options) == 1 and singles[options[0]] == 1}
            if not forced:
                break
            matching.update(forced)
            selected = set(forced.values())
            remaining = {identity: [target for target in options if target not in selected] for identity, options in remaining.items() if identity not in forced}
        for identity, options in remaining.items():
            unresolved.append({"neutral": identity, "state": "ambiguous" if options else "conflicted",
                "reason": "role-symmetry-or-shared-target", "possible": options})
        if unresolved:
            fail("unresolved_style_alignment", "Actual neutral/treatment roles have unresolved missing, occluded or symmetric evidence", unresolved=unresolved)
        if len(matching) > policy["maximumPairs"]:
            fail("resource_exhausted", "Complete observed role correspondence exceeds its admitted pair extent")
        pairs = []
        for neutral_id, target_id in sorted(matching.items()):
            budget.charge(work=1)
            a, b = left[neutral_id], right[target_id]
            am, bm = a["measurements"], b["measurements"]
            # These uncertainty values and locators come from observed source
            # annotations; the alignment plan cannot supply target numbers.
            sigma = math.hypot(finite(a["uncertainty"]["sigma"]), finite(b["uncertainty"]["sigma"]))
            pair = {"id": digest({"neutral": neutral_id, "target": target_id, "kind": kind}), "role": a["role"], "state": "observed", "sigma": sigma,
                "nativeCorrespondence": {"neutral": neutral_id, "target": target_id, "evidence": [a["evidence"], b["evidence"]],
                    "calibration": [a["uncertainty"]["calibration"], b["uncertainty"]["calibration"]],
                    "inferred": a["state"] == "observed-inferred" or b["state"] == "observed-inferred"}}
            if kind == "morphometry":
                pair.update(neutral=am["position"], target=bm["position"])
            elif kind == "stroke-width":
                pair.update(target=bm["path"], neutralCoordinate=finite(_pointer(neutral["native"], am["arclength"])),
                    targetCoordinate=finite(_pointer(target["native"], bm["arclength"])), conditioners=deepcopy(am.get("conditioners", {})))
            elif kind in ("material-palette", "color-response"):
                if "color" in bm:
                    pair["color"] = bm["color"]
                else:
                    pair.update(image=bm["image"], samples=bm["samples"])
                if kind == "material-palette":
                    pair["band"] = b["materialBand"]
                else:
                    pair["features"] = deepcopy(am["features"])
            elif kind == "rule-applicability":
                pair.update(features=deepcopy(am["features"]), target=bm["included"])
            else:
                fail("unsupported_style_alignment", "Automatic source correspondence has no actual extraction semantics", kind=kind)
            pairs.append(pair)
        result = {"schema": "asterion.style-correspondence/1", "neutral": deepcopy(declaration["neutral"]), "target": deepcopy(declaration["target"]),
            "controlState": deepcopy(declaration["controlState"]), "attribution": declaration["attribution"], "pairs": pairs,
            "construction": {"kind": "exact-native-role-and-relation-correspondence", "declarationDigest": digest(declaration),
                "sourceAnnotationDigests": [digest(value) for value in annotations], "independentReverificationRequired": True}}
        if declaration.get("intervention") is not None:
            result["intervention"] = deepcopy(declaration["intervention"])
        return result
    finally:
        budget.release(allocation)
