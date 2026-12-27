//! Rotation/polarity tolerant local rank signatures in the exact existing
//! visible 9×9 original-pixel stencil. Two radial scales and explicit
//! unsupported-comparison masks preserve local structure despite colour,
//! contrast and moderate rendering changes. This is separate positive
//! retrieval evidence, not a learned identity or an invented missing pixel.
use crate::Result;
use serde_json::{json,Value};

const SCHEMA:&str="asterion.original-angular-rank/1";
#[derive(Clone,Copy,Debug)]pub(crate) struct Polar{bits:[u64;2],mask:[u64;2]}
impl Polar{
    pub(crate) fn value(self)->Value{
        json!({"schema":SCHEMA,"bits":self.bits.map(|n|format!("{n:016x}")),
            "valid":self.mask.map(|n|format!("{n:016x}"))})
    }
    pub(super) fn parse(value:&Value)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        if value["schema"]!=SCHEMA{return Err("E_TYPE: actual angular rank descriptor schema".into());}
        let read=|field:&str|->Result<[u64;2]>{
            let rows=value[field].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: angular rank scales")?;
            let mut result=[0;2];
            for (i,v) in rows.iter().enumerate(){let s=v.as_str().filter(|v|v.len()==16).ok_or("E_TYPE: original angular comparison bits")?;
                result[i]=u64::from_str_radix(s,16)?;}
            Ok(result)
        };
        let bits=read("bits")?;let mask=read("valid")?;
        if (0..2).any(|i|bits[i]&!mask[i]!=0){return Err("E_INTEGRITY: unsupported angular comparison bits".into());}
        Ok(Some(Self{bits,mask}))
    }
}
// Bilinear sampling stays strictly inside the already validated 9×9
// original stencil. Rotation hypotheses are cyclic sector shifts, not
// arbitrary feature permutations. A low contrast tie supplies no evidence.
pub(crate) fn signature(sample:impl Fn(isize,isize)->f64)->Option<Polar>{
    const D:f64=0.7071067811865476;
    let directions=[[1.,0.],[D,D],[0.,1.],[-D,D],[-1.,0.],[-D,-D],[0.,-1.],[D,-D]];
    let at=|x:f64,y:f64|{
        let p=x.floor()as isize;let q=y.floor()as isize;
        let a=x-p as f64;let z=y-q as f64;
        let mix=|a:f64,x:f64,y:f64|if a==0.{x}else if a==1.{y}else{(1.-a)*x+a*y};
        mix(z,mix(a,sample(p,q),sample(p+1,q)),mix(a,sample(p,q+1),sample(p+1,q+1)))
    };
    let center=sample(0,0);if !center.is_finite(){return None;}let mut bits=[0u64;2];let mut mask=[0u64;2];
    for (scale,factor) in [1.,1.25].into_iter().enumerate(){
        let mut rings=[[0.;8];3];let mut low=center;let mut high=center;
        for (r,rad) in [0.9,1.8,2.7].into_iter().enumerate(){for(i,[x,y])in directions.iter().copied().enumerate(){
            let v=at(x*rad*factor,y*rad*factor);
            rings[r][i]=v;if v.is_finite(){low=low.min(v);high=high.max(v);}
        }}
        let tolerance=(high-low)*0.025;
        if high-low<=1e-8{continue;}
        for i in 0..8{
            let j=(i+1)%8;let k=(i+7)%8;
            let [inner,middle,outer]=[rings[0][i],rings[1][i],rings[2][i]];
            let comparisons=[(inner,center),(middle,inner),(outer,middle),(outer,center),
                (middle,rings[1][j]),(outer,rings[2][j]),(inner,rings[0][k]),(outer,rings[1][k])];
            for (n,(a,z)) in comparisons.into_iter().enumerate(){
                if !a.is_finite()||!z.is_finite()||(a-z).abs()<=tolerance{continue;}
                let bit=1u64<<(i*8+n);mask[scale]|=bit;
                if a>z{bits[scale]|=bit;}
            }
        }
    }
    (mask.iter().any(|v|v.count_ones()>=32)).then_some(Polar{bits,mask})
}
/// Exact masked angular distance. Both sectors align in one orientation;
/// allowing polarity reversal handles a light outline on dark material.
/// Independent reciprocal separation and geometric consensus elsewhere
/// remain mandatory. No unobserved comparison is treated as agreement.
pub(super) fn distance(a:Polar,z:Polar)->Option<u32>{
    let mut best=None;
    for i in 0..2{for j in 0..2{for shift in 0..8{
        let mask=a.mask[i]&z.mask[j].rotate_left(shift*8);let common=mask.count_ones();
        if common<32{continue;}
        let mismatch=((a.bits[i]^z.bits[j].rotate_left(shift*8))&mask).count_ones();
        let d=mismatch.min(common-mismatch);
        let score=(d*64).div_ceil(common);
        best=Some(best.map_or(score,|prior:u32|prior.min(score)));
    }}}
    best
}
/// Exact horizontal reflection of represented ordinal comparisons.
/// Angular channel seven has no inverse counterpart in the stored
/// stencil, so it becomes unobserved instead of a guessed comparison.
fn reflected(z:Polar)->Polar{
    let mut result=Polar{bits:[0;2],mask:[0;2]};
    for scale in 0..2{for i in 0..8{let j=(12-i)%8;
        for n in 0..7{
            let (source_sector,invert)=match n{0..=3=>(j,false),4|5=>((j+7)%8,true),6=>((j+1)%8,true),_=>unreachable!()};
            let from=1u64<<(source_sector*8+n);let to=1u64<<(i*8+n);
            if z.mask[scale]&from==0{continue;}
            result.mask[scale]|=to;
            if (z.bits[scale]&from!=0)^invert{result.bits[scale]|=to;}
        }
    }}
    result
}
pub(super) fn reflected_distance(a:Polar,z:Polar)->Option<u32>{distance(a,reflected(z))}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn reflected_rank_uses_only_actually_represented_ordinal_pairs(){
        let image=|x:isize,y:isize|(((x+4)*53+(y+4)*31+(x+4)*(y+4)*19)%113)as f64/113.;
        let original=signature(image).unwrap();
        let mirrored=signature(|x,y|image(-x,y)).unwrap();
        assert_eq!(reflected_distance(original,mirrored),Some(0));
        for scale in 0..2{assert_eq!(reflected(mirrored).mask[scale]&0x8080808080808080,0);}
    }
    #[test]fn masked_rank_is_unchanged_under_quarter_rotation_and_polarity_but_not_empty_stencil(){
        let image=|x:isize,y:isize|(((x+4)*53+(y+4)*31+(x+4)*(y+4)*19)%113)as f64/113.;
        let original=signature(image).unwrap();let rotated=signature(|x,y|1.-image(-y,x)).unwrap();
        assert_eq!(distance(original,rotated),Some(0));
        assert!(signature(|_,_|0.5).is_none());
        let unrelated=signature(|x,y|(((x+4)*11+(y+4)*97+(x+4)*(y+4)*7)%127)as f64/127.).unwrap();
        assert!(distance(original,unrelated).unwrap()>0);
        assert!(Polar::parse(&original.value()).unwrap().is_some());
    }
}
