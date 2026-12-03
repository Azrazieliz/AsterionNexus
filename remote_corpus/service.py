"""Nexus remote corpus v1, stdlib-only HTTPS gateway. Run only on an
owner-authorized host/private network. No media or secrets in Git.
"""
import argparse
import base64
import hashlib
import hmac
import json
import os
import secrets
import ssl
import time
import threading
import sqlite3
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from .provider import (CorpusError, TeraBoxReader, checked_scope, cloud_path,
    within, private_file, canonical_json, digest, integer, MAX_RANGE, PAGE_SIZE)
from .knowledge import Knowledge
from .population import validated_filters, query_page, changes_page, PAGE_LIMIT
from .mapping import MappingLedger
from .publication import publication_config
from .grants import matches_credential, authorization_revision, account_read_scopes
from . import concepts, asset_evidence

MAX_BODY=64*1024
MAX_CURSOR=48*1024

class Gateway:
    def __init__(self,config_path,reader_factory=TeraBoxReader):
        self.config_path=config_path
        self.reader_factory=reader_factory

    def config(self):
        try:
            cfg=json.loads(private_file(self.config_path))
            if not isinstance(cfg,dict):
                raise ValueError()
            return cfg
        except (ValueError,UnicodeError):
            raise CorpusError("configuration_invalid",503) from None

    def authenticate(self,token):
        if not isinstance(token,str) or not 32<=len(token)<=256:
            raise CorpusError("authentication_required",401)
        key=hashlib.sha256(token.encode()).hexdigest()
        cfg=self.config()
        now=time.time()
        matches=[g for g in cfg.get("grants",[]) if isinstance(g,dict) and
                 matches_credential(g,key,now)]
        if len(matches)!=1:
            raise CorpusError("authentication_revoked_or_invalid",401)
        grant=matches[0]
        if grant.get("revoked") or not isinstance(grant.get("expires_at"),int) or grant["expires_at"]<=time.time():
            raise CorpusError("authentication_revoked_or_expired",401)
        # Includes roots, permissions, expiration. Any change invalidates
        # cursor/resume authorizations, even while a request is running.
        return cfg,grant,authorization_revision(grant)

    def roots(self,cfg,grant,scope,permission):
        checked_scope(scope)
        if scope not in cfg.get("accounts",{}):
            raise CorpusError("account_not_authorized",403)
        if permission=="read" and scope in account_read_scopes(grant):
            return ["/"]
        allowed=[]
        for binding in grant.get("roots",[]):
            if binding.get("account")==scope and permission in binding.get("permissions",[]):
                root=cloud_path(binding.get("path"))
                # No account-wide grants by default or implicit root selection.
                if root=="/":
                    raise CorpusError("account_wide_scope_not_supported",403)
                allowed.append(root)
        if not allowed:
            raise CorpusError("folder_not_authorized",403)
        return allowed

    def authorize(self,cfg,grant,scope,path,permission):
        path=cloud_path(path)
        roots=self.roots(cfg,grant,scope,permission)
        if not any(within(path,r) for r in roots):
            raise CorpusError("folder_not_authorized",403)
        return path

    def sign(self,cfg,value):
        key=private_file(cfg["cursor_key_file"],128)
        if len(key)<32:
            raise CorpusError("cursor_key_invalid",503)
        raw=canonical_json(value)
        if len(raw)>MAX_CURSOR:
            raise CorpusError("cursor_depth_limit",409)
        return base64.urlsafe_b64encode(raw+hmac.digest(key,raw,"sha256")).decode().rstrip("=")

    def unsign(self,cfg,token):
        try:
            if not isinstance(token,str) or len(token)>MAX_CURSOR*2:
                raise ValueError()
            raw=base64.b64decode(token+"="*((-len(token))%4),altchars=b"-_",validate=True)
            data,signature=raw[:-32],raw[-32:]
            key=private_file(cfg["cursor_key_file"],128)
            if len(key)<32 or not hmac.compare_digest(hmac.digest(key,data,"sha256"),signature):
                raise ValueError()
            value=json.loads(data)
            if not isinstance(value,dict) or value["expires"]<=time.time():
                raise ValueError()
            return value
        except (KeyError,ValueError,TypeError):
            raise CorpusError("cursor_invalid_or_expired",409) from None

    def run(self,token,route,body):
        cfg,grant,grant_revision=self.authenticate(token)
        # Client-supplied approval flags never authorize provider mutations.
        if route in ("/v1/add","/v1/upload","/v1/copy","/v1/move","/v1/delete","/v1/rename",
                     "/v1/share","/v1/create","/v1/mkdir","/v1/overwrite"):
            raise CorpusError("provider_mutation_not_authorized",403)
        def check():
            _,_,current=self.authenticate(token)
            if not hmac.compare_digest(current,grant_revision):
                raise CorpusError("authorization_changed",401)
        def cursor(data):
            ttl=integer(cfg.get("cursor_ttl_seconds",7*86400),"cursor_ttl",3600)
            if ttl>30*86400:
                raise CorpusError("cursor_ttl_limit",503)
            return self.sign(cfg,dict(data,grant=grant_revision,expires=int(time.time())+ttl))
        def resume(expected):
            if not body.get("cursor"):
                return None
            value=self.unsign(cfg,body["cursor"])
            if value.get("grant")!=grant_revision or value.get("context")!=expected:
                raise CorpusError("cursor_scope_or_revision_changed",409)
            return value
        cfg=publication_config(cfg)
        knowledge=Knowledge(cfg.get("knowledge"))
        def optional_revision():
            # Missing/stale index must NEVER prevent direct original access.
            if not any("knowledge" in x.get("permissions",[]) for x in grant.get("roots",[])):
                return None
            try:
                return knowledge.revision()
            except (CorpusError,sqlite3.Error,OSError):
                return None
        if route=="/v1/scopes":
            roots=[x for x in grant.get("roots",[]) if x.get("path")!="/"]
            roots.extend(dict(account=account,path="/",permissions=["read"],account_wide_read=True)
                         for account in account_read_scopes(grant) if account in cfg.get("accounts",{}))
            return dict(version="1",roots=roots,knowledge_revision=optional_revision(),
                        account_actions=dict(retrieve="granted",add="explicit_owner_approval_required_unavailable",
                                             copy="explicit_owner_approval_required_unavailable",move="denied",delete="denied"),
                        grant_id=grant.get("grant_id"),grant_expires_at=grant.get("expires_at"),max_range_bytes=MAX_RANGE)
        def retained_knowledge(previous_revision,current_revision):
            if (not isinstance(previous_revision,str) or
                    len(previous_revision)!=64 or any(c not in "0123456789abcdef" for c in previous_revision)):
                raise CorpusError("previous_knowledge_revision_required")
            if not current_revision:
                raise CorpusError("knowledge_snapshot_unavailable",503)
            if previous_revision==current_revision:
                return knowledge
            history=cfg.get("previous_knowledge",[])
            if not isinstance(history,list) or len(history)>32:
                raise CorpusError("knowledge_history_configuration_invalid",503)
            matches=[]
            for config in history:
                if not isinstance(config,dict):
                    raise CorpusError("knowledge_history_configuration_invalid",503)
                candidate=Knowledge(config)
                try:
                    if candidate.revision()==previous_revision:
                        matches.append(candidate)
                except (CorpusError,OSError):
                    continue
            if len(matches)!=1:
                raise CorpusError("previous_knowledge_revision_unavailable",409)
            return matches[0]
        if route in ("/v1/taxonomy/concepts","/v1/taxonomy/concepts/changes"):
            if grant.get("taxonomy") is not True:
                raise CorpusError("taxonomy_not_authorized",403)
            kind=body.get("kind")
            concepts.domain(kind)
            current_revision=knowledge.revision()
            expected=body.get("knowledge_revision")
            if expected is not None and expected!=current_revision:
                raise CorpusError("knowledge_snapshot_changed",409)
            limit=min(100,integer(body.get("limit",50),"limit",1))
            if route.endswith("/changes"):
                previous_revision=body.get("from_knowledge_revision")
                previous=retained_knowledge(previous_revision,current_revision)
                context=["concept_changes",kind,previous_revision,current_revision]
                state=resume(context)
                page=concepts.changes(knowledge,previous,kind,state["after"] if state else "",limit)
                if page["from_knowledge_revision"]!=previous_revision or page["to_knowledge_revision"]!=current_revision:
                    raise CorpusError("knowledge_snapshot_changed",409)
            else:
                context=["concepts",kind,current_revision]
                state=resume(context)
                page=concepts.page(knowledge,kind,state["after"] if state else "",limit)
                if page["knowledge_revision"]!=current_revision:
                    raise CorpusError("knowledge_snapshot_changed",409)
            page["next_cursor"]=cursor(dict(context=context,after=page["last_scanned_id"])) if page.pop("more") else None
            check()
            return dict(version="1",**page)
        if route=="/v1/taxonomy/mappings":
            if grant.get("taxonomy") is not True or grant.get("taxonomy_mappings") is not True:
                raise CorpusError("taxonomy_mapping_not_authorized",403)
            ledger=MappingLedger(cfg.get("mapping_store"))
            ledger_id,head=ledger.head()
            since=integer(body.get("since_revision",0),"mapping_revision")
            upper=head
            if body.get("cursor"):
                saved=self.unsign(cfg,body["cursor"])
                upper=integer(saved.get("upper"),"mapping_revision")
            context=["taxonomy_mappings",ledger_id,since,upper]
            state=resume(context)
            after=state["after"] if state else since
            page=ledger.page(ledger_id,after,upper,min(200,integer(body.get("limit",100),"limit",1)))
            page["next_cursor"]=cursor(dict(context=context,upper=upper,
                    after=page["items"][-1]["mapping_revision"])) if page.pop("more") else None
            check()
            return dict(version="1",**page)
        if route=="/v1/taxonomy/changes":
            if grant.get("taxonomy") is not True:
                raise CorpusError("taxonomy_not_authorized",403)
            previous_revision=body.get("from_knowledge_revision")
            current_revision=knowledge.revision()
            previous=retained_knowledge(previous_revision,current_revision)
            context=["taxonomy_changes",previous_revision,current_revision]
            state=resume(context)
            page=knowledge.taxonomy_changes(previous,state["after"] if state else "",
                    min(200,integer(body.get("limit",100),"limit",1)))
            if page["from_knowledge_revision"]!=previous_revision or page["to_knowledge_revision"]!=current_revision:
                raise CorpusError("knowledge_snapshot_changed",409)
            page["next_cursor"]=cursor(dict(context=context,after=page["last_scanned_id"])) if page.pop("more") else None
            check()
            return page
        if route=="/v1/taxonomy":
            if grant.get("taxonomy") is not True:
                raise CorpusError("taxonomy_not_authorized",403)
            context=["taxonomy",knowledge.revision()]
            state=resume(context)
            page=knowledge.taxonomy(state["after"] if state else "",min(200,integer(body.get("limit",100),"limit",1)))
            page["next_cursor"]=cursor(dict(context=context,after=page["items"][-1]["tag_id"])) if page.pop("more") else None
            check()
            return page
        scope=checked_scope(body.get("account"))
        roots=self.roots(cfg,grant,scope,"read")
        if route in ("/v1/features","/v1/relations"):
            knowledge_roots=self.roots(cfg,grant,scope,"knowledge")
            current_revision=knowledge.revision()
            expected=body.get("knowledge_revision")
            if expected is not None and expected!=current_revision:
                raise CorpusError("knowledge_snapshot_changed",409)
            if route=="/v1/features":
                context=["features",scope,body.get("asset_id"),body.get("revision"),current_revision]
                state=resume(context)
                page=asset_evidence.features_page(knowledge,scope,body,roots,knowledge_roots,
                    state["after"] if state else -3,min(16,integer(body.get("limit",8),"limit",1)))
                last=page["last_scanned_subject"]
            else:
                kind=body.get("kind","duplicate")
                context=["relations",scope,body.get("asset_id"),body.get("revision"),kind,current_revision]
                state=resume(context)
                page=asset_evidence.relations_page(knowledge,scope,body,roots,knowledge_roots,kind,
                    state["after"] if state else 0,min(50,integer(body.get("limit",25),"limit",1)))
                last=page["last_scanned_id"]
            if page["knowledge_revision"]!=current_revision:
                raise CorpusError("knowledge_snapshot_changed",409)
            page["next_cursor"]=cursor(dict(context=context,after=last)) if page.pop("more") else None
            check()
            return dict(version="1",**page)
        if route in ("/v1/population","/v1/population/changes"):
            root=self.authorize(cfg,grant,scope,body.get("root"),"read")
            self.authorize(cfg,grant,scope,root,"knowledge")
            recursive=body.get("recursive",True)
            media=body.get("media","all")
            if type(recursive) is not bool or media not in ("all","image","video"):
                raise CorpusError("invalid_population_scope")
            limit=min(PAGE_LIMIT,integer(body.get("limit",50),"limit",1))
            current_revision=knowledge.revision()
            expected=body.get("knowledge_revision")
            if expected is not None and expected!=current_revision:
                raise CorpusError("knowledge_snapshot_changed",409)
            if route=="/v1/population":
                filters=validated_filters(body.get("filters",{}))
                context=["population",scope,root,recursive,media,filters,current_revision]
                state=resume(context)
                page=query_page(knowledge,scope,root,state["after"] if state else "",
                                recursive,media,filters,limit)
                if page["knowledge_revision"]!=current_revision:
                    raise CorpusError("knowledge_snapshot_changed",409)
            else:
                if "filters" in body:
                    raise CorpusError("population_change_filters_not_supported")
                previous_revision=body.get("from_knowledge_revision")
                previous=retained_knowledge(previous_revision,current_revision)
                context=["population_changes",scope,root,recursive,media,previous_revision,current_revision]
                state=resume(context)
                page=changes_page(knowledge,previous,scope,root,state["after"] if state else "",
                                  recursive,media,limit)
                if page["from_knowledge_revision"]!=previous_revision or page["to_knowledge_revision"]!=current_revision:
                    raise CorpusError("knowledge_snapshot_changed",409)
            page["next_cursor"]=cursor(dict(context=context,after=page["last_scanned_path"])) if page.pop("more") else None
            check()
            return dict(version="1",**page)
        if route=="/v1/knowledge/changes":
            knowledge_roots=self.roots(cfg,grant,scope,"knowledge")
            requests=body.get("assets")
            if not isinstance(requests,list) or not 1<=len(requests)<=100:
                raise CorpusError("knowledge_batch_limit")
            expected=body.get("knowledge_revision")
            if expected is not None and expected!=knowledge.revision():
                raise CorpusError("knowledge_snapshot_changed",409)
            result=knowledge.selected_changes(scope,requests,roots,knowledge_roots)
            if expected is not None and result["knowledge_revision"]!=expected:
                raise CorpusError("knowledge_snapshot_changed",409)
            check()
            return result
        reader=self.reader_factory(scope,cfg.get("accounts",{}).get(scope,{}))
        verified_roots=set()
        def verify_live_root(path):
            # Account-wide read is an explicit grant on the existing verified
            # account, not on a particular folder. Refresh still verifies the
            # original account binding before replacing its provider session.
            if scope in account_read_scopes(grant):
                return
            # Stable machine grants pin the actual provider directory ID.
            # Do not silently authorize a newly created replacement folder.
            for binding in grant.get("roots",[]):
                root=binding.get("path")
                if (binding.get("account")!=scope or "read" not in binding.get("permissions",[]) or
                        not isinstance(root,str) or not within(path,root)):
                    continue
                expected=binding.get("provider_directory_id")
                if expected is None: # older explicitly configured path grants
                    continue
                if root in verified_roots:
                    continue
                check()
                actual=reader.directory_identity(root)
                if actual["asset_id"]!=expected or actual["path"]!=root or not actual["folder"]:
                    raise CorpusError("authorized_root_identity_changed",403)
                verified_roots.add(root)

        def asset(request,include_link=False):
            path=request.get("path")
            expected=request.get("asset_id")
            if path is None:
                prefix="terabox:"+scope+":"
                if not isinstance(expected,str) or not expected.startswith(prefix):
                    raise CorpusError("asset_identity_required")
                object_id=integer(expected[len(prefix):],"object_id",1)
                path=knowledge.resolve(scope,object_id,roots)
            path=self.authorize(cfg,grant,scope,path,"read")
            verify_live_root(path)
            check()
            value,link=reader.details(path)
            self.authorize(cfg,grant,scope,value["path"],"read")
            if expected is not None and value["asset_id"]!=expected:
                raise CorpusError("original_identity_changed",409)
            if request.get("revision") is not None and request["revision"]!=value["revision"]:
                raise CorpusError("original_revision_changed",409)
            return (value,link) if include_link else value
        def enrich(value):
            if any(within(value["path"],x) for x in self.optional_roots(cfg,grant,scope,"knowledge")):
                try:
                    value["knowledge"]=knowledge.asset(value)
                except (sqlite3.Error,CorpusError,OSError):
                    value["knowledge"]=dict(knowledge_status="knowledge_store_unavailable")
            else:
                value["knowledge"]=dict(knowledge_status="not_authorized")
            return value
        if route=="/v1/asset":
            value=enrich(asset(body));check();return value
        if route=="/v1/manifest":
            requests=body.get("assets")
            if not isinstance(requests,list) or not 1<=len(requests)<=32:
                raise CorpusError("manifest_batch_limit")
            values=[]
            for request in requests:
                if not isinstance(request,dict):
                    raise CorpusError("invalid_asset_request")
                values.append(enrich(asset(request)))
            check()
            return dict(version="1",knowledge_revision=optional_revision(),items=values,
                        manifest_revision=digest(values))
        if route=="/v1/original":
            # Require exact source identity AND revision on every read.
            if not body.get("asset_id") or not body.get("revision"):
                raise CorpusError("original_identity_and_revision_required")
            offset=integer(body.get("offset",0),"offset")
            length=integer(body.get("length"),"length",1)
            if length>MAX_RANGE:
                raise CorpusError("range_not_satisfiable",416)
            value,link=asset(body,include_link=True)
            data=reader.read(value,value["path"],offset,length,check,resolved=(value,link))
            check()
            return (data,value,offset)
        if route not in ("/v1/list","/v1/resolve"):
            raise CorpusError("unknown_operation",404)
        root=self.authorize(cfg,grant,scope,body.get("root"),"read")
        recursive=body.get("recursive",True)
        if type(recursive) is not bool:
            raise CorpusError("invalid_recursive")
        limit=min(100,integer(body.get("limit",50),"limit",1))
        media=body.get("media","all")
        if media not in ("all","image","video"):
            raise CorpusError("invalid_media_filter")
        mode=body.get("mode","live")
        resolve_id=None
        if route=="/v1/resolve":
            prefix="terabox:"+scope+":"
            resolve_id=body.get("asset_id")
            if not isinstance(resolve_id,str) or not resolve_id.startswith(prefix):
                raise CorpusError("asset_identity_required")
            oid=integer(resolve_id[len(prefix):],"object_id",1)
            if resolve_id!=prefix+str(oid) or mode!="live" or not recursive or media!="all":
                raise CorpusError("invalid_live_resolve_request")
            limit=1
        if mode not in ("live","indexed"):
            raise CorpusError("invalid_listing_mode")
        if mode=="indexed":
            if not recursive:
                raise CorpusError("indexed_mode_is_recursive")
            self.authorize(cfg,grant,scope,root,"knowledge")
            context=[scope,root,media,mode,knowledge.revision()]
            state=resume(context)
            page=knowledge.indexed_page(scope,root,state["after"] if state else "",limit,media)
            # Snapshot rows are historically authorized catalogue metadata,
            # NOT a guarantee that an original still exists at this path.
            for row in page["rows"]:
                self.authorize(cfg,grant,scope,row["path"],"read")
                self.authorize(cfg,grant,scope,row["path"],"knowledge")
                if row["fs_id"]>0:
                    row["asset_id"]="terabox:"+scope+":"+str(row["fs_id"])
                else:
                    row["asset_id"]=None
            next_cursor=cursor(dict(context=context,after=page["rows"][-1]["path"])) if page.pop("more") else None
            if context[-1]!=knowledge.revision():
                raise CorpusError("knowledge_snapshot_changed",409)
            check()
            return dict(version="1",consistency="existing_catalogue_snapshot",
                        knowledge_revision=context[-1],next_cursor=next_cursor,**page)
        # Live DFS traversal uses provider pages, not an all-library copy.
        # Resume checks the current page identity. The underlying provider
        # does not advertise an immutable whole-account listing snapshot.
        context=[scope,root,recursive,media,mode]
        if resolve_id is not None:
            context=["resolve",resolve_id]+context
        state=resume(context)
        verify_live_root(root)
        stack=state["stack"] if state else [dict(path=root,page=1,index=0,fingerprint=None)]
        result=[]
        requests=0
        fetched={}
        throttled=None
        while stack and len(result)<limit and requests<16:
            if len(stack)>32:
                raise CorpusError("folder_depth_limit",409)
            frame=stack[-1]
            path=self.authorize(cfg,grant,scope,frame["path"],"read")
            check()
            key=(path,frame["page"])
            rows=fetched.get(key)
            if rows is None:
                try:
                    rows=reader.list_page(path,frame["page"])
                except CorpusError as error:
                    if error.status!=429:
                        raise
                    # Preserve consumed rows AND the exact unconsumed frame.
                    # The next call revalidates the page before advancing.
                    throttled=error.retry_after or 30
                    break
                fetched[key]=rows
                requests+=1
            fingerprint=digest([(v["asset_id"],v["path"],v["revision"]) for v in rows])
            if frame["fingerprint"] is not None and frame["fingerprint"]!=fingerprint:
                raise CorpusError("listing_page_changed_restart_required",409)
            frame["fingerprint"]=fingerprint
            if frame["index"]>=len(rows):
                if len(rows)<PAGE_SIZE:
                    stack.pop()
                else:
                    frame.update(page=frame["page"]+1,index=0,fingerprint=None)
                continue
            # Process one page without network request per item.
            while frame["index"]<len(rows) and len(result)<limit:
                value=rows[frame["index"]]
                self.authorize(cfg,grant,scope,value["path"],"read")
                frame["index"]+=1
                if value["folder"]:
                    if media=="all" and resolve_id is None:
                        result.append(value)
                    if recursive:
                        stack.append(dict(path=value["path"],page=1,index=0,fingerprint=None))
                        break
                elif resolve_id is not None:
                    if value["asset_id"]==resolve_id:
                        # Re-resolve the exact original path and revision with
                        # live file metadata before returning the ID binding.
                        try:
                            confirmed=asset(dict(path=value["path"],asset_id=resolve_id,revision=value["revision"]))
                        except CorpusError as error:
                            if error.status!=429:
                                raise
                            frame["index"]-=1
                            throttled=error.retry_after or 30
                            break
                        result.append(enrich(confirmed))
                        stack.clear()
                        break
                elif media=="all" or (value["mime"] or "").startswith(media+"/"):
                    result.append(enrich(value))
            if throttled is not None:
                break
        check()
        return dict(version="1",consistency="live_page_checked_not_global_snapshot",
                    items=result,next_cursor=cursor(dict(context=context,stack=stack)) if stack else None,
                    state="rate_limited" if throttled is not None else
                        ("resolved" if result else "searching" if stack else "not_found_in_live_traversal") if resolve_id is not None else "page",
                    retry_after_seconds=throttled,knowledge_revision=optional_revision())

    def optional_roots(self,cfg,grant,scope,permission):
        try:
            return self.roots(cfg,grant,scope,permission)
        except CorpusError as error:
            if error.status==403:
                return []
            raise

class Handler(BaseHTTPRequestHandler):
    server_version="NexusCorpus/1"
    sys_version=""
    def log_message(self,*args):
        # Do not log paths, tokens, links, provider errors or private media.
        pass
    def setup(self):
        super().setup()
        self.connection.settimeout(45)
    def headers_for(self,status,mime,size):
        self.send_response(status)
        self.send_header("Content-Type",mime)
        self.send_header("Content-Length",str(size))
        self.send_header("Cache-Control","no-store")
        self.send_header("X-Content-Type-Options","nosniff")
        self.send_header("Connection","close")
    def json_response(self,status,value,retry_after=None):
        data=canonical_json(value)
        self.headers_for(status,"application/json",len(data))
        if retry_after is not None:
            self.send_header("Retry-After",str(max(1,int(retry_after))))
        self.end_headers();self.wfile.write(data)
    def do_POST(self):
        try:
            auth=self.headers.get("Authorization","")
            if not auth.startswith("Bearer "):
                raise CorpusError("authentication_required",401)
            if self.headers.get("Transfer-Encoding"):
                raise CorpusError("unsupported_transfer_encoding")
            length=integer(self.headers.get("Content-Length","0"),"body_length",1)
            if length>MAX_BODY:
                raise CorpusError("request_too_large",413)
            try:
                body=json.loads(self.rfile.read(length))
            except (ValueError,UnicodeError):
                raise CorpusError("invalid_json") from None
            if not isinstance(body,dict):
                raise CorpusError("invalid_json")
            value=self.server.gateway.run(auth[7:],self.path,body)
            if isinstance(value,tuple):
                data,asset,offset=value
                self.headers_for(206,"application/octet-stream",len(data))
                self.send_header("Content-Range",f"bytes {offset}-{offset+len(data)-1}/{asset['size_bytes']}")
                self.send_header("ETag",'"'+asset["revision"]+'"')
                self.send_header("X-Nexus-Chunk-SHA256",hashlib.sha256(data).hexdigest())
                self.end_headers();self.wfile.write(data)
            else:
                self.json_response(200,value)
        except CorpusError as error:
            self.json_response(error.status,{"error":error.code,"version":"1",
                "retry_after_seconds":error.retry_after},error.retry_after)
        except (OSError,ConnectionError):
            pass
        except Exception:
            # No exception trace with a signed URL, secret or file path.
            self.json_response(503,{"error":"operation_unavailable","version":"1"})
        finally:
            self.close_connection=True

class Server(ThreadingHTTPServer):
    daemon_threads=True
    request_queue_size=8
    def __init__(self,address,gateway,max_workers=4):
        self.gateway=gateway
        self.slots=threading.BoundedSemaphore(max_workers)
        super().__init__(address,Handler)
    def process_request(self,request,address):
        if not self.slots.acquire(blocking=False):
            # Explicit retryable overload, rather than a silent EOF that
            # resembles a lost original. TLS is already established here.
            try:
                request.settimeout(1)
                payload=b'{"error":"gateway_busy","version":"1","retry_after_seconds":5}'
                request.sendall(b"HTTP/1.1 503 Service Unavailable\r\nConnection: close\r\n"
                    b"Content-Type: application/json\r\nCache-Control: no-store\r\nRetry-After: 5\r\n"
                    +f"Content-Length: {len(payload)}\r\n\r\n".encode()+payload)
            except OSError:
                pass
            finally:
                self.shutdown_request(request)
            return
        try:
            super().process_request(request,address)
        except BaseException:
            self.slots.release();raise
    def process_request_thread(self,*args):
        try:
            super().process_request_thread(*args)
        finally:
            self.slots.release()
    def handle_error(self,*args):
        pass

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--config",required=True)
    parser.add_argument("--cert",required=True)
    parser.add_argument("--key",required=True)
    parser.add_argument("--bind",default="127.0.0.1")
    parser.add_argument("--port",type=int,default=9443)
    args=parser.parse_args()
    gateway=Gateway(args.config)
    gateway.config()
    # Explicit TLS certificate; no plain HTTP server or insecure client mode.
    private_file(args.key)
    context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version=ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(args.cert,args.key)
    with Server((args.bind,args.port),gateway) as server:
        server.socket=context.wrap_socket(server.socket,server_side=True)
        server.serve_forever()

if __name__=="__main__":
    main()
