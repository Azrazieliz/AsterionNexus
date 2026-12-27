//! Rotation-invariant directional style studies from original-resolution
//! luminance tensors, piggybacking the existing source read. Local structure
//! coherence is not a copied absolute orientation or universal stroke law.
use super::*;
fn metrics(row:&Value,root:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;2]>>{
    let Some(obs)=row["native"]["observations"].as_array().and_then(|a|a.iter().find(|v|v["sha256"]==root))else{return Ok(None)};
    let survey=&obs["originalResolutionSurvey"];let tensor=&survey["directionalStructure"];
    if tensor["schema"]!="nexus.original-luminance-structure-tensor/1"||
        tensor["fields"]!=json!(["jointNativeNeighbors","horizontalSquare","verticalSquare","crossProduct"]){return Ok(None)}
    let(Some(w),Some(h),Some(cells))=(survey["width"].as_u64(),survey["height"].as_u64(),tensor["cells"].as_array().filter(|v|v.len()==256))else{return Ok(None)};
    if w<2||h<2{return Ok(None)}
    let mut energy=0.;let mut strength=0.;let mut xx=0.;let mut yy=0.;let mut xy=0.;
    for(i,cell)in cells.iter().enumerate(){
        b.charge(32,c)?;
        let Some(a)=cell.as_array().filter(|v|v.len()==4)else{return Ok(None)};
        let x=(i%16)as u64;let y=(i/16)as u64;
        // At the top and left borders a joint backward gradient has only
        // one neighbor. All remaining original pixels occur exactly once.
        let boundary=|n:u64,k:u64|((n as u128*k as u128).div_ceil(16)as u64).max(1);
        let count=(boundary(w,x+1)-boundary(w,x)).checked_mul(boundary(h,y+1)-boundary(h,y)).ok_or("E_LIMIT: directional source cell")?;
        let(Some(a0),Some(a1),Some(a2),Some(a3))=(a[0].as_u64(),a[1].as_u64(),a[2].as_u64(),a[3].as_i64())else{return Ok(None)};
        if a0!=count||a1 as u128>count as u128*65025||a2 as u128>count as u128*65025||
            (a3 as i128).unsigned_abs().pow(2)>(a1 as u128)*(a2 as u128){return Ok(None)}
        let(p,q,r)=(a1 as f64,a2 as f64,a3 as f64);
        let e=p+q;
        let coherence=(p-q).hypot(2.*r);
        energy+=e;strength+=coherence;xx+=p;yy+=q;xy+=r;
    }
    if energy<=0.||strength<=0.{return Ok(None)}
    // Local anisotropy and coherence of dominant orientations across the
    // raster. Both are invariant to an orthogonal rotation of the tensor.
    // Exact gradient sampling still depends on original content/resolution.
    Ok(Some([(strength/energy).clamp(0.,1.),((xx-yy).hypot(2.*xy)/strength).clamp(0.,1.)]))
}
pub(super) fn extend(context:&Value,report:&mut Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if report["schema"]!="asterion.creator-style-reference-synthesis/2"||report["fitOriginalGroupsDisjoint"]!=true{return Ok(())}
    let Some(fit)=report["fitSources"].as_array()else{return Ok(())};
    let Some(held)=report["heldoutRoot"].as_str()else{return Ok(())};
    let Some(evidence)=context["task"]["evidence"].as_array()else{return Ok(())};
    let lookup=evidence.iter().filter_map(|row|row["root"].as_str().map(|root|(root,row))).collect::<BTreeMap<_,_>>();
    let mut fitted=Vec::new();
    for source in fit{
        let Some(root)=source["sourceRoot"].as_str()else{return Ok(())};
        let Some(row)=lookup.get(root)else{return Ok(())};
        if let Some(m)=metrics(row,root,b,c)?{fitted.push((root,m));}
    }
    if fitted.len()<2{return Ok(())}
    let measured=if report["heldoutSource"].is_object(){if let Some(row)=lookup.get(held){metrics(row,held,b,c)?}else{None}}else{None};
    let mut results=Vec::new();
    for (i,name)in ["localDirectionalCoherence","crossCellDirectionConcentration"].iter().enumerate(){
        let mut values=fitted.iter().map(|(_,m)|m[i]).collect::<Vec<_>>();
        b.charge(values.len()as u64*4,c)?;values.sort_by(f64::total_cmp);
        let low=values[0];let high=*values.last().unwrap();let middle=(values[(values.len()-1)/2]+values[values.len()/2])*0.5;
        let value=measured.map(|m|m[i]);
        results.push(json!({"metric":name,"fitMedian":middle,"fitRange":[low,high],"heldMeasured":value,"heldComparable":value.is_some(),
            "heldOutsideFitRange":value.map(|v|(low-v).max(v-high).max(0.)),"sameOriginalScaleRequired":false,
            "sourcePixelSamplingStillContentDependent":true,"directionCopied":false}));
    }
    let roots=fitted.iter().map(|(root,_)|*root).collect::<Vec<_>>();
    let held=held.to_owned();
    let directional=json!({"fitRoots":roots,"heldoutRoot":held,"measurements":results,
        "localTensorRotationInvariant":true,"absoluteStrokeDirectionInferred":false,"universalStyleLawEstablished":false});
    report["schema"]=json!("asterion.creator-style-reference-synthesis/3");
    report["directionalStructure"]=directional;
    Ok(())
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn original_tensor_coherence_is_rotation_invariant_and_no_direction_is_copied()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(32<<20,1_000_000);
        let row=|horizontal:bool|{
            let root="a".repeat(64);
            let mut cells=vec![json!([0,0,0,0]);256];cells[17]=if horizontal{json!([1,400,0,0])}else{json!([1,0,400,0])};
            // For a 16x16 raster, every joint neighbor in x>0,y>0 has its own cell.
            for y in 1..16{for x in 1..16{if x!=1||y!=1{cells[y*16+x]=json!([1,0,0,0]);}}}
            json!({"native":{"observations":[{"sha256":root,"originalResolutionSurvey":{"width":16,"height":16,
                "directionalStructure":{"schema":"nexus.original-luminance-structure-tensor/1","fields":["jointNativeNeighbors","horizontalSquare","verticalSquare","crossProduct"],"cells":cells}}}]}})
        };
        let a=metrics(&row(true),&"a".repeat(64),&mut b,&c)?.unwrap();
        let z=metrics(&row(false),&"a".repeat(64),&mut b,&c)?.unwrap();
        assert_eq!(a,[1.,1.]);assert_eq!(a,z);
        let mut bad=row(true);bad["native"]["observations"][0]["originalResolutionSurvey"]["directionalStructure"]["cells"][17][3]=json!(100);
        assert!(metrics(&bad,&"a".repeat(64),&mut b,&c)?.is_none());Ok(())
    }
}
