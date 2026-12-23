"""Resolve Artist acquisition selectors against actual retained observations.

A construction proposal can select a measurement. It cannot supply its own
notes, acoustic samples, production coefficients or originality fingerprint as
if they had been measured. Test partitions remain manifest-only here.
"""
from __future__ import annotations

from copy import deepcopy
from .knowledge_providers import canonical, fail


SCHEMAS = {
    "scoreObservations": "asterion.artist-score-observation/1",
    "structureObservations": "asterion.artist-structure-observation/1",
    "instrumentObservations": "asterion.artist-acoustic-observation/1",
    "fingerprintObservations": "asterion.artist-fingerprint-observation/1",
    "mixObservations": "asterion.artist-mix-observation/1",
}


def grounded_artist_observations(artist, evidence, *, context, budget):
    roots, partitions, source_partitions = {}, {}, {}
    for source in evidence:
        for field in ("root", "id", "source_hash", "sha256", "revision"):
            root = source.get(field)
            if root:
                if root in roots and roots[root] != source:
                    fail("ambiguous_artist_evidence", "An Artist evidence identity addresses different original sources", root=root)
                roots[root] = source
    result, untouched = deepcopy(artist), []
    for field, schema in SCHEMAS.items():
        if not artist.get(field):
            continue
        grounded, identities = [], set()
        for selected in artist[field]:
            budget.charge(work=1)
            if not isinstance(selected, dict):
                fail("unbound_artist_observation", "Artist observations require actual native source selectors", field=field)
            identity, work, partition = selected.get("id"), selected.get("sourceWork"), selected.get("partition")
            source_roots = selected.get("evidence")
            if not isinstance(identity, str) or not identity or identity in identities or not isinstance(work, str) or not work \
                    or partition not in ("fit", "selection", "test") or not isinstance(source_roots, list) or not source_roots \
                    or any(root not in roots for root in source_roots):
                fail("unscoped_artist_observation", "Measured music needs its original identity, source work, roots and fixed partition", field=field)
            identities.add(identity)
            if partitions.setdefault(work, partition) != partition:
                fail("artist_evidence_leakage", "One musical work cannot cross fit and independent evidence partitions", work=work)
            for root in source_roots:
                original = roots[root].get("sha256") or roots[root].get("source_hash") or root
                if source_partitions.setdefault(original, partition) != partition:
                    fail("artist_evidence_leakage", "Alternate selectors for the same recording cannot cross partitions", root=root)
            if partition == "test":
                if set(selected) != {"id", "sourceWork", "partition", "evidence"}:
                    fail("artist_evidence_leakage", "Untouched musical test works expose only fixed manifest identities")
                untouched.append({"family": field, **deepcopy(selected)})
                continue
            provenance = selected.get("measurementProvenance", {})
            root, object_id, extractor = (provenance.get(key) for key in ("sourceRoot", "nativeObject", "extractorRevision"))
            if root not in source_roots or not object_id or not extractor:
                fail("unbound_artist_observation", "A musical measurement needs its actual native Object and observer revision")
            observed = roots[root].get("nativeMeasurements", {}).get(object_id)
            if observed is None and provenance.get("handle") is not None:
                if context is None:
                    fail("unavailable_artist_observation", "An attached measurement requires its admitted native query capability")
                pin = provenance["handle"]
                handles = [handle for handle in context.handles if handle.namespace == pin.get("namespace")
                    and handle.revision == pin.get("revision") and handle.object_id == object_id and pin.get("object") == object_id]
                if len(handles) != 1:
                    fail("unavailable_artist_observation", "The measurement has no unique exact pinned native handle")
                reply = context.query(handles[0], {"operation": "get", "kind": "objects", "id": object_id, "limit": 1})
                records = reply.get("records", ())
                if len(records) != 1 or records[0].get("id") != object_id:
                    fail("unavailable_artist_observation", "The actual native query did not return its pinned measurement")
                observed = records[0].get("payload")
            actual = {key: value for key, value in selected.items() if key not in ("partition", "measurementProvenance")}
            if not isinstance(observed, dict) or observed.get("schema") != schema or observed.get("sourceWork") != work \
                    or observed.get("extractorRevision") != extractor or set(observed.get("sourceRoots", ())) != set(source_roots) \
                    or canonical(observed.get("observation")) != canonical(actual):
                fail("unsupported_artist_observation", "Proposed musical values differ from their actual retained evidence", observation=identity)
            grounded.append(deepcopy(selected))
        result[field] = grounded
    result["acquisitionEvidence"] = {"sourceWorks": partitions, "sourcePartitions": source_partitions,
        "untouchedTestWorks": untouched, "status": "source-grounded-unaccepted", "independentlyAccepted": False}
    return result
