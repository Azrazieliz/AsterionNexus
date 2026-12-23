"""Optional numerical backends consume the native SDK's pinned model contract."""
import hashlib
import json
import math
import subprocess
import tempfile
from pathlib import Path

class NativeModel:
    def __init__(self,runtime,package,*,edit=False,dependencies=()):
        args=[str(runtime),"rpc",str(package)]
        if edit:args.append("--edit")
        args.extend(map(str,dependencies))
        self.proc=subprocess.Popen(args,stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True,encoding="utf-8")
        try:self.initial=self.ask("inspect")
        except BaseException:self.close();raise
    def ask(self,method,**fields):
        raw=json.dumps({"method":method,**fields},ensure_ascii=False,allow_nan=False,separators=(",",":"))
        if len(raw.encode())>4*1024*1024:raise ValueError("native RPC request too large")
        self.proc.stdin.write(raw+"\n");self.proc.stdin.flush()
        line=self.proc.stdout.readline()
        if not line:raise RuntimeError(f"Native model process closed: {self.proc.poll()}")
        reply=json.loads(line)
        if "error" in reply:raise ValueError(reply["error"])
        return reply["ok"]
    def close(self):
        try:
            if self.proc.stdin and not self.proc.stdin.closed:self.proc.stdin.close()
            self.proc.wait(timeout=10)
        except subprocess.TimeoutExpired:self.proc.kill();self.proc.wait()
        finally:
            if self.proc.stdout:self.proc.stdout.close()
    def __enter__(self):return self
    def __exit__(self,*exc):self.close()

def array_for_tensor(rpc,descriptor,*,max_decoded_bytes=256*1024*1024):
    """Host budget, independent of reference CPU limits; verified binary transfer."""
    import numpy as np
    total=descriptor["byteLength"];n=math.prod(descriptor["shape"])
    if type(max_decoded_bytes) is not int or max_decoded_bytes<=0 or n*4>max_decoded_bytes:
        raise ValueError("external decoded tensor budget")
    # The native runtime verifies and atomically publishes the exact stored
    # bytes. The local adapter decodes them without hex/JSON transfer.
    with tempfile.TemporaryDirectory(prefix="asterion-tensor-") as directory:
        path=Path(directory)/"span.bin"
        result=rpc.ask("tensorExport",address=descriptor["address"],expected=descriptor["revision"],
                       sha256=descriptor["sha256"],maxBytes=total,path=str(path))
        verified=result["tensor"]
        if not result["exported"] or not verified["wholeTensorDigestVerified"] or result["bytes"]!=total:
            raise ValueError("tensor export receipt")
        if any(verified[k]!=descriptor[k] for k in ("revision","sha256","shape","dtype","byteLength","quantization")):
            raise ValueError("tensor pin changed")
        with path.open("rb") as stream:
            if hashlib.file_digest(stream,"sha256").hexdigest()!=descriptor["sha256"] or path.stat().st_size!=total:
                raise ValueError("tensor span digest")
        dtype=descriptor["dtype"]
        if dtype=="f32le":values=np.fromfile(path,dtype="<f4").astype(np.float32,copy=False)
        elif dtype=="f16le":values=np.fromfile(path,dtype="<f2").astype(np.float32)
        elif dtype=="bf16le":values=(np.fromfile(path,dtype="<u2").astype(np.uint32)<<16).view(np.float32)
        elif dtype in ("i8","u8","i4","u4"):
            q=descriptor["quantization"]
            if q["scheme"]!="affine-per-tensor":raise ValueError("unsupported quantization")
            # Decode bounded chunks into one final array, including odd 4-bit extents.
            values=np.empty(n,dtype=np.float32);at=0
            with path.open("rb") as stream:
                while at<n:
                    raw=stream.read(1<<20)
                    if not raw:raise ValueError("truncated quantized tensor")
                    if dtype.endswith("4"):
                        packed=np.frombuffer(raw,dtype=np.uint8);v=np.empty(packed.size*2,dtype=np.int16)
                        v[0::2]=packed&15;v[1::2]=packed>>4;v=v[:n-at]
                        if dtype=="i4":v=np.where(v>=8,v-16,v)
                    else:v=np.frombuffer(raw,dtype=np.int8 if dtype=="i8" else np.uint8)
                    values[at:at+v.size]=((v.astype(np.float64)-q["zeroPoint"])*(q["numerator"]/q["denominator"])).astype(np.float32)
                    at+=v.size
        else:raise ValueError("unsupported tensor encoding")
    if values.size!=n or not np.isfinite(values).all():raise ValueError("invalid tensor extent or values")
    return values.astype(np.float32,copy=False).reshape(descriptor["shape"])

def validate_conditioning(graph,conditioning):
    import numpy as np
    if set(conditioning)!=set(graph["inputs"]):raise ValueError("conditioning names")
    out={}
    for k,p in graph["inputs"].items():
        v=conditioning[k]
        if any(v.get(field)!=p[field] for field in ("interface","shape","dtype")):raise ValueError("conditioning interface")
        values=np.asarray(v["values"],dtype=np.float32)
        if values.size!=math.prod(p["shape"]) or not np.isfinite(values).all():raise ValueError("conditioning extent or values")
        out[k]=values.reshape(p["shape"])
    return out

def load_json(path):
    def pairs(xs):
        result={}
        for k,v in xs:
            if k in result:raise ValueError("duplicate JSON key")
            result[k]=v
        return result
    return json.loads(Path(path).read_text(encoding="utf-8"),object_pairs_hook=pairs,parse_constant=lambda x: (_ for _ in ()).throw(ValueError(x)))
