//! Learn an actual visual trait independently of Character identity.
//! Identity-correlated observations alone cannot identify this trait on a
//! different Character. Use within-Character positive/negative contrasts,
//! hold out entire Characters (and all their original source groups), and
//! retain only a law that improves previously missed held views without
//! introducing a new error. The result is a retrieval witness, not truth.
use super::{Budget,Result,Value,json,qualification_group,vector,normalize,identity_metric};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

#[derive(Default)]
struct Aperture<'a>{
    group:&'a str,
    identities:BTreeSet<&'a str>,
    denied:BTreeSet<&'a str>,
    attributes:BTreeMap<&'a str,(bool,&'a Value)>,
    conflicts:BTreeSet<&'a str>,
}
#[derive(Clone,Copy)]
struct Observation<'a>{identity:&'a str,source:&'a str,group:&'a str,positive:bool,value:&'a Value}
fn held(id:&str)->bool{
    // The partition does not use the trait, numerical feature or outcome.
    // Every portrayal of an identity stays on the same side.
    Sha256::digest(id.as_bytes())[0]&3==0
}
fn dot(x:&[f64],y:&[f64])->f64{x.iter().zip(y).map(|(a,z)|a*z).sum()}
fn exact(v:&[f64])->Vec<u64>{v.iter().map(|x|if *x==0.{0}else{x.to_bits()}).collect()}

pub(super) fn fit(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut apertures=BTreeMap::<(&str,&str),Aperture>::new();
    let mut group_identities=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in rows{
        b.charge(1,c)?;
        if row["scope"]!="subject"{continue}
        let Some(ap)=row["aperture"].as_str().filter(|s|!s.is_empty()&&*s!="sole-observation")else{continue};
        let source=super::sha(&row["source"])?;let group=qualification_group(row)?;
        let term=super::text(&row["term"])?;let positive=row["positive"].as_bool().ok_or("E_EVIDENCE: reviewed trait polarity")?;
        b.reserve(256)?;
        let entry=apertures.entry((source,ap)).or_default();
        entry.group=group;
        if identity_metric::identity(term){
            if positive{entry.identities.insert(term);group_identities.entry(group).or_default().insert(term);}
            else{entry.denied.insert(term);}
        }else if let Some((prior,feature))=entry.attributes.insert(term,(positive,&row["embedding"])){
            if prior!=positive||feature!=&row["embedding"]{entry.conflicts.insert(term);}
        }
    }
    let mut classes=BTreeMap::<&str,Vec<Observation<'_>>>::new();
    for ((source,_),entry)in apertures{
        // If the same original group depicts several different identities,
        // it cannot independently teach one identity while testing another.
        if entry.identities.len()!=1||group_identities[entry.group].len()!=1{continue}
        let id=*entry.identities.first().unwrap();
        if entry.denied.contains(id){continue}
        for (term,(positive,value))in entry.attributes{
            if entry.conflicts.contains(term){continue}
            b.charge(1,c)?;b.reserve(96)?;
            classes.entry(term).or_default().push(Observation{identity:id,source,group:entry.group,positive,value});
        }
    }
    let mut result=serde_json::Map::new();
    for (term,observations)in classes{
        if let Some(law)=b.with_live_scope(|b|fit_class(&observations,b,c))?{
            let extent=crate::native_program::value_bytes(&law,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent)?;result.insert(term.into(),law);
        }
    }
    Ok(Value::Object(result))
}

#[derive(Default)]
struct Pair{signs:[Vec<Vec<f64>>;2]}
fn mean(xs:&[Vec<f64>],d:usize)->Vec<f64>{
    let mut m=vec![0.;d];
    for x in xs{for(j,v)in x.iter().enumerate(){m[j]+=v;}}
    for v in &mut m{*v/=xs.len()as f64;}m
}
fn fit_class(rows:&[Observation<'_>],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    // Every actual identity must supply positive AND negative depictions
    // from distinct original groups. Neither an identity prior nor a
    // canonical CH trait is used as a visual label.
    let mut groups=BTreeMap::<(&str,&str),Pair>::new();
    let mut witnesses=BTreeMap::<Vec<u64>,(&str,bool)>::new();
    let mut d=0;
    for r in rows{
        let mut v=vector(r.value)?;if !normalize(&mut v){continue}
        if d==0{d=v.len();}if d!=v.len(){return Err("E_SHAPE: exact trait transfer embedding".into())}
        b.charge(d as u64*4,c)?;b.reserve(d as u64*16+256)?;
        let key=exact(&v);
        if let Some(&(prior,sign))=witnesses.get(&key){
            if sign!=r.positive{return Ok(None)}
            // Same exact feature cannot provide independent evidence.
            // If repeated across distinct identities, reject this class.
            if prior!=r.identity{return Ok(None)}
            continue
        }
        witnesses.insert(key,(r.identity,r.positive));
        groups.entry((r.identity,r.group)).or_default().signs[usize::from(r.positive)].push(v);
    }
    if d==0{return Ok(None)}
    let mut identities=BTreeMap::<&str,Pair>::new();
    let mut sources=BTreeSet::new();
    for ((id,group),pair)in groups{
        // Opposite observed appearances from one original cannot provide
        // the two independent depictions required for this contrast.
        if pair.signs.iter().all(|r|!r.is_empty()){continue}
        for (k,values)in pair.signs.into_iter().enumerate(){
            if values.is_empty(){continue}
            b.charge((values.len()as u64).saturating_mul(d as u64),c)?;
            let entry=&mut identities.entry(id).or_default().signs[k];
            if held(id){entry.extend(values);}else{entry.push(mean(&values,d));}
            sources.insert(group);
        }
    }
    identities.retain(|_,p|p.signs.iter().all(|s|!s.is_empty()));
    let fitted=identities.iter().filter(|(id,_)|!held(id)).collect::<Vec<_>>();
    let tested=identities.iter().filter(|(id,_)|held(id)).collect::<Vec<_>>();
    if fitted.len()<2||tested.len()<2{return Ok(None)}
    let mut direction=vec![0.;d];
    let mut centers=Vec::new();
    // Each independent Character has one vote: its own observed positive
    // minus negative vector. This removes the shared Character component,
    // unlike a positive/negative global prototype from disjoint subjects.
    for (_,p)in &fitted{
        let a=mean(&p.signs[0],d);let z=mean(&p.signs[1],d);
        let mut delta=z.iter().zip(&a).map(|(a,z)|a-z).collect::<Vec<_>>();
        if !normalize(&mut delta){return Ok(None)}
        for(j,v)in delta.iter().enumerate(){direction[j]+=v;}
        centers.push((a,z,delta));
        b.charge(d as u64*6,c)?;
    }
    if !normalize(&mut direction)||centers.iter().any(|(_,_,delta)|dot(delta,&direction)<=0.){return Ok(None)}
    let intercept=centers.iter().map(|(a,z,_)|(dot(a,&direction)+dot(z,&direction))*0.5).sum::<f64>()/centers.len()as f64;
    if !intercept.is_finite(){return Ok(None)}
    let mut baseline_bank=[Vec::new(),Vec::new()];
    for (_,p)in &fitted{for(k,refs)in p.signs.iter().enumerate(){for reference in refs{
        b.charge(d as u64,c)?;b.reserve(d as u64*8+32)?;
        let mut v=reference.clone();if normalize(&mut v){baseline_bank[k].push(v);}
    }}}
    let mut improvement=0u64;let mut checked=0u64;
    for (_,p)in &tested{
        let mut gained=false;
        for(k,views)in p.signs.iter().enumerate(){for v in views{
            // Incumbent comparator: nearest fit-only source-group mean,
            // independently projected to unit norm for cosine similarity.
            let mut best=[-2.;2];
            for(s,refs)in baseline_bank.iter().enumerate(){for x in refs{
                b.charge(d as u64,c)?;
                best[s]=f64::max(best[s],dot(v,x));
            }}
            let before=best[k]>best[1-k];
            let delta=dot(v,&direction)-intercept;
            let after=if k==1{delta>0.}else{delta<0.};
            checked+=1;
            // A paired held identity with any failed view does not
            // demonstrate transferable recognition, even if baseline failed.
            if !after{return Ok(None)}
            gained|=!before;
        }}
        if gained{improvement+=1;}
    }
    if improvement==0{return Ok(None)}
    Ok(Some(json!({"schema":"asterion.e08-identity-disjoint-trait/1","direction":direction,"intercept":intercept,
        "fitIdentities":fitted.iter().map(|(id,_)|**id).collect::<Vec<_>>(),
        "heldIdentities":tested.iter().map(|(id,_)|**id).collect::<Vec<_>>(),
        "checkedHeldViews":checked,"improvedHeldIdentities":improvement,"reviewedSourceGroups":sources,
        "reviewedExactSources":rows.iter().map(|r|r.source).collect::<BTreeSet<_>>(),
        "baseline":"fit-only-raw-cosine-source-group-neighbours","identityDisjoint":true,
        "canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false})))
}

pub(super) fn score(model:&Value,raw:&[f64],source:&str,source_group:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if model.is_null(){return Ok(None)}
    if model["schema"]!="asterion.e08-identity-disjoint-trait/1"||model["identityDisjoint"]!=true||
        model["canonicalWrite"]!=false||model["confidenceCalibrated"]!=false||model["exclusionAuthority"]!=false||
        model["improvedHeldIdentities"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: identity-disjoint trait law".into())}
    if model["reviewedExactSources"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(source)))||
        model["reviewedSourceGroups"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(source_group))){return Ok(None)}
    let direction=vector(&model["direction"])?;
    if direction.len()!=raw.len()||(dot(&direction,&direction)-1.).abs()>1e-8{return Err("E_SHAPE: identity-disjoint trait direction".into())}
    let intercept=model["intercept"].as_f64().filter(|x|x.is_finite()&&x.abs()<=1.).ok_or("E_NUMERIC: trait intercept")?;
    b.charge(raw.len()as u64*2,c)?;
    let mut v=raw.to_vec();if !normalize(&mut v){return Ok(None)}
    Ok(Some(dot(&direction,&v)-intercept))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn fixture()->Vec<Value>{
        let ids=(1..500).map(|i|format!("CH{i}")).filter(|id|!held(id)).take(2)
            .chain((1..500).map(|i|format!("CH{i}")).filter(|id|held(id)).take(2)).collect::<Vec<_>>();
        let mut rows=Vec::new();
        let views=[[[0.,-0.2,1.],[1.,0.2,0.]],[[0.,-0.2,-1.],[-1.,0.2,0.]],
            [[1.,-0.15,0.05],[0.05,0.15,1.]],[[-1.,-0.12,0.08],[0.08,0.12,-1.]]];
        for(i,identity)in ids.iter().enumerate(){for(k,features)in views[i].iter().enumerate(){
            let source=format!("{:064x}",i*2+k+1);
            for(term,positive)in[(identity.as_str(),true),("SPnew",k==1)]{
                rows.push(json!({"source":source,"scope":"subject","aperture":"exact-1","term":term,"positive":positive,"embedding":features}));
            }
        }}
        rows
    }
    #[test]
    fn ordinary_fit_and_predict_expose_identity_disjoint_witness_without_identity_probabilities()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let edition="a".repeat(64);
        let model=super::super::fit(&json!({"edition":edition,"examples":rows}),&mut b,&c)?;
        assert_eq!(model["identityDisjointAttributeTransfer"]["SPnew"]["improvedHeldIdentities"],2);
        let q=json!({"model":model,"edition":edition,"scope":"subject","source":"b".repeat(64),"embedding":[0.05,0.17,0.99]});
        let found=super::super::predict(&q,&mut b,&c)?;
        let trait_row=found.as_array().unwrap().iter().find(|r|r["term"]=="SPnew").expect("ordinary attribute proposal");
        assert_eq!(trait_row["attributeIdentityTransferEvidence"]["identityDisjoint"],true);
        assert_eq!(trait_row["calibrated"],false);assert_eq!(trait_row["exclusionAuthority"],false);
        assert!(trait_row["attributeIdentityTransferEvidence"]["margin"].as_f64().unwrap()>0.);
        let mut seen=q;seen["source"]=rows[0]["source"].clone();
        let reused=super::super::predict(&seen,&mut b,&c)?;
        assert!(!reused.as_array().unwrap().iter().any(|r|r["term"]=="SPnew"));
        Ok(())
    }
    #[test]
    fn unseen_characters_transfer_trait_despite_conflicting_identity_appearance()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let result=fit(&rows,&mut b,&c)?;
        let law=&result["SPnew"];
        assert_eq!(law["improvedHeldIdentities"],2);
        assert_eq!(law["checkedHeldViews"],4);
        assert_eq!(law["fitIdentities"].as_array().unwrap().len(),2);
        assert_eq!(law["heldIdentities"].as_array().unwrap().len(),2);
        assert!(score(law,&[0.05,0.17,0.99],&"a".repeat(64),&"a".repeat(64),&mut b,&c)?.unwrap()>0.);
        assert!(score(law,&[0.05,-0.17,0.99],&"a".repeat(64),&"a".repeat(64),&mut b,&c)?.unwrap()<0.);
        let source=rows[0]["source"].as_str().unwrap();
        assert!(score(law,&[0.05,0.17,0.99],source,source,&mut b,&c)?.is_none());
        let mut defective=rows.clone();defective[9]["embedding"]=json!([0.9,0.15,0.05]);
        assert!(fit(&defective,&mut b,&c)?["SPnew"].is_null());
        let mut leak=rows;let group=leak[0]["source"].clone();for row in &mut leak[8..10]{row["qualificationGroup"]=group.clone();}
        assert!(fit(&leak,&mut b,&c)?["SPnew"].is_null());
        Ok(())
    }
}
