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
