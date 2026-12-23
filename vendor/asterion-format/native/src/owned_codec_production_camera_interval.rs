//! A directed whole-path enclosure for affine camera eye/optical curves
//! with fixed or exactly shared shortest-arc orientation. It certifies the ideal projective laws defined by the
//! original and reopened keys; it is not continuous raster equivalence.
use super::{Camera,Limits,Observation,Point,Value,json,number,sub,cross,dot,length};
use crate::{owned_inference::Budget,owned_mechanics::interval::{Range,atan2_range,sine_cosine,sqrt_range},
    scene_camera_dolly::{Dolly,Interpolation,Key},Result};
use std::sync::atomic::AtomicBool;

fn hull(a:Range,z:Range)->Range{
    if a.defined&&z.defined{Range::interval(a.low.min(z.low),a.high.max(z.high))}
    else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)}
}
fn abs(a:Range)->f64{if a.defined{a.low.abs().max(a.high.abs())}else{f64::INFINITY}}
fn affine(ends:[Range;2],u:[f64;2])->Range{
    let at=|x:f64|ends[0].add(ends[1].sub(ends[0]).mul(Range::exact(x)));
    hull(at(u[0]),at(u[1]))
}
fn keys(model:&Camera,p:Point,eyes:[Key;2])->[[Range;2];3]{
    [model.right,model.up,model.forward].map(|axis|eyes.map(|key|(0..3).fold(Range::exact(0.),|sum,i|
        sum.add(Range::exact(p[i]).sub(Range::exact(f64::from(key.eye[i]))).mul(Range::exact(axis[i]))))))
}
type Quaternion=[Range;4];
type Axes=[[Range;3];3];
fn norm<const N:usize>(v:[Range;N],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sqrt_range(v.into_iter().fold(Range::exact(0.),|sum,x|sum.add(x.square())),b,c)
}
fn normalize(q:[f32;4],b:&mut Budget,c:&AtomicBool)->Result<Quaternion>{
    let q=q.map(|x|Range::exact(f64::from(x)));
    let n=norm(q,b,c)?;
    if !n.defined||n.low<=0.{return Err("E_EVIDENCE: directed camera quaternion length is not strictly positive".into());}
    Ok(q.map(|v|v.div(n)))
}
#[derive(Clone,Copy)]
enum Arc{Static(Quaternion),Shortest{origin:Quaternion,tangent:Quaternion,angle:Range}}
impl Arc{
    fn read(initial:[f32;4],terminal:[f32;4],b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let a=normalize(initial,b,c)?;
        if initial==terminal||initial==terminal.map(|v|-v){return Ok(Some(Self::Static(a)));}
        let mut z=normalize(terminal,b,c)?;
        let mut cosine=(0..4).fold(Range::exact(0.),|sum,i|sum.add(a[i].mul(z[i])));
        if cosine.defined&&cosine.high<0.{z=z.map(Range::neg);cosine=cosine.neg();}
        // Do not guess the shortest-arc sign at a half turn, or equate
        // a practically coincident arc with a different near-zero law.
        if !cosine.defined||cosine.low<=1e-6||cosine.high>=1.-1e-10{return Ok(None);}
        let tangent:Quaternion=std::array::from_fn(|i|z[i].sub(a[i].mul(cosine)));
        let sine=norm(tangent,b,c)?;
        if !sine.defined||sine.low<=0.{return Ok(None);}
        let angle=atan2_range(sine,cosine,b,c)?;
        if !angle.defined||angle.low<=0.||angle.high>=std::f64::consts::FRAC_PI_2{return Ok(None);}
        Ok(Some(Self::Shortest{origin:a,tangent:tangent.map(|v|v.div(sine)),angle}))
    }
    fn axes(self,u:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Axes>{
        let q=match self{
            Self::Static(q)=>q,
            Self::Shortest{origin,tangent,angle}=>{
                let angular=angle.mul(Range::interval(u[0],u[1]));
                let phase=if angular.defined{Range::interval(angular.low.max(0.),angular.high)}else{angular};
                // Actual owned camera interpolation follows this
                // normalized great circle. Enclose real sine/cosine
                // monotonically over this strictly resolved shortest arc.
                let at=|point:f64,cosine:bool,b:&mut Budget|sine_cosine(Range::exact(point),cosine,b,c);
                let sine=Range::interval(at(phase.low,false,b)?.low,at(phase.high,false,b)?.high);
                let cosine=Range::interval(at(phase.high,true,b)?.low,at(phase.low,true,b)?.high);
                std::array::from_fn(|i|origin[i].mul(cosine).add(tangent[i].mul(sine)))
            }
        };
        let [x,y,z,w]=q;
        let k=Range::exact(2.);let one=Range::exact(1.);
        let diagonal=|a:Range,b:Range|one.sub(k.mul(a.square().add(b.square())));
        let off=|a:Range,b:Range,c:Range,d:Range,negative:bool|{
            let other=c.mul(d);
            k.mul(a.mul(b).add(if negative{other.neg()}else{other}))
        };
        Ok([[diagonal(y,z),off(x,y,w,z,false),off(x,z,w,y,true)],
            [off(x,y,w,z,true),diagonal(x,z),off(y,z,w,x,false)],
            [off(x,z,w,y,false).neg(),off(y,z,w,x,true).neg(),diagonal(x,y).neg()]])
    }
}
fn rotated_pair(axes:Axes,point:Point,old:[Key;2],new:[Key;2],u:[f64;2])->([Range;3],[Range;3],[Range;3]){
    let eye=|ends:[Key;2],i:usize|ends.map(|key|Range::exact(f64::from(key.eye[i])));
    let a:[Range;3]=std::array::from_fn(|i|Range::exact(point[i]).sub(affine(eye(old,i),u)));
    let z:[Range;3]=std::array::from_fn(|i|Range::exact(point[i]).sub(affine(eye(new,i),u)));
    let eye_difference:[Range;3]=std::array::from_fn(|i|affine(differ(eye(new,i),eye(old,i)),u));
    let rotated=|displacement:[Range;3]|axes.map(|axis|(0..3).fold(Range::exact(0.),|sum,i|sum.add(axis[i].mul(displacement[i]))));
    // Both lanes have the same proven interpolation, so the common
    // affine world point cancels before applying the angular envelope.
    (rotated(a),rotated(z),rotated(eye_difference))
}
fn clip(r:Range,lo:f64,hi:f64)->bool{r.defined&&r.low>lo&&r.high<hi}
fn differ(a:[Range;2],z:[Range;2])->[Range;2]{std::array::from_fn(|i|a[i].sub(z[i]))}
fn lens(camera:&Camera,ends:[Key;2])->[Range;2]{
    ends.map(|k|Range::exact(k.fov.map(f64::from).unwrap_or(camera.lens)))
}
fn pi()->Range{
    // Adjacent IEEE-754 values bracketing the mathematical constant pi.
    Range::interval(f64::from_bits(0x4009_21fb_5444_2d18),f64::from_bits(0x4009_21fb_5444_2d19))
}
fn half_angle(degrees:Range)->Range{degrees.mul(pi()).div(Range::exact(360.))}
fn decoded_lens(value:&Value,perspective:bool,animated:bool,index:usize)->Result<Range>{
    if value["decodedOpticalUnit"]!=(if perspective{"radians"}else{"metres"}){
        return Err("E_BINDING: independent conventional camera needs its original binary optical units".into());
    }
    let raw=if animated{&value["decodedPerspectiveFieldKeysRadians"][index]}else{&value["decodedOpticalExtent"]};
    let raw=Range::exact(number(raw)?);
    Ok(if perspective{raw.mul(Range::exact(180.)).div(pi())}else{raw})
}
#[derive(Clone,Copy)]
struct Gain{a:Range,z:Range,difference:Range}
fn gain(source:&Camera,old:[Key;2],decoded_lens:[Range;2],u:[f64;2],height:u32,b:&mut Budget,c:&AtomicBool)->Result<Gain>{
    let one=lens(source,old);let two=decoded_lens;
    let extent_a=affine(one,u);let extent_z=affine(two,u);
    let d=affine(differ(one,two),u);
    let h=Range::exact(f64::from(height));
    if !source.perspective{
        let denom=extent_a.mul(extent_z);
        return Ok(Gain{a:h.div(extent_a),z:h.div(extent_z),difference:h.mul(d.neg()).div(denom)});
    }
    let h=h.mul(Range::exact(0.5));
    let a=half_angle(extent_a);let z=half_angle(extent_z);
    // Cotangent is decreasing between 0 and pi/2. Enclosing only the
    // endpoints avoids replacing a broad continuous lens curve by samples.
    let sin_on=|angle:Range,b:&mut Budget|->Result<Range>{
        let lower=sine_cosine(Range::exact(angle.low),false,b,c)?;
        let upper=sine_cosine(Range::exact(angle.high),false,b,c)?;
        Ok(if angle.defined&&angle.low>0.&&angle.high<std::f64::consts::FRAC_PI_2{
            Range::interval(lower.low,upper.high)}else{Range::interval(-1.,1.)})
    };
    let cot=|angle:Range,b:&mut Budget|->Result<Range>{
        let endpoint=|x:f64,b:&mut Budget|->Result<Range>{let p=Range::exact(x);
            Ok(sine_cosine(p,true,b,c)?.div(sine_cosine(p,false,b,c)?))};
        let lower=endpoint(angle.high,b)?;let upper=endpoint(angle.low,b)?;
        Ok(if angle.defined&&angle.low>0.&&angle.high<std::f64::consts::FRAC_PI_2&&lower.defined&&upper.defined{
            Range::interval(lower.low,upper.high)}else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)})
    };
    let sine=sine_cosine(half_angle(d.neg()),false,b,c)?;
    let difference=h.mul(sine).div(sin_on(a,b)?.mul(sin_on(z,b)?));
    Ok(Gain{a:h.mul(cot(a,b)?),z:h.mul(cot(z,b)?),difference})
}

#[derive(Clone,Copy,Default)]
struct Cell{mask:u64,pixel:f64,depth:f64}
fn cell(observer:&Observation,a:&Camera,z:&Camera,old:[Key;2],new:[Key;2],u:[f64;2],carried:u64,rotation:Option<Arc>,decoded_lens:[Range;2],horizontal_scale:Range,
    profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Cell>{
    let gain=gain(a,old,decoded_lens,u,profile.height,b,c)?;
    let rotating_axes=rotation.map(|arc|arc.axes(u,b,c)).transpose()?;
    let horizontal=Gain{a:gain.a,z:gain.z.mul(horizontal_scale),
        difference:gain.difference.add(gain.z.mul(Range::exact(1.).sub(horizontal_scale)))};
    let mut result=Cell::default();
    for (i,p) in observer.points.iter().enumerate(){
        if carried&(1u64<<i)==0{continue;}
        b.charge(896,c)?;
        let (x_ax,y_ax,diff)=if let Some(axes)=rotating_axes{rotated_pair(axes,*p,old,new,u)}else{
            let x=keys(a,*p,old);let y=keys(z,*p,new);
            (x.map(|k|affine(k,u)),y.map(|k|affine(k,u)),std::array::from_fn(|j|affine(differ(x[j],y[j]),u)))
        };
        let dx=x_ax[2];let dy=y_ax[2];
        if !clip(dx,a.near,a.far)||!clip(dy,z.near,z.far)||abs(diff[2])>observer.policy.depth{continue;}
        let mut screen_error=Range::exact(0.);
        let mut inside=true;
        for (j,extent) in [profile.width,profile.height].into_iter().enumerate(){
            let gain=if j==0{horizontal}else{gain};
            let half=f64::from(extent)*0.5;
            let source=gain.a.mul(x_ax[j]);
            let conventional=gain.z.mul(y_ax[j]);
            // Paired interval factorization preserves the common motion:
            // a*x/d-z*y/e=(a-z)*x/d+z*(x-y)/d+z*y*(e-d)/(d*e).
            // Merely subtracting two separately projected sweeping ranges
            // would require arbitrarily tiny intervals for equal curves.
            let weighted=gain.difference.mul(x_ax[j]).add(gain.z.mul(diff[j]));
            let (source,conventional,residual)=if a.perspective{
                (source.div(dx),conventional.div(dy),weighted.div(dx).sub(
                    conventional.mul(diff[2]).div(dx.mul(dy))))
            }else{(source,conventional,weighted)};
            inside&=clip(source,-half,half)&&clip(conventional,-half,half);
            screen_error=screen_error.add(Range::exact(abs(residual)));
        }
        // L1 is a directed upper bound on Euclidean screen displacement.
        if inside&&screen_error.defined&&screen_error.high<=observer.policy.pixel{
            result.mask|=1u64<<i;
            result.pixel=result.pixel.max(screen_error.high);
            result.depth=result.depth.max(abs(diff[2]));
        }
    }
    Ok(result)
}
fn volume(points:&[Point],mask:u64)->Result<bool>{
    let (mut anchor,mut edge,mut plane):(Option<Point>,Option<Point>,Option<Point>)=(None,None,None);
    for (i,p) in points.iter().enumerate(){
        if mask&(1u64<<i)==0{continue;}
        if let Some(first)=anchor{
            let ray=sub(*p,first);
            if let Some(n)=plane{if dot(n,ray).abs()>1e-8{return Ok(true);}}
            else if let Some(e)=edge{
                let n=cross(e,ray);let d=length(n);if d>1e-8{plane=Some(n.map(|v|v/d));}
            }else{let d=length(ray);if d>1e-8{edge=Some(ray.map(|v|v/d));}}
        }else{anchor=Some(*p);}
    }
    Ok(false)
}
pub(super) fn evaluate(observer:&Observation,source:&Value,reopened:&Value,profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some(maximum_checks)=observer.maximum_continuous_checks else{return Ok(Value::Null);};
    let unavailable=|reason:&'static str|json!({"state":"continuous-camera-projection-not-proven",
        "matched":false,"reason":reason,"continuousRasterEquivalence":false});
    let source_track=&source["dolly"];let wire_track=&reopened["cameraDolly"];
    let na=Dolly::count(source_track)?;let nz=Dolly::count(wire_track)?;
    let total=na.checked_add(nz).ok_or("E_LIMIT: both actual independent camera curve keys")?;
    b.reserve(u64::try_from(total)?.checked_mul(192).and_then(|n|n.checked_add(8192))
        .ok_or("E_LIMIT: simultaneously live camera curve observations and bounded subdivision stack")?)?;
    b.charge(u64::try_from(total)?.checked_mul(128).ok_or("E_LIMIT: reopened camera interval readback")?,c)?;
    let old=Dolly::read(source_track,c)?;let new=Dolly::read(wire_track,c)?;
    if old.interpolation!=Interpolation::Linear||new.interpolation!=Interpolation::Linear||
        old.has_orientation()!=new.has_orientation()||old.has_lens()!=new.has_lens()||na!=nz{
        return Ok(unavailable("needs independently bound common exact clocks and affine eye/lens tracks with fixed or exactly shared shortest-arc orientation"));
    }
    let rotating=old.has_orientation();
    for (a,z) in old.keys.iter().zip(&new.keys){
        b.charge(64,c)?;
        let [n,d]=a.rational;let [nn,dd]=z.rational;
        if u128::from(n)*u128::from(dd)!=u128::from(nn)*u128::from(d){
            return Ok(unavailable("actual original and reopened camera interpolation knots differ"));
        }
        if a.orientation!=z.orientation{
            return Ok(unavailable("actual reopened quaternion knots differ from the original in a rotating span"));
        }
    }
    let normalized=|raw:&Value|crate::scene_asset::NativeView::from_value(&json!({"camera":raw})).map(|view|view.value());
    let a=Camera::effective(&normalized(&source["camera"])?["camera"],profile)?;
    let z=Camera::effective(&normalized(&reopened["camera"])?["camera"],profile)?;
    if a.perspective!=z.perspective||!a.perspective&&old.has_lens(){
        return Ok(unavailable("original and reopened camera projection families differ"));
    }
    let raw_aspect=number(&reopened["aspectRatio"])?;
    if raw_aspect<=0.{return Err("E_BINDING: actual reopened camera aspect must be positive".into());}
    let actual_viewport=Range::exact(f64::from(profile.width)).div(Range::exact(f64::from(profile.height)));
    // A standard camera's horizontal optical gain depends on its real
    // aspect declaration, not just the available viewport dimensions.
    let horizontal_scale=actual_viewport.div(Range::exact(raw_aspect));
    // Bound the public pose parameters continuously as well. Translation
    // and lens difference are affine on exactly shared knots, so signed
    // endpoint maxima enclose them over the whole domain. Static axes and
    // planes are independent of every camera interpolation cell.
    let magnitude=|a:Point,z:Point|abs((0..3).fold(Range::exact(0.),|sum,j|
        sum.add(Range::exact(abs(Range::exact(a[j]).sub(Range::exact(z[j])))))));
    let mut eye_bound=0f64;let mut lens_bound=0f64;
    let axis_bound=if rotating{0.}else{
        [(a.right,z.right),(a.up,z.up),(a.forward,z.forward)].into_iter().map(|(x,y)|magnitude(x,y)).fold(0.,f64::max)
    };
    let clip_bound=abs(Range::exact(a.near).sub(Range::exact(z.near))).max(abs(Range::exact(a.far).sub(Range::exact(z.far))));
    if new.has_lens()&&reopened["decodedPerspectiveFieldKeysRadians"].as_array().is_none_or(|v|v.len()!=nz){
        return Err("E_BINDING: complete raw scalar lens accessor is absent from the reopened production camera".into());
    }
    for (i,(x,y)) in old.keys.iter().zip(&new.keys).enumerate(){
        b.charge(96,c)?;
        eye_bound=eye_bound.max(magnitude(x.eye.map(f64::from),y.eye.map(f64::from)));
        let first=x.fov.map(f64::from).unwrap_or(a.lens);
        let last=decoded_lens(reopened,z.perspective,new.has_lens(),i)?;
        lens_bound=lens_bound.max(abs(Range::exact(first).sub(last)));
    }
    let lens_limit=if a.perspective{observer.policy.lens}else{observer.policy.height};
    if eye_bound>observer.policy.eye||axis_bound>observer.policy.basis||clip_bound>observer.policy.frustum||lens_bound>lens_limit{
        return Ok(unavailable("the actual paired camera curve coefficients exceed the signed whole-path pose bounds"));
    }
    let mut visited=0usize;let mut certified=0usize;
    let(mut pixel,mut depth)=(0f64,0f64);
    let mut common=u64::MAX>>(64-observer.points.len());
    let mut actually_rotating=0usize;
    for (i,(x,y)) in old.keys.windows(2).zip(new.keys.windows(2)).enumerate(){
        let encoded_lens=[decoded_lens(reopened,z.perspective,new.has_lens(),i)?,decoded_lens(reopened,z.perspective,new.has_lens(),i+1)?];
        let arc=if let (Some(a),Some(z))=(x[0].orientation,x[1].orientation){
            let Some(arc)=Arc::read(a,z,b,c)? else{
                return Ok(unavailable("an actual shortest camera arc is unresolved near the hemisphere cut or coincident-key boundary"));
            };
            actually_rotating+=usize::from(matches!(arc,Arc::Shortest{..}));
            Some(arc)
        }else{None};
        let mut work=[([0.,0.],0u8);14];
        work[0]=([0.,1.],0);let mut pending=1;
        while pending>0{
            pending-=1;
            let (u,level)=work[pending];
            if visited>=maximum_checks{
                return Ok(unavailable("signed continuous camera interval check allowance was exhausted"));
            }
            visited+=1;b.charge(128+u64::from(common.count_ones())*160,c)?;
            let report=cell(observer,&a,&z,[x[0],x[1]],[y[0],y[1]],u,common,arc,encoded_lens,horizontal_scale,profile,b,c)?;
            if report.mask.count_ones()as usize>=observer.policy.minimum_visible&&volume(&observer.points,report.mask)?{
                common&=report.mask;certified+=1;
                pixel=pixel.max(report.pixel);depth=depth.max(report.depth);
            }else{
                if level==12{return Ok(unavailable("an actual span could not retain common visible noncoplanar anchors within the signed projection bound"));}
                let middle=(u[0]+u[1])*0.5;
                work[pending]=([middle,u[1]],level+1);
                work[pending+1]=([u[0],middle],level+1);pending+=2;
            }
        }
    }
    Ok(json!({"state":if rotating{"certified-continuous-shared-rotation-camera-projection"}else{"certified-continuous-affine-camera-projection"},
        "matched":true,"directedShortestArcCells":actually_rotating,
        "rotationCertificate":if rotating{Some("identical exact decoded quaternion knots and directed common great-circle projection")}else{None},
        "clockCells":na-1,"certifiedIntervalLeaves":certified,"intervalChecks":visited,
        "sameVisibleCalibrationAnchorOrdinalsThroughout":(0..observer.points.len()).filter(|&i|common&(1u64<<i)!=0).collect::<Vec<_>>(),
        "maximumDirectedEyeDisplacementUpperMetres":eye_bound,"maximumDirectedAxisChordUpper":axis_bound,
        "maximumDirectedClipPlaneDisplacementUpperMetres":clip_bound,
        "maximumDirectedLensDisplacementUpper":lens_bound,"decodedOpticalCoefficients":"actual glTF binary lens keys or static frustum extent and authored aspect",
        "decodedFrustumAspectRatio":raw_aspect,"lensDisplacementUnit":if a.perspective{"degrees"}else{"metres"},
        "maximumDirectedAnchorPixelErrorUpperBound":pixel,"maximumDirectedCameraDepthErrorUpperMetres":depth,
        "continuousRasterEquivalence":false,
        "scope":"ideal continuous projection of common world anchors with directed enclosures of the actual original and reopened camera curves"}))
}
