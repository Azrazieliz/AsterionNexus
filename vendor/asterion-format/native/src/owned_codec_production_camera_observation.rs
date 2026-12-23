//! Independent, bounded f64 projection of world-space calibration points
//! using the *effective* original and decoded production camera at each
//! exact comparison sample. This observer never drives the raster cameras.
use super::{number,AtomicBool,Budget,Limits,Result,Value,json};
type Point=[f64;3];
#[path="owned_codec_production_camera_interval.rs"]mod continuous;

fn point(value:&Value)->Result<Point>{
    let a=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: camera observation world vector")?;
    Ok([number(&a[0])?,number(&a[1])?,number(&a[2])?])
}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn dot(a:Point,z:Point)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn length(a:Point)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn unit(a:Point)->Result<Point>{
    let n=length(a);
    if !n.is_finite()||n<=1e-12{return Err("E_EVIDENCE: degenerate actual camera axis".into());}
    Ok(a.map(|v|v/n))
}
struct Camera {
    eye:Point,right:Point,up:Point,forward:Point,near:f64,far:f64,perspective:bool,lens:f64,scale:f64,
}
impl Camera{
    fn effective(value:&Value,profile:&Limits)->Result<Self>{
        let eye=point(&value["position"])?;
        let forward_hint=if value["fixedLookDirection"].is_null(){sub(point(&value["target"])?,eye)}
            else{point(&value["fixedLookDirection"])?};
        let forward=unit(forward_hint)?;
        let up_hint=point(&value["up"])?;
        let (right,up)=if !value["sampledCameraRight"].is_null(){
            // An animated quaternion has already supplied the actual
            // camera basis. Validate the received right/up/forward axes,
            // not just a source quaternion or the legacy target field.
            let right=unit(point(&value["sampledCameraRight"])?)?;
            let up=unit(up_hint)?;
            if dot(cross(forward,up),right)<1.-4e-6||dot(right,up).abs()>4e-6||
                dot(forward,right).abs()>4e-6||dot(forward,up).abs()>4e-6{
                return Err("E_EVIDENCE: invalid observed animated camera basis".into());
            }
            (right,up)
        }else{
            let right=unit(cross(forward,up_hint))?;
            (right,unit(cross(right,forward))?)
        };
        let near=number(&value["near"])?;let far=number(&value["far"])?;
        let (perspective,lens)=match value["projection"].as_str(){
            Some("perspective")=>(true,number(&value["verticalFovDegrees"])?),
            Some("orthographic")=>(false,number(&value["height"])?),
            _=>return Err("E_BINDING: actual effective production camera projection".into()),
        };
        if near<=0.||far<=near||lens<=0.||perspective&&lens>=179.{
            return Err("E_RANGE: actual effective production camera lens and frustum".into());
        }
        let denominator=if perspective{2.*(lens*std::f64::consts::PI/360.).tan()}else{lens};
        let scale=f64::from(profile.height)/denominator;
        if !scale.is_finite()||scale<=0.{return Err("E_NUMERIC: effective production camera projection scale".into());}
        Ok(Self{eye,right,up,forward,near,far,perspective,lens,scale})
    }
    fn project(&self,point:Point,profile:&Limits)->Result<Projection>{
        let from_eye=sub(point,self.eye);
        let x=dot(from_eye,self.right);let y=dot(from_eye,self.up);let depth=dot(from_eye,self.forward);
        let class=if depth<self.near{0}else if depth>self.far{1}else{2};
        if class!=2{return Ok(Projection{class,x:0.,y:0.,depth});}
        let scale=if self.perspective{self.scale/depth}else{self.scale};
        let x=f64::from(profile.width)*0.5+x*scale;
        let y=f64::from(profile.height)*0.5-y*scale;
        if !x.is_finite()||!y.is_finite(){return Err("E_NUMERIC: finite projected camera-calibration coordinate".into());}
        let class=if x>=0.&&y>=0.&&x<f64::from(profile.width)&&y<f64::from(profile.height){3}else{2};
        Ok(Projection{class,x,y,depth})
    }
}
#[derive(Clone,Copy)]
struct Projection{class:u8,x:f64,y:f64,depth:f64}
impl Projection{fn screen_distance(self,z:Self)->f64{(self.x-z.x).hypot(self.y-z.y)}}
struct Bounds{eye:f64,basis:f64,frustum:f64,lens:f64,height:f64,pixel:f64,depth:f64,minimum_visible:usize,minimum_motion:f64}
pub(super) struct Observation{points:Vec<Point>,origin:Vec<(Projection,Projection)>,policy:Bounds,peak_joint_movement:f64,maximum_continuous_checks:Option<usize>}
impl Observation{
    pub(super) fn read(raw:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if raw["schema"]!="asterion.production-camera-projection-observation/1"||raw.as_object().is_none_or(|o|o.len()!=11+usize::from(o.contains_key("maximumContinuousIntervalChecks"))){
            return Err("E_TYPE: typed independent production lower-level camera projection policy".into());
        }
        let rows=raw["worldCalibrationPointsMetres"].as_array().filter(|v|(4..=64).contains(&v.len()))
            .ok_or("E_LIMIT: four through sixty-four signed camera calibration points")?;
        let limit=|field:&str,maximum:f64|->Result<f64>{
            let v=number(&raw[field])?;
            if !(0. ..=maximum).contains(&v){return Err("E_SCOPE: independently bounded production camera tolerances".into());}Ok(v)
        };
        let policy=Bounds{eye:limit("maximumEyeDisplacementMetres",0.01)?,basis:limit("maximumAxisChordError",0.01)?,
            frustum:limit("maximumClipPlaneDisplacementMetres",0.01)?,lens:limit("maximumVerticalFieldErrorDegrees",0.1)?,
            height:limit("maximumOrthographicHeightDisplacementMetres",0.01)?,pixel:limit("maximumAnchorDisplacementPixels",1.)?,
            depth:limit("maximumAnchorDepthDisplacementMetres",0.01)?,minimum_motion:limit("minimumObservedMotionPixels",1024.)?,
            minimum_visible:usize::try_from(raw["minimumJointVisibleAnchorPoints"].as_u64().ok_or("E_TYPE: explicit common calibration anchor coverage")?)?};
        if !(4..=rows.len()).contains(&policy.minimum_visible)||policy.minimum_motion<=policy.pixel{
            return Err("E_SCOPE: camera tracking evidence must outlast the signed pixel tolerance and retain four visible anchors".into());
        }
        b.reserve(u64::try_from(rows.len())?.checked_mul(192).ok_or("E_LIMIT: retained camera calibration coordinates and baseline")?)?;
        let mut points=Vec::new();points.try_reserve_exact(rows.len())?;
        let mut origin=Vec::new();origin.try_reserve_exact(rows.len())?;
        for raw in rows{
            b.charge(96,c)?;
            let p=point(raw)?;
            if p.iter().any(|axis|axis.abs()>1e9)||points.contains(&p){
                return Err("E_SCOPE: finite distinct camera world calibration points in the admitted metric scale".into());
            }
            points.push(p);
        }
        let maximum_continuous_checks=raw.get("maximumContinuousIntervalChecks").map(|v|->Result<usize>{
            Ok(usize::try_from(v.as_u64().filter(|n|(1..=16_384).contains(n))
                .ok_or("E_SCOPE: signed whole-interval camera work grant")?)?)
        }).transpose()?;
        Ok(Self{points,origin,policy,peak_joint_movement:0.,maximum_continuous_checks})
    }

    pub(super) fn compare(&mut self,source:&Value,decoded:&Value,profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.charge(1024,c)?;
        let a=Camera::effective(source,profile)?;let z=Camera::effective(decoded,profile)?;
        let eye=length(sub(a.eye,z.eye));
        let axes=[length(sub(a.right,z.right)),length(sub(a.up,z.up)),length(sub(a.forward,z.forward))].into_iter().fold(0.,f64::max);
        let frustum=(a.near-z.near).abs().max((a.far-z.far).abs());
        let lens=(a.lens-z.lens).abs();
        let mut common=0usize;let mut class_differences=0usize;
        let(mut pixel,mut depth,mut moved)=(0f64,0f64,0f64);
        let seed=self.origin.is_empty();
        // Keep a well-conditioned affinely independent common-visible set,
        // not four nominal IDs on one line or in one plane.
        let(mut anchor,mut edge,mut plane,mut volume):(Option<Point>,Option<Point>,Option<Point>,bool)=(None,None,None,false);
        for (i,p) in self.points.iter().enumerate(){
            b.charge(320,c)?;
            let x=a.project(*p,profile)?;let y=z.project(*p,profile)?;
            class_differences+=usize::from(x.class!=y.class);
            if x.class==3&&y.class==3{
                common+=1;
                pixel=pixel.max(x.screen_distance(y));depth=depth.max((x.depth-y.depth).abs());
                if let Some(first)=anchor{
                    let from=sub(*p,first);
                    if let Some(normal)=plane{if dot(normal,from).abs()>1e-8{volume=true;}}
                    else if let Some(along)=edge{
                        let side=cross(along,from);if length(side)>1e-8{plane=Some(unit(side)?);}
                    }else if length(from)>1e-8{edge=Some(unit(from)?);}
                }else{anchor=Some(*p);}
                if !seed{
                    let (u,v)=self.origin[i];
                    if u.class==3&&v.class==3{
                        let d=(x.x-u.x,x.y-u.y);let f=(y.x-v.x,y.y-v.y);
                        // Change must occur on the very same calibrated
                        // point in both actual tracks, in the same direction.
                        if d.0*f.0+d.1*f.1>0.{moved=moved.max(x.screen_distance(u).min(y.screen_distance(v)));}
                    }
                }
            }
            if seed{self.origin.push((x,y));}
        }
        let p=&self.policy;
        self.peak_joint_movement=self.peak_joint_movement.max(moved);
        let matched=a.perspective==z.perspective&&eye<=p.eye&&axes<=p.basis&&frustum<=p.frustum&&
            lens<=(if a.perspective{p.lens}else{p.height});
        Ok(json!({"matched":matched&&common>=p.minimum_visible&&volume&&class_differences==0&&pixel<=p.pixel&&depth<=p.depth,
            "sourceEffectiveCamera":source,"reopenedEffectiveCamera":decoded,"jointVisibleCalibrationPoints":common,
            "containsNoncoplanarJointVisibleCalibrationPoints":volume,"viewFrustumClassificationDisagreements":class_differences,
            "eyeDisplacementMetres":eye,"maximumAxisChordError":axes,"maximumClipPlaneDisplacementMetres":frustum,
            "verticalFieldDifferenceDegrees":if a.perspective&&z.perspective{Some(lens)}else{None},
            "orthographicHeightDisplacementMetres":if !a.perspective&&!z.perspective{Some(lens)}else{None},
            "maximumAnchorDisplacementPixels":pixel,"maximumAnchorDepthDisplacementMetres":depth,
            "jointObservedCalibrationPointMotionPixels":moved}))
    }
    pub(super) fn continuous(&self,source:&Value,reopened:&Value,profile:&Limits,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.with_live_scope(|b|continuous::evaluate(self,source,reopened,profile,b,c))
    }
    pub(super) fn motion(&self)->(bool,f64){
        (self.peak_joint_movement>=self.policy.minimum_motion,self.peak_joint_movement)
    }
}
