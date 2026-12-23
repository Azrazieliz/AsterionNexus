//! Learn an orientation-preserving change of proportions in the supplied
//! XYZ frame. Only corresponding vertices contribute. Never interpret a
//! perspective drawing as a metric shape, or infer missing surfaces.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::collections::BTreeSet;

type Point=[f64;3];
#[path="knowledge_shape_pair.rs"]mod shapes;
#[path="knowledge_shape_taper.rs"]mod taper;
pub(crate) use shapes::preserve as preserve_comparison;
pub(crate) use shapes::Mesh as MotionMesh;
// A centered quadratic with linear tails has derivative bounded by
// four in standard-deviation units. Bound its coefficient against the
// linear term so coordinates remain strictly ordered on each axis.
fn basis(u:f64)->f64{
    if u.abs()<2.{u*u}else{4.*u.abs()-4.}
}
#[derive(Default)]
struct Pair{xx:Point,xy:Point,yy:Point,xq:Point,qq:Point,qy:Point,link:[[taper::Product;3];3]}
impl Pair{
    fn curved(&self,k:usize,g:f64,q:f64)->f64{
        ((self.xx[k]*g*g+self.qq[k]*q*q+2.*self.xq[k]*g*q-2.*self.xy[k]*g-
            2.*self.qy[k]*q+self.yy[k])/self.yy[k]).max(0.)
    }
    fn fit(&self,k:usize)->Option<(f64,f64)>{
        let d=self.xx[k]*self.qq[k]-self.xq[k]*self.xq[k];
        if d<=self.xx[k]*self.xx[k]*1e-5{return None}
        let g=(self.xy[k]*self.qq[k]-self.qy[k]*self.xq[k])/d;
        let q=(self.qy[k]*self.xx[k]-self.xy[k]*self.xq[k])/d;
        ((0.25..=4.).contains(&g)&&q.abs()<=0.12*g).then_some((g,q))
    }
    fn residual(&self,gain:Point)->Point{
        std::array::from_fn(|c|((self.xx[c]*gain[c]*gain[c]-2.*self.xy[c]*gain[c]+self.yy[c])/self.yy[c]).max(0.))
    }
}
pub(crate) fn discover(raw:&Value,selector:&Value,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let rows=raw.as_array().ok_or("E_TYPE: ordered corresponding OBJ pairs")?;
    let selected=shapes::selector(rows,selector)?;
    // Median estimation, two centered hashes per pair, and the exact row
    // inventory coexist. No resident position or face vector per pair.
    let n=rows.len()as u64;
    let bytes=n.checked_mul(2048).filter(|v|*v<=b.limits.memory_bytes/32)
        .ok_or("E_RESOURCE_EXHAUSTED: geometry evidence frontier")?;
    b.charge(bytes.checked_mul(u64::from(usize::BITS-rows.len().leading_zeros()))
        .ok_or("E_LIMIT: geometry rank work")?,0)?;
    let mut seen=BTreeSet::new();let mut pairs=Vec::new();
    let mut comparison=None;
    let mut fit_positions=0u64;let mut selection_positions=0;
    for (ordinal,pair) in rows.chunks_exact(2).enumerate(){
        b.check()?;
        let a=shapes::Mesh::read(&pair[0],b)?;
        let z=shapes::Mesh::read(&pair[1],b)?;
        a.correspond(&z,b)?;
        let mut p=Pair::default();
        let mut first=Sha256::new();let mut second=Sha256::new();
        for (i,(x,y)) in a.vertices().zip(z.vertices()).enumerate(){
            if i%256==0{b.check()?;}
            let x=x?;let y=y?;
            for k in 0..3{
                first.update(if x[k]==0.{0f64.to_le_bytes()}else{x[k].to_le_bytes()});
                second.update(if y[k]==0.{0f64.to_le_bytes()}else{y[k].to_le_bytes()});
                p.xx[k]+=x[k]*x[k];p.xy[k]+=x[k]*y[k];p.yy[k]+=y[k]*y[k];
            }
        }
        if p.xx.iter().chain(&p.yy).any(|&v|v<=1e-12)||p.xy.iter().any(|&v|v<=0.){
            return Err("E_FRAME: aligned non-flat meshes with positive axis correspondence required".into())
        }
        if !seen.insert(first.finalize())||!seen.insert(second.finalize()){
            return Err("E_EVIDENCE: repeated centered geometry".into())
        }
        let n=a.count as f64;
        b.charge((a.count as u64).checked_mul(256).ok_or("E_LIMIT: geometry statistics work")?,0)?;
        let sigma:Point=std::array::from_fn(|k|libm::sqrt(p.xx[k]/n));
        let mut mean=[0.;3];let mut cross=[[0.;3];3];
        for (i,x) in a.vertices().enumerate(){
            if i%256==0{b.check()?;}
            let x=x?;
            for k in 0..3{
                mean[k]+=basis(x[k]/sigma[k]);
                for axis in 0..3{if k!=axis{cross[k][axis]+=taper::basis(x[k],x[axis],sigma[axis]);}}
            }
        }
        for v in &mut mean{*v/=n;}
        for v in cross.iter_mut().flatten(){*v/=n;}
        for (i,(x,y)) in a.vertices().zip(z.vertices()).enumerate(){
            if i%256==0{b.check()?;}
            let x=x?;let y=y?;
            for k in 0..3{
                let q=sigma[k]*(basis(x[k]/sigma[k])-mean[k]);
                p.xq[k]+=x[k]*q;p.qq[k]+=q*q;p.qy[k]+=q*y[k];
                for axis in 0..3{
                    if axis==k{continue}
                    let t=taper::basis(x[k],x[axis],sigma[axis])-cross[k][axis];
                    p.link[k][axis].update(t,x[k],q,y[k]);
                }
            }
        }
        if ordinal==selected{
            comparison=Some(p);selection_positions=a.count;
        }else{
            fit_positions=fit_positions.checked_add(a.count as u64).ok_or("E_LIMIT: fit positions")?;
            pairs.push(p);
        }
    }
    let selection=comparison.ok_or("E_INCOMPLETE: comparison mesh")?;
    let mut axis=[1.;3];
    for k in 0..3{
        let mut estimates=pairs.iter().map(|p|p.xy[k]/p.xx[k]).collect::<Vec<_>>();
        estimates.sort_by(f64::total_cmp);
        let s=0.5*(estimates[estimates.len()/2]+estimates[(estimates.len()-1)/2]);
        if (0.25..=4.).contains(&s)&&estimates.iter().all(|v|(v-1.)*(s-1.)>0.){
            axis[k]=s;
        }
    }
    let uniform=[(axis.iter().sum::<f64>())/3.;3];
    let variants=[[1.;3],uniform,axis];
    let errors=variants.map(|g|selection.residual(g));
    let total=|v:Point|v.iter().sum::<f64>();
    let mut best=0;
    for i in 1..3{
        if total(errors[i])+1e-10>=total(errors[best])||(0..3).any(|c|errors[i][c]>errors[0][c]+1e-10){continue}
        if pairs.iter().all(|p|total(p.residual(variants[i]))<total(p.residual(variants[0]))){best=i;}
    }
    let mut gain=variants[best];let mut bend=[0.;3];let mut final_error=errors[best];
    // Estimate a robust coefficient pair without the comparison mesh.
    // Require improvement on every training work and the untouched pair,
    // separately for each axis. A single dissenting pair leaves it linear.
    for k in 0..3{
        let Some(fits)=pairs.iter().map(|p|p.fit(k)).collect::<Option<Vec<_>>>()else{continue};
        let median=|mut v:Vec<f64>|{
            v.sort_by(f64::total_cmp);(v[v.len()/2]+v[(v.len()-1)/2])*0.5
        };
        let g=median(fits.iter().map(|v|v.0).collect());
        let q=median(fits.iter().map(|v|v.1).collect());
        if q.abs()>0.12*g||fits.iter().any(|v|v.1*q<=0.){continue}
        let supported=|p:&Pair|{
            let old=p.curved(k,gain[k],0.).min(p.curved(k,1.,0.));
            p.curved(k,g,q)+1e-9<0.92*old
        };
        if pairs.iter().all(supported)&&supported(&selection){
            gain[k]=g;bend[k]=q;final_error[k]=selection.curved(k,g,q);
        }
    }
    let curved=bend.iter().any(|v|*v!=0.);
    let uncoupled=final_error;
    let control=taper::select(&pairs,&selection,gain,bend,&mut final_error,b)?;
    if best==0&&!curved&&!control.active(){return Err("E_INCONCLUSIVE: no consistent 3D correction improved the comparison geometry".into())}
    let mut law=json!({"schema":"asterion.centered-proportions/1","scale":gain,"frame":"aligned-xyz"});
    if curved{
        law["schema"]=json!("asterion.centered-proportions/2");law["bend"]=json!(bend);
    }
    if control.active(){
        law["schema"]=json!("asterion.centered-proportions/3");
        law["bend"]=json!(bend);law["driver"]=json!(control.driver);law["taper"]=json!(control.slope);
    }
    let mut report=json!({"scale":gain,"bend":bend,"linearSelection":best,
        "relativeSquaredErrors":[errors[0],errors[1],errors[2],uncoupled],"selected":if curved{3}else{best},
        "pairCount":rows.len()/2,"fitPairs":pairs.len(),"fitPositions":fit_positions,
        "selectorOrdinal":selected+1,"selectorSources":shapes::sources(rows,selected),
        "selectorPositions":selection_positions,"independentQualification":false,"unresolved":["anatomical correspondence","articulation limits","material response"]});
    if control.active(){
        report["relativeSquaredErrors"].as_array_mut().ok_or("E_INTEGRITY: proportion comparison")?.push(json!(final_error));
        report["selected"]=json!(4);report["driver"]=json!(control.driver);report["taper"]=json!(control.slope);
    }
    Ok((law,report))
}

// Apply one common transform to both rest vertices and joint centers.
// Downstream ownership, incidence, skin weights and inverse bind matrices
// are resolved by the original E03 controller in the transformed frame.
pub(crate) fn apply(mut proposal:Value,models:&Value,op:&Value,b:&mut Budget<'_>)->Result<Value>{
    if models.is_null(){return Ok(proposal)}
    let ops=models.as_array().filter(|r|r.len()<=3).ok_or("E_TYPE: surface Knowledge")?;
    let mut applied=false;
    for row in ops{
        let Some(law)=row.get("proportions")else{continue};
        let bend:Point=match law["schema"].as_str(){
            Some("asterion.centered-proportions/1") if law.get("bend").is_none()=>[0.;3],
            Some("asterion.centered-proportions/2"|"asterion.centered-proportions/3")=>serde_json::from_value(law["bend"].clone())?,
            _=>return Err("E_TYPE: unknown surface deformation".into())
        };
        if applied||row["model"]["kind"]!="Affine"||law["frame"]!="aligned-xyz"{
            return Err("E_FRAME: incompatible surface procedure".into())
        }
        let control=taper::Control::read(law)?;
        let driver=control.driver;
        applied=true;
        let strength=row["strength"].as_f64().filter(|v|(0.0..=1.).contains(v)).ok_or("E_RANGE: proportion strength")?;
        let scales=law["scale"].as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: XYZ factors")?;
        let mut factors=[1.;3];let mut center=[0.;3];
        for i in 0..3{
            let g=scales[i].as_f64().filter(|v|(0.25..=4.).contains(v)).ok_or("E_RANGE: positive bounded axis factor")?;
            if !bend[i].is_finite()||bend[i].abs()>0.12*g{return Err("E_RANGE: non-monotone rest deformation".into())}
            factors[i]+=strength*(g-1.);
        }
        // The acquired tensor is token-padded. Padding never contributes to
        // the pivot or deformation and retains its exact original values.
        let mut sigma=[0f64;3];let mut offset=[0f64;3];let mut interaction=[0.;3];
        for (name,width,slot) in [("coordinates",3,"vertices"),("joint",16,"joints")]{
            let count=op[slot].as_u64().filter(|n|(2..=64).contains(n)).ok_or("E_SHAPE: active E03 rows")? as usize;
            let values=proposal[name]["values"].as_array_mut().filter(|a|a.len()%width==0)
                .and_then(|a|a.get_mut(..count*width)).ok_or("E_SHAPE: E03 rest positions")?;
            b.charge(values.len() as u64*192,0)?;
            if name=="coordinates"{
                for v in values.chunks_exact(width){
                    for i in 0..3{center[i]+=v[i].as_f64().ok_or("E_TYPE: vertex")?/(values.len()/width) as f64;}
                }
                for v in values.chunks_exact(width){
                    for i in 0..3{
                        sigma[i]+=(v[i].as_f64().ok_or("E_TYPE: vertex")?-center[i]).powi(2)/count as f64;
                    }
                }
                for i in 0..3{sigma[i]=libm::sqrt(sigma[i]);}
                if control.active()&&sigma[driver]<=1e-10{
                    return Err("E_FRAME: cannot apply the learned taper to a flat driving axis".into())
                }
                for v in values.chunks_exact(width){
                    let d=v[driver].as_f64().ok_or("E_TYPE: rest driver")?-center[driver];
                    for i in 0..3{
                        if control.slope[i]!=0.{
                            let x=v[i].as_f64().ok_or("E_TYPE: rest coordinate")?-center[i];
                            interaction[i]+=taper::basis(x,d,sigma[driver])/count as f64;
                        }
                        if sigma[i]>1e-10{
                            let x=v[i].as_f64().ok_or("E_TYPE: vertex")?;
                            offset[i]+=basis((x-center[i])/sigma[i])/count as f64;
                        }
                    }
                }
            }
            for v in values.chunks_exact_mut(width){
                // Sample the unmodified driver once, even when it is the
                // first component and itself has a scale or bend.
                let d=v[driver].as_f64().ok_or("E_TYPE: rest driver")?-center[driver];
                for i in 0..3{
                    let x=v[i].as_f64().ok_or("E_TYPE: rest position")?;
                    let q=if sigma[i]>1e-10{
                        sigma[i]*(basis((x-center[i])/sigma[i])-offset[i])
                    }else{0.};
                    let mut transformed=center[i]+factors[i]*(x-center[i])+strength*bend[i]*q;
                    if control.slope[i]!=0.{
                        transformed+=strength*control.project(i,x-center[i],d,sigma[driver],interaction[i]);
                    }
                    let y=transformed as f32;
                    if !y.is_finite(){return Err("E_NUMERIC: deformed position".into())}
                    v[i]=json!(y);
                }
            }
        }
    }
    Ok(proposal)
}
