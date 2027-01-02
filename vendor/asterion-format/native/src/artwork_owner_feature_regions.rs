//! Region-conditioned appearance from the exact acquired raster codec.
//! These are visual feature correspondences, not semantic identity, pose or
//! canonical K01 claims. A target cell must exhibit the same local learned
//! feature pattern. Independently authored identity apertures are protected.
use super::*;
pub(super) const LEGACY:&str="asterion.artwork-owner-feature-regions/1";
pub(super) const SCHEMA:&str="asterion.artwork-owner-feature-regions/2";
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
        .and_then(|v|v.checked_add(n as u64*40)).ok_or_else(||"E_LIMIT: owner feature working set".into())
}
fn f(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: owner feature region value".into())}
/// Pool actual observed opacity onto the encoder grid. The existing
/// non-overlapping native projection convention is retained. Shape/padding
/// contributes no colour evidence, and fractional coverage cannot outweigh
/// a fully visible physical/material region.
pub(super) fn coverage(alpha:&[u8],source_w:usize,source_h:usize,w:usize,h:usize,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let extent=source_w.checked_mul(source_h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: owner reference source opacity")?;
    if alpha.len()!=extent||source_w<w||source_h<h||w==0||h==0{return Err("E_SHAPE: owner reference opacity aperture".into());}
    let n=w.checked_mul(h).ok_or("E_LIMIT: owner feature opacity")?;
    b.charge((source_w as u64).checked_mul(source_h as u64).and_then(|n|n.checked_mul(5)).ok_or("E_LIMIT: owner reference opacity work")?,0)?;
    let mut support=vec![0.;n];
    for y in 0..h{b.check()?;for x in 0..w{
        let(x0,x1,y0,y1)=(x*source_w/w,(x+1)*source_w/w,y*source_h/h,(y+1)*source_h/h);
        let mut sum=0u64;for yy in y0..y1{for xx in x0..x1{sum+=u64::from(alpha[(yy*source_w+xx)*4+3]);}}
        support[y*w+x]=sum as f64/((x1-x0)*(y1-y0))as f64/255.;
    }}Ok(support)
}
fn moments(values:&[Value],c:usize,n:usize,support:Option<&[f64]>,b:&mut Budget<'_>)->Result<(Vec<f64>,Vec<f64>)>{
    if values.len()!=c.checked_mul(n).ok_or("E_LIMIT: owner feature regions")?||support.is_some_and(|s|s.len()!=n){return Err("E_SHAPE: owner feature grid".into());}
    let mass=support.map_or(n as f64,|s|s.iter().sum::<f64>());
    let mut m=Vec::with_capacity(c);let mut sq=Vec::with_capacity(c);
    for k in 0..c{b.check()?;let mut sum=0.;let mut square=0.;for (i,value) in values[k*n..(k+1)*n].iter().enumerate(){
        let weight=support.map_or(1.,|s|s[i]);if weight<=0.{continue;}let value=f(value)?;sum+=weight*value;square+=weight*value*value;
    }m.push(if mass>0.{sum/mass}else{0.});sq.push(if mass>0.{square/mass}else{0.});}Ok((m,sq))
}
fn pattern(values:&[Value],m:&[f64],c:usize,h:usize,w:usize,i:usize,n_bits:usize,support:Option<&[f64]>)->Result<usize>{
    let n=h*w;let(x,y)=(i%w,i/w);let mut key=0usize;
    for bit in 0..n_bits{
        let k=bit*c/n_bits;
        let mut count=support.map_or(1.,|s|s[i]);let mut sum=f(&values[k*n+i])?*count;
        for (xx,yy) in [(x.checked_sub(1),Some(y)),(x.checked_add(1).filter(|v|*v<w),Some(y)),(Some(x),y.checked_sub(1)),(Some(x),y.checked_add(1).filter(|v|*v<h))]{
            if let(Some(xx),Some(yy))=(xx,yy){let j=yy*w+xx;let weight=support.map_or(1.,|s|s[j]);if weight>0.{sum+=f(&values[k*n+j])?*weight;count+=weight;}}
        }
        if count>0.&&sum/count>m[k]{key|=1usize<<bit;}
    }
    Ok(key)
}
#[derive(Clone)]
struct Region{count:usize,mass:f64,sum:Vec<f64>,sq:Vec<f64>}
pub(super) fn observe(values:&[Value],c:usize,h:usize,w:usize,alpha:&[u8],source_w:usize,source_h:usize,legacy:bool,b:&mut Budget<'_>)->Result<(Value,Vec<f64>,Vec<f64>)>{
    let n=h.checked_mul(w).filter(|v|*v>0).ok_or("E_LIMIT: owner feature cell count")?;
    let width=bits(c,n);
    let extent=source_w.checked_mul(source_h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: owner feature source raster")?;
    if c==0||alpha.len()!=extent||source_w<w||source_h<h{return Err("E_SHAPE: owner features source aperture".into());}
    let regions=1usize<<width;
    let workspace=(regions as u64).checked_mul(c as u64).and_then(|v|v.checked_mul(80)).ok_or("E_LIMIT: owner feature region workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: owner feature region workspace".into());}
    b.charge((n as u64).checked_mul((c as u64)*32+width as u64*24).ok_or("E_LIMIT: owner feature observation work")?,0)?;
    let coverage=coverage(alpha,source_w,source_h,w,h,b)?;
    let mask=(!legacy).then_some(coverage.as_slice());
    let (m,squares)=moments(values,c,n,mask,b)?;
    let mut all=vec![Region{count:0,mass:0.,sum:vec![0.;c],sq:vec![0.;c]};regions];
    for i in 0..n{b.check()?;
        if coverage[i]<=0.{continue;}
        let weight=if legacy{1.}else{coverage[i]};
        let key=pattern(values,&m,c,h,w,i,width,mask)?;
        let r=&mut all[key];r.count+=1;r.mass+=weight;
        for k in 0..c{let v=f(&values[k*n+i])?;r.sum[k]+=weight*v;r.sq[k]+=weight*v*v;}
    }
    let rows=all.into_iter().enumerate().filter(|(_,r)|r.count>0).map(|(key,r)|{
        let d=r.mass;json!({"key":key,"cells":r.count,"mean":r.sum.into_iter().map(|v|v/d).collect::<Vec<_>>(),
            "squareMean":r.sq.into_iter().map(|v|v/d).collect::<Vec<_>>()})
    }).collect::<Vec<_>>();
    Ok((json!({"schema":if legacy{LEGACY}else{SCHEMA},"bits":width,"rows":rows}),m,squares))
}
pub(super) fn apply(parent:&mut [Value],bank:&Value,c:usize,h:usize,w:usize,protected:&[bool],visible:Option<&[f64]>,b:&mut Budget<'_>)->Result<(u64,f64,Value)>{
    let n=h.checked_mul(w).filter(|v|*v>0).ok_or("E_LIMIT: owner feature cells")?;
    let bits=bits(c,n);let groups=1usize<<bits;
    let legacy=bank["schema"]==LEGACY;
    if !legacy&&bank["schema"]!=SCHEMA||bank["bits"]!=json!(bits)||protected.len()!=n||visible.is_some_and(|v|v.len()!=n||v.iter().any(|x|!x.is_finite()||!(0.0..=1.0).contains(x)))||!legacy&&visible.is_none(){return Err("E_SHAPE: retained owner feature regions".into());}
    let workspace=(groups as u64).checked_mul(c as u64).and_then(|v|v.checked_mul(48)).and_then(|v|v.checked_add(n as u64*16)).ok_or("E_LIMIT: owner feature conditioning workspace")?;
    if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: owner feature conditioning workspace".into());}
    let support=if legacy{None}else{Some((0..n).map(|i|if protected[i]{0.}else{visible.map_or(1.,|v|v[i])}).collect::<Vec<_>>())};
    let mask=support.as_deref();
    let (m,_)=moments(parent,c,n,mask,b)?;
    let mut keys=vec![0usize;n];let mut actual=vec![Region{count:0,mass:0.,sum:vec![0.;c],sq:vec![0.;c]};groups];
    b.charge((n as u64).checked_mul(c as u64*64+bits as u64*24).ok_or("E_LIMIT: owner region conditioning work")?,0)?;
    for (i,key) in keys.iter_mut().enumerate(){b.check()?;
        let weight=mask.map_or(1.,|s|s[i]);if protected[i]||weight<=0.{continue;}
        *key=pattern(parent,&m,c,h,w,i,bits,mask)?;
        let r=&mut actual[*key];r.count+=1;r.mass+=weight;
        for k in 0..c{let v=f(&parent[k*n+i])?;r.sum[k]+=weight*v;r.sq[k]+=weight*v*v;}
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
    for i in 0..n{b.check()?;if protected[i]||mask.is_some_and(|s|s[i]<=0.){continue;}
        let key=keys[i];let Some((mu,sq,low,high,support))=transfer.get(&key)else{continue;};
        let r=&actual[key];let denom=r.mass;let mut moved=false;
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
    Ok((changed,amount,json!({"schema":if legacy{LEGACY}else{SCHEMA},"featureRegions":inputs,"changedTargetCells":matched,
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
        let (observation,_,_)=observe(&reference,1,1,4,&image,4,1,false,&mut b)?;
        let mut rows=observation["rows"].as_array().unwrap().clone();
        for row in &mut rows{
            row["sources"]=json!(1);
            row["minimumMean"]=row["mean"].clone();
            row["maximumMean"]=row["mean"].clone();
        }
        let bank=json!({"schema":SCHEMA,"bits":observation["bits"],"sourceCount":1,"rows":rows});
        let before=parent.clone();
        let(changed,_,proof)=apply(&mut parent,&bank,1,1,4,&[true,false,false,true],Some(&[1.;4]),&mut b)?;
        assert_eq!(parent[0],before[0]);assert_eq!(parent[3],before[3]);
        assert!(changed>0);assert_eq!(proof["protectedIdentityCells"],json!(2));
        assert_eq!(proof["semanticIdentityEstablished"],false);
        Ok(())
    }
    #[test]fn support_conditioning_is_invariant_to_hidden_source_and_protected_parent_codes()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,..Default::default()},&stop);
        let (w,h)=(4,4);let mut alpha=vec![255u8;w*h*4];let original=(0..w*h).map(|i|json!((i as f64).sin())).collect::<Vec<_>>();
        for i in [0,1,4,5,12]{alpha[4*i+3]=0;}
        let mut hidden=original.clone();for i in [0,1,4,5,12]{hidden[i]=json!(1000.+i as f64);}
        let(a,mean,square)=observe(&original,1,h,w,&alpha,w,h,false,&mut b)?;
        let(z,mean2,square2)=observe(&hidden,1,h,w,&alpha,w,h,false,&mut b)?;
        assert_eq!((a.clone(),mean,square),(z,mean2,square2));
        // Pre-update whole-grid whitening was changed by irrelevant padding.
        assert_ne!(observe(&original,1,h,w,&alpha,w,h,true,&mut b)?.1,observe(&hidden,1,h,w,&alpha,w,h,true,&mut b)?.1);
        let mut rows=a["rows"].as_array().unwrap().clone();for row in &mut rows{row["sources"]=json!(1);row["minimumMean"]=row["mean"].clone();row["maximumMean"]=row["mean"].clone();}
        let bank=json!({"schema":SCHEMA,"bits":a["bits"],"sourceCount":1,"rows":rows});
        let mut p=(0..w*h).map(|i|json!(2.*(i as f64).cos())).collect::<Vec<_>>();let mut q=p.clone();
        let mut protected=vec![false;w*h];let mut visible=vec![1.;w*h];for i in [2,3,6,7]{protected[i]=true;q[i]=json!(-1000.-i as f64);}
        visible[11]=0.;let before=p.clone();q[11]=json!(9000.);
        let x=apply(&mut p,&bank,1,h,w,&protected,Some(&visible),&mut b)?;
        let y=apply(&mut q,&bank,1,h,w,&protected,Some(&visible),&mut b)?;assert_eq!(x,y);assert!(x.0>0);
        for i in 0..w*h{if protected[i]||visible[i]==0.{assert_eq!(p[i],before[i]);}else{assert_eq!(p[i],q[i]);}}
        Ok(())
    }
    #[test]fn fractional_source_coverage_retains_visible_weight_without_filling_transparency()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(Default::default(),&stop);
        let pixels=[0u8,0,0,255,0,0,0,1,0,0,0,0];let values=vec![json!(0.),json!(1.),json!(100.)];
        let(_,mean,square)=observe(&values,1,1,3,&pixels,3,1,false,&mut b)?;
        assert!((mean[0]-1./256.).abs()<1e-12);assert!((square[0]-1./256.).abs()<1e-12);
        Ok(())
    }

}
