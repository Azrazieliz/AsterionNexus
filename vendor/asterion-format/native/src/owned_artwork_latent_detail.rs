//! Learn native pixel phase directly from the acquired codec's latent, rather
//! than asking a raster-only texturifier to recover information already lost.
//
//! The inherited encoder and decoder remain unchanged. This distinct head is
//! trained against actual same-original visible pixels and oriented detail;
//! its only serving operands are the actual generated latent and its decode.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
pub(crate) const POLICY:&str="exact-original-latent-subpixel-decoder/1";
pub(crate) const ID:&str="latent-detail";
pub(crate) const OUTPUT:&str="latent_detail_reconstruction";
const PREFIX:&str="parameter/codec.latent_detail.";
pub(crate) fn enabled(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["latentSubpixelDecoder"]==POLICY}
fn edge(i:usize)->String{format!("value/{i:08}")}
fn rows(g:&Value)->Result<&Vec<Value>>{g["nodes"].as_array().ok_or("E_MODEL: acquired latent pixel graph".into())}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Grid{c:usize,h:usize,w:usize,l:usize,lh:usize,lw:usize,f:usize,r:usize}
fn grid(g:&Value)->Result<(Grid,String,String)>{
    let nodes=rows(g)?;
    let cut=nodes.iter().position(|v|v["op"]=="conv"&&v["inputs"][1]=="parameter/codec.decoder.0.weight").ok_or("E_MODEL: actual latent pixel decoder cut")?;
    let latent=nodes[cut]["inputs"][0].as_str().ok_or("E_MODEL: actual decoder latent")?.to_owned();
    let base=g["outputs"]["reconstruction"].as_str().ok_or("E_MODEL: actual inherited decoder raster")?.to_owned();
    if cut==0||nodes[cut-1]["id"]!=latent{return Err("E_MODEL: exact acquired latent producer".into());}
    let [one,c,h,w]:[usize;4]=serde_json::from_value(g["inputs"]["media"]["shape"].clone())?;
    let [batch,l,lh,lw]:[usize;4]=serde_json::from_value(nodes[cut-1]["shape"].clone())?;
    let mut f=1usize;
    for row in &nodes[..cut]{if row["op"]=="conv"{
        let [a,z]:[usize;2]=serde_json::from_value(row["attrs"]["stride"].clone())?;
        if a!=z||a==0{return Err("E_MODEL: actual equal-axis codec stride".into());}
        f=f.checked_mul(a).ok_or("E_LIMIT: actual codec stride")?;
    }}
    let r=g["parameters"]["parameter/codec.encoder.0.weight"]["shape"][0].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_MODEL: acquired native decoder detail rank")?;
    if one!=1||batch!=1||[c,h,w,l,lh,lw,r].contains(&0)||f<=1||h.div_ceil(f)!=lh||w.div_ceil(f)!=lw{return Err("E_MODEL: exact codec latent pixel geometry".into());}
    let g=Grid{c,h,w,l,lh,lw,f,r};g.packed()?;g.padded()?;Ok((g,latent,base))
}
impl Grid{
    fn packed(self)->Result<usize>{self.c.checked_mul(self.f).and_then(|v|v.checked_mul(self.f)).ok_or("E_LIMIT: actual native pixel phases".into())}
    fn padded(self)->Result<(usize,usize)>{Ok((self.lh.checked_mul(self.f).ok_or("E_LIMIT: latent pixel height")?,self.lw.checked_mul(self.f).ok_or("E_LIMIT: latent pixel width")?))}
}
fn declarations(g:Grid)->Result<BTreeMap<String,Value>>{
    let mut m=BTreeMap::new();
    for(name,shape,fan,zero)in [("lift.weight",json!([g.r,g.l,1,1]),g.l,false),
        ("horizontal.weight",json!([g.r,g.r,1,3]),g.r.checked_mul(3).ok_or("E_LIMIT: detail fan")?,false),
        ("vertical.weight",json!([g.r,g.r,3,1]),g.r.checked_mul(3).ok_or("E_LIMIT: detail fan")?,false),
        ("project.weight",json!([g.packed()?,g.r,1,1]),g.r,true)]{
        m.insert(format!("{PREFIX}{name}"),json!({"shape":shape,"dtype":"f32le","trainable":true,"initializer":if zero{json!({"kind":"constant","value":0.0})}else{json!({"kind":"normal","mean":0.0,"standard_deviation":1./libm::sqrt(fan as f64)})}}));
    }Ok(m)
}
fn desc(name:&str,d:&Value)->Value{json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()})}
fn branch(g:Grid,latent:&str,base:&str,start:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,String)>{
    let mut nodes=Vec::new();let mut add=|op:&str,inputs:Vec<String>,shape:Value,attrs:Value|->Result<String>{
        b.branch()?;let id=edge(start.checked_add(nodes.len()).ok_or("E_LIMIT: acquired pixel node")?);
        crate::owned_inference::extent(&crate::owned_inference::integers(&shape)?)?;
        nodes.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let h=json!([1,g.r,g.lh,g.lw]);let parameter=|k:&str|format!("{PREFIX}{k}");
    let x=add("conv",vec![latent.into(),parameter("lift.weight")],h.clone(),json!({"stride":[1,1],"padding":[0,0]}))?;
    let x=add("silu",vec![x],h.clone(),json!({}))?;
    let y=add("conv",vec![x.clone(),parameter("horizontal.weight")],h.clone(),json!({"stride":[1,1],"padding":[0,1]}))?;
    let y=add("silu",vec![y],h.clone(),json!({}))?;
    let y=add("conv",vec![y,parameter("vertical.weight")],h.clone(),json!({"stride":[1,1],"padding":[1,0]}))?;
    let y=add("silu",vec![y],h.clone(),json!({}))?;
    let z=add("add",vec![x,y],h,json!({}))?;
    let z=add("conv",vec![z,parameter("project.weight")],json!([1,g.packed()?,g.lh,g.lw]),json!({"stride":[1,1],"padding":[0,0]}))?;
    // Every learned output channel is one exact intra-cell pixel phase.
    // Rearrange rectangular latent axes independently; partial outside
    // cells are cropped and never become original teacher observations.
    let packed=json!([1,g.c,g.f,g.f,g.lh,g.lw]);let unpacked=json!([1,g.c,g.lh,g.f,g.lw,g.f]);
    let z=add("reshape",vec![z],packed.clone(),json!({"shape":packed}))?;
    let z=add("transpose",vec![z],unpacked,json!({"permutation":[0,1,4,2,5,3]}))?;
    let(hp,wp)=g.padded()?;let padded=json!([1,g.c,hp,wp]);let raster=json!([1,g.c,g.h,g.w]);
    let mut z=add("reshape",vec![z],padded.clone(),json!({"shape":padded}))?;
    if hp!=g.h||wp!=g.w{z=add("slice",vec![z],raster.clone(),json!({"shape":raster,"start":[0,0,0,0]}))?;}
    let z=add("add",vec![base.into(),z],raster.clone(),json!({}))?;
    let out=add("clamp",vec![z],raster,json!({"min":-1.0,"max":1.0}))?;
    Ok((nodes,out))
}
fn objectives()->Vec<Value>{vec![
    json!({"kind":"l1","output":OUTPUT,"target":"media","validity":"media_valid","weight":1.0}),
    json!({"kind":"spatial_gradient","output":OUTPUT,"target":"media","validity":"media_valid","distance":1,"weight":0.5}),
    json!({"kind":"spatial_gradient","output":OUTPUT,"target":"media","validity":"media_valid","distance":2,"weight":0.25})]}
pub(crate) fn verify_objectives(p:&Value,stage:&Value)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual latent detail objectives")?;
    let count=rows.iter().filter(|v|v["output"]==OUTPUT).count();
    if !enabled(p){if count!=0{return Err("E_MODEL: undeclared latent decoder objective".into());}return Ok(());}
    let mut expected=objectives();for o in &mut expected{o["target"]=json!("/media");o["validity"]=json!("/media_valid");}
    if count!=expected.len()||expected.iter().any(|o|rows.iter().filter(|v|*v==o).count()!=1){return Err("E_MODEL: exact same-original latent pixel and orientation supervision".into());}Ok(())
}
pub(crate) fn verify_tail(p:&Value,g:&Value,start:usize,b:&mut Budget<'_>)->Result<()>{
    let rs=rows(g)?;
    if !enabled(p){
        if rs.len()!=start||g["outputs"].get(OUTPUT).is_some()||g["parameters"].as_object().is_some_and(|m|m.keys().any(|k|k.starts_with(PREFIX))){return Err("E_MODEL: undeclared latent detail graph".into());}
        return Ok(());
    }
    let(layout,latent,base)=grid(g)?;let (nodes,out)=branch(layout,&latent,&base,start,b)?;
    let params=declarations(layout)?;
    if rs.get(start..start+nodes.len())!=Some(nodes.as_slice())||g["outputs"][OUTPUT]!=out||params.iter().any(|(name,d)|g["parameters"][name]!=desc(name,d))||
        g["parameters"].as_object().is_none_or(|m|m.keys().any(|k|k.starts_with(PREFIX)&&!params.contains_key(k))){return Err("E_MODEL: exact acquired latent pixel decoder".into());}
    super::stochastic_detail::verify_tail(p,g,start+nodes.len(),b)
}
pub(crate) fn verify(a:&Value)->Result<()>{
    let p=&a["source"]["imageProfile"];
    if enabled(p)&&!super::codec_radiance::enabled(p){return Err("E_MODEL: latent detail requires the exact enrolled codec teacher".into());}
    let table=a["parameters"].as_object().ok_or("E_MODEL: latent detail parameter roster")?;
    let params=if enabled(p){declarations(grid(&a["programs"]["codec"])?.0)?}else{BTreeMap::new()};
    if params.iter().any(|(k,d)|table.get(k)!=Some(d)||a["source"]["parameterNames"][k]!=k.strip_prefix("parameter/").unwrap())||
        table.keys().any(|k|k.starts_with(PREFIX)&&!params.contains_key(k)){return Err("E_MODEL: actual independent latent detail learned slots".into());}Ok(())
}
pub(crate) fn serving_cut(g:&Value)->Result<(usize,usize,String,String,String)>{
    let(_,latent,base)=grid(g)?;let rs=rows(g)?;
    let start=rs.iter().position(|v|v["inputs"][1]==format!("{PREFIX}lift.weight")).ok_or("E_MODEL: actual latent-detail learned input")?;
    let out=g["outputs"][OUTPUT].as_str().ok_or("E_MODEL: actual latent-detail rendered field")?.to_owned();
    let end=rs.iter().position(|v|v["id"]==out).ok_or("E_MODEL: true latent-detail output")?+1;
    Ok((start,end,latent,base,out))
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02"))||!super::codec_radiance::enabled(p)||p["corpusFlowProjection"]["selfSupervision"].get("latentSubpixelDecoder").is_some(){return Ok(None);}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let g=&a["programs"]["codec"];let(layout,latent,base)=grid(g)?;let (nodes,out)=branch(layout,&latent,&base,rows(g)?.len(),b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact latent detail metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];
    for(name,d)in declarations(layout)?{
        if a["parameters"].get(&name).is_some(){return Err("E_CONFLICT: actual latent detail slot".into());}
        a["parameters"][&name]=d.clone();a["source"]["parameterNames"][&name]=json!(name.strip_prefix("parameter/").unwrap());
        a["programs"]["codec"]["parameters"][&name]=desc(&name,&d);
    }
    let g=&mut a["programs"]["codec"];g["nodes"].as_array_mut().ok_or("E_MODEL: exact codec learning graph")?.extend(nodes);
    g["outputs"][OUTPUT]=json!(out);
    let id=a["profile"].as_str().ok_or("E_MODEL: actual visual profile")?.to_owned();
    let outputs=&mut a["boundaries"]["codec"]["outputs"];let mut port=outputs["reconstruction"].clone();port["semantic_id"]=json!(format!("asterion:{id}/{OUTPUT}"));outputs[OUTPUT]=port;
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["latentSubpixelDecoder"]=json!(POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|r|r.iter_mut().find(|x|x["entry"]=="codec")).ok_or("E_MODEL: exact acquired codec curriculum")?;
    stage["objectives"].as_array_mut().ok_or("E_MODEL: acquired codec objectives")?.extend(objectives());
    verify(&next["architecture"])?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: exact latent pixel decoder changed prior learning or optimizer".into());}
    let names=declarations(grid(&new["architecture"]["programs"]["codec"])?.0)?.into_keys().collect();Ok(names)
}
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let g=&old["architecture"]["programs"]["codec"];let(layout,latent,base)=grid(g)?;
    let count=|v:&Value|->Result<u64>{Ok(u64::try_from(crate::owned_inference::extent(&crate::owned_inference::integers(v)?)?)?)};
    let learned=declarations(layout)?.values().try_fold(0u64,|s,d|->Result<u64>{Ok(s.checked_add(count(&d["shape"])?).ok_or("E_LIMIT: actual latent detail weight count")?)})?;
    let (nodes,_)=branch(layout,&latent,&base,rows(g)?.len(),b)?;
    let mut total=0u64;let mut largest=0u64;for row in nodes{let n=count(&row["shape"])?;total=total.checked_add(n).ok_or("E_LIMIT: actual latent detail node elements")?;largest=largest.max(n);}
    let cells=layout.lh as u128*layout.lw as u128;let macs=u64::try_from(cells*learned as u128)?;
    Ok(json!({"schema":POLICY,"identity":ID,"pixelPhase":layout.f,"newParameters":learned,"masterAndAdamBytes":learned.checked_mul(20).ok_or("E_LIMIT: actual latent detail durable bytes")?,
        "retainedAndRollbackBytes":learned.checked_mul(40).ok_or("E_LIMIT: actual latent detail rollback")?,"sumOfNewNodeF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: actual latent detail activation")?,
        "largestNewNodeF32Bytes":largest.checked_mul(4).ok_or("E_LIMIT: actual latent detail largest tensor")?,"newForwardDenseMultiplyAccumulates":macs,"fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn original_latent_detail_keeps_old_codec_and_recovers_actual_generator_head()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&stop);
        for id in ["E01","E02"]{
            let mut original=super::super::growth::seed_fixture(id)?;
            original["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let old=super::super::interior::construct(&original,&mut b)?.unwrap();
            let old=super::super::codec_radiance::construct(&old,&mut b)?.unwrap();
            let next=construct(&old,&mut b)?.unwrap();assert_eq!(exact_successor(&old,&next,&mut b)?.len(),4);
            let a=&old["architecture"];let z=&next["architecture"];let old_g=&a["programs"]["codec"];let new=&z["programs"]["codec"];
            assert_eq!(rows(new)?.get(..rows(old_g)?.len()),Some(rows(old_g)?.as_slice()));
            assert_eq!(new["outputs"]["reconstruction"],old_g["outputs"]["reconstruction"]);
            assert!(a["parameters"].as_object().unwrap().iter().all(|(key,v)|z["parameters"][key]==*v));
            let published=crate::native_session::initial_acquisition::artwork_corpus_publication_heads(z,&mut b)?;
            let head=&published[ID]["graph"];assert_eq!(head["inputs"]["latent"]["shape"],json!([1,16,32,32]));
            assert_eq!(head["inputs"]["base"]["shape"],json!([1,4,512,512]));
            assert_eq!(head["parameters"].as_object().unwrap().len(),4);
            assert!(head["parameters"].as_object().unwrap().keys().all(|k|k.starts_with(PREFIX)));
            assert_eq!(capacity(&old,&mut b)?["newParameters"],91136);
            let mut changed=next.clone();
            changed["architecture"]["programs"]["codec"]["nodes"][rows(old_g)?.len()]["inputs"][0]=old_g["outputs"]["reconstruction"].clone();
            assert!(crate::native_session::verify_artwork_corpus_heads(&changed["architecture"],&mut b).is_err());
            // Growth of a separate texture specialist moves ordinal suffix
            // edges but cannot change the acquired latent/detail operator.
            let expanded=super::super::packed_growth::construct(&next,&json!([{"id":"another-texture","factor":16,"width":32,"depth":2}]),&mut b)?;
            crate::native_session::verify_artwork_corpus_heads(&expanded["architecture"],&mut b)?;
        }Ok(())
    }
    #[test]fn actual_odd_subpixel_decoding_is_neutral_then_reads_latent_not_raster()->Result<()>{
        use crate::owned_inference as ni;
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let g=Grid{c:1,h:3,w:5,l:1,lh:2,lw:3,f:2,r:1};
        let(nodes,out)=branch(g,"latent","base",0,&mut b)?;
        let evaluate=|latent:Vec<f32>,projection:Vec<f32>|->Result<Vec<f32>>{
            let mut state=BTreeMap::from([("latent".into(),ni::Tensor::new(vec![1,1,2,3],latent)?),
                ("base".into(),ni::Tensor::new(vec![1,1,3,5],vec![0.125;15])?),
                (format!("{PREFIX}lift.weight"),ni::Tensor::new(vec![1,1,1,1],vec![1.])?),
                (format!("{PREFIX}horizontal.weight"),ni::Tensor::new(vec![1,1,1,3],vec![0.;3])?),
                (format!("{PREFIX}vertical.weight"),ni::Tensor::new(vec![1,1,3,1],vec![0.;3])?),
                (format!("{PREFIX}project.weight"),ni::Tensor::new(vec![4,1,1,1],projection)?)]);
            let mut numeric=ni::Budget::new(1<<20,100000);
            for row in &nodes{
                let args=row["inputs"].as_array().unwrap().iter().map(|v|&state[v.as_str().unwrap()]).collect::<Vec<_>>();
                let r=ni::primitive_reference(row["op"].as_str().unwrap(),&args,&row["attrs"],&mut numeric,&stop)?;
                assert_eq!(json!(r.shape),row["shape"]);state.insert(row["id"].as_str().unwrap().to_owned(),r);
            }Ok(state.remove(&out).unwrap().values)
        };
        assert_eq!(evaluate(vec![0.2;6],vec![0.;4])?,vec![0.125;15]);
        let a=evaluate(vec![0.2;6],vec![1.,0.,0.,-1.])?;
        let c=evaluate(vec![0.4;6],vec![1.,0.,0.,-1.])?;
        assert!(a[0]>0.125&&a[1]==0.125&&a[5]==0.125&&a[6]<0.125);assert!(c[0]>a[0]&&c[6]<a[6]);
        assert_eq!(a[4],a[0]);assert_eq!(a[14],a[0]);Ok(())
    }
}
