"""Host capability adapter for an actual E09-emitted independent file closure.

Domain inference and closure compilation run in the pinned File Creator. This
adapter copies only its exact acquired resource spans, stages the emitted bytes
through the existing neutral writer and leaves quality/publication decisions
to the existing independent verifier/owner authority. It is not a host model.
"""
from __future__ import annotations

from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import os
import tempfile

from .contracts import OwnedFault, canonical, digest
from .package import construct_digest
from .bundle import hashlib_file


def octets(value):
    value = value["nativeBytes"] if isinstance(value, dict) and set(value) == {"nativeBytes"} else value
    if not isinstance(value, list) or any(type(item) is not int or not 0 <= item <= 255 for item in value):
        raise OwnedFault("invalid_native_bytes", "A portable chunk requires its actual octets")
    return bytes(value)


def copy_owned_assets(native, backend, budget, directory, *, maximum_chunk_bytes, admitted_assets=None):
    """Materialize exact source-owned spans into an authorized candidate area."""
    if type(maximum_chunk_bytes) is not int or maximum_chunk_bytes <= 0:
        raise OwnedFault("unavailable_resource", "Portable chunk transfer requires an explicit admitted buffer extent")
    directory = Path(directory).resolve()
    directory.mkdir(parents=True, exist_ok=True)
    chunks = list(native["chunks"])
    if any("path" in chunk or "hostMaterialized" in chunk for chunk in chunks):
        raise OwnedFault("permission_denied", "The source-owned compiler cannot grant itself an ambient host path")
    copied = {}
    transfers = []
    admitted_assets = {} if admitted_assets is None else admitted_assets
    for asset in native["assetTransfers"]:
        handle, descriptor = asset["resource"], asset["descriptor"]
        intrinsic = handle["namespace"] == backend.namespace and handle["revision"] == backend.revision
        if not intrinsic:
            admitted = admitted_assets.get(asset["name"])
            if admitted is None or admitted["resource"] != handle or admitted["descriptor"] != descriptor or any(admitted.get(key) != asset.get(key) for key in ("origin", "model", "profile", "state", "acquisition", "lineage", "evidence", "trainable")):
                raise OwnedFault("permission_denied", "New acquired assets must be exact explicitly granted immutable task inputs")
        allowed = {"namespace", "revision", "object", "lease", "lease_epoch", "generation", "selector"}
        if set(handle)-allowed or not {"namespace", "revision", "object"} <= set(handle):
            raise OwnedFault("invalid_scope", "Portable parameter transfer cannot introduce a wider source capability")
        selection = {"namespace":handle["namespace"], "revision":handle["revision"], "id":handle["object"],
            **{key:handle[key] for key in ("lease", "lease_epoch", "generation", "selector") if key in handle}}
        info = backend._request({"method":"nativeQuery", "operation":"resourceInfo", **selection}, budget)
        if info.get("revision") != handle["revision"] or info["info"]["size"] != descriptor["bytes"] or info["info"]["sha256"] != descriptor["sha256"] or info["info"]["chunks"] != descriptor["chunks"]:
            raise OwnedFault("stale_receipt", "Owned parameter resource differs from its actual acquired descriptor")
        offset, complete_hash = 0, sha256()
        references = []
        for reference in descriptor["chunks"]:
            extent = reference["bytes"]
            if reference["kind"] != 6 or type(extent) is not int or not 0 < extent <= maximum_chunk_bytes or offset + extent > descriptor["bytes"]:
                raise OwnedFault("resource_exhausted", "Actual native parameter span exceeds its transfer grant")
            budget.charge(reserve=extent * 2)
            raw = None
            try:
                raw = bytearray()
                while len(raw) < extent:
                    start = offset + len(raw)
                    end = min(offset + extent, start + (1 << 20))
                    selected = backend._request({"method":"nativeResourceRead", **selection, "start":start, "end":end}, budget)
                    part = octets(selected["bytes"])
                    if selected.get("revision") != handle["revision"] or selected.get("start") != start or selected.get("end") != end or len(part) != end - start:
                        raise OwnedFault("stale_receipt", "Native source range differs from its exact immutable transfer")
                    raw.extend(part)
                    del part, selected
                if construct_digest(reference["kind"], raw) != reference["chunk"]:
                    raise OwnedFault("corrupt_closure", "Copied acquired parameter does not match its actual native chunk identity")
                raw_hash = sha256(raw).hexdigest()
                complete_hash.update(raw)
                target = directory / reference["chunk"]
                if target.exists():
                    with target.open("rb") as stream:
                        if target.stat().st_size != extent or hashlib_file(stream) != raw_hash:
                            raise OwnedFault("corrupt_closure", "Resumed candidate chunk path contains other bytes")
                else:
                    descriptor_, temporary = tempfile.mkstemp(prefix=".owned-transfer-", dir=directory)
                    try:
                        with os.fdopen(descriptor_, "wb") as stream:
                            stream.write(raw); stream.flush(); os.fsync(stream.fileno())
                        try:
                            os.link(temporary, target)
                        except FileExistsError:
                            with target.open("rb") as stream:
                                if target.stat().st_size != extent or hashlib_file(stream) != raw_hash:
                                    raise OwnedFault("conflicting_transfer", "Concurrent resumed transfer published different bytes")
                    finally:
                        os.unlink(temporary)
                copied[reference["chunk"]] = {"kind":reference["kind"], "path":str(target), "length":extent,
                    "expectedSha256":raw_hash, "hostMaterialized":True}
                references.append(dict(reference))
                offset += extent
            finally:
                del raw
                budget.release(extent * 2)
        if offset != descriptor["bytes"] or complete_hash.hexdigest() != descriptor["sha256"]:
            raise OwnedFault("corrupt_closure", "Materialized acquired parameter does not cover its complete native tensor")
        transfers.append({"name":asset["name"], "source":handle, "sha256":descriptor["sha256"], "chunks":references})
    # The directory entry itself is a durable continuation checkpoint. Candidate
    # publication is a later byte-identical native writer transaction.
    handle_ = os.open(directory, os.O_RDONLY)
    try: os.fsync(handle_)
    finally: os.close(handle_)
    result = dict(native)
    result["chunks"] = chunks + [copied[key] for key in sorted(copied)]
    result["assetTransfers"] = []
    result["materializedTransferReceipts"] = transfers
    return result



def _native_motion_studies(rows,budget):
    """Admit only inline typed view/kinematics; never source paths or fit values."""
    from math import isfinite
    from sys import float_info
    row_keys={"schema","name","fitSystem","driver","frameCount","view"}
    view_keys={"width","height","originPixels","pixelsPerMetre","backgroundRgba","rootMarkerRadiusPixels","rootMarkerRgba","links"}
    link_keys={"lengthMetres","restDirectionRadians","driverGain","radiusPixels","rgba","markerRadiusPixels","markerRgba"}
    scalar=lambda value:type(value) in (float,int) and abs(value)<=float_info.max and isfinite(value)
    def color(value):
        return isinstance(value,list) and len(value)==4 and value[3]==255 and all(type(channel) is int and 0<=channel<=255 for channel in value)
    def fail():
        raise OwnedFault("invalid_provider","Native Motion demonstrations require exact typed registered planar studies, not new paths or fitted values")
    if not isinstance(rows,list):fail()
    names=set()
    for study in rows:
        budget.charge(work=64)
        if (not isinstance(study,dict) or set(study)!=row_keys or study["schema"]!="asterion.native-motion-planar-study-request/1"
                or any(not isinstance(study[key],str) or not study[key] or len(study[key].encode("utf-8"))>4096
                       for key in ("name","fitSystem","driver"))
                or study["name"] in names or type(study["frameCount"]) is not int or study["frameCount"]<2):
            fail()
        names.add(study["name"])
        view=study["view"]
        if (not isinstance(view,dict) or set(view)!=view_keys or any(type(view[key]) is not int or view[key]<=0 for key in ("width","height"))
                or not isinstance(view["originPixels"],list) or len(view["originPixels"])!=2 or not all(map(scalar,view["originPixels"]))
                or any(not scalar(view[key]) or view[key]<=0 for key in ("pixelsPerMetre","rootMarkerRadiusPixels"))
                or not color(view["backgroundRgba"]) or not color(view["rootMarkerRgba"])
                or not isinstance(view["links"],list) or not view["links"]):
            fail()
        for link in view["links"]:
            budget.charge(work=48)
            if (not isinstance(link,dict) or set(link)!=link_keys
                    or any(not scalar(link[key]) or link[key]<=0 for key in ("lengthMetres","radiusPixels","markerRadiusPixels"))
                    or not scalar(link["restDirectionRadians"]) or not scalar(link["driverGain"])
                    or not color(link["rgba"]) or not color(link["markerRgba"])):
                fail()

def _native_motion_original_groups(row, budget):
    """Keep the original work roster used by the signed K06 source reader."""
    if "groups" not in row:
        # Preserve its existing provenance fallback. Never infer a work from
        # a filename, an asset ID, or the candidate's requested fit labels.
        return {}
    primary = row["groups"]
    provenance = row.get("provenance") or {}
    nested = provenance.get("groups")
    for roster in (primary,) if nested is None else (primary, nested):
        if not isinstance(roster, (tuple, list)):
            raise OwnedFault("invalid_evidence", "Original Motion work membership must be a typed roster")
        for work in roster:
            if not isinstance(work, str) or not work:
                raise OwnedFault("invalid_evidence", "Original Motion work identities must be actual nonempty labels")
            budget.charge(work=16+len(work))
    if nested is not None:
        from .conformance import reserved
        with reserved(budget, (len(primary)+len(nested))*96):
            if set(primary) != set(nested):
                raise OwnedFault("conflicting_evidence", "Original Motion work roster differs from its retained provenance")
    return {"groups":primary}


class NativeConstructionProvider:
    """Invoke the actual owned full-record compiler for one established profile."""
    def __init__(self, derivative, operation, evidence_resolver, candidate_root, *, maximum_chunk_bytes, authority,
                 acquired_assets=None, acquired_graphs=None, media_assets=None, source_records=None,
                 reconstruction_operation=None):
        from .closure_native import DERIVATIVES
        if derivative not in DERIVATIVES or not isinstance(operation, str) or not operation:
            raise OwnedFault("invalid_provider", "Portable provider needs its actual derivative/owned operation")
        self.derivative, self.operation = derivative, operation
        self.evidence_resolver = evidence_resolver
        self.candidate_root = Path(candidate_root).resolve()
        self.maximum_chunk_bytes = maximum_chunk_bytes
        self.acquired_assets = deepcopy({} if acquired_assets is None else acquired_assets)
        self.acquired_graphs = deepcopy({} if acquired_graphs is None else acquired_graphs)
        self.media_assets = deepcopy({} if media_assets is None else media_assets)
        self.source_records = source_records
        if reconstruction_operation is not None:
            reconstruction_prefix="reconstruct/native/"+derivative+"/"
            construction_prefix="construct/file/"+derivative+"/"
            label=operation.removeprefix(construction_prefix)
            if (not isinstance(reconstruction_operation,str) or derivative not in ("K01","K06")
                    or not operation.startswith(construction_prefix) or not label or "/" in label
                    or reconstruction_operation!=reconstruction_prefix+label):
                raise OwnedFault("incompatible_provider","Portable Character or Motion fit and compiler must share their actual same E09 derivative enrollment")
        self.reconstruction_operation=reconstruction_operation
        self.authority = dict(authority)
        if authority.get("executionAuthorized") is not True or authority.get("constructionGrant") is not True:
            raise OwnedFault("permission_denied", "Portable construction needs its actual host execution/construction grant")

    def construct(self, item, context, budget, *, withheld_evidence=()):
        from .native_backend import SessionBackend
        if item.derivative != self.derivative or not isinstance(context.backend, SessionBackend):
            raise OwnedFault("incompatible_provider", "Portable construction requires the exact native consumer session")
        objective = deepcopy(item.objective["portable_objective"])
        if objective["namespace"] != item.authority or objective["namespace"] != item.objective["namespace"]:
            raise OwnedFault("authority_mismatch", "Portable objective names a different independent target")
        fields = {"namespace", "identities", "profile_contract", "export_policy", "goals", "constraints", "nativeInputs", "existingFile", "immutableEvidence", "repair", "original", "collectionSource"}
        if self.derivative=="K01" and self.reconstruction_operation is not None:
            # The signed Character fitter resolves its enrolled target from
            # /objective/identity. It is distinct from the constructed local
            # object-ID map /objective/identities and the work item's ID.
            fields.add("identity")
            selected=objective.get("identity")
            if not isinstance(selected,str) or not selected or len(selected.encode("utf-8"))>4096:
                raise OwnedFault("invalid_provider","Native Character reconstruction requires its exact enrolled target identity")
        if self.derivative=="K06" and self.reconstruction_operation is not None:
            fields.add("nativeMotionDemonstrations")
            if "nativeMotionDemonstrations" in objective:
                _native_motion_studies(objective["nativeMotionDemonstrations"],budget)
        if set(objective) - fields:
            raise OwnedFault("permission_denied", "A file-owned constructor receives only its declared native objective, never host authority paths", fields=sorted(set(objective)-fields))
        retained=[handle for handle in context.handles if handle.role=="retained-knowledge"]
        if retained:
            if len(retained)!=1 or (retained[0].namespace,retained[0].revision)!=(item.authority,item.expected_revision) or not context.is_pinned(item.authority,item.expected_revision):
                raise OwnedFault("stale_receipt","Portable reconstruction has no exact independently retained parent Knowledge")
            handle=retained[0]
            objective["existingFile"]={"namespace":handle.namespace,"revision":handle.revision,"object":handle.object_id,
                "lease":handle.lease,"lease_epoch":handle.lease_epoch,"generation":handle.generation,"selector":handle.selector,
                "scope":"read-only-retained-knowledge","canonicalWrite":False}
        evidence = self.evidence_resolver(item.evidence_roots, item.grant, budget) if self.source_records is None else self.source_records
        withheld=frozenset(withheld_evidence)
        if withheld:
            evidence=tuple(evidence)
            for record in evidence:
                budget.charge(work=64)
                provenance=record.get("provenance") or {}
                if withheld.intersection([record.get("root"),record.get("sha256"),*provenance.get("sources",())]):
                    raise OwnedFault("evidence_leakage","Withheld original reconstruction evidence reached the source observation adapter")
        from .observations import observe_records
        evidence, media_assets = observe_records(item, context, evidence, budget, operations=self.authority.get("observationOperations"),
            execution_authorized=self.authority["executionAuthorized"])
        media_assets = {**self.media_assets, **media_assets}
        actual = []
        for row in evidence:
            if row["root"] not in item.evidence_roots or not row.get("native"):
                raise OwnedFault("unavailable_evidence", "Portable inference requires the actual authorized native source state")
            # Withheld independent originals must not re-enter through an
            # alternate evidence handle or typed provenance source root.
            provenance=row.get("provenance") or {}
            if withheld.intersection([row["root"],row["sha256"],*provenance.get("sources",())]):
                raise OwnedFault("evidence_leakage","Withheld original reconstruction evidence reached the E09 producer inputs")
            original_extent={}
            original_groups={}
            if self.derivative=="K06" and self.reconstruction_operation is not None:
                original_groups=_native_motion_original_groups(row,budget)
                original=row["native"].get("nativeResource") if isinstance(row["native"],dict) else None
                if original is not None:
                    descriptor=original.get("descriptor") if isinstance(original,dict) else None
                    extent=row.get("bytes")
                    if (not isinstance(descriptor,dict) or type(extent) is not int or extent<=0
                            or descriptor.get("size")!=extent or descriptor.get("sha256")!=row["sha256"]):
                        raise OwnedFault("stale_receipt","Ordinary Motion source must preserve its actual authorized original size and descriptor")
                    original_extent={"bytes":extent}
            actual.append({"root":row["root"], "sha256":row["sha256"], "native":row["native"], "provenance":row.get("provenance"), "uncertainty":row.get("uncertainty", []),
                           **original_extent,**original_groups})
        source_pin={"method":"nativeInvoke","namespace":context.backend.namespace,"revision":context.backend.revision}
        inputs={"evidence":actual,"objective":objective,"seed":item.seed,"revision":context.backend.revision}
        reconstruction=None
        if self.reconstruction_operation is not None:
            if item.mode!="reconstruction":
                raise OwnedFault("incompatible_provider","The actual E09 native reconstruction is not an original construction request")
            selected=context.backend._request({**source_pin,"operation":self.reconstruction_operation,"inputs":inputs},budget)
            reconstruction=selected.get("result")
            if (selected.get("namespace")!=context.backend.namespace or selected.get("revision")!=context.backend.revision
                    or not isinstance(selected.get("receipt"),dict) or not selected["receipt"]
                    or not isinstance(reconstruction,dict) or reconstruction.get("sourceRevision")!=context.backend.revision
                    or reconstruction.get("state")!="fitted-unaccepted-native-knowledge"
                    or reconstruction.get("canonicalWrite") is not False or reconstruction.get("derivative")!=self.derivative
                    or reconstruction.get("evidence")!=[row["root"] for row in actual]
                    or not isinstance(reconstruction.get("fittedKnowledge"),dict) or not reconstruction["fittedKnowledge"]):
                raise OwnedFault("unresolved_motion_acquisition" if self.derivative=="K06" else "unresolved_character_acquisition",
                                 "Pinned E09 did not return an actual unaccepted fit for the exact enrolled derivative")
            for fit in reconstruction["fittedKnowledge"].values():
                roots=fit.get("sourceScope",{}).get("sourceRoots") if isinstance(fit,dict) else None
                if not isinstance(roots,list) or not roots or withheld.intersection(roots):
                    raise OwnedFault("evidence_leakage","E09 actual native fit lacks separately scoped original inputs")
            inputs.update(fittedKnowledge=reconstruction["fittedKnowledge"],reconstruction=reconstruction)
        response = context.backend._request({**source_pin,"operation":self.operation,"inputs":{
                **inputs,"deterministic":item.objective.get("deterministic", True),
                "acquiredAssets":self.acquired_assets,"acquiredGraphs":self.acquired_graphs,"mediaAssets":media_assets}},budget)
        result = response["result"]
        if result.get("sourceRevision") != context.backend.revision or result.get("derivative") != self.derivative or result.get("state") != "unaccepted-native-closure" or result.get("canonicalWrite") is not False:
            raise OwnedFault("invalid_candidate", "Owned provider did not return its actual pinned unpublished closure")
        native = result["nativeCandidate"]
        if native.get("namespace") != item.authority or native.get("portableClosure") is not True:
            raise OwnedFault("invalid_candidate", "Owned compiler omitted its real independent neutral file construction")
        if reconstruction is not None:
            carried=native.get("construction",{}).get("reconstruction",{})
            if (carried.get("fittedKnowledge")!=reconstruction["fittedKnowledge"]
                    or carried.get("sourceRevision")!=context.backend.revision
                    or carried.get("independentlyAccepted") is not False):
                raise OwnedFault("invalid_candidate","Portable compiler lost the exact actual E09 native fit")
        if item.objective.get("collectionSource") is not None and native.get("data",{}).get("collectionSource")!=item.objective["collectionSource"]:
            raise OwnedFault("invalid_candidate", "Owned constructor lost the actual canonical collection source pin")
        directory = self.candidate_root / digest({"work":item.identity, "derivative":item.derivative, "objective":objective,
                                                  "evidence":list(item.evidence_roots), "seed":item.seed, "provider":context.backend.revision})
        native = copy_owned_assets(native, context.backend, budget, directory, maximum_chunk_bytes=self.maximum_chunk_bytes, admitted_assets={**self.acquired_assets,**media_assets})
        return {"derivative":self.derivative, "native":native, "evidence":list(item.evidence_roots),
                "uncertainty":native["uncertainty"], "status":"native_unaccepted_candidate", "providerRevision":context.backend.revision,
                **({"fitOperation":self.reconstruction_operation,"fitMechanism":selected.get("mechanism")} if reconstruction is not None else {})}

    def repair(self, candidate, counterexamples, item, context, budget):
        from dataclasses import replace
        if not counterexamples or any(row.get("independently_reproduced") is not True or not row.get("source_hash") for row in counterexamples):
            raise OwnedFault("unavailable_evidence", "Portable construction repair requires actual independently reproduced counterexamples")
        objective = deepcopy(item.objective)
        objective["portable_objective"]["repair"] = {"previous":candidate["native"]["construction"], "counterexamples":counterexamples}
        revised = replace(item, objective=objective, evidence_roots=tuple(sorted(set(item.evidence_roots) | {row["source_hash"] for row in counterexamples})))
        return self.construct(revised, context, budget)
