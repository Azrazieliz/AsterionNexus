//! Learn a conditional local-versus-surrounding appearance relation from
//! the selected Style originals. Region labels come from the acquired image
//! interpreter, statistics from the existing complete original pixel
//! survey. No preview, style identity assumption, or copied target image.
use super::*;
use std::collections::BTreeMap;

const METRICS:[&str;4]=["relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen"];
fn coord(n:u64,k:u64)->u64{((n as u128*k as u128).div_ceil(16))as u64}
fn measure(survey:&Value,bounds:[u64;4],pairwise:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let (Some(w),Some(h),Some(cells))=(survey["width"].as_u64(),survey["height"].as_u64(),survey["cells"].as_array())else{return Ok(None)};
    if cells.len()!=256||bounds[0]>=bounds[2]||bounds[1]>=bounds[3]||bounds[2]>w||bounds[3]>h{return Ok(None)}
    let mut sums=[[0.;4];2];let mut counts=[0u64;2];let mut included=[0u64;2];
    for(i,cell)in cells.iter().enumerate(){
        b.charge(1,c)?;
        let r=[coord(w,(i%16)as u64),coord(h,(i/16)as u64),coord(w,(i%16+1)as u64),coord(h,(i/16+1)as u64)];
        let inside=bounds[0]<=r[0]&&bounds[1]<=r[1]&&r[2]<=bounds[2]&&r[3]<=bounds[3];
        let outside=r[2]<=bounds[0]||r[0]>=bounds[2]||r[3]<=bounds[1]||r[1]>=bounds[3];
        // No partial-cell approximation (the original survey has already
        // validated complete native coverage and opaque sample counts).
        if !inside&&!outside{continue}
        let Some(v)=cell.as_array().filter(|v|v.len()==9)else{return Ok(None)};
        let Some(n)=v[0].as_u64()else{return Ok(None)};if n==0{continue}
        let Some(x)=v[2..8].iter().map(Value::as_i64).collect::<Option<Vec<_>>>()else{return Ok(None)};
        let idx=usize::from(outside);let nf=n as f64;let lum=x[0]as f64/(nf*255.);let moment=x[1]as f64/(nf*65025.);
        sums[idx][0]+=nf*lum;sums[idx][1]+=nf*(moment-lum*lum).max(0.).sqrt();
        sums[idx][2]+=x[4]as f64/255.;sums[idx][3]+=x[5]as f64/255.;
        counts[idx]=counts[idx].checked_add(n).ok_or("E_LIMIT: regional source pixels")?;included[idx]+=1;
    }
    if counts.contains(&0){return Ok(None)}
    let delta=std::array::from_fn::<f64,4,_>(|i|sums[0][i]/counts[0]as f64-sums[1][i]/counts[1]as f64);
    if delta.iter().any(|v|!v.is_finite()||v.abs()>2.){return Ok(None)}
    let mut result=json!({"values":delta,"insidePixels":counts[0],"outsidePixels":counts[1],"insideCells":included[0],"outsideCells":included[1],
        "boundaryCellsExcluded":true,"originalAperture":bounds});
    if pairwise{result["insideValues"]=json!(std::array::from_fn::<f64,4,_>(|i|sums[0][i]/counts[0]as f64));}
    Ok(Some(result))
}
type Role=(String,String);
fn source(row:&Value,root:&str,digest:&Value,pairwise:bool,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Role,Value>>{
    let mut out=BTreeMap::new();let native=&row["native"];
    let Some(report)=accepted_report(native,root,"image")else{return Ok(out)};
    if report["producerRevision"]!=row["provenance"]["receipt"]["revision"]||
        report["producerRevision"].as_str().is_none_or(str::is_empty){return Ok(out)}
    let Some(survey)=native["observations"].as_array().into_iter().flatten().find(|r|r["sha256"]==root).map(|r|&r["originalResolutionSurvey"])else{return Ok(out)};
    let actual=crate::operative::digest_metered("creator-style-original-pixel-survey/1",survey,&mut|n|b.charge(n,c))?;
    if digest!=&json!(actual){return Ok(out)}
    let anchors=character_regions::style_anchors(native,report,b,c)?;
    for row in anchors.as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let(Some(role),Some(label),Some(bounds),Some(window))=(row["role"].as_str(),row["label"].as_str(),rect(&row["bounds"]),row["window"].as_u64())else{continue};
        let Some(mut observed)=measure(survey,bounds,pairwise,b,c)?else{continue};
        observed["sourceRoot"]=json!(root);observed["surveyDigest"]=digest.clone();
        observed["acquiredWindow"]=json!(window);observed["acquiredFields"]=row["fields"].clone();
        observed["acquiredOutputSha256"]=report["windows"][window as usize]["outputSha256"].clone();
        let size=crate::native_program::value_bytes(&observed,b.max_bytes,0)?;
        b.reserve(size.checked_add((role.len()+label.len())as u64+256).ok_or("E_LIMIT: local Style source witness")?)?;
        out.insert((role.to_owned(),label.to_owned()),observed);
    }
    Ok(out)
}
/// The already frozen disjoint fit roster remains selected before any
/// regional measurement. Holdout can assess but cannot alter fit medians.
pub(super) fn extend(context:&Value,report:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !matches!(report["schema"].as_str(),Some("asterion.creator-style-reference-synthesis/2"|"asterion.creator-style-reference-synthesis/3"))||
        report["fitOriginalGroupsDisjoint"]!=true{return Ok(())}
    let Some(fit)=report["fitSources"].as_array()else{return Ok(())};
    let Some(held)=report["heldoutRoot"].as_str().map(str::to_owned)else{return Ok(())};
    let mut lookup=BTreeMap::new();let mut duplicate=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){b.charge(1,c)?;
        if let Some(root)=row["root"].as_str(){if lookup.insert(root,row).is_some(){duplicate.insert(root);}}}
    lookup.retain(|root,_|!duplicate.contains(root));
    let mut pairwise=context["task"]["objective"]["goals"]["stylePairwiseRelationPolicy"]=="asterion.creator-style-paired-role-appearance/1";
    let mut roles=BTreeMap::<Role,Vec<Value>>::new();let mut pair_sources=Vec::new();
    for fit_source in fit{
        let Some(root)=fit_source["sourceRoot"].as_str()else{return Ok(())};
        let Some(row)=lookup.get(root)else{continue};
        let actual=source(row,root,&fit_source["surveyDigest"],pairwise,b,c)?;
        if pairwise{let size=actual.values().try_fold(256u64,|sum,value|->Result<u64>{let n=crate::native_program::value_bytes(value,b.max_bytes,0)?;sum.checked_add(n+256).ok_or("E_LIMIT: pairwise Style source bank".into())});
            match size.and_then(|n|b.reserve(n)){Ok(())=>pair_sources.push(actual.clone()),Err(e)if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|k|e.to_string().starts_with(k))=>{pairwise=false;},Err(e)=>return Err(e)}}
        for (role,observation) in actual{roles.entry(role).or_default().push(observation);}
    }
    let held_values=if let Some(row)=lookup.get(held.as_str()).filter(|_|report["heldoutSource"].is_object()){
        source(row,&held,&report["heldoutSource"]["surveyDigest"],pairwise,b,c)?
    }else{BTreeMap::new()};
    let mut relations=Vec::new();
    for ((role,label),sources) in roles{
        if sources.len()<2{continue}
        let observed=held_values.get(&(role.clone(),label.clone()));
        let mut features=Vec::new();
        for(i,metric) in METRICS.iter().enumerate(){
            let mut values=sources.iter().map(|s|s["values"][i].as_f64().unwrap()).collect::<Vec<_>>();
            b.charge(values.len()as u64*4+1,c)?;values.sort_by(f64::total_cmp);
            let low=values[0];let high=*values.last().unwrap();let median=(values[(values.len()-1)/2]+values[values.len()/2])*0.5;
            let withheld=observed.and_then(|s|s["values"][i].as_f64());
            // Relative-to-surrounding helps retain different artwork-wide
            // exposure and palette: never copy absolute RGB or region shape.
            features.push(json!({"metric":metric,"fitMedian":median,"fitRange":[low,high],
                "heldMeasured":withheld,"heldOutsideFitRange":withheld.map(|x|(low-x).max(x-high).max(0.)),
                "heldDirectionAgrees":withheld.map(|x|if low>0.{x>0.}else if high<0.{x<0.}else{false}),
                "heldAbsoluteResidual":withheld.map(|x|(x-median).abs())}));
        }
        let record=json!({"rolePath":role,"regionLabel":label,"fitSourceWitnesses":sources,"heldSourceWitness":observed,"measurements":features,
            "samePhysicalRegionEstablished":false,"absolutePaletteCopied":false});
        b.reserve(crate::native_program::value_bytes(&record,b.max_bytes,0)?.checked_add(256).ok_or("E_LIMIT: Style regional relation")?)?;
        relations.push(record);
    }
    if relations.is_empty(){return Ok(())}
    report["regionalAppearanceRelations"]=json!({"schema":"asterion.style-regional-appearance-relations/1","heldoutRoot":held,
        "relations":relations,"fitPredictionsExcludeHoldout":true,"universalStyleLawEstablished":false,
        "scope":"acquired role aperture minus disjoint surrounding original-resolution survey cells"});
    report["schema"]=json!("asterion.creator-style-reference-synthesis/4");
    if pairwise{
        let proposed=b.with_live_scope(|b|paired(&pair_sources,&held_values,&held,b,c));
        match proposed{Ok(Some(value))=>{let n=crate::native_program::value_bytes(&value,b.max_bytes,0)?;if b.reserve(n+256).is_ok(){report["pairedRoleAppearance"]=value;}},Ok(None)=>{},
            Err(e) if !c.load(std::sync::atomic::Ordering::Relaxed)&&["E_RESOURCE","E_BUDGET","E_LIMIT"].iter().any(|k|e.to_string().starts_with(k))=>{},Err(e)=>return Err(e)}
    }
    Ok(())
}

const PAIR_POLICY:&str="asterion.creator-style-paired-role-appearance/1";
fn disjoint(a:[u64;4],z:[u64;4])->bool{a[2]<=z[0]||z[2]<=a[0]||a[3]<=z[1]||z[3]<=a[1]}
fn pair_witness(a:&Value,z:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    b.charge(32,c)?;if a["sourceRoot"]!=z["sourceRoot"]||a["surveyDigest"]!=z["surveyDigest"]||a["boundaryCellsExcluded"]!=true||z["boundaryCellsExcluded"]!=true{return Ok(None)}
    let(Some(first),Some(second))=(rect(&a["originalAperture"]),rect(&z["originalAperture"]))else{return Ok(None)};if !disjoint(first,second){return Ok(None)}
    let values=|v:&Value|->Option<[f64;4]>{let row=v["insideValues"].as_array().filter(|v|v.len()==4)?;Some([row[0].as_f64()?,row[1].as_f64()?,row[2].as_f64()?,row[3].as_f64()?])};
    let(Some(x),Some(y))=(values(a),values(z))else{return Ok(None)};
    if x.iter().chain(&y).enumerate().any(|(i,v)|!v.is_finite()||if i%4<2{!(0. ..=1.).contains(v)}else{!(-1. ..=1.).contains(v)}){return Ok(None)}
    let delta=std::array::from_fn::<_,4,_>(|i|x[i]-y[i]);
    let witness=json!({"sourceRoot":a["sourceRoot"],"surveyDigest":a["surveyDigest"],"left":a,"right":z,"relativeValues":delta,"disjointOriginalPixels":true});
    b.reserve(crate::native_program::value_bytes(&witness,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: paired Style witness")?)?;
    Ok(Some(witness))
}
fn paired(fit:&[BTreeMap<Role,Value>],held:&BTreeMap<Role,Value>,held_root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    // Pair only independent nonoverlapping exact acquired apertures in a
    // single original. Fit across distinct previously frozen source groups.
    let mut pairs=BTreeMap::<(Role,Role),Vec<Value>>::new();
    for original in fit{for(a,x)in original{for(z,y)in original.range((std::ops::Bound::Excluded((*a).clone()),std::ops::Bound::Unbounded)){
        b.charge(1,c)?;if let Some(witness)=pair_witness(x,y,b,c)?{pairs.entry(((*a).clone(),(*z).clone())).or_default().push(witness);}
    }}}
    let mut result=Vec::new();for ((a,z),witnesses) in pairs{
        b.charge(1,c)?;if witnesses.len()<2{continue}
        let observed=match(held.get(&a),held.get(&z)){(Some(x),Some(y))=>pair_witness(x,y,b,c)?,_=>None};
        let mut metrics=Vec::new();for(i,name)in METRICS.iter().enumerate(){
            let mut rows=witnesses.iter().map(|w|w["relativeValues"][i].as_f64().unwrap()).collect::<Vec<_>>();b.charge(rows.len()as u64*4+1,c)?;rows.sort_by(f64::total_cmp);
            let [lo,hi]=[rows[0],*rows.last().unwrap()];let median=(rows[(rows.len()-1)/2]+rows[rows.len()/2])*0.5;
            let actual=observed.as_ref().and_then(|v|v["relativeValues"][i].as_f64());
            metrics.push(json!({"metric":name,"fitRange":[lo,hi],"fitMedian":median,"heldMeasured":actual,
                "heldDirectionAgrees":actual.map(|x|if lo>0.{x>0.}else if hi<0.{x<0.}else{false}),"heldInsideFitRange":actual.map(|x|(lo..=hi).contains(&x))}));
        }
        let record=json!({"leftRole":{"rolePath":a.0,"regionLabel":a.1},"rightRole":{"rolePath":z.0,"regionLabel":z.1},"fitSourceWitnesses":witnesses,"heldSourceWitness":observed,"measurements":metrics,
            "absolutePaletteCopied":false,"samePhysicalRegionEstablished":false});
        b.reserve(crate::native_program::value_bytes(&record,b.max_bytes,0)?.checked_add(128).ok_or("E_LIMIT: paired Style record")?)?;result.push(record);
    }
    Ok((!result.is_empty()).then(||json!({"schema":PAIR_POLICY,"heldoutRoot":held_root,"relations":result,"fitPredictionsExcludeHoldout":true,"canonicalTruth":false,"universalStyleLawEstablished":false})))
}
