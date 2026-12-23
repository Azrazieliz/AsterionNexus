"""Explicit host-side materialization using Nexus's existing authenticated Client."""
from .store import CHUNK,require
import hashlib
from tempfile import TemporaryFile

def freeze_original(package,expected,client,asset,*,object_id,authorized_revision):
    """Client is provided by the authorized host. Packages cannot invoke this function."""
    require(asset["revision"]==authorized_revision,"E_AUTHORITY","Host grant does not cover this revision")
    size=asset["size_bytes"]
    require(type(size) is int and size>0 and (asset.get("provider_md5") or asset.get("sha256")),
            "E_EVIDENCE","Original needs a byte count and independent checksum")
    sha=hashlib.sha256()
    md5=hashlib.md5(usedforsecurity=False)
    with TemporaryFile() as staging:
        for offset in range(0,size,CHUNK):
            length=min(CHUNK,size-offset)
            data=client.range(asset,offset,length)
            require(len(data)==length,"E_INTEGRITY","Incomplete Nexus range")
            sha.update(data)
            md5.update(data)
            staging.write(data)
        for key,actual in (("sha256",sha.hexdigest()),("provider_md5",md5.hexdigest())):
            require(not asset.get(key) or actual==asset[key].lower(),"E_INTEGRITY","Nexus original checksum mismatch")
        staging.seek(0)
        obj={"id":object_id,"type":"evidence:original","refs":[],"value":{
            "origin":"empirically_observed","authority":"Nexus","asset":asset["asset_id"],"revision":authorized_revision,
            "bytes":size,"sha256":sha.hexdigest(),"resource":object_id}}
        return package.commit(expected=expected,objects=[obj],resources={object_id:staging},reason="freeze-original")
