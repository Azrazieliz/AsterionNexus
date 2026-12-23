"""G11 independent read-only K07 traversal after the Creator is closed.

Expectations belong only to the independently frozen trial truth. This code
does not synthesize taxonomy attributes, allocate identities or qualify E08.
"""
from __future__ import annotations

import re

from .contracts import OwnedFault, digest
from .conformance import reserved
from .ownership import inventory


KIND = "g11CleanTaxonomy"
OUTPUT = "g11-independent-clean-taxonomy"
TRUTH = "g11TaxonomyAuthority"
SCOPES = ("subject", "image", "scenery")
SUBJECT = "g11:unobserved-subject"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_taxonomy", message)


def _pin(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _name(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "taxonomy"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Taxonomy selects only its independently captured Creator output")
    scope = step["taxonomy"]
    if (not isinstance(scope, dict) or set(scope) != {"familyLimit", "collectionLimit"}
            or type(scope["familyLimit"]) is not int or not 1 <= scope["familyLimit"] <= 4096
            or type(scope["collectionLimit"]) is not int or not 1 <= scope["collectionLimit"] <= 512):
        _fail("Clean Taxonomy requires explicit bounded read-only family and collection limits")
    return scope


def validate_truth(truth, frozen, scope):
    authority = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(authority, dict) or set(authority) != {"evidence", "familyRosters", "catalogPrefix", "catalogCount"}
            or not frozen.get("evidence") or authority["evidence"] != frozen["evidence"]
            or not isinstance(authority["familyRosters"], dict) or set(authority["familyRosters"]) != set(SCOPES)):
        _fail("Clean Taxonomy needs an independently frozen authority roster, not candidate-generated expectations")
    names = {}
    for mode in SCOPES:
        rows = authority["familyRosters"][mode]
        if (not isinstance(rows, list) or not 0 < len(rows) <= scope["familyLimit"]
                or any(not isinstance(row, dict) or set(row) != {"identity", "authoritySha256"}
                       or not _name(row["identity"]) or not _pin(row["authoritySha256"]) for row in rows)):
            _fail("K07 held-out family order needs exact identities and authority fingerprints")
        names[mode] = {row["identity"]: row["authoritySha256"] for row in rows}
        if len(names[mode]) != len(rows):
            _fail("K07 expected family order repeats an identity")
    if (set(names["subject"]) & set(names["image"]) or names["scenery"] != names["image"]
            or len(names["subject"]) + len(names["image"]) > scope["familyLimit"]):
        _fail("K07 subject and image families must stay disjoint; scenery reorders the image scope")
    count, cards = authority["catalogCount"], authority["catalogPrefix"]
    if (type(count) is not int or not 0 <= count < 2**64 or not isinstance(cards, list)
            or len(cards) != min(scope["collectionLimit"], count)
            or any(not isinstance(row, dict) or set(row) != {"identity", "lifecycle"}
                   or not isinstance(row["identity"], str) or re.fullmatch(r"CH[0-9]{1,18}", row["identity"]) is None
                   or row["lifecycle"] not in ("active", "retired") for row in cards)):
        _fail("K07 needs an independently known collection prefix, explicitly empty when not yet populated")
    ordinals = [int(card["identity"][2:]) for card in cards]
    if any(a >= b for a, b in zip(ordinals, ordinals[1:])):
        _fail("Independent K07 prefix does not preserve strictly increasing canonical IDs")
    return authority


def requests(scope, revision):
    return {
        **{key: {"method": "nativeInvoke", "operation": "taxonomy.traverse", "revision": revision,
                 "inputs": {"subject": SUBJECT if key == "subject" else None,
                            "sceneryOnly": key == "scenery", "observations": {}}} for key in SCOPES},
        "collection": {"method": "nativeInvoke", "operation": "taxonomy.collection-page", "revision": revision,
                       "inputs": {"revision": revision, "limit": scope["collectionLimit"], "cursor": None}},
    }


def _output(row):
    native = row.get("result") if isinstance(row, dict) else None
    value = native.get("result") if isinstance(native, dict) else None
    if not isinstance(value, dict):
        _fail("Actual standalone K07 machine dispatch did not return ordinary native data")
    return value


def capture_taxonomy(trial, scope, namespace, revision, budget):
    roster, receipts = {}, {}
    steps = trial.native_state.get("steps", {})
    requested = requests(scope, revision)
    if set(steps) != set(requested):
        _fail("Clean K07 omitted an actual ordinary authority read")
    for mode, call in requested.items():
        row = steps[mode]
        proof = row.get("observation", {})
        value = _output(row)
        if (proof.get("actualNativeDispatch") is not True or proof.get("nativeOperation") != call["operation"]
                or proof.get("sourceNamespace") != namespace or proof.get("sourceRevision") != revision
                or proof.get("requestDigest") != digest(call) or not _pin(proof.get("resultDigest"))):
            _fail("K07 actual read borrowed a result from another source or operation")
        receipts[mode] = {key: proof[key] for key in ("nativeOperation", "sourceNamespace", "sourceRevision",
                         "requestDigest", "resultDigest", "actualNativeDispatch", "nativeReceipt", "nativeBudget", "wallNanoseconds")}
        if mode == "collection":
            entries, count = value.get("entries"), value.get("count")
            if (value.get("revision") != revision or value.get("canonical_order") is not True
                    or type(count) is not int or not 0 <= count < 2**64 or not isinstance(entries, list)
                    or len(entries) != min(count, scope["collectionLimit"])
                    or type(value.get("complete")) is not bool
                    or value["complete"] is not (count == len(entries))
                    or (value.get("next_cursor") is None) is not value["complete"]):
                _fail("Actual K07 collection violates the frozen ordered paging scope")
            cards = []
            for entry in entries:
                budget.charge(work=64)
                identity = entry.get("identity", entry.get("canonicalId")) if isinstance(entry, dict) else None
                if (not isinstance(identity, str) or re.fullmatch(r"CH[0-9]{1,18}", identity) is None
                        or entry.get("canonicalId", identity) != identity
                        or entry.get("lifecycle", "active") not in ("active", "retired")):
                    _fail("Ordinary K07 collection returned a malformed canonical CH identity")
                cards.append({"identity": identity, "lifecycle": entry.get("lifecycle", "active")})
            collection = {"catalogPrefix": cards, "catalogCount": count}
            continue
        subject = call["inputs"]["subject"]
        rows = value.get("rows")
        if (value.get("state") != "traversed" or value.get("subject") != subject
                or value.get("canonicalFactsAssertedVisible") is not False or not isinstance(rows, list)
                or not 0 < len(rows) <= scope["familyLimit"]):
            _fail("Actual K07 traversal asserted evidence or escaped its exact machine read")
        observed = []
        for record in rows:
            budget.charge(work=64)
            family = record.get("family") if isinstance(record, dict) else None
            if (not _name(family) or not isinstance(record.get("authority"), dict) or record.get("subject") != subject
                    or record["authority"].get("scope") != ("subject" if mode == "subject" else "image")
                    or record.get("observation") != {"status": "missing-evidence", "family": family, "subject": subject, "values": []}):
                _fail("K07 cannot convert an absent observation to a visible fact or mix image and Character scopes")
            authority = record["authority"]
            allocations = inventory(authority)
            size = sum(allocations.values())
            budget.charge(work=size + len(allocations))
            with reserved(budget, max(4096, size * 4)):
                observed.append({"identity": family, "authoritySha256": digest(authority)})
        roster[mode] = observed
    return {"familyRosters": roster, **collection, "canonicalFactsAssertedVisible": False, "mutationPerformed": False}, receipts


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual, receipts = result.get("taxonomyObservation", {}), proof.get("invocations")
    sealed = route["taxonomyTruth"]
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K07" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or not isinstance(receipts, dict) or set(receipts) != {*SCOPES, "collection"}
            or not isinstance(actual, dict) or actual.get("canonicalFactsAssertedVisible") is not False
            or actual.get("mutationPerformed") is not False):
        _fail("Retained native K07 does not match the independent clean read")
    for mode, call in requests(route["taxonomy"], revision).items():
        budget.charge(work=64)
        receipt = receipts[mode]
        if (not isinstance(receipt, dict) or receipt.get("actualNativeDispatch") is not True
                or receipt.get("nativeOperation") != call["operation"] or receipt.get("sourceNamespace") != route["namespace"]
                or receipt.get("sourceRevision") != revision or receipt.get("requestDigest") != digest(call)
                or not _pin(receipt.get("resultDigest"))):
            _fail("K07 retained native operation trace changed")
    for key in ("familyRosters", "catalogPrefix", "catalogCount"):
        if actual.get(key) != sealed[key]:
            _fail("Actual K07 open file differs from its independently frozen vocabulary order, authority or CH roster")
    return {**result, "dispatch": proof, "independentAuthorityEvidence": sealed["evidence"],
            "recognitionAcceptanceEstablished": False}
