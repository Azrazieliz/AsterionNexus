//! Retained native submerged/floating numerical pressure half-holds.
//! The producer's Cayley motion replays from its actual inertial state,
//! not from arbitrary interpolated positions. The display basis keeps
//! its own scope: it does not upgrade the chord pair-collision proof.
use super::{array,interval::Range,real,Budget,Result,Value};
use std::sync::atomic::AtomicBool;

pub(crate) const SCHEMA:&str="asterion.native-spatial-rigid-replay-window/1";
pub(crate) const SCOPE:&str="actual-pose-and-rates-of-solved-pressure-holds; body-sphere-hydraulic-clearance; no curved-pair-collision-claim";
type V=[Range;3];
fn e(x:f64)->Range{Range::exact(x)}
fn cross(x:V,y:V)->V{std::array::from_fn(|i|{let(j,k)=((i+1)%3,(i+2)%3);x[j].mul(y[k]).sub(x[k].mul(y[j]))})}
fn dot(x:V,y:V)->Range{(0..3).fold(e(0.),|q,k|q.add(x[k].mul(y[k])))}
fn add(x:V,y:V)->V{std::array::from_fn(|k|x[k].add(y[k]))}
fn inside(x:Range,t:f64)->bool{x.defined&&x.low>= -t&&x.high<=t}
fn vector(value:&Value)->Result<[f64;3]>{
    let row=array(value)?;
    if row.len()!=3{return Err("E_BINDING: exact spatial replay three-vector extent".into());}
    Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?])
}
#[derive(Clone,Copy)]
pub(crate) struct Model<'a>{pub name:&'a str,pub centre:[f64;3],pub radius:f64,pub projection:f64,position:f64,chart:f64}
impl<'a> Model<'a>{
    pub fn read(v:&'a Value)->Result<Self>{
        if v["schema"]!="asterion.native-spatial-rigid-replay-model/1"||v.as_object().is_none_or(|v|v.len()!=7){
            return Err("E_BINDING: exact native spatial rigid playback model".into());
        }
        let value=Self{name:v["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: exact original replay body identity")?,
            centre:vector(&v["originalCentreOfMassMetres"])?,radius:real(&v["verifiedSolidSphereRadiusMetres"])?,
            projection:real(&v["maximumRigidProjectionErrorMetres"])?,position:real(&v["maximumTranslationResidualMetres"])?,
            chart:real(&v["maximumQuaternionChartResidual"])?};
        if [value.radius,value.projection,value.position,value.chart].iter().any(|v|*v<=0.){
            return Err("E_BINDING: original rigid sphere and finite positive phased replay bounds".into());
        }
        Ok(value)
    }
    pub fn original_point(self,point:[f64;3])->Result<()>{
        let delta=std::array::from_fn::<_,3,_>(|k|e(point[k]).sub(e(self.centre[k])));
        let squared=delta.into_iter().fold(e(0.),|r,v|r.add(v.square()));
        let radius=e(self.radius).square();
        if !squared.defined||!radius.defined||squared.high>radius.high{
            return Err("E_EVIDENCE: original native rigid material point is outside measured swept sphere".into());
        }
        Ok(())
    }
}
#[derive(Clone,Copy,Debug,PartialEq)]
pub(crate) struct Phase{pub shift:[f64;3],linear:[f64;3],chart:[f64;3],angular:[f64;3]}
impl Phase{
    pub fn read(value:&Value)->Result<Self>{
        if value.as_object().is_none_or(|p|p.len()!=4){return Err("E_BINDING: exact replay original rigid phase shape".into());}
        Ok(Self{shift:vector(&value["displacementWorldMetres"])?,linear:vector(&value["velocityWorldMetresPerSecond"])?,
            chart:vector(&value["unitQuaternionChart"])?,angular:vector(&value["angularVelocityWorldRadiansPerSecond"])?})
    }
    pub fn initial(self)->bool{self.shift==[0.;3]&&self.linear==[0.;3]&&self.chart==[0.;3]&&self.angular==[0.;3]}
    pub fn project(self,point:[f64;3],centre:[f64;3])->Result<[f64;3]>{
        Pose{shift:self.shift,vector:self.chart,scalar:1.}.project(point,centre)
    }
}
#[derive(Clone,Copy)]
pub(crate) struct Piece{pub start:f64,pub end:f64,dt:f64,pub initial:Phase,pub terminal:Phase}
#[derive(Clone,Copy)]
pub(crate) struct Pose{shift:[f64;3],vector:[f64;3],scalar:f64}
impl Pose{
    pub fn project(self,point:[f64;3],centre:[f64;3])->Result<[f64;3]>{
        let cross=|a:[f64;3],z:[f64;3]|std::array::from_fn::<_,3,_>(|k|{let(i,j)=((k+1)%3,(k+2)%3);a[i]*z[j]-a[j]*z[i]});
        let scale=self.vector.into_iter().map(f64::abs).fold(self.scalar.abs(),f64::max);
        if !scale.is_finite()||scale<=0.{return Err("E_NUMERIC: finite original projective rotation norm".into());}
        let q=self.vector.map(|v|v/scale);let w=self.scalar/scale;
        let n=w*w+q.iter().map(|x|x*x).sum::<f64>();
        let d=std::array::from_fn(|k|point[k]-centre[k]);
        let u=cross(q,d);let z=cross(q,u);
        let out=std::array::from_fn(|k|centre[k]+self.shift[k]+d[k]+2.*(w*u[k]+z[k])/n);
        if out.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: native exact-rigidity replay projection overflow".into());}
        Ok(out)
    }
}
impl Piece{
    pub fn read(value:&Value,model:Model<'_>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.charge(1250,c)?;
        let range=array(&value["rangeSeconds"])?;
        if range.len()!=2||value.as_object().is_none_or(|v|v.len()!=4){
            return Err("E_BINDING: exact original spatial pressure half-hold extent and phases".into());
        }
        let p=Self{start:real(&range[0])?,end:real(&range[1])?,dt:real(&value["integratedHalfStepSeconds"])?,
            initial:Phase::read(&value["initial"] )?,terminal:Phase::read(&value["terminal"])?};
        let time_error=e(8.*f64::EPSILON).mul(e(p.start.abs().max(p.end.abs()).max(p.dt)));
        if p.start<0.||p.end<=p.start||p.dt<=0.||!time_error.defined||time_error.high>=p.dt||
            !inside(e(p.end).sub(e(p.start)).sub(e(p.dt)),time_error.high){
            return Err("E_CLOCK: retained solver half-step has incompatible binary64 display clock projection".into());
        }
        let (shift,xyz,w)=p.directed_pose(e(1.));
        for k in 0..3{
            if !inside(shift[k].sub(e(p.terminal.shift[k])),model.position)||
                !inside(xyz[k].div(w).sub(e(p.terminal.chart[k])),model.chart){
                return Err("E_EVIDENCE: retained spatial phase misses actual native half-hold centre or proper rotation".into());
            }
            let speed=Range::interval(p.initial.linear[k].min(p.terminal.linear[k]),p.initial.linear[k].max(p.terminal.linear[k]));
            let extent=e(model.centre[k]).add(e(p.initial.shift[k])).add(Range::interval(0.,p.dt).mul(speed))
                .add(Range::interval(-model.radius,model.radius));
            if !extent.defined||extent.low< -(f32::MAX as f64)||extent.high>f32::MAX as f64{
                return Err("E_RANGE: complete native rigid sphere replay cannot fit renderer position precision".into());
            }
        }
        Ok(p)
    }
    fn fraction(self,elapsed:f64)->Result<f64>{
        if elapsed<self.start||elapsed>self.end||!elapsed.is_finite(){return Err("E_CLOCK: sampled outside actual spatial pressure hold".into());}
        Ok(((elapsed-self.start)/(self.end-self.start)).clamp(0.,1.))
    }
    fn directed_pose(self,u:Range)->(V,V,Range){
        let t=e(self.dt).mul(u);
        // Independent directed polynomial directly evaluates the retained
        // solver centre and integrated half-step angular generator.
        let integrate=|v0:[f64;3],v1:[f64;3]|std::array::from_fn::<_,3,_>(|k|
            t.mul(e(v0[k]).add(e(v1[k]).sub(e(v0[k])).mul(e(0.5)).mul(u))));
        let shift=add(self.initial.shift.map(e),integrate(self.initial.linear,self.terminal.linear));
        let half=integrate(self.initial.angular,self.terminal.angular).map(|x|x.mul(e(0.5)));
        let q=self.initial.chart.map(e);
        (shift,add(add(half,q),cross(half,q)),e(1.).sub(dot(half,q)))
    }
    pub fn sample(self,elapsed:f64)->Result<Pose>{
        let u=self.fraction(elapsed)?;
        if u==0.||u==1.{
            let p=if u==0.{self.initial}else{self.terminal};
            return Ok(Pose{shift:p.shift,vector:p.chart,scalar:1.});
        }
        let t=u*self.dt;
        let evaluate=|a:[f64;3],z:[f64;3]|std::array::from_fn::<_,3,_>(|k|t*(a[k]+0.5*u*(z[k]-a[k])));
        let advance=evaluate(self.initial.linear,self.terminal.linear);
        let w=evaluate(self.initial.angular,self.terminal.angular).map(|v|v*0.5);
        let q=self.initial.chart;
        let scalar=1.-(0..3).map(|k|w[k]*q[k]).sum::<f64>();
        let xyz=std::array::from_fn(|k|{let(i,j)=((k+1)%3,(k+2)%3);w[k]+q[k]+w[i]*q[j]-w[j]*q[i]});
        let shift=std::array::from_fn(|k|self.initial.shift[k]+advance[k]);
        if !scalar.is_finite()||xyz.iter().chain(&shift).any(|x|!x.is_finite()){
            return Err("E_NUMERIC: finite original native projective rigid pose".into());
        }
        Ok(Pose{shift,vector:xyz,scalar})
    }
    pub(super) fn directed_transform(self,elapsed:f64)->Result<([Range;3],[Range;4])>{
        let u=self.fraction(elapsed)?;
        if u==0.||u==1.{
            let p=if u==0.{self.initial}else{self.terminal};
            return Ok((p.shift.map(e),[e(p.chart[0]),e(p.chart[1]),e(p.chart[2]),e(1.)]));
        }
        let (shift,q,w)=self.directed_pose(e(u));
        Ok((shift,[q[0],q[1],q[2],w]))
    }
    pub(super) fn directed_limit(self,elapsed:f64)->Result<([Range;3],[Range;4])>{
        let u=self.fraction(elapsed)?;
        let (shift,vector,scalar)=self.directed_pose(e(u));
        Ok((shift,[vector[0],vector[1],vector[2],scalar]))
    }
    pub(super) fn motion_enclosures(self,b:&mut Budget,c:&AtomicBool)->Result<(Range,Range)>{
        let width=e(self.end).sub(e(self.start));
        let norm=|v:V,b:&mut Budget|super::interval::sqrt_range(v.iter().fold(e(0.),|q,v|q.add(v.square())),b,c);
        let l=norm(std::array::from_fn(|i|e(self.terminal.linear[i]).sub(e(self.initial.linear[i]))),b)?;
        let [a,z]=[norm(self.initial.angular.map(e),b)?,norm(self.terminal.angular.map(e),b)?];
        let ratio=e(self.dt).div(width);
        let peak=if a.defined&&z.defined{e(a.high.max(z.high))}else{Range::interval(1.,0.)};
        // Cayley relative quaternion is (c(t),1)/sqrt(1+|c|²).
        // Normalization is 1-Lipschitz along that curve and true
        // rotation angle has twice the unit-quaternion arc length.
        Ok((l.mul(ratio).div(width),peak.mul(ratio)))
    }
    pub fn observe(self,elapsed:f64,model:Model<'_>,point:[f64;3])->Result<V>{
        let u=self.fraction(elapsed)?;
        let p=if u==0.{Some(self.initial)}else if u==1.{Some(self.terminal)}else{None};
        let (shift,q,w)=if let Some(p)=p{(p.shift.map(e),p.chart.map(e),e(1.))}
            else{self.directed_pose(e(u))};
        let norm=w.square().add(q.iter().fold(e(0.),|r,z|r.add(z.square())));
        let d=std::array::from_fn::<_,3,_>(|k|e(point[k]).sub(e(model.centre[k])));
        let u=dot(q,d);let cross=cross(q,d);let cosine=w.square().sub(q.iter().fold(e(0.),|r,p|r.add(p.square())));
        let pose=std::array::from_fn(|k|e(model.centre[k]).add(shift[k]).add(
            cosine.mul(d[k]).add(e(2.).mul(q[k].mul(u).add(w.mul(cross[k])))).div(norm)));
        if pose.iter().any(|v|!v.defined){return Err("E_EVIDENCE: independent original six-axis renderer sample is unresolved".into());}
        Ok(pose)
    }
}
pub(crate) fn rows<'a>(value:&'a Value,clock:&Value)->Result<(&'a Value,&'a [Value])>{
    if value["schema"]!=SCHEMA||value["scope"]!=SCOPE||value["clock"]!=*clock||value.as_object().is_none_or(|v|v.len()!=5){
        return Err("E_BINDING: native spatial rigid half-holds do not match exact solved frame clock and limited proof scope".into());
    }
    let holds=array(&value["holds"])?;
    if holds.is_empty()||holds.len()%2!=0{return Err("E_CLOCK: retained complete two-half spatial pressure steps".into());}
    Ok((&value["model"],holds))
}
pub(crate) fn piece_at(rows:&[Value],model:Model<'_>,elapsed:f64,b:&mut Budget,c:&AtomicBool)->Result<Piece>{
    let mut a=0usize;let mut z=rows.len();
    while a<z{
        b.charge(47,c)?;
        let mid=a+(z-a)/2;
        if real(&rows[mid]["rangeSeconds"][1])?<=elapsed{a=mid+1;}else{z=mid;}
    }
    Piece::read(rows.get(a.min(rows.len()-1)).ok_or("E_CLOCK: original nonempty retained spatial pieces")?,model,b,c)
}

#[cfg(test)]
mod authored_fixtures{
    use super::*;
    use serde_json::json;

    #[test]
    fn projective_pressure_pose_keeps_length_when_the_original_chart_denominator_crosses_zero(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<22);
        let truth=json!({"schema":"asterion.native-spatial-rigid-replay-model/1","component":"hull",
            "originalCentreOfMassMetres":[0.,0.,0.],"verifiedSolidSphereRadiusMetres":1.01,
            "maximumRigidProjectionErrorMetres":1e-10,"maximumTranslationResidualMetres":1e-10,
            "maximumQuaternionChartResidual":1e-10});
        let model=Model::read(&truth).unwrap();
        let endpoint=|s,v,q|json!({"displacementWorldMetres":[s,0.,0.],"velocityWorldMetresPerSecond":[v,0.,0.],
            "unitQuaternionChart":[q,0.,0.],"angularVelocityWorldRadiansPerSecond":[2.5,0.,0.]});
        let hold=json!({"rangeSeconds":[0.,1.],"integratedHalfStepSeconds":1.,
            "initial":endpoint(0.,0.,2.),"terminal":endpoint(1.,2.,-13./6.)});
        let valid=Piece::read(&hold,model,&mut b,&c).unwrap();
        let p=[0.,1.,0.];
        model.original_point(p).unwrap();
        let pose=valid.sample(0.4).unwrap().project(p,model.centre).unwrap();
        assert!((pose[0]-0.16).abs()<1e-13&&(pose[1]+1.).abs()<1e-13&&pose[2].abs()<1e-13);
        let independently=valid.observe(0.4,model,p).unwrap();
        assert!(independently.iter().zip(pose).all(|(r,q)|inside(r.sub(e(q)),1e-12)));
        let mut forged=hold.clone();forged["terminal"]["unitQuaternionChart"]=json!([2.,0.,0.]);
        assert!(Piece::read(&forged,model,&mut b,&c).is_err());
        let mut forged_clock=hold;
        forged_clock["integratedHalfStepSeconds"]=json!(0.99);
        assert!(Piece::read(&forged_clock,model,&mut b,&c).is_err());
    }
}
