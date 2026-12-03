"""Explicit local-only enrollment of an independently authorized provider session.

Use the actual existing Nexus account namespace and owner-confirmed canonical
provider folder IDs. Never read an Android keystore or browser credential
store. A credential file is provided through the approved local authorization
procedure. The CLI neither prints its contents nor creates public shares.
"""
import argparse
import json
import os
import secrets
import time
import uuid
from pathlib import Path
from .client import _checkpoint
from .grants import _edit,_private_parent,_roots,_duration,_boolean,_secret_file,_token_hash
from .provider import CorpusError,TeraBoxReader,checked_scope,cloud_path,integer,private_file,original_id

def _credential(path):
    if not isinstance(path,str) or not path:
        raise CorpusError("independent_provider_credential_required")
    path=Path(path).absolute()
    raw=private_file(path,8192)
    try:
        value=raw.decode("ascii").strip()
        if not 12<=len(value)<=8192 or any(ord(c)<33 or ord(c)>126 or c in ";=" for c in value):
            raise ValueError()
    except (UnicodeError,ValueError):
        raise CorpusError("provider_credential_invalid",503) from None
    return str(path)

def _bindings(scope,request):
    values=request.get("roots")
    if not isinstance(values,list) or not 1<=len(values)<=16:
        raise CorpusError("explicit_grant_roots_required")
    roots=[];expected={}
    for entry in values:
        if not isinstance(entry,dict) or set(entry)!={"path","provider_directory_id","permissions"}:
            raise CorpusError("canonical_root_binding_required")
        path=cloud_path(entry["path"])
        prefix="terabox:"+scope+":"
        value=entry["provider_directory_id"]
        if not isinstance(value,str) or not value.startswith(prefix):
            raise CorpusError("canonical_root_binding_required")
        oid=integer(value[len(prefix):],"provider_directory_id",1)
        if value!=original_id(scope,oid) or path in expected or path=="/":
            raise CorpusError("canonical_root_binding_required")
        expected[path]=value
        roots.append(dict(account=scope,path=path,permissions=entry["permissions"]))
    return roots,expected

def enroll(config_path,request,reader_factory=TeraBoxReader):
    if not isinstance(request,dict):
        raise CorpusError("invalid_enrollment_request")
    scope=checked_scope(request.get("account"))
    credential=_credential(request.get("credential_file"))
    token_path=_private_parent(request.get("token_file"))
    if os.path.lexists(token_path):
        raise CorpusError("token_destination_exists",409)
    roots,expected=_bindings(scope,request)
    lifetime=_duration(request)
    taxonomy=_boolean(request,"taxonomy")
    mappings=_boolean(request,"taxonomy_mappings")
    if mappings and not taxonomy:
        raise CorpusError("taxonomy_grant_required")
    media_hosts=request.get("media_hosts",[])
    cookie_hosts=request.get("cookie_hosts",["www.terabox.com"])
    if (not isinstance(media_hosts,list) or not isinstance(cookie_hosts,list) or
        len(media_hosts)>64 or len(cookie_hosts)>16 or
        any(not isinstance(x,str) or not x for x in media_hosts+cookie_hosts)):
        raise CorpusError("invalid_provider_host")
    account=dict(credential_file=credential,media_hosts=media_hosts,cookie_hosts=cookie_hosts)
    # Validate the exact provider allowlist regardless of injected test reader.
    TeraBoxReader(scope,account)
    with _edit(config_path) as (config,save):
        accounts=config.setdefault("accounts",{})
        if not isinstance(accounts,dict) or scope in accounts:
            raise CorpusError("existing_account_use_grant_or_refresh",409)
        # A local user has supplied the actual existing Nexus namespace;
        # verify its selected folder identities through the new session.
        accounts[scope]=account
        checked=_roots(config,dict(roots=roots),reader_factory)
        if any(expected[r["path"]]!=r["provider_directory_id"] for r in checked):
            raise CorpusError("canonical_root_conflict",409)
        token=secrets.token_urlsafe(48)
        grant=dict(grant_id=str(uuid.uuid4()),token_sha256=_token_hash(token),
            expires_at=int(time.time())+lifetime,revoked=False,roots=checked,
            taxonomy=taxonomy,taxonomy_mappings=mappings,previous_credentials=[])
        _secret_file(token_path,token,False)
        config.setdefault("grants",[]).append(grant)
        save()
        return dict(account_enrolled=True,account=scope,grant_id=grant["grant_id"],
                    expires_at=grant["expires_at"],verified_root_count=len(checked),
                    original_access_tested=False)

def refresh(config_path,request,reader_factory=TeraBoxReader):
    if not isinstance(request,dict):
        raise CorpusError("invalid_enrollment_request")
    scope=checked_scope(request.get("account"))
    credential=_credential(request.get("credential_file"))
    with _edit(config_path) as (config,save):
        account=config.get("accounts",{}).get(scope)
        if not isinstance(account,dict):
            raise CorpusError("account_not_authorized",403)
        updated={**account,"credential_file":credential}
        TeraBoxReader(scope,updated)
        reader=reader_factory(scope,updated)
        bindings={}
        for grant in config.get("grants",[]):
            if grant.get("revoked") or grant.get("expires_at",0)<=time.time():
                continue
            for binding in grant.get("roots",[]):
                if binding.get("account")!=scope:
                    continue
                path=cloud_path(binding.get("path"))
                expected=binding.get("provider_directory_id")
                if not expected or path=="/" or (path in bindings and bindings[path]!=expected):
                    raise CorpusError("canonical_root_binding_required",409)
                bindings[path]=expected
        if not bindings:
            raise CorpusError("no_active_verified_root_binding",409)
        for path,expected in bindings.items():
            value=reader.directory_identity(path)
            if value.get("asset_id")!=expected or value.get("path")!=path or value.get("folder") is not True:
                raise CorpusError("canonical_root_conflict",409)
        config["accounts"][scope]=updated
        save()
        return dict(provider_session_refreshed=True,verified_root_count=len(bindings),
                    account=scope,permissions_changed=False)

def main():
    parser=argparse.ArgumentParser(description="One-time local Nexus provider enrollment and legitimate session replacement")
    parser.add_argument("--config",required=True)
    parser.add_argument("command",choices=["enroll","refresh"])
    parser.add_argument("--request-file",required=True)
    args=parser.parse_args()
    try:
        request=json.loads(private_file(args.request_file,64*1024))
        result={"enroll":enroll,"refresh":refresh}[args.command](args.config,request)
        print(json.dumps(result,ensure_ascii=False))
    except (CorpusError,KeyError,ValueError,TypeError,OSError) as error:
        print(json.dumps({"error":error.code if isinstance(error,CorpusError) else "provider_enrollment_failed"}),
            file=__import__("sys").stderr)
        raise SystemExit(2)

if __name__=="__main__":
    main()
