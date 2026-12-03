"""Versioned canonical concept views from the existing Fusion tables.

The native taxonomy counter only tracks tags and tag aliases. For all other
domains the actual immutable knowledge publication revision is authoritative.
No recognition records, paths to character sheets, or profile blobs are
rewritten or exposed as invented canonical data.
"""
import json
from .knowledge import open_readonly
from .provider import CorpusError

DOMAINS={
 "tag":("fusion_tags","tag_id","canonical_name,category,parent_tag_id,updated_at_ms"),
 "character":("fusion_characters","character_id","canonical_name,localized_name,romaji_name,primary_series_code,updated_at_ms,recognition_profile_json,metadata_json"),
 "series":("fusion_series","series_code","canonical_title,localized_title,franchise_id,parent_series_code,aliases_json,updated_at_ms"),
 "franchise":("fusion_franchises","franchise_id","display_name,parent_franchise_id,canonical_slug,updated_at_ms"),
 "creator":("fusion_artists","artist_id","display_name,aliases_json,updated_at_ms"),
 "outfit":("fusion_outfits","outfit_id","canonical_name,updated_at_ms"),
 "weapon":("fusion_weapons","weapon_id","canonical_name,updated_at_ms"),
}
LINEAGE_FIELDS=("entry_type","parent_character_id","identity_group_id",
                "workbook_relationship_type","workbook_relationship_target",
                "workbook_review_required","workbook_Validation","form_type","form_id")

def domain(kind):
    if not isinstance(kind,str) or kind not in DOMAINS:
        raise CorpusError("invalid_concept_kind")
    return DOMAINS[kind]

def has_table(db,table):
    return db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",(table,)).fetchone() is not None

def obj(value):
    try:
        x=json.loads(value or "{}")
        return x if isinstance(x,dict) else {}
    except (ValueError,TypeError):
        return {}

def strings(value):
    if isinstance(value,str):
        try:
            value=json.loads(value)
        except (ValueError,TypeError):
            return None
    if not isinstance(value,list) or any(not isinstance(x,str) for x in value):
        return None
    return value

def select_rows(db,table,columns,where,args,order,limit=256):
    if not has_table(db,table):
        return None
    return [dict(r) for r in db.execute("SELECT "+columns+" FROM "+table+
                 " WHERE "+where+" ORDER BY "+order+" LIMIT ?",(*args,limit+1))]

def lineage(metadata):
    # Only explicitly persisted fields. The defaults used for local ranking
    # are not a statement of the source workbook's identity/form data.
    return {key:metadata[key] for key in LINEAGE_FIELDS if key in metadata}

def concept(db,kind,key):
    table,id_field,fields=domain(kind)
    if not has_table(db,table):
        raise CorpusError("concept_domain_unavailable",503)
    row=db.execute("SELECT "+id_field+","+fields+" FROM "+table+" WHERE "+id_field+"=?",(key,)).fetchone()
    if row is None:
        return None
    value=dict(row)
    result=dict(namespace="nexus.fusion",kind=kind,id=value.pop(id_field),**value)
    if kind=="tag":
        aliases=select_rows(db,"fusion_tag_aliases","alias_id,alias_value,locale","tag_id=?",(key,),"alias_id")
        result["aliases"]=aliases[:256] if aliases is not None else None
        result["aliases_complete"]=aliases is not None and len(aliases)<=256
    if kind in ("series","creator"):
        result["aliases"]=strings(result.pop("aliases_json"))
    if kind=="character":
        profile=obj(result.pop("recognition_profile_json"))
        metadata=obj(result.pop("metadata_json"))
        aliases=select_rows(db,"fusion_character_aliases","alias_value","character_id=?",(key,),"alias_value")
        profile_aliases=strings(profile.get("aliases"))
        result["aliases"]=sorted(set((profile_aliases or [])+
                                [x["alias_value"] for x in (aliases or [])[:256]])) if profile_aliases is not None or aliases is not None else None
        result["aliases_complete"]=aliases is not None and len(aliases)<=256
        result["lineage"]=lineage(metadata)
        result["taxonomy_ids"]=strings(profile.get("taxonomy_ids"))
        result["outfit_ids"]=strings(profile.get("outfits"))
        result["weapon_ids"]=strings(profile.get("weapons"))
        features=select_rows(db,"fusion_character_features","feature_id,canonical_weight","character_id=?",(key,),"feature_id")
        result["canonical_features"]=features[:256] if features is not None else None
        result["canonical_features_complete"]=features is not None and len(features)<=256
        relations=select_rows(db,"fusion_character_series","series_code,relation_kind","character_id=?",(key,),"series_code")
        result["series_relationships"]=relations[:256] if relations is not None else None
        result["series_relationships_complete"]=relations is not None and len(relations)<=256
        # Asset paths remain private. Expose existing IDs/checksums only.
        sheets=select_rows(db,"fusion_character_sheets","sheet_asset_id,sha256,updated_at_ms","character_id=?",(key,),"sheet_asset_id")
        result["existing_nexus_sheet_refs"]=sheets[:256] if sheets is not None else None
        result["existing_nexus_sheet_refs_complete"]=sheets is not None and len(sheets)<=256
    if kind=="series":
        links=select_rows(db,"fusion_series_links","related_series_code,relation_kind,added_at_ms","series_code=?",(key,),"related_series_code")
        result["series_relationships"]=links[:256] if links is not None else None
        result["series_relationships_complete"]=links is not None and len(links)<=256
    return result

def _revision(db,kind,snapshot_revision):
    if kind=="tag":
        row=db.execute("SELECT revision FROM fusion_taxonomy_revision WHERE id=1").fetchone()
        if not row:
            raise CorpusError("taxonomy_revision_unavailable",503)
        return str(row[0])
    return snapshot_revision

def _ids(db,kind,after,limit):
    table,id_field,_=domain(kind)
    if not has_table(db,table):
        raise CorpusError("concept_domain_unavailable",503)
    return [r[0] for r in db.execute("SELECT "+id_field+" FROM "+table+
                          " WHERE "+id_field+">? ORDER BY "+id_field+" LIMIT ?",(after,limit+1))]

def page(knowledge,kind,after,limit):
    revision=knowledge.revision()
    if not revision:
        raise CorpusError("knowledge_snapshot_unavailable",503)
    with open_readonly(knowledge.config.get("fusion")) as db:
        db.execute("BEGIN")
        keys=_ids(db,kind,after,limit)
        data=[concept(db,kind,key) for key in keys[:limit]]
        domain_revision=_revision(db,kind,revision)
    if knowledge.revision()!=revision:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(namespace="nexus.fusion",kind=kind,knowledge_revision=revision,
                concept_revision=domain_revision,items=data,
                last_scanned_id=keys[min(len(keys),limit)-1] if keys else after,
                more=len(keys)>limit)

def changes(current,previous,kind,after,limit):
    new_rev,old_rev=current.revision(),previous.revision()
    if not new_rev or not old_rev:
        raise CorpusError("knowledge_snapshot_unavailable",503)
    with open_readonly(current.config.get("fusion")) as now, open_readonly(previous.config.get("fusion")) as old:
        now.execute("BEGIN");old.execute("BEGIN")
        keys=sorted(set(_ids(now,kind,after,limit))|set(_ids(old,kind,after,limit)))
        items=[]
        for key in keys[:limit]:
            before=concept(old,kind,key);value=concept(now,kind,key)
            if before!=value:
                items.append(dict(id=key,operation="remove" if value is None else "upsert",
                                  **({} if value is None else {"concept":value})))
        from_domain,to_domain=_revision(old,kind,old_rev),_revision(now,kind,new_rev)
    if current.revision()!=new_rev or previous.revision()!=old_rev:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(namespace="nexus.fusion",kind=kind,from_knowledge_revision=old_rev,
                to_knowledge_revision=new_rev,from_concept_revision=from_domain,
                to_concept_revision=to_domain,items=items,
                last_scanned_id=keys[min(len(keys),limit)-1] if keys else after,
                more=len(keys)>limit)
