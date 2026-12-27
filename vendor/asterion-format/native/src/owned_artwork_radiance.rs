//! Same-original observable radiance and coverage supervision at the actual
//! learned flow endpoint. Linear-light first/second moments preserve light
//! energy and highlight concentration; no physical material, depth, IOR or
//! transparency label is inferred from a single image.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
use std::collections::BTreeSet;
pub(crate) const POLICY:&str="exact-original-premultiplied-linear-radiance-pyramid/1";
pub(crate) const EXTENT:&str="radiance_observed_extent";
const WEIGHT:f64=0.25;
fn port(f:usize)->String{format!("observed_radiance_{f}")}
fn levels(h:usize,w:usize)->Vec<(usize,usize,usize)>{let mut rows=Vec::new();for f in [4usize,16]{let u=h.div_ceil(f);let v=w.div_ceil(f);if !rows.iter().any(|&(_,a,z)|a==u&&z==v){rows.push((f,u,v));}}rows}
fn channels(c:usize)->usize{if c==4{7}else{6}}
fn graph_shape(g:&Value)->Result<(usize,usize,usize)>{
    let [1,c,h,w]:[usize;4]=serde_json::from_value(g["inputs"]["source"]["shape"].clone())? else{return Err("E_SHAPE: radiance source NCHW".into())};
    if !matches!(c,3|4)||h==0||w==0{return Err("E_SHAPE: actual Artwork radiance source".into());}Ok((c,h,w))
}
struct Compiler{rows:Vec<Value>,start:usize}
impl Compiler{
    fn add(&mut self,op:&str,inputs:Vec<String>,shape:Value,attrs:Value,b:&mut Budget<'_>)->Result<String>{
        b.branch()?;let id=format!("value/{:08}",self.start.checked_add(self.rows.len()).ok_or("E_LIMIT: actual radiance teacher node")?);
        self.rows.push(json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs}));Ok(id)
    }
    fn unary(&mut self,op:&str,x:&str,shape:&Value,attrs:Value,b:&mut Budget<'_>)->Result<String>{self.add(op,vec![x.to_owned()],shape.clone(),attrs,b)}
    fn binary(&mut self,op:&str,x:&str,z:&str,shape:&Value,b:&mut Budget<'_>)->Result<String>{self.add(op,vec![x.to_owned(),z.to_owned()],shape.clone(),json!({}),b)}
    fn reshape(&mut self,x:&str,shape:Value,b:&mut Budget<'_>)->Result<String>{self.unary("reshape",x,&shape,json!({"shape":shape}),b)}
    fn transpose(&mut self,x:&str,shape:Value,perm:Value,b:&mut Budget<'_>)->Result<String>{self.unary("transpose",x,&shape,json!({"permutation":perm}),b)}
    fn pool(&mut self,wire:&str,c:usize,h:usize,w:usize,oh:usize,ow:usize,b:&mut Budget<'_>)->Result<String>{
        let ch=c.checked_mul(h).ok_or("E_LIMIT: radiance horizontal pooling")?;let cw=c.checked_mul(ow).ok_or("E_LIMIT: radiance vertical pooling")?;
        let a=self.reshape(wire,json!([1,ch,w]),b)?;
        let a=self.transpose(&a,json!([1,w,ch]),json!([0,2,1]),b)?;
        let a=self.unary("adaptive_avg_pool",&a,&json!([1,ow,ch]),json!({"length":ow}),b)?;
        let a=self.transpose(&a,json!([1,ch,ow]),json!([0,2,1]),b)?;
        let a=self.reshape(&a,json!([1,c,h,ow]),b)?;
        let a=self.transpose(&a,json!([1,h,c,ow]),json!([0,2,1,3]),b)?;
        let a=self.reshape(&a,json!([1,h,cw]),b)?;
        let a=self.unary("adaptive_avg_pool",&a,&json!([1,oh,cw]),json!({"length":oh}),b)?;
        let a=self.reshape(&a,json!([1,oh,c,ow]),b)?;
        self.transpose(&a,json!([1,c,oh,ow]),json!([0,2,1,3]),b)
    }
}
/// Exact graph suffix used for construction and structural admission. Existing
/// decoder output remains a full signed-unit raster and production cuts end
/// before these training-only branches.
pub(super) fn suffix(g:&Value,start:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,Vec<(String,String)>)>{
    let(c,h,w)=graph_shape(g)?;let mut q=Compiler{rows:Vec::new(),start};let shape=json!([1,3,h,w]);
    let source=g["outputs"]["protected_endpoint"].as_str().ok_or("E_MODEL: actual learned Artwork endpoint")?;
    let rgb=q.unary("slice",source,&shape,json!({"shape":shape,"start":[0,0,0,0]}),b)?;
    let rgb=q.unary("add",&rgb,&shape,json!({"scalar":1.}),b)?;
    let rgb=q.unary("mul",&rgb,&shape,json!({"scalar":0.5}),b)?;
    let unit=q.unary("clamp",&rgb,&shape,json!({"min":0.,"max":1.}),b)?;
    // Ordered f32 storage at each primitive, exact numeric source targets
    // below use the same piecewise sRGB EOTF and intermediate rounding.
    let low=q.unary("div",&unit,&shape,json!({"scalar":12.92}),b)?;
    let high=q.unary("add",&unit,&shape,json!({"scalar":0.055}),b)?;
    let high=q.unary("div",&high,&shape,json!({"scalar":1.055}),b)?;
    let high=q.unary("log",&high,&shape,json!({}),b)?;
    let high=q.unary("mul",&high,&shape,json!({"scalar":2.4}),b)?;
    let high=q.unary("exp",&high,&shape,json!({}),b)?;
    let select=q.unary("sub",&unit,&shape,json!({"scalar":0.04045}),b)?;
    let select=q.unary("relu",&select,&shape,json!({}),b)?;
    let select=q.unary("not_equal",&select,&shape,json!({"scalar":0.}),b)?;
    let diff=q.binary("sub",&high,&low,&shape,b)?;
    let diff=q.binary("mul",&diff,&select,&shape,b)?;
    let linear=q.binary("add",&low,&diff,&shape,b)?;
    let square=q.binary("mul",&linear,&linear,&shape,b)?;
    let mut parts=Vec::new();
    if c==4{
        let alpha_shape=json!([1,1,h,w]);let alpha=q.unary("slice",source,&alpha_shape,json!({"shape":alpha_shape,"start":[0,3,0,0]}),b)?;
        let alpha=q.unary("add",&alpha,&alpha_shape,json!({"scalar":1.}),b)?;
        let alpha=q.unary("mul",&alpha,&alpha_shape,json!({"scalar":0.5}),b)?;
        let alpha=q.unary("clamp",&alpha,&alpha_shape,json!({"min":0.,"max":1.}),b)?;
        parts.push(q.binary("mul",&linear,&alpha,&shape,b)?);parts.push(q.binary("mul",&square,&alpha,&shape,b)?);parts.push(alpha);
    }else{parts.extend([linear,square]);}
    let n=channels(c);let shape=json!([1,n,h,w]);let moments=q.add("concat",parts,shape.clone(),json!({"axis":1}),b)?;
    let visible=q.binary("mul",&moments,EXTENT,&shape,b)?;
    let mut outputs=Vec::new();for(f,oh,ow)in levels(h,w){outputs.push((port(f),q.pool(&visible,n,h,w,oh,ow,b)?));}
    Ok((q.rows,outputs))
}
fn unit(x:f32)->f32{let shifted=(f64::from(x)+1.)as f32;((f64::from(shifted)*0.5)as f32).clamp(0.,1.)}
fn mul(x:f32,z:f32)->f32{(f64::from(x)*f64::from(z))as f32}
pub(super) fn linear(x:f32)->f32{
    let u=unit(x);let low=(f64::from(u)/12.92)as f32;
    let a=(f64::from(u)+0.055)as f32;let a=(f64::from(a)/1.055)as f32;let a=libm::log(f64::from(a))as f32;
    let a=(f64::from(a)*2.4)as f32;let high=libm::exp(f64::from(a))as f32;
    let t=((f64::from(u)-0.04045)as f32).max(0.);let mask=if t!=0.{1.}else{0.};
    let diff=(f64::from(high)-f64::from(low))as f32;(f64::from(low)+f64::from(mul(diff,mask)))as f32
}
fn pool(values:&[f32],c:usize,h:usize,w:usize,oh:usize,ow:usize,b:&mut Budget<'_>)->Result<Vec<f32>>{
    let horizontal=c.checked_mul(h).and_then(|v|v.checked_mul(ow)).ok_or("E_LIMIT: actual radiance horizontal target")?;
    let count=c.checked_mul(oh).and_then(|v|v.checked_mul(ow)).ok_or("E_LIMIT: actual radiance pooled target")?;
    let mut mid=vec![0f32;horizontal];let mut out=vec![0f32;count];
    // Same exact ordered two-axis averaging and f32 row storage as the
    // native graph. Non-square/odd grids cover all actual source cells.
    for k in 0..c{for y in 0..h{b.check()?;for x in 0..ow{
        let x0=x*w/ow;let x1=((x+1)*w).div_ceil(ow);let mut sum=0f64;
        for i in x0..x1{sum+=f64::from(values[(k*h+y)*w+i]);}
        mid[(k*h+y)*ow+x]=(sum/(x1-x0)as f64)as f32;
    }}}
    for k in 0..c{for y in 0..oh{b.check()?;let y0=y*h/oh;let y1=((y+1)*h).div_ceil(oh);for x in 0..ow{
        let mut sum=0f64;for j in y0..y1{sum+=f64::from(mid[(k*h+j)*ow+x]);}out[(k*oh+y)*ow+x]=(sum/(y1-y0)as f64)as f32;
    }}}
    Ok(out)
}
pub(crate) struct Targets{pub extent:Tensor,pub outputs:Vec<(String,Tensor,Tensor)>}
pub(crate) fn targets(media:&Tensor,valid:&Tensor,b:&mut Budget<'_>)->Result<Targets>{
    let [1,c,h,w]=media.shape.as_slice()else{return Err("E_SHAPE: original radiance source".into())};let(c,h,w)=(*c,*h,*w);
    if !matches!(c,3|4)||h==0||w==0||valid.shape!=media.shape||media.values.len()!=valid.values.len()||
        media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v)){return Err("E_SHAPE: exact radiance original support".into());}
    let area=h.checked_mul(w).ok_or("E_LIMIT: radiance target area")?;let n=channels(c);let count=n.checked_mul(area).ok_or("E_LIMIT: radiance visible target")?;
    if (count as u64).checked_mul(12).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact radiance source teacher".into());}
    b.charge((count as u64).checked_mul(96).ok_or("E_LIMIT: actual radiance teacher work")?,0)?;
    if c.checked_mul(area)!=Some(media.values.len())||valid.values.len()<area{return Err("E_SHAPE: exact radiance original codes".into());}
    let extent=valid.values[..area].to_vec();
    if !(0..c).all(|k|valid.values[k*area..(k+1)*area]==extent){return Err("E_EVIDENCE: inconsistent original radiance extent across channels".into());}let mut moments=vec![0f32;count];
    for p in 0..area{if p%4096==0{b.check()?;}let v=extent[p];if v!=0.&&v!=1.{return Err("E_EVIDENCE: exact radiance original extent".into());}
        if v==0.{continue;}
        let alpha=if c==4{unit(media.values[3*area+p])}else{1.};
        for k in 0..3{let value=media.values[k*area+p];if !value.is_finite()||!(-1.0..=1.0).contains(&value){return Err("E_EVIDENCE: actual original radiance sample".into());}
            let light=linear(value);moments[k*area+p]=mul(light,alpha);moments[(k+3)*area+p]=mul(mul(light,light),alpha);}
        if c==4{moments[6*area+p]=alpha;}
    }
    let mut outputs=Vec::new();for(f,oh,ow)in levels(h,w){
        let target=pool(&moments,n,h,w,oh,ow,b)?;let coverage=pool(&extent,1,h,w,oh,ow,b)?;
        let mut weights=Vec::with_capacity(n*oh*ow);for _ in 0..n{weights.extend_from_slice(&coverage);}
        outputs.push((port(f),Tensor::new(vec![1,n,oh,ow],target)?,Tensor::new(vec![1,n,oh,ow],weights)?));
    }
    Ok(Targets{extent:Tensor::new(vec![1,1,h,w],extent)?,outputs})
}

pub(crate) fn enabled(profile:&Value)->bool{profile["corpusFlowProjection"]["selfSupervision"]["radiancePyramid"]==POLICY}
fn endpoint_end(g:&Value)->Result<usize>{
    g["nodes"].as_array().and_then(|rows|rows.iter().position(|row|row["id"]==g["outputs"]["protected_endpoint"])).map(|i|i+1).ok_or_else(||"E_MODEL: actual Artwork decoded endpoint".into())
}
pub(super) fn extent_descriptor(g:&Value)->Result<Value>{let(_,h,w)=graph_shape(g)?;let mut desc=g["inputs"]["source"].clone();desc["shape"]=json!([1,1,h,w]);Ok(desc)}
pub(super) fn objective(port:&str)->Value{json!({"kind":"l1","output":port,"target":port,"validity":format!("{port}_valid"),"weight":WEIGHT})}
pub(crate) fn verify_graph(profile:&Value,g:&Value,b:&mut Budget<'_>)->Result<()>{
    let rows=g["nodes"].as_array().ok_or("E_MODEL: actual Artwork native-conditioning graph")?;let end=endpoint_end(g)?;
    let outputs=g["outputs"].as_object().ok_or("E_MODEL: actual Artwork field outputs")?;
    let count=outputs.keys().filter(|k|k.starts_with("observed_radiance_")).count();
    if !enabled(profile){if end!=rows.len()||count!=0||g["inputs"].get(EXTENT).is_some(){return Err("E_MODEL: undeclared Artwork radiance teacher".into());}return Ok(());}
    if g["inputs"][EXTENT]!=extent_descriptor(g)?{return Err("E_MODEL: exact radiance observed extent input".into());}
    let (expected,ports)=suffix(g,end,b)?;
    if rows.get(end..end+expected.len())!=Some(expected.as_slice())||count!=ports.len()||ports.iter().any(|(port,wire)|g["outputs"][port]!=*wire){return Err("E_MODEL: actual same-original radiance teacher graph".into());}
    super::coarse_velocity::verify_tail(profile,g,end+expected.len(),b)
}
pub(crate) fn verify_objectives(profile:&Value,g:&Value,stage:&Value)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual Artwork radiance objectives")?;
    let count=rows.iter().filter(|r|!(super::flow_detail::enabled(profile)&&super::flow_detail::is_port(&r["output"]))&&(r["output"].as_str().is_some_and(|v|v.starts_with("observed_radiance_"))||r["target"].as_str().is_some_and(|v|v.starts_with("/observed_radiance_")))).count();
    if !enabled(profile){if count!=0||stage["inputs"].get(EXTENT).is_some(){return Err("E_MODEL: undeclared radiance target supervision".into());}return Ok(());}
    let(_,h,w)=graph_shape(g)?;let levels=levels(h,w);
    if stage["inputs"][EXTENT]!=format!("/{EXTENT}")||count!=levels.len(){return Err("E_MODEL: actual observed radiance extent and objectives".into());}
    for (f,_,_)in levels{let port=port(f);let mut expected=objective(&port);expected["target"]=json!(format!("/{port}"));expected["validity"]=json!(format!("/{port}_valid"));
        if rows.iter().filter(|r|**r==expected).count()!=1{return Err("E_MODEL: exact original radiance pyramid supervision".into());}}
    Ok(())
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02")){return Ok(None);}
    let profile=&a["source"]["imageProfile"];if profile["corpusFlowProjection"]["selfSupervision"]["regions"]!=true||profile["corpusFlowProjection"]["selfSupervision"].get("radiancePyramid").is_some(){return Ok(None);}
    let g=&a["programs"]["native-conditioning"];verify_graph(profile,g,b)?;let end=endpoint_end(g)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|v|v.checked_add(1<<20)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact radiance teacher metadata".into());}
    let (rows,ports)=suffix(g,end,b)?;let descriptor=extent_descriptor(g)?;
    let mut next=old.clone();let arch=&mut next["architecture"];
    arch["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["radiancePyramid"]=json!(POLICY);
    let graph=&mut arch["programs"]["native-conditioning"];
    graph["inputs"][EXTENT]=descriptor;graph["nodes"].as_array_mut().ok_or("E_MODEL: actual radiance teacher graph")?.extend(rows);
    for(port,wire)in &ports{graph["outputs"][port]=json!(wire);}
    let profile_id=arch["profile"].as_str().ok_or("E_MODEL: Artwork radiance source profile")?.to_owned();
    let boundary=&mut arch["boundaries"]["native-conditioning"];
    let mut input=boundary["inputs"]["source"].clone();input["semantic_id"]=json!(format!("asterion:{profile_id}/{EXTENT}"));boundary["inputs"][EXTENT]=input;
    for (port,_)in &ports{let mut output=boundary["outputs"]["protected_endpoint"].clone();output["semantic_id"]=json!(format!("asterion:{profile_id}/{port}"));boundary["outputs"][port]=output;}
    arch["limits"]=super::packed_growth::exact_resource_limits(arch,&arch["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|r|r.iter_mut().find(|row|row["entry"]=="native-conditioning")).ok_or("E_MODEL: actual Artwork radiance curriculum")?;
    stage["inputs"][EXTENT]=json!(EXTENT);
    for(port,_)in &ports{stage["objectives"].as_array_mut().ok_or("E_MODEL: actual Artwork objectives")?.push(objective(port));}
    Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let expected=construct(old,b)?.ok_or("E_INCOMPATIBLE: no new actual Artwork radiance teacher")?;
    if expected!=*new{return Err("E_INCOMPATIBLE: Artwork radiance curriculum changed prior graph, objectives or optimizer".into());}
    let arch=&new["architecture"];crate::native_session::verify_artwork_corpus_heads(arch,b)?;
    Ok(BTreeSet::new())
}

#[cfg(test)]mod tests{
    use super::*;use std::{sync::atomic::AtomicBool,collections::BTreeMap};
    #[test]fn exact_source_radiance_equals_actual_teacher_on_odd_partial_and_transparent_grids()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        for c in [3usize,4]{let(h,w)=(7,19);let area=h*w;let mut values=vec![0f32;c*area];let mut extent=vec![0.;c*area];
            for k in 0..c{for y in 0..h-1{for x in 0..w-2{let p=y*w+x;extent[k*area+p]=1.;values[k*area+p]=if k==3{if x%3==0{-1.}else if x%3==1{0.25}else{1.}}else{((p*17+k*31)%256)as f32/127.5-1.};}}}
            let media=Tensor::new(vec![1,c,h,w],values)?;let valid=Tensor::new(media.shape.clone(),extent.clone())?;
            let actual=targets(&media,&valid,&mut b)?;let graph=json!({"inputs":{"source":{"shape":[1,c,h,w]}},"outputs":{"protected_endpoint":"actual"}});
            let(rows,ports)=suffix(&graph,0,&mut b)?;let mut map=BTreeMap::new();map.insert("actual".to_owned(),media.clone());map.insert(EXTENT.to_owned(),actual.extent.clone());
            let mut numeric=crate::owned_inference::Budget::new(1<<24,1<<28);
            for row in rows{let args=row["inputs"].as_array().unwrap().iter().map(|name|&map[name.as_str().unwrap()]).collect::<Vec<_>>();
                let output=crate::owned_inference::primitive_reference(row["op"].as_str().unwrap(),&args,&row["attrs"],&mut numeric,&stop)?;
                assert_eq!(json!(output.shape),row["shape"]);map.insert(row["id"].as_str().unwrap().to_owned(),output);
            }
            for ((port,target,coverage),(expected,wire))in actual.outputs.iter().zip(ports.iter()){
                assert_eq!(port,expected);assert_eq!(target.shape,map[wire].shape);
                assert_eq!(target.values.iter().map(|v|v.to_bits()).collect::<Vec<_>>(),map[wire].values.iter().map(|v|v.to_bits()).collect::<Vec<_>>());
                assert!(coverage.values.iter().any(|v|*v>0.&&*v<1.));
            }
            if c==4{let mut hidden=media.clone();for i in 0..area{if hidden.values[3*area+i]==-1.{for k in 0..3{hidden.values[k*area+i]=if k==0{1.}else{-1.};}}}let z=targets(&hidden,&valid,&mut b)?;
                for ((_,a,_),(_,z,_))in actual.outputs.iter().zip(z.outputs.iter()){assert_eq!(a.values,z.values);}}
        }Ok(())
    }
    #[test]fn equal_signed_unit_average_does_not_hide_radiance_or_highlight_concentration()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,3,2,2];let mut sharp=Vec::new();for _ in 0..3{sharp.extend([-1.,1.,-1.,1.]);}
        let sharp=Tensor::new(shape.clone(),sharp)?;let flat=Tensor::new(shape.clone(),vec![0.;12])?;let valid=Tensor::new(shape,vec![1.;12])?;
        let a=targets(&sharp,&valid,&mut b)?;let z=targets(&flat,&valid,&mut b)?;
        assert!((a.outputs[0].1.values[0]-0.5).abs()<1e-6);assert!(z.outputs[0].1.values[0]<0.25);
        assert!((a.outputs[0].1.values[3]-0.5).abs()<1e-6);assert!(z.outputs[0].1.values[3]<0.06);Ok(())
    }
}
