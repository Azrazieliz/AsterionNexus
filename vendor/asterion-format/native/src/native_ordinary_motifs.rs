//! E08 ordinary unsupervised local vocabulary. Acquired region embeddings
//! are the input, not names, labels, tags, or an external annotation. One
//! fit pair learns a directional prototype and its own contrast cutoff.
//! Held and query sources cannot update the fitted direction. Recurring
//! visual evidence is not semantic identity or calibrated class membership.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::sync::atomic::AtomicBool;

const PROJECTION: &str = "asterion.e08-ordinary-region-projection/1";
const MODEL: &str = "asterion.e08-ordinary-motif/1";

fn n(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_SHAPE: ordinary region dimension")?)?)}
fn digest(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')))
        .ok_or_else(||"E_EVIDENCE: ordinary original key".into())
}
fn encode(v:&[f64])->Option<String>{
    let scale=v.iter().map(|x|x.abs()).fold(0.,f64::max);
    if scale==0.||!scale.is_finite(){return None;}
    const HEX:&[u8;16]=b"0123456789abcdef";
    let mut out=String::with_capacity(v.len().checked_mul(2)?);
    for &x in v{
        let byte=((x/scale*127.).round().clamp(-127.,127.) as i8)as u8;
        out.push(HEX[(byte>>4)as usize]as char);out.push(HEX[(byte&15)as usize]as char);
    }
    Some(out)
}
fn normalize(v:&mut [f64])->bool{
    let norm=v.iter().map(|x|x*x).sum::<f64>().sqrt();
    if norm==0.||!norm.is_finite(){return false;}
    for x in v{*x/=norm;}true
}
fn decode(s:&Value,d:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    b.charge(u64::try_from(d)?,c)?;
    let wire=s.as_str().ok_or("E_TYPE: ordinary quantized direction")?;
    if wire.len()!=d.checked_mul(2).ok_or("E_LIMIT: direction extent")?{return Err("E_SHAPE: ordinary quantized direction".into())}
    fn digit(x:u8)->Result<u8>{
        match x { b'0'..=b'9'=>Ok(x-b'0'), b'a'..=b'f'=>Ok(x-b'a'+10), _=>Err("E_TYPE: ordinary quantized direction alphabet".into()) }
    }
    let mut out=Vec::with_capacity(d);
    for x in wire.as_bytes().chunks_exact(2){
        let v=((digit(x[0])?<<4)|digit(x[1])?)as i8;
        if v==-128{return Err("E_NUMERIC: ordinary direction quantization".into())}
        out.push(f64::from(v));
    }
    if !normalize(&mut out){return Err("E_NUMERIC: empty ordinary direction".into())}
    Ok(out)
}
fn similarity(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: ordinary learned encoder mismatch".into())}
    b.charge(a.len()as u64,c)?;
    Ok(a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.))
}

/// Store only the compact angular encoding from the actual native tensor.
/// Relative int8 rounding is a representation choice; all fitting and
/// qualifying comparisons use that SAME decoded direction, not a silently
/// higher-precision teacher. Region indices are actual row addresses, not
/// inferred object boundaries. No arbitrary image or channel limit.
pub(crate) fn project(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let f=&q["features"];
    let shape=f["shape"].as_array().filter(|a|a.len()==3).ok_or("E_SHAPE: ordinary native feature tensor")?;
    let (one,rows,d)=(n(&shape[0])?,n(&shape[1])?,n(&shape[2])?);
    if one!=1||rows==0||d<2{return Err("E_SHAPE: ordinary native feature tensor".into())}
    let vals=f["values"].as_array().filter(|a|Some(a.len())==rows.checked_mul(d)).ok_or("E_SHAPE: complete ordinary features")?;
    let bytes=(rows as u64).checked_mul((d as u64).checked_mul(2).and_then(|v|v.checked_add(320)).ok_or("E_LIMIT: projection")?)
        .and_then(|v|v.checked_add((d as u64).checked_mul(8)?)).ok_or("E_LIMIT: projection")?;
    b.reserve(bytes)?;
    let mut out=Vec::new();
    for (i,row) in vals.chunks_exact(d).enumerate(){
        b.charge(d as u64,c)?;
        let x=row.iter().map(|x|x.as_f64().filter(|y|y.is_finite()).ok_or_else(||"E_NUMERIC: ordinary native feature".into())).collect::<Result<Vec<_>>>()?;
        if let Some(wire)=encode(&x){out.push(json!({"region":i,"direction":wire}));}
    }
    Ok(json!({"schema":PROJECTION,"encoding":"relative-symmetric-int8/1","dimension":d,"sourceRegionRows":rows,
        "regions":out,"semanticLabelEstablished":false,"canonicalWrite":false}))
}

struct Rows { d:usize, local:Vec<(usize,Vec<f64>)>, whole:Option<Vec<f64>> }
impl Rows {
    fn read(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if v["schema"]!=PROJECTION||v["encoding"]!="relative-symmetric-int8/1"||
            v["semanticLabelEstablished"]!=false||v["canonicalWrite"]!=false{return Err("E_SCOPE: ordinary region projection".into())}
        let (d,extent)=(n(&v["dimension"])?,n(&v["sourceRegionRows"])?);
        if d<2||extent==0{return Err("E_SHAPE: ordinary projection dimension".into())}
        let rows=v["regions"].as_array().ok_or("E_SHAPE: ordinary region rows")?;
        let amount=(rows.len() as u64).checked_add(1).and_then(|v|v.checked_mul((d as u64).checked_mul(8)?.checked_add(256)?)).ok_or("E_LIMIT: ordinary projection")?;
        b.reserve(amount)?;
        let mut local=Vec::new();let mut seen=BTreeSet::new();let mut whole=vec![0.;d];
        for row in rows{
            let i=n(&row["region"])?;
            if i>=extent||!seen.insert(i){return Err("E_SCOPE: ordinary source region row".into())}
            let x=decode(&row["direction"],d,b,c)?;
            for (a,z) in whole.iter_mut().zip(&x){*a+=z;}
            local.push((i,x));
        }
        let whole=if normalize(&mut whole){Some(whole)}else{None};
        Ok(Self{d,local,whole})
    }
    fn score(&self,center:&[f64],match_i:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64,f64)>>{
        let Some(whole)=self.whole.as_ref()else{return Ok(None)};
        let whole=similarity(center,whole,b,c)?;
        let positive=similarity(center,&self.local[match_i].1,b,c)?;
        let mut other=f64::NEG_INFINITY;
        for (i,(_,v)) in self.local.iter().enumerate(){if i!=match_i{other=other.max(similarity(center,v,b,c)?);}}
        if !other.is_finite(){return Ok(None)}
        Ok(Some((positive,whole,other)))
    }
}
const KEYS:[&str;5]=["source","group","raster","location","projectionDigest"];
fn pin(row:&Value,partition:&str)->Result<Value>{
    if row["partition"]!=partition{return Err("E_SCOPE: ordinary pre-partitioned source".into())}
    let mut result=json!({"partition":partition});
    for key in KEYS{
        result[key]=json!(digest(&row[key])?);
    }
    Ok(result)
}
fn disjoint(a:&Value,z:&Value)->bool{KEYS.iter().all(|&k|a[k]!=z[k])}
#[derive(Clone,Copy)]
struct Best{index:usize,first:f64,second:f64}
impl Best{
    fn new()->Self{Self{index:0,first:f64::NEG_INFINITY,second:f64::NEG_INFINITY}}
    fn add(&mut self,i:usize,v:f64){
        if v>self.first{self.second=self.first;self.first=v;self.index=i;}
        else{self.second=self.second.max(v);}
    }
    fn strict(self)->bool{self.first>self.second&&self.first>0.&&self.second.is_finite()}
}

/// Fit all distinct reciprocal local matches from two actual discovery
/// views. Candidate directions and cutoffs derive only from these two
/// fit sources' same-image competitors and whole-image context; no held
/// group participates. Duplicate regions/ties are inconclusive.
pub(crate) fn fit(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let inputs=q["sources"].as_array().filter(|x|x.len()==2).ok_or("E_SCOPE: two actual study originals")?;
    let pa=pin(&inputs[0],"study")?;let pz=pin(&inputs[1],"study")?;
    if !disjoint(&pa,&pz){return Err("E_EVIDENCE: duplicate ordinary original or representation".into())}
    let a=Rows::read(&inputs[0]["projection"],b,c)?;let z=Rows::read(&inputs[1]["projection"],b,c)?;
    let mut models=Vec::new();
    if a.d!=z.d{return Err("E_SHAPE: ordinary feature space".into())}
    if a.local.len()<2||z.local.len()<2||a.whole.is_none()||z.whole.is_none(){return Ok(json!({"models":models,"canonicalWrite":false}))}
    let whole=similarity(a.whole.as_ref().unwrap(),z.whole.as_ref().unwrap(),b,c)?;
    b.reserve((a.local.len()as u64).checked_add(z.local.len()as u64).and_then(|x|x.checked_mul(48)).ok_or("E_LIMIT: reciprocal matches")?)?;
    let mut left=vec![Best::new();a.local.len()];let mut right=vec![Best::new();z.local.len()];
    for (i,(_,v)) in a.local.iter().enumerate(){
        for (j,(_,w)) in z.local.iter().enumerate(){
            let s=similarity(v,w,b,c)?;
            left[i].add(j,s);right[j].add(i,s);
        }
    }
    for (i,m) in left.iter().copied().enumerate(){
        let j=m.index;
        if !m.strict()||!right[j].strict()||right[j].index!=i||m.first<=whole{continue;}
        b.charge(a.d as u64,c)?;
        let sum=a.local[i].1.iter().zip(&z.local[j].1).map(|(x,y)|x+y).collect::<Vec<_>>();
        let Some(encoded)=encode(&sum)else{continue};
        let center=decode(&json!(encoded),a.d,b,c)?;
        let Some((ap,aw,ao))=a.score(&center,i,b,c)?else{continue};
        let Some((zp,zw,zo))=z.score(&center,j,b,c)?else{continue};
        let low=ap.min(zp);let high=aw.max(ao).max(zw).max(zo).max(0.);
        if low<=high{continue}
        let cutoff=high+(low-high)*0.5;
        b.reserve((a.d as u64).checked_mul(2).and_then(|x|x.checked_add(2048)).ok_or("E_LIMIT: ordinary motif")?)?;
        models.push(json!({"schema":MODEL,"dimension":a.d,"direction":encoded,"cutoff":cutoff,
            "fit":[pa.clone(),pz.clone()],"fitRows":[a.local[i].0,z.local[j].0],
            "fitMinimum":low,"fitCompetition":high,"pairSimilarity":m.first,"pairWholeControl":whole,
            "heldConsumedByFit":false,"semanticLabelEstablished":false,"canonicalWrite":false}));
    }
    Ok(json!({"models":models,"canonicalWrite":false}))
}

/// Test a learned direction on an ordinary held/query view. Query never
/// changes the center or the fitted cutoff. The highest local region must
/// win against BOTH the current original's context and its local rivals.
/// A nonmatch is not a negative semantic annotation.
pub(crate) fn observe(q:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let phase=q["phase"].as_str().filter(|s|matches!(*s,"held"|"query"|"study")).ok_or("E_SCOPE: ordinary motif observation phase")?;
    let source=&q["source"];
    let p=pin(source,phase)?;
    let r=Rows::read(&source["projection"],b,c)?;
    let models=q["models"].as_array().ok_or("E_SHAPE: ordinary motif candidates")?;
    let mut matches=Vec::new();
    let Some(whole)=r.whole.as_ref()else{return Ok(json!({"matches":matches,"canonicalWrite":false}))};
    if r.local.len()<2{return Ok(json!({"matches":matches,"canonicalWrite":false}))}
    for model in models{
        b.charge(1,c)?;
        let m=&model["model"];
        let id=digest(&model["id"])?;
        if m["schema"]!=MODEL||m["heldConsumedByFit"]!=false||m["semanticLabelEstablished"]!=false||m["canonicalWrite"]!=false{return Err("E_SCOPE: ordinary learned motif".into())}
        let cutoff=m["cutoff"].as_f64().filter(|v|v.is_finite()&&*v>=0.&&*v<1.).ok_or("E_NUMERIC: fitted ordinary cutoff")?;
        let fitted=m["fit"].as_array().filter(|a|a.len()==2).ok_or("E_SCOPE: actual ordinary fit pair")?;
        let a=pin(&fitted[0],"study")?;let z=pin(&fitted[1],"study")?;
        if !disjoint(&a,&z){return Err("E_EVIDENCE: ordinary motif fit alias".into())}
        if !disjoint(&p,&a)||!disjoint(&p,&z)||n(&m["dimension"])?!=r.d{continue;}
        let hit=b.with_live_scope(|b|{
            b.reserve((r.d as u64).checked_mul(8).ok_or("E_LIMIT: motif comparison")?)?;
            let center=decode(&m["direction"],r.d,b,c)?;
            let baseline=similarity(&center,whole,b,c)?;
            let mut best=Best::new();
            for(i,(_,row))in r.local.iter().enumerate(){best.add(i,similarity(&center,row,b,c)?);}
            if best.strict()&&best.first>cutoff&&best.first>baseline{
                Ok(Some(json!({"id":id,"region":r.local[best.index].0,
                    "similarity":best.first,"wholeControl":baseline,"localControl":best.second,"cutoff":cutoff,
                    "margin":best.first-cutoff.max(baseline).max(best.second)})))
            }else{Ok(None)}
        })?;
        if let Some(hit)=hit{b.reserve(768)?;matches.push(hit);}
    }
    Ok(json!({"matches":matches,"canonicalWrite":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn original(ch:char,partition:&str,v:Value)->Value{
        let id=ch.to_string().repeat(64);
        json!({"source":id,"group":id,"raster":id,"location":id,"projectionDigest":id,
            "partition":partition,"projection":v})
    }
    fn rows(v:Vec<f64>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        project(&json!({"features":{"shape":[1,v.len()/3,3],"values":v}}),b,c)
    }
    #[test]fn learns_reusable_local_directions_without_labels()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let a=original('a',"study",rows(vec![1.,0.,0.,0.,1.,0.],&mut b,&c)?);
        let z=original('b',"study",rows(vec![1.,0.05,0.,0.,0.,1.],&mut b,&c)?);
        let learned=fit(&json!({"sources":[a,z]}),&mut b,&c)?;
        let models=learned["models"].as_array().unwrap();assert_eq!(models.len(),1);
        let held=original('c',"held",rows(vec![0.,-1.,0.,1.,0.,0.02],&mut b,&c)?);
        let m=json!({"id":"d".repeat(64),"model":models[0]});
        let q=json!({"phase":"held","source":held,"models":[m]});
        let actual=observe(&q,&mut b,&c)?;
        assert_eq!(actual["matches"][0]["region"],1);
        let duplicate=original('a',"held",rows(vec![0.,-1.,0.,1.,0.,0.02],&mut b,&c)?);
        assert!(observe(&json!({"phase":"held","source":duplicate,"models":[m]}),&mut b,&c)?["matches"].as_array().unwrap().is_empty());
        let tied=original('e',"query",rows(vec![1.,0.,0.,1.,0.,0.],&mut b,&c)?);
        assert!(observe(&json!({"phase":"query","source":tied,"models":[m]}),&mut b,&c)?["matches"].as_array().unwrap().is_empty());
        Ok(())
    }
}
