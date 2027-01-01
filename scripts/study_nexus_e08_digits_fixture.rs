//! Independent study of the locally bundled sklearn 1.8.0 UCI Optical
//! Recognition handwritten-digit raster data. No owner Library material.
//! Exact production weak semantic module; frozen raw 8x8 mean-centered
//! pixel vector as the generic (not acquired E08) feature basis.
use crate::{native_ordinary_motifs::{project,semantic_fit,semantic_observe},owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
fn hash(data:impl AsRef<[u8]>)->String{format!("{:x}",Sha256::digest(data.as_ref()))}
fn held(group:&str)->bool{let bytes=Sha256::digest(format!("e08-weak-held/1:{group}").as_bytes());u32::from_be_bytes(bytes[..4].try_into().unwrap())%4==0}
fn external(group:&str)->bool{let bytes=Sha256::digest(format!("digits-independent-test/1:{group}").as_bytes());u32::from_be_bytes(bytes[..4].try_into().unwrap())%5==0}
fn concept(d:usize)->String{format!("actual-handwritten-digit-{d}")}
struct Record{label:usize,group:String,wire:Value,projection_digest:String}
struct DSU(Vec<usize>);
impl DSU{fn new(n:usize)->Self{Self((0..n).collect())}fn root(&mut self,mut i:usize)->usize{while self.0[i]!=i{self.0[i]=self.0[self.0[i]];i=self.0[i]}i}fn merge(&mut self,a:usize,b:usize){let(a,b)=(self.root(a),self.root(b));if a!=b{self.0[a.max(b)]=a.min(b)}}}
struct Corpus{records:usize,groups:usize,excluded:usize,source:Vec<Value>,test:Vec<(usize,Value)>,counts:[[usize;3];10]}
fn corpus(c:&AtomicBool)->Result<Corpus>{
    let input:Value=serde_json::from_slice(&std::fs::read(concat!(env!("CARGO_MANIFEST_DIR"),"/digits-study-data.json"))?)?;
    let mut records=Vec::new();
    for r in input.as_array().unwrap(){
        let pixels=r["pixels"].as_array().unwrap().iter().map(|x|x.as_u64().unwrap()as u8).collect::<Vec<_>>();
        assert_eq!(pixels.len(),64);assert_eq!(r["source"],hash(&pixels));
        let mean=pixels.iter().map(|v|f64::from(*v)).sum::<f64>()/64.;
        let values=pixels.iter().map(|v|f64::from(*v)-mean).collect::<Vec<_>>();
        let mut b=Budget::new(1_000_000,100_000);
        let mut projection=project(&json!({"features":{"shape":[1,1,64],"values":values}}),&mut b,c)?;
        projection["sourceExtent"]=json!([8,8]);projection["regions"][0]["sourceBounds"]=json!([0,0,8,8]);
        let projection_digest=hash(crate::operative::canonical(&projection)?);
        let label=r["label"].as_u64().unwrap()as usize;
        let wire=json!({"source":r["source"],"raster":hash([b"digits-raster/1:".as_slice(),&pixels].concat()),
            "location":hash(format!("sklearn-1.8.0/load_digits/row/{}",r["index"])),"projectionDigest":projection_digest,
            "projection":projection,"topics":[concept(label)]});
        records.push(Record{label,group:r["nearGroup"].as_str().unwrap().into(),wire,projection_digest});
    }
    // All exact/near-raster and exact feature aliases belong to the same
    // evaluation partition. Keep one representative per group, so a group
    // cannot increase reported evaluation sample count or cross boundaries.
    let mut d=DSU::new(records.len());let mut near=BTreeMap::new();let mut feature=BTreeMap::new();
    for(i,r)in records.iter().enumerate(){if let Some(z)=near.insert(r.group.as_str(),i){d.merge(i,z)}if let Some(z)=feature.insert(r.projection_digest.as_str(),i){d.merge(i,z)}}
    let mut groups=BTreeMap::<usize,Vec<usize>>::new();for i in 0..records.len(){groups.entry(d.root(i)).or_default().push(i);}
    let mut source=Vec::new();let mut test=Vec::<(usize,Value)>::new();let mut counts=[[0usize;3];10];let mut excluded=0;
    for group in groups.values(){
        if group.iter().any(|&i|records[i].label!=records[group[0]].label){excluded+=group.len();continue}
        let r=&records[group[0]];let group_digest=hash(format!("digits-real-source-group/1:{}",r.group));
        let mut wire=r.wire.clone();wire["group"]=json!(group_digest);wire["duplicateGroup"]=json!(group_digest);
        if external(&group_digest){wire["partition"]=json!("query");wire.as_object_mut().unwrap().remove("topics");test.push((r.label,wire));counts[r.label][2]+=1}
        else{let is_held=held(&group_digest);wire["partition"]=json!(if is_held{"held"}else{"study"});source.push(wire);counts[r.label][usize::from(is_held)]+=1;}
    }
    Ok(Corpus{records:records.len(),groups:groups.len(),excluded,source,test,counts})
}
#[test]
fn actual_handwritten_digit_image_study()->Result<()>{
    let c=AtomicBool::new(false);let Corpus{records,groups,excluded,source,test,counts}=corpus(&c)?;
    println!("DATASET exact records={} independent raster/feature groups={} conflicting-label group samples={} fit+held={} independent query={} counts_by_digit_study_held_query={:?}",records,groups,excluded,source.len(),test.len(),counts);
    let mut all_models=Vec::<Value>::new();let mut fit_summary=Vec::new();
    for target in 0..10{
        let mut fit_budget=Budget::new(1_500_000_000,10_000_000_000);
        let fitted=semantic_fit(&json!({"concept":concept(target),"sources":source,"allowImageScope":true}),&mut fit_budget,&c)?;
        let candidates=fitted["models"].as_array().unwrap();let mut accepted=0usize;let mut diagnostics=Vec::new();
        for model in candidates{
            if model["qualification"]["admitted"]==true{
                assert_eq!(model["observationScope"],"image-candidate");
                accepted+=1;let id=hash(crate::operative::canonical(model)?);all_models.push(json!({"id":id,"model":model}));
            }
            diagnostics.push(json!({"admitted":model["qualification"]["admitted"],"scope":model["observationScope"],"study":model["qualification"]["study"],"held":model["qualification"]["held"],"heldAdjustedConservativeLift":model["qualification"]["heldAdjustedConservativeLift"],"heldArtistTransfer":model["qualification"]["heldArtistTransfer"],"hardRefined":model["qualification"]["studyHardUnlabelledContrastRefinement"],"initialJointBankQualified":model["qualification"]["initialJointBankQualified"]}));
        }
        println!("FIT digit={} proposed={} qualified={} work={} peak_bytes={}",target,candidates.len(),accepted,fit_budget.work,fit_budget.peak_bytes);
        fit_summary.push(json!({"digit":target,"proposed":candidates.len(),"qualified":accepted,"diagnostics":diagnostics}));
    }
    // Exact fit results are frozen before the independent query population.
    let mut tp=[0usize;10];let mut fp=[0usize;10];let mut fn_=[0usize;10];let mut tn=[0usize;10];
    let mut single_correct=0usize;let mut multiple_correct=0usize;let mut wrong_only=0usize;let mut abstain=0usize;let mut differing_metadata=0usize;let mut tested=0usize;
    let mut query_rows=Vec::new();
    for (label,wire) in &test{
        let mut b=Budget::new(512_000_000,500_000_000);
        let plain=semantic_observe(&json!({"source":wire,"models":all_models,"returnGeometry":false}),&mut b,&c)?;
        let mut wrong=wire.clone();wrong["topics"]=json!([concept((*label+1)%10)]);wrong["description"]=json!("a deliberately incorrect query label");
        let mut w=Budget::new(512_000_000,500_000_000);
        let misleading=semantic_observe(&json!({"source":wrong,"models":all_models,"returnGeometry":false}),&mut w,&c)?;
        if plain!=misleading{differing_metadata+=1;}
        let found=plain["observations"].as_array().unwrap();
        let predicted=found.iter().map(|r|{
            assert_eq!(r["scope"],"image-candidate");assert_eq!(r["region"],-1);assert_eq!(r["semanticLabelEstablished"],false);
            r["concept"].as_str().unwrap().strip_prefix("actual-handwritten-digit-").unwrap().parse::<usize>().unwrap()
        }).collect::<BTreeSet<_>>();
        for digit in 0..10{match (*label==digit,predicted.contains(&digit)){(true,true)=>tp[digit]+=1,(false,true)=>fp[digit]+=1,(true,false)=>fn_[digit]+=1,(false,false)=>tn[digit]+=1}}
        if predicted.is_empty(){abstain+=1}else if predicted.contains(label){if predicted.len()==1{single_correct+=1}else{multiple_correct+=1}}else{wrong_only+=1}
        query_rows.push(json!({"source":wire["source"],"actual":label,"predicted":predicted}));tested+=1;
        if tested%50==0{println!("EVAL {tested}/{}",test.len())}
    }
    let div=|a:usize,z:usize|if z==0{None}else{Some(a as f64/z as f64)};
    let per_class=(0..10).map(|d|json!({"digit":d,"tp":tp[d],"fp":fp[d],"fn":fn_[d],"tn":tn[d],"precision":div(tp[d],tp[d]+fp[d]),"recall":div(tp[d],tp[d]+fn_[d]),"false_positive_rate":div(fp[d],fp[d]+tn[d])})).collect::<Vec<_>>();
    let summary=json!({"records":records,"source_groups":groups,"fit_and_held":source.len(),"query":tested,"excluded_conflicts":excluded,
        "split_counts_study_internalHeld_externalQuery":counts,"qualified_model_count":all_models.len(),"metadata_different":differing_metadata,
        "single_correct":single_correct,"multiple_including_correct":multiple_correct,"wrong_only":wrong_only,"abstained":abstain,
        "micro_precision":div(tp.iter().sum(),tp.iter().sum::<usize>()+fp.iter().sum::<usize>()),"micro_recall":div(tp.iter().sum(),tp.iter().sum::<usize>()+fn_.iter().sum::<usize>()),"classes":per_class});
    println!("RESULT {}",serde_json::to_string(&summary)?);
    std::fs::write(concat!(env!("CARGO_MANIFEST_DIR"),"/digits-study-result.json"),serde_json::to_vec_pretty(&json!({"summary":summary,"fits":fit_summary,"queries":query_rows}))?)?;
    assert_eq!(tested,test.len());assert_eq!(differing_metadata,0); // no success claim about recognition accuracy
    Ok(())
}

#[cfg(feature="baseline")]
#[test]
fn exact_real_digit_query_benchmark_before_after_custody_cache()->Result<()>{
    let c=AtomicBool::new(false);let Corpus{source,test,..}=corpus(&c)?;
    use std::time::{Instant,Duration};
    let mut models=Vec::new();
    // Predetermined real classes: rounded, thin, and complex closed glyphs.
    // Same exact frozen bank is supplied to BOTH old and optimized code.
    for target in [0usize,1,8]{
        let mut b=Budget::new(1_500_000_000,10_000_000_000);
        let fit=crate::baseline_ordinary::semantic_fit(&json!({"concept":concept(target),"sources":source,"allowImageScope":true}),&mut b,&c)?;
        let candidate=fit["models"].as_array().unwrap().iter().find(|m|m["qualification"]["admitted"]==true).expect("study qualified each predetermined class");
        models.push(json!({"id":hash(crate::operative::canonical(candidate)?),"model":candidate}));
    }
    let mut baseline=Duration::ZERO;let mut current=Duration::ZERO;let mut old_peak=0u64;let mut new_peak=0u64;
    let mut compare=|source:&Value,swap:bool,measure:bool|->Result<()>{
        let q=json!({"source":source,"models":models,"returnGeometry":false});
        let mut a=Budget::new(64_000_000,500_000_000);let mut z=Budget::new(64_000_000,500_000_000);
        let(before,after,old_time,new_time)=if swap{
            let start=Instant::now();let after=semantic_observe(&q,&mut z,&c)?;let new_time=start.elapsed();
            let start=Instant::now();let before=crate::baseline_ordinary::semantic_observe(&q,&mut a,&c)?;let old_time=start.elapsed();
            (before,after,old_time,new_time)
        }else{
            let start=Instant::now();let before=crate::baseline_ordinary::semantic_observe(&q,&mut a,&c)?;let old_time=start.elapsed();
            let start=Instant::now();let after=semantic_observe(&q,&mut z,&c)?;let new_time=start.elapsed();
            (before,after,old_time,new_time)
        };
        assert_eq!(before,after,"changed exact real-digit candidate output");
        assert_eq!(a.work,z.work,"source custody scan lost work accounting");
        if measure{baseline+=old_time;current+=new_time;old_peak=old_peak.max(a.peak_bytes);new_peak=new_peak.max(z.peak_bytes);}
        Ok(())
    };
    compare(&test[0].1,false,false)?;
    let count=40usize;for(i,(_,wire))in test.iter().skip(1).take(count).enumerate(){compare(wire,i%2==1,true)?;}
    drop(compare);
    let value=json!({"queries":count,"retained_models":models.len(),"fit_held_pins_per_model":source.len(),"full_exact_outputs_equal":true,
       "baseline_ms":baseline.as_secs_f64()*1000.,"optimized_ms":current.as_secs_f64()*1000.,
       "baseline_per_query_ms":baseline.as_secs_f64()*1000./count as f64,"optimized_per_query_ms":current.as_secs_f64()*1000./count as f64,
       "speedup":baseline.as_secs_f64()/current.as_secs_f64(),"baseline_peak_native_budget_bytes":old_peak,"optimized_peak_native_budget_bytes":new_peak});
    println!("BENCHMARK {}",value);
    std::fs::write(concat!(env!("CARGO_MANIFEST_DIR"),"/digits-study-benchmark.json"),serde_json::to_vec_pretty(&value)?)?;
    Ok(())
}
