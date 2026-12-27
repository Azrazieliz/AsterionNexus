//! Learn a conditional local-versus-surrounding appearance relation from
//! the selected Style originals. Region labels come from the acquired image
//! interpreter, statistics from the existing complete original pixel
//! survey. No preview, style identity assumption, or copied target image.
use super::*;
use std::collections::BTreeMap;

const METRICS:[&str;4]=["relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen"];
fn coord(n:u64,k:u64)->u64{((n as u128*k as u128).div_ceil(16))as u64}
fn measure(survey:&Value,bounds:[u64;4],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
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
    Ok(Some(json!({"values":delta,"insidePixels":counts[0],"outsidePixels":counts[1],"insideCells":included[0],"outsideCells":included[1],
        "boundaryCellsExcluded":true,"originalAperture":bounds})))
}
type Role=(String,String);
fn source(row:&Value,root:&str,digest:&Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<Role,Value>>{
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
        let Some(mut observed)=measure(survey,bounds,b,c)?else{continue};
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
    let Some(held)=report["heldoutRoot"].as_str()else{return Ok(())};
    let mut lookup=BTreeMap::new();let mut duplicate=BTreeSet::new();
    for row in context["task"]["evidence"].as_array().into_iter().flatten(){b.charge(1,c)?;
        if let Some(root)=row["root"].as_str(){if lookup.insert(root,row).is_some(){duplicate.insert(root);}}}
    lookup.retain(|root,_|!duplicate.contains(root));
    let mut roles=BTreeMap::<Role,Vec<Value>>::new();
    for fit_source in fit{
        let Some(root)=fit_source["sourceRoot"].as_str()else{return Ok(())};
        let Some(row)=lookup.get(root)else{continue};
        for (role,observation) in source(row,root,&fit_source["surveyDigest"],b,c)?{roles.entry(role).or_default().push(observation);}
    }
    let held_values=if let Some(row)=lookup.get(held).filter(|_|report["heldoutSource"].is_object()){
        source(row,held,&report["heldoutSource"]["surveyDigest"],b,c)?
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
    Ok(())
}
