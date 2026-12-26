//! Retained E03 material atlas filtered in its own coordinates. Perspective
//! footprints are derived from the actual projected triangle, not a frame-size
//! heuristic; articulated and distant surfaces retain their material detail.
use super::*;

struct Level { w:usize,h:usize,rgba:Vec<u8> }
pub(super) struct Texture<'a>{ base:&'a [u8],w:usize,h:usize,levels:Vec<Level>,linear:[f64;256] }

pub(super) fn reserve(w:usize,h:usize)->Result<u64>{
    let (mut w,mut h)=(w,h);let mut bytes=4096u64;
    while w>1||h>1{
        w=w.div_ceil(2);h=h.div_ceil(2);
        bytes=bytes.checked_add(u64::try_from(product(&[w,h,4])?)?).ok_or("E_LIMIT: E04 material mip atlas")?;
    }
    Ok(bytes)
}
fn srgb(x:f64)->u8{
    let y=if x<=0.0031308{12.92*x}else{1.055*libm::pow(x,1./2.4)-0.055};
    (y.clamp(0.,1.)*255.).round() as u8
}
fn read(sum:&mut[f64;4],p:&[u8],weight:f64,linear:&[f64;256]){
    let a=weight*p[3]as f64/255.;
    for k in 0..3{sum[k]+=a*linear[p[k]as usize];}
    sum[3]+=a;
}
fn finish(sum:[f64;4],weight:f64)->[u8;4]{
    if sum[3]<=0.||weight<=0.{return [0;4];}
    let mut out=[0;4];
    for k in 0..3{out[k]=srgb(sum[k]/sum[3]);}
    out[3]=(sum[3]/weight*255.).round().clamp(0.,255.)as u8;
    if out[3]==0{[0;4]}else{out}
}
impl<'a> Texture<'a>{
    pub(super) fn new(base:&'a [u8],w:usize,h:usize,b:&mut Budget<'_>)->Result<Self>{
        if w==0||h==0||base.len()!=product(&[w,h,4])?{return Err("E_SHAPE: E04 material atlas".into());}
        let linear=std::array::from_fn(|i|{let v=i as f64/255.;if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}});
        let mut this=Self{base,w,h,levels:Vec::new(),linear};
        let(mut pw,mut ph,mut span)=(w,h,1usize);
        while pw>1||ph>1{
            let (nw,nh)=(pw.div_ceil(2),ph.div_ceil(2));
            let src=this.levels.last().map_or(base,|l|l.rgba.as_slice());
            let mut rgba=Vec::new();rgba.try_reserve_exact(product(&[nw,nh,4])?)?;
            for y in 0..nh{
                b.charge(u64::try_from(nw)?.saturating_mul(128),0)?;b.check()?;
                for x in 0..nw{
                    let mut sum=[0.;4];let mut total=0.;
                    for sy in y*2..(y*2+2).min(ph){
                        for sx in x*2..(x*2+2).min(pw){
                            // Odd atlas edges cover less original area than a
                            // full child texel. Keep their exact influence.
                            let cover_x=(w-sx*span).min(span);let cover_y=(h-sy*span).min(span);
                            let weight=cover_x as f64*cover_y as f64;
                            let i=(sy*pw+sx)*4;
                            read(&mut sum,&src[i..i+4],weight,&this.linear);total+=weight;
                        }
                    }
                    rgba.extend_from_slice(&finish(sum,total));
                }
            }
            this.levels.push(Level{w:nw,h:nh,rgba});pw=nw;ph=nh;
            span=span.saturating_mul(2);
        }
        Ok(this)
    }
    fn bilinear(&self,level:usize,u:f64,v:f64,sum:&mut[f64;4],weight:f64){
        if weight==0.{return}
        let (w,h,tex)=if level==0{(self.w,self.h,self.base)}else{
            let l=&self.levels[level-1];(l.w,l.h,l.rgba.as_slice())};
        let x=(u*w as f64-0.5).clamp(0.,(w-1)as f64);
        let y=(v*h as f64-0.5).clamp(0.,(h-1)as f64);
        let(a,c)=(x.floor()as usize,y.floor()as usize);let(dx,dy)=(x-a as f64,y-c as f64);
        for(px,wx)in [(a,1.-dx),((a+1).min(w-1),dx)]{
            for(py,wy)in [(c,1.-dy),((c+1).min(h-1),dy)]{
                let i=(py*w+px)*4;read(sum,&tex[i..i+4],weight*wx*wy,&self.linear);
            }
        }
    }
    pub(super) fn sample(&self,u:f64,v:f64,dx:[f64;2],dy:[f64;2])->[u8;4]{
        let dx=[dx[0]*self.w as f64,dx[1]*self.h as f64];
        let dy=[dy[0]*self.w as f64,dy[1]*self.h as f64];
        // Major/minor singular axes of the two screen-to-texture derivatives.
        let a=dx[0]*dx[0]+dy[0]*dy[0];let d=dx[1]*dx[1]+dy[1]*dy[1];
        let c=dx[0]*dx[1]+dy[0]*dy[1];
        let root=(a-d).hypot(2.*c);
        let major=((a+d+root)*0.5).max(0.).sqrt();
        let minor=((a+d-root)*0.5).max(0.).sqrt();
        if !major.is_finite()||major<=1.{
            return pixel(self.base,self.w,self.h,(u*self.w as f64-0.5).clamp(0.,(self.w-1)as f64),
                (v*self.h as f64-0.5).clamp(0.,(self.h-1)as f64));
        }
        // Keep transverse detail rather than blur all directions to major
        // width. At extreme anisotropy widen the minor filter so a bounded
        // per-pixel tap budget still covers the full actual footprint.
        let across=minor.max(1.).max(major/8.);
        let taps=(major/across).ceil().clamp(1.,8.)as usize;
        let lod=across.log2().clamp(0.,self.levels.len()as f64);
        let low=lod.floor()as usize;let high=(low+1).min(self.levels.len());let mix=lod-low as f64;
        let axis=0.5*libm::atan2(2.*c,a-d);
        let direction=[libm::cos(axis)*major/self.w as f64,libm::sin(axis)*major/self.h as f64];
        let mut sum=[0.;4];
        for i in 0..taps{
            let t=(i as f64+0.5)/taps as f64-0.5;
            let (u,v)=(u+t*direction[0],v+t*direction[1]);
            self.bilinear(low,u,v,&mut sum,1.-mix);
            self.bilinear(high,u,v,&mut sum,mix);
        }
        finish(sum,taps as f64)
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn minified_checker_reconstructs_linear_mean_and_ignores_hidden_paint(){
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let mut image=Vec::new();
        for y in 0..64{for x in 0..64{let p=if(x+y)%2==0{0}else{255};image.extend([p,p,p,255]);}}
        let atlas=Texture::new(&image,64,64,&mut b).unwrap();
        for u in [0.24,0.249,0.26]{
            let p=atlas.sample(u,0.51,[16./64.,0.],[0.,16./64.]);
            assert!((p[0]as i32-188).abs()<=1);assert_eq!(p[3],255);
        }
        let hidden=[255,0,0,255,0,0,255,0,255,0,0,255,0,0,255,0];
        let atlas=Texture::new(&hidden,2,2,&mut b).unwrap();
        assert_eq!(atlas.sample(0.5,0.5,[1.,0.],[0.,1.]),[255,0,0,128]);
    }
    #[test]fn anisotropy_preserves_transverse_material_and_odd_edges_weight_actual_area(){
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let image=(0..64).flat_map(|y|(0..64).flat_map(move|_|{let p=if y<32{0}else{255};[p,p,p,255]})).collect::<Vec<_>>();
        let atlas=Texture::new(&image,64,64,&mut b).unwrap();
        assert_eq!(atlas.sample(0.5,0.375,[16./64.,0.],[0.,1./64.]),[0,0,0,255]);
        let odd=[0,0,0,255,0,0,0,255,255,255,255,255];
        let atlas=Texture::new(&odd,3,1,&mut b).unwrap();
        let p=atlas.sample(0.5,0.5,[10.,0.],[0.,10.]);
        assert!((p[0]as i32-156).abs()<=1);
    }
}
