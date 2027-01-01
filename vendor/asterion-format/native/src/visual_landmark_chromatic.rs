//! Chromatic structure uses the actual RGB opponent plane, not a color-name
//! cue. Channel permutation and uniform intensity/offset leave local rank
//! geometry intact. Distinct-source atlas validation remains necessary.
pub(crate) fn opponent(rgb:[f64;3])->[f64;3]{
    let mean=(rgb[0]+rgb[1]+rgb[2])/3.;rgb.map(|v|v-mean)
}
pub(crate) fn response(sample:impl Fn(isize,isize)->[f64;3])->f64{
    let mut a=0.;let mut z=0.;let mut cross=0.;
    for dy in [-2isize,0,2]{for dx in [-2isize,0,2]{
        let l=sample(dx-1,dy);let r=sample(dx+1,dy);let u=sample(dx,dy-1);let d=sample(dx,dy+1);
        for k in 0..3{let gx=r[k]-l[k];let gy=d[k]-u[k];a+=gx*gx;z+=gy*gy;cross+=gx*gy;}
    }}
    (a*z-cross*cross)/(a+z+1e-12)
}
pub(crate) fn stencil(sample:impl Fn(isize,isize)->[f64;3])->[f64;81]{
    let center=sample(0,0);
    std::array::from_fn(|i|{let p=sample((i%9)as isize-4,(i/9)as isize-4);
        (0..3).map(|k|(p[k]-center[k]).powi(2)).sum::<f64>()})
}
pub(crate) fn brief(stencil:&[f64;81])->u64{
    let at=|n:usize|{let k=(n/7+1)*9+n%7+1;
        4.*stencil[k]+stencil[k-1]+stencil[k+1]+stencil[k-9]+stencil[k+9]};
    let mut seq=0x9e3779b9u32;let mut bits=0u64;
    let mut location=||{seq^=seq<<13;seq^=seq>>17;seq^=seq<<5;seq as usize%49};
    for k in 0..64{let u=location();let mut v=location();if u==v{v=(v+24)%49;}if at(u)>at(v){bits|=1u64<<k;}}
    bits
}

#[cfg(test)]
mod tests{
    #[test]fn original_k01_survey_collects_structure_missed_by_luminance(){
        use std::sync::atomic::AtomicBool;
        let flag=AtomicBool::new(false);
        let mut b=crate::operative::Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&flag);
        let (w,h)=(64,64);
        let pixels=(0..w*h).map(|i|if ((i%w/3+i/w/5)%2)==0{[1.,0.,0.,0.2126,1.]}else{[0.,0.2126/0.7152,0.,0.2126,1.]})
            .collect::<Vec<_>>();
        let luma=super::super::detect(&pixels,w,[0,0],[0,0,w,h],[w,h],&mut b).unwrap();
        let chromatic=super::super::detect_chromatic(&pixels,w,[0,0],[0,0,w,h],[w,h],&mut b).unwrap();
        assert!(luma.as_array().unwrap().is_empty());
        assert!(!chromatic.as_array().unwrap().is_empty());
    }
}
