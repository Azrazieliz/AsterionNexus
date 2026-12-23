"""Compile native-validated projections and typed model graphs to standard ONNX."""
from .model import infer,tensor
from .store import require

def compile_projection(package,revision,model_id,adapter_id=None):
    import onnx
    from onnx import helper,TensorProto
    from onnx import numpy_helper
    import numpy as np
    model=package.object(model_id,revision)["value"]
    rows,cols=model["shape"]
    require(type(cols) is int and 0<cols<=4_000_000,"E_MODEL","Unsupported projection extent")
    # Validate exactly the same receiver, dimensions, interface and immutable base as native inference.
    infer(package,revision,model_id,{"interface":model["conditioning"],"values":[0]*cols},adapter_id)
    nodes=[]
    initializers=[]
    def weight(name,desc,shape):
        matrix=np.array(tensor(package,revision,desc,shape),dtype="<f4").reshape(shape).T.copy()
        initializers.append(numpy_helper.from_array(matrix,name))
    weight("W",model["weight"],[rows,cols])
    nodes.append(helper.make_node("MatMul",["input","W"],["base" if adapter_id else "output"]))
    if adapter_id:
        a=package.object(adapter_id,revision)["value"]
        rank=a["rank"]
        weight("A",a["A"],[rank,cols]);weight("B",a["B"],[rows,rank])
        initializers.append(numpy_helper.from_array(np.array(a["alpha"]/rank,dtype="<f4"),"scale"))
        nodes.extend([helper.make_node("MatMul",["input","A"],["low"]),helper.make_node("MatMul",["low","B"],["delta"]),
                      helper.make_node("Mul",["delta","scale"],["scaled"]),helper.make_node("Add",["base","scaled"],["output"])])
    port=lambda name,n:helper.make_tensor_value_info(name,TensorProto.FLOAT,[None,n])
    graph=helper.make_graph(nodes,"AsterionProjection",[port("input",cols)],[port("output",rows)],initializers)
    result=helper.make_model(graph,producer_name="asterion",ir_version=9,opset_imports=[helper.make_opsetid("",17)])
    helper.set_model_props(result,{"asterion.revision":revision,"asterion.conditioning":model["conditioning"],"asterion.model":model_id})
    onnx.checker.check_model(result)
    return result.SerializeToString()


def compile_graph(rpc,address):
    """Export the native-validated typed graph to an ordinary ONNX graph."""
    import json
    import numpy as np
    import onnx
    from onnx import helper,TensorProto,numpy_helper
    from .native_model import array_for_tensor
    graph=rpc.ask("modelGraph",address=address);edge=lambda name:"v_"+name
    nodes=[];initializers=[]
    for k,d in graph["parameters"].items():initializers.append(numpy_helper.from_array(array_for_tensor(rpc,d),edge(k)))
    for i,n in enumerate(graph["nodes"]):
        op=n["op"];a=[edge(x) for x in n["inputs"]];out=edge(n["id"])
        if op=="linear":
            w=f"aux_transposed_{i}";nodes.append(helper.make_node("Transpose",[a[1]],[w],perm=[1,0]))
            base=f"aux_linear_{i}" if len(a)==3 else out
            nodes.append(helper.make_node("MatMul",[a[0],w],[base]))
            if len(a)==3:nodes.append(helper.make_node("Add",[base,a[2]],[out]))
        elif op=="reshape":
            key=f"aux_shape_{i}";initializers.append(numpy_helper.from_array(np.asarray(n["shape"],dtype=np.int64),key))
            nodes.append(helper.make_node("Reshape",[a[0],key],[out]))
        elif op=="transpose":
            nodes.append(helper.make_node("Transpose",a,[out],perm=n["perm"]))
        elif op=="softmax":
            nodes.append(helper.make_node("Softmax",a,[out],axis=n["axis"]))
        elif op=="layerNorm":
            epsilon=n["epsilon"]["numerator"]/n["epsilon"]["denominator"]
            nodes.append(helper.make_node("LayerNormalization",a,[out],axis=n["axis"],epsilon=epsilon,stash_type=1))
        elif op=="conv2d":
            nodes.append(helper.make_node("Conv",a,[out],strides=n["strides"],dilations=n["dilations"],pads=n["pads"],group=n["groups"]))
        elif op=="gelu":
            # GELU is lowered into opset-17 primitives, preserving the
            # explicit exact-erf / tanh choice on older mature runtimes.
            def constant(label,value):
                key=f"aux_gelu_{i}_{label}"
                initializers.append(numpy_helper.from_array(np.asarray(value,dtype=np.float32),key))
                return key
            def stage(label,operator,arguments):
                key=f"aux_gelu_{i}_{label}";nodes.append(helper.make_node(operator,arguments,[key]));return key
            one=constant("one",1);half=constant("half",0.5)
            if n["approximate"]=="none":
                argument=stage("argument","Mul",[a[0],constant("root",2**-0.5)])
                gate=stage("gate","Erf",[argument])
            elif n["approximate"]=="tanh":
                square=stage("square","Mul",[a[0],a[0]])
                cube=stage("cube","Mul",[square,a[0]])
                correction=stage("correction","Mul",[cube,constant("coefficient",0.044715)])
                corrected=stage("corrected","Add",[a[0],correction])
                argument=stage("argument","Mul",[corrected,constant("root",(2/np.pi)**0.5)])
                gate=stage("gate","Tanh",[argument])
            else:raise ValueError("unsupported GELU approximation")
            shifted=stage("shifted","Add",[one,gate]);halved=stage("halved","Mul",[half,a[0]])
            nodes.append(helper.make_node("Mul",[halved,shifted],[out]))
        elif op=="reduceSum":
            key=f"aux_axes_{i}";initializers.append(numpy_helper.from_array(np.asarray([n["axis"]],dtype=np.int64),key))
            nodes.append(helper.make_node("ReduceSum",a+[key],[out],keepdims=int(n.get("keepDims",False))))
        elif op=="reduceMean":
            nodes.append(helper.make_node("ReduceMean",a,[out],axes=[n["axis"]],keepdims=int(n.get("keepDims",False))))
        elif op in ("identity","relu","sigmoid","tanh","add","subtract","multiply","divide","matmul"):
            nodes.append(helper.make_node({"identity":"Identity","relu":"Relu","sigmoid":"Sigmoid","tanh":"Tanh","add":"Add","subtract":"Sub","multiply":"Mul","divide":"Div","matmul":"MatMul"}[op],a,[out]))
        else:raise ValueError("unsupported ONNX graph operator")
    for k,p in graph["outputs"].items():nodes.append(helper.make_node("Identity",[edge(p["source"])],["o_"+k]))
    inputs=[helper.make_tensor_value_info(edge(k),TensorProto.FLOAT,v["shape"]) for k,v in graph["inputs"].items()]
    outputs=[helper.make_tensor_value_info("o_"+k,TensorProto.FLOAT,v["shape"]) for k,v in graph["outputs"].items()]
    model=helper.make_model(helper.make_graph(nodes,"AsterionTypedGraph",inputs,outputs,initializers),
        producer_name="asterion",ir_version=9,opset_imports=[helper.make_opsetid("",17)])
    helper.set_model_props(model,{"asterion.graphHash":graph["graphHash"],"asterion.revision":graph["revision"],
        "asterion.contract":json.dumps({"inputs":graph["inputs"],"outputs":graph["outputs"]},sort_keys=True)})
    onnx.checker.check_model(model)
    return model.SerializeToString(),graph

def run_graph(rpc,address,conditioning,provider="CPUExecutionProvider"):
    """Provider is explicit; report the actual provider list."""
    import numpy as np
    import onnxruntime as ort
    from .native_model import validate_conditioning
    if provider not in ort.get_available_providers():raise ValueError("requested ONNX provider unavailable")
    raw,graph=compile_graph(rpc,address);values=validate_conditioning(graph,conditioning)
    session=ort.InferenceSession(raw,providers=[provider])
    if not session.get_providers() or session.get_providers()[0]!=provider:raise ValueError("ONNX provider initialization failed")
    session.disable_fallback()
    results=session.run(["o_"+k for k in graph["outputs"]],{"v_"+k:v for k,v in values.items()})
    if len(results)!=len(graph["outputs"]):raise ValueError("ONNX output count mismatch")
    outputs={}
    for (k,p),v in zip(graph["outputs"].items(),results):
        # A successful provider call is not a valid Asterion result by itself.
        # In particular, ordinary ONNX division/overflow may return Inf or NaN.
        if not isinstance(v,np.ndarray) or v.dtype!=np.dtype("float32") or list(v.shape)!=p["shape"]:
            raise ValueError("ONNX output dtype or shape mismatch")
        if not np.isfinite(v).all():raise ValueError("ONNX output contains nonfinite values")
        outputs[k]={"interface":p["interface"],"shape":p["shape"],"dtype":p["dtype"],"values":v.reshape(-1).tolist()}
    return {"graphHash":graph["graphHash"],"revision":graph["revision"],"providers":session.get_providers(),
        "outputs":outputs}
