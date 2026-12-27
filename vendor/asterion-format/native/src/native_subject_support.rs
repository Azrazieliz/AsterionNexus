//! Observed support for interacting K01 subjects. Planned bounding boxes
//! may intersect during a pose. Exclusive visible pixels remain usable;
//! intersection pixels need an independently localized, explicitly bound
//! and style-valid K03 swatch component continuous with exclusive support.
use super::{Budget,Result,theme_raster::SubjectSwatch};
pub(super) struct Support{
    pub bounds:[usize;4],pub mask:Option<Vec<bool>>,
    pub exclusive:usize,pub overlap:usize,pub observed_overlap:usize,
}
fn overlap(a:[f64;4],z:[f64;4])->bool{a[0]<z[2]&&z[0]<a[2]&&a[1]<z[3]&&z[1]<a[3]}
pub(super) fn intersections(boxes:&[Option<[f64;4]>])->bool{
    boxes.iter().enumerate().any(|(i,a)|a.is_some_and(|a|boxes[i+1..].iter().any(|z|z.is_some_and(|z|overlap(a,z)))))
}
fn contains(a:[f64;4],x:f64,y:f64)->bool{x>=a[0]&&x<a[2]&&y>=a[1]&&y<a[3]}
fn neighbours(i:usize,w:usize,h:usize)->[usize;4]{
    [if i%w>0{i-1}else{i},if i%w+1<w{i+1}else{i},if i>=w{i-w}else{i},if i+w<h*w{i+w}else{i}]
}
pub(super) fn visible(identity:&str,index:usize,boxes:&[Option<[f64;4]>],swatches:&[SubjectSwatch],rgba:&[u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<Option<Support>>{
    let Some(bounds)=boxes.get(index).copied().flatten()else{return Ok(None);};
    let x=(bounds[0]*w as f64).floor()as usize;let y=(bounds[1]*h as f64).floor()as usize;
    let right=((bounds[2]*w as f64).ceil()as usize).min(w);let bottom=((bounds[3]*h as f64).ceil()as usize).min(h);
    let (u,v)=(right-x,bottom-y);
    let n=u.checked_mul(v).ok_or("E_LIMIT: subject crop")?;
    if rgba.len()!=w.checked_mul(h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: scene raster")?{return Err("E_SHAPE: subject source raster".into());}
    let others=boxes.iter().enumerate().filter_map(|(i,row)|if i==index{None}else{row.filter(|a|overlap(bounds,*a))}).collect::<Vec<_>>();
    if others.is_empty(){return Ok(Some(Support{bounds:[x,y,right,bottom],mask:None,exclusive:n,overlap:0,observed_overlap:0}));}
    let memory=(n as u64).checked_mul(16).ok_or("E_LIMIT: subject visible support")?;
    if memory>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: subject visible support".into());}
    let mut mask=vec![false;n];let mut possible=vec![false;n];let mut reached=vec![false;n];
    let mut seeds=Vec::<usize>::new();let mut exclusive=0;let mut intersect=0;
    for yy in 0..v{
        b.charge((u as u64).checked_mul(others.len()as u64*8+swatches.len()as u64*24+16).ok_or("E_LIMIT: subject support observation work")?,0)?;
        for xx in 0..u{
            let i=yy*u+xx;let gx=x+xx;let gy=y+yy;let at=4*(gy*w+gx);
            let px=(gx as f64+0.5)/w as f64;let py=(gy as f64+0.5)/h as f64;
            let shared=others.iter().any(|a|contains(*a,px,py));
            intersect+=usize::from(shared);if rgba[at+3]<128{continue;}
            if !shared{mask[i]=true;exclusive+=1;}
            let color=std::array::from_fn::<_,3,_>(|k|f64::from(rgba[at+k])/255.);
            let mut own=false;let mut competing=false;
            for swatch in swatches{
                if !contains(swatch.bounds,px,py){continue;}
                let distance=(0..3).map(|k|(color[k]-swatch.color[k]).powi(2)).sum::<f64>();
                if distance<=swatch.tolerance2{
                    if swatch.identity==identity{own=true;}else{competing=true;}
                }
            }
            if own&&!competing{
                possible[i]=true;
                if !shared{seeds.push(i);reached[i]=true;}
            }
        }
    }
    let mut position=0;let mut observed_overlap=0;
    // A matched colour inside a shared box alone is not ownership.
    // Require an actual contiguous supported component connected to an
    // exclusive visible portion of the same explicitly bound identity.
    while position<seeds.len(){
        if position%1024==0{b.check()?;}b.charge(4,0)?;
        let i=seeds[position];position+=1;
        if !mask[i]{mask[i]=true;observed_overlap+=1;}
        for j in neighbours(i,u,v){if possible[j]&&!reached[j]{reached[j]=true;seeds.push(j);}}
    }
    Ok(Some(Support{bounds:[x,y,right,bottom],mask:Some(mask),exclusive,overlap:intersect,observed_overlap}))
}
impl Support{
    pub(super) fn visible_count(&self)->usize{self.mask.as_ref().map_or_else(||self.exclusive,|m|m.iter().filter(|v|**v).count())}
    pub(super) fn allows(&self,i:usize)->bool{self.mask.as_ref().is_none_or(|m|m[i])}
    /// Feather the actual visibility boundary as well as the enclosing
    /// crop. No change crosses an unassigned intersection pixel.
    pub(super) fn distance(&self,b:&mut Budget<'_>)->Result<Option<Vec<usize>>>{
        let Some(mask)=&self.mask else{return Ok(None);};
        let [x,y,z,t]=self.bounds;let w=z-x;let h=t-y;
        let extent=w.checked_add(h).ok_or("E_LIMIT: subject feather extent")?;
        let mut d=mask.iter().map(|v|if *v{extent}else{0}).collect::<Vec<_>>();
        for yy in 0..h{b.charge(w as u64,0)?;for xx in 0..w{
            let i=yy*w+xx;if xx>0{d[i]=d[i].min(d[i-1]+1);}if yy>0{d[i]=d[i].min(d[i-w]+1);}
        }}
        for yy in (0..h).rev(){b.charge(w as u64,0)?;for xx in (0..w).rev(){
            let i=yy*w+xx;if xx+1<w{d[i]=d[i].min(d[i+1]+1);}if yy+1<h{d[i]=d[i].min(d[i+w]+1);}
        }}
        Ok(Some(d))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn overlap_only_assigns_unique_actual_connected_style_valid_source_support(){
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let bounds=[Some([0.,0.,0.75,1.]),Some([0.25,0.,1.,1.])];let(w,h)=(20,12);
        let mut rgba=Vec::new();for _y in 0..h{for x in 0..w{rgba.extend(if x<10{[240,20,20,255]}else{[20,40,230,255]});}}
        let known=vec![SubjectSwatch{identity:"A".into(),bounds:bounds[0].unwrap(),color:[240./255.,20./255.,20./255.],tolerance2:0.01},
            SubjectSwatch{identity:"B".into(),bounds:bounds[1].unwrap(),color:[20./255.,40./255.,230./255.],tolerance2:0.01}];
        let a=visible("A",0,&bounds,&known,&rgba,w,h,&mut b).unwrap().unwrap();
        let z=visible("B",1,&bounds,&known,&rgba,w,h,&mut b).unwrap().unwrap();
        assert_eq!(a.observed_overlap,5*h);assert_eq!(z.observed_overlap,5*h);
        for y in 0..h{for x in 5..15{assert_ne!(a.allows(y*15+x),z.allows(y*15+x-5));}}
        let unknown=visible("A",0,&bounds,&[],&rgba,w,h,&mut b).unwrap().unwrap();
        assert_eq!(unknown.observed_overlap,0);assert_eq!(unknown.visible_count(),5*h);
        let mut isolated=rgba.clone();
        for y in 0..h{for x in 4..6{let i=4*(y*w+x);isolated[i..i+4].copy_from_slice(&[0,0,0,255]);}}
        assert_eq!(visible("A",0,&bounds,&known,&isolated,w,h,&mut b).unwrap().unwrap().observed_overlap,0);
    }
}

pub(super) const LATENT_OVERLAP:&str="asterion.artwork-k01-projected-overlap-support/1";
/// Exact source-bound swatch test on a single actual pixel. A color is not
/// identity: competing swatches veto even where the selected swatch matches.
pub(super) fn unique_swatch(identity:&str,x:f64,y:f64,rgba:&[u8],swatches:&[SubjectSwatch])->bool{
    if rgba.len()!=4||rgba[3]<128{return false}
    let color=std::array::from_fn::<_,3,_>(|k|f64::from(rgba[k])/255.);
    let(mut own,mut competing)=(false,false);
    for s in swatches{if contains(s.bounds,x,y)&&(0..3).map(|k|(color[k]-s.color[k]).powi(2)).sum::<f64>()<=s.tolerance2{
        if s.identity==identity{own=true}else{competing=true}
    }}own&&!competing
}
pub(super) fn swatch_digest(swatches:&[SubjectSwatch],b:&mut Budget<'_>)->Result<String>{
    let value=serde_json::Value::Array(swatches.iter().map(|s|serde_json::json!({"identity":s.identity,"bounds":s.bounds,"color":s.color,"tolerance2":s.tolerance2})).collect());
    crate::operative::digest_metered("artwork-k01-latent-overlap-swatches/1",&value,&mut |n|b.charge(n,0))
}
/// Native interpretation of actual acquired-parent projected RGBA. The
/// projection aperture is the exact authored subject box; the connected
/// support is globally anchored within that box, independent of local
/// generation window boundaries.
pub(super) fn projected(identity:&str,bounds:[f64;4],boxes:&[(String,[f64;4])],swatches:&[SubjectSwatch],rgba:&mut [u8],w:usize,h:usize,projection_sha:&str,b:&mut Budget<'_>)->Result<serde_json::Value>{
    let n=w.checked_mul(h).filter(|v|*v>0).ok_or("E_LIMIT: projected subject support")?;
    if rgba.len()!=n.checked_mul(4).ok_or("E_LIMIT: projected subject raster")?{return Err("E_SHAPE: actual projected subject raster".into());}
    if (n as u64).checked_mul(20).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: projected subject support".into());}
    let(mut mask,mut possible,mut visited)=(vec![0u8;n],vec![false;n],vec![false;n]);let mut overlap_mask=vec![0u8;n];
    let mut queue=Vec::new();let mut overlap=0usize;let mut exclusive=0usize;
    for y in 0..h{b.charge((w as u64).checked_mul(boxes.len()as u64*8+swatches.len()as u64*24+16).ok_or("E_LIMIT: projected Character support work")?,0)?;
        for x in 0..w{let i=y*w+x;
            let gx=bounds[0]+(x as f64+0.5)/w as f64*(bounds[2]-bounds[0]);let gy=bounds[1]+(y as f64+0.5)/h as f64*(bounds[3]-bounds[1]);
            let shared=boxes.iter().any(|(id,box_)|id!=identity&&contains(*box_,gx,gy));
            let px=&rgba[i*4..i*4+4];if px[3]==0{continue}
            if !shared{mask[i]=1;exclusive+=1;}
            if unique_swatch(identity,gx,gy,px,swatches){possible[i]=true;if !shared{queue.push(i);visited[i]=true;}}
        }
    }
    let mut at=0;
    while at<queue.len(){if at%1024==0{b.check()?;}b.charge(5,0)?;let i=queue[at];at+=1;
        if mask[i]==0{mask[i]=1;overlap_mask[i]=1;overlap+=1;}
        for j in neighbours(i,w,h){if possible[j]&&!visited[j]{visited[j]=true;queue.push(j);}}
    }
    for (i,px) in rgba.chunks_exact_mut(4).enumerate(){if mask[i]==0{px.fill(0);}}
    let mask_sha=super::global_reference::sha(&mask);
    let alpha=rgba.chunks_exact(4).map(|p|p[3]).collect::<Vec<_>>();
    Ok(serde_json::json!({"schema":LATENT_OVERLAP,"projectionSha256":projection_sha,"grid":[w,h],"mask":mask.iter().map(|v|format!("{v:02x}")).collect::<String>(),
        "maskSha256":mask_sha,"overlapMask":overlap_mask.iter().map(|v|format!("{v:02x}")).collect::<String>(),"overlapMaskSha256":super::global_reference::sha(&overlap_mask),"supportSha256":super::global_reference::sha(&alpha),"swatchesSha256":swatch_digest(swatches,b)?,
        "exclusivePixels":exclusive,"connectedOverlapPixels":overlap,"claimsIdentity":false}))
}
pub(super) struct ProjectedMask{w:usize,h:usize,mask:Vec<u8>}
impl ProjectedMask{
    pub fn parse(raw:&serde_json::Value,swatches_sha:&str,b:&mut Budget<'_>)->Result<Self>{
        let [w,h]:[usize;2]=serde_json::from_value(raw["grid"].clone())?;
        let n=w.checked_mul(h).filter(|v|*v>0).ok_or("E_LIMIT: projected mask extent")?;
        if raw["schema"]!=LATENT_OVERLAP||raw["swatchesSha256"]!=swatches_sha||raw["claimsIdentity"]!=false{return Err("E_STALE: actual projected Character support".into());}
        b.charge(n as u64*16,0)?;
        let decode=|field:&str|->Result<Vec<u8>>{
            let wire=raw[field].as_str().filter(|v|n.checked_mul(2)==Some(v.len())).ok_or("E_SHAPE: projected overlap support mask")?;
            wire.as_bytes().chunks_exact(2).map(|v|match v{b"00"=>Ok(0),b"01"=>Ok(1),_=>Err("E_NUMERIC: projected Character support mask".into())}).collect()
        };
        let mask=decode("mask")?;let overlap=decode("overlapMask")?;
        if raw["maskSha256"]!=super::global_reference::sha(&mask)||raw["overlapMaskSha256"]!=super::global_reference::sha(&overlap)||
            mask.iter().zip(&overlap).any(|(a,z)|z>a)||raw["connectedOverlapPixels"].as_u64()!=Some(overlap.iter().map(|&v|v as u64).sum())||
            raw["exclusivePixels"].as_u64().and_then(|v|v.checked_add(raw["connectedOverlapPixels"].as_u64()?))!=Some(mask.iter().map(|&v|v as u64).sum()){
            return Err("E_INTEGRITY: exact projected Character support".into());
        }
        Ok(Self{w,h,mask:overlap})
    }
    pub fn allows(&self,x:f64,y:f64,bounds:[f64;4])->bool{
        if !contains(bounds,x,y){return false}
        let i=((x-bounds[0])/(bounds[2]-bounds[0])*self.w as f64).floor()as usize;
        let j=((y-bounds[1])/(bounds[3]-bounds[1])*self.h as f64).floor()as usize;
        i<self.w&&j<self.h&&self.mask[j*self.w+i]==1
    }
}

#[cfg(test)]mod projected_tests{
    use super::*;
    #[test]fn global_projected_overlap_is_positive_connected_and_never_exclusive_extrapolation()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let boxes=vec![("A".into(),[0.,0.,0.75,1.]),("B".into(),[0.25,0.,1.,1.])];
        let swatches=vec![SubjectSwatch{identity:"A".into(),bounds:boxes[0].1,color:[240./255.,20./255.,20./255.],tolerance2:0.01},
            SubjectSwatch{identity:"B".into(),bounds:boxes[1].1,color:[20./255.,40./255.,230./255.],tolerance2:0.01}];
        let(w,h)=(15,12);let mut rgba=Vec::new();
        for _ in 0..h{for x in 0..w{rgba.extend(if x<10{[240,20,20,255]}else{[20,40,230,255]});}}
        let mut observed=rgba.clone();let proof=projected("A",boxes[0].1,&boxes,&swatches,&mut observed,w,h,&"a".repeat(64),&mut b)?;
        assert_eq!(proof["exclusivePixels"],5*h);assert_eq!(proof["connectedOverlapPixels"],5*h);
        let mask=ProjectedMask::parse(&proof,proof["swatchesSha256"].as_str().unwrap(),&mut b)?;
        assert!(!mask.allows(0.1,0.5,boxes[0].1));assert!(mask.allows(0.4,0.5,boxes[0].1));assert!(!mask.allows(0.6,0.5,boxes[0].1));
        assert!(unique_swatch("A",0.4,0.5,&[240,20,20,255],&swatches));
        assert!(!unique_swatch("A",0.4,0.5,&[20,40,230,255],&swatches));
        for y in 0..h{for x in 4..6{rgba[(y*w+x)*4..(y*w+x)*4+4].copy_from_slice(&[0,0,0,255]);}}
        let isolated=projected("A",boxes[0].1,&boxes,&swatches,&mut rgba,w,h,&"b".repeat(64),&mut b)?;
        assert_eq!(isolated["connectedOverlapPixels"],0);Ok(())
    }
}
