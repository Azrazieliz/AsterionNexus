"""Portable integer Wasm ABI. Only explicit calls instantiate a module."""
from importlib.metadata import version
import multiprocessing as mp
import time
from .store import Fault, require, digest, parse

ABI="wasm/i32-v1"
JSON_ABI="wasm/packed-json-v1"

def _worker(conn,raw,desc,args):
    try:
        import os
        if os.name=="posix" and __import__("sys").platform.startswith("linux"):
            import resource
            resource.setrlimit(resource.RLIMIT_CPU,(4,5))
            resource.setrlimit(resource.RLIMIT_AS,(1536*1024**2,1536*1024**2))
        import wasmtime as w
        cfg=w.Config()
        cfg.consume_fuel=True
        cfg.cranelift_nan_canonicalization=True
        cfg.parallel_compilation=False
        cfg.wasm_threads=False
        cfg.wasm_relaxed_simd=False
        cfg.wasm_simd=False
        cfg.memory_reservation=64*1024*1024
        cfg.memory_reservation_for_growth=0
        cfg.memory_guard_size=65536
        cfg.wasm_memory64=False
        cfg.wasm_multi_memory=False
        engine=w.Engine(cfg)
        module=w.Module(engine,raw)
        require(not module.imports,"E_PERMISSION","Ambient imports are unavailable")
        store=w.Store(engine)
        store.set_limits(memory_size=desc["memory"],table_elements=4096,instances=1,tables=1,memories=1)
        store.set_fuel(desc["fuel"])
        instance=w.Instance(store,module,[])
        function=instance.exports(store).get(desc["export"])
        require(isinstance(function,w.Func),"E_COMPONENT","Missing Wasm function export")
        signature=function.type(store)
        require([str(p) for p in signature.params]==["i32"]*len(args) and
                [str(r) for r in signature.results]==["i64" if desc["abi"]==JSON_ABI else "i32"],"E_TYPE","Wasm export signature mismatch")
        result=function(store,*args)
        if desc["abi"]==JSON_ABI:
            memory=instance.exports(store).get("memory")
            start,size=(result & 0xffffffffffffffff)>>32,result & 0xffffffff
            require(isinstance(memory,w.Memory) and size<=1024*1024 and start+size<=memory.data_len(store),
                    "E_LIMIT","Invalid returned memory extent")
            result=parse(bytes(memory.read(store,start,start+size)))
        conn.send(("ok",(result,desc["fuel"]-store.get_fuel())))
    except Fault as e:
        conn.send((e.code,str(e)))
    except ImportError:
        conn.send(("E_COMPONENT","Wasmtime unavailable"))
    except Exception as e:
        message=str(e)[:1000]
        conn.send(("E_LIMIT" if "fuel" in message or "memory" in message else "E_COMPONENT",message))
    finally:
        conn.close()

def execute(package,revision,d,inputs,grants,*,cancel=None,timeout=5,trace=None):
    require(d.get("abi") in (ABI,JSON_ABI),"E_COMPONENT","Unsupported component ABI")
    require("compute.wasm" in grants and set(d.get("capabilities",[]))<=set(grants)
            and set(d.get("capabilities",[]))<={"compute.wasm"},"E_PERMISSION","Component capability unavailable")
    require(type(d.get("fuel")) is int and 1<=d["fuel"]<=10_000_000 and type(d.get("memory")) is int
            and 0<=d["memory"]<=64*1024*1024,"E_LIMIT","Component budget outside host limits")
    order=d.get("parameters")
    require(type(order) is list and len(order)==len(inputs) and set(order)==set(inputs) and
            d["output"]==("json" if d["abi"]==JSON_ABI else "int") and all(t=="int" for t in d["inputs"].values()),"E_TYPE","Invalid component signature")
    args=[inputs[k] for k in order]
    require(all(type(x) is int and -(2**31)<=x<2**31 for x in args),"E_TYPE","Component expects i32")
    r=package.manifest(revision)["resources"].get(d["resource"])
    require(r and r["size"]<=4*1024*1024,"E_LIMIT","Wasm resource size")
    raw=b"".join(package.stream(d["resource"],revision))
    require(digest(raw)==d["sha256"],"E_INTEGRITY","Component code digest mismatch")
    try:
        installed=version("wasmtime")
    except ModuleNotFoundError as e:
        raise Fault("E_COMPONENT","Wasmtime unavailable") from e
    require(d.get("backend")==f"wasmtime/{installed}","E_COMPONENT","Incompatible Wasmtime backend")
    ctx=mp.get_context("spawn")
    recv,send=ctx.Pipe(duplex=False)
    worker=ctx.Process(target=_worker,args=(send,raw,d,args),daemon=True)
    worker.start()
    send.close()
    try:
        deadline=time.monotonic()+timeout
        while not recv.poll(.025):
            require(not (cancel and cancel.is_set()),"E_CANCELLED","Component cancelled")
            require(time.monotonic()<deadline,"E_LIMIT","Component wall-clock deadline")
            require(worker.is_alive(),"E_COMPONENT","Component worker exited")
        try:
            status,out=recv.recv()
        except EOFError as e:
            raise Fault("E_COMPONENT","Component worker exited") from e
        require(status=="ok",status,str(out))
        value,fuel=out
        if trace is not None:
            trace.append({"component":d["sha256"],"backend":d["backend"],"abi":d["abi"],"fuel":fuel,
                          "memoryLimit":d["memory"],"capabilities":d["capabilities"]})
        return value
    finally:
        recv.close()
        if worker.is_alive():
            worker.kill()
        worker.join()
        worker.close()
