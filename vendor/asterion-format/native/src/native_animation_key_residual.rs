//! Transport exact authored key residual only along observed material
//! correspondence of the unmodified generated sequence. A key is exact;
//! the intermediate visibility of its pixels is not assumed.
use super::*;
#[derive(Clone,Copy,Default)]
struct Delta{value:[f64;4],trust:f64}
pub(super) fn workspace(bytes:usize,w:usize,h:usize)->Result<u64>{
    let n=product(&[w,h])?;
    let work=product(&[n,2*std::mem::size_of::<Delta>()+2+8])?
        .checked_add(bytes.checked_mul(2).ok_or("E_LIMIT: drawing residual copies")?)
        .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: drawing residual workspace")?;
    Ok(u64::try_from(work)?)
}
fn difference(a:[f64;4],z:[f64;4])->f64{
    a.into_iter().zip(z).map(|(a,z)|(a-z).powi(2)).sum()
}
fn map_step(from:&[u8],to:&[u8],field:&[([f64;2],f64)],w:usize,h:usize,
    old:&[Delta],table:&[f64;256],b:&mut Budget<'_>)->Result<Vec<Delta>>{
    if from==to{return Ok(old.to_vec());}
    let n=product(&[w,h])?;let mut next=vec![Delta::default();n];let mut occupied=vec![false;n];let mut conflict=vec![false;n];
    for (i,&d) in old.iter().enumerate(){
        if i%4096==0{b.check()?;}
        if d.trust<=0.{continue;}
        let x=i%w;let y=i/w;
        let (flow,confidence)=boundary_motion::grid(field,x as f64,y as f64,w,h);
        if confidence<=0.{continue;}
        let a=splice_sample(&from[i*4..i*4+4],table);
        // No material correction through fully invisible generated pixels.
        if a[3]<=0.{continue;}
        let u=(x as f64+flow[0]).round();let v=(y as f64+flow[1]).round();
        if u<0.||v<0.||u>=w as f64||v>=h as f64{continue;}
        let j=v as usize*w+u as usize;
        let z=splice_sample(&to[j*4..j*4+4],table);
        if z[3]<=0.||difference(a,z)>0.025{continue;}
        // The returned regional displacement already passed reciprocal
        // search. Reject competing material assignments at this raster ray.
        if occupied[j]{conflict[j]=true;continue;}occupied[j]=true;
        next[j]=Delta{value:d.value,trust:d.trust.min(confidence)};
    }
    for (x,ambiguous) in next.iter_mut().zip(conflict){if ambiguous{*x=Delta::default();}}
    Ok(next)
}
fn propagate(original:&[u8],output:&mut [u8],key:&[u8],w:usize,h:usize,reverse:bool,
    table:&[f64;256],b:&mut Budget<'_>)->Result<usize>{
    let stride=product(&[w,h,4])?;let used=original.len()/stride;
    let frame=|i:usize|if reverse{used-1-i}else{i};
    let at=frame(0)*stride;let base=&original[at..at+stride];
    let mut delta=base.chunks_exact(4).zip(key.chunks_exact(4)).map(|(a,z)|{
        let a=splice_sample(a,table);let z=splice_sample(z,table);
        let value=std::array::from_fn(|k|z[k]-a[k]);
        Delta{value,trust:if value!=[0.;4]&&a[3]>0.&&z[3]>0.{1.}else{0.}}
    }).collect::<Vec<_>>();
    let mut supported=0usize;let mut pair=vec![0u8;stride*2];
    for i in 1..used.saturating_sub(1){
        if !delta.iter().any(|d|d.trust>0.){break;}
        b.charge((stride as u64).checked_mul(96).ok_or("E_LIMIT: registered drawing work")?,0)?;
        let a=frame(i-1)*stride;let z=frame(i)*stride;
        pair[..stride].copy_from_slice(&original[a..a+stride]);
        pair[stride..].copy_from_slice(&original[z..z+stride]);
        let field=if pair[..stride]==pair[stride..]{vec![]}else{crate::knowledge_media::animation_boundary_motion(&mut pair,w,h,b)?};
        delta=map_step(&pair[..stride],&pair[stride..],&field,w,h,&delta,table,b)?;
        let t=i as f64/(used-1)as f64;
        let fade=(1.-t).powi(2)*(1.+2.*t);
        for (j,d) in delta.iter().enumerate(){
            if j%4096==0{b.check()?;}
            if d.trust<=0.{continue;}
            let p=z+j*4;let sample=splice_sample(&output[p..p+4],table);
            let candidate=std::array::from_fn(|k|sample[k]+d.value[k]*d.trust*fade);
            splice_pixel(&mut output[p..p+4],candidate);
            supported+=1;
        }
    }
    Ok(supported)
}
pub(super) fn constrain(clip:&mut [u8],opening:Option<&[u8]>,closing:Option<&[u8]>,w:usize,h:usize,b:&mut Budget<'_>)->Result<usize>{
    let stride=product(&[w,h,4])?;
    if stride==0||clip.is_empty()||clip.len()%stride!=0||opening.is_some_and(|p|p.len()!=stride)||closing.is_some_and(|p|p.len()!=stride){
        return Err("E_SHAPE: actual authored drawing interval".into());
    }
    let original=clip.to_vec();let mut proposed=original.clone();
    let table:[f64;256]=std::array::from_fn(|i|{let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}});
    let mut supported=0;
    for(reverse,key)in [(false,opening),(true,closing)]{
        if let Some(key)=key{supported+=propagate(&original,&mut proposed,key,w,h,reverse,&table,b)?;}
    }
    pin(&mut proposed,opening,closing,stride);
    clip.copy_from_slice(&proposed);Ok(supported)
}
pub(super) fn pin(clip:&mut [u8],opening:Option<&[u8]>,closing:Option<&[u8]>,stride:usize){
    if let Some(key)=opening{clip[..stride].copy_from_slice(key);}
    if let Some(key)=closing{let at=clip.len()-stride;clip[at..].copy_from_slice(key);}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn reciprocal_moving_residual_follows_material_and_never_paints_vacated_ray()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let(w,h)=(24,8);let mut a=vec![0u8;w*h*4];let mut z=a.clone();
        a[(3*w+3)*4..(3*w+3)*4+4].copy_from_slice(&[80,90,100,255]);
        z[(3*w+7)*4..(3*w+7)*4+4].copy_from_slice(&[80,90,100,255]);
        let mut delta=vec![Delta::default();w*h];delta[3*w+3]=Delta{value:[0.1,0.,0.,0.],trust:1.};
        let field=vec![([4.,0.],1.);w.div_ceil(8)*h.div_ceil(8)];
        let table=std::array::from_fn(|i|i as f64/255.);
        let moved=map_step(&a,&z,&field,w,h,&delta,&table,&mut b)?;
        assert_eq!(moved[3*w+7].trust,1.);assert_eq!(moved[3*w+3].trust,0.);
        z[(3*w+7)*4+3]=0;
        assert!(map_step(&a,&z,&field,w,h,&delta,&table,&mut b)?.iter().all(|d|d.trust==0.));
        Ok(())
    }
}
