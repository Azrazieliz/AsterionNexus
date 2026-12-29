//! E04 causal appearance context, shared by actual source acquisition and
//! native serving. The spatial cells describe measured colours, support and
//! local material edges, not semantic classifications or identity matches.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

pub(crate) const FAMILY_SUFFIX:&str="-appearance-memory-v1";
pub(crate) const MARKER:&str="observed-causal-appearance-regions/1";
pub(crate) const MOTION_MARKER:&str="observed-reciprocal-causal-motion-regions/1";
/// Distribute both still/paired and typed appearance/general structure
/// over the first complete source population, not only after another epoch.
pub(crate) fn lesson(source_sha:&str,visit:u64)->Result<(bool,bool)>{
    let byte=u8::from_str_radix(source_sha.get(..2).ok_or("E_INTEGRITY: actual E04 source digest")?,16)?;
    let phase=visit.wrapping_add(u64::from(byte))%4;
    Ok((phase!=0,phase%2==1))
}
fn tensor(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
fn lum(p:[u8;4])->f64{(0.2126*f64::from(p[0])+0.7152*f64::from(p[1])+0.0722*f64::from(p[2]))/255.}
fn grid(nodes:usize)->Result<usize>{
    let mut side=1usize;while (side+1).checked_mul(side+1).and_then(|n|n.checked_mul(2)).is_some_and(|n|n<=nodes){side+=1;}
    if nodes<2{return Err("E_MODEL: actual E04 appearance graph capacity".into());}Ok(side)
}

/// The exact known images are borrowed through the same accessor during
/// teaching and serving. No unobserved, invalid, or future frame enters the
/// representation. Different positions are not assumed to be the same object.
pub(crate) fn graph(w:usize,h:usize,known:usize,nodes:usize,tokens:usize,
    read:&dyn Fn(usize,usize)->Option<[u8;4]>,b:&mut Budget<'_>)->Result<Value>{
    graph_with_motion(w,h,known,nodes,tokens,read,None,b).map(|v|v.0)
}
/// Actual reciprocal visible anchor endpoints redirect cross-frame graph
/// edges between their observed spatial cells. Only a unique local mapping
/// can replace the existing co-location relation. Untouched cells preserve
/// the earlier representation; there is no extrapolation into the future.
pub(crate) fn graph_with_motion(w:usize,h:usize,known:usize,nodes:usize,tokens:usize,
    read:&dyn Fn(usize,usize)->Option<[u8;4]>,links:Option<&Value>,b:&mut Budget<'_>)->Result<(Value,usize)>{
    if w==0||h==0||!(1..=2).contains(&known){return Err("E_SHAPE: actual causal appearance pixels".into());}
    let side=grid(nodes)?.min(w).min(h);let regions=side*side;
    let label=b"observed-appearance-region";
    if tokens<label.len()+2{return Err("E_MODEL: actual E04 appearance label capacity".into());}
    let count=nodes.checked_mul(nodes).and_then(|n|n.checked_add(nodes.checked_mul(tokens+17)?)).ok_or("E_LIMIT: actual E04 appearance context fields")?;
    if (count as u64).checked_mul(40).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual E04 appearance context fields".into());}
    let mut labels=vec![0i64;nodes*tokens];let mut fields=vec![0f32;nodes*16];let mut valid=vec![0f32;nodes];let mut edges=vec![0f32;nodes*nodes];
    let xy=|x:usize,y:usize|y*w+x;
    for t in 0..known{for r in 0..regions{
        b.check()?;
        let col=r%side;let row=r/side;
        let x0=col*w/side;let x1=(col+1)*w/side;let y0=row*h/side;let y1=(row+1)*h/side;
        let pixels=(x1-x0)*(y1-y0);b.charge((pixels as u64).checked_mul(96).ok_or("E_LIMIT: actual appearance sample work")?,0)?;
        let(mut observed,mut mass,mut light,mut second,mut saturation,mut h_edge,mut v_edge,mut alpha_edge,mut hx,mut vy)=(0u64,0.,0.,0.,0.,0.,0.,0.,0.,0.);
        let mut rgb=[0.;3];
        for y in y0..y1{b.check()?;for x in x0..x1{
            let Some(p)=read(t,xy(x,y))else{continue};observed+=1;
            let a=f64::from(p[3])/255.;let l=lum(p);mass+=a;light+=a*l;second+=a*l*l;
            for k in 0..3{rgb[k]+=a*f64::from(p[k])/255.;}
            let high=p[..3].iter().copied().max().unwrap();let low=p[..3].iter().copied().min().unwrap();saturation+=a*f64::from(high-low)/255.;
            // Straight data remains untouched; statistics are opacity-weighted
            // so transparent hidden RGB cannot establish material identity.
            if x+1<x1{if let Some(z)=read(t,xy(x+1,y)){let az=f64::from(z[3])/255.;let weight=a.min(az);
                h_edge+=weight*(lum(z)-l).abs();hx+=weight;alpha_edge+=(az-a).abs();}}
            if y+1<y1{if let Some(z)=read(t,xy(x,y+1)){let az=f64::from(z[3])/255.;let weight=a.min(az);
                v_edge+=weight*(lum(z)-l).abs();vy+=weight;alpha_edge+=(az-a).abs();}}
        }}
        if observed==0{continue;}
        let i=t*regions+r;valid[i]=1.;let start=i*tokens;labels[start]=1;for (j,&byte)in label.iter().enumerate(){labels[start+j+1]=8+i64::from(byte);}labels[start+label.len()+1]=2;
        let avg=|value:f64,weight:f64|if weight>0.{value/weight}else{0.};let l=avg(light,mass);
        fields[i*16..i*16+16].copy_from_slice(&[
            ((x0+x1)as f64/(2.*w as f64))as f32,((y0+y1)as f64/(2.*h as f64))as f32,
            ((x1-x0)as f64/w as f64)as f32,((y1-y0)as f64/h as f64)as f32,
            (observed as f64/pixels as f64)as f32,avg(mass,observed as f64)as f32,
            avg(rgb[0],mass)as f32,avg(rgb[1],mass)as f32,avg(rgb[2],mass)as f32,
            l as f32,(avg(second,mass)-l*l).max(0.).sqrt()as f32,avg(saturation,mass)as f32,
            avg(h_edge,hx)as f32,avg(v_edge,vy)as f32,avg(alpha_edge,2.*observed as f64)as f32,
            t as f32]);
    }}
    let(mut forward,mut reverse)=(std::collections::BTreeMap::new(),std::collections::BTreeMap::new());
    if let Some(links)=links{
        if known!=2{return Err("E_EVIDENCE: actual motion relations require two known opening frames".into());}
        let mut candidates=std::collections::BTreeMap::<usize,std::collections::BTreeSet<usize>>::new();
        let mut incoming=std::collections::BTreeMap::<usize,std::collections::BTreeSet<usize>>::new();
        let cell=|x:usize,y:usize|->Option<usize>{
            if x>=w||y>=h{return None;}
            let col=x.checked_add(1)?.checked_mul(side)?.checked_sub(1)?/w;
            let row=y.checked_add(1)?.checked_mul(side)?.checked_sub(1)?/h;
            row.checked_mul(side)?.checked_add(col).filter(|n|*n<regions)
        };
        for observation in links.as_array().filter(|v|v.len()==16).ok_or("E_EVIDENCE: actual reciprocal regional anchors")?{
            b.branch()?;if observation.is_null(){continue;}
            let a=observation["sourceAnchorPixels"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: actual known motion anchor")?;
            let d=observation["displacement"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: actual known motion displacement")?;
            let x=a[0].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<w).ok_or("E_EVIDENCE: known motion anchor x")?;
            let y=a[1].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<h).ok_or("E_EVIDENCE: known motion anchor y")?;
            let dx=d[0].as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_EVIDENCE: known motion dx")?;
            let dy=d[1].as_f64().filter(|v|v.is_finite()&&v.abs()<=1.).ok_or("E_EVIDENCE: known motion dy")?;
            let tx=(x as f64+dx*w as f64).round();let ty=(y as f64+dy*h as f64).round();
            if tx<0.||ty<0.||tx>=w as f64||ty>=h as f64{continue;}
            let(Some(from),Some(to))=(cell(x,y),cell(tx as usize,ty as usize))else{continue;};
            if valid[from]!=1.||valid[regions+to]!=1.{continue;}
            candidates.entry(from).or_default().insert(to);incoming.entry(to).or_default().insert(from);
        }
        for (&from,targets) in &candidates{
            if targets.len()!=1{continue;}
            let to=*targets.iter().next().unwrap();
            if incoming.get(&to).is_some_and(|v|v.len()==1){forward.insert(from,to);reverse.insert(to,from);}
        }
    }
    let cross_motion=forward.iter().filter(|(a,z)|a!=z).count();
    for i in 0..nodes{b.charge(nodes as u64*4+32,0)?;edges[i*nodes+i]=1.;if valid[i]==0.{continue;}
        let t=i/regions;let r=i%regions;let col=r%side;let row=r/side;
        for j in 0..known*regions{if j==i||valid[j]==0.{continue;}let k=j%regions;
            // Edges are actual co-observation neighbourhoods, not tracking
            // or claims of identity. Same normalized location is a causal
            // context relation only. The learned source head still owns motion.
            let cross=if j/regions==t{false}else if t==0{
                forward.get(&r).map_or(k==r&&!reverse.contains_key(&k),|&target|target==k)
            }else{
                reverse.get(&r).map_or(k==r&&!forward.contains_key(&k),|&source|source==k)
            };
            if (j/regions==t&&col.abs_diff(k%side)+row.abs_diff(k/side)==1)||cross{edges[i*nodes+j]=1.;}
        }
        let total:f32=edges[i*nodes..(i+1)*nodes].iter().sum();for e in &mut edges[i*nodes..(i+1)*nodes]{*e/=total;}
    }
    Ok((json!({"labels":{"shape":[1,nodes,tokens],"dtype":"int32","values":labels},
        "fields":tensor(&[1,nodes,16],fields),"adjacency":tensor(&[1,nodes,nodes],edges),"valid":tensor(&[1,nodes],valid)}),cross_motion))
}

pub(crate) fn from_bytes(w:usize,h:usize,first:&[u8],second:Option<&[u8]>,nodes:usize,tokens:usize,b:&mut Budget<'_>)->Result<Value>{
    let n=w.checked_mul(h).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual E04 appearance byte extent")?;
    if first.len()!=n||second.is_some_and(|v|v.len()!=n){return Err("E_SHAPE: actual E04 causal appearance byte extent".into());}
    graph(w,h,1+usize::from(second.is_some()),nodes,tokens,&|t,i|{
        let bytes=if t==0{first}else{second?};Some(bytes.get(4*i..4*i+4)?.try_into().ok()?)
    },b)
}

pub(crate) fn from_bytes_motion(w:usize,h:usize,first:&[u8],second:&[u8],nodes:usize,tokens:usize,b:&mut Budget<'_>)->Result<(Value,usize)>{
    let n=w.checked_mul(h).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: actual E04 appearance byte extent")?;
    if first.len()!=n||second.len()!=n{return Err("E_SHAPE: actual paired E04 appearance extent".into());}
    let read=|t:usize,i:usize|->Option<[u8;4]>{
        let bytes=if t==0{first}else if t==1{second}else{return None;};
        Some(bytes.get(4*i..4*i+4)?.try_into().ok()?)
    };
    let links=super::borrowed_motion_anchors(w,h,&|t,i|read(t,i).filter(|p|p[3]>=128).map(|p|p.map(|v|f32::from(v)/127.5-1.)),b)?;
    graph_with_motion(w,h,2,nodes,tokens,&read,Some(&links),b)
}

/// A source teacher was used by both the actual appearance relation
/// projection and the flow conditioning field, not just stored as metadata.
const RELATION_PARAMETER:&str="parameter/construction.edge.0.weight";
const FLOW_PARAMETER:&str="parameter/blocks.0.native.k.weight";
pub(crate) fn actual_teacher(sample:&Value,graph:&str,step:u64,result:&Value)->Result<Option<Value>>{
    let teacher=&sample["animationDirection"]["causalMotionTeacher"];
    let roots=&sample["sampleDigest"];
    if graph!="native-conditioning"||teacher["schema"]!=MOTION_MARKER||teacher["crossCellRelations"].as_u64().unwrap_or(0)==0||
        teacher["knownPrefixOnly"]!=true||teacher["futureFramesUsedAsContext"]!=false||
        sample["animationDirection"]["knownOpeningFrames"]!=2{return Ok(None);}
    if ![RELATION_PARAMETER,FLOW_PARAMETER].iter().all(|key|
        result["actualOptimizerUpdates"]["updatedParameters"].as_array().is_some_and(|rows|rows.iter().any(|v|v.as_str()==Some(*key)))&&
        result["checkpoint"]["parameters"][*key]["acquisition"]["evidence"].as_array().is_some_and(|rows|rows.contains(roots))){return Ok(None);}
    Ok(Some(json!({"schema":MOTION_MARKER,"sampleDigest":roots,"originalSha256":sample["animationDirection"]["originalSha256"],"step":step,
        "teacherDigest":crate::operative::digest("e04-consumed-causal-motion-context/1",teacher)?})))
}
pub(crate) fn retained_teacher(current:&Value,inherited:&Value,cp:&Value)->Option<Value>{
    [current,inherited].into_iter().find(|row|row["schema"]==MOTION_MARKER&&row["sampleDigest"].as_str().is_some_and(|v|v.len()==64)&&
        [RELATION_PARAMETER,FLOW_PARAMETER].iter().all(|key|cp["parameters"][*key]["acquisition"]["evidence"].as_array().is_some_and(|roots|roots.contains(&row["sampleDigest"])))).cloned()
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn observed_motion_redirects_temporal_relation_without_erasing_spatial_context()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let(w,h,nodes,tokens)=(16,16,8,64); // two 2x2 spatial grids
        let read=|_:usize,_:usize|Some([220,120,40,255]);
        let old=graph(w,h,2,nodes,tokens,&read,&mut b)?;
        let mut links=vec![Value::Null;16];links[0]=json!({"sourceAnchorPixels":[4,4],"displacement":[0.5,0.0]});
        let (actual,count)=graph_with_motion(w,h,2,nodes,tokens,&read,Some(&json!(links)),&mut b)?;
        assert_eq!(count,1);
        let edge=|g:&Value,row:usize,col:usize|g["adjacency"]["values"][row*nodes+col].as_f64().unwrap();
        assert!(edge(&old,0,4)>0.&&edge(&old,0,5)==0.);
        assert!(edge(&actual,0,5)>0.&&edge(&actual,5,0)>0.&&edge(&actual,0,4)==0.);
        assert!(edge(&actual,0,1)>0.&&edge(&actual,5,4)>0.);
        assert_eq!(old["labels"],actual["labels"]);assert_eq!(old["fields"],actual["fields"]);
        let unchanged=graph_with_motion(w,h,2,nodes,tokens,&read,Some(&json!(vec![Value::Null;16])),&mut b)?;
        assert_eq!(unchanged,(old,0));Ok(())
    }
    #[test]fn causal_marker_requires_actual_optimizer_incidence_for_both_heads()->Result<()>{
        let sha="a".repeat(64);
        let sample=json!({"sampleDigest":sha,"animationDirection":{"knownOpeningFrames":2,"originalSha256":"b".repeat(64),
            "causalMotionTeacher":{"schema":MOTION_MARKER,"crossCellRelations":1,"knownPrefixOnly":true,"futureFramesUsedAsContext":false}}});
        let mut result=json!({"actualOptimizerUpdates":{"updatedParameters":[RELATION_PARAMETER]},
            "checkpoint":{"parameters":{(RELATION_PARAMETER):{"acquisition":{"evidence":[sha]}},(FLOW_PARAMETER):{"acquisition":{"evidence":[sha]}}}}});
        assert!(actual_teacher(&sample,"native-conditioning",1,&result)?.is_none());
        result["actualOptimizerUpdates"]["updatedParameters"]=json!([RELATION_PARAMETER,FLOW_PARAMETER]);
        let proof=actual_teacher(&sample,"native-conditioning",1,&result)?.unwrap();
        assert!(retained_teacher(&proof,&Value::Null,&result["checkpoint"]).is_some());
        Ok(())
    }
    #[test]fn exact_source_and_causal_pair_share_the_same_material_evidence()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&c);
        let (w,h)=(12usize,8usize);let mut first=vec![0u8;w*h*4];let mut next=first.clone();
        for y in 0..h{for x in 0..w{let at=(y*w+x)*4;
            first[at..at+4].copy_from_slice(if x<6{&[240,20,10,255]}else{&[100,200,30,0]});
            next[at..at+4].copy_from_slice(if x>=6{&[240,20,10,255]}else{&[20,40,220,0]});
        }}
        let bytes=from_bytes(w,h,&first,Some(&next),32,128,&mut b)?;
        let borrowed=graph(w,h,2,32,128,&|t,i|{let v=if t==0{&first}else{&next};Some(v[i*4..i*4+4].try_into().unwrap())},&mut b)?;
        assert_eq!(bytes,borrowed,"training and serving use exact same causal fields");
        let values=bytes["fields"]["values"].as_array().unwrap();
        assert!(values[6].as_f64().unwrap()>0.9&&values[7].as_f64().unwrap()<0.1);
        let transparent=(2*16) as usize;assert_eq!(values[transparent+5],json!(0.));assert_eq!(values[transparent+6],json!(0.));
        let still=from_bytes(w,h,&first,None,32,128,&mut b)?;
        assert!(still["valid"]["values"].as_array().unwrap()[16..].iter().all(|n|n.as_f64()==Some(0.)));
        let mask=graph(w,h,1,32,128,&|_,i|if i%w<3{None}else{Some(first[i*4..i*4+4].try_into().unwrap())},&mut b)?;
        assert_eq!(mask["valid"]["values"][0],json!(0.));assert_eq!(mask["fields"]["values"][6],json!(0.));
        assert_eq!(lesson("00",0)?,(false,false));assert_eq!(lesson("01",0)?,(true,true));assert_eq!(lesson("02",0)?,(true,false));
        assert_eq!(lesson("03",0)?,(true,true));Ok(())
    }
}
