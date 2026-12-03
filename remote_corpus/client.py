"""Nexus training-side original reader. Stdlib-only, no Android/SAF dependency.

Only requested ranges are held in memory. Optional selected-file materialization
uses verified, private, durable checkpoints; it never mirrors a corpus.
"""
import argparse
import contextlib
import fcntl
import hashlib
import http.client
import json
import os
import re
import ssl
import stat
import tempfile
import time
from pathlib import Path
from urllib.parse import urlsplit
from .provider import (CorpusError, MAX_RANGE, SHA256, MD5, integer,
                       checked_scope, private_file, canonical_json, retry_seconds)

MAX_JSON=16*1024*1024

class Client:
    def __init__(self, base, token_file, ca_file=None, retry_budget=120,
                 clock=time.monotonic, sleep=time.sleep):
        parsed=urlsplit(base)
        if (parsed.scheme!="https" or not parsed.hostname or parsed.username or
                parsed.password or parsed.path not in ("","/") or
                parsed.query or parsed.fragment):
            raise CorpusError("trusted_https_origin_required")
        self.base=base.rstrip("/")
        self.host,self.port=parsed.hostname,parsed.port or 443
        self.token_file=token_file
        self.tls=ssl.create_default_context(cafile=ca_file)
        self.tls.minimum_version=ssl.TLSVersion.TLSv1_2
        self.retry_budget=max(0,min(3600,int(retry_budget)))
        self.clock,self.sleep=clock,sleep

    def _once(self, route, body, raw_limit):
        # No redirect following, no inherited proxies, no secret in a URL.
        token=private_file(self.token_file,512).decode("ascii").strip()
        if not re.fullmatch(r"[!-~]{32,256}",token):
            raise CorpusError("client_token_invalid",401)
        conn=http.client.HTTPSConnection(self.host,self.port,timeout=60,context=self.tls)
        try:
            payload=canonical_json(body)
            conn.request("POST",route,body=payload,headers={
                "Authorization":"Bearer "+token,
                "Content-Type":"application/json","Accept-Encoding":"identity",
                "Connection":"close"})
            response=conn.getresponse()
            headers={k.lower():v for k,v in response.getheaders()}
            max_size=raw_limit if response.status==206 else MAX_JSON
            if headers.get("content-encoding","identity").lower()!="identity":
                raise CorpusError("gateway_encoded_response",502)
            data=response.read(max_size+1)
            if len(data)>max_size:
                raise CorpusError("gateway_response_limit",502)
            if response.status in (200,206):
                return response.status,headers,data
            try:
                error=json.loads(data)
            except (ValueError,TypeError):
                error={}
            if not isinstance(error,dict):
                error={}
            code=error.get("error")
            # Only bounded machine-readable error identifiers are exposed.
            if not isinstance(code,str) or not re.fullmatch(r"[a-z0-9_]{1,100}",code):
                code="gateway_http_error"
            delay=retry_seconds(headers.get("retry-after"))
            if delay is None and type(error.get("retry_after_seconds")) is int:
                delay=max(1,error["retry_after_seconds"])
            raise CorpusError(code,response.status,delay)
        except ssl.SSLError:
            raise CorpusError("gateway_tls_failed",403) from None
        except (OSError,http.client.HTTPException):
            raise CorpusError("gateway_network_error",503) from None
        finally:
            conn.close()

    def request(self, route, body, raw_limit=MAX_RANGE):
        deadline=self.clock()+self.retry_budget
        attempt=0
        while True:
            try:
                return self._once(route,body,raw_limit)
            except CorpusError as error:
                # Do not retry denied, revoked, missing, changed identities,
                # malformed ranges or integrity errors.
                if error.status not in (429,503) and error.code not in (
                        "provider_network_error","original_incomplete"):
                    raise
                delay=max(error.retry_after or 0,min(60,2**min(attempt,6)))
                if error.status==429 and error.retry_after is None:
                    delay=max(30,delay)
                error.retry_after=delay
                if self.clock()+delay>deadline or attempt>=8:
                    raise
                self.sleep(delay)
                attempt+=1

    def json(self, route, body):
        status,_,data=self.request(route,body)
        if status!=200:
            raise CorpusError("unexpected_gateway_response",502)
        try:
            value=json.loads(data)
            if not isinstance(value,dict):
                raise ValueError()
            return value
        except (ValueError,TypeError):
            raise CorpusError("gateway_metadata_invalid",502) from None

    def scopes(self):
        return self.json("/v1/scopes",{})

    def list_page(self, account, root, cursor=None, **options):
        request=dict(account=account,root=root,**options)
        if cursor is not None:
            request["cursor"]=cursor
        return self.json("/v1/list",request)

    def population(self,account,root,cursor=None,**options):
        request=dict(account=account,root=root,**options)
        if cursor is not None:
            request["cursor"]=cursor
        return self.json("/v1/population",request)

    def population_changes(self,account,root,from_knowledge_revision,cursor=None,**options):
        request=dict(account=account,root=root,from_knowledge_revision=from_knowledge_revision,**options)
        if cursor is not None:
            request["cursor"]=cursor
        return self.json("/v1/population/changes",request)

    def resolve(self,account,root,asset_id,cursor=None):
        request=dict(account=account,root=root,asset_id=asset_id)
        if cursor is not None:
            request["cursor"]=cursor
        return self.json("/v1/resolve",request)

    def concepts(self,kind,cursor=None,**options):
        request=dict(kind=kind,**options)
        if cursor is not None: request["cursor"]=cursor
        return self.json("/v1/taxonomy/concepts",request)

    def concept_changes(self,kind,from_knowledge_revision,cursor=None,**options):
        request=dict(kind=kind,from_knowledge_revision=from_knowledge_revision,**options)
        if cursor is not None: request["cursor"]=cursor
        return self.json("/v1/taxonomy/concepts/changes",request)

    def features(self,asset,cursor=None,**options):
        identity=asset_identity(asset)
        request={k:identity[k] for k in ("account","asset_id","revision")}
        request.update(options)
        if cursor is not None: request["cursor"]=cursor
        return self.json("/v1/features",request)

    def relations(self,asset,kind="duplicate",cursor=None,**options):
        identity=asset_identity(asset)
        request={k:identity[k] for k in ("account","asset_id","revision")}
        request.update(kind=kind,**options)
        if cursor is not None: request["cursor"]=cursor
        return self.json("/v1/relations",request)

    def asset(self, account, asset_id=None, path=None, revision=None):
        request={"account":account}
        for key,value in (("asset_id",asset_id),("path",path),("revision",revision)):
            if value is not None:
                request[key]=value
        return self.json("/v1/asset",request)

    def range(self, asset, offset, length):
        identity=asset_identity(asset)
        offset=integer(offset,"offset")
        length=integer(length,"length",1)
        if length>MAX_RANGE or offset+length>identity["size_bytes"]:
            raise CorpusError("range_not_satisfiable",416)
        body={k:identity[k] for k in ("account","asset_id","revision")}
        # A manifest's current path hint works even for an unindexed object.
        if asset.get("path") is not None:
            body["path"]=asset["path"]
        body.update(offset=offset,length=length)
        status,headers,data=self.request("/v1/original",body,raw_limit=length)
        expected=f"bytes {offset}-{offset+length-1}/{identity['size_bytes']}"
        if (status!=206 or headers.get("content-range")!=expected or
                headers.get("etag")!='"'+identity["revision"]+'"' or
                headers.get("content-type","").split(";")[0]!="application/octet-stream" or
                headers.get("content-length")!=str(length) or len(data)!=length or
                headers.get("x-nexus-chunk-sha256")!=hashlib.sha256(data).hexdigest()):
            raise CorpusError("gateway_range_integrity_failed",502)
        return data

    def iter_original(self, asset, offset=0, chunk_size=MAX_RANGE):
        """Bounded original stream; caller controls consumption/cancellation.
        The final whole-file checksum is independently verified by retrieve().
        """
        identity=asset_identity(asset)
        offset=integer(offset,"offset")
        chunk_size=integer(chunk_size,"chunk_size",1)
        if chunk_size>MAX_RANGE or offset>identity["size_bytes"]:
            raise CorpusError("range_not_satisfiable",416)
        while offset<identity["size_bytes"]:
            length=min(chunk_size,identity["size_bytes"]-offset)
            data=self.range(asset,offset,length)
            yield data
            offset+=len(data)

def asset_identity(asset):
    if not isinstance(asset,dict) or asset.get("folder"):
        raise CorpusError("invalid_original_identity")
    scope=checked_scope(asset.get("account"))
    object_id=integer(asset.get("object_id"),"object_id",1)
    if (asset.get("asset_id")!="terabox:"+scope+":"+str(object_id) or
            not isinstance(asset.get("revision"),str) or
            not SHA256.fullmatch(asset["revision"])):
        raise CorpusError("invalid_original_identity")
    result={k:asset[k] for k in ("account","asset_id","revision")}
    result["size_bytes"]=integer(asset.get("size_bytes"),"size_bytes",1)
    for name,pattern in (("provider_md5",MD5),("sha256",SHA256)):
        value=asset.get(name)
        if value is not None and (not isinstance(value,str) or not pattern.fullmatch(value)):
            raise CorpusError("invalid_original_checksum")
        result[name]=value
    # An unverified claimed SHA-256 is not promoted to a provider proof.
    if result["sha256"] and asset.get("verification")!="existing_verified_remote_sha256":
        raise CorpusError("unverified_sha256")
    return result

def _safe_fd(path, flags):
    fd=os.open(path,flags|getattr(os,"O_NOFOLLOW",0)|getattr(os,"O_NONBLOCK",0),0o600)
    info=os.fstat(fd)
    if (not stat.S_ISREG(info.st_mode) or info.st_uid!=os.getuid() or
            info.st_mode&0o077 or info.st_nlink!=1):
        os.close(fd)
        raise CorpusError("unsafe_resume_file")
    return fd

def _sync_directory(path):
    fd=os.open(path,os.O_RDONLY|getattr(os,"O_DIRECTORY",0))
    try:
        os.fsync(fd)
    finally:
        os.close(fd)

def _checkpoint(path, value):
    fd,tmp=tempfile.mkstemp(prefix=".nexus-checkpoint-",dir=path.parent)
    try:
        with os.fdopen(fd,"wb") as file:
            file.write(canonical_json(value));file.flush();os.fsync(file.fileno())
        os.replace(tmp,path)
        _sync_directory(path.parent)
    finally:
        if os.path.exists(tmp):
            os.unlink(tmp)

def retrieve(client, asset, target, chunk_size=MAX_RANGE):
    """Retrieve ONE selected original. No overwrite of an existing result.
    Resume only from matching asset/revision and locally verified prefix.
    Private checkpoint contains no bearer/provider token or signed source URL.
    """
    identity=asset_identity(asset)
    chunk_size=integer(chunk_size,"chunk_size",1)
    if chunk_size>MAX_RANGE:
        raise CorpusError("invalid_chunk_size")
    target=Path(target).absolute()
    part=target.with_name(target.name+".nexus-part")
    state_path=target.with_name(target.name+".nexus-resume.json")
    lock_path=target.with_name(target.name+".nexus-lock")
    lock=_safe_fd(lock_path,os.O_RDWR|os.O_CREAT)
    try:
        try:
            fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        except BlockingIOError:
            raise CorpusError("selected_original_already_active",409) from None
        if os.path.lexists(target):
            raise CorpusError("destination_exists",409)
        exists=os.path.lexists(state_path)
        if exists:
            try:
                state=json.loads(private_file(state_path))
            except (ValueError,TypeError):
                raise CorpusError("resume_checkpoint_invalid",409) from None
            if not isinstance(state,dict) or state.get("identity")!=identity:
                raise CorpusError("resume_identity_changed",409)
            offset=integer(state.get("offset"),"offset")
            if offset>identity["size_bytes"]:
                raise CorpusError("resume_checkpoint_invalid",409)
            delay=max(0,state.get("retry_not_before",0)-time.time())
            if delay>0:
                raise CorpusError("resume_waiting_for_provider",429,int(delay)+1)
            fd=_safe_fd(part,os.O_RDWR)
        else:
            if os.path.lexists(part):
                raise CorpusError("unowned_partial_preserved",409)
            fd=_safe_fd(part,os.O_RDWR|os.O_CREAT|os.O_EXCL)
            offset=0
            state=dict(identity=identity,offset=0,prefix_sha256=hashlib.sha256(b"").hexdigest(),
                       retry_not_before=0)
        sha=hashlib.sha256()
        md5=hashlib.md5(usedforsecurity=False)
        with os.fdopen(fd,"r+b") as output:
            remaining=offset
            while remaining:
                data=output.read(min(1024*1024,remaining))
                if not data:
                    raise CorpusError("resume_prefix_missing",409)
                sha.update(data);md5.update(data);remaining-=len(data)
            if sha.hexdigest()!=state.get("prefix_sha256"):
                raise CorpusError("resume_prefix_integrity_failed",409)
            # Bytes written before a crash but not durably checkpointed are
            # re-read from the source; never count them as completed.
            output.truncate(offset);output.flush();os.fsync(output.fileno())
            _checkpoint(state_path,state)
            while offset<identity["size_bytes"]:
                length=min(chunk_size,identity["size_bytes"]-offset)
                try:
                    data=client.range(asset,offset,length)
                except CorpusError as error:
                    if error.status==429 or error.retry_after is not None:
                        state["retry_not_before"]=time.time()+max(1,error.retry_after or 30)
                        _checkpoint(state_path,state)
                    raise
                if len(data)!=length:
                    raise CorpusError("original_incomplete",502)
                output.write(data);output.flush();os.fsync(output.fileno())
                sha.update(data);md5.update(data);offset+=len(data)
                state.update(offset=offset,prefix_sha256=sha.hexdigest(),retry_not_before=0)
                _checkpoint(state_path,state)
        if ((identity["provider_md5"] and md5.hexdigest()!=identity["provider_md5"]) or
                (identity["sha256"] and sha.hexdigest()!=identity["sha256"])):
            raise CorpusError("original_integrity_mismatch",502)
        # Atomic no-overwrite publication; leave a completed partial intact
        # on any failure rather than deleting an owner's existing file.
        os.link(part,target,follow_symlinks=False)
        _sync_directory(target.parent)
        part.unlink();state_path.unlink()
        _sync_directory(target.parent)
        return dict(asset_id=identity["asset_id"],revision=identity["revision"],
                    bytes=offset,sha256=sha.hexdigest(),md5=md5.hexdigest(),
                    provider_checksum_verified=identity["provider_md5"] is not None,
                    registry_sha256_verified=identity["sha256"] is not None)
    finally:
        os.close(lock)

def main():
    parser=argparse.ArgumentParser(description="Authorized Nexus original corpus client")
    parser.add_argument("--origin",required=True)
    parser.add_argument("--token-file",required=True)
    parser.add_argument("--ca-file")
    sub=parser.add_subparsers(dest="command",required=True)
    sub.add_parser("scopes")
    listing=sub.add_parser("page")
    listing.add_argument("--account",required=True)
    listing.add_argument("--root",required=True)
    listing.add_argument("--cursor-file")
    listing.add_argument("--media",choices=["all","image","video"],default="all")
    get=sub.add_parser("get")
    get.add_argument("--manifest-file",required=True,help="One selected asset record, private JSON")
    get.add_argument("--output",required=True)
    args=parser.parse_args()
    client=Client(args.origin,args.token_file,args.ca_file)
    try:
        if args.command=="scopes":
            result=client.scopes()
        elif args.command=="page":
            cursor=None
            if args.cursor_file:
                cursor=private_file(args.cursor_file,128*1024).decode().strip()
            result=client.list_page(args.account,args.root,cursor,media=args.media)
        else:
            asset=json.loads(private_file(args.manifest_file,MAX_JSON))
            result=retrieve(client,asset,args.output)
        print(json.dumps(result,ensure_ascii=False))
    except CorpusError as error:
        print(json.dumps({"error":error.code,"retry_after_seconds":error.retry_after}),
              file=__import__("sys").stderr)
        raise SystemExit(2)
if __name__=="__main__":
    main()
