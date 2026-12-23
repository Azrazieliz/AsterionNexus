"""Character-owned vocal evidence, availability and partial acquisition.

A missing recording is not an invented speaker, an inapplicable character or a
reason to discard independently acquired geometry and appearance. Attributed
recordings and owned vocal realization have separate availability. This module
records that distinction without creating another canonical identity or a
fallback synthesis mechanism. Independent vocal acceptance remains required.
"""
from __future__ import annotations

from copy import deepcopy

from .owned.contracts import OwnedFault


def _fail(code, reason, **details):
    raise OwnedFault(code, reason, **details)


def _missing_regimes(voice, *, domain="character"):
    coverage = voice.get("coverage", {})
    regimes = coverage.get("regimes", ())
    if not isinstance(regimes, list):
        return []
    return [{"role":domain+".voice.regime", "register":row["register"], "state":row["state"],
        "reason":"The actual independently held-out recording support does not yet admit this vocal regime."}
        for row in regimes if isinstance(row,dict) and row.get("register") and row.get("state") in
            ("missing-independent-aligned-evidence","unsupported-acoustic-fit")]


def vocal_plan(voice, canonical_identity, evidence_roots, *, domain="character"):
    """Normalize declared acquisition state before binding its actual closure.

    Labels here are construction selectors. The provider separately resolves
    every retained sample and mechanism; it never substitutes this record for
    audio bytes, native vocal intelligence or an independent quality witness.
    """
    if not isinstance(voice, dict):
        _fail("invalid_vocal_state", "Character voice must retain an explicit native acquisition state")
    result = deepcopy(voice)
    if result.get("canonicalIdentity", canonical_identity) != canonical_identity:
        _fail("identity_scope", "The voice pack belongs to its existing Character identity")
    result["canonicalIdentity"] = canonical_identity
    for key in ("samples", "mechanisms"):
        values = result.get(key, [])
        if not isinstance(values, (list, tuple)) or any(not isinstance(value, str) or not value for value in values) or len(set(values)) != len(values):
            _fail("invalid_vocal_state", "Vocal selectors must name distinct actual recordings or owned operations", field=key)
        result[key] = list(values)
    if any(operation in (domain+".voice", domain+".voice.status") for operation in result["mechanisms"]):
        _fail("unbound_vocal_identity", "Public vocal bindings cannot substitute for the independently acquired underlying identity mechanism")
    identity_operation = result.get("identityOperation")
    if identity_operation is not None:
        if not isinstance(identity_operation, str) or not identity_operation or identity_operation in (domain+".voice", domain+".voice.status"):
            _fail("unacquired_vocal_identity", "Vocal identity must bind a distinct actual owned performance-to-realization operation")
        if identity_operation not in result["mechanisms"]:
            result["mechanisms"].append(identity_operation)
    states = ("missing-evidence", "unsupported", "partial", "acquired")
    declared = result.get("state")
    if declared is not None and declared not in states:
        _fail("invalid_vocal_state", "Vocal acquisition must distinguish missing, unsupported, partial and acquired content")
    if not set(result.get("evidence", ())) <= set(evidence_roots):
        _fail("permission_denied", "Vocal acquisition cannot assert source evidence outside the authorized Character construction")
    content = bool(result["samples"] or result["mechanisms"])
    actual_state = "acquired" if result["samples"] and identity_operation else "partial" if content else "missing-evidence"
    if actual_state == "acquired" and _missing_regimes(result,domain=domain):
        actual_state = "partial"
    if declared == "unsupported":
        unsupported = result.get("unsupportedEvidence", ())
        if content or not result.get("reason") or not unsupported or not set(unsupported) <= set(evidence_roots):
            _fail("unsupported_vocal_claim", "Unsupported acquisition needs actual scoped evidence and cannot conceal retained usable vocal content")
        # This is the current evidence's acquisition status, never a claim that
        # the canonical Character cannot speak or that voice is inapplicable.
        actual_state = "unsupported"
    elif declared is not None and declared != actual_state:
        _fail("inconsistent_vocal_state", "Declared vocal completeness disagrees with its actual construction selectors",
            declared=declared, available=actual_state)
    result["state"] = actual_state
    for generated in ("availability", "publicOperation", "statusOperation"):
        result.pop(generated, None)
    return result


def attributed_sample(descriptor, canonical_identity, evidence_roots):
    """Reject unattributed sound masquerading as a Character's voice pack."""
    attribution = descriptor.get("attribution")
    if not descriptor.get("mime", "").startswith("audio/") or not isinstance(attribution, dict) \
            or attribution.get("canonicalIdentity", attribution.get("character")) != canonical_identity:
        _fail("invalid_voice_sample", "A voice sample must retain actual playable audio attributed to this exact Character identity")
    evidence = descriptor.get("evidence", ())
    if not evidence or not set(evidence) <= set(evidence_roots) or not (descriptor.get("source") or descriptor.get("provenance")):
        _fail("unattributed_voice_sample", "Character recordings require actual authorized source evidence and retained provenance")
    return descriptor


def vocal_availability(voice, *, sample_objects, mechanism_objects, public_operation, evidence_roots, domain="character"):
    """Describe actual bound content; absence never creates a completion claim."""
    samples, mechanisms = list(sample_objects), list(mechanism_objects)
    missing_regimes = _missing_regimes(voice,domain=domain)
    complete = bool(samples and public_operation) and not missing_regimes
    state = "acquired" if complete else "partial" if samples or mechanisms else voice["state"]
    missing = list(missing_regimes)
    if not samples:
        missing.append({"role": domain+".voice.samples", "state": "missing-evidence",
            "reason": "No attributed playable recordings are retained in this Character revision."})
    if not public_operation:
        missing.append({"role": domain+".voice.mechanisms", "state": "not-acquired",
            "reason": "No acquired Character-owned performance-to-vocal realization is available in this revision."})
    if complete:
        summary = "Attributed recordings and an owned vocal realization are available. Independent vocal quality acceptance remains required."
    elif samples and public_operation:
        summary = "Attributed recordings and scoped vocal realization are available. Some recorded regimes remain unsupported or incomplete."
    elif samples:
        summary = "Attributed recordings are playable. Character-specific vocal realization has not been acquired."
    elif public_operation:
        summary = "An owned vocal realization is available. The attributed playable recording pack is incomplete."
    elif state == "unsupported":
        summary = "The retained evidence does not support vocal acquisition within its documented scope."
    else:
        summary = "Vocal evidence has not been acquired for this revision. Existing visual Character knowledge remains available."
    if domain=="artist":
        summary=summary.replace("Character","Artist").replace("visual Artist knowledge","musical Artist knowledge")
        for row in missing: row["reason"]=row["reason"].replace("Character","Artist")
    return {"schema": "asterion."+domain+"-vocal-availability/1", "canonicalIdentity": voice["canonicalIdentity"],
        "state": state, "summary": summary, "scope": "currently-retained-authorized-knowledge",
        "sampleObjects": samples, "mechanismObjects": mechanisms, "sampleCount": len(samples),
        "playbackAvailable": bool(samples), "identityRealizationAvailable": bool(public_operation),
        "identityMechanism": public_operation, "constructionComplete": complete,
        "missingObligations": missing, "evidenceScope": list(evidence_roots),
        "coverage": deepcopy(voice.get("coverage", {"state": "unassessed", "regimes": {}})),
        "unsupportedEvidence": deepcopy(voice.get("unsupportedEvidence", [])),
        "reason": voice.get("reason"), "independentAcceptance": "required"}


def compile_vocal_status(profile_id, *, domain="character"):
    """Read the current retained state under the ordinary native authority."""
    from .knowledge_providers import Program, R, G, owned_profile_domain
    return Program(R(availability=G(owned_profile_domain(profile_id, domain), "/voice/availability")))
