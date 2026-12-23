#![recursion_limit = "512"]
use asterion_store::host;
use serde_json::{json,Value};

fn ask(h:u64,q:Value)->Value{host::request(h,&q).unwrap_or_else(|e|panic!("{q}: {e}"))}
fn port(shape:Value)->Value{json!({"interface":"architecture/features/v1","shape":shape,"dtype":"f32le"})}
fn graph(id:&str,inputs:Value,node:Value,shape:Value)->Value{
    let mut output=port(shape);output["source"]=node["id"].clone();
    json!({"id":id,"type":"model:graph","refs":[],"value":{"version":1,"backend":"tensor-graph/reference-cpu-v1",
        "inputs":inputs,"parameters":{},"nodes":[node],"outputs":{"y":output}}})
}
fn author(h:u64,objects:Vec<Value>)->Value{
    let base=ask(h,json!({"method":"inspect"}));
    ask(h,json!({"method":"author","expected":base["revision"],"objects":objects}))
}
fn condition(mut p:Value,values:Value)->Value{p["values"]=values;p}
fn values(v:&Value)->Vec<f64>{v["outputs"]["y"]["values"].as_array().unwrap().iter().map(|x|x.as_f64().unwrap()).collect()}
fn close_to(actual:&[f64],expected:&[f64],tolerance:f64){
    assert_eq!(actual.len(),expected.len());
    for (a,e) in actual.iter().zip(expected){assert!((a-e).abs()<=tolerance,"{a} != {e}");}
}

#[test]
fn normalization_suffix_variance_and_explicit_gelu_semantics(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Architecture.astmodel");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Architecture","profile":"model"},"edit":true})).unwrap();
    let inputs=json!({"x":port(json!([2,2,2])),"scale":port(json!([2,2])),"bias":port(json!([2,2]))});
    let node=json!({"id":"n","op":"layerNorm","inputs":["x","scale","bias"],"axis":-2,
        "epsilon":{"numerator":1,"denominator":100000}});
    let mut different=node.clone();different["epsilon"]["denominator"]=json!(1);
    let unary=json!({"x":port(json!([7]))});
    let state=author(h,vec![graph("norm",inputs.clone(),node,json!([2,2,2])),graph("different",inputs,different,json!([2,2,2])),
        graph("exact",unary.clone(),json!({"id":"g","op":"gelu","inputs":["x"],"approximate":"none"}),json!([7])),
        graph("tanh",unary,json!({"id":"g","op":"gelu","inputs":["x"],"approximate":"tanh"}),json!([7]))]);
    let cond=json!({"x":condition(port(json!([2,2,2])),json!([10000,10001,10002,10003,7,7,7,7])),
        "scale":condition(port(json!([2,2])),json!([1,2,-1,1])),"bias":condition(port(json!([2,2])),json!([0,1,2,3]))});
    let got=ask(h,json!({"method":"modelRunCached","address":"Architecture/norm","conditioning":cond}));
    let inv=(1.25f64+0.00001).sqrt().recip();
    close_to(&values(&got),&[-1.5*inv,1.-inv,2.-0.5*inv,3.+1.5*inv,0.,1.,2.,3.],3e-7);
    assert_eq!(got["work"],96);
    let changed=ask(h,json!({"method":"modelRunCached","address":"Architecture/different","conditioning":cond}));
    assert_eq!(changed["cacheHits"],0);assert_ne!(values(&got),values(&changed));
    let cond=json!({"x":condition(port(json!([7])),json!([-10,-3,-1,0,1,3,10]))});
    let exact=ask(h,json!({"method":"modelRunCached","address":"Architecture/exact","conditioning":cond}));
    let tanh=ask(h,json!({"method":"modelRunCached","address":"Architecture/tanh","conditioning":cond}));
    // Independent Gaussian-CDF values and the published tanh GELU fixture.
    close_to(&values(&exact),&[0.,-0.0040496941,-0.1586552539,0.,0.8413447461,2.9959503059,10.],2e-7);
    close_to(&values(&tanh),&[0.,-0.0036373921,-0.1588080094,0.,0.8411919906,2.9963626079,10.],2e-7);
    assert_eq!(tanh["cacheHits"],0);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],state["revision"]);host::close(h);
}

#[test]
fn grouped_convolution_respects_channels_dilation_stride_and_asymmetric_padding(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Vision.astmodel");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Vision","profile":"model"},"edit":true})).unwrap();
    let inputs=json!({"x":port(json!([1,2,3,4])),"w":port(json!([2,1,2,2])),"b":port(json!([2]))});
    let node=json!({"id":"conv","op":"conv2d","inputs":["x","w","b"],"strides":[1,2],"dilations":[2,1],"pads":[1,1,0,2],"groups":2});
    let base=author(h,vec![graph("network",inputs,node,json!([1,2,2,3]))]);
    let cond=json!({"x":condition(port(json!([1,2,3,4])),json!((1..=24).collect::<Vec<_>>())),
        "w":condition(port(json!([2,1,2,2])),json!([1,0,0,-1,0,1,1,0])),"b":condition(port(json!([2])),json!([1,-2]))});
    let result=ask(h,json!({"method":"modelRunCached","address":"Vision/network","conditioning":cond}));
    assert_eq!(values(&result),vec![-4.,-6.,1.,-8.,-8.,5.,-2.,16.,18.,11.,35.,22.]);
    assert_eq!(result["work"],60);assert_eq!(result["peakLiveValueBytes"],184);
    assert_eq!(ask(h,json!({"method":"modelRunCached","address":"Vision/network","conditioning":cond}))["cacheHits"],1);
    assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],base["revision"]);host::close(h);
}

#[test]
fn malformed_architecture_contracts_and_large_work_are_rejected_before_execution(){
    let dir=tempfile::tempdir().unwrap();let path=dir.path().join("Bounds.astmodel");
    let h=host::open(path.to_str().unwrap(),&json!({"create":{"id":"Bounds","profile":"model"},"edit":true})).unwrap();
    let conv=json!({"id":"out","op":"conv2d","inputs":["x","w"],"strides":[1,1],"dilations":[1,1],"pads":[0,0,0,0],"groups":1});
    let inputs=json!({"x":port(json!([1,2,3,3])),"w":port(json!([2,2,2,2]))});
    let mut objects=vec![];
    for (i,(field,value)) in [("groups",json!(0)),("groups",json!(3)),("strides",json!([0,1])),
        ("dilations",json!([1,-1])),("pads",json!([0,0,0])),("pads",json!([0,-1,0,0]))].into_iter().enumerate(){
        let mut node=conv.clone();node[field]=value;
        objects.push(graph(&format!("badConv{i}"),inputs.clone(),node,json!([1,2,2,2])));
    }
    let norm=json!({"id":"out","op":"layerNorm","inputs":["x","s"],"axis":-1,"epsilon":{"numerator":1,"denominator":100000}});
    for (i,(field,value)) in [("axis",json!(2)),("epsilon",json!({"numerator":1,"denominator":0})),
        ("epsilon",json!({"numerator":0,"denominator":1}))].into_iter().enumerate(){
        let mut node=norm.clone();node[field]=value;
        objects.push(graph(&format!("badNorm{i}"),json!({"x":port(json!([2,3])),"s":port(json!([3]))}),node,json!([2,3])));
    }
    objects.push(graph("badAffine",json!({"x":port(json!([2,3])),"s":port(json!([1,3]))}),norm,json!([2,3])));
    objects.push(graph("badGelu",json!({"x":port(json!([2,3]))}),json!({"id":"out","op":"gelu","inputs":["x"],"approximate":"fast"}),json!([2,3])));
    let invalid=objects.iter().map(|v|format!("Bounds/{}",v["id"].as_str().unwrap())).collect::<Vec<_>>();
    // All tensors and output fit the reference element cap. Convolution's
    // real kernel/channel work alone exceeds its execution grant.
    objects.push(graph("expensive",json!({"x":port(json!([1,32,64,64])),"w":port(json!([64,32,5,5]))}),conv,json!([1,64,60,60])));
    let base=author(h,objects);
    for address in invalid{assert!(host::request(h,&json!({"method":"modelGraph","address":address})).is_err(),"{address}");}
    // Structural inspection stays available although execution exceeds work.
    let plan=ask(h,json!({"method":"modelGraph","address":"Bounds/expensive","executionBudget":{"workUnits":1000}}));
    assert_eq!(plan["referenceExecution"]["required"]["workUnits"],184_320_000);
    assert_eq!(plan["referenceExecution"]["withinBudgets"],false);
    assert_eq!(plan["requestedBinaryExecution"]["withinBudgets"],false);
    assert!(plan["requestedBinaryExecution"]["exceeded"].as_array().unwrap().iter().any(|e|e["metric"]=="workUnits"));
    let denied=host::request(h,&json!({"method":"modelMaterialize","address":"Bounds/expensive","expected":base["revision"],
        "id":"Denied","executionBudget":{"workUnits":1000},"conditioning":{}}));
    assert!(denied.is_err());assert_eq!(ask(h,json!({"method":"inspect"}))["revision"],base["revision"]);host::close(h);
}
