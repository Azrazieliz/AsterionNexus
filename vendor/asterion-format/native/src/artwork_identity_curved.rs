//! Independently witnessed locally curved correspondence. Unlike a single
//! homography, this graph can represent bending of a visible feature
//! neighborhood. It is not a 3D anatomy estimate or a free-form pose warp.
use super::{point,cross};
type Basis=[f64;6];
type Model=[Basis;2];
fn basis([x,y]:[f64;2])->Basis{[1.,x,y,x*x,x*y,y*y]}
fn eval(model:Model,p:[f64;2])->[f64;2]{
    let a=basis(p);model.map(|row|row.iter().zip(a).map(|(x,z)|x*z).sum())
}
// Strict target interior in the convex hull: no supporting line through
// the target contains all observed anchors in one closed half-plane.
fn inside(p:&[[f64;2]],skip:Option<usize>)->bool{
    for (i,&v) in p.iter().enumerate(){
        if Some(i)==skip{continue}
        let mut lo=0f64;let mut hi=0f64;
        for(j,&a)in p.iter().enumerate(){if Some(j)==skip{continue}
            let z=cross(v,a);lo=lo.min(z);hi=hi.max(z);
        }
        if lo>=-1e-12||hi<=1e-12{return false}
    }true
}
fn fit(p:&[[f64;2]],z:&[[f64;2]],skip:Option<usize>)->Option<Model>{
    if !inside(p,skip){return None}
    let mut a=[[0.;8];6];
    for(i,(&p,&z))in p.iter().zip(z).enumerate(){
        if Some(i)==skip{continue}
        let q=basis(p);for j in 0..6{
            for k in 0..6{a[j][k]+=q[j]*q[k];}
            for k in 0..2{a[j][6+k]+=q[j]*z[k];}
        }
    }
    let scale=a.iter().enumerate().map(|(i,r)|r[i].abs()).fold(0.,f64::max);
    // Numerical rank only: a nearly singular chart cannot establish an
    // independent curvature coefficient.
    for i in 0..6{
        let pivot=(i..6).max_by(|&j,&k|a[j][i].abs().total_cmp(&a[k][i].abs()))?;
        if a[pivot][i].abs()<=scale*1e-12{return None}
        a.swap(i,pivot);let v=a[i][i];for j in i..8{a[i][j]/=v;}
        let row=a[i];for(j,r)in a.iter_mut().enumerate(){if j!=i{let v=r[i];for k in i..8{r[k]-=v*row[k];}}}
    }
    let model:Model=std::array::from_fn(|k|std::array::from_fn(|j|a[j][6+k]));
    if model.iter().flatten().any(|x|!x.is_finite())||!injective(model){return None}
    Some(model)
}
fn injective(m:Model)->bool{
    // On the whole normalized convex neighborhood, F(p)=A p+N(p).
    // Bound ||A^-1 J_N||_infinity < 1 over [-1,1]^2. The mean value
    // bound then proves injectivity and consistent local orientation;
    // unlike checking just landmark Jacobians, folds cannot hide between
    // anchors. Reflections are valid if A is invertible.
    let a=m[0][1];let b=m[0][2];let c=m[1][1];let d=m[1][2];
    let det=a*d-b*c;let scale=a.abs().max(b.abs()).max(c.abs()).max(d.abs());
    if !det.is_finite()||det.abs()<=scale*scale*1e-12{return false}
    let inv=[[d/det,-b/det],[-c/det,a/det]];
    inv.iter().all(|r|{
        let coeff=|k:usize|r[0]*m[0][k]+r[1]*m[1][k];
        let bound=2.*(coeff(3).abs()+coeff(4).abs()+coeff(5).abs());
        bound.is_finite()&&bound<1.-1e-12
    })
}
pub(super) fn recover(target:usize,anchors:&[[usize;2]],w:usize,h:usize)->Option<(usize,f64)>{
    // Six coefficients per axis; at least one independently withheld
    // observation in every fit. Existing direction-sector coverage supplies
    // at most eight spatially distinct anchors; no arbitrary sample cut.
    if anchors.len()<7||anchors.len()>8{return None}
    let t=point(target,w);
    let centre=std::array::from_fn::<_,2,_>(|k|anchors.iter().map(|a|point(a[1],w)[k]).sum::<f64>()/anchors.len()as f64);
    let ps=anchors.iter().flat_map(|a|point(a[0],w).into_iter().zip(t).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    let zs=anchors.iter().flat_map(|a|point(a[1],w).into_iter().zip(centre).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    if ps==0.||zs==0.{return None}
    let p=anchors.iter().map(|a|{let v=point(a[0],w);std::array::from_fn(|k|(v[k]-t[k])/ps)}).collect::<Vec<_>>();
    let z=anchors.iter().map(|a|{let v=point(a[1],w);std::array::from_fn(|k|(v[k]-centre[k])/zs)}).collect::<Vec<_>>();
    let mut confirmed=None;let mut worst=0f64;
    // Every observed anchor must independently pass a fit that excluded it.
    // Both the full chart and each leave-one-out chart must choose the
    // same unambiguous actual source cell; no speculative interpolation.
    for skip in std::iter::once(None).chain((0..anchors.len()).map(Some)){
        let m=fit(&p,&z,skip)?;
        for (i,(&p,&z))in p.iter().zip(&z).enumerate(){
            let actual=eval(m,p);let e=(actual[0]-z[0]).abs().max((actual[1]-z[1]).abs())*zs;
            if !e.is_finite()||e>1.+1e-12{return None}
            if Some(i)==skip{worst=worst.max(e);}
        }
        let q=eval(m,[0.,0.]);let actual:[f64;2]=std::array::from_fn(|k|centre[k]+zs*q[k]);
        let [x,y]=actual.map(f64::round);
        if (actual[0]-x).abs()>=0.5-1e-12||(actual[1]-y).abs()>=0.5-1e-12||
            x<0.||y<0.||x>=w as f64||y>=h as f64{return None}
        let index=y as usize*w+x as usize;
        if confirmed.is_some_and(|old|old!=index){return None}
        confirmed=Some(index);
    }
    confirmed.map(|index|(index,worst))
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn independent_curvature_recovers_visible_cell_without_homography_or_fold(){
        let w=128;let center=64;let target=center*w+center;
        let mut anchors=Vec::new();for y in [-8i32,0,8]{for x in [-8i32,0,8]{
            if x==0&&y==0{continue}
            let sx=center as i32+x+3*y*y/64;let sy=center as i32+y+3*x*x/64;
            anchors.push([((center as i32+y)as usize)*w+(center as i32+x)as usize,sy as usize*w+sx as usize]);
        }}
        assert!(super::super::projective::recover(target,&anchors,w,w).is_none());
        let got=recover(target,&anchors,w,w).unwrap();assert_eq!(got.0,target);assert!(got.1<1e-9);
        let mut bad=anchors.clone();bad[0][1]+=7;assert!(recover(target,&bad,w,w).is_none());
        let mut fold=anchors.clone();for (i,row)in fold.iter_mut().enumerate(){let p=point(anchors[i][0],w);let x=p[0]-center as f64;let y=p[1]-center as f64;
            row[1]=(center as i32+y as i32)as usize*w+(center as i32+(x*x/8.)as i32)as usize;}
        assert!(recover(target,&fold,w,w).is_none());
    }
}
