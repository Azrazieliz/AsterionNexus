"""Bounded population queries over the existing Nexus catalogue and knowledge.

No provider requests, recognition, new index, or local media copy. Both the
query and the delta feed use the catalogue's existing (scope,generation,path)
primary key, and pin the immutable publication revision across all pages.
Location tombstones describe snapshot membership, not deletion of originals.
"""
from .knowledge import open_readonly
from .provider import CorpusError, cloud_path, digest, entry, integer, within

SCAN_LIMIT = 128
PAGE_LIMIT = 50
ID_FILTERS = {
    "tag_ids_all": ("canonical_tags", "tag_id", True),
    "tag_ids_any": ("canonical_tags", "tag_id", False),
    "character_ids": ("characters", "character_id", False),
    "creator_ids": ("creators", "artist_id", False),
    "series_codes": ("series", "series_code", False),
}
RANGE_FILTERS = {
    "width": 2**31-1, "height": 2**31-1, "owner_rating": 100,
    "size_bytes": 2**63-1, "video_duration_ms": 2**63-1,
}
RATING_STATES = ("rated", "unrated", "unknown", "owner_rating_conflict")

def validated_filters(raw):
    if not isinstance(raw, dict):
        raise CorpusError("invalid_population_filters")
    keys = set(ID_FILTERS) | {"rating_status", "fusion_indexed_only"}
    keys |= {field+"_"+side for field in RANGE_FILTERS for side in ("min","max")}
    if set(raw)-keys:
        raise CorpusError("unknown_population_filter")
    out = {}
    for key in ID_FILTERS:
        if key in raw:
            values=raw[key]
            if (not isinstance(values,list) or not 1<=len(values)<=64 or
                any(not isinstance(x,str) or not 1<=len(x)<=128 or
                    x != x.strip() or any(ord(c)<32 for c in x) for x in values)):
                raise CorpusError("invalid_population_id_filter")
            out[key]=sorted(set(values))
    for field,maximum in RANGE_FILTERS.items():
        for side in ("min","max"):
            key=field+"_"+side
            if key in raw:
                value=integer(raw[key],key)
                if value>maximum:
                    raise CorpusError("invalid_population_range")
                out[key]=value
        if out.get(field+"_min",0)>out.get(field+"_max",maximum):
            raise CorpusError("invalid_population_range")
    if "rating_status" in raw:
        if raw["rating_status"] not in RATING_STATES:
            raise CorpusError("invalid_rating_status")
        out["rating_status"]=raw["rating_status"]
    if "fusion_indexed_only" in raw:
        if type(raw["fusion_indexed_only"]) is not bool:
            raise CorpusError("invalid_indexed_filter")
        out["fusion_indexed_only"]=raw["fusion_indexed_only"]
    return out

def _rows(knowledge,scope,root,after,recursive,media,filters):
    if not knowledge.revision() or not knowledge.config.get("catalogue"):
        raise CorpusError("catalogue_snapshot_unavailable",503)
    with open_readonly(knowledge.config["catalogue"]) as db:
        account=db.execute("SELECT active,building,completed_at FROM accounts WHERE scope=?",(scope,)).fetchone()
        if not account or account["active"]<=0:
            raise CorpusError("catalogue_generation_unavailable",503)
        # Exact prefix interval in SQLite's binary path collation: '/' < '0'.
        # The existing composite primary key bounds traversal to the granted
        # subtree instead of scanning the entire account for every page.
        where=["scope=?","generation=?","path>=?","path<?","path>?","folder=0"]
        args=[scope,account["active"],root+"/",root+"0",after]
        if not recursive:
            where.append("instr(substr(path,length(?)+2),'/')=0")
            args.append(root)
        if media!="all":
            where.append("kind=?");args.append(media)
        for side,op in (("min",">="),("max","<=")):
            key="size_bytes_"+side
            if key in filters:
                where.append("size"+op+"?");args.append(filters[key])
        args.append(SCAN_LIMIT+1)
        rows=[dict(row) for row in db.execute(
            "SELECT path,name,kind,size,modified,checksum,fs_id FROM objects WHERE "+
            " AND ".join(where)+" ORDER BY path LIMIT ?",args)]
        return rows,dict(generation=account["active"],building=bool(account["building"]),
                         completed_at_ms=account["completed_at"])

def _entry(scope,root,row,knowledge):
    path=cloud_path(row["path"])
    if path==root or not within(path,root):
        raise CorpusError("catalogue_scope_conflict",409)
    oid=integer(row["fs_id"] or 0,"object_id")
    size=row["size"]
    modified=row["modified"]
    if not oid or size is None or modified is None:
        # Keep legacy catalogue rows identifiable without inventing a stable
        # provider ID or pretending the live source no longer exists.
        return dict(account=scope,provider="terabox",asset_id=None,revision=None,
                    path=path,filename=row["name"],size_bytes=size,
                    catalogue_kind=row["kind"],identity_status="unresolved",
                    knowledge=dict(knowledge_status="identity_unresolved"))
    modified=integer(modified,"modified")
    if 1_000_000_000<=modified<100_000_000_000:
        seconds=modified
    elif modified%1000==0:
        seconds=modified//1000
    else:
        return dict(account=scope,provider="terabox",asset_id="terabox:"+scope+":"+str(oid),
                    revision=None,path=path,filename=row["name"],size_bytes=size,
                    catalogue_kind=row["kind"],identity_status="revision_unresolved",
                    knowledge=dict(knowledge_status="revision_unresolved"))
    value=entry(scope,dict(path=path,server_filename=row["name"],fs_id=oid,
                           size=size,server_mtime=seconds,md5=row["checksum"],isdir=0))
    data=knowledge.asset(value)
    stable={k:v for k,v in data.items() if k!="knowledge_revision"}
    value.update(catalogue_kind=row["kind"],identity_status="catalogue_snapshot",
                 knowledge=data,knowledge_etag=digest([value["asset_id"],value["revision"],
                         value["sha256"],value["verification"],stable]))
    return value

def matches(value,filters):
    knowledge=value["knowledge"]
    ratings=knowledge.get("ratings") or {}
    for key,(group,field,require_all) in ID_FILTERS.items():
        if key not in filters:
            continue
        observed=knowledge.get(group)
        if observed is None:
            return False,True
        found={x[field] for x in observed if x.get(field) is not None}
        requested=set(filters[key])
        if not (requested<=found if require_all else bool(requested&found)):
            return False,False
    if "rating_status" in filters and ratings.get("status","unknown")!=filters["rating_status"]:
        return False,not ratings
    if filters.get("fusion_indexed_only") and knowledge.get("knowledge_status")!="indexed_binding":
        return False,knowledge.get("knowledge_status") not in ("registry_only","not_indexed_in_snapshot")
    values={"owner_rating":(ratings.get("owner") or {}).get("score"),
            "width":knowledge.get("width"),"height":knowledge.get("height"),
            "video_duration_ms":knowledge.get("video_duration_ms"),
            "size_bytes":value.get("size_bytes")}
    for field,number in values.items():
        lower,upper=filters.get(field+"_min"),filters.get(field+"_max")
        if lower is None and upper is None:
            continue
        if type(number) is not int:
            return False,True
        if (lower is not None and number<lower) or (upper is not None and number>upper):
            return False,False
    return True,False

def query_page(knowledge,scope,root,after,recursive,media,filters,limit):
    revision=knowledge.revision()
    rows,state=_rows(knowledge,scope,root,after,recursive,media,filters)
    results=[];scanned=unknown=0
    last=after
    for row in rows[:SCAN_LIMIT]:
        value=_entry(scope,root,row,knowledge)
        last=row["path"];scanned+=1
        include,missing=matches(value,filters)
        unknown+=int(missing)
        if include:
            results.append(value)
            if len(results)>=limit:
                break
    if knowledge.revision()!=revision:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(items=results,scanned=scanned,excluded_unknown=unknown,
                last_scanned_path=last,more=len(rows)>scanned,knowledge_revision=revision,
                consistency="existing_catalogue_snapshot",**state)

def _stable(value):
    if value is None:
        return None
    data={k:v for k,v in value.items() if k!="knowledge"}
    data["knowledge"]={k:v for k,v in value["knowledge"].items() if k!="knowledge_revision"}
    return data

def changes_page(current,previous,scope,root,after,recursive,media,limit):
    new_rev,old_rev=current.revision(),previous.revision()
    new_rows,new_state=_rows(current,scope,root,after,recursive,media,{})
    old_rows,old_state=_rows(previous,scope,root,after,recursive,media,{})
    new={r["path"]:r for r in new_rows}
    old={r["path"]:r for r in old_rows}
    paths=sorted(set(new)|set(old))
    results=[];scanned=0;last=after
    for path in paths[:SCAN_LIMIT]:
        before=_entry(scope,root,old[path],previous) if path in old else None
        now=_entry(scope,root,new[path],current) if path in new else None
        last=path;scanned+=1
        if _stable(before)==_stable(now):
            continue
        if now is None:
            results.append(dict(operation="location_removed_from_snapshot",path=path,
                                previous_asset_id=before["asset_id"],
                                previous_revision=before["revision"]))
        else:
            results.append(dict(operation="upsert",path=path,asset=now,
                                previous_asset_id=before["asset_id"] if before else None,
                                previous_revision=before["revision"] if before else None))
        if len(results)>=limit:
            break
    if current.revision()!=new_rev or previous.revision()!=old_rev:
        raise CorpusError("knowledge_snapshot_changed",409)
    return dict(items=results,scanned=scanned,last_scanned_path=last,
                more=len(paths)>scanned,from_knowledge_revision=old_rev,
                to_knowledge_revision=new_rev,previous_catalogue=old_state,
                current_catalogue=new_state,
                consistency="two_existing_catalogue_snapshots")
