//! E01's signed full-corpus curriculum can learn actual image texture and
//! rectified flow directly from independently admitted original pixels.
//! Targets are derived by the live acquired codec, never supplied by a
//! caller or described as observed semantic labels.
use crate::{Result,operative::{self,Budget},owned_graph::Checked,owned_artwork_flow::{Acquired,encoder,coordinates},
    owned_inference::{self,Budget as Numeric,Tensor},owned_training::CheckpointStorage,native_kernels::tensor_for};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::Arc};

const PROJECTION:&str="asterion.e01-native-corpus-codec-flow/1";
fn marker<'a>(architecture:&'a Value)->Result<Option<&'a Value>>{
    let Some(value)=architecture["source"]["imageProfile"].get("corpusFlowProjection")else{return Ok(None)};
    if architecture["profile"]!="E01"||value["schema"]!=PROJECTION||value["allowUnlabeled"].as_bool().is_none()||
        value.as_object().is_none_or(|v|v.len()!=3)||value["corpora"].as_object().is_none_or(|v|v.len()!=5){
        return Err("E_MODEL: explicit E01 full-corpus source-derived flow curriculum".into());
    }
    Ok(Some(value))
}
pub(crate) fn enabled(architecture:&Value)->Result<bool>{Ok(marker(architecture)?.is_some())}
pub(crate) fn admit(architecture:&Value,recipe:&Value,graphs:&BTreeMap<String,Value>,b:&mut Budget<'_>)->Result<()>{
    let Some(config)=marker(architecture)?else{return Ok(())};
    let stages=recipe["stages"].as_array().filter(|v|v.len()==5).ok_or("E_MODEL: full Artwork acquisition role roster")?;
    if recipe["stepsPerCheckpoint"]!=1||stages[0]["graph"]!="codec"{
        return Err("E_MODEL: detach actual Artwork targets from a committed codec generation".into());
    }
    // The full production cuts and actual parameter correspondence must
    // be recoverable BEFORE spending any owner's numerical training grant.
    crate::native_session::verify_artwork_corpus_heads(architecture,b)?;
    let codec=graphs.get("codec").ok_or("E_MODEL: actual Artwork codec graph")?;
    crate::native_session::verify_artwork_corpus_texture(
        &architecture["source"]["imageProfile"],&architecture["programs"]["codec"],&stages[0],b)?;
    for (index,role) in ["codec","image-flow","analytic-drawing","native-conditioning","edit-localization"].into_iter().enumerate(){
        b.branch()?;let stage=&stages[index];
        if stage["graph"]!=role||stage["corpus"]!=config["corpora"][role]||
            stage["corpus"].as_str().is_none_or(|v|v.trim().is_empty()){
            return Err("E_MODEL: exact Artwork corpus role and admitted bank".into());
        }
        let matched=stage["inputs"].as_object().ok_or("E_MODEL: exact Artwork graph input map")?;
        if matched.iter().any(|(key,value)|value.as_str().and_then(|v|v.strip_prefix('/'))!=Some(key.as_str())){
            return Err("E_MODEL: detached Artwork curriculum field alias".into());
        }
        let objectives=stage["objectives"].as_array().ok_or("E_MODEL: actual Artwork objectives")?;
        let has=|kind:&str,output:&str,target:&str,valid:&str|objectives.iter().any(|row|row["kind"]==kind&&row["output"]==output&&row["target"]==target&&row["validity"]==valid);
        if role=="codec"{
            if !has("l1","reconstruction","/media","/media_valid")||!has("l1","row_delta","/row_delta","/row_delta_valid")||
                !has("l1","column_delta","/column_delta","/column_delta_valid")||
                objectives.iter().any(|v|v["output"]=="reconstruction"&&(v["target"]!="/media"||v["validity"]!="/media_valid")){
                return Err("E_MODEL: exact observed Artwork image and adjacent differences with native validity".into());
            }
        }
        if matches!(role,"image-flow"|"native-conditioning"){
            let graph=graphs.get(role).ok_or("E_MODEL: actual Artwork vector field")?;
            let shape=&graph["inputs"]["state"]["shape"];
            if !has("mse","velocity","/target_velocity","/latent_valid")||
                objectives.iter().any(|v|v["output"]=="velocity"&&(v["target"]!="/target_velocity"||v["validity"]!="/latent_valid"))||
                graph["inputs"]["time"]["shape"]!=json!([1]){
                return Err("E_MODEL: actual detached rectified-flow target and observed latent support".into());
            }
            if role=="native-conditioning"&&!has("l1","protected_endpoint","/media","/protected"){
                return Err("E_MODEL: native edit endpoint must preserve its actual protected original".into());
            }
            let _=encoder(codec,shape)?;
        }
    }
    Ok(())
}
fn actual_image(row:&Value,field:&str,valid:Option<&str>)->Result<String>{
    let mut matched=None;
    for r in row["preparation"].as_array().ok_or("E_EVIDENCE: actual Artwork preparation receipts")?{
        if r["fields"][field]!="/media"{continue;}
        let observation=&r["sourceObservation"];
        let hash=observation["sha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))
            .ok_or("E_INTEGRITY: Artwork image source identity")?;
        if observation["modality"]!="image"||observation["interpretation"]!="actual-decoded-source"||
            observation["claimsCanonicalTruth"]!=false||row["evidence"].as_array().is_none_or(|v|!v.iter().any(|n|n==hash))||
            valid.is_some_and(|v|r["fields"][v]!="/valid")||
            r["operation"].as_str().is_none_or(|v|!v.starts_with("acquire/prepare/observe/image/"))||matched.is_some(){
            return Err("E_EVIDENCE: exactly one actual original image preparation and its own validity".into());
        }
        matched=Some(hash.to_owned());
    }
    matched.ok_or_else(||"E_EVIDENCE: actual original image field was not prepared from the Library".into())
}
fn record(shape:&[usize],values:Vec<f32>)->Value{json!({"shape":shape,"dtype":"f32le","values":values})}
fn raster(t:&Tensor)->Result<(usize,usize,usize)>{
    match t.shape.as_slice(){[1,c,h,w] if matches!(c,3|4)&&*h>=2&&*w>=2=>Ok((*c,*h,*w)),_=>Err("E_SHAPE: actual Artwork source image grid".into())}
}
fn actual_valid(media:&Tensor,valid:&Tensor)->Result<Vec<f32>>{
    let(c,h,w)=raster(media)?;let area=h*w;
    if valid.shape!=media.shape||media.values.iter().any(|x|!x.is_finite()||!(-1.0..=1.0).contains(x))||
        valid.values.iter().any(|x|*x!=0.&&*x!=1.){return Err("E_EVIDENCE: actual signed-unit image and original extent mask".into());}
    let mut mask=valid.values.clone();
    for at in 0..area{
        let flag=valid.values[at];
        if (1..c).any(|k|valid.values[k*area+at]!=flag){return Err("E_INTEGRITY: original image extent differs across channels".into());}
        if c==4&&media.values[3*area+at]==-1.{for k in 0..3{mask[k*area+at]=0.;}}
    }
    Ok(mask)
}
fn adjacent(media:&Tensor,mask:&[f32],axis:usize,b:&mut Budget<'_>)->Result<(Value,Value)>{
    let(c,h,w)=raster(media)?;let mut shape=media.shape.clone();shape[axis]-=1;
    let count=shape.iter().product::<usize>();let mut values=Vec::with_capacity(count);let mut valid=Vec::with_capacity(count);
    let stride=if axis==2{w}else{1};let gh=shape[2];let gw=shape[3];
    b.charge(count as u64*8+1,0)?;
    for channel in 0..c{for y in 0..gh{b.check()?;for x in 0..gw{
        let at=(channel*h+y)*w+x;values.push(media.values[at+stride]-media.values[at]);valid.push(mask[at].min(mask[at+stride]));
    }}}
    Ok((record(&shape,values),record(&shape,valid)))
}
fn latent_mask(media:&Tensor,valid:&Tensor,shape:&[usize],b:&mut Budget<'_>)->Result<Value>{
    let(_,h,w)=raster(media)?;
    let [1,c,lh,lw]=shape else{return Err("E_SHAPE: actual Artwork latent NCHW grid".into())};
    let n=owned_inference::extent(shape)?;b.charge((h*w+n)as u64*4+1,0)?;
    let mut plane=Vec::with_capacity(lh*lw);
    for y in 0..*lh{b.check()?;for x in 0..*lw{
        let y0=y*h/lh;let y1=((y+1)*h).div_ceil(*lh).min(h);let x0=x*w/lw;let x1=((x+1)*w).div_ceil(*lw).min(w);
        let mut sum=0.;for j in y0..y1{for i in x0..x1{sum+=valid.values[j*w+i];}}
        plane.push(sum/((y1-y0)*(x1-x0))as f32);
    }}
    let mut values=Vec::with_capacity(n);for _ in 0..*c{values.extend_from_slice(&plane);}
    Ok(record(shape,values))
}
fn exact_texture(row:&Value,hash:&str,architecture:&Value)->Result<()>{
    let Some(config)=architecture["source"]["imageProfile"].get("artworkTextureCurriculum")else{return Ok(())};
    let found=row["preparation"].as_array().into_iter().flatten().filter(|r|
        r["fields"]["media"]=="/media"&&r["fields"]["texture_source"]=="/textureSource"&&
        r["fields"]["texture_residual"]=="/textureResidual"&&r["fields"]["texture_valid"]=="/textureValid"&&
        r["sourceObservation"]["sha256"]==hash&&r["sourceObservation"]["textureConditioning"]["schema"]=="asterion.artwork-same-original-texture-conditioning/1"&&
        r["sourceObservation"]["textureConditioning"]["sourceSha256"]==hash&&r["sourceObservation"]["textureConditioning"]["scale"]==config["scale"]).count();
    if found!=1{return Err("E_EVIDENCE: same-original Artwork texture conditioning needs its exact signed preparation".into());}
    Ok(())
}
/// Modify only the one actual admitted sample after its transport cache is
/// closed, before the native optimizer receives the exact signed checkpoint.
pub(crate) fn derive(architecture:&Value,checked:&Checked,checkpoint:&Value,store:&dyn CheckpointStorage,
    rows:&mut BTreeMap<(String,u64),Arc<Value>>,maximum:u64,b:&mut Budget<'_>)->Result<u64>{
    let Some(config)=marker(architecture)?else{return Ok(0)};
    if rows.len()!=1{return Err("E_INTEGRITY: actual detached Artwork curriculum advances one committed sample".into());}
    let ((name,ordinal),shared)=rows.iter_mut().next().ok_or("E_EVIDENCE: actual Artwork sample")?;
    let stage=checked.recipe["stages"].as_array().and_then(|v|v.iter().find(|r|r["name"]==name.as_str())).ok_or("E_MODEL: actual Artwork stage")?;
    let role=operative::field(stage,"graph")?;
    if !matches!(role,"codec"|"image-flow"|"native-conditioning"){return Ok(0);}
    let row=Arc::get_mut(shared).ok_or("E_INVARIANT: aliased acquired Artwork sample")?;
    let hash=actual_image(row,"media",Some("valid"))?;
    if role=="codec"{exact_texture(row,&hash,architecture)?;}
    let codec=checked.graphs.get("codec").ok_or("E_MODEL: actual Artwork codec")?;
    let shape=owned_inference::integers(&codec["inputs"]["media"]["shape"])?;
    let n=owned_inference::extent(&shape)?as u64;
    let scratch=n.checked_mul(if role=="codec"{320}else{40}).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: actual Artwork original and validity work")?;
    if scratch>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual Artwork source observations".into());}
    let media=tensor_for(&row["fields"]["media"],&codec["inputs"]["media"])?;
    let valid=tensor_for(&row["fields"]["valid"],&Value::Null)?;
    b.charge(n*8+1,0)?;
    let mask=actual_valid(&media,&valid)?;
    let mut additions=BTreeMap::new();
    if role=="codec"{
        additions.insert("media_valid",record(&media.shape,mask.clone()));
        for (axis,port,vport) in [(2,"row_delta","row_delta_valid"),(3,"column_delta","column_delta_valid")]{
            let (delta,mask)=adjacent(&media,&mask,axis,b)?;
            additions.insert(port,delta);additions.insert(vport,mask);
        }
    }else{
        if checkpoint.is_null()||checkpoint["cursors"]["stage-0"].as_u64().unwrap_or(0)==0||checkpoint["step"].as_u64().unwrap_or(0)==0{
            return Err("E_INCOMPLETE: actual committed acquired codec required before Artwork flow targets".into());
        }
        let graph=checked.graphs.get(role).ok_or("E_MODEL: actual Artwork vector field")?;
        let shape=owned_inference::integers(&graph["inputs"]["state"]["shape"])?;
        let elements=owned_inference::extent(&shape)?as u64;
        let remaining=scratch.checked_add(elements.checked_mul(160).ok_or("E_LIMIT: actual Artwork coordinate allocation")?)
            .and_then(|v|v.checked_add(crate::native_program::value_bytes(codec,b.limits.memory_bytes,0).ok()?))
            .ok_or("E_LIMIT: actual Artwork codec and detached coordinate workspace")?;
        let numeric_bytes=b.limits.memory_bytes.checked_sub(remaining).ok_or("E_RESOURCE_EXHAUSTED: actual Artwork codec and detached coordinates")?;
        // Acquired parameters only; a signed graph cannot introduce a
        // latent target by providing caller-authored numeric supervision.
        let program=encoder(codec,&graph["inputs"]["state"]["shape"])?;
        let c=b.cancellation();let mut numeric=Numeric::new(numeric_bytes,b.limits.work.saturating_sub(b.work));
        let source=Acquired{saved:checkpoint,store};
        let outcome=(||{
            let latent=owned_inference::execute(&program,&BTreeMap::from([("media".to_owned(),media.clone())]),&source,&mut numeric,c)?
                .remove("latent").ok_or("E_INTEGRITY: actual acquired Artwork encoder output")?;
            if latent.shape!=shape{return Err("E_MODEL: acquired Artwork target latent shape".into());}
            let seed=json!({"schema":PROJECTION,"source":checkpoint["sourceRevision"],"step":checkpoint["step"],"stage":name,"ordinal":ordinal,
                "original":hash,"seed":checked.recipe["seed"]});
            coordinates(latent,&seed,&mut numeric,c)
        })();
        b.record_observed(numeric.work,0,false)?;
        let(state,t,velocity)=outcome?;
        additions.insert("state",record(&shape,state.values));
        additions.insert("target_velocity",record(&shape,velocity.values));
        additions.insert("time",record(&[1],vec![t]));
        additions.insert("latent_valid",latent_mask(&media,&valid,&shape,b)?);
        if role=="native-conditioning"{
            actual_image(row,"source",None)?;
            let original=tensor_for(&row["fields"]["source"],&codec["inputs"]["media"])?;
            let protected=tensor_for(&row["fields"]["protected"],&Value::Null)?;
            if original.shape!=media.shape||protected.shape!=media.shape||!protected.values.iter().any(|v|*v>0.)||
                protected.values.iter().zip(original.values.iter().zip(&media.values)).any(|(m,(a,z))|!(0.0..=1.).contains(m)||(*m>0.&&a!=z)){
                return Err("E_EVIDENCE: actual paired Artwork originals do not preserve their declared protected observations".into());
            }
        }
        if row["fields"].get("brief_tokens").is_none(){
            if config["allowUnlabeled"]!=true||role!="image-flow"{
                return Err("E_EVIDENCE: this Artwork conditioning role needs its actual source-bound observed direction".into());
            }
            let shape=owned_inference::integers(&graph["inputs"]["brief_tokens"]["shape"])?;
            let [1,capacity]=shape.as_slice()else{return Err("E_MODEL: literal blank Artwork brief extent".into());};
            if *capacity<2{return Err("E_MODEL: actual byte tokenizer BOS/EOS extent".into());}
            let mut labels=vec![0i32;*capacity];labels[0]=1;labels[1]=2;
            // Literal empty brief: no claimed identity, theme, category or
            // semantic label. Only real image distribution teaches this row.
            additions.insert("brief_tokens",json!({"shape":shape,"dtype":"int32","values":labels}));
        }
    }
    let fields=row["fields"].as_object_mut().ok_or("E_EVIDENCE: actual prepared Artwork fields")?;
    fields.remove("valid");
    if role=="image-flow"{fields.remove("media");}
    for (key,value) in additions{
        if fields.insert(key.into(),value).is_some(){return Err("E_EVIDENCE: source-derived Artwork objective cannot be supplied by a corpus label".into());}
    }
    let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
    if bytes>maximum{return Err("E_RESOURCE_EXHAUSTED: actual completed Artwork curriculum sample exceeds its signed grant".into());}
    Ok(bytes)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn actual_source_support_excludes_padding_hidden_color_and_adjacent_missing_pixels()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut pixels=vec![0.;16];pixels[12]=1.;pixels[13]=-1.;pixels[14]=1.;pixels[15]=-1.;
        let media=Tensor::new(vec![1,4,2,2],pixels)?;
        let extent=Tensor::new(vec![1,4,2,2],vec![1.,1.,1.,0.].repeat(4))?;
        let valid=actual_valid(&media,&extent)?;
        assert_eq!(&valid[..4],&[1.,0.,1.,0.]);assert_eq!(&valid[12..],&[1.,1.,1.,0.]);
        let(_,horizontal)=adjacent(&media,&valid,3,&mut b)?;
        assert_eq!(horizontal["values"][0].as_f64(),Some(0.));
        assert_eq!(horizontal["values"][6].as_f64(),Some(1.));
        let mask=latent_mask(&media,&extent,&[1,2,1,1],&mut b)?;
        assert_eq!(mask["values"][0].as_f64(),Some(0.75));
        assert_eq!(mask["values"][1].as_f64(),Some(0.75));
        Ok(())
    }
}
