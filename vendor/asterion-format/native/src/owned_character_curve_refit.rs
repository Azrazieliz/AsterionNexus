//! Independent verification of a proposed native curve over a measured
//! raster-lattice path. The fitter is file-owned; this observer checks actual
//! controls, actual interpreted native rasters, and unsupported visibility.
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

type Point=[f64;2];
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual bounded Character curve fixture extent")?)?)}
fn point(v:&Value)->Result<Point>{
    let a=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual native contour coordinate")?;
    let scalar=|i:usize|a[i].as_f64().filter(|v|v.is_finite()&&v.abs()<=1e8).ok_or("E_TYPE: finite actual contour coordinate");
    Ok([scalar(0)?,scalar(1)?])
}
fn sample(v:&Value,width:usize,height:usize)->Result<[usize;2]>{
    let p=v.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual observed raster cell")?;
    let q=[count(&p[0])?,count(&p[1])?];
    if q[0]>=width||q[1]>=height{return Err("E_SCOPE: original observed contour cell is outside its measured canvas".into());}
    Ok(q)
}
#[derive(Clone,Copy)]
struct Arc{start:Point,end:Point,low:Point,high:Point,monotone:[bool;2]}
fn arc(start:Point,end:Point,control:[Point;2])->Option<Arc>{
    if start==end{return None;}
    let all=[start,control[0],control[1],end];
    let low=std::array::from_fn(|k|all.iter().map(|p|p[k]).fold(f64::INFINITY,f64::min));
    let high=std::array::from_fn(|k|all.iter().map(|p|p[k]).fold(f64::NEG_INFINITY,f64::max));
    let monotone=std::array::from_fn(|k|{
        (start[k]<end[k]&&all.windows(2).all(|pair|pair[0][k]<=pair[1][k]))
            ||(start[k]>end[k]&&all.windows(2).all(|pair|pair[0][k]>=pair[1][k]))
    });
    monotone.iter().any(|v|*v).then_some(Arc{start,end,low,high,monotone})
}
fn geometry(baseline:&[Point],candidate:&Value,closed:bool,max_commands:usize,max_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<(usize,usize)>>{
    let commands=candidate["commands"].as_array().filter(|v|v.len()>=2&&v.len().saturating_sub(1)<=max_commands)
        .ok_or("E_LIMIT: actual proposed native curve command extent")?;
    if commands[0]["op"]!="move"||point(&commands[0]["point"])?!=baseline[0]{return Ok(None);}
    let mut arcs=Vec::<Arc>::new();let mut retained_arcs=Vec::<Arc>::new();let mut cursor=0usize;let mut cubics=0usize;
    let retained=|p:Point|p.map(|v|f64::from(v as f32));
    for command in &commands[1..]{
        b.charge(64,c)?;let end=point(&command["point"])?;
        let index=baseline[cursor+1..].iter().position(|v|*v==end).map(|p|p+cursor+1);
        let Some(index)=index else{return Ok(None);};
        let start=baseline[cursor];cursor=index;
        let points=match command["op"].as_str(){
            Some("line")=>[start,end],
            Some("cubic")=>{cubics+=1;[point(&command["control1"])?,point(&command["control2"])?]},
            _=>return Err("E_TYPE: actual refit accepts only an explicit move followed by native line/cubic segments".into()),
        };
        let Some(value)=arc(start,end,points)else{return Ok(None);};
        let Some(same)=arc(retained(start),retained(end),points.map(retained))else{return Ok(None);};
        arcs.push(value);retained_arcs.push(same);
    }
    if cursor!=baseline.len()-1||cubics==0||closed!=(arcs[0].start==arcs.last().ok_or("E_TYPE: actual candidate contour")?.end){return Ok(None);}
    let mut pairs=0usize;
    let separate=|a:Arc,z:Arc,neighbor:Option<Point>|if let Some(at)=neighbor{
        // The one strictly monotone arc with this extremum can occupy the
        // common supporting line only at its fixed shared endpoint.
        (0..2).any(|k|(a.monotone[k]||z.monotone[k])&&
            (a.high[k]==at[k]&&z.low[k]==at[k]||z.high[k]==at[k]&&a.low[k]==at[k]))
    }else{(0..2).any(|k|a.high[k]<z.low[k]||z.high[k]<a.low[k])};
    for i in 0..arcs.len(){for j in i+1..arcs.len(){
        b.charge(64,c)?;
        let Some(next)=pairs.checked_add(1).filter(|n|*n<=max_pairs)else{return Ok(None);};
        pairs=next;
        let a=arcs[i];let z=arcs[j];
        let neighbor=if j==i+1{Some(a.end)}else if closed&&i==0&&j+1==arcs.len(){Some(a.start)}else{None};
        if !separate(a,z,neighbor)||!separate(retained_arcs[i],retained_arcs[j],neighbor.map(retained)){return Ok(None);}
    }}
    Ok(Some((cubics,pairs)))
}
fn render(path:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,u64)>{
    b.charge(0,c)?;
    let data=crate::native_program::value_bytes(path,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    let memory=data.checked_mul(2).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: actual contour canvas metadata")?;
    b.reserve(memory)?;b.charge(data,c)?;
    let raster=json!({"width":width,"height":height,"paths":[path]});
    let none=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{Err("E_PERMISSION: isolated curve verifier resolves no ambient assets".into())};
    let mut work=0;
    let result=crate::neutral_view::rasterize_illustration_observed(&raster,Some([width,height]),&none,c,
        b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
    b.charge(work,c)?;
    let (image,peak)=result?;
    let bytes=u64::try_from(image.as_raw().capacity())?;
    if image.dimensions()!=(width,height)||bytes>peak{return Err("E_INTEGRITY: independent curve raster retained an invalid canvas".into());}
    b.reserve(peak)?;
    drop(raster);
    b.release((peak-bytes).checked_add(memory).ok_or("E_LIMIT: released contour preview workspace")?);
    Ok((image,bytes))
}
fn digital_topology(image:&RgbaImage,width:usize,height:usize,b:&mut Budget,c:&AtomicBool)->Result<[usize;2]>{
    let count=width.checked_mul(height).ok_or("E_LIMIT: actual sampled raster topology")?;
    let bytes=u64::try_from(count)?.checked_mul(12).ok_or("E_LIMIT: actual mask topology flood workspace")?;
    b.reserve(bytes)?;
    let mut seen=vec![false;count];let mut queued=Vec::new();queued.try_reserve_exact(count)?;
    let mut foreground=0usize;let mut holes=0usize;
    for i in 0..count{
        b.charge(4,c)?;
        if seen[i]{continue;}
        let active=image.as_raw()[4*i+3]>0;
        seen[i]=true;queued.push(i);let mut boundary=false;
        while let Some(p)=queued.pop(){
            b.charge(24,c)?;
            let x=p%width;let y=p/width;
            boundary|=x==0||y==0||x+1==width||y+1==height;
            for dy in -1isize..=1{for dx in -1isize..=1{
                if dx==0&&dy==0||!active&&dx!=0&&dy!=0{continue;}
                let Some(x)=x.checked_add_signed(dx).filter(|n|*n<width)else{continue;};
                let Some(y)=y.checked_add_signed(dy).filter(|n|*n<height)else{continue;};
                let j=y*width+x;
                if !seen[j]&&(image.as_raw()[4*j+3]>0)==active{seen[j]=true;queued.push(j);}
            }}
        }
        if active{foreground+=1;}else if !boundary{holes+=1;}
    }
    drop(queued);drop(seen);b.release(bytes);Ok([foreground,holes])
}
fn near(other:&RgbaImage,[x,y]:[usize;2],width:usize,height:usize,dist:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let lo=[x.saturating_sub(dist),y.saturating_sub(dist)];
    let hi=[(x+dist).min(width-1),(y+dist).min(height-1)];
    for y in lo[1]..=hi[1]{
        b.charge(u64::try_from(hi[0]-lo[0]+1)?,c)?;
        for x in lo[0]..=hi[0]{if other.get_pixel(x as u32,y as u32).0[3]>0{return Ok(true);}}
    }
    Ok(false)
}
pub(super) fn verify(request:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let policy=&request["policy"];let source=request["actualSourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|matches!(c,b'0'..=b'9'|b'a'..=b'f')))
        .ok_or("E_EVIDENCE: exact original known target source digest for curve refit")?;
    if policy["schema"]!="asterion.character-observed-contour-refit-policy/1"{return Err("E_SCOPE: actual signed observed curve verification profile".into());}
    let w=usize::try_from(width)?;let h=usize::try_from(height)?;
    let max_pixels=count(&policy["maximumRasterPixels"])?;
    let count_=w.checked_mul(h).filter(|v|*v>0&&*v<=max_pixels).ok_or("E_LIMIT: actual curve verification canvas extent")?;
    let max_commands=count(&policy["maximumCurvedCommands"])?;let max_pairs=count(&policy["maximumGeometryPairs"])?;
    let radius=count(&policy["maximumRasterDisplacementPixels"])?;
    if !(1..=1024).contains(&max_commands)||max_pairs==0||max_pairs>1024*1024||radius>3{
        return Err("E_LIMIT: exact archived curve refinement verification resources".into());
    }
    let old=&request["baseline"];let candidate=&request["candidate"];
    let result=b.with_live_scope(|b|->Result<Value>{
        let fail=|status:&str|json!({"state":status,"complete":false,"actualSourceSha256":source,"canonicalMutation":false});
        let closed=old["closed"].as_bool().ok_or("E_TYPE: original observed contour topology")?;
        // Independently verify the renderer-visible paint contract, not just
        // the descriptive contour fields. Geometry-only refinement cannot
        // change widths, ink, visibility, caps, opacity or add a fill.
        let paint=["stroke","strokeColor","strokeWidth","width","linecap","linejoin","miterlimit","included","visible","opacity","fillRule"];
        if candidate["closed"].as_bool()!=Some(closed)||paint.iter().any(|field|candidate.get(*field)!=old.get(*field))
            ||candidate["id"]!=old["id"]||[old,candidate].iter().any(|path|path.get("fill").is_some()||path.get("widths").is_some()||path.get("polygon").is_some())
            ||old.get("commands").is_some()||candidate.get("points").is_some()||old["derivedFromPrototype"]!=false{
            return Ok(fail("unavailable-changed-observed-contour-topology-or-stroke"));
        }
        let source_points=old["points"].as_array().filter(|v|v.len()>=2&&v.len()<=max_commands+1)
            .ok_or("E_TYPE: exact measured source raster contour points")?;
        let mut baseline=source_points.iter().map(point).collect::<Result<Vec<_>>>()?;
        if closed{baseline.push(baseline[0]);}
        let witnesses=old["observedRasterInterfaces"].as_array().filter(|v|v.len()+1==baseline.len())
            .ok_or("E_EVIDENCE: exact independently observed boundary interface incidence")?;
        b.reserve(u64::try_from(count_)?.checked_add(u64::try_from(witnesses.len())?.checked_mul(320).ok_or("E_LIMIT: contour witness workspace")?)
            .ok_or("E_LIMIT: actual visible sample domain map")?)?;
        let mut admitted=vec![false;count_];
        for (i,witness) in witnesses.iter().enumerate(){
            b.charge(64,c)?;
            let a=point(&witness["from"])?;let z=point(&witness["to"])?;
            if a!=baseline[i]||z!=baseline[i+1]{return Err("E_INTEGRITY: candidate source path is not a continuous sequence of observed contour interfaces".into());}
            let cells=witness["insideAndAdjacentPixels"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: actual incident pixels of observed interface")?;
            let [inside,outside]=[sample(&cells[0],w,h)?,sample(&cells[1],w,h)?];
            let [x,y]=a;let delta=[z[0]-x,z[1]-y];
            let expected=if delta==[1.,0.]{[[x,y],[x,y-1.]]}else if delta==[0.,1.]{[[x-1.,y],[x,y]]}
                else if delta==[-1.,0.]{[[x-1.,y-1.],[x-1.,y]]}else if delta==[0.,-1.]{[[x,y-1.],[x-1.,y-1.]]}
                else{return Err("E_INTEGRITY: actual witnessed interface is not exactly one observed lattice edge".into());};
            let realized=[inside,outside].map(|p|p.map(|v|v as f64));
            if expected!=realized{return Err("E_INTEGRITY: actual lattice edge and visible cell coverage disagree".into());}
            for p in [inside,outside]{admitted[p[1]*w+p[0]]=true;}
        }
        let Some((cubics,pairs))=geometry(&baseline,candidate,closed,max_commands,max_pairs,b,c)?else{
            return Ok(fail("unavailable-exact-endpoint-or-continuous-nonintersection-proof"));
        };
        let (original,original_bytes)=render(old,width,height,b,c)?;
        let (refined,refined_bytes)=render(candidate,width,height,b,c)?;
        let first=digital_topology(&original,w,h,b,c)?;let second=digital_topology(&refined,w,h,b,c)?;
        if first[0]==0||first!=second{return Ok(fail("unavailable-independent-native-raster-topology-changed"));}
        for y in 0..h{
            b.charge(u64::try_from(w)?.checked_mul(16).ok_or("E_LIMIT: actual independent contour coverage work")?,c)?;
            for x in 0..w{
                let [a,z]=[original.get_pixel(x as u32,y as u32).0[3],refined.get_pixel(x as u32,y as u32).0[3]];
                if !admitted[y*w+x]&&z>a{return Ok(fail("unavailable-curve-enters-undetermined-source-coverage"));}
                if a>0&&!near(&refined,[x,y],w,h,radius,b,c)?||z>0&&!near(&original,[x,y],w,h,radius,b,c)?{
                    return Ok(fail("unavailable-bidirectional-visible-raster-distance-exceeded"));
                }
            }
        }
        drop(original);drop(refined);b.release(original_bytes.checked_add(refined_bytes).ok_or("E_LIMIT: contour rasters release")?);
        Ok(json!({"state":"independently-rerasterized-observed-curve","complete":true,"canonicalMutation":false,
            "actualSourceSha256":source,"rasterTopology":{"visibleComponents":first[0],"holes":first[1]},"exactSourceEndpointClosure":closed,
            "verifiedObservedInterfaces":witnesses.len(),"independentlyCheckedCurvePairs":pairs,"actualCubicSegments":cubics,
            "curveSeparationVerifiedInNativeAndRendererPrecision":true,
            "maximumBidirectionalRasterDisplacementPixels":radius,"newPaintInUndeterminedSourceCells":false,
            "noHiddenCompletion":true,"scope":"same-original spatial heldback interface samples plus independent native rerasterization; no subpixel truth or new capture claim"}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn sample_request()->Value{
        // A visible horizontal open interface with observed cells on its two
        // sides, no hidden endpoint extrapolation, and a slight genuine bend.
        let points=(1..=7).map(|x|json!([x,3])).collect::<Vec<_>>();
        let witnesses=(1..7).map(|x|json!({"from":[x,3],"to":[x+1,3],"insideAndAdjacentPixels":[[x,3],[x,2]]})).collect::<Vec<_>>();
        json!({"actualSourceSha256":"a".repeat(64),"policy":{"schema":"asterion.character-observed-contour-refit-policy/1",
            "maximumCurvedCommands":32,"maximumRasterPixels":256,"maximumGeometryPairs":128,"maximumRasterDisplacementPixels":1},
            "baseline":{"id":"visible-open","stroke":"#ffffffff","strokeWidth":1.0,"linecap":"butt","closed":false,"points":points,
                "observedRasterInterfaces":witnesses,"derivedFromPrototype":false},
            "candidate":{"id":"visible-open","stroke":"#ffffffff","strokeWidth":1.0,"linecap":"butt","closed":false,"commands":[
                {"op":"move","point":[1,3]},{"op":"line","point":[2,3]},
                {"op":"cubic","control1":[3,3.10],"control2":[5,3.20],"point":[6,3]},{"op":"line","point":[7,3]}]}})
    }
    #[test]
    fn actual_native_cubic_preserves_measured_open_interfaces_and_rerasterized_topology(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let source=sample_request();
        let reply=verify(&source,10,8,&mut b,&c).unwrap();
        assert_eq!(reply["complete"],true,"{reply}");
        assert_eq!(reply["actualCubicSegments"],1);
        assert_eq!(reply["exactSourceEndpointClosure"],false);
        assert_eq!(reply["verifiedObservedInterfaces"],6);
        let mut endpoints=source.clone();
        endpoints["candidate"]["commands"][3]["point"]=json!([8,3]);
        assert_eq!(verify(&endpoints,10,8,&mut b,&c).unwrap()["complete"],false);
        let mut outside=source.clone();
        outside["candidate"]["commands"][2]["control1"]=json!([3,5]);
        outside["candidate"]["commands"][2]["control2"]=json!([5,5]);
        assert_eq!(verify(&outside,10,8,&mut b,&c).unwrap()["complete"],false);
    }
    #[test]
    fn actual_refinement_cannot_change_renderer_visible_paint(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        for(field,value)in [("width",json!(6)),("strokeColor",json!("#ff0000")),("opacity",json!(0.5)),("linecap",json!("round")),("included",json!(false)),("widths",json!([1,1,1,1]))]{
            let mut source=sample_request();source["candidate"][field]=value;
            assert_eq!(verify(&source,10,8,&mut b,&c).unwrap()["complete"],false,"{field}");
        }
    }
    #[test]
    fn revisiting_a_native_interface_or_changing_closure_is_not_supported(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let mut source=sample_request();
        source["candidate"]["commands"][2]["control1"]=json!([6,3]);
        source["candidate"]["commands"][2]["control2"]=json!([0,3]);
        assert_eq!(verify(&source,10,8,&mut b,&c).unwrap()["complete"],false);
        let mut source=sample_request();
        source["candidate"]["closed"]=json!(true);
        assert_eq!(verify(&source,10,8,&mut b,&c).unwrap()["complete"],false);
        source["candidate"]["closed"]=json!(false);
        source["baseline"]["observedRasterInterfaces"][0]["insideAndAdjacentPixels"][0]=json!([1,4]);
        assert!(verify(&source,10,8,&mut b,&c).is_err());
    }
}
