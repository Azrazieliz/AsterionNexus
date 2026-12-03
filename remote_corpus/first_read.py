"""Live original-only smoke test for an already provisioned Nexus host.

No knowledge database required. Uses a verified folder grant or the existing explicit account-wide read grant.
No provider credentials, signed links, asset IDs, file paths or media are
emitted. The test does not discover or extract credentials from any app.
"""
import argparse
import json
from pathlib import Path
from .acceptance import verify_original
from .provider import CorpusError, MAX_RANGE, cloud_path, private_file
from .service import Gateway

MAX_BYTES=32*1024*1024
SUPPORTED={"image/png","image/jpeg","image/gif","image/webp","image/bmp"}

class LocalClient:
    def __init__(self,gateway,token):
        self.gateway,self.token=gateway,token
    def range(self,asset,offset,length):
        body={k:asset[k] for k in ("account","asset_id","revision","path")}
        body.update(offset=offset,length=length)
        data,confirmed,actual_offset=self.gateway.run(self.token,"/v1/original",body)
        if actual_offset!=offset or confirmed["revision"]!=asset["revision"] or len(data)!=length:
            raise CorpusError("original_range_mismatch",502)
        return data
    def iter_original(self,asset,offset=0):
        while offset<asset["size_bytes"]:
            chunk=self.range(asset,offset,min(MAX_RANGE,asset["size_bytes"]-offset))
            offset+=len(chunk)
            yield chunk

def verify(gateway,token,root,max_pages=12,account=None):
    root=cloud_path(root)
    scopes=gateway.run(token,"/v1/scopes",{})
    accounts=set()
    for binding in scopes.get("roots",[]):
        if "read" not in binding.get("permissions",[]):
            continue
        if account is not None and binding.get("account")!=account:
            continue
        pinned=binding.get("path")==root and binding.get("provider_directory_id")
        account_wide=binding.get("path")=="/" and binding.get("account_wide_read") is True
        if pinned or account_wide:
            accounts.add(binding["account"])
    if len(accounts)!=1:
        raise CorpusError("verified_root_not_unique_or_absent",409)
    account=accounts.pop()
    cursor=None
    for _ in range(max_pages):
        body=dict(account=account,root=root,recursive=True,media="image",limit=25)
        if cursor:body["cursor"]=cursor
        page=gateway.run(token,"/v1/list",body)
        if page.get("state")=="rate_limited":
            raise CorpusError("provider_rate_limited",429,page.get("retry_after_seconds") or 30)
        for item in page.get("items",[]):
            if (item.get("mime") not in SUPPORTED or not item.get("provider_md5")
                or not 2<=item["size_bytes"]<=MAX_BYTES):
                continue
            request={k:item[k] for k in ("account","asset_id","revision","path")}
            asset=gateway.run(token,"/v1/asset",request)
            proof=verify_original(LocalClient(gateway,token),asset,MAX_BYTES)
            return dict(state="passed",direct_original=True,phone_relay_used=False,
                        original_bytes_retrieved=proof["bytes"],width=proof["width"],
                        height=proof["height"],provider_checksum_verified=proof["provider_checksum_verified"],
                        registry_checksum_verified=proof["registry_checksum_verified"],
                        resumed_offset=proof["resumed_offset"],knowledge_required=False)
        cursor=page.get("next_cursor")
        if not cursor:break
    raise CorpusError("no_checksum_bound_original_in_bounded_listing",409)

def main():
    parser=argparse.ArgumentParser(description="Live selected original smoke test, no indexing")
    parser.add_argument("--config",required=True)
    parser.add_argument("--token-file",required=True)
    parser.add_argument("--root",required=True)
    parser.add_argument("--account",help="Select the account namespace when multiple grants cover the request")
    args=parser.parse_args()
    try:
        token=private_file(args.token_file,512).decode("ascii").strip()
        print(json.dumps(verify(Gateway(args.config),token,args.root)))
    except (CorpusError,OSError,ValueError,TypeError) as error:
        print(json.dumps(dict(state="blocked",error=error.code if isinstance(error,CorpusError)
                         else "private_host_configuration_error",
                         retry_after_seconds=error.retry_after if isinstance(error,CorpusError) else None,
                         provider_errno=error.provider_errno if isinstance(error,CorpusError) else None,
                         provider_operation=error.provider_operation if isinstance(error,CorpusError) else None)))
        raise SystemExit(2)
if __name__=="__main__":
    main()
