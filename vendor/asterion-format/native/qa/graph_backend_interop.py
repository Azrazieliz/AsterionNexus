"""Actual external numerical execution, using only generated synthetic examples."""
import argparse,hashlib,json,struct,subprocess,tempfile
from pathlib import Path
from asterion.store import canonical,digest
from asterion.native_model import NativeModel,array_for_tensor

def object_(id,ty,value,editable=False):
    return {"id":id,"type":ty,"refs":[],"authority":"editable" if editable else "fixed","value":value}
def row(x,y):return {"conditioning":{"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le","values":[x]}},"target":[y]}
def make(runtime,root,algorithm):
    path=root/"Training.astmodel";subprocess.run([runtime,"new",str(path),"Training","model"],check=True,capture_output=True)
    data={"version":1,"scale":1000,"output":"prediction","train":[row(1000,2000),row(2000,4000)],"holdout":[row(3000,6000)]}
    recipe={"version":1,"algorithm":algorithm,"loss":"mse","output":"prediction","seed":37,"device":"cpu",
            "learningRate":{"numerator":1,"denominator":20}}
    if algorithm=="sgd-momentum/v1":recipe["momentum"]={"numerator":1,"denominator":4};slots=["momentum"]
    elif algorithm=="adam/v1":
        recipe.update(beta1={"numerator":9,"denominator":10},beta2={"numerator":99,"denominator":100},epsilon={"numerator":1,"denominator":100_000_000});slots=["exp_avg","exp_avg_sq"]
    else:slots=[]
    raw=struct.pack("<"+"f"*(2+len(slots)),1,1,*[0]*len(slots));weights=root/"initial.bin";weights.write_bytes(raw)
    def tensor(id,i,edit):
        return object_(id,"model:tensor",{"version":1,"resource":"initial","offset":4*i,"shape":[1,1],"dtype":"f32le","sha256":hashlib.sha256(raw[4*i:4*i+4]).hexdigest()},edit)
    graph=object_("network","model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le"}},
        "parameters":{"W":"Training/W","F":"Training/F"},
        "nodes":[{"id":"linear","op":"linear","inputs":["feature","W"]},{"id":"out","op":"multiply","inputs":["linear","F"]}],
        "outputs":{"prediction":{"interface":"prediction/v1","shape":[1,1],"dtype":"f32le","source":"out"}}})
    group={"name":"weight","trainable":True,"members":["W"],"optimizer":{"algorithm":algorithm,"slots":{"W":{s:"Training/"+s for s in slots}} if slots else {}}}
    state=object_("state","model:state",{"version":1,"graph":"Training/network","graphHash":digest(canonical(graph)),
        "step":0,"seed":37,"dataset":digest(canonical(data)),"experiment":digest(canonical(recipe)),
        "groups":[group,{"name":"fixed","trainable":False,"members":["F"]}]},True)
    with NativeModel(runtime,path,edit=True) as rpc:
        initial=rpc.ask("author",expected=rpc.initial["revision"],resources=[{"name":"initial","path":str(weights)}],
            objects=[tensor("W",0,True),tensor("F",1,False),*[tensor(s,i+2,True) for i,s in enumerate(slots)],graph,state])
    return path,data,recipe,initial["revision"]

def check_large_binary_tensor(runtime,root):
    import numpy as np
    path=root/"LargeBinary.astmodel"
    subprocess.run([runtime,"new",str(path),"LargeBinary","model"],check=True,capture_output=True)
    data=(np.arange(4096*1024,dtype=np.int32)%31-15).astype("<f2").reshape(4096,1024)
    raw=root/"large.bin";data.tofile(raw)
    tensor=object_("W","model:tensor",{"version":1,"resource":"weights","shape":[4096,1024],
        "dtype":"f16le","sha256":hashlib.sha256(raw.read_bytes()).hexdigest()})
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],resources=[{"name":"weights","path":str(raw)}],objects=[tensor])
        desc=rpc.ask("tensorDescribe",address="LargeBinary/W")
        assert desc["referenceExecution"]["withinElementLimit"] is False
        actual=array_for_tensor(rpc,desc)
        np.testing.assert_array_equal(actual,data.astype(np.float32))
        try:array_for_tensor(rpc,desc,max_decoded_bytes=1024)
        except ValueError as exc:assert "budget" in str(exc)
        else:raise AssertionError("external memory grant bypassed")
    print(json.dumps({"large_binary_tensor":True,"elements":data.size,"decodedBytes":actual.nbytes}))

def check_matrix_backend(runtime,root,kind):
    import numpy as np
    path=root/"Matrix.astmodel"
    subprocess.run([runtime,"new",str(path),"Matrix","model"],check=True,capture_output=True)
    cases=[([2,1,16,128],[1,3,128,64]),([128],[128,32]),([16,128],[128]),([128],[128])]
    objects=[];tests=[]
    for i,(ash,bsh) in enumerate(cases):
        a=(np.arange(np.prod(ash),dtype=np.float32)%7-3).reshape(ash)
        b=(np.arange(np.prod(bsh),dtype=np.float32)%5-2).reshape(bsh)
        target=np.matmul(a,b)
        def port(shape,label):return {"interface":label,"shape":list(shape),"dtype":"f32le"}
        inputs={"a":port(a.shape,"matrix/a"),"b":port(b.shape,"matrix/b")}
        graph=object_("g"+str(i),"model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
            "inputs":inputs,"parameters":{},"nodes":[{"id":"product","op":"matmul","inputs":["a","b"]}],
            "outputs":{"product":dict(port(target.shape,"matrix/product"),source="product")}})
        objects.append(graph)
        tests.append(("Matrix/g"+str(i),{k:dict(inputs[k],values=v.reshape(-1).tolist()) for k,v in (("a",a),("b",b))},target))
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],objects=objects)
    with NativeModel(runtime,path) as rpc:
        for address,cond,target in tests:
            native=rpc.ask("modelRun",address=address,conditioning=cond)
            np.testing.assert_array_equal(np.asarray(native["outputs"]["product"]["values"]).reshape(target.shape),target)
            if kind=="onnx":
                from asterion.onnx_backend import run_graph
                actual=run_graph(rpc,address,cond)["outputs"]["product"]["values"]
            else:
                import torch
                from asterion.torch_backend import forward
                from asterion.native_model import validate_conditioning
                graph=rpc.ask("modelGraph",address=address)
                actual=forward(graph,{k:torch.from_numpy(v) for k,v in validate_conditioning(graph,cond).items()},torch)["product"].detach().numpy()
            np.testing.assert_array_equal(np.asarray(actual).reshape(target.shape),target)
    print(json.dumps({"matmul":kind,"cases":len(cases),"broadcast_and_vector_parity":True}))
    # The portable topology is not capped by the small reference CPU
    # execution profile. Exercise an externally executed 512-node graph.
    x=np.arange(1024,dtype=np.float32).reshape(32,32)
    port={"interface":"topology/features","shape":[32,32],"dtype":"f32le"}
    nodes=[];previous="x"
    for j in range(512):
        node="layer"+str(j)
        nodes.append({"id":node,"op":"identity","inputs":[previous]})
        previous=node
    topology=object_("deep","model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":port},"parameters":{},"nodes":nodes,"outputs":{"result":dict(port,source=previous)}})
    cond={"x":dict(port,values=x.reshape(-1).tolist())}
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],objects=[topology])
    with NativeModel(runtime,path) as rpc:
        graph=rpc.ask("modelGraph",address="Matrix/deep")
        assert graph["referenceExecution"]["withinBudgets"] is False
        assert graph["referenceExecution"]["exceeded"]==[{"metric":"nodes","required":512,"limit":256}]
        if kind=="onnx":
            from asterion.onnx_backend import run_graph
            actual=run_graph(rpc,"Matrix/deep",cond)["outputs"]["result"]["values"]
        else:
            import torch
            from asterion.torch_backend import forward
            actual=forward(graph,{"x":torch.from_numpy(x)},torch)["result"].detach().numpy()
        np.testing.assert_array_equal(np.asarray(actual).reshape(x.shape),x)
    print(json.dumps({"topology":kind,"nodes":512,"external_execution":True,"reference_limit_separate":True}))

def check_composite_math(runtime,root,kind):
    import numpy as np
    path=root/"CompositeMath.astmodel"
    subprocess.run([runtime,"new",str(path),"CompositeMath","model"],check=True,capture_output=True)
    rng=np.random.default_rng(42)
    a={"q":rng.normal(size=(2,3,16,32)).astype(np.float32),"k":rng.normal(size=(2,3,20,32)).astype(np.float32),
       "v":rng.normal(size=(2,3,20,8)).astype(np.float32),"scale":np.asarray(6,dtype=np.float32),
       "bias":rng.normal(size=(1,1,1,20)).astype(np.float32)}
    def port(shape,label):return {"interface":label,"shape":list(shape),"dtype":"f32le"}
    nodes=[
        {"id":"kt","op":"transpose","inputs":["k"],"perm":[0,1,3,2]},
        {"id":"dot","op":"matmul","inputs":["q","kt"]},
        {"id":"scaled","op":"divide","inputs":["dot","scale"]},
        {"id":"scores","op":"add","inputs":["scaled","bias"]},
        {"id":"weights","op":"softmax","inputs":["scores"],"axis":-1},
        {"id":"sums","op":"reduceSum","inputs":["weights"],"axis":-1,"keepDims":True},
        {"id":"out","op":"matmul","inputs":["weights","v"]},
        {"id":"mean","op":"reduceMean","inputs":["out"],"axis":2},
        {"id":"offset","op":"subtract","inputs":["mean","scale"]},
        {"id":"sig","op":"sigmoid","inputs":["offset"]},
        {"id":"bounded","op":"tanh","inputs":["sig"]},
    ]
    scores=np.matmul(a["q"],a["k"].transpose(0,1,3,2))/a["scale"]+a["bias"]
    e=np.exp(scores-scores.max(axis=-1,keepdims=True));weights=e/e.sum(axis=-1,keepdims=True)
    out=np.matmul(weights,a["v"]);mean=out.mean(axis=2)
    target={"sums":weights.sum(axis=-1,keepdims=True),"out":out,"bounded":np.tanh(1/(1+np.exp(-(mean-a["scale"]))))}
    inputs={k:port(v.shape,"math/"+k) for k,v in a.items()}
    graph=object_("graph","model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":inputs,"parameters":{},"nodes":nodes,"outputs":{k:dict(port(v.shape,"math/"+k),source=k) for k,v in target.items()}})
    cond={k:dict(inputs[k],values=v.reshape(-1).tolist()) for k,v in a.items()}
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],objects=[graph])
    with NativeModel(runtime,path) as rpc:
        result=rpc.ask("modelRun",address="CompositeMath/graph",conditioning=cond)
        if kind=="onnx":
            from asterion.onnx_backend import run_graph
            external={k:v["values"] for k,v in run_graph(rpc,"CompositeMath/graph",cond)["outputs"].items()}
        else:
            import torch
            from asterion.torch_backend import forward
            external={k:v.detach().numpy() for k,v in forward(rpc.ask("modelGraph",address="CompositeMath/graph"),{k:torch.from_numpy(v) for k,v in a.items()},torch).items()}
        for k,v in target.items():
            np.testing.assert_allclose(np.asarray(result["outputs"][k]["values"]).reshape(v.shape),v,rtol=2e-5,atol=2e-6)
            np.testing.assert_allclose(np.asarray(external[k]).reshape(v.shape),v,rtol=2e-5,atol=2e-6)
    print(json.dumps({"composite_math":kind,"nodes":len(nodes),"outputs":len(target),"independent_numpy_parity":True}))

def check_onnx(runtime,root):
    import numpy as np
    from asterion.onnx_backend import run_graph
    p,data,recipe,pin=make(runtime,root,"sgd/v1")
    with NativeModel(runtime,p) as rpc:
        for x in [0,1.25,-3]:
            cond={"feature":{"interface":"feature/v1","shape":[1,1],"dtype":"f32le","values":[x]}}
            native=rpc.ask("modelRun",address="Training/network",conditioning=cond);external=run_graph(rpc,"Training/network",cond)
            assert external["graphHash"]==native["graphHash"]
            np.testing.assert_allclose(external["outputs"]["prediction"]["values"],native["outputs"]["prediction"]["values"],rtol=1e-6,atol=1e-6)
        assert rpc.ask("inspect")["revision"]==pin
    print(json.dumps({"onnx":"actual graph export and external CPU execution","cases":3}))
    check_large_binary_tensor(runtime,root)
    check_matrix_backend(runtime,root,"onnx")
    check_composite_math(runtime,root,"onnx")
    check_onnx_invalid_results(runtime,root)

def check_onnx_invalid_results(runtime,root):
    """Exercise real provider overflow and zero division, not a mocked result."""
    from asterion.onnx_backend import run_graph
    path=root/"InvalidResults.astmodel"
    subprocess.run([runtime,"new",str(path),"InvalidResults","model"],check=True,capture_output=True)
    port={"interface":"numerical/scalar-v1","shape":[],"dtype":"f32le"}
    objects=[object_(op,"model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"a":port,"b":port},"parameters":{},
        "nodes":[{"id":"value","op":op,"inputs":["a","b"]}],
        "outputs":{"result":dict(port,source="value")}}) for op in ("divide","multiply")]
    with NativeModel(runtime,path,edit=True) as rpc:
        pin=rpc.ask("author",expected=rpc.initial["revision"],objects=objects)["revision"]
    with NativeModel(runtime,path) as rpc:
        for op,a,b in (("divide",1,0),("divide",0,0),("multiply",3e38,2)):
            conditioning={"a":dict(port,values=[a]),"b":dict(port,values=[b])}
            try:run_graph(rpc,"InvalidResults/"+op,conditioning)
            except ValueError as exc:assert "nonfinite" in str(exc),str(exc)
            else:raise AssertionError("nonfinite provider output accepted")
        valid=run_graph(rpc,"InvalidResults/divide",{"a":dict(port,values=[3]),"b":dict(port,values=[2])})
        assert valid["outputs"]["result"]["values"]==[1.5]
        assert rpc.ask("inspect")["revision"]==pin
    print(json.dumps({"onnx_nonfinite_rejection":True,"actual_provider_cases":3,"valid_scalar_preserved":True}))

def check_torch(runtime,root):
    import numpy as np
    from asterion.torch_backend import train_checkpoint
    check_matrix_backend(runtime,root,"torch")
    check_composite_math(runtime,root,"torch")
    for algorithm in ("sgd-momentum/v1","adam/v1"):
        where=root/algorithm.replace("/","_");where.mkdir()
        p,data,recipe,base=make(runtime,where,algorithm);continuous=where/"Continuous.astmodel"
        subprocess.run([runtime,"duplicate",str(p),str(continuous)],check=True,capture_output=True)
        for expected_step in (2,4):
            with NativeModel(runtime,p,edit=True) as rpc:
                receipt=train_checkpoint(rpc,"Training/state","weight",data,recipe,2)
                assert receipt["step"]==expected_step and receipt["committed"]
                assert receipt["evaluation"]["trainAfter"]<receipt["evaluation"]["trainBefore"]
                assert receipt["evaluation"]["holdoutAfter"]<=receipt["evaluation"]["holdoutBefore"]
        with NativeModel(runtime,continuous,edit=True) as rpc:whole=train_checkpoint(rpc,"Training/state","weight",data,recipe,4)
        with NativeModel(runtime,p) as resumed,NativeModel(runtime,continuous) as uninterrupted:
            s=resumed.ask("modelState",address="Training/state")["state"]
            assert s["step"]==4 and s["groups"][0]["step"]==4
            addresses=["Training/W",*s["groups"][0]["optimizer"]["slots"]["W"].values()]
            for address in addresses:
                x=resumed.ask("tensorDescribe",address=address);y=uninterrupted.ask("tensorDescribe",address=address)
                np.testing.assert_array_equal(array_for_tensor(resumed,x),array_for_tensor(uninterrupted,y))
            fixed=resumed.ask("tensorDescribe",address="Training/F")
            assert fixed["sha256"]==hashlib.sha256(struct.pack("<f",1)).hexdigest()
        print(json.dumps({"backend":"pytorch","algorithm":algorithm,"initial":base,"resumed":receipt["revision"],
            "uninterrupted":whole["revision"],"exactWeightsAndOptimizerResume":True,"evaluation":receipt["evaluation"]}))

if __name__=="__main__":
    p=argparse.ArgumentParser();g=p.add_mutually_exclusive_group(required=True);g.add_argument("--onnx",action="store_true");g.add_argument("--torch",action="store_true");p.add_argument("runtime")
    args=p.parse_args()
    with tempfile.TemporaryDirectory() as d:(check_onnx if args.onnx else check_torch)(str(Path(args.runtime).resolve()),Path(d))
