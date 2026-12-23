//! Dense bounded photometric triangulation of existing calibrated originals.
//! Rejected/missing correspondences remain open surface boundaries.
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

#[path="owned_stereo_calibrated_pair.rs"]mod calibrated_pair;
#[path="owned_stereo_window.rs"]mod window;
pub(crate) use window::rectified;
#[path="owned_stereo_regions.rs"]mod regions;
#[path="owned_stereo_rectification.rs"]mod rectification;
#[path="owned_stereo_motion_hinge.rs"]pub(crate) mod motion_hinge;

type V3=[f64;3];
fn add(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]+b[i])}
fn sub(a:V3,b:V3)->V3{std::array::from_fn(|i|a[i]-b[i])}
fn scale(a:V3,b:f64)->V3{a.map(|x|x*b)}
fn dot(a:V3,b:V3)->f64{a.into_iter().zip(b).map(|(x,y)|x*y).sum()}
fn cross(a:V3,b:V3)->V3{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn length(a:V3)->f64{libm::sqrt(dot(a,a))}
fn real(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite calibrated stereo scalar".into())}
fn cap(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|n|*n>0).ok_or("E_LIMIT: explicit stereo extent")?)?)}
fn finite_row<const N:usize>(v:&Value)->Result<[f64;N]>{
    let row=v.as_array().filter(|r|r.len()==N).ok_or("E_TYPE: exact stereo matrix or interval extent")?;
    let mut result=[0.;N];for (dest,value) in result.iter_mut().zip(row){*dest=real(value)?;}Ok(result)
}

#[derive(Clone,Copy)]
struct Camera{left:[V3;3],right:V3,inverse:[V3;3],origin:V3,flip_chart_v:bool}
impl Camera{
    fn new(v:&Value)->Result<Self>{
        let row=v.as_array().filter(|r|r.len()==3).ok_or("E_TYPE: actual calibrated perspective projection rows")?;
        let rows=[finite_row::<4>(&row[0])?,finite_row::<4>(&row[1])?,finite_row::<4>(&row[2])?];
        let left=rows.map(|r|[r[0],r[1],r[2]]);
        if (length(left[2])-1.).abs()>1.0e-7{return Err("E_EVIDENCE: original camera denominator must measure metres".into());}
        let a=cross(left[1],left[2]);let b=cross(left[2],left[0]);let c=cross(left[0],left[1]);let determinant=dot(left[0],a);
        let magnitude=left.into_iter().map(length).product::<f64>();
        if !determinant.is_finite()||determinant.abs()<=1.0e-12*magnitude{return Err("E_EVIDENCE: original pinhole camera basis is singular".into());}
        let inverse=std::array::from_fn(|i|[a[i]/determinant,b[i]/determinant,c[i]/determinant]);
        let right=rows.map(|r|r[3]);let origin=inverse.map(|r|-dot(r,right));
        if origin.iter().any(|n|!n.is_finite()){return Err("E_NUMERIC: original camera origin".into());}
        Ok(Self{left,right,inverse,origin,flip_chart_v:determinant>0.})
    }
    fn ray(self,x:f64,y:f64)->V3{self.inverse.map(|row|dot(row,[x,y,1.]))}
    fn unproject(self,x:f64,y:f64,depth:f64)->V3{add(self.origin,scale(self.ray(x,y),depth))}
    fn project(self,p:V3)->Option<[f64;2]>{
        let d=dot(self.left[2],p)+self.right[2];
        if d<=0.||!d.is_finite(){return None;}
        let uv=[(dot(self.left[0],p)+self.right[0])/d,(dot(self.left[1],p)+self.right[1])/d];
        uv.iter().all(|n|n.is_finite()).then_some(uv)
    }
}
#[derive(Clone,Copy)]
struct Numerics{
    width:usize,radius:i32,texture:f64,correlation:f64,margin:f64,
    reciprocal_pixels:f64,reciprocal_metres:f64,edge:f64,depth_ratio:f64,alpha:u8,
    slope_samples:usize,slope_limit:f64,refinement:usize,
}
impl Numerics{
    fn new(p:&Value)->Result<Self>{
        let opt=&p["slantedPatch"];
        let (slope_samples,slope_limit,refinement)=if opt.is_null(){(1,0.,0)}else{
            let count=cap(opt,"slopeSamplesPerAxis")?;
            let limit=real(&opt["maximumRelativeInverseDepthSlope"])?;
            let rounds=usize::try_from(opt["refinementLevels"].as_u64().ok_or("E_TYPE: slanted surface refinement grant")?)?;
            if !matches!(count,3|5|7)||limit<=0.||limit>=0.5||rounds>5{
                return Err("E_TYPE: finite positive slanted patch with bounded independent axis search".into());
            }
            (count,limit,rounds)
        };
        let result=Self{slope_samples,slope_limit,refinement,width:cap(p,"inverseDepthSamples")?,radius:i32::try_from(cap(p,"patchRadiusPixels")?)?,
            texture:real(&p["minimumTextureVariance"])?,correlation:real(&p["minimumCorrelation"])?,
            margin:real(&p["minimumDistinctCorrelationMargin"])?,reciprocal_pixels:real(&p["maximumReciprocalPixels"])?,
            reciprocal_metres:real(&p["maximumReciprocalMetres"])?,edge:real(&p["maximumSurfaceEdgeMetres"])?,
            depth_ratio:real(&p["maximumNeighbourDepthRatio"])?,alpha:u8::try_from(cap(p,"minimumAlpha")?)?};
        if result.width<5||result.width>65536||result.radius>64||result.texture<=0.||!(0. ..=1.).contains(&result.correlation)||
            !(0. ..1.).contains(&result.margin)||result.margin==0.||result.reciprocal_pixels<=0.||result.reciprocal_metres<=0.||
            result.edge<=0.||result.depth_ratio<=1.{return Err("E_TYPE: bounded operative stereo policy".into());}
        Ok(result)
    }
}
#[derive(Clone,Copy)]
struct View<'a>{image:&'a RgbaImage,camera:Camera}
fn luma(pixel:[u8;4],alpha:u8)->Option<f64>{(pixel[3]>=alpha).then(|| (54.*f64::from(pixel[0])+183.*f64::from(pixel[1])+19.*f64::from(pixel[2]))/65280.)}
fn sample(view:&RgbaImage,[x,y]:[f64;2],alpha:u8)->Option<f64>{
    if !x.is_finite()||!y.is_finite()||x<0.||y<0.||x>=f64::from(view.width().saturating_sub(1))||y>=f64::from(view.height().saturating_sub(1)){return None;}
    let (a,b)=(x as u32,y as u32);let(u,v)=(x-f64::from(a),y-f64::from(b));
    let p=luma(view.get_pixel(a,b).0,alpha)?;
    let q=luma(view.get_pixel(a+1,b).0,alpha)?;
    let r=luma(view.get_pixel(a,b+1).0,alpha)?;
    let s=luma(view.get_pixel(a+1,b+1).0,alpha)?;
    Some((1.-v)*((1.-u)*p+u*q)+v*((1.-u)*r+u*s))
}
// A reference pixel window is exact immutable source data for the entire
// depth/slope search. Retain its luma moments once instead of rereading the
// same original pixels for every proposed 3D plane.
struct ReferencePatch{luma:Vec<f64>,sum:f64,variance:f64}
fn reference_patch(from:View<'_>,xy:[f64;2],p:Numerics,b:&mut Budget,c:&AtomicBool)->Result<Option<ReferencePatch>>{
    let diameter=u64::try_from(2*p.radius+1)?;
    let count=diameter.checked_mul(diameter).ok_or("E_LIMIT: stereo patch sample count")?;
    b.reserve(count.checked_mul(8).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: retained original patch luminance")?)?;
    b.charge(count.checked_mul(36).ok_or("E_LIMIT: original stereo reference statistics")?,c)?;
    let mut lumas=Vec::new();
    lumas.try_reserve_exact(usize::try_from(count)?)?;
    let(mut sum,mut square)=(0.,0.);
    for dy in -p.radius..=p.radius{for dx in -p.radius..=p.radius{
        let [x,y]=[xy[0]+f64::from(dx),xy[1]+f64::from(dy)];
        let value=if x.fract()==0.&&y.fract()==0.&&x>=0.&&y>=0.
            &&x<f64::from(from.image.width())&&y<f64::from(from.image.height()){
            luma(from.image.get_pixel(x as u32,y as u32).0,p.alpha)
        }else{sample(from.image,[x,y],p.alpha)};
        let Some(value)=value else{return Ok(None);};
        sum+=value;square+=value*value;lumas.push(value);
    }}
    let n=count as f64;
    let variance=square-sum*sum/n;
    if variance<=n*p.texture{return Ok(None);}
    Ok(Some(ReferencePatch{luma:lumas,sum,variance}))
}
fn score_reference(reference:&ReferencePatch,from:View<'_>,to:View<'_>,xy:[f64;2],sample_model:Match,
    p:Numerics,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.charge(u64::try_from(reference.luma.len())?.checked_mul(96).ok_or("E_LIMIT: stereo bound-plane score cost")?,c)?;
    let n=reference.luma.len()as f64;
    let(mut sy,mut syy,mut sxy)=(0.,0.,0.);
    let mut i=0;
    for dy in -p.radius..=p.radius{for dx in -p.radius..=p.radius{
        let d=[f64::from(dx),f64::from(dy)];
        let [x,y]=[xy[0]+d[0],xy[1]+d[1]];
        let original=reference.luma[i];i+=1;
        // An actual triangulated plane has affine inverse depth, rather
        // than assigning every sample its central metric depth.
        let relative=1.+(sample_model.slopes[0]*d[0]+sample_model.slopes[1]*d[1])/f64::from(p.radius);
        if relative<=0.||!relative.is_finite(){return Ok(None);}
        let Some(q)=to.camera.project(from.camera.unproject(x,y,sample_model.depth/relative))else{return Ok(None);};
        let Some(z)=sample(to.image,q,p.alpha)else{return Ok(None);};
        sy+=z;syy+=z*z;sxy+=original*z;
    }}
    let vy=syy-sy*sy/n;
    if vy<=n*p.texture{return Ok(None);}
    let result=((sxy-reference.sum*sy/n)/libm::sqrt(reference.variance*vy)).clamp(-1.,1.);
    Ok(result.is_finite().then_some(result))
}
fn score(from:View<'_>,to:View<'_>,xy:[f64;2],sample_model:Match,p:Numerics,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.with_live_scope(|b|{
        let Some(reference)=reference_patch(from,xy,p,b,c)?else{return Ok(None);};
        score_reference(&reference,from,to,xy,sample_model,p,b,c)
    })
}
#[derive(Clone,Copy)]
struct Match{depth:f64,correlation:f64,slopes:[f64;2]}
fn best(from:View<'_>,to:View<'_>,xy:[f64;2],range:[f64;2],p:Numerics,scores:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Match>>{
    b.with_live_scope(|b|{
    let Some(reference)=reference_patch(from,xy,p,b,c)?else{return Ok(None);};
    let near=1./range[0];let step=(near-1./range[1])/(p.width-1)as f64;
    let depth=|sample:f64|1./(near-step*sample);
    let at=|i:usize|if p.slope_samples==1{0.}else{p.slope_limit*(2.*i as f64/(p.slope_samples-1)as f64-1.)};
    let mut index=0usize;let mut optimum=Match{depth:range[0],correlation:f64::NEG_INFINITY,slopes:[0.;2]};
    for (i,s) in scores.iter_mut().enumerate(){
        let mut plane=Match{depth:depth(i as f64),correlation:f64::NEG_INFINITY,slopes:[0.;2]};
        for x in 0..p.slope_samples{for y in 0..p.slope_samples{
            let candidate=Match{correlation:0.,slopes:[at(x),at(y)],..plane};
            let quality=score_reference(&reference,from,to,xy,candidate,p,b,c)?.unwrap_or(f64::NEG_INFINITY);
            if quality>plane.correlation{plane=Match{correlation:quality,..candidate};}
        }}
        // Compare distinct metric depths at the same granted slope-search
        // fidelity. Rejecting on the coarse grid first can discard a real
        // slanted surface before its slope has ever been refined. Refining
        // only the winner would instead give it unfair evidence over rivals.
        if plane.correlation.is_finite()&&p.slope_samples>1{
            let mut slope_step=p.slope_limit/(p.slope_samples-1)as f64;
            for _ in 0..p.refinement{
                let prior=plane;
                for dx in -1..=1{for dy in -1..=1{
                    if (dx,dy)==(0,0){continue;}
                    let slopes=[prior.slopes[0]+f64::from(dx)*slope_step,prior.slopes[1]+f64::from(dy)*slope_step];
                    if slopes.iter().any(|v|v.abs()>p.slope_limit){continue;}
                    let candidate=Match{correlation:0.,slopes,..prior};
                    if let Some(quality)=score_reference(&reference,from,to,xy,candidate,p,b,c)?.filter(|v|*v>plane.correlation){
                        plane=Match{correlation:quality,..candidate};
                    }
                }}
                slope_step*=0.5;
            }
        }
        *s=plane.correlation;
        if plane.correlation>optimum.correlation{index=i;optimum=plane;}
    }
    if index==0||index==p.width-1||optimum.correlation<p.correlation{return Ok(None);}
    let distinguished=scores.iter().enumerate().filter(|(i,_)|i.abs_diff(index)>1)
        .map(|(_,x)|*x).fold(f64::NEG_INFINITY,f64::max);
    if !distinguished.is_finite()||optimum.correlation-distinguished<p.margin{return Ok(None);}
    let left=scores[index-1];let right=scores[index+1];let denominator=left+right-2.*optimum.correlation;
    let shift=if denominator.is_finite()&&denominator<0.{(0.5*(left-right)/denominator).clamp(-0.5,0.5)}else{0.};
    let mut centre=index as f64;
    let refined=Match{depth:depth(centre+shift),..optimum};
    if let Some(quality)=score_reference(&reference,from,to,xy,refined,p,b,c)?.filter(|v|*v>=optimum.correlation){
        centre+=shift;optimum=Match{correlation:quality,..refined};
    }
    let mut slope_step=p.slope_limit/(p.slope_samples.saturating_sub(1).max(1)as f64);
    let mut depth_step=0.25;
    for _ in 0..p.refinement{
        let (prior,prior_centre)=(optimum,centre);
        for dz in -1..=1{for dx in -1..=1{for dy in -1..=1{
            if (dx,dy,dz)==(0,0,0){continue;}
            let coordinate=prior_centre+f64::from(dz)*depth_step;
            if (coordinate-index as f64).abs()>1.{continue;}
            let slopes=[prior.slopes[0]+f64::from(dx)*slope_step,prior.slopes[1]+f64::from(dy)*slope_step];
            if slopes.iter().any(|v|v.abs()>p.slope_limit){continue;}
            let candidate=Match{depth:depth(coordinate),correlation:0.,slopes};
            if let Some(quality)=score_reference(&reference,from,to,xy,candidate,p,b,c)?.filter(|v|*v>optimum.correlation){
                centre=coordinate;optimum=Match{correlation:quality,..candidate};
            }
        }}}
        depth_step*=0.5;slope_step*=0.5;
    }
    Ok(Some(optimum))
    })
}
const MAX_STEREO_VIEWS:usize=8;
#[derive(Clone,Copy)]
struct Pair{ordinal:usize,match_:[Match;2],pixel:[f64;2]}
#[derive(Clone,Copy)]
struct Sample{position:V3,uv:[f64;2],metric_depth:f64,correlation:f64,left_pixel:[i32;2],
              support:[Option<Pair>;MAX_STEREO_VIEWS],span_metres:f64}
fn observe_pair(a:View<'_>,other:View<'_>,ordinal:usize,xy:[f64;2],range:[f64;2],reverse_range:[f64;2],
                p:Numerics,scores:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Pair>>{
    let Some(forward)=best(a,other,xy,range,p,scores,b,c)?else{return Ok(None);};
    let point=a.camera.unproject(xy[0],xy[1],forward.depth);
    let Some(pixel)=other.camera.project(point)else{return Ok(None);};
    if pixel[0]<0.||pixel[1]<0.||pixel[0]>=f64::from(other.image.width())||pixel[1]>=f64::from(other.image.height()){
        return Ok(None);
    }
    let Some(reverse)=best(other,a,pixel,reverse_range,p,scores,b,c)?else{return Ok(None);};
    let back=other.camera.unproject(pixel[0],pixel[1],reverse.depth);
    let Some(forth)=a.camera.project(back)else{return Ok(None);};
    if (forth[0]-xy[0]).hypot(forth[1]-xy[1])>p.reciprocal_pixels||length(sub(back,point))>p.reciprocal_metres{
        return Ok(None);
    }
    Ok(Some(Pair{ordinal,match_:[forward,reverse],pixel}))
}
// The relation is complete-link in metric ray position, not chaining near
// neighbours across distinct surfaces. Tied competing supported windows leave
// a missing observation instead of silently adopting the first projection.
fn coherent_cluster(candidates:&mut [Pair],minimum:usize,span_metres:f64,ray_scale:f64)->Option<(Pair,usize,usize,f64)>{
    candidates.sort_by(|a,b|a.match_[0].depth.total_cmp(&b.match_[0].depth).then(a.ordinal.cmp(&b.ordinal)));
    let (mut biggest,mut chosen,mut tied)=(0,None,false);
    for lo in 0..candidates.len(){
        let mut hi=lo+1;
        while hi<candidates.len()&&(candidates[hi].match_[0].depth-candidates[lo].match_[0].depth)*ray_scale<=span_metres{hi+=1;}
        if hi-lo>biggest{biggest=hi-lo;chosen=Some((lo,hi));tied=false;}
        else if hi-lo==biggest{tied=true;}
    }
    if tied||biggest<minimum{return None;}
    let (lo,hi)=chosen?;
    let span=(candidates[hi-1].match_[0].depth-candidates[lo].match_[0].depth)*ray_scale;
    Some((candidates[lo+(hi-lo-1)/2],lo,hi,span))
}
#[derive(Clone,Copy)]
struct SurfaceCandidate{face:[usize;3],normal:V3,captured:usize,confidence:f64,extent:f64}
fn triangle_contact(face:[usize;3],observed:&[Option<Sample>],a:View<'_>,z:View<'_>,
    additional:&[(RgbaImage,Camera,[f64;2])],p:Numerics,minimum:usize,interior:bool,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<SurfaceCandidate>>{
    b.charge(144,c)?;
    let [Some(x),Some(y),Some(z_)]=face.map(|i|observed[i])else{return Ok(None);};
    let points=[x,y,z_];
    let extent=[length(sub(x.position,y.position)),length(sub(y.position,z_.position)),length(sub(z_.position,x.position))]
        .into_iter().fold(0.,f64::max);
    let (near,far)=points.iter().fold((f64::INFINITY,0f64),|(low,high),p|(low.min(p.metric_depth),high.max(p.metric_depth)));
    if !extent.is_finite()||extent>p.edge||far>p.depth_ratio*near{return Ok(None);}
    let mut normal=cross(sub(y.position,x.position),sub(z_.position,x.position));
    if length(normal)<=1.0e-16{return Ok(None);}
    let support=points.iter().fold((1u16<<MAX_STEREO_VIEWS)-1,|acc,point|acc&point.support.iter().enumerate()
        .fold(0u16,|bits,(i,v)|bits|((v.is_some() as u16)<<i)));
    if (support.count_ones()as usize)<minimum{return Ok(None);}
    let mut captured=support.count_ones()as usize;
    let mut confidence=points.iter().map(|p|p.correlation).fold(1.,f64::min);
    if interior{
        // The reciprocal correspondences supply a triangle, but no claimed
        // interior geometry unless the actually projected plane also predicts
        // source texture at the independently sampled fractional centroid.
        let center=scale(add(add(x.position,y.position),z_.position),1./3.);
        let Some(uv)=a.camera.project(center)else{return Ok(None);};
        let depth=dot(a.camera.left[2],center)+a.camera.right[2];
        let basis=[x.left_pixel,y.left_pixel,z_.left_pixel].map(|p|p.map(f64::from));
        let [left,u,v]=basis;
        let delta=[[u[0]-left[0],u[1]-left[1]],[v[0]-left[0],v[1]-left[1]]];
        let determinant=delta[0][0]*delta[1][1]-delta[0][1]*delta[1][0];
        if determinant==0.||depth<=0.||!depth.is_finite(){return Ok(None);}
        let y1=y.metric_depth.recip()-x.metric_depth.recip();
        let z1=z_.metric_depth.recip()-x.metric_depth.recip();
        let exact=[(y1*delta[1][1]-z1*delta[0][1])/determinant,
            (delta[0][0]*z1-delta[1][0]*y1)/determinant];
        let sample=Match{depth,correlation:0.,slopes:exact.map(|v|v*depth*f64::from(p.radius))};
        captured=0;
        for ordinal in 0..=additional.len(){
            if support&(1<<ordinal)==0{continue;}
            let target=if ordinal==0{z}else{
                let (image,camera,_)=&additional[ordinal-1];View{image,camera:*camera}
            };
            if let Some(q)=score(a,target,uv,sample,p,b,c)?.filter(|v|*v>=p.correlation){
                captured+=1;confidence=confidence.min(q);
            }
        }
        if captured<minimum{return Ok(None);}
    }
    let mut exact=face;
    if dot(normal,sub(a.camera.origin,x.position))<0.{exact.swap(1,2);normal=scale(normal,-1.);}
    Ok(Some(SurfaceCandidate{face:exact,normal,captured,confidence,extent}))
}
fn observe_independent(asset:&[V3],faces:&[[usize;3]],held:&Value,limits:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let camera=Camera::new(&held["projection"])?;
    let width=cap(held,"width")?;let height=cap(held,"height")?;let pixels=width.checked_mul(height).ok_or("E_LIMIT: independent stereo original extent")?;
    let maximum=cap(limits,"maximumIndependentDepthPixels")?;
    if pixels>maximum{return Err("E_LIMIT: independent stereo depth raster extent".into());}
    let depth=held["depth"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: complete original held-out depth")?;
    let mask=held["valid"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: complete original held-out coverage")?;
    let sigma=held["sigma"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: original held-out depth uncertainty")?;
    let error=real(&limits["maximumIndependentErrorSigma"])?;
    let required=cap(limits,"minimumIndependentSamples")?;
    let fraction=real(&limits["minimumIndependentCoverage"])?;
    if error<=0.||fraction<=0.||fraction>1.{return Err("E_TYPE: independent metric stereo tolerances".into());}
    b.with_live_scope(|b|{
        use crate::native_geometry::{Bvh,Interval,Ray};
        let index=Bvh::build(faces.len(),8,|i|{
            let [a,z,q]=faces[i].map(|j|asset.get(j).copied());
            Ok([a.ok_or("E_GEOMETRY: independent stereo face incidence")?,
                z.ok_or("E_GEOMETRY: independent stereo face incidence")?,
                q.ok_or("E_GEOMETRY: independent stereo face incidence")?])
        },b,c)?;
        let mut evidence=0usize;let mut observed=0usize;let mut maximum_error=0f64;
        for i in 0..pixels{
            b.charge(1,c)?;
            if !mask[i].as_bool().ok_or("E_EVIDENCE: original held-out validity")?{continue;}
            let z=real(&depth[i])?;let uncertainty=real(&sigma[i])?;
            if z<=0.||uncertainty<=0.{return Err("E_EVIDENCE: original held-out positive metric range and uncertainty".into());}
            evidence+=1;
            let ray=Ray{origin:camera.origin,direction:camera.ray((i%width)as f64,(i/width)as f64)};
            if let Some(hit)=index.closest(ray,Interval::open(0.,f64::INFINITY),&[],b,c)?{
                observed+=1;
                // Receipt uses the conservative directed end of the exact
                // nearest radial interval, not a centered float approximation.
                let difference=hit.parameter_bounds.into_iter().map(|t|(t-z).abs()).fold(0.,f64::max);
                let upper=|v:f64|if v.is_finite(){f64::from_bits(v.to_bits()+1)}else{v};
                let bound=if difference==0.{0.}else{upper(upper(difference)/uncertainty)};
                if !bound.is_finite(){return Err("E_VERIFICATION: nonfinite independent stereo depth error bound".into());}
                maximum_error=maximum_error.max(bound);
            }
        }
        if observed<required||(observed as f64)<(evidence as f64)*fraction||maximum_error>error{
            return Err("E_VERIFICATION: original held-out stereo first-hit coverage or metric residual".into());
        }
        Ok(json!({"state":"independent-original-depth-first-hits","actualVisibleDepthCount":evidence,
            "hitCount":observed,"maximumErrorSigma":maximum_error,"heldoutUsedForFitting":false,
            "triangleOrder":"exact-nearest-original-depth-bvh","usedOutwardMetricBounds":true}))
    })
}
fn image(raw:&[u8],pixels:usize,b:&mut Budget,c:&AtomicBool)->Result<RgbaImage>{
    let file=image::guess_format(raw)?;
    if !matches!(file,image::ImageFormat::Png|image::ImageFormat::Jpeg|image::ImageFormat::WebP){
        return Err("E_CAPABILITY: supported actual calibrated stereo raster".into());
    }
    crate::owned_video::decode_image(raw,file,pixels,pixels,None,b,c)
}
fn encoded(v:&Value,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<u8>>{
    let octets=v.get("nativeBytes").unwrap_or(v).as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_LIMIT: actual original calibrated stereo raster bytes")?;
    b.reserve(u64::try_from(octets.len())?)?;let mut raw=Vec::new();raw.try_reserve_exact(octets.len())?;
    for chunk in octets.chunks(65536){
        b.charge(u64::try_from(chunk.len())?,c)?;
        for octet in chunk{raw.push(u8::try_from(octet.as_u64().ok_or("E_TYPE: original stereo octet")?)?);}
    }
    Ok(raw)
}
fn hash(raw:&[u8],b:&mut Budget,c:&AtomicBool)->Result<String>{
    let mut h=Sha256::new();for chunk in raw.chunks(65536){b.charge(u64::try_from(chunk.len())?,c)?;h.update(chunk);}
    Ok(format!("{:x}",h.finalize()))
}

// The collection binds these separately surveyed metric observations to the
// exact original image. Projective fitting therefore does not presume that a
// missing camera, metric scale, or the unseen reconstructed surface is known.
fn observed_camera(projection:&Value,anchor:&Value,sha:&str,frame:&Value,extent:[u32;2],settings:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<(Camera,Value)>{
    if anchor.is_null(){
        let camera=Camera::new(projection)?;
        b.reserve(4096)?;
        return Ok((camera,json!({"sourceSha256":sha,"authority":"signed-precalibrated-projection"})));
    }
    let policy=&settings["surveyedCamera"];
    if !projection.is_null()||policy.is_null()||anchor["schema"]!="asterion.surveyed-stereo-camera-anchors/1"||
        anchor["sourceSha256"]!=sha||anchor["frame"]!=*frame||anchor["lengthUnit"]!="m"||
        anchor["imageOrigin"]!="top-left-pixel-centers"||anchor["extent"]!=json!(extent){
        return Err("E_EVIDENCE: surveyed stereo camera must bind exactly one original calibration, image and metric frame".into());
    }
    let fit=&anchor["fitting"];let held=&anchor["heldout"];
    let rows=fit.as_array().ok_or("E_EVIDENCE: actual stereo-camera fitting observations")?;
    let check=held.as_array().ok_or("E_EVIDENCE: independent stereo-camera verification observations")?;
    let maximum=cap(policy,"maximumAnchors")?;
    let count=rows.len().checked_add(check.len()).filter(|n|*n>0&&*n<=maximum)
        .ok_or("E_LIMIT: measured stereo-camera anchor population")?;
    let (camera,summary)=b.with_live_scope(|b|->Result<(Camera,Value)>{
        b.reserve(u64::try_from(count)?.checked_mul(768).ok_or("E_LIMIT: separately surveyed stereo-camera identities")?)?;
        let mut ids=std::collections::BTreeSet::new();
        let mut points=std::collections::BTreeSet::new();
        let mut pixels=std::collections::BTreeSet::new();
        let key=|n:f64|if n==0.{0}else{n.to_bits()};
        for sample in rows.iter().chain(check){
            b.charge(128,c)?;
            let id=sample["surveyAnchor"].as_str().filter(|s|!s.is_empty()&&s.len()<=512).ok_or("E_EVIDENCE: stable surveyed anchor identity")?;
            let p=finite_row::<3>(&sample["point"])?;let uv=finite_row::<2>(&sample["image"])?;
            if uv.into_iter().zip(extent).any(|(v,n)|v<0.||v>=f64::from(n))||
                !ids.insert(id)||!points.insert(p.map(key))||!pixels.insert(uv.map(key)){
                return Err("E_EVIDENCE: camera fitting and held-out anchors overlap or leave the actual original raster".into());
            }
        }
        let fitted=crate::native_program::camera_fit::fit(fit,held,"perspective",policy,b,c)?;
        if fitted["state"]!="fitted"{return Err("E_UNACCEPTED: actual held-out surveyed observations did not establish the camera mapping".into());}
        let matrix=fitted["matrix"].as_array().filter(|m|m.len()==3).ok_or("E_NUMERIC: solved stereo camera extent")?;
        let mut rows=[finite_row::<4>(&matrix[0])?,finite_row::<4>(&matrix[1])?,finite_row::<4>(&matrix[2])?];
        let physical_denominator=length([rows[2][0],rows[2][1],rows[2][2]]);
        if physical_denominator<=0.||!physical_denominator.is_finite(){return Err("E_NUMERIC: solved stereo camera metric denominator".into());}
        for row in &mut rows{for x in row{*x/=physical_denominator;}}
        let camera=Camera::new(&json!(rows))?;
        let summary=json!({"sourceSha256":sha,"authority":"signed-surveyed-metric-anchors","projection":rows,
            "fittingAnchorCount":fit.as_array().map_or(0,Vec::len),"heldoutAnchorCount":check.len(),
            "fitRmsSigma":fitted["fitRmsSigma"],"heldoutRmsSigma":fitted["heldoutRmsSigma"],
            "heldoutUsedToFitCamera":false,"independentShapeDepthQualifiedByCalibration":false});
        Ok((camera,summary))
    })?;
    b.reserve(4096)?;
    Ok((camera,summary))
}

// Calibrate a new original in the metric frame of two already admitted
// originals. Pixel correspondences are signed observations, not world
// coordinates. Reconstruct the anchors from the real seed pixels and check
// the newly fitted camera against the withheld, disjoint correspondence set.
fn transferred_camera(entry:&Value,target:&RgbaImage,sha:&str,frame:&Value,hashes:&[String;2],
    seeds:[View<'_>;2],ranges:[[f64;2];2],p:Numerics,settings:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Camera,Value)>{
    let evidence=&entry["transferCamera"];
    let policy=&settings["stereoTransfer"];
    let fit_policy=&settings["surveyedCamera"];
    if policy.is_null()||fit_policy.is_null()||!entry["projection"].is_null()||!entry["surveyedCamera"].is_null()||
        evidence["schema"]!="asterion.stereo-original-camera-transfer/1"||evidence["sourceSha256"]!=sha||
        evidence["seedSourceSha256"]!=json!(hashes)||evidence["frame"]!=*frame||
        evidence["extent"]!=json!([target.width(),target.height()]){
        return Err("E_EVIDENCE: transfer camera names the actual third original and both metric reference originals".into());
    }
    let seed_tolerance=real(&policy["maximumSeedReprojectionPixels"])?;
    if seed_tolerance<=0.||seed_tolerance>p.reciprocal_pixels{
        return Err("E_RANGE: transfer seed reprojection bound cannot exceed stereo reciprocity".into());
    }
    let auto=evidence["automaticFitting"]==true;
    if !evidence["automaticFitting"].is_null()&&!auto{
        return Err("E_TYPE: automatic support from original pixels or signed fitting rows".into());
    }
    let automatic_policy=&policy["automaticOriginalFeatures"];
    let fitting=if auto{
        if !evidence["fitting"].is_null()||automatic_policy.is_null(){
            return Err("E_EVIDENCE: automatic support needs separate signed feature and target localization policy".into());
        }
        &[][..]
    }else{
        evidence["fitting"].as_array().ok_or("E_EVIDENCE: transfer fitting correspondence rows")?.as_slice()
    };
    let held=evidence["heldout"].as_array().ok_or("E_EVIDENCE: disjoint transfer held-out correspondence rows")?;
    let limit=cap(fit_policy,"maximumAnchors")?;
    let count=if auto{limit}else{fitting.len().checked_add(held.len()).filter(|n|*n<=limit).ok_or("E_LIMIT: transfer anchors")?};
    let least_fit=cap(fit_policy,"minimumFitAnchors")?;
    if held.len()>limit.saturating_sub(least_fit)||held.len()<cap(fit_policy,"minimumHeldoutAnchors")?{
        return Err("E_EVIDENCE: support-view transfer requires a separate complete withheld correspondence cohort".into());
    }
    let min_sine=real(&policy["minimumTriangulationSine"])?;
    if !(0. ..1.).contains(&min_sine)||min_sine==0.{return Err("E_RANGE: nondegenerate camera transfer rays".into());}
    let (camera,receipt)=b.with_live_scope(|b|->Result<(Camera,Value)>{
        let held_bytes=u64::try_from(count)?.checked_mul(4096)
            .and_then(|n|n.checked_add((p.width as u64).checked_mul(8)?)).ok_or("E_LIMIT: camera transfer scratch")?;
        b.reserve(held_bytes)?;
        let mut scores=vec![0.;p.width];
        let mut seen_ids=std::collections::BTreeSet::new();
        let mut pixel_sets:[std::collections::BTreeSet<[u64;2]>;3]=std::array::from_fn(|_|std::collections::BTreeSet::new());
        let mut points=[Vec::new(),Vec::new()];
        let mut held_patches=Vec::new();
        let mut max_seed_error:f64=0.;
        let mut min_observed_sine:f64=1.;
        for (partition,rows) in [fitting,held.as_slice()].into_iter().enumerate(){
            for row in rows{
                b.charge(896,c)?;
                let id=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: exact transfer anchor identity")?;
                if !seen_ids.insert(id){return Err("E_EVIDENCE: support-view transfer reuses one fitting/held-out anchor".into());}
                let u=finite_row::<2>(&row["leftPixel"])?;
                let v=finite_row::<2>(&row["rightPixel"])?;
                let w=finite_row::<2>(&row["targetPixel"])?;
                let sigma=finite_row::<2>(&row["targetSigmaPixels"])?;
                for ((xy,pixels),image) in [u,v,w].into_iter().zip(&mut pixel_sets).zip([seeds[0].image,seeds[1].image,target]){
                    if [xy[0],xy[1]].into_iter().any(|x|x<0.)||
                        !pixels.insert(xy.map(|x|if x==0.{0}else{x.to_bits()}))||sample(image,xy,p.alpha).is_none(){
                        return Err("E_EVIDENCE: support-view transfer duplicates or leaves original opaque raster coordinates".into());
                    }
                }
                if sigma.iter().any(|v|*v<=0.){return Err("E_RANGE: positive measured transfer target pixel uncertainty".into());}
                let left_ray=seeds[0].camera.ray(u[0],u[1]);
                let right_ray=seeds[1].camera.ray(v[0],v[1]);
                let denom=length(left_ray)*length(right_ray);
                let sine=length(cross(left_ray,right_ray))/denom;
                if !sine.is_finite()||sine<min_sine{return Err("E_EVIDENCE: support-view transfer seed rays have inadequate metric leverage".into());}
                min_observed_sine=min_observed_sine.min(sine);
                let pair=observe_pair(seeds[0],seeds[1],0,u,ranges[0],ranges[1],p,&mut scores,b,c)?
                    .ok_or("E_EVIDENCE: transfer anchor has no unambiguous original reciprocal patch")?;
                let discrepancy=(pair.pixel[0]-v[0]).hypot(pair.pixel[1]-v[1]);
                if !discrepancy.is_finite()||discrepancy>seed_tolerance{
                    return Err("E_EVIDENCE: signed transfer correspondence disagrees with actual reciprocal seed pixels".into());
                }
                max_seed_error=max_seed_error.max(discrepancy);
                let point=seeds[0].camera.unproject(u[0],u[1],pair.match_[0].depth);
                points[partition].push(json!({"surveyAnchor":id,"point":point,"image":w,"sigma":sigma}));
                if partition==1{held_patches.push((u,pair.match_[0]));}
            }
        }
        if auto{
            let sigma=finite_row::<2>(&automatic_policy["targetSigmaPixels"])?;
            if sigma.iter().any(|v|*v<0.5){
                return Err("E_RANGE: automatic rounded original targets need at least half-pixel localization uncertainty".into());
            }
            let left_hold=held.iter().map(|row|finite_row::<2>(&row["leftPixel"])).collect::<Result<Vec<_>>>()?;
            let right_hold=held.iter().map(|row|finite_row::<2>(&row["rightPixel"])).collect::<Result<Vec<_>>>()?;
            let target_hold=held.iter().map(|row|finite_row::<2>(&row["targetPixel"])).collect::<Result<Vec<_>>>()?;
            let found=calibrated_pair::matching_pixels([seeds[0].image,target],automatic_policy,p,
                [&left_hold,&target_hold],limit-held.len(),b,c)?;
            let exclusion=f64::from(p.radius)*2.+2.;
            for (i,[u,w]) in found.into_iter().enumerate(){
                b.charge(896+u64::try_from(right_hold.len())?.saturating_mul(16),c)?;
                let Some(pair)=observe_pair(seeds[0],seeds[1],0,u,ranges[0],ranges[1],p,&mut scores,b,c)?else{continue;};
                let v=pair.pixel;
                if right_hold.iter().any(|q|(q[0]-v[0]).abs()<exclusion&&(q[1]-v[1]).abs()<exclusion)||
                    !pixel_sets[1].insert(v.map(|x|if x==0.{0}else{x.to_bits()})){continue;}
                let a=seeds[0].camera.ray(u[0],u[1]);let z=seeds[1].camera.ray(v[0],v[1]);
                let sine=length(cross(a,z))/(length(a)*length(z));
                if !sine.is_finite()||sine<min_sine{continue;}
                let id=format!("original-matched:{}:{i}",sha);
                if seen_ids.contains(id.as_str()){return Err("E_EVIDENCE: independent original support holdout identity collision".into());}
                min_observed_sine=min_observed_sine.min(sine);
                points[0].push(json!({"surveyAnchor":id,"point":seeds[0].camera.unproject(u[0],u[1],pair.match_[0].depth),
                    "image":w,"sigma":sigma}));
            }
            if points[0].len()<least_fit{return Err("E_UNACCEPTED: insufficient unique original support anchors with reciprocal metric depth".into());}
        }
        let packet=json!({"schema":"asterion.surveyed-stereo-camera-anchors/1","sourceSha256":sha,"frame":frame,
            "lengthUnit":"m","imageOrigin":"top-left-pixel-centers","extent":[target.width(),target.height()],
            "fitting":points[0],"heldout":points[1]});
        let (camera,mut result)=observed_camera(&Value::Null,&packet,sha,frame,
            [target.width(),target.height()],settings,b,c)?;
        let view=View{image:target,camera};
        let mut minimum_agreement:f64=1.;
        for (xy,model) in held_patches{
            let agreement=score(seeds[0],view,xy,model,p,b,c)?.filter(|v|*v>=p.correlation)
                .ok_or("E_UNACCEPTED: transferred camera does not reopen original held-out target texture")?;
            minimum_agreement=minimum_agreement.min(agreement);
        }
        result["authority"]=json!(if auto{"automatically-observed-original-correspondences-with-verified-metric-seed-cameras"}
            else{"signed-original-correspondences-with-verified-metric-seed-cameras"});
        result["automaticTargetUncertaintyFromSignedPolicy"]=json!(auto);
        result["seedSourceSha256"]=json!(hashes);
        result["minimumObservedTriangulationSine"]=json!(min_observed_sine);
        result["maximumReciprocalSeedPixelError"]=json!(max_seed_error);
        result["minimumHeldOutOriginalPatchAgreement"]=json!(minimum_agreement);
        result["heldOutAnchorsInCameraSolve"]=json!(false);
        result["metricGaugeFromAdmittedOriginals"]=json!(true);
        Ok((camera,result))
    })?;
    b.reserve(8192)?;
    Ok((camera,receipt))
}

// If just one original camera is calibrated, its independently registered
// first-hit depth supplies metric anchors. The second original does not need
// a surveyed camera or fabricated 3D points.
fn depth_registered_camera(a:View<'_>,target:&RgbaImage,sha:&[String;2],frame:&Value,
    depth_transfer:&Value,packet:&Value,p:Numerics,settings:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Camera,Value)>{
    let policy=&settings["depthTransfer"];
    let fitter=&settings["surveyedCamera"];
    let depth=&packet["value"];
    if policy.is_null()||fitter.is_null()||depth_transfer["schema"]!="asterion.rgbd-original-camera-transfer/1"||
        depth_transfer["sourceSha256"]!=sha[1]||depth_transfer["seedColorSha256"]!=sha[0]||
        depth_transfer["seedDepthSha256"]!=packet["originalSha256"]||depth_transfer["frame"]!=*frame||
        depth_transfer["extent"]!=json!([target.width(),target.height()])||
        depth["schema"]!="asterion.depth-observations/1"||depth["measurementState"]!="source-asserted-measured"||
        depth["frame"]!=*frame||depth["lengthUnit"]!="m"||depth["depthConvention"]!="projective-denominator"||
        depth["imageOrigin"]!="top-left-pixel-centers"||depth["registeredColorSha256"]!=sha[0]||
        depth["independentPartition"]["role"]=="heldout"{
        return Err("E_EVIDENCE: transfer requires original aligned color/depth for its fitting gauge, not verification depth".into());
    }
    let aligned=Camera::new(&depth["projection"])?;
    if aligned.left!=a.camera.left||aligned.right!=a.camera.right{
        return Err("E_EVIDENCE: measured depth and seed color do not use the same exact registered pixel projection".into());
    }
    let w=cap(depth,"width")?;let h=cap(depth,"height")?;
    let maximum_pixels=cap(policy,"maximumRegisteredDepthPixels")?;
    let pixels=w.checked_mul(h).filter(|n|*n<=maximum_pixels)
        .ok_or("E_LIMIT: actual registered seed depth extent")?;
    if [w,h]!=[a.image.width() as usize,a.image.height() as usize]{
        return Err("E_EVIDENCE: depth extent is not the selected original seed image".into());
    }
    let z=depth["depth"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: entire registered original depth census")?;
    let quality=depth["sigma"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: original registered depth uncertainty census")?;
    let valid=depth["valid"].as_array().filter(|v|v.len()==pixels).ok_or("E_EVIDENCE: original registered depth validity census")?;
    let maximum=real(&policy["maximumAnchorDepthSigmaMetres"])?;
    if maximum<=0.{return Err("E_RANGE: bounded seed depth uncertainty".into());}
    let held=evidence_rows(&depth_transfer["heldout"])?;
    let fit=evidence_rows(&depth_transfer["fitting"])?;
    let limit=cap(fitter,"maximumAnchors")?;
    let count=held.len().checked_add(fit.len()).filter(|n|*n<=limit).ok_or("E_LIMIT: bounded original depth transfer points")?;
    let (camera,receipt)=b.with_live_scope(|b|->Result<(Camera,Value)>{
        b.reserve(u64::try_from(count)?.checked_mul(4096).ok_or("E_LIMIT: held-out original depth anchor metadata")?)?;
        let mut ids=std::collections::BTreeSet::new();
        let mut positions=std::collections::BTreeSet::new();
        let mut points=[Vec::new(),Vec::new()];
        let mut held_patches=Vec::new();
        let mut largest_sigma:f64=0.;
        let mut patch_policy=p;patch_policy.radius=1;
        for (partition,rows) in [fit,held].into_iter().enumerate(){for row in rows{
            b.charge(896,c)?;
            let id=row["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: stable depth anchor identity")?;
            let xy=finite_row::<2>(&row["seedPixel"])?;
            let target_xy=finite_row::<2>(&row["targetPixel"])?;
            let (x,y)=(xy[0] as usize,xy[1] as usize);
            if [x as f64,y as f64]!=xy||x==0||y==0||x>=w.saturating_sub(1)||y>=h.saturating_sub(1)||
                !ids.insert(id)||!positions.insert((x,y))||sample(target,target_xy,p.alpha).is_none(){
                return Err("E_EVIDENCE: depth transfer needs distinct measured seed pixels and visible original targets".into());
            }
            let mut metric=[[0.;3];3];
            let mut uncertainty=[[0.;3];3];
            for dy in 0..3{for dx in 0..3{
                let i=(y+dy-1)*w+x+dx-1;
                if valid[i]!=true{return Err("E_EVIDENCE: registered original anchor patch has unobserved depth".into());}
                let d=real(&z[i])?;let q=real(&quality[i])?;
                if q<=0.||q>maximum||d<=q{return Err("E_EVIDENCE: registered original anchor uncertainty exceeds policy".into());}
                metric[dy][dx]=d;
                uncertainty[dy][dx]=q;
                largest_sigma=largest_sigma.max(q);
            }}
            let center=metric[1][1];
            let inv=center.recip();
            let slopes=[center*(metric[1][2].recip()-metric[1][0].recip())*0.5,
                center*(metric[2][1].recip()-metric[0][1].recip())*0.5];
            for dy in 0..3{for dx in 0..3{
                let predicted=(inv*(1.+slopes[0]*(dx as f64-1.)+slopes[1]*(dy as f64-1.))).recip();
                let actual=metric[dy][dx];
                if !predicted.is_finite()||predicted<=0.||(predicted-actual).abs()>3.*(uncertainty[dy][dx]+uncertainty[1][1]){
                    return Err("E_EVIDENCE: registered anchor straddles a measured depth discontinuity".into());
                }
            }}
            points[partition].push(json!({"surveyAnchor":id,"point":a.camera.unproject(xy[0],xy[1],center),
                "image":target_xy,"sigma":row["targetSigmaPixels"]}));
            if partition==1{held_patches.push((xy,Match{depth:center,slopes,correlation:0.}));}
        }}
        let observed=json!({"schema":"asterion.surveyed-stereo-camera-anchors/1","sourceSha256":sha[1],"frame":frame,
            "lengthUnit":"m","imageOrigin":"top-left-pixel-centers","extent":[target.width(),target.height()],
            "fitting":points[0],"heldout":points[1]});
        let (camera,mut receipt)=observed_camera(&Value::Null,&observed,&sha[1],frame,
            [target.width(),target.height()],settings,b,c)?;
        let view=View{image:target,camera};
        let mut agreement:f64=1.;
        for (xy,model) in held_patches{
            agreement=agreement.min(score(a,view,xy,model,patch_policy,b,c)?.filter(|v|*v>=p.correlation)
                .ok_or("E_UNACCEPTED: depth-seeded camera cannot reopen actual original held-out target texture")?);
        }
        receipt["authority"]=json!("registered-original-color-and-depth-with-withheld-target-pixels");
        receipt["seedColorSha256"]=json!(sha[0]);
        receipt["seedDepthSha256"]=packet["originalSha256"].clone();
        receipt["maximumObservedSeedDepthSigmaMetres"]=json!(largest_sigma);
        receipt["minimumHeldOutOriginalPatchAgreement"]=json!(agreement);
        Ok((camera,receipt))
    })?;
    b.reserve(8192)?;
    Ok((camera,receipt))
}

fn evidence_rows(value:&Value)->Result<&Vec<Value>>{
    value.as_array().ok_or_else(||"E_EVIDENCE: explicit original camera correspondence partition".into())
}

pub(super) fn reconstruct(inputs:&Value,settings:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|{
        let p=Numerics::new(settings)?;
        let bytes=cap(settings,"maximumOriginalBytes")?;
        let maximum=cap(settings,"maximumRasterPixelsPerView")?;
        let maximum_vertices=cap(settings,"maximumVertices")?;
        let maximum_triangles=cap(settings,"maximumTriangles")?;
        let left=encoded(&inputs["bytes"],bytes,b,c)?;
        let right=encoded(&inputs["rightBytes"],bytes,b,c)?;
        let hashes=[hash(&left,b,c)?,hash(&right,b,c)?];
        let scope=&inputs["calibration"];
        if scope["schema"]!="asterion.calibrated-original-stereo-pair/1"||scope["imageOrigin"]!="top-left-pixel-centers"||
            scope["lengthUnit"]!="m"||scope["frame"].as_str().is_none_or(str::is_empty)||
            scope["component"].as_str().is_none_or(str::is_empty)||scope["sourceSha256"]!=json!(hashes)||hashes[0]==hashes[1]{
            return Err("E_EVIDENCE: actual distinct stereo originals and calibrated metric frame".into());
        }
        let ra=finite_row::<2>(&scope["leftDepthRangeMetres"])?;let rb=finite_row::<2>(&scope["rightDepthRangeMetres"])?;
        if [ra,rb].into_iter().any(|r|r[0]<=0.||r[0]>=r[1]||!r[0].recip().is_finite()){
            return Err("E_EVIDENCE: original calibrated positive depth intervals".into());
        }
        let original_left=image(&left,maximum,b,c)?;let original_right=image(&right,maximum,b,c)?;
        let storage=u64::try_from(left.capacity()+right.capacity())?;drop((left,right));b.release(storage);
        let lens=&settings["measuredLensRectification"];
        let left_map=&scope["leftMeasuredLens"];let right_map=&scope["rightMeasuredLens"];
        let using_lens=!left_map.is_null()||!right_map.is_null();
        if using_lens&&scope["projectionRaster"]!="calibrated-ideal-pixel-centers"{
            return Err("E_EVIDENCE: measured lens transport requires explicitly calibrated ideal working camera coordinates".into());
        }
        if using_lens&&!scope["rightDepthTransfer"].is_null()&&
            (scope["rightDepthTransfer"]["pixelCoordinates"]!="calibrated-ideal-pixel-centers"||
             inputs["registrationDepth"]["value"]["pixelCoordinates"]!="calibrated-ideal-pixel-centers"){
            return Err("E_EVIDENCE: fitting depth and matching landmarks must already share the calibrated ideal image chart".into());
        }
        let (original_left,left_rectification,left_transport)=rectification::rectify(original_left,&hashes[0],&scope["frame"],lens,left_map,p.alpha,b,c)?;
        let (original_right,right_rectification,right_transport)=rectification::rectify(original_right,&hashes[1],&scope["frame"],lens,right_map,p.alpha,b,c)?;
        let (ca,mut left_camera)=observed_camera(&scope["leftProjection"],&scope["leftSurveyedCamera"],&hashes[0],&scope["frame"],
            [original_left.width(),original_left.height()],settings,b,c)?;
        let (cb,mut right_camera)=if !scope["rightRelativePose"].is_null(){
            if !scope["rightProjection"].is_null()||!scope["rightSurveyedCamera"].is_null()||
                !scope["rightDepthTransfer"].is_null()||!inputs["registrationDepth"].is_null(){
                return Err("E_EVIDENCE: relative pose cannot combine multiple fitting authorities".into());}
            calibrated_pair::camera(&scope["rightRelativePose"],View{image:&original_left,camera:ca},&original_right,
                &hashes,&scope["frame"],[ra,rb],p,settings,using_lens,b,c)?
        }else if scope["rightDepthTransfer"].is_null(){
            if !inputs["registrationDepth"].is_null(){
                return Err("E_EVIDENCE: unused depth must not be relabeled as camera or held-out evidence".into());}
            observed_camera(&scope["rightProjection"],&scope["rightSurveyedCamera"],&hashes[1],&scope["frame"],
                [original_right.width(),original_right.height()],settings,b,c)?
        }else{
            if !scope["rightProjection"].is_null()||!scope["rightSurveyedCamera"].is_null(){
                return Err("E_EVIDENCE: select one exact authority for the recovered second camera".into());}
            depth_registered_camera(View{image:&original_left,camera:ca},&original_right,&hashes,&scope["frame"],
                &scope["rightDepthTransfer"],&inputs["registrationDepth"],p,settings,b,c)?
        };
        let required_baseline=real(&settings["minimumBaselineMetres"])?;
        if required_baseline<=0.||length(sub(ca.origin,cb.origin))<required_baseline{return Err("E_EVIDENCE: resolved stereo camera baseline".into());}
        rectification::camera_gauge(&left_rectification,ca)?;
        rectification::camera_gauge(&right_rectification,cb)?;
        if !left_rectification.is_null(){left_camera["measuredLensRectification"]=left_rectification;}
        if !right_rectification.is_null(){right_camera["measuredLensRectification"]=right_rectification;}
        let mut camera_receipts=vec![left_camera,right_camera];
        let a=View{image:&original_left,camera:ca};let z=View{image:&original_right,camera:cb};
        let multiview=&settings["multiView"];
        let maximum_support=if multiview.is_null(){1}else{cap(multiview,"maximumSupportViews")?};
        let minimum_support=if multiview.is_null(){1}else{cap(multiview,"minimumCoherentSources")?};
        let maximum_span=if multiview.is_null(){0.}else{real(&multiview["maximumViewAgreementMetres"])?};
        if maximum_support>MAX_STEREO_VIEWS||minimum_support>maximum_support||
            !multiview.is_null()&&(minimum_support<2||maximum_span<=0.||maximum_span>p.edge){
            return Err("E_TYPE: finite independent original-view stereo consensus bounds".into());
        }
        let additional=inputs.get("supportViews").and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[]);
        if (!inputs["supportViews"].is_null()&&inputs["supportViews"].as_array().is_none())||
            additional.len()+1>maximum_support||additional.len()+1<minimum_support{
            return Err("E_SCOPE: actual calibrated support views do not meet the signed ordinal grant".into());
        }
        let mut seen:std::collections::BTreeSet<String>=hashes.iter().cloned().collect();
        let mut support_images=Vec::with_capacity(additional.len());
        let mut support_transports=Vec::with_capacity(additional.len()+1);
        support_transports.push(right_transport);
        let mut capture_hashes=Vec::with_capacity(additional.len());
        b.reserve(u64::try_from(additional.len())?.checked_mul(4096).ok_or("E_LIMIT: stereo camera states")?)?;
        for entry in additional{
            b.charge(192,c)?;
            let raw=encoded(&entry["bytes"],bytes,b,c)?;
            let sha=hash(&raw,b,c)?;
            if entry["sha256"]!=sha||!seen.insert(sha.clone()){
                return Err("E_EVIDENCE: support-view occurrence must use distinct exact original bytes".into());
            }
            let decoded=image(&raw,maximum,b,c)?;
            if !entry["measuredLens"].is_null()&&(entry["projectionRaster"]!="calibrated-ideal-pixel-centers"||
                !entry["transferCamera"].is_null()){
                return Err("E_EVIDENCE: support lens needs an actual independently calibrated ideal projection".into());
            }
            let (decoded,rectified,transport)=rectification::rectify(decoded,&sha,&scope["frame"],lens,&entry["measuredLens"],p.alpha,b,c)?;
            if entry["extent"]!=json!([decoded.width(),decoded.height()]){return Err("E_EVIDENCE: actual calibrated support original raster extent".into());}
            let (camera,mut receipt)=if entry["transferCamera"].is_null(){
                observed_camera(&entry["projection"],&entry["surveyedCamera"],&sha,&scope["frame"],
                    [decoded.width(),decoded.height()],settings,b,c)?
            }else{
                transferred_camera(entry,&decoded,&sha,&scope["frame"],&hashes,[a,z],[ra,rb],p,settings,b,c)?
            };
            rectification::camera_gauge(&rectified,camera)?;
            if !rectified.is_null(){receipt["measuredLensRectification"]=rectified;}
            camera_receipts.push(receipt);
            if length(sub(ca.origin,camera.origin))<required_baseline||length(sub(cb.origin,camera.origin))<required_baseline||
                support_images.iter().any(|(_,earlier,_):&(RgbaImage,Camera,[f64;2])|length(sub(earlier.origin,camera.origin))<required_baseline){
                return Err("E_EVIDENCE: original support captures must add a separate resolved metric camera baseline".into());
            }
            let range=finite_row::<2>(&entry["depthRangeMetres"])?;
            if range[0]<=0.||range[0]>=range[1]||!range[0].recip().is_finite(){
                return Err("E_EVIDENCE: actual calibrated support capture depth interval".into());
            }
            let compressed=u64::try_from(raw.capacity())?;drop(raw);b.release(compressed);
            support_images.push((decoded,camera,range));support_transports.push(transport);capture_hashes.push(sha);
        }

        if scope["leftExtent"]!=json!([a.image.width(),a.image.height()])||
            scope["rightExtent"]!=json!([z.image.width(),z.image.height()]){
            return Err("E_EVIDENCE: calibrated original presentation raster extent".into());
        }
        let spacing=cap(settings,"sampleSpacingPixels")?;
        let margin=usize::try_from(p.radius)?;let w=a.image.width()as usize;let h=a.image.height()as usize;
        let columns=w.saturating_sub(2*margin).div_ceil(spacing);
        let rows=h.saturating_sub(2*margin).div_ceil(spacing);
        let count=columns.checked_mul(rows).filter(|n|columns>=2&&rows>=2&&*n<=maximum_vertices).ok_or("E_LIMIT: actual bounded stereo sampling grid")?;
        b.reserve(u64::try_from(count)?.checked_mul(1280).and_then(|n|n.checked_add((p.width as u64)*8))
            .ok_or("E_LIMIT: live stereo reconstruction samples and incidence")?)?;
        let mut matches=Vec::with_capacity(count);let mut scores=vec![0.;p.width];
        let mut candidates=Vec::with_capacity(1+support_images.len());
        for row in 0..rows{for column in 0..columns{
            b.charge(128,c)?;
            let x=i32::try_from(margin+column*spacing)?;let y=i32::try_from(margin+row*spacing)?;
            let xy=[f64::from(x),f64::from(y)];
            candidates.clear();
            if let Some(pair)=observe_pair(a,z,0,xy,ra,rb,p,&mut scores,b,c)?{candidates.push(pair);}
            for (i,(image,camera,range)) in support_images.iter().enumerate(){
                if let Some(pair)=observe_pair(a,View{image,camera:*camera},i+1,xy,ra,*range,p,&mut scores,b,c)?{
                    candidates.push(pair);
                }
            }
            let cluster=coherent_cluster(&mut candidates,minimum_support,maximum_span,length(ca.ray(xy[0],xy[1])));
            matches.push(cluster.map(|(pick,lo,hi,span_metres)|{
                let point=ca.unproject(xy[0],xy[1],pick.match_[0].depth);
                let mut support=[None;MAX_STEREO_VIEWS];let mut correlation:f64=1.;
                for pair in &candidates[lo..hi]{
                    correlation=correlation.min(pair.match_[0].correlation).min(pair.match_[1].correlation);
                    support[pair.ordinal]=Some(*pair);
                }
                let v=(y as f64+0.5)/h as f64;
                Sample{position:point,metric_depth:pick.match_[0].depth,
                    uv:[(x as f64+0.5)/w as f64,if ca.flip_chart_v{1.-v}else{v}],correlation,left_pixel:[x,y],support,span_metres}
            }));
        }}
        let mut faces=Vec::new();
        let independent_interior=match settings.get("verifyTriangularSourceInterior"){
            None=>false,Some(v)=>v.as_bool().ok_or("E_TYPE: explicit original triangular interior observation policy")?,
        };
        let mut normals=vec![[0.;3];count];let mut used=vec![false;count];let mut confirmed_triangles=0usize;
        for row in 0..rows-1{for col in 0..columns-1{
            let i=row*columns+col;
            let [a0,b0,c0,d0]=[i,i+1,i+columns,i+columns+1];
            let mut proposed=[None;4];
            for (slot,face) in [[a0,b0,c0],[b0,d0,c0],[a0,b0,d0],[a0,d0,c0]].into_iter().enumerate(){
                proposed[slot]=triangle_contact(face,&matches,a,z,&support_images,p,minimum_support,independent_interior,b,c)?;
            }
            let rank=|parts:&[Option<SurfaceCandidate>]|{
                parts.iter().flatten().fold((0usize,0usize,0f64,0f64),|(n,coherent,quality,edge),item|
                    (n+1,coherent+item.captured,quality+item.confidence,edge+item.extent))
            };
            let score=|r:(usize,usize,f64,f64),z:(usize,usize,f64,f64)|r.0.cmp(&z.0)
                .then(r.1.cmp(&z.1)).then(r.2.total_cmp(&z.2)).then(z.3.total_cmp(&r.3));
            let chosen=if score(rank(&proposed[..2]),rank(&proposed[2..])).is_lt(){&proposed[2..]}else{&proposed[..2]};
            for picked in chosen.iter().flatten(){
                if faces.len()>=maximum_triangles{return Err("E_LIMIT: complete editable stereo face budget".into());}
                for index in picked.face{used[index]=true;normals[index]=add(normals[index],picked.normal);}
                faces.push(picked.face);confirmed_triangles+=usize::from(independent_interior);
            }
        }}
        if faces.is_empty(){return Err("E_EVIDENCE: no distinguishable reciprocal stereo surface; ambiguous pixels were not filled".into());}
        let appearance=match scope["displayAppearance"].as_str(){
            Some("original-srgb-display-only")=>true,
            None if scope["displayAppearance"].is_null()=>false,
            _=>return Err("E_EVIDENCE: actual enrolled stereo presentation transfer".into()),
        };
        let used_count=used.iter().filter(|v|**v).count();
        let output=used_count.checked_mul(2048+maximum_support*768).and_then(|n|n.checked_add(faces.len().checked_mul(256)?))
            .and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: stereo editable candidate tree")?;
        b.reserve(u64::try_from(output)?)?;
        let mut remap=vec![usize::MAX;count];
        let mut vertices=Vec::with_capacity(used_count);let mut vertex_normals=Vec::with_capacity(used_count);
        let mut uv=Vec::with_capacity(used_count);let mut correspondences=Vec::with_capacity(used_count);
        let mut colors=if appearance{Vec::with_capacity(used_count)}else{Vec::new()};
        for (i,usable) in used.iter().copied().enumerate(){
            b.charge(1,c)?;
            if !usable{continue;}
            let n=length(normals[i]);if !n.is_finite()||n<=0.{return Err("E_GEOMETRY: editable stereo vertex has no resolved facing".into());}
            let hit=matches[i].ok_or("E_INTEGRITY: triangulated texture overlap")?;
            remap[i]=vertices.len();vertices.push(hit.position);vertex_normals.push(scale(normals[i],1./n));uv.push(hit.uv);
            if appearance{
                let [r,g,z,_]=a.image.get_pixel(hit.left_pixel[0]as u32,hit.left_pixel[1]as u32).0;
                let linear=|channel:u8|{let v=f64::from(channel)/255.;
                    if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}};
                colors.push([linear(r),linear(g),linear(z),1.]);
            }
            let observed=hit.support.iter().flatten().map(|pair|{
                let mut row=json!({"viewOrdinal":pair.ordinal,"relativeInverseDepthSlopes":pair.match_.map(|m|m.slopes)});
                if let Some(transport)=support_transports.get(pair.ordinal).and_then(Option::as_ref){
                    row["workingPixel"]=json!(pair.pixel);
                    row["originalSamplingCoordinate"]=json!(transport.distorted(pair.pixel));
                    row["coordinateAuthority"]=json!("mapped through the separately measured original lens");
                }else{row["originalPixel"]=json!(pair.pixel);}
                row
            }).collect::<Vec<_>>();
            let mut correspondence=json!({"leftPixel":hit.left_pixel,"rightPixel":hit.support[0].map(|p|p.pixel),
                "correlation":hit.correlation,"opticalMetricDepthMetres":hit.metric_depth,
                "actualReciprocalSupportViews":observed,"metricRayPositionSpreadMetres":hit.span_metres});
            if let Some(transport)=&left_transport{
                correspondence["leftOriginalSamplingCoordinate"]=json!(transport.distorted(hit.left_pixel.map(f64::from)));
                correspondence["leftPixelCoordinateAuthority"]=json!("ideal working coordinate under the signed original lens");
            }
            if support_transports[0].is_some(){correspondence["rightPixelCoordinateAuthority"]=json!("ideal working coordinate under the signed original lens");}
            correspondences.push(correspondence);
        }
        let regions=if scope["originalSurfaceRegions"].is_null(){None}else{
            if using_lens&&scope["originalSurfaceRegions"]["pixelCoordinates"]!="calibrated-ideal-pixel-centers"{
                return Err("E_EVIDENCE: semantic attachments need explicit measured-lens working raster coordinates".into());
            }
            Some(regions::labels(&scope["originalSurfaceRegions"],&settings["originalSurfaceRegions"],&hashes,
                [[a.image.width(),a.image.height()],[z.image.width(),z.image.height()]],&scope["frame"],
                &matches,&faces,cb,p.reciprocal_pixels,independent_interior,b,c)?)
        };
        for face in &mut faces{for index in face{*index=remap[*index];}}
        let held=&inputs["heldout"];
        let check=if held.is_null(){json!({"state":"missing-independent-original-depth","heldoutUsedForFitting":false})}else{
            if held["schema"]!="asterion.depth-observations/1"||held["measurementState"]!="source-asserted-measured"||
                held["frame"]!=scope["frame"]||held["depthConvention"]!="projective-denominator"||held["imageOrigin"]!=scope["imageOrigin"]||
                held["lengthUnit"]!=scope["lengthUnit"]||held["independentPartition"]["role"]!="heldout"{
                return Err("E_EVIDENCE: independent original metric stereo depth witness".into());
            }
            observe_independent(&vertices,&faces,held,settings,b,c)?
        };
        let mut component=json!({"id":scope["component"],"material":0,"vertices":vertices,"normals":vertex_normals,
            "triangles":faces,"uv":uv,"weights":[],"joint_indices":[],"reconstructionEvidence":{"stereoCorrespondences":correspondences,
                "sourceAuthority":"calibrated-photometric-triangulation; not authored original depth",
                "hiddenGeometryConstructed":false,"canonicalFact":false,
                "geometryFacingReferenceCamera":true,"uvVReversedRelativeToOriginalRaster":ca.flip_chart_v,

                "sourcePlaneInteriorConfirmedTriangles":confirmed_triangles,
                "triangulation":"alternative diagonals selected from actual common source support; no unsupported corner filling",
                "patchProjection":if p.slope_samples>1{"actual-affine-inverse-depth-plane-and-subpixel-reciprocal"}
                    else{"actual-frontoparallel-plane-and-subpixel-reciprocal"}}});
        if appearance{component["colors"]=json!(colors);}
        if using_lens{component["reconstructionEvidence"]["referenceChartCoordinates"]=json!("calibrated ideal working raster; raw originals unchanged");}
        if let Some((labels,report))=regions{
            component["faceLabels"]=json!(labels);
            component["reconstructionEvidence"]["semanticAttachments"]=report;
        }
        Ok(json!({"components":[component],
            "frame":scope["frame"],"lengthUnit":"m","sourceSha256":hashes,"supportSourceSha256":capture_hashes,"independentDepthObservation":check,
            "displayAppearance":appearance.then_some("original-srgb-sampled-display-only"),"cameraCalibration":camera_receipts,
            "rasterSampleSites":count,"supportedMeshVertices":used_count,"missesLeftOpen":true}))
    })?;
    let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;b.charge(bytes.div_ceil(16)+1,c)?;Ok(result)
}

fn observe_prepared_native(authored:&Value,source:&Value,held:&Value,limits:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if held.is_null(){
        return Ok(json!({"state":"missing-independent-original-depth","heldoutUsedForFitting":false,
            "actualVisibleDepthCount":0,"hitCount":0,"maximumErrorSigma":null}));
    }
    if authored["lengthUnit"]!="m"||authored["frame"].as_str().is_none_or(str::is_empty)||
        held["schema"]!="asterion.depth-observations/1"||held["measurementState"]!="source-asserted-measured"||
        held["frame"]!=authored["frame"]||held["depthConvention"]!="projective-denominator"||
        held["imageOrigin"]!="top-left-pixel-centers"||held["lengthUnit"]!="m"||
        held["independentPartition"]["role"]!="heldout"||
        ["transform","flatNodeMatrix","nodeTransform","parentComponent"].iter().any(|key|!source[*key].is_null()){
        return Err("E_EVIDENCE: independent metric depth belongs to the actual static prepared native stereo frame".into());
    }
    b.with_live_scope(|b|{
        let mv=cap(limits,"maximumVertices")?;
        let mf=cap(limits,"maximumTriangles")?;
        let positions=source["vertices"].as_array().filter(|v|!v.is_empty()&&v.len()<=mv)
            .ok_or("E_LIMIT: actual prepared stereo vertices for native held-out replay")?;
        let indices=source["triangles"].as_array().filter(|v|!v.is_empty()&&v.len()<=mf)
            .ok_or("E_LIMIT: actual prepared stereo triangles for native held-out replay")?;
        let extent=positions.len().checked_add(indices.len()).and_then(|n|n.checked_mul(32))
            .ok_or("E_LIMIT: prepared stereo ray workspace")?;
        b.reserve(u64::try_from(extent)?)?;
        let mut points=Vec::new();points.try_reserve_exact(positions.len())?;
        for point in positions{b.charge(32,c)?;points.push(finite_row::<3>(point)?);}
        let mut faces=Vec::new();faces.try_reserve_exact(indices.len())?;
        for indices in indices{
            b.charge(32,c)?;
            let raw=indices.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual prepared oriented triangle")?;
            let mut f=[0usize;3];
            for (dst,index) in f.iter_mut().zip(raw){
                *dst=usize::try_from(index.as_u64().ok_or("E_TYPE: native prepared vertex index")?)?;
                if *dst>=points.len(){return Err("E_GEOMETRY: prepared native triangle index outside its source surface".into());}
            }
            faces.push(f);
        }
        let mut witness=observe_independent(&points,&faces,held,limits,b,c)?;
        witness["preparedNativeSurface"]=json!(true);
        Ok(witness)
    })
}

/// Replay the original held-out metric witness on the independently decoded
/// conventional active scene, not on the fitter's own point roster.
pub(super) fn observe_export(inputs:&Value,limits:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let out=b.with_live_scope(|b|{
        let decoded=&inputs["decoded"];
        let authored=&inputs["authored"];
        let document=&decoded["document"];
        let scene=usize::try_from(document["scene"].as_u64().unwrap_or(0))?;
        let root=document["scenes"].as_array().and_then(|rows|rows.get(scene))
            .and_then(|row|row["nodes"].as_array()).filter(|rows|rows.len()==1)
            .ok_or("E_EXPORT: exactly one active calibrated stereo surface root")?;
        let node=usize::try_from(root[0].as_u64().ok_or("E_EXPORT: actual active stereo surface node")?)?;
        let node=decoded["nodes"].as_array().and_then(|rows|rows.get(node)).ok_or("E_EXPORT: actual decoded stereo node")?;
        let identity=json!([[1.0,0.0,0.0,0.0],[0.0,1.0,0.0,0.0],[0.0,0.0,1.0,0.0],[0.0,0.0,0.0,1.0]]);
        if node["matrix"]!=identity||node["children"].as_array().is_none_or(|v|!v.is_empty())||
            !node["skin"].is_null()||!node["weights"].is_null(){
            return Err("E_EXPORT: active stereo surface does not preserve its admitted exact world frame".into());
        }
        let mesh=node["mesh"].as_u64().ok_or("E_EXPORT: active stereo node is not a mesh")?;
        let parts=decoded["parts"].as_array().filter(|v|!v.is_empty()).ok_or("E_EXPORT: decoded stereo mesh parts")?;
        let mut vertices=Vec::new();let mut faces=Vec::new();
        let source=authored["components"].as_array().filter(|v|v.len()==1)
            .map(|v|&v[0]).ok_or("E_EXPORT: exactly one actual authored stereo surface")?;
        // Reobserve the exact prepared editable native mesh, then release
        // its ray workspace before traversing the actual conventional mesh.
        let native_witness=observe_prepared_native(authored,source,&inputs["heldout"],limits,b,c)?;
        let source_colors=source["colors"].as_array();
        let scoped_labels=&source["reconstructionEvidence"]["semanticAttachments"];
        let labels_in_glb=&document["extras"]["asterionStereoObservedRegions"];
        if !scoped_labels.is_null(){
            if labels_in_glb["schema"]!="asterion.stereo-observed-face-labels/1"||labels_in_glb["component"]!=source["id"]||
                labels_in_glb["sourceSha256"]!=scoped_labels["sourceSha256"]||
                labels_in_glb["faceLabels"]!=source["faceLabels"]||labels_in_glb["taxonomyAuthority"]!=false||
                parts.len()!=1||parts[0]["stereoSemanticAttachment"]["state"]!="exact-original-face-label-incidence"||
                parts[0]["stereoSemanticAttachment"]["faceLabels"]!=source["faceLabels"]||
                parts[0]["stereoSemanticAttachment"]["originalAcquisitionAuthorityEstablished"]!=false{
                return Err("E_EXPORT: conventional editable stereo role extras do not match exact original-bound face labels".into());
            }
        }else if !labels_in_glb.is_null(){
            return Err("E_EXPORT: conventional stereo extras asserted unenrolled semantic face authority".into());
        }
        let mut seen_colors=0usize;
        let mv=cap(limits,"maximumVertices")?;
        let mf=cap(limits,"maximumTriangles")?;
        for part in parts{
            b.charge(1,c)?;
            if part["mesh"].as_u64()!=Some(mesh)||part["mode"]!="Triangles"||part["morphTargets"].as_array().is_none_or(|m|!m.is_empty()){
                return Err("E_EXPORT: independently decoded stereo scene contains a foreign or transformed surface".into());
            }
            let p=part["vertices"].as_array().filter(|p|!p.is_empty()&&vertices.len().checked_add(p.len()).is_some_and(|n|n<=mv))
                .ok_or("E_LIMIT: decoded calibrated stereo position extent")?;
            let indices=part["indices"].as_array().filter(|v|!v.is_empty()&&v.len()%3==0&&faces.len().checked_add(v.len()/3).is_some_and(|n|n<=mf))
                .ok_or("E_LIMIT: actual decoded indexed stereo geometry")?;
            // Conservative vector growth, alongside the full decoded input.
            let held=p.len().checked_add(indices.len()/3).and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: stereo decoded ray workspace")?;
            b.reserve(u64::try_from(held)?)?;
            let base=vertices.len();
            for point in p{b.charge(1,c)?;vertices.push(finite_row::<3>(point)?);}
            if let Some(colors)=source_colors{
                // Independent conventional accessor, already separately
                // structurally tied to the same vertex order by E03.
                let reopened=part["colors"]["0"].as_array().filter(|v|v.len()==p.len())
                    .ok_or("E_EXPORT: actual decoded stereo display-color accessor")?;
                if colors.len()!=p.len(){return Err("E_EXPORT: decoded stereo color requires the original component vertex incidence".into());}
                for (left,right) in reopened.iter().zip(colors){
                    b.charge(4,c)?;
                    if finite_row::<4>(left)?.map(|x|x as f32)!=finite_row::<4>(right)?.map(|x|x as f32){
                        return Err("E_EXPORT: decoded stereo color accessor changed an observed presentation pigment".into());
                    }
                }
                seen_colors+=reopened.len();
            }
            for tri in indices.chunks_exact(3){
                b.charge(1,c)?;
                let vertex=|j:usize|->Result<usize>{let local=usize::try_from(tri[j].as_u64().ok_or("E_EXPORT: decoded stereo face index")?)?;
                    if local>=p.len(){return Err("E_EXPORT: stereo primitive index escaped decoded position accessor".into());}Ok(base+local)};
                faces.push([vertex(0)?,vertex(1)?,vertex(2)?]);
            }
        }
        if !scoped_labels.is_null(){
            let roles=source["faceLabels"].as_array().filter(|x|x.len()==faces.len())
                .ok_or("E_EXPORT: actual decoded stereo semantic role incidence")?;
            let oriented=source["triangles"].as_array().filter(|x|x.len()==faces.len())
                .ok_or("E_EXPORT: exact authored oriented face labels")?;
            let authored=source["vertices"].as_array().filter(|x|x.len()==vertices.len())
                .ok_or("E_EXPORT: exact authored semantic vertex order")?;
            for (p,native) in vertices.iter().zip(authored){
                b.charge(80,c)?;
                if p.map(|x|x as f32)!=finite_row::<3>(native)?.map(|x|x as f32){
                    return Err("E_EXPORT: reopened semantic position accessor order differs from exact native face attachments".into());
                }
            }
            for ((f,original),label) in faces.iter().zip(oriented).zip(roles){
                b.charge(80,c)?;
                let k=original.as_array().filter(|v|v.len()==3).ok_or("E_EXPORT: oriented original face indices")?;
                if label.as_str().is_none_or(str::is_empty)||k.iter().zip(f).any(|(i,f)|i.as_u64()!=Some(*f as u64)){
                    return Err("E_EXPORT: reopened face labels no longer refer to the same actual oriented triangle".into());
                }
            }
        }
        let mut checked=if inputs["heldout"].is_null(){json!({"state":"missing-independent-original-depth",
            "heldoutUsedForFitting":false,"actualVisibleDepthCount":0,"hitCount":0,"maximumErrorSigma":null})}
            else{observe_independent(&vertices,&faces,&inputs["heldout"],limits,b,c)?};
        if let Some(colors)=source_colors{
            if colors.len()!=seen_colors{return Err("E_EXPORT: actual complete stereo display color did not survive".into());}
            let declared=document["materials"].as_array().and_then(|v|v.first()).ok_or("E_EXPORT: actual stereo display material")?;
            if !declared["extensions"]["KHR_materials_unlit"].is_object(){return Err("E_EXPORT: observed stereo display color reinterpreted as reflectance".into());}
        }
        checked["nativeDepthObservation"]=native_witness;
        checked["displayColorAccessorObserved"]=json!(seen_colors);
        checked["reopenedGlbSha256"]=decoded["sourceSha256"].clone();
        checked["usedActualActiveScene"]=json!(true);
        checked["originalBoundSemanticFaceLabelsObserved"]=json!(!scoped_labels.is_null());
        Ok(checked)
    })?;
    let extent=crate::native_program::value_bytes(&out,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(extent)?;b.charge(extent.div_ceil(16)+1,c)?;Ok(out)
}

#[cfg(test)]
mod future_calibrated_fixture{
    use super::*;
    use image::{ImageEncoder,Rgba};

    fn encoded_png(image:&RgbaImage)->Vec<u8>{
        let mut bytes=Vec::new();
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(image.as_raw(),image.width(),image.height(),
            image::ExtendedColorType::Rgba8).unwrap();
        bytes
    }
    fn texture(x:u32,y:u32)->Rgba<u8>{
        let r=(x*1771+y*3947+x*y*11311+17)%251;Rgba([r as u8,r as u8,r as u8,255])
    }
    fn settings()->Value{
        json!({"inverseDepthSamples":121,"patchRadiusPixels":1,"minimumTextureVariance":0.0001,
        "minimumCorrelation":0.97,"minimumDistinctCorrelationMargin":0.0001,"maximumReciprocalPixels":0.3,
        "maximumReciprocalMetres":0.04,"maximumSurfaceEdgeMetres":0.4,"maximumNeighbourDepthRatio":1.05,
        "minimumAlpha":255,"maximumOriginalBytes":4096,"maximumRasterPixelsPerView":256,
        "maximumVertices":256,"maximumTriangles":256,"minimumBaselineMetres":0.15,"sampleSpacingPixels":2,
        "maximumIndependentDepthPixels":4,"maximumIndependentErrorSigma":3.0,"minimumIndependentSamples":1,
        "minimumIndependentCoverage":1.0})
    }

    #[test]
    fn actual_slanted_metric_patch_is_observed_in_two_calibrated_originals(){
        let (w,h)=(64,54);
        let point=[32.,26.];
        let slope=[0.022,-0.012];
        let offset=0.5-slope[0]*point[0]-slope[1]*point[1];
        let gray=|x:f64,y:f64|{
            let v=128.+32.*libm::sin(0.61*x+0.22*y)+30.*libm::cos(0.38*x-0.71*y)
                +25.*libm::sin(0.18*x+1.12*y);
            let value=v.round().clamp(0.,255.)as u8;
            Rgba([value,value,value,255])
        };
        // Projection from a laterally separated camera is affine for this
        // physical sloping plane. The second fixture is independently sampled
        // by the analytic inverse raster mapping, not by the stereo fitter.
        let left=RgbaImage::from_fn(w,h,|x,y|gray(f64::from(x),f64::from(y)));
        let fb=4.;
        let right=RgbaImage::from_fn(w,h,|x,y|{
            let y=f64::from(y);
            gray((f64::from(x)+fb*(offset+slope[1]*y))/(1.-fb*slope[0]),y)
        });
        let camera=|t|Camera::new(&json!([[40.,0.,32.,t],[0.,40.,26.,0.],[0.,0.,1.,0.]])).unwrap();
        let a=View{image:&left,camera:camera(0.)};let z=View{image:&right,camera:camera(-fb)};
        let mut policy=settings();policy["patchRadiusPixels"]=json!(5);policy["minimumCorrelation"]=json!(0.9);
        policy["minimumDistinctCorrelationMargin"]=json!(0.00004);
        policy["slantedPatch"]=json!({"slopeSamplesPerAxis":5,
            "maximumRelativeInverseDepthSlope":0.3,"refinementLevels":4});
        let p=Numerics::new(&policy).unwrap();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<32,1<<27);
        let actual=Match{depth:2.,correlation:0.,slopes:[0.22,-0.12]};
        let flat=Match{slopes:[0.;2],..actual};
        assert!(score(a,z,point,actual,p,&mut b,&c).unwrap().unwrap()>
            score(a,z,point,flat,p,&mut b,&c).unwrap().unwrap()+0.003);
        let fit=best(a,z,point,[1.4,2.8],p,&mut vec![0.;p.width],&mut b,&c).unwrap().unwrap();
        assert!((fit.depth-2.).abs()<0.13&&fit.correlation>0.97);
        // Refinement does not bypass the independently requested ambiguity gate.
        let strict=Numerics{margin:0.01,..p};
        // Independent invocation: grant the same finite work and memory limits,
        // not the depleted remainder of the preceding positive observation.
        let mut strict_budget=Budget::new(1<<32,1<<27);
        assert!(best(a,z,point,[1.4,2.8],strict,&mut vec![0.;strict.width],&mut strict_budget,&c).unwrap().is_none());
    }

    #[test]
    fn original_third_camera_transfers_from_metric_seed_without_surveyed_world_points(){
        let (w,h)=(48u32,48u32);
        let disparity=|y:u32|2+(y/12)%3;
        let left=RgbaImage::from_fn(w,h,texture);
        let right=RgbaImage::from_fn(w,h,|x,y|texture(x+disparity(y),y));
        let target=RgbaImage::from_fn(w,h,|x,y|texture(x+2*disparity(y),y));
        let camera=|t|Camera::new(&json!([[30.,0.,24.,t],[0.,30.,24.,0.],[0.,0.,1.,0.]])).unwrap();
        let seeds=[View{image:&left,camera:camera(0.)},View{image:&right,camera:camera(-6.)}];
        let hashes=[format!("{:x}",Sha256::digest(encoded_png(&left))),format!("{:x}",Sha256::digest(encoded_png(&right)))];
        let target_sha=format!("{:x}",Sha256::digest(encoded_png(&target)));
        let mut fit=Vec::new();let mut held=Vec::new();
        for (i,y) in [5,8,17,20,29,32,41,44].into_iter().enumerate(){
            for (j,x) in [13,20,28,35,41].into_iter().enumerate(){
                let d=disparity(y);
                let row=json!({"id":format!("observed:{i}:{j}"),"leftPixel":[x,y],"rightPixel":[x-d,y],
                    "targetPixel":[x-2*d,y],"targetSigmaPixels":[0.25,0.25]});
                if (i+j)%4==0{held.push(row);}else{fit.push(row);}
            }
        }
        let mut entry=json!({"transferCamera":{"schema":"asterion.stereo-original-camera-transfer/1",
            "sourceSha256":target_sha,"seedSourceSha256":hashes,"frame":"measured-seed-frame","extent":[w,h],
            "fitting":fit,"heldout":held}});
        let mut policy=settings();
        policy["patchRadiusPixels"]=json!(2);
        policy["inverseDepthSamples"]=json!(481);
        policy["minimumDistinctCorrelationMargin"]=json!(0.000001);
        policy["stereoTransfer"]=json!({"maximumSeedReprojectionPixels":0.2,"minimumTriangulationSine":0.025});
        policy["surveyedCamera"]=json!({"maximumAnchors":48,"minimumFitAnchors":12,"minimumHeldoutAnchors":4,
            "iterations":4,"eigenSweeps":128,"minimumDepth":0.0001,"maximumFitRmsSigma":1.,
            "maximumHeldoutRmsSigma":1.,"huberSigma":2.,"eigenTolerance":1.0e-13,"rankTolerance":1.0e-11});
        let p=Numerics::new(&policy).unwrap();let mut budget=Budget::new(1<<28,1<<31);
        let cancel=AtomicBool::new(false);let frame=json!("measured-seed-frame");
        let project=|entry:&Value,budget:&mut Budget|transferred_camera(entry,&target,&target_sha,&frame,
            &hashes,seeds,[[1.,4.];2],p,&policy,budget,&cancel);
        let (resolved,receipt)=project(&entry,&mut budget).unwrap();
        assert!(length(sub(resolved.origin,[0.4,0.,0.]))<0.015);
        assert!(receipt["minimumHeldOutOriginalPatchAgreement"].as_f64().unwrap()>=p.correlation);
        assert_eq!(receipt["heldOutAnchorsInCameraSolve"],false);
        entry["transferCamera"]["heldout"][0]["targetPixel"][0]=json!(33.);
        assert!(project(&entry,&mut budget).is_err());
    }

    #[test]
    fn original_support_proposals_from_pixels_do_not_need_fit_annotations(){
        let (w,h)=(160u32,160u32);
        let disparity=|y:u32|2+y/40;
        // A distinct textured instrument pattern across separated depth bands
        // supplies a physically metric nonplanar original-view fixture.
        let scene=|x:u32,y:u32|if (x%20).abs_diff(10)<=4&&(y%20).abs_diff(10)<=4{
            texture(x,y)
        }else{Rgba([0,0,0,255])};
        let left=RgbaImage::from_fn(w,h,scene);
        let right=RgbaImage::from_fn(w,h,|x,y|scene(x+disparity(y),y));
        let target=RgbaImage::from_fn(w,h,|x,y|scene(x+2*disparity(y),y));
        let camera=|t|Camera::new(&json!([[30.,0.,80.,t],[0.,30.,80.,0.],[0.,0.,1.,0.]])).unwrap();
        let seeds=[View{image:&left,camera:camera(0.)},View{image:&right,camera:camera(-6.)}];
        let hashes=[format!("{:x}",Sha256::digest(encoded_png(&left))),format!("{:x}",Sha256::digest(encoded_png(&right)))];
        let target_sha=format!("{:x}",Sha256::digest(encoded_png(&target)));
        // Retain four independent depth bands; the former (30,10)
        // observation has a ray-angle sine of about 0.01813, below the
        // signed 0.025 leverage bound. Use an actually eligible original.
        let held=[(90,30),(50,50),(70,90),(90,130)].into_iter().map(|(x,y)|{
            let d=disparity(y);json!({"id":format!("held:{x}:{y}"),"leftPixel":[x,y],"rightPixel":[x-d,y],
                "targetPixel":[x-2*d,y],"targetSigmaPixels":[0.5,0.5]})
        }).collect::<Vec<_>>();
        let mut entry=json!({"transferCamera":{"schema":"asterion.stereo-original-camera-transfer/1","automaticFitting":true,
            "sourceSha256":target_sha,"seedSourceSha256":hashes,"frame":"measured-seed-frame","extent":[w,h],"heldout":held}});
        let mut policy=settings();
        policy["patchRadiusPixels"]=json!(2);policy["inverseDepthSamples"]=json!(601);
        policy["minimumDistinctCorrelationMargin"]=json!(0.000001);
        policy["stereoTransfer"]=json!({"maximumSeedReprojectionPixels":0.2,"minimumTriangulationSine":0.025,
            "automaticOriginalFeatures":{"tilePixels":10,"patchSampleStride":1,"maximumFeaturesPerImage":120,
                "minimumPatchCorrelation":0.995,"minimumDistinctMatchMargin":0.02,"targetSigmaPixels":[0.5,0.5]}});
        policy["surveyedCamera"]=json!({"maximumAnchors":48,"minimumFitAnchors":10,"minimumHeldoutAnchors":4,
            "iterations":4,"eigenSweeps":128,"minimumDepth":0.0001,"maximumFitRmsSigma":1.,
            "maximumHeldoutRmsSigma":1.,"huberSigma":2.,"eigenTolerance":1.0e-13,"rankTolerance":1.0e-11});
        let p=Numerics::new(&policy).unwrap();let cancel=AtomicBool::new(false);let frame=json!("measured-seed-frame");
        let project=|entry:&Value|transferred_camera(entry,&target,&target_sha,&frame,&hashes,seeds,
            [[1.,4.];2],p,&policy,&mut Budget::new(1<<28,1<<33),&cancel);
        // The rejected original remains an explicit negative instrument.
        let mut weak=entry.clone();
        weak["transferCamera"]["heldout"][0]=json!({"id":"held:30:10","leftPixel":[30,10],"rightPixel":[28,10],
            "targetPixel":[26,10],"targetSigmaPixels":[0.5,0.5]});
        match project(&weak){
            Err(e)=>assert!(e.to_string().contains("inadequate metric leverage"),"{e}"),
            Ok(_)=>panic!("weak original must not authorize metric transfer"),
        }
        let (resolved,receipt)=project(&entry).unwrap();
        assert!(length(sub(resolved.origin,[0.4,0.,0.]))<0.015);
        assert_eq!(receipt["automaticTargetUncertaintyFromSignedPolicy"],true);
        assert_eq!(receipt["heldOutAnchorsInCameraSolve"],false);
        entry["transferCamera"]["fitting"]=json!([]);
        assert!(project(&entry).is_err());
    }

    #[test]
    fn recovers_second_color_camera_using_only_one_calibrated_original_and_depth(){
        let (w,h)=(48u32,48u32);
        let d=|y:u32|2+(y/12)%3;
        let left=RgbaImage::from_fn(w,h,texture);
        let target=RgbaImage::from_fn(w,h,|x,y|texture(x+d(y),y));
        let matrix=json!([[30.,0.,24.,0.],[0.,30.,24.,0.],[0.,0.,1.,0.]]);
        let a=View{image:&left,camera:Camera::new(&matrix).unwrap()};
        let sha=[format!("{:x}",Sha256::digest(encoded_png(&left))),format!("{:x}",Sha256::digest(encoded_png(&target)))];
        let mut fit=Vec::new();let mut held=Vec::new();
        for (i,y) in [5,8,17,20,29,32,41,44].into_iter().enumerate(){
            for (j,x) in [13,20,28,35,41].into_iter().enumerate(){
                let row=json!({"id":format!("registered:{i}:{j}"),"seedPixel":[x,y],"targetPixel":[x-d(y),y],
                    "targetSigmaPixels":[0.25,0.25]});
                if (i+j)%4==0{held.push(row);}else{fit.push(row);}
            }
        }
        let exact=(0..h).flat_map(|y|std::iter::repeat_n(6./f64::from(d(y)),w as usize)).collect::<Vec<_>>();
        let mut packet=json!({"value":{"schema":"asterion.depth-observations/1","measurementState":"source-asserted-measured",
            "frame":"metric-source","lengthUnit":"m","depthConvention":"projective-denominator","imageOrigin":"top-left-pixel-centers",
            "registeredColorSha256":sha[0],"projection":matrix,"width":w,"height":h,"depth":exact,
            "sigma":vec![0.004;(w*h)as usize],"valid":vec![true;(w*h)as usize]}});
        packet["originalSha256"]=json!(format!("{:x}",Sha256::digest(serde_json::to_vec(&packet["value"]).unwrap())));
        let anchors=json!({"schema":"asterion.rgbd-original-camera-transfer/1","sourceSha256":sha[1],"seedColorSha256":sha[0],
            "seedDepthSha256":packet["originalSha256"],"frame":"metric-source","extent":[w,h],"fitting":fit,"heldout":held});
        let mut policy=settings();
        policy["depthTransfer"]=json!({"maximumRegisteredDepthPixels":w*h,"maximumAnchorDepthSigmaMetres":0.009});
        policy["surveyedCamera"]=json!({"maximumAnchors":48,"minimumFitAnchors":12,"minimumHeldoutAnchors":4,
            "iterations":4,"eigenSweeps":128,"minimumDepth":0.0001,"maximumFitRmsSigma":0.25,
            "maximumHeldoutRmsSigma":0.25,"huberSigma":2.,"eigenTolerance":1.0e-13,"rankTolerance":1.0e-11});
        let p=Numerics::new(&policy).unwrap();let mut budget=Budget::new(1<<28,1<<31);
        let cancel=AtomicBool::new(false);let frame=json!("metric-source");
        let project=|packet:&Value,budget:&mut Budget|depth_registered_camera(a,&target,&sha,&frame,
            &anchors,packet,p,&policy,budget,&cancel);
        let (camera,receipt)=project(&packet,&mut budget).unwrap();
        assert!(length(sub(camera.origin,[0.2,0.,0.]))<0.003);
        assert!(receipt["minimumHeldOutOriginalPatchAgreement"].as_f64().unwrap()>=p.correlation);
        packet["value"]["independentPartition"]=json!({"role":"heldout"});
        assert!(project(&packet,&mut budget).is_err());
    }

    #[test]
    fn original_three_view_surface_excludes_incoherent_instead_of_averaging_depth(){
        let (w,h)=(14,14);
        let a=encoded_png(&RgbaImage::from_fn(w,h,texture));
        let z=encoded_png(&RgbaImage::from_fn(w,h,|x,y|texture(x+3,y)));
        let v=encoded_png(&RgbaImage::from_fn(w,h,|x,y|texture(x+6,y)));
        let p=[[30.,0.,6.,0.],[0.,30.,6.,0.],[0.,0.,1.,0.]];
        let q=[[30.,0.,6.,-6.],[0.,30.,6.,0.],[0.,0.,1.,0.]];
        let r=[[30.,0.,6.,-12.],[0.,30.,6.,0.],[0.,0.,1.,0.]];
        let mut request=json!({"bytes":a,"rightBytes":z,"heldout":null,
            "supportViews":[{"bytes":v,"sha256":format!("{:x}",Sha256::digest(&v)),"projection":r,
                "depthRangeMetres":[1.,3.],"extent":[w,h]}],
            "calibration":{"schema":"asterion.calibrated-original-stereo-pair/1",
                "imageOrigin":"top-left-pixel-centers","lengthUnit":"m","frame":"metric-source","component":"observable-patch",
                "leftProjection":p,"rightProjection":q,"leftExtent":[w,h],"rightExtent":[w,h],
                "leftDepthRangeMetres":[1.,3.],"rightDepthRangeMetres":[1.,3.],
                "sourceSha256":[format!("{:x}",Sha256::digest(&a)),format!("{:x}",Sha256::digest(&z))]}});
        let mut policy=settings();policy["multiView"]=json!({"maximumSupportViews":2,
            "minimumCoherentSources":2,"maximumViewAgreementMetres":0.04});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        let result=reconstruct(&request,&policy,&mut b,&c).unwrap();
        let hits=result["components"][0]["reconstructionEvidence"]["stereoCorrespondences"].as_array().unwrap();
        assert!(hits.len()>6&&hits.iter().all(|row| row["actualReciprocalSupportViews"].as_array().unwrap().len()==2));
        policy["verifyTriangularSourceInterior"]=json!(true);
        let measured=reconstruct(&request,&policy,&mut b,&c).unwrap();
        let patch=&measured["components"][0]["reconstructionEvidence"];
        assert!(patch["sourcePlaneInteriorConfirmedTriangles"].as_u64().unwrap()>6);
        request["supportViews"][0]["projection"]=json!(q);
        assert!(reconstruct(&request,&policy,&mut b,&c).unwrap_err().to_string().contains("camera baseline"));
    }
    #[test]
    fn coherent_original_support_is_bounded_and_does_not_chain_ambiguous_surfaces(){
        let pair=|ordinal,depth|Pair{ordinal,pixel:[1.,1.],match_:[Match{depth,correlation:1.,slopes:[0.;2]};2]};
        let mut samples=[pair(1,1.0),pair(2,1.06),pair(3,1.12)];
        assert!(coherent_cluster(&mut samples,2,0.07,1.).is_none());
        let mut supported=[pair(1,1.0),pair(2,1.015),pair(3,1.6),pair(4,1.010)];
        let (_,start,end,span)=coherent_cluster(&mut supported,2,0.05,1.).unwrap();
        assert_eq!(end-start,3);assert!(span<0.02);
        assert!(!supported[start..end].iter().any(|p|p.ordinal==3));
    }

    #[test]
    fn exact_independent_stereo_depth_prefers_the_actual_nearer_occluding_surface(){
        let c=AtomicBool::new(false);
        let xyz=[[-1.,-1.,2.],[1.,-1.,2.],[0.,1.,2.],[-1.,-1.,3.],[1.,-1.,3.],[0.,1.,3.]];
        let mut original=json!({"projection":[[10.,0.,0.,0.],[0.,10.,0.,0.],[0.,0.,1.,0.]],
            "width":1,"height":1,"depth":[2.0],"sigma":[0.05],"valid":[true]});
        let run=|faces:&[[usize;3]],held:&Value|observe_independent(&xyz,faces,held,&settings(),&mut Budget::new(1<<24,1<<29),&c);
        let proof=run(&[[3,4,5],[0,1,2]],&original).unwrap();
        assert_eq!(proof["usedOutwardMetricBounds"],true);
        assert!(proof["maximumErrorSigma"].as_f64().unwrap()<1.0e-12);
        original["depth"][0]=json!(3.);
        assert!(run(&[[0,1,2],[3,4,5]],&original).is_err());
        assert!(run(&[[3,4,5]],&original).is_ok());
    }

    #[test]
    fn original_bound_stereo_labels_attach_to_actual_reopened_export_triangles(){
        let hashes=["a".repeat(64),"b".repeat(64)];
        let mut asset=json!({"frame":"metric-source","lengthUnit":"m","joints":[],
            "materials":[{"id":"diagnostic","base_color":[0.5,0.5,0.5,1.],"metallic":0.0,"roughness":1.0}],
            "components":[{"id":"observed-patch","vertices":[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]],
                "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.,1.]],
                "material":0,"faceLabels":["source-panel"],"reconstructionEvidence":{"semanticAttachments":{"sourceSha256":hashes}}}],
            "extras":{"asterionStereoObservedRegions":{"schema":"asterion.stereo-observed-face-labels/1",
                "component":"observed-patch","sourceSha256":hashes,"faceLabels":["source-panel"],"taxonomyAuthority":false}}});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let c=AtomicBool::new(false);
        let reopen=|source:&Value|{
            let mut b=Budget::new(1<<24,1<<28);
            let encoded=crate::owned_codec::encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
            crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap()
        };
        let observed=|candidate:Value,source:&Value|observe_export(&json!({"decoded":candidate,"authored":source,"heldout":null}),
            &settings(),&mut Budget::new(1<<24,1<<28),&c);
        let decoded=reopen(&asset);
        assert_eq!(observed(decoded.clone(),&asset).unwrap()["originalBoundSemanticFaceLabelsObserved"],true);
        asset["extras"]["asterionStereoObservedRegions"]["faceLabels"][0]=json!("substituted-label");
        assert!(observed(reopen(&asset),&asset).is_err());
        let mut reordered=decoded;
        reordered["parts"][0]["indices"]=json!([0,2,1]);
        assert!(observed(reordered,&asset).is_err());
    }

    #[test]
    fn separately_reopens_prepared_native_surface_and_conventional_surface_against_original_depth(){
        let native=json!({"frame":"metric-source","lengthUnit":"m","joints":[],
            "materials":[{"id":"diagnostic","base_color":[0.5,0.5,0.5,1.],"metallic":0.0,"roughness":1.0}],
            "components":[{"id":"observed-patch","vertices":[[-1.,-1.,2.],[1.,-1.,2.],[0.,1.,2.]],
                "triangles":[[0,1,2]],"normals":[[0.,0.,1.],[0.,0.,1.],[0.,0.,1.]],"uv":[[0.,0.],[1.,0.],[0.5,1.]],
                "material":0}]});
        let original=json!({"schema":"asterion.depth-observations/1","measurementState":"source-asserted-measured",
            "frame":"metric-source","lengthUnit":"m","depthConvention":"projective-denominator","imageOrigin":"top-left-pixel-centers",
            "independentPartition":{"role":"heldout"},"projection":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],
            "width":1,"height":1,"depth":[2.0],"sigma":[0.05],"valid":[true]});
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"actual"});
        let c=AtomicBool::new(false);
        let reopen=|source:&Value|{
            let mut b=Budget::new(1<<24,1<<28);
            let encoded=crate::owned_codec::encode(&codec,&json!({"actual":source}),&mut b,&c).unwrap();
            crate::owned_codec::decode(&codec,&json!({"bytes":encoded["bytes"]}),&mut b,&c).unwrap()
        };
        let observed=|decoded:Value,source:&Value|observe_export(&json!({"decoded":decoded,"authored":source,"heldout":original}),
            &settings(),&mut Budget::new(1<<24,1<<28),&c);
        let actual=observed(reopen(&native),&native).unwrap();
        assert_eq!(actual["hitCount"],1);
        assert_eq!(actual["nativeDepthObservation"]["hitCount"],1);
        assert_eq!(actual["nativeDepthObservation"]["preparedNativeSurface"],true);
        let mut shifted=native.clone();
        for p in shifted["components"][0]["vertices"].as_array_mut().unwrap(){p[2]=json!(2.5);}
        assert!(observed(reopen(&native),&shifted).is_err());
        assert!(observed(reopen(&shifted),&native).is_err());
    }

    #[test]
    fn original_stereo_correspondence_retains_metric_geometry_and_refuses_invented_depth(){
        let (w,h)=(14,14);
        let a=encoded_png(&RgbaImage::from_fn(w,h,texture));
        let z=encoded_png(&RgbaImage::from_fn(w,h,|x,y|texture(x+3,y)));
        let p=[[30.,0.,6.,0.],[0.,30.,6.,0.],[0.,0.,1.,0.]];
        let q=[[30.,0.,6.,-6.],[0.,30.,6.,0.],[0.,0.,1.,0.]];
        let mut request=json!({"bytes":a,"rightBytes":z,"heldout":null,
            "calibration":{"schema":"asterion.calibrated-original-stereo-pair/1",
            "imageOrigin":"top-left-pixel-centers","lengthUnit":"m","frame":"metric-source","component":"observable-patch",
            "leftProjection":p,"rightProjection":q,"leftExtent":[w,h],"rightExtent":[w,h],
            "leftDepthRangeMetres":[1.,3.],"rightDepthRangeMetres":[1.,3.],
            "sourceSha256":[format!("{:x}",Sha256::digest(&a)),format!("{:x}",Sha256::digest(&z))]}});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<28);
        let original=reconstruct(&request,&settings(),&mut b,&cancel).unwrap();
        assert_eq!(original["missesLeftOpen"],true);
        let fitted=original["components"][0]["vertices"].as_array().unwrap();
        assert!(fitted.len()>6&&fitted.iter().all(|v|(v[2].as_f64().unwrap()-2.).abs()<0.04));
        // Survey targets are independent metric witnesses, some on nearer
        // and farther stands. They are not samples from the reconstructed plane.
        let mut fit=vec![];let mut hold=vec![];
        for j in 0..4{for i in 0..4{
            let u=2.+3.*f64::from(i);let v=2.+3.*f64::from(j);
            let d=1.1+0.18*f64::from((i*19+j*11+i*j*27)%11);
            let row=json!({"surveyAnchor":format!("independent-survey-{i}-{j}"),
                "point":[((u-6.)*d+6.)/30.,(v-6.)*d/30.,d],"image":[u,v],"sigma":[0.08,0.08]});
            if (i+j)%4==0{hold.push(row);}else{fit.push(row);}
        }}
        let mut surveyed=settings();
        surveyed["surveyedCamera"]=json!({"maximumAnchors":32,"minimumFitAnchors":8,"minimumHeldoutAnchors":3,
            "maximumFitRmsSigma":0.005,"maximumHeldoutRmsSigma":0.005,"minimumDepth":1.0e-8,"iterations":3,
            "huberSigma":3.,"eigenSweeps":128,"eigenTolerance":1.0e-13,"rankTolerance":1.0e-10});
        request["calibration"]["rightProjection"]=Value::Null;
        request["calibration"]["rightSurveyedCamera"]=json!({"schema":"asterion.surveyed-stereo-camera-anchors/1",
            "sourceSha256":format!("{:x}",Sha256::digest(&z)),"frame":"metric-source","extent":[w,h],
            "lengthUnit":"m","imageOrigin":"top-left-pixel-centers","fitting":fit,"heldout":hold});
        let calibrated=reconstruct(&request,&surveyed,&mut Budget::new(1<<27,1<<29),&cancel).unwrap();
        assert_eq!(calibrated["cameraCalibration"][1]["authority"],"signed-surveyed-metric-anchors");
        assert_eq!(calibrated["cameraCalibration"][1]["heldoutUsedToFitCamera"],false);
        let actual=calibrated["components"][0]["vertices"].as_array().unwrap();
        assert!(actual.len()>6&&actual.iter().all(|v|(v[2].as_f64().unwrap()-2.).abs()<0.04));
        let saved=request["calibration"]["rightSurveyedCamera"]["heldout"][0].clone();
        request["calibration"]["rightSurveyedCamera"]["heldout"][0]["image"][0]=json!(12.8);
        assert!(reconstruct(&request,&surveyed,&mut Budget::new(1<<27,1<<29),&cancel).unwrap_err().to_string().contains("held-out surveyed"));
        request["calibration"]["rightSurveyedCamera"]["heldout"][0]=request["calibration"]["rightSurveyedCamera"]["fitting"][0].clone();
        assert!(reconstruct(&request,&surveyed,&mut Budget::new(1<<27,1<<29),&cancel).unwrap_err().to_string().contains("anchors overlap"));
        request["calibration"]["rightSurveyedCamera"]["heldout"][0]=saved;
        request["calibration"]["sourceSha256"][1]=json!(format!("{:x}",Sha256::digest(&a)));
        let mut b=Budget::new(1<<24,1<<28);
        assert!(reconstruct(&request,&settings(),&mut b,&cancel).is_err());
    }
}
