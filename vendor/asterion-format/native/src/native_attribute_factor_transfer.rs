//! Factorial local visual learning.  Explicitly observed combinations of two
//! traits on one exact subject aperture provide controls for separating their
//! visual variation. Neither a missing tag nor a K07 identity prior is a label.
//! A direction is fitted on complete independent CH groups and qualified on
//! wholly different CHs; it does not become a calibrated observation.
use super::{Budget,Result,Value,json,qualification_group,vector,normalize,identity_metric};
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
const SCHEMA:&str="asterion.e08-factorial-local-trait/1";
#[derive(Default)]
struct Aperture<'a>{
    group:&'a str,id:BTreeMap<&'a str,&'a Value>,denied:BTreeSet<&'a str>,
    cues:BTreeMap<&'a str,(bool,&'a Value)>,conflict:BTreeSet<&'a str>,
}
type Cells<'a>= [Vec<(&'a str,&'a str,&'a Value)>;4];
fn held(id:&str)->bool{Sha256::digest(id.as_bytes())[0]&3==0}
fn dot(a:&[f64],z:&[f64])->f64{a.iter().zip(z).map(|(a,z)|a*z).sum()}
fn mean(rows:&[Vec<f64>],d:usize)->Vec<f64>{
    let mut v=vec![0.;d];for row in rows{for(a,z)in v.iter_mut().zip(row){*a+=*z;}}
    for x in &mut v{*x/=rows.len()as f64;}v
}
fn delta(c:&[Vec<f64>;4],axis:usize)->Vec<f64>{
    let other=axis^1;
    let mut d=c[0].iter().enumerate().map(|(j,a)|
        (c[1<<axis][j]-a+c[3][j]-c[1<<other][j])*0.5).collect::<Vec<_>>();
    if !normalize(&mut d){d.fill(0.);}d
}
fn bit_key(v:&[f64])->Vec<u64>{v.iter().map(|x|if *x==0.{0}else{x.to_bits()}).collect()}
pub(super) fn fit(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut apertures=BTreeMap::<(&str,&str),Aperture>::new();
    let mut group_ids=BTreeMap::<&str,BTreeSet<&str>>::new();
    for row in rows{
        b.charge(1,c)?;if row["scope"]!="subject"{continue}
        let Some(ap)=row["aperture"].as_str().filter(|s|!s.is_empty()&&*s!="sole-observation")else{continue};
        let source=super::sha(&row["source"])?;let group=qualification_group(row)?;
        let term=super::text(&row["term"])?;let sign=row["positive"].as_bool().ok_or("E_EVIDENCE: factorial trait polarity")?;
        b.reserve(256)?;
        let a=apertures.entry((source,ap)).or_default();a.group=group;
        if identity_metric::identity(term){
            if sign{if a.id.insert(term,&row["embedding"]).is_some_and(|old|old!=&row["embedding"]){a.conflict.insert(term);}group_ids.entry(group).or_default().insert(term);}else{a.denied.insert(term);}
        }else if let Some((prior,value))=a.cues.insert(term,(sign,&row["embedding"])){
            if prior!=sign||value!=&row["embedding"]{a.conflict.insert(term);}
        }
    }
    // Build sparse actual observed factorial tables, never the entire taxonomy
    // cross product. Group with two CH identities cannot bridge fit/hold.
    let mut pairs=BTreeMap::<(&str,&str),BTreeMap<&str,Cells<'_>>>::new();
    for ((source,_),a) in apertures{
        if a.id.len()!=1||group_ids[a.group].len()!=1{continue}
        let (&id,&identity_feature)=a.id.first_key_value().unwrap();if a.denied.contains(id)||a.conflict.contains(id){continue}
        for (&left,(l,x)) in &a.cues{
            if a.conflict.contains(left)||*x!=identity_feature{continue}
            for (&right,(r,y)) in a.cues.range(left..){
                b.charge(1,c)?;
                if left>=right||a.conflict.contains(right)||x!=y{continue}
                // The same aperture representation was explicitly reviewed
                // under both labels; separate feature rows don't establish
                // a joint visual control.
                b.reserve(128)?;
                let cells=pairs.entry((left,right)).or_default().entry(id).or_default();
                cells[usize::from(*l)+2*usize::from(*r)].push((source,a.group,x));
            }
        }
    }
    let mut out=serde_json::Map::new();
    for ((left,right),identities) in pairs{
        let result=b.with_live_scope(|b|fit_pair(&identities,b,c))?;
        for (axis,law) in result.into_iter().enumerate(){
            if let Some(mut law)=law{
                let (target,nuisance)=if axis==0{(left,right)}else{(right,left)};
                law["nuisance"]=json!(nuisance);
                let n=crate::native_program::value_bytes(&law,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(n)?;
                out.entry(target.to_owned()).or_insert_with(||json!([])).as_array_mut().unwrap().push(law);
            }
        }
    }
    Ok(Value::Object(out))
}
fn fit_pair(identities:&BTreeMap<&str,Cells<'_>>,b:&mut Budget,c:&AtomicBool)->Result<[Option<Value>;2]>{
    let none=||[None,None];
    let mut fit=BTreeMap::<&str,[Vec<Vec<f64>>;4]>::new();
    let mut test=BTreeMap::<&str,[Vec<Vec<f64>>;4]>::new();
    let mut known=BTreeMap::<Vec<u64>,(&str,usize,&str)>::new();
    let mut source_groups=BTreeSet::new();let mut exact_sources=BTreeSet::new();let mut d=0usize;
    for (&id,cells) in identities{
        if cells.iter().any(Vec::is_empty){continue}
        let mut groups=BTreeMap::<&str,(usize,Vec<Vec<f64>>)>::new();
        let mut conflict=BTreeSet::new();
        for (k,rows) in cells.iter().enumerate(){for (source,group,feature) in rows{
            let mut v=vector(feature)?;if !normalize(&mut v){continue}
            if d==0{d=v.len()}if v.len()!=d{return Err("E_SHAPE: exact factorial embedding".into())}
            b.charge(d as u64*3,c)?;b.reserve(d as u64*16+256)?;
            exact_sources.insert(*source);source_groups.insert(*group);
            let key=bit_key(&v);
            if let Some(&(prior,sign,prior_group))=known.get(&key){
                if prior!=id||sign!=k{return Ok(none())}
                // Identical copies are one observation, not two sources.
                if prior_group!=*group{continue}
                continue
            }
            known.insert(key,(id,k,group));
            let entry=groups.entry(group).or_insert_with(||(k,vec![]));
            if entry.0!=k{conflict.insert(*group);}else{entry.1.push(v);}
        }}
        let mut split:[Vec<Vec<f64>>;4]=Default::default();
        for (group,(k,vs))in groups{
            if conflict.contains(group){continue}
            if held(id){split[k].extend(vs);}else{
                b.charge((vs.len()as u64).saturating_mul(d as u64),c)?;
                split[k].push(mean(&vs,d));
            }
            source_groups.insert(group);
        }
        if split.iter().any(Vec::is_empty){continue}
        if held(id){test.insert(id,split);}else{fit.insert(id,split);}
    }
    if fit.len()<2||test.len()<2||d==0{return Ok(none())}
    let mut directions=[vec![0.;d],vec![0.;d]];
    let mut center=vec![0.;d];
    // Equal weight per CH and per factorial cell. One prolific source
    // or a common depiction cannot drown the counterfactual.
    for cells in fit.values(){
        let m:[Vec<f64>;4]=std::array::from_fn(|k|mean(&cells[k],d));
        b.charge(d as u64*20,c)?;
        for axis in 0..2{
            let q=delta(&m,axis);if dot(&q,&q)==0.{return Ok(none())}
            for (a,z) in directions[axis].iter_mut().zip(q){*a+=z;}
        }
        for m in &m{for(a,z)in center.iter_mut().zip(m){*a+=z/(4.*fit.len()as f64);}}
    }
    if !normalize(&mut directions[0])||!normalize(&mut directions[1]){return Ok(none())}
    let mut out=none();
    for axis in 0..2{
        let nuisance=&directions[axis^1];let raw=&directions[axis];let cross=dot(raw,nuisance);
        let mut factor=raw.iter().zip(nuisance).map(|(a,z)|a-cross*z).collect::<Vec<_>>();
        // Orthogonality cannot recover a target from exactly collinear
        // observations. The epsilon covers numerical residual only.
        if dot(&factor,&factor)<=f64::EPSILON||!normalize(&mut factor){continue}
        let intercept=dot(&center,&factor);let baseline_intercept=dot(&center,raw);
        let mut bank=[Vec::new(),Vec::new()];
        for cells in fit.values(){for(k,views)in cells.iter().enumerate(){for view in views{
            b.charge(d as u64,c)?;b.reserve(d as u64*8+32)?;
            let mut v=view.clone();if normalize(&mut v){bank[(k>>axis)&1].push(v);}
        }}}
        let mut gains=0u64;let mut checked=0u64;let mut valid=true;
        for cells in test.values(){
            let mut gained=false;
            for (k,views) in cells.iter().enumerate(){for view in views{
                let sign=(k>>axis)&1;let signed=|m:f64|if sign==1{m>0.}else{m<0.};
                let score=dot(view,&factor)-intercept;
                let before=dot(view,raw)-baseline_intercept;
                b.charge(d as u64*2,c)?;
                let mut nears=[-2f64;2];
                for(s,refs)in bank.iter().enumerate(){for v in refs{
                    b.charge(d as u64,c)?;nears[s]=nears[s].max(dot(v,view));
                }}
                if !signed(score){valid=false;break}
                gained|=!signed(before)&&nears[sign]<=nears[sign^1];checked+=1;
            }if !valid{break}}
            if !valid{break}if gained{gains+=1}
        }
        if !valid||gains==0{continue}
        b.reserve(d as u64*48+2048+128*(source_groups.len()+exact_sources.len())as u64
            +fit.keys().chain(test.keys()).map(|id|id.len()as u64+64).sum::<u64>())?;
        out[axis]=Some(json!({"schema":SCHEMA,"direction":factor,"intercept":intercept,
            "fitIdentities":fit.keys().collect::<Vec<_>>(),"heldIdentities":test.keys().collect::<Vec<_>>(),
            "reviewedSourceGroups":source_groups,"reviewedExactSources":exact_sources,
            "improvedHeldIdentities":gains,"checkedHeldViews":checked,"completeFactorialControls":true,
            "baseline":"balanced-unconditioned-direction-and-fit-source-cosine",
            "identityDisjoint":true,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false}));
    }
    Ok(out)
}
pub(super) fn score(laws:&Value,raw:&[f64],source:&str,group:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if laws.is_null(){return Ok(None)}
    b.reserve(raw.len()as u64*24+256)?;
    let mut v=raw.to_vec();if !normalize(&mut v){return Ok(None)}
    let mut positive:Option<f64>=None;let mut negative:Option<f64>=None;
    let mut nuisances=BTreeSet::new();
    for law in laws.as_array().ok_or("E_TYPE: learned factorial laws")?{
        if law["schema"]!=SCHEMA||law["completeFactorialControls"]!=true||law["identityDisjoint"]!=true||
            law["canonicalWrite"]!=false||law["confidenceCalibrated"]!=false||law["exclusionAuthority"]!=false||
            law["improvedHeldIdentities"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: factorial trait authority".into())}
        b.charge(law["reviewedExactSources"].as_array().map_or(0,Vec::len)as u64+law["reviewedSourceGroups"].as_array().map_or(0,Vec::len)as u64,c)?;
        if law["reviewedExactSources"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(source)))||
            law["reviewedSourceGroups"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(group))){continue}
        let direction=vector(&law["direction"])?;
        if direction.len()!=v.len()||(dot(&direction,&direction)-1.).abs()>1e-8{return Err("E_SHAPE: factorial trait direction".into())}
        let intercept=law["intercept"].as_f64().filter(|x|x.is_finite()&&x.abs()<=1.).ok_or("E_NUMERIC: factorial trait intercept")?;
        b.charge(v.len()as u64*2,c)?;let m=dot(&v,&direction)-intercept;
        nuisances.insert(super::text(&law["nuisance"])?);
        if m>0.{positive=Some(positive.map_or(m,|p|p.min(m)));}else{negative=Some(negative.map_or(m,|n|n.max(m)));}
    }
    if nuisances.is_empty(){return Ok(None)}
    let conflict=positive.is_some()&&negative.is_some();
    Ok(Some(json!({"margin":if conflict{0.}else{positive.or(negative).unwrap_or(0.)},
        "nuisanceTerms":nuisances,"competingFactorEvidence":conflict,
        "completeFactorialControls":true,"identityDisjoint":true,"confidenceCalibrated":false,"exclusionAuthority":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn fixture()->Vec<Value>{
        let ids=(1..500).map(|i|format!("CH{i}")).filter(|id|!held(id)).take(2)
            .chain((1..500).map(|i|format!("CH{i}")).filter(|id|held(id)).take(2)).collect::<Vec<_>>();
        let mut rows=Vec::new();
        for(i,id)in ids.iter().enumerate(){
            for k in 0..4{
                let t=if k&1==0{-1.}else{1.};
                let n=if k&2==0{-1.}else{1.};
                let mut v=vec![0.1*t+0.5*n,0.1*n,0.,0.,0.,0.];v[i+2]=1.;
                let source=format!("{:064x}",i*4+k+1);
                for (term,positive) in [(id.as_str(),true),("ATnew",t>0.),("CLnew",n>0.)]{
                    rows.push(json!({"source":source,"scope":"subject","aperture":"exact-1",
                        "term":term,"positive":positive,"embedding":v}));
                }
            }
        }
        rows
    }
    #[test]
    fn combined_trait_variants_on_unseen_identities_are_separated_in_ordinary_prediction()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let edition="a".repeat(64);
        let model=super::super::fit(&json!({"edition":edition,"examples":rows}),&mut b,&c)?;
        let laws=&model["factorialAttributeTransfer"]["ATnew"];
        assert_eq!(laws[0]["nuisance"],"CLnew");
        assert_eq!(laws[0]["improvedHeldIdentities"],2);
        assert_eq!(laws[0]["checkedHeldViews"],8);
        assert_eq!(laws[0]["fitIdentities"].as_array().unwrap().len(),2);
        assert_eq!(laws[0]["heldIdentities"].as_array().unwrap().len(),2);
        // Entirely unfamiliar representation, with and without the confound.
        for n in [-1.,1.]{
            let q=json!({"model":model,"edition":edition,"scope":"subject","source":"b".repeat(64),
                "embedding":[0.1+0.5*n,0.1*n,0.1,0.1,0.5,0.8]});
            let result=super::super::predict(&q,&mut b,&c)?;
            let trait_row=result.as_array().unwrap().iter().find(|v|v["term"]=="ATnew").expect("ordinary compositional cue");
            assert!(trait_row["attributeFactorialTransferEvidence"]["margin"].as_f64().unwrap()>0.);
            assert_eq!(trait_row["attributeFactorialTransferEvidence"]["nuisanceTerms"],json!(["CLnew"]));
            assert_eq!(trait_row["calibrated"],false);assert_eq!(trait_row["exclusionAuthority"],false);
            let evidence=score(laws,&[-0.1+0.5*n,0.1*n,0.1,0.1,0.5,0.8],&"c".repeat(64),&"c".repeat(64),&mut b,&c)?.unwrap();
            assert!(evidence["margin"].as_f64().unwrap()<0.);
        }
        let source=rows[0]["source"].as_str().unwrap();
        assert!(score(laws,&[0.4,0.1,0.,0.,0.,1.],source,source,&mut b,&c)?.is_none());
        Ok(())
    }
    #[test]
    fn missing_or_linked_controls_never_supply_a_factorial_cell()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        // One entire held CH lacks the explicit nuisance negative for a cell.
        let mut missing=rows.clone();missing.remove(8*3+2);
        assert!(fit(&missing,&mut b,&c)?["ATnew"].is_null());
        // Linked original groups cannot provide independent opposite cells.
        let mut linked=rows;let group=linked[0]["source"].clone();
        for v in &mut linked[3..6]{v["qualificationGroup"]=group.clone();}
        assert!(fit(&linked,&mut b,&c)?["ATnew"].is_null());
        Ok(())
    }
}
