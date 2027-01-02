//! Partial semantic acquisition, separate from the fully supervised E08
//! continuation. Use a completed raw visual pyramid and actual reviewed
//! source aperture, never manufacture a complete mask, box, landmark,
//! decoder target, calibrated identity or negative label.
use super::*;
use crate::native_session::recognition_concepts as concepts;
use crate::owned_artwork_corpus::reviewed_regions::decode_observed_runs;
#[path="initial_raw_aperture_spatial.rs"]mod spatial;
use std::sync::Arc;
#[path="initial_raw_aperture_cache.rs"]mod cache;
use cache::{encode_field,decode_field,read_original_page,read_semantic_page};

const BASIS:&str="asterion.e08-raw-aperture-feature/1";
fn digest(v:&Value)->Result<&str>{
    let s=v.as_str().filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||matches!(x,b'a'..=b'f')))
        .ok_or("E_EVIDENCE: exact partial recognition digest")?;Ok(s)
}
fn hash(v:&[u8])->String{format!("{:x}",Sha256::digest(v))}
fn ceil(a:u64,b:u64)->u64{a/b+u64::from(a%b!=0)}
fn num(a:u64,b:u64)->Result<u64>{Ok(a.checked_mul(b).ok_or("E_LIMIT: aperture projection coordinate")?)}

/// Extract the true learned shared multiscale fusion field, before the
/// private RGB/contrast reconstruction head. The architecture was already
/// authenticated against the actual exact raw source template.
fn feature_graph(graph:&Value)->Result<(Value,[usize;4])>{
    let output=operative::field(&graph["outputs"],"prediction")?;
    let nodes=graph["nodes"].as_array().ok_or("E_MODEL: raw visual pyramid")?;
    let head=nodes.last().filter(|n|n["id"]==output&&n["op"]=="conv").ok_or("E_MODEL: exact masked reconstruction head")?;
    let parts=head["inputs"].as_array().filter(|a|a.len()==3).ok_or("E_MODEL: raw visual head operands")?;
    let edge=parts[0].as_str().ok_or("E_MODEL: actual visual feature edge")?;
    let weights=parts[1].as_str().ok_or("E_MODEL: actual masked prediction weights")?;
    let bias=parts[2].as_str().ok_or("E_MODEL: actual masked prediction bias")?;
    if !weights.ends_with("masked_prediction.weight")||!bias.ends_with("masked_prediction.bias"){
        return Err("E_MODEL: not the acquired masked RGB head".into());
    }
    let descriptor=nodes.iter().find(|n|n["id"]==edge).ok_or("E_MODEL: actual learned shared field")?;
    let shape:[usize;4]=serde_json::from_value(descriptor["shape"].clone())?;
    if shape[0]!=1||shape.iter().any(|v|*v==0){return Err("E_SHAPE: actual learned spatial field".into());}
    let mut projected=graph.clone();projected["outputs"]=json!({"field":edge});
    projected["nodes"].as_array_mut().unwrap().pop();
    let params=projected["parameters"].as_object_mut().ok_or("E_MODEL: raw visual parameters")?;
    if params.remove(weights).is_none()||params.remove(bias).is_none(){return Err("E_MODEL: actual raw masked parameters".into());}
    Ok((projected,shape))
}

/// Count actual original support incidences in the normalized feature cells.
/// No outside pixel becomes a negative observation. Use integer interval
/// intersections, not a full original-sized boolean mask.
fn cell_counts(row:&Value,sha:&str,extent:[u64;2],gh:usize,gw:usize,b:&mut Budget<'_>)->Result<Vec<u64>>{
    let [h,w]=extent;
    if h==0||w==0||gh==0||gw==0{return Err("E_SHAPE: raw reviewed aperture support".into());}
    let cells=gh.checked_mul(gw).ok_or("E_LIMIT: reviewed aperture grid")?;
    if (cells as u64).checked_mul(8).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: aperture cells".into());}
    let mut result=vec![0u64;cells];let gh=gh as u64;let gw=gw as u64;
    decode_observed_runs(row,sha,extent,cells.checked_mul(8).ok_or("E_LIMIT: aperture cell bytes")?,true,b,|a,z,b|{
        let mut start=a;
        while start<z{
            b.check()?;
            let y=start/w;let base=y*w;let end=z.min(base.checked_add(w).ok_or("E_LIMIT: original row")?);
            let gy=num(y,gh)?/h;let mut x=start-base;
            while x<end-base{
                b.charge(1,0)?;
                let gx=num(x,gw)?/w;
                let stop=(end-base).min(ceil(num(gx+1,w)?,gw));
                if stop<=x{return Err("E_INVARIANT: exact aperture interval".into());}
                let index=usize::try_from(num(gy,gw)?.checked_add(gx).ok_or("E_LIMIT: aperture cell index")?)?;
                result[index]=result[index].checked_add(stop-x).ok_or("E_LIMIT: reviewed aperture incidence")?;
                x=stop;
            }
            start=end;
        }
        Ok(())
    })?;
    if result.iter().try_fold(0u64,|a,v|a.checked_add(*v)).ok_or("E_LIMIT: aperture support sum")?!=
        row["source_support_json"]["sourcePixelCount"].as_u64().ok_or("E_EVIDENCE: reviewed aperture support count")?{
        return Err("E_INTEGRITY: projected aperture incidence changed".into());
    }
    Ok(result)
}
fn query_counts(rect:&Value,extent:[u64;2],gh:usize,gw:usize,b:&mut Budget<'_>)->Result<Vec<u64>>{
    let [x,y,w,h]:[u64;4]=serde_json::from_value(rect.clone())?;
    let [eh,ew]=extent;
    let right=x.checked_add(w).filter(|r|w>0&&*r<=ew).ok_or("E_RANGE: explicit query aperture")?;
    let bottom=y.checked_add(h).filter(|r|h>0&&*r<=eh).ok_or("E_RANGE: explicit query aperture")?;
    let mut weights=Vec::with_capacity(gh.checked_mul(gw).ok_or("E_LIMIT: query aperture cells")?);
    for row in 0..gh as u64{for col in 0..gw as u64{
        b.charge(1,0)?;
        let low_y=ceil(num(row,eh)?,gh as u64).max(y);
        let high_y=ceil(num(row+1,eh)?,gh as u64).min(bottom);
        let low_x=ceil(num(col,ew)?,gw as u64).max(x);
        let high_x=ceil(num(col+1,ew)?,gw as u64).min(right);
        weights.push(num(high_x.saturating_sub(low_x),high_y.saturating_sub(low_y))?);
    }}
    if weights.iter().try_fold(0u64,|a,v|a.checked_add(*v))!=Some(num(w,h)?){return Err("E_INTEGRITY: explicit query aperture incidence".into());}
    Ok(weights)
}
fn pool(field:&Tensor,weights:&[u64],b:&mut Numeric,c:&AtomicBool)->Result<Vec<f64>>{
    let [1,d,h,w]=field.shape.as_slice() else{return Err("E_SHAPE: learned raw feature field".into());};
    let cells=h.checked_mul(*w).ok_or("E_LIMIT: raw aperture pooling cells")?;
    if cells!=weights.len()||field.values.len()!=cells.checked_mul(*d).ok_or("E_LIMIT: learned raw features")?{
        return Err("E_SHAPE: learned raw feature field and actual support".into());}
    let count=weights.iter().try_fold(0u64,|a,v|a.checked_add(*v)).filter(|v|*v>0).ok_or("E_EVIDENCE: empty aperture")?;
    b.charge(u64::try_from(field.values.len())?.checked_mul(3).ok_or("E_LIMIT: aperture pooling work")?,c)?;
    let mut feature=Vec::with_capacity(*d);let mut norm=0.;
    for channel in 0..*d{
        let mut value=0.;
        for (f,n) in field.values[channel*cells..(channel+1)*cells].iter().zip(weights){
            if !f.is_finite(){return Err("E_NUMERIC: raw aperture feature".into());}
            value+=f64::from(*f)*(*n as f64/count as f64);
        }
        norm+=value*value;feature.push(value);
    }
    if norm<=0.||!norm.is_finite(){return Err("E_EVIDENCE: no usable acquired aperture representation".into());}
    let norm=norm.sqrt();for v in &mut feature{*v/=norm;}Ok(feature)
}
/// Native original decoding: verify the full compressed bytes and actual
/// orientation extent, then execute the same acquired encoder graph. The
/// pooled field may contain contextual receptive-field information and is
/// not certified pixel-wise semantic segmentation.
fn original_field(root:&std::path::Path,original:&Value,graph:&Value,source:&dyn ParameterSource,b:&mut Budget<'_>,c:&AtomicBool)->Result<(Tensor,[u64;2])>{
    let sha=digest(&original["source"])?;
    let codec=operative::field(original,"codec")?;
    if !matches!(codec,"png"|"jpeg"|"webp"){return Err("E_TYPE: raw aperture original still codec".into());}
    let raw=if let Some(size)=original["originalFileBytes"].as_u64(){
        use std::io::Read;
        if original.get("recognition").is_some()||size==0||size>b.limits.memory_bytes.saturating_sub(65536){
            return Err("E_RESOURCE_EXHAUSTED: exact original file or ambiguous inline input".into());
        }
        let path=root.join(format!("e08-raw-original-{sha}.bin"));
        let metadata=std::fs::symlink_metadata(&path)?;
        if !metadata.file_type().is_file()||metadata.len()!=size{return Err("E_INTEGRITY: exact original file extent".into());}
        let mut file=std::fs::File::open(path)?;
        let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(size)?)?;
        let mut buf=[0u8;65536];
        loop{
            if c.load(std::sync::atomic::Ordering::Relaxed){return Err("E_CANCELLED: raw original file read".into());}
            let n=file.read(&mut buf)?;if n==0{break;}
            if raw.len()as u64+n as u64>size{return Err("E_INTEGRITY: original file changed extent".into());}
            b.charge(n as u64,n as u64)?;raw.extend_from_slice(&buf[..n]);
        }
        if raw.len()as u64!=size{return Err("E_INTEGRITY: short exact original file".into());}
        raw
    }else{
        let encoded=operative::field(original,"recognition")?;
        if encoded.is_empty()||encoded.len()%2!=0||encoded.len()as u64>b.limits.memory_bytes{
            return Err("E_RESOURCE_EXHAUSTED: actual compressed reviewed original".into());
        }
        let mut raw=Vec::new();raw.try_reserve_exact(encoded.len()/2)?;
        for pair in encoded.as_bytes().chunks_exact(2){
            b.charge(1,0)?;
            if !pair.iter().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){return Err("E_TYPE: literal original bytes".into());}
            raw.push(u8::from_str_radix(std::str::from_utf8(pair)?,16)?);
        }
        raw
    };
    if hash(&raw)!=sha{return Err("E_INTEGRITY: reviewed original changed".into());}
    let extent:[u64;2]=serde_json::from_value(original["extent"].clone())?;
    let maximum=usize::try_from(extent[0].checked_mul(extent[1]).filter(|v|*v>0).ok_or("E_LIMIT: actual oriented source extent")?)?;
    let input_shape:[usize;4]=serde_json::from_value(graph["inputs"]["image"]["shape"].clone())?;
    if input_shape[0]!=1||input_shape[1]!=3{return Err("E_MODEL: actual acquired raw encoder input".into());}
    let memory=b.limits.memory_bytes.checked_sub(raw.len()as u64+65536).ok_or("E_RESOURCE_EXHAUSTED: exact raw source")?;
    let mut numeric=Numeric::new(memory,b.limits.work.saturating_sub(b.work));
    let (image,observed,_,actual,_,_)=crate::owned_video::image_color::condition_slice(&raw,codec,maximum,None,
        [u32::try_from(input_shape[3])?,u32::try_from(input_shape[2])?],&mut numeric,c)?;
    if actual!=sha||[u64::from(observed.1),u64::from(observed.0)]!=extent{return Err("E_INTEGRITY: actual reviewed original orientation extent".into());}
    let pixels=image.width()as usize*image.height()as usize;
    let mut values=Vec::with_capacity(pixels*3);
    for channel in 0..3{for px in image.pixels(){values.push(f32::from(px[channel])/127.5-1.);}}
    drop(image);drop(raw);
    let input=Tensor::new(input_shape.to_vec(),values)?;
    let fields=owned_inference::execute(graph,&BTreeMap::from([("image".to_owned(),input)]),source,&mut numeric,c)?;
    let field=fields.into_iter().find(|(name,_)|name=="field").ok_or("E_MODEL: retained actual raw field")?.1;
    b.record_observed(numeric.work,0,false)?;
    Ok((field,extent))
}
/// Reopen one exact already-admitted reviewed source page for the local
/// group pass. This does not re-download, re-decode or re-encode originals.
/// Pooled fitting and local fitting use the same actual field and incidence
/// function; local study and held passes are independently ordered.
fn spatial_page(root:&std::path::Path,descriptor:&Value,edition:&str,shape:[usize;4],b:&mut Budget<'_>)->Result<spatial::Original>{
    let original=read_original_page(root,descriptor,b)?;
    // The parsed verified page remains live while its exact numeric field
    // and reviewed support masks are decoded; admit both at the same time.
    let page_bytes=value_bytes(&original,b.limits.memory_bytes,0)?;
    let available=b.limits.memory_bytes.checked_sub(page_bytes).ok_or("E_RESOURCE_EXHAUSTED: streamed local source control page")?;
    b.with_memory_cap(available,|b|{
    let sha=digest(&original["source"])?;let group=digest(&original["qualificationGroup"])?;
    let held=match original["partition"].as_str(){Some("study")=>false,Some("held")=>true,_=>return Err("E_EVIDENCE: spatial page partition".into())};
    let extent:[u64;2]=serde_json::from_value(original["extent"].clone())?;
    if extent.contains(&0){return Err("E_SHAPE: spatial original extent".into())}
    let field=decode_field(&original["cachedField"],extent,sha,edition,shape,b)?;
    let mut retained=(field.values.len()as u64).checked_mul(4).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: streamed field")?;
    let records=original["reviews"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: reviewed spatial page")?;
    let mut cache=BTreeMap::<String,(&Value,Arc<[u64]>)>::new();let mut exact=BTreeSet::new();
    let mut reviews=Vec::new();
    for row in records{
        let aperture=operative::field(row,"aperture")?.to_owned();
        let term=operative::field(row,"term")?.to_owned();
        if !exact.insert((aperture.clone(),term.clone())){return Err("E_EVIDENCE: duplicate reviewed spatial label".into())}
        let support=&row["source_support_json"];
        let counts=if let Some((old,weights))=cache.get(&aperture){
            if *old!=support{return Err("E_INTEGRITY: conflicting spatial page aperture".into())}
            weights.clone()
        }else{
            let weights=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|cell_counts(row,sha,extent,shape[2],shape[3],b))?;
            retained=retained.checked_add((weights.len()as u64).checked_mul(8).and_then(|n|n.checked_add(128+aperture.len()as u64)).ok_or("E_LIMIT: streamed observed support")?).ok_or("E_LIMIT: streamed observed support")?;
            let weights=Arc::<[u64]>::from(weights);cache.insert(aperture,(support,weights.clone()));weights
        };
        // Same source, proof, explicit polarity and term validation as
        // pooled evidence. No unreviewed background is added.
        let evidence=evidence_row(row,sha,group,&[])?;
        retained=retained.checked_add(128+term.len()as u64).ok_or("E_LIMIT: streamed observed review")?;
        if retained>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: streamed local page".into())}
        reviews.push(spatial::Review{term,positive:evidence["positive"]==true,counts});
    }
    Ok(spatial::Original{sha:sha.into(),group:group.into(),held,field,reviews})
    })
}
fn evidence_row(record:&Value,sha:&str,group:&str,embedding:&[f64])->Result<Value>{
    let polarity=record["positive"].as_u64().filter(|v|*v<=1).ok_or("E_EVIDENCE: actual explicit positive or negative review")?;
    let term=operative::field(record,"term")?;
    digest(&record["proof"])?;
    if !term.as_bytes().iter().all(|n|n.is_ascii_alphanumeric()||matches!(n,b'-'|b'_'|b'.'|b':'))||record["source_sha"]!=sha||
        record["scope"]!="subject"||operative::field(record,"aperture")?.is_empty(){return Err("E_EVIDENCE: reviewed subject term".into());}
    Ok(json!({"scope":"subject","term":term,"source":sha,"qualificationGroup":group,"aperture":record["aperture"],
        "positive":polarity==1,"embedding":embedding}))
}
fn fit_banks(edition:&str,study:&[Value],held:&[Value],b:&mut Budget<'_>,c:&AtomicBool)->Result<(Value,Value)>{
    if study.is_empty(){return Err("E_EVIDENCE: actual positively or negatively reviewed aperture study population".into());}
    let groups:BTreeSet<_>=study.iter().map(|r|digest(&r["qualificationGroup"])).collect::<Result<_>>()?;
    if held.iter().any(|r|digest(&r["qualificationGroup"]).map_or(true,|g|groups.contains(g))){
        return Err("E_EVIDENCE: partial concept held source group overlaps study".into());}
    let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
    let model=concepts::fit(&json!({"edition":edition,"examples":study}),&mut numeric,c)?;
    let mut results=Vec::new();
    for row in held{
        let observed=concepts::predict(&json!({"edition":edition,"source":row["source"],"scope":"subject","embedding":row["embedding"],"model":model}),&mut numeric,c)?;
        results.push(json!({"source":row["source"],"qualificationGroup":row["qualificationGroup"],"aperture":row["aperture"],
            "term":row["term"],"positive":row["positive"],"proposals":observed}));
    }
    b.record_observed(numeric.work,0,false)?;
    Ok((model,json!(results)))
}

pub(super) fn run(request:&Value,raw_request:&[u8],previous:&[u8],payload:&Value,payload_raw:&[u8],signer:Digest,grant:&Grant,b:&mut Budget<'_>,c:&AtomicBool)->Result<Vec<u8>>{
    if !super::super::visual_pretraining::selected(request)||payload["canonicalWrite"]!=false||
        payload["rawCheckpointSha256"]!=hash(previous)||payload["rawRequestSha256"]!=hash(raw_request){
        return Err("E_SCOPE: exact signed raw E08 checkpoint and partial review population".into());}
    let mut prior=parse(previous,b)?;
    if prior["complete"]!=true{return Err("E_INCOMPLETE: completed raw visual acquisition".into());}
    let saved=checkpoint(&mut prior,request,&hash(raw_request),&signer.to_string(),Some(grant))?;
    let work=grant.open(request,b)?;storage::verify(&work,request,&saved,b)?;
    let checked=admit(request,b)?;
    let stage=checked.recipe["stages"].as_array().filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_MODEL: raw visual stage")?;
    let original_graph=checked.graphs.get(operative::field(stage,"graph")?).ok_or("E_MODEL: raw visual graph")?;
    let (graph,shape)=feature_graph(original_graph)?;
    let graph_bytes=value_bytes(&graph,b.limits.memory_bytes,0)?;
    let payload_bytes=value_bytes(payload,b.limits.memory_bytes,0)?;
    b.limits.memory_bytes=b.limits.memory_bytes.checked_sub(graph_bytes.checked_add(payload_bytes).ok_or("E_LIMIT: partial recognition envelope")?).ok_or("E_RESOURCE_EXHAUSTED: partial recognition envelope")?;
    let source=Parameters{work:&work,saved:Some(&saved),seed:&checked.recipe["seed"],declarations:&checked.parameters};
    let edition=hash(&serde_json::to_vec(&json!({"basis":BASIS,"request":hash(raw_request),"checkpoint":hash(previous),"graph":graph["outputs"],"shape":shape}))?);
    let originals=payload["originals"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact actual reviewed source population")?;
    if matches!(payload["schema"].as_str(),Some("asterion.e08-raw-ordinary-semantic-fit/1"|"asterion.e08-raw-ordinary-semantic-paged-fit/1"|"asterion.e08-raw-ordinary-semantic-observe/1")){
        let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
        let paged=payload["schema"]=="asterion.e08-raw-ordinary-semantic-paged-fit/1";
        let result=if paged||payload["schema"]=="asterion.e08-raw-ordinary-semantic-fit/1"{
            if let Some(priors)=payload["priorModels"].as_array(){for item in priors{
                let model=&item["model"];
                if model["rawRequestSha256"]!=hash(raw_request)||model["rawCheckpointSha256"]!=hash(previous)||
                    model["rawEncoderEdition"]!=edition||model["producerRevision"]!=hash(previous)||model["producerNamespace"]!=edition{
                    return Err("E_EVIDENCE: prior semantic mode belongs to another raw encoder edition".into());
                }
            }}
            let fit=json!({"concept":payload["concept"],"sources":originals,"priorModels":payload["priorModels"],"allowImageScope":payload["allowImageScope"],"allowContextScope":payload["allowContextScope"],"allowDiscriminativeFit":payload["allowDiscriminativeFit"],"allowRegionalContrast":payload["allowRegionalContrast"],"allowDensityStudy":payload["allowDensityStudy"]});
            let mut result=if paged{
                concepts::ordinary_motifs::semantic_fit_paged(&fit,&mut numeric,c,|descriptor,numeric|{
                    let cap=numeric.max_bytes.saturating_sub(numeric.live_bytes);
                    let page=b.with_memory_cap(cap,|b|read_semantic_page(&work.root,descriptor,b))?;
                    // The disk/parser work is charged by the outer budget;
                    // reduce remaining numerical work rather than double count.
                    numeric.max_work=b.limits.work.saturating_sub(b.work);
                    let bytes=value_bytes(&page,cap,0)?;
                    Ok((page,bytes))
                })?
            }else{concepts::ordinary_motifs::semantic_fit(&fit,&mut numeric,c)?};
            for model in result["models"].as_array_mut().ok_or("E_SHAPE: raw semantic model roster")?{
                model["producerRevision"]=json!(hash(previous));
                model["producerNamespace"]=json!(edition);
                model["rawRequestSha256"]=json!(hash(raw_request));
                model["rawCheckpointSha256"]=json!(hash(previous));
                model["rawEncoderEdition"]=json!(edition);
            }
            if let Some(study)=result.get_mut("densityStudy"){
                study["rawRequestSha256"]=json!(hash(raw_request));
                study["rawCheckpointSha256"]=json!(hash(previous));
                study["rawEncoderEdition"]=json!(edition);
            }
            result
        }else{
            let original=originals.first().filter(|_|originals.len()==1).ok_or("E_SCOPE: one exact raw semantic query")?;
            for item in payload["models"].as_array().ok_or("E_SHAPE: raw semantic model roster")?{
                let model=&item["model"];
                if model["rawRequestSha256"]!=hash(raw_request)||model["rawCheckpointSha256"]!=hash(previous)||
                    model["rawEncoderEdition"]!=edition||model["producerRevision"]!=hash(previous)||model["producerNamespace"]!=edition{
                    return Err("E_EVIDENCE: semantic vocabulary belongs to another raw encoder edition".into());
                }
            }
            concepts::ordinary_motifs::semantic_observe(&json!({"source":original,"models":payload["models"],
                "returnGeometry":payload["returnGeometry"],"geometryObservations":payload["geometryObservations"]}),&mut numeric,c)?
        };
        b.record_observed(numeric.work,0,false)?;
        let mut reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "ordinarySemantic":result,"reviewOnly":true,"calibrated":false,"canonicalWrite":false,"automaticFilingAuthority":false,
            "heldEncoderUnseenEstablished":false});
        if paged{reply["jointPagedOriginalCount"]=json!(originals.len());}
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    if matches!(payload["schema"].as_str(),Some("asterion.e08-raw-ordinary-project/1"|"asterion.e08-raw-ordinary-fit/1"|"asterion.e08-raw-ordinary-observe/1")){
        // Independent, first-use visual vocabulary. All actions are pinned
        // to the same actual acquired raw pyramid; never a high-level
        // qualified E08 prerequisite or a synthetic semantic observation.
        let mut numeric=Numeric::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));
        let result=match payload["schema"].as_str().unwrap(){
            "asterion.e08-raw-ordinary-project/1"=>{
                let cell=originals.first().filter(|_|originals.len()==1).ok_or("E_SCOPE: one exact raw overview")?;
                let sha=digest(&cell["source"])?;
                let extent:[u64;2]=serde_json::from_value(cell["extent"].clone())?;
                if extent.contains(&0){return Err("E_SHAPE: actual ordinary overview extent".into())}
                let dims:[usize;4]=serde_json::from_value(graph["inputs"]["image"]["shape"].clone())?;
                if dims[0]!=1||dims[1]!=3{return Err("E_SHAPE: actual raw encoder input".into())}
                let length=dims.iter().try_fold(1usize,|x,&v|x.checked_mul(v)).ok_or("E_LIMIT: current encoder input")?;
                let rgb=operative::field(cell,"overviewRgb")?;
                if rgb.len()!=length.checked_mul(2).ok_or("E_LIMIT: current encoder RGB")?||rgb.len()as u64>numeric.max_bytes{
                    return Err("E_SHAPE: exact retained ordinary RGB view".into())
                }
                numeric.reserve((length as u64).checked_mul(5).ok_or("E_LIMIT: ordinary RGB")?)?;
                let mut raw=Vec::with_capacity(length);
                for pair in rgb.as_bytes().chunks_exact(2){
                    numeric.charge(1,c)?;
                    if !pair.iter().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){return Err("E_TYPE: raw overview bytes".into())}
                    raw.push(u8::from_str_radix(std::str::from_utf8(pair)?,16)?);
                }
                if hash(&raw)!=digest(&cell["pixelSha256"])?{return Err("E_INTEGRITY: retained ordinary overview changed".into())}
                let values=raw.into_iter().map(|x|f32::from(x)/127.5-1.).collect();
                let input=Tensor::new(dims.to_vec(),values)?;
                let fields=owned_inference::execute(&graph,&BTreeMap::from([("image".to_owned(),input)]),&source,&mut numeric,c)?;
                let field=fields.into_iter().find(|(name,_)|name=="field").ok_or("E_MODEL: actual acquired raw field")?.1;
                if field.shape.as_slice()!=shape.as_slice(){return Err("E_SHAPE: actual learned raw field changed".into())}
                numeric.reserve(field.bytes()?)?;
                json!({"source":sha,"pixelSha256":cell["pixelSha256"],"projection":concepts::ordinary_motifs::project_field(&field,extent,&mut numeric,c)?})
            },
            "asterion.e08-raw-ordinary-fit/1"=>concepts::ordinary_motifs::fit(&json!({"sources":originals}),&mut numeric,c)?,
            _=>{
                let source=originals.first().filter(|_|originals.len()==1).ok_or("E_SCOPE: ordinary query source")?;
                concepts::ordinary_motifs::observe(&json!({"phase":payload["phase"],"source":source,"models":payload["models"]}),&mut numeric,c)?
            }
        };
        b.record_observed(numeric.work,0,false)?;
        let reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "ordinaryMotifs":result,"reviewOnly":true,"calibrated":false,"canonicalWrite":false,"automaticFilingAuthority":false,
            "heldEncoderUnseenEstablished":false});
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    if payload["schema"]=="asterion.e08-raw-aperture-extract/1"{
        if originals.len()!=1{return Err("E_SCOPE: one actual original per independently retained field page".into())}
        let original=&originals[0];let sha=digest(&original["source"])?;
        if original.get("cachedField").is_some(){return Err("E_EVIDENCE: extract requires exact original bytes".into())}
        let (field,extent)=original_field(&work.root,original,&graph,&source,b,c)?;
        if field.shape.as_slice()!=shape.as_slice(){return Err("E_SHAPE: actual learned field shape changed".into())}
        let page=encode_field(&field,extent,sha,&edition,b)?;
        let reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "fieldPage":page,"reviewOnly":true,"calibrated":false,"canonicalWrite":false,"automaticFilingAuthority":false});
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    if payload["schema"]=="asterion.e08-raw-unlabeled-paged-study/1"{
        if originals.len()!=3{return Err("E_SCOPE: discovery pair and independent evaluation member".into());}
        let mut rows=Vec::<spatial::UnlabeledRegion>::new();let mut retained=0u64;
        for (i,descriptor) in originals.iter().enumerate(){
            let page=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|read_original_page(&work.root,descriptor,b))?;
            if page["partition"]!=(if i==2{"held"}else{"study"}){return Err("E_SCOPE: fixed pre-observed evaluation partition".into());}
            let sha=digest(&page["source"])?.to_owned();let group=digest(&page["qualificationGroup"])?.to_owned();
            if group>sha||page.get("reviews").is_some(){return Err("E_SCOPE: no semantic labels in unlabeled study".into());}
            let extent:[u64;2]=serde_json::from_value(page["extent"].clone())?;
            let page_bytes=value_bytes(&page,b.limits.memory_bytes.saturating_sub(retained),0)?;
            let field=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained).saturating_sub(page_bytes),|b|
                decode_field(&page["cachedField"],extent,&sha,&edition,shape,b))?;
            let field_bytes=(field.values.len()as u64).checked_mul(4).ok_or("E_LIMIT: exact local study field")?;
            let counts=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained).saturating_sub(page_bytes).saturating_sub(field_bytes),|b|
                cell_counts(&page,&sha,extent,shape[2],shape[3],b))?;
            retained=retained.checked_add((field.values.len()as u64).checked_mul(4).and_then(|v|v.checked_add(counts.len()as u64*8+512)).ok_or("E_LIMIT: local study fields")?).ok_or("E_LIMIT: local study fields")?;
            if retained>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: local study fields".into());}
            rows.push(spatial::UnlabeledRegion{sha,group,extent,support:counts,field});
        }
        let study=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|spatial::unlabeled_recurrence(&rows,&edition,b))?;
        let reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "unlabeledRecurrence":study,"jointPagedOriginalCount":rows.len(),"reviewOnly":true,"calibrated":false,
            "heldEncoderUnseenEstablished":false,
            "canonicalWrite":false,"automaticFilingAuthority":false});
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    // Independent named source annotations use their actual bounded
    // rectangles and verified public attestations, not owner-review rows,
    // a signed K07 term or the encoder's own predictions. Partitioned
    // streamed local statistics remain on the existing acquired field.
    if payload["schema"]=="asterion.e08-grounded-open-concept-fit/1"{
        let term=operative::field(payload,"term")?;
        if !term.strip_prefix("OPEN0").is_some_and(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f'))){
            return Err("E_TYPE: separate grounded open concept identity".into())
        }
        let concept=operative::field(payload,"concept")?;
        if concept.is_empty()||payload["scope"]!="subject"{return Err("E_SCOPE: external semantic assertion".into())}
        let mut attested=Vec::new();let mut custody_bytes=0u64;let mut fit=BTreeSet::<String>::new();
        let mut hp=BTreeSet::<String>::new();let mut hn=BTreeSet::<String>::new();
        let mut fp=BTreeSet::<String>::new();let mut fn_=BTreeSet::<String>::new();
        let mut fit_issuers=BTreeSet::<String>::new();let mut held_issuers=BTreeSet::<String>::new();
        let mut fit_publishers=BTreeSet::<String>::new();let mut held_publishers=BTreeSet::<String>::new();
        let model=spatial::acquire_streamed(originals,&edition,b,|descriptor,b|{
            let page=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(custody_bytes),|b|read_original_page(&work.root,descriptor,b))?;
            let bytes=value_bytes(&page,b.limits.memory_bytes.saturating_sub(custody_bytes),0)?;
            b.with_memory_cap(b.limits.memory_bytes.saturating_sub(bytes).saturating_sub(custody_bytes),|b|{
                let sha=digest(&page["source"])?;let group=digest(&page["qualificationGroup"])?;
                let held=match page["partition"].as_str(){Some("study")=>false,Some("held")=>true,_=>return Err("E_SCOPE: external source partition".into())};
                let a=&page["independentAssertion"];
                let positive=a["positive"].as_bool().ok_or("E_EVIDENCE: explicit external polarity")?;
                let proof=digest(&page["attestationSha256"])?;let issuer=digest(&page["annotationPublicKey"])?;
                let publisher=operative::field(&page,"publisher")?;
                if group>sha||a["schema"]!="asterion.independent-visual-region-assertion/1"||a["scope"]!="subject"||
                    a["observation"]!="direct-independent-region-annotation"||a["originalSha256"]!=sha||a["concept"]!=concept||
                    a["extent"]!=page["extent"]||page.get("reviews").is_some()||page.get("recognition").is_some(){
                    return Err("E_EVIDENCE: exact external assertion and original field required".into())
                }
                let extent:[u64;2]=serde_json::from_value(page["extent"].clone())?;
                let bounds:[u64;4]=serde_json::from_value(a["bounds"].clone())?;
                if extent.contains(&0)||bounds==[0,0,extent[1],extent[0]]{return Err("E_EVIDENCE: specific bounded source region".into())}
                let field=decode_field(&page["cachedField"],extent,sha,&edition,shape,b)?;
                let field_bytes=(field.values.len()as u64).checked_mul(4).ok_or("E_LIMIT: external original field")?;
                let counts=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(field_bytes),|b|query_counts(&a["bounds"],extent,shape[2],shape[3],b))?;
                if held{
                    held_issuers.insert(issuer.to_owned());held_publishers.insert(publisher.to_owned());
                    if positive{hp.insert(group.to_owned());}else{hn.insert(group.to_owned());}
                }else{
                    fit_issuers.insert(issuer.to_owned());fit_publishers.insert(publisher.to_owned());
                    fit.insert(group.to_owned());if positive{fp.insert(group.to_owned());}else{fn_.insert(group.to_owned());}
                }
                let receipt=json!({"source":sha,"qualificationGroup":group,"attestationSha256":proof,"annotationPublicKey":issuer,
                    "publisher":publisher,"partition":page["partition"],"positive":positive,"originalBounds":bounds});
                let retained=value_bytes(&receipt,b.limits.memory_bytes,0)?.checked_add(1024+publisher.len() as u64)
                    .ok_or("E_LIMIT: external source receipt")?;
                if retained>b.limits.memory_bytes.saturating_sub(field_bytes).saturating_sub((counts.len()as u64).saturating_mul(8)){
                    return Err("E_RESOURCE_EXHAUSTED: exact external source receipts".into())
                }
                custody_bytes=custody_bytes.checked_add(retained).ok_or("E_LIMIT: external receipt custody")?;
                attested.push(receipt);
                Ok(spatial::Original{sha:sha.into(),group:group.into(),held,field,
                    reviews:vec![spatial::Review{term:term.into(),positive,counts:Arc::<[u64]>::from(counts)}]})
            })
        })?;
        let held=hp.union(&hn).cloned().collect::<BTreeSet<_>>();
        if [hp.len(),hn.len(),fp.len(),fn_.len()].iter().any(|n|*n<2)||!hp.is_disjoint(&hn)||!fp.is_disjoint(&fn_)||
            !fit.is_disjoint(&held)||!fit_issuers.is_disjoint(&held_issuers)||!fit_publishers.is_disjoint(&held_publishers){
            return Err("E_EVIDENCE: separate source, annotator and publisher controls for both polarities".into())
        }
        let model_bytes=value_bytes(&model,b.limits.memory_bytes.saturating_sub(custody_bytes),0)?;
        let mut competition=Value::Null;
        if let Some(incumbent)=payload.get("incumbent").filter(|v|!v.is_null()){
            let prior=&incumbent["spatialModel"];
            if prior["edition"]!=edition||prior["schema"]!="asterion.e08-reviewed-spatial-contrast/1"||
                prior["heldLabelsConsumedByFit"]!=false||prior["canonicalWrite"]!=false{
                return Err("E_SCOPE: current prior independent named model".into())
            }
            let old=prior["terms"].as_array().filter(|v|v.len()==1).and_then(|v|v.first()).ok_or("E_EVIDENCE: prior named contrast")?;
            let new=model["terms"].as_array().filter(|v|v.len()==1).and_then(|v|v.first());
            let prior_fit=incumbent["fitGroups"].as_array().ok_or("E_EVIDENCE: prior exact fitted groups")?
                .iter().map(|v|digest(v).map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            if !prior_fit.is_disjoint(&held){return Err("E_EVIDENCE: prior fitting overlaps current held controls".into())}
            let prior_held=incumbent["heldGroups"].as_array().ok_or("E_EVIDENCE: prior exact held groups")?
                .iter().map(|v|digest(v).map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            if !prior_held.is_subset(&held){return Err("E_EVIDENCE: prior held controls not preserved".into())}
            let mut rows=Vec::new();let mut comparison_bytes=0u64;
            if let Some(new)=new.filter(|t|spatial::held_contrast_qualified(t)){
                // Reopen only actual held immutable feature pages; no
                // original decoding, network access or fitting here.
                for descriptor in originals.iter().filter(|d|d["partition"]=="held"){
                    b.check()?;
                    let available=b.limits.memory_bytes.saturating_sub(model_bytes).saturating_sub(custody_bytes).saturating_sub(comparison_bytes);
                    let page=b.with_memory_cap(available,|b|read_original_page(&work.root,descriptor,b))?;
                    let memory=value_bytes(&page,available,0)?;
                    let row=b.with_memory_cap(available.saturating_sub(memory),|b|{
                        let sha=digest(&page["source"])?;let group=digest(&page["qualificationGroup"])?;
                        let extent:[u64;2]=serde_json::from_value(page["extent"].clone())?;
                        let field=decode_field(&page["cachedField"],extent,sha,&edition,shape,b)?;
                        let bytes=(field.values.len()as u64).checked_mul(4).ok_or("E_LIMIT: held named field memory")?;
                        let counts=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(bytes),|b|query_counts(&page["independentAssertion"]["bounds"],extent,shape[2],shape[3],b))?;
                        let original=spatial::Original{sha:sha.into(),group:group.into(),held:true,field,reviews:vec![spatial::Review{
                            term:term.into(),positive:page["independentAssertion"]["positive"].as_bool().ok_or("E_EVIDENCE: held external polarity")?,
                            counts:Arc::<[u64]>::from(counts)}]};
                        let resident=original.resident()?;
                        b.with_memory_cap(b.limits.memory_bytes.saturating_sub(resident),|b|spatial::compare_named_held(old,new,&original,b))
                    })?;
                    comparison_bytes=comparison_bytes.checked_add(value_bytes(&row,available,0)?).ok_or("E_LIMIT: held comparisons")?;
                    rows.push(row);
                }
            }
            let selected=rows.len()==held.len()&&rows.iter().all(|r|r["nonRegressed"]==true)&&rows.iter().any(|r|r["improved"]==true);
            competition=json!({"sameActualHeldRegions":rows,"candidateSelected":selected,"priorHeldGroupsPreserved":true,
                "priorFittedGroupsExcluded":true,"heldLabelsConsumedByFit":false});
        }
        let reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "groundedConcept":concept,"spatialModel":model,"sourceAttestations":attested,"competitiveComparison":competition,
            "heldGroupWitnesses":{(term):{"positiveHeld":hp,"negativeHeld":hn,"fit":fit}},
            "jointPagedOriginalCount":originals.len(),"reviewOnly":true,"calibrated":false,"canonicalWrite":false,
            "automaticFilingAuthority":false,"semanticAuthority":"independent-source-attestations-not-K07",
            "heldEncoderUnseenEstablished":false,"ownerReviewEstablished":false});
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    if payload["schema"]=="asterion.e08-raw-aperture-local-review/1"{
        if originals.len()!=1{return Err("E_SCOPE: one observed original for local attribute review".into())}
        let original=&originals[0];let sha=digest(&original["source"])?;let group=digest(&original["qualificationGroup"])?;
        if group>sha||original["partition"]!="query"{return Err("E_EVIDENCE: current source qualification group".into())}
        let selected=payload["selectedTerms"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual signed subject terms")?;
        let mut terms=BTreeSet::new();
        for row in selected{
            b.charge(1,0)?;
            let id=row.as_str().ok_or("E_TYPE: actual selected spatial term")?;
            let family=id.bytes().take_while(u8::is_ascii_alphabetic).count();
            if family==0||family==id.len()||matches!(&id[..family],"CH"|"SE")||
                !id.bytes().all(|n|n.is_ascii_alphanumeric()||matches!(n,b'.'|b'_'|b':'|b'-'))||!terms.insert(id.to_owned()){
                return Err("E_SCOPE: distinct nonidentity subject terms only".into())
            }
        }
        let model=&payload["spatialModel"];
        let model_rows=model["terms"].as_array().ok_or("E_TYPE: previously acquired local spatial model")?;
        let witnesses=payload["heldGroupWitnesses"].as_object().filter(|rows|rows.len()==terms.len())
            .ok_or("E_EVIDENCE: actual reviewed fit and held group witnesses")?;
        for term in &terms{
            let mut matching=model_rows.iter().filter(|row|row["term"]==term.as_str()&&spatial::held_contrast_qualified(row));
            let row=matching.next().ok_or("E_EVIDENCE: selected term lacks an independently evaluated local contrast")?;
            if matching.next().is_some(){return Err("E_CONFLICT: more than one selected local contrast".into());}
            let witness=witnesses.get(term).ok_or("E_EVIDENCE: selected held source groups")?;
            let group_set=|name:&str|->Result<BTreeSet<String>>{
                let values=witness[name].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: exact nonempty source groups")?;
                let set=values.iter().map(|value|digest(value).map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
                if set.len()!=values.len(){return Err("E_EVIDENCE: repeated source qualification group".into())}
                Ok(set)
            };
            let positive=group_set("positiveHeld")?;let negative=group_set("negativeHeld")?;let fit=group_set("fit")?;
            let both=positive.union(&negative).cloned().collect::<BTreeSet<_>>();
            let observed=row["observedSourceGroups"].as_object().ok_or("E_EVIDENCE: local source roster")?
                .values().map(|value|digest(value).map(str::to_owned)).collect::<Result<BTreeSet<_>>>()?;
            if positive.is_subset(&negative)||negative.is_subset(&positive)||!fit.is_disjoint(&both)||
                fit.union(&both).cloned().collect::<BTreeSet<_>>()!=observed||
                row["heldLabels"].as_array().ok_or("E_EVIDENCE: held controls")?.iter().any(|label|
                    label["groups"].as_u64()!=Some(if label["positive"]==true{positive.len() as u64}else{negative.len() as u64})){
                return Err("E_EVIDENCE: actual separate held polarities and fit groups required".into())
            }
        }
        let extent:[u64;2]=serde_json::from_value(original["extent"].clone())?;
        let field=if let Some(page)=original.get("cachedField"){
            // Same device-signed exact retained field page admitted by the
            // existing acquired model; never mix a cache and replacement bytes.
            if original.get("recognition").is_some()||extent.contains(&0){return Err("E_SCOPE: exact retained field only".into())}
            decode_field(page,extent,sha,&edition,shape,b)?
        }else{original_field(&work.root,original,&graph,&source,b,c)?.0};
        if field.shape.as_slice()!=shape.as_slice(){return Err("E_SHAPE: acquired local field changed".into())}
        let region=spatial::suggest_for_terms(model,&edition,sha,group,&field,extent,Some(&terms),b)?;
        let reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
            "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
            "tentativeSpatialReview":[region],"localOnly":true,"reviewOnly":true,"calibrated":false,"canonicalWrite":false,
            "automaticFilingAuthority":false,"heldLabelsConsumedByFit":false,"subjectSegmentationQualified":false});
        b.output(&reply)?;return Ok(serde_json::to_vec(&reply)?)
    }
    let query=payload["schema"]=="asterion.e08-raw-aperture-query/1";
    let paged=payload["schema"]=="asterion.e08-raw-aperture-paged-fit/1";
    let mut seen=BTreeSet::new();let mut groups=BTreeMap::<String,String>::new();
    let mut study=Vec::new();let mut held=Vec::new();let mut seen_in_encoder=BTreeSet::new();
    let mut retained=0u64;
    let mut spatial_bytes=0u64;
    let mut spatial_enabled=!paged&&(!query||payload["model"]["spatialContrast"].is_object());
    let mut spatial_originals=Vec::<spatial::Original>::new();
    let mut spatial_queries=Vec::<(String,String,Tensor,[u64;2])>::new();
    for descriptor in originals{
        b.check()?;
        let before_page=b.limits.memory_bytes;
        let page=if paged{
            let read=b.with_memory_cap(before_page.saturating_sub(retained).saturating_sub(spatial_bytes),|b|read_original_page(&work.root,descriptor,b));
            Some(match read{
                Err(e) if spatial_bytes>0&&e.to_string().starts_with("E_RESOURCE")=>{
                    spatial_enabled=false;spatial_bytes=0;spatial_originals.clear();
                    b.with_memory_cap(before_page.saturating_sub(retained),|b|read_original_page(&work.root,descriptor,b))?
                },result=>result?,
            })
        }else{None};
        let page_bytes=if let Some(row)=&page{value_bytes(row,before_page.saturating_sub(retained).saturating_sub(spatial_bytes),0)?}else{0};
        b.limits.memory_bytes=before_page.checked_sub(page_bytes).ok_or("E_RESOURCE_EXHAUSTED: reviewed source page memory")?;
        let original=page.as_ref().unwrap_or(descriptor);
        let sha=digest(&original["source"])?;let group=digest(&original["qualificationGroup"])?;
        if group>sha||!seen.insert(sha.to_owned()){return Err("E_EVIDENCE: unique canonical source group member".into());}
        let split=operative::field(original,"partition")?;
        if !matches!((query,split),(true,"query")|(false,"study"|"held")){return Err("E_SCOPE: explicit raw semantic population partition".into());}
        if groups.insert(group.to_owned(),split.to_owned()).is_some_and(|s|s!=split){return Err("E_EVIDENCE: group overlaps raw semantic partitions".into());}
        if split=="held"&&saved["parameters"].as_object().into_iter().flat_map(|o|o.values()).any(|row|
            row["acquisition"]["evidence"].as_array().is_some_and(|a|a.iter().any(|r|r==sha||r==group))){
            seen_in_encoder.insert(sha.to_owned());
        }
        let observe=|b:&mut Budget<'_>|->Result<(Tensor,[u64;2])>{
            if let Some(page)=original.get("cachedField"){
                if query||original.get("recognition").is_some(){return Err("E_SCOPE: cached field only for private reviewed fitting".into())}
                let extent:[u64;2]=serde_json::from_value(original["extent"].clone())?;
                if extent.contains(&0){return Err("E_SHAPE: cached original extent".into())}
                Ok((decode_field(page,extent,sha,&edition,shape,b)?,extent))
            }else{original_field(&work.root,original,&graph,&source,b,c)}
        };
        let field_result=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes),|b|observe(b));
        let (field,extent)=match field_result{
            Err(e) if spatial_bytes>0&&e.to_string().starts_with("E_RESOURCE")=>{
                spatial_enabled=false;spatial_bytes=0;spatial_originals.clear();spatial_queries.clear();
                b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|observe(b))?
            },result=>result?,
        };
        if field.shape.as_slice()!=shape.as_slice(){return Err("E_SHAPE: actual learned field shape changed".into());}
        if query{
            let apertures=original["apertures"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_EVIDENCE: explicit query apertures")?;
            for (i,rect) in apertures.iter().enumerate(){
                let weights=query_counts(rect,extent,shape[2],shape[3],b)?;
                let mut numerical=Numeric::new(b.limits.memory_bytes.saturating_sub(retained),b.limits.work.saturating_sub(b.work));
                let feature=pool(&field,&weights,&mut numerical,c)?;b.record_observed(numerical.work,0,false)?;
                let evidence=json!({"source":sha,"aperture":i,"embedding":feature});
                retained=retained.checked_add(value_bytes(&evidence,b.limits.memory_bytes.saturating_sub(retained),0)?).ok_or("E_LIMIT: actual query aperture evidence")?;
                held.push(evidence);
            }
            if spatial_enabled{
                let bytes=(field.values.len()as u64).checked_mul(4).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: retained spatial query")?;
                if bytes<=b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes){
                    spatial_bytes+=bytes;spatial_queries.push((sha.to_owned(),group.to_owned(),field,extent));
                }else{spatial_enabled=false;spatial_bytes=0;spatial_queries.clear();}
            }
            continue;
        }
        let records=original["reviews"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: reviewed original apertures")?;
        let mut cache=BTreeMap::<String,(&Value,Vec<f64>,Option<Arc<[u64]>>)>::new();let mut exact=BTreeSet::new();
        let mut local_reviews=Vec::new();let mut local_bytes=(field.values.len()as u64).checked_mul(4).and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: retained local field")?;
        for record in records{
            let aperture=operative::field(record,"aperture")?.to_owned();
            let support=&record["source_support_json"];
            let key=(aperture.clone(),operative::field(record,"term")?.to_owned());
            if !exact.insert(key){return Err("E_EVIDENCE: repeated exact aperture label".into());}
            let (embedding,observed_counts)=if let Some((old,feature,weights))=cache.get(&aperture){
                if *old!=support{return Err("E_INTEGRITY: conflicting support for one reviewed aperture".into());}(feature.clone(),weights.clone())
            }else{
                let weights=cell_counts(record,sha,extent,shape[2],shape[3],b)?;
                let mut numerical=Numeric::new(b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes),b.limits.work.saturating_sub(b.work));
                let feature=pool(&field,&weights,&mut numerical,c)?;
                b.record_observed(numerical.work,0,false)?;
                let counts=if spatial_enabled{
                    local_bytes=local_bytes.checked_add(weights.len()as u64*8+128).ok_or("E_LIMIT: local observed incidence")?;
                    if local_bytes<=b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes){Some(Arc::<[u64]>::from(weights))}
                    else{spatial_enabled=false;spatial_bytes=0;spatial_originals.clear();None}
                }else{None};
                cache.insert(aperture,(support,feature.clone(),counts.clone()));(feature,counts)
            };
            let evidence=evidence_row(record,sha,group,&embedding)?;
            retained=retained.checked_add(value_bytes(&evidence,b.limits.memory_bytes.saturating_sub(retained),0)?).ok_or("E_LIMIT: actual aperture evidence")?;
            if spatial_enabled{
                if let Some(counts)=observed_counts{
                    let term=operative::field(&evidence,"term")?.to_owned();
                    local_bytes=local_bytes.checked_add(term.len()as u64+128).ok_or("E_LIMIT: local reviewed evidence")?;
                    local_reviews.push(spatial::Review{term,positive:evidence["positive"]==true,counts});
                }
                if local_bytes>b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes){
                    spatial_enabled=false;spatial_bytes=0;spatial_originals.clear();
                }
            }
            if !spatial_enabled{
                local_reviews.clear();
                for (_,_,counts) in cache.values_mut(){*counts=None;}
            }
            if split=="study"{study.push(evidence);}else{held.push(evidence);}
        }
        if spatial_enabled&&local_reviews.len()==records.len(){
            spatial_bytes=spatial_bytes.checked_add(local_bytes).ok_or("E_LIMIT: retained local reviewed course")?;
            spatial_originals.push(spatial::Original{sha:sha.to_owned(),group:group.to_owned(),held:split=="held",field,reviews:local_reviews});
        }
        // Per-original control page is released before the next page; only
        // actual feature/evidence needed by the unchanged joint fit survives.
        b.limits.memory_bytes=before_page;
    }
    let (mut model,results)=if query{
        let m=&payload["model"];
        if m["edition"]!=edition||m["rawFeatureBasis"]!=BASIS{return Err("E_STALE: exact raw aperture concept edition".into());}
        let mut n=Numeric::new(b.limits.memory_bytes.saturating_sub(retained),b.limits.work.saturating_sub(b.work));
        let mut out=Vec::new();
        for row in &held{out.push(json!({"source":row["source"],"aperture":row["aperture"],"proposals":
            concepts::predict(&json!({"edition":edition,"source":row["source"],"scope":"subject","embedding":row["embedding"],"model":m}),&mut n,c)?}));}
        b.record_observed(n.work,0,false)?;(m.clone(),json!(out))
    }else{
        let fitted=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained).saturating_sub(spatial_bytes),|b|fit_banks(&edition,&study,&held,b,c));
        let (mut model,results)=match fitted{
            Err(e) if spatial_bytes>0&&e.to_string().starts_with("E_RESOURCE")=>{
                spatial_enabled=false;spatial_bytes=0;spatial_originals.clear();
                b.with_memory_cap(b.limits.memory_bytes.saturating_sub(retained),|b|fit_banks(&edition,&study,&held,b,c))?
            },result=>result?,
        };
        model["rawFeatureBasis"]=json!(BASIS);if let Some(fields)=model.as_object_mut(){fields.remove("fitReuseCache");}(model,results)
    };
    let mut spatial_result=Value::Null;
    // The global fit has completed. Its pooled observation vectors
    // are no longer live; release them before opening any spatial pages.
    drop(study);drop(held);
    let control_bytes=value_bytes(&model,b.limits.memory_bytes,0)?;
    let evaluation_bytes=value_bytes(&results,b.limits.memory_bytes.saturating_sub(control_bytes),0)?;
    let free=b.limits.memory_bytes.saturating_sub(spatial_bytes).saturating_sub(control_bytes).saturating_sub(evaluation_bytes);
    if spatial_enabled||paged{
        let proposal=b.with_memory_cap(free,|b|{
            if paged{return spatial::acquire_streamed(originals,&edition,b,|row,b|spatial_page(&work.root,row,&edition,shape,b));}
            if !query{return spatial::acquire(&spatial_originals,&edition,b);}
            let mut rows=Vec::new();
            for (sha,group,field,extent) in &spatial_queries{
                let group=model["reviewSourceGroupAliases"][sha].as_str().unwrap_or(group);
                rows.push(spatial::suggest(&model["spatialContrast"],&edition,sha,group,field,*extent,b)?);
            }
            Ok(json!(rows))
        });
        match proposal{
            Ok(result) if query=>spatial_result=result,
            Ok(result)=>model["spatialContrast"]=result,
            Err(e) if e.to_string().starts_with("E_RESOURCE")||e.to_string().starts_with("E_BUDGET")=>{},
            Err(e)=>return Err(e),
        }
    }
    let mut reply=json!({"schema":"asterion.e08-raw-aperture-concepts/1","basis":BASIS,"edition":edition,
        "rawRequestSha256":hash(raw_request),"rawCheckpointSha256":hash(previous),"sourcePayloadSha256":hash(payload_raw),
        "model":model,"evaluated":results,"reviewOnly":true,"calibrated":false,"canonicalWrite":false,
        "automaticFilingAuthority":false,"heldLabelsConsumedByFit":false,"heldEncoderPreviouslyStudied":seen_in_encoder,
        "semanticCoverage":"explicit-aperture-labels-only","subjectSegmentationQualified":false});
    if query{reply.as_object_mut().unwrap().remove("model");}
    if paged{reply["jointPagedOriginalCount"]=json!(originals.len());reply["streamedSpatialResourceDeferred"]=json!(!reply["model"]["spatialContrast"].is_object());}
    if !query{reply["spatialContrastAttempted"]=json!(true);reply["spatialContrastEdition"]=json!(if paged{"streamed-group-modes/2"}else{"group-modes/1"});}
    if !spatial_result.is_null(){reply["tentativeSpatialReview"]=spatial_result;}
    if let Err(e)=b.output(&reply){
        if (reply.get("tentativeSpatialReview").is_some()||reply["model"].get("spatialContrast").is_some())&&
            (e.to_string().starts_with("E_RESOURCE")||e.to_string().starts_with("E_BUDGET")){
            reply.as_object_mut().unwrap().remove("tentativeSpatialReview");
            if let Some(m)=reply.get_mut("model").and_then(Value::as_object_mut){m.remove("spatialContrast");}
            if paged{reply["streamedSpatialResourceDeferred"]=json!(true);}
            b.output(&reply)?;
        }else{return Err(e);}
    }
    Ok(serde_json::to_vec(&reply)?)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn actual_raw_template_readout_is_pre_prediction_and_retains_shared_parameters()->Result<()>{
        let source:Value=serde_json::from_str(include_str!("initial_visual_pretraining.json"))?;
        let original=&source["architecture"]["programs"]["recognition.masked-visual"];
        let (graph,shape)=feature_graph(original)?;
        assert_eq!(shape,[1,16,32,32]);
        assert_eq!(graph["nodes"].as_array().unwrap().len()+1,original["nodes"].as_array().unwrap().len());
        assert_eq!(graph["parameters"].as_object().unwrap().len()+2,original["parameters"].as_object().unwrap().len());
        assert!(graph["outputs"].get("prediction").is_none());
        assert_eq!(graph["outputs"]["field"],original["nodes"].as_array().unwrap().last().unwrap()["inputs"][0]);
        Ok(())
    }
    #[test]fn exact_nondivisible_original_aperture_pool_has_no_complement_target()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let a=query_counts(&json!([1,0,3,2]),[3,5],2,2,&mut b)?;
        assert_eq!(a,vec![4,2,0,0]);
        let field=Tensor::new(vec![1,2,2,2],vec![1.,0.,-9.,-9.,0.,1.,9.,9.])?;
        let mut n=Numeric::new(1<<20,1<<20);
        let out=pool(&field,&a,&mut n,&c)?;
        assert!((out[0]-2./5f64.sqrt()).abs()<1e-8);
        assert!((out[1]-1./5f64.sqrt()).abs()<1e-8);
        Ok(())
    }
    #[test]fn exact_disproved_term_preserves_positive_aperture_support_without_label_inversion()->Result<()>{
        use std::io::Write;
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let sha="a".repeat(64);let runs=[1u8,3,2,3]; // [1,4), [6,9)
        let mut compressed=flate2::write::ZlibEncoder::new(Vec::new(),flate2::Compression::fast());
        compressed.write_all(&runs)?;
        let bytes=compressed.finish()?.iter().map(|x|format!("{x:02x}")).collect::<String>();
        let mut review=json!({"scope":"subject","source_sha":sha,"aperture":"selected-subject","positive":0,"term":"CH1",
            "edition":"b".repeat(64),"authority":1,"proof":"c".repeat(64),"event":"owner-correction",
            "source_support_json":{"schema":"nexus.reviewed-source-region/1","encoding":"zlib-delta-varint-half-open-runs/1",
                "sourceSha256":sha,"aperture":"selected-subject","sourceExtent":[3,5],"sourcePixelCount":6,"runCount":2,
                "runDigest":hash(&runs),"runsZlibHex":bytes,"actualOriginalSupport":true,"claimsCanonicalTruth":false}});
        assert_eq!(cell_counts(&review,&sha,[3,5],2,2,&mut b)?,vec![4,2,0,0]);
        let observed=evidence_row(&review,&sha,&sha,&[1.,0.])?;
        assert_eq!(observed["positive"],false);
        review["source_support_json"]["runDigest"]=json!("d".repeat(64));
        assert!(cell_counts(&review,&sha,[3,5],2,2,&mut b).is_err());
        Ok(())
    }
    #[test]fn held_group_cannot_enter_partial_fitting()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&c);
        let group="a".repeat(64);
        let s=json!({"source":group,"qualificationGroup":group,"scope":"subject","term":"CH1","positive":true,"embedding":[1.,0.]});
        let h=json!({"source":"b".repeat(64),"qualificationGroup":group,"scope":"subject","term":"CH1","positive":true,"embedding":[1.,0.]});
        assert!(fit_banks(&"c".repeat(64),&[s],&[h],&mut b,&c).is_err());
        Ok(())
    }
}
