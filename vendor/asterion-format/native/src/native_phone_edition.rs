//! Complete deliverables from single-operation production interfaces. The
//! host supplies independently frozen references. No producer summary is
//! substituted for the reopened GLB/WAV, or for an acoustic observation.
use super::*;
use sha2::{Digest as _,Sha256};

impl NativeSession{
    pub(crate) fn phone_edition(&self,profile:&str,resolver:&str,b:&mut Budget<'_>)->Result<()>{
        let role=match profile{"E01"|"E02"=>"produce/image","E03"=>"produce/geometry","E04"=>"produce/animation","E05"=>"produce/sound","E06"=>"produce/voice","E07"=>"produce/document","E08"=>"produce/identification","E09"=>"produce/knowledge-proposal",
            _=>return Err("E_SCOPE: complete production observer unavailable".into())};
        let m=&self.source.reader.manifest().manifest;
        let required=if role=="produce/image"{vec![role,"produce/image-edit"]}else{vec![role]};
        if m.exports.keys().filter(|name|name.starts_with("produce/")).map(String::as_str).collect::<Vec<_>>()!=required{
            return Err("E_SCOPE: additional production exports require independent coverage".into())
        }
        let root=m.exports.get("asterion.profile").ok_or("E_INCOMPLETE: signed root")?.object.to_string();
        let record=self.source.record("objects",&root,b)?.ok_or("E_INCOMPLETE: production declaration")?;
        let p=&record["payload"];
        let acquisition=&p["data"]["initialOwnedAcquisition"];
        // Writing owns its interpreter. Bind the whole signed package on
        // that arm, not an absent external E07 checkpoint or today's default.
        let pinned=if profile=="E07"{self.source.reader.preserved_sha256().is_some_and(|sha|sha.to_string()==resolver)}
            else if matches!(profile,"E01"|"E02"|"E03"|"E04"|"E05")&&resolver.is_empty(){
                acquisition["directProductionOnly"]==true&&acquisition["requestInterpreter"]=="not-included"&&
                    acquisition.get("requestResolver").is_none()&&!m.exports.contains_key("asterion.request.resolve")
            }else if profile=="E06"&&resolver.is_empty(){
                acquisition["directVoiceOnly"]==true&&acquisition["requestInterpreter"]=="not-included"&&
                    acquisition.get("requestResolver").is_none()&&!m.exports.contains_key("asterion.request.resolve")&&m.exports.contains_key("plan/voice")
            }else if profile=="E08"&&resolver.is_empty(){
                acquisition["directRecognitionOnly"]==true&&acquisition["requestInterpreter"]=="not-included"&&
                    acquisition.get("requestResolver").is_none()&&!m.exports.contains_key("asterion.request.resolve")&&m.exports.contains_key("produce/identification")
            }else if profile=="E09"&&resolver.is_empty(){
                acquisition["directCreatorOnly"]==true&&acquisition["requestInterpreter"]=="not-included"&&
                    acquisition.get("requestResolver").is_none()&&!m.exports.contains_key("asterion.request.resolve")&&m.exports.contains_key("produce/knowledge-proposal")
            }else{!resolver.is_empty()&&acquisition["requestResolver"]["checkpointSha256"]==resolver};
        if acquisition["profile"]!=profile||!pinned{
            return Err("E_STALE: embedded interpreter does not match the authorized closure".into())
        }
        let interface=&array(&p["content"]["executable.production"],1)?[0];
        let object=self.source.record("objects",interface.as_str().ok_or("E_TYPE: interface")?,b)?.ok_or("E_INCOMPLETE: production interface")?;
        let actions=&object["payload"]["actions"];
        if role=="produce/image"{
            let edit=&object["payload"]["gridCorrection"];
            if edit["operation"]!="produce/image-edit"||edit["source"]!="signed-unit-NCHW"||
                edit["authorizedMask"]!="editable"||edit["preserveAlpha"]!=true||edit["localization"]!="proposal-only"{
                return Err("E_SCOPE: signed image correction contract changed".into())
            }
        }
        let operation=if profile=="E07"{&actions["produce"]}else{&actions["produce"]["operation"]};
        if actions.as_object().is_none_or(|a|a.len()!=1)||operation!=role||
            object["payload"]["mechanism"]!=m.exports[role].object.to_string(){
            return Err("E_SCOPE: unsupported or additional production actions".into())
        }
        Ok(())
    }
}
pub(super) fn observe(profile:u8,result:&Value,case:&Value,target:&Value,errors:&mut Value,b:&mut Budget<'_>,c:&AtomicBool)->Result<()>{
    let artifact=&array(&result["artifacts"],1)?[0];
    let payload=&result["objects"][1]["payload"];
    if profile==5{
        // phone_pcm::delivered has already authenticated and decoded the
        // entire artifact. Do not retain a second WAV-sized copy here.
        if target!="window"||artifact["mime"]!="audio/wav"||payload["instruction"]!=case["brief"]||
            payload["score"]!=case["argument"]||errors["durationSamples"]!=0||
            errors["exportedSamples"].as_u64().is_none_or(|n|n<128||payload["audio"]["shape"][2]!=n)||
            errors["clippedFraction"].as_f64().is_none(){
            return Err("E_INTEGRITY: Sound window request, complete delivered PCM and reference clock required".into())
        }
        errors["verifiedExport"]=json!(1);
        return Ok(())
    }
    let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes/2,b.limits.work.saturating_sub(b.work));
    let bytes=crate::owned_codec::checked_source_bytes(artifact,&mut numeric,c);
    b.record_observed(numeric.work,0,false)?;
    let bytes=bytes?;
    b.charge(bytes.len()as u64*8,0)?;
    if artifact["sha256"]!=format!("{:x}",Sha256::digest(&bytes)){
        return Err("E_INTEGRITY: finished artifact digest".into())
    }
    if profile==6&&artifact["mime"]=="audio/wav"{
        if let Some(samples)=errors.get("exportedSamples"){
            if samples!=&payload["timeline"]["end"]||errors["clippedFraction"].as_f64().is_none(){
                return Err("E_INTEGRITY: decoded vocal sample count and observed timeline".into())
            }
        }else{
        let mut reader=hound::WavReader::new(std::io::Cursor::new(bytes))?;
        let spec=reader.spec();
        let audio=&payload["audio"];
        let n=payload["timeline"]["end"].as_u64().ok_or("E_SHAPE: vocal timeline")?;
        let stride=usize::try_from(audio["shape"][2].as_u64().ok_or("E_SHAPE: sample stride")?)?;
        if spec.sample_format!=hound::SampleFormat::Int||spec.channels!=2||spec.sample_rate!=8000||
            !matches!(spec.bits_per_sample,16|24|32)||u64::from(reader.duration())!=n||n>stride as u64{
            return Err("E_INTEGRITY: delivered vocal clock".into())
        }
        let scale=(1u64<<(spec.bits_per_sample-1))as f64;
        let mut count=0u64;let mut saturated=0u64;
        for (i,sample) in reader.samples::<i32>().enumerate(){
            if i%1024==0{b.charge(1024*48,0)?;}
            let value=number(&audio["values"][(i%2)*stride+i/2])?;
            let code=f64::from(sample?);
            if !(-1.0..=1.0).contains(&value)||(code-value*scale).abs()>1.0{
                return Err("E_INTEGRITY: measured signal differs from exported samples".into())
            }
            if code.abs()>=scale-1.{saturated+=1;}
            count+=1;
        }
        if count!=2*n{return Err("E_INCOMPLETE: exported stereo waveform".into())}
        errors["clippedFraction"]=json!(saturated as f64/count as f64);
        }
        let segments=array(&payload["timeline"]["segments"],observation_capacity(b,128)?)?;
        let phones=array(target,observation_capacity(b,128)?)?;
        let mut mismatches=segments.len().abs_diff(phones.len());
        for (segment,phone) in segments.iter().zip(phones){
            b.charge(32,0)?;
            if segment["phone"]!=*phone{mismatches+=1;}
        }
        if case["brief"]!=payload["instruction"]{return Err("E_INTEGRITY: changed utterance".into())}
        errors["phoneSequenceErrors"]=json!(mismatches);
    }else if profile==3&&artifact["mime"]=="model/gltf-binary"{
        drop(bytes);
        let mut numeric=crate::owned_inference::Budget::new(b.limits.memory_bytes/2,b.limits.work.saturating_sub(b.work));
        let asset=crate::owned_codec::decode(&json!({"schema":"asterion.codec/1","format":"glb"}),artifact,&mut numeric,c);
        b.record_observed(numeric.work,0,false)?;
        let asset=asset?;
        let part=&array(&asset["parts"],1)?[0];
        let limit=observation_capacity(b,512)?;
        let palette=array(&array(&asset["skins"],1)?[0]["joints"],limit)?.len();
        let mesh=&payload["asset"];
        let input=array(&mesh["vertices"],limit)?;
        let vertices=array(&part["vertices"],limit)?;
        let faces=array(&mesh["faces"],limit)?;
        let index=array(&part["indices"],limit.saturating_mul(3))?;
        if input.len()!=vertices.len()||part["mode"]!="Triangles"||index.len()!=3*faces.len()||!part["material"].is_number()||
            !asset["images"].as_array().is_some_and(|v|!v.is_empty()&&v.iter().all(|i|i["state"]=="materialized")){
            return Err("E_INCOMPLETE: mesh, material or texture export".into())
        }
        let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];let mut centre=[0.;3];
        let mut distortion=0f64;let mut collapsed=0usize;
        for (i,vertex) in vertices.iter().enumerate(){
            b.charge(512,0)?;
            for k in 0..3{
                let x=number(&vertex[k])?;
                if (x-number(&input[i][k])?).abs()>1e-5*(1.+x.abs()){return Err("E_INTEGRITY: exported vertex moved".into())}
                lo[k]=lo[k].min(x);hi[k]=hi[k].max(x);centre[k]+=x/vertices.len()as f64;
            }
            let mut weight=0.;
            for k in 0..4{
                let value=number(&part["weights"][i][k])?;
                if !(0.0..=1.).contains(&value)||part["joints"][i][k].as_u64().is_none_or(|j|j>=palette as u64){
                    return Err("E_SHAPE: invalid exported joint influence".into())
                }
                weight+=value;
            }
            // A new independent rig review already checked every
            // JOINTS_n / WEIGHTS_n pair and normalized the complete row
            // from the actual GLB. Its first quartet need not sum to one.
            // Retain the historical single-set policy for older grants.
            if errors.get("rigUnresolved").is_none()&&(weight-1.).abs()>0.001{
                return Err("E_SHAPE: unnormalized exported joint weights".into())
            }
        }
        let scale=(0..3).map(|i|hi[i]-lo[i]).fold(0.,f64::max);
        if scale<=1e-12{return Err("E_SHAPE: collapsed export".into())}
        let mut area=0.;
        for (i,face) in faces.iter().enumerate(){
            b.charge(512,0)?;
            let mut points=[[0.;5];3];
            for j in 0..3{
                let id=usize::try_from(index[3*i+j].as_u64().ok_or("E_TYPE: GLB index")?)?;
                if id>=vertices.len()||face[j]!=id{return Err("E_INTEGRITY: exported mesh connectivity".into())}
                for k in 0..3{points[j][k]=number(&vertices[id][k])?/scale;}
                for k in 0..2{points[j][3+k]=number(&part["uv"][id][k])?;}
            }
            let x=points;
            let d=|k:usize,j:usize|x[j][k]-x[0][k];
            let det=|k:usize,l:usize|d(k,1)*d(l,2)-d(k,2)*d(l,1);
            let xyz=libm::sqrt(det(0,1).powi(2)+det(1,2).powi(2)+det(2,0).powi(2));
            let uv=det(3,4).abs();
            if xyz<=1e-10||uv<=1e-10{collapsed+=1;}
            area+=xyz/2.;
            distortion=distortion.max((uv-xyz).abs()/(uv+xyz).max(1e-12));
        }
        let mut offset=0.;
        for i in 0..3{offset+=((centre[i]-lo[i])/scale-number(&target[3+i])?).abs()/3.;}
        errors["exportCentroid"]=json!(offset);
        errors["exportArea"]=json!((area-number(&target[6])?).abs());
        errors["collapsedUV"]=json!(collapsed);
        errors["areaDistortion"]=json!(distortion);
    }else{return Err("E_SCOPE: unmatched finished production form".into())}
    errors["verifiedExport"]=json!(1);
    Ok(())
}

// Resolve on the actual signed edition selected for this dependency arm.
// Only the owner's ordinary interpretation kernel runs. It cannot submit a
// task, edit a file, choose a seed, or see a target, reference or answer key.
impl NativeSession{
    pub(crate) fn phone_interpret(&self,utterance:&str,profile:&str,checkpoint:&str,b:&mut Budget<'_>,
                                 cancel:Arc<AtomicBool>)->Result<Value>{
        self.phone_interpret_exact(utterance,profile,checkpoint,"K03",b,cancel)
    }

    // The existing private composition arm still requires K03. A separate
    // sealed proposal task may request exactly one other declared derivative.
    // Never pass that expected kind (or a held answer) into the resolver.
    pub(crate) fn phone_interpret_proposal(&self,utterance:&str,checkpoint:&str,kind:&str,b:&mut Budget<'_>,
                                          cancel:Arc<AtomicBool>)->Result<Value>{
        if !matches!(kind,"K01"|"K02"|"K03"|"K04"|"K05"|"K06"|"K07"){
            return Err("E_SCOPE: signed Creator proposal kind".into())
        }
        self.phone_interpret_exact(utterance,"E09",checkpoint,kind,b,cancel)
    }

    fn phone_interpret_exact(&self,utterance:&str,profile:&str,checkpoint:&str,kind:&str,b:&mut Budget<'_>,
                             cancel:Arc<AtomicBool>)->Result<Value>{
        use std::str::FromStr;
        self.phone_edition(profile,checkpoint,b)?;
        let resolver=self.source.reader.manifest().manifest.exports.get("asterion.request.resolve")
            .ok_or("E_INCOMPLETE: signed interpreter")?.object.to_string();
        let resolver_hash={
            let memory=b.limits.memory_bytes;
            let maximum=usize::try_from(b.limits.work.saturating_sub(b.work))?;
            let checked=self.source.reader.checked(|reference|{
                b.charge(reference.raw_bytes.div_ceil(64)+1,reference.raw_bytes)?;Ok(memory/2)
            },&cancel);
            self.source.reader.verify_semantic_index("mechanisms",&checked,maximum,usize::try_from(memory/2)?,&cancel)?;
            self.source.index("mechanisms").get(&checked,&SemanticId::from_str(&resolver)?.key())?
                .ok_or("E_INCOMPLETE: resolver record")?
        };
        let pin=format!("{}:{}",self.source.revision(),resolver_hash);
        let role=match profile{"E01"|"E02"=>"produce/image","E03"=>"produce/geometry","E04"=>"produce/animation","E05"=>"produce/sound","E06"=>"produce/voice","E07"=>"produce/document","E08"=>"produce/identification","E09"=>"produce/knowledge-proposal",
            _=>return Err("E_SCOPE: unsupported interpreted export".into())};
        let lease=self.lease();
        let task=operative::digest("phone-resolution-input",&json!([profile,utterance]))?;
        let mut context=self.capture_context(&json!({"utterance":utterance,"selection":null,
            "creativeAuthorization":{"task_id":task,"seed":vec![0u8;32],"variations":1,"objective_scope":role}}),&pin,&lease,b)?;
        // A timeless, selection-free request. Live lease checks still use
        // the actual session time. No execution authorization is carried out.
        context.explicit_time=None;
        self.verify_text_context(&context,b,cancel.clone())?;
        self.validate_conversation_scope(&context,&pin,&lease,b)?;
        let mut invoke=|input:&Value,inner:&mut Budget<'_>|->Result<Value>{
            let mut answer=self.invoke_metered(&json!({"operation":resolver,"inputs":input}),inner,cancel.clone())?;
            if answer["revision"]!=self.source.revision()||answer["namespace"]!=self.source.namespace(){
                return Err("E_STALE: interpreter pin".into())
            }
            self.check_output_retention(&answer["dependencies"],"local",&cancel)?;
            Ok(answer["result"].take())
        };
        let mut language=operative::conversation::NativeResolver{pin,invoke:&mut invoke};
        let actual=operative::conversation::resolve_at(context,&mut language,&self.source,&lease,self.now,b)?;
        let intent=&actual["operation"];
        if actual["status"]!="resolved"||intent["kind"]!="creative"||
            intent["namespace"]!=self.source.namespace()||intent["operation"]!=role{
            return Err("E_UNRESOLVED: expected exactly one matching creative intent".into())
        }
        let fields=intent["inputs"].as_object().ok_or("E_TYPE: resolved production fields")?;
        if profile=="E08"{
            if fields.iter().any(|(name,value)|match name.as_str(){
                "instruction"=>false,"condition"|"prior"=>value!="",_=>true
            }){return Err("E_SCOPE: independent observation excludes corrections and forced identity".into())}
            return Ok(json!({"brief":operative::field(&intent["inputs"],"instruction")?}))
        }
        let expected=match profile{"E01"|"E02"|"E07"=>1,"E06"=>3,_=>2};
        if fields.len()!=expected{return Err("E_SCOPE: unexpected interpreter fields".into())}
        if profile=="E07"{return Ok(json!({"brief":operative::field(&intent["inputs"],"captured_context")?}))}
        let mut case=json!({"brief":operative::field(&intent["inputs"],"instruction")?});
        if matches!(profile,"E01"|"E02"){return Ok(case)}
        if profile=="E09"{
            if intent["inputs"]["derivative"]!=kind{return Err("E_SCOPE: unexpected Creator derivative".into())}
            case["argument"]=json!(kind);
            return Ok(case)
        }
        if profile=="E03"{case["argument"]=json!(operative::field(&intent["inputs"],"construction")?);}
        else if profile=="E04"{
            let rate=intent["inputs"]["frameRate"].as_u64().filter(|n|(1..=65535).contains(n)).ok_or("E_CLOCK: resolved frame rate")?;
            case["argument"]=json!(rate);
        }
        else if profile=="E05"{case["argument"]=json!(operative::field(&intent["inputs"],"score")?);}
        else{
            if !intent["inputs"]["phones"].is_array()||!intent["inputs"]["notes"].is_array(){
                return Err("E_TYPE: expected complete vocal instructions".into())
            }
            case["argument"]=intent["inputs"]["phones"].clone();
            case["notes"]=intent["inputs"]["notes"].clone();
        }
        Ok(case)
    }
}
