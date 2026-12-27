//! Interpolate between independently observed appearance views of one CH.
//! This is held-reviewed retrieval geometry, not an identity probability.
use super::{Budget,Result,Value,json,weighted,Sample,identity};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
const SCHEMA:&str="asterion.e08-reviewed-view-interpolation/1";
type Views=Vec<Vec<f64>>;
type Bank=BTreeMap<String,BTreeMap<String,Views>>;
fn dot(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: exact view interpolation extent".into());}
    b.charge(a.len()as u64,c)?;Ok(a.iter().zip(z).map(|(a,z)|a*z).sum::<f64>().clamp(-1.,1.))
}
fn interpolate(x:&[f64],groups:&BTreeMap<String,Views>,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let(mut first,mut second):(Option<(f64,&[f64])>,Option<(f64,&[f64])>)=(None,None);
    for views in groups.values(){
        let mut best:Option<(f64,&[f64])>=None;
        for v in views{let score=dot(x,v,b,c)?;if best.is_none_or(|old|score>old.0){best=Some((score,v));}}
        if let Some(best)=best{
            if first.is_none_or(|old|best.0>old.0){second=first;first=Some(best);}
            else if second.is_none_or(|old|best.0>old.0){second=Some(best);}
        }
    }
    let Some((p,u))=first else{return Err("E_EVIDENCE: no observed view".into());};
    let Some((q,v))=second else{return Ok(p);};
    // Unit spherical interpolation: project onto the positive cone spanned
    // by two actual independent source views, not an unobserved label or
    // arbitrary augmentation. The interpolant never extrapolates.
    let r=dot(u,v,b,c)?;let denom=1.-r*r;
    if denom<=1e-12{return Ok(p);}
    let a=p-r*q;let z=q-r*p;
    if a<=0.||z<=0.{return Ok(p);}
    let gain=((p*a+q*z)/denom).max(0.).sqrt().min(1.);
    Ok(p.max(gain))
}
fn scores(x:&[f64],bank:&Bank,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<String,f64>>{
    let mut out=BTreeMap::new();for(id,groups)in bank{
        b.charge(1,c)?;b.reserve(id.len()as u64+96)?;
        out.insert(id.clone(),interpolate(x,groups,b,c)?);
    }Ok(out)
}
pub(super) fn fit(train:&BTreeMap<&str,Vec<&Sample<'_>>>,held:&[(&Sample<'_>,usize,usize,usize)],
    weights:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut bank=Bank::new();
        for (&id,rows) in train{for row in rows{
            let mut v=row.embedding.to_vec();b.charge(v.len()as u64,c)?;
            if weighted(&mut v,weights)?{b.reserve(v.len()as u64*8+256)?;
                bank.entry(id.to_owned()).or_default().entry(row.source.to_owned()).or_default().push(v);}
        }}
        if bank.len()<2||bank.values().all(|groups|groups.len()<2){return Ok(Value::Null);}
        let mut frontier=0usize;let mut outcomes=BTreeMap::<&str,(bool,bool)>::new();let mut classes=BTreeSet::new();
        for &(row,raw,population,diagonal) in held{
            let mut x=row.embedding.to_vec();if !weighted(&mut x,weights)?{continue;}
            let ranked=b.with_live_scope(|b|scores(&x,&bank,b,c))?;
            let own=*ranked.get(row.identity).ok_or("E_EVIDENCE: exact interpolated identity roster")?;
            let rank=1+ranked.iter().filter(|(id,s)|id.as_str()!=row.identity&&**s>=own).count();
            classes.insert(row.identity);frontier=frontier.max(rank);
            let e=outcomes.entry(row.source).or_default();
            e.0|=rank>raw||rank>population||rank>diagonal;
            e.1|=rank<diagonal&&rank<raw.min(population);
        }
        let gains=outcomes.values().filter(|e|!e.0&&e.1).count();
        if classes.len()<2||gains==0||outcomes.values().any(|e|e.0){return Ok(Value::Null);}
        Ok(json!({"schema":SCHEMA,"state":"qualified-view-interpolation-priority","weights":weights,
            "fitViews":bank,"heldOutRecallFrontier":frontier,"heldOriginals":outcomes.len(),"improvedOriginals":gains,
            "sourceDisjoint":true,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}))
    })
}
pub(super) fn retrieve(model:&Value,raw:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<(String,f64)>>{
    if model.is_null()||model["state"]!="qualified-view-interpolation-priority"{return Ok(Vec::new());}
    if model["schema"]!=SCHEMA||model["sourceDisjoint"]!=true||model["canonicalWrite"]!=false||
        model["confidenceCalibrated"]!=false||model["exclusionAuthority"]!=false||model["improvedOriginals"].as_u64().unwrap_or(0)==0{
        return Err("E_EVIDENCE: exact qualified interpolation geometry".into());
    }
    b.with_live_scope(|b|{
        let mut x=raw.to_vec();let w=super::vector(&model["weights"])?;
        if !weighted(&mut x,&w)?{return Ok(Vec::new());}
        let mut bank=Bank::new();
        for(id,groups) in model["fitViews"].as_object().ok_or("E_TYPE: reviewed interpolation roster")?{
            if !identity(id){return Err("E_SCOPE: reviewed interpolation identity".into());}
            let mut by_group=BTreeMap::new();
            for(group,rows) in groups.as_object().ok_or("E_TYPE: reviewed interpolation source groups")?{
                if group.len()!=64||!group.bytes().all(|n|n.is_ascii_hexdigit()){return Err("E_EVIDENCE: exact interpolation source group".into());}
                let mut views=Vec::new();
                for row in rows.as_array().filter(|r|!r.is_empty()).ok_or("E_EVIDENCE: actual interpolation views")?{
                    let v=super::vector(row)?;b.charge(v.len()as u64,c)?;
                    if v.len()!=x.len()||(v.iter().map(|n|n*n).sum::<f64>()-1.).abs()>1e-8{return Err("E_SHAPE: normalized interpolation view".into());}
                    b.reserve(v.len()as u64*8+128)?;views.push(v);
                }by_group.insert(group.clone(),views);
            }bank.insert(id.clone(),by_group);
        }
        let mut ranked=scores(&x,&bank,b,c)?.into_iter().collect::<Vec<_>>();
        ranked.sort_by(|a,z|z.1.total_cmp(&a.1).then_with(||a.0.cmp(&z.0)));
        let frontier=usize::try_from(model["heldOutRecallFrontier"].as_u64().filter(|n|*n>0&&*n<=ranked.len()as u64).ok_or("E_EVIDENCE: evaluated interpolation frontier")?)?;
        let cut=ranked[frontier-1].1;
        ranked.retain(|(_,s)|*s>=cut);Ok(ranked)
    })
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn only_distinct_observed_sources_can_interpolate_novel_view(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let x=[std::f64::consts::FRAC_1_SQRT_2;2];
        let groups=BTreeMap::from([("one".into(),vec![vec![1.,0.],vec![0.,1.]])]);
        assert!((interpolate(&x,&groups,&mut b,&c).unwrap()-x[0]).abs()<1e-12);
        let groups=BTreeMap::from([("one".into(),vec![vec![1.,0.]]),("two".into(),vec![vec![0.,1.]])]);
        assert!((interpolate(&x,&groups,&mut b,&c).unwrap()-1.).abs()<1e-12);
    }
}
