//! Shared observed local curvature math for layout-independent source
//! registration, no raster copy or inferred hidden anatomy.
//! Both acquired Artwork and E08 sparse source evidence use it.
fn cross(a:[f64;2],z:[f64;2])->f64{a[0]*z[1]-a[1]*z[0]}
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

#[derive(Clone,Debug)]pub(super) struct Forecasts{pub points:Vec<[f64;2]>,pub held_residual:f64,pub orientation:f64}
/// Fully observed source coordinates; all leave-one-anchor-out charts and the
/// full chart must pass held measured residual and injectivity. No output is
/// geometrically supported outside the actual landmark hull.
pub(super) fn forecasts(target:[f64;2],anchors:&[([f64;2],[f64;2])])->Option<Forecasts>{
    if anchors.len()<7||anchors.len()>8{return None}
    let centre=std::array::from_fn::<_,2,_>(|k|anchors.iter().map(|a|a.1[k]).sum::<f64>()/anchors.len()as f64);
    let ps=anchors.iter().flat_map(|a|a.0.into_iter().zip(target).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    let zs=anchors.iter().flat_map(|a|a.1.into_iter().zip(centre).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    if ps==0.||zs==0.||!ps.is_finite()||!zs.is_finite(){return None}
    let p=anchors.iter().map(|a|std::array::from_fn(|k|(a.0[k]-target[k])/ps)).collect::<Vec<_>>();
    let z=anchors.iter().map(|a|std::array::from_fn(|k|(a.1[k]-centre[k])/zs)).collect::<Vec<_>>();
    let mut points=Vec::new();let mut worst=0f64;let mut orientation=None::<f64>;
    for skip in std::iter::once(None).chain((0..anchors.len()).map(Some)){
        let m=fit(&p,&z,skip)?;
        let sign=(m[0][1]*m[1][2]-m[0][2]*m[1][1]).signum();
        if orientation.is_some_and(|v|v!=sign){return None}orientation=Some(sign);
        for (i,(&p,&z))in p.iter().zip(&z).enumerate(){
            let actual=eval(m,p);let e=(actual[0]-z[0]).abs().max((actual[1]-z[1]).abs())*zs;
            if !e.is_finite()||e>1.+1e-12{return None}
            if Some(i)==skip{worst=worst.max(e);}
        }
        let q=eval(m,[0.,0.]);let actual:[f64;2]=std::array::from_fn(|k|centre[k]+zs*q[k]);
        if actual.iter().any(|x|!x.is_finite()){return None}
        points.push(actual);
    }
    Some(Forecasts{points,held_residual:worst,orientation:orientation?})
}
