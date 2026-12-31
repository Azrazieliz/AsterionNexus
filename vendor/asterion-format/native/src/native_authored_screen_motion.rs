//! Source-only screen displacement projection. Missing controls are rest
//! positions (not estimated motion); output outside the deformed original
//! is transparent, not synthesized. Piecewise affine inverse mapping avoids
//! holes between triangles and never samples the current/generated frame.
use super::*;
type Point=[f64;2];
fn cross(a:Point,z:Point,p:Point)->f64{(z[0]-a[0])*(p[1]-a[1])-(z[1]-a[1])*(p[0]-a[0])}
fn grid()->[Point;36]{let axis=[0.,0.125,0.375,0.625,0.875,1.];std::array::from_fn(|i|[axis[i%6],axis[i/6]])}
fn triangle_indices()->Vec<[usize;3]>{let mut triangles=Vec::new();for y in 0..5{for x in 0..5{let i=y*6+x;triangles.push([i,i+1,i+7]);triangles.push([i,i+7,i+6]);}}triangles}
fn intervals(a:f64,z:f64,p:f64)->bool{p>=a.min(z)-1e-10&&p<=a.max(z)+1e-10}
fn intersects(a:Point,z:Point,b:Point,c:Point)->bool{
    let azb=cross(a,z,b);let azc=cross(a,z,c);let bca=cross(b,c,a);let bcz=cross(b,c,z);
    if ((azb>1e-12&&azc< -1e-12)||(azb< -1e-12&&azc>1e-12))&&((bca>1e-12&&bcz< -1e-12)||(bca< -1e-12&&bcz>1e-12)){return true}
    [(azb,a,z,b),(azc,a,z,c),(bca,b,c,a),(bcz,b,c,z)].iter().any(|(d,p,q,r)|d.abs()<=1e-12&&intervals(p[0],q[0],r[0])&&intervals(p[1],q[1],r[1]))
}
fn deformation(field:&Value,b:&mut Budget<'_>)->Result<[Point;36]>{
    let rows=field.as_array().filter(|v|v.len()==16).ok_or("E_SHAPE: authored screen displacement roster")?;
    let mut displacements=[[0.;2];16];for(i,row)in rows.iter().enumerate(){if row.is_null(){continue}let v=row.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: authored screen displacement vector")?;
        for k in 0..2{displacements[i][k]=finite(&v[k])?;}}
    let original=grid();let target=std::array::from_fn(|i|{let x=(i%6).saturating_sub(1).min(3);let y=(i/6).saturating_sub(1).min(3);let d=displacements[y*4+x];[original[i][0]+d[0],original[i][1]+d[1]]});
    let triangles=triangle_indices();let mut edges=std::collections::BTreeSet::new();
    for [a,z,p] in triangles{b.charge(1,0)?;if target[a].iter().chain(&target[z]).chain(&target[p]).any(|v|!v.is_finite())||cross(target[a],target[z],target[p])<=1e-12{return Err("E_GEOMETRY: authored screen displacement folds the original".into())}
        for (x,y) in [(a,z),(z,p),(p,a)]{edges.insert((x.min(y),x.max(y)));}}
    let edges=edges.into_iter().collect::<Vec<_>>();for(i,&(a,z))in edges.iter().enumerate(){for &(p,q)in &edges[i+1..]{b.charge(1,0)?;if a==p||a==q||z==p||z==q{continue}if intersects(target[a],target[z],target[p],target[q]){return Err("E_GEOMETRY: authored screen mesh self-intersects".into())}}}Ok(target)
}
fn sample(raw:&[u8],w:usize,h:usize,p:Point)->[u8;4]{
    let x=(p[0]*w as f64-0.5).clamp(0.,(w-1)as f64);let y=(p[1]*h as f64-0.5).clamp(0.,(h-1)as f64);
    let ix=x.floor()as usize;let iy=y.floor()as usize;let (fx,fy)=(x-ix as f64,y-iy as f64);let mut a=0.;let mut color=[0.;3];
    for (dy,wy) in [(0,1.-fy),(1,fy)]{for(dx,wx)in [(0,1.-fx),(1,fx)]{let src=4*((iy+dy).min(h-1)*w+(ix+dx).min(w-1));let weight=wx*wy*raw[src+3]as f64;a+=weight;for i in 0..3{color[i]+=weight*raw[src+i]as f64;}}}
    if a<=1e-12{return [0;4]}[ (color[0]/a).round()as u8,(color[1]/a).round()as u8,(color[2]/a).round()as u8,a.round()as u8]
}
fn project_with_coverage(raw:&[u8],w:usize,h:usize,field:&Value,retain_unobserved:bool,b:&mut Budget<'_>)->Result<(Vec<u8>,usize)>{
    let target=deformation(field,b)?;let original=grid();let pixels=product(&[w,h])?;let stride=product(&[pixels,4])?;if raw.len()!=stride{return Err("E_SHAPE: actual original RGBA extent".into())}
    if original==target{return Ok((raw.to_vec(),0))}
    // For a learned plate, retain its existing sample only at rays for
    // which the signed transform has no geometric coverage. A transparent
    // sample inside a covered triangle is a valid observation, not a hole.
    // In particular do not leave a second copy of a moving transparent actor.
    let mut output=if retain_unobserved{raw.to_vec()}else{vec![0;stride]};let mut covered=vec![false;pixels];let mut count=0;
    for ids in triangle_indices(){let [a,z,p]=ids.map(|i|target[i]);let area=cross(a,z,p);let [ra,rz,rp]=ids.map(|i|original[i]);
        let bound=|axis:usize,upper:bool,n:usize|{let v=[a[axis],z[axis],p[axis]];let v=if upper{v.into_iter().fold(f64::NEG_INFINITY,f64::max)}else{v.into_iter().fold(f64::INFINITY,f64::min)};((v*n as f64-0.5).clamp(-1.,n as f64).floor()as i64+if upper{1}else{0}).clamp(0,n as i64)as usize};
        for y in bound(1,false,h)..bound(1,true,h){b.check()?;for x in bound(0,false,w)..bound(0,true,w){b.charge(24,0)?;let pos=[(x as f64+0.5)/w as f64,(y as f64+0.5)/h as f64];let u=cross(z,p,pos)/area;let v=cross(p,a,pos)/area;let t=1.-u-v;
            if u< -1e-10||v< -1e-10||t< -1e-10{continue}let i=y*w+x;if covered[i]{continue}covered[i]=true;count+=1;
            let source=[u*ra[0]+v*rz[0]+t*rp[0],u*ra[1]+v*rz[1]+t*rp[1]];
            output[4*i..4*i+4].copy_from_slice(&sample(raw,w,h,source));
        }}
    }Ok((output,pixels-count))
}
#[cfg(test)]
fn project(raw:&[u8],w:usize,h:usize,field:&Value,b:&mut Budget<'_>)->Result<(Vec<u8>,usize)>{
    project_with_coverage(raw,w,h,field,false,b)
}
pub(super) fn page(q:&Value,w:usize,h:usize,mut result:Value,b:&mut Budget<'_>)->Result<Value>{
    let stride=product(&[w,h,4])?;let raw=super::super::canvas::bytes(operative::field(q,"restRgba")?,stride)?;
    let source=format!("{:x}",Sha256::digest(&raw));if q["restSha256"]!=source{return Err("E_INTEGRITY: original screen source changed".into())}
    let field=&q["displacements"];
    let retain_unobserved=match q.get("learnedPlateFallback"){None=>false,Some(v) if v=="geometric-coverage/1"=>true,
        _=>return Err("E_TYPE: actual learned screen compositing policy".into())};
    let (rgba,missing)=project_with_coverage(&raw,w,h,field,retain_unobserved,b)?;
    if retain_unobserved{result["learnedPlateFallback"]=json!("geometric-coverage/1");result["retainedUnobservedPlatePixels"]=json!(missing);}
    result["projection"]=json!("asterion.e04-authored-screen-motion/1");result["restSha256"]=json!(source);result["displacements"]=field.clone();result["sha256"]=json!(format!("{:x}",Sha256::digest(&rgba)));result["orderedRgba"]=json!(encode(&rgba));result["unobservedPixels"]=json!([missing]);result["inventedSourcePixels"]=json!(false);result["fieldFrame"]=q["fieldFrame"].clone();b.output(&result)?;Ok(result)
}
#[cfg(test)]mod tests{use super::*;
#[test]fn exact_rest_translation_transparency_and_fold(){let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);let w=8;let h=4;let raw=(0..w*h).flat_map(|i|[i as u8,180,0,255]).collect::<Vec<_>>();let (rest,gap)=project(&raw,w,h,&json!(vec![Value::Null;16]),&mut b).unwrap();assert_eq!(rest,raw);assert_eq!(gap,0);
let (moved,gap)=project(&raw,w,h,&json!(vec![[0.125,0.];16]),&mut b).unwrap();assert_eq!(gap,h);for y in 0..h{assert_eq!(&moved[y*w*4..y*w*4+4],&[0;4]);assert_eq!(&moved[(y*w+1)*4..(y*w+2)*4],&raw[y*w*4..(y*w+1)*4]);}
let mut folded=vec![[0.,0.];16];folded[0]=[0.8,0.];assert!(project(&raw,w,h,&json!(folded),&mut b).is_err());}
#[test]fn transparent_hidden_colour_never_enters_visible_source_and_page_binds_actual_bytes(){
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
    let raw=[255,0,0,0,0,0,200,255];let alt=[0,255,0,0,0,0,200,255];let d=json!(vec![[-0.25,0.];16]);
    let (a,_)=project(&raw,2,1,&d,&mut b).unwrap();let (z,_)=project(&alt,2,1,&d,&mut b).unwrap();assert_eq!(a,z);assert_eq!(&a[..4],&[0,0,200,128]);
    let mut q=json!({"restRgba":encode(&raw),"restSha256":format!("{:x}",Sha256::digest(raw)),"fieldFrame":3,"displacements":d});
    let receipt=page(&q,2,1,json!({}),&mut b).unwrap();assert_eq!(receipt["sha256"],format!("{:x}",Sha256::digest(a)));assert_eq!(receipt["fieldFrame"],3);assert_eq!(receipt["inventedSourcePixels"],false);
    q["restSha256"]=json!("incorrect");assert!(page(&q,2,1,json!({}),&mut b).is_err());
}
#[test]fn learned_screen_coverage_removes_transparent_actor_ghost_and_retains_only_uncovered_rays(){
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
    // Four-pixel learned plate: background at left, then an isolated
    // opaque red actor on transparent material. Shift all by one pixel.
    let raw=[0,20,40,255,255,0,0,255,0,0,0,0,0,0,0,0];
    let d=json!(vec![[0.25,0.];16]);
    let q=json!({"restRgba":encode(&raw),"restSha256":format!("{:x}",Sha256::digest(raw)),
        "fieldFrame":1,"displacements":d,"learnedPlateFallback":"geometric-coverage/1"});
    let out=page(&q,4,1,json!({}),&mut b).unwrap();
    let expected=[0,20,40,255,0,20,40,255,255,0,0,255,0,0,0,0];
    assert_eq!(out["orderedRgba"],encode(&expected));assert_eq!(out["retainedUnobservedPlatePixels"],1);
    // Moving a transparent sample over a previously opaque location must
    // actually clear it, rather than preserve a stale duplicate silhouette.
    let raw=[0,0,0,0,255,0,0,255,0,0,0,0,0,0,0,0];
    let q=json!({"restRgba":encode(&raw),"restSha256":format!("{:x}",Sha256::digest(raw)),
        "fieldFrame":2,"displacements":d,"learnedPlateFallback":"geometric-coverage/1"});
    let out=page(&q,4,1,json!({}),&mut b).unwrap();
    assert_eq!(out["orderedRgba"],encode(&[0,0,0,0,0,0,0,0,255,0,0,255,0,0,0,0]));
    assert_eq!(out["sha256"],format!("{:x}",Sha256::digest([0,0,0,0,0,0,0,0,255,0,0,255,0,0,0,0])));
}
}

