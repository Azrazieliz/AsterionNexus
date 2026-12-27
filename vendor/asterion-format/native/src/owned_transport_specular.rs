//! Exact point-light connection through actually intersected parallel planar
//! smooth dielectric boundaries. The conserved transverse Snell momentum
//! determines both the bent physical path and geometric spreading. Unsupported
//! curved, rough or differently ordered paths are not guessed.
use super::{Scene,V,Ray,Hit,Rng,Budget,Result,AtomicBool,attenuation,material_fresnel,basis};
pub(crate) const POLICY:&str="asterion.transport-planar-point-refraction/1";
pub(super) struct Connection{pub direction:V,pub geometry:f64,pub transmission:f64}
pub(super) enum Outcome{Clear,Blocked,Refracted(Connection),Unsupported}
#[derive(Clone,Copy)]
struct Layer{depth:f64,eta:f64,medium:Option<usize>,boundary:Option<(usize,usize,bool)>}
fn layer_eta(scene:&Scene,stack:&[(usize,usize)],w:usize)->f64{stack.last().map(|&(_,m)|scene.media[m].eta[w]).unwrap_or(1.)}
fn parallel(a:V,z:V)->bool{a.cross(z).norm()<=1e-12}
fn outgoing_medium(scene:&Scene,hit:Hit,stack:&[(usize,usize)],w:usize)->Option<(Option<usize>,f64)>{
    let t=scene.triangles[hit.triangle];let m=&scene.materials[t.material];
    let next=if hit.front{Some(m.medium?)}else{if stack.last().map(|e|e.0)!=Some(t.object){return None}stack.iter().rev().nth(1).map(|e|e.1)};
    Some((next,next.map(|id|scene.media[id].eta[w]).unwrap_or(1.)))
}
fn append<T>(rows:&mut Vec<T>,row:T,reserved:&mut u64,b:&mut Budget)->Result<()>{
    if rows.len()==rows.capacity(){
        let bytes=std::mem::size_of::<T>()as u64;
        let next=reserved.checked_add(bytes).ok_or("E_LIMIT: actual planar optical path workspace")?;
        b.reserve(bytes)?;*reserved=next;rows.try_reserve_exact(1)?;
    }
    rows.push(row);Ok(())
}
/// Sum the exact lateral advances and derivative of a planar optical
/// connection. p=n*sin(theta) is conserved by Snell's law.
fn lateral(layers:&[Layer],p:f64)->Option<(f64,f64)>{
    let(mut x,mut derivative)=(0.,0.);
    for row in layers{
        let square=(row.eta-p)*(row.eta+p);
        if square<=0.{return None}
        let root=libm::sqrt(square);
        x+=row.depth*p/root;derivative+=row.depth*row.eta*row.eta/(square*root);
    }
    (x.is_finite()&&derivative.is_finite()&&derivative>0.).then_some((x,derivative))
}
fn solve(layers:&[Layer],distance:f64,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(f64,f64)>>{
    let minimum=layers.iter().map(|r|r.eta).fold(f64::INFINITY,f64::min);
    if !distance.is_finite()||distance<0.||!tolerance.is_finite()||tolerance<=0.||!minimum.is_finite()||minimum<=0.{return Ok(None)}
    if distance==0.{return Ok(lateral(layers,0.).map(|(_,d)|(0.,d)))}
    let(mut lo,mut hi)=(0.,minimum);
    loop{
        b.charge((layers.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual Snell connection solve")?,c)?;
        let p=lo+(hi-lo)*0.5;
        if p==lo||p==hi{return Ok(lateral(layers,p).filter(|(r,_)|(r-distance).abs()<=tolerance).map(|(_,d)|(p,d)))}
        let Some((r,d))=lateral(layers,p)else{hi=p;continue};
        if (r-distance).abs()<=tolerance{return Ok(Some((p,d)))}
        if r<distance{lo=p}else{hi=p}
    }
}
/// Differential emitter solid angle per perpendicular receiver area. The
/// refractive Jacobian already accounts for the optical-index dependence of
/// geometric spreading; applying camera-side eta^2 again would double count.
fn spreading(layers:&[Layer],p:f64,r:f64,derivative:f64)->Option<f64>{
    let receiver=layers.first()?.eta;let light=layers.last()?.eta;
    let c0=libm::sqrt((receiver-p)*(receiver+p))/receiver;
    let c1=libm::sqrt((light-p)*(light+p))/light;
    let geometry=if p==0.&&r==0.{1./(light*light*derivative*derivative)}
        else{p/(light*light*c1*c0*r*derivative)};
    (geometry.is_finite()&&geometry>0.).then_some(geometry)
}
pub(super) fn connect(scene:&Scene,origin:V,light:V,w:usize,initial:&[(usize,usize)],epsilon:f64,rng:&mut Rng,b:&mut Budget,c:&AtomicBool)->Result<Outcome>{
    let displacement=light.sub(origin);let length=displacement.norm();
    if !length.is_finite()||length<=epsilon{return Ok(Outcome::Unsupported)}
    let straight=displacement.scale(1./length);
    let mut reserved=0u64;
    let result=(||->Result<Outcome>{
        let mut stack=Vec::new();for &entry in initial{append(&mut stack,entry,&mut reserved,b)?;}
        let(mut layers,mut axis,mut previous,mut ray,mut remaining,mut refracted)=(Vec::<Layer>::new(),None::<V>,0.,Ray{origin,direction:straight},length,false);
        // The actual direct line supplies candidate interface order only.
        // All resulting bent segments are separately intersected below.
        loop{
            b.charge(64,c)?;
            let Some(hit)=scene.intersect(ray,remaining-epsilon*2.,epsilon,b,c)?else{break};
            let triangle=scene.triangles[hit.triangle];if scene.materials[triangle.material].kind!="dielectric"{return Ok(if layers.is_empty(){Outcome::Blocked}else{Outcome::Unsupported})}
            let surface=scene.surface(hit,w,b,c)?;
            let normal=hit.normal.scale(-1.);
            let n=*axis.get_or_insert(normal);
            if !parallel(n,normal)||n.dot(straight)<=0.{return Ok(Outcome::Unsupported)}
            let depth=hit.point.sub(origin).dot(n);if depth<=previous||depth>=displacement.dot(n){return Ok(Outcome::Unsupported)}
            let eta=layer_eta(scene,&stack,w);let medium=stack.last().map(|e|e.1);
            let Some((next,eta_next))=outgoing_medium(scene,hit,&stack,w)else{return Ok(Outcome::Unsupported)};
            if (hit.front&&surface.eta!=eta_next)||(!hit.front&&surface.eta!=eta){return Ok(Outcome::Unsupported)}
            if eta!=eta_next{
                if surface.roughness!=0.||!parallel(surface.normal,hit.normal)||surface.normal.dot(hit.normal)<=0.{return Ok(Outcome::Unsupported)}
                refracted=true;
            }
            append(&mut layers,Layer{depth:depth-previous,eta,medium,boundary:Some((triangle.object,triangle.material,hit.front))},&mut reserved,b)?;
            if hit.front{append(&mut stack,(triangle.object,next.ok_or("E_TYPE: actual planar dielectric medium")?),&mut reserved,b)?;}else{stack.pop();}
            previous=depth;let next_remaining=remaining-hit.distance;
            if !next_remaining.is_finite()||next_remaining>=remaining||next_remaining<=0.||hit.point.0==ray.origin.0{return Ok(Outcome::Unsupported)}
            remaining=next_remaining;ray.origin=hit.point;
        }
        if layers.is_empty(){return Ok(Outcome::Clear)}
        if !refracted{return Ok(Outcome::Unsupported)}
        let Some(axis)=axis else{return Ok(Outcome::Unsupported)};
        let axial=displacement.dot(axis);let lateral_vector=displacement.sub(axis.scale(axial));let r=lateral_vector.norm();
        if !axial.is_finite()||axial<=previous||!r.is_finite(){return Ok(Outcome::Unsupported)}
        append(&mut layers,Layer{depth:axial-previous,eta:layer_eta(scene,&stack,w),medium:stack.last().map(|e|e.1),boundary:None},&mut reserved,b)?;
        let tangent=if r>0.{lateral_vector.scale(1./r)}else{basis(axis)?.0};
        let tolerance=(epsilon*0.125).max(length*f64::EPSILON*16.);
        let Some((momentum,derivative))=solve(&layers,r,tolerance,b,c)?else{return Ok(Outcome::Unsupported)};
        let Some(geometry)=spreading(&layers,momentum,r,derivative)else{return Ok(Outcome::Unsupported)};
        // Validate the complete bent connection before stochastic attenuation.
        // This prevents unsupported speculative paths consuming optical samples.
        let mut verified=Vec::new();let mut at=origin;let mut first=None;
        let(mut interface_transmission,mut expected_depth)=(1.,0.);
        for (i,row) in layers.iter().enumerate(){
            b.charge(64,c)?;
            let sine=momentum/row.eta;let cosine=libm::sqrt((row.eta-momentum)*(row.eta+momentum))/row.eta;
            if !(0.0..=1.).contains(&sine)||cosine<=0.{return Ok(Outcome::Unsupported)}
            let direction=axis.scale(cosine).add(tangent.scale(sine)).unit()?;
            if first.is_none(){first=Some(direction)}
            let segment=row.depth/cosine;let ray=Ray{origin:at,direction};
            if !segment.is_finite()||segment<=epsilon{return Ok(Outcome::Unsupported)}
            expected_depth+=row.depth;
            let distance=if let Some((object,material,front))=row.boundary{
                let Some(hit)=scene.intersect(ray,segment+epsilon*4.,epsilon,b,c)?else{return Ok(Outcome::Unsupported)};
                let actual=scene.triangles[hit.triangle];
                if actual.object!=object||actual.material!=material||hit.front!=front||!parallel(hit.normal,axis)||
                    (hit.distance-segment).abs()>epsilon*4.||(hit.point.sub(origin).dot(axis)-expected_depth).abs()>epsilon*4.{return Ok(Outcome::Unsupported)}
                let surface=scene.surface(hit,w,b,c)?;let next=layers[i+1].eta;
                if (front&&surface.eta!=next)||(!front&&surface.eta!=row.eta){return Ok(Outcome::Unsupported)}
                if (row.eta!=next||surface.film.is_some())&&(surface.roughness!=0.||!parallel(surface.normal,hit.normal)||surface.normal.dot(hit.normal)<=0.){return Ok(Outcome::Unsupported)}
                // Fresnel power loss is reciprocal along the exact refracted
                // angles. The emitter-to-receiver geometric Jacobian handles
                // the index factors; do not multiply camera radiance eta^2.
                let f=if row.eta==next&&surface.film.is_none(){0.}else{material_fresnel(&surface,direction.dot(hit.normal),row.eta,next)?};
                interface_transmission*=surface.reflectance*(1.-f);
                at=hit.point;hit.distance
            }else{
                if at.add(direction.scale(segment)).sub(light).norm()>epsilon*4.||(scene.intersect(ray,segment-epsilon*2.,epsilon,b,c)?).is_some(){return Ok(Outcome::Unsupported)}
                segment
            };
            append(&mut verified,(ray,distance,row.medium),&mut reserved,b)?;
        }
        let mut transmission=interface_transmission;
        for (ray,distance,medium) in verified{transmission*=attenuation(scene,medium,ray,distance,w,rng,b,c)?;if transmission==0.{break}}
        if !transmission.is_finite()||transmission<0.{return Err("E_NUMERIC: actual planar optical transmission".into());}
        Ok(Outcome::Refracted(Connection{direction:first.ok_or("E_INVARIANT: actual planar connection direction")?,geometry,transmission}))
    })();b.release(reserved);result
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn planar_jacobian_reduces_to_inverse_square_and_snell_connection_is_conserved()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1000000);
        let homogeneous=[Layer{depth:3.,eta:1.,medium:None,boundary:None}];
        let (p,d)=solve(&homogeneous,4.,1e-13,&mut b,&c)?.unwrap();
        assert!((p-0.8).abs()<1e-12);assert!((spreading(&homogeneous,p,4.,d).unwrap()-1./25.).abs()<1e-12);
        let layers=[Layer{depth:1.,eta:1.,medium:None,boundary:None},Layer{depth:2.,eta:1.5,medium:None,boundary:None},Layer{depth:1.,eta:1.,medium:None,boundary:None}];
        let (p,d)=solve(&layers,2.,1e-13,&mut b,&c)?.unwrap();let (r,analytic)=lateral(&layers,p).unwrap();
        assert!((r-2.).abs()<1e-12);assert_eq!(analytic,d);
        let step=1e-6;let finite=(lateral(&layers,p+step).unwrap().0-lateral(&layers,p-step).unwrap().0)/(2.*step);
        assert!((finite-d).abs()<1e-8);assert!(spreading(&layers,p,r,d).unwrap()>0.);
        Ok(())
    }
}
