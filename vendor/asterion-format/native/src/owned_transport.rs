//! Bounded spectral Monte Carlo transport over actual, file-owned native state.
//!
//! The kernel owns no scene prior, material recognizer, camera estimator, image
//! model or artistic rule. An E02 file supplies those mechanisms independently.
//! Its immutable program supplies the transport admission and numerical policy;
//! the scene supplies real triangles, spectra, light powers and lens units.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;
#[path="owned_transport_thin_film.rs"]mod thin_film;
pub(crate) const THIN_FILM:&str="asterion.transport-transparent-thin-film/1";
#[path="owned_transport_anisotropic.rs"]mod anisotropic;
pub(crate) const ANISOTROPIC_SURFACE:&str="asterion.transport-anisotropic-microfacet/1";
#[path="owned_transport_fields.rs"]mod fields;
#[path="owned_transport_volume.rs"]mod volume;
#[path="owned_transport_motion.rs"]mod motion;
#[path="owned_transport_sampling.rs"]mod sampling;
#[path="owned_transport_specular.rs"]mod specular;
pub(crate) use specular::POLICY as PLANAR_POINT_REFRACTION;

const PI:f64=std::f64::consts::PI;
#[derive(Clone,Copy,Debug)]
struct V([f64;3]);
impl V{
    fn add(self,r:Self)->Self{Self([self.0[0]+r.0[0],self.0[1]+r.0[1],self.0[2]+r.0[2]])}
    fn sub(self,r:Self)->Self{Self([self.0[0]-r.0[0],self.0[1]-r.0[1],self.0[2]-r.0[2]])}
    fn scale(self,s:f64)->Self{Self([self.0[0]*s,self.0[1]*s,self.0[2]*s])}
    fn dot(self,r:Self)->f64{self.0.iter().zip(r.0).map(|(a,b)|a*b).sum()}
    fn cross(self,r:Self)->Self{Self([self.0[1]*r.0[2]-self.0[2]*r.0[1],self.0[2]*r.0[0]-self.0[0]*r.0[2],self.0[0]*r.0[1]-self.0[1]*r.0[0]])}
    fn norm(self)->f64{libm::sqrt(self.dot(self))}
    fn unit(self)->Result<Self>{let n=self.norm();if !n.is_finite()||n<=0.{return Err("E_NUMERIC: zero or nonfinite transport direction".into());}Ok(self.scale(1./n))}
}
fn real(v:&Value)->Result<f64>{let number=v.as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite physical transport scalar")?;
    if v.as_i64().is_some_and(|i|number as i128!=i as i128)||v.as_u64().is_some_and(|i|number as i128!=i as i128){return Err("E_NUMERIC: integer physical input is not represented exactly by the declared binary64 policy".into());}Ok(number)}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: transport integer extent")?)?)}
fn vec3(v:&Value)->Result<V>{let a=v.as_array().filter(|a|a.len()==3).ok_or("E_TYPE: actual physical three-vector")?;Ok(V([real(&a[0])?,real(&a[1])?,real(&a[2])?]))}
fn reserve(b:&mut Budget,n:usize,width:usize)->Result<()>{b.reserve(u64::try_from(n.checked_mul(width).ok_or("E_LIMIT: transport allocation")?)?)}
fn spectrum(v:&Value,n:usize,maximum:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let rows=v.as_array().filter(|rows|rows.len()==n).ok_or("E_TYPE: actual spectrum matches the owned wavelength table")?;
    reserve(b,n,8)?;rows.iter().map(|v|{b.charge(1,c)?;let v=real(v)?;if v<0.||maximum.is_some_and(|m|v>m){return Err("E_TYPE: physical spectrum outside its declared domain".into());}Ok(v)}).collect()
}
struct Rng{seed:[u8;32],counter:u64}
impl Rng{
    fn next(&mut self,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        b.charge(1,c)?;let mut h=Sha256::new();h.update(b"asterion-owned-spectral-transport-v1");h.update(self.seed);h.update(self.counter.to_le_bytes());
        self.counter=self.counter.checked_add(1).ok_or("E_LIMIT: transport random stream exhausted")?;
        // Fifty-two mantissa bits plus an exactly represented half step keep
        // every variate strictly inside (0,1), including the largest hash.
        let hash=h.finalize();let n=u64::from_le_bytes(hash[..8].try_into()?);Ok(((n>>12)as f64+0.5)*(1./4503599627370496.))
    }
}
#[derive(Clone,Copy)]struct Ray{origin:V,direction:V}
#[derive(Clone,Copy)]struct Triangle{points:[V;3],normal:V,vertex_normals:Option<[V;3]>,area:f64,material:usize,object:usize}
struct Material{kind:String,reflectance:Vec<f64>,eta:Vec<f64>,k:Vec<f64>,emission:Vec<f64>,roughness:f64,two_sided:bool,medium:Option<usize>,fields:fields::Fields,anisotropy:Option<anisotropic::Authored>,film:Option<thin_film::Film>}
struct Medium{absorption:Vec<f64>,scattering:Vec<f64>,g:Vec<f64>,eta:Vec<f64>,emission:Vec<f64>,grid:Option<volume::Grid>}
struct Point{position:V,intensity:Vec<f64>,motion:Option<motion::Track<1>>}
struct Scene{triangles:Vec<Triangle>,uv:Vec<Vec<fields::Uv>>,motion:Vec<Option<motion::Track<3>>>,textures:Vec<fields::Texture>,materials:Vec<Material>,media:Vec<Medium>,points:Vec<Point>,environment:Vec<f64>,geometry:Option<crate::native_geometry::Bvh>,emitters:Vec<usize>,tracking_steps:usize,point_null_visibility:bool,area_null_visibility:bool,planar_point_refraction:bool,planar_verified:std::cell::Cell<u64>,planar_lit:std::cell::Cell<u64>,anisotropic_surface:bool,anisotropic_hits:std::cell::Cell<u64>,film_policy:bool,film_hits:std::cell::Cell<u64>,wavelengths:Vec<f64>}
#[derive(Clone,Copy)]struct Hit{distance:f64,triangle:usize,point:V,normal:V,barycentric:[f64;3],front:bool}
struct Surface<'a>{kind:&'a str,reflectance:f64,eta:f64,k:f64,emission:f64,roughness:f64,normal:V,anisotropy:Option<anisotropic::Surface>,film:Option<thin_film::Sample>}
impl Scene{
    fn intersect(&self,ray:Ray,maximum:f64,epsilon:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<Hit>>{
        // The owned transport still supplies its physical self-intersection
        // interval. The shared primitive preserves actual input triangle IDs,
        // exact closest ordering, and the original geometric normal convention.
        if maximum<=epsilon{return Ok(None);}
        let geometry=self.geometry.as_ref().ok_or("E_INVARIANT: actual transport geometry not constructed")?;
        let hit=geometry.closest(crate::native_geometry::Ray{origin:ray.origin.0,direction:ray.direction.0},crate::native_geometry::Interval::open(epsilon,maximum),&[],b,c)?;
        Ok(hit.map(|hit|{let triangle=self.triangles[hit.index];Hit{distance:hit.parameter,triangle:hit.index,point:V(hit.position),
            normal:if hit.front_facing{triangle.normal}else{triangle.normal.scale(-1.)},barycentric:hit.barycentric,front:hit.front_facing}}))
    }
    fn surface(&self,hit:Hit,w:usize,b:&mut Budget,c:&AtomicBool)->Result<Surface<'_>>{
        let triangle=self.triangles[hit.triangle];let m=&self.materials[triangle.material];let uv=&self.uv[hit.triangle];
        let mut sample=|binding:Option<fields::Binding>,base:f64|->Result<f64>{binding.map(|field|field.sample(&self.textures,uv,hit.barycentric,w,base,b,c)).unwrap_or(Ok(base))};
        let reflectance=sample(m.fields.albedo,m.reflectance[w])?;let eta=sample(m.fields.eta,m.eta[w])?;let k=sample(m.fields.extinction,m.k[w])?;
        let emission=sample(m.fields.emission,m.emission[w])?;
        let axes=if let Some(aniso)=m.anisotropy{
            Some([sample(m.fields.roughness,aniso.axes[0])?,sample(m.fields.roughness,aniso.axes[1])?])
        }else{None};
        let roughness=if let Some(axes)=axes{axes[0].max(axes[1])}else{sample(m.fields.roughness,m.roughness)?};
        if !(0. ..=1.).contains(&reflectance)||!(0. ..=1.).contains(&roughness)||eta<=0.||k<0.||emission<0.{return Err("E_NUMERIC: interpolated actual material field left its declared domain".into());}
        let normal=if let Some(vertices)=triangle.vertex_normals{
            let n=vertices[0].scale(hit.barycentric[0]).add(vertices[1].scale(hit.barycentric[1])).add(vertices[2].scale(hit.barycentric[2])).unit()?;
            let n=if let Some(field)=m.fields.normal{field.normal(&self.textures,uv,triangle.points,hit.barycentric,n,b,c)?}else{n};
            if n.dot(triangle.normal)<=0.{return Err("E_NUMERIC: actual smooth Character normal crossed its physical hemisphere".into());}
            if hit.front{n}else{n.scale(-1.)}
        }else if let Some(field)=m.fields.normal{let n=field.normal(&self.textures,uv,triangle.points,hit.barycentric,triangle.normal,b,c)?;if hit.front{n}else{n.scale(-1.)}}else{hit.normal};
        let anisotropy=if let Some(aniso)=m.anisotropy{
            b.charge(uv.len()as u64+128,c)?;
            let frame=aniso.frame(uv,triangle.points,normal,axes.ok_or("E_INVARIANT: actual anisotropic axes")?)?;
            if frame.is_some(){self.anisotropic_hits.set(self.anisotropic_hits.get().checked_add(1).ok_or("E_LIMIT: anisotropic material surface observations")?);}
            frame
        }else{None};
        let film=m.film.as_ref().and_then(|film|film.sample(w,self.wavelengths[w]));
        if film.is_some(){b.charge(32,c)?;self.film_hits.set(self.film_hits.get().checked_add(1).ok_or("E_LIMIT: coherent film surface observations")?);}
        Ok(Surface{kind:&m.kind,reflectance,eta,k,emission,roughness,normal,anisotropy,film})
    }
    fn set_time(&mut self,time:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(self.motion.len()as u64+self.points.len()as u64,c)?;let moving=self.motion.iter().any(Option::is_some);
        if moving{let bytes=(self.triangles.len()as u64).checked_mul(std::mem::size_of::<Triangle>()as u64).ok_or("E_LIMIT: moving scene scratch")?;b.reserve(bytes)?;
            let result=(||->Result<()>{let mut triangles=Vec::new();triangles.try_reserve_exact(self.triangles.len())?;
                for(index,triangle)in self.triangles.iter().copied().enumerate(){b.charge(32,c)?;let mut next=triangle;
                    if let Some(track)=&self.motion[index]{next.points=track.sample(time,b,c)?;let cross=next.points[1].sub(next.points[0]).cross(next.points[2].sub(next.points[0]));next.area=cross.norm()*0.5;next.normal=cross.unit()?;if !next.area.is_finite()||next.area<=0.{return Err("E_GEOMETRY: moving emitter area is not representable".into());}}
                    triangles.push(next);
                }
                self.geometry.as_mut().ok_or("E_INVARIANT: motion requires admitted actual geometry")?.refit(|index|Ok(triangles[index].points.map(|point|point.0)),b,c)?;
                self.triangles=triangles;Ok(())})();b.release(bytes);result?;
        }
        for point in &mut self.points{if let Some(track)=&point.motion{point.position=track.sample(time,b,c)?[0];}}Ok(())
    }
    fn emitter_pdf(&self,from:V,hit:Hit)->f64{
        if self.emitters.is_empty()||self.emitters.binary_search(&hit.triangle).is_err(){return 0.;}
        let t=self.triangles[hit.triangle];let delta=hit.point.sub(from);let distance2=delta.dot(delta);if distance2<=0.||!distance2.is_finite(){return 0.;}let cosine=t.normal.dot(delta.scale(-1./libm::sqrt(distance2))).abs();
        if cosine<=0.{0.}else{distance2/(cosine*t.area*(self.emitters.len()+1)as f64)}
    }
}
fn basis(normal:V)->Result<(V,V)>{let axis=if normal.0[2].abs()<0.999{V([0.,0.,1.])}else{V([0.,1.,0.])};let x=axis.cross(normal).unit()?;Ok((x,normal.cross(x)))}
fn to_local(v:V,n:V)->Result<V>{let(x,y)=basis(n)?;Ok(V([v.dot(x),v.dot(y),v.dot(n)]))}
fn to_world(v:V,n:V)->Result<V>{let(x,y)=basis(n)?;x.scale(v.0[0]).add(y.scale(v.0[1])).add(n.scale(v.0[2])).unit()}
fn local_surface(v:V,m:&Surface<'_>)->Result<V>{if let Some(frame)=m.anisotropy{Ok(frame.local(v,m.normal))}else{to_local(v,m.normal)}}
fn world_surface(v:V,m:&Surface<'_>)->Result<V>{if let Some(frame)=m.anisotropy{frame.world(v,m.normal)}else{to_world(v,m.normal)}}
fn probability(value:f64)->Result<f64>{if !value.is_finite()||!(0. ..=1.).contains(&value){return Err("E_NUMERIC: physical scattering probability outside its finite domain".into());}Ok(value)}
fn physical_pair(value:f64,pdf:f64)->Result<(f64,f64)>{if !value.is_finite()||!pdf.is_finite()||value<0.||pdf<0.{return Err("E_NUMERIC: actual scattering value or density outside its finite domain".into());}Ok((value,pdf))}
fn fresnel(cosine:f64,eta_i:f64,eta_t:f64)->Result<f64>{
    let c=cosine.abs().min(1.);let ratio=eta_i/eta_t;if !ratio.is_finite(){return Err("E_NUMERIC: optical index ratio overflow".into());}let sine2=ratio.powi(2)*(1.-c*c);if sine2.is_nan(){return Err("E_NUMERIC: optical angular refraction overflow".into());}if sine2>=1.{return Ok(1.);}
    let t=libm::sqrt(1.-sine2);let p=(eta_t*c-eta_i*t)/(eta_t*c+eta_i*t);let s=(eta_i*c-eta_t*t)/(eta_i*c+eta_t*t);probability((p*p+s*s)*0.5)
}
fn conductor_fresnel(cosine:f64,eta:f64,k:f64)->Result<f64>{
    let c=cosine.abs().min(1.);let c2=c*c;let s2=1.-c2;let eta2=eta*eta;let k2=k*k;
    let t0=eta2-k2-s2;let a2b2=libm::sqrt(t0*t0+4.*eta2*k2);let a=libm::sqrt((a2b2+t0)*0.5);
    let rs=(a2b2+c2-2.*a*c)/(a2b2+c2+2.*a*c);let rp=rs*(c2*a2b2+s2*s2-2.*a*c*s2)/(c2*a2b2+s2*s2+2.*a*c*s2);probability((rs+rp)*0.5)
}
fn material_fresnel(m:&Surface<'_>,cosine:f64,eta_i:f64,eta_t:f64)->Result<f64>{
    let conductor=m.kind=="conductor";
    if let Some(film)=m.film{film.reflectance(cosine,eta_i,if conductor{m.eta}else{eta_t},m.k,conductor)}
    else if conductor{conductor_fresnel(cosine,m.eta/eta_i,m.k/eta_i)}else{fresnel(cosine,eta_i,eta_t)}
}
fn ggx_d(h:V,a:f64)->f64{if h.0[2]<=0.{return 0.;}let d=h.0[0]*h.0[0]+h.0[1]*h.0[1]+(a*h.0[2]).powi(2);let ratio=a/d;ratio*ratio/PI}
fn ggx_g1(v:V,a:f64)->f64{let c=v.0[2].abs();if c==0.{0.}else{2.*c/(c+libm::sqrt(c*c+a*a*(v.0[0]*v.0[0]+v.0[1]*v.0[1])))}}
fn half_sample(wo:V,alpha:f64,u:f64,v:f64)->Result<V>{
    let stretched=V([alpha*wo.0[0],alpha*wo.0[1],wo.0[2]]).unit()?;
    let length=stretched.0[0]*stretched.0[0]+stretched.0[1]*stretched.0[1];
    let t1=if length>0.{V([-stretched.0[1],stretched.0[0],0.]).scale(1./libm::sqrt(length))}else{V([1.,0.,0.])};let t2=stretched.cross(t1);
    let radius=libm::sqrt(u);let phi=2.*PI*v;let x=radius*libm::cos(phi);let mut y=radius*libm::sin(phi);let s=0.5*(1.+stretched.0[2]);
    y=(1.-s)*libm::sqrt((1.-x*x).max(0.))+s*y;
    let h=t1.scale(x).add(t2.scale(y)).add(stretched.scale(libm::sqrt((1.-x*x-y*y).max(0.))));
    V([alpha*h.0[0],alpha*h.0[1],h.0[2].max(0.)]).unit()
}
fn reflect(wo:V,h:V)->V{h.scale(2.*wo.dot(h)).sub(wo)}
fn refract(wo:V,h:V,ratio:f64)->Option<V>{let cosine=wo.dot(h);let sine2=ratio*ratio*(1.-cosine*cosine).max(0.);if sine2>=1.{None}else{Some(wo.scale(-ratio).add(h.scale(ratio*cosine-libm::sqrt(1.-sine2))))}}
fn bsdf(m:&Surface<'_>,wo:V,wi:V,eta_i:f64,eta_t:f64)->Result<(f64,f64)>{
    if wo.0[2]<=0.||wi.0[2]==0.{return Ok((0.,0.));}
    if m.kind=="diffuse"{return Ok(if wi.0[2]>0.{(m.reflectance/PI,wi.0[2]/PI)}else{(0.,0.)});}
    if m.kind=="dielectric"&&eta_i==eta_t&&(m.film.is_none()||wi.0[2]<0.){return Ok((0.,0.));}
    if m.roughness==0.{return Ok((0.,0.));}
    let reflection=wi.0[2]>0.;if !reflection&&m.kind=="conductor"{return Ok((0.,0.));}
    let eta=eta_t/eta_i;let mut h=if reflection{wi.add(wo)}else{wi.scale(eta).add(wo)}.unit()?;if h.0[2]<0.{h=h.scale(-1.);}
    let vh=wo.dot(h);let lh=wi.dot(h);if vh<=0.||lh*wi.0[2]<=0.{return Ok((0.,0.));}
    let alpha=m.roughness*m.roughness;
    let d=if let Some(frame)=m.anisotropy{frame.d(h)}else{ggx_d(h,alpha)};
    let g1=|v|if let Some(frame)=m.anisotropy{frame.g1(v)}else{ggx_g1(v,alpha)};
    let g=g1(wo)*g1(wi);
    let f=material_fresnel(m,vh,eta_i,eta_t)?;
    let visible=d*g1(wo)*vh/wo.0[2];
    if reflection{physical_pair(m.reflectance*f*d*g/(4.*wo.0[2]*wi.0[2]),visible*(if m.kind=="conductor"{1.}else{f})/(4.*lh.abs()))}
    else{let denominator=(lh+vh/eta).powi(2);if denominator==0.{return Ok((0.,0.));}
        physical_pair(m.reflectance*(1.-f)*d*g*(lh*vh/(wi.0[2]*wo.0[2]*denominator)).abs()/(eta*eta),visible*(1.-f)*lh.abs()/denominator)}
}
struct Scatter{direction:V,weight:f64,pdf:f64,delta:bool,transmission:bool}
fn scatter(m:&Surface<'_>,wo:V,eta_i:f64,eta_t:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<Option<Scatter>>{
    if wo.0[2]<=0.{return Ok(None);}
    if m.kind=="diffuse"{let u=rng.next(b,c)?;let p=2.*PI*rng.next(b,c)?;let r=libm::sqrt(u);let wi=V([r*libm::cos(p),r*libm::sin(p),libm::sqrt(1.-u)]);return Ok(Some(Scatter{direction:wi,weight:m.reflectance,pdf:wi.0[2]/PI,delta:false,transmission:false}));}
    if m.kind=="dielectric"&&eta_i==eta_t&&m.film.is_none(){return Ok(Some(Scatter{direction:wo.scale(-1.),weight:m.reflectance,pdf:1.,delta:true,transmission:true}));}
    let h=if m.roughness==0.{V([0.,0.,1.])}else if let Some(frame)=m.anisotropy{frame.half(wo,rng.next(b,c)?,rng.next(b,c)?)?}
        else{half_sample(wo,m.roughness*m.roughness,rng.next(b,c)?,rng.next(b,c)?)?};
    let f=if m.kind=="conductor"{1.}else{material_fresnel(m,wo.dot(h),eta_i,eta_t)?};
    let transmission=m.kind=="dielectric"&&rng.next(b,c)?>=f;
    if transmission&&eta_i==eta_t{
        return Ok(Some(Scatter{direction:wo.scale(-1.),weight:m.reflectance,pdf:1.-f,delta:true,transmission:true}));
    }
    let wi=if transmission{match refract(wo,h,eta_i/eta_t){Some(v)=>v,None=>return Ok(None)}}else{reflect(wo,h)};
    if wi.0[2]==0.||((wi.0[2]<0.)!=transmission){return Ok(None);}
    if m.roughness==0.{let weight=if transmission{(eta_i/eta_t).powi(2)}else if m.kind=="conductor"{material_fresnel(m,wo.0[2],eta_i,eta_t)?}else{1.};
        return Ok(Some(Scatter{direction:wi,weight:weight*m.reflectance,pdf:if transmission{1.-f}else{f},delta:true,transmission}));}
    let(value,pdf)=bsdf(m,wo,wi,eta_i,eta_t)?;if pdf<=0.{return Ok(None);}Ok(Some(Scatter{direction:wi,weight:value*wi.0[2].abs()/pdf,pdf,delta:false,transmission}))
}
fn power(a:f64,d:f64)->f64{if a==0.{0.}else{let ratio=d/a;1./(1.+ratio*ratio)}}
fn hg(cosine:f64,g:f64)->f64{let cosine=cosine.clamp(-1.,1.);let d=if g>=0.{(1.-g).powi(2)+2.*g*(1.-cosine)}else{(1.+g).powi(2)-2.*g*(1.+cosine)};((1.-g)*(1.+g))/(4.*PI*d*libm::sqrt(d))}
fn phase_sample(direction:V,g:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<V>{
    // Algebraically identical HG inverse without dividing a cancellation-prone
    // difference by tiny g. Nonzero anisotropy is never replaced by isotropy.
    let v=2.*rng.next(b,c)?-1.;let numerator=v+0.5*g*(3.+v*v)+g*g*v+0.5*g*g*g*(v*v-1.);
    let cosine=if g.abs()<=0.5{numerator/(1.+g*v).powi(2)}else{let s=((1.-g)*(1.+g))/(1.+g*v);(1.+g*g-s*s)/(2.*g)}.clamp(-1.,1.);
    let phi=2.*PI*rng.next(b,c)?;let sine=libm::sqrt((1.-cosine*cosine).max(0.));to_world(V([sine*libm::cos(phi),sine*libm::sin(phi),cosine]),direction)
}
fn attenuation(scene:&Scene,medium:Option<usize>,ray:Ray,distance:f64,w:usize,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<f64>{medium.map(|id|scene.media[id].transmittance(ray,distance,w,scene.tracking_steps,rng,b,c)).unwrap_or(Ok(1.))}
struct LightSample{direction:V,distance:f64,radiance:f64,pdf:f64}
fn sample_light(scene:&Scene,p:V,w:usize,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<LightSample>{
    let choices=scene.emitters.len()+1;let index=(rng.next(b,c)?*choices as f64)as usize;
    if index==scene.emitters.len(){let z=1.-2.*rng.next(b,c)?;let phi=2.*PI*rng.next(b,c)?;let r=libm::sqrt(1.-z*z);return Ok(LightSample{direction:V([r*libm::cos(phi),r*libm::sin(phi),z]),distance:f64::INFINITY,radiance:scene.environment[w],pdf:1./(4.*PI*choices as f64)});}
    let triangle=scene.emitters[index];let t=scene.triangles[triangle];let u=libm::sqrt(rng.next(b,c)?);let v=rng.next(b,c)?;let barycentric=[1.-u,u*(1.-v),u*v];let target=t.points[0].scale(barycentric[0]).add(t.points[1].scale(barycentric[1])).add(t.points[2].scale(barycentric[2]));
    let delta=target.sub(p);let distance=delta.norm();if !distance.is_finite(){return Err("E_NUMERIC: physical emitter separation overflow".into());}if distance==0.{return Ok(LightSample{direction:t.normal,distance,radiance:0.,pdf:0.});}
    let direction=delta.scale(1./distance);let cosine=t.normal.dot(direction.scale(-1.));let m=&scene.materials[t.material];
    let emitted=scene.surface(Hit{distance,triangle,point:target,normal:t.normal,barycentric,front:true},w,b,c)?.emission;
    Ok(LightSample{direction,distance,radiance:if cosine>0.||m.two_sided{emitted}else{0.},pdf:if cosine==0.{f64::INFINITY}else{distance*distance/(cosine.abs()*t.area*choices as f64)}})
}
// An exactly index-matched dielectric is a null-direction optical
// interface under the very same owned scatter law (no Fresnel deflection).
// A point-light connection may therefore cross it without inventing a
// refracted connection. Non-matched interfaces and opaque surfaces still
// block this straight estimator; general specular caustics are separate.
pub(crate) const POINT_NULL_VISIBILITY:&str="asterion.transport-point-null-visibility/1";
pub(crate) const AREA_NULL_VISIBILITY:&str="asterion.transport-null-area-mis/1";
fn point_visibility(scene:&Scene,p:V,direction:V,distance:f64,w:usize,stack:&[(usize,usize)],boundary:Option<Hit>,epsilon:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let item=std::mem::size_of::<(usize,usize)>()as u64;
    let mut bytes=(stack.len()as u64).checked_mul(item).ok_or("E_LIMIT: point optical medium stack")?;
    b.reserve(bytes)?;
    let result=(||->Result<f64>{
        let mut media=Vec::new();media.try_reserve_exact(stack.len())?;media.extend_from_slice(stack);
        let mut push=|media:&mut Vec<(usize,usize)>,entry:(usize,usize),b:&mut Budget|->Result<()>{
            if media.len()==media.capacity(){let next=bytes.checked_add(item).ok_or("E_LIMIT: point optical medium stack")?;b.reserve(item)?;bytes=next;media.try_reserve_exact(1)?;}media.push(entry);Ok(())
        };
        if let Some(hit)=boundary.filter(|h|h.normal.dot(direction)<0.){
            let t=scene.triangles[hit.triangle];let m=&scene.materials[t.material];
            if m.kind!="dielectric"{return Ok(0.);}
            if hit.front{push(&mut media,(t.object,m.medium.ok_or("E_TYPE: actual point dielectric medium")?),b)?;}
            else if media.pop().map(|e|e.0)!=Some(t.object){return Err("E_INCONSISTENT: outgoing point connection medium boundary".into());}
        }
        let(mut origin,mut remaining,mut transmission)=(p,distance,1.);
        loop{
            b.charge(16,c)?;
            let ray=Ray{origin,direction};let medium=media.last().map(|&(_,m)|m);
            let hit=scene.intersect(ray,remaining-epsilon*2.,epsilon,b,c)?;
            let Some(hit)=hit else{return Ok(transmission*attenuation(scene,medium,ray,remaining,w,rng,b,c)?);};
            let triangle=scene.triangles[hit.triangle];let material=&scene.materials[triangle.material];
            if material.kind!="dielectric"{return Ok(0.);}
            let physical=scene.surface(hit,w,b,c)?;
            let eta_i=medium.map(|m|scene.media[m].eta[w]).unwrap_or(1.);
            let next=if hit.front{material.medium}else{media.iter().rev().nth(1).map(|e|e.1)};
            let eta_t=if hit.front{physical.eta}else{next.map(|m|scene.media[m].eta[w]).unwrap_or(1.)};
            if eta_i!=eta_t{return Ok(0.);}
            // The actual interval is measured to the physical hit, not its
            // epsilon-offset location; no volume attenuation is discarded.
            let film_transmission=if physical.film.is_some(){
                let outgoing=local_surface(direction.scale(-1.),&physical)?;
                if outgoing.0[2]<=0.{return Ok(0.);}
                let h=if physical.roughness==0.{V([0.,0.,1.])}else if let Some(frame)=physical.anisotropy{frame.half(outgoing,rng.next(b,c)?,rng.next(b,c)?)?}
                    else{half_sample(outgoing,physical.roughness*physical.roughness,rng.next(b,c)?,rng.next(b,c)?)?};
                1.-material_fresnel(&physical,outgoing.dot(h),eta_i,eta_t)?
            }else{1.};
            transmission*=attenuation(scene,medium,ray,hit.distance,w,rng,b,c)?*physical.reflectance*film_transmission;
            if transmission==0.{return Ok(0.);}
            if hit.front{push(&mut media,(triangle.object,material.medium.ok_or("E_TYPE: actual point dielectric medium")?),b)?;}
            else if media.pop().map(|e|e.0)!=Some(triangle.object){return Err("E_INCONSISTENT: nonnested point optical medium boundary".into());}
            if hit.point.0==origin.0{return Err("E_NUMERIC: null optical connection cannot advance".into());}
            if remaining.is_finite(){
                let rest=remaining-hit.distance;
                if !rest.is_finite()||rest>=remaining||rest<=0.{return Err("E_NUMERIC: finite optical connection cannot advance".into());}
                remaining=rest;
            }else if remaining!=f64::INFINITY{return Err("E_NUMERIC: actual optical connection extent".into());}
            origin=hit.point;
        }
    })();b.release(bytes);result
}
fn direct(scene:&Scene,p:V,n:Option<V>,wo:V,material:Option<&Surface<'_>>,g:f64,w:usize,eta_i:f64,eta_t:f64,medium:Option<usize>,transmitted_medium:Option<usize>,stack:&[(usize,usize)],boundary:Option<Hit>,epsilon:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let evaluate=|direction:V|->Result<(f64,f64)>{if let(Some(geometric),Some(m))=(n,material){let local=local_surface(direction,m)?;let outgoing=local_surface(wo,m)?;
        // This camera-side radiance estimator uses the declared shading-normal
        // BSDF. Geometric hemispheres still determine visibility and volume
        // transitions; a normal map cannot leak reflection through a surface.
        if (geometric.dot(direction)>0.)!=(outgoing.0[2]*local.0[2]>0.){return Ok((0.,0.));}
        let(f,pdf)=bsdf(m,outgoing,local,eta_i,eta_t)?;Ok((f*local.0[2].abs(),pdf))}else{let phase=hg(wo.scale(-1.).dot(direction),g);Ok((phase,phase))}};
    let light=sample_light(scene,p,w,rng,b,c)?;let mut value=0.;
    let active_medium=|direction:V|if n.is_some_and(|n|n.dot(direction)<0.){transmitted_medium}else{medium};
    if light.radiance>0.&&light.pdf.is_finite()&&light.distance>epsilon*2.{let(f,pdf)=evaluate(light.direction)?;
        if f>0.{
            if scene.area_null_visibility{
                let transmittance=point_visibility(scene,p,light.direction,light.distance,w,stack,boundary,epsilon,rng,b,c)?;
                if transmittance>0.{value+=f*light.radiance*transmittance*power(light.pdf,pdf)/light.pdf;}
            }else if scene.intersect(Ray{origin:p.add(light.direction.scale(epsilon)),direction:light.direction},light.distance-epsilon*2.,epsilon,b,c)?.is_none(){
                value+=f*light.radiance*attenuation(scene,active_medium(light.direction),Ray{origin:p,direction:light.direction},light.distance,w,rng,b,c)?*power(light.pdf,pdf)/light.pdf;
            }
        }
    }
    for light in &scene.points{b.charge(96,c)?;let delta=light.position.sub(p);let distance=delta.norm();if !distance.is_finite(){return Err("E_NUMERIC: actual point-light separation".into());}if distance<=epsilon{continue;}let direction=delta.scale(1./distance);
        // A diffuse or volume receiver can receive an independently
        // verified bent specular connection. General rough/curved interfaces
        // retain their ordinary path-sampling behavior.
        if scene.planar_point_refraction&&light.intensity[w]==0.{continue}
        if scene.planar_point_refraction&&material.is_none_or(|m|m.kind=="diffuse"){
            match specular::connect(scene,p,light.position,w,stack,epsilon,rng,b,c)?{
                specular::Outcome::Refracted(connection)=>{
                    scene.planar_verified.set(scene.planar_verified.get().checked_add(1).ok_or("E_LIMIT: actual verified planar connections")?);
                    let(f,_)=evaluate(connection.direction)?;
                    if f>0.&&connection.transmission>0.&&light.intensity[w]>0.{
                        let contribution=f*light.intensity[w]*connection.transmission*connection.geometry;
                        if contribution>0.{scene.planar_lit.set(scene.planar_lit.get().checked_add(1).ok_or("E_LIMIT: actual planar illumination contributions")?);}
                        value+=contribution;
                    }
                    continue
                }
                specular::Outcome::Clear=>{
                    let(f,_)=evaluate(direction)?;
                    if f>0.{value+=f*light.intensity[w]*attenuation(scene,active_medium(direction),Ray{origin:p,direction},distance,w,rng,b,c)?/(distance*distance);}
                    continue
                }
                specular::Outcome::Blocked=>continue,
                specular::Outcome::Unsupported=>{}
            }
        }
        let(f,_)=evaluate(direction)?;
        if f>0.{
            if scene.point_null_visibility{
                let transmission=point_visibility(scene,p,direction,distance,w,stack,boundary,epsilon,rng,b,c)?;
                if transmission>0.{value+=f*light.intensity[w]*transmission/(distance*distance);}
            }else if scene.intersect(Ray{origin:p.add(direction.scale(epsilon)),direction},distance-epsilon*2.,epsilon,b,c)?.is_none(){
                value+=f*light.intensity[w]*attenuation(scene,active_medium(direction),Ray{origin:p,direction},distance,w,rng,b,c)?/(distance*distance);
            }
        }}
    if !value.is_finite(){return Err("E_NUMERIC: actual direct-light estimate overflow".into());}Ok(value)
}
struct Trace{radiance:f64,terminated:bool,bounces:usize}
fn trace(scene:&Scene,mut ray:Ray,first_hit:Option<Hit>,w:usize,initial_media:&[(usize,usize)],maximum_bounces:usize,roulette:usize,epsilon:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<Trace>{
    let stack_capacity=initial_media.len().checked_add(maximum_bounces).ok_or("E_LIMIT: nested physical media extent")?;let stack_bytes=(stack_capacity as u64).checked_mul(std::mem::size_of::<(usize,usize)>()as u64).ok_or("E_LIMIT: nested media memory")?;b.reserve(stack_bytes)?;
    let result=(||->Result<Trace>{let mut stack=Vec::new();stack.try_reserve_exact(stack_capacity)?;stack.extend_from_slice(initial_media);let mut throughput=1.;let mut radiance=0.;let mut previous_pdf=0.;let mut previous_delta=true;let mut previous=ray.origin;
    for bounce in 0..maximum_bounces{b.charge(512,c)?;let hit=if bounce==0{first_hit}else{scene.intersect(ray,f64::INFINITY,epsilon,b,c)?};let distance=hit.map(|hit|hit.distance).unwrap_or(f64::INFINITY);let current=stack.last().map(|(_,m)|*m);
        if let Some(id)=current{let medium=&scene.media[id];let segment=medium.segment(ray,distance,w,scene.tracking_steps,rng,b,c)?;
            radiance+=throughput*segment.emission;if !radiance.is_finite(){return Err("E_NUMERIC: actual volumetric emission overflow".into());}
            if let Some(collision)=segment.collision{
                throughput*=collision.albedo;if throughput==0.{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});}
                let position=ray.origin.add(ray.direction.scale(collision.distance));radiance+=throughput*direct(scene,position,None,ray.direction.scale(-1.),None,collision.anisotropy,w,medium.eta[w],medium.eta[w],current,current,&stack,None,epsilon,rng,b,c)?;
                let direction=phase_sample(ray.direction,collision.anisotropy,rng,b,c)?;previous_pdf=hg(ray.direction.dot(direction),collision.anisotropy);previous_delta=false;previous=position;
                // A volumetric collision has no surface to self-intersect.
                // Moving it by a geometric epsilon would omit actual density.
                ray=Ray{origin:position,direction};
                if bounce>=roulette{let survival=throughput.abs().clamp(0.05,0.95);if rng.next(b,c)?>survival{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});}throughput/=survival;}continue;
            }
        }
        let Some(hit)=hit else{let light_pdf=1./(4.*PI*(scene.emitters.len()+1)as f64);radiance+=throughput*scene.environment[w]*if previous_delta{1.}else{power(previous_pdf,light_pdf)};return Ok(Trace{radiance,terminated:true,bounces:bounce+1});};
        let triangle=scene.triangles[hit.triangle];let material=&scene.materials[triangle.material];let surface=scene.surface(hit,w,b,c)?;
        if hit.front||material.two_sided{radiance+=throughput*surface.emission*if previous_delta{1.}else{power(previous_pdf,scene.emitter_pdf(previous,hit))};}
        let eta_i=current.map(|id|scene.media[id].eta[w]).unwrap_or(1.);
        let transmitted_medium=if hit.front{material.medium}else{stack.iter().rev().nth(1).map(|(_,id)|*id)};
        let eta_t=if hit.front{surface.eta}else{transmitted_medium.map(|id|scene.media[id].eta[w]).unwrap_or(1.)};
        let wo=ray.direction.scale(-1.);
        let null_interface=scene.area_null_visibility&&surface.kind=="dielectric"&&eta_i==eta_t&&surface.film.is_none();
        // Both direct-light and BSDF estimators traverse this identical null
        // segment; no scattering distribution is sampled at the interface.
        // Emission at the actual surface was already evaluated above.
        if !null_interface{radiance+=throughput*direct(scene,hit.point,Some(hit.normal),wo,Some(&surface),0.,w,eta_i,eta_t,current,transmitted_medium,&stack,Some(hit),epsilon,rng,b,c)?;}
        let scatter_result=if null_interface{
            Some(Scatter{direction:ray.direction,weight:surface.reflectance,pdf:1.,delta:true,transmission:true})
        }else{scatter(&surface,local_surface(wo,&surface)?,eta_i,eta_t,rng,b,c)?};
        let Some(scattered)=scatter_result else{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});};
        let coated_null=surface.film.is_some()&&surface.kind=="dielectric"&&eta_i==eta_t&&scattered.transmission;
        let preserve_null=scene.area_null_visibility&&(null_interface||coated_null);
        let direction=if null_interface||coated_null{ray.direction}else{world_surface(scattered.direction,&surface)?};
        if (hit.normal.dot(direction)<0.)!=scattered.transmission{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});}
        throughput*=scattered.weight;if !throughput.is_finite()||!radiance.is_finite(){return Err("E_NUMERIC: spectral transport left its finite domain".into());}
        if scattered.transmission{if hit.front{let medium=material.medium.ok_or("E_TYPE: dielectric interior requires its actual spectral medium")?;stack.push((triangle.object,medium));}
            else{let(object,_)=stack.pop().ok_or("E_INCONSISTENT: exiting an unentered dielectric boundary")?;if object!=triangle.object{return Err("E_INCONSISTENT: overlapping or nonnested medium boundary".into());}}}
        if preserve_null{
            // Null direction is exact. Keep the PDF and original vertex of
            // the preceding actual scattering for the competing light PDF;
            // otherwise a BSDF path returning from environment/area light
            // after a null surface is weighted as delta and double counted.
            ray=Ray{origin:hit.point,direction};
        }else{
            previous_pdf=scattered.pdf;previous_delta=scattered.delta;previous=hit.point;
            ray=Ray{origin:hit.point.add(direction.scale(epsilon)),direction};
        }
        if throughput==0.{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});}
        if !preserve_null&&bounce>=roulette{let survival=throughput.abs().clamp(0.05,0.95);if rng.next(b,c)?>survival{return Ok(Trace{radiance,terminated:true,bounces:bounce+1});}throughput/=survival;}
    }Ok(Trace{radiance,terminated:false,bounces:maximum_bounces})})();b.release(stack_bytes);result
}

fn camera_ray(camera:&Value,pose:Option<[V;3]>,x:usize,y:usize,width:usize,height:usize,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<Ray>{
    if camera["lengthUnit"]!="m"||camera["projection"]!="thin-lens"{return Err("E_TYPE: calibrated native thin-lens camera in metres".into());}
    let[position,target,up]=pose.unwrap_or([vec3(&camera["position"])?,vec3(&camera["target"])?,vec3(&camera["up"])?]);let forward=target.sub(position).unit()?;let right=forward.cross(up.unit()?).unit()?;let up=right.cross(forward).unit()?;
    let focal=real(&camera["focalLength"])?;let sensor_w=real(&camera["sensorWidth"])?;let sensor_h=real(&camera["sensorHeight"])?;let focus=real(&camera["focusDistance"])?;let aperture=real(&camera["apertureRadius"])?;
    if focal<=0.||sensor_w<=0.||sensor_h<=0.||focus<=0.||aperture<0.{return Err("E_TYPE: physical camera dimensions".into());}
    let principal=camera["principalPoint"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual normalized camera principal point")?;
    let sx=((x as f64+rng.next(b,c)?)/width as f64-real(&principal[0])?)*sensor_w/focal;
    let sy=(real(&principal[1])?-(y as f64+rng.next(b,c)?)/height as f64)*sensor_h/focal;
    let radial=camera["radialDistortion"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual calibrated radial lens coefficients")?;
    let tangent=camera["tangentialDistortion"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual calibrated tangential lens coefficients")?;
    let k=[real(&radial[0])?,real(&radial[1])?,real(&radial[2])?];let p=[real(&tangent[0])?,real(&tangent[1])?];
    let tolerance=real(&camera["inverseDistortionTolerance"])?;let iterations=count(&camera["inverseDistortionIterations"])?;if tolerance<=0.||iterations==0{return Err("E_TYPE: calibrated inverse lens solve policy".into());}
    let(mut xx,mut yy)=(sx,sy);let mut converged=false;
    for _ in 0..iterations{b.charge(1,c)?;let r2=xx*xx+yy*yy;let radial=1.+r2*(k[0]+r2*(k[1]+r2*k[2]));let derivative=2.*(k[0]+r2*(2.*k[1]+3.*r2*k[2]));
        let ex=xx*radial+2.*p[0]*xx*yy+p[1]*(r2+2.*xx*xx)-sx;
        let ey=yy*radial+p[0]*(r2+2.*yy*yy)+2.*p[1]*xx*yy-sy;
        if ex.abs().max(ey.abs())<=tolerance{converged=true;break;}
        let a=radial+xx*xx*derivative+2.*p[0]*yy+6.*p[1]*xx;let d=radial+yy*yy*derivative+6.*p[0]*yy+2.*p[1]*xx;let off=xx*yy*derivative+2.*p[0]*xx+2.*p[1]*yy;let determinant=a*d-off*off;
        if !determinant.is_finite()||determinant<=0.{return Err("E_UNACCEPTED: calibrated lens inverse has no admitted local orientation".into());}
        xx-=(d*ex-off*ey)/determinant;yy-=(a*ey-off*ex)/determinant;
    }
    if !converged{return Err("E_UNACCEPTED: calibrated optical inverse residual exceeded its bound".into());}
    let focus_point=position.add(forward.add(right.scale(xx)).add(up.scale(yy)).scale(focus));
    let r=aperture*libm::sqrt(rng.next(b,c)?);let angle=2.*PI*rng.next(b,c)?;let origin=position.add(right.scale(r*libm::cos(angle))).add(up.scale(r*libm::sin(angle)));
    Ok(Ray{origin,direction:focus_point.sub(origin).unit()?})
}

struct PreparedScene{
    scene:Scene,quadrature:Vec<f64>,response:Vec<V>,samples:usize,maximum_bounces:usize,roulette:usize,epsilon:f64,
    camera_motion:Option<motion::Track<3>>,motion_keys:usize,shutter:[f64;2],initial_media:Vec<(usize,usize)>,
}
fn window_extent(program:&Value,inputs:&Value)->Result<(usize,usize,sampling::Window)>{
    let extent=inputs[program["extentInput"].as_str().ok_or("E_TYPE: actual extent role")?].as_array().filter(|a|a.len()==2).ok_or("E_TYPE: actual transport extent")?;
    let width=count(&extent[0])?;let height=count(&extent[1])?;
    if width==0||height==0||width>count(&program["maximumExtent"][0])?||height>count(&program["maximumExtent"][1])?{return Err("E_BUDGET: spectral output extent".into());}
    Ok((width,height,sampling::window(program,inputs,width,height)?))
}
fn prepare(program:&Value,native:&Value,camera:&Value,b:&mut Budget,c:&AtomicBool)->Result<PreparedScene>{
    b.charge(1,c)?;if program["schema"]!="asterion.transport/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_TYPE: actual owned spectral transport program".into());}
    let wavelengths=program["wavelengthsNm"].as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: owned independent spectral quadrature")?;let n=wavelengths.len();
    let quadrature=spectrum(&program["quadratureWeightsNm"],n,None,b,c)?;let responses=program["sensorResponse"].as_array().filter(|a|a.len()==n).ok_or("E_TYPE: actual calibrated three-channel sensor response")?;
    reserve(b,n,24)?;let response=responses.iter().map(|v|{b.charge(3,c)?;vec3(v)}).collect::<Result<Vec<_>>>()?;let mut previous=0.;for value in wavelengths{b.charge(1,c)?;let value=real(value)?;if value<=previous{return Err("E_TYPE: strictly ordered positive wavelengths".into());}previous=value;}
    if native["lengthUnit"]!="m"||native["spectralUnit"]!="per-nm"{return Err("E_TYPE: actual spatial and spectral source units".into());}
    let samples=count(&program["samplesPerPixel"])?;let maximum_bounces=count(&program["maximumBounces"])?;let roulette=count(&program["rouletteStart"])?;let leaf=count(&program["leafTriangles"])?;let epsilon=real(&program["rayEpsilonMeters"])?;
    if samples<2||maximum_bounces==0||roulette>=maximum_bounces||leaf==0||epsilon<=0.{return Err("E_TYPE: explicit owned transport sampling/precision policy".into());}
    let triangles=native["triangles"].as_array().ok_or("E_TYPE: actual native scene triangles")?;if triangles.len()>count(&program["maximumTriangles"])?{return Err("E_BUDGET: actual triangle admission".into());}
    reserve(b,triangles.len(),std::mem::size_of::<Triangle>()+std::mem::size_of::<Option<motion::Track<3>>>()+std::mem::size_of::<Vec<fields::Uv>>()+std::mem::size_of::<usize>())?;
    let point_null_visibility=match program.get("pointLightVisibility"){None=>false,Some(v) if v==POINT_NULL_VISIBILITY=>true,_=>return Err("E_TYPE: actual point-light visibility policy".into())};
    let area_null_visibility=match program.get("areaLightVisibility"){None=>false,Some(v) if v==AREA_NULL_VISIBILITY=>true,_=>return Err("E_TYPE: actual area-light visibility policy".into())};
    let planar_point_refraction=match program.get("planarPointRefraction"){None=>false,Some(v) if v==PLANAR_POINT_REFRACTION=>true,_=>return Err("E_TYPE: actual planar point refraction policy".into())};
    let anisotropic_surface=match program.get("anisotropicSurface"){None=>false,Some(v) if v==ANISOTROPIC_SURFACE=>true,_=>return Err("E_TYPE: actual directional microfacet policy".into())};
    let film_policy=match program.get("thinFilm"){None=>false,Some(v) if v==THIN_FILM=>true,_=>return Err("E_TYPE: actual coherent thin-film policy".into())};
    let film_wavelengths=if film_policy{spectrum(&program["wavelengthsNm"],n,None,b,c)?}else{Vec::new()};
    let mut scene=Scene{triangles:Vec::new(),uv:Vec::new(),motion:Vec::new(),textures:fields::textures(native,program,b,c)?,materials:Vec::new(),media:Vec::new(),points:Vec::new(),environment:spectrum(&native["environmentRadiance"],n,None,b,c)?,geometry:None,emitters:vec![],tracking_steps:0,point_null_visibility,area_null_visibility,planar_point_refraction,planar_verified:std::cell::Cell::new(0),planar_lit:std::cell::Cell::new(0),anisotropic_surface,anisotropic_hits:std::cell::Cell::new(0),film_policy,film_hits:std::cell::Cell::new(0),wavelengths:film_wavelengths};
    scene.triangles.try_reserve_exact(triangles.len())?;scene.uv.try_reserve_exact(triangles.len())?;scene.motion.try_reserve_exact(triangles.len())?;scene.emitters.try_reserve_exact(triangles.len())?;
    for(field,limit,width)in[("media","maximumMedia",std::mem::size_of::<Medium>()),("materials","maximumMaterials",std::mem::size_of::<Material>()),("pointLights","maximumPointLights",std::mem::size_of::<Point>())]{
        let length=native[field].as_array().ok_or("E_TYPE: actual optical record list")?.len();if length>count(&program[limit])?{return Err("E_BUDGET: actual optical record admission".into());}reserve(b,length,width)?;
        match field{"media"=>scene.media.try_reserve_exact(length)?,"materials"=>scene.materials.try_reserve_exact(length)?,"pointLights"=>scene.points.try_reserve_exact(length)?,_=>unreachable!()}
    }
    let mut volume_values=0usize;let mut motion_keys=0usize;
    for medium in native["media"].as_array().ok_or("E_TYPE: actual native medium list")?{
        b.charge(1,c)?;let grid=volume::parse(medium,program,n,&mut volume_values,b,c)?;
        let eta=spectrum(&medium["refractiveIndex"],n,None,b,c)?;if eta.iter().any(|eta|*eta<=0.){return Err("E_TYPE: positive actual refractive index".into());}
        let(absorption,scattering,g)=if grid.is_some(){(Vec::new(),Vec::new(),Vec::new())}else{
            reserve(b,n,8)?;let g=medium["anisotropy"].as_array().filter(|a|a.len()==n).ok_or("E_TYPE: spectral scattering phase")?.iter().map(|v|{b.charge(1,c)?;real(v)}).collect::<Result<Vec<_>>>()?;
            if g.iter().any(|g|g.abs()>=1.){return Err("E_TYPE: finite nonsingular phase anisotropy".into());}
            let a=spectrum(&medium["absorptionPerMeter"],n,None,b,c)?;let s=spectrum(&medium["scatteringPerMeter"],n,None,b,c)?;
            if a.iter().zip(&s).any(|(a,s)|!(a+s).is_finite()){return Err("E_NUMERIC: homogeneous extinction overflow".into());}(a,s,g)
        };
        let emission=if grid.is_some(){Vec::new()}else if let Some(emission)=medium.get("emissionRadiancePerMeter"){spectrum(emission,n,None,b,c)?}else{reserve(b,n,8)?;vec![0.;n]};
        scene.media.push(Medium{absorption,scattering,g,eta,emission,grid});
    }
    if scene.media.iter().any(|medium|medium.grid.is_some()){scene.tracking_steps=count(&program["maximumTrackingSteps"])?;if scene.tracking_steps==0{return Err("E_TYPE: positive actual null-collision work bound".into());}}
    for material in native["materials"].as_array().ok_or("E_TYPE: actual native material list")?{
        let kind=material["kind"].as_str().ok_or("E_TYPE: physical scattering law")?;if !matches!(kind,"diffuse"|"conductor"|"dielectric"){return Err("E_UNSUPPORTED: declared physical scattering law".into());}
        let roughness=real(&material["roughness"])?;if !(0. ..=1.).contains(&roughness){return Err("E_TYPE: actual microfacet roughness".into());}
        let eta=spectrum(&material["refractiveIndex"],n,None,b,c)?;if eta.iter().any(|eta|*eta<=0.){return Err("E_TYPE: actual material refractive index".into());}
        let medium=if material["interiorMedium"].is_null(){None}else{Some(count(&material["interiorMedium"])?) };if medium.is_some_and(|id|id>=scene.media.len()){return Err("E_TYPE: material references an absent actual medium".into());}
        if kind=="dielectric"&&medium.map(|id|scene.media[id].eta.as_slice()!=eta.as_slice()).unwrap_or(true){return Err("E_INCONSISTENT: dielectric surface and volume optical indices differ".into());}
        reserve(b,kind.len(),1)?;let fields=fields::Fields::parse(material,&scene.textures,n,kind=="dielectric",b,c)?;let anisotropy=anisotropic::Authored::parse(material,kind,anisotropic_surface)?;let film=thin_film::Film::parse(material,kind,film_policy,n,b,c)?;
        scene.materials.push(Material{kind:kind.into(),reflectance:spectrum(&material["albedo"],n,Some(1.),b,c)?,eta,
            k:spectrum(&material["extinctionCoefficient"],n,None,b,c)?,emission:spectrum(&material["emissionRadiance"],n,None,b,c)?,roughness,
            two_sided:material["twoSidedEmission"].as_bool().ok_or("E_TYPE: actual emitter sidedness")?,medium,fields,anisotropy,film});
    }
    for source in triangles{b.charge(1,c)?;let rows=source["vertices"].as_array().filter(|a|a.len()==3).ok_or("E_TYPE: triangle native vertices")?;let points=[vec3(&rows[0])?,vec3(&rows[1])?,vec3(&rows[2])?];let cross=points[1].sub(points[0]).cross(points[2].sub(points[0]));let area=cross.norm()*0.5;let normal=cross.unit()?;
        let material=count(&source["material"])?;if material>=scene.materials.len(){return Err("E_TYPE: triangle references an absent material".into());}let object=count(&source["object"])?;
        if !area.is_finite()||area<=0.{return Err("E_GEOMETRY: finite positive physical triangle area".into());}
        let uv=fields::uv_sets(source,b,c)?;scene.materials[material].fields.validate_uv(&uv,b,c)?;
        if let Some(aniso)=scene.materials[material].anisotropy{b.charge(uv.len()as u64+128,c)?;aniso.frame(&uv,points,normal,aniso.axes)?;}
        scene.uv.push(uv);
        let movement=motion::triangle(source,program,&mut motion_keys,b,c)?;
        let vertex_normals=if let Some(raw)=source.get("vertexNormals").filter(|_|program["characterInstanceNormals"]=="asterion.artwork-physical-character-instances/1"){
            if movement.is_some(){return Err("E_SCOPE: actual moving triangle requires time-bound normal fields".into());}
            let rows=raw.as_array().filter(|r|r.len()==3).ok_or("E_SHAPE: actual vertex-normal incidence")?;
            let values=[vec3(&rows[0])?.unit()?,vec3(&rows[1])?.unit()?,vec3(&rows[2])?.unit()?];
            if values.iter().any(|v|v.dot(normal)<=0.){return Err("E_GEOMETRY: actual smooth normal contradicts triangle orientation".into());}
            Some(values)
        }else{None};
        scene.motion.push(movement);
        // A declared emission texture remains a light-selection candidate even
        // when its base value is zero. Its actual sampled spectrum decides its
        // contribution, so no textured emitter is silently missed.
        if scene.materials[material].emission.iter().any(|x|*x>0.)||scene.materials[material].fields.emission.is_some(){scene.emitters.push(scene.triangles.len());}scene.triangles.push(Triangle{points,normal,vertex_normals,area,material,object});}
    for point in native["pointLights"].as_array().ok_or("E_TYPE: actual point light list")?{scene.points.push(Point{position:vec3(&point["position"])?,intensity:spectrum(&point["spectralIntensity"],n,None,b,c)?,motion:motion::point(point,program,&mut motion_keys,b,c)?});}
    scene.geometry=Some(crate::native_geometry::Bvh::build(scene.triangles.len(),leaf,|index|Ok(scene.triangles[index].points.map(|point|point.0)),b,c)?);
    let camera_motion=motion::camera(camera,program,&mut motion_keys,b,c)?;let shutter=motion::shutter(camera,motion_keys!=0)?;
    for track in scene.motion.iter().flatten(){track.covers(shutter)?;}for point in &scene.points{if let Some(track)=&point.motion{track.covers(shutter)?;}}if let Some(track)=&camera_motion{track.covers(shutter)?;}
    let source_media=camera["containingMedia"].as_array().ok_or("E_TYPE: explicit camera medium nesting")?;reserve(b,source_media.len(),std::mem::size_of::<(usize,usize)>())?;let mut initial_media=Vec::new();initial_media.try_reserve_exact(source_media.len())?;
    for entry in source_media{b.charge(1,c)?;let medium=count(&entry["medium"])?;if medium>=scene.media.len(){return Err("E_TYPE: camera medium is absent".into());}initial_media.push((count(&entry["object"])?,medium));}
    Ok(PreparedScene{scene,quadrature,response,samples,maximum_bounces,roulette,epsilon,camera_motion,motion_keys,shutter,initial_media})
}
/// Same-object, same-material first-hit pair agreement. No opaque identity
/// inference: a transparent first surface still denotes an optical interface.
struct SurfaceAgreement{
    labels:Vec<(usize,usize)>,
    values:Vec<f64>,
    current:Option<usize>,
    frequencies:std::collections::BTreeMap<Option<(usize,usize)>,u64>,
    samples:u64,pairs:u64,mixed:usize,
    ownership:Option<(Vec<bool>,Vec<Option<(usize,bool)>>)>,
}
impl SurfaceAgreement{
    fn new(labels:Vec<(usize,usize)>,pixels:usize)->Self{Self{labels,values:vec![0.;pixels],current:None,frequencies:Default::default(),samples:0,pairs:0,mixed:0,ownership:None}}
    fn with_ownership(mut self,opaque:Vec<bool>,pixels:usize)->Self{self.ownership=Some((opaque,vec![None;pixels]));self}
    fn finish_pixel(&mut self){
        if let Some(i)=self.current.take(){if self.samples>=2{
            self.values[i]=if self.frequencies.len()==1{1.}else{(2.*(self.pairs as f64)/(self.samples as f64*(self.samples-1)as f64)).min(f64::from_bits(1f64.to_bits()-1))};
            self.mixed+=usize::from(self.frequencies.len()>1);
            if let Some((opaque,owners))=&mut self.ownership{
                // Different material interfaces may belong to the same
                // actual object. Require unanimous first geometry and separately
                // report opaque support, not majority vote.
                let mut agreed=None;let mut complete=true;let mut fully_opaque=true;
                for label in self.frequencies.keys(){
                    let Some((object,material))=*label else{complete=false;break};
                    if agreed.is_some_and(|v|v!=object){complete=false;break;}
                    fully_opaque&=opaque.get(material).copied().unwrap_or(false);
                    agreed=Some(object);
                }
                if complete{owners[i]=agreed.map(|object|(object,fully_opaque));}
            }
        }}
        self.frequencies.clear();self.samples=0;self.pairs=0;
    }
    fn sample(&mut self,index:usize,triangle:Option<usize>,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if self.current!=Some(index){self.finish_pixel();self.current=Some(index);}
        let key=triangle.map(|i|self.labels.get(i).copied().ok_or("E_INTEGRITY: actual first optical surface")).transpose()?;
        b.charge(8+u64::from(self.frequencies.len().max(1).ilog2()),c)?;
        let count=self.frequencies.entry(key).or_default();
        self.pairs=self.pairs.checked_add(*count).ok_or("E_LIMIT: first optical surface pair count")?;
        *count=count.checked_add(1).ok_or("E_LIMIT: first optical surface observations")?;
        self.samples=self.samples.checked_add(1).ok_or("E_LIMIT: first optical surface samples")?;Ok(())
    }
}
fn run_prepared(program:&Value,inputs:&Value,camera:&Value,prepared:&mut PreparedScene,b:&mut Budget,c:&AtomicBool,visibility:bool,ownership:bool)->Result<Value>{
    let(width,height,window)=window_extent(program,inputs)?;
    let PreparedScene{scene,quadrature,response,samples,maximum_bounces,roulette,epsilon,camera_motion,motion_keys,shutter,initial_media}=prepared;
    let(n,samples,maximum_bounces,roulette,epsilon,motion_keys,shutter)=(quadrature.len(),*samples,*maximum_bounces,*roulette,*epsilon,*motion_keys,*shutter);
    let wavelengths=&program["wavelengthsNm"];
    scene.planar_verified.set(0);scene.planar_lit.set(0);scene.anisotropic_hits.set(0);scene.film_hits.set(0);
    let seed=inputs["seed"].as_array().filter(|a|a.len()==32).ok_or("E_TYPE: recorded native 32-byte transport seed")?;let mut seed_bytes=[0u8;32];for(index,value)in seed.iter().enumerate(){seed_bytes[index]=u8::try_from(value.as_u64().ok_or("E_TYPE: transport seed octet")?)?;}
    reserve(b,n,4*std::mem::size_of::<Value>()+8)?;
    // A complete directly observed course never resumes a partial
    // visibility record. Historical staged/checkpoint output is unchanged.
    let mut visibility=if visibility{
        if program.get("checkpointInput").is_some(){return Err("E_SCOPE: complete first-surface observation only".into());}
        let pixels=width.checked_mul(height).ok_or("E_LIMIT: actual visibility grid")?;
        reserve(b,pixels,8+std::mem::size_of::<Value>())?;
        reserve(b,scene.triangles.len(),std::mem::size_of::<(usize,usize)>())?;
        reserve(b,samples.min(scene.triangles.len().saturating_add(1)),128)?;
        let agreement=SurfaceAgreement::new(scene.triangles.iter().map(|t|(t.object,t.material)).collect(),pixels);
        if ownership{
            reserve(b,pixels,std::mem::size_of::<Option<(usize,bool)>>()+3*std::mem::size_of::<Value>())?;
            reserve(b,scene.materials.len(),1)?;
            // An initial optical medium can scatter before the geometric
            // hit; such a path cannot establish opaque subject support.
            Some(agreement.with_ownership(scene.materials.iter().map(|m|initial_media.is_empty()&&matches!(m.kind.as_str(),"diffuse"|"conductor")).collect(),pixels))
        }else{Some(agreement)}
    }else{None};
    let sampled=sampling::run_observed(program,inputs,width,height,samples,seed_bytes,b,c,|pixel,rng,b,c|{
        b.charge(1,c)?;let wavelength=(rng.next(b,c)?*n as f64)as usize;
        let time=if shutter[0]==shutter[1]{shutter[0]}else{shutter[0]+(shutter[1]-shutter[0])*rng.next(b,c)?};if motion_keys!=0{scene.set_time(time,b,c)?;}
        let pose=camera_motion.as_ref().map(|track|track.sample(time,b,c)).transpose()?;
        let ray=camera_ray(camera,pose,window.x+pixel%width,window.y+pixel/width,window.width,window.height,rng,b,c)?;let first=scene.intersect(ray,f64::INFINITY,epsilon,b,c)?;
        let result=trace(scene,ray,first,wavelength,initial_media,maximum_bounces,roulette,epsilon,rng,b,c)?;
        let value=std::array::from_fn(|channel|result.radiance*response[wavelength].0[channel]*quadrature[wavelength]*n as f64);
        if value.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual sensor radiance overflow".into());}
        Ok(sampling::Sample{value,primary:first.map(|hit|hit.triangle),bounces:result.bounces,depth_limited:!result.terminated})
    },|pixel,sample,b,c|{if let Some(v)=&mut visibility{v.sample(pixel,sample.primary,b,c)?;}Ok(())})?;
    let mut result=json!({"radiance":{"shape":[1,3,height,width],"values":sampled.average},"varianceOfMean":{"shape":[1,3,height,width],"values":sampled.variance,"validWhereSampleCountAtLeast":2},
        "sampleCounts":{"shape":[height,width],"values":sampled.counts},"checkpoint":sampled.checkpoint,
        "clock":{"samplesPerPixelLimit":samples,"seed":seed,"randomStream":"sha256-u52-open-v2","shutterSeconds":shutter,"exposure":"uniform-frozen-scene-time","normalization":"shutter-duration-average",
            "sensorWindow":{"fullExtent":[window.width,window.height],"origin":[window.x,window.y]}},"transport":{"paths":sampled.paths,"stagePaths":sampled.stage_paths,"bounces":sampled.bounces,"depthLimitedPaths":sampled.depth_limited,
            "complete":sampled.sampling_complete&&sampled.depth_limited==0,"samplingComplete":sampled.sampling_complete,"estimator":"hero-wavelength-path-transport-with-multiple-importance-sampling","finiteDepthBiasPresent":sampled.depth_limited!=0,
            "pilotPaths":sampled.pilot_paths,"adaptivePlanning":"independent-pilot-variance-and-primary-visibility; no-claimed-statistical-coverage-proof","resumed":sampled.resumed,
            "spectralQuadrature":{"wavelengthsNm":wavelengths,"weightsNm":quadrature},"materialUnits":"native-spectral-per-nm","geometry":"actual-triangles",
            "spectralTextures":scene.textures.len(),"motionKeys":motion_keys,"heterogeneousMedia":scene.media.iter().filter(|m|m.grid.is_some()).count(),
            "volumeEstimator":"delta-tracking-collisions-null-event-emission-and-independent-ratio-tracking-transmittance","shadingModel":"geometric-hemisphere-clipped-radiance-BSDF",
            "numericalPolicy":{"arithmetic":"binary64-libm","rayOriginOffsetMeters":epsilon,"surfacePredicates":"exact-on-admitted-binary64-geometry","finitePrecisionErrorPresent":true},
            "nativeRepresentationRetained":true,"empiricalAcceptance":"pending"}});
    if scene.anisotropic_surface{
        result["transport"]["anisotropicSurface"]=json!(ANISOTROPIC_SURFACE);
        result["transport"]["anisotropicSurfaceEvidence"]=json!({"actualDirectionalMaterials":scene.materials.iter().filter(|m|m.anisotropy.is_some()).count(),
            "actualDirectionalTriangles":scene.triangles.iter().filter(|t|scene.materials[t.material].anisotropy.is_some()).count(),"surfaceEvaluationsThisStage":scene.anisotropic_hits.get(),
            "actualUvTangentFrame":true,"countsIncludeExecutedPilotAndProduction":true,"materialIdentityInferred":false});
    }
    if scene.film_policy{
        result["transport"]["thinFilm"]=json!(THIN_FILM);
        result["transport"]["thinFilmEvidence"]=json!({"actualCoatedMaterials":scene.materials.iter().filter(|m|m.film.is_some()).count(),
            "actualCoatedTriangles":scene.triangles.iter().filter(|t|scene.materials[t.material].film.is_some()).count(),"surfaceEvaluationsThisStage":scene.film_hits.get(),
            "actualSpectralInterference":true,"countsIncludeExecutedPilotAndProduction":true,"materialIdentityInferred":false});
    }
    if scene.point_null_visibility{result["transport"]["pointLightVisibility"]=json!(POINT_NULL_VISIBILITY);}
    if scene.area_null_visibility{result["transport"]["areaLightVisibility"]=json!(AREA_NULL_VISIBILITY);}
    if scene.planar_point_refraction{
        result["transport"]["planarPointRefraction"]=json!(PLANAR_POINT_REFRACTION);
        result["transport"]["planarPointRefractionEvidence"]=json!({"verifiedConnectionsThisStage":scene.planar_verified.get(),"nonzeroContributionsThisStage":scene.planar_lit.get(),
            "countsIncludeExecutedPilotAndProduction":true,"coursePilotPaths":sampled.pilot_paths,"generalCausticsEstablished":false});
    }
    if let Some(mut v)=visibility{
        if !sampled.sampling_complete{return Err("E_INCOMPLETE: complete first-surface visibility observation".into());}
        v.finish_pixel();
        result["firstSurfaceVisibility"]=json!({"schema":"asterion.transport-first-surface-agreement/1","shape":[height,width],
            "values":v.values,"mixedPixels":v.mixed,"productionSamplesOnly":true,"additionalRays":0,"class":"object-material-or-environment",
            "opaqueIdentityEstablished":false});
        if let Some((_,owners))=v.ownership{
            let observed=owners.iter().filter(|v|v.is_some()).count();
            let opaque=owners.iter().filter(|v|v.is_some_and(|(_,opaque)|opaque)).count();
            result["firstObjectGeometry"]=json!({"schema":"asterion.transport-first-object-geometry/1","shape":[height,width],
                "objects":owners,"unanimousPixels":observed,"opaquePixels":opaque,"productionSamplesOnly":true,"additionalRays":0,"semanticIdentityEstablished":false});
        }
    }
    Ok(result)
}

/// Ordinary transport retains the same numerical implementation, immutable
/// physical source and exact camera policy. Only source preparation is now a
/// distinct phase so explicitly registered static sensor windows may reuse it.
pub fn execute(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if program["schema"]!="asterion.transport/1"||program["numericPolicy"]!="strict-reference-v1"{return Err("E_TYPE: actual owned spectral transport program".into());}
    window_extent(program,inputs)?;
    let native=&inputs[program["sceneInput"].as_str().ok_or("E_TYPE: owned native scene role")?];
    let camera=&inputs[program["cameraInput"].as_str().ok_or("E_TYPE: actual camera role")?];
    let mut prepared=prepare(program,native,camera,b,c)?;
    run_prepared(program,inputs,camera,&mut prepared,b,c,false,false)
}
/// A private physically prepared source: the policy and camera are immutable
/// members, not caller-overridable future inputs. The cache's owning native
/// session reserves retained_bytes for its lifetime. Only static geometry is
/// reusable; a moving BVH is intentionally not retained between windows.
pub(crate) struct PreparedWindow{owned:PreparedScene,program:Value,camera:Value,retained_bytes:u64}
impl PreparedWindow{
    pub(crate) fn new(program:Value,native:&Value,camera:Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if program["sceneInput"]!="scene"||program["cameraInput"]!="camera"||program["extentInput"]!="extent"||program["rasterWindowInput"]!="detailWindow"||
            program.get("checkpointInput").is_some()||program.get("maximumSamplesPerStage").is_some(){return Err("E_SCOPE: exact source-owned complete registered physical window".into());}
        let before=b.live_bytes;
        let owned=prepare(&program,native,&camera,b,c)?;
        let owned_json=crate::native_program::value_bytes(&program,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&camera,b.max_bytes,0)?).ok_or("E_LIMIT: retained physical camera/policy")?;
        b.reserve(owned_json.checked_add(std::mem::size_of::<Self>()as u64).ok_or("E_LIMIT: physical prepared source footprint")?)?;
        let retained_bytes=b.live_bytes.checked_sub(before).ok_or("E_INVARIANT: native physical preparation ownership")?;
        Ok(Self{owned,program,camera,retained_bytes})
    }
    pub(crate) fn retained_bytes(&self)->u64{self.retained_bytes}
    pub(crate) fn cacheable(&self)->bool{self.owned.motion_keys==0}
    pub(crate) fn render(&mut self,extent:[usize;2],full:[usize;2],origin:[usize;2],seed:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let inputs=json!({"extent":extent,"seed":seed,"detailWindow":{"fullExtent":full,"origin":origin}});
        run_prepared(&self.program,&inputs,&self.camera,&mut self.owned,b,c,false,false)
    }
    pub(crate) fn render_ownership(&mut self,extent:[usize;2],full:[usize;2],origin:[usize;2],seed:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let inputs=json!({"extent":extent,"seed":seed,"detailWindow":{"fullExtent":full,"origin":origin}});
        run_prepared(&self.program,&inputs,&self.camera,&mut self.owned,b,c,true,true)
    }
    pub(crate) fn render_visible(&mut self,extent:[usize;2],full:[usize;2],origin:[usize;2],seed:&[u8],b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let inputs=json!({"extent":extent,"seed":seed,"detailWindow":{"fullExtent":full,"origin":origin}});
        run_prepared(&self.program,&inputs,&self.camera,&mut self.owned,b,c,true,false)
    }
}


#[cfg(test)]mod first_surface_tests{
    use super::*;
    #[test]fn null_dielectric_point_illumination_crosses_actual_absorbing_slab_not_refractive_glass()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1_000_000);
        let program=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","pointLightVisibility":POINT_NULL_VISIBILITY,
            "wavelengthsNm":[550.],"quadratureWeightsNm":[1.],"sensorResponse":[[1.,1.,1.]],"samplesPerPixel":2,"maximumBounces":4,"rouletteStart":3,
            "leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":2,"maximumMaterials":1,"maximumMedia":1,"maximumPointLights":1});
        let mut scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.],"pointLights":[{"position":[-0.5,-0.5,4.],"spectralIntensity":[16.]}],
            "media":[{"refractiveIndex":[1.],"absorptionPerMeter":[0.5],"scatteringPerMeter":[0.],"anisotropy":[0.]}],
            "materials":[{"kind":"dielectric","roughness":0.,"refractiveIndex":[1.],"albedo":[0.8],"extinctionCoefficient":[0.],"emissionRadiance":[0.],"twoSidedEmission":false,"interiorMedium":0}],
            "triangles":[{"vertices":[[-2.,-2.,1.],[-2.,2.,1.],[2.,-2.,1.]],"material":0,"object":7},
                         {"vertices":[[-2.,-2.,3.],[2.,-2.,3.],[-2.,2.,3.]],"material":0,"object":7}]});
        let camera=json!({"containingMedia":[]});
        let prepared=prepare(&program,&scene,&camera,&mut b,&c)?;
        let mut rng=Rng{seed:[4;32],counter:0};
        let p=V([-0.5,-0.5,0.]);let direction=V([0.,0.,1.]);
        let received=point_visibility(&prepared.scene,p,direction,4.,0,&[],None,1e-6,&mut rng,&mut b,&c)?;
        // 2 m of actual absorption and two exact surface transmissions.
        assert!((received-0.8*0.8*libm::exp(-1.)).abs()<1e-12);
        assert_eq!(rng.counter,0);
        let receiver=Surface{kind:"diffuse",reflectance:1.,eta:1.,k:0.,emission:0.,roughness:0.,normal:direction,anisotropy:None,film:None};
        let lit=direct(&prepared.scene,p,Some(direction),direction,Some(&receiver),0.,0,1.,1.,None,None,&[],None,1e-6,&mut rng,&mut b,&c)?;
        assert!((lit-received/PI).abs()<1e-12);
        let mut historical=program.clone();historical.as_object_mut().unwrap().remove("pointLightVisibility");
        let old=prepare(&historical,&scene,&camera,&mut b,&c)?;
        assert_eq!(direct(&old.scene,p,Some(direction),direction,Some(&receiver),0.,0,1.,1.,None,None,&[],None,1e-6,&mut rng,&mut b,&c)?,0.);
        scene["materials"][0]["refractiveIndex"]=json!([1.5]);scene["media"][0]["refractiveIndex"]=json!([1.5]);
        let refractive=prepare(&program,&scene,&camera,&mut b,&c)?;
        assert_eq!(point_visibility(&refractive.scene,p,direction,4.,0,&[],None,1e-6,&mut rng,&mut b,&c)?,0.);
        Ok(())
    }
    #[test]fn null_transmission_retains_competing_environment_pdf_and_actual_path_weight()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1_000_000);
        let program=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","areaLightVisibility":AREA_NULL_VISIBILITY,
            "wavelengthsNm":[550.],"quadratureWeightsNm":[1.],"sensorResponse":[[1.,1.,1.]],"samplesPerPixel":2,"maximumBounces":4,"rouletteStart":3,
            "leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":3,"maximumMaterials":2,"maximumMedia":1,"maximumPointLights":0});
        let scene=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[1.],"pointLights":[],
            "media":[{"refractiveIndex":[1.],"absorptionPerMeter":[0.],"scatteringPerMeter":[0.],"anisotropy":[0.]}],
            "materials":[{"kind":"dielectric","roughness":0.,"refractiveIndex":[1.],"albedo":[0.8],"extinctionCoefficient":[0.],"emissionRadiance":[0.],"twoSidedEmission":false,"interiorMedium":0},
                         {"kind":"diffuse","roughness":0.,"refractiveIndex":[1.],"albedo":[1.],"extinctionCoefficient":[0.],"emissionRadiance":[0.],"twoSidedEmission":false,"interiorMedium":null}],
            "triangles":[{"vertices":[[-100.,-100.,1.],[0.,100.,1.],[100.,-100.,1.]],"material":0,"object":7},
                         {"vertices":[[-100.,-100.,2.],[100.,-100.,2.],[0.,100.,2.]],"material":0,"object":7},
                         {"vertices":[[-100.,-100.,0.],[100.,-100.,0.],[0.,100.,0.]],"material":1,"object":8}]});
        let camera=json!({"containingMedia":[]});let prepared=prepare(&program,&scene,&camera,&mut b,&c)?;
        let ray=Ray{origin:V([0.,0.,0.5]),direction:V([0.,0.,-1.])};
        let first=prepared.scene.intersect(ray,f64::INFINITY,1e-6,&mut b,&c)?;
        assert_eq!(first.map(|h|h.triangle),Some(2));
        let mut rng=Rng{seed:[5;32],counter:0};
        let result=trace(&prepared.scene,ray,first,0,&[],4,3,1e-6,&mut rng,&mut b,&c)?;
        // Independently derive the two actual sampling densities from this
        // fixed seed. The deterministic null interfaces must not add a new
        // sampling event or erase the preceding diffuse density.
        let mut reference=Rng{seed:[5;32],counter:0};
        let _=reference.next(&mut b,&c)?;
        let z=1.-2.*reference.next(&mut b,&c)?;let _=reference.next(&mut b,&c)?;
        let cosine=libm::sqrt(1.-reference.next(&mut b,&c)?);let _=reference.next(&mut b,&c)?;
        assert!(z>0.&&cosine>0.);
        let lp=1./(4.*PI);
        let expected=0.64*(z/PI*power(lp,z/PI)/lp+power(cosine/PI,lp));
        assert!(result.terminated);assert_eq!(rng.counter,5);
        assert!((result.radiance-expected).abs()<1e-12);
        let transmitted=point_visibility(&prepared.scene,V([0.,0.,0.]),V([0.,0.,1.]),f64::INFINITY,0,&[],None,1e-6,&mut rng,&mut b,&c)?;
        assert!((transmitted-0.64).abs()<1e-12);
        Ok(())
    }
    #[test]fn actual_parallel_glass_bends_point_illumination_and_rejects_nonplanar_rough_path()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1_000_000);
        let program=json!({"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","planarPointRefraction":PLANAR_POINT_REFRACTION,
            "wavelengthsNm":[550.],"quadratureWeightsNm":[1.],"sensorResponse":[[1.,1.,1.]],"samplesPerPixel":2,"maximumBounces":4,"rouletteStart":3,
            "leafTriangles":2,"rayEpsilonMeters":1e-6,"maximumTriangles":2,"maximumMaterials":1,"maximumMedia":1,"maximumPointLights":1});
        let mut native=json!({"lengthUnit":"m","spectralUnit":"per-nm","environmentRadiance":[0.],"pointLights":[{"position":[2.,0.,4.],"spectralIntensity":[16.]}],
            "media":[{"refractiveIndex":[1.5],"absorptionPerMeter":[0.5],"scatteringPerMeter":[0.],"anisotropy":[0.]}],
            "materials":[{"kind":"dielectric","roughness":0.,"refractiveIndex":[1.5],"albedo":[0.8],"extinctionCoefficient":[0.],"emissionRadiance":[0.],"twoSidedEmission":false,"interiorMedium":0}],
            "triangles":[{"vertices":[[-30.,-30.,1.],[0.,30.,1.],[30.,-30.,1.]],"material":0,"object":7},
                         {"vertices":[[-30.,-30.,3.],[30.,-30.,3.],[0.,30.,3.]],"material":0,"object":7}]});
        let camera=json!({"containingMedia":[]});let prepared=prepare(&program,&native,&camera,&mut b,&c)?;
        let mut rng=Rng{seed:[9;32],counter:0};
        let p=V([0.,0.,0.]);let l=V([2.,0.,4.]);
        let specular::Outcome::Refracted(connection)=specular::connect(&prepared.scene,p,l,0,&[],1e-6,&mut rng,&mut b,&c)? else{panic!("actual point connection absent")};
        let momentum=connection.direction.0[0];let c0=connection.direction.0[2];let c1=libm::sqrt(1.-(momentum/1.5).powi(2));
        assert!(momentum>(2./libm::sqrt(20.))); // more lateral advance in air, less in glass
        assert!((2.*momentum/c0+2.*momentum/1.5/c1-2.).abs()<2e-7);
        let expected=0.8*0.8*(1.-fresnel(c0,1.,1.5)?).powi(2)*libm::exp(-1./c1);
        assert!((connection.transmission-expected).abs()<1e-6);assert_eq!(rng.counter,0);
        let receiver=Surface{kind:"diffuse",reflectance:1.,eta:1.,k:0.,emission:0.,roughness:0.,normal:V([0.,0.,1.]),anisotropy:None,film:None};
        let accepted=direct(&prepared.scene,p,Some(receiver.normal),receiver.normal,Some(&receiver),0.,0,1.,1.,None,None,&[],None,1e-6,&mut rng,&mut b,&c)?;
        assert!((accepted-c0/PI*16.*connection.transmission*connection.geometry).abs()<1e-9);
        native["materials"][0]["roughness"]=json!(0.2);let rough=prepare(&program,&native,&camera,&mut b,&c)?;
        assert!(matches!(specular::connect(&rough.scene,p,l,0,&[],1e-6,&mut rng,&mut b,&c)?,specular::Outcome::Unsupported));
        Ok(())
    }
    #[test]fn first_object_geometry_distinguishes_material_seams_transmitters_and_competing_objects()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,10000);
        let mut observations=SurfaceAgreement::new(vec![(7,0),(7,1),(8,0),(7,2)],4).with_ownership(vec![true,true,false],4);
        for triangle in [Some(0),Some(1)]{observations.sample(0,triangle,&mut b,&cancel)?;}
        for triangle in [Some(0),Some(2)]{observations.sample(1,triangle,&mut b,&cancel)?;}
        for triangle in [Some(0),Some(3)]{observations.sample(2,triangle,&mut b,&cancel)?;}
        for triangle in [Some(0),None]{observations.sample(3,triangle,&mut b,&cancel)?;}
        observations.finish_pixel();assert_eq!(observations.ownership.unwrap().1,vec![Some((7,true)),None,Some((7,false)),None]);
        Ok(())
    }
    #[test]fn first_surface_pair_agreement_groups_actual_triangle_seams_but_not_occluders()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,10000);
        let mut observations=SurfaceAgreement::new(vec![(7,2),(7,2),(8,2),(7,3)],3);
        // A triangulation seam on the same material and object is not an
        // optical ownership boundary. A second object or material is.
        for triangle in [Some(0),Some(1),Some(0),Some(1)]{observations.sample(0,triangle,&mut b,&cancel)?;}
        for triangle in [Some(0),Some(2),Some(0),Some(2)]{observations.sample(1,triangle,&mut b,&cancel)?;}
        for triangle in [Some(0),Some(3),None,None]{observations.sample(2,triangle,&mut b,&cancel)?;}
        observations.finish_pixel();
        assert_eq!(observations.values,[1.,1./3.,1./6.]);assert_eq!(observations.mixed,2);
        Ok(())
    }
}
