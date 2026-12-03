"""Trusted-host publication of already available existing Nexus SQLite stores.

No network, phone connection, credential retrieval, media transfer, or new
recognition index. Snapshot copies remain in the explicitly configured private
directory on the authorized host. Readers use an atomically replaced pointer;
grant configuration is never modified by knowledge publication.
"""
import argparse
import contextlib
import fcntl
import hashlib
import json
import os
import shutil
import sqlite3
import stat
import tempfile
import time
from pathlib import Path
from .client import _safe_fd, _checkpoint, _sync_directory
from .knowledge import Knowledge, open_readonly
from .provider import CorpusError, canonical_json, digest, integer, private_file

KINDS=("catalogue","registry","fusion")
MAX_POINTER=256*1024

def _private_directory(path):
    if not path:
        raise CorpusError("publication_directory_required")
    path=Path(path).absolute()
    info=path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid!=os.getuid() or info.st_mode&0o077:
        raise CorpusError("insecure_publication_directory",503)
    return path

def _pointer(path):
    try:
        value=json.loads(private_file(path,MAX_POINTER))
    except (ValueError,TypeError):
        raise CorpusError("knowledge_publication_invalid",503) from None
    if (not isinstance(value,dict) or value.get("publication_version")!=1 or
            not isinstance(value.get("knowledge"),dict) or
            not isinstance(value.get("previous_knowledge"),list) or
            len(value["previous_knowledge"])>32 or
            any(not isinstance(c,dict) for c in value["previous_knowledge"])):
        raise CorpusError("knowledge_publication_invalid",503)
    return value

def publication_config(config):
    """Use one pointer read for the whole request. Direct original access
    remains available if knowledge publication is absent or unavailable."""
    if not config.get("knowledge_publication_file"):
        return config
    result=dict(config)
    try:
        value=_pointer(config["knowledge_publication_file"])
    except (CorpusError,OSError):
        result["knowledge"]={}
        result["previous_knowledge"]=[]
    else:
        result["knowledge"]=value["knowledge"]
        result["previous_knowledge"]=value["previous_knowledge"]
    return result

def _fingerprint(path):
    values=[]
    for suffix in ("","-wal"):
        candidate=Path(str(path)+suffix)
        try:
            s=candidate.lstat()
        except FileNotFoundError:
            if suffix:
                continue
            raise CorpusError("knowledge_source_unavailable",503) from None
        if not stat.S_ISREG(s.st_mode) or s.st_uid!=os.getuid() or s.st_mode&0o077:
            raise CorpusError("insecure_knowledge_source",503)
        values.append((suffix,s.st_dev,s.st_ino,s.st_size,s.st_mtime_ns,s.st_ctime_ns))
    return values

def _file_receipt(path):
    fd=_safe_fd(path,os.O_RDONLY)
    sha=hashlib.sha256()
    size=0
    with os.fdopen(fd,"rb") as source:
        while True:
            data=source.read(1024*1024)
            if not data:
                break
            sha.update(data);size+=len(data)
    return dict(sha256=sha.hexdigest(),bytes=size)

def publish(config,timeout_seconds=600):
    """Capture a quiescent, already consistent source set. Refuse publication
    if any source changes during backup. No claim of atomic cross-database
    transactions beyond the supplied source set's consistency requirement.
    """
    sources=config.get("source_knowledge")
    if (not isinstance(sources,dict) or not sources or set(sources)-set(KINDS) or
        any(not isinstance(v,str) or not v for v in sources.values())):
        raise CorpusError("knowledge_sources_required")
    directory=_private_directory(config.get("snapshot_directory"))
    pointer=config.get("knowledge_publication_file")
    if not pointer:
        raise CorpusError("knowledge_publication_pointer_required")
    pointer=Path(pointer).absolute()
    _private_directory(pointer.parent)
    if any(pointer==Path(path).absolute() for path in sources.values()):
        raise CorpusError("publication_source_conflict")
    retain=integer(config.get("retain_publications",8),"retain_publications")
    if retain>32:
        raise CorpusError("publication_history_limit")
    timeout=integer(timeout_seconds,"publication_timeout",1)
    if timeout>86400:
        raise CorpusError("publication_timeout_limit")
    deadline=time.monotonic()+timeout
    lock=_safe_fd(pointer.with_name(pointer.name+".publish.lock"),os.O_RDWR|os.O_CREAT)
    staging=None
    try:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            raise CorpusError("publication_already_active",409) from None
        old=_pointer(pointer) if os.path.lexists(pointer) else None
        paths={kind:Path(path).absolute() for kind,path in sources.items()}
        for path in paths.values():
            if path==directory or directory in path.parents:
                raise CorpusError("publication_source_is_snapshot",409)
        before={kind:_fingerprint(path) for kind,path in paths.items()}
        staging=Path(tempfile.mkdtemp(prefix=".nexus-staging-",dir=directory))
        receipts={}
        with contextlib.ExitStack() as stack:
            dbs={}
            versions={}
            # Establish all read snapshots before backing up any database.
            for kind,path in paths.items():
                source=stack.enter_context(open_readonly(path))
                source.execute("BEGIN")
                source.execute("SELECT COUNT(*) FROM sqlite_master").fetchone()
                dbs[kind]=source
                versions[kind]=source.execute("PRAGMA data_version").fetchone()[0]
            for kind,source in dbs.items():
                if time.monotonic()>=deadline:
                    raise CorpusError("knowledge_publication_timeout",503)
                destination=staging/(kind+".db")
                fd=os.open(destination,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
                os.close(fd)
                target=sqlite3.connect(destination)
                def progress(status,remaining,total):
                    if time.monotonic()>=deadline:
                        raise CorpusError("knowledge_publication_timeout",503)
                try:
                    source.backup(target,pages=128,progress=progress,sleep=0.1)
                    target.execute("PRAGMA journal_mode=DELETE").fetchone()
                    target.execute("PRAGMA query_only=ON")
                    target.set_progress_handler(lambda: int(time.monotonic()>=deadline),10000)
                    checked=target.execute("PRAGMA quick_check").fetchall()
                    if checked!=[("ok",)]:
                        raise CorpusError("knowledge_snapshot_integrity_failed",503)
                finally:
                    target.close()
                with destination.open("rb") as file:
                    os.fsync(file.fileno())
                receipts[kind]=_file_receipt(destination)
            # Detect any changes, including WAL activity, while the
            # read transactions were active. Reject rather than publish a
            # mixed generation. Readers must use an already consistent set.
            if any(_fingerprint(paths[kind])!=before[kind] or
                   dbs[kind].execute("PRAGMA data_version").fetchone()[0]!=versions[kind]
                   for kind in paths):
                raise CorpusError("knowledge_sources_changed_retry",409)
        # Revalidate after releasing read transactions. A checkpoint that
        # changed source files is conservatively treated as a retry.
        if any(_fingerprint(paths[kind])!=before[kind] for kind in paths):
            raise CorpusError("knowledge_sources_changed_retry",409)
        snapshot_id=digest(receipts)
        final=directory/snapshot_id
        _sync_directory(staging)
        if os.path.lexists(final):
            _private_directory(final)
            for kind,receipt in receipts.items():
                if _file_receipt(final/(kind+".db"))!=receipt:
                    raise CorpusError("existing_snapshot_integrity_conflict",409)
            shutil.rmtree(staging);staging=None
        else:
            os.rename(staging,final);staging=None
            _sync_directory(directory)
        current=dict(snapshot_id=snapshot_id,**{kind:str(final/(kind+".db")) for kind in paths})
        history=[]
        if old:
            for candidate in [old["knowledge"]]+old["previous_knowledge"]:
                if (candidate.get("snapshot_id")!=snapshot_id and
                    candidate.get("snapshot_id") not in {x.get("snapshot_id") for x in history}):
                    history.append(candidate)
        value=dict(publication_version=1,knowledge=current,previous_knowledge=history[:retain],
                   receipts=receipts,published_at_ms=time.time_ns()//1_000_000)
        # This pointer contains metadata only. Publication never replaces
        # the gateway auth configuration and never deletes old generations.
        _checkpoint(pointer,value)
        return dict(snapshot_id=snapshot_id,knowledge_revision=Knowledge(current).revision(),
                    stores=list(paths),retained_revisions=len(history[:retain]),receipts=receipts)
    finally:
        if staging is not None:
            shutil.rmtree(staging)
        os.close(lock)

def main():
    parser=argparse.ArgumentParser(description="Publish existing private Nexus knowledge snapshots")
    parser.add_argument("--config",required=True)
    parser.add_argument("--timeout-seconds",type=int,default=600)
    args=parser.parse_args()
    try:
        config=json.loads(private_file(args.config))
        print(json.dumps(publish(config,args.timeout_seconds)))
    except (CorpusError,OSError,ValueError,TypeError,sqlite3.Error) as error:
        print(json.dumps({"error":error.code if isinstance(error,CorpusError) else "knowledge_publication_failed"}),
              file=__import__("sys").stderr)
        raise SystemExit(2)

if __name__=="__main__":
    main()
