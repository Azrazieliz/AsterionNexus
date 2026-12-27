//! Independently witnessed locally curved correspondence. Unlike a single
//! homography, this graph can represent bending of a visible feature
//! neighborhood. It is not a 3D anatomy estimate or a free-form pose warp.
use super::point;
#[path="observed_curved_chart.rs"]mod chart;
pub(super) fn recover(target:usize,anchors:&[[usize;2]],w:usize,h:usize)->Option<(usize,f64)>{
    let points=anchors.iter().map(|a|(point(a[0],w),point(a[1],w))).collect::<Vec<_>>();
    let forecast=chart::forecasts(point(target,w),&points)?;
    let mut confirmed=None;
    // All held charts and the complete chart must select exactly the
    // same unambiguous real acquired latent-grid cell.
    for actual in forecast.points{
        let [x,y]=actual.map(f64::round);
        if (actual[0]-x).abs()>=0.5-1e-12||(actual[1]-y).abs()>=0.5-1e-12||
            x<0.||y<0.||x>=w as f64||y>=h as f64{return None}
        let index=y as usize*w+x as usize;
        if confirmed.is_some_and(|old|old!=index){return None}
        confirmed=Some(index);
    }
    confirmed.map(|index|(index,forecast.held_residual))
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
