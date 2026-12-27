//! Attribute-specific multi-aperture retrieval. Explicit positive and negative
//! local observations may each have multiple appearance modes. They are not
//! averaged into one subject's centroid, and two independent reviewed source
//! groups must corroborate each side before any proposal is available.
use super::{Budget,Result,Value,json,normalize,vector,sha,qualification_group,adapt,attribute_projection};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

const SCHEMA:&str="asterion.e08-reviewed-attribute-apertures/1";
type Groups=BTreeMap<String,Vec<Vec<f64>>>;
fn held(s:&str)->bool{s.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))}
fn bits(v:&[f64])->Vec<u64>{v.iter().map(|x|if *x==0.{0}else{x.to_bits()}).collect()}
fn dot(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if a.len()!=z.len(){return Err("E_SHAPE: attribute aperture extent".into());}
    b.charge(a.len()as u64,c)?;
    Ok(a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().clamp(-1.,1.))
}
fn second(x:&[f64],groups:&Groups,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let(mut a,mut z)=(-2f64,-2f64);
    for values in groups.values(){
        let mut best=-2f64;
        for v in values{best=best.max(dot(x,v,b,c)?);}
        if best>a{z=a;a=best;}else if best>z{z=best;}
    }
    if z< -1.{return Err("E_EVIDENCE: two independent source groups required".into());}
    Ok(z)
}
fn averaged(groups:&Groups,pop:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<f64>>>{
    let mut result=Vec::new();
    for views in groups.values(){
        let d=views[0].len();
        b.reserve(d as u64*8+128)?;
        let mut v=vec![0.;d];
        for row in views{b.charge(d as u64,c)?;for (a,z) in v.iter_mut().zip(row){*a+=z;}}
        if adapt(&mut v,pop)?{result.push(v);}
    }
    Ok(result)
}
fn nearest(x:&[f64],modes:&[Vec<f64>],b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let mut best:Option<f64>=None;
    for v in modes{let value=dot(x,v,b,c)?;if best.is_none_or(|old|value>old){best=Some(value);}}
    Ok(best)
}
fn correct(score:Option<f64>,positive:bool)->bool{score.is_some_and(|s|if positive{s>0.}else{s<0.})}
pub(super) fn fit(rows:&[&Value],population:&Value,linear:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        // A rare apparent resemblance may be a single misleading source,
        // even when each independent source contains only one observed
        // aperture. Test the corroborated geometry in both cases.
        let mut fit_sign_groups=[BTreeSet::new(),BTreeSet::new()];
        for row in rows{
            b.charge(1,c)?;
            let group=qualification_group(row)?;
            if held(group){continue;}
            let positive=row["positive"].as_bool().ok_or("E_EVIDENCE: explicit reviewed attribute sign")?;
            if fit_sign_groups[usize::from(positive)].insert(group){b.reserve(128)?;}
        }
        if fit_sign_groups.iter().any(|g|g.len()<2){return Ok(Value::Null);}
        let mut fit:[Groups;2]=Default::default();let mut check:[Groups;2]=Default::default();
        let mut seen=BTreeSet::new();let mut train_vectors=BTreeMap::<Vec<u64>,usize>::new();let mut d=None;
        // First pass: fit only. The exact-source/aperture/sign combination
        // is not multiplied by identical reviewed rows or source revisions.
        for phase in [false,true]{
            let mut held_vectors=BTreeMap::<Vec<u64>,usize>::new();
            for row in rows{
                b.charge(1,c)?;
                let source=sha(&row["source"])?;let group=qualification_group(row)?;
                if held(group)!=phase{continue;}
                let k=usize::from(row["positive"].as_bool().ok_or("E_EVIDENCE: explicit reviewed attribute sign")?);
                let aperture=row["aperture"].as_str().filter(|x|!x.is_empty()).unwrap_or("sole-observation");
                b.reserve((source.len()+aperture.len()+128)as u64)?;
                if !seen.insert((source,aperture,k)){continue;}
                let mut x=vector(&row["embedding"])?;
                if d.is_some_and(|n|n!=x.len())||!normalize(&mut x){return Err("E_SHAPE: reviewed attribute aperture".into());}
                d=Some(x.len());b.charge(x.len()as u64,c)?;b.reserve(x.len()as u64*16+256)?;
                let key=bits(&x);
                if let Some(prior)=train_vectors.get(&key){
                    if *prior!=k{return Ok(Value::Null);}continue;
                }
                if phase{
                    if let Some(prior)=held_vectors.insert(key,k){if prior!=k{return Ok(Value::Null);}continue;}
                    check[k].entry(group.to_owned()).or_default().push(x);
                }else{train_vectors.insert(key,k);fit[k].entry(group.to_owned()).or_default().push(x);}
            }
        }
        if fit.iter().any(|sign|sign.len()<2)||check.iter().any(Groups::is_empty){return Ok(Value::Null);}
        let raw=[averaged(&fit[0],&Value::Null,b,c)?,averaged(&fit[1],&Value::Null,b,c)?];
        let adapted=[averaged(&fit[0],population,b,c)?,averaged(&fit[1],population,b,c)?];
        let mut outcomes=BTreeMap::<&str,(bool,bool)>::new();let mut held_count=0usize;
        for (k,groups) in check.iter().enumerate(){
            for (group,views) in groups{
                for x in views{
                    let positive=k==1;
                    let proposal=second(x,&fit[1],b,c)?-second(x,&fit[0],b,c)?;
                    let old_raw=nearest(x,&raw[1],b,c)?.zip(nearest(x,&raw[0],b,c)?).map(|(a,z)|a-z);
                    let mut y=x.clone();if !adapt(&mut y,population)?{continue;}
                    let old_adapted=nearest(&y,&adapted[1],b,c)?.zip(nearest(&y,&adapted[0],b,c)?).map(|(a,z)|a-z);
                    let old_linear=attribute_projection::score(linear,x,b,c)?;
                    let baseline=correct(old_raw,positive)||correct(old_adapted,positive)||correct(old_linear,positive);
                    let current=correct(Some(proposal),positive);
                    if baseline&&!current{return Ok(Value::Null);}
                    let entry=outcomes.entry(group).or_insert((true,false));
                    entry.0&=current;entry.1|=!baseline&&current;held_count+=1;
                }
            }
        }
        let gains=outcomes.values().filter(|(all,gain)|*all&&*gain).count();
        if outcomes.len()<2||gains==0{return Ok(Value::Null);}
        // The serialized Value is temporarily resident alongside the fitted
        // vectors. Account for that actual representation before cloning.
        let mut output_bytes=2048u64;let mut output_work=0u64;
        for group in &fit{
            for(source,views)in group{
                output_bytes=output_bytes.checked_add(source.len()as u64+256).ok_or("E_LIMIT: attribute aperture output")?;
                for view in views{
                    let n=view.len()as u64;
                    output_bytes=output_bytes.checked_add(n.checked_mul(48).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: attribute aperture output")?)
                        .ok_or("E_LIMIT: attribute aperture output")?;
                    output_work=output_work.checked_add(n).ok_or("E_LIMIT: attribute aperture output work")?;
                }
            }
        }
        b.reserve(output_bytes)?;b.charge(output_work,c)?;
        Ok(json!({"schema":SCHEMA,"state":"qualified-attribute-aperture-priority","dimension":d,
            "fitViews":{"negative":fit[0],"positive":fit[1]},"heldSourceGroups":outcomes.len(),"heldApertures":held_count,
            "improvedSourceGroups":gains,"requiresMultipleAperturesPerSource":false,"baseline":"fit-only-raw-and-adapted-averages-plus-qualified-linear-projection",
            "sourceDisjoint":true,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}))
    })
}
pub(super) fn score(model:&Value,raw:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
    if model.is_null(){return Ok(None);}
    if model["schema"]!=SCHEMA||model["state"]!="qualified-attribute-aperture-priority"||
        model["sourceDisjoint"]!=true||model["canonicalWrite"]!=false||model["confidenceCalibrated"]!=false||
        model["exclusionAuthority"]!=false||model["dimension"]!=json!(raw.len())||model["improvedSourceGroups"].as_u64().unwrap_or(0)==0{
        return Err("E_EVIDENCE: exact reviewed attribute aperture authority".into());
    }
    b.with_live_scope(|b|{
        b.reserve(raw.len()as u64*16+256)?;
        let mut x=raw.to_vec();if !normalize(&mut x){return Ok(None);}
        let mut margins=[-2f64;2];
        for(k,sign)in ["negative","positive"].iter().enumerate(){
            let groups=model["fitViews"][*sign].as_object().ok_or("E_TYPE: actual fitted attribute groups")?;
            if groups.len()<2{return Err("E_EVIDENCE: independent attribute group support".into());}
            let(mut a,mut z)=(-2f64,-2f64);
            for (group,rows) in groups{
                if group.len()!=64||!group.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))||held(group){
                    return Err("E_SCOPE: exact fit group identity".into());
                }
                let mut best=-2f64;
                for row in rows.as_array().filter(|r|!r.is_empty()).ok_or("E_TYPE: fit group apertures")?{
                    if row.as_array().is_none_or(|v|v.len()!=x.len()){return Err("E_SHAPE: exact fitted aperture extent".into());}
                    let v=vector(row)?;
                    if (v.iter().map(|x|x*x).sum::<f64>()-1.).abs()>1e-8{return Err("E_NUMERIC: normalized fitted aperture".into());}
                    best=best.max(dot(&x,&v,b,c)?);
                }
                if best>a{z=a;a=best;}else if best>z{z=best;}
            }
            margins[k]=z;
        }
        Ok(Some((margins[1],margins[0])))
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn single_aperture_sources_can_corroborate_rare_view_against_isolated_false_match(){
        let row=|source:char,positive:bool,degrees:f64|{
            let theta=degrees.to_radians();
            json!({"source":source.to_string().repeat(64),"positive":positive,
                "scope":"subject","aperture":"one-real-region","embedding":[theta.cos(),theta.sin()]})
        };
        let examples=[row('1',true,20.),row('2',true,40.),row('3',false,0.),row('5',false,180.),
            row('4',true,5.),row('8',false,-90.)];
        let mut b=Budget::new(1<<20,1<<20);let c=AtomicBool::new(false);
        let model=fit(&examples.iter().collect::<Vec<_>>(),&Value::Null,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(model["state"],"qualified-attribute-aperture-priority");
        assert_eq!(model["improvedSourceGroups"],1);
        let theta=5f64.to_radians();
        let (p,n)=score(&model,&[theta.cos(),theta.sin()],&mut b,&c).unwrap().unwrap();
        assert!(p>n);
        let (p,n)=score(&model,&[0.,-1.],&mut b,&c).unwrap().unwrap();
        assert!(p<n);
        // Another copy of the same fitting depiction does not meet the
        // independent source threshold for the positive class.
        let mut linked=examples.clone();linked[1]["qualificationGroup"]=json!("1".repeat(64));
        assert!(fit(&linked.iter().collect::<Vec<_>>(),&Value::Null,&Value::Null,&mut b,&c).unwrap().is_null());
    }
}
