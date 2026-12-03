"""Independent semantic mapping review ledger, stored only on a trusted host.

Mapping events do not edit Nexus recognition or Astra creation taxonomies.
Only local authorized operators can propose/review. The remote gateway may
read events under an explicit mapping grant, never approve or write them.
"""
import argparse
import json
import os
import sqlite3
import stat
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from .knowledge import Knowledge, open_readonly
from .concepts import DOMAINS
from .publication import publication_config
from .provider import CorpusError, canonical_json, integer, private_file

NEXUS_TABLES={kind:(values[0],values[1]) for kind,values in DOMAINS.items()}
RELATIONS={"exact","broader","narrower","related","unmapped"}
NAMESPACE_NEXUS="nexus.fusion"
NAMESPACE_ASTRA="astra.art"
MAX_MANIFEST=32*1024*1024

def _text(value,name,maximum=160):
    if (not isinstance(value,str) or not 1<=len(value)<=maximum or
        value!=value.strip() or any(ord(c)<32 or ord(c)==127 for c in value)):
        raise CorpusError("invalid_"+name)
    return value

def _revision(value):
    if type(value) is int and value>=0:
        value=str(value)
    return _text(value,"taxonomy_revision")

def _operator(value):
    if not isinstance(value,dict) or set(value)!={"actor","reason"}:
        raise CorpusError("mapping_review_provenance_required")
    return dict(actor=_text(value["actor"],"review_actor"),
                reason=_text(value["reason"],"review_reason",1000),
                recorded_at_ms=time.time_ns()//1_000_000,
                authority="trusted_host_operator")

def _record(value):
    fields={"nexus_id","nexus_kind","astra_id","astra_kind","nexus_taxonomy_revision",
            "astra_taxonomy_revision","relation","supersedes"}
    if not isinstance(value,dict) or set(value)-fields or not (fields-{"supersedes"})<=set(value):
        raise CorpusError("invalid_mapping_record")
    relation=value["relation"]
    if relation not in RELATIONS:
        raise CorpusError("invalid_mapping_relation")
    result=dict(nexus_namespace=NAMESPACE_NEXUS,astra_namespace=NAMESPACE_ASTRA,
                relation=relation,nexus_taxonomy_revision=_revision(value["nexus_taxonomy_revision"]),
                astra_taxonomy_revision=_revision(value["astra_taxonomy_revision"]))
    for side in ("nexus","astra"):
        concept=value[side+"_id"];kind=value[side+"_kind"]
        if concept is None:
            if kind is not None:
                raise CorpusError("invalid_unmapped_concept")
        else:
            concept=_text(concept,side+"_id")
            kind=_text(kind,side+"_kind",64)
            if side=="nexus" and kind not in NEXUS_TABLES:
                raise CorpusError("unsupported_nexus_concept_kind")
        result[side+"_id"]=concept;result[side+"_kind"]=kind
    count=int(result["nexus_id"] is not None)+int(result["astra_id"] is not None)
    if count!=(1 if relation=="unmapped" else 2):
        raise CorpusError("invalid_mapping_endpoints")
    predecessor=value.get("supersedes")
    if predecessor is not None:
        if not isinstance(predecessor,dict) or set(predecessor)!={"mapping_id","mapping_revision"}:
            raise CorpusError("invalid_mapping_predecessor")
        predecessor=dict(mapping_id=_text(predecessor["mapping_id"],"mapping_id"),
                         mapping_revision=integer(predecessor["mapping_revision"],"mapping_revision",1))
    result["supersedes"]=predecessor
    return result

def _secure_file(path):
    if not path:
        raise CorpusError("mapping_store_unavailable",503)
    try:
        fd=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0)|getattr(os,"O_NONBLOCK",0))
        try:
            s=os.fstat(fd)
            if (not stat.S_ISREG(s.st_mode) or s.st_mode&0o077 or
                    s.st_uid!=os.getuid() or s.st_nlink!=1):
                raise CorpusError("insecure_mapping_store",503)
        finally:
            os.close(fd)
    except OSError:
        raise CorpusError("mapping_store_unavailable",503) from None

class MappingLedger:
    def __init__(self,path):
        if not path:
            raise CorpusError("mapping_store_unavailable",503)
        self.path=Path(path).absolute()

    @staticmethod
    def initialize(path):
        path=Path(path).absolute()
        parent=path.parent.stat()
        if parent.st_uid!=os.getuid() or parent.st_mode&0o077:
            raise CorpusError("insecure_mapping_directory",503)
        fd=os.open(path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
        os.close(fd)
        db=sqlite3.connect(path)
        try:
            db.executescript("""
                CREATE TABLE metadata(ledger_id TEXT NOT NULL);
                CREATE TABLE events(mapping_revision INTEGER PRIMARY KEY AUTOINCREMENT,
                    mapping_id TEXT NOT NULL,state TEXT NOT NULL,payload TEXT NOT NULL);
                CREATE INDEX mapping_history ON events(mapping_id,mapping_revision);
            """)
            db.execute("INSERT INTO metadata VALUES(?)",(str(uuid.uuid4()),))
            db.commit()
        finally:
            db.close()
        return MappingLedger(path)

    @contextmanager
    def write(self):
        _secure_file(self.path)
        parent=self.path.parent.stat()
        if parent.st_uid!=os.getuid() or parent.st_mode&0o077:
            raise CorpusError("insecure_mapping_directory",503)
        db=sqlite3.connect(self.path,timeout=5)
        db.row_factory=sqlite3.Row
        try:
            db.execute("BEGIN IMMEDIATE")
            yield db
            db.commit()
        except BaseException:
            db.rollback()
            raise
        finally:
            db.close()

    @contextmanager
    def read(self):
        _secure_file(self.path)
        with open_readonly(self.path) as db:
            db.execute("BEGIN")
            yield db

    @staticmethod
    def _decode(row):
        if row is None:
            return None
        value=json.loads(row["payload"])
        value["mapping_revision"]=row["mapping_revision"]
        return value

    def _latest(self,db,mapping_id):
        return self._decode(db.execute(
            "SELECT mapping_revision,payload FROM events WHERE mapping_id=? ORDER BY mapping_revision DESC LIMIT 1",
            (mapping_id,)).fetchone())

    def _append(self,db,record,state,operator,previous=None):
        value={k:v for k,v in record.items() if k not in
               ("mapping_revision","review_state","review_provenance","previous_revision")}
        value.update(review_state=state,review_provenance=operator,previous_revision=previous)
        cursor=db.execute("INSERT INTO events(mapping_id,state,payload) VALUES(?,?,?)",
                          (value["mapping_id"],state,canonical_json(value).decode()))
        value["mapping_revision"]=cursor.lastrowid
        return value

    def propose(self,record,operator):
        value=_record(record)
        operator=_operator(operator)
        value["mapping_id"]=str(uuid.uuid4())
        with self.write() as db:
            predecessor=value["supersedes"]
            if predecessor:
                old=self._latest(db,predecessor["mapping_id"])
                if (not old or old["review_state"]!="approved" or
                    old["mapping_revision"]!=predecessor["mapping_revision"]):
                    raise CorpusError("mapping_predecessor_changed",409)
            return self._append(db,value,"proposed",operator)

    def review(self,mapping_id,expected_revision,state,operator,verify=None):
        mapping_id=_text(mapping_id,"mapping_id")
        expected_revision=integer(expected_revision,"mapping_revision",1)
        operator=_operator(operator)
        with self.write() as db:
            value=self._latest(db,mapping_id)
            if value is None or value["mapping_revision"]!=expected_revision:
                raise CorpusError("mapping_revision_conflict",409)
            current=value["review_state"]
            if not ((current=="proposed" and state in ("approved","rejected")) or
                    (current=="approved" and state=="superseded")):
                raise CorpusError("invalid_mapping_review_transition",409)
            if state=="approved":
                if verify is None:
                    raise CorpusError("mapping_taxonomy_verification_required",409)
                verify(value)
                predecessor=value["supersedes"]
                old=None
                if predecessor:
                    old=self._latest(db,predecessor["mapping_id"])
                    if (not old or old["review_state"]!="approved" or
                        old["mapping_revision"]!=predecessor["mapping_revision"]):
                        raise CorpusError("mapping_predecessor_changed",409)
                # Conflicting exact equivalence requires explicit adjudication;
                # narrower/broader/related mappings may be many-to-many.
                if value["relation"]=="exact":
                    rows=db.execute("""SELECT e.mapping_revision,e.payload FROM events e
                        JOIN (SELECT mapping_id,MAX(mapping_revision) AS revision FROM events GROUP BY mapping_id) latest
                        ON latest.revision=e.mapping_revision WHERE e.state='approved'""")
                    for row in rows:
                        other=self._decode(row)
                        if old and other["mapping_id"]==old["mapping_id"]:
                            continue
                        if (other["relation"]=="exact" and
                            other["nexus_taxonomy_revision"]==value["nexus_taxonomy_revision"] and
                            other["astra_taxonomy_revision"]==value["astra_taxonomy_revision"] and
                            ((other["nexus_kind"],other["nexus_id"])==(value["nexus_kind"],value["nexus_id"]) or
                             (other["astra_kind"],other["astra_id"])==(value["astra_kind"],value["astra_id"]))):
                            raise CorpusError("mapping_exact_conflict_review_required",409)
                if old:
                    self._append(db,old,"superseded",operator,old["mapping_revision"])
            return self._append(db,value,state,operator,expected_revision)

    @staticmethod
    def _head(db):
        row=db.execute("SELECT ledger_id FROM metadata").fetchone()
        if not row:
            raise CorpusError("mapping_store_invalid",503)
        return row[0],db.execute("SELECT COALESCE(MAX(mapping_revision),0) FROM events").fetchone()[0]

    def head(self):
        with self.read() as db:
            return self._head(db)

    def page(self,ledger_id,after,upper,limit):
        with self.read() as db:
            found,head=self._head(db)
            if found!=ledger_id or upper>head or after>upper:
                raise CorpusError("mapping_revision_unavailable",409)
            rows=db.execute("""SELECT mapping_revision,payload FROM events
                WHERE mapping_revision>? AND mapping_revision<=? ORDER BY mapping_revision LIMIT ?""",
                (after,upper,limit+1)).fetchall()
            return dict(ledger_id=found,mapping_revision=upper,
                        items=[self._decode(row) for row in rows[:limit]],
                        more=len(rows)>limit)

def verify_taxonomies(record,config):
    # Both canonical populations must actually exist on the trusted host.
    # An unverified proposal is allowed, but never promoted to approved.
    config=publication_config(config)
    fusion=(config.get("knowledge") or {}).get("fusion")
    with open_readonly(fusion) as db:
        if record["nexus_kind"]=="tag":
            row=db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()
            actual=str(row[0]) if row else None
        else:
            # The native tag counter does not revision character/series/
            # creator/etc rows. Pin the actual knowledge publication instead.
            actual=Knowledge(config.get("knowledge")).revision()
        if actual!=record["nexus_taxonomy_revision"]:
            raise CorpusError("nexus_taxonomy_revision_changed",409)
        if record["nexus_id"] is not None:
            table,column=NEXUS_TABLES[record["nexus_kind"]]
            if not db.execute("SELECT 1 FROM "+table+" WHERE "+column+"=?",
                              (record["nexus_id"],)).fetchone():
                raise CorpusError("nexus_canonical_id_unavailable",409)
    manifest_path=config.get("astra_taxonomy_manifest")
    if not manifest_path:
        raise CorpusError("astra_taxonomy_manifest_unavailable",503)
    try:
        manifest=json.loads(private_file(manifest_path,MAX_MANIFEST))
    except (ValueError,TypeError):
        raise CorpusError("astra_taxonomy_manifest_invalid",503) from None
    if (not isinstance(manifest,dict) or manifest.get("namespace")!=NAMESPACE_ASTRA or
        _revision(manifest.get("revision"))!=record["astra_taxonomy_revision"] or
        not isinstance(manifest.get("concepts"),list)):
        raise CorpusError("astra_taxonomy_revision_changed",409)
    if record["astra_id"] is not None:
        count=sum(1 for c in manifest["concepts"] if isinstance(c,dict) and
                  c.get("id")==record["astra_id"] and c.get("kind")==record["astra_kind"])
        if count!=1:
            raise CorpusError("astra_canonical_id_unavailable",409)

def main():
    parser=argparse.ArgumentParser(description="Trusted-host Nexus semantic mapping review")
    parser.add_argument("--config",required=True)
    parser.add_argument("command",choices=["init","propose","review"])
    parser.add_argument("--request-file")
    args=parser.parse_args()
    try:
        config=json.loads(private_file(args.config))
        ledger=MappingLedger(config.get("mapping_store"))
        if args.command=="init":
            MappingLedger.initialize(ledger.path)
            result={"initialized":True}
        else:
            if not args.request_file:
                raise CorpusError("mapping_request_required")
            request=json.loads(private_file(args.request_file,64*1024))
            if args.command=="propose":
                result=ledger.propose(request["record"],request["review_provenance"])
            else:
                result=ledger.review(request["mapping_id"],request["expected_revision"],
                    request["review_state"],request["review_provenance"],
                    verify=lambda record:verify_taxonomies(record,config))
        print(json.dumps(result,ensure_ascii=False))
    except (CorpusError,KeyError,ValueError,TypeError,OSError,sqlite3.Error) as error:
        print(json.dumps({"error":error.code if isinstance(error,CorpusError) else "mapping_operation_failed"}),
              file=__import__("sys").stderr)
        raise SystemExit(2)

if __name__=="__main__":
    main()
