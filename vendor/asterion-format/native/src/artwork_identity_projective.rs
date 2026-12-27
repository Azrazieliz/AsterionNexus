//! Independently witnessed local projective charts of actual acquired features.
//! A homography is a local image-plane correspondence, never a 3D pose or
//! anatomy estimate. All non-training coordinates are actual grid landmarks.
use super::{point,barycentric};
fn bracket(target:[f64;2],p:[[f64;2];4])->bool{
    (0..4).any(|omitted|{
        let a=(0..4).filter(|&i|i!=omitted).collect::<Vec<_>>();
        barycentric(target,[p[a[0]],p[a[1]],p[a[2]]]).is_some_and(|v|v.iter().all(|x|*x>=-1e-12&&*x<=1.+1e-12))
    })
}
fn chart(p:[[f64;2];4],z:[[f64;2];4])->Option<[f64;8]>{
    let mut a=[[0.;9];8];
    for i in 0..4{let[x,y]=p[i];let[u,v]=z[i];
        a[2*i]=[x,y,1.,0.,0.,0.,-u*x,-u*y,u];
        a[2*i+1]=[0.,0.,0.,x,y,1.,-v*x,-v*y,v];
    }
    for col in 0..8{
        let pivot=(col..8).max_by(|&i,&j|a[i][col].abs().total_cmp(&a[j][col].abs()))?;
        if a[pivot][col].abs()<1e-12{return None}a.swap(col,pivot);
        let scale=a[col][col];for j in col..9{a[col][j]/=scale;}
        let row=a[col];
        for i in 0..8{if i==col{continue}let scale=a[i][col];for j in col..9{a[i][j]-=scale*row[j];}}
    }
    let h=std::array::from_fn(|i|a[i][8]);
    let [a,b,c,d,e,f,g,k]=h;
    let determinant=a*(e-f*k)-b*(d-f*g)+c*(d*k-e*g);
    if !determinant.is_finite()||determinant.abs()<1e-12{return None}
    Some(h)
}
fn project(h:[f64;8],p:[f64;2])->Option<[f64;2]>{
    let[x,y]=p;let denominator=h[6]*x+h[7]*y+1.;
    // A chart crossing the projective horizon is not an independently
    // supported local visible region. Positive on all anchors and target
    // also proves positive over the convex support.
    if !denominator.is_finite()||denominator<=1e-12{return None}
    let v=[(h[0]*x+h[1]*y+h[2])/denominator,(h[3]*x+h[4]*y+h[5])/denominator];
    v.iter().all(|x|x.is_finite()).then_some(v)
}
pub(super) fn recover(target:usize,anchors:&[[usize;2]],w:usize,h:usize)->Option<(usize,f64)>{
    if anchors.len()<5||anchors.len()>8{return None} // one actual nearest landmark per directional sector
    let t=point(target,w);
    let center=std::array::from_fn::<_,2,_>(|k|anchors.iter().map(|a|point(a[1],w)[k]).sum::<f64>()/anchors.len()as f64);
    let source_scale=anchors.iter().flat_map(|a|point(a[1],w).into_iter().zip(center).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    let parent_scale=anchors.iter().flat_map(|a|point(a[0],w).into_iter().zip(t).map(|(v,z)|(v-z).abs())).fold(0f64,f64::max);
    if source_scale==0.||parent_scale==0.{return None}
    let p=|i:usize|{let a=point(anchors[i][0],w);std::array::from_fn(|k|(a[k]-t[k])/parent_scale)};
    let z=|i:usize|{let a=point(anchors[i][1],w);std::array::from_fn(|k|(a[k]-center[k])/source_scale)};
    let mut confirmed=None;let mut worst=0f64;let mut held=vec![false;anchors.len()];let mut valid=0usize;
    for i in 0..anchors.len(){for j in i+1..anchors.len(){for k in j+1..anchors.len(){for l in k+1..anchors.len(){
        let selected=[i,j,k,l];let from=selected.map(p);let to=selected.map(z);
        if !bracket([0.;2],from){continue}
        let Some(homography)=chart(from,to)else{continue};
        let mut residual=0f64;let mut coherent=true;
        for n in 0..anchors.len(){
            let Some(predicted)=project(homography,p(n))else{coherent=false;break};
            let observed=z(n);
            let e=(predicted[0]-observed[0]).abs().max((predicted[1]-observed[1]).abs())*source_scale;
            if e>1.+1e-12{coherent=false;break}
            if !selected.contains(&n){residual=residual.max(e);}
        }
        if !coherent{continue}
        let projected=project(homography,[0.;2])?;
        let q:[f64;2]=std::array::from_fn(|k|center[k]+source_scale*projected[k]);let[x,y]=q.map(f64::round);
        if (q[0]-x).abs()>=0.5-1e-12||(q[1]-y).abs()>=0.5-1e-12||x<0.||y<0.||x>=w as f64||y>=h as f64{return None}
        let source=y as usize*w+x as usize;
        if confirmed.is_some_and(|old|old!=source){return None}
        confirmed=Some(source);valid+=1;worst=worst.max(residual);
        for (n,v) in held.iter_mut().enumerate(){if !selected.contains(&n){*v=true;}}
    }}}}
    if valid<2||held.iter().any(|v|!*v){return None}
    confirmed.map(|i|(i,worst))
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn perspective_recovers_exact_independent_nonlinear_visible_chart(){
        let w=128;let center=64;let target=center*w+center;let mut anchors=Vec::new();
        for y in [-6,0,6]{for x in [-6,0,6]{if x==0&&y==0{continue}
            let source_x=(center as f64+2.*x as f64/(1.+x as f64/12.)).round()as usize;
            let source_y=(center as f64+2.*y as f64/(1.+x as f64/12.)).round()as usize;
            anchors.push([((center as i32+y)as usize)*w+(center as i32+x)as usize,source_y*w+source_x]);
        }}
        let recovered=recover(target,&anchors,w,w).unwrap();assert_eq!(recovered.0,target);assert!(recovered.1<1e-10);
        let mut bad=anchors.clone();bad[0][1]+=8;assert!(recover(target,&bad,w,w).is_none());
    }
}
