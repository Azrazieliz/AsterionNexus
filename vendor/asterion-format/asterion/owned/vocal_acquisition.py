"""Invoke the constructing E09's own vocal fit on its actual observed media.

This boundary grants no external model, path, canonical write or receiver
adaptation. Recording selection/alignment stays tied to the already admitted
WorkItem evidence. The native fitter owns the acoustic computation and returns
an explicitly unaccepted identity model or a precise incomplete result.
"""
from __future__ import annotations

from .contracts import OwnedFault
from .native_backend import SessionBackend
from .native_evaluation import observed_fingerprint


INPUTS = frozenset({"canonicalIdentity", "recordings", "seed"})
OUTPUTS = frozenset({"identityModel", "samples", "measurements", "coverage", "uncertainty", "state",
    "sourceRevision", "canonicalWrite", "acquisitionPerformed"})
RECORDING = frozenset({"name", "sourceRoot", "sha256", "resource", "provenance", "attribution", "alignment",
    "partition", "channel", "sampleInterval", "evidence"})


def fail(code, message, **details):
    raise OwnedFault(code, message, **details)


def acquire_vocal_identity(item, context, request, budget, *, operation=None, execution_authorized=False):
    if execution_authorized is not True:
        fail("permission_denied", "Vocal acquisition requires the separately authorized execution phase")
    if item.derivative not in ("K01","K05") or not isinstance(context.backend, SessionBackend):
        fail("incompatible_provider", "Vocal identity acquisition belongs to actual native Character or Artist construction")
    backend = context.backend
    if not context.is_pinned(backend.namespace, backend.revision) or context.budget is not budget:
        fail("stale_receipt", "Vocal acquisition must retain the constructor's exact revision and current work grant")
    if not isinstance(request, dict) or set(request) != INPUTS:
        fail("invalid_vocal_evidence", "Vocal acquisition requires the complete exact native request")
    identity = request["canonicalIdentity"]
    if not isinstance(identity, str) or not identity or (item.derivative=="K05" and identity!=item.identity):
        fail("invalid_vocal_evidence", "Vocal evidence needs the actual Character identity")
    entry = item.objective.get("canonicalEntry")
    if entry is not None and (not isinstance(entry, dict) or entry.get("identity") != identity):
        fail("identity_conflict", "Vocal acquisition cannot substitute another canonical Character identity")
    if request["seed"] != item.seed or type(request["seed"]) is not int:
        fail("stale_receipt", "Vocal acquisition changed its frozen construction stream")
    recordings = request["recordings"]
    if not isinstance(recordings, list):
        fail("invalid_vocal_evidence", "Vocal acquisition requires actual individually attributed recording windows")
    roots, names, source_partitions = set(item.evidence_roots), set(), {}
    for row in recordings:
        budget.charge(work=1)
        if not isinstance(row, dict) or set(row) != RECORDING:
            fail("invalid_vocal_evidence", "An acquisition recording changed its exact evidence boundary")
        if not isinstance(row["name"], str) or not row["name"] or row["name"] in names:
            fail("invalid_vocal_evidence", "Recording windows need distinct retained names")
        names.add(row["name"])
        if row["sourceRoot"] not in roots or row["partition"] not in {"fit", "heldout"}:
            fail("permission_denied", "Vocal acquisition cannot enlarge the admitted source or partition scope")
        sha = row["sha256"]
        if not isinstance(sha, str) or len(sha) != 64 or any(char not in "0123456789abcdef" for char in sha):
            fail("invalid_vocal_evidence", "A recording needs its exact observed original-byte digest")
        previous = source_partitions.setdefault(sha, row["partition"])
        if previous != row["partition"]:
            fail("evidence_leakage", "Windows from the same original cannot supply both fit and held-out vocal evidence")
        attribution, alignment = row["attribution"], row["alignment"]
        if not isinstance(attribution, dict) or attribution.get("canonicalIdentity") != identity or not isinstance(alignment, dict):
            fail("identity_conflict", "Vocal attribution/alignment does not belong to this actual Character")
        if alignment.get("sourceSha256") != sha:
            fail("stale_receipt", "Retained vocal alignment belongs to different original bytes")
        probe=alignment.get("nasalProbe")
        if probe is not None:
            if (not isinstance(probe,dict) or set(probe)!={"sourceRoot","sha256","protocolRevision","resource","size","sourceWork","sourceGroup"}
                    or attribution.get("status")!="supported" or probe["sourceRoot"]==row["sourceRoot"] or probe["sourceRoot"] not in roots
                    or probe["sourceRoot"] not in alignment.get("evidence",()) or type(probe["size"]) is not int or probe["size"]<=0):
                fail("permission_denied","Nasal acquisition needs a separately admitted original probe for this supported speaker")
            for scope in (probe["sha256"],probe["sourceWork"],probe["sourceGroup"]):
                if not isinstance(scope,str) or not scope:
                    fail("invalid_vocal_evidence","Independent nasal probe lacks actual source or work provenance")
                if source_partitions.setdefault(scope,row["partition"])!=row["partition"]:
                    fail("evidence_leakage","Independent probe originals cannot supply both fit and held-out vocal evidence")
            handle=probe["resource"]
            if (not isinstance(handle,dict) or not {"namespace","revision","object","lease","lease_epoch","generation","selector"}<=handle.keys()
                    or any(key in handle for key in ("path","signingKeyFile","hostView","outputView"))):
                fail("permission_denied","Nasal measurements require the actual query-scoped original probe")
            selected={key:handle[key] for key in ("namespace","revision","lease","lease_epoch","generation","selector")}
            info=backend._request({"method":"nativeQuery","operation":"resourceInfo","id":handle["object"],**selected},budget).get("info")
            if not isinstance(info,dict) or info.get("sha256")!=probe["sha256"] or info.get("size")!=probe["size"]:
                fail("stale_receipt","Nasal measurement sidecar changed before its native fit")
        expected = {row["sourceRoot"]}
        for descriptor in (attribution, alignment):
            evidence = descriptor.get("evidence")
            if not isinstance(evidence, list) or any(not isinstance(root, str) or root not in roots for root in evidence):
                fail("permission_denied", "Vocal attribution/alignment needs its complete admitted evidence roots")
            expected.update(evidence)
        if not isinstance(row["evidence"], list) or len(set(row["evidence"])) != len(row["evidence"]) or set(row["evidence"]) != expected:
            fail("invalid_vocal_evidence", "A recording must retain all source, alignment and attribution evidence")
        handle = row["resource"]
        needed = {"namespace", "revision", "object", "lease", "lease_epoch", "generation", "selector"}
        if not isinstance(handle, dict) or not needed <= handle.keys() or any(key in handle for key in ("path", "signingKeyFile", "hostView", "outputView")):
            fail("permission_denied", "Vocal recordings require actual query-scoped media handles")
        selected = {name: handle[name] for name in needed if name != "object"}
        observed = backend._request({"method": "nativeQuery", "operation": "resourceInfo", "id": handle["object"], **selected}, budget)
        info = observed.get("info")
        if not isinstance(info, dict) or info.get("sha256") != sha or not isinstance(info.get("mime"), str) or not (
                info["mime"].startswith(("audio/", "video/")) or info["mime"] == "application/octet-stream"):
            fail("stale_receipt", "Vocal fitting requires the exact actual authorized recording resource")
    manifest = backend._request({"method": "nativeQuery", "operation": "manifestMetadata", "namespace": backend.namespace,
        "revision": backend.revision}, budget)
    if manifest.get("namespace") != backend.namespace or manifest.get("revision") != backend.revision or manifest.get("profile") != "E09" or manifest.get("complete") is not True:
        fail("incompatible_provider", "Vocal fitting must use the exact constructing E09's signed export catalog")
    exports = manifest.get("exports", {})
    matches = [(name, entry) for name, entry in exports.items() if name.startswith("acquire/vocal-identity/")
        and (operation is None or operation in (name, entry.get("object")))]
    if len(matches) != 1:
        fail("unavailable_owned_vocal_acquisition" if not matches else "ambiguous_owned_vocal_acquisition",
            "Vocal acquisition needs one actual owned export under the frozen host selection", selected=operation, candidates=[name for name, _ in matches])
    export, selected = matches[0]
    mechanism = selected["object"]
    queried = backend._request({"method": "nativeQuery", "operation": "get", "kind": "mechanisms", "id": mechanism,
        "namespace": backend.namespace, "revision": backend.revision, "limit": 1}, budget)
    records = queried.get("records")
    if queried.get("complete") is not True or not isinstance(records, list) or len(records) != 1 or records[0].get("id") != mechanism:
        fail("unavailable_owned_vocal_acquisition", "The signed vocal export has no actual owned mechanism")
    contract = records[0].get("payload", {}).get("contract", {})
    from ..knowledge_vocal_acquisition import acquisition_contract
    expected_contract = acquisition_contract()
    if any(contract.get(field) != expected_contract[field] for field in ("id", "version", "inputs", "outputs", "effects", "preconditions", "postconditions", "numeric_policy", "fidelity", "reference_checks", "applicability")):
        fail("semantic_incompatibility", "Vocal acquisition must preserve its complete pure native fitting contract")
    invoked = backend._request({"method": "nativeInvoke", "namespace": backend.namespace, "revision": backend.revision,
        "operation": mechanism, "inputs": request}, budget)
    result = invoked.get("result")
    receipt = invoked.get("receipt")
    if not isinstance(result, dict) or set(result) != OUTPUTS or not isinstance(receipt, dict) or not receipt:
        fail("invalid_vocal_result", "Owned vocal fitting lacks its complete actual output and invocation evidence")
    if result["sourceRevision"] != backend.revision or result["canonicalWrite"] is not False or type(result["acquisitionPerformed"]) is not bool:
        fail("invalid_vocal_result", "Vocal fitting changed its source pin or crossed the canonical publication boundary")
    if result["state"] == "fitted-unaccepted-native-identity" and (result["acquisitionPerformed"] is not True or not isinstance(result["identityModel"], dict)):
        fail("invalid_vocal_result", "A fitted identity needs its actual native model and performed acquisition")
    observation = {"kind": "owned-vocal-acquisition", "namespace": backend.namespace, "revision": backend.revision,
        "operation": mechanism, "export": export, "requestDigest": observed_fingerprint(request,budget), "receipt": receipt,
        "budget": invoked.get("budget"), "canonicalIdentity": identity, "evidence": sorted({root for row in recordings for root in row["evidence"]})}
    context.receipts.append(observation)
    return {**result, "_nativeAcquisitionReceipt": observation}
