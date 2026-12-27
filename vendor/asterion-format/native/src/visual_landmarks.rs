//! Sparse local witnesses in original pixel coordinates. Correspondence
//! requires reciprocal descriptor separation and one jointly supported
//! geometric transform. No isolated corner can establish an identity.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
#[path="visual_landmark_affine.rs"]mod affine;
#[path="visual_landmark_polar.rs"]pub(crate) mod polar;
#[path="visual_landmark_chromatic.rs"]pub(crate) mod chromatic;

pub(crate) fn detect(pixels:&[[f64;5]],stride:usize,origin:[usize;2],core:[usize;4],extent:[usize;2],
                     b:&mut Budget<'_>)->Result<Value>{
    let [x,y,w,h]=core;
    let [width,height]=extent;
    let mut peaks:[Option<(f64,usize,usize)>;16]=[None;16];
    for j in y.max(4)..(y+h).min(height.saturating_sub(4)){
        b.charge(w as u64*410,0)?;
        for i in x.max(4)..(x+w).min(width.saturating_sub(4)){
            let center=(j-origin[1])*stride+i-origin[0];
            let mut a=0.;let mut z=0.;let mut cross=0.;
            for dy in [-2isize,0,2]{for dx in [-2isize,0,2]{
                let k=(center as isize+dy*stride as isize+dx)as usize;
                let gx=pixels[k+1][3]-pixels[k-1][3];
                let gy=pixels[k+stride][3]-pixels[k-stride][3];
                a+=gx*gx;z+=gy*gy;cross+=gx*gy;
            }}
            let response=(a*z-cross*cross)/(a+z+1e-12);
            let slot=4*(4*(j-y)/h)+4*(i-x)/w;
            if response<0.0004||peaks[slot].is_some_and(|(score,_,_)|score>=response){continue}
            // Suppress features touching unobserved, transparent samples.
            if (-4isize..=4).any(|dy|{
                let k=(center as isize+dy*stride as isize)as usize;
                pixels[k-4..=k+4].iter().any(|v|v[4]<0.99)
            }){continue}
            peaks[slot]=Some((response,i,j));
        }
    }
    let mut points=Vec::new();
    for (response,i,j) in peaks.into_iter().flatten(){
        b.charge(16384,0)?;
        let center=(j-origin[1])*stride+i-origin[0];
        let at=|n:usize|{
            let k=center+(n/7)*stride+n%7-3*stride-3;
            4.*pixels[k][3]+pixels[k-1][3]+pixels[k+1][3]+pixels[k-stride][3]+pixels[k+stride][3]
        };
        // Fixed comparison locations, no dependence on traversal order.
        let mut bits=0u64;let mut seq=0x9e3779b9u32;
        let mut location=||{seq^=seq<<13;seq^=seq>>17;seq^=seq<<5;seq as usize%49};
        for k in 0..64{
            let u=location();let mut v=location();
            if u==v{v=(v+24)%49;}
            if at(u)>at(v){bits|=1u64<<k}
        }
        if (10..=54).contains(&bits.count_ones()){
            let polar=polar::signature(|dx,dy|pixels[(center as isize+dy*stride as isize+dx)as usize][3]);
            let mut row=json!([i,j,format!("{bits:016x}"),response]);if let Some(value)=polar{row.as_array_mut().unwrap().push(value.value());}
            points.push(row);
        }
    }
    Ok(Value::Array(points))
}

/// Original source chromatic corners. This second family is collected
/// only in the remaining real survey grant and never replaces luma rows.
pub(crate) fn detect_chromatic(pixels:&[[f64;5]],stride:usize,origin:[usize;2],core:[usize;4],extent:[usize;2],
                     b:&mut Budget<'_>)->Result<Value>{
    let [x,y,w,h]=core;let [width,height]=extent;
    let work=(w as u64).saturating_mul(h as u64).saturating_mul(900).saturating_add(16*16384);
    if work>b.limits.work.saturating_sub(b.work){return Ok(json!([]))}
    let mut peaks:[Option<(f64,usize,usize)>;16]=[None;16];
    for j in y.max(4)..(y+h).min(height.saturating_sub(4)){
        b.charge(w as u64*900,0)?;
        for i in x.max(4)..(x+w).min(width.saturating_sub(4)){
            let center=(j-origin[1])*stride+i-origin[0];
            let at=|dx:isize,dy:isize|{let p=pixels[(center as isize+dy*stride as isize+dx)as usize];chromatic::opponent([p[0],p[1],p[2]])};
            let response=chromatic::response(at);let slot=4*(4*(j-y)/h)+4*(i-x)/w;
            if response<0.0004||peaks[slot].is_some_and(|(score,_,_)|score>=response){continue}
            if (-4isize..=4).any(|dy|{let k=(center as isize+dy*stride as isize)as usize;pixels[k-4..=k+4].iter().any(|v|v[4]<0.99)}){continue}
            peaks[slot]=Some((response,i,j));
        }
    }
    let mut points=Vec::new();
    for (response,i,j) in peaks.into_iter().flatten(){
        b.charge(16384,0)?;let center=(j-origin[1])*stride+i-origin[0];
        let stencil=chromatic::stencil(|dx,dy|{let p=pixels[(center as isize+dy*stride as isize+dx)as usize];chromatic::opponent([p[0],p[1],p[2]])});
        let bits=chromatic::brief(&stencil);
        if let Some(signature)=polar::signature(|dx,dy|stencil[((dy+4)*9+dx+4)as usize]){
            points.push(json!([i,j,format!("{bits:016x}"),response,signature.value()]));
        }
    }
    Ok(json!(points))
}
#[derive(Clone,Copy)]
struct Point{x:f64,y:f64,bits:u64,polar:Option<polar::Polar>}
fn parse(row:&Value)->Result<Vec<Point>>{
    if row.get("landmarks").is_none(){return Ok(vec![])}
    let list=row["landmarks"].as_array().filter(|v|v.len()<=48).ok_or("E_SHAPE: landmark list")?;
    let mut points=Vec::new();
    for item in list{
        let axis=|k:usize,key:&str|item[k].as_u64().filter(|v|*v<row[key].as_u64().unwrap_or(0)&&*v<=1048576)
            .map(|v|v as f64).ok_or("E_FRAME: landmark location");
        let text=item[2].as_str().filter(|v|v.len()==16).ok_or("E_TYPE: landmark descriptor")?;
        points.push(Point{x:axis(0,"width")?,y:axis(1,"height")?,bits:u64::from_str_radix(text,16)?,polar:polar::Polar::parse(&item[4])?});
    }
    Ok(points)
}
// Only angular comparison sees these incompletely visible stencils. Fixed
// BRIEF/rigid/affine matches never receive placeholder comparison bits.
fn parse_partial_angular(row:&Value)->Result<Vec<Point>>{
    let Some(list)=row.get("partialAngularLandmarks")else{return Ok(vec![])};
    let list=list.as_array().filter(|v|v.len()<=48).ok_or("E_SHAPE: partial angular landmark roster")?;
    let mut points=Vec::new();let mut seen=std::collections::BTreeSet::new();
    for item in list{
        let axis=|k:usize,key:&str|item[k].as_u64().filter(|v|*v<row[key].as_u64().unwrap_or(0)).ok_or("E_FRAME: partial angular original location");
        let x=axis(0,"width")?;let y=axis(1,"height")?;
        if !seen.insert((x,y)){return Err("E_INTEGRITY: repeated partial angular location".into());}
        let descriptor=polar::Polar::parse(&item[2])?.ok_or("E_EVIDENCE: partial angular comparison")?;
        points.push(Point{x:x as f64,y:y as f64,bits:0,polar:Some(descriptor)});
    }Ok(points)
}
fn parse_scaled_angular(row:&Value,level:&Value)->Result<Vec<Point>>{
    let scale=level["scale"].as_u64().filter(|n|*n>=2&&n.is_power_of_two()).ok_or("E_FRAME: actual dyadic landmark scale")?;
    let w=row["width"].as_u64().ok_or("E_FRAME: original width")?;
    let h=row["height"].as_u64().ok_or("E_FRAME: original height")?;
    if level["width"].as_u64()!=Some(w/scale)||level["height"].as_u64()!=Some(h/scale){return Err("E_FRAME: exact source scale dimensions".into())}
    let rows=level["landmarks"].as_array().filter(|v|v.len()<=48).ok_or("E_SHAPE: scaled angular roster")?;
    let mut points=Vec::new();let mut seen=std::collections::BTreeSet::new();
    for item in rows{
        let axis=|k:usize,n:u64|item[k].as_u64().filter(|v|*v<n/scale).ok_or("E_FRAME: actual scale point");
        let x=axis(0,w)?;let y=axis(1,h)?;
        if !seen.insert((x,y)){return Err("E_INTEGRITY: repeated scaled angular location".into())}
        let polar=polar::Polar::parse(&item[2])?.ok_or("E_EVIDENCE: actual scaled angular descriptor")?;
        // The observed point is the centre of an exact source-pixel block.
        // No physical subpixel detail or fixed BRIEF bits are inferred.
        let center=|v:u64|v as f64*scale as f64+(scale-1)as f64*0.5;
        points.push(Point{x:center(x),y:center(y),bits:0,polar:Some(polar)});
    }
    Ok(points)
}
fn nearest(p:Point,q:&[Point])->Option<usize>{
    let (mut d,mut runner,mut id)=(65,65,0);
    for (i,t) in q.iter().enumerate(){
        let n=(p.bits^t.bits).count_ones();
        if n<d{runner=d;d=n;id=i}else if n<runner{runner=n}
    }
    (d<=12&&d+4<=runner&&d*4<=runner*3).then_some(id)
}
fn register(a:&[Point],z:&[Point],b:&mut Budget<'_>)->Result<Vec<(usize,usize)>>{
    if a.len()<4||z.len()<4{return Ok(vec![])}
    b.charge((a.len()*z.len()*42)as u64,0)?;
    let reverse=z.iter().map(|&q|nearest(q,a)).collect::<Vec<_>>();
    let pairs=a.iter().enumerate().filter_map(|(i,&p)|{
        nearest(p,z).filter(|&j|reverse[j]==Some(i)).map(|j|(i,j))
    }).collect::<Vec<_>>();
    if pairs.len()<4{return Ok(vec![])}
    let mut best=Vec::new();
    let mut tied=false;
    for (k,&(i,j)) in pairs.iter().enumerate(){
        b.charge(((pairs.len()-k)*pairs.len()*64)as u64,0)?;
        for &(m,n) in &pairs[k+1..]{
            let dx=a[m].x-a[i].x;let dy=a[m].y-a[i].y;
            let tx=z[n].x-z[j].x;let ty=z[n].y-z[j].y;
            let d=dx*dx+dy*dy;
            if d<144.{continue}
            let u=(tx*dx+ty*dy)/d;let v=(ty*dx-tx*dy)/d;
            // The same subject may be rendered at a completely different
            // original resolution. A finite nonzero scale supported by the
            // actual reciprocal geometry is meaningful; a fixed 0.5x–2x
            // pixel scale band is not identity evidence.
            let scale2=u*u+v*v;
            if !scale2.is_finite()||scale2<=f64::MIN_POSITIVE{continue}
            let mut support=Vec::new();
            let mut area=0f64;
            for &(s,t) in &pairs{
                let x=a[s].x-a[i].x;let y=a[s].y-a[i].y;
                let rx=u*x-v*y+z[j].x-z[t].x;let ry=v*x+u*y+z[j].y-z[t].y;
                // Permit localization uncertainty in both originals. The
                // residual is expressed in target pixels; source-pixel
                // uncertainty transforms with the measured source scale.
                if rx*rx+ry*ry<=9.*scale2.max(1.){
                    support.push((s,t));
                    area=area.max((x*dy-y*dx).abs());
                }
            }
            if area<64.||area*scale2<64.||support.len()<4{continue}
            if support.len()>best.len(){best=support;tied=false}
            else if support.len()==best.len()&&support!=best{tied=true}
        }
    }
    Ok(if tied{Vec::new()}else{best})
}

fn relative_lengths(a:&[Point],z:&[Point],core:&[(usize,usize)],b:&mut Budget<'_>)
    ->Result<Vec<((usize,usize),f64)>>{
    if core.len()<4{return Ok(Vec::new())}
    b.charge((a.len()*z.len()*128+a.len()*a.len()*128)as u64,0)?;
    let len=|p:Point,q:Point|libm::sqrt((p.x-q.x).powi(2)+(p.y-q.y).powi(2));
    let mut scales=Vec::new();
    for (t,&(i,j)) in core.iter().enumerate(){
        for &(k,l) in &core[t+1..]{
            let d=len(a[i],a[k]);
            if d>=20.{scales.push(len(z[j],z[l])/d);}
        }
    }
    if scales.len()<2{return Ok(Vec::new())}
    scales.sort_by(f64::total_cmp);
    let scale=scales[scales.len()/2];
    if !scale.is_finite()||scale<=f64::MIN_POSITIVE{return Ok(Vec::new())}
    let reverse=z.iter().map(|&p|nearest(p,a)).collect::<Vec<_>>();
    let mut links=Vec::new();
    let ids=a.iter().enumerate().map(|(i,&p)|nearest(p,z).filter(|&j|reverse[j]==Some(i))).collect::<Vec<_>>();
    for (i,&j) in ids.iter().enumerate(){
        let Some(j)=j else{continue};
        for k in i+1..a.len(){
            let Some(l)=ids[k]else{continue};
            let d=len(a[i],a[k]);
            if d>=20.{links.push(((i,k),len(z[j],z[l])/(d*scale)));}
        }
    }
    Ok(links)
}
fn recurring_chart(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Value>{
    // Prefer the earliest supported chart so appending another view does
    // not silently move all coordinates to a new reference system.
    let mut strain=std::collections::BTreeMap::<(usize,usize),Vec<f64>>::new();
    let mut base:Option<(usize,Vec<Point>)>=None;let mut counts=Vec::new();let mut supporting=Vec::new();
    for &i in distinct{
        let points=parse(&rows[i])?;
        if points.len()<4{continue}
        if let Some((_,ref anchor))=base{
            let hits=register(anchor,&points,b)?;
            if !hits.is_empty(){
                // Normalize pair lengths by a robust frame scale. Retain
                // mutual descriptor matches outside the rigid inlier set
                // so their changing relationships remain observable.
                let pairs=relative_lengths(anchor,&points,&hits,b)?;
                for (edge,value) in pairs{strain.entry(edge).or_default().push(value);}
                for (k,_) in hits{counts[k]+=1usize}
                supporting.push(i);
            }
        }else{counts=vec![0usize;points.len()];base=Some((i,points));}
    }
    let Some((i,_))=base else{return Ok(Value::Null)};
    let row=&rows[i];
    let stable=counts.iter().enumerate().filter(|(_,count)|**count>=2)
        .map(|(k,_)|row["landmarks"][k].clone()).collect::<Vec<_>>();
    if stable.len()<4{return Ok(Value::Null)}
    let index=counts.iter().enumerate().filter(|(_,count)|**count>=2)
        .enumerate().map(|(id,(k,_))|(k,id)).collect::<std::collections::BTreeMap<_,_>>();
    let mut links=Vec::new();
    for ((a,z),mut ratios) in strain{
        let (Some(i),Some(j))=(index.get(&a),index.get(&z))else{continue};
        if ratios.len()<3{continue}
        ratios.sort_by(f64::total_cmp);
        let trim=ratios.len()/10;
        let l=ratios[trim];let h=ratios[ratios.len()-1-trim];
        links.push(json!([i,j,l,h,ratios.len()]));
    }
    Ok(json!({"deformation":links,"reference":row["sha256"],"width":row["width"],"height":row["height"],"landmarks":stable,
        "supportingViews":supporting.iter().map(|i|&rows[*i]["sha256"]).collect::<Vec<_>>()}))
}
// Disjoint actual survey originals are the source unit here, not pixels
// or a synthetic style transformation. This atlas is a positive-view
// geometric support mechanism, not independent identity calibration.
const ATLAS:&str="asterion.character-landmark-atlas/1";
fn held(root:&str)->bool{root.as_bytes().first().is_some_and(|v|matches!(*v,b'0'|b'4'|b'8'|b'c'))}
fn root(row:&Value)->Result<&str>{let v=crate::operative::field(row,"sha256")?;let _:crate::neutral::Digest=v.parse()?;Ok(v)}
fn match_work(a:usize,z:usize)->u64{
    let p=a.min(z)as u64;let a=a as u64;let z=z as u64;
    // Upper-bound actual descriptor verification, joint hypotheses,
    // deformation measurements and their retained witness projection.
    a*z*170+a*a*128+p*p*(p+1)*32+((a+z)*128)+8192
}
fn chart_work(counts:&[usize],anchor:usize,views:&[usize])->u64{
    views.iter().filter(|&&i|i!=anchor).map(|&i|match_work(counts[anchor],counts[i])).fold(0,u64::saturating_add)
}
fn aligned(value:&Value)->usize{value["aligned"].as_array().map_or(0,Vec::len)}
fn evidence_key(value:&Value)->(usize,std::cmp::Reverse<u64>,u64){
    (aligned(value),std::cmp::Reverse(value["outside"].as_u64().unwrap_or(u64::MAX)),value["rigidPairs"].as_u64().unwrap_or(0))
}
fn atlas(rows:&[Value],distinct:&[usize],legacy:&Value,b:&mut Budget<'_>)->Result<Option<(Vec<Value>,Value)>>{
    let mut train=Vec::new();let mut test=Vec::new();let mut counts=vec![0usize;rows.len()];
    let mut roots=std::collections::BTreeSet::new();
    for &i in distinct{
        b.check()?;
        let row=rows.get(i).ok_or("E_SCOPE: distinct actual survey index")?;
        let source=root(row)?;
        if !roots.insert(source){return Err("E_CONFLICT: repeated landmark original".into());}
        let points=parse(row)?;counts[i]=points.len();
        if points.len()<4{continue;}
        if held(source){test.push(i)}else{train.push(i)}
    }
    if train.len()<3||test.is_empty(){return Ok(None);}
    // Stable ordering makes an increment independent of Library traversal
    // order, while the actual original determines its immutable partition.
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));test.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let validation_per_chart=test.iter().map(|&i|match_work(48,counts[i])).fold(0,u64::saturating_add);
    let budget_left=|b:&Budget<'_>|b.limits.work.saturating_sub(b.work);
    let baseline_work=chart_work(&counts,train[0],&train);
    if baseline_work.saturating_add(validation_per_chart)>budget_left(b){return Ok(None);}
    let baseline=recurring_chart(rows,&train,b)?;
    let mut covered=std::collections::BTreeSet::<String>::new();let mut charts=Vec::<Value>::new();let mut free=b.limits.memory_bytes;
    let legacy_bytes=crate::native_program::value_bytes(legacy,free,0)?;
    let baseline_bytes=crate::native_program::value_bytes(&baseline,free,0)?;
    let Some(available)=free.checked_sub(legacy_bytes.saturating_add(baseline_bytes).saturating_add(rows.len()as u64*256))else{return Ok(None);};
    free=available;
    let mut coverage_complete=true;
    for &anchor in &train{
        let anchor_root=root(&rows[anchor])?;
        if covered.contains(anchor_root){continue;}
        let needed=if anchor==train[0]{0}else{chart_work(&counts,anchor,&train)};
        let reserve_validation=validation_per_chart.saturating_mul(charts.len()as u64+2);
        if needed.saturating_add(reserve_validation)>budget_left(b){coverage_complete=false;break;}
        let chart=if anchor==train[0]{baseline.clone()}else{
            let order=std::iter::once(anchor).chain(train.iter().copied().filter(|&i|i!=anchor)).collect::<Vec<_>>();
            b.with_memory_cap(free,|b|recurring_chart(rows,&order,b))?
        };
        if chart.is_null(){continue;}
        let extent=crate::native_program::value_bytes(&chart,free,0)?;
        let Some(next)=free.checked_sub(extent.saturating_add(1024))else{coverage_complete=false;break;};
        free=next;covered.insert(anchor_root.to_owned());
        for source in chart["supportingViews"].as_array().into_iter().flatten(){
            if let Some(value)=source.as_str(){covered.insert(value.to_owned());}
        }
        charts.push(chart);
    }
    if charts.is_empty(){return Ok(None);}
    let mut retained_receipts=Vec::new();let mut improved=0usize;let mut regressed=0usize;
    // Do not select a favorable subset of held-out originals. If the full
    // assessment cannot fit the remaining work, keep the legacy chart.
    if validation_per_chart.saturating_mul(charts.len()as u64+1)>budget_left(b){return Ok(None);}
    for &i in &test{
        let old=b.with_memory_cap(free,|b|correspondence_chart(&baseline,&rows[i],b))?;
        let mut best=Value::Null;
        for chart in &charts{
            let actual=b.with_memory_cap(free,|b|correspondence_chart(chart,&rows[i],b))?;
            if evidence_key(&actual)>evidence_key(&best){best=actual;}
        }
        let (before,after)=(aligned(&old),aligned(&best));
        if before<4&&after>=4{improved+=1;}
        if evidence_key(&best)<evidence_key(&old){regressed+=1;}
        let receipt=json!({"source":root(&rows[i])?,"baselineAligned":before,"atlasAligned":after,
            "baselineOutside":old["outside"],"atlasOutside":best["outside"],"atlasReference":best["reference"]});
        let extent=crate::native_program::value_bytes(&receipt,free,0)?;
        free=free.checked_sub(extent.saturating_add(64)).ok_or("E_RESOURCE_EXHAUSTED: landmark atlas held-out receipt")?;
        retained_receipts.push(receipt);
    }
    // More correspondences on an already matched photograph are not a
    // demonstrated gain in previously unsupported view coverage.
    if improved==0||regressed!=0{return Ok(None);}
    let receipt=json!({"schema":ATLAS,"state":"held-out-view-coverage-gain","fitOriginals":train.len(),"coveredFitOriginals":covered.len(),
        "fitFrontierComplete":coverage_complete,"heldOutOriginals":test.len(),"newlySupportedOriginals":improved,"regressedOriginals":regressed,
        "partition":"source-first-hex-nibble-mod4/1","sourceDisjoint":true,"heldOut":retained_receipts,
        "assessment":"distinct-original geometric support, not independent identity confidence","identityClaim":false});
    Ok(Some((charts,receipt)))
}
pub(crate) fn recurring(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Value>{
    let legacy=recurring_chart(rows,distinct,b)?;
    let mut model=if let Some((charts,assessment))=atlas(rows,distinct,&legacy,b)?{
        let mut model=if legacy.is_null(){charts[0].clone()}else{legacy};
        model["atlas"]=json!({"schema":ATLAS,"charts":charts,"assessment":assessment});
        model
    }else{legacy};
    let used=crate::native_program::value_bytes(&model,b.limits.memory_bytes,0)?;
    if let Some(free)=b.limits.memory_bytes.checked_sub(used){
        if let Some(addition)=b.with_memory_cap(free,|b|affine::learn(rows,distinct,b))?{
            if model.is_null(){model=json!({"reference":Value::Null,"landmarks":[],"deformation":[]});}
            model["affineAtlas"]=addition;
        }
    }
    // Additional assessed view families never replace existing rigid/
    // affine evidence, nor take its already reserved output and memory.
    let additions:[(&str,fn(&[Value],&[usize],&mut Budget<'_>)->Result<Option<Value>>);6]=[
        ("articulatedAtlas",affine::learn_articulated),("polarAtlas",affine::learn_polar),("registeredAtlas",affine::learn_registered),("registeredAngularAtlas",affine::learn_registered_angular),("chromaticAtlas",affine::learn_chromatic),("curvedAngularAtlas",affine::learn_curved)];
    for (field,learn) in additions{
        let used=crate::native_program::value_bytes(&model,b.limits.memory_bytes,0)?;
        let limit=b.limits.work;
        let existing_output=crate::native_program::canonical_extent(&model,b.limits.memory_bytes,0)?.1;
        let reserve=existing_output.div_ceil(64).saturating_add(128);
        if let Some(free)=b.limits.memory_bytes.checked_sub(used){
            if reserve<limit.saturating_sub(b.work){
                b.limits.work=limit-reserve;
                let addition=b.with_memory_cap(free,|b|learn(rows,distinct,b));
                b.limits.work=limit;
                if let Some(addition)=addition?{
                    if let Ok((_,extent))=crate::native_program::canonical_extent(&addition,free,0){
                        if extent.div_ceil(64).saturating_add(reserve)<=limit.saturating_sub(b.work)&&
                            existing_output.saturating_add(extent).saturating_add(128)<=b.limits.output_bytes.saturating_sub(b.output_bytes){
                            if model.is_null(){model=json!({"reference":Value::Null,"landmarks":[],"deformation":[]});}
                            model[field]=addition;
                        }
                    }
                }
            }
        }
    }
    Ok(model)
}
pub(crate) fn correspondence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let mut result=rigid_correspondence(model,query,b)?;
    if let Some(atlas)=model.get("affineAtlas"){
        // Retain the old rigid output and evidence semantics exactly.
        // Optional geometry may expand applicability, not identity authority.
        let used=crate::native_program::value_bytes(model,b.limits.memory_bytes,0)?
            .saturating_add(crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?);
        if let Some(free)=b.limits.memory_bytes.checked_sub(used){
            result["affineEvidence"]=b.with_memory_cap(free,|b|affine::compare(atlas,query,b))?;
        }else{result["affineEvidence"]=json!({"state":"resource-pending","identityClaim":false});}
    }
    let additions:[(&str,&str,fn(&Value,&Value,&mut Budget<'_>)->Result<Value>);6]=[
        ("articulatedAtlas","articulatedEvidence",affine::compare_articulated),("polarAtlas","angularEvidence",affine::compare_polar),
        ("registeredAtlas","registeredLocalEvidence",affine::compare_registered),("registeredAngularAtlas","registeredAngularEvidence",affine::compare_registered),("chromaticAtlas","chromaticEvidence",affine::compare_chromatic),("curvedAngularAtlas","curvedAngularEvidence",affine::compare_curved)];
    for (key,field,compare) in additions{
        let Some(atlas)=model.get(key)else{continue;};
        let used=crate::native_program::value_bytes(model,b.limits.memory_bytes,0)?
            .saturating_add(crate::native_program::value_bytes(&result,b.limits.memory_bytes,0)?);
        let existing_output=crate::native_program::canonical_extent(&result,b.limits.memory_bytes,0)?.1;
        let reserve=existing_output.div_ceil(64).saturating_add(128);
        let limit=b.limits.work;
        if let Some(free)=b.limits.memory_bytes.checked_sub(used).filter(|_|reserve<limit.saturating_sub(b.work)){
            b.limits.work=limit-reserve;
            let evidence=b.with_memory_cap(free,|b|compare(atlas,query,b));
            b.limits.work=limit;
            let evidence=evidence?;
            if crate::native_program::canonical_extent(&evidence,free,0).is_ok_and(|(_,size)|
                size.div_ceil(64).saturating_add(reserve)<=limit.saturating_sub(b.work)&&
                existing_output.saturating_add(size).saturating_add(128)<=b.limits.output_bytes.saturating_sub(b.output_bytes)){
                result[field]=evidence;
            }
        }
    }
    Ok(result)
}
pub(crate) fn rigid_correspondence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let Some(atlas)=model.get("atlas")else{return correspondence_chart(model,query,b);};
    if atlas["schema"]!=ATLAS||atlas["assessment"]["state"]!="held-out-view-coverage-gain"||
        atlas["assessment"]["sourceDisjoint"]!=true||atlas["assessment"]["identityClaim"]!=false||
        atlas["assessment"]["newlySupportedOriginals"].as_u64().is_none_or(|v|v==0)||atlas["assessment"]["regressedOriginals"]!=0{
        return Err("E_INTEGRITY: independently assessed landmark atlas".into());
    }
    let charts=atlas["charts"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual landmark charts")?;
    let existing=crate::native_program::value_bytes(model,b.limits.memory_bytes,0)?;
    let mut free=b.limits.memory_bytes.checked_sub(existing).ok_or("E_RESOURCE_EXHAUSTED: actual landmark atlas")?;
    let mut best=b.with_memory_cap(free,|b|correspondence_chart(model,query,b))?;
    let mut alternatives=Vec::new();let mut seen=std::collections::BTreeSet::new();
    for chart in charts{
        let source=root_from_chart(chart)?;
        if !seen.insert(source){return Err("E_INTEGRITY: repeated landmark atlas chart".into());}
        let actual=b.with_memory_cap(free,|b|correspondence_chart(chart,query,b))?;
        let witness=json!({"reference":source,"aligned":aligned(&actual),"within":actual["within"],"outside":actual["outside"],"rigidPairs":actual["rigidPairs"]});
        let extent=crate::native_program::value_bytes(&witness,free,0)?;
        free=free.checked_sub(extent+64).ok_or("E_RESOURCE_EXHAUSTED: landmark chart alternatives")?;
        alternatives.push(witness);
        if evidence_key(&actual)>evidence_key(&best){best=actual;}
    }
    best["atlasEvidence"]=json!({"references":alternatives,"selectedReference":best["reference"],"independentIdentity":false});
    Ok(best)
}
pub(crate) fn affine_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("affineAtlas"){Ok(Some(affine::compare(atlas,query,b)?))}else{Ok(None)}
}
pub(crate) fn articulated_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("articulatedAtlas"){Ok(Some(affine::compare_articulated(atlas,query,b)?))}else{Ok(None)}
}
pub(crate) fn chromatic_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("chromaticAtlas"){Ok(Some(affine::compare_chromatic(atlas,query,b)?))}else{Ok(None)}
}
pub(crate) fn scaled_angular_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("polarAtlas"){Ok(Some(affine::compare_scaled_polar(atlas,query,b)?))}else{Ok(None)}
}
pub(crate) fn partial_angular_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("polarAtlas"){Ok(Some(affine::compare_partial_polar(atlas,query,b)?))}else{Ok(None)}
}
pub(crate) fn angular_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("polarAtlas"){Ok(Some(affine::compare_polar(atlas,query,b)?))}else{Ok(None)}
}
fn root_from_chart(chart:&Value)->Result<&str>{
    let value=crate::operative::field(chart,"reference")?;let _:crate::neutral::Digest=value.parse()?;Ok(value)
}

fn correspondence_chart(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    if model.is_null(){return Ok(Value::Null)}
    let a=parse(model)?;let z=parse(query)?;
    let matches=register(&a,&z,b)?;
    let mut witness=Vec::new();
    let measurements=relative_lengths(&a,&z,&matches,b)?.into_iter().collect::<std::collections::BTreeMap<_,_>>();
    let mut within=0;let mut outside=0;let mut stable=0;
    if let Some(links)=model["deformation"].as_array(){
        if links.len()>1128{return Err("E_LIMIT: landmark relationship count".into())}
        let mut seen=std::collections::BTreeSet::new();
        for link in links{
            b.charge(256,0)?;
            let index=|k:usize|link[k].as_u64().filter(|n|*n<a.len()as u64).map(|n|n as usize).ok_or("E_RANGE: landmark pair");
            let pair=(index(0)?,index(1)?);
            let low=link[2].as_f64().ok_or("E_RANGE: observed length")?;
            let high=link[3].as_f64().ok_or("E_RANGE: observed length")?;
            if !seen.insert(pair)||pair.0>=pair.1||low<0.||low>high||link[4].as_u64().unwrap_or(0)<3{
                return Err("E_INTEGRITY: unsupported landmark relationship".into())
            }
            if let Some(&v)=measurements.get(&pair){
                if high-low<=0.10{stable+=1;}
                if v>=low-0.05&&v<=high+0.05{within+=1;}else{outside+=1;}
            }
        }
    }
    for (i,j) in matches{
        witness.push(json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],
            "differentBits":(a[i].bits^z[j].bits).count_ones()}));
    }
    Ok(json!({"reference":model["reference"],"recurring":a.len(),"within":within,"outside":outside,"rigidPairs":stable,"aligned":witness,"identityClaim":false}))
}

#[cfg(test)]
mod atlas_tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    // Distinct deterministic descriptor families; no claims about real
    // Character identities or perceptual quality from authored fixtures.
    fn view(source:char,second:bool,scale:u64)->Value{
        let descriptors=if second{[0x0f0f0f0f0f0f0f0fu64,0x33cc33cc33cc33cc,0x5555aaaa5555aaaa,0xff00ff00ff00ff00,0xcccc3333cccc3333]}
            else{[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,0x3333333333333333,0x00ff00ff00ff00ff]};
        let positions=[[20,20],[80,20],[20,80],[80,80],[50,45]];
        json!({"sha256":source.to_string().repeat(64),"width":100*scale,"height":100*scale,
            "landmarks":positions.iter().zip(descriptors).map(|(p,descriptor)|json!([p[0]*scale,p[1]*scale,format!("{descriptor:016x}"),1.])).collect::<Vec<_>>()})
    }
    #[test]fn fitted_distinct_pose_chart_improves_disjoint_original_coverage(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);
        let rows=vec![view('1',false,1),view('2',false,2),view('3',false,1),
            view('5',true,1),view('6',true,2),view('7',true,1),view('4',true,5)];
        let model=recurring(&rows,&(0..rows.len()).collect::<Vec<_>>(),&mut b).unwrap();
        assert_eq!(model["atlas"]["assessment"]["newlySupportedOriginals"],1);
        assert_eq!(model["atlas"]["assessment"]["heldOutOriginals"],1);
        assert_eq!(model["atlas"]["assessment"]["identityClaim"],false);
        assert!(model["atlas"]["charts"].as_array().unwrap().iter().all(|chart|chart["reference"]!="4".repeat(64)));
        let observed=correspondence(&model,&view('9',true,8),&mut b).unwrap();
        assert_eq!(aligned(&observed),5);assert_eq!(observed["identityClaim"],false);
        assert_eq!(observed["reference"],"5".repeat(64));
    }
    #[test]fn no_independent_gain_keeps_legacy_and_wide_resolution_alignment_is_supported(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);
        let rows=vec![view('1',false,1),view('2',false,8),view('3',false,2),view('4',false,1)];
        let model=recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        assert!(model.get("atlas").is_none());
        assert_eq!(aligned(&correspondence(&model,&view('5',false,10),&mut b).unwrap()),5);
    }
}

pub(crate) fn registered_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("registeredAtlas"){Ok(Some(affine::compare_registered(atlas,query,b)?))}else{Ok(None)}
}

pub(crate) fn registered_angular_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("registeredAngularAtlas"){Ok(Some(affine::compare_registered(atlas,query,b)?))}else{Ok(None)}
}

pub(crate) fn curved_evidence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if let Some(atlas)=model.get("curvedAngularAtlas"){Ok(Some(affine::compare_curved(atlas,query,b)?))}else{Ok(None)}
}
