"""Scope-checked adapters for existing content relationships and WD features.

Raw cached vectors are deliberately separate from population pages. No new
inference is run, and no local URI, signed URL or unrelated media identity is
returned. Verified hashes and recorded source hashes remain distinct.
"""
import base64
import math
import struct
from .concepts import has_table, obj, lineage
from .knowledge import open_readonly
from .provider import CorpusError, SHA256, MD5, integer, within, cloud_path

WIDTH=768
MAX_FEATURES=16

def _valid_sha(value):
    return isinstance(value,str) and SHA256.fullmatch(value) is not None

def fingerprint(db,image_id,asset):
    if not has_table(db,"fusion_image_fingerprints"):
        return None
    row=db.execute("""SELECT sha256,source_size_bytes,pixel_width,pixel_height,updated_at_ms
                     FROM fusion_image_fingerprints WHERE image_id=?""",(image_id,)).fetchone()
    if not row or not _valid_sha(row["sha256"]) or row["source_size_bytes"]!=asset["size_bytes"]:
        return None
    if asset.get("sha256") and asset["sha256"]!=row["sha256"]:
        raise CorpusError("stored_fingerprint_conflict",409)
    return dict(row)

def image_evidence(db,image_id,asset,characters):
    fp=fingerprint(db,image_id,asset)
    forms=None
    if characters is not None and has_table(db,"fusion_characters"):
        forms=[]
        for character in characters[:256]:
            row=db.execute("SELECT metadata_json FROM fusion_characters WHERE character_id=?",
                            (character["character_id"],)).fetchone()
            if row:
                fields=lineage(obj(row["metadata_json"]))
                forms.append(dict(character_id=character["character_id"],lineage=fields))
    collections=None
    if has_table(db,"fusion_collection_images") and has_table(db,"fusion_collections"):
        rows=db.execute("""SELECT ci.collection_id,ci.ordinal,ci.added_at_ms,c.collection_kind
                FROM fusion_collection_images ci JOIN fusion_collections c ON c.collection_id=ci.collection_id
                WHERE ci.image_id=? ORDER BY ci.collection_id LIMIT 257""",(image_id,)).fetchall()
        collections=dict(items=[dict(r) for r in rows[:256]],complete=len(rows)<=256)
    features=None
    if fp:
        features=dict(source_hash=fp["sha256"],source="fusion_image_fingerprints",whole_image=None,
                      cached_subject_count=None,cache_available=False)
        if has_table(db,"fusion_visual_search_index"):
            r=db.execute("""SELECT encoder_hash,updated_ms,length(feature) AS length FROM fusion_visual_search_index
                         WHERE image_id=? AND source_hash=?""",(image_id,fp["sha256"])).fetchone()
            if r and _valid_sha(r["encoder_hash"]) and r["length"]==WIDTH:
                features["whole_image"]=dict(encoder_hash=r["encoder_hash"],updated_at_ms=r["updated_ms"],
                                             format="signed_int8_maxabs_v1",dimensions=WIDTH)
        if has_table(db,"fusion_visual_feature_cache"):
            count=db.execute("""SELECT COUNT(*) FROM fusion_visual_feature_cache
                    WHERE image_id=? AND source_hash=? AND length(feature)=?""",
                    (image_id,fp["sha256"],WIDTH*4)).fetchone()[0]
            features["cached_subject_count"]=count
            features["cache_available"]=count>0
    return dict(fingerprint=fp,forms=forms,collections=collections,encoder_features=features)

def _authorized_snapshot(knowledge,scope,request,read_roots,knowledge_roots):
    prefix="terabox:"+scope+":"
    aid=request.get("asset_id")
    rev=request.get("revision")
    if not isinstance(aid,str) or not aid.startswith(prefix) or not _valid_sha(rev):
        raise CorpusError("asset_identity_and_revision_required")
    oid=integer(aid[len(prefix):],"object_id",1)
    if aid!=prefix+str(oid):
        raise CorpusError("invalid_asset_request")
    asset=knowledge.snapshot_asset(scope,oid,read_roots,knowledge_roots)
    if asset is None:
        raise CorpusError("asset_not_available_in_authorized_snapshot",404)
    if asset["revision"]!=rev:
        raise CorpusError("original_revision_changed",409)
    evidence=knowledge.asset(asset)
    return asset,evidence

def _vector(row,encoding,subject_index):
    data=row["feature"]
    if not isinstance(data,bytes) or not _valid_sha(row["encoder_hash"]):
        return None
    if encoding=="float32_le":
        if len(data)!=WIDTH*4:
            return None
        if not all(math.isfinite(x) for x in struct.unpack("<"+"f"*WIDTH,data)):
            return None
    elif len(data)!=WIDTH or not any(data):
        return None
    return dict(subject_index=subject_index,source_hash=row["source_hash"],encoder_hash=row["encoder_hash"],
                format=encoding,dimensions=WIDTH,encoding="base64",
                feature=base64.b64encode(data).decode("ascii"),updated_at_ms=row["updated_ms"])

def features_page(knowledge,scope,request,read_roots,knowledge_roots,after,limit):
    revision=knowledge.revision()
    asset,evidence=_authorized_snapshot(knowledge,scope,request,read_roots,knowledge_roots)
    if evidence["knowledge_status"]!="indexed_binding":
        raise CorpusError("visual_binding_unavailable",409)
    limit=min(MAX_FEATURES,limit)
    with open_readonly(knowledge.config.get("fusion")) as db:
        db.execute("BEGIN")
        fp=fingerprint(db,evidence["core_image_id"],asset)
        if fp is None:
            raise CorpusError("visual_fingerprint_unavailable",409)
        image_id=evidence["core_image_id"];source_hash=fp["sha256"]
        result=[];invalid=0;last=after;more=False
        # -2 is the stored whole-image quantized search vector, -1 is the
        # separate full-image cached raw vector; >=0 is native subject index.
        if after<-2 and has_table(db,"fusion_visual_search_index"):
            row=db.execute("""SELECT source_hash,encoder_hash,feature,updated_ms
                FROM fusion_visual_search_index WHERE image_id=? AND source_hash=?""",(image_id,source_hash)).fetchone()
            if row:
                value=_vector(row,"signed_int8_maxabs_v1",-2)
                if value is not None: result.append(value)
                else: invalid+=1
                last=-2
        if has_table(db,"fusion_visual_feature_cache"):
            rows=db.execute("""SELECT subject_index,source_hash,encoder_hash,feature,updated_ms
              FROM fusion_visual_feature_cache WHERE image_id=? AND source_hash=?
              AND subject_index>=-1 AND subject_index>? ORDER BY subject_index LIMIT ?""",
              (image_id,source_hash,last,limit+1)).fetchall()
            count=0
            for row in rows:
                if len(result)>=limit or count>=limit:
                    more=True;break
                last=row["subject_index"];count+=1
                value=_vector(row,"float32_le",last)
                if value is None: invalid+=1
                else: result.append(value)
    if knowledge.revision()!=revision:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(asset_id=asset["asset_id"],revision=asset["revision"],knowledge_revision=revision,
                source_hash=source_hash,source_hash_provenance="fusion_image_fingerprints",
                items=result,invalid_rows=invalid,last_scanned_subject=last,more=more)

def relations_page(knowledge,scope,request,read_roots,knowledge_roots,kind,after,limit):
    revision=knowledge.revision()
    asset,evidence=_authorized_snapshot(knowledge,scope,request,read_roots,knowledge_roots)
    sha=asset.get("sha256")
    if not sha:
        raise CorpusError("verified_content_hash_unavailable",409)
    if kind not in ("duplicate","source","derivative"):
        raise CorpusError("invalid_relation_kind")
    # Intersection of read and knowledge grants; use only the more-specific
    # path when one root contains the other. No unrelated SHA or path leaks.
    roots=sorted({b if within(b,a) else a for a in read_roots for b in knowledge_roots
                  if within(a,b) or within(b,a)})
    if not roots:
        raise CorpusError("folder_not_authorized",403)
    root_sql=" OR ".join("(r.path>=? AND r.path<?)" for _ in roots)
    args=[scope,after,int(asset["object_id"])]
    for root in roots:
        args.extend([root+"/",root+"0"])
    if kind=="duplicate":
        clause="r.sha256=?";args.append(sha)
    else:
        origin,peer=("output_sha","source_sha") if kind=="source" else ("source_sha","output_sha")
        clause="EXISTS(SELECT 1 FROM content_relations c WHERE c."+origin+"=? AND c."+peer+"=r.sha256)"
        args.append(sha)
    args.append(limit+1)
    with open_readonly(knowledge.config.get("registry")) as db:
        if not has_table(db,"remote_locations") or (kind!="duplicate" and not has_table(db,"content_relations")):
            raise CorpusError("relationship_store_unavailable",503)
        rows=db.execute("""SELECT r.fs_id,r.path,r.bytes,r.remote_md5,r.sha256,p.verified_at
             FROM remote_locations r JOIN remote_content_proofs p
             ON p.account=r.account AND p.fs_id=r.fs_id AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
             JOIN originals o ON o.sha256=r.sha256 AND o.byte_length=r.bytes
             WHERE r.account=? AND r.fs_id>? AND r.fs_id<>? AND ("""+root_sql+
             ") AND "+clause+" ORDER BY r.fs_id LIMIT ?",args).fetchall()
        items=[]
        for row in rows[:limit]:
            path=cloud_path(row["path"])
            if not any(within(path,r) for r in roots):
                raise CorpusError("relationship_scope_conflict",409)
            if not _valid_sha(row["sha256"]) or not isinstance(row["remote_md5"],str) or not MD5.fullmatch(row["remote_md5"]):
                continue
            record=dict(asset_id="terabox:"+scope+":"+str(row["fs_id"]),path=path,
                        sha256=row["sha256"],size_bytes=row["bytes"],provider_md5=row["remote_md5"],
                        verification="existing_verified_remote_sha256",verified_at_ms=row["verified_at"],
                        relation="same_exact_content" if kind=="duplicate" else kind)
            if kind!="duplicate":
                links=db.execute("SELECT DISTINCT kind,created_at FROM content_relations WHERE "+origin+"=? AND "+peer+"=? ORDER BY kind,created_at LIMIT 65",(sha,row["sha256"])).fetchall()
                record["recorded_relationships"]=[dict(r) for r in links[:64]]
                record["recorded_relationships_complete"]=len(links)<=64
            items.append(record)
    if knowledge.revision()!=revision:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(asset_id=asset["asset_id"],revision=asset["revision"],knowledge_revision=revision,
                items=items,last_scanned_id=rows[min(len(rows),limit)-1]["fs_id"] if rows else after,
                more=len(rows)>limit,consistency="existing_verified_registry_locations_not_live_availability")
