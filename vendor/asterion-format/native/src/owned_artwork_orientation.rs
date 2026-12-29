//! Coordinate-preserving local texture learning in all acquired orientations.
//! No invented observations, no resampling, no directional text relabeling.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};

pub(super) const POLICY:&str="exact-observed-grid-dihedral/1";

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(super) struct Orientation { bits:u8,h:usize,w:usize }
impl Orientation {
    // All eight square-grid isometries, four for a non-square signed extent.
    // The source hash distributes first visits; later epochs rotate the same
    // source independently of crop selection. No extra original or decode.
    pub(super) fn select(shape:&[usize],hash:&str,epoch:u64)->Result<Self>{
        let [1,c,h,w]=shape else{return Err("E_SHAPE: oriented Artwork NCHW".into())};
        if !matches!(*c,3|4)||*h<2||*w<2||hash.len()!=64||!hash.bytes().all(|v|v.is_ascii_hexdigit()){
            return Err("E_EVIDENCE: oriented Artwork actual source and extent".into());
        }
        let source=u64::from_str_radix(&hash[..16],16)?;
        let count=if h==w{8}else{4};
        let bits=((source%count+epoch%count)%count)as u8;
        Ok(Self{bits,h:*h,w:*w})
    }
    fn source_index(self,y:usize,x:usize)->usize{
        let(mut y,mut x)=(y,x);
        if self.bits&4!=0{std::mem::swap(&mut y,&mut x);}
        if self.bits&2!=0{y=self.h-1-y;}
        if self.bits&1!=0{x=self.w-1-x;}
        y*self.w+x
    }
    /// Map continuous destination pixel edges to exact original tile
    /// coordinates. The same dihedral permutation used for observed RGB
    /// and validity also transports its absolute original-plane footprint.
    pub(super) fn source_edge(self,mut x:f64,mut y:f64)->[f64;2]{
        if self.bits&4!=0{std::mem::swap(&mut y,&mut x);}
        if self.bits&2!=0{y=self.h as f64-y;}
        if self.bits&1!=0{x=self.w as f64-x;}
        [x,y]
    }
    pub(super) fn is_identity(self)->bool{self.bits==0}
    pub(super) fn apply(self,values:&mut [f32],b:&mut Budget<'_>)->Result<()>{
        let area=self.h.checked_mul(self.w).ok_or("E_LIMIT: oriented Artwork area")?;
        if !matches!(values.len()/area,3|4)||values.len()%area!=0{
            return Err("E_SHAPE: aligned Artwork orientation fields".into());
        }
        if self.is_identity(){return Ok(());}
        // One channel scratch regardless of total channels, and no float
        // arithmetic; exact values including signed zero are conserved.
        let bytes=(area as u64).checked_mul(4).ok_or("E_LIMIT: oriented Artwork scratch")?;
        if bytes>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: oriented Artwork scratch".into());}
        b.charge((values.len()as u64).checked_mul(3).ok_or("E_LIMIT: oriented Artwork work")?,0)?;
        let mut scratch=vec![0.0;area];
        for channel in values.chunks_exact_mut(area){
            for y in 0..self.h{b.check()?;for x in 0..self.w{
                scratch[y*self.w+x]=channel[self.source_index(y,x)];
            }}
            channel.copy_from_slice(&scratch);
        }
        Ok(())
    }
    pub(super) fn receipt(self,hash:&str,epoch:u64)->Value{
        json!({"schema":"asterion.observed-local-artwork-orientation/1","policy":POLICY,
            "originalSha256":hash,"visitEpoch":epoch,"extent":[self.h,self.w],
            "destinationToNativeWindow":{"transpose":self.bits&4!=0,"flipRows":self.bits&2!=0,"flipColumns":self.bits&1!=0},
            "exactPermutation":true,"interpolation":false,"directionalLabelsChanged":false})
    }
}
#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn original_source_and_transparent_support_are_not_reinvented()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let source="a".repeat(64);let original=json!({"sha256":source,"selectedWindow":5,"nativeWindowPreserved":true});
        let shape=[1,4,4,4];let area=16;
        let mut image=vec![0.25;4*area];let mut weights=vec![1.;4*area];
        for at in 0..area{
            image[3*area+at]=if at%3==0{-1.}else{1.};
            if at%3==0{for k in 0..3{weights[k*area+at]=0.;}}
            if at>=14{for k in 0..4{weights[k*area+at]=0.;}}
        }
        let t=Orientation::select(&shape,&source,3)?;
        let receipt=t.receipt(&source,3);
        t.apply(&mut image,&mut b)?;t.apply(&mut weights,&mut b)?;
        for at in 0..area{if image[3*area+at]==-1.{for k in 0..3{assert_eq!(weights[k*area+at],0.);}}}
        assert_eq!(receipt["originalSha256"],original["sha256"]);
        assert_eq!(receipt["interpolation"],false);
        assert_eq!(original["selectedWindow"],5);
        assert_eq!(weights.iter().filter(|v|**v>0.).count(),(0..area).map(|at|if at>=14{0}else if at%3==0{1}else{4}).sum::<usize>());
        Ok(())
    }
    #[test]
    fn exact_orientation_preserves_paired_original_residual_and_reviewed_support()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let hash="0".repeat(64);
        for (h,w,count) in [(7,7,8),(5,9,4)]{
            let area=h*w;let shape=[1,4,h,w];
            let base=(0..4*area).map(|i|(i%31)as f32/32.).collect::<Vec<_>>();
            let orig=base.iter().enumerate().map(|(i,x)|if i%3==0{*x+0.125}else{*x}).collect::<Vec<_>>();
            let mask=(0..4*area).map(|i|if i%11==0{0.}else if i%7==0{0.75}else{1.}).collect::<Vec<_>>();
            let residual=orig.iter().zip(&base).map(|(a,z)|a-z).collect::<Vec<_>>();
            let mut observed=std::collections::BTreeSet::new();
            for epoch in 0..count {
                let t=Orientation::select(&shape,&hash,epoch)?;
                let(mut o,mut s,mut r,mut m)=(orig.clone(),base.clone(),residual.clone(),mask.clone());
                for values in [&mut o,&mut s,&mut r,&mut m]{t.apply(values,&mut b)?;}
                assert!(observed.insert(m.iter().map(|v|v.to_bits()).collect::<Vec<_>>()));
                for k in 0..4 {for y in 0..h{for x in 0..w{
                    let at=k*area+y*w+x;let src=k*area+t.source_index(y,x);
                    assert_eq!(o[at].to_bits(),orig[src].to_bits());
                    assert_eq!(m[at].to_bits(),mask[src].to_bits());
                    assert_eq!((o[at]-s[at]).to_bits(),r[at].to_bits());
                }}}
                for k in 0..4{let mut old=orig[k*area..(k+1)*area].iter().map(|v|v.to_bits()).collect::<Vec<_>>();
                    let mut new=o[k*area..(k+1)*area].iter().map(|v|v.to_bits()).collect::<Vec<_>>();old.sort_unstable();new.sort_unstable();assert_eq!(old,new);}
            }
            assert_eq!(Orientation::select(&shape,&hash,0)?,Orientation::select(&shape,&hash,count)?);
        }
        Ok(())
    }
}
