"""Private RC08 live acceptance runner for an already provisioned gateway.

The two explicitly selected originals are streamed into bounded memory;
no original mirror or private media receipt is written to the source repo.
This is not a phone-control command. Phone-unavailable observation is a
separate operator attestation, not inferred from a successful HTTP request.
"""
import argparse
import hashlib
import hmac
import json
import os
import struct
import time
from pathlib import Path
from .client import Client,asset_identity,_checkpoint
from .provider import CorpusError,SHA256,checked_scope,cloud_path,integer,private_file,within

MAX_PREFIX=2*1024*1024
MAX_ACCEPTANCE_BYTES=512*1024*1024

def dimensions(data):
    """Read the actual original's encoded raster size, not a thumbnail.
    Unknown or unsupported formats fail; this is not a full image decoder.
    """
    if len(data)>=24 and data[:8]==b"\x89PNG\r\n\x1a\n" and data[12:16]==b"IHDR":
        w,h=struct.unpack(">II",data[16:24])
    elif len(data)>=10 and data[:6] in (b"GIF87a",b"GIF89a"):
        w,h=struct.unpack("<HH",data[6:10])
    elif len(data)>=26 and data[:2]==b"BM":
        dib=struct.unpack("<I",data[14:18])[0]
        if dib==12:
            w,h=struct.unpack("<HH",data[18:22])
        elif dib>=40:
            w,h=struct.unpack("<ii",data[18:26]);h=abs(h)
        else:
            raise CorpusError("original_dimension_format_unavailable",409)
    elif len(data)>=30 and data[:4]==b"RIFF" and data[8:12]==b"WEBP":
        if data[12:16]==b"VP8X":
            w=1+int.from_bytes(data[24:27],"little")
            h=1+int.from_bytes(data[27:30],"little")
        elif data[12:16]==b"VP8L" and data[20]==0x2f:
            bits=int.from_bytes(data[21:25],"little")
            w=1+(bits&0x3fff);h=1+((bits>>14)&0x3fff)
        elif data[12:16]==b"VP8 " and data[23:26]==b"\x9d\x01\x2a":
            w=int.from_bytes(data[26:28],"little")&0x3fff
            h=int.from_bytes(data[28:30],"little")&0x3fff
        else:
            raise CorpusError("original_dimension_format_unavailable",409)
    elif len(data)>=4 and data[:2]==b"\xff\xd8":
        i=2;w=h=0
        while i<len(data):
            if data[i]!=0xff:
                break
            while i<len(data) and data[i]==0xff:
                i+=1
            if i>=len(data): break
            marker=data[i];i+=1
            if marker in (0x01,0xd8) or 0xd0<=marker<=0xd7:
                continue
            if marker in (0xd9,0xda) or i+2>len(data): break
            length=int.from_bytes(data[i:i+2],"big")
            if length<2 or i+length>len(data): break
            if marker in (0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf) and length>=8:
                h=int.from_bytes(data[i+3:i+5],"big");w=int.from_bytes(data[i+5:i+7],"big")
                break
            i+=length
    else:
        raise CorpusError("original_dimension_format_unavailable",409)
    if not 0<w<=2**31-1 or not 0<h<=2**31-1:
        raise CorpusError("original_dimensions_unavailable",409)
    return w,h

def _fingerprint(token_file):
    return hashlib.sha256(private_file(token_file,512).strip()).hexdigest()

def _page_ok(page):
    if page.get("state")=="rate_limited":
        raise CorpusError("provider_rate_limited",429,page.get("retry_after_seconds") or 30)
    return page

def verify_original(client,asset,max_bytes,consume=None):
    identity=asset_identity(asset)
    size=identity["size_bytes"]
    if not (asset.get("mime") or "").startswith("image/") or not 2<=size<=max_bytes:
        raise CorpusError("acceptance_image_size_or_type_invalid")
    if not identity["provider_md5"] and not identity["sha256"]:
        raise CorpusError("independent_content_checksum_unavailable",409)
    # Read a prefix and resume from its exact offset, validating every
    # returned HTTP range/ETag/chunk hash in Client.range.
    offset=min(64*1024,size-1)
    first=client.range(asset,0,offset)
    if len(first)!=offset:
        raise CorpusError("original_incomplete",502)
    if consume is not None:
        consume(first)
    sha=hashlib.sha256(first);md5=hashlib.md5(first,usedforsecurity=False)
    prefix=bytearray(first[:MAX_PREFIX]);total=len(first)
    for chunk in client.iter_original(asset,offset=offset):
        total+=len(chunk)
        if total>size:
            raise CorpusError("original_incomplete",502)
        if consume is not None:
            consume(chunk)
        sha.update(chunk);md5.update(chunk)
        prefix.extend(chunk[:max(0,MAX_PREFIX-len(prefix))])
    if (total!=size or (identity["provider_md5"] and md5.hexdigest()!=identity["provider_md5"]) or
        (identity["sha256"] and sha.hexdigest()!=identity["sha256"])):
        raise CorpusError("original_integrity_mismatch",502)
    width,height=dimensions(prefix)
    knowledge=asset.get("knowledge") or {}
    stored_width,stored_height=knowledge.get("width"),knowledge.get("height")
    if (type(stored_width) is int and stored_width>0 and type(stored_height) is int and stored_height>0 and
        (width,height)!=(stored_width,stored_height)):
        raise CorpusError("stored_dimensions_require_review",409)
    return dict(asset_id=identity["asset_id"],revision=identity["revision"],bytes=total,
                sha256=sha.hexdigest(),md5=md5.hexdigest(),width=width,height=height,
                dimension_evidence="original_encoded_header_not_full_decode",
                resumed_offset=offset,provider_checksum_verified=identity["provider_md5"] is not None,
                registry_checksum_verified=identity["sha256"] is not None)

def _client(request,factory):
    return factory(request["origin"],request["token_file"],request.get("ca_file"))

def verify(request,client_factory=Client):
    if not isinstance(request,dict):
        raise CorpusError("invalid_acceptance_request")
    selected=request.get("selected")
    if not isinstance(selected,list) or len(selected)!=2 or any(not isinstance(x,dict) for x in selected) or {x.get("collection") for x in selected}!={"artwork","cosplay"}:
        raise CorpusError("explicit_artwork_and_cosplay_selection_required")
    grant_id=checked_scope(request.get("grant_id"))
    client=_client(request,client_factory)
    scopes=client.scopes()
    if scopes.get("grant_id")!=grant_id:
        raise CorpusError("acceptance_grant_identity_conflict",409)
    revision=scopes.get("knowledge_revision")
    if not isinstance(revision,str) or not SHA256.fullmatch(revision):
        raise CorpusError("knowledge_snapshot_unavailable",503)
    expires_at=integer(scopes.get("grant_expires_at"),"grant_expires_at",1)
    if expires_at<=time.time():
        raise CorpusError("acceptance_grant_expired",401)
    roots=scopes.get("roots",[])
    limit=integer(request.get("max_selected_image_bytes",128*1024*1024),"max_selected_image_bytes",2)
    if limit>MAX_ACCEPTANCE_BYTES:
        raise CorpusError("acceptance_size_limit")
    receipts=[];knowledge_candidates=[]
    identities=set()
    for selection in selected:
        account=checked_scope(selection.get("account"));root=cloud_path(selection.get("root"))
        path=cloud_path(selection.get("path"))
        if root=="/" or path==root or not within(path,root):
            raise CorpusError("acceptance_selection_outside_scope",403)
        bindings=[r for r in roots if r.get("account")==account and r.get("path")==root and
                  {"read","knowledge"}<=set(r.get("permissions",[])) and r.get("provider_directory_id")]
        if len(bindings)!=1:
            raise CorpusError("acceptance_verified_root_required",409)
        # Two actual, non-overlapping image pages with a signed cursor.
        first=_page_ok(client.list_page(account,root,media="image",limit=1))
        if not first.get("items") or not first.get("next_cursor"):
            raise CorpusError("live_pagination_not_demonstrated",409)
        second=_page_ok(client.list_page(account,root,first["next_cursor"],media="image",limit=1))
        if not second.get("items") or first["items"][0]["asset_id"]==second["items"][0]["asset_id"]:
            raise CorpusError("live_pagination_not_demonstrated",409)
        # Verify the stable ID independent of catalogue by resolving the
        # first page's real original. Do not scan hundreds of thousands of
        # unrelated files merely to prove this on the chosen later asset.
        first_id=first["items"][0]["asset_id"]
        resolved=_page_ok(client.resolve(account,root,first_id))
        if resolved.get("state")!="resolved" or len(resolved.get("items",[]))!=1 or resolved["items"][0]["asset_id"]!=first_id:
            raise CorpusError("live_stable_id_lookup_not_demonstrated",409)
        source_revision=selection.get("revision")
        if not isinstance(source_revision,str) or not SHA256.fullmatch(source_revision):
            raise CorpusError("original_identity_and_revision_required")
        asset=client.asset(account,asset_id=selection["asset_id"],path=path,revision=source_revision)
        if asset["asset_id"] in identities:
            raise CorpusError("distinct_selected_originals_required")
        identities.add(asset["asset_id"])
        receipt=verify_original(client,asset,limit)
        receipt["collection"]=selection["collection"];receipts.append(receipt)
        knowledge=asset.get("knowledge") or {}
        ratings=knowledge.get("ratings") or {};owner=ratings.get("owner") or {}
        if (knowledge.get("knowledge_status")=="indexed_binding" and knowledge.get("canonical_tags") and
            ratings.get("status")=="rated" and type(owner.get("score")) is int and 0<=owner["score"]<=100
            and owner.get("manual") is True and owner.get("source") and owner.get("revision") is not None):
            knowledge_candidates.append((account,asset,owner))
    if not knowledge_candidates:
        raise CorpusError("existing_owner_rating_and_tags_not_demonstrated",409)
    account,asset,owner=knowledge_candidates[0]
    selected_request=dict(asset_id=asset["asset_id"],revision=asset["revision"])
    body=dict(account=account,assets=[selected_request],knowledge_revision=revision)
    change=client.json("/v1/knowledge/changes",body)
    item=change.get("items",[None])[0]
    if not item or item.get("state")!="changed" or (item.get("knowledge",{}).get("ratings",{}).get("owner")!=owner):
        raise CorpusError("rating_revision_evidence_mismatch",409)
    selected_request["knowledge_etag"]=item["knowledge_etag"]
    same=client.json("/v1/knowledge/changes",body)
    if same["items"][0].get("state")!="unchanged":
        raise CorpusError("knowledge_delta_not_demonstrated",409)
    taxonomy=client.concepts("tag",limit=1,knowledge_revision=revision)
    if taxonomy.get("knowledge_revision")!=revision or not taxonomy.get("items") or not taxonomy.get("concept_revision"):
        raise CorpusError("taxonomy_revision_not_demonstrated",409)
    denied=request.get("denied_root")
    if not isinstance(denied,dict):
        raise CorpusError("explicit_denied_probe_required")
    denied_account=checked_scope(denied.get("account"));denied_path=cloud_path(denied.get("path"))
    if any(r.get("account")==denied_account and within(denied_path,r.get("path","")) for r in roots):
        raise CorpusError("denied_probe_is_authorized")
    try:
        client.list_page(denied_account,denied_path,limit=1)
    except CorpusError as error:
        if error.status!=403:
            raise
    else:
        raise CorpusError("unauthorized_folder_accessible",409)
    if client.scopes().get("knowledge_revision")!=revision:
        raise CorpusError("knowledge_snapshot_changed",409)
    attestation=request.get("phone_unavailable_attestation")
    if attestation is not None and (not isinstance(attestation,str) or not 1<=len(attestation)<=1000):
        raise CorpusError("invalid_operator_attestation")
    return dict(version=1,grant_id=grant_id,grant_expires_at=expires_at,
                token_fingerprint=_fingerprint(request["token_file"]),origin=client.base,
                verified_at_ms=time.time_ns()//1_000_000,knowledge_revision=revision,
                taxonomy_revision=taxonomy["concept_revision"],originals=receipts,
                owner_rating_evidence=dict(asset_id=asset["asset_id"],rating=owner,
                    knowledge_etag=item["knowledge_etag"]),
                unauthorized_root_denied=True,live_pagination_verified=True,
                stable_id_lookup_verified=True,knowledge_delta_verified=True,
                phone_unavailable_operator_attestation=attestation,
                credential_revocation_verified=False,rc08_complete=False)

def confirm_revocation(request,receipt,client_factory=Client):
    if (receipt.get("rc08_complete") or not isinstance(receipt.get("originals"),list) or
        len(receipt["originals"])!=2 or request.get("grant_id")!=receipt.get("grant_id") or
        not hmac.compare_digest(_fingerprint(request["token_file"]),receipt.get("token_fingerprint",""))):
        raise CorpusError("acceptance_receipt_conflict",409)
    admin=json.loads(private_file(request["revocation_receipt_file"],64*1024))
    if (admin.get("grant_id")!=receipt["grant_id"] or admin.get("revoked") is not True or
        type(admin.get("revoked_at")) is not int or
        not receipt["verified_at_ms"]//1000<=admin["revoked_at"]<receipt["grant_expires_at"] or
        time.time()>=receipt["grant_expires_at"]):
        raise CorpusError("verified_revocation_receipt_required",409)
    client=_client(request,client_factory)
    if client.base!=receipt["origin"]:
        raise CorpusError("acceptance_origin_conflict",409)
    try:
        client.scopes()
    except CorpusError as error:
        if error.status!=401:
            raise
    else:
        raise CorpusError("revoked_credential_still_accepted",409)
    return dict(receipt,credential_revocation_verified=True,revocation_verified_at_ms=time.time_ns()//1_000_000,
                rc08_complete=bool(receipt.get("phone_unavailable_operator_attestation")))

def main():
    parser=argparse.ArgumentParser(description="Private Nexus RC08 original/knowledge acceptance; selected authorized images only")
    parser.add_argument("command",choices=["verify","confirm-revocation"])
    parser.add_argument("--request-file",required=True)
    parser.add_argument("--receipt-file",required=True)
    args=parser.parse_args()
    try:
        request=json.loads(private_file(args.request_file,64*1024))
        path=Path(args.receipt_file).absolute()
        if args.command=="verify":
            if os.path.lexists(path):
                raise CorpusError("acceptance_receipt_exists",409)
            result=verify(request)
        else:
            result=confirm_revocation(request,json.loads(private_file(path,256*1024)))
        _checkpoint(path,result)
        print(json.dumps(dict(receipt_saved=True,rc08_complete=result["rc08_complete"],
            selected_originals_verified=len(result["originals"]),
            credential_revocation_verified=result["credential_revocation_verified"])))
    except (CorpusError,KeyError,ValueError,TypeError,OSError) as error:
        print(json.dumps({"error":error.code if isinstance(error,CorpusError) else "acceptance_failed",
                          "retry_after_seconds":error.retry_after if isinstance(error,CorpusError) else None}),
              file=__import__("sys").stderr)
        raise SystemExit(2)
if __name__=="__main__":
    main()
