//! Sparse local witnesses in original pixel coordinates. Correspondence
//! requires reciprocal descriptor separation and one jointly supported
//! geometric transform. No isolated corner can establish an identity.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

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
            points.push(json!([i,j,format!("{bits:016x}"),response]));
        }
    }
    Ok(Value::Array(points))
}

#[derive(Clone,Copy)]
struct Point{x:f64,y:f64,bits:u64}
fn parse(row:&Value)->Result<Vec<Point>>{
    if row.get("landmarks").is_none(){return Ok(vec![])}
    let list=row["landmarks"].as_array().filter(|v|v.len()<=48).ok_or("E_SHAPE: landmark list")?;
    let mut points=Vec::new();
    for item in list{
        let axis=|k:usize,key:&str|item[k].as_u64().filter(|v|*v<row[key].as_u64().unwrap_or(0)&&*v<=1048576)
            .map(|v|v as f64).ok_or("E_FRAME: landmark location");
        let text=item[2].as_str().filter(|v|v.len()==16).ok_or("E_TYPE: landmark descriptor")?;
        points.push(Point{x:axis(0,"width")?,y:axis(1,"height")?,bits:u64::from_str_radix(text,16)?});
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
            if !(0.25..=4.).contains(&(u*u+v*v)){continue}
            let mut support=Vec::new();
            let mut area=0f64;
            for &(s,t) in &pairs{
                let x=a[s].x-a[i].x;let y=a[s].y-a[i].y;
                let rx=u*x-v*y+z[j].x-z[t].x;let ry=v*x+u*y+z[j].y-z[t].y;
                if rx*rx+ry*ry<=9.{
                    support.push((s,t));
                    area=area.max((x*dy-y*dx).abs());
                }
            }
            if area<64.||support.len()<4{continue}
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
    if scale<0.1{return Ok(Vec::new())}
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
pub(crate) fn recurring(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Value>{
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
pub(crate) fn correspondence(model:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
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
