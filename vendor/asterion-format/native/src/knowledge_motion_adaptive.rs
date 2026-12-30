//! Sparse actual-original Motion evidence at variable spatial locations.
//! Coarse 4x4 clocks remain backward compatible, but neither anchor density
//! nor the geometry of the local field is determined by that clock.
use super::*;
type XY=[f64;2];
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct RasterAnchor{
    pub(crate) origin_pixels:[i32;2],pub(crate) displacement:XY,pub(crate) reciprocal_margin:f64,
}
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct RasterInterval{
    pub(crate) source_raster_sha256:String,pub(crate) destination_raster_sha256:String,
    pub(crate) anchors:Vec<RasterAnchor>,pub(crate) interpolation_accepted:bool,
    pub(crate) heldout_count:usize,pub(crate) grid_squared_error:f64,pub(crate) adaptive_squared_error:f64,
}
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct PeriodicPath{
    pub(crate) origin_pixels:[i32;2],pub(crate) controls_half_pixels:Vec<[i64;2]>,
    pub(crate) reciprocal_margins:Vec<f64>,pub(crate) opening_patch_sha256:String,pub(crate) closing_patch_sha256:String,
}
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct PeriodicValidation{
    pub(crate) heldout_paths:usize,pub(crate) baseline_squared_error:f64,
    pub(crate) adaptive_squared_error:f64,pub(crate) accepted:bool,
}
#[derive(Clone,Debug,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields,rename_all="camelCase")]
pub(crate) struct RasterAnchors{
    pub(crate) schema:String,pub(crate) extent:[i32;2],pub(crate) intervals:Vec<RasterInterval>,
    #[serde(default,skip_serializing_if="Vec::is_empty")]pub(crate) periodic_paths:Vec<PeriodicPath>,
    #[serde(default,skip_serializing_if="Option::is_none")]pub(crate) periodic_validation:Option<PeriodicValidation>,
}
fn hash(s:&str)->bool{s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())}
fn point(a:&RasterAnchor,extent:[i32;2])->XY{[a.origin_pixels[0]as f64/extent[0]as f64,a.origin_pixels[1]as f64/extent[1]as f64]}
fn sub(a:XY,z:XY)->XY{[a[0]-z[0],a[1]-z[1]]}
fn cross(a:XY,z:XY)->f64{a[0]*z[1]-a[1]*z[0]}
fn dist(a:XY,z:XY)->f64{(a[0]-z[0]).powi(2)+(a[1]-z[1]).powi(2)}
impl RasterAnchors{
    pub(crate) fn validate(&self,count:usize)->Result<()>{
        if self.schema!="asterion.k06-adaptive-original-anchors/1"||count<3||self.intervals.len()!=count||self.extent.iter().any(|&v|v<=0){
            return Err("E_TYPE: exact adaptive original Motion intervals".into());
        }
        self.validate_finite_window()?;
        let mut origins=std::collections::BTreeSet::new();
        for path in &self.periodic_paths{
            if !origins.insert(path.origin_pixels)||!hash(&path.opening_patch_sha256)||
                path.opening_patch_sha256!=path.closing_patch_sha256||
                path.controls_half_pixels.len()!=count+1||path.reciprocal_margins.len()!=count||
                path.controls_half_pixels.first()!=Some(&[0,0])||path.controls_half_pixels.last()!=Some(&[0,0])||
                path.reciprocal_margins.iter().any(|v|!v.is_finite()||*v<=0.){
                return Err("E_INTEGRITY: incomplete exact adaptive material seam".into());
            }
            let first=self.intervals.first().and_then(|row|row.anchors.iter().find(|a|a.origin_pixels==path.origin_pixels))
                .ok_or("E_EVIDENCE: adaptive cyclic path is not a measured opening anchor")?;
            for axis in 0..2{
                if (first.displacement[axis]*2.*self.extent[axis]as f64-path.controls_half_pixels[1][axis]as f64).abs()>1e-8{
                    return Err("E_INTEGRITY: adaptive cycle opening reciprocal step".into());
                }
            }
            for (i,p)in path.controls_half_pixels.iter().enumerate(){for axis in 0..2{
                let location=(path.origin_pixels[axis]as i64).checked_mul(2).and_then(|v|v.checked_add(p[axis]))
                    .ok_or("E_LIMIT: adaptive cyclic original coordinate")?;
                if location<0||location>=2*self.extent[axis]as i64{
                    return Err("E_RANGE: adaptive material path leaves its observed raster".into());
                }
                if i>0{
                    let delta=p[axis].checked_sub(path.controls_half_pixels[i-1][axis]).ok_or("E_LIMIT: adaptive material step")?;
                    if delta.unsigned_abs()>self.extent[axis]as u64/2{return Err("E_RANGE: adaptive cyclic source step".into());}
                }
            }}
        }
        if let Some(v)=&self.periodic_validation{
            if v.heldout_paths>self.periodic_paths.len()||!v.baseline_squared_error.is_finite()||
                !v.adaptive_squared_error.is_finite()||v.baseline_squared_error<0.||v.adaptive_squared_error<0.||
                (v.accepted&&(v.heldout_paths<3||v.adaptive_squared_error>=v.baseline_squared_error)){
                return Err("E_EVIDENCE: adaptive cyclic heldout path validation".into());
            }
        }
        Ok(())
    }
    pub(crate) fn validate_finite_window(&self)->Result<()>{
        if self.schema!="asterion.k06-adaptive-original-anchors/1"||self.intervals.is_empty()||self.extent.iter().any(|&v|v<=0){
            return Err("E_TYPE: finite adaptive original Motion interval window".into())
        }
        let mut previous=None;
        for interval in &self.intervals{
            if !hash(&interval.source_raster_sha256)||!hash(&interval.destination_raster_sha256)||
                previous.is_some_and(|sha:&String|sha!=&interval.source_raster_sha256)||
                !interval.grid_squared_error.is_finite()||!interval.adaptive_squared_error.is_finite()||
                interval.grid_squared_error<0.||interval.adaptive_squared_error<0.||
                interval.heldout_count>interval.anchors.len()||
                (interval.interpolation_accepted&&(interval.heldout_count<3||interval.adaptive_squared_error>=interval.grid_squared_error)){
                return Err("E_INTEGRITY: adaptive original Motion evidence".into());
            }
            let mut ids=std::collections::BTreeSet::new();
            for a in &interval.anchors{
                if !ids.insert(a.origin_pixels)||(0..2).any(|axis|a.origin_pixels[axis]<0||a.origin_pixels[axis]>=self.extent[axis]||
                    !a.displacement[axis].is_finite()||a.displacement[axis].abs()>0.25)||
                    !a.reciprocal_margin.is_finite()||a.reciprocal_margin<=0.{return Err("E_EVIDENCE: exact reciprocal original anchor".into());}
            }
            previous=Some(&interval.destination_raster_sha256);
        }
        Ok(())
    }
    /// Fixed rest-anchor weights over independently closed material paths.
    /// Unlike integrating a sparse per-interval field, weighted exact-zero
    /// offsets necessarily return to the same rest sample at the seam.
    pub(crate) fn closed_trace(&self,p:XY,cancel:&std::sync::atomic::AtomicBool)->Result<Option<Vec<Option<XY>>>>{
        self.closed_trace_except(p,None,self.periodic_validation.as_ref().is_some_and(|v|v.accepted),cancel)
    }
    fn closed_trace_except(&self,p:XY,omit:Option<usize>,interpolate:bool,cancel:&std::sync::atomic::AtomicBool)->Result<Option<Vec<Option<XY>>>>{
        if p.iter().any(|v|!(0. ..=1.).contains(v)){return Ok(None);}
        let position=|path:&PeriodicPath|[path.origin_pixels[0]as f64/self.extent[0]as f64,path.origin_pixels[1]as f64/self.extent[1]as f64];
        let mut nearest=[(f64::INFINITY,usize::MAX);4];
        let mut weighted=None::<Vec<(usize,f64)>>;
        for(i,path)in self.periodic_paths.iter().enumerate(){
            if i%64==0&&cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: adaptive cyclic path selection".into());}
            if omit==Some(i){continue;}
            let distance=dist(position(path),p);
            if distance<=f64::EPSILON*f64::EPSILON{weighted=Some(vec![(i,1.)]);break;}
            if !interpolate{continue;}
            if let Some(at)=nearest.iter().position(|&(old,j)|distance<old||(distance==old&&i<j)){
                for k in (at+1..4).rev(){nearest[k]=nearest[k-1];}nearest[at]=(distance,i);
            }
        }
        if weighted.is_none(){
            let mut best=None::<(f64,Vec<(usize,f64)>)>;
            for a in 0..2{for z in a+1..3{for k in z+1..4{
                if nearest[k].1==usize::MAX{continue;}
                let (i,j,l)=(nearest[a].1,nearest[z].1,nearest[k].1);
                let x=position(&self.periodic_paths[i]);let y=position(&self.periodic_paths[j]);let w=position(&self.periodic_paths[l]);
                let e=sub(y,x);let f=sub(w,x);let d=sub(p,x);let den=cross(e,f);
                if den.abs()<=f64::EPSILON*(dist(y,x)+dist(w,x)){continue;}
                let v=cross(d,f)/den;let z=cross(e,d)/den;let u=1.-v-z;
                if u<0.||v<0.||z<0.{continue;}
                let score=nearest[a].0+nearest[k].0+dist(y,p);
                if best.as_ref().is_none_or(|old|score<old.0){best=Some((score,vec![(i,u),(j,v),(l,z)]));}
            }}}
            weighted=best.map(|v|v.1);
        }
        let Some(weights)=weighted else{return Ok(None);};
        let mut trace=Vec::new();trace.try_reserve_exact(self.intervals.len()+1)?;
        for frame in 0..=self.intervals.len(){
            if frame%64==0&&cancel.load(std::sync::atomic::Ordering::Acquire){return Err("E_CANCELLED: adaptive cyclic trace".into());}
            let mut offset=[0.;2];
            for &(i,weight)in &weights{for axis in 0..2{
                offset[axis]+=weight*self.periodic_paths[i].controls_half_pixels[frame][axis]as f64/(2.*self.extent[axis]as f64);
            }}
            trace.push(Some([p[0]+offset[0],p[1]+offset[1]]));
        }
        Ok(Some(trace))
    }
    pub(super) fn validate_periodic_spatial(&self,coarse_fields:&[Vec<Option<XY>>],b:&mut Budget<'_>)->Result<PeriodicValidation>{
        let mut n=0;let mut baseline=0.;let mut adaptive=0.;
        let mut origin=None;let mut second=None;let mut spatial=false;
        for(i,path)in self.periodic_paths.iter().enumerate(){
            b.charge((self.periodic_paths.len()as u64).checked_mul(64).and_then(|v|v.checked_add(coarse_fields.len()as u64*256))
                .ok_or("E_LIMIT: adaptive closed-path heldout work")?,0)?;
            let p=[path.origin_pixels[0]as f64/self.extent[0]as f64,path.origin_pixels[1]as f64/self.extent[1]as f64];
            let Some(prediction)=self.closed_trace_except(p,Some(i),true,b.cancellation())?else{continue;};
            let mut grid=p;let mut old_error=0.;let mut new_error=0.;let mut supported=true;
            for (f,field) in coarse_fields.iter().enumerate(){
                let Some(step)=coarse(field,grid)else{supported=false;break;};
                grid=[grid[0]+step[0],grid[1]+step[1]];
                let actual=std::array::from_fn(|axis|p[axis]+path.controls_half_pixels[f+1][axis]as f64/(2.*self.extent[axis]as f64));
                let Some(pred)=prediction[f+1]else{supported=false;break;};
                old_error+=dist(grid,actual);new_error+=dist(pred,actual);
            }
            if !supported{continue;}
            n+=1;baseline+=old_error;adaptive+=new_error;
            if let Some(x)=origin{if let Some(y)=second{
                if cross(sub(y,x),sub(p,x)).abs()>f64::EPSILON*(dist(x,y)+dist(x,p)){spatial=true;}
            }else if p!=x{second=Some(p);}}else{origin=Some(p);}
        }
        Ok(PeriodicValidation{heldout_paths:n,baseline_squared_error:baseline,adaptive_squared_error:adaptive,
            accepted:n>=3&&spatial&&adaptive<baseline})
    }
    pub(crate) fn step(&self,i:usize,p:XY)->Option<XY>{
        let row=self.intervals.get(i)?;
        estimate(&row.anchors,self.extent,p,None,row.interpolation_accepted)
    }
}
/// Exact matches need no fitted spatial model. Interpolation only within a
/// non-collinear observed local hull; arbitrary unsupported regions stay
/// unknown. The four nearest samples are a stencil, not a population cap.
pub(super) fn estimate(anchors:&[RasterAnchor],extent:[i32;2],p:XY,omit:Option<usize>,interpolate:bool)->Option<XY>{
    if p.iter().any(|v|!(0. ..=1.).contains(v)){return None;}
    let mut nearest=[(f64::INFINITY,usize::MAX);4];
    for(i,a)in anchors.iter().enumerate(){
        if omit==Some(i){continue;}
        let d=dist(point(a,extent),p);
        if d<=f64::EPSILON*f64::EPSILON{return Some(a.displacement);}
        if !interpolate{continue;}
        if let Some(at)=nearest.iter().position(|&(old,j)|d<old||(d==old&&i<j)){
            for k in (at+1..4).rev(){nearest[k]=nearest[k-1];}nearest[at]=(d,i);
        }
    }
    let mut result=None::<(f64,XY)>;
    for a in 0..2{for z in a+1..3{for k in z+1..4{
        if nearest[k].1==usize::MAX{continue;}
        let (s,t,u)=(&anchors[nearest[a].1],&anchors[nearest[z].1],&anchors[nearest[k].1]);
        let x=point(s,extent);let y=point(t,extent);let w=point(u,extent);
        let e=sub(y,x);let f=sub(w,x);let d=sub(p,x);let den=cross(e,f);
        if den.abs()<=f64::EPSILON*(dist(y,x)+dist(w,x)){continue;}
        let v=cross(d,f)/den;let z=cross(e,d)/den;let uweight=1.-v-z;
        if uweight<0.||v<0.||z<0.{continue;}
        let score=nearest[a].0+nearest[k].0+dist(y,p);
        let value=std::array::from_fn(|i|uweight*s.displacement[i]+v*t.displacement[i]+z*u.displacement[i]);
        if result.is_none_or(|old|score<old.0){result=Some((score,value));}
    }}}
    result.map(|v|v.1)
}
pub(super) fn coarse(field:&[Option<XY>],p:XY)->Option<XY>{
    let x=(p[0]*4.-0.5).clamp(0.,3.);let y=(p[1]*4.-0.5).clamp(0.,3.);
    let ix=x.floor()as usize;let iy=y.floor()as usize;let mut sum=[0.;2];let mut mass=0.;
    for dy in 0..2{for dx in 0..2{
        let w=(if dx==0{1.-(x-ix as f64)}else{x-ix as f64})*(if dy==0{1.-(y-iy as f64)}else{y-iy as f64});
        if let Some(v)=field[(iy+dy).min(3)*4+(ix+dx).min(3)]{sum[0]+=w*v[0];sum[1]+=w*v[1];mass+=w;}
    }}
    (mass>0.).then(||sum.map(|v|v/mass))
}
/// Hold out actual refined observations, not the coarse centre witnesses
/// which would leak themselves into the baseline. This is same-capture
/// spatial validation, not an independent trial or anatomical recognition.
pub(super) fn validate_interpolation(anchors:&[RasterAnchor],extent:[i32;2],coarse_field:&[Option<XY>],baseline_count:usize,b:&mut Budget<'_>)->Result<(bool,usize,f64,f64)>{
    let mut n=0;let mut grid=0.;let mut adaptive=0.;
    let mut first=None::<XY>;let mut second=None::<XY>;let mut two_dimensional=false;
    for(i,a)in anchors.iter().enumerate().skip(baseline_count){
        b.charge((anchors.len()as u64).checked_mul(32).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: adaptive heldout field")?,0)?;
        let p=point(a,extent);
        if let(Some(old),Some(new))=(coarse(coarse_field,p),estimate(anchors,extent,p,Some(i),true)){
            n+=1;grid+=dist(old,a.displacement);adaptive+=dist(new,a.displacement);
            if let Some(x)=first{
                if let Some(y)=second{let u=sub(y,x);let v=sub(p,x);if cross(u,v).abs()>f64::EPSILON*(dist(y,x)+dist(p,x)){two_dimensional=true;}}
                else if p!=x{second=Some(p);}
            }else{first=Some(p);}
        }
    }
    Ok((n>=3&&two_dimensional&&adaptive<grid,n,grid,adaptive))
}
