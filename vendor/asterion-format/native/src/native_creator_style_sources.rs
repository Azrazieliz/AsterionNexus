//! A compact full-original style observation across distinct selected
//! sources. No source pixels are decoded again, no style identity is inferred,
//! and a withheld source cannot influence the fitted statistical envelope.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeSet,BTreeMap},sync::atomic::AtomicBool};

const FIELDS:[&str;9]=["count","alphaSum","luminanceSum","luminanceSquaredSum","horizontalDifference",
    "verticalDifference","redMinusGreen","blueMinusGreen","nonOpaqueCount"];
const METRICS:[&str;7]=["luminanceMean","withinCellLuminanceDeviation","horizontalLuminanceDifference",
    "verticalLuminanceDifference","redMinusGreen","blueMinusGreen","localLuminanceMeanDeviation"];
fn sha(v:&Value)->Option<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||(b'a'..=b'f').contains(&x)))}
fn ceil_cell(n:u64,k:u64)->u64{((n as u128*k as u128).div_ceil(16))as u64}
fn measured(row:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let native=&row["native"];let custody=&native["referenceCustody"];
    if row["sha256"]!=root||native["claimsCanonicalTruth"]!=false||custody["schema"]!="asterion.creator-reference-custody/1"||custody["sha256"]!=root||
        custody["size"]!=row["bytes"]||custody["mime"]!=row["mime"]||row["mime"].as_str().is_none_or(|s|!s.starts_with("image/")){return Ok(None)}
    let mut records=native["observations"].as_array().into_iter().flatten().filter(|o|o["sha256"]==root);
    let Some(observed)=records.next()else{return Ok(None)};if records.next().is_some(){return Ok(None)}
    let survey=&observed["originalResolutionSurvey"];
    if survey["schema"]!="nexus.original-pixel-survey/1"||survey["coordinateSystem"]!="encoded-raster"||survey["completeNativeResolution"]!=true||
        survey["fields"]!=json!(FIELDS)||survey["width"]!=observed["width"]||survey["height"]!=observed["height"]{return Ok(None)}
    let(Some(w),Some(h),Some(cells))=(survey["width"].as_u64().filter(|v|*v>0),survey["height"].as_u64().filter(|v|*v>0),survey["cells"].as_array().filter(|a|a.len()==256))else{return Ok(None)};
    let Some(n)=w.checked_mul(h).filter(|v|*v>0&&survey["pixels"]==*v)else{return Ok(None)};
    // Transparent stored RGB may be arbitrary. Do not let it establish
    // an opaque-source style law. This is an unavailable measurement only.
    let mut total=[0f64;7];let mut weights=0f64;let mut cells_mean2=0f64;
    for(i,cell)in cells.iter().enumerate(){
        b.charge(32,c)?;
        let Some(v)=cell.as_array().filter(|a|a.len()==9)else{return Ok(None)};
        let x=(i%16)as u64;let y=(i/16)as u64;
        let count=(ceil_cell(w,x+1)-ceil_cell(w,x)).checked_mul(ceil_cell(h,y+1)-ceil_cell(h,y)).ok_or("E_LIMIT: style source cell extent")?;
        if v[0]!=count||v[8]!=0||v[1].as_u64().map(|v|v as u128)!=Some(count as u128*255){return Ok(None)}
        let Some(values)=v[2..8].iter().map(Value::as_i64).collect::<Option<Vec<_>>>()else{return Ok(None)};
        if count==0{if values.iter().any(|v|*v!=0){return Ok(None)}continue;}
        let count=count as f64;let lum=values[0]as f64;let square=values[1]as f64;
        if !(0. ..=count*255.).contains(&lum)||!(0. ..=count*65025.).contains(&square)||
            values[2..4].iter().any(|x|*x<0||*x as f64>count*255.)||
            values[4..6].iter().any(|x|(*x as f64).abs()>count*255.){return Ok(None)}
        let mean=lum/(count*255.);let moment=square/(count*65025.);
        if moment+1e-12<mean*mean||moment>mean+1e-12{return Ok(None)}
        total[0]+=count*mean;total[1]+=count*(moment-mean*mean).max(0.).sqrt();
        for k in 0..4{total[k+2]+=values[k+2]as f64/255.;}
        cells_mean2+=count*mean*mean;weights+=count;
    }
    if weights!=n as f64{return Ok(None)}
    for k in 0..6{total[k]/=weights;}
    // Native neighbor differences are not resizing invariant. Keep source
    // dimensions explicitly, and report the within-source directional mean
    // per real horizontal/vertical neighbor instead of preview pixels.
    total[2]=if w>1{total[2]*w as f64/(w-1)as f64}else{0.};
    total[3]=if h>1{total[3]*h as f64/(h-1)as f64}else{0.};
    total[6]=(cells_mean2/weights-total[0]*total[0]).max(0.).sqrt();
    let digest=crate::operative::digest_metered("creator-style-original-pixel-survey/1",survey,&mut |n|b.charge(n,c))?;
    Ok(Some(json!({"sourceRoot":root,"surveyDigest":digest,"sourceExtent":[w,h],"nativePixelCount":n,"values":total,
        "scope":"opaque encoded raster, original-resolution measured statistics"})))
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    summarize_policy(context,false,b,c)
}
pub(super) fn summarize_disjoint(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    summarize_policy(context,true,b,c)
}
fn summarize_policy(context:&Value,disjoint:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];
    if goals["referenceConstruction"]!=true{return Ok(None)}
    let Some(roots)=goals["referenceRoots"].as_array()else{return Ok(None)};
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(None)};
    let mut keys=BTreeSet::new();for root in roots{let Some(root)=sha(root)else{return Ok(None)};if !keys.insert(root){return Ok(None)}}
    if keys.len()<3{return Ok(None)}
    // Reserve before measurement, so a difficult holdout cannot be
    // replaced by a visually convenient source.
    let held=*keys.last().unwrap();let mut fit=Vec::new();let mut hold=None;let mut unresolved=Vec::new();
    let mut grouped=BTreeMap::<&str,Vec<&Value>>::new();
    for row in rows{b.charge(1,c)?;if let Some(root)=sha(&row["root"]).filter(|v|keys.contains(v)){grouped.entry(root).or_default().push(row);}}
    let groups=|root:&str,row:&Value|->Option<BTreeSet<String>>{
        let values=row["groups"].as_array()?;
        let set=values.iter().map(|v|v.as_str().map(str::to_owned)).collect::<Option<BTreeSet<_>>>()?;
        (set.len()==values.len()&&set.contains(root)).then_some(set)
    };
    let mut used=if disjoint{
        let Some(held_groups)=grouped.get(held).filter(|a|a.len()==1).and_then(|r|groups(held,r[0]))else{return Ok(None)};
        held_groups
    }else{BTreeSet::new()};
    for root in keys{
        let row=grouped.get(root).filter(|a|a.len()==1).map(|r|r[0]);
        // Freeze acquisition groups before inspecting source measurements.
        if disjoint&&root!=held{
            let Some(set)=row.and_then(|r|groups(root,r))else{unresolved.push(root);continue};
            b.charge(set.len() as u64+1,c)?;
            if !used.is_disjoint(&set){unresolved.push(root);continue}used.extend(set);
        }
        let value=if let Some(row)=row{measured(row,root,b,c)?}else{None};
        if let Some(value)=value{if root==held{hold=Some(value)}else{fit.push(value)}}else{unresolved.push(root);}
    }
    if fit.len()<2{return Ok(Some(json!({"schema":"asterion.creator-style-reference-synthesis/1","state":"insufficient-distinct-fit-observations","heldoutRoot":held,
        "unresolvedRoots":unresolved,"canonicalTruth":false,"independentStyleIdentityEstablished":false})))}
    let mut features=Vec::new();
    for(i,name)in METRICS.iter().enumerate(){
        let mut values=fit.iter().map(|row|row["values"][i].as_f64().unwrap()).collect::<Vec<_>>();
        b.charge(values.len()as u64*4,c)?;values.sort_by(f64::total_cmp);
        let low=values[0];let high=*values.last().unwrap();let median=(values[(values.len()-1)/2]+values[values.len()/2])*0.5;
        let held_value=hold.as_ref().and_then(|row|row["values"][i].as_f64());
        // Cell gradients depend on source pixel scale. They are not
        // independent evidence of a transferable stroke-width law.
        let comparable=!(i==2||i==3)||hold.as_ref().is_some_and(|row|fit.iter().all(|source|source["sourceExtent"]==row["sourceExtent"]));
        let beyond=held_value.filter(|_|comparable).map(|value|(low-value).max(value-high).max(0.));
        features.push(json!({"metric":name,"fitMedian":median,"fitRange":[low,high],"heldMeasured":held_value,
            "heldOutsideFitRange":beyond,"sameOriginalScaleRequired":i==2||i==3,"heldComparable":comparable&&held_value.is_some()}));
    }
    let mut report=json!({"schema":if disjoint{"asterion.creator-style-reference-synthesis/2"}else{"asterion.creator-style-reference-synthesis/1"},"state":"measured-conditional-style-source-statistics",
        "featureUnits":"normalized encoded raster statistics","fitSources":fit,"heldoutRoot":held,"heldoutSource":hold,
        "features":features,"unresolvedRoots":unresolved,"heldoutIncludedInFit":false,
        "independentStyleIdentityEstablished":false,"canonicalTruth":false,"independentLearnedConstructionVerified":false});
    if disjoint{report["fitOriginalGroupsDisjoint"]=json!(true);}
    Ok(Some(report))
}

#[cfg(test)]mod tests{
    use super::*;
    fn source(key:&str,luma:u64)->Value{
        let root=key.repeat(64);
        let cells=vec![json!([1,255,luma,luma*luma,0,0,0,0,0]);256];
        json!({"root":root,"sha256":root,"bytes":20,"mime":"image/png","native":{
            "claimsCanonicalTruth":false,"referenceCustody":{"schema":"asterion.creator-reference-custody/1","sha256":root,"size":20,"mime":"image/png"},
            "observations":[{"sha256":root,"width":16,"height":16,"originalResolutionSurvey":{
                "schema":"nexus.original-pixel-survey/1","coordinateSystem":"encoded-raster","completeNativeResolution":true,
                "width":16,"height":16,"pixels":256,"fields":FIELDS,"cells":cells}}]}})
    }
    #[test]fn distinct_source_fit_excludes_selected_heldout_and_reports_actual_failure()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let mut q=json!({"task":{"objective":{"goals":{"referenceConstruction":true,"referenceRoots":["1".repeat(64),"2".repeat(64),"3".repeat(64)]}},
            "evidence":[source("1",64),source("2",128),source("3",255)]}});
        let report=summarize(&q,&mut b,&c)?.unwrap();
        let feature=&report["features"][0];
        assert!((feature["fitMedian"].as_f64().unwrap()-96./255.).abs()<1e-9);
        assert!((feature["heldOutsideFitRange"].as_f64().unwrap()-127./255.).abs()<1e-9);
        assert_eq!(report["heldoutIncludedInFit"],false);assert_eq!(report["fitSources"].as_array().unwrap().len(),2);
        q["task"]["evidence"][2]["native"]["observations"][0]["originalResolutionSurvey"]["cells"][0][0]=json!(2);
        let bad=summarize(&q,&mut b,&c)?.unwrap();assert!(bad["heldoutSource"].is_null());
        assert_eq!(bad["features"][0]["heldMeasured"],Value::Null);
        Ok(())
    }
    #[test]fn original_groups_cannot_multiply_fit_or_withheld_support()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let roots=["1".repeat(64),"2".repeat(64),"3".repeat(64),"4".repeat(64)];
        let mut rows=vec![source("1",64),source("2",128),source("3",192),source("4",255)];
        for(i,row)in rows.iter_mut().enumerate(){row["groups"]=json!([roots[i]]);}
        rows[2]["groups"]=json!([roots[2],roots[3]]);
        let q=json!({"task":{"objective":{"goals":{"referenceConstruction":true,"referenceRoots":roots}},"evidence":rows}});
        let observed=summarize_disjoint(&q,&mut b,&c)?.unwrap();assert_eq!(observed["schema"],"asterion.creator-style-reference-synthesis/2");
        assert_eq!(observed["fitSources"].as_array().unwrap().len(),2);
        assert_eq!(observed["unresolvedRoots"],json!(["3".repeat(64)]));
        assert_eq!(observed["fitOriginalGroupsDisjoint"],true);Ok(())
    }

}
