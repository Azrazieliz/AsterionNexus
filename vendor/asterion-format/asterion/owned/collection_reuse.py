"""Selective collection maintenance by fresh independent retained-file admission.

No work occurs on import. An existing Character is never considered current
because a queue row says complete. This path reads its actual signed native
state, authenticates the old owner checkpoint and original taxonomy entry,
checks unchanged authorized evidence, and runs the current independent frozen
verification plan before retaining the same target revision. Changed evidence
or canonical facts return to ordinary construction. The old file's historical
construction provenance remains unchanged.
"""
from __future__ import annotations

from copy import deepcopy
from dataclasses import asdict
from hashlib import sha256
import json
import os
import uuid

from .contracts import OwnedFault, canonical, digest
from .creator import WorkItem,construction_status


TARGET_FIELDS=("namespace","revision","object","manifestChunk")


def admitted(witness,obligations):
    if not isinstance(witness,dict) or not isinstance(witness.get("witnesses"),dict):return False
    values=witness["witnesses"]
    return witness.get("independent") is True and not set(obligations)-values.keys() and all(
        isinstance(value,dict) and value.get("verdict")=="true" for value in values.values())


def association_transition(before,after,prepared):
    """Only the exact previously admitted association patch is bookkeeping.

    In particular, owner uncertainty, approval, relationships, attributes and
    corrections are not removed from a fingerprint. A changed field must equal
    the actual earlier association output or this comparison refuses reuse.
    """
    item=prepared["work_item"]
    verification=prepared["independent_witnesses"]
    metadata=prepared["candidateMetadata"]
    uncertainty=metadata.get("uncertainty",[])
    status=metadata.get("publicationStatus",construction_status(uncertainty))
    target={key:prepared["candidate"][key] for key in TARGET_FIELDS}
    maintenance={"source":item["objective"]["collectionSource"],"workDigest":digest(item),
        "candidateSha256":verification["candidateSha256"],"verifier":verification["verifier"],
        "verificationDigest":digest(verification),"constructionStatus":status,
        "sourceEvidence":metadata.get("evidence",item["evidence_roots"]),"empiricalReleaseVerified":False}
    expected={**before,"character":target,"associationStatus":"associated","uncertainty":uncertainty,
        "status":status,"maintenance":maintenance,"revision":after.get("revision")}
    return expected==after


class RetainedCharacterAdmission:
    def __init__(self,collection):
        self.collection=collection

    def _bytes(self,target,expected,budget):
        from .collection import _regular
        budget.charge(reserve=131072)
        try:
            state=sha256();size=0
            with _regular(target["path"]).open("rb") as stream:
                before=os.fstat(stream.fileno())
                while True:
                    budget.charge(work=1)
                    block=stream.read(65536)
                    if not block:break
                    size+=len(block)
                    if size>self.collection.authority["maximumCandidateBytes"]:
                        raise OwnedFault("resource_exhausted","Retained Character exceeds its actual inspection byte grant")
                    budget.charge(work=len(block));state.update(block)
                after=os.fstat(stream.fileno())
                fields=lambda value:(value.st_dev,value.st_ino,value.st_size,value.st_mtime_ns,value.st_ctime_ns)
                if fields(before)!=fields(after):
                    raise OwnedFault("changed_source","Retained Character changed while its independently admitted bytes were inspected")
            if state.hexdigest()!=expected:
                raise OwnedFault("corrupt_publication","Retained Character bytes differ from the actual owner-signed admission")
            return {"sha256":state.hexdigest(),"bytes":size,"observation":"actual-original-file-bytes"}
        finally:
            budget.release(131072)

    def _canonical(self,source,budget,allocation,*,profile=False):
        from .collection import _node_field,_node_text,_project
        c=self.collection
        with c._reader(c.taxonomy_file,revision=source["revision"],trust=c.authority["taxonomyOptions"]["trustedKeys"],budget=budget) as reader:
            info=reader.selected.info
            if str(uuid.UUID(bytes=info["namespace"]))!=source["namespace"] or info["profile"]!="K07" or info["authorized"] is not True:
                raise OwnedFault("authority_mismatch","Retained construction source is not the actual trusted canonical taxonomy")
            with reader.semantic_record("objects",source["entryObject"]) as record:
                if record is None or _node_text(_node_field(record,"type"))!="taxonomy:candidate":
                    raise OwnedFault("unavailable_source","Historical canonical construction entry is unavailable")
                entry={**_project(_node_field(record,"payload"),budget,allocation),"object":source["entryObject"]}
            if entry.get("identity")!=source["identity"] or entry.get("revision")!=source["entryRevision"] or digest(entry)!=source["entryDigest"]:
                raise OwnedFault("stale_receipt","Actual canonical entry differs from its captured construction input")
            meaning=None
            if profile:
                with reader.semantic_record("objects",source["object"]) as record:
                    if record is None or _node_text(_node_field(record,"type"))!="asterion:profile":
                        raise OwnedFault("unavailable_source","Current canonical taxonomy profile is unavailable")
                    meaning=_project(_node_field(record,"payload","data","taxonomy"),budget,allocation)
            reader.unchanged_source()
            return {"entry":entry,"taxonomy":{key:source[key] for key in ("namespace","revision","object")},
                "manifestChunk":reader.selected.commit.manifest_digest.hex(),"taxonomyMeaning":meaning,
                "observation":"independent-signed-native-records","sourceSignatureVerified":True}

    def attempt(self,item,context,checkpoint):
        from .independent_package import Allocation
        c=self.collection
        existing=item.objective.get("retainedCharacter")
        current_source=item.objective["collectionSource"]
        previous_source=None if existing is None else existing.get("collectionSource")
        entry=item.objective["canonicalEntry"]
        work_digest=entry.get("maintenance",{}).get("workDigest")
        if not existing or not isinstance(previous_source,dict) or not work_digest or not current_source.get("evidencePins") or \
                previous_source.get("evidencePins")!=current_source["evidencePins"]:
            return None
        target=c.store.by_namespace(item.authority)
        verifier=c.runtime.verifier_factory(item,context)
        if not callable(getattr(verifier,"verify_existing",None)):
            return None
        with c.store.historical_admission(work_digest,target,context.budget) as previous,Allocation(context.budget) as allocation:
            if previous is None or previous["phase"] not in ("admitted","published"):
                return None
            prepared=previous["prepared"]
            old=prepared["work_item"]
            if old["identity"]!=item.identity or old["objective"]["collectionSource"]!=previous_source or \
                    not admitted(prepared["independent_witnesses"],old["obligations"]):
                raise OwnedFault("invalid_checkpoint","Retained Character has no matching independently admitted historical construction")
            if any(existing[key]!=prepared["candidate"][key] for key in TARGET_FIELDS):
                raise OwnedFault("stale_receipt","Retained Character revision differs from its actual prior admission")
            try:
                original=self._canonical(previous_source,context.budget,allocation)
            except OwnedFault as failure:
                if failure.code in ("unavailable_source","unavailable_revision"):
                    return None
                raise
            if original["entry"]!=old["objective"]["canonicalEntry"] or not association_transition(original["entry"],entry,prepared):
                return None
            current=self._canonical(current_source,context.budget,allocation,profile=True)
            if current["entry"]!=entry:
                raise OwnedFault("stale_receipt","Current canonical source changed during retained-candidate preparation")
            # Descriptors are not observations. Recheck actual authorized
            # original bytes before the independent current-evidence verdict.
            sources=c.runtime.evidence_resolver(item.evidence_roots,item.grant,context.budget)
            described=c.runtime.evidence_resolver.describe(item.evidence_roots,item.grant,context.budget)
            if described!=current_source["evidencePins"] or {record["root"] for record in sources}!=set(item.evidence_roots):
                raise OwnedFault("stale_receipt","Actual authorized evidence no longer matches the collection input")
            evidence=[]
            for record in sources:
                pin=next((row for row in described if row["root"]==record["root"]),None)
                if pin is None or any(record.get(key)!=pin["manifest"].get(key) for key in ("sha256","bytes","mime","source","revision","rights")):
                    raise OwnedFault("stale_receipt","Evidence reader returned a different actual source than its authorized descriptor")
                evidence.append({"root":record["root"],"sha256":record["sha256"],"bytes":record["bytes"],
                    "source":record["source"],"revision":record["revision"],"rights":record["rights"],"actualBytesVerified":True})
            del sources
            observed=c.observe_character(target,complete_closure=True)
            if any(observed[key]!=existing[key] for key in TARGET_FIELDS) or observed["canonicalIdentity"]!=item.identity or observed["collectionSource"]!=previous_source:
                raise OwnedFault("stale_receipt","Actual Character changed before fresh independent retained admission")
            actual={**prepared["candidate"],"candidateFile":target["path"]}
            byte_observation=self._bytes(target,actual["candidateSha256"],context.budget)
            observation={"schema":"asterion.collection-retained-observation/1","currentCanonical":current,
                "historicalCanonical":original,"retainedCharacter":observed,"evidence":evidence,
                "evidencePins":described,"byteObservation":byte_observation,
                "entryTransition":"exact-prior-association-output","currentTaxonomyMeaningRequiresIndependentAdmission":True}
            try:
                verification=verifier.verify_existing(item,actual,observation,context.budget)
            except OwnedFault as failure:
                if failure.code=="unavailable_retained_verifier":return None
                raise
            if not admitted(verification,item.obligations):return None
            # The actual independent execution cannot turn a changed file into
            # the previously reviewed one by returning its old hash as text.
            self._bytes(target,actual["candidateSha256"],context.budget)
            final=c.observe_character(target)
            if any(final[key]!=existing[key] for key in TARGET_FIELDS):
                raise OwnedFault("stale_receipt","Retained target changed during independent current admission")
            result={"status":"up_to_date","targetFile":{key:actual[key] for key in TARGET_FIELDS},
                "work_item":asdict(item),"verification":verification,"uncertainty":deepcopy(prepared["candidateMetadata"].get("uncertainty",[])),
                "admittedObligations":list(item.obligations),"knowledgeStatus":construction_status(prepared["candidateMetadata"].get("uncertainty",[])),
                "evidence":list(item.evidence_roots),"identities":deepcopy(final["identities"]),
                "reuse":{"schema":"asterion.collection-retained-admission/1","source":current_source,"retainedSource":previous_source,
                    "entryDigest":digest(entry),"candidateSha256":actual["candidateSha256"],"observationDigest":digest(observation),
                    "currentWorkDigest":digest(asdict(item)),"targetUnchanged":True,"freshIndependentAdmission":True},
                "empiricalProductAcceptance":False}
            context.budget.charge(work=len(canonical(result)),reserve=len(canonical(result))*80+65536)
            result=deepcopy(result)
            checkpoint("reused",{"work_item":asdict(item),"candidate":actual,"independent_witnesses":verification,
                "candidateDigest":verification["candidateDigest"],"reuseResult":result})
            return result

    def restore(self,item,record,budget):
        c=self.collection
        if record["phase"]!="reused" or record["prepared"]["work_item"]!=asdict(item):
            raise OwnedFault("invalid_checkpoint","Retained admission belongs to another actual collection task")
        result=record["prepared"]["reuseResult"]
        if result.get("status")!="up_to_date" or result.get("work_item")!=asdict(item) or \
                result["reuse"]["source"]!=item.objective["collectionSource"] or \
                result["verification"]!=record["prepared"]["independent_witnesses"] or \
                result["verification"].get("currentWorkDigest")!=digest(asdict(item)) or not admitted(result["verification"],item.obligations):
            raise OwnedFault("invalid_checkpoint","Retained admission does not cover the current frozen input and obligations")
        target=c.store.by_namespace(item.authority)
        observed=c.observe_character(target,complete_closure=True)
        if any(observed[key]!=result["targetFile"][key] for key in TARGET_FIELDS) or observed["canonicalIdentity"]!=item.identity or \
                observed["collectionSource"]!=result["reuse"]["retainedSource"]:
            raise OwnedFault("stale_receipt","Actual unchanged target no longer matches its signed retained admission")
        self._bytes(target,result["reuse"]["candidateSha256"],budget)
        budget.charge(reserve=len(canonical(result))*80+65536)
        return deepcopy(result)

    def confirm(self,job,result):
        c=self.collection
        item=WorkItem(**json.loads(job["work"]))
        source=json.loads(job["source"])
        with c._inspection_budget() as budget,c.store.recovery(item,budget) as record:
            if record is None or record["phase"]!="reused" or record["prepared"]["reuseResult"]!=result:
                raise OwnedFault("invalid_association","Unchanged-target result lacks its exact owner-signed current admission")
            self.restore(item,record,budget)
        with c.association_lock:
            options={**c.authority["taxonomyOptions"],"budget":c.native_limits,"observedTime":c.now()}
            options.pop("revision",None)
            with c._session(c.taxonomy_file,options) as session:
                info=session.request({"method":"capabilities"})
                if info.get("namespace")!=c.taxonomy["namespace"] or info.get("profile")!="K07":
                    raise OwnedFault("authority_mismatch","Unchanged-target association opened another canonical authority")
                row=c._object(session,info["namespace"],info["revision"],source["object"])
                if {**row["payload"],"object":source["object"]}!=source or source.get("character")!=result["targetFile"]:
                    raise OwnedFault("conflicting_association","Canonical facts changed after the fresh unchanged-target admission")
                actual=c._register(session,item,result,info["revision"])
                return {"state":"unchanged-associated","namespace":info["namespace"],"revision":info["revision"],
                    "entry":source["object"],"entryRevision":source["revision"],"character":result["targetFile"],
                    "source":item.objective["collectionSource"],"historicalCollectionSource":actual["collectionSource"],
                    "currentWorkDigest":digest(asdict(item)),"canonicalMutation":False}

    def sweep(self,item,result,current,actual,budget):
        if current!=item.objective["canonicalEntry"] or result["reuse"]["entryDigest"]!=digest(current) or \
                actual["collectionSource"]!=result["reuse"]["retainedSource"] or \
                result["reuse"]["source"]!=item.objective["collectionSource"]:
            return False
        with self.collection.store.recovery(item,budget) as record:
            return record is not None and record["phase"]=="reused" and record["prepared"]["reuseResult"]==result and \
                result["verification"].get("currentWorkDigest")==digest(asdict(item)) and admitted(result["verification"],item.obligations)
