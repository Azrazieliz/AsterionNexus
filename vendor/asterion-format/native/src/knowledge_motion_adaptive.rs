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
pub(crate) struct RasterAnchors{
    pub(crate) schema:String,pub(crate) extent:[i32;2],pub(crate) intervals:Vec<RasterInterval>,
}
fn hash(s:&str)->bool{s.len()==64&&s.bytes().all(|v|v.is_ascii_hexdigit())}
fn point(a:&RasterAnchor,extent:[i32;2])->XY{[a.origin_pixels[0]as f64/extent[0]as f64,a.origin_pixels[1]as f64/extent[1]as f64]}
fn sub(a:XY,z:XY)->XY{[a[0]-z[0],a[1]-z[1]]}
fn cross(a:XY,z:XY)->f64{a[0]*z[1]-a[1]*z[0]}
fn dist(a:XY,z:XY)->f64{(a[0]-z[0]).powi(2)+(a[1]-z[1]).powi(2)}
impl RasterAnchors{
    pub(crate) fn validate(&self,count:usize)->Result<()>{
        if self.schema!="asterion.k06-adaptive-original-anchors/1"||self.intervals.len()!=count||self.extent.iter().any(|&v|v<=0){
            return Err("E_TYPE: exact adaptive original Motion intervals".into());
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
