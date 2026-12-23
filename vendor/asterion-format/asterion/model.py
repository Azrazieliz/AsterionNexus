"""Pinned dense-linear f32 backend with real low-rank A/B weights and typed conditioning."""
import math
import struct
from .store import canonical, digest, require

ABI="dense-linear/f32-v1"

def f32(x):
    return struct.unpack("<f",struct.pack("<f",x))[0]

def tensor(p,rev,t,shape):
    require(t.get("dtype")=="f32le" and t.get("shape")==shape and all(type(n) is int and n>0 for n in shape),
            "E_MODEL","Tensor shape or dtype mismatch")
    count=math.prod(shape)
    r=p.manifest(rev)["resources"].get(t["resource"])
    require(r and r["size"]==4*count and count<=4_000_000,"E_MODEL","Invalid tensor extent")
    data=b"".join(p.stream(t["resource"],rev))
    require(digest(data)==t["sha256"],"E_INTEGRITY","Tensor digest mismatch")
    values=struct.unpack(f"<{count}f",data)
    require(all(map(math.isfinite,values)),"E_MODEL","Nonfinite tensor value")
    return values

def project(matrix,rows,x):
    return [f32(sum(a*b for a,b in zip(matrix[r*len(x):(r+1)*len(x)],x))) for r in range(rows)]

def infer(p,revision,model_id,conditioning,adapter_id=None):
    obj=p.object(model_id,revision)
    model=obj["value"]
    require(obj["type"]=="model:linear" and model.get("abi")==ABI,"E_MODEL","Unsupported receiving architecture")
    rows,cols=model["shape"]
    require(all(type(n) is int and n>0 for n in (rows,cols)) and type(conditioning) is dict and
            conditioning.get("interface")==model.get("conditioning") and isinstance(conditioning.get("values"),list)
            and len(conditioning["values"])==cols and all(type(x) in (int,float) and math.isfinite(x) for x in conditioning["values"]),
            "E_MODEL","Conditioning interface or dimension mismatch")
    x=list(map(f32,conditioning["values"]))
    y=project(tensor(p,revision,model["weight"],[rows,cols]),rows,x)
    if adapter_id:
        aobj=p.object(adapter_id,revision)
        adapter=aobj["value"]
        require(aobj["type"]=="model:lora" and adapter.get("abi")==ABI and
                adapter.get("base")==digest(canonical(obj)),"E_MODEL","Adapter base revision mismatch")
        rank=adapter["rank"]
        require(type(rank) is int and 0<rank<=min(rows,cols) and type(adapter["alpha"]) is int,"E_MODEL","Invalid rank or scaling")
        low=project(tensor(p,revision,adapter["A"],[rank,cols]),rank,x)
        delta=project(tensor(p,revision,adapter["B"],[rows,rank]),rows,low)
        y=[f32(base+d*adapter["alpha"]/rank) for base,d in zip(y,delta)]
    require(all(map(math.isfinite,y)),"E_MODEL","Nonfinite model result")
    return {"interface":model["output"],"dtype":"f32le","shape":[rows],"values":y,
            "modelRevision":revision,"backend":ABI,"adapter":adapter_id}
