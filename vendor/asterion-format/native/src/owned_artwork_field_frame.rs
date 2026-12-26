//! Coordinate-aligned wider source conditioning for the actual learned image field.
//! Exterior state is a deterministic parent-conditioned bridge, not an observed
//! local integration trajectory. Only the overlapping velocity returns to it.
use super::{Budget,Tensor};
use crate::Result;
use serde_json::Value;
use sha2::{Digest,Sha256};
use std::sync::atomic::AtomicBool;

#[derive(Clone,Debug)]
pub(crate) struct ArtworkFieldFrame {
    // Local aperture in the normalized wider frame; visible local extent may
    // exclude padded pixels beyond the requested raster.
    rect:[f64;4], visible:[f64;2], noise_frame:[f64;4], seed:[u8;32],
}
impl ArtworkFieldFrame {
    pub(crate) fn parse(raw:&Value)->Result<Self>{
        if raw["schema"]!="asterion.artwork-field-frame/1"{return Err("E_TYPE: wider Artwork field frame".into());}
        let values=|key:&str,n:usize|->Result<Vec<f64>>{raw[key].as_array().filter(|v|v.len()==n).ok_or("E_SHAPE: wider Artwork field frame")?.iter().map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or_else(||"E_NUMERIC: wider Artwork field frame".into())).collect()};
        let rect:[f64;4]=values("local",4)?.try_into().map_err(|_|"E_SHAPE: wider Artwork local aperture")?;
        let visible:[f64;2]=values("visible",2)?.try_into().map_err(|_|"E_SHAPE: wider Artwork visible aperture")?;
        let noise_frame:[f64;4]=values("noiseFrame",4)?.try_into().map_err(|_|"E_SHAPE: wider Artwork global noise frame")?;
        if noise_frame[0]<0.||noise_frame[1]<0.||noise_frame[2]<=0.||noise_frame[3]<=0.||
            ![noise_frame[0]+noise_frame[2],noise_frame[1]+noise_frame[3]].iter().all(|v|v.is_finite()&&*v<(i64::MAX-2)as f64){return Err("E_NUMERIC: wider Artwork global noise coordinate".into());}
        if rect[0]< -1e-8||rect[1]< -1e-8||rect[2]<=0.||rect[3]<=0.||!rect[2].recip().is_finite()||!rect[3].recip().is_finite()||visible.iter().any(|v|*v<=0.||*v>1.)||
            rect[0]+rect[2]*visible[0]>1.+1e-8||rect[1]+rect[3]*visible[1]>1.+1e-8{return Err("E_SCOPE: wider Artwork field must cover the visible local aperture".into());}
        let hex=raw["seed"].as_str().filter(|s|s.is_ascii()&&s.len()==64).ok_or("E_TYPE: wider Artwork frame seed")?;
        let mut seed=[0u8;32];for (i,pair)in hex.as_bytes().chunks_exact(2).enumerate(){seed[i]=u8::from_str_radix(std::str::from_utf8(pair)?,16)?;}
        Ok(Self{rect,visible,noise_frame,seed})
    }
    fn identity(&self)->bool{self.rect==[0.,0.,1.,1.]&&self.visible==[1.,1.]}
    fn gaussian(&self,c:usize,x:u64,y:u64)->f64{
        let mut hash=Sha256::new();hash.update(b"asterion.artwork-wider-field-bridge/1");hash.update(self.seed);
        for v in [c as u64,x,y]{hash.update(v.to_le_bytes());}
        let h=hash.finalize();let unit=|i:usize|(u32::from_le_bytes(h[i..i+4].try_into().unwrap())as f64+0.5)/4294967296.;
        libm::sqrt(-2.*libm::log(unit(0)))*libm::cos(std::f64::consts::TAU*unit(4))
    }
    fn noise(&self,c:usize,x:usize,y:usize,h:usize,w:usize)->f32{
        let [left,top,span_w,span_h]=self.noise_frame;
        let u=(left+(x as f64+0.5)*span_w/w as f64-0.5).max(0.);
        let v=(top+(y as f64+0.5)*span_h/h as f64-0.5).max(0.);
        let (ix,iy)=(u.floor()as u64,v.floor()as u64);let (dx,dy)=(u-ix as f64,v-iy as f64);
        let mut sum=0.;let mut mass=0.;
        for (x,a)in [(ix,1.-dx),(ix+1,dx)]{for (y,z)in [(iy,1.-dy),(iy+1,dy)]{let weight=a*z;if weight>0.{sum+=weight*self.gaussian(c,x,y);mass+=weight*weight;}}}
        (sum/libm::sqrt(mass))as f32
    }
    fn dimensions(t:&Tensor)->Result<(usize,usize,usize)>{
        if t.shape.len()!=4||t.shape[0]!=1{return Err("E_SHAPE: Artwork field NCHW".into());}
        Ok((t.shape[1],t.shape[2],t.shape[3]))
    }
    // Sample at normalized cell centers using exact affine registration.
    fn sample(t:&Tensor,c:usize,u:f64,v:f64,h:usize,w:usize)->f32{
        let px=(u*w as f64-0.5).clamp(0.,w as f64-1.);let py=(v*h as f64-0.5).clamp(0.,h as f64-1.);
        let x=px.floor()as usize;let y=py.floor()as usize;let x1=(x+1).min(w-1);let y1=(y+1).min(h-1);
        let a=px-x as f64;let z=py-y as f64;let get=|x:usize,y:usize|t.values[(c*h+y)*w+x]as f64;
        ((get(x,y)*(1.-a)+get(x1,y)*a)*(1.-z)+(get(x,y1)*(1.-a)+get(x1,y1)*a)*z)as f32
    }
    pub(crate) fn wider_state(&self,local:&Tensor,parent:&Tensor,time:f32,b:&mut Budget,c:&AtomicBool)->Result<Tensor>{
        if local.shape!=parent.shape||!time.is_finite()||!(0.0..=1.0).contains(&time){return Err("E_SHAPE: aligned Artwork source state".into());}
        if self.identity(){return Ok(local.clone());}
        let(ch,h,w)=Self::dimensions(local)?;let mut values=Vec::with_capacity(local.values.len());
        let [left,top,span_w,span_h]=self.rect;
        for k in 0..ch{for y in 0..h{
            b.charge((w as u64).checked_mul(96).ok_or("E_LIMIT: wider Artwork state work")?,c)?;
            for x in 0..w{
                // Area projection avoids dropping an entire thin local feature
                // when the wider receptive cell spans multiple local cells.
                let x0=(x as f64/w as f64-left)/span_w*w as f64;
                let x1=((x+1)as f64/w as f64-left)/span_w*w as f64;
                let y0=(y as f64/h as f64-top)/span_h*h as f64;
                let y1=((y+1)as f64/h as f64-top)/span_h*h as f64;
                let (a,z)=(x0.max(0.),x1.min(self.visible[0]*w as f64));
                let (p,q)=(y0.max(0.),y1.min(self.visible[1]*h as f64));
                let total=(x1-x0)*(y1-y0);if !total.is_finite()||total<=0.{return Err("E_NUMERIC: unrepresentable Artwork field cell".into());}
                let mut sum=0.;let mut covered=0.;
                if a<z&&p<q{
                    for iy in p.floor()as usize..(q.ceil()as usize).min(h){
                        let dy=(q.min((iy+1)as f64)-p.max(iy as f64)).max(0.);
                        for ix in a.floor()as usize..(z.ceil()as usize).min(w){
                            let weight=dy*(z.min((ix+1)as f64)-a.max(ix as f64)).max(0.);
                            sum+=weight*local.values[(k*h+iy)*w+ix]as f64;covered+=weight;
                            b.charge(6,c)?;
                        }
                    }
                }
                let n=(k*h+y)*w+x;
                if covered<total{let noise=self.noise(k,x,y,h,w);let exterior=noise*(1.-time)+parent.values[n]*time;sum+=(total-covered).max(0.)*exterior as f64;}
                values.push((sum/total)as f32);
            }
        }}
        Tensor::new(local.shape.clone(),values)
    }
    pub(crate) fn merge_velocity(&self,local:&mut Tensor,wider:&Tensor,weight:f32,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if local.shape!=wider.shape||!weight.is_finite()||!(0.0..=1.0).contains(&weight){return Err("E_SHAPE: aligned Artwork velocity".into());}
        let(ch,h,w)=Self::dimensions(local)?;let [left,top,span_w,span_h]=self.rect;
        for k in 0..ch{for y in 0..h{
            b.charge((w as u64).checked_mul(24).ok_or("E_LIMIT: wider Artwork velocity work")?,c)?;
            for x in 0..w{
                let u=(x as f64+0.5)/w as f64;let v=(y as f64+0.5)/h as f64;
                if u>=self.visible[0]||v>=self.visible[1]{continue;}
                let n=(k*h+y)*w+x;
                let z=if self.identity(){wider.values[n]}else{Self::sample(wider,k,left+u*span_w,top+v*span_h,h,w)};
                local.values[n]+=(z-local.values[n])*weight;
            }
        }}
        Ok(())
    }
}

#[cfg(test)]
mod tests{
    use super::*;use serde_json::json;
    fn frame(rect:[f64;4],visible:[f64;2])->ArtworkFieldFrame{ArtworkFieldFrame::parse(&json!({"schema":"asterion.artwork-field-frame/1","local":rect,"visible":visible,"noiseFrame":[0,0,8,2],"seed":"00".repeat(32)})).unwrap()}
    #[test]
    fn actual_local_and_wider_cell_coordinates_are_registered(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let shape=vec![1,1,2,8];let state=Tensor::new(shape.clone(),(0..16).map(|i|(i%8)as f32).collect()).unwrap();let parent=Tensor::new(shape.clone(),vec![20.;16]).unwrap();
        let f=frame([0.25,0.,0.5,1.],[1.,1.]);let wide=f.wider_state(&state,&parent,1.,&mut b,&c).unwrap();
        assert_eq!(&wide.values[..8],&[20.,20.,0.5,2.5,4.5,6.5,20.,20.]);
        // A wider velocity ramp maps local centers to the correct half-span.
        let velocity=Tensor::new(shape.clone(),(0..16).map(|i|(i%8)as f32).collect()).unwrap();
        let mut local=Tensor::new(shape.clone(),vec![0.;16]).unwrap();f.merge_velocity(&mut local,&velocity,1.,&mut b,&c).unwrap();
        assert_eq!(&local.values[..8],&[1.75,2.25,2.75,3.25,3.75,4.25,4.75,5.25]);
        let identity=frame([0.,0.,1.,1.],[1.,1.]);assert_eq!(identity.wider_state(&state,&parent,0.5,&mut b,&c).unwrap().values,state.values);
        let mut local=state.clone();let expected=local.values.iter().zip(&parent.values).map(|(a,z)|a+(z-a)*0.3).collect::<Vec<_>>();
        identity.merge_velocity(&mut local,&parent,0.3,&mut b,&c).unwrap();assert_eq!(local.values,expected);
    }
    #[test]
    fn area_projection_retains_thin_local_signal_and_exterior_noise_is_global(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let shape=vec![1,1,1,8];let state=Tensor::new(shape.clone(),vec![0.,0.,0.,1.,0.,0.,0.,0.]).unwrap();
        let parent=Tensor::new(shape,vec![0.;8]).unwrap();
        let mut f=frame([0.25,0.,0.5,1.],[1.,1.]);f.noise_frame=[0.,0.,8.,1.];
        let wide=f.wider_state(&state,&parent,1.,&mut b,&c).unwrap();
        assert_eq!(wide.values,vec![0.,0.,0.,0.5,0.,0.,0.,0.]);
        let mut adjacent=f.clone();adjacent.noise_frame=[2.,0.,8.,1.];
        // Both views sample the exact same global exterior coordinate.
        assert_eq!(f.noise(0,3,0,1,8).to_bits(),adjacent.noise(0,1,0,1,8).to_bits());
    }
    #[test]
    fn padded_local_cells_do_not_receive_exterior_velocity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let shape=vec![1,1,2,8];let mut local=Tensor::new(shape.clone(),vec![1.;16]).unwrap();let wide=Tensor::new(shape,vec![3.;16]).unwrap();
        frame([0.,0.,2.,1.],[0.5,1.]).merge_velocity(&mut local,&wide,0.5,&mut b,&c).unwrap();
        assert_eq!(&local.values[..8],&[2.,2.,2.,2.,1.,1.,1.,1.]);
        assert!(ArtworkFieldFrame::parse(&json!({"schema":"asterion.artwork-field-frame/1","local":[0.5,0.,1.,1.],"visible":[1.,1.],"noiseFrame":[0,0,8,2],"seed":"00".repeat(32)})).is_err());
    }
}
