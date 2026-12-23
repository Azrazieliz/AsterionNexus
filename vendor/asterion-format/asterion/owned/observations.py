"""Authorized raw-evidence import and the actual pinned E09 observation path.

Format selection and byte copying are generic host effects. Semantic inference
runs inside the acquired File Creator through its real file-owned operation;
the host never substitutes captions, fabricated labels or receiver adaptation.
"""
from __future__ import annotations

from copy import deepcopy
from pathlib import Path
import struct

from .contracts import OwnedFault
from .conformance import strict_json


def modality(record, budget):
    mime = record["mime"]
    if mime in ("image/apng", "image/gif", "video/mp4", "video/quicktime", "video/webm", "video/x-ivf", "application/zip", "application/x-ugoira"):
        return "video"
    if mime == "image/png":
        # PNG/APNG share a file signature. Read actual chunk boundaries until
        # image data, so an animation cannot be silently reduced to one image.
        with Path(record["path"]).open("rb") as source:
            if source.read(8) != b"\x89PNG\r\n\x1a\n":
                raise OwnedFault("invalid_evidence", "Authorized PNG media declaration differs from actual bytes")
            offset = 8
            while offset < record["bytes"]:
                budget.charge(work=1)
                header = source.read(8)
                if len(header) != 8:
                    raise OwnedFault("invalid_evidence", "Actual PNG source chunk is truncated")
                length, kind = struct.unpack(">I4s", header)
                if offset+length+12 > record["bytes"]:
                    raise OwnedFault("invalid_evidence", "Actual PNG chunk exceeds its pinned resource extent")
                if kind == b"acTL": return "video"
                if kind in (b"IDAT", b"IEND"): break
                source.seek(length+4, 1)
                offset += length+12
        return "image"
    if mime in ("image/jpeg", "image/webp"): return "image"
    if mime in ("audio/wav", "audio/x-wav", "audio/flac", "audio/mpeg", "audio/ogg", "audio/aac", "audio/mp4"): return "audio"
    if mime == "model/gltf-binary": return "geometry"
    if mime in ("text/plain", "text/markdown", "application/json", "application/asterion-native+json"): return "text"
    raise OwnedFault("unavailable_source_decoder", "Authorized raw evidence needs its actual supported source decoder", mime=mime)


def _source_clocks(records, allowed, budget):
    """Resolve actual companion timing originals, never caller-guessed FPS."""
    from .geometry_evidence import snapshot
    by_root = {}
    for record in records:
        root = record["root"]
        if root not in allowed:
            raise OwnedFault("permission_denied", "Evidence resolution exceeds the work item's admitted roots")
        if root in by_root:
            raise OwnedFault("conflicting_evidence", "An evidence root resolved to more than one original record", root=root)
        by_root[root] = record
    clocks = {}
    for record in records:
        companion = record.get("schedule_evidence")
        supplied = record.get("schedule")
        if companion is None:
            if supplied is not None:
                raise OwnedFault("missing_evidence", "External video timing must be bound to an authorized original")
            continue
        if record.get("native") is not None or record["mime"] not in ("application/zip", "application/x-ugoira"):
            raise OwnedFault("invalid_evidence", "A separate Ugoira clock applies only to actual raw archive evidence")
        if not isinstance(companion, str) or companion == record["root"] or companion not in by_root:
            raise OwnedFault("missing_evidence", "Separate Ugoira clock is outside admitted original evidence")
        metadata = by_root[companion]
        if metadata.get("native") is not None or metadata.get("mime") != "application/json":
            raise OwnedFault("invalid_evidence", "Ugoira clock requires its actual JSON source bytes")
        a, b = record.get("provenance"), metadata.get("provenance")
        if not isinstance(a, dict) or not isinstance(b, dict) or not a.get("source_group") or not a.get("work_group") or (
                a["source_group"], a["work_group"]) != (b.get("source_group"), b.get("work_group")):
            raise OwnedFault("conflicting_evidence", "Ugoira original and timing companion need an exact shared source/work provenance")
        raw = snapshot(metadata, budget, keep=True)
        budget.charge(reserve=len(raw)*32+8192)
        parsed = strict_json(raw, budget)
        if not isinstance(parsed, dict) or not isinstance(parsed.get("frames"), list) or not parsed["frames"]:
            raise OwnedFault("invalid_evidence", "Actual Ugoira timing manifest has no frame schedule")
        if supplied is not None and supplied != parsed:
            raise OwnedFault("conflicting_evidence", "Supplied timing differs from its original source bytes")
        clocks[record["root"]] = {"schedule": parsed, "root": companion, "sha256": metadata["sha256"],
            "resourceName":"evidence:"+metadata["sha256"]}
    return clocks


def observe_records(item, context, records, budget, *, operations, execution_authorized):
    """Return exact native observations and separately consumable media assets."""
    if execution_authorized is not True:
        raise OwnedFault("permission_denied", "Actual raw-source perception is outside the authorized code-only phase")
    from .native_backend import SessionBackend
    if not isinstance(context.backend, SessionBackend):
        raise OwnedFault("incompatible_host", "Owned raw perception requires the actual pinned native session")
    records = tuple(records)
    from .geometry_evidence import bind_bundles
    clocks = _source_clocks(records, set(item.evidence_roots), budget)
    bound_geometry = bind_bundles(records, set(item.evidence_roots), budget)
    output, resources = [], {}
    for record in records:
        if record["root"] not in item.evidence_roots:
            raise OwnedFault("permission_denied", "Raw perception cannot enlarge the work item's evidence scope")
        if record.get("native") is not None:
            output.append(record)
            continue
        binding = record.get("kkbp_bundle")
        geometry_source = bound_geometry.get((binding["manifest_root"], binding["member"])) if binding is not None else None
        clock = clocks.get(record["root"])
        roots = [record["root"]] + ([clock["root"]] if clock is not None else [])
        selected = modality(record, budget)
        operation = operations.get(selected) if isinstance(operations, dict) else None
        if not isinstance(operation, str) or not operation:
            raise OwnedFault("unavailable_owned_observer", "The selected File Creator lacks its actual admitted source observation operation", modality=selected)
        imported_mime = "application/zip" if record["mime"]=="application/x-ugoira" else record["mime"]
        # The host import stores unmodified bytes. Container aliases affect
        # discovery only; the owned decoder reads and verifies the real format.
        if imported_mime not in {"image/png", "image/apng", "image/gif", "image/jpeg", "image/webp", "audio/wav", "audio/flac", "audio/mpeg", "audio/ogg", "video/mp4", "video/webm", "application/zip", "model/gltf-binary", "text/plain"}:
            imported_mime = "text/plain" if selected == "text" else "application/octet-stream"
        imported = context.backend._request({"method":"nativeImport", "path":record["path"], "filename":Path(record["path"]).name,
            "mime":imported_mime, "maximumBytes":record["bytes"], "expectedSha256":record["sha256"],
            "purpose":"authorized evidence observation for independent file construction"}, budget)
        if imported.get("sha256") != record["sha256"] or imported.get("size") != record["bytes"] or imported.get("receiverUnchanged") is not True:
            raise OwnedFault("stale_receipt", "Captured raw evidence does not equal its authorized source identity")
        handle = {name:imported[name] for name in ("namespace", "revision", "object", "lease", "lease_epoch", "generation", "selector")}
        info = context.backend._request({"method":"nativeQuery", "operation":"resourceInfo", "id":handle["object"],
            **{name:value for name,value in handle.items() if name != "object"}}, budget)["info"]
        resource_name = "evidence:"+record["sha256"]
        resources[resource_name] = {"origin":"observed-input", "state":"materialized-evidence", "resource":handle,
            "descriptor":{"mime":record["mime"], "size":info["size"], "bytes":info["size"], "sha256":info["sha256"], "chunks":info["chunks"]},
            "evidence":roots, "lineage":{"rights":record.get("rights_receipt", record.get("rights")), "source":record.get("source"),
                "provenance":record.get("provenance"), "sourceHash":record["sha256"],
                **({"clockEvidence":{"root":clock["root"],"sha256":clock["sha256"],"resourceName":clock["resourceName"]}} if clock is not None else {}),
                **({"geometryBundle":{"manifestRoot":geometry_source["bundleManifestRoot"],"member":geometry_source["member"]}} if geometry_source is not None else {})}, "claimsCanonicalTruth":False}
        observed = context.backend._request({"method":"nativeInvoke", "namespace":context.backend.namespace, "revision":context.backend.revision,
            "operation":operation, "inputs":{"resource":handle, "objective":{"derivative":item.derivative,"identity":item.identity,
                "mode":item.mode,"obligations":list(item.obligations),"goals":item.objective.get("portable_objective", {}).get("goals")},
                "evidence":roots, "seed":item.seed, "revision":context.backend.revision, "deterministic":True,
                "track":record.get("track"), "schedule":clock["schedule"] if clock is not None else None, "embeddedImage":None}}, budget)["result"]
        if observed.get("state") != "unaccepted-observations" or observed.get("sourceRevision") != context.backend.revision or observed.get("sourceBytesPreserved") is not True or observed.get("completeSourceCoverage") is not True or observed.get("canonicalWrite") is not False or observed.get("receiverAdaptation") is not False:
            raise OwnedFault("incomplete_observation", "Owned perception did not retain/cover the actual immutable source")
        output.append({**record, "native":{"observations":observed["observations"], "source":observed["source"],
            "nativeResource":{"name":resource_name,"descriptor":resources[resource_name]["descriptor"],"source":handle},
            "perception":{"namespace":context.backend.namespace,"revision":context.backend.revision,"operation":operation,"seed":item.seed},
            **({"sourceGeometry":geometry_source} if geometry_source is not None else {}),
            **({"clockEvidence":{key:clock[key] for key in ("root","sha256","resourceName")}} if clock is not None else {}),
            "epistemic":"inferred-from-observed-source","claimsCanonicalTruth":False},
            "uncertainty":[{"scope":"semantic perception of actual source","status":"requires-independent-verification"}]})
    return output, resources
