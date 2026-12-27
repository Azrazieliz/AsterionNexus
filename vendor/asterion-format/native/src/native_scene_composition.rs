//! Whole-image supervised scene composition from a complete actual subject
//! partition. The old image mean remains available. A reviewed image label
//! never supervises an individual subject; only set-level visual statistics
//! may transfer to an independently observed original.
use super::{Budget,Result,Value,json,normalize,vector,qualification_group};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;
const SCHEMA:&str="asterion.e08-reviewed-scene-composition/1";
struct Composition{mean:Vec<f64>,full:Vec<f64>}
fn dot(x:&[f64],y:&[f64])->f64{x.iter().zip(y).map(|(x,y)|x*y).sum()}
fn held(s:&str)->bool{s.as_bytes().first().is_some_and(|b|matches!(*b,b'0'|b'4'|b'8'|b'c'))}
fn bits(v:&[f64])->Vec<u64>{v.iter().map(|x|if *x==0.{0}else{x.to_bits()}).collect()}
fn compose(regions:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Composition>>{
    let Some(rows)=regions.as_array().filter(|r|!r.is_empty())else{return Ok(None)};
    let d=rows[0].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: scene subject extent")?.len();
    b.reserve(d as u64*8*10+256)?;
    let mut mean=vec![0.;d];let mut lo=vec![1f64;d];let mut hi=vec![-1f64;d];
    // Canonical exact order removes even floating summation differences when
    // instance-query slots or partition member order change.
    let mut normalized=Vec::new();
    for row in rows{
        let mut v=vector(row)?;if v.len()!=d||!normalize(&mut v){return Ok(None)}
        b.reserve(d as u64*8+32)?;b.charge(d as u64*4,c)?;
        normalized.push(v);
    }
    let order_work=(normalized.len()as u64).saturating_mul(d as u64)
        .saturating_mul((usize::BITS-normalized.len().leading_zeros())as u64);
    b.charge(order_work,c)?;
    normalized.sort_by(|a,z|a.iter().zip(z).find_map(|(x,y)|(!x.total_cmp(y).is_eq()).then(||x.total_cmp(y))).unwrap_or(std::cmp::Ordering::Equal));
    for v in &normalized{for j in 0..d{
        mean[j]+=v[j]/normalized.len()as f64;lo[j]=lo[j].min(v[j]);hi[j]=hi[j].max(v[j]);
    }}
    // Extrema preserve one contributing subject, including when other
    // subjects average its coordinates away. Spread preserves a contrast,
    // not a fabricated explicit relationship or localized class.
    let mut full=mean.clone();full.extend(&lo);full.extend(&hi);
    full.extend(lo.iter().zip(hi).map(|(a,z)|z-a));
    if !normalize(&mut full){return Ok(None)}
    let _=normalize(&mut mean);
    Ok(Some(Composition{mean,full}))
}
struct View{original:Vec<f64>,scene:Composition}
fn mean(rows:&[&[f64]],d:usize)->Vec<f64>{
    let mut output=vec![0.;d];
    for row in rows{for (x,y)in output.iter_mut().zip(*row){*x+=y/rows.len()as f64;}}
    output
}
fn midpoint_direction(groups:&[Vec<Vec<f64>>;2],b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<f64>,f64)>>{
    let d=groups[0][0].len();
    b.reserve(d as u64*40+256)?;
    let means:[Vec<f64>;2]=std::array::from_fn(|k|mean(&groups[k].iter().map(Vec::as_slice).collect::<Vec<_>>(),d));
    let mut spread=vec![0.;d];
    for(k,rows)in groups.iter().enumerate(){for row in rows{
        b.charge(d as u64,c)?;
        for j in 0..d{spread[j]+=(row[j]-means[k][j]).powi(2)/(2.*rows.len()as f64);}
    }}
    let separation=means[0].iter().zip(&means[1]).map(|(x,y)|(x-y).powi(2)).fold(0.,f64::max);
    if separation==0.{return Ok(None)}
    let regularization=spread.iter().copied().fold(separation,f64::max)*0.05;
    let mut direction=means[0].iter().zip(&means[1]).zip(spread).map(|((x,y),v)|(y-x)/(v+regularization)).collect::<Vec<_>>();
    if !normalize(&mut direction){return Ok(None)}
    let intercept=(dot(&direction,&means[0])+dot(&direction,&means[1]))*0.5;
    Ok(Some((direction,intercept)))
}
fn nearest(q:&[f64],refs:&[Vec<Vec<f64>>;2],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let mut best=[-2f64;2];
    for(k,views)in refs.iter().enumerate(){for row in views{
        b.charge(q.len()as u64,c)?;
        let norm=dot(row,row).sqrt();
        if norm>0.{best[k]=best[k].max(dot(row,q)/norm);}
    }}
    Ok(best[1]-best[0])
}
pub(super) fn fit(rows:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mut classes=BTreeMap::<&str,Vec<&Value>>::new();
    for row in rows{
        b.charge(1,c)?;
        if row["scope"]!="image"||!row["imageRegions"].is_array(){continue}
        let term=super::text(&row["term"])?;
        b.reserve(32)?;classes.entry(term).or_default().push(row);
    }
    let mut output=serde_json::Map::new();
    for(term,rows)in classes{
        if let Some(law)=b.with_live_scope(|b|fit_class(&rows,b,c))?{
            let extent=crate::native_program::value_bytes(&law,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(extent)?;output.insert(term.into(),law);
        }
    }
    Ok(Value::Object(output))
}
fn fit_class(rows:&[&Value],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let mut groups=BTreeMap::<&str,(usize,Vec<View>)>::new();
    let mut conflicts=BTreeSet::new();let mut source_seen=BTreeMap::<&str,(usize,Vec<u64>)>::new();
    let mut witness=BTreeMap::<Vec<u64>,usize>::new();let mut sources=BTreeSet::new();let mut reviewed_groups=BTreeSet::new();
    let mut dims=None;
    // Fitting rows first. Exact duplicate scene vectors cannot create an
    // independent held source; contradictory scene vectors cannot teach.
    for phase in [false,true]{for row in rows{
        b.charge(1,c)?;
        let source=super::sha(&row["source"])?;let group=qualification_group(row)?;
        if held(group)!=phase{continue}
        let k=usize::from(row["positive"].as_bool().ok_or("E_EVIDENCE: whole image review polarity")?);
        // A linked source with opposite explicit image labels cannot provide
        // an independent evaluation of either label.
        if groups.get(group).is_some_and(|(sign,_)|*sign!=k){conflicts.insert(group);}
        let mut original=vector(&row["embedding"])?;if !normalize(&mut original){continue}
        let scene=b.with_live_scope(|b|compose(&row["imageRegions"],b,c))?;
        let Some(scene)=scene else{continue};
        let shape=(original.len(),scene.mean.len());
        if dims.is_some_and(|d|d!=shape){return Err("E_SHAPE: exact scene feature extent".into())}dims=Some(shape);
        b.reserve((original.len()+scene.mean.len()+scene.full.len()*2)as u64*8+512)?;
        let key=bits(&scene.full);
        if let Some((old,feature))=source_seen.get(source){
            if *old!=k||feature!=&key{return Ok(None)}
            continue
        }
        source_seen.insert(source,(k,key.clone()));sources.insert(source);reviewed_groups.insert(group);
        if let Some(old)=witness.insert(key,k){if old!=k{return Ok(None)}continue}
        groups.entry(group).or_insert_with(||(k,Vec::new())).1.push(View{original,scene});
    }}
    for group in conflicts{groups.remove(group);}
    let Some((d,s))=dims else{return Ok(None)};
    let mut fit_full:[Vec<Vec<f64>>;2]=Default::default();
    let mut fit_mean:[Vec<Vec<f64>>;2]=Default::default();
    let mut fit_original:[Vec<Vec<f64>>;2]=Default::default();
    let mut fit_count=[0u64;2];let mut checked_count=[0u64;2];let mut checked_views=0u64;let mut gains=0u64;
    for (&group,(k,v))in &groups{
        if held(group){continue}
        b.charge((v.len()as u64).saturating_mul((d+s*5)as u64),c)?;
        b.reserve((d+s*5)as u64*8+128)?;
        fit_full[*k].push(mean(&v.iter().map(|x|x.scene.full.as_slice()).collect::<Vec<_>>(),s*4));
        fit_mean[*k].push(mean(&v.iter().map(|x|x.scene.mean.as_slice()).collect::<Vec<_>>(),s));
        fit_original[*k].push(mean(&v.iter().map(|x|x.original.as_slice()).collect::<Vec<_>>(),d));
        fit_count[*k]+=1;
    }
    if fit_count.iter().any(|x|*x<2){return Ok(None)}
    let Some((direction,intercept))=midpoint_direction(&fit_full,b,c)?else{return Ok(None)};
    let old_direction=midpoint_direction(&fit_original,b,c)?;
    for (&group,(k,v))in &groups{
        if !held(group){continue}
        let mut gain=false;
        for query in v{
            let signed=|m:f64|if *k==1{m>0.}else{m<0.};
            let new=dot(&query.scene.full,&direction)-intercept;
            b.charge((d+s*4)as u64,c)?;
            if !signed(new){return Ok(None)}
            let raw=nearest(&query.original,&fit_original,b,c)?;
            let mean=nearest(&query.scene.mean,&fit_mean,b,c)?;
            let old_proj=old_direction.as_ref().is_some_and(|(v,offset)|signed(dot(&query.original,v)-offset));
            gain|=!signed(raw)&&!signed(mean)&&!old_proj;
            checked_views+=1;
        }
        checked_count[*k]+=1;if gain{gains+=1}
    }
    if checked_count.contains(&0)||gains==0{return Ok(None)}
    b.reserve(s as u64*4*48+128*(sources.len()+reviewed_groups.len())as u64+2048)?;
    Ok(Some(json!({"schema":SCHEMA,"direction":direction,"intercept":intercept,
        "subjectExtent":s,"fitSourceGroups":fit_count,"heldSourceGroups":checked_count,
        "checkedHeldViews":checked_views,"improvedHeldSourceGroups":gains,
        "reviewedExactSources":sources,"reviewedSourceGroups":reviewed_groups,
        "feature":"exact-subject-set-mean-extrema-spread/1","sourceDisjoint":true,
        "wholeImageLabelsOnly":true,"canonicalWrite":false,"confidenceCalibrated":false,"exclusionAuthority":false})))
}
pub(super) fn query(regions:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f64>>>{
    Ok(compose(regions,b,c)?.map(|v|v.full))
}
pub(super) fn score(law:&Value,scene:&[f64],source:&str,group:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    if law.is_null(){return Ok(None)}
    if law["schema"]!=SCHEMA||law["feature"]!="exact-subject-set-mean-extrema-spread/1"||
        law["sourceDisjoint"]!=true||law["wholeImageLabelsOnly"]!=true||law["canonicalWrite"]!=false||
        law["confidenceCalibrated"]!=false||law["exclusionAuthority"]!=false||
        law["improvedHeldSourceGroups"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: scene composition authority".into())}
    b.charge(law["reviewedExactSources"].as_array().map_or(0,Vec::len)as u64+
        law["reviewedSourceGroups"].as_array().map_or(0,Vec::len)as u64,c)?;
    if law["reviewedExactSources"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(source)))||
        law["reviewedSourceGroups"].as_array().is_none_or(|v|v.iter().any(|x|x.as_str()==Some(group))){return Ok(None)}
    if law["subjectExtent"].as_u64().and_then(|n|n.checked_mul(4))!=Some(scene.len()as u64){return Ok(None)}
    b.reserve(scene.len()as u64*8)?;
    let direction=vector(&law["direction"])?;
    if direction.len()!=scene.len()||(dot(&direction,&direction)-1.).abs()>1e-8{return Err("E_SHAPE: exact scene composition law".into())}
    let intercept=law["intercept"].as_f64().filter(|x|x.is_finite()&&x.abs()<=1.).ok_or("E_NUMERIC: scene intercept")?;
    b.charge(scene.len()as u64*2,c)?;
    Ok(Some(dot(scene,&direction)-intercept))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn bag(x:f64)->Value{let y=(1.-x*x).sqrt();json!([[x,y],[x,-y]])}
    fn fixture()->Vec<Value>{
        [('1',true,0.4),('2',true,0.5),('3',false,0.93),('5',false,0.98),('4',true,0.45),('8',false,0.96)]
            .into_iter().map(|(digest,positive,x)|json!({"source":digest.to_string().repeat(64),"scope":"image",
                "term":"RTnew","positive":positive,"embedding":[1.,0.],"imageRegions":bag(x)})).collect()
    }
    #[test]
    fn unseen_multi_subject_composition_recovers_image_class_hidden_by_mean()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let edition="a".repeat(64);
        let model=super::super::fit(&json!({"edition":edition,"examples":rows}),&mut b,&c)?;
        let law=&model["sceneComposition"]["RTnew"];
        assert_eq!(law["improvedHeldSourceGroups"],2);
        assert_eq!(law["checkedHeldViews"],2);
        let query=json!({"model":model,"edition":edition,"scope":"image","source":"b".repeat(64),
            "embedding":[1.,0.],"imageRegions":bag(0.47)});
        let proposals=super::super::predict(&query,&mut b,&c)?;
        let row=proposals.as_array().unwrap().iter().find(|x|x["term"]=="RTnew").expect("ordinary image cue");
        assert!(row["sceneCompositionEvidence"]["margin"].as_f64().unwrap()>0.);
        assert_eq!(row["sceneCompositionEvidence"]["wholeImageLabelsOnly"],true);
        assert_eq!(row["calibrated"],false);assert_eq!(row["scope"],"image");
        let batch=super::super::predict_batch(&json!({"model":model,"edition":edition,"source":"b".repeat(64),
            "queries":[{"scope":"image","embedding":[1.,0.],"imageRegions":bag(0.47)}]}),&mut b,&c)?;
        assert_eq!(batch[0],proposals);
        let mut reversed=query.clone();reversed["imageRegions"].as_array_mut().unwrap().reverse();
        assert_eq!(super::super::predict(&reversed,&mut b,&c)?,proposals);
        let mut negative=query.clone();negative["imageRegions"]=bag(0.95);
        assert!(super::super::predict(&negative,&mut b,&c)?.as_array().unwrap().iter().all(|r|r["sceneCompositionEvidence"].is_null()));
        let mut missing=query.clone();missing.as_object_mut().unwrap().remove("imageRegions");
        assert!(super::super::predict(&missing,&mut b,&c)?.as_array().unwrap().iter().all(|r|r["sceneCompositionEvidence"].is_null()));
        let mut known=query;known["source"]=rows[0]["source"].clone();
        assert!(super::super::predict(&known,&mut b,&c)?.as_array().unwrap().iter().all(|r|r["sceneCompositionEvidence"].is_null()));
        Ok(())
    }
    #[test]
    fn duplicate_or_conflicting_original_cannot_qualify_scene_law()->Result<()>{
        let rows=fixture();let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<27);
        let mut duplicates=rows.clone();duplicates[4]["imageRegions"]=duplicates[0]["imageRegions"].clone();
        assert!(fit(&duplicates,&mut b,&c)?["RTnew"].is_null());
        let mut missing=rows.clone();missing[4].as_object_mut().unwrap().remove("imageRegions");
        assert!(fit(&missing,&mut b,&c)?["RTnew"].is_null());
        let mut linked=rows;linked[4]["qualificationGroup"]=linked[0]["source"].clone();
        assert!(fit(&linked,&mut b,&c)?["RTnew"].is_null());
        Ok(())
    }
}
