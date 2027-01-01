//! Real Quick, Draw! contributed sketches, synthetic two-tile composition.
//! This executes the production weak regional learner, not an acquired E08
//! encoder or a trained natural-image or anatomy model.
use crate::{native_ordinary_motifs::{project,semantic_fit,semantic_observe},owned_inference::Budget,Result};
use serde_json::{json,Value};use sha2::{Digest,Sha256};
use std::collections::BTreeSet;use std::sync::atomic::AtomicBool;
fn hash(d:impl AsRef<[u8]>)->String{format!("{:x}",Sha256::digest(d.as_ref()))}
fn class(i:usize)->&'static str{["foot","hand","shoe","sock"][i]}
fn choice(domain:&str,group:&str,modulus:u32)->bool{
    let b=Sha256::digest(format!("{domain}:{group}").as_bytes());u32::from_be_bytes(b[..4].try_into().unwrap())%modulus==0
}
type Operation=fn(&Value,&mut Budget,&AtomicBool)->Result<Value>;
fn actual_study(project_fn:Operation,fit_fn:Operation,observe_fn:Operation,discriminative:bool)->Result<Value>{
    let c=AtomicBool::new(false);let data:Value=serde_json::from_slice(&std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"),"/sketch-study-data.json"))?)?;
    let(mut sources,mut query)=(Vec::new(),Vec::new());let mut used=BTreeSet::new();let mut counts=[[0usize;3];4];
    for r in data.as_array().unwrap(){
        for component in r["components"].as_array().unwrap(){assert!(used.insert(component.as_str().unwrap().to_owned()));}
        let labels=r["labels"].as_array().unwrap().iter().map(|x|x.as_u64().unwrap()as usize).collect::<Vec<_>>();
        let mut b=Budget::new(1_000_000,100_000);
        let mut p=project_fn(&json!({"features":{"shape":[1,2,64],"values":r["features"]}}),&mut b,&c)?;
        assert_eq!(p["regions"].as_array().unwrap().len(),2);
        p["sourceExtent"]=json!([56,28]);p["regions"][0]["sourceBounds"]=json!([0,0,28,28]);p["regions"][1]["sourceBounds"]=json!([28,0,28,28]);
        let pd=hash(crate::operative::canonical(&p)?);
        let group=hash(format!("sketch-composite/1:{}",r["source"]));
        let phase=if choice("sketch-independent-test/1",&group,5){2}else if choice("e08-weak-held/1",&group,4){1}else{0};
        for label in &labels{counts[*label][phase]+=1;}
        let mut wire=json!({"source":r["source"],"raster":hash(format!("sketch-raster/1:{}",r["source"])),
            "location":hash(format!("sketch-location/1:{}",r["source"])),"group":group,"duplicateGroup":group,
            "projection":p,"projectionDigest":pd,"partition":(["study","held","query"][phase])});
        if phase==2{query.push((labels,wire));}
        else{wire["topics"]=json!(labels.iter().map(|&i|class(i)).collect::<Vec<_>>());sources.push(wire);}
    }
    let(mut models,mut fit)=(Vec::new(),Vec::new());
    for i in 0..4{
        let mut b=Budget::new(1_500_000_000,10_000_000_000);
        let result=fit_fn(&json!({"concept":class(i),"sources":sources,"allowImageScope":false,"allowDiscriminativeFit":discriminative}),&mut b,&c)?;
        let mut qualified=0;
        for m in result["models"].as_array().unwrap(){
            if m["qualification"]["admitted"]==true{
                assert_eq!(m["observationScope"],"local-candidate");qualified+=1;
                models.push(json!({"id":hash(crate::operative::canonical(m)?),"model":m}));
            }
        }
        fit.push(json!({"concept":class(i),"qualified":qualified,"work":b.work,"peak":b.peak_bytes}));
        println!("FIT {} qualified {}",class(i),qualified);
    }
    let(mut tp,mut fp,mut fn_)=([0usize;4],[0usize;4],[0usize;4]);
    let(mut exact,mut abstained,mut changed)=(0,0,0);
    for(labels,source)in &query{
        let run=|source:&Value|{let mut b=Budget::new(512_000_000,500_000_000);
            observe_fn(&json!({"source":source,"models":models,"returnGeometry":false}),&mut b,&c)};
        let clean=run(source)?;
        let mut misleading=source.clone();misleading["topics"]=json!(["intentionally-misleading"]);misleading["description"]=json!("incorrect class metadata");
        let wrong=run(&misleading)?;if clean!=wrong{changed+=1;}
        let found=clean["observations"].as_array().unwrap();
        let mut predictions=BTreeSet::new();
        for hit in found{
            assert_eq!(hit["semanticLabelEstablished"],false);
            let cls=(0..4).find(|&i|hit["concept"]==class(i)).unwrap();
            let region=hit["region"].as_u64().unwrap()as usize;assert!(region<2);
            predictions.insert((region,cls));
        }
        let expected=labels.iter().enumerate().map(|(i,&z)|(i,z)).collect::<BTreeSet<_>>();
        if predictions==expected{exact+=1;}if predictions.is_empty(){abstained+=1;}
        for &(_,i) in predictions.intersection(&expected){tp[i]+=1;}
        for &(_,i) in predictions.difference(&expected){fp[i]+=1;}
        for &(_,i) in expected.difference(&predictions){fn_[i]+=1;}
    }
    let div=|a:usize,z:usize|if z==0{None}else{Some(a as f64/z as f64)};
    let t=tp.iter().sum::<usize>();let f=fp.iter().sum::<usize>();let n=fn_.iter().sum::<usize>();
    let result=json!({"real_sketches":used.len(),"study_plus_held_pairs":sources.len(),"external_pairs":query.len(),
        "class_role_counts":counts,"qualified_local_models":models.len(),"fits":fit,"exact_two_region_composites":exact,
        "abstained_composites":abstained,"misleading_metadata_changed":changed,"regional_precision":div(t,t+f),"regional_recall":div(t,t+n),
        "tp":tp,"fp":fp,"fn":fn_,"independent_artist_ids_available":false,"actual_acquired_encoder":false});
    println!("RESULT {}",result);
    assert_eq!(changed,0);Ok(result)
}
#[test]
fn actual_human_sketch_region_association()->Result<()>{
    let result=actual_study(project,semantic_fit,semantic_observe,true)?;
    std::fs::write(concat!(env!("CARGO_MANIFEST_DIR"),"/sketch-study-result.json"),serde_json::to_vec_pretty(&result)?)?;Ok(())
}
#[cfg(feature="baseline")]
#[test]
fn exact_human_sketch_baseline_and_discriminative_comparison()->Result<()>{
    use crate::baseline_ordinary as baseline;
    // Give both exact revisions the same available fitting request; do
    // not artificially disable a baseline revision's existing learner.
    let old=actual_study(baseline::project,baseline::semantic_fit,baseline::semantic_observe,true)?;
    let new=actual_study(project,semantic_fit,semantic_observe,true)?;
    assert_eq!(old["class_role_counts"],new["class_role_counts"]);
    assert_eq!(old["external_pairs"],new["external_pairs"]);
    let result=json!({"baseline":old,"discriminative":new});
    std::fs::write(concat!(env!("CARGO_MANIFEST_DIR"),"/sketch-study-comparison.json"),serde_json::to_vec_pretty(&result)?)?;
    Ok(())
}
