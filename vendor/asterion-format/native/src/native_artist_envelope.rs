//! Ordinary E06 may condition original performances on the actual retained
//! Artist vocal package. This is the measured acoustic projection of the
//! already-authorized source, NOT a replacement for artist.voice's own
//! articulatory realization, a new speaker claim, or source audio replay.
use super::*;
use sha2::{Digest as _,Sha256};

#[derive(Clone,Debug)]
struct Recording{
    id:String,resource:String,original:String,source_group:Option<String>,work_group:Option<String>,
    extent:u64,encoded:Option<String>,
}
fn source_digest(value:&Value)->Result<String>{
    let s=value.as_str().ok_or("E_EVIDENCE: original Artist vocal recording")?;
    let _:neutral::Digest=s.parse()?;Ok(s.to_owned())
}
fn text_key(v:&Value)->Option<String>{v.as_str().filter(|v|!v.trim().is_empty()).map(str::to_owned)}
fn recording(id:String,sample:&Value,identity:&str)->Result<Recording>{
    if sample["attribution"]["canonicalIdentity"]!=identity||
        !sample["evidence"].as_array().is_some_and(|v|!v.is_empty()){
        return Err("E_IDENTITY: exact attributed Artist vocal sample required".into());
    }
    let original=source_digest(&sample["source"]["sha256"])?;
    let provenance=&sample["provenance"]["original"];
    let resource=sample["resource"].as_str().unwrap_or(&id).to_owned();
    let source_group=text_key(&provenance["source_group"]).or_else(||text_key(&sample["provenance"]["source_group"]));
    let work_group=text_key(&provenance["work_group"]).or_else(||text_key(&sample["provenance"]["work_group"]));
    let extent=sample["source"]["interval"].as_array().filter(|v|v.len()==2)
        .and_then(|v|v[1].as_u64()?.checked_sub(v[0].as_u64()?))
        .unwrap_or_else(||sample["size"].as_u64().unwrap_or(0));
    let encoded=sample.get("sha256").map(source_digest).transpose()?;
    Ok(Recording{id,resource,original,source_group,work_group,extent,encoded})
}
fn roots(parents:&mut[usize],mut i:usize)->usize{
    while parents[i]!=i{parents[i]=parents[parents[i]];i=parents[i];}i
}
/// Connected original/work/source groups get one representative each, not
/// one vote per phonetic window or re-export. Selection is made from actual
/// retained extent, before looking at acoustic outcome or model fit.
fn independent(rows:Vec<Recording>,b:&mut Budget<'_>)->Result<Vec<Recording>>{
    let mut parent=(0..rows.len()).collect::<Vec<_>>();
    let mut keys=BTreeMap::<(&str,&str),usize>::new();
    for(i,row)in rows.iter().enumerate(){
        let identities=[Some(("original",row.original.as_str())),row.source_group.as_deref().map(|v|("source",v)),
            row.work_group.as_deref().map(|v|("work",v)),row.encoded.as_deref().map(|v|("encoded",v))];
        for key in identities.into_iter().flatten(){
            b.branch()?;
            if let Some(&j)=keys.get(&key){
                let a=roots(&mut parent,i);let z=roots(&mut parent,j);
                parent[a.max(z)]=a.min(z);
            }else{keys.insert(key,i);}
        }
    }
    let mut chosen=BTreeMap::<usize,usize>::new();
    for(i,row)in rows.iter().enumerate(){
        b.branch()?;let group=roots(&mut parent,i);
        if chosen.get(&group).is_none_or(|&j|row.extent>rows[j].extent||
            row.extent==rows[j].extent&&row.id<rows[j].id){chosen.insert(group,i);}
    }
    let selected=chosen.into_values().collect::<BTreeSet<_>>();
    Ok(rows.into_iter().enumerate().filter_map(|(i,row)|selected.contains(&i).then_some(row)).collect())
}
fn advertised(profile:&Value,status:&Value)->Result<(String,Vec<String>,String)>{
    let voice=&profile["data"]["artist"]["voice"];let availability=&voice["availability"];
    let identity=operative::field(availability,"canonicalIdentity")?;
    let sample_ids=selectors(&profile["content"]["artist.voice.samples"])?;
    let mechanisms=selectors(&profile["content"]["artist.voice.mechanisms"])?;
    let public=operative::field(&profile["operations"],"artist.voice")?;
    if availability["schema"]!="asterion.artist-vocal-availability/1"||availability["sampleObjects"]!=json!(sample_ids)||
        availability["mechanismObjects"]!=json!(mechanisms)||availability["identityMechanism"]!=public||
        availability["identityRealizationAvailable"]!=true||availability["playbackAvailable"]!=true||
        !mechanisms.iter().any(|id|id==public)||
        ["schema","canonicalIdentity","sampleObjects","mechanismObjects","identityMechanism","identityRealizationAvailable","playbackAvailable"]
            .iter().any(|key|availability[*key]!=status[*key]){
        return Err("E_INTEGRITY: actual Artist voice package authority and retained samples disagree".into());
    }
    Ok((identity.to_owned(),sample_ids,public.to_owned()))
}
impl NativeSession{
    pub(in crate::native_session) fn artist_envelope(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let signed=self.source.reader.manifest();let manifest=&signed.manifest;
        if manifest.profile!=Some(Profile::Knowledge(5))||!self.compute||self.output_only||
            self.source.reader.authority()!=AuthorityState::Authorized||q["expected"]!=self.source.revision()||
            q["manifestChunk"]!=signed.chunk_digest()?.to_string(){
            return Err("E_PERMISSION: exact authorized Artist vocal package required".into());
        }
        let root=manifest.exports.get("asterion.profile").ok_or("E_INCOMPLETE: Artist profile")?.object.to_string();
        let profile=self.source.record("objects",&root,b)?.ok_or("E_INCOMPLETE: Artist profile")?;
        let payload=&profile["payload"];
        let status_ids=selectors(&payload["content"]["artist.voice.status"])?;
        if status_ids.len()!=1{return Err("E_INCOMPLETE: exact Artist vocal availability record".into());}
        let status=self.source.record("objects",&status_ids[0],b)?.ok_or("E_INCOMPLETE: Artist vocal availability")?;
        let(identity,ids,public)=advertised(payload,&status["payload"])?;
        if manifest.exports.get("artist.voice").is_none_or(|e|e.object.to_string()!=public){
            return Err("E_INTEGRITY: exact Artist voice export".into());
        }
        let mechanism=self.source.record("mechanisms",&public,b)?.ok_or("E_INCOMPLETE: actual Artist vocal mechanism")?;
        let contract=&mechanism["payload"]["contract"];
        if contract["inputs"]["performance"]["semantic_id"]!="asterion:voice/performance"||
            contract["outputs"]["vocalState"]["semantic_id"]!="asterion:voice/realization"{
            return Err("E_INCOMPATIBLE: actual Artist performance-to-vocal-state contract".into());
        }
        let memory=(b.limits.memory_bytes/4).min(self.available_memory()?/2);
        if memory<16<<20{return Err("E_RESOURCE_EXHAUSTED: Artist acoustic evidence".into());}
        let _held=self.reserve_external(memory)?;
        let mut rows=Vec::new();let mut metadata_bytes=0u64;
        for id in ids{
            b.branch()?;
            let row=self.source.record("objects",&id,b)?.ok_or("E_INCOMPLETE: retained Artist vocal sample")?;
            let sample=recording(id,&row["payload"],&identity)?;
            if SemanticId::from_str(&sample.resource)?.namespace!=manifest.namespace{
                return Err("E_SCOPE: Artist envelope reads only retained owned audio".into());
            }
            metadata_bytes=metadata_bytes.checked_add(512+sample.id.len()as u64+sample.resource.len()as u64+
                sample.source_group.as_ref().map_or(0,|s|s.len()as u64)+sample.work_group.as_ref().map_or(0,|s|s.len()as u64))
                .filter(|n|*n<=memory/4).ok_or("E_RESOURCE_EXHAUSTED: Artist source group workspace")?;
            rows.push(sample);
        }
        let selected=independent(rows,b)?;
        let group_count=selected.len();
        let mut decoded=BTreeSet::new();let mut encoded=BTreeSet::new();
        let mut measurements=Vec::new();let mut periodic=Vec::new();let mut evidence=Vec::new();
        for sample in selected{
            let mut query=json!({"namespace":self.source.namespace(),"revision":self.source.revision(),
                "operation":"resourceInfo","id":sample.resource,"retention":"export"});
            let info=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
            let size=info["info"]["size"].as_u64().filter(|n|*n>0&&*n<=(memory-metadata_bytes)/12).ok_or("E_RESOURCE_EXHAUSTED: actual retained vocal sample")?;
            if !matches!(info["info"]["mime"].as_str(),Some("audio/wav"|"audio/x-wav"|"audio/wave")){
                return Err("E_TYPE: actual attributed WAV audio required".into());
            }
            let expected=source_digest(&info["info"]["sha256"])?;
            if sample.encoded.as_ref().is_some_and(|digest|digest!=&expected){return Err("E_INTEGRITY: Artist vocal sample digest changed".into());}
            if !encoded.insert(expected.clone()){continue;}
            let mut bytes=Vec::new();
            while (bytes.len()as u64)<size{
                let start=bytes.len()as u64;let end=(start+32768).min(size);
                query["operation"]=json!("readResource");query["start"]=json!(start);query["end"]=json!(end);
                let read=self.query_metered_retained(&query,b,cancel.clone(),"export")?;
                if read["resource"]!=sample.resource||read["revision"]!=self.source.revision()||read["sha256"]!=expected||
                    read["start"]!=start||read["end"]!=end{return Err("E_STALE: actual Artist vocal sample changed".into())}
                let part:Vec<u8>=serde_json::from_value(read["bytes"].get("nativeBytes").unwrap_or(&read["bytes"]).clone())?;
                if part.len()as u64!=end-start{return Err("E_INTEGRITY: incomplete Artist audio sample".into())}
                bytes.extend(part);
            }
            if format!("{:x}",Sha256::digest(&bytes))!=expected{return Err("E_INTEGRITY: actual Artist audio bytes".into());}
            let clip=crate::knowledge_audio::read(&bytes,b)?;drop(bytes);
            let Some(witness)=crate::knowledge_audio::decoded_vocal_witness(&clip,b)? else {
                return Err("E_RESOURCE_EXHAUSTED: complete decoded vocal-source witness".into());
            };
            if !decoded.insert(witness.clone()){continue}
            let bands=crate::knowledge_audio::measure(&clip.samples,clip.rate,b)?;
            periodic.push(crate::knowledge_audio::periodic_voice_observation(&clip.samples,clip.rate,b)?);
            measurements.push(bands);
            evidence.push(json!({"sample":sample.id,"sha256":expected,"originalSha256":sample.original,
                "workGroup":sample.work_group,"sourceGroup":sample.source_group,"decodedWitness":witness}));
        }
        let mut model=crate::knowledge_audio::voice_with_periodic(&measurements,&periodic)?;
        if model.get("registerResonanceAssessment").is_some(){model["registerResonanceAssessment"]["distinctDecodedOriginals"]=json!(decoded.len());}
        let result=json!({"model":model,"strength":1.,"attributedArtist":identity,
            "evidence":evidence.iter().filter_map(|row|row["sha256"].as_str()).collect::<BTreeSet<_>>(),
            "artistAcousticEvidence":{"schema":"asterion.artist-vocal-envelope-evidence/1",
                "identityMechanism":public,"availabilityObject":status_ids[0],"retainedSourceGroups":group_count,
                "distinctDecodedSources":decoded.len(),"observations":evidence,"exactOwnedSources":true,
                "operativeVoiceIdentityClaimed":false},
            "canonicalOutput":false});
        b.output(&result)?;Ok(result)
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn overlapping_source_work_views_do_not_inflate_artist_support()->Result<()>{
        let record=|id:&str,source:char,sg:&str,wg:&str,extent|Recording{id:id.into(),resource:id.into(),original:source.to_string().repeat(64),
            source_group:Some(sg.into()),work_group:Some(wg.into()),extent,encoded:None};
        let c=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&c);
        let rows=vec![record("one",'1',"s1","work-a",20),record("two",'1',"s2","work-b",40),
            record("three",'2',"s3","work-b",10),record("four",'3',"s4","work-c",15)];
        let chosen=independent(rows,&mut b)?;
        assert_eq!(chosen.iter().map(|r|r.id.as_str()).collect::<Vec<_>>(),vec!["two","four"]);
        Ok(())
    }
}
