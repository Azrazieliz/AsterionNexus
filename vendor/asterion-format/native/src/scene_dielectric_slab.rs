//! Effective parallel dielectric sheet: two incoherent optical interfaces
//! separated by a signed normal thickness. The outgoing background ray
//! keeps its line; this law solves forward radiance, not lateral refraction,
//! coherent films, or separate reflected images.
use super::{json,vector3,Result,V3,Value};

#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct Law{relative_index:V3,absorption_inverse_metres:V3,normal_thickness_metres:f32}
impl Law{
    pub(super) fn read(v:&Value)->Result<Self>{
        if v["schema"]!="asterion.native-parallel-dielectric-slab-transmission/1"||
            v.as_object().is_none_or(|m|m.len()!=4){
            return Err("E_TYPE: exact native parallel dielectric slab port".into());
        }
        let relative_index=vector3(&v["relativeRefractiveIndexLinearRGB"])?;
        let absorption_inverse_metres=vector3(&v["inverseMetresLinearRGB"])?;
        let normal_thickness_metres=v["normalThicknessMetres"].as_f64().filter(|n|*n>0.&&*n<=f64::from(f32::MAX))
            .ok_or("E_RANGE: actual dielectric sheet normal thickness in metres")? as f32;
        // A surrounding medium identical on both sides is implicit. This
        // low-to-high interface is not treated as an arbitrary medium stack.
        if normal_thickness_metres<=0.||relative_index.iter().any(|n|*n<1.)||
            absorption_inverse_metres.iter().any(|n|*n<0.){
            return Err("E_RANGE: finite nonnegative Beer coefficient and slab index >= its exterior".into());
        }
        Ok(Self{relative_index,absorption_inverse_metres,normal_thickness_metres})
    }
    pub(super) fn transmission(self,cosine:f64)->V3{
        self.coefficients(cosine).map(|p|((p.s+p.p)*0.5)as f32)
    }
    pub(super) fn describe(self)->Value{
        json!({"schema":"asterion.native-parallel-dielectric-slab-transmission/1",
            "relativeRefractiveIndexLinearRGB":self.relative_index,
            "inverseMetresLinearRGB":self.absorption_inverse_metres,
            "normalThicknessMetres":self.normal_thickness_metres,
            "normalIncidenceTransmissionLinearRGB":self.transmission(1.),
            "scope":"forward angular transmission, no lateral refraction or separate reflected image"})
    }
    fn coefficients(self,cosine:f64)->[Coefficients;3]{
        std::array::from_fn(|k|coefficients(cosine,f64::from(self.relative_index[k]),
            f64::from(self.absorption_inverse_metres[k])*f64::from(self.normal_thickness_metres)))
    }
}
#[derive(Clone,Copy)]
struct Coefficients{s:f64,p:f64,cross:f64}
impl Coefficients{
    fn same(v:f64)->Self{Self{s:v,p:v,cross:v}}
}
pub(super) fn transmission_channel(cosine:f64,index:f64,depth:f64)->f64{
    let p=coefficients(cosine,index,depth);(p.s+p.p)*0.5
}
fn coefficients(cosine:f64,index:f64,depth:f64)->Coefficients{
    let cosine=cosine.abs().min(1.);
    if index==1.{
        return Coefficients::same(if depth==0.{1.}else if cosine==0.{0.}else{libm::exp(-depth/cosine)});
    }
    if cosine==0.{return Coefficients::same(0.);}
    // Snell's law, with an explicit positive in-medium cosine.
    let internal=libm::sqrt(((index-1.)*(index+1.)+cosine*cosine)/(index*index));
    let one_way=libm::exp(-depth/internal);
    let loss=-libm::expm1(-depth/internal);
    let crossing=|a:f64,z:f64|(4.*a*z/((a+z)*(a+z))).clamp(0.,1.);
    let s=crossing(cosine,index*internal);
    let p=crossing(index*cosine,internal);
    // Sum incoherent internal round trips independently per polarization.
    let power=|t:f64|{
        let d=(loss+one_way*t)*(1.+one_way*(1.-t));
        if d>0.{(one_way*t*t/d).clamp(0.,1.)}else{0.}
    };
    let (a,z)=(power(s),power(p));
    // On each path the s/p amplitudes still act on the same input ray.
    // Sum those cross terms path by path, not sqrt(sum s * sum p).
    let product=libm::sqrt((1.-s)*(1.-p));
    let d=(loss+one_way*(s+p-s*p)/(1.+product))*(1.+one_way*product);
    let cross=if d>0.{(one_way*s*p/d).clamp(0.,libm::sqrt(a*z))}else{0.};
    Coefficients{s:a,p:z,cross}
}

type Axis=[f64;3];
fn cross(a:Axis,b:Axis)->Axis{[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]}
fn dot(a:Axis,b:Axis)->f64{a.into_iter().zip(b).map(|(a,b)|a*b).sum()}
fn normalize(a:Axis)->Option<Axis>{
    let length=a[0].hypot(a[1]).hypot(a[2]);
    (length>0.&&length.is_finite()).then(||a.map(|x|x/length))
}

/// Linear Stokes state of a ray. Sources and detector channels are
/// unpolarized; each admitted nondepolarizing sheet composes in its actual
/// s/p frame. No external polarizer input, phase retardance or inter-sheet
/// secondary reflected beam is represented by this retained through-path.
#[derive(Clone,Copy)]
pub(super) struct Beam{axis:Axis,basis:[Axis;2],intensity:Axis,q:Axis,u:Axis}
impl Beam{
    pub(super) fn new(direction:Axis)->Result<Self>{
        let axis=normalize(direction).ok_or("E_BINDING: actual finite dielectric path direction")?;
        let seed=if axis[0].abs()<0.8{[1.,0.,0.]}else{[0.,1.,0.]};
        let basis_s=normalize(cross(axis,seed)).ok_or("E_NUMERIC: coherent transverse frame for actual dielectric ray")?;
        Ok(Self{axis,basis:[basis_s,cross(axis,basis_s)],intensity:[1.;3],q:[0.;3],u:[0.;3]})
    }
    pub(super) fn intensity(&self)->V3{self.intensity.map(|v|v as f32)}
    pub(super) fn pass(&mut self,law:Law,normal:V3)->Result<()>{
        let normal=normalize(normal.map(f64::from)).ok_or("E_BINDING: actual finite posed dielectric normal")?;
        let cosine=dot(normal,self.axis).abs().min(1.);
        let (cos2,sin2)=if let Some(s)=normalize(cross(normal,self.axis)){
            let x=dot(s,self.basis[0]);let y=dot(s,self.basis[1]);
            (x*x-y*y,2.*x*y)
        }else{(1.,0.)}; // Exact normal incidence has no preferred s/p axes.
        for (k,t) in law.coefficients(cosine).into_iter().enumerate(){
            let (i,q,u)=(self.intensity[k],self.q[k],self.u[k]);
            let (q,u)=(cos2*q+sin2*u,-sin2*q+cos2*u);
            let half_sum=(t.s+t.p)*0.5;let half_difference=(t.s-t.p)*0.5;
            let transmitted=half_sum*i+half_difference*q;
            let qq=half_difference*i+half_sum*q;
            let uu=t.cross*u;
            let (q,u)=(cos2*qq-sin2*uu,sin2*qq+cos2*uu);
            let limit=256.*f64::EPSILON;
            if !transmitted.is_finite()||!q.is_finite()||!u.is_finite()||
                transmitted< -limit||transmitted>i+limit||q.hypot(u)>transmitted+limit{
                return Err("E_NUMERIC: passive polarization and finite energy must survive actual layered dielectric transport".into());
            }
            self.intensity[k]=transmitted.clamp(0.,i);
            let magnitude=q.hypot(u);
            let guard=if magnitude>self.intensity[k]&&magnitude>0.{self.intensity[k]/magnitude}else{1.};
            self.q[k]=q*guard;self.u[k]=u*guard;
        }
        Ok(())
    }
}
