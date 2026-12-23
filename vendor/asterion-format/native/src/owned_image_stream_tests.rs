//! Future independently decoded PNG and actual journal-capability regressions.
//! These authored mathematical inputs are not generated product media or
//! artistic competence evidence; this source is run only when authorized.
use super::*;
use crate::{neutral::{NamespaceId,SemanticId,ChunkKind,Digest},operative::{Limits,tasks::*}};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

struct Boundary;
impl Admission for Boundary{
    fn validate(&self,_:&TaskSpec,_:Option<&Checkpoint>,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    fn rebase(&self,_:&TaskSpec,_:&Checkpoint,_:&TaskSpec,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
    fn outcome(&self,_:&StageCall,_:&StageOutcome,b:&mut Budget<'_>)->Result<()>{b.charge(1,0)}
}
fn limits()->Limits{Limits{work:100_000_000,read_bytes:128<<20,output_bytes:32<<20,memory_bytes:64<<20,depth:128,branches:1_000_000}}
fn spec(id:&str)->TaskSpec{
    let namespace=NamespaceId([0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,1]);let semantic=SemanticId{namespace,local:[0,0,0,0,0,0,0x40,0,0x80,0,0,0,0,0,0,2]};
    let pin=Digest::chunk(ChunkKind::NATIVE,b"future independent image byte fixture").to_string();
    TaskSpec{protocol:"asterion.task/1".into(),id:id.into(),entry:Entry{namespace:namespace.to_string(),revision:pin.clone(),operation:"owned-unit".into(),mechanism:semantic.to_string(),body:pin.clone(),contract:pin.clone(),closure:pin.clone()},
        request:json!({"purpose":"future actual image byte fixture"}),context:json!({}),pins:vec![Pin{namespace:namespace.to_string(),revision:pin.clone(),manifest:pin.clone(),roots:BTreeSet::from([pin])}],
        streams:BTreeMap::from([("root".into(),SeedStream{seed:"11".repeat(32),counter:0})]),numeric_policy:json!("strict-reference-v1"),dependencies:vec![],priority:0,
        resources:Resources{work:100_000_000,memory_bytes:32<<20,read_bytes:128<<20,output_bytes:32<<20,wall_nanos:60_000_000_000,cpu_nanos:60_000_000_000},continuation_protocol:Some("asterion.continuation/1".into()),rebase:None}
}
fn profile()->Value{json!({"schema":"asterion.codec/1","format":"png","layout":"image-tiles","maximumPixels":1000,"maximumTilePixels":100,"maximumTiles":16,
    "cacheBlocks":2,"bitDepth":16,"maximumOverlapRms":1e-12,"maximumOverlapAbsolute":1e-12,"compressionLevel":6})}
fn authored_tile(origin:usize,altered:bool)->Vec<u8>{
    let mut bytes=b"ASTILE02".to_vec();for value in [3u64,3,origin as u64,0,4,3*3*4*8,0]{bytes.extend_from_slice(&value.to_le_bytes());}
    for y in 0..3{for x in 0..3{let global=origin+x;let red=if altered{0.25}else{global as f64/4.};
        for value in [2.*red-1.,y as f64-1.,0.5,1.]{bytes.extend_from_slice(&value.to_le_bytes());}}}bytes
}
fn retained_fixture(directory:&std::path::Path,originals:&std::path::Path,id:&str,altered:bool,b:&mut Budget<'_>)->Result<(Journal,RunLease,TaskReadBinding,Value,String,String)>{
    retained_fixture_with(directory,originals,id,b,|i|authored_tile(i*2,altered&&i==1))
}
fn retained_fixture_with(directory:&std::path::Path,originals:&std::path::Path,id:&str,b:&mut Budget<'_>,make:impl Fn(usize)->Vec<u8>)->Result<(Journal,RunLease,TaskReadBinding,Value,String,String)>{
    let mut sources=Vec::new();for i in 0..2{let bytes=make(i);let path=originals.join(format!("tile-{i}"));std::fs::write(&path,&bytes)?;
        sources.push(SourceFile{name:format!("tile-{i}"),role:"authored-image-tile".into(),media_type:"application/vnd.asterion.image-tile".into(),path,bytes:bytes.len()as u64,receipt:json!({"fixture":"actual authored numeric values"})});}
    let mut journal=Journal::open(directory,Policy::default(),true,b)?;journal.submit_with_inputs(spec(id),&sources,&Boundary,b)?;
    let lease=journal.claim_task("unit",id,&Boundary,b)?.lease.ok_or("actual image task claim")?;
    let binding=TaskReadBinding::for_call(directory.into(),Policy::default(),&lease.call);let description=binding.describe();
    let mut tiles=Vec::new();for i in 0..2{let handle=description["artifacts"].as_array().unwrap().iter().find(|row|row["name"]==format!("tile-{i}")).ok_or("actual captured image tile")?;tiles.push(json!({"retained":handle}));}
    let namespace=lease.call.spec.entry.namespace.clone();let revision=lease.call.spec.entry.revision.clone();
    Ok((journal,lease,binding,json!({"media":{"schema":"asterion.image-tiles/1","extent":[5,3],"tileExtent":[3,3],"overlap":1,"tiles":tiles}}),namespace,revision))
}
fn persist(journal:&mut Journal,lease:&RunLease,binding:&TaskReadBinding,result:&Value,b:&mut Budget<'_>)->Result<Vec<u8>>{
    let stream=binding.produced(&result["bytes"],&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,b)?;
    let length=stream.bytes();let receipt=json!({"namespace":lease.call.spec.entry.namespace,"revision":lease.call.spec.entry.revision,"sha256":stream.sha256()});
    let outcome=StageOutcome{status:StageStatus::Completed,phase:"complete authored numeric image fixture".into(),native_state:json!({"fixture":"actual bytes only"}),continuation:Value::Null,
        streams:lease.call.advanced_streams("root")?,outputs:vec![OwnedBytes{name:"authored-encoded-output".into(),role:"native-export".into(),media_type:result["mime"].as_str().ok_or("actual MIME")?.into(),bytes:Vec::new(),stream:Some(stream),receipt}],
        retained_artifacts:BTreeSet::new(),receipt:json!({"fixture":"actual storage and conventional decode; no performance measurement"}),pure:true,work:b.work,read_bytes:b.read_bytes};
    journal.complete(lease,outcome,Timing{wall_nanos:1,thread_cpu_nanos:1,process_cpu_nanos:1,process_cpu_is_shared:true},&Boundary,b)?;
    let(_,checkpoint)=journal.historical_checkpoint(&lease.call.spec.id,None,b)?;
    journal.read_artifact(&lease.call.spec.id,&checkpoint.artifacts[0],0,length,b)
}
#[test]
fn streamed_png16_reopens_with_an_independent_conventional_decoder()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,input,namespace,revision)=retained_fixture(directory.path(),originals.path(),"actual-image",false,&mut b)?;drop(originals);
    let result=encode(&profile(),&input,&binding,&namespace,&revision,&mut b)?;assert_eq!(result["metadata"]["completePixelCoverage"],true);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();assert_eq!(decoded.dimensions(),(5,3));
    for y in 0..3{for x in 0..5{let actual=decoded.get_pixel(x,y).0;let expected=[(x as f64/4.*65535.).round()as u16,(y as f64/2.*65535.).round()as u16,49151,65535];
        for channel in 0..4{assert!(i32::from(actual[channel]).abs_diff(i32::from(expected[channel]))<=1);}}}Ok(())
}
#[test]
fn changed_overlap_missing_tile_and_forged_artifact_never_publish()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(_journal,_lease,binding,input,namespace,revision)=retained_fixture(directory.path(),originals.path(),"seam-rejection",true,&mut b)?;
    assert!(encode(&profile(),&input,&binding,&namespace,&revision,&mut b).is_err());
    let mut missing=input.clone();missing["media"]["tiles"].as_array_mut().unwrap().pop();let mut b=Budget::new(limits(),&cancel);
    assert!(encode(&profile(),&missing,&binding,&namespace,&revision,&mut b).is_err());
    let mut forged=input;forged["media"]["tiles"][0]["retained"]["sha256"]=json!("00".repeat(32));let mut b=Budget::new(limits(),&cancel);
    assert!(encode(&profile(),&forged,&binding,&namespace,&revision,&mut b).is_err());Ok(())
}
#[test]
fn exact_float64_display_samples_are_retained_without_forced_float32_conversion()->Result<()>{
    let directory=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);let mut journal=Journal::open(directory.path(),Policy::default(),true,&mut b)?;
    journal.submit(spec("retained-double"),&Boundary,&mut b)?;let lease=journal.claim_task("unit","retained-double",&Boundary,&mut b)?.lease.ok_or("actual image task")?;
    let binding=TaskReadBinding::for_call(directory.path().into(),Policy::default(),&lease.call);let value=0.123456789012345f64;
    let input=json!({"media":{"pixels":{"shape":[1,3,1,1],"values":[value,-value,0.5]},"origin":[0,0]}});
    let profile=json!({"maximumTilePixels":4,"sampleFormat":"float64"});let result=retain(&profile,&input,&binding,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b)?;
    assert!(retain(&json!({"maximumTilePixels":4,"sampleFormat":"float32"}),&input,&binding,&lease.call.spec.entry.namespace,&lease.call.spec.entry.revision,&mut b).is_err());
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    assert_eq!(&bytes[..8],b"ASTILE02");assert_eq!(f64::from_le_bytes(bytes[64..72].try_into()?).to_bits(),value.to_bits());Ok(())
}

fn original_code(x:usize,y:usize)->[u16;4]{
    [1001+x as u16*1234,43210-y as u16*271,42+x as u16,if x==0{0}else{32001+y as u16*11}]
}
fn authored_edit_tile(origin:usize,altered:bool)->Vec<u8>{
    let mut bytes=b"ASTILE03".to_vec();for value in [3u64,3,origin as u64,0,8,3*3*8*2,0]{bytes.extend_from_slice(&value.to_le_bytes());}
    for y in 0..3{for x in 0..3{
        let mut base=original_code(origin+x,y);if altered&&x==0{base[0]+=1;}
        for value in base.into_iter().chain([65535u16,0,12345,65535]){bytes.extend_from_slice(&value.to_le_bytes());}
    }}bytes
}
fn explicit_edit()->Value{json!({"schema":"asterion.image-region-correction/1","regions":[[1,0,3,2]],
    "protected":[[2,1,1,1]],"featherPixels":0,"sourceBitDepth":16,"srgbIntent":null,"otherColorMetadata":false})}
fn explicit_candidate_fixture(origin:usize,present:bool)->Vec<u8>{
    let mut bytes=authored_edit_tile(origin,false);
    bytes[..8].copy_from_slice(b"ASTILE05");
    bytes[56..64].copy_from_slice(&(if present{1u64}else{0u64}).to_le_bytes());
    if !present{
        for pixel in bytes[64..].chunks_exact_mut(16){pixel.copy_within(..8,8);}
    }
    bytes
}
#[test]
fn retained_explicit_correction_refuses_raw_only_contribution_at_selected_pixels()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
    let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(
        directory.path(),originals.path(),"exact-candidate-incidence",&mut b,|i|explicit_candidate_fixture(i*2,i==0))?;
    input["media"]["edit"]=explicit_edit();
    // Global x=2 is in both tiles. Even though the first tile supplies a
    // proposal, the second is only raw; it must not pass as a candidate.
    assert!(encode(&profile(),&input,&binding,&namespace,&revision,&mut b).unwrap_err().to_string().contains("no actual retained correction candidate"));
    let mut b=Budget::new(limits(),&cancel);
    input["media"]["edit"]["regions"]=json!([[1,0,1,1]]);
    let result=encode(&profile(),&input,&binding,&namespace,&revision,&mut b)?;
    assert_eq!(result["metadata"]["exactCorrection"]["explicitCandidateIncidenceChecked"],true);
    assert_eq!(result["metadata"]["exactCorrection"]["selectedPixels"],1);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    assert_eq!(decoded.get_pixel(1,0).0,[65535,0,12345,65535]);
    assert_eq!(decoded.get_pixel(2,0).0,original_code(2,0));
    Ok(())
}
#[test]
fn exact_unaffected_and_protected_source_codes_survive_independent_png16_decode()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(directory.path(),originals.path(),"exact-selected-correction",&mut b,|i|authored_edit_tile(i*2,false))?;
    input["media"]["edit"]=explicit_edit();
    let result=encode(&profile(),&input,&binding,&namespace,&revision,&mut b)?;
    assert_eq!(result["metadata"]["exactCorrection"]["protectedOrUnaffectedPixels"],10);
    assert_eq!(result["metadata"]["exactCorrection"]["selectedPixels"],5);
    assert_eq!(result["metadata"]["exactCorrection"]["changedRgbaPixels"],5);
    assert_eq!(result["metadata"]["exactCorrection"]["changedAlphaPixels"],5);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    for y in 0..3{for x in 0..5{
        let expected=if (1..4).contains(&x)&&y<2&&(x,y)!=(2,1){[65535,0,12345,65535]}else{original_code(x,y)};
        assert_eq!(decoded.get_pixel(x as u32,y as u32).0,expected);
    }}
    Ok(())
}
#[test]
fn colour_only_correction_keeps_exact_alpha_and_hidden_rgb()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(
        directory.path(),originals.path(),"preserve-selected-alpha",&mut b,|i|authored_edit_tile(i*2,false))?;
    let mut edit=explicit_edit();
    edit["regions"]=json!([[0,0,4,2]]);
    edit["preserveSourceAlpha"]=json!(true);
    input["media"]["edit"]=edit;
    let result=encode(&profile(),&input,&binding,&namespace,&revision,&mut b)?;
    let proof=&result["metadata"]["exactCorrection"];
    assert_eq!(proof["changedRgbaPixels"],5);assert_eq!(proof["changedAlphaPixels"],0);
    assert_eq!(proof["changedHiddenRgbPixels"],0);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    for y in 0..3{for x in 0..5{
        let original=original_code(x,y);
        let expected=if (1..4).contains(&x)&&y<2&&(x,y)!=(2,1){
            [65535,0,12345,original[3]]
        }else{original};
        assert_eq!(decoded.get_pixel(x as u32,y as u32).0,expected);
    }}
    Ok(())
}
#[test]
fn retained_grade_blends_only_authorized_paint_before_png16_quantization()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(
        directory.path(),originals.path(),"graded-local-paint",&mut b,|i|explicit_candidate_fixture(i*2,true))?;
    let mut edit=explicit_edit();
    edit["regions"]=json!([[0,0,4,2]]);
    edit["preserveSourceAlpha"]=json!(true);
    let grade=json!({"schema":LOCAL_GRADE,"paintPercent":25,"gain":0,"contrast":0,"saturation":-100});
    edit["localGrade"]=grade.clone();
    input["media"]["edit"]=edit;
    assert!(encode(&profile(),&input,&binding,&namespace,&revision,&mut b).is_err());
    let mut program=profile();program["localGrade"]=json!(LOCAL_GRADE);
    for invalid in [json!({"gain":12}),json!(101),json!(false),json!(1.5)]{
        let mut bad=grade.clone();bad["gain"]=invalid;
        assert!(local_grade(&bad).is_err());
    }
    let result=encode(&program,&input,&binding,&namespace,&revision,&mut b)?;
    let proof=&result["metadata"]["exactCorrection"];
    assert_eq!(proof["localGrade"],grade);assert_eq!(proof["selectedPixels"],5);
    assert_eq!(proof["changedAlphaPixels"],0);assert_eq!(proof["changedHiddenRgbPixels"],0);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    let grey=65535.0*0.2126+12345.0*0.0722;
    for y in 0..3{for x in 0..5{
        let mut expected=original_code(x,y);
        if (1..4).contains(&x)&&y<2&&(x,y)!=(2,1){
            for code in &mut expected[..3]{*code=(0.75*f64::from(*code)+0.25*grey).round()as u16;}
        }
        assert_eq!(decoded.get_pixel(x as u32,y as u32).0,expected);
    }}
    Ok(())
}
#[test]
fn original_tile_disagreement_or_reduced_source_precision_never_publishes()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(_journal,_lease,binding,mut input,namespace,revision)=retained_fixture_with(directory.path(),originals.path(),"correction-source-rejection",&mut b,|i|authored_edit_tile(i*2,i==1))?;
    input["media"]["edit"]=explicit_edit();
    assert!(encode(&profile(),&input,&binding,&namespace,&revision,&mut b).is_err());
    let mut reduced=profile();reduced["bitDepth"]=json!(8);let mut b=Budget::new(limits(),&cancel);
    assert!(encode(&reduced,&input,&binding,&namespace,&revision,&mut b).is_err());Ok(())
}


#[test]
fn signed_exact_correction_raises_output_precision_only_to_preserve_original()->Result<()>{
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;let cancel=AtomicBool::new(false);
    let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(
        directory.path(),originals.path(),"preserve-original-precision",&mut b,|i|authored_edit_tile(i*2,false))?;
    input["media"]["edit"]=explicit_edit();
    let mut signed=profile();signed["bitDepth"]=json!(8);signed["preserveExactSourceBitDepth"]=json!(true);
    let result=encode(&signed,&input,&binding,&namespace,&revision,&mut b)?;
    assert_eq!(result["metadata"]["bitDepth"],16);
    assert_eq!(result["metadata"]["exactCorrection"]["sourcePrecisionRaisedAboveOrdinaryOutput"],true);
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    assert_eq!(bytes[24],16);
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    assert_eq!(decoded.get_pixel(0,0).0,original_code(0,0));
    assert_eq!(decoded.get_pixel(2,1).0,original_code(2,1));
    Ok(())
}

#[test]
fn original_profile_and_hidden_rgb_survive_profiled_correction()->Result<()>{
    use image::ImageDecoder;
    let directory=tempfile::tempdir()?;let originals=tempfile::tempdir()?;
    let cancel=AtomicBool::new(false);let mut b=Budget::new(limits(),&cancel);
    let(mut journal,lease,binding,mut input,namespace,revision)=retained_fixture_with(
        directory.path(),originals.path(),"profiled-png16-correction",&mut b,|i|authored_edit_tile(i*2,false))?;
    let raw=moxcms::ColorProfile::new_display_p3().encode()?;
    input["media"]["edit"]=explicit_edit();
    input["media"]["edit"]["iccProfile"]=image_color::descriptor(&raw);
    let result=encode(&profile(),&input,&binding,&namespace,&revision,&mut b)?;
    let bytes=persist(&mut journal,&lease,&binding,&result,&mut b)?;
    let mut decoder=image::codecs::png::PngDecoder::new(std::io::Cursor::new(&bytes))?;
    assert_eq!(decoder.icc_profile()?,Some(raw));
    let decoded=image::load_from_memory_with_format(&bytes,image::ImageFormat::Png)?.to_rgba16();
    for y in 0..3{for x in 0..5{
        let selected=(1..4).contains(&x)&&y<2&&(x,y)!=(2,1);
        let sample=decoded.get_pixel(x as u32,y as u32).0;
        if !selected{assert_eq!(sample,original_code(x,y));}
        else{assert_eq!(sample[3],65535);}
    }}
    Ok(())
}
