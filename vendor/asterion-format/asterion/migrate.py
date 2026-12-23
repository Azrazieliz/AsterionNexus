"""Lossless v0.1 graph migration. Resolve old byte pins before remapping them."""
from contextlib import ExitStack
from pathlib import Path
import tempfile
from .store import MAX_META, Package, digest, parse, require, identifier

SUFFIX={"model":".astmodel","asset":".asta","intelligence":".asterion","knowledge":".astk"}

def read_legacy(path):
    raw=Path(path).read_bytes()
    require(raw[:12]==b"ASTERION\x00\x01\x00\x00","E_HEADER","Expected v0.1")
    n=int.from_bytes(raw[12:16],"big")
    require(0<n<=MAX_META and 16+n<=len(raw),"E_HEADER","Invalid legacy index length")
    m=parse(raw[16:16+n])
    identifier(m["id"])
    payload=memoryview(raw)[16+n:]
    blocks={}
    at=0
    for b in m["blocks"]:
        length=b["length"]
        require(type(length) is int and length>=0 and b["offset"]==at and at+length<=len(payload),"E_INDEX","Invalid legacy extent")
        data=payload[at:at+length]
        require(digest(data)==b["hash"] and b["hash"] not in blocks,"E_INTEGRITY","Invalid legacy block")
        blocks[b["hash"]]=data
        at+=length
    require(at==len(payload),"E_INDEX","Trailing legacy data")
    objects=[]
    for o in m["objects"]:
        obj=parse(bytes(blocks[o["hash"]]))
        require((obj["id"],obj["type"])==(o["id"],o["type"]),"E_INTEGRITY","Legacy object identity mismatch")
        objects.append(obj)
    return digest(raw),m,objects,{r["id"]:bytes(blocks[r["hash"]]) for r in m["resources"]}

def migrate(paths, dest):
    """Emit v2 snapshots and a distributable knowledge bundle for standalone assets."""
    dest=Path(dest)
    dest.mkdir(exist_ok=True,parents=True)
    by_id={}
    for path in paths:
        record=read_legacy(path)
        key=record[1]["id"]
        require(key not in by_id,"E_COLLISION","Duplicate legacy package")
        by_id[key]=record
    with tempfile.TemporaryDirectory(dir=dest) as tmp, ExitStack() as stack:
        output={}
        active=set()
        def visit(name):
            if name in output:
                return output[name]
            require(name not in active and name in by_id,"E_DEP","Missing or cyclic legacy dependency")
            active.add(name)
            old,m,objects,resources=by_id[name]
            deps={}
            embedded=[]
            for dep in m["dependencies"]:
                k=dep["id"]
                require(k in by_id and by_id[k][0]==dep["hash"],"E_DEP","Incorrect legacy pin")
                child=visit(k)
                deps[k]=child.head()
                if child.manifest()["profile"]=="asset":
                    embedded.append((child,child.head()))
            profile="model" if m["profile"]=="state" else m["profile"]
            path=Path(tmp)/(name+SUFFIX[profile])
            pkg=stack.enter_context(Package(path,create=True))
            metadata=dict(m["metadata"])
            require("org.asterion.migration" not in metadata,"E_COLLISION","Reserved migration namespace already used")
            metadata["org.asterion.migration"]={"format":"0.1","hash":old,"profile":m["profile"],"revision":m["revision"]}
            pkg.commit(expected=None,package_id=name,profile=profile,objects=objects,resources=resources,
                       dependencies=deps,embedded=embedded,entrypoints=m["entrypoints"],metadata=metadata,reason="migrate-v0.1")
            output[name]=pkg
            active.remove(name)
            return pkg
        for name in by_id:
            visit(name)
        assets=[(p,p.head()) for p in output.values() if p.manifest()["profile"]=="asset"]
        if assets:
            name="MigratedAssets"
            while name in output:
                name+="X"
            bundle=stack.enter_context(Package(Path(tmp)/(name+".astk"),create=True))
            bundle.commit(expected=None,package_id=name,profile="knowledge",embedded=assets)
            output[name]=bundle
        result={k:p.head() for k,p in output.items()}
        for p in output.values():
            p.verify()
            require(not (dest/p.path.name).exists(),"E_CONFLICT","Destination already exists")
        stack.close()
        # Exclusive publication even when another process creates the destination concurrently.
        import os
        published=[]
        try:
            for p in output.values():
                target=dest/p.path.name
                os.link(p.path,target)
                published.append(target)
        except BaseException:
            for path in published:
                path.unlink()
            raise
        return result
