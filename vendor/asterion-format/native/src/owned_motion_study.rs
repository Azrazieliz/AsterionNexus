//! Render an acquired periodic K06 law on explicitly registered planar
//! articulation geometry. This is a generated measurement study, not copied footage.
use super::{byte_extent,integer,number,Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

type XY=[f64;2];
fn xy(v:&Value)->Result<XY>{
    let a=v.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: two actual study coordinates")?;
    Ok([number(&a[0])?,number(&a[1])?])
}
fn color(v:&Value)->Result<[u8;4]>{
    let a=v.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: explicit generated study RGBA")?;
    let mut rgba=[0;4];for (out,in_) in rgba.iter_mut().zip(a){
        *out=u8::try_from(in_.as_u64().ok_or("E_TYPE: ordinary pose study RGB octet")?)?;
    }
    if rgba[3]!=255{return Err("E_TYPE: exact opaque study colors for independent phase observation".into());}
    Ok(rgba)
}
fn stroke(pixels:&mut [u8],w:usize,h:usize,a:XY,z:XY,r:f64,rgba:[u8;4],b:&mut Budget,c:&AtomicBool)->Result<()>{
    if [a,z].into_iter().any(|p|p[0]-r<0.||p[1]-r<0.||p[0]+r>=w as f64||p[1]+r>=h as f64)||
        [a,z].into_iter().flatten().any(|v|!v.is_finite()){
        return Err("E_SCOPE: actual registered study articulation must remain in its owner-admitted viewport".into());
    }
    let low_x=(a[0].min(z[0])-r).floor()as usize;let high_x=((a[0].max(z[0])+r).ceil()as usize).min(w-1);
    let low_y=(a[1].min(z[1])-r).floor()as usize;let high_y=((a[1].max(z[1])+r).ceil()as usize).min(h-1);
    let dx=z[0]-a[0];let dy=z[1]-a[1];let norm=dx*dx+dy*dy;
    for y in low_y..=high_y{
        b.charge(u64::try_from(high_x-low_x+1)?.checked_mul(16).ok_or("E_LIMIT: generated study raster bounds")?,c)?;
        for x in low_x..=high_x{
            let u=x as f64+0.5-a[0];let v=y as f64+0.5-a[1];
            let f=if norm==0.{0.}else{((u*dx+v*dy)/norm).clamp(0.,1.)};
            if (u-f*dx).powi(2)+(v-f*dy).powi(2)<=r*r{
                let base=(y*w+x)*4;pixels[base..base+4].copy_from_slice(&rgba);
            }
        }
    }
    Ok(())
}
struct Link{length:f64,rest:f64,gain:f64,radius:f64,color:[u8;4],marker:f64,marker_color:[u8;4]}
pub(super) fn raster(program:&Value,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<(Vec<Vec<u8>>,usize,usize)>{
    if v["schema"]!="asterion.native-motion-planar-study/1"{return Err("E_TYPE: signed original planar Motion study".into());}
    let (w,h)=(integer(v,"width")?,integer(v,"height")?);
    let maximum=program["maximumStudyPixels"].as_u64().ok_or("E_TYPE: study pixel grant")?;
    if w==0||h==0||u64::try_from(byte_extent(&[w,h])?)?>maximum{return Err("E_LIMIT: exact Motion study extent".into());}
    let grant=program["maximumStudyFrames"].as_u64().ok_or("E_TYPE: study frame grant")?;
    let angles=v["angles"].as_array().filter(|rows|(2..=grant).contains(&(rows.len()as u64))).ok_or("E_LIMIT: actual generated study frame roster")?;
    let positive=|value:&Value|->Result<f64>{let q=number(value)?;if q<=0.{return Err("E_RANGE: positive physical study coordinate".into());}Ok(q)};
    let links=v["links"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: registered actual planar link chain")?;
    let whole=u64::try_from(byte_extent(&[w,h,4,angles.len()])?)?;
    let frame_index_extent=u64::try_from(angles.len())?.checked_mul(48).ok_or("E_LIMIT: actual frame ownership")?;
    let scratch=u64::try_from(links.len())?.checked_mul(256).and_then(|n|n.checked_add(64))
        .ok_or("E_LIMIT: local Motion study articulation scratch")?;
    b.reserve(whole.checked_add(frame_index_extent).and_then(|n|n.checked_add(scratch))
        .ok_or("E_LIMIT: bounded Motion study live memory")?)?;
    let mut chain=Vec::new();chain.try_reserve_exact(links.len())?;
    for l in links{
        b.charge(160,c)?;
        chain.push(Link{length:positive(&l["lengthMetres"])?,rest:number(&l["restDirectionRadians"])?,gain:number(&l["driverGain"])?,
            radius:positive(&l["radiusPixels"])?,color:color(&l["rgba"])?,marker:positive(&l["markerRadiusPixels"])?,
            marker_color:color(&l["markerRgba"])?});
    }
    if !chain.iter().any(|l|l.gain!=0.){return Err("E_BINDING: rendered demonstration needs an actual enrolled Motion channel".into());}
    let origin=xy(&v["originPixels"])?;
    let ppm=positive(&v["pixelsPerMetre"])?;
    let background=color(&v["backgroundRgba"])?;
    let root_marker=positive(&v["rootMarkerRadiusPixels"])?;
    let root_color=color(&v["rootMarkerRgba"])?;
    let mut output=Vec::new();output.try_reserve_exact(angles.len())?;
    let mut nodes=Vec::<XY>::new();nodes.try_reserve_exact(chain.len()+1)?;
    for angle in angles{
        b.charge(u64::try_from(w.checked_mul(h).ok_or("E_LIMIT: study frame extent")?)?,c)?;
        let q=number(angle)?;
        let mut frame=vec![0;byte_extent(&[w,h,4])?];
        for p in frame.chunks_exact_mut(4){p.copy_from_slice(&background);}
        nodes.clear();nodes.push(origin);
        let mut a=origin;let mut yaw=0.0;
        for l in &chain{
            b.charge(128,c)?;
            yaw+=l.rest+l.gain*q;
            let z=[a[0]+ppm*l.length*libm::cos(yaw),a[1]-ppm*l.length*libm::sin(yaw)];
            stroke(&mut frame,w,h,a,z,l.radius,l.color,b,c)?;
            nodes.push(z);a=z;
        }
        stroke(&mut frame,w,h,origin,origin,root_marker,root_color,b,c)?;
        for (link,&marker) in chain.iter().zip(nodes.iter().skip(1)){
            stroke(&mut frame,w,h,marker,marker,link.marker,link.marker_color,b,c)?;
        }
        output.push(frame);
    }
    drop((chain,nodes));b.release(scratch);
    Ok((output,w,h))
}

#[cfg(test)]
mod future_owned_study{
    use super::*;
    use serde_json::json;

    #[test]
    fn actual_planar_loop_is_generated_from_kinematic_geometry_and_refuses_clipped_pose(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<28);
        let r=|n,d|json!({"numerator":n,"denominator":d});
        let white=[255,255,255,255];
        let first=json!({"lengthMetres":0.30,"restDirectionRadians":0.,"driverGain":0.,"radiusPixels":1.,
            "rgba":[0,0,0,255],"markerRadiusPixels":2.,"markerRgba":[0,60,220,255]});
        let second=json!({"lengthMetres":0.30,"restDirectionRadians":0.,"driverGain":1.,"radiusPixels":1.,
            "rgba":[0,0,0,255],"markerRadiusPixels":2.,"markerRgba":[230,20,50,255]});
        let policy=json!({"schema":"asterion.codec/1","format":"apng","input":"media","plays":0,
            "layout":"independently-registered-planar-rotation-study","maximumStudyPixels":10000,"maximumStudyFrames":6});
        let mut image=json!({"media":{"schema":"asterion.native-motion-planar-study/1","width":70,"height":40,
            "originPixels":[9.5,20.5],"pixelsPerMetre":85.,"backgroundRgba":white,"rootMarkerRadiusPixels":2.,
            "rootMarkerRgba":[0,220,60,255],"links":[first,second],"angles":[0.,0.1,0.,-0.1]},
            "durations":[r(1,2),r(1,2),r(1,2),r(1,2)]});
        let (frames,w,_)=raster(&policy,&image["media"],&mut b,&c).unwrap();
        let marker=|frame:usize,x:usize,y:usize|&frames[frame][(y*w+x)*4..(y*w+x)*4+4];
        assert_eq!(marker(0,60,20),[230,20,50,255]);
        assert_eq!(marker(1,60,18),[230,20,50,255]);
        assert_eq!(marker(3,60,22),[230,20,50,255]);
        assert_ne!(frames[1],frames[3]);
        let encoded=super::super::encode(&policy,&image,&mut b,&c).unwrap();
        assert_eq!(encoded["mime"],"image/apng");
        image["media"]["originPixels"]=json!([30.,20.]);
        assert!(super::super::encode(&policy,&image,&mut b,&c).is_err());
    }
}
