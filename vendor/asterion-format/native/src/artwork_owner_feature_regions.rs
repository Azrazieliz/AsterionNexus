//! Region-conditioned appearance from the exact acquired raster codec.
//! These are visual feature correspondences, not semantic identity, pose or
//! canonical K01 claims. A target cell must exhibit the same local learned
//! feature pattern. Independently authored identity apertures are protected.
use super::*;
const SCHEMA:&str="asterion.artwork-owner-feature-regions/1";
fn bits(c:usize,cells:usize)->usize{
    // At most sqrt(actual grid cells) classes, fewer when the actual codec
    // has fewer channels. This is a representation resolution, not a source
    // count or authored work-size limit.
    ((usize::BITS-1-cells.leading_zeros()) as usize/2).min(c)
}
pub(super) fn workspace(c:usize,h:usize,w:usize)->Result<u64>{
    let n=h.checked_mul(w).filter(|v|*v>0).ok_or("E_LIMIT: owner feature grid")?;
    let groups=1u64<<bits(c,n);
    groups.checked_mul(c as u64).and_then(|v|v.checked_mul(128))
        .and_then(|v|v.checked_add(n as u64*24)).ok_or_else(||"E_LIMIT: owner feature working set".into())
}
fn f(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: owner feature region value".into())}
fn means(values:&[Value],c:usize,n:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{
    if values.len()!=c.checked_mul(n).ok_or("E_LIMIT: owner feature regions")?{return Err("E_SHAPE: owner feature grid".into());}
    let mut m=Vec::with_capacity(c);
    for k in 0..c{b.check()?;let mut sum=0.;for value in &values[k*n..(k+1)*n]{sum+=f(value)?;}m.push(sum/n as f64);}
    Ok(m)
}
fn pattern(values:&[Value],m:&[f64],c:usize,h:usize,w:usize,i:usize,n_bits:usize)->Result<usize>{
    let n=h*w;let(x,y)=(i%w,i/w);let mut key=0usize;
    for bit in 0..n_bits{
        let k=bit*c/n_bits;
        let mut sum=f(&values[k*n+i])?;let mut count=1.;
        for (xx,yy) in [(x.checked_sub(1),Some(y)),(x.checked_add(1).filter(|v|*v<w),Some(y)),(Some(x),y.checked_sub(1)),(Some(x),y.checked_add(1).filter(|v|*v<h))]{
            if let(Some(xx),Some(yy))=(xx,yy){sum+=f(&values[k*n+yy*w+xx])?;count+=1.;}
        }
        if sum/count>m[k]{key|=1usize<<bit;}
    }
    Ok(key)
}
#[derive(Clone)]
struct Region{count:usize,sum:Vec<f64>,sq:Vec<f64>}
pub(super) fn observe(values:&[Value],c:usize,h:usize,w:usize,alpha:&[u8],source_w:usize,source_h:usize,b:&mut Budget<'_>)->Result<Value>{
    let n=h.checked_mul(w).filter(|v|*v>0).ok_or("E_LIMIT: owner feature cell count")?;
    let width=bits(c,n);
    let extent=source_w.checked_mul(source_h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: owner feature source raster")?;
    if c==0||alpha.len()!=extent||source_w<w||source_h<h{return Err("E_SHAPE: owner features source aperture".into());}
    let regions=1usize<<width;
    let workspace=(regions as u64).checked_mul(c as u64).and_then(|v|v.checked_mul(80)).ok_or("E_LIMIT: owner feature region workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: owner feature region workspace".into());}
    b.charge((n as u64).checked_mul((c as u64)*32+width as u64*24).ok_or("E_LIMIT: owner feature observation work")?,0)?;
    let m=means(values,c,n,b)?;
    let mut all=vec![Region{count:0,sum:vec![0.;c],sq:vec![0.;c]};regions];
    for i in 0..n{b.check()?;
        let (x,y)=(i%w,i/w);let (x0,x1)=(x*source_w/w,(x+1)*source_w/w);let(y0,y1)=(y*source_h/h,(y+1)*source_h/h);
        // Ignore entirely transparent apertures, rather than inventing
        // appearance from the hidden RGB of a transparent original.
        if !(y0..y1).any(|yy|(x0..x1).any(|xx|alpha[(yy*source_w+xx)*4+3]>0)){continue;}
        let key=pattern(values,&m,c,h,w,i,width)?;
        let r=&mut all[key];r.count+=1;
        for k in 0..c{let v=f(&values[k*n+i])?;r.sum[k]+=v;r.sq[k]+=v*v;}
    }
    let rows=all.into_iter().enumerate().filter(|(_,r)|r.count>0).map(|(key,r)|{
        let d=r.count as f64;json!({"key":key,"cells":r.count,"mean":r.sum.into_iter().map(|v|v/d).collect::<Vec<_>>(),
            "squareMean":r.sq.into_iter().map(|v|v/d).collect::<Vec<_>>()})
    }).collect::<Vec<_>>();
    Ok(json!({"schema":SCHEMA,"bits":width,"rows":rows}))
}
pub(super) fn apply(parent:&mut [Value],bank:&Value,c:usize,h:usize,w:usize,protected:&[bool],b:&mut Budget<'_>)->Result<(u64,f64,Value)>{
    let n=h.checked_mul(w).filter(|v|*v>0).ok_or("E_LIMIT: owner feature cells")?;
    let bits=bits(c,n);let groups=1usize<<bits;
    if bank["schema"]!=SCHEMA||bank["bits"]!=json!(bits)||protected.len()!=n{return Err("E_SHAPE: retained owner feature regions".into());}
    let workspace=(groups as u64).checked_mul(c as u64).and_then(|v|v.checked_mul(48)).and_then(|v|v.checked_add(n as u64*16)).ok_or("E_LIMIT: owner feature conditioning workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: owner feature conditioning workspace".into());}
    let m=means(parent,c,n,b)?;
    let mut keys=vec![0usize;n];let mut actual=vec![Region{count:0,sum:vec![0.;c],sq:vec![0.;c]};groups];
    b.charge((n as u64).checked_mul(c as u64*64+bits as u64*24).ok_or("E_LIMIT: owner region conditioning work")?,0)?;
    for (i,key) in keys.iter_mut().enumerate(){b.check()?;*key=pattern(parent,&m,c,h,w,i,bits)?;
        if protected[i]{continue;}
        let r=&mut actual[*key];r.count+=1;
        for k in 0..c{let v=f(&parent[k*n+i])?;r.sum[k]+=v;r.sq[k]+=v*v;}
    }
    let mut transfer=std::collections::BTreeMap::new();let mut inputs=0u64;
    let total=bank["sourceCount"].as_u64().unwrap_or(0);
    for row in bank["rows"].as_array().ok_or("E_TYPE: owner feature region rows")?{
        let key=usize::try_from(row["key"].as_u64().ok_or("E_TYPE: owner feature region key")?)?;
        let support=row["sources"].as_u64().filter(|v|*v>0&&*v<=total).ok_or("E_EVIDENCE: owner feature source support")?;
        if key>=groups||transfer.contains_key(&key){return Err("E_INTEGRITY: duplicate owner feature region".into());}
        let read=|field:&str|->Result<Vec<f64>>{let a=row[field].as_array().filter(|a|a.len()==c).ok_or("E_SHAPE: owner region moments")?;a.iter().map(f).collect()};
        let mu=read("mean")?;let sq=read("squareMean")?;let low=read("minimumMean")?;let high=read("maximumMean")?;
        if (0..c).any(|k|sq[k]+1e-8<mu[k]*mu[k]||low[k]>mu[k]+1e-8||high[k]+1e-8<mu[k]){return Err("E_EVIDENCE: owner feature contradictory moments".into());}
        transfer.insert(key,(mu,sq,low,high,support));inputs+=1;
    }
    let(mut changed,mut amount,mut matched,mut contradicted)=(0u64,0f64,0u64,0u64);
    for i in 0..n{b.check()?;if protected[i]{continue;}
        let key=keys[i];let Some((mu,sq,low,high,support))=transfer.get(&key)else{continue;};
        let r=&actual[key];let denom=r.count as f64;let mut moved=false;
        for k in 0..c{
            let mean=r.sum[k]/denom;let sigma=libm::sqrt((r.sq[k]/denom-mean*mean).max(0.));
            let ref_sigma=libm::sqrt((sq[k]-mu[k]*mu[k]).max(0.));
            let spread=high[k]-low[k];
            // Independent sources disagreeing by more than observed local
            // dispersion cannot vote for a uniform appearance adjustment.
            if *support>1&&spread>ref_sigma.max(sigma){contradicted+=1;continue;}
            let gain=if sigma>1e-8{(ref_sigma/sigma).clamp(0.5,2.)}else{1.};
            let v=f(&parent[k*n+i])?;
            let confidence=*support as f64/total.max(1)as f64;
            let adjustment=(mu[k]-mean)+(gain-1.)*(v-mean);
            let scaled=(v+0.25*confidence*adjustment.clamp(-ref_sigma.max(sigma).max(1e-8),ref_sigma.max(sigma).max(1e-8)))as f32;
            if !scaled.is_finite(){return Err("E_NUMERIC: owner region conditioned source".into());}
            if scaled.to_bits()!=(v as f32).to_bits(){changed+=1;amount+=(scaled as f64-v).abs();moved=true;parent[k*n+i]=json!(scaled);}
        }
        if moved{matched+=1;}
    }
    Ok((changed,amount,json!({"schema":SCHEMA,"featureRegions":inputs,"changedTargetCells":matched,
        "protectedIdentityCells":protected.iter().filter(|v|**v).count(),"unsupportedOrUnchangedCells":n-matched as usize,"contradictoryChannelObservations":contradicted,
        "observedLocalFeatureCorrespondence":true,"semanticIdentityEstablished":false,"rawPixelsCopied":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn same_feature_regions_transfer_only_to_unprotected_cells()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let mut parent=vec![json!(-2.),json!(-2.),json!(2.),json!(2.)];
        let reference=vec![json!(-4.),json!(-3.),json!(4.),json!(3.)];
        let image=vec![255u8;16];
        let observation=observe(&reference,1,1,4,&image,4,1,&mut b)?;
        let mut rows=observation["rows"].as_array().unwrap().clone();
        for row in &mut rows{
            row["sources"]=json!(1);
            row["minimumMean"]=row["mean"].clone();
            row["maximumMean"]=row["mean"].clone();
        }
        let bank=json!({"schema":SCHEMA,"bits":observation["bits"],"sourceCount":1,"rows":rows});
        let before=parent.clone();
        let(changed,_,proof)=apply(&mut parent,&bank,1,1,4,&[true,false,false,true],&mut b)?;
        assert_eq!(parent[0],before[0]);assert_eq!(parent[3],before[3]);
        assert!(changed>0);assert_eq!(proof["protectedIdentityCells"],json!(2));
        assert_eq!(proof["semanticIdentityEstablished"],false);
        Ok(())
    }
}
