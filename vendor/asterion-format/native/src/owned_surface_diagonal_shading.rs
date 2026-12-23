//! Independently qualify actual spatially constant but temporally varying
//! shading fields on a relative-LBS diagonal. The shared directional map
//! is proved by the relative skin caller; here we certify its inputs.
use super::{coords,exact,finite,rows,Track,Vec3};
use crate::{native_geometry::exact_affine_enclosure,owned_inference::Budget,
    owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

const ZERO:Range=Range{low:0.,high:0.,defined:true};
type Vector=[Range;3];

fn value(bank:&Value,id:usize)->Result<&Value>{
    rows(bank)?.get(id).ok_or("E_BINDING: actual relative diagonal shading incidence".into())
}

struct Field{base:Vec3,deltas:Vec<Vec3>}
impl Field{
    fn read(part:&Value,targets:&[Value],quad:[usize;4],name:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let tangent=name=="tangents";
        if part[name].is_null(){
            if !tangent||targets.iter().any(|target|!target[name].is_null()){
                return Err("E_BINDING: actual relative diagonal shading needs its authored base attribute".into());
            }
            return Ok(None);
        }
        let row=value(&part[name],quad[0])?;
        let base=if tangent{
            let [x,y,z,sign]=coords(row)?;
            if sign.abs()!=1.{return Err("E_BINDING: exact relative diagonal tangent handedness".into());}
            [x,y,z]
        }else{coords(row)?};
        if base==[0.;3]{return Err("E_SCOPE: relative diagonal base shading direction vanishes".into());}
        for v in quad{
            b.charge(32,c)?;
            if value(&part[name],v)?!=row{return Err("E_SCOPE: relative diagonal shading needs a spatially constant base direction and handedness".into());}
        }
        b.reserve(u64::try_from(targets.len())?.checked_mul(24).ok_or("E_LIMIT: diagonal direction coefficients")?)?;
        let mut deltas=Vec::new();deltas.try_reserve_exact(targets.len())?;
        for target in targets{
            b.charge(24,c)?;
            if target[name].is_null(){deltas.push([0.;3]);continue;}
            let delta=coords(value(&target[name],quad[0])?)?;
            for v in quad{
                b.charge(32,c)?;
                if coords::<3>(value(&target[name],v)?)?!=delta{
                    return Err("E_SCOPE: relative diagonal needs spatially constant actual direction morph coefficients".into());
                }
            }
            deltas.push(delta);
        }
        Ok(Some(Self{base,deltas}))
    }

    fn dynamic(&self)->bool{self.deltas.iter().any(|delta|*delta!=[0.;3])}
    fn pose(&self,weights:Option<&[Value]>,rate:bool,scratch:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<Vector>{
        let base=if rate{[0.;3]}else{self.base};
        let Some(weights)=weights else{return Ok(base.map(Range::exact));};
        if weights.len()!=self.deltas.len(){return Err("E_BINDING: exact relative shading weight extent".into());}
        let (w,term)=scratch.split_at_mut(weights.len());
        for (z,w) in w.iter_mut().zip(weights){b.charge(8,c)?;*z=finite(w)?;}
        let mut result=[ZERO;3];
        for i in 0..3{
            for (term,delta) in term.iter_mut().zip(&self.deltas){b.charge(8,c)?;*term=delta[i];}
            let [lo,hi]=exact_affine_enclosure(w,term,base[i],b,c)?;
            result[i]=Range::interval(lo,hi);
        }
        Ok(result)
    }
}

fn nonzero(p:Vector)->Result<()>{
    if p.iter().any(|v|v.defined&&(v.low>0.||v.high<0.)){Ok(())}
    else{Err("E_UNIDENTIFIED: actual relative diagonal shading direction cancels or is unresolved".into())}
}

pub(super) fn certify(part:&Value,quad:[usize;4],targets:&[Value],default:Option<&Value>,track:Option<&Track<'_>>,authority:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.with_live_scope(|b|->Result<()>{
        let normal=Field::read(part,targets,quad,"normals",b,c)?.ok_or("E_INVARIANT: actual relative diagonal normals")?;
        let tangent=Field::read(part,targets,quad,"tangents",b,c)?;
        if !normal.dynamic()&&!tangent.as_ref().is_some_and(Field::dynamic){return Ok(());}
        if let Some(tangent)=&tangent{
            // Orthogonal input subspaces imply orthogonality also under the
            // A^-T normal/A tangent convention. Under the common A/A skin
            // convention they guarantee independence, even with shear.
            for n in std::iter::once(&normal.base).chain(&normal.deltas){
                for t in std::iter::once(&tangent.base).chain(&tangent.deltas){
                    b.charge(48,c)?;
                    if !exact(n,t,b,c)?{
                        return Err("E_UNIDENTIFIED: relative diagonal normal and tangent morph subspaces are not exactly orthogonal".into());
                    }
                }
            }
        }
        b.reserve(u64::try_from(targets.len())?.checked_mul(16).ok_or("E_LIMIT: relative shading controls")?)?;
        let mut scratch=vec![0.;targets.len()*2];
        for field in std::iter::once(&normal).chain(tangent.iter()){
            nonzero(field.pose(default.map(rows).transpose()?,false,&mut scratch,b,c)?)?;
            if !authority.is_null(){
                for row in rows(&authority["poses"])?{
                    nonzero(field.pose(Some(rows(&row["weights"])?),false,&mut scratch,b,c)?)?;
                }
            }
            let Some(track)=track else{continue;};
            let slot=track.value_slot();
            let mut first=field.pose(Some(track.sample(0,slot)?),false,&mut scratch,b,c)?;
            for k in 0..track.clock.len(){
                nonzero(first)?;
                if k+1==track.clock.len(){break;}
                let last=field.pose(Some(track.sample(k+1,slot)?),false,&mut scratch,b,c)?;
                if track.mode!="STEP"{
                    let degree=if track.mode=="LINEAR"{1}else{3};
                    let mut controls=[first,[ZERO;3],[ZERO;3],[ZERO;3]];controls[degree]=last;
                    if degree==3{
                        let width=track.time(k+1)?.sub(track.time(k)?).div(Range::exact(3.));
                        let a=field.pose(Some(track.sample(k,2)?),true,&mut scratch,b,c)?;
                        let z=field.pose(Some(track.sample(k+1,0)?),true,&mut scratch,b,c)?;
                        for i in 0..3{controls[1][i]=first[i].add(a[i].mul(width));controls[2][i]=last[i].sub(z[i].mul(width));}
                    }
                    super::super::morph_path::prove_direction(controls,degree,b,c)?;
                }
                first=last;
            }
        }
        Ok(())
    })
}
