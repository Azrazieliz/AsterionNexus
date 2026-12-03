"""Read existing Nexus SQLite stores; never create or rebuild an index.
The operator provisions a consistent, approved read-only snapshot on the
trusted host. Stale or missing bindings are explicit, not inferred.
"""
from pathlib import Path
from contextlib import contextmanager
import math
import sqlite3
import json
from . import securefs
from .provider import CorpusError,digest,within,MD5,SHA256,entry,integer,cloud_path

@contextmanager
def open_readonly(path):
    if not path:
        raise CorpusError("knowledge_store_unavailable",503)
    if securefs.WINDOWS:
        # Windows ACLs, including the parent, must be verified before
        # opening a provisioned knowledge database with SQLite.
        try:
            securefs.check_file(path)
        except OSError:
            raise CorpusError("knowledge_store_unavailable",503) from None
    uri=Path(path).resolve().as_uri()+"?mode=ro"
    try:
        db=sqlite3.connect(uri,uri=True,timeout=2)
        db.row_factory=sqlite3.Row
        db.execute("PRAGMA query_only=ON")
    except sqlite3.Error:
        raise CorpusError("knowledge_store_unavailable",503) from None
    try:
        yield db
    finally:
        db.close()

class Knowledge:
    def __init__(self,config):
        self.config=config or {}

    def revision(self):
        # This is the identity of the provisioned immutable DB set, not a
        # pretend provider-side snapshot. Include WAL/file changes so
        # cursors cannot silently continue on a different database set.
        if not self.config.get("snapshot_id"):
            return None
        values=[self.config["snapshot_id"]]
        for kind in ("catalogue","registry","fusion"):
            path=self.config.get(kind)
            if path:
                for suffix in ("","-wal"):
                    try:
                        st=Path(path+suffix).stat()
                        values.append((kind,suffix,st.st_dev,st.st_ino,st.st_size,st.st_mtime_ns))
                    except FileNotFoundError:
                        if not suffix:
                            raise CorpusError("knowledge_store_unavailable",503)
        return digest(values)

    def resolve(self,scope,object_id,roots):
        paths=set()
        # Existing registry and index locate a provider object by its
        # native account/fs_id pair. A live filemetas check still follows.
        for key in ("registry","catalogue"):
            if not self.config.get(key):
                continue
            with open_readonly(self.config[key]) as db:
                if key=="registry":
                    rows=db.execute("SELECT path FROM remote_locations WHERE account=? AND fs_id=?",
                                    (scope,int(object_id)))
                else:
                    rows=db.execute("""SELECT o.path FROM objects o JOIN accounts a
                        ON a.scope=o.scope AND a.active=o.generation
                        WHERE o.scope=? AND o.fs_id=? AND o.folder=0 LIMIT 3""",
                        (scope,int(object_id)))
                for row in rows:
                    if any(within(row["path"],r) for r in roots):
                        paths.add(row["path"])
        if len(paths)!=1:
            raise CorpusError("asset_path_hint_required" if not paths else "asset_binding_conflict",409)
        return paths.pop()

    def asset(self,asset):
        result=dict(knowledge_status="store_unavailable",knowledge_revision=self.revision(),
                    core_image_id=None,canonical_tags=None,subjects=None,
                    characters=None,series=None,creators=None,review_decisions=None,
                    subject_regions=None,subject_region_source=None,forms=None,
                    ratings=dict(owner=None,registry=None,core=None,
                                 predicted_preference=None,technical_quality=None,
                                 content_classification=None,status="unknown"),
                    width=None,height=None,video_duration_ms=None,video_duration_provenance=None,frame_timing=None,
                    wd_vit=None,native_tagger=None,visual_features=None,usage_authorization=None,
                    source_provenance=None,fingerprint=None,collections=None,encoder_features=None)
        if not self.config.get("snapshot_id"):
            return result
        scope=asset["account"]
        oid=int(asset["object_id"])
        size=asset["size_bytes"]
        md5=asset["provider_md5"]
        ratings=result["ratings"]
        if self.config.get("registry") and md5:
            with open_readonly(self.config["registry"]) as db:
                row=db.execute("""SELECT p.sha256,p.verified_at,r.score,r.updated_at
                    FROM remote_content_proofs p JOIN originals o ON o.sha256=p.sha256
                    LEFT JOIN file_ratings r ON r.sha256=p.sha256
                    WHERE p.account=? AND p.fs_id=? AND p.bytes=? AND p.md5=?
                    AND o.byte_length=?""",(scope,oid,size,md5,size)).fetchone()
                if row and SHA256.fullmatch(row["sha256"]):
                    asset["sha256"]=row["sha256"]
                    asset["verification"]="existing_verified_remote_sha256"
                    asset["verified_at_ms"]=row["verified_at"]
                    result["source_provenance"]=dict(provider=asset["provider"],account=scope,
                        asset_id=asset["asset_id"],verified_at_ms=row["verified_at"],
                        proof="nexus.remote_content_proofs")
                    if (asset.get("mime") or "").startswith("video/") and db.execute(
                            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='playback_progress'").fetchone():
                        timing=db.execute("SELECT duration_ms,updated_at FROM playback_progress WHERE sha256=?",
                                          (row["sha256"],)).fetchone()
                        if timing and type(timing["duration_ms"]) is int and timing["duration_ms"]>0:
                            result["video_duration_ms"]=timing["duration_ms"]
                            result["video_duration_provenance"]=dict(source="nexus.playback_progress",
                                revision=timing["updated_at"],sha256=row["sha256"])
                    if type(row["score"]) is int and 0<=row["score"]<=100:
                        ratings["registry"]=dict(score=row["score"],source="nexus.file_ratings",
                                                 manual=True,revision=row["updated_at"])
                    elif row["score"] is None:
                        ratings["registry"]=dict(score=None,source="nexus.file_ratings",manual=True,revision=None)
        if self.config.get("fusion"):
            with open_readonly(self.config["fusion"]) as db:
                row=db.execute("""SELECT i.image_id,i.width,i.height,i.size_bytes,i.modified_at_ms,
                    b.checksum,p.rating,p.metadata_json,p.updated_at_ms
                    FROM nexus_artwork_catalog_bindings b JOIN images i ON i.image_id=b.image_id
                    JOIN nexus_artwork_catalog_accounts a ON a.account=b.account
                    LEFT JOIN fusion_image_profiles p ON p.image_id=i.image_id
                    WHERE b.account=? AND b.remote_id=? AND b.authorized=1 AND b.conflicted=0
                    AND a.authorized=1 AND i.active=1
                    AND NOT EXISTS(SELECT 1 FROM nexus_artwork_catalog_exclusions e WHERE e.image_id=i.image_id)
                    LIMIT 2""",(scope,oid)).fetchall()
                if len(row)>1:
                    result["knowledge_status"]="binding_conflict"
                elif row:
                    row=row[0]
                    if (not md5 or row["checksum"].lower()!=md5 or row["size_bytes"]!=size
                            or row["modified_at_ms"]!=asset["modified_at_ms"]):
                        result["knowledge_status"]="stale_or_unverified_binding"
                    else:
                        image_id=row["image_id"]
                        result.update(knowledge_status="indexed_binding",core_image_id=image_id,
                                      width=row["width"],height=row["height"])
                        def rows(sql):
                            return [dict(r) for r in db.execute(sql,(image_id,))]
                        result["canonical_tags"]=rows("""SELECT tag_id,tag_name,tag_scope,confidence,source,added_at_ms
                            FROM fusion_image_canonical_tags WHERE image_id=? ORDER BY tag_id,tag_scope""")
                        result["subjects"]=rows("""SELECT subject_id,subject_index,prominence,observations_json,candidates_json,
                            resolved_character_id,resolution_confidence,status,updated_at_ms
                            FROM fusion_image_subjects WHERE image_id=? ORDER BY subject_index""")
                        result["characters"]=rows("SELECT character_id,confidence,source,added_at_ms FROM fusion_image_characters WHERE image_id=? ORDER BY character_id")
                        result["series"]=rows("SELECT series_code,confidence,source,added_at_ms FROM fusion_image_series WHERE image_id=? ORDER BY series_code")
                        result["creators"]=rows("SELECT artist_id,confidence,source,added_at_ms FROM fusion_image_artists WHERE image_id=? ORDER BY artist_id")
                        result["review_decisions"]=rows("SELECT review_type,cause,status,correction_json FROM fusion_review_decisions WHERE image_id=? ORDER BY review_type,cause")
                        try:
                            metadata=json.loads(row["metadata_json"] or "{}")
                        except (ValueError,TypeError):
                            metadata={}
                        if not isinstance(metadata,dict):
                            metadata={}
                        explicit=metadata.get("precision_overall_set")
                        # The Fusion profile preserves precision_overall_score
                        # separately from its legacy artwork/star rating.
                        score=metadata.get("precision_overall_score")
                        if explicit is True and type(score) is int and 0<=score<=100:
                            ratings["core"]=dict(score=score,manual=True,source="fusion.precision_overall",
                                revision=metadata.get("precision_overall_updated_at_ms"))
                        elif explicit is False:
                            ratings["core"]=dict(score=None,manual=True,source="fusion.precision_overall",
                                revision=metadata.get("precision_overall_updated_at_ms"))
                        # Never interpret a legacy default rating=0 as owner zero.
                        raw_quality=metadata.get("aesthetic_score")
                        if type(raw_quality) in (int,float) and math.isfinite(raw_quality):
                            ratings["technical_quality"]=dict(raw_score=raw_quality,
                                source=metadata.get("aesthetic_model_source"),scale="native_raw")
                            stars=metadata.get("automatic_artwork_rating")
                            if type(stars) is int and 1<=stars<=5:
                                ratings["technical_quality"]["automatic_artwork_stars"]=stars
                        # Content classification is not artistic appreciation.
                        content_tags=[tag for tag in result["canonical_tags"] if tag["tag_scope"]=="content_rating"]
                        if content_tags:
                            ratings["content_classification"]=content_tags
                        result["subject_regions"]=metadata.get("native_subject_regions")
                        result["subject_region_source"]=metadata.get("native_subject_region_source")
                        model=metadata.get("native_tagger_model_id")
                        if isinstance(model,str) and model.strip():
                            # Actual stored model provenance/observations only.
                            # A model ID is not a model weight/version receipt.
                            result["native_tagger"]=dict(model_id=model,model_version=None,
                                family_coverage=metadata.get("taxonomy_family_coverage"),
                                deferred_scored_tags=metadata.get("taxonomy_deferred_tags"),
                                content_rating_head=metadata.get("native_content_rating_head"),
                                unmapped_labels=metadata.get("native_tagger_unmapped_labels"),
                                subject_family_coverage=metadata.get("native_subject_family_coverage"))
                            # Do not call another native tagger WD-ViT.
                            if "wd" in model.lower() and "vit" in model.lower():
                                result["wd_vit"]=result["native_tagger"]
                        result["visual_features"]=metadata.get("artwork_visual_features_v1")
                        from .asset_evidence import image_evidence
                        result.update(image_evidence(db,image_id,asset,result["characters"]))
                else:
                    result["knowledge_status"]="not_indexed_in_snapshot"
        elif self.config.get("registry"):
            result["knowledge_status"]="registry_only"
        evidence=[ratings[k] for k in ("core","registry") if ratings[k] is not None]
        actual=[x for x in evidence if x["score"] is not None]
        if len({x["score"] for x in actual})>1:
            ratings["status"]="owner_rating_conflict"
        elif actual:
            # A Core explicit clear newer than another persisted rating is
            # reviewable, not silently replaced or interpreted as zero.
            clear=ratings["core"]
            if clear and clear["score"] is None and clear["revision"] is not None:
                ratings["status"]="owner_rating_conflict"
            else:
                ratings["owner"]=actual[0]
                ratings["status"]="rated"
        elif evidence:
            ratings["status"]="unrated"
        return result

    def snapshot_asset(self,scope,object_id,read_roots,knowledge_roots):
        """Locate a selected identity in the existing active catalogue.
        No provider request; a missing row is not evidence of deletion.
        Never return a path outside the intersection of current grants.
        """
        if not self.config.get("catalogue") or not self.revision():
            raise CorpusError("catalogue_snapshot_unavailable",503)
        object_id=integer(object_id,"object_id",1)
        with open_readonly(self.config["catalogue"]) as db:
            rows=db.execute("""SELECT o.path,o.name,o.kind,o.size,o.modified,o.checksum,o.fs_id
                FROM objects o JOIN accounts a ON a.scope=o.scope AND a.active=o.generation
                WHERE o.scope=? AND a.active>0 AND o.fs_id=? AND o.folder=0 LIMIT 3""",
                (scope,object_id)).fetchall()
        allowed=[r for r in rows if any(within(r["path"],root) for root in read_roots)
                 and any(within(r["path"],root) for root in knowledge_roots)]
        if len(rows)!=1 or len(allowed)!=1:
            return None
        row=allowed[0]
        # FgCloudRevision: provider seconds, catalogue milliseconds,
        # with historical modern Unix-second values still supported.
        modified=integer(row["modified"],"modified")
        if 1_000_000_000<=modified<100_000_000_000:
            seconds=modified
        elif modified%1000==0:
            seconds=modified//1000
        else:
            raise CorpusError("catalogue_revision_unit_unknown",409)
        return entry(scope,dict(path=cloud_path(row["path"]),server_filename=row["name"],
            fs_id=row["fs_id"],size=row["size"],server_mtime=seconds,md5=row["checksum"],isdir=0))

    def selected_changes(self,scope,requests,read_roots,knowledge_roots):
        """Compare per-asset knowledge fingerprints, not global snapshot
        timestamps. A rating edit/clear or changed tag is visible even if
        the original media revision stays unchanged.
        """
        revision=self.revision()
        if not revision or not self.config.get("catalogue"):
            raise CorpusError("catalogue_snapshot_unavailable",503)
        items=[]
        prefix="terabox:"+scope+":"
        for request in requests:
            if not isinstance(request,dict):
                raise CorpusError("invalid_asset_request")
            asset_id=request.get("asset_id")
            previous=request.get("knowledge_etag")
            source_revision=request.get("revision")
            if (not isinstance(asset_id,str) or not asset_id.startswith(prefix) or
                not isinstance(source_revision,str) or not SHA256.fullmatch(source_revision) or
                (previous is not None and (not isinstance(previous,str) or not SHA256.fullmatch(previous)))):
                raise CorpusError("invalid_knowledge_request")
            object_id=integer(asset_id[len(prefix):],"object_id",1)
            if asset_id!=prefix+str(object_id):
                raise CorpusError("invalid_asset_request")
            value=self.snapshot_asset(scope,object_id,read_roots,knowledge_roots)
            if value is None:
                # Avoid distinguishing unauthorized locations from absent or
                # conflicting bindings; never infer a deletion from an index.
                items.append(dict(asset_id=asset_id,state="not_available_in_authorized_snapshot"))
                continue
            if value["revision"]!=source_revision:
                items.append(dict(asset_id=asset_id,state="source_revision_changed",
                                  current_revision=value["revision"]))
                continue
            data=self.asset(value)
            if data["knowledge_status"] in ("store_unavailable","binding_conflict","stale_or_unverified_binding"):
                items.append(dict(asset_id=asset_id,state=data["knowledge_status"]))
                continue
            # A global publication timestamp alone must not make all assets
            # appear changed. Include exact asset/hash evidence and actual
            # knowledge including owner rating provenance and clear state.
            stable={k:v for k,v in data.items() if k!="knowledge_revision"}
            etag=digest([value["asset_id"],value["revision"],value["sha256"],
                         value["verification"],stable])
            item=dict(asset_id=asset_id,revision=value["revision"],knowledge_etag=etag,
                      state="unchanged" if etag==previous else "changed")
            if etag!=previous:
                item.update(asset=value,knowledge=data)
            items.append(item)
        if self.revision()!=revision:
            raise CorpusError("knowledge_snapshot_changed",409)
        return dict(version="1",knowledge_revision=revision,items=items,
                    consistency="existing_catalogue_snapshot_selected_delta")

    def indexed_page(self,scope,root,after,limit,media):
        if not self.revision() or not self.config.get("catalogue"):
            raise CorpusError("catalogue_snapshot_unavailable",503)
        with open_readonly(self.config["catalogue"]) as db:
            account=db.execute("SELECT active,building,completed_at FROM accounts WHERE scope=?",(scope,)).fetchone()
            if not account or account["active"]<=0:
                raise CorpusError("catalogue_generation_unavailable",503)
            filters=["o.scope=?","o.generation=?","o.path>?",
                     "(o.path=? OR substr(o.path,1,length(?)+1)=?||'/')","o.folder=0"]
            args=[scope,account["active"],after,root,root,root]
            if media in ("image","video"):
                filters.append("o.kind=?");args.append(media)
            args.append(limit+1)
            rows=db.execute("""SELECT o.path,o.name,o.kind,o.size,o.modified,o.checksum,o.fs_id
                FROM objects o WHERE """+" AND ".join(filters)+" ORDER BY o.path LIMIT ?",args).fetchall()
            return dict(generation=account["active"],rows=[dict(r) for r in rows[:limit]],
                        more=len(rows)>limit,completed_at_ms=account["completed_at"],
                        building=bool(account["building"]))

    def taxonomy(self,after,limit):
        if not self.revision() or not self.config.get("fusion"):
            raise CorpusError("taxonomy_store_unavailable",503)
        with open_readonly(self.config["fusion"]) as db:
            db.execute("BEGIN")
            revision=db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()
            if not revision:
                raise CorpusError("taxonomy_revision_unavailable",503)
            rows=db.execute("""SELECT tag_id,canonical_name,category,parent_tag_id,updated_at_ms
                FROM fusion_tags WHERE tag_id>? ORDER BY tag_id LIMIT ?""",(after,limit+1)).fetchall()
            tags=[]
            for row in rows[:limit]:
                tag=dict(row)
                tag["aliases"]=[dict(a) for a in db.execute("""SELECT alias_id,alias_value,locale
                    FROM fusion_tag_aliases WHERE tag_id=? ORDER BY alias_id""",(tag["tag_id"],))]
                tags.append(tag)
            return dict(namespace="nexus.fusion",revision=revision[0],items=tags,more=len(rows)>limit)

    def taxonomy_changes(self,previous,after,limit):
        """Compare two existing immutable Nexus knowledge publications.
        Keyset across the union of canonical IDs; alias edits and deletions
        are represented, without creating or updating either taxonomy.
        """
        current_revision,old_revision=self.revision(),previous.revision()
        if not current_revision or not old_revision or not self.config.get("fusion") or not previous.config.get("fusion"):
            raise CorpusError("taxonomy_snapshot_unavailable",503)
        with open_readonly(self.config["fusion"]) as current, open_readonly(previous.config["fusion"]) as old:
            def read_revision(db):
                row=db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()
                if not row:
                    raise CorpusError("taxonomy_revision_unavailable",503)
                return row[0]
            current.execute("BEGIN")
            old.execute("BEGIN")
            from_taxonomy,to_taxonomy=read_revision(old),read_revision(current)
            def ids(db):
                return [r[0] for r in db.execute("SELECT tag_id FROM fusion_tags WHERE tag_id>? ORDER BY tag_id LIMIT ?",(after,limit+1))]
            combined=sorted(set(ids(current))|set(ids(old)))
            selected=combined[:limit]
            def tag(db,tag_id):
                row=db.execute("""SELECT tag_id,canonical_name,category,parent_tag_id,updated_at_ms
                    FROM fusion_tags WHERE tag_id=?""",(tag_id,)).fetchone()
                if row is None:
                    return None
                value=dict(row)
                value["aliases"]=[dict(a) for a in db.execute("""SELECT alias_id,alias_value,locale
                    FROM fusion_tag_aliases WHERE tag_id=? ORDER BY alias_id""",(tag_id,))]
                return value
            changes=[]
            for tag_id in selected:
                before,after_value=tag(old,tag_id),tag(current,tag_id)
                if before==after_value:
                    continue
                if after_value is None:
                    changes.append(dict(tag_id=tag_id,operation="remove"))
                else:
                    changes.append(dict(tag_id=tag_id,operation="upsert",tag=after_value))
        if self.revision()!=current_revision or previous.revision()!=old_revision:
            raise CorpusError("knowledge_snapshot_changed",409)
        return dict(namespace="nexus.fusion",from_knowledge_revision=old_revision,
                    to_knowledge_revision=current_revision,from_taxonomy_revision=from_taxonomy,
                    to_taxonomy_revision=to_taxonomy,items=changes,
                    last_scanned_id=selected[-1] if selected else after,more=len(combined)>limit,
                    consistency="two_existing_immutable_knowledge_snapshots")
