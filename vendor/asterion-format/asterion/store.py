"""SQLite page container. Snapshots and blocks are immutable, heads use compare-and-swap."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sqlite3
import zlib
from contextlib import contextmanager

APP = 0x41535452
VERSION = 2
CHUNK = 1024 * 1024
MAX_META = 32 * CHUNK
ID = re.compile(r"[A-Za-z][A-Za-z0-9._-]{0,127}\Z")
TYPE = re.compile(r"[a-z][a-z0-9._-]*:[a-z][a-z0-9._-]*\Z")
HASH = re.compile(r"[0-9a-f]{64}\Z")
PROFILES = {"intelligence", "knowledge", "asset", "model"}
SCHEMA = {
    "blocks": "CREATE TABLE blocks(hash TEXT PRIMARY KEY, codec TEXT NOT NULL, size INTEGER NOT NULL, payload BLOB NOT NULL) WITHOUT ROWID",
    "snapshots": "CREATE TABLE snapshots(hash TEXT PRIMARY KEY, manifest BLOB NOT NULL) WITHOUT ROWID",
    "heads": "CREATE TABLE heads(name TEXT PRIMARY KEY, hash TEXT NOT NULL) WITHOUT ROWID",
}

class Fault(ValueError):
    def __init__(self, code, message, **context):
        self.code, self.context = code, context
        super().__init__(message)

def require(condition, code, message, **context):
    if not condition:
        raise Fault(code, message, **context)

def identifier(value):
    require(isinstance(value, str) and ID.fullmatch(value), "E_SCHEMA", f"Invalid identifier {value!r}")
    return value

def valid_hash(value):
    return isinstance(value, str) and HASH.fullmatch(value) is not None

def canonical(value):
    """Same safe-integer / UTF-16 key ordering as the legacy JS oracle."""
    def order(x, depth):
        require(depth <= 96, "E_LIMIT", "Canonical nesting exceeds 96")
        if x is None or type(x) in (str, bool):
            return x
        if type(x) is int:
            require(abs(x) <= 2**53-1, "E_TYPE", "Integer outside portable range")
            return x
        if isinstance(x, list):
            return [order(item, depth+1) for item in x]
        require(isinstance(x, dict) and all(type(k) is str for k in x), "E_TYPE", "Expected canonical JSON")
        return {k: order(x[k], depth+1) for k in sorted(x, key=lambda k:k.encode("utf-16-be","surrogatepass"))}
    return json.dumps(order(value, 0), ensure_ascii=True, separators=(",",":")).encode("ascii")

def parse(raw):
    try:
        value = json.loads(raw)
    except (ValueError, UnicodeError, RecursionError) as error:
        raise Fault("E_ENCODING", "Invalid canonical JSON") from error
    require(canonical(value) == raw, "E_ENCODING", "Noncanonical or duplicate JSON field")
    return value

def digest(data):
    return hashlib.sha256(data).hexdigest()

def validate_object(obj):
    require(isinstance(obj, dict), "E_TYPE", "Expected object")
    identifier(obj.get("id"))
    require(isinstance(obj.get("type"), str) and TYPE.fullmatch(obj["type"]), "E_TYPE", "Invalid object type")
    require("value" in obj and isinstance(obj.get("refs"), list), "E_TYPE", "Missing value or relations")
    for ref in obj["refs"]:
        require(isinstance(ref,dict) and isinstance(ref.get("target"),str), "E_TYPE", "Invalid relation")
        parts = ref["target"].split("/")
        require(len(parts)==2 and all(ID.fullmatch(x) for x in parts), "E_TYPE", "Invalid relation address")
        identifier(ref.get("relation"))
        require(isinstance(ref.get("type"),str) and TYPE.fullmatch(ref["type"]), "E_TYPE", "Invalid relation type")

def validate_manifest(m):
    require(isinstance(m,dict) and m.get("version")==2 and m.get("profile") in PROFILES, "E_VERSION", "Unsupported manifest")
    identifier(m.get("id"))
    for field in ("objects","resources","dependencies","embedded","metadata"):
        require(isinstance(m.get(field),dict), "E_SCHEMA", f"Missing map {field}")
    for field in ("objects","dependencies","embedded"):
        for key, value in m[field].items():
            identifier(key)
            require(valid_hash(value), "E_INDEX", f"Invalid digest in {field}")
    for key, r in m["resources"].items():
        identifier(key)
        require(isinstance(r,dict) and type(r.get("size")) is int and r["size"]>=0 and isinstance(r.get("chunks"),list), "E_INDEX", "Invalid resource")
        require(len(r["chunks"])==(r["size"]+CHUNK-1)//CHUNK and all(map(valid_hash,r["chunks"])), "E_INDEX", "Invalid chunk extent")
    require(m.get("parent") is None or valid_hash(m["parent"]), "E_INDEX", "Invalid parent revision")
    entries=m.get("entrypoints")
    require(isinstance(entries,list) and all(isinstance(e,str) and e in m["objects"] for e in entries) and entries==sorted(set(entries)), "E_SCHEMA", "Invalid entrypoints")

class Package:
    def __init__(self, path, *, create=False, writable=False):
        self.path=Path(path).absolute()
        if create:
            with self.path.open("xb"):
                pass
        mode="rw" if create or writable else "ro"
        self.db=sqlite3.connect(self.path.as_uri()+"?mode="+mode, uri=True, isolation_level=None,timeout=10)
        try:
            self.db.setlimit(sqlite3.SQLITE_LIMIT_LENGTH, MAX_META+CHUNK)
            self.db.execute("PRAGMA trusted_schema=OFF")
            self.db.execute("PRAGMA mmap_size=67108864")
            if create:
                with self.transaction():
                    self.db.execute(f"PRAGMA application_id={APP}")
                    self.db.execute(f"PRAGMA user_version={VERSION}")
                    for sql in SCHEMA.values():
                        self.db.execute(sql)
            require(self.db.execute("PRAGMA application_id").fetchone()==(APP,) and self.db.execute("PRAGMA user_version").fetchone()==(VERSION,), "E_HEADER", "Unsupported SQLite application or version")
            schema=dict(self.db.execute("SELECT name,sql FROM sqlite_master"))
            require(schema==SCHEMA, "E_SCHEMA", "Unrecognized container schema")
            if mode=="ro":
                self.db.execute("PRAGMA query_only=ON")
        except BaseException:
            self.close()
            if create:
                self.path.unlink(missing_ok=True)
            raise

    def close(self):
        self.db.close()

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    @contextmanager
    def transaction(self):
        self.db.execute("BEGIN IMMEDIATE")
        try:
            yield
            self.db.commit()
        except BaseException:
            self.db.rollback()
            raise

    def head(self, branch="main"):
        row=self.db.execute("SELECT hash FROM heads WHERE name=?", (identifier(branch),)).fetchone()
        return row[0] if row else None

    def manifest(self, revision=None):
        rev=revision if revision is not None else self.head()
        row=self.db.execute("SELECT manifest FROM snapshots WHERE hash=?", (rev,)).fetchone()
        require(row is not None, "E_DEP", "Missing snapshot", revision=rev)
        require(digest(row[0])==rev, "E_INTEGRITY", "Manifest digest mismatch")
        value=parse(row[0])
        validate_manifest(value)
        return value

    def _block(self, data, compress=False):
        key=digest(data)
        encoded=zlib.compress(data,6) if compress else data
        use=compress and len(encoded)<len(data)
        self.db.execute("INSERT OR IGNORE INTO blocks VALUES(?,?,?,?)",(key,"zlib" if use else "raw",len(data),encoded if use else data))
        return key

    def block(self, key, *, limit=MAX_META):
        row=self.db.execute("SELECT codec,size,length(payload) FROM blocks WHERE hash=?", (key,)).fetchone()
        require(row is not None,"E_DEP","Missing block",hash=key)
        codec,size,length=row
        require(type(size) is int and 0<=size<=limit and 0<=length<=limit, "E_LIMIT","Block exceeds read budget")
        data=self.db.execute("SELECT payload FROM blocks WHERE hash=?", (key,)).fetchone()[0]
        if codec=="zlib":
            decoder=zlib.decompressobj()
            try:
                data=decoder.decompress(data,size+1)
            except zlib.error as error:
                raise Fault("E_INTEGRITY","Invalid compressed block") from error
            require(decoder.eof and not decoder.unused_data,"E_INTEGRITY","Invalid compressed extent")
        else:
            require(codec=="raw","E_COMPONENT","Unsupported block codec")
        require(len(data)==size and digest(data)==key,"E_INTEGRITY","Block digest/length mismatch")
        return data

    def object(self, name, revision=None):
        m=self.manifest(revision)
        key=m["objects"].get(name)
        require(key is not None,"E_DEFINITION","Undefined object",object=name)
        obj=parse(self.block(key))
        validate_object(obj)
        require(obj["id"]==name,"E_INTEGRITY","Object index identity mismatch")
        return obj

    def stream(self, name, revision=None, start=0, stop=None):
        r=self.manifest(revision)["resources"].get(name)
        require(r is not None, "E_DEP","Resource unavailable",resource=name)
        size=r["size"]
        stop=size if stop is None else stop
        require(type(start) is int and type(stop) is int and 0<=start<=stop<=size,"E_RANGE","Invalid half-open range")
        if start==stop:
            return
        for i in range(start//CHUNK, (stop+CHUNK-1)//CHUNK):
            data=self.block(r["chunks"][i],limit=CHUNK)
            offset=i*CHUNK
            require(len(data)==min(CHUNK,size-offset),"E_INTEGRITY","Resource chunk length mismatch")
            yield data[max(0,start-offset):min(len(data),stop-offset)]

    def _resource(self, source, compress):
        stream=io.BytesIO(source) if isinstance(source,bytes) else source
        chunks=[]
        size=0
        while True:
            data=bytearray()
            while len(data)<CHUNK:
                piece=stream.read(CHUNK-len(data))
                if not piece:
                    break
                data.extend(piece)
            if not data:
                break
            chunks.append(self._block(data,compress))
            size+=len(data)
        return {"size":size,"chunks":chunks}

    def _embed(self, source, revision, visited):
        if revision in visited:
            return
        visited.add(revision)
        m=source.manifest(revision)
        for key in m["objects"].values():
            self._block(source.block(key))
        for r in m["resources"].values():
            for key in set(r["chunks"]):
                self._block(source.block(key,limit=CHUNK),True)
        for key in m["embedded"].values():
            self._embed(source,key,visited)
        if m["parent"]:
            self._embed(source,m["parent"],visited)
        self.db.execute("INSERT OR IGNORE INTO snapshots VALUES(?,?)",(revision,canonical(m)))

    def commit(self, *, expected, branch="main", package_id=None, profile=None, objects=(), resources=None,
               embedded=(), dependencies=None, entrypoints=None, metadata=None, compress=True, reason="edit"):
        """Delta transaction. Unmentioned fields and unknown namespaces survive a revision."""
        with self.transaction():
            require(self.head(branch)==expected,"E_CONFLICT","Branch changed",branch=branch)
            if expected is None:
                m={"version":2,"id":identifier(package_id),"profile":profile,"objects":{},"resources":{},
                   "embedded":{},"dependencies":{},"entrypoints":[],"metadata":{}}
            else:
                m=self.manifest(expected)
                require(package_id in (None,m["id"]) and profile in (None,m["profile"]), "E_AUTHORITY","Cannot change package identity")
            m.update(parent=expected,reason=reason)
            seen=set()
            for obj in objects:
                validate_object(obj)
                name=obj["id"]
                require(name not in seen,"E_COLLISION","Duplicate object in revision")
                seen.add(name)
                raw=canonical(obj)
                require(len(raw)<=MAX_META,"E_LIMIT","Object exceeds allocated metadata budget")
                m["objects"][name]=self._block(raw)
            for name,src in (resources or {}).items():
                m["resources"][identifier(name)]=self._resource(src,compress)
            for source,rev in embedded:
                child=source.manifest(rev)
                name=child["id"]
                require(name!=m["id"],"E_DEP","Self embedding")
                self._embed(source,rev,set())
                m["embedded"][name]=rev
            if dependencies is not None:
                m["dependencies"]=dict(dependencies)
            if entrypoints is not None:
                m["entrypoints"]=sorted(entrypoints)
            if metadata is not None:
                m["metadata"]=metadata
            validate_manifest(m)
            raw=canonical(m)
            require(len(raw)<=MAX_META,"E_LIMIT","Manifest exceeds allocated metadata budget")
            rev=digest(raw)
            self.db.execute("INSERT OR IGNORE INTO snapshots VALUES(?,?)",(rev,raw))
            self.db.execute("INSERT OR REPLACE INTO heads VALUES(?,?)",(identifier(branch),rev))
        return rev

    def branch(self, name, revision):
        with self.transaction():
            self.manifest(revision)
            require(self.head(name) is None,"E_CONFLICT","Branch already exists")
            self.db.execute("INSERT INTO heads VALUES(?,?)",(identifier(name),revision))

    def restore(self, branch, expected, target):
        with self.transaction():
            require(self.head(branch)==expected,"E_CONFLICT","Branch changed")
            cursor=expected
            while cursor and cursor!=target:
                cursor=self.manifest(cursor)["parent"]
            require(target and cursor==target,"E_AUTHORITY","Rollback target must be an ancestor")
            self.db.execute("UPDATE heads SET hash=? WHERE name=?",(target,identifier(branch)))

    def verify(self, revision=None):
        pending=[revision or self.head()]
        seen=set()
        while pending:
            rev=pending.pop()
            if rev in seen:
                continue
            seen.add(rev)
            m=self.manifest(rev)
            for name in m["objects"]:
                self.object(name,rev)
            for name in m["resources"]:
                for _ in self.stream(name,rev):
                    pass
            for name,child in m["embedded"].items():
                require(self.manifest(child)["id"]==name,"E_INTEGRITY","Embedded package identity mismatch")
                pending.append(child)
            if m["parent"]:
                require(self.manifest(m["parent"])["id"]==m["id"],"E_INTEGRITY","Revision lineage mismatch")
                pending.append(m["parent"])
        return len(seen)

    def export_embedded(self, name, destination, revision=None):
        """Rehydrate a nested logical package as a standalone interchange file."""
        parent=self.manifest(revision)
        key=parent["embedded"].get(name)
        require(key is not None,"E_DEP","No such embedded package")
        require(self.manifest(key)["id"]==name,"E_INTEGRITY","Embedded namespace mismatch")
        with Package(destination,create=True) as out:
            try:
                with out.transaction():
                    out._embed(self,key,set())
                    out.db.execute("INSERT INTO heads VALUES(?,?)",("main",key))
                out.verify()
            except BaseException:
                out.close()
                Path(destination).unlink(missing_ok=True)
                raise
        return key
