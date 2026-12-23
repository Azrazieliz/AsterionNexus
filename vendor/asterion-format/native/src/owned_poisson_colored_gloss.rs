//! Recover the standard dielectric RGB normal-incidence response and one
//! grazing weight from independently metered original light observations.
//! Known roughness/IOR are pinned. Each dominant Fresnel channel makes the
//! full colored energy-conserving response affine in just four parameters.
use super::{admits,fresnel_constant,profile,viable,Budget,Range,Result,Row};
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
pub(super) struct Policy{pub roughness:f64,pub ior:f64,min_strength:f64,max_width:f64}
impl Policy{
    pub(super) fn read(v:&serde_json::Value)->Result<Self>{
        if v.as_object().is_none_or(|m|m.len()!=4){return Err("E_AUTHORITY: signed known roughness, IOR and colored gloss identification widths".into());}
        let roughness=f64::from(super::positive(&v["knownRoughness"])? as f32);
        let ior=f64::from(super::positive(&v["knownDielectricIor"])? as f32);
        let min_strength=super::positive(&v["minimumSpecularStrength"])?;
        let max_width=super::positive(&v["maximumCompatibleFresnelCoefficientWidth"])?;
        if !(super::MIN_NATIVE_ROUGHNESS..=1.).contains(&roughness)||!ior.is_finite()||ior<=1.||min_strength>=1.||max_width>=0.5||max_width<1e-6{
            return Err("E_AUTHORITY: finite known editable dielectric factors and nondegenerate identifiability domain".into());
        }
        Ok(Self{roughness,ior,min_strength,max_width})
    }
}
type Domain=[Range;4];
#[derive(Clone,Copy)]
struct Equation{offset:Range,coeff:Domain,observed:Range,accepted:Range}
fn equation(row:&Row,k:usize,dominant:usize,roughness:f64)->Equation{
    let band=row.spectral[k];let zero=Range::exact(0.);
    let mut sum=Equation{offset:zero,coeff:[zero;4],observed:band.estimated,accepted:band.certified};
    for &light in &row.lights{
        let sh=profile(Range::exact(roughness),light);
        let normal=Range::exact(1.).sub(light.grazing);
        let gain=light.gain[k];
        sum.offset=sum.offset.add(gain.mul(band.diffuse));
        sum.coeff[k]=sum.coeff[k].add(gain.mul(sh.mul(normal)));
        sum.coeff[dominant]=sum.coeff[dominant].sub(gain.mul(band.diffuse.mul(normal)));
        sum.coeff[3]=sum.coeff[3].add(gain.mul(sh.sub(band.diffuse).mul(light.grazing)));
    }
    sum
}
fn evaluate(e:Equation,x:Domain)->Range{
    e.coeff.iter().zip(x).fold(e.offset,|sum,(a,b)|sum.add(a.mul(b)))
}
fn intersect(a:Range,b:Range)->Range{
    if !b.defined{a}else{Range::interval(a.low.max(b.low),a.high.min(b.high))}
}
fn order(x:&mut Domain,lo:usize,hi:usize)->bool{
    x[lo]=Range::interval(x[lo].low,x[lo].high.min(x[hi].high));
    x[hi]=Range::interval(x[hi].low.max(x[lo].low),x[hi].high);
    x[lo].defined&&x[hi].defined
}
fn contract(x:&mut Domain,system:&[Equation],dominant:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for _ in 0..3{
        b.charge(64,c)?;
        if !order(x,dominant,3)||!(0..3).filter(|k|*k!=dominant).all(|k|order(x,k,dominant)){return Ok(false);}
        for &e in system{
            b.charge(256,c)?;
            if !viable(evaluate(e,*x),e.observed){return Ok(false);}
            for k in 0..4{
                let coefficient=e.coeff[k];
                if !coefficient.defined||coefficient.low<=0.&&coefficient.high>=0.{continue;}
                let other=(0..4).filter(|i|*i!=k).fold(e.offset,|sum,i|sum.add(e.coeff[i].mul(x[i])));
                x[k]=intersect(x[k],e.observed.sub(other).div(coefficient));
                if !x[k].defined{return Ok(false);}
            }
        }
    }
    Ok(true)
}
#[derive(Clone,Copy)]
pub(super) struct ResultFit{
    pub strength:f64,pub color:[f64;3],pub enclosure:[[f64;2];4],pub boxes:usize,
}
fn emitted(candidate:[f64;4],policy:Policy)->Option<(f64,[f64;3],Domain)>{
    let strength=f64::from(candidate[3] as f32);
    if !(policy.min_strength..=1.).contains(&strength){return None;}
    let f0=fresnel_constant(policy.ior);
    let factor=(f0.low+f0.high)*0.5;
    if factor<=0.||!factor.is_finite(){return None;}
    let color=[0,1,2].map(|k|f64::from((candidate[k].clamp(0.,strength)/(factor*strength))as f32));
    if color.iter().any(|n|!n.is_finite()){return None;}
    let x=[0,1,2,3].map(|k|if k==3{Range::exact(strength)}else{
        let tint=f0.mul(Range::exact(color[k]));
        Range::interval(tint.low.min(1.),tint.high.min(1.)).mul(Range::exact(strength))
    });
    Some((strength,color,x))
}
fn predict(row:&Row,roughness:f64,x:Domain)->[Range;3]{
    let mut result=[Range::exact(0.);3];
    for &light in &row.lights{
        let normal=Range::exact(1.).sub(light.grazing);
        let fresnel=[0,1,2].map(|k|x[k].mul(normal).add(x[3].mul(light.grazing)));
        let top=Range::interval(fresnel.iter().map(|v|v.low).fold(0.,f64::max),fresnel.iter().map(|v|v.high).fold(0.,f64::max));
        let reflection=profile(Range::exact(roughness),light);
        for k in 0..3{
            let term=row.spectral[k].diffuse.mul(Range::exact(1.).sub(top)).add(reflection.mul(fresnel[k]));
            result[k]=result[k].add(light.gain[k].mul(term));
        }
    }
    result
}
pub(super) fn confirms(row:&Row,policy:Policy,result:ResultFit)->bool{
    let linear=fresnel_constant(policy.ior);
    let x=[0,1,2,3].map(|k|if k==3{Range::exact(result.strength)}else{
        let tint=linear.mul(Range::exact(result.color[k]));
        Range::interval(tint.low.min(1.),tint.high.min(1.)).mul(Range::exact(result.strength))
    });
    predict(row,policy.roughness,x).iter().zip(row.spectral).all(|(p,m)|admits(*p,m.certified))
}
pub(super) fn fit(rows:&[Row],policy:Policy,box_limit:usize,resolution:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<ResultFit>>{
    b.with_live_scope(|b|{
        let count=rows.len().checked_mul(3).ok_or("E_LIMIT: complete colored angular equation inventory")?;
        b.reserve(u64::try_from(count)?.checked_mul(std::mem::size_of::<Equation>() as u64).and_then(|n|n.checked_add(32<<10))
            .ok_or("E_LIMIT: original colored dielectric fit workspace")?)?;
        let mut system=Vec::new();system.try_reserve_exact(count)?;
        let mut boxes=0usize;let mut hull=[[f64::INFINITY,f64::NEG_INFINITY];4];let mut witness=None;let mut rank_deficient_possible=false;
        for dominant in 0..3{
            system.clear();
            for row in rows{row.charge(768,b,c)?;for k in 0..3{system.push(equation(row,k,dominant,policy.roughness));}}
            if system.iter().any(|e|e.coeff.iter().any(|v|!v.defined)){return Err("E_NUMERIC: unresolved calibrated colored optical equation".into());}
            let mut gram=[Range::exact(0.);16];
            for row in &system{
                b.charge(160,c)?;
                for i in 0..4{for j in 0..4{
                    let product=if i==j{row.coeff[i].square()}else{row.coeff[i].mul(row.coeff[j])};
                    gram[i*4+j]=gram[i*4+j].add(product);
                }}
            }
            let full_rank=crate::owned_mechanics::interval::positive_definite_enclosure(&mut gram,4,b,c)?;
            let mut initial=[Range::interval(0.,1.);4];initial[3].low=policy.min_strength;
            let mut stack=[initial;256];let mut len=1usize;
            while len>0{
                if boxes>=box_limit{return Err("E_RESOURCE_EXHAUSTED: calibrated colored dielectric enclosure search".into());}
                boxes+=1;len-=1;let mut x=stack[len];
                if !contract(&mut x,&system,dominant,b,c)?{continue;}
                let axis=(0..4).max_by(|&i,&j|(x[i].high-x[i].low).total_cmp(&(x[j].high-x[j].low))).unwrap_or(0);
                let width=x[axis].high-x[axis].low;
                if full_rank&&witness.is_none(){
                    let mut mid=x.map(|r|r.low+(r.high-r.low)*0.5);
                    for k in 0..3{mid[k]=mid[k].min(mid[dominant]).min(mid[3]);}
                    if let Some((strength,color,encoded))=emitted(mid,policy){
                        let mut passes=true;
                        for row in rows{
                            row.charge(320,b,c)?;
                            if !predict(row,policy.roughness,encoded).iter().zip(row.spectral).all(|(p,m)|admits(*p,m.certified)){
                                passes=false;break;
                            }
                        }
                        if passes{witness=Some((strength,color));}
                    }
                }
                // Stop at a conservative compatible enclosure, not a
                // fabricated covariance. Every undecided box contributes.
                let all=if width<=resolution.max(policy.max_width/16.){true}else{
                    b.charge(u64::try_from(system.len())?.checked_mul(64).ok_or("E_LIMIT: colored enclosure recheck work")?,c)?;
                    system.iter().all(|e|admits(evaluate(*e,x),e.accepted))
                };
                if all{
                    rank_deficient_possible|=!full_rank;
                    for k in 0..4{hull[k][0]=hull[k][0].min(x[k].low);hull[k][1]=hull[k][1].max(x[k].high);}
                }else{
                    if len+2>stack.len(){return Err("E_LIMIT: actual colored optical subdivision depth".into());}
                    let middle=x[axis].low+width*0.5;
                    let mut z=x;z[axis].low=middle;x[axis].high=middle;
                    stack[len]=z;stack[len+1]=x;len+=2;
                }
            }
        }
        if rank_deficient_possible||hull.iter().any(|[a,z]|!a.is_finite()||!z.is_finite()||z-a>policy.max_width){return Ok(None);}
        Ok(witness.map(|(strength,color)|ResultFit{strength,color,enclosure:hull,boxes}))
    })
}
