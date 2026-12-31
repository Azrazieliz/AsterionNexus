//! One editable, compactly supported rest-space shape on a prepared
//! E03 strip. Sampling the shape BEFORE skinning makes descendants and
//! planted support use the very same displaced surface as the camera.
//! Neither the original E03 geometry nor its palette is modified here.
use super::*;
use sha2::Digest as _;

fn valid(ok:bool)->Result<()>{
    if ok{Ok(())}else{Err("E_SHAPE: verify rest vertex, support and ordered blend keys".into())}
}
fn dot(a:Vec3,z:Vec3)->f64{a[0]*z[0]+a[1]*z[1]+a[2]*z[2]}

#[derive(Clone,Copy)]
pub(super) struct Brush{
    pub(super) vertices:usize,pub(super) index:usize,pub(super) center:Vec3,
    radius:f64,pub(super) push:[f32;3],
}

impl Brush{
    fn read(row:&Value)->Result<Self>{
        let vertices=positive(&row["vertices"])?;
        let index=usize::try_from(row["vertex"].as_u64().ok_or("E_TYPE: E04 rest vertex")?)?;
        let center=vecn::<3>(&row["rest"])?.map(|v|v as f32 as f64);
        let limit=finite(&row["span"])?;
        let fraction=finite(&row["radius"])?;
        let direction=vecn::<3>(&row["offset"])?;
        valid(row["schema"]=="e04.rest-sculpt/1"&&vertices>=3&&index<vertices&&
            center.iter().all(|v|v.is_finite())&&limit>0.&&fraction>0.&&fraction<1.&&dot(direction,direction)<0.25)?;
        let radius=limit*fraction;
        let push=direction.map(|x|(x*radius)as f32);
        let shift=push.map(f64::from);
        // max ||grad (1-r²)^3|| < 1.72 / radius. A shift shorter than
        // half the radius leaves the continuous map orientation preserving.
        // This is not a discrete topology or collision certificate.
        valid(radius>0.&&radius.is_finite()&&push.iter().any(|&x|x!=0.)&&
            dot(shift,shift)<0.25*radius*radius&&center.iter().zip(shift).any(|(x,d)|f64::from((*x+d)as f32) != *x))?;
        Ok(Self{vertices,index,center,radius,push})
    }
    pub(super) fn disjoint(&self,other:&Self)->bool{
        let d:Vec3=std::array::from_fn(|i|self.center[i]-other.center[i]);
        dot(d,d).sqrt()>=self.radius+other.radius
    }
    fn field(&self,point:Vec3)->(f64,Vec3){
        let unit:Vec3=std::array::from_fn(|i|(point[i]-self.center[i])/self.radius);
        let r2=dot(unit,unit);
        if r2>=1.{return (0.,ZERO)}
        let v=1.-r2;
        (v*v*v,unit.map(|x|-6.*v*v*x/self.radius))
    }
    pub(super) fn delta(&self,point:Vec3)->[f32;3]{
        let (amount,_)=self.field(point);
        self.push.map(|v|(v as f64*amount)as f32)
    }
    pub(super) fn normal_delta(&self,point:Vec3,normal:Vec3)->Result<[f32;3]>{
        valid((dot(normal,normal)-1.).abs()<0.01)?;
        let (amount,g)=self.field(point);
        if amount==0.||g==ZERO{return Ok([0.;3])}
        // Inverse transpose of J = I + push ⊗ grad(amount), normalized.
        // The exported glTF target stores this endpoint minus the original
        // normal; its weight is sampled alongside the position target.
        let d=self.push.map(f64::from);
        let det=1.+dot(d,g);
        valid(det>0.)?;
        let k=dot(d,normal)/det;
        let transformed=std::array::from_fn(|i|normal[i]-g[i]*k);
        let length=libm::sqrt(dot(transformed,transformed));
        valid(length>0.&&length.is_finite())?;
        Ok(std::array::from_fn(|i|(transformed[i]/length-normal[i])as f32))
    }
}

pub(super) struct Shape{
    pub(super) brush:Brush,
    samples:Vec<(usize,f64)>,
}
impl Shape{
    pub(super) fn read(row:&Value,frames:usize,b:&mut Budget<'_>)->Result<Self>{
        let brush=Brush::read(row)?;
        let list=row["keys"].as_array().ok_or("E_TYPE: E04 blend keys")?;
        valid(!list.is_empty()&&list.len()<=frames)?;
        let mut samples=Vec::<(usize,f64)>::new();
        samples.try_reserve_exact(list.len())?;
        for key in list{
            b.charge(256,0)?;b.check()?;
            valid(key.as_array().is_some_and(|v|v.len()==2))?;
            let frame=usize::try_from(key[0].as_u64().ok_or("E_TYPE: E04 blend frame")?)?;
            let weight=finite(&key[1])?;
            valid(frame<frames&&samples.last().is_none_or(|(i,_)|*i<frame)&&(0.0..=1.).contains(&weight))?;
            samples.push((frame,weight));
        }
        Ok(Self{brush,samples})
    }
    pub(super) fn changes(&self,smooth:bool)->bool{
        let first=self.sample(0,smooth);
        self.samples.iter().any(|(_,a)|(*a as f32)!=first)
    }
    pub(super) fn sample(&self,frame:usize,smooth:bool)->f32{
        let next=self.samples.partition_point(|(i,_)|*i<=frame);
        let (left,a)=if next==0{(0,0.)}else{self.samples[next-1]};
        let Some(&(right,b))=self.samples.get(next)else{return a as f32};
        let t=(frame-left)as f64/(right-left)as f64;
        let k=if smooth{t*t*(3.-2.*t)}else{t};
        (a*(1.-k)+b*k)as f32
    }
}

#[derive(Clone,Copy)]
pub(super) struct Blend{pub(super) brush:Brush,pub(super) weight:f32}
impl Blend{
    pub(super) fn apply(&self,point:Vec3)->Result<Vec3>{
        let delta=self.brush.delta(point);
        let posed:Vec3=std::array::from_fn(|i|point[i]+f64::from(delta[i])*f64::from(self.weight));
        valid(posed.iter().all(|v|(*v as f32).is_finite()))?;
        Ok(posed)
    }
    pub(super) fn witness(&self,h:&mut Sha256){
        h.update(b"e04.rest-sculpt/1");
        h.update((self.brush.vertices as u64).to_le_bytes());
        h.update((self.brush.index as u64).to_le_bytes());
        for value in self.brush.center{h.update(value.to_le_bytes());}
        for value in self.brush.push{h.update(value.to_le_bytes());}
        h.update(self.brush.radius.to_le_bytes());
        h.update(self.weight.to_le_bytes());
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    fn brush()->Brush{Brush{vertices:4,index:0,center:ZERO,radius:2.,push:[0.,0.5,0.]}}
    #[test]fn rigid_exterior_and_moving_local_tangent(){
        let p=brush();
        assert_eq!(p.delta(ZERO),[0.,0.5,0.]);
        assert_eq!(p.delta([2.,0.,0.]),[0.;3]);
        assert_eq!(p.normal_delta([3.,0.,0.],[0.,1.,0.]).unwrap(),[0.;3]);
        let m=p.normal_delta([1.,0.,0.],[0.,1.,0.]).unwrap();
        let n=[m[0]as f64,1.+m[1]as f64,m[2]as f64];
        let tangent=[1.,-0.421875,0.];
        assert!(dot(tangent,n).abs()<1e-6&&(dot(n,n)-1.).abs()<1e-6);
        let animated=Blend{brush:p,weight:0.25};
        assert_eq!(animated.apply(ZERO).unwrap(),[0.,0.125,0.]);
    }
    #[test]fn validate_rest_support_and_reject_a_fold_or_wrong_vertex(){
        let mut row=json!({"schema":"e04.rest-sculpt/1","vertex":1,"vertices":3,"rest":[1.,0.,0.],
            "radius":0.5,"span":4.0,"offset":[0.,0.25,0.],"keys":[[0,0.],[4,1.]]});
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let shape=Shape::read(&row,5,&mut b).unwrap();
        assert_eq!(shape.brush.delta([1.,0.,0.]),[0.,0.5,0.]);
        assert!(Shape::read(&row,4,&mut b).is_err());
        row["vertex"]=json!(3);
        assert!(Shape::read(&row,5,&mut b).is_err());
        row["vertex"]=json!(1);
        row["offset"]=json!([0.4,0.4,0.]);
        assert!(Shape::read(&row,5,&mut b).is_err());
    }
    #[test]fn local_weights_advance_across_window_boundaries(){
        let shape=Shape{brush:brush(),samples:vec![(4,1.),(8,0.5)]};
        assert!(shape.changes(true));
        assert_eq!(shape.sample(1,true),0.15625);
        assert_eq!(shape.sample(6,false),0.75);
        assert_eq!(shape.sample(15,true),0.5);
    }
}
