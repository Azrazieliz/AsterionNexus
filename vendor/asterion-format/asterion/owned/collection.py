"""Ordinary E09 collection maintenance through actual native authorities.

This module is called only by an explicitly authorized existing host. A pinned
K07 page supplies identities/evidence, never paths, keys or permission. Each
target keeps its own UUIDv4 authority. Construction, independent candidate
admission, byte-identical publication and canonical association are separate
durable states. No service, alternate library or corpus-specific model exists
here, and importing this module starts no work.

The host authority contains taxonomyFile/taxonomyOptions, targetRoot,
stagingRoot/keyRoot, optional existing targets, nativeBudget/workerBudget,
inspectionBudget/independentLimits, maximumEntries/maximumCandidateBytes,
maximumJournalBytes/maximumJournalRecordBytes, registrationExpires/Cost and
the explicit execution/construction/publication/association grants. New owner
allocation additionally requires allocateNamespaces/createSigningKeys.
"""
from __future__ import annotations

from contextlib import ExitStack,contextmanager
from copy import deepcopy
from dataclasses import asdict, replace
from hashlib import sha256
from pathlib import Path
import json
import os
import sqlite3
import stat
import threading
import uuid

from .contracts import Budget, NativeContext, NativeHandle, OwnedFault, canonical, digest
from .creator import CollectionJobs, WorkItem, construction_status, published_status
from .collection_resources import CollectionPage,CollectionResources


def _namespace(value):
    try:
        parsed=uuid.UUID(value)
    except (ValueError,TypeError,AttributeError) as error:
        raise OwnedFault("invalid_namespace","Collection target has no actual UUIDv4 authority") from error
    if parsed.version!=4 or str(parsed)!=value:
        raise OwnedFault("invalid_namespace","Collection authority must use its exact canonical UUIDv4 namespace")
    return value


def _semantic(value, namespace=None):
    if not isinstance(value,str) or len(value.split(":"))!=2:
        raise OwnedFault("invalid_identity","Collection reference has no actual semantic identity")
    owner,local=value.split(":")
    _namespace(owner);_namespace(local)
    if namespace is not None and owner!=namespace:
        raise OwnedFault("authority_mismatch","Collection semantic identity crosses independent target authority")
    return value


def _revision(value):
    if not isinstance(value,str) or len(value)!=64 or any(c not in "0123456789abcdef" for c in value):
        raise OwnedFault("invalid_revision","Collection reference has no exact native revision")
    return value


def _positive(value,name):
    if type(value) is not int or value<=0:
        raise OwnedFault("invalid_budget","Collection host limit must be a positive integer",field=name)
    return value


def _limits(value):
    names={"work","read_bytes","output_bytes","memory_bytes","depth","branches"}
    if not isinstance(value,dict) or set(value)!=names:
        raise OwnedFault("invalid_budget","Collection needs the complete actual native Limits contract")
    return {key:_positive(value[key],key) for key in names}


def _directory(value):
    result=Path(value).resolve(strict=True)
    if not result.is_dir():
        raise OwnedFault("unavailable_authority","Collection destination grant is not an existing directory")
    return result


def _regular(value,*,missing=False):
    path=Path(value).absolute()
    try:
        status=path.lstat()
    except FileNotFoundError:
        if missing:
            path.parent.resolve(strict=True)
            return path
        raise OwnedFault("unavailable_source","An explicitly authorized ordinary file is unavailable")
    if not stat.S_ISREG(status.st_mode) or path.resolve(strict=True)!=path:
        raise OwnedFault("invalid_source","Collection file grant must identify an ordinary non-symlink file")
    return path


def _key(path,*,create=False):
    """Use a host-granted raw owner key; never put key bytes in a record."""
    try:
        from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
        from cryptography.hazmat.primitives.serialization import Encoding,PublicFormat
    except ImportError as error:
        raise OwnedFault("unavailable_dependency","Generic Ed25519 support is required for the authorized owner key") from error
    flags=getattr(os,"O_NOFOLLOW",0)
    if create:
        try:
            descriptor=os.open(path,os.O_WRONLY|os.O_CREAT|os.O_EXCL|flags,0o600)
        except FileExistsError:
            descriptor=None
        if descriptor is not None:
            secret=bytearray(os.urandom(32))
            try:
                with os.fdopen(descriptor,"wb") as stream:
                    stream.write(secret);stream.flush();os.fsync(stream.fileno())
                directory=os.open(Path(path).parent,os.O_RDONLY)
                try:os.fsync(directory)
                finally:os.close(directory)
            finally:
                secret[:]=b"\0"*len(secret)
    descriptor=os.open(path,os.O_RDONLY|flags)
    try:
        status=os.fstat(descriptor)
        if not stat.S_ISREG(status.st_mode) or status.st_size!=32:
            raise OwnedFault("unavailable_authority","Owner signing key has a different actual extent/type")
        secret=bytearray(os.read(descriptor,33))
    finally:
        os.close(descriptor)
    try:
        if len(secret)!=32:
            raise OwnedFault("unavailable_authority","Owner signing key changed while reading")
        key=Ed25519PrivateKey.from_private_bytes(bytes(secret))
        public=key.public_key().public_bytes(Encoding.Raw,PublicFormat.Raw).hex()
        return key,public
    finally:
        secret[:]=b"\0"*len(secret)


def _node_field(node,*path,optional=False):
    for key in path:
        if node is None or node.kind!="map":
            if optional:return None
            raise OwnedFault("invalid_native_record","Independent collection observation expected an actual native record")
        values=[value for name,value in node.value if name.kind=="text" and name.value==key]
        if len(values)!=1:
            if optional and not values:return None
            raise OwnedFault("invalid_native_record","Independent collection field is missing or repeated",field=key)
        node=values[0]
    return node


def _node_text(node):
    if node is None or node.kind!="text":
        raise OwnedFault("invalid_native_record","Independent collection identity field is not actual native text")
    return node.value


def _project(node,budget,allocation):
    """Lossless typed projection for bounded provenance/identity fields only."""
    budget.charge(work=1)
    allocation.reserve(192)
    if node.kind in ("text","uint","bool","null","float"):
        if node.kind=="text":allocation.reserve(len(node.value)*4+128)
        return node.value
    if node.kind=="negative":return -1-node.value
    if node.kind=="bytes":
        allocation.reserve(len(node.value)*40+128)
        return {"nativeBytes":list(node.value)}
    if node.kind=="array":
        allocation.reserve(len(node.value)*16)
        return [_project(child,budget,allocation) for child in node.value]
    if node.kind=="map":
        if any(key.kind!="text" for key,_ in node.value):
            # Retain exact non-text map keys rather than silently stringify.
            return {"nativeMap":[[_project(key,budget,allocation),_project(value,budget,allocation)] for key,value in node.value]}
        allocation.reserve(len(node.value)*128)
        return {key.value:_project(value,budget,allocation) for key,value in node.value}
    if node.kind=="tag":
        tag,value=node.value
        return {"nativeTag":tag,"value":_project(value,budget,allocation)}
    raise OwnedFault("invalid_native_record","Unknown actual CBOR kind in collection provenance")


class CollectionTargetStore:
    """Bounded host journal and actual independent file owner allocations."""
    def __init__(self,jobs,taxonomy,authority,policy):
        self.jobs,self.taxonomy,self.authority,self.policy=jobs,dict(taxonomy),dict(authority),deepcopy(policy)
        self.scope=jobs.scope(taxonomy["namespace"],taxonomy["revision"])
        self.policy_digest=digest(policy)
        self.roots={name:_directory(authority[name]) for name in ("targetRoot","stagingRoot","keyRoot")}
        self.maximum_record=_positive(authority["maximumJournalRecordBytes"],"maximumJournalRecordBytes")
        self.maximum_journal=_positive(authority["maximumJournalBytes"],"maximumJournalBytes")
        with jobs._connect() as db:
            db.execute("CREATE TABLE IF NOT EXISTS collection_targets (taxonomy TEXT NOT NULL,identity TEXT NOT NULL,namespace TEXT NOT NULL,path TEXT NOT NULL,key_path TEXT NOT NULL,public_key TEXT,origin TEXT NOT NULL,PRIMARY KEY(taxonomy,identity),UNIQUE(namespace),UNIQUE(path),UNIQUE(key_path))")
            db.execute("CREATE TABLE IF NOT EXISTS collection_objectives (scope TEXT NOT NULL,identity TEXT NOT NULL,entry_digest TEXT NOT NULL,policy_digest TEXT NOT NULL,work TEXT NOT NULL,PRIMARY KEY(scope,identity))")
            db.execute("CREATE TABLE IF NOT EXISTS collection_publications (work_digest TEXT PRIMARY KEY,namespace TEXT NOT NULL,phase TEXT NOT NULL,record BLOB NOT NULL,public_key TEXT NOT NULL,signature TEXT NOT NULL)")
            db.execute("CREATE TABLE IF NOT EXISTS collection_observations (scope TEXT NOT NULL,identity TEXT NOT NULL,revision TEXT NOT NULL,result TEXT NOT NULL,PRIMARY KEY(scope,identity,revision))")
            db.execute("CREATE TABLE IF NOT EXISTS collection_plans (scope TEXT PRIMARY KEY,policy_digest TEXT NOT NULL,policy TEXT NOT NULL)")
            previous=db.execute("SELECT policy_digest FROM collection_plans WHERE scope=?",(self.scope,)).fetchone()
            if previous and previous[0]!=self.policy_digest:
                raise OwnedFault("conflicting_work","Resumed collection changes its frozen construction/verification policy")
            db.execute("INSERT OR IGNORE INTO collection_plans(scope,policy_digest,policy) VALUES(?,?,?)",(self.scope,self.policy_digest,canonical(policy).decode()))

    def capacity(self,additional=0):
        if self.jobs.resources is not None:
            self.jobs.resources.capacity(additional)
            return
        actual=sum(path.stat().st_size for path in (self.jobs.journal,Path(str(self.jobs.journal)+"-wal"),Path(str(self.jobs.journal)+"-shm")) if path.exists())
        if additional<0 or actual+additional>self.maximum_journal:
            raise OwnedFault("resource_exhausted","Durable collection journal reached its explicit storage grant",bytes=actual,additional=additional)

    def target(self,entry):
        identity=entry["identity"]
        configured=self.authority.get("targets",{}).get(identity)
        with self.jobs._connect() as db:
            row=db.execute("SELECT * FROM collection_targets WHERE taxonomy=? AND identity=?",(self.taxonomy["namespace"],identity)).fetchone()
            if row is None:
                if configured is not None:
                    namespace=_namespace(configured["namespace"])
                    path=_regular(configured["path"],missing=True)
                    key_path=_regular(configured["signingKeyFile"])
                    origin="explicit-existing-owner-grant"
                else:
                    if entry.get("character") is not None:
                        raise OwnedFault("unavailable_authority","Canonical entry already names an independent Character without a granted target owner",identity=identity,character=entry["character"])
                    if self.authority.get("allocateNamespaces") is not True or self.authority.get("createSigningKeys") is not True:
                        raise OwnedFault("unavailable_authority","Collection lacks its explicit new-file owner allocation capability",identity=identity)
                    namespace=str(uuid.uuid4())
                    path=self.roots["targetRoot"]/(namespace+".asterion")
                    key_path=self.roots["keyRoot"]/(namespace+".ed25519")
                    origin="explicit-new-owner-allocation"
                self.capacity(8192+len(identity)*8)
                db.execute("INSERT INTO collection_targets(taxonomy,identity,namespace,path,key_path,origin) VALUES(?,?,?,?,?,?)",
                    (self.taxonomy["namespace"],identity,namespace,str(path),str(key_path),origin))
                row=db.execute("SELECT * FROM collection_targets WHERE taxonomy=? AND identity=?",(self.taxonomy["namespace"],identity)).fetchone()
        target=dict(row)
        if configured is not None and (target["namespace"]!=configured["namespace"] or target["path"]!=str(_regular(configured["path"],missing=True)) or target["key_path"]!=str(_regular(configured["signingKeyFile"]))):
            raise OwnedFault("authority_mismatch","Resumed collection target differs from the original actual owner grant",identity=identity)
        association=entry.get("character")
        if association is not None and association.get("namespace")!=target["namespace"]:
            raise OwnedFault("authority_mismatch","Collection will not replace an independent Character association with another namespace",identity=identity)
        _,public=_key(target["key_path"],create=target["origin"]=="explicit-new-owner-allocation" and self.authority.get("createSigningKeys") is True)
        if target["public_key"] is not None and target["public_key"]!=public:
            raise OwnedFault("authority_mismatch","Target owner signing identity changed after durable allocation")
        supplied=self.authority.get("trustedKeys",{}).get(target["namespace"],())
        if target["origin"]=="explicit-existing-owner-grant" and public not in supplied:
            raise OwnedFault("unavailable_authority","Existing target signing key has no actual host trust grant")
        with self.jobs._connect() as db:
            db.execute("UPDATE collection_targets SET public_key=? WHERE namespace=? AND (public_key IS NULL OR public_key=?)",(public,target["namespace"],public))
        return {**target,"public_key":public}

    def by_namespace(self,namespace):
        with self.jobs._connect() as db:
            row=db.execute("SELECT * FROM collection_targets WHERE taxonomy=? AND namespace=?",(self.taxonomy["namespace"],namespace)).fetchone()
        if row is None:
            raise OwnedFault("unavailable_authority","Independent target is outside the actual collection owner registry")
        target=dict(row)
        _,public=_key(target["key_path"])
        if public!=target["public_key"]:
            raise OwnedFault("authority_mismatch","Independent target key no longer matches its frozen allocation")
        return target

    def trust(self,target):
        trust={owner:list(keys) for owner,keys in self.authority.get("trustedKeys",{}).items()}
        trust[target["namespace"]]=sorted(set(trust.get(target["namespace"],()))|{target["public_key"]})
        return trust

    def cached_work(self,entry):
        with self.jobs._connect() as db:
            row=db.execute("SELECT entry_digest,policy_digest,length(CAST(work AS BLOB)) AS bytes FROM collection_objectives WHERE scope=? AND identity=?",
                (self.scope,entry["identity"])).fetchone()
            if row is None:return None
            if row["entry_digest"]!=digest(entry) or row["policy_digest"]!=self.policy_digest:
                raise OwnedFault("conflicting_work","Resumed entry differs from its actual frozen source or construction policy")
            if row["bytes"]>self.maximum_record:
                raise OwnedFault("resource_exhausted","Retained construction objective exceeds its bounded journal extent")
            with self.jobs.resources.retained(row["bytes"]*80+65536) as retain:
                encoded=db.execute("SELECT work FROM collection_objectives WHERE scope=? AND identity=?",(self.scope,entry["identity"])).fetchone()[0]
                return retain(WorkItem(**json.loads(encoded)))

    def retain_work(self,entry,item):
        with self.jobs._record(asdict(item),output=True) as encoded:
            with self.jobs._connect(additional=len(encoded)*8+8192) as db:
                # Compare within SQL so an old large objective is not fetched
                # into a second unadmitted Python string.
                old=db.execute("SELECT work=? AS same FROM collection_objectives WHERE scope=? AND identity=?",
                    (encoded,self.scope,entry["identity"])).fetchone()
                if old and not old[0]:
                    raise OwnedFault("conflicting_work","Concurrent collection preparation produced different actual work")
                db.execute("INSERT OR IGNORE INTO collection_objectives(scope,identity,entry_digest,policy_digest,work) VALUES(?,?,?,?,?)",
                    (self.scope,entry["identity"],digest(entry),self.policy_digest,encoded))
        return item

    def publication(self,item):
        target=self.by_namespace(item.authority)
        work=digest(asdict(item))
        directory=self.roots["stagingRoot"]/item.authority
        directory.mkdir(mode=0o700,parents=False,exist_ok=True)
        if directory.resolve()!=directory:
            raise OwnedFault("invalid_source","Candidate staging directory changed to an unrelated host path")
        return {"construction":{"path":target["path"],"stagingPath":str(directory/(work+".asterion")),
            "namespace":item.authority,"profile":"K01","signingKeyFile":target["key_path"],"trustedKeys":self.trust(target),
            "construct":True,"edit":True,"publicationGrant":True,"expectedRevision":item.expected_revision,
            "maximumCandidateBytes":self.authority["maximumCandidateBytes"],"budget":_limits(self.authority["nativeBudget"]),
            **{name:self.authority[name] for name in ("revokedKeys","minimumEpochs") if name in self.authority}}}

    def checkpoint(self,item,phase,prepared,budget):
        if phase not in ("prepared","admitted","published","reused") or prepared.get("work_item")!=asdict(item):
            raise OwnedFault("invalid_checkpoint","Collection publication checkpoint differs from its exact WorkItem")
        target=self.by_namespace(item.authority)
        # Reserve the bounded serialization and SQLite binding copies before
        # writing a real candidate descriptor, never a fake completion marker.
        budget.charge(reserve=self.maximum_record*8)
        try:
            if phase in ("admitted","published","reused"):
                # The actual private candidate now owns the full compiled
                # closure. Keep its exact reviewed byte identity and witness;
                # avoid retaining another full model/media copy per entry.
                prepared={key:value for key,value in prepared.items() if key!="request"}
                prepared["request"]={"path":target["path"]}
            record={"schema":"asterion.collection-publication/1","scope":self.scope,"policyDigest":self.policy_digest,
                "workDigest":digest(asdict(item)),"phase":phase,"prepared":prepared}
            raw=canonical(record)
            if len(raw)>self.maximum_record:
                raise OwnedFault("resource_exhausted","Actual private candidate checkpoint exceeds its explicit journal extent")
            key,public=_key(target["key_path"])
            message=b"ASTERION/collection-host-checkpoint/v1\0"+raw
            signature=key.sign(message).hex()
            budget.charge(work=len(message)+100000)
            with self.jobs._connect(additional=len(raw)*8+8192) as db:
                db.execute("INSERT INTO collection_publications(work_digest,namespace,phase,record,public_key,signature) VALUES(?,?,?,?,?,?) ON CONFLICT(work_digest) DO UPDATE SET phase=excluded.phase,record=excluded.record,public_key=excluded.public_key,signature=excluded.signature",
                    (record["workDigest"],item.authority,phase,raw,public,signature))
        finally:
            budget.release(self.maximum_record*8)

    @contextmanager
    def historical_admission(self,work_digest,target,budget):
        """Authenticate a retained owner checkpoint without changing its scope."""
        from .independent_package import Allocation,verify_signature
        _revision(work_digest)
        with Allocation(budget) as allocation:
            with self.jobs._connect() as db:
                size=db.execute("SELECT length(record) FROM collection_publications WHERE work_digest=?",(work_digest,)).fetchone()
                if size is not None:
                    if size[0]>self.maximum_record:
                        raise OwnedFault("resource_exhausted","Resumed collection checkpoint exceeds its admitted extent")
                    allocation.reserve(size[0]*80+65536)
                    row=db.execute("SELECT * FROM collection_publications WHERE work_digest=?",(work_digest,)).fetchone()
            if size is None:
                yield None
                return
            if row["namespace"]!=target["namespace"] or row["public_key"]!=target["public_key"]:
                raise OwnedFault("invalid_checkpoint","Collection checkpoint has no actual frozen target owner")
            verify_signature(bytes.fromhex(row["public_key"]),bytes.fromhex(row["signature"]),
                b"ASTERION/collection-host-checkpoint/v1\0"+row["record"],budget)
            record=json.loads(row["record"])
            work=record["prepared"]["work_item"]
            source=work["objective"]["collectionSource"]
            if record["schema"]!="asterion.collection-publication/1" or record["workDigest"]!=work_digest or digest(work)!=work_digest or \
                    work["authority"]!=target["namespace"] or work["derivative"]!="K01" or record["phase"]!=row["phase"] or \
                    record["scope"]!=self.jobs.scope(source["namespace"],source["revision"]) or record["policyDigest"]!=source["policyDigest"]:
                raise OwnedFault("invalid_checkpoint","Retained owner signature does not bind its actual historical collection input")
            yield record

    @contextmanager
    def recovery(self,item,budget):
        target=self.by_namespace(item.authority)
        with self.historical_admission(digest(asdict(item)),target,budget) as record:
            if record is None:
                yield None
                return
            if record["scope"]!=self.scope or record["policyDigest"]!=self.policy_digest:
                raise OwnedFault("invalid_checkpoint","Signed collection checkpoint belongs to a different actual task")
            if record["prepared"]["work_item"]!=asdict(item):
                raise OwnedFault("invalid_checkpoint","Signed collection checkpoint changed its work input")
            yield record


class NativeCharacterCollection:
    """Concrete pinned taxonomy → actual independent K01 → guarded K07 route."""
    def __init__(self,runtime,journal,taxonomy,*,authority,policy,now,cancelled):
        from .native_backend import SessionBackend
        if any(authority.get(name) is not True for name in ("executionAuthorized","collectionGrant","constructionGrant","publicationGrant","associationGrant")):
            raise OwnedFault("permission_denied","Collection execution requires its actual separately authorized host phase and owner publication grants")
        if not isinstance(runtime.context.backend,SessionBackend):
            raise OwnedFault("incompatible_host","Collection requires the concrete native source/clip backend")
        self.runtime,self.authority,self.policy=runtime,dict(authority),deepcopy(policy)
        actual_provider={"namespace":runtime.context.backend.namespace,"revision":runtime.context.backend.revision,"ownedModelRevision":runtime.bundle.revision,
            "pins":{namespace:pin if isinstance(pin,str) else sorted(pin) for namespace,pin in runtime.context.pins.items()},
            "grants":sorted(runtime.context.grants),"offers":[{**asdict(offer),"effects":sorted(offer.effects)} for offer in runtime.context.offers],
            "handles":[asdict(handle) for handle in runtime.context.handles],
            "knowledgeModels":deepcopy(runtime.knowledge_model_context),
            "observationOperations":deepcopy(runtime.observation_operations),
            "vocalAcquisitionOperation":deepcopy(runtime.vocal_acquisition_operation)}
        if "producer" in self.policy and self.policy["producer"]!=actual_provider:
            raise OwnedFault("stale_receipt","Collection policy names a different actual acquired producer/context")
        self.policy["producer"]=actual_provider
        self.taxonomy={key:taxonomy[key] for key in ("namespace","revision","object")}
        _namespace(self.taxonomy["namespace"]);_revision(self.taxonomy["revision"]);_semantic(self.taxonomy["object"],self.taxonomy["namespace"])
        if not runtime.context.is_pinned(self.taxonomy["namespace"],self.taxonomy["revision"]):
            raise OwnedFault("stale_receipt","Collection source is outside the E09 producer's actual pinned context")
        self.now,self.cancelled=now,cancelled
        self.resources=CollectionResources(runtime.context.budget,journal,
            maximum_record=_positive(authority["maximumJournalRecordBytes"],"maximumJournalRecordBytes"),
            maximum_journal=_positive(authority["maximumJournalBytes"],"maximumJournalBytes"),
            maximum_entries=_positive(authority["maximumEntries"],"maximumEntries"),cancelled=cancelled)
        # Enumeration keeps its own durable receipts without growing or
        # clearing the invoking runtime's unrelated conversational history.
        self.context=replace(runtime.context,receipts=[])
        self.jobs=CollectionJobs(journal,resources=self.resources)
        self.store=CollectionTargetStore(self.jobs,self.taxonomy,self.authority,self.policy)
        self.lock,self.sessions=threading.RLock(),set()
        self.reply_reservations={}
        self.association_lock=threading.RLock()
        self.native_limits=_limits(authority["nativeBudget"])
        self.taxonomy_file=_regular(authority["taxonomyFile"])
        options=authority["taxonomyOptions"]
        if options.get("edit") is not True or options.get("compute") is not True or not options.get("signingKeyFile") or not options.get("trustedKeys"):
            raise OwnedFault("unavailable_authority","Canonical taxonomy maintenance needs its actual owner-granted native session")
        if type(policy.get("seed")) is not int or not policy.get("obligations") or not isinstance(policy.get("objective"),dict) or not policy.get("grant"):
            raise OwnedFault("invalid_work_item","Collection policy lacks actual deterministic work, obligations or evidence grant")
        if policy.get("mode","reconstruction")!="reconstruction":
            raise OwnedFault("invalid_work_item","Canonical collection acquisition must reconstruct the existing actual identities")
        self.maximum_entries=_positive(authority["maximumEntries"],"maximumEntries")
        _positive(authority["maximumCandidateBytes"],"maximumCandidateBytes")
        _positive(authority["registrationCost"],"registrationCost")
        if type(authority["registrationExpires"]) is not int or authority["registrationExpires"]<=now():
            raise OwnedFault("expired_grant","Collection target registration grant has no live explicit expiry")
        self.page_offer=self._page_offer()

    def _page_offer(self):
        handles=[handle for handle in self.runtime.context.handles if (handle.namespace,handle.revision,handle.object_id)==
            (self.taxonomy["namespace"],self.taxonomy["revision"],self.taxonomy["object"])]
        if len(handles)!=1:
            raise OwnedFault("unavailable_dependency","Collection requires the actual clipped canonical K07 profile handle")
        with self._inspection_budget() as budget:
            context=replace(self.context,budget=budget,receipts=[])
            page=context.query(handles[0],{"operation":"get","kind":"objects","pointer":""})
            if page.get("complete") is not True or len(page.get("records",()))!=1:
                raise OwnedFault("unavailable_dependency","Actual pinned K07 profile is unavailable")
            profile=page["records"][0]
            if profile.get("type")!="asterion:profile" or "taxonomy" not in profile.get("payload",{}).get("data",{}):
                raise OwnedFault("incompatible_source","Collection source has no actual native taxonomy content")
            operation=profile["payload"]["operations"]["taxonomy.page"]
        offers=[offer for offer in self.runtime.context.offers if (offer.owner,offer.revision,offer.mechanism)==
            (self.taxonomy["namespace"],self.taxonomy["revision"],operation)]
        if len(offers)!=1 or set(offers[0].input_roles)!={"revision","limit","cursor"} or set(offers[0].output_roles)!={"entries","next_cursor","revision","complete","count","canonical_order"}:
            raise OwnedFault("unavailable_dependency","Actual indexed taxonomy.page operation has no unique admitted native contract")
        return offers[0]

    def query_page(self,namespace,revision,cursor,limit):
        if (namespace,revision)!=(self.taxonomy["namespace"],self.taxonomy["revision"]):
            raise OwnedFault("stale_receipt","Collection page tries to widen its exact frozen taxonomy")
        if self.cancelled():raise OwnedFault("cancelled","Collection enumeration cancelled")
        self.store.capacity()
        with self._inspection_budget() as budget:
            context=replace(self.context,budget=budget,receipts=[])
            result=context.invoke_offer(self.page_offer,{"revision":revision,"limit":limit,"cursor":cursor})
            if type(result.get("count")) is not int or result["count"]>self.maximum_entries:
                raise OwnedFault("resource_exhausted","Actual collection count exceeds the explicit entry grant")
            result={**result,"nativeReceipt":list(context.receipts)}
            memory,_=self.resources.extent(result)
            memory=budget.transfer_memory(memory+65536)
            return CollectionPage(result,self.resources,memory)

    def _inspection_budget(self):
        options=self.authority["inspectionBudget"]
        if set(options)!={"max_bytes","max_work","max_outputs"}:
            raise OwnedFault("invalid_budget","Independent collection observation needs actual bounded byte/work/output limits")
        return self.resources.worker(options,65536)

    @contextmanager
    def _reader(self,path,*,revision=None,trust=None,budget=None):
        from .independent_package import IndependentPackageReader,Limits
        selected=_regular(path)
        actual_budget=self._inspection_budget() if budget is None else budget
        try:
            with selected.open("rb") as file:
                with IndependentPackageReader(file,actual_budget,limits=Limits(**self.authority["independentLimits"]),
                    trusted_keys=self.authority.get("trustedKeys",{}) if trust is None else trust,
                    revoked_keys=self.authority.get("revokedKeys",()),minimum_epoch=self.authority.get("minimumEpochs",{}),revision=revision) as reader:
                    yield reader
        finally:
            if budget is None:actual_budget.close()

    def observe_character(self,target,*,revision=None,complete_closure=False):
        from .independent_package import Allocation
        with self._reader(target["path"],revision=revision,trust=self.store.trust(target)) as reader:
            info=reader.selected.info
            if str(uuid.UUID(bytes=info["namespace"]))!=target["namespace"] or info["profile"]!="K01" or info["authorized"] is not True:
                raise OwnedFault("invalid_character","Actual collection target is not the independent trusted Character authority")
            exported=info["exports"].get("asterion.profile")
            if exported is None:
                raise OwnedFault("invalid_character","Actual Character has no profile export")
            object_=str(uuid.UUID(bytes=exported[0][:16]))+":"+str(uuid.UUID(bytes=exported[0][16:]))
            with reader.semantic_record("objects",object_) as record,Allocation(reader.budget) as allocation:
                if record is None or _node_text(_node_field(record,"type"))!="asterion:profile":
                    raise OwnedFault("invalid_character","Actual Character profile export does not reach its native Object")
                identity=_node_text(_node_field(record,"payload","data","character","identity","canonicalForm"))
                ids=_node_field(record,"payload","data","constructionIdentityMap",optional=True)
                source=_node_field(record,"payload","data","collectionSource",optional=True)
                incomplete=_node_field(record,"payload","data","character","voice","availability","missingObligations",optional=True)
                identities={} if ids is None else _project(ids,reader.budget,allocation)
                provenance=None if source is None else _project(source,reader.budget,allocation)
                incomplete_capabilities=[] if incomplete is None else _project(incomplete,reader.budget,allocation)
                if any(not isinstance(label,str) or _semantic(value,target["namespace"])!=value for label,value in identities.items()):
                    raise OwnedFault("invalid_identity","Actual Character construction identity map contains a foreign authority")
                closure=reader.closure(roots=[exported[1],exported[2]]) if complete_closure else None
                result={"namespace":target["namespace"],"revision":info["revision"].hex(),"object":object_,
                    "manifestChunk":reader.selected.commit.manifest_digest.hex(),"canonicalIdentity":identity,"identities":identities,
                    "collectionSource":provenance,"closure":closure,"sourceSignatureVerified":True,
                    "incompleteCapabilities":incomplete_capabilities,
                    "observation":"independent-native-bytes","empiricalQualityRevalidated":False}
                reader.unchanged_source()
                # Only small identity/provenance values leave the inspection
                # scope. Native media/weights remain independently stored.
                return result

    def make_item(self,entry):
        cached=self.store.cached_work(entry)
        if cached is not None:return cached
        entry_memory,_=self.resources.extent(entry)
        objective_memory,_=self.resources.extent(self.policy["objective"])
        # Admission precedes deepcopy, native identity-map projection and
        # dataclass/JSON journal copies. Retain the completed objective until
        # its caller actually releases that WorkItem, including error paths.
        memory=(entry_memory+objective_memory)*8+self.authority["inspectionBudget"]["max_bytes"]+65536
        with self.resources.retained(memory) as retain:
            return retain(self._prepare_item(entry))

    def _prepare_item(self,entry):
        target=self.store.target(entry)
        association=entry.get("character")
        existing=None
        if Path(target["path"]).exists():
            existing=self.observe_character(target)
            if existing["canonicalIdentity"]!=entry["identity"]:
                raise OwnedFault("identity_conflict","Existing actual Character belongs to a different canonical identity")
            if association is not None and any(association.get(key)!=existing[key] for key in ("namespace","revision","object")):
                raise OwnedFault("stale_receipt","Canonical association and actual target head disagree; neither is silently overwritten")
            if association is None:
                raise OwnedFault("unassociated_existing_target","An existing unassociated target needs its retained publication checkpoint before maintenance")
        elif association is not None:
            raise OwnedFault("unavailable_source","Canonical Character association has no authorized actual target file")
        roots=[]
        for value in [*self.policy.get("sharedEvidence",()),*entry.get("evidence",())]:
            if not isinstance(value,str) or not value:
                raise OwnedFault("unavailable_evidence","Canonical collection evidence must name exact authorized source roots")
            if value not in roots:roots.append(value)
        for attribute in entry.get("attributes",{}).values():
            for value in attribute.get("evidence",()):
                if not isinstance(value,str) or not value:
                    raise OwnedFault("unavailable_evidence","Canonical attribute evidence lacks its actual exact source root")
                if value not in roots:roots.append(value)
        if not roots:
            raise OwnedFault("unavailable_evidence","Canonical identity currently has no authorized reconstruction evidence",identity=entry["identity"])
        source={**self.taxonomy,"entryObject":entry["object"],"entryRevision":entry["revision"],"identity":entry["identity"],
            "entryDigest":digest(entry),"policyDigest":self.store.policy_digest,"evidenceRoots":roots}
        describe=getattr(self.runtime.evidence_resolver,"describe",None)
        if callable(describe):
            with self._inspection_budget() as budget:
                source["evidencePins"]=describe(roots,self.policy["grant"],budget)
        objective=deepcopy(self.policy["objective"])
        objective.update(namespace=target["namespace"],collectionSource=source,canonicalEntry=deepcopy(entry),
            identities={} if existing is None else existing["identities"])
        if existing is not None:
            objective["retainedCharacter"]={key:existing[key] for key in ("namespace","revision","object","manifestChunk","collectionSource")}
        if existing is not None and not existing["identities"]:
            declared=self.authority.get("targets",{}).get(entry["identity"],{}).get("identities")
            if not declared:
                raise OwnedFault("unavailable_identity_map","Updating this existing Character requires its actual persistent semantic identity map")
            objective["identities"]=deepcopy(declared)
        if objective.get("portable_operation") is not None:
            portable=objective["portable_objective"]
            portable.update(namespace=target["namespace"],identities=dict(objective["identities"]),collectionSource=source)
            if existing is not None:portable["identities"]["$profile"]=existing["object"]
            portable["immutableEvidence"]={**portable.get("immutableEvidence",{}),"canonicalEntry":deepcopy(entry),"collectionSource":source}
        seed=int(digest({"seed":self.policy["seed"],"identity":entry["identity"],"source":source})[:16],16)
        item=WorkItem(entry["identity"],"K01","reconstruction",None if existing is None else existing["revision"],tuple(roots),
            target["namespace"],self.policy["grant"],tuple(self.policy["obligations"]),objective,seed)
        return self.store.retain_work(entry,item)

    @contextmanager
    def _session(self,path,options):
        with self.resources.hold(self.native_limits["memory_bytes"]+65536):
            session=self.runtime.library.open(path,**options)
            with self.lock:self.sessions.add(session)
            try:
                if self.cancelled():session.cancel();raise OwnedFault("cancelled","Collection native session cancelled")
                yield session
            finally:
                with self.lock:
                    self.sessions.discard(session)
                    retained=self.reply_reservations.pop(session,0)
                try:session.close()
                finally:
                    if retained:self.resources.release(retained)

    def _request(self,session,request,*,expected):
        if self.cancelled():session.cancel();raise OwnedFault("cancelled","Collection native call cancelled")
        # Each ordinary owner call is also charged to the collection grant.
        # Native enforcement remains authoritative for reads/branches and the
        # session cap; an absent failure receipt spends the admitted work bound.
        remaining=self.resources.budget.max_bytes-self.resources.budget.reservations
        output=min(self.native_limits["output_bytes"],max(0,(remaining-65536)//160))
        if output<=0:raise OwnedFault("resource_exhausted","Collection has no admitted native reply space")
        with self.resources.hold(output*80+65536):
            with self.resources.native_call({**self.native_limits,"output_bytes":output}) as debit:
                limits=debit["limits"]
                result=session.request({**request,"expected":expected,"hostView":False,"budget":limits})
                receipt=result.get("budget",result.get("receipt",{}))
                if "work" in receipt:debit["work"]=receipt["work"]
                elif "fuel" in receipt and "hostWork" in receipt:debit["work"]=receipt["fuel"]+receipt["hostWork"]
                debit["output"]=max(len(canonical(result)),receipt.get("outputBytes",0))
            # Settle native counters before charging host traversal of its
            # reply; the reply's admitted retained-tree reservation stays live.
            memory,_=self.resources.extent(result)
            self.resources.charge(reserve=memory+65536)
            with self.lock:
                self.reply_reservations[session]=self.reply_reservations.get(session,0)+memory+65536
            return result

    def _object(self,session,namespace,revision,identity,*,kind="objects"):
        result=self._request(session,{"method":"nativeQuery","operation":"get","kind":kind,"namespace":namespace,
            "revision":revision,"id":identity,"pointer":"","limit":1},expected=revision)
        if result.get("complete") is not True or result.get("revision")!=revision or len(result.get("records",()))!=1:
            raise OwnedFault("unavailable_source","Actual pinned canonical object is unavailable")
        return result["records"][0]

    def _register(self,session,item,result,revision):
        target=self.store.by_namespace(item.authority)
        actual=self.observe_character(target,revision=result["targetFile"]["revision"],complete_closure=True)
        if actual["canonicalIdentity"]!=item.identity or any(actual[key]!=result["targetFile"][key] for key in ("namespace","revision","object","manifestChunk")):
            raise OwnedFault("stale_receipt","Actual published Character differs from its retained construction result")
        registered=self._request(session,{"method":"nativeRegisterConstructed","registrationGrant":True,"construct":True,"edit":True,
            "path":target["path"],"namespace":actual["namespace"],"revision":actual["revision"],"manifestChunk":actual["manifestChunk"],
            "signingKeyFile":target["key_path"],"trustedKeys":self.store.trust(target),
            "registrationExpires":self.authority["registrationExpires"],"registrationCost":self.authority["registrationCost"],"title":item.identity,
            **{name:self.authority[name] for name in ("revokedKeys","minimumEpochs") if name in self.authority}},expected=revision)
        if any(registered.get(key)!=actual[key] for key in ("namespace","revision","object","manifestChunk")):
            raise OwnedFault("stale_receipt","Actual target registration changed the published independent identity")
        return actual

    def associate(self,job,result):
        if result.get("status")=="up_to_date":
            from .collection_reuse import RetainedCharacterAdmission
            return RetainedCharacterAdmission(self).confirm(job,result)
        item=WorkItem(**json.loads(job["work"]))
        source=json.loads(job["source"])
        if result.get("work_item")!=asdict(item) or result.get("verification",{}).get("independent") is not True:
            raise OwnedFault("invalid_association","Collection result lacks its exact independently admitted work")
        target={key:result["targetFile"][key] for key in ("namespace","revision","object","manifestChunk")}
        with self._inspection_budget() as inspection,self.store.recovery(item,inspection) as checkpoint:
            if checkpoint is None or checkpoint["phase"] not in ("admitted","published"):
                raise OwnedFault("invalid_association","Collection association lacks its actual owner-signed admission checkpoint")
            prepared=checkpoint["prepared"]
            if prepared.get("independent_witnesses")!=result["verification"] or any(prepared["candidate"][key]!=target[key] for key in target):
                raise OwnedFault("invalid_association","Association receipt differs from the actual durable independently admitted candidate")
        with self.association_lock:
            options={**self.authority["taxonomyOptions"],"budget":self.native_limits,"observedTime":self.now()}
            options.pop("revision",None)
            with self._session(self.taxonomy_file,options) as session:
                info=session.request({"method":"capabilities"})
                if info.get("namespace")!=self.taxonomy["namespace"] or info.get("profile")!="K07" or info.get("edit") is not True:
                    raise OwnedFault("authority_mismatch","Canonical association session is not the actual granted taxonomy owner")
                revision=info["revision"]
                row=self._object(session,info["namespace"],revision,source["object"])
                current=row["payload"]
                expected={key:value for key,value in source.items() if key!="object"}
                if current.get("identity")!=item.identity or row.get("type")!="taxonomy:candidate":
                    raise OwnedFault("identity_conflict","Canonical association target is a different actual candidate")
                maintenance=current.get("maintenance",{})
                if current.get("character")==target and maintenance.get("workDigest")==digest(asdict(item)):
                    self._register(session,item,result,revision)
                    return {"state":"already-associated","namespace":info["namespace"],"revision":revision,"entry":source["object"],
                        "entryRevision":current["revision"],"character":target,"source":item.objective["collectionSource"],"recovered":True}
                if current!=expected:
                    raise OwnedFault("conflicting_association","Canonical entry changed after its frozen evidence/work was selected",entry=source["object"],
                        expectedEntryRevision=source["revision"],actualEntryRevision=current.get("revision"),publishedCharacterRetained=target)
                actual=self._register(session,item,result,revision)
                profile=self._object(session,info["namespace"],revision,self.taxonomy["object"])
                operation=profile["payload"]["operations"]["taxonomy.update"]
                mechanism=self._object(session,info["namespace"],revision,operation,kind="mechanisms")
                roles={"revision","object","expectedEntryRevision","changes","evidence","retention","intent"}
                if set(mechanism["payload"]["contract"]["inputs"])!=roles:
                    raise OwnedFault("semantic_incompatibility","Actual owned taxonomy update contract changed its maintenance boundary")
                maintenance={"source":item.objective["collectionSource"],"workDigest":digest(asdict(item)),
                    "candidateSha256":result["verification"]["candidateSha256"],"verifier":result["verification"]["verifier"],
                    "verificationDigest":digest(result["verification"]),"constructionStatus":result["status"],
                    "sourceEvidence":result.get("evidence",list(item.evidence_roots)),"empiricalReleaseVerified":False}
                changes={"character":target,"associationStatus":"associated","uncertainty":result.get("uncertainty",[]),
                    "status":result["status"],"maintenance":maintenance}
                proposal=self._request(session,{"method":"nativeInvoke","namespace":info["namespace"],"revision":revision,"operation":operation,
                    "inputs":{"revision":revision,"object":source["object"],"expectedEntryRevision":source["revision"],"changes":changes,
                        "evidence":list(item.evidence_roots),"retention":self.policy["objective"]["retention"],
                        "intent":"Associate the independently admitted Character revision produced by this frozen collection WorkItem."}},expected=revision)["result"]
                if proposal.get("state")!="guarded-native-proposal" or proposal.get("published") is not False or proposal.get("entry")!=source["object"]:
                    raise OwnedFault("invalid_association","Owned taxonomy update did not produce its real guarded entry patch")
                staged=self._request(session,{"method":"nativeStagePatch","patch":proposal["patch"]},expected=revision)
                committed=self._request(session,{"method":"nativeCommitPatch","patchId":staged["patchId"],"publicationGrant":True},expected=revision)
                if committed.get("status")!="committed" or committed.get("namespace")!=info["namespace"]:
                    raise OwnedFault("invalid_association","Canonical taxonomy did not publish its actual guarded association")
                after=self._object(session,info["namespace"],committed["revision"],source["object"])["payload"]
                if after.get("character")!=target or after.get("revision")!=proposal["candidateRevision"] or after.get("maintenance")!=maintenance:
                    raise OwnedFault("invalid_association","Actual canonical association differs from the owned checked proposal")
                return {"state":"associated","namespace":info["namespace"],"revision":committed["revision"],"entry":source["object"],
                    "entryRevision":after["revision"],"character":target,"source":item.objective["collectionSource"],
                    "patchId":staged["patchId"],"independentTargetObservation":actual,"sourceAuthorityUnchanged":True}

    def _worker(self):
        collection=self
        runtime=self.runtime
        budget=self.resources.worker(self.authority["workerBudget"],self.native_limits["memory_bytes"])
        session=None
        try:
            if runtime.worker_context_factory is not None:
                context,session=runtime.worker_context_factory()
                if context is runtime.context or session is runtime.session or context.budget is runtime.context.budget:
                    raise OwnedFault("invalid_scope","Collection workers require separately bounded native sessions and budgets")
                if context.budget.reservations:
                    raise OwnedFault("invalid_scope","Worker factory must transfer an unretained invocation budget")
                for field in ("max_bytes","max_work","max_outputs"):
                    setattr(budget,field,min(getattr(budget,field),getattr(context.budget,field)))
                budget.charge(work=context.budget.work,output=context.budget.output_bytes)
                context=replace(context,budget=budget,receipts=[])
            else:
                from .native_backend import SessionBackend
                options={**runtime.session.options,**self.authority.get("workerOpenOptions",{}),"revision":runtime.context.backend.revision,
                    "budget":self.native_limits,"observedTime":self.now()}
                session=runtime.library.open(runtime.session.root,**options)
                backend=SessionBackend(session,expected_namespace=runtime.context.backend.namespace,expected_revision=runtime.context.backend.revision)
                grants={}
                for descriptor in self.authority.get("workerClips",()):
                    attached=backend.attach(namespace=descriptor["namespace"],revision=descriptor["revision"],
                        manifest_chunk=descriptor["manifestChunk"],policy=descriptor["policy"],budget=budget)
                    if "lease_epoch" not in attached or "generation" not in attached:
                        raise OwnedFault("unavailable_host","Native clip attachment must return its actual admitted epoch and generation")
                    grants[(descriptor["namespace"],descriptor["revision"],attached["lease"])]=attached
                handles=[]
                for handle in runtime.context.handles:
                    grant=grants.get((handle.namespace,handle.revision,handle.lease))
                    handles.append(replace(handle,lease_epoch=grant["lease_epoch"],generation=grant["generation"]) if grant else handle)
                context=NativeContext(backend,dict(runtime.context.pins),tuple(handles),tuple(runtime.context.offers),runtime.context.grants,budget)
            if context.pins!=runtime.context.pins or context.grants!=runtime.context.grants:
                raise OwnedFault("stale_receipt","Collection worker source pins or native capabilities changed")
        except BaseException:
            if session is not None and session is not runtime.session:session.close()
            budget.close()
            raise
        with self.lock:self.sessions.add(session)

        class Worker:
            def bind_lease(self,check):self.check_lease=check
            def construct(self,item):
                self.check_lease()
                publication=collection.store.publication(item)
                def checkpoint(phase,prepared):
                    self.check_lease()
                    collection.store.checkpoint(item,phase,prepared,context.budget)
                with collection.store.recovery(item,context.budget) as recovery:
                    if recovery is None:
                        from .collection_reuse import RetainedCharacterAdmission
                        before=runtime.bundle.parameter_digest(budget=context.budget)
                        try:
                            retained=RetainedCharacterAdmission(collection).attempt(item,context,checkpoint)
                        finally:
                            if runtime.bundle.parameter_digest(budget=context.budget)!=before:
                                raise OwnedFault("receiver_adaptation","Retained Character admission changed the independent File Creator")
                        if retained is not None:return retained
                        current=collection._retained_context(item,context,session)
                        return runtime.construct(item,context=current,session=session,publication=publication,checkpoint=checkpoint)
                    if recovery["phase"]=="reused":
                        from .collection_reuse import RetainedCharacterAdmission
                        return RetainedCharacterAdmission(collection).restore(item,recovery,context.budget)
                    current=collection._retained_context(item,context,session)
                    return collection._resume(item,recovery,current,session,publication,checkpoint)
            def cancel(self):session.cancel()
            def close(self):
                with collection.lock:collection.sessions.discard(session)
                try:session.close()
                finally:budget.close()
        return Worker()

    def _retained_context(self,item,context,session):
        """Admit actual previous Knowledge for incremental reconstruction.

        The existing host owns this target and grants a query-only native clip.
        The constructor gets no path, key, write authority or fabricated source
        record. Its target CAS remains the same captured independent revision.
        """
        from .native_backend import metered_host_call
        previous=item.objective.get("retainedCharacter")
        if previous is None:return context
        if previous["namespace"]!=item.authority or previous["revision"]!=item.expected_revision:
            raise OwnedFault("stale_receipt","Existing Knowledge reconstruction changed its captured target authority or parent revision")
        target=self.store.by_namespace(item.authority)
        actual=self.observe_character(target)
        if any(previous[key]!=actual[key] for key in ("namespace","revision","object","manifestChunk")):
            raise OwnedFault("stale_receipt","Existing Knowledge changed before its read-only construction clip was admitted")
        request={"method":"nativeRegisterConstructed","expected":context.backend.revision,"consumerRevision":context.backend.revision,
            "registrationGrant":True,"construct":True,"edit":True,"path":target["path"],"namespace":actual["namespace"],
            "revision":actual["revision"],"manifestChunk":actual["manifestChunk"],"signingKeyFile":target["key_path"],
            "trustedKeys":self.store.trust(target),"registrationExpires":self.authority["registrationExpires"],
            "registrationCost":self.authority["registrationCost"],"title":item.identity,"budget":self.native_limits,
            **{name:self.authority[name] for name in ("revokedKeys","minimumEpochs") if name in self.authority}}
        registered=metered_host_call(session.request,request,context.budget)
        if any(registered.get(key)!=actual[key] for key in ("namespace","revision","object","manifestChunk")) or registered.get("receiverUnchanged") is not True:
            raise OwnedFault("invalid_binding","Read-only previous Knowledge registration changed its exact source or receiver")
        handle=NativeHandle(namespace=actual["namespace"],revision=actual["revision"],object_id=actual["object"],
            role="retained-knowledge",representation="native",lease=registered["lease"],lease_epoch=registered["lease_epoch"],
            generation=registered["generation"],selector=registered["selector"])
        pins=dict(context.pins)
        prior=pins.get(actual["namespace"])
        if prior is not None and not context.is_pinned(actual["namespace"],actual["revision"]):
            raise OwnedFault("conflicting_context","Previous Knowledge cannot replace another captured source revision")
        if prior is None:pins[actual["namespace"]]=actual["revision"]
        handles=tuple(source for source in context.handles if source.role!="retained-knowledge")+(handle,)
        return replace(context,pins=pins,handles=handles)

    def _actual_published(self,item,prepared):
        target=self.store.by_namespace(item.authority)
        if not Path(target["path"]).exists():return None
        candidate=prepared["candidate"]
        actual=self.observe_character(target)
        if actual["revision"]==item.expected_revision:return None
        if any(actual[key]!=candidate[key] for key in ("namespace","revision","object","manifestChunk")) or actual["canonicalIdentity"]!=item.identity:
            raise OwnedFault("conflicting_publication","Actual target head differs from both the admitted candidate and its expected parent")
        state=sha256();size=0
        with self._inspection_budget() as budget,_regular(target["path"]).open("rb") as stream:
            before=os.fstat(stream.fileno())
            while True:
                budget.charge(work=1)
                block=stream.read(65536)
                if not block:break
                size+=len(block)
                if size>self.authority["maximumCandidateBytes"]:
                    raise OwnedFault("resource_exhausted","Actual recovered publication exceeds its byte grant")
                budget.charge(work=len(block));state.update(block)
            after=os.fstat(stream.fileno())
            if (before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns,before.st_ctime_ns)!=(after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns,after.st_ctime_ns):
                raise OwnedFault("changed_source","Actual published candidate changed during recovery observation")
        if state.hexdigest()!=candidate["candidateSha256"]:
            raise OwnedFault("corrupt_publication","Recovered target is not byte-identical to the independently admitted candidate")
        return {"path":target["path"],**{key:actual[key] for key in ("namespace","revision","object","manifestChunk")},
            "targetFile":{key:actual[key] for key in ("namespace","revision","object","manifestChunk")},
            "sha256":state.hexdigest(),"bytes":size,"published":True,"byteIdenticalToReviewedCandidate":True,
            "empiricalReleaseVerified":False,"recoveredPublication":True,"observation":actual}

    def _resume(self,item,recovery,context,session,publication,checkpoint):
        prepared=recovery["prepared"]
        creator=self.runtime.creator(item,context=context,session=session,publication=publication,checkpoint=checkpoint)
        candidate={**prepared["candidateMetadata"],"materialized":prepared}
        before=self.runtime.bundle.parameter_digest(budget=context.budget)
        try:
            if recovery["phase"]=="prepared":
                attempts=prepared["candidateMetadata"]["repair_attempts"]
                while True:
                    verification=creator.verifier.verify(item,{**candidate,"materialized":prepared},context.budget)
                    missing=set(item.obligations)-verification.get("witnesses",{}).keys()
                    failed=[name for name,value in verification.get("witnesses",{}).items() if value.get("verdict")!="true"]
                    if verification.get("independent") is True and not missing and not failed:
                        prepared=creator.materializer.admit(prepared,verification)
                        break
                    if attempts>=item.objective.get("repair_budget",0) or not verification.get("counterexamples"):
                        return {"status":"incomplete_candidate","verification":verification,"work_item":asdict(item),
                            "missing":sorted(missing),"failed":failed,"retainedPrivateCandidate":prepared["candidate"]}
                    profile_id=prepared["request"]["exports"]["asterion.profile"]["object"]
                    original={**candidate,"native":{"identities":prepared["candidateMetadata"]["identities"],
                        "data":prepared["request"]["records"]["objects"][profile_id]["payload"]["data"],
                        "construction":prepared["candidateMetadata"]["construction"]}}
                    candidate=creator.providers[item.derivative].repair(original,verification["counterexamples"],item,context,context.budget)
                    attempts+=1
                    candidate={**candidate,"repair_attempts":attempts}
                    prepared=creator.materializer.prepare(item,candidate,context.budget)
            else:
                verification=prepared["independent_witnesses"]
                if verification.get("verifier")!=creator.verifier.revision:
                    raise OwnedFault("stale_receipt","Resumed independent admission is from a different frozen verifier")
                prepared=creator.materializer.admit(prepared,verification)
            if verification.get("independent") is not True or set(item.obligations)-verification.get("witnesses",{}).keys() or any(value.get("verdict")!="true" for value in verification.get("witnesses",{}).values()):
                return {"status":"incomplete_candidate","verification":verification,"work_item":asdict(item),"retainedPrivateCandidate":prepared["candidate"]}
            published=self._actual_published(item,prepared)
            if published is None:
                published=creator.materializer.commit(prepared,item.expected_revision,item.authority,item.grant)
            else:
                published["independentReview"]=verification
                checkpoint("published",{**prepared,"published":published})
            metadata=prepared["candidateMetadata"]
            return {"status":construction_status(metadata["uncertainty"]),
                "file":published,"targetFile":published["targetFile"],"verification":verification,"work_item":asdict(item),
                "admittedObligations":list(item.obligations),
                "uncertainty":metadata["uncertainty"],"evidence":metadata["evidence"],"identities":metadata["identities"],
                "resumedFromActualCandidate":True}
        finally:
            if self.runtime.bundle.parameter_digest(budget=context.budget)!=before:
                raise OwnedFault("receiver_adaptation","Resuming independent construction changed the E09 owned intelligence")

    def sweep(self):
        """Re-read frozen native bytes; journal statuses are not the witness."""
        from .independent_package import Allocation
        totals={"associated":0,"unassociated":0,"conflict":0,"blocked":0}
        incomplete_knowledge=0
        # One bounded independent K07 reader is retained; each K01 reader is
        # opened and closed independently, so 50,000 targets never stay live.
        with self._reader(self.taxonomy_file,trust=self.authority["taxonomyOptions"]["trustedKeys"]) as taxonomy:
            info=taxonomy.selected.info
            if str(uuid.UUID(bytes=info["namespace"]))!=self.taxonomy["namespace"] or info["profile"]!="K07":
                raise OwnedFault("authority_mismatch","Final collection sweep opened a different actual taxonomy")
            final_revision=info["revision"].hex()
            tables=taxonomy.verify_semantic_tables()
            after=None
            while True:
                with self.jobs.read_entries(after=after,limit=self.policy["pageSize"]) as rows:
                    if not rows:break
                    for row in rows:
                        with ExitStack() as retained:
                            source=retained.enter_context(self.jobs.decoded(row["source"]))
                            result=retained.enter_context(self.jobs.decoded(row["result"])) if row["result"] else None
                            constructed=retained.enter_context(self.jobs.decoded(row["constructed"])) if row["constructed"] else result
                            with taxonomy.semantic_record("objects",source["object"]) as record,Allocation(taxonomy.budget) as allocation:
                                if record is None or _node_text(_node_field(record,"type"))!="taxonomy:candidate" or _node_text(_node_field(record,"payload","identity"))!=row["identity"]:
                                    raise OwnedFault("invalid_association","Final actual taxonomy lost or changed a frozen canonical identity")
                                character=_node_field(record,"payload","character",optional=True)
                                association=None if character is None or character.kind=="null" else _project(character,taxonomy.budget,allocation)
                                maintained=_node_field(record,"payload","maintenance",optional=True)
                                maintenance={} if maintained is None else _project(maintained,taxonomy.budget,allocation)
                                uncertainty=_node_field(record,"payload","uncertainty",optional=True)
                                actual_uncertainty=[] if uncertainty is None else _project(uncertainty,taxonomy.budget,allocation)
                                if published_status(row["status"]):
                                    if constructed is None or association!={key:constructed["targetFile"][key] for key in ("namespace","revision","object","manifestChunk")}:
                                        observed={"state":"conflict","reason":"actual-association-differs-from-published-target","actual":association}
                                    else:
                                        target=self.store.by_namespace(association["namespace"])
                                        actual=self.observe_character(target,revision=association["revision"],complete_closure=True)
                                        if actual["incompleteCapabilities"]:incomplete_knowledge+=1
                                        item=WorkItem(**retained.enter_context(self.jobs.decoded(row["work"]))) if row["work"] else None
                                        correct=actual["canonicalIdentity"]==row["identity"] and all(actual[key]==association[key] for key in ("namespace","revision","object","manifestChunk"))
                                        if item is not None and constructed.get("status")=="up_to_date":
                                            from .collection_reuse import RetainedCharacterAdmission
                                            current={**_project(_node_field(record,"payload"),taxonomy.budget,allocation),"object":source["object"]}
                                            correct=correct and RetainedCharacterAdmission(self).sweep(item,constructed,current,actual,taxonomy.budget)
                                        elif item is not None:
                                            correct=correct and maintenance.get("source")==item.objective["collectionSource"] and maintenance.get("workDigest")==digest(asdict(item))
                                            correct=correct and actual["collectionSource"]==item.objective["collectionSource"] and actual_uncertainty==constructed.get("uncertainty",[])
                                        observed={"state":"associated" if correct else "conflict","actual":association,"character":actual,
                                            "source":maintenance.get("source"),"uncertainty":actual_uncertainty,"entryRevision":_node_text(_node_field(record,"payload","revision"))}
                                else:
                                    original=source.get("character")
                                    observed={"state":"blocked" if row["status"]=="blocked" else "unassociated","constructionStatus":row["status"],
                                        "actual":association,"originalAssociation":original,"uncertainty":actual_uncertainty,"failure":result}
                                    if association!=original:observed.update(state="conflict",reason="failed-entry-association-changed")
                                totals[observed["state"]]+=1
                                observation={**observed,"taxonomy":{"namespace":self.taxonomy["namespace"],"revision":final_revision},
                                    "sourceEntry":source,"observation":"independent-typed-native-bytes","empiricalQualityRevalidated":False}
                                with self.resources.record(observation,output=True) as encoded:
                                    with self.jobs._connect(additional=len(encoded)*8+8192) as db:
                                        db.execute("INSERT OR REPLACE INTO collection_observations(scope,identity,revision,result) VALUES(?,?,?,?)",
                                            (self.store.scope,row["identity"],final_revision,encoded))
                        after=row["identity"]
                taxonomy.unchanged_source()
            return {"taxonomy":{"namespace":self.taxonomy["namespace"],"revision":final_revision},"counts":totals,
                "incompleteKnowledge":incomplete_knowledge,
                "semanticTables":tables,"completeTraversal":True,"allAssociated":totals["conflict"]==totals["blocked"]==totals["unassociated"]==0,
                "observation":"independent-native-association-sweep","empiricalProductAcceptance":False}

    def run(self,*,parallelism,lease_seconds):
        self.jobs.enumerate(self.taxonomy["namespace"],self.taxonomy["revision"],self.query_page,self.make_item,page_size=self.policy["pageSize"])
        self.jobs.retry_blocked(self.make_item,limit=self.policy["pageSize"])
        status=self.jobs.run(self._worker,self.now,parallelism=parallelism,lease_seconds=lease_seconds,associate=self.associate,cancelled=self.cancelled)
        if self.cancelled():
            return {"state":"paused","source":self.taxonomy,"status":status,"scope":self.store.scope,"publishedTargetsRetained":True}
        sweep=self.sweep()
        return {"state":"maintained" if sweep["allAssociated"] and not sweep["incompleteKnowledge"] else "incomplete-with-per-entry-status","source":self.taxonomy,
            "status":status,"scope":self.store.scope,"associationSweep":sweep,"empiricalProductAcceptance":False}

    def close(self):
        with self.lock:
            sessions=list(self.sessions)
        for session in sessions:session.cancel()
        for session in sessions:session.close()
        with self.lock:self.sessions.clear()

    def __enter__(self):return self
    def __exit__(self,*_):self.close()
