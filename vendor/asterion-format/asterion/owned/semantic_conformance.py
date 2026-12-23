"""Independently owned executable conformance suites for native cooperation.

This constructor retains actual owner-supplied independent cases and connects
each check to an already materialized measurement program. It generates no
evidence, expected media, success verdict or adaptation of a receiving file.
The native host runs the actual source and evaluator before signing a binding.
"""
from __future__ import annotations

from copy import deepcopy
import re

from .contracts import OwnedFault, canonical


def fail(message, **details):
    raise OwnedFault("invalid_conformance", message, **details)


def prepare_suite(descriptor, measurements):
    if not isinstance(descriptor, dict) or set(descriptor) != {"id", "requiredContract", "cases"}:
        fail("A conformance suite needs its stable identity, exact receiver contract and independently supplied cases")
    identity, contract, cases = descriptor["id"], descriptor["requiredContract"], descriptor["cases"]
    if not isinstance(identity, str) or not 0 < len(identity) <= 256 or not isinstance(contract, dict):
        fail("The independent suite identity and receiver contract must be explicit")
    if contract.get("owner_revision") != "self" or contract.get("effects") != [] or not contract.get("inputs") or not contract.get("outputs"):
        fail("An ordinary cooperation suite retains the receiver's actual inference-only requirement")
    if not isinstance(cases, list) or not 0 < len(cases) <= 4096:
        fail("Independent conformance needs a complete bounded set of actual cases")
    identities, covered = set(), set()
    for case in cases:
        if not isinstance(case, dict) or set(case) != {"id", "inputs", "seed", "truth", "evidence", "independentGroup", "stratum", "checks"}:
            fail("Each independent case freezes its source input, separately held truth, seed, provenance and actual measurement checks")
        if not isinstance(case["id"], str) or not case["id"] or case["id"] in identities:
            fail("Independent case identities must be unique")
        identities.add(case["id"])
        if not isinstance(case["inputs"], dict) or set(case["inputs"]) != set(contract["inputs"]):
            fail("A conformance input must exercise the exact receiver's declared input ports", case=case["id"])
        if not isinstance(case["seed"], list) or len(case["seed"]) != 32 or any(type(value) is not int or not 0 <= value <= 255 for value in case["seed"]):
            fail("Each future execution must use its own exact frozen 32-byte seed")
        if not all(isinstance(case[key], str) and case[key] for key in ("independentGroup", "stratum")) or case["truth"] is None:
            fail("Independent truth, related-source grouping and applicability stratum must be present")
        if not isinstance(case["evidence"], list) or not case["evidence"]:
            fail("Expected observations require independently retained source evidence")
        for pin in case["evidence"]:
            if not isinstance(pin, dict) or not isinstance(pin.get("sha256"), str) or not re.fullmatch(r"[0-9a-f]{64}", pin["sha256"]) \
                    or not all(isinstance(pin.get(key), str) and pin[key] for key in ("source", "revision")) \
                    or pin.get("rights", {}).get("evaluate") is not True or pin.get("partition") != "conformance":
                fail("Every actual expected observation needs its source pin, evaluation right and independent conformance partition")
        if not isinstance(case["checks"], list) or not case["checks"]:
            fail("A conformance case cannot replace its actual observations with a label")
        seen = set()
        for check in case["checks"]:
            if not isinstance(check, dict) or set(check) != {"id", "metric", "operation"} or not all(isinstance(value, str) and value for value in check.values()):
                fail("A case check binds one exact independent metric and operation")
            if check["id"] in seen:
                fail("A case repeats a required observation")
            seen.add(check["id"])
            instrument = measurements.get(check["metric"])
            if not isinstance(instrument, dict) or instrument.get("operation") != check["operation"] or instrument.get("kind") != "exact":
                fail("Conformance requires its independently owned, already connected exact measurement", metric=check["metric"])
            covered.add(check["id"])
    if not set(contract.get("reference_checks", ())) <= covered:
        fail("The independent suite omits the receiver's required reference checks")
    result = {"schema": "asterion.semantic-conformance-suite/1", "requiredContract": deepcopy(contract), "cases": deepcopy(cases),
        "scope": "exact signed receiver requirement and independently frozen observed applicability",
        "conformanceExecuted": False, "witness": None}
    canonical(result)
    return result
