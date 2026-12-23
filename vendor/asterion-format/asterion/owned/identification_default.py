"""Owned generic characterization, separate from a corpus identity authority."""
from __future__ import annotations

from .contracts import OwnedFault, digest


def acquired_default_taxonomy(record, *, available_evidence=None):
    """Validate actual acquired taxonomy content, without inventing seed terms.

    The default supplies generic characterization when K07 is not clipped. It
    cannot authorize a corpus identity: that still needs a pinned catalog entry
    and the independently owned Character comparison graph.
    """
    from ..knowledge_providers import keyed, taxonomy_order
    if not isinstance(record, dict) or not record.get("evidence") or not record.get("revision"):
        raise OwnedFault("unacquired", "Identification has no acquired owned default taxonomy")
    taxonomy = record.get("sourceTaxonomy", record.get("taxonomy"))
    if not isinstance(taxonomy, dict) or not taxonomy.get("families") or not taxonomy.get("terms"):
        raise OwnedFault("unacquired", "Owned default taxonomy has no operational families and terms")
    if record["revision"] != digest(taxonomy):
        raise OwnedFault("integrity_failure", "Owned default taxonomy differs from its pinned actual content")
    roots = record["evidence"]
    if not isinstance(roots, list) or not roots or any(not isinstance(root, str) or not root for root in roots):
        raise OwnedFault("unavailable_evidence", "Owned taxonomy requires exact acquired evidence roots")
    if available_evidence is not None and not set(roots) <= set(available_evidence):
        raise OwnedFault("unavailable_evidence", "Default taxonomy authority leaves its acquired evidence closure",
                         missing=sorted(set(roots) - set(available_evidence)))
    families, terms = keyed(taxonomy["families"]), keyed(taxonomy["terms"])
    for identity, family in families.items():
        if family.get("canonicalID", identity) != identity or family.get("scope") not in ("subject", "image"):
            raise OwnedFault("invalid_taxonomy", "Owned default family changed identity or evidence scope", family=identity)
        if not family.get("definition") or not family.get("evidence") or not set(family["evidence"]) <= set(roots):
            raise OwnedFault("unavailable_evidence", "Owned characterization family lacks its actual definition/evidence", family=identity)
    for identity, term in terms.items():
        if term.get("canonicalID", identity) != identity or term.get("family") not in families:
            raise OwnedFault("invalid_taxonomy", "Owned default term changed identity or family", term=identity)
        if not term.get("definition") or not term.get("evidence") or not set(term["evidence"]) <= set(roots):
            raise OwnedFault("unavailable_evidence", "Owned characterization term lacks its actual definition/evidence", term=identity)
    for relation in taxonomy.get("relations", ()):
        if not relation.get("id") or not relation.get("type") or not relation.get("evidence") or not set(relation["evidence"]) <= set(roots):
            raise OwnedFault("unavailable_evidence", "Default taxonomy relation has no actual owned interpretation/evidence")
        for port in relation.get("ports", {}).values():
            if port not in families and port not in terms:
                raise OwnedFault("invalid_taxonomy", "Owned taxonomy relation leaves actual family/term authority")
    normalized = {**taxonomy, "families": families, "terms": terms}
    normalized["subjectOrder"] = taxonomy_order(normalized)
    normalized["sceneryOrder"] = taxonomy_order(normalized, scenery=True)
    if set(normalized["subjectOrder"]) != set(families):
        raise OwnedFault("invalid_taxonomy", "Owned default order omits an actual recognition family")
    return {**record, "sourceTaxonomy": taxonomy, "taxonomy": normalized, "corpusIdentityAuthority": False,
            "purpose": "owned-default-generic-characterization"}


def traverse_default(record, observations, subject, *, scenery=False, budget=None):
    declared = acquired_default_taxonomy(record)
    taxonomy = declared["taxonomy"]
    if scenery and subject is not None:
        raise OwnedFault("invalid_scope", "Scenery-only traversal cannot have a subject")
    order = taxonomy["sceneryOrder"] if scenery else [
        name for name in taxonomy["subjectOrder"]
        if taxonomy["families"][name]["scope"] == ("subject" if subject is not None else "image")]
    if not isinstance(observations, dict) or set(observations) - set(order):
        raise OwnedFault("invalid_scope", "Observation includes an unknown or out-of-scope family")
    rows = []
    for family in order:
        if budget is not None:
            budget.charge(work=1)
        authority = taxonomy["families"][family]
        observation = observations.get(family, {"status": "missing-evidence"})
        status = observation.get("status")
        if status not in ("accepted", "missing-evidence", "unsupported", "deferred-review", "inapplicable", "not-visible"):
            raise OwnedFault("invalid_observation", "Observation has no valid evidence state")
        if status != "missing-evidence" and observation.get("subject") != subject:
            raise OwnedFault("cross_subject_evidence", "Owned generic characterization crosses actual subject support")
        values = observation.get("values", [])
        if observation.get("family", family) != family or not isinstance(values, list) or any(
                not isinstance(term, str) or term not in taxonomy["terms"] or taxonomy["terms"][term]["family"] != family for term in values):
            raise OwnedFault("invalid_observation", "Observation leaves its canonical family")
        if status == "accepted" and (not values or observation.get("source") is None or observation.get("support") is None
                or observation.get("visibility") != "visible" or observation.get("applicability") != "applicable"):
            raise OwnedFault("unsupported_observation", "Accepted observation has no visible applicable canonical evidence")
        rows.append({"family": family, "authority": authority, "observation": observation, "subject": subject})
    return {"rows": rows, "canonicalFactsAssertedVisible": False, "subject": subject, "state": "traversed",
            "taxonomyRevision": declared["revision"], "corpusIdentityAuthority": False}
