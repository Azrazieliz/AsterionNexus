//! Exact source-derived local structure teacher, never a semantic label.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};

pub(crate) fn port(f:usize)->String{format!("packed_texture_structure_{f}")}

/// Match the signed tensor graph's ordered f64 arithmetic with f32 storage
/// at every edge. Every target requires the four actually observed corners.
pub(crate) fn targets(media:&Tensor,mask:&[f32],f:usize,b:&mut Budget<'_>)->Result<(Tensor,Tensor)>{
    let [1,c,h,w]=media.shape.as_slice()else{return Err("E_SHAPE: Artwork structure source".into())};
    let(c,h,w)=(*c,*h,*w);
    if !matches!(c,3|4)||f<2||f>h.min(w)||media.values.len()!=mask.len(){return Err("E_SHAPE: actual Artwork structure cells".into());}
    let(hh,ww)=(h/f,w/f);let plane=hh*ww;
    let shape=vec![1,4*c,hh,ww];
    let elements=4*c*plane;
    if (elements as u64).checked_mul(8).is_none_or(|bytes|bytes>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual Artwork structure targets".into());}
    b.charge((elements as u64).checked_mul(16).ok_or("E_LIMIT: actual Artwork structure work")?,0)?;
    let mut values=vec![0.0;elements];let mut weights=vec![0.0;elements];
    let sub=|a:f32,z:f32|(f64::from(a)-f64::from(z))as f32;
    let add=|a:f32,z:f32|(f64::from(a)+f64::from(z))as f32;
    let mul=|a:f32,z:f32|(f64::from(a)*f64::from(z))as f32;
    for k in 0..c{for y in 0..hh{b.check()?;for x in 0..ww{
        let at=(k*h+y*f)*w+x*f;let indices=[at,at+f-1,at+(f-1)*w,at+(f-1)*(w+1)];
        let[a,z,u,v]=indices.map(|i|media.values[i]);let valid=indices.into_iter().map(|i|mask[i]).fold(1.,f32::min);
        let dx=mul(add(sub(z,a),sub(v,u)),0.5);let dy=mul(add(sub(u,a),sub(v,z)),0.5);
        let twist=mul(sub(sub(v,u),sub(z,a)),0.5);
        for (i,value) in [mul(dx,dx),mul(dy,dy),mul(dx,dy),mul(twist,twist)].into_iter().enumerate(){
            let dest=(i*c+k)*plane+y*ww+x;values[dest]=value;weights[dest]=valid;
        }
    }}}
    Ok((Tensor::new(shape.clone(),values)?,Tensor::new(shape,weights)?))
}

/// Admit exactly the parameter-free training suffix. Production extraction
/// ends at the earlier residual output and cannot include these teacher nodes.
pub(crate) fn verify_suffix(profile:&Value,g:&Value,residual_end:usize,b:&mut Budget<'_>)->Result<()>{
    let packing=&profile["artworkDetailPacking"];
    let rows=g["nodes"].as_array().ok_or("E_MODEL: Artwork local structure graph")?;
    let Some(weight)=packing.get("structureWeight")else{
        if residual_end!=rows.len(){return Err("E_MODEL: detached packed Artwork residual output".into());}return Ok(())
    };
    if weight.as_f64().is_none_or(|v|!v.is_finite()||v<=0.){return Err("E_MODEL: positive actual Artwork structure objective".into());}
    let raster=g["outputs"]["packed_texture_reconstruction"].as_str().ok_or("E_MODEL: Artwork local structure origin")?.to_owned();
    let shape=g["inputs"]["texture_source"]["shape"].as_array().filter(|v|v.len()==4&&v[0]==1).ok_or("E_MODEL: Artwork local structure extent")?;
    let(c,h,w)=(shape[1].as_u64().unwrap_or(0),shape[2].as_u64().unwrap_or(0),shape[3].as_u64().unwrap_or(0));
    if c==0||h==0||w==0{return Err("E_MODEL: Artwork local structure extent".into());}
    let mut pos=residual_end;
    let mut node=|op:&str,inputs:Vec<String>,shape:Value,attrs:Value,b:&mut Budget<'_>|->Result<String>{
        b.branch()?;let id=format!("value/{pos:08}");
        let expected=json!({"id":id,"op":op,"inputs":inputs,"shape":shape,"attrs":attrs});
        if rows.get(pos)!=Some(&expected){return Err("E_MODEL: exact source-derived Artwork structure teacher correspondence".into());}
        pos+=1;Ok(id)
    };
    let levels=packing["levels"].as_array().ok_or("E_MODEL: Artwork local structure levels")?;
    for level in levels{
        let f=level["factor"].as_u64().filter(|v|*v>=2&&*v<=h.min(w)).ok_or("E_MODEL: Artwork local structure scale")?;
        let(hh,ww)=(h/f,w/f);let crop=json!([1,c,hh*f,ww*f]);let grid=json!([1,c,hh,f,ww,f]);
        let x=node("slice",vec![raster.clone()],crop.clone(),json!({"shape":crop,"start":[0,0,0,0]}),b)?;
        let x=node("reshape",vec![x],grid.clone(),json!({"shape":grid}),b)?;
        let x=node("transpose",vec![x],json!([1,c,hh,ww,f,f]),json!({"permutation":[0,1,2,4,3,5]}),b)?;
        let small=json!([1,c,hh,ww]);let slice=json!([1,c,hh,ww,1,1]);
        let mut pick=|y:u64,z:u64,b:&mut Budget<'_>|->Result<String>{
            let v=node("slice",vec![x.clone()],slice.clone(),json!({"shape":slice,"start":[0,0,0,0,y,z]}),b)?;
            node("reshape",vec![v],small.clone(),json!({"shape":small}),b)
        };
        let(a,z,u,v)=(pick(0,0,b)?,pick(0,f-1,b)?,pick(f-1,0,b)?,pick(f-1,f-1,b)?);
        // Same edge order as the independently authored Python teacher.
        let mut binary=|op:&str,a:&String,z:&String,b:&mut Budget<'_>|node(op,vec![a.clone(),z.clone()],small.clone(),json!({}),b);
        let r1=binary("sub",&z,&a,b)?;let r2=binary("sub",&v,&u,b)?;let r3=binary("add",&r1,&r2,b)?;
        let dx=node("mul",vec![r3],small.clone(),json!({"scalar":0.5}),b)?;
        let mut binary=|op:&str,a:&String,z:&String,b:&mut Budget<'_>|node(op,vec![a.clone(),z.clone()],small.clone(),json!({}),b);
        let r1=binary("sub",&u,&a,b)?;let r2=binary("sub",&v,&z,b)?;let r3=binary("add",&r1,&r2,b)?;
        let dy=node("mul",vec![r3],small.clone(),json!({"scalar":0.5}),b)?;
        let mut binary=|op:&str,a:&String,z:&String,b:&mut Budget<'_>|node(op,vec![a.clone(),z.clone()],small.clone(),json!({}),b);
        let r1=binary("sub",&v,&u,b)?;let r2=binary("sub",&z,&a,b)?;let r3=binary("sub",&r1,&r2,b)?;
        let twist=node("mul",vec![r3],small.clone(),json!({"scalar":0.5}),b)?;
        let mut binary=|op:&str,a:&String,z:&String,b:&mut Budget<'_>|node(op,vec![a.clone(),z.clone()],small.clone(),json!({}),b);
        let feats=vec![binary("mul",&dx,&dx,b)?,binary("mul",&dy,&dy,b)?,binary("mul",&dx,&dy,b)?,binary("mul",&twist,&twist,b)?];
        let out=node("concat",feats,json!([1,4*c,hh,ww]),json!({"axis":1}),b)?;
        if g["outputs"][port(f as usize)]!=out{return Err("E_MODEL: actual Artwork structure teacher output".into());}
    }
    if pos!=rows.len(){return Err("E_MODEL: detached Artwork structure suffix".into());}
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn exact_source_patch_targets_distinguish_cross_orientation_and_exclude_missing_support()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,3,7,9];let mut positive=vec![0.;189];let mut negative=positive.clone();
        for k in 0..3{for y in 0..7{for x in 0..9{let at=(k*7+y)*9+x;positive[at]=(x+y)as f32/16.;negative[at]=(x as f32-y as f32)/16.;}}}
        let mut mask=vec![1.;189];mask[0]=0.;
        let positive=Tensor::new(shape.clone(),positive)?;let negative=Tensor::new(shape,negative)?;
        for f in [2,4]{
            let(p,valid)=targets(&positive,&mask,f,&mut b)?;let(n,_)=targets(&negative,&mask,f,&mut b)?;
            let plane=p.shape[2]*p.shape[3];
            assert_eq!(p.values[..6*plane],n.values[..6*plane]);
            assert!(p.values[6*plane..9*plane].iter().all(|v|*v>0.));assert!(n.values[6*plane..9*plane].iter().all(|v|*v<0.));
            for group in 0..4{assert_eq!(valid.values[group*3*plane],0.);}
            assert_eq!(valid.values.iter().filter(|v|**v==0.).count(),4);
        }
        Ok(())
    }
}
