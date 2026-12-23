"""Optional real autograd and optimizer execution; native Asterion owns the checkpoint."""
import argparse
import hashlib
import json
import math
import tempfile
from pathlib import Path
from .store import canonical,digest
from .native_model import NativeModel,array_for_tensor,validate_conditioning,load_json

def ratio(recipe,key,default=None):
    v=recipe.get(key,default)
    if not isinstance(v,dict) or set(v)!={"numerator","denominator"} or type(v["numerator"]) is not int or type(v["denominator"]) is not int or v["denominator"]<=0:raise ValueError(f"invalid rational {key}")
    return v["numerator"]/v["denominator"]

def forward(graph,values,torch):
    for node in graph["nodes"]:
        a=[values[k] for k in node["inputs"]];op=node["op"]
        if op=="identity":v=a[0]
        elif op=="reshape":v=a[0].reshape(node["shape"])
        elif op=="relu":v=torch.relu(a[0])
        elif op=="sigmoid":v=torch.sigmoid(a[0])
        elif op=="tanh":v=torch.tanh(a[0])
        elif op=="add":v=a[0]+a[1]
        elif op=="subtract":v=a[0]-a[1]
        elif op=="multiply":v=a[0]*a[1]
        elif op=="divide":v=a[0]/a[1]
        elif op=="transpose":v=a[0].permute(node["perm"])
        elif op=="reduceSum":v=torch.sum(a[0],dim=node["axis"],keepdim=node.get("keepDims",False))
        elif op=="reduceMean":v=torch.mean(a[0],dim=node["axis"],keepdim=node.get("keepDims",False))
        elif op=="softmax":v=torch.softmax(a[0],dim=node["axis"])
        elif op=="layerNorm":
            normalized_shape=graph["shapes"][node["inputs"][0]][node["axis"]:]
            v=torch.nn.functional.layer_norm(a[0],normalized_shape,a[1],a[2] if len(a)==3 else None,eps=ratio(node,"epsilon"))
        elif op=="gelu":v=torch.nn.functional.gelu(a[0],approximate=node["approximate"])
        elif op=="conv2d":
            top,left,bottom,right=node["pads"]
            # F.conv2d accepts symmetric padding; pad explicitly so ONNX's
            # top,left,bottom,right contract also covers asymmetric cases.
            padded_bytes=math.prod(a[0].shape[:2])*(a[0].shape[2]+top+bottom)*(a[0].shape[3]+left+right)*a[0].element_size()
            if padded_bytes>256*1024*1024:raise ValueError("external convolution padding budget")
            padded=torch.nn.functional.pad(a[0],(left,right,top,bottom)) if any(node["pads"]) else a[0]
            v=torch.nn.functional.conv2d(padded,a[1],a[2] if len(a)==3 else None,
                stride=node["strides"],dilation=node["dilations"],groups=node["groups"])
        elif op=="matmul":v=torch.matmul(a[0],a[1])
        elif op=="linear":v=torch.nn.functional.linear(a[0],a[1],a[2] if len(a)==3 else None)
        else:raise ValueError(f"unsupported torch graph operator: {op}")
        if list(v.shape)!=graph["shapes"][node["id"]] or not bool(torch.isfinite(v).all()):raise ValueError("backend graph result mismatch")
        values[node["id"]]=v
    return {k:values[p["source"]] for k,p in graph["outputs"].items()}

def train_checkpoint(rpc,state_address,group_name,dataset,recipe,steps):
    import torch
    if type(steps) is not int or not 1<=steps<=10000:raise ValueError("training steps")
    reply=rpc.ask("modelState",address=state_address);state=reply["state"];graph=reply["graph"]
    if digest(canonical(dataset))!=state["dataset"] or digest(canonical(recipe))!=state["experiment"]:raise ValueError("dataset or experiment pin")
    if recipe["version"]!=1 or recipe["seed"]!=state["seed"] or recipe["loss"]!="mse" or recipe["output"]!=dataset["output"]:raise ValueError("experiment contract")
    group=next((g for g in state["groups"] if g["name"]==group_name and g["trainable"]),None)
    if group is None:raise ValueError("group is not trainable")
    optimizer_desc=group.get("optimizer",{"algorithm":"sgd/v1","slots":{}})
    if optimizer_desc["algorithm"]!=recipe["algorithm"]:raise ValueError("optimizer contract")
    device=torch.device(recipe["device"])
    if device.type not in ("cpu","cuda"):raise ValueError("unsupported device")
    if device.type=="cuda" and not torch.cuda.is_available():raise ValueError("requested CUDA device unavailable")
    if device.type=="cpu":torch.set_num_threads(1)
    torch.manual_seed(state["seed"]);torch.use_deterministic_algorithms(True)
    members=set(group["members"]);params={}
    if sum(math.prod(v["shape"]) for v in graph["parameters"].values())>4_000_000:raise ValueError("bounded graph memory")
    for k,descriptor in graph["parameters"].items():
        if k in members and descriptor["dtype"]!="f32le":raise ValueError("trainable master tensor must be FP32")
        t=torch.from_numpy(array_for_tensor(rpc,descriptor)).to(device)
        if k in members:t=torch.nn.Parameter(t)
        params[k]=t
    trainable=[params[k] for k in group["members"]];lr=ratio(recipe,"learningRate")
    if not 0<lr<=1:raise ValueError("learning rate")
    algorithm=recipe["algorithm"];slots=optimizer_desc["slots"];group_step=group.get("step",0)
    if algorithm in ("sgd/v1","sgd-momentum/v1"):
        momentum=ratio(recipe,"momentum",{"numerator":0,"denominator":1})
        if (algorithm=="sgd/v1" and (momentum!=0 or slots)) or (algorithm=="sgd-momentum/v1" and not 0<momentum<1):raise ValueError("SGD optimizer contract")
        optimizer=torch.optim.SGD(trainable,lr=lr,momentum=momentum)
        expected_slots=set() if algorithm=="sgd/v1" else {"momentum"}
    elif algorithm=="adam/v1":
        beta1=ratio(recipe,"beta1");beta2=ratio(recipe,"beta2");eps=ratio(recipe,"epsilon")
        if not (0<=beta1<1 and 0<=beta2<1 and eps>0):raise ValueError("Adam hyperparameters")
        optimizer=torch.optim.Adam(trainable,lr=lr,betas=(beta1,beta2),eps=eps)
        expected_slots={"exp_avg","exp_avg_sq"}
    else:raise ValueError("unsupported optimizer")
    if expected_slots and set(slots)!=members:raise ValueError("complete optimizer slots required")
    for p in members:
        declared=slots.get(p,{})
        if set(declared)!=expected_slots:raise ValueError("optimizer slot names")
        for slot,address in declared.items():
            descriptor=rpc.ask("tensorDescribe",address=address)
            if descriptor["dtype"]!="f32le" or descriptor["shape"]!=list(params[p].shape):raise ValueError("optimizer slot contract")
            value=torch.from_numpy(array_for_tensor(rpc,descriptor)).to(device)
            if group_step==0 and bool(torch.count_nonzero(value)):raise ValueError("initial optimizer slots must be zero")
            if group_step>0:optimizer.state[params[p]]["momentum_buffer" if slot=="momentum" else slot]=value
        if algorithm=="adam/v1" and group_step>0:optimizer.state[params[p]]["step"]=torch.tensor(float(group_step),dtype=torch.float32)
    scale=dataset["scale"]
    if type(scale) is not int or not 1<=scale<=1_000_000_000:raise ValueError("dataset scale")
    if not 1<=len(dataset["train"])<=64 or not 1<=len(dataset["holdout"])<=64:raise ValueError("dataset extent")
    keys=[canonical(row["conditioning"]) for key in ("train","holdout") for row in dataset[key]]
    if len(set(keys))!=len(keys):raise ValueError("overlapping or duplicate inputs")
    output=dataset["output"]
    def rows(split):
        result=[]
        for row in dataset[split]:
            cond={k:{**p,"values":[v/scale for v in p["values"]]} for k,p in row["conditioning"].items()}
            x={k:torch.from_numpy(a.copy()).to(device) for k,a in validate_conditioning(graph,cond).items()}
            y=torch.tensor([v/scale for v in row["target"]],dtype=torch.float32,device=device).reshape(graph["outputs"][output]["shape"])
            result.append((x,y))
        return result
    training=rows("train");heldout=rows("holdout")
    def score(samples):return torch.stack([torch.nn.functional.mse_loss(forward(graph,{**params,**x},torch)[output],y) for x,y in samples]).mean()
    with torch.no_grad():before=float(score(training));holdout_before=float(score(heldout))
    for _ in range(steps):
        optimizer.zero_grad(set_to_none=True);loss=score(training)
        if not bool(torch.isfinite(loss)):raise ValueError("nonfinite training loss")
        loss.backward()
        if any(p.grad is None or not bool(torch.isfinite(p.grad).all()) for p in trainable):raise ValueError("missing or nonfinite gradient")
        optimizer.step()
    with torch.no_grad():after=float(score(training));holdout_after=float(score(heldout))
    if not all(map(math.isfinite,(before,after,holdout_before,holdout_after))):raise ValueError("nonfinite evaluation")
    with tempfile.TemporaryDirectory(prefix="asterion-training-") as directory:
        root=Path(directory);updates=[];slot_updates=[]
        def proposal(t,number):
            raw=t.detach().to("cpu",dtype=torch.float32).contiguous().numpy().astype("<f4",copy=False).tobytes()
            p=root/f"tensor-{number}.bin";p.write_bytes(raw)
            return {"path":str(p),"sha256":hashlib.sha256(raw).hexdigest()}
        for p in group["members"]:
            updates.append({"parameter":p,**proposal(params[p],len(updates)+len(slot_updates))})
            for slot in slots.get(p,{}):
                t=optimizer.state[params[p]]["momentum_buffer" if slot=="momentum" else slot]
                slot_updates.append({"parameter":p,"slot":slot,**proposal(t,len(updates)+len(slot_updates))})
        return rpc.ask("modelCheckpoint",expected=rpc.initial["revision"],address=state_address,group=group_name,steps=steps,
            dataset=dataset,updates=updates,slots=slot_updates,evidence={
                "backend":"pytorch/"+str(torch.__version__),"device":str(device),"experiment":state["experiment"],"seed":state["seed"],
                "algorithm":algorithm,"trainBeforeMicros":round(before*1_000_000),"trainAfterMicros":round(after*1_000_000),
                "holdoutBeforeMicros":round(holdout_before*1_000_000),"holdoutAfterMicros":round(holdout_after*1_000_000)})

def main():
    p=argparse.ArgumentParser(description=__doc__)
    for key in ("runtime","model","state","group","dataset","recipe"):p.add_argument("--"+key,required=True)
    p.add_argument("--steps",required=True,type=int);p.add_argument("--dependency",action="append",default=[])
    a=p.parse_args()
    with NativeModel(a.runtime,a.model,edit=True,dependencies=a.dependency) as rpc:
        print(json.dumps(train_checkpoint(rpc,a.state,a.group,load_json(a.dataset),load_json(a.recipe),a.steps),indent=2))
if __name__=="__main__":main()
