"""Asterion-side immutable acquisition indexes and native Creator handoff.

Indexes refer to authorized existing original resources and actual paired native
records. They carry no independent taxonomy definitions or canonical allocator.
The standard neutral writer owns publication; this module neither reads a
corpus nor starts execution while being imported.
"""
from __future__ import annotations

from copy import deepcopy
from .contracts import OwnedFault, digest


def corpus_pages(namespace, identity, samples, *, count, page_size, mint_identity):
    """Yield bounded actual page records, then their complete header record.

    The recipient stages these records in its existing authorized native
    writer transaction. The header is yielded only after every declared sample
    exists, so an interrupted enumeration cannot claim a complete corpus.
    Original canonical IDs, source pins, corrections and evidence are retained
    verbatim in each row; no raw original media is duplicated here.
    """
    if type(count) is not int or count <= 0 or type(page_size) is not int or not 1 <= page_size <= 512 or not identity.startswith(namespace + ":"):
        raise OwnedFault("invalid_native_corpus", "A native corpus index needs its actual owner, count and bounded page extent")
    pages, rows, consumed = [], [], 0
    partition = None
    for source in samples:
        if consumed >= count:
            raise OwnedFault("stale_receipt", "Actual source enumeration exceeds its frozen corpus extent")
        row = deepcopy(source)
        selected_partition = row.get("partition")
        if partition is None:
            partition = selected_partition
        if (selected_partition not in ("construction", "character-metric") or selected_partition != partition
                or not row.get("rightsReceipt") or not row.get("groups") or not row.get("sources")):
            raise OwnedFault("invalid_evidence", "Native acquisition requires one authorized unsealed observation partition per immutable index")
        if (selected_partition == "construction" and not row.get("preparations")
                or selected_partition == "character-metric" and row.get("preparations", []) != []):
            raise OwnedFault("invalid_evidence", "Statistical preparation and calibrated-only reconstruction use distinct native corpus partitions")
        if "ordinal" in row and row["ordinal"] != consumed:
            raise OwnedFault("stale_receipt", "Source ordinal disagrees with the immutable actual corpus enumeration")
        for value in row["sources"].values():
            if value.get("kind") not in ("original-media", "native-record") or not isinstance(value.get("resource"), dict):
                raise OwnedFault("invalid_evidence", "Native acquisition source must be an actual original resource or paired native record")
            if value["kind"] == "original-media" and not all(value.get(key) for key in ("sha256", "bytes", "mime")):
                raise OwnedFault("invalid_evidence", "Original acquisition media lacks its exact byte identity and representation")
            if value["kind"] == "native-record" and not value.get("digest"):
                raise OwnedFault("invalid_evidence", "Paired native labels require their exact signed-record observation digest")
        row["ordinal"] = consumed
        rows.append(row)
        consumed += 1
        if len(rows) == page_size or consumed == count:
            page = mint_identity()
            if not isinstance(page, str) or not page.startswith(namespace + ":") or page == identity or page in pages:
                raise OwnedFault("invalid_identity", "A corpus page needs its own native UUID in the existing owner's namespace")
            pages.append(page)
            yield {"id": page, "kind": "Object", "type": "acquisition:corpus-page",
                "payload": {"schema": "asterion.native-corpus-page/1", "corpus": identity,
                            "first": consumed - len(rows), "rows": rows}}
            rows = []
    if consumed != count or rows:
        raise OwnedFault("incomplete_evidence", "An incomplete actual source enumeration cannot seal a corpus header")
    yield {"id": identity, "kind": "Object", "type": "acquisition:corpus",
        "payload": {"schema": "asterion.native-corpus/1", "count": count, "pageSize": page_size,
            "pages": pages, "source": "authorized-existing-native-source-pins",
            "partitionPolicy": ("character-metric-only-with-live-rights-and-independent-group-exclusion"
                                if partition == "character-metric"
                                else "construction-only-with-live-rights-and-independent-group-exclusion"),
            "claimsCanonicalTruth": False}}


class NativeCorpusResolver:
    """Bind actual immutable corpus selections to an ordinary Creator item.

    The native session's host-only ``taskRuntime.acquisition`` carries the
    approved index pins, current resource capabilities, rights and budgets.
    Work items select only declared corpus/ordinal evidence, never authority,
    source paths or numeric target values.
    """
    def __init__(self, *, grant_identity, selections):
        if not isinstance(grant_identity, str) or not grant_identity:
            raise OwnedFault("permission_denied", "Native corpus resolution needs an actual acquisition grant identity")
        self.grant_identity, self.selections = grant_identity, deepcopy(selections)

    def native_evidence(self, item):
        if item.grant != self.grant_identity:
            raise OwnedFault("permission_denied", "Creator work item names another corpus acquisition authority")
        selected = self.selections.get(item.identity)
        if not isinstance(selected, list) or not 1 <= len(selected) <= 64:
            raise OwnedFault("unavailable_evidence", "Owned native architecture construction needs its actual bounded source selections")
        result, seen = [], set()
        for value in selected:
            if not isinstance(value, dict) or set(value) not in ({"corpus", "ordinal", "evidenceRoots"},
                                                                  {"corpus", "ordinal", "evidenceRoots", "use"}):
                raise OwnedFault("permission_denied", "Actual source selection must retain exact corpus, ordinal and evidence authority")
            corpus, ordinal, roots = value["corpus"], value["ordinal"], value["evidenceRoots"]
            if "use" in value and (value["use"] != "character-metric" or item.derivative != "K01"):
                raise OwnedFault("permission_denied", "Only a K01 work item can select the calibrated reconstruction partition")
            if (not isinstance(corpus, str) or not corpus or type(ordinal) is not int or ordinal < 0
                    or not isinstance(roots, (list, tuple)) or not roots
                    or not all(isinstance(root, str) and len(root) == 64 and
                               all(ch in "0123456789abcdef" for ch in root) for root in roots)
                    or len(set(roots)) != len(roots) or not set(roots) <= set(item.evidence_roots)
                    or (corpus, ordinal) in seen):
                raise OwnedFault("permission_denied", "Actual selected corpus evidence is outside this Creator item's frozen source authority")
            seen.add((corpus,ordinal))
            row = {"corpus":corpus,"ordinal":ordinal,"evidenceRoots":sorted(roots)}
            if "use" in value:
                row["use"] = value["use"]
            result.append(row)
        return result


def construct_native(provider, item, context, budget):
    """Run the connected native acquisition job after later explicit authority.

    Parameter storage, optimization, sample preparation, continuation and full
    file assembly all run through the same native C/JNI session. The returned
    candidate still needs the ordinary independent verifier and canonical CAS.
    """
    if provider.authority.get("executionAuthorized") is not True or provider.authority.get("trainingAuthorized") is not True or provider.authority.get("constructionGrant") is not True:
        raise OwnedFault("permission_denied", "Actual future native acquisition and complete construction grants are required")
    selected = provider.corpus_resolver.native_evidence(item)
    construction = deepcopy(item.objective["portable_objective"])
    if construction.get("identity", item.identity) != item.identity:
        raise OwnedFault("invalid_identity", "Native reconstruction cannot replace the frozen work-item entity")
    construction["identity"] = item.identity
    if construction.get("namespace") != item.authority or construction.get("namespace") != item.objective.get("namespace"):
        raise OwnedFault("invalid_identity", "Native full-file construction targets the existing independent work-item authority")
    architecture = deepcopy(item.objective["architecture_objective"])
    if set(architecture) - {"goals", "constraints", "nativeBoundaries", "evidenceBindings", "availableParents", "repair", "original"} or set(construction) - {"namespace", "identity", "identities", "profile_contract", "export_policy", "goals", "constraints", "nativeInputs", "existingFile", "immutableEvidence", "repair", "original", "collectionSource"}:
        raise OwnedFault("permission_denied", "File-owned acquisition receives only its declared objective fields, never host authority or private paths")
    request = {"namespace": item.authority, "derivative": item.derivative, "identity": item.identity, "mode": item.mode,
        "architectureOperation": provider.architecture_operation, "constructionOperation": provider.construction_operation,
        "acquisitionOperation": provider.authority["nativeAcquisitionOperation"],
        "architectureObjective": architecture,
        "constructionObjective": construction, "seed": item.seed, "evidence": selected}
    if provider.authority.get("nativeReconstructionOperation") is not None:
        request["reconstructionOperation"] = provider.authority["nativeReconstructionOperation"]
    job = digest({"work": item.identity, "provider": context.backend.revision, "request": request})
    status = context.backend._request({"method": "nativeAcquisition", "operation": "start", "job": job, "request": request}, budget)
    while status.get("phase") not in ("complete", "cancelled", "rejected"):
        budget.charge()
        prior = status.get("sequence")
        status = context.backend._request({"method": "nativeAcquisition", "operation": "advance", "job": job}, budget)
        if type(status.get("sequence")) is not int or type(prior) is not int or status["sequence"] <= prior:
            raise OwnedFault("invalid_continuation", "Native acquisition made no authenticated checkpoint progress")
    if status.get("phase") == "cancelled":
        raise OwnedFault("cancelled", "The actual native acquisition job was cancelled; previous source state remains authoritative")
    if status.get("phase") == "rejected":
        raise OwnedFault("unavailable_evidence", "Actual native reconstruction did not obtain the required operative Knowledge", pending=status.get("pending"))
    result = context.backend._request({"method": "nativeAcquisition", "operation": "candidate", "job": job}, budget)
    native = result.get("nativeCandidate", {})
    if result.get("sourceRevision") != context.backend.revision or result.get("derivative") != item.derivative or result.get("canonicalWrite") is not False or result.get("acquisitionPerformed") is not True or native.get("namespace") != item.authority or native.get("portableClosure") is not True:
        raise OwnedFault("invalid_candidate", "Native acquisition did not return the exact complete unaccepted target closure")
    bindings = result.get("initialEvidenceBindings")
    if not isinstance(bindings, list) or len(bindings) != len(selected):
        raise OwnedFault("invalid_candidate", "Native acquisition did not return its actual initial source bindings")
    observed = set()
    for wanted, actual in zip(selected, bindings):
        if (not isinstance(actual, dict) or actual.get("corpus") != wanted["corpus"]
                or actual.get("ordinal") != wanted["ordinal"] or actual.get("use") != wanted.get("use")
                or actual.get("requestedRoots") != wanted["evidenceRoots"]
                or not isinstance(actual.get("observedRoots"), list)
                or not set(wanted["evidenceRoots"]) <= set(actual["observedRoots"])):
            raise OwnedFault("invalid_candidate", "Native acquisition substituted its authorized initial evidence")
        observed.update(wanted["evidenceRoots"])
    return {"derivative": item.derivative, "native": native, "evidence": [root for root in item.evidence_roots if root in observed],
        "initialEvidenceBindings": bindings,
        "uncertainty": native.get("uncertainty", []), "status": "native_unaccepted_candidate",
        "providerRevision": context.backend.revision, "architectureAcquisition": native.get("architectureAcquisition"),
        "nativeAcquisitionJob": job, "independentAcceptance": "pending"}
