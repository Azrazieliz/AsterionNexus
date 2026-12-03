"""Read-only, phone-independent counterpart of FgTeraboxClient's existing
list/filemetas/original HTTP read contract. No public shares, upload, download
manager, Android runtime, or third-party credential forwarding.
"""
import hashlib
import http.client
import json
import mimetypes
import os
import re
import socket
import ssl
import stat
import threading
import time
import math
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit, urlencode, urljoin, quote
from pathlib import PurePosixPath

API = "https://www.terabox.com"
PAGE_SIZE = 100
MAX_RANGE = 8 * 1024 * 1024
MAX_METADATA = 5 * 1024 * 1024
SCOPE = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\Z")
SHA256 = re.compile(r"[0-9a-f]{64}\Z")
MD5 = re.compile(r"[0-9a-f]{32}\Z")

class CorpusError(Exception):
    def __init__(self, code, status=400, retry_after=None, provider_errno=None, provider_operation=None):
        super().__init__(code)
        self.code, self.status = code, status
        self.retry_after = retry_after
        self.provider_errno = provider_errno
        self.provider_operation = provider_operation

def retry_seconds(value, now=None):
    """Retry-After can be delay-seconds or an HTTP date."""
    if value is None:
        return None
    try:
        if re.fullmatch(r"[0-9]{1,10}",str(value).strip()):
            return max(1,int(value))
        date=parsedate_to_datetime(str(value))
        if date.tzinfo is None:
            return None
        return max(1,math.ceil(date.timestamp()-(time.time() if now is None else now)))
    except (ValueError,TypeError,OverflowError):
        return None

class ProviderRateGate:
    """One conservative shared admission/cooldown for all Nexus gateway
    TeraBox accounts and CDN destinations. Never rotate accounts/hosts to
    evade a 429. No provider request during a reported cooldown."""
    def __init__(self, spacing=0.35, concurrency=2, clock=time.monotonic,
                 sleep=time.sleep):
        self.spacing=spacing
        self.clock,self.sleep=clock,sleep
        self.lock=threading.Lock()
        self.slots=threading.BoundedSemaphore(concurrency)
        self.next_request=0.0
        self.cooldown=0.0
        self.last_throttle=None
        self.strikes=0

    def _check(self,now):
        if self.cooldown>now:
            raise CorpusError("provider_rate_limited",429,
                              max(1,math.ceil(self.cooldown-now)))

    def acquire(self):
        with self.lock:
            self._check(self.clock())
        if not self.slots.acquire(timeout=5):
            raise CorpusError("provider_concurrency_limit",503,5)
        try:
            while True:
                with self.lock:
                    now=self.clock()
                    self._check(now)
                    wait=self.next_request-now
                    if wait<=0:
                        self.next_request=now+self.spacing
                        return
                self.sleep(min(wait,0.5))
        except BaseException:
            self.slots.release()
            raise

    def release(self):
        self.slots.release()

    def throttle(self,header=None):
        with self.lock:
            now=self.clock()
            if self.last_throttle is None or now-self.last_throttle>900:
                self.strikes=0
            self.strikes+=1
            self.last_throttle=now
            fallback=min(900,30*(2**min(5,self.strikes-1)))
            delay=max(fallback,retry_seconds(header) or 0)
            self.cooldown=max(self.cooldown,now+delay)
            return max(1,math.ceil(self.cooldown-now))

PROVIDER_RATE_GATE=ProviderRateGate()

def canonical_json(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True,
                      separators=(",", ":"), allow_nan=False).encode("utf-8")

def digest(value):
    return hashlib.sha256(canonical_json(value)).hexdigest()

def private_file(path, limit=256*1024):
    # The same-handle owner/ACL validation is platform specific. Never
    # substitute POSIX mode bits for Windows ACLs.
    from .securefs import safe_fd, InsecureFile
    try:
        with os.fdopen(safe_fd(path,os.O_RDONLY),"rb") as f:
            if os.fstat(f.fileno()).st_size>limit:
                raise CorpusError("private_file_too_large",503)
            data=f.read(limit+1)
            if len(data)>limit:
                raise CorpusError("private_file_too_large",503)
            return data
    except InsecureFile:
        raise CorpusError("insecure_private_file",503) from None
    except (OSError,TypeError):
        raise CorpusError("private_file_unavailable",503) from None

def cloud_path(value):
    # Provider paths are literal Unicode, never URL-decoded or normalized
    # into another asset identity. Reject instead of repairing ambiguity.
    if not isinstance(value, str) or not value.startswith("/") or len(value) > 4096:
        raise CorpusError("invalid_path")
    if value == "/":
        return value
    if "\\" in value or any(ord(c)<32 or ord(c)==127 for c in value):
        raise CorpusError("invalid_path")
    if any(p in ("", ".", "..") for p in value[1:].split("/")):
        raise CorpusError("invalid_path")
    return value

def within(path, root):
    return path == root or path.startswith(root.rstrip("/") + "/")

def checked_scope(value):
    if not isinstance(value,str) or not SCOPE.fullmatch(value):
        raise CorpusError("invalid_account_namespace")
    return value

def integer(value, name, minimum=0):
    if isinstance(value,bool) or not isinstance(value,(int,str)):
        raise CorpusError("invalid_"+name)
    if isinstance(value,str) and not re.fullmatch(r"[0-9]+",value):
        raise CorpusError("invalid_"+name)
    result = int(value)
    if result < minimum or result > 2**63-1:
        raise CorpusError("invalid_"+name)
    return result

def original_id(scope, object_id):
    return "terabox:"+checked_scope(scope)+":"+str(integer(object_id,"object_id",1))

def entry(scope, row):
    path = cloud_path(row.get("path"))
    name = path.rsplit("/",1)[-1]
    if not name or (row.get("server_filename") and row["server_filename"] != name):
        raise CorpusError("provider_identity_conflict",502)
    folder = str(row.get("isdir",0)) == "1"
    object_id = integer(row.get("fs_id"),"object_id",1)
    size = integer(row.get("size",0),"size")
    modified = integer(row.get("server_mtime",0),"modified")
    checksum = str(row.get("md5") or "").lower()
    checksum = checksum if MD5.fullmatch(checksum) else None
    mime = mimetypes.guess_type(name)[0] or "application/octet-stream"
    result = dict(asset_id=original_id(scope,object_id), provider="terabox",
                  account=scope, object_id=str(object_id), path=path, filename=name,
                  folder=folder, size_bytes=size, modified_at_ms=modified*1000,
                  mime=None if folder else mime, provider_md5=checksum,
                  sha256=None, verification="provider_metadata_only")
    # Path deliberately excluded: same object and content revision can move.
    result["revision"] = digest([scope,str(object_id),size,modified,checksum])
    result["revision_strength"] = "provider_checksum" if checksum else "metadata_only"
    return result

class Response:
    def __init__(self, connection, response, release):
        self.connection, self.response = connection,response
        self.release=release
    def __enter__(self):
        return self.response
    def __exit__(self,*args):
        try:
            self.response.close()
        finally:
            try:
                self.connection.close()
            finally:
                self.release()

def session_value(raw):
    """Match Nexus's native input forms, but retain only the single ndus value.
    Reject header injection and ambiguous duplicate ndus cookies. Never send
    the other cookies contained in a pasted Cookie header."""
    if not isinstance(raw,str):
        raise CorpusError("provider_credential_invalid",503)
    value=raw.strip()
    if not value or len(value)>65536 or "\r" in value or "\n" in value:
        raise CorpusError("provider_credential_invalid",503)
    header=value.lower().startswith("cookie:")
    if header:
        value=value.split(":",1)[1].strip()
    if header or ";" in value or value.lower().startswith("ndus="):
        matches=[]
        for item in value.split(";"):
            name,sep,content=item.strip().partition("=")
            if sep and name.strip().lower()=="ndus":
                matches.append(content.strip())
        if len(matches)!=1:
            raise CorpusError("provider_ndus_not_unique_or_missing",503)
        value=matches[0]
    # Some tools represent a single cookie value in double quotes.
    if len(value)>=2 and value[0]==value[-1]=='"':
        value=value[1:-1]
    if not 8<=len(value)<=8192 or any(ord(c)<33 or ord(c)>126 or c in ';,\\"' for c in value):
        raise CorpusError("provider_credential_invalid",503)
    return value

class TeraBoxReader:
    """Credentials provisioned separately on trusted host. Only this process
    sees account credentials. Callers cannot supply provider URLs or headers."""
    def __init__(self, scope, config, rate_gate=PROVIDER_RATE_GATE):
        self.scope = checked_scope(scope)
        self.rate_gate=rate_gate
        self.config = config
        self.media_hosts = set(config.get("media_hosts", [])) | {"www.terabox.com"}
        self.cookie_hosts = set(config.get("cookie_hosts", ["www.terabox.com"]))
        self.native_media_hosts=config.get("native_media_hosts",False) is True
        # Exact allowlist, not a caller-supplied arbitrary URL or wildcard.
        for host in self.media_hosts:
            if not isinstance(host,str) or not re.fullmatch(r"[a-z0-9][a-z0-9.-]*\.[a-z]{2,63}",host):
                raise CorpusError("invalid_provider_host",503)
        for host in self.cookie_hosts:
            if host not in self.media_hosts or not any(host==d or host.endswith("."+d)
                    for d in ("terabox.com","dubox.com","freeterabox.com")):
                raise CorpusError("invalid_credential_host",503)

    def cookie(self):
        try:
            value=session_value(private_file(self.config["credential_file"],8200).decode("ascii"))
        except UnicodeError:
            raise CorpusError("provider_credential_invalid",503) from None
        return "ndus="+value

    @staticmethod
    def native_media_host(host):
        # Same first-party domain boundary used by FgTeraboxClient.originalStream.
        return isinstance(host,str) and any(host==root or host.endswith("."+root)
            for root in ("terabox.com","dubox.com","freeterabox.com"))

    def permitted_destination(self,host,allowed):
        return host in allowed or (self.native_media_hosts and allowed is self.media_hosts
                                    and self.native_media_host(host))

    def request(self,url,headers,allowed,credential=False):
        parsed = urlsplit(url)
        if (parsed.scheme!="https" or not self.permitted_destination(parsed.hostname,allowed)
                or parsed.username is not None or parsed.password is not None
                or parsed.port not in (None,443) or parsed.fragment):
            raise CorpusError("provider_destination_not_approved",502)
        host = parsed.hostname
        # The TLS peer is checked against the exact configured hostname.
        # No proxy inherited from environment and no automatic redirect.
        safe_headers = dict(headers)
        if credential and (host in self.cookie_hosts or (self.native_media_hosts and
                allowed is self.media_hosts and self.native_media_host(host))):
            safe_headers["Cookie"]=self.cookie()
        target=parsed.path or "/"
        if parsed.query:
            target += "?"+parsed.query
        self.rate_gate.acquire()
        conn=None
        handed_off=False
        try:
            conn=http.client.HTTPSConnection(host,443,timeout=35,
                                             context=ssl.create_default_context())
            conn.request("GET",target,headers=safe_headers)
            response=conn.getresponse()
            if response.status==429:
                delay=self.rate_gate.throttle(response.getheader("Retry-After"))
                response.close()
                raise CorpusError("provider_rate_limited",429,delay)
            handed_off=True
            return Response(conn,response,self.rate_gate.release)
        except (OSError,http.client.HTTPException):
            raise CorpusError("provider_network_error",503) from None
        finally:
            if not handed_off:
                try:
                    if conn is not None:
                        conn.close()
                finally:
                    self.rate_gate.release()

    @staticmethod
    def failure(status):
        if status in (401,403):
            raise CorpusError("provider_access_denied_or_expired",403)
        if status in (404,410):
            raise CorpusError("original_missing",404)
        if status==429:
            raise CorpusError("provider_rate_limited",429)
        raise CorpusError("provider_unavailable",502)

    @staticmethod
    def metadata_error(errno,operation):
        # The existing Nexus login implementation explicitly recognizes
        # -6, -9 and 2 as expired/not-signed-in. Preserve all other numeric
        # provider errors without inventing their meaning.
        number=None
        if type(errno) is int or (isinstance(errno,str) and re.fullmatch(r"-?[0-9]{1,10}",errno)):
            try:
                number=int(errno)
                if abs(number)>2147483647:
                    number=None
            except ValueError:
                pass
        code="provider_session_expired" if number in (-6,-9,2) else "provider_metadata_error"
        return CorpusError(code,403 if code=="provider_session_expired" else 502,
                           provider_errno=number,provider_operation=operation)

    def api(self,endpoint,args):
        common=dict(app_id="250528",channel="dubox",clienttype="0")
        login=endpoint=="/api/check/login"
        operation={"/api/check/login":"login","/api/list":"list","/api/filemetas":"filemetas"}.get(endpoint,"metadata")
        if login:
            # Match NduTeraboxClient.connect(), read-only authentication check.
            common["web"]="1"
        url=API+endpoint+"?"+urlencode({**common,**args},quote_via=quote)
        headers={"Referer":API+"/","X-Requested-With":"XMLHttpRequest",
                 "Accept":"application/json, text/plain, */*",
                 "Accept-Encoding":"identity",
                 "User-Agent":("terabox;1.37.0.7;PC;PC-Windows;10.0.22631;WindowsTeraBox" if login else
                  "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")}
        with self.request(url,headers,{"www.terabox.com"},True) as res:
            if res.status!=200:
                self.failure(res.status)
            try:
                payload=res.read(MAX_METADATA+1)
                if len(payload)>MAX_METADATA:
                    raise CorpusError("provider_metadata_limit",502)
                value=json.loads(payload)
            except (ValueError,OSError,http.client.HTTPException):
                raise CorpusError("provider_metadata_invalid",502,provider_operation=operation) from None
        if not isinstance(value,dict):
            raise CorpusError("provider_metadata_invalid",502,provider_operation=operation)
        # Native read client defaults absent errno to zero, but structural
        # evidence must still be present. Login always requires explicit zero.
        if "errno" not in value:
            if login or not isinstance(value.get("list" if operation=="list" else "info"),list):
                raise CorpusError("provider_metadata_invalid",502,provider_operation=operation)
        elif value["errno"] not in (0,"0") or type(value["errno"]) is bool:
            raise self.metadata_error(value["errno"],operation)
        return value

    def check_login(self):
        self.api("/api/check/login",{})
        return True

    def list_page(self,path,page):
        path=cloud_path(path)
        # Preserve provider's native directory ordering and request shape.
        result=self.api("/api/list",dict(dir=path,page=str(integer(page,"page",1)),
                   num=str(PAGE_SIZE),web="1"))
        rows=result.get("list")
        if not isinstance(rows,list) or len(rows)>PAGE_SIZE:
            raise CorpusError("provider_listing_invalid",502)
        items=[]
        for row in rows:
            value=entry(self.scope,row)
            if str(PurePosixPath(value["path"]).parent)!=path:
                raise CorpusError("provider_listing_scope_conflict",502)
            items.append(value)
        if len({v["asset_id"] for v in items})!=len(items) or len({v["path"] for v in items})!=len(items):
            raise CorpusError("provider_duplicate_listing",502)
        return items

    def directory_identity(self,path):
        path=cloud_path(path)
        if path=="/":
            raise CorpusError("account_wide_scope_not_supported",403)
        # Nexus's native fileDetails request uses dlink=1. The upload
        # verification uses dlink=0 without origin. Neither requires a write.
        # Directory metadata may be unsupported by the filemetas operation.
        try:
            result=self.api("/api/filemetas",dict(target=json.dumps([path],ensure_ascii=False,separators=(",",":")),
                                                 dlink="1",origin="dlna"))
            rows=result.get("info")
            if rows==[]:
                raise CorpusError("directory_missing",404)
            if not isinstance(rows,list) or len(rows)!=1 or not isinstance(rows[0],dict):
                raise CorpusError("provider_metadata_invalid",502,provider_operation="filemetas")
            row=rows[0]
            if row.get("errno",0) not in (0,"0"):
                raise self.metadata_error(row["errno"],"filemetas")
            value=entry(self.scope,row)
            if value["path"]!=path or not value["folder"]:
                raise CorpusError("canonical_root_conflict",409)
            return value
        except CorpusError as error:
            if error.code not in ("provider_metadata_error","provider_metadata_invalid","directory_missing"):
                raise
            original_error=error
        # Obtain the actual directory ID from its parent's native listing.
        # Only the exact selected folder is retained. Never expose sibling
        # metadata, authorize the parent or enumerate the account root.
        parent=str(PurePosixPath(path).parent)
        if parent=="/":
            raise original_error
        for page in range(1,11):
            rows=self.list_page(parent,page)
            matches=[row for row in rows if row["path"]==path]
            if matches:
                if len(matches)!=1 or not matches[0]["folder"]:
                    raise CorpusError("canonical_root_conflict",409)
                return matches[0]
            if len(rows)<PAGE_SIZE:
                raise CorpusError("directory_missing",404,provider_operation="list")
        raise CorpusError("directory_verification_page_limit",409,provider_operation="list")

    def details(self,path):
        path=cloud_path(path)
        result=self.api("/api/filemetas",dict(target=json.dumps([path],ensure_ascii=False,separators=(",",":")),
                                             dlink="1",origin="dlna"))
        rows=result.get("info")
        if rows==[]:
            raise CorpusError("original_missing",404)
        if not isinstance(rows,list) or len(rows)!=1:
            raise CorpusError("provider_metadata_invalid",502)
        row=rows[0]
        if row.get("errno",0) not in (0,"0"):
            raise self.metadata_error(row["errno"],"filemetas")
        value=entry(self.scope,row)
        if value["path"]!=path or value["folder"]:
            raise CorpusError("provider_identity_conflict",409)
        # dlink is a private credential-like capability; never expose to caller.
        return value,row.get("dlink")

    def read(self,asset,path,offset,length,check,resolved=None):
        offset=integer(offset,"offset")
        length=integer(length,"length",1)
        if length>MAX_RANGE or offset+length>asset["size_bytes"]:
            raise CorpusError("range_not_satisfiable",416)
        expected_end=offset+length-1
        for attempt in range(2):
            check()
            # The gateway has just checked the exact authorized identity.
            # Reuse that lookup, not a stale signed URL. Resolve again only
            # after an expired link. Keep the independent post-read check.
            current,url=resolved if attempt==0 and resolved is not None else self.details(path)
            if current["asset_id"]!=asset["asset_id"] or current["revision"]!=asset["revision"]:
                raise CorpusError("original_revision_changed",409)
            if not isinstance(url,str) or not url:
                raise CorpusError("original_link_unavailable",502)
            data=None
            for _ in range(7):
                check()
                with self.request(url,{"Range":f"bytes={offset}-{expected_end}",
                                  "Accept-Encoding":"identity","Referer":API+"/",
                                  "User-Agent":"Mozilla/5.0 (Linux; Android) AppleWebKit/537.36"},
                                  self.media_hosts,True) as res:
                    if res.status in (301,302,303,307,308):
                        target=res.getheader("Location")
                        if not target:
                            raise CorpusError("provider_redirect_invalid",502)
                        url=urljoin(url,target)
                        continue
                    if res.status in (401,403,404,410) and attempt==0:
                        break
                    if res.status!=206 and not (res.status==200 and offset==0 and length==asset["size_bytes"]):
                        if res.status in (200,206):
                            raise CorpusError("provider_range_unsupported",502)
                        self.failure(res.status)
                    if res.status==206 and res.getheader("Content-Range")!=f"bytes {offset}-{expected_end}/{asset['size_bytes']}":
                        raise CorpusError("provider_range_mismatch",502)
                    if res.getheader("Content-Encoding","identity").lower()!="identity":
                        raise CorpusError("provider_encoded_original",502)
                    if (res.getheader("Content-Type","").lower().startswith(("text/","application/json"))):
                        raise CorpusError("provider_returned_document_not_media",502)
                    try:
                        data=res.read(length+1)
                    except (OSError,http.client.HTTPException):
                        raise CorpusError("provider_network_error",503) from None
                    if len(data)!=length:
                        raise CorpusError("original_incomplete",502)
                    if offset==0 and length==asset["size_bytes"] and asset["provider_md5"]:
                        if hashlib.md5(data).hexdigest()!=asset["provider_md5"]:
                            raise CorpusError("original_integrity_mismatch",502)
                    break
            else:
                raise CorpusError("provider_redirect_limit",502)
            # Release the media response's admission slot before taking a
            # metadata slot; two simultaneous readers must never deadlock.
            if data is not None:
                after,_=self.details(path)
                if after["revision"]!=asset["revision"] or after["asset_id"]!=asset["asset_id"]:
                    raise CorpusError("original_revision_changed",409)
                check()
                return data
        raise CorpusError("original_access_unavailable",403)
