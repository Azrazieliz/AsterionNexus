//! Native supervision from authenticated original presentation windows.
//! Pixels establish observed change, not physical 3D geometry or semantic truth.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,
    owned_artwork_flow::{Acquired,encoder,coordinates},owned_inference::{self,Budget as Numeric,Tensor},
    owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};
const ROLES:[&str;7]=["temporal-codec","temporal-flow","native-conditioning","spatial-motion","spatial-construction","artwork-correspondence","edit-localization"];
pub(crate) fn enabled(a:&Value)->bool{a["profile"]=="E04"&&a["source"]["purpose"]=="owned-animation-corpus-acquisition"}
fn rec(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
fn axes(t:&Tensor)->Result<(usize,usize,usize)>{
    match t.shape.as_slice(){[1,4,f,h,w] if *f>1&&*h>1&&*w>1=>Ok((*f,*h,*w)),_=>Err("E_SHAPE: actual animation NCTHW RGBA".into())}
}
fn actual_source(row:&Value)->Result<&Value>{
    let mut receipts=row["preparation"].as_array().ok_or("E_EVIDENCE: original animation preparation")?.iter().filter(|r|r["fields"]["media"]=="/media"&&r["fields"]["valid"]=="/valid");
    let r=receipts.next().ok_or("E_EVIDENCE: actual original video preparation")?;
    let o=&r["sourceObservation"];let h=operative::field(o,"sha256")?;
    if receipts.next().is_some()||h.len()!=64||o["decodedSourceSha256"]!=h||o["modality"]!="video"||
       o["interpretation"]!="actual-decoded-source"||o["claimsCanonicalTruth"]!=false||
       o["clock"]["digestCoversFullSource"]!=true||o["window"]["paddingIsObserved"]!=false||
       o["clock"]["frameClockDigest"].as_str().is_none_or(|v|v.len()!=64)||
       row["evidence"].as_array().is_none_or(|v|!v.iter().any(|e|e==h)){
        return Err("E_EVIDENCE: exact original video and presentation clock required".into());
    } Ok(o)
}
fn mask(media:&Tensor,valid:&Tensor)->Result<()>{
    let(f,h,w)=axes(media)?;let plane=f*h*w;
    if valid.shape!=media.shape||media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v))||
        valid.values.iter().any(|v|*v!=0.&&*v!=1.)||
        (1..4).any(|c|valid.values[c*plane..(c+1)*plane]!=valid.values[..plane])||
        !valid.values[..plane].contains(&1.){
        return Err("E_EVIDENCE: actual same-grid animation validity".into());
    }Ok(())
}
fn adjacent(media:&Tensor,valid:&Tensor,axis:usize,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let mut shape=media.shape.clone();shape[axis]-=1;
    let stride:usize=shape[axis+1..].iter().product();let slab=stride*shape[axis];
    let count=owned_inference::extent(&shape)?;
    b.charge(count as u64*8+1,0)?;
    let mut delta=Vec::with_capacity(count);let mut support=Vec::with_capacity(count);
    for i in 0..count{if i%4096==0{b.check()?;}let a=i+i/slab*stride;let z=a+stride;
        delta.push(media.values[z]-media.values[a]);support.push(valid.values[a].min(valid.values[z]));}
    Ok((rec(&shape,delta),rec(&shape,support)))
}
fn latent_mask(v:&Tensor,shape:&[usize],b:&mut Budget<'_>)->Result<Value>{
    let(f,h,w)=axes(v)?;let [1,c,lf,lh,lw]=shape else{return Err("E_SHAPE: actual animation latent".into())};
    let n=owned_inference::extent(shape)?;b.charge((n+f*h*w)as u64*8+1,0)?;
    let mut p=Vec::new();
    for t in 0..*lf{for y in 0..*lh{b.check()?;for x in 0..*lw{
        let (a,z)=(t*f/lf,((t+1)*f).div_ceil(*lf).min(f));
        let (j,k)=(y*h/lh,((y+1)*h).div_ceil(*lh).min(h));
        let (l,r)=(x*w/lw,((x+1)*w).div_ceil(*lw).min(w));
        let mut sum=0.;for t in a..z{for y in j..k{for x in l..r{sum+=v.values[(t*h+y)*w+x];}}}
        p.push(sum/((z-a)*(k-j)*(r-l)) as f32);
    }}}
    let mut out=Vec::with_capacity(n);for _ in 0..*c{out.extend_from_slice(&p);}Ok(rec(shape,out))
}
// Actual frame-zero conditioning and observed changes. Unknown/padded future
// samples never count as a stationary pixel, edit label or movement target.
fn evidence(media:&Tensor,v:&Tensor,times:&[f64],b:&mut Budget<'_>)->Result<(Value,Value,Value,Value)>{
    let(f,h,w)=axes(media)?;let p=h*w;if times.len()<2||times.len()>f||times.windows(2).any(|x|!x[0].is_finite()||!x[1].is_finite()||x[1]<x[0]){return Err("E_EVIDENCE: actual distinct video presentation instants".into());}let mut image=Vec::with_capacity(4*p);
    for c in 0..4{image.extend_from_slice(&media.values[c*f*p..c*f*p+p]);}
    let mut activity=vec![0f32;p];let mut support=vec![0f32;p];let mut weight=0f64;let mut cx=0f64;let mut cy=0f64;
    let mut observations=0u64;let mut delta_sum=0f64;let mut timed_delta=0f64;let mut time_sum=0f64;
    b.charge((f*p*40) as u64+1,0)?;
    for y in 0..h{b.check()?;for x in 0..w{let i=y*w+x;
        if v.values[i]==0.{continue;}
        for t in 1..times.len(){let a=(t-1)*p+i;let z=t*p+i;if v.values[a]==0.||v.values[z]==0.{continue;}
            support[i]=1.;let d=(0..4).map(|c|(media.values[c*f*p+z]-media.values[c*f*p+a]).abs()).sum::<f32>()/8.;
            activity[i]=activity[i].max(d);delta_sum+=d as f64;if times[t]>times[t-1]{timed_delta+=d as f64;time_sum+=times[t]-times[t-1];}observations+=1;
        }
        let d=activity[i]as f64;weight+=d;cx+=d*(x as f64+0.5)/w as f64;cy+=d*(y as f64+0.5)/h as f64;
    }}
    let mean=if observations>0{delta_sum/observations as f64}else{0.};
    let observation=json!({"kind":"observed-pixel-change","mean":mean,"changePerSecond":(time_sum>0.).then(||timed_delta/time_sum),"support":observations,
        "changeCenterX":(weight>0.).then(||cx/weight),"changeCenterY":(weight>0.).then(||cy/weight)});
    Ok((rec(&[1,4,h,w],image),rec(&[1,1,h,w],activity),rec(&[1,1,h,w],support),observation))
}
fn correspondence(media:&Tensor,v:&Tensor,times:&[f64],b:&mut Budget<'_>)->Result<(Value,Value,Value)>{
    let(f,h,w)=axes(media)?;let p=h*w;
    let mut scans=Vec::new();let mut support=Vec::new();
    for t in 0..times.len(){
        b.charge(32*32*16,0)?;let mut rgba=vec![0u8;4096];let mut actual=vec![false;1024];
        for y in 0..32{for x in 0..32{
            let sy=((2*y+1)*h/64).min(h-1);let sx=((2*x+1)*w/64).min(w-1);
            let at=t*p+sy*w+sx;let k=y*32+x;
            if v.values[at]>0.{
                for c in 0..4{rgba[4*k+c]=((media.values[c*f*p+at]+1.)*127.5).round().clamp(0.,255.)as u8;}
                actual[k]=rgba[4*k+3]>0;
            }
        }}
        scans.push(rgba);support.push(actual);
    }
    let patch=|s:&[bool],x:i32,y:i32|->bool{
        (2..=29).contains(&x)&&(2..=29).contains(&y)&&(-2..=2).all(|dy|(-2..=2).all(|dx|s[((y+dy)*32+x+dx)as usize]))
    };
    let mut sums=[[0f64;2];16];let mut counts=[0usize;16];let mut rows=Vec::new();
    for t in 1..scans.len(){b.check()?;let mut regions=Vec::new();
        for k in 0..16{
            let (x,y)=(4+8*(k%4) as i32,4+8*(k/4) as i32);
            let sample=if patch(&support[t-1],x,y){
                crate::knowledge_media::animation_correspondence(&scans[t-1],&scans[t],x,y,b)?
                    .filter(|(d,_)|patch(&support[t],x+d[0].round()as i32,y+d[1].round()as i32))
            }else{None};
            let observation=sample.map(|(d,margin)|{
                let vector=[d[0]/32.,d[1]/32.];counts[k]+=1;sums[k][0]+=vector[0];sums[k][1]+=vector[1];
                json!({"displacement":vector,"distinctMatchMargin":margin})
            });
            regions.push(observation);
        }
        rows.push(json!({"from":times[t-1],"to":times[t],"regions":regions}));
    }
    let direction=counts.iter().enumerate().map(|(i,n)|
        if *n==0{Value::Null}else{json!([((sums[i][0]/ *n as f64)*1000.).round() as i32,((sums[i][1]/ *n as f64)*1000.).round() as i32,*n])}).collect::<Vec<_>>();
    let mut appearance=Vec::new();
    for k in 0..16{let mut rgba=[0u32;4];let mut n=0u32;
        for y in 8*(k/4)..8*(k/4+1){for x in 8*(k%4)..8*(k%4+1){let at=y*32+x;if support[0][at]{n+=1;for c in 0..4{rgba[c]+=scans[0][at*4+c]as u32;}}}}
        appearance.push(if n==0{Value::Null}else{json!([rgba[0]/n,rgba[1]/n,rgba[2]/n,n])});
    }
    Ok((json!({"kind":"reversible-screen-correspondence","grid":[4,4],"intervals":rows,"cameraMotionKnown":false}),
        json!({"kind":"motion","displacementMilliAndSupport":direction}),json!({"kind":"opening-spatial-raster","rgbAndSupport":appearance})))
}
fn tokens(raw:&str,cap:usize,lex:&Value,b:&mut Budget<'_>)->Result<Vec<i64>>{
    let c=b.cancellation();let mut n=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let ids=crate::owned_decode::literal_observed_tokens(raw.as_bytes(),lex,&mut n,c);b.record_observed(n.work,0,false)?;
    let ids=ids?;if ids.len()>cap{return Err("E_MODEL: complete animation observation token capacity".into());}
    Ok(ids.into_iter().map(|n|n as i64).collect())
}
fn put(fields:&mut serde_json::Map<String,Value>,k:&str,v:Value)->Result<()>{
    if fields.insert(k.into(),v).is_some(){return Err("E_EVIDENCE: animation supervision cannot be caller supplied".into());}Ok(())
}
pub(crate) fn admit(a:&Value,recipe:&Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    if !enabled(a){return Ok(());}
    let s=recipe["stages"].as_array().filter(|s|s.len()==ROLES.len()).ok_or("E_MODEL: actual animation curriculum stages")?;
    let mut total=0;for(i,role)in ROLES.iter().enumerate(){b.branch()?;let stage=&s[i];
        if stage["graph"]!=*role||!graphs.contains_key(*role){return Err("E_MODEL: exact temporal acquisition role ordering".into());}
        total+=stage["weight"].as_u64().ok_or("E_MODEL: animation stage weight")?;
    }
    if recipe["steps"].as_u64().is_none_or(|v|v<total){return Err("E_MODEL: all animation roles require actual optimization".into());}
    let codec=&graphs["temporal-codec"];
    for(role,output)in [(0,"reconstruction"),(0,"frame_delta"),(0,"row_delta"),(0,"column_delta"),(1,"velocity"),(2,"velocity")]{
        let target=match output{"reconstruction"=>"media","velocity"=>"latent",s=>s};
        let validity=format!("/{target}_valid");
        if s[role]["objectives"].as_array().is_none_or(|o|!o.iter().any(|o|o["output"]==output&&o["validity"]==validity)){
            return Err("E_MODEL: E04 padded windows cannot supervise observed animation objectives".into());
        }
    }
    let _=encoder(codec,&graphs["temporal-flow"]["inputs"]["state"]["shape"])?;
    Ok(())
}
pub(crate) fn slice_ceiling(a:&Value,r:&Value,cp:&Value,counts:&BTreeMap<String,u64>,b:&mut Budget<'_>)->Result<Option<u64>>{
    if !enabled(a){return Ok(None);}
    let stages=r["stages"].as_array().ok_or("E_MODEL: animation stage roster")?;
    let total=stages.iter().try_fold(0u64,|sum,s|sum.checked_add(s["weight"].as_u64().unwrap_or(0)).ok_or("E_LIMIT: animation schedule"))?;
    if total==0{return Err("E_MODEL: empty animation schedule".into());}
    let mut pos=cp["step"].as_u64().unwrap_or(0)%total;
    for s in stages{b.branch()?;let w=s["weight"].as_u64().unwrap_or(0);if pos<w{
        return Ok(Some((w-pos).min(*counts.get(operative::field(s,"name")?).filter(|n|**n>0).ok_or("E_EVIDENCE: animation corpus population")?).min(if s["graph"]=="native-conditioning"{1}else{u64::MAX})));
    }pos-=w;}
    Err("E_INVARIANT: temporal curriculum stage".into())
}
pub(crate) fn derive(a:&Value,checked:&Checked,cp:&Value,store:&dyn CheckpointStorage,rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    if !enabled(a){return Ok(0);}
    let mut held=0u64;
    for ((name,ordinal),shared) in rows.iter_mut(){
        b.check()?;let stage=checked.recipe["stages"].as_array().and_then(|s|s.iter().find(|s|s["name"]==*name)).ok_or("E_MODEL: animation stage")?;
        let role=operative::field(stage,"graph")?;let graph=&checked.graphs[role];let codec=&checked.graphs["temporal-codec"];
        let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased animation study")?;
        let source=actual_source(row)?.clone();
        let media=tensor_for(&row["fields"]["media"],&codec["inputs"]["media"])?;
        let valid=tensor_for(&row["fields"]["valid"],&Value::Null)?;mask(&media,&valid)?;
        let scratch=(media.values.len()as u64).checked_mul(if role=="temporal-codec"{320}else{64}).ok_or("E_LIMIT: animation sample memory")?;
        if scratch>b.limits.memory_bytes.saturating_sub(held){return Err("E_RESOURCE_EXHAUSTED: animation sample workspace".into());}
        let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual video fields")?;
        fields.remove("valid");
        if role=="temporal-codec"{
            put(fields,"media_valid",rec(&media.shape,valid.values.clone()))?;
            for(axis,key)in[(2,"frame_delta"),(3,"row_delta"),(4,"column_delta")]{
                let(d,v)=adjacent(&media,&valid,axis,b)?;put(fields,key,d)?;put(fields,&format!("{key}_valid"),v)?;
            }
        }else{
            let times=source["clock"]["positions"].as_array().ok_or("E_EVIDENCE: actual video presentation positions")?.iter().map(|q|{
                let n=q["numerator"].as_f64().ok_or("E_TYPE: presentation numerator")?;
                let d=q["denominator"].as_f64().filter(|v|*v>0.).ok_or("E_TYPE: presentation denominator")?;
                Ok(n/d)
            }).collect::<Result<Vec<f64>>>()?;
            let (image,activity,support,observation)=evidence(&media,&valid,&times,b)?;
            let (tracks,motion,scene)=if role=="edit-localization"{(Value::Null,Value::Null,Value::Null)}else{correspondence(&media,&valid,&times,b)?};
            let tokenizer=crate::native_session::artwork_corpus_tokenizer(a,b)?;
            let elapsed=times.last().copied().unwrap()-times[0];
            let brief=format!("Animate {} observed frames over {:.6} seconds; preserve spatial appearance.",times.len(),elapsed);
            let cap=graph["inputs"]["brief_tokens"]["shape"][1].as_u64().ok_or("E_MODEL: animation context capacity")?as usize;
            let mut ids=tokens(&brief,cap,&tokenizer,b)?;ids.resize(cap,0);
            put(fields,"brief_tokens",json!({"shape":[1,cap],"dtype":"int32","values":ids}))?;
            if role!="artwork-correspondence"{fields.remove("media");}
            if matches!(role,"temporal-flow"|"native-conditioning"){
                if cp["cursors"]["stage-0"].as_u64().unwrap_or(0)==0{return Err("E_INCOMPLETE: actual acquired animation codec checkpoint required".into());}
                let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
                let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
                let mut numeric=Numeric::new(b.limits.memory_bytes.saturating_sub(scratch+held),b.limits.work.saturating_sub(b.work));let c=b.cancellation();
                let acquired=Acquired{saved:cp,store};
                let outcome=(||{
                    let latent=owned_inference::execute(&program,&BTreeMap::from([("media".to_owned(),media.clone())]),&acquired,&mut numeric,c)?
                        .remove("latent").ok_or("E_INTEGRITY: actual temporal encoder output")?;
                    if latent.shape!=shape{return Err("E_MODEL: actual E04 latent extent".into());}
                    coordinates(latent,&json!({"original":source["sha256"],"clock":source["clock"]["frameClockDigest"],"window":source["window"],"stage":name,"ordinal":ordinal,"step":cp["step"],"seed":checked.recipe["seed"]}),&mut numeric,c)
                })();b.record_observed(numeric.work,0,false)?;let(state,time,velocity)=outcome?;
                put(fields,"state",rec(&shape,state.values))?;put(fields,"time",rec(&[1],vec![time]))?;
                put(fields,"target_velocity",rec(&shape,velocity.values))?;put(fields,"latent_valid",latent_mask(&valid,&shape,b)?)?;
            }
            if matches!(role,"native-conditioning"|"spatial-motion"){
                // Only extant opening-frame evidence enters conditioning. Do
                // not leak future motion labels into the native flow inputs.
                let(_,h,w)=axes(&media)?;
                let construction=json!({"kind":"observed-raster","width":w,"height":h});
                let mut profile=a["source"]["animationProfile"]["construction"].clone();profile["maximum_depth"]=json!(8);
                let typed=crate::native_session::typed_geometry(&construction,&profile,&tokenizer["merges"],b)?;
                for(k,v)in typed.as_object().ok_or("E_MODEL: actual animation typed fields")?{put(fields,k,v.clone())?;}
            }
            if matches!(role,"native-conditioning"|"edit-localization"){put(fields,"image",image.clone())?;}
            if role=="artwork-correspondence"{fields.insert("media".into(),image);}
            if role=="edit-localization"{put(fields,"editable",activity)?;put(fields,"editable_valid",support)?;}
            if matches!(role,"spatial-motion"|"spatial-construction"|"artwork-correspondence"){
                let cap=graph["inputs"]["tokens"]["shape"][1].as_u64().ok_or("E_MODEL: animation observation sequence")?as usize;
                let target=match role{"spatial-motion"=>motion.clone(),"spatial-construction"=>scene.clone(),
                    _=>json!({"kind":"artwork-correspondence","regions":motion["displacementMilliAndSupport"]})};
                let seq=tokens(&serde_json::to_string(&target)?,cap+1,&tokenizer,b)?;
                if seq.len()<2{return Err("E_EVIDENCE: complete temporal observation".into());}
                let mut x=seq[..seq.len()-1].to_vec();let mut y=seq[1..].to_vec();x.resize(cap,0);y.resize(cap,-100);
                put(fields,"tokens",json!({"shape":[1,cap],"dtype":"int32","values":x}))?;
                put(fields,"targets",json!({"shape":[1,cap],"dtype":"int32","values":y}))?;
            }
            row["animationObservation"]=observation;row["animationCorrespondence"]=tracks;
            row["animationOpeningStructure"]=scene;
        }
        let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual animation sample extent".into());}
        held=held.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/2).ok_or("E_RESOURCE_EXHAUSTED: animation derived population")?;
    }Ok(held)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_temporal_differences_respect_channels_and_padding()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let shape=vec![1,4,3,2,2];
        let mut samples=vec![0.;48];let mut support=vec![1.;48];
        for c in 0..4{samples[c*12+4]=0.5;support[c*12+8..c*12+12].fill(0.);}
        let media=Tensor{shape:shape.clone(),values:samples};
        let valid=Tensor{shape,values:support};mask(&media,&valid)?;
        let(d,v)=adjacent(&media,&valid,2,&mut b)?;
        assert_eq!(d["shape"],json!([1,4,2,2,2]));
        assert_eq!(d["values"][0],0.5);assert_eq!(v["values"][0],1.0);assert_eq!(v["values"][4],0.0);
        let(_,_,validity,observed)=evidence(&media,&valid,&[0.,0.04],&mut b)?;
        assert_eq!(validity["values"][0],1.0);assert_eq!(observed["support"],4);
        assert!(observed["mean"].as_f64().unwrap()>0.);
        Ok(())
    }
}
