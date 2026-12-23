"""Qualify genuine transformer/vision topologies on generated original data.

This verifies operator semantics, topology and optimizer continuation, not a
pretrained model, artistic competency, or the owner's approved model inventory.
Run with the native runtime and optional PyTorch / ONNX Runtime installed.
"""
import argparse
import hashlib
import json
import math
import subprocess
import tempfile
from pathlib import Path

import numpy as np
from asterion.native_model import NativeModel,array_for_tensor
from asterion.store import canonical,digest


def obj(name,kind,value,editable=False):
    return {"id":name,"type":kind,"refs":[],"authority":"editable" if editable else "fixed","value":value}


def port(shape,interface="architecture/features/v1"):
    return {"interface":interface,"shape":list(shape),"dtype":"f32le"}


def condition(graph,x):
    return {"x":dict(graph["inputs"]["x"],values=np.asarray(x,dtype=np.float32).reshape(-1).tolist())}


def make_package(runtime,root,name,parameters,nodes,shape,outputs,trainable=()):
    path=root/(name+".astmodel")
    subprocess.run([runtime,"new",str(path),name,"model"],check=True,capture_output=True)
    records=[];parts=[];offset=0
    for key,value in parameters.items():
        value=np.asarray(value,dtype="<f4");raw=value.tobytes();parts.append(raw)
        records.append(obj(key,"model:tensor",{"version":1,"resource":"parameters","offset":offset,
            "shape":list(value.shape),"dtype":"f32le","sha256":hashlib.sha256(raw).hexdigest()},key in trainable))
        offset+=len(raw)
    graph=obj("network","model:graph",{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":{"x":port(shape)},"parameters":{k:name+"/"+k for k in parameters},"nodes":nodes,
        "outputs":{k:dict(port(sh,"architecture/"+k+"/v1"),source=source) for k,(source,sh) in outputs.items()}})
    rawpath=root/(name+".bin");rawpath.write_bytes(b"".join(parts))
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],resources=[{"name":"parameters","path":str(rawpath)}],objects=records+[graph])
        checked=rpc.ask("modelGraph",address=name+"/network")
    return path,graph,checked


def transformer_fixture(runtime,root):
    rng=np.random.default_rng(312203);hidden,sequence,heads=16,6,4
    parameters={}
    for layer,ins,outs in (("q",hidden,hidden),("k",hidden,hidden),("v",hidden,hidden),
                           ("attention",hidden,hidden),("expand",hidden,32),("project",32,hidden)):
        parameters[layer+"W"]=rng.normal(0,0.12,(outs,ins)).astype(np.float32)
        parameters[layer+"B"]=rng.normal(0,0.025,(outs,)).astype(np.float32)
    for layer in ("first","second"):
        parameters[layer+"Scale"]=rng.uniform(0.9,1.1,(hidden,)).astype(np.float32)
        parameters[layer+"Bias"]=rng.normal(0,0.02,(hidden,)).astype(np.float32)
    trainable=list(parameters)
    parameters["position"]=np.sin(np.arange(sequence*hidden).reshape(1,sequence,hidden)/13).astype(np.float32)*0.1
    parameters["attentionScale"]=np.asarray(math.sqrt(hidden//heads),dtype=np.float32)
    parameters["causalMask"]=np.triu(np.full((1,1,sequence,sequence),-10000,dtype=np.float32),k=1)
    nodes=[]
    def add(name,op,*inputs,**attrs):nodes.append({"id":name,"op":op,"inputs":list(inputs),**attrs});return name
    residual=add("positioned","add","x","position")
    norm=add("firstNorm","layerNorm",residual,"firstScale","firstBias",axis=-1,epsilon={"numerator":1,"denominator":100000})
    for part in ("q","k","v"):
        value=add(part+"Projection","linear",norm,part+"W",part+"B")
        value=add(part+"Split","reshape",value,shape=[1,sequence,heads,hidden//heads])
        add(part+"Heads","transpose",value,perm=[0,2,1,3])
    kt=add("keyTranspose","transpose","kHeads",perm=[0,1,3,2])
    dot=add("dotProduct","matmul","qHeads",kt)
    scaled=add("scaledDot","divide",dot,"attentionScale")
    masked=add("maskedScores","add",scaled,"causalMask")
    weights=add("weights","softmax",masked,axis=-1)
    context=add("context","matmul",weights,"vHeads")
    context=add("joinHeads","transpose",context,perm=[0,2,1,3])
    context=add("joinFeatures","reshape",context,shape=[1,sequence,hidden])
    projected=add("attentionProjection","linear",context,"attentionW","attentionB")
    residual=add("attentionResidual","add",residual,projected)
    norm=add("secondNorm","layerNorm",residual,"secondScale","secondBias",axis=-1,epsilon={"numerator":1,"denominator":100000})
    expanded=add("expansion","linear",norm,"expandW","expandB")
    activated=add("activation","gelu",expanded,approximate="none")
    projected=add("projection","linear",activated,"projectW","projectB")
    result=add("result","add",residual,projected)
    path,source,checked=make_package(runtime,root,"Transformer",parameters,nodes,(1,sequence,hidden),
        {"prediction":(result,(1,sequence,hidden)),"attention":(weights,(1,heads,sequence,sequence))},trainable)
    return path,source,checked,parameters,trainable


def independent_transformer(x,parameters,torch,approximate="none"):
    """Independent mature fused-attention implementation, not graph traversal."""
    f=torch.nn.functional;p={k:torch.from_numpy(v.copy()) for k,v in parameters.items()}
    residual=torch.from_numpy(x)+p["position"]
    normalized=f.layer_norm(residual,(16,),p["firstScale"],p["firstBias"],1e-5)
    q,k,v=[f.linear(normalized,p[n+"W"],p[n+"B"]).view(1,6,4,4).transpose(1,2) for n in ("q","k","v")]
    context=f.scaled_dot_product_attention(q,k,v,attn_mask=p["causalMask"],dropout_p=0.)
    residual=residual+f.linear(context.transpose(1,2).reshape(1,6,16),p["attentionW"],p["attentionB"])
    normalized=f.layer_norm(residual,(16,),p["secondScale"],p["secondBias"],1e-5)
    return (residual+f.linear(f.gelu(f.linear(normalized,p["expandW"],p["expandB"]),approximate=approximate),p["projectW"],p["projectB"])).numpy()


def vision_fixture(runtime,root):
    rng=np.random.default_rng(412203)
    parameters={
        "stemW":rng.normal(0,0.13,(8,2,3,3)).astype(np.float32),"stemB":rng.normal(0,0.02,(8,)).astype(np.float32),
        "depthW":rng.normal(0,0.15,(8,1,3,3)).astype(np.float32),
        "pointW":rng.normal(0,0.1,(8,8,1,1)).astype(np.float32),"pointB":rng.normal(0,0.02,(8,)).astype(np.float32),
        "scale":rng.uniform(0.8,1.2,(8,)).astype(np.float32),"bias":rng.normal(0,0.02,(8,)).astype(np.float32)}
    nodes=[
        {"id":"stem","op":"conv2d","inputs":["x","stemW","stemB"],"strides":[2,1],"dilations":[1,2],"pads":[1,2,1,1],"groups":2},
        {"id":"activated","op":"gelu","inputs":["stem"],"approximate":"none"},
        {"id":"depth","op":"conv2d","inputs":["activated","depthW"],"strides":[1,1],"dilations":[2,2],"pads":[2,2,2,2],"groups":8},
        {"id":"depthActivation","op":"gelu","inputs":["depth"],"approximate":"tanh"},
        {"id":"point","op":"conv2d","inputs":["depthActivation","pointW","pointB"],"strides":[1,1],"dilations":[1,1],"pads":[0,0,0,0],"groups":1},
        {"id":"residual","op":"add","inputs":["activated","point"]},
        {"id":"channelsLast","op":"transpose","inputs":["residual"],"perm":[0,2,3,1]},
        {"id":"normalized","op":"layerNorm","inputs":["channelsLast","scale","bias"],"axis":-1,"epsilon":{"numerator":1,"denominator":100000}},
        {"id":"features","op":"transpose","inputs":["normalized"],"perm":[0,3,1,2]},
        {"id":"heightMean","op":"reduceMean","inputs":["features"],"axis":2},
        {"id":"embedding","op":"reduceMean","inputs":["heightMean"],"axis":2},
    ]
    path,source,checked=make_package(runtime,root,"Vision",parameters,nodes,(2,4,9,10),
        {"features":("features",(2,8,5,9)),"embedding":("embedding",(2,8))})
    return path,source,checked,parameters


def independent_vision(x,parameters,torch):
    f=torch.nn.functional;p={k:torch.from_numpy(v.copy()) for k,v in parameters.items()}
    stem=f.gelu(f.conv2d(f.pad(torch.from_numpy(x),(2,1,1,1)),p["stemW"],p["stemB"],stride=(2,1),dilation=(1,2),groups=2))
    depth=f.gelu(f.conv2d(stem,p["depthW"],padding=2,dilation=2,groups=8),approximate="tanh")
    residual=stem+f.conv2d(depth,p["pointW"],p["pointB"])
    features=f.layer_norm(residual.permute(0,2,3,1),(8,),p["scale"],p["bias"],1e-5).permute(0,3,1,2)
    return {"features":features.numpy(),"embedding":features.mean((2,3)).numpy()}


def check_parity(runtime,path,graph,parameters,independent,kind,cases=3):
    import torch
    from asterion.torch_backend import forward
    from asterion.onnx_backend import run_graph
    torch.set_num_threads(1);torch.use_deterministic_algorithms(True)
    rng=np.random.default_rng(771);errors={"torch":0.,"onnx":0.,"independent":0.};first=None
    with NativeModel(runtime,path) as rpc:
        pin=rpc.initial["revision"]
        for case in range(cases):
            x=rng.normal(0,0.7,graph["inputs"]["x"]["shape"]).astype(np.float32)
            # Entirely novel conditionings beyond the training fixture below.
            native=rpc.ask("modelRun",address=graph["address"],conditioning=condition(graph,x))
            native={k:np.asarray(p["values"],dtype=np.float32).reshape(p["shape"]) for k,p in native["outputs"].items()}
            external=forward(graph,{**{k:torch.from_numpy(v.copy()) for k,v in parameters.items()},"x":torch.from_numpy(x)},torch)
            onnx=run_graph(rpc,graph["address"],condition(graph,x))
            assert onnx["providers"][0]=="CPUExecutionProvider"
            reference=independent(x,parameters,torch)
            if not isinstance(reference,dict):reference={"prediction":reference}
            for key,expected in native.items():
                for label,result in (("torch",external[key].detach().numpy()),("onnx",np.asarray(onnx["outputs"][key]["values"]).reshape(expected.shape))):
                    np.testing.assert_allclose(result,expected,rtol=4e-5,atol=3e-6)
                    errors[label]=max(errors[label],float(np.max(np.abs(result-expected))))
                if key in reference:
                    np.testing.assert_allclose(reference[key],expected,rtol=4e-5,atol=3e-6)
                    errors["independent"]=max(errors["independent"],float(np.max(np.abs(reference[key]-expected))))
            if kind=="transformer":
                np.testing.assert_allclose(native["attention"].sum(-1),1.,rtol=0,atol=2e-7)
                np.testing.assert_array_equal(np.triu(native["attention"],1),0.)
                changed=x.copy();changed[:,-1,:]+=3
                causal=rpc.ask("modelRun",address=graph["address"],conditioning=condition(graph,changed))
                causal=np.asarray(causal["outputs"]["prediction"]["values"]).reshape(x.shape)
                np.testing.assert_array_equal(causal[:,:-1],native["prediction"][:,:-1])
                assert not np.array_equal(causal[:,-1],native["prediction"][:,-1])
            if first is None:first=(x,native)
        assert rpc.ask("inspect")["revision"]==pin
    return {"topology":kind,"nodes":len(graph["nodes"]),"parameterValues":sum(v.size for v in parameters.values()),
        "cases":cases,"maxAbsoluteError":errors,"independentMatureReference":True,"sourceUnchanged":True}


def add_training_state(runtime,path,source,graph,parameters,trainable,root):
    import torch
    torch.set_num_threads(1)
    scale=1_000_000;rng=np.random.default_rng(884);teacher={k:v.copy() for k,v in parameters.items()}
    perturbed=("qW","vW","projectW")
    for key in perturbed:teacher[key]+=rng.normal(0,0.035,teacher[key].shape).astype(np.float32)
    teacher["attentionB"]+=np.linspace(0.03,0.11,16,dtype=np.float32)
    teacher["projectB"]+=np.cos(np.arange(16,dtype=np.float32)/5)*0.12
    rows=[];deltas=[]
    for _ in range(6):
        fixed=rng.integers(-900000,900001,size=(1,6,16),dtype=np.int64)
        x=(fixed.astype(np.float64)/scale).astype(np.float32)
        target=independent_transformer(x,teacher,torch)
        deltas.append(target-independent_transformer(x,parameters,torch))
        rows.append({"conditioning":{"x":dict(graph["inputs"]["x"],values=fixed.reshape(-1).tolist())},
            "target":np.rint(target.astype(np.float64).reshape(-1)*scale).astype(np.int64).tolist()})
    dataset={"version":1,"scale":scale,"output":"prediction","train":rows[:4],"holdout":rows[4:]}
    context_variation=float(np.max(np.std(np.stack(deltas),axis=0)))
    assert context_variation>0.001,"teacher task must require input-dependent changes, not a constant output shift"
    recipe={"version":1,"algorithm":"adam/v1","loss":"mse","output":"prediction","seed":51,"device":"cpu",
        "learningRate":{"numerator":1,"denominator":1000},"beta1":{"numerator":9,"denominator":10},
        "beta2":{"numerator":99,"denominator":100},"epsilon":{"numerator":1,"denominator":100_000_000}}
    slots={};objects=[];offset=0;parts=[]
    for key in trainable:
        slots[key]={}
        for slot in ("exp_avg","exp_avg_sq"):
            name=key+"."+slot;raw=np.zeros_like(parameters[key],dtype="<f4").tobytes();parts.append(raw)
            objects.append(obj(name,"model:tensor",{"version":1,"resource":"optimizer","offset":offset,
                "shape":list(parameters[key].shape),"dtype":"f32le","sha256":hashlib.sha256(raw).hexdigest()},True))
            slots[key][slot]="Transformer/"+name;offset+=len(raw)
    state=obj("state","model:state",{"version":1,"graph":"Transformer/network","graphHash":digest(canonical(source)),
        "step":0,"seed":51,"dataset":digest(canonical(dataset)),"experiment":digest(canonical(recipe)),
        "groups":[{"name":"block","trainable":True,"members":trainable,"optimizer":{"algorithm":"adam/v1","slots":slots}},
                  {"name":"constants","trainable":False,"members":[k for k in parameters if k not in trainable]}]},True)
    rawpath=root/"optimizer.bin";rawpath.write_bytes(b"".join(parts))
    with NativeModel(runtime,path,edit=True) as rpc:
        rpc.ask("author",expected=rpc.initial["revision"],resources=[{"name":"optimizer","path":str(rawpath)}],objects=objects+[state])
    return dataset,recipe,{"perturbedWeights":list(perturbed),"targetChangeMaxStdAcrossInputs":context_variation}


def check_training(runtime,path,source,graph,parameters,trainable,root):
    from asterion.torch_backend import train_checkpoint
    dataset,recipe,teacher=add_training_state(runtime,path,source,graph,parameters,trainable,root)
    continuous=root/"Continuous.astmodel";subprocess.run([runtime,"duplicate",str(path),str(continuous)],check=True,capture_output=True)
    receipts=[]
    for step in (6,12):
        # A fresh host process and optimizer instance for each continuation.
        with NativeModel(runtime,path,edit=True) as rpc:
            receipt=train_checkpoint(rpc,"Transformer/state","block",dataset,recipe,6)
            assert receipt["committed"] and receipt["step"]==step
            assert receipt["evaluation"]["trainAfter"]<receipt["evaluation"]["trainBefore"]
            assert receipt["evaluation"]["holdoutAfter"]<=receipt["evaluation"]["holdoutBefore"]
            receipts.append(receipt)
    with NativeModel(runtime,continuous,edit=True) as rpc:
        train_checkpoint(rpc,"Transformer/state","block",dataset,recipe,12)
    compared=0;changed=0;reloaded={}
    with NativeModel(runtime,path) as resumed,NativeModel(runtime,continuous) as uninterrupted:
        state=resumed.ask("modelState",address="Transformer/state")["state"]
        assert state["step"]==12 and state["groups"][0]["step"]==12
        for key in trainable:
            address="Transformer/"+key
            actual=array_for_tensor(resumed,resumed.ask("tensorDescribe",address=address))
            reloaded[key]=actual
            np.testing.assert_array_equal(actual,array_for_tensor(uninterrupted,uninterrupted.ask("tensorDescribe",address=address)))
            compared+=1;changed+=int(not np.array_equal(actual,parameters[key]))
            for address in state["groups"][0]["optimizer"]["slots"][key].values():
                np.testing.assert_array_equal(array_for_tensor(resumed,resumed.ask("tensorDescribe",address=address)),
                    array_for_tensor(uninterrupted,uninterrupted.ask("tensorDescribe",address=address)));compared+=1
        for key in parameters:
            if key not in trainable:
                reloaded[key]=array_for_tensor(resumed,resumed.ask("tensorDescribe",address="Transformer/"+key))
                np.testing.assert_array_equal(parameters[key],reloaded[key])
        assert changed>=12
        trained_graph=resumed.ask("modelGraph",address="Transformer/network")
    reconstructed=check_parity(runtime,path,trained_graph,reloaded,independent_transformer,"transformer",cases=1)
    return {"topology":"transformer","optimizer":"adam/v1","steps":12,"changedParameterTensors":changed,
        "exactResumedParameterAndSlotTensors":compared,"frozenConstantsUnchanged":True,
        "nativeEvaluation":[r["evaluation"] for r in receipts],"dataset":digest(canonical(dataset)),"teacher":teacher,"reopenedCheckpointParity":reconstructed,
        "limitation":"Generated teacher data verifies training plumbing; it is not evidence of artistic or pretrained model quality."}


def main():
    parser=argparse.ArgumentParser();parser.add_argument("runtime");parser.add_argument("--report",type=Path);args=parser.parse_args()
    import torch,onnx,onnxruntime
    runtime=str(Path(args.runtime).resolve())
    def file_digest(path):
        with Path(path).open("rb") as stream:return hashlib.file_digest(stream,"sha256").hexdigest()
    runtime_digest=file_digest(runtime)
    repository=Path(__file__).resolve().parents[2]
    source_paths=["native/src/model_graph.rs","asterion/onnx_backend.py","asterion/torch_backend.py","native/qa/architecture_backend_interop.py"]
    sources={name:file_digest(repository/name) for name in source_paths}
    with tempfile.TemporaryDirectory(prefix="asterion-architecture-") as temporary:
        root=Path(temporary)
        path,source,graph,parameters,trainable=transformer_fixture(runtime,root)
        transformer=check_parity(runtime,path,graph,parameters,independent_transformer,"transformer")
        vision_path,_,vision_graph,vision_params=vision_fixture(runtime,root)
        vision=check_parity(runtime,vision_path,vision_graph,vision_params,independent_vision,"vision")
        training=check_training(runtime,path,source,graph,parameters,trainable,root)
    assert file_digest(runtime)==runtime_digest and all(file_digest(repository/name)==sha for name,sha in sources.items()),"qualification source changed during execution"
    result={"passed":True,"runtimeSha256":runtime_digest,"sourceSha256":sources,"tolerance":{"relative":4e-5,"absolute":3e-6},
        "versions":{"torch":torch.__version__,"onnx":onnx.__version__,"onnxruntime":onnxruntime.__version__,"numpy":np.__version__},
        "transformer":transformer,"vision":vision,"training":training}
    if args.report:args.report.write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
    print(json.dumps(result,sort_keys=True))


if __name__=="__main__":main()
