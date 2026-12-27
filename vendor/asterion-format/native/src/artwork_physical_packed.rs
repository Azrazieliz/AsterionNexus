//! Physical scene fine detail transferred only through the acquired packed
//! residual head. No raw physical pixels are blended into Artwork output.
use super::{Budget,Result,Value,sample};
pub(super) const SCHEMA:&str="asterion.artwork-physical-packed-residual/1";
pub(super) struct Field{pub delta:Vec<[f64;4]>,pub observed:usize}
pub(super) fn field(residual:&Value,parent:&[u8],support:&[f32],channels:usize,w:usize,h:usize,window:[usize;2],canvas:[usize;2],subjects:&[[f64;4]],b:&mut Budget<'_>)->Result<Field>{
    field_mode(residual,parent,support,channels,w,h,window,canvas,subjects,false,b)
}
/// In the enrolled-input route the actual packed media reconstruction is
/// the target, not its residual relative to the reduced teacher input.
pub(super) fn reconstructed_field(media:&Value,parent:&[u8],support:&[f32],channels:usize,w:usize,h:usize,window:[usize;2],canvas:[usize;2],subjects:&[[f64;4]],b:&mut Budget<'_>)->Result<Field>{
    field_mode(media,parent,support,channels,w,h,window,canvas,subjects,true,b)
}
fn field_mode(residual:&Value,parent:&[u8],support:&[f32],channels:usize,w:usize,h:usize,window:[usize;2],canvas:[usize;2],subjects:&[[f64;4]],reconstructed:bool,b:&mut Budget<'_>)->Result<Field>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: actual packed physical field")?;
    if !matches!(channels,3|4)||residual["shape"]!=serde_json::json!([1,channels,h,w])||parent.len()!=n.checked_mul(4).ok_or("E_LIMIT: physical packed parent")?||support.len()!=n||canvas.contains(&0){
        return Err("E_SHAPE: actual packed physical residual and source support".into());
    }
    let values=residual["values"].as_array().filter(|v|n.checked_mul(channels)==Some(v.len())).ok_or("E_SHAPE: actual packed residual values")?;
    let mut valid=vec![false;n];let mut delta=vec![[0.;4];n];let mut observed=0;
    b.charge((n as u64).checked_mul(20+subjects.len()as u64*12).ok_or("E_LIMIT: physical packed support")?,0)?;
    for i in 0..n{
        let x=window[0]+i%w;let y=window[1]+i/w;let sx=(x as f64+0.5)/canvas[0]as f64;let sy=(y as f64+0.5)/canvas[1]as f64;
        let a=support[i]as f64;if !a.is_finite()||!(0.0..=1.).contains(&a){return Err("E_NUMERIC: actual physical packed confidence".into());}
        valid[i]=x<canvas[0]&&y<canvas[1]&&a>0.&&parent[i*4+3]>0&&
            !subjects.iter().any(|s|sx>=s[0]&&sx<s[2]&&sy>=s[1]&&sy<s[3]);
    }
    if w<5||h<5{return Ok(Field{delta,observed})}
    let kernel=[1.,4.,6.,4.,1.];
    for y in 2..h-2{b.check()?;b.charge((w as u64).checked_mul(1024).ok_or("E_LIMIT: packed physical residual stencil")?,0)?;
        for x in 2..w-2{let i=y*w+x;
            let mut confidence=1f64;let mut mass=0.;let(mut candidate,mut previous)=([0.;3],[0.;3]);let mut complete=true;
            for (dy,wy) in kernel.into_iter().enumerate(){for (dx,wx) in kernel.into_iter().enumerate(){
                let j=(y+dy-2)*w+x+dx-2;
                if !valid[j]{complete=false;break}
                confidence=confidence.min(support[j]as f64);
                let a=wx*wy*f64::from(parent[j*4+3])/255.;mass+=a;
                for k in 0..3{
                    // Signed acquired residual, relative to its own trained
                    // coarse source, not the physical source raster values.
                    let v=sample(&values[k*n+j])?;candidate[k]+=a*(if reconstructed{v.clamp(-1.,1.)+1.}else{v})*127.5;
                    previous[k]+=a*f64::from(parent[j*4+k]);
                }
            }if !complete{break}}
            if !complete||mass<=0.{continue}
            for k in 0..3{
                let value=sample(&values[k*n+i])?;let target=(if reconstructed{value.clamp(-1.,1.)+1.}else{value})*127.5-candidate[k]/mass;
                let old=f64::from(parent[i*4+k])-previous[k]/mass;
                let difference=target-old;if !difference.is_finite(){return Err("E_NUMERIC: actual packed physical residual detail".into());}delta[i][k]=difference;
            }
            delta[i][3]=confidence;observed+=1;
        }
    }
    Ok(Field{delta,observed})
}
pub(super) fn blend(flow:[f64;3],target:[f64;4],luminance_only:bool)->[f64;3]{
    let confidence=target[3];
    if luminance_only{
        let luma=[0.2126,0.7152,0.0722];
        let difference=(0..3).map(|k|luma[k]*(target[k]-flow[k])).sum::<f64>()*confidence;
        flow.map(|v|v+difference)
    }else{std::array::from_fn(|k|flow[k]+confidence*(target[k]-flow[k]))}
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_packed_residual_impulse_reaches_only_visible_material_stencil()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:1_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let(w,h)=(9,9);let n=w*h;let i=4*w+4;
        let mut values=vec![0.;3*n];values[i]=0.4;
        let residual=serde_json::json!({"shape":[1,3,h,w],"values":values});
        let parent=vec![255u8;n*4];let mut support=vec![1f32;n];
        let actual=field(&residual,&parent,&support,3,w,h,[0,0],[w,h],&[],&mut b)?;
        assert!((actual.delta[i][0]-0.4*127.5*(1.-36./256.)).abs()<1e-12);
        assert_eq!(actual.delta[i][3],1.);
        let protected=field(&residual,&parent,&support,3,w,h,[0,0],[w,h],&[[0.4,0.4,0.6,0.6]],&mut b)?;
        assert_eq!(protected.delta[i][3],0.);
        support[i+1]=0.;let uncertain=field(&residual,&parent,&support,3,w,h,[0,0],[w,h],&[],&mut b)?;
        assert_eq!(uncertain.delta[i][3],0.);assert_eq!(actual.delta[0][3],0.);Ok(())
    }
    #[test]fn actual_reconstructed_structure_remains_even_with_zero_learned_residual()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:1_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let(w,h)=(9,9);let n=w*h;let i=4*w+4;
        let mut values=vec![-1.;3*n];values[i]=1.;
        let image=serde_json::json!({"shape":[1,3,h,w],"values":values});
        let zero=serde_json::json!({"shape":[1,3,h,w],"values":vec![0.;3*n]});
        let parent=vec![255;n*4];let support=vec![1.;n];
        let reconstructed=reconstructed_field(&image,&parent,&support,3,w,h,[0,0],[w,h],&[],&mut b)?;
        let residual_only=field(&zero,&parent,&support,3,w,h,[0,0],[w,h],&[],&mut b)?;
        assert!((reconstructed.delta[i][0]-255.*(1.-36./256.)).abs()<1e-10);
        assert_eq!(residual_only.delta[i][0],0.);assert_eq!(reconstructed.delta[i][3],1.);
        Ok(())
    }
    #[test]fn physical_packed_prediction_preserves_style_chroma_and_uses_actual_confidence(){
        let flow=[1.,3.,5.];let target=[9.,7.,3.,0.25];
        let result=blend(flow,target,true);
        assert!((result[1]-result[0]-(flow[1]-flow[0])).abs()<1e-12);
        assert!((result[2]-result[1]-(flow[2]-flow[1])).abs()<1e-12);
        assert_eq!(blend(flow,target,false),[3.,4.,4.5]);
    }
}
