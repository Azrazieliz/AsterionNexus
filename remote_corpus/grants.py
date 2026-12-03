"""Local trusted-host machine grant management; never an unauthenticated API.

A previously authorized machine grant can rotate/renew without a new phone
interaction. Provider credentials are provisioned separately through supported
authorization. The admin CLI never prints bearer plaintext or accepts it in
arguments, never expands a root implicitly, and never creates public shares.
"""
import argparse
import hashlib
import hmac
import json
import os
import secrets
import stat
import tempfile
import time
import uuid
from contextlib import contextmanager
from pathlib import Path
from .client import _checkpoint, _safe_fd, _sync_directory
from . import securefs
from .provider import (CorpusError, TeraBoxReader, checked_scope, cloud_path,
                       digest, integer, private_file)

def _private_parent(path):
    if not path:
        raise CorpusError("grant_path_required")
    path=Path(path).absolute()
    try:
        securefs.private_directory(path.parent)
    except OSError:
        raise CorpusError("insecure_grant_directory",503) from None
    return path

def _token_hash(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()

def _secret_file(path,token,replace):
    path=_private_parent(path)
    fd,tmp=securefs.temp_file(path.parent,".nexus-grant-")
    try:
        with os.fdopen(fd,"wb") as file:
            file.write(token.encode("ascii")+b"\n")
            file.flush();os.fsync(file.fileno())
        if replace:
            securefs.replace_file(tmp,path)
        else:
            securefs.publish_new_file(tmp,path)
    finally:
        if os.path.lexists(tmp):
            os.unlink(tmp)

def _duration(request):
    seconds=integer(request.get("expires_in_seconds",30*86400),"grant_lifetime",3600)
    if seconds>90*86400:
        raise CorpusError("grant_lifetime_limit")
    return seconds

def _boolean(request,name):
    value=request.get(name,False)
    if type(value) is not bool:
        raise CorpusError("invalid_grant_permission")
    return value

def _roots(config,request,reader_factory):
    roots=request.get("roots")
    if not isinstance(roots,list) or not 1<=len(roots)<=16:
        raise CorpusError("explicit_grant_roots_required")
    output=[];seen=set()
    for item in roots:
        if not isinstance(item,dict) or set(item)!={"account","path","permissions"}:
            raise CorpusError("invalid_grant_root")
        account=checked_scope(item["account"]);path=cloud_path(item["path"])
        permissions=item["permissions"]
        if (path=="/" or (account,path) in seen or
            not isinstance(permissions,list) or not permissions or
            any(x not in ("read","knowledge") for x in permissions) or "read" not in permissions):
            raise CorpusError("invalid_grant_root")
        if account not in config.get("accounts",{}):
            raise CorpusError("account_not_authorized",403)
        # Exact owner-selected path verification using the existing provider.
        # No account-wide discovery or public share is created.
        reader=reader_factory(account,config["accounts"][account])
        value=reader.directory_identity(path)
        if value["path"]!=path or value["account"]!=account or value["folder"] is not True:
            raise CorpusError("canonical_root_conflict",409)
        seen.add((account,path))
        output.append(dict(account=account,path=path,permissions=sorted(set(permissions)),
                           provider_directory_id=value["asset_id"]))
    return output

def _find(config,grant_id):
    grant_id=checked_scope(grant_id)
    matches=[g for g in config.get("grants",[]) if g.get("grant_id")==grant_id]
    if len(matches)!=1:
        raise CorpusError("machine_grant_unavailable",409)
    return matches[0]

@contextmanager
def _edit(path):
    path=_private_parent(path)
    lock=_safe_fd(path.with_name(path.name+".grant.lock"),os.O_RDWR|os.O_CREAT)
    try:
        try:
            securefs.lock_fd(lock)
        except BlockingIOError:
            raise CorpusError("grant_update_active",409) from None
        before=private_file(path)
        config=json.loads(before)
        if not isinstance(config,dict) or not isinstance(config.get("grants",[]),list):
            raise CorpusError("configuration_invalid",503)
        def save():
            if private_file(path)!=before:
                raise CorpusError("configuration_changed_retry",409)
            _checkpoint(path,config)
        yield config,save
    finally:
        os.close(lock)

def create(config_path,request,reader_factory=TeraBoxReader):
    if not isinstance(request,dict):
        raise CorpusError("invalid_grant_request")
    lifetime=_duration(request)
    token_file=_private_parent(request.get("token_file"))
    if os.path.lexists(token_file):
        raise CorpusError("token_destination_exists",409)
    taxonomy=_boolean(request,"taxonomy")
    mappings=_boolean(request,"taxonomy_mappings")
    if mappings and not taxonomy:
        raise CorpusError("taxonomy_grant_required")
    with _edit(config_path) as (config,save):
        roots=_roots(config,request,reader_factory)
        token=secrets.token_urlsafe(48)
        grant=dict(grant_id=str(uuid.uuid4()),token_sha256=_token_hash(token),
                   expires_at=int(time.time())+lifetime,revoked=False,roots=roots,
                   taxonomy=taxonomy,taxonomy_mappings=mappings,previous_credentials=[])
        # Save a newly generated private token file before the grant becomes
        # active. A failed config update leaves no active credential.
        _secret_file(token_file,token,False)
        config.setdefault("grants",[]).append(grant)
        save()
        return dict(grant_id=grant["grant_id"],expires_at=grant["expires_at"],roots=roots)

def account_read_scopes(grant):
    values=grant.get("account_read_scopes",[])
    if not isinstance(values,list) or len(values)>16 or len(values)!=len(set(values)):
        raise CorpusError("invalid_account_read_scope",503)
    return [checked_scope(x) for x in values]

def authorize_account_read(config_path,request,reader_factory=TeraBoxReader):
    """Explicit trusted-host owner operation. Extend the existing grant only.
    The existing account binding is verified before broadening read scope;
    knowledge grants and provider credentials are not modified. No writes
    to provider storage are performed, even if a caller requests them."""
    if (not isinstance(request,dict) or set(request)!={"grant_id","account","authorization"}
            or request["authorization"]!="owner_explicit_account_read_only"):
        raise CorpusError("explicit_account_read_authorization_required",403)
    account=checked_scope(request["account"])
    with _edit(config_path) as (config,save):
        grant=_find(config,request["grant_id"])
        if grant.get("revoked") or grant.get("expires_at",0)<=time.time():
            raise CorpusError("machine_grant_revoked_or_expired",403)
        if account not in config.get("accounts",{}):
            raise CorpusError("account_not_authorized",403)
        scopes=account_read_scopes(grant)
        if account in scopes:
            return dict(grant_id=grant["grant_id"],account_read_enabled=True,
                        changed=False,provider_mutations_performed=0)
        anchors=[r for r in grant.get("roots",[]) if r.get("account")==account
                 and "read" in r.get("permissions",[]) and r.get("provider_directory_id")
                 and r.get("path")!="/"]
        if not anchors:
            raise CorpusError("verified_existing_account_binding_required",409)
        reader=reader_factory(account,config["accounts"][account])
        if not reader.check_login():
            raise CorpusError("provider_session_expired",403)
        # Match the already enrolled account before any scope expansion.
        # This is an enrollment proof, not a folder dependency for reads.
        for anchor in anchors:
            current=reader.directory_identity(anchor["path"])
            if (current.get("account")!=account or current.get("path")!=anchor["path"]
                    or current.get("folder") is not True
                    or current.get("asset_id")!=anchor["provider_directory_id"]):
                raise CorpusError("canonical_root_conflict",409)
        # Verify the authorized provider account's actual root listing.
        # Never output root contents in the grant operation receipt.
        reader.list_page("/",1)
        grant["account_read_scopes"]=sorted(scopes+[account])
        save()
        return dict(grant_id=grant["grant_id"],account_read_enabled=True,
                    changed=True,provider_mutations_performed=0)

def rotate(config_path,request):
    if not isinstance(request,dict):
        raise CorpusError("invalid_grant_request")
    lifetime=_duration(request)
    grace=integer(request.get("grace_seconds",300),"grant_grace")
    if grace>3600:
        raise CorpusError("grant_grace_limit")
    token_file=_private_parent(request.get("token_file"))
    with _edit(config_path) as (config,save):
        grant=_find(config,request.get("grant_id"))
        if grant.get("revoked"):
            raise CorpusError("machine_grant_revoked",403)
        old_file=private_file(token_file,512).decode("ascii").strip()
        present=_token_hash(old_file)
        known=[grant["token_sha256"]]+[x.get("token_sha256","") for x in grant.get("previous_credentials",[])]
        if not any(hmac.compare_digest(present,x) for x in known):
            raise CorpusError("token_file_not_bound_to_grant",409)
        now=int(time.time())
        token=secrets.token_urlsafe(48)
        old_credentials=[dict(token_sha256=grant["token_sha256"],
                              expires_at=min(grant["expires_at"],now+grace))]
        # Retain only the credential currently delivered to the client,
        # in case a prior rotation was interrupted after its config commit.
        for previous in grant.get("previous_credentials",[]):
            if previous.get("token_sha256")==present:
                old_credentials.append(dict(token_sha256=present,
                    expires_at=min(previous["expires_at"],now+grace)))
        # Save the new hash before atomically delivering the new token.
        # Old credentials have a bounded grace period, not permanent access.
        grant.update(token_sha256=_token_hash(token),expires_at=now+lifetime,
                     previous_credentials=old_credentials)
        save()
        _secret_file(token_file,token,True)
        return dict(grant_id=grant["grant_id"],expires_at=grant["expires_at"],
                    credential_rotated=True)

def revoke(config_path,request):
    if not isinstance(request,dict):
        raise CorpusError("invalid_grant_request")
    with _edit(config_path) as (config,save):
        grant=_find(config,request.get("grant_id"))
        grant.update(revoked=True,previous_credentials=[])
        save()
        return dict(grant_id=grant["grant_id"],revoked=True,revoked_at=int(time.time()))

def authorization_revision(grant):
    # Legacy grants preserve the historical invalidation rule. New stable
    # machine grants permit a new valid credential to resume an unchanged
    # grant's cursor; any scope/permission edit still invalidates it.
    if "grant_id" not in grant:
        return digest(grant)
    checked_scope(grant["grant_id"])
    return digest({k:v for k,v in grant.items() if k not in
                   ("token_sha256","previous_credentials","expires_at")})

def matches_credential(grant,key,now):
    if hmac.compare_digest(str(grant.get("token_sha256","")),key):
        return True
    previous=grant.get("previous_credentials",[])
    if not isinstance(previous,list) or len(previous)>2:
        return False
    return any(isinstance(x,dict) and type(x.get("expires_at")) is int and
               x["expires_at"]>now and
               hmac.compare_digest(str(x.get("token_sha256","")),key) for x in previous)

def main():
    parser=argparse.ArgumentParser(description="Authorized trusted-host Nexus machine grants")
    parser.add_argument("--config",required=True)
    parser.add_argument("command",choices=["create","rotate","revoke","authorize-account-read"])
    parser.add_argument("--request-file",required=True)
    parser.add_argument("--receipt-file",help="Optional new private operation receipt")
    args=parser.parse_args()
    try:
        request=json.loads(private_file(args.request_file,64*1024))
        if args.receipt_file and os.path.lexists(args.receipt_file):
            raise CorpusError("grant_receipt_exists",409)
        result={"create":create,"rotate":rotate,"revoke":revoke,"authorize-account-read":authorize_account_read}[args.command](args.config,request)
        if args.receipt_file:
            _checkpoint(Path(args.receipt_file),result)
            print(json.dumps({"receipt_saved":True,"grant_id":result["grant_id"]}))
        else:
            print(json.dumps(result,ensure_ascii=False))
    except (CorpusError,KeyError,ValueError,TypeError,OSError) as error:
        print(json.dumps({"error":error.code if isinstance(error,CorpusError) else "machine_grant_operation_failed"}),
              file=__import__("sys").stderr)
        raise SystemExit(2)

if __name__=="__main__":
    main()
